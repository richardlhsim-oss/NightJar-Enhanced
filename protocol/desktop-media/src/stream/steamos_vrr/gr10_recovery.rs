//! Opt-in pre-stream BenQ GR10 dock HDMI VRR recovery for Steam Deck / SteamOS.
//!
//! When a VRR-capable display attached to a Steam Deck (`Valve` `Jupiter` / `Galileo`) through a
//! directly connected BenQ GR10 dock (`04a5:b103`, optionally behind the dock's integrated USB2
//! hub `04a5:b105` on fixed port 5) reports `vrr_capable == 0` on `card0-DP-1`, the user may opt
//! in (`steamos_dock_vrr_recovery`, default `false`) to reset the GR10 PD controller once before
//! streaming and wait for the same dock, display identity, VRR capability, and any prior USB
//! Ethernet default route to return.
//!
//! Adapted in Rust from `Nonary/moonlight-qt` (`app/streaming/gr10recovery.{h,cpp}`, commit
//! `6a6a3c630f35`, GPL-3.0). Runs strictly off the UI thread, uses ordinary user DRM and USB
//! access (no root helper), enforces a cross-process lock (`flock` on Linux) plus single-attempt
//! and 60-second cooldown guards, and has zero side effects when disabled or on non-matching
//! docks/displays.

use std::any::Any;
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, Ordering};

use serde::{Deserialize, Serialize};

use crate::strings::{en, tr};

/// BenQ USB vendor ID (`04a5`) and GR10 PD controller (`b103`) / integrated USB2 hub (`b105`).
pub const BENQ_VENDOR_ID: &str = "04a5";
pub const GR10_PD_PRODUCT_ID: &str = "b103";
pub const GR10_HUB_PRODUCT_ID: &str = "b105";

/// Minimum interval between reset attempts (60 seconds).
pub const COOLDOWN_MS: i64 = 60_000;
/// Pre-reset settle delay before re-checking topology and issuing the USB control transfer.
pub const SETTLE_MS: i64 = 600;
/// Maximum time spent waiting for dock re-enumeration, display VRR capability, and USB Ethernet.
pub const WAIT_DEADLINE_MS: i64 = 30_000;
/// Poll step while waiting for dock and display recovery.
pub const POLL_STEP_MS: i64 = 500;

/// Localized non-blocking warning when USB permissions prevent accessing the BenQ GR10 dock.
pub const WARN_USB_ACCESS_EN: &str =
    en("Nightjar could not access the BenQ GR10 dock. Check USB device permissions for your user.");
/// Localized non-blocking warning when a GR10 dock recovery attempt fails.
pub const WARN_RECOVERY_FAILED_EN: &str = en(
    "Nightjar could not restore BenQ GR10 dock VRR. Check the dock connection and log for details.",
);

/// Direct USB control transfer error sentinels shared between Linux ioctl implementation and hooks.
pub const RESET_ACCESS_DENIED: i32 = -1000;
pub const RESET_UNRECOGNIZED_CONTROLLER: i32 = -1001;
pub const RESET_ABORTED_UNSAFE: i32 = -1002;

/// Verified BenQ GR10 USB PD controller attachment.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct Dock {
    pub path: String,
    pub serial: String,
    pub bus: u32,
    pub address: u32,
}

impl Dock {
    /// Device node path under `dev_root`: `<dev_root>/bus/usb/<bus:03>/<address:03>`.
    pub fn usb_node(&self, dev_root: &Path) -> PathBuf {
        dev_root
            .join("bus")
            .join("usb")
            .join(format!("{:03}", self.bus))
            .join(format!("{:03}", self.address))
    }
}

/// Verified external DRM display on `card0-DP-1`.
#[derive(Clone, Debug, PartialEq, Eq)]
pub struct DisplayInfo {
    /// SHA-256 hex digest of manufacturer/product/serial EDID bytes and monitor name/serial descriptors.
    pub identity: String,
    /// Connector DRM `vrr_capable` property (`Some(0)` or `Some(1)`), `None` if unavailable.
    pub capable: Option<u64>,
    pub enabled: bool,
    /// Diagnostic flag: whether the current EDID advertises HDMI 2.1 VRR or Display Range Limits.
    pub edid_vrr_advertised: bool,
}

/// Why pre-stream recovery skipped resetting the dock.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SkipReason {
    Disabled,
    Cancelled,
    RecoveryInProgress,
    StateUnavailable,
    UnsupportedOrAmbiguousDock,
    UnsupportedOrAmbiguousDisplay,
    ConnectorVrrUnavailable,
    AlreadyAttempted,
    Cooldown,
    AttachmentChanged,
    UsbAccessDenied,
    UnrecognizedController,
    CancelledOrAttachmentChanged,
}

/// Why a reset attempt did not confirm restored VRR on the original dock/display.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum FailReason {
    DockChanged,
    DisplayChanged,
    StateUnavailable,
    CapabilityUnavailable,
    DockDidNotReenumerate,
}

/// Result of running the BenQ GR10 dock VRR pre-stream recovery state machine.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Outcome {
    Healthy,
    Restored { network_ready: bool },
    Skipped(SkipReason),
    Failed(FailReason),
}

