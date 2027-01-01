package dev.posedmcp.share;

import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.Build;

import org.json.JSONArray;
import org.json.JSONObject;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

import dev.posedmcp.BuildConfig;
import dev.posedmcp.R;
import dev.posedmcp.state.HookStore;
import dev.posedmcp.state.SavedHook;
import dev.posedmcp.state.SavedScript;
import dev.posedmcp.state.ScriptStore;
import dev.posedmcp.xposed.LuaRuntime;

/**
 * Portable JSON for sharing saved scripts and hooks.
 *
 * <p>A share is tied to the app it was written for: every item carries the
 * target package and its installed version plus a content fingerprint and the
 * producer's version. Import refuses an item whose target app is missing or
 * was updated to a different version, and imported hooks are always stored
 * disabled so sharing can never arm code without the recipient's own switch.
 */
public final class ShareCodec {

    public static final String FORMAT = "posedmcp-share";
    public static final int SCHEMA = 1;
    public static final int MAX_ITEMS = 200;
    public static final int MAX_CHARS = 2 * 1024 * 1024;
    private static final int MAX_SOURCE_CHARS = 200_000;

    public static final class Result {
        public int added;
        public int skipped;
        public final List<String> errors = new ArrayList<>();

        public boolean ok() {
            return added > 0 && errors.isEmpty();
        }

        public boolean partial() {
            return added > 0 && !errors.isEmpty();
        }
    }

    private ShareCodec() {
    }

    // ---- export ------------------------------------------------------------

    public static String exportScripts(Context context, List<SavedScript> scripts)
            throws Exception {
        JSONArray items = new JSONArray();
        for (SavedScript script : scripts) {
            if (items.length() >= MAX_ITEMS) {
                throw new IllegalArgumentException("at most " + MAX_ITEMS + " items per export");
            }
            JSONObject item = new JSONObject();
            item.put("id", script.id);
            item.put("name", script.name);
            item.put("package", script.packageName);
            item.put("source", script.source);
            item.put("effect", script.effect);
            item.put("createdAt", script.createdAt);
            item.put("updatedAt", script.updatedAt);
            item.put("target", targetInfo(context, script.packageName));
            item.put("fingerprint", fingerprint(
                    script.name, script.packageName, script.source, script.effect));
            items.put(item);
        }
        if (items.length() == 0) {
            throw new IllegalArgumentException("nothing selected to export");
        }
        return envelope(context, "script", items);
    }

    public static String exportHooks(Context context, List<SavedHook> hooks) throws Exception {
        JSONArray items = new JSONArray();
        for (SavedHook hook : hooks) {
            if (hook.isSpecial()) {
                throw new IllegalArgumentException("built-in countermeasures are not shareable");
            }
            if (items.length() >= MAX_ITEMS) {
                throw new IllegalArgumentException("at most " + MAX_ITEMS + " items per export");
            }
            JSONObject item = new JSONObject();
            item.put("id", hook.id);
            item.put("package", hook.packageName);
            item.put("layer", hook.layer);
            item.put("className", hook.className);
            item.put("methodName", hook.methodName);
            item.put("params", hook.params);
            item.put("body", hook.body);
            item.put("spec", hook.spec);
            item.put("source", hook.source);
            item.put("effect", hook.effect);
            item.put("enabled", hook.enabled);
            item.put("createdAt", hook.createdAt);
            item.put("updatedAt", hook.updatedAt);
            item.put("target", targetInfo(context, hook.packageName));
            item.put("fingerprint", fingerprint(hook.packageName, hook.className,
                    hook.methodName, hook.params, hook.body, hook.spec, hook.source, hook.effect));
            items.put(item);
        }
        if (items.length() == 0) {
            throw new IllegalArgumentException("nothing selected to export");
        }
        return envelope(context, "hook", items);
    }

