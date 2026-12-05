package com.limelight.preferences;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;

import com.limelight.R;
import com.limelight.binding.video.DisplayFrameRatePolicy;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

/**
 * "Fixed timing on adaptive screens" (DisplayFrameRatePolicy.adaptiveInUse) and the tags rows give when they do
 * nothing (SettingRules.framePacingUnused, displayQueueRecoveryUnused).
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 28, qualifiers = "en", application = Application.class)
public class SettingTagsTest {
    private Context context;
    private SharedPreferences prefs;

    @Before
    public void setUp() {
        context = RuntimeEnvironment.getApplication();
        prefs = PreferenceManager.getDefaultSharedPreferences(context);
        prefs.edit().clear().commit();
    }

    @After
    public void tearDown() {
        DisplayFrameRatePolicy.arrScreenOverride = null;
    }

    @Test
    public void anArrScreenIsAdaptiveUnlessFixedTimingIsOnWithVrrOff() {
        // arr, vrr, fixed timing
        assertFalse("no ARR: a fixed refresh", DisplayFrameRatePolicy.adaptiveInUse(false, false, false));
        assertFalse(DisplayFrameRatePolicy.adaptiveInUse(false, false, true));
        assertFalse(DisplayFrameRatePolicy.adaptiveInUse(false, true, false));
        assertFalse(DisplayFrameRatePolicy.adaptiveInUse(false, true, true));
        assertTrue("ARR, VRR off, the default", DisplayFrameRatePolicy.adaptiveInUse(true, false, false));
        assertFalse("ARR, VRR off, fixed timing on", DisplayFrameRatePolicy.adaptiveInUse(true, false, true));
        assertTrue("VRR keeps ARR adaptive", DisplayFrameRatePolicy.adaptiveInUse(true, true, false));
        assertTrue("fixed timing does nothing under VRR", DisplayFrameRatePolicy.adaptiveInUse(true, true, true));
    }
}
