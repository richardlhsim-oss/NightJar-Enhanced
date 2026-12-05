package com.limelight.preferences;

import android.app.Application;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;

import com.limelight.R;
import com.limelight.nvstream.jni.NightjarInputJni;
import com.limelight.ui.StreamMenuHint;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Verifies mutual exclusion between Android's Control Center combo ({@code list_gamepad_menu_combo})
 * and stream exit shortcut ({@code list_gamepad_quit_combo}) across defaults, pickers, and conflict
 * states.
 */
@RunWith(org.robolectric.RobolectricTestRunner.class)
@Config(sdk = 28, application = Application.class)
public class GamepadComboPreferenceTest {
    private static Application app() {
        return RuntimeEnvironment.getApplication();
    }

    private static List<String> offeredValues(CharSequence[] values, String taken) {
        List<String> out = new ArrayList<>();
        for (int idx : GamepadComboPreference.offered(values, taken)) {
            out.add(values[idx].toString());
        }
        return out;
    }

    @Test
    public void androidDefaultsOfferAllNonConflictingChoices() {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(app());
        prefs.edit().clear().commit();

        CharSequence[] menuValues = app().getResources().getStringArray(R.array.gamepad_menu_combo_values);
        CharSequence[] quitValues = app().getResources().getStringArray(R.array.gamepad_quit_combo_values);

        // Android defaults: menu is start_select_lb_rb, quit is off.
        assertEquals("start_select_lb_rb", PreferenceConfiguration.DEFAULT_GAMEPAD_MENU_COMBO);
        assertNull(GamepadComboPreference.taken(prefs, GamepadComboPreference.MENU_KEY));
        assertEquals("start_select_lb_rb", GamepadComboPreference.taken(prefs, GamepadComboPreference.QUIT_KEY));

        List<String> offeredMenu = offeredValues(menuValues,
                GamepadComboPreference.taken(prefs, GamepadComboPreference.MENU_KEY));
        List<String> offeredQuit = offeredValues(quitValues,
                GamepadComboPreference.taken(prefs, GamepadComboPreference.QUIT_KEY));

        assertEquals(menuValues.length, offeredMenu.size());
        assertEquals(quitValues.length, offeredQuit.size());
        assertTrue(offeredMenu.contains("start_select_lb_rb"));
        assertTrue(offeredMenu.contains("start_select"));
        assertTrue(offeredMenu.contains("unset"));
        assertFalse("start_select_lb_rb is never offered as an Android quit combo",
                offeredQuit.contains("start_select_lb_rb"));
    }

    @Test
    public void eachPickerExcludesTheOtherSettingsCombination() {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(app());
        CharSequence[] menuValues = app().getResources().getStringArray(R.array.gamepad_menu_combo_values);
        CharSequence[] quitValues = app().getResources().getStringArray(R.array.gamepad_quit_combo_values);

        // Choosing a quit combo hides it from the menu combo picker.
        prefs.edit()
                .putString(GamepadComboPreference.QUIT_KEY, "lb_rb_a_b")
                .putString(GamepadComboPreference.MENU_KEY, "start_select_lb_rb")
                .commit();
        String menuTaken = GamepadComboPreference.taken(prefs, GamepadComboPreference.MENU_KEY);
        assertEquals("lb_rb_a_b", menuTaken);
        List<String> offeredMenu = offeredValues(menuValues, menuTaken);
        assertFalse(offeredMenu.contains("lb_rb_a_b"));
        assertEquals(menuValues.length - 1, offeredMenu.size());

        // Choosing a shared combo for the menu hides it from the quit combo picker.
        prefs.edit()
                .putString(GamepadComboPreference.QUIT_KEY, "off")
                .putString(GamepadComboPreference.MENU_KEY, "select_lb_rb_y")
                .commit();
        String quitTaken = GamepadComboPreference.taken(prefs, GamepadComboPreference.QUIT_KEY);
        assertEquals("select_lb_rb_y", quitTaken);
        List<String> offeredQuit = offeredValues(quitValues, quitTaken);
        assertFalse(offeredQuit.contains("select_lb_rb_y"));
        assertEquals(quitValues.length - 1, offeredQuit.size());

        // Setting menu to unset or start_select leaves all Android quit combos available.
        for (String nonQuitMenu : Arrays.asList("unset", "start_select")) {
            prefs.edit().putString(GamepadComboPreference.MENU_KEY, nonQuitMenu).commit();
            List<String> allQuit = offeredValues(quitValues,
                    GamepadComboPreference.taken(prefs, GamepadComboPreference.QUIT_KEY));
            assertEquals("menu=" + nonQuitMenu, quitValues.length, allQuit.size());
        }
    }

    @Test
    public void conflictFromImportedPrefsYieldsToQuitCombo() {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(app());
        CharSequence[] menuValues = app().getResources().getStringArray(R.array.gamepad_menu_combo_values);
        CharSequence[] quitValues = app().getResources().getStringArray(R.array.gamepad_quit_combo_values);

        for (String combo : Arrays.asList("select_lb_rb_y", "start_lb_rb_a", "start_lb_rb_b", "lb_rb_x_y", "lb_rb_a_b")) {
            prefs.edit()
                    .putString(GamepadComboPreference.MENU_KEY, combo)
                    .putString(GamepadComboPreference.QUIT_KEY, combo)
                    .commit();

            // Both pickers refuse to offer the conflicting combo while the other holds it.
            assertFalse(offeredValues(menuValues, GamepadComboPreference.taken(prefs, GamepadComboPreference.MENU_KEY))
                    .contains(combo));
            assertFalse(offeredValues(quitValues, GamepadComboPreference.taken(prefs, GamepadComboPreference.QUIT_KEY))
                    .contains(combo));

            // Runtime policy: quit combo wins; menu combo and first-stream hint treat menu combo as disabled.
            assertNotEquals("quit active for " + combo, 0, NightjarInputJni.quitComboMask(combo));
            assertEquals("menu yields to quit for " + combo, 0, NightjarInputJni.menuComboMask(combo, combo));
            assertNull("hint omits conflicting combo " + combo, StreamMenuHint.comboLabel(app(), combo, combo));
        }

        // Default non-conflict pair stays active on Android.
        assertNotEquals(0, NightjarInputJni.menuComboMask("start_select_lb_rb", "off"));
        assertEquals(0, NightjarInputJni.quitComboMask("off"));
        assertEquals("Start + Select + LB + RB", StreamMenuHint.comboLabel(app(), "start_select_lb_rb", "off"));
    }
}
