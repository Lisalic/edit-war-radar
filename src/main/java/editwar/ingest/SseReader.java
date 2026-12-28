package editwar.ingest;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/** Reads complete {@code message} events from a server-sent event stream; heartbeats and other events are skipped. */
final class SseReader implements AutoCloseable {
    /** @param id the last id the server has sent, which a later request can resume from; may be null */
    record Message(String id, String data) {}

    private final BufferedReader in;
    private final Runnable onLine;
    private String id;

    /** @param onLine called for every line received, heartbeats included */
    SseReader(InputStream in, Runnable onLine) {
        this.in = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8), 1 << 16);
        this.onLine = onLine;
    }

    /** The next message, or null at the end of the stream. A message cut off by the end is dropped. */
    Message next() throws IOException {
        StringBuilder data = new StringBuilder();
        String type = "message";
        for (String line; (line = in.readLine()) != null; ) {
            onLine.run();
            if (line.isEmpty()) {
                if (!data.isEmpty() && type.equals("message")) return new Message(id, data.toString());
                data.setLength(0);
                type = "message";
            } else if (line.startsWith("data:")) {
                if (!data.isEmpty()) data.append('\n');
                data.append(line, line.startsWith("data: ") ? 6 : 5, line.length());
            } else if (line.startsWith("event:")) {
                type = line.substring(6).strip();
            } else if (line.startsWith("id:") && line.indexOf('\0') < 0) {
                id = line.substring(3).strip();
            }
        }
        return null;
    }

    @Override
    public void close() throws IOException { in.close(); }
}
