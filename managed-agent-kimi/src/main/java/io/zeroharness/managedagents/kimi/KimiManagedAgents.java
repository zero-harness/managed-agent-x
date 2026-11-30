package io.zeroharness.managedagents.kimi;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.zeroharness.managedagents.*;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.Objects;

/** Kimi Hosted Agents REST/SSE protocol, kimi-api-version 2026-09-01-beta. */
public final class KimiManagedAgents implements ManagedAgentClient {
    public static final String API_VERSION = "2026-09-01-beta";
    private static final ObjectMapper JSON = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();
    private final String baseUrl;
    private final String apiKey;
    private final BetaService beta = new Beta();

    public KimiManagedAgents(String apiKey) {
        this(URI.create("https://api.moonshot.cn"), apiKey);
    }

    public KimiManagedAgents(URI baseUrl, String apiKey) {
        this.baseUrl = Objects.requireNonNull(baseUrl).toString().replaceAll("/+$", "");
        this.apiKey = Objects.requireNonNull(apiKey);
        if (apiKey.isBlank()) throw new IllegalArgumentException("apiKey must not be blank");
    }

    public String provider() { return "kimi"; }
    public Set<Capability> capabilities() { return Set.of(Capability.SESSION_EVENTS, Capability.TURN_LOOKUP); }
    public BetaService beta() { return beta; }

    private static String encode(String value) {
        return URLEncoder.encode(Objects.requireNonNull(value), StandardCharsets.UTF_8).replace("+", "%20");
    }

    private HttpRequest.Builder request(String path) {
        return HttpRequest.newBuilder(URI.create(baseUrl + "/v1/" + path))
                .timeout(Duration.ofSeconds(30))
                .header("Authorization", "Bearer " + apiKey)
                .header("kimi-api-version", API_VERSION);
    }

    private static String requestId(HttpResponse<?> response) {
        return response.headers().firstValue("x-request-id")
                .or(() -> response.headers().firstValue("request-id")).orElse(null);
    }

    private static void check(HttpResponse<?> response, boolean write, String sessionId) {
        int status = response.statusCode();
        if (status >= 200 && status < 300) return;
        var failure = new ManagedAgentException("Kimi request failed", status, requestId(response), null);
        if (write && (status >= 500 || status == 408)) {
            throw new SubmissionUnknownException(sessionId, failure);
        }
        throw failure;
    }

    private JsonNode exchange(String path, JsonNode body, String sessionId) {
        boolean write = body != null;
        var builder = request(path).header("Accept", "application/json");
        if (write) {
            builder.header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body.toString()));
        }
        try {
            var response = http.send(builder.build(), HttpResponse.BodyHandlers.ofString());
            check(response, write, sessionId);
            return response.body().isBlank() ? JSON.createObjectNode() : JSON.readTree(response.body());
        } catch (com.fasterxml.jackson.core.JsonProcessingException failure) {
            if (write) throw new SubmissionUnknownException(sessionId, failure);
            throw new ManagedAgentException("Invalid Kimi response", 0, null, failure);
        } catch (IOException failure) {
            if (write) throw new SubmissionUnknownException(sessionId, failure);
            throw new ReadTransportException("Kimi response could not be read", failure);
        } catch (InterruptedException failure) {
            Thread.currentThread().interrupt();
            if (write) throw new SubmissionUnknownException(sessionId, failure);
            throw new ManagedAgentException("Kimi request interrupted", 0, null, failure);
        }
    }

    private static Session session(JsonNode node) {
        return new Session(node.path("id").asText(), node.path("status").asText(), node);
    }

    private static Event event(JsonNode node) {
        String type = node.path("type").asText();
        JsonNode payload = node.path("data");
        if (type.equals("session.status")) {
            String status = payload.path("status").asText();
            if (List.of("running", "idle", "terminated").contains(status)) type = "session.status_" + status;
        }
        return new Event(node.path("id").asText(null), type, payload, node);
    }

    private final class Beta implements BetaService {
        public ResourceService agents() { return id -> exchange("agents/" + encode(id), null, null); }
        public ResourceService environments() { return id -> exchange("environments/" + encode(id), null, null); }
        public SessionService sessions() { return new Sessions(); }
    }

    private final class Sessions implements SessionService {
        public Session create(SessionCreateParams params) {
            var body = JSON.createObjectNode().put("agent_id", params.agentId())
                    .put("environment_id", params.environmentId());
            if (params.title() != null) body.put("title", params.title());
            JsonNode response = exchange("sessions", body, null);
            if (response.path("id").asText().isBlank()) {
                throw new SubmissionUnknownException(null, new IOException("Session response has no ID"));
            }
            return session(response);
        }

        public Session retrieve(String sessionId) {
            return session(exchange("sessions/" + encode(sessionId), null, null));
        }

        public EventService events() { return new Events(); }
    }

    private final class Events implements EventService {
        public EventSendResult send(String sessionId, String text) {
            var body = JSON.createObjectNode();
            var message = body.putArray("events").addObject().put("type", "user.message");
            message.putObject("data").putArray("content").addObject()
                    .put("type", "text").put("text", Objects.requireNonNull(text, "text"));
            JsonNode response = exchange("sessions/" + encode(sessionId) + "/events", body, sessionId);
            String id = response.path("event_id").asText(null);
            return new EventSendResult(id == null ? List.of() : List.of(id));
        }

        public EventPage list(String sessionId, String pageToken) {
            String path = "sessions/" + encode(sessionId) + "/events?order=asc&page_size=100";
            if (pageToken != null) path += "&page_token=" + encode(pageToken);
            JsonNode response = exchange(path, null, null);
            if (!response.path("items").isArray()) {
                throw new ManagedAgentException("Kimi history response has no items array", 0, null, null);
            }
            List<Event> events = new ArrayList<>();
            response.path("items").forEach(node -> events.add(event(node)));
            return new EventPage(events, response.path("next_page_token").asText(null),
                    response.path("stream_cursor").asText(null));
        }

        public EventStream streamStreaming(String sessionId, String cursor) {
            String path = "sessions/" + encode(sessionId) + "/events/stream?cursor="
                    + encode(cursor == null ? "now" : cursor);
            try {
                var response = http.send(request(path).header("Accept", "text/event-stream").build(),
                        HttpResponse.BodyHandlers.ofInputStream());
                try {
                    check(response, false, sessionId);
                } catch (RuntimeException failure) {
                    response.body().close();
                    throw failure;
                }
                return new SseEventStream(response.body(), (kind, data, lastId) -> {
                    if (kind.equals("error")) throw new ManagedAgentException("Kimi event stream failed", 0, null, null);
                    JsonNode node = data.isEmpty() ? JSON.createObjectNode() : JSON.readTree(data);
                    if (kind.equals("control")) return new StreamFrame(null, node.path("cursor").asText(lastId));
                    return new StreamFrame(data.isEmpty() ? null : event(node), lastId);
                });
            } catch (IOException failure) {
                throw new ManagedAgentException("Kimi stream could not be opened", 0, null, failure);
            } catch (InterruptedException failure) {
                Thread.currentThread().interrupt();
                throw new ManagedAgentException("Kimi stream interrupted", 0, null, failure);
            }
        }
    }

}
