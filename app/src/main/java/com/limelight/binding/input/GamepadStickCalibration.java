/**
 * Per-controller hardware analog stick calibration (rest center + full-circle outer range)
 * applied directly before deadzone math with zero added input latency.
 *
 * <p>Inspired by Moonlight V+'s stick center calibration (qiin2333/moonlight-vplus, GPL-3.0),
 * extended with per-axis min/max full-circle outer range normalization.
 */
package com.limelight.binding.input;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONException;
import org.json.JSONObject;

/**
 * Holds calibrated center and min/max outer bounds for left and right analog sticks, plus
 * persistence keyed by {@link ControllerButtonMap#deviceKey(int, int, String)} (with optional
 * descriptor differentiation).
 */
public final class GamepadStickCalibration {
    public static final String PREFS_NAME = "gamepad_stick_calibration";
    private static final String PREFS = PREFS_NAME;
    /** Maximum allowed rest center offset so an erroneous sample cannot break stick control. */
    public static final float MAX_CENTER_ABS = 0.50f;
    /** Minimum half-span from center to either extreme to prevent division by zero or noise gain. */
    public static final float MIN_HALF_SPAN = 0.25f;

    /** Single-axis rest center and outer min/max bounds. */
    public static final class Axis {
        public static final Axis IDENTITY = new Axis(0f, -1f, 1f);

        public final float center;
        public final float min;
        public final float max;
        private final float negScale;
        private final float posScale;
        private final boolean identity;

        public Axis(float center, float min, float max) {
            float safeCenter = finiteInRange(center, -MAX_CENTER_ABS, MAX_CENTER_ABS, 0f);
            float safeMin = finiteInRange(min, -1f, safeCenter - MIN_HALF_SPAN, -1f);
            float safeMax = finiteInRange(max, safeCenter + MIN_HALF_SPAN, 1f, 1f);
            // Enforce minimum half-span cleanly even if caller passed narrower extremes.
            if (safeCenter - safeMin < MIN_HALF_SPAN) {
                safeMin = Math.max(-1f, safeCenter - MIN_HALF_SPAN);
            }
            if (safeMax - safeCenter < MIN_HALF_SPAN) {
                safeMax = Math.min(1f, safeCenter + MIN_HALF_SPAN);
            }
            this.center = safeCenter;
            this.min = safeMin;
            this.max = safeMax;
            float negSpan = Math.max(MIN_HALF_SPAN, safeCenter - safeMin);
            float posSpan = Math.max(MIN_HALF_SPAN, safeMax - safeCenter);
            this.negScale = 1f / negSpan;
            this.posScale = 1f / posSpan;
            this.identity = Math.abs(safeCenter) < 1e-5f
                    && Math.abs(safeMin + 1f) < 1e-5f
                    && Math.abs(safeMax - 1f) < 1e-5f;
        }

        public boolean isIdentity() {
            return identity;
        }

        /**
         * Normalizes a raw axis value in {@code [-1, 1]} using the calibrated center and outer
         * bounds before deadzone math runs. Zero allocations; branch-minimal hot path.
         */
        public float normalize(float raw) {
            if (!Float.isFinite(raw)) {
                return 0f;
            }
            if (identity) {
                return clampUnit(raw);
            }
            float delta = raw - center;
            float scaled = delta * (delta >= 0f ? posScale : negScale);
            return clampUnit(scaled);
        }

        JSONObject toJson() throws JSONException {
            JSONObject obj = new JSONObject();
            obj.put("c", center);
            obj.put("min", min);
            obj.put("max", max);
            return obj;
        }

        static Axis fromJson(JSONObject obj) {
            if (obj == null) {
                return IDENTITY;
            }
            float c = (float) obj.optDouble("c", 0.0);
            float min = (float) obj.optDouble("min", -1.0);
            float max = (float) obj.optDouble("max", 1.0);
            return new Axis(c, min, max);
        }
    }