impl Outcome {
    /// Stable diagnostic string for `nightjar: BenQ GR10 preflight: ...` logs.
    pub fn log_code(self) -> &'static str {
        match self {
            Self::Healthy => "healthy",
            Self::Restored {
                network_ready: true,
            } => "restored network-ready",
            Self::Restored {
                network_ready: false,
            } => "restored network-unavailable",
            Self::Skipped(SkipReason::Disabled) => "skipped disabled",
            Self::Skipped(SkipReason::Cancelled) => "skipped cancelled",
            Self::Skipped(SkipReason::RecoveryInProgress) => "skipped recovery-in-progress",
            Self::Skipped(SkipReason::StateUnavailable) => "skipped state-unavailable",
            Self::Skipped(SkipReason::UnsupportedOrAmbiguousDock) => {
                "skipped unsupported-or-ambiguous-dock"
            }
            Self::Skipped(SkipReason::UnsupportedOrAmbiguousDisplay) => {
                "skipped unsupported-or-ambiguous-display"
            }
            Self::Skipped(SkipReason::ConnectorVrrUnavailable) => {
                "skipped connector-vrr-capability-unavailable"
            }
            Self::Skipped(SkipReason::AlreadyAttempted) => "skipped already-attempted",
            Self::Skipped(SkipReason::Cooldown) => "skipped cooldown",
            Self::Skipped(SkipReason::AttachmentChanged) => "skipped attachment-changed",
            Self::Skipped(SkipReason::UsbAccessDenied) => "skipped usb-access-denied",
            Self::Skipped(SkipReason::UnrecognizedController) => "skipped unrecognized-controller",
            Self::Skipped(SkipReason::CancelledOrAttachmentChanged) => {
                "skipped cancelled-or-attachment-changed"
            }
            Self::Failed(FailReason::DockChanged) => "failed dock-changed",
            Self::Failed(FailReason::DisplayChanged) => "failed display-changed",
            Self::Failed(FailReason::StateUnavailable) => "failed state-unavailable",
            Self::Failed(FailReason::CapabilityUnavailable) => "failed capability-unavailable",
            Self::Failed(FailReason::DockDidNotReenumerate) => "failed dock-did-not-reenumerate",
        }
    }

    /// Optional non-blocking localized user warning for actionable permission or recovery failures.
    pub fn user_warning(self) -> Option<String> {
        match self {
            Self::Skipped(SkipReason::UsbAccessDenied) => Some(tr(WARN_USB_ACCESS_EN).to_owned()),
            Self::Failed(_) => Some(tr(WARN_RECOVERY_FAILED_EN).to_owned()),
            _ => None,
        }
    }
}

/// Persisted recovery attempt state in `<state_dir>/attempt.json`.
#[derive(Clone, Debug, Default, PartialEq, Eq, Serialize, Deserialize)]
struct AttemptState {
    attachment: String,
    address: u32,
    #[serde(default)]
    attempted: bool,
    #[serde(default)]
    resetting: bool,
    #[serde(default)]
    capable: bool,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    last_attempt_ms: Option<i64>,
}

/// Callback issuing the GR10 USB PD firmware verification and control reset.
pub type ResetFn<'a> = dyn Fn(&Path, u32, u32, &dyn Fn() -> bool) -> i32 + 'a;

/// Injectable platform hooks so the full recovery state machine runs deterministically in tests.
pub struct Hooks<'a> {
    pub sys_root: PathBuf,
    pub dev_root: PathBuf,
    pub state_dir: PathBuf,
    pub capability: &'a dyn Fn(&Path, u32) -> Option<u64>,
    pub reset: &'a ResetFn<'a>,
    pub ethernet: &'a dyn Fn() -> Option<String>,
    pub now_ms: &'a dyn Fn() -> i64,
    pub sleep_ms: &'a dyn Fn(u64),
    pub try_lock: &'a dyn Fn(&Path) -> Option<Box<dyn Any>>,
}

/// Parses a strict USB sysfs topology name: `<bus>-<port>` or `<bus>-<port>.<subport>`.
/// Rejects hubs/interfaces (`1-1:1.0`) and deeper chains (`1-1.2.5`).
pub fn parse_usb_route(name: &str) -> Option<(u32, u32, Option<u32>)> {
    let (bus_str, rest) = name.split_once('-')?;
    if bus_str.is_empty() || !bus_str.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    let bus: u32 = bus_str.parse().ok()?;
    if let Some((port_str, sub_str)) = rest.split_once('.') {
        if port_str.is_empty()
            || sub_str.is_empty()
            || !port_str.bytes().all(|b| b.is_ascii_digit())
            || !sub_str.bytes().all(|b| b.is_ascii_digit())
        {
            return None;
        }
        Some((bus, port_str.parse().ok()?, Some(sub_str.parse().ok()?)))
    } else {
        if rest.is_empty() || !rest.bytes().all(|b| b.is_ascii_digit()) {
            return None;
        }
        Some((bus, rest.parse().ok()?, None))
    }
}

fn read_trimmed(path: &Path) -> Option<String> {
    std::fs::read_to_string(path)
        .ok()
        .map(|s| s.trim().to_owned())
}

/// Finds the sole directly attached BenQ GR10 USB PD controller (`04a5:b103`), accepting either
/// direct root-port attachment or fixed port 5 behind the GR10's integrated USB2 hub (`04a5:b105`).
pub fn find_dock(sys_root: &Path) -> Option<Dock> {
    let usb_dir = sys_root.join("bus").join("usb").join("devices");
    let entries = std::fs::read_dir(&usb_dir).ok()?;
    let mut matches = Vec::new();
    for entry in entries.flatten() {
        let path = entry.path();
        if !path.is_dir() {
            continue;
        }
        let Some(name) = entry.file_name().into_string().ok() else {
            continue;
        };
        if read_trimmed(&path.join("idVendor")).as_deref() == Some(BENQ_VENDOR_ID)
            && read_trimmed(&path.join("idProduct")).as_deref() == Some(GR10_PD_PRODUCT_ID)
        {
            matches.push((name, path));
        }
    }
    if matches.len() != 1 {
        return None;
    }
    let (name, dev_path) = matches.pop()?;
    let (route_bus, port, subport) = parse_usb_route(&name)?;
    if let Some(sub) = subport {
        let hub = usb_dir.join(format!("{route_bus}-{port}"));
        if sub != 5
            || read_trimmed(&hub.join("idVendor")).as_deref() != Some(BENQ_VENDOR_ID)
            || read_trimmed(&hub.join("idProduct")).as_deref() != Some(GR10_HUB_PRODUCT_ID)
        {
            return None;
        }
    }
    let bus: u32 = read_trimmed(&dev_path.join("busnum"))?.parse().ok()?;
    let address: u32 = read_trimmed(&dev_path.join("devnum"))?.parse().ok()?;
    if bus != route_bus || !(1..=999).contains(&bus) || !(1..=999).contains(&address) {
        return None;
    }
    let serial = read_trimmed(&dev_path.join("serial")).unwrap_or_default();
    Some(Dock {
        path: name,
        serial,
        bus,
        address,
    })
}

