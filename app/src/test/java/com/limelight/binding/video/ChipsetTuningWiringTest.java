package com.limelight.binding.video;

import android.app.Application;
import android.media.MediaCodecInfo;
import android.media.MediaCodecInfo.CodecCapabilities;
import android.media.MediaCodecInfo.CodecProfileLevel;
import android.media.MediaFormat;

import com.limelight.preferences.PreferenceConfiguration;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.MediaCodecInfoBuilder;
import org.robolectric.shadows.MediaCodecInfoBuilder.CodecCapabilitiesBuilder;
import org.robolectric.util.ReflectionHelpers;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * Automatic try-0 chipset tuning (retired opt-in toggle) reaches MediaTek Codec2 AVC/HEVC and
 * Samsung Exynos decoders through MediaCodecDecoderRenderer.lowLatencyOptions under
 * vendorLowLatency, stays off for MediaTek AV1 / AV1 Dolby Vision, and clears the retired key.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class,
        shadows = com.limelight.PcViewLifecycleTest.NoNativeMoonBridge.class,
        instrumentedPackages = "com.limelight.nvstream.jni")
public class ChipsetTuningWiringTest {
    @Before
    public void setUp() {
        ReflectionHelpers.setStaticField(MediaCodecHelper.class, "initialized", true);
    }

    private static MediaCodecInfo decoder(String name, String mime) {
        // No vendor parameters listed, so no codec is opened to ask for them.
        Map<String, List<String>> parameters = ReflectionHelpers.getStaticField(MediaCodecHelper.class, "vendorParameterCache");
        parameters.put(name, new ArrayList<>());
        MediaFormat capabilities = MediaFormat.createVideoFormat(mime, 3840, 2160);
        return MediaCodecInfoBuilder.newBuilder().setName(name).setIsHardwareAccelerated(true).setCapabilities(
                CodecCapabilitiesBuilder.newBuilder().setMediaFormat(capabilities)
                        .setProfileLevels(new CodecProfileLevel[0])
                        .setColorFormats(new int[] {CodecCapabilities.COLOR_FormatYUV420Flexible}).build()).build();
    }

    /** The configure try's format for this decoder under vendorLowLatency on or off. */
    private static MediaFormat configureTry(String decoderName, String mime, int tryNumber, boolean vendorLowLatency) {
        PreferenceConfiguration prefs = new PreferenceConfiguration();
        MediaFormat format = MediaFormat.createVideoFormat(mime, 1920, 1080);
        format.setInteger(MediaFormat.KEY_FRAME_RATE, 60);
        MediaCodecDecoderRenderer.lowLatencyOptions(format, decoder(decoderName, mime), tryNumber, prefs, vendorLowLatency);
        return format;
    }

    @Test
    public void automaticTryZeroReachesMediaTekHevcAndExynosWithoutTouchingMediaTekAv1() {
        // Codec2 MediaTek HEVC gets vdec-lowlatency automatically on try 0 when vendorLowLatency is on.
        assertEquals(1, configureTry("c2.mtk.hevc.decoder", "video/hevc", 0, true).getInteger("vdec-lowlatency"));
        assertFalse(configureTry("c2.mtk.hevc.decoder", "video/hevc", 1, true).containsKey("vdec-lowlatency"));
        assertFalse(configureTry("c2.mtk.hevc.decoder", "video/hevc", 0, false).containsKey("vdec-lowlatency"));

        // MediaTek AV1 and AV1 Dolby Vision never receive vdec-lowlatency or queue/preload keys.
        assertFalse(configureTry("c2.mtk.av1.decoder", "video/av01", 0, true).containsKey("vdec-lowlatency"));
        assertFalse(configureTry("c2.mtk.dvav1.10.decoder", HdrFormatPolicy.MIME_DOLBY_VISION, 0, true)
                .containsKey("vdec-lowlatency"));

        // Exynos gets an attainable operating rate automatically on try 0, falling back on try 1.
        assertTrue(configureTry("c2.exynos.hevc.decoder", "video/hevc", 0, true)
                .containsKey(MediaFormat.KEY_OPERATING_RATE));
        assertFalse(configureTry("c2.exynos.hevc.decoder", "video/hevc", 1, true)
                .containsKey(MediaFormat.KEY_OPERATING_RATE));
        assertFalse(configureTry("c2.exynos.hevc.decoder", "video/hevc", 0, false)
                .containsKey(MediaFormat.KEY_OPERATING_RATE));
    }

    @Test
    public void retiredChipsetTuningPreferenceKeyIsClearedOnRead() {
        android.content.SharedPreferences prefs =
                android.preference.PreferenceManager.getDefaultSharedPreferences(RuntimeEnvironment.getApplication());
        prefs.edit().clear().putBoolean("checkbox_experimental_chipset_tuning", true).commit();
        PreferenceConfiguration.readPreferences(RuntimeEnvironment.getApplication());
        assertFalse("retired key must be removed on read", prefs.contains("checkbox_experimental_chipset_tuning"));
        prefs.edit().clear().commit();
    }
}
