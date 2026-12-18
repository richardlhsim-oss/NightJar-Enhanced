/**
 * Android 16.1+ (API 36.1 / BAKLAVA_1) native physical keyboard capture helper for both
 * primary activity windows and external-display presentation windows, with safe no-op fallback
 * on Android 7.1–16.0.
 *
 * Adapted from Moonlight V+ (https://github.com/qiin2333/moonlight-vplus, PR #866, GPL-3.0).
 */
package com.limelight.binding.input;

import android.annotation.SuppressLint;
import android.os.Build;
import android.view.Window;
import android.view.WindowManager;

import com.limelight.LimeLog;

import java.lang.reflect.Method;

/**
 * Coordinates Android 16.1+ {@code WindowManager.LayoutParams#setKeyboardCaptureEnabled(boolean)}
 * across main and external display windows while keeping Android 7.1–16.0 completely untouched.
 */
public final class PhysicalKeyboardCapture {
    private static final int BAKLAVA_SDK_INT = 36;
    private static final int BAKLAVA_1_SDK_INT_FULL = 3600001;

    private PhysicalKeyboardCapture() {
    }

    /** Returns true when the running OS supports Android 16.1+ native physical keyboard capture. */
    public static boolean isNativeCaptureSupported() {
        return isNativeCaptureSupported(Build.VERSION.SDK_INT, sdkIntFull());
    }

    /** Testable API-level gate for Android 16.1 (API 36.1 / BAKLAVA_1) and later. */
    public static boolean isNativeCaptureSupported(int sdkInt, int sdkIntFull) {
        if (sdkInt > BAKLAVA_SDK_INT) {
            return true;
        }
        return sdkInt == BAKLAVA_SDK_INT && sdkIntFull >= BAKLAVA_1_SDK_INT_FULL;
    }

    @SuppressLint("InlinedApi")
    private static int sdkIntFull() {
        if (Build.VERSION.SDK_INT < BAKLAVA_SDK_INT) {
            return Build.VERSION.SDK_INT * 100000;
        }
        try {
            return Build.VERSION.SDK_INT_FULL;
        } catch (LinkageError ignored) {
            return Build.VERSION.SDK_INT * 100000;
        }
    }

    /**
     * Applies native keyboard capture to {@code mainWindow} and, when present, {@code externalWindow}
     * (such as an external-display {@code Presentation} window).
     *
     * @return {@code true} if native keyboard capture was applied to at least one window.
     */
    public static boolean applyToWindows(Window mainWindow, Window externalWindow, boolean enabled) {
        if (!isNativeCaptureSupported()) {
            return false;
        }
        boolean applied = applyToWindowUnchecked(mainWindow, enabled);
        if (externalWindow != null && externalWindow != mainWindow) {
            applied |= applyToWindowUnchecked(externalWindow, enabled);
        }
        return applied;
    }

    /**
     * Applies native keyboard capture to a single {@link Window} on API 36.1+.
     * Safe no-op on Android 7.1–16.0 or when {@code window} is null.
     */
    public static boolean applyToWindow(Window window, boolean enabled) {
        if (!isNativeCaptureSupported()) {
            return false;
        }
        return applyToWindowUnchecked(window, enabled);
    }

    /**
     * Queries whether {@code window} currently reports keyboard capture active on API 36.1+.
     */
    @SuppressLint("NewApi")
    public static boolean hasKeyboardCapture(Window window) {
        if (!isNativeCaptureSupported() || window == null) {
            return false;
        }
        WindowManager.LayoutParams params = window.getAttributes();
        if (params == null) {
            return false;
        }
        try {
            return params.hasKeyboardCapture();
        } catch (LinkageError ignored) {
            return invokeBooleanGetter(params, "hasKeyboardCapture");
        } catch (RuntimeException e) {
            LimeLog.warning("PhysicalKeyboardCapture: hasKeyboardCapture failed: " + e.getMessage());
            return false;
        }
    }

    @SuppressLint("NewApi")
    private static boolean applyToWindowUnchecked(Window window, boolean enabled) {
        if (window == null) {
            return false;
        }
        WindowManager.LayoutParams params = window.getAttributes();
        if (params == null) {
            return false;
        }
        boolean set;
        try {
            params.setKeyboardCaptureEnabled(enabled);
            set = true;
        } catch (LinkageError ignored) {
            set = invokeBooleanSetter(params, "setKeyboardCaptureEnabled", enabled);
        } catch (RuntimeException e) {
            LimeLog.warning("PhysicalKeyboardCapture: setKeyboardCaptureEnabled failed: " + e.getMessage());
            return false;
        }
        if (set) {
            try {
                window.setAttributes(params);
            } catch (RuntimeException e) {
                LimeLog.warning("PhysicalKeyboardCapture: setAttributes failed: " + e.getMessage());
                return false;
            }
        }
        return set;
    }

    private static boolean invokeBooleanSetter(Object target, String methodName, boolean value) {
        try {
            Method method = target.getClass().getMethod(methodName, boolean.class);
            method.invoke(target, value);
            return true;
        } catch (ReflectiveOperationException ignored) {
            return false;
        }
    }

    private static boolean invokeBooleanGetter(Object target, String methodName) {
        try {
            Method method = target.getClass().getMethod(methodName);
            Object result = method.invoke(target);
            return Boolean.TRUE.equals(result);
        } catch (ReflectiveOperationException ignored) {
            return false;
        }
    }
}
