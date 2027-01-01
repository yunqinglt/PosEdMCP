package dev.posedmcp;

import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.color.DynamicColors;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.datepicker.MaterialDatePicker;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.textfield.TextInputEditText;
import com.google.android.material.textfield.TextInputLayout;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import dev.posedmcp.state.HookRecordStore;

/**
 * The on-device view of captured hook calls, including read-only Counter records.
 *
 * <p>All entries come from {@link HookRecordStore}: the same append-only store
 * that keeps calls from processes which have already died. Counter records are
 * ordinary records with {@code kind=counter}, so both kinds share search, date
 * filtering, clear-all and the detail sheet instead of living in separate pages.
 */
public final class LogActivity extends AppCompatActivity {

    private enum KindFilter {
        ALL, COUNTER, HOOK, ERROR
    }

    private final Handler ui = new Handler(Looper.getMainLooper());
    private HookRecordStore store;
    private MaterialToolbar toolbar;
    private TextInputLayout searchBox;
    private EditText searchInput;
    private MaterialButton dateButton;
    private MaterialButton clearDateButton;
    private TextView summary;
    private TextView empty;
    private RecyclerView list;
    private LogAdapter adapter;
    private KindFilter filter = KindFilter.ALL;
    private LocalDate selectedDate;
    private String query = "";
    private long seenVersion = -1L;

    private final Runnable refreshTick = new Runnable() {
        @Override
        public void run() {
            if (store != null && store.changeVersion() != seenVersion) reload();
            ui.postDelayed(this, 700L);
        }
    };

