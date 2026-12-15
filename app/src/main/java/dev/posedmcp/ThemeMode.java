package dev.posedmcp;

import android.app.Activity;
import android.content.Context;
import android.content.res.Configuration;
import android.content.res.Resources;

import androidx.appcompat.app.AppCompatDelegate;

import dev.posedmcp.state.Prefs;

/** Light / system / dark theme preference and the small helpers around it. */
public final class ThemeMode {

    public static final String SYSTEM = "system";
    public static final String LIGHT = "light";
    public static final String DARK = "dark";

    private ThemeMode() {
    }

    public static String read(Context context) {
        String mode = Prefs.of(context).themeMode();
        return LIGHT.equals(mode) || DARK.equals(mode) ? mode : SYSTEM;
    }

    public static void apply(Context context) {
        AppCompatDelegate.setDefaultNightMode(nightMode(read(context)));
    }

    public static int nightMode(String mode) {
        if (LIGHT.equals(mode)) return AppCompatDelegate.MODE_NIGHT_NO;
        if (DARK.equals(mode)) return AppCompatDelegate.MODE_NIGHT_YES;
        return AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM;
    }

    /** The order the toolbar button cycles through: light → system → dark. */
    public static String next(String current) {
        if (LIGHT.equals(current)) return SYSTEM;
        if (SYSTEM.equals(current)) return DARK;
        return LIGHT;
    }

    /** Whether this mode resolves to a dark palette right now. */
    public static boolean isDark(Context context, String mode) {
        if (DARK.equals(mode)) return true;
        if (LIGHT.equals(mode)) return false;
        int ui = Resources.getSystem().getConfiguration().uiMode;
        return (ui & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    public static boolean isDarkNow(Activity activity) {
        int ui = activity.getResources().getConfiguration().uiMode;
        return (ui & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
    }

    /** Persists the choice and makes AppCompat restyle running activities. */
    public static void setAndApply(Context context, String mode) {
        Prefs.of(context).setThemeMode(mode);
        AppCompatDelegate.setDefaultNightMode(nightMode(mode));
    }

    public static int iconRes(String mode) {
        if (LIGHT.equals(mode)) return R.drawable.ic_theme_light;
        if (DARK.equals(mode)) return R.drawable.ic_theme_dark;
        return R.drawable.ic_theme_system;
    }

    public static int labelRes(String mode) {
        if (LIGHT.equals(mode)) return R.string.theme_mode_light;
        if (DARK.equals(mode)) return R.string.theme_mode_dark;
        return R.string.theme_mode_system;
    }
}
