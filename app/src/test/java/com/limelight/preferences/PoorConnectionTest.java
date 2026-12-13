package com.limelight.preferences;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.limelight.nvstream.AdaptiveQualityController;
import com.limelight.nvstream.http.FecChoice;

import org.junit.Test;

public class PoorConnectionTest {
    @Test
    public void remoteOnlyAppliesToRemoteStreams() {
        assertTrue(PoorConnection.applies("remote", true));
        assertFalse(PoorConnection.applies("remote", false));
        assertTrue(PoorConnection.applies("always", false));
        assertFalse(PoorConnection.applies("off", true));
    }

    @Test
    public void itTurnsOnTheLossAndJitterHandling() {
        PreferenceConfiguration config = new PreferenceConfiguration();
        config.fps = 120;
        config.keepBitrate = true;
        PoorConnection.apply(config);
        assertEquals(FecChoice.AUTO, config.fecChoice);
        assertTrue(config.automaticBitrate && config.rateChangeBitrate && config.autoBitrate);
        assertFalse(config.keepBitrate);
        assertEquals(PreferenceConfiguration.FRAME_PACING_MAX_SMOOTHNESS, config.framePacing);
        assertEquals(AdaptiveQualityController.Mode.MOTION, config.adaptiveQualityMode);
        assertEquals(60, config.fps);
    }
}
