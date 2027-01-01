package dev.posedmcp;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserFactory;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.StringReader;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;

import javax.net.ssl.HttpsURLConnection;

/** Periodically checks the project's GitHub releases for this app edition. */
public final class UpdateChecker {

    public static final String REPO_URL = "https://github.com/yunqinglt/PosEdMCP";
    private static final String API_URL =
            "https://github.com/yunqinglt/PosEdMCP/releases.atom";
    private static final String RELEASES_PAGE =
            "https://github.com/yunqinglt/PosEdMCP/releases";
    private static final String PREFS = "updater";
    private static final int MAX_RESPONSE_BYTES = 512 * 1024;

    public static final class Info {
        public final boolean available;
        public final String version;
        public final String apkUrl;
        public final String releaseUrl;
        public final long checkedAt;

        Info(boolean available, String version, String apkUrl, String releaseUrl, long checkedAt) {
            this.available = available;
            this.version = version;
            this.apkUrl = apkUrl;
            this.releaseUrl = releaseUrl;
            this.checkedAt = checkedAt;
        }
    }

    private static volatile ScheduledExecutorService executor;
    private static volatile Runnable listener;
    /** The single scheduled check chain; a foreground refresh replaces its pending deadline. */
    private static ScheduledFuture<?> nextCheck;
    /** Last time a check was requested in this process, from elapsedRealtime. */
    private static long lastRequestElapsed;

    private UpdateChecker() {
    }

    public static void setListener(Runnable callback) {
        listener = callback;
    }

    /** Clears only this Activity's callback, so an old recreation cannot clear the new one. */
    public static void clearListener(Runnable callback) {
        if (callback != null && listener == callback) listener = null;
    }

