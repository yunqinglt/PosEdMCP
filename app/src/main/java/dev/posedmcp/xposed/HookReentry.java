package dev.posedmcp.xposed;

/**
 * Per-thread guard for hook callbacks.
 *
 * <p>Internal concealment callbacks inspect stacks, class loaders and method
 * metadata while more than twenty of those same operations are themselves
 * hooked. Saving/restoring each subsystem's own Boolean was not enough: two
 * different callbacks could enter each other, and an inner cleanup could clear
 * the outer guard. The adapter-level guard keeps every hooked method called
 * from inside any callback on the straight-through path, for both backends.
 *
 * <p>The depth is entered only around callback code, not around
 * {@code chain.proceed}. An application's original method is therefore still
 * observed normally by other hooks; only a callback calling back into a hooked
 * method is passed straight to the original implementation.
 */
final class HookReentry {
    private static final ThreadLocal<Integer> DEPTH = ThreadLocal.withInitial(() -> 0);

    private HookReentry() {
    }

    /**
     * Forces class initialisation before the first hook exists. Calling a
     * static method here from inside an already-active interception would run
     * ThreadLocal's class setup through hooks and self-deadlock on this class.
     */
    static void warmup() {
        if (DEPTH.get() < 0) throw new AssertionError("unreachable");
    }

    static boolean inCallback() {
        return DEPTH.get() > 0;
    }

    static int enter() {
        int previous = DEPTH.get();
        DEPTH.set(previous + 1);
        return previous;
    }

    static void leave(int previous) {
        if (previous == 0) DEPTH.remove();
        else DEPTH.set(previous);
    }
}
