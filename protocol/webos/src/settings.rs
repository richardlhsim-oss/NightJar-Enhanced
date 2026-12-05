//! What a stream asks for, from Nightjar's shared settings: the same catalog the desktop app
//! edits (`nightjar_desktop_config`), with each PC's and game's own settings applied first.

use nightjar_desktop_config::config::{AudioChannels, CodecPreference, HostDisplay, Settings};
use nightjar_desktop_config::stream_types::{Display, stream_mode};
use nightjar_policy::viewport_scale::{FormFactor, Viewport, scale};

/// The panel assumed when the TV does not say: 4K at 60 Hz.
const FALLBACK_DISPLAY: Display = Display {
    width: 3840,
    height: 2160,
    refresh_hz: 60.0,
    refresh_reported: false,
};

/// The panel a "native" stream follows, from what the TV reports (SDL-webOS asks its panel
/// controller and its SoC output rate), else 4K60. The stream follows the panel as it is, above
/// 4K60 too: Settings and the launch say when that may be more than the decoder keeps up with
/// (`nightjar_desktop_ui::ui::tv_stream`). A size or rate no TV has is not trusted.
pub fn tv_display(panel: Option<(u32, u32)>, refresh_hz: Option<u32>) -> Display {
    let (width, height) = match panel {
        Some((w, h)) if (1280..=7680).contains(&w) && (720..=4320).contains(&h) => (w, h),
        _ => (FALLBACK_DISPLAY.width, FALLBACK_DISPLAY.height),
    };
    let rate = refresh_hz.filter(|hz| (24..=240).contains(hz));
    Display {
        width,
        height,
        refresh_hz: rate.map_or(FALLBACK_DISPLAY.refresh_hz, |hz| hz as f32),
        refresh_reported: rate.is_some(),
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Codec {
    /// The best the PC offers of HEVC and H.264.
    Auto,
    H264,
    Hevc,
    Av1,
}

#[derive(Clone, Debug)]
pub struct StreamOptions {
    pub width: u32,
    pub height: u32,
    pub fps: u32,
    pub bitrate_kbps: u32,
    pub codec: Codec,
    pub hdr: bool,
    pub surround: bool,
    pub play_audio_on_host: bool,
    pub sops: bool,
    pub virtual_display: bool,
    pub virtual_display_scale: u32,
    pub virtual_display_dpi: u32,
    pub host_display: HostDisplay,
}

impl StreamOptions {
    /// `settings` already holds the PC's and the game's own values. Surround plays as 5.1 PCM
    /// where the TV's output takes six channels, else stereo.
    pub fn from_settings(settings: &Settings, display: Display, multichannel: bool) -> Self {
        let (width, height, fps, _) = stream_mode(settings, display);
        let bitrate_kbps = if settings.bitrate_kbps == 0 {
            nightjar_policy::bitrate::default_kbps(width, height, fps)
        } else {
            settings.bitrate_kbps
        };
        let codec = match settings.codec {
            CodecPreference::H264 => Codec::H264,
            CodecPreference::Hevc => Codec::Hevc,
            CodecPreference::Av1 => Codec::Av1,
            // PyroWave needs a GPU decoder the TV lacks.
            CodecPreference::Auto | CodecPreference::PyroWave | CodecPreference::PyroWave444 => Codec::Auto,
        };
        Self {
            width,
            height,
            fps,
            bitrate_kbps,
            codec,
            hdr: settings.hdr,
            surround: multichannel && settings.audio != AudioChannels::Stereo,
            play_audio_on_host: settings.play_audio_on_host,
            sops: false,
            virtual_display: settings.virtual_display,
            virtual_display_scale: settings.virtual_display_scale,
            virtual_display_dpi: settings.virtual_display_dpi,
            host_display: settings.host_display,
        }
    }

    pub fn codec_name(&self) -> &'static str {
        match self.codec {
            Codec::Auto => "Automatic",
            Codec::H264 => "H.264",
            Codec::Hevc => "HEVC",
            Codec::Av1 => "AV1",
        }
    }
}

/// The interface size a TV's 1920×1080 plane gets on a first start: Nightjar's TV rule
/// (`nightjar_policy::viewport_scale`, as on Android TV), rounded to an Interface size step.
pub fn tv_zoom_percent() -> u32 {
    let viewport = Viewport {
        width_dp: 1920.0,
        height_dp: 1080.0,
        dpi: 0.0,
        form: FormFactor::Tv,
        user_scale_pct: 100,
        tv_compact: false,
    };
    let percent = (scale(&viewport).ui * 100.0).round() as u32;
    nightjar_policy::settings_catalog_gen::UI_ZOOM_STEPS
        .iter()
        .copied()
        .min_by_key(|step| step.abs_diff(percent))
        .unwrap_or(150)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn tv_display_follows_the_panel() {
        let d = tv_display(Some((1920, 1080)), Some(60));
        assert_eq!((d.width, d.height, d.refresh_hz, d.refresh_reported), (1920, 1080, 60.0, true));
        let d = tv_display(Some((1920, 1080)), Some(50));
        assert_eq!(d.refresh_hz, 50.0);
    }

    #[test]
    fn tv_display_falls_back_to_4k60() {
        let d = tv_display(None, None);
        assert_eq!((d.width, d.height, d.refresh_hz, d.refresh_reported), (3840, 2160, 60.0, false));
        // A size or rate no TV has is not trusted.
        let d = tv_display(Some((640, 480)), Some(0));
        assert_eq!((d.width, d.height, d.refresh_hz, d.refresh_reported), (3840, 2160, 60.0, false));
        assert_eq!(tv_display(Some((15360, 8640)), Some(500)).width, 3840);
    }

    #[test]
    fn automatic_follows_the_whole_panel() {
        let settings = Settings::default();
        // A 120 Hz 4K panel streams at 4K120, an 8K one at 8K: the TV warns, it does not hold back.
        let options = StreamOptions::from_settings(&settings, tv_display(Some((3840, 2160)), Some(120)), false);
        assert_eq!((options.width, options.height, options.fps), (3840, 2160, 120));
        let options = StreamOptions::from_settings(&settings, tv_display(Some((7680, 4320)), Some(60)), false);
        assert_eq!((options.width, options.height, options.fps), (7680, 4320, 60));
        let options = StreamOptions::from_settings(&settings, tv_display(None, None), false);
        assert_eq!(options.fps, 60);
    }
}
