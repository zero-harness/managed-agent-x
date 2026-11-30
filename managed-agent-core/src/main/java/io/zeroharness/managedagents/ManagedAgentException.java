package io.zeroharness.managedagents;

public class ManagedAgentException extends RuntimeException {
    private final int statusCode;
    private final String requestId;

    public ManagedAgentException(String message, int statusCode, String requestId, Throwable cause) {
        super(message, cause);
        this.statusCode = statusCode;
        this.requestId = requestId;
    }

    boolean retryableRead() {
        return switch (statusCode) {
            case 408, 500, 502, 503, 504, 529 -> true;
            default -> this instanceof ReadTransportException;
        };
    }

    public int statusCode() { return statusCode; }
    public String requestId() { return requestId; }
}
