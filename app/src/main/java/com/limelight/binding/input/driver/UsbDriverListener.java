package com.limelight.binding.input.driver;

public interface UsbDriverListener {
    void reportControllerState(int controllerId, int buttonFlags,
                               float leftStickX, float leftStickY,
                               float rightStickX, float rightStickY,
                               float leftTrigger, float rightTrigger);

    void reportControllerTouch(int controllerId, byte eventType, int pointerId, float x, float y, float pressure);
    default void reportControllerTouch(int controllerId, byte eventType, byte touchpad, int pointerId, float x, float y, float pressure) {
        reportControllerTouch(controllerId, eventType, pointerId, x, y, pressure);
    }
    void reportControllerMotion(int controllerId, byte motionType, float x, float y, float z);
    void reportControllerBattery(int controllerId, byte state, byte percentage);

    /** Delivers an asynchronously queried 84-byte {@code 0x5500_0008} Steam Controller attributes packet. */
    default void reportSteamAttributes(int controllerId, byte[] packet) {}

    void deviceRemoved(AbstractController controller);
    void deviceAdded(AbstractController controller);

    // The driver for this attached USB device could not start, so it will not be handed over.
    default void deviceStartFailed(int usbDeviceId) {}
}
