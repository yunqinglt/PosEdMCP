package dev.posedmcp;

import android.animation.ValueAnimator;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.transition.ChangeBounds;
import android.transition.TransitionManager;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.DecelerateInterpolator;
import android.view.animation.OvershootInterpolator;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.OnBackPressedCallback;
import androidx.annotation.NonNull;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.recyclerview.widget.RecyclerView;
import androidx.viewpager2.widget.ViewPager2;

import com.google.android.material.appbar.MaterialToolbar;
import com.google.android.material.button.MaterialButton;
import com.google.android.material.button.MaterialButtonToggleGroup;
import com.google.android.material.button.MaterialSplitButton;
import com.google.android.material.card.MaterialCardView;
import com.google.android.material.checkbox.MaterialCheckBox;
import com.google.android.material.color.DynamicColors;
import com.google.android.material.color.MaterialColors;
import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton;
import com.google.android.material.floatingactionbutton.FloatingActionButton;
import com.google.android.material.imageview.ShapeableImageView;
import com.google.android.material.listitem.ListItemCardView;
import com.google.android.material.listitem.ListItemLayout;
import com.google.android.material.materialswitch.MaterialSwitch;
import com.google.android.material.shape.RelativeCornerSize;
import com.google.android.material.shape.ShapeAppearanceModel;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import org.json.JSONObject;
import org.json.JSONArray;

import java.text.DateFormat;
import java.util.Date;
import java.util.List;

import dev.posedmcp.Logx;
import dev.posedmcp.a11y.AccessibilityBridge;
import dev.posedmcp.a11y.AccessibilityRepair;
import dev.posedmcp.deploy.DeployClient;
import dev.posedmcp.ipc.BridgeCredentials;
import dev.posedmcp.mcp.McpTool;
import dev.posedmcp.root.ProbeWindow;
import dev.posedmcp.share.ShareCodec;
import dev.posedmcp.state.HookGuard;
import dev.posedmcp.state.HookStore;
import dev.posedmcp.state.NativeInjectionStore;
import dev.posedmcp.state.Prefs;
import dev.posedmcp.state.SavedHook;
import dev.posedmcp.state.SavedScript;
import dev.posedmcp.state.ScriptStore;
import dev.posedmcp.tools.SpecialHooks;
import dev.posedmcp.xposed.LuaRuntime;

/** Main screens for the service, saved scripts, hooks and app information. */
public class MainActivity extends AppCompatActivity {

    private static final int REQUEST_NOTIFICATIONS = 100;
    private static final int REQUEST_EXPORT_LOGS = 101;
    private static final int REQUEST_IMPORT_SCRIPTS = 102;
    private static final int REQUEST_IMPORT_HOOKS = 103;
    private record Destination(int id, int label, int title, int icon) {}

    private static final Destination[] DESTINATIONS = {
            new Destination(R.id.page_service, R.string.tab_service, R.string.tab_service, R.drawable.ic_service),
            new Destination(R.id.page_scripts, R.string.tab_scripts, R.string.scripts_headline, R.drawable.ic_script),
            new Destination(R.id.page_hooks, R.string.tab_hooks, R.string.hooks_headline, R.drawable.ic_hook),
            new Destination(R.id.page_about, R.string.about, R.string.about, R.drawable.ic_about)
    };
    private java.io.File pendingLogExport;
    private boolean collectingLogs;

    private Prefs prefs;
    private View root;
    private LinearLayout statusContent;
    private LinearLayout scriptsContent;
    private LinearLayout hooksContent;
    private LinearLayout aboutContent;
    private ExtendedFloatingActionButton serviceFab;
    private FloatingActionButton logsFab;
    private TextView pageTitle;
    private ImageButton importButton;
    private ViewPager2 pager;
    private FrostedNavigation navigationBar;
    private FrostedEditBar editBar;
    private FrameLayout.LayoutParams navParams;
    private FrameLayout.LayoutParams editParams;
    private int selectedPage = R.id.page_service;
    private boolean lastServiceRunning;
    private Runnable updateListener;
    private boolean auxiliaryExpanded;
    private final Set<String> expandedApps = new LinkedHashSet<>();
    private final Set<String> expandedScripts = new LinkedHashSet<>();
    private final Set<String> selectedScriptIds = new LinkedHashSet<>();
    private final Set<String> selectedHookIds = new LinkedHashSet<>();
    private final Map<String, MaterialCheckBox> scriptSelectionBoxes = new LinkedHashMap<>();
    private final Map<String, MaterialCheckBox> hookSelectionBoxes = new LinkedHashMap<>();
    private boolean scriptSelecting;
    private boolean hookSelecting;

