package editwar.desktop;

/**
 * Gives the title bars of this app's windows the colour of the toolbar on Windows 11, or at least a light or dark one
 * on Windows 10. If anything is missing they simply stay as they are.
 */
final class WindowsTitleBar {
    private static final long NEXT = 2, STYLE = -16, CAPTION = 0xC00000;            // GW_HWNDNEXT, GWL_STYLE, WS_CAPTION
    private static final long DARK_MODE = 20, CAPTION_COLOUR = 35;                  // DWMWA_USE_IMMERSIVE_DARK_MODE, DWMWA_CAPTION_COLOR
    private static final long INT = 0xffffffffL;
    private static final int MAX_WINDOWS = 10_000;

    private WindowsTitleBar() {}

    /** Call on the JavaFX thread, which owns the windows. {@code rgb}: the toolbar's colour. True if a window took it. */
    static boolean paint(boolean dark, int rgb) {
        try {
            NativeLibrary user = new NativeLibrary("user32.dll"), dwm = new NativeLibrary("dwmapi.dll");
            long mine = currentThread();
            Object mode = dwm.pointerTo(dark ? 1 : 0);
            Object colour = dwm.pointerTo((rgb & 255) << 16 | rgb & 0xff00 | rgb >> 16 & 255);
            boolean painted = false;
            long w = user.number(user.call("GetTopWindow", 0L));
            for (int i = 0; w != 0 && i < MAX_WINDOWS; i++, w = user.number(user.call("GetWindow", w, NEXT))) {
                if ((user.number(user.call("GetWindowThreadProcessId", w, 0L)) & INT) != mine) continue;
                if ((user.number(user.call("GetWindowLongW", w, STYLE)) & CAPTION) != CAPTION) continue;    // menus and tooltips
                painted |= (dwm.number(dwm.call("DwmSetWindowAttribute", w, DARK_MODE, mode, 4L)) & INT) == 0;
                dwm.call("DwmSetWindowAttribute", w, CAPTION_COLOUR, colour, 4L);       // refused by Windows 10
            }
            return painted;
        } catch (Throwable e) {
            System.err.println("title bar left as it is: " + e);
            return false;
        }
    }

    private static long currentThread() throws Throwable {
        NativeLibrary kernel = new NativeLibrary("kernel32.dll");
        return kernel.number(kernel.call("GetCurrentThreadId")) & INT;
    }
}
