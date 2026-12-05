package com.limelight.binding.input.pad;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import com.limelight.nvstream.input.MouseButtonPacket;

import org.junit.Test;

/**
 * Unit tests for {@link PadKeyPickerSheet} active chip selection state across keys, mouse buttons,
 * scroll wheel, and multi-key chords.
 */
public class PadKeyPickerSheetTest {
    @Test
    public void isEntrySelectedMatchesKeyMouseScrollAndChords() {
        PadCustomButton button = PadCustomButton.key("b1", 0x52, "", 0.5f, 0.5f);
        PadKeyPickerSheet.Entry reload = new PadKeyPickerSheet.Entry(PadCustomButton.BindingKind.KEY, 0x52, "R", "");
        PadKeyPickerSheet.Entry crouch = new PadKeyPickerSheet.Entry(PadCustomButton.BindingKind.KEY, 0x43, "C", "");
        PadKeyPickerSheet.Entry fire = new PadKeyPickerSheet.Entry(
                PadCustomButton.BindingKind.MOUSE_BUTTON, MouseButtonPacket.BUTTON_LEFT, "LMB", "");
        PadKeyPickerSheet.Entry scrollUp = new PadKeyPickerSheet.Entry(
                PadCustomButton.BindingKind.MOUSE_SCROLL, 1, "Scroll up", "");

        assertTrue(PadKeyPickerSheet.isEntrySelected(button, reload));
        assertFalse(PadKeyPickerSheet.isEntrySelected(button, crouch));
        assertFalse(PadKeyPickerSheet.isEntrySelected(button, fire));

        PadKeyPickerSheet.applyEntry(button, crouch, true);
        PadKeyPickerSheet.applyEntry(button, reload, true);
        assertTrue(PadKeyPickerSheet.isEntrySelected(button, crouch));
        assertTrue(PadKeyPickerSheet.isEntrySelected(button, reload));

        PadKeyPickerSheet.applyEntry(button, fire, false);
        assertTrue(PadKeyPickerSheet.isEntrySelected(button, fire));
        assertFalse(PadKeyPickerSheet.isEntrySelected(button, reload));

        PadKeyPickerSheet.applyEntry(button, scrollUp, false);
        assertTrue(PadKeyPickerSheet.isEntrySelected(button, scrollUp));
        assertFalse(PadKeyPickerSheet.isEntrySelected(button, fire));

        PadKeyPickerSheet.Entry rb = new PadKeyPickerSheet.Entry(
                PadCustomButton.BindingKind.GAMEPAD_BUTTON,
                PadCustomButton.GamepadInput.RB.ordinal(), "RB", "rb");
        PadKeyPickerSheet.applyEntry(button, rb, false);
        assertTrue(PadKeyPickerSheet.isEntrySelected(button, rb));
        assertFalse(PadKeyPickerSheet.isEntrySelected(button, scrollUp));
    }
}
