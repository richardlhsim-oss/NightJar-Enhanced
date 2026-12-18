/**
 * Unit tests for Nightjar #308 (Android Steam haptics routing: Controller, This device, or Both):
 * verifies Rust JNI vs pure-Java decoder parity, physical SC26 passthrough and suppression under
 * "device", non-SC26 controller synthesis (USB pad + companion sink) with independent deadlines,
 * touch-only OSC Steam Controls LRA playback (including API 33 composition primitives and
 * Audio-to-haptics priority yielding), and clean stop on focus pause and stream teardown.
 */
package com.limelight.binding.input;

import android.app.Activity;
import android.app.Application;
import android.content.Context;
import android.os.VibrationEffect;
import android.os.Vibrator;

import com.limelight.binding.input.driver.AbstractController;
import com.limelight.binding.input.haptics.SteamHapticsDecoder;
import com.limelight.binding.input.haptics.UsbRumbleSink;
import com.limelight.nvstream.NvConnection;
import com.limelight.nvstream.StreamConfiguration;
import com.limelight.nvstream.http.ComputerDetails;
import com.limelight.nvstream.jni.MoonBridge;
import com.limelight.nvstream.jni.NightjarInputJni;
import com.limelight.nvstream.jni.NightjarJni;
import com.limelight.preferences.PreferenceConfiguration;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.Shadows;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowVibrator;
import org.robolectric.util.ReflectionHelpers;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, application = Application.class,
        shadows = com.limelight.PcViewLifecycleTest.NoNativeMoonBridge.class,
        instrumentedPackages = "com.limelight.nvstream.jni")
public class SteamHapticsRoutingTest {

    /** 10-byte 0x80 rumble report with left=0x4000, right=0x8000. */
    private static final byte[] REPORT_0X80_RUMBLE = new byte[] {
            (byte) 0x80, 0, (byte) 0xFF, (byte) 0xFF, 0x00, 0x40, 0, 0x00, (byte) 0x80, 0
    };
    private static final byte[] REPORT_0X80_ZERO = new byte[] {
            (byte) 0x80, 0, 0, 0, 0, 0, 0, 0, 0, 0
    };
    /** 8-byte 0x81 400 us UI pulse on left pad (side=1). */
    private static final byte[] REPORT_0X81_SHORT_LEFT = new byte[] {
            (byte) 0x81, 1, (byte) 0x90, 0x01, 0, 0, 1, 0
    };
    /** 8-byte 0x81 400 ms train at 25% duty cycle on right pad (side=0). */
    private static final byte[] REPORT_0X81_LONG_RIGHT = new byte[] {
            (byte) 0x81, 0, (byte) 0xE8, 0x03, (byte) 0xB8, 0x0B, 100, 0
    };
    /** 4-byte 0x82 tick (-3 dB) on left pad (side=0). */
    private static final byte[] REPORT_0X82_TICK_LEFT = new byte[] {
            (byte) 0x82, 0, 0x01, (byte) 0xFD
    };
    /** 4-byte 0x82 click (-14 dB) on right pad (side=1). */
    private static final byte[] REPORT_0X82_CLICK_RIGHT = new byte[] {
            (byte) 0x82, 1, 0x02, (byte) 0xF2
    };
    /** 4-byte 0x82 continuous rumble (cmd=4, +0 dB) on right pad (side=1). */
    private static final byte[] REPORT_0X82_RUMBLE_RIGHT = new byte[] {
            (byte) 0x82, 1, 0x04, 0x00
    };
    /** 4-byte 0x82 stop (cmd=0) on both pads (side=2). */
    private static final byte[] REPORT_0X82_STOP_BOTH = new byte[] {
            (byte) 0x82, 2, 0x00, 0x00
    };

    private static NvConnection fakeConnection() {
        return new NvConnection(null,
                new ComputerDetails.AddressTuple("127.0.0.1", 47989), 47984, "test",
                new StreamConfiguration.Builder().build(), null, null);
    }

