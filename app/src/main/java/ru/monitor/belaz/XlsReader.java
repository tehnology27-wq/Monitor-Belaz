package ru.monitor.belaz;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * Минимальный читатель XLS (BIFF8 в OLE Compound File): листы, SST-строки, NUMBER/LABELSST/LABEL/RK.
 * Нужен для открытия файлов архива аварий из папки Download/Monitor (пишутся Xls.java,
 * но читаются и обычные Excel-файлы без форматированного текста и CONTINUE-разрывов внутри заголовков SST).
 */
final class XlsReader {
    private XlsReader() {}

    private static final long ENDOFCHAIN = 0xFFFFFFFEL;
    private static final long FREESECT = 0xFFFFFFFFL;

    /** Все листы книги: имя -> строки (в порядке книги). */
    static Map<String, List<String[]>> readSheets(byte[] file) throws IOException {
        byte[] wb = extractWorkbook(file);
        return parseWorkbookAll(wb);
    }

    /** Строки листа (первая строка - заголовок, если есть). Предпочтение листам «Архив аварий»/«Customers», иначе первому. */
    static List<String[]> readSheet(byte[] file) throws IOException {
        Map<String, List<String[]>> all = readSheets(file);
        if (all.isEmpty()) throw new IOException("В XLS не найдены листы");
        for (Map.Entry<String, List<String[]>> e : all.entrySet()) {
            if ("Архив аварий".equalsIgnoreCase(e.getKey()) || "Customers".equalsIgnoreCase(e.getKey())) return e.getValue();
        }
        return all.values().iterator().next();
    }

    // ------------------------------------------------------------------ OLE Compound File

