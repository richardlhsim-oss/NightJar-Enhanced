package com.limelight.binding.video;

import android.app.Application;
import android.content.Context;
import android.preference.PreferenceManager;

import com.limelight.preferences.PreferenceConfiguration;
import com.limelight.utils.DeviceResults;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.MediaCodecInfoBuilder;
import org.robolectric.util.ReflectionHelpers;
import org.robolectric.util.ReflectionHelpers.ClassParameter;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34, application = Application.class)
public class DecoderBenchmarkCompatibilityTest {
    private static String key() {
        return ReflectionHelpers.callStaticMethod(DecoderBenchmark.class, "key");
    }

    @Test
    public void storedMeasurementsMatchCurrentKeyAndRejectStaleKey() {
        Application app = RuntimeEnvironment.getApplication();
        String name = "c2.amlogic.hevc.decoder";
        android.media.MediaCodecInfo decoder = MediaCodecInfoBuilder.newBuilder().setName(name).build();
        app.getSharedPreferences("decoder_benchmark", Context.MODE_PRIVATE).edit().clear()
                .putString("key", key()).putLong(name + "|video/hevc", 2500L).commit();
        assertEquals(2500L, DecoderBenchmark.result(app, decoder, "video/hevc"));
        assertNotNull(DecoderBenchmark.summary(app));
        DeviceResults results = new DeviceResults();
        DecoderBenchmark.addTo(app, results);
        assertTrue(results.decoderBenchmarkMeasured);
        assertEquals(1, results.decoders.size());

        app.getSharedPreferences("decoder_benchmark", Context.MODE_PRIVATE).edit()
                .putString("key", "stale-key").commit();
        assertEquals(0L, DecoderBenchmark.result(app, decoder, "video/hevc"));
        assertNull(DecoderBenchmark.summary(app));
        DeviceResults stale = new DeviceResults();
        DecoderBenchmark.addTo(app, stale);
        assertFalse(stale.decoderBenchmarkMeasured);
        assertEquals(0, stale.decoders.size());
    }

    @Test
    public void autoKeyKeepsExistingFormat() {
        assertTrue(key().endsWith("|hevc-low-latency-off=false"));
    }
}
