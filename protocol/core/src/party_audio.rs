//! Couch Party Audio control-stream wire format (`0x554C`), bidirectional and reliable.
//!
//! Little-endian, versioned (`version = 1`), zero heap allocations to decode fixed command frames:
//!
//! | Offset | Size | Field | Semantics |
//! | --- | --- | --- | --- |
//! | 0 | `u8` | `version` | `1` (unknown versions rejected cleanly) |
//! | 1 | `u8` | `opcode` | `1` = `SetOwnMix`, `2` = `SetGuestSlot`, `3` = `SetHostOutput`, `4` = `StateSync` |
//! | 2 | `u16` | `flags` | bit 0: `muted`, bit 1: `ducking_enabled`, bit 2: `host_couch_mirror`, bit 3: `party_active` |
//! | 4 | `u32` | `revision` | Monotonic party-mix revision |
//! | 8 | `u16` | `game_gain_q15` | `0..=32768` (`32768` = 1.00x) |
//! | 10 | `u16` | `voice_gain_q15` | `0..=65535` (`32768` = 1.00x, `65535` ~= 2.00x) |
//! | 12 | `u16` | `duck_depth_q15` | `8192..=32768` (`32768` = off, `16422` = -6 dB, `8231` = -12 dB) |
//! | 14 | `i16` | `target_pan_q15` | `-32767..=32767` (`0` = center) |
//! | 16 | `u32` | `target_slot_id` | `0` for own stream; guest slot id for `SetGuestSlot` |
//! | 20 | `u8` | `slot_count` | `0` for opcodes 1-3; `0..=8` trailing 12-byte [`SlotSummary`] records for `StateSync` |
//! | 21 | `[u8; 3]` | `reserved` | `0` |

use alloc::vec::Vec;

/// Control-stream message type (`client/protocol/core/src/ids.rs`).
pub const PARTY_AUDIO_CONTROL_MESSAGE_TYPE: u16 = 0x554C;
/// `/serverinfo` XML element advertising Couch Party Audio support.
pub const SERVERINFO_FIELD: &str = "PartyAudioVersion";
/// Value of [`SERVERINFO_FIELD`].
pub const SERVERINFO_VERSION: u8 = 1;
/// `/launch` and `/resume` opt-in query parameter (`rlPartyAudio=1`).
pub const LAUNCH_PARAMETER: &str = "rlPartyAudio";
/// Wire format version written by this crate.
pub const VERSION: u8 = 1;
/// Fixed command payload size (opcodes 1-3) and header size of `StateSync` (opcode 4).
pub const PARTY_AUDIO_CMD_BYTES: usize = 24;
/// Trailing per-slot summary record size in `StateSync`.
pub const SLOT_SUMMARY_BYTES: usize = 12;
/// Maximum slots carried by one `StateSync` frame.
pub const MAX_SLOTS: usize = 8;
/// Maximum `StateSync` payload size (24 + 8 * 12 = 120 bytes).
pub const MAX_STATE_SYNC_BYTES: usize = PARTY_AUDIO_CMD_BYTES + MAX_SLOTS * SLOT_SUMMARY_BYTES;

/// Unity Q15 gain (1.00x).
pub const UNITY_GAIN_Q15: u16 = 32_768;
/// Maximum game gain in Q15 (1.00x).
pub const MAX_GAME_GAIN_Q15: u16 = 32_768;
/// Maximum voice gain in Q15 (~2.00x).
pub const MAX_VOICE_GAIN_Q15: u16 = u16::MAX;
/// Ducking disabled (1.00x).
pub const DUCK_OFF_Q15: u16 = 32_768;
/// Subtle ducking (-6 dB).
pub const DUCK_SUBTLE_Q15: u16 = 16_422;
/// Clear ducking (-12 dB).
pub const DUCK_CLEAR_Q15: u16 = 8_231;
/// Minimum allowed duck depth in Q15 (-12.04 dB).
pub const MIN_DUCK_Q15: u16 = 8_192;
/// Hard-left stereo pan in Q15.
pub const MIN_PAN_Q15: i16 = -32_767;
/// Hard-right stereo pan in Q15.
pub const MAX_PAN_Q15: i16 = 32_767;

