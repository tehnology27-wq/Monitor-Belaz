package ru.monitor.belaz;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Минимальный писатель формата XLS (BIFF8 внутри OLE Compound File), без внешних библиотек.
 * Поддерживаются листы, строки, числа (NUMBER) и строки (через SST/LABELSST).
 * Пустые строки и null пропускаются. Используется только для сохранения массивов/архивов.
 */
final class Xls {
    private Xls() {}

    static final class Sheet {
        final String name;
        final List<List<Object>> rows = new ArrayList<List<Object>>();
        /** Ширины столбцов в символах (если заданы - вместо автоматических по содержимому). */
        int[] colWidths;

        Sheet(String name) {
            this.name = sanitizeName(name);
        }

        Sheet add(Object... row) {
            rows.add(new ArrayList<Object>(Arrays.asList(row)));
            return this;
        }

        Sheet addRow(List<Object> row) {
            rows.add(row);
            return this;
        }
    }

    private static String sanitizeName(String n) {
        if (n == null || n.length() == 0) return "Лист1";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < n.length() && sb.length() < 31; i++) {
            char c = n.charAt(i);
            if (c == '[' || c == ']' || c == '*' || c == '?' || c == '/' || c == '\\' || c == ':' || c < 32) c = '_';
            sb.append(c);
        }
        return sb.length() == 0 ? "Лист1" : sb.toString();
    }

    // ------------------------------------------------------------------ public

    static byte[] write(List<Sheet> sheetsIn) {
        List<Sheet> sheets = new ArrayList<Sheet>();
        Set<String> used = new HashSet<String>();
        for (Sheet s : sheetsIn) {
            String nm = s.name;
            int k = 2;
            while (!used.add(nm)) {
                String suf = " (" + (k++) + ")";
                nm = s.name.substring(0, Math.min(31 - suf.length(), s.name.length())) + suf;
            }
            Sheet c = new Sheet(nm);
            c.rows.addAll(s.rows);
            c.colWidths = s.colWidths;
            sheets.add(c);
        }
        if (sheets.isEmpty()) sheets.add(new Sheet("Лист1"));

        // SST
        Map<String, Integer> sstIndex = new LinkedHashMap<String, Integer>();
        int totalStrings = 0;
        for (Sheet sh : sheets) {
            for (List<Object> row : sh.rows) {
                for (Object v : row) {
                    if (v instanceof String && ((String) v).length() > 0) {
                        totalStrings++;
                        String s = truncate((String) v);
                        if (!sstIndex.containsKey(s)) sstIndex.put(s, sstIndex.size());
                    }
                }
            }
        }
        List<SstPart> sstParts = buildSst(sstIndex, totalStrings);

        // Размеры листовых потоков и смещения BOUNDSHEET
        List<byte[]> sheetStreams = new ArrayList<byte[]>();
        for (Sheet sh : sheets) sheetStreams.add(buildSheet(sh, sstIndex));
        int globals = recLen(16) + recLen(2) + recLen(18) + recLen(fontData().length)
                + recLen(20) + recLen(20);
        for (SstPart p : sstParts) globals += 4 + p.data.length;
        for (Sheet sh : sheets) globals += 4 + boundSheetData(sh.name, 0).length;
        globals += 4; // EOF
        int[] offsets = new int[sheets.size()];
        int pos = globals;
        for (int i = 0; i < sheets.size(); i++) {
            offsets[i] = pos;
            pos += sheetStreams.get(i).length;
        }

        ByteArrayOutputStream wb = new ByteArrayOutputStream();
        rec(wb, 0x0809, bofData(0x0005));
        rec(wb, 0x0042, new byte[]{(byte) 0xB0, 0x04}); // CODEPAGE 1200 (UTF-16LE)
        rec(wb, 0x003D, window1Data());
        rec(wb, 0x0031, fontData());
        rec(wb, 0x00E0, xfData(false));
        rec(wb, 0x00E0, xfData(true));
        for (SstPart p : sstParts) rec(wb, p.continueRec ? 0x003C : 0x00FC, p.data);
        for (int i = 0; i < sheets.size(); i++) rec(wb, 0x0085, boundSheetData(sheets.get(i).name, offsets[i]));
        rec(wb, 0x000A, new byte[0]);
        for (byte[] ss : sheetStreams) wb.write(ss, 0, ss.length);
        return wrapCfb(wb.toByteArray());
    }

    private static String truncate(String s) {
        return s.length() > 32767 ? s.substring(0, 32767) : s;
    }

    // ------------------------------------------------------------------ SST

    private static final class SstPart {
        final boolean continueRec;
        final byte[] data;

        SstPart(boolean c, byte[] d) {
            continueRec = c;
            data = d;
        }
    }

    private static boolean needsUnicode(String s) {
        for (int i = 0; i < s.length(); i++) if (s.charAt(i) > 255) return true;
        return false;
    }

    private static List<SstPart> buildSst(Map<String, Integer> index, int totalStrings) {
        // Записи SST/CONTINUE не длиннее 8224 байт. Резать можно только внутри символьных
        // данных строки и только по границе символа: CONTINUE, начавшаяся внутри строки,
        // начинается с байта grbit этой строки; начавшаяся на границе строк - с cch следующей.
        final int cap = 8224;
        List<SstPart> out = new ArrayList<SstPart>();
        ByteArrayOutputStream cur = new ByteArrayOutputStream();
        writeU32(cur, totalStrings);
        writeU32(cur, index.size());
        int capLeft = cap - 8;
        int recNo = 0;
        for (String s : index.keySet()) {
            boolean uni = needsUnicode(s);
            int unit = uni ? 2 : 1;
            int grbit = uni ? 1 : 0;
            if (capLeft < 3 + unit) { // заголовок + хотя бы один символ не помещаются
                out.add(new SstPart(recNo > 0, cur.toByteArray()));
                recNo++;
                cur = new ByteArrayOutputStream();
                capLeft = cap;
            }
            writeU16(cur, s.length());
            cur.write(grbit);
            capLeft -= 3;
            int done = 0;
            while (done < s.length()) {
                int can = Math.min(s.length() - done, capLeft / unit);
                if (can <= 0) { // не должно случаться: см. проверку выше и свежие записи
                    out.add(new SstPart(recNo > 0, cur.toByteArray()));
                    recNo++;
                    cur = new ByteArrayOutputStream();
                    cur.write(grbit);
                    capLeft = cap - 1;
                    can = Math.min(s.length() - done, capLeft / unit);
                }
                for (int i = done; i < done + can; i++) {
                    if (uni) writeU16(cur, s.charAt(i));
                    else cur.write(s.charAt(i) & 0xFF);
                }
                capLeft -= can * unit;
                done += can;
                if (done < s.length()) {
                    out.add(new SstPart(recNo > 0, cur.toByteArray()));
                    recNo++;
                    cur = new ByteArrayOutputStream();
                    cur.write(grbit);
                    capLeft = cap - 1;
                }
            }
        }
        out.add(new SstPart(recNo > 0, cur.toByteArray()));
        return out;
    }

    // ------------------------------------------------------------------ BIFF globals / sheet

    private static byte[] bofData(int type) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        writeU16(o, 0x0600);
        writeU16(o, type);
        writeU16(o, 0x0DBB);
        writeU16(o, 0x07CC);
        writeU32(o, 0);
        writeU32(o, 0x00000106);
        return o.toByteArray();
    }

    private static byte[] window1Data() {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        writeU16(o, 0);       // xWin
        writeU16(o, 0);       // yWin
        writeU16(o, 0x5200);  // dxWin
        writeU16(o, 0x2D00);  // dyWin
        writeU16(o, 0);       // grbit
        writeU16(o, 0);       // itabCur
        writeU16(o, 0);       // itabFirst
        writeU16(o, 1);       // ctabSel
        writeU16(o, 600);     // wTabRatio
        return o.toByteArray();
    }

    private static byte[] fontData() {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        writeU16(o, 200);     // dyHeight (10pt)
        writeU16(o, 0);       // grbit
        writeU16(o, 0x7FFF);  // icv: automatic
        writeU16(o, 400);     // bls
        writeU16(o, 0);       // sss
        o.write(0);           // uls
        o.write(0);           // fam
        o.write(0);           // chs
        String n = "Calibri";
        writeU16(o, n.length());
        o.write(0);
        for (int i = 0; i < n.length(); i++) o.write(n.charAt(i));
        return o.toByteArray();
    }

    private static byte[] xfData(boolean cell) {
        byte[] d = new byte[20];
        // ifnt=0, ifmt=0 (General). flags: bit3 = стиль (xfType) у стиля; у ячейки locked.
        putU16(d, 4, cell ? 0x0001 : 0x0008);
        return d;
    }

    private static byte[] boundSheetData(String name, int offset) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        writeU32(o, offset);
        o.write(0); // hsState: visible
        o.write(0); // dt: worksheet
        boolean uni = needsUnicode(name);
        o.write(Math.min(name.length(), 255));
        o.write(uni ? 1 : 0);
        if (uni) {
            for (int i = 0; i < name.length(); i++) writeU16(o, name.charAt(i));
        } else {
            for (int i = 0; i < name.length(); i++) o.write(name.charAt(i) & 0xFF);
        }
        return o.toByteArray();
    }

    private static byte[] buildSheet(Sheet sh, Map<String, Integer> sstIndex) {
        int maxRow = -1, maxCol = -1;
        for (int r = 0; r < sh.rows.size(); r++) {
            List<Object> row = sh.rows.get(r);
            for (int c = 0; c < row.size(); c++) {
                Object v = row.get(c);
                if (v == null || (v instanceof String && ((String) v).length() == 0)) continue;
                if (r > maxRow) maxRow = r;
                if (c > maxCol) maxCol = c;
            }
        }
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        rec(o, 0x0809, bofData(0x0010));
        ByteArrayOutputStream dim = new ByteArrayOutputStream();
        writeU32(dim, maxRow < 0 ? 0 : 0);
        writeU32(dim, maxRow + 1);
        writeU16(dim, 0);
        writeU16(dim, maxCol + 1);
        writeU16(dim, 0);
        rec(o, 0x0200, dim.toByteArray());
        // Ширина каждого столбца по самому длинному содержимому (обозначение/пояснение/число).
        if (maxCol >= 0) {
            int[] maxChars = new int[maxCol + 1];
            for (int r = 0; r < sh.rows.size(); r++) {
                List<Object> row = sh.rows.get(r);
                int lim = Math.min(row.size(), maxCol + 1);
                for (int c = 0; c < lim; c++) {
                    String txt = cellText(row.get(c));
                    if (txt.length() > maxChars[c]) maxChars[c] = txt.length();
                }
            }
            for (int c = 0; c <= maxCol; c++) {
                int chars;
                if (sh.colWidths != null && c < sh.colWidths.length && sh.colWidths[c] > 0) {
                    chars = sh.colWidths[c];
                } else {
                    chars = maxChars[c] + 2;   // небольшой отступ, чтобы текст не обрезался
                }
                if (chars < 1) chars = 1;
                if (chars > 255) chars = 255;
                ByteArrayOutputStream ci = new ByteArrayOutputStream();
                writeU16(ci, c);
                writeU16(ci, c);
                writeU16(ci, chars * 256);
                writeU16(ci, 0);            // ixfe
                writeU16(ci, 0);            // grbit
                rec(o, 0x007D, ci.toByteArray()); // COLINFO
            }
        }
        for (int r = 0; r < sh.rows.size(); r++) {
            List<Object> row = sh.rows.get(r);
            int firstCol = -1, lastCol = -1;
            for (int c = 0; c < row.size(); c++) {
                Object v = row.get(c);
                if (v == null || (v instanceof String && ((String) v).length() == 0)) continue;
                if (firstCol < 0) firstCol = c;
                lastCol = c;
            }
            if (firstCol < 0) continue;
            ByteArrayOutputStream rd = new ByteArrayOutputStream();
            writeU16(rd, r);
            writeU16(rd, firstCol);
            writeU16(rd, lastCol + 1);
            writeU16(rd, 0x00FF); // miyRw
            writeU16(rd, 0);
            writeU16(rd, 0);
            writeU16(rd, 0);
            writeU16(rd, 0);
            rec(o, 0x0208, rd.toByteArray());
            for (int c = firstCol; c <= lastCol; c++) {
                Object v = row.get(c);
                if (v == null || (v instanceof String && ((String) v).length() == 0)) continue;
                if (v instanceof Number) {
                    double d = ((Number) v).doubleValue();
                    if (Double.isNaN(d) || Double.isInfinite(d)) continue;
                    ByteArrayOutputStream cd = new ByteArrayOutputStream();
                    writeU16(cd, r);
                    writeU16(cd, c);
                    writeU16(cd, 1); // xf: ячейковая запись
                    writeF64(cd, d);
                    rec(o, 0x0203, cd.toByteArray());
                } else {
                    String s = truncate(v instanceof String ? (String) v : String.valueOf(v));
                    Integer idx = sstIndex.get(s);
                    if (idx == null) continue;
                    ByteArrayOutputStream cd = new ByteArrayOutputStream();
                    writeU16(cd, r);
                    writeU16(cd, c);
                    writeU16(cd, 1);
                    writeU32(cd, idx);
                    rec(o, 0x00FD, cd.toByteArray());
                }
            }
        }
        rec(o, 0x000A, new byte[0]);
        return o.toByteArray();
    }

    private static String cellText(Object v) {
        if (v == null) return "";
        if (v instanceof String) return (String) v;
        if (v instanceof Number) {
            double d = ((Number) v).doubleValue();
            if (Double.isNaN(d) || Double.isInfinite(d)) return "";
            if (d == Math.rint(d) && Math.abs(d) < 1e15) return String.valueOf((long) d);
            return String.valueOf(d);
        }
        return String.valueOf(v);
    }

    // ------------------------------------------------------------------ low level

    private static int recLen(int dataLen) {
        return 4 + dataLen;
    }

    private static void rec(ByteArrayOutputStream o, int type, byte[] data) {
        writeU16(o, type);
        writeU16(o, data.length);
        o.write(data, 0, data.length);
    }

    private static void writeU16(ByteArrayOutputStream o, int v) {
        o.write(v & 0xFF);
        o.write((v >> 8) & 0xFF);
    }

    private static void writeU32(ByteArrayOutputStream o, long v) {
        o.write((int) (v & 0xFF));
        o.write((int) ((v >> 8) & 0xFF));
        o.write((int) ((v >> 16) & 0xFF));
        o.write((int) ((v >> 24) & 0xFF));
    }

    private static void writeF64(ByteArrayOutputStream o, double d) {
        long bits = Double.doubleToLongBits(d);
        for (int i = 0; i < 8; i++) o.write((int) ((bits >> (8 * i)) & 0xFF));
    }

    private static void putU16(byte[] b, int off, int v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >> 8);
    }

    private static void putU32(byte[] b, int off, long v) {
        b[off] = (byte) v;
        b[off + 1] = (byte) (v >> 8);
        b[off + 2] = (byte) (v >> 16);
        b[off + 3] = (byte) (v >> 24);
    }

    private static void putU64(byte[] b, int off, long v) {
        for (int i = 0; i < 8; i++) b[off + i] = (byte) (v >> (8 * i));
    }

    // ------------------------------------------------------------------ OLE Compound File (CFB, версия 3, сектор 512)

    private static final int SECT = 512;
    private static final int MINI = 64;
    private static final long ENDOFCHAIN = 0xFFFFFFFEL;
    private static final long FATSECT = 0xFFFFFFFDL;
    private static final long FREESECT = 0xFFFFFFFFL;
    private static final long NOSTREAM = 0xFFFFFFFFL;

    private static int ceilDiv(int a, int b) {
        return (a + b - 1) / b;
    }

    private static byte[] wrapCfb(byte[] stream) {
        boolean mini = stream.length < 4096;
        int miniSectors = mini ? ceilDiv(stream.length, MINI) : 0;
        int miniStreamBytes = miniSectors * MINI;
        int dataSectors = mini ? ceilDiv(miniStreamBytes, SECT) : ceilDiv(stream.length, SECT);
        int miniFatSectors = miniSectors == 0 ? 0 : ceilDiv(miniSectors * 4, SECT);
        int dirSectors = 1;
        int fatSectors = 1;
        while (true) {
            int total = dirSectors + miniFatSectors + fatSectors + dataSectors;
            int need = ceilDiv(total, 128);
            if (need == fatSectors) break;
            fatSectors = need;
        }
        int totalSectors = dirSectors + miniFatSectors + fatSectors + dataSectors;
        int dirStart = 0;
        int miniFatStart = dirStart + dirSectors;
        int fatStart = miniFatStart + miniFatSectors;
        int dataStart = fatStart + fatSectors;

        byte[] file = new byte[(totalSectors + 1) * SECT];
        Arrays.fill(file, (byte) 0);

        // данные потока
        if (mini) {
            System.arraycopy(stream, 0, file, (dataStart + 1) * SECT, stream.length);
        } else {
            System.arraycopy(stream, 0, file, (dataStart + 1) * SECT, stream.length);
        }

        // MiniFAT
        if (miniFatSectors > 0) {
            int base = (miniFatStart + 1) * SECT;
            for (int i = 0; i < miniFatSectors * 128; i++) {
                long v = i < miniSectors - 1 ? i + 1 : (i == miniSectors - 1 ? ENDOFCHAIN : FREESECT);
                putU32(file, base + i * 4, v);
            }
        }

        // FAT
        long[] fat = new long[fatSectors * 128];
        Arrays.fill(fat, FREESECT);
        chain(fat, dirStart, dirSectors);
        if (miniFatSectors > 0) chain(fat, miniFatStart, miniFatSectors);
        for (int i = 0; i < fatSectors; i++) fat[fatStart + i] = FATSECT;
        chain(fat, dataStart, dataSectors);
        for (int s = 0; s < fatSectors; s++) {
            int base = (fatStart + s + 1) * SECT;
            for (int i = 0; i < 128; i++) putU32(file, base + i * 4, fat[s * 128 + i]);
        }

        // каталог
        int dirBase = (dirStart + 1) * SECT;
        writeDirEntry(file, dirBase, "Root Entry", 5, 1, mini ? dataStart : ENDOFCHAIN, mini ? miniStreamBytes : 0);
        writeDirEntry(file, dirBase + 128, "Workbook", 2, -1, mini ? 0 : dataStart, stream.length);
        for (int i = 2; i < 4; i++) writeDirEntry(file, dirBase + i * 128, "", 0, -1, ENDOFCHAIN, 0);

        // заголовок
        byte[] sig = {(byte) 0xD0, (byte) 0xCF, 0x11, (byte) 0xE0, (byte) 0xA1, (byte) 0xB1, 0x1A, (byte) 0xE1};
        System.arraycopy(sig, 0, file, 0, 8);
        putU16(file, 24, 0x003E);  // minor
        putU16(file, 26, 3);       // major (512)
        putU16(file, 28, 0xFFFE);  // byte order
        putU16(file, 30, 9);       // sector shift
        putU16(file, 32, 6);       // mini sector shift
        putU32(file, 40, 0);       // num dir sectors (0 для v3)
        putU32(file, 44, fatSectors);
        putU32(file, 48, dirStart);
        putU32(file, 52, 0);       // transaction
        putU32(file, 56, 4096);    // mini cutoff
        putU32(file, 60, miniFatSectors > 0 ? miniFatStart : ENDOFCHAIN);
        putU32(file, 64, miniFatSectors);
        putU32(file, 68, ENDOFCHAIN); // first DIFAT
        putU32(file, 72, 0);          // num DIFAT
        for (int i = 0; i < 109; i++) {
            putU32(file, 76 + i * 4, i < fatSectors ? fatStart + i : FREESECT);
        }
        return file;
    }

    private static void chain(long[] fat, int start, int count) {
        for (int i = 0; i < count; i++) {
            fat[start + i] = (i == count - 1) ? ENDOFCHAIN : start + i + 1;
        }
    }

    private static void writeDirEntry(byte[] f, int off, String name, int type, int child, long startSector, long size) {
        byte[] nameBytes = new byte[64];
        int n = Math.min(name.length(), 31);
        for (int i = 0; i < n; i++) {
            char c = name.charAt(i);
            nameBytes[i * 2] = (byte) c;
            nameBytes[i * 2 + 1] = (byte) (c >> 8);
        }
        System.arraycopy(nameBytes, 0, f, off, 64);
        putU16(f, off + 64, (n + 1) * 2);
        f[off + 66] = (byte) type;
        f[off + 67] = 1; // color: black
        putU32(f, off + 68, NOSTREAM); // left
        putU32(f, off + 72, NOSTREAM); // right
        putU32(f, off + 76, child < 0 ? NOSTREAM : child);
        putU32(f, off + 116, startSector);
        putU64(f, off + 120, size);
    }
}
