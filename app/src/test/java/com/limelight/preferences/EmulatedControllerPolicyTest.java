package com.limelight.preferences;

import com.limelight.R;
import com.limelight.nvstream.jni.MoonBridge;

import org.junit.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

/**
 * Verifies {@link EmulatedControllerPolicy} normalization, {@code rlGamepad} launch token
 * resolution, {@code LI_CTYPE_*} fallback mapping, and capability-gated picker choices match
 * {@code nightjar_policy::controller::resolve_emulated_controller}.
 */
public class EmulatedControllerPolicyTest {
    @Test
    public void resolveMappingMatchesPolicyTable() {
        String[][] cases = {
                {"auto", null, String.valueOf(MoonBridge.LI_CTYPE_UNKNOWN)},
                {"", null, String.valueOf(MoonBridge.LI_CTYPE_UNKNOWN)},
                {"unknown", null, String.valueOf(MoonBridge.LI_CTYPE_UNKNOWN)},
                {"xbox", "vhf_xbox", String.valueOf(MoonBridge.LI_CTYPE_XBOX)},
                {"vhf_xbox", "vhf_xbox", String.valueOf(MoonBridge.LI_CTYPE_XBOX)},
                {"vhf_xbox_one", "vhf_xbox_one", String.valueOf(MoonBridge.LI_CTYPE_XBOX)},
                {"vigem_x360", "vigem_x360", String.valueOf(MoonBridge.LI_CTYPE_XBOX)},
                {"playstation", "vhf_ds5", String.valueOf(MoonBridge.LI_CTYPE_PS)},
                {"vhf_ds5", "vhf_ds5", String.valueOf(MoonBridge.LI_CTYPE_PS)},
                {"vhf_ds4", "vhf_ds4", String.valueOf(MoonBridge.LI_CTYPE_PS)},
                {"usbip_ds5", "usbip_ds5", String.valueOf(MoonBridge.LI_CTYPE_PS)},
                {"vigem_ds4", "vigem_ds4", String.valueOf(MoonBridge.LI_CTYPE_PS)},
                {"nintendo", "vhf_switch", String.valueOf(MoonBridge.LI_CTYPE_NINTENDO)},
                {"vhf_switch", "vhf_switch", String.valueOf(MoonBridge.LI_CTYPE_NINTENDO)},
                {"usbip_switch2", "usbip_switch2", String.valueOf(MoonBridge.LI_CTYPE_NINTENDO)},
                {"steam", "vhf_steam", String.valueOf(MoonBridge.LI_CTYPE_STEAM)},
                {"vhf_steam", "vhf_steam", String.valueOf(MoonBridge.LI_CTYPE_STEAM)},
                {" STEAM ", "vhf_steam", String.valueOf(MoonBridge.LI_CTYPE_STEAM)},
        };
        for (String[] row : cases) {
            String input = row[0];
            String expectedRlGamepad = row[1];
            byte expectedType = Byte.parseByte(row[2]);
            assertEquals("rlGamepad supported for " + input, expectedRlGamepad,
                    EmulatedControllerPolicy.rlGamepadToken(input, true));
            assertNull("rlGamepad unsupported for " + input,
                    EmulatedControllerPolicy.rlGamepadToken(input, false));
            assertEquals("forcedControllerType for " + input, expectedType,
                    EmulatedControllerPolicy.forcedControllerType(input));
        }
        assertNull(EmulatedControllerPolicy.rlGamepadToken(null, true));
        assertEquals(MoonBridge.LI_CTYPE_UNKNOWN, EmulatedControllerPolicy.forcedControllerType(null));
    }

    @Test
    public void normalizationAndStrictParsingHandleAliasesAndInvalidTokens() {
        assertEquals("auto", EmulatedControllerPolicy.normalize(null));
        assertEquals("auto", EmulatedControllerPolicy.normalize(""));
        assertEquals("auto", EmulatedControllerPolicy.normalize("bogus"));
        assertEquals("xbox", EmulatedControllerPolicy.normalize("vhf_xbox"));
        assertEquals("playstation", EmulatedControllerPolicy.normalize("vhf_ds5"));
        assertEquals("nintendo", EmulatedControllerPolicy.normalize("vhf_switch"));
        assertEquals("steam", EmulatedControllerPolicy.normalize("vhf_steam"));
        assertEquals("usbip_ds5", EmulatedControllerPolicy.normalize("USBIP_DS5"));

        assertEquals("steam", EmulatedControllerPolicy.requireStored("vhf_steam"));
        assertEquals("auto", EmulatedControllerPolicy.requireStored("auto"));
        assertThrows(IllegalArgumentException.class, () -> EmulatedControllerPolicy.requireStored("bogus"));
        assertThrows(IllegalArgumentException.class, () -> EmulatedControllerPolicy.requireStored(null));
    }

    @Test
    public void offeredValuesGateExtendedModelsAndPreserveSavedSelections() {
        assertEquals(Arrays.asList("auto", "xbox", "playstation", "nintendo", "steam"),
                EmulatedControllerPolicy.offeredValues(false));
        assertEquals(Arrays.asList(EmulatedControllerPolicy.ALL_VALUES),
                EmulatedControllerPolicy.offeredValues(true));

        // Without capability, a previously stored extended model stays visible so the user can see or change it.
        List<String> preserved = EmulatedControllerPolicy.offeredValues(false, "usbip_ds5", "usbip_ds5");
        assertEquals(Arrays.asList("auto", "xbox", "playstation", "nintendo", "steam", "usbip_ds5"), preserved);

        assertFalse(EmulatedControllerPolicy.isExtended("auto"));
        assertFalse(EmulatedControllerPolicy.isExtended("steam"));
        assertTrue(EmulatedControllerPolicy.isExtended("vhf_ds4"));
        assertTrue(EmulatedControllerPolicy.isExtended("usbip_switch2"));
        assertEquals(R.string.emulated_controller_steam, EmulatedControllerPolicy.labelRes("steam"));
        assertEquals(R.string.emulated_controller_auto, EmulatedControllerPolicy.labelRes("unknown"));
    }
}
