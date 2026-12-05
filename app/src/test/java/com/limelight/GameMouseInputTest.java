package com.limelight;

import android.app.Application;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

import com.limelight.binding.input.capture.InputCaptureProvider;
import com.limelight.nvstream.NvConnection;
import com.limelight.nvstream.StreamConfiguration;
import com.limelight.nvstream.http.ComputerDetails;
import com.limelight.nvstream.input.MouseButtonPacket;
import com.limelight.preferences.PreferenceConfiguration;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, application = Application.class,
        shadows = PcViewLifecycleTest.NoNativeMoonBridge.class,
        instrumentedPackages = "com.limelight.nvstream.jni")
public class GameMouseInputTest {
    @Test
    public void syntheticRightClicksStayLocalWhenInputIsReleased() {
        for (int source : new int[] {InputDevice.SOURCE_MOUSE, InputDevice.SOURCE_MOUSE_RELATIVE}) {
            RecordingConnection connection = new RecordingConnection();
            Game game = game(connection);
            ReflectionHelpers.setField(game, "grabbedInput", false);

            click(game, source);

            assertTrue("Uncaptured right-click reached the PC", connection.rightButton.isEmpty());
            assertFalse("Synthetic Back must not exit the stream", game.isFinishing());
        }
    }

    @Test
    public void releasingCaptureReleasesHeldRightClickAndIgnoresLateMouseKeys() {
        for (int source : new int[] {InputDevice.SOURCE_MOUSE, InputDevice.SOURCE_MOUSE_RELATIVE}) {
            RecordingConnection connection = new RecordingConnection();
            Game game = game(connection);
            assertTrue(game.handleKeyDown(mouseBack(source, KeyEvent.ACTION_DOWN)));

            ReflectionHelpers.callInstanceMethod(game.touchInput, "setInputGrabState",
                    ReflectionHelpers.ClassParameter.from(boolean.class, false));
            assertEquals(Arrays.asList(true, false), connection.rightButton);
            click(game, source);

            assertEquals("Late mouse events must not press the button again",
                    Arrays.asList(true, false), connection.rightButton);
        }
    }

    @Test
    public void capturedRightClicksAreForwardedUnlessMouseNavigationHandlesThem() {
        for (int source : new int[] {InputDevice.SOURCE_MOUSE, InputDevice.SOURCE_MOUSE_RELATIVE}) {
            RecordingConnection connection = new RecordingConnection();
            Game game = game(connection);

            click(game, source);
            assertEquals(Arrays.asList(true, false), connection.rightButton);

            PreferenceConfiguration prefs = ReflectionHelpers.getField(game, "prefConfig");
            prefs.mouseNavButtons = true;
            click(game, source);
            assertEquals("Mouse navigation must not produce duplicate right-clicks",
                    Arrays.asList(true, false), connection.rightButton);
        }
    }

    private static Game game(RecordingConnection connection) {
        Game game = Robolectric.buildActivity(Game.class).get();
        ReflectionHelpers.setField(game, "conn", connection);
        ReflectionHelpers.setField(game, "prefConfig", new PreferenceConfiguration());
        ReflectionHelpers.setField(game, "inputCaptureProvider", new InputCaptureProvider() {});
        ReflectionHelpers.setField(game, "grabbedInput", true);
        ReflectionHelpers.setField(game, "connected", true);
        PreferenceConfiguration prefs = ReflectionHelpers.getField(game, "prefConfig");
        prefs.backOpensMenu = true;
        return game;
    }

    private static void click(Game game, int source) {
        assertTrue(game.handleKeyDown(mouseBack(source, KeyEvent.ACTION_DOWN)));
        assertTrue(game.handleKeyUp(mouseBack(source, KeyEvent.ACTION_UP)));
    }

    private static KeyEvent mouseBack(int source, int action) {
        return new KeyEvent(0, 10, action, KeyEvent.KEYCODE_BACK, 0, 0, -1, 0, 0, source);
    }

