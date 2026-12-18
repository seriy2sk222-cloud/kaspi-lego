package kz.evrika.kaspilego.core;

import java.io.IOException;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

/** Простой генератор .xlsx: стили (шрифт, заливка, рамка, формат), объединения, формулы, закрепление, фильтр. */
public final class XlsxWriter {

    /** Стиль ячейки. Изменяемый, копируется через with…(). */
    public static final class Style {
        boolean bold; String color = null; String fill = null; String numFmt = null;
        boolean center = false; boolean wrap = false; boolean vtop = false; int border = 0; // 0 нет, 1 тонкая, 2 разделитель сверху

        public Style copy() {
            Style s = new Style();
            s.bold = bold; s.color = color; s.fill = fill; s.numFmt = numFmt;
            s.center = center; s.wrap = wrap; s.vtop = vtop; s.border = border;
            return s;
        }
        public Style bold(boolean b) { Style s = copy(); s.bold = b; return s; }
        public Style color(String c) { Style s = copy(); s.color = c; return s; }
        public Style fill(String f) { Style s = copy(); s.fill = f; return s; }
        public Style fmt(String f) { Style s = copy(); s.numFmt = f; return s; }
        public Style center(boolean c) { Style s = copy(); s.center = c; return s; }
        public Style wrap(boolean w) { Style s = copy(); s.wrap = w; return s; }
        public Style vtop(boolean v) { Style s = copy(); s.vtop = v; return s; }
        public Style border(int b) { Style s = copy(); s.border = b; return s; }

        String fontKey() { return bold + "|" + color; }
        String key() { return fontKey() + "|" + fill + "|" + numFmt + "|" + center + "|" + wrap + "|" + vtop + "|" + border; }
    }

    public static final class Cell { Object value; Style style; }

    public static final class Sheet {
        final String name;
        final TreeMap<Integer, TreeMap<Integer, Cell>> rows = new TreeMap<>();
        final List<String> merges = new ArrayList<>();
        final Map<Integer, Double> widths = new TreeMap<>();
        final Map<Integer, Double> heights = new TreeMap<>();
        String freeze = null, autoFilter = null;

        Sheet(String name) { this.name = name; }

        /** row, col — с 1. value: Number, String; строка с '=' — формула. */
        public Cell set(int row, int col, Object value, Style style) {
            Cell c = cell(row, col);
            c.value = value;
            if (style != null) c.style = style;
            return c;
        }
        public Cell cell(int row, int col) {
            TreeMap<Integer, Cell> r = rows.computeIfAbsent(row, k -> new TreeMap<>());
            return r.computeIfAbsent(col, k -> new Cell());
        }
        public void style(int row, int col, Style st) { cell(row, col).style = st; }
        public Style styleOf(int row, int col) { Cell c = cell(row, col); return c.style == null ? new Style() : c.style; }
        public void merge(int r1, int c1, int r2, int c2) { merges.add(ref(r1, c1) + ":" + ref(r2, c2)); }
        public void width(int col, double w) { widths.put(col, w); }
        public void height(int row, double h) { heights.put(row, h); }
        public void freeze(String cellRef) { freeze = cellRef; }
        public void autoFilter(String range) { autoFilter = range; }
    }

    private final List<Sheet> sheets = new ArrayList<>();

    public Sheet addSheet(String name) { Sheet s = new Sheet(name); sheets.add(s); return s; }

    public static String colName(int col) {
        StringBuilder b = new StringBuilder();
        while (col > 0) { int m = (col - 1) % 26; b.insert(0, (char) ('A' + m)); col = (col - 1) / 26; }
        return b.toString();
    }
    public static String ref(int row, int col) { return colName(col) + row; }

