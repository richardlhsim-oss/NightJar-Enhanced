package com.limelight.ui;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;

import com.limelight.binding.input.touch.TwoFingerTapGesture;

/**
 * Finger gestures over the stream. Two fingers pinch to zoom when their distance changes and scroll
 * otherwise, from the cursor placed between them. In direct mode one finger also acts here: with zoom on
 * it pans, a tap clicks where it points, a double tap double clicks and a double tap then move drags; with
 * zoom off a press and move drags at once. A hold right clicks.
 */
public final class DesktopGestures {
    /** The host's mouse; positions are in stream view pixels with the zoom already undone. */
    public interface Pointer {
        void moveTo(float x, float y);
        void button(boolean down);
        void click();
        void scroll(float vertical, float horizontal);
    }

    private static final int TWO_UNDECIDED = 0, TWO_ZOOM = 1, TWO_SCROLL = 2;
    private static final int ONE_IDLE = 0, ONE_PRESS = 1, ONE_SECOND_PRESS = 2, ONE_PAN = 3, ONE_DRAG = 4, ONE_DRAG_WAIT = 5;
    private static final float PINCH_SLOP_DP = 24, SCROLL_SLOP_DP = 10, TAP_SLOP_DP = 12, DOUBLE_TAP_SLOP_DP = 40;
    private static final float SCROLL_SPEED = 6, PAN_SPEED = 4;
    // The Two-finger scroll speed setting, 1 at 100%.
    private float scrollScale = 1;
    public void setScrollScale(float scale) { scrollScale = scale; }
    // The Mouse edge pan speed setting, 1 at 100%.
    private float edgePanScale = 1;
    public void setEdgePanScale(float scale) { edgePanScale = scale; }
    private static final int DOUBLE_TAP_MS = 350, LONG_PRESS_MS = 650;

    private final DesktopViewport viewport = new DesktopViewport();
    private static final float EDGE_PAN_DP_PER_S = 3000;
    private final android.view.Choreographer.FrameCallback frame = this::onFrame;
    private boolean framePosted;
    private long lastFrameNanos;
    private float pointerX, pointerY, pointerMargin;
    private Runnable pointerMoved;
    private final StreamView view;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable cancelInput;
    private final Runnable rightClick;
    private final TwoFingerTapGesture twoFingerTap = new TwoFingerTapGesture();
    private final float density;
    private Pointer pointer;
    private boolean enabled, consuming, tapAllowed;
    private int twoFingers, oneFinger;
    private float startSpan, startX, startY, lastSpan, lastX, lastY;
    private float downX, downY, oneLastX, oneLastY, tapX, tapY;
    private static final int HOST_DOUBLE_CLICK_MS = 500;
    // Past the host's double click time, with room for the network to bunch a click and the next press together.
    private static final int DRAG_AFTER_CLICK_MS = HOST_DOUBLE_CLICK_MS + 50;
    private long tapTime = Long.MIN_VALUE / 2;
    private boolean longPressed;
    private final Runnable pendingDrag = this::firePendingDrag;
    private boolean dragLifted;
    private final Runnable longPress = this::fireLongPress;

