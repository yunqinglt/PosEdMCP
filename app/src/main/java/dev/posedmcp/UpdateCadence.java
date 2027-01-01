package dev.posedmcp;

import java.util.concurrent.TimeUnit;

/**
 * Time policy for update checks, kept as plain arithmetic so host regression
 * can cover the boundaries without Android's clock or scheduler.
 */
final class UpdateCadence {
    static final long CHECK_INTERVAL_MS = TimeUnit.HOURS.toMillis(6);
    static final long RETRY_INTERVAL_MS = TimeUnit.MINUTES.toMillis(15);
    /** A foreground resume refreshes the visible answer, at most once per minute. */
    static final long FOREGROUND_REFRESH_GAP_MS = 60_000L;

    private UpdateCadence() {
    }

    /**
     * A new process always gets an immediate refresh. Within a process only a
     * real elapsed-time gap suppresses another foreground request. Persisted
     * last-attempt timestamps are deliberately absent from this decision.
     */
    static boolean shouldRefreshForeground(long elapsedRealtime, long lastRequestElapsed) {
        return lastRequestElapsed <= 0L
                || elapsedRealtime - lastRequestElapsed >= FOREGROUND_REFRESH_GAP_MS;
    }

    /** Success waits six hours; any failure retries after fifteen minutes. */
    static long nextCheckDelayMs(boolean success) {
        return success ? CHECK_INTERVAL_MS : RETRY_INTERVAL_MS;
    }
}
