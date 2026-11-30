package io.zeroharness.managedagents;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SessionEventsTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    private Event event(String json) throws Exception {
        var node = JSON.readTree(json);
        return new Event(node.path("id").asText(), node.path("type").asText(), node, node);
    }

    @Test
    void queuedHistoryInputDoesNotHideProcessedLiveEcho() throws Exception {
        var queued = event("{\"id\":\"input\",\"type\":\"user.message\",\"processed_at\":null}");
        var processed = event("{\"id\":\"input\",\"type\":\"user.message\",\"processed_at\":\"2026-11-06T00:00:00Z\"}");
        var done = event("{\"id\":\"done\",\"type\":\"session.status_idle\",\"stop_reason\":{\"type\":\"end_turn\"}}");
        var open = new AtomicBoolean();
        var closed = new AtomicBoolean();
        var events = new ReadOnlyEvents() {
            public EventPage list(String sessionId, String token) {
                assertTrue(open.get(), "Open stream before reading history");
                return new EventPage(List.of(queued), null, null);
            }
            public EventStream streamStreaming(String sessionId, String cursor) {
                open.set(true);
                return new EventStream() {
                    public Stream<StreamFrame> stream() {
                        return Stream.of(new StreamFrame(processed, null), new StreamFrame(done, null));
                    }
                    public void close() { closed.set(true); }
                };
            }
        };
        var result = SessionResult.forInput("input");
        try (var stream = SessionEvents.replayAndStream(events, "session")) {
            stream.stream().forEach(frame -> result.accept(frame.event()));
        }
        assertEquals(SessionResult.State.COMPLETED, result.snapshot().state());
        assertTrue(closed.get());
    }

    @Test
    void zeroWaitTimeoutReturnsSnapshotWithoutSendingOrCancelling() throws Exception {
        var events = new ReadOnlyEvents() {
            public EventPage list(String sessionId, String token) {
                return new EventPage(List.of(), null, null);
            }
        };
        var snapshot = SessionEvents.await(events, "session", SessionResult.forInput("input"), Duration.ZERO);
        assertEquals(SessionResult.State.RUNNING, snapshot.state());
    }

    @Test
    void repeatedPageTokenFailsInsteadOfLoopingForever() {
        var events = new ReadOnlyEvents() {
            public EventPage list(String sessionId, String token) {
                return new EventPage(List.of(), "same-token", null);
            }
        };
        assertThrows(ManagedAgentException.class,
                () -> SessionEvents.readHistory(events, "session", SessionResult.forNewSession()));
    }

    @Test
    void errorWithoutRunningEventIsFailureAndLaterIdleCannotTurnItIntoSuccess() throws Exception {
        var result = SessionResult.forNewSession();
        result.accept(event("{\"id\":\"error\",\"type\":\"session.error\"}"));
        result.accept(event("{\"id\":\"idle\",\"type\":\"session.status_idle\",\"stop_reason\":{\"type\":\"end_turn\"}}"));
        assertEquals(SessionResult.State.FAILED, result.snapshot().state());
    }

    @Test
    void retriesOnlyTheFailedPageAndNeverResends() throws Exception {
        var tokens = new java.util.ArrayList<String>();
        var done = event("{\"id\":\"end\",\"type\":\"session.status_idle\",\"stop_reason\":{\"type\":\"end_turn\"}}");
        var start = event("{\"id\":\"start\",\"type\":\"session.status_running\"}");
        var events = new ReadOnlyEvents() {
            public EventPage list(String id, String token) {
                tokens.add(token);
                if (token == null) return new EventPage(List.of(start), "next", null);
                if (tokens.size() == 2) throw new ManagedAgentException("Unavailable", 503, null, null);
                return new EventPage(List.of(done), null, null);
            }
        };
        var snapshot = SessionEvents.await(events, "session", SessionResult.forNewSession(), Duration.ofSeconds(3));
        assertEquals(SessionResult.State.COMPLETED, snapshot.state());
        assertEquals(java.util.Arrays.asList(null, "next", "next"), tokens);
    }

    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.CsvSource({"401,1", "429,1", "503,3", "0,1"})
    void surfacesTheLastReadErrorWithinAttemptLimit(int status, int attempts) {
        var calls = new java.util.concurrent.atomic.AtomicInteger();
        var events = new ReadOnlyEvents() {
            public EventPage list(String id, String token) {
                calls.incrementAndGet();
                throw new ManagedAgentException("Read failed", status, "req", null);
            }
        };
        var failure = assertThrows(ManagedAgentException.class, () ->
                SessionEvents.await(events, "session", SessionResult.forInput("input"), Duration.ofSeconds(3)));
        assertEquals("req", failure.requestId());
        assertEquals(attempts, calls.get());
    }

    private abstract static class ReadOnlyEvents implements ManagedAgentClient.EventService {
        public EventSendResult send(String sessionId, String text) { throw new AssertionError("Recovery must not submit"); }
        public EventStream streamStreaming(String sessionId, String cursor) { throw new AssertionError("Unexpected stream"); }
    }
}
