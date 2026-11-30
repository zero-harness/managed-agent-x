package io.zeroharness.managedagents.redis;

import io.zeroharness.managedagents.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import redis.clients.jedis.JedisPooled;
import redis.clients.jedis.exceptions.JedisDataException;
import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "relay.test.port", matches = "[0-9]+")
class RedisRelayTest {
    private final JedisPooled nodeA = connect();
    private final JedisPooled nodeB = connect();
    private final String id = UUID.randomUUID().toString();
    private final RedisRunRelay a = new RedisRunRelay(nodeA, "tenant/owner", id);
    private final RedisRunRelay b = new RedisRunRelay(nodeB, "tenant/owner", id);

    private static JedisPooled connect() {
        return new JedisPooled("127.0.0.1", Integer.getInteger("relay.test.port"));
    }

    @AfterEach void close() { nodeA.close(); nodeB.close(); }

    @Test void restartsFenceWritersAndKeepEachReadersCursorIndependent() throws Exception {
        var shortLease = new RedisRunRelay(nodeA, "tenant/owner", id, 300);
        var old = shortLease.claim("binding", "request").writer();
        old.bind("native-turn");
        assertEquals("busy", b.claim("binding", "request").status());
        assertThrows(JedisDataException.class, () -> b.claim("binding", "other"));
        assertThrows(JedisDataException.class, () -> b.claim("wrong-account", null));
        String first = old.publish("provider-id", "message", "1", false);
        old.renew();
        Thread.sleep(380);
        var claim = b.claim("binding", null);
        assertEquals("takeover", claim.status());
        assertEquals("native-turn", claim.reference());
        assertThrows(JedisDataException.class, () -> old.publish("late", "message", "2", false));
        assertThrows(JedisDataException.class, old::release);
        var writer = claim.writer();
        assertEquals(first, writer.publish("provider-id", "message", "1", false));
        assertThrows(JedisDataException.class, () -> writer.publish("provider-id", "message", "2", false));
        String last = writer.publish("outcome", "reply", "3", true);
        assertEquals(last, writer.publish("outcome", "reply", "3", true));
        writer.release();
        assertEquals("closed", a.claim("binding", "request").status());
        assertEquals(2, b.read("0-0").entries().size());
        assertEquals(last, a.read(first).entries().get(0).id());
        assertTrue(a.read(last).closed());
        assertTrue(a.read(last).entries().isEmpty());
        assertThrows(JedisDataException.class, () -> a.read("1-0"));
        assertThrows(JedisDataException.class, () -> new RedisRunRelay(nodeB, "other-tenant", id).read(first));
    }

    @Test void fullPageBeforeTerminalDoesNotCloseReaderEarly() {
        var writer = a.claim("bind", "input").writer();
        for (int i = 0; i < 64; i++) writer.publish("m" + i, "message", "1", false);
        writer.publish("end", "reply", "2", true);
        var first = b.read("0-0");
        assertEquals(64, first.entries().size());
        assertFalse(first.closed());
        assertTrue(b.read(first.entries().get(63).id()).closed());
    }

    private static final class LookupClient implements ManagedAgentClient {
        final AtomicInteger submits = new AtomicInteger();
        public String provider() { return "fixture"; }
        public BetaService beta() { throw new AssertionError("Lookup-only test double"); }
        public Set<Capability> capabilities() { return Set.of(Capability.TURN_LOOKUP); }
        public TextTurn submit(String agent, String env, String text) {
            submits.incrementAndGet();
            return new TextTurn("session", "input");
        }
        public TextTurn.Reply await(TextTurn turn, Duration timeout) {
            assertEquals("session", turn.sessionId());
            assertEquals("input", turn.inputId());
            return new TextTurn.Reply(SessionResult.State.COMPLETED, "fixture result", "end_turn");
        }
    }

    @Test void duplicateStartsAndRecoveryDoNotSendInputAgain() throws Exception {
        var client = new LookupClient();
        new RedisTurnWorker(a, client, "v1").start("agent", "env", "hello");
        var worker = new RedisTurnWorker(b, client, "v1");
        worker.start("agent", "env", "hello");
        worker.recover();
        assertEquals(1, client.submits.get());
        assertTrue(b.read("0-0").entries().get(0).data().contains("fixture result"));
    }

    @Test void lostAcknowledgementCannotTriggerSecondSubmission() throws Exception {
        a.claim("fixture/v1", "request").writer().release();
        var client = new LookupClient();
        new RedisTurnWorker(b, client, "v1").recover();
        assertEquals(0, client.submits.get());
        assertTrue(a.read("0-0").closed());
        assertTrue(a.read("0-0").entries().get(0).data().contains("UNKNOWN"));
    }

    @Test void savedTurnCanBeRecoveredWithoutOriginalProcess() throws Exception {
        var old = a.claim("fixture/v1", "request").writer();
        old.bind("{\"sessionId\":\"session\",\"inputId\":\"input\"}");
        old.release();
        var client = new LookupClient();
        new RedisTurnWorker(b, client, "v1").recover();
        assertEquals(0, client.submits.get());
        assertTrue(a.read("0-0").entries().get(0).data().contains("COMPLETED"));
    }
}
