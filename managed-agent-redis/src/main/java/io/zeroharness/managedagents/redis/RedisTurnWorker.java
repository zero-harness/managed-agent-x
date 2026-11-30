package io.zeroharness.managedagents.redis;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.zeroharness.managedagents.*;
import redis.clients.jedis.exceptions.JedisDataException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

/** Run on a worker executor, independently of the downstream HTTP connection. */
public final class RedisTurnWorker {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final RedisRunRelay relay;
    private final ManagedAgentClient client;
    private final String binding;

    public RedisTurnWorker(RedisRunRelay relay, ManagedAgentClient client, String binding) {
        this.relay = relay;
        this.client = client;
        if (binding == null || binding.isBlank()) throw new IllegalArgumentException("Missing deployment binding");
        this.binding = client.provider() + "/" + binding;
    }

    public void start(String agent, String environment, String text) throws InterruptedException {
        if (text == null || text.isBlank()) throw new IllegalArgumentException("Missing input text");
        drive(relay.claim(binding, fingerprint(agent, environment, text)), agent, environment, text);
    }

    /** Safe on any instance with the original provider configuration. Never submits a new input. */
    public void recover() throws InterruptedException {
        drive(relay.claim(binding, null), null, null, null);
    }

    private void drive(RedisRunRelay.Claim claim, String agent, String env, String text) throws InterruptedException {
        var writer = claim.writer();
        if (writer == null) return;
        var live = new AtomicReference<EventStream>();
        var heartbeat = Executors.newSingleThreadScheduledExecutor();
        var lost = new AtomicReference<RuntimeException>();
        long interval = relay.leaseMillis() / 3;
        heartbeat.scheduleWithFixedDelay(() -> {
            try {
                writer.renew();
            } catch (RuntimeException failure) {
                lost.set(failure);
                var stream = live.getAndSet(null);
                if (stream != null) stream.close();
                throw failure;
            }
        }, interval, interval, TimeUnit.MILLISECONDS);
        try {
            TextTurn turn;
            if (claim.status().equals("new")) {
                try {
                    turn = client.submit(agent, env, text);
                } catch (SubmissionUnknownException failure) {
                    var detail = JSON.createObjectNode().put("state", "UNKNOWN").put("stopReason", "submission_unknown");
                    if (failure.sessionId() != null) detail.put("sessionId", failure.sessionId());
                    writer.publish("outcome", "reply", detail.toString(), true);
                    return;
                } catch (ManagedAgentException rejected) {
                    writer.publish("outcome", "reply", JSON.createObjectNode().put("state", "FAILED")
                            .put("httpStatus", rejected.statusCode()).toString(), true);
                    return;
                }
                writer.bind(json(new TextTurn(turn.sessionId(), turn.inputId())));
            } else {
                if (claim.reference().isEmpty() || !client.capabilities().contains(ManagedAgentClient.Capability.TURN_LOOKUP)) {
                    unknown(writer, "upstream_recovery_unavailable");
                    return;
                }
                try {
                    turn = JSON.readValue(claim.reference(), TextTurn.class);
                } catch (JsonProcessingException failure) { throw new IllegalStateException("Invalid saved turn", failure); }
            }
            if (turn.initialReply() != null && turn.initialReply().state() != SessionResult.State.RUNNING) {
                finish(writer, turn.initialReply());
                return;
            }
            if (client.capabilities().contains(ManagedAgentClient.Capability.SESSION_EVENTS)) {
                try {
                    if (observe(turn, writer, live, lost)) return;
                } catch (ManagedAgentException disconnected) {
                    if (disconnected.statusCode() > 0 && disconnected.statusCode() < 500) throw disconnected;
                    // Recover complete output from the original turn when live observation is interrupted.
                }
            }
            while (true) {
                if (lost.get() != null) throw lost.get();
                var reply = client.await(turn, Duration.ofSeconds(2));
                if (reply.state() != SessionResult.State.RUNNING) {
                    finish(writer, reply);
                    return;
                }
            }
        } catch (JedisDataException failure) {
            String reason = failure.getMessage();
            if (reason == null || !reason.matches("(ERR )?(STREAM_FULL|EVENT_TOO_LARGE)")) throw failure;
            unknown(writer, "relay_capacity_exceeded");
        } catch (ManagedAgentException failure) {
            if (failure.statusCode() != 404 && failure.statusCode() != 410) throw failure;
            unknown(writer, "upstream_history_unavailable");
        } finally {
            heartbeat.shutdownNow();
            // A stale worker cannot release its successor's lease.
            if (lost.get() == null) writer.release();
        }
    }

    private boolean observe(TextTurn turn, RedisRunRelay.Writer writer, AtomicReference<EventStream> live,
                            AtomicReference<RuntimeException> lost) {
        var events = client.beta().sessions().events();
        var result = turn.inputId() == null ? SessionResult.forNewSession() : SessionResult.forInput(turn.inputId());
        try (var stream = SessionEvents.replayAndStream(events, turn.sessionId())) {
            live.set(stream);
            var frames = stream.stream().iterator();
            int messages = 0;
            while (true) {
                if (lost.get() != null) throw lost.get();
                if (!frames.hasNext()) return false;
                Event event = frames.next().event();
                if (event == null) continue;
                result.accept(event);
                var snapshot = result.snapshot();
                if (snapshot.messages().size() > messages) {
                    messages++;
                    writer.publish("message:" + event.id(), "message",
                            JSON.createObjectNode().put("text", event.text()).toString(), false);
                }
                if (snapshot.stopped()) {
                    finish(writer, new TextTurn.Reply(snapshot.state(), snapshot.text(),
                            snapshot.stopReason(), snapshot.blockingEventIds()));
                    return true;
                }
            }
        } finally { live.set(null); }
    }

    private static void unknown(RedisRunRelay.Writer writer, String reason) {
        finish(writer, new TextTurn.Reply(SessionResult.State.UNKNOWN, "", reason));
    }

    private static void finish(RedisRunRelay.Writer writer, TextTurn.Reply reply) {
        writer.publish("outcome", "reply", json(reply), true);
    }

    private static String json(Object value) {
        try { return JSON.writeValueAsString(value); }
        catch (JsonProcessingException e) { throw new IllegalArgumentException("Cannot encode relay data", e); }
    }

    private static String fingerprint(String... fields) {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (String value : fields) {
                byte[] bytes = value == null ? null : value.getBytes(StandardCharsets.UTF_8);
                digest.update(ByteBuffer.allocate(4).putInt(bytes == null ? -1 : bytes.length).array());
                if (bytes != null) digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException e) { throw new AssertionError(e); }
    }
}
