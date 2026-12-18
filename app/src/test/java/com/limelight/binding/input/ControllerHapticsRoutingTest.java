package com.limelight.binding.input;

import android.app.Activity;
import android.app.Application;
import com.limelight.binding.input.driver.AbstractController;
import com.limelight.nvstream.NvConnection;
import com.limelight.nvstream.StreamConfiguration;
import com.limelight.nvstream.http.ComputerDetails;
import com.limelight.nvstream.input.ControllerPacket;
import com.limelight.nvstream.jni.MoonBridge;
import com.limelight.preferences.PreferenceConfiguration;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.android.controller.ActivityController;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, application = Application.class,
        shadows = com.limelight.PcViewLifecycleTest.NoNativeMoonBridge.class,
        instrumentedPackages = "com.limelight.nvstream.jni")
public class ControllerHapticsRoutingTest {
    @Test
    public void routesOnlyToReadySlotsAndRetiresOldControllerBeforeSlotReuse() {
        try (ActivityController<Activity> activity = Robolectric.buildActivity(Activity.class).create()) {
            NvConnection connection = new NvConnection(null,
                    new ComputerDetails.AddressTuple("127.0.0.1", 47989), 47984, "test",
                    new StreamConfiguration.Builder().build(), null, null);
            ControllerHandler handler = new ControllerHandler(activity.get(), connection, null, new PreferenceConfiguration());
            Pad first = new Pad(true), second = new Pad(true), unsupported = new Pad(false);
            ControllerHandler.UsbDeviceContext a = register(handler, first, (short)0);
            ControllerHandler.UsbDeviceContext b = register(handler, second, (short)1);
            ControllerHandler.UsbDeviceContext c = register(handler, unsupported, (short)2);
            try {
                byte[] pcm = {1, 0, 2, 0};
                handler.handleControllerHaptics((short)1, 4, pcm);
                handler.handleControllerHaptics((short)2, 4, pcm);
                handler.handleControllerHaptics((short)15, 4, pcm);
                assertEquals(0, first.received);
                assertEquals(1, second.received);
                assertEquals(0, unsupported.received);
                a.destroy();
                handler.handleControllerHaptics((short)0, 5, pcm);
                assertEquals(0, first.received);
                ControllerHandler.UsbDeviceContext replacement = register(handler, second, (short)0);
                a.destroy(); // Late cleanup must not remove the replacement slot.
                handler.handleControllerHaptics((short)0, 6, pcm);
                assertEquals(2, second.received);
                handler.stop();
                handler.handleControllerHaptics((short)0, 7, pcm);
                assertEquals(2, second.received);
                replacement.destroy();
            }
            finally {
                a.destroy(); b.destroy(); c.destroy();
                handler.destroy();
            }
        }
    }

    @Test
    public void rumbleRoutingNeverDeadlocksWithSynchronizedHandlerDisconnect() throws Exception {
        try (ActivityController<Activity> activity = Robolectric.buildActivity(Activity.class).create()) {
            NvConnection connection = new NvConnection(null,
                    new ComputerDetails.AddressTuple("127.0.0.1", 47989), 47984, "test",
                    new StreamConfiguration.Builder().build(), null, null);
            ControllerHandler handler = new ControllerHandler(activity.get(), connection, null, new PreferenceConfiguration());
            Pad pad = new Pad(true);
            ControllerHandler.UsbDeviceContext ctx = register(handler, pad, (short) 0);
            handler.usbDeviceContexts.put(pad.getControllerId(), ctx);
            try {
                // Deterministic AB-BA check: hold synchronized(handler) on the main thread (just
                // like onInputDeviceRemoved / deviceRemoved) while a background thread enters
                // handler.rumbleLock and queries handler.usb.usbPadsOf(0) via submitAudioHapticsRumble.
                CountDownLatch workerDone = new CountDownLatch(1);
                AtomicReference<Throwable> workerError = new AtomicReference<>();
                Thread worker = new Thread(() -> {
                    try {
                        for (int i = 0; i < 20; i++) {
                            handler.submitAudioHapticsRumble((short) (1000 + i), (short) (500 + i));
                            handler.submitAuthoredFallbackRumble((short) 0, (short) (2000 + i), (short) (1000 + i));
                        }
                    } catch (Throwable t) {
                        workerError.set(t);
                    } finally {
                        workerDone.countDown();
                    }
                }, "RumbleLockOrderTest");

                synchronized (handler) {
                    worker.start();
                    // If usbPadsOf() tried to acquire synchronized(handler), worker would deadlock
                    // here forever. It must complete cleanly while handler's monitor is held.
                    assertTrue("Rumble router deadlocked waiting on synchronized(handler)",
                            workerDone.await(5, TimeUnit.SECONDS));
                    // Now acquire handler.rumbleLock while still holding synchronized(handler),
                    // matching disconnect paths (releaseControllerNumber -> resetSlot).
                    handler.rumble.resetSlot((short) 0);
                    handler.setHardwareWaveformActive((short) 0, false);
                }
                worker.join(2000);
                assertNull("Unexpected exception in rumble worker", workerError.get());
                assertTrue("USB pad should have received rumble commands", pad.rumbleCount > 0);
            } finally {
                ctx.destroy();
                handler.destroy();
            }
        }
    }

