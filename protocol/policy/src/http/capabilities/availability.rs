//! Feature availability matrix computed from parsed host [`Evidence`].

use super::HOST_DISPLAY_MODES_VERSION;
use super::types::{
    Availability, Evidence, Family, Feature, PERMISSION_CLIPBOARD_READ, PERMISSION_CLIPBOARD_SET,
    PERMISSION_SERVER_COMMAND, PYROWAVE_BANDWIDTH_PROBE_BYTES, Reason,
};

impl Evidence {
    pub(super) fn availability(&self, feature: Feature) -> Availability {
        use Availability::{Supported, Unknown, Unsupported};
        let rubylight = self.rust_host_version.is_some();
        let update = Unsupported(Some(Reason::UpdateHost));
        let pair = Unsupported(Some(Reason::Pair));
        match feature {
            Feature::Permissions => {
                if self.permission != -1 {
                    Supported
                } else {
                    self.absent(false)
                }
            }
            Feature::OtpPairing => {
                if self.permission != -1 || rubylight {
                    Supported
                } else {
                    self.absent(false)
                }
            }
            Feature::Clipboard => {
                if self.permission == -1 {
                    self.absent(false)
                } else if !self.paired {
                    pair
                } else if self.can_view()
                    && self.permission as u32
                        & (PERMISSION_CLIPBOARD_READ | PERMISSION_CLIPBOARD_SET)
                        != 0
                {
                    Supported
                } else {
                    Unsupported(Some(Reason::ClipboardPermission))
                }
            }
            Feature::ServerCommands => {
                if self.permission == -1 {
                    if self.server_commands > 0 {
                        Supported
                    } else {
                        self.absent(false)
                    }
                } else if !self.paired {
                    pair
                } else if self.permission as u32 & PERMISSION_SERVER_COMMAND == 0 {
                    Unsupported(Some(Reason::CommandPermission))
                } else if self.server_commands > 0 {
                    Supported
                } else {
                    Unsupported(Some(Reason::NoCommands))
                }
            }
            Feature::AppUuids => {
                if self.current_game_uuid {
                    Supported
                } else {
                    self.absent(false)
                }
            }
            // Rubylight and Vibepollo look an appuuid up before the ID.
            Feature::LaunchByUuid => {
                if self.vibepollo_extensions() {
                    Supported
                } else {
                    self.absent(false)
                }
            }
            Feature::VirtualDisplay => self.virtual_display(),
            Feature::VirtualDisplayHdr => {
                let display = self.virtual_display();
                if !display.is_supported() {
                    display
                } else {
                    match self.virtual_display_hdr_capable {
                        None => self.absent(false),
                        Some(true) => Supported,
                        Some(false) => Availability::NEVER,
                    }
                }
            }
            Feature::HostDisplayModes => {
                if !rubylight {
                    self.absent(false)
                } else if !self
                    .rubylight_version()
                    .is_some_and(|v| v >= HOST_DISPLAY_MODES_VERSION)
                {
                    update
                } else {
                    self.virtual_display()
                }
            }
            Feature::DisplayScale => {
                if !rubylight {
                    self.absent(false)
                } else if self.display_scale_version < 1 {
                    update
                } else {
                    self.virtual_display()
                }
            }
            // Rubylight, Apollo and Vibepollo read "59.94"; Sunshine truncates it to 59.
            Feature::FractionalRefresh => {
                if self.vibepollo_extensions() || self.permission != -1 {
                    Supported
                } else {
                    self.absent(false)
                }
            }
            Feature::HostTiming => {
                if rubylight {
                    Supported
                } else {
                    self.absent(false)
                }
            }
            Feature::HostVrr | Feature::RemoteSessionTiles | Feature::HostConfirmsReplacement => {
                if self.vibepollo_extensions() {
                    Supported
                } else {
                    self.absent(false)
                }
            }
            Feature::RuntimeBitrate => {
                let missing = if rubylight {
                    !self.encoder_bitrate
                } else {
                    self.frame_limiter.is_none()
                };
                if missing {
                    if rubylight {
                        update
                    } else {
                        self.absent(false)
                    }
                } else if !self.paired {
                    pair
                } else if self.can_view() {
                    Supported
                } else {
                    Unsupported(Some(Reason::ViewPermission))
                }
            }
            Feature::PyroWave => {
                if !self.pyrowave_fields && !rubylight {
                    self.absent(true)
                } else if self.pyrowave_codecs != 0 {
                    Supported
                } else {
                    Availability::NEVER
                }
            }
            Feature::PyroWaveRecords => {
                let pyrowave = self.availability(Feature::PyroWave);
                if !pyrowave.is_supported() {
                    pyrowave
                } else if !rubylight || self.rubylight_version().is_some_and(|v| v[0] >= 2) {
                    // Rubylight frames records since 2.0.0-rc.1; Vibepollo since it offered PyroWave.
                    Supported
                } else {
                    Availability::NEVER
                }
            }
            Feature::PyroWaveBandwidthProbe => {
                if !self.pyrowave_fields {
                    if rubylight { update } else { self.absent(true) }
                } else if !self.paired {
                    pair
                } else if self.pyrowave_probe_bytes == PYROWAVE_BANDWIDTH_PROBE_BYTES {
                    Supported
                } else {
                    Availability::NEVER
                }
            }
            Feature::HardwareMetrics => {
                if self.hardware_metrics_version == -1 {
                    if rubylight {
                        update
                    } else {
                        self.absent(false)
                    }
                } else if !self.paired {
                    pair
                } else if !self.can_view() {
                    Unsupported(Some(Reason::ViewPermission))
                } else if self.hardware_metrics_version == 1 {
                    Supported
                } else {
                    Unsupported(Some(Reason::HardwareMetricsOff))
                }
            }
            Feature::NetworkPath => {
                if self.network_path_version == -1 {
                    if rubylight {
                        update
                    } else {
                        self.absent(false)
                    }
                } else if !self.paired {
                    pair
                } else if self.network_path_version == 1 {
                    Supported
                } else {
                    Unsupported(Some(Reason::ViewPermission))
                }
            }
            Feature::FrameLimiterStatus => {
                if self.frame_limiter == Some(true) {
                    Supported
                } else {
                    self.absent(false)
                }
            }
            Feature::ControllerPreparation => {
                if self.controller_preparation {
                    Supported
                } else if rubylight {
                    update
                } else {
                    self.absent(false)
                }
            }
            Feature::WebUi => {
                if self.game_stream {
                    Availability::NEVER
                } else if self.family() != Family::Unknown {
                    Supported
                } else {
                    Unknown
                }
            }
            Feature::CursorShape => {
                if self.cursor_shape_version >= 1 {
                    Supported
                } else {
                    self.absent(false)
                }
            }
            Feature::AutomaticMouse => {
                if self.cursor_shape_version
                    >= i32::from(rubylight_protocol::cursor_shape::STATE_SERVERINFO_VERSION)
                {
                    Supported
                } else {
                    self.absent(false)
                }
            }
            // A host before 7.0 lists only `FrameWarpVersion`: its Frame Warp took the eight-byte
            // request this client no longer sends, so the player is told to update the PC.
            Feature::FrameWarp => {
                if self.frame_warp_protocol >= 2 {
                    Supported
                } else if self.frame_warp_version >= 1 {
                    update
                } else {
                    self.absent(false)
                }
            }
            // The host reports 0 over plain HTTP and to an unpaired certificate.
            Feature::NativeApi => {
                if self.native_api_version == -1 {
                    if rubylight {
                        update
                    } else {
                        self.absent(false)
                    }
                } else if !self.paired || self.native_api_version < 1 {
                    pair
                } else {
                    Supported
                }
            }
            // Rubylight and Vibepollo send the power fields only to a paired HTTPS client.
            Feature::Sleep => {
                if self.power_action_version == -1 {
                    // A paired HTTPS serverinfo always carries the power fields when the
                    // host has them, so their absence there rules Sleep out.
                    if !rubylight {
                        if self.paired {
                            Availability::NEVER
                        } else {
                            self.absent(true)
                        }
                    } else if !self.paired {
                        pair
                    } else {
                        update
                    }
                } else if !self.paired {
                    pair
                } else if self.power_action_version < 1 || !self.sleep_supported {
                    Availability::NEVER
                } else if !self.sleep_allowed {
                    Unsupported(Some(Reason::SleepPermission))
                } else {
                    Supported
                }
            }
            // From the native capabilities: the host's features, then the device's permission.
            Feature::FileUpload | Feature::FileDownload => {
                let (offered, allowed) = if feature == Feature::FileUpload {
                    (self.files_upload, self.file_upload_permission)
                } else {
                    (self.files_download, self.file_download_permission)
                };
                let native = self.availability(Feature::NativeApi);
                if !native.is_supported() {
                    native
                } else if !self.native_capabilities {
                    Unknown
                } else if !offered {
                    Availability::NEVER
                } else if !allowed {
                    Unsupported(Some(Reason::FilePermission))
                } else {
                    Supported
                }
            }
            // A 3.0 host leaves a field out when a setting or its hardware rules the feature
            // out, so a missing field says "not offered", never "update the host".
            Feature::DolbyVision => {
                self.serverinfo_bits(self.hdr_formats, rubylight_protocol::hdr::DOLBY_VISION)
            }
            Feature::Hlg => self.serverinfo_bits(self.hdr_formats, rubylight_protocol::hdr::HLG),
            Feature::ClientFec => self.serverinfo_version(self.fec_control_version),
            Feature::BandwidthProbe => self.serverinfo_version(self.bandwidth_probe_version),
            Feature::AudioPassthrough => {
                use rubylight_protocol::audio_ext::{CODEC_AC3, CODEC_EAC3, CODEC_PCM};
                // Without the field, a Sunshine-family host may still offer Dolby in its
                // DESCRIBE (`a=x-ss-audio-codec-offer`), which only the stream's handshake sees.
                if self.audio_codecs < 0
                    && matches!(
                        self.family(),
                        Family::Sunshine | Family::Apollo | Family::Vibepollo
                    )
                {
                    Unknown
                } else {
                    self.serverinfo_bits(self.audio_codecs, CODEC_PCM | CODEC_AC3 | CODEC_EAC3)
                }
            }
            Feature::Surround714 => self.serverinfo_bits(
                self.audio_layouts,
                rubylight_protocol::audio_ext::LAYOUT_MASK_714,
            ),
            Feature::TextInput => self.serverinfo_version(self.text_input_version),
            Feature::ClientKeyboardLayout => self.serverinfo_version(self.keyboard_layout_version),
            Feature::PenBarrelRoll => self.serverinfo_version(self.pen_barrel_roll_version),
            Feature::ControllerIdentity => {
                self.serverinfo_version(self.controller_identity_version)
            }
            Feature::PipelineRates => self.serverinfo_version(self.pipeline_rates_version),
            Feature::SecondScreen => self.serverinfo_version(self.second_screen_version),
            Feature::InternetPlay => self.serverinfo_version(self.internet_play_version),
            Feature::UsbForwarding => {
                let refused = (!self.usb_permission).then_some(Reason::UsbPermission);
                self.native_feature(self.usb_offered, refused)
            }
            Feature::ImageClipboard => {
                let native = self.native_feature(self.image_clipboard_offered, None);
                if native.is_supported() {
                    self.availability(Feature::Clipboard)
                } else {
                    native
                }
            }
            Feature::SharedFolders => {
                let refused = (!self.folder_permission).then_some(Reason::FolderPermission);
                self.native_feature(self.folders_offered, refused)
            }
            // No permission reason: a device without Join co-op still sees the sessions and
            // returns to its own slot; each session says why it cannot take a free one.
            Feature::Coop => self.native_feature(self.coop_offered, None),
            Feature::NeuralFrameGeneration => {
                let refused = (!self.view_permission).then_some(Reason::ViewPermission);
                self.native_feature(self.neural_offered, refused)
            }
            Feature::MicOnly => self.native_feature(self.mic_only_offered, None),
            Feature::ContinueHere => self.native_feature(self.continue_here_offered, None),
            Feature::PcRestart => self.native_feature(
                self.restart_offered,
                (!self.restart_shutdown_permission).then_some(Reason::RestartShutdownPermission),
            ),
            Feature::PcShutdown => self.native_feature(
                self.shutdown_offered,
                (!self.restart_shutdown_permission).then_some(Reason::RestartShutdownPermission),
            ),
            Feature::HostUpdate => self.native_feature(self.update_offered, None),
            Feature::PairingApprove => self.native_feature(
                self.pairing_offered,
                (!self.pairing_permission).then_some(Reason::PairingApprovePermission),
            ),
            // Serverinfo first: a host with the setting off lists neither, and says so before
            // its native capabilities are read.
            Feature::QuickSuspend => {
                let version = self.serverinfo_version(self.quick_suspend_version);
                if version.is_supported() {
                    self.native_feature(self.quick_suspend_offered, None)
                } else {
                    version
                }
            }
            // Both: serverinfo says the host keeps clips, the native API that this device may.
            Feature::StreamDvr => {
                let serverinfo = self.serverinfo_version(self.stream_dvr_version);
                if serverinfo.is_supported() {
                    self.native_feature(self.stream_dvr_offered, None)
                } else {
                    serverinfo
                }
            }
            // Both halves: the serverinfo field says the host has it on, the native feature
            // that this device may fetch its wake bundle.
            Feature::AwayWakeRelay => {
                let version = self.serverinfo_version(self.away_wake_relay_version);
                if version.is_supported() {
                    self.native_feature(self.wake_relay_offered, None)
                } else {
                    version
                }
            }
            Feature::StreamDoctorV2 => self.native_feature(self.stream_doctor_offered, None),
            // Read before a launch, from serverinfo; the native feature says the same.
            Feature::LaunchCurtain if self.launch_curtain_offered => Availability::Supported,
            Feature::LaunchCurtain => self.serverinfo_version(self.launch_curtain_version),
            Feature::HubSync => self.native_feature(self.hub_sync_offered, None),
            // Proven by both serverinfo PartyAudioVersion >= 1 and native `audio.party`.
            Feature::PartyAudio => {
                let serverinfo = self.serverinfo_version(self.party_audio_version);
                if serverinfo.is_supported() {
                    self.native_feature(self.party_audio_offered, None)
                } else {
                    serverinfo
                }
            }
        }
    }

    /// A serverinfo mask with any of `bits` set; a missing field is `absent(false)`.
    fn serverinfo_bits(&self, mask: i32, bits: u8) -> Availability {
        if mask >= 0 && mask & i32::from(bits) != 0 {
            Availability::Supported
        } else {
            self.absent(false)
        }
    }

    /// A serverinfo version of 1 or later; a missing field is `absent(false)`.
    fn serverinfo_version(&self, version: i32) -> Availability {
        if version >= 1 {
            Availability::Supported
        } else {
            self.absent(false)
        }
    }

    /// A native feature: the native API, then its capabilities, the feature, and `refused`
    /// when the device lacks its permission.
    fn native_feature(&self, offered: bool, refused: Option<Reason>) -> Availability {
        let native = self.availability(Feature::NativeApi);
        if !native.is_supported() {
            native
        } else if !self.native_capabilities {
            Availability::Unknown
        } else if !offered {
            Availability::NEVER
        } else if refused.is_some() {
            Availability::Unsupported(refused)
        } else {
            Availability::Supported
        }
    }
}