    @Test
    public void fractionalScrollAccumulatesSkipsZeroAxesAndResetsWhenCaptureStops() {
        RecordingConnection connection = new RecordingConnection();
        boolean[] capturing = {true};
        Game game = Robolectric.buildActivity(Game.class).get();
        ReflectionHelpers.setField(game, "conn", connection);
        ReflectionHelpers.setField(game, "prefConfig", new PreferenceConfiguration());
        ReflectionHelpers.setField(game, "inputCaptureProvider", new InputCaptureProvider() {
            @Override public boolean isCapturingActive() { return capturing[0]; }
        });
        ReflectionHelpers.setField(game, "grabbedInput", true);
        ReflectionHelpers.setField(game, "connected", true);
        GameMouseInput mouse = new GameMouseInput(game);

        MotionEvent.PointerProperties[] props = {new MotionEvent.PointerProperties()};
        props[0].id = 0;
        props[0].toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords[] coords = {new MotionEvent.PointerCoords()};
        coords[0].setAxisValue(MotionEvent.AXIS_VSCROLL, 0.003f);
        coords[0].setAxisValue(MotionEvent.AXIS_HSCROLL, 0f);
        MotionEvent e1 = MotionEvent.obtain(1000, 1000, MotionEvent.ACTION_SCROLL, 1, props, coords,
                0, 0, 1, 1, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        MotionEvent e2 = MotionEvent.obtain(1000, 1010, MotionEvent.ACTION_SCROLL, 1, props, coords,
                0, 0, 1, 1, 0, 0, InputDevice.SOURCE_MOUSE, 0);
        try {
            mouse.handleMouseOrStylusEvent(null, e1, InputDevice.SOURCE_MOUSE, null);
            assertEquals("0.003 * 120 = 0.36 stays sub-unit until second scroll", 0, connection.vScrolls.size());
            mouse.handleMouseOrStylusEvent(null, e2, InputDevice.SOURCE_MOUSE, null);
            assertEquals(Arrays.asList((short) 1), connection.vScrolls);
            assertTrue("Zero horizontal axis must not send packet", connection.hScrolls.isEmpty());

            // Leave fractional remainder pending, press button, then drop capture: button up and reset occur.
            mouse.handleMouseOrStylusEvent(null, e1, InputDevice.SOURCE_MOUSE, null);
            MotionEvent down = MotionEvent.obtain(1000, 1020, MotionEvent.ACTION_BUTTON_PRESS, 1, props, coords,
                    0, MotionEvent.BUTTON_SECONDARY, 1, 1, 0, 0, InputDevice.SOURCE_MOUSE, 0);
            try {
                mouse.handleMouseOrStylusEvent(null, down, InputDevice.SOURCE_MOUSE, null);
            } finally {
                down.recycle();
            }
            capturing[0] = false;
            mouse.handleMouseOrStylusEvent(null, e1, InputDevice.SOURCE_MOUSE, null);
            assertEquals(Arrays.asList(true, false), connection.rightButton);
            // Re-enable capture: leftover 0.6 fraction was discarded, so one 0.005f event does not fire yet.
            capturing[0] = true;
            connection.vScrolls.clear();
            mouse.handleMouseOrStylusEvent(null, e1, InputDevice.SOURCE_MOUSE, null);
            assertTrue(connection.vScrolls.isEmpty());
        } finally {
            e1.recycle();
            e2.recycle();
        }
    }

    @Test
    public void relativeMouseMovementDrivesLocalCursorWhenEnabled() {
        RecordingConnection connection = new RecordingConnection();
        Game game = Robolectric.buildActivity(Game.class).get();
        PreferenceConfiguration prefs = new PreferenceConfiguration();
        prefs.localMouseCursor = true;
        prefs.mouseSpeed = 100;
        ReflectionHelpers.setField(game, "conn", connection);
        ReflectionHelpers.setField(game, "prefConfig", prefs);
        ReflectionHelpers.setField(game, "inputCaptureProvider", new InputCaptureProvider() {
            @Override public boolean isCapturingActive() { return true; }
            @Override public boolean eventHasRelativeMouseAxes(MotionEvent event) { return true; }
            @Override public float getRelativeAxisX(MotionEvent event) { return 40f; }
            @Override public float getRelativeAxisY(MotionEvent event) { return -20f; }
        });
        ReflectionHelpers.setField(game, "grabbedInput", true);
        ReflectionHelpers.setField(game, "connected", true);
        android.view.View streamView = new android.view.View(game);
        streamView.layout(0, 0, 1920, 1080);
        com.limelight.ui.LocalCursorView cursorView = new com.limelight.ui.LocalCursorView(game);
        com.limelight.binding.input.touch.TrackpadPointer pointer =
                new com.limelight.binding.input.touch.TrackpadPointer(connection, streamView, cursorView, false, null, null);
        pointer.setReferenceSize(1920, 1080);
        pointer.setMouseLocalCursor(true);
        ReflectionHelpers.setField(game, "trackpadPointer", pointer);
        GameMouseInput mouse = new GameMouseInput(game);

        MotionEvent.PointerProperties[] props = {new MotionEvent.PointerProperties()};
        props[0].id = 0;
        props[0].toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords[] coords = {new MotionEvent.PointerCoords()};
        MotionEvent move = MotionEvent.obtain(1000, 1000, MotionEvent.ACTION_MOVE, 1, props, coords,
                0, 0, 1, 1, 0, 0, InputDevice.SOURCE_MOUSE_RELATIVE, 0);
        try {
            mouse.handleMouseOrStylusEvent(null, move, InputDevice.SOURCE_MOUSE_RELATIVE, null);
            assertEquals("Local mouse cursor sends clamped position instead of raw delta while visible",
                    1, connection.positions.size());
            assertTrue(connection.moves.isEmpty());
            assertEquals(1000, connection.positions.get(0)[0]);
            assertEquals(520, connection.positions.get(0)[1]);
        } finally {
            move.recycle();
        }
    }

    @Test
    public void compositeMouseRelativeAndTouchpadSourcesWithFingerToolTypeForwardRelativeMotion() {
        int composite = InputDevice.SOURCE_MOUSE_RELATIVE | InputDevice.SOURCE_TOUCHPAD;
        android.app.Activity activity = Robolectric.buildActivity(android.app.Activity.class).setup().get();
        android.view.View view = new android.view.View(activity);
        com.limelight.binding.input.capture.AndroidNativePointerCaptureProvider provider =
                new com.limelight.binding.input.capture.AndroidNativePointerCaptureProvider(activity, view);

        MotionEvent.PointerProperties[] props = {new MotionEvent.PointerProperties()};
        props[0].id = 0;
        props[0].toolType = MotionEvent.TOOL_TYPE_FINGER;
        MotionEvent.PointerCoords[] coords = {new MotionEvent.PointerCoords()};
        coords[0].setAxisValue(MotionEvent.AXIS_RELATIVE_X, 14f);
        coords[0].setAxisValue(MotionEvent.AXIS_RELATIVE_Y, -9f);
        MotionEvent event = MotionEvent.obtain(1000, 1000, MotionEvent.ACTION_MOVE, 1, props, coords,
                0, 0, 1, 1, 0, 0, composite, 0);
        try {
            assertTrue("Composite mouse-relative source with TOOL_TYPE_FINGER must have relative axes",
                    provider.eventHasRelativeMouseAxes(event));
            assertEquals(14f, provider.getRelativeAxisX(event), 0.01f);
            assertEquals(-9f, provider.getRelativeAxisY(event), 0.01f);
        } finally {
            event.recycle();
        }
    }

    /**
     * Automatic mouse mode through the mouse events, with the real policy: a desktop pointer while the PC shows its
     * cursor, the first motion after a hide already relative, and the return to absolute held until the button that
     * was down is up (docs/designs/30-automatic-mouse-mode.md §5.2).
     */
    @Test
    public void automaticMouseModeSendsTheFirstMotionAfterAHideAsRelativeAndWaitsForTheButtons() {
        RecordingConnection connection = new RecordingConnection();
        Game game = Robolectric.buildActivity(Game.class).get();
        PreferenceConfiguration prefs = new PreferenceConfiguration();
        prefs.mouseSpeed = 100;
        float[] axes = {0f, 0f};
        ReflectionHelpers.setField(game, "conn", connection);
        ReflectionHelpers.setField(game, "prefConfig", prefs);
        ReflectionHelpers.setField(game, "inputCaptureProvider", new InputCaptureProvider() {
            @Override public boolean isCapturingActive() { return true; }
            @Override public boolean eventHasRelativeMouseAxes(MotionEvent event) { return true; }
            @Override public float getRelativeAxisX(MotionEvent event) { return axes[0]; }
            @Override public float getRelativeAxisY(MotionEvent event) { return axes[1]; }
        });
        ReflectionHelpers.setField(game, "grabbedInput", true);
        ReflectionHelpers.setField(game, "connected", true);
        android.view.View streamView = new android.view.View(game);
        streamView.layout(0, 0, 1920, 1080);
        com.limelight.ui.LocalCursorView cursorView = new com.limelight.ui.LocalCursorView(game);
        com.limelight.binding.input.touch.TrackpadPointer pointer =
                new com.limelight.binding.input.touch.TrackpadPointer(connection, streamView, cursorView, false, null, null);
        pointer.setReferenceSize(1920, 1080);
        com.limelight.binding.input.AutomaticMouse automatic = new com.limelight.binding.input.AutomaticMouse(1920, 1080);
        pointer.setAutomaticMouse(automatic, null);
        ReflectionHelpers.setField(game, "trackpadPointer", pointer);
        GameMouseInput mouse = new GameMouseInput(game);
        int visible = com.limelight.binding.input.AutomaticMouse.VISIBLE;
        try {
            pointer.onCursorState(visible, 32768, 32768, 0, 0, 0, 0);
            axes[0] = 40f;
            axes[1] = -20f;
            mouseEvent(mouse, MotionEvent.ACTION_MOVE, 0);
            assertEquals("A desktop pointer while the PC shows its cursor", 1, connection.positions.size());
            assertTrue(connection.moves.isEmpty());

            pointer.onCursorState(0, 32768, 32768, 0, 0, 0, 0);
            mouseEvent(mouse, MotionEvent.ACTION_MOVE, 0);
            assertEquals("The motion that switches is already relative", 1, connection.moves.size());
            assertArrayEquals(new int[] {40, -20}, connection.moves.get(0));
            assertEquals(1, connection.positions.size());

            axes[0] = 0f;
            axes[1] = 0f;
            mouseEvent(mouse, MotionEvent.ACTION_BUTTON_PRESS, MotionEvent.BUTTON_PRIMARY);
            pointer.onCursorState(visible, 16384, 16384, 0, 0, 0, 0);
            assertEquals(com.limelight.binding.input.AutomaticMouse.MODE_RELATIVE,
                    com.limelight.binding.input.AutomaticMouse.mode(pointer.mouseDecision()));
            mouseEvent(mouse, MotionEvent.ACTION_BUTTON_RELEASE, 0);
            assertEquals("Absolute again once the button is up", com.limelight.binding.input.AutomaticMouse.MODE_ABSOLUTE,
                    com.limelight.binding.input.AutomaticMouse.mode(pointer.mouseDecision()));
            assertEquals(1, connection.positions.size());
        } finally {
            pointer.setAutomaticMouse(null, null);
            automatic.close();
        }
    }

    private static void mouseEvent(GameMouseInput mouse, int action, int buttons) {
        MotionEvent.PointerProperties[] props = {new MotionEvent.PointerProperties()};
        props[0].id = 0;
        props[0].toolType = MotionEvent.TOOL_TYPE_MOUSE;
        MotionEvent.PointerCoords[] coords = {new MotionEvent.PointerCoords()};
        MotionEvent event = MotionEvent.obtain(1000, 1000, action, 1, props, coords,
                0, buttons, 1, 1, 0, 0, InputDevice.SOURCE_MOUSE_RELATIVE, 0);
        try {
            mouse.handleMouseOrStylusEvent(null, event, InputDevice.SOURCE_MOUSE_RELATIVE, null);
        } finally {
            event.recycle();
        }
    }

    @Test
    public void trackpadSwapAxisAndSensitivityApplyToCompositeMouseRelativeEvents() {
        int composite = InputDevice.SOURCE_MOUSE_RELATIVE | InputDevice.SOURCE_TOUCHPAD;
        RecordingConnection connection = new RecordingConnection();
        Game game = Robolectric.buildActivity(Game.class).get();
        PreferenceConfiguration prefs = new PreferenceConfiguration();
        prefs.mouseSpeed = 100;
        prefs.trackpadSwapAxis = true;
        prefs.trackpadSensitivityX = -100;
        prefs.trackpadSensitivityY = 100;
        ReflectionHelpers.setField(game, "conn", connection);
        ReflectionHelpers.setField(game, "prefConfig", prefs);
        ReflectionHelpers.setField(game, "inputCaptureProvider", new InputCaptureProvider() {
            @Override public boolean isCapturingActive() { return true; }
            @Override public boolean eventHasRelativeMouseAxes(MotionEvent e) { return true; }
            @Override public float getRelativeAxisX(MotionEvent e) { return e.getAxisValue(MotionEvent.AXIS_RELATIVE_X); }
            @Override public float getRelativeAxisY(MotionEvent e) { return e.getAxisValue(MotionEvent.AXIS_RELATIVE_Y); }
        });
        ReflectionHelpers.setField(game, "grabbedInput", true);
        ReflectionHelpers.setField(game, "connected", true);
        GameMouseInput mouse = new GameMouseInput(game);
        GamePhysicalTouchpad touchpad = new GamePhysicalTouchpad(game);

        MotionEvent.PointerProperties[] props = {new MotionEvent.PointerProperties()};
        props[0].id = 0;
        props[0].toolType = MotionEvent.TOOL_TYPE_FINGER;
        MotionEvent.PointerCoords[] coords = {new MotionEvent.PointerCoords()};
        coords[0].setAxisValue(MotionEvent.AXIS_RELATIVE_X, 14f);
        coords[0].setAxisValue(MotionEvent.AXIS_RELATIVE_Y, -9f);
        MotionEvent move = MotionEvent.obtain(1000, 1000, MotionEvent.ACTION_MOVE, 1, props, coords,
                0, 0, 1, 1, 0, 0, composite, 0);
        try {
            mouse.handleMouseOrStylusEvent(null, move, composite, touchpad);
            assertEquals(1, connection.moves.size());
            // Swapped: (rawY = -9, rawX = 14); X inverted (-100%): (+9, +14).
            assertArrayEquals(new int[] {9, 14}, connection.moves.get(0));
        } finally {
            move.recycle();
        }
    }

    @Test
    public void externalMouseClassifierRejectsCompositeTouchscreensStylusesGamepadsAndLizardMode() {
        // Real external USB/Bluetooth mouse is accepted.
        assertTrue(GameMouseInput.isExternalMouseCandidate(false, true, InputDevice.SOURCE_MOUSE, false));
        assertTrue(GameMouseInput.isExternalMouseCandidate(
                false, true, InputDevice.SOURCE_MOUSE | InputDevice.SOURCE_KEYBOARD, false));

        // Virtual and internal devices are rejected.
        assertFalse(GameMouseInput.isExternalMouseCandidate(true, true, InputDevice.SOURCE_MOUSE, false));
        assertFalse(GameMouseInput.isExternalMouseCandidate(false, false, InputDevice.SOURCE_MOUSE, false));

        // Samsung One UI composite touchscreen (`sec_touchpad`: SOURCE_TOUCHSCREEN | SOURCE_KEYBOARD | SOURCE_MOUSE).
        assertFalse(GameMouseInput.isExternalMouseCandidate(
                false, true, InputDevice.SOURCE_TOUCHSCREEN | InputDevice.SOURCE_KEYBOARD | InputDevice.SOURCE_MOUSE, false));
        // Samsung S-Pen / Bluetooth stylus advertising SOURCE_MOUSE.
        assertFalse(GameMouseInput.isExternalMouseCandidate(
                false, true, InputDevice.SOURCE_STYLUS | InputDevice.SOURCE_MOUSE, false));
        assertFalse(GameMouseInput.isExternalMouseCandidate(
                false, true, InputDevice.SOURCE_BLUETOOTH_STYLUS | InputDevice.SOURCE_MOUSE, false));
        // DualSense / DS4 gamepad touchpad advertising SOURCE_MOUSE alongside gamepad/joystick.
        assertFalse(GameMouseInput.isExternalMouseCandidate(
                false, true, InputDevice.SOURCE_GAMEPAD | InputDevice.SOURCE_JOYSTICK | InputDevice.SOURCE_MOUSE, false));
        // Steam Controller lizard-mode mouse.
        assertFalse(GameMouseInput.isExternalMouseCandidate(
                false, true, InputDevice.SOURCE_MOUSE, true));
        // OEM kernel uinput virtual mouse (e.g. Retroid Pocket Virtual Mouse, nightjar#262).
        assertFalse(GameMouseInput.isExternalMouseCandidate(
                false, true, InputDevice.SOURCE_MOUSE, false, "Retroid Pocket Virtual Mouse"));
        assertFalse(GameMouseInput.isExternalMouseCandidate(
                false, true, InputDevice.SOURCE_MOUSE, false, "OEM Virtual Pointer"));
        assertTrue(GameMouseInput.isExternalMouseCandidate(
                false, true, InputDevice.SOURCE_MOUSE, false, "Logitech G Pro Wireless"));
    }

    @Test
    public void touchOnlyTrackpadDoesNotActivatePhysicalMouseUntilRealMouseEventArrives() {
        RecordingConnection connection = new RecordingConnection();
        Game game = game(connection);
        PreferenceConfiguration prefs = ReflectionHelpers.getField(game, "prefConfig");
        prefs.localMouseCursor = true;
        prefs.mouseMode = com.limelight.preferences.MouseModeChoice.AUTOMATIC;
        android.view.View streamView = new android.view.View(game);
        streamView.layout(0, 0, 1920, 1080);
        com.limelight.ui.LocalCursorView cursorView = new com.limelight.ui.LocalCursorView(game);
        com.limelight.binding.input.touch.TrackpadPointer pointer =
                new com.limelight.binding.input.touch.TrackpadPointer(connection, streamView, cursorView, false, null, null);
        ReflectionHelpers.setField(game, "trackpadPointer", pointer);

        // Before any real physical mouse event arrives, physicalMouseActive is false and
        // mouseLocalCursor stays off (so host OS cursor stays composited in Trackpad mode).
        assertFalse(game.touchInput.physicalMouseActive());
        GameFingerTouchHandler fingerTouch = ReflectionHelpers.getField(game.touchInput, "fingerTouch");
        fingerTouch.syncMouseLocalCursor();
        assertFalse(pointer.isMouseLocalCursor());

        // Touch LocalCursorView must not be hidden just because grabbedInput is false on a touch-only phone.
        pointer.setLocalCursor(true);
        ReflectionHelpers.setField(game, "grabbedInput", false);
        game.touchInput.syncCursorVisibility();
        assertEquals(android.view.View.VISIBLE, cursorView.getVisibility());

        // Once a real physical mouse event arrives, physicalMouseActive flips on and engages localMouseCursor.
        game.touchInput.notePhysicalMouseUsed();
        assertTrue(game.touchInput.physicalMouseActive());
        assertTrue(pointer.isMouseLocalCursor());
    }

    private static class RecordingConnection extends NvConnection {
        final List<Boolean> rightButton = new ArrayList<>();
        final List<Short> vScrolls = new ArrayList<>();
        final List<Short> hScrolls = new ArrayList<>();
        final List<int[]> positions = new ArrayList<>();
        final List<int[]> moves = new ArrayList<>();

        RecordingConnection() {
            super(null, new ComputerDetails.AddressTuple("127.0.0.1", 47989), 47984, "test",
                    new StreamConfiguration.Builder().build(), null, null);
        }

        @Override public boolean canSendInput() { return true; }
        @Override public void sendMouseButtonDown(byte button) {
            if (button == MouseButtonPacket.BUTTON_RIGHT) rightButton.add(true);
        }
        @Override public void sendMouseButtonUp(byte button) {
            if (button == MouseButtonPacket.BUTTON_RIGHT) rightButton.add(false);
        }
        @Override public void sendMouseHighResScroll(short amount) { vScrolls.add(amount); }
        @Override public void sendMouseHighResHScroll(short amount) { hScrolls.add(amount); }
        @Override public void sendMousePosition(short x, short y, short rw, short rh) {
            positions.add(new int[] {x, y, rw, rh});
        }
        @Override public void sendMouseMove(short dx, short dy) {
            moves.add(new int[] {dx, dy});
        }
    }
}
