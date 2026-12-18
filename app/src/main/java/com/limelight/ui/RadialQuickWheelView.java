/**
 * Obsidian Ruby 8-sector radial quick wheel overlay rendered over the stream when holding Start.
 *
 * <p>Inspired by Moonlight V+'s Start-hold wheel overlay (qiin2333/moonlight-vplus, GPL-3.0).
 */
package com.limelight.ui;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.util.AttributeSet;
import android.view.MotionEvent;
import android.view.View;

import com.limelight.R;
import com.limelight.binding.input.StartRadialWheelState;

import java.util.Locale;

/**
 * Draws the 8-sector radial quick wheel, active Rubylight Ruby sector highlight, center cancel hub,
 * and 2-second cancelable disconnect confirmation countdown ring.
 */
public final class RadialQuickWheelView extends View {
    /** Touch interaction callback when a user taps a sector or cancels via touch. */
    public interface Listener {
        void onTouchSelectSector(int sectorIndex);
        void onTouchCancel();
    }

    private static final float SWEEP_DEG = 360f / StartRadialWheelState.SECTOR_COUNT;
    private static final float GAP_DEG = 2.6f;

    private final Paint scrimPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sectorFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sectorSelectedFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sectorDangerSelectedFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sectorStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint sectorAccentArcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hubFillPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hubStrokePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint countdownTrackPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint countdownArcPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint labelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint selectedLabelPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hubTitlePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint hubSubPaint = new Paint(Paint.ANTI_ALIAS_FLAG);

    private final RectF outerOval = new RectF();
    private final RectF innerOval = new RectF();
    private final RectF hubOval = new RectF();
    private final Path sectorPath = new Path();

    private final String[] labels = new String[StartRadialWheelState.SECTOR_COUNT];
    private int selectedSector = StartRadialWheelState.SECTOR_NONE;
    private boolean disconnectCountdown;
    private long disconnectRemainingMs;
    private float disconnectProgress;
    private Listener listener;

    private float centerX;
    private float centerY;
    private float outerRadius;
    private float innerRadius;
    private float hubRadius;

    public RadialQuickWheelView(Context context) {
        this(context, null);
    }

    public RadialQuickWheelView(Context context, AttributeSet attrs) {
        this(context, attrs, 0);
    }

