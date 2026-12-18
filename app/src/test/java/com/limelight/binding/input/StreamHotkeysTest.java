package com.limelight.binding.input;

import android.app.Application;
import android.content.SharedPreferences;
import android.preference.PreferenceManager;
import android.view.KeyEvent;

import com.limelight.ui.StreamMenuModel;

import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;

import static org.junit.Assert.*;

/** Android's stream hotkeys: the shared table's defaults, a changed chord, Off and Reset, and the old chords' one notice. */
@RunWith(RobolectricTestRunner.class)
@Config(sdk = 29, application = Application.class)
public class StreamHotkeysTest {
    private static final int CTRL_ALT_SHIFT = 0x07;
    private SharedPreferences prefs;

    @Before
    public void model() {
        prefs = PreferenceManager.getDefaultSharedPreferences(RuntimeEnvironment.getApplication());
        prefs.edit().clear().commit();
    }

    private StreamHotkeys.Table table() throws StreamMenuModel.Refused {
        return new StreamHotkeys.Table(StreamHotkeys.load(prefs));
    }

    private static String id(StreamHotkeys.Match match) {
        return match == null ? null : match.hotkey.id;
    }

    @Test
    public void theDefaultsAreMoonlightsAndTheOldCursorChordStillWorks() throws Exception {
        StreamHotkeys.Table table = table();
        assertEquals(StreamHotkeys.STREAM_MENU, id(table.at(CTRL_ALT_SHIFT, 0x09)));
        assertEquals(StreamHotkeys.QUIT, id(table.at(CTRL_ALT_SHIFT, 'Q')));
        assertEquals(StreamHotkeys.CAPTURE, id(table.at(CTRL_ALT_SHIFT, 'Z')));
        assertEquals(StreamHotkeys.OVERLAY, id(table.at(CTRL_ALT_SHIFT, 'S')));
        assertEquals(StreamHotkeys.PC_KEYBOARD, id(table.at(CTRL_ALT_SHIFT, 'K')));
        assertEquals(StreamHotkeys.CURSOR, id(table.at(CTRL_ALT_SHIFT, 'P')));
        // M is the mouse mode on both apps now, and A its lock: the menu's old M is gone.
        StreamHotkeys.Match mouse = table.at(CTRL_ALT_SHIFT, 'M');
        assertEquals(StreamHotkeys.MOUSE_MODE, id(mouse));
        assertNull(mouse.old);
        assertEquals(StreamHotkeys.MOUSE_MODE_LOCK, id(table.at(CTRL_ALT_SHIFT, 'A')));
        // V and C send and fetch the clipboard on Android too (nightjar#269).
        assertEquals(StreamHotkeys.SEND_CLIPBOARD, id(table.at(CTRL_ALT_SHIFT, 'V')));
        StreamHotkeys.Match fetch = table.at(CTRL_ALT_SHIFT, 'C');
        assertEquals(StreamHotkeys.FETCH_CLIPBOARD, id(fetch));
        assertNull(fetch.old);
        // The exact modifiers: Ctrl+Alt+Q or Ctrl+Alt+Shift+Win+Q goes to the PC.
        assertNull(table.at(0x06, 'Q'));
        assertNull(table.at(CTRL_ALT_SHIFT | 0x08, 'Q'));
    }

    @Test
    public void aChangedChordFiresAtOnceAndTheDefaultAndOldChordGoToThePc() throws Exception {
        StreamHotkeys.record(prefs, StreamHotkeys.STREAM_MENU, new String[] {"F2", "CTRL"});
        assertEquals("CTRL+F2", prefs.getString(StreamHotkeys.PREFIX + StreamHotkeys.STREAM_MENU, null));
        StreamHotkeys.Table table = table();
        assertEquals(StreamHotkeys.STREAM_MENU, id(table.at(0x02, 0x71)));
        assertNull(table.at(CTRL_ALT_SHIFT, 0x09));
        assertEquals(StreamHotkeys.MOUSE_MODE, id(table.at(CTRL_ALT_SHIFT, 'M')));

        StreamHotkeys.turnOff(prefs, StreamHotkeys.QUIT);
        assertNull(table().at(CTRL_ALT_SHIFT, 'Q'));
        StreamHotkeys.reset(prefs, StreamHotkeys.QUIT);
        assertEquals(StreamHotkeys.QUIT, id(table().at(CTRL_ALT_SHIFT, 'Q')));
    }

