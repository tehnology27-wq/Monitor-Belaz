package ru.monitor.belaz;

import android.view.View;

import java.util.Locale;

/**
 * Привязка принятых данных к элементам экранов. Привязки, помеченные "ГИПОТЕЗА", выведены по записям обмена
 * и не подтверждены стендом (см. HYPOTHESES.md).
 */
final class Dash {
    static final int GREEN = 0xFF00E000;
    static final int RED = 0xFFFF0000;
    static final int YELLOW = 0xFFFFFF00;
    static final int LINK_MS = 1500;

    private final FormBuilder fb;
    private final Telemetry tel;
    boolean raw = false;      // true - сырые слова вместо единиц
    boolean connected = false;
    boolean rusEng = false;   // подписи логических строк: false - английские (как в форме), true - русские

    private static final String[] LOGIC_LABELS_ENG = {
            "KM1_STATUS", "KM1_SWITCH", "QF3_STATUS", "QF4_STATUS", "EX_OFF",
            "nDiz", "DRIVE", "HANDLE_BRAKE", "GROUND", "DOOR_STATUS"
    };
    private static final String[] LOGIC_LABELS_RUS = {
            "Состояние КМ1", "Команда на КМ1", "Состояние QF3", "Состояние QF4", "Команда на QF4",
            "Повышение обор.дизеля", "Состояние педали газа", "Состояние ручника", "Земля", "Состояние дверей"
    };

    /** Переключение подписей строк логических сигналов (кнопка «Перевод в маш.ед+англ»). */
    void applyLogicLabels() {
        String[] a = rusEng ? LOGIC_LABELS_RUS : LOGIC_LABELS_ENG;
        for (int i = 0; i < 10; i++) setL("RxLabelL" + (i + 1), a[i]);
    }

    Dash(FormBuilder fb, Telemetry tel) {
        this.fb = fb;
        this.tel = tel;
    }

    private Ui.PanelV pan(String n) {
        View v = fb.find(n);
        return v instanceof Ui.PanelV ? (Ui.PanelV) v : null;
    }

    private Ui.LedV led(String n) {
        View v = fb.find(n);
        return v instanceof Ui.LedV ? (Ui.LedV) v : null;
    }

    private Ui.EditV ed(String n) {
        View v = fb.find(n);
        return v instanceof Ui.EditV ? (Ui.EditV) v : null;
    }

    private Ui.ProgV prog(String n) {
        View v = fb.find(n);
        return v instanceof Ui.ProgV ? (Ui.ProgV) v : null;
    }

    private Ui.ComboV combo(String n) {
        View v = fb.find(n);
        return v instanceof Ui.ComboV ? (Ui.ComboV) v : null;
    }

    private Ui.BtnV btn(String n) {
        View v = fb.find(n);
        return v instanceof Ui.BtnV ? (Ui.BtnV) v : null;
    }

    private void setP(String n, String s) {
        Ui.PanelV p = pan(n);
        if (p != null) p.setText(s);
    }

    private void setP(String n, String s, int fg) {
        Ui.PanelV p = pan(n);
        if (p != null) {
            p.setText(s);
            p.setFg(fg);
        }
    }

    /** Одна строка индикаторов в форме имеет пару панелей _L/_R - ставим значение в обе. */
    private void setP2(String base, String s) {
        setP(base + "_L", s);
        setP(base + "_R", s);
    }

    private void setPanelBg(String n, int c) {
        Ui.PanelV p = pan(n);
        if (p != null) p.setBg(c);
    }

    private void setBtnBg(String n, boolean green) {
        Ui.BtnV b = btn(n);
        if (b != null) b.setBg(green ? GREEN : Ui.FACE);
    }

    private void setL(String n, String s) {
        View v = fb.find(n);
        if (v instanceof Ui.LabelV) ((Ui.LabelV) v).setText(s);
        else if (v instanceof Ui.PanelV) ((Ui.PanelV) v).setText(s);
    }

    private void setLed(String n, boolean on) {
        Ui.LedV l = led(n);
        if (l != null) l.setOn(on);
    }

    private void setE(String n, String s) {
        Ui.EditV e = ed(n);
        if (e != null) e.put(s);
    }

    private static String bit(int v, int b) {
        return v < 0 ? "" : ((v >> b) & 1) != 0 ? "1" : "0";
    }

    void update(long now) {
        cabin(now);
        side(0, Telemetry.LEFT, now);
        side(1, Telemetry.RIGHT, now);
        Ui.ProgV p = prog("AgProgressBarLArrAx");
        if (p != null) p.set(arr == null ? 0 : arr.percent(0x0081), "");
        p = prog("AgProgressBarRArrAx");
        if (p != null) p.set(arr == null ? 0 : arr.percent(0x0082), "");
        p = prog("AgProgressBarRLV");
        if (p != null) p.set(arr == null ? 0 : Math.max(arr.percent(0x0110), arr.percent(0x0120)), "");
        Ui.BtnV vm = btn("BitBtnViewMon");
        if (vm != null) vm.setBg(connected ? GREEN : Ui.FACE);
    }

