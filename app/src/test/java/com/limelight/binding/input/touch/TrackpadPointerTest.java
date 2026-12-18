/**
 * Unit tests for {@link TrackpadPointer#syncHostPosition}: cold-uptime 0x5542 host cursor sync,
 * coordinate clamping, local-move idle guard suppression/resumption, and glide/visibility gating.
 */
package com.limelight.binding.input.touch;

import android.app.Application;
import android.content.Context;
import android.view.View;

import com.limelight.nvstream.NvConnection;
import com.limelight.nvstream.StreamConfiguration;
import com.limelight.nvstream.http.ComputerDetails;
import com.limelight.ui.LocalCursorView;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowSystemClock;

import java.time.Duration;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = Application.class)
public class TrackpadPointerTest {
    private static final class StubConnection extends NvConnection {
        int positionSends;
        int relativeSends;
        int absMoveSends;
        int lastDeltaX, lastDeltaY;
        int lastAbsDeltaX, lastAbsDeltaY, lastAbsRefW, lastAbsRefH;

        StubConnection() {
            super(null, new ComputerDetails.AddressTuple("127.0.0.1", 47989), 47984, "test",
                    new StreamConfiguration.Builder().build(), null, null);
        }

        @Override public boolean canSendInput() { return true; }
        @Override public void sendMousePosition(short x, short y, short rw, short rh) { positionSends++; }
        @Override public void sendMouseMove(short dx, short dy) {
            relativeSends++;
            lastDeltaX = dx;
            lastDeltaY = dy;
        }
        @Override public void sendMouseMoveAsMousePosition(short dx, short dy, short rw, short rh) {
            absMoveSends++;
            lastAbsDeltaX = dx;
            lastAbsDeltaY = dy;
            lastAbsRefW = rw;
            lastAbsRefH = rh;
        }
    }

    private static TrackpadPointer newPointer(Context context, StubConnection conn, TouchMomentum momentum) {
        View streamView = new View(context);
        streamView.layout(0, 0, 1920, 1080);
        LocalCursorView cursorView = new LocalCursorView(context);
        TrackpadPointer pointer = new TrackpadPointer(conn, streamView, cursorView, false, null, momentum);
        pointer.setReferenceSize(1920, 1080);
        pointer.setLocalCursor(true);
        return pointer;
    }

    @Test
    public void syncHostPositionAppliesImmediatelyAtColdUptimeAndClampsBounds() {
        Context context = RuntimeEnvironment.getApplication();
        TrackpadPointer pointer = newPointer(context, new StubConnection(), null);

        // Fresh Robolectric process starts at uptimeMillis < HOST_SYNC_IDLE_MS (150 ms); host sync must still apply.
        pointer.syncHostPosition(true, 65535, 32768);
        assertEquals(1919f, pointer.cursorX(), 1e-3f);
        assertEquals(1079f * (32768f / 65535f), pointer.cursorY(), 1e-2f);

        // Out-of-range coordinates clamp to [0, referenceSize - 1].
        pointer.syncHostPosition(true, -50, 99999);
        assertEquals(0f, pointer.cursorX(), 1e-3f);
        assertEquals(1079f, pointer.cursorY(), 1e-3f);
    }

    @Test
    public void syncHostPositionSuppressesRightAfterLocalMoveAndResumesOnceIdle() {
        Context context = RuntimeEnvironment.getApplication();
        StubConnection conn = new StubConnection();
        TrackpadPointer pointer = newPointer(context, conn, null);

        pointer.moveBy(100, -50);
        float movedX = pointer.cursorX();
        float movedY = pointer.cursorY();
        assertTrue(conn.positionSends > 0);

        // Immediate host update is suppressed while within the 150 ms local-move idle window.
        pointer.syncHostPosition(true, 0, 0);
        assertEquals(movedX, pointer.cursorX(), 1e-3f);
        assertEquals(movedY, pointer.cursorY(), 1e-3f);

        // Once the idle window elapses, host position sync resumes.
        ShadowSystemClock.advanceBy(Duration.ofMillis(150));
        pointer.syncHostPosition(true, 0, 0);
        assertEquals(0f, pointer.cursorX(), 1e-3f);
        assertEquals(0f, pointer.cursorY(), 1e-3f);
    }

    @Test
    public void syncHostPositionIgnoresInvisibleNonLocalAndGlidingPointer() {
        Context context = RuntimeEnvironment.getApplication();
        TouchMomentum momentum = new TouchMomentum(TouchMomentum.MEDIUM);
        TrackpadPointer pointer = newPointer(context, new StubConnection(), momentum);

        float startX = pointer.cursorX();
        float startY = pointer.cursorY();

        // Hidden host cursor must not snap local position.
        pointer.syncHostPosition(false, 0, 0);
        assertEquals(startX, pointer.cursorX(), 1e-3f);
        assertEquals(startY, pointer.cursorY(), 1e-3f);

        // Active momentum glide suppresses host sync until stopped.
        momentum.track(0, 0, 1000);
        momentum.track(100, 0, 1010);
        assertTrue(momentum.release(1015));
        assertTrue(pointer.isGliding());
        pointer.syncHostPosition(true, 0, 0);
        assertEquals(startX, pointer.cursorX(), 1e-3f);
        pointer.stopMomentum();
        assertFalse(pointer.isGliding());

        // Non-local cursor mode ignores host position sync.
        pointer.setLocalCursor(false);
        pointer.syncHostPosition(true, 0, 0);
        assertEquals(startX, pointer.cursorX(), 1e-3f);
    }

