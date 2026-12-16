package com.limelight.ui;

/** Bounded zoom/pan transform, in view pixels, with a matching inverse for absolute input. */
public final class DesktopViewport {
    private float width = 1, height = 1, scale = 1, x, y;
    public float scale() { return scale; }
    public float x() { return x; }
    public float y() { return y; }
    public float width() { return width; }
    public float height() { return height; }
    public boolean isTransformed() { return scale != 1f || x != 0f || y != 0f; }
    public void resize(float width, float height) {
        if (!(width > 0 && height > 0)) return;
        x *= width / this.width; y *= height / this.height;
        this.width = width; this.height = height; clamp();
    }
    public void reset() { scale = 1; x = y = 0; }
    // Lock to screen: where this view sits in the screen (left, top) and the screen's size; NaN while unlocked.
    private float screenLeft, screenTop, screenWidth = Float.NaN, screenHeight;
    /** Locked, the zoomed picture's edges stop at the screen's edges, so no black shows beside it while it is large enough. */
    public void lockToScreen(boolean locked, float left, float top, float width, float height) {
        screenLeft = left; screenTop = top; screenWidth = locked && width > 0 ? width : Float.NaN; screenHeight = height;
        clamp();
    }
    /** Where the pointer may go, in this view's pixels: the whole screen while locked, else the view. */
    public float pointerLeft() { return Float.isNaN(screenWidth) ? 0 : -screenLeft; }
    public float pointerTop() { return Float.isNaN(screenWidth) ? 0 : -screenTop; }
    public float pointerRight() { return Float.isNaN(screenWidth) ? width : screenWidth - screenLeft; }
    public float pointerBottom() { return Float.isNaN(screenWidth) ? height : screenHeight - screenTop; }
    public void zoom(float factor, float focusX, float focusY) {
        if (!Float.isFinite(factor) || factor <= 0 || !Float.isFinite(focusX) || !Float.isFinite(focusY)) return;
        float next = Math.max(1, Math.min(4, scale * factor));
        float ratio = next / scale;
        x = focusX - (focusX - x) * ratio;
        y = focusY - (focusY - y) * ratio;
        scale = next; clamp();
    }
    public void pan(float dx, float dy) {
        if (!Float.isFinite(dx) || !Float.isFinite(dy)) return;
        x += dx; y += dy; clamp();
    }
    public float inputX(float screenX) { return Math.max(0, Math.min(width, (screenX - x) / scale)); }
    public float inputY(float screenY) { return Math.max(0, Math.min(height, (screenY - y) / scale)); }
    private void clamp() {
        x = Math.max(width * (1 - scale), Math.min(0, x));
        y = Math.max(height * (1 - scale), Math.min(0, y));
        if (Float.isNaN(screenWidth)) return;
        x = lockAxis(x, screenLeft, screenWidth, width * scale);
        y = lockAxis(y, screenTop, screenHeight, height * scale);
    }

    // The picture spans offset + v .. offset + v + size on a screen of extent: larger, it keeps covering the
    // screen; smaller, it stays inside it. Either way its edge stops at the screen's edge.
    private static float lockAxis(float v, float offset, float extent, float size) {
        float a = extent - offset - size, b = -offset;
        return Math.max(Math.min(a, b), Math.min(Math.max(a, b), v));
    }
}
