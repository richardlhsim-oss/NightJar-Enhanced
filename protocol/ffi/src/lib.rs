//! C ABI over `rubylight-protocol` for the Android PyroWave Vulkan renderer (see
//! `include/rubylight_protocol.h`).
//!
//! Built as a static library linked into the client's native code. Outside tests it is
//! `no_std`: memory comes from the C allocator and a panic aborts, so the library needs
//! nothing beyond libc.
#![cfg_attr(not(any(test, windows)), no_std)]

extern crate alloc;

use alloc::boxed::Box;
use core::ffi::c_void;
use core::slice;
use rubylight_protocol::present_clock::{PresentClock, Settings};
use rubylight_protocol::pyrowave::early::{EarlyPush, Finish};
use rubylight_protocol::pyrowave::{self, Records};

/// Receives one decoder packet; returns false to stop and fail the frame.
pub type PushPacket = unsafe extern "C" fn(user: *mut c_void, data: *const u8, length: usize) -> bool;

unsafe fn bytes<'a>(data: *const u8, length: usize) -> &'a [u8] {
    if length == 0 {
        &[]
    } else {
        // SAFETY: caller guarantees `data` points to `length` readable bytes.
        unsafe { slice::from_raw_parts(data, length) }
    }
}

fn forward(push: PushPacket, user: *mut c_void) -> impl FnMut(&[u8]) -> bool {
    move |packet| unsafe { push(user, packet.as_ptr(), packet.len()) }
}

/// Creates record reassembly state for a stream of the negotiated geometry; a zero width or
/// height means none was negotiated.
#[unsafe(no_mangle)]
pub extern "C" fn rp_pyrowave_records_new(width: u32, height: u32, chroma444: bool) -> *mut Records {
    let records = if width == 0 || height == 0 { Records::default() } else { Records::with_geometry(width, height, chroma444) };
    Box::into_raw(Box::new(records))
}

/// # Safety
/// `records` comes from `rp_pyrowave_records_new` and is not used afterwards; null is ignored.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn rp_pyrowave_records_free(records: *mut Records) {
    if !records.is_null() {
        // SAFETY: caller guarantees `records` was allocated by `rp_pyrowave_records_new`.
        unsafe { drop(Box::from_raw(records)) };
    }
}

/// Feeds one record-framed frame to `push`, sequence header first.
///
/// # Safety
/// `records` is live, `data` points to `length` readable bytes, and `push` is safe to call
/// with `user`.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn rp_pyrowave_records_push_frame(
    records: *mut Records,
    data: *const u8,
    length: usize,
    push: PushPacket,
    user: *mut c_void,
) -> bool {
    // SAFETY: caller guarantees `records` is live and `data` has `length` readable bytes.
    unsafe { (*records).push_frame(bytes(data, length), forward(push, user)) }
}

/// Share of the last frame's records that were lost, 0-100.
///
/// # Safety
/// `records` is live.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn rp_pyrowave_records_loss_percent(records: *const Records) -> f32 {
    // SAFETY: caller guarantees `records` is live.
    unsafe { (*records).loss_percent }
}

/// Validates an ordinary (pre-record) container and feeds its packets to `push`.
///
/// # Safety
/// `data` points to `length` readable bytes, and `push` is safe to call with `user`.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn rp_pyrowave_push_container(
    data: *const u8,
    length: usize,
    push: PushPacket,
    user: *mut c_void,
) -> bool {
    // SAFETY: caller guarantees `data` points to `length` readable bytes.
    pyrowave::push_container(unsafe { bytes(data, length) }, forward(push, user))
}

/// Creates early record push state (`pyrowave::early::EarlyPush`).
#[unsafe(no_mangle)]
pub extern "C" fn rp_pyrowave_early_new() -> *mut EarlyPush {
    Box::into_raw(Box::new(EarlyPush::default()))
}

/// # Safety
/// `early` comes from `rp_pyrowave_early_new` and is not used afterwards; null is ignored.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn rp_pyrowave_early_free(early: *mut EarlyPush) {
    if !early.is_null() {
        // SAFETY: caller guarantees `early` was allocated by `rp_pyrowave_early_new`.
        unsafe { drop(Box::from_raw(early)) };
    }
}

