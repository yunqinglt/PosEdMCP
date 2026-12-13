package dev.posedmcp.diagnostics;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Process;
import android.os.SystemClock;

import java.util.ArrayDeque;
import java.util.EnumMap;
import java.util.concurrent.TimeUnit;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import dev.posedmcp.BuildConfig;
import dev.posedmcp.R;

/** Main-process journal. Its persisted and exported fields are selected here. */
public final class DebugTimeline {
    private static final String STORE = "debug_diagnostic_timeline";
    private static final String RECORDS = "records";
    private static final int LIMIT = 128;
    private static final int MAX_STORED_CHARS = 32 * 1024;
    private static final int RETENTION_HOURS = 24;
    private static final long MAX_AGE_MS = TimeUnit.HOURS.toMillis(RETENTION_HOURS);
    private static final long BRIDGE_SAMPLE_INTERVAL_MS = 1_000L;
    private static volatile DebugTimeline current;

    public enum Event {
        PROCESS_STARTED,
        SERVICE_CREATED, FOREGROUND_ENTERED, SERVICE_STARTING,
        BRIDGE_LISTENING, MCP_LISTENING, SESSION_LISTENING,
        SERVICE_READY, SERVICE_START_FAILED, SERVICE_STOPPED,
        ROOT_PROBE_STARTED, ROOT_PROBE_AVAILABLE, ROOT_PROBE_UNAVAILABLE, ROOT_PROBE_TIMED_OUT,
        BRIDGE_PEER_REJECTED, BRIDGE_HANDSHAKE_TIMED_OUT, BRIDGE_HEARTBEAT_TIMED_OUT,
        BRIDGE_APP_CONNECTED, BRIDGE_SYSTEM_CONNECTED,
        BRIDGE_APP_DISCONNECTED, BRIDGE_SYSTEM_DISCONNECTED
    }

    private record Entry(Event event, long timestamp, int pid) {}

    private final SharedPreferences store;
    private final ArrayDeque<Entry> entries = new ArrayDeque<>();
    private final EnumMap<Event, Long> lastBridgeSample = new EnumMap<>(Event.class);

    private DebugTimeline(SharedPreferences store) {
        this.store = store;
        restore();
    }

    public static void initialize(Context context) {
        if (!BuildConfig.DIAGNOSTIC_BUILD || !context.getPackageName().equals(Application.getProcessName())) return;
        try {
            String edition = context.getResources().getBoolean(R.bool.rootless_build) ? "rootless" : "standard";
            current = new DebugTimeline(context.getSharedPreferences(STORE + "_" + edition, Context.MODE_PRIVATE));
            record(Event.PROCESS_STARTED);
        } catch (RuntimeException ignored) {
            // A storage failure must not prevent the app from starting.
        }
    }

    public static void record(Event event) {
        DebugTimeline journal = current;
        if (journal != null) journal.append(event, false);
    }

    public static void sampleBridge(Event event) {
        DebugTimeline journal = current;
        if (journal != null) journal.append(event, true);
    }

    public static JSONObject snapshot() throws JSONException {
        DebugTimeline journal = current;
        return new JSONObject().put("schemaVersion", 1)
                .put("status", journal == null ? "unavailable" : "ok")
                .put("retentionHours", RETENTION_HOURS).put("maxRecords", LIMIT)
                .put("bridgeSampleIntervalMs", BRIDGE_SAMPLE_INTERVAL_MS)
                .put("records", journal == null ? new JSONArray() : journal.recentRecords());
    }

    private void restore() {
        try {
            String encoded = store.getString(RECORDS, "[]");
            if (encoded == null || encoded.length() > MAX_STORED_CHARS) return;
            JSONArray previous = new JSONArray(encoded);
            long now = System.currentTimeMillis();
            for (int i = Math.max(0, previous.length() - LIMIT); i < previous.length(); i++) {
                JSONObject row = previous.optJSONObject(i);
                if (row == null) continue;
                long timestamp = row.optLong("timestamp");
                int pid = row.optInt("pid");
                if (pid <= 0 || !recent(timestamp, now)) continue;
                try {
                    entries.addLast(new Entry(Event.valueOf(row.optString("event")), timestamp, pid));
                } catch (IllegalArgumentException unknownEvent) {
                    // A record from another schema does not belong in this export.
                }
            }
        } catch (JSONException | RuntimeException ignored) {
            // An unreadable journal is replaced the next time an event is saved.
        }
    }

    private synchronized void append(Event event, boolean bridgeSample) {
        if (bridgeSample) {
            long elapsed = SystemClock.elapsedRealtime();
            Long last = lastBridgeSample.get(event);
            if (last != null && elapsed - last < BRIDGE_SAMPLE_INTERVAL_MS) return;
            lastBridgeSample.put(event, elapsed);
        }
        long now = System.currentTimeMillis();
        entries.removeIf(entry -> !recent(entry.timestamp(), now));
        if (entries.size() == LIMIT) entries.removeFirst();
        entries.addLast(new Entry(event, now, Process.myPid()));
        try {
            store.edit().putString(RECORDS, encode().toString()).apply();
        } catch (JSONException | RuntimeException ignored) {
            // Retain the in-memory records even if saving them fails.
        }
    }

    private synchronized JSONArray recentRecords() throws JSONException {
        long now = System.currentTimeMillis();
        entries.removeIf(entry -> !recent(entry.timestamp(), now));
        return encode();
    }

    private JSONArray encode() throws JSONException {
        JSONArray records = new JSONArray();
        for (Entry entry : entries) {
            records.put(new JSONObject().put("event", entry.event().name())
                    .put("timestamp", entry.timestamp()).put("pid", entry.pid()));
        }
        return records;
    }

    private static boolean recent(long timestamp, long now) {
        return timestamp > 0 && timestamp <= now && timestamp >= now - MAX_AGE_MS;
    }
}
