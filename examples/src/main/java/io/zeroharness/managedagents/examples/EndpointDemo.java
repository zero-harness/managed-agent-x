package io.zeroharness.managedagents.examples;

import io.zeroharness.managedagents.ManagedAgentClient;
import io.zeroharness.managedagents.ManagedAgents;
import io.zeroharness.managedagents.SessionCreateParams;
import io.zeroharness.managedagents.SessionEvents;
import io.zeroharness.managedagents.SessionResult;

import java.time.Duration;

/** Run a single text turn, or resume observing its durable history after a restart. */
public final class EndpointDemo {
    private EndpointDemo() {}

    public static void main(String[] args) throws InterruptedException {
        if (!(args.length == 1 || args.length == 3 && args[0].equals("resume"))) {
            throw new IllegalArgumentException("Pass one quoted message, or: resume SESSION_ID INPUT_EVENT_ID");
        }
        try (var client = ManagedAgents.connect(required("MA_ENDPOINT"), required("MA_API_KEY"))) {
            var result = args.length == 1
                    ? run(client, new SessionCreateParams(required("MA_AGENT_ID"), required("MA_ENVIRONMENT_ID"), null), args[0])
                    : SessionEvents.await(client.beta().sessions().events(), args[1], SessionResult.forInput(args[2]),
                            Duration.ofMinutes(2));
            System.out.println("state=" + result.state() + " stopReason=" + result.stopReason());
            if (!result.blockingEventIds().isEmpty()) System.out.println("pending=" + result.blockingEventIds());
            System.out.println(result.text());
        }
    }

    static SessionResult.Snapshot run(ManagedAgentClient client, SessionCreateParams settings, String message)
            throws InterruptedException {
        var sessions = client.beta().sessions();
        var session = sessions.create(settings);
        System.out.println("provider=" + client.provider() + " sessionId=" + session.id());
        var events = sessions.events();
        var accepted = events.send(session.id(), message);
        System.out.println("inputEventIds=" + accepted.eventIds());
        // The no-ID fallback is safe here because this example owns a fresh session with one input.
        var turn = accepted.eventIds().isEmpty() ? SessionResult.forNewSession()
                : SessionResult.forInput(accepted.eventIds().get(0));
        return SessionEvents.await(events, session.id(), turn, Duration.ofMinutes(2));
    }

    private static String required(String name) {
        String value = System.getenv(name);
        if (value == null || value.isBlank()) throw new IllegalArgumentException("Set " + name);
        return value;
    }
}
