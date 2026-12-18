//! SteamOS and Steam Deck Gamescope VRR safeguards:
//! - [`overlay_warning`]: non-blocking pre-launch and Stream Doctor hint when VRR is enabled under
//!   SteamOS Gamescope while Steam's Performance Overlay (MangoApp) is confirmed Off (level 0).
//! - [`gr10_recovery`]: opt-in pre-stream BenQ GR10 dock VRR recovery when a VRR-capable external
//!   display connected through a directly attached GR10 loses its DRM `vrr_capable` state.

pub mod gr10_recovery;
pub mod overlay_warning;