/// Validates an EDID blob (header, extension count, 128-byte block checksums), returning its
/// SHA-256 hex display identity and whether a VRR advertisement is present in the EDID.
pub fn parse_edid(edid: &[u8]) -> Option<(String, bool)> {
    const HEADER: [u8; 8] = [0x00, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0x00];
    if edid.len() < 128 || edid[..8] != HEADER {
        return None;
    }
    let blocks = usize::from(edid[126]) + 1;
    if edid.len() != 128 * blocks {
        return None;
    }
    for block in edid.as_chunks::<128>().0 {
        let sum: u32 = block.iter().map(|&b| u32::from(b)).sum();
        if !sum.is_multiple_of(256) {
            return None;
        }
    }
    let mut identity_bytes = Vec::with_capacity(8 + 72);
    identity_bytes.extend_from_slice(&edid[8..16]);
    for desc in edid[54..126].as_chunks::<18>().0 {
        if desc[..4] == [0x00, 0x00, 0x00, 0xfc] || desc[..4] == [0x00, 0x00, 0x00, 0xff] {
            identity_bytes.extend_from_slice(desc);
        }
    }
    let digest = nightjar_core::http::certificate_sha256_der(&identity_bytes);
    let mut hex = String::with_capacity(64);
    for byte in digest {
        use std::fmt::Write as _;
        let _ = write!(&mut hex, "{byte:02x}");
    }
    Some((hex, edid_advertises_vrr(edid)))
}

/// Inspects CEA-861 extension blocks for an HDMI 2.1 Forum VSDB (`OUI 0xD8 0x5D 0xC4`) carrying a
/// non-zero `VRRmin` field, or a FreeSync VSDB (`OUI 0x1A 0x00 0x00`). Pure diagnostic helper.
pub fn edid_advertises_vrr(edid: &[u8]) -> bool {
    if edid.len() < 256 || !edid.len().is_multiple_of(128) {
        return false;
    }
    for block in edid[128..].as_chunks::<128>().0 {
        // CEA-861 extension block tag 0x02, revision >= 3.
        if block[0] != 0x02 || block[1] < 3 {
            continue;
        }
        let dtd_offset = usize::from(block[2]);
        if !(4..=127).contains(&dtd_offset) {
            continue;
        }
        let mut i = 4usize;
        while i < dtd_offset {
            let hdr = block[i];
            let tag = (hdr >> 5) & 0x07;
            let len = usize::from(hdr & 0x1f);
            let start = i + 1;
            let end = start + len;
            if end > dtd_offset {
                break;
            }
            // Tag 3 = Vendor-Specific Data Block.
            if tag == 3 && len >= 3 {
                let payload = &block[start..end];
                // HDMI Forum VSDB (IEEE OUI 0xC45DD8, LSB first: D8 5D C4): byte 8 bits 5:0 = VRRmin.
                if payload[..3] == [0xd8, 0x5d, 0xc4]
                    && payload.len() >= 9
                    && (payload[8] & 0x3f) > 0
                {
                    return true;
                }
                // AMD FreeSync VSDB (IEEE OUI 0x00001A, LSB first: 1A 00 00).
                if payload[..3] == [0x1a, 0x00, 0x00] && payload.len() >= 7 && payload[6] > 0 {
                    return true;
                }
            }
            i = end;
        }
    }
    false
}

/// Returns true for internal laptop/handheld panels (`cardN-eDP-M`, `LVDS`, `DSI`) or `Writeback`.
fn is_ignored_connector(name: &str) -> bool {
    let Some((card, rest)) = name.split_once('-') else {
        return true;
    };
    let Some(card_num) = card.strip_prefix("card") else {
        return true;
    };
    if card_num.is_empty() || !card_num.bytes().all(|b| b.is_ascii_digit()) {
        return true;
    }
    let Some((kind, idx)) = rest.rsplit_once('-') else {
        return true;
    };
    if idx.is_empty() || !idx.bytes().all(|b| b.is_ascii_digit()) {
        return true;
    }
    matches!(kind, "eDP" | "LVDS" | "DSI") || kind.eq_ignore_ascii_case("Writeback")
}

/// Verifies Steam Deck DMI (`Valve` `Jupiter` / `Galileo`), sole connected external connector
/// `card0-DP-1`, valid EDID, and reads DRM `vrr_capable` via `capability`.
pub fn find_display(
    sys_root: &Path,
    dev_root: &Path,
    require_enabled: bool,
    capability: &dyn Fn(&Path, u32) -> Option<u64>,
) -> Option<DisplayInfo> {
    let dmi = sys_root.join("class").join("dmi").join("id");
    if read_trimmed(&dmi.join("sys_vendor")).as_deref() != Some("Valve") {
        return None;
    }
    let product = read_trimmed(&dmi.join("product_name"))?;
    if product != "Jupiter" && product != "Galileo" {
        return None;
    }
    let drm = sys_root.join("class").join("drm");
    let entries = std::fs::read_dir(&drm).ok()?;
    let mut connected = Vec::new();
    for entry in entries.flatten() {
        let path = entry.path();
        if !path.is_dir() {
            continue;
        }
        let Some(name) = entry.file_name().into_string().ok() else {
            continue;
        };
        if !name.starts_with("card") || !name.contains('-') || is_ignored_connector(&name) {
            continue;
        }
        let status = read_trimmed(&path.join("status"))?;
        match status.as_str() {
            "connected" => connected.push(name),
            "disconnected" => {}
            _ => return None,
        }
    }
    if connected.as_slice() != ["card0-DP-1"] {
        return None;
    }
    let connector = drm.join("card0-DP-1");
    let enabled_text = read_trimmed(&connector.join("enabled"))?;
    let enabled = match enabled_text.as_str() {
        "enabled" => true,
        "disabled" => false,
        _ => return None,
    };
    if require_enabled && !enabled {
        return None;
    }
    let edid = std::fs::read(connector.join("edid")).ok()?;
    let (identity, edid_vrr_advertised) = parse_edid(&edid)?;
    let connector_id: u32 = read_trimmed(&connector.join("connector_id"))?
        .parse()
        .ok()?;
    let capable = capability(&dev_root.join("dri").join("card0"), connector_id).filter(|&v| v <= 1);
    Some(DisplayInfo {
        identity,
        capable,
        enabled,
        edid_vrr_advertised,
    })
}

