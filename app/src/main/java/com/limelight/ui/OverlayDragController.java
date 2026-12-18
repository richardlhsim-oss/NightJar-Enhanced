/**
 * Free-drag touch controller for Nightjar's Performance HUD with edge/center magnetic snapping
 * and normalized coordinate persistence across rotations and foldable screen changes.
 *
 * <p>Inspired by Moonlight V+'s draggable performance overlay (qiin2333/moonlight-vplus, GPL-3.0).
 */
package com.limelight.ui;

import android.graphics.Rect;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.widget.FrameLayout;

import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

/** Handles dragging a stream HUD overlay inside the parent's cutout-safe area. */
public final class OverlayDragController {
    /** Receives drag commit callbacks with normalized {@code [0, 1]} coordinates. */
    public interface Callback {
        boolean allowVerticalScrollFirst();
        void onDragCommitted(float normX, float normY);
        boolean onUntrackedTouch(View view, MotionEvent event);
    }

    private static final float SNAP_THRESHOLD_DP = 16f;

    private final View overlay;
    private final ViewGroup parent;
    private final OverlaySnapGuideView guideView;
    private final Callback callback;
    private final float touchSlop;
    private final float snapThresholdPx;
    private final int marginPx;

    private boolean tracking;
    private boolean dragging;
    private MotionEvent pendingDown;
    private float downRawX;
    private float downRawY;
    private float startViewX;
    private float startViewY;
    private float lastNormX;
    private float lastNormY;

    public boolean isDragging() {
        return dragging;
    }

    public OverlayDragController(View overlay, ViewGroup parent,
                                 OverlaySnapGuideView guideView, Callback callback) {
        this.overlay = overlay;
        this.parent = parent;
        this.guideView = guideView;
        this.callback = callback;
        float density = overlay.getResources().getDisplayMetrics().density;
        this.touchSlop = ViewConfiguration.get(overlay.getContext()).getScaledTouchSlop();
        this.snapThresholdPx = SNAP_THRESHOLD_DP * density;
        this.marginPx = Math.round(10f * density);
    }

    /** Handles touch events on the overlay; returns true when consumed by dragging. */
    public boolean onTouch(View v, MotionEvent event) {
        if (parent == null || parent.getWidth() <= 0 || overlay.getWidth() <= 0) {
            return callback != null && callback.onUntrackedTouch(v, event);
        }
        switch (event.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                recyclePendingDown();
                tracking = true;
                dragging = false;
                downRawX = event.getRawX();
                downRawY = event.getRawY();
                startViewX = overlay.getLeft();
                startViewY = overlay.getTop();
                if (callback != null && callback.allowVerticalScrollFirst()) {
                    return false;
                }
                pendingDown = MotionEvent.obtain(event);
                return true;
            case MotionEvent.ACTION_MOVE: {
                if (!tracking) {
                    return false;
                }
                float dx = event.getRawX() - downRawX;
                float dy = event.getRawY() - downRawY;
                if (!dragging) {
                    boolean verticalScrollFirst = callback != null && callback.allowVerticalScrollFirst();
                    if (verticalScrollFirst) {
                        // In scrollable Debug mode, only engage drag on deliberate horizontal pull
                        // so vertical scrolling remains natural.
                        if (Math.abs(dx) > touchSlop * 1.5f && Math.abs(dx) > Math.abs(dy) * 1.25f) {
                            dragging = true;
                            recyclePendingDown();
                            overlay.getParent().requestDisallowInterceptTouchEvent(true);
                        } else {
                            return false;
                        }
                    } else if (Math.hypot(dx, dy) > touchSlop) {
                        dragging = true;
                        recyclePendingDown();
                    } else {
                        return true;
                    }
                }
                Rect safe = computeSafeArea(parent, marginPx);
                OverlayDragMath.SnapResult snapped = OverlayDragMath.snap(
                        startViewX + dx, startViewY + dy, safe,
                        overlay.getWidth(), overlay.getHeight(), snapThresholdPx);
                applyAbsolutePosition(overlay, parent, snapped.x, snapped.y);
                lastNormX = snapped.normX;
                lastNormY = snapped.normY;
                if (guideView != null) {
                    guideView.showGuides(safe, snapped.guideX, snapped.guideY);
                }
                return true;
            }
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_CANCEL: {
                boolean wasDragging = dragging;
                boolean isUp = event.getActionMasked() == MotionEvent.ACTION_UP;
                MotionEvent savedDown = pendingDown;
                pendingDown = null;
                tracking = false;
                dragging = false;
                if (guideView != null) {
                    guideView.hideGuides();
                }
                if (wasDragging) {
                    if (savedDown != null) savedDown.recycle();
                    if (callback != null) {
                        callback.onDragCommitted(lastNormX, lastNormY);
                    }
                    return true;
                }
                if (savedDown != null) {
                    boolean handled = false;
                    try {
                        if (isUp && callback != null) {
                            callback.onUntrackedTouch(v, savedDown);
                            handled = callback.onUntrackedTouch(v, event);
                        }
                    } finally {
                        savedDown.recycle();
                    }
                    return handled;
                }
                return callback != null && callback.onUntrackedTouch(v, event);
            }
            default:
                return dragging;
        }
    }

