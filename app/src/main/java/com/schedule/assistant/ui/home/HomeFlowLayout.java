package com.schedule.assistant.ui.home;

import android.content.Context;
import android.util.AttributeSet;
import android.view.View;
import android.view.ViewGroup;

/** 使用父布局测量时提供的可用宽度，让图例按完整项换行。 */
public class HomeFlowLayout extends ViewGroup {
    private final int spacing;

    public HomeFlowLayout(Context context, AttributeSet attrs) {
        super(context, attrs);
        spacing = Math.round(8 * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onMeasure(int widthMeasureSpec, int heightMeasureSpec) {
        int available = MeasureSpec.getMode(widthMeasureSpec) == MeasureSpec.UNSPECIFIED
                ? Integer.MAX_VALUE
                : Math.max(0, MeasureSpec.getSize(widthMeasureSpec) - getPaddingLeft() - getPaddingRight());
        int rowWidth = 0;
        int rowHeight = 0;
        int width = 0;
        int height = 0;
        int state = 0;
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child.getVisibility() == GONE) continue;
            measureChild(child, widthMeasureSpec,
                    MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            int gap = rowWidth == 0 ? 0 : spacing;
            if (rowWidth > 0 && rowWidth + gap + child.getMeasuredWidth() > available) {
                width = Math.max(width, rowWidth);
                height += rowHeight + spacing;
                rowWidth = 0;
                rowHeight = 0;
                gap = 0;
            }
            rowWidth += gap + child.getMeasuredWidth();
            rowHeight = Math.max(rowHeight, child.getMeasuredHeight());
            state = combineMeasuredStates(state, child.getMeasuredState());
        }
        width = Math.max(width, rowWidth);
        height += rowHeight;
        setMeasuredDimension(resolveSizeAndState(width + getPaddingLeft() + getPaddingRight(),
                widthMeasureSpec, state),
                resolveSizeAndState(height + getPaddingTop() + getPaddingBottom(),
                        heightMeasureSpec, state << MEASURED_HEIGHT_STATE_SHIFT));
    }

    @Override
    protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        int available = right - left - getPaddingLeft() - getPaddingRight();
        int rowStart = 0;
        int rowWidth = 0;
        int rowHeight = 0;
        int y = getPaddingTop();
        for (int i = 0; i < getChildCount(); i++) {
            View child = getChildAt(i);
            if (child.getVisibility() == GONE) continue;
            int gap = rowWidth == 0 ? 0 : spacing;
            if (rowWidth > 0 && rowWidth + gap + child.getMeasuredWidth() > available) {
                layoutRow(rowStart, i, y, rowHeight, right - left);
                y += rowHeight + spacing;
                rowStart = i;
                rowWidth = 0;
                rowHeight = 0;
                gap = 0;
            }
            rowWidth += gap + child.getMeasuredWidth();
            rowHeight = Math.max(rowHeight, child.getMeasuredHeight());
        }
        layoutRow(rowStart, getChildCount(), y, rowHeight, right - left);
    }

    private void layoutRow(int start, int end, int y, int height, int width) {
        boolean rtl = getLayoutDirection() == LAYOUT_DIRECTION_RTL;
        int x = rtl ? width - getPaddingRight() : getPaddingLeft();
        for (int i = start; i < end; i++) {
            View child = getChildAt(i);
            if (child.getVisibility() == GONE) continue;
            int childLeft = rtl ? x - child.getMeasuredWidth() : x;
            int childTop = y + (height - child.getMeasuredHeight()) / 2;
            child.layout(childLeft, childTop, childLeft + child.getMeasuredWidth(),
                    childTop + child.getMeasuredHeight());
            x += (rtl ? -1 : 1) * (child.getMeasuredWidth() + spacing);
        }
    }

    @Override
    protected LayoutParams generateDefaultLayoutParams() {
        return new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
    }
}
