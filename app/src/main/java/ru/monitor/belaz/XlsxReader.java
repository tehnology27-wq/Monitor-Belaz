package ru.monitor.belaz;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

/**
 * Минимальный читатель XLSX (OpenXML): общая таблица строк (sharedStrings) и первый лист.
 * Нужен для открытия архивов аварий оригинальной программы (Лист1.xlsx, лист Customers).
 * Поддерживаются типы ячеек s (общая строка), inlineStr, str и обычные значения (числа как есть).
 */
final class XlsxReader {
    private XlsxReader() {}

    static boolean isXlsx(byte[] data) {
        return data != null && data.length >= 4
                && (data[0] & 0xFF) == 0x50 && (data[1] & 0xFF) == 0x4B
                && data[2] == 3 && data[3] == 4;
    }

    /** Строки первого листа (первая строка - заголовок, если есть), все строки выровнены по числу столбцов. */
    static List<String[]> readSheet(byte[] data) throws Exception {
        byte[] sharedXml = null;
        byte[] sheetXml = null;
        ZipInputStream zin = new ZipInputStream(new ByteArrayInputStream(data));
        ZipEntry e;
        while ((e = zin.getNextEntry()) != null) {
            String name = e.getName();
            if ("xl/sharedStrings.xml".equals(name)) {
                sharedXml = readAll(zin);
            } else if ("xl/worksheets/sheet1.xml".equals(name)) {
                sheetXml = readAll(zin);
            } else if (sheetXml == null && name.startsWith("xl/worksheets/") && name.endsWith(".xml")) {
                sheetXml = readAll(zin);
            }
        }
        zin.close();
        if (sheetXml == null) throw new IOException("В XLSX не найден лист");
        List<String> shared = sharedXml == null ? new ArrayList<String>() : parseShared(sharedXml);
        return parseSheet(sheetXml, shared);
    }

    private static byte[] readAll(ZipInputStream zin) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = zin.read(buf)) > 0) o.write(buf, 0, n);
        return o.toByteArray();
    }

    private static Document parseXml(byte[] xml) throws Exception {
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(true);
        try {
            f.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        } catch (Exception ignored) {
        }
        DocumentBuilder b = f.newDocumentBuilder();
        return b.parse(new ByteArrayInputStream(xml));
    }

    private static String local(Node n) {
        String ln = n.getLocalName();
        return ln == null ? n.getNodeName() : ln;
    }

    private static List<Element> children(Element parent, String name) {
        List<Element> out = new ArrayList<Element>();
        NodeList nl = parent.getChildNodes();
        for (int i = 0; i < nl.getLength(); i++) {
            Node c = nl.item(i);
            if (c instanceof Element && name.equals(local(c))) out.add((Element) c);
        }
        return out;
    }

    private static List<Element> descendants(Element parent, String name) {
        List<Element> out = new ArrayList<Element>();
        collect(parent, name, out);
        return out;
    }

    private static void collect(Node n, String name, List<Element> out) {
        NodeList nl = n.getChildNodes();
        for (int i = 0; i < nl.getLength(); i++) {
            Node c = nl.item(i);
            if (c instanceof Element) {
                if (name.equals(local(c))) out.add((Element) c);
                collect(c, name, out);
            }
        }
    }

    private static String textOfT(Element parent) {
        StringBuilder sb = new StringBuilder();
        for (Element t : descendants(parent, "t")) sb.append(t.getTextContent());
        return sb.toString();
    }

    private static List<String> parseShared(byte[] xml) throws Exception {
        Document doc = parseXml(xml);
        List<String> out = new ArrayList<String>();
        for (Element si : descendants(doc.getDocumentElement(), "si")) {
            out.add(textOfT(si));
        }
        return out;
    }

    private static int colIndex(String ref, int fallback) {
        if (ref == null) return fallback;
        int col = 0;
        boolean any = false;
        for (int i = 0; i < ref.length(); i++) {
            char c = ref.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                col = col * 26 + (c - 'A' + 1);
                any = true;
            } else if (c >= 'a' && c <= 'z') {
                col = col * 26 + (c - 'a' + 1);
                any = true;
            } else {
                break;
            }
        }
        return any ? col - 1 : fallback;
    }

    private static List<String[]> parseSheet(byte[] xml, List<String> shared) throws Exception {
        Document doc = parseXml(xml);
        List<String[]> raw = new ArrayList<String[]>();
        int maxCol = -1;
        for (Element row : descendants(doc.getDocumentElement(), "row")) {
            List<String> cells = new ArrayList<String>();
            int nextCol = 0;
            for (Element c : children(row, "c")) {
                int idx = colIndex(c.getAttribute("r"), nextCol);
                String type = c.getAttribute("t");
                String val = "";
                List<Element> vs = children(c, "v");
                List<Element> iss = children(c, "is");
                if ("s".equals(type) && !vs.isEmpty()) {
                    try {
                        int si = Integer.parseInt(vs.get(0).getTextContent().trim());
                        val = si >= 0 && si < shared.size() ? shared.get(si) : "";
                    } catch (NumberFormatException ignored) {
                        val = "";
                    }
                } else if ("inlineStr".equals(type) && !iss.isEmpty()) {
                    val = textOfT(iss.get(0));
                } else if (!vs.isEmpty()) {
                    val = vs.get(0).getTextContent();
                }
                while (cells.size() <= idx) cells.add("");
                cells.set(idx, val == null ? "" : val);
                nextCol = idx + 1;
                if (idx > maxCol) maxCol = idx;
            }
            raw.add(cells.toArray(new String[cells.size()]));
        }
        int width = maxCol + 1;
        List<String[]> out = new ArrayList<String[]>(raw.size());
        for (String[] r : raw) {
            String[] line = new String[width];
            for (int i = 0; i < width; i++) line[i] = i < r.length && r[i] != null ? r[i] : "";
            out.add(line);
        }
        return out;
    }
}
