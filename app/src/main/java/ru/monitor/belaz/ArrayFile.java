package ru.monitor.belaz;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Чтение файла массива для графиков страницы МАССИВ.
 *  - XLS приложения: один лист «Именованный» - 1-я строка обозначения, 2-я пояснения,
 *    3-я и далее данные; после 20 основных переменных вправо идут 24 переменные левого
 *    и 24 переменные правого инвертора;
 *  - поддерживаются прежние XLS с листами «Массив» и отдельными листами инверторов;
 *  - CSV/XLS с 120 строками по 20 чисел: без шапки - сырые слова, с шапкой (имена/пояснения) -
 *    физические значения; таблица из 68 столбцов дополняет и нижние графики.
 * Сырые слова переводятся в те же единицы, что и лист «Именованный» (ArrayCapture.graphPhysical).
 */
final class ArrayFile {
    private ArrayFile() {}

    static final int ROWS = ArrayCapture.ROWS;
    static final int COLS = ArrayCapture.COLS;

    /** Данные дополнительных листов: имя переменной -> сохранённые точки. */
    static final class Extra {
        final Map<String, List<Double>> left;
        final Map<String, List<Double>> right;

        Extra(Map<String, List<Double>> l, Map<String, List<Double>> r) {
            left = l;
            right = r;
        }
    }

    private static final int AUTO = 0, PHYSICAL = 1, RAW = 2;

    /** Все листы XLS-книги: предпочитает «Именованный», затем «Массив», иначе первый подходящий лист. */
    static double[][] parseXlsSheets(Map<String, List<String[]>> sheets) {
        if (sheets == null || sheets.isEmpty()) return null;
        for (Map.Entry<String, List<String[]>> e : sheets.entrySet()) {
            String nm = sheetKey(e.getKey());
            if (nm.startsWith("именован") || nm.startsWith("named")) {
                double[][] m = extract(e.getValue(), PHYSICAL);
                if (m != null) return m;
            }
        }
        for (Map.Entry<String, List<String[]>> e : sheets.entrySet()) {
            String nm = sheetKey(e.getKey());
            if (nm.startsWith("массив") || nm.startsWith("array") || nm.startsWith("raw")) {
                double[][] m = extract(e.getValue(), RAW);
                if (m != null) return m;
            }
        }
        for (Map.Entry<String, List<String[]>> e : sheets.entrySet()) {
            String nm = sheetKey(e.getKey());
            if (nm.contains("инвертор")) continue;
            double[][] m = extract(e.getValue(), AUTO);
            if (m != null) return m;
        }
        return null;
    }

    /** Дополнительные переменные: из единого листа (столбцы правее 20-го) или из прежних
     *  отдельных листов «Левый инвертор» / «Правый инвертор». Возвращает null, если их нет. */
    static Extra parseExtraSheets(Map<String, List<String[]>> sheets) {
        if (sheets == null || sheets.isEmpty()) return null;
        Map<String, List<Double>> left = null, right = null;
        for (Map.Entry<String, List<String[]>> e : sheets.entrySet()) {
            String nm = sheetKey(e.getKey());
            if (left == null && nm.contains("левый инвертор")) left = parseExtraSide(e.getValue());
            if (right == null && nm.contains("правый инвертор")) right = parseExtraSide(e.getValue());
        }
        if (left != null || right != null) return new Extra(left, right);
        for (Map.Entry<String, List<String[]>> e : sheets.entrySet()) {
            Extra ex = parseCombinedExtra(e.getValue());
            if (ex != null) return ex;
        }
        return null;
    }

    /** Дополнительные столбцы единого табличного файла (CSV/XLS): 20 основных столбцов,
     *  затем 24 переменные левого инвертора и 24 правого. */
    static Extra parseExtraRows(List<String[]> rows) {
        return parseCombinedExtra(rows);
    }