    private static ControllerHandler.UsbDeviceContext attachUsbPad(
            ControllerHandler handler, AbstractController pad, short slot) {
        ControllerHandler.UsbDeviceContext ctx = handler.new UsbDeviceContext();
        ctx.device = pad;
        ctx.assignedControllerNumber = true;
        ctx.controllerNumber = slot;
        handler.usbDeviceContexts.put(pad.getControllerId(), ctx);
        return ctx;
    }

    private static class FakeSc26Pad extends AbstractController {
        final List<byte[]> steamReports = new ArrayList<>();
        final List<String> rumbleCalls = new ArrayList<>();

        FakeSc26Pad(int id) {
            super(id, null, 0x28DE, 0x1302);
            type = MoonBridge.LI_CTYPE_STEAM;
            capabilities = (short) (MoonBridge.LI_CCAP_RUMBLE | SteamControls.LI_CCAP_STEAM_HAPTIC);
        }

        @Override public boolean supportsNativeSteamHaptic() { return true; }
        @Override public void steamHaptic(byte[] report) { steamReports.add(report.clone()); }
        @Override public void rumble(short low, short high) { rumbleCalls.add((low & 0xFFFF) + ":" + (high & 0xFFFF)); }
        @Override public void rumbleTriggers(short left, short right) {}
        @Override public boolean start() { return true; }
        @Override public void stop() {}
    }

    private static class FakeNonSc26UsbPad extends AbstractController {
        final List<byte[]> steamReports = new ArrayList<>();
        final List<int[]> rumbleCalls = new ArrayList<>();

        FakeNonSc26UsbPad(int id) {
            super(id, null, 0x045E, 0x02EA);
            type = MoonBridge.LI_CTYPE_XBOX;
            capabilities = MoonBridge.LI_CCAP_RUMBLE;
        }

        @Override public void steamHaptic(byte[] report) { steamReports.add(report.clone()); }
        @Override public void rumble(short low, short high) {
            rumbleCalls.add(new int[] {low & 0xFFFF, high & 0xFFFF});
        }
        @Override public void rumbleTriggers(short left, short right) {}
        @Override public boolean start() { return true; }
        @Override public void stop() {}

        int[] lastRumble() { return rumbleCalls.get(rumbleCalls.size() - 1); }
    }

    @Test
    public void decoderFallbackMatchesRustJniAcrossAllReportTypesAndShortInputs() {
        byte[][] reports = new byte[][] {
                REPORT_0X80_RUMBLE,
                REPORT_0X80_ZERO,
                REPORT_0X81_SHORT_LEFT,
                REPORT_0X81_LONG_RIGHT,
                new byte[] {(byte) 0x81, 2, 0x10, 0x00, 0x10, 0x00, 0, 0},
                new byte[] {(byte) 0x81, 3, 0x10, 0x00, 0x10, 0x00, 1, 0},
                REPORT_0X82_TICK_LEFT,
                REPORT_0X82_CLICK_RIGHT,
                REPORT_0X82_RUMBLE_RIGHT,
                new byte[] {(byte) 0x82, 2, 0x03, 0x06},
                new byte[] {(byte) 0x82, 2, 0x05, (byte) 0xF4},
                new byte[] {(byte) 0x82, 0, 0x01, (byte) 0x80},
                REPORT_0X82_STOP_BOTH,
                new byte[] {(byte) 0x82, 2, 0x06, 0x00},
                new byte[] {(byte) 0x83, 2, 1, 2, 3, 4, 5, 6},
                new byte[] {(byte) 0x80, 0, 0, 0},
                new byte[0],
        };
        int[] jniOut = new int[SteamHapticsDecoder.OUT_LEN];
        int[] javaOut = new int[SteamHapticsDecoder.OUT_LEN];
        assertTrue("nightjar_core JNI should be available in unit test JVM", NightjarJni.isAvailable());
        for (byte[] report : reports) {
            Arrays.fill(jniOut, -1);
            Arrays.fill(javaOut, -1);
            int jniKind = NightjarInputJni.decodeSteamHaptic(report, jniOut);
            int javaKind = SteamHapticsDecoder.decodeFallback(report, javaOut);
            assertEquals("kind mismatch for " + Arrays.toString(report), jniKind, javaKind);
            assertArrayEquals("decoded fields mismatch for " + Arrays.toString(report), jniOut, javaOut);
        }
        // Guard against null report and short output buffer.
        assertEquals(SteamHapticsDecoder.KIND_IGNORE, NightjarInputJni.decodeSteamHaptic(null, new int[SteamHapticsDecoder.OUT_LEN]));
        assertEquals(SteamHapticsDecoder.KIND_IGNORE, NightjarInputJni.decodeSteamHaptic(REPORT_0X82_TICK_LEFT, new int[2]));
        assertEquals(SteamHapticsDecoder.KIND_IGNORE, NightjarInputJni.decodeSteamHaptic(REPORT_0X82_TICK_LEFT, null));
    }

