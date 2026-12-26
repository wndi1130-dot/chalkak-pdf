package com.chalkak.pdf;

import android.content.Context;
import android.graphics.*;
import android.os.Bundle;
import android.view.*;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

/** Live outline, non-destructive corner adjustment, and zoomable result share the same image coordinates. */
final class DocumentView extends View {
    enum Use { LIVE, CROP, PREVIEW }
    interface Meter { boolean at(float x, float y); }
    Meter meter;
    Runnable onAdjustment;
    private boolean adjusted;
    private long showFocusUntil;
    private float focusX, focusY;
    private static final int NEXT = 0x02020001, LEFT = NEXT + 1, UP = NEXT + 2, RIGHT = NEXT + 3, DOWN = NEXT + 4;
    private static final String[] NAMES = {"왼쪽 위 모서리", "오른쪽 위 모서리", "오른쪽 아래 모서리", "왼쪽 아래 모서리", "위쪽 변", "오른쪽 변", "아래쪽 변", "왼쪽 변"};
    private final Use use;
    private final float dp;
    private final RectF box = new RectF();
    private final Paint brush = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final ScaleGestureDetector pinch;
    private final GestureDetector doubleTap;
    private Bitmap image;
    private Quad quad, dragStart;
    private int drag = -1, selected;
    private float downX, downY, dx, dy, zoom = 1;
    private float offsetX, offsetY;

