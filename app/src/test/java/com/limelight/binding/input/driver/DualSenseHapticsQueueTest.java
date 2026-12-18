package com.limelight.binding.input.driver;

import org.junit.Test;
import java.util.Arrays;
import static org.junit.Assert.*;

public class DualSenseHapticsQueueTest {
    private static final long NOW = 1_000_000_000L;

    private static byte[] pcm(int frames, int value) {
        byte[] data = new byte[frames * 4];
        Arrays.fill(data, (byte)value);
        return data;
    }

    private static byte[] stereoPcm(int frames, short left, short right) {
        byte[] data = new byte[frames * 4];
        for (int i = 0; i < frames; i++) {
            int off = i * 4;
            data[off] = (byte)(left & 0xFF);
            data[off + 1] = (byte)((left >>> 8) & 0xFF);
            data[off + 2] = (byte)(right & 0xFF);
            data[off + 3] = (byte)((right >>> 8) & 0xFF);
        }
        return data;
    }

    private static short sampleAt(byte[] usb, int frame, int byteOffset) {
        int off = frame * 8 + byteOffset;
        return (short)((usb[off] & 0xFF) | (usb[off + 1] << 8));
    }

    @Test
    public void preservesSignedActuatorChannelsAndNeverWritesSpeakerChannels() {
        DualSenseHapticsQueue queue = new DualSenseHapticsQueue();
        byte[] input = stereoPcm(240, (short)32767, (short)-32768);
        queue.offer(10, input, NOW);
        queue.offer(11, stereoPcm(240, (short)0x1234, (short)0xedcc), NOW);
        input[0] = 0; // Callback data is borrowed; queue must own its copy.
        byte[] usb = new byte[DualSenseHapticsQueue.USB_BYTES];
        assertTrue(queue.render(usb, NOW));
        // Speaker channels (bytes 0..3 of every 8-byte USB frame) stay completely silent.
        for (int frame = 0; frame < DualSenseHapticsQueue.USB_FRAMES; frame++) {
            assertEquals(0, sampleAt(usb, frame, 0));
            assertEquals(0, sampleAt(usb, frame, 2));
        }
        // After the 96-frame linear fade-in, signed actuator values are preserved verbatim.
        assertEquals((short)32767, sampleAt(usb, DualSenseHapticsQueue.FADE_FRAMES, 4));
        assertEquals((short)-32768, sampleAt(usb, DualSenseHapticsQueue.FADE_FRAMES, 6));
    }

    @Test
    public void carriesFiveMillisecondBlocksAcrossFourMillisecondUsbSubmissions() {
        DualSenseHapticsQueue queue = new DualSenseHapticsQueue();
        queue.offer(0, pcm(240, 1), NOW);
        queue.offer(1, pcm(240, 2), NOW);
        byte[] usb = new byte[DualSenseHapticsQueue.USB_BYTES];
        queue.render(usb, NOW);
        queue.render(usb, NOW + 4_000_000L);
        for (int frame = 0; frame < 192; frame++) assertEquals(frame < 48 ? 1 : 2, usb[frame * 8 + 4]);
    }

    @Test
    public void rejectsLateAndDuplicateBlocksAcrossSequenceWrapAndPreservesSinglePacketGap() {
        DualSenseHapticsQueue queue = new DualSenseHapticsQueue();
        queue.offer(-1, pcm(240, 1), NOW);
        queue.offer(0, pcm(240, 2), NOW);
        queue.offer(-1, pcm(240, 9), NOW);
        queue.offer(0, pcm(240, 9), NOW);
        assertEquals(480, queue.queuedFrames());
        // A 1-packet gap (0 -> 2) preserves previously queued chunks.
        queue.offer(2, pcm(240, 3), NOW);
        assertEquals(720, queue.queuedFrames());
        byte[] usb = new byte[DualSenseHapticsQueue.USB_BYTES];
        queue.render(usb, NOW);
        assertEquals(1, usb[DualSenseHapticsQueue.FADE_FRAMES * 8 + 4]);
        // A larger gap (2 -> 5) discards stale queued chunks.
        queue.offer(5, pcm(240, 4), NOW);
        assertEquals(240, queue.queuedFrames());
    }

    @Test
    public void boundsBacklogByEvictingOldestAndDropsStaleSamplesAfterASchedulerStall() {
        DualSenseHapticsQueue queue = new DualSenseHapticsQueue();
        // Push 18 packets (4320 frames > 3840 cap): oldest 2 evicted, newest 16 preserved.
        for (int i = 0; i < 18; i++) queue.offer(i, pcm(240, i + 1), NOW);
        assertEquals(DualSenseHapticsQueue.MAX_FRAMES, queue.queuedFrames());
        byte[] usb = new byte[DualSenseHapticsQueue.USB_BYTES];
        queue.render(usb, NOW);
        // Packet index 2 (value 3) is now at the front after evicting packets 0 and 1.
        assertEquals(3, usb[DualSenseHapticsQueue.FADE_FRAMES * 8 + 4]);
        // A fresh queue drops stale packets once STALE_NS (80 ms) elapses.
        DualSenseHapticsQueue stale = new DualSenseHapticsQueue();
        stale.offer(0, pcm(240, 5), NOW);
        stale.offer(1, pcm(240, 6), NOW);
        stale.render(usb, NOW + DualSenseHapticsQueue.STALE_NS);
        assertArrayEquals(new byte[usb.length], usb);
    }

