package io.zeroharness.managedagents.examples;

import io.zeroharness.managedagents.ManagedAgentClient;
import io.zeroharness.managedagents.ManagedAgents;
import io.zeroharness.managedagents.TextTurn;
import java.time.Duration;
import java.util.Locale;
import java.util.function.Function;

/** One command and one call path for every provider. */
public final class EndpointDemo {
    private EndpointDemo() {}

    public static void main(String[] args) throws InterruptedException {
        execute(args, System::getenv);
    }

    static TextTurn.Reply execute(String[] args, Function<String, String> config) throws InterruptedException {
        boolean resume = args.length > 1 && args[0].equals("resume");
        if (resume ? args.length > 3 : args.length != 1) {
            throw new IllegalArgumentException("Pass a quoted message, or: resume SESSION_ID [INPUT_ID]");
        }
        String providerName = config.apply("MA_PROVIDER");
        var provider = providerName == null || providerName.isBlank() ? null :
                ManagedAgents.Provider.valueOf(providerName.trim().toUpperCase(Locale.ROOT));
        String prefix = provider == null ? "MA_" : "MA_" + provider + "_";
        String endpoint = config.apply("MA_ENDPOINT");
        if (endpoint == null || endpoint.isBlank()) endpoint = config.apply(prefix + "ENDPOINT");
        if (endpoint == null || endpoint.isBlank()) throw new IllegalArgumentException("Set MA_ENDPOINT or " + prefix + "ENDPOINT");
        try (var client = ManagedAgents.connect(provider, endpoint, config.apply(prefix + "API_KEY"))) {
            if (resume && !client.capabilities().contains(ManagedAgentClient.Capability.TURN_LOOKUP)) {
                throw new UnsupportedOperationException("This adapter returns the result during submit. Save that result locally.");
            }
            var reply = resume
                    ? client.await(new TextTurn(args[1], args.length == 3 ? args[2] : null), Duration.ofMinutes(2))
                    : run(client, config.apply(prefix + "AGENT_ID"), config.apply(prefix + "ENVIRONMENT_ID"), args[0]);
            System.out.println("state=" + reply.state() + " stopReason=" + reply.stopReason());
            if (!reply.blockingEventIds().isEmpty()) System.out.println("pending=" + reply.blockingEventIds());
            System.out.println(reply.text());
            return reply;
        }
    }

    static TextTurn.Reply run(ManagedAgentClient client, String agent, String environment, String message)
            throws InterruptedException {
        var turn = client.submit(agent, environment, message);
        System.out.println("provider=" + client.provider() + " sessionId=" + turn.sessionId());
        if (turn.inputId() != null) System.out.println("inputEventId=" + turn.inputId());
        return client.await(turn, Duration.ofMinutes(2));
    }
}
