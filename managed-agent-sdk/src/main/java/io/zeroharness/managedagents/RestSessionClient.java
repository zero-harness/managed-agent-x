package io.zeroharness.managedagents;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okio.BufferedSink;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/** REST session resources with provider-specific authentication and event mapping. */
final class RestSessionClient implements ManagedAgentClient, ManagedAgentClient.BetaService,
        ManagedAgentClient.SessionService, ManagedAgentClient.EventService {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final MediaType JSON_TYPE = MediaType.get("application/json");
    private final OkHttpClient http = new OkHttpClient.Builder().followRedirects(false)
            .retryOnConnectionFailure(false).readTimeout(Duration.ofSeconds(30)).build();
    private final ManagedAgents.Provider provider;
    private final HttpUrl endpoint;
    private final String apiKey;

    RestSessionClient(ManagedAgents.Provider provider, HttpUrl endpoint, String apiKey) {
        this.provider = provider;
        this.endpoint = endpoint;
        this.apiKey = apiKey;
    }

    public String provider() { return provider.name().toLowerCase(Locale.ROOT); }
    public BetaService beta() { return this; }
    public SessionService sessions() { return this; }
    public EventService events() { return this; }

    public ResourceService agents() { return id -> json(path("agents", id), null, null); }
    public ResourceService environments() { return id -> json(path("environments", id), null, null); }

    public Session create(SessionCreateParams params) {
        ObjectNode body = JSON.createObjectNode().put("environment_id", params.environmentId());
        if (provider == ManagedAgents.Provider.BAILIAN) body.putObject("agent").put("id", params.agentId()).put("type", "agent");
        else body.put("agent", params.agentId());
        if (params.title() != null) body.put("title", params.title());
        JsonNode node = json(path("sessions"), body, null);
        if (node.path("id").asText("").isBlank()) {
            throw new SubmissionUnknownException(null, new IOException("Missing session ID"));
        }
        return session(node);
    }

    public Session retrieve(String id) { return session(json(path("sessions", id), null, null)); }

    private static Session session(JsonNode node) {
        return new Session(node.path("id").asText(), node.path("status").asText(), node);
    }

    public EventSendResult send(String sessionId, String text) {
        ObjectNode body = JSON.createObjectNode();
        ObjectNode message = provider == ManagedAgents.Provider.BAILIAN
                ? body.putArray("input").addObject().put("type", "message").put("role", "user")
                : body.putArray("events").addObject().put("type", "user.message");
        message.putArray("content").addObject().put("type", "text").put("text", Objects.requireNonNull(text, "text"));
        JsonNode data = json(path("sessions", sessionId, "events"), body, sessionId).path("data");
        String id = data.path(0).path("id").asText("");
        return new EventSendResult(id.isBlank() ? List.of() : List.of(id));
    }

    public EventPage list(String sessionId, String token) {
        var url = path("sessions", sessionId, "events").newBuilder()
                .addQueryParameter("order", "asc").addQueryParameter("limit", "100");
        if (token != null) url.addQueryParameter("page", token);
        JsonNode page = json(url.build(), null, null);
        if (!page.path("data").isArray()) throw invalid("Missing event history array");
        List<Event> items = new ArrayList<>();
        page.path("data").forEach(node -> items.add(event(node)));
        return new EventPage(items, page.path("next_page").asText(null), null);
    }

    public EventStream streamStreaming(String sessionId, String cursor) {
        var request = request(path("sessions", sessionId, "events", "stream"), "text/event-stream");
        if (cursor != null) {
            if (provider != ManagedAgents.Provider.QODER) throw new IllegalArgumentException("This provider resumes from event history");
            request.header("Last-Event-ID", cursor);
        }
        Response response = execute(request.build(), null);
        if (response.body() == null || response.body().contentType() == null
                || !response.body().contentType().type().equals("text")
                || !response.body().contentType().subtype().equals("event-stream")) {
            response.close();
            throw invalid("Expected an SSE response");
        }
        return new SseEventStream(response.body().byteStream(), (kind, data, lastId) -> {
            if (kind.equals("error")) throw invalid("Event stream reported an error");
            Event value = data.isEmpty() || kind.equals("heartbeat") ? null : event(JSON.readTree(data));
            return new StreamFrame(value, provider == ManagedAgents.Provider.QODER ? lastId : null);
        });
    }

    private Event event(JsonNode node) {
        if (provider == ManagedAgents.Provider.BAILIAN) return BailianEvents.decode(node);
        return new Event(node.path("id").asText(null), node.path("type").asText(), node, node);
    }

    private HttpUrl path(String... segments) {
        var url = endpoint.newBuilder();
        for (String segment : segments) {
            if (segment == null || segment.isBlank() || segment.equals(".") || segment.equals("..")) {
                throw new IllegalArgumentException("Invalid resource ID");
            }
            url.addPathSegment(segment);
        }
        return url.build();
    }

    private Request.Builder request(HttpUrl url, String accept) {
        var builder = new Request.Builder().url(url).header("Accept", accept);
        if (provider == ManagedAgents.Provider.CATPAW) builder.header("x-api-key", apiKey);
        else builder.header("Authorization", "Bearer " + apiKey);
        if (provider == ManagedAgents.Provider.ZHIPU) {
            builder.header("zai-version", "2026-05-26").header("zai-beta", "managed-agents-2026-09-22");
        }
        return builder;
    }

    private JsonNode json(HttpUrl url, ObjectNode body, String sessionId) {
        var builder = request(url, "application/json");
        if (body != null) {
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            // Prevent transport follow-ups from replaying a write after a lost acknowledgement.
            builder.post(new RequestBody() {
                public boolean isOneShot() { return true; }
                public MediaType contentType() { return JSON_TYPE; }
                public long contentLength() { return bytes.length; }
                public void writeTo(BufferedSink sink) throws IOException { sink.write(bytes); }
            });
        }
        try (Response response = execute(builder.build(), sessionId)) {
            String content = response.body().string();
            if (body != null && content.isBlank()) return JSON.createObjectNode();
            JsonNode parsed = JSON.readTree(content);
            if (parsed == null || !parsed.isObject()) {
                var failure = invalid("Expected a JSON object");
                if (body != null) throw new SubmissionUnknownException(sessionId, failure);
                throw failure;
            }
            return parsed;
        } catch (JsonProcessingException failure) {
            if (body != null) throw new SubmissionUnknownException(sessionId, invalid("Invalid acknowledgement JSON"));
            throw invalid("Invalid history or resource JSON");
        } catch (IOException failure) {
            if (body != null) throw new SubmissionUnknownException(sessionId, failure);
            throw new ReadTransportException("Could not read response", failure);
        }
    }

    private Response execute(Request request, String sessionId) {
        boolean write = request.body() != null;
        try {
            Response response = http.newCall(request).execute();
            if (response.isSuccessful()) return response;
            try (response) {
                int status = response.code();
                var failure = new ManagedAgentException("Managed Agent request failed", status,
                        response.header("x-request-id", response.header("request-id")), null);
                if (write && (status == 408 || status >= 500)) throw new SubmissionUnknownException(sessionId, failure);
                throw failure;
            }
        } catch (IOException failure) {
            if (write) throw new SubmissionUnknownException(sessionId, failure);
            throw new ReadTransportException("Could not reach Managed Agent endpoint", failure);
        }
    }

    private static ManagedAgentException invalid(String message) {
        return new ManagedAgentException(message, 0, null, null);
    }

    public void close() {
        http.dispatcher().cancelAll();
        http.connectionPool().evictAll();
        http.dispatcher().executorService().shutdown();
    }
}
