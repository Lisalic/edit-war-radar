package editwar;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ArgsTest {
    private static Args args(String... args) {
        String[] all = new String[args.length + 1];
        all[0] = "command";
        System.arraycopy(args, 0, all, 1, args.length);
        return new Args(all, "--input --limit --out", "--sse");
    }

    @Test
    void readsOptionsSwitchesAndPlainArguments() {
        Args a = args("--input", "a", "b", "--sse", "--input", "c", "--limit", "7");
        assertEquals(List.of(Path.of("a"), Path.of("c"), Path.of("b")), a.files("--input"));
        assertEquals(7, a.number("--limit", 1));
        assertEquals("results", a.text("--out", "results"));
        assertTrue(a.has("--sse"));
    }

    @Test
    void saysWhichArgumentIsWrong() {
        assertEquals("--limit needs a value", message(() -> args("--limit")));
        assertEquals("Unknown option: --what", message(() -> args("--what")));
        assertEquals("--limit cannot be \"ten\"", message(() -> args("--limit", "ten").number("--limit", 0)));
        assertEquals("--limit cannot be negative", message(() -> args("--limit", "-1").number("--limit", 0)));
        assertEquals("Unexpected argument: b", message(() -> args("b").refusePlain()));
    }

    private static String message(Runnable r) {
        return assertThrows(IllegalArgumentException.class, r::run).getMessage();
    }
}
