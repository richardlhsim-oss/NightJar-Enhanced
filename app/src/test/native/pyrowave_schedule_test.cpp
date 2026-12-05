#include <array>
#include <cassert>
#include "../../main/jni/pyrowave-renderer/schedule.h"

static void limitsOutstandingGpuWork() {
    PyroWaveSchedule schedule;
    auto drawFinished = [](int) { return true; };
    const int first = schedule.reserve(drawFinished);
    const int second = schedule.reserve(drawFinished);
    assert(first >= 0 && second >= 0 && first != second);
    assert(schedule.inFlight() == 2);

    // Removing a submitted frame from the waiter's queue must not free its planes:
    // it remains in flight until the GPU completes, even while the waiter owns it.
    assert(schedule.isDecoding(first));
    assert(schedule.reserve(drawFinished) == -1);
    assert(schedule.complete(first) == -1);
    assert(schedule.inFlight() == 1);
    const int third = schedule.reserve(drawFinished);
    assert(third >= 0 && third != first && third != second);
    assert(schedule.complete(second) == first);
    assert(!schedule.isDecoding(second));
    assert(schedule.ready() == second);
    assert(schedule.complete(third) == second);
    assert(schedule.ready() == third && schedule.inFlight() == 0);
}

static void replacesOnlyCompletedFrames() {
    PyroWaveSchedule schedule;
    auto drawFinished = [](int) { return true; };
    const int first = schedule.reserve(drawFinished);
    const int second = schedule.reserve(drawFinished);
    assert(schedule.beginPresent() == -1);
    assert(schedule.complete(first) == -1);
    assert(schedule.beginPresent() == first);
    assert(schedule.ready() == -1 && schedule.drawing() == first);
    assert(schedule.replaceDrawingWithReady() == -1);
    assert(schedule.isDecoding(second));

    const int third = schedule.reserve(drawFinished);
    assert(third >= 0 && third != first && third != second);
    assert(schedule.complete(second) == -1);
    // Neither pending decodes nor the newer completed frame can overwrite the
    // frame the presenter owns while it waits for a swapchain image.
    assert(schedule.drawing() == first);
    const int fourth = schedule.reserve(drawFinished);
    assert(fourth >= 0 && fourth != first && fourth != second && fourth != third);
    assert(schedule.reserve(drawFinished) == -1);
    assert(schedule.drawing() == first);
    assert(schedule.replaceDrawingWithReady() == first);
    assert(schedule.drawing() == second && schedule.ready() == -1);
    assert(schedule.complete(third) == -1);
    assert(schedule.replaceDrawingWithReady() == second);
    assert(schedule.drawing() == third && schedule.ready() == -1);
    assert(schedule.complete(fourth) == -1);
    assert(schedule.replaceDrawingWithReady() == third);
    assert(schedule.drawing() == fourth && schedule.ready() == -1);
    schedule.finishPresent();
    assert(schedule.drawing() == -1);
}

static void waitsForDrawFenceBeforeReuse() {
    PyroWaveSchedule schedule;
    std::array<bool, PyroWaveSchedule::SLOT_COUNT> fences;
    fences.fill(true);
    auto drawFinished = [&](int index) { return fences[index]; };
    const int first = schedule.reserve(drawFinished);
    assert(schedule.complete(first) == -1);
    assert(schedule.beginPresent() == first);
    fences[first] = false;
    schedule.finishPresent();

    const int second = schedule.reserve(drawFinished);
    const int third = schedule.reserve(drawFinished);
    assert(second >= 0 && third >= 0 && second != first && third != first);
    assert(schedule.complete(second) == -1);
    assert(schedule.beginPresent() == second);
    assert(schedule.complete(third) == -1);
    // Keep all remaining free slots blocked on their draw fences to isolate `first`.
    for (int i = 0; i < PyroWaveSchedule::SLOT_COUNT; ++i) {
        if (i != second && i != third) fences[i] = false;
    }
    assert(schedule.inFlight() == 0);
    assert(schedule.reserve(drawFinished) == -1);
    fences[first] = true;
    assert(schedule.reserve(drawFinished) == first);
}

