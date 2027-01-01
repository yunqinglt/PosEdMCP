package dev.posedmcp.tools;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.List;

import dev.posedmcp.Logx;
import dev.posedmcp.ipc.BridgeServer;
import dev.posedmcp.state.HookGuard;
import dev.posedmcp.state.HookStore;
import dev.posedmcp.state.SavedHook;
import dev.posedmcp.xposed.LuaRuntime;

/**
 * Reconciles the saved-hook library with live injected processes.
 *
 * <p>A runtime hook lives only in the process it was installed into. The app
 * owns the definitions, but connection callbacks, tool operations and the UI can
 * all change a package at once. All of those paths take
 * {@link #MUTATION_LOCK}, so a peer cannot connect between "installed" and
 * "saved", or read a library that is halfway through a delete.
 *
 * <p>Each push is a complete snapshot with the store revision attached. The
 * receiving registry ignores stale snapshots, removes managed hooks missing
 * from a newer one, and leaves ad-hoc (persist=false) hooks alone. Older module
 * processes do not know hook_sync; they fall back to the former per-hook push.
 */
public final class HookDeploy {

    /** Generous: a Lua hook may be re-running a script inside a starting app. */
    private static final long TIMEOUT_MS = 20_000L;

    /**
     * Shared by peer-ready reconciliation, UI switches and MCP hook tools in the
     * main process. Reentrant because the outer operations call deployLocked.
     */
    public static final Object MUTATION_LOCK = new Object();

    private HookDeploy() {
    }

    /** Reconciles one newly connected peer with the current saved library. */
    public static void deploy(Context ctx, BridgeServer bridge, String peerKey, String pkg,
            String moduleApk) {
        synchronized (MUTATION_LOCK) {
            try {
                HookStore.of(ctx).pruneFailures(pkg, bridge.peerKeys(pkg));
                deployLocked(ctx, bridge, peerKey, pkg, moduleApk);
            } catch (Throwable t) {
                Logx.w("could not reconcile saved hooks in " + peerKey + ": " + t.getMessage());
            }
        }
    }

    private static JSONObject deployLocked(Context ctx, BridgeServer bridge, String peerKey,
            String pkg, String moduleApk) throws IOException {
        HookStore.Snapshot snapshot = HookStore.of(ctx).snapshot();
        JSONArray desired = desiredFor(ctx, snapshot.hooks, pkg);
        JSONObject args = new JSONObject();
        try {
            args.put("revision", snapshot.revision);
            args.put("hooks", desired);
            args.put("module_apk", moduleApk == null ? "" : moduleApk);
        } catch (Throwable t) {
            throw new IOException("could not encode hook library revision", t);
        }
        try {
            JSONObject result = bridge.request(peerKey, "hook_sync", args, TIMEOUT_MS);
            recordOutcome(ctx, desired, peerKey, result);
            return result;
        } catch (IOException unsupported) {
            String message = String.valueOf(unsupported.getMessage());
            if (!message.contains("unsupported op 'hook_sync'")) throw unsupported;
            // A process that started before this APK was installed still knows
            // the old patch ops. Do not strand its hooks until the next reboot.
            return legacyDeployLocked(ctx, bridge, peerKey, pkg, snapshot, moduleApk);
        }
    }

    /**
     * Enabled saved hooks for one package. System hooks are excluded from the
     * bootstrap path by HookMirror, and are also withheld from a connected
     * system_server while the rescue module has suspended them.
     */
    private static JSONArray desiredFor(Context ctx, List<SavedHook> hooks, String pkg) {
        JSONArray desired = new JSONArray();
        if (SavedHook.isSystem(pkg) && HookGuard.suspended(ctx)) return desired;
        for (SavedHook hook : hooks) {
            if (!hook.enabled || !hook.packageName.equals(pkg) || hook.id.isEmpty()) continue;
            if (hook.isSystemHook() != SavedHook.isSystem(pkg)) continue;
            try {
                desired.put(hook.toJson());
            } catch (Throwable ignored) {
            }
        }
        return desired;
    }