/// Header `flags` bits on [`PartyAudioCommand`] and [`PartyAudioState`].
pub mod flags {
    pub const MUTED: u16 = 1 << 0;
    pub const DUCKING_ENABLED: u16 = 1 << 1;
    pub const HOST_COUCH_MIRROR: u16 = 1 << 2;
    pub const PARTY_ACTIVE: u16 = 1 << 3;
    pub const KNOWN: u16 = MUTED | DUCKING_ENABLED | HOST_COUCH_MIRROR | PARTY_ACTIVE;
}

/// Per-slot `flags` bits on [`SlotSummary`].
pub mod slot_flags {
    pub const MUTED: u16 = 1 << 0;
    pub const SPEAKING: u16 = 1 << 1;
    pub const IS_SELF: u16 = 1 << 2;
    pub const IS_OWNER: u16 = 1 << 3;
    pub const MIC_ACTIVE: u16 = 1 << 4;
    pub const KNOWN: u16 = MUTED | SPEAKING | IS_SELF | IS_OWNER | MIC_ACTIVE;
}

/// Whether the launch query parameter opts this stream into `0x554C`.
pub fn requested(value: Option<&str>) -> bool {
    value.is_some_and(|v| v.trim() == "1")
}

/// Converts a volume percentage (`0..=max_pct`, where `100` is unity) to Q15 gain.
pub fn pct_to_gain_q15(pct: u16, max_pct: u16) -> u16 {
    let clamped = pct.min(max_pct) as u32;
    let raw = (clamped * u32::from(UNITY_GAIN_Q15) + 50) / 100;
    raw.min(u32::from(u16::MAX)) as u16
}

/// Converts a Q15 gain back to a volume percentage (`0..=200`).
pub fn gain_q15_to_pct(q15: u16) -> u16 {
    let pct = (u32::from(q15) * 100 + u32::from(UNITY_GAIN_Q15 / 2)) / u32::from(UNITY_GAIN_Q15);
    pct.min(200) as u16
}

/// Converts a stereo pan percentage (`-100..=100`) to Q15 (`-32767..=32767`).
pub fn pan_pct_to_q15(pan_pct: i16) -> i16 {
    let clamped = i32::from(pan_pct.clamp(-100, 100));
    let rounded = if clamped >= 0 {
        (clamped * i32::from(MAX_PAN_Q15) + 50) / 100
    } else {
        (clamped * i32::from(MAX_PAN_Q15) - 50) / 100
    };
    rounded.clamp(i32::from(MIN_PAN_Q15), i32::from(MAX_PAN_Q15)) as i16
}

/// Converts a Q15 stereo pan (`-32767..=32767`) to percentage (`-100..=100`).
pub fn pan_q15_to_pct(pan_q15: i16) -> i16 {
    let clamped = i32::from(pan_q15.clamp(MIN_PAN_Q15, MAX_PAN_Q15));
    let rounded = if clamped >= 0 {
        (clamped * 100 + i32::from(MAX_PAN_Q15) / 2) / i32::from(MAX_PAN_Q15)
    } else {
        (clamped * 100 - i32::from(MAX_PAN_Q15) / 2) / i32::from(MAX_PAN_Q15)
    };
    rounded.clamp(-100, 100) as i16
}

/// Wire opcode at offset 1.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
#[repr(u8)]
pub enum Opcode {
    /// Client -> Host: update caller's game volume, voice volume, ducking and mute.
    SetOwnMix = 1,
    /// Client -> Host: update caller's per-guest mute, gain and stereo pan.
    SetGuestSlot = 2,
    /// Client -> Host (owner only): toggle host PC couch-speaker mirror output.
    SetHostOutput = 3,
    /// Host -> Client: authoritative party mix and slot summary snapshot.
    StateSync = 4,
}

impl Opcode {
    pub fn from_u8(value: u8) -> Option<Self> {
        match value {
            1 => Some(Self::SetOwnMix),
            2 => Some(Self::SetGuestSlot),
            3 => Some(Self::SetHostOutput),
            4 => Some(Self::StateSync),
            _ => None,
        }
    }
}

