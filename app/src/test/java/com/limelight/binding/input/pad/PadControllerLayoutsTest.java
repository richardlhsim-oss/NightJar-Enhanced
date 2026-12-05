package com.limelight.binding.input.pad;

import android.app.Application;
import android.content.Context;
import android.content.SharedPreferences;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

/**
 * On-screen layouts per physical controller (Rubylight #154): a controller's own layout shows while it is connected,
 * the layout for this game or all games comes back when it goes, and without any controller layout nothing changes.
 */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 30, application = Application.class, qualifiers = "w800dp-h360dp-land-xhdpi")
public class PadControllerLayoutsTest extends ModernControllerHarness {
    private static final String[] XBOX = {"usb:045e:0b13", "Xbox Wireless Controller"};
    private static final String[] DUALSENSE = {"usb:054c:0ce6", "DualSense Wireless Controller"};

    private static List<String[]> connected(String[]... pads) {
        return new ArrayList<>(Arrays.asList(pads));
    }

    private SharedPreferences store() {
        return RuntimeEnvironment.getApplication().getSharedPreferences(ModernController.PREFS, Context.MODE_PRIVATE);
    }

    @Test public void theLastConnectedControllerWithALayoutIsChosen() {
        assertNull(PadControllerLayouts.choose(Collections.emptyList(), m -> true));
        assertNull(PadControllerLayouts.choose(Arrays.asList("a", "b"), m -> false));
        assertEquals("b", PadControllerLayouts.choose(Arrays.asList("a", "b"), m -> true));
        assertEquals("a", PadControllerLayouts.choose(Arrays.asList("a", "b"), "a"::equals));
    }

    @Test public void withoutControllerLayoutsAConnectedPadChangesNothing() {
        ModernController controller = controller(GAME);
        PadLayout shared = controller.layout().copy();
        shared.setScale(PadLayout.Control.FACE, .8f);
        controller.save(shared, false);
        controller.setControllers(connected(XBOX));
        assertEquals(.8f, controller.layout().spec(PadLayout.Control.FACE).scale(), 1e-3);
        assertFalse(ModernController.controllerBringsLayout(RuntimeEnvironment.getApplication(), connected(XBOX)));
        // Nothing of the feature is stored until a controller's layout is saved.
        for (String key : store().getAll().keySet()) {
            assertFalse(key, key.startsWith(PadControllerLayouts.ROOT) || key.startsWith(PadControllerLayouts.NAME));
        }
    }

    @Test public void aControllersLayoutComesAndGoesWithIt() {
        ModernController controller = controller(GAME);
        controller.setControllers(connected(XBOX));
        PadLayout own = controller.layout().copy();
        own.spec(PadLayout.Control.LB).hidden = true;
        controller.save(own, false, XBOX[0]);
        assertEquals("Xbox Wireless Controller", store().getString(PadControllerLayouts.nameKey(XBOX[0]), null));
        assertTrue(ModernController.controllerBringsLayout(RuntimeEnvironment.getApplication(), connected(XBOX)));

        controller.setControllers(connected());
        assertFalse("The shared layout is back", controller.layout().spec(PadLayout.Control.LB).hidden);
        controller.setControllers(connected(XBOX));
        assertTrue("Its own layout returns with it", controller.layout().spec(PadLayout.Control.LB).hidden);
        // A second pad without a layout keeps the first one's; the shared layout was never touched.
        controller.setControllers(connected(XBOX, DUALSENSE));
        assertTrue(controller.layout().spec(PadLayout.Control.LB).hidden);
        controller.destroy();
        assertFalse(controller(GAME).layout().spec(PadLayout.Control.LB).hidden);
    }

    @Test public void aNewControllerWithItsOwnLayoutTakesOver() {
        ModernController controller = controller(GAME);
        controller.setControllers(connected(XBOX));
        PadLayout xbox = controller.layout().copy();
        xbox.setScale(PadLayout.Control.FACE, 1.4f);
        controller.save(xbox, false, XBOX[0]);
        controller.setControllers(connected(DUALSENSE));
        PadLayout dualSense = controller.layout().copy();
        dualSense.setScale(PadLayout.Control.FACE, .6f);
        controller.save(dualSense, false, DUALSENSE[0]);

        controller.setControllers(connected(XBOX, DUALSENSE));
        assertEquals(.6f, controller.layout().spec(PadLayout.Control.FACE).scale(), 1e-3);
        controller.setControllers(connected(DUALSENSE, XBOX));
        assertEquals(1.4f, controller.layout().spec(PadLayout.Control.FACE).scale(), 1e-3);
        assertEquals(2, PadControllerLayouts.saved(store()).size());
    }

    @Test public void savingForAllGamesTakesTheControllersLayoutAway() {
        ModernController controller = controller(GAME);
        controller.setControllers(connected(XBOX));
        PadLayout own = controller.layout().copy();
        own.spec(PadLayout.Control.LB).hidden = true;
        controller.save(own, false, XBOX[0]);
        PadLayout shared = controller.layout().copy();
        controller.save(shared, false);
        assertFalse(PadControllerLayouts.has(store(), XBOX[0]));
        assertNull(store().getString(PadControllerLayouts.nameKey(XBOX[0]), null));
        controller.setControllers(connected());
        assertTrue("The draft went to all games", controller.layout().spec(PadLayout.Control.LB).hidden);
    }

