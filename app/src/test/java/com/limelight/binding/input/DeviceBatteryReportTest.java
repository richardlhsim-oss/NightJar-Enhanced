/**
 * Unit tests for Android host device battery reporting fallback (#239): verifying sticky
 * ACTION_BATTERY_CHANGED parsing, battery-less device (Android TV) rejection, and clamping.
 */
package com.limelight.binding.input;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

import android.app.Application;
import android.content.Intent;
import android.os.BatteryManager;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 33, application = Application.class)
public class DeviceBatteryReportTest {

    @Test
    public void readsPresentDeviceBatteryLevelAndStatus() {
        Application app = RuntimeEnvironment.getApplication();
        Intent sticky = new Intent(Intent.ACTION_BATTERY_CHANGED);
        sticky.putExtra(BatteryManager.EXTRA_PRESENT, true);
        sticky.putExtra(BatteryManager.EXTRA_LEVEL, 73);
        sticky.putExtra(BatteryManager.EXTRA_SCALE, 100);
        sticky.putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_CHARGING);
        app.sendStickyBroadcast(sticky);

        ControllerHandler.BatteryReading reading = ControllerContextLifecycle.readDeviceBattery(app);
        assertNotNull(reading);
        assertEquals(BatteryManager.BATTERY_STATUS_CHARGING, reading.status);
        assertEquals(0.73f, reading.capacity, 0.001f);
    }

    @Test
    public void returnsNullWhenDeviceHasNoBatterySuchAsAndroidTv() {
        Application app = RuntimeEnvironment.getApplication();
        Intent sticky = new Intent(Intent.ACTION_BATTERY_CHANGED);
        sticky.putExtra(BatteryManager.EXTRA_PRESENT, false);
        sticky.putExtra(BatteryManager.EXTRA_LEVEL, 100);
        sticky.putExtra(BatteryManager.EXTRA_SCALE, 100);
        sticky.putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_UNKNOWN);
        app.sendStickyBroadcast(sticky);

        assertNull(ControllerContextLifecycle.readDeviceBattery(app));
    }

    @Test
    public void returnsNullWhenBatteryScaleIsInvalid() {
        Application app = RuntimeEnvironment.getApplication();
        Intent sticky = new Intent(Intent.ACTION_BATTERY_CHANGED);
        sticky.putExtra(BatteryManager.EXTRA_PRESENT, true);
        sticky.putExtra(BatteryManager.EXTRA_LEVEL, 50);
        sticky.putExtra(BatteryManager.EXTRA_SCALE, 0);
        app.sendStickyBroadcast(sticky);

        assertNull(ControllerContextLifecycle.readDeviceBattery(app));
    }
}
