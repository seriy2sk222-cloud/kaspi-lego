package kz.evrika.kaspilego.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Изменения цен между запусками. Состояние каждой карточки хранится отдельно от отчёта и обновляется
 * только по успешно полученным карточкам — сбой сети не превращается в «пропала цена».
 */
public final class Alerts {

    public enum Kind {
        ABOVE("Наша цена стала выше конкурента", "▲ Дороже конкурента", true),
        BELOW("Наша цена стала ниже всех конкурентов", "▼ Дешевле всех", true),
        EQUAL("Наша цена сравнялась с конкурентом", "= Цены равны", true),
        NO_OURS("Нет нашей цены (пропали из карточки)", "✕ Нет нашей цены", true),
        OURS_BACK("Наша цена снова появилась", "● Наша цена появилась", true),
        NO_COMP("Конкурентов в карточке не осталось", "○ Нет конкурентов", false),
        COMP_DOWN("Конкурент снизил цену", "↓ Конкурент снизил цену", true),
        COMP_UP("Конкурент поднял цену", "↑ Конкурент поднял цену", false),
        OUR_CHANGE("Изменилась наша цена", "~ Наша цена изменилась", false),
        BONUS("Бонус конкурента стал выше нашего", "% Бонус конкурента выше", false);
        public final String title, shortTitle;
        final boolean def;
        Kind(String t, String s, boolean d) { title = t; shortTitle = s; def = d; }
    }

    public static final String ALL = "Все конкуренты";

    public static final class Settings {
        public boolean notify = true, withBonus = false, always = false, errors = true;
        public double minPct = 1;                                    // порог для «снизил / поднял / изменилась»
        public Set<Kind> kinds = EnumSet.noneOf(Kind.class);
        public Set<String> scopes = new LinkedHashSet<>();           // ALL и/или имена групп сравнения

        public Settings() {
            for (Kind k : Kind.values()) if (k.def) kinds.add(k);
            scopes.add(ALL);
        }

        public static Settings fromJson(String s) {
            Settings r = new Settings();
            if (s == null || s.isEmpty()) return r;
            Map<String, Object> m = Json.obj(Json.parse(s));
            r.notify = !Boolean.FALSE.equals(m.get("notify"));
            r.withBonus = Boolean.TRUE.equals(m.get("withBonus"));
            r.always = Boolean.TRUE.equals(m.get("always"));
            r.errors = !Boolean.FALSE.equals(m.get("errors"));
            if (m.get("minPct") instanceof Number) r.minPct = ((Number) m.get("minPct")).doubleValue();
            r.kinds.clear();
            for (Object o : Json.arr(m.get("kinds"))) try { r.kinds.add(Kind.valueOf(String.valueOf(o))); } catch (IllegalArgumentException ignored) { }
            r.scopes.clear();
            for (Object o : Json.arr(m.get("scopes"))) r.scopes.add(String.valueOf(o));
            return r;
        }

