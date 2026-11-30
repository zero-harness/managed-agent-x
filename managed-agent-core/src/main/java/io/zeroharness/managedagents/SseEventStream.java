package io.zeroharness.managedagents;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Spliterator;
import java.util.Spliterators;
import java.util.function.Consumer;
import java.util.stream.Stream;
import java.util.stream.StreamSupport;

/** Incremental SSE framing shared by HTTP adapters. The decoder owns cursor semantics. */
public final class SseEventStream implements EventStream {
    private final InputStream body;
    private final BufferedReader reader;
    private boolean consumed;
    private String cursor;

    @FunctionalInterface
    public interface Decoder {
        StreamFrame decode(String kind, String data, String lastId) throws IOException;
    }

    private final Decoder decoder;

    public SseEventStream(InputStream body, Decoder decoder) {
        this.decoder = decoder;
        this.body = body;
        this.reader = new BufferedReader(new InputStreamReader(body, StandardCharsets.UTF_8));
    }

    public Stream<StreamFrame> stream() {
        if (consumed) throw new IllegalStateException("Event stream already consumed");
        consumed = true;
        var frames = new Spliterators.AbstractSpliterator<StreamFrame>(Long.MAX_VALUE, Spliterator.ORDERED) {
            public boolean tryAdvance(Consumer<? super StreamFrame> action) {
                String kind = "";
                StringBuilder data = new StringBuilder();
                boolean hasId = false;
                try {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        if (line.isEmpty()) {
                            if (data.isEmpty() && !hasId && !kind.equals("error")) {
                                kind = "";
                                continue;
                            }
                            StreamFrame frame = decoder.decode(kind, data.toString(), cursor);
                            cursor = frame.cursor();
                            action.accept(frame);
                            return true;
                        }
                        if (line.startsWith(":")) continue;
                        int colon = line.indexOf(':');
                        String field = colon < 0 ? line : line.substring(0, colon);
                        String value = colon < 0 ? "" : line.substring(colon + 1);
                        if (value.startsWith(" ")) value = value.substring(1);
                        switch (field) {
                            case "event" -> kind = value;
                            case "id" -> {
                                if (value.indexOf('\0') < 0) { cursor = value; hasId = true; }
                            }
                            case "data" -> {
                                if (!data.isEmpty()) data.append('\n');
                                data.append(value);
                            }
                            default -> { }
                        }
                    }
                    // A partial frame at EOF is discarded. Resume from the last delivered frame.
                    return false;
                } catch (IOException failure) {
                    throw new ManagedAgentException("Event stream disconnected", 0, null, failure);
                }
            }
        };
        return StreamSupport.stream(frames, false).onClose(this::close);
    }

    public void close() {
        try { body.close(); }
        catch (IOException failure) {
            throw new ManagedAgentException("Event stream could not be closed", 0, null, failure);
        }
    }
}