    public RadialQuickWheelView(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        float density = context.getResources().getDisplayMetrics().density;

        scrimPaint.setColor(0x7A090B10);
        scrimPaint.setStyle(Paint.Style.FILL);

        sectorFillPaint.setColor(0xDE161922);
        sectorFillPaint.setStyle(Paint.Style.FILL);

        sectorSelectedFillPaint.setColor(0xEBCE1E49);
        sectorSelectedFillPaint.setStyle(Paint.Style.FILL);

        sectorDangerSelectedFillPaint.setColor(0xEBB51936);
        sectorDangerSelectedFillPaint.setStyle(Paint.Style.FILL);

        sectorStrokePaint.setColor(0x7043495E);
        sectorStrokePaint.setStyle(Paint.Style.STROKE);
        sectorStrokePaint.setStrokeWidth(Math.max(1f, 1.25f * density));

        sectorAccentArcPaint.setColor(0xFFFF7596);
        sectorAccentArcPaint.setStyle(Paint.Style.STROKE);
        sectorAccentArcPaint.setStrokeWidth(Math.max(2f, 3f * density));
        sectorAccentArcPaint.setStrokeCap(Paint.Cap.ROUND);

        hubFillPaint.setColor(0xEE101219);
        hubFillPaint.setStyle(Paint.Style.FILL);

        hubStrokePaint.setColor(0x99F5F7FA);
        hubStrokePaint.setStyle(Paint.Style.STROKE);
        hubStrokePaint.setStrokeWidth(Math.max(1.5f, 1.8f * density));

        countdownTrackPaint.setColor(0x44FF7596);
        countdownTrackPaint.setStyle(Paint.Style.STROKE);
        countdownTrackPaint.setStrokeWidth(Math.max(3f, 4.5f * density));

        countdownArcPaint.setColor(0xFFFF4F73);
        countdownArcPaint.setStyle(Paint.Style.STROKE);
        countdownArcPaint.setStrokeWidth(Math.max(3f, 4.5f * density));
        countdownArcPaint.setStrokeCap(Paint.Cap.ROUND);

        labelPaint.setColor(0xFFDDE2F0);
        labelPaint.setTextAlign(Paint.Align.CENTER);
        labelPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));

        selectedLabelPaint.setColor(0xFFFFFFFF);
        selectedLabelPaint.setTextAlign(Paint.Align.CENTER);
        selectedLabelPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));

        hubTitlePaint.setColor(0xFFFFFFFF);
        hubTitlePaint.setTextAlign(Paint.Align.CENTER);
        hubTitlePaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD));

        hubSubPaint.setColor(0xFFFF9FB6);
        hubSubPaint.setTextAlign(Paint.Align.CENTER);
        hubSubPaint.setTypeface(Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL));

        refreshDefaultLabels(false, false);
        setClickable(true);
        setFocusable(false);
    }

    public void setListener(Listener listener) {
        this.listener = listener;
    }

    /** Updates localized sector labels, adapting Sector 7 for DVR Save Clip vs Mic Mute. */
    public void refreshDefaultLabels(boolean dvrActive, boolean micMuted) {
        Context ctx = getContext();
        labels[0] = ctx.getString(R.string.radial_wheel_control_center);
        labels[1] = ctx.getString(R.string.radial_wheel_mouse);
        labels[2] = ctx.getString(R.string.radial_wheel_keyboard);
        labels[3] = ctx.getString(R.string.radial_wheel_hud);
        labels[4] = ctx.getString(R.string.radial_wheel_win_key);
        labels[5] = ctx.getString(R.string.radial_wheel_game_bar);
        labels[6] = dvrActive
                ? ctx.getString(R.string.radial_wheel_save_clip)
                : ctx.getString(micMuted ? R.string.radial_wheel_mic_unmute : R.string.radial_wheel_mic_mute);
        labels[7] = ctx.getString(R.string.radial_wheel_disconnect);
        invalidate();
    }

    public void setSelectedSector(int sector) {
        if (this.selectedSector != sector || this.disconnectCountdown) {
            this.selectedSector = sector;
            this.disconnectCountdown = false;
            invalidate();
        }
    }

    public void setDisconnectCountdown(boolean active, long remainingMs, float progress) {
        this.disconnectCountdown = active;
        this.disconnectRemainingMs = Math.max(0L, remainingMs);
        this.disconnectProgress = Math.max(0f, Math.min(1f, progress));
        if (active) {
            this.selectedSector = StartRadialWheelState.Sector.DISCONNECT.index;
        }
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        centerX = w * 0.5f;
        centerY = h * 0.5f;
        float density = getResources().getDisplayMetrics().density;
        float maxDiameter = Math.min(Math.min(w * 0.84f, h * 0.84f), 380f * density);
        outerRadius = Math.max(96f * density, maxDiameter * 0.5f);
        innerRadius = outerRadius * 0.42f;
        hubRadius = innerRadius * 0.88f;

        outerOval.set(centerX - outerRadius, centerY - outerRadius, centerX + outerRadius, centerY + outerRadius);
        innerOval.set(centerX - innerRadius, centerY - innerRadius, centerX + innerRadius, centerY + innerRadius);
        hubOval.set(centerX - hubRadius, centerY - hubRadius, centerX + hubRadius, centerY + hubRadius);

        float baseText = Math.max(10f * density, outerRadius * 0.082f);
        labelPaint.setTextSize(baseText);
        selectedLabelPaint.setTextSize(baseText * 1.05f);
        hubTitlePaint.setTextSize(Math.max(12f * density, outerRadius * 0.098f));
        hubSubPaint.setTextSize(Math.max(10f * density, outerRadius * 0.074f));
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        canvas.drawRect(0, 0, getWidth(), getHeight(), scrimPaint);

        if (outerRadius <= 0f) {
            return;
        }

        float textRadius = (innerRadius + outerRadius) * 0.53f;
        for (int i = 0; i < StartRadialWheelState.SECTOR_COUNT; i++) {
            // Canvas 0 deg is East (3 o'clock); North (sector 0) is -90 deg.
            float centerDeg = -90f + i * SWEEP_DEG;
            float startDeg = centerDeg - (SWEEP_DEG * 0.5f) + (GAP_DEG * 0.5f);
            float sweep = SWEEP_DEG - GAP_DEG;
            boolean selected = (i == selectedSector);
            boolean danger = (i == StartRadialWheelState.Sector.DISCONNECT.index);

            sectorPath.reset();
            sectorPath.arcTo(outerOval, startDeg, sweep, true);
            sectorPath.arcTo(innerOval, startDeg + sweep, -sweep, false);
            sectorPath.close();

            Paint fill = selected
                    ? (danger ? sectorDangerSelectedFillPaint : sectorSelectedFillPaint)
                    : sectorFillPaint;
            canvas.drawPath(sectorPath, fill);
            canvas.drawPath(sectorPath, sectorStrokePaint);

            if (selected) {
                canvas.drawArc(outerOval, startDeg + 2f, sweep - 4f, false, sectorAccentArcPaint);
            }

            double rad = Math.toRadians(centerDeg);
            float lx = centerX + (float) Math.cos(rad) * textRadius;
            float ly = centerY + (float) Math.sin(rad) * textRadius;
            drawCenteredMultiline(canvas, labels[i], lx, ly, selected ? selectedLabelPaint : labelPaint);
        }

        // Center hub
        canvas.drawCircle(centerX, centerY, hubRadius, hubFillPaint);
        if (disconnectCountdown) {
            canvas.drawOval(hubOval, countdownTrackPaint);
            float remainingSweep = 360f * (1f - disconnectProgress);
            canvas.drawArc(hubOval, -90f, remainingSweep, false, countdownArcPaint);

            String seconds = String.format(Locale.getDefault(), "%.1fs", disconnectRemainingMs / 1000f);
            drawCenteredText(canvas, seconds, centerX, centerY - hubSubPaint.getTextSize() * 0.55f, hubTitlePaint);
            drawCenteredMultiline(canvas, getContext().getString(R.string.radial_wheel_disconnect_cancel_hint),
                    centerX, centerY + hubSubPaint.getTextSize() * 0.95f, hubSubPaint);
        } else {
            hubStrokePaint.setColor(selectedSector == StartRadialWheelState.SECTOR_NONE ? 0xCCFF7596 : 0x66F5F7FA);
            canvas.drawCircle(centerX, centerY, hubRadius, hubStrokePaint);
            String title = selectedSector >= 0 && selectedSector < labels.length
                    ? labels[selectedSector]
                    : getContext().getString(R.string.radial_wheel_cancel);
            String sub = selectedSector >= 0
                    ? getContext().getString(R.string.radial_wheel_release_to_run)
                    : getContext().getString(R.string.radial_wheel_flick_hint);
            drawCenteredText(canvas, title, centerX, centerY - hubSubPaint.getTextSize() * 0.45f, hubTitlePaint);
            drawCenteredText(canvas, sub, centerX, centerY + hubSubPaint.getTextSize() * 1.15f, hubSubPaint);
        }
    }

    private static void drawCenteredText(Canvas canvas, String text, float x, float y, Paint paint) {
        if (text == null || text.isEmpty()) return;
        Paint.FontMetrics fm = paint.getFontMetrics();
        float baseline = y - (fm.ascent + fm.descent) * 0.5f;
        canvas.drawText(text, x, baseline, paint);
    }

    private static void drawCenteredMultiline(Canvas canvas, String text, float x, float y, Paint paint) {
        if (text == null || text.isEmpty()) return;
        String[] lines = text.split("\n");
        if (lines.length == 1) {
            drawCenteredText(canvas, text, x, y, paint);
            return;
        }
        float lineHeight = paint.getFontSpacing() * 0.95f;
        float startY = y - (lines.length - 1) * lineHeight * 0.5f;
        for (int i = 0; i < lines.length; i++) {
            drawCenteredText(canvas, lines[i], x, startY + i * lineHeight, paint);
        }
    }

    @Override
    public boolean onTouchEvent(MotionEvent event) {
        if (getVisibility() != VISIBLE) {
            return false;
        }
        int action = event.getActionMasked();
        if (action == MotionEvent.ACTION_DOWN) {
            if (disconnectCountdown) {
                if (listener != null) listener.onTouchCancel();
                return true;
            }
            updateTouchHighlight(event.getX(), event.getY());
            return true;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            if (!disconnectCountdown) {
                updateTouchHighlight(event.getX(), event.getY());
            }
            return true;
        }
        if (action == MotionEvent.ACTION_UP) {
            if (disconnectCountdown) {
                return true;
            }
            int hit = hitTestSector(event.getX(), event.getY());
            if (listener != null) {
                if (hit >= 0) {
                    listener.onTouchSelectSector(hit);
                } else {
                    listener.onTouchCancel();
                }
            }
            return true;
        }
        return true;
    }

    private void updateTouchHighlight(float x, float y) {
        int hit = hitTestSector(x, y);
        if (hit != selectedSector) {
            selectedSector = hit;
            invalidate();
        }
    }

    private int hitTestSector(float x, float y) {
        float dx = x - centerX;
        float dy = y - centerY;
        float dist = (float) Math.hypot(dx, dy);
        if (dist < innerRadius || dist > outerRadius * 1.15f) {
            return StartRadialWheelState.SECTOR_NONE;
        }
        return StartRadialWheelState.sectorFromVector(dx, dy);
    }
}