    /** Reads hook/script state off the main thread; UI callbacks land on it. */
    private final ExecutorService pageIo = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "posedmcp-page-io");
        t.setDaemon(true);
        return t;
    });
    private final AtomicInteger hooksGeneration = new AtomicInteger();
    private final AtomicInteger scriptsGeneration = new AtomicInteger();
    private volatile String hooksSignature = "";
    private volatile String scriptsSignature = "";

    /** The word the user has to type to arm hand-off mode. */
    private static final String HANDOFF_WORD = "HANDOFF";

    /** Ticks the hand-off countdown while the status tab is on screen. */
    private final android.os.Handler ui =
            new android.os.Handler(android.os.Looper.getMainLooper());
    private TextView handoffStatus;

    private final Runnable serviceStateCheck = new Runnable() {
        @Override
        public void run() {
            boolean running = isServiceRunning();
            if (lastServiceRunning != running) {
                lastServiceRunning = running;
                renderStatus();
                if (selectedPage == R.id.page_about) renderAbout();
            }
            ui.postDelayed(this, 500L);
        }
    };

    /** Redraws once, after the grace period, so a real fault is not missed. */
    private final Runnable a11yRecheck = new Runnable() {
        @Override
        public void run() {
            renderStatus();
        }
    };

    private final Runnable handoffTick = new Runnable() {
        @Override
        public void run() {
            if (prefs.handoffRemainingMs() <= 0L) {
                // It just lapsed. Redraw the tab rather than leave the page
                // claiming a mode that is over.
                renderStatus();
                return;
            }
            if (handoffStatus != null) {
                handoffStatus.setText(handoffLine());
            }
            ui.postDelayed(this, 1000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        // Before super.onCreate, so the wallpaper palette is in place before any
        // view resolves a colour against the theme.
        DynamicColors.applyToActivityIfAvailable(this);
        super.onCreate(savedInstanceState);
        if (savedInstanceState != null) {
            String pending = savedInstanceState.getString("pendingLogExport");
            if (pending != null) pendingLogExport = new java.io.File(pending);
            selectedPage = savedInstanceState.getInt("selectedPage", R.id.page_service);
            auxiliaryExpanded = savedInstanceState.getBoolean("auxiliaryExpanded");
            ArrayList<String> apps = savedInstanceState.getStringArrayList("expandedApps");
            ArrayList<String> scripts = savedInstanceState.getStringArrayList("expandedScripts");
            if (apps != null) expandedApps.addAll(apps);
            if (scripts != null) expandedScripts.addAll(scripts);
        }
        prefs = Prefs.of(this);
        prefs.ensureTokens();
        BridgeCredentials.publish(this, prefs.bridgeToken(), prefs.bridgePort());
        updateListener = () -> {
            if (!isFinishing() && !isDestroyed() && selectedPage == R.id.page_about) {
                renderAbout();
            }
        };
        UpdateChecker.setListener(updateListener);

        statusContent = column();
        scriptsContent = column();
        hooksContent = column();
        aboutContent = column();
        LinearLayout[] pageContents = {statusContent, scriptsContent, hooksContent, aboutContent};
        for (LinearLayout content : pageContents) {
            content.setPaddingRelative(dp(20), dp(4), dp(20), content.getPaddingBottom());
        }

        MaterialToolbar toolbar = new MaterialToolbar(this);
        boolean rootless = getResources().getBoolean(R.bool.rootless_build);
        addBuildTitle(toolbar, rootless);

        pager = new ViewPager2(this);
        FrameLayout pages = new FrameLayout(this);
        pages.addView(pager, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        navigationBar = new FrostedNavigation(this, pager);
        navParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        navParams.setMargins(dp(18), 0, dp(18), dp(16));
        pages.addView(navigationBar, navParams);

        editBar = new FrostedEditBar(this, pager);
        editBar.setActions(this::confirmDeleteSelected, this::exportSelected);
        editParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        editParams.setMargins(dp(18), 0, dp(18), dp(16));
        editBar.setVisibility(View.GONE);
        pages.addView(editBar, editParams);
        configurePager(pager, pageContents, navigationBar);

        serviceFab = new ExtendedFloatingActionButton(this);
        serviceFab.setOnClickListener(v -> {
            if (isServiceRunning()) {
                McpService.stop(this);
            } else {
                McpService.start(this);
            }
        });
        FrameLayout.LayoutParams fabParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.END);
        fabParams.setMarginEnd(dp(20));
        fabParams.bottomMargin = dp(96);
        pages.addView(serviceFab, fabParams);

        logsFab = new FloatingActionButton(this);
        logsFab.setImageResource(R.drawable.ic_logs);
        logsFab.setContentDescription(getString(R.string.logs_open));
        logsFab.setTooltipText(getString(R.string.logs_open));
        logsFab.setVisibility(View.GONE);
        logsFab.setOnClickListener(v -> startActivity(LogActivity.intent(this)));
        final FrameLayout.LayoutParams logsFabParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.END);
        logsFabParams.setMarginEnd(dp(20));
        logsFabParams.bottomMargin = dp(96);
        pages.addView(logsFab, logsFabParams);

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        root = layout;
        layout.setBackgroundColor(color(com.google.android.material.R.attr.colorSurface));
        layout.addView(toolbar, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER_VERTICAL);
        pageTitle = headline(getString(DESTINATIONS[pageIndex(selectedPage)].title()));
        titleRow.addView(pageTitle, new LinearLayout.LayoutParams(0,
                ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        importButton = new ImageButton(this);
        TypedValue importRipple = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless,
                importRipple, true);
        importButton.setBackgroundResource(importRipple.resourceId);
        importButton.setScaleType(ImageView.ScaleType.CENTER);
        importButton.setImageResource(R.drawable.ic_import);
        importButton.setImageTintList(ColorStateList.valueOf(
                color(com.google.android.material.R.attr.colorOnSurfaceVariant)));
        importButton.setContentDescription(getString(R.string.action_import));
        importButton.setTooltipText(getString(R.string.action_import));
        importButton.setOnClickListener(v -> onImportClicked());
        importButton.setVisibility(View.GONE);
        LinearLayout.LayoutParams importParams = new LinearLayout.LayoutParams(dp(44), dp(44));
        importParams.setMarginEnd(dp(12));
        titleRow.addView(importButton, importParams);
        layout.addView(titleRow, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT));

        layout.addView(pages, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                0, 1f));
        navigationBar.addOnLayoutChangeListener((view, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            int navTopInset = navParams.bottomMargin + b - t;
            int fabBottom = navTopInset + dp(12);
            if (fabParams.bottomMargin != fabBottom) {
                fabParams.bottomMargin = fabBottom;
                serviceFab.setLayoutParams(fabParams);
                logsFabParams.bottomMargin = fabBottom;
                logsFab.setLayoutParams(logsFabParams);
            }
            for (LinearLayout content : pageContents) {
                int padding = navTopInset + dp(content == statusContent
                        || content == aboutContent ? 80 : 16);
                if (content.getPaddingBottom() != padding) {
                    content.setPaddingRelative(dp(20), dp(4), dp(20), padding);
                }
            }
        });
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        ViewCompat.setOnApplyWindowInsetsListener(layout, (view, insets) -> {
            Insets safe = insets.getInsets(WindowInsetsCompat.Type.systemBars()
                    | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(safe.left, safe.top, safe.right, 0);
            navParams.bottomMargin = safe.bottom + dp(16);
            navigationBar.setLayoutParams(navParams);
            if (editParams != null) {
                editParams.bottomMargin = safe.bottom + dp(16);
                editBar.setLayoutParams(editParams);
            }
            return WindowInsetsCompat.CONSUMED;
        });
        setContentView(layout);
        // AppCompat recreates this activity for a day/night change. If the old
        // window was captured by the toggle, put it over the newly themed UI
        // before its first draw; it will be opened by a circular reveal.
        ThemeTransition.attachIfPending(this);

        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() {
                if (scriptSelecting || hookSelecting) {
                    exitSelection();
                } else {
                    finish();
                }
            }
        });

        selectPage(selectedPage);

        ensureNotificationPermission();

        // Opening the app is the user asking for the server to be up; there is
        // no other way to start it without adb.
        McpService.start(this);
    }

    private void configurePager(ViewPager2 pager, LinearLayout[] contents,
            FrostedNavigation floatingBar) {
        ScrollView[] pageViews = new ScrollView[contents.length];
        for (int i = 0; i < contents.length; i++) {
            pageViews[i] = scrolled(contents[i]);
            pageViews[i].setOnScrollChangeListener((v, x, y, oldX, oldY) -> {
                floatingBar.invalidate();
                if (editBar != null) editBar.invalidate();
            });
            contents[i].addOnLayoutChangeListener(
                    (v, l, t, r, b, oldL, oldT, oldR, oldB) -> {
                        floatingBar.invalidate();
                        if (editBar != null) editBar.invalidate();
                    });
        }
        pager.setAdapter(new RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            @Override public int getItemCount() {
                return pageViews.length;
            }

            @NonNull
            @Override public RecyclerView.ViewHolder onCreateViewHolder(@NonNull ViewGroup parent,
                    int viewType) {
                FrameLayout container = new FrameLayout(parent.getContext());
                container.setLayoutParams(new RecyclerView.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
                return new RecyclerView.ViewHolder(container) {};
            }

            @Override public void onBindViewHolder(@NonNull RecyclerView.ViewHolder holder,
                    int position) {
                FrameLayout container = (FrameLayout) holder.itemView;
                ScrollView view = pageViews[position];
                if (view.getParent() == container) return;
                if (view.getParent() instanceof ViewGroup previous) previous.removeView(view);
                container.removeAllViews();
                container.addView(view, new FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            }
        });
        // Four fixed pages keep their scroll positions and drawer contents while swiping.
        pager.setOffscreenPageLimit(DESTINATIONS.length - 1);
        boolean animate = ValueAnimator.areAnimatorsEnabled();
        if (animate) {
            pager.setPageTransformer((view, position) -> {
                float distance = Math.min(Math.abs(position), 1f);
                view.setAlpha(1f - 0.34f * distance);
                view.setTranslationY(dp(12) * distance);
            });
        }
        pager.setCurrentItem(pageIndex(selectedPage), false);
        for (int i = 0; i < DESTINATIONS.length; i++) {
            int position = i;
            Destination destination = DESTINATIONS[i];
            floatingBar.addDestination(destination.id(), destination.icon(), destination.label(),
                    () -> pager.setCurrentItem(position, animate));
        }
        floatingBar.selectDestination(DESTINATIONS[pager.getCurrentItem()].id(), false);
        pager.registerOnPageChangeCallback(new ViewPager2.OnPageChangeCallback() {
            @Override public void onPageScrolled(int position, float offset, int offsetPixels) {
                floatingBar.invalidate();
                if (editBar != null) editBar.invalidate();
            }

            @Override public void onPageSelected(int position) {
                Destination destination = DESTINATIONS[position];
                int page = destination.id();
                if (pageTitle == null || page == selectedPage) return;
                floatingBar.selectDestination(page, animate);
                selectPage(page);
                pageTitle.animate().cancel();
                pageTitle.setText(destination.title());
                if (animate) {
                    pageTitle.setAlpha(0f);
                    pageTitle.setTranslationY(dp(6));
                    pageTitle.animate().alpha(1f).translationY(0f).setDuration(180)
                            .setInterpolator(new DecelerateInterpolator()).start();
                }
                if (page == R.id.page_service) renderStatus();
                if (page == R.id.page_scripts) renderScripts();
                if (page == R.id.page_hooks) renderHooks();
                if (page == R.id.page_about) renderAbout();
            }
        });
    }

    private int pageIndex(int page) {
        for (int i = 0; i < DESTINATIONS.length; i++) {
            if (DESTINATIONS[i].id() == page) return i;
        }
        return 0;
    }

    private void addBuildTitle(MaterialToolbar toolbar, boolean rootless) {
        LinearLayout heading = new LinearLayout(this);
        heading.setOrientation(LinearLayout.HORIZONTAL);
        heading.setGravity(Gravity.CENTER_VERTICAL);

        TextView name = new TextView(this);
        name.setText(R.string.app_name);
        name.setTextAppearance(com.google.android.material.R.style
                .TextAppearance_Material3_TitleLarge);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        heading.addView(name, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (rootless) {
            addBuildBadge(heading, R.string.rootless_badge,
                    com.google.android.material.R.attr.colorSecondaryContainer,
                    com.google.android.material.R.attr.colorOnSecondaryContainer);
        }
        if (BuildConfig.DIAGNOSTIC_BUILD) {
            addBuildBadge(heading, R.string.debug_badge,
                    com.google.android.material.R.attr.colorTertiaryContainer,
                    com.google.android.material.R.attr.colorOnTertiaryContainer);
        }

        ImageButton themeButton = new ImageButton(this);
        TypedValue ripple = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, ripple, true);
        themeButton.setBackgroundResource(ripple.resourceId);
        themeButton.setScaleType(ImageView.ScaleType.CENTER);
        updateThemeButton(themeButton, ThemeMode.read(this));
        LinearLayout.LayoutParams themeParams = new LinearLayout.LayoutParams(dp(40), dp(40));
        themeParams.setMarginStart(dp(4));
        heading.addView(themeButton, themeParams);
        themeButton.setOnClickListener(v -> cycleTheme(themeButton));

        toolbar.addView(heading, new androidx.appcompat.widget.Toolbar.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.START | Gravity.CENTER_VERTICAL));
    }

    private void updateThemeButton(ImageButton button, String mode) {
        button.setImageResource(ThemeMode.iconRes(mode));
        button.setImageTintList(ColorStateList.valueOf(
                color(com.google.android.material.R.attr.colorOnSurfaceVariant)));
        String label = getString(ThemeMode.labelRes(mode));
        button.setContentDescription(label);
        button.setTooltipText(label);
    }

    private void cycleTheme(ImageButton button) {
        String current = ThemeMode.read(this);
        String next = ThemeMode.next(current);
        if (ThemeMode.isDark(this, current) == ThemeMode.isDark(this, next)) {
            // The mode changed (for example light -> system on a light phone)
            // but the palette did not; no flash, just remember the new mode.
            ThemeMode.setAndApply(this, next);
            updateThemeButton(button, next);
            return;
        }
        transitionTheme(button, next);
    }

    /**
     * Capture the current window, switch palette, then reveal the newly drawn
     * activity through that snapshot from the button. Waiting for AppCompat's
     * recreation before animating is what removes both the flat mask and the
     * abrupt redraw at the end of the old reveal.
     */
    private void transitionTheme(ImageButton button, String next) {
        button.setEnabled(false);
        ThemeTransition.captureAndApply(this, button, () -> {
            try {
                ThemeMode.setAndApply(MainActivity.this, next);
            } finally {
                button.setEnabled(true);
            }
        });
    }

    private void addBuildBadge(LinearLayout heading, int label, int background, int foreground) {
        TextView badge = new TextView(this);
        badge.setText(label);
        badge.setTextAppearance(com.google.android.material.R.style
                .TextAppearance_Material3_LabelMedium);
        badge.setSingleLine(true);
        badge.setPadding(dp(10), dp(3), dp(10), dp(3));
        badge.setTextColor(color(foreground));
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(color(background));
        pill.setCornerRadius(dp(100));
        badge.setBackground(pill);
        LinearLayout.LayoutParams badgeParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        badgeParams.setMarginStart(dp(8));
        heading.addView(badge, badgeParams);
    }

    @Override
    protected void onResume() {
        super.onResume();
        UpdateChecker.refresh(this);
        lastServiceRunning = isServiceRunning();
        renderStatus();
        renderScripts();
        renderHooks();
        if (aboutContent.getChildCount() == 0 || selectedPage == R.id.page_about) renderAbout();
        ui.post(serviceStateCheck);
    }

    @Override
    protected void onPause() {
        super.onPause();
        // Nothing on screen to count down for.
        ui.removeCallbacks(handoffTick);
        ui.removeCallbacks(a11yRecheck);
        ui.removeCallbacks(serviceStateCheck);
    }

    @Override
    protected void onDestroy() {
        UpdateChecker.clearListener(updateListener);
        pageIo.shutdownNow();
        super.onDestroy();
    }

    private void selectPage(int page) {
        selectedPage = page;
        serviceFab.setVisibility(page == R.id.page_service ? View.VISIBLE : View.GONE);
        if (logsFab != null) {
            logsFab.setVisibility(page == R.id.page_about ? View.VISIBLE : View.GONE);
        }
        if (importButton != null) {
            boolean importing = page == R.id.page_scripts || page == R.id.page_hooks;
            importButton.setVisibility(importing && !scriptSelecting && !hookSelecting
                    ? View.VISIBLE : View.GONE);
        }
        if (page != R.id.page_service) {
            ui.removeCallbacks(handoffTick);
            ui.removeCallbacks(a11yRecheck);
        }
    }

    private void exportLogs() {
        if (collectingLogs) return;
        collectingLogs = true;
        toast(getString(R.string.logs_collecting));
        new Thread(() -> {
            try {
                java.io.File bundle = dev.posedmcp.diagnostics.DiagnosticBundle.create(this);
                runOnUiThread(() -> {
                    collectingLogs = false;
                    if (isFinishing() || isDestroyed()) return;
                    pendingLogExport = bundle;
                    try {
                        startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT)
                                .addCategory(Intent.CATEGORY_OPENABLE).setType("application/zip")
                                .putExtra(Intent.EXTRA_TITLE, bundle.getName()), REQUEST_EXPORT_LOGS);
                    } catch (Exception e) { toast(getString(R.string.logs_failed, e.getMessage())); }
                });
            } catch (Exception e) {
                Logx.e("diagnostic export failed", e);
                runOnUiThread(() -> {
                    collectingLogs = false;
                    toast(getString(R.string.logs_failed, e.getMessage()));
                });
            }
        }, "posedmcp-log-bundle").start();
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        if (pendingLogExport != null) state.putString("pendingLogExport", pendingLogExport.getPath());
        state.putInt("selectedPage", selectedPage);
        state.putBoolean("auxiliaryExpanded", auxiliaryExpanded);
        state.putStringArrayList("expandedApps", new ArrayList<>(expandedApps));
        state.putStringArrayList("expandedScripts", new ArrayList<>(expandedScripts));
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == REQUEST_IMPORT_SCRIPTS || request == REQUEST_IMPORT_HOOKS) {
            handleImportResult(request, result, data);
            return;
        }
        if (request != REQUEST_EXPORT_LOGS) return;
        java.io.File source = pendingLogExport;
        pendingLogExport = null;
        if (result != RESULT_OK || data == null || data.getData() == null || source == null) return;
        Uri uri = data.getData();
        new Thread(() -> {
            try (java.io.InputStream in = new java.io.FileInputStream(source);
                    java.io.OutputStream out = getContentResolver().openOutputStream(uri, "wt")) {
                if (out == null) throw new java.io.IOException("Cannot open destination");
                byte[] buffer = new byte[8192];
                int n;
                while ((n = in.read(buffer)) != -1) out.write(buffer, 0, n);
                runOnUiThread(() -> toast(getString(R.string.logs_saved)));
            } catch (Exception e) {
                runOnUiThread(() -> toast(getString(R.string.logs_failed, e.getMessage())));
            }
        }, "posedmcp-log-save").start();
    }

    // ---- special settings --------------------------------------------------

    /** Kept so a change can replace the dialog it was made in. */
    private AlertDialog specialDialog;

    /**
     * The countermeasures that ship inside this APK.
     *
     * <p>What is offered depends on the phone: each one is written against a
     * particular manufacturer's background-app killer, and a switch for a killer
     * this phone does not have would be a switch that does nothing. So this asks
     * whether the component the countermeasure is about is installed, rather
     * than trying to read a ROM name out of a property.
     */
    private void showSpecialSettings() {
        if (specialDialog != null) {
            specialDialog.dismiss();
            specialDialog = null;
        }

        LinearLayout content = column();
        content.addView(body(getString(R.string.special_intro)));
        content.addView(runtimePolicyCard());

        List<SpecialHooks.Spec> specs = SpecialHooks.available(this);
        if (specs.isEmpty()) {
            content.addView(section(getString(R.string.special_settings)));
            content.addView(body(getString(R.string.special_none)));
        } else {
            for (SpecialHooks.Spec spec : specs) {
                content.addView(specialCard(spec));
            }
        }

        content.addView(section(getString(R.string.probe_section)));
        content.addView(body(getString(R.string.probe_intro)));
        content.addView(probeCard());

        specialDialog = new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.special_settings)
                .setView(scrolled(content))
                .setPositiveButton(R.string.action_close, null)
                .show();
    }

    private View runtimePolicyCard() {
        LinearLayout content = column();
        content.addView(section(getString(R.string.scope_policy_title)));
        content.addView(body(getString(R.string.scope_policy_body)));
        JSONObject policy = dev.posedmcp.state.RuntimePolicy.read(this);
        boolean concealOn = policy.optBoolean("concealment", true);
        boolean extendedOn = concealOn && policy.optBoolean("concealment_extended", false);
        boolean nativeSupported = dev.posedmcp.xposed.NativeHookProfiles.current().supported;
        MaterialSwitch concealment = new MaterialSwitch(this);
        concealment.setText(R.string.scope_concealment);
        concealment.setChecked(concealOn);
        content.addView(concealment);
        content.addView(body(getString(R.string.scope_concealment_body)));
        MaterialSwitch nativeFiles = new MaterialSwitch(this);
        nativeFiles.setText(R.string.scope_native_files);
        nativeFiles.setChecked(nativeSupported && concealOn
                && policy.optBoolean("concealment_native_files", false));
        nativeFiles.setEnabled(nativeSupported && concealOn);
        content.addView(nativeFiles);
        content.addView(body(getString(R.string.scope_native_files_body)));
        MaterialSwitch extended = new MaterialSwitch(this);
        extended.setText(R.string.scope_extended);
        extended.setChecked(extendedOn);
        extended.setEnabled(concealOn);
        content.addView(extended);
        content.addView(body(getString(R.string.scope_extended_body)));
        EditText targets = new EditText(this);
        targets.setHint(R.string.scope_extended_targets);
        targets.setMinLines(2);
        targets.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        JSONArray selected = policy.optJSONArray("concealment_extended_packages");
        StringBuilder selectedText = new StringBuilder();
        if (selected != null) for (int i = 0; i < selected.length(); i++) {
            if (i > 0) selectedText.append('\n');
            selectedText.append(selected.optString(i));
        }
        targets.setText(selectedText.toString());
        content.addView(targets);
        MaterialSwitch nativeMount = new MaterialSwitch(this);
        nativeMount.setText(R.string.scope_native_mount);
        nativeMount.setChecked(nativeSupported && extendedOn
                && policy.optBoolean("concealment_native_mount", false));
        nativeMount.setEnabled(nativeSupported && extendedOn);
        content.addView(nativeMount);
        content.addView(body(getString(R.string.scope_native_mount_body)));
        concealment.setOnCheckedChangeListener((button, checked) -> {
            if (!checked) {
                // The children keep their stored values only while the master
                // is on. Leaving them checked here is how an experimental
                // native hook came back on by itself when the master was
                // switched on again weeks later.
                nativeFiles.setChecked(false);
                extended.setChecked(false);
                nativeMount.setChecked(false);
            }
            nativeFiles.setEnabled(nativeSupported && checked);
            extended.setEnabled(checked);
            nativeMount.setEnabled(nativeSupported && checked && extended.isChecked());
        });
        extended.setOnCheckedChangeListener((button, checked) ->
                nativeMount.setEnabled(nativeSupported && concealment.isChecked() && checked));
        MaterialSwitch dns = new MaterialSwitch(this);
        dns.setText(R.string.scope_ad_dns);
        dns.setChecked(policy.optBoolean("ad_dns_enabled", false));
        content.addView(dns);
        content.addView(body(getString(R.string.scope_ad_dns_body)));
        EditText domains = new EditText(this);
        domains.setHint(R.string.scope_domain_hint);
        domains.setMinLines(3);
        domains.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        JSONArray entries = policy.optJSONArray("ad_domains");
        StringBuilder text = new StringBuilder();
        if (entries != null) for (int i = 0; i < entries.length(); i++) {
            if (i > 0) text.append('\n');
            text.append(entries.optString(i));
        }
        domains.setText(text.toString());
        content.addView(domains);
        content.addView(tonalButton(getString(R.string.scope_policy_save), view -> {
            final String[] selectedPackages;
            try { selectedPackages = dev.posedmcp.state.PackageTargets.parse(targets.getText().toString()); }
            catch (IllegalArgumentException error) { targets.setError(error.getMessage()); return; }
            try {
                String[] rules = dev.posedmcp.state.DomainRules.parse(domains.getText().toString());
                boolean concealNow = concealment.isChecked();
                boolean extendedNow = concealNow && extended.isChecked();
                policy.put("concealment", concealNow)
                        .put("concealment_native_files",
                                nativeSupported && concealNow && nativeFiles.isChecked())
                        .put("concealment_native_mount",
                                nativeSupported && extendedNow && nativeMount.isChecked())
                        .put("concealment_extended", extendedNow)
                        .put("concealment_extended_packages", new JSONArray(selectedPackages))
                        .put("ad_dns_enabled", dns.isChecked()).put("ad_domains", new JSONArray(rules));
                dev.posedmcp.state.RuntimePolicy.save(this, policy);
                toast(getString(R.string.scope_policy_saved));
            } catch (Exception e) { domains.setError(e.getMessage()); }
        }));
        return content;
    }

    /**
     * One countermeasure: what it does, whether it is on, and the one control.
     *
     * <p>There is no delete here, and the Hooks page does not show these either.
     * Turning one off leaves it in the library and out of every process; a
     * countermeasure somebody can remove by accident is one they then have to
     * remember how to put back.
     */
    private View specialCard(SpecialHooks.Spec spec) {
        MaterialCardView card = new MaterialCardView(this);
        card.setCardElevation(dp(1));
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardParams.topMargin = dp(16);
        card.setLayoutParams(cardParams);

        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        inner.setPadding(pad, pad, pad, dp(12));

        inner.addView(title(getString(spec.titleRes)));
        inner.addView(body(getString(spec.blurbRes)));

        SavedHook stored = SpecialHooks.stored(this, spec);
        boolean on = stored != null && stored.enabled;
        String state = stored == null ? getString(R.string.special_state_never)
                : getString(on ? R.string.special_state_on : R.string.special_state_off);
        inner.addView(caption(state));

        MaterialButton action = tonalButton(
                getString(on ? R.string.special_pause
                        : stored == null ? R.string.special_arm_confirm
                                : R.string.special_resume),
                v -> {
                    if (on) {
                        setSpecial(spec, false);
                    } else {
                        confirmSpecial(spec);
                    }
                });
        inner.addView(action);

        card.addView(inner);
        return card;
    }

    /**
     * What the user has to have done before this switch can mean anything.
     *
     * <p>Said here rather than in the blurb because it is the part that is easy
     * to skip: the hook lives in the system framework, so the module has to be
     * scoped to that process and the phone has to have been restarted since.
     * Otherwise the switch reads "on" while nothing is hooked, which is the
     * worst of both answers.
     */
    private void confirmSpecial(SpecialHooks.Spec spec) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.special_arm_title)
                .setMessage(getString(R.string.special_arm_body,
                        getString(R.string.special_scope_system)))
                .setNegativeButton(R.string.special_arm_cancel, null)
                .setPositiveButton(R.string.special_arm_confirm, (d, w) -> setSpecial(spec, true))
                .show();
    }

    private void setSpecial(SpecialHooks.Spec spec, boolean on) {
        McpService service = McpService.instance();
        boolean running = service != null && service.isRunning();

        if (on) {
            SavedHook hook = SpecialHooks.turnOn(this, spec);
            if (hook == null) {
                toast(getString(R.string.toast_special_missing));
                return;
            }
            // Into the processes that are up right now: a switch that only took
            // effect at the next restart would be describing a state it is not in.
            if (running) {
                service.armHook(hook);
            }
            toast(getString(R.string.toast_special_on));
        } else {
            SavedHook hook = SpecialHooks.turnOff(this, spec);
            if (hook != null && running) {
                service.disarmHook(hook);
            }
            toast(getString(R.string.toast_special_off));
        }
        renderHooks();
        showSpecialSettings();
    }

    /**
     * The manual probe: the floating button that freezes the app in front.
     *
     * <p>Everything about starting a freeze lives behind that button - nothing
     * on this card, and no tool, can start one. The agent's side of the probe
     * (reading the frozen state, asking for the release) is a separate matter;
     * this card is the user's side only.
     */
    private View probeCard() {
        MaterialCardView card = new MaterialCardView(this);
        card.setCardElevation(dp(1));
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardParams.topMargin = dp(16);
        card.setLayoutParams(cardParams);

        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        inner.setPadding(pad, pad, pad, pad);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        TextView label = new TextView(this);
        label.setText(R.string.probe_window_label);
        label.setTextAppearance(com.google.android.material.R.style
                .TextAppearance_Material3_BodyLarge);
        row.addView(label, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        MaterialSwitch toggle = new MaterialSwitch(this);
        toggle.setChecked(Prefs.of(this).probeWindowEnabled());
        toggle.setOnCheckedChangeListener((v, on) -> {
            if (on && !Settings.canDrawOverlays(this)) {
                // The window cannot exist without this; offering the switch as
                // if it could would be describing a state the phone is not in.
                toast(getString(R.string.toast_probe_refused_overlay));
                ((MaterialSwitch) v).setChecked(false);
                return;
            }
            Prefs.of(this).setProbeWindowEnabled(on);
            if (on) {
                ProbeWindow.show(this);
            } else {
                ProbeWindow.dismiss();
            }
        });
        row.addView(toggle);
        inner.addView(row);

        // Which backend a freeze will run on, probed on this device. The
        // cgroup freezer is preferred where it exists; the label says
        // experimental because the ROMs run their own background freeze on
        // the same files.
        TextView backend = caption(getString(R.string.probe_backend_row,
                getString(R.string.probe_backend_checking)));
        inner.addView(backend);
        Thread backendProbe = new Thread(() -> {
            dev.posedmcp.root.ProbeBackend.Kind kind =
                    dev.posedmcp.root.ProbeBackend.detect();
            runOnUiThread(() -> backend.setText(getString(R.string.probe_backend_row,
                    getString(kind == dev.posedmcp.root.ProbeBackend.Kind.CGROUP
                            ? R.string.probe_backend_cgroup
                            : R.string.probe_backend_signal))));
        }, "posedmcp-backend-detect");
        backendProbe.setDaemon(true);
        backendProbe.start();

        inner.addView(caption(getString(R.string.probe_duration_label)));

        MaterialButtonToggleGroup group = new MaterialButtonToggleGroup(this);
        group.setSingleSelection(true);
        group.setSelectionRequired(true);
        int[] seconds = Prefs.PROBE_FREEZE_CHOICES;
        int[] labels = {R.string.probe_duration_30s, R.string.probe_duration_60s,
                R.string.probe_duration_300s};
        for (int i = 0; i < seconds.length; i++) {
            MaterialButton choice = new MaterialButton(this, null,
                    com.google.android.material.R.attr.materialButtonOutlinedStyle);
            choice.setText(labels[i]);
            choice.setAllCaps(false);
            group.addView(choice, new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            if (Prefs.of(this).probeFreezeSeconds() == seconds[i]) {
                choice.setChecked(true);
            }
            final int secs = seconds[i];
            choice.setOnClickListener(v -> Prefs.of(this).setProbeFreezeSeconds(secs));
        }
        inner.addView(group, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        card.addView(inner);
        return card;
    }

    // ---- about -------------------------------------------------------------

    private static final String PROFILE_ID = "YunQingLT";
    private static final String PROJECT_URL = "https://github.com/yunqinglt/PosEdMCP";

    private void renderAbout() {
        aboutContent.removeAllViews();
        ShapeableImageView avatar = new ShapeableImageView(this);
        avatar.setImageResource(R.drawable.myprofile);
        avatar.setScaleType(ImageView.ScaleType.CENTER_CROP);
        avatar.setShapeAppearanceModel(new ShapeAppearanceModel.Builder()
                .setAllCornerSizes(new RelativeCornerSize(0.5f))
                .build());
        avatar.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        UpdateChecker.Info update = UpdateChecker.info(this);
        boolean hasUpdate = update != null && update.available;
        String supporting = hasUpdate
                ? getString(R.string.about_update_available, update.version) + "\n" + PROJECT_URL
                : PROJECT_URL;
        LinearLayout profile = listRow(PROFILE_ID, listSupportingText(supporting), 0,
                listIcon(R.drawable.ic_chevron));
        LinearLayout.LayoutParams avatarParams = new LinearLayout.LayoutParams(dp(88), dp(88));
        avatarParams.setMarginEnd(dp(16));
        profile.addView(avatar, 0, avatarParams);
        addEntries(aboutContent, listEntry(profile, () -> {
            if (hasUpdate) downloadUpdate(update);
            else openUrl(PROJECT_URL);
        }));

        aboutContent.addView(section(getString(R.string.about_framework)));
        TextView framework = title(frameworkLine());
        TextView source = body(frameworkSource());
        LinearLayout info = cardContent();
        info.addView(framework);
        info.addView(source);
        aboutContent.addView(card(info));

        aboutContent.addView(section(getString(R.string.section_app_settings)));
        addEntries(aboutContent,
                settingsEntry(R.string.special_settings, null, 0, this::showSpecialSettings),
                settingsEntry(BuildConfig.DIAGNOSTIC_BUILD ? R.string.export_debug_logs : R.string.export_logs,
                        null, 0, this::exportLogs));

        aboutContent.addView(section(getString(R.string.section_tools)));
        aboutContent.addView(toolsCard());

        // The framework report requires a bridge round trip.
        McpService service = McpService.instance();
        if (selectedPage == R.id.page_about && service != null && service.isRunning()) {
            new Thread(() -> {
                service.refreshFramework();
                runOnUiThread(() -> {
                    framework.setText(frameworkLine());
                    source.setText(frameworkSource());
                });
            }, "posedmcp-about").start();
        }
    }

    private String frameworkLine() {
        McpService service = McpService.instance();
        if (service == null || !service.isRunning()) {
            return getString(R.string.about_not_running);
        }
        String reported = service.frameworkReport();
        return reported.isEmpty() ? getString(R.string.about_not_reported) : reported;
    }

    private String frameworkSource() {
        McpService service = McpService.instance();
        String from = service == null ? "" : service.frameworkFrom();
        if (!from.isEmpty()) {
            return getString(R.string.about_reported_by, from);
        }
        return getString(R.string.about_start_an_app);
    }

    private void openUrl(String url) {
        try {
            startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        } catch (Throwable t) {
            toast(getString(R.string.toast_no_app_for_url, url));
        }
    }

    private void downloadUpdate(UpdateChecker.Info update) {
        try {
            android.app.DownloadManager manager =
                    getSystemService(android.app.DownloadManager.class);
            if (manager != null && update.apkUrl != null && !update.apkUrl.isEmpty()) {
                android.app.DownloadManager.Request request =
                        new android.app.DownloadManager.Request(Uri.parse(update.apkUrl));
                request.setMimeType("application/vnd.android.package-archive");
                request.setTitle("PosEdMCP " + update.version);
                request.setDescription(getString(R.string.about_update_downloading));
                request.setDestinationInExternalPublicDir(android.os.Environment.DIRECTORY_DOWNLOADS,
                        "PosEdMCP-" + update.version
                                + (getResources().getBoolean(R.bool.rootless_build)
                                ? "-rootless" : "") + ".apk");
                request.setNotificationVisibility(
                        android.app.DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
                manager.enqueue(request);
                toast(getString(R.string.about_update_download_started, update.version));
                return;
            }
        } catch (Throwable t) {
            Logx.w("update download failed: " + t);
        }
        openUrl(update.apkUrl != null && !update.apkUrl.isEmpty() ? update.apkUrl : PROJECT_URL);
    }

    // ---- service page ------------------------------------------------------

    private boolean isServiceRunning() {
        McpService service = McpService.instance();
        return service != null && service.isRunning();
    }

    private void renderStatus() {
        // Split button icons must be bound after the service page becomes visible.
        if (selectedPage != R.id.page_service) return;
        statusContent.removeAllViews();

        McpService service = McpService.instance();
        boolean running = service != null && service.isRunning();
        lastServiceRunning = running;
        updateServiceFab(running);

        statusContent.addView(serviceStatusCard(service, running));
        renderEndpoint();
        renderPermissions();
        statusContent.addView(auxiliaryCard());

        statusContent.addView(section(getString(R.string.section_confirmation_policy)));
        statusContent.addView(body(getString(R.string.body_confirmation_policy)));
        statusContent.addView(toggle(getString(R.string.toggle_confirm_screen), prefs.confirmScreen(),
                checked -> prefs.setConfirm("confirm_screen", checked)));
        statusContent.addView(toggle(getString(R.string.toggle_confirm_input), prefs.confirmInput(),
                checked -> prefs.setConfirm("confirm_input", checked)));
        statusContent.addView(toggle(getString(R.string.toggle_confirm_plugin), prefs.confirmPlugin(),
                checked -> prefs.setConfirm("confirm_plugin", checked)));
        statusContent.addView(toggle(getString(R.string.toggle_autostart), prefs.autostart(),
                checked -> prefs.setAutostart(checked)));

        statusContent.addView(section(getString(R.string.section_handoff)));
        renderHandoff();
    }

    private void updateServiceFab(boolean running) {
        serviceFab.setText(running ? R.string.action_stop_service : R.string.action_start_service);
        serviceFab.setIconResource(running ? R.drawable.ic_stop : R.drawable.ic_play);
        serviceFab.setBackgroundTintList(ColorStateList.valueOf(color(running
                ? androidx.appcompat.R.attr.colorPrimary
                : com.google.android.material.R.attr.colorSurfaceContainerHighest)));
        ColorStateList foreground = ColorStateList.valueOf(color(running
                ? com.google.android.material.R.attr.colorOnPrimary
                : com.google.android.material.R.attr.colorOnSurface));
        serviceFab.setTextColor(foreground);
        serviceFab.setIconTint(foreground);
    }

    private View serviceStatusCard(McpService service, boolean running) {
        LinearLayout details = cardContent();
        int foreground = color(running ? com.google.android.material.R.attr.colorOnPrimaryContainer
                : com.google.android.material.R.attr.colorOnSurface);
        TextView state = title(getString(running ? R.string.value_running : R.string.value_stopped));
        state.setTextAppearance(com.google.android.material.R.style
                .TextAppearance_Material3_HeadlineSmall_Emphasized);
        state.setTextColor(foreground);
        details.addView(state);
        if (running) {
            details.addView(statusDetail(R.string.label_system_bridge,
                    getString(service.systemBridgeConnected()
                            ? R.string.value_connected : R.string.value_offline), foreground));
            details.addView(statusDetail(R.string.label_bridge_port,
                    String.valueOf(service.bridgePort()), foreground));
            details.addView(statusDetail(R.string.label_module_processes,
                    getString(R.string.value_processes_connected, service.connectedPeers()),
                    foreground));
        }
        MaterialCardView card = card(details);
        card.setCardBackgroundColor(color(running
                ? com.google.android.material.R.attr.colorPrimaryContainer
                : com.google.android.material.R.attr.colorSurfaceContainerLow));
        return card;
    }

    private TextView statusDetail(int label, String value, int foreground) {
        TextView detail = listSupportingText(getString(R.string.entry_status, getString(label), value));
        detail.setTextColor(foreground);
        return detail;
    }

    private void renderEndpoint() {
        statusContent.addView(section(getString(R.string.section_endpoint)));
        boolean lan = prefs.mcpLanAccess();
        List<String> urls = dev.posedmcp.mcp.EndpointAddresses.urls(prefs.mcpPort(), lan);
        String url = urls.get(0);

        MaterialSplitButton urlActions = splitActions(R.string.action_copy_url,
                () -> copy(getString(R.string.clip_url), url, false),
                R.drawable.ic_expand, R.string.action_view_addresses, () -> showAddresses(urls));
        MaterialSplitButton tokenActions = splitActions(R.string.action_copy_token,
                () -> copy(getString(R.string.clip_token), prefs.mcpToken(), true),
                R.drawable.ic_refresh, R.string.action_rotate, this::rotateTokens);
        addEntries(statusContent, valueEntry(R.string.label_mcp_endpoint, url, urlActions),
                valueEntry(R.string.label_bearer_token, prefs.mcpToken(), tokenActions));

        MaterialButton networkButton = outlinedButton(getString(lan
                ? R.string.action_mcp_local : R.string.action_mcp_lan), view -> {
            view.setEnabled(false);
            new Thread(() -> {
                String error = null;
                try {
                    McpService current = McpService.instance();
                    if (current == null) prefs.setMcpLanAccess(!lan);
                    else current.setMcpLanAccess(!lan);
                } catch (Exception failure) { error = failure.toString(); }
                final String problem = error;
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (problem != null) toast(getString(R.string.mcp_network_failed, problem));
                    renderStatus();
                });
            }, "posedmcp-network-mode").start();
        });
        statusContent.addView(networkButton);
        statusContent.addView(body(getString(lan ? R.string.body_endpoint_lan
                : R.string.body_endpoint_localhost, prefs.mcpPort())));
    }

    private void showAddresses(List<String> urls) {
        LinearLayout content = column();
        content.addView(monoBlock(String.join("\n", urls)));
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.label_mcp_endpoint)
                .setView(scrolled(content))
                .setPositiveButton(R.string.action_close, null)
                .show();
    }

    private void rotateTokens() {
        prefs.rotateTokens();
        if (isServiceRunning()) McpService.reloadCredentials(this);
        toast(getString(R.string.toast_tokens_rotated));
        renderStatus();
    }

    private void renderPermissions() {
        statusContent.addView(section(getString(R.string.section_permissions)));

        String a11y = AccessibilityBridge.state(this);
        boolean a11yOn = AccessibilityBridge.STATE_ON.equals(a11y);
        boolean a11yConnecting = AccessibilityBridge.STATE_CONNECTING.equals(a11y);
        boolean a11yStuck = AccessibilityBridge.STATE_FAULTED.equals(a11y);
        int a11yState = a11yOn ? R.string.value_a11y_enabled
                : a11yConnecting ? R.string.value_a11y_connecting
                : a11yStuck ? R.string.value_a11y_stuck : R.string.value_a11y_off;
        int a11yDescription = a11yOn ? R.string.body_a11y_on
                : a11yConnecting ? R.string.body_a11y_connecting
                : a11yStuck ? R.string.body_a11y_stuck : R.string.body_a11y_off;
        ListItemLayout accessibility = settingsEntry(R.string.label_accessibility,
                supportingText(a11yState, a11yDescription), R.drawable.ic_accessibility,
                this::openAccessibilitySettings);

        ui.removeCallbacks(a11yRecheck);
        if (a11yConnecting) ui.postDelayed(a11yRecheck, 11_000L);

        boolean overlayGranted = Settings.canDrawOverlays(this);
        ListItemLayout overlay = settingsEntry(R.string.label_overlay_permission,
                overlayGranted ? getString(R.string.value_granted)
                        : supportingText(R.string.value_not_granted, R.string.body_overlay_permission),
                R.drawable.ic_overlay, this::openOverlaySettings);

        boolean batteryExempt = isBatteryExempt();
        ListItemLayout battery = settingsEntry(R.string.label_battery,
                batteryExempt ? getString(R.string.value_battery_unrestricted)
                        : supportingText(R.string.value_battery_optimised, R.string.body_battery_optimisation),
                R.drawable.ic_battery, this::openBatterySettings);

        if (a11yStuck) {
            addEntries(statusContent, accessibility,
                    settingsEntry(R.string.action_repair_accessibility, null, R.drawable.ic_refresh,
                            this::repairAccessibility),
                    overlay, battery);
        } else {
            addEntries(statusContent, accessibility, overlay, battery);
        }
    }

    private String supportingText(int status, int detail) {
        return getString(status) + "\n" + getString(detail);
    }

    private void openAccessibilitySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
            toast(getString(R.string.toast_turn_on_in_list));
        } catch (Throwable t) {
            toast(getString(R.string.toast_a11y_settings_failed));
        }
    }

    private void openOverlaySettings() {
        try {
            startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                    Uri.parse("package:" + getPackageName())));
        } catch (Throwable t) {
            toast(getString(R.string.toast_overlay_settings_failed));
        }
    }

    private View auxiliaryCard() {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        ImageView chevron = listIcon(R.drawable.ic_expand);
        LinearLayout header = listRow(getString(R.string.section_auxiliary_apps), null,
                R.drawable.ic_extension, chevron);
        content.addView(header);

        LinearLayout details = cardContent();
        details.setPadding(dp(16), 0, dp(16), dp(16));
        content.addView(details);
        ListItemLayout entry = listEntry(content, null);
        View card = entry.getChildAt(0);
        card.setOnClickListener(v -> {
            auxiliaryExpanded = !auxiliaryExpanded;
            setAuxiliaryExpanded(card, chevron, details);
        });
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(16);
        entry.setLayoutParams(params);
        entry.updateAppearance(0, 1);
        setAuxiliaryExpanded(card, chevron, details);
        return entry;
    }

    private void setAuxiliaryExpanded(View card, ImageView chevron, LinearLayout details) {
        details.setVisibility(auxiliaryExpanded ? View.VISIBLE : View.GONE);
        chevron.setRotation(auxiliaryExpanded ? 180f : 0f);
        card.setStateDescription(getString(auxiliaryExpanded
                ? R.string.list_expanded : R.string.list_collapsed));
        if (auxiliaryExpanded && details.getChildCount() == 0) {
            details.addView(body(getString(R.string.auxiliary_loading)));
            loadAuxiliaryStatus(details);
        }
    }

    /** Reads companion status away from the UI thread; binding can wait on a ROM. */
    private void loadAuxiliaryStatus(LinearLayout details) {
        new Thread(() -> {
            JSONObject deploy = DeployClient.get(this).status();
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                details.removeAllViews();
                if (deploy.has("error")) {
                    details.addView(keyValue(getString(R.string.auxiliary_deploy),
                            getString(R.string.auxiliary_unavailable)));
                    details.addView(caption(deploy.optString("error")));
                    return;
                }
                details.addView(keyValue(getString(R.string.auxiliary_deploy),
                        getString(R.string.auxiliary_available)));
                details.addView(keyValue(getString(R.string.auxiliary_version),
                        deploy.optString("version", "?")));
                details.addView(keyValue(getString(R.string.auxiliary_backend),
                        deploy.optString("backend", "?")));
                details.addView(keyValue(getString(R.string.auxiliary_api),
                        String.valueOf(deploy.optInt("apiVersion", 0))));
                JSONArray ops = deploy.optJSONArray("ops");
                if (ops != null) {
                    details.addView(caption(getString(R.string.auxiliary_operations, ops.length())));
                }
            });
        }, "posedmcp-auxiliary-status").start();
    }

    private View toolsCard() {
        LinearLayout content = cardContent();
        content.addView(body(getString(R.string.body_tools)));
        McpService service = McpService.instance();
        List<McpTool> tools = service == null ? List.of() : service.tools();
        if (tools.isEmpty()) {
            content.addView(body(getString(R.string.tools_service_not_running)));
        } else {
            for (McpTool tool : tools) {
                boolean alwaysPrompts = "root_shell_exec".equals(tool.name)
                        || "file_system".equals(tool.name);
                int policy = tool.readOnly ? R.string.tools_read_only
                        : alwaysPrompts ? R.string.tools_always_prompts : R.string.tools_prompts;
                content.addView(body(getString(R.string.entry_status, tool.name, getString(policy))));
            }
        }
        return card(content);
    }

    // ---- hand-off mode -----------------------------------------------------

    /**
     * The one control that removes the gate, and it is built to be hard to open.
     *
     * <p>Everything else in this app is a setting; this is the user standing up
     * and saying "I will not be reading these for a while". So it is not a
     * switch that can be brushed in a pocket: three dialogs that each name a
     * different consequence, then a word to type. Past that it still expires on
     * its own, because the expensive failure here is not opening it - it is
     * forgetting it is open.
     */
    private void renderHandoff() {
        if (prefs.handoffRemainingMs() > 0L) {
            handoffStatus = title(handoffLine());
            handoffStatus.setTextColor(color(androidx.appcompat.R.attr.colorError));
            statusContent.addView(handoffStatus);
            statusContent.addView(body(getString(R.string.body_handoff_on)));

            LinearLayout actions = row();
            actions.addView(tonalButton(
                    getString(R.string.action_extend_minutes, Prefs.HANDOFF_EXTEND_MS / 60_000L),
                    v -> extendHandoff()));
            actions.addView(filledButton(getString(R.string.action_turn_off_now),
                    v -> turnOffHandoff()));
            statusContent.addView(actions);

            ui.removeCallbacks(handoffTick);
            ui.postDelayed(handoffTick, 500L);
            return;
        }

        handoffStatus = null;
        statusContent.addView(body(getString(R.string.body_handoff_intro)));
        statusContent.addView(body(getString(R.string.body_handoff_warning)));
        statusContent.addView(outlinedButton(getString(R.string.action_arm_handoff),
                v -> handoffWarningOne()));
    }

    private String handoffLine() {
        long remaining = Math.max(0L, prefs.handoffRemainingMs());
        long minutes = remaining / 60_000L;
        long seconds = (remaining % 60_000L) / 1000L;
        return getString(R.string.handoff_line, minutes, (seconds < 10 ? "0" : "") + seconds);
    }

    private void handoffWarningOne() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.handoff_warn1_title)
                .setMessage(R.string.handoff_warn1_body)
                .setPositiveButton(R.string.action_understand, (d, w) -> handoffWarningTwo())
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void handoffWarningTwo() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.handoff_warn2_title)
                .setMessage(R.string.handoff_warn2_body)
                .setPositiveButton(R.string.action_understand, (d, w) -> handoffWarningThree())
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void handoffWarningThree() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.handoff_warn3_title)
                .setMessage(R.string.handoff_warn3_body)
                .setPositiveButton(R.string.action_understand, (d, w) -> handoffTypedConfirmation())
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void handoffTypedConfirmation() {
        LinearLayout box = column();
        box.setPadding(dp(24), 0, dp(24), 0);
        box.addView(body(getString(R.string.handoff_type_body, HANDOFF_WORD)));

        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint(HANDOFF_WORD);
        input.setInputType(InputType.TYPE_CLASS_TEXT);
        int pad = dp(12);
        input.setPadding(pad, pad, pad, pad);
        box.addView(input);

        AlertDialog dialog = new MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.handoff_type_title, HANDOFF_WORD))
                .setView(box)
                .setPositiveButton(getString(R.string.action_arm_minutes,
                                Prefs.HANDOFF_DEFAULT_MS / 60_000L),
                        (d, w) -> armHandoff())
                .setNegativeButton(R.string.action_cancel, null)
                .create();

        dialog.setOnShowListener(shown -> {
            Button arm = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
            arm.setEnabled(false);
            input.addTextChangedListener(new TextWatcher() {
                @Override
                public void beforeTextChanged(CharSequence s, int a, int b, int c) {
                }

                @Override
                public void onTextChanged(CharSequence s, int a, int b, int c) {
                }

                @Override
                public void afterTextChanged(Editable s) {
                    arm.setEnabled(HANDOFF_WORD.equalsIgnoreCase(s.toString().trim()));
                }
            });
        });
        dialog.show();
    }

    private void armHandoff() {
        McpService service = McpService.instance();
        if (service == null || !service.isRunning()) {
            toast(getString(R.string.toast_start_service_first));
            return;
        }
        service.armHandoff(Prefs.HANDOFF_DEFAULT_MS);
        toast(getString(R.string.toast_handoff_armed, Prefs.HANDOFF_DEFAULT_MS / 60_000L));
        renderStatus();
    }

    private void extendHandoff() {
        McpService service = McpService.instance();
        if (service == null || !service.isRunning()) {
            toast(getString(R.string.toast_start_service_first));
            return;
        }
        long total = Math.max(0L, prefs.handoffRemainingMs()) + Prefs.HANDOFF_EXTEND_MS;
        service.armHandoff(total);
        toast(getString(R.string.toast_handoff_extended, total / 60_000L));
        renderStatus();
    }

    private void turnOffHandoff() {
        McpService service = McpService.instance();
        if (service != null && service.isRunning()) {
            service.disarmHandoff();
        } else {
            prefs.clearHandoff();
        }
        toast(getString(R.string.toast_handoff_off));
        renderStatus();
    }

    // ---- scripts tab -------------------------------------------------------

    private void renderScripts() {
        if (selectedPage != R.id.page_scripts) {
            return;
        }
        final int generation = scriptsGeneration.incrementAndGet();
        pageIo.execute(() -> {
            final List<SavedScript> scripts;
            final String signature;
            try {
                scripts = ScriptStore.of(this).all();
                signature = scriptSignature(scripts, scriptSelecting, selectedScriptIds);
            } catch (Throwable t) {
                Logx.w("could not read the script library: " + t);
                return;
            }
            runOnUiThread(() -> {
                if (generation != scriptsGeneration.get() || isFinishing() || isDestroyed()
                        || selectedPage != R.id.page_scripts) {
                    return;
                }
                if (signature.equals(scriptsSignature) && scriptsContent.getChildCount() > 0) {
                    return;
                }
                scriptsSignature = signature;
                if (scriptSelecting && scriptsContent.getChildCount() > 0
                        && ValueAnimator.areAnimatorsEnabled()) {
                    TransitionManager.beginDelayedTransition(scriptsContent,
                            new ChangeBounds().setDuration(220L));
                }
                buildScriptsPage(scripts);
            });
        });
    }

    private static String scriptSignature(List<SavedScript> scripts, boolean selecting,
            Set<String> selected) {
        StringBuilder signature = new StringBuilder().append(selecting).append('\n');
        for (SavedScript script : scripts) {
            signature.append(script.id).append('|').append(script.updatedAt).append('|')
                    .append(script.lastRunAt).append('|').append(script.lastRunOk).append('|')
                    .append(script.lastOutcome).append('|').append(selected.contains(script.id))
                    .append('\n');
        }
        return signature.toString();
    }

    private void buildScriptsPage(List<SavedScript> scripts) {
        scriptSelectionBoxes.clear();
        scriptsContent.removeAllViews();
        scriptsContent.addView(body(getString(R.string.scripts_intro)));
        if (scripts.isEmpty()) {
            scriptsContent.addView(section(getString(R.string.section_nothing_saved)));
            scriptsContent.addView(body(getString(R.string.scripts_empty_body)));
            return;
        }
        scriptsContent.addView(section(getResources().getQuantityString(
                R.plurals.scripts_count, scripts.size(), scripts.size())));
        ListItemLayout[] entries = new ListItemLayout[scripts.size()];
        for (int i = 0; i < scripts.size(); i++) {
            SavedScript script = scripts.get(i);
            entries[i] = scriptSelecting
                    ? selectionRow(script.name, script.packageName
                            + (TextUtils.isEmpty(script.effect) ? "" : "\n" + script.effect),
                            selectedScriptIds.contains(script.id),
                            () -> toggleScriptSelection(script.id),
                            scriptSelectionBoxes, script.id)
                    : scriptEntry(script);
        }
        addEntries(scriptsContent, entries);
    }

    private ListItemLayout selectionRow(String label, String supporting, boolean checked,
            Runnable toggle, Map<String, MaterialCheckBox> boxes, String id) {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.HORIZONTAL);
        content.setGravity(Gravity.CENTER_VERTICAL);
        int pad = dp(16);
        content.setPadding(pad, dp(10), pad, dp(10));
        MaterialCheckBox box = new MaterialCheckBox(this);
        box.setChecked(checked);
        box.setClickable(false);
        box.setFocusable(false);
        content.addView(box, new LinearLayout.LayoutParams(dp(40), dp(40)));
        LinearLayout text = new LinearLayout(this);
        text.setOrientation(LinearLayout.VERTICAL);
        text.addView(title(label));
        if (supporting != null && !supporting.isEmpty()) {
            text.addView(listSupportingText(supporting));
        }
        LinearLayout.LayoutParams textParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        textParams.setMarginStart(dp(8));
        content.addView(text, textParams);
        if (boxes != null && id != null) boxes.put(id, box);
        return listEntry(content, toggle);
    }

    private ListItemLayout scriptEntry(SavedScript script) {
        LinearLayout details = cardContent();
        details.setPaddingRelative(dp(16), 0, dp(16), dp(12));
        if (!TextUtils.isEmpty(script.effect)) details.addView(body(script.effect));
        details.addView(listSupportingText(lastRunLine(script)));
        if (!TextUtils.isEmpty(script.lastOutcome)) {
            details.addView(emphasizedText(script.lastOutcome));
        }

        LinearLayout actions = row();
        actions.addView(tonalButton(getString(R.string.action_open), v -> showSource(script)));
        actions.addView(outlinedButton(getString(R.string.action_delete), v -> confirmDelete(script)));
        details.addView(actions);

        MaterialButton run = iconButton(com.google.android.material.R.attr
                .materialIconButtonFilledTonalStyle, R.drawable.ic_play, R.string.action_run,
                () -> runScript(script));
        run.setContentDescription(getString(R.string.action_run_script, script.name));
        run.setLayoutParams(new LinearLayout.LayoutParams(dp(48), dp(48)));
        return drawer(scriptsContent, script.name, script.packageName, run, details,
                () -> beginScriptSelection(script), expandedScripts, script.id);
    }

    private String lastRunLine(SavedScript script) {
        if (script.lastRunAt == 0) return getString(R.string.script_never_run);
        String when = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                .format(new Date(script.lastRunAt));
        return getString(script.lastRunOk ? R.string.script_outcome_ok : R.string.script_outcome_failed,
                when);
    }

    private void runScript(SavedScript script) {
        McpService service = McpService.instance();
        if (service == null || !service.isRunning()) {
            toast(getString(R.string.toast_start_service_first));
            startActivity(ScriptOutputActivity.intent(this, script.name,
                    ScriptOutputActivity.compose(this, null,
                            new IllegalStateException(getString(R.string.toast_start_service_first)),
                            0L)));
            return;
        }
        // Running a script means bringing its app forward, which puts this one in
        // the background. Without the accessibility service the platform freezes
        // it there within seconds, mid-request, and the run never finishes - so
        // say why rather than let it fail in a way that looks like the script.
        if (!AccessibilityBridge.isConnected()) {
            new MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.dialog_a11y_off_title)
                    .setMessage(R.string.dialog_a11y_off_body)
                    .setPositiveButton(R.string.action_accessibility_settings, (dialog, which) -> {
                        try {
                            startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS));
                        } catch (Throwable t) {
                            toast(getString(R.string.toast_a11y_settings_failed));
                        }
                    })
                    .setNegativeButton(R.string.action_cancel, null)
                    .show();
            return;
        }

        toast(getString(R.string.toast_running_script, script.name));
        // The bridge call blocks until the script finishes, so it cannot be on
        // the thread drawing this screen. Bringing the target forward happens on
        // this thread because starting an activity has to.
        new Thread(() -> {
            long startedAt = android.os.SystemClock.elapsedRealtime();
            boolean ok;
            String summary;
            JSONObject result = null;
            Throwable failure = null;
            try {
                bringToFront(script.packageName);
                result = service.runScript(script.packageName, script.source,
                        LuaRuntime.DEFAULT_MAX_INSTRUCTIONS);
                ok = result.optBoolean("ok", false);
                summary = summarize(result);
            } catch (Throwable t) {
                failure = t;
                ok = false;
                summary = t.getClass().getSimpleName() + ": " + t.getMessage();
            }
            long elapsed = android.os.SystemClock.elapsedRealtime() - startedAt;
            String output = ScriptOutputActivity.compose(this, result, failure, elapsed);
            ScriptStore.of(this).recordRun(script.id, ok, trim(summary, 400));
            runOnUiThread(() -> {
                renderScripts();
                startActivity(ScriptOutputActivity.intent(this, script.name, output));
            });
        }, "posedmcp-script-run").start();
    }

    /**
     * Starts the target app and waits for its module to answer.
     *
     * <p>A backgrounded app is frozen within seconds on this ROM and a frozen
     * process does not answer the bridge, so a script that ran anyway would just
     * time out. Cold-starting it also takes a moment before the module inside it
     * connects, which is what the wait is for.
     */
    private void bringToFront(String pkg) {
        Intent intent = getPackageManager().getLaunchIntentForPackage(pkg);
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
            try {
                startActivity(intent);
            } catch (Throwable t) {
                Logx.w("could not bring " + pkg + " to the front: " + t);
            }
        }
        McpService service = McpService.instance();
        // A cold start has to fork the process, run the app's own startup and
        // then let the module inside it connect, which on this device takes
        // longer than it looks - the first attempt at six seconds was not enough.
        for (int i = 0; i < 60; i++) {
            if (service == null || service.hasPeer(pkg)) {
                break;
            }
            try {
                Thread.sleep(250L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return;
            }
        }
        // Even with the module already attached, the window needs a beat to come
        // up and for the platform to unfreeze the process behind it.
        try {
            Thread.sleep(700L);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** What the user needs to see: the value or the text it printed, or why it failed. */
    private String summarize(JSONObject result) {
        String output = result.optString("output", "");
        if (!result.optBoolean("ok", false)) {
            String error = result.optString("error", "unknown error");
            return output.isEmpty() ? error : error + "\n" + output;
        }
        Object returned = result.opt("returned");
        String value = returned == null || returned == JSONObject.NULL
                ? "" : String.valueOf(returned);
        if (value.isEmpty()) {
            return output.isEmpty() ? getString(R.string.script_no_output) : output;
        }
        return output.isEmpty() ? value : value + "\n" + output;
    }

    private void showSource(SavedScript script) {
        TextView body = text(script.source);
        body.setTypeface(Typeface.MONOSPACE);
        body.setTextSize(12);
        body.setTextIsSelectable(true);
        int pad = dp(20);
        body.setPadding(pad, pad, pad, pad);
        ScrollView scroll = new ScrollView(this);
        scroll.addView(body);

        new MaterialAlertDialogBuilder(this)
                .setTitle(script.name)
                .setView(scroll)
                .setPositiveButton(R.string.action_close, null)
                .setNeutralButton(R.string.action_run, (dialog, which) -> runScript(script))
                .show();
    }

    private void confirmDelete(SavedScript script) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.dialog_delete_script_title, script.name))
                .setMessage(R.string.dialog_delete_script_body)
                .setPositiveButton(R.string.action_delete, (dialog, which) -> {
                    ScriptStore.of(this).delete(script.id);
                    renderScripts();
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    // ---- selection, import and export --------------------------------------

    private boolean selecting() {
        return scriptSelecting || hookSelecting;
    }

    private void beginScriptSelection(SavedScript script) {
        if (hookSelecting) return;
        scriptSelecting = true;
        selectedScriptIds.clear();
        selectedScriptIds.add(script.id);
        updateSelectionChrome();
        renderScripts();
    }

    private void toggleScriptSelection(String id) {
        boolean selected = !selectedScriptIds.contains(id);
        if (selected) selectedScriptIds.add(id);
        else selectedScriptIds.remove(id);
        animateSelectionToggle(scriptSelectionBoxes.get(id), selected);
        if (selectedScriptIds.isEmpty()) {
            exitSelection();
        }
    }

    private void beginHookSelection(SavedHook hook) {
        if (scriptSelecting) return;
        hookSelecting = true;
        selectedHookIds.clear();
        selectedHookIds.add(hook.id);
        updateSelectionChrome();
        renderHooks();
    }

    private void toggleHookSelection(String id) {
        boolean selected = !selectedHookIds.contains(id);
        if (selected) selectedHookIds.add(id);
        else selectedHookIds.remove(id);
        animateSelectionToggle(hookSelectionBoxes.get(id), selected);
        if (selectedHookIds.isEmpty()) {
            exitSelection();
        }
    }

    /**
     * Selection feedback is a short property animation on the row that was
     * tapped, not a background reload followed by rebuilding the whole page.
     * Rapid taps cancel and restart only this row's animator, so every tap is
     * acknowledged immediately and no list jump can swallow the next one.
     */
    private void animateSelectionToggle(MaterialCheckBox box, boolean checked) {
        if (box == null) return;
        box.animate().cancel();
        box.setChecked(checked);
        if (!ValueAnimator.areAnimatorsEnabled()) {
            box.setScaleX(1f);
            box.setScaleY(1f);
            box.setAlpha(1f);
            return;
        }
        box.setScaleX(0.82f);
        box.setScaleY(0.82f);
        box.setAlpha(0.72f);
        box.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(260L)
                .setInterpolator(new OvershootInterpolator(1.6f)).start();
        View row = box.getParent() instanceof View ? (View) box.getParent() : null;
        if (row != null) {
            row.animate().cancel();
            row.setAlpha(0.86f);
            row.animate().alpha(1f).setDuration(200L)
                    .setInterpolator(new DecelerateInterpolator()).start();
        }
    }

    private void exitSelection() {
        if (!scriptSelecting && !hookSelecting) return;
        scriptSelecting = false;
        hookSelecting = false;
        selectedScriptIds.clear();
        selectedHookIds.clear();
        scriptSelectionBoxes.clear();
        hookSelectionBoxes.clear();
        updateSelectionChrome();
        if (selectedPage == R.id.page_scripts) renderScripts();
        else if (selectedPage == R.id.page_hooks) renderHooks();
    }

    private void updateSelectionChrome() {
        if (navigationBar == null || editBar == null) return;
        boolean active = scriptSelecting || hookSelecting;
        int travel = dp(130);
        if (pager != null) pager.setUserInputEnabled(!active);
        if (importButton != null) {
            boolean importing = selectedPage == R.id.page_scripts
                    || selectedPage == R.id.page_hooks;
            importButton.setVisibility(active || !importing ? View.GONE : View.VISIBLE);
        }
        navigationBar.animate().cancel();
        editBar.animate().cancel();
        if (active) {
            if (navigationBar.getVisibility() == View.VISIBLE) {
                navigationBar.animate().translationY(travel).alpha(0f).setDuration(200)
                        .withEndAction(() -> navigationBar.setVisibility(View.INVISIBLE)).start();
            }
            editBar.setVisibility(View.VISIBLE);
            editBar.setTranslationY(travel);
            editBar.setAlpha(0f);
            editBar.animate().translationY(0f).alpha(1f).setDuration(220)
                    .setInterpolator(new DecelerateInterpolator()).start();
        } else {
            if (editBar.getVisibility() == View.VISIBLE) {
                editBar.animate().translationY(travel).alpha(0f).setDuration(200)
                        .withEndAction(() -> editBar.setVisibility(View.GONE)).start();
            }
            navigationBar.setVisibility(View.VISIBLE);
            navigationBar.setTranslationY(travel);
            navigationBar.setAlpha(0f);
            navigationBar.animate().translationY(0f).alpha(1f).setDuration(220)
                    .setInterpolator(new DecelerateInterpolator()).start();
        }
    }

    private void confirmDeleteSelected() {
        int count = scriptSelecting ? selectedScriptIds.size() : selectedHookIds.size();
        if (count == 0) return;
        new MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.dialog_delete_selected_title, count))
                .setMessage(R.string.dialog_delete_selected_body)
                .setPositiveButton(R.string.action_delete, (dialog, which) -> deleteSelected())
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void deleteSelected() {
        if (scriptSelecting) {
            ScriptStore store = ScriptStore.of(this);
            for (String id : new ArrayList<>(selectedScriptIds)) store.delete(id);
        } else if (hookSelecting) {
            HookStore store = HookStore.of(this);
            List<SavedHook> removed = new ArrayList<>();
            for (String id : new ArrayList<>(selectedHookIds)) {
                SavedHook hook = store.byId(id);
                if (hook != null) {
                    removed.add(hook);
                    store.delete(id);
                }
            }
            McpService service = McpService.instance();
            if (!removed.isEmpty() && service != null && service.isRunning()) {
                new Thread(() -> {
                    for (SavedHook hook : removed) {
                        try {
                            service.disarmHook(hook);
                        } catch (Throwable t) {
                            Logx.w("could not disarm " + hook.target() + ": " + t);
                        }
                    }
                }, "posedmcp-disarm-selected").start();
            }
        }
        exitSelection();
    }

    private void exportSelected() {
        try {
            final String json;
            final int subject;
            if (scriptSelecting) {
                List<SavedScript> chosen = new ArrayList<>();
                for (SavedScript script : ScriptStore.of(this).all()) {
                    if (selectedScriptIds.contains(script.id)) chosen.add(script);
                }
                json = ShareCodec.exportScripts(this, chosen);
                subject = R.string.export_scripts_subject;
            } else if (hookSelecting) {
                List<SavedHook> chosen = new ArrayList<>();
                for (SavedHook hook : HookStore.of(this).all()) {
                    if (selectedHookIds.contains(hook.id)) chosen.add(hook);
                }
                json = ShareCodec.exportHooks(this, chosen);
                subject = R.string.export_hooks_subject;
            } else {
                return;
            }
            Intent send = new Intent(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_SUBJECT, getString(subject))
                    .putExtra(Intent.EXTRA_TEXT, json);
            startActivity(Intent.createChooser(send, getString(R.string.share_chooser_title)));
            exitSelection();
        } catch (Throwable t) {
            toast(getString(R.string.share_failed, messageOf(t)));
        }
    }

    private void onImportClicked() {
        if (selecting()) return;
        boolean hooks = selectedPage == R.id.page_hooks;
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        intent.putExtra(Intent.EXTRA_MIME_TYPES,
                new String[]{"application/json", "text/plain"});
        try {
            startActivityForResult(intent,
                    hooks ? REQUEST_IMPORT_HOOKS : REQUEST_IMPORT_SCRIPTS);
        } catch (Throwable t) {
            toast(getString(R.string.import_reading_failed, messageOf(t)));
        }
    }

    private void handleImportResult(int request, int result, Intent data) {
        if (result != RESULT_OK || data == null || data.getData() == null) return;
        final boolean hooks = request == REQUEST_IMPORT_HOOKS;
        final Uri uri = data.getData();
        new Thread(() -> {
            try {
                String text = readImportText(uri);
                ShareCodec.Result imported = hooks
                        ? ShareCodec.importHooks(this, text)
                        : ShareCodec.importScripts(this, text);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    showImportResult(imported);
                    if (hooks) renderHooks();
                    else renderScripts();
                });
            } catch (Throwable t) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    new MaterialAlertDialogBuilder(this)
                            .setTitle(R.string.import_result_title)
                            .setMessage(getString(R.string.import_reading_failed, messageOf(t)))
                            .setPositiveButton(R.string.action_close, null)
                            .show();
                });
            }
        }, "posedmcp-import").start();
    }

    private String readImportText(Uri uri) throws Exception {
        try (InputStream in = getContentResolver().openInputStream(uri)) {
            if (in == null) throw new java.io.IOException("empty stream");
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int limit = ShareCodec.MAX_CHARS * 4 + 1;
            int n;
            while ((n = in.read(buffer)) != -1) {
                if (out.size() + n > limit) {
                    throw new java.io.IOException("file is too large");
                }
                out.write(buffer, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    private void showImportResult(ShareCodec.Result result) {
        StringBuilder message = new StringBuilder();
        if (result.added > 0) {
            message.append(getString(R.string.import_added, result.added)).append('\n');
        }
        if (result.skipped > 0) {
            message.append(getString(R.string.import_skipped, result.skipped)).append('\n');
        }
        if (result.added == 0 && result.skipped > 0 && result.errors.isEmpty()) {
            message.append(getString(R.string.import_all_skipped)).append('\n');
        }
        if (!result.errors.isEmpty()) {
            message.append(getString(R.string.import_failed_count, result.errors.size()))
                    .append('\n');
            int shown = Math.min(result.errors.size(), 12);
            for (int i = 0; i < shown; i++) {
                message.append("• ").append(result.errors.get(i)).append('\n');
            }
            if (result.errors.size() > shown) message.append("…\n");
        }
        if (message.length() == 0) message.append(getString(R.string.import_all_skipped));
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.import_result_title)
                .setMessage(message.toString().trim())
                .setPositiveButton(R.string.action_close, null)
                .show();
    }

    private static String messageOf(Throwable t) {
        String message = t.getMessage();
        return message == null ? t.toString() : message;
    }

    // ---- hooks tab ---------------------------------------------------------

    private static final class HookGroup {
        final String pkg;
        final String label;
        final List<SavedHook> hooks;
        final int enabled;

        HookGroup(String pkg, String label, List<SavedHook> hooks) {
            this.pkg = pkg;
            this.label = label;
            this.hooks = hooks;
            int count = 0;
            for (SavedHook hook : hooks) if (hook.enabled) count++;
            this.enabled = count;
        }
    }

    private static final class HooksPageModel {
        final String suspension;
        final boolean guardInstalled;
        final List<JSONObject> nativeLoads;
        final List<HookGroup> groups;
        final String signature;

        HooksPageModel(String suspension, boolean guardInstalled, List<JSONObject> nativeLoads,
                List<HookGroup> groups, String signature) {
            this.suspension = suspension;
            this.guardInstalled = guardInstalled;
            this.nativeLoads = nativeLoads;
            this.groups = groups;
            this.signature = signature;
        }
    }

    private void renderHooks() {
        if (selectedPage != R.id.page_hooks) {
            return;
        }
        final int generation = hooksGeneration.incrementAndGet();
        final McpService service = McpService.instance();
        pageIo.execute(() -> {
            final HooksPageModel model;
            try {
                model = loadHooksModel(service);
            } catch (Throwable t) {
                Logx.w("could not read the hook library: " + t);
                return;
            }
            runOnUiThread(() -> {
                if (generation != hooksGeneration.get() || isFinishing() || isDestroyed()
                        || selectedPage != R.id.page_hooks) {
                    return;
                }
                if (model.signature.equals(hooksSignature)
                        && hooksContent.getChildCount() > 0) {
                    return;
                }
                hooksSignature = model.signature;
                if (hookSelecting && hooksContent.getChildCount() > 0
                        && ValueAnimator.areAnimatorsEnabled()) {
                    TransitionManager.beginDelayedTransition(hooksContent,
                            new ChangeBounds().setDuration(220L));
                }
                buildHooksPage(model);
            });
        });
    }

    /** Everything the hook page shows, read once and off the main thread. */
    private HooksPageModel loadHooksModel(McpService service) {
        String suspension = HookGuard.suspension(this);
        boolean guardInstalled = HookGuard.guardInstalled();
        List<JSONObject> nativeLoads = NativeInjectionStore.of(this).all();
        for (JSONObject load : nativeLoads) {
            try {
                load.put("label", appLabel(load.optString("package", "?")));
            } catch (Throwable ignored) {
                // The card falls back to the package name.
            }
        }

        List<SavedHook> all = HookStore.of(this).all();
        Map<String, List<SavedHook>> byPackage = new LinkedHashMap<>();
        for (SavedHook hook : all) {
            if (hook.isSpecial()) continue;
            byPackage.computeIfAbsent(hook.packageName, ignored -> new ArrayList<>()).add(hook);
        }
        List<HookGroup> groups = new ArrayList<>(byPackage.size());
        StringBuilder signature = new StringBuilder();
        signature.append(suspension).append('|').append(guardInstalled)
                .append('|').append(hookSelecting);
        for (SavedHook hook : all) {
            signature.append(hook.id).append('|').append(hook.updatedAt).append('|')
                    .append(hook.enabled).append('|').append(hook.lastAppliedAt).append('|')
                    .append(hook.lastError).append('|').append(selectedHookIds.contains(hook.id))
                    .append('\n');
        }
        for (JSONObject load : nativeLoads) signature.append(load).append('\n');
        for (Map.Entry<String, List<SavedHook>> entry : byPackage.entrySet()) {
            String label = appLabel(entry.getKey());
            groups.add(new HookGroup(entry.getKey(), label, entry.getValue()));
            signature.append(entry.getKey()).append('|').append(label).append('\n');
            if (service != null) signature.append(service.hasPeer(entry.getKey()));
            signature.append('\n');
        }
        return new HooksPageModel(suspension, guardInstalled, nativeLoads, groups,
                signature.toString());
    }

    private void buildHooksPage(HooksPageModel model) {
        hookSelectionBoxes.clear();
        hooksContent.removeAllViews();
        hooksContent.addView(body(getString(R.string.hooks_intro)));

        // Stated before the list, because the answer to "why is nothing
        // happening" may be that the rescue module switched these off.
        if (!model.suspension.isEmpty()) {
            hooksContent.addView(hookSuspensionNotice(model.suspension));
        } else {
            hooksContent.addView(caption(getString(model.guardInstalled
                    ? R.string.hooks_guard_installed : R.string.hooks_guard_missing)));
        }

        if (hookSelecting) {
            hooksContent.addView(section(getResources().getQuantityString(
                    R.plurals.apps_count, model.groups.size(), model.groups.size())));
            for (HookGroup group : model.groups) {
                TextView heading = title(group.label);
                LinearLayout.LayoutParams headingParams = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                headingParams.topMargin = dp(14);
                hooksContent.addView(heading, headingParams);
                hooksContent.addView(caption(group.pkg));
                ListItemLayout[] rows = new ListItemLayout[group.hooks.size()];
                for (int i = 0; i < group.hooks.size(); i++) {
                    SavedHook hook = group.hooks.get(i);
                    String supporting = hook.effect == null || hook.effect.isEmpty()
                            ? statusLine(hook) : hook.effect;
                    rows[i] = selectionRow(hook.target(), supporting,
                            selectedHookIds.contains(hook.id),
                            () -> toggleHookSelection(hook.id),
                            hookSelectionBoxes, hook.id);
                }
                addEntries(hooksContent, rows);
            }
            return;
        }

        // Native loads are process-lifetime operations rather than persistent
        // hooks. They live in their own section so the page records the event
        // without offering a misleading on/off switch or an unload button.
        if (!model.nativeLoads.isEmpty()) {
            hooksContent.addView(section(getString(R.string.section_native_injections)));
            hooksContent.addView(body(getString(R.string.native_injections_intro)));
            for (JSONObject load : model.nativeLoads) {
                hooksContent.addView(nativeInjectionCard(load,
                        load.optString("label", load.optString("package", "?"))));
            }
        }

        if (model.groups.isEmpty() && model.nativeLoads.isEmpty()) {
            hooksContent.addView(section(getString(R.string.section_nothing_registered)));
            hooksContent.addView(body(getString(R.string.hooks_empty_body)));
            return;
        }

        if (!model.groups.isEmpty()) {
            hooksContent.addView(section(getResources().getQuantityString(
                    R.plurals.apps_count, model.groups.size(), model.groups.size())));
            ListItemLayout[] entries = new ListItemLayout[model.groups.size()];
            for (int i = 0; i < model.groups.size(); i++) {
                entries[i] = hookEntry(model.groups.get(i));
            }
            addEntries(hooksContent, entries);
        }
    }

    private View nativeInjectionCard(JSONObject load, String label) {
        MaterialCardView card = new MaterialCardView(this);
        card.setCardElevation(dp(1));
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        params.topMargin = dp(10);
        card.setLayoutParams(params);
        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(14);
        inner.setPadding(pad, pad, pad, pad);
        inner.addView(title(getString(R.string.native_injection_title, label)));
        inner.addView(caption(load.optString("peer", "")));
        inner.addView(monoBlock(load.optString("path", "")));
        String hash = load.optString("sha256", "");
        if (!hash.isEmpty()) {
            inner.addView(caption(getString(R.string.native_injection_hash, hash)));
        }
        String entry = load.optString("entry", "");
        if (!entry.isEmpty()) {
            inner.addView(caption(getString(R.string.native_injection_entry,
                    entry, load.optString("entryResult", "?"))));
        }
        inner.addView(caption(getString(R.string.native_injection_lifetime)));
        card.addView(inner);
        return card;
    }

    private ListItemLayout hookEntry(HookGroup group) {
        String supporting = group.pkg + "\n"
                + getString(R.string.hooks_enabled_count, group.enabled, group.hooks.size());
        // The details of ninety-odd hooks are what made switching to this page
        // stutter. Headers are cheap; each app's blocks are built the first time
        // that drawer is opened.
        return drawerLazy(hooksContent, group.label, supporting, null, () -> {
            LinearLayout details = cardContent();
            details.setPaddingRelative(dp(16), 0, dp(16), dp(12));
            for (SavedHook hook : group.hooks) {
                details.addView(hookBlock(hook));
            }
            return details;
        }, expandedApps, group.pkg);
    }

    private View hookBlock(SavedHook hook) {
        MaterialCardView card = new MaterialCardView(this);
        card.setCardElevation(dp(1));
        card.setCardBackgroundColor(color(
                com.google.android.material.R.attr.colorSurfaceContainerLow));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        card.setLayoutParams(lp);

        LinearLayout block = new LinearLayout(this);
        block.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        block.setPadding(pad, dp(14), pad, dp(14));
        card.addView(block, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Row 1: description + master switch, aligned as the primary identity
        // and the one control that changes whether the hook is armed at all.
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.TOP);
        LinearLayout labels = new LinearLayout(this);
        labels.setOrientation(LinearLayout.VERTICAL);
        TextView description = title(!TextUtils.isEmpty(hook.effect) ? hook.effect : hook.target());
        description.setTextAppearance(com.google.android.material.R.style
                .TextAppearance_Material3_TitleMedium_Emphasized);
        description.setTextColor(color(com.google.android.material.R.attr.colorOnSurface));
        labels.addView(description);
        TextView status = listSupportingText(statusLine(hook));
        LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        statusParams.topMargin = dp(2);
        labels.addView(status, statusParams);
        top.addView(labels, new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        View enabledSwitch = toggle(hook.enabled, checked -> setHookEnabled(hook, checked));
        LinearLayout.LayoutParams switchParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        switchParams.setMarginStart(dp(10));
        top.addView(enabledSwitch, switchParams);
        block.addView(top);

        // Row 2: hook type pill + the monospaced method text.
        LinearLayout targetRow = new LinearLayout(this);
        targetRow.setOrientation(LinearLayout.HORIZONTAL);
        targetRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams targetRowParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        targetRowParams.topMargin = dp(10);
        block.addView(targetRow, targetRowParams);
        targetRow.addView(hookTypeBadge(hook));
        TextView method = new TextView(this);
        method.setText(hook.target());
        method.setTextAppearance(com.google.android.material.R.style
                .TextAppearance_Material3_BodyMedium);
        method.setTypeface(Typeface.MONOSPACE);
        method.setTextColor(color(com.google.android.material.R.attr.colorOnSurface));
        LinearLayout.LayoutParams methodParams = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        methodParams.setMarginStart(dp(10));
        targetRow.addView(method, methodParams);

        // Row 3: source pinned left, delete pinned right. The weighted spacer
        // keeps that split under both short and long languages.
        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams actionsParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actionsParams.topMargin = dp(12);
        block.addView(actions, actionsParams);
        int sourceIcon = SavedHook.BODY_COUNTER.equals(hook.body)
                ? R.drawable.ic_logs : R.drawable.ic_script;
        MaterialButton source = tonalButton(getString(R.string.action_source),
                v -> showHookSource(hook));
        source.setIconResource(sourceIcon);
        actions.addView(source);
        actions.addView(new View(this), new LinearLayout.LayoutParams(0, dp(1), 1f));
        MaterialButton delete = outlinedButton(getString(R.string.action_delete),
                v -> confirmDeleteHook(hook));
        delete.setIconResource(R.drawable.ic_delete);
        int error = color(androidx.appcompat.R.attr.colorError);
        delete.setTextColor(error);
        delete.setIconTint(ColorStateList.valueOf(error));
        if (delete.getLayoutParams() instanceof LinearLayout.LayoutParams deleteParams) {
            deleteParams.rightMargin = 0;
            deleteParams.setMarginEnd(0);
        }
        actions.addView(delete);

        card.setOnLongClickListener(v -> {
            beginHookSelection(hook);
            return true;
        });
        return card;
    }

    private String hookTypeLabel(SavedHook hook) {
        if (SavedHook.BODY_COUNTER.equals(hook.body)) return getString(R.string.hook_type_counter);
        if (SavedHook.BODY_LUA.equals(hook.body)) return getString(R.string.hook_type_lua);
        if (SavedHook.BODY_NATIVE.equals(hook.body)
                || SavedHook.LAYER_NATIVE.equals(hook.layer)) {
            return getString(R.string.hook_type_native);
        }
        return getString(R.string.hook_type_rule);
    }

    private TextView hookTypeBadge(SavedHook hook) {
        int background;
        int foreground;
        if (SavedHook.BODY_COUNTER.equals(hook.body)) {
            background = com.google.android.material.R.attr.colorPrimaryContainer;
            foreground = com.google.android.material.R.attr.colorOnPrimaryContainer;
        } else if (SavedHook.BODY_LUA.equals(hook.body)) {
            background = com.google.android.material.R.attr.colorSecondaryContainer;
            foreground = com.google.android.material.R.attr.colorOnSecondaryContainer;
        } else if (SavedHook.BODY_NATIVE.equals(hook.body)
                || SavedHook.LAYER_NATIVE.equals(hook.layer)) {
            background = com.google.android.material.R.attr.colorTertiaryContainer;
            foreground = com.google.android.material.R.attr.colorOnTertiaryContainer;
        } else {
            background = com.google.android.material.R.attr.colorSurfaceContainerHighest;
            foreground = com.google.android.material.R.attr.colorOnSurfaceVariant;
        }
        TextView badge = new TextView(this);
        badge.setText(hookTypeLabel(hook));
        badge.setTextAppearance(com.google.android.material.R.style
                .TextAppearance_Material3_LabelMedium);
        badge.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        badge.setTextColor(color(foreground));
        GradientDrawable pill = new GradientDrawable();
        pill.setColor(color(background));
        pill.setCornerRadius(dp(100));
        badge.setBackground(pill);
        badge.setPadding(dp(10), dp(4), dp(10), dp(4));
        return badge;
    }

    private String statusLine(SavedHook hook) {
        if (!hook.enabled) {
            return getString(R.string.hook_off);
        }
        if (hook.lastError != null && !hook.lastError.isEmpty()) {
            return getString(R.string.hook_failed, trim(hook.lastError, 200));
        }
        if (hook.lastAppliedAt == 0) {
            return getString(R.string.hook_not_armed);
        }
        return getString(R.string.hook_last_armed, DateFormat.getDateTimeInstance(
                DateFormat.SHORT, DateFormat.SHORT).format(new Date(hook.lastAppliedAt)));
    }

    /**
     * Turns a hook on or off, and makes the running app agree.
     *
     * <p>Off is the one that matters: the point of this page is that the user can
     * stop something that is otherwise re-arming itself, so the switch has to
     * reach into the process rather than only edit a record.
     */
    private void setHookEnabled(SavedHook hook, boolean enabled) {
        HookStore.of(this).setEnabled(hook.id, enabled);
        McpService service = McpService.instance();
        if (service == null || !service.isRunning() || !service.hasPeer(hook.packageName)) {
            toast(getString(enabled
                    ? R.string.toast_hook_saved_later
                    : R.string.toast_hook_saved_nothing_to_stop));
            renderHooks();
            return;
        }

        new Thread(() -> {
            String message;
            try {
                if (enabled) {
                    JSONObject result = service.armHook(hook);
                    int applied = result == null ? 0 : result.optInt("applied", 0);
                    message = applied > 0
                            ? getString(R.string.toast_hook_armed, applied)
                            : getString(R.string.toast_hook_not_taken);
                } else {
                    service.disarmHook(hook);
                    message = getString(R.string.toast_hook_stopped);
                }
            } catch (Throwable t) {
                message = getString(R.string.toast_hook_unreachable, t.getMessage());
            }
            String finalMessage = message;
            runOnUiThread(() -> {
                toast(finalMessage);
                renderHooks();
            });
        }, "posedmcp-hook-toggle").start();
    }

    private void confirmDeleteHook(SavedHook hook) {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.dialog_delete_hook_title)
                .setMessage(getString(R.string.dialog_delete_hook_body, hook.target()))
                .setPositiveButton(R.string.action_delete, (dialog, which) -> {
                    HookStore.of(this).delete(hook.id);
                    McpService service = McpService.instance();
                    if (service != null && service.isRunning()
                            && service.hasPeer(hook.packageName)) {
                        new Thread(() -> {
                            try {
                                service.disarmHook(hook);
                            } catch (Throwable t) {
                                Logx.w("could not unhook " + hook.target() + ": " + t);
                            }
                            runOnUiThread(this::renderHooks);
                        }, "posedmcp-hook-delete").start();
                    } else {
                        renderHooks();
                    }
                })
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    /**
     * The notice that system hooks have been switched off from outside this app.
     *
     * <p>Shown whether or not the list holds a system hook: the reason someone is
     * on this page may be that something they expected is not running, and this
     * notice is the only thing that would say so.
     */
    private View hookSuspensionNotice(String reason) {
        MaterialCardView card = new MaterialCardView(this);
        card.setCardElevation(dp(1));
        LinearLayout.LayoutParams cardParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        cardParams.topMargin = dp(12);
        card.setLayoutParams(cardParams);

        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(16);
        inner.setPadding(pad, pad, pad, dp(12));

        TextView heading = title(getString(R.string.hooks_suspended_title));
        heading.setTextColor(color(androidx.appcompat.R.attr.colorError));
        inner.addView(heading);
        inner.addView(body(getString(R.string.hooks_suspended_body)));
        inner.addView(caption(reason));

        LinearLayout actions = row();
        actions.addView(outlinedButton(getString(R.string.action_lift_suspension),
                v -> confirmLiftSuspension()));
        inner.addView(actions);

        card.addView(inner);
        return card;
    }

    /**
     * Lifting the suspension puts back whatever may have stopped the device
     * booting, so it is asked about rather than just done - the button is one tap
     * away from a phone that does not come back.
     */
    private void confirmLiftSuspension() {
        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.dialog_lift_title)
                .setMessage(R.string.dialog_lift_body)
                .setPositiveButton(R.string.action_lift_it, (dialog, which) -> new Thread(() -> {
                    String problem = HookGuard.liftSuspension(this);
                    runOnUiThread(() -> {
                        toast(problem == null ? getString(R.string.toast_lifted) : problem);
                        renderHooks();
                    });
                }, "posedmcp-lift-suspension").start())
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void showHookSource(SavedHook hook) {
        String stored;
        int intro = 0;
        if (SavedHook.BODY_LUA.equals(hook.body)) {
            stored = hook.source;
        } else if (SavedHook.BODY_COUNTER.equals(hook.body)) {
            stored = prettyJson(hook.spec);
            intro = R.string.hook_source_counter;
        } else if (SavedHook.BODY_NATIVE.equals(hook.body)
                || SavedHook.LAYER_NATIVE.equals(hook.layer)) {
            stored = hook.spec == null || hook.spec.isEmpty() ? hook.source : hook.spec;
            intro = R.string.hook_source_native;
        } else {
            stored = prettyJson(hook.spec);
            intro = R.string.hook_source_rule;
        }
        if (TextUtils.isEmpty(stored)) stored = hook.source;
        if (TextUtils.isEmpty(stored)) stored = getString(R.string.native_hook_no_source);

        TextView content = monoBlock(stored);
        content.setTextColor(color(com.google.android.material.R.attr.colorOnSurface));
        content.setPadding(dp(16), dp(16), dp(16), dp(16));
        LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        if (intro != 0) {
            TextView note = body(getString(intro));
            LinearLayout.LayoutParams noteParams = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            noteParams.setMargins(dp(20), dp(8), dp(20), 0);
            note.setLayoutParams(noteParams);
            container.addView(note);
        }
        ScrollView scroll = new ScrollView(this);
        LinearLayout.LayoutParams contentParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        contentParams.setMargins(dp(16), dp(8), dp(16), dp(16));
        scroll.addView(content, contentParams);
        container.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        new MaterialAlertDialogBuilder(this)
                .setTitle(hook.target())
                .setView(container)
                .setPositiveButton(R.string.action_close, null)
                .show();
    }

    private static String prettyJson(String raw) {
        if (raw == null) return "";
        try {
            return new JSONObject(raw).toString(2);
        } catch (Throwable ignored) {
            return raw;
        }
    }

    private String appLabel(String pkg) {
        if (SavedHook.isSystem(pkg)) {
            // It has no application label because it is not an application; left
            // to the fallback below it would be shown as the bare word "android",
            // which tells the user nothing about what they are looking at.
            return getString(R.string.label_system_framework);
        }
        try {
            ApplicationInfo info = getPackageManager().getApplicationInfo(pkg, 0);
            String label = String.valueOf(getPackageManager().getApplicationLabel(info));
            return label.equals(pkg) ? pkg : label;
        } catch (Throwable t) {
            return pkg;
        }
    }

    // ---- type scale --------------------------------------------------------

    private TextView headline(String value) {
        TextView tv = new TextView(this);
        tv.setText(value);
        tv.setTextAppearance(com.google.android.material.R.style
                .TextAppearance_Material3_DisplaySmall_Emphasized);
        tv.setAccessibilityHeading(true);
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tv.setPaddingRelative(dp(20), dp(6), dp(20), dp(12));
        return tv;
    }

    private TextView title(String value) {
        TextView tv = new TextView(this);
        tv.setText(value);
        tv.setTextAppearance(com.google.android.material.R.style
                .TextAppearance_Material3_TitleMedium);
        return tv;
    }

    private TextView body(String value) {
        TextView tv = new TextView(this);
        tv.setText(value);
        tv.setTextAppearance(com.google.android.material.R.style
                .TextAppearance_Material3_BodyMedium);
        tv.setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        tv.setLayoutParams(lp);
        return tv;
    }

    /** A selectable monospace block for addresses and source. */
    private TextView monoBlock(String value) {
        TextView tv = new TextView(this);
        tv.setText(value);
        tv.setTextAppearance(com.google.android.material.R.style
                .TextAppearance_Material3_BodySmall);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setTextIsSelectable(true);
        tv.setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant));
        tv.setBackgroundColor(color(com.google.android.material.R.attr.colorSurfaceContainerHighest));
        int p = dp(12);
        tv.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        tv.setLayoutParams(lp);
        return tv;
    }

    private TextView emphasizedText(String value) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextAppearance(com.google.android.material.R.style
                .TextAppearance_Material3_BodySmall);
        text.setTypeface(Typeface.MONOSPACE);
        text.setTextColor(color(com.google.android.material.R.attr.colorOnSecondaryContainer));
        GradientDrawable background = new GradientDrawable();
        background.setColor(color(com.google.android.material.R.attr.colorSecondaryContainer));
        background.setCornerRadius(dp(12));
        text.setBackground(background);
        int p = dp(12);
        text.setPadding(p, p, p, p);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        text.setLayoutParams(lp);
        return text;
    }

    private TextView caption(String value) {
        TextView tv = new TextView(this);
        tv.setText(value);
        tv.setTextAppearance(com.google.android.material.R.style
                .TextAppearance_Material3_BodySmall);
        tv.setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(6);
        tv.setLayoutParams(lp);
        return tv;
    }

    private TextView section(String value) {
        TextView tv = new TextView(this);
        tv.setText(value);
        tv.setTextAppearance(com.google.android.material.R.style
                .TextAppearance_Material3_TitleMedium_Emphasized);
        tv.setAccessibilityHeading(true);
        tv.setTextColor(color(androidx.appcompat.R.attr.colorPrimary));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(24);
        lp.bottomMargin = dp(8);
        tv.setLayoutParams(lp);
        return tv;
    }

    private TextView keyValue(String key, String value) {
        TextView tv = new TextView(this);
        tv.setText(getString(R.string.entry_status, key, value));
        tv.setTextAppearance(com.google.android.material.R.style
                .TextAppearance_Material3_BodyMedium);
        tv.setPadding(0, dp(3), 0, 0);
        return tv;
    }

    private TextView text(String value) {
        TextView tv = new TextView(this);
        tv.setText(value);
        return tv;
    }

    // ---- layout helpers ----------------------------------------------------

    private int color(int attribute) {
        return MaterialColors.getColor(root == null ? getWindow().getDecorView() : root, attribute);
    }

    private LinearLayout column() {
        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(20);
        column.setPadding(pad, pad, pad, dp(32));
        return column;
    }

    private ScrollView scrolled(View content) {
        ScrollView scroll = new ScrollView(this);
        scroll.addView(content);
        return scroll;
    }

    private LinearLayout cardContent() {
        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = dp(18);
        content.setPadding(padding, padding, padding, padding);
        return content;
    }

    private MaterialCardView card(View content) {
        MaterialCardView card = new MaterialCardView(this);
        card.addView(content);
        return card;
    }

    private ListItemLayout valueEntry(int label, String value, View actions) {
        TextView preview = listSupportingText(value);
        preview.setTypeface(Typeface.MONOSPACE);
        preview.setSingleLine(true);
        preview.setEllipsize(TextUtils.TruncateAt.END);
        return listEntry(listRow(getString(label), preview, 0, actions), null);
    }

    private ListItemLayout settingsEntry(int label, String supporting, int icon, Runnable action) {
        return listEntry(listRow(getString(label), listSupportingText(supporting), icon,
                listIcon(R.drawable.ic_chevron)), action);
    }

    private void addEntries(LinearLayout parent, ListItemLayout... entries) {
        for (int i = 0; i < entries.length; i++) {
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) params.topMargin = dp(2);
            entries[i].updateAppearance(i, entries.length);
            parent.addView(entries[i], params);
        }
    }

    private ListItemLayout listEntry(View content, Runnable action) {
        ListItemLayout entry = new ListItemLayout(this);
        ListItemCardView card = new ListItemCardView(this, null,
                com.google.android.material.R.attr.listItemCardViewSegmentedStyle);
        card.setDuplicateParentStateEnabled(true);
        card.addView(content, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        if (action != null) card.setOnClickListener(v -> action.run());
        entry.addView(card, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return entry;
    }

    private ListItemLayout drawer(LinearLayout list, String label, String supporting, View action,
            LinearLayout details, Runnable onLongPress, Set<String> expandedItems, String key) {
        LinearLayout trailing = new LinearLayout(this);
        trailing.setGravity(Gravity.CENTER_VERTICAL);
        if (action != null) trailing.addView(action);
        ImageView arrow = listIcon(R.drawable.ic_expand);
        trailing.addView(arrow, new LinearLayout.LayoutParams(dp(24), dp(24)));
        LinearLayout header = listRow(label, listSupportingText(supporting), 0, trailing);
        TypedValue ripple = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
        header.setBackgroundResource(ripple.resourceId);
        header.setFocusable(true);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.addView(header);
        content.addView(details);
        updateDrawer(header, arrow, details, expandedItems.contains(key));
        header.setOnClickListener(v -> {
            if (ValueAnimator.areAnimatorsEnabled()) {
                TransitionManager.beginDelayedTransition(list, new ChangeBounds().setDuration(220));
            }
            boolean expanded = expandedItems.add(key);
            if (!expanded) expandedItems.remove(key);
            updateDrawer(header, arrow, details, expanded);
        });
        if (onLongPress != null) {
            header.setOnLongClickListener(v -> {
                onLongPress.run();
                return true;
            });
            content.setOnLongClickListener(v -> {
                onLongPress.run();
                return true;
            });
        }
        ListItemLayout entry = listEntry(content, null);
        if (onLongPress != null) {
            entry.setOnLongClickListener(v -> {
                onLongPress.run();
                return true;
            });
        }
        return entry;
    }

    /**
     * A drawer whose body is built the first time it is opened.
     *
     * <p>The hook page can hold ninety-odd hook rows. Building all of them on a
     * page switch is what made that switch stutter; a header per app is cheap,
     * and a body costs nothing until the user asks to see it.
     */
    private ListItemLayout drawerLazy(LinearLayout list, String label, String supporting,
            View action, Supplier<LinearLayout> detailsFactory, Set<String> expandedItems,
            String key) {
        LinearLayout trailing = new LinearLayout(this);
        trailing.setGravity(Gravity.CENTER_VERTICAL);
        if (action != null) trailing.addView(action);
        ImageView arrow = listIcon(R.drawable.ic_expand);
        trailing.addView(arrow, new LinearLayout.LayoutParams(dp(24), dp(24)));
        LinearLayout header = listRow(label, listSupportingText(supporting), 0, trailing);
        TypedValue ripple = new TypedValue();
        getTheme().resolveAttribute(android.R.attr.selectableItemBackground, ripple, true);
        header.setBackgroundResource(ripple.resourceId);
        header.setFocusable(true);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.addView(header);
        LinearLayout placeholder = new LinearLayout(this);
        placeholder.setVisibility(View.GONE);
        content.addView(placeholder);

        final LinearLayout[] details = {null};
        Runnable ensureDetails = () -> {
            if (details[0] != null) return;
            details[0] = detailsFactory.get();
            content.removeView(placeholder);
            content.addView(details[0]);
        };
        boolean expanded = expandedItems.contains(key);
        if (expanded) ensureDetails.run();
        updateDrawer(header, arrow, details[0] != null ? details[0] : placeholder, expanded);

        header.setOnClickListener(v -> {
            if (ValueAnimator.areAnimatorsEnabled()) {
                TransitionManager.beginDelayedTransition(list, new ChangeBounds().setDuration(220));
            }
            boolean now = expandedItems.add(key);
            if (!now) expandedItems.remove(key);
            if (now) ensureDetails.run();
            updateDrawer(header, arrow, details[0] != null ? details[0] : placeholder, now);
        });
        return listEntry(content, null);
    }

    private void updateDrawer(View header, ImageView arrow, View details, boolean expanded) {
        details.setVisibility(expanded ? View.VISIBLE : View.GONE);
        arrow.setRotation(expanded ? 180f : 0f);
        header.setStateDescription(getString(expanded ? R.string.list_expanded : R.string.list_collapsed));
    }

    private LinearLayout listRow(String label, TextView supporting, int leadingIcon, View trailing) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(56));
        row.setPaddingRelative(dp(16), dp(8), dp(12), dp(8));
        if (leadingIcon != 0) {
            LinearLayout.LayoutParams iconParams = new LinearLayout.LayoutParams(dp(24), dp(24));
            iconParams.setMarginEnd(dp(16));
            row.addView(listIcon(leadingIcon), iconParams);
        }

        LinearLayout text = new LinearLayout(this);
        text.setOrientation(LinearLayout.VERTICAL);
        text.addView(title(label));
        if (supporting != null) text.addView(supporting);
        row.addView(text, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout.LayoutParams trailingParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        trailingParams.setMarginStart(dp(8));
        row.addView(trailing, trailingParams);
        return row;
    }

    private TextView listSupportingText(String value) {
        if (value == null) return null;
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium);
        text.setTextColor(color(com.google.android.material.R.attr.colorOnSurfaceVariant));
        return text;
    }

    private ImageView listIcon(int resource) {
        ImageView icon = new ImageView(this);
        icon.setImageResource(resource);
        icon.setImageTintList(ColorStateList.valueOf(color(
                com.google.android.material.R.attr.colorOnSurfaceVariant)));
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        return icon;
    }

    private MaterialSplitButton splitActions(int copyLabel, Runnable copy,
            int secondaryIcon, int secondaryLabel, Runnable secondaryAction) {
        MaterialSplitButton split = new MaterialSplitButton(this);
        split.setPadding(0, 0, 0, 0);
        MaterialButton copyButton = iconButton(com.google.android.material.R.attr
                .materialSplitButtonIconFilledTonalStyle, R.drawable.ic_copy, copyLabel, copy);
        MaterialButton secondaryButton = iconButton(com.google.android.material.R.attr
                .materialSplitButtonIconFilledTonalStyle, secondaryIcon, secondaryLabel, secondaryAction);
        split.addView(copyButton, new LinearLayout.LayoutParams(dp(48), dp(48)));
        split.addView(secondaryButton, new LinearLayout.LayoutParams(dp(48), dp(48)));
        secondaryButton.setCheckable(false);
        secondaryButton.setStateDescription(null);
        return split;
    }

    private MaterialButton iconButton(int style, int icon, int label, Runnable action) {
        MaterialButton button = new MaterialButton(this, null, style);
        button.setIconResource(icon);
        button.setContentDescription(getString(label));
        button.setTooltipText(getString(label));
        button.setOnClickListener(v -> action.run());
        return button;
    }

    private LinearLayout row() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.START);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        row.setLayoutParams(lp);
        return row;
    }

    private MaterialButton filledButton(String label, View.OnClickListener listener) {
        // The theme's button style is the filled one in Material 3; naming it
        // keeps "primary action" explicit rather than a constructor default.
        return button(label, listener, com.google.android.material.R.attr.materialButtonStyle);
    }

    private MaterialButton tonalButton(String label, View.OnClickListener listener) {
        return button(label, listener,
                com.google.android.material.R.attr.materialButtonTonalStyle);
    }

    private MaterialButton outlinedButton(String label, View.OnClickListener listener) {
        return button(label, listener,
                com.google.android.material.R.attr.materialButtonOutlinedStyle);
    }

    private MaterialButton button(String label, View.OnClickListener listener, int style) {
        MaterialButton button = new MaterialButton(this, null, style);
        button.setText(label);
        button.setAllCaps(false);
        button.setOnClickListener(listener);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.rightMargin = dp(8);
        button.setLayoutParams(lp);
        return button;
    }

    private interface OnChecked {
        void onChecked(boolean checked);
    }

    private View toggle(boolean initial, OnChecked listener) {
        return toggle("", initial, listener);
    }

    private View toggle(String label, boolean initial, OnChecked listener) {
        MaterialSwitch toggle = new MaterialSwitch(this);
        toggle.setText(label);
        toggle.setChecked(initial);
        toggle.setTextAppearance(com.google.android.material.R.style
                .TextAppearance_Material3_BodyMedium);
        int pad = dp(6);
        toggle.setPadding(0, pad, 0, pad);
        toggle.setOnCheckedChangeListener((v, checked) -> listener.onChecked(checked));
        return toggle;
    }

    private int dp(int value) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, value,
                getResources().getDisplayMetrics());
    }

    private static String trim(String value, int limit) {
        if (value == null) {
            return "";
        }
        String flat = value.trim();
        return flat.length() <= limit ? flat : flat.substring(0, limit) + "…";
    }

    private void copy(String label, String value, boolean sensitive) {
        ClipboardManager clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            ClipData clip = ClipData.newPlainText(label, value);
            if (sensitive) {
                android.os.PersistableBundle extras = new android.os.PersistableBundle();
                extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
                clip.getDescription().setExtras(extras);
            }
            clipboard.setPrimaryClip(clip);
            toast(getString(R.string.toast_copied));
        }
    }

    private void toast(String message) {
        Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
    }

    private boolean isBatteryExempt() {
        try {
            android.os.PowerManager pm =
                    (android.os.PowerManager) getSystemService(POWER_SERVICE);
            return pm != null && pm.isIgnoringBatteryOptimizations(getPackageName());
        } catch (Throwable t) {
            return false;
        }
    }

    private void openBatterySettings() {
        // Asking directly is the shortest path; some ROMs refuse it, so fall
        // back to the list the user can pick from.
        try {
            startActivity(new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                    Uri.parse("package:" + getPackageName())));
            return;
        } catch (Throwable ignored) {
        }
        try {
            startActivity(new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS));
        } catch (Throwable t) {
            toast(getString(R.string.toast_battery_settings_failed));
        }
    }

    /**
     * Switches a faulted accessibility service off and on, which is the only
     * thing that clears it.
     *
     * <p>A button rather than a tool. An agent quietly re-granting itself an
     * accessibility service is the shape of thing the confirmation gate exists
     * to stop, and an agent that thought it needed this could already ask for a
     * root shell and be told no.
     */
    private void repairAccessibility() {
        AccessibilityRepair.Plan plan = AccessibilityRepair.plan(this);
        if (plan == null) {
            toast(getString(R.string.toast_a11y_read_failed));
            return;
        }

        new MaterialAlertDialogBuilder(this)
                .setTitle(R.string.dialog_repair_title)
                .setMessage(getString(R.string.dialog_repair_body,
                        plan.commandWithout(), plan.commandFull()))
                .setPositiveButton(R.string.action_repair,
                        (dialog, which) -> runAccessibilityRepair(plan))
                .setNegativeButton(R.string.action_cancel, null)
                .show();
    }

    private void runAccessibilityRepair(AccessibilityRepair.Plan plan) {
        toast(getString(R.string.toast_repairing));
        new Thread(() -> {
            String failure = AccessibilityRepair.apply(plan);
            try {
                // Let the framework bind it before the page is redrawn, so what
                // it shows is the result rather than the state it was in.
                Thread.sleep(1_500L);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            runOnUiThread(() -> {
                toast(failure == null ? getString(R.string.toast_repaired) : failure);
                renderStatus();
            });
        }, "posedmcp-a11y-repair").start();
    }

    private void ensureNotificationPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},
                    REQUEST_NOTIFICATIONS);
        }
    }
}
