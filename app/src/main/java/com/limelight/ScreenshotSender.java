package com.limelight;

import android.content.ContentUris;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
import android.os.Looper;
import android.provider.MediaStore;
import android.widget.Toast;

import com.limelight.nvstream.NvConnection;
import com.limelight.nvstream.http.ClipboardImageException;
import com.limelight.utils.ClipboardImages;

import org.xmlpull.v1.XmlPullParserException;

import java.io.File;
import java.io.IOException;

/**
 * Send screenshots: while on, each screenshot taken on this device during the stream, in picture-in-picture too,
 * goes to the PC's clipboard as Send picture sends one, and so does one taken just before the stream started.
 * Ctrl+V pressed while one is on its way pastes it once it is there.
 */
final class ScreenshotSender {
    static final String PREF = "enhanced_send_screenshots";
    private static final Uri IMAGES = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
    // Android saves screenshots in a Screenshots folder, under Pictures or DCIM.
    private static final String SCREENSHOTS = MediaStore.Images.Media.BUCKET_DISPLAY_NAME + " LIKE 'Screenshot%'";
    // A screenshot taken this long before the stream started still goes: time to open the stream to paste it.
    private static final long JUST_TAKEN_SECONDS = 120;
    // How long a paste waits for a screenshot on its way. Later it is dropped: what the PC had is not what was meant.
    private static final long PASTE_WAIT_MS = 10_000;

    // The newest screenshot sent to a PC since the app started, so a stream starting again does not send it twice.
    private static volatile long sent = -1;

    private final Game game;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private HandlerThread thread;
    private ContentObserver observer;
    // The newest screenshot seen, on the thread: only a later one is sent.
    private long newest;
    private volatile boolean sending;
    // The paste waiting for the screenshot on its way, on the UI thread.
    private Runnable paste;
    private final Runnable dropPaste = () -> paste = null;

    ScreenshotSender(Game game) {
        this.game = game;
    }

    boolean running() {
        return observer != null;
    }

    /** On the UI thread: true when a screenshot is on its way to the PC, and {@code paste} then runs once it is there. */
    boolean holdPaste(Runnable paste) {
        if (!sending) return false;
        this.paste = paste;
        ui.removeCallbacks(dropPaste);
        ui.postDelayed(dropPaste, PASTE_WAIT_MS);
        return true;
    }

    void start() {
        if (observer != null) return;
        thread = new HandlerThread("Screenshot sender");
        thread.start();
        Handler handler = new Handler(thread.getLooper());
        handler.post(() -> {
            newest = Math.max(sent, newest(-1, System.currentTimeMillis() / 1000 - JUST_TAKEN_SECONDS));
            check();
        });
        observer = new ContentObserver(handler) {
            @Override public void onChange(boolean selfChange) { check(); }
        };
        game.getContentResolver().registerContentObserver(IMAGES, true, observer);
    }

    void stop() {
        if (observer == null) return;
        game.getContentResolver().unregisterContentObserver(observer);
        observer = null;
        // A change still waiting is dropped; a screenshot already sending finishes.
        thread.quit();
        thread = null;
    }

    // Android tells of every change to the pictures, and of a screenshot more than once as it is saved.
    private void check() {
        long found = newest(newest, Long.MAX_VALUE);
        if (found < 0) return;
        newest = found;
        NvConnection conn = game.conn;
        if (game.connected && conn != null) send(conn, found);
    }

    /**
     * The newest screenshot after {@code after} added by {@code by}, in seconds since 1970, or -1. One still being
     * saved is not listed yet.
     */
    private long newest(long after, long by) {
        try (Cursor cursor = game.getContentResolver().query(IMAGES, new String[] {MediaStore.Images.Media._ID},
                MediaStore.Images.Media._ID + " > ? AND " + MediaStore.Images.Media.DATE_ADDED + " <= ? AND " + SCREENSHOTS,
                new String[] {Long.toString(after), Long.toString(by)}, MediaStore.Images.Media._ID + " DESC")) {
            return cursor != null && cursor.moveToFirst() ? cursor.getLong(0) : -1;
        } catch (RuntimeException e) {
            // The photos permission was taken back.
            return -1;
        }
    }

    private void send(NvConnection conn, long screenshot) {
        File staged = null;
        boolean there = false;
        sending = true;
        try {
            staged = ClipboardImages.readPng(game, ContentUris.withAppendedId(IMAGES, screenshot));
            conn.sendClipboardImage(staged);
            sent = Math.max(sent, screenshot);
            there = true;
            show(game.getString(R.string.screenshot_sent), Toast.LENGTH_SHORT);
        } catch (ClipboardImageException e) {
            LimeLog.warning("Screenshot refused: " + e.getMessage());
            show(game.getString(ClipboardImages.message(e.reason, true)), Toast.LENGTH_LONG);
        } catch (OutOfMemoryError e) {
            show(game.getString(ClipboardImages.message(ClipboardImageException.Reason.TOO_LARGE, true)), Toast.LENGTH_LONG);
        } catch (IOException | XmlPullParserException | RuntimeException e) {
            show(game.getString(R.string.stream_host_action_failed, e.getMessage()), Toast.LENGTH_LONG);
        } finally {
            if (staged != null) ClipboardImages.discard(staged);
            finished(there);
        }
    }

    // A paste waiting for the screenshot goes once it is on the PC's clipboard, and is dropped when it did not get there.
    private void finished(boolean there) {
        sending = false;
        ui.post(() -> {
            Runnable waiting = paste;
            paste = null;
            ui.removeCallbacks(dropPaste);
            if (there && waiting != null) waiting.run();
        });
    }

    // Shown over whatever app is in front: the stream may be in picture-in-picture.
    private void show(String text, int duration) {
        game.runOnUiThread(() -> {
            if (game.connected && !game.isFinishing()) game.messages.alert(text, duration);
        });
    }
}