/// Packets of the frame in progress in the envelope layout (per packet its byte length, its flags
/// and its payload); `first` starts a frame, after the caller cleared its decoder. The records
/// they complete go to `push`.
///
/// # Safety
/// `early` and `records` are live, `data` points to `length` readable bytes, and `push` is safe
/// to call with `user`.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn rp_pyrowave_early_chunks(
    early: *mut EarlyPush,
    records: *mut Records,
    data: *const u8,
    length: usize,
    first: bool,
    push: PushPacket,
    user: *mut c_void,
) {
    // SAFETY: caller guarantees `early`, `records`, and `data[..length]` are valid.
    unsafe {
        (*early).chunks(
            &mut *records,
            bytes(data, length),
            first,
            forward(push, user),
        );
    }
}

/// `rp_pyrowave_early_finish`: no packet came early, push the frame whole.
pub const RP_PYROWAVE_EARLY_WHOLE: i32 = 0;
/// `rp_pyrowave_early_finish`: the early packets were not the frame; clear and push it whole.
pub const RP_PYROWAVE_EARLY_FALLBACK: i32 = 1;
/// `rp_pyrowave_early_finish`: the frame is complete in the decoder.
pub const RP_PYROWAVE_EARLY_DONE: i32 = 2;

/// Ends the frame whose container is `data` (`length` bytes); one of `RP_PYROWAVE_EARLY_*`. With
/// DONE the header and the records not pushed yet went to `push`.
///
/// # Safety
/// `early` and `records` are live, `data` points to `length` readable bytes, and `push` is safe
/// to call with `user`.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn rp_pyrowave_early_finish(
    early: *mut EarlyPush,
    records: *mut Records,
    data: *const u8,
    length: usize,
    push: PushPacket,
    user: *mut c_void,
) -> i32 {
    // SAFETY: caller guarantees `early`, `records`, and `data[..length]` are valid.
    match unsafe { (*early).finish(&mut *records, bytes(data, length), forward(push, user)) } {
        Finish::Whole => RP_PYROWAVE_EARLY_WHOLE,
        Finish::Fallback => RP_PYROWAVE_EARLY_FALLBACK,
        Finish::Done => RP_PYROWAVE_EARLY_DONE,
    }
}

/// Frames finished early and frames that fell back to the whole push, since creation.
///
/// # Safety
/// `early` is live; `done` and `fallback` are writable.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn rp_pyrowave_early_stats(
    early: *const EarlyPush,
    done: *mut u64,
    fallback: *mut u64,
) {
    // SAFETY: caller guarantees `early` is live and `done`/`fallback` are writable.
    unsafe {
        *done = (*early).stats.done;
        *fallback = (*early).stats.fallback;
    }
}

/// Values of [`PresentClock`]'s settings; see `present_clock::Settings`.
#[repr(C)]
pub struct RpPresentSettings {
    pub window: u32,
    pub percentile: u8,
    pub margin_us: i64,
    pub decay_us: i64,
    pub max_hold_us: i64,
    pub min_interval_us: i64,
    /// `Settings::max_spread_us`; zero or less is `None`.
    pub max_spread_us: i64,
}

impl From<&RpPresentSettings> for Settings {
    fn from(s: &RpPresentSettings) -> Self {
        Settings {
            window: s.window as usize,
            percentile: s.percentile,
            margin_us: s.margin_us,
            decay_us: s.decay_us,
            max_hold_us: s.max_hold_us,
            max_spread_us: (s.max_spread_us > 0).then_some(s.max_spread_us),
            min_interval_us: s.min_interval_us,
        }
    }
}

impl From<&Settings> for RpPresentSettings {
    fn from(s: &Settings) -> Self {
        RpPresentSettings {
            window: s.window as u32,
            percentile: s.percentile,
            margin_us: s.margin_us,
            decay_us: s.decay_us,
            max_hold_us: s.max_hold_us,
            min_interval_us: s.min_interval_us,
            max_spread_us: s.max_spread_us.unwrap_or(0),
        }
    }
}

/// # Safety
/// `out` is writable.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn rp_present_settings_adaptive(out: *mut RpPresentSettings) {
    // SAFETY: caller guarantees `out` is writable.
    unsafe { out.write((&Settings::adaptive(0)).into()) };
}

/// # Safety
/// `settings` is readable.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn rp_present_clock_new(settings: *const RpPresentSettings) -> *mut PresentClock {
    // SAFETY: caller guarantees `settings` is readable.
    let settings = unsafe { &*settings };
    Box::into_raw(Box::new(PresentClock::new(settings.into())))
}

/// # Safety
/// `clock` comes from `rp_present_clock_new` and is not used afterwards; null is ignored.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn rp_present_clock_free(clock: *mut PresentClock) {
    if !clock.is_null() {
        // SAFETY: caller guarantees `clock` was allocated by `rp_present_clock_new`.
        unsafe { drop(Box::from_raw(clock)) };
    }
}

