package com.limelight.ui;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.os.Looper;
import android.view.MotionEvent;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.Shadows;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

@RunWith(RobolectricTestRunner.class)
public class DesktopGesturesTest {
    private final List<String> log = new ArrayList<>();
    private DesktopGestures gestures;
    private long time;
    private float scrolled;

    @Before
    public void setUp() {
        Context context = RuntimeEnvironment.getApplication();
        gestures = new DesktopGestures(context, new StreamView(context), () -> { }, () -> log.add("right"));
        gestures.viewport().resize(800, 400);
        gestures.setPointer(new DesktopGestures.Pointer() {
            @Override public void moveTo(float x, float y) { log.add("move " + Math.round(x) + "," + Math.round(y)); }
            @Override public void button(boolean down) { log.add(down ? "down" : "up"); }
            @Override public void click() { log.add("click"); }
            @Override public void scroll(float v, float h) { log.add("scroll"); scrolled += v; }
        });
    }

    private void touch(int action, float... xy) {
        int count = xy.length / 2;
        MotionEvent.PointerProperties[] properties = new MotionEvent.PointerProperties[count];
        MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[count];
        for (int i = 0; i < count; i++) {
            properties[i] = new MotionEvent.PointerProperties();
            properties[i].id = i;
            properties[i].toolType = MotionEvent.TOOL_TYPE_FINGER;
            coords[i] = new MotionEvent.PointerCoords();
            coords[i].x = xy[i * 2];
            coords[i].y = xy[i * 2 + 1];
            coords[i].pressure = 1;
            coords[i].size = 1;
        }
        MotionEvent event = MotionEvent.obtain(0, time, action, count, properties, coords, 0, 0, 1, 1, 0, 0, 0, 0);
        gestures.onTouch(event, true, true);
        event.recycle();
    }

    private void tap(float x, float y) {
        touch(MotionEvent.ACTION_DOWN, x, y);
        touch(MotionEvent.ACTION_UP, x, y);
    }

