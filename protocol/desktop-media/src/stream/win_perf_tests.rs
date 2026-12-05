//! Cross-platform unit tests for Windows DXGI waitable-swapchain latency control.

use crate::stream::win_directflip::{
    MAX_CONSECUTIVE_TIMEOUTS, TARGET_MAX_FRAME_LATENCY, WaitOutcome, WaitableLatencyState,
    directflip_wanted,
};

#[test]
fn waitable_handle_recovers_from_transient_timeouts_and_disables_after_persistent_stall() {
    assert!(
        directflip_wanted(None) && directflip_wanted(Some("1")) && !directflip_wanted(Some("0"))
    );

    let mut state = WaitableLatencyState::new(true);
    assert!(state.active());
    assert_eq!(state.max_latency(), TARGET_MAX_FRAME_LATENCY);
    assert_eq!(TARGET_MAX_FRAME_LATENCY, 1);

    // Transient timeouts recover on next signal without disabling waitable waits.
    assert!(!state.record(WaitOutcome::TimedOut));
    assert!(state.active());
    assert!(state.record(WaitOutcome::Signaled));
    assert!(state.active());

    // Consecutive timeouts past MAX_CONSECUTIVE_TIMEOUTS disable cleanly without deadlocking.
    for _ in 0..MAX_CONSECUTIVE_TIMEOUTS {
        state.record(WaitOutcome::TimedOut);
    }
    assert!(!state.active());
    // Display/swapchain reset re-arms cleanly.
    state.reset(true);
    assert!(state.active());
    assert!(!state.record(WaitOutcome::Failed));
    assert!(!state.active());

    // Explicit latency honors NIGHTJAR_D3D11_MAX_LATENCY (default 1, custom 1..=16, 0 opts out).
    let custom = WaitableLatencyState::with_max_latency(true, 3);
    assert!(custom.active());
    assert_eq!(custom.max_latency(), 3);
    assert_eq!(crate::sdl::parse_d3d11_max_latency(Some("0")), 0);
    assert_eq!(crate::sdl::parse_d3d11_max_latency(Some("3")), 3);
    #[cfg(windows)]
    {
        assert_eq!(
            crate::stream::direct::win_perf_mode_label(true),
            "d3d11-copy + directflip-waitable"
        );
        assert_eq!(
            crate::stream::direct::win_perf_mode_label(false),
            "d3d11-copy + default-dxgi"
        );
    }
}