    private static void recordOutcome(Context ctx, JSONArray desired, String peerKey,
            JSONObject result) throws IOException {
        JSONArray failures = result.optJSONArray("failures");
        JSONArray installed = result.optJSONArray("installed");
        java.util.Map<String, String> failed = new java.util.HashMap<>();
        if (failures != null) {
            for (int i = 0; i < failures.length(); i++) {
                JSONObject row = failures.optJSONObject(i);
                if (row != null) failed.put(row.optString("id", ""), row.optString("error", "failed"));
            }
        }
        java.util.Set<String> done = new java.util.HashSet<>();
        if (installed != null) {
            for (int i = 0; i < installed.length(); i++) done.add(installed.optString(i, ""));
        }
        boolean upToDate = result.optBoolean("upToDate", false)
                && !result.optBoolean("stale", false);
        if (result.optBoolean("stale", false)) {
            String reason = "process has a newer hook-library revision "
                    + result.optLong("appliedRevision", 0L);
            for (int i = 0; i < desired.length(); i++) {
                JSONObject hook = desired.optJSONObject(i);
                if (hook != null) failed.put(hook.optString("id", ""), reason);
            }
        }
        HookStore store = HookStore.of(ctx);
        for (int i = 0; i < desired.length(); i++) {
            JSONObject hook = desired.optJSONObject(i);
            if (hook == null) continue;
            String id = hook.optString("id", "");
            if (failed.containsKey(id)) {
                store.recordApplied(id, peerKey, false, failed.get(id));
            } else if (upToDate || done.contains(id)) {
                store.recordApplied(id, peerKey, true, null);
            }
        }
    }

    /** The old protocol for a module process from before revisioned reconcile. */
    private static JSONObject legacyDeployLocked(Context ctx, BridgeServer bridge, String peerKey,
            String pkg, HookStore.Snapshot snapshot, String moduleApk) throws IOException {
        JSONObject result = new JSONObject();
        JSONArray failures = new JSONArray();
        int armed = 0;
        HookStore store = HookStore.of(ctx);
        for (SavedHook hook : snapshot.hooks) {
            if (!hook.enabled || !hook.packageName.equals(pkg)) continue;
            if (hook.isSystemHook() && HookGuard.suspended(ctx)) continue;
            try {
                push(bridge, peerKey, hook, moduleApk);
                store.recordApplied(hook.id, peerKey, true, null);
                armed++;
            } catch (Throwable t) {
                String error = t.getMessage() == null ? String.valueOf(t) : t.getMessage();
                store.recordApplied(hook.id, peerKey, false, error);
                try {
                    failures.put(new JSONObject().put("id", hook.id).put("error", error));
                } catch (Throwable ignored) {
                }
            }
        }
        try {
            result.put("legacy", true).put("armed", armed).put("failures", failures);
        } catch (Throwable ignored) {
        }
        return result;
    }

    /**
     * Arms a saved hook in every process of its package, right now. This is a
     * reconcile rather than a patch: the store was updated before the UI calls
     * here, so pushing the complete revision also repairs processes that
     * connected while the user was making the change.
     */
    public static JSONObject applyToAllProcesses(Context ctx, BridgeServer bridge, SavedHook hook,
            String moduleApk) {
        JSONObject out = new JSONObject();
        int applied = 0;
        JSONArray failures = new JSONArray();
        synchronized (MUTATION_LOCK) {
            HookStore.of(ctx).pruneFailures(hook.packageName, bridge.peerKeys(hook.packageName));
            if (hook.isSystemHook() && HookGuard.suspended(ctx)) {
                try {
                    out.put("applied", 0);
                    out.put("failures", failures);
                    out.put("suspended", HookGuard.suspension(ctx));
                } catch (Throwable ignored) {
                }
                return out;
            }
            for (String peerKey : bridge.peerKeys(hook.packageName)) {
                try {
                    JSONObject result = deployLocked(ctx, bridge, peerKey, hook.packageName,
                            moduleApk);
                    JSONArray failed = result.optJSONArray("failures");
                    if (failed != null && failed.length() > 0) {
                        for (int i = 0; i < failed.length(); i++) failures.put(failed.get(i));
                    } else {
                        applied++;
                    }
                } catch (Throwable t) {
                    try {
                        failures.put(new JSONObject().put("process", peerKey)
                                .put("error", t.getMessage() == null ? String.valueOf(t)
                                        : t.getMessage()));
                    } catch (Throwable ignored) {
                    }
                }
            }
            try {
                out.put("applied", applied);
                out.put("failures", failures);
            } catch (Throwable ignored) {
            }
        }
        return out;
    }

