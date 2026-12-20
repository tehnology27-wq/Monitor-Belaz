package ru.monitor.belaz;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** Хранилище принятых кадров и разбор живых значений (формулы из protocol.json / RX_MAP.md). */
final class Telemetry {
    static final int LEFT = 0x00040000;
    static final int RIGHT = 0x00080000;
    static final int CAB_TEMP = 0x01200000;
    static final int CAB_STATE = 0x10000001;
    static final int CAB_IO = 0x01100000;

    static final class Stat {
        CanFrame last;
        long count;
        long firstT;
        long lastT;
        long period;
    }

    private final Map<Integer, Stat> map = new TreeMap<Integer, Stat>();
    private final Map<Integer, Long> groupSeen = new HashMap<Integer, Long>();
    long total = 0;

    synchronized void clear() {
        map.clear();
        groupSeen.clear();
        total = 0;
    }

    synchronized void put(CanFrame f) {
        total++;
        Stat s = map.get(f.id);
        if (s == null) {
            s = new Stat();
            s.firstT = f.t;
            map.put(f.id, s);
        } else {
            s.period = f.t - s.lastT;
        }
        s.last = f;
        s.lastT = f.t;
        s.count++;
        groupSeen.put(group(f.id), f.t);
    }

    /** Группа кадра: левый/правый инвертор или контроллер кабины. */
    static int group(int id) {
        int hi = id & 0xFFFF0000;
        if (hi == LEFT || hi == RIGHT) return hi;
        return id;
    }

    synchronized CanFrame get(int id) {
        Stat s = map.get(id);
        return s == null ? null : s.last;
    }

    synchronized boolean fresh(int group, long now, long ms) {
        Long t = groupSeen.get(group);
        return t != null && now - t < ms;
    }

    synchronized boolean cabinFresh(long now, long ms) {
        return fresh(CAB_TEMP, now, ms) || fresh(CAB_STATE, now, ms) || fresh(CAB_IO, now, ms);
    }

    synchronized List<String[]> table(long now) {
        List<String[]> r = new ArrayList<String[]>();
        for (Map.Entry<Integer, Stat> e : map.entrySet()) {
            Stat s = e.getValue();
            r.add(new String[]{
                    String.format(Locale.US, "%.3f", (s.lastT - s.firstT) / 1000.0),
                    String.format(Locale.US, "%08X", e.getKey()),
                    s.last.hex(),
                    s.count > 1 ? String.valueOf(s.period) : "",
                    String.valueOf(s.count)});
        }
        return r;
    }

    // ---------------------------------------------------------------- разбор

    static int u8(byte[] d, int i) {
        return d[i] & 0xFF;
    }

    static int u16(byte[] d, int lo, int hi) {
        return u8(d, lo) | (u8(d, hi) << 8);
    }

    static int s16(byte[] d, int lo, int hi) {
        return (short) u16(d, lo, hi);
    }

    /** Слово k кадра 000x1000..7000: пары байт со сдвигом (d0,d7),(d1,d2),(d3,d4),(d5,d6). */
    static int word(byte[] d, int k) {
        switch (k) {
            case 0: return s16(d, 0, 7);
            case 1: return s16(d, 1, 2);
            case 2: return s16(d, 3, 4);
            default: return s16(d, 5, 6);
        }
    }

    /** 24-битное слово логических сигналов инвертора (кадр 0004/0008 0000, байты 3..5). */
    synchronized int logic(int base) {
        CanFrame f = get(base);
        if (f == null) return -1;
        return u8(f.data, 3) | (u8(f.data, 4) << 8) | (u8(f.data, 5) << 16);
    }

    static final class Src {
        final int suffix;
        final int word;
        final int mode;

        Src(int s, int w, int m) {
            suffix = s;
            word = w;
            mode = m;
        }
    }

    static final int M_RAW = 0, M_RPM = 1, M_UD2 = 2, M_IGEN = 3, M_UGEN = 4, M_IQ = 5, M_UCR3 = 6, M_SPEED = 7;
    static final Map<String, Src> SRC = new HashMap<String, Src>();

    static {
        SRC.put("G_PERIOD", new Src(0x1000, 1, M_RPM));
        SRC.put("Ud2", new Src(0x4000, 3, M_UD2));
        SRC.put("Udz", new Src(0x1000, 0, M_RAW));
        SRC.put("Igen", new Src(0x1000, 3, M_IGEN));
        SRC.put("Ugen", new Src(0x1000, 3, M_UGEN));
        SRC.put("nU", new Src(0x2000, 1, M_SPEED));
        SRC.put("AbsEz", new Src(0x3000, 0, M_RAW));
        SRC.put("Iq1z", new Src(0x2000, 3, M_IQ));
        SRC.put("Iq1", new Src(0x4000, 1, M_RAW));
        SRC.put("Idz", new Src(0x3000, 3, M_IQ));
        SRC.put("Id", new Src(0x4000, 2, M_RAW));
        SRC.put("Iza", new Src(0x6000, 0, M_RAW));
        SRC.put("Ia1", new Src(0x5000, 0, M_RAW));
        SRC.put("Ib1", new Src(0x5000, 1, M_RAW));
        SRC.put("UUd_", new Src(0x4000, 0, M_RAW));
        SRC.put("UUq_", new Src(0x3000, 1, M_RAW));
        SRC.put("Ui", new Src(0x2000, 2, M_RAW));
        SRC.put("Ucr3", new Src(0x7000, 0, M_UCR3));
        SRC.put("Uz", new Src(0x2000, 0, M_RAW));
        SRC.put("Psi2", new Src(0x3000, 2, M_RAW));
        SRC.put("T3", new Src(0x5000, 2, M_RAW));
        SRC.put("Ivg", new Src(0x1000, 2, M_RAW));
        SRC.put("URvg", new Src(0x6000, 1, M_RAW));
    }