    @Test
    public void physicalSc26RoutesVerbatimOnControllerSkipsHardwareOnDeviceAndPlaysBothOnBoth() {
        for (String target : new String[] {
                PreferenceConfiguration.STEAM_HAPTICS_TARGET_CONTROLLER,
                PreferenceConfiguration.STEAM_HAPTICS_TARGET_DEVICE,
                PreferenceConfiguration.STEAM_HAPTICS_TARGET_BOTH
        }) {
            try (ActivityController<Activity> activity = Robolectric.buildActivity(Activity.class).create()) {
                Vibrator vibrator = (Vibrator) activity.get().getSystemService(Context.VIBRATOR_SERVICE);
                ShadowVibrator shadowVib = Shadows.shadowOf(vibrator);
                shadowVib.setHasVibrator(true);
                shadowVib.setHasAmplitudeControl(true);

                PreferenceConfiguration prefs = new PreferenceConfiguration();
                prefs.steamHapticsTarget = target;
                ControllerHandler handler = new ControllerHandler(activity.get(), fakeConnection(), null, prefs);
                FakeSc26Pad sc26 = new FakeSc26Pad(10);
                attachUsbPad(handler, sc26, (short) 0);
                try {
                    handler.rumble.handleSteamHaptic((short) 0, REPORT_0X82_CLICK_RIGHT, 1000L);

                    boolean expectController = !PreferenceConfiguration.STEAM_HAPTICS_TARGET_DEVICE.equals(target);
                    boolean expectDevice = !PreferenceConfiguration.STEAM_HAPTICS_TARGET_CONTROLLER.equals(target);

                    assertEquals("SC26 native count for target=" + target,
                            expectController ? 1 : 0, sc26.steamReports.size());
                    if (expectController) {
                        assertArrayEquals(REPORT_0X82_CLICK_RIGHT, sc26.steamReports.get(0));
                    }
                    assertTrue("SC26 must never receive synthesized rumble() calls", sc26.rumbleCalls.isEmpty());
                    assertEquals("device vibrator active for target=" + target, expectDevice, shadowVib.isVibrating());
                    assertEquals("Audio-to-haptics device priority for target=" + target,
                            expectDevice, handler.rumble.priority.isDeviceVibratorBlockedByHost(1005L));
                } finally {
                    handler.destroy();
                }
            }
        }
    }

