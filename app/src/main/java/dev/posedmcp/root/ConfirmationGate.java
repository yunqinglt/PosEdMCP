package dev.posedmcp.root;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.SystemClock;
import android.provider.Settings;
import android.text.TextUtils;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.locks.ReentrantLock;

import dev.posedmcp.Logx;
import dev.posedmcp.R;
import dev.posedmcp.state.Prefs;

/**
 * The approval gate in front of everything that can hurt.
 *
 * <p>Root shell execution always requires an explicit answer - there is no
 * setting that turns that off, because the whole point of the design is that an
 * agent cannot run a command the user has not read. The other kinds
 * (screen capture, synthetic input, loading code into another app) are gated by
 * default and can be relaxed in the app.
 *
 * <p>If the answer cannot be collected - no overlay permission and no
 * notification permission - the request is denied rather than allowed. Failing
 * closed is the only safe direction here.
 *
 * <p>The one thing that opens all of it at once is <b>hand-off mode</b>, which
 * is armed by the user in the app and lapses on its own. It is not a
 * relaxation of a kind - it is the user saying "I am not going to be here to
 * read these for the next few minutes, go ahead". Everything it lets through
 * is still logged, marked as auto-approved, so the record of what ran survives
 * even though the decision did not happen one call at a time.
 */
public final class ConfirmationGate {

    public static final String ACTION_CONFIRM = "dev.posedmcp.action.CONFIRM";
    public static final String EXTRA_ID = "id";
    public static final String EXTRA_APPROVED = "approved";

    private static final String CHANNEL_ID = "posedmcp-confirm";
    private static final int NOTIFICATION_ID_BASE = 41000;

    public enum Kind {
        /** A root shell command. Always confirmed. */
        SHELL,
        /** Screen capture or a UI hierarchy dump. */
        SCREEN,
        /** Synthetic input events. */
        INPUT,
        /** Loading code into a scoped app's process. */
        PLUGIN,
        /** An application asking to use the device bridge. Always confirmed. */
        PEER,
        FILE_PRIVATE, FILE_PUBLIC, FILE_ROOT;

        int fileLabel() {
            switch (this) {
                case FILE_PRIVATE: return R.string.file_level_blue;
                case FILE_PUBLIC: return R.string.file_level_yellow;
                case FILE_ROOT: return R.string.file_level_red;
                default: return 0;
            }
        }

        int fileColor() {
            switch (this) {
                case FILE_PRIVATE: return R.color.file_level_blue;
                case FILE_PUBLIC: return R.color.file_level_yellow;
                case FILE_ROOT: return R.color.file_level_red;
                default: return 0;
            }
        }
    }

    public static final class Request {
        public final Kind kind;
        public final String title;
        public final String detail;
        public final String reason;
        public final String requester;
        public final long timeoutMs;

        public Request(Kind kind, String title, String detail, String reason, String requester,
                long timeoutMs) {
            this.kind = kind;
            this.title = title;
            this.detail = detail;
            this.reason = reason == null ? "" : reason;
            this.requester = requester == null ? "" : requester;
            this.timeoutMs = timeoutMs;
        }

        String approveLabel() {
            switch (kind) {
                case SHELL:
                case FILE_ROOT:
                    return "Run as root";
                case PEER:
                    return "Allow";
                default:
                    return "Allow";
            }
        }
    }

    public static final class Decision {
        public final boolean approved;
        public final String note;
        /**
         * Whether hand-off mode answered this, rather than the user.
         *
         * <p>Worth distinguishing from the other reasons a prompt is skipped: a
         * relaxed setting is the user having said "stop asking me about this
         * one", while hand-off is them having said "I am not here". Only the
         * second one needs reporting back to them afterwards.
         */
        public final boolean viaHandoff;

        Decision(boolean approved, String note) {
            this(approved, note, false);
        }

        Decision(boolean approved, String note, boolean viaHandoff) {
            this.approved = approved;
            this.note = note;
            this.viaHandoff = viaHandoff;
        }
    }

    private static final AtomicLong IDS = new AtomicLong(1L);
    private static final Map<Long, Pending> PENDING = new ConcurrentHashMap<>();
    /** Only one prompt is on screen at a time, so approvals cannot be confused. */
    private static final ReentrantLock PROMPT_LOCK = new ReentrantLock(true);

