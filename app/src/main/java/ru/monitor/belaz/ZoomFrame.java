package ru.monitor.belaz;

import android.content.Context;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;

/** Показывает форму фиксированного размера с масштабом и прокруткой (щипок двумя пальцами, перетаскивание). */
final class ZoomFrame extends ViewGroup {
    private final View content;
    private int cw;
    private int ch;
    private float s = 1f;
    private float tx = 0f;
    private float ty = 0f;
    private float minS = 0.3f;
    private float maxS = 6f;
    private boolean fitted = false;
    private final ScaleGestureDetector sgd;
    private final int slop;
    private float lx;
    private float ly;
    private boolean havePrev = false;
    private float downX;
    private float downY;

    ZoomFrame(Context c, View content, int cw, int ch) {
        super(c);
        this.content = content;
        this.cw = cw;
        this.ch = ch;
        slop = ViewConfiguration.get(c).getScaledTouchSlop();
        content.setPivotX(0f);
        content.setPivotY(0f);
        addView(content, new ViewGroup.LayoutParams(cw, ch));
        sgd = new ScaleGestureDetector(c, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
            @Override
            public boolean onScale(ScaleGestureDetector d) {
                float ns = Math.max(minS, Math.min(maxS, s * d.getScaleFactor()));
                float fx = d.getFocusX();
                float fy = d.getFocusY();
                tx = fx - (fx - tx) * ns / s;
                ty = fy - (fy - ty) * ns / s;
                s = ns;
                apply();
                return true;
            }
        });
    }

    private boolean portrait = false;
    private boolean hasOrient = false;

    /** Сменить размер содержимого (например, более высокое окно КАБИНА) и заново вписать в экран. */
    void setContentSize(int w, int h) {
        if (cw == w && ch == h) return;
        cw = w;
        ch = h;
        ViewGroup.LayoutParams lp = content.getLayoutParams();
        if (lp != null) {
            lp.width = w;
            lp.height = h;
            content.setLayoutParams(lp);
        }
        fitted = false;
        requestLayout();
        invalidate();
    }

    void fit() {
        if (getWidth() <= 0) return;
        portrait = getHeight() >= getWidth();
        // Альбомная ориентация: вся ширина формы помещается на экран.
        // Вертикальная: ширину окна под экран НЕ ужимаем - масштаб берётся по высоте,
        // чтобы форма заняла всю высоту экрана до кнопок навигации внизу (getHeight() у окна
        // приложения - как раз область между статус-баром и навигацией), а по ширине
        // остальное доступно горизонтальной прокруткой (перетаскиванием).
        s = portrait ? getHeight() / (float) ch : getWidth() / (float) cw;
        if (s > maxS) s = maxS;
        if (s < minS) s = minS;
        // щипком наружу масштаб можно уменьшить до полной вписывания ширины и в вертикали
        minS = Math.min(s * 0.5f, getWidth() / (float) cw);
        tx = 0f;
        ty = 0f;
        apply();
    }

    /** Принудительно пересчитать масштаб под текущий размер (смена ориентации). */
    void refit() {
        fitted = false;
        if (getWidth() > 0) {
            fitted = true;
            fit();
        }
    }

    private void apply() {
        float sw = cw * s;
        float sh = ch * s;
        float vw = getWidth();
        float vh = getHeight();
        if (sw <= vw) tx = (vw - sw) / 2f;
        else tx = Math.max(vw - sw, Math.min(0f, tx));
        if (sh <= vh) ty = 0f;
        else ty = Math.max(vh - sh, Math.min(0f, ty));
        content.setScaleX(s);
        content.setScaleY(s);
        content.setTranslationX(tx);
        content.setTranslationY(ty);
    }

    /** Сдвинуть так, чтобы был виден прямоугольник формы (например, поле ввода под клавиатурой). */
    void ensureVisible(float top, float bottom, int visibleHeight) {
        float y1 = top * s + ty;
        float y2 = bottom * s + ty;
        if (y2 > visibleHeight) ty -= (y2 - visibleHeight + 8);
        else if (y1 < 0) ty -= y1;
        apply();
    }

    @Override
    protected void onMeasure(int wms, int hms) {
        content.measure(MeasureSpec.makeMeasureSpec(cw, MeasureSpec.EXACTLY),
                MeasureSpec.makeMeasureSpec(ch, MeasureSpec.EXACTLY));
        setMeasuredDimension(MeasureSpec.getSize(wms), MeasureSpec.getSize(hms));
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        content.layout(0, 0, cw, ch);
        boolean p = b - t > 0 && b - t >= r - l;
        if (r - l > 0 && (!fitted || (hasOrient && p != portrait))) {
            fitted = true;
            hasOrient = true;
            fit();
        } else {
            apply();
        }
    }

    @Override
    public boolean onInterceptTouchEvent(MotionEvent e) {
        int a = e.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            downX = e.getX();
            downY = e.getY();
            havePrev = false;
        } else if (a == MotionEvent.ACTION_POINTER_DOWN) {
            return true;
        } else if (a == MotionEvent.ACTION_MOVE && e.getPointerCount() == 1) {
            float dx = e.getX() - downX;
            float dy = e.getY() - downY;
            if (dx * dx + dy * dy > slop * slop) {
                boolean horiz = Math.abs(dx) > Math.abs(dy);
                boolean canH = cw * s > getWidth() + 0.5f;
                boolean canV = ch * s > getHeight() + 0.5f;
                boolean take;
                if (horiz) {
                    // горизонтальный сдвиг формы (в т.ч. поверх полей графиков)
                    take = canH;
                } else if (canV) {
                    // вертикальный жест: если под пальцем прокручиваемый список/графики,
                    // отдаём жест ему; иначе сдвигаем форму
                    Ui.ScrollV sv = scrollableAt(e.getX(), e.getY());
                    take = sv == null || !sv.canScrollBy(dy < 0 ? 1 : -1);
                } else {
                    take = false;
                }
                if (take) {
                    lx = e.getX();
                    ly = e.getY();
                    havePrev = true;
                    return true;
                }
            }
        }
        return false;
    }

    /** Найти прокручиваемый по вертикали элемент под точкой экрана (с учётом масштаба/сдвига формы). */
    private Ui.ScrollV scrollableAt(float sx, float sy) {
        float x = (sx - tx) / s;
        float y = (sy - ty) / s;
        return findScrollable(content, x, y);
    }

    private static Ui.ScrollV findScrollable(View v, float x, float y) {
        if (v.getVisibility() != View.VISIBLE) return null;
        if (x < 0 || y < 0 || x >= v.getWidth() || y >= v.getHeight()) return null;
        if (v instanceof ViewGroup) {
            ViewGroup g = (ViewGroup) v;
            for (int i = g.getChildCount() - 1; i >= 0; i--) {
                View ch = g.getChildAt(i);
                Ui.ScrollV r = findScrollable(ch, x - ch.getLeft(), y - ch.getTop());
                if (r != null) return r;
            }
        }
        if (v instanceof Ui.ScrollV) {
            Ui.ScrollV sv = (Ui.ScrollV) v;
            return sv.maxOff() > 0 ? sv : null;
        }
        return null;
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        sgd.onTouchEvent(e);
        if (e.getPointerCount() == 1 && !sgd.isInProgress()) {
            if (e.getActionMasked() == MotionEvent.ACTION_MOVE && havePrev) {
                tx += e.getX() - lx;
                ty += e.getY() - ly;
                apply();
            }
            lx = e.getX();
            ly = e.getY();
            havePrev = true;
        } else {
            havePrev = false;
        }
        return true;
    }
}
