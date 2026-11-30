package io.zeroharness.managedagents;

import java.util.List;
import java.util.Objects;

/** A single submitted input in a fresh, exclusively owned session on the original endpoint/account. */
public record TextTurn(String sessionId, String inputId, Reply initialReply) {
    public TextTurn {
        if (sessionId == null || sessionId.isBlank()) throw new IllegalArgumentException("Missing session identifier");
    }

    static void requireText(String text) {
        if (text == null || text.isBlank()) throw new IllegalArgumentException("Missing input text");
    }

    public TextTurn(String sessionId, String inputId) {
        this(sessionId, inputId, null);
    }

    public record Reply(SessionResult.State state, String text, String stopReason, List<String> blockingEventIds) {
        public Reply {
            Objects.requireNonNull(state);
            blockingEventIds = List.copyOf(blockingEventIds);
        }

        public Reply(SessionResult.State state, String text, String reason) {
            this(state, text, reason, List.of());
        }
    }
}
