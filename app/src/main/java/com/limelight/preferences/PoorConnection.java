package com.limelight.preferences;

import com.limelight.nvstream.AdaptiveQualityController;
import com.limelight.nvstream.http.FecChoice;

/**
 * NightJar Enhanced's Poor connection handling (Settings > Streaming): for a stream over a lossy or jittery link,
 * turns on what the client already has for it, as Artemis does for its remote streams. Each part works only where
 * the PC supports it; the rest is left as the stream negotiates.
 */
public final class PoorConnection {
    static final int MAX_FPS = 60;
    /** The video packet size on a poor connection, as Moonlight uses for remote streams: below VPN and mobile MTUs. */
    public static final int PACKET_SIZE = 1024;

    private PoorConnection() { }

    public static boolean applies(String mode, boolean remote) {
        return "always".equals(mode) || ("remote".equals(mode) && remote);
    }

    public static void apply(PreferenceConfiguration config) {
        // Lost packets are rebuilt from extra error correction, sized to the loss the stream sees.
        config.fecChoice = FecChoice.AUTO;
        // The bitrate drops when packets go missing and climbs back once the link recovers.
        config.automaticBitrate = true;
        config.rateChangeBitrate = true;
        config.autoBitrate = true;
        config.keepBitrate = false;
        // Frames are held briefly and shown evenly, hiding jitter at the cost of a little latency.
        config.framePacing = PreferenceConfiguration.FRAME_PACING_MAX_SMOOTHNESS;
        // Under sustained loss the resolution and frame rate step down rather than the picture breaking up.
        if (config.adaptiveQualityMode == AdaptiveQualityController.Mode.OFF) {
            config.adaptiveQualityMode = AdaptiveQualityController.Mode.MOTION;
        }
        // Fewer frames for the same bitrate: each one sharper, and less to lose.
        if (config.fps > MAX_FPS) config.fps = MAX_FPS;
    }
}
