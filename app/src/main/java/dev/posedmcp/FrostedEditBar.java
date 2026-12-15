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
import android.view.Gravity;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.LinearLayout;

import androidx.core.graphics.ColorUtils;

import com.google.android.material.button.MaterialButton;
import com.google.android.material.color.MaterialColors;

/** Floating selection bar: acrylic pill with a collapsed delete and expanded export action. */
@SuppressLint("ViewConstructor")
final class FrostedEditBar extends LinearLayout {

    private final View page;
    private final RenderNode backdrop = new RenderNode("Edit bar backdrop");
    private final Paint border = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final int surface;
    private final int tint;
    private final int samplePadding;

    private MaterialButton deleteButton;
    private MaterialButton exportButton;

    FrostedEditBar(Context context, View page) {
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
        setPadding(dp(8), dp(6), dp(8), dp(6));
        setClickable(true);
        setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
    }

    void setActions(Runnable onDelete, Runnable onExport) {
        deleteButton = new MaterialButton(getContext(), null,
                com.google.android.material.R.attr.materialIconButtonFilledTonalStyle);
        deleteButton.setIconResource(R.drawable.ic_delete);
        deleteButton.setContentDescription(getResources().getText(R.string.action_delete));
        deleteButton.setTooltipText(getResources().getText(R.string.action_delete));
        deleteButton.setIconTint(ColorStateList.valueOf(MaterialColors.getColor(this,
                androidx.appcompat.R.attr.colorError)));
        deleteButton.setOnClickListener(v -> onDelete.run());
        addView(deleteButton, new LayoutParams(dp(48), dp(48)));

        exportButton = new MaterialButton(getContext(), null,
                com.google.android.material.R.attr.materialButtonTonalStyle);
        exportButton.setText(R.string.action_export);
        exportButton.setAllCaps(false);
        exportButton.setIconResource(R.drawable.ic_export);
        exportButton.setIconGravity(MaterialButton.ICON_GRAVITY_START);
        exportButton.setOnClickListener(v -> onExport.run());
        LayoutParams exportParams = new LayoutParams(
                LayoutParams.WRAP_CONTENT, dp(48));
        exportParams.setMarginStart(dp(8));
        addView(exportButton, exportParams);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int maxWidth = Math.min(MeasureSpec.getSize(widthMeasureSpec), dp(316));
        int mode = MeasureSpec.getMode(widthMeasureSpec);
        int widthSpec = MeasureSpec.makeMeasureSpec(maxWidth,
                mode == MeasureSpec.UNSPECIFIED ? MeasureSpec.UNSPECIFIED : MeasureSpec.AT_MOST);
        super.onMeasure(widthSpec, heightMeasureSpec);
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
