package com.limelight.utils;

import android.content.Context;
import android.content.SharedPreferences;

import com.limelight.nvstream.jni.Json;
import com.limelight.nvstream.jni.NightjarJni;
import com.limelight.preferences.StreamScreen;

import java.util.Locale;
import java.util.Objects;

/**
 * Per-display HDR display calibration storage and JNI bridge to
 * {@code nightjar_policy::hdr_calibration} (SMPTE ST 2084 PQ math, 3-step clip patterns,
 * and normalized display-identity persistence shared with Nightjar Desktop).
 */
public final class HdrCalibrationStore {
    private static final String PREFS = "hdr_calibration";
    private static final String KEY_JSON = "store_json";

    public static final int STEP_MIN_LUMINANCE = 0;
    public static final int STEP_PEAK_LUMINANCE = 1;
    public static final int STEP_MAX_FULL_FRAME = 2;

    /** Calibrated display HDR luminance volume. */
    public static final class Volume {
        public final int minMillinits;
        public final int peakNits;
        public final int maxFallNits;

        public Volume(int minMillinits, int peakNits, int maxFallNits) {
            this.peakNits = Math.max(200, Math.min(4000, peakNits));
            int fallCap = Math.min(2000, this.peakNits);
            this.maxFallNits = Math.max(100, Math.min(fallCap, maxFallNits));
            this.minMillinits = Math.max(0, Math.min(500, minMillinits));
        }

        public static final Volume DEFAULT = new Volume(5, 1000, 400);

        public float minNits() {
            return minMillinits / 1000.0f;
        }

        public String summary() {
            return String.format(Locale.US, "%.3f / %d / %d nits", minNits(), peakNits, maxFallNits);
        }

        public HdrBrightness toHdrBrightness() {
            return HdrBrightness.fromDisplay(peakNits, minNits(), maxFallNits, Float.NaN);
        }

        public Json.Obj toJson() {
            return Json.obj()
                    .put("min_millinits", minMillinits)
                    .put("peak_nits", peakNits)
                    .put("max_fall_nits", maxFallNits);
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            if (!(o instanceof Volume)) return false;
            Volume v = (Volume) o;
            return minMillinits == v.minMillinits
                    && peakNits == v.peakNits
                    && maxFallNits == v.maxFallNits;
        }

        @Override
        public int hashCode() {
            return Objects.hash(minMillinits, peakNits, maxFallNits);
        }

        @Override
        public String toString() {
            return summary();
        }
    }

    /** One luminance swatch computed by {@code nightjar_policy::hdr_calibration}. */
    public static final class Sample {
        public final double nits;
        public final float pq;
        public final int pq10;
        public final float scrgb;
        public final int sdrPreview;

        Sample(double nits, float pq, int pq10, float scrgb, int sdrPreview) {
            this.nits = nits;
            this.pq = pq;
            this.pq10 = pq10;
            this.scrgb = scrgb;
            this.sdrPreview = sdrPreview;
        }
    }

    /** Complete rendered pattern state for one calibration step. */
    public static final class PatternState {
        public final int step;
        public final Volume volume;
        public final int currentRaw;
        public final int minRaw;
        public final int maxRaw;
        public final boolean fullFrame;
        public final Sample surround;
        public final Sample outerPatch;
        public final Sample innerTarget;

        PatternState(int step, Volume volume, int currentRaw, int minRaw, int maxRaw,
                boolean fullFrame, Sample surround, Sample outerPatch, Sample innerTarget) {
            this.step = step;
            this.volume = volume;
            this.currentRaw = currentRaw;
            this.minRaw = minRaw;
            this.maxRaw = maxRaw;
            this.fullFrame = fullFrame;
            this.surround = surround;
            this.outerPatch = outerPatch;
            this.innerTarget = innerTarget;
        }
    }

    private HdrCalibrationStore() {}

    /** Returns the saved calibrated volume for {@code displayId}, or null if uncalibrated. */
    public static Volume get(Context context, String displayId) {
        if (context == null || displayId == null || displayId.trim().isEmpty()) return null;
        String stored = prefs(context).getString(KEY_JSON, "");
        if (stored == null || stored.isEmpty()) return null;
        Json.Obj ok = callOk(Json.obj()
                .put("op", "store_get")
                .put("json", stored)
                .put("display_id", displayId));
        if (ok == null || ok.isNull("ok")) return null;
        return volumeFromObj(ok.optObject("ok"));
    }

    /** Returns the saved calibrated volume for the device's current active display, or null. */
    public static Volume getForCurrentDisplay(Context context) {
        StreamScreen screen = StreamScreen.of(context);
        return get(context, screen == null ? StreamScreen.BUILT_IN : screen.id);
    }

    /** Saves a calibrated volume for {@code displayId}. */
    public static void save(Context context, String displayId, String displayName, Volume volume) {
        if (context == null || displayId == null || displayId.trim().isEmpty() || volume == null) return;
        SharedPreferences p = prefs(context);
        String stored = p.getString(KEY_JSON, "");
        Json.Obj reply = callOk(Json.obj()
                .put("op", "store_set")
                .put("json", stored == null ? "" : stored)
                .put("display_id", displayId)
                .put("display_name", displayName == null ? "" : displayName)
                .put("min_millinits", volume.minMillinits)
                .put("peak_nits", volume.peakNits)
                .put("max_fall_nits", volume.maxFallNits));
        Json.Obj ok = reply == null ? null : reply.optObject("ok");
        String nextJson = ok == null ? null : ok.optString("json", null);
        if (nextJson != null) {
            p.edit().putString(KEY_JSON, nextJson).apply();
        }
    }