    /** Starts the background schedule once per main app process. */
    public static synchronized void start(Context context) {
        Context app = context.getApplicationContext();
        if (!app.getPackageName().equals(Application.getProcessName())) return;
        synchronized (UpdateChecker.class) {
            if (executor == null) {
                executor = Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "posedmcp-updater");
                    t.setDaemon(true);
                    return t;
                });
            } else {
                return;
            }
            lastRequestElapsed = SystemClock.elapsedRealtime();
            scheduleNextLocked(app, 0L);
        }
    }

    /**
     * Checks again when the UI comes back to the foreground.
     *
     * <p>A successful check used to suppress every future attempt for six hours,
     * even across a new process or a new Activity. A release published one
     * minute after the previous check therefore stayed invisible until the
     * stale timer expired. The schedule belongs to the process; resuming the
     * visible app is a fresh user request for the current answer.
     *
     * <p>The one-minute in-process gap keeps repeated dialogs/theme recreations
     * from hammering the feed. It deliberately does not consult the persisted
     * {@code attempt_at}: that timestamp only describes the last attempt and
     * must never turn an app launch into a silent no-op.
     */
    public static void refresh(Context context) {
        Context app = context.getApplicationContext();
        if (app == null || !app.getPackageName().equals(Application.getProcessName())) return;
        synchronized (UpdateChecker.class) {
            long now = SystemClock.elapsedRealtime();
            if (!UpdateCadence.shouldRefreshForeground(now, lastRequestElapsed)) {
                return;
            }
            if (executor == null) {
                executor = Executors.newSingleThreadScheduledExecutor(r -> {
                    Thread t = new Thread(r, "posedmcp-updater");
                    t.setDaemon(true);
                    return t;
                });
            }
            lastRequestElapsed = now;
            scheduleNextLocked(app, 0L);
        }
    }

    /** Caller holds the UpdateChecker.class lock. */
    private static void scheduleNextLocked(Context app, long delayMs) {
        if (nextCheck != null) nextCheck.cancel(false);
        try {
            nextCheck = executor.schedule(() -> runCheck(app, delayMs), delayMs, TimeUnit.MILLISECONDS);
        } catch (Throwable ignored) {
            // Process is going away.
        }
    }

    private static void runCheck(Context app, long scheduledDelayMs) {
        if (scheduledDelayMs > 0L) {
            synchronized (UpdateChecker.class) {
                lastRequestElapsed = SystemClock.elapsedRealtime();
            }
        }
        boolean ok = false;
        try {
            ok = check(app);
        } catch (Throwable t) {
            Logx.w("update check failed: " + t);
        }
        if (ok) {
            Runnable callback = listener;
            if (callback != null) {
                new Handler(Looper.getMainLooper()).post(callback);
            }
        }
        synchronized (UpdateChecker.class) {
            nextCheck = null;
            ScheduledExecutorService current = executor;
            if (current != null && !current.isShutdown()) {
                scheduleNextLocked(app, UpdateCadence.nextCheckDelayMs(ok));
            }
        }
    }

    /** Cached result for this edition, or null when it has not been checked. */
    public static Info info(Context context) {
        SharedPreferences sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        if (!edition(context).equals(sp.getString("edition", ""))) {
            return null;
        }
        long checkedAt = sp.getLong("checked_at", 0L);
        if (checkedAt == 0L) return null;
        String version = sp.getString("version", "");
        String apkUrl = sp.getString("apk_url", "");
        boolean available = !version.isEmpty() && !apkUrl.isEmpty()
                && compareVersions(version, currentVersion(context)) > 0;
        return new Info(available, version, apkUrl, sp.getString("release_url", ""), checkedAt);
    }

    private static boolean check(Context context) throws Exception {
        SharedPreferences sp = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String currentEdition = edition(context);
        if (!currentEdition.equals(sp.getString("edition", ""))) {
            // Switching between the standard and rootless builds shares this
            // preference file; do not inherit the other edition's cache.
            sp.edit().clear().putString("edition", currentEdition).apply();
        }
        long now = System.currentTimeMillis();
        boolean rootless = context.getResources().getBoolean(R.bool.rootless_build);
        Info found = fetch(rootless, currentVersion(context));
        SharedPreferences.Editor edit = sp.edit()
                .putString("edition", currentEdition)
                .putLong("attempt_at", now)
                .putLong("checked_at", System.currentTimeMillis());
        if (found != null && found.available) {
            edit.putString("version", found.version)
                    .putString("apk_url", found.apkUrl)
                    .putString("release_url", found.releaseUrl);
        } else {
            edit.remove("version").remove("apk_url").remove("release_url");
        }
        edit.apply();
        return true;
    }

    private static Info fetch(boolean rootless, String currentVersion) throws Exception {
        HttpsURLConnection connection = (HttpsURLConnection)
                new URL(API_URL).openConnection();
        try {
            connection.setConnectTimeout(8_000);
            connection.setReadTimeout(8_000);
            connection.setRequestProperty("Accept", "application/atom+xml, text/xml");
            connection.setRequestProperty("User-Agent", "PosEdMCP/" + BuildConfig.VERSION_NAME);
            int code = connection.getResponseCode();
            if (code != 200) throw new IllegalStateException("GitHub releases HTTP " + code);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            try (InputStream in = connection.getInputStream()) {
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) != -1) {
                    if (out.size() + n > MAX_RESPONSE_BYTES) break;
                    out.write(buffer, 0, n);
                }
            }
            return pickRelease(new String(out.toByteArray(), StandardCharsets.UTF_8),
                    rootless, currentVersion);
        } finally {
            connection.disconnect();
        }
    }

    /**
     * Picks the newest matching release from the releases Atom feed.
     *
     * <p>The feed has no API rate limit and lists both edition families; each
     * build only considers its own tags. Asset names follow the project's
     * release convention ({@code PosEdMCP-<version>[-rootless].apk}).
     */
    static Info pickRelease(String feed, boolean rootless, String currentVersion)
            throws Exception {
        XmlPullParser parser = XmlPullParserFactory.newInstance().newPullParser();
        parser.setInput(new StringReader(feed));
        String bestTag = null;
        String bestVersion = null;
        boolean inEntry = false;
        int event = parser.getEventType();
        while (event != XmlPullParser.END_DOCUMENT) {
            if (event == XmlPullParser.START_TAG) {
                if ("entry".equals(parser.getName())) {
                    inEntry = true;
                } else if (inEntry && "link".equals(parser.getName())) {
                    String rel = parser.getAttributeValue(null, "rel");
                    String href = parser.getAttributeValue(null, "href");
                    if ("alternate".equals(rel) && href != null) {
                        String marker = "/releases/tag/";
                        int at = href.indexOf(marker);
                        if (at >= 0) {
                            String tag = href.substring(at + marker.length()).trim();
                            if (tag.startsWith("v")) {
                                boolean tagRootless = tag.toLowerCase(Locale.ROOT)
                                        .endsWith("-rootless");
                                if (tagRootless == rootless) {
                                    String version = tag.substring(1);
                                    if (tagRootless) {
                                        version = version.substring(0,
                                                version.length() - "-rootless".length());
                                    }
                                    if (compareVersions(version, currentVersion) > 0
                                            && (bestVersion == null || compareVersions(
                                                    version, bestVersion) > 0)) {
                                        bestTag = tag;
                                        bestVersion = version;
                                    }
                                }
                            }
                        }
                    }
                }
            } else if (event == XmlPullParser.END_TAG && "entry".equals(parser.getName())) {
                inEntry = false;
            }
            event = parser.next();
        }
        if (bestVersion == null || bestTag == null) {
            return new Info(false, "", null, null, System.currentTimeMillis());
        }
        String assetName = rootless
                ? "PosEdMCP-" + bestVersion + "-rootless.apk"
                : "PosEdMCP-" + bestVersion + ".apk";
        String apkUrl = RELEASES_PAGE + "/download/" + bestTag + "/" + assetName;
        String releaseUrl = RELEASES_PAGE + "/tag/" + bestTag;
        return new Info(true, bestVersion, apkUrl, releaseUrl, System.currentTimeMillis());
    }

    static int compareVersions(String left, String right) {
        int[] a = versionParts(left);
        int[] b = versionParts(right);
        int length = Math.max(a.length, b.length);
        for (int i = 0; i < length; i++) {
            int x = i < a.length ? a[i] : 0;
            int y = i < b.length ? b[i] : 0;
            if (x != y) return Integer.compare(x, y);
        }
        return 0;
    }

    private static int[] versionParts(String value) {
        String text = value == null ? "" : value.trim();
        if (text.startsWith("v") || text.startsWith("V")) text = text.substring(1);
        if (text.toLowerCase(Locale.ROOT).endsWith("-rootless")) {
            text = text.substring(0, text.length() - "-rootless".length());
        }
        String[] pieces = text.split("[^0-9]+");
        int count = 0;
        for (String piece : pieces) if (!piece.isEmpty()) count++;
        int[] out = new int[Math.max(1, count)];
        int at = 0;
        for (String piece : pieces) {
            if (piece.isEmpty()) continue;
            try {
                out[at++] = Integer.parseInt(piece);
            } catch (NumberFormatException ignored) {
                out[at++] = 0;
            }
            if (at >= out.length) break;
        }
        return out;
    }

    private static String currentVersion(Context context) {
        return BuildConfig.VERSION_NAME;
    }

    private static String edition(Context context) {
        return context.getResources().getBoolean(R.bool.rootless_build)
                ? "rootless" : "standard";
    }
}