/// Per-slot state record inside [`PartyAudioState`].
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq)]
pub struct SlotSummary {
    pub slot_id: u32,
    pub flags: u16,
    pub gain_q15: u16,
    pub pan_q15: i16,
}

impl SlotSummary {
    pub fn encode(&self) -> [u8; SLOT_SUMMARY_BYTES] {
        let mut out = [0u8; SLOT_SUMMARY_BYTES];
        out[0..4].copy_from_slice(&self.slot_id.to_le_bytes());
        out[4..6].copy_from_slice(&(self.flags & slot_flags::KNOWN).to_le_bytes());
        out[6..8].copy_from_slice(&self.gain_q15.to_le_bytes());
        out[8..10].copy_from_slice(&self.pan_q15.clamp(MIN_PAN_Q15, MAX_PAN_Q15).to_le_bytes());
        out
    }

    pub fn decode(bytes: &[u8]) -> Option<Self> {
        if bytes.len() < SLOT_SUMMARY_BYTES {
            return None;
        }
        let slot_id = u32::from_le_bytes([bytes[0], bytes[1], bytes[2], bytes[3]]);
        let flags = u16::from_le_bytes([bytes[4], bytes[5]]) & slot_flags::KNOWN;
        let gain_q15 = u16::from_le_bytes([bytes[6], bytes[7]]);
        let pan_q15 = i16::from_le_bytes([bytes[8], bytes[9]]);
        if pan_q15 < MIN_PAN_Q15 {
            return None;
        }
        Some(Self {
            slot_id,
            flags,
            gain_q15,
            pan_q15,
        })
    }

    pub fn is_valid(&self) -> bool {
        self.pan_q15 >= MIN_PAN_Q15 && (self.flags & !slot_flags::KNOWN) == 0
    }
}

/// Fixed 24-byte Client -> Host command (`Opcode::SetOwnMix`, `SetGuestSlot`, `SetHostOutput`).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct PartyAudioCommand {
    pub opcode: Opcode,
    pub flags: u16,
    pub revision: u32,
    pub game_gain_q15: u16,
    pub voice_gain_q15: u16,
    pub duck_depth_q15: u16,
    pub target_pan_q15: i16,
    pub target_slot_id: u32,
}

impl PartyAudioCommand {
    pub fn is_valid(&self) -> bool {
        matches!(
            self.opcode,
            Opcode::SetOwnMix | Opcode::SetGuestSlot | Opcode::SetHostOutput
        ) && (self.flags & !flags::KNOWN) == 0
            && self.game_gain_q15 <= MAX_GAME_GAIN_Q15
            && (MIN_DUCK_Q15..=DUCK_OFF_Q15).contains(&self.duck_depth_q15)
            && self.target_pan_q15 >= MIN_PAN_Q15
    }

    pub fn encode(&self) -> Option<[u8; PARTY_AUDIO_CMD_BYTES]> {
        if !self.is_valid() {
            return None;
        }
        let mut out = [0u8; PARTY_AUDIO_CMD_BYTES];
        encode_header(
            &mut out,
            self.opcode,
            self.flags & flags::KNOWN,
            self.revision,
            self.game_gain_q15,
            self.voice_gain_q15,
            self.duck_depth_q15,
            self.target_pan_q15,
            self.target_slot_id,
            0,
        );
        Some(out)
    }

    /// Zero-allocation decode of a fixed command frame.
    pub fn decode(bytes: &[u8]) -> Option<Self> {
        let header = decode_header(bytes)?;
        if header.opcode == Opcode::StateSync || header.slot_count != 0 {
            return None;
        }
        Some(Self {
            opcode: header.opcode,
            flags: header.flags,
            revision: header.revision,
            game_gain_q15: header.game_gain_q15,
            voice_gain_q15: header.voice_gain_q15,
            duck_depth_q15: header.duck_depth_q15,
            target_pan_q15: header.target_pan_q15,
            target_slot_id: header.target_slot_id,
        })
    }
}