    /** Removes any saved calibration for {@code displayId}. */
    public static void clear(Context context, String displayId) {
        if (context == null || displayId == null || displayId.trim().isEmpty()) return;
        SharedPreferences p = prefs(context);
        String stored = p.getString(KEY_JSON, "");
        if (stored == null || stored.isEmpty()) return;
        Json.Obj reply = callOk(Json.obj()
                .put("op", "store_remove")
                .put("json", stored)
                .put("display_id", displayId));
        Json.Obj ok = reply == null ? null : reply.optObject("ok");
        String nextJson = ok == null ? null : ok.optString("json", null);
        if (nextJson != null) {
            p.edit().putString(KEY_JSON, nextJson).apply();
        }
    }

    /** Evaluates pattern levels for {@code step} at {@code volume}. */
    public static PatternState pattern(int step, Volume volume) {
        Volume v = volume == null ? Volume.DEFAULT : volume;
        Json.Obj reply = callOk(Json.obj()
                .put("op", "pattern")
                .put("step", step)
                .put("min_millinits", v.minMillinits)
                .put("peak_nits", v.peakNits)
                .put("max_fall_nits", v.maxFallNits));
        return patternFromReply(reply);
    }

    /** Steps the active calibration control fine or coarse via shared Rust policy. */
    public static PatternState step(int step, Volume volume, int delta, boolean coarse) {
        Volume v = volume == null ? Volume.DEFAULT : volume;
        Json.Obj reply = callOk(Json.obj()
                .put("op", "step")
                .put("step", step)
                .put("min_millinits", v.minMillinits)
                .put("peak_nits", v.peakNits)
                .put("max_fall_nits", v.maxFallNits)
                .put("delta", delta)
                .put("coarse", coarse));
        return patternFromReply(reply);
    }

    /** Sets the raw slider value for {@code step} via shared Rust policy. */
    public static PatternState setRaw(int step, Volume volume, int value) {
        Volume v = volume == null ? Volume.DEFAULT : volume;
        Json.Obj reply = callOk(Json.obj()
                .put("op", "set_raw")
                .put("step", step)
                .put("min_millinits", v.minMillinits)
                .put("peak_nits", v.peakNits)
                .put("max_fall_nits", v.maxFallNits)
                .put("value", value));
        return patternFromReply(reply);
    }

    /** Resets {@code step} back to its default value via shared Rust policy. */
    public static PatternState resetStep(int step, Volume volume) {
        Volume v = volume == null ? Volume.DEFAULT : volume;
        Json.Obj reply = callOk(Json.obj()
                .put("op", "reset_step")
                .put("step", step)
                .put("min_millinits", v.minMillinits)
                .put("peak_nits", v.peakNits)
                .put("max_fall_nits", v.maxFallNits));
        return patternFromReply(reply);
    }

    private static SharedPreferences prefs(Context context) {
        return context.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static Json.Obj callOk(Json.Obj request) {
        String raw = NightjarJni.hdrCalibrationCall(request.toString());
        if (raw == null || raw.isEmpty()) return null;
        try {
            return Json.parseObject(raw);
        } catch (Json.SyntaxException e) {
            return null;
        }
    }

    private static Volume volumeFromObj(Json.Obj obj) {
        if (obj == null) return null;
        return new Volume(
                obj.optInt("min_millinits", Volume.DEFAULT.minMillinits),
                obj.optInt("peak_nits", Volume.DEFAULT.peakNits),
                obj.optInt("max_fall_nits", Volume.DEFAULT.maxFallNits));
    }

    private static Sample sampleFromObj(Json.Obj obj) {
        if (obj == null) return null;
        return new Sample(
                obj.optDouble("nits", 0.0),
                (float) obj.optDouble("pq", 0.0),
                obj.optInt("pq10", 0),
                (float) obj.optDouble("scrgb", 0.0),
                obj.optInt("sdr_preview", 0));
    }

    /** Parses a JNI calibration reply into a {@link PatternState}, returning null on null/error replies. */
    public static PatternState patternFromReply(Json.Obj reply) {
        if (reply == null || reply.isNull("ok")) return null;
        Json.Obj ok = reply.optObject("ok");
        if (ok == null) return null;
        Volume volume = volumeFromObj(ok.optObject("volume"));
        Sample surround = sampleFromObj(ok.optObject("surround"));
        Sample outerPatch = sampleFromObj(ok.optObject("outer_patch"));
        Sample innerTarget = sampleFromObj(ok.optObject("inner_target"));
        if (volume == null || surround == null || outerPatch == null || innerTarget == null) {
            return null;
        }
        return new PatternState(
                ok.optInt("step", STEP_MIN_LUMINANCE),
                volume,
                ok.optInt("current_raw", 0),
                ok.optInt("min_raw", 0),
                ok.optInt("max_raw", 0),
                ok.optBoolean("full_frame", false),
                surround,
                outerPatch,
                innerTarget);
    }
}
