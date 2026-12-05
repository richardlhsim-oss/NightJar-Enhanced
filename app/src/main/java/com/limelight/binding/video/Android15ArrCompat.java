package com.limelight.binding.video;

import android.os.Build;
import android.view.View;

import java.util.Locale;

/**
 * Android 15 (API 35) LTPO and Android 16 (API 36) Adaptive Refresh Rate (ARR) vote compatibility,
 * OEM 60 Hz clamp detection (OriginOS, ColorOS, Samsung GOS, MIUI/HyperOS, Android 15 Game Default
 * Frame Rate), and Stream Doctor 2.0 display pacing signal export (Nightjar #116, #168, #197).
 */
public final class Android15ArrCompat {
    public static final int API_ANDROID_15 = 35;
    public static final int API_ANDROID_16 = 36;
    /** Refresh rate threshold below which a high-Hz stream is considered clamped to 60 Hz. */
    static final float SIXTY_HZ_CLAMP_CEILING = 61.5f;
    /** Minimum voted rate that expects high refresh (> 60 Hz) output. */
    static final float HIGH_HZ_VOTE_FLOOR = 85.0f;

    public enum Mode {
        /** Android 16+ Adaptive Refresh Rate active with seamless surface voting. */
        API36_ARR,
        /** Android 15+ non-ARR LTPO panel: explicitly disable power-savings balance and vote view Hz. */
        API35_LTPO_HIGH_HZ,
        /** Legacy pinned window display mode with explicit surface vote. */
        LEGACY_PINNED
    }

    public enum OemProfile {
        ORIGIN_OS,
        COLOR_OS,
        SAMSUNG_GOS,
        MIUI_HYPEROS,
        ANDROID15_GAME_DEFAULT,
        GENERIC
    }

    /** Resolved surface, view, and window refresh-rate voting plan. */
    public static final class VotePlan {
        public final Mode mode;
        public final float surfaceFrameRateHz;
        public final boolean seamlessOnly;
        public final boolean powerSavingsBalanced;
        public final float requestedViewFrameRate;

        public VotePlan(Mode mode, float surfaceFrameRateHz, boolean seamlessOnly,
                        boolean powerSavingsBalanced, float requestedViewFrameRate) {
            this.mode = mode;
            this.surfaceFrameRateHz = surfaceFrameRateHz;
            this.seamlessOnly = seamlessOnly;
            this.powerSavingsBalanced = powerSavingsBalanced;
            this.requestedViewFrameRate = requestedViewFrameRate;
        }
    }

    /** Structured display-pacing diagnostic exported to Stream Doctor 2.0. */
    public static final class DisplayPacingSignal {
        public final Mode mode;
        public final OemProfile oemProfile;
        public final float activeHz;
        public final float votedHz;
        public final float streamHz;
        public final boolean arrActive;
        public final boolean arrHalfRateFlagged;
        public final boolean clampedToSixty;
        public final int refreshRecoveryStage;
        public final String summaryLine;
        public final String oemUnlockHint;

        public DisplayPacingSignal(Mode mode, OemProfile oemProfile, float activeHz, float votedHz,
                                   float streamHz, boolean arrActive, boolean arrHalfRateFlagged,
                                   boolean clampedToSixty, int refreshRecoveryStage,
                                   String summaryLine, String oemUnlockHint) {
            this.mode = mode;
            this.oemProfile = oemProfile;
            this.activeHz = activeHz;
            this.votedHz = votedHz;
            this.streamHz = streamHz;
            this.arrActive = arrActive;
            this.arrHalfRateFlagged = arrHalfRateFlagged;
            this.clampedToSixty = clampedToSixty;
            this.refreshRecoveryStage = refreshRecoveryStage;
            this.summaryLine = summaryLine;
            this.oemUnlockHint = oemUnlockHint;
        }

        public boolean hasWarning() {
            return clampedToSixty || arrHalfRateFlagged;
        }

        public String technicalSummary() {
            if (oemUnlockHint == null || oemUnlockHint.isEmpty()) {
                return summaryLine;
            }
            return summaryLine + "\n" + oemUnlockHint;
        }
    }

    private Android15ArrCompat() {}

    /**
     * Resolves the surface, view, and window power-savings policy for Android 15 LTPO and
     * Android 16 ARR panels. On API 35 non-ARR panels, {@code powerSavingsBalanced} stays
     * {@code false} and {@code requestedViewFrameRate} carries the explicit target Hz so Android
     * 15's game-default 60 Hz power-saving policy does not clamp 90/120/144 Hz streams (#116, #168).
     */
    public static VotePlan resolveVote(int sdkInt, boolean vrrRequested, boolean arrSupported,
                                       float streamHz, float panelMaxHz, boolean mayReduceRefreshRate) {
        float safeStreamHz = streamHz > 0f ? streamHz : 60f;
        float safeMaxHz = panelMaxHz > 0f ? panelMaxHz : safeStreamHz;
        if (sdkInt >= API_ANDROID_16 && vrrRequested && arrSupported) {
            float arrTarget = Math.min(safeStreamHz, safeMaxHz);
            float viewDefault = sdkInt >= API_ANDROID_15 ? View.REQUESTED_FRAME_RATE_CATEGORY_DEFAULT : 0f;
            return new VotePlan(Mode.API36_ARR, arrTarget, true, true, viewDefault);
        }
        float targetHz;
        if (vrrRequested) {
            targetHz = safeMaxHz;
        } else if (mayReduceRefreshRate || safeMaxHz < safeStreamHz) {
            targetHz = safeStreamHz;
        } else {
            targetHz = safeMaxHz;
        }
        if (sdkInt >= API_ANDROID_15) {
            // Explicit non-balanced window + explicit view Hz prevents Android 15 60 Hz LTPO clamp.
            return new VotePlan(Mode.API35_LTPO_HIGH_HZ, targetHz, false, false, targetHz);
        }
        return new VotePlan(Mode.LEGACY_PINNED, targetHz, false, false, 0f);
    }

