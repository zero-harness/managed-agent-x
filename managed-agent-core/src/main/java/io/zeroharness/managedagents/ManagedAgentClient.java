package io.zeroharness.managedagents;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Set;

/** Runtime subset of the Anthropic Managed Agents resource API. */
public interface ManagedAgentClient extends AutoCloseable {
    enum Capability {
        /** The adapter implements beta().sessions() and its event operations. */
        SESSION_EVENTS,
        /** Await a fresh, exclusive text turn on its original binding using its saved identifiers. */
        TURN_LOOKUP
    }

    String provider();

    /** Optional operations implemented by this adapter. Account permissions are checked by the provider. */
    default Set<Capability> capabilities() { return Set.of(); }

    default BetaService beta() {
        throw new UnsupportedOperationException(provider() + " exposes text turns through submit and await");
    }

    /** Submit once. Each call starts a fresh text conversation. */
    default TextTurn submit(String agentId, String environmentId, String text) throws InterruptedException {
        TextTurn.requireText(text);
        var sessions = beta().sessions();
        var session = sessions.create(new SessionCreateParams(agentId, environmentId, null));
        var receipt = sessions.events().send(session.id(), text);
        return new TextTurn(session.id(), receipt.eventIds().isEmpty() ? null : receipt.eventIds().get(0));
    }

    /** Observe a submitted turn using the same account and endpoint. */
    default TextTurn.Reply await(TextTurn turn, java.time.Duration timeout) throws InterruptedException {
        if (timeout.isNegative()) throw new IllegalArgumentException("Negative timeout");
        if (turn.initialReply() != null && turn.initialReply().state() != SessionResult.State.RUNNING) {
            return turn.initialReply();
        }
        var result = turn.inputId() == null ? SessionResult.forNewSession() : SessionResult.forInput(turn.inputId());
        var reply = SessionEvents.await(beta().sessions().events(), turn.sessionId(), result, timeout);
        return new TextTurn.Reply(reply.state(), reply.text(), reply.stopReason(), reply.blockingEventIds());
    }

    @Override
    default void close() {}

    interface BetaService {
        ResourceService agents();
        ResourceService environments();
        SessionService sessions();
    }

    /** v0.1 consumes prebuilt resources; provisioning remains provider-specific. */
    interface ResourceService {
        JsonNode retrieve(String id);
    }

    interface SessionService {
        Session create(SessionCreateParams params);
        Session retrieve(String sessionId);
        EventService events();
    }

    interface EventService {
        /** Sends once. An ambiguous write failure must never be retried automatically. */
        EventSendResult send(String sessionId, String text);
        EventPage list(String sessionId, String pageToken);

        default EventPage list(String sessionId) {
            return list(sessionId, null);
        }

        EventStream streamStreaming(String sessionId, String cursor);

        default EventStream streamStreaming(String sessionId) {
            return streamStreaming(sessionId, null);
        }
    }
}
