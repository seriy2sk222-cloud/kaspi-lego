package kz.evrika.kaspilego.core;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Сравнение наших кабинетов с выбранными конкурентами (группы «ТОП-4», «2-е кабинеты ТОП-4»). */
public final class Compare {

    public static final class Group {
        public String name;
        public List<String> base = new ArrayList<>(), sellers = new ArrayList<>();
    }

    /** Строка сравнения по карточке. */
    public static final class Row {
        public Map<String, Object> summary;
        public Map<String, Integer> price = new LinkedHashMap<>();   // продавец (как в группе) → цена
        public Map<String, String> realName = new HashMap<>();       // продавец группы → имя на Kaspi
    }

    public static List<Group> groups(Map<String, Object> cfg) {
        List<Group> r = new ArrayList<>();
        for (Map.Entry<String, Object> e : Json.obj(cfg.get("compare_groups")).entrySet()) {
            Map<String, Object> g = Json.obj(e.getValue());
            Group gr = new Group();
            gr.name = e.getKey();
            for (Object o : Json.arr(g.get("base"))) gr.base.add(String.valueOf(o));
            for (Object o : Json.arr(g.get("sellers"))) gr.sellers.add(String.valueOf(o));
            if (!gr.base.isEmpty() && !gr.sellers.isEmpty()) r.add(gr);
        }
        return r;
    }

    static boolean nameMatch(String kaspiName, String alias) {
        String a = Parser.normName(alias), k = Parser.normName(kaspiName);
        return !a.isEmpty() && (k.equals(a) || k.startsWith(a) || k.contains(a));
    }

    /** Карточки, где есть хотя бы один конкурент группы и хотя бы один наш кабинет группы. */
    public static List<Row> rows(Parser.Report rep, Group g) {
        Map<String, List<Map<String, Object>>> bySku = new HashMap<>();
        for (Map<String, Object> r : rep.sellerRows)
            bySku.computeIfAbsent(String.valueOf(r.get("Код Kaspi")), k -> new ArrayList<>()).add(r);
        List<Row> out = new ArrayList<>();
        for (Map<String, Object> s : rep.summaries) {
            List<Map<String, Object>> sellers = bySku.get(String.valueOf(s.get("Код Kaspi")));
            if (sellers == null) continue;
            Row row = new Row();
            row.summary = s;
            boolean hasBase = false, hasComp = false;
            for (String b : g.base) {
                Integer p = null;
                for (Map<String, Object> r : sellers) {
                    Object our = r.get("Наш продавец");
                    boolean hit = b.equals(our) || nameMatch(String.valueOf(r.get("Продавец")), b);
                    if (hit && r.get("Цена") instanceof Number) {
                        int v = ((Number) r.get("Цена")).intValue();
                        if (p == null || v < p) { p = v; row.realName.put(b, String.valueOf(r.get("Продавец"))); }
                    }
                }
                if (p != null) { row.price.put(b, p); hasBase = true; }
            }
            for (String c : g.sellers) {
                Integer p = null;
                for (Map<String, Object> r : sellers) {
                    if (r.get("Наш продавец") != null && !"".equals(r.get("Наш продавец"))) continue;
                    if (nameMatch(String.valueOf(r.get("Продавец")), c) && r.get("Цена") instanceof Number) {
                        int v = ((Number) r.get("Цена")).intValue();
                        if (p == null || v < p) { p = v; row.realName.put(c, String.valueOf(r.get("Продавец"))); }
                    }
                }
                if (p != null) { row.price.put(c, p); hasComp = true; }
            }
            if (hasBase && hasComp) out.add(row);
        }
        return out;
    }

    /** Наша цена минус цена конкурента: > 0 — мы дороже. */
    public static Integer delta(Row r, String base, String comp) {
        Integer b = r.price.get(base), c = r.price.get(comp);
        return b == null || c == null ? null : b - c;
    }

    public static void addSheet(XlsxWriter wb, Parser.Report rep, Group g) {
        final String NUM = "#,##0", DELTA = "+#,##0;-#,##0;0", PCT = "+0.0%;-0.0%;0.0%";
        XlsxWriter.Style font = new XlsxWriter.Style().border(1);
        XlsxWriter.Style head = font.bold(true).color("FFFFFF").fill("1F4E79").center(true).wrap(true);
        XlsxWriter.Style baseHead = head.fill("2E75B6"), compHead = head.fill("C55A11");
        String sheetName = g.name.length() > 31 ? g.name.substring(0, 31) : g.name;
        XlsxWriter.Sheet ws = wb.addSheet(sheetName.replaceAll("[\\\\/?*\\[\\]:]", "-"));

        List<String> h = new ArrayList<>();
        List<XlsxWriter.Style> hs = new ArrayList<>();
        for (String x : new String[]{"Категория", "Model", "Код Kaspi"}) { h.add(x); hs.add(head); }
        for (String b : g.base) { h.add(b + ", цена"); hs.add(baseHead); }
        for (String c : g.sellers) { h.add(c + ", цена"); hs.add(compHead); }
        for (String b : g.base) for (String c : g.sellers) {
            h.add(b + " − " + c + ", ₸"); hs.add(head);
            h.add(b + " − " + c + ", %"); hs.add(head);
        }
        h.add("Мин. из группы"); hs.add(compHead);
        h.add("Продавец с мин."); hs.add(compHead);
        for (String b : g.base) { h.add(b + " − мин., ₸"); hs.add(head); }
        for (int c = 0; c < h.size(); c++) ws.set(1, c + 1, h.get(c), hs.get(c));

        List<Row> rows = rows(rep, g);
        int ri = 2;
        for (Row r : rows) {
            int c = 1;
            ws.set(ri, c++, r.summary.get("Категория"), font);
            ws.set(ri, c++, r.summary.get("Model"), font);
            ws.set(ri, c++, r.summary.get("Код Kaspi"), font);
            for (String b : g.base) ws.set(ri, c++, r.price.get(b), font.fmt(NUM).bold(true));
            for (String s : g.sellers) ws.set(ri, c++, r.price.get(s), font.fmt(NUM));
            for (String b : g.base) for (String s : g.sellers) {
                Integer d = delta(r, b, s);
                XlsxWriter.Style st = font.fmt(DELTA);
                if (d != null) st = st.fill(d > 0 ? "FFC7CE" : d < 0 ? "C6EFCE" : "FFEB9C");
                ws.set(ri, c++, d, st);
                Integer cp = r.price.get(s);
                ws.set(ri, c++, d == null || cp == null || cp == 0 ? null : (double) d / cp, font.fmt(PCT));
            }
            Integer min = null; String who = "";
            for (String s : g.sellers) {
                Integer p = r.price.get(s);
                if (p != null && (min == null || p < min)) { min = p; who = s; }
            }
            ws.set(ri, c++, min, font.fmt(NUM).bold(true));
            ws.set(ri, c++, who, font);
            for (String b : g.base) {
                Integer bp = r.price.get(b);
                Integer d = bp == null || min == null ? null : bp - min;
                XlsxWriter.Style st = font.fmt(DELTA).bold(true);
                if (d != null) st = st.fill(d > 0 ? "FFC7CE" : "C6EFCE");
                ws.set(ri, c++, d, st);
            }
            ri++;
        }
        ws.width(1, 16); ws.width(2, 40); ws.width(3, 12);
        for (int c = 4; c <= h.size(); c++) ws.width(c, 13);
        ws.height(1, 45);
        ws.freeze("D2");
        if (!rows.isEmpty()) ws.autoFilter("A1:" + XlsxWriter.colName(h.size()) + (ri - 1));
    }
}
