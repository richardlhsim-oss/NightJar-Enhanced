/**
 * Lightweight EGL14 HDR10 (BT.2020 / SMPTE ST 2084 PQ) calibration pattern {@link SurfaceView}.
 *
 * <p>Android {@code Window.setColorMode(COLOR_MODE_HDR)} only exists on Android 14+ (API 34),
 * so plain HWUI {@link android.view.View} drawing leaves Android 9–13 TVs (including NVIDIA
 * Shield TV on Android 11) in SDR mode. Presenting a 10-bit {@code R10G10B10A2} (or
 * {@code RGBA16F}) EGL window surface with {@code EGL_EXT_gl_colorspace_bt2020_pq} plus
 * SMPTE 2086 / CTA-861.3 static metadata signals true HDR10 PQ to SurfaceFlinger and connected
 * HDMI displays while rendering exact PQ gray patches via {@code glScissor} + {@code glClear}.
 */
package com.limelight.ui;

import android.content.Context;
import android.graphics.Rect;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLContext;
import android.opengl.EGLDisplay;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.util.AttributeSet;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

import com.limelight.LimeLog;
import com.limelight.utils.HdrCalibrationStore;

public class HdrCalibrationSurfaceView extends SurfaceView implements SurfaceHolder.Callback {
    /** Lifecycle callbacks notifying the host activity when HDR10 PQ output activates or falls back. */
    public interface HdrSurfaceListener {
        void onHdrSurfaceReady();
        void onHdrSurfaceUnavailable(String reason);
    }

    /** OpenGL ES bottom-left origin scissor rectangle in surface pixels. */
    public static final class ScissorRect {
        public final int x;
        public final int y;
        public final int width;
        public final int height;

        public ScissorRect(int x, int y, int width, int height) {
            this.x = x;
            this.y = y;
            this.width = width;
            this.height = height;
        }

        public boolean isEmpty() {
            return width <= 0 || height <= 0;
        }
    }

    static final int EGL_OPENGL_ES3_BIT_KHR = 0x0040;
    static final int EGL_GL_COLORSPACE_KHR = 0x309D;
    static final int EGL_GL_COLORSPACE_BT2020_PQ_EXT = 0x3340;
    static final int EGL_COLOR_COMPONENT_TYPE_EXT = 0x3339;
    static final int EGL_COLOR_COMPONENT_TYPE_FLOAT_EXT = 0x333B;

    static final String EXT_BT2020_PQ = "EGL_EXT_gl_colorspace_bt2020_pq";
    static final String EXT_PIXEL_FORMAT_FLOAT = "EGL_EXT_pixel_format_float";
    static final String EXT_SMPTE2086_METADATA = "EGL_EXT_surface_SMPTE2086_metadata";
    static final String EXT_CTA861_3_METADATA = "EGL_EXT_surface_CTA861_3_metadata";

    static final int EGL_METADATA_SCALING_EXT = 50000;
    static final int EGL_SMPTE2086_DISPLAY_PRIMARY_RX_EXT = 0x3341;
    static final int EGL_SMPTE2086_DISPLAY_PRIMARY_RY_EXT = 0x3342;
    static final int EGL_SMPTE2086_DISPLAY_PRIMARY_GX_EXT = 0x3343;
    static final int EGL_SMPTE2086_DISPLAY_PRIMARY_GY_EXT = 0x3344;
    static final int EGL_SMPTE2086_DISPLAY_PRIMARY_BX_EXT = 0x3345;
    static final int EGL_SMPTE2086_DISPLAY_PRIMARY_BY_EXT = 0x3346;
    static final int EGL_SMPTE2086_WHITE_POINT_X_EXT = 0x3347;
    static final int EGL_SMPTE2086_WHITE_POINT_Y_EXT = 0x3348;
    static final int EGL_SMPTE2086_MAX_LUMINANCE_EXT = 0x3349;
    static final int EGL_SMPTE2086_MIN_LUMINANCE_EXT = 0x334A;
    static final int EGL_CTA861_3_MAX_CONTENT_LIGHT_LEVEL_EXT = 0x3360;
    static final int EGL_CTA861_3_MAX_FRAME_AVERAGE_LEVEL_EXT = 0x3361;

