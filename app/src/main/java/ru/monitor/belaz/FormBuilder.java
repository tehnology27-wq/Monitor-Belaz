package ru.monitor.belaz;

import android.content.Context;
import android.view.View;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Строит иерархию виджетов из раскладки forms.json (извлечена из Monitor.exe). */
final class FormBuilder {
    final Context ctx;
    final Map<String, View> reg = new HashMap<String, View>();
    final Map<String, JSONObject> spec = new HashMap<String, JSONObject>();

    FormBuilder(Context c) {
        ctx = c;
    }

    /** Корень страницы: пустой контейнер с дочерними элементами. */
    Ui.Abs buildPage(JSONObject root) {
        Ui.Abs page = new Ui.Abs(ctx);
        addKids(page, root);
        return page;
    }

    private void addKids(Ui.Abs parent, JSONObject n) {
        JSONArray kids = n.optJSONArray("kids");
        if (kids == null) return;
        for (int i = 0; i < kids.length(); i++) {
            JSONObject kn = kids.optJSONObject(i);
            if (kn == null) continue;
            View v = make(kn);
            if (v == null) continue;
            parent.addView(v, new Ui.Abs.LP(kn.optInt("x"), kn.optInt("y"), kn.optInt("w"), kn.optInt("h")));
        }
    }

