package io.zeroharness.managedagents;

import okhttp3.HttpUrl;
import software.amazon.awssdk.retries.StandardRetryStrategy;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.bedrockagentcore.BedrockAgentCoreAsyncClient;
import software.amazon.awssdk.services.bedrockagentcore.model.*;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import static io.zeroharness.managedagents.SessionResult.State.*;

final class AwsHarnessClient implements ManagedAgentClient {
    private final HttpUrl endpoint;

    AwsHarnessClient(HttpUrl endpoint) {
        this.endpoint = endpoint;
    }

    public String provider() { return "aws"; }

    public TextTurn submit(String arn, String environment, String text) throws InterruptedException {
        if (arn == null || !arn.matches("arn:(aws|aws-cn|aws-us-gov):bedrock-agentcore:[a-z0-9-]+:[0-9]{12}:harness/[A-Za-z0-9_-]+")) {
            throw new IllegalArgumentException("Expected an AgentCore harness ARN");
        }
        if (text == null || text.isBlank()) throw new IllegalArgumentException("Missing input text");
        String region = arn.split(":", 6)[3];
        if (endpoint.host().startsWith("bedrock-agentcore.") && !endpoint.host().startsWith("bedrock-agentcore." + region + ".")) {
            throw new IllegalArgumentException("Harness and endpoint regions differ");
        }
        var builder = BedrockAgentCoreAsyncClient.builder().region(Region.of(region)).endpointOverride(endpoint.uri())
                .overrideConfiguration(config -> config.retryStrategy(StandardRetryStrategy.builder().maxAttempts(1).build()).apiCallTimeout(Duration.ofMinutes(2)));
        String session = UUID.randomUUID().toString();
        var request = InvokeHarnessRequest.builder().harnessArn(arn).runtimeSessionId(session)
                .messages(HarnessMessage.builder().role("user").content(HarnessContentBlock.fromText(text)).build());
        var output = new StringBuilder();
        class Message {
            boolean assistant;
            String stop;
            final List<String> toolCalls = new ArrayList<>();
        }
        var message = new Message();
        var handler = InvokeHarnessResponseHandler.builder().subscriber(InvokeHarnessResponseHandler.Visitor.builder()
                .onMessageStart(event -> {
                    message.assistant = "assistant".equals(event.roleAsString());
                    message.stop = null;
                    message.toolCalls.clear();
                    output.setLength(0);
                })
                .onContentBlockStart(event -> {
                    if (message.assistant && event.start() != null && event.start().toolUse() != null) {
                        message.toolCalls.add(event.start().toolUse().toolUseId());
                    }
                })
                .onContentBlockDelta(event -> {
                    if (message.assistant && event.delta() != null && event.delta().text() != null) output.append(event.delta().text());
                })
                .onMessageStop(event -> message.stop = event.stopReasonAsString())
                .build()).build();
        try (var aws = builder.build()) {
            var invocation = aws.invokeHarness(request.build(), handler);
            try {
                invocation.get();
            } catch (InterruptedException interrupted) {
                invocation.cancel(true);
                Thread.currentThread().interrupt();
                throw new SubmissionUnknownException(session, interrupted);
            } catch (ExecutionException error) {
                Throwable cause = error.getCause();
                if (cause instanceof BedrockAgentCoreException rejected) {
                    var failure = new ManagedAgentException("AgentCore invocation failed", rejected.statusCode(), rejected.requestId(), null);
                    if (rejected.statusCode() >= 400 && rejected.statusCode() < 500 && rejected.statusCode() != 408) throw failure;
                    throw new SubmissionUnknownException(session, failure);
                }
                throw new SubmissionUnknownException(session, cause);
            }
        }
        if (message.stop == null || !message.assistant) {
            throw new SubmissionUnknownException(session, new IllegalStateException("No final assistant message stop"));
        }
        var state = switch (message.stop) {
            case "end_turn", "stop_sequence" -> COMPLETED;
            case "interrupted" -> TERMINATED;
            case "tool_use" -> NEEDS_ACTION;
            case "max_tokens", "max_iterations_exceeded", "max_output_tokens_exceeded", "malformed_tool_use",
                    "content_filtered", "malformed_model_output", "model_context_window_exceeded", "timeout_exceeded", "hook_stopped" -> FAILED;
            default -> UNKNOWN;
        };
        // With mixed tool blocks the stop reason alone does not identify every pending call.
        List<String> pending = List.of();
        if (state == NEEDS_ACTION && message.toolCalls.size() == 1) {
            String id = message.toolCalls.get(0);
            if (id != null && !id.isBlank()) pending = List.of(id);
        }
        return new TextTurn(session, null, new TextTurn.Reply(state, output.toString(), message.stop, pending));
    }

    public TextTurn.Reply await(TextTurn turn, Duration timeout) {
        if (timeout.isNegative()) throw new IllegalArgumentException("Negative timeout");
        if (turn.initialReply() == null) throw new UnsupportedOperationException("InvokeHarness has no durable turn result lookup");
        return turn.initialReply();
    }
}
