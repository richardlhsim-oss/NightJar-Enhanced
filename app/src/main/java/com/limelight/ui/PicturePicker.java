package com.limelight.ui;

import android.app.Activity;
import android.app.Dialog;
import android.content.ContentUris;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.provider.MediaStore;
import android.util.Size;
import android.view.View;
import android.view.ViewGroup;
import android.widget.BaseAdapter;
import android.widget.GridView;
import android.widget.ImageView;

import com.limelight.R;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * The newest pictures on the device in a grid over the stream: Android's own photo picker is another screen, which
 * would stop the stream. A tap hands that picture's uri on.
 */
public final class PicturePicker {
    private static final int RECENT = 60, THUMB_DP = 96;

    private PicturePicker() { }

    /** The permission reading pictures needs on this Android version. */
    public static String permission() {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                ? android.Manifest.permission.READ_MEDIA_IMAGES : android.Manifest.permission.READ_EXTERNAL_STORAGE;
    }

    /** The newest pictures, newest first; screenshots are among them. */
    static List<Uri> recent(Activity activity) {
        List<Uri> pictures = new ArrayList<>();
        Uri collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        try (Cursor cursor = activity.getContentResolver().query(collection, new String[] {MediaStore.Images.Media._ID},
                null, null, MediaStore.Images.Media.DATE_ADDED + " DESC")) {
            if (cursor == null) return pictures;
            while (cursor.moveToNext() && pictures.size() < RECENT) {
                pictures.add(ContentUris.withAppendedId(collection, cursor.getLong(0)));
            }
        }
        return pictures;
    }

    /** Shows the grid; {@code picked} gets the tapped picture. Returns null when there are none. */
    public static Dialog show(Activity activity, Consumer<Uri> picked) {
        List<Uri> pictures = recent(activity);
        if (pictures.isEmpty()) return null;
        int thumb = Math.round(THUMB_DP * activity.getResources().getDisplayMetrics().density);
        GridView grid = new GridView(activity);
        grid.setNumColumns(GridView.AUTO_FIT);
        grid.setColumnWidth(thumb);
        grid.setVerticalSpacing(4);
        grid.setHorizontalSpacing(4);
        grid.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        grid.setAdapter(new BaseAdapter() {
            @Override public int getCount() { return pictures.size(); }
            @Override public Object getItem(int position) { return pictures.get(position); }
            @Override public long getItemId(int position) { return position; }
            @Override public View getView(int position, View reuse, ViewGroup parent) {
                ImageView image = reuse instanceof ImageView ? (ImageView) reuse : new ImageView(activity);
                image.setLayoutParams(new GridView.LayoutParams(GridView.LayoutParams.MATCH_PARENT, thumb));
                image.setScaleType(ImageView.ScaleType.CENTER_CROP);
                image.setImageBitmap(thumbnail(activity, pictures.get(position), thumb));
                return image;
            }
        });
        androidx.appcompat.app.AlertDialog dialog = new NavigationDialogBuilder(activity)
                .setTitle(R.string.picture_picker_title)
                .setView(grid)
                .setNegativeButton(android.R.string.cancel, null)
                .create();
        grid.setOnItemClickListener((parent, view, position, id) -> {
            dialog.dismiss();
            picked.accept(pictures.get(position));
        });
        return dialog;
    }

    private static Bitmap thumbnail(Activity activity, Uri picture, int size) {
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                return activity.getContentResolver().loadThumbnail(picture, new Size(size, size), null);
            }
            return MediaStore.Images.Thumbnails.getThumbnail(activity.getContentResolver(), ContentUris.parseId(picture),
                    MediaStore.Images.Thumbnails.MINI_KIND, null);
        } catch (Exception e) {
            return null;
        }
    }
}
