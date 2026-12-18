/**
 * Stateless decoder for raw Steam Controller haptic reports ({@code 0x80} rumble, {@code 0x81}
 * pulse, {@code 0x82} command), delegating to {@code nightjar_policy::controller::steam_haptics}
 * via {@link com.limelight.nvstream.jni.NightjarInputJni#decodeSteamHaptic(byte[], int[])} with
 * a pure-Java parity fallback only when {@code nightjar_core} is unavailable in host JVM tests.
 */
package com.limelight.binding.input.haptics;

import com.limelight.nvstream.jni.NightjarInputJni;
import com.limelight.nvstream.jni.NightjarJni;

import java.util.Arrays;

public final class SteamHapticsDecoder {
    /** Output buffer length for {@link #decode(byte[], int[])}. */
    public static final int OUT_LEN = 7;

    /** Output indices in the 7-int decode buffer. */
    public static final int IDX_KIND = 0;
    public static final int IDX_SIDES = 1;
    public static final int IDX_LOW = 2;
    public static final int IDX_HIGH = 3;
    public static final int IDX_MOTOR_HOLD_MS = 4;
    public static final int IDX_DEVICE_AMPLITUDE = 5;
    public static final int IDX_DEVICE_DURATION_MS = 6;

    /** Decoded event kinds matching {@code policy_input/haptics_sensor.rs}. */
    public static final int KIND_IGNORE = 0;
    public static final int KIND_STOP = 1;
    public static final int KIND_TICK = 2;
    public static final int KIND_CLICK = 3;
    public static final int KIND_PULSE = 4;
    public static final int KIND_CONTINUOUS = 5;

    /** Addressed side bitmask constants. */
    public static final int SIDE_LEFT = 1;
    public static final int SIDE_RIGHT = 2;

    /** Hold and pulse constants matching {@code steam_haptics.rs}. */
    public static final int MIN_MOTOR_HOLD_MS = 50;
    public static final int CLICK_MOTOR_HOLD_MS = 150;
    public static final int RUMBLE_TIMEOUT_MS = 200;
    public static final int MAX_HOLD_MS = 10_000;
    public static final int DEVICE_TICK_MS = 10;
    public static final int DEVICE_CLICK_MS = 18;
    public static final int DEVICE_MIN_PULSE_MS = 12;
    public static final long DEVICE_SHORT_PULSE_MAX_US = 80_000L;

    private SteamHapticsDecoder() {}

    /**
     * Decodes {@code report} into {@code out} ({@value #OUT_LEN} ints) and returns the event kind.
     */
    public static int decode(byte[] report, int[] out) {
        if (report == null || report.length == 0 || out == null || out.length < OUT_LEN) {
            if (out != null) {
                Arrays.fill(out, 0);
            }
            return KIND_IGNORE;
        }
        if (NightjarJni.isAvailable()) {
            try {
                return NightjarInputJni.decodeSteamHaptic(report, out);
            } catch (LinkageError ignored) {
                // Fall through to pure-Java fallback when nightjar_core is absent in unit tests.
            }
        }
        return decodeFallback(report, out);
    }

