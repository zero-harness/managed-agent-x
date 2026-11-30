package io.zeroharness.managedagents;

/** A read failed in transport before a usable reply was available. */
public final class ReadTransportException extends ManagedAgentException {
    public ReadTransportException(String message, Throwable cause) {
        super(message, 0, null, cause);
    }
}