/// Parses `/proc/net/route` and returns the lowest-metric active default route interface if
/// `is_usb_iface` reports it as a USB network adapter (such as the dock's Ethernet).
pub fn parse_usb_default_route(
    proc_route: &str,
    is_usb_iface: impl Fn(&str) -> bool,
) -> Option<String> {
    let mut best: Option<(u32, String)> = None;
    for line in proc_route.lines().skip(1) {
        let fields: Vec<&str> = line.split_whitespace().collect();
        if fields.len() < 8 || fields[1] != "00000000" {
            continue;
        }
        let Ok(flags) = u32::from_str_radix(fields[3], 16) else {
            continue;
        };
        let Ok(metric) = fields[6].parse::<u32>() else {
            continue;
        };
        if (flags & 1) == 0 {
            continue;
        }
        if best
            .as_ref()
            .is_none_or(|(best_metric, _)| metric < *best_metric)
        {
            best = Some((metric, fields[0].to_owned()));
        }
    }
    let (_, iface) = best?;
    is_usb_iface(&iface).then_some(iface)
}

fn save_state(path: &Path, state: &AttemptState) -> bool {
    let Ok(bytes) = serde_json::to_vec(state) else {
        return false;
    };
    let tmp = path.with_extension(format!("json.tmp.{}", std::process::id()));
    if std::fs::write(&tmp, &bytes).is_err() {
        let _ = std::fs::remove_file(&tmp);
        return false;
    }
    if std::fs::rename(&tmp, path).is_err() {
        let _ = std::fs::remove_file(&tmp);
        return false;
    }
    true
}

fn pause_for(ms: i64, cancelled: &AtomicBool, hooks: &Hooks<'_>) -> bool {
    let end = (hooks.now_ms)().saturating_add(ms);
    while !cancelled.load(Ordering::Acquire) {
        let left = end.saturating_sub((hooks.now_ms)());
        if left <= 0 {
            return true;
        }
        (hooks.sleep_ms)(left.min(100) as u64);
    }
    false
}

/// Runs the full BenQ GR10 pre-stream VRR recovery state machine using `hooks`.
pub fn run_with_hooks(cancelled: &AtomicBool, hooks: &Hooks<'_>) -> Outcome {
    if hooks.state_dir.as_os_str().is_empty() || std::fs::create_dir_all(&hooks.state_dir).is_err()
    {
        return Outcome::Skipped(SkipReason::StateUnavailable);
    }
    let lock_path = hooks.state_dir.join("recovery.lock");
    let Some(_lock_guard) = (hooks.try_lock)(&lock_path) else {
        return Outcome::Skipped(SkipReason::RecoveryInProgress);
    };
    if cancelled.load(Ordering::Acquire) {
        return Outcome::Skipped(SkipReason::Cancelled);
    }
    let Some(dock) = find_dock(&hooks.sys_root) else {
        return Outcome::Skipped(SkipReason::UnsupportedOrAmbiguousDock);
    };
    let Some(display) = find_display(&hooks.sys_root, &hooks.dev_root, true, hooks.capability)
    else {
        return Outcome::Skipped(SkipReason::UnsupportedOrAmbiguousDisplay);
    };
    let Some(capable) = display.capable else {
        return Outcome::Skipped(SkipReason::ConnectorVrrUnavailable);
    };

    let state_path = hooks.state_dir.join("attempt.json");
    let mut state = if state_path.exists() {
        let Ok(raw) = std::fs::read(&state_path) else {
            return Outcome::Skipped(SkipReason::StateUnavailable);
        };
        let Ok(parsed) = serde_json::from_slice::<AttemptState>(&raw) else {
            return Outcome::Skipped(SkipReason::StateUnavailable);
        };
        if parsed.attachment.is_empty() {
            return Outcome::Skipped(SkipReason::StateUnavailable);
        }
        parsed
    } else {
        AttemptState::default()
    };

    let attachment = format!("{}|{}|{}", dock.path, dock.serial, display.identity);
    if state.attachment != attachment {
        let last = state.last_attempt_ms;
        state = AttemptState {
            attachment,
            address: dock.address,
            attempted: false,
            resetting: false,
            capable: false,
            last_attempt_ms: last,
        };
    } else if state.address != dock.address {
        if !state.resetting {
            state.attempted = false;
        }
        state.address = dock.address;
        state.resetting = false;
    }

    if capable == 1 {
        state.capable = true;
        state.attempted = false;
        state.resetting = false;
        return if save_state(&state_path, &state) {
            Outcome::Healthy
        } else {
            Outcome::Skipped(SkipReason::StateUnavailable)
        };
    }

    if state.attempted {
        return Outcome::Skipped(SkipReason::AlreadyAttempted);
    }
    let prev_attempt = state.last_attempt_ms;
    if let Some(last) = prev_attempt {
        let elapsed = (hooks.now_ms)().saturating_sub(last);
        if (0..COOLDOWN_MS).contains(&elapsed) {
            return Outcome::Skipped(SkipReason::Cooldown);
        }
    }
    if !pause_for(SETTLE_MS, cancelled, hooks) {
        return Outcome::Skipped(SkipReason::Cancelled);
    }
    let Some(current_dock) = find_dock(&hooks.sys_root) else {
        return Outcome::Skipped(SkipReason::AttachmentChanged);
    };
    let Some(current_display) =
        find_display(&hooks.sys_root, &hooks.dev_root, true, hooks.capability)
    else {
        return Outcome::Skipped(SkipReason::AttachmentChanged);
    };
    if current_dock != dock
        || current_display.identity != display.identity
        || current_display.capable != Some(0)
    {
        return Outcome::Skipped(SkipReason::AttachmentChanged);
    }

    let prior_network = (hooks.ethernet)();
    state.attempted = true;
    state.resetting = true;
    state.last_attempt_ms = Some((hooks.now_ms)());
    if !save_state(&state_path, &state) {
        return Outcome::Skipped(SkipReason::StateUnavailable);
    }

    let still_safe = || -> bool {
        if cancelled.load(Ordering::Acquire) {
            return false;
        }
        let Some(check_dock) = find_dock(&hooks.sys_root) else {
            return false;
        };
        let Some(check_display) =
            find_display(&hooks.sys_root, &hooks.dev_root, true, hooks.capability)
        else {
            return false;
        };
        check_dock == dock
            && check_display.identity == display.identity
            && check_display.capable == Some(0)
    };
    let node = dock.usb_node(&hooks.dev_root);
    let reset_res = (hooks.reset)(&node, dock.bus, dock.address, &still_safe);
    if reset_res <= RESET_ACCESS_DENIED {
        state.attempted = false;
        state.resetting = false;
        state.last_attempt_ms = prev_attempt;
        let _ = save_state(&state_path, &state);
        return match reset_res {
            RESET_ACCESS_DENIED => Outcome::Skipped(SkipReason::UsbAccessDenied),
            RESET_UNRECOGNIZED_CONTROLLER => Outcome::Skipped(SkipReason::UnrecognizedController),
            _ => Outcome::Skipped(SkipReason::CancelledOrAttachmentChanged),
        };
    }

    let mut saw_replug = false;
    let mut saw_departure = false;
    let mut restored = false;
    let deadline = (hooks.now_ms)().saturating_add(WAIT_DEADLINE_MS);
    while (hooks.now_ms)() < deadline && pause_for(POLL_STEP_MS, cancelled, hooks) {
        restored = false;
        let Some(now_dock) = find_dock(&hooks.sys_root) else {
            saw_departure = true;
            continue;
        };
        if now_dock.path != dock.path || now_dock.serial != dock.serial || now_dock.bus != dock.bus
        {
            return Outcome::Failed(FailReason::DockChanged);
        }
        if !saw_replug {
            if now_dock.address == dock.address {
                continue;
            }
            saw_replug = true;
            state.address = now_dock.address;
            state.resetting = false;
            if !save_state(&state_path, &state) {
                return Outcome::Failed(FailReason::StateUnavailable);
            }
        } else if now_dock.address != state.address {
            return Outcome::Failed(FailReason::DockChanged);
        }
        let Some(screen) = find_display(&hooks.sys_root, &hooks.dev_root, false, hooks.capability)
        else {
            continue;
        };
        if screen.identity != display.identity {
            return Outcome::Failed(FailReason::DisplayChanged);
        }
        restored = screen.enabled && screen.capable == Some(1);
        if restored && (prior_network.is_none() || (hooks.ethernet)() == prior_network) {
            state.attempted = false;
            state.capable = true;
            state.resetting = false;
            let _ = save_state(&state_path, &state);
            return Outcome::Restored {
                network_ready: true,
            };
        }
    }
    if cancelled.load(Ordering::Acquire) {
        return Outcome::Skipped(SkipReason::Cancelled);
    }
    if restored {
        state.attempted = false;
        state.capable = true;
        state.resetting = false;
        let _ = save_state(&state_path, &state);
        return Outcome::Restored {
            network_ready: false,
        };
    }
    if !saw_replug && !saw_departure {
        state.resetting = false;
        let _ = save_state(&state_path, &state);
    }
    if saw_replug {
        Outcome::Failed(FailReason::CapabilityUnavailable)
    } else {
        Outcome::Failed(FailReason::DockDidNotReenumerate)
    }
}

