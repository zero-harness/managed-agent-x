package io.zeroharness.managedagents;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class EndpointContractTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String SYNTHETIC = "fixture-only";

    @ParameterizedTest
    @CsvSource({
        "https://api.anthropic.com/, anthropic", "https://api.moonshot.cn/v1/, kimi",
        "https://agent-api.bigmodel.cn/api/agent/managed, zhipu", "https://ark.cn-beijing.volces.com/api/v3, ark",
        "https://api.catpaw.meituan.com/v1, catpaw", "https://api.qoder.com/api/v1/cloud, qoder",
        "https://api.openai.com/v1, openai", "https://generativelanguage.googleapis.com/v1beta, google",
        "https://demo.services.ai.azure.com/api/projects/p/agents/a/endpoint/protocols/openai, microsoft",
        "https://bedrock-agentcore.us-west-2.amazonaws.com, aws",
        "https://ws_example.cn-beijing.maas.aliyuncs.com/api/v1/agentstudio, bailian"
    })
    void identifiesOfficialEndpointsWithoutNetwork(String endpoint, String expected) {
        try (var client = ManagedAgents.connect(endpoint, expected.equals("aws") ? null : SYNTHETIC)) {
            assertEquals(expected, client.provider());
            var capabilities = client.capabilities();
            assertEquals(!expected.equals("aws"), capabilities.contains(ManagedAgentClient.Capability.TURN_LOOKUP));
            assertEquals(List.of("anthropic", "kimi", "catpaw", "zhipu", "ark", "bailian", "qoder").contains(expected),
                    capabilities.contains(ManagedAgentClient.Capability.SESSION_EVENTS));
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"https://api.anthropic.com.example.org", "https://api.anthropic.com/v1/messages",
        "https://api.qoder.com:444", "https://api.moonshot.cn/?credential=fixture-only",
        "https://fixture-only@api.moonshot.cn", "http://api.anthropic.com", "https://api.unknown.example",
        "https://api.qoder.com/%2e%2e", "https://api.qoder.com/api/v1/cloud#fixture-only"})
    void rejectsUnsupportedEndpointsWithoutEchoingInput(String endpoint) {
        var failure = assertThrows(IllegalArgumentException.class, () -> ManagedAgents.connect(endpoint, SYNTHETIC));
        assertFalse(failure.getMessage().contains(SYNTHETIC));
        assertThrows(IllegalArgumentException.class, () ->
                ManagedAgents.connect(ManagedAgents.Provider.KIMI, "https://api.anthropic.com", SYNTHETIC));
    }

    @ParameterizedTest
    @EnumSource(ManagedAgents.Provider.class)
    void blankInputIsRejectedBeforeAnyWrite(ManagedAgents.Provider provider) {
        String key = provider == ManagedAgents.Provider.AWS ? null : SYNTHETIC;
        try (var client = ManagedAgents.connect(provider, "http://127.0.0.1:1", key)) {
            for (String text : java.util.Arrays.asList(null, "", "  ")) {
                var error = assertThrows(IllegalArgumentException.class, () -> client.submit("agent", "env", text));
                assertEquals("Missing input text", error.getMessage());
            }
        }
    }

    @Test
    void openAiReadRetryRepeatsOnlyTheFailedItemsPage() throws Exception {
        var turnReads = new AtomicInteger();
        var firstPageReads = new AtomicInteger();
        var secondPageReads = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/agents/sessions/s/turns", ex -> {
            String body;
            if (ex.getRequestURI().getPath().endsWith("/turns")) {
                turnReads.incrementAndGet();
                body = """
                        {"data":[{"id":"t","status":"completed"}]}
                        """;
            } else if (!ex.getRequestURI().getQuery().contains("after=cursor")) {
                firstPageReads.incrementAndGet();
                body = """
                        {"data":[],"last_id":"cursor","has_more":true}
                        """;
            } else if (secondPageReads.incrementAndGet() == 1) {
                send(ex, 503, "application/json", "{}");
                return;
            } else {
                body = """
                        {"data":[{"role":"assistant","type":"message","content":[{"type":"output_text","text":"ok"}]}]}
                        """;
            }
            send(ex, 200, "application/json", body);
        });
        server.start();
        try (var client = ManagedAgents.connect(ManagedAgents.Provider.OPENAI,
                "http://127.0.0.1:" + server.getAddress().getPort(), SYNTHETIC)) {
            var reply = client.await(new TextTurn("s", null), Duration.ofSeconds(3));
            assertEquals(SessionResult.State.COMPLETED, reply.state());
            assertEquals("ok", reply.text());
            assertEquals(1, turnReads.get());
            assertEquals(1, firstPageReads.get());
            assertEquals(2, secondPageReads.get());
        } finally {
            server.stop(0);
        }
    }

    private static final String DOTTED_HISTORY = """
        {"data":[{"id":"input","type":"user.message","processed_at":"time"},
        {"id":"answer","type":"agent.message","content":[{"type":"text","text":"Hello"}]}],"next_page":"page:/2+"}
        """;
    private static final String BAILIAN_HISTORY = """
        {"data":[{"id":"input","role":"user","type":"message","status":"completed","created_at":"time"},
        {"id":"answer","role":"assistant","type":"message","content":[{"type":"text","text":"Hello"}]}],"next_page":"page:/2+"}
        """;
    private static final String DOTTED_STOP = """
        {"id":"stop","type":"session.status_idle","stop_reason":{"type":"end_turn"}}
        """.strip();
    private static final String BAILIAN_STOP = """
        {"id":"stop","type":"session_status","content":[{"type":"data","data":{"session_status":"idle",
        "stop_reason":{"type":"requires_action","pending_batch_id":"batch","pending_call_ids":["call"]}}}]}
        """.replace("\n", "");

    @ParameterizedTest
    @CsvSource({"ZHIPU,/api/agent/managed/v1", "ARK,/api/v3", "CATPAW,/v1", "QODER,/api/v1/cloud", "BAILIAN,/api/v1/agentstudio"})
    void runsOverLocalHttpAndRecoversOnlyTheOriginalInput(ManagedAgents.Provider provider, String base) throws Exception {
        boolean bailian = provider == ManagedAgents.Provider.BAILIAN;
        boolean catpaw = provider == ManagedAgents.Provider.CATPAW;
        boolean qoder = provider == ManagedAgents.Provider.QODER;
        AtomicInteger secondPageReads = new AtomicInteger();
        List<String> writes = new java.util.concurrent.CopyOnWriteArrayList<>();
        var handlerErrors = new java.util.concurrent.ConcurrentLinkedQueue<Throwable>();
        HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext(base + "/", ex -> {
            try {
                var headers = ex.getRequestHeaders();
                assertEquals(catpaw ? SYNTHETIC : null, headers.getFirst("x-api-key"));
                assertEquals(catpaw ? null : "Bearer " + SYNTHETIC, headers.getFirst("Authorization"));
                assertEquals(provider == ManagedAgents.Provider.ZHIPU ? "2026-05-26" : null, headers.getFirst("zai-version"));
                assertEquals(provider == ManagedAgents.Provider.ZHIPU ? "managed-agents-2026-09-22" : null, headers.getFirst("zai-beta"));
                String path = ex.getRequestURI().getPath().substring(base.length());
                String response;
                if (ex.getRequestMethod().equals("POST")) {
                    writes.add(path);
                    JsonNode body = JSON.readTree(ex.getRequestBody());
                    if (path.equals("/sessions")) {
                        assertEquals("env", body.path("environment_id").asText());
                        JsonNode agent = body.path("agent");
                        assertEquals("agent", (bailian ? agent.path("id") : agent).asText());
                        response = "{\"id\":\"s\",\"status\":\"idle\"}";
                    } else {
                        assertEquals("/sessions/s/events", path);
                        var input = body.path(bailian ? "input" : "events").get(0);
                        assertEquals(bailian ? "message" : "user.message", input.path("type").asText());
                        if (bailian) assertEquals("user", input.path("role").asText());
                        assertEquals("Hi", input.path("content").get(0).path("text").asText());
                        response = "{\"data\":[{\"id\":\"input\"}]}";
                    }
                } else if (path.endsWith("/stream")) {
                    assertEquals(qoder ? "previous-cursor" : null, headers.getFirst("Last-Event-ID"));
                    String frame = bailian ? BAILIAN_STOP : DOTTED_STOP;
                    send(ex, 200, "text/event-stream", "id: cursor-2\nevent: message\ndata: " + frame + "\n\n");
                    return;
                } else {
                    assertEquals("/sessions/s/events", path);
                    String query = ex.getRequestURI().getRawQuery();
                    assertTrue(query.contains("order=asc"));
                    if (!query.contains("page=")) response = bailian ? BAILIAN_HISTORY : DOTTED_HISTORY;
                    else {
                        assertTrue(java.net.URLDecoder.decode(query, StandardCharsets.UTF_8).contains("page=page:/2+"));
                        if (secondPageReads.incrementAndGet() == 1) {
                            send(ex, 503, "application/json", "{}");
                            return;
                        }
                        response = "{\"data\":[" + (bailian ? BAILIAN_STOP : DOTTED_STOP) + "]}";
                    }
                }
                send(ex, 200, "application/json", response);
            } catch (Throwable failure) {
                handlerErrors.add(failure);
                send(ex, 400, "application/json", "{}");
            }
        });
        server.start();
        try (var client = ManagedAgents.connect(provider, "http://127.0.0.1:" + server.getAddress().getPort() + base, SYNTHETIC)) {
            var sessions = client.beta().sessions();
            var session = sessions.create(new SessionCreateParams("agent", "env", "demo"));
            var events = sessions.events();
            String input = events.send(session.id(), "Hi").eventIds().get(0);
            try (var stream = events.streamStreaming(session.id(), qoder ? "previous-cursor" : null)) {
                var frame = stream.stream().findFirst().orElseThrow();
                assertEquals(qoder ? "cursor-2" : null, frame.cursor());
                assertEquals("session.status_idle", frame.event().type());
                if (bailian) assertEquals("batch", frame.event().nativeEvent().at("/content/0/data/stop_reason/pending_batch_id").asText());
            }
            var result = SessionEvents.await(events, session.id(), SessionResult.forInput(input), Duration.ofSeconds(5));
            assertEquals(bailian ? SessionResult.State.NEEDS_ACTION : SessionResult.State.COMPLETED, result.state());
            assertEquals(bailian ? List.of("call") : List.of(), result.blockingEventIds());
            assertEquals("Hello", result.text());
            assertEquals(2, secondPageReads.get());
            assertEquals(List.of("/sessions", "/sessions/s/events"), writes);
        } finally {
            server.stop(0);
            if (!handlerErrors.isEmpty()) throw new AssertionError("Fixture request mismatch", handlerErrors.peek());
        }
    }

    @ParameterizedTest
    @ValueSource(ints = {503, 408})
    void ambiguousWritesRemainSingleShotEvenIfServerSuggestsImmediateRetry(int status) throws Exception {
        AtomicInteger posts = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/sessions/s/events", ex -> {
            posts.incrementAndGet();
            ex.getResponseHeaders().set("Retry-After", "0");
            send(ex, status, "application/json", "{}");
        });
        server.start();
        try (var client = ManagedAgents.connect(ManagedAgents.Provider.CATPAW,
                "http://127.0.0.1:" + server.getAddress().getPort() + "/v1", SYNTHETIC)) {
            var failure = assertThrows(SubmissionUnknownException.class, () -> client.beta().sessions().events().send("s", "Hi"));
            assertEquals("s", failure.sessionId());
            assertEquals(status, failure.statusCode());
            assertEquals(1, posts.get());
        } finally {
            server.stop(0);
        }
    }

    private static void send(HttpExchange exchange, int status, String type, String content) throws IOException {
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", type);
        exchange.sendResponseHeaders(status, bytes.length);
        try (var out = exchange.getResponseBody()) { out.write(bytes); }
    }
}
