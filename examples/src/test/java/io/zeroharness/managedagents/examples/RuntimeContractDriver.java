package io.zeroharness.managedagents.examples;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.zeroharness.managedagents.*;
import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.time.Duration;

/** JSON Lines probe driven by contracts/runtime/check.py against its isolated provider server. */
public final class RuntimeContractDriver {
    public static void main(String[] args) throws Exception {
        var json = new ObjectMapper();
        var input = new BufferedReader(new InputStreamReader(System.in));
        for (String line; (line = input.readLine()) != null;) {
            var req = json.readTree(line);
            var out = json.createObjectNode();
            try (var client = ManagedAgents.connect(req.path("binding").asBoolean() ? null :
                    ManagedAgents.Provider.valueOf(req.get("provider").asText().toUpperCase(java.util.Locale.ROOT)),
                    req.get("endpoint").asText(), "fixture")) {
                if (req.path("reject").asBoolean()) throw new AssertionError("Unsupported endpoint accepted");
                if (req.path("binding").asBoolean()) {
                    out.put("provider", client.provider())
                            .put("history", client.capabilities().contains(ManagedAgentClient.Capability.SESSION_EVENTS))
                            .put("lookup", client.capabilities().contains(ManagedAgentClient.Capability.TURN_LOOKUP));
                } else if (req.path("two_turns").asBoolean()) {
                    var sessions = client.beta().sessions();
                    var session = sessions.create(new SessionCreateParams("agent", "env", null));
                    var texts = out.putArray("texts");
                    var turns = new java.util.ArrayList<TextTurn>();
                    for (String message : java.util.List.of("hello", "again")) {
                        var receipt = sessions.events().send(session.id(), message);
                        var turn = new TextTurn(session.id(), receipt.eventIds().get(0));
                        turns.add(turn);
                        texts.add(client.await(turn, Duration.ofSeconds(3)).text());
                    }
                    texts.add(client.await(turns.get(0), Duration.ofSeconds(3)).text());
                } else if (req.path("resources").asBoolean()) {
                    var beta = client.beta();
                    out.putArray("ids").add(beta.agents().retrieve("agent").path("id").asText())
                            .add(beta.environments().retrieve("env").path("id").asText()).add(beta.sessions().retrieve("s").id());
                } else if (req.path("stream").asBoolean()) {
                    var ids = out.putArray("events");
                    try (var stream = SessionEvents.replayAndStream(client.beta().sessions().events(), "s")) {
                        stream.stream().filter(f -> f.event() != null).forEach(f -> ids.add(f.event().id()));
                    }
                } else {
                    var turn = req.path("resume").asBoolean() ? new TextTurn(
                            "s", "i") : client.submit(req.get("agent").asText(), "env", "hello");
                    out.set("reply", json.valueToTree(client.await(turn, Duration.ofSeconds(3))));
                }
            } catch (IllegalArgumentException e) {
                if (!req.path("reject").asBoolean()) throw e;
                out.put("rejected", true);
            } catch (ManagedAgentException e) {
                out.put("error", e instanceof SubmissionUnknownException ? "unknown" : "request").put("status", e.statusCode());
                if (e instanceof SubmissionUnknownException unknown && unknown.sessionId() != null) out.put("session", unknown.sessionId());
            }
            System.out.println(json.writeValueAsString(out));
            System.out.flush();
        }
    }
}
