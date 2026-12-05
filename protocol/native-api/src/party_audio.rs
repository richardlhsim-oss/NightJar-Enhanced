//! Couch Party Audio (`/api/native/v1/audio/party`), while the host lists
//! [`crate::feature::AUDIO_PARTY`].
//!
//! `GET /audio/party` reads the caller's live mix, party voice slots, and host PC
//! speaker output state; `POST /audio/party` updates the caller's own mix or per-slot
//! overrides (and, for the session owner or Host control, toggles PC speaker mirroring).

use serde::{Deserialize, Serialize};

/// Voice ducking depth applied to game audio while another participant speaks.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum DuckingLevel {
    #[default]
    Off,
    Subtle,
    Clear,
    #[serde(other)]
    Unknown,
}

/// Host PC physical speaker output mode during a stream.
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(rename_all = "snake_case")]
pub enum HostOutputMode {
    #[default]
    RemoteOnly,
    CouchMirror,
    #[serde(other)]
    Unknown,
}

/// Current host PC speaker mirror status inside `GET`/`POST /audio/party`.
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct HostOutputState {
    #[serde(default)]
    pub mode: HostOutputMode,
    #[serde(default)]
    pub configurable: bool,
    #[serde(default)]
    pub endpoint_name: Option<String>,
    #[serde(default)]
    pub reason: Option<String>,
    #[serde(default)]
    pub message: Option<String>,
}

/// Caller's own game/voice balance and ducking settings.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct OwnMix {
    #[serde(default = "default_pct")]
    pub game_volume_pct: u16,
    #[serde(default = "default_pct")]
    pub voice_volume_pct: u16,
    #[serde(default)]
    pub ducking: DuckingLevel,
    #[serde(default)]
    pub muted: bool,
}

fn default_pct() -> u16 {
    100
}

impl Default for OwnMix {
    fn default() -> Self {
        Self {
            game_volume_pct: 100,
            voice_volume_pct: 100,
            ducking: DuckingLevel::Off,
            muted: false,
        }
    }
}

/// One participant slot as seen from the caller's perspective.
#[derive(Clone, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct SlotMix {
    pub slot_id: u32,
    #[serde(default)]
    pub device_name: String,
    #[serde(default)]
    pub is_owner: bool,
    #[serde(default)]
    pub is_self: bool,
    #[serde(default)]
    pub mic_active: bool,
    #[serde(default)]
    pub speaking: bool,
    #[serde(default)]
    pub muted_for_me: bool,
    #[serde(default = "default_pct")]
    pub volume_pct: u16,
    #[serde(default)]
    pub pan: i16,
}

/// Answer to `GET /audio/party` and `POST /audio/party`.
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
pub struct PartyAudioState {
    #[serde(default)]
    pub revision: u64,
    #[serde(default)]
    pub active: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub reason: Option<String>,
    #[serde(default)]
    pub caller_slot_id: u32,
    #[serde(default)]
    pub caller_is_owner: bool,
    #[serde(default)]
    pub host_output: HostOutputState,
    #[serde(default)]
    pub own_mix: OwnMix,
    #[serde(default)]
    pub slots: Vec<SlotMix>,
}

/// Partial update to the caller's own mix inside [`PartyAudioWrite`].
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct OwnMixWrite {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub game_volume_pct: Option<u16>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub voice_volume_pct: Option<u16>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub ducking: Option<DuckingLevel>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub muted: Option<bool>,
}

/// Per-slot override inside [`PartyAudioWrite`].
#[derive(Clone, Copy, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct SlotUpdate {
    pub slot_id: u32,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub muted_for_me: Option<bool>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub volume_pct: Option<u16>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub pan: Option<i16>,
}

/// Request body of `POST /api/native/v1/audio/party`.
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct PartyAudioWrite {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub own_mix: Option<OwnMixWrite>,
    #[serde(default, skip_serializing_if = "Vec::is_empty")]
    pub slot_updates: Vec<SlotUpdate>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub host_output_mode: Option<HostOutputMode>,
}

/// Reason codes reported in `host_output.reason` or `PartyAudioState.reason`.
pub mod reason {
    pub const NO_SESSION: &str = "no_session";
    pub const ENDPOINT_UNAVAILABLE: &str = "endpoint_unavailable";
    pub const NOT_SESSION_OWNER: &str = "not_session_owner";
    pub const DISABLED: &str = "disabled";
}
