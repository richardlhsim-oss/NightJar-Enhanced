//! Opus decoding with libopus, opened at run time: the copy bundled in the app's `lib/` folder
//! when the package carries one, else the TV's own `libopus.so.0`.

use std::ffi::{c_int, c_void};
use std::path::Path;
use std::sync::OnceLock;

use libloading::Library;
use nightjar_core::rtsp::OpusConfig;

struct Api {
    _lib: Library,
    create: unsafe extern "C" fn(i32, c_int, c_int, c_int, *const u8, *mut c_int) -> *mut c_void,
    decode: unsafe extern "C" fn(*mut c_void, *const u8, i32, *mut i16, c_int, c_int) -> c_int,
    destroy: unsafe extern "C" fn(*mut c_void),
}

fn api() -> Result<&'static Api, String> {
    static API: OnceLock<Result<Api, String>> = OnceLock::new();
    API.get_or_init(|| {
        let mut candidates = Vec::new();
        if let Some(dir) = crate::paths::app_dir() {
            candidates.push(dir.join("lib/libopus.so.0"));
        }
        candidates.push(Path::new("libopus.so.0").to_path_buf());
        candidates.push(Path::new("libopus.so").to_path_buf());
        let mut last = String::from("not found");
        for candidate in candidates {
            if candidate.is_absolute() && !candidate.exists() {
                continue;
            }
            // SAFETY: loading libopus runs no code beyond its initialisers.
            let lib = match unsafe { Library::new(&candidate) } {
                Ok(lib) => lib,
                Err(e) => {
                    last = e.to_string();
                    continue;
                }
            };
            // SAFETY: the libopus 1.x multistream decoder ABI.
            let bound = unsafe {
                let create = lib.get(b"opus_multistream_decoder_create\0").map(|f| *f);
                let decode = lib.get(b"opus_multistream_decode\0").map(|f| *f);
                let destroy = lib.get(b"opus_multistream_decoder_destroy\0").map(|f| *f);
                match (create, decode, destroy) {
                    (Ok(create), Ok(decode), Ok(destroy)) => Some((create, decode, destroy)),
                    _ => None,
                }
            };
            if let Some((create, decode, destroy)) = bound {
                crate::log::line(&format!("audio: libopus from {}", candidate.display()));
                return Ok(Api {
                    _lib: lib,
                    create,
                    decode,
                    destroy,
                });
            }
        }
        Err(format!("libopus could not be opened: {last}"))
    })
    .as_ref()
    .map_err(Clone::clone)
}

/// A multistream Opus decoder for one stream's layout.
pub struct Decoder {
    api: &'static Api,
    state: *mut c_void,
    pub channels: usize,
    pub samples_per_frame: usize,
}

// SAFETY: the decoder state is used from one thread at a time (the audio thread owns it).
unsafe impl Send for Decoder {}

impl Decoder {
    pub fn new(config: &OpusConfig, samples_per_frame: usize) -> Result<Self, String> {
        let api = api()?;
        let mut error = 0;
        // SAFETY: the mapping array holds `channel_count` entries (MAX_CHANNELS is larger).
        let state = unsafe {
            (api.create)(
                config.sample_rate as i32,
                c_int::from(config.channel_count),
                c_int::from(config.streams),
                c_int::from(config.coupled_streams),
                config.mapping.as_ptr(),
                &mut error,
            )
        };
        if state.is_null() || error != 0 {
            return Err(format!("opus decoder: error {error}"));
        }
        Ok(Self {
            api,
            state,
            channels: usize::from(config.channel_count),
            samples_per_frame,
        })
    }

    /// Decodes one packet (or conceals a lost one) into interleaved s16 samples; returns the
    /// samples per channel written.
    pub fn decode(&mut self, packet: Option<&[u8]>, out: &mut Vec<i16>) -> usize {
        out.resize(self.samples_per_frame * self.channels, 0);
        let (data, len) = match packet {
            Some(p) => (p.as_ptr(), p.len() as i32),
            None => (std::ptr::null(), 0),
        };
        // SAFETY: `out` holds samples_per_frame * channels samples; `data` is `len` bytes or null.
        let n = unsafe {
            (self.api.decode)(
                self.state,
                data,
                len,
                out.as_mut_ptr(),
                self.samples_per_frame as c_int,
                0,
            )
        };
        if n < 0 {
            out.iter_mut().for_each(|s| *s = 0);
            return self.samples_per_frame;
        }
        out.truncate(n as usize * self.channels);
        n as usize
    }
}

impl Drop for Decoder {
    fn drop(&mut self) {
        // SAFETY: created by opus_multistream_decoder_create, destroyed once.
        unsafe { (self.api.destroy)(self.state) };
    }
}
