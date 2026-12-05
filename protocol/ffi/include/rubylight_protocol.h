// C interface of rubylight-protocol (protocol/ffi/src/lib.rs) for the Android PyroWave
// Vulkan renderer. Built as a static library by protocol/build-android.sh.
#pragma once
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

// Receives one decoder packet; return false to stop and fail the frame.
typedef bool (*RpPushPacket)(void *user, const uint8_t *data, size_t length);

typedef struct RpPyroWaveRecords RpPyroWaveRecords;

// Record reassembly for a stream of the negotiated geometry; a zero width or height means none
// was negotiated.
RpPyroWaveRecords *rp_pyrowave_records_new(uint32_t width, uint32_t height, bool chroma444);
void rp_pyrowave_records_free(RpPyroWaveRecords *records);
// Feeds one record-framed frame to push, sequence header first; records the frame lost are
// replayed from earlier frames of the same format.
bool rp_pyrowave_records_push_frame(RpPyroWaveRecords *records, const uint8_t *data, size_t length,
                                    RpPushPacket push, void *user);
// Share of the last frame's records that were lost, 0-100 (100 after a rejected frame).
float rp_pyrowave_records_loss_percent(const RpPyroWaveRecords *records);

// Validates an ordinary (pre-record) container and feeds its packets to push.
bool rp_pyrowave_push_container(const uint8_t *data, size_t length, RpPushPacket push, void *user);

// Early record push (core/src/pyrowave/early.rs): the records of a frame go to the decoder while
// its packets arrive, and the frame then pushes only the rest.
typedef struct RpPyroWaveEarly RpPyroWaveEarly;

#define RP_PYROWAVE_EARLY_WHOLE 0     // no packet came early: push the frame whole
#define RP_PYROWAVE_EARLY_FALLBACK 1  // the early packets were not the frame: clear, push it whole
#define RP_PYROWAVE_EARLY_DONE 2      // the frame is complete in the decoder

RpPyroWaveEarly *rp_pyrowave_early_new(void);
void rp_pyrowave_early_free(RpPyroWaveEarly *early);
// Packets of the frame in progress as [length][flags][payload] each; first starts a frame, after
// the caller cleared its decoder. The records they complete go to push.
void rp_pyrowave_early_chunks(RpPyroWaveEarly *early, RpPyroWaveRecords *records, const uint8_t *data, size_t length,
                              bool first, RpPushPacket push, void *user);
// Ends the frame whose container is data (length bytes); one of RP_PYROWAVE_EARLY_*. With DONE the
// header and the records not pushed yet went to push.
int rp_pyrowave_early_finish(RpPyroWaveEarly *early, RpPyroWaveRecords *records, const uint8_t *data, size_t length,
                             RpPushPacket push, void *user);
// Frames finished early and frames that fell back to the whole push, since creation.
void rp_pyrowave_early_stats(const RpPyroWaveEarly *early, uint64_t *done, uint64_t *fallback);

// Timestamp presentation for VRR displays (core/src/present_clock.rs): each frame is shown at
// its host present time plus a delay that covers recent jitter, so the screen keeps the game's
// frame times. All times are client microseconds on one monotonic clock.
typedef struct RpPresentSettings {
    uint32_t window;         // frames whose lateness sets the delay, up to 512
    uint8_t percentile;      // share of frames that should be ready in time, percent
    int64_t margin_us;       // added for the present call itself
    int64_t decay_us;        // how fast the delay may fall per frame
    int64_t max_hold_us;     // longest a ready frame is held
    int64_t min_interval_us; // the display's shortest refresh interval
    int64_t max_spread_us;   // most a frame is held past the typical one; 0: max_hold_us
} RpPresentSettings;

typedef struct RpPresentSchedule {
    uint64_t present_us; // present at this time; the ready time when late
    int64_t hold_us;     // present_us minus the ready time
    int64_t latency_us;  // host present to this present, -1 without clock sync
    bool late;
} RpPresentSchedule;

typedef struct RpPresentClock RpPresentClock;