    ArrayCapture arr;

    private void cabin(long now) {
        boolean link = tel.cabinFresh(now, LINK_MS);
        setLed("ALedContCC", link);
        setP("PanelContCC", link ? "Связь с Контр Кабины ЕСТЬ" : "Связи с Контр Кабины НЕТ", link ? GREEN : RED);
        CanFrame t = tel.get(Telemetry.CAB_TEMP);
        if (t != null) {
            setP("Panel_Temp_CC", String.format(new Locale("ru"), "%.2f", Telemetry.s16(t.data, 1, 2) * 0.25));
            setP("PanelDR_CC", String.valueOf(Telemetry.u16(t.data, 3, 4)));
        }
        CanFrame s = tel.get(Telemetry.CAB_STATE);
        if (s != null) {
            setP("Panel_CRCFL_CC", String.format(Locale.US, "%04X", Telemetry.u16(s.data, 1, 2)));
            setP("PanelBR_CC", String.valueOf(Telemetry.u16(s.data, 3, 4)));
            int st = Telemetry.u16(s.data, 6, 7);
            // ГИПОТЕЗА: биты 0,1,8,9,10 слова состояния - светодиоды L1..L5 (из кода программы;
            // бит 10 (Замен.аккумул.ЧРВ) подтверждён по всем записям, остальные в записях не менялись)
            setLed("ALedL1CC", (st & 1) != 0);
            setLed("ALedL2CC", (st & 2) != 0);
            setLed("ALedL3CC", (st & 0x100) != 0);
            setLed("ALedL4CC", (st & 0x200) != 0);
            setLed("ALedL5CC", (st & 0x400) != 0);
            setP("PanelL1CC", (st & 1) != 0 ? "1" : "0");
            setP("PanelL2CC", (st & 2) != 0 ? "1" : "0");
            setP("PanelL3CC", (st & 0x100) != 0 ? "1" : "0");
            setP("PanelL4CC", (st & 0x200) != 0 ? "1" : "0");
            setP("PanelL5CC", (st & 0x400) != 0 ? "1" : "0");
            // FLAG_FAULT_1: двоичная строка слова состояния без ведущих нулей (подтверждено по записям)
            setP("PanelFl_Ax_CC", Telemetry.binTrim(st));
        }
        CanFrame io = tel.get(Telemetry.CAB_IO);
        if (io != null) {
            // Дискретные входы/выходы и состояние кнопок в исходной программе - двоичные строки без ведущих нулей
            setP("PanelDEn_CC", Telemetry.binTrim(Telemetry.u16(io.data, 1, 2)));
            setP("PanelButt_CC", Telemetry.binTrim(Telemetry.u16(io.data, 3, 4)));
            setP("PanelDEx_CC", Telemetry.binTrim(
                    Telemetry.u16(io.data, 5, 6) | (Telemetry.u8(io.data, 7) << 16)));
        }
    }

