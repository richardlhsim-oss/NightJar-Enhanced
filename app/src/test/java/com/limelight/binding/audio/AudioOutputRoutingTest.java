/**
 * Unit tests for Android audio output routing and USB game-controller audio avoidance (nightjar#285).
 */
package com.limelight.binding.audio;

import android.app.Application;
import android.media.AudioDeviceInfo;

import com.limelight.binding.audio.AudioOutputSupport.OutputDevice;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

/**
 * Verifies {@link AudioOutputSupport#resolvePreferredDeviceId} across Automatic mode (DualSense /
 * DS5Dongle / DS4 / Sony VID USB audio avoidance vs normal USB DACs) and explicit output modes.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, application = Application.class)
public class AudioOutputRoutingTest {
    private static final int TYPE_USB_HEADSET = 22;
    private static final int TYPE_BLE_HEADSET = 26;
    private static final int TYPE_HDMI_EARC = 29;

    @Test
    public void autoPrefersHdmiWhenDs5DongleOrDualSenseIsAttachedOnFireTv() {
        OutputDevice[] fireTvWithDs5Dongle = {
                new OutputDevice(10, AudioDeviceInfo.TYPE_HDMI, "HDMI"),
                new OutputDevice(20, AudioDeviceInfo.TYPE_USB_DEVICE, "DS5Dongle"),
        };
        assertEquals(10, AudioOutputSupport.resolvePreferredDeviceId("auto", true, false, fireTvWithDs5Dongle));

        OutputDevice[] fireTvWithEarcAndDualSense = {
                new OutputDevice(11, AudioDeviceInfo.TYPE_HDMI, "HDMI"),
                new OutputDevice(12, AudioDeviceInfo.TYPE_HDMI_ARC, "HDMI ARC"),
                new OutputDevice(13, TYPE_HDMI_EARC, "HDMI eARC"),
                new OutputDevice(21, TYPE_USB_HEADSET, "DualSense Wireless Controller"),
        };
        assertEquals("eARC wins over ARC and plain HDMI", 13,
                AudioOutputSupport.resolvePreferredDeviceId("auto", true, false, fireTvWithEarcAndDualSense));

        OutputDevice[] fireTvWithSonyVidGenericUsb = {
                new OutputDevice(10, AudioDeviceInfo.TYPE_HDMI, "Fire TV HDMI"),
                new OutputDevice(22, AudioDeviceInfo.TYPE_USB_DEVICE, "USB-Audio"),
        };
        assertEquals("Sony VID 0x054c composite HID+Audio dongle is avoided even with generic USB name", 10,
                AudioOutputSupport.resolvePreferredDeviceId("auto", true, true, fireTvWithSonyVidGenericUsb));
    }

    @Test
    public void autoPrefersSpeakerOnPhoneWithUsbControllerAndPreservesHeadsets() {
        OutputDevice[] phoneWithDualSense = {
                new OutputDevice(2, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "Speaker"),
                new OutputDevice(25, TYPE_USB_HEADSET, "Wireless Controller"),
        };
        assertEquals(2, AudioOutputSupport.resolvePreferredDeviceId("auto", false, false, phoneWithDualSense));

        OutputDevice[] phoneWithBtAndDualSense = {
                new OutputDevice(2, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "Speaker"),
                new OutputDevice(8, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Galaxy Buds"),
                new OutputDevice(25, TYPE_USB_HEADSET, "DualSense Wireless Controller"),
        };
        assertEquals("Real Bluetooth headphones stay preferred over built-in speaker", 8,
                AudioOutputSupport.resolvePreferredDeviceId("auto", false, false, phoneWithBtAndDualSense));
    }

    @Test
    public void autoLeavesNormalUsbDacsAndHeadsetsUntouched() {
        OutputDevice[] normalUsbDac = {
                new OutputDevice(2, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "Speaker"),
                new OutputDevice(10, AudioDeviceInfo.TYPE_HDMI, "HDMI"),
                new OutputDevice(30, TYPE_USB_HEADSET, "Apple USB-C to 3.5mm Headphone Jack Adapter"),
        };
        assertEquals("No controller USB audio attached -> AAUDIO_UNSPECIFIED (0)", 0,
                AudioOutputSupport.resolvePreferredDeviceId("auto", false, false, normalUsbDac));
        assertEquals(0, AudioOutputSupport.resolvePreferredDeviceId("auto", true, false, normalUsbDac));
    }

    @Test
    public void autoPreservesRealUsbDacAlongsideDualSenseEvenWhenSonyUsbControllerIsAttached() {
        OutputDevice[] dualSenseAndFiio = {
                new OutputDevice(2, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "Speaker"),
                new OutputDevice(10, AudioDeviceInfo.TYPE_HDMI, "HDMI"),
                new OutputDevice(20, TYPE_USB_HEADSET, "DualSense Wireless Controller"),
                new OutputDevice(31, AudioDeviceInfo.TYPE_USB_DEVICE, "FiiO KA13 USB Audio"),
        };
        assertEquals("Real FiiO USB Audio DAC must not be skipped when DualSense is also attached", 31,
                AudioOutputSupport.resolvePreferredDeviceId("auto", true, true, dualSenseAndFiio));
        assertEquals(31,
                AudioOutputSupport.resolvePreferredDeviceId("auto", false, true,
                        java.util.Collections.singleton("DualSense Wireless Controller"), dualSenseAndFiio));

        OutputDevice[] dualSenseAndAppleDongle = {
                new OutputDevice(2, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "Speaker"),
                new OutputDevice(20, TYPE_USB_HEADSET, "DualSense Wireless Controller"),
                new OutputDevice(32, TYPE_USB_HEADSET, "Apple USB-C to 3.5mm Headphone Jack Adapter"),
        };
        assertEquals("Real Apple USB-C headset adapter must stay preferred over speaker", 32,
                AudioOutputSupport.resolvePreferredDeviceId("auto", false, true, dualSenseAndAppleDongle));

        OutputDevice[] genericSonyDongleAndFiio = {
                new OutputDevice(10, AudioDeviceInfo.TYPE_HDMI, "HDMI"),
                new OutputDevice(22, AudioDeviceInfo.TYPE_USB_DEVICE, "USB-Audio"),
                new OutputDevice(33, AudioDeviceInfo.TYPE_USB_DEVICE, "FiiO USB Audio DAC"),
        };
        assertEquals("Matching Sony UsbDevice productName avoids only the dongle and keeps the FiiO DAC", 33,
                AudioOutputSupport.resolvePreferredDeviceId("auto", true, true,
                        java.util.Collections.singleton("USB-Audio"), genericSonyDongleAndFiio));
    }

    @Test
    public void explicitModesSelectMatchingDeviceAndFallbackToUnspecifiedWhenAbsent() {
        OutputDevice[] all = {
                new OutputDevice(2, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "Speaker"),
                new OutputDevice(9, AudioDeviceInfo.TYPE_HDMI, "HDMI"),
                new OutputDevice(10, AudioDeviceInfo.TYPE_HDMI_ARC, "HDMI ARC"),
                new OutputDevice(8, TYPE_BLE_HEADSET, "LE Audio"),
                new OutputDevice(7, AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, "Sony XM5"),
                new OutputDevice(20, TYPE_USB_HEADSET, "DualSense Wireless Controller"),
                new OutputDevice(21, AudioDeviceInfo.TYPE_USB_DEVICE, "Fiio DAC"),
        };
        assertEquals(10, AudioOutputSupport.resolvePreferredDeviceId("hdmi", true, false, all));
        assertEquals(2, AudioOutputSupport.resolvePreferredDeviceId("speaker", false, false, all));
        assertEquals(7, AudioOutputSupport.resolvePreferredDeviceId("bluetooth", false, false, all));
        assertEquals("USB mode prefers real USB DAC over controller audio when both exist", 21,
                AudioOutputSupport.resolvePreferredDeviceId("usb", false, false, all));

        // When only speaker exists, requesting HDMI or Bluetooth gracefully returns 0 (system default).
        OutputDevice[] speakerOnly = { new OutputDevice(2, AudioDeviceInfo.TYPE_BUILTIN_SPEAKER, "Speaker") };
        assertEquals(0, AudioOutputSupport.resolvePreferredDeviceId("hdmi", false, false, speakerOnly));
        assertEquals(0, AudioOutputSupport.resolvePreferredDeviceId("bluetooth", false, false, speakerOnly));
        assertEquals(0, AudioOutputSupport.resolvePreferredDeviceId("usb", false, false, speakerOnly));
    }

    @Test
    public void normalizeOutputPreferenceDefaultsUnknownValuesToAuto() {
        assertEquals("auto", AudioOutputSupport.normalizeOutputPreference(null));
        assertEquals("auto", AudioOutputSupport.normalizeOutputPreference(""));
        assertEquals("auto", AudioOutputSupport.normalizeOutputPreference("unknown"));
        assertEquals("hdmi", AudioOutputSupport.normalizeOutputPreference("hdmi"));
        assertEquals("speaker", AudioOutputSupport.normalizeOutputPreference("speaker"));
        assertEquals("bluetooth", AudioOutputSupport.normalizeOutputPreference("bluetooth"));
        assertEquals("usb", AudioOutputSupport.normalizeOutputPreference("usb"));
    }
}