    // BT.2020 primaries + D65 white point scaled by EGL_METADATA_SCALING_EXT (50000),
    // with 0.0001..4000 nit mastering headroom matching the calibration wizard range.
    static final int BT2020_RED_X = 35400;
    static final int BT2020_RED_Y = 14600;
    static final int BT2020_GREEN_X = 8500;
    static final int BT2020_GREEN_Y = 39850;
    static final int BT2020_BLUE_X = 6550;
    static final int BT2020_BLUE_Y = 2300;
    static final int D65_WHITE_X = 15635;
    static final int D65_WHITE_Y = 16450;
    static final int CALIBRATION_MAX_LUMINANCE_NITS = 4000;
    static final int CALIBRATION_MAX_FALL_NITS = 2000;
    static final int CALIBRATION_MIN_LUMINANCE_SCALED = 5; // 0.0001 nits * 50000

    private static final int MAX_CONFIG_CANDIDATES = 16;

    private static final class ConfigAttempt {
        final boolean es3;
        final boolean floatFormat;
        final int alphaBits;
        final int minChannelBits;
        final String label;

        ConfigAttempt(boolean es3, boolean floatFormat, int alphaBits, int minChannelBits, String label) {
            this.es3 = es3;
            this.floatFormat = floatFormat;
            this.alphaBits = alphaBits;
            this.minChannelBits = minChannelBits;
            this.label = label;
        }
    }

    private static final ConfigAttempt[] CONFIG_ATTEMPTS = {
            new ConfigAttempt(true, false, 2, 10, "R10G10B10A2/ES3"),
            new ConfigAttempt(true, false, 0, 10, "R10G10B10/ES3"),
            new ConfigAttempt(true, true, 16, 16, "RGBA16F/ES3"),
            new ConfigAttempt(false, false, 2, 10, "R10G10B10A2/ES2"),
            new ConfigAttempt(false, true, 16, 16, "RGBA16F/ES2"),
    };

    private HdrSurfaceListener listener;
    private HdrCalibrationStore.PatternState state;
    private int hudBottomInsetPx;
    private int surfaceWidth;
    private int surfaceHeight;

    private EGLDisplay eglDisplay = EGL14.EGL_NO_DISPLAY;
    private EGLContext eglContext = EGL14.EGL_NO_CONTEXT;
    private EGLSurface eglSurface = EGL14.EGL_NO_SURFACE;
    private boolean eglInitialized;
    private boolean eglReady;
    private boolean readyNotified;
    private boolean renderScheduled;
    private final Runnable renderRunnable = () -> {
        renderScheduled = false;
        renderNow();
    };

    public HdrCalibrationSurfaceView(Context context) {
        super(context);
        init();
    }

    public HdrCalibrationSurfaceView(Context context, AttributeSet attrs) {
        super(context, attrs);
        init();
    }

