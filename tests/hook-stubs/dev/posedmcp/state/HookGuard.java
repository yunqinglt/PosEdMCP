package dev.posedmcp.state;

import android.content.Context;

/** Host fixture for the hook-library store. */
public final class HookGuard {
    public static int noted = -1;
    public static void noteSystemHooks(Context context, int count) {
        noted = count;
    }
}
