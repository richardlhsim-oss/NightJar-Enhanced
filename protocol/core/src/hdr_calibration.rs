//! Client display HDR calibration volume wire contract shared by Rubylight and Nightjar.
//!
//! Advertised in serverinfo as `HdrCalibrationVersion` (`1`) and sent on `/launch`
//! and `/resume` via `rlHdrMinMillinits`, `rlHdrPeakNits`, and `rlHdrMaxFallNits`
//! only when the host advertises support — preserving 100% stock Moonlight
//! compatibility and zero per-frame streaming overhead.

use crate::control::DisplayCaps;

/// Serverinfo element advertising support for calibrated HDR display volume launch parameters.
pub const SERVERINFO_FIELD: &str = "HdrCalibrationVersion";
/// Current wire version of [`SERVERINFO_FIELD`].
pub const SERVERINFO_VERSION: u8 = 1;

/// Launch query parameter: minimum luminance / black-level clip in millinits (`0..=500`, i.e. `0.000..=0.500` nits).
pub const MIN_MILLINITS_PARAMETER: &str = "rlHdrMinMillinits";
/// Launch query parameter: peak luminance clip in nits (`200..=4000`).
pub const PEAK_NITS_PARAMETER: &str = "rlHdrPeakNits";
/// Launch query parameter: full-frame sustained luminance clip (MaxFALL) in nits (`100..=2000`, `<= peak`).
pub const MAX_FALL_NITS_PARAMETER: &str = "rlHdrMaxFallNits";

/// Minimum supported black-level clip in millinits (`0.000` nits, true OLED black).
pub const MIN_LUMINANCE_MILLINITS_MIN: u16 = 0;
/// Maximum supported black-level clip in millinits (`0.500` nits).
pub const MIN_LUMINANCE_MILLINITS_MAX: u16 = 500;
/// Minimum supported peak luminance clip in nits.
pub const PEAK_NITS_MIN: u16 = 200;
/// Maximum supported peak luminance clip in nits.
pub const PEAK_NITS_MAX: u16 = 4000;
/// Minimum supported full-frame sustained luminance clip in nits.
pub const MAX_FALL_NITS_MIN: u16 = 100;
/// Maximum supported full-frame sustained luminance clip in nits.
pub const MAX_FALL_NITS_MAX: u16 = 2000;

/// Calibrated HDR display luminance volume measured by Nightjar's in-app patterns.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub struct HdrCalibrationVolume {
    /// Minimum luminance / black-level clip in millinits (`0..=500` -> `0.000..=0.500` nits).
    pub min_millinits: u16,
    /// Peak highlight luminance clip in nits (`200..=4000`).
    pub peak_nits: u16,
    /// Full-frame sustained luminance clip in nits (`100..=2000`, clamped `<= peak_nits`).
    pub max_fall_nits: u16,
}

impl Default for HdrCalibrationVolume {
    fn default() -> Self {
        Self::DEFAULT
    }
}

impl HdrCalibrationVolume {
    /// Starting reference volume before user adjustment (`0.005` / `1000` / `400` nits).
    pub const DEFAULT: Self = Self {
        min_millinits: 5,
        peak_nits: 1000,
        max_fall_nits: 400,
    };

    /// Clamps every field into its valid range and enforces `max_fall_nits <= peak_nits`.
    #[must_use]
    pub const fn normalized(self) -> Self {
        let peak_nits = clamp_u16(self.peak_nits, PEAK_NITS_MIN, PEAK_NITS_MAX);
        let max_fall_cap = if peak_nits < MAX_FALL_NITS_MAX {
            peak_nits
        } else {
            MAX_FALL_NITS_MAX
        };
        let max_fall_nits = clamp_u16(self.max_fall_nits, MAX_FALL_NITS_MIN, max_fall_cap);
        let min_millinits = clamp_u16(
            self.min_millinits,
            MIN_LUMINANCE_MILLINITS_MIN,
            MIN_LUMINANCE_MILLINITS_MAX,
        );
        Self {
            min_millinits,
            peak_nits,
            max_fall_nits,
        }
    }

    /// Whether all fields fall within valid calibration bounds and `max_fall_nits <= peak_nits`.
    #[must_use]
    pub const fn is_valid(self) -> bool {
        self.min_millinits <= MIN_LUMINANCE_MILLINITS_MAX
            && self.peak_nits >= PEAK_NITS_MIN
            && self.peak_nits <= PEAK_NITS_MAX
            && self.max_fall_nits >= MAX_FALL_NITS_MIN
            && self.max_fall_nits <= MAX_FALL_NITS_MAX
            && self.max_fall_nits <= self.peak_nits
    }

    /// Minimum luminance in nits (`0.000..=0.500`).
    #[must_use]
    pub fn min_nits(self) -> f64 {
        f64::from(self.min_millinits) / 1000.0
    }

