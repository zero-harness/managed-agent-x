package io.zeroharness.managedagents.examples;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.zeroharness.managedagents.SessionResult;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class EndpointSwitchTest {

    @ParameterizedTest
    @ValueSource(strings = {"OPENAI", "GOOGLE", "MICROSOFT", "AWS"})
    void rejectsTextOnlyProfilesBeforeAnyRequest(String provider) {
        var config = Map.of("MA_PROVIDER", provider, "MA_ENDPOINT", "http://127.0.0.1:1",
                "MA_" + provider + "_API_KEY", "fixture");
        assertThrows(IllegalArgumentException.class, () -> EndpointDemo.execute(new String[]{"hello"}, config::get));
    }

    @ParameterizedTest
    @ValueSource(strings = {"ANTHROPIC", "KIMI", "CATPAW", "ZHIPU", "ARK", "QODER", "BAILIAN"})
    void sameExampleSelectsSessionEventProvider(String provider) throws Exception {
        boolean kimi = provider.equals("KIMI");
        boolean bailian = provider.equals("BAILIAN");
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var writes = new AtomicInteger();
        server.createContext("/v1/sessions", ex -> {
            String response;
            if (ex.getRequestMethod().equals("POST")) {
                writes.incrementAndGet();
                if (ex.getRequestURI().getPath().endsWith("/events")) {
                    response = kimi ? "{\"event_id\":\"input\"}" : "{\"data\":[{\"id\":\"input\",\"type\":\"user.message\"}]}";
                } else response = "{\"id\":\"s\",\"status\":\"idle\",\"type\":\"session\"}";
            } else if (bailian) {
                response = """
                        {"data":[{"id":"input","role":"user","type":"message","status":"completed"},
                        {"id":"m","role":"assistant","type":"message","content":[{"type":"text","text":"ok"}]},
                        {"id":"e","type":"session_status","content":[{"data":{"session_status":"idle","stop_reason":{"type":"end_turn"}}}]}]}
                        """;
            } else if (kimi) {
                response = """
                        {"items":[{"id":"input","type":"user.message","processed_at":"time","data":{}},
                        {"id":"m","type":"agent.message","data":{"content":[{"type":"text","text":"ok"}]}},
                        {"id":"e","type":"session.status","data":{"status":"idle","stop_reason":{"type":"end_turn"}}}]}
                        """;
            } else {
                response = """
                        {"data":[{"id":"input","type":"user.message","processed_at":"2026-11-01T00:00:00Z"},
                        {"id":"m","type":"agent.message","content":[{"type":"text","text":"ok"}]},
                        {"id":"e","type":"session.status_idle","stop_reason":{"type":"end_turn"}}]}
                        """;
            }
            respond(ex, 200, "application/json", response.getBytes(StandardCharsets.UTF_8));
        });
        server.start();
        try {
            var config = new java.util.HashMap<>(profile(provider, server));
            config.put("MA_ENDPOINT", "http://127.0.0.1:" + server.getAddress().getPort() + "/v1");
            config.put("MA_" + provider + "_ENVIRONMENT_ID", "env");
            var reply = EndpointDemo.execute(new String[]{"hello"}, config::get);
            assertEquals(SessionResult.State.COMPLETED, reply.state());
            assertEquals("ok", reply.text());
            assertEquals(2, writes.get()); // Create session, then submit one input.
        } finally {
            server.stop(0);
        }
    }

    private static Map<String, String> profile(String provider, HttpServer server) {
        return Map.of("MA_PROVIDER", provider, "MA_" + provider + "_AGENT_ID", "agent",
                "MA_" + provider + "_API_KEY", "fixture",
                "MA_" + provider + "_ENDPOINT", "http://127.0.0.1:" + server.getAddress().getPort() + "/custom");
    }

    private static void respond(HttpExchange ex, int code, String type, byte[] bytes) throws java.io.IOException {
        ex.getResponseHeaders().set("Content-Type", type);
        ex.sendResponseHeaders(code, bytes.length);
        try (var stream = ex.getResponseBody()) { stream.write(bytes); }
    }
}