/// Host -> Client authoritative snapshot (`Opcode::StateSync`).
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct PartyAudioState {
    pub flags: u16,
    pub revision: u32,
    pub game_gain_q15: u16,
    pub voice_gain_q15: u16,
    pub duck_depth_q15: u16,
    pub target_pan_q15: i16,
    pub target_slot_id: u32,
    pub slots: Vec<SlotSummary>,
}

impl PartyAudioState {
    pub fn is_valid(&self) -> bool {
        (self.flags & !flags::KNOWN) == 0
            && self.game_gain_q15 <= MAX_GAME_GAIN_Q15
            && (MIN_DUCK_Q15..=DUCK_OFF_Q15).contains(&self.duck_depth_q15)
            && self.target_pan_q15 >= MIN_PAN_Q15
            && self.slots.len() <= MAX_SLOTS
            && self.slots.iter().all(SlotSummary::is_valid)
    }

    pub fn encode(&self) -> Option<Vec<u8>> {
        if !self.is_valid() {
            return None;
        }
        let mut out =
            Vec::with_capacity(PARTY_AUDIO_CMD_BYTES + self.slots.len() * SLOT_SUMMARY_BYTES);
        let mut header = [0u8; PARTY_AUDIO_CMD_BYTES];
        encode_header(
            &mut header,
            Opcode::StateSync,
            self.flags & flags::KNOWN,
            self.revision,
            self.game_gain_q15,
            self.voice_gain_q15,
            self.duck_depth_q15,
            self.target_pan_q15,
            self.target_slot_id,
            self.slots.len() as u8,
        );
        out.extend_from_slice(&header);
        for slot in &self.slots {
            out.extend_from_slice(&slot.encode());
        }
        Some(out)
    }

    pub fn decode(bytes: &[u8]) -> Option<Self> {
        let header = decode_header(bytes)?;
        if header.opcode != Opcode::StateSync {
            return None;
        }
        let count = usize::from(header.slot_count);
        if count > MAX_SLOTS {
            return None;
        }
        let needed = PARTY_AUDIO_CMD_BYTES + count * SLOT_SUMMARY_BYTES;
        if bytes.len() < needed {
            return None;
        }
        let mut slots = Vec::with_capacity(count);
        for index in 0..count {
            let start = PARTY_AUDIO_CMD_BYTES + index * SLOT_SUMMARY_BYTES;
            slots.push(SlotSummary::decode(
                &bytes[start..start + SLOT_SUMMARY_BYTES],
            )?);
        }
        Some(Self {
            flags: header.flags,
            revision: header.revision,
            game_gain_q15: header.game_gain_q15,
            voice_gain_q15: header.voice_gain_q15,
            duck_depth_q15: header.duck_depth_q15,
            target_pan_q15: header.target_pan_q15,
            target_slot_id: header.target_slot_id,
            slots,
        })
    }
}

/// Either direction of a `0x554C` control message.
#[derive(Clone, Debug, PartialEq, Eq)]
pub enum PartyAudioMessage {
    Command(PartyAudioCommand),
    State(PartyAudioState),
}

impl PartyAudioMessage {
    pub fn encode(&self) -> Option<Vec<u8>> {
        match self {
            Self::Command(cmd) => cmd.encode().map(|b| b.to_vec()),
            Self::State(state) => state.encode(),
        }
    }

    pub fn decode(bytes: &[u8]) -> Option<Self> {
        let header = decode_header(bytes)?;
        match header.opcode {
            Opcode::StateSync => PartyAudioState::decode(bytes).map(Self::State),
            Opcode::SetOwnMix | Opcode::SetGuestSlot | Opcode::SetHostOutput => {
                PartyAudioCommand::decode(bytes).map(Self::Command)
            }
        }
    }
}

struct Header {
    opcode: Opcode,
    flags: u16,
    revision: u32,
    game_gain_q15: u16,
    voice_gain_q15: u16,
    duck_depth_q15: u16,
    target_pan_q15: i16,
    target_slot_id: u32,
    slot_count: u8,
}

