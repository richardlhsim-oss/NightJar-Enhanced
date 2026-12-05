package com.limelight.nativeapi;

import com.limelight.nvstream.jni.Json;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * GET/POST {@code /api/native/v1/audio/party} and binary {@code 0x554C} StateSync model for
 * Couch Party Audio routing and per-listener spatial mixing.
 */
public final class NativePartyAudio {
    private static final int WIRE_VERSION = 1;
    private static final int WIRE_OP_STATE_SYNC = 4;
    private static final int WIRE_HEADER_BYTES = 24;
    private static final int WIRE_SLOT_BYTES = 12;
    private static final int WIRE_MAX_SLOTS = 8;
    private static final int WIRE_UNITY_Q15 = 32768;
    private static final int WIRE_MAX_PAN_Q15 = 32767;
    private static final int WIRE_DUCK_SUBTLE_Q15 = 16422;
    private static final int WIRE_DUCK_CLEAR_Q15 = 8231;

    private static final int FLAG_MUTED = 1 << 0;
    private static final int FLAG_DUCKING_ENABLED = 1 << 1;
    private static final int FLAG_HOST_COUCH_MIRROR = 1 << 2;
    private static final int FLAG_PARTY_ACTIVE = 1 << 3;

    private static final int SLOT_FLAG_MUTED = 1 << 0;
    private static final int SLOT_FLAG_SPEAKING = 1 << 1;
    private static final int SLOT_FLAG_IS_SELF = 1 << 2;
    private static final int SLOT_FLAG_IS_OWNER = 1 << 3;
    private static final int SLOT_FLAG_MIC_ACTIVE = 1 << 4;

    private NativePartyAudio() {}

    public enum DuckingLevel {
        OFF("off", 0),
        SUBTLE("subtle", 1),
        CLEAR("clear", 2);

        public final String wire;
        public final int code;

        DuckingLevel(String wire, int code) {
            this.wire = wire;
            this.code = code;
        }

        public static DuckingLevel parse(String raw) {
            if ("subtle".equals(raw)) return SUBTLE;
            if ("clear".equals(raw)) return CLEAR;
            return OFF;
        }

        public static DuckingLevel fromWire(boolean enabled, int duckDepthQ15) {
            if (!enabled) return OFF;
            return duckDepthQ15 <= (WIRE_DUCK_SUBTLE_Q15 + WIRE_DUCK_CLEAR_Q15) / 2 ? CLEAR : SUBTLE;
        }
    }

    public enum HostOutputMode {
        REMOTE_ONLY("remote_only"),
        COUCH_MIRROR("couch_mirror");

        public final String wire;

        HostOutputMode(String wire) {
            this.wire = wire;
        }

        public static HostOutputMode parse(String raw) {
            return "couch_mirror".equals(raw) ? COUCH_MIRROR : REMOTE_ONLY;
        }
    }

    public static final class HostOutput {
        public final HostOutputMode mode;
        public final boolean configurable;
        public final String endpointName;
        public final String reason;
        public final String message;

        public HostOutput(HostOutputMode mode, boolean configurable, String endpointName,
                          String reason, String message) {
            this.mode = mode;
            this.configurable = configurable;
            this.endpointName = endpointName;
            this.reason = reason;
            this.message = message;
        }

        public HostOutput withMode(HostOutputMode nextMode) {
            return new HostOutput(nextMode, configurable, endpointName, reason, message);
        }
    }

    public static final class OwnMix {
        public final int gameVolumePct;
        public final int voiceVolumePct;
        public final DuckingLevel ducking;
        public final boolean muted;

        public OwnMix(int gameVolumePct, int voiceVolumePct, DuckingLevel ducking, boolean muted) {
            this.gameVolumePct = Math.max(0, Math.min(100, gameVolumePct));
            this.voiceVolumePct = Math.max(0, Math.min(200, voiceVolumePct));
            this.ducking = ducking == null ? DuckingLevel.OFF : ducking;
            this.muted = muted;
        }
    }

    public static final class SlotMix {
        public final int slotId;
        public final String deviceName;
        public final boolean isOwner;
        public final boolean isSelf;
        public final boolean micActive;
        public final boolean speaking;
        public final boolean mutedForMe;
        public final int volumePct;
        public final int pan;