    @Test
    public void threePacketBurstDrainedAt11MsAnd21MsPreservesThirdPacket() {
        DualSenseHapticsQueue queue = new DualSenseHapticsQueue();
        queue.offer(0, stereoPcm(240, (short)4000, (short)-4000), NOW);
        queue.offer(1, stereoPcm(240, (short)6000, (short)-6000), NOW);
        queue.offer(2, stereoPcm(240, (short)8000, (short)-8000), NOW);

        byte[] usb = new byte[DualSenseHapticsQueue.USB_BYTES];
        // Drain packets 0 & 1 across callbacks at +11 ms, leaving packet 2 buffered.
        queue.render(usb, NOW + 11_000_000L, 0, true);
        queue.render(usb, NOW + 15_000_000L, 0, true);
        queue.render(usb, NOW + 19_000_000L, 0, true);
        // Packet 2 starts at frame 96 of the third callback; remaining 144 frames drain at +21 ms.
        assertEquals((short)8000, sampleAt(usb, 191, 0));
        queue.render(usb, NOW + 21_000_000L, 0, true);
        assertEquals((short)8000, sampleAt(usb, 0, 0));
        assertEquals((short)8000, sampleAt(usb, 143, 0));
        // Frames 144..191 begin the smooth fade-out rather than hard-dropping to 0.
        assertTrue(sampleAt(usb, 144, 0) > 7000);
        assertTrue(sampleAt(usb, 191, 0) < sampleAt(usb, 144, 0));
    }

    @Test
    public void underrunAndTailFadeBoundsSampleToSampleDelta() {
        DualSenseHapticsQueue queue = new DualSenseHapticsQueue();
        // Single packet while idle waits for the 480-frame watermark, then flushes at START_FLUSH_NS.
        queue.offer(0, stereoPcm(240, (short)20000, (short)-20000), NOW);
        byte[] usb = new byte[DualSenseHapticsQueue.USB_BYTES];
        queue.render(usb, NOW + 5_000_000L, 0, true);
        assertArrayEquals(new byte[usb.length], usb);
        assertEquals(240, queue.queuedFrames());

        int maxStep = 20000 / DualSenseHapticsQueue.FADE_FRAMES + 2;
        int prevL = 0;
        int prevR = 0;
        // Flush at +15 ms and drain 2 USB submissions (384 frames covers 240 PCM + 96 fade-out + silence).
        for (int cb = 0; cb < 2; cb++) {
            queue.render(usb, NOW + DualSenseHapticsQueue.START_FLUSH_NS + cb * 4_000_000L, 0, true);
            for (int f = 0; f < DualSenseHapticsQueue.USB_FRAMES; f++) {
                int l = sampleAt(usb, f, 0);
                int r = sampleAt(usb, f, 2);
                assertTrue("L step too large at cb=" + cb + " f=" + f + ": " + prevL + " -> " + l,
                        Math.abs(l - prevL) <= maxStep);
                assertTrue("R step too large at cb=" + cb + " f=" + f + ": " + prevR + " -> " + r,
                        Math.abs(r - prevR) <= maxStep);
                prevL = l;
                prevR = r;
            }
        }
        assertEquals(0, prevL);
        assertEquals(0, prevR);
    }

    @Test
    public void silentHostCannotKeepRumbleDisabledAndOldDataCannotRestartIt() {
        DualSenseHapticsQueue queue = new DualSenseHapticsQueue();
        queue.offer(0, pcm(240, 0), NOW);
        assertFalse(queue.active(NOW));
        queue.offer(1, pcm(240, 1), NOW);
        queue.offer(2, pcm(240, 0), NOW + DualSenseHapticsQueue.IDLE_NS);
        assertFalse(queue.active(NOW + DualSenseHapticsQueue.IDLE_NS));
        queue.offer(1, pcm(240, 1), NOW + DualSenseHapticsQueue.IDLE_NS);
        assertFalse(queue.active(NOW + DualSenseHapticsQueue.IDLE_NS));
        queue.clear();
        queue.offer(0, pcm(1, 2), NOW + DualSenseHapticsQueue.IDLE_NS);
        assertTrue(queue.active(NOW + DualSenseHapticsQueue.IDLE_NS));
    }

    @Test
    public void rejectsMalformedSamplesAndKeepsControllersIndependent() {
        DualSenseHapticsQueue first = new DualSenseHapticsQueue();
        DualSenseHapticsQueue second = new DualSenseHapticsQueue();
        for (byte[] invalid : new byte[][] {null, new byte[0], new byte[3], pcm(241, 1)}) {
            first.offer(10, invalid, NOW);
        }
        first.offer(0, pcm(240, 1), NOW);
        first.offer(1, pcm(240, 1), NOW);
        second.offer(0, pcm(240, 2), NOW);
        second.offer(1, pcm(240, 2), NOW);
        first.clear();
        byte[] usb = new byte[DualSenseHapticsQueue.USB_BYTES];
        first.render(usb, NOW);
        assertArrayEquals(new byte[usb.length], usb);
        second.render(usb, NOW);
        assertEquals(2, usb[DualSenseHapticsQueue.FADE_FRAMES * 8 + 4]);
    }
}
