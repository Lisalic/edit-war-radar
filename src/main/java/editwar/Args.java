package editwar;

import java.net.URI;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

/** The arguments of one command: {@code --name value} options, {@code --name} switches and plain arguments. */
final class Args {
    private final Map<String, List<String>> options = new HashMap<>();
    private final List<String> plain = new ArrayList<>();

    /**
     * @param args     the command name followed by its arguments
     * @param valued   names of the options that take a value, separated by spaces
     * @param switches names of the options that take none, separated by spaces
     */
    Args(String[] args, String valued, String switches) {
        List<String> withValue = List.of(valued.split(" "));
        List<String> without = List.of(switches.split(" "));
        for (int i = 1; i < args.length; i++) {
            String name = args[i];
            if (!name.startsWith("--")) {
                plain.add(name);
            } else if (without.contains(name)) {
                options.put(name, List.of());
            } else if (withValue.contains(name)) {
                if (++i >= args.length) throw new IllegalArgumentException(name + " needs a value");
                options.computeIfAbsent(name, k -> new ArrayList<>()).add(args[i]);
            } else {
                throw new IllegalArgumentException("Unknown option: " + name);
            }
        }
    }

    boolean has(String name) { return options.containsKey(name); }

    /** The last value given for an option, or the fallback. */
    <T> T get(String name, T fallback, Function<String, T> parse) {
        if (!has(name)) return fallback;
        String value = options.get(name).getLast();
        try {
            return parse.apply(value);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(name + " cannot be \"" + value + "\"", e);
        }
    }

    String text(String name, String fallback) { return get(name, fallback, Function.identity()); }

    Path path(String name, Path fallback) { return get(name, fallback, Path::of); }

    URI uri(String name, URI fallback) { return get(name, fallback, URI::create); }

    /** A whole number of at least 0. */
    long number(String name, long fallback) {
        long value = get(name, fallback, Long::parseLong);
        if (value < 0) throw new IllegalArgumentException(name + " cannot be negative");
        return value;
    }

    int count(String name, int fallback) { return Math.toIntExact(number(name, fallback)); }

    List<String> plain() { return plain; }

    /** Files given with a repeatable option, then those given as plain arguments. */
    List<Path> files(String name) {
        List<String> all = new ArrayList<>(options.getOrDefault(name, List.of()));
        all.addAll(plain);
        return all.stream().map(Path::of).toList();
    }

    void refusePlain() {
        if (!plain.isEmpty()) throw new IllegalArgumentException("Unexpected argument: " + plain.getFirst());
    }
}