    public HdrCalibrationSurfaceView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        init();
    }

    private void init() {
        getHolder().addCallback(this);
    }

    /** Registers callbacks for HDR10 PQ surface readiness and fallback notification. */
    public void setHdrSurfaceListener(HdrSurfaceListener listener) {
        this.listener = listener;
    }

    /** Returns true while an active BT.2020 PQ EGL window surface is ready for drawing. */
    public boolean isHdrSurfaceActive() {
        return eglReady;
    }

    /** Reserves bottom pixels occupied by the HUD so the clip square stays unobstructed. */
    public void setHudBottomInsetPx(int insetPx) {
        int clamped = Math.max(0, insetPx);
        if (this.hudBottomInsetPx == clamped) return;
        this.hudBottomInsetPx = clamped;
        scheduleRender();
    }

    /** Updates the active calibration pattern levels and redraws the PQ surface if ready. */
    public void setPatternState(HdrCalibrationStore.PatternState state) {
        this.state = state;
        scheduleRender();
    }

    /** Alias for {@link #setPatternState(HdrCalibrationStore.PatternState)}. */
    public void setPattern(HdrCalibrationStore.PatternState state) {
        setPatternState(state);
    }

    /** Returns true if {@code extensions} contains {@code extension} as a space-delimited token. */
    public static boolean hasEglExtension(String extensions, String extension) {
        if (extensions == null || extension == null || extension.isEmpty()) return false;
        int start = 0;
        int len = extensions.length();
        while (start < len) {
            int space = extensions.indexOf(' ', start);
            int end = space < 0 ? len : space;
            if (end - start == extension.length()
                    && extensions.regionMatches(start, extension, 0, extension.length())) {
                return true;
            }
            start = end + 1;
        }
        return false;
    }

    /** Returns true when the EGL implementation exposes {@code EGL_EXT_gl_colorspace_bt2020_pq}. */
    public static boolean supportsBt2020Pq(String eglExtensions) {
        return hasEglExtension(eglExtensions, EXT_BT2020_PQ);
    }

    /** Returns true when the EGL implementation exposes {@code EGL_EXT_pixel_format_float}. */
    public static boolean supportsFloatConfigs(String eglExtensions) {
        return hasEglExtension(eglExtensions, EXT_PIXEL_FORMAT_FLOAT);
    }

    /** Clamps a normalized ST 2084 PQ signal to {@code [0.0, 1.0]}, mapping NaN/negative to 0. */
    public static float clampPq(float pq) {
        if (!Float.isFinite(pq) || pq <= 0f) return 0f;
        return Math.min(1f, pq);
    }

    /** Converts a 10-bit ST 2084 PQ code ({@code 0..=1023}) to a clamped {@code [0.0, 1.0]} value. */
    public static float pq10ToChannel(int pq10) {
        int clamped = Math.max(0, Math.min(1023, pq10));
        return clamped / 1023.0f;
    }

    /** Extracts the clamped normalized ST 2084 PQ channel value from a calibration sample. */
    public static float pqChannel(HdrCalibrationStore.Sample sample) {
        if (sample == null) return 0f;
        if (Float.isFinite(sample.pq)) {
            return clampPq(sample.pq);
        }
        return pq10ToChannel(sample.pq10);
    }

    /**
     * Converts a top-left Android view {@link Rect} inside a {@code surfaceWidth x surfaceHeight}
     * surface to an OpenGL ES bottom-left {@code glScissor} rectangle, clamped to surface bounds.
     */
    public static ScissorRect toGlScissor(Rect rect, int surfaceWidth, int surfaceHeight) {
        if (rect == null || surfaceWidth <= 0 || surfaceHeight <= 0) {
            return new ScissorRect(0, 0, 0, 0);
        }
        int left = Math.max(0, Math.min(surfaceWidth, rect.left));
        int right = Math.max(left, Math.min(surfaceWidth, rect.right));
        int top = Math.max(0, Math.min(surfaceHeight, rect.top));
        int bottom = Math.max(top, Math.min(surfaceHeight, rect.bottom));
        return new ScissorRect(left, surfaceHeight - bottom, right - left, bottom - top);
    }

    /** Computes GL scissor rectangles ({@code [outer, inner]}) matching {@link HdrCalibrationPatternView}. */
    public static ScissorRect[] computeScissorRects(
            int surfaceWidth, int surfaceHeight, int hudBottomInsetPx, boolean fullFrame) {
        HdrCalibrationPatternView.PatternRects rects =
                HdrCalibrationPatternView.computeRects(surfaceWidth, surfaceHeight, hudBottomInsetPx, fullFrame);
        return new ScissorRect[] {
                toGlScissor(rects.outer, surfaceWidth, surfaceHeight),
                toGlScissor(rects.inner, surfaceWidth, surfaceHeight),
        };
    }

    /** Returns the EGL window surface attribute list selecting BT.2020 ST 2084 PQ colorspace. */
    public static int[] windowSurfaceAttribs() {
        return new int[] {
                EGL_GL_COLORSPACE_KHR, EGL_GL_COLORSPACE_BT2020_PQ_EXT,
                EGL14.EGL_NONE,
        };
    }

    /** Builds the {@code eglChooseConfig} attribute list for one 10-bit fixed or 16-bit float tier. */
    static int[] configAttribs(boolean es3, boolean floatFormat, int alphaBits) {
        int renderable = es3 ? EGL_OPENGL_ES3_BIT_KHR : EGL14.EGL_OPENGL_ES2_BIT;
        int colorBits = floatFormat ? 16 : 10;
        if (floatFormat) {
            return new int[] {
                    EGL14.EGL_RENDERABLE_TYPE, renderable,
                    EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                    EGL14.EGL_RED_SIZE, colorBits,
                    EGL14.EGL_GREEN_SIZE, colorBits,
                    EGL14.EGL_BLUE_SIZE, colorBits,
                    EGL14.EGL_ALPHA_SIZE, alphaBits,
                    EGL_COLOR_COMPONENT_TYPE_EXT, EGL_COLOR_COMPONENT_TYPE_FLOAT_EXT,
                    EGL14.EGL_NONE,
            };
        }
        return new int[] {
                EGL14.EGL_RENDERABLE_TYPE, renderable,
                EGL14.EGL_SURFACE_TYPE, EGL14.EGL_WINDOW_BIT,
                EGL14.EGL_RED_SIZE, colorBits,
                EGL14.EGL_GREEN_SIZE, colorBits,
                EGL14.EGL_BLUE_SIZE, colorBits,
                EGL14.EGL_ALPHA_SIZE, alphaBits,
                EGL14.EGL_NONE,
        };
    }

    /** Returns SMPTE 2086 (attr, value) pairs for BT.2020 / D65 calibration headroom (0.0001..4000 nits). */
    public static int[][] smpte2086MetadataAttribs() {
        return new int[][] {
                {EGL_SMPTE2086_DISPLAY_PRIMARY_RX_EXT, BT2020_RED_X},
                {EGL_SMPTE2086_DISPLAY_PRIMARY_RY_EXT, BT2020_RED_Y},
                {EGL_SMPTE2086_DISPLAY_PRIMARY_GX_EXT, BT2020_GREEN_X},
                {EGL_SMPTE2086_DISPLAY_PRIMARY_GY_EXT, BT2020_GREEN_Y},
                {EGL_SMPTE2086_DISPLAY_PRIMARY_BX_EXT, BT2020_BLUE_X},
                {EGL_SMPTE2086_DISPLAY_PRIMARY_BY_EXT, BT2020_BLUE_Y},
                {EGL_SMPTE2086_WHITE_POINT_X_EXT, D65_WHITE_X},
                {EGL_SMPTE2086_WHITE_POINT_Y_EXT, D65_WHITE_Y},
                {EGL_SMPTE2086_MAX_LUMINANCE_EXT, CALIBRATION_MAX_LUMINANCE_NITS * EGL_METADATA_SCALING_EXT},
                {EGL_SMPTE2086_MIN_LUMINANCE_EXT, CALIBRATION_MIN_LUMINANCE_SCALED},
        };
    }

    /** Returns CTA-861.3 (attr, value) pairs matching calibration headroom (MaxCLL 4000, MaxFALL 2000 nits). */
    public static int[][] cta8613MetadataAttribs() {
        return new int[][] {
                {EGL_CTA861_3_MAX_CONTENT_LIGHT_LEVEL_EXT, CALIBRATION_MAX_LUMINANCE_NITS * EGL_METADATA_SCALING_EXT},
                {EGL_CTA861_3_MAX_FRAME_AVERAGE_LEVEL_EXT, CALIBRATION_MAX_FALL_NITS * EGL_METADATA_SCALING_EXT},
        };
    }

    @Override
    public void surfaceCreated(SurfaceHolder holder) {
        teardownEgl();
        Surface surface = holder != null ? holder.getSurface() : null;
        initEgl(surface);
    }

    @Override
    public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
        surfaceWidth = width;
        surfaceHeight = height;
        renderNow();
    }

    @Override
    public void surfaceDestroyed(SurfaceHolder holder) {
        surfaceWidth = 0;
        surfaceHeight = 0;
        teardownEgl();
    }

    @Override
    protected void onDetachedFromWindow() {
        surfaceWidth = 0;
        surfaceHeight = 0;
        teardownEgl();
        super.onDetachedFromWindow();
    }

    void initEgl(Surface surface) {
        try {
            EGLDisplay display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
            if (isNoDisplay(display)) {
                failAndTeardown("No default EGL display");
                return;
            }
            int[] version = new int[2];
            if (!EGL14.eglInitialize(display, version, 0, version, 1)) {
                failAndTeardown("eglInitialize failed");
                return;
            }
            eglDisplay = display;
            eglInitialized = true;

            String eglExtensions = EGL14.eglQueryString(display, EGL14.EGL_EXTENSIONS);
            if (!supportsBt2020Pq(eglExtensions)) {
                failAndTeardown("Missing " + EXT_BT2020_PQ);
                return;
            }
            if (surface == null || !surface.isValid()) {
                failAndTeardown("Invalid output surface");
                return;
            }

            boolean allowFloat = supportsFloatConfigs(eglExtensions);
            EGLConfig[] configs = new EGLConfig[MAX_CONFIG_CANDIDATES];
            int[] numConfigs = new int[1];
            int[] surfaceAttribs = windowSurfaceAttribs();

            for (ConfigAttempt attempt : CONFIG_ATTEMPTS) {
                if (attempt.floatFormat && !allowFloat) continue;
                int[] attribs = configAttribs(attempt.es3, attempt.floatFormat, attempt.alphaBits);
                numConfigs[0] = 0;
                if (!EGL14.eglChooseConfig(display, attribs, 0, configs, 0, configs.length, numConfigs, 0)
                        || numConfigs[0] <= 0) {
                    continue;
                }
                int count = Math.min(numConfigs[0], configs.length);
                for (int i = 0; i < count; i++) {
                    EGLConfig config = configs[i];
                    if (config == null || !hasMinColorBits(display, config, attempt.minChannelBits)) {
                        continue;
                    }
                    int[] contextAttribs = {
                            EGL14.EGL_CONTEXT_CLIENT_VERSION, attempt.es3 ? 3 : 2,
                            EGL14.EGL_NONE,
                    };
                    EGLContext ctx = EGL14.eglCreateContext(display, config, EGL14.EGL_NO_CONTEXT, contextAttribs, 0);
                    if (isNoContext(ctx)) {
                        continue;
                    }
                    EGLSurface win = EGL14.eglCreateWindowSurface(display, config, surface, surfaceAttribs, 0);
                    if (isNoSurface(win)) {
                        EGL14.eglDestroyContext(display, ctx);
                        continue;
                    }
                    if (!EGL14.eglMakeCurrent(display, win, win, ctx)) {
                        EGL14.eglDestroySurface(display, win);
                        EGL14.eglDestroyContext(display, ctx);
                        continue;
                    }
                    eglContext = ctx;
                    eglSurface = win;
                    eglReady = true;
                    applyHdrMetadata(display, win, eglExtensions);
                    querySurfaceSizeIfUnset(display, win);
                    EGL14.eglMakeCurrent(
                            display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                    LimeLog.info("HDR calibration surface initialized: BT.2020 PQ (" + attempt.label + ")");
                    if (surfaceWidth > 0 && surfaceHeight > 0) {
                        renderNow();
                    }
                    return;
                }
            }
            failAndTeardown("No compatible 10-bit/16F BT.2020 PQ EGL config (0x"
                    + Integer.toHexString(EGL14.eglGetError()) + ")");
        } catch (RuntimeException | LinkageError e) {
            failAndTeardown(e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    private void querySurfaceSizeIfUnset(EGLDisplay display, EGLSurface surface) {
        if (surfaceWidth > 0 && surfaceHeight > 0) return;
        int[] dims = new int[2];
        if (EGL14.eglQuerySurface(display, surface, EGL14.EGL_WIDTH, dims, 0)
                && EGL14.eglQuerySurface(display, surface, EGL14.EGL_HEIGHT, dims, 1)
                && dims[0] > 0 && dims[1] > 0) {
            surfaceWidth = dims[0];
            surfaceHeight = dims[1];
        }
    }

    private static boolean hasMinColorBits(EGLDisplay display, EGLConfig config, int minBits) {
        int[] value = new int[1];
        for (int channel : new int[] {EGL14.EGL_RED_SIZE, EGL14.EGL_GREEN_SIZE, EGL14.EGL_BLUE_SIZE}) {
            if (!EGL14.eglGetConfigAttrib(display, config, channel, value, 0) || value[0] < minBits) {
                return false;
            }
        }
        return true;
    }

    private static void applyHdrMetadata(EGLDisplay display, EGLSurface surface, String eglExtensions) {
        if (hasEglExtension(eglExtensions, EXT_SMPTE2086_METADATA)) {
            boolean allOk = true;
            for (int[] pair : smpte2086MetadataAttribs()) {
                if (!EGL14.eglSurfaceAttrib(display, surface, pair[0], pair[1])) {
                    allOk = false;
                }
            }
            if (!allOk) {
                LimeLog.warning("HDR calibration SMPTE 2086 surface metadata partially rejected (0x"
                        + Integer.toHexString(EGL14.eglGetError()) + ")");
            }
        }
        if (hasEglExtension(eglExtensions, EXT_CTA861_3_METADATA)) {
            boolean allOk = true;
            for (int[] pair : cta8613MetadataAttribs()) {
                if (!EGL14.eglSurfaceAttrib(display, surface, pair[0], pair[1])) {
                    allOk = false;
                }
            }
            if (!allOk) {
                LimeLog.warning("HDR calibration CTA-861.3 surface metadata partially rejected (0x"
                        + Integer.toHexString(EGL14.eglGetError()) + ")");
            }
        }
    }

    private void scheduleRender() {
        if (!eglReady || surfaceWidth <= 0 || surfaceHeight <= 0 || renderScheduled) {
            return;
        }
        renderScheduled = true;
        postOnAnimation(renderRunnable);
    }

    private void renderNow() {
        if (!eglReady || surfaceWidth <= 0 || surfaceHeight <= 0) {
            return;
        }
        if (isNoDisplay(eglDisplay) || isNoSurface(eglSurface) || isNoContext(eglContext)) {
            return;
        }
        boolean swapped = false;
        try {
            if (!EGL14.eglMakeCurrent(eglDisplay, eglSurface, eglSurface, eglContext)) {
                int err = EGL14.eglGetError();
                if (err == EGL14.EGL_BAD_SURFACE) {
                    teardownEgl();
                } else {
                    failAndTeardown("eglMakeCurrent failed (0x" + Integer.toHexString(err) + ")");
                }
                return;
            }
            GLES20.glViewport(0, 0, surfaceWidth, surfaceHeight);
            GLES20.glDisable(GLES20.GL_DITHER);
            if (state == null) {
                GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
                GLES20.glClearColor(0f, 0f, 0f, 1f);
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
            } else {
                float surroundPq = pqChannel(state.surround);
                float outerPq = pqChannel(state.outerPatch);
                float innerPq = pqChannel(state.innerTarget);
                ScissorRect[] rects = computeScissorRects(
                        surfaceWidth, surfaceHeight, hudBottomInsetPx, state.fullFrame);

                GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
                GLES20.glClearColor(surroundPq, surroundPq, surroundPq, 1f);
                GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);

                GLES20.glEnable(GLES20.GL_SCISSOR_TEST);
                if (!rects[0].isEmpty()) {
                    GLES20.glScissor(rects[0].x, rects[0].y, rects[0].width, rects[0].height);
                    GLES20.glClearColor(outerPq, outerPq, outerPq, 1f);
                    GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
                }
                if (!rects[1].isEmpty()) {
                    GLES20.glScissor(rects[1].x, rects[1].y, rects[1].width, rects[1].height);
                    GLES20.glClearColor(innerPq, innerPq, innerPq, 1f);
                    GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
                }
                GLES20.glDisable(GLES20.GL_SCISSOR_TEST);
            }
            if (!EGL14.eglSwapBuffers(eglDisplay, eglSurface)) {
                int err = EGL14.eglGetError();
                if (err == EGL14.EGL_BAD_SURFACE) {
                    teardownEgl();
                } else {
                    failAndTeardown("eglSwapBuffers failed (0x" + Integer.toHexString(err) + ")");
                }
                return;
            }
            swapped = true;
        } catch (RuntimeException | LinkageError e) {
            failAndTeardown(e.getClass().getSimpleName() + ": " + e.getMessage());
        } finally {
            if (!isNoDisplay(eglDisplay) && eglInitialized) {
                try {
                    EGL14.eglMakeCurrent(
                            eglDisplay, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                } catch (RuntimeException | LinkageError ignored) {
                }
            }
        }
        if (swapped && eglReady && !readyNotified) {
            readyNotified = true;
            if (listener != null) {
                listener.onHdrSurfaceReady();
            }
        }
    }

    private void failAndTeardown(String reason) {
        teardownEgl();
        LimeLog.warning("HDR calibration PQ surface unavailable: " + reason);
        if (listener != null) {
            listener.onHdrSurfaceUnavailable(reason);
        }
    }

    void teardownEgl() {
        removeCallbacks(renderRunnable);
        renderScheduled = false;
        eglReady = false;
        readyNotified = false;
        EGLDisplay display = eglDisplay;
        EGLSurface surface = eglSurface;
        EGLContext context = eglContext;
        boolean initialized = eglInitialized;
        eglDisplay = EGL14.EGL_NO_DISPLAY;
        eglSurface = EGL14.EGL_NO_SURFACE;
        eglContext = EGL14.EGL_NO_CONTEXT;
        eglInitialized = false;
        if (!isNoDisplay(display) && initialized) {
            try {
                EGL14.eglMakeCurrent(
                        display, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_SURFACE, EGL14.EGL_NO_CONTEXT);
                if (!isNoSurface(surface)) {
                    EGL14.eglDestroySurface(display, surface);
                }
                if (!isNoContext(context)) {
                    EGL14.eglDestroyContext(display, context);
                }
                EGL14.eglTerminate(display);
                EGL14.eglReleaseThread();
            } catch (RuntimeException | LinkageError ignored) {
            }
        }
    }

    private static boolean isNoDisplay(EGLDisplay display) {
        return display == null || display.equals(EGL14.EGL_NO_DISPLAY);
    }

    private static boolean isNoContext(EGLContext context) {
        return context == null || context.equals(EGL14.EGL_NO_CONTEXT);
    }

    private static boolean isNoSurface(EGLSurface surface) {
        return surface == null || surface.equals(EGL14.EGL_NO_SURFACE);
    }
}
