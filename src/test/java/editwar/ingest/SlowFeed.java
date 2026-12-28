package editwar.ingest;

import com.fasterxml.jackson.databind.JsonNode;
import com.sun.net.httpserver.HttpServer;
import editwar.Ev;
import editwar.Json;

import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;

/**
 * A stand-in for Wikimedia's feed over a link of fixed speed. Each topic publishes one event every {@code everyMs};
 * the link carries one event every {@code sendMs}. Ids, resuming and one-topic-after-the-other replay follow what
 * the real server does.
 */
public final class SlowFeed implements AutoCloseable {
    final List<String> resumeIds = new CopyOnWriteArrayList<>();
    public final URI uri;
    private final HttpServer server;
    private final int topics;
    private final long everyMs;
    private final long sendMs;
    private final long publishDelayMs;

    public SlowFeed(int topics, long everyMs, long sendMs, long publishDelayMs) throws Exception {
        this.topics = topics;
        this.everyMs = everyMs;
        this.sendMs = sendMs;
        this.publishDelayMs = publishDelayMs;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.setExecutor(Executors.newCachedThreadPool(r -> {
            Thread t = new Thread(r);
            t.setDaemon(true);
            return t;
        }));
        server.createContext("/s", x -> {
            String id = x.getRequestHeaders().getFirst("Last-Event-ID");
            resumeIds.add(id == null ? "-" : id);
            x.sendResponseHeaders(200, 0);
            try (var out = x.getResponseBody()) {
                send(id, out);
            } catch (Exception ignored) { }
        });
        server.start();
        uri = URI.create("http://127.0.0.1:" + server.getAddress().getPort() + "/s");
    }

    /** An id that has read every topic up to the given time. */
    static String idAt(int topics, long ms) {
        List<String> parts = new ArrayList<>();
        for (int t = 0; t < topics; t++) parts.add(topic(t, "\"timestamp\":" + ms));
        return "[" + String.join(",", parts) + "]";
    }

    static long published(String json) {
        return Instant.parse(Json.tree(json).path("meta").path("dt").asText()).toEpochMilli();
    }

    private static String topic(int t, String position) {
        return "{\"topic\":\"codfw.topic-" + t + "\",\"partition\":0," + position + "}";
    }

    private long newest() { return (System.currentTimeMillis() - publishDelayMs) / everyMs * everyMs; }

    private void send(String resume, java.io.OutputStream out) throws Exception {
        long[] next = new long[topics];
        boolean[] read = new boolean[topics];
        JsonNode from = resume == null ? null : Json.tree(resume);
        for (int t = 0; t < topics; t++) {
            next[t] = from == null ? newest() : (from.get(t).path("timestamp").asLong() + everyMs - 1) / everyMs * everyMs;
        }
        long clear = System.currentTimeMillis();
        while (true) {
            int t = 0;
            while (t < topics && next[t] > newest()) t++;
            if (t == topics) {
                out.flush();
                Thread.sleep(1);
                continue;
            }
            clear = Math.max(clear, System.currentTimeMillis() - 50) + sendMs;
            long wait = clear - System.currentTimeMillis();
            if (wait >= 10) {                       // several events per packet, or small packets slow the test server
                out.flush();
                Thread.sleep(wait);
            }
            read[t] = true;
            long ts = next[t];
            next[t] += everyMs;
            List<String> parts = new ArrayList<>();
            for (int i = 0; i < topics; i++) {
                parts.add(topic(i, read[i] ? "\"timestamp\":" + (next[i] - everyMs + 1)
                        : from == null ? "\"offset\":-1" : "\"offset\":77"));
            }
            long n = ts / everyMs;
            out.write((":\n\nid: [" + String.join(",", parts) + "]\ndata: "
                    + Ev.create("enwiki", 1_000_000 + n % 100_000, "Filler " + n, n, 0, "User" + n, "s" + n, ts, "text")
                    + "\n\n").getBytes(StandardCharsets.UTF_8));
            if (sendMs >= 10) out.flush();
        }
    }

    @Override
    public void close() { server.stop(0); }
}
