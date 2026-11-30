package dev.posedmcp.root;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.PixelFormat;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import androidx.appcompat.view.ContextThemeWrapper;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.color.MaterialColors;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import dev.posedmcp.Logx;
import dev.posedmcp.R;

/**
 * The modal that a privileged request has to pass through.
 *
 * <p>It is an application overlay rather than an activity so that it can appear
 * while another app is in the foreground, and so a stray tap on the app
 * underneath cannot approve anything. The command is rendered verbatim: what the
 * user reads is exactly what {@code su} will run.
 *
 * <p>Styled with Material 3 like the rest of the app, which means the views are
 * built against a themed wrapper of the caller's context - an overlay has no
 * activity, so nothing would apply the app's theme to it otherwise, and Material
 * components refuse to build against a theme that is not a Material one.
 * Everything here is the most-confirmed surface of the app, so it is worth the
 * one wrapper.
 */
final class ConfirmOverlay {
    private static final long FOCUS_TIMEOUT_MS = 1_500;

    private ConfirmOverlay() {
    }

    private static final class Session {
        private final WindowManager wm;
        private final Handler main = new Handler(Looper.getMainLooper());
        private final CountDownLatch ready = new CountDownLatch(1);
        private final CompletableFuture<ConfirmationGate.Decision> answer = new CompletableFuture<>();
        private final Runnable verifyFocus = this::verifyFocus;
        private View root;

        Session(WindowManager wm) {
            this.wm = wm;
        }

        void attach(View root, WindowManager.LayoutParams params) {
            this.root = root;
            root.getViewTreeObserver().addOnWindowFocusChangeListener(this::onFocusChanged);
            wm.addView(root, params);
            if (root.hasWindowFocus()) onFocusChanged(true);
        }

        private void onFocusChanged(boolean focused) {
            if (root == null || answer.isDone()) return;
            main.removeCallbacks(verifyFocus);
            if (focused && root.getWindowVisibility() == View.VISIBLE) {
                ready.countDown();
            } else {
                main.postDelayed(verifyFocus, FOCUS_TIMEOUT_MS);
            }
        }

        private void verifyFocus() {
            if (root != null && root.hasWindowFocus() && root.getWindowVisibility() == View.VISIBLE) {
                ready.countDown();
            } else if (root != null) {
                unavailable("confirmation overlay lost window focus");
            }
        }

        void unavailable(String reason) {
            if (answer.isDone()) return;
            Logx.w(reason);
            finish(null);
        }

        void finish(ConfirmationGate.Decision result) {
            dismiss();
            answer.complete(result);
            ready.countDown();
        }

        void dismiss() {
            main.removeCallbacksAndMessages(null);
            View current = root;
            root = null;
            if (current == null) return;
            try {
                wm.removeViewImmediate(current);
            } catch (IllegalArgumentException ignored) {
                // addView may have failed before WindowManager registered it.
            } catch (RuntimeException t) {
                Logx.w("overlay remove failed: " + t);
            }
        }
    }

