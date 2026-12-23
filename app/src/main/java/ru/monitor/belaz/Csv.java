package ru.monitor.belaz;

import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.Charset;
import java.nio.charset.CharsetDecoder;
import java.nio.charset.CodingErrorAction;
import java.util.ArrayList;
import java.util.List;

/**
 * Чтение CSV/TSV таблиц (архив аварий, массивы): RFC 4180 с кавычками, удвоенными кавычками
 * и переводами строк внутри ячейки; разделитель ; , или табуляция определяется по файлу;
 * кодировка - UTF-8 (с BOM и без), UTF-16 с BOM, иначе windows-1251 (CSV из русского Excel).
 */
final class Csv {
    private Csv() {}

    static List<String[]> parse(byte[] data) throws Exception {
        String text = decode(data);
        if (text.length() > 0 && text.charAt(0) == '\uFEFF') text = text.substring(1);
        char delim = ';';
        // Excel может начинать CSV строкой "sep=;" с указанием разделителя
        if (text.regionMatches(true, 0, "sep=", 0, 4) && text.length() >= 5) {
            char c = text.charAt(4);
            if (c == ';' || c == ',' || c == '\t') {
                delim = c;
                int nl = text.indexOf('\n');
                int cr = text.indexOf('\r');
                int cut = nl < 0 ? cr : (cr < 0 ? nl : Math.min(nl, cr));
                text = cut < 0 ? "" : text.substring(cut + (text.charAt(cut) == '\r' && cut + 1 < text.length() && text.charAt(cut + 1) == '\n' ? 2 : 1));
            }
        } else {
            delim = detectDelimiter(text);
        }
        List<String[]> rows = new ArrayList<String[]>();
        List<String> row = new ArrayList<String>();
        StringBuilder f = new StringBuilder();
        boolean inQuotes = false;
        int n = text.length();
        for (int i = 0; i < n; i++) {
            char ch = text.charAt(i);
            if (inQuotes) {
                if (ch == '"') {
                    if (i + 1 < n && text.charAt(i + 1) == '"') {
                        f.append('"');
                        i++;
                    } else {
                        inQuotes = false;
                    }
                } else {
                    f.append(ch);
                }
            } else if (ch == '"' && f.length() == 0) {
                inQuotes = true;
            } else if (ch == delim) {
                row.add(f.toString());
                f.setLength(0);
            } else if (ch == '\r' || ch == '\n') {
                if (ch == '\r' && i + 1 < n && text.charAt(i + 1) == '\n') i++;
                row.add(f.toString());
                f.setLength(0);
                addRow(rows, row);
                row.clear();
            } else {
                f.append(ch);
            }
        }
        if (f.length() > 0 || !row.isEmpty()) {
            row.add(f.toString());
            addRow(rows, row);
        }
        return rows;
    }

    private static void addRow(List<String[]> rows, List<String> row) {
        boolean any = false;
        for (String s : row) {
            if (s != null && s.trim().length() > 0) {
                any = true;
                break;
            }
        }
        if (any) rows.add(row.toArray(new String[row.size()]));
    }

    private static char detectDelimiter(String text) {
        int[] cnt = new int[3];
        char[] cand = {';', ',', '\t'};
        boolean inQuotes = false;
        int lines = 0;
        int n = text.length();
        for (int i = 0; i < n && lines < 25; i++) {
            char ch = text.charAt(i);
            if (ch == '"') {
                inQuotes = !inQuotes;
            } else if (!inQuotes) {
                if (ch == ';') cnt[0]++;
                else if (ch == ',') cnt[1]++;
                else if (ch == '\t') cnt[2]++;
                else if (ch == '\n') lines++;
            }
        }
        int best = 0;
        if (cnt[1] > cnt[best]) best = 1;
        if (cnt[2] > cnt[best]) best = 2;
        return cnt[best] == 0 ? ';' : cand[best];
    }

    private static String decode(byte[] d) throws Exception {
        if (d.length >= 3 && (d[0] & 0xFF) == 0xEF && (d[1] & 0xFF) == 0xBB && (d[2] & 0xFF) == 0xBF) {
            return new String(d, 3, d.length - 3, Charset.forName("UTF-8"));
        }
        if (d.length >= 2 && (d[0] & 0xFF) == 0xFF && (d[1] & 0xFF) == 0xFE) {
            return new String(d, 2, d.length - 2, Charset.forName("UTF-16LE"));
        }
        if (d.length >= 2 && (d[0] & 0xFF) == 0xFE && (d[1] & 0xFF) == 0xFF) {
            return new String(d, 2, d.length - 2, Charset.forName("UTF-16BE"));
        }
        CharsetDecoder dec = Charset.forName("UTF-8").newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT);
        try {
            return dec.decode(ByteBuffer.wrap(d)).toString();
        } catch (CharacterCodingException e) {
            return new String(d, Charset.forName("windows-1251"));
        }
    }
}