    @Test
    public void nonSc26ControllerSynthesizesIndependentMotorHoldsYieldsAudioHapticsAndRespectsTargets() {
        for (String target : new String[] {
                PreferenceConfiguration.STEAM_HAPTICS_TARGET_CONTROLLER,
                PreferenceConfiguration.STEAM_HAPTICS_TARGET_DEVICE,
                PreferenceConfiguration.STEAM_HAPTICS_TARGET_BOTH
        }) {
            try (ActivityController<Activity> activity = Robolectric.buildActivity(Activity.class).create()) {
                Vibrator vibrator = (Vibrator) activity.get().getSystemService(Context.VIBRATOR_SERVICE);
                ShadowVibrator shadowVib = Shadows.shadowOf(vibrator);
                shadowVib.setHasVibrator(true);
                shadowVib.setHasAmplitudeControl(true);

                PreferenceConfiguration prefs = new PreferenceConfiguration();
                prefs.steamHapticsTarget = target;
                ControllerHandler handler = new ControllerHandler(activity.get(), fakeConnection(), null, prefs);
                FakeNonSc26UsbPad xbox = new FakeNonSc26UsbPad(20);
                attachUsbPad(handler, xbox, (short) 0);
                try {
                    // Left pad tick (-3 dB, 150 ms hold) + right pad continuous rumble (0 dB, 10 s hold).
                    handler.rumble.handleSteamHaptic((short) 0, REPORT_0X82_TICK_LEFT, 1000L);
                    handler.rumble.handleSteamHaptic((short) 0, REPORT_0X82_RUMBLE_RIGHT, 1000L);

                    boolean expectController = !PreferenceConfiguration.STEAM_HAPTICS_TARGET_DEVICE.equals(target);
                    boolean expectDevice = !PreferenceConfiguration.STEAM_HAPTICS_TARGET_CONTROLLER.equals(target);

                    assertTrue("non-SC26 pad must not receive raw steamHaptic()", xbox.steamReports.isEmpty());
                    assertEquals("device vibrator for target=" + target, expectDevice, shadowVib.isVibrating());

                    if (expectController) {
                        assertArrayEquals(new int[] {46395, 0xFFFF}, xbox.lastRumble());
                        // Audio-to-haptics yields while synthesized Steam haptics are active.
                        handler.rumble.submitAudioHapticsRumble((short) 0x1111, (short) 0x2222, 1010L);
                        assertArrayEquals(new int[] {46395, 0xFFFF}, xbox.lastRumble());

                        // After 150 ms, left tick expires while right continuous rumble stays active.
                        handler.rumble.expireSteamHaptics(1150L);
                        assertArrayEquals(new int[] {0, 0xFFFF}, xbox.lastRumble());

                        // After 10 s, right continuous rumble auto-stops.
                        handler.rumble.expireSteamHaptics(11_000L);
                        assertArrayEquals(new int[] {0, 0}, xbox.lastRumble());
                    } else {
                        assertTrue("target=device must not drive controller motors", xbox.rumbleCalls.isEmpty());
                        // Continuous device vibration cancels cleanly at 10 s deadline.
                        handler.rumble.expireSteamHaptics(11_000L);
                        assertFalse("device continuous Steam haptic must stop on deadline", shadowVib.isVibrating());
                    }
                } finally {
                    handler.destroy();
                }
            }
        }
    }

    @Test
    public void companionRumbleSinkReceivesSynthesizedSteamHapticsAndStopsOnZeroReport() {
        try (ActivityController<Activity> activity = Robolectric.buildActivity(Activity.class).create()) {
            PreferenceConfiguration prefs = new PreferenceConfiguration();
            prefs.steamHapticsTarget = PreferenceConfiguration.STEAM_HAPTICS_TARGET_CONTROLLER;
            ControllerHandler handler = new ControllerHandler(activity.get(), fakeConnection(), null, prefs);
            List<String> sinkCalls = new ArrayList<>();
            UsbRumbleSink companion = new UsbRumbleSink() {
                @Override public void rumble(short low, short high) {
                    sinkCalls.add((low & 0xFFFF) + ":" + (high & 0xFFFF));
                }
                @Override public void stop() {
                    sinkCalls.add("stop");
                }
            };
            handler.registerCompanionRumbleSink((short) 0, companion);
            try {
                handler.rumble.handleSteamHaptic((short) 0, REPORT_0X80_RUMBLE, 2000L);
                assertEquals(Collections.singletonList((0x4000) + ":" + (0x8000)), sinkCalls);

                handler.rumble.handleSteamHaptic((short) 0, REPORT_0X80_ZERO, 2050L);
                assertEquals("0:0", sinkCalls.get(sinkCalls.size() - 1));
            } finally {
                handler.destroy();
            }
        }
    }

