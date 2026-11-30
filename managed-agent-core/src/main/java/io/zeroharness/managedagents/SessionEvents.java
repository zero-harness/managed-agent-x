package io.zeroharness.managedagents;

import java.time.Duration;
import java.util.HashSet;
import java.util.Set;
import java.util.stream.Stream;

/** History recovery uses reads only; it never submits or restarts work. */
public final class SessionEvents {
    private SessionEvents() {}

    /** Polls durable history. Timeout returns the current snapshot and does not cancel remote work. */
    public static SessionResult.Snapshot await(ManagedAgentClient.EventService events, String sessionId,
                                                SessionResult result, Duration timeout) throws InterruptedException {
        if (timeout.isNegative()) throw new IllegalArgumentException("timeout must not be negative");
        long budget = timeout.toNanos();
        long start = System.nanoTime();
        Set<String> pages = new HashSet<>();
        String token = null;
        int failures = 0;
        while (true) {
            if (Thread.interrupted()) throw new InterruptedException();
            EventPage page;
            try {
                page = events.list(sessionId, token);
            } catch (ManagedAgentException failure) {
                if (Thread.interrupted()) throw new InterruptedException();
                long delay = 100_000_000L << failures;
                if (!failure.retryableRead() || ++failures >= 3
                        || budget - (System.nanoTime() - start) <= delay) throw failure;
                java.util.concurrent.TimeUnit.NANOSECONDS.sleep(delay);
                if (System.nanoTime() - start >= budget) throw failure;
                continue;
            }
            failures = 0;
            page.data().forEach(result::accept);
            token = page.nextPageToken();
            checkPage(pages, token);
            var snapshot = result.snapshot();
            long remaining = budget - (System.nanoTime() - start);
            // A zero wait means one full history pass with no polling or retries.
            if (token == null && snapshot.stopped()) return snapshot;
            if (remaining <= 0 && (budget != 0 || token == null)) return snapshot;
            if (token == null) {
                pages.clear();
                java.util.concurrent.TimeUnit.NANOSECONDS.sleep(Math.min(remaining, 250_000_000L));
                if (System.nanoTime() - start >= budget) return snapshot;
            }
        }
    }

    public static void readHistory(ManagedAgentClient.EventService events, String sessionId,
                                   SessionResult result) {
        Set<String> pages = new HashSet<>();
        String token = null;
        do {
            EventPage page = events.list(sessionId, token);
            page.data().forEach(result::accept);
            token = page.nextPageToken();
            checkPage(pages, token);
        } while (token != null);
    }

    private static void checkPage(Set<String> pages, String token) {
        if (token != null && !pages.add(token)) {
            throw new ManagedAgentException("Provider repeated a history page token", 0, null, null);
        }
    }

    /** Open live first, then read history and deduplicate the overlapping complete events. */
    public static EventStream replayAndStream(ManagedAgentClient.EventService events, String sessionId) {
        EventStream live = events.streamStreaming(sessionId);
        try {
            var history = new java.util.ArrayList<StreamFrame>();
            Set<String> pages = new HashSet<>();
            String token = null;
            do {
                EventPage page = events.list(sessionId, token);
                page.data().forEach(event -> history.add(new StreamFrame(event, null)));
                token = page.nextPageToken();
                checkPage(pages, token);
            } while (token != null);
            Set<String> seen = new HashSet<>();
            Stream<StreamFrame> merged = Stream.concat(history.stream(), live.stream()).filter(frame -> {
                if (frame.event() == null || frame.event().id() == null) return true;
                String type = frame.event().type();
                if (type.equals("event_start") || type.equals("event_delta") || type.equals("agent.delta")) return true;
                if (frame.event().pendingInput()) return true;
                return seen.add(frame.event().id());
            });
            return new EventStream() {
                public Stream<StreamFrame> stream() { return merged; }
                public void close() { live.close(); }
            };
        } catch (RuntimeException failure) {
            live.close();
            throw failure;
        }
    }
}
