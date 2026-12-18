/**
 * Robolectric regression tests verifying USB-driver gamepad button forwarding (D-pad, A, Start,
 * B/Back) with edge detection in {@link StickCalibrationActivity}.
 */
package com.limelight.preferences;

import android.app.Application;
import android.os.Looper;

import com.limelight.binding.input.GamepadStickCalibration;
import com.limelight.binding.input.driver.AbstractController;
import com.limelight.nvstream.input.ControllerPacket;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
public class StickCalibrationActivityTest {

    private static final class FakeUsbPad extends AbstractController {
        FakeUsbPad(int id) {
            super(id, null, 0x054c, 0x0ce6);
        }

        @Override public boolean start() { return true; }
        @Override public void stop() { }
        @Override public void rumble(short low, short high) { }
        @Override public void rumbleTriggers(short left, short right) { }
    }

    @Test
    public void usbGamepadButtonsAdvanceSaveAndCloseWithoutHeldButtonSpam() {
        FakeUsbPad pad = new FakeUsbPad(7);
        try (ActivityController<StickCalibrationActivity> controller =
                     Robolectric.buildActivity(StickCalibrationActivity.class).setup()) {
            StickCalibrationActivity activity = controller.get();
            activity.deviceAdded(pad);
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals(0, activity.currentStepForTest());

            // Send stick samples + A button down -> advances to range step.
            activity.reportControllerState(7, ControllerPacket.A_FLAG, 0.04f, -0.02f, 0f, 0f, 0f, 0f);
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals("A button should advance from center step to range step",
                    1, activity.currentStepForTest());

            // Repeated reports while A stays held must NOT double-trigger save immediately.
            activity.reportControllerState(7, ControllerPacket.A_FLAG, 0.90f, -0.88f, 0f, 0f, 0f, 0f);
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals("Holding A across reports must not spam primary action",
                    1, activity.currentStepForTest());

            // Release A and sweep range samples, then press Start (PLAY_FLAG) to save.
            activity.reportControllerState(7, 0, -0.92f, 0.90f, 0f, 0f, 0f, 0f);
            activity.reportControllerState(7, ControllerPacket.PLAY_FLAG, 0.92f, -0.90f, 0f, 0f, 0f, 0f);
            shadowOf(Looper.getMainLooper()).idle();
            assertEquals("Start button should save and return to center step",
                    0, activity.currentStepForTest());
            GamepadStickCalibration saved = GamepadStickCalibration.load(
                    RuntimeEnvironment.getApplication(), 0x054c, 0x0ce6, null, null);
            assertTrue("USB controller stick calibration should be persisted", saved.isCalibrated());

            // Release Start, press B from center step -> closes activity.
            activity.reportControllerState(7, 0, 0f, 0f, 0f, 0f, 0f, 0f);
            activity.reportControllerState(7, ControllerPacket.B_FLAG, 0f, 0f, 0f, 0f, 0f, 0f);
            shadowOf(Looper.getMainLooper()).idle();
            assertTrue("B button on first step should finish calibration wizard", activity.isFinishing());
        } finally {
            GamepadStickCalibration.clear(RuntimeEnvironment.getApplication(), 0x054c, 0x0ce6, null, null);
        }
    }
}
