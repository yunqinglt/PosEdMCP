package dev.posedmcp.mcp;

import android.content.Context;
import android.graphics.Bitmap;
import android.util.Base64;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.util.List;
import java.util.function.BooleanSupplier;

import dev.posedmcp.a11y.AccessibilityBridge;
import dev.posedmcp.a11y.TouchGesture;

/** Fixture routing bypasses confirmation so only the disposable test activity receives touches. */
public final class ToolRegistry {
    static void enterSessionTool(String name, String requester) {}
    static void exitTool() {}

    JSONObject observeScreen(JSONObject args, Runnable check) throws Exception {
        check.run();
        Bitmap shot = AccessibilityBridge.screenshot(4000);
        try {
            float scale = Math.min(1f, args.getInt("max_dimension")
                    / (float) Math.max(shot.getWidth(), shot.getHeight()));
            if (scale < 1) {
                Bitmap resized = Bitmap.createScaledBitmap(shot, Math.round(shot.getWidth() * scale),
                        Math.round(shot.getHeight() * scale), true);
                shot.recycle();
                shot = resized;
            }
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            if (!shot.compress(Bitmap.CompressFormat.JPEG, 80, bytes)) {
                throw new IllegalStateException("fixture capture encoding failed");
            }
            return McpTool.image(Base64.encodeToString(bytes.toByteArray(), Base64.NO_WRAP),
                    "image/jpeg", "Fixture observation", new JSONObject().put("route", "a11y")
                            .put("width", shot.getWidth()).put("height", shot.getHeight())
                            .put("mimeType", "image/jpeg"));
        } finally {
            shot.recycle();
        }
    }

    JSONObject injectInput(JSONObject args, Runnable check, BooleanSupplier cancelled) throws Exception {
        if (!"tap".equals(args.optString("action"))) {
            throw new IllegalArgumentException("only fixture taps use the input route");
        }
        int x = args.getInt("x");
        int y = args.getInt("y");
        sessionGesture(List.of(new TouchGesture.Segment(60, List.of(new TouchGesture.Point(x, y)))),
                args.getString("reason"), check, cancelled);
        return McpTool.json(new JSONObject().put("route", "a11y").put("injected", true));
    }

    synchronized void sessionGesture(List<TouchGesture.Segment> segments, String reason,
            Runnable check, BooleanSupplier cancelled) throws Exception {
        if (!SessionFixture.resumed) throw new IllegalStateException("fixture is not foreground");
        check.run();
        AccessibilityBridge.gesture(segments, () -> cancelled.getAsBoolean() || !SessionFixture.resumed);
    }
}
