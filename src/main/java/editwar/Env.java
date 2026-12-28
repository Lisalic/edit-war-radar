package editwar;

/** Settings read from a {@code -Dname=value} system property or, failing that, the environment. */
public final class Env {
    private Env() {}

    public static String text(String name, String fallback) {
        String value = System.getProperty(name, System.getenv(name));
        return value == null || value.isBlank() ? fallback : value;
    }

    public static double number(String name, double fallback) {
        String value = text(name, null);
        return value == null ? fallback : Double.parseDouble(value);
    }
}