    /// Normalized `(parameter_name, integer_value)` pairs for `/launch` and `/resume`.
    #[must_use]
    pub const fn launch_parameters(self) -> [(&'static str, u16); 3] {
        let v = self.normalized();
        [
            (MIN_MILLINITS_PARAMETER, v.min_millinits),
            (PEAK_NITS_PARAMETER, v.peak_nits),
            (MAX_FALL_NITS_PARAMETER, v.max_fall_nits),
        ]
    }

    /// Parses calibrated display luminance parameters from a launch query lookup function.
    ///
    /// Requires a valid numeric `rlHdrPeakNits` parameter within `1..=10000`. Missing
    /// `rlHdrMaxFallNits` or `rlHdrMinMillinits` default proportionally (`2/5` of peak and
    /// `50` millinits); malformed non-numeric values in optional fields reject the whole volume.
    pub fn parse_launch<'a, F>(get: F) -> Option<Self>
    where
        F: Fn(&str) -> Option<&'a str>,
    {
        let raw_peak = get(PEAK_NITS_PARAMETER)?;
        let peak_u32 = parse_u32(raw_peak)?;
        if peak_u32 == 0 || peak_u32 > 10_000 {
            return None;
        }
        let peak_nits = clamp_u16(peak_u32 as u16, PEAK_NITS_MIN, PEAK_NITS_MAX);
        let max_fall_nits = match get(MAX_FALL_NITS_PARAMETER) {
            Some(raw) => {
                let parsed = parse_u32(raw)?;
                if parsed == 0 || parsed > 10_000 {
                    return None;
                }
                parsed as u16
            }
            None => (u32::from(peak_nits) * 2 / 5) as u16,
        };
        let min_millinits = match get(MIN_MILLINITS_PARAMETER) {
            Some(raw) => {
                let parsed = parse_u32(raw)?;
                if parsed > 10_000 {
                    return None;
                }
                parsed as u16
            }
            None => 50,
        };
        Some(
            Self {
                min_millinits,
                peak_nits,
                max_fall_nits,
            }
            .normalized(),
        )
    }

    /// Encodes this calibrated volume as a `0x5531` [`DisplayCaps`] report.
    #[must_use]
    pub const fn to_display_caps(self) -> DisplayCaps {
        let v = self.normalized();
        DisplayCaps {
            hdr: true,
            max_centinits: (v.peak_nits as u32) * 100,
            max_average_centinits: (v.max_fall_nits as u32) * 100,
            min_decimillinits: (v.min_millinits as u32) * 10,
        }
    }
}

const fn clamp_u16(v: u16, lo: u16, hi: u16) -> u16 {
    if v < lo {
        lo
    } else if v > hi {
        hi
    } else {
        v
    }
}

fn parse_u32(raw: &str) -> Option<u32> {
    let trimmed = raw.trim();
    if trimmed.is_empty() || !trimmed.bytes().all(|b| b.is_ascii_digit()) {
        return None;
    }
    trimmed.parse::<u32>().ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn normalizes_and_validates_bounds() {
        assert!(HdrCalibrationVolume::DEFAULT.is_valid());
        let clamped = HdrCalibrationVolume {
            min_millinits: 900,
            peak_nits: 9000,
            max_fall_nits: 3000,
        }
        .normalized();
        assert_eq!(
            clamped,
            HdrCalibrationVolume {
                min_millinits: 500,
                peak_nits: 4000,
                max_fall_nits: 2000,
            }
        );
        assert!(clamped.is_valid());

        // Full-frame sustained luminance never exceeds peak luminance.
        let low_peak = HdrCalibrationVolume {
            min_millinits: 0,
            peak_nits: 250,
            max_fall_nits: 400,
        }
        .normalized();
        assert_eq!(low_peak.peak_nits, 250);
        assert_eq!(low_peak.max_fall_nits, 250);
        assert_eq!(low_peak.min_millinits, 0);
        assert!(low_peak.is_valid());

        assert!(
            !HdrCalibrationVolume {
                min_millinits: 0,
                peak_nits: 300,
                max_fall_nits: 350,
            }
            .is_valid()
        );
    }

    #[test]
    fn launch_parameters_round_trip_and_reject_malformed() {
        let vol = HdrCalibrationVolume {
            min_millinits: 12,
            peak_nits: 1450,
            max_fall_nits: 620,
        };
        let params = vol.launch_parameters();
        let strings: [(&str, alloc::string::String); 3] = [
            (params[0].0, alloc::format!("{}", params[0].1)),
            (params[1].0, alloc::format!("{}", params[1].1)),
            (params[2].0, alloc::format!("{}", params[2].1)),
        ];
        let parsed = HdrCalibrationVolume::parse_launch(|k| {
            strings
                .iter()
                .find_map(|(name, v)| (*name == k).then_some(v.as_str()))
        });
        assert_eq!(parsed, Some(vol));

        // Missing peak returns None.
        assert_eq!(HdrCalibrationVolume::parse_launch(|_| None), None);
        // Zero or non-numeric peak returns None.
        assert_eq!(
            HdrCalibrationVolume::parse_launch(|k| (k == PEAK_NITS_PARAMETER).then_some("0")),
            None
        );
        assert_eq!(
            HdrCalibrationVolume::parse_launch(|k| (k == PEAK_NITS_PARAMETER).then_some("abc")),
            None
        );
        // Peak alone derives proportional full-frame and default 50-millinit floor.
        let peak_only =
            HdrCalibrationVolume::parse_launch(|k| (k == PEAK_NITS_PARAMETER).then_some("1500"))
                .unwrap();
        assert_eq!(
            peak_only,
            HdrCalibrationVolume {
                min_millinits: 50,
                peak_nits: 1500,
                max_fall_nits: 600,
            }
        );
    }

    #[test]
    fn converts_to_valid_display_caps() {
        let vol = HdrCalibrationVolume {
            min_millinits: 5,
            peak_nits: 1800,
            max_fall_nits: 650,
        };
        let caps = vol.to_display_caps();
        assert!(caps.hdr);
        assert_eq!(caps.max_nits(), Some(1800));
        assert_eq!(caps.max_average_nits(), Some(650));
        assert_eq!(caps.min_decimillinits, 50);
        let encoded = caps.encode();
        assert_eq!(DisplayCaps::decode(&encoded), Some(caps));
    }
}
