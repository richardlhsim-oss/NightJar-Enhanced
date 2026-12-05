package com.limelight.preferences;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;

/**
 * Mouse mode for a physical mouse: Captured, Desktop pointer or Automatic (the default), which
 * captures the mouse while a game takes it and is a desktop pointer drawn on this device while the
 * PC shows its pointer (docs/designs/30-automatic-mouse-mode.md). Older versions store the switch
 * {@code checkbox_absolute_mouse_mode} (on: Desktop pointer); the {@link #PREF} value adds Automatic
 * and is trusted only while it agrees with that switch, so a mode picked in an older version still
 * wins after an upgrade, as {@code TouchMode} does. Every save writes the switch too. A device that
 * offers no choice ({@link #offered}) hides the row and stays Captured, whatever is stored.
 */
public final class MouseModeChoice {
    public static final String PREF = "list_mouse_mode";
    /** The switch older versions read and write; the picker's row keeps its key. */
    public static final String LEGACY_PREF = StreamSettings.MOUSE_MODE_KEY;

    // Positions in the mouse_mode_names array.
    public static final int CAPTURED = 0;
    public static final int DESKTOP = 1;
    public static final int AUTOMATIC = 2;

    private static final String[] VALUES = {"captured", "desktop", "automatic"};
    /** NVIDIA SHIELD's raw pointer path: pointer capture there already gives raw mouse input. */
    static final String SHIELD_FEATURE = "com.nvidia.feature.shield";

    private MouseModeChoice() { }

    /**
     * Whether this device offers a choice of mouse mode, and so shows the Mouse mode row: Android 8 or later
     * (pointer capture) and not the SHIELD's raw pointer path. The row rule and {@link #resolve(Context, String,
     * boolean)} both ask this, so a player is never left in a mode they cannot change.
     */
    public static boolean offered(Context context) {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                && !context.getPackageManager().hasSystemFeature(SHIELD_FEATURE);
    }

    /** The mode on this device: Captured where it offers no choice, else {@link #resolve(String, boolean)}. */
    public static int resolve(Context context, String stored, boolean desktopSwitch) {
        return offered(context) ? resolve(stored, desktopSwitch) : CAPTURED;
    }

    /** The mode from the stored value and the older switch: without a value it is Desktop pointer or Automatic. */
    public static int resolve(String stored, boolean desktopSwitch) {
        int legacy = desktopSwitch ? DESKTOP : AUTOMATIC;
        int mode = indexOf(stored);
        if (mode < 0) return legacy;
        return legacyDesktop(mode) == desktopSwitch ? mode : legacy;
    }

    public static int read(Context context, SharedPreferences prefs) {
        return resolve(context, prefs.getString(PREF, null), prefs.getBoolean(LEGACY_PREF, false));
    }

    public static String value(int mode) {
        return VALUES[mode];
    }

    /** Stores the mode, with the switch an older version reads. */
    public static void save(SharedPreferences.Editor editor, int mode) {
        editor.putString(PREF, value(mode)).putBoolean(LEGACY_PREF, legacyDesktop(mode));
    }

    /** What an older version reads: Automatic is Captured there. */
    public static boolean legacyDesktop(int mode) {
        return mode == DESKTOP;
    }

    private static int indexOf(String stored) {
        if (stored == null) return -1;
        for (int i = 0; i < VALUES.length; i++) {
            if (VALUES[i].equals(stored)) return i;
        }
        return -1;
    }
}
