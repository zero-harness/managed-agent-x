package io.zeroharness.managedagents;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

/** Translates Bailian message envelopes while retaining the original event in Event.nativeEvent(). */
final class BailianEvents {
    private BailianEvents() {}

    static Event decode(JsonNode nativeEvent) {
        String type = nativeEvent.path("type").asText();
        JsonNode payload = nativeEvent;
        String role = nativeEvent.path("role").asText();
        switch (type) {
            case "session_status" -> {
                payload = nativeEvent.path("content").path(0).path("data");
                type = "session.status_" + payload.path("session_status").asText();
                JsonNode reason = payload.path("stop_reason");
                if (reason.path("pending_call_ids").isArray()) {
                    ObjectNode normalized = payload.deepCopy();
                    ((ObjectNode) normalized.get("stop_reason")).set("event_ids", reason.get("pending_call_ids"));
                    payload = normalized;
                }
            }
            case "message", "interrupt" -> {
                if (role.equals("user")) {
                    type = type.equals("message") ? "user.message" : "user.interrupt";
                    // Only history/stream echoes enter the reducer; the POST receipt is never an input anchor.
                    boolean pending = !nativeEvent.path("status").asText().equals("completed");
                    return new Event(nativeEvent.path("id").asText(null), type, payload, nativeEvent, pending);
                } else if (role.equals("assistant") && type.equals("message")) type = "agent.message";
            }
            case "error" -> type = "session.error";
            default -> { }
        }
        return new Event(nativeEvent.path("id").asText(null), type, payload, nativeEvent);
    }
}