    /** Takes one hook out of every live process of its package, then reconciles. */
    public static JSONArray clearFromAllProcesses(BridgeServer bridge, SavedHook hook) {
        JSONObject args = new JSONObject();
        try {
            // One special switch can own multiple ROM countermeasures.
            args.put("subject", hook.isSpecial() ? "" : hook.className + "#" + hook.methodName);
            args.put("special", hook.special);
        } catch (Throwable ignored) {
        }
        synchronized (MUTATION_LOCK) {
            JSONArray results = bridge.requestAllProcesses(hook.packageName,
                    hook.isSpecial() ? "special_hook_clear" : "hook_clear", args, TIMEOUT_MS);
            return results;
        }
    }

    /**
     * Pulls the current library across all live peers after a definition
     * changed. A peer that connects after this loop is covered by the same
     * lock in {@link #deploy}: its peer-ready callback runs afterwards and sees
     * the new revision.
     */
    public static JSONArray syncAllProcesses(Context ctx, BridgeServer bridge, String pkg,
            String moduleApk) {
        JSONArray results = new JSONArray();
        synchronized (MUTATION_LOCK) {
            for (String peerKey : bridge.peerKeys(pkg)) {
                JSONObject entry = new JSONObject();
                try {
                    entry.put("process", peerKey);
                    entry.put("ok", true);
                    entry.put("result", deployLocked(ctx, bridge, peerKey, pkg, moduleApk));
                } catch (Throwable t) {
                    try {
                        entry.put("process", peerKey);
                        entry.put("ok", false);
                        entry.put("error", t.getMessage() == null ? String.valueOf(t)
                                : t.getMessage());
                    } catch (Throwable ignored) {
                    }
                }
                results.put(entry);
            }
            HookStore.of(ctx).pruneFailures(pkg, bridge.peerKeys(pkg));
        }
        return results;
    }

    /** Sends one hook to a process using the original per-hook bridge ops. */
    private static void push(BridgeServer bridge, String peerKey, SavedHook hook,
            String moduleApk) throws IOException {
        if (SavedHook.BODY_COUNTER.equals(hook.body)) {
            JSONObject args;
            try {
                args = new JSONObject(hook.spec);
            } catch (Throwable t) {
                throw new IOException("this counter's stored specification cannot be read back: "
                        + t, t);
            }
            JSONObject result = bridge.request(peerKey, "hook_counter", args, TIMEOUT_MS);
            if (!result.optBoolean("hooked", false)) {
                throw new IOException("the counter was not installed");
            }
            return;
        }
        if (SavedHook.BODY_LUA.equals(hook.body)) {
            JSONObject args = new JSONObject();
            try {
                args.put("source", hook.source);
                args.put("special", hook.special);
                args.put("max_instructions", LuaRuntime.DEFAULT_MAX_INSTRUCTIONS);
                args.put("module_apk", moduleApk == null ? "" : moduleApk);
            } catch (Throwable t) {
                throw new IOException(t);
            }
            JSONObject result = bridge.request(peerKey,
                    hook.isSpecial() ? "special_hook" : "lua_exec", args, TIMEOUT_MS);
            if (!result.optBoolean("ok", false)) {
                throw new IOException("the script failed: "
                        + result.optString("error", "unknown error"));
            }
            return;
        }
        JSONObject args;
        try {
            args = new JSONObject(hook.spec);
        } catch (Throwable t) {
            throw new IOException("this hook's stored rule cannot be read back: " + t, t);
        }
        JSONObject result = bridge.request(peerKey, "hook_method", args, TIMEOUT_MS);
        if (!result.optBoolean("hooked", false)) {
            throw new IOException("the hook was not installed");
        }
    }
}
