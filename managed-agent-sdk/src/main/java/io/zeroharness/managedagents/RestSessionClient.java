package io.zeroharness.managedagents;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import okhttp3.HttpUrl;
import okhttp3.Response;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.Locale;
import java.util.Objects;

/** REST session resources with provider-specific authentication and event mapping. */
final class RestSessionClient implements ManagedAgentClient, ManagedAgentClient.BetaService,
        ManagedAgentClient.SessionService, ManagedAgentClient.EventService {
    private final ManagedAgents.Provider provider;
    private final AgentHttp http;

    RestSessionClient(ManagedAgents.Provider provider, HttpUrl endpoint, String apiKey) {
        this.provider = provider;
        var headers = new okhttp3.Headers.Builder();
        if (provider == ManagedAgents.Provider.CATPAW) headers.add("x-api-key", apiKey);
        else headers.add("Authorization", "Bearer " + apiKey);
        if (provider == ManagedAgents.Provider.ZHIPU) {
            headers.add("zai-version", "2026-05-26").add("zai-beta", "managed-agents-2026-09-22");
        }
        http = new AgentHttp(endpoint, headers.build());
    }

    public String provider() { return provider.name().toLowerCase(Locale.ROOT); }
    public Set<Capability> capabilities() { return Set.of(Capability.SESSION_EVENTS, Capability.TURN_LOOKUP); }
    public BetaService beta() { return this; }
    public SessionService sessions() { return this; }
    public EventService events() { return this; }

    public ResourceService agents() { return id -> http.json(http.path("agents", id), null, null); }
    public ResourceService environments() { return id -> http.json(http.path("environments", id), null, null); }

    public Session create(SessionCreateParams params) {
        ObjectNode body = AgentHttp.JSON.createObjectNode().put("environment_id", params.environmentId());
        if (provider == ManagedAgents.Provider.BAILIAN) body.putObject("agent").put("id", params.agentId()).put("type", "agent");
        else body.put("agent", params.agentId());
        if (params.title() != null) body.put("title", params.title());
        JsonNode node = http.json(http.path("sessions"), body, null);
        if (node.path("id").asText("").isBlank()) {
            throw new SubmissionUnknownException(null, new IOException("Missing session ID"));
        }
        return session(node);
    }

    public Session retrieve(String id) { return session(http.json(http.path("sessions", id), null, null)); }

    private static Session session(JsonNode node) {
        return new Session(node.path("id").asText(), node.path("status").asText(), node);
    }

    public EventSendResult send(String sessionId, String text) {
        ObjectNode body = AgentHttp.JSON.createObjectNode();
        ObjectNode message = provider == ManagedAgents.Provider.BAILIAN
                ? body.putArray("input").addObject().put("type", "message").put("role", "user")
                : body.putArray("events").addObject().put("type", "user.message");
        message.putArray("content").addObject().put("type", "text").put("text", Objects.requireNonNull(text, "text"));
        JsonNode data = http.json(http.path("sessions", sessionId, "events"), body, sessionId).path("data");
        String id = data.path(0).path("id").asText("");
        return new EventSendResult(id.isBlank() ? List.of() : List.of(id));
    }

    public EventPage list(String sessionId, String token) {
        var url = http.path("sessions", sessionId, "events").newBuilder()
                .addQueryParameter("order", "asc").addQueryParameter("limit", "100");
        if (token != null) url.addQueryParameter("page", token);
        JsonNode page = http.json(url.build(), null, null);
        if (!page.path("data").isArray()) throw invalid("Missing event history array");
        List<Event> items = new ArrayList<>();
        page.path("data").forEach(node -> items.add(event(node)));
        return new EventPage(items, page.path("next_page").asText(null), null);
    }

    public EventStream streamStreaming(String sessionId, String cursor) {
        var request = http.request(http.path("sessions", sessionId, "events", "stream"), "text/event-stream");
        if (cursor != null) {
            if (provider != ManagedAgents.Provider.QODER) throw new IllegalArgumentException("This provider resumes from event history");
            request.header("Last-Event-ID", cursor);
        }
        Response response = http.execute(request.build(), null);
        if (response.body() == null || response.body().contentType() == null
                || !response.body().contentType().type().equals("text")
                || !response.body().contentType().subtype().equals("event-stream")) {
            response.close();
            throw invalid("Expected an SSE response");
        }
        return new SseEventStream(response.body().byteStream(), (kind, data, lastId) -> {
            if (kind.equals("error")) throw invalid("Event stream reported an error");
            Event value = data.isEmpty() || kind.equals("heartbeat") ? null : event(AgentHttp.JSON.readTree(data));
            return new StreamFrame(value, provider == ManagedAgents.Provider.QODER ? lastId : null);
        });
    }

    private Event event(JsonNode node) {
        if (provider == ManagedAgents.Provider.BAILIAN) return BailianEvents.decode(node);
        return new Event(node.path("id").asText(null), node.path("type").asText(), node, node);
    }

    private static ManagedAgentException invalid(String message) {
        return new ManagedAgentException(message, 0, null, null);
    }

    public void close() { http.close(); }
}
