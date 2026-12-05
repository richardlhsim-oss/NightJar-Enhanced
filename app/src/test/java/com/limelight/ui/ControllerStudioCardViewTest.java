/**
 * Unit tests for {@link ControllerStudioCardView} WCAG contrast across Night/Day/High Contrast
 * themes, canonical controller preference keys, and localized TalkBack summaries.
 */
package com.limelight.ui;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.preference.PreferenceManager;

import androidx.core.graphics.ColorUtils;

import com.limelight.R;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.Locale;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
public class ControllerStudioCardViewTest {
    @Test
    public void primaryButtonInkMeetsWcagContrastAcrossNightDayAndHighContrast() {
        int nightMoon = 0xFFF0B866;
        int dayMoonInk = 0xFF7A5010;
        int highContrastYellow = 0xFFFFD60A;

        int nightInk = ControllerStudioCardView.resolvePrimaryButtonInk(0xFF111318, nightMoon);
        assertTrue(ColorUtils.calculateContrast(nightInk, nightMoon) >= 4.5);

        int dayInk = ControllerStudioCardView.resolvePrimaryButtonInk(0xFFFFFFFF, dayMoonInk);
        assertEquals(0xFFFFFFFF, dayInk);
        assertTrue(ColorUtils.calculateContrast(dayInk, dayMoonInk) >= 4.5);

        // Even if a theme supplied low-contrast dark ink over dark bronze, fallback lifts to white.
        int fallbackDayInk = ControllerStudioCardView.resolvePrimaryButtonInk(0xFF111318, dayMoonInk);
        assertEquals(0xFFFFFFFF, fallbackDayInk);
        assertTrue(ColorUtils.calculateContrast(fallbackDayInk, dayMoonInk) >= 4.5);

        int hcInk = ControllerStudioCardView.resolvePrimaryButtonInk(0xFF000000, highContrastYellow);
        assertTrue(ColorUtils.calculateContrast(hcInk, highContrastYellow) >= 4.5);
    }

    @Test
    public void syncFromPreferencesReadsCanonicalKeysAndFormatsLocalizedSummary() {
        Context base = RuntimeEnvironment.getApplication();
        Configuration cfg = new Configuration(base.getResources().getConfiguration());
        cfg.setLocale(Locale.GERMAN);
        Context deContext = base.createConfigurationContext(cfg);
        deContext.setTheme(R.style.AppTheme);

        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(base);
        prefs.edit().clear().commit();

        ControllerStudioCardView freshCard = new ControllerStudioCardView(deContext);
        freshCard.syncFromPreferences(prefs);
        assertTrue("motion sensors default to enabled on Android 13+", freshCard.motionEnabled());

        prefs.edit()
                .putInt(ControllerStudioCardView.PREF_STICK_DZ, -10)
                .putInt(ControllerStudioCardView.PREF_STICK_OUTER_DZ, 20)
                .putInt(ControllerStudioCardView.PREF_TRIGGER_DZ, 5)
                .putBoolean(ControllerStudioCardView.PREF_SWAP_FACE, true)
                .putBoolean(ControllerStudioCardView.PREF_MOTION, false)
                .putBoolean(ControllerStudioCardView.PREF_TOUCHPAD_MOUSE, true)
                .commit();

        ControllerStudioCardView card = new ControllerStudioCardView(deContext);
        card.syncFromPreferences(prefs);

        assertEquals(-10, card.stickDeadzonePercent());
        assertEquals(20, card.stickOuterDeadzonePercent());
        assertEquals(5, card.triggerDeadzonePercent());
        assertTrue(card.facesSwapped());
        assertEquals(0f, ControllerStudioCardView.stickOutput(0.005f, -10), 1e-4f);
        assertTrue(ControllerStudioCardView.stickOutput(0.10f, -10) > 0.18f);
        assertEquals(0f, ControllerStudioCardView.stickOutput(0.10f, 10), 1e-4f);
        assertEquals(0.25f, ControllerStudioCardView.stickOutput(0.25f, 10), 1e-4f);
        assertEquals(0.5f, ControllerStudioCardView.stickOutput(0.45f, 10, 20), 1e-4f);
        assertEquals(1.0f, ControllerStudioCardView.stickOutput(0.80f, 10, 20), 1e-4f);
        String desc = String.valueOf(card.getContentDescription());
        assertTrue("expected German TalkBack summary with outer dead zone, got: " + desc,
                desc.contains("Controller-Studio") && desc.contains("B A Y X")
                        && desc.contains("-10%") && desc.contains("5%")
                        && desc.contains("20%")
                        && desc.contains(deContext.getString(R.string.title_seekbar_stick_outer_deadzone)));
        String readout = card.deadzoneReadout();
        assertTrue("expected header readout with outer dead zone, got: " + readout,
                readout.contains("-10%") && readout.contains("20%") && readout.contains("5%"));
        String freshReadout = freshCard.deadzoneReadout();
        assertTrue("default 0% outer dead zone keeps compact readout, got: " + freshReadout,
                freshReadout.contains("7%") && freshReadout.contains("2%") && !freshReadout.contains("Außen"));
        assertTrue("worst-case inner dead zone ring (20%) must stay strictly inside outer ring (50%)",
                ControllerStudioCardView.stickRingShare(0.20f) < ControllerStudioCardView.stickRingShare(0.50f));
    }

    @Test
    public void accentInkMeetsContrastFloorAcrossThemesAndHighContrast() {
        int nightSurface = 0xFF171B24;
        int daySurface = 0xFFF7F7FA;
        int oledSurface = 0xFF000000;
        int rubyInk = 0xFFFF7596;
        int hcYellow = 0xFFFFD60A;

        int nightAccent = ControllerStudioCardView.resolveAccentInk(rubyInk, nightSurface, 0xFFF5F7FA, false);
        assertTrue(ColorUtils.calculateContrast(nightAccent, nightSurface) >= 4.5);

        // Low-contrast bright ruby on light Day surface must fall back to accessible high-contrast ink.
        int dayAccent = ControllerStudioCardView.resolveAccentInk(rubyInk, daySurface, 0xFF111318, false);
        assertTrue(ColorUtils.calculateContrast(dayAccent, daySurface) >= 4.5);

        int hcAccent = ControllerStudioCardView.resolveAccentInk(hcYellow, oledSurface, 0xFFFFFFFF, true);
        assertTrue(ColorUtils.calculateContrast(hcAccent, oledSurface) >= 7.0);
    }

    @Test
    public void cardHeightScalesWithLargeFontWithoutClipping() {
        Context base = RuntimeEnvironment.getApplication();
        base.setTheme(R.style.AppTheme);
        ControllerStudioCardView normal = new ControllerStudioCardView(base);
        int widthSpec = android.view.View.MeasureSpec.makeMeasureSpec(1080, android.view.View.MeasureSpec.EXACTLY);
        int unspec = android.view.View.MeasureSpec.makeMeasureSpec(0, android.view.View.MeasureSpec.UNSPECIFIED);
        normal.measure(widthSpec, unspec);

        Configuration largeCfg = new Configuration(base.getResources().getConfiguration());
        largeCfg.fontScale = 2.0f;
        Context largeCtx = base.createConfigurationContext(largeCfg);
        largeCtx.setTheme(R.style.AppTheme);
        ControllerStudioCardView large = new ControllerStudioCardView(largeCtx);
        large.measure(widthSpec, unspec);

        assertTrue("2.0x font scale should grow Controller Studio height",
                large.getMeasuredHeight() > normal.getMeasuredHeight());
    }
}