    @Test
    public void rapidUsbStartDoubleTapClearsUsbStartTappingWhileHoldIsArmed() {
        try (ActivityController<Activity> activity = Robolectric.buildActivity(Activity.class).create()) {
            NvConnection connection = new NvConnection(null,
                    new ComputerDetails.AddressTuple("127.0.0.1", 47989), 47984, "test",
                    new StreamConfiguration.Builder().build(), null, null);
            ControllerHandler handler = new ControllerHandler(activity.get(), connection, null, new PreferenceConfiguration());
            Pad pad = new Pad(true);
            ControllerHandler.UsbDeviceContext ctx = register(handler, pad, (short) 0);
            handler.usbDeviceContexts.put(pad.getControllerId(), ctx);
            final int[] sentButtons = new int[1];
            handler.setRadialWheelHost(new ControllerHandler.RadialWheelHost() {
                @Override public StartRadialWheelState.StartDownAction onStartDown(Object key, boolean repeat) {
                    return StartRadialWheelState.StartDownAction.HOLD_START;
                }
                @Override public StartRadialWheelState.StartUpAction onStartUp(Object key) {
                    return StartRadialWheelState.StartUpAction.TAP;
                }
                @Override public boolean onChord(Object key) { return false; }
                @Override public boolean isOverlayVisible() { return false; }
                @Override public boolean isWheelOpen() { return false; }
                @Override public void onStickInput(float x, float y) { }
                @Override public void onHatInput(float x, float y) { }
                @Override public boolean onButtonWhileOverlayVisible(int keyCode, boolean pressed) { return false; }
                @Override public void dismiss(boolean keepSwallowingIfHeld) { }
            });
            try {
                // Tap 1: press then release Start -> enters usbStartTapping window.
                handler.reportControllerState(pad.getControllerId(), ControllerPacket.PLAY_FLAG, 0, 0, 0, 0, 0, 0);
                handler.reportControllerState(pad.getControllerId(), 0, 0, 0, 0, 0, 0, 0);
                assertTrue("First quick Start release should arm usbStartTapping", ctx.usbStartTapping);

                // Tap 2 within the 25 ms window: Start-down arms HOLD_START and must clear
                // usbStartTapping so PLAY_FLAG is not leaked into the report.
                handler.reportControllerState(pad.getControllerId(), ControllerPacket.PLAY_FLAG, 0, 0, 0, 0, 0, 0);
                sentButtons[0] = ctx.inputMap;
                assertFalse("Fresh Start-down must clear usbStartTapping", ctx.usbStartTapping);
                assertNull("Fresh Start-down must cancel pending usbStartTapEnd", ctx.usbStartTapEnd);
                assertEquals("PLAY_FLAG must not leak while radial hold is armed",
                        0, sentButtons[0] & ControllerPacket.PLAY_FLAG);
            } finally {
                ctx.destroy();
                handler.destroy();
            }
        }
    }

    private static ControllerHandler.UsbDeviceContext register(ControllerHandler handler, Pad pad, short slot) {
        ControllerHandler.UsbDeviceContext context = handler.new UsbDeviceContext();
        context.device = pad;
        context.assignedControllerNumber = true;
        context.controllerNumber = slot;
        context.sendControllerArrival();
        return context;
    }

    private static class Pad extends AbstractController {
        int received;
        int rumbleCount;
        Pad(boolean ready) {
            super(0, null, 0x054c, 0x0ce6);
            capabilities = ready ? MoonBridge.LI_CCAP_HAPTICS_PCM : MoonBridge.LI_CCAP_RUMBLE;
        }
        @Override public void controllerHaptics(int sequence, byte[] pcm) { received++; }
        @Override public boolean start() { return true; }
        @Override public void stop() { }
        @Override public void rumble(short low, short high) { rumbleCount++; }
        @Override public void rumbleTriggers(short left, short right) { }
    }
}