    private static final class Pending {
        final long deadline;
        final CountDownLatch latch = new CountDownLatch(1);
        boolean approved;

        Pending(long deadline) {
            this.deadline = deadline;
        }
    }

    private ConfirmationGate() {
    }

    public static boolean isRequired(Context ctx, Kind kind) {
        Prefs prefs = Prefs.of(ctx);
        switch (kind) {
            case SHELL:
            case PEER:
            case FILE_PRIVATE:
            case FILE_PUBLIC:
            case FILE_ROOT:
                // Deciding who may talk to the bridge is a trust decision; it is
                // not something a setting should be able to wave through.
                return true;
            case SCREEN:
                return prefs.confirmScreen();
            case INPUT:
                return prefs.confirmInput();
            case PLUGIN:
                return prefs.confirmPlugin();
            default:
                return true;
        }
    }

    /**
     * Whether a request of this kind would actually raise a dialog right now.
     *
     * <p>Distinct from {@link #isRequired}: the policy can ask for a prompt that
     * hand-off mode then answers on the user's behalf, and a caller that needs
     * to know whether the user is about to see something has to ask this
     * instead. It is what the overlay-settle delay keys off.
     */
    public static boolean willPrompt(Context ctx, Kind kind) {
        // Asks handoffLeft rather than the raw deadline, so the reboot check
        // happens here too and the two cannot disagree.
        return handoffLeft(ctx).isEmpty() && isRequired(ctx, kind);
    }

    /** Hand-off mode's remaining time in words, or empty when it is off. */
    public static String handoffLeft(Context ctx) {
        Prefs prefs = Prefs.of(ctx);
        if (prefs.handoffCrossesReboot()) {
            // A reboot ends the window, and this is where it is noticed. Every
            // reader of the gate comes through here, so nothing can act on a
            // session that a restart has already invalidated.
            prefs.clearHandoff();
            return "";
        }
        long remaining = prefs.handoffRemainingMs();
        if (remaining <= 0L) {
            return "";
        }
        long seconds = remaining / 1000L;
        return seconds >= 60L ? (seconds / 60L) + " min left" : seconds + "s left";
    }

