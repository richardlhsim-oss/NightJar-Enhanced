package com.limelight.preferences;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Bundle;
import android.util.AttributeSet;

import com.google.android.material.dialog.MaterialAlertDialogBuilder;
import com.limelight.R;

import java.util.ArrayList;
import java.util.List;

/**
 * The stream exit shortcut and "Buttons to show/hide the Control Center": one combination never does both, so each
 * picker leaves out the combination the other holds. The menu's picker also offers Reset, back to its default.
 */
public class GamepadComboPreference extends MaterialListPreference {
    static final String QUIT_KEY = SettingsCatalogGen.GAMEPAD_QUIT_COMBO_PREF_STRING;
    static final String MENU_KEY = SettingsCatalogGen.GAMEPAD_MENU_COMBO_PREF_STRING;
    static final String QUIT_OFF = "off";
    static final String MENU_UNSET = "unset";
    static final String MENU_DEFAULT = PreferenceConfiguration.DEFAULT_GAMEPAD_MENU_COMBO;

    private CharSequence[] allNames;
    private CharSequence[] allValues;

    public GamepadComboPreference(Context context, AttributeSet attrs) {
        super(context, attrs);
    }

    private boolean isMenu() {
        return MENU_KEY.equals(getKey());
    }

    /** The other setting's combination, which this picker leaves out; null when it has none. */
    static String taken(SharedPreferences prefs, String key) {
        boolean menu = MENU_KEY.equals(key);
        String other = menu ? prefs.getString(QUIT_KEY, QUIT_OFF) : prefs.getString(MENU_KEY, MENU_DEFAULT);
        return QUIT_OFF.equals(other) || MENU_UNSET.equals(other) ? null : other;
    }

    /** The values offered beside {@code taken}: all of them but that one. */
    static List<Integer> offered(CharSequence[] values, String taken) {
        List<Integer> kept = new ArrayList<>();
        for (int i = 0; i < values.length; i++) {
            if (taken == null || !taken.contentEquals(values[i])) kept.add(i);
        }
        return kept;
    }

    @Override
    protected void showDialog(Bundle state) {
        if (allValues == null) {
            allNames = getEntries();
            allValues = getEntryValues();
        }
        SharedPreferences prefs = getSharedPreferences();
        List<Integer> kept = offered(allValues, prefs == null ? null : taken(prefs, getKey()));
        CharSequence[] names = new CharSequence[kept.size()];
        CharSequence[] values = new CharSequence[kept.size()];
        for (int i = 0; i < kept.size(); i++) {
            names[i] = allNames[kept.get(i)];
            values[i] = allValues[kept.get(i)];
        }
        setEntries(names);
        setEntryValues(values);
        super.showDialog(state);
    }

    @Override
    protected void customizePicker(MaterialAlertDialogBuilder builder) {
        // Not when the exit shortcut holds the default: one combination never does both.
        SharedPreferences prefs = getSharedPreferences();
        boolean defaultTaken = prefs != null && MENU_DEFAULT.equals(taken(prefs, getKey()));
        if (isMenu() && !MENU_DEFAULT.equals(getValue()) && !defaultTaken) {
            builder.setPositiveButton(R.string.gamepad_menu_combo_reset, (dialog, which) -> {
                if (callChangeListener(MENU_DEFAULT)) setValue(MENU_DEFAULT);
            });
        }
    }

    @Override
    public CharSequence getEntry() {
        // The row names the value even when the other setting took it (a file from elsewhere): from the full list.
        if (allValues != null) {
            String value = getValue();
            for (int i = 0; i < allValues.length; i++) {
                if (allValues[i].toString().equals(value)) return allNames[i];
            }
        }
        return super.getEntry();
    }
}
