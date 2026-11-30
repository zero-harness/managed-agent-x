package io.zeroharness.managedagents.examples;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.zeroharness.managedagents.ManagedAgents;
import io.zeroharness.managedagents.redis.RedisRunRelay;
import io.zeroharness.managedagents.redis.RedisTurnWorker;
import redis.clients.jedis.JedisPooled;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.Executors;

/** Local demo: run the provider worker and one or more HTTP readers in separate processes. */
public final class RedisRelayDemo {
    private static final ObjectMapper JSON = new ObjectMapper();
    public static void main(String[] args) throws Exception {
        if (args.length < 2) throw new IllegalArgumentException("Expected start|recover|read|serve RUN_ID [text, cursor or port]");
        try (var redis = new JedisPooled(URI.create(System.getenv().getOrDefault("REDIS_URL", "redis://127.0.0.1:6379")))) {
            var run = new RedisRunRelay(redis, "example", args[1]);
            switch (args[0]) {
                case "read" -> {
                    for (var entry : run.read(args.length > 2 ? args[2] : "0-0").entries()) {
                        System.out.println(JSON.writeValueAsString(entry));
                    }
                }
                case "serve" -> {
                    int port = args.length > 2 ? Integer.parseInt(args[2]) : 8080;
                    var server = HttpServer.create(new InetSocketAddress("127.0.0.1", port), 0);
                    server.createContext("/events", exchange -> stream(run, exchange));
                    server.setExecutor(Executors.newCachedThreadPool());
                    server.start();
                    try { new java.util.concurrent.CountDownLatch(1).await(); }
                    finally { server.stop(0); }
                }
                case "start", "recover" -> {
                    String binding = System.getenv("MA_BINDING");
                    String name = System.getenv("MA_PROVIDER");
                    var provider = name == null ? null : ManagedAgents.Provider.valueOf(name.toUpperCase(java.util.Locale.ROOT));
                    String prefix = provider == null ? "MA_" : "MA_" + provider + "_";
                    String endpoint = System.getenv("MA_ENDPOINT");
                    if (endpoint == null || endpoint.isBlank()) endpoint = System.getenv(prefix + "ENDPOINT");
                    try (var client = ManagedAgents.connect(provider, endpoint, setting(prefix, "API_KEY"))) {
                        var worker = new RedisTurnWorker(run, client, binding);
                        if (args[0].equals("recover")) worker.recover();
                        else {
                            if (args.length != 3) throw new IllegalArgumentException("Pass one quoted input message");
                            worker.start(setting(prefix, "AGENT_ID"), setting(prefix, "ENVIRONMENT_ID"), args[2]);
                        }
                    }
                }
                default -> throw new IllegalArgumentException("Unknown relay command");
            }
        }
    }

    private static String setting(String prefix, String key) {
        return System.getenv().getOrDefault(prefix + key, System.getenv("MA_" + key));
    }

    private static void stream(RedisRunRelay run, HttpExchange exchange) throws IOException {
        try (exchange) {
            String cursor = exchange.getRequestHeaders().getFirst("Last-Event-ID");
            RedisRunRelay.Page page;
            try { page = run.read(cursor == null ? "0-0" : cursor); }
            catch (RuntimeException unavailable) {
                exchange.sendResponseHeaders(409, -1);
                return;
            }
            exchange.getResponseHeaders().set("Content-Type", "text/event-stream");
            exchange.getResponseHeaders().set("Cache-Control", "no-cache");
            exchange.sendResponseHeaders(200, 0);
            var out = exchange.getResponseBody();
            while (true) {
                for (var entry : page.entries()) {
                    String json = JSON.writeValueAsString(JSON.readTree(entry.data()));
                    String frame = "id: " + entry.id() + "\nevent: " + entry.type() + "\ndata: " + json + "\n\n";
                    out.write(frame.getBytes(StandardCharsets.UTF_8));
                    cursor = entry.id();
                }
                if (page.closed()) return;
                out.write(": keep-alive\n\n".getBytes(StandardCharsets.UTF_8));
                out.flush();
                try { Thread.sleep(250); }
                catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); return; }
                page = run.read(cursor == null ? "0-0" : cursor);
            }
        }
    }
}
