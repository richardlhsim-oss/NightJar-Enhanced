package com.limelight.preferences;

import android.content.SharedPreferences;

/**
 * Frame pacing choices: Lowest latency, Balanced, Balanced with FPS limit, or Smoothest video,
 * stored directly under {@code frame_pacing}.
 */
final class FramePacingChoice {
    static final String LATENCY = "latency";
    static final String BALANCED = "balanced";
    static final String CAP_FPS = "cap-fps";
    static final String SMOOTHNESS = "smoothness";
    /** The values of {@code frame_pacing_choice_values}, in the order of the picker. */
    static final String[] VALUES = {LATENCY, BALANCED, CAP_FPS, SMOOTHNESS};

    private FramePacingChoice() { }

    /** Normalizes a stored pacing value to one of {@link #VALUES}. */
    static String of(String pacing) {
        for (String known : HostStreamProfile.PACING_VALUES) {
            if (known.equals(pacing)) return pacing;
        }
        // PreferenceConfiguration.framePacingValue reads anything else as Lowest latency.
        return LATENCY;
    }

    /** The stored choice. */
    static String read(SharedPreferences prefs) {
        return of(prefs.getString(PreferenceConfiguration.FRAME_PACING_PREF_STRING, PreferenceConfiguration.DEFAULT_FRAME_PACING));
    }

    /** The choice a stream's configuration runs, after VRR and every layer. */
    static String of(PreferenceConfiguration config) {
        switch (config.framePacing) {
            case PreferenceConfiguration.FRAME_PACING_BALANCED:
                return BALANCED;
            case PreferenceConfiguration.FRAME_PACING_CAP_FPS:
                return CAP_FPS;
            case PreferenceConfiguration.FRAME_PACING_MAX_SMOOTHNESS:
                return SMOOTHNESS;
            default:
                return LATENCY;
        }
    }

    /** Whether {@code value} is one of {@link #VALUES}. */
    static boolean known(String value) {
        return index(value) >= 0;
    }

    /** The position of {@code value} in {@link #VALUES}, or -1. */
    static int index(String value) {
        for (int i = 0; i < VALUES.length; i++) {
            if (VALUES[i].equals(value)) return i;
        }
        return -1;
    }

    /** Writes a choice of {@link #VALUES}; anything else writes nothing. */
    static void save(SharedPreferences.Editor editor, String choice) {
        if (!known(choice)) return;
        editor.putString(PreferenceConfiguration.FRAME_PACING_PREF_STRING, choice);
    }

    /** Puts the choice on a PC, game or profile layer, or follows the layers below when null. */
    static void save(HostStreamProfile own, String choice) {
        own.pacing = (choice == null || !known(choice)) ? null : choice;
    }
}