    // ── запись ──
    public void save(OutputStream out) throws IOException {
        // реестр стилей
        Map<String, Integer> fonts = new LinkedHashMap<>(), fills = new LinkedHashMap<>(), fmts = new LinkedHashMap<>(), xfs = new LinkedHashMap<>();
        List<Style> xfList = new ArrayList<>();
        fonts.put(new Style().fontKey(), 0);
        fills.put("none", 0); fills.put("gray125", 1);
        Style dflt = new Style();
        xfs.put(dflt.key(), 0); xfList.add(dflt);
        for (Sheet sh : sheets)
            for (TreeMap<Integer, Cell> r : sh.rows.values())
                for (Cell c : r.values()) {
                    Style s = c.style == null ? dflt : c.style;
                    if (!xfs.containsKey(s.key())) { xfs.put(s.key(), xfList.size()); xfList.add(s); }
                    if (!fonts.containsKey(s.fontKey())) fonts.put(s.fontKey(), fonts.size());
                    if (s.fill != null && !fills.containsKey(s.fill)) fills.put(s.fill, fills.size());
                    if (s.numFmt != null && builtinFmt(s.numFmt) < 0 && !fmts.containsKey(s.numFmt)) fmts.put(s.numFmt, 164 + fmts.size());
                }

        ZipOutputStream z = new ZipOutputStream(out);
        StringBuilder ct = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n<Types xmlns=\"http://schemas.openxmlformats.org/package/2006/content-types\">"
                + "<Default Extension=\"rels\" ContentType=\"application/vnd.openxmlformats-package.relationships+xml\"/>"
                + "<Default Extension=\"xml\" ContentType=\"application/xml\"/>"
                + "<Override PartName=\"/xl/workbook.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml\"/>"
                + "<Override PartName=\"/xl/styles.xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml\"/>");
        for (int k = 1; k <= sheets.size(); k++)
            ct.append("<Override PartName=\"/xl/worksheets/sheet").append(k).append(".xml\" ContentType=\"application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml\"/>");
        ct.append("</Types>");
        put(z, "[Content_Types].xml", ct.toString());
        put(z, "_rels/.rels", "<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">"
                + "<Relationship Id=\"rId1\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument\" Target=\"xl/workbook.xml\"/></Relationships>");

