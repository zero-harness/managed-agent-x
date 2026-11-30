package io.zeroharness.managedagents.redis;

import redis.clients.jedis.UnifiedJedis;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** Per-run Redis Streams journal. Supply a pooled Redis client owned by the application. */
public final class RedisRunRelay {
    private static final String SCRIPT;
    static {
        try (var in = RedisRunRelay.class.getResourceAsStream("relay.lua")) {
            SCRIPT = new String(Objects.requireNonNull(in).readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException error) { throw new UncheckedIOException(error); }
    }

    public record Entry(String id, String type, String data, boolean terminal) {}
    public record Page(boolean closed, List<Entry> entries) {}
    public record Claim(String status, String reference, Writer writer) {}

    private final UnifiedJedis redis;
    private final List<String> keys;
    private final int leaseMillis;

    public RedisRunRelay(UnifiedJedis redis, String scope, String runId) {
        this(redis, scope, runId, 15000);
    }

    public RedisRunRelay(UnifiedJedis redis, String scope, String runId, int leaseMillis) {
        this.redis = Objects.requireNonNull(redis);
        if (leaseMillis < 100 || leaseMillis > 3600000) throw new IllegalArgumentException("Invalid lease duration");
        this.leaseMillis = leaseMillis;
        String key = "max:relay:v1:{" + encode(scope) + "." + encode(runId) + "}";
        keys = List.of(key + ":state", key + ":events", key + ":lease");
    }

    private static String encode(String part) {
        if (part == null || part.isEmpty()) throw new IllegalArgumentException("Missing scope or run ID");
        return Base64.getUrlEncoder().withoutPadding().encodeToString(part.getBytes(StandardCharsets.UTF_8));
    }

    /** Only a new claim may submit input. A null fingerprint can only take over an existing run. */
    public Claim claim(String binding, String fingerprint) {
        if (binding == null || binding.isEmpty() || "".equals(fingerprint)) throw new IllegalArgumentException("Empty binding or fingerprint");
        String token = UUID.randomUUID().toString();
        var response = (List<?>) call("claim", token, binding, fingerprint == null ? "" : fingerprint,
                Integer.toString(leaseMillis));
        String status = (String) response.get(0);
        if (response.size() == 1) return new Claim(status, null, null);
        return new Claim(status, (String) response.get(1), new Writer(token));
    }

    private Object call(String... args) { return redis.eval(SCRIPT, keys, List.of(args)); }

    public final class Writer {
        private final String token;
        private Writer(String token) { this.token = token; }
        public void bind(String reference) { call("bind", token, reference); }
        public void renew() { call("renew", token, Integer.toString(leaseMillis)); }
        public void release() { call("release", token); }
        public String publish(String sourceId, String type, String data, boolean terminal) {
            return (String) call("publish", token, sourceId, type, data, terminal ? "1" : "0");
        }
    }

    public int leaseMillis() { return leaseMillis; }

    /** Read after the last delivered Redis ID. Multiple readers each receive the complete journal. */
    public Page read(String after) {
        var response = (List<?>) call("read", "", after);
        var entries = new ArrayList<Entry>();
        for (Object item : (List<?>) response.get(1)) {
            var record = (List<?>) item;
            var fields = (List<?>) record.get(1);
            entries.add(new Entry((String) record.get(0), (String) fields.get(1),
                    (String) fields.get(3), fields.get(5).equals("1")));
        }
        return new Page(response.get(0).equals("closed"), List.copyOf(entries));
    }
}
