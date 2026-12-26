package com.chalkak.pdf;

import android.graphics.Rect;
import android.text.Layout;
import android.view.View;
import android.view.ViewGroup;
import android.widget.HorizontalScrollView;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

import static com.chalkak.pdf.DeviceChecks.check;

/** Inspect only the scanner view tree. Never capture the screen or inspect another app. */
final class LayoutChecks {
    private final float density;
    private final String screen;
    private int targets;

    private LayoutChecks(View root, String screen) {
        this.density = root.getResources().getDisplayMetrics().density;
        this.screen = screen;
    }

    static void verify(View root, String screen) {
        LayoutChecks test = new LayoutChecks(root, screen);
        test.inspect(root, false);
        check(test.targets > 0, screen + " has no accessible action");
    }

    private void inspect(View v, boolean scrolls) {
        if (v.getVisibility() != View.VISIBLE) return;
        boolean clickable = v.isClickable() && v.isEnabled() && !(v instanceof android.widget.AbsListView);
        if (clickable) {
            targets++;
            String kind = screen + " / " + v.getClass().getSimpleName();
            check(v.getWidth() + 2 >= 48*density && v.getHeight() + 2 >= 48*density,
                    kind + " small touch area " + v.getWidth() + "x" + v.getHeight());
            boolean label = v.getContentDescription()!=null && v.getContentDescription().length()>0;
            if (v instanceof TextView) label |= ((TextView)v).getText().length()>0;
            check(label, kind + " missing accessible name");
            Rect visible = new Rect();
            boolean seen = v.getGlobalVisibleRect(visible);
            if (!scrolls) check(seen && visible.width()+3>=v.getWidth() && visible.height()+3>=v.getHeight(),
                    kind + " action clipped " + visible.width() + "x" + visible.height()
                            + " expected " + v.getWidth() + "x" + v.getHeight());
        }
        if (v instanceof TextView && (clickable || v.getParent() instanceof View && ((View)v.getParent()).isClickable())) {
            TextView text = (TextView)v;
            Layout layout = text.getLayout();
            if (layout != null && layout.getLineCount()>0 && text.getText().length()>0) {
                int last = layout.getLineCount()-1;
                check(layout.getEllipsisCount(last)==0 && layout.getLineEnd(last)>=text.length(),
                        screen + " action label truncated");
                check(layout.getLineBottom(last) <= v.getHeight()-text.getCompoundPaddingTop()
                                -text.getCompoundPaddingBottom()+3,
                        screen + " action text cropped vertically " + layout.getLineBottom(last) + "/" + v.getHeight());
            }
        }
        if (!(v instanceof ViewGroup)) return;
        ViewGroup group=(ViewGroup)v;
        List<Rect> controls=new ArrayList<>();
        for(int i=0;i<group.getChildCount();i++){
            View child=group.getChildAt(i);
            if(child.getVisibility()!=View.VISIBLE)continue;
            if(child.isClickable() && child.isEnabled()){
                Rect bounds=new Rect(child.getLeft(),child.getTop(),child.getRight(),child.getBottom());
                for(Rect previous:controls)check(!Rect.intersects(previous,bounds),screen+" overlapping controls");
                controls.add(bounds);
            }
            inspect(child,scrolls || group instanceof HorizontalScrollView || group instanceof android.widget.AbsListView);
        }
    }
}
