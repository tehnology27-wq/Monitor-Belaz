package ru.monitor.belaz;

import android.app.AlertDialog;
import android.content.Context;
import android.content.DialogInterface;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.view.inputmethod.EditorInfo;
import android.widget.EditText;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Виджеты, повторяющие внешний вид компонентов Delphi (VCL) исходной программы.
 * Все размеры - в "пикселях формы" исходной программы; масштабирует ZoomFrame.
 */
final class Ui {
    private Ui() {}

    static final int WHITE = 0xFFFFFFFF;
    static final int SHADOW = 0xFFA0A0A0;
    static final int DARK = 0xFF696969;
    static final int LIGHT = 0xFFE3E3E3;
    static final int FACE = 0xFFF0F0F0;
    static final int BLACK = 0xFF000000;

    // ------------------------------------------------------------ helpers

    static Typeface typeface(String ff, boolean bold, boolean italic) {
        String f = ff == null ? "" : ff.toLowerCase();
        Typeface base;
        if (f.contains("times") || f.contains("palatino") || f.contains("georgia")) {
            base = Typeface.SERIF;
        } else if (f.contains("courier") || f.contains("lcd") || f.contains("consol")) {
            base = Typeface.MONOSPACE;
        } else {
            base = Typeface.SANS_SERIF;
        }
        int st = (bold ? Typeface.BOLD : 0) | (italic ? Typeface.ITALIC : 0);
        return Typeface.create(base, st);
    }

    static Paint newPaint(int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        return p;
    }