        StringBuilder wb = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n<workbook xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\"><sheets>");
        StringBuilder wr = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n<Relationships xmlns=\"http://schemas.openxmlformats.org/package/2006/relationships\">");
        StringBuilder names = new StringBuilder();
        for (int k = 1; k <= sheets.size(); k++) {
            Sheet sh = sheets.get(k - 1);
            wb.append("<sheet name=\"").append(esc(sh.name)).append("\" sheetId=\"").append(k).append("\" r:id=\"rId").append(k).append("\"/>");
            wr.append("<Relationship Id=\"rId").append(k).append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet\" Target=\"worksheets/sheet").append(k).append(".xml\"/>");
            if (sh.autoFilter != null) {
                String[] p = sh.autoFilter.split(":");
                names.append("<definedName name=\"_xlnm._FilterDatabase\" localSheetId=\"").append(k - 1).append("\" hidden=\"1\">'")
                        .append(esc(sh.name.replace("'", "''"))).append("'!").append(abs(p[0])).append(":").append(abs(p[1])).append("</definedName>");
            }
        }
        wb.append("</sheets>");
        if (names.length() > 0) wb.append("<definedNames>").append(names).append("</definedNames>");
        wb.append("<calcPr calcId=\"191029\" fullCalcOnLoad=\"1\"/></workbook>");
        wr.append("<Relationship Id=\"rId").append(sheets.size() + 1).append("\" Type=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles\" Target=\"styles.xml\"/></Relationships>");
        put(z, "xl/workbook.xml", wb.toString());
        put(z, "xl/_rels/workbook.xml.rels", wr.toString());

        // styles.xml
        StringBuilder st = new StringBuilder("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n<styleSheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\">");
        if (!fmts.isEmpty()) {
            st.append("<numFmts count=\"").append(fmts.size()).append("\">");
            for (Map.Entry<String, Integer> e : fmts.entrySet())
                st.append("<numFmt numFmtId=\"").append(e.getValue()).append("\" formatCode=\"").append(esc(e.getKey())).append("\"/>");
            st.append("</numFmts>");
        }
        st.append("<fonts count=\"").append(fonts.size()).append("\">");
        for (String fk : fonts.keySet()) {
            String[] p = fk.split("\\|");
            st.append("<font>");
            if ("true".equals(p[0])) st.append("<b/>");
            st.append("<sz val=\"10\"/>");
            if (!"null".equals(p[1])) st.append("<color rgb=\"FF").append(p[1]).append("\"/>");
            st.append("<name val=\"Arial\"/><family val=\"2\"/></font>");
        }
        st.append("</fonts><fills count=\"").append(fills.size()).append("\"><fill><patternFill patternType=\"none\"/></fill><fill><patternFill patternType=\"gray125\"/></fill>");
        for (String fk : fills.keySet()) {
            if (fk.equals("none") || fk.equals("gray125")) continue;
            st.append("<fill><patternFill patternType=\"solid\"><fgColor rgb=\"FF").append(fk).append("\"/><bgColor indexed=\"64\"/></patternFill></fill>");
        }
        String thin = "style=\"thin\"><color rgb=\"FFBFBFBF\"/>";
        st.append("</fills><borders count=\"3\"><border><left/><right/><top/><bottom/><diagonal/></border>")
          .append("<border><left ").append(thin).append("</left><right ").append(thin).append("</right><top ").append(thin).append("</top><bottom ").append(thin).append("</bottom><diagonal/></border>")
          .append("<border><left ").append(thin).append("</left><right ").append(thin).append("</right><top style=\"medium\"><color rgb=\"FF1F4E79\"/></top><bottom ").append(thin).append("</bottom><diagonal/></border>")
          .append("</borders><cellStyleXfs count=\"1\"><xf numFmtId=\"0\" fontId=\"0\" fillId=\"0\" borderId=\"0\"/></cellStyleXfs>");
        st.append("<cellXfs count=\"").append(xfList.size()).append("\">");
        for (Style s : xfList) {
            int nf = s.numFmt == null ? 0 : (builtinFmt(s.numFmt) >= 0 ? builtinFmt(s.numFmt) : fmts.get(s.numFmt));
            int fi = fonts.get(s.fontKey());
            int fl = s.fill == null ? 0 : fills.get(s.fill);
            st.append("<xf numFmtId=\"").append(nf).append("\" fontId=\"").append(fi).append("\" fillId=\"").append(fl)
              .append("\" borderId=\"").append(s.border).append("\" xfId=\"0\"");
            if (nf != 0) st.append(" applyNumberFormat=\"1\"");
            if (fi != 0) st.append(" applyFont=\"1\"");
            if (fl != 0) st.append(" applyFill=\"1\"");
            if (s.border != 0) st.append(" applyBorder=\"1\"");
            if (s.center || s.wrap || s.vtop) {
                st.append(" applyAlignment=\"1\"><alignment");
                if (s.center) st.append(" horizontal=\"center\" vertical=\"center\"");
                else if (s.vtop) st.append(" vertical=\"top\"");
                if (s.wrap) st.append(" wrapText=\"1\"");
                st.append("/></xf>");
            } else st.append("/>");
        }
        st.append("</cellXfs><cellStyles count=\"1\"><cellStyle name=\"Normal\" xfId=\"0\" builtinId=\"0\"/></cellStyles></styleSheet>");
        put(z, "xl/styles.xml", st.toString());

        for (int k = 1; k <= sheets.size(); k++) {
            Sheet sh = sheets.get(k - 1);
            StringBuilder x = new StringBuilder(1 << 16);
            x.append("<?xml version=\"1.0\" encoding=\"UTF-8\" standalone=\"yes\"?>\n<worksheet xmlns=\"http://schemas.openxmlformats.org/spreadsheetml/2006/main\" xmlns:r=\"http://schemas.openxmlformats.org/officeDocument/2006/relationships\">");
            if (sh.freeze != null) {
                int[] rc = parseRef(sh.freeze);
                x.append("<sheetViews><sheetView workbookViewId=\"0\"");
                if (k == 1) x.append(" tabSelected=\"1\"");
                x.append("><pane");
                if (rc[1] > 1) x.append(" xSplit=\"").append(rc[1] - 1).append("\"");
                if (rc[0] > 1) x.append(" ySplit=\"").append(rc[0] - 1).append("\"");
                String pane = rc[0] > 1 && rc[1] > 1 ? "bottomRight" : (rc[0] > 1 ? "bottomLeft" : "topRight");
                x.append(" topLeftCell=\"").append(sh.freeze).append("\" activePane=\"").append(pane).append("\" state=\"frozen\"/>")
                 .append("<selection pane=\"").append(pane).append("\"/></sheetView></sheetViews>");
            }
            x.append("<sheetFormatPr defaultRowHeight=\"12.75\"/>");
            if (!sh.widths.isEmpty()) {
                x.append("<cols>");
                for (Map.Entry<Integer, Double> e : sh.widths.entrySet())
                    x.append("<col min=\"").append(e.getKey()).append("\" max=\"").append(e.getKey()).append("\" width=\"").append(e.getValue()).append("\" customWidth=\"1\"/>");
                x.append("</cols>");
            }
            x.append("<sheetData>");
            for (Map.Entry<Integer, TreeMap<Integer, Cell>> re : sh.rows.entrySet()) {
                int r = re.getKey();
                x.append("<row r=\"").append(r).append("\"");
                Double h = sh.heights.get(r);
                if (h != null) x.append(" ht=\"").append(h).append("\" customHeight=\"1\"");
                x.append(">");
                for (Map.Entry<Integer, Cell> ce : re.getValue().entrySet()) {
                    Cell c = ce.getValue();
                    int sid = xfs.get((c.style == null ? dflt : c.style).key());
                    String rf = ref(r, ce.getKey());
                    Object v = c.value;
                    x.append("<c r=\"").append(rf).append("\"");
                    if (sid != 0) x.append(" s=\"").append(sid).append("\"");
                    if (v == null || (v instanceof String && ((String) v).isEmpty())) {
                        x.append("/>");
                    } else if (v instanceof Number) {
                        double d = ((Number) v).doubleValue();
                        x.append("><v>").append(d == Math.rint(d) && Math.abs(d) < 1e15 ? Long.toString((long) d) : Double.toString(d)).append("</v></c>");
                    } else {
                        String s = v.toString();
                        if (s.startsWith("=")) x.append("><f>").append(esc(s.substring(1))).append("</f></c>");
                        else x.append(" t=\"inlineStr\"><is><t xml:space=\"preserve\">").append(esc(s)).append("</t></is></c>");
                    }
                }
                x.append("</row>");
            }
            x.append("</sheetData>");
            if (sh.autoFilter != null) x.append("<autoFilter ref=\"").append(sh.autoFilter).append("\"/>");
            if (!sh.merges.isEmpty()) {
                x.append("<mergeCells count=\"").append(sh.merges.size()).append("\">");
                for (String m : sh.merges) x.append("<mergeCell ref=\"").append(m).append("\"/>");
                x.append("</mergeCells>");
            }
            x.append("<pageMargins left=\"0.7\" right=\"0.7\" top=\"0.75\" bottom=\"0.75\" header=\"0.3\" footer=\"0.3\"/></worksheet>");
            put(z, "xl/worksheets/sheet" + k + ".xml", x.toString());
        }
        z.finish();
        z.flush();
    }

    private static int builtinFmt(String f) {
        switch (f) {
            case "0": return 1;
            case "0.00": return 2;
            case "#,##0": return 3;
            case "#,##0.00": return 4;
            case "0%": return 9;
            case "0.00%": return 10;
            default: return -1;
        }
    }

    private static String abs(String ref) {
        int[] rc = parseRef(ref);
        return "$" + colName(rc[1]) + "$" + rc[0];
    }

    private static int[] parseRef(String ref) {
        int k = 0, col = 0;
        while (k < ref.length() && Character.isLetter(ref.charAt(k))) { col = col * 26 + (ref.charAt(k) - 'A' + 1); k++; }
        return new int[]{Integer.parseInt(ref.substring(k)), col};
    }

    private static void put(ZipOutputStream z, String name, String content) throws IOException {
        z.putNextEntry(new ZipEntry(name));
        z.write(content.getBytes(StandardCharsets.UTF_8));
        z.closeEntry();
    }

    static String esc(String s) {
        StringBuilder b = new StringBuilder(s.length() + 8);
        for (int k = 0; k < s.length(); k++) {
            char c = s.charAt(k);
            switch (c) {
                case '&': b.append("&amp;"); break;
                case '<': b.append("&lt;"); break;
                case '>': b.append("&gt;"); break;
                case '"': b.append("&quot;"); break;
                default:
                    if (c < 0x20 && c != '\n' && c != '\t' && c != '\r') b.append(' '); else b.append(c);
            }
        }
        return b.toString();
    }
}
