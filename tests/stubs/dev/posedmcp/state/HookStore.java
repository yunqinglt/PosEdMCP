package dev.posedmcp.state;
import android.content.Context;
import java.util.*;
public final class HookStore {
    public static final List<SavedHook> testHooks = new ArrayList<>();
    public static long testRevision = 77L;
    public static final class Snapshot {
        public final long revision;
        public final List<SavedHook> hooks;
        public Snapshot(long revision, List<SavedHook> hooks) {
            this.revision = revision;
            this.hooks = hooks;
        }
    }
    public static HookStore of(Context context) { return new HookStore(); }
    public List<SavedHook> all() { return new ArrayList<>(testHooks); }
    public Snapshot snapshot() { return new Snapshot(testRevision, all()); }
    public long revision() { return testRevision; }
}
