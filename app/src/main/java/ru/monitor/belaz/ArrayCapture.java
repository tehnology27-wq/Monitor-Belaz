package ru.monitor.belaz;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Сбор массивов аварий, осциллограмм и архива аварий из кадров 0081/0082/0110/0120 (порт decode_arrays.py).
 *  Сохранение - только XLS (Download/Monitor): на принятую пачку один файл .xls. */
final class ArrayCapture {
    static final int ROWS = 120;
    static final int COLS = 20;

    static final class Out {
        final String name;
        final byte[] data;
        final int cls;

        Out(String n, byte[] d, int c) {
            name = n;
            data = d;
            cls = c;
        }
    }

    private static final class Burst {
        final int cls;
        final long first;
        long last;
        final Map<Integer, byte[]> frames = new HashMap<Integer, byte[]>();

        Burst(int c, long t) {
            cls = c;
            first = t;
            last = t;
        }
    }

    static final String[] NAMES = {"G_Period", "Udnew", "Ugen", "Um_", "Iqots", "nU", "Var", "AbsEz", "Iq1z", "Iq1",
            "Idz", "Id", "Iza", "Ia1", "Ib1", "UUd_", "UUq_", "Ed", "UUA_", "tUUA"};
    static final String[] UNITS = {"об/мин", "В", "В", "", "", "", "", "", "А", "А", "А", "А", "А", "А", "А", "В", "В", "", "В", ""};
    private static final double[] DIV = {-1, 4.096, 4.096, 0, 0, 0, 0, 0, 2.8, 2.8, 2.8, 2.8, 2.8, 2.8, 2.8, 6.6667, 6.6667, 0, 6.6667, 0};

    private final Map<Integer, Burst> cur = new HashMap<Integer, Burst>();
    private int serial = 0;
    private int requestedOscN = 0;
    private String[] lastArchiveHeads;
    private List<String[]> lastArchiveRows;
    private int archiveVersion = 0;

    // Последние принятые архив аварий (0120) и осциллограмма (0110) - для просмотра и повторного сохранения в Excel
    private byte[] lastArchiveBuf;
    private String lastArchiveBase;
    private int[][] lastOscMatrix;
    private String lastOscBase;

    synchronized byte[] lastArchiveBuf() {
        return lastArchiveBuf == null ? null : lastArchiveBuf.clone();
    }

    synchronized String lastArchiveBase() {
        return lastArchiveBase;
    }

    synchronized boolean hasOscillogram() {
        return lastOscMatrix != null;
    }

    synchronized String lastOscillogramBase() {
        return lastOscBase;
    }

    static boolean isArray(int id) {
        int cls = id >>> 16;
        return (cls == 0x0081 || cls == 0x0082 || cls == 0x0110 || cls == 0x0120) && (id & 0xFFFF) != 0;
    }

    synchronized void onFrame(CanFrame f) {
        if (!isArray(f.id)) return;
        int cls = f.id >>> 16;
        Burst b = cur.get(cls);
        if (b == null) {
            b = new Burst(cls, f.t);
            cur.put(cls, b);
        }
        b.last = f.t;
        b.frames.put(f.id & 0xFFFF, f.data.clone());
    }

    /** Ожидаемое число кадров в массиве. */
    private static int expected(int cls) {
        return cls == 0x0120 ? 400 : 600;
    }

    synchronized int percent(int cls) {
        Burst b = cur.get(cls);
        if (b == null) return 0;
        return Math.min(100, b.frames.size() * 100 / expected(cls));
    }

    synchronized boolean active(int cls) {
        return cur.containsKey(cls);
    }

    /** Число различных кадров пачки для признания её полной (автосохранение по завершении приёма). */
    private static int expectedFull(int cls) {
        if (cls == 0x0120) return 400;
        if (cls == 0x0081 || cls == 0x0082) return 604;
        return 600;
    }

    synchronized int archiveVersion() {
        return archiveVersion;
    }

    /** Номер осциллограммы (1..6), выбранный в «Ввод запроса» / «Скачать массив». */
    synchronized void setOscillogramNumber(int n) {
        requestedOscN = n;
    }

    private static String fileStamp(long t) {
        return new SimpleDateFormat("dd-MM-yyyy HH-mm-ss", Locale.US).format(new Date(t));
    }

    /** Имя файла архива аварий: «Архив аварий - ДД-ММ-ГГГГ ЧЧ-ММ-СС.xls». */
    static String alarmArchiveName(long t) {
        return "Архив аварий - " + fileStamp(t) + ".xls";
    }

    /** Имя файла архива массива: «Архив массива - Массив N ДД-ММ-ГГГГ ЧЧ-ММ-СС.xls». */
    static String arrayArchiveName(int n, long t) {
        return "Архив массива - Массив " + n + " " + fileStamp(t) + ".xls";
    }

    synchronized String[] lastArchiveHeads() {
        return lastArchiveHeads;
    }

