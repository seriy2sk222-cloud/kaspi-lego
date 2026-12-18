package kz.evrika.kaspilego.core;

import org.w3c.dom.Document;
import org.w3c.dom.Element;
import org.w3c.dom.Node;
import org.w3c.dom.NodeList;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;

/** Читает первый лист .xlsx: строки → ячейки (String, Double или null). */
public final class XlsxReader {
    private XlsxReader() { }

    public static List<List<Object>> readFirstSheet(InputStream in) throws Exception {
        Map<String, byte[]> files = new HashMap<>();
        try (ZipInputStream z = new ZipInputStream(in)) {
            ZipEntry e;
            while ((e = z.getNextEntry()) != null) {
                String n = e.getName();
                if (n.startsWith("xl/") && n.endsWith(".xml") || n.endsWith(".rels"))
                    files.put(n, readAll(z));
            }
        }
        DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
        f.setNamespaceAware(false);
        DocumentBuilder db = f.newDocumentBuilder();

        // путь к первому листу: workbook.xml → r:id → workbook.xml.rels
        String sheetPath = "xl/worksheets/sheet1.xml";
        byte[] wbx = files.get("xl/workbook.xml");
        byte[] rels = files.get("xl/_rels/workbook.xml.rels");
        if (wbx != null && rels != null) {
            Element sh = (Element) db.parse(new ByteArrayInputStream(wbx)).getElementsByTagName("sheet").item(0);
            if (sh != null) {
                String rid = sh.getAttribute("r:id");
                NodeList rl = db.parse(new ByteArrayInputStream(rels)).getElementsByTagName("Relationship");
                for (int k = 0; k < rl.getLength(); k++) {
                    Element r = (Element) rl.item(k);
                    if (rid.equals(r.getAttribute("Id"))) {
                        String t = r.getAttribute("Target");
                        sheetPath = t.startsWith("/") ? t.substring(1) : "xl/" + t;
                    }
                }
            }
        }

        List<String> shared = new ArrayList<>();
        byte[] ss = files.get("xl/sharedStrings.xml");
        if (ss != null) {
            NodeList si = db.parse(new ByteArrayInputStream(ss)).getElementsByTagName("si");
            for (int k = 0; k < si.getLength(); k++) shared.add(textOf((Element) si.item(k)));
        }

        byte[] sheet = files.get(sheetPath);
        if (sheet == null) throw new IOException("В файле нет листа " + sheetPath);
        Document d = db.parse(new ByteArrayInputStream(sheet));
        List<List<Object>> rows = new ArrayList<>();
        NodeList rowNodes = d.getElementsByTagName("row");
        for (int k = 0; k < rowNodes.getLength(); k++) {
            Element row = (Element) rowNodes.item(k);
            int rn = parseIntSafe(row.getAttribute("r"), rows.size() + 1);
            while (rows.size() < rn - 1) rows.add(new ArrayList<>());
            List<Object> cells = new ArrayList<>();
            NodeList cs = row.getElementsByTagName("c");
            for (int j = 0; j < cs.getLength(); j++) {
                Element c = (Element) cs.item(j);
                int col = colIndex(c.getAttribute("r"), cells.size());
                while (cells.size() < col) cells.add(null);
                String t = c.getAttribute("t");
                String v = childText(c, "v");
                Object val;
                if ("s".equals(t)) {
                    int idx = parseIntSafe(v, -1);
                    val = idx >= 0 && idx < shared.size() ? shared.get(idx) : null;
                } else if ("inlineStr".equals(t)) {
                    Node is = c.getElementsByTagName("is").item(0);
                    val = is == null ? null : textOf((Element) is);
                } else if ("str".equals(t) || "e".equals(t)) {
                    val = v;
                } else if ("b".equals(t)) {
                    val = "1".equals(v) ? "TRUE" : "FALSE";
                } else {
                    val = (v == null || v.isEmpty()) ? null : Double.valueOf(v);
                }
                cells.add(val);
            }
            rows.add(cells);
        }
        return rows;
    }

    private static String textOf(Element e) {
        StringBuilder b = new StringBuilder();
        NodeList ts = e.getElementsByTagName("t");
        for (int k = 0; k < ts.getLength(); k++) {
            // фонетические подсказки (rPh) не берём
            Node p = ts.item(k).getParentNode();
            if (p != null && "rPh".equals(p.getNodeName())) continue;
            b.append(ts.item(k).getTextContent());
        }
        return b.toString();
    }

    private static String childText(Element e, String tag) {
        NodeList l = e.getElementsByTagName(tag);
        return l.getLength() == 0 ? null : l.item(0).getTextContent();
    }

    private static int colIndex(String ref, int dflt) {
        if (ref == null || ref.isEmpty()) return dflt;
        int n = 0, k = 0;
        while (k < ref.length() && Character.isLetter(ref.charAt(k))) {
            n = n * 26 + (Character.toUpperCase(ref.charAt(k)) - 'A' + 1);
            k++;
        }
        return n == 0 ? dflt : n - 1;
    }

    private static int parseIntSafe(String s, int dflt) {
        try { return Integer.parseInt(s.trim()); } catch (Exception e) { return dflt; }
    }

    static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) o.write(buf, 0, n);
        return o.toByteArray();
    }
}