#[allow(clippy::too_many_arguments)]
fn encode_header(
    out: &mut [u8; PARTY_AUDIO_CMD_BYTES],
    opcode: Opcode,
    flags: u16,
    revision: u32,
    game_gain_q15: u16,
    voice_gain_q15: u16,
    duck_depth_q15: u16,
    target_pan_q15: i16,
    target_slot_id: u32,
    slot_count: u8,
) {
    out[0] = VERSION;
    out[1] = opcode as u8;
    out[2..4].copy_from_slice(&flags.to_le_bytes());
    out[4..8].copy_from_slice(&revision.to_le_bytes());
    out[8..10].copy_from_slice(&game_gain_q15.to_le_bytes());
    out[10..12].copy_from_slice(&voice_gain_q15.to_le_bytes());
    out[12..14].copy_from_slice(&duck_depth_q15.to_le_bytes());
    out[14..16].copy_from_slice(&target_pan_q15.to_le_bytes());
    out[16..20].copy_from_slice(&target_slot_id.to_le_bytes());
    out[20] = slot_count;
    out[21..24].fill(0);
}

fn decode_header(bytes: &[u8]) -> Option<Header> {
    if bytes.len() < PARTY_AUDIO_CMD_BYTES || bytes[0] != VERSION {
        return None;
    }
    let opcode = Opcode::from_u8(bytes[1])?;
    let flags = u16::from_le_bytes([bytes[2], bytes[3]]) & flags::KNOWN;
    let revision = u32::from_le_bytes([bytes[4], bytes[5], bytes[6], bytes[7]]);
    let game_gain_q15 = u16::from_le_bytes([bytes[8], bytes[9]]);
    let voice_gain_q15 = u16::from_le_bytes([bytes[10], bytes[11]]);
    let duck_depth_q15 = u16::from_le_bytes([bytes[12], bytes[13]]);
    let target_pan_q15 = i16::from_le_bytes([bytes[14], bytes[15]]);
    let target_slot_id = u32::from_le_bytes([bytes[16], bytes[17], bytes[18], bytes[19]]);
    let slot_count = bytes[20];
    if game_gain_q15 > MAX_GAME_GAIN_Q15
        || !(MIN_DUCK_Q15..=DUCK_OFF_Q15).contains(&duck_depth_q15)
        || target_pan_q15 < MIN_PAN_Q15
    {
        return None;
    }
    Some(Header {
        opcode,
        flags,
        revision,
        game_gain_q15,
        voice_gain_q15,
        duck_depth_q15,
        target_pan_q15,
        target_slot_id,
        slot_count,
    })
}

#[cfg(test)]
mod tests {
    use super::*;
    use alloc::vec;

    #[test]
    fn round_trips_all_four_opcodes() {
        for opcode in [
            Opcode::SetOwnMix,
            Opcode::SetGuestSlot,
            Opcode::SetHostOutput,
        ] {
            let cmd = PartyAudioCommand {
                opcode,
                flags: flags::DUCKING_ENABLED | flags::HOST_COUCH_MIRROR,
                revision: 42,
                game_gain_q15: 27_853,
                voice_gain_q15: 49_152,
                duck_depth_q15: DUCK_SUBTLE_Q15,
                target_pan_q15: -11_468,
                target_slot_id: if opcode == Opcode::SetGuestSlot { 2 } else { 0 },
            };
            let wire = cmd.encode().unwrap();
            assert_eq!(wire.len(), PARTY_AUDIO_CMD_BYTES);
            assert_eq!(PartyAudioCommand::decode(&wire), Some(cmd));
            assert_eq!(
                PartyAudioMessage::decode(&wire),
                Some(PartyAudioMessage::Command(cmd))
            );
            // Trailing bytes ignored for forward compatibility.
            let mut extended = wire.to_vec();
            extended.extend_from_slice(&[0xAA, 0xBB, 0xCC]);
            assert_eq!(PartyAudioCommand::decode(&extended), Some(cmd));
        }

        let state = PartyAudioState {
            flags: flags::PARTY_ACTIVE | flags::DUCKING_ENABLED,
            revision: 12,
            game_gain_q15: UNITY_GAIN_Q15,
            voice_gain_q15: 39_322,
            duck_depth_q15: DUCK_CLEAR_Q15,
            target_pan_q15: 0,
            target_slot_id: 1,
            slots: vec![
                SlotSummary {
                    slot_id: 1,
                    flags: slot_flags::IS_SELF | slot_flags::IS_OWNER,
                    gain_q15: UNITY_GAIN_Q15,
                    pan_q15: 0,
                },
                SlotSummary {
                    slot_id: 2,
                    flags: slot_flags::SPEAKING | slot_flags::MIC_ACTIVE,
                    gain_q15: 40_000,
                    pan_q15: -11_468,
                },
            ],
        };
        let wire = state.encode().unwrap();
        assert_eq!(wire.len(), PARTY_AUDIO_CMD_BYTES + 2 * SLOT_SUMMARY_BYTES);
        assert_eq!(PartyAudioState::decode(&wire), Some(state.clone()));
        assert_eq!(
            PartyAudioMessage::decode(&wire),
            Some(PartyAudioMessage::State(state))
        );
    }