    synchronized List<String[]> lastArchiveRows() {
        return lastArchiveRows == null ? null : new ArrayList<String[]>(lastArchiveRows);
    }

    /** Сразу завершить и вернуть файлы полных пачек (все кадры получены) - автосохранение без ожидания паузы. */
    synchronized List<Out> flushComplete() {
        List<Out> res = new ArrayList<Out>();
        List<Integer> done = new ArrayList<Integer>();
        for (Map.Entry<Integer, Burst> e : cur.entrySet()) {
            if (e.getValue().frames.size() >= expectedFull(e.getKey())) {
                build(e.getValue(), res);
                done.add(e.getKey());
            }
        }
        for (Integer k : done) cur.remove(k);
        return res;
    }

    /** Завершить пачки, в которых кадров нет дольше gapMs (или все - при force), и вернуть файлы для записи. */
    synchronized List<Out> flush(long now, long gapMs, boolean force) {
        List<Out> res = new ArrayList<Out>();
        List<Integer> done = new ArrayList<Integer>();
        for (Map.Entry<Integer, Burst> e : cur.entrySet()) {
            Burst b = e.getValue();
            if (force || now - b.last > gapMs) {
                build(b, res);
                done.add(e.getKey());
            }
        }
        for (Integer k : done) cur.remove(k);
        return res;
    }

    private static int s16(int v) {
        return v >= 32768 ? v - 65536 : v;
    }

    private void build(Burst b, List<Out> out) {
        serial++;
        if (b.cls == 0x0120) {
            byte[] buf = new byte[3200];
            for (Map.Entry<Integer, byte[]> e : b.frames.entrySet()) {
                int off = (e.getKey() - 1) * 8;
                if (off >= 0 && off <= 3192) System.arraycopy(e.getValue(), 0, buf, off, 8);
            }
            lastArchiveBuf = buf.clone();
            String archName = alarmArchiveName(b.first);
            lastArchiveBase = archName.substring(0, archName.length() - 4);
            java.util.List<Object[]> arows = archiveRows(buf);
            if (!arows.isEmpty()) {
                lastArchiveHeads = toStrings(arows.get(0));
                lastArchiveRows = new ArrayList<String[]>();
                for (int ri = 1; ri < arows.size(); ri++) lastArchiveRows.add(toStrings(arows.get(ri)));
                archiveVersion++;
            }
            out.add(new Out(archName, archiveXls(buf), b.cls));
            return;
        }
        Map<Integer, Integer> w = new HashMap<Integer, Integer>();
        for (Map.Entry<Integer, byte[]> e : b.frames.entrySet()) {
            int n = e.getKey();
            byte[] d = e.getValue();
            int[] v = new int[4];
            int base;
            if (b.cls == 0x0081 || b.cls == 0x0082) {
                v[0] = (d[0] & 0xFF) | ((d[7] & 0xFF) << 8);
                v[1] = (d[1] & 0xFF) | ((d[2] & 0xFF) << 8);
                v[2] = (d[3] & 0xFF) | ((d[4] & 0xFF) << 8);
                v[3] = (d[5] & 0xFF) | ((d[6] & 0xFF) << 8);
                base = n * 4;
            } else {
                for (int k = 0; k < 4; k++) v[k] = (d[2 * k] & 0xFF) | ((d[2 * k + 1] & 0xFF) << 8);
                base = (n - 1) * 4;
            }
            for (int k = 0; k < 4; k++) w.put(base + k, s16(v[k]));
        }
        int[][] m = new int[ROWS][COLS];
        for (int r = 0; r < ROWS; r++) {
            for (int c = 0; c < COLS; c++) {
                int idx = (b.cls == 0x0081 || b.cls == 0x0082) ? r * COLS + c : c * ROWS + r;
                Integer x = w.get(idx);
                m[r][c] = x == null ? 0 : x;
            }
        }
        int arrNum;
        if (b.cls == 0x0081) arrNum = 1;
        else if (b.cls == 0x0082) arrNum = 2;
        else arrNum = requestedOscN > 0 ? requestedOscN : 1;
        String arrName = arrayArchiveName(arrNum, b.first);
        if (b.cls == 0x0110) {
            lastOscMatrix = new int[ROWS][COLS];
            for (int r = 0; r < ROWS; r++) System.arraycopy(m[r], 0, lastOscMatrix[r], 0, COLS);
            lastOscBase = arrName.substring(0, arrName.length() - 4);
        }
        out.add(new Out(arrName, arrayXls(m), b.cls));
    }

