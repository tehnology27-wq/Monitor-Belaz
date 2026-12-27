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
 *  Сохранение - только XLS (Download/Monitor): на принятую полную пачку один файл .xls.
 *
 *  Протокол (по записям Monitor_NEW):
 *   0120 - архив аварий: устройство передаёт 399 блоков (ID 1..399, по 8 байт), а не 400;
 *          3200-байтный буфер таблицы дополняется нулями в последних 8 байтах.
 *   0110 - осциллограмма: архивная передача - 600 блоков (ID 1..600). «Ввод каналов» (00010004 07..)
 *          запускает непрерывный поток живых каналов тоже кадрами 0110, но с перезапуском нумерации
 *          блоков; такой поток и неполные пачки не сохраняются как архив осциллограммы.
 *   0081/0082 - массивы 1/2: 604 блока (ID 1..604), младшие 16 бит ID - номер блока (0 - служебный). */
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
        int lastLow = -1;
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
    /** Пояснения каналов Шапки.xls (первый инвертор) для второй строки листа «Именованный». */
    static final String[] DESCS = {
            "Полупериод напряжения 3-й гармоники", "Напряжение в звене постоянного тока",
            "Напряжение генератора (выпрямленное)", "Степень перемодуляции",
            "Уставка (max.значение) моментообразующего тока Iq", "Скорость", "Степень открывания чопперов",
            "Задание модуля ЭДС", "Задание моментообразующего тока", "Моментообразующий ток",
            "Задание намагничивающего тока", "Намагничивающий ток", "Задание тока фазы А", "Ток фазы А", "Ток фазы B",
            "d-составляющяя напряжения статора", "q-составляющяя напряжения статора",
            "Ошибка ориентации координатного преобразователя", "Первая гармоника напряжения фазы А",
            "Управление ШИМ фазы А"};
    private static final double[] DIV = {-1, 4.096, 4.096, 0, 0, 0, 0, 0, 2.8, 2.8, 2.8, 2.8, 2.8, 2.8, 2.8, 6.6667, 6.6667, 0, 6.6667, 0};

    // Тексты пояснений аварий - ровно как строки в Monitor.exe (21 символ: ведущий пробел,
    // текст и добивка пробелами) и в Лист1.xlsx оригинала. Таблицы сняты с Monitor.exe
    // (в т.ч. Monitor_28_12_16 из ELEKTROSILA для БелАЗ-7513х/7517х/7518х/7530х):
    // FAULT1_TEXT - биты 0..15 FaultCode1; FAULT2_LEFT/RIGHT_TEXT - биты 0..15 FaultCode2
    // левого (1-го) и правого (2-го) инвертора. Сверено с Лист1.xlsx 26.12, 24.12 и 23.12
    // (все записи инверторов и КК совпали полностью).
    static final String[] FAULT1_TEXT = {
            " 1:\u041D\u0435\u0442 \u043D\u0443\u043B\u044F \u0442\u043E\u043A\u0430 A   ",
            " 1:\u041D\u0435\u0442 \u043D\u0443\u043B\u044F \u0442\u043E\u043A\u0430 B   ",
            " 1:\u041D\u0435\u0442 \u0432\u043E\u0437\u0431\u0443\u0436\u0434 \u0433\u0435\u043D\u0435\u0440 ",
            " 1:\u041F\u0440\u0435\u0432\u044B\u0448\u0435\u043D \u0442\u043E\u043A \u0433\u0435\u043D. ",
            " 1:\u041F\u0440\u0435\u0432\u044B\u0448\u0435\u043D \u0442\u043E\u043A\u0430 \u0410   ",
            " 1:\u041F\u0440\u0435\u0432\u044B\u0448\u0435\u043D \u0442\u043E\u043A\u0430 B   ",
            " 1:\u041F\u0440\u0435\u0432\u044B\u0448\u0435\u043D \u0442\u043E\u043A\u0430 C   ",
            " 1:\u041F\u0440\u0435\u0432\u044B\u0448\u0435\u043D \u043D\u0430\u043F\u0440\u044F\u0436\u0435\u043D ",
            " 1:\u041F\u0440\u0435\u0432\u044B\u0448\u0435\u043D \u0441\u043A\u043E\u0440\u043E\u0441\u0442\u0438 ",
            " 1:\u041A\u043E\u0440\u043F\u0443\u0441            ",
            " 1:\u041F\u0440\u0435\u0432\u044B\u0448\u0435\u043D \u0442\u043E\u043A \u0432\u043E\u0437\u0431 ",
            " 1:\u041A\u043E\u043C\u0430\u043D\u0434\u0430 \u0421\u0422\u041E\u041F      ",
            " 1:\u041E\u0448\u0438\u0431\u043A\u0430 \u0441\u0438\u043D\u0445\u0440\u043E\u043D\u0438\u0437  ",
            " 1:\u041E\u0442\u043A\u043B\u044E\u0447\u0435\u043D \u0441\u0438\u043B \u0430\u0432\u0442  ",
            " 1:\u041A\u0417 \u043D\u0430 \u0448\u0438\u043D\u0430\u0445       ",
            " 1:\u041E\u0422\u041A\u041B\u0418\u041A \u0414\u0420\u0410\u0419\u0412\u0415\u0420\u041E\u0412  ",
    };
    static final String[] FAULT2_LEFT_TEXT = {
            " 2:\u041E\u0442\u043A\u0430\u0437 A6 \u0418        ",
            " 2:\u041E\u0442\u043A\u0430\u0437 A5 \u0418        ",
            " 2:\u041E\u0448\u0438\u0431\u043A\u043019          ",
            " 2:\u041E\u0448\u0438\u0431\u043A\u043020          ",
            " 2:\u041E\u0442\u043A\u0430\u0437 A4 \u0418        ",
            " 2:\u041E\u0442\u043A\u0430\u0437 A3 \u0418        ",
            " 2:\u041E\u0448\u0438\u0431\u043A\u043023          ",
            " 2:\u041E\u0448\u0438\u0431\u043A\u043024          ",
            " 2:\u041E\u0442\u043A\u0430\u0437 A2 \u0418        ",
            " 2:\u041E\u0442\u043A\u0430\u0437 A1 \u0418        ",
            " 2:\u041E\u0448\u0438\u0431\u043A\u043027          ",
            " 2:\u041E\u0448\u0438\u0431\u043A\u043028          ",
            " 2:\u041E\u0442\u043A\u0430\u0437 A7, \u04108 \u0427    ",
            " 2:\u041E\u0442\u043A\u0430\u0437 A9, \u041010 \u0427   ",
            " 2:\u041E\u0442\u043A\u0430\u0437 31          ",
            " 2:\u041E\u0448\u0438\u0431\u043A\u043032          ",
    };
    static final String[] FAULT2_RIGHT_TEXT = {
            " 2:\u041E\u0442\u043A\u0430\u0437 A26 \u0418       ",
            " 2:\u041E\u0442\u043A\u0430\u0437 A25 \u0418       ",
            " 2:\u041E\u0448\u0438\u0431\u043A\u043019          ",
            " 2:\u041E\u0448\u0438\u0431\u043A\u043020          ",
            " 2:\u041E\u0442\u043A\u0430\u0437 A24 \u0418       ",
            " 2:\u041E\u0442\u043A\u0430\u0437 A23 \u0418       ",
            " 2:\u041E\u0448\u0438\u0431\u043A\u043023          ",
            " 2:\u041E\u0448\u0438\u0431\u043A\u043024          ",
            " 2:\u041E\u0442\u043A\u0430\u0437 A22 \u0418       ",
            " 2:\u041E\u0442\u043A\u0430\u0437 A21 \u0418       ",
            " 2:\u041E\u0448\u0438\u0431\u043A\u043027          ",
            " 2:\u041E\u0448\u0438\u0431\u043A\u043028          ",
            " 2:\u041E\u0442\u043A\u0430\u0437 A27, \u041028 \u0427  ",
            " 2:\u041E\u0442\u043A\u0430\u0437 A29 \u0427       ",
            " 2:\u041E\u0448\u0438\u0431\u043A\u043031          ",
            " 2:\u041E\u0448\u0438\u0431\u043A\u043032          ",
    };
    static final String[] SKT_OBR_TEXT = {
            " \u041E\u0431\u0440.\u0434\u0430\u0442\u0447.\u0441\u0442\u0430\u0442\u043E\u0440\u0430 M2 ",
            " \u041E\u0431\u0440.\u0434\u0430\u0442\u0447.\u0441\u0442\u0430\u0442.\u0433\u0435\u043D\u0435\u0440 ",
            " \u041E\u0431\u0440.\u0434\u0430\u0442\u0447.\u0441\u0442\u0430\u0442\u043E\u0440\u0430 M1 ",
            " \u041E\u0431\u0440.\u0434\u0430\u0442\u0447.\u043F\u043E\u0434\u0448.\u0433\u0435\u043D\u0435\u0440 ",
            " \u041E\u0431\u0440.\u0434\u0430\u0442\u0447.2\u043F\u043E\u0434\u0448.M2   ",
            " \u041E\u0431\u0440.\u0434\u0430\u0442\u0447.1\u043F\u043E\u0434\u0448.M2   ",
            " \u041E\u0431\u0440.\u0434\u0430\u0442\u0447.2\u043F\u043E\u0434\u0448.M1   ",
            " \u041E\u0431\u0440.\u0434\u0430\u0442\u0447.1\u043F\u043E\u0434\u0448.M1   ",
    };

    /** Дополнительный столбец единого листа массива: обозначение, пояснение, точки графика.
     *  В файле идёт вправо после 20 основных переменных (сначала левый, затем правый инвертор). */
    static final class ExtraColumn {
        final String name;
        final String desc;
        final List<Double> values;

        ExtraColumn(String name, String desc, List<Double> values) {
            this.name = name;
            this.desc = desc;
            this.values = values;
        }
    }

    /** Поставщик дополнительных столбцов (все переменные списков обоих инверторов). */
    interface ExtraProvider {
        List<ExtraColumn> arrayExtraColumns();
    }
    private ExtraProvider extraProvider;

    private final Map<Integer, Burst> cur = new HashMap<Integer, Burst>();
    private int serial = 0;
    private int requestedOscN = 0;
    private String[] lastArchiveHeads;
    private List<String[]> lastArchiveRows;
    private int archiveVersion = 0;
    private boolean liveOscSuppressed;
    private String dropNotes;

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

    /** Сброс незавершённых пачек при смене источника (подключение/воспроизведение). */
    synchronized void resetBursts() {
        cur.clear();
        liveOscSuppressed = false;
        dropNotes = null;
    }

    /** Учёт успешно отправленных команд: «Ввод каналов» запускает живой поток 0110, «Ввод запроса» - архивный. */
    synchronized void onCommandSent(Cmd c) {
        if (c == null || c.frame == null || c.frame.data == null || c.frame.data.length == 0) return;
        int id = c.frame.id;
        int op = c.frame.data[0] & 0xFF;
        if (id == Cmd.ID_PAR && op == 0x07) {
            liveOscSuppressed = true;
            Burst b = cur.get(0x0110);
            if (b != null && !complete(b)) cur.remove(0x0110);
        } else if (id == Cmd.ID_SVC && op == 0x07) {
            liveOscSuppressed = false;
        }
    }

    synchronized void onFrame(CanFrame f) {
        if (!isArray(f.id)) return;
        int cls = f.id >>> 16;
        if (cls == 0x0110 && liveOscSuppressed) return;
        int low = f.id & 0xFFFF;
        Burst b = cur.get(cls);
        // Номер блока пошёл назад/повторился до завершения пачки: это новый цикл потока
        // (например, 0110 после «Ввод каналов») либо оборванная передача. Старую пачку не смешиваем.
        if (b != null && b.lastLow > 0 && low <= b.lastLow) {
            cur.remove(cls);
            b = null;
        }
        if (b == null) {
            b = new Burst(cls, f.t);
            cur.put(cls, b);
        }
        b.last = f.t;
        b.lastLow = low;
        b.frames.put(low, f.data.clone());
    }

    /** Ожидаемое число кадров в полной пачке (0120 - 399 блоков, 0081/0082 - 604, 0110 - 600). */
    private static int expected(int cls) {
        if (cls == 0x0120) return 399;
        if (cls == 0x0081 || cls == 0x0082) return 604;
        return 600;
    }

    /** Все блоки 1..expected приняты (без пропусков и без склейки разных циклов). */
    private static boolean complete(Burst b) {
        int need = expected(b.cls);
        if (b.frames.size() < need) return false;
        for (int id = 1; id <= need; id++) {
            if (!b.frames.containsKey(id)) return false;
        }
        return true;
    }

    synchronized boolean isComplete(int cls) {
        Burst b = cur.get(cls);
        return b != null && complete(b);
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
        return expected(cls);
    }

    synchronized int archiveVersion() {
        return archiveVersion;
    }

    /** Номер осциллограммы (1..6), выбранный в «Ввод запроса» / «Скачать массив». */
    synchronized void setOscillogramNumber(int n) {
        requestedOscN = n;
    }

    /** Поставщик дополнительных листов (все переменные обоих инверторов) для сохраняемого массива. */
    synchronized void setExtraProvider(ExtraProvider p) {
        extraProvider = p;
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
            if (complete(e.getValue())) {
                build(e.getValue(), res);
                done.add(e.getKey());
            }
        }
        for (Integer k : done) cur.remove(k);
        return res;
    }

    /** Завершить пачки, в которых кадров нет дольше gapMs (или все - при force), и вернуть файлы для записи.
     *  Без force неполные пачки не сохраняются, а отбрасываются (живой поток 0110, обрыв передачи). */
    synchronized List<Out> flush(long now, long gapMs, boolean force) {
        List<Out> res = new ArrayList<Out>();
        List<Integer> done = new ArrayList<Integer>();
        for (Map.Entry<Integer, Burst> e : cur.entrySet()) {
            Burst b = e.getValue();
            if (force || now - b.last > gapMs) {
                if (force || complete(b)) build(b, res);
                else noteDrop(b);
                done.add(e.getKey());
            }
        }
        for (Integer k : done) cur.remove(k);
        return res;
    }

    private void noteDrop(Burst b) {
        String s = String.format(Locale.US,
                "Отброшена неполная пачка %04X (%d из %d кадров): файл не сохранён",
                b.cls, b.frames.size(), expected(b.cls));
        dropNotes = dropNotes == null ? s : dropNotes + "\n" + s;
    }

    synchronized String takeDropNotes() {
        String s = dropNotes;
        dropNotes = null;
        return s;
    }

    private static int s16(int v) {
        return v >= 32768 ? v - 65536 : v;
    }

    private void build(Burst b, List<Out> out) {
        serial++;
        if (b.cls == 0x0120) {
            // 399 блоков по 8 байт = 3192 байта; последние 8 байт 3200-байтного буфера остаются нулевыми.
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
        List<ExtraColumn> extra = extraProvider == null ? null : extraProvider.arrayExtraColumns();
        out.add(new Out(arrName, arrayXls(m, extra), b.cls));
    }

    /** Массив в XLS - один лист «Именованный»: 1-я строка - обозначения переменных,
     *  2-я - пояснения с указанием инвертора, с 3-й - данные 120 строк.
     *  После 20 основных переменных вправо идут дополнительные столбцы обоих инверторов. */
    static byte[] arrayXls(int[][] m) {
        return arrayXls(m, null);
    }

    static byte[] arrayXls(int[][] m, List<ExtraColumn> extraCols) {
        int nExtra = extraCols == null ? 0 : extraCols.size();
        int total = COLS + nExtra;
        Xls.Sheet sh = new Xls.Sheet("Именованный");
        Object[] head = new Object[total];
        Object[] desc = new Object[total];
        for (int c = 0; c < COLS; c++) {
            head[c] = NAMES[c];
            desc[c] = namedDescription(c);
        }
        for (int k = 0; k < nExtra; k++) {
            ExtraColumn ec = extraCols.get(k);
            head[COLS + k] = ec.name;
            desc[COLS + k] = ec.desc;
        }
        sh.add(head);
        sh.add(desc);
        for (int r = 0; r < ROWS; r++) {
            Object[] row = new Object[total];
            for (int c = 0; c < COLS; c++) row[c] = numberOrString(physical(c, m[r][c]));
            for (int k = 0; k < nExtra; k++) {
                List<Double> vals = extraCols.get(k).values;
                Double v = (vals != null && r < vals.size()) ? vals.get(r) : null;
                row[COLS + k] = v == null ? "" : v;
            }
            sh.add(row);
        }
        List<Xls.Sheet> sheets = new ArrayList<Xls.Sheet>();
        sheets.add(sh);
        return Xls.write(sheets);
    }

    private static String namedDescription(int c) {
        String d = DESCS[c];
        String u = UNITS[c];
        if (u != null && u.length() > 0 && d.indexOf(u) < 0) d = d + " (" + u + ")";
        return d + " (1-й инвертор)";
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

    /** Пересчёт сырого слова канала массива в физическую величину (как лист «Именованный»)
     *  для графиков: живые значения и данные файла показываются в одной шкале. */
    static double graphPhysical(int c, double v) {
        if (c < 0 || c >= COLS) return v;
        if (DIV[c] == 0) return v;
        if (DIV[c] < 0) return v > 0 ? 6249000.0 / v : 0.0;
        return v / DIV[c];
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

    private static int u16(byte[] r, int a) {
        return (r[a] & 0xFF) | ((r[a + 1] & 0xFF) << 8);
    }

    /**
     * Пояснения аварий одной записи (32 байта) - строки ровно как в оригинале (21 символ).
     * Источник в байте 2 (младший полубайт): 1 - Инвертор 2, 2 - Инвертор 1, 4 - СКТ, 8 - КК.
     * Инверторы: биты FaultCode1 (слова на смещении 12) и FaultCode2 (14; таблица левого
     * инвертора для источника 2, правого - для источника 1). КК - без пояснений, как в оригинале.
     * Для СКТ полной пословной расшифровки полей записи не подтверждено: выводятся обрывы
     * датчиков (как в Лист1.xlsx 24.12).
     */
    static List<String> alarmLines(byte[] r) {
        List<String> out = new ArrayList<String>();
        int src = r[2] & 0x0F;
        if (src == 1 || src == 2) {
            int fc1 = u16(r, 12);
            int fc2 = u16(r, 14);
            String[] tab2 = src == 2 ? FAULT2_LEFT_TEXT : FAULT2_RIGHT_TEXT;
            for (int b = 0; b < 16; b++) if ((fc1 & (1 << b)) != 0) out.add(FAULT1_TEXT[b]);
            for (int b = 0; b < 16; b++) if ((fc2 & (1 << b)) != 0) out.add(tab2[b]);
        } else if (src == 4) {
            out.addAll(Arrays.asList(SKT_OBR_TEXT));
        }
        return out;
    }

    /**
     * Таблица архива аварий в формате Лист1.xlsx оригинала (лист Customers, 6 столбцов):
     * строка заголовка, затем на каждую из 100 записей - основная строка
     * (Номер, Источник, N массива аварии, ДД.ММ.ГГ, ЧЧ.ММ.СС, пусто) и следующие за ней
     * строки только с пояснением в столбце «Перечень аварий» (по строке на пояснение).
     * У КК и СКТ в «N массива аварии» - один пробел, как в оригинале.
     */
    static List<Object[]> archiveRows(byte[] buf) {
        List<Object[]> rows = new ArrayList<Object[]>();
        rows.add(new Object[]{"Номер", "Источник", "N массива аварии", "ДД.ММ.ГГ", "ЧЧ.ММ.СС",
                "Перечень аварий"});
        for (int i = 0; i < buf.length / 32; i++) {
            byte[] r = new byte[32];
            System.arraycopy(buf, i * 32, r, 0, 32);
            int num = s16((r[0] & 0xFF) | ((r[1] & 0xFF) << 8));
            int b2 = r[2] & 0xFF;
            int src = b2 & 0x0F;
            String name = src == 2 ? "Инвертор 1" : src == 1 ? "Инвертор 2" : src == 4 ? "СКТ" : src == 8 ? "КК" : "";
            String arr = "";
            if ((src == 2 && (b2 & 0x20) != 0) || (src == 1 && (b2 & 0x10) != 0)) arr = "Массив N " + (r[3] & 0xFF);
            else if (src == 4 || src == 8) arr = " ";
            String date = hx(r[6]) + "." + hx(r[7]) + "." + hx(r[8]);
            String time = hx(r[9]) + "." + hx(r[10]) + "." + hx(r[11]);
            rows.add(new Object[]{String.valueOf(num), name, arr, date, time, ""});
            for (String line : alarmLines(r)) {
                rows.add(new Object[]{"", "", "", "", "", line});
            }
        }
        return rows;
    }

    /** Архив аварий в XLS - как у оригинальной программы: один лист «Customers»
     *  (6 столбцов, пояснения отдельными строками в последнем столбце, ширины столбцов как в Лист1.xlsx). */
    static byte[] archiveXls(byte[] buf) {
        List<Xls.Sheet> sheets = new ArrayList<Xls.Sheet>();
        Xls.Sheet arch = new Xls.Sheet("Customers");
        arch.colWidths = new int[]{9, 23, 23, 23, 23, 23};
        for (Object[] row : archiveRows(buf)) arch.addRow(new ArrayList<Object>(Arrays.asList(row)));
        sheets.add(arch);
        return Xls.write(sheets);
    }
}
