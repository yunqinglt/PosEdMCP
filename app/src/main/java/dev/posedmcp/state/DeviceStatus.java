package dev.posedmcp.state;

import android.os.Build;

import org.json.JSONObject;

import dev.posedmcp.Logx;
import dev.posedmcp.diagnostics.DebugTimeline;
import dev.posedmcp.diagnostics.DebugTimeline.Event;
import dev.posedmcp.root.RootShell;

/**
 * Facts about the device and the module that are expensive or intrusive to
 * re-derive on every call.
 *
 * <p>The root probe runs {@code su -c id} once, when the user starts the
 * service. It is deliberately not exposed as a tool: an agent must not be able
 * to trigger a root shell outside the confirmation gate, not even a harmless
 * one, or the gate stops meaning anything.
 */
public final class DeviceStatus {

    private record RootProbe(RootShell.ProbeStatus status, long timestamp) {
        boolean available() { return status == RootShell.ProbeStatus.AVAILABLE; }
    }
    private static volatile RootProbe rootProbe;

    private DeviceStatus() {
    }

    public static void probeRootAsync() {
        Thread t = new Thread(() -> {
            DebugTimeline.record(Event.ROOT_PROBE_STARTED);
            RootShell.ProbeStatus status = RootShell.probe();
            rootProbe = new RootProbe(status, System.currentTimeMillis());
            DebugTimeline.record(switch (status) {
                case AVAILABLE -> Event.ROOT_PROBE_AVAILABLE;
                case TIMED_OUT -> Event.ROOT_PROBE_TIMED_OUT;
                default -> Event.ROOT_PROBE_UNAVAILABLE;
            });
            if (status == RootShell.ProbeStatus.AVAILABLE) {
                Logx.i("root probe: available via " + RootShell.suPath());
            } else {
                Logx.w("root probe: unavailable via " + RootShell.suPath());
            }
        }, "posedmcp-root-probe");
        t.setDaemon(true);
        t.start();
    }

    /** The last probe result, or null while no probe has finished. */
    public static Boolean rootAvailable() {
        RootProbe probe = rootProbe;
        return probe == null ? null : probe.available();
    }

    public static JSONObject rootProbeSummary() throws org.json.JSONException {
        RootProbe probe = rootProbe;
        return probe == null ? new JSONObject().put("available", JSONObject.NULL).put("status", "NOT_PROBED")
                : new JSONObject().put("available", probe.available()).put("status", probe.status().name())
                        .put("timestamp", probe.timestamp());
    }

    public static JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("manufacturer", Build.MANUFACTURER);
            o.put("model", Build.MODEL);
            o.put("device", Build.DEVICE);
            o.put("androidRelease", Build.VERSION.RELEASE);
            o.put("sdkInt", Build.VERSION.SDK_INT);
            o.put("securityPatch", Build.VERSION.SECURITY_PATCH);
            o.put("supportedAbis", String.join(",", Build.SUPPORTED_ABIS));
            o.put("buildId", Build.DISPLAY);

            RootProbe probe = rootProbe;
            o.put("rootAvailable", probe == null ? JSONObject.NULL : probe.available());
            if (probe != null) {
                o.put("rootProbedAt", probe.timestamp());
            }
            o.put("suPath", RootShell.suPath());
        } catch (Throwable ignored) {
        }
        return o;
    }

    public static JSONObject rootJson() {
        JSONObject o = new JSONObject();
        try {
            Boolean root = rootAvailable();
            o.put("available", root == null ? JSONObject.NULL : root);
            o.put("suPath", RootShell.suPath());
            o.put("note", "Probed once when the MCP service started. Individual commands are"
                    + " always confirmed regardless of this value.");
            o.put("diagnostics", RootShell.diagnostics());
        } catch (Throwable ignored) {
        }
        return o;
    }
}
