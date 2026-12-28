package editwar.radar;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;

import java.io.BufferedWriter;
import java.io.PrintStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.function.ToDoubleFunction;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** scripts/simulate_day.sh: two simulated days of recorded traffic, sampled every simulated hour. */
class SimulatedDayTest {
    @TempDir Path dir;

    /**
     * The short version, on made-up thinned traffic: 100 simulated hours, past the 24 h the board keeps and the 72 h
     * the window stores keep. Fails if anything stops being forgotten.
     */
    @Test
    void thinnedTrafficStopsGrowingPastTheWindows() throws Exception {
        DaySim sim = new DaySim(madeUpHour());
        List<DaySim.Sample> s = sim.run(dir, 100, DaySim.HOUR, x -> { });
        DaySim.Restart r = sim.restart(DaySim.HOUR);
        sim.close();
        assertTrue(s.get(99).wars() > 0 && s.get(99).pairWindows() > 0, "the traffic must reach the detector");
        same(s, 30, "articles", x -> x.articles());
        same(s, 30, "tracked", x -> x.tracked());
        same(s, 30, "state file bytes", x -> x.stateBytes());
        same(s, 30, "page histories", x -> x.histories());
        same(s, 76, "pair windows", x -> x.pairWindows());
        same(s, 76, "reverter windows", x -> x.soloWindows());
        same(s, 76, "alert dedup entries", x -> x.dedup());
        assertTrue(r.missing().isEmpty(), "articles lost on restart");
        assertEquals(r.wars(), r.warsAfter());
    }

    /** Thirty articles in an hour: each has one undone edit, every fourth goes back and forth. */
    private static DaySim.Recording madeUpHour() {
        long t0 = editwar.Ev.T0;
        List<String> lines = new ArrayList<>();
        for (int page = 1; page <= 30; page++) {
            long at = t0 + page * 119_000L;
            long first = page * 100L;
            String title = "Page " + page;
            lines.add(line(at, editwar.Ev.create("enwiki", page, title, first, 0, "Ann", "aaaa" + first, at, "text")));
            int undos = page % 4 == 0 ? 4 : 1;
            for (int i = 1; i <= undos; i++) {
                long ts = at + i * 1000L;
                String by = i % 2 == 1 ? "Bob" : "Ann", other = i % 2 == 1 ? "Ann" : "Bob";
                lines.add(line(ts, editwar.Ev.tags("enwiki", page, title, first + i, first + i - 1, by, "bbbb" + (first + i),
                        ts, "Undid revision " + (first + i - 1) + " by [[Special:Contributions/" + other + "|" + other + "]]",
                        List.of("mw-undo"), List.of())));
                lines.add(line(ts, editwar.Ev.tags("enwiki", page, title, first + i - 1, Math.max(0, first + i - 2), other,
                        (i == 1 ? "aaaa" : "bbbb") + (first + i - 1), ts - 1000, "text", List.of("mw-reverted"), List.of())));
            }
        }
        lines.sort(java.util.Comparator.comparing(l -> Long.parseLong(l.substring(0, l.indexOf('\t')))));
        return lines::forEach;
    }

    private static String line(long ingest, String json) {
        return ingest + "\t" + json.length() + "\t" + json;
    }

    /** Average of the last five hours against five hours from {@code from}: at most 10% apart. */
    private static void same(List<DaySim.Sample> s, int from, String name, ToDoubleFunction<DaySim.Sample> f) {
        double early = s.subList(from - 1, from + 4).stream().mapToDouble(f).average().orElseThrow();
        double late = s.subList(95, 100).stream().mapToDouble(f).average().orElseThrow();
        assertEquals(early, late, early * 0.1, name + " still changes after hour " + from);
    }