    private static String envelope(Context context, String kind, JSONArray items)
            throws Exception {
        JSONObject root = new JSONObject();
        root.put("format", FORMAT);
        root.put("schema", SCHEMA);
        root.put("kind", kind);
        root.put("exportId", UUID.randomUUID().toString());
        root.put("createdAt", System.currentTimeMillis());
        JSONObject producer = new JSONObject();
        producer.put("package", context.getPackageName());
        producer.put("versionName", BuildConfig.VERSION_NAME);
        producer.put("versionCode", BuildConfig.VERSION_CODE);
        producer.put("edition", edition(context));
        root.put("producer", producer);
        root.put("items", items);
        String json = root.toString(2);
        if (json.length() > MAX_CHARS) {
            throw new IllegalArgumentException("export is too large (" + json.length() + " chars)");
        }
        return json;
    }

    private static JSONObject targetInfo(Context context, String pkg) throws Exception {
        JSONObject target = new JSONObject();
        target.put("package", pkg);
        if (SavedHook.isSystem(pkg)) {
            target.put("system", true);
            target.put("sdkInt", Build.VERSION.SDK_INT);
            target.put("androidRelease", Build.VERSION.RELEASE);
            return target;
        }
        try {
            PackageInfo info = context.getPackageManager().getPackageInfo(pkg, 0);
            target.put("versionName", info.versionName == null ? "" : info.versionName);
            target.put("versionCode", info.getLongVersionCode());
            target.put("sdkInt", Build.VERSION.SDK_INT);
        } catch (PackageManager.NameNotFoundException missing) {
            target.put("installed", false);
        }
        return target;
    }

    private static String edition(Context context) {
        return context.getResources().getBoolean(R.bool.rootless_build)
                ? "rootless" : "standard";
    }

    private static String fingerprint(Object... values) throws Exception {
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        for (Object value : values) {
            digest.update(String.valueOf(value).getBytes(StandardCharsets.UTF_8));
            digest.update((byte) '\n');
        }
        StringBuilder out = new StringBuilder(64);
        for (byte b : digest.digest()) {
            out.append(Character.forDigit((b >> 4) & 0xF, 16));
            out.append(Character.forDigit(b & 0xF, 16));
        }
        return out.toString();
    }

    // ---- import ------------------------------------------------------------