    #[test]
    fn rejects_malformed_lengths_versions_and_ranges() {
        let valid = PartyAudioCommand {
            opcode: Opcode::SetOwnMix,
            flags: 0,
            revision: 1,
            game_gain_q15: UNITY_GAIN_Q15,
            voice_gain_q15: UNITY_GAIN_Q15,
            duck_depth_q15: DUCK_OFF_Q15,
            target_pan_q15: 0,
            target_slot_id: 0,
        }
        .encode()
        .unwrap();

        // Truncated command
        assert_eq!(PartyAudioMessage::decode(&valid[..23]), None);
        // Unknown version
        let mut bad_ver = valid;
        bad_ver[0] = 2;
        assert_eq!(PartyAudioMessage::decode(&bad_ver), None);
        // Unknown opcode
        let mut bad_op = valid;
        bad_op[1] = 9;
        assert_eq!(PartyAudioMessage::decode(&bad_op), None);
        // Game gain above 32768
        let mut bad_game = valid;
        bad_game[8..10].copy_from_slice(&32_769u16.to_le_bytes());
        assert_eq!(PartyAudioMessage::decode(&bad_game), None);
        // Duck depth below 8192 or above 32768
        let mut bad_duck = valid;
        bad_duck[12..14].copy_from_slice(&8_191u16.to_le_bytes());
        assert_eq!(PartyAudioMessage::decode(&bad_duck), None);
        // Pan == i16::MIN
        let mut bad_pan = valid;
        bad_pan[14..16].copy_from_slice(&i16::MIN.to_le_bytes());
        assert_eq!(PartyAudioMessage::decode(&bad_pan), None);
        // Command with non-zero slot_count
        let mut bad_slots = valid;
        bad_slots[20] = 1;
        assert_eq!(PartyAudioMessage::decode(&bad_slots), None);
        // StateSync truncated or exceeding MAX_SLOTS
        let mut trunc_state = valid;
        trunc_state[1] = Opcode::StateSync as u8;
        trunc_state[20] = 2;
        assert_eq!(PartyAudioState::decode(&trunc_state), None);
        let mut too_many = vec![0u8; PARTY_AUDIO_CMD_BYTES + 9 * SLOT_SUMMARY_BYTES];
        too_many[..PARTY_AUDIO_CMD_BYTES].copy_from_slice(&valid);
        too_many[1] = Opcode::StateSync as u8;
        too_many[20] = 9;
        assert_eq!(PartyAudioState::decode(&too_many), None);
    }

    #[test]
    fn pct_and_pan_conversions_round_trip() {
        for pct in 0..=200u16 {
            let q15 = pct_to_gain_q15(pct, 200);
            assert_eq!(gain_q15_to_pct(q15), pct, "pct={pct}");
        }
        for pan in -100..=100i16 {
            let q15 = pan_pct_to_q15(pan);
            assert_eq!(pan_q15_to_pct(q15), pan, "pan={pan}");
        }
        assert!(requested(Some("1")));
        assert!(!requested(Some("0")));
        assert!(!requested(None));
    }
}
