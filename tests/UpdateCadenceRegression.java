package dev.posedmcp;

/** Host regression for the update-check timing policy. */
public final class UpdateCadenceRegression {
    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    public static void main(String[] args) {
        check(UpdateCadence.CHECK_INTERVAL_MS == 21_600_000L, "successful checks wait six hours");
        check(UpdateCadence.RETRY_INTERVAL_MS == 900_000L, "failed checks retry after fifteen minutes");
        check(UpdateCadence.FOREGROUND_REFRESH_GAP_MS == 60_000L,
                "foreground refresh cooldown is one minute");
        check(UpdateCadence.shouldRefreshForeground(100L, 0L),
                "a new process with no in-memory request refreshes immediately");
        check(!UpdateCadence.shouldRefreshForeground(60_059L, 60_000L),
                "activity recreation inside the cooldown does not duplicate a request");
        check(UpdateCadence.shouldRefreshForeground(120_000L, 60_000L),
                "foreground return after the cooldown requests a fresh answer");
        check(!UpdateCadence.shouldRefreshForeground(59_999L, 60_000L),
                "a clock rollback does not bypass the cooldown");
        check(UpdateCadence.nextCheckDelayMs(true) == UpdateCadence.CHECK_INTERVAL_MS,
                "successful fetch schedules the normal interval");
        check(UpdateCadence.nextCheckDelayMs(false) == UpdateCadence.RETRY_INTERVAL_MS,
                "failed fetch schedules the short retry");
        System.out.println("PASS update foreground refresh and retry cadence");
    }
}
