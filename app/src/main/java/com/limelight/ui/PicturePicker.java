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

    // Android 14 and later: "Select photos" grants only the chosen ones, through this permission.
    private static final String USER_SELECTED = "android.permission.READ_MEDIA_VISUAL_USER_SELECTED";

    /** The permissions reading pictures asks for on this Android version. */
    public static String[] permissions() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            return new String[] {android.Manifest.permission.READ_MEDIA_IMAGES, USER_SELECTED};
        }
        return new String[] {Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                ? android.Manifest.permission.READ_MEDIA_IMAGES : android.Manifest.permission.READ_EXTERNAL_STORAGE};
    }

    private static boolean granted(Activity activity, String permission) {
        return activity.checkSelfPermission(permission) == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    /** Whether some pictures, all or only the chosen ones, may be read. */
    public static boolean canRead(Activity activity) {
        for (String permission : permissions()) if (granted(activity, permission)) return true;
        return false;
    }

    /** Whether every picture may be read, so new screenshots too, as Send screenshots needs. */
    public static boolean canReadAll(Activity activity) {
        return granted(activity, Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU
                ? android.Manifest.permission.READ_MEDIA_IMAGES : android.Manifest.permission.READ_EXTERNAL_STORAGE);
    }

    /** Only the pictures chosen in Android's "Select photos" may be read: the grid offers to choose others. */
    static boolean limited(Activity activity) {
        return Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE
                && !granted(activity, android.Manifest.permission.READ_MEDIA_IMAGES) && granted(activity, USER_SELECTED);
    }

    /** A folder of pictures: Camera, Screenshots, Download and so on; a null id is every folder. */
    static final class Folder {
        final String id, name;
        Folder(String id, String name) { this.id = id; this.name = name; }
        @Override public String toString() { return name; }
    }

    /** The folders holding pictures, the one with the newest picture first, after All pictures. */
    static List<Folder> folders(Activity activity, String all) {
        List<Folder> folders = new ArrayList<>();
        folders.add(new Folder(null, all));
        java.util.Set<String> seen = new java.util.HashSet<>();
        try (Cursor cursor = activity.getContentResolver().query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
                new String[] {MediaStore.Images.Media.BUCKET_ID, MediaStore.Images.Media.BUCKET_DISPLAY_NAME},
                null, null, MediaStore.Images.Media.DATE_ADDED + " DESC")) {
            if (cursor == null) return folders;
            while (cursor.moveToNext()) {
                String id = cursor.getString(0);
                if (id == null || !seen.add(id)) continue;
                String name = cursor.getString(1);
                folders.add(new Folder(id, name != null ? name : id));
            }
        }
        return folders;
    }

    /** The newest pictures in a folder (null: in any), newest first; screenshots are among them. */
    static List<Uri> recent(Activity activity, String folder) {
        List<Uri> pictures = new ArrayList<>();
        Uri collection = MediaStore.Images.Media.EXTERNAL_CONTENT_URI;
        try (Cursor cursor = activity.getContentResolver().query(collection, new String[] {MediaStore.Images.Media._ID},
                folder == null ? null : MediaStore.Images.Media.BUCKET_ID + " = ?",
                folder == null ? null : new String[] {folder}, MediaStore.Images.Media.DATE_ADDED + " DESC")) {
            if (cursor == null) return pictures;
            while (cursor.moveToNext() && pictures.size() < RECENT) {
                pictures.add(ContentUris.withAppendedId(collection, cursor.getLong(0)));
            }
        }
        return pictures;
    }

    /**
     * Shows the grid with a folder chooser above it; {@code picked} gets the tapped picture. With only chosen
     * pictures allowed, a button asks Android again so others can be chosen. Returns null when there are none.
     */
    public static Dialog show(Activity activity, Consumer<Uri> picked, Runnable chooseOthers) {
        List<Uri> pictures = new ArrayList<>(recent(activity, null));
        boolean limited = limited(activity);
        if (pictures.isEmpty() && !limited) return null;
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
        BaseAdapter adapter = (BaseAdapter) grid.getAdapter();
        android.widget.Spinner folderChoice = new android.widget.Spinner(activity);
        android.widget.ArrayAdapter<Folder> folderItems = new android.widget.ArrayAdapter<>(activity,
                android.R.layout.simple_spinner_item, folders(activity, activity.getString(R.string.picture_picker_all)));
        folderItems.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        folderChoice.setAdapter(folderItems);
        folderChoice.setOnItemSelectedListener(new android.widget.AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(android.widget.AdapterView<?> parent, View view, int position, long id) {
                pictures.clear();
                pictures.addAll(recent(activity, folderItems.getItem(position).id));
                adapter.notifyDataSetChanged();
            }
            @Override public void onNothingSelected(android.widget.AdapterView<?> parent) { }
        });
        android.widget.LinearLayout content = new android.widget.LinearLayout(activity);
        content.setOrientation(android.widget.LinearLayout.VERTICAL);
        content.addView(folderChoice);
        // A grid measures one row when left to wrap its content: it gets most of the screen's height.
        content.addView(grid, new android.widget.LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT,
                Math.round(activity.getResources().getDisplayMetrics().heightPixels * 0.6f)));
        NavigationDialogBuilder builder = new NavigationDialogBuilder(activity);
        builder.setTitle(R.string.picture_picker_title)
                .setView(content)
                .setNegativeButton(android.R.string.cancel, null);
        if (limited) builder.setNeutralButton(R.string.picture_picker_choose_others, (d, which) -> chooseOthers.run());
        androidx.appcompat.app.AlertDialog dialog = builder.create();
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