// Adaptive refresh rate settings: a frame much later than the typical one is shown when ready.
void rp_present_settings_adaptive(RpPresentSettings *out);
RpPresentClock *rp_present_clock_new(const RpPresentSettings *settings);
void rp_present_clock_free(RpPresentClock *clock);
RpPresentSchedule rp_present_clock_schedule(RpPresentClock *clock, uint32_t rtp, uint64_t ready_us);
void rp_present_clock_reset(RpPresentClock *clock);

#ifdef __cplusplus
}  // extern "C"

#include <memory>

// Calls a C++ callable through RpPushPacket.
template <typename Push>
inline bool rpPushThunk(void *user, const uint8_t *data, size_t length) {
    return (*static_cast<Push *>(user))(data, length);
}

// Owns RpPyroWaveRecords with the interface the renderer used before (frame.h's PyroWaveRecords).
class PyroWaveRecords {
public:
    PyroWaveRecords() : PyroWaveRecords(0, 0, false) {}
    PyroWaveRecords(uint32_t width, uint32_t height, bool chroma444)
        : state(rp_pyrowave_records_new(width, height, chroma444)) {}

    template <typename Push>
    bool pushFrame(const uint8_t *data, size_t length, Push push) {
        const bool ok = state && rp_pyrowave_records_push_frame(state.get(), data, length, &rpPushThunk<Push>, &push);
        lossPercent = state ? rp_pyrowave_records_loss_percent(state.get()) : 100;
        return ok;
    }

    // Early push: packets of the frame in progress ([length][flags][payload] each), whose records
    // go to push now. first starts a frame; clear the decoder before.
    template <typename Push>
    void chunks(const uint8_t *data, size_t length, bool first, Push push) {
        if (state && early) rp_pyrowave_early_chunks(early.get(), state.get(), data, length, first, &rpPushThunk<Push>, &push);
    }

    // Ends the frame of the chunks; RP_PYROWAVE_EARLY_DONE when it is complete in the decoder,
    // otherwise push it with pushFrame (after a clear for FALLBACK).
    template <typename Push>
    int finishEarly(const uint8_t *data, size_t length, Push push) {
        if (!state || !early) return RP_PYROWAVE_EARLY_WHOLE;
        const int result = rp_pyrowave_early_finish(early.get(), state.get(), data, length, &rpPushThunk<Push>, &push);
        if (result == RP_PYROWAVE_EARLY_DONE) lossPercent = rp_pyrowave_records_loss_percent(state.get());
        return result;
    }

    // The decoder's side of early push. A frame's first chunk clears the decoder before its records
    // go in, so a frame replaced before its submit leaves nothing behind.
    template <typename Clear, typename Push>
    void pushChunks(const uint8_t *data, size_t length, bool first, Clear clear, Push push) {
        if (first) clear();
        chunks(data, length, first, push);
    }

    // Then the frame: complete early (DONE) it goes as it is; otherwise the decoder is cleared and
    // whole() pushes the frame, with a second clear when that fails. Returns the
    // RP_PYROWAVE_EARLY_* result; pushed is false when the frame is not in the decoder.
    template <typename Clear, typename Whole, typename Push>
    int submitFrame(const uint8_t *data, size_t length, Clear clear, Whole whole, Push push, bool &pushed) {
        const int result = finishEarly(data, length, push);
        pushed = true;
        if (result != RP_PYROWAVE_EARLY_DONE) {
            clear();
            if (!whole()) {
                clear();
                pushed = false;
            }
        }
        return result;
    }

    void earlyStats(uint64_t &done, uint64_t &fallback) const {
        done = fallback = 0;
        if (early) rp_pyrowave_early_stats(early.get(), &done, &fallback);
    }

    float lossPercent = 0;

private:
    struct Free {
        void operator()(RpPyroWaveRecords *records) const { rp_pyrowave_records_free(records); }
        void operator()(RpPyroWaveEarly *early) const { rp_pyrowave_early_free(early); }
    };
    std::unique_ptr<RpPyroWaveRecords, Free> state;
    std::unique_ptr<RpPyroWaveEarly, Free> early {rp_pyrowave_early_new()};
};

template <typename Push>
bool pushPyroWaveFrame(const uint8_t *data, size_t length, Push push) {
    return rp_pyrowave_push_container(data, length, &rpPushThunk<Push>, &push);
}
#endif