        public SlotMix(int slotId, String deviceName, boolean isOwner, boolean isSelf,
                       boolean micActive, boolean speaking, boolean mutedForMe, int volumePct, int pan) {
            this.slotId = slotId;
            this.deviceName = deviceName == null ? "" : deviceName;
            this.isOwner = isOwner;
            this.isSelf = isSelf;
            this.micActive = micActive;
            this.speaking = speaking;
            this.mutedForMe = mutedForMe;
            this.volumePct = Math.max(0, Math.min(200, volumePct));
            this.pan = Math.max(-100, Math.min(100, pan));
        }

        public SlotMix withOverrides(boolean nextMuted, int nextVolumePct, int nextPan) {
            return new SlotMix(slotId, deviceName, isOwner, isSelf, micActive, speaking,
                    nextMuted, nextVolumePct, nextPan);
        }
    }

    public static final class State {
        public final long revision;
        public final boolean active;
        public final String reason;
        public final int callerSlotId;
        public final boolean callerIsOwner;
        public final HostOutput hostOutput;
        public final OwnMix ownMix;
        public final List<SlotMix> slots;

        public State(long revision, boolean active, String reason, int callerSlotId,
                     boolean callerIsOwner, HostOutput hostOutput, OwnMix ownMix, List<SlotMix> slots) {
            this.revision = revision;
            this.active = active;
            this.reason = reason;
            this.callerSlotId = callerSlotId;
            this.callerIsOwner = callerIsOwner;
            this.hostOutput = hostOutput;
            this.ownMix = ownMix;
            this.slots = Collections.unmodifiableList(new ArrayList<>(slots));
        }

        public State withOwnMix(OwnMix nextMix) {
            return new State(revision, active, reason, callerSlotId, callerIsOwner, hostOutput, nextMix, slots);
        }

        public State withSlot(SlotMix updated) {
            List<SlotMix> copy = new ArrayList<>(slots.size());
            for (SlotMix slot : slots) {
                copy.add(slot.slotId == updated.slotId ? updated : slot);
            }
            return new State(revision, active, reason, callerSlotId, callerIsOwner, hostOutput, ownMix, copy);
        }

        public State withHostOutputMode(HostOutputMode nextMode) {
            return new State(revision, active, reason, callerSlotId, callerIsOwner,
                    hostOutput.withMode(nextMode), ownMix, slots);
        }
    }

    public static final class Write {
        public OwnMix ownMix;
        public SlotMix slotUpdate;
        public HostOutputMode hostOutputMode;

        public static Write ownMix(OwnMix mix) {
            Write w = new Write();
            w.ownMix = mix;
            return w;
        }

        public static Write slot(SlotMix slot) {
            Write w = new Write();
            w.slotUpdate = slot;
            return w;
        }

        public static Write hostOutput(HostOutputMode mode) {
            Write w = new Write();
            w.hostOutputMode = mode;
            return w;
        }

        public String toJson() {
            Json.Obj root = Json.obj();
            if (ownMix != null) {
                root.put("own_mix", Json.obj()
                        .put("game_volume_pct", ownMix.gameVolumePct)
                        .put("voice_volume_pct", ownMix.voiceVolumePct)
                        .put("ducking", ownMix.ducking.wire)
                        .put("muted", ownMix.muted));
            }
            if (slotUpdate != null) {
                root.put("slot_updates", Json.arr().add(Json.obj()
                        .put("slot_id", slotUpdate.slotId)
                        .put("muted_for_me", slotUpdate.mutedForMe)
                        .put("volume_pct", slotUpdate.volumePct)
                        .put("pan", slotUpdate.pan)));
            }
            if (hostOutputMode != null) {
                root.put("host_output_mode", hostOutputMode.wire);
            }
            return root.toString();
        }
    }

