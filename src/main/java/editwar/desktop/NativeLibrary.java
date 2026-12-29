package editwar.desktop;

import java.lang.invoke.MethodHandle;
import java.lang.reflect.Array;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Optional;

/**
 * Calls functions of the operating system through java.lang.foreign, by reflection: in Java 21 that package is still a
 * preview. Every argument is a pointer, a whole number or a double, and every result is taken as a pointer.
 */
class NativeLibrary {
    private static final String F = "java.lang.foreign.";

    private final Class<?> segment = Class.forName(F + "MemorySegment"), layout = Class.forName(F + "MemoryLayout"),
            values = Class.forName(F + "ValueLayout"), descriptor = Class.forName(F + "FunctionDescriptor"),
            linkerType = Class.forName(F + "Linker"), option = Class.forName(F + "Linker$Option"),
            lookup = Class.forName(F + "SymbolLookup"), allocator = Class.forName(F + "SegmentAllocator");
    private final Object arena, library, linker, pointer, whole, real;

    NativeLibrary(String path) throws Exception {
        Class<?> arenas = Class.forName(F + "Arena");
        arena = arenas.getMethod("global").invoke(null);
        library = lookup.getMethod("libraryLookup", String.class, arenas).invoke(null, path, arena);
        linker = linkerType.getMethod("nativeLinker").invoke(null);
        pointer = values.getField("ADDRESS").get(null);
        whole = values.getField("JAVA_LONG").get(null);
        real = values.getField("JAVA_DOUBLE").get(null);
    }

    Object text(String s) throws Exception {
        Method m;
        try {
            m = allocator.getMethod("allocateUtf8String", String.class);        // Java 21
        } catch (NoSuchMethodException e) {
            m = allocator.getMethod("allocateFrom", String.class);              // 22 and later
        }
        return m.invoke(arena, s);
    }

    /** A pointer to a 32-bit number. */
    Object pointerTo(int value) throws Exception {
        Object memory = allocator.getMethod("allocate", long.class).invoke(arena, 4L);
        ((ByteBuffer) segment.getMethod("asByteBuffer").invoke(memory)).order(ByteOrder.nativeOrder()).putInt(0, value);
        return memory;
    }

    Object call(String function, Object... args) throws Throwable {
        Object address = ((Optional<?>) lookup.getMethod("find", String.class).invoke(library, function)).orElseThrow();
        Object types = Array.newInstance(layout, args.length);
        for (int i = 0; i < args.length; i++) Array.set(types, i, args[i] instanceof Long ? whole : args[i] instanceof Double ? real : pointer);
        Object shape = descriptor.getMethod("of", layout, types.getClass()).invoke(null, pointer, types);
        Object none = Array.newInstance(option, 0);
        MethodHandle h = (MethodHandle) linkerType.getMethod("downcallHandle", segment, descriptor, none.getClass())
                .invoke(linker, address, shape, none);
        return h.invokeWithArguments(args);
    }

    long number(Object result) throws Exception { return (long) segment.getMethod("address").invoke(result); }
}
