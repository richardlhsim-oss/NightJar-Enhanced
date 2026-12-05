/**
 * Robolectric test verifying that AddComputerManually suppresses auto-opening the soft keyboard on Android TV
 * so the floating IME does not obscure the QR button and hint on launch (A-7).
 */
package com.limelight.preferences;

import static org.junit.Assert.assertTrue;

import android.app.Application;
import android.view.WindowManager;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class, qualifiers = "w960dp-h540dp-land-television-xhdpi")
public class AddComputerManuallyTvImeTest {
    @Test
    public void televisionSuppressesSoftKeyboardOnLaunch() {
        try (ActivityController<AddComputerManually> controller = Robolectric.buildActivity(AddComputerManually.class).create()) {
            AddComputerManually screen = controller.get();
            int mode = screen.getWindow().getAttributes().softInputMode;
            int state = mode & WindowManager.LayoutParams.SOFT_INPUT_MASK_STATE;
            assertTrue("TV launch keeps IME hidden until the input is clicked (state=" + state + ")",
                    state == WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN
                            || state == WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN);
        }
    }
}
