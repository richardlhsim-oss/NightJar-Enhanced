/**
 * Maps Android stylus barrel and tail buttons ({@code KEYCODE_STYLUS_BUTTON_PRIMARY..TAIL}, API 34+,
 * and {@code MotionEvent.BUTTON_STYLUS_PRIMARY/SECONDARY}) to configurable mouse buttons, holdable
 * modifier/keys, shortcuts, or Control Center while deduplicating dual MotionEvent + KeyEvent delivery
 * (nightjar#283).
 */
package com.limelight.binding.input;

import android.view.KeyEvent;

import com.limelight.nvstream.input.MouseButtonPacket;

/**
 * Stateful stylus button mapper shared by {@code GameMouseInput} and {@code GameKeyboardInput}.
 */
public final class StylusButtonMapper {
    // Android 14 (API 34) stylus button keycodes, defined explicitly so older compile/runtime checks stay clean.
    public static final int KEYCODE_STYLUS_BUTTON_PRIMARY = 308;
    public static final int KEYCODE_STYLUS_BUTTON_SECONDARY = 309;
    public static final int KEYCODE_STYLUS_BUTTON_TERTIARY = 310;
    public static final int KEYCODE_STYLUS_BUTTON_TAIL = 311;

    public static final String VALUE_DEFAULT = "default";
    public static final String VALUE_MOUSE_RIGHT = "mouse_right";
    public static final String VALUE_MOUSE_MIDDLE = "mouse_middle";
    public static final String VALUE_MOUSE_X1 = "mouse_x1";
    public static final String VALUE_MOUSE_X2 = "mouse_x2";
    public static final String VALUE_KEY_CTRL_Z = "key_ctrl_z";
    public static final String VALUE_KEY_CTRL_Y = "key_ctrl_y";
    public static final String VALUE_KEY_SHIFT = "key_shift";
    public static final String VALUE_KEY_CTRL = "key_ctrl";
    public static final String VALUE_KEY_ALT = "key_alt";
    public static final String VALUE_KEY_SPACE = "key_space";
    public static final String VALUE_KEY_ESCAPE = "key_escape";
    public static final String VALUE_CONTROL_CENTER = "control_center";

    public enum Button {
        PRIMARY,
        SECONDARY,
        TERTIARY,
        TAIL;

        public static Button fromKeyCode(int keyCode) {
            switch (keyCode) {
                case KEYCODE_STYLUS_BUTTON_PRIMARY: return PRIMARY;
                case KEYCODE_STYLUS_BUTTON_SECONDARY: return SECONDARY;
                case KEYCODE_STYLUS_BUTTON_TERTIARY: return TERTIARY;
                case KEYCODE_STYLUS_BUTTON_TAIL: return TAIL;
                default: return null;
            }
        }
    }

    public enum Action {
        DEFAULT(VALUE_DEFAULT),
        MOUSE_RIGHT(VALUE_MOUSE_RIGHT),
        MOUSE_MIDDLE(VALUE_MOUSE_MIDDLE),
        MOUSE_X1(VALUE_MOUSE_X1),
        MOUSE_X2(VALUE_MOUSE_X2),
        KEY_CTRL_Z(VALUE_KEY_CTRL_Z),
        KEY_CTRL_Y(VALUE_KEY_CTRL_Y),
        KEY_SHIFT(VALUE_KEY_SHIFT),
        KEY_CTRL(VALUE_KEY_CTRL),
        KEY_ALT(VALUE_KEY_ALT),
        KEY_SPACE(VALUE_KEY_SPACE),
        KEY_ESCAPE(VALUE_KEY_ESCAPE),
        CONTROL_CENTER(VALUE_CONTROL_CENTER);

        public final String value;

        Action(String value) {
            this.value = value;
        }

        public static Action fromValue(String value) {
            if (value == null) return DEFAULT;
            for (Action action : values()) {
                if (action.value.equals(value)) {
                    return action;
                }
            }
            return DEFAULT;
        }
    }