/// Runs BenQ GR10 pre-stream recovery on Linux when opted in and VRR is active; returns
/// [`Outcome::Skipped(SkipReason::Disabled)`] with zero I/O when disabled, VRR is off, or off Linux.
pub fn run_live(enabled: bool, vrr_active: bool, cancelled: &AtomicBool) -> Outcome {
    if !enabled || !vrr_active {
        return Outcome::Skipped(SkipReason::Disabled);
    }
    #[cfg(target_os = "linux")]
    {
        linux::run(cancelled)
    }
    #[cfg(not(target_os = "linux"))]
    {
        let _ = cancelled;
        Outcome::Skipped(SkipReason::Disabled)
    }
}

#[cfg(target_os = "linux")]
mod linux {
    use super::*;
    use std::ffi::c_void;
    use std::os::fd::AsRawFd;
    use std::os::unix::fs::OpenOptionsExt;
    use std::time::Duration;

    /// Kernel ABI `struct usbdevfs_ctrltransfer` from `<linux/usbdevice_fs.h>`.
    #[repr(C)]
    struct UsbDevFsCtrlTransfer {
        b_request_type: u8,
        b_request: u8,
        w_value: u16,
        w_index: u16,
        w_length: u16,
        timeout: u32,
        data: *mut c_void,
    }

    #[cfg(target_pointer_width = "64")]
    const _: () = assert!(size_of::<UsbDevFsCtrlTransfer>() == 24);

    /// `_IOWR('U', 0, struct usbdevfs_ctrltransfer)`.
    const USBDEVFS_CONTROL: u32 =
        (3 << 30) | ((size_of::<UsbDevFsCtrlTransfer>() as u32) << 16) | ((b'U' as u32) << 8);

    struct FlockGuard {
        _file: std::fs::File,
    }

    fn try_flock(path: &Path) -> Option<Box<dyn Any>> {
        let file = std::fs::OpenOptions::new()
            .create(true)
            .read(true)
            .write(true)
            .mode(0o600)
            .custom_flags(libc::O_CLOEXEC)
            .open(path)
            .ok()?;
        // SAFETY: `file` holds a valid open descriptor for the non-blocking exclusive flock.
        let rc = unsafe { libc::flock(file.as_raw_fd(), libc::LOCK_EX | libc::LOCK_NB) };
        if rc == 0 {
            Some(Box::new(FlockGuard { _file: file }))
        } else {
            None
        }
    }

    fn usb_reset(node: &Path, _bus: u32, _addr: u32, still_safe: &dyn Fn() -> bool) -> i32 {
        let Ok(file) = std::fs::OpenOptions::new()
            .read(true)
            .write(true)
            .custom_flags(libc::O_CLOEXEC)
            .open(node)
        else {
            return RESET_ACCESS_DENIED;
        };
        let fd = file.as_raw_fd();
        let transfer = |req_type: u8, req: u8, val: u16, buf: &mut [u8]| -> i32 {
            let mut ctrl = UsbDevFsCtrlTransfer {
                b_request_type: req_type,
                b_request: req,
                w_value: val,
                w_index: 0,
                w_length: buf.len() as u16,
                timeout: 1000,
                data: if buf.is_empty() {
                    std::ptr::null_mut()
                } else {
                    buf.as_mut_ptr().cast()
                },
            };
            // SAFETY: `fd` is a valid usbfs descriptor and `ctrl.data` points to `buf` for `w_length` bytes.
            unsafe { libc::ioctl(fd, USBDEVFS_CONTROL as _, &mut ctrl) }
        };
        let mut firmware = [0u8; 4];
        let mut project = [0u8; 1];
        let mut runtime = [0u8; 1];
        if transfer(0xc0, 0xe2, 1, &mut firmware) != 4
            || transfer(0xc0, 0xe0, 0x1801, &mut project) != 1
            || transfer(0xc0, 0xe0, 0xf701, &mut runtime) != 1
            || firmware[0] != 0x0c
            || (project[0] & 0xf0) != 0xa0
            || (runtime[0] & 0x80) == 0
        {
            return RESET_UNRECOGNIZED_CONTROLLER;
        }
        if !still_safe() {
            return RESET_ABORTED_UNSAFE;
        }
        // The GR10 PD controller often disconnects before acknowledging the reset transfer.
        transfer(0x40, 0xb0, 0, &mut [])
    }

