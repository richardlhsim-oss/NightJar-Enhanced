package com.limelight.preferences;

import android.app.Application;
import android.content.Intent;
import android.content.SharedPreferences;
import android.preference.Preference;
import android.preference.PreferenceManager;
import android.view.Display;

import com.limelight.R;
import com.limelight.binding.video.DisplayFrameRatePolicy;
import com.limelight.computers.HostCapabilityCache;
import com.limelight.nvstream.http.HostCapabilities;
import com.limelight.nvstream.http.TestHosts;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.Implementation;
import org.robolectric.annotation.Implements;
import org.robolectric.shadows.ShadowDisplay;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

/**
 * Variable refresh rate is offered from Android 6 on, with or without ARR; where it isn't offered
 * (vrrOfferedOverride stands in for an older Android) it is greyed and reads as off.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, application = Application.class,
        shadows = {VrrOfferedTest.ArrDisplay.class, com.limelight.PcViewLifecycleTest.NoNativeMoonBridge.class},
        instrumentedPackages = "com.limelight.nvstream.jni")
public class VrrOfferedTest {
    @Implements(Display.class)
    public static class ArrDisplay extends ShadowDisplay {
        static boolean supported;

        @Implementation protected boolean hasArrSupport() {
            return supported;
        }
    }

    @After
    public void reset() {
        ArrDisplay.supported = false;
        DisplayFrameRatePolicy.vrrOfferedOverride = null;
        prefs().edit().clear().commit();
    }

    private static SharedPreferences prefs() {
        return PreferenceManager.getDefaultSharedPreferences(RuntimeEnvironment.getApplication());
    }

    @Test
    public void aScreenWithArrOffersVrrAndTheSavedChoiceHolds() {
        ArrDisplay.supported = true;
        prefs().edit().putBoolean(PreferenceConfiguration.VRR_PREF_STRING, true).commit();
        assertTrue(DisplayFrameRatePolicy.vrrOffered(RuntimeEnvironment.getApplication()));
        assertTrue(PreferenceConfiguration.readPreferences(RuntimeEnvironment.getApplication()).vrr);
    }

    @Test
    public void aScreenWithoutArrOffersVrrAtItsTopRateAndTheSavedChoiceHolds() {
        prefs().edit().putBoolean(PreferenceConfiguration.VRR_PREF_STRING, true).commit();
        assertTrue(DisplayFrameRatePolicy.vrrOffered(RuntimeEnvironment.getApplication()));
        assertTrue(PreferenceConfiguration.readPreferences(RuntimeEnvironment.getApplication()).vrr);
        assertFalse("the stream runs at the top rate, not on ARR",
                DisplayFrameRatePolicy.useAdaptiveRefreshRate(36, true, false));
    }

    @Test
    @Config(sdk = 35)
    public void androidBefore16OffersVrr() {
        assertTrue(DisplayFrameRatePolicy.vrrOffered(RuntimeEnvironment.getApplication()));
    }

    @Test
    public void whereNotOfferedTheSettingIsHiddenAndPacingShows() {
        DisplayFrameRatePolicy.vrrOfferedOverride = false;
        prefs().edit().putBoolean(PreferenceConfiguration.VRR_PREF_STRING, true).commit();
        try (ActivityController<StreamSettings> controller = Robolectric.buildActivity(StreamSettings.class).setup()) {
            StreamSettings.SettingsFragment display = SettingsStructureTest.open(controller.get(), "display");
            // Shown only where it works: no greyed row and no sentence.
            assertNull(display.findPreference(PreferenceConfiguration.VRR_PREF_STRING));
            java.util.List<String> shown = new java.util.ArrayList<>();
            android.preference.PreferenceScreen screen = display.getPreferenceScreen();
            for (int i = 0; i < screen.getPreferenceCount(); i++) {
                shown.addAll(SettingsStructureTest.keys((android.preference.PreferenceGroup) screen.getPreference(i)));
            }
            assertTrue("frame pacing applies again", shown.contains("frame_pacing"));
            assertTrue("so does the lower refresh rate", shown.contains("checkbox_reduce_refresh_rate"));
            // Another setting's change reruns the rules; the stored VRR choice still doesn't hide pacing.
            prefs().edit().putBoolean(PreferenceConfiguration.REDUCE_REFRESH_RATE_PREF_STRING, false).commit();
            assertTrue(SettingRules.framePacingApplies(controller.get(), prefs()));
        }
        assertTrue("opening Settings keeps the saved choice for when it is offered",
                prefs().getBoolean(PreferenceConfiguration.VRR_PREF_STRING, false));
        assertTrue(SettingRules.framePacingApplies(RuntimeEnvironment.getApplication(), prefs()));
        DisplayFrameRatePolicy.vrrOfferedOverride = null;
        assertTrue(PreferenceConfiguration.readPreferences(RuntimeEnvironment.getApplication()).vrr);
        assertFalse(SettingRules.framePacingApplies(RuntimeEnvironment.getApplication(), prefs()));
    }

    @Test
    public void whereNotOfferedAPcOrGameLayerCantTurnVrrOn() {
        DisplayFrameRatePolicy.vrrOfferedOverride = false;
        prefs().edit().putString(PreferenceConfiguration.FRAME_PACING_PREF_STRING, "balanced")
                .putBoolean("checkbox_reduce_refresh_rate", true).commit();
        HostStreamProfile.deserialize("v2;vrr=true").save(RuntimeEnvironment.getApplication(), "vrr-pc");
        AppStreamSettings.save(RuntimeEnvironment.getApplication(), "plain-pc", "game", 1,
                HostStreamProfile.deserialize("v2;vrr=true"));
        for (String[] stream : new String[][] {{"vrr-pc", "desktop"}, {"plain-pc", "game"}}) {
            PreferenceConfiguration config = stream(stream[0], stream[1]);
            assertFalse(stream[0], config.vrr);
            assertEquals("pacing stays the chosen one", PreferenceConfiguration.FRAME_PACING_BALANCED, config.framePacing);
            assertTrue("the lower refresh rate stays allowed", config.reduceRefreshRate);
        }
        DisplayFrameRatePolicy.vrrOfferedOverride = null;
        assertTrue(stream("vrr-pc", "desktop").vrr);
        assertTrue(stream("plain-pc", "game").vrr);
    }

    @Test
    public void aPcOrGameLayerThatTurnsVrrOnOrOffUpdatesPacing() {
        Application app = RuntimeEnvironment.getApplication();
        ArrDisplay.supported = true;
        HostStreamProfile.deserialize("v2;vrr=true").save(app, "vrr-pc");
        HostStreamProfile.deserialize("v2;vrr=false").save(app, "flat-pc");
        PreferenceConfiguration config = stream("vrr-pc", "desktop");
        assertTrue("a PC that turns VRR on gets VRR", config.vrr);
        assertEquals(PreferenceConfiguration.FRAME_PACING_MIN_LATENCY, config.framePacing);
        prefs().edit().putBoolean(PreferenceConfiguration.VRR_PREF_STRING, true)
                .putString(PreferenceConfiguration.FRAME_PACING_PREF_STRING, "balanced").commit();
        config = stream("flat-pc", "desktop");
        assertFalse("a PC that turns VRR off disables it", config.vrr);
        assertEquals("and its pacing back", PreferenceConfiguration.FRAME_PACING_BALANCED, config.framePacing);
    }

    @Test
    public void vrrIsASimpleSwitchThatHidesFramePacing() {
        ArrDisplay.supported = true;
        try (ActivityController<StreamSettings> controller = Robolectric.buildActivity(StreamSettings.class).setup()) {
            // The screen holds only the rows shown; the fragment also finds the hidden ones.
            android.preference.PreferenceScreen display =
                    SettingsStructureTest.open(controller.get(), "display").getPreferenceScreen();
            assertTrue(display.findPreference(PreferenceConfiguration.FRAME_PACING_PREF_STRING) != null);
            android.preference.SwitchPreference vrr = (android.preference.SwitchPreference) display.findPreference(
                    PreferenceConfiguration.VRR_PREF_STRING);
            vrr.setChecked(true);
            assertNull(display.findPreference(PreferenceConfiguration.FRAME_PACING_PREF_STRING));
            assertTrue(vrr.isChecked());
        }
    }

    private static PreferenceConfiguration stream(String pc, String game) {
        return PreferenceConfiguration.readPreferences(RuntimeEnvironment.getApplication(), pc,
                HostCapabilities.UNKNOWN, game, 1, StreamLayers.Network.WIFI);
    }

    private static ActivityController<HostStreamSettings> openPc(String uuid) {
        Application app = RuntimeEnvironment.getApplication();
        HostCapabilityCache.save(app, uuid, TestHosts.rubylight());
        Intent intent = new Intent(app, HostStreamSettings.class).putExtra("host_uuid", uuid).putExtra("host_name", "Den PC");
        return Robolectric.buildActivity(HostStreamSettings.class, intent).setup();
    }

    @Test
    public void whereNotOfferedTheStoredChoiceIsKeptAndReadsAsOff() {
        DisplayFrameRatePolicy.vrrOfferedOverride = false;
        prefs().edit().putBoolean(PreferenceConfiguration.VRR_PREF_STRING, true).commit();
        assertFalse(PreferenceConfiguration.readPreferences(RuntimeEnvironment.getApplication()).vrr);
        try (ActivityController<StreamSettings> controller = Robolectric.buildActivity(StreamSettings.class).setup()) {
            SettingsStructureTest.open(controller.get(), "display");
        }
        assertTrue(prefs().getBoolean(PreferenceConfiguration.VRR_PREF_STRING, false));
        DisplayFrameRatePolicy.vrrOfferedOverride = null;
        assertTrue(PreferenceConfiguration.readPreferences(RuntimeEnvironment.getApplication()).vrr);
    }

    @Test
    public void withArrTheSettingCanBeTurnedOn() {
        ArrDisplay.supported = true;
        try (ActivityController<StreamSettings> controller = Robolectric.buildActivity(StreamSettings.class).setup()) {
            StreamSettings.SettingsFragment display = SettingsStructureTest.open(controller.get(), "display");
            assertTrue(display.findPreference(PreferenceConfiguration.VRR_PREF_STRING).isEnabled());
        }
    }
}
