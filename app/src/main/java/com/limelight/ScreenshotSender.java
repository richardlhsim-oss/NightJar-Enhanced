package com.limelight;

import android.content.ContentUris;
import android.database.ContentObserver;
import android.database.Cursor;
import android.net.Uri;
import android.os.Handler;
import android.os.HandlerThread;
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
 * goes to the PC's clipboard as Send picture sends one. One taken while the stream is not connected stays here.
 */
final class ScreenshotSender {
    static final String PREF = "enhanced_send_screenshots";
    private static final Uri IMAGES = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
    // Android saves screenshots in a Screenshots folder, under Pictures or DCIM.
    private static final String SCREENSHOTS = MediaStore.Images.Media.BUCKET_DISPLAY_NAME + " LIKE 'Screenshot%'";

    private final Game game;
    private HandlerThread thread;
    private ContentObserver observer;
    // The newest screenshot seen, on the thread: only a later one is sent.
    private long newest;

    ScreenshotSender(Game game) {
        this.game = game;
    }

    boolean running() {
        return observer != null;
    }

    void start() {
        if (observer != null) return;
        thread = new HandlerThread("Screenshot sender");
        thread.start();
        Handler handler = new Handler(thread.getLooper());
        handler.post(() -> newest = newestAfter(-1));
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
        long found = newestAfter(newest);
        if (found < 0) return;
        newest = found;
        NvConnection conn = game.conn;
        if (game.connected && conn != null) send(conn, ContentUris.withAppendedId(IMAGES, found));
    }

    /** The newest screenshot after {@code after}, or -1. One still being saved is not listed yet. */
    private long newestAfter(long after) {
        try (Cursor cursor = game.getContentResolver().query(IMAGES, new String[] {MediaStore.Images.Media._ID},
                MediaStore.Images.Media._ID + " > ? AND " + SCREENSHOTS, new String[] {Long.toString(after)},
                MediaStore.Images.Media._ID + " DESC")) {
            return cursor != null && cursor.moveToFirst() ? cursor.getLong(0) : -1;
        } catch (RuntimeException e) {
            // The photos permission was taken back.
            return -1;
        }
    }

    private void send(NvConnection conn, Uri screenshot) {
        File staged = null;
        try {
            staged = ClipboardImages.readPng(game, screenshot);
            conn.sendClipboardImage(staged);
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
        }
    }

    // Shown over whatever app is in front: the stream may be in picture-in-picture.
    private void show(String text, int duration) {
        game.runOnUiThread(() -> {
            if (game.connected && !game.isFinishing()) game.messages.alert(text, duration);
        });
    }
}
