package com.limelight;

import android.app.Application;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.os.Looper;
import android.widget.Toast;

import com.limelight.nvstream.NvConnection;
import com.limelight.nvstream.StreamConfiguration;
import com.limelight.nvstream.http.ComputerDetails;
import com.limelight.nvstream.http.NvApp;
import com.limelight.nvstream.http.TestHosts;

import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.annotation.Config;
import org.robolectric.shadows.ShadowToast;
import org.robolectric.util.ReflectionHelpers;

import java.io.File;
import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.TimeUnit;

import static org.junit.Assert.*;
import static org.robolectric.Shadows.shadowOf;

/** Clipboard copies from the host land without window focus, and a stream that closed meanwhile is told, not silent. */
@RunWith(org.robolectric.RobolectricTestRunner.class)
@Config(sdk = 29, application = Application.class)
public class GameClipboardTest {
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1a, '\n', 0, 0, 0, 13,
            'I', 'H', 'D', 'R', 0, 0, 0, 2, 0, 0, 0, 2, 8, 6, 0, 0, 0};

    // Sizes of the screenshots the PC got; one being sent waits while upload is closed.
    private final java.util.List<Long> pictures = new java.util.concurrent.CopyOnWriteArrayList<>();
    private volatile java.util.concurrent.CountDownLatch upload = new java.util.concurrent.CountDownLatch(0);

    /** Android's pictures as MediaStore lists the Screenshots folder: {id, added in seconds since 1970}. */
    public static class Screenshots extends android.content.ContentProvider {
        static final java.util.List<long[]> rows = new java.util.ArrayList<>();
        @Override public boolean onCreate() { return true; }
        @Override public android.database.Cursor query(android.net.Uri uri, String[] projection, String selection,
                String[] args, String order) {
            long after = Long.parseLong(args[0]), by = Long.parseLong(args[1]), newest = -1;
            for (long[] row : rows) if (row[0] > after && row[1] <= by) newest = Math.max(newest, row[0]);
            android.database.MatrixCursor cursor = new android.database.MatrixCursor(projection);
            if (newest >= 0) cursor.addRow(new Object[] {newest});
            return cursor;
        }
        @Override public String getType(android.net.Uri uri) { return null; }
        @Override public android.net.Uri insert(android.net.Uri uri, android.content.ContentValues values) { return null; }
        @Override public int delete(android.net.Uri uri, String selection, String[] args) { return 0; }
        @Override public int update(android.net.Uri uri, android.content.ContentValues values, String selection, String[] args) { return 0; }
    }

    private Game game(Runnable onFetch) throws Exception {
        Game game = Robolectric.buildActivity(Game.class).get();
        game.setTheme(R.style.StreamTheme);
        NvApp app = new NvApp("Desktop", 73, false);
        ReflectionHelpers.setField(game, "app", app);
        ReflectionHelpers.setField(game, "foreground", true);
        ReflectionHelpers.setField(game, "connected", true);
        ComputerDetails details = TestHosts.details("rubylight-serverinfo.xml");
        NvConnection connection = new NvConnection(null, new ComputerDetails.AddressTuple("192.0.2.1", 47989),
                47984, "test", new StreamConfiguration.Builder().setApp(app).build(), null, null) {
            @Override public void stop() {}
            @Override public String getClipboard() {
                onFetch.run();
                return "from the host";
            }
            @Override public boolean getClipboardImage(OutputStream out) throws IOException {
                out.write(PNG);
                onFetch.run();
                return true;
            }
            @Override public void sendClipboardImage(File png) throws IOException {
                try {
                    upload.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException e) {
                    throw new IOException(e);
                }
                pictures.add(png.length());
            }
        };
        ReflectionHelpers.setField(connection, "hostDetails", details);
        ReflectionHelpers.setField(game, "conn", connection);
        return game;
    }

    /** Runs the worker's posts until the host action is over. */
    private static void settle(Game game) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        do {
            Thread.sleep(5);
            shadowOf(Looper.getMainLooper()).idle();
        } while ((boolean) ReflectionHelpers.getField(game, "hostActionInProgress") && System.nanoTime() < deadline);
        assertFalse((boolean) ReflectionHelpers.getField(game, "hostActionInProgress"));
    }

    private static File[] incoming(Game game) {
        File[] files = new File(game.getCacheDir(), "clipboard").listFiles();
        return files == null ? new File[0] : files;
    }

    /** Send screenshots is on by default: where the PC takes pictures it asks for the photos once, then starts by itself. */
    @Test
    public void sendScreenshotsAsksForThePhotosOnceThenStartsByItself() throws Exception {
        Game game = game(() -> {});
        ReflectionHelpers.setField(game.conn, "nativeImageClipboard", true);
        android.content.SharedPreferences prefs = android.preference.PreferenceManager.getDefaultSharedPreferences(game);
        game.menuActions.startSendScreenshots();
        assertFalse(game.screenshots.running());
        assertEquals(Game.SCREENSHOT_PERMISSION_REQUEST, shadowOf(game).getLastRequestedPermission().requestCode);
        // Refused: it turns itself off, so the next stream does not ask again.
        game.menuActions.onScreenshotPermission();
        assertFalse(prefs.getBoolean(ScreenshotSender.PREF, true));
        assertEquals(game.getString(R.string.send_screenshots_permission), ShadowToast.getTextOfLatestToast());

        prefs.edit().remove(ScreenshotSender.PREF).commit();
        shadowOf(game.getApplication()).grantPermissions(com.limelight.ui.PicturePicker.permissions());
        game.menuActions.startSendScreenshots();
        assertTrue(game.screenshots.running());
        game.screenshots.stop();
    }

    /** Lets the screenshot sender's thread finish what it was given. */
    private static void idleSender(Game game) throws InterruptedException {
        android.os.HandlerThread thread = ReflectionHelpers.getField(game.screenshots, "thread");
        java.util.concurrent.CountDownLatch idle = new java.util.concurrent.CountDownLatch(1);
        new android.os.Handler(thread.getLooper()).post(idle::countDown);
        assertTrue(idle.await(5, TimeUnit.SECONDS));
        shadowOf(Looper.getMainLooper()).idle();
    }

    /**
     * A screenshot taken just before the stream started goes to the PC, an older one stays, and a stream starting
     * again does not send it twice. Ctrl+V pressed while it is on its way pastes once the PC has it.
     */
    @Test
    public void aScreenshotTakenJustBeforeTheStreamGoesAndAPasteWaitsForIt() throws Exception {
        long now = System.currentTimeMillis() / 1000;
        Screenshots.rows.clear();
        Screenshots.rows.add(new long[] {3, now - 600});
        Screenshots.rows.add(new long[] {7, now - 30});
        Robolectric.setupContentProvider(Screenshots.class, android.provider.MediaStore.AUTHORITY);
        ReflectionHelpers.setStaticField(ScreenshotSender.class, "sent", -1L);
        Game game = game(() -> {});
        shadowOf(game.getContentResolver()).registerInputStream(android.content.ContentUris.withAppendedId(
                android.provider.MediaStore.Images.Media.EXTERNAL_CONTENT_URI, 7), new java.io.ByteArrayInputStream(PNG));
        upload = new java.util.concurrent.CountDownLatch(1);
        boolean[] pasted = {false};
        try {
            game.screenshots.start();
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!game.screenshots.holdPaste(() -> pasted[0] = true) && System.nanoTime() < deadline) Thread.sleep(5);
            shadowOf(Looper.getMainLooper()).idle();
            assertFalse("the paste waits while the PC is still taking it", pasted[0]);

            upload.countDown();
            idleSender(game);
            assertEquals("only the one taken just before", java.util.Collections.singletonList((long) PNG.length), pictures);
            assertTrue("then pastes", pasted[0]);
            assertEquals(game.getString(R.string.screenshot_sent), ShadowToast.getTextOfLatestToast());
            assertFalse("with nothing on its way, a paste goes at once", game.screenshots.holdPaste(() -> {}));

            game.screenshots.stop();
            game.screenshots.start();
            idleSender(game);
            assertEquals(1, pictures.size());
        } finally {
            upload.countDown();
            game.screenshots.stop();
        }
    }

    @Test
    public void sendScreenshotsStaysOffWhereThePcTakesNoPicturesOrItWasTurnedOff() throws Exception {
        Game game = game(() -> {});
        shadowOf(game.getApplication()).grantPermissions(com.limelight.ui.PicturePicker.permissions());
        game.menuActions.startSendScreenshots();
        assertFalse(game.screenshots.running());
        ReflectionHelpers.setField(game.conn, "nativeImageClipboard", true);
        android.preference.PreferenceManager.getDefaultSharedPreferences(game).edit()
                .putBoolean(ScreenshotSender.PREF, false).commit();
        game.menuActions.startSendScreenshots();
        assertFalse(game.screenshots.running());
    }

    @Test
    public void hostTextIsCopiedWhileTheWindowHasNoFocus() throws Exception {
        Game game = game(() -> {});
        // An unattached activity has no window focus, as while a toast or the stream menu's dialog holds it.
        assertFalse(game.hasWindowFocus());
        ReflectionHelpers.callInstanceMethod(game.menuActions, "transferClipboard",
                ReflectionHelpers.ClassParameter.from(boolean.class, false));
        settle(game);
        ClipboardManager clipboard = (ClipboardManager) game.getSystemService(Context.CLIPBOARD_SERVICE);
        ClipData clip = clipboard.getPrimaryClip();
        assertNotNull(clip);
        assertEquals("from the host", clip.getItemAt(0).getText().toString());
        assertEquals(game.getString(R.string.stream_clipboard_received), ShadowToast.getTextOfLatestToast());
    }

    @Test
    public void hostTextForAStreamThatClosedIsToldNotDropped() throws Exception {
        Game[] holder = new Game[1];
        Game game = game(() -> ReflectionHelpers.setField(holder[0], "connected", false));
        holder[0] = game;
        ReflectionHelpers.callInstanceMethod(game.menuActions, "transferClipboard",
                ReflectionHelpers.ClassParameter.from(boolean.class, false));
        settle(game);
        ClipboardManager clipboard = (ClipboardManager) game.getSystemService(Context.CLIPBOARD_SERVICE);
        assertFalse(clipboard.hasPrimaryClip());
        assertEquals(game.getString(R.string.stream_clipboard_not_copied), ShadowToast.getTextOfLatestToast());
        assertEquals(Toast.LENGTH_LONG, ShadowToast.getLatestToast().getDuration());
    }

    @Test
    public void aHostImageForAStreamThatClosedIsToldAndItsFileGoes() throws Exception {
        Game[] holder = new Game[1];
        Game game = game(() -> ReflectionHelpers.setField(holder[0], "connected", false));
        holder[0] = game;
        File directory = new File(game.getCacheDir(), "clipboard");
        assertTrue(directory.isDirectory() || directory.mkdirs());
        File before = File.createTempFile("clipboard-", ".png", directory);
        ReflectionHelpers.callInstanceMethod(game.menuActions, "transferClipboardImage",
                ReflectionHelpers.ClassParameter.from(boolean.class, false));
        settle(game);
        assertEquals(game.getString(R.string.stream_clipboard_image_not_copied), ShadowToast.getTextOfLatestToast());
        // The image already on the clipboard keeps its file; the one that never got there is gone.
        File[] left = incoming(game);
        assertEquals(1, left.length);
        assertEquals(before, left[0]);
    }

    @Test
    public void copyPerformanceStatsImmediatelyPushesToClipboardSyncWhenRunning() throws Exception {
        Game game = game(() -> {});
        ReflectionHelpers.setField(game.overlays, "debugPerformanceText", "1920x1080 60 FPS");
        java.util.List<String> synced = new java.util.ArrayList<>();
        com.limelight.utils.ClipboardSync sync = new com.limelight.utils.ClipboardSync(
                game,
                new com.limelight.utils.ClipboardSync.Bridge() {
                    @Override public int start(String current) { return com.limelight.nvstream.jni.MoonBridge.CLIPBOARD_SYNC_ON; }
                    @Override public int local(String text) {
                        synced.add(text);
                        return com.limelight.nvstream.jni.MoonBridge.CLIPBOARD_COPY_SENT;
                    }
                },
                new com.limelight.utils.ClipboardSync.Clipboard() {
                    @Override public String read() { return ""; }
                    @Override public boolean write(String text) { return true; }
                    @Override public void listen(Runnable changed) {}
                    @Override public void stopListening() {}
                },
                msg -> {});
        sync.connectionStarted(true);
        sync.focusChanged(false); // simulate dialog holding focus
        ReflectionHelpers.setField(game, "clipboardSync", sync);

        game.overlays.copyPerformanceStats();
        assertEquals(java.util.Collections.singletonList("1920x1080 60 FPS"), synced);
        assertEquals(game.getString(R.string.overlay_copied_synced), ShadowToast.getTextOfLatestToast());
    }
}