    DocumentView(Context ctx, Use use) {
        super(ctx);
        this.use = use;
        dp = getResources().getDisplayMetrics().density;
        setFocusable(use != Use.LIVE);
        setImportantForAccessibility(use == Use.LIVE ? IMPORTANT_FOR_ACCESSIBILITY_NO : IMPORTANT_FOR_ACCESSIBILITY_YES);
        setContentDescription(use == Use.CROP ? "문서 테두리. 왼쪽 위 모서리" : "스캔 미리보기. 두 번 눌러 확대");
        pinch = new ScaleGestureDetector(ctx, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override public boolean onScale(ScaleGestureDetector detector) {
                zoomAt(detector.getFocusX(), detector.getFocusY(), zoom * detector.getScaleFactor());
                return true;
            }
        });
        doubleTap = new GestureDetector(ctx, new GestureDetector.SimpleOnGestureListener() {
            @Override public boolean onDown(MotionEvent e) { return true; }
            @Override public boolean onDoubleTap(MotionEvent e) {
                zoomAt(e.getX(), e.getY(), quickZoom());
                return true;
            }
        });
    }

    void show(Bitmap bitmap, Quad q) {
        image = bitmap;
        quad = q;
        zoom = 1;
        offsetX = offsetY = 0;
        describe();
        invalidate();
    }

    /** PREVIEW announces the current zoom state so double tap intent stays discoverable. */
    private void describe() {
        if (use != Use.PREVIEW) return;
        String text = zoom > 1.01f ? "확대됨. 두 번 눌러 원래 크기" : "스캔 미리보기. 두 번 눌러 확대";
        CharSequence current = getContentDescription();
        if (current == null || !text.contentEquals(current)) setContentDescription(text);
    }

    void outline(Quad q) { quad = q; adjusted = false; invalidate(); }
    boolean adjusted() { return adjusted; }

    private void manualEdit() {
        adjusted = true;
        if (onAdjustment != null) onAdjustment.run();
    }
    Quad outline() { return quad; }
    boolean loaded() { return image != null; }

    private float quickZoom() {
        if (zoom > 1) return 1;
        fit();
        float fillWidth = (getWidth() - 16 * dp) / Math.max(1, box.width());
        return Math.min(12, Math.max(2.5f, fillWidth));
    }

    private void zoomAt(float x, float y, float next) {
        float z = Math.max(1, Math.min(12, next));
        offsetX = (offsetX - x + getWidth() / 2f) * z / zoom + x - getWidth() / 2f;
        offsetY = (offsetY - y + getHeight() / 2f) * z / zoom + y - getHeight() / 2f;
        zoom = z;
        describe();
        invalidate();
    }

    private void fit() {
        if (image == null) { box.set(0, 0, getWidth(), getHeight()); return; }
        float edge = use == Use.CROP ? 23 * dp : 8 * dp;
        float scale = Math.max(0.01f, Math.min((getWidth() - 2 * edge) / image.getWidth(),
                (getHeight() - 2 * edge) / image.getHeight())) * zoom;
        float w = image.getWidth() * scale, h = image.getHeight() * scale;
        float maxX = Math.max(0, (w - getWidth()) / 2), maxY = Math.max(0, (h - getHeight()) / 2);
        offsetX = Math.max(-maxX, Math.min(maxX, offsetX));
        offsetY = Math.max(-maxY, Math.min(maxY, offsetY));
        float left = (getWidth() - w) / 2 + offsetX, top = (getHeight() - h) / 2 + offsetY;
        box.set(left, top, left + w, top + h);
    }

    private float px(int i) { return box.left + box.width() * quad.x(i); }
    private float py(int i) { return box.top + box.height() * quad.y(i); }

    private float hx(int i) { return i < 4 ? px(i) : (px(i-4) + px((i-3) & 3)) / 2; }
    private float hy(int i) { return i < 4 ? py(i) : (py(i-4) + py((i-3) & 3)) / 2; }

    private void thirds(Canvas c) {
        for (int j = 0; j < 2; j++) for (int k = 1; k < 3; k++) {
            float t = k / 3f;
            int a = j, b = j+1, d = (j+3) & 3, e = j+2;
            float x1 = px(a)*(1-t) + px(b)*t, y1 = py(a)*(1-t) + py(b)*t;
            float x2 = px(d)*(1-t) + px(e)*t, y2 = py(d)*(1-t) + py(e)*t;
            stroke(0x54000000, 1.5f);
            c.drawLine(x1,y1,x2,y2,brush);
            stroke(0xaaffffff, .65f);
            c.drawLine(x1,y1,x2,y2,brush);
        }
    }

    private void stroke(int color, float width) {
        brush.setStyle(Paint.Style.STROKE);
        brush.setColor(color);
        brush.setStrokeWidth(width * dp);
        brush.setStrokeCap(Paint.Cap.ROUND);
        brush.setStrokeJoin(Paint.Join.ROUND);
    }

    @Override protected void onDraw(Canvas canvas) {
        fit();
        brush.setColor(Color.WHITE);
        brush.setStyle(Paint.Style.FILL);
        if (image != null) canvas.drawBitmap(image, null, box, brush);
        if (use == Use.PREVIEW) return;
        if (use == Use.LIVE && android.os.SystemClock.elapsedRealtime() < showFocusUntil) {
            stroke(Ui.INK, 4);
            canvas.drawCircle(focusX, focusY, 23*dp, brush);
            stroke(Ui.MINT, 2);
            canvas.drawCircle(focusX, focusY, 23*dp, brush);
            brush.setStyle(Paint.Style.FILL);
        }
        if (quad == null) {
            if (use == Use.LIVE) {
                float inset = 24 * dp;
                Path marks = new Path();
                for (int i = 0; i < 4; i++) {
                    boolean right = i == 1 || i == 2, bottom = i >= 2;
                    float x = right ? getWidth() - inset : inset, y = bottom ? getHeight() - inset : inset;
                    marks.moveTo(x + (right ? -24 : 24) * dp, y);
                    marks.lineTo(x, y);
                    marks.lineTo(x, y + (bottom ? -24 : 24) * dp);
                }
                stroke(0x77071822, 4); canvas.drawPath(marks, brush);
                stroke(0xeaffffff, 2); canvas.drawPath(marks, brush);
            }
            return;
        }
        Path edge = new Path();
        edge.moveTo(px(0), py(0));
        for (int i = 1; i < 4; i++) edge.lineTo(px(i), py(i));
        edge.close();
        if (use == Use.CROP) {
            Path outside = new Path(edge);
            outside.addRect(box, Path.Direction.CW);
            outside.setFillType(Path.FillType.EVEN_ODD);
            brush.setColor(0x9605131c);
            canvas.drawPath(outside, brush);
            if (drag >= 0) thirds(canvas);
        } else {
            brush.setColor(0x1a3deeb6);
            canvas.drawPath(edge, brush);
        }
        stroke(0x99051a22, 4);
        canvas.drawPath(edge, brush);
        stroke(Ui.MINT, 2.2f);
        canvas.drawPath(edge, brush);
        for (int i = 0; i < 4; i++) {
            brush.setStyle(Paint.Style.FILL);
            brush.setColor(Ui.INK);
            float radius = use == Use.CROP ? (drag == i ? 13 : 9) * dp : 4 * dp;
            canvas.drawCircle(px(i), py(i), radius + 1.5f * dp, brush);
            brush.setColor(Ui.MINT);
            canvas.drawCircle(px(i), py(i), radius, brush);
            if (use == Use.CROP) {
                brush.setColor(Ui.INK);
                canvas.drawCircle(px(i), py(i), 2.5f * dp, brush);
            }
        }
        if (use == Use.CROP) for (int i = 0; i < 4; i++) {
            int next = (i + 1) & 3;
            float sx = px(next)-px(i), sy = py(next)-py(i);
            float length = (float) Math.hypot(sx, sy);
            if (length < 66*dp) continue;
            float cx = hx(i+4), cy = hy(i+4);
            float vx = sx * 10*dp / length, vy = sy * 10*dp / length;
            stroke(Ui.INK, 7);
            canvas.drawLine(cx-vx, cy-vy, cx+vx, cy+vy, brush);
            stroke(drag == i+4 ? Color.WHITE : Ui.MINT, 4.5f);
            canvas.drawLine(cx-vx, cy-vy, cx+vx, cy+vy, brush);
        }
        if (drag >= 0 && image != null) loupe(canvas);
    }

    private void loupe(Canvas canvas) {
        float radius = 48 * dp, x = hx(drag), y = hy(drag);
        float cx = Math.min(getWidth() - radius - 4 * dp, Math.max(radius + 4 * dp, x));
        float cy = y > 132 * dp ? y - 78 * dp : y + 88 * dp;
        Path lens = new Path();
        lens.addCircle(cx, cy, radius, Path.Direction.CW);
        canvas.save();
        canvas.clipPath(lens);
        canvas.drawColor(Ui.BG);
        canvas.translate(cx, cy);
        canvas.scale(2.5f, 2.5f);
        canvas.translate(-x, -y);
        brush.setColor(Color.WHITE);
        canvas.drawBitmap(image, null, box, brush);
        canvas.restore();
        stroke(Ui.MINT, 2);
        canvas.drawPath(lens, brush);
        for (int color : new int[]{Ui.INK, Ui.MINT}) {
            stroke(color, color == Ui.INK ? 3 : 1.3f);
            canvas.drawLine(cx-12*dp,cy,cx+12*dp,cy,brush);
            canvas.drawLine(cx,cy-12*dp,cx,cy+12*dp,brush);
        }
    }

    @Override public boolean onTouchEvent(MotionEvent e) {
        if (use == Use.LIVE) {
            if (meter == null) return false;
            if (e.getActionMasked() == MotionEvent.ACTION_UP && getWidth() > 0 && getHeight() > 0) {
                performClick();
                if (meter.at(e.getX()/getWidth(), e.getY()/getHeight())) {
                    focusX = e.getX();
                    focusY = e.getY();
                    showFocusUntil = android.os.SystemClock.elapsedRealtime() + 950;
                    invalidate();
                    postInvalidateDelayed(970);
                }
            }
            return true;
        }
        if (image == null) return false;
        float x = e.getX(), y = e.getY();
        if (use == Use.PREVIEW) {
            pinch.onTouchEvent(e);
            doubleTap.onTouchEvent(e);
            if (e.getActionMasked() == MotionEvent.ACTION_MOVE && e.getPointerCount() == 1 && !pinch.isInProgress()) {
                offsetX += x - downX; offsetY += y - downY;
                invalidate();
            }
            if (e.getActionMasked() == MotionEvent.ACTION_POINTER_UP && e.getActionIndex() == 0
                    && e.getPointerCount() > 1) {
                x = e.getX(1);
                y = e.getY(1);
            }
            downX = x; downY = y;
            return true;
        }
        if (quad == null) return false;
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                fit();
                double distance = 38 * dp;
                for (int i = 0; i < 4; i++) {
                    double d = Math.hypot(px(i) - x, py(i) - y);
                    if (d < distance) { distance = d; drag = i; }
                }
                for (int i = 0; i < 4; i++) {
                    int next = (i+1) & 3;
                    if (Math.hypot(px(next)-px(i),py(next)-py(i)) < 66*dp) continue;
                    double d = Math.hypot(hx(i+4)-x,hy(i+4)-y);
                    if (d < Math.min(distance, 29*dp)) { distance = d; drag = i+4; }
                }
                if (drag < 0) return false;
                selected = drag;
                dragStart = quad;
                downX = x;
                downY = y;
                dx = hx(drag) - x;
                dy = hy(drag) - y;
                break;
            case MotionEvent.ACTION_MOVE:
                if (drag >= 4) {
                    int side = drag - 4, next = (side + 1) & 3;
                    float nx = (dragStart.y(side) - dragStart.y(next)) * box.height();
                    float ny = (dragStart.x(next) - dragStart.x(side)) * box.width();
                    float factor = ((x-downX)*nx + (y-downY)*ny) / Math.max(1, nx*nx + ny*ny);
                    quad = dragStart.moveEdge(side, nx*factor / box.width(), ny*factor / box.height());
                } else if (drag >= 0) {
                    quad = quad.move(drag, (x + dx - box.left) / box.width(), (y + dy - box.top) / box.height());
                }
                break;
            case MotionEvent.ACTION_UP:
                if (dragStart != null && !dragStart.equals(quad)) manualEdit();
                performClick();
                drag = -1;
                break;
            case MotionEvent.ACTION_CANCEL:
                if (dragStart != null) quad = dragStart;
                drag = -1;
                break;
            default: break;
        }
        invalidate();
        return true;
    }

    @Override public boolean performClick() { return super.performClick(); }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
        super.onInitializeAccessibilityNodeInfo(info);
        if (use == Use.CROP) {
            String[] labels = {"다음 조절점", "왼쪽 이동", "위로 이동", "오른쪽 이동", "아래로 이동"};
            for (int i = 0; i < labels.length; i++)
                info.addAction(new AccessibilityNodeInfo.AccessibilityAction(NEXT + i, labels[i]));
        } else if (use == Use.PREVIEW) {
            info.addAction(new AccessibilityNodeInfo.AccessibilityAction(NEXT, "확대 또는 축소"));
            if (zoom > 1.01f) {
                String[] labels = {"왼쪽으로 이동", "위로 이동", "오른쪽으로 이동", "아래로 이동"};
                for (int i = 0; i < labels.length; i++)
                    info.addAction(new AccessibilityNodeInfo.AccessibilityAction(LEFT + i, labels[i]));
            }
        }
    }

    @Override public boolean performAccessibilityAction(int action, Bundle args) {
        if (use == Use.PREVIEW && action == NEXT) {
            zoomAt(getWidth()/2f, getHeight()/2f, quickZoom());
            return true;
        }
        if (use == Use.PREVIEW && zoom > 1.01f && action >= LEFT && action <= DOWN) {
            float stepX = getWidth() * 0.5f, stepY = getHeight() * 0.5f;
            if (action == LEFT) offsetX += stepX;
            else if (action == RIGHT) offsetX -= stepX;
            else if (action == UP) offsetY += stepY;
            else offsetY -= stepY;
            fit();
            invalidate();
            return true;
        }
        if (use == Use.CROP && quad != null && action >= NEXT && action <= DOWN) {
            if (action == NEXT) selected = (selected + 1) % 8;
            float x = action == LEFT ? -0.01f : action == RIGHT ? 0.01f : 0;
            float y = action == UP ? -0.01f : action == DOWN ? 0.01f : 0;
            if (selected < 4) quad = quad.move(selected, quad.x(selected)+x, quad.y(selected)+y);
            else quad = quad.moveEdge(selected-4, x, y);
            if (action != NEXT) manualEdit();
            fit();
            setContentDescription(NAMES[selected] + ", 가로 " + Math.round(100*(hx(selected)-box.left)/box.width())
                    + " 세로 " + Math.round(100*(hy(selected)-box.top)/box.height()) + " 퍼센트");
            sendAccessibilityEvent(AccessibilityEvent.TYPE_VIEW_SELECTED);
            invalidate();
            return true;
        }
        return super.performAccessibilityAction(action, args);
    }
}
