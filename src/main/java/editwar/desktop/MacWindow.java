package editwar.desktop;

import editwar.AppFolders;

import java.lang.invoke.MethodHandle;
import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Makes the macOS title bar part of the toolbar: same colour, light or dark, no second title. JavaFX 21 cannot, so this
 * asks AppKit itself through java.lang.foreign (by reflection: in Java 21 that package is still a preview). If anything is
 * missing the window simply keeps its ordinary title bar.
 */
final class MacWindow {
    private static final String F = "java.lang.foreign.";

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

    /** Just enough of the Objective-C runtime: every argument is a pointer, a whole number or a double. */
    static final class ObjC {
        private final Class<?> segment = Class.forName(F + "MemorySegment"), layout = Class.forName(F + "MemoryLayout"),
                values = Class.forName(F + "ValueLayout"), descriptor = Class.forName(F + "FunctionDescriptor"),
                linkerType = Class.forName(F + "Linker"), option = Class.forName(F + "Linker$Option"), lookup = Class.forName(F + "SymbolLookup");
        private final Object arena, library, linker, pointer, whole, real;

        ObjC() throws Exception { this("/usr/lib/libobjc.A.dylib"); }

        ObjC(String path) throws Exception {
            Class<?> arenas = Class.forName(F + "Arena");
            arena = arenas.getMethod("global").invoke(null);
            library = lookup.getMethod("libraryLookup", String.class, arenas).invoke(null, path, arena);
            linker = linkerType.getMethod("nativeLinker").invoke(null);
            pointer = values.getField("ADDRESS").get(null);
            whole = values.getField("JAVA_LONG").get(null);
            real = values.getField("JAVA_DOUBLE").get(null);
        }

        private Object text(String s) throws Exception {
            Class<?> allocator = Class.forName(F + "SegmentAllocator");
            Method m;
            try {
                m = allocator.getMethod("allocateUtf8String", String.class);        // Java 21
            } catch (NoSuchMethodException e) {
                m = allocator.getMethod("allocateFrom", String.class);              // 22 and later
            }
            return m.invoke(arena, s);
        }

        Object call(String function, Object... args) throws Throwable {
            Object address = ((java.util.Optional<?>) lookup.getMethod("find", String.class).invoke(library, function)).orElseThrow();
            Object types = Array.newInstance(layout, args.length);
            for (int i = 0; i < args.length; i++) Array.set(types, i, args[i] instanceof Long ? whole : args[i] instanceof Double ? real : pointer);
            Object shape = descriptor.getMethod("of", layout, types.getClass()).invoke(null, pointer, types);
            Object none = Array.newInstance(option, 0);
            MethodHandle h = (MethodHandle) linkerType.getMethod("downcallHandle", segment, descriptor, none.getClass())
                    .invoke(linker, address, shape, none);
            return h.invokeWithArguments(args);
        }

        Object cls(String name) throws Throwable { return call("objc_getClass", text(name)); }

        Object string(String s) throws Throwable { return send(cls("NSString"), "stringWithUTF8String:", text(s)); }

        long number(Object result) throws Exception { return (long) segment.getMethod("address").invoke(result); }

        Object send(Object to, String message, Object... args) throws Throwable {
            List<Object> all = new ArrayList<>(List.of(to, call("sel_registerName", text(message))));
            all.addAll(List.of(args));
            return call("objc_msgSend", all.toArray());
        }
    }
}
