package com.limelight.preferences;

import android.app.Application;
import android.media.MediaCodecInfo;
import android.media.MediaCodecInfo.CodecCapabilities;
import android.media.MediaCodecInfo.CodecProfileLevel;
import android.media.MediaFormat;

import com.limelight.binding.video.MediaCodecHelper;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.MediaCodecInfoBuilder;
import org.robolectric.shadows.MediaCodecInfoBuilder.CodecCapabilitiesBuilder;
import org.robolectric.shadows.ShadowBuild;
import org.robolectric.shadows.ShadowMediaCodecList;

import static org.junit.Assert.*;

/**
 * Erratum 23: on one exact Fire TV model with a MediaTek decoder, Android's low-latency mode is
 * disabled automatically. Every other device and decoder is untouched.
 */
@RunWith(org.robolectric.RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class,
        shadows = com.limelight.PcViewLifecycleTest.NoNativeMoonBridge.class,
        instrumentedPackages = "com.limelight.nvstream.jni")
public class CodecLowLatencyCorruptionTest {
    private static final String MODEL = "AFTNE4E43F";
    private static final String MTK = "c2.mtk.hevc.decoder";

    static void device(String model, String decoder) {
        ShadowBuild.setModel(model);
        MediaFormat format = MediaFormat.createVideoFormat("video/hevc", 1920, 1080);
        MediaCodecInfo info = MediaCodecInfoBuilder.newBuilder().setName(decoder).setCapabilities(
                CodecCapabilitiesBuilder.newBuilder().setMediaFormat(format)
                        .setProfileLevels(new CodecProfileLevel[0])
                        .setColorFormats(new int[] {CodecCapabilities.COLOR_FormatYUV420Flexible}).build()).build();
        ShadowMediaCodecList.addCodec(info);
    }

    @Before
    @After
    public void forgetCodecs() {
        MediaCodecHelper.forgetCodecList();
        ShadowMediaCodecList.reset();
    }

    @Test public void theModelWithMediaTekDecoderTriggersAutomaticGuard() {
        device(MODEL, MTK);
        assertTrue(MediaCodecHelper.hasLowLatencyCorruptingDecoder());
    }

    @Test public void anotherModelWithTheSameDecoderIsUntouched() {
        for (String model : new String[] {"AFTNE4E43", "AFTNE4E43F2", "aftne4e43f", "AFTMM", "Retroid Pocket 5"}) {
            device(model, MTK);
            assertFalse(model, MediaCodecHelper.hasLowLatencyCorruptingDecoder());
            MediaCodecHelper.forgetCodecList();
            ShadowMediaCodecList.reset();
        }
    }

    @Test public void theModelWithAnotherDecoderIsUntouched() {
        device(MODEL, "c2.amlogic.hevc.decoder");
        assertFalse(MediaCodecHelper.hasLowLatencyCorruptingDecoder());
    }

    @Test public void theGateIsTheExactModelPlusAMediaTekName() {
        ShadowBuild.setModel(MODEL);
        for (String name : new String[] {MTK, "c2.mtk.av1.decoder", "C2.MTK.avc.decoder", "omx.mtk.video.decoder.hevc"}) {
            assertTrue(name, MediaCodecHelper.corruptsInLowLatency(name));
        }
        for (String name : new String[] {"c2.amlogic.hevc.decoder", "c2.qti.hevc.decoder", "c2.android.hevc.decoder", "mtk"}) {
            assertFalse(name, MediaCodecHelper.corruptsInLowLatency(name));
        }
        ShadowBuild.setModel("AFTMM");
        assertFalse(MediaCodecHelper.corruptsInLowLatency(MTK));
    }
}
