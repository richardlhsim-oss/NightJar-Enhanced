//! Automatic Windows IME suspension while a stream actively captures keyboard input
//! (ported in concept from `qiin2333/moonlight-qt` Win32 IMM handling).
//!
//! Uses `ImmAssociateContextEx(hwnd, NULL, 0)` while streaming keyboard input is captured and
//! focused, and restores default IME association (`IACE_DEFAULT`) via an RAII guard whenever the
//! Control Center opens, focus is lost, input is released, or the stream ends/unwinds.

use sdl3_sys::everything::*;

/// Pure state predicate deciding whether local Windows IME should be suspended right now.
///
/// Suspends IME only while keyboard input is actively captured and routed to the remote PC:
/// opening the Control Center, losing focus, releasing capture, activating an OSK text field, or
/// running a microphone-only session immediately restores local IME.
pub fn should_suspend_ime(
    captured: bool,
    focused: bool,
    menu_visible: bool,
    text_field_active: bool,
    mic_only: bool,
) -> bool {
    captured && focused && !menu_visible && !text_field_active && !mic_only
}

/// Platform backend for suspending and restoring window IME association.
pub trait ImeBackend {
    /// Suspends local IME on the bound window. Returns `true` if suspension succeeded.
    fn suspend(&mut self) -> bool;
    /// Restores default IME association on the bound window.
    fn restore(&mut self);
}

/// RAII guard tracking whether local IME is currently suspended and guaranteeing restoration on
/// normal teardown or panic unwind.
pub struct ImeGuard<B: ImeBackend> {
    backend: B,
    suspended: bool,
}

impl<B: ImeBackend> ImeGuard<B> {
    pub fn new(backend: B) -> Self {
        Self {
            backend,
            suspended: false,
        }
    }

    #[cfg(test)]
    pub fn is_suspended(&self) -> bool {
        self.suspended
    }

    pub fn backend_mut(&mut self) -> &mut B {
        &mut self.backend
    }

    /// Transitions IME state to `want_suspended` idempotently.
    pub fn sync(&mut self, want_suspended: bool) {
        if want_suspended == self.suspended {
            return;
        }
        if want_suspended {
            self.suspended = self.backend.suspend();
        } else {
            self.backend.restore();
            self.suspended = false;
        }
    }

    /// Restores IME immediately if currently suspended.
    pub fn restore(&mut self) {
        if self.suspended {
            self.backend.restore();
            self.suspended = false;
        }
    }
}

impl<B: ImeBackend> Drop for ImeGuard<B> {
    fn drop(&mut self) {
        self.restore();
    }
}

/// Production backend wrapping Win32 `ImmAssociateContextEx` (no-op on non-Windows).
#[derive(Default)]
pub struct Win32ImeBackend {
    #[cfg(windows)]
    hwnd: isize,
}

impl Win32ImeBackend {
    /// Binds this backend to `window`'s native Win32 HWND (no-op on non-Windows or null window).
    pub fn bind_window(&mut self, window: *mut SDL_Window) {
        #[cfg(windows)]
        {
            if window.is_null() {
                return;
            }
            // SAFETY: `window` is a live main-thread SDL_Window; pointer property returns HWND or null.
            let hwnd = unsafe {
                SDL_GetPointerProperty(
                    SDL_GetWindowProperties(window),
                    SDL_PROP_WINDOW_WIN32_HWND_POINTER,
                    std::ptr::null_mut(),
                )
            } as isize;
            if hwnd != 0 {
                self.hwnd = hwnd;
            }
        }
        #[cfg(not(windows))]
        let _ = window;
    }
}

impl ImeBackend for Win32ImeBackend {
    fn suspend(&mut self) -> bool {
        #[cfg(windows)]
        {
            if self.hwnd == 0 {
                return false;
            }
            use windows::Win32::Foundation::HWND;
            use windows::Win32::UI::Input::Ime::{HIMC, ImmAssociateContextEx};
            // SAFETY: `self.hwnd` is the main SDL window handle; passing null HIMC with flags=0
            // disassociates IME from this window without allocating or leaking an HIMC.
            unsafe {
                ImmAssociateContextEx(HWND(self.hwnd as *mut _), HIMC::default(), 0).as_bool()
            }
        }
        #[cfg(not(windows))]
        {
            false
        }
    }

