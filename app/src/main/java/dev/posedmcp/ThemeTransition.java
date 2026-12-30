package dev.posedmcp;

import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.PixelCopy;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.animation.PathInterpolator;

/**
 * A screen-contents handoff for switching between the day and night palettes.
 *
 * <p>The old implementation put a full-window primary-container rectangle over
 * the UI before expanding it. That made the screen go flat-coloured first, and
 * AppCompat recreated the activity only after the animation had finished.
 *
 * <p>Here the old window is captured before AppCompat recreates the activity.
 * The recreated window draws the new palette underneath that snapshot, and a
 * circular hole grows from the theme button. The hole reveals real new content;
 * there is no artificial mask, and the reveal runs after recreation so its last
 * frame is the final themed UI rather than another abrupt redraw.
 */
final class ThemeTransition {
    private static final long DURATION_MS = 560L;
    private static final long MAX_HANDOFF_AGE_MS = 3000L;

    private static final class Pending {
        final Bitmap snapshot;
        final float cx;
        final float cy;
        final long capturedAt;

        Pending(Bitmap snapshot, float cx, float cy) {
            this.snapshot = snapshot;
            this.cx = cx;
            this.cy = cy;
            this.capturedAt = SystemClock.uptimeMillis();
        }
    }

    private static Pending pending;

    private ThemeTransition() {
    }

    /**
     * Captures the current window, then runs {@code applyTheme}, which should
     * cause AppCompat to recreate the activity. All work happens on main.
     */
    static void captureAndApply(Activity activity, View origin, Runnable applyTheme) {
        View decor = activity.getWindow().getDecorView();
        int width = decor.getWidth();
        int height = decor.getHeight();
        if (!ValueAnimator.areAnimatorsEnabled() || width <= 0 || height <= 0) {
            applyTheme.run();
            return;
        }
        Bitmap snapshot;
        try {
            snapshot = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        } catch (Throwable ignored) {
            applyTheme.run();
            return;
        }
        int[] location = new int[2];
        origin.getLocationInWindow(location);
        float cx = location[0] + origin.getWidth() / 2f;
        float cy = location[1] + origin.getHeight() / 2f;
        try {
            PixelCopy.request(activity.getWindow(), snapshot, result -> {
                if (result != PixelCopy.SUCCESS || activity.isFinishing() || activity.isDestroyed()) {
                    snapshot.recycle();
                    return;
                }
                replacePending(new Pending(snapshot, cx, cy));
                applyTheme.run();
            }, new Handler(Looper.getMainLooper()));
        } catch (Throwable ignored) {
            snapshot.recycle();
            applyTheme.run();
        }
    }

    private static void replacePending(Pending next) {
        Pending old = pending;
        pending = next;
        if (old != null && !old.snapshot.isRecycled()) old.snapshot.recycle();
        new Handler(Looper.getMainLooper()).postDelayed(() -> {
            if (pending == next) {
                pending = null;
                if (!next.snapshot.isRecycled()) next.snapshot.recycle();
            }
        }, MAX_HANDOFF_AGE_MS + 500L);
    }

    /**
     * Adds the old-window snapshot over freshly created content. It is attached
     * before the first traversal so there is no bright/dark flash between
     * recreation and the start of the reveal.
     */
    static void attachIfPending(Activity activity) {
        Pending handoff = pending;
        pending = null;
        if (handoff == null) return;
        if (!ValueAnimator.areAnimatorsEnabled()
                || SystemClock.uptimeMillis() - handoff.capturedAt > MAX_HANDOFF_AGE_MS) {
            handoff.snapshot.recycle();
            return;
        }
        Window window = activity.getWindow();
        View decorView = window.getDecorView();
        if (!(decorView instanceof ViewGroup)) {
            handoff.snapshot.recycle();
            return;
        }
        ViewGroup decor = (ViewGroup) decorView;
        RevealLayer layer = new RevealLayer(activity, handoff.snapshot, handoff.cx, handoff.cy);
        layer.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        decor.addView(layer, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        ViewTreeObserver observer = decor.getViewTreeObserver();
        observer.addOnPreDrawListener(new ViewTreeObserver.OnPreDrawListener() {
            @Override
            public boolean onPreDraw() {
                ViewTreeObserver current = decor.getViewTreeObserver();
                if (current.isAlive()) current.removeOnPreDrawListener(this);
                layer.begin();
                return true;
            }
        });
    }

    /**
     * Draws the old window everywhere except an expanding circle. The new
     * activity remains underneath and is revealed by that hole.
     */
    private static final class RevealLayer extends View {
        private final Bitmap snapshot;
        private final Paint paint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.DITHER_FLAG);
        private final Path hole = new Path();
        private final float cx;
        private final float cy;
        private float radius;
        private float radiusLimit;
        private ValueAnimator animator;
        private boolean finished;

        RevealLayer(Activity activity, Bitmap snapshot, float cx, float cy) {
            super(activity);
            this.snapshot = snapshot;
            this.cx = cx;
            this.cy = cy;
            setWillNotDraw(false);
            setClickable(false);
            setFocusable(false);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (snapshot.isRecycled() || (radiusLimit > 0f && radius >= radiusLimit)) return;
            int width = getWidth();
            int height = getHeight();
            if (width <= 0 || height <= 0) return;
            canvas.save();
            canvas.clipRect(0, 0, width, height);
            if (radius > 0f) {
                hole.reset();
                hole.addCircle(cx, cy, radius, Path.Direction.CW);
                canvas.clipOutPath(hole);
            }
            canvas.drawBitmap(snapshot, null, new Rect(0, 0, width, height), paint);
            canvas.restore();
        }

        void begin() {
            if (finished) return;
            radiusLimit = RevealGeometry.maxRadius(getWidth(), getHeight(), cx, cy) + 1f;
            animator = ValueAnimator.ofFloat(0f, radiusLimit);
            animator.setDuration(DURATION_MS);
            // Material 3's emphasized decelerate: quick to leave the button,
            // then long and calm as the new palette reaches the corners.
            animator.setInterpolator(new PathInterpolator(0.2f, 0f, 0f, 1f));
            animator.addUpdateListener(animation -> {
                radius = (float) animation.getAnimatedValue();
                invalidate();
            });
            animator.addListener(new AnimatorListenerAdapter() {
                @Override
                public void onAnimationEnd(Animator animation) {
                    finish();
                }
            });
            animator.start();
        }

        private void finish() {
            if (finished) return;
            finished = true;
            if (animator != null) animator.cancel();
            if (!snapshot.isRecycled()) snapshot.recycle();
            ViewParent parent = getParent();
            if (parent instanceof ViewGroup) ((ViewGroup) parent).removeView(this);
        }

        @Override
        protected void onDetachedFromWindow() {
            super.onDetachedFromWindow();
            if (!finished) {
                finished = true;
                if (animator != null) animator.cancel();
                if (!snapshot.isRecycled()) snapshot.recycle();
            }
        }
    }
}