    private static Extra parseCombinedExtra(List<String[]> rows) {
        if (rows == null || rows.size() < 3) return null;
        String[] head = rows.get(0);
        String[] desc = rows.get(1);
        if (head == null || head.length <= COLS) return null;
        Map<String, List<Double>> left = new LinkedHashMap<String, List<Double>>();
        Map<String, List<Double>> right = new LinkedHashMap<String, List<Double>>();
        for (int c = COLS; c < head.length; c++) {
            String name = head[c] == null ? "" : head[c].trim();
            if (name.length() == 0) continue;
            String d = (desc != null && c < desc.length && desc[c] != null)
                    ? desc[c].toLowerCase(Locale.US) : "";
            boolean isRight;
            if (d.contains("2-й инвертор") || d.contains("второй инвертор") || d.contains("правый инвертор")) {
                isRight = true;
            } else if (d.contains("1-й инвертор") || d.contains("первый инвертор") || d.contains("левый инвертор")) {
                isRight = false;
            } else {
                isRight = (c - COLS) >= 24;
            }
            List<Double> vals = new ArrayList<Double>();
            for (int ri = 2; ri < rows.size() && vals.size() < ROWS; ri++) {
                String[] row = rows.get(ri);
                if (row == null || c >= row.length) continue;
                String v = row[c] == null ? "" : row[c].trim();
                if (v.length() == 0) continue;
                Double num = parseNum(v);
                if (num != null) vals.add(num);
            }
            (isRight ? right : left).put(name, vals);
        }
        if (left.isEmpty() && right.isEmpty()) return null;
        return new Extra(left, right);
    }

    private static Map<String, List<Double>> parseExtraSide(List<String[]> rows) {
        Map<String, List<Double>> out = new LinkedHashMap<String, List<Double>>();
        if (rows == null || rows.isEmpty()) return out;
        String[] head = rows.get(0);
        if (head == null) return out;
        for (int c = 0; c < head.length; c++) {
            String name = head[c] == null ? "" : head[c].trim();
            if (name.length() == 0) continue;
            List<Double> vals = new ArrayList<Double>();
            for (int ri = 2; ri < rows.size() && vals.size() < ROWS; ri++) {
                String[] row = rows.get(ri);
                if (row == null || c >= row.length) continue;
                String s = row[c] == null ? "" : row[c].trim();
                if (s.length() == 0) continue;
                Double d = parseNum(s);
                if (d != null) vals.add(d);
            }
            out.put(name, vals);
        }
        return out;
    }

    /** Строки CSV/текста: без шапки - сырые слова, с шапкой (имена/пояснения) - физические значения. */
    static double[][] parseRows(List<String[]> rows) {
        return extract(rows, AUTO);
    }

    /** Найти сохранённую серию переменной в листе инвертора (без учёта регистра и разделителей). */
    static List<Double> findSeries(Map<String, List<Double>> map, String name) {
        if (map == null || name == null) return null;
        List<Double> direct = map.get(name);
        if (direct != null) return direct;
        String key = nameKey(name);
        for (Map.Entry<String, List<Double>> e : map.entrySet()) {
            if (key.equals(nameKey(e.getKey()))) return e.getValue();
        }
        return null;
    }

