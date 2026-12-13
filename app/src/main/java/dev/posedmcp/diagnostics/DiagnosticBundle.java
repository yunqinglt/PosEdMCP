package dev.posedmcp.diagnostics;

import android.app.ActivityManager;
import android.app.ApplicationExitInfo;
import android.app.ApplicationStartInfo;
import android.content.Context;
import android.os.Build;
import dev.posedmcp.BuildConfig;
import dev.posedmcp.McpService;
import dev.posedmcp.R;
import dev.posedmcp.a11y.AccessibilityBridge;
import dev.posedmcp.state.DeviceStatus;
import dev.posedmcp.state.HookStore;
import dev.posedmcp.state.RuntimePolicy;
import dev.posedmcp.state.SavedHook;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.json.JSONArray;
import org.json.JSONObject;

/** Bounded local export containing only explicitly selected fields. */
public final class DiagnosticBundle {
    private static final int MAX_APP_EXITS = 15;
    private static final int MAX_DEBUG_APP_EXITS = 50;
    private static final int MAX_DEBUG_APP_STARTS = 30;

    public static File create(Context context) throws Exception {
        File folder = new File(context.getCacheDir(), "diagnostic-exports");
        if (!folder.isDirectory() && !folder.mkdirs()) throw new java.io.IOException("Cannot create export directory");
        File[] old = folder.listFiles((dir, name) -> name.endsWith(".zip"));
        if (old != null) {
            Arrays.sort(old, (a, b) -> Long.compare(b.lastModified(), a.lastModified()));
            for (int i = 2; i < old.length; i++) old[i].delete();
        }
        String prefix = BuildConfig.DIAGNOSTIC_BUILD ? "posedmcp-debug-logs-" : "posedmcp-logs-";
        File output = new File(folder, prefix + new SimpleDateFormat(
                "yyyyMMdd-HHmmss-SSS", Locale.ROOT).format(new Date()) + ".zip");
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(output))) {
            McpService service = McpService.instance();
            JSONObject info = new JSONObject().put("schemaVersion", 3)
                    .put("createdAt", System.currentTimeMillis())
                    .put("version", BuildConfig.VERSION_NAME).put("versionCode", BuildConfig.VERSION_CODE)
                    .put("edition", context.getResources().getBoolean(R.bool.rootless_build) ? "rootless" : "standard")
                    .put("buildChannel", BuildConfig.DIAGNOSTIC_BUILD ? "debug" : "distribution")
                    .put("android", Build.VERSION.RELEASE).put("sdk", Build.VERSION.SDK_INT)
                    .put("securityPatch", Build.VERSION.SECURITY_PATCH)
                    .put("manufacturer", Build.MANUFACTURER).put("model", Build.MODEL)
                    .put("abi", String.join(",", Build.SUPPORTED_ABIS))
                    .put("serviceRunning", service != null && service.isRunning())
                    .put("accessibilityConnected", AccessibilityBridge.isConnected())
                    .put("rootProbe", DeviceStatus.rootProbeSummary())
                    .put("configuredPolicy", configuredPolicy(context));
            JSONObject peers = service == null
                    ? new JSONObject().put("systemConnected", false).put("appProcessCount", 0)
                    : service.diagnosticBridgeStatus();
            put(zip, "device.json", info.toString(2));
            put(zip, "hooks-status.json", hookCounts(context).toString(2));
            put(zip, "bridge-status.json", peers.toString(2));
            put(zip, "app-exits.json", appExits(context).toString(2));
            if (BuildConfig.DIAGNOSTIC_BUILD) {
                put(zip, "debug-timeline.json", DebugTimeline.snapshot().toString(2));
                put(zip, "app-starts.json", appStarts(context).toString(2));
            }
            put(zip, "README.txt", "Generated locally without root or extra Android permissions. Review before sharing.\n"
                    + "Policy switches are the saved values or defaults at export time.\n"
                    + "Bridge and hook counts describe the current connections and saved hooks.\n"
                    + "App exit history covers PosEdMCP and its subprocesses.\n"
                    + (BuildConfig.DIAGNOSTIC_BUILD
                        ? "Debug archives also include a bounded service timeline and Android app startup records.\n"
                        : "")
                    + "For a scoped app that closes, reproduce the problem and collect its exit history\n"
                    + "and crash frames using tools/collect_app_crash.py from the project repository.\n"
                    + "See docs/DIAGNOSTICS.md for details.\n");
        } catch (Exception e) {
            output.delete();
            throw e;
        }
        return output;
    }

    private static void put(ZipOutputStream zip, String name, String text) throws Exception {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(text.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private static JSONObject configuredPolicy(Context context) throws org.json.JSONException {
        JSONObject policy = RuntimePolicy.read(context);
        return new JSONObject()
                .put("concealment", policy.optBoolean("concealment", true))
                .put("concealment_extended", policy.optBoolean("concealment_extended", false))
                .put("concealment_native_files", policy.optBoolean("concealment_native_files", false))
                .put("concealment_native_mount", policy.optBoolean("concealment_native_mount", false))
                .put("ad_dns_enabled", policy.optBoolean("ad_dns_enabled", false));
    }

    private static JSONObject hookCounts(Context context) throws org.json.JSONException {
        int total = 0;
        int enabled = 0;
        int withRecordedError = 0;
        for (SavedHook hook : HookStore.of(context).all()) {
            total++;
            if (hook.enabled) enabled++;
            if (hook.lastError != null && !hook.lastError.isEmpty()) withRecordedError++;
        }
        return new JSONObject().put("total", total).put("enabled", enabled)
                .put("withRecordedError", withRecordedError);
    }

    private static JSONObject appExits(Context context) throws org.json.JSONException {
        JSONObject info = new JSONObject();
        JSONArray records = new JSONArray();
        info.put("records", records);
        try {
            ActivityManager manager = context.getSystemService(ActivityManager.class);
            if (manager == null) return info.put("status", "unavailable");
            String packageName = context.getPackageName();
            int limit = BuildConfig.DIAGNOSTIC_BUILD ? MAX_DEBUG_APP_EXITS : MAX_APP_EXITS;
            for (ApplicationExitInfo exit : manager.getHistoricalProcessExitReasons(
                    packageName, 0, limit)) {
                String process = exit.getProcessName();
                if (!isOwnProcess(process, packageName)) continue;
                records.put(new JSONObject()
                        .put("process", process)
                        .put("pid", exit.getPid())
                        .put("timestamp", exit.getTimestamp())
                        .put("reason", exit.getReason())
                        .put("status", exit.getStatus()));
            }
            info.put("status", "ok");
        } catch (RuntimeException unavailable) {
            info.put("status", "unavailable");
        }
        return info;
    }

    private static JSONObject appStarts(Context context) throws org.json.JSONException {
        JSONArray records = new JSONArray();
        JSONObject info = new JSONObject().put("records", records);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.VANILLA_ICE_CREAM) {
            return info.put("status", "unsupported_sdk");
        }
        try {
            ActivityManager manager = context.getSystemService(ActivityManager.class);
            if (manager == null) return info.put("status", "unavailable");
            String packageName = context.getPackageName();
            for (ApplicationStartInfo start : manager.getHistoricalProcessStartReasons(MAX_DEBUG_APP_STARTS)) {
                String process = start.getProcessName();
                if (!isOwnProcess(process, packageName)) continue;
                records.put(new JSONObject().put("process", process).put("pid", start.getPid())
                        .put("reason", start.getReason()).put("startType", start.getStartType())
                        .put("startupState", start.getStartupState()));
            }
            return info.put("status", "ok");
        } catch (RuntimeException unavailable) {
            return info.put("status", "unavailable");
        }
    }

    private static boolean isOwnProcess(String process, String packageName) {
        return process != null && (process.equals(packageName) || process.startsWith(packageName + ":"));
    }

    private DiagnosticBundle() {}
}