    @Test public void removingAControllersLayoutLeavesTheOtherLayouts() {
        ModernController controller = controller(GAME);
        PadLayout shared = controller.layout().copy();
        shared.setScale(PadLayout.Control.FACE, .8f);
        controller.save(shared, false);
        String sharedText = store().getString(PadLayoutKeys.key(true, null), null);
        assertNotNull(sharedText);
        controller.setControllers(connected(XBOX));
        PadLayout own = controller.layout().copy();
        own.spec(PadLayout.Control.LB).hidden = true;
        controller.save(own, false, XBOX[0]);

        controller.startEditing();
        controller.forgetControllerLayout();
        assertFalse(controller.isEditing());
        assertFalse(PadControllerLayouts.has(store(), XBOX[0]));
        assertNull(store().getString(PadControllerLayouts.nameKey(XBOX[0]), null));
        assertEquals("all games' layout untouched", sharedText, store().getString(PadLayoutKeys.key(true, null), null));
        assertFalse("the shared layout shows", controller.layout().spec(PadLayout.Control.LB).hidden);
        assertEquals(.8f, controller.layout().spec(PadLayout.Control.FACE).scale(), 1e-3);
    }

    @Test public void theOtherOrientationIsTheFallback() {
        ModernController controller = controller(GAME);
        controller.setControllers(connected(XBOX));
        PadLayout own = controller.layout().copy();
        own.spec(PadLayout.Control.RB).hidden = true;
        controller.save(own, false, XBOX[0]);
        assertNotNull(PadControllerLayouts.read(store(), false, XBOX[0]));
        assertEquals(store().getString(PadControllerLayouts.key(true, XBOX[0]), null),
                PadControllerLayouts.read(store(), false, XBOX[0]));
    }

    @Test public void resetForgetsControllerLayouts() {
        ModernController controller = controller(GAME);
        controller.setControllers(connected(XBOX));
        controller.save(controller.layout().copy(), false, XBOX[0]);
        ModernController.clearLayouts(RuntimeEnvironment.getApplication());
        assertTrue(PadControllerLayouts.saved(store()).isEmpty());
    }

    @Test public void perGameAndPerControllerLayoutsStaySeparateAndFallBackCleanly() {
        String gameA = "pc-1:uuid/app-A";
        String gameB = "pc-1:uuid/app-B";
        String gameC = "pc-1:uuid/app-C";

        // Controller all-games fallback (scale 0.8), plus distinct Game A (scale 1.3) and Game B (scale 0.6) layouts.
        ModernController ctrlA = controller(gameA);
        ctrlA.setControllers(connected(XBOX));
        PadLayout allGamesPad = ctrlA.layout().copy();
        allGamesPad.setScale(PadLayout.Control.FACE, .8f);
        ctrlA.save(allGamesPad, false, XBOX[0]);

        PadLayout padGameA = ctrlA.layout().copy();
        padGameA.setScale(PadLayout.Control.FACE, 1.3f);
        ctrlA.save(padGameA, true, XBOX[0]);
        assertTrue(PadControllerLayouts.hasForGame(store(), XBOX[0], gameA));
        assertEquals(XBOX[0], PadControllerLayouts.extractModel(PadControllerLayouts.key(true, XBOX[0], gameA)));

        ModernController ctrlB = controller(gameB);
        ctrlB.setControllers(connected(XBOX));
        assertEquals("Game B starts from controller's all-games layout",
                .8f, ctrlB.layout().spec(PadLayout.Control.FACE).scale(), 1e-3);
        PadLayout padGameB = ctrlB.layout().copy();
        padGameB.setScale(PadLayout.Control.FACE, .6f);
        ctrlB.save(padGameB, true, XBOX[0]);

        // Re-opening Game A keeps Game A's buttons, Game B keeps Game B's, Game C falls back to controller all-games.
        ModernController reopenA = controller(gameA);
        reopenA.setControllers(connected(XBOX));
        assertEquals(1.3f, reopenA.layout().spec(PadLayout.Control.FACE).scale(), 1e-3);
        assertEquals(.6f, ctrlB.layout().spec(PadLayout.Control.FACE).scale(), 1e-3);

        ModernController ctrlC = controller(gameC);
        ctrlC.setControllers(connected(XBOX));
        assertEquals(.8f, ctrlC.layout().spec(PadLayout.Control.FACE).scale(), 1e-3);

        // Unplugging mid-game switches back to the no-pad layout.
        reopenA.setControllers(connected());
        assertEquals(1.0f, reopenA.layout().spec(PadLayout.Control.FACE).scale(), 1e-3);
        reopenA.setControllers(connected(XBOX));
        assertEquals(1.3f, reopenA.layout().spec(PadLayout.Control.FACE).scale(), 1e-3);

        // Editor lets both "Only with controller" and "Only for this game" stay enabled together.
        reopenA.startEditing();
        PadEditor editor = (PadEditor) frame.getChildAt(frame.getChildCount() - 1);
        assertTrue(editor.forController());
        assertTrue(editor.perGame());
        assertTrue(editor.findViewById(com.limelight.R.id.pad_editor_this_game).isEnabled());

        // Forgetting Game A's controller layout falls back to the controller's all-games layout without hurting Game B.
        reopenA.forgetControllerLayout();
        assertFalse(PadControllerLayouts.hasForGame(store(), XBOX[0], gameA));
        assertTrue(PadControllerLayouts.hasForGame(store(), XBOX[0], gameB));
        assertTrue(PadControllerLayouts.has(store(), XBOX[0]));
        assertEquals(.8f, reopenA.layout().spec(PadLayout.Control.FACE).scale(), 1e-3);
    }