    private static int u16(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8);
    }

    private static long u32(byte[] b, int off) {
        return (b[off] & 0xFFL) | ((b[off + 1] & 0xFFL) << 8) | ((b[off + 2] & 0xFFL) << 16) | ((b[off + 3] & 0xFFL) << 24);
    }

    private static byte[] extractWorkbook(byte[] f) throws IOException {
        if (f.length < 512 || (f[0] & 0xFF) != 0xD0 || (f[1] & 0xFF) != 0xCF) {
            throw new IOException("Не OLE-файл");
        }
        int sectSize = 1 << u16(f, 30);
        int miniSize = 1 << u16(f, 32);
        long firstDir = u32(f, 48);
        long miniCutoff = u32(f, 56);
        long firstMiniFat = u32(f, 60);
        long numMiniFat = u32(f, 64);
        long firstDifat = u32(f, 68);
        long numDifat = u32(f, 72);

        List<Long> difat = new ArrayList<Long>();
        for (int i = 0; i < 109; i++) {
            long v = u32(f, 76 + i * 4);
            if (v < FREESECT && v < ENDOFCHAIN) difat.add(v);
        }
        long difatSect = firstDifat;
        int difatCount = 0;
        while (difatSect < ENDOFCHAIN && difatSect != FREESECT && difatCount < numDifat && difatSect * sectSize < f.length) {
            int base = (int) (difatSect + 1) * sectSize;
            int per = sectSize / 4 - 1;
            for (int i = 0; i < per; i++) {
                long v = u32(f, base + i * 4);
                if (v < FREESECT && v < ENDOFCHAIN) difat.add(v);
            }
            difatSect = u32(f, base + per * 4);
            difatCount++;
        }

        // FAT: карта "сектор -> следующий сектор" (позиция FAT-сектора в DIFAT определяет диапазон ключей)
        Map<Long, Long> fat = new TreeMap<Long, Long>();
        for (int idx = 0; idx < difat.size(); idx++) {
            long fs = difat.get(idx);
            int base = (int) (fs + 1) * sectSize;
            if (base >= f.length) continue;
            int per = sectSize / 4;
            for (int i = 0; i < per; i++) {
                int off = base + i * 4;
                if (off + 4 > f.length) break;
                fat.put((long) idx * per + i, u32(f, off));
            }
        }

        // Справочник потоков
        byte[] dirBytes = readChain(f, sectSize, fat, firstDir, Long.MAX_VALUE);
        long rootStart = -1;
        long rootSize = 0;
        long wbStart = -1;
        long wbSize = -1;
        for (int off = 0; off + 128 <= dirBytes.length; off += 128) {
            int type = dirBytes[off + 66] & 0xFF;
            if (type == 0) continue;
            int nameLen = u16(dirBytes, off + 64);   // в байтах, включая завершающий ноль
            StringBuilder nm = new StringBuilder();
            for (int i = 0; i + 1 < Math.max(0, nameLen - 2) && off + i + 1 < dirBytes.length; i += 2) {
                nm.append((char) u16(dirBytes, off + i));
            }
            String name = nm.toString();
            long start = u32(dirBytes, off + 116);
            long size = u32(dirBytes, off + 120);
            if (type == 5) {
                rootStart = start;
                rootSize = size;
            } else if (type == 2 && (name.equalsIgnoreCase("Workbook") || name.equalsIgnoreCase("Book"))) {
                wbStart = start;
                wbSize = size;
            }
        }
        if (wbStart < 0) throw new IOException("В XLS нет потока Workbook");

        if (wbSize < miniCutoff && firstMiniFat < ENDOFCHAIN && numMiniFat > 0 && rootStart >= 0) {
            // мини-поток через MiniFAT
            byte[] miniFatBytes = readChain(f, sectSize, fat, firstMiniFat, numMiniFat * sectSize);
            Map<Long, Long> miniFat = new TreeMap<Long, Long>();
            for (int i = 0; i + 4 <= miniFatBytes.length; i += 4) miniFat.put((long) (i / 4), u32(miniFatBytes, i));
            byte[] miniStream = readChain(f, sectSize, fat, rootStart, rootSize);
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            long sect = wbStart;
            int guard = 0;
            while (sect < ENDOFCHAIN && sect != FREESECT && guard++ < 100000) {
                int base = (int) (sect * miniSize);
                if (base >= miniStream.length) break;
                int n = (int) Math.min(miniSize, wbSize - out.size());
                if (n <= 0) break;
                out.write(miniStream, base, Math.min(n, miniStream.length - base));
                Long nx = miniFat.get(sect);
                sect = nx == null ? ENDOFCHAIN : nx;
            }
            return out.toByteArray();
        }
        return readChain(f, sectSize, fat, wbStart, wbSize);
    }

    private static byte[] readChain(byte[] f, int sectSize, Map<Long, Long> fat, long start, long size) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        long sect = start;
        int guard = 0;
        while (sect < ENDOFCHAIN && sect != FREESECT && guard++ < 1000000) {
            int base = (int) ((sect + 1) * sectSize);
            if (base >= f.length) throw new IOException("Сектор OLE за пределами файла");
            int n = (int) Math.min(sectSize, f.length - base);
            if (size != Long.MAX_VALUE) n = (int) Math.min(n, size - out.size());
            if (n <= 0) break;
            out.write(f, base, n);
            if (size != Long.MAX_VALUE && out.size() >= size) break;
            Long nx = fat.get(sect);
            sect = nx == null ? ENDOFCHAIN : nx;
        }
        return out.toByteArray();
    }

    // ------------------------------------------------------------------ BIFF8

    private static final class SheetInfo {
        String name;
        int offset;
    }

    private static Map<String, List<String[]>> parseWorkbookAll(byte[] wb) throws IOException {
        List<SheetInfo> sheets = new ArrayList<SheetInfo>();
        List<String> sst = null;
        int pos = 0;
        while (pos + 4 <= wb.length) {
            int type = u16(wb, pos);
            int len = u16(wb, pos + 2);
            int data = pos + 4;
            if (data + len > wb.length) len = wb.length - data;
            if (type == 0x0085 && len >= 8) {           // BOUNDSHEET
                SheetInfo si = new SheetInfo();
                si.offset = (int) u32(wb, data);
                int nl = wb[data + 6] & 0xFF;
                boolean uni = (wb[data + 7] & 1) != 0;
                si.name = decode(wb, data + 8, nl, uni);
                sheets.add(si);
            } else if (type == 0x00FC) {               // SST + CONTINUE
                List<byte[]> segs = new ArrayList<byte[]>();
                segs.add(slice(wb, data, len));
                int p2 = data + len;
                while (p2 + 4 <= wb.length && u16(wb, p2) == 0x003C) {
                    int l2 = u16(wb, p2 + 2);
                    if (p2 + 4 + l2 > wb.length) l2 = wb.length - (p2 + 4);
                    segs.add(slice(wb, p2 + 4, l2));
                    p2 += 4 + l2;
                }
                sst = parseSst(segs);
                pos = p2;
                continue;
            }
            pos = data + len;
        }
        if (sheets.isEmpty()) throw new IOException("В XLS не найдены листы");
        Map<String, List<String[]>> out = new LinkedHashMap<String, List<String[]>>();
        for (SheetInfo si : sheets) {
            String base = si.name == null ? "" : si.name;
            String key = base;
            int k = 2;
            while (out.containsKey(key)) key = base + " (" + (k++) + ")";
            out.put(key, parseSheet(wb, si.offset, sst));
        }
        return out;
    }

    private static byte[] slice(byte[] b, int off, int len) {
        byte[] r = new byte[len];
        System.arraycopy(b, off, r, 0, len);
        return r;
    }

    private static String decode(byte[] b, int off, int nChars, boolean unicode) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < nChars; i++) {
            if (unicode) sb.append((char) u16(b, off + i * 2));
            else sb.append((char) (b[off + i] & 0xFF));
        }
        return sb.toString();
    }

    /** Курсор по сегментам SST (+CONTINUE): внутри строк на границе сегмента пропускается байт grbit. */
    private static final class SstCursor {
        final List<byte[]> segs;
        int seg;
        int pos;

        SstCursor(List<byte[]> s) {
            segs = s;
        }

        boolean nextSeg() {
            if (seg + 1 < segs.size()) {
                seg++;
                pos = 0;
                return true;
            }
            return false;
        }

        int readU8Plain() throws IOException {
            while (pos >= segs.get(seg).length) {
                if (!nextSeg()) throw new IOException("SST обрезан");
            }
            return segs.get(seg)[pos++] & 0xFF;
        }

        int readU16Plain() throws IOException {
            return readU8Plain() | (readU8Plain() << 8);
        }

        long readU32Plain() throws IOException {
            return readU8Plain() | (readU8Plain() << 8) | (readU8Plain() << 16) | ((long) readU8Plain() << 24);
        }

        void skipPlain(long n) throws IOException {
            while (n > 0) {
                int avail = segs.get(seg).length - pos;
                if (avail <= 0) {
                    if (!nextSeg()) throw new IOException("SST обрезан при пропуске");
                    continue;
                }
                int take = (int) Math.min(n, avail);
                pos += take;
                n -= take;
            }
        }

        String readChars(int count, boolean unicode) throws IOException {
            StringBuilder sb = new StringBuilder();
            boolean uni = unicode;
            int left = count;
            while (left > 0) {
                int unit = uni ? 2 : 1;
                int avail = segs.get(seg).length - pos;
                int can = avail / unit;
                if (can == 0) {
                    if (!nextSeg()) throw new IOException("SST обрезан в строке");
                    int flag = segs.get(seg)[pos++] & 0xFF;   // grbit продолжения
                    uni = (flag & 1) != 0;
                    continue;
                }
                int take = Math.min(left, can);
                for (int i = 0; i < take; i++) {
                    if (uni) sb.append((char) u16(segs.get(seg), pos + i * 2));
                    else sb.append((char) (segs.get(seg)[pos + i] & 0xFF));
                }
                pos += take * unit;
                left -= take;
                if (left > 0 && pos >= segs.get(seg).length) {
                    if (!nextSeg()) throw new IOException("SST обрезан в строке");
                    int flag = segs.get(seg)[pos++] & 0xFF;
                    uni = (flag & 1) != 0;
                }
            }
            return sb.toString();
        }
    }

    private static List<String> parseSst(List<byte[]> segs) throws IOException {
        List<String> out = new ArrayList<String>();
        if (segs.isEmpty()) return out;
        SstCursor c = new SstCursor(segs);
        c.readU32Plain();                       // всего строк (с повторами)
        long uniq = c.readU32Plain();
        for (long i = 0; i < uniq; i++) {
            int cch = c.readU16Plain();
            int grbit = c.readU8Plain();
            boolean rich = (grbit & 0x08) != 0;
            boolean ext = (grbit & 0x04) != 0;
            int runs = rich ? c.readU16Plain() : 0;
            long extLen = ext ? c.readU32Plain() : 0;
            String s = c.readChars(cch, (grbit & 1) != 0);
            if (rich) c.skipPlain(runs * 4L);
            if (ext) c.skipPlain(extLen);
            out.add(s);
        }
        return out;
    }

    private static List<String[]> parseSheet(byte[] wb, int offset, List<String> sst) throws IOException {
        Map<Integer, Map<Integer, String>> cells = new TreeMap<Integer, Map<Integer, String>>();
        int maxRow = -1;
        int maxCol = -1;
        int pos = offset;
        boolean firstBof = true;
        while (pos + 4 <= wb.length) {
            int type = u16(wb, pos);
            int len = u16(wb, pos + 2);
            int d = pos + 4;
            if (d + len > wb.length) len = wb.length - d;
            pos = d + len;
            if (type == 0x0809) {                    // BOF листа
                if (!firstBof) break;
                firstBof = false;
                continue;
            }
            if (type == 0x000A) break;               // EOF листа
            int row = -1, col = -1;
            String val = null;
            if (type == 0x0203 && len >= 14) {       // NUMBER
                row = u16(wb, d);
                col = u16(wb, d + 2);
                long bits = 0;
                for (int i = 0; i < 8; i++) bits |= (wb[d + 6 + i] & 0xFFL) << (8 * i);
                val = formatNum(Double.longBitsToDouble(bits));
            } else if (type == 0x00FD && len >= 10 && sst != null) {  // LABELSST
                row = u16(wb, d);
                col = u16(wb, d + 2);
                long idx = u32(wb, d + 6);
                val = idx < sst.size() ? sst.get((int) idx) : "";
            } else if (type == 0x0204 && len >= 8) { // LABEL
                row = u16(wb, d);
                col = u16(wb, d + 2);
                int nl = u16(wb, d + 6);
                boolean uni = len >= 9 && (wb[d + 8] & 1) != 0;
                val = decode(wb, d + (uni ? 9 : 9), nl, uni);
            } else if (type == 0x027E && len >= 10) { // RK
                row = u16(wb, d);
                col = u16(wb, d + 2);
                val = formatNum(decodeRk(u32(wb, d + 6)));
            } else if (type == 0x00BD && len >= 6) { // MULRK
                row = u16(wb, d);
                int firstCol = u16(wb, d + 2);
                int lastCol = u16(wb, d + len - 2);
                for (int cc = firstCol; cc <= lastCol; cc++) {
                    int off = d + 6 + (cc - firstCol) * 6;
                    if (off + 6 > d + len) break;
                    put(cells, row, cc, formatNum(decodeRk(u32(wb, off + 2))));
                }
                maxRow = Math.max(maxRow, row);
                maxCol = Math.max(maxCol, lastCol);
                continue;
            } else if (type == 0x0205 && len >= 8) { // BOOLERR
                row = u16(wb, d);
                col = u16(wb, d + 2);
                val = (wb[d + 6] & 0xFF) != 0 ? "TRUE" : "FALSE";
            }
            if (row >= 0 && val != null) {
                put(cells, row, col, val);
                maxRow = Math.max(maxRow, row);
                maxCol = Math.max(maxCol, col);
            }
        }
        List<String[]> rows = new ArrayList<String[]>();
        for (int r = 0; r <= maxRow; r++) {
            String[] line = new String[maxCol + 1];
            for (int cc = 0; cc <= maxCol; cc++) line[cc] = "";
            Map<Integer, String> rm = cells.get(r);
            if (rm != null) {
                for (Map.Entry<Integer, String> e : rm.entrySet()) line[e.getKey()] = e.getValue();
            }
            rows.add(line);
        }
        return rows;
    }

    private static void put(Map<Integer, Map<Integer, String>> cells, int row, int col, String val) {
        Map<Integer, String> m = cells.get(row);
        if (m == null) {
            m = new TreeMap<Integer, String>();
            cells.put(row, m);
        }
        m.put(col, val);
    }

    private static double decodeRk(long rk) {
        if ((rk & 2) != 0) {
            long v = rk >> 2;
            if ((rk & 0x20000000L) != 0) v |= ~0x3FFFFFFFL;
            double d = (double) v;
            return (rk & 1) != 0 ? d / 100.0 : d;
        }
        long bits = (rk & 0xFFFFFFFCL) << 32;
        double d = Double.longBitsToDouble(bits);
        return (rk & 1) != 0 ? d / 100.0 : d;
    }

    private static String formatNum(double d) {
        if (Double.isNaN(d) || Double.isInfinite(d)) return "";
        if (d == Math.rint(d) && Math.abs(d) < 1e15) return String.valueOf((long) d);
        return BigDecimal.valueOf(d).stripTrailingZeros().toPlainString();
    }
}
