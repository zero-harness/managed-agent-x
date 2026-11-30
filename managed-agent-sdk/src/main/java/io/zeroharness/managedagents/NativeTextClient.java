package io.zeroharness.managedagents;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import okhttp3.Headers;
import okhttp3.HttpUrl;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import static io.zeroharness.managedagents.SessionResult.State.*;

/** Managed-agent text APIs that expose a turn, interaction or response as the durable unit of work. */
final class NativeTextClient implements ManagedAgentClient {
    private final ManagedAgents.Provider provider;
    private final AgentHttp http;

    NativeTextClient(ManagedAgents.Provider provider, HttpUrl endpoint, String key) {
        this.provider = provider;
        var headers = new Headers.Builder();
        if (provider == ManagedAgents.Provider.GOOGLE) {
            headers.add("x-goog-api-key", key).add("Api-Revision", "2026-05-20");
        } else {
            headers.add("Authorization", "Bearer " + key);
            if (provider == ManagedAgents.Provider.OPENAI) headers.add("OpenAI-Beta", "agents=v1");
        }
        http = new AgentHttp(endpoint, headers.build());
    }

    public String provider() { return provider.name().toLowerCase(Locale.ROOT); }

    public TextTurn submit(String agent, String environment, String text) {
        if (text == null || text.isBlank()) throw new IllegalArgumentException("Missing input text");
        ObjectNode input = AgentHttp.JSON.createObjectNode().put("input", text);
        JsonNode response;
        switch (provider) {
            case OPENAI -> {
                input.put("agent_id", requiredAgent(agent));
                var sandbox = input.putObject("environment").put("type", "openai_hosted");
                if (environment != null && !environment.isBlank()) sandbox.put("environment_id", environment);
                response = http.json(http.path("agents", "sessions"), input, null);
                // This session was created with exactly one root input. Observe its first root turn.
                return new TextTurn(receiptId(response), null);
            }
            case GOOGLE -> {
                input.put("agent", requiredAgent(agent)).put("background", true);
                if (environment != null && !environment.isBlank()) input.put("environment", environment);
                response = http.json(http.path("interactions"), input, null);
            }
            case MICROSOFT -> {
                input.put("background", true);
                response = http.json(azureResponse(), input, null);
            }
            default -> throw new IllegalStateException("Unknown text protocol");
        }
        String id = receiptId(response);
        return new TextTurn(id, id, decodeResponse(response));
    }

    private static String requiredAgent(String agent) {
        if (agent == null || agent.isBlank()) throw new IllegalArgumentException("Missing managed agent ID");
        return agent;
    }

    private static String receiptId(JsonNode node) {
        String id = node.path("id").asText("");
        if (id.isBlank()) throw new SubmissionUnknownException(null, new IllegalStateException("Missing receipt ID"));
        return id;
    }

    private HttpUrl azureResponse(String... ids) {
        var url = http.path("responses").newBuilder();
        for (String id : ids) {
            if (id.isBlank() || id.equals(".") || id.equals("..")) throw new IllegalArgumentException("Invalid response ID");
            url.addPathSegment(id);
        }
        return url.addQueryParameter("api-version", "v1").build();
    }

    public TextTurn.Reply await(TextTurn turn, Duration timeout) throws InterruptedException {
        if (timeout.isNegative()) throw new IllegalArgumentException("Negative timeout");
        var reply = turn.initialReply();
        if (reply != null && reply.state() != RUNNING) return reply;
        long start = System.nanoTime();
        long budget = timeout.toNanos();
        int failures = 0;
        do {
            if (Thread.interrupted()) throw new InterruptedException();
            try {
                reply = switch (provider) {
                    case OPENAI -> readOpenAi(turn);
                    case GOOGLE -> decodeResponse(http.json(http.path("interactions", turn.sessionId()), null, null));
                    case MICROSOFT -> decodeResponse(http.json(azureResponse(turn.sessionId()), null, null));
                    default -> throw new IllegalStateException("Unknown text protocol");
                };
                if (reply.state() != RUNNING) return reply;
                failures = 0;
            } catch (ManagedAgentException failure) {
                if (!failure.retryableRead() || ++failures >= 3 || budget - (System.nanoTime() - start) <= 500_000_000L) throw failure;
            }
            long remaining = budget - (System.nanoTime() - start);
            if (remaining > 0) TimeUnit.NANOSECONDS.sleep(Math.min(remaining, 500_000_000L));
        } while (System.nanoTime() - start < budget);
        return reply == null ? new TextTurn.Reply(RUNNING, "", "pending") : reply;
    }