    public static State parse(Json.Obj json) {
        Json.Obj ho = json.optObject("host_output");
        HostOutput hostOutput = ho == null
                ? new HostOutput(HostOutputMode.REMOTE_ONLY, false, null, null, null)
                : new HostOutput(
                        HostOutputMode.parse(ho.optString("mode", "remote_only")),
                        ho.optBoolean("configurable", false),
                        ho.isNull("endpoint_name") ? null : ho.optString("endpoint_name", null),
                        ho.isNull("reason") ? null : ho.optString("reason", null),
                        ho.isNull("message") ? null : ho.optString("message", null));
        Json.Obj om = json.optObject("own_mix");
        OwnMix ownMix = om == null
                ? new OwnMix(100, 100, DuckingLevel.OFF, false)
                : new OwnMix(
                        om.optInt("game_volume_pct", 100),
                        om.optInt("voice_volume_pct", 100),
                        DuckingLevel.parse(om.optString("ducking", "off")),
                        om.optBoolean("muted", false));
        List<SlotMix> slots = new ArrayList<>();
        Json.Arr arr = json.optArray("slots");
        for (int i = 0; arr != null && i < arr.length(); i++) {
            Json.Obj s = arr.getObject(i);
            slots.add(new SlotMix(
                    s.optInt("slot_id", 0),
                    s.optString("device_name", ""),
                    s.optBoolean("is_owner", false),
                    s.optBoolean("is_self", false),
                    s.optBoolean("mic_active", false),
                    s.optBoolean("speaking", false),
                    s.optBoolean("muted_for_me", false),
                    s.optInt("volume_pct", 100),
                    s.optInt("pan", 0)));
        }
        return new State(
                json.optLong("revision"),
                json.optBoolean("active", false),
                json.isNull("reason") ? null : json.optString("reason", null),
                json.optInt("caller_slot_id", 0),
                json.optBoolean("caller_is_owner", false),
                hostOutput,
                ownMix,
                slots);
    }

    /**
     * Merges a host-to-client {@code 0x554C} {@code StateSync} wire payload into {@code current}
     * (preserving device names and endpoint metadata from {@code GET /audio/party}). Returns
     * {@code null} if the payload is malformed or not a version-1 StateSync frame.
     */
    public static State applyWireStateSync(State current, byte[] payload) {
        if (payload == null || payload.length < WIRE_HEADER_BYTES) return null;
        ByteBuffer buf = ByteBuffer.wrap(payload).order(ByteOrder.LITTLE_ENDIAN);
        int version = buf.get(0) & 0xFF;
        int opcode = buf.get(1) & 0xFF;
        if (version != WIRE_VERSION || opcode != WIRE_OP_STATE_SYNC) return null;
        int flags = buf.getShort(2) & 0xFFFF;
        long revision = buf.getInt(4) & 0xFFFFFFFFL;
        int gameGainQ15 = buf.getShort(8) & 0xFFFF;
        int voiceGainQ15 = buf.getShort(10) & 0xFFFF;
        int duckDepthQ15 = buf.getShort(12) & 0xFFFF;
        int slotCount = buf.get(20) & 0xFF;
        if (slotCount > WIRE_MAX_SLOTS || payload.length < WIRE_HEADER_BYTES + slotCount * WIRE_SLOT_BYTES) {
            return null;
        }

        boolean muted = (flags & FLAG_MUTED) != 0;
        boolean duckEnabled = (flags & FLAG_DUCKING_ENABLED) != 0;
        boolean couchMirror = (flags & FLAG_HOST_COUCH_MIRROR) != 0;
        boolean active = (flags & FLAG_PARTY_ACTIVE) != 0;
        OwnMix ownMix = new OwnMix(
                gainQ15ToPct(gameGainQ15, 100),
                gainQ15ToPct(voiceGainQ15, 200),
                DuckingLevel.fromWire(duckEnabled, duckDepthQ15),
                muted);
        HostOutputMode mode = couchMirror ? HostOutputMode.COUCH_MIRROR : HostOutputMode.REMOTE_ONLY;
        HostOutput hostOutput = current == null
                ? new HostOutput(mode, false, null, null, null)
                : current.hostOutput.withMode(mode);

        int callerSlotId = current == null ? 0 : current.callerSlotId;
        boolean callerIsOwner = current != null && current.callerIsOwner;
        List<SlotMix> slots = new ArrayList<>(slotCount);
        for (int i = 0; i < slotCount; i++) {
            int off = WIRE_HEADER_BYTES + i * WIRE_SLOT_BYTES;
            int slotId = buf.getInt(off);
            int sFlags = buf.getShort(off + 4) & 0xFFFF;
            int sGainQ15 = buf.getShort(off + 6) & 0xFFFF;
            short sPanQ15 = buf.getShort(off + 8);
            boolean isSelf = (sFlags & SLOT_FLAG_IS_SELF) != 0;
            boolean isOwner = (sFlags & SLOT_FLAG_IS_OWNER) != 0;
            if (isSelf) {
                callerSlotId = slotId;
                callerIsOwner = isOwner;
            }
            String existingName = findSlotName(current, slotId);
            String name = existingName != null ? existingName : "Player " + slotId;
            slots.add(new SlotMix(
                    slotId,
                    name,
                    isOwner,
                    isSelf,
                    (sFlags & SLOT_FLAG_MIC_ACTIVE) != 0,
                    (sFlags & SLOT_FLAG_SPEAKING) != 0,
                    (sFlags & SLOT_FLAG_MUTED) != 0,
                    gainQ15ToPct(sGainQ15, 200),
                    panQ15ToPct(sPanQ15)));
        }
        return new State(
                revision,
                active,
                current == null ? null : current.reason,
                callerSlotId,
                callerIsOwner,
                hostOutput,
                ownMix,
                slots);
    }