    /** Массив 120x20 в XLS: лист «Массив» (сырые слова) и «Именованный» (имена, единицы, значения в единицах). */
    static byte[] arrayXls(int[][] m) {
        List<Xls.Sheet> sheets = new ArrayList<Xls.Sheet>();
        Xls.Sheet raw = new Xls.Sheet("Массив");
        for (int r = 0; r < ROWS; r++) {
            Object[] row = new Object[COLS];
            for (int c = 0; c < COLS; c++) row[c] = m[r][c];
            raw.add(row);
        }
        sheets.add(raw);
        Xls.Sheet named = new Xls.Sheet("Именованный");
        Object[] head = new Object[COLS];
        Object[] units = new Object[COLS];
        for (int c = 0; c < COLS; c++) {
            head[c] = NAMES[c];
            units[c] = UNITS[c];
        }
        named.add(head);
        named.add(units);
        for (int r = 0; r < ROWS; r++) {
            Object[] row = new Object[COLS];
            for (int c = 0; c < COLS; c++) row[c] = numberOrString(physical(c, m[r][c]));
            named.add(row);
        }
        sheets.add(named);
        return Xls.write(sheets);
    }

    private static Object numberOrString(String p) {
        if (p == null || p.length() == 0) return "";
        try {
            return Double.valueOf(p);
        } catch (NumberFormatException e) {
            return p;
        }
    }

    private static String physical(int c, int v) {
        if (DIV[c] == 0) return String.valueOf(v);
        if (DIV[c] < 0) return v > 0 ? String.format(Locale.US, "%.1f", 6249000.0 / v) : "";
        return String.format(Locale.US, "%.2f", v / DIV[c]);
    }

    private static String hx(int v) {
        return String.format(Locale.US, "%02X", v & 0xFF);
    }

    private static String[] toStrings(Object[] row) {
        String[] out = new String[row.length];
        for (int i = 0; i < row.length; i++) out[i] = row[i] == null ? "" : String.valueOf(row[i]);
        return out;
    }

    private static String w16(byte[] r, int a) {
        return String.format(Locale.US, "%04X", (r[a] & 0xFF) | ((r[a + 1] & 0xFF) << 8));
    }

    /** Таблица архива аварий: 100 записей по 32 байта (строки для XLS и для просмотра на экране). */
    static List<Object[]> archiveRows(byte[] buf) {
        List<Object[]> rows = new ArrayList<Object[]>();
        rows.add(new Object[]{"Номер", "Источник", "N массива аварии", "ДД.ММ.ГГ", "ЧЧ.ММ.СС",
                "FaultCode1", "FaultCode2", "FaultCode3", "FaultCode4", "FaultCode5"});
        for (int i = 0; i < buf.length / 32; i++) {
            byte[] r = new byte[32];
            System.arraycopy(buf, i * 32, r, 0, 32);
            int num = s16((r[0] & 0xFF) | ((r[1] & 0xFF) << 8));
            int b2 = r[2] & 0xFF;
            int src = b2 & 0x0F;
            String name = src == 2 ? "Инвертор 1" : src == 1 ? "Инвертор 2" : src == 4 ? "СКТ" : src == 8 ? "КК" : "";
            String arr = "";
            if ((src == 2 && (b2 & 0x20) != 0) || (src == 1 && (b2 & 0x10) != 0)) arr = "Массив N " + (r[3] & 0xFF);
            String[] codes = new String[]{"", "", "", "", ""};
            if (src == 1 || src == 2 || src == 8) {
                codes[0] = w16(r, 12);
                if (src != 8) codes[1] = w16(r, 14);
            } else if (src == 4) {
                codes[0] = w16(r, 28);
                codes[1] = w16(r, 20);
                codes[2] = w16(r, 22);
                codes[3] = w16(r, 24);
                codes[4] = w16(r, 26);
            }
            String date = hx(r[6]) + "." + hx(r[7]) + "." + hx(r[8]);
            String time = hx(r[9]) + "." + hx(r[10]) + "." + hx(r[11]);
            rows.add(new Object[]{num, name, arr, date, time, codes[0], codes[1], codes[2], codes[3], codes[4]});
        }
        return rows;
    }

    /** Архив аварий в XLS: лист «Архив аварий» (таблица) и «HEX» (сырые байты построчно). */
    static byte[] archiveXls(byte[] buf) {
        List<Xls.Sheet> sheets = new ArrayList<Xls.Sheet>();
        Xls.Sheet arch = new Xls.Sheet("Архив аварий");
        for (Object[] row : archiveRows(buf)) arch.addRow(new ArrayList<Object>(Arrays.asList(row)));
        sheets.add(arch);
        Xls.Sheet hex = new Xls.Sheet("HEX");
        Object[] head = new Object[17];
        head[0] = "Смещение";
        for (int k = 0; k < 16; k++) head[1 + k] = hx(k);
        hex.add(head);
        for (int i = 0; i + 16 <= buf.length; i += 16) {
            Object[] row = new Object[17];
            row[0] = String.format(Locale.US, "%04X", i);
            for (int k = 0; k < 16; k++) row[1 + k] = hx(buf[i + k] & 0xFF);
            hex.add(row);
        }
        sheets.add(hex);
        return Xls.write(sheets);
    }
}