    /** Числовое значение канала (в единицах или сырое слово); null - данных нет. */
    synchronized Double value(String name, int base, boolean raw) {
        Src s = SRC.get(name);
        if (s == null) return null;
        CanFrame f = get(base + s.suffix);
        if (f == null) return null;
        byte[] d = f.data;
        if (s.mode == M_UCR3) return (double) u16(d, 1, 2);
        int w = word(d, s.word);
        if (raw) return (double) w;
        switch (s.mode) {
            case M_SPEED:
                // Скорость, км/ч: trunc(nU / 293). Делитель 293 подтверждён по записям 29.11 и logs
                // (обе стороны, 100% совпадений на всех отсчётах с движением).
                return (double) (w / 293);
            case M_RPM: {
                int u = w & 0xFFFF;
                if (u == 0) u = 1;
                // Константа 6249100: интервал [6249100, 6249104) по записям 29.11, logs и logs3 (100%).
                return (double) (6249100 / u);
            }
            case M_UD2: return (double) ((w * 1000) >> 12);
            case M_IGEN: return (double) (w * 362 / 286);
            case M_UGEN: return (double) ((w * 1000) >> 12);
            case M_IQ: return (double) (w * 1000 / 3070);
            default: return (double) w;
        }
    }

    synchronized String text(String name, int base, boolean raw) {
        Double v = value(name, base, raw);
        if (v == null) return "";
        return String.valueOf((long) Math.rint(v));
    }

    /**
     * Мощность, кВт. По движущимся записям 29.11 и logs (34077 отсчётов) ПанельVP =
     * 7.11e-5 * Iq1z(слово, сырое) * UUq_(слово, сырое); прежняя гипотеза (Idz*UUd_) по этим
     * записям не работает (RMSE ~8-10 кВт против ~240 кВт). Остаточная погрешность ~1-2%
     * относится к моменту считывания кадра в лог. Формат исходной программы - 7 знаков после запятой.
     */
    synchronized String power(int base) {
        Double i = value("Iq1z", base, true);
        Double u = value("UUq_", base, true);
        if (i == null || u == null) return "";
        return String.format(new Locale("ru"), "%.7f", 7.11e-5 * i * u);
    }

    /** Код неисправности 1: слово w0 кадра 000x0000 (d0 + d7*256), как %04X в программе. */
    synchronized String fault1(int base) {
        CanFrame f = get(base);
        return f == null ? "" : String.format(Locale.US, "%04X", u16(f.data, 0, 7));
    }

    /** Код неисправности 2: слово w1 кадра 000x0000 (d1 + d2*256), как %04X в программе. */
    synchronized String fault2(int base) {
        CanFrame f = get(base);
        return f == null ? "" : String.format(Locale.US, "%04X", u16(f.data, 1, 2));
    }

    /** Номер версии программы инвертора: слово w3 кадра 000x5000 (подтверждено в 8 сессиях из 8). */
    synchronized String progVersion(int base) {
        CanFrame f = get(base + 0x5000);
        return f == null ? "" : String.valueOf(word(f.data, 3));
    }

    /** Напряжение звена Uz: знаковое слово w0 кадра 000x2000. */
    synchronized String uz(int base) {
        CanFrame f = get(base + 0x2000);
        return f == null ? "" : String.valueOf(word(f.data, 0));
    }

    synchronized String uzBr(int base) {
        CanFrame f = get(base + 0x7000);
        return f == null ? "" : String.valueOf(u16(f.data, 3, 4));
    }

    synchronized String ucr3(int base) {
        CanFrame f = get(base + 0x7000);
        return f == null ? "" : String.valueOf(u16(f.data, 1, 2));
    }

    static String bin(int v, int bits) {
        StringBuilder sb = new StringBuilder();
        for (int i = bits - 1; i >= 0; i--) sb.append(((v >> i) & 1) != 0 ? '1' : '0');
        return sb.toString();
    }

    /** Двоичная строка без ведущих нулей, как в исходной программе ("0" для нуля). */
    static String binTrim(int v) {
        return v == 0 ? "0" : Integer.toBinaryString(v);
    }
}