static void warmupAndUnsubmittedFailureDoNotBecomeVisible() {
    PyroWaveSchedule schedule;
    auto drawFinished = [](int) { return true; };
    const int warmup = schedule.reserve(drawFinished);
    assert(schedule.complete(warmup, false) == -1);
    assert(schedule.inFlight() == 0 && schedule.ready() == -1);
    assert(schedule.beginPresent() == -1);
    const int unsubmitted = schedule.reserve(drawFinished);
    schedule.cancel(unsubmitted);
    assert(!schedule.isDecoding(unsubmitted));
    assert(schedule.inFlight() == 0 && schedule.ready() == -1);
    assert(schedule.reserve([](int) { return false; }) == -1);
    assert(schedule.inFlight() == 0);
}

static void holdsTheShownPictureForRedrawsUntilANewerOneIsReady() {
    PyroWaveSchedule schedule;
    auto drawFinished = [](int) { return true; };
    assert(schedule.held() == -1 && schedule.beginRedraw() == -1);

    const int first = schedule.reserve(drawFinished);
    assert(schedule.complete(first) == -1);
    assert(schedule.beginPresent() == first);
    // Nothing is redrawn while a picture is being drawn
    assert(schedule.beginRedraw() == -1);
    schedule.finishPresent();
    schedule.hold(first);
    assert(schedule.held() == first);

    // Between pictures the held one is drawn again and decodes keep MAX_IN_FLIGHT around it
    assert(schedule.beginRedraw() == first);
    assert(schedule.drawing() == first && schedule.beginRedraw() == -1);
    const int second = schedule.reserve(drawFinished);
    const int third = schedule.reserve(drawFinished);
    assert(second >= 0 && third >= 0 && second != first && third != first);
    schedule.finishPresent();
    assert(schedule.held() == first && schedule.beginRedraw() == first);
    schedule.finishPresent();

    // A newer picture ready: no redraw, and the held slot is free for a decode once other slots are busy
    assert(schedule.complete(second) == -1);
    assert(schedule.beginRedraw() == -1);
    auto onlyFirstFenceReady = [&](int index) { return index == first; };
    assert(schedule.reserve(onlyFirstFenceReady) == first);
    assert(schedule.held() == -1);
    assert(schedule.beginPresent() == second);
    schedule.finishPresent();
    schedule.hold(second);

    // Presenting a newer picture lets the held one go
    assert(schedule.complete(third) == -1);
    assert(schedule.beginPresent() == third);
    assert(schedule.held() == -1);
    schedule.finishPresent();
    assert(schedule.beginRedraw() == -1);
}

static void protectsTheHeldPictureOnlyBetweenPictures() {
    PyroWaveSchedule schedule;
    std::array<bool, PyroWaveSchedule::SLOT_COUNT> fences;
    fences.fill(true);
    auto drawFinished = [&](int index) { return fences[index]; };
    const int first = schedule.reserve(drawFinished);
    assert(schedule.complete(first) == -1);
    assert(schedule.beginPresent() == first);
    schedule.finishPresent();
    schedule.hold(first);

    // Leave only one other slot (`other`) available alongside `first` and `second`.
    const int second = schedule.reserve(drawFinished);
    int other = -1;
    for (int i = 0; i < PyroWaveSchedule::SLOT_COUNT; ++i) {
        if (i == first || i == second) continue;
        if (other < 0) other = i;
        else fences[i] = false;
    }
    assert(other >= 0);
    fences[other] = false;
    assert(schedule.reserve(drawFinished) == -1);
    assert(schedule.held() == first);
    fences[other] = true;
    const int third = schedule.reserve(drawFinished);
    assert(third == other);

    // Once a newer picture is ready, the held one is free for a decode
    assert(schedule.complete(second) == -1);
    assert(schedule.reserve(drawFinished) == first);
    assert(schedule.held() == -1);
    assert(schedule.complete(third) == second);
    assert(schedule.complete(first) == third);
    assert(schedule.ready() == first);

    // A slot that is ready is never held
    PyroWaveSchedule fresh;
    const int ready = fresh.reserve(drawFinished);
    assert(fresh.complete(ready) == -1);
    fresh.hold(ready);
    assert(fresh.held() == -1);
}

