package com.limelight.preferences;

import androidx.annotation.StringRes;

import com.limelight.R;
import com.limelight.nvstream.jni.MoonBridge;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Policy and preference normalization for {@code list_emulated_controller} (Nightjar #310).
 * Mirrors {@code nightjar_policy::controller::resolve_emulated_controller} so Android launch
 * queries ({@code rlGamepad}) and controller arrival fallback types ({@code LI_CTYPE_*}) stay
 * identical across desktop and mobile clients.
 */
public final class EmulatedControllerPolicy {
    public static final String AUTO = "auto";
    public static final String XBOX = "xbox";
    public static final String PLAYSTATION = "playstation";
    public static final String NINTENDO = "nintendo";
    public static final String STEAM = "steam";
    public static final String VHF_XBOX_ONE = "vhf_xbox_one";
    public static final String VIGEM_X360 = "vigem_x360";
    public static final String VHF_DS4 = "vhf_ds4";
    public static final String USBIP_DS5 = "usbip_ds5";
    public static final String USBIP_SWITCH2 = "usbip_switch2";
    public static final String VIGEM_DS4 = "vigem_ds4";

    /** Choices offered on every host (work via {@code LI_CTYPE_*} arrival fallback everywhere). */
    public static final String[] BASE_VALUES = {
            AUTO, XBOX, PLAYSTATION, NINTENDO, STEAM
    };

    /** Extended Rubylight-specific models offered when {@code GamepadOverrideVersion} is advertised. */
    public static final String[] EXTENDED_VALUES = {
            VHF_XBOX_ONE, VIGEM_X360, VHF_DS4, USBIP_DS5, USBIP_SWITCH2, VIGEM_DS4
    };

    /** All canonical choices in display order, matching {@code @array/emulated_controller_values}. */
    public static final String[] ALL_VALUES = {
            AUTO, XBOX, PLAYSTATION, NINTENDO, STEAM,
            VHF_XBOX_ONE, VIGEM_X360, VHF_DS4, USBIP_DS5, USBIP_SWITCH2, VIGEM_DS4
    };

    private EmulatedControllerPolicy() {}

    /**
     * Normalizes a preference or wire alias to one of {@link #ALL_VALUES}, falling back to
     * {@link #AUTO} for null, empty, or unknown values.
     */
    public static String normalize(String raw) {
        String parsed = parseKnown(raw);
        return parsed != null ? parsed : AUTO;
    }

    /**
     * Parses a stored layer override value strictly, accepting canonical choices and their
     * {@code vhf_*} aliases, and throwing {@link IllegalArgumentException} for unknown tokens.
     */
    public static String requireStored(String raw) {
        String parsed = parseKnown(raw);
        if (parsed == null) {
            throw new IllegalArgumentException("Invalid emulated controller: " + raw);
        }
        return parsed;
    }

    private static String parseKnown(String raw) {
        if (raw == null) return null;
        switch (raw.trim().toLowerCase(Locale.ROOT)) {
            case AUTO: return AUTO;
            case XBOX:
            case "vhf_xbox": return XBOX;
            case PLAYSTATION:
            case "vhf_ds5": return PLAYSTATION;
            case NINTENDO:
            case "vhf_switch": return NINTENDO;
            case STEAM:
            case "vhf_steam": return STEAM;
            case VHF_XBOX_ONE: return VHF_XBOX_ONE;
            case VIGEM_X360: return VIGEM_X360;
            case VHF_DS4: return VHF_DS4;
            case USBIP_DS5: return USBIP_DS5;
            case USBIP_SWITCH2: return USBIP_SWITCH2;
            case VIGEM_DS4: return VIGEM_DS4;
            default: return null;
        }
    }

    /** Whether {@code value} is one of the Rubylight-specific extended models. */
    public static boolean isExtended(String value) {
        if (value == null) return false;
        String normalized = parseKnown(value);
        if (normalized == null) return false;
        for (String extended : EXTENDED_VALUES) {
            if (extended.equals(normalized)) return true;
        }
        return false;
    }

    /**
     * Resolves {@code value} into the canonical {@code rlGamepad} launch query token when
     * {@code supportsGamepadOverride} is true, or {@code null} when automatic/unknown/unsupported.
     * Matches {@code nightjar_policy::controller::resolve_emulated_controller}.
     */
    public static String rlGamepadToken(String value, boolean supportsGamepadOverride) {
        if (!supportsGamepadOverride || value == null) return null;
        switch (value.trim().toLowerCase(Locale.ROOT)) {
            case XBOX:
            case "vhf_xbox": return "vhf_xbox";
            case VHF_XBOX_ONE: return VHF_XBOX_ONE;
            case VIGEM_X360: return VIGEM_X360;
            case PLAYSTATION:
            case "vhf_ds5": return "vhf_ds5";
            case VHF_DS4: return VHF_DS4;
            case USBIP_DS5: return USBIP_DS5;
            case VIGEM_DS4: return VIGEM_DS4;
            case NINTENDO:
            case "vhf_switch": return "vhf_switch";
            case USBIP_SWITCH2: return USBIP_SWITCH2;
            case STEAM:
            case "vhf_steam": return "vhf_steam";
            default: return null;
        }
    }

    /**
     * Resolves {@code value} into the {@code LI_CTYPE_*} controller family for arrival events,
     * returning {@link MoonBridge#LI_CTYPE_UNKNOWN} ({@code 0}) for {@link #AUTO}/unknown so
     * per-controller {@code Connect as} and hardware detection remain unchanged.
     * Matches {@code nightjar_policy::controller::resolve_emulated_controller}.
     */
    public static byte forcedControllerType(String value) {
        if (value == null) return MoonBridge.LI_CTYPE_UNKNOWN;
        switch (value.trim().toLowerCase(Locale.ROOT)) {
            case XBOX:
            case "vhf_xbox":
            case VHF_XBOX_ONE:
            case VIGEM_X360:
                return MoonBridge.LI_CTYPE_XBOX;
            case PLAYSTATION:
            case "vhf_ds5":
            case VHF_DS4:
            case USBIP_DS5:
            case VIGEM_DS4:
                return MoonBridge.LI_CTYPE_PS;
            case NINTENDO:
            case "vhf_switch":
            case USBIP_SWITCH2:
                return MoonBridge.LI_CTYPE_NINTENDO;
            case STEAM:
            case "vhf_steam":
                return MoonBridge.LI_CTYPE_STEAM;
            default:
                return MoonBridge.LI_CTYPE_UNKNOWN;
        }
    }

    /** Display label string resource for a canonical or aliased emulated controller value. */
    @StringRes
    public static int labelRes(String value) {
        switch (normalize(value)) {
            case XBOX: return R.string.emulated_controller_xbox;
            case PLAYSTATION: return R.string.emulated_controller_playstation;
            case NINTENDO: return R.string.emulated_controller_nintendo;
            case STEAM: return R.string.emulated_controller_steam;
            case VHF_XBOX_ONE: return R.string.emulated_controller_vhf_xbox_one;
            case VIGEM_X360: return R.string.emulated_controller_vigem_x360;
            case VHF_DS4: return R.string.emulated_controller_vhf_ds4;
            case USBIP_DS5: return R.string.emulated_controller_usbip_ds5;
            case USBIP_SWITCH2: return R.string.emulated_controller_usbip_switch2;
            case VIGEM_DS4: return R.string.emulated_controller_vigem_ds4;
            default: return R.string.emulated_controller_auto;
        }
    }

    /**
     * Choices to display in a picker: base choices on every host, plus extended Rubylight models
     * when {@code supportsGamepadOverride} is true, or preserving any extended value already set
     * in {@code preserveValues} so a saved choice stays visible and editable.
     */
    public static List<String> offeredValues(boolean supportsGamepadOverride, String... preserveValues) {
        List<String> out = new ArrayList<>();
        for (String value : BASE_VALUES) out.add(value);
        if (supportsGamepadOverride) {
            for (String value : EXTENDED_VALUES) out.add(value);
            return out;
        }
        if (preserveValues != null) {
            for (String raw : preserveValues) {
                String normalized = parseKnown(raw);
                if (normalized != null && isExtended(normalized) && !out.contains(normalized)) {
                    out.add(normalized);
                }
            }
        }
        return out;
    }
}
