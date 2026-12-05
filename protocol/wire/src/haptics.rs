//! Nonary's Moonlight PCM haptics extension (ControllerHaptics.h).
//! Wire constants and payload framing shared by host and client.
use std::time::{Duration, Instant};

pub const FEATURE: u32 = 0x04;
pub const CAPABILITY: u16 = 0x8000;
pub const PACKET_TYPE: u16 = 0x5601;
pub const CHANNEL: u8 = 8;
pub const HEADER_BYTES: usize = 12;
pub const FRAMES: usize = 240;
pub const FRAME_BYTES: usize = 4;
pub const MAX_PAYLOAD: usize = HEADER_BYTES + FRAMES * FRAME_BYTES;
pub const MAX_AGE: Duration = Duration::from_millis(20);

/// Validate and parse a 12-byte-header S16LE stereo PCM payload shared by
/// controller haptics (`0x5601`) and USB controller speaker/microphone (`0x5533`/`0x5534`).
pub fn parse_pcm(payload: &[u8]) -> Option<(u16, u32, &[u8])> {
    if payload.len() < HEADER_BYTES || payload[..2] != [1, 1] || payload[10..12] != [0, 0] {
        return None;
    }
    let id = u16::from_le_bytes([payload[2], payload[3]]);
    let frames = usize::from(u16::from_le_bytes([payload[8], payload[9]]));
    if id >= 16
        || !(1..=FRAMES).contains(&frames)
        || payload.len() != HEADER_BYTES + frames * FRAME_BYTES
    {
        return None;
    }
    Some((
        id,
        u32::from_le_bytes([payload[4], payload[5], payload[6], payload[7]]),
        &payload[HEADER_BYTES..],
    ))
}

/// `MlHapticsValidate`: whether `payload` is a valid PCM haptics/controller-audio block.
pub fn validate_pcm(payload: &[u8]) -> bool {
    parse_pcm(payload).is_some()
}

/// Encode a PCM haptics/controller-audio block; `None` for controller >= 16 or
/// sample slices outside `1..=FRAMES` whole stereo S16LE frames.
pub fn encode_pcm(controller: u16, sequence: u32, samples: &[u8]) -> Option<Vec<u8>> {
    let frames = samples.len() / FRAME_BYTES;
    if controller >= 16
        || !samples.len().is_multiple_of(FRAME_BYTES)
        || !(1..=FRAMES).contains(&frames)
    {
        return None;
    }
    let mut bytes = Vec::with_capacity(HEADER_BYTES + samples.len());
    bytes.extend_from_slice(&[1, 1]);
    bytes.extend_from_slice(&controller.to_le_bytes());
    bytes.extend_from_slice(&sequence.to_le_bytes());
    bytes.extend_from_slice(&(frames as u16).to_le_bytes());
    bytes.extend_from_slice(&[0, 0]);
    bytes.extend_from_slice(samples);
    Some(bytes)
}

#[derive(Debug, PartialEq)]
pub struct Frame {
    pub id: u16,
    pub sequence: u32,
    pub created: Instant,
    pub samples: Vec<u8>,
}

impl Frame {
    pub fn payload(&self) -> Option<Vec<u8>> {
        encode_pcm(self.id, self.sequence, &self.samples)
    }
}
