package dev.posedmcp;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.os.Bundle;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.MenuItem;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.res.ResourcesCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.color.DynamicColors;
import com.google.android.material.color.MaterialColors;

import org.json.JSONObject;

/** Full-screen view of one script run, with the output kept verbatim. */
public final class ScriptOutputActivity extends AppCompatActivity {

    private static final String EXTRA_NAME = "script_name";
    private static final String EXTRA_OUTPUT = "script_output";

    private String scriptName;
    private String output;

    public static Intent intent(Context context, String name, String body) {
        return new Intent(context, ScriptOutputActivity.class)
                .putExtra(EXTRA_NAME, name)
                .putExtra(EXTRA_OUTPUT, body);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        DynamicColors.applyToActivityIfAvailable(this);
        super.onCreate(savedInstanceState);
        scriptName = getIntent().getStringExtra(EXTRA_NAME);
        if (TextUtils.isEmpty(scriptName)) scriptName = getString(R.string.script_output_title);
        output = getIntent().getStringExtra(EXTRA_OUTPUT);
        if (output == null) output = "";

        MaterialToolbar toolbar = new MaterialToolbar(this);
        toolbar.setTitle(scriptName);
        toolbar.setTitleTextAppearance(this,
                com.google.android.material.R.style.TextAppearance_Material3_TitleLarge);
        toolbar.setNavigationIcon(R.drawable.ic_arrow_back);
        toolbar.setNavigationContentDescription(R.string.action_back);
        toolbar.setNavigationOnClickListener(v -> finish());
        if (toolbar.getNavigationIcon() != null) {
            toolbar.getNavigationIcon().setTint(MaterialColors.getColor(
                    toolbar, com.google.android.material.R.attr.colorOnSurface));
        }
        toolbar.inflateMenu(R.menu.script_output);
        MenuItem copy = toolbar.getMenu().findItem(R.id.action_copy_output);
        if (copy != null && copy.getIcon() != null) {
            copy.getIcon().setTint(MaterialColors.getColor(
                    toolbar, com.google.android.material.R.attr.colorOnSurface));
        }
        toolbar.setOnMenuItemClickListener(this::onMenuItem);

        TextView body = new TextView(this);
        body.setText(output);
        body.setTextIsSelectable(true);
        body.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        body.setLineSpacing(0, 1.12f);
        Typeface mono = null;
        try {
            mono = ResourcesCompat.getFont(this, R.font.jetbrains_mono);
        } catch (Throwable ignored) {
        }
        body.setTypeface(mono != null ? mono : Typeface.MONOSPACE);
        int pad = dp(20);
        body.setPadding(pad, dp(12), pad, dp(32));

        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.addView(body, new ScrollView.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(MaterialColors.getColor(
                root, com.google.android.material.R.attr.colorSurface));
        root.addView(toolbar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        body.setTextColor(MaterialColors.getColor(
                body, com.google.android.material.R.attr.colorOnSurface));

        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return WindowInsetsCompat.CONSUMED;
        });
        setContentView(root);
    }

    private boolean onMenuItem(MenuItem item) {
        if (item.getItemId() != R.id.action_copy_output) return false;
        ClipboardManager clipboard =
                (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText(scriptName, output));
            Toast.makeText(this, R.string.script_output_copied, Toast.LENGTH_SHORT).show();
        }
        return true;
    }

    /**
     * Body text for one run, with PosEdMCP's own end marker appended always.
     *
     * <p>The marker is what distinguishes a script that produced no output from
     * one that is still running: the interpreter returns its own result even on
     * failure, and the caller passes {@code failure} when the bridge itself did
     * not produce one (timeout, dead peer, service stopped).
     */
    static String compose(Context context, JSONObject result, Throwable failure, long elapsedMs) {
        StringBuilder text = new StringBuilder();
        if (result != null) {
            String printed = result.optString("output", "");
            if (!printed.isEmpty()) text.append(printed);
            Object returned = result.opt("returned");
            if (returned != null && returned != JSONObject.NULL) {
                if (text.length() > 0) text.append('\n');
                text.append(context.getString(R.string.script_output_returned,
                        String.valueOf(returned)));
            }
        }
        long instructions = result == null ? 0L : result.optLong("instructions", 0L);
        if (failure != null) {
            marker(text, context.getString(R.string.script_output_result_unknown,
                    elapsedMs, describe(failure)));
        } else if (result != null && result.optBoolean("ok", false)) {
            marker(text, context.getString(R.string.script_output_result_ok,
                    elapsedMs, instructions));
        } else {
            String error = result == null ? "unknown error"
                    : result.optString("error", "unknown error");
            marker(text, context.getString(R.string.script_output_result_error,
                    elapsedMs, instructions, error));
        }
        return text.toString();
    }

    private static void marker(StringBuilder text, String line) {
        if (text.length() > 0) {
            if (text.charAt(text.length() - 1) != '\n') text.append('\n');
            text.append('\n');
        }
        text.append(line);
        if (!line.endsWith("\n")) text.append('\n');
    }

    private static String describe(Throwable failure) {
        String message = failure.getMessage();
        return failure.getClass().getSimpleName() + (message == null ? "" : ": " + message);
    }

    private int dp(float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics()));
    }
}