    @Test
    public void mouseLocalCursorDrivesOverlayWhenVisibleAndFallsBackToRelativeWhenHostHidesCursor() {
        Context context = RuntimeEnvironment.getApplication();
        StubConnection conn = new StubConnection();
        View streamView = new View(context);
        streamView.layout(0, 0, 1920, 1080);
        LocalCursorView cursorView = new LocalCursorView(context);
        TrackpadPointer pointer = new TrackpadPointer(conn, streamView, cursorView, false, null, null);
        pointer.setReferenceSize(1920, 1080);

        // Enable physical mouse local cursor independently of touch local cursor (nightjar#229).
        pointer.setMouseLocalCursor(true);
        assertTrue(pointer.isLocalCursor());
        assertTrue(pointer.isMouseLocalCursor());
        assertFalse(pointer.isTouchLocalCursor());
        assertEquals(View.VISIBLE, cursorView.getVisibility());

        // Touch moveBy still uses relative mode while touchLocalCursor is false.
        pointer.moveBy(10, 5);
        assertEquals(1, conn.relativeSends);
        assertEquals(0, conn.positionSends);

        // Physical mouse moveMouseBy updates local cursor and sends clamped position.
        pointer.moveMouseBy(120, -40);
        assertEquals(1080f, pointer.cursorX(), 1e-3f);
        assertEquals(500f, pointer.cursorY(), 1e-3f);
        assertEquals(1, conn.positionSends);

        // System cursor visibility hides LocalCursorView so two cursors never overlap.
        pointer.setSystemCursorVisible(true);
        assertEquals(View.GONE, cursorView.getVisibility());
        pointer.setSystemCursorVisible(false);
        assertEquals(View.VISIBLE, cursorView.getVisibility());

        // When host hides cursor (FPS mouse look), moveMouseBy sends raw relative deltas unclamped.
        pointer.setHostCursorHidden(true);
        assertEquals(View.GONE, cursorView.getVisibility());
        pointer.moveMouseBy(50, -25);
        assertEquals(2, conn.relativeSends);
        assertEquals(50, conn.lastDeltaX);
        assertEquals(-25, conn.lastDeltaY);
        assertEquals(1, conn.positionSends);

        // RTT-aware 0x5542 settle window suppresses host sync for rtt + 100 ms on high-latency links.
        pointer.setHostCursorHidden(false);
        pointer.setHostSyncRttMs(250);
        pointer.moveMouseBy(10, 0);
        float movedX = pointer.cursorX();
        ShadowSystemClock.advanceBy(Duration.ofMillis(200));
        pointer.syncHostPosition(true, 0, 0);
        assertEquals(movedX, pointer.cursorX(), 1e-3f);
        ShadowSystemClock.advanceBy(Duration.ofMillis(160));
        pointer.syncHostPosition(true, 0, 0);
        assertEquals(0f, pointer.cursorX(), 1e-3f);
    }

    @Test
    public void absoluteMouseModeUsesDeltaHelperWhenSizedAndFallsBackToRelativeWhenUninitialized() {
        Context context = RuntimeEnvironment.getApplication();
        StubConnection conn = new StubConnection();
        View streamView = new View(context);
        streamView.layout(0, 0, 1920, 1080);
        LocalCursorView cursorView = new LocalCursorView(context);
        TrackpadPointer pointer = new TrackpadPointer(conn, streamView, cursorView, true, null, null);

        // Before setReferenceSize (1x1 default), sending deltas to sendMouseMoveAsMousePosition would clamp to (0,0).
        pointer.moveBy(25, -15);
        assertEquals(0, conn.absMoveSends);
        assertEquals(1, conn.relativeSends);
        assertEquals(25, conn.lastDeltaX);
        assertEquals(-15, conn.lastDeltaY);

        // Once sized to stream dimensions, TouchMode.TRACKPAD + absoluteMouseMode forwards deltas cleanly.
        pointer.setReferenceSize(1920, 1080);
        pointer.setLocalCursor(false);
        pointer.moveBy(25, -15);
        assertEquals(1, conn.absMoveSends);
        assertEquals(25, conn.lastAbsDeltaX);
        assertEquals(-15, conn.lastAbsDeltaY);
        assertEquals(1920, conn.lastAbsRefW);
        assertEquals(1080, conn.lastAbsRefH);
        assertFalse(pointer.isLocalCursor());
        assertEquals(View.GONE, cursorView.getVisibility());
    }

    @Test
    public void enablingTouchLocalCursorClearsStaleHostHiddenState() {
        Context context = RuntimeEnvironment.getApplication();
        StubConnection conn = new StubConnection();
        View streamView = new View(context);
        streamView.layout(0, 0, 1920, 1080);
        LocalCursorView cursorView = new LocalCursorView(context);
        TrackpadPointer pointer = new TrackpadPointer(conn, streamView, cursorView, false, null, null);
        pointer.setReferenceSize(1920, 1080);

        // Host hid the cursor while mouseLocalCursor was active.
        pointer.setMouseLocalCursor(true);
        pointer.setHostCursorHidden(true);
        assertEquals(View.GONE, cursorView.getVisibility());

        // Switching touchscreen mode to Local cursor must show the drawn pointer immediately.
        pointer.setLocalCursor(true);
        assertEquals(View.VISIBLE, cursorView.getVisibility());
    }
}
