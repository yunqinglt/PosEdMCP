package dev.posedmcp.ipc;

import android.content.Context;

/** Host fixture: bootstrap publication is not part of the store race test. */
public final class BridgeBootstrap {
    public static int publishes;
    public static synchronized void publish(Context context) {
        publishes++;
    }
    public static void requestPublish(Context context) {
        publishes++;
    }
}