    /**
     * Merges an HTTP {@code GET/POST /api/native/v1/audio/party} response with {@code current}.
     * When {@code current} already carries a newer {@code 0x554C} wire revision
     * ({@code current.revision > fetched.revision}), preserves the live wire state while filling
     * in HTTP-only metadata ({@code hostOutput.configurable}/{@code endpointName}/{@code reason}/{@code message},
     * top-level {@code reason}, and participant {@code deviceName}s).
     */
    public static State mergeHttpRefresh(State current, State fetched) {
        if (fetched == null) return current;
        if (current == null || current.revision <= fetched.revision) return fetched;

        HostOutput baseHo = current.hostOutput;
        HostOutput httpHo = fetched.hostOutput;
        HostOutput mergedHo;
        if (httpHo != null) {
            HostOutputMode mode = baseHo != null ? baseHo.mode : httpHo.mode;
            mergedHo = new HostOutput(
                    mode,
                    httpHo.configurable,
                    httpHo.endpointName != null ? httpHo.endpointName : (baseHo != null ? baseHo.endpointName : null),
                    httpHo.reason != null ? httpHo.reason : (baseHo != null ? baseHo.reason : null),
                    httpHo.message != null ? httpHo.message : (baseHo != null ? baseHo.message : null));
        } else {
            mergedHo = baseHo;
        }

        String mergedReason = fetched.reason != null ? fetched.reason : current.reason;
        List<SlotMix> mergedSlots = new ArrayList<>(current.slots.size());
        for (SlotMix slot : current.slots) {
            String httpName = findSlotName(fetched, slot.slotId);
            String name = (httpName != null && !httpName.isEmpty()) ? httpName : slot.deviceName;
            mergedSlots.add(new SlotMix(
                    slot.slotId,
                    name,
                    slot.isOwner,
                    slot.isSelf,
                    slot.micActive,
                    slot.speaking,
                    slot.mutedForMe,
                    slot.volumePct,
                    slot.pan));
        }
        return new State(
                current.revision,
                current.active,
                mergedReason,
                current.callerSlotId,
                current.callerIsOwner,
                mergedHo,
                current.ownMix,
                mergedSlots);
    }

    private static String findSlotName(State state, int slotId) {
        if (state == null) return null;
        for (SlotMix s : state.slots) {
            if (s.slotId == slotId && !s.deviceName.isEmpty()) return s.deviceName;
        }
        return null;
    }

    private static int gainQ15ToPct(int q15, int maxPct) {
        int pct = (int) (((long) q15 * 100L + (WIRE_UNITY_Q15 / 2L)) / WIRE_UNITY_Q15);
        return Math.max(0, Math.min(maxPct, pct));
    }

    private static int panQ15ToPct(short panQ15) {
        int clamped = Math.max(-WIRE_MAX_PAN_Q15, Math.min(WIRE_MAX_PAN_Q15, panQ15));
        int rounded = clamped >= 0
                ? (clamped * 100 + WIRE_MAX_PAN_Q15 / 2) / WIRE_MAX_PAN_Q15
                : (clamped * 100 - WIRE_MAX_PAN_Q15 / 2) / WIRE_MAX_PAN_Q15;
        return Math.max(-100, Math.min(100, rounded));
    }
}