static void pacedFifoKeepsIntermediateFramesAndDropsOldestOnlyOnOverflow() {
    PyroWaveSchedule schedule;
    schedule.setFifoReady(true);
    assert(schedule.fifoReady());
    auto drawFinished = [](int) { return true; };

    // Frame N enters presentation and is held for a paced vsync wait.
    const int n0 = schedule.reserve(drawFinished);
    assert(schedule.complete(n0) == -1);
    assert(schedule.beginPresent() == n0);
    assert(schedule.ready() == -1 && schedule.readyCount() == 0);

    // While N is held, N+1, N+2, and N+3 complete without discarding any intermediate frame.
    const int n1 = schedule.reserve(drawFinished);
    const int n2 = schedule.reserve(drawFinished);
    assert(n1 >= 0 && n2 >= 0);
    assert(schedule.complete(n1) == -1);
    assert(schedule.ready() == n1 && schedule.readyCount() == 1);

    const int n3 = schedule.reserve(drawFinished);
    assert(n3 >= 0);
    assert(schedule.complete(n2) == -1);
    assert(schedule.ready() == n1 && schedule.readyCount() == 2);

    const int n4 = schedule.reserve(drawFinished);
    assert(n4 >= 0);
    assert(schedule.complete(n3) == -1);
    assert(schedule.ready() == n1 && schedule.readyCount() == 3);

    // All 5 slots are now occupied (1 drawing, 3 queued in FIFO, 1 decoding).
    assert(schedule.reserve(drawFinished) == -1);

    // A 4th completed frame while N is still held overflows the 3-slot FIFO and drops oldest (N+1).
    assert(schedule.complete(n4) == n1);
    assert(schedule.ready() == n2 && schedule.readyCount() == 3);

    // Holding a queued slot is refused, and redraws stay blocked while any frame is queued.
    schedule.hold(n3);
    assert(schedule.held() == -1);
    assert(schedule.beginRedraw() == -1);

    // Finishing N presents N+2, N+3, N+4 strictly in FIFO order.
    schedule.finishPresent();
    assert(schedule.beginPresent() == n2);
    assert(schedule.ready() == n3 && schedule.readyCount() == 2);
    schedule.finishPresent();
    assert(schedule.beginPresent() == n3);
    assert(schedule.ready() == n4 && schedule.readyCount() == 1);
    schedule.finishPresent();
    assert(schedule.beginPresent() == n4);
    assert(schedule.ready() == -1 && schedule.readyCount() == 0);
    schedule.finishPresent();
    assert(schedule.beginPresent() == -1);
}

static void pacedFifoReplaceDrawingDrainsQueuedFramesInOrder() {
    PyroWaveSchedule schedule(true);
    auto drawFinished = [](int) { return true; };

    const int s0 = schedule.reserve(drawFinished);
    const int s1 = schedule.reserve(drawFinished);
    assert(schedule.complete(s0) == -1);
    assert(schedule.beginPresent() == s0);
    const int s2 = schedule.reserve(drawFinished);
    assert(schedule.complete(s1) == -1);
    assert(schedule.complete(s2) == -1);
    assert(schedule.readyCount() == 2);

    // Unpaced fallback loop drains through the FIFO to the newest completed frame.
    assert(schedule.replaceDrawingWithReady() == s0);
    assert(schedule.drawing() == s1);
    assert(schedule.replaceDrawingWithReady() == s1);
    assert(schedule.drawing() == s2);
    assert(schedule.replaceDrawingWithReady() == -1);
    assert(schedule.readyCount() == 0);
    schedule.finishPresent();
}

int main() {
    holdsTheShownPictureForRedrawsUntilANewerOneIsReady();
    protectsTheHeldPictureOnlyBetweenPictures();
    limitsOutstandingGpuWork();
    replacesOnlyCompletedFrames();
    waitsForDrawFenceBeforeReuse();
    warmupAndUnsubmittedFailureDoNotBecomeVisible();
    pacedFifoKeepsIntermediateFramesAndDropsOldestOnlyOnOverflow();
    pacedFifoReplaceDrawingDrainsQueuedFramesInOrder();
}
