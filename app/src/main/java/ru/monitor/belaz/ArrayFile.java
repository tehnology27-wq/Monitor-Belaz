package ru.monitor.belaz;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Чтение файла массива (120x20) для графиков страницы МАССИВ.
 *  - XLS приложения: лист «Именованный» (готовые физические значения) или «Массив» (сырые слова);
 *  - CSV/XLS с 120 строками по 20 чисел: без шапки - сырые слова, с шапкой (имена/единицы) - физические значения.
 * Сырые слова переводятся в те же единицы, что и лист «Именованный» (ArrayCapture.graphPhysical).
 */
final class ArrayFile {
    private ArrayFile() {}

    static final int ROWS = ArrayCapture.ROWS;
    static final int COLS = ArrayCapture.COLS;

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
        for (List<String[]> rows : sheets.values()) {
            double[][] m = extract(rows, AUTO);
            if (m != null) return m;
        }
        return null;
    }

    /** Строки CSV/текста: без шапки - сырые слова, с шапкой (имена/единицы) - физические значения. */
    static double[][] parseRows(List<String[]> rows) {
        return extract(rows, AUTO);
    }

    private static String sheetKey(String name) {
        return name == null ? "" : name.trim().toLowerCase(Locale.US);
    }

    /**
     * Ищет 120 строк по 20 числовых ячеек (пустые ячейки в строке данных = 0).
     * Строки с текстом до данных - шапка (в авторежиме значит физические значения).
     */
    private static double[][] extract(List<String[]> rows, int mode) {
        if (rows == null || rows.isEmpty()) return null;
        List<double[]> data = new ArrayList<double[]>(ROWS);
        boolean textBefore = false;
        int firstData = -1;
        for (int ri = 0; ri < rows.size() && data.size() < ROWS; ri++) {
            String[] row = rows.get(ri);
            if (row == null) continue;
            double[] vals = new double[COLS];
            int numeric = 0;
            boolean hasAny = false, hasText = false;
            int lim = Math.min(COLS, row.length);
            boolean extraText = false;
            for (int c = lim; c < row.length; c++) {
                String s = row[c];
                if (s != null && s.trim().length() > 0) {
                    extraText = true;
                    break;
                }
            }
            for (int c = 0; c < lim; c++) {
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
            boolean dataRow = hasAny && !hasText && !extraText && numeric > 0;
            if (dataRow) {
                if (firstData < 0) firstData = ri;
                data.add(vals);
            } else if (hasAny && data.isEmpty()) {
                textBefore = true;
            }
        }
        if (data.size() < ROWS) return null;
        double[][] m = new double[ROWS][COLS];
        for (int r = 0; r < ROWS; r++) System.arraycopy(data.get(r), 0, m[r], 0, COLS);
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