    private void recyclePendingDown() {
        if (pendingDown != null) {
            pendingDown.recycle();
            pendingDown = null;
        }
    }

    /**
     * Maps normalized physical X ({@code 0 = left, 1 = right}) to the horizontal alignment spot so
     * multi-line HUD text hugs the physical screen edge it sits near in both LTR and RTL locales
     * (matching {@link OverlayPlacement.Corner#spot(boolean)}).
     */
    public static OverlayPlacement.Spot alignmentSpotForNormalizedX(float normX, boolean rtl) {
        float logicalX = rtl ? (1f - normX) : normX;
        return logicalX > 0.65f ? OverlayPlacement.Spot.TOP_END : OverlayPlacement.Spot.TOP_START;
    }

    /** Places {@code overlay} from persisted normalized coordinates inside the cutout-safe area. */
    public static boolean applyNormalizedPosition(View overlay, ViewGroup parent,
                                                  float normX, float normY, int marginPx) {
        if (overlay == null || parent == null || overlay.getVisibility() != View.VISIBLE
                || parent.getWidth() <= 0 || parent.getHeight() <= 0
                || overlay.getWidth() <= 0 || overlay.getHeight() <= 0) {
            return false;
        }
        Rect safe = computeSafeArea(parent, marginPx);
        int[] px = OverlayDragMath.toPixels(normX, normY, safe, overlay.getWidth(), overlay.getHeight());
        applyAbsolutePosition(overlay, parent, px[0], px[1]);
        return true;
    }

    /** Computes the cutout-safe area inside {@code parent}. */
    public static Rect computeSafeArea(View parent, int marginPx) {
        WindowInsetsCompat insets = ViewCompat.getRootWindowInsets(parent);
        Insets cutout = insets == null ? Insets.NONE : insets.getInsets(WindowInsetsCompat.Type.displayCutout());
        return OverlayPlacement.safeArea(parent, cutout, marginPx);
    }

    private static void applyAbsolutePosition(View overlay, ViewGroup parent, int x, int y) {
        if (!(overlay.getLayoutParams() instanceof FrameLayout.LayoutParams)) {
            return;
        }
        FrameLayout.LayoutParams params = (FrameLayout.LayoutParams) overlay.getLayoutParams();
        boolean rtl = ViewCompat.getLayoutDirection(parent) == ViewCompat.LAYOUT_DIRECTION_RTL;
        int leftMargin = Math.max(0, x - parent.getPaddingLeft());
        int topMargin = Math.max(0, y - parent.getPaddingTop());
        int start = rtl ? 0 : leftMargin;
        int end = rtl ? leftMargin : 0;
        int gravity = Gravity.TOP | Gravity.LEFT;
        if (params.gravity != gravity || params.leftMargin != leftMargin || params.topMargin != topMargin
                || params.getMarginStart() != start || params.getMarginEnd() != end
                || params.rightMargin != 0 || params.bottomMargin != 0) {
            params.gravity = gravity;
            params.setMarginStart(start);
            params.setMarginEnd(end);
            params.leftMargin = leftMargin;
            params.topMargin = topMargin;
            params.rightMargin = 0;
            params.bottomMargin = 0;
            overlay.setLayoutParams(params);
        }
    }
}