    View make(JSONObject n) {
        String k = n.optString("k");
        String name = n.optString("n");
        float fs = n.optInt("fs", 11);
        String ff = n.optString("ff", "MS Sans Serif");
        boolean fb = n.optInt("fb", 0) == 1;
        boolean fi = n.optInt("fi", 0) == 1;
        int fg = n.optInt("fg", Ui.BLACK);
        String t = n.optString("t", "").replace("\r\n", "\n").replace("\r", "\n");
        View v = null;
        Ui.Abs container = null;

        if (k.equals("panel")) {
            Ui.PanelV p = new Ui.PanelV(ctx);
            p.bg = n.optInt("bg", Ui.FACE);
            p.bi = n.optInt("bi", 0);
            p.bo = n.optInt("bo", 1);
            p.bw = Math.max(1, n.optInt("bw", 1));
            p.fg = fg;
            p.al = n.optInt("al", 2);
            p.text = t;
            p.setFont(fs, ff, fb, fi);
            v = p;
            container = p;
        } else if (k.equals("label")) {
            Ui.LabelV l = new Ui.LabelV(ctx);
            l.fg = fg;
            l.text = t;
            l.al = n.optInt("al", 0);
            if (n.has("bg")) {
                l.hasBg = true;
                l.bg = n.optInt("bg");
            }
            l.setFont(fs, ff, fb, fi);
            v = l;
        } else if (k.equals("angle")) {
            Ui.AngleV a = new Ui.AngleV(ctx);
            a.fg = fg;
            a.text = t;
            a.tp = Ui.textPaint(fs, ff, fb, fi);
            v = a;
        } else if (k.equals("edit")) {
            Ui.EditV e = new Ui.EditV(ctx, n.optInt("bg", Ui.WHITE), fg, fs, ff, fb, fi);
            e.setText(t);
            if (n.optInt("pw", 0) == 1) {
                e.setTransformationMethod(android.text.method.PasswordTransformationMethod.getInstance());
            }
            v = e;
        } else if (k.equals("combo")) {
            Ui.ComboV c = new Ui.ComboV(ctx);
            c.bg = n.optInt("bg", Ui.WHITE);
            c.fg = fg;
            c.tp = Ui.textPaint(fs, ff, fb, fi);
            List<String> items = new ArrayList<String>();
            JSONArray ia = n.optJSONArray("items");
            if (ia != null) {
                for (int i = 0; i < ia.length(); i++) items.add(ia.optString(i));
            }
            c.setItems(items);
            c.setText(t);
            v = c;
        } else if (k.equals("btn")) {
            Ui.BtnV b = new Ui.BtnV(ctx);
            b.bg = n.optInt("bg", Ui.FACE);
            b.fg = fg;
            b.text = t;
            b.setFont(fs, ff, fb, fi);
            v = b;
        } else if (k.equals("led")) {
            Ui.LedV l = new Ui.LedV(ctx);
            l.offColor = n.optInt("off", 0xFF004000);
            if (l.offColor == 0xFFFFFFE1) l.offColor = 0xFF004000;
            l.square = n.optInt("sq", 0) == 1;
            v = l;
        } else if (k.equals("prog")) {
            Ui.ProgV p = new Ui.ProgV(ctx);
            p.tp = Ui.textPaint(fs, ff, fb, fi);
            v = p;
        } else if (k.equals("slider")) {
            Ui.SliderV s = new Ui.SliderV(ctx);
            s.min = n.optInt("min", 0);
            s.max = n.optInt("max", 100);
            s.inc = n.optInt("inc", 1);
            v = s;
        } else if (k.equals("spin")) {
            v = new Ui.SpinV(ctx);
        } else if (k.equals("grid")) {
            Ui.GridV g = new Ui.GridV(ctx);
            JSONArray ca = n.optJSONArray("cols");
            if (ca != null) {
                g.cols = new int[ca.length()];
                for (int i = 0; i < ca.length(); i++) g.cols[i] = ca.optInt(i, 64);
            }
            g.rh = n.optInt("rh", 15);
            if (n.has("fixed")) g.fixedBg = n.optInt("fixed");
            g.fixedBg = 0xFFD4D0C8;
            g.tp = Ui.textPaint(fs, ff, fb, fi);
            v = g;
        } else if (k.equals("list")) {
            Ui.ListV l = new Ui.ListV(ctx);
            l.rh = Math.max(12, n.optInt("rh", 13));
            l.tp = Ui.textPaint(fs, ff, fb, fi);
            v = l;
        } else if (k.equals("shape")) {
            Ui.ShapeV s = new Ui.ShapeV(ctx);
            s.fill = n.optInt("bg", 0xFFC0C0C0);
            s.pen = n.optInt("pen", 0xFF808080);
            v = s;
        } else if (k.equals("bevel")) {
            v = new Ui.BevelV(ctx);
        } else if (k.equals("group")) {
            Ui.GroupV g = new Ui.GroupV(ctx);
            g.text = t;
            g.bg = n.optInt("bg", Ui.WHITE);
            g.fg = fg;
            g.tp = Ui.textPaint(fs, ff, fb, fi);
            v = g;
            container = g;
        } else if (k.equals("radio")) {
            Ui.RadioV r = new Ui.RadioV(ctx);
            r.text = t;
            r.checked = n.optInt("ck", 0) == 1;
            r.fg = Ui.BLACK;
            r.tp = Ui.textPaint(fs, ff, fb, fi);
            v = r;
        }
        if (v == null) return null;

        if (n.optInt("v", 1) == 0) v.setVisibility(View.GONE);
        if (n.optInt("en", 1) == 0 && !(v instanceof Ui.PanelV)) v.setEnabled(false);
        if (name.length() > 0) {
            reg.put(name, v);
            spec.put(name, n);
        }
        if (container != null) addKids(container, n);
        return v;
    }

    /** Нарисовать недостающую панель по образцу существующей (в исходной форме такие панели создаются кодом). */
    void clonePanel(String name, String like, int x, int y) {
        View src = reg.get(like);
        if (src == null || reg.containsKey(name)) return;
        android.view.ViewGroup par = (android.view.ViewGroup) src.getParent();
        JSONObject n = spec.get(like);
        if (par == null || n == null) return;
        View v = make(n);
        reg.put(like, src);
        if (v == null) return;
        reg.put(name, v);
        par.addView(v, new Ui.Abs.LP(x, y, n.optInt("w"), n.optInt("h")));
    }

    View find(String name) {
        return reg.get(name);
    }
}