    static Paint textPaint(float fs, String ff, boolean bold, boolean italic) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTextSize(fs);
        p.setTypeface(typeface(ff, bold, italic));
        return p;
    }

    static float lum(int c) {
        float r = (c >> 16) & 0xFF;
        float g = (c >> 8) & 0xFF;
        float b = c & 0xFF;
        return (0.299f * r + 0.587f * g + 0.114f * b) / 255f;
    }

    /** Если цвет текста почти сливается с фоном - берём белый/чёрный. */
    static int readable(int fg, int bg) {
        if (Math.abs(lum(fg) - lum(bg)) < 0.35f) {
            return lum(bg) < 0.5f ? WHITE : BLACK;
        }
        return fg;
    }

    /** Рамка 3D: kind 1 - выпуклая, 2 - вдавленная, w - толщина. */
    static void bevel(Canvas c, Paint p, float l, float t, float r, float b, int kind, int w) {
        if (kind == 0 || w <= 0) return;
        int hi = kind == 1 ? WHITE : SHADOW;
        int lo = kind == 1 ? SHADOW : WHITE;
        p.setStyle(Paint.Style.FILL);
        p.setColor(lo);
        c.drawRect(l, b - w, r, b, p);
        c.drawRect(r - w, t, r, b, p);
        p.setColor(hi);
        c.drawRect(l, t, r, t + w, p);
        c.drawRect(l, t, l + w, b, p);
    }

    /** Текст (допускает \n) внутри прямоугольника: al 0 - слева, 1 - справа, 2 - по центру; по вертикали - центр. */
    static void drawText(Canvas c, Paint p, String s, float l, float t, float r, float b, int al) {
        if (s == null || s.length() == 0) return;
        String[] lines = s.split("\n", -1);
        Paint.FontMetrics fm = p.getFontMetrics();
        float lh = fm.descent - fm.ascent;
        float total = lh * lines.length;
        float y = (t + b) / 2f - total / 2f - fm.ascent;
        for (String ln0 : lines) {
            String ln = ln0.replace("\r", "");
            float w = p.measureText(ln);
            float x;
            if (al == 1) x = r - w;
            else if (al == 2) x = (l + r) / 2f - w / 2f;
            else x = l;
            c.drawText(ln, x, y, p);
            y += lh;
        }
    }

    // ------------------------------------------------------------ container

    /** Контейнер с абсолютным позиционированием (как у форм Delphi). */
    static class Abs extends ViewGroup {
        static class LP extends ViewGroup.LayoutParams {
            int x;
            int y;

            LP(int x, int y, int w, int h) {
                super(w, h);
                this.x = x;
                this.y = y;
            }
        }

        Abs(Context c) {
            super(c);
            setWillNotDraw(false);
        }

        @Override
        protected boolean checkLayoutParams(ViewGroup.LayoutParams p) {
            return p instanceof LP;
        }

        @Override
        protected ViewGroup.LayoutParams generateDefaultLayoutParams() {
            return new LP(0, 0, 10, 10);
        }

        @Override
        protected ViewGroup.LayoutParams generateLayoutParams(ViewGroup.LayoutParams p) {
            return new LP(0, 0, p.width, p.height);
        }

        @Override
        protected void onMeasure(int wms, int hms) {
            for (int i = 0; i < getChildCount(); i++) {
                View ch = getChildAt(i);
                ViewGroup.LayoutParams lp = ch.getLayoutParams();
                ch.measure(MeasureSpec.makeMeasureSpec(Math.max(lp.width, 0), MeasureSpec.EXACTLY),
                        MeasureSpec.makeMeasureSpec(Math.max(lp.height, 0), MeasureSpec.EXACTLY));
            }
            setMeasuredDimension(MeasureSpec.getSize(wms), MeasureSpec.getSize(hms));
        }

        @Override
        protected void onLayout(boolean changed, int l, int t, int r, int b) {
            for (int i = 0; i < getChildCount(); i++) {
                View ch = getChildAt(i);
                LP lp = (LP) ch.getLayoutParams();
                ch.layout(lp.x, lp.y, lp.x + lp.width, lp.y + lp.height);
            }
        }
    }

    // ------------------------------------------------------------ panel

    static class PanelV extends Abs {
        int bg = FACE;
        int bi = 0;
        int bo = 1;
        int bw = 1;
        int fg = BLACK;
        int al = 2;
        String text = "";
        final Paint fill = newPaint(FACE);
        final Paint edge = newPaint(0);
        Paint tp = textPaint(11, "MS Sans Serif", false, false);

        PanelV(Context c) {
            super(c);
        }

        void setFont(float fs, String ff, boolean bold, boolean italic) {
            tp = textPaint(fs, ff, bold, italic);
            invalidate();
        }

        void setText(String s) {
            if (s == null) s = "";
            if (!s.equals(text)) {
                text = s;
                invalidate();
            }
        }

        void setFg(int c) {
            if (fg != c) {
                fg = c;
                invalidate();
            }
        }

        void setBg(int c) {
            if (bg != c) {
                bg = c;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth();
            int h = getHeight();
            fill.setColor(bg);
            c.drawRect(0, 0, w, h, fill);
            float in = 0;
            if (bo != 0) {
                bevel(c, edge, 0, 0, w, h, bo, bw);
                in = bw;
            }
            if (bi != 0) {
                bevel(c, edge, in, in, w - in, h - in, bi, bw);
                in += bw;
            }
            if (text.length() > 0) {
                tp.setColor(readable(fg, bg));
                drawText(c, tp, text, in + 2, in, w - in - 2, h - in, al);
            }
        }
    }

    // ------------------------------------------------------------ label

    static class LabelV extends View {
        String text = "";
        int fg = BLACK;
        int bg = 0;
        boolean hasBg = false;
        int al = 0;
        final Paint fill = newPaint(0);
        Paint tp = textPaint(11, "MS Sans Serif", false, false);

        LabelV(Context c) {
            super(c);
        }

        void setFont(float fs, String ff, boolean bold, boolean italic) {
            tp = textPaint(fs, ff, bold, italic);
        }

        void setText(String s) {
            if (s == null) s = "";
            if (!s.equals(text)) {
                text = s;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            if (hasBg) {
                fill.setColor(bg);
                c.drawRect(0, 0, getWidth(), getHeight(), fill);
            }
            tp.setColor(hasBg ? readable(fg, bg) : fg);
            drawText(c, tp, text, 0, 0, getWidth(), getHeight(), al);
        }
    }

    static class AngleV extends View {
        String text = "";
        int fg = BLACK;
        int al = 2;
        Paint tp = textPaint(11, "MS Sans Serif", false, false);

        AngleV(Context c) {
            super(c);
        }

        @Override
        protected void onDraw(Canvas c) {
            tp.setColor(fg);
            c.save();
            c.translate(0, getHeight());
            c.rotate(-90);
            drawText(c, tp, text, 0, 0, getHeight(), getWidth(), al);
            c.restore();
        }
    }

    // ------------------------------------------------------------ edit

    static class SunkenDrawable extends Drawable {
        final int bg;
        final Paint p = newPaint(0);

        SunkenDrawable(int bg) {
            this.bg = bg;
        }

        @Override
        public void draw(Canvas c) {
            int w = getBounds().width();
            int h = getBounds().height();
            p.setStyle(Paint.Style.FILL);
            p.setColor(bg);
            c.drawRect(0, 0, w, h, p);
            bevel(c, p, 0, 0, w, h, 2, 1);
            p.setColor(DARK);
            c.drawRect(1, 1, w - 1, 2, p);
            c.drawRect(1, 1, 2, h - 1, p);
            p.setColor(LIGHT);
            c.drawRect(1, h - 2, w - 1, h - 1, p);
            c.drawRect(w - 2, 1, w - 1, h - 1, p);
        }

        @Override
        public void setAlpha(int a) {
        }

        @Override
        public void setColorFilter(ColorFilter cf) {
        }

        @Override
        public int getOpacity() {
            return PixelFormat.OPAQUE;
        }
    }

    static class EditV extends EditText {
        EditV(Context c, int bg, int fg, float fs, String ff, boolean bold, boolean italic) {
            super(c);
            setBackground(new SunkenDrawable(bg));
            setPadding(3, 0, 3, 0);
            setSingleLine(true);
            setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
            setIncludeFontPadding(false);
            setMinHeight(0);
            setMinimumHeight(0);
            setMinWidth(0);
            setMinimumWidth(0);
            setTextColor(fg);
            setTextSize(TypedValue.COMPLEX_UNIT_PX, fs);
            setTypeface(typeface(ff, bold, italic));
            setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI | EditorInfo.IME_ACTION_DONE);
        }

        /** Поле только для показа значений. */
        void makeReadOnly() {
            setFocusable(false);
            setFocusableInTouchMode(false);
            setCursorVisible(false);
            setLongClickable(false);
        }

        void put(String s) {
            if (s == null) s = "";
            if (!s.contentEquals(getText())) setText(s);
        }
    }

    // ------------------------------------------------------------ combo

    interface ComboCb {
        void changed(ComboV v);
    }

    static class ComboV extends View {
        final List<String> items = new ArrayList<String>();
        String text = "";
        int bg = WHITE;
        int fg = BLACK;
        Paint tp = textPaint(11, "MS Sans Serif", false, false);
        final Paint p = newPaint(0);
        ComboCb cb;

        ComboV(Context c) {
            super(c);
            setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    showList();
                }
            });
        }

        void setItems(List<String> l) {
            items.clear();
            items.addAll(l);
        }

        void setText(String s) {
            text = s == null ? "" : s;
            invalidate();
        }

        String getText() {
            return text;
        }

        /** Подпись без номера: "05 nU" -> "nU". */
        String name() {
            int i = text.indexOf(' ');
            return i >= 0 ? text.substring(i + 1).trim() : text.trim();
        }

        /** Номер в начале подписи: "05 nU" -> 5, иначе -1. */
        int number() {
            int i = 0;
            while (i < text.length() && Character.isDigit(text.charAt(i))) i++;
            if (i == 0) return -1;
            try {
                return Integer.parseInt(text.substring(0, i));
            } catch (NumberFormatException e) {
                return -1;
            }
        }

        void showList() {
            if (!isEnabled() || items.isEmpty()) return;
            final String[] arr = items.toArray(new String[0]);
            new AlertDialog.Builder(getContext())
                    .setItems(arr, new DialogInterface.OnClickListener() {
                        @Override
                        public void onClick(DialogInterface d, int which) {
                            setText(arr[which]);
                            if (cb != null) cb.changed(ComboV.this);
                        }
                    })
                    .show();
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth();
            int h = getHeight();
            p.setStyle(Paint.Style.FILL);
            p.setColor(bg);
            c.drawRect(0, 0, w, h, p);
            bevel(c, p, 0, 0, w, h, 2, 1);
            p.setColor(DARK);
            c.drawRect(1, 1, w - 1, 2, p);
            c.drawRect(1, 1, 2, h - 1, p);
            float bw = Math.min(17, w / 3f);
            p.setColor(FACE);
            c.drawRect(w - bw - 2, 2, w - 2, h - 2, p);
            bevel(c, p, w - bw - 2, 2, w - 2, h - 2, 1, 2);
            Path tri = new Path();
            float cx = w - bw / 2f - 2;
            float cy = h / 2f;
            tri.moveTo(cx - 4, cy - 2);
            tri.lineTo(cx + 4, cy - 2);
            tri.lineTo(cx, cy + 2);
            tri.close();
            p.setColor(BLACK);
            c.drawPath(tri, p);
            tp.setColor(fg);
            drawText(c, tp, text, 4, 0, w - bw - 4, h, 0);
        }
    }

    // ------------------------------------------------------------ button

    static class BtnV extends View {
        String text = "";
        int bg = FACE;
        int fg = BLACK;
        int progress = -1;
        boolean down = false;
        Paint tp = textPaint(11, "MS Sans Serif", true, false);
        final Paint p = newPaint(0);

        BtnV(Context c) {
            super(c);
        }

        void setFont(float fs, String ff, boolean bold, boolean italic) {
            tp = textPaint(fs, ff, bold, italic);
        }

        void setText(String s) {
            text = s == null ? "" : s;
            invalidate();
        }

        void setBg(int c) {
            if (bg != c) {
                bg = c;
                invalidate();
            }
        }

        /** Показывает кнопку как строку состояния: зелёная заливка прогресса 0..100; -1 - обычная кнопка. */
        void setProgress(int pct) {
            int v = pct < 0 ? -1 : Math.max(0, Math.min(100, pct));
            if (progress != v) {
                progress = v;
                invalidate();
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (!isEnabled()) {
                return e.getActionMasked() == MotionEvent.ACTION_DOWN && isClickable() ? true : false;
            }
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    down = true;
                    invalidate();
                    return true;
                case MotionEvent.ACTION_MOVE:
                    boolean in = e.getX() >= 0 && e.getY() >= 0 && e.getX() <= getWidth() && e.getY() <= getHeight();
                    if (in != down) {
                        down = in;
                        invalidate();
                    }
                    return true;
                case MotionEvent.ACTION_UP:
                    boolean fire = down;
                    down = false;
                    invalidate();
                    if (fire) performClick();
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    down = false;
                    invalidate();
                    return true;
                default:
                    return true;
            }
        }

        @Override
        public boolean performClick() {
            return super.performClick();
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth();
            int h = getHeight();
            p.setStyle(Paint.Style.FILL);
            p.setColor(bg);
            c.drawRect(0, 0, w, h, p);
            if (progress >= 0) {
                p.setColor(0xFF00C000);
                c.drawRect(0, 0, w * progress / 100f, h, p);
            }
            int k = down ? 2 : 1;
            bevel(c, p, 0, 0, w, h, k, 1);
            if (h >= 18) bevel(c, p, 1, 1, w - 1, h - 1, k, 1);
            tp.setColor(progress >= 0 ? WHITE : readable(fg, bg));
            int o = down ? 1 : 0;
            drawText(c, tp, text, 2 + o, o, w - 2 + o, h + o, 2);
        }
    }

    // ------------------------------------------------------------ LED

    static class LedV extends View {
        boolean on = false;
        int offColor = 0xFF004000;
        int onColor = 0xFF00FF00;
        boolean square = false;
        final Paint p = newPaint(0);

        LedV(Context c) {
            super(c);
        }

        void setOn(boolean v) {
            if (on != v) {
                on = v;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            float w = getWidth();
            float h = getHeight();
            p.setStyle(Paint.Style.FILL);
            p.setColor(on ? onColor : offColor);
            if (square) {
                c.drawRect(1, 1, w - 1, h - 1, p);
            } else {
                c.drawRoundRect(1, 1, w - 1, h - 1, Math.min(w, h) / 2f, Math.min(w, h) / 2f, p);
            }
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.5f);
            p.setColor(0xFF404040);
            if (square) {
                c.drawRect(1, 1, w - 1, h - 1, p);
            } else {
                c.drawRoundRect(1, 1, w - 1, h - 1, Math.min(w, h) / 2f, Math.min(w, h) / 2f, p);
            }
            if (on) {
                p.setStyle(Paint.Style.FILL);
                p.setColor(0x80FFFFFF);
                c.drawCircle(w * 0.35f, h * 0.35f, Math.min(w, h) * 0.12f, p);
            }
            p.setStyle(Paint.Style.FILL);
        }
    }

    // ------------------------------------------------------------ progress

    static class ProgV extends View {
        int percent = 0;
        String text = "";
        int bg = BLACK;
        int fg = WHITE;
        Paint tp = textPaint(11, "MS Sans Serif", false, false);
        final Paint p = newPaint(0);

        ProgV(Context c) {
            super(c);
        }

        void set(int pct, String txt) {
            int v = Math.max(0, Math.min(100, pct));
            if (v != percent || !txt.equals(text)) {
                percent = v;
                text = txt;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth();
            int h = getHeight();
            p.setStyle(Paint.Style.FILL);
            p.setColor(bg);
            c.drawRect(0, 0, w, h, p);
            p.setColor(0xFF00C000);
            c.drawRect(0, 0, w * percent / 100f, h, p);
            bevel(c, p, 0, 0, w, h, 2, 1);
            tp.setColor(WHITE);
            drawText(c, tp, text.length() > 0 ? text : (percent + "%"), 0, 0, w, h, 2);
        }
    }

    // ------------------------------------------------------------ slider / spin

    interface SliderCb {
        void changed(SliderV s, int value);
    }

    static class SliderV extends View {
        int min = 0;
        int max = 100;
        int inc = 1;
        int value = 0;
        SliderCb cb;
        final Paint p = newPaint(0);

        SliderV(Context c) {
            super(c);
        }

        void setValue(int v) {
            v = Math.max(min, Math.min(max, v));
            if (v != value) {
                value = v;
                invalidate();
            }
        }

        private float pad() {
            return 10f;
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (!isEnabled()) return true;
            if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN || a == MotionEvent.ACTION_MOVE) {
                float h = getHeight() - 2 * pad();
                float f = 1f - (e.getY() - pad()) / h;
                f = Math.max(0f, Math.min(1f, f));
                int v = min + Math.round(f * (max - min));
                int step = Math.max(1, inc / 10);
                v = Math.round(v / (float) step) * step;
                setValue(v);
                if (cb != null) cb.changed(this, value);
            }
            return true;
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth();
            int h = getHeight();
            p.setStyle(Paint.Style.FILL);
            p.setColor(FACE);
            c.drawRect(0, 0, w, h, p);
            float cx = w / 2f;
            p.setColor(0xFF808080);
            c.drawRect(cx - 2, pad(), cx + 2, h - pad(), p);
            bevel(c, p, cx - 2, pad(), cx + 2, h - pad(), 2, 1);
            float f = max == min ? 0 : (value - min) / (float) (max - min);
            float y = pad() + (1f - f) * (h - 2 * pad());
            p.setColor(isEnabled() ? 0xFFD4D0C8 : 0xFFC0C0C0);
            c.drawRect(cx - 12, y - 6, cx + 12, y + 6, p);
            bevel(c, p, cx - 12, y - 6, cx + 12, y + 6, 1, 1);
            p.setColor(BLACK);
            c.drawRect(cx - 8, y - 0.5f, cx + 8, y + 0.5f, p);
        }
    }

    interface SpinCb {
        void step(SpinV s, int dir);
    }

    static class SpinV extends View {
        SpinCb cb;
        final Paint p = newPaint(0);

        SpinV(Context c) {
            super(c);
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            if (!isEnabled()) return true;
            if (e.getActionMasked() == MotionEvent.ACTION_DOWN) {
                int dir = e.getY() < getHeight() / 2f ? 1 : -1;
                if (cb != null) cb.step(this, dir);
            }
            return true;
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth();
            int h = getHeight();
            p.setStyle(Paint.Style.FILL);
            p.setColor(FACE);
            c.drawRect(0, 0, w, h, p);
            bevel(c, p, 0, 0, w, h / 2f, 1, 1);
            bevel(c, p, 0, h / 2f, w, h, 1, 1);
            p.setColor(isEnabled() ? BLACK : 0xFF808080);
            Path up = new Path();
            up.moveTo(w / 2f - 4, h / 4f + 2);
            up.lineTo(w / 2f + 4, h / 4f + 2);
            up.lineTo(w / 2f, h / 4f - 2);
            up.close();
            c.drawPath(up, p);
            Path dn = new Path();
            dn.moveTo(w / 2f - 4, h * 3f / 4f - 2);
            dn.lineTo(w / 2f + 4, h * 3f / 4f - 2);
            dn.lineTo(w / 2f, h * 3f / 4f + 2);
            dn.close();
            c.drawPath(dn, p);
        }
    }

    // ------------------------------------------------------------ tables / lists

    static abstract class ScrollV extends View {
        float off = 0;
        float lastY;
        float downX, downY;
        boolean scrolling;
        final int touchSlop;
        boolean stick = true;

        ScrollV(Context c) {
            super(c);
            touchSlop = ViewConfiguration.get(c).getScaledTouchSlop();
        }

        abstract int contentHeight();

        float maxOff() {
            return Math.max(0, contentHeight() - getHeight());
        }

        /** Можно ли прокрутить по вертикали в направлении direction (>0 - вниз по содержимому). */
        boolean canScrollBy(int direction) {
            if (maxOff() <= 0) return false;
            return direction > 0 ? off < maxOff() - 0.5f : off > 0.5f;
        }

        void scrollEnd() {
            off = maxOff();
            invalidate();
        }

        /** Прокрутить содержимое на dy пикселей (dy > 0 - палец вниз, содержимое вверх). */
        void scrollByPx(float dy) {
            off = Math.max(0, Math.min(maxOff(), off - dy));
            stick = off >= maxOff() - 1;
            invalidate();
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    lastY = e.getY();
                    downX = e.getX();
                    downY = e.getY();
                    scrolling = false;
                    // не перехватываем у родителя сразу: горизонтальный жест (сдвиг формы)
                    // должен остаться доступным, а вертикальный захватываем после порога
                    return true;
                case MotionEvent.ACTION_MOVE:
                    if (!scrolling) {
                        float dx = e.getX() - downX;
                        float dy = e.getY() - downY;
                        if (Math.abs(dy) <= touchSlop || Math.abs(dy) <= Math.abs(dx)) return true;
                        scrolling = true;
                        lastY = downY;
                        if (getParent() != null) getParent().requestDisallowInterceptTouchEvent(true);
                    }
                    off -= (e.getY() - lastY);
                    lastY = e.getY();
                    off = Math.max(0, Math.min(maxOff(), off));
                    stick = off >= maxOff() - 1;
                    invalidate();
                    return true;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    scrolling = false;
                    return true;
                default:
                    return true;
            }
        }
    }

    static class GridV extends ScrollV {
        int[] cols = new int[]{64, 64, 64, 64, 64};
        String[] heads = new String[0];
        List<String[]> rows = new ArrayList<String[]>();
        int rh = 15;
        int fixedBg = 0xFFD4D0C8;
        int fg = BLACK;
        Paint tp = textPaint(11, "MS Sans Serif", true, false);
        final Paint p = newPaint(0);
        float hOff = 0;
        private float lastGX;
        private float lastGY;

        GridV(Context c) {
            super(c);
        }

        void setRows(List<String[]> r) {
            rows = r;
            if (stick) off = maxOff();
            invalidate();
        }

        /** Ширины столбцов - по самому широкому содержимому каждой колонки (текст без сокращений). */
        void setRowsAuto(List<String[]> r) {
            rows = r;
            int ncol = heads.length;
            for (String[] row : rows) ncol = Math.max(ncol, row.length);
            cols = new int[Math.max(1, ncol)];
            for (int k = 0; k < cols.length; k++) {
                float mx = 0;
                if (k < heads.length && heads[k] != null) mx = Math.max(mx, tp.measureText(heads[k]));
                for (String[] row : rows) {
                    if (k < row.length && row[k] != null) mx = Math.max(mx, tp.measureText(row[k]));
                }
                cols[k] = Math.max(48, (int) Math.ceil(mx) + 10);
            }
            hOff = 0;
            if (stick) off = maxOff();
            invalidate();
        }

        int totalColsWidth() {
            int t = 0;
            for (int c : cols) t += c;
            return t;
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                lastGX = e.getX();
                lastGY = e.getY();
                if (totalColsWidth() > getWidth() && getParent() != null) {
                    getParent().requestDisallowInterceptTouchEvent(true);
                }
            } else if (a == MotionEvent.ACTION_MOVE) {
                float dx = e.getX() - lastGX;
                float dy = e.getY() - lastGY;
                lastGX = e.getX();
                lastGY = e.getY();
                if (Math.abs(dx) > Math.abs(dy) && totalColsWidth() > getWidth()) {
                    hOff -= dx;
                    float mx = Math.max(0, totalColsWidth() - getWidth());
                    hOff = Math.max(0, Math.min(mx, hOff));
                    lastY = e.getY();
                    invalidate();
                    return true;
                }
            }
            return super.onTouchEvent(e);
        }

        @Override
        int contentHeight() {
            return (rows.size() + 1) * rh;
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth();
            int h = getHeight();
            p.setStyle(Paint.Style.FILL);
            p.setColor(WHITE);
            c.drawRect(0, 0, w, h, p);
            int first = (int) (off / rh);
            int n = h / rh + 2;
            tp.setColor(fg);
            for (int i = 0; i < n; i++) {
                int ri = first + i - 0;
                float y = ri * rh - off;
                if (ri < 0) continue;
                String[] cells;
                if (ri == 0) {
                    cells = heads;
                } else if (ri - 1 < rows.size()) {
                    cells = rows.get(ri - 1);
                } else {
                    break;
                }
                // Пустая таблица растягивается на всю ширину окна; полная - по содержимому,
                // видимая часть - в пределах окна, остальное - горизонтальной прокруткой (hOff).
                float stretch = 1f;
                int totW = totalColsWidth();
                if (rows.isEmpty() && totW > 0 && totW < w) stretch = (float) w / totW;
                float x = rows.isEmpty() ? 0 : -hOff;
                for (int k = 0; k < cols.length; k++) {
                    float cw2 = cols[k] * stretch;
                    if (x + cw2 >= 0 && x <= w) {
                        p.setColor(ri == 0 ? fixedBg : WHITE);
                        c.drawRect(x, y, x + cw2, y + rh, p);
                        p.setColor(0xFFC0C0C0);
                        c.drawRect(x + cw2 - 1, y, x + cw2, y + rh, p);
                        c.drawRect(x, y + rh - 1, x + cw2, y + rh, p);
                        if (k < cells.length) {
                            c.save();
                            c.clipRect(x, y, x + cw2, y + rh);
                            drawText(c, tp, cells[k], x + 3, y, x + cw2 - 3, y + rh, 0);
                            c.restore();
                        }
                    }
                    x += cw2;
                }
            }
            bevel(c, p, 0, 0, w, h, 2, 1);
        }
    }

    /**
     * Столб живых графиков: чёрная линия на белом поле; вертикальная шкала адаптивная -
     * по текущим данным каждого графика, с округлённым диапазоном, а график занимает не более
     * 75% высоты поля (с учётом толщины линии) и центрируется по вертикали.
     * Поле графика 176 px (в 4 раза выше прежних 44 px). Наименование и пояснение выводятся
     * одной полупрозрачной строкой в левом верхнем углу поля; поля всех графиков выровнены
     * по одной вертикали по левому краю чёрного фона строки заголовка. Вертикальная прокрутка - перетаскиванием.
     */
    static class GraphStackV extends ScrollV {
        static final int GRAPH_H = 176;      // было 44 px, увеличено в 4 раза
        static final int HEADER_H = 30;      // заголовок группы графиков (не график)
        static final int MAX_POINTS = 120;   // на экране не больше 120 отчётов (точек) на график
        String[] labels = new String[0];
        String[] titles = new String[0];
        String[] descTexts = new String[0];
        boolean[] headerRows = new boolean[0];
        int[] rowTops = new int[0];
        int[] rowHeights = new int[0];
        int totalH = 0;
        final List<List<Double>> data = new ArrayList<List<Double>>();
        int rowH = GRAPH_H + 8;              // поле графика + отступы по 4 px
        final Paint borderP = newPaint(0xFF909090);
        final Paint lineP = newPaint(BLACK);
        final Paint fillP = newPaint(WHITE);
        final Paint headerBgP = newPaint(0xFFD4D0C8);
        final Paint headerTp = textPaint(13, "MS Sans Serif", true, false);
        final Paint cursorP = newPaint(0xFF0000FF);
        final Paint valBoxP = newPaint(0xFF0000FF);
        final Paint valTp = textPaint(11, "MS Sans Serif", true, false);
        final Paint noteP = textPaint(12, "MS Sans Serif", false, false);
        Paint tp1 = textPaint(12, "MS Sans Serif", true, false);
        Paint tp2 = textPaint(11, "MS Sans Serif", false, false);
        String[] emptyNotes = new String[0];   // пояснение в поле графика, пока по каналу нет точек
        // выбранная вертикальная линия (общая для всех графиков), -1 - не выбрана
        int selSlot = -1;
        boolean lockCursor = false;
        private float tapDownX, tapDownY;
        private boolean tapMoved;

        GraphStackV(Context c) {
            super(c);
            lineP.setStyle(Paint.Style.STROKE);
            lineP.setStrokeWidth(2f);
            borderP.setStyle(Paint.Style.STROKE);
            borderP.setStrokeWidth(1f);
            cursorP.setStyle(Paint.Style.STROKE);
            cursorP.setStrokeWidth(1.5f);
            valBoxP.setStyle(Paint.Style.FILL);
            valTp.setColor(0xFFFFFF00);
            // Надписи на поле графика - полупрозрачным шрифтом в левом верхнем углу.
            tp1.setColor(0x99000000);
            tp2.setColor(0x99000000);
            noteP.setColor(0xFF808080);
            noteP.setTextAlign(Paint.Align.CENTER);
            headerTp.setColor(0xFF000080);
        }

        /** Пояснение в поле графика, пока в нём нет точек (например, канал отсутствует в CAN). */
        void setEmptyNotes(String[] notes) {
            emptyNotes = notes == null ? new String[0] : notes;
            invalidate();
        }

        /** Показать готовую матрицу файла массива [120][20]: по столбцу канала - 120 точек. */
        void setMatrix(double[][] m) {
            if (m == null) return;
            synchronized (data) {
                for (int c = 0; c < data.size(); c++) {
                    List<Double> b = data.get(c);
                    b.clear();
                    if (c < headerRows.length && headerRows[c]) continue;
                    int lim = Math.min(MAX_POINTS, m.length);
                    for (int r = 0; r < lim; r++) {
                        double[] row = m[r];
                        if (row != null && c < row.length) b.add(row[c]);
                    }
                }
            }
            off = 0;
            selSlot = -1;
            invalidate();
        }

        /** Копия накопленных кривых всех строк (для сохранения массивов в файл). */
        List<List<Double>> snapshotData() {
            List<List<Double>> out = new ArrayList<List<Double>>();
            synchronized (data) {
                for (List<Double> b : data) out.add(new ArrayList<Double>(b));
            }
            return out;
        }

        /** Загрузить сохранённую серию в строку графика (доп. листы файла массива). */
        void setRowSeries(int ch, List<Double> values) {
            if (ch < 0 || ch >= data.size()) return;
            if (ch < headerRows.length && headerRows[ch]) return;
            synchronized (data) {
                List<Double> b = data.get(ch);
                b.clear();
                if (values != null) {
                    int lim = Math.min(MAX_POINTS, values.size());
                    for (int i = 0; i < lim; i++) {
                        Double v = values.get(i);
                        if (v != null) b.add(v);
                    }
                }
            }
            invalidate();
        }

        void setLabels(String[] l) {
            setLabels(l, null);
        }

        /** Строки графика и заголовков групп; заголовки не участвуют в данных и выборе курсора. */
        void setLabels(String[] l, boolean[] headers) {
            labels = l == null ? new String[0] : l;
            int n = labels.length;
            headerRows = new boolean[n];
            if (headers != null) System.arraycopy(headers, 0, headerRows, 0, Math.min(n, headers.length));
            titles = new String[n];
            descTexts = new String[n];
            rowTops = new int[n];
            rowHeights = new int[n];
            totalH = 0;
            for (int i = 0; i < n; i++) {
                rowTops[i] = totalH;
                rowHeights[i] = headerRows[i] ? HEADER_H : rowH;
                totalH += rowHeights[i];
                String[] parts = labels[i].split("\n", -1);
                titles[i] = parts[0];
                if (!headerRows[i] && parts.length > 1 && parts[1].trim().length() > 0) {
                    descTexts[i] = parts[1].trim();
                } else {
                    descTexts[i] = "";
                }
            }
            data.clear();
            for (int i = 0; i < n; i++) data.add(new ArrayList<Double>());
            invalidate();
        }

        void push(int ch, double v) {
            if (ch < 0 || ch >= data.size()) return;
            if (ch < headerRows.length && headerRows[ch]) return;
            synchronized (data) {
                List<Double> b = data.get(ch);
                b.add(v);
                while (b.size() > MAX_POINTS) b.remove(0);
            }
            postInvalidate();
        }

        /** Очистить накопленные кривые (перед новым нажатием «Старт»). */
        void clear() {
            synchronized (data) {
                for (List<Double> b : data) b.clear();
            }
            off = 0;
            selSlot = -1;
            invalidate();
        }

        /** Перевод миллиметров экрана в координаты формы (с учётом масштаба ZoomFrame). */
        private float mmToLocal(float mm) {
            float px = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_MM, mm,
                    getResources().getDisplayMetrics());
            float k = 1f;
            ViewParent p = getParent();
            while (p instanceof View) {
                k *= ((View) p).getScaleX();
                p = p.getParent();
            }
            if (k <= 0.0001f) k = 1f;
            return px / k;
        }

        /** Левый край поля графика совпадает с левым краем контейнера (выровнен по левому краю чёрного фона строки заголовка). */
        private float graphX() {
            return 0f;
        }

        /** Адаптивный диапазон вертикальной шкалы: округляет вверх до удобной ступени,
         *  чтобы данные вместе с толщиной линии занимали не более 75% высоты поля. */
        private static double niceScaleRange(double minRange) {
            if (!(minRange > 0.0) || Double.isInfinite(minRange)) return minRange;
            double exp = Math.floor(Math.log10(minRange));
            double base = Math.pow(10.0, exp);
            double f = minRange / base;
            double[] steps = {1.0, 1.25, 1.5, 1.75, 2.0, 2.5, 3.0, 4.0, 5.0, 6.0, 8.0, 10.0};
            for (double k : steps) {
                if (f <= k + 1e-9) return k * base;
            }
            return 10.0 * base;
        }

        private float graphW(int w) {
            return graphW(w, graphX());
        }

        private float graphW(int w, float gx) {
            float gw = w - gx - 6;
            if (gw < 10) gw = Math.max(10, w - gx - 2);
            return gw;
        }

        /** Фиксация вертикальной линии: при включении нажатия на график не сдвигают линию. */
        void setLockCursor(boolean v) {
            lockCursor = v;
        }

        /** Нажатие на поле графика (не прокрутка): выбрать точку для вертикальной линии. */
        private void selectAt(float x, float y) {
            if (lockCursor && selSlot >= 0) return;
            float gx = graphX();
            float gw = graphW(getWidth());
            if (x < gx - 2 || x > gx + gw + 2) return;
            float yy = y + off;
            int row = -1;
            for (int i = 0; i < labels.length; i++) {
                if (yy >= rowTops[i] && yy < rowTops[i] + rowHeights[i]) {
                    row = i;
                    break;
                }
            }
            if (row < 0 || headerRows[row]) return;
            float localY = yy - rowTops[row];
            if (localY < 4 || localY > 4 + GRAPH_H) return;
            float t = (x - gx) / Math.max(1f, gw - 1f);
            t = Math.max(0f, Math.min(1f, t));
            selSlot = Math.round(t * (MAX_POINTS - 1));
            invalidate();
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                tapDownX = e.getX();
                tapDownY = e.getY();
                tapMoved = false;
            } else if (a == MotionEvent.ACTION_MOVE) {
                float dx = e.getX() - tapDownX;
                float dy = e.getY() - tapDownY;
                if (dx * dx + dy * dy > touchSlop * touchSlop) tapMoved = true;
            }
            boolean r = super.onTouchEvent(e);
            if (a == MotionEvent.ACTION_UP && !tapMoved) selectAt(e.getX(), e.getY());
            return r;
        }

        @Override
        int contentHeight() {
            return totalH;
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth();
            int h = getHeight();
            // Клипуем прокручиваемое содержимое строго по области графиков: верхняя часть
            // страницы (кнопки, фиксация, «Старт») остаётся на месте и не перекрывается.
            c.save();
            c.clipRect(0, 0, w, h);
            p_fill(c, w, h);
            float gx = graphX();
            float gw = graphW(w, gx);
            float valGap = selSlot >= 0 ? mmToLocal(3f) : 0f;
            float valBelowLabel = selSlot >= 0 ? mmToLocal(2f) : 0f;
            for (int i = 0; i < labels.length; i++) {
                float y = rowTops[i] - off;
                float rh = rowHeights[i];
                if (y > h) break;
                if (y + rh < 0) continue;
                if (headerRows[i]) {
                    c.drawRect(0, y, w, y + rh, headerBgP);
                    borderP.setColor(0xFF909090);
                    c.drawLine(0, y, w, y, borderP);
                    c.drawLine(0, y + rh, w, y + rh, borderP);
                    drawText(c, headerTp, titles[i], gx, y, w - 6, y + rh, 0);
                    continue;
                }
                // область графика: одна высота (176 px) и одна левая граница для всех строк
                float gt = y + 4;
                float gh = GRAPH_H;
                fillP.setColor(WHITE);
                c.drawRect(gx, gt, gx + gw, gt + gh, fillP);
                borderP.setColor(0xFF909090);
                c.drawRect(gx, gt, gx + gw, gt + gh, borderP);
                List<Double> b = null;
                synchronized (data) {
                    if (i < data.size()) b = new ArrayList<Double>(data.get(i));
                }
                double mn = Double.POSITIVE_INFINITY, mx = Double.NEGATIVE_INFINITY;
                boolean hasData = false;
                if (b != null) {
                    for (double v : b) {
                        if (Double.isNaN(v) || Double.isInfinite(v)) continue;
                        if (v < mn) mn = v;
                        if (mx < v) mx = v;
                        hasData = true;
                    }
                }
                // Предел высоты графика - 75% поля с учётом толщины линии.
                float maxPlotH = Math.max(1f, gh * 0.75f - lineP.getStrokeWidth());
                float centerY = gt + gh / 2f;
                if (b != null && b.size() >= 2 && hasData) {
                    // адаптивная шкала по текущим данным; старые точки вытесняются слева
                    boolean flat = mx <= mn;
                    double scaleMid = (mx + mn) / 2.0;
                    double scaleRange = flat ? 0.0
                            : niceScaleRange((mx - mn) * gh / maxPlotH);
                    float yLo = centerY - maxPlotH / 2f;
                    float yHi = centerY + maxPlotH / 2f;
                    Path path = new Path();
                    boolean started = false;
                    for (int k = 0; k < b.size(); k++) {
                        float px = gx + (gw - 1) * k / (float) (MAX_POINTS - 1);
                        double v = b.get(k);
                        if (Double.isNaN(v) || Double.isInfinite(v)) {
                            started = false;
                            continue;
                        }
                        float yy;
                        if (flat) {
                            yy = centerY;
                        } else {
                            yy = (float) (centerY - (v - scaleMid) / scaleRange * gh);
                            if (yy < yLo) yy = yLo;
                            if (yy > yHi) yy = yHi;
                        }
                        if (!started) {
                            path.moveTo(px, yy);
                            started = true;
                        } else {
                            path.lineTo(px, yy);
                        }
                    }
                    lineP.setColor(BLACK);
                    c.drawPath(path, lineP);
                } else if (b == null || b.isEmpty()) {
                    String note = i < emptyNotes.length ? emptyNotes[i] : null;
                    if (note != null && note.length() > 0) {
                        float nx = gx + gw / 2f;
                        Paint.FontMetrics fm = noteP.getFontMetrics();
                        float ny = gt + gh / 2f - (fm.ascent + fm.descent) / 2f;
                        c.drawText(note, nx, ny, noteP);
                    }
                }
                drawGraphLabel(c, gx, gt, gw, gh, i);
                if (selSlot >= 0) {
                    float vx = gx + (gw - 1) * selSlot / (float) (MAX_POINTS - 1);
                    c.drawLine(vx, gt, vx, gt + gh, cursorP);
                    String txt = b != null && selSlot < b.size()
                            ? String.format(Locale.US, "%.2f", b.get(selSlot)) : "\u2014";
                    float bw = valTp.measureText(txt) + 8;
                    if (bw < 18) bw = 18;
                    float bh = 15;
                    // прямоугольник со значением - справа от вертикальной линии с зазором 3 мм
                    float bx = vx + valGap;
                    if (bx + bw > gx + gw) bx = vx - valGap - bw;
                    if (bx < gx) bx = gx;
                    if (bx + bw > gx + gw) bx = gx + gw - bw;
                    // прямоугольник со значением - ниже надписи на поле графика с отступом 2 мм
                    float by = graphLabelBottom(gt) + valBelowLabel;
                    if (by + bh > gt + gh - 1f) by = Math.max(gt + 1f, gt + gh - 1f - bh);
                    c.drawRect(bx, by, bx + bw, by + bh, valBoxP);
                    drawText(c, valTp, txt, bx, by, bx + bw, by + bh, 2);
                }
            }
            c.restore();
        }

        private float graphLabelBaseline(float gt) {
            Paint.FontMetrics fm1 = tp1.getFontMetrics();
            Paint.FontMetrics fm2 = tp2.getFontMetrics();
            return gt + 3f - Math.min(fm1.ascent, fm2.ascent);
        }

        private float graphLabelBottom(float gt) {
            Paint.FontMetrics fm1 = tp1.getFontMetrics();
            Paint.FontMetrics fm2 = tp2.getFontMetrics();
            return graphLabelBaseline(gt) + Math.max(fm1.descent, fm2.descent);
        }

        /** Наименование и пояснение - на поле графика в левом верхнем углу одной строкой. */
        private void drawGraphLabel(Canvas c, float gx, float gt, float gw, float gh, int row) {
            if (row < 0 || row >= titles.length) return;
            String title = titles[row] == null ? "" : titles[row];
            String desc = row < descTexts.length && descTexts[row] != null ? descTexts[row] : "";
            float baseline = graphLabelBaseline(gt);
            float x = gx + 4f;
            c.save();
            c.clipRect(gx + 1f, gt + 1f, gx + gw - 1f, gt + gh - 1f);
            c.drawText(title, x, baseline, tp1);
            if (desc.length() > 0) {
                c.drawText(desc, x + tp1.measureText(title) + 6f, baseline, tp2);
            }
            c.restore();
        }

        private void p_fill(Canvas c, int w, int h) {
            fillP.setColor(0xFFFFFFE1);
            c.drawRect(0, 0, w, h, fillP);
        }
    }

    interface ListSelCb {
        void selected(int index);
    }

    static class ListV extends ScrollV {
        final List<String> lines = new ArrayList<String>();
        int rh = 13;
        int fg = BLACK;
        int sel = -1;
        ListSelCb selCb;
        private float downX;
        private float downY;
        Paint tp = textPaint(11, "MS Sans Serif", false, false);
        final Paint p = newPaint(0);

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) {
                downX = e.getX();
                downY = e.getY();
            } else if (a == MotionEvent.ACTION_UP) {
                float dx = e.getX() - downX;
                float dy = e.getY() - downY;
                if (dx * dx + dy * dy < 24 * 24 && selCb != null) {
                    int row = (int) ((e.getY() + off) / rh);
                    if (row >= 0 && row < lines.size()) {
                        sel = row;
                        invalidate();
                        selCb.selected(row);
                        return true;
                    }
                }
            }
            return super.onTouchEvent(e);
        }

        ListV(Context c) {
            super(c);
        }

        void add(String s) {
            lines.add(s);
            while (lines.size() > 300) lines.remove(0);
            if (stick) off = maxOff();
            invalidate();
        }

        void clear() {
            lines.clear();
            off = 0;
            sel = -1;
            invalidate();
        }

        @Override
        int contentHeight() {
            return lines.size() * rh;
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth();
            int h = getHeight();
            p.setStyle(Paint.Style.FILL);
            p.setColor(WHITE);
            c.drawRect(0, 0, w, h, p);
            tp.setColor(fg);
            int first = (int) (off / rh);
            for (int i = first; i < lines.size(); i++) {
                float y = i * rh - off;
                if (y > h) break;
                if (i == sel) {
                    p.setColor(0xFFBDD7EE);
                    c.drawRect(0, y, w, Math.min(h, y + rh), p);
                }
                drawText(c, tp, lines.get(i), 3, y, w - 3, y + rh, 0);
            }
            bevel(c, p, 0, 0, w, h, 2, 1);
        }
    }

    // ------------------------------------------------------------ misc

    static class ShapeV extends View {
        int fill = 0xFFC0C0C0;
        int pen = 0xFF808080;
        final Paint p = newPaint(0);

        ShapeV(Context c) {
            super(c);
        }

        @Override
        protected void onDraw(Canvas c) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(fill);
            c.drawRect(0, 0, getWidth(), getHeight(), p);
            p.setColor(pen);
            c.drawRect(0, 0, getWidth(), 1, p);
            c.drawRect(0, getHeight() - 1, getWidth(), getHeight(), p);
            c.drawRect(0, 0, 1, getHeight(), p);
            c.drawRect(getWidth() - 1, 0, getWidth(), getHeight(), p);
        }
    }

    static class BevelV extends View {
        final Paint p = newPaint(SHADOW);

        BevelV(Context c) {
            super(c);
        }

        @Override
        protected void onDraw(Canvas c) {
            p.setColor(SHADOW);
            c.drawRect(0, getHeight() - 2, getWidth(), getHeight() - 1, p);
            p.setColor(WHITE);
            c.drawRect(0, getHeight() - 1, getWidth(), getHeight(), p);
        }
    }

    static class GroupV extends Abs {
        String text = "";
        int bg = WHITE;
        int fg = 0xFF000080;
        Paint tp = textPaint(13, "Times New Roman", true, false);
        final Paint p = newPaint(0);

        GroupV(Context c) {
            super(c);
        }

        @Override
        protected void onDraw(Canvas c) {
            int w = getWidth();
            int h = getHeight();
            p.setStyle(Paint.Style.FILL);
            p.setColor(bg);
            c.drawRect(0, 0, w, h, p);
            bevel(c, p, 0, 0, w, h, 1, 2);
            bevel(c, p, 2, 2, w - 2, h - 2, 2, 1);
            tp.setColor(fg);
            drawText(c, tp, text, 6, 4, w - 6, 20, 0);
        }
    }

    /** Переключатель с галочкой (флажок) и пояснением справа в одну строку. */
    static class CheckV extends View {
        String text = "";
        boolean checked = false;
        int fg = BLACK;
        Paint tp = textPaint(11, "MS Sans Serif", false, false);
        final Paint p = newPaint(0);

        CheckV(Context c) {
            super(c);
            setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    setChecked(!checked);
                }
            });
        }

        void setChecked(boolean v) {
            if (checked != v) {
                checked = v;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            float cy = getHeight() / 2f;
            float bs = 14;
            float bx = 3;
            float by = cy - bs / 2f;
            p.setStyle(Paint.Style.FILL);
            p.setColor(WHITE);
            c.drawRect(bx, by, bx + bs, by + bs, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.5f);
            p.setColor(0xFF606060);
            c.drawRect(bx, by, bx + bs, by + bs, p);
            if (checked) {
                p.setColor(BLACK);
                p.setStrokeWidth(2f);
                Path ck = new Path();
                ck.moveTo(bx + 3, cy);
                ck.lineTo(bx + 6, cy + 3);
                ck.lineTo(bx + 11, cy - 4);
                c.drawPath(ck, p);
            }
            p.setStyle(Paint.Style.FILL);
            tp.setColor(fg);
            drawText(c, tp, text, 22, 0, getWidth(), getHeight(), 0);
        }
    }

    static class RadioV extends View {
        String text = "";
        boolean checked = false;
        int fg = BLACK;
        Paint tp = textPaint(11, "MS Sans Serif", false, false);
        final Paint p = newPaint(0);

        RadioV(Context c) {
            super(c);
            setOnClickListener(new View.OnClickListener() {
                @Override
                public void onClick(View v) {
                    select();
                }
            });
        }

        void select() {
            ViewGroup par = (ViewGroup) getParent();
            if (par != null) {
                for (int i = 0; i < par.getChildCount(); i++) {
                    View s = par.getChildAt(i);
                    if (s instanceof RadioV && s != this) ((RadioV) s).setChecked(false);
                }
            }
            setChecked(true);
        }

        void setChecked(boolean v) {
            if (checked != v) {
                checked = v;
                invalidate();
            }
        }

        @Override
        protected void onDraw(Canvas c) {
            float cy = getHeight() / 2f;
            p.setStyle(Paint.Style.FILL);
            p.setColor(WHITE);
            c.drawCircle(8, cy, 6, p);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(1.5f);
            p.setColor(0xFF606060);
            c.drawCircle(8, cy, 6, p);
            p.setStyle(Paint.Style.FILL);
            if (checked) {
                p.setColor(BLACK);
                c.drawCircle(8, cy, 3, p);
            }
            tp.setColor(fg);
            drawText(c, tp, text, 20, 0, getWidth(), getHeight(), 0);
        }
    }
}
