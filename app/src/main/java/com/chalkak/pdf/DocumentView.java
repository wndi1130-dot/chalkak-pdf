package com.chalkak.pdf;

import android.content.Context;
import android.graphics.*;
import android.os.Bundle;
import android.view.*;
import android.view.accessibility.AccessibilityNodeInfo;

/** Live outline, non-destructive corner adjustment, and zoomable result share the same image coordinates. */
final class DocumentView extends View {
    enum Use { LIVE, CROP, PREVIEW }
    private static final int NEXT = 0x02020001, LEFT = NEXT + 1, UP = NEXT + 2, RIGHT = NEXT + 3, DOWN = NEXT + 4;
    private static final String[] NAMES = {"왼쪽 위", "오른쪽 위", "오른쪽 아래", "왼쪽 아래"};
    private final Use use;
    private final float dp;
    private final RectF box = new RectF();
    private final Paint brush = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final ScaleGestureDetector pinch;
    private final GestureDetector doubleTap;
    private Bitmap image;
    private Quad quad;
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
                zoomAt(e.getX(), e.getY(), zoom > 1 ? 1 : 2.5f);
                return true;
            }
        });
    }

    void show(Bitmap bitmap, Quad q) {
        image = bitmap;
        quad = q;
        zoom = 1;
        offsetX = offsetY = 0;
        invalidate();
    }

    void outline(Quad q) { quad = q; invalidate(); }
    Quad outline() { return quad; }
    boolean loaded() { return image != null; }

    private void zoomAt(float x, float y, float next) {
        float z = Math.max(1, Math.min(5, next));
        offsetX = (offsetX - x + getWidth() / 2f) * z / zoom + x - getWidth() / 2f;
        offsetY = (offsetY - y + getHeight() / 2f) * z / zoom + y - getHeight() / 2f;
        zoom = z;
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
        if (drag >= 0 && image != null) loupe(canvas);
    }

    private void loupe(Canvas canvas) {
        float radius = 48 * dp, x = px(drag), y = py(drag);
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
        if (use == Use.LIVE || image == null) return false;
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
                if (drag < 0) return false;
                selected = drag;
                dx = px(drag) - x;
                dy = py(drag) - y;
                break;
            case MotionEvent.ACTION_MOVE:
                if (drag >= 0) quad = quad.move(drag, (x + dx - box.left) / box.width(), (y + dy - box.top) / box.height());
                break;
            case MotionEvent.ACTION_UP:
                performClick();
                drag = -1;
                break;
            case MotionEvent.ACTION_CANCEL:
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
            String[] labels = {"다음 모서리", "왼쪽 이동", "위로 이동", "오른쪽 이동", "아래로 이동"};
            for (int i = 0; i < labels.length; i++)
                info.addAction(new AccessibilityNodeInfo.AccessibilityAction(NEXT + i, labels[i]));
        } else if (use == Use.PREVIEW) {
            info.addAction(new AccessibilityNodeInfo.AccessibilityAction(NEXT, "확대 또는 축소"));
        }
    }

    @Override public boolean performAccessibilityAction(int action, Bundle args) {
        if (use == Use.PREVIEW && action == NEXT) {
            zoomAt(getWidth()/2f, getHeight()/2f, zoom > 1 ? 1 : 2.5f);
            return true;
        }
        if (use == Use.CROP && quad != null && action >= NEXT && action <= DOWN) {
            if (action == NEXT) selected = (selected + 1) % 4;
            float x = quad.x(selected) + (action == LEFT ? -0.01f : action == RIGHT ? 0.01f : 0);
            float y = quad.y(selected) + (action == UP ? -0.01f : action == DOWN ? 0.01f : 0);
            quad = quad.move(selected, x, y);
            setContentDescription(NAMES[selected] + " 모서리, 가로 " + Math.round(quad.x(selected) * 100)
                    + " 세로 " + Math.round(quad.y(selected) * 100) + " 퍼센트");
            invalidate();
            return true;
        }
        return super.performAccessibilityAction(action, args);
    }
}
