package io.zeroharness.managedagents;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import okhttp3.*;
import okio.BufferedSink;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;

/** A provider-bound HTTP transport. Writes are single-use at both the SDK and transport layers. */
final class AgentHttp implements AutoCloseable {
    static final ObjectMapper JSON = new ObjectMapper();
    private static final MediaType JSON_TYPE = MediaType.get("application/json");
    private final OkHttpClient http = new OkHttpClient.Builder().followRedirects(false)
            .retryOnConnectionFailure(false).readTimeout(Duration.ofSeconds(30)).build();
    private final HttpUrl endpoint;
    private final Headers headers;

    AgentHttp(HttpUrl endpoint, Headers headers) {
        this.endpoint = endpoint;
        this.headers = headers;
    }

    Request.Builder request(HttpUrl url, String accept) {
        return new Request.Builder().url(url).headers(headers).header("Accept", accept);
    }

    HttpUrl path(String... segments) {
        var url = endpoint.newBuilder();
        for (String segment : segments) {
            if (segment == null || segment.isBlank() || segment.equals(".") || segment.equals("..")) {
                throw new IllegalArgumentException("Invalid resource ID");
            }
            url.addPathSegment(segment);
        }
        return url.build();
    }

    JsonNode json(HttpUrl url, ObjectNode body, String sessionId) {
        var builder = request(url, "application/json");
        if (body != null) {
            byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
            // Prevent transport follow-ups from replaying a write after a lost acknowledgement.
            builder.post(new RequestBody() {
                public boolean isOneShot() { return true; }
                public MediaType contentType() { return JSON_TYPE; }
                public long contentLength() { return bytes.length; }
                public void writeTo(BufferedSink sink) throws IOException { sink.write(bytes); }
            });
        }
        try (Response response = execute(builder.build(), sessionId)) {
            String content = response.body().string();
            if (body != null && content.isBlank()) return JSON.createObjectNode();
            JsonNode parsed = JSON.readTree(content);
            if (parsed == null || !parsed.isObject()) {
                var failure = invalid("Expected a JSON object");
                if (body != null) throw new SubmissionUnknownException(sessionId, failure);
                throw failure;
            }
            return parsed;
        } catch (JsonProcessingException failure) {
            if (body != null) throw new SubmissionUnknownException(sessionId, invalid("Invalid acknowledgement JSON"));
            throw invalid("Invalid history or resource JSON");
        } catch (IOException failure) {
            if (body != null) throw new SubmissionUnknownException(sessionId, failure);
            throw new ReadTransportException("Could not read response", failure);
        }
    }

    Response execute(Request request, String sessionId) {
        boolean write = request.body() != null;
        try {
            Response response = http.newCall(request).execute();
            if (response.isSuccessful()) return response;
            try (response) {
                int status = response.code();
                var failure = new ManagedAgentException("Managed Agent request failed", status,
                        response.header("x-request-id", response.header("request-id")), null);
                if (write && (status == 408 || status >= 500)) throw new SubmissionUnknownException(sessionId, failure);
                throw failure;
            }
        } catch (IOException failure) {
            if (write) throw new SubmissionUnknownException(sessionId, failure);
            throw new ReadTransportException("Could not reach Managed Agent endpoint", failure);
        }
    }

    private static ManagedAgentException invalid(String message) {
        return new ManagedAgentException(message, 0, null, null);
    }

    public void close() {
        http.dispatcher().cancelAll();
        http.connectionPool().evictAll();
        http.dispatcher().executorService().shutdown();
    }
}