    @Test
    public void touchOnlyOscSteamControlsRoutesOnlyToDeviceOrBothAndYieldsAudioHaptics() {
        for (String target : new String[] {
                PreferenceConfiguration.STEAM_HAPTICS_TARGET_CONTROLLER,
                PreferenceConfiguration.STEAM_HAPTICS_TARGET_DEVICE,
                PreferenceConfiguration.STEAM_HAPTICS_TARGET_BOTH
        }) {
            try (ActivityController<Activity> activity = Robolectric.buildActivity(Activity.class).create()) {
                Vibrator vibrator = (Vibrator) activity.get().getSystemService(Context.VIBRATOR_SERVICE);
                ShadowVibrator shadowVib = Shadows.shadowOf(vibrator);
                shadowVib.setHasVibrator(true);
                shadowVib.setHasAmplitudeControl(true);

                PreferenceConfiguration prefs = new PreferenceConfiguration();
                prefs.onscreenController = true;
                prefs.oscSteamControls = true;
                prefs.steamHapticsTarget = target;
                ControllerHandler handler = new ControllerHandler(activity.get(), fakeConnection(), null, prefs);
                try {
                    boolean expectDevice = !PreferenceConfiguration.STEAM_HAPTICS_TARGET_CONTROLLER.equals(target);

                    // Crisp 0x81 short UI pulse on touch-only OSC.
                    handler.rumble.handleSteamHaptic((short) 0, REPORT_0X81_SHORT_LEFT, 5000L);
                    assertEquals("short pulse on target=" + target, expectDevice, shadowVib.isVibrating());
                    assertEquals(expectDevice, handler.rumble.priority.isDeviceVibratorBlockedByHost(5005L));
                    if (expectDevice) {
                        assertEquals(SteamHapticsDecoder.DEVICE_MIN_PULSE_MS, shadowVib.getMilliseconds());
                    }

                    // Continuous 0x80 rumble stops on explicit 0x82 stop report.
                    handler.rumble.handleSteamHaptic((short) 0, REPORT_0X80_RUMBLE, 5100L);
                    assertEquals(expectDevice, shadowVib.isVibrating());
                    handler.rumble.handleSteamHaptic((short) 0, REPORT_0X82_STOP_BOTH, 5150L);
                    assertFalse("explicit stop must silence device vibrator", shadowVib.isVibrating());
                } finally {
                    handler.destroy();
                }
            }
        }
    }

    @Test
    @Config(sdk = 33)
    public void api33UsesCompositionPrimitivesForTicksAndClicksWhenSupported() {
        try (ActivityController<Activity> activity = Robolectric.buildActivity(Activity.class).create()) {
            PreferenceConfiguration prefs = new PreferenceConfiguration();
            prefs.steamHapticsTarget = PreferenceConfiguration.STEAM_HAPTICS_TARGET_DEVICE;
            ControllerHandler handler = new ControllerHandler(activity.get(), fakeConnection(), null, prefs);
            ShadowVibrator shadowVib = Shadows.shadowOf(handler.deviceVibrator);
            shadowVib.setHasVibrator(true);
            shadowVib.setHasAmplitudeControl(true);
            shadowVib.setSupportedPrimitives(Arrays.asList(
                    VibrationEffect.Composition.PRIMITIVE_LOW_TICK,
                    VibrationEffect.Composition.PRIMITIVE_CLICK));
            try {
                handler.rumble.handleSteamHaptic((short) 0, REPORT_0X82_TICK_LEFT, 1000L);
                List<ShadowVibrator.PrimitiveEffect> tickPrimitives = shadowVib.getPrimitiveSegmentsInPrimitiveEffects();
                assertEquals("API 33 supported tick should use composition primitive", 1, tickPrimitives.size());
                assertEquals(VibrationEffect.Composition.PRIMITIVE_LOW_TICK, tickPrimitives.get(0).id);

                handler.rumble.handleSteamHaptic((short) 0, REPORT_0X82_CLICK_RIGHT, 1020L);
                List<ShadowVibrator.PrimitiveEffect> clickPrimitives = shadowVib.getPrimitiveSegmentsInPrimitiveEffects();
                assertEquals("API 33 supported click should use composition primitive", 1, clickPrimitives.size());
                assertEquals(VibrationEffect.Composition.PRIMITIVE_CLICK, clickPrimitives.get(0).id);
            } finally {
                handler.destroy();
            }
        }
    }

