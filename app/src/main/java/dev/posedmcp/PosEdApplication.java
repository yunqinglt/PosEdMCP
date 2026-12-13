package dev.posedmcp;

import android.app.Application;
import dev.posedmcp.diagnostics.DebugTimeline;

/** Lightweight in every app process, including :bootstrap. No server auto-start here. */
public final class PosEdApplication extends Application {
    @Override public void onCreate() {
        super.onCreate();
        DebugTimeline.initialize(this);
        Logx.initialize(this);
        dev.posedmcp.root.RootShell.initialize(this);
    }
}