    @Test public void controllerWithOnlyPerGameLayoutBringsLayoutOnlyInThatGame() {
        String gameA = "pc-1/app-A";
        String gameB = "pc-1/app-B";
        ModernController ctrlA = controller(gameA);
        ctrlA.setControllers(connected(XBOX));
        PadLayout padGameA = ctrlA.layout().copy();
        padGameA.spec(PadLayout.Control.LB).hidden = true;
        ctrlA.save(padGameA, true, XBOX[0]);

        assertTrue(ModernController.controllerBringsLayout(RuntimeEnvironment.getApplication(), connected(XBOX), gameA));
        assertFalse(ModernController.controllerBringsLayout(RuntimeEnvironment.getApplication(), connected(XBOX), gameB));
        assertEquals(1, PadControllerLayouts.saved(store()).size());
    }

    @Test public void savingAllGamesControllerLayoutInLandscapeIsNotShadowedByPortraitGameLayout() {
        String gameA = "pc-1:uuid/app-A";
        // Save controller + Game A layout in portrait (landscape=false).
        store().edit()
                .putString(PadControllerLayouts.key(false, XBOX[0], gameA), layoutWithFaceScale(1.4f))
                .putString(PadControllerLayouts.nameKey(XBOX[0]), XBOX[1])
                .apply();

        // Now in landscape, user saves an all-games layout for the same controller (scale 0.7).
        ModernController ctrl = controller(gameA);
        ctrl.setControllers(connected(XBOX));
        PadLayout allGamesLand = ctrl.layout().copy();
        allGamesLand.setScale(PadLayout.Control.FACE, .7f);
        ctrl.save(allGamesLand, false, XBOX[0]);

        // Re-opening in landscape must load the landscape all-games layout (0.7), not the portrait game layout (1.4).
        ModernController reopen = controller(gameA);
        reopen.setControllers(connected(XBOX));
        assertEquals(.7f, reopen.layout().spec(PadLayout.Control.FACE).scale(), 1e-3);
        // Portrait game layout is still preserved for portrait orientation.
        assertEquals(layoutWithFaceScale(1.4f),
                PadControllerLayouts.readForGame(store(), false, XBOX[0], gameA));
    }

    @Test public void extractModelRejectsCorruptAndOverflowKeysAndRemoveClearsAllScopes() {
        assertNull(PadControllerLayouts.extractModel(null));
        assertNull(PadControllerLayouts.extractModel("padgamelayout:landscape:2147483647:x:xbox"));
        assertNull(PadControllerLayouts.extractModel("padgamelayout:landscape:-1:x:xbox"));
        assertNull(PadControllerLayouts.extractModel("padgamelayout:landscape:0::xbox"));
        assertNull(PadControllerLayouts.extractModel("padgamelayout:landscape:3:abc:"));
        assertNull(PadControllerLayouts.extractModel("padgamelayout:landscape:bad:abc:xbox"));
        assertEquals("usb:045e:028e",
                PadControllerLayouts.extractModel(PadControllerLayouts.key(true, "usb:045e:028e", "pc:1/app:2")));

        store().edit()
                .putString(PadControllerLayouts.key(true, XBOX[0]), layoutWithFaceScale(.8f))
                .putString(PadControllerLayouts.key(true, XBOX[0], "pc/g1"), layoutWithFaceScale(1.2f))
                .putString(PadControllerLayouts.key(false, XBOX[0], "pc/g2"), layoutWithFaceScale(.6f))
                .putString(PadControllerLayouts.nameKey(XBOX[0]), XBOX[1])
                .apply();
        android.content.SharedPreferences.Editor edit = store().edit();
        PadControllerLayouts.remove(edit, store(), XBOX[0]);
        edit.apply();
        assertFalse(PadControllerLayouts.hasAny(store(), XBOX[0], "pc/g1"));
        assertFalse(PadControllerLayouts.hasAny(store(), XBOX[0], "pc/g2"));
        assertTrue(PadControllerLayouts.saved(store()).isEmpty());
    }

    private String layoutWithFaceScale(float scale) {
        PadLayout layout = new PadLayout();
        layout.setScale(PadLayout.Control.FACE, scale);
        return layout.serialize();
    }
}