    private void idle(long ms) {
        time += ms;
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms));
    }

    private int pointerDown() {
        return MotionEvent.ACTION_POINTER_DOWN | (1 << MotionEvent.ACTION_POINTER_INDEX_SHIFT);
    }

    @Test
    public void theBandAboveAndroidsSwipeStripReachesTheRowsUnderIt() {
        // A 20 px strip over a picture that runs to the screen's bottom at 400: the 20 px above it cover 40.
        assertEquals(350, DesktopGestures.reach(350, 380, 400), 0);
        assertEquals(360, DesktopGestures.reach(360, 380, 400), 0);
        assertEquals(380, DesktopGestures.reach(370, 380, 400), 0);
        assertEquals(400, DesktopGestures.reach(380, 380, 400), 0);
        assertEquals(400, DesktopGestures.reach(395, 380, 400), 0);
        // A picture ending 10 px into the strip needs a band of 10; one ending above the strip needs none.
        assertEquals(380, DesktopGestures.reach(375, 380, 390), 0);
        assertEquals(375, DesktopGestures.reach(375, 380, 370), 0);
    }

    @Test
    public void zoomedTapClicksThePixelUnderTheFingerAtOnce() {
        gestures.setEnabled(true);
        gestures.viewport().zoom(2, 400, 200);
        tap(500, 250);
        assertEquals(List.of("move 450,225", "click"), log);
    }

    @Test
    public void oneFingerPansWithoutTouchingTheHost() {
        gestures.setEnabled(true);
        gestures.viewport().zoom(2, 400, 200);
        float before = gestures.viewport().x();
        touch(MotionEvent.ACTION_DOWN, 400, 200);
        touch(MotionEvent.ACTION_MOVE, 450, 200);
        touch(MotionEvent.ACTION_MOVE, 500, 200);
        touch(MotionEvent.ACTION_UP, 500, 200);
        idle(1000);
        assertEquals("four times the finger's travel past the slop", before + 200, gestures.viewport().x(), .01f);
        assertTrue(log.isEmpty());
    }

    @Test
    public void aSecondTapClicksTheFirstOnesPixelAtOnceSoTheHostSeesADoubleClick() {
        gestures.setEnabled(true);
        tap(100, 100);
        idle(100);
        tap(110, 105);
        assertEquals(List.of("move 100,100", "click", "move 100,100", "click"), log);
        idle(1000);
        assertEquals("nothing follows", 4, log.size());
    }

    @Test
    public void aSecondTapAfterTheHostsDoubleClickTimeClicksWhereItLands() {
        gestures.setEnabled(true);
        tap(100, 100);
        idle(600);
        tap(110, 105);
        assertEquals(List.of("move 100,100", "click", "move 110,105", "click"), log);
    }

    @Test
    public void doubleTapThenMoveDragsOnceTheHostCannotTakeItForADoubleClick() {
        gestures.setEnabled(true);
        tap(100, 100);
        idle(100);
        touch(MotionEvent.ACTION_DOWN, 100, 100);
        touch(MotionEvent.ACTION_MOVE, 200, 100);
        idle(400);
        assertEquals("no press within 0.55 s of the click", List.of("move 100,100", "click"), log);
        idle(100);
        assertEquals(List.of("move 100,100", "click", "move 100,100", "down", "move 200,100"), log);
        touch(MotionEvent.ACTION_MOVE, 250, 100);
        touch(MotionEvent.ACTION_UP, 250, 100);
        assertEquals(List.of("move 100,100", "click", "move 100,100", "down", "move 200,100", "move 250,100", "up"), log);
    }

    @Test
    public void aQuickDoubleTapDragLiftedBeforeItsPressStillDrags() {
        gestures.setEnabled(true);
        tap(100, 100);
        idle(100);
        touch(MotionEvent.ACTION_DOWN, 100, 100);
        touch(MotionEvent.ACTION_MOVE, 200, 100);
        touch(MotionEvent.ACTION_UP, 200, 100);
        idle(1000);
        assertEquals(List.of("move 100,100", "click", "move 100,100", "down", "move 200,100", "up"), log);
    }

    @Test
    public void aTapRightAfterARightClickIsAClickOfItsOwn() {
        gestures.setEnabled(true);
        touch(MotionEvent.ACTION_DOWN, 100, 100);
        idle(700);
        touch(MotionEvent.ACTION_UP, 100, 100);
        idle(100);
        tap(110, 105);
        assertEquals(List.of("move 100,100", "right", "move 110,105", "click"), log);
    }

    @Test
    public void widthChangeZoomsAndNothingElseDoes() {
        gestures.setEnabled(true);
        touch(MotionEvent.ACTION_DOWN, 300, 200);
        touch(pointerDown(), 300, 200, 500, 200);
        touch(MotionEvent.ACTION_MOVE, 250, 200, 550, 200);
        touch(MotionEvent.ACTION_MOVE, 200, 200, 600, 200);
        assertEquals(400f / 300f, gestures.viewport().scale(), .01f);
        assertTrue(log.isEmpty());
    }

    @Test
    public void parallelFingersMoveTheCursorBetweenThemThenScroll() {
        gestures.setEnabled(true);
        touch(MotionEvent.ACTION_DOWN, 300, 100);
        touch(pointerDown(), 300, 100, 500, 100);
        touch(MotionEvent.ACTION_MOVE, 300, 150, 500, 150);
        touch(MotionEvent.ACTION_MOVE, 300, 200, 500, 200);
        assertEquals(List.of("move 400,150", "scroll"), log);
        assertEquals(1, gestures.viewport().scale(), 0);
    }

    @Test
    public void theScrollSpeedSettingMultipliesTwoFingerScrolling() {
        float[] amounts = new float[2];
        for (int i = 0; i < 2; i++) {
            gestures.setScrollScale(i == 0 ? 1 : 4);
            scrolled = 0;
            touch(MotionEvent.ACTION_DOWN, 300, 100);
            touch(pointerDown(), 300, 100, 500, 100);
            touch(MotionEvent.ACTION_MOVE, 300, 150, 500, 150);
            touch(MotionEvent.ACTION_MOVE, 300, 200, 500, 200);
            touch(MotionEvent.ACTION_MOVE, 300, 250, 500, 250);
            touch(MotionEvent.ACTION_UP, 300, 250);
            gestures.cancelTouch();
            amounts[i] = scrolled;
        }
        assertTrue("it scrolled", amounts[0] != 0);
        assertEquals("400% scrolls four times as far", amounts[0] * 4, amounts[1], .01f);
    }

    @Test
    public void aPointerRestingAtTheEdgeKeepsPanningAndTheHostCursorFollows() {
        gestures.setEnabled(true);
        gestures.viewport().zoom(2, 400, 200);
        float x = gestures.viewport().x();
        int[] moved = {0};
        gestures.pointerAt(0, 200, 40, () -> moved[0]++);
        idle(200);
        assertTrue("the view moved right to show more on the left", gestures.viewport().x() > x);
        assertTrue(moved[0] > 1);
        int frames = moved[0];
        gestures.pointerAt(400, 200, 40, () -> moved[0]++);
        idle(200);
        assertEquals("away from the edge it stops", frames, moved[0]);
    }

    @Test
    public void lockedToTheScreenAPointerAtEachEdgeStillPans() {
        gestures.setEnabled(true);
        gestures.viewport().zoom(2, 400, 200);
        gestures.viewport().lockToScreen(true, 0, 0, 800, 400);
        float[][] edges = {{0, 200}, {799, 200}, {400, 0}, {400, 399}};
        for (float[] at : edges) {
            float x = gestures.viewport().x(), y = gestures.viewport().y();
            gestures.pointerAt(at[0], at[1], 40, () -> { });
            idle(200);
            assertTrue("pans at " + at[0] + "," + at[1], gestures.viewport().x() != x || gestures.viewport().y() != y);
            gestures.pointerAt(400, 200, 40, () -> { });
            idle(50);
        }
    }

    @Test
    public void withZoomOffPressAndMoveDragsAtOnce() {
        gestures.setEnabled(false);
        touch(MotionEvent.ACTION_DOWN, 100, 100);
        touch(MotionEvent.ACTION_MOVE, 200, 100);
        touch(MotionEvent.ACTION_UP, 200, 100);
        assertEquals(List.of("move 100,100", "down", "move 200,100", "up"), log);
    }

    @Test
    public void withZoomOffTapClicksAtOnceAndPinchScrollsNothing() {
        gestures.setEnabled(false);
        tap(100, 100);
        assertEquals(List.of("move 100,100", "click"), log);
        touch(MotionEvent.ACTION_DOWN, 300, 200);
        touch(pointerDown(), 300, 200, 500, 200);
        touch(MotionEvent.ACTION_MOVE, 200, 200, 600, 200);
        assertEquals(1, gestures.viewport().scale(), 0);
    }
}
