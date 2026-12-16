package com.limelight.ui;

import org.junit.Test;
import static org.junit.Assert.*;

public class DesktopViewportTest {
    @Test public void zoomKeepsTheFocusedHostPointAndInverseMapping() {
        DesktopViewport view = new DesktopViewport(); view.resize(1200, 800);
        view.zoom(2, 600, 400);
        assertEquals(600, view.inputX(600), .001f); assertEquals(400, view.inputY(400), .001f);
        assertEquals(400, view.inputX(200), .001f); assertEquals(300, view.inputY(200), .001f);
        view.pan(100, -100);
        assertEquals(350, view.inputX(200), .001f); assertEquals(350, view.inputY(200), .001f);
    }
    @Test public void boundsZoomPanResizeAndResetNeverRevealEmptyArea() {
        DesktopViewport view = new DesktopViewport(); view.resize(1000, 500);
        view.zoom(100, 500, 250); assertEquals(4, view.scale(), 0);
        view.pan(100000, -100000); assertEquals(0, view.x(), 0); assertEquals(-1500, view.y(), 0);
        assertEquals(0, view.inputX(-100), 0); assertEquals(500, view.inputY(10000), 0);
        view.resize(500, 1000); assertEquals(-3000, view.y(), 0);
        view.zoom(Float.NaN, 0, 0); view.pan(Float.POSITIVE_INFINITY, 0);
        assertEquals(4, view.scale(), 0); assertEquals(0, view.x(), 0);
        view.reset(); assertEquals(1, view.scale(), 0); assertEquals(0, view.y(), 0);
        view.zoom(.1f, 300, 100); assertEquals(1, view.scale(), 0);
    }

    @Test
    public void lockedPanningStopsWhereThePictureMeetsTheScreensEdges() {
        // A 1600x900 picture letterboxed 200 px in from each side of a 2000x900 screen, zoomed 2x.
        DesktopViewport view = new DesktopViewport();
        view.resize(1600, 900);
        view.zoom(2, 0, 0);
        view.pan(10_000, 0);
        assertEquals("unlocked, the picture's left edge stops at the view's", 0, view.x(), 0.01f);
        view.lockToScreen(true, 200, 0, 2000, 900);
        view.pan(10_000, 0);
        assertEquals("locked, it stops at the screen's", -200, view.x(), 0.01f);
        view.pan(-10_000, 0);
        assertEquals("and on the right too", 2000 - 200 - 3200, view.x(), 0.01f);
    }

    @Test
    public void lockedThePointerReachesTheScreensEdgesWhereTheDesktopsEdgesStop() {
        DesktopViewport view = new DesktopViewport();
        view.resize(1600, 900);
        view.zoom(2, 0, 0);
        assertEquals(0, view.pointerLeft(), 0.01f);
        assertEquals(1600, view.pointerRight(), 0.01f);
        view.lockToScreen(true, 200, 0, 2000, 900);
        assertEquals(-200, view.pointerLeft(), 0.01f);
        assertEquals(1800, view.pointerRight(), 0.01f);
        view.pan(10_000, 0);
        assertEquals("the screen's left edge is the desktop's", 0, view.inputX(view.pointerLeft()), 0.01f);
        view.pan(-10_000, 0);
        assertEquals("and its right edge too", 1600, view.inputX(view.pointerRight()), 0.01f);
    }

    @Test
    public void lockedPanningKeepsASmallerPictureInsideTheSpaceAboveTheBar() {
        // The bar open: a 1000x500 picture at (500, 50) in the 2000x700 above the bar, zoomed 1.2x to 1200x600.
        DesktopViewport view = new DesktopViewport();
        view.resize(1000, 500);
        view.zoom(1.2f, 0, 0);
        view.lockToScreen(true, 500, 50, 2000, 700);
        view.pan(0, -10_000);
        assertEquals("the top stays on screen", -50, view.y(), 0.01f);
        view.pan(0, 10_000);
        assertEquals("the bottom stops at the bar's top, inside the view's own limit", 0, view.y(), 0.01f);
        view.lockToScreen(true, 500, 50, 2000, 580);
        view.pan(0, -10_000);
        assertEquals("a higher bar stops it sooner", 580 - 50 - 600, view.y(), 0.01f);
    }
}