    @Test
    @EnabledIfSystemProperty(named = "ew.sim.hours", matches = "\\d+")
    void recordedTrafficForSimulatedDays() throws Exception {
        int hours = Integer.getInteger("ew.sim.hours");
        String name = System.getProperty("ew.sim.name", "simulated-day");
        long step = Long.getLong("ew.sim.stepMs", 300_000L);
        Path out = Path.of(System.getProperty("ew.sim.out"));
        Path data = Path.of(System.getProperty("ew.sim.data"));
        List<Path> raw;
        try (var s = Files.list(Path.of(System.getProperty("ew.sim.raw", "data/raw")))) {
            raw = s.filter(f -> f.getFileName().toString().matches("stream-.*\\.jsonl\\.gz")).sorted().toList();
        }
        if (!Files.exists(data)) DaySim.prepare(raw, data);
        String[] counts = Files.readString(data.resolveSibling(data.getFileName() + ".count")).split(" ");
        PrintStream console = System.out;
        DaySim sim = new DaySim(DaySim.file(data));
        double baseline = DaySim.heapAfterGcMb();
        Files.createDirectories(out);
        List<String> txt = new ArrayList<>();
        txt.add("simulated (not a real run of that length): " + hours + " h from " + raw.size() + " recordings repeated every "
                + sim.span / 1000 + " s");
        txt.add("input: " + counts[0] + " recorded events, " + counts[1] + " kept (Wikipedia revision-create and "
                + "revision-tags-change; other projects, recentchange and canary events are only counted by the engine and "
                + "hold nothing). Kept events carry the fields EventParser reads, padded to their original length.");
        txt.add("pages keeping id and title across repeats: " + DaySim.PERSISTENT_PERCENT + "%; editors differ per repeat");
        txt.add("engine clock step " + step / 1000 + " s (publish, prune, save at most once a step); API budget exact");
        txt.add(String.format("heap after GC before the engine started (the harness's own index): %.1f MB", baseline));
        List<DaySim.Sample> samples;
        try (BufferedWriter csv = Files.newBufferedWriter(out.resolve(name + ".csv"))) {
            csv.write(DaySim.Sample.HEADER + "\n");
            samples = sim.run(dir, hours, step, s -> {
                try {
                    csv.write(s.csv() + "\n");
                    csv.flush();
                    console.println("sim " + s.csv());
                    if (Boolean.getBoolean("ew.sim.histo") && (s.hour() == 24 || s.hour() == 48)) histogram(out, s.hour());
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
        }
        List<String> miss = new ArrayList<>();
        if (hours >= 48) {
            flat(txt, miss, samples, "heap after GC (MB)", DaySim.Sample::heapMb);
            flat(txt, miss, samples, "state file (bytes)", s -> s.stateBytes());
            flat(txt, miss, samples, "articles", s -> s.articles());
        }
        if (hours >= 96) {
            plateau(txt, miss, samples, "heap after GC (MB)", DaySim.Sample::heapMb);
            plateau(txt, miss, samples, "pair windows", x -> x.pairWindows());
            plateau(txt, miss, samples, "reverter windows", x -> x.soloWindows());
        }
        DaySim.Restart r = sim.restart(DaySim.HOUR);
        sim.close();
        txt.add("restart from the full state: open " + r.openMs() + " ms, articles " + r.articles() + " -> "
                + r.articlesAfter() + " (missing " + r.missing().size() + ", added " + r.added().size() + "), wars "
                + r.wars().size() + " -> " + r.warsAfter().size() + ", reverts counted in one more simulated hour: "
                + r.revertsAfterMoreEvents());
        var lost = new java.util.TreeSet<>(r.wars());
        lost.removeAll(r.warsAfter());
        var gained = new java.util.TreeSet<>(r.warsAfter());
        gained.removeAll(r.wars());
        if (!lost.isEmpty() || !gained.isEmpty()) txt.add("wars lost on restart " + lost + ", gained " + gained);
        txt.add(miss.isEmpty() ? "flatness: met" : "flatness: MISSED for " + String.join(", ", miss));
        Files.write(out.resolve(name + ".txt"), header(txt));
        txt.forEach(console::println);
        assertTrue(r.openMs() < 30_000, "restart took " + r.openMs() + " ms");
        assertEquals(r.articles(), r.articlesAfter());
        assertTrue(r.missing().isEmpty(), "articles lost on restart");
        assertEquals(r.wars(), r.warsAfter());
        assertTrue(r.revertsAfterMoreEvents() > 0);
        assertTrue(miss.isEmpty(), "not flat after hour 24: " + miss);
    }

    /** The window stores keep 72 h, so this compares hours 76-80 with the last five. */
    private static void plateau(List<String> txt, List<String> miss, List<DaySim.Sample> s, String name,
                                ToDoubleFunction<DaySim.Sample> f) {
        double early = s.subList(75, 80).stream().mapToDouble(f).average().orElseThrow();
        double late = s.subList(s.size() - 5, s.size()).stream().mapToDouble(f).average().orElseThrow();
        double change = 100 * (late / early - 1);
        txt.add(String.format("%s after the 72 h retention: hours 76-80 %.1f, last five %.1f, change %+.1f%%", name,
                early, late, change));
        if (Math.abs(change) > 3) miss.add(name + " after hour 76");
    }

    private static List<String> header(List<String> body) {
        List<String> out = new ArrayList<>();
        out.add("command: " + System.getProperty("ew.sim.command", "mvn test -Dtest=SimulatedDayTest"));
        out.add("date: " + java.time.ZonedDateTime.now().withNano(0));
        out.add("machine: " + System.getProperty("ew.sim.machine", System.getProperty("os.name") + " " + System.getProperty("os.arch")));
        out.add("jvm: " + System.getProperty("java.version") + " " + java.lang.management.ManagementFactory.getRuntimeMXBean().getInputArguments()
                .stream().filter(a -> a.startsWith("-X")).toList());
        out.addAll(body);
        return out;
    }

    private static void histogram(Path out, int hour) throws Exception {
        new ProcessBuilder(System.getProperty("java.home") + "/bin/jcmd", "" + ProcessHandle.current().pid(), "GC.class_histogram")
                .redirectOutput(out.resolve(System.getProperty("ew.sim.name", "simulated-day") + "-histogram-h" + hour + ".txt").toFile()).start().waitFor();
    }

    /** Average of hours 44-48 against hours 24-28: at most 10% more. */
    private static void flat(List<String> txt, List<String> miss, List<DaySim.Sample> s, String name,
                             ToDoubleFunction<DaySim.Sample> f) {
        double early = s.stream().filter(x -> x.hour() >= 24 && x.hour() <= 28).mapToDouble(f).average().orElseThrow();
        double late = s.stream().filter(x -> x.hour() >= 44 && x.hour() <= 48).mapToDouble(f).average().orElseThrow();
        double change = 100 * (late / early - 1);
        txt.add(String.format("%s: hours 24-28 %.1f, hours 44-48 %.1f, change %+.1f%%", name, early, late, change));
        if (Math.abs(change) > 10) miss.add(name);
    }
}