        public String toJson() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("notify", notify);
            m.put("withBonus", withBonus);
            m.put("always", always);
            m.put("errors", errors);
            m.put("minPct", minPct);
            List<Object> k = new ArrayList<>();
            for (Kind x : kinds) k.add(x.name());
            m.put("kinds", k);
            m.put("scopes", new ArrayList<Object>(scopes));
            return Json.write(m);
        }
    }

    public static final class Event {
        public long time;
        public Kind kind;
        public String scope = "", sku = "", model = "", cat = "", ourName = "", compName = "";
        public Integer ours, comp, prevOurs, prevComp;

        Map<String, Object> toMap() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("t", time); m.put("k", kind.name()); m.put("s", scope); m.put("sku", sku); m.put("m", model); m.put("cat", cat);
            m.put("on", ourName); m.put("cn", compName);
            m.put("o", ours); m.put("c", comp); m.put("po", prevOurs); m.put("pc", prevComp);
            return m;
        }

        static Event of(Map<String, Object> m) {
            Event e = new Event();
            e.time = ((Number) m.get("t")).longValue();
            e.kind = Kind.valueOf(String.valueOf(m.get("k")));
            e.scope = Parser.cleanStr(m.get("s")); e.sku = Parser.cleanStr(m.get("sku"));
            e.model = Parser.cleanStr(m.get("m")); e.cat = Parser.cleanStr(m.get("cat"));
            e.ourName = Parser.cleanStr(m.get("on")); e.compName = Parser.cleanStr(m.get("cn"));
            e.ours = in(m.get("o")); e.comp = in(m.get("c")); e.prevOurs = in(m.get("po")); e.prevComp = in(m.get("pc"));
            return e;
        }
    }

    public static final class Result {
        public final List<Event> events = new ArrayList<>();
        public Map<String, Object> state;
        /** Текущее положение: область → {дороже, равны, дешевле, нет нашей, нет конкурентов}. */
        public final Map<String, int[]> totals = new LinkedHashMap<>();
        public boolean baseline;      // сравнивать было не с чем
    }

    static Integer in(Object o) { return o instanceof Number ? ((Number) o).intValue() : null; }

    /** 0 дороже, 1 равны, 2 дешевле, 3 нет нашей цены, 4 нет конкурентов. */
    static int status(Integer o, Integer c) {
        if (o == null) return 3;
        if (c == null) return 4;
        return o > c ? 0 : o.equals(c) ? 1 : 2;
    }

    static Map<String, Compare.Group> scopes(Parser.Report rep, List<Compare.Group> groups) {
        Map<String, Compare.Group> r = new LinkedHashMap<>();
        Compare.Group all = new Compare.Group();
        all.name = ALL;
        all.base.addAll(rep.pricing);
        r.put(ALL, all);
        for (Compare.Group g : groups) if (!ALL.equals(g.name)) r.put(g.name, g);
        return r;
    }

    /** Лучшие цены по области: {p:{o,on,c,cn}, e:{…} — с бонусами, h: бонус конкурента выше нашего}. */
    static Map<String, Object> snapshot(List<Map<String, Object>> sellers, Compare.Group g) {
        Map<String, Object> p = new LinkedHashMap<>(), e = new LinkedHashMap<>();
        double ourPct = 0, compPct = 0;
        for (Map<String, Object> r : sellers) {
            Integer price = in(r.get("Цена"));
            if (price == null) continue;
            Integer eff = in(r.get("Цена с бонусами"));
            if (eff == null) eff = price;
            String our = Parser.cleanStr(r.get("Наш продавец")), name = Parser.cleanStr(r.get("Продавец"));
            boolean base = false, comp = false;
            for (String b : g.base) if (b.equals(our) || (!ALL.equals(g.name) && Compare.nameMatch(name, b))) base = true;
            if (!base && our.isEmpty()) {
                if (ALL.equals(g.name)) comp = true;
                else for (String s : g.sellers) if (Compare.nameMatch(name, s)) comp = true;
            }
            if (!base && !comp) continue;
            put(p, base ? "o" : "c", price, base && !our.isEmpty() ? our : name);
            put(e, base ? "o" : "c", eff, base && !our.isEmpty() ? our : name);
            double pct = r.get("Бонус, %") instanceof Number ? ((Number) r.get("Бонус, %")).doubleValue() : 0;
            if (base) ourPct = Math.max(ourPct, pct); else compPct = Math.max(compPct, pct);
        }
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("p", p);
        m.put("e", e);
        m.put("h", p.get("o") != null && compPct > ourPct + 0.05);
        return m;
    }

    private static void put(Map<String, Object> m, String k, int v, String name) {
        Integer cur = in(m.get(k));
        if (cur == null || v < cur) { m.put(k, v); m.put(k + "n", name); }
    }

    /** Опорная цена для порога: сдвигается только при заметном изменении, поэтому медленное сползание тоже замечаем. */
    private static Integer anchor(Map<String, Object> old, String k) {
        Integer a = in(old.get("a" + k));
        return a != null ? a : in(old.get(k));
    }

    private static boolean moved(Integer from, Integer to, double minPct) {
        return from != null && to != null && !from.equals(to) && Math.abs(to - from) * 100.0 / from >= minPct - 1e-9;
    }

    /**
     * @param old  прошлое состояние («область|код» → снимок) или пустая карта
     * @param keep коды, которые остались в списке товаров (остальные из состояния удаляются)
     */
    public static Result evaluate(Parser.Report rep, List<Compare.Group> groups, Settings st, Map<String, Object> old, Collection<String> keep) {
        Result res = new Result();
        res.state = new LinkedHashMap<>();
        for (Map.Entry<String, Object> e : old.entrySet())
            if (keep.contains(e.getKey().substring(e.getKey().lastIndexOf('|') + 1))) res.state.put(e.getKey(), e.getValue());
        res.baseline = old.isEmpty();

        Map<String, List<Map<String, Object>>> bySku = new HashMap<>();
        for (List<Map<String, Object>> l : java.util.Arrays.asList(rep.sellerRows, rep.hiddenRows))
            for (Map<String, Object> r : l) bySku.computeIfAbsent(String.valueOf(r.get("Код Kaspi")), k -> new ArrayList<>()).add(r);
        List<Map<String, Object>> cards = new ArrayList<>(rep.summaries);
        cards.addAll(rep.hiddenSummaries);

        Set<String> ownSeen = new LinkedHashSet<>();
        for (Map.Entry<String, Compare.Group> sc : scopes(rep, groups).entrySet()) {
            boolean on = st.scopes.contains(sc.getKey());
            int[] tot = new int[5];
            for (Map<String, Object> card : cards) {
                String sku = String.valueOf(card.get("Код Kaspi"));
                if (rep.partial.contains(sku)) continue;
                List<Map<String, Object>> sellers = bySku.get(sku);
                Map<String, Object> now = snapshot(sellers == null ? new ArrayList<>() : sellers, sc.getValue());
                String key = sc.getKey() + "|" + sku;
                Object prevO = old.get(key);
                Map<String, Object> prev = prevO instanceof Map ? Json.obj(prevO) : null;
                for (String basis : new String[]{"p", "e"}) {
                    Map<String, Object> n = Json.obj(now.get(basis));
                    Map<String, Object> o = prev == null ? new LinkedHashMap<>() : Json.obj(prev.get(basis));
                    Integer ours = in(n.get("o")), comp = in(n.get("c"));
                    Integer ao = anchor(o, "o"), ac = anchor(o, "c");
                    boolean mo = moved(ao, ours, st.minPct), mc = moved(ac, comp, st.minPct);
                    n.put("ao", ours == null || ao == null || mo ? ours : ao);
                    n.put("ac", comp == null || ac == null || mc ? comp : ac);
                    if (!basis.equals(st.withBonus ? "e" : "p")) continue;
                    int s = status(ours, comp);
                    tot[s]++;
                    if (!on || prev == null) continue;
                    int was = status(in(o.get("o")), in(o.get("c")));
                    List<Kind> ks = new ArrayList<>();
                    if (s != was) {
                        ks.add(s == 0 ? Kind.ABOVE : s == 1 ? Kind.EQUAL : s == 2 ? Kind.BELOW : s == 3 ? Kind.NO_OURS : Kind.NO_COMP);
                        if (was == 3) ks.add(Kind.OURS_BACK);
                    }
                    ks.retainAll(st.kinds);
                    if (ks.size() > 1) ks.subList(1, ks.size()).clear();       // одно событие о положении на карточку
                    if (ks.isEmpty()) {
                        if (mc) ks.add(comp < ac ? Kind.COMP_DOWN : Kind.COMP_UP);
                        if (mo) ks.add(Kind.OUR_CHANGE);
                        ks.retainAll(st.kinds);
                    }
                    if (Boolean.TRUE.equals(now.get("h")) && !Boolean.TRUE.equals(prev.get("h")) && st.kinds.contains(Kind.BONUS)) ks.add(Kind.BONUS);
                    for (Kind k : ks) {
                        Event ev = new Event();
                        ev.time = rep.created.getTime();
                        ev.kind = k;
                        ev.scope = sc.getKey();
                        ev.sku = sku;
                        ev.model = Parser.cleanStr(card.get("Model"));
                        ev.cat = Parser.cleanStr(card.get("Категория"));
                        ev.ours = ours; ev.comp = comp;
                        boolean move = k == Kind.COMP_DOWN || k == Kind.COMP_UP || k == Kind.OUR_CHANGE;
                        ev.prevOurs = move ? ao : in(o.get("o"));
                        ev.prevComp = move ? ac : in(o.get("c"));
                        ev.ourName = Parser.cleanStr(n.get("on") != null ? n.get("on") : o.get("on"));
                        ev.compName = Parser.cleanStr(n.get("cn") != null ? n.get("cn") : o.get("cn"));
                        // события только о нашей цене не повторяем для каждой группы сравнения
                        if ((k == Kind.NO_OURS || k == Kind.OURS_BACK || k == Kind.OUR_CHANGE)
                                && !ownSeen.add(k + "|" + sku + "|" + ev.ourName + "|" + ev.prevOurs + "|" + ev.ours)) continue;
                        res.events.add(ev);
                    }
                }
                res.state.put(key, now);
            }
            if (on) res.totals.put(sc.getKey(), tot);
        }
        res.events.sort((a, b) -> a.kind != b.kind ? a.kind.compareTo(b.kind) : a.model.compareToIgnoreCase(b.model));
        return res;
    }

    public static Map<Kind, Integer> counts(List<Event> l) {
        Map<Kind, Integer> r = new java.util.EnumMap<>(Kind.class);
        for (Event e : l) r.merge(e.kind, 1, Integer::sum);
        return r;
    }

    public static String money(Integer v) {
        return v == null ? "нет" : String.format(java.util.Locale.ROOT, "%,d", v).replace(',', ' ');
    }

    private static String price(Integer now, Integer prev) {
        return prev != null && now != null && !prev.equals(now) ? money(prev) + " → " + money(now) : money(now);
    }

    /** «EVRIKA 129 990 · Sulpak 135 000 → 124 990 · дороже на 5 000». */
    public static String line(Event e) {
        StringBuilder b = new StringBuilder();
        b.append(e.ourName.isEmpty() ? "Мы" : e.ourName).append(' ');
        b.append(e.ours == null && e.prevOurs != null ? "нет цены (было " + money(e.prevOurs) + ")" : price(e.ours, e.prevOurs));
        if (e.comp != null) b.append(" · ").append(e.compName).append(' ').append(price(e.comp, e.prevComp));
        else b.append(" · конкурентов нет");
        if (e.ours != null && e.comp != null) {
            int d = e.ours - e.comp;
            b.append(d > 0 ? " · дороже на " + money(d) : d < 0 ? " · дешевле на " + money(-d) : " · равны");
        }
        return b.toString();
    }

    public static String totalsLine(int[] t) {
        return "дороже " + t[0] + " · равны " + t[1] + " · дешевле всех " + t[2] + " · нет нашей цены " + t[3]
                + (t[4] > 0 ? " · без конкурентов " + t[4] : "");
    }

    // ─── Журнал изменений ────────────────────────────────────────────────
    public static final int MAX_EVENTS = 3000;

    public static List<Event> eventsFromJson(String s) {
        List<Event> r = new ArrayList<>();
        if (s == null || s.isEmpty()) return r;
        for (Object o : Json.arr(Json.parse(s))) r.add(Event.of(Json.obj(o)));
        return r;
    }

    /** Новые — в начале. */
    public static String eventsToJson(List<Event> l) {
        List<Object> r = new ArrayList<>();
        for (Event e : l.subList(0, Math.min(l.size(), MAX_EVENTS))) r.add(e.toMap());
        return Json.write(r);
    }
}