    public static Decision request(Context ctx, Request req) {
        // An audit line for every prompt: what was asked, and why the asker said
        // it was needed. The dialog is the decision point, so what it displayed
        // is worth keeping.
        Logx.i("confirmation[" + req.kind + "] " + oneLine(req.detail, 160)
                + " | reason: " + oneLine(req.reason, 160));

        // Hand-off mode, checked before anything else so it covers the two kinds
        // that no setting can relax. The user armed this deliberately, in the
        // app, past three warnings and a typed word - but the log line stays,
        // because "what did it actually run" still has to be answerable
        // afterwards even when nobody was asked at the time.
        String left = handoffLeft(ctx);
        if (!left.isEmpty()) {
            Logx.i("confirmation[" + req.kind + "] AUTO-APPROVED by hand-off mode (" + left
                    + "): " + oneLine(req.detail, 200));
            return new Decision(true, "hand-off mode is armed (" + left
                    + ") and covers every action, so this was not put to the user", true);
        }

        if (!isRequired(ctx, req.kind)) {
            return new Decision(true, "confirmation disabled for " + req.kind.name().toLowerCase());
        }

        long deadline = SystemClock.elapsedRealtime() + Math.max(1L, req.timeoutMs);
        try {
            if (!PROMPT_LOCK.tryLock(remaining(deadline), TimeUnit.MILLISECONDS)) {
                return new Decision(false, "timed out waiting for another approval request to finish");
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Decision(false, "confirmation interrupted");
        }
        try {
            if (remaining(deadline) == 0) return expired(req);
            if (Settings.canDrawOverlays(ctx)) {
                Decision viaOverlay = ConfirmOverlay.ask(ctx, req, deadline);
                if (viaOverlay != null) {
                    return viaOverlay;
                }
                Logx.i("confirmation overlay unavailable; trying the approval notification");
            }
            if (remaining(deadline) == 0) return expired(req);
            return askViaNotification(ctx, req, deadline);
        } finally {
            PROMPT_LOCK.unlock();
        }
    }

    private static Decision askViaNotification(Context ctx, Request req, long deadline) {
        NotificationManager nm = ctx.getSystemService(NotificationManager.class);
        if (!canNotify(ctx, nm)) {
            return new Decision(false, "the confirmation overlay is unavailable and PosEdMCP"
                    + " notifications are disabled");
        }
        ensureChannel(nm);
        NotificationChannel channel = nm.getNotificationChannel(CHANNEL_ID);
        if (channel == null || channel.getImportance() == NotificationManager.IMPORTANCE_NONE) {
            return new Decision(false, "the confirmation overlay is unavailable and the PosEdMCP"
                    + " approval notification channel is disabled");
        }

        long id = IDS.getAndIncrement();
        int notificationId = NOTIFICATION_ID_BASE + (int) (id % 1000);
        String body = req.detail + (TextUtils.isEmpty(req.reason) ? "" : "\n\nWhy: " + req.reason);

        Notification.Builder builder = new Notification.Builder(ctx, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_lock_lock)
                .setContentTitle(req.title)
                .setContentText(req.detail.replace('\n', ' '))
                .setStyle(new Notification.BigTextStyle().bigText(body))
                .setOngoing(true)
                .setAutoCancel(false)
                .setCategory(Notification.CATEGORY_ALARM)
                .addAction(new Notification.Action.Builder(null, "Deny", action(ctx, id, false)).build())
                .addAction(new Notification.Action.Builder(null, "Approve", action(ctx, id, true)).build());
        if (req.kind.fileLabel() != 0) {
            builder.setColor(ctx.getColor(req.kind.fileColor()))
                    .setContentTitle(ctx.getString(req.kind.fileLabel()) + " · " + req.title)
                    .setVisibility(Notification.VISIBILITY_PRIVATE);
        }

        Pending pending = new Pending(deadline);
        PENDING.put(id, pending);
        try {
            if (remaining(deadline) == 0) return expired(req);
            nm.notify(notificationId, builder.build());
            if (!pending.latch.await(remaining(deadline), TimeUnit.MILLISECONDS)) return expired(req);
            return new Decision(pending.approved,
                    pending.approved ? "approved by the user" : "denied by the user");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new Decision(false, "confirmation interrupted");
        } catch (SecurityException e) {
            Logx.w("could not post approval notification: " + e);
            return new Decision(false, "could not post the PosEdMCP approval notification");
        } finally {
            PENDING.remove(id);
            nm.cancel(notificationId);
        }
    }

    private static PendingIntent action(Context ctx, long id, boolean approved) {
        Intent intent = new Intent(ctx, ConfirmActionReceiver.class)
                .setAction(ACTION_CONFIRM)
                .putExtra(EXTRA_ID, id)
                .putExtra(EXTRA_APPROVED, approved);
        return PendingIntent.getBroadcast(ctx, (int) (id % 1000) * 2 + (approved ? 1 : 0), intent,
                PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Called by {@link ConfirmActionReceiver} when the user taps a notification action. */
    static boolean resolve(long id, boolean approved) {
        Pending pending = PENDING.remove(id);
        if (pending == null || remaining(pending.deadline) == 0) {
            return false;
        }
        pending.approved = approved;
        pending.latch.countDown();
        return true;
    }

    static Decision expired(Request req) {
        return new Decision(false, "no answer within " + (req.timeoutMs / 1000) + "s");
    }

    private static long remaining(long deadline) {
        return Math.max(0L, deadline - SystemClock.elapsedRealtime());
    }

    private static String oneLine(String value, int limit) {
        if (value == null) {
            return "";
        }
        String flat = value.replace('\n', ' ').trim();
        return flat.length() <= limit ? flat : flat.substring(0, limit) + "...";
    }

    private static boolean canNotify(Context ctx, NotificationManager nm) {
        if (nm == null || !nm.areNotificationsEnabled()) {
            return false;
        }
        return Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU
                || ctx.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    private static void ensureChannel(NotificationManager nm) {
        NotificationChannel channel = new NotificationChannel(CHANNEL_ID,
                "Approval requests", NotificationManager.IMPORTANCE_HIGH);
        channel.setDescription("Asks for approval before a privileged action runs");
        channel.setBypassDnd(true);
        nm.createNotificationChannel(channel);
    }
}