    @Test
    public void aChordAnotherActionHasIsRefusedNamingIt() {
        try {
            StreamHotkeys.record(prefs, StreamHotkeys.CURSOR, new String[] {"CTRL", "ALT", "SHIFT", "Q"});
            fail("taken");
        } catch (StreamMenuModel.Refused e) {
            assertEquals("taken", e.code);
            assertEquals(StreamHotkeys.QUIT, e.detail);
        }
        assertFalse(prefs.contains(StreamHotkeys.PREFIX + StreamHotkeys.CURSOR));
    }

    /** Reset to a default another action took since is refused like recording it, and nothing changes. */
    @Test
    public void aResetToAChordAnotherActionTookIsRefused() throws Exception {
        StreamHotkeys.turnOff(prefs, StreamHotkeys.STREAM_MENU);
        StreamHotkeys.record(prefs, StreamHotkeys.QUIT, new String[] {"CTRL", "ALT", "SHIFT", "TAB"});
        try {
            StreamHotkeys.reset(prefs, StreamHotkeys.STREAM_MENU);
            fail("taken");
        } catch (StreamMenuModel.Refused e) {
            assertEquals("taken", e.code);
            assertEquals(StreamHotkeys.QUIT, e.detail);
        }
        assertEquals("off", prefs.getString(StreamHotkeys.PREFIX + StreamHotkeys.STREAM_MENU, null));
        assertEquals(StreamHotkeys.QUIT, id(table().at(CTRL_ALT_SHIFT, 0x09)));
    }

    /** Two actions saved with one chord (an older build, a hand edit): the first keeps it, the later shows who has it. */
    @Test
    public void aRepeatedChordLeavesTheLaterActionWithoutOne() throws Exception {
        prefs.edit().putString(StreamHotkeys.PREFIX + StreamHotkeys.CURSOR, "CTRL+ALT+SHIFT+Q").commit();
        for (StreamMenuModel.Hotkey hotkey : StreamHotkeys.load(prefs)) {
            if (hotkey.id.equals(StreamHotkeys.CURSOR)) {
                assertNull(hotkey.chord);
                assertEquals(StreamHotkeys.QUIT, hotkey.taken);
            }
        }
        assertEquals(StreamHotkeys.QUIT, id(table().at(CTRL_ALT_SHIFT, 'Q')));
    }

    @Test
    public void aChordReadsInTheAppsLanguage() throws Exception {
        android.content.res.Configuration config = new android.content.res.Configuration(
                RuntimeEnvironment.getApplication().getResources().getConfiguration());
        config.setLocale(java.util.Locale.GERMANY);
        android.content.Context de = RuntimeEnvironment.getApplication().createConfigurationContext(config);
        StreamHotkeys.record(prefs, StreamHotkeys.CURSOR, new String[] {"CTRL", "SHIFT", "DELETE"});
        for (StreamMenuModel.Hotkey hotkey : StreamHotkeys.load(prefs)) {
            if (hotkey.id.equals(StreamHotkeys.CURSOR)) assertEquals("Strg + Umschalt + Entf", StreamHotkeys.label(de, hotkey.chord));
        }
    }

    @Test
    public void anOldChordSaysOnceWhereItMoved() throws Exception {
        StreamHotkeys.turnOff(prefs, StreamHotkeys.FETCH_CLIPBOARD);
        StreamHotkeys.Match cursor = table().at(CTRL_ALT_SHIFT, 'C');
        assertEquals(StreamHotkeys.CURSOR, id(cursor));
        assertEquals("Ctrl + Alt + Shift + C", cursor.old.label);
        assertTrue(cursor.firstOldUse(prefs));
        assertFalse(table().at(CTRL_ALT_SHIFT, 'C').firstOldUse(prefs));
        assertFalse(table().at(CTRL_ALT_SHIFT, 'P').firstOldUse(prefs));
        // The notice's flag is no binding (only the explicit fetch_clipboard=off binding exists).
        assertEquals(java.util.Collections.singletonMap(StreamHotkeys.FETCH_CLIPBOARD, StreamHotkeys.OFF),
                StreamHotkeys.bindings(prefs));
    }

    @Test
    public void bothSidesOfAModifierRecordAsOneName() {
        assertEquals("CTRL", StreamHotkeys.keyName(KeyEvent.KEYCODE_CTRL_RIGHT));
        assertEquals("SHIFT", StreamHotkeys.keyName(KeyEvent.KEYCODE_SHIFT_LEFT));
        assertEquals("ALT", StreamHotkeys.keyName(KeyEvent.KEYCODE_ALT_RIGHT));
        assertEquals("TAB", StreamHotkeys.keyName(KeyEvent.KEYCODE_TAB));
        assertEquals("F2", StreamHotkeys.keyName(KeyEvent.KEYCODE_F2));
    }
}
