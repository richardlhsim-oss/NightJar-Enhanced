/**
 * Unit tests for {@link HubProfileSheet}: applying synced stream profiles to
 * {@link HostStreamProfile} with confirmation toast and refresh callback, and rendering profiles
 * without Android-applicable overrides as read-only info rows rather than no-op action buttons.
 */
package com.limelight.ui;

import android.app.Activity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

import com.google.android.material.button.MaterialButton;
import com.limelight.R;
import com.limelight.binding.video.UpscalingPolicy;
import com.limelight.nativeapi.HubSyncController;
import com.limelight.nvstream.http.ComputerDetails;
import com.limelight.nvstream.jni.Json;
import com.limelight.preferences.HostStreamProfile;
import com.limelight.preferences.PreferenceConfiguration;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowToast;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29)
public class HubProfileSheetTest {
    private static final String HOST_UUID = "hub-sheet-test-host";

    @Before
    public void setUp() {
        HostStreamProfile.reset(RuntimeEnvironment.getApplication(), HOST_UUID);
        HubSyncController.forget(RuntimeEnvironment.getApplication(), HOST_UUID);
    }

    @After
    public void tearDown() {
        HostStreamProfile.reset(RuntimeEnvironment.getApplication(), HOST_UUID);
        HubSyncController.forget(RuntimeEnvironment.getApplication(), HOST_UUID);
    }

    @Test
    public void clickingApplicableSyncedProfileWritesHostStreamProfileAndRendersNonApplicableAsInfo() {
        Activity activity = Robolectric.buildActivity(Activity.class).create().get();
        activity.setTheme(R.style.AppTheme);

        ComputerDetails pc = new ComputerDetails();
        pc.uuid = HOST_UUID;
        pc.name = "Living Room PC";

        Json.Obj applicableStream = Json.obj()
                .put("width", 3840)
                .put("height", 2160)
                .put("fps", 120)
                .put("bitrate_kbps", 80_000)
                .put("codec", "hevc")
                .put("hdr", true)
                .put("upscaling", "fsr1")
                .put("resolution_scale_pct", 100)
                .put("play_audio_on_host", true);
        Json.Obj nonApplicableStream = Json.obj()
                .put("upscaling", "metalfx");

        Json.Obj snapshot = Json.obj()
                .put("snapshot_revision", 7L)
                .put("profiles", Json.arr()
                        .add(Json.obj().put("id", "p1").put("name", "Couch 4K").put("stream", applicableStream))
                        .add(Json.obj().put("id", "p2").put("name", "Mac MetalFX Only").put("stream", nonApplicableStream)));

        HubSyncController.HubBackend fakeBackend = new HubSyncController.HubBackend() {
            @Override public Json.Obj fetchSnapshot(String ifNoneMatch, boolean allDevices) {
                return Json.obj().put("status", "ok").put("snapshot", snapshot);
            }
            @Override public Json.Obj putProfile(String id, String ifMatch, Json.Obj write) { return Json.obj(); }
            @Override public Json.Obj deleteProfile(String id, String ifMatch) { return Json.obj(); }
            @Override public Json.Obj fetchCoverToFile(int appId, String ifNoneMatch, java.io.File destFile) { return Json.obj(); }
            @Override public Json.Obj mergeThreeWay(Json.Obj base, Json.Obj local, Json.Obj remote) { return Json.obj(); }
            @Override public Json.Arr coversToFetch(Json.Arr remoteCovers, Json.Obj localEtags) { return Json.arr(); }
        };
        HubSyncController.syncOnce(activity, HOST_UUID, fakeBackend, java.util.Collections.emptyMap());

        AtomicInteger refreshed = new AtomicInteger();
        ActionSheet sheet = HubProfileSheet.buildSheet(activity, pc, 0, null, refreshed::incrementAndGet);
        assertNotNull(sheet);
        sheet.show();

        View decor = sheet.getWindow().getDecorView();
        List<MaterialButton> buttons = collectButtons(decor);
        MaterialButton applyButton = null;
        for (MaterialButton b : buttons) {
            CharSequence text = b.getText();
            if (text != null && text.toString().contains("Couch 4K")) {
                applyButton = b;
            }
            assertFalse("Profile without applicable Android stream overrides must not be an action button",
                    text != null && text.toString().contains("Mac MetalFX Only"));
        }
        assertNotNull("Applicable synced profile must render as a clickable action button", applyButton);
        assertTrue("Profile summary must surface play_audio_on_host",
                applyButton.getText().toString().contains(activity.getString(R.string.title_checkbox_host_audio)));
        assertTrue("Non-applicable synced profile must still render as read-only info text",
                containsText(decor, "Mac MetalFX Only"));

        applyButton.performClick();

        HostStreamProfile saved = HostStreamProfile.load(activity, HOST_UUID);
        assertNotNull("Clicking synced profile must persist overrides into HostStreamProfile", saved);
        assertEquals(Boolean.FALSE, saved.nativeResolution);
        assertEquals(Integer.valueOf(3840), saved.width);
        assertEquals(Integer.valueOf(2160), saved.height);
        assertEquals(Integer.valueOf(12000), saved.refreshRateX100);
        assertEquals(Integer.valueOf(80_000), saved.bitrate);
        assertEquals(PreferenceConfiguration.FormatOption.FORCE_HEVC, saved.codec);
        assertEquals(Boolean.TRUE, saved.hdr);
        assertEquals(UpscalingPolicy.Mode.FSR1, saved.upscalingMode);
        assertEquals(Integer.valueOf(100), saved.renderScale);
        assertEquals(Boolean.TRUE, saved.playHostAudio);
        assertEquals("Refresh callback must run once", 1, refreshed.get());
        assertEquals(activity.getString(R.string.host_profile_saved), ShadowToast.getTextOfLatestToast());
        assertFalse("Sheet must dismiss after applying synced profile", sheet.isShowing());
    }

    private static List<MaterialButton> collectButtons(View view) {
        List<MaterialButton> out = new ArrayList<>();
        if (view instanceof MaterialButton) {
            out.add((MaterialButton) view);
        } else if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                out.addAll(collectButtons(vg.getChildAt(i)));
            }
        }
        return out;
    }

    private static boolean containsText(View view, String needle) {
        if (view instanceof TextView) {
            CharSequence text = ((TextView) view).getText();
            if (text != null && text.toString().contains(needle)) return true;
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = 0; i < vg.getChildCount(); i++) {
                if (containsText(vg.getChildAt(i), needle)) return true;
            }
        }
        return false;
    }
}