    /** Host/UI sink for resolved stylus button actions. */
    public interface Dispatcher {
        void sendMouseButton(byte button, boolean down);
        void sendKey(int keyCode, boolean down);
        void sendShortcut(int... keyCodes);
        void openControlCenter();
    }

    private final Dispatcher dispatcher;
    private final boolean[] motionHeld = new boolean[Button.values().length];
    private final boolean[] keyHeld = new boolean[Button.values().length];
    private final boolean[] nativePenOwned = new boolean[Button.values().length];
    private final Action[] activeAction = new Action[Button.values().length];

    public StylusButtonMapper(Dispatcher dispatcher) {
        this.dispatcher = dispatcher;
    }

    /** Whether {@code value} overrides the default pen button behavior. */
    public static boolean isCustomized(String value) {
        return Action.fromValue(value) != Action.DEFAULT;
    }

    /** Resolves {@link Action#DEFAULT} to its concrete fallback action for mouse/key delivery. */
    public static Action resolveEffective(Button button, String configuredValue) {
        Action action = Action.fromValue(configuredValue);
        if (action != Action.DEFAULT) {
            return action;
        }
        switch (button) {
            case PRIMARY: return Action.MOUSE_RIGHT;
            case SECONDARY: return Action.MOUSE_MIDDLE;
            case TERTIARY: return Action.MOUSE_X1;
            case TAIL: return Action.MOUSE_RIGHT;
            default: return Action.MOUSE_RIGHT;
        }
    }

    /**
     * Records a {@link android.view.MotionEvent} stylus button change that is already carried natively
     * in a host pen packet (when the button uses its {@code default} mapping), so a simultaneous
     * {@code KEYCODE_STYLUS_BUTTON_*} event does not double-fire a mouse click.
     */
    public void noteNativePenMotionButton(Button button, boolean down) {
        int idx = button.ordinal();
        motionHeld[idx] = down;
        nativePenOwned[idx] = down;
        if (!down && !keyHeld[idx]) {
            releaseIfActive(idx);
        }
    }

    /** Handles a {@link android.view.MotionEvent} stylus button transition on mouse fallback or customized mapping. */
    public void onMotionButton(Button button, boolean down, String configuredValue) {
        int idx = button.ordinal();
        nativePenOwned[idx] = false;
        boolean wasHeld = motionHeld[idx] || keyHeld[idx];
        motionHeld[idx] = down;
        boolean nowHeld = motionHeld[idx] || keyHeld[idx];
        applyTransition(button, idx, wasHeld, nowHeld, configuredValue);
    }

    /** Handles an Android 14+ {@code KEYCODE_STYLUS_BUTTON_*} key down/up transition. */
    public void onKeyButton(Button button, boolean down, String configuredValue) {
        int idx = button.ordinal();
        boolean wasHeld = motionHeld[idx] || keyHeld[idx];
        keyHeld[idx] = down;
        boolean nowHeld = motionHeld[idx] || keyHeld[idx];
        if (nativePenOwned[idx] && !isCustomized(configuredValue)) {
            if (!nowHeld) {
                nativePenOwned[idx] = false;
                releaseIfActive(idx);
            }
            return;
        }
        applyTransition(button, idx, wasHeld, nowHeld, configuredValue);
    }

    /** Releases any held mouse button or modifier key and clears tracked press state. */
    public void releaseAll() {
        for (int i = 0; i < activeAction.length; i++) {
            motionHeld[i] = false;
            keyHeld[i] = false;
            nativePenOwned[i] = false;
            releaseIfActive(i);
        }
    }

    /** Whether any stylus button currently holds a host mouse button down. */
    public boolean hasHeldMouseButton() {
        for (Action action : activeAction) {
            if (isMouseAction(action)) {
                return true;
            }
        }
        return false;
    }

