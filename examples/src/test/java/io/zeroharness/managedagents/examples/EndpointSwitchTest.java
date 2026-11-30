package io.zeroharness.managedagents.examples;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.zeroharness.managedagents.SessionResult;
import software.amazon.eventstream.HeaderValue;
import software.amazon.eventstream.Message;
import java.io.ByteArrayOutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import static org.junit.jupiter.api.Assertions.*;

class EndpointSwitchTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @ParameterizedTest
    @ValueSource(strings = {"OPENAI", "GOOGLE", "MICROSOFT"})
    void sameExampleSelectsNativeTurnProtocolAndReadsItsResult(String provider) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var errors = new AtomicReference<Throwable>();
        var writes = new AtomicInteger();
        var reads = new AtomicInteger();
        server.createContext("/", ex -> {
            try {
                String path = ex.getRequestURI().getPath();
                boolean post = ex.getRequestMethod().equals("POST");
                if (post) writes.incrementAndGet(); else reads.incrementAndGet();
                var input = post ? JSON.readTree(ex.getRequestBody()) : null;
                if (post) assertEquals("hello", input.path("input").asText());
                var headers = ex.getRequestHeaders();
                String response;
                switch (provider) {
                    case "OPENAI" -> {
                        assertEquals("agents=v1", headers.getFirst("OpenAI-Beta"));
                        assertEquals("Bearer fixture", headers.getFirst("Authorization"));
                        if (post) {
                            assertEquals("/custom/agents/sessions", path);
                            assertEquals("agent", input.path("agent_id").asText());
                            assertEquals("openai_hosted", input.at("/environment/type").asText());
                            response = "{\"id\":\"s\"}";
                        } else if (path.endsWith("/turns")) {
                            assertEquals("/custom/agents/sessions/s/turns", path);
                            response = "{\"data\":[{\"id\":\"t\",\"status\":\"completed\"}]}";
                        } else {
                            assertEquals("/custom/agents/sessions/s/turns/t/items", path);
                            if (!ex.getRequestURI().getQuery().contains("after=")) {
                                response = "{\"data\":[{\"role\":\"user\",\"type\":\"message\"}],\"has_more\":true,\"last_id\":\"cursor\"}";
                            } else response = "{\"data\":[" + assistantMessage() + "],\"has_more\":false}";
                        }
                    }
                    case "GOOGLE" -> {
                        assertEquals("fixture", headers.getFirst("x-goog-api-key"));
                        assertEquals("2026-05-20", headers.getFirst("Api-Revision"));
                        assertEquals(post ? "/custom/interactions" : "/custom/interactions/i", path);
                        if (post) {
                            assertEquals("agent", input.path("agent").asText());
                            assertTrue(input.path("background").asBoolean());
                        }
                        response = post ? "{\"id\":\"i\",\"status\":\"in_progress\"}" :
                                "{\"id\":\"i\",\"status\":\"completed\",\"steps\":[{\"type\":\"model_output\",\"content\":[{\"type\":\"text\",\"text\":\"ok\"}]}]}";
                    }
                    default -> {
                        assertEquals("Bearer fixture", headers.getFirst("Authorization"));
                        assertEquals("api-version=v1", ex.getRequestURI().getQuery());
                        assertEquals(post ? "/custom/responses" : "/custom/responses/r", path);
                        response = post ? "{\"id\":\"r\",\"status\":\"in_progress\"}" :
                                "{\"id\":\"r\",\"status\":\"completed\",\"output\":[" + assistantMessage() + "]}";
                    }
                }
                respond(ex, 200, "application/json", response.getBytes(StandardCharsets.UTF_8));
            } catch (Throwable failure) {
                errors.set(failure);
                respond(ex, 400, "application/json", "{}".getBytes(StandardCharsets.UTF_8));
            }
        });
        server.start();
        try {
            var config = profile(provider, server);
            var result = EndpointDemo.execute(new String[]{"hello"}, config::get);
            assertEquals(SessionResult.State.COMPLETED, result.state());
            assertEquals("ok", result.text());
            String id = switch (provider) { case "OPENAI" -> "s"; case "GOOGLE" -> "i"; default -> "r"; };
            assertEquals("ok", EndpointDemo.execute(new String[]{"resume", id}, config::get).text());
            assertEquals(1, writes.get());
            assertTrue(reads.get() >= 2);
        } finally {
            server.stop(0);
            if (errors.get() != null) throw new AssertionError(errors.get());
        }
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

    @ParameterizedTest
    @ValueSource(strings = {"OPENAI", "GOOGLE", "MICROSOFT"})
    void exampleReportsProviderPausesWithoutCompletingOrResubmitting(String provider) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var writes = new AtomicInteger();
        server.createContext("/", ex -> {
            String response;
            if (ex.getRequestMethod().equals("POST")) {
                writes.incrementAndGet();
                response = "{\"id\":\"s\",\"status\":\"in_progress\"}";
            } else if (provider.equals("GOOGLE")) {
                response = """
                        {"status":"requires_action","steps":[{"type":"function_call","id":"handled"},
                        {"type":"function_result","call_id":"handled"},{"type":"function_call","id":"pending"}]}
                        """;
            } else if (provider.equals("MICROSOFT")) {
                response = """
                        {"status":"completed","output":[{"type":"function_call","call_id":"pending"}]}
                        """;
            } else if (ex.getRequestURI().getPath().endsWith("/turns")) {
                response = """
                        {"data":[{"id":"t","status":"waiting"}]}
                        """;
            } else {
                response = """
                        {"status":"budget_reached"}
                        """;
            }
            respond(ex, 200, "application/json", response.getBytes(StandardCharsets.UTF_8));
        });
        server.start();
        try {
            var reply = EndpointDemo.execute(new String[]{"hello"}, profile(provider, server)::get);
            assertEquals(SessionResult.State.NEEDS_ACTION, reply.state());
            if (provider.equals("OPENAI")) {
                assertEquals("budget_reached", reply.stopReason());
                assertTrue(reply.blockingEventIds().isEmpty());
            } else {
                assertEquals(java.util.List.of("pending"), reply.blockingEventIds());
            }
            assertEquals(1, writes.get());
        } finally {
            server.stop(0);
        }
    }

    private static String assistantMessage() {
        return "{\"role\":\"assistant\",\"type\":\"message\",\"content\":[{\"type\":\"output_text\",\"text\":\"ok\"}]}";
    }

    private static Map<String, String> profile(String provider, HttpServer server) {
        return Map.of("MA_PROVIDER", provider, "MA_" + provider + "_AGENT_ID", "agent",
                "MA_" + provider + "_API_KEY", "fixture",
                "MA_" + provider + "_ENDPOINT", "http://127.0.0.1:" + server.getAddress().getPort() + "/custom");
    }

    @ParameterizedTest
    @CsvSource({"end_turn,COMPLETED", "tool_use,NEEDS_ACTION"})
    void awsExampleSignsInvokeHarnessAndReadsTheBinaryEventStream(String reason, String state) throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var errors = new AtomicReference<Throwable>();
        var writes = new AtomicInteger();
        server.createContext("/", ex -> {
            try {
                writes.incrementAndGet();
                assertEquals("/harnesses/invoke", ex.getRequestURI().getPath());
                assertTrue(ex.getRequestURI().getQuery().contains("harnessArn=arn:aws:bedrock-agentcore:us-west-2:"));
                assertTrue(ex.getRequestHeaders().getFirst("Authorization").startsWith("AWS4-HMAC-SHA256 Credential=fixture/"));
                assertEquals(36, ex.getRequestHeaders().getFirst("X-Amzn-Bedrock-AgentCore-Runtime-Session-Id").length());
                assertEquals("hello", JSON.readTree(ex.getRequestBody()).at("/messages/0/content/0/text").asText());
                var bytes = new ByteArrayOutputStream();
                frame(bytes, "messageStart", "{\"role\":\"assistant\"}");
                frame(bytes, "contentBlockDelta", "{\"contentBlockIndex\":0,\"delta\":{\"text\":\"aws-ok\"}}");
                if (reason.equals("tool_use")) {
                    frame(bytes, "contentBlockStart", """
                            {"contentBlockIndex":1,"start":{"toolUse":{"toolUseId":"pending","name":"lookup"}}}
                            """);
                }
                frame(bytes, "messageStop", "{\"stopReason\":\"" + reason + "\"}");
                respond(ex, 200, "application/vnd.amazon.eventstream", bytes.toByteArray());
            } catch (Throwable failure) {
                errors.set(failure);
                respond(ex, 400, "application/json", "{}".getBytes(StandardCharsets.UTF_8));
            }
        });
        server.start();
        try {
            // Isolate the SDK's default credential chain from the developer's environment and AWS profiles.
            var process = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(), "-cp",
                    System.getProperty("surefire.test.class.path"), EndpointDemo.class.getName(), "hello").redirectErrorStream(true);
            var env = process.environment();
            env.clear();
            env.put("AWS_ACCESS_KEY_ID", "fixture");
            env.put("AWS_SECRET_ACCESS_KEY", "fixture");
            env.put("AWS_EC2_METADATA_DISABLED", "true");
            env.put("MA_PROVIDER", "AWS");
            env.put("MA_AWS_ENDPOINT", "http://127.0.0.1:" + server.getAddress().getPort());
            env.put("MA_AWS_AGENT_ID", "arn:aws:bedrock-agentcore:us-west-2:123456789012:harness/fixture");
            var child = process.start();
            try {
                assertTrue(child.waitFor(30, TimeUnit.SECONDS));
                String output = new String(child.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
                assertEquals(0, child.exitValue(), output);
                assertTrue(output.contains("state=" + state) && output.contains("aws-ok"), output);
                if (reason.equals("tool_use")) assertTrue(output.contains("pending=[pending]"), output);
                assertEquals(1, writes.get());
            } finally {
                if (child.isAlive()) child.destroyForcibly();
            }
        } finally {
            server.stop(0);
            if (errors.get() != null) throw new AssertionError(errors.get());
        }
    }

    private static void frame(ByteArrayOutputStream out, String type, String body) {
        new Message(Map.of(":message-type", HeaderValue.fromString("event"), ":event-type", HeaderValue.fromString(type),
                ":content-type", HeaderValue.fromString("application/json")), body.getBytes(StandardCharsets.UTF_8)).encode(out);
    }

    private static void respond(HttpExchange ex, int code, String type, byte[] bytes) throws java.io.IOException {
        ex.getResponseHeaders().set("Content-Type", type);
        ex.sendResponseHeaders(code, bytes.length);
        try (var stream = ex.getResponseBody()) { stream.write(bytes); }
    }
}