    fn restore(&mut self) {
        #[cfg(windows)]
        {
            if self.hwnd == 0 {
                return;
            }
            use windows::Win32::Foundation::HWND;
            use windows::Win32::UI::Input::Ime::{HIMC, IACE_DEFAULT, ImmAssociateContextEx};
            // SAFETY: `self.hwnd` is the main SDL window handle; `IACE_DEFAULT` restores the
            // system default IME context association cleanly.
            let hwnd = HWND(self.hwnd as *mut _);
            unsafe {
                let _ = ImmAssociateContextEx(hwnd, HIMC::default(), IACE_DEFAULT);
            }
        }
    }
}

/// Concrete stream-owned RAII IME guard.
pub type StreamImeGuard = ImeGuard<Win32ImeBackend>;

impl Default for StreamImeGuard {
    fn default() -> Self {
        Self::new(Win32ImeBackend::default())
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::sync::{
        Arc,
        atomic::{AtomicUsize, Ordering},
    };

    #[derive(Clone, Default)]
    struct MockCounts {
        suspends: Arc<AtomicUsize>,
        restores: Arc<AtomicUsize>,
    }

    struct MockIme {
        counts: MockCounts,
        allow_suspend: bool,
    }

    impl ImeBackend for MockIme {
        fn suspend(&mut self) -> bool {
            self.counts.suspends.fetch_add(1, Ordering::SeqCst);
            self.allow_suspend
        }

        fn restore(&mut self) {
            self.counts.restores.fetch_add(1, Ordering::SeqCst);
        }
    }

    #[test]
    fn state_predicate_suspends_only_when_stream_captures_keyboard() {
        assert!(should_suspend_ime(true, true, false, false, false));
        assert!(
            !should_suspend_ime(false, true, false, false, false),
            "uncaptured"
        );
        assert!(
            !should_suspend_ime(true, false, false, false, false),
            "unfocused"
        );
        assert!(
            !should_suspend_ime(true, true, true, false, false),
            "Control Center open"
        );
        assert!(
            !should_suspend_ime(true, true, false, true, false),
            "host text field OSK active"
        );
        assert!(
            !should_suspend_ime(true, true, false, false, true),
            "mic-only session"
        );
    }

    #[test]
    fn guard_transitions_are_idempotent_and_restore_on_drop() {
        let counts = MockCounts::default();
        {
            let mut guard = ImeGuard::new(MockIme {
                counts: counts.clone(),
                allow_suspend: true,
            });
            assert!(!guard.is_suspended());
            // Restoring when not suspended is a no-op.
            guard.sync(false);
            assert_eq!(counts.restores.load(Ordering::SeqCst), 0);

            // Repeated sync(true) calls suspend exactly once.
            guard.sync(true);
            guard.sync(true);
            assert!(guard.is_suspended());
            assert_eq!(counts.suspends.load(Ordering::SeqCst), 1);

            // Opening menu / losing focus restores once.
            guard.sync(false);
            guard.sync(false);
            assert!(!guard.is_suspended());
            assert_eq!(counts.restores.load(Ordering::SeqCst), 1);

            // Re-suspend before drop to verify Drop restores automatically.
            guard.sync(true);
            assert_eq!(counts.suspends.load(Ordering::SeqCst), 2);
        }
        assert_eq!(counts.restores.load(Ordering::SeqCst), 2);
    }

    #[test]
    fn guard_restores_on_panic_unwind() {
        let counts = MockCounts::default();
        let counts_inner = counts.clone();
        let res = std::panic::catch_unwind(std::panic::AssertUnwindSafe(move || {
            let mut guard = ImeGuard::new(MockIme {
                counts: counts_inner,
                allow_suspend: true,
            });
            guard.sync(true);
            assert!(guard.is_suspended());
            panic!("simulated stream panic");
        }));
        assert!(res.is_err());
        assert_eq!(counts.suspends.load(Ordering::SeqCst), 1);
        assert_eq!(counts.restores.load(Ordering::SeqCst), 1);
    }

    #[test]
    fn failed_suspend_does_not_mark_suspended_or_call_restore_on_drop() {
        let counts = MockCounts::default();
        {
            let mut guard = ImeGuard::new(MockIme {
                counts: counts.clone(),
                allow_suspend: false,
            });
            guard.sync(true);
            assert!(!guard.is_suspended());
        }
        assert_eq!(counts.suspends.load(Ordering::SeqCst), 1);
        assert_eq!(counts.restores.load(Ordering::SeqCst), 0);
    }
}