    public static Intent intent(Context context) {
        return new Intent(context, LogActivity.class);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        DynamicColors.applyToActivityIfAvailable(this);
        super.onCreate(savedInstanceState);
        store = HookRecordStore.of(this);

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(color(root, com.google.android.material.R.attr.colorSurface));

        toolbar = new MaterialToolbar(this);
        toolbar.setTitle(R.string.logs_title);
        toolbar.setTitleTextAppearance(this,
                com.google.android.material.R.style.TextAppearance_Material3_TitleLarge);
        toolbar.setNavigationIcon(R.drawable.ic_arrow_back);
        toolbar.setNavigationContentDescription(R.string.action_back);
        toolbar.setNavigationOnClickListener(v -> finish());
        if (toolbar.getNavigationIcon() != null) {
            toolbar.getNavigationIcon().setTint(color(root,
                    com.google.android.material.R.attr.colorOnSurface));
        }
        toolbar.inflateMenu(R.menu.log_activity);
        for (int i = 0; i < toolbar.getMenu().size(); i++) {
            MenuItem item = toolbar.getMenu().getItem(i);
            if (item.getIcon() != null) {
                item.getIcon().setTint(color(root,
                        com.google.android.material.R.attr.colorOnSurface));
            }
        }
        toolbar.setOnMenuItemClickListener(this::onMenuItem);
        root.addView(toolbar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.VERTICAL);
        header.setPadding(dp(20), dp(4), dp(20), dp(4));

        searchBox = new TextInputLayout(this);
        searchBox.setHint(getString(R.string.logs_search_hint));
        searchBox.setBoxBackgroundMode(TextInputLayout.BOX_BACKGROUND_OUTLINE);
        searchBox.setBoxBackgroundColor(color(searchBox,
                com.google.android.material.R.attr.colorSurfaceContainerLow));
        float radius = dp(28);
        searchBox.setBoxCornerRadii(radius, radius, radius, radius);
        searchBox.setStartIconDrawable(R.drawable.ic_search);
        searchBox.setStartIconTintList(ColorStateList.valueOf(color(searchBox,
                com.google.android.material.R.attr.colorOnSurfaceVariant)));
        searchBox.setEndIconMode(TextInputLayout.END_ICON_CLEAR_TEXT);
        searchBox.setEndIconContentDescription(R.string.logs_clear_search);
        searchInput = new TextInputEditText(searchBox.getContext());
        searchInput.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_FILTER);
        searchInput.setSingleLine(true);
        searchInput.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16);
        searchInput.setHint(R.string.logs_search_hint);
        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                query = s == null ? "" : s.toString();
                reload();
            }
        });
        searchBox.addView(searchInput, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        header.addView(searchBox, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout dates = new LinearLayout(this);
        dates.setOrientation(LinearLayout.HORIZONTAL);
        dates.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams datesParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        datesParams.topMargin = dp(10);
        header.addView(dates, datesParams);
        dateButton = new MaterialButton(this, null,
                com.google.android.material.R.attr.materialButtonTonalStyle);
        dateButton.setAllCaps(false);
        dateButton.setIconResource(R.drawable.ic_calendar);
        dateButton.setIconGravity(MaterialButton.ICON_GRAVITY_START);
        dateButton.setText(R.string.logs_date_all);
        dateButton.setOnClickListener(v -> pickDate());
        dates.addView(dateButton, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(44)));
        clearDateButton = new MaterialButton(this, null,
                com.google.android.material.R.attr.materialButtonOutlinedStyle);
        clearDateButton.setText(R.string.logs_date_clear);
        clearDateButton.setAllCaps(false);
        clearDateButton.setOnClickListener(v -> {
            selectedDate = null;
            updateDateButton();
            reload();
        });
        LinearLayout.LayoutParams clearParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(44));
        clearParams.setMarginStart(dp(8));
        clearDateButton.setLayoutParams(clearParams);
        clearDateButton.setVisibility(View.GONE);
        dates.addView(clearDateButton);

        summary = new TextView(this);
        summary.setTextAppearance(this,
                com.google.android.material.R.style.TextAppearance_Material3_BodySmall);
        summary.setTextColor(color(root, com.google.android.material.R.attr.colorOnSurfaceVariant));
        LinearLayout.LayoutParams summaryParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        summaryParams.topMargin = dp(10);
        summaryParams.bottomMargin = dp(4);
        header.addView(summary, summaryParams);
        root.addView(header, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        FrameLayout body = new FrameLayout(this);
        list = new RecyclerView(this);
        list.setLayoutManager(new LinearLayoutManager(this));
        list.setClipToPadding(false);
        list.setPadding(dp(20), 0, dp(20), dp(24));
        adapter = new LogAdapter();
        list.setAdapter(adapter);
        body.addView(list, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        empty = new TextView(this);
        empty.setTextAppearance(this,
                com.google.android.material.R.style.TextAppearance_Material3_BodyMedium);
        empty.setTextColor(color(root, com.google.android.material.R.attr.colorOnSurfaceVariant));
        empty.setGravity(Gravity.CENTER);
        empty.setPadding(dp(28), dp(24), dp(28), dp(24));
        FrameLayout.LayoutParams emptyParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER);
        body.addView(empty, emptyParams);
        root.addView(body, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, insets) -> {
            Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
            return WindowInsetsCompat.CONSUMED;
        });
        setContentView(root);
        updateDateButton();
        updateFilterChrome();
        reload();
    }

    @Override
    protected void onResume() {
        super.onResume();
        seenVersion = -1L;
        reload();
        ui.removeCallbacks(refreshTick);
        ui.post(refreshTick);
    }

    @Override
    protected void onPause() {
        ui.removeCallbacks(refreshTick);
        super.onPause();
    }

    private boolean onMenuItem(MenuItem item) {
        int id = item.getItemId();
        if (id == R.id.action_clear_logs) {
            confirmClear();
            return true;
        }
        if (id == R.id.action_filter_logs) {
            pickFilter();
            return true;
        }
        return false;
    }

    private void confirmClear() {
        if (store.all().isEmpty()) {
            Toast.makeText(this, R.string.logs_empty_title, Toast.LENGTH_SHORT).show();
            return;
        }
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.logs_clear_title)
                .setMessage(R.string.logs_clear_body)
                .setPositiveButton(R.string.logs_clear_all, (dialog, which) -> {
                    store.clear();
                    reload();
                    Toast.makeText(this, R.string.logs_cleared, Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private String filterLabel(KindFilter value) {
        switch (value) {
            case COUNTER: return getString(R.string.logs_filter_counter);
            case HOOK: return getString(R.string.logs_filter_hook);
            case ERROR: return getString(R.string.logs_filter_error);
            default: return getString(R.string.logs_filter_all);
        }
    }

    private void pickFilter() {
        KindFilter[] values = KindFilter.values();
        String[] labels = new String[values.length];
        for (int i = 0; i < values.length; i++) labels[i] = filterLabel(values[i]);
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.logs_filter_title)
                .setSingleChoiceItems(labels, filter.ordinal(), (dialog, which) -> {
                    filter = values[which];
                    dialog.dismiss();
                    updateFilterChrome();
                    reload();
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void updateFilterChrome() {
        MenuItem item = toolbar.getMenu().findItem(R.id.action_filter_logs);
        if (item == null) return;
        item.setTitle(filter == KindFilter.ALL ? getString(R.string.logs_filter)
                : getString(R.string.logs_filter_active, filterLabel(filter)));
        if (item.getIcon() != null) {
            item.getIcon().setTint(color(toolbar, filter == KindFilter.ALL
                    ? com.google.android.material.R.attr.colorOnSurface
                    : androidx.appcompat.R.attr.colorPrimary));
        }
    }

    private void pickDate() {
        MaterialDatePicker.Builder<Long> builder = MaterialDatePicker.Builder.datePicker();
        builder.setTitleText(R.string.logs_date_title);
        if (selectedDate != null) {
            builder.setSelection(selectedDate.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli());
        }
        MaterialDatePicker<Long> picker = builder.build();
        picker.addOnPositiveButtonClickListener(selection -> {
            if (selection == null) return;
            selectedDate = Instant.ofEpochMilli(selection).atZone(ZoneOffset.UTC).toLocalDate();
            updateDateButton();
            reload();
        });
        picker.show(getSupportFragmentManager(), "posedmcp-log-date");
    }

    private void updateDateButton() {
        if (selectedDate == null) {
            dateButton.setText(R.string.logs_date_all);
            clearDateButton.setVisibility(View.GONE);
        } else {
            dateButton.setText(selectedDate.toString());
            clearDateButton.setVisibility(View.VISIBLE);
        }
    }

    private void reload() {
        if (store == null || adapter == null) return;
        long version = store.changeVersion();
        List<JSONObject> all = store.all();
        seenVersion = version;
        String needle = query == null ? "" : query.trim().toLowerCase(Locale.ROOT);
        ZoneId zone = ZoneId.systemDefault();
        List<JSONObject> shown = new ArrayList<>();
        for (JSONObject record : all) {
            if (!acceptKind(record)) continue;
            if (selectedDate != null) {
                LocalDate day = Instant.ofEpochMilli(record.optLong("ts", 0L)).atZone(zone).toLocalDate();
                if (!selectedDate.equals(day)) continue;
            }
            if (!needle.isEmpty() && !haystack(record).contains(needle)) continue;
            shown.add(record);
        }
        adapter.replace(shown);
        summary.setText(getString(R.string.logs_summary, shown.size(), all.size()));
        empty.setVisibility(shown.isEmpty() ? View.VISIBLE : View.GONE);
        list.setVisibility(shown.isEmpty() ? View.GONE : View.VISIBLE);
        if (shown.isEmpty()) {
            empty.setText(all.isEmpty()
                    ? getString(R.string.logs_empty_title) + "\n\n" + getString(R.string.logs_empty_body)
                    : getString(R.string.logs_no_matches));
        }
    }

    private boolean acceptKind(JSONObject record) {
        boolean counter = "counter".equals(record.optString("kind", "hook"));
        switch (filter) {
            case COUNTER: return counter;
            case HOOK: return !counter;
            case ERROR: return hasError(record);
            default: return true;
        }
    }

    private static boolean hasError(JSONObject record) {
        return !record.optString("threw", "").isEmpty()
                || !record.optString("bodyError", "").isEmpty();
    }

    private static String haystack(JSONObject record) {
        StringBuilder out = new StringBuilder();
        for (String key : new String[]{"target", "source", "thread", "kind", "result",
                "threw", "bodyError"}) {
            out.append(record.optString(key, "")).append('\n');
        }
        JSONArray args = record.optJSONArray("args");
        if (args != null) out.append(args).append('\n');
        return out.toString().toLowerCase(Locale.ROOT);
    }

    private int color(View view, int attribute) {
        return MaterialColors.getColor(view, attribute);
    }

    private int themeColor(int attribute) {
        return color(getWindow().getDecorView(), attribute);
    }

    private String typeLabel(JSONObject record) {
        if (hasError(record)) return getString(R.string.logs_type_error);
        if ("counter".equals(record.optString("kind", "hook"))) {
            return getString(R.string.hook_type_counter);
        }
        return getString(R.string.logs_type_hook);
    }

    private int badgeBackground(JSONObject record) {
        if (hasError(record)) return themeColor(com.google.android.material.R.attr.colorErrorContainer);
        if ("counter".equals(record.optString("kind", "hook"))) {
            return themeColor(com.google.android.material.R.attr.colorPrimaryContainer);
        }
        return themeColor(com.google.android.material.R.attr.colorSecondaryContainer);
    }

    private int badgeForeground(JSONObject record) {
        if (hasError(record)) return themeColor(com.google.android.material.R.attr.colorOnErrorContainer);
        if ("counter".equals(record.optString("kind", "hook"))) {
            return themeColor(com.google.android.material.R.attr.colorOnPrimaryContainer);
        }
        return themeColor(com.google.android.material.R.attr.colorOnSecondaryContainer);
    }

    private static String timestamp(long millis) {
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.getDefault())
                .format(new Date(millis));
    }

    private static String argsText(JSONObject record) {
        JSONArray args = record.optJSONArray("args");
        if (args == null || args.length() == 0) return "[]";
        StringBuilder out = new StringBuilder("[");
        for (int i = 0; i < args.length(); i++) {
            if (i > 0) out.append(", ");
            out.append(args.optString(i));
        }
        return out.append(']').toString();
    }

    private static String durationText(long micros) {
        if (micros < 1000L) return micros + " µs";
        return String.format(Locale.ROOT, "%.2f ms", micros / 1000.0);
    }

    private String cardDetails(JSONObject record) {
        StringBuilder out = new StringBuilder();
        out.append(getString(R.string.logs_args)).append("  ").append(argsText(record));
        if (!record.optString("threw", "").isEmpty()) {
            out.append('\n').append(getString(R.string.logs_threw)).append("  ")
                    .append(record.optString("threw", ""));
        } else {
            out.append('\n').append(getString(R.string.logs_result)).append("  ")
                    .append(record.optString("result", "null"));
        }
        if (!record.optString("bodyError", "").isEmpty()) {
            out.append('\n').append(getString(R.string.logs_body_error)).append("  ")
                    .append(record.optString("bodyError", ""));
        }
        if (record.optBoolean("altered", false)) {
            out.append('\n').append(getString(R.string.logs_altered));
        }
        return out.toString();
    }

    private void showDetails(JSONObject record) {
        String type = typeLabel(record);
        String target = record.optString("target", "?");
        StringBuilder out = new StringBuilder();
        out.append(getString(R.string.logs_kind)).append(": ").append(type).append('\n');
        out.append(getString(R.string.logs_target)).append(": ").append(target).append('\n');
        out.append(getString(R.string.logs_time)).append(": ")
                .append(timestamp(record.optLong("ts", 0L))).append('\n');
        out.append(getString(R.string.logs_source)).append(": ")
                .append(record.optString("source", "")).append('\n');
        out.append(getString(R.string.logs_thread)).append(": ")
                .append(record.optString("thread", "")).append('\n');
        if (record.optLong("ordinal", 0L) > 0L) {
            out.append(getString(R.string.logs_ordinal, record.optLong("ordinal", 0L))).append('\n');
        }
        out.append(getString(R.string.logs_duration)).append(": ")
                .append(durationText(record.optLong("durationUs", 0L))).append('\n');
        out.append('\n').append(getString(R.string.logs_args)).append(":\n")
                .append(argsText(record)).append('\n');
        if (!record.optString("threw", "").isEmpty()) {
            out.append('\n').append(getString(R.string.logs_threw)).append(":\n")
                    .append(record.optString("threw", "")).append('\n');
        } else {
            out.append('\n').append(getString(R.string.logs_result)).append(":\n")
                    .append(record.optString("result", "null")).append('\n');
        }
        if (!record.optString("bodyError", "").isEmpty()) {
            out.append('\n').append(getString(R.string.logs_body_error)).append(":\n")
                    .append(record.optString("bodyError", "")).append('\n');
        }
        if (record.optBoolean("altered", false)) {
            out.append('\n').append(getString(R.string.logs_altered)).append('\n');
        }
        out.append('\n').append(getString(R.string.logs_raw)).append(":\n")
                .append(record.toString());
        new MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.logs_detail_title, type, target))
                .setMessage(out.toString())
                .setPositiveButton(R.string.action_close, null)
                .show();
    }

    private int dp(float value) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics()));
    }

    private TextView badge(JSONObject record) {
        TextView view = new TextView(this);
        view.setText(typeLabel(record));
        view.setTextAppearance(this,
                com.google.android.material.R.style.TextAppearance_Material3_LabelMedium);
        view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        view.setTextColor(badgeForeground(record));
        GradientDrawable background = new GradientDrawable();
        background.setColor(badgeBackground(record));
        background.setCornerRadius(dp(100));
        view.setBackground(background);
        view.setPadding(dp(9), dp(3), dp(9), dp(3));
        return view;
    }

    private final class LogAdapter extends RecyclerView.Adapter<LogHolder> {
        private final List<JSONObject> items = new ArrayList<>();

        void replace(List<JSONObject> next) {
            items.clear();
            items.addAll(next);
            notifyDataSetChanged();
        }

        @NonNull
        @Override
        public LogHolder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            MaterialCardView card = new MaterialCardView(parent.getContext());
            RecyclerView.LayoutParams cardParams = new RecyclerView.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cardParams.bottomMargin = dp(10);
            card.setLayoutParams(cardParams);
            card.setCardElevation(dp(1));
            card.setClickable(true);
            card.setFocusable(true);

            LinearLayout content = new LinearLayout(parent.getContext());
            content.setOrientation(LinearLayout.VERTICAL);
            content.setPadding(dp(16), dp(14), dp(16), dp(14));
            card.addView(content, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            LinearLayout top = new LinearLayout(parent.getContext());
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            content.addView(top, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            LinearLayout right = new LinearLayout(parent.getContext());
            right.setOrientation(LinearLayout.VERTICAL);
            right.setGravity(Gravity.END);
            TextView time = textView(com.google.android.material.R.style
                    .TextAppearance_Material3_BodySmall);
            time.setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant));
            TextView ordinal = textView(com.google.android.material.R.style
                    .TextAppearance_Material3_LabelMedium);
            ordinal.setTextColor(themeColor(androidx.appcompat.R.attr.colorPrimary));
            right.addView(ordinal);
            right.addView(time);

            TextView target = textView(com.google.android.material.R.style
                    .TextAppearance_Material3_BodyMedium);
            target.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            target.setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurface));
            target.setPadding(0, dp(8), 0, 0);
            content.addView(target, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView body = textView(com.google.android.material.R.style
                    .TextAppearance_Material3_BodySmall);
            body.setTypeface(Typeface.MONOSPACE);
            body.setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant));
            body.setPadding(0, dp(6), 0, 0);
            body.setMaxLines(8);
            body.setEllipsize(android.text.TextUtils.TruncateAt.END);
            content.addView(body, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView meta = textView(com.google.android.material.R.style
                    .TextAppearance_Material3_BodySmall);
            meta.setTextColor(themeColor(com.google.android.material.R.attr.colorOnSurfaceVariant));
            meta.setPadding(0, dp(8), 0, 0);
            content.addView(meta, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            return new LogHolder(card, top, right, ordinal, time, target, body, meta);
        }

        @Override
        public void onBindViewHolder(@NonNull LogHolder holder, int position) {
            JSONObject record = items.get(position);
            holder.top.removeAllViews();
            holder.top.addView(badge(record));
            holder.top.addView(holder.right, new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            holder.right.setGravity(Gravity.END);
            holder.time.setText(timestamp(record.optLong("ts", 0L)));
            long ordinal = record.optLong("ordinal", 0L);
            holder.ordinal.setText(ordinal > 0 ? "#" + ordinal : "");
            holder.ordinal.setVisibility(ordinal > 0 ? View.VISIBLE : View.GONE);
            holder.target.setText(record.optString("target", "?"));
            holder.body.setText(cardDetails(record));
            StringBuilder meta = new StringBuilder();
            meta.append(getString(R.string.logs_duration)).append(' ')
                    .append(durationText(record.optLong("durationUs", 0L)));
            String source = record.optString("source", "");
            String thread = record.optString("thread", "");
            if (!source.isEmpty()) meta.append(" · ").append(source);
            if (!thread.isEmpty()) meta.append(" · ").append(thread);
            holder.meta.setText(meta.toString());
            holder.itemView.setOnClickListener(v -> {
                int at = holder.getBindingAdapterPosition();
                if (at != RecyclerView.NO_POSITION && at < items.size()) {
                    showDetails(items.get(at));
                }
            });
        }

        @Override
        public int getItemCount() {
            return items.size();
        }

        private TextView textView(int style) {
            TextView view = new TextView(LogActivity.this);
            view.setTextAppearance(LogActivity.this, style);
            return view;
        }
    }

    private static final class LogHolder extends RecyclerView.ViewHolder {
        final LinearLayout top;
        final LinearLayout right;
        final TextView ordinal;
        final TextView time;
        final TextView target;
        final TextView body;
        final TextView meta;

        LogHolder(MaterialCardView card, LinearLayout top, LinearLayout right, TextView ordinal,
                TextView time, TextView target, TextView body, TextView meta) {
            super(card);
            this.top = top;
            this.right = right;
            this.ordinal = ordinal;
            this.time = time;
            this.target = target;
            this.body = body;
            this.meta = meta;
        }
    }
}
