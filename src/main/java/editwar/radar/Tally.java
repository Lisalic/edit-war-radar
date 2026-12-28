package editwar.radar;

import editwar.model.Alert;
import editwar.model.RevertEvent;

import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Who undid whom on one page, counted as the detector counts. */
final class Tally {
    /** Two editors who undid each other; {@code a} did so more often, or comes first by name. */
    record Pair(String a, String b, int aToB, int bToA) {
        int total() { return aToB + bToA; }
    }

    private record Direction(String by, String undone) {}

    private final Map<Direction, Integer> byDirection = new HashMap<>();
    private final Map<String, Integer> byEditor = new HashMap<>();
    private final Map<String, Set<String>> targets = new HashMap<>();
    private final Map<String, Boolean> onlyUnregistered = new HashMap<>();

    /** Adds one undo; {@code counted} has an entry for each editor it undid. */
    void add(List<RevertEvent> counted, boolean allUnregistered) {
        String by = counted.getFirst().reverter();
        byEditor.merge(by, 1, Integer::sum);
        onlyUnregistered.merge(by, allUnregistered, Boolean::logicalAnd);
        for (RevertEvent r : counted) {
            byDirection.merge(new Direction(by, r.reverted()), 1, Integer::sum);
            targets.computeIfAbsent(by, k -> new LinkedHashSet<>()).add(r.reverted());
        }
    }

    Pair between(String a, String b) {
        return new Pair(a, b, byDirection.getOrDefault(new Direction(a, b), 0), byDirection.getOrDefault(new Direction(b, a), 0));
    }

    /** The pair that undid each other most often, or null if nobody was undone in return. */
    Pair strongestPair() {
        return byDirection.keySet().stream().map(d -> between(d.by(), d.undone()))
                .filter(p -> p.bToA() > 0 && (p.aToB() > p.bToA() || p.aToB() == p.bToA() && p.a().compareTo(p.b()) < 0))
                .min(Comparator.comparingInt(Pair::total).reversed().thenComparing(Pair::a).thenComparing(Pair::b))
                .orElse(null);
    }

    /** The editor with the most undos, or null. */
    String busiest() {
        return byEditor.entrySet().stream()
                .min(Map.Entry.<String, Integer>comparingByValue().reversed().thenComparing(Map.Entry.comparingByKey()))
                .map(Map.Entry::getKey).orElse(null);
    }

    int undosBy(String editor) { return byEditor.getOrDefault(editor, 0); }

    List<String> undoneBy(String editor) { return List.copyOf(targets.getOrDefault(editor, Set.of())); }

    boolean undidOnlyUnregistered(String editor) { return onlyUnregistered.getOrDefault(editor, false); }

    /** Whether the undos counted here still meet the rule that raised an alert. */
    boolean supports(Alert alert, int pairMin, int soloMin) {
        String first = alert.users().getFirst();
        if (!alert.rule().equals(Alert.MUTUAL_REVERT)) return undosBy(first) >= soloMin;
        Pair p = between(first, alert.users().get(1));
        return p.aToB() > 0 && p.bToA() > 0 && p.total() >= pairMin;
    }
}