    /** Waits for an interactive overlay. A null result allows notification confirmation. */
    static ConfirmationGate.Decision ask(Context ctx, ConfirmationGate.Request req, long deadline) {
        WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
        if (wm == null) return null;
        Session session = new Session(wm);
        session.main.post(() -> {
            if (session.answer.isDone()) return;
            try {
                buildAndAttach(ctx, req, deadline, session);
            } catch (RuntimeException t) {
                Logx.e("could not attach confirmation overlay", t);
                session.unavailable("confirmation overlay unavailable");
            }
        });

        try {
            // WindowManager accepts addView even when the foreground window suppresses overlays.
            long remaining = Math.max(0L, deadline - SystemClock.elapsedRealtime());
            if (!session.ready.await(Math.min(FOCUS_TIMEOUT_MS, remaining), TimeUnit.MILLISECONDS)) {
                Logx.w("confirmation overlay did not gain window focus");
                return null;
            }
            return session.answer.get(Math.max(0L, deadline - SystemClock.elapsedRealtime()),
                    TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            return ConfirmationGate.expired(req);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return new ConfirmationGate.Decision(false, "confirmation interrupted");
        } catch (ExecutionException e) {
            Logx.w("could not collect the overlay decision: " + e);
            return null;
        } finally {
            session.answer.cancel(false);
            session.main.post(session::dismiss);
        }
    }

    private static void buildAndAttach(Context ctx, ConfirmationGate.Request req, long deadline,
            Session session) {
        int screenW = ctx.getResources().getDisplayMetrics().widthPixels;
        int screenH = ctx.getResources().getDisplayMetrics().heightPixels;

        Context themed = new ContextThemeWrapper(ctx, R.style.Theme_PosEdMCP);

        MaterialCardView card = new MaterialCardView(themed);
        card.setRadius(dp(themed, 24));
        card.setCardElevation(dp(themed, 8));
        card.setCardBackgroundColor(role(card, com.google.android.material.R.attr
                .colorSurfaceContainerHigh));

        LinearLayout content = new LinearLayout(themed);
        content.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(themed, 20);
        content.setPadding(pad, pad, pad, pad);
        card.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        LinearLayout header = new LinearLayout(themed);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(title(themed, req.title), new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView countdown = caption(themed);
        header.addView(countdown);
        content.addView(header);

        if (!TextUtils.isEmpty(req.requester)) {
            content.addView(caption(themed,
                            themed.getString(R.string.overlay_requested_by, req.requester)),
                    topMargin(themed, 4));
        }

        boolean file = req.kind.fileLabel() != 0;
        if (file) {
            TextView level = sectionLabel(themed, themed.getString(req.kind.fileLabel()), Color.WHITE);
            GradientDrawable badge = new GradientDrawable();
            badge.setColor(themed.getColor(req.kind.fileColor()));
            badge.setCornerRadius(dp(themed, 16));
            level.setBackground(badge);
            level.setPadding(dp(themed, 12), dp(themed, 5), dp(themed, 12), dp(themed, 5));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.topMargin = dp(themed, 12);
            content.addView(level, lp);
        }
        content.addView(sectionLabel(themed, themed.getString(file ? R.string.file_approval_details : R.string.overlay_command),
                        role(card, file ? com.google.android.material.R.attr.colorOnSurface
                                : androidx.appcompat.R.attr.colorError)),
                topMargin(themed, 16));
        content.addView(scrollingBlock(themed, card, req.detail, true), weighted(themed, 6));

        if (!TextUtils.isEmpty(req.reason)) {
            content.addView(sectionLabel(themed, themed.getString(R.string.overlay_reason),
                            role(card, androidx.appcompat.R.attr.colorPrimary)),
                    topMargin(themed, 16));
            content.addView(scrollingBlock(themed, card, req.reason, false), weighted(themed, 6));
        }

        LinearLayout actions = new LinearLayout(themed);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.END);
        content.addView(actions, topMargin(themed, 16));

        MaterialButton deny = new MaterialButton(themed, null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle);
        deny.setText(themed.getString(R.string.overlay_deny));
        deny.setAllCaps(false);
        actions.addView(deny);

        // Root commands are the one kind the app will not let the user relax, so
        // the affirmative carries the theme's error role for those and the
        // ordinary primary for everything else. Colour is the only thing telling
        // the two apart at a glance, which is why it is not the same for both.
        boolean dangerous = req.kind == ConfirmationGate.Kind.SHELL;
        int container = file ? themed.getColor(req.kind.fileColor()) : dangerous
                ? role(card, androidx.appcompat.R.attr.colorError)
                : role(card, androidx.appcompat.R.attr.colorPrimary);
        int onContainer = file ? Color.WHITE : dangerous
                ? role(card, com.google.android.material.R.attr.colorOnError)
                : role(card, com.google.android.material.R.attr.colorOnPrimary);

        MaterialButton approve = new MaterialButton(themed);
        approve.setText(req.approveLabel());
        approve.setAllCaps(false);
        approve.setBackgroundTintList(ColorStateList.valueOf(container));
        approve.setTextColor(onContainer);
        LinearLayout.LayoutParams approveLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        approveLp.leftMargin = dp(themed, 10);
        actions.addView(approve, approveLp);

        WindowManager.LayoutParams wlp = new WindowManager.LayoutParams(
                Math.min(dp(themed, 380), screenW - dp(themed, 32)),
                Math.min(dp(themed, 520), screenH - dp(themed, 96)),
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                        | WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON,
                PixelFormat.TRANSLUCENT);
        wlp.gravity = Gravity.CENTER;

        Runnable tick = new Runnable() {
            @Override
            public void run() {
                if (session.answer.isDone()) return;
                long left = deadline - SystemClock.elapsedRealtime();
                if (left <= 0) {
                    session.finish(ConfirmationGate.expired(req));
                    return;
                }
                countdown.setText(themed.getString(R.string.overlay_countdown, (left + 999) / 1000));
                session.main.postDelayed(this, 500L);
            }
        };

        deny.setOnClickListener(v -> session.finish(new ConfirmationGate.Decision(false, "denied by the user")));
        approve.setOnClickListener(v -> {
            if (deadline <= SystemClock.elapsedRealtime()) session.finish(ConfirmationGate.expired(req));
            else session.finish(new ConfirmationGate.Decision(true, "approved by the user"));
        });

        if (session.answer.isDone()) return;
        session.attach(card, wlp);
        session.main.post(tick);
    }

    private static TextView title(Context themed, String text) {
        TextView tv = new TextView(themed);
        tv.setText(text);
        tv.setTextAppearance(com.google.android.material.R.style
                .TextAppearance_Material3_TitleMedium);
        return tv;
    }

    private static TextView caption(Context themed) {
        TextView tv = new TextView(themed);
        tv.setTextAppearance(com.google.android.material.R.style
                .TextAppearance_Material3_BodySmall);
        return tv;
    }

    private static TextView caption(Context themed, String text) {
        TextView tv = caption(themed);
        tv.setText(text);
        return tv;
    }

    /** A scrollable panel, so long commands stay fully readable. */
    private static ScrollView scrollingBlock(Context themed, View carrier, String text,
            boolean monospace) {
        TextView tv = new TextView(themed);
        tv.setText(text);
        tv.setTextAppearance(com.google.android.material.R.style
                .TextAppearance_Material3_BodySmall);
        if (monospace) {
            tv.setTypeface(Typeface.MONOSPACE);
        }
        tv.setTextIsSelectable(true);
        tv.setTextColor(role(carrier, com.google.android.material.R.attr.colorOnSurface));
        int p = dp(themed, 12);
        tv.setPadding(p, p, p, p);
        tv.setBackgroundColor(role(carrier, com.google.android.material.R.attr
                .colorSurfaceContainerHighest));
        ScrollView scroll = new ScrollView(themed);
        scroll.addView(tv);
        return scroll;
    }

    private static TextView sectionLabel(Context themed, String text, int color) {
        TextView tv = new TextView(themed);
        tv.setText(text);
        tv.setTextAppearance(com.google.android.material.R.style
                .TextAppearance_Material3_TitleSmall);
        tv.setTextColor(color);
        tv.setLetterSpacing(0.08f);
        return tv;
    }

    private static LinearLayout.LayoutParams topMargin(Context ctx, int dp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(ctx, dp);
        return lp;
    }

    private static LinearLayout.LayoutParams weighted(Context ctx, int topDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0);
        lp.weight = 1f;
        lp.topMargin = dp(ctx, topDp);
        return lp;
    }

    /** Resolves a theme role against a view that is already using the theme. */
    private static int role(View view, int attribute) {
        return MaterialColors.getColor(view, attribute);
    }

    private static int dp(Context ctx, float value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                ctx.getResources().getDisplayMetrics());
    }
}
