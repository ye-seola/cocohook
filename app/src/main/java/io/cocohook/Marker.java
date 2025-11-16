package io.cocohook;

import java.util.Map;
import java.util.WeakHashMap;

public class Marker {
    private static final Map<Object, Boolean> marked = new WeakHashMap<>();

    public static void mark(Object obj) {
        marked.put(obj, true);
    }

    public static boolean isMarked(Object obj) {
        return Boolean.TRUE.equals(marked.getOrDefault(obj, false));
    }

    public static int getMarkedCount() {
        return marked.size();
    }
}
