package com.limelight.ui;

import android.app.Dialog;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;

import com.limelight.R;
import com.limelight.preferences.PreferenceConfiguration;

/**
 * The edge swipe zones of Settings > Touch &amp; keyboard > Edge swipes, measured on the device's own screen: what a
 * finger landing at a point opens, and a full-screen preview that draws them.
 */
public final class EdgeSwipeZones {
    public static final String NONE = "none";
    private static final String[] KEYS = {"list_edge_swipe_left_top", "list_edge_swipe_left_middle", "list_edge_swipe_left_bottom",
            "list_edge_swipe_right_top", "list_edge_swipe_right_middle", "list_edge_swipe_right_bottom"};
    private static final String[] DEFAULTS = {"pc_keyboard", "menu", "shortcut_bar", "brief_keyboard", "menu", "keyboard"};

    private final int width, offset, topHeight, bottomHeight;
    private final String[] actions;

    public EdgeSwipeZones(int width, int offset, int topHeight, int bottomHeight, String... actions) {
        this.width = width; this.offset = offset; this.topHeight = topHeight; this.bottomHeight = bottomHeight;
        this.actions = actions;
    }

    public static EdgeSwipeZones of(PreferenceConfiguration c) {
        return new EdgeSwipeZones(c.edgeSwipeWidth, c.edgeSwipeOffset, c.edgeSwipeTopHeight, c.edgeSwipeBottomHeight,
                c.edgeLeftTop, c.edgeLeftMiddle, c.edgeLeftBottom, c.edgeRightTop, c.edgeRightMiddle, c.edgeRightBottom);
    }

    static EdgeSwipeZones of(SharedPreferences prefs) {
        String[] actions = new String[KEYS.length];
        for (int i = 0; i < KEYS.length; i++) actions[i] = prefs.getString(KEYS[i], DEFAULTS[i]);
        return new EdgeSwipeZones(prefs.getInt("seekbar_edge_swipe_width", 12), prefs.getInt("seekbar_edge_swipe_offset", 0),
                prefs.getInt("seekbar_edge_swipe_top_height", 40), prefs.getInt("seekbar_edge_swipe_bottom_height", 40), actions);
    }

    /** The zone at (x, y) on a w by h screen, 0 to 5 (left top, middle, bottom, then right), or -1. */
    public int zoneAt(float x, float y, float w, float h) {
        float start = w * offset / 100f, end = start + w * width / 100f;
        int side = x >= start && x < end ? 0 : x <= w - start && x > w - end ? 1 : -1;
        if (side < 0) return -1;
        int row = y < h * topHeight / 100f ? 0 : y > h * (1 - bottomHeight / 100f) ? 2 : 1;
        return side * 3 + row;
    }

    /** What a swipe from (x, y) opens, or {@link #NONE}. */
    public String actionAt(float x, float y, float w, float h) {
        int zone = zoneAt(x, y, w, h);
        return zone < 0 ? NONE : actions[zone];
    }

    public static boolean isRight(int zone) { return zone >= 3; }

    /** Shows the zones over the whole screen, as the saved settings place them; a tap closes it. */
    public static void showPreview(Context context, SharedPreferences prefs) {
        EdgeSwipeZones zones = of(prefs);
        String[] names = context.getResources().getStringArray(R.array.edge_swipe_action_names);
        String[] values = context.getResources().getStringArray(R.array.edge_swipe_action_values);
        Dialog dialog = new Dialog(context, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
        View view = new View(context) {
            private final Paint fill = new Paint(), line = new Paint(), text = new Paint(Paint.ANTI_ALIAS_FLAG);
            {
                line.setStyle(Paint.Style.STROKE);
                line.setColor(Color.WHITE);
                line.setStrokeWidth(2 * getResources().getDisplayMetrics().density);
                text.setColor(Color.WHITE);
                text.setTextSize(14 * getResources().getDisplayMetrics().scaledDensity);
            }

            @Override protected void onDraw(Canvas canvas) {
                float w = getWidth(), h = getHeight();
                canvas.drawColor(0xFF101418);
                float start = w * zones.offset / 100f, end = start + w * zones.width / 100f;
                float top = h * zones.topHeight / 100f, bottom = h * (1 - zones.bottomHeight / 100f);
                float[][] rows = {{0, top}, {top, Math.max(top, bottom)}, {Math.max(top, bottom), h}};
                int[] colours = {0x664C8DFF, 0x66FFB74D, 0x6681C784};
                for (int zone = 0; zone < 6; zone++) {
                    RectF r = isRight(zone) ? new RectF(w - end, rows[zone % 3][0], w - start, rows[zone % 3][1])
                            : new RectF(start, rows[zone % 3][0], end, rows[zone % 3][1]);
                    if (r.height() <= 0) continue;
                    fill.setColor(NONE.equals(zones.actions[zone]) ? 0x33FFFFFF : colours[zone % 3]);
                    canvas.drawRect(r, fill);
                    canvas.drawRect(r, line);
                    String label = zones.actions[zone];
                    for (int i = 0; i < values.length; i++) if (values[i].equals(label)) label = names[i];
                    canvas.save();
                    canvas.clipRect(r);
                    canvas.drawText(label, r.left + 8, r.centerY(), text);
                    canvas.restore();
                }
                String hint = context.getString(R.string.edge_swipe_preview_hint);
                canvas.drawText(hint, (w - text.measureText(hint)) / 2, h / 2, text);
            }
        };
        view.setOnClickListener(v -> dialog.dismiss());
        dialog.setContentView(view);
        Window window = dialog.getWindow();
        if (window != null) window.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
        dialog.show();
    }
}