    private void side(int k, int base, long now) {
        String sd = k == 0 ? "L" : "R";
        String sf = String.valueOf(k + 1);
        boolean link = tel.fresh(base, now, LINK_MS);
        setLed("ALedCont" + sf, link);
        setP("PanelCont" + sf, link ? "Связь ЕСТЬ" : "Связи НЕТ", link ? GREEN : RED);

        int lg = tel.logic(base);
        CanFrame lf = tel.get(base);
        int d3 = lf == null ? -1 : Telemetry.u8(lf.data, 3);
        boolean fresh = link && lf != null;
        // ГИПОТЕЗА: биты байта d3 кадра 000x0000 - управляющие сигналы (1 - инвертор, 4 - импульсы инвертора, 5 - возбуждение)
        boolean pulses = fresh && ((d3 >> 4) & 1) != 0;
        boolean chop = fresh && ((d3 >> 1) & 1) != 0;
        setLed("ALedV0" + sf, pulses);
        setP("PanelV0" + sf, pulses ? "Импульсов Инв ЕСТЬ" : "Импульсов Инв НЕТ", pulses ? GREEN : RED);
        setLed("ALedD" + sf, chop);
        setP("PanelD" + sf, chop ? "Импульсов Чопп ЕСТЬ" : "Импульсов Чопп НЕТ", chop ? GREEN : RED);
        if (k == 1) {
            boolean ex = fresh && ((d3 >> 5) & 1) != 0;
            setLed("ALedV002", ex);
            setP("PanelV002", ex ? "Импульсов Возб ЕСТЬ" : "Импульсов Возб НЕТ", ex ? GREEN : RED);
        }
        if (k == 0) {
            setLed("ALed1", chop);
            setLed("ALed2", fresh && !chop);
            Ui.BtnV st = btn("BitBtnStart");
            Ui.BtnV sp = btn("BitBtnStop");
            if (st != null) st.setBg(chop ? GREEN : Ui.FACE);
            if (sp != null) sp.setBg(fresh && !chop ? RED : Ui.FACE);
        }

        int w = fresh ? lg : -1;
        // Строки логических сигналов главной формы. Соответствие строк битам логического слова
        // уточнено по записям 29.11/logs/logs1/logs3/logs5/logs8 (см. HYPOTHESES.md):
        // левый столбец: Состояние КМ1=бит2, Команда на КМ1=бит6, Состояние QF3=бит22,
        // Состояние QF4=бит20, Команда на QF4=бит7 (EX_OFF).
        // правый столбец: Повышение дизеля=бит23 левого кадра, педаль газа=бит18,
        // ручник=бит16, Земля=бит21, двери=бит19 (альтернатива - бит17, в записях они всегда вместе).
        if (k == 0) {
            setP2("PanelKM1St", bit(w, 2));
            setP2("PanelQF3St", bit(w, 6));
            setP2("PanelQF4St", bit(w, 22));
            setP2("PanelKM1Sw", bit(w, 20));
            setP2("PanelEx", bit(w, 7));
            // Тяга/Торможение/Ручник и кнопки направления - по левому логическому слову:
            // Тормож-зелёная при бит15, Тяга-зелёная при его отсутствии, Ручник-красная при бит16.
            boolean braking = fresh && ((lg >> 15) & 1) != 0;
            setPanelBg("PanelDR", fresh && !braking ? GREEN : Ui.FACE);
            setPanelBg("PanelBR", fresh && braking ? GREEN : Ui.FACE);
            setPanelBg("PanelHnd", fresh && ((lg >> 16) & 1) != 0 ? RED : Ui.FACE);
            setBtnBg("BitBtnFor", fresh && ((lg >> 13) & 1) != 0);
            setBtnBg("BitBtnBack", fresh && ((lg >> 12) & 1) != 0);
            setBtnBg("BitBtnHol", fresh && ((lg >> 11) & 1) != 0);
            setBtnBg("BitBtn00", fresh && ((lg >> 13) & 1) == 0 && ((lg >> 12) & 1) == 0);
        } else {
            int wl = tel.logic(Telemetry.LEFT);
            int wNiz = wl >= 0 ? wl : w;
            setP2("PanelnDiz", bit(fresh || wl >= 0 ? wNiz : -1, 23));
            setP2("PanelDr", bit(w, 18));
            setP2("PanelHB", bit(w, 16));
            setP2("PanelGr", bit(w, 21));
            setP2("PanelDoor", bit(w, 19));
        }
        // Логические сигналы на главной форме - двоичная строка логического слова без ведущих нулей
        setP("PanelLV" + sf, w < 0 ? "" : Telemetry.binTrim(w));

        String sfx = k == 0 ? "1" : "2";
        for (int i = 1; i <= 6; i++) {
            Ui.ComboV c = combo((k == 0 ? "ComboBoxLV" : "ComboBoxRV") + i);
            if (c == null) continue;
            setP("PanelV" + i + sfx, link ? tel.text(c.name(), base, raw) : "");
        }
        setP("PanelVP" + sfx, link ? tel.power(base) : "");
        setE("EditUz_" + sd, link ? tel.uz(base) : "");
        setE("EditUz_Br" + sd, link ? tel.uzBr(base) : "");
        setE("EditUcr3" + sd, link ? tel.ucr3(base) : "");
        // Коды неисправностей: слова w0/w1 кадра 000x0000 как %04X (подтверждено по logs1/logs3/28.11)
        setP("PanelFC" + sfx, link ? tel.fault1(base) : "");
        setP("PanelFC" + sfx + "_2", link ? tel.fault2(base) : "");
        setLed("ALedFC" + (k == 0 ? "L" : "R"),
                link && (tel.fault1(base).length() > 0 && !"0000".equals(tel.fault1(base))
                        || tel.fault2(base).length() > 0 && !"0000".equals(tel.fault2(base))));
        // Номер версии программы инвертора (слово w3 кадра 000x5000)
        String nv = link ? tel.progVersion(base) : "";
        if (nv.length() > 0) setL(k == 0 ? "AgLabelNVL" : "AgLabelNVR", "N Версии ПРГ " + nv);
        if (k == 0) {
            CanFrame e = tel.get(base + 0x6000);
            if (e != null) {
                setE("EditCh1", String.valueOf(Telemetry.u8(e.data, 5)));
                setE("EditCh2", String.valueOf(Telemetry.u8(e.data, 6)));
            }
        }
    }
}