    /** Identity calibration: passes raw values through untouched. */
    public static final GamepadStickCalibration IDENTITY = new GamepadStickCalibration(
            Axis.IDENTITY, Axis.IDENTITY, Axis.IDENTITY, Axis.IDENTITY);

    public final Axis leftX;
    public final Axis leftY;
    public final Axis rightX;
    public final Axis rightY;
    private final boolean calibrated;

    public GamepadStickCalibration(Axis leftX, Axis leftY, Axis rightX, Axis rightY) {
        this.leftX = leftX != null ? leftX : Axis.IDENTITY;
        this.leftY = leftY != null ? leftY : Axis.IDENTITY;
        this.rightX = rightX != null ? rightX : Axis.IDENTITY;
        this.rightY = rightY != null ? rightY : Axis.IDENTITY;
        this.calibrated = !this.leftX.isIdentity() || !this.leftY.isIdentity()
                || !this.rightX.isIdentity() || !this.rightY.isIdentity();
    }

    public boolean isCalibrated() {
        return calibrated;
    }

    public float normalizeLeftX(float raw) {
        return leftX.normalize(raw);
    }

    public float normalizeLeftY(float raw) {
        return leftY.normalize(raw);
    }

    public float normalizeRightX(float raw) {
        return rightX.normalize(raw);
    }

    public float normalizeRightY(float raw) {
        return rightY.normalize(raw);
    }

    /** Builds a stable persistence key for an Android or USB gamepad. */
    public static String storageKey(int vendorId, int productId, String name, String descriptor) {
        String base = ControllerButtonMap.deviceKey(vendorId, productId, name);
        if (descriptor != null && !descriptor.trim().isEmpty()) {
            return base + "|" + descriptor.trim();
        }
        return base;
    }

    /** Loads per-controller calibration, checking exact descriptor key first, then model key. */
    public static GamepadStickCalibration load(Context context, int vendorId, int productId,
                                               String name, String descriptor) {
        if (context == null) {
            return IDENTITY;
        }
        SharedPreferences prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String exactKey = storageKey(vendorId, productId, name, descriptor);
        String raw = prefs.getString(exactKey, null);
        if (raw == null && descriptor != null && !descriptor.trim().isEmpty()) {
            raw = prefs.getString(ControllerButtonMap.deviceKey(vendorId, productId, name), null);
        }
        return parseJson(raw);
    }

    /** Persists calibration for the controller (writes shared model key only when descriptor is absent). */
    public void save(Context context, int vendorId, int productId, String name, String descriptor) {
        if (context == null) {
            return;
        }
        String json = toJsonString();
        if (json == null) {
            return;
        }
        SharedPreferences.Editor editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
        if (descriptor != null && !descriptor.trim().isEmpty()) {
            editor.putString(storageKey(vendorId, productId, name, descriptor), json);
        } else {
            editor.putString(ControllerButtonMap.deviceKey(vendorId, productId, name), json);
        }
        editor.apply();
    }

    /** Clears saved calibration for the controller (clears shared model key only when descriptor is absent). */
    public static void clear(Context context, int vendorId, int productId, String name, String descriptor) {
        if (context == null) {
            return;
        }
        SharedPreferences.Editor editor = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit();
        if (descriptor != null && !descriptor.trim().isEmpty()) {
            editor.remove(storageKey(vendorId, productId, name, descriptor));
        } else {
            editor.remove(ControllerButtonMap.deviceKey(vendorId, productId, name));
        }
        editor.apply();
    }

    public String toJsonString() {
        try {
            JSONObject root = new JSONObject();
            root.put("v", 1);
            root.put("lx", leftX.toJson());
            root.put("ly", leftY.toJson());
            root.put("rx", rightX.toJson());
            root.put("ry", rightY.toJson());
            return root.toString();
        } catch (JSONException e) {
            return null;
        }
    }

    public static GamepadStickCalibration parseJson(String raw) {
        if (raw == null || raw.isEmpty()) {
            return IDENTITY;
        }
        try {
            JSONObject root = new JSONObject(raw);
            return new GamepadStickCalibration(
                    Axis.fromJson(root.optJSONObject("lx")),
                    Axis.fromJson(root.optJSONObject("ly")),
                    Axis.fromJson(root.optJSONObject("rx")),
                    Axis.fromJson(root.optJSONObject("ry")));
        } catch (JSONException e) {
            return IDENTITY;
        }
    }

