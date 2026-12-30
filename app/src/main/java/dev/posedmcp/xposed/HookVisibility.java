package dev.posedmcp.xposed;

import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Collections;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/** Remembers original Java methods, without changing real JNI method modifiers. */
final class HookVisibility {
    private static final Set<Method> JAVA_METHODS = Collections.newSetFromMap(new ConcurrentHashMap<>());
    static void note(Method method) {
        // Method.getModifiers may already be hooked (ScopeConcealment installs
        // that hook before other policy modules add theirs). Asking for the
        // modifiers while installing another hook must not enter our own
        // Method.getModifiers callback: that callback asks who called it, which
        // reads hooked stack APIs and can close the install-time recursion.
        boolean originalNative;
        int previous = HookReentry.enter();
        try {
            originalNative = Modifier.isNative(method.getModifiers());
        } finally {
            HookReentry.leave(previous);
        }
        if (!originalNative) JAVA_METHODS.add(method);
    }
    static boolean maskNative(Method method) { return JAVA_METHODS.contains(method); }
    private HookVisibility() {}
}
