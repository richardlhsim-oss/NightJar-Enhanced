/**
 * Pure-Java geometry and edge/center snapping math for the free-drag Performance HUD.
 * Coordinates persist normalized to {@code [0, 1]} inside the display safe area so custom
 * HUD placement survives rotation, split-screen, and foldable posture changes cleanly.
 *
 * <p>Inspired by Moonlight V+'s draggable performance overlay (qiin2333/moonlight-vplus, GPL-3.0).
 */
package com.limelight.ui;

import android.graphics.Rect;

/** Computes safe clamping, edge/center snap guides, and normalized coordinate projections. */
public final class OverlayDragMath {
    /** Result of clamping and snapping a dragged overlay position. */
    public static final class SnapResult {
        public final int x;
        public final int y;
        public final float normX;
        public final float normY;
        /** Vertical guide line X in parent pixels, or {@link Float#NaN} when not snapped horizontally. */
        public final float guideX;
        /** Horizontal guide line Y in parent pixels, or {@link Float#NaN} when not snapped vertically. */
        public final float guideY;
        public final boolean snappedX;
        public final boolean snappedY;

        public SnapResult(int x, int y, float normX, float normY,
                          float guideX, float guideY, boolean snappedX, boolean snappedY) {
            this.x = x;
            this.y = y;
            this.normX = normX;
            this.normY = normY;
            this.guideX = guideX;
            this.guideY = guideY;
            this.snappedX = snappedX;
            this.snappedY = snappedY;
        }
    }

    private OverlayDragMath() {
    }

    /**
     * Clamps {@code rawX, rawY} into {@code safeArea} for an overlay of size
     * {@code overlayW x overlayH} and snaps to safe edges or center axes within {@code snapThresholdPx}.
     */
    public static SnapResult snap(float rawX, float rawY, Rect safeArea,
                                  int overlayW, int overlayH, float snapThresholdPx) {
        int minX = safeArea.left;
        int maxX = Math.max(minX, safeArea.right - overlayW);
        int minY = safeArea.top;
        int maxY = Math.max(minY, safeArea.bottom - overlayH);

        float clampedX = clamp(rawX, minX, maxX);
        float clampedY = clamp(rawY, minY, maxY);

        float centerTargetX = safeArea.left + (safeArea.width() - overlayW) * 0.5f;
        float centerTargetY = safeArea.top + (safeArea.height() - overlayH) * 0.5f;

        float threshold = Math.max(0f, snapThresholdPx);

        float finalX = clampedX;
        float guideX = Float.NaN;
        boolean snappedX = false;
        if (Math.abs(clampedX - minX) <= threshold) {
            finalX = minX;
            guideX = safeArea.left;
            snappedX = true;
        } else if (Math.abs(clampedX - maxX) <= threshold) {
            finalX = maxX;
            guideX = safeArea.right;
            snappedX = true;
        } else if (Math.abs(clampedX - centerTargetX) <= threshold) {
            finalX = clamp(centerTargetX, minX, maxX);
            guideX = safeArea.centerX();
            snappedX = true;
        }

        float finalY = clampedY;
        float guideY = Float.NaN;
        boolean snappedY = false;
        if (Math.abs(clampedY - minY) <= threshold) {
            finalY = minY;
            guideY = safeArea.top;
            snappedY = true;
        } else if (Math.abs(clampedY - maxY) <= threshold) {
            finalY = maxY;
            guideY = safeArea.bottom;
            snappedY = true;
        } else if (Math.abs(clampedY - centerTargetY) <= threshold) {
            finalY = clamp(centerTargetY, minY, maxY);
            guideY = safeArea.centerY();
            snappedY = true;
        }

        int ix = Math.round(finalX);
        int iy = Math.round(finalY);
        float nx = toNormalized(ix, minX, maxX);
        float ny = toNormalized(iy, minY, maxY);
        return new SnapResult(ix, iy, nx, ny, guideX, guideY, snappedX, snappedY);
    }

    /** Projects normalized {@code (normX, normY)} in {@code [0, 1]} back into safe parent pixels. */
    public static int[] toPixels(float normX, float normY, Rect safeArea, int overlayW, int overlayH) {
        int minX = safeArea.left;
        int maxX = Math.max(minX, safeArea.right - overlayW);
        int minY = safeArea.top;
        int maxY = Math.max(minY, safeArea.bottom - overlayH);
        int x = minX + Math.round(clamp01(normX) * (maxX - minX));
        int y = minY + Math.round(clamp01(normY) * (maxY - minY));
        return new int[] { x, y };
    }

    static float toNormalized(float pos, int min, int max) {
        int span = max - min;
        if (span <= 0) {
            return 0f;
        }
        return clamp01((pos - min) / (float) span);
    }

    private static float clamp(float value, float min, float max) {
        if (!Float.isFinite(value)) {
            return min;
        }
        return Math.max(min, Math.min(max, value));
    }

    private static float clamp01(float value) {
        if (!Float.isFinite(value)) {
            return 0f;
        }
        return Math.max(0f, Math.min(1f, value));
    }
}