    @Test
    public void pauseRumbleAndStopCleanlyCancelTimersMotorsAndDeviceVibration() {
        try (ActivityController<Activity> activity = Robolectric.buildActivity(Activity.class).create()) {
            Vibrator vibrator = (Vibrator) activity.get().getSystemService(Context.VIBRATOR_SERVICE);
            ShadowVibrator shadowVib = Shadows.shadowOf(vibrator);
            shadowVib.setHasVibrator(true);
            shadowVib.setHasAmplitudeControl(true);

            PreferenceConfiguration prefs = new PreferenceConfiguration();
            prefs.steamHapticsTarget = PreferenceConfiguration.STEAM_HAPTICS_TARGET_BOTH;
            ControllerHandler handler = new ControllerHandler(activity.get(), fakeConnection(), null, prefs);
            FakeNonSc26UsbPad nonSc26 = new FakeNonSc26UsbPad(30);
            FakeSc26Pad sc26 = new FakeSc26Pad(31);
            attachUsbPad(handler, nonSc26, (short) 0);
            attachUsbPad(handler, sc26, (short) 1);
            try {
                handler.rumble.handleSteamHaptic((short) 0, REPORT_0X82_RUMBLE_RIGHT, 3000L);
                handler.rumble.handleSteamHaptic((short) 1, REPORT_0X82_RUMBLE_RIGHT, 3000L);
                assertArrayEquals(new int[] {0, 0xFFFF}, nonSc26.lastRumble());
                assertEquals(1, sc26.steamReports.size());
                assertTrue(shadowVib.isVibrating());

                // Focus loss stops non-SC26 synthesized rumble, sends off to active SC26, and cancels device vibrator.
                ReflectionHelpers.callInstanceMethod(handler, "pauseRumble",
                        ReflectionHelpers.ClassParameter.from(boolean.class, true));
                assertArrayEquals("pauseRumble must zero non-SC26 motors", new int[] {0, 0}, nonSc26.lastRumble());
                assertEquals("pauseRumble must stop active native SC26", 2, sc26.steamReports.size());
                assertArrayEquals(REPORT_0X82_STOP_BOTH, sc26.steamReports.get(1));
                assertFalse("pauseRumble must cancel device vibrator", shadowVib.isVibrating());

                // Reports arriving while paused are ignored.
                int callsBefore = nonSc26.rumbleCalls.size();
                handler.rumble.handleSteamHaptic((short) 0, REPORT_0X80_RUMBLE, 3050L);
                assertEquals(callsBefore, nonSc26.rumbleCalls.size());
                assertFalse(shadowVib.isVibrating());

                // Resume, start continuous vibration again, then stop() cancels everything cleanly.
                ReflectionHelpers.callInstanceMethod(handler, "pauseRumble",
                        ReflectionHelpers.ClassParameter.from(boolean.class, false));
                handler.rumble.handleSteamHaptic((short) 0, REPORT_0X80_RUMBLE, 3100L);
                assertTrue(shadowVib.isVibrating());
                handler.stop();
                assertFalse("stop() must cancel active Steam device vibration", shadowVib.isVibrating());

                int callsAfterStop = nonSc26.rumbleCalls.size();
                handler.handleSteamHaptic((short) 0, REPORT_0X80_RUMBLE);
                assertEquals(callsAfterStop, nonSc26.rumbleCalls.size());
                assertFalse(shadowVib.isVibrating());
            } finally {
                handler.destroy();
            }
        }
    }
}
