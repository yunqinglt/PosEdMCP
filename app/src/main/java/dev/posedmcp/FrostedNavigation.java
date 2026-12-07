package dev.posedmcp;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.RenderEffect;
import android.graphics.RenderNode;
import android.graphics.Shader;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.TextUtils;
import android.transition.ChangeBounds;
import android.transition.TransitionManager;
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.core.graphics.ColorUtils;

import com.google.android.material.color.MaterialColors;

import java.util.ArrayList;
import java.util.List;

/** Draws a blurred sample of the page immediately beneath the floating navigation. */
@SuppressLint("ViewConstructor") // This programmatic view is bound to a backdrop source.
final class FrostedNavigation extends LinearLayout {
    private record DestinationButton(LinearLayout button, TextView label) {}

    private final List<DestinationButton> destinations = new ArrayList<>();
    private final View page;
    private final RenderNode backdrop = new RenderNode("Navigation backdrop");
    private final Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int surface;
    private final int tint;
    private final int samplePadding;

    FrostedNavigation(Context context, View page) {
        super(context);
        this.page = page;
        surface = MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurface);
        tint = ColorUtils.setAlphaComponent(MaterialColors.getColor(this,
                com.google.android.material.R.attr.colorSurfaceContainerHigh), 196);
        samplePadding = dp(24);
        backdrop.setRenderEffect(RenderEffect.createBlurEffect(dp(16), dp(16), Shader.TileMode.CLAMP));
        border.setColor(ColorUtils.setAlphaComponent(MaterialColors.getColor(this,
                com.google.android.material.R.attr.colorOutlineVariant), 172));
        border.setStrokeWidth(dp(1));
        border.setStyle(Paint.Style.STROKE);
        setWillNotDraw(false);
        setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), view.getHeight() / 2f);
            }
        });
        setClipToOutline(true);
        setElevation(dp(7));
        setGravity(Gravity.CENTER_VERTICAL);
        setPadding(dp(6), dp(6), dp(6), dp(6));
        setClickable(true);
        setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
    }

    void addDestination(int id, int icon, int label, Runnable action) {
        LinearLayout button = new LinearLayout(getContext());
        button.setId(id);
        button.setContentDescription(getResources().getText(label));
        button.setTooltipText(getResources().getText(label));
        button.setGravity(Gravity.CENTER);
        button.setFocusable(true);
        button.setPaddingRelative(dp(6), 0, dp(6), 0);
        button.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View view,
                    AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(view, info);
                info.setClassName(Button.class.getName());
            }
        });
        int selected = MaterialColors.getColor(this,
                com.google.android.material.R.attr.colorOnPrimaryContainer);
        int idle = MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnSurfaceVariant);
        int highlight = MaterialColors.getColor(this, com.google.android.material.R.attr.colorPrimaryContainer);
        ColorStateList foreground = selectionColors(selected, idle);
        GradientDrawable fill = pill(selectionColors(highlight, Color.TRANSPARENT));
        button.setBackground(new RippleDrawable(
                ColorStateList.valueOf(ColorUtils.setAlphaComponent(idle, 36)), fill,
                pill(ColorStateList.valueOf(Color.WHITE))));

        ImageView glyph = new ImageView(getContext());
        glyph.setImageResource(icon);
        glyph.setImageTintList(foreground);
        glyph.setDuplicateParentStateEnabled(true);
        glyph.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        button.addView(glyph, new LayoutParams(dp(24), dp(24)));

        TextView text = new TextView(getContext());
        text.setText(label);
        text.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_LabelLarge_Emphasized);
        text.setSingleLine(true);
        text.setEllipsize(TextUtils.TruncateAt.END);
        text.setTextColor(selected);
        text.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LayoutParams labelParams = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
        labelParams.setMarginStart(dp(8));
        button.addView(text, labelParams);

        button.setOnClickListener(v -> action.run());
        LayoutParams params = new LayoutParams(0, dp(48), 1f);
        params.setMarginStart(dp(2));
        params.setMarginEnd(dp(2));
        addView(button, params);
        destinations.add(new DestinationButton(button, text));
    }

    void selectDestination(int id, boolean animate) {
        if (animate) TransitionManager.beginDelayedTransition(this, new ChangeBounds().setDuration(200));
        for (DestinationButton destination : destinations) {
            View button = destination.button();
            boolean selected = button.getId() == id;
            button.setSelected(selected);
            destination.label().setVisibility(selected ? VISIBLE : GONE);
            LayoutParams params = (LayoutParams) button.getLayoutParams();
            params.weight = selected ? 2.25f : 1f;
            button.setLayoutParams(params);
        }
    }

    private GradientDrawable pill(ColorStateList colors) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setCornerRadius(dp(24));
        drawable.setColor(colors);
        return drawable;
    }

    private ColorStateList selectionColors(int selected, int idle) {
        return new ColorStateList(new int[][] {{android.R.attr.state_selected}, {}},
                new int[] {selected, idle});
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int width = Math.min(MeasureSpec.getSize(widthMeasureSpec), dp(316));
        super.onMeasure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY), heightMeasureSpec);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        int width = getWidth();
        int height = getHeight();
        if (canvas.isHardwareAccelerated() && width > 0 && height > 0) {
            int pad = samplePadding;
            backdrop.setPosition(-pad, -pad, width + pad, height + pad);
            Canvas sample = backdrop.beginRecording(width + 2 * pad, height + 2 * pad);
            try {
                sample.drawColor(surface);
                sample.translate(pad + page.getLeft() - getLeft(), pad + page.getTop() - getTop());
                page.draw(sample);
            } finally {
                backdrop.endRecording();
            }
            canvas.drawRenderNode(backdrop);
        }
        canvas.drawColor(tint);
        float inset = border.getStrokeWidth() / 2f;
        float radius = height / 2f - inset;
        canvas.drawRoundRect(inset, inset, width - inset, height - inset, radius, radius, border);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
