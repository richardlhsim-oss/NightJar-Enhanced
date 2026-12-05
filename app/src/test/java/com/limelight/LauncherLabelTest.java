package com.limelight;

import android.app.Application;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

/**
 * Verifies the merged Android manifest exposes Nightjar's launcher label rather than falling back
 * to the {@link PcView} component class name ({@code com.limelight.PcView}).
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class,
        shadows = PcViewLifecycleTest.NoNativeMoonBridge.class,
        instrumentedPackages = "com.limelight.nvstream.jni")
public class LauncherLabelTest {
    @Test
    public void applicationAndLauncherActivityResolveToAppLabelNotClassName() throws Exception {
        Context context = RuntimeEnvironment.getApplication();
        PackageManager pm = context.getPackageManager();
        String expectedLabel = context.getString(R.string.app_label);

        assertEquals("NightJar Enhanced", context.getString(R.string.app_name));
        assertTrue("app_label should start with NightJar Enhanced, got: " + expectedLabel,
                expectedLabel.startsWith("NightJar Enhanced"));

        ApplicationInfo appInfo = pm.getApplicationInfo(context.getPackageName(), 0);
        assertEquals("Application label must resolve to @string/app_label",
                expectedLabel, appInfo.loadLabel(pm).toString());

        Intent launcher = new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER)
                .setPackage(context.getPackageName())
                .setClass(context, PcView.class);
        ResolveInfo resolved = pm.resolveActivity(launcher, 0);
        assertNotNull("PcView must resolve as the MAIN/LAUNCHER activity", resolved);
        String launcherLabel = resolved.loadLabel(pm).toString();
        assertEquals("PcView launcher label must resolve to @string/app_label",
                expectedLabel, launcherLabel);
        assertFalse("Launcher label must never fall back to com.limelight.PcView",
                launcherLabel.contains("PcView"));
    }
}
