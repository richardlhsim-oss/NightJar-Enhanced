package com.limelight.ui;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class EdgeSwipeZonesTest {
    private final EdgeSwipeZones zones = new EdgeSwipeZones(12, 0, 40, 40,
            "pc_keyboard", "menu", "shortcut_bar", "brief_keyboard", "menu", "keyboard");

    @Test
    public void eachCornerAndMiddleOpensItsOwnAction() {
        assertEquals("pc_keyboard", zones.actionAt(10, 10, 1000, 500));
        assertEquals("menu", zones.actionAt(10, 250, 1000, 500));
        assertEquals("shortcut_bar", zones.actionAt(10, 490, 1000, 500));
        assertEquals("brief_keyboard", zones.actionAt(990, 10, 1000, 500));
        assertEquals("keyboard", zones.actionAt(990, 490, 1000, 500));
        assertEquals("away from the edges nothing", EdgeSwipeZones.NONE, zones.actionAt(500, 250, 1000, 500));
        assertEquals("past the zone width nothing", EdgeSwipeZones.NONE, zones.actionAt(130, 10, 1000, 500));
    }

    @Test
    public void anOffsetLeavesTheOutermostStripToAndroid() {
        EdgeSwipeZones inset = new EdgeSwipeZones(12, 5, 40, 40,
                "pc_keyboard", "menu", "shortcut_bar", "brief_keyboard", "menu", "keyboard");
        assertEquals(EdgeSwipeZones.NONE, inset.actionAt(20, 10, 1000, 500));
        assertEquals("pc_keyboard", inset.actionAt(60, 10, 1000, 500));
        assertEquals(EdgeSwipeZones.NONE, inset.actionAt(980, 10, 1000, 500));
        assertEquals("brief_keyboard", inset.actionAt(940, 10, 1000, 500));
    }
}
