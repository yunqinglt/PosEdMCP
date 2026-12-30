package dev.posedmcp.state;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** Host regression for process-wide serialisation of the saved-hook library. */
public final class HookStoreRegression {
    static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    static final class Prefs implements SharedPreferences {
        final Map<String, Object> values = new HashMap<>();
        public synchronized String getString(String key, String fallback) {
            Object value = values.get(key);
            return value instanceof String ? (String) value : fallback;
        }
        public synchronized long getLong(String key, long fallback) {
            Object value = values.get(key);
            return value instanceof Long ? (Long) value : fallback;
        }
        public Editor edit() {
            return new Editor() {
                final Map<String, Object> changes = new HashMap<>();
                public Editor putString(String key, String value) {
                    changes.put(key, value); return this;
                }
                public Editor putLong(String key, long value) {
                    changes.put(key, value); return this;
                }
                public boolean commit() {
                    synchronized (Prefs.this) { values.putAll(changes); }
                    return true;
                }
            };
        }
    }

    static final class FakeContext extends Context {
        final Prefs preferences;
        FakeContext(Prefs preferences) { this.preferences = preferences; }
        @Override public Context getApplicationContext() { return this; }
        @Override public SharedPreferences getSharedPreferences(String name, int mode) {
            return preferences;
        }
    }

    static SavedHook hook(String id, String method) {
        SavedHook hook = new SavedHook();
        hook.id = id;
        hook.packageName = "example.app";
        hook.className = "example.Target";
        hook.methodName = method;
        hook.spec = "{}";
        hook.enabled = true;
        return hook;
    }

    public static void main(String[] args) throws Exception {
        Prefs prefs = new Prefs();
        Context context = new FakeContext(prefs);
        check(HookStore.of(context) == HookStore.of(context),
                "every caller in the process must share one locked store");
        HookStore store = HookStore.of(context);
        ExecutorService pool = Executors.newFixedThreadPool(8, task -> {
            Thread thread = new Thread(task);
            thread.setDaemon(true);
            return thread;
        });
        List<Future<?>> futures = new ArrayList<>();
        for (int t = 0; t < 8; t++) {
            final int worker = t;
            futures.add(pool.submit(() -> {
                for (int i = 0; i < 25; i++) {
                    HookStore.of(context).save(hook("id-" + worker + "-" + i,
                            "method" + worker + "_" + i));
                }
                return null;
            }));
        }
        for (Future<?> future : futures) future.get();
        pool.shutdown();
        check(store.all().size() == 200,
                "concurrent save through separate of() calls must not lose entries");

        SavedHook first = store.all().stream()
                .filter(item -> "method0_0".equals(item.methodName)).findFirst().orElseThrow();
        String firstId = first.id;
        long revision = store.revision();
        store.recordApplied(firstId, "app:example.app:10", false, "first process failed");
        store.recordApplied(firstId, "app:example.app:11", true, null);
        SavedHook partial = store.byId(firstId);
        check(partial.lastError.contains("app:example.app:10")
                        && !partial.lastError.contains("app:example.app:11"),
                "a sibling success must not erase an outstanding process failure");
        store.recordApplied(firstId, "app:example.app:10", true, null);
        check(store.byId(firstId).lastError.isEmpty(), "last process failure clears on success");
        store.recordApplied(firstId, "app:example.app:10", false, "stale process failure");
        store.pruneFailures("example.app", List.of("app:example.app:11"));
        check(store.byId(firstId).lastError.isEmpty(), "disconnected peer failures are pruned");
        check(store.revision() == revision, "installation status writes do not churn the library revision");
        store.setEnabled(firstId, false);
        check(store.revision() > revision, "a definition change advances the revision");
        System.out.println("PASS hook store singleton, concurrent writes and per-peer status");
    }
}