    /**
     * Stateful sampler used by the calibration wizard to average a bounded settled resting window
     * and record full-circle outer min/max bounds for both analog sticks.
     */
    public static final class Sampler {
        private static final int CENTER_WINDOW_SIZE = 16;
        /** Motion jump above this resets the resting window so wake-up/nudge movement never poisons center. */
        private static final float SETTLE_DELTA_THRESHOLD = 0.08f;

        private final float[] winLx = new float[CENTER_WINDOW_SIZE];
        private final float[] winLy = new float[CENTER_WINDOW_SIZE];
        private final float[] winRx = new float[CENTER_WINDOW_SIZE];
        private final float[] winRy = new float[CENTER_WINDOW_SIZE];
        private int windowHead;
        private int centerSamples;
        private float lastRestLx, lastRestLy, lastRestRx, lastRestRy;
        private boolean hasLastRest;
        private float centerLx, centerLy, centerRx, centerRy;
        private boolean centerCaptured;

        private float minLx = 0f, maxLx = 0f;
        private float minLy = 0f, maxLy = 0f;
        private float minRx = 0f, maxRx = 0f;
        private float minRy = 0f, maxRy = 0f;
        private boolean rangeSampled;

        public void reset() {
            resetCenterWindow();
            hasLastRest = false;
            centerLx = centerLy = centerRx = centerRy = 0f;
            centerCaptured = false;
            minLx = maxLx = minLy = maxLy = 0f;
            minRx = maxRx = minRy = maxRy = 0f;
            rangeSampled = false;
        }

        private void resetCenterWindow() {
            windowHead = 0;
            centerSamples = 0;
        }

        /**
         * Adds a rest-position sample during Step 1 into a bounded settled window. Large stick
         * deflections or sudden movement reset the window so wake-up nudges never skew center.
         */
        public void addCenterSample(float lx, float ly, float rx, float ry) {
            if (!Float.isFinite(lx) || !Float.isFinite(ly) || !Float.isFinite(rx) || !Float.isFinite(ry)) {
                return;
            }
            float clx = clampUnit(lx);
            float cly = clampUnit(ly);
            float crx = clampUnit(rx);
            float cry = clampUnit(ry);
            if (Math.abs(clx) > MAX_CENTER_ABS || Math.abs(cly) > MAX_CENTER_ABS
                    || Math.abs(crx) > MAX_CENTER_ABS || Math.abs(cry) > MAX_CENTER_ABS) {
                resetCenterWindow();
                hasLastRest = false;
                return;
            }
            if (hasLastRest && (Math.abs(clx - lastRestLx) > SETTLE_DELTA_THRESHOLD
                    || Math.abs(cly - lastRestLy) > SETTLE_DELTA_THRESHOLD
                    || Math.abs(crx - lastRestRx) > SETTLE_DELTA_THRESHOLD
                    || Math.abs(cry - lastRestRy) > SETTLE_DELTA_THRESHOLD)) {
                resetCenterWindow();
            }
            lastRestLx = clx;
            lastRestLy = cly;
            lastRestRx = crx;
            lastRestRy = cry;
            hasLastRest = true;

            winLx[windowHead] = clx;
            winLy[windowHead] = cly;
            winRx[windowHead] = crx;
            winRy[windowHead] = cry;
            windowHead = (windowHead + 1) % CENTER_WINDOW_SIZE;
            if (centerSamples < CENTER_WINDOW_SIZE) {
                centerSamples++;
            }
            double sumLx = 0.0, sumLy = 0.0, sumRx = 0.0, sumRy = 0.0;
            for (int i = 0; i < centerSamples; i++) {
                sumLx += winLx[i];
                sumLy += winLy[i];
                sumRx += winRx[i];
                sumRy += winRy[i];
            }
            centerLx = clampCenter((float) (sumLx / centerSamples));
            centerLy = clampCenter((float) (sumLy / centerSamples));
            centerRx = clampCenter((float) (sumRx / centerSamples));
            centerRy = clampCenter((float) (sumRy / centerSamples));
        }

