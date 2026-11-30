package io.zeroharness.managedagents;

import java.time.Duration;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;

/** One await call's time budget. Only idempotent reads belong inside read(). */
final class ReadPolling {
    private final long start = System.nanoTime();
    private final long budget;

    ReadPolling(Duration timeout) {
        if (timeout.isNegative()) throw new IllegalArgumentException("Negative timeout");
        budget = timeout.toNanos();
    }

    private long remaining() {
        return budget - (System.nanoTime() - start);
    }

    // A zero timeout requests one complete pass, including pagination.
    boolean stopBetweenPages() {
        return budget != 0 && remaining() <= 0;
    }

    boolean nextPoll() throws InterruptedException {
        long delay = Math.min(remaining(), TimeUnit.MILLISECONDS.toNanos(250));
        if (delay <= 0) return false;
        TimeUnit.NANOSECONDS.sleep(delay);
        return remaining() > 0;
    }

    <T> T read(Supplier<T> request) throws InterruptedException {
        for (int attempt = 1; ; attempt++) {
            if (Thread.interrupted()) throw new InterruptedException();
            try {
                return request.get();
            } catch (ManagedAgentException failure) {
                if (Thread.interrupted()) throw new InterruptedException();
                long delay = TimeUnit.MILLISECONDS.toNanos(100L * attempt);
                if (!failure.retryableRead() || attempt >= 3 || remaining() <= delay) throw failure;
                TimeUnit.NANOSECONDS.sleep(delay);
                if (remaining() <= 0) throw failure;
            }
        }
    }
}