    /** Pure-Java parity implementation matching {@code steam_haptics.rs} verbatim. */
    public static int decodeFallback(byte[] report, int[] out) {
        if (report == null || report.length == 0 || out == null || out.length < OUT_LEN) {
            if (out != null) {
                Arrays.fill(out, 0);
            }
            return KIND_IGNORE;
        }
        int reportId = report[0] & 0xFF;
        if (reportId == 0x80 && report.length >= 10) {
            int low = le16(report, 4);
            int high = le16(report, 7);
            if (low == 0 && high == 0) {
                return write(out, KIND_STOP, SIDE_LEFT | SIDE_RIGHT, 0, 0, 0, 0, 0);
            }
            int amp = u16ToAmplitude(Math.max(low, high));
            return write(out, KIND_CONTINUOUS, SIDE_LEFT | SIDE_RIGHT, low, high,
                    RUMBLE_TIMEOUT_MS, amp, RUMBLE_TIMEOUT_MS);
        }
        if (reportId == 0x81 && report.length >= 8) {
            int mask = sides(0x81, report[1] & 0xFF);
            if (mask == 0) {
                return clear(out);
            }
            long on = le16(report, 2);
            long off = le16(report, 4);
            long repeat = le16(report, 6);
            if (repeat == 0L || on == 0L) {
                return write(out, KIND_STOP, mask, 0, 0, 0, 0, 0);
            }
            long period = on + off;
            int mag = (int) ((on * 65535L) / period);
            long trainUs = repeat * period;
            int motorHoldMs = (int) clampLong(trainUs / 1000L, MIN_MOTOR_HOLD_MS, MAX_HOLD_MS);
            int low = (mask & SIDE_LEFT) != 0 ? mag : 0;
            int high = (mask & SIDE_RIGHT) != 0 ? mag : 0;
            int amp = u16ToAmplitude(Math.max(mag, 1));
            if (trainUs <= DEVICE_SHORT_PULSE_MAX_US) {
                int durMs = (int) clampLong((trainUs + 999L) / 1000L, DEVICE_MIN_PULSE_MS, 80L);
                return write(out, KIND_PULSE, mask, low, high, motorHoldMs, amp, durMs);
            }
            int holdMs = (int) clampLong(trainUs / 1000L, 80L, MAX_HOLD_MS);
            return write(out, KIND_CONTINUOUS, mask, low, high, motorHoldMs, amp, holdMs);
        }
        if (reportId == 0x82 && report.length >= 4) {
            int mask = sides(0x82, report[1] & 0xFF);
            if (mask == 0) {
                return clear(out);
            }
            int command = report[2] & 0xFF;
            int gainDb = report[3]; // signed byte
            if (command == 0) {
                return write(out, KIND_STOP, mask, 0, 0, 0, 0, 0);
            }
            if (command == 1 || command == 2) {
                int mag = magnitudeFromDb(gainDb);
                if (mag == 0) {
                    return write(out, KIND_STOP, mask, 0, 0, 0, 0, 0);
                }
                int low = (mask & SIDE_LEFT) != 0 ? mag : 0;
                int high = (mask & SIDE_RIGHT) != 0 ? mag : 0;
                int kind = command == 1 ? KIND_TICK : KIND_CLICK;
                int durMs = command == 1 ? DEVICE_TICK_MS : DEVICE_CLICK_MS;
                return write(out, kind, mask, low, high, CLICK_MOTOR_HOLD_MS, u16ToAmplitude(mag), durMs);
            }
            if (command >= 3 && command <= 5) {
                int mag = magnitudeFromDb(gainDb);
                if (mag == 0) {
                    return write(out, KIND_STOP, mask, 0, 0, 0, 0, 0);
                }
                int low = (mask & SIDE_LEFT) != 0 ? mag : 0;
                int high = (mask & SIDE_RIGHT) != 0 ? mag : 0;
                return write(out, KIND_CONTINUOUS, mask, low, high, MAX_HOLD_MS, u16ToAmplitude(mag), MAX_HOLD_MS);
            }
            return clear(out);
        }
        return clear(out);
    }

    private static int clear(int[] out) {
        return write(out, KIND_IGNORE, 0, 0, 0, 0, 0, 0);
    }

    private static int write(int[] out, int kind, int sides, int low, int high,
                             int motorHoldMs, int deviceAmp, int deviceDurMs) {
        out[IDX_KIND] = kind;
        out[IDX_SIDES] = sides;
        out[IDX_LOW] = low;
        out[IDX_HIGH] = high;
        out[IDX_MOTOR_HOLD_MS] = motorHoldMs;
        out[IDX_DEVICE_AMPLITUDE] = deviceAmp;
        out[IDX_DEVICE_DURATION_MS] = deviceDurMs;
        return kind;
    }

    private static int le16(byte[] report, int offset) {
        return (report[offset] & 0xFF) | ((report[offset + 1] & 0xFF) << 8);
    }

    private static int sides(int reportId, int side) {
        if (side == 2) return SIDE_LEFT | SIDE_RIGHT;
        if (side == 0 || side == 1) {
            return ((reportId == 0x82) == (side == 0)) ? SIDE_LEFT : SIDE_RIGHT;
        }
        return 0;
    }

    private static int magnitudeFromDb(int gainDb) {
        if (gainDb >= 0) {
            return 0xFFFF;
        }
        long rounded = Math.round(65535.0 * Math.pow(10.0, gainDb / 20.0));
        return (int) clampLong(rounded, 0L, 0xFFFFL);
    }

    private static int u16ToAmplitude(int mag) {
        if (mag <= 0) {
            return 0;
        }
        long amp = (mag * 255L + 32_767L) / 65_535L;
        return (int) clampLong(amp, 1L, 255L);
    }

    private static long clampLong(long value, long min, long max) {
        return value < min ? min : Math.min(value, max);
    }
}
