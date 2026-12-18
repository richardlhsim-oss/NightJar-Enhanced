/**
 * Unit tests for {@link GamepadStickCalibration}: identity fast-path, rest-center re-centering,
 * asymmetric full-circle outer range normalization, bad-input safety clamping, wizard sampler,
 * and per-controller persistence.
 */
package com.limelight.binding.input;

import android.app.Application;
import android.content.Context;

import org.junit.After;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/** Robolectric unit tests for hardware analog stick calibration math and storage. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, application = Application.class,
        shadows = com.limelight.PcViewLifecycleTest.NoNativeMoonBridge.class,
        instrumentedPackages = "com.limelight.nvstream.jni")
public class GamepadStickCalibrationTest {

    private Context context() {
        return RuntimeEnvironment.getApplication();
    }

    @After
    public void tearDown() {
        context().getSharedPreferences("gamepad_stick_calibration", Context.MODE_PRIVATE).edit().clear().commit();
    }

    @Test
    public void identityCalibrationPassesRawValuesThroughUntouched() {
        GamepadStickCalibration id = GamepadStickCalibration.IDENTITY;
        assertFalse(id.isCalibrated());
        assertEquals(0f, id.normalizeLeftX(0f), 1e-6f);
        assertEquals(0.42f, id.normalizeLeftX(0.42f), 1e-6f);
        assertEquals(-0.75f, id.normalizeRightY(-0.75f), 1e-6f);
        assertEquals(1f, id.normalizeLeftX(1.5f), 1e-6f);
        assertEquals(-1f, id.normalizeLeftY(-1.5f), 1e-6f);
        assertEquals(0f, id.normalizeRightX(Float.NaN), 1e-6f);
    }

    @Test
    public void recenterAndAsymmetricOuterRangeNormalizeCleanlyToUnitRange() {
        // Drifting stick resting at +0.08, physically reaching only -0.82 on negative rim and +0.88 on positive rim.
        GamepadStickCalibration.Axis axis = new GamepadStickCalibration.Axis(0.08f, -0.82f, 0.88f);
        assertFalse(axis.isIdentity());
        assertEquals(0f, axis.normalize(0.08f), 1e-5f);
        assertEquals(1f, axis.normalize(0.88f), 1e-5f);
        assertEquals(-1f, axis.normalize(-0.82f), 1e-5f);
        assertEquals(0.5f, axis.normalize(0.48f), 1e-5f);
        assertEquals(-0.5f, axis.normalize(-0.37f), 1e-5f);
        // Deflections past measured rim clamp cleanly to [-1, 1]
        assertEquals(1f, axis.normalize(1.0f), 1e-5f);
        assertEquals(-1f, axis.normalize(-1.0f), 1e-5f);
    }

    @Test
    public void safetyBoundsPreventInvalidCenterOrTinySpanExplosion() {
        GamepadStickCalibration.Axis extreme = new GamepadStickCalibration.Axis(0.95f, 0.90f, 0.96f);
        assertEquals(GamepadStickCalibration.MAX_CENTER_ABS, extreme.center, 1e-5f);
        assertTrue(extreme.center - extreme.min >= GamepadStickCalibration.MIN_HALF_SPAN - 1e-5f);
        assertTrue(extreme.max - extreme.center >= GamepadStickCalibration.MIN_HALF_SPAN - 1e-5f);
        assertTrue(Float.isFinite(extreme.normalize(0.5f)));
    }

    @Test
    public void samplerAveragesRestCenterAndTracksFullCircleSweep() {
        GamepadStickCalibration.Sampler sampler = new GamepadStickCalibration.Sampler();
        // Step 1: noisy rest readings around LS (0.10, -0.06), RS (0.00, 0.00)
        sampler.addCenterSample(0.09f, -0.05f, 0.0f, 0.0f);
        sampler.addCenterSample(0.11f, -0.07f, 0.0f, 0.0f);
        sampler.commitCenter(0f, 0f, 0f, 0f);
        assertTrue(sampler.isCenterCaptured());
        assertEquals(0.10f, sampler.centerLx(), 1e-4f);
        assertEquals(-0.06f, sampler.centerLy(), 1e-4f);

        // Step 2: sweep Left Stick full circle [-0.85..+0.90] x [-0.90..+0.84], leave Right Stick untouched
        sampler.addRangeSample(-0.85f, -0.90f, 0f, 0f);
        sampler.addRangeSample(0.90f, 0.84f, 0f, 0f);

        GamepadStickCalibration cal = sampler.build();
        assertTrue(cal.isCalibrated());
        assertEquals(0f, cal.normalizeLeftX(0.10f), 1e-4f);
        assertEquals(1f, cal.normalizeLeftX(0.90f), 1e-4f);
        assertEquals(-1f, cal.normalizeLeftX(-0.85f), 1e-4f);
        assertEquals(0f, cal.normalizeLeftY(-0.06f), 1e-4f);
        assertEquals(1f, cal.normalizeLeftY(0.84f), 1e-4f);
        assertEquals(-1f, cal.normalizeLeftY(-0.90f), 1e-4f);
        // Untouched right stick keeps full [-1, 1] outer range
        assertTrue(cal.rightX.isIdentity());
        assertTrue(cal.rightY.isIdentity());
    }

    @Test
    public void wakeUpMotionBeforeCaptureDoesNotPoisonSettledRestCenter() {
        GamepadStickCalibration.Sampler sampler = new GamepadStickCalibration.Sampler();
        // User nudges stick hard to wake the controller during Step 1, then lets go to rest at (+0.05, -0.04)
        sampler.addCenterSample(0.92f, -0.80f, 0f, 0f);
        sampler.addCenterSample(0.45f, -0.35f, 0f, 0f);
        sampler.addCenterSample(0.18f, -0.14f, 0f, 0f);
        sampler.addCenterSample(0.05f, -0.04f, 0f, 0f);
        sampler.addCenterSample(0.06f, -0.04f, 0f, 0f);
        sampler.addCenterSample(0.04f, -0.04f, 0f, 0f);

        sampler.commitCenter(0f, 0f, 0f, 0f);
        assertEquals(0.05f, sampler.centerLx(), 0.005f);
        assertEquals(-0.04f, sampler.centerLy(), 0.005f);
    }

    @Test
    public void persistenceIsolatesPerDescriptorUnitsAndSupportsModelKeyForUsb() {
        GamepadStickCalibration cal = new GamepadStickCalibration(
                new GamepadStickCalibration.Axis(0.06f, -0.88f, 0.92f),
                new GamepadStickCalibration.Axis(-0.04f, -0.90f, 0.86f),
                GamepadStickCalibration.Axis.IDENTITY,
                GamepadStickCalibration.Axis.IDENTITY);

        cal.save(context(), 0x054c, 0x0ce6, "DualSense Wireless Controller", "desc-a");

        GamepadStickCalibration exact = GamepadStickCalibration.load(
                context(), 0x054c, 0x0ce6, "DualSense Wireless Controller", "desc-a");
        assertTrue(exact.isCalibrated());
        assertEquals(0.06f, exact.leftX.center, 1e-4f);
        assertEquals(-0.88f, exact.leftX.min, 1e-4f);
        assertEquals(0.92f, exact.leftX.max, 1e-4f);

        // Second physical unit of the same model ("desc-b") must NOT inherit unit A's drift offset
        GamepadStickCalibration otherUnit = GamepadStickCalibration.load(
                context(), 0x054c, 0x0ce6, "DualSense Wireless Controller", "desc-b");
        assertFalse(otherUnit.isCalibrated());

        // Descriptor-less USB driver calibration saves and loads via model key cleanly
        cal.save(context(), 0x054c, 0x0ce6, null, null);
        GamepadStickCalibration usbLoaded = GamepadStickCalibration.load(
                context(), 0x054c, 0x0ce6, null, null);
        assertTrue(usbLoaded.isCalibrated());
        assertEquals(-0.04f, usbLoaded.leftY.center, 1e-4f);

        GamepadStickCalibration.clear(context(), 0x054c, 0x0ce6, "DualSense Wireless Controller", "desc-a");
        GamepadStickCalibration.clear(context(), 0x054c, 0x0ce6, null, null);
        assertFalse(GamepadStickCalibration.load(
                context(), 0x054c, 0x0ce6, "DualSense Wireless Controller", "desc-a").isCalibrated());
        assertFalse(GamepadStickCalibration.load(
                context(), 0x054c, 0x0ce6, null, null).isCalibrated());
    }
}