    private TextTurn.Reply readOpenAi(TextTurn turn) {
        String session = turn.sessionId();
        JsonNode root;
        if (turn.inputId() != null) {
            root = http.json(http.path("agents", "sessions", session, "turns", turn.inputId()), null, null);
        } else {
            var page = http.path("agents", "sessions", session, "turns").newBuilder()
                    .addQueryParameter("order", "asc").addQueryParameter("limit", "1").build();
            var turns = http.json(page, null, null).path("data");
            if (!turns.isArray()) throw invalid("Missing OpenAI turns array");
            root = turns.path(0);
        }
        String status = root.path("status").asText("");
        if (root.isMissingNode() || status.equals("waiting") || status.equals("in_progress") || status.equals("queued")) {
            var detail = http.json(http.path("agents", "sessions", session), null, null);
            String sessionStatus = detail.path("status").asText("");
            if (sessionStatus.equals("requires_action")) {
                var ids = new ArrayList<String>();
                for (var action : detail.path("required_actions")) {
                    String id = action.path("request_id").asText(action.path("call_id").asText(""));
                    if (!id.isEmpty()) ids.add(id);
                }
                return new TextTurn.Reply(NEEDS_ACTION, "", sessionStatus, ids);
            }
            if (sessionStatus.equals("budget_reached")) return new TextTurn.Reply(NEEDS_ACTION, "", sessionStatus);
            if (sessionStatus.equals("failed")) {
                return new TextTurn.Reply(FAILED, "", sessionStatus);
            }
            return new TextTurn.Reply(RUNNING, "", status);
        }
        if (!status.equals("completed")) return new TextTurn.Reply(state(status), "", status);
        String id = root.path("id").asText("");
        if (id.isBlank()) throw invalid("Missing root turn ID");
        var items = http.path("agents", "sessions", session, "turns", id, "items").newBuilder()
                .addQueryParameter("order", "asc").addQueryParameter("limit", "100");
        var cursors = new HashSet<String>();
        var text = new StringBuilder();
        while (true) {
            var result = http.json(items.build(), null, null);
            if (!result.path("data").isArray()) throw invalid("Missing OpenAI turn items");
            appendAssistantMessages(text, result.path("data"));
            if (!result.path("has_more").asBoolean()) return new TextTurn.Reply(COMPLETED, text.toString(), status);
            String cursor = result.path("last_id").asText("");
            if (cursor.isEmpty() || !cursors.add(cursor)) throw invalid("Invalid OpenAI item cursor");
            items.setQueryParameter("after", cursor);
        }
    }

    private TextTurn.Reply decodeResponse(JsonNode response) {
        String status = response.path("status").asText("");
        var text = new StringBuilder();
        if (provider == ManagedAgents.Provider.GOOGLE) {
            var calls = new LinkedHashSet<String>();
            var answered = new HashSet<String>();
            for (var step : response.path("steps")) {
                switch (step.path("type").asText()) {
                    case "model_output" -> appendText(text, step.path("content"), "text");
                    case "function_call" -> calls.add(step.path("id").asText(""));
                    case "function_result" -> answered.add(step.path("call_id").asText(""));
                    default -> { }
                }
            }
            if (state(status) == NEEDS_ACTION) {
                calls.remove("");
                calls.removeAll(answered);
                return new TextTurn.Reply(NEEDS_ACTION, text.toString(), status, List.copyOf(calls));
            }
        } else {
            var pending = new ArrayList<String>();
            for (var item : response.path("output")) {
                switch (item.path("type").asText()) {
                    case "function_call" -> pending.add(item.path("call_id").asText());
                    case "mcp_approval_request" -> pending.add(item.path("id").asText());
                    default -> { }
                }
            }
            appendAssistantMessages(text, response.path("output"));
            if (status.equals("completed") && !pending.isEmpty()) {
                return new TextTurn.Reply(NEEDS_ACTION, text.toString(), "requires_action", pending);
            }
        }
        return new TextTurn.Reply(state(status), text.toString(), status);
    }

    private static void appendAssistantMessages(StringBuilder text, JsonNode items) {
        for (var item : items) {
            if (item.path("type").asText().equals("message") && item.path("role").asText().equals("assistant")) {
                appendText(text, item.path("content"), "output_text");
            }
        }
    }

    private static void appendText(StringBuilder text, JsonNode blocks, String type) {
        for (var block : blocks) if (block.path("type").asText().equals(type)) text.append(block.path("text").asText());
    }

    private static SessionResult.State state(String status) {
        return switch (status) {
            case "completed" -> COMPLETED;
            case "in_progress", "queued", "running" -> RUNNING;
            case "failed", "incomplete" -> FAILED;
            case "cancelled", "canceled" -> TERMINATED;
            case "requires_action", "requires_input" -> NEEDS_ACTION;
            default -> UNKNOWN;
        };
    }

    private static ManagedAgentException invalid(String message) {
        return new ManagedAgentException(message, 0, null, null);
    }

    public void close() { http.close(); }
}