        /** Locks the averaged rest center and seeds outer range tracking at that center. */
        public void commitCenter(float fallbackLx, float fallbackLy, float fallbackRx, float fallbackRy) {
            if (centerSamples == 0) {
                centerLx = clampCenter(fallbackLx);
                centerLy = clampCenter(fallbackLy);
                centerRx = clampCenter(fallbackRx);
                centerRy = clampCenter(fallbackRy);
            }
            centerCaptured = true;
            minLx = maxLx = centerLx;
            minLy = maxLy = centerLy;
            minRx = maxRx = centerRx;
            minRy = maxRy = centerRy;
            rangeSampled = false;
        }

        /** Updates min/max outer range envelopes during Step 2 (full-circle sweep). */
        public void addRangeSample(float lx, float ly, float rx, float ry) {
            if (!centerCaptured) {
                return;
            }
            if (Float.isFinite(lx)) {
                float v = clampUnit(lx);
                if (v < minLx) minLx = v;
                if (v > maxLx) maxLx = v;
            }
            if (Float.isFinite(ly)) {
                float v = clampUnit(ly);
                if (v < minLy) minLy = v;
                if (v > maxLy) maxLy = v;
            }
            if (Float.isFinite(rx)) {
                float v = clampUnit(rx);
                if (v < minRx) minRx = v;
                if (v > maxRx) maxRx = v;
            }
            if (Float.isFinite(ry)) {
                float v = clampUnit(ry);
                if (v < minRy) minRy = v;
                if (v > maxRy) maxRy = v;
            }
            rangeSampled = true;
        }

        public boolean isCenterCaptured() { return centerCaptured; }
        public int centerSampleCount() { return centerSamples; }
        public float centerLx() { return centerLx; }
        public float centerLy() { return centerLy; }
        public float centerRx() { return centerRx; }
        public float centerRy() { return centerRy; }
        public float minLx() { return minLx; }
        public float maxLx() { return maxLx; }
        public float minLy() { return minLy; }
        public float maxLy() { return maxLy; }
        public float minRx() { return minRx; }
        public float maxRx() { return maxRx; }
        public float minRy() { return minRy; }
        public float maxRy() { return maxRy; }

        /**
         * Builds the final {@link GamepadStickCalibration}. Any axis not swept past
         * {@link #MIN_HALF_SPAN} from center keeps full {@code [-1, 1]} outer reach while still
         * preserving its calibrated center so single-stick calibration never distorts the other stick.
         */
        public GamepadStickCalibration build() {
            return new GamepadStickCalibration(
                    buildAxis(centerLx, minLx, maxLx, rangeSampled),
                    buildAxis(centerLy, minLy, maxLy, rangeSampled),
                    buildAxis(centerRx, minRx, maxRx, rangeSampled),
                    buildAxis(centerRy, minRy, maxRy, rangeSampled));
        }

        private static Axis buildAxis(float center, float measuredMin, float measuredMax, boolean useRange) {
            float lo = (useRange && (center - measuredMin) >= MIN_HALF_SPAN) ? measuredMin : -1f;
            float hi = (useRange && (measuredMax - center) >= MIN_HALF_SPAN) ? measuredMax : 1f;
            return new Axis(center, lo, hi);
        }
    }

    private static float clampCenter(float v) {
        return finiteInRange(v, -MAX_CENTER_ABS, MAX_CENTER_ABS, 0f);
    }

    private static float clampUnit(float v) {
        if (!Float.isFinite(v)) {
            return 0f;
        }
        return Math.max(-1f, Math.min(1f, v));
    }

    private static float finiteInRange(float value, float min, float max, float fallback) {
        if (!Float.isFinite(value)) {
            return fallback;
        }
        return Math.max(min, Math.min(max, value));
    }
}