    private static String sheetKey(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.US);
    }

    private static String nameKey(String s) {
        if (s == null) return "";
        String t = s.trim().toLowerCase(Locale.US);
        int i = 0, n = t.length();
        while (i < n && t.charAt(i) >= '0' && t.charAt(i) <= '9') i++;
        if (i > 0) {
            while (i < n && (t.charAt(i) == ' ' || t.charAt(i) == '.' || t.charAt(i) == ')'
                    || t.charAt(i) == '-' || t.charAt(i) == '_')) i++;
        }
        StringBuilder sb = new StringBuilder();
        for (; i < n; i++) {
            char c = t.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                    || (c >= 'а' && c <= 'я') || c == 'ё') sb.append(c);
        }
        return sb.toString();
    }

    private static String topKey(String raw) {
        if (raw == null) return "";
        String t = raw.trim().toLowerCase(Locale.US);
        int i = 0, n = t.length();
        while (i < n && t.charAt(i) >= '0' && t.charAt(i) <= '9') i++;
        if (i > 0) {
            while (i < n && (t.charAt(i) == ' ' || t.charAt(i) == '.' || t.charAt(i) == ')'
                    || t.charAt(i) == '-' || t.charAt(i) == '_')) i++;
        }
        StringBuilder sb = new StringBuilder();
        for (; i < n; i++) {
            char c = t.charAt(i);
            if ((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')) sb.append(c);
        }
        return sb.toString();
    }

    /** Сопоставление столбцов строки-шапки с 20 каналами Шапки по обозначениям.
     *  Возвращает map[канал] = столбец файла или null, если распознаны не все 20. */
    private static int[] topColumnMap(String[] header) {
        if (header == null) return null;
        int[] map = new int[COLS];
        for (int i = 0; i < COLS; i++) map[i] = -1;
        int found = 0;
        for (int c = 0; c < header.length && found < COLS; c++) {
            String k = topKey(header[c]);
            if (k.length() == 0) continue;
            for (int i = 0; i < COLS; i++) {
                if (map[i] < 0 && k.equals(topKey(ArrayCapture.NAMES[i]))) {
                    map[i] = c;
                    found++;
                    break;
                }
            }
        }
        return found == COLS ? map : null;
    }

    /**
     * Ищет 120 строк данных (пустые ячейки в строке данных = 0); столбцов может быть
     * 20 или больше (единый лист массива - 68). Строки с текстом до данных - шапка
     * (в авторежиме значит физические значения): обычно 1-я строка - обозначения,
     * 2-я - пояснения, 3-я и далее - данные.
     */
    private static double[][] extract(List<String[]> rows, int mode) {
        if (rows == null || rows.isEmpty()) return null;
        List<double[]> data = new ArrayList<double[]>(ROWS);
        boolean textBefore = false;
        int firstData = -1;
        int[] colMap = null;
        int bestHeader = 0;
        for (int ri = 0; ri < rows.size() && data.size() < ROWS; ri++) {
            String[] row = rows.get(ri);
            if (row == null) continue;
            int width = row.length;
            double[] vals = new double[width];
            int numeric = 0;
            boolean hasAny = false, hasText = false;
            for (int c = 0; c < width; c++) {
                String s = row[c] == null ? "" : row[c].trim();
                if (s.length() == 0) continue;
                hasAny = true;
                Double d = parseNum(s);
                if (d == null) hasText = true;
                else {
                    vals[c] = d.doubleValue();
                    numeric++;
                }
            }
            boolean dataRow = hasAny && !hasText && numeric > 0;
            if (dataRow) {
                if (firstData < 0) firstData = ri;
                data.add(vals);
            } else if (hasAny && data.isEmpty()) {
                textBefore = true;
                int[] cm = topColumnMap(row);
                if (cm != null && bestHeader < COLS) {
                    int matches = 0;
                    for (int c = 0; c < COLS; c++) if (cm[c] >= 0) matches++;
                    if (matches > bestHeader) {
                        bestHeader = matches;
                        colMap = cm;
                    }
                }
            }
        }
        if (data.size() < ROWS) return null;
        double[][] m = new double[ROWS][COLS];
        for (int r = 0; r < ROWS; r++) {
            double[] src = data.get(r);
            if (colMap != null) {
                for (int c = 0; c < COLS; c++) {
                    int sc = colMap[c];
                    m[r][c] = (sc >= 0 && sc < src.length) ? src[sc] : 0.0;
                }
            } else {
                for (int c = 0; c < COLS; c++) m[r][c] = c < src.length ? src[c] : 0.0;
            }
        }
        boolean raw = mode == RAW || (mode == AUTO && firstData == 0 && !textBefore);
        if (raw) {
            for (int r = 0; r < ROWS; r++) {
                for (int c = 0; c < COLS; c++) m[r][c] = ArrayCapture.graphPhysical(c, m[r][c]);
            }
        }
        return m;
    }

    private static Double parseNum(String s) {
        String t = s.trim();
        if (t.length() == 0) return null;
        if (t.charAt(0) == '\uFEFF') t = t.substring(1).trim();
        t = t.replace('\u00A0', ' ').replace(" ", "");
        if (t.indexOf(',') >= 0 && t.indexOf('.') < 0) t = t.replace(',', '.');
        else if (t.indexOf(',') >= 0) t = t.replace(",", "");
        try {
            double d = Double.parseDouble(t);
            if (Double.isNaN(d) || Double.isInfinite(d)) return null;
            return Double.valueOf(d);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