    public DesktopGestures(Context context, StreamView view, Runnable cancelInput, Runnable rightClick) {
        this.view = view; this.cancelInput = cancelInput; this.rightClick = rightClick;
        density = context.getResources().getDisplayMetrics().density;
        view.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            viewport.resize(r - l, b - t); applyScreenLock(); apply();
        });
    }
    public void setPointer(Pointer pointer) { this.pointer = pointer; }
    private boolean screenLocked;
    public boolean screenLocked() { return screenLocked; }
    /** Lock to screen: panning stops where the picture's edge meets the screen's. */
    public void setScreenLocked(boolean locked) { screenLocked = locked; applyScreenLock(); apply(); }
    private void applyScreenLock() {
        android.view.ViewParent parent = view.getParent();
        if (!(parent instanceof android.view.View)) return;
        android.view.View screen = (android.view.View) parent;
        int bottom = screenBottom != null ? Math.min(screen.getHeight(), screenBottom.getAsInt()) : screen.getHeight();
        viewport.lockToScreen(screenLocked, view.getLeft(), view.getTop(), screen.getWidth(), bottom);
    }
    private java.util.function.IntSupplier screenBottom;
    /** Where the visible screen ends, above the shortcut bar while it is open. */
    public void setScreenBottom(java.util.function.IntSupplier bottom) { screenBottom = bottom; }
    private Runnable onTransformChanged;
    public void setOnTransformChanged(Runnable listener) { this.onTransformChanged = listener; }
    // The soft keyboard moved the stream: the transform is redrawn for where it now is.
    public void syncBounds() {
        if (view.getWidth() > 0 && view.getHeight() > 0) viewport.resize(view.getWidth(), view.getHeight());
        apply();
    }
    public DesktopViewport viewport() { return viewport; }
    public boolean enabled() { return enabled; }
    public void setEnabled(boolean enabled) {
        cancelInput.run(); cancelTouch(); consuming = false; this.enabled = enabled;
        if (!enabled) reset();
    }
    /** Invalidate a pending tap on focus loss, mode changes, or an overlay taking input. */
    public void cancelTouch() {
        twoFingerTap.reset(); tapAllowed = false;
        cancelOneFinger();
    }
    public void reset() { viewport.reset(); apply(); }

    /**
     * Android stops a visible pointer at the screen's edge and stops reporting it there, so a pointer resting within
     * margin of an edge pans the view each frame, faster the nearer the edge, and moved is told so the host's cursor
     * follows what is now under it. A pointer away from the edges, or null, stops it.
     */
    public void pointerAt(float x, float y, float margin, Runnable moved) {
        pointerX = x;
        pointerY = y;
        pointerMargin = margin;
        pointerMoved = moved;
        if (moved != null) applyNextFrame();
    }

    // The view's transform moves a surface, which costs a frame: at most one per frame, however many mouse events.
    private void applyNextFrame() {
        if (framePosted) return;
        framePosted = true;
        lastFrameNanos = 0;
        android.view.Choreographer.getInstance().postFrameCallback(frame);
    }

    private void onFrame(long nanos) {
        framePosted = false;
        float elapsed = lastFrameNanos == 0 ? 1 / 60f : Math.min(0.05f, (nanos - lastFrameNanos) / 1e9f);
        lastFrameNanos = nanos;
        boolean panning = false;
        if (pointerMoved != null && viewport.scale() > 1) {
            float step = EDGE_PAN_DP_PER_S * edgePanScale * density * elapsed;
            float dx = depth(pointerX, viewport.pointerLeft(), viewport.pointerRight()) * step;
            float dy = depth(pointerY, viewport.pointerTop(), viewport.pointerBottom()) * step;
            float beforeX = viewport.x(), beforeY = viewport.y();
            viewport.pan(dx, dy);
            panning = viewport.x() != beforeX || viewport.y() != beforeY;
            if (panning) pointerMoved.run();
        }
        apply();
        if (panning) {
            framePosted = true;
            android.view.Choreographer.getInstance().postFrameCallback(frame);
        }
    }

    // How far into the margin the pointer is, 0 to 1, positive to reveal what lies before the start edge.
    private float depth(float at, float start, float end) {
        if (at < start + pointerMargin) return Math.min(1, (start + pointerMargin - at) / pointerMargin);
        if (at > end - pointerMargin) return -Math.min(1, (at - (end - pointerMargin)) / pointerMargin);
        return 0;
    }
    private void apply() {
        view.setVideoTransform(viewport.scale(), viewport.x(), viewport.y());
        if (onTransformChanged != null) onTransformChanged.run();
    }

    public boolean onTouch(MotionEvent event, boolean allowRightClick) {
        return onTouch(event, allowRightClick, false);
    }

    public boolean onTouch(MotionEvent event, boolean allowRightClick, boolean direct) {
        direct = direct && pointer != null;
        if ((!enabled && !direct) || event.getToolType(0) != MotionEvent.TOOL_TYPE_FINGER) return false;
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            consuming = false;
            tapAllowed = allowRightClick;
        }
        boolean tapped = twoFingerTap.onTouch(event, density);
        if (event.getPointerCount() >= 2) onTwoFingers(event, action, direct);
        else if (direct && !consuming) onOneFinger(event, action);
        boolean handled = consuming || direct;
        if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
            boolean wasConsuming = consuming;
            consuming = false;
            if (wasConsuming && tapped && tapAllowed) rightClick.run();
            tapAllowed = false;
        }
        return handled;
    }

    private void onTwoFingers(MotionEvent event, int action, boolean direct) {
        float x = (event.getX(0) + event.getX(1)) / 2;
        float y = (event.getY(0) + event.getY(1)) / 2;
        float span = (float) Math.hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1));
        if (!consuming) {
            cancelOneFinger();
            cancelInput.run();
            consuming = true;
            twoFingers = TWO_UNDECIDED;
            startSpan = span; startX = x; startY = y;
            rebase(span, x, y);
            return;
        }
        if (action != MotionEvent.ACTION_MOVE) {
            rebase(span, x, y);
            return;
        }
        if (twoFingers == TWO_UNDECIDED) {
            float spanMoved = Math.abs(span - startSpan);
            float midMoved = (float) Math.hypot(x - startX, y - startY);
            if (enabled && spanMoved > PINCH_SLOP_DP * density && spanMoved >= midMoved) {
                twoFingers = TWO_ZOOM;
            } else if (midMoved > SCROLL_SLOP_DP * density) {
                twoFingers = TWO_SCROLL;
                // The host scrolls what is under its cursor, so no click is needed to pick the pane.
                if (pointer != null) pointer.moveTo(viewport.inputX(x), hostY(y));
            } else {
                return;
            }
            twoFingerTap.invalidate();
            rebase(span, x, y);
            return;
        }
        if (twoFingers == TWO_ZOOM) {
            if (lastSpan > 0) viewport.zoom(span / lastSpan, x, y);
            viewport.pan(x - lastX, y - lastY);
            apply();
        } else if (!direct && viewport.scale() > 1 || pointer == null) {
            // A trackpad's one finger moves the cursor, so a zoomed view still pans with two.
            viewport.pan((x - lastX) * PAN_SPEED, (y - lastY) * PAN_SPEED);
            apply();
        } else {
            pointer.scroll((y - lastY) * SCROLL_SPEED * scrollScale, -(x - lastX) * SCROLL_SPEED * scrollScale);
        }
        rebase(span, x, y);
    }

    private void rebase(float span, float x, float y) {
        lastSpan = span; lastX = x; lastY = y;
    }

    private void onOneFinger(MotionEvent event, int action) {
        float x = event.getX(), y = event.getY();
        switch (action) {
            case MotionEvent.ACTION_DOWN:
                cancelOneFinger();
                downX = oneLastX = x;
                downY = oneLastY = y;
                longPressed = false;
                if (enabled && event.getEventTime() - tapTime < DOUBLE_TAP_MS
                        && viewportDistance(x, y) < DOUBLE_TAP_SLOP_DP * density) {
                    // On the click just sent: a lift clicks its pixel again, which the host takes as a double click; a move drags.
                    oneFinger = ONE_SECOND_PRESS;
                } else {
                    oneFinger = ONE_PRESS;
                    handler.postDelayed(longPress, LONG_PRESS_MS);
                }
                break;
            case MotionEvent.ACTION_MOVE:
                boolean moved = Math.hypot(x - downX, y - downY) > TAP_SLOP_DP * density;
                if (oneFinger == ONE_PRESS && moved) {
                    handler.removeCallbacks(longPress);
                    if (enabled) oneFinger = ONE_PAN;
                    else startDrag(x, y);
                } else if (oneFinger == ONE_SECOND_PRESS && moved) {
                    // A press this soon after the click would reach the host as a double click, so the drag waits until it cannot.
                    oneFinger = ONE_DRAG_WAIT;
                    handler.postDelayed(pendingDrag, Math.max(0, tapTime + DRAG_AFTER_CLICK_MS - event.getEventTime()));
                } else if (oneFinger == ONE_PAN) {
                    viewport.pan((x - oneLastX) * PAN_SPEED, (y - oneLastY) * PAN_SPEED);
                    apply();
                } else if (oneFinger == ONE_DRAG) {
                    pointer.moveTo(viewport.inputX(x), hostY(y));
                }
                oneLastX = x;
                oneLastY = y;
                break;
            case MotionEvent.ACTION_UP:
                handler.removeCallbacks(longPress);
                if (oneFinger == ONE_PRESS || oneFinger == ONE_SECOND_PRESS) {
                    // A second tap lands on the first one's pixel, or the host sees two clicks, not a double click.
                    boolean again = event.getEventTime() - tapTime < HOST_DOUBLE_CLICK_MS &&
                            viewportDistance(x, y) < DOUBLE_TAP_SLOP_DP * density;
                    if (!again) {
                        tapX = viewport.inputX(x);
                        tapY = hostY(y);
                    }
                    // A right click starts nothing: the next tap is a click of its own.
                    tapTime = again || longPressed ? Long.MIN_VALUE / 2 : event.getEventTime();
                    pointer.moveTo(tapX, tapY);
                    if (longPressed) rightClick.run();
                    else pointer.click();
                } else if (oneFinger == ONE_DRAG_WAIT) {
                    // Lifted before the drag could press: it still goes, once it can.
                    dragLifted = true;
                    break;
                } else if (oneFinger == ONE_DRAG) {
                    pointer.button(false);
                }
                oneFinger = ONE_IDLE;
                break;
            case MotionEvent.ACTION_CANCEL:
                cancelOneFinger();
                break;
            default:
                break;
        }
    }

    private float viewportDistance(float x, float y) {
        return (float) Math.hypot(viewport.inputX(x) - tapX, hostY(y) - tapY) * viewport.scale();
    }

    // Presses where the finger landed, so the drag takes what was pointed at, then follows it.
    private void startDrag(float x, float y) {
        pointer.moveTo(viewport.inputX(downX), hostY(downY));
        pointer.button(true);
        pointer.moveTo(viewport.inputX(x), hostY(y));
        oneFinger = ONE_DRAG;
    }

    private final int[] location = new int[2];

    /**
     * Where a finger at {@code y} points on the host. Android keeps a tap on its swipe strip along the screen's bottom
     * edge for itself, so the picture's rows under it would be out of reach: the band just above the strip reaches them.
     */
    private float hostY(float y) {
        androidx.core.view.WindowInsetsCompat insets = androidx.core.view.ViewCompat.getRootWindowInsets(view);
        if (insets == null) return viewport.inputY(y);
        int strip = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.mandatorySystemGestures()).bottom;
        view.getLocationInWindow(location);
        float screenBottom = view.getRootView().getHeight() - location[1];
        float pictureBottom = viewport.y() + viewport.height() * viewport.scale();
        return viewport.inputY(reach(y, screenBottom - strip, Math.min(screenBottom, pictureBottom)));
    }

    /**
     * {@code y} with the band above {@code stripTop}, as tall as the picture the strip hides down to {@code bottom}, stretched
     * twofold so its lowest point reaches {@code bottom}; a finger lower still, in the strip, gets {@code bottom}.
     */
    static float reach(float y, float stripTop, float bottom) {
        float hidden = bottom - stripTop, start = stripTop - hidden;
        if (hidden <= 0 || y <= start) return y;
        return Math.min(bottom, start + (y - start) * 2);
    }

    private void cancelOneFinger() {
        handler.removeCallbacks(longPress);
        handler.removeCallbacks(pendingDrag);
        if (oneFinger == ONE_DRAG && pointer != null) pointer.button(false);
        oneFinger = ONE_IDLE;
        dragLifted = false;
    }

    private void fireLongPress() {
        if (oneFinger != ONE_PRESS) return;
        longPressed = true;
        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS);
    }

    private void firePendingDrag() {
        if (oneFinger != ONE_DRAG_WAIT || pointer == null) return;
        startDrag(oneLastX, oneLastY);
        if (dragLifted) cancelOneFinger();
    }
}