    private void applyTransition(Button button, int idx, boolean wasHeld, boolean nowHeld, String configuredValue) {
        if (!wasHeld && nowHeld) {
            Action resolved = resolveEffective(button, configuredValue);
            dispatchPress(idx, resolved);
        } else if (wasHeld && !nowHeld) {
            releaseIfActive(idx);
        }
    }

    private void dispatchPress(int idx, Action action) {
        switch (action) {
            case MOUSE_RIGHT:
                activeAction[idx] = action;
                dispatcher.sendMouseButton(MouseButtonPacket.BUTTON_RIGHT, true);
                break;
            case MOUSE_MIDDLE:
                activeAction[idx] = action;
                dispatcher.sendMouseButton(MouseButtonPacket.BUTTON_MIDDLE, true);
                break;
            case MOUSE_X1:
                activeAction[idx] = action;
                dispatcher.sendMouseButton(MouseButtonPacket.BUTTON_X1, true);
                break;
            case MOUSE_X2:
                activeAction[idx] = action;
                dispatcher.sendMouseButton(MouseButtonPacket.BUTTON_X2, true);
                break;
            case KEY_SHIFT:
                activeAction[idx] = action;
                dispatcher.sendKey(KeyEvent.KEYCODE_SHIFT_LEFT, true);
                break;
            case KEY_CTRL:
                activeAction[idx] = action;
                dispatcher.sendKey(KeyEvent.KEYCODE_CTRL_LEFT, true);
                break;
            case KEY_ALT:
                activeAction[idx] = action;
                dispatcher.sendKey(KeyEvent.KEYCODE_ALT_LEFT, true);
                break;
            case KEY_SPACE:
                activeAction[idx] = action;
                dispatcher.sendKey(KeyEvent.KEYCODE_SPACE, true);
                break;
            case KEY_ESCAPE:
                activeAction[idx] = action;
                dispatcher.sendKey(KeyEvent.KEYCODE_ESCAPE, true);
                break;
            case KEY_CTRL_Z:
                dispatcher.sendShortcut(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_Z);
                break;
            case KEY_CTRL_Y:
                dispatcher.sendShortcut(KeyEvent.KEYCODE_CTRL_LEFT, KeyEvent.KEYCODE_Y);
                break;
            case CONTROL_CENTER:
                dispatcher.openControlCenter();
                break;
            default:
                break;
        }
    }

    private void releaseIfActive(int idx) {
        Action action = activeAction[idx];
        if (action == null) {
            return;
        }
        activeAction[idx] = null;
        switch (action) {
            case MOUSE_RIGHT:
                dispatcher.sendMouseButton(MouseButtonPacket.BUTTON_RIGHT, false);
                break;
            case MOUSE_MIDDLE:
                dispatcher.sendMouseButton(MouseButtonPacket.BUTTON_MIDDLE, false);
                break;
            case MOUSE_X1:
                dispatcher.sendMouseButton(MouseButtonPacket.BUTTON_X1, false);
                break;
            case MOUSE_X2:
                dispatcher.sendMouseButton(MouseButtonPacket.BUTTON_X2, false);
                break;
            case KEY_SHIFT:
                dispatcher.sendKey(KeyEvent.KEYCODE_SHIFT_LEFT, false);
                break;
            case KEY_CTRL:
                dispatcher.sendKey(KeyEvent.KEYCODE_CTRL_LEFT, false);
                break;
            case KEY_ALT:
                dispatcher.sendKey(KeyEvent.KEYCODE_ALT_LEFT, false);
                break;
            case KEY_SPACE:
                dispatcher.sendKey(KeyEvent.KEYCODE_SPACE, false);
                break;
            case KEY_ESCAPE:
                dispatcher.sendKey(KeyEvent.KEYCODE_ESCAPE, false);
                break;
            default:
                break;
        }
    }

    private static boolean isMouseAction(Action action) {
        return action == Action.MOUSE_RIGHT || action == Action.MOUSE_MIDDLE ||
                action == Action.MOUSE_X1 || action == Action.MOUSE_X2;
    }
}