    fn ethernet_default(sys_root: &Path) -> Option<String> {
        let text = std::fs::read_to_string("/proc/net/route").ok()?;
        parse_usb_default_route(&text, |iface| {
            std::fs::canonicalize(
                sys_root
                    .join("class")
                    .join("net")
                    .join(iface)
                    .join("device"),
            )
            .ok()
            .is_some_and(|p| p.to_string_lossy().contains("/usb"))
        })
    }

    /// Boot-relative monotonic clock shared across separate Nightjar processes in the same boot
    /// session (`CLOCK_BOOTTIME` advances across Steam Deck suspend/resume; falls back to
    /// `CLOCK_MONOTONIC` if unavailable).
    fn steady_now_ms() -> i64 {
        let mut ts = libc::timespec {
            tv_sec: 0,
            tv_nsec: 0,
        };
        // SAFETY: `ts` is a valid out-pointer to `libc::timespec`.
        let ok = unsafe {
            libc::clock_gettime(libc::CLOCK_BOOTTIME, &mut ts) == 0
                || libc::clock_gettime(libc::CLOCK_MONOTONIC, &mut ts) == 0
        };
        if !ok {
            return 0;
        }
        #[allow(clippy::unnecessary_cast)]
        let sec_ms = (ts.tv_sec as i64).saturating_mul(1000);
        #[allow(clippy::unnecessary_cast)]
        let nsec_ms = (ts.tv_nsec as i64) / 1_000_000;
        sec_ms.saturating_add(nsec_ms)
    }

