package com.limelight.binding.input.haptics;

import java.util.function.Consumer;

/**
 * Transport-neutral hardware waveform haptics sink implemented by output-only USB companions
 * (such as {@link KishiUsbHapticsSink}).
 */
public interface WaveformHapticsSink {
    boolean isOperational();

    void offer(int sequence, byte[] pcm);

    boolean isPlaybackActive();

    void setOnPlaybackChanged(Consumer<Boolean> listener);

    boolean canTest();

    boolean isTesting();

    void testChannels();

    void cancelTest();

    void stop();
}
