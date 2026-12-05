package com.limelight.nvstream.jni;

import com.limelight.BuildConfig;
import com.limelight.LimeLog;

/**
 * The streaming engine ({@code nightjar-core}, {@code protocol/android} in this repository), loaded
 * from {@code libnightjar_core.so}. It is the only engine: {@link MoonBridge} starts every stream
 * here, or fails the start with the reason ({@link #startRefusal}).
 */
final class RustBridge {
    private RustBridge() {}

    private static volatile boolean initFailed;

    /**
     * Loads the library once via {@link NightjarJni}; false when missing or broken ({@link #loadFailure} says why).
     * Never touches {@link MoonBridge} here; {@link #initStream()} binds {@code MoonBridge.class} lazily on stream start.
     */
    static boolean isAvailable() {
        return NightjarJni.isAvailable();
    }

    /** Why {@link #isAvailable} is false or stream bridge init failed, or null while available. */
    static String loadFailure() {
        String failure = NightjarJni.loadFailure();
        if (failure != null) {
            return failure;
        }
        return initFailed ? "its initialisation failed" : null;
    }

    static synchronized boolean initStream() {
        if (!NightjarJni.isAvailable()) {
            return false;
        }
        if (!NightjarJni.rustBridgeInit(BuildConfig.VERSION_NAME, MoonBridge.class)) {
            initFailed = true;
            LimeLog.warning("Streaming engine bridge initialisation failed");
            return false;
        }
        initFailed = false;
        return true;
    }

    // GFE 3.22 (app version 7.1.431) introduced the encrypted control stream; the engine
    // does not speak the older generations.
    private static final int[] MIN_APP_VERSION = {7, 1, 431};

    /**
     * Why the engine cannot start this stream, as the sentence the connecting screen shows, or null
     * when it can. The library is checked separately ({@link #startRefusal}), so this stays
     * testable without it.
     */
    static String hostRefusal(String appVersion, int serverCodecModeSupport, boolean inputOnly) {
        if (!appVersionAtLeast(appVersion, MIN_APP_VERSION)) {
            return "This PC's streaming software is older than GFE 3.22 (app version " + appVersion +
                    "), which Nightjar does not support. Update it, or use Sunshine, Apollo or Rubylight.";
        }
        if (!inputOnly && serverCodecModeSupport == 0) {
            return "This PC reports no video codec it can encode, so the stream cannot start. " +
                    "Check the PC's GPU and streaming software.";
        }
        return null;
    }

    /** Why the next stream cannot start (the host's, or the library's), or null when it can. */
    static String startRefusal(String appVersion, int serverCodecModeSupport, boolean inputOnly) {
        String refusal = hostRefusal(appVersion, serverCodecModeSupport, inputOnly);
        if (refusal != null) return refusal;
        if (!isAvailable()) {
            return "Nightjar's streaming engine (libnightjar_core.so) cannot start: " + loadFailure() +
                    ". Reinstall Nightjar, and send a problem report if this stays.";
        }
        return null;
    }

    static boolean appVersionAtLeast(String appVersion, int[] minimum) {
        if (appVersion == null) {
            return false;
        }
        String[] parts = appVersion.split("\\.");
        for (int i = 0; i < minimum.length; i++) {
            int value;
            try {
                value = i < parts.length ? Integer.parseInt(parts[i].trim()) : 0;
            } catch (NumberFormatException e) {
                return false;
            }
            if (value != minimum[i]) {
                return value > minimum[i];
            }
        }
        return true;
    }
}