/// One frame's schedule; see `present_clock::Schedule`. `latency_us` is -1 without clock sync.
#[repr(C)]
pub struct RpPresentSchedule {
    pub present_us: u64,
    pub hold_us: i64,
    pub latency_us: i64,
    pub late: bool,
}

/// When to present the frame with RTP timestamp `rtp` that was ready at `ready_us` (client
/// microseconds, the clock the clock sync requests use).
///
/// # Safety
/// `clock` is live.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn rp_present_clock_schedule(clock: *mut PresentClock, rtp: u32, ready_us: u64) -> RpPresentSchedule {
    // SAFETY: caller guarantees `clock` is live.
    let s = unsafe { (*clock).schedule(rtp, ready_us) };
    RpPresentSchedule {
        present_us: s.present_us,
        hold_us: s.hold_us,
        latency_us: s.latency_us.unwrap_or(-1),
        late: s.late,
    }
}

/// Forgets the frames seen, for a new stream size or a decoder reset; clock sync stays.
///
/// # Safety
/// `clock` is live.
#[unsafe(no_mangle)]
pub unsafe extern "C" fn rp_present_clock_reset(clock: *mut PresentClock) {
    // SAFETY: caller guarantees `clock` is live.
    unsafe { (*clock).reset() };
}

// Windows clients link the standard library (the MSVC CRT has no posix_memalign).
#[cfg(not(any(test, windows)))]
mod runtime {
    use core::alloc::{GlobalAlloc, Layout};
    use core::ffi::c_void;

    unsafe extern "C" {
        fn malloc(size: usize) -> *mut c_void;
        fn free(pointer: *mut c_void);
        fn realloc(pointer: *mut c_void, size: usize) -> *mut c_void;
        fn posix_memalign(pointer: *mut *mut c_void, alignment: usize, size: usize) -> i32;
        fn abort() -> !;
    }

    /// malloc already aligns to 16 bytes on every Android ABI.
    const MALLOC_ALIGN: usize = 16;

    struct CAllocator;

    unsafe impl GlobalAlloc for CAllocator {
        unsafe fn alloc(&self, layout: Layout) -> *mut u8 {
            if layout.align() <= MALLOC_ALIGN {
                // SAFETY: `malloc` returns 16-byte aligned memory on Android ABIs.
                return unsafe { malloc(layout.size()) } as *mut u8;
            }
            let mut pointer = core::ptr::null_mut();
            let alignment = layout.align().max(core::mem::size_of::<usize>());
            // SAFETY: `pointer` is a valid out-pointer and `alignment` is a power of two >= pointer size.
            if unsafe { posix_memalign(&mut pointer, alignment, layout.size()) } == 0 {
                pointer as *mut u8
            } else {
                core::ptr::null_mut()
            }
        }

        unsafe fn dealloc(&self, pointer: *mut u8, _: Layout) {
            // SAFETY: `pointer` was allocated by `CAllocator::alloc`.
            unsafe { free(pointer as *mut c_void) };
        }

        unsafe fn realloc(&self, pointer: *mut u8, layout: Layout, size: usize) -> *mut u8 {
            if layout.align() <= MALLOC_ALIGN {
                // SAFETY: `pointer` was allocated with `malloc` and `size` is the new size.
                return unsafe { realloc(pointer as *mut c_void, size) } as *mut u8;
            }
            // SAFETY: `size` and `layout.align()` satisfy GlobalAlloc::realloc preconditions.
            unsafe {
                let moved = self.alloc(Layout::from_size_align_unchecked(size, layout.align()));
                if !moved.is_null() {
                    core::ptr::copy_nonoverlapping(pointer, moved, layout.size().min(size));
                    self.dealloc(pointer, layout);
                }
                moved
            }
        }
    }

    #[global_allocator]
    static ALLOCATOR: CAllocator = CAllocator;

    #[panic_handler]
    fn panic(_: &core::panic::PanicInfo) -> ! {
        unsafe { abort() }
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use rubylight_protocol::present_clock::ADAPTIVE_SPREAD_US;

    #[test]
    fn present_settings_carry_the_spread_bound_across_the_c_struct() {
        let mut out = core::mem::MaybeUninit::<RpPresentSettings>::uninit();
        // SAFETY: `out` is writable and written before it is read.
        let adaptive = unsafe {
            rp_present_settings_adaptive(out.as_mut_ptr());
            out.assume_init()
        };
        assert_eq!(adaptive.max_spread_us, ADAPTIVE_SPREAD_US);
        assert_eq!(Settings::from(&adaptive), Settings::adaptive(0));
    }
}
