package dev.posedmcp.xposed;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import dev.posedmcp.state.HookMirror;
import dev.posedmcp.state.SavedHook;

/**
 * Materialises the app's saved-hook snapshot inside an injected process.
 *
 * <p>Both the early bootstrap path and the connected bridge use this one
 * implementation. The snapshot is authoritative and revision-fenced by
 * {@link HookRegistry#applyLibrary}; a missing hook in a newer snapshot really
 * removes its library-owned runtime hook rather than merely stopping a future
 * push. Ad-hoc hooks remain independent.
 */
final class HookLibraryLoader {
    private HookLibraryLoader() {
    }

    static JSONObject sync(String packageName, ClassLoader loader, Context context,
            JSONObject args) throws Exception {
        String moduleApk = args.optString("module_apk", "");
        if (!moduleApk.isEmpty()) NativeRuntime.setModuleApk(moduleApk);
        long revision = args.getLong("revision");
        JSONArray hooks = args.optJSONArray("hooks");
        if (hooks == null) hooks = new JSONArray();
        final Context appContext = context;
        return HookRegistry.applyLibrary(revision, hooks, hook -> installOne(
                packageName, loader, appContext, hook));
    }

    /** Applies the revisioned blob carried by the framework/bootstrap credentials. */
    static JSONObject restore(String packageName, ClassLoader loader, Context context,
            String blob) throws Exception {
        long revision = HookMirror.revision(blob);
        // A blob written by a pre-reconciliation build has no revision and must
        // not clear hooks. The connected sync will provide a fenced snapshot.
        if (revision <= 0L) return new JSONObject().put("upToDate", false)
                .put("ignoredLegacy", true);
        JSONArray hooks = new JSONArray();
        for (JSONObject hook : HookMirror.forPackage(blob, packageName)) {
            hooks.put(hook);
        }
        return sync(packageName, loader, context,
                new JSONObject().put("revision", revision).put("hooks", hooks));
    }

    private static void installOne(String packageName, ClassLoader loader, Context context,
            JSONObject hook) throws Exception {
        if (SavedHook.BODY_COUNTER.equals(hook.optString("body", SavedHook.BODY_RULE))) {
            JSONObject spec = new JSONObject(hook.optString("spec", "{}"));
            HookRegistry.installCounter(
                    spec.optString("class", hook.optString("className", "")),
                    spec.optString("method", hook.optString("methodName", "")),
                    spec.optString("params", hook.optString("params", "")),
                    spec.optInt("max_records", 200),
                    loader);
            return;
        }
        if (SavedHook.BODY_LUA.equals(hook.optString("body", SavedHook.BODY_RULE))) {
            JSONObject result = LuaRuntime.exec(packageName, loader, context,
                    hook.optString("source", ""), LuaRuntime.DEFAULT_MAX_INSTRUCTIONS,
                    hook.optString("special", ""));
            JSONArray installed = result.optJSONArray("hooksInstalled");
            if (!result.optBoolean("ok", false) || installed == null || installed.length() == 0) {
                throw new IllegalStateException("saved Lua hook did not install: "
                        + result.optString("error", "the script registered no hook"));
            }
            return;
        }
        JSONObject spec = new JSONObject(hook.optString("spec", "{}"));
        HookRegistry.install(
                spec.optString("class", hook.optString("className", "")),
                spec.optString("method", hook.optString("methodName", "")),
                spec.optString("params", hook.optString("params", "")),
                spec.optInt("max_records", 200),
                spec,
                loader);
    }
}
