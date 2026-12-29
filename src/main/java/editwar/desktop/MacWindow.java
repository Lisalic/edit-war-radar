package editwar.desktop;

import editwar.AppFolders;

import java.util.ArrayList;
import java.util.List;

/**
 * Makes the macOS title bar part of the toolbar: same colour, light or dark, no second title. JavaFX 21 cannot, so this
 * asks AppKit itself. If anything is missing the window simply keeps its ordinary title bar.
 */
final class MacWindow {
    private MacWindow() {}

    /** Call on the JavaFX thread, which on macOS is AppKit's main thread. {@code rgb}: the toolbar's colour. */
    static boolean paint(boolean dark, int rgb) {
        if (!AppFolders.MAC) return false;
        try {
            ObjC c = new ObjC();
            Object app = c.send(c.cls("NSApplication"), "sharedApplication");
            Object look = c.send(c.cls("NSAppearance"), "appearanceNamed:", c.string(dark ? "NSAppearanceNameDarkAqua" : "NSAppearanceNameAqua"));
            c.send(app, "setAppearance:", look);
            Object color = c.send(c.cls("NSColor"), "colorWithSRGBRed:green:blue:alpha:",
                    (rgb >> 16 & 255) / 255.0, (rgb >> 8 & 255) / 255.0, (rgb & 255) / 255.0, 1.0);
            Object windows = c.send(app, "windows");
            long n = c.number(c.send(windows, "count"));
            for (long i = 0; i < n; i++) {
                Object w = c.send(windows, "objectAtIndex:", i);
                if ((c.number(c.send(w, "styleMask")) & 1) == 0) continue;       // menus and tooltips have no title bar
                c.send(w, "setTitlebarAppearsTransparent:", 1L);
                c.send(w, "setTitleVisibility:", 1L);
                c.send(w, "setBackgroundColor:", color);
            }
            return true;
        } catch (Throwable e) {
            System.err.println("title bar left as it is: " + e);
            return false;
        }
    }

    /** Just enough of the Objective-C runtime. */
    static final class ObjC extends NativeLibrary {
        ObjC() throws Exception { this("/usr/lib/libobjc.A.dylib"); }

        ObjC(String path) throws Exception { super(path); }

        Object cls(String name) throws Throwable { return call("objc_getClass", text(name)); }

        Object string(String s) throws Throwable { return send(cls("NSString"), "stringWithUTF8String:", text(s)); }

        Object send(Object to, String message, Object... args) throws Throwable {
            List<Object> all = new ArrayList<>(List.of(to, call("sel_registerName", text(message))));
            all.addAll(List.of(args));
            return call("objc_msgSend", all.toArray());
        }
    }
}