    pub(super) fn run(cancelled: &AtomicBool) -> Outcome {
        let Some(runtime) = std::env::var_os("XDG_RUNTIME_DIR").filter(|v| !v.is_empty()) else {
            return Outcome::Skipped(SkipReason::StateUnavailable);
        };
        let state_dir = PathBuf::from(runtime).join("nightjar-gr10-vrr");
        let sys_root = PathBuf::from("/sys");
        let dev_root = PathBuf::from("/dev");
        let eth = || ethernet_default(&sys_root);
        let cap =
            |card: &Path, id: u32| super::super::super::drm_vrr::connector_vrr_capable(card, id);
        let sleep = |ms: u64| std::thread::sleep(Duration::from_millis(ms));
        let hooks = Hooks {
            sys_root: sys_root.clone(),
            dev_root,
            state_dir,
            capability: &cap,
            reset: &usb_reset,
            ethernet: &eth,
            now_ms: &steady_now_ms,
            sleep_ms: &sleep,
            try_lock: &try_flock,
        };
        run_with_hooks(cancelled, &hooks)
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::cell::{Cell, RefCell};
    use std::sync::atomic::AtomicU64;

    static NEXT_TMP: AtomicU64 = AtomicU64::new(1);

    struct Fixture {
        root: PathBuf,
        clock: Cell<i64>,
        capability: Cell<Option<u64>>,
        resets: Cell<u32>,
        reconnect: Cell<bool>,
        network: RefCell<Option<String>>,
        lock_busy: Cell<bool>,
    }

    impl Fixture {
        fn new() -> Self {
            let n = NEXT_TMP.fetch_add(1, Ordering::Relaxed);
            let root =
                std::env::temp_dir().join(format!("nightjar-gr10-test-{}-{n}", std::process::id()));
            let _ = std::fs::remove_dir_all(&root);
            std::fs::create_dir_all(&root).unwrap();
            let f = Self {
                root,
                clock: Cell::new(100_000),
                capability: Cell::new(Some(0)),
                resets: Cell::new(0),
                reconnect: Cell::new(true),
                network: RefCell::new(None),
                lock_busy: Cell::new(false),
            };
            f.put("sys/class/dmi/id/sys_vendor", b"Valve");
            f.put("sys/class/dmi/id/product_name", b"Galileo");
            f.put("sys/class/drm/card0-eDP-1/status", b"connected");
            f.put("sys/class/drm/card0-Writeback-1/status", b"unknown");
            f.put("sys/class/drm/card0-Writeback-1/enabled", b"disabled");
            f.put("sys/class/drm/card0-DP-1/status", b"connected");
            f.put("sys/class/drm/card0-DP-1/enabled", b"enabled");
            f.put("sys/class/drm/card0-DP-1/connector_id", b"154");
            f.set_display(true, 37);
            f.put("sys/bus/usb/devices/1-1/idVendor", b"04a5");
            f.put("sys/bus/usb/devices/1-1/idProduct", b"b105");
            f.put("sys/bus/usb/devices/1-1.5/idVendor", b"04a5");
            f.put("sys/bus/usb/devices/1-1.5/idProduct", b"b103");
            f.put("sys/bus/usb/devices/1-1.5/busnum", b"1");
            f.put("sys/bus/usb/devices/1-1.5/serial", b"dock-serial");
            f.set_devnum(2);
            f
        }

        fn path(&self, rel: &str) -> PathBuf {
            self.root.join(rel)
        }

        fn put(&self, rel: &str, data: &[u8]) {
            let p = self.path(rel);
            std::fs::create_dir_all(p.parent().unwrap()).unwrap();
            std::fs::write(p, data).unwrap();
        }

        fn set_devnum(&self, addr: u32) {
            self.put(
                "sys/bus/usb/devices/1-1.5/devnum",
                addr.to_string().as_bytes(),
            );
        }

        fn set_display(&self, vrr_edid: bool, model: u8) {
            self.put("sys/class/drm/card0-DP-1/edid", &make_edid(vrr_edid, model));
        }

        fn run_default(&self, cancelled: &AtomicBool) -> Outcome {
            let cap = |_: &Path, _: u32| self.capability.get();
            let now = || self.clock.get();
            let sleep = |ms: u64| self.clock.set(self.clock.get() + ms as i64);
            let eth = || self.network.borrow().clone();
            let lock = |_: &Path| (!self.lock_busy.get()).then(|| Box::new(()) as Box<dyn Any>);
            let reset = |_: &Path, _: u32, _: u32, safe: &dyn Fn() -> bool| -> i32 {
                if !safe() {
                    return RESET_ABORTED_UNSAFE;
                }
                self.resets.set(self.resets.get() + 1);
                if self.reconnect.get() {
                    self.set_devnum(3);
                    self.capability.set(Some(1));
                }
                -1
            };
            let hooks = Hooks {
                sys_root: self.path("sys"),
                dev_root: self.path("dev"),
                state_dir: self.path("state"),
                capability: &cap,
                reset: &reset,
                ethernet: &eth,
                now_ms: &now,
                sleep_ms: &sleep,
                try_lock: &lock,
            };
            run_with_hooks(cancelled, &hooks)
        }
    }

    impl Drop for Fixture {
        fn drop(&mut self) {
            let _ = std::fs::remove_dir_all(&self.root);
        }
    }

    fn make_edid(vrr: bool, model: u8) -> Vec<u8> {
        let mut bytes = vec![0u8; if vrr { 256 } else { 128 }];
        bytes[..8].copy_from_slice(&[0x00, 0xff, 0xff, 0xff, 0xff, 0xff, 0xff, 0x00]);
        bytes[8] = 0x1e;
        bytes[9] = 0x6d;
        bytes[10] = model;
        bytes[12] = 1;
        bytes[126] = if vrr { 1 } else { 0 };
        let fix_checksum = |block: &mut [u8]| {
            let sum: u32 = block[..127].iter().map(|&b| u32::from(b)).sum();
            block[127] = (0u8).wrapping_sub(sum as u8);
        };
        fix_checksum(&mut bytes[..128]);
        if vrr {
            // CEA-861 extension with HDMI Forum VSDB (OUI D8 5D C4, VRRmin = 0x28 = 40 Hz).
            bytes[128] = 0x02;
            bytes[129] = 0x03;
            bytes[130] = 15;
            bytes[132] = 0x6a; // tag=3 (VSDB), len=10
            bytes[133..143]
                .copy_from_slice(&[0xd8, 0x5d, 0xc4, 0x01, 0x00, 0x00, 0x00, 0x00, 0x28, 0x78]);
            fix_checksum(&mut bytes[128..256]);
        }
        bytes
    }

    #[test]
    fn disabled_or_vrr_off_is_zero_side_effect_noop() {
        let cancelled = AtomicBool::new(false);
        assert_eq!(
            run_live(false, true, &cancelled),
            Outcome::Skipped(SkipReason::Disabled)
        );
        assert_eq!(
            run_live(true, false, &cancelled),
            Outcome::Skipped(SkipReason::Disabled)
        );
        assert_eq!(Outcome::Skipped(SkipReason::Disabled).user_warning(), None);
    }

    #[test]
    fn parses_usb_routes_edid_and_proc_net_route() {
        assert_eq!(parse_usb_route("1-2"), Some((1, 2, None)));
        assert_eq!(parse_usb_route("1-1.5"), Some((1, 1, Some(5))));
        assert_eq!(parse_usb_route("1-1.2.5"), None);
        assert_eq!(parse_usb_route("1-1:1.0"), None);
        assert_eq!(parse_usb_route("usb1"), None);

        let (id_vrr, adv_vrr) = parse_edid(&make_edid(true, 37)).unwrap();
        let (id_novrr, adv_novrr) = parse_edid(&make_edid(false, 37)).unwrap();
        assert_eq!(id_vrr.len(), 64);
        assert_eq!(
            id_vrr, id_novrr,
            "same panel keeps identity even when VRR block drops"
        );
        assert!(adv_vrr);
        assert!(!adv_novrr);
        assert!(parse_edid(&[0u8; 128]).is_none());

        let route = "\
Iface\tDestination\tGateway\tFlags\tRefCnt\tUse\tMetric\tMask
wlan0\t00000000\t0104A8C0\t0003\t0\t0\t600\t00000000
enp1s0\t00000000\t0104A8C0\t0003\t0\t0\t100\t00000000
";
        assert_eq!(
            parse_usb_default_route(route, |iface| iface == "enp1s0").as_deref(),
            Some("enp1s0")
        );
        assert_eq!(parse_usb_default_route(route, |_| false), None);
    }

    #[test]
    fn healthy_display_records_state_without_reset() {
        let f = Fixture::new();
        f.capability.set(Some(1));
        assert_eq!(f.run_default(&AtomicBool::new(false)), Outcome::Healthy);
        assert_eq!(f.resets.get(), 0);
    }

    #[test]
    fn restores_vrr_on_observed_deck_topology_and_even_with_lost_edid_vrr() {
        let f = Fixture::new();
        assert_eq!(
            f.run_default(&AtomicBool::new(false)),
            Outcome::Restored {
                network_ready: true
            }
        );
        assert_eq!(f.resets.get(), 1);

        let f2 = Fixture::new();
        f2.set_display(false, 37);
        assert_eq!(
            f2.run_default(&AtomicBool::new(false)),
            Outcome::Restored {
                network_ready: true
            }
        );
        assert_eq!(f2.resets.get(), 1);
    }

    #[test]
    fn rejects_non_deck_dmi_wrong_hub_or_extra_external_display() {
        let f = Fixture::new();
        f.put("sys/bus/usb/devices/1-1/idProduct", b"ffff");
        assert_eq!(
            f.run_default(&AtomicBool::new(false)),
            Outcome::Skipped(SkipReason::UnsupportedOrAmbiguousDock)
        );

        f.put("sys/bus/usb/devices/1-1/idProduct", b"b105");
        f.put("sys/class/drm/card0-HDMI-A-1/status", b"connected");
        assert_eq!(
            f.run_default(&AtomicBool::new(false)),
            Outcome::Skipped(SkipReason::UnsupportedOrAmbiguousDisplay)
        );
        assert_eq!(f.resets.get(), 0);

        let non_deck = Fixture::new();
        non_deck.put("sys/class/dmi/id/sys_vendor", b"LENOVO");
        assert_eq!(
            non_deck.run_default(&AtomicBool::new(false)),
            Outcome::Skipped(SkipReason::UnsupportedOrAmbiguousDisplay)
        );
    }

    #[test]
    fn prevents_repeated_failed_reset_and_malformed_state() {
        let f = Fixture::new();
        f.reconnect.set(false);
        assert_eq!(
            f.run_default(&AtomicBool::new(false)),
            Outcome::Failed(FailReason::DockDidNotReenumerate)
        );
        f.clock.set(f.clock.get() + 70_000);
        assert_eq!(
            f.run_default(&AtomicBool::new(false)),
            Outcome::Skipped(SkipReason::AlreadyAttempted)
        );
        assert_eq!(f.resets.get(), 1);

        let bad = Fixture::new();
        bad.put("state/attempt.json", b"{not valid json");
        assert_eq!(
            bad.run_default(&AtomicBool::new(false)),
            Outcome::Skipped(SkipReason::StateUnavailable)
        );
        assert_eq!(bad.resets.get(), 0);
    }

    #[test]
    fn handles_cancellation_usb_access_denied_lock_display_swap_and_network_return() {
        let f = Fixture::new();
        assert_eq!(
            f.run_default(&AtomicBool::new(true)),
            Outcome::Skipped(SkipReason::Cancelled)
        );

        f.lock_busy.set(true);
        assert_eq!(
            f.run_default(&AtomicBool::new(false)),
            Outcome::Skipped(SkipReason::RecoveryInProgress)
        );
        f.lock_busy.set(false);

        // Access denied rolls back `attempted` so a later permitted launch still recovers.
        let cap = |_: &Path, _: u32| f.capability.get();
        let now = || f.clock.get();
        let sleep = |ms: u64| f.clock.set(f.clock.get() + ms as i64);
        let eth = || None;
        let lock = |_: &Path| Some(Box::new(()) as Box<dyn Any>);
        let deny = |_: &Path, _: u32, _: u32, _: &dyn Fn() -> bool| RESET_ACCESS_DENIED;
        let hooks = Hooks {
            sys_root: f.path("sys"),
            dev_root: f.path("dev"),
            state_dir: f.path("state"),
            capability: &cap,
            reset: &deny,
            ethernet: &eth,
            now_ms: &now,
            sleep_ms: &sleep,
            try_lock: &lock,
        };
        let denied = run_with_hooks(&AtomicBool::new(false), &hooks);
        assert_eq!(denied, Outcome::Skipped(SkipReason::UsbAccessDenied));
        assert!(denied.user_warning().is_some());
        assert_eq!(
            f.run_default(&AtomicBool::new(false)),
            Outcome::Restored {
                network_ready: true
            }
        );

        // Different display returning after reset fails loudly.
        let swapped = Fixture::new();
        let cap2 = |_: &Path, _: u32| swapped.capability.get();
        let now2 = || swapped.clock.get();
        let sleep2 = |ms: u64| swapped.clock.set(swapped.clock.get() + ms as i64);
        let eth2 = || None;
        let swap_reset = |_: &Path, _: u32, _: u32, safe: &dyn Fn() -> bool| -> i32 {
            if !safe() {
                return RESET_ABORTED_UNSAFE;
            }
            swapped.set_devnum(3);
            swapped.set_display(true, 38);
            swapped.capability.set(Some(1));
            -1
        };
        let swap_hooks = Hooks {
            sys_root: swapped.path("sys"),
            dev_root: swapped.path("dev"),
            state_dir: swapped.path("state"),
            capability: &cap2,
            reset: &swap_reset,
            ethernet: &eth2,
            now_ms: &now2,
            sleep_ms: &sleep2,
            try_lock: &lock,
        };
        let fail = run_with_hooks(&AtomicBool::new(false), &swap_hooks);
        assert_eq!(fail, Outcome::Failed(FailReason::DisplayChanged));
        assert!(fail.user_warning().is_some());

        // Delayed USB Ethernet return waits until the route comes back.
        let net = Fixture::new();
        let eth_reads = Cell::new(0u32);
        let cap3 = |_: &Path, _: u32| net.capability.get();
        let now3 = || net.clock.get();
        let sleep3 = |ms: u64| net.clock.set(net.clock.get() + ms as i64);
        let eth3 = || {
            let n = eth_reads.get() + 1;
            eth_reads.set(n);
            if n == 2 {
                None
            } else {
                Some("eth0".to_owned())
            }
        };
        let ok_reset = |_: &Path, _: u32, _: u32, safe: &dyn Fn() -> bool| -> i32 {
            if !safe() {
                return RESET_ABORTED_UNSAFE;
            }
            net.set_devnum(3);
            net.capability.set(Some(1));
            -1
        };
        let net_hooks = Hooks {
            sys_root: net.path("sys"),
            dev_root: net.path("dev"),
            state_dir: net.path("state"),
            capability: &cap3,
            reset: &ok_reset,
            ethernet: &eth3,
            now_ms: &now3,
            sleep_ms: &sleep3,
            try_lock: &lock,
        };
        assert_eq!(
            run_with_hooks(&AtomicBool::new(false), &net_hooks),
            Outcome::Restored {
                network_ready: true
            }
        );
        assert!(eth_reads.get() >= 3);
    }

    #[test]
    fn stale_future_timestamp_does_not_permanently_block_cooldown() {
        let f = Fixture::new();
        // Simulate a stale persisted `last_attempt_ms` from a longer prior boot session when a
        // new dock attachment arrives at a smaller boot clock value.
        f.put(
            "state/attempt.json",
            br#"{"attachment":"old-dock|SER0|old-display","address":2,"attempted":false,"resetting":false,"capable":false,"last_attempt_ms":9000000}"#,
        );
        f.clock.set(1_000);
        assert_eq!(
            f.run_default(&AtomicBool::new(false)),
            Outcome::Restored {
                network_ready: true
            }
        );
        assert_eq!(f.resets.get(), 1);
    }
}
