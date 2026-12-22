package kz.evrika.kaspilego.core;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeSet;

/** Расписание автозапуска: частота или точное время, часы, дни недели, даты действия. Без зависимостей от Android. */
public final class Schedule {
    public static final String[] DAYS = {"Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс"};
    static final int DAY = 24 * 60;

    public boolean enabled = false;
    public boolean byTimes = false;               // true — в указанное время, false — каждые everyMin минут
    public int everyMin = 120;
    public int from = 9 * 60, to = 21 * 60;       // окно, минуты от полуночи; равны — круглосуточно; to < from — через полночь
    public List<Integer> times = new ArrayList<>(java.util.Arrays.asList(9 * 60, 13 * 60, 18 * 60));
    public boolean[] days = {true, true, true, true, true, true, true};
    public String dateFrom = "", dateTo = "";     // yyyy-MM-dd, пусто — без ограничения
    public List<String> cats = null;              // null — все категории
    public boolean saveExcel = false;

    public static Schedule fromJson(String s) {
        Schedule r = new Schedule();
        if (s == null || s.isEmpty()) return r;
        Map<String, Object> m = Json.obj(Json.parse(s));
        r.enabled = Boolean.TRUE.equals(m.get("enabled"));
        r.byTimes = Boolean.TRUE.equals(m.get("byTimes"));
        r.everyMin = Math.max(15, num(m.get("everyMin"), r.everyMin));
        r.from = num(m.get("from"), r.from);
        r.to = num(m.get("to"), r.to);
        if (m.get("times") instanceof List) {
            r.times.clear();
            for (Object o : Json.arr(m.get("times"))) r.times.add(num(o, 0));
        }
        List<Object> d = Json.arr(m.get("days"));
        if (d.size() == 7) for (int i = 0; i < 7; i++) r.days[i] = Boolean.TRUE.equals(d.get(i));
        r.dateFrom = Parser.cleanStr(m.get("dateFrom"));
        r.dateTo = Parser.cleanStr(m.get("dateTo"));
        if (m.get("cats") instanceof List) {
            r.cats = new ArrayList<>();
            for (Object o : Json.arr(m.get("cats"))) r.cats.add(String.valueOf(o));
        }
        r.saveExcel = Boolean.TRUE.equals(m.get("saveExcel"));
        return r;
    }

    static int num(Object o, int def) { return o instanceof Number ? ((Number) o).intValue() : def; }

    public String toJson() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("enabled", enabled);
        m.put("byTimes", byTimes);
        m.put("everyMin", everyMin);
        m.put("from", from);
        m.put("to", to);
        m.put("times", new ArrayList<Object>(times));
        List<Object> d = new ArrayList<>();
        for (boolean b : days) d.add(b);
        m.put("days", d);
        m.put("dateFrom", dateFrom);
        m.put("dateTo", dateTo);
        m.put("cats", cats == null ? null : new ArrayList<Object>(cats));
        m.put("saveExcel", saveExcel);
        return Json.write(m);
    }

    /** Минуты от полуночи, в которые есть запуск; значения от 1440 — уже следующие сутки (окно через полночь). */
    public List<Integer> slots() {
        if (byTimes) return new ArrayList<>(new TreeSet<>(times));
        List<Integer> r = new ArrayList<>();
        int end = to > from ? to : to == from ? from + DAY - 1 : to + DAY;
        for (int t = from; t <= end; t += Math.max(15, everyMin)) r.add(t);
        return r;
    }

    /** Ближайший запуск строго после after (мс); null — запусков больше нет. */
    public Long next(long after) {
        if (!enabled) return null;
        List<Integer> slots = slots();
        if (slots.isEmpty()) return null;
        Calendar day = Calendar.getInstance();
        day.setTimeInMillis(after);
        day.add(Calendar.DAY_OF_MONTH, -1);       // вчерашнее окно может заходить за полночь
        if (!dateFrom.isEmpty() && key(day).compareTo(dateFrom) < 0) {
            String[] p = dateFrom.split("-");
            day.clear();
            day.set(Integer.parseInt(p[0]), Integer.parseInt(p[1]) - 1, Integer.parseInt(p[2]));
        }
        for (int i = 0; i < 10; i++, day.add(Calendar.DAY_OF_MONTH, 1)) {
            if (!dateTo.isEmpty() && key(day).compareTo(dateTo) > 0) return null;
            if (!days[(day.get(Calendar.DAY_OF_WEEK) + 5) % 7]) continue;
            for (int s : slots) {
                Calendar c = (Calendar) day.clone();
                c.set(Calendar.HOUR_OF_DAY, 0);
                c.set(Calendar.MINUTE, s);        // lenient: 1500 минут = 01:00 следующего дня
                c.set(Calendar.SECOND, 0);
                c.set(Calendar.MILLISECOND, 0);
                if (c.getTimeInMillis() > after) return c.getTimeInMillis();
            }
        }
        return null;
    }

    static String key(Calendar c) {
        return String.format(Locale.ROOT, "%04d-%02d-%02d", c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH));
    }

    public static String hm(int min) { return String.format(Locale.ROOT, "%02d:%02d", min / 60 % 24, min % 60); }

    public static String every(int min) {
        return min >= DAY ? "Раз в сутки" : min % 60 == 0 ? (min == 60 ? "Каждый час" : "Каждые " + min / 60 + " ч") : "Каждые " + min + " мин";
    }

    /** «9:00, 13.30 18» → минуты. Ошибка — IllegalArgumentException с текстом. */
    public static List<Integer> parseTimes(String s) {
        TreeSet<Integer> r = new TreeSet<>();
        for (String p : s.trim().split("[,;\\s]+")) {
            if (p.isEmpty()) continue;
            if (!p.matches("\\d{1,2}([:.]\\d{2})?")) throw new IllegalArgumentException("Не понял время «" + p + "». Пример: 09:00, 13:30");
            String[] x = p.split("[:.]");
            int h = Integer.parseInt(x[0]), m = x.length > 1 ? Integer.parseInt(x[1]) : 0;
            if (h > 23 || m > 59) throw new IllegalArgumentException("Нет такого времени: " + p);
            r.add(h * 60 + m);
        }
        if (r.isEmpty()) throw new IllegalArgumentException("Укажите хотя бы одно время запуска");
        return new ArrayList<>(r);
    }

    public String describe() {
        StringBuilder b = new StringBuilder();
        if (byTimes) {
            List<String> t = new ArrayList<>();
            for (int x : slots()) t.add(hm(x));
            b.append("В ").append(String.join(", ", t));
        } else {
            b.append(every(everyMin));
            if (everyMin >= DAY) b.append(" в ").append(hm(from));
            else if (from == to) b.append(", круглосуточно");
            else b.append(" с ").append(hm(from)).append(" до ").append(hm(to));
        }
        List<String> d = new ArrayList<>();
        for (int i = 0; i < 7; i++) if (days[i]) d.add(DAYS[i]);
        b.append(d.size() == 7 ? ", ежедневно" : ", " + String.join(" ", d));
        if (!dateFrom.isEmpty()) b.append(", с ").append(ru(dateFrom));
        if (!dateTo.isEmpty()) b.append(", по ").append(ru(dateTo));
        return b.toString();
    }

    public static String ru(String iso) {
        String[] p = iso.split("-");
        return p.length == 3 ? p[2] + "." + p[1] + "." + p[0] : iso;
    }
}