    public static Result importScripts(Context context, String json) {
        Result result = new Result();
        try {
            JSONArray items = parse(context, json, "script");
            ScriptStore store = ScriptStore.of(context);
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                try {
                    if (item == null) throw new IllegalArgumentException("item is not an object");
                    String name = required(item, "name", 200);
                    String pkg = packageName(required(item, "package", 255));
                    String source = required(item, "source", MAX_SOURCE_CHARS);
                    String effect = item.optString("effect", "");
                    if (effect.length() > 2000) throw new IllegalArgumentException("effect is too long");
                    verifyFingerprint(item, fingerprint(name, pkg, source, effect));
                    checkTarget(context, pkg, item.optJSONObject("target"));
                    String syntax = LuaRuntime.checkSyntax(source);
                    if (syntax != null) throw new IllegalArgumentException("Lua does not compile: " + syntax);
                    SavedScript existing = store.byName(name);
                    if (existing != null) {
                        if (existing.packageName.equals(pkg) && existing.source.equals(source)
                                && existing.effect.equals(effect)) {
                            result.skipped++;
                            continue;
                        }
                        throw new IllegalArgumentException("a script named '" + name
                                + "' already exists with different content");
                    }
                    store.save(name, pkg, source, effect);
                    result.added++;
                } catch (Throwable t) {
                    result.errors.add(itemLabel(i, item) + ": " + message(t));
                }
            }
        } catch (Throwable t) {
            result.errors.add(message(t));
        }
        return result;
    }

    public static Result importHooks(Context context, String json) {
        Result result = new Result();
        try {
            JSONArray items = parse(context, json, "hook");
            HookStore store = HookStore.of(context);
            List<SavedHook> existing = store.all();
            for (int i = 0; i < items.length(); i++) {
                JSONObject item = items.optJSONObject(i);
                try {
                    if (item == null) throw new IllegalArgumentException("item is not an object");
                    String pkg = packageName(required(item, "package", 255));
                    String className = required(item, "className", 512);
                    String methodName = required(item, "methodName", 256);
                    String params = item.optString("params", "");
                    String layer = item.optString("layer", SavedHook.LAYER_DEX);
                    String body = item.optString("body", SavedHook.BODY_RULE);
                    String spec = item.optString("spec", "");
                    String source = item.optString("source", "");
                    String effect = item.optString("effect", "");
                    String special = item.optString("special", "");
                    if (!special.isEmpty()) {
                        throw new IllegalArgumentException("special countermeasures cannot be imported");
                    }
                    if (!SavedHook.LAYER_DEX.equals(layer) && !SavedHook.LAYER_NATIVE.equals(layer)) {
                        throw new IllegalArgumentException("unknown hook layer: " + layer);
                    }
                    if (!SavedHook.BODY_RULE.equals(body) && !SavedHook.BODY_LUA.equals(body)
                            && !SavedHook.BODY_COUNTER.equals(body)) {
                        throw new IllegalArgumentException("unknown hook body: " + body);
                    }
                    if (effect.length() > 2000) throw new IllegalArgumentException("effect is too long");
                    if (SavedHook.BODY_LUA.equals(body)) {
                        if (source.trim().isEmpty() || source.length() > MAX_SOURCE_CHARS) {
                            throw new IllegalArgumentException("Lua hook source is empty or too large");
                        }
                        String syntax = LuaRuntime.checkSyntax(source);
                        if (syntax != null) {
                            throw new IllegalArgumentException("Lua does not compile: " + syntax);
                        }
                    } else {
                        try {
                            new JSONObject(spec);
                        } catch (Throwable t) {
                            throw new IllegalArgumentException("rule spec is not a JSON object");
                        }
                    }
                    verifyFingerprint(item, fingerprint(pkg, className, methodName,
                            params, body, spec, source, effect));
                    checkTarget(context, pkg, item.optJSONObject("target"));
                    SavedHook duplicate = null;
                    for (SavedHook saved : existing) {
                        if (!saved.isSpecial() && saved.packageName.equals(pkg)
                                && saved.className.equals(className)
                                && saved.methodName.equals(methodName)) {
                            duplicate = saved;
                            break;
                        }
                    }
                    if (duplicate != null) {
                        if (duplicate.params.equals(params) && duplicate.body.equals(body)
                                && duplicate.spec.equals(spec) && duplicate.source.equals(source)) {
                            result.skipped++;
                            continue;
                        }
                        throw new IllegalArgumentException("a hook for " + className + "#"
                                + methodName + " already exists with a different definition");
                    }
                    SavedHook hook = new SavedHook();
                    hook.packageName = pkg;
                    hook.layer = layer;
                    hook.className = className;
                    hook.methodName = methodName;
                    hook.params = params;
                    hook.body = body;
                    hook.spec = spec;
                    hook.source = source;
                    hook.effect = effect;
                    // Never arm shared code by importing it: the recipient flips
                    // the switch on the Hooks page after reading what it does.
                    hook.enabled = false;
                    long now = System.currentTimeMillis();
                    hook.createdAt = now;
                    hook.updatedAt = now;
                    store.save(hook);
                    existing = store.all();
                    result.added++;
                } catch (Throwable t) {
                    result.errors.add(itemLabel(i, item) + ": " + message(t));
                }
            }
        } catch (Throwable t) {
            result.errors.add(message(t));
        }
        return result;
    }

    private static JSONArray parse(Context context, String json, String expectedKind)
            throws Exception {
        if (json == null || json.trim().isEmpty()) {
            throw new IllegalArgumentException("file is empty");
        }
        if (json.length() > MAX_CHARS) {
            throw new IllegalArgumentException("file is larger than " + MAX_CHARS + " characters");
        }
        JSONObject root = new JSONObject(json);
        if (!FORMAT.equals(root.optString("format", ""))) {
            throw new IllegalArgumentException("not a PosEdMCP share file");
        }
        int schema = root.optInt("schema", 0);
        if (schema < 1 || schema > SCHEMA) {
            throw new IllegalArgumentException("unsupported share schema: " + schema);
        }
        String kind = root.optString("kind", "");
        if (!expectedKind.equals(kind)) {
            throw new IllegalArgumentException("expected a " + expectedKind + " share, got " + kind);
        }
        JSONArray items = root.optJSONArray("items");
        if (items == null || items.length() == 0) {
            throw new IllegalArgumentException("share contains no items");
        }
        if (items.length() > MAX_ITEMS) {
            throw new IllegalArgumentException("share contains more than " + MAX_ITEMS + " items");
        }
        JSONObject producer = root.optJSONObject("producer");
        if (producer == null
                || producer.optString("versionName", "").isEmpty()
                || producer.optLong("versionCode", 0L) <= 0L) {
            throw new IllegalArgumentException("share is missing producer version information");
        }
        return items;
    }

    private static void verifyFingerprint(JSONObject item, String expected) {
        String actual = item.optString("fingerprint", "");
        if (actual.isEmpty()) {
            throw new IllegalArgumentException("missing content fingerprint");
        }
        if (!actual.equals(expected)) {
            throw new IllegalArgumentException("content fingerprint mismatch: item was modified or corrupted");
        }
    }

    private static void checkTarget(Context context, String pkg, JSONObject target)
            throws Exception {
        if (target == null) {
            throw new IllegalArgumentException("missing target app version information");
        }
        if (!pkg.equals(target.optString("package", ""))) {
            throw new IllegalArgumentException("target package does not match item package");
        }
        if (SavedHook.isSystem(pkg)) {
            int exportedSdk = target.optInt("sdkInt", -1);
            if (!target.optBoolean("system", false) || exportedSdk != Build.VERSION.SDK_INT) {
                throw new IllegalArgumentException("Android version mismatch: exported for SDK "
                        + exportedSdk + ", this device runs SDK " + Build.VERSION.SDK_INT);
            }
            return;
        }
        PackageInfo installed;
        try {
            installed = context.getPackageManager().getPackageInfo(pkg, 0);
        } catch (PackageManager.NameNotFoundException missing) {
            throw new IllegalArgumentException("target app is not installed: " + pkg);
        }
        if (target.optBoolean("installed", false)) {
            throw new IllegalArgumentException("target app was not installed when exported: " + pkg);
        }
        int exportedSdk = target.optInt("sdkInt", -1);
        if (exportedSdk != Build.VERSION.SDK_INT) {
            throw new IllegalArgumentException("Android version mismatch: exported for SDK "
                    + exportedSdk + ", this device runs SDK " + Build.VERSION.SDK_INT);
        }
        if (!target.has("versionCode") || target.optLong("versionCode", Long.MIN_VALUE)
                != installed.getLongVersionCode()) {
            throw new IllegalArgumentException("target app version mismatch: exported "
                    + target.optString("versionName", "?") + " ("
                    + target.optLong("versionCode", -1L) + "), installed "
                    + (installed.versionName == null ? "?" : installed.versionName) + " ("
                    + installed.getLongVersionCode() + ")");
        }
    }

    private static String packageName(String value) {
        String pkg = value.trim();
        if (!pkg.equals("android") && !pkg.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)*")) {
            throw new IllegalArgumentException("invalid package name: " + value);
        }
        return pkg;
    }

    private static String required(JSONObject item, String key, int max) {
        String value = item.optString(key, "");
        if (value.trim().isEmpty()) {
            throw new IllegalArgumentException(key + " is required");
        }
        if (value.length() > max) {
            throw new IllegalArgumentException(key + " is too long");
        }
        return value;
    }

    private static String itemLabel(int index, JSONObject item) {
        String name = item == null ? "" : item.optString("name", item.optString("className", ""));
        return "Item " + (index + 1) + (name.isEmpty() ? "" : " (" + name + ")");
    }

    private static String message(Throwable t) {
        String message = t.getMessage();
        return message == null ? t.toString() : message;
    }
}