    /** Detects the OEM refresh-management profile for Stream Doctor unlock guidance. */
    public static OemProfile detectOemProfile(String manufacturer, String brand, int sdkInt) {
        String m = manufacturer == null ? "" : manufacturer.toLowerCase(Locale.ROOT);
        String b = brand == null ? "" : brand.toLowerCase(Locale.ROOT);
        String combined = m + " " + b;
        if (combined.contains("vivo") || combined.contains("iqoo")) {
            return OemProfile.ORIGIN_OS;
        }
        if (combined.contains("oppo") || combined.contains("oneplus") || combined.contains("realme")) {
            return OemProfile.COLOR_OS;
        }
        if (combined.contains("samsung")) {
            return OemProfile.SAMSUNG_GOS;
        }
        if (combined.contains("xiaomi") || combined.contains("redmi") || combined.contains("poco")) {
            return OemProfile.MIUI_HYPEROS;
        }
        if (sdkInt >= API_ANDROID_15) {
            return OemProfile.ANDROID15_GAME_DEFAULT;
        }
        return OemProfile.GENERIC;
    }

    /** Plain-English unlock guidance for OEM / Android 15 60 Hz clamps, exported to Stream Doctor. */
    public static String oemUnlockHint(OemProfile profile) {
        switch (profile) {
            case ORIGIN_OS:
                return "OriginOS/vivo LTPO hint: enable High Refresh Rate for Nightjar in Display > Screen refresh rate > Apps using high refresh rate.";
            case COLOR_OS:
                return "ColorOS/OxygenOS hint: set Nightjar to High refresh rate in Display > Screen refresh rate > App-specific refresh rate.";
            case SAMSUNG_GOS:
                return "Samsung Motion Smoothness/GOS hint: enable Adaptive/High Motion Smoothness and check Game Booster Labs > Alternate game performance management.";
            case MIUI_HYPEROS:
                return "MIUI/HyperOS hint: enable Nightjar in Display > Refresh rate > Apps using high refresh rate and disable Game Turbo frame cap.";
            case ANDROID15_GAME_DEFAULT:
                return "Android 15 hint: turn on Developer options > Disable default frame rate for games to prevent 60 Hz game throttling.";
            default:
                return "Display refresh hint: verify per-app high refresh rate is enabled for Nightjar in system Display settings.";
        }
    }

    /** Builds a Stream Doctor 2.0 display pacing signal from live refresh monitor and ARR state. */
    public static DisplayPacingSignal buildSignal(int sdkInt, String manufacturer, String brand,
                                                  boolean arrActive, boolean arrHalfRateFlagged,
                                                  float votedHz, float activeHz, float streamHz,
                                                  int refreshRecoveryStage,
                                                  RefreshSwitchDiagnosis.Result settled) {
        OemProfile oem = detectOemProfile(manufacturer, brand, sdkInt);
        Mode mode = arrActive ? Mode.API36_ARR
                : (sdkInt >= API_ANDROID_15 ? Mode.API35_LTPO_HIGH_HZ : Mode.LEGACY_PINNED);
        float effectiveActive = settled != null && settled.activeHz > 0f ? settled.activeHz : activeHz;
        float effectiveVoted = settled != null && settled.voteHz > 0f ? settled.voteHz : votedHz;
        boolean clamped = arrHalfRateFlagged
                || (effectiveVoted >= HIGH_HZ_VOTE_FLOOR
                && effectiveActive > 0f
                && effectiveActive <= SIXTY_HZ_CLAMP_CEILING);
        String summary = String.format(Locale.US,
                "Display pacing: mode=%s oem=%s stream=%.1fHz vote=%.1fHz active=%.1fHz arr=%s halfRate=%s recoveryStage=%d",
                mode.name(), oem.name(), streamHz, effectiveVoted, effectiveActive,
                arrActive ? "on" : "off", arrHalfRateFlagged ? "yes" : "no", refreshRecoveryStage);
        String hint = clamped ? oemUnlockHint(oem) : "";
        return new DisplayPacingSignal(mode, oem, effectiveActive, effectiveVoted, streamHz,
                arrActive, arrHalfRateFlagged, clamped, refreshRecoveryStage, summary, hint);
    }
}
