package kz.evrika.kaspilego.core;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Перенос kaspi_lego_parser.py: загрузка справочника, запрос всех продавцов карточки,
 * бонусы, места, рекомендуемая цена (наша цена с бонусами на undercut_pct % ниже
 * минимальной цены с бонусами среди конкурентов) и Excel-отчёт с теми же листами.
 */
public final class Parser {

    public interface Log { void line(String msg); }
    public interface Progress { void update(int done, int total, int withSellers); }

    /** Результат запроса одной карточки. */
    public static final class FetchResult {
        public List<Map<String, Object>> offers = new ArrayList<>();
        public Map<String, Object> meta = new HashMap<>();
        public String error;
    }

    /** Источник ответа API (в приложении — HTTP, в тестах — готовые данные). */
    public interface PageFetcher { String post(String url, Map<String, String> headers, String body) throws HttpError, Exception; }

    public static final class HttpError extends Exception {
        public final int code;
        public HttpError(int code) { super("HTTP " + code); this.code = code; }
    }

    public static final class Item {
        public String sku = "", code1c = "", brand = "", model = "", series = "", category = "";
    }

    public static final class Report {
        public List<Map<String, Object>> summaries = new ArrayList<>();
        public List<Map<String, Object>> sellerRows = new ArrayList<>();
        public List<String[]> errors = new ArrayList<>();
        public List<String> ourOrder, pricing;
        public double undercutPct;
        public Date created = new Date();
        public int total, hidden;
        // только на время обработки, в JSON не пишутся: карточки без наших продавцов и неполные ответы
        public List<Map<String, Object>> hiddenSummaries = new ArrayList<>(), hiddenRows = new ArrayList<>();
        public Set<String> partial = new HashSet<>();
        public int withSellers;
    }

    static final int MAX_RETRIES = 3, PAGE_LIMIT = 64, MAX_PAGES = 20;

    static final String[] BONUS_MARKERS = {"bonus", "бонус", "loyalt", "cashback", "reward"};
    static final String[] BONUS_SKIP = {"id", "count", "quantity", "qty", "day", "month", "date", "term",
            "period", "time", "limit", "min", "max", "version", "code"};

    static final Map<String, String[]> COL_ALIASES = new LinkedHashMap<>();
    static {
        COL_ALIASES.put("sku", new String[]{"код kaspi", "код каспи", "код каспий", "kaspi", "ссылка", "url", "mastersku"});
        COL_ALIASES.put("code1c", new String[]{"код 1с", "код evrika", "код эврика", "артикул", "код товара"});
        COL_ALIASES.put("brand", new String[]{"бренд", "brand"});
        COL_ALIASES.put("model", new String[]{"модель", "наименование", "model", "название"});
        // «=» — точное совпадение заголовка (чтобы «Серия / категория» не путалась с нашей категорией)
        COL_ALIASES.put("category", new String[]{"=категория", "=группа", "=раздел", "=категория парсинга"});
        COL_ALIASES.put("series", new String[]{"серия", "категория", "series", "product"});
    }

    // ─── Конфигурация ─────────────────────────────────────────────────────

    public static final String DEFAULT_CONFIG_JSON = "{\n"
            + "  \"city_code\": \"750000000\",\n"
            + "  \"max_workers\": 16,\n"
            + "  \"undercut_pct\": 4,\n"
            + "  \"our_sellers\": {\n"
            + "    \"EVRIKA\": {\"names\": [\"Evrika\", \"EVRIKA\"], \"merchant_ids\": [], \"pricing\": true},\n"
            + "    \"ABC Retail\": {\"names\": [\"ABC Retail\", \"ABC-Retail\"], \"merchant_ids\": [], \"pricing\": true},\n"
            + "    \"Easy buy\": {\"names\": [\"Easy buy\", \"EasyBuy\", \"Easy-buy\"], \"merchant_ids\": [], \"pricing\": false}\n"
            + "  },\n"
            + "  \"api\": {\n"
            + "    \"profile\": \"web\",\n"
            + "    \"url\": \"https://kaspi.kz/yml/offer-view/offers/{masterSku}\",\n"
            + "    \"extra_headers\": {},\n"
            + "    \"body_extra\": {\"product\": {}}\n"
            + "  },\n"
            + "  \"bonus\": {\"enabled\": true, \"percent_path\": \"\", \"amount_path\": \"\", \"price_path\": \"\"},\n"
            + "  \"compare_groups\": {\n"
            + "    \"ТОП-4\": {\"base\": [\"EVRIKA\"], \"sellers\": [\"Sulpak\", \"Technodom\", \"Mechta\"]},\n"
            + "    \"2-е кабинеты ТОП-4\": {\"base\": [\"ABC Retail\", \"Easy buy\"], \"sellers\": [\"SuperPrice\", \"PowerPlus\", \"Top-Sale\"]}\n"
            + "  }\n"
            + "}";

    public final Map<String, Object> cfg;
    final List<String> ourOrder = new ArrayList<>();
    final List<String> pricing = new ArrayList<>();
    final Map<String, String> byName = new HashMap<>(), byId = new HashMap<>();
    final Map<String, Object> bonusCfg;
    final double undercutPct;
    final String cityCode;
    final int workers;
    final String apiUrl;
    final Map<String, String> headers;
    final Map<String, Object> bodyExtra;
    final String profile;
    final boolean showAll;

    public Parser(String configJson) {
        Map<String, Object> d = Json.obj(Json.parse(DEFAULT_CONFIG_JSON));
        Map<String, Object> c = configJson == null || configJson.trim().isEmpty()
                ? new LinkedHashMap<>() : Json.obj(Json.parse(configJson));
        for (Map.Entry<String, Object> e : d.entrySet()) {
            Object v = c.get(e.getKey());
            if (e.getValue() instanceof Map && v instanceof Map && !"our_sellers".equals(e.getKey())) {
                Map<String, Object> m = new LinkedHashMap<>(Json.obj(e.getValue()));
                m.putAll(Json.obj(v));
                c.put(e.getKey(), m);
            } else if (!c.containsKey(e.getKey())) c.put(e.getKey(), e.getValue());
        }
        if (Json.obj(c.get("our_sellers")).isEmpty()) c.put("our_sellers", d.get("our_sellers"));
        cfg = c;

        Map<String, Object> our = Json.obj(c.get("our_sellers"));
        for (Map.Entry<String, Object> e : our.entrySet()) {
            String key = e.getKey();
            ourOrder.add(key);
            Object spec = e.getValue();
            List<Object> names = spec instanceof List ? Json.arr(spec) : Json.arr(Json.obj(spec).get("names"));
            byName.put(normName(key), key);
            for (Object n : names) byName.put(normName(String.valueOf(n)), key);
            if (spec instanceof Map) for (Object id : Json.arr(Json.obj(spec).get("merchant_ids"))) byId.put(cleanStr(id), key);
            if (!(spec instanceof Map && Boolean.FALSE.equals(Json.obj(spec).get("pricing")))) pricing.add(key);
        }
        if (pricing.isEmpty()) pricing.addAll(ourOrder);

        bonusCfg = Json.obj(c.get("bonus"));
        Double up = num(c.get("undercut_pct"));
        undercutPct = up == null ? 4 : up;
        cityCode = cleanStr(c.get("city_code"));
        Double w = num(c.get("max_workers"));
        workers = Math.max(1, Math.min(64, w == null ? 16 : w.intValue()));

        Map<String, Object> api = Json.obj(c.get("api"));
        String p = cleanStr(api.get("profile"));
        profile = p.isEmpty() ? "web" : p;
        String u = cleanStr(api.get("url"));
        apiUrl = u.isEmpty() ? "https://kaspi.kz/yml/offer-view/offers/{masterSku}" : u;
        headers = profileHeaders(profile);
        for (Map.Entry<String, Object> e : Json.obj(api.get("extra_headers")).entrySet()) headers.put(e.getKey(), String.valueOf(e.getValue()));
        bodyExtra = Json.obj(api.get("body_extra"));
        showAll = Boolean.TRUE.equals(c.get("show_without_ours"));
    }

    public List<String> ourOrder() { return ourOrder; }
    public List<String> pricing() { return pricing; }
    public double undercutPct() { return undercutPct; }

    static Map<String, String> profileHeaders(String profile) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("accept", "application/json, text/*");
        h.put("accept-language", "ru-KZ");
        h.put("content-type", "application/json; charset=UTF-8");
        if ("mobile".equals(profile) || "app".equals(profile)) {
            h.put("user-agent", "app".equals(profile) ? "KaspiKZ/5.80 (iPhone; iOS 18.1; Scale/3.00)"
                    : "Mozilla/5.0 (iPhone; CPU iPhone OS 18_1 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Mobile/15E148");
            h.put("sec-ch-ua-mobile", "?1");
            h.put("sec-ch-ua-platform", "\"iOS\"");
            if ("app".equals(profile)) h.put("x-ks-platform", "ios");
        } else {
            h.put("user-agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36");
            h.put("sec-ch-ua", "\"Not/A)Brand\";v=\"99\", \"Chromium\";v=\"148\"");
            h.put("sec-ch-ua-mobile", "?0");
            h.put("sec-ch-ua-platform", "\"Windows\"");
        }
        return h;
    }

    // ─── Утилиты ─────────────────────────────────────────────────────────

    public static String cleanStr(Object v) {
        if (v == null) return "";
        if (v instanceof Double) {
            double d = (Double) v;
            if (d == Math.rint(d) && !Double.isInfinite(d)) return Long.toString((long) d);
        }
        return v.toString().trim();
    }

    private static final String LOOK_FROM = "авекмнорстухі", LOOK_TO = "abekmhopctyxi";
    private static final Pattern NAME_JUNK = Pattern.compile("[\\s\\-_.,'\"«»()]+");

    public static String normName(String s) {
        if (s == null) return "";
        StringBuilder b = new StringBuilder();
        for (char ch : s.trim().toLowerCase(Locale.ROOT).toCharArray()) {
            int k = LOOK_FROM.indexOf(ch);
            b.append(k >= 0 ? LOOK_TO.charAt(k) : ch);
        }
        return NAME_JUNK.matcher(b).replaceAll("");
    }

    String match(String name, Object merchantId) {
        if (merchantId != null && byId.containsKey(cleanStr(merchantId))) return byId.get(cleanStr(merchantId));
        return byName.get(normName(name));
    }

    private static final Pattern NUM5 = Pattern.compile("(\\d{5,})");

    public static String extractSku(Object v) {
        String s = cleanStr(v);
        if (s.isEmpty()) return "";
        if (s.matches("\\d+")) return s;
        String path = s.split("[?#]", 2)[0];
        Matcher m = NUM5.matcher(path);
        String last = "";
        while (m.find()) last = m.group(1);
        return last;
    }

    private static final Pattern NUMRE = Pattern.compile("-?\\d[\\d\\s\\u00a0]*(?:[.,]\\d+)?");

    static Double num(Object v) {
        if (v == null || v instanceof Boolean) return null;
        if (v instanceof Number) return ((Number) v).doubleValue();
        if (v instanceof String) {
            Matcher m = NUMRE.matcher((String) v);
            if (m.find()) {
                try { return Double.parseDouble(m.group().replaceAll("[\\s\\u00a0]", "").replace(',', '.')); }
                catch (NumberFormatException e) { return null; }
            }
        }
        return null;
    }

    static double round1(double x) { return Math.round(x * 10.0) / 10.0; }

    public static String fmtG(double x) {
        if (x == Math.rint(x)) return Long.toString((long) x);
        return String.valueOf(round1(x)).replaceAll("0+$", "");
    }

    // ─── Справочник ──────────────────────────────────────────────────────

    public static List<Item> loadItems(InputStream xlsx, Log log) throws Exception {
        List<List<Object>> rows = XlsxReader.readFirstSheet(xlsx);
        Map<String, Integer> cols = rows.isEmpty() ? null : detectColumns(rows.get(0));
        List<List<Object>> data;
        if (cols != null) {
            data = rows.subList(1, rows.size());
            log.line("  Колонки найдены по заголовкам: " + cols);
        } else {
            cols = new HashMap<>();
            cols.put("code1c", 1); cols.put("brand", 2); cols.put("model", 3); cols.put("sku", 6);
            data = rows;
            log.line("  Заголовки не найдены — используется раскладка B/C/D/G");
        }
        // все колонки с кодами Kaspi (у одного товара может быть несколько карточек)
        List<Integer> skuCols = new ArrayList<>();
        skuCols.add(cols.get("sku"));
        if (data != rows) {
            List<Object> header = rows.get(0);
            for (int idx = 0; idx < header.size(); idx++) {
                String t = cleanStr(header.get(idx)).toLowerCase(Locale.ROOT);
                if (idx != cols.get("sku") && (t.contains("код kaspi") || t.contains("код каспи"))) skuCols.add(idx);
            }
            if (skuCols.size() > 1) log.line("  Колонок с кодами Kaspi: " + skuCols.size() + " — каждый код опрашивается как отдельная карточка");
        }
        List<Item> items = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        int skipped = 0;
        for (List<Object> row : data) {
            if (row == null || row.isEmpty()) continue;
            List<String> skus = new ArrayList<>();
            for (int sc : skuCols) {
                String sku = sc < row.size() ? extractSku(row.get(sc)) : "";
                if (!sku.isEmpty() && !skus.contains(sku)) skus.add(sku);
            }
            if (skus.isEmpty()) {
                for (Object c : row) if (c != null && !"".equals(c)) { skipped++; break; }
                continue;
            }
            for (String sku : skus) {
            if (!seen.add(sku)) continue;
            Item it = new Item();
            it.sku = sku;
            it.code1c = cleanStr(cell(row, cols, "code1c"));
            it.brand = cleanStr(cell(row, cols, "brand"));
            it.model = cleanStr(cell(row, cols, "model"));
            it.series = cleanStr(cell(row, cols, "series"));
            it.category = cleanStr(cell(row, cols, "category"));
            items.add(it);
            }
        }
        log.line("  Загружен справочник: " + items.size() + " уникальных карточек Kaspi"
                + (skipped > 0 ? " (пропущено строк без кода Kaspi: " + skipped + ")" : ""));
        return items;
    }

    private static Object cell(List<Object> row, Map<String, Integer> cols, String key) {
        Integer i = cols.get(key);
        return i != null && i < row.size() ? row.get(i) : null;
    }

    static Map<String, Integer> detectColumns(List<Object> header) {
        Map<String, Integer> cols = new LinkedHashMap<>();
        for (int idx = 0; idx < header.size(); idx++) {
            String text = cleanStr(header.get(idx)).toLowerCase(Locale.ROOT);
            if (text.isEmpty() || text.matches("\\d+")) continue;
            for (Map.Entry<String, String[]> e : COL_ALIASES.entrySet()) {
                if (cols.containsKey(e.getKey())) continue;
                boolean hit = false;
                for (String a : e.getValue())
                    if (a.startsWith("=") ? text.equals(a.substring(1)) : text.contains(a)) { hit = true; break; }
                if (hit) { cols.put(e.getKey(), idx); break; }
            }
        }
        return cols.containsKey("sku") ? cols : null;
    }

    // ─── API ─────────────────────────────────────────────────────────────

    public static final PageFetcher HTTP = (url, hdrs, body) -> {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(20000);
        c.setRequestMethod("POST");
        c.setDoOutput(true);
        for (Map.Entry<String, String> e : hdrs.entrySet()) c.setRequestProperty(e.getKey(), e.getValue());
        try (OutputStream o = c.getOutputStream()) { o.write(body.getBytes(StandardCharsets.UTF_8)); }
        int code = c.getResponseCode();
        if (code != 200) { c.disconnect(); throw new HttpError(code); }
        try (InputStream in = c.getInputStream()) {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            byte[] buf = new byte[16384];
            int n;
            while ((n = in.read(buf)) > 0) b.write(buf, 0, n);
            return new String(b.toByteArray(), StandardCharsets.UTF_8);
        } finally { c.disconnect(); }
    };

    Map<String, Object> fetchPage(PageFetcher f, String sku, int page, String[] err, AtomicBoolean cancel) {
        String url = apiUrl.replace("{masterSku}", sku);
        Map<String, String> h = new LinkedHashMap<>(headers);
        h.put("x-ks-city", cityCode);
        h.put("referer", "https://kaspi.kz/shop/p/" + sku + "/");
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("masterSku", sku);
        body.put("cityId", cityCode);
        body.put("id", sku);
        body.put("limit", PAGE_LIMIT);
        body.put("page", page);
        body.put("sortOption", "PRICE");
        body.putAll(bodyExtra);
        String bs = Json.write(body);
        for (int attempt = 1; attempt <= MAX_RETRIES; attempt++) {
            if (cancel != null && cancel.get()) { err[0] = "отменено"; return null; }
            try {
                Object d = Json.parse(f.post(url, h, bs));
                return d instanceof Map ? Json.obj(d) : new HashMap<>();
            } catch (HttpError e) {
                if (e.code == 429) { sleep(5000 + attempt * 3000); continue; }
                if (attempt == MAX_RETRIES) { err[0] = e.getMessage(); return null; }
            } catch (Exception e) {
                if (attempt == MAX_RETRIES) {
                    String m = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
                    err[0] = m.length() > 100 ? m.substring(0, 100) : m;
                    return null;
                }
            }
            sleep(attempt * 2000L);
        }
        err[0] = "max retries";
        return null;
    }

    static void sleep(long ms) { try { Thread.sleep(ms); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); } }

    static String pickStr(Map<String, Object> d, String... fields) {
        for (String f : fields) {
            Object v = d.get(f);
            if (v instanceof String && !((String) v).isEmpty()) return ((String) v).trim();
        }
        return "";
    }

    public FetchResult fetchAllOffers(PageFetcher f, String sku, AtomicBoolean cancel) {
        FetchResult r = new FetchResult();
        Set<String> seen = new HashSet<>();
        for (int page = 0; page < MAX_PAGES; page++) {
            String[] err = new String[1];
            Map<String, Object> data = fetchPage(f, sku, page, err, cancel);
            if (data == null) {
                if (page == 0) { r.error = err[0]; return r; }
                r.meta.put("warning", "страница " + (page + 1) + ": " + err[0]);
                r.meta.put("pageError", Boolean.TRUE);
                break;
            }
            List<Object> pageOffers = Json.arr(data.get("offers"));
            if (page == 0) {
                r.meta.put("category", pickStr(data, "masterCategoryPath", "masterCategoryName", "masterCategory",
                        "categoryPath", "categoryName", "category").replace("Master - ", ""));
                String title = pickStr(data, "masterTitle", "title", "name", "productName");
                if (!pageOffers.isEmpty() && title.isEmpty()) title = pickStr(Json.obj(pageOffers.get(0)), "masterTitle", "title", "name");
                r.meta.put("title", title);
                Object total = data.containsKey("offersCount") && data.get("offersCount") != null ? data.get("offersCount") : data.get("total");
                if (total instanceof Long) r.meta.put("total", ((Long) total).intValue());
            }
            int added = 0;
            for (Object oo : pageOffers) {
                Map<String, Object> o = Json.obj(oo);
                Object mid = o.get("merchantId");
                if (mid == null || "".equals(mid)) mid = o.get("merchantName");
                String key = cleanStr(mid) + "|" + cleanStr(o.get("price"));
                if (!seen.add(key)) continue;
                r.offers.add(o);
                added++;
            }
            if (added == 0 || pageOffers.size() < PAGE_LIMIT) break;
            Integer total = (Integer) r.meta.get("total");
            if (total != null && total > 0 && r.offers.size() >= total) break;
        }
        Integer total = (Integer) r.meta.get("total");
        if (total != null && total > r.offers.size())
            r.meta.put("warning", "получено " + r.offers.size() + " из " + total + " продавцов");
        return r;
    }

    // ─── Бонусы ──────────────────────────────────────────────────────────

    /** {процент, сумма ₸, цена с бонусами} + источник; null — бонуса нет. */
    public static final class Bonus {
        public final double pct; public final int amt, eff; public final String src;
        Bonus(double pct, int amt, int eff, String src) { this.pct = pct; this.amt = amt; this.eff = eff; this.src = src; }
    }

    static boolean isBonusBadge(Object b) {
        return b instanceof Map && "BONUS".equals(String.valueOf(Json.obj(b).get("type") == null ? "" : Json.obj(b).get("type")).toUpperCase(Locale.ROOT));
    }

    static Bonus kaspiBonus(Map<String, Object> offer, int price) {
        double precise = 0;
        for (Object b : Json.arr(offer.get("badges"))) {
            if (!isBonusBadge(b)) continue;
            Double v = num(Json.obj(b).get("bonusInCurrencyPrecise"));
            if (v == null) v = num(Json.obj(b).get("bonusInCurrency"));
            precise += v == null ? 0 : v;
        }
        Double eff = num(offer.get("priceMinusBonus"));
        String src;
        if (eff != null && eff > 0 && eff < price) src = "priceMinusBonus";
        else if (precise > 0) { eff = (double) (price - (long) precise); src = "badges.BONUS"; }
        else return null;
        int amt = (int) Math.rint(price - eff);
        if (amt <= 0) return null;
        double pct = round1((precise > 0 ? precise : amt) / price * 100);
        return new Bonus(pct, amt, (int) Math.rint(eff), src);
    }

    static Object getPath(Object d, String path) {
        Object cur = d;
        for (String part : path.split("\\.")) {
            if (cur instanceof List) {
                List<Object> l = Json.arr(cur);
                cur = part.matches("\\d+") && Integer.parseInt(part) < l.size() ? l.get(Integer.parseInt(part)) : null;
            } else if (cur instanceof Map) cur = Json.obj(cur).get(part);
            else return null;
        }
        return cur;
    }

    static boolean hasMarker(Object text) {
        String t = String.valueOf(text).toLowerCase(Locale.ROOT);
        for (String m : BONUS_MARKERS) if (t.contains(m)) return true;
        return false;
    }

    static void findBonusFields(Object obj, String path, boolean inside, List<Object[]> out, int depth) {
        if (depth > 6) return;
        if (obj instanceof Map) {
            Map<String, Object> m = Json.obj(obj);
            boolean flag = inside;
            if (!flag) for (Object v : m.values()) if (v instanceof String && hasMarker(v)) { flag = true; break; }
            for (Map.Entry<String, Object> e : m.entrySet()) {
                String p = path.isEmpty() ? e.getKey() : path + "." + e.getKey();
                boolean hit = flag || hasMarker(e.getKey());
                Object v = e.getValue();
                if (v instanceof Map || v instanceof List) findBonusFields(v, p, hit, out, depth + 1);
                else if (hit && v != null && !(v instanceof Boolean)) out.add(new Object[]{p, e.getKey().toLowerCase(Locale.ROOT), v});
            }
        } else if (obj instanceof List) {
            List<Object> l = Json.arr(obj);
            for (int i = 0; i < l.size(); i++) findBonusFields(l.get(i), path + "." + i, inside, out, depth + 1);
        }
    }

    static boolean anyIn(String k, String... words) { for (String w : words) if (k.contains(w)) return true; return false; }

    Bonus extractBonus(Map<String, Object> offer, int price) {
        if (Boolean.FALSE.equals(bonusCfg.get("enabled")) || price <= 0) return null;
        String[] keys = {"percent_path", "amount_path", "price_path"};
        boolean custom = false;
        for (String k : keys) if (!cleanStr(bonusCfg.get(k)).isEmpty()) custom = true;
        if (!custom) {
            Bonus nb = kaspiBonus(offer, price);
            if (nb != null) return nb;
        }
        Double pct = null, amt = null, eff = null;
        List<String> src = new ArrayList<>();
        for (String k : keys) {
            String path = cleanStr(bonusCfg.get(k));
            if (path.isEmpty()) continue;
            Double v = num(getPath(offer, path));
            if (v == null) continue;
            src.add(path);
            if (k.equals("percent_path")) pct = v; else if (k.equals("amount_path")) amt = v; else eff = v;
        }
        if (pct == null && amt == null && eff == null) {
            List<Object[]> fields = new ArrayList<>();
            findBonusFields(offer, "", false, fields, 0);
            for (Object[] f : fields) {
                String p = (String) f[0], k = (String) f[1];
                Object v = f[2];
                Double n = num(v);
                if (n == null || n <= 0 || anyIn(k, BONUS_SKIP)) continue;
                if (k.contains("price") || k.contains("цен")) {
                    if (eff == null && n < price) { eff = n; src.add(p); }
                } else if (anyIn(k, "percent", "pct", "rate", "процент") || (v instanceof String && ((String) v).contains("%"))) {
                    if (pct == null && n <= 100) { pct = n; src.add(p); }
                } else if (anyIn(k, "amount", "sum", "value", "bonus", "сумм")) {
                    if (n <= 100 && pct == null && amt == null) { pct = n; src.add(p); }
                    else if (n > 100 && amt == null && n < price) { amt = n; src.add(p); }
                }
            }
        }
        if (pct == null && amt == null && eff == null) return null;
        if (amt == null) {
            if (eff != null) amt = price - eff;
            else amt = (double) (long) (price * pct / 100);
        }
        if (pct == null && amt != 0) pct = round1(amt / price * 100);
        if (eff == null) eff = price - amt;
        if (amt <= 0) return null;
        return new Bonus(pct == null ? 0 : pct, (int) Math.rint(amt), (int) Math.rint(eff), String.join(", ", src));
    }

    static String bonusCodes(Map<String, Object> offer) {
        TreeSet<String> codes = new TreeSet<>();
        for (Object b : Json.arr(offer.get("badges")))
            if (isBonusBadge(b)) { String c = cleanStr(Json.obj(b).get("code")); if (!c.isEmpty()) codes.add(c); }
        return String.join(", ", codes);
    }

    // ─── Расчёт ──────────────────────────────────────────────────────────

    /** Цена с бонусами при доле бонуса rate (0.1 = 10 %): бонус округляется вниз. */
    public static long bonusEff(long price, double rate) { return price - (long) (price * rate + 1e-9); }

    /** {P, P с бонусами} — наибольшая цена, при которой наша цена с бонусами ≤ конкурент с бонусами − undercut %. */
    public static long[] recommendPrice(Long compEffMin, double rate, double undercutPct) {
        if (compEffMin == null) return null;
        long target = (long) (compEffMin * (1 - undercutPct / 100) + 1e-9);
        if (target <= 0) return null;
        long p = rate < 1 ? (long) ((target + 1) / (1 - rate)) + 2 : target;
        while (p > 0 && bonusEff(p, rate) > target) p--;
        return new long[]{p, bonusEff(p, rate)};
    }

    static final class S {
        String name, our, code; int price, eff, rank, rankEff; double pct; Bonus bonus; Object rating, reviews;
    }

    /** Возвращает сводку (Map) и строки продавцов; ключ "_has_ours" в сводке. */
    public Object[] analyzeCard(Item item, List<Map<String, Object>> offers, Map<String, Object> meta) {
        List<S> sellers = new ArrayList<>();
        for (Map<String, Object> o : offers) {
            Double pr = num(o.get("price") instanceof String ? null : o.get("price"));
            if (pr == null && o.get("price") instanceof String) {
                try { pr = Double.parseDouble(((String) o.get("price")).trim()); } catch (Exception ignored) { }
            }
            if (pr == null) continue;
            int price = (int) Math.rint(pr);
            if (price <= 0) continue;
            S s = new S();
            s.name = o.get("merchantName") == null ? "" : String.valueOf(o.get("merchantName")).trim();
            s.price = price;
            s.bonus = extractBonus(o, price);
            s.pct = s.bonus != null ? s.bonus.pct : 0;
            s.code = s.bonus != null ? bonusCodes(o) : "";
            s.eff = s.bonus != null ? s.bonus.eff : price;
            s.rating = o.get("merchantRating");
            s.reviews = o.get("merchantReviewsQuantity");
            s.our = match(s.name, o.get("merchantId"));
            sellers.add(s);
        }
        sellers.sort(Comparator.<S>comparingInt(a -> a.price).thenComparing(a -> a.our == null).thenComparing(a -> a.name.toLowerCase(Locale.ROOT)));
        int n = sellers.size();
        for (S s : sellers) {
            int r = 1, re = 1;
            for (S x : sellers) { if (x.price < s.price) r++; if (x.eff < s.eff) re++; }
            s.rank = r; s.rankEff = re;
        }
        boolean cardHasBonus = false;
        for (S s : sellers) if (s.bonus != null) cardHasBonus = true;

        Map<String, S> ourBest = new LinkedHashMap<>();
        for (S s : sellers) if (s.our != null && !ourBest.containsKey(s.our)) ourBest.put(s.our, s);

        Integer kaspiMin = sellers.isEmpty() ? null : sellers.get(0).price;
        List<String> minSellers = new ArrayList<>();
        for (S s : sellers) if (kaspiMin != null && s.price == kaspiMin) minSellers.add(s.name);
        List<S> competitors = new ArrayList<>();
        for (S s : sellers) if (s.our == null) competitors.add(s);
        Integer compMin = competitors.isEmpty() ? null : competitors.get(0).price;
        List<String> compMinNames = new ArrayList<>();
        for (S s : competitors) if (s.price == compMin) compMinNames.add(s.name);

        String model = !item.model.isEmpty() ? item.model : String.valueOf(meta.getOrDefault("title", ""));
        String series = !item.series.isEmpty() ? item.series : String.valueOf(meta.getOrDefault("category", ""));

        Map<String, Object> sm = new LinkedHashMap<>();
        sm.put("Категория", Catalog.cat(item));
        sm.put("Серия / категория", series);
        sm.put("Brand", item.brand);
        sm.put("Код 1С", item.code1c);
        sm.put("Model", model);
        sm.put("Код Kaspi", item.sku);
        sm.put("Продавцов", n);
        sm.put("Kaspi Min.", kaspiMin);
        sm.put("Продавец Kaspi Min.", String.join(", ", minSellers));
        sm.put("Мин. конкурент", compMin);
        sm.put("Конкурент с мин. ценой", String.join(", ", compMinNames));
        for (String key : ourOrder) {
            S s = ourBest.get(key);
            Integer price = s != null ? s.price : null;
            sm.put(key + "|Цена", price);
            sm.put(key + "|Место", s != null ? s.rank + " из " + n : (n > 0 ? "нет" : ""));
            sm.put(key + "|rank", s != null ? s.rank : null);
            sm.put(key + "|Δ к min", price != null && kaspiMin != null ? price - kaspiMin : null);
            sm.put(key + "|Δ к конкуренту", price != null && compMin != null ? price - compMin : null);
        }
        String bestKey = "";
        for (String k : pricing) {
            S s = ourBest.get(k);
            if (s != null && (bestKey.isEmpty() || s.price < ourBest.get(bestKey).price)) bestKey = k;
        }
        boolean present = !bestKey.isEmpty();
        sm.put("Лучший из наших", bestKey);
        List<String> comment = new ArrayList<>();
        if (meta.get("warning") != null && !"".equals(meta.get("warning"))) comment.add(String.valueOf(meta.get("warning")));

        List<S> compEff = new ArrayList<>(competitors);
        compEff.sort(Comparator.<S>comparingInt(c -> c.eff).thenComparingInt(c -> c.price));
        Long compEffMin = compEff.isEmpty() ? null : (long) compEff.get(0).eff;
        sm.put("Мин. конкурент с бонусами", compEffMin);
        List<String> ce = new ArrayList<>();
        for (S c : compEff) if (c.eff == compEffMin) ce.add(c.name);
        sm.put("Конкурент (мин. с бонусами)", String.join(", ", ce));
        sm.put("Его цена без бонусов", compEff.isEmpty() ? null : compEff.get(0).price);
        sm.put("Его бонус, %", compEff.isEmpty() || compEff.get(0).pct == 0 ? null : compEff.get(0).pct);
        S best = present ? ourBest.get(bestKey) : null;
        double ourPct;
        if (best != null) ourPct = best.pct;
        else { ourPct = 0; for (S s : ourBest.values()) ourPct = Math.max(ourPct, s.pct); }
        sm.put("Наш бонус, %", ourPct == 0 ? null : ourPct);
        List<S> higher = new ArrayList<>();
        for (S c : competitors) if (c.pct > ourPct + 0.05) higher.add(c);
        higher.sort((a, b) -> Double.compare(b.pct, a.pct));
        StringBuilder hb = new StringBuilder();
        for (int k = 0; k < Math.min(5, higher.size()); k++) {
            if (k > 0) hb.append(", ");
            hb.append(higher.get(k).name).append(' ').append(fmtG(higher.get(k).pct)).append('%');
        }
        if (higher.size() > 5) hb.append(" и ещё ").append(higher.size() - 5);
        sm.put("Бонус выше нашего у", hb.toString());
        double maxComp = 0;
        for (S c : competitors) maxComp = Math.max(maxComp, c.pct);
        sm.put("Макс. бонус конкурента, %", maxComp == 0 ? null : maxComp);
        long[] rec = present ? recommendPrice(compEffMin, ourPct / 100, undercutPct) : null;
        sm.put("Рекомендуемая цена", rec == null ? null : rec[0]);
        sm.put("Рек. цена с бонусами", rec == null ? null : rec[1]);
        sm.put("Рек. к нашей цене, ₸", rec != null && rec[0] != 0 && best != null ? rec[0] - best.price : null);
        sm.put("Отрыв с бонусами, %", rec != null && rec[1] != 0 && compEffMin != null && compEffMin != 0
                ? (compEffMin - rec[1]) / (double) compEffMin : null);
        for (String key : pricing) {
            S s = ourBest.get(key);
            if (s != null && cardHasBonus && s.rankEff < s.rank) {
                boolean tie = false;
                for (S c : sellers) if (c.eff == s.eff && c.price < s.price) tie = true;
                comment.add(key + ": с бонусами " + s.rankEff + "-е место " + (tie ? "(ничья по округлению бонуса)" : "(обгон за счёт бонуса)"));
            }
        }
        sm.put("Комментарий", String.join("; ", comment));
        sm.put("_has_ours", !ourBest.isEmpty());

        List<Map<String, Object>> rows = new ArrayList<>();
        for (S s : sellers) {
            Map<String, Object> r = new LinkedHashMap<>();
            r.put("Код Kaspi", item.sku);
            r.put("Model", model);
            r.put("Место", s.rank);
            r.put("Продавец", s.name);
            r.put("Наш продавец", s.our == null ? "" : s.our);
            r.put("Цена", s.price);
            r.put("Δ к Kaspi Min.", s.price - kaspiMin);
            r.put("Бонус, %", s.bonus != null ? s.bonus.pct : null);
            r.put("Бонус, ₸", s.bonus != null ? s.bonus.amt : null);
            r.put("Цена с бонусами", cardHasBonus ? s.eff : null);
            r.put("Разница с бонусами, ₸", s.bonus != null ? s.price - s.eff : null);
            r.put("Акция", s.code);
            r.put("Место с бонусами", cardHasBonus ? s.rankEff : null);
            r.put("_bonus_src", s.bonus != null ? s.bonus.src : "");
            r.put("Рейтинг", s.rating);
            r.put("Отзывов", s.reviews);
            for (String key : ourOrder) {
                S ours = ourBest.get(key);
                r.put("Δ к " + key, ours != null ? s.price - ours.price : null);
                r.put("Δ к " + key + ", %", ours != null ? (s.price - ours.price) / (double) ours.price : null);
            }
            rows.add(r);
        }
        return new Object[]{sm, rows};
    }

    // ─── Полный проход ───────────────────────────────────────────────────

    /** Быстрая проверка связи: ошибка, если не ответила ни одна из трёх карточек; null — Kaspi отвечает. */
    public String probe(List<Item> items, PageFetcher f, AtomicBoolean cancel) {
        String err = null;
        for (int i = 0; i < Math.min(3, items.size()); i++) {
            String[] e = new String[1];
            if (fetchPage(f, items.get(i * (items.size() - 1) / 2 % items.size()).sku, 0, e, cancel) != null) return null;
            err = e[0];
        }
        return err;
    }

    public Report run(List<Item> items, PageFetcher fetcher, Log log, Progress progress, AtomicBoolean cancel) throws InterruptedException {
        long start = System.currentTimeMillis();
        log.line("Парсинг Kaspi");
        log.line("Наши продавцы: " + String.join(", ", ourOrder) + " | основа расчёта: " + String.join(", ", pricing));
        log.line("Потоков: " + workers + " | город: " + cityCode + " | отрыв: " + fmtG(undercutPct) + " %"
                + (bodyExtra.containsKey("product") ? "" : " | нет api.body_extra.product — Kaspi не пришлёт бонусы"));
        Report rep = new Report();
        rep.ourOrder = ourOrder; rep.pricing = pricing; rep.undercutPct = undercutPct; rep.total = items.size();

        Map<String, FetchResult> results = Collections.synchronizedMap(new HashMap<>());
        ExecutorService pool = Executors.newFixedThreadPool(workers);
        AtomicInteger done = new AtomicInteger(), ok = new AtomicInteger();
        int total = items.size();
        List<Future<?>> fs = new ArrayList<>();
        for (Item it : items) {
            fs.add(pool.submit(() -> {
                FetchResult r = cancel != null && cancel.get() ? errResult("отменено") : fetchAllOffers(fetcher, it.sku, cancel);
                results.put(it.sku, r);
                if (!r.offers.isEmpty()) ok.incrementAndGet();
                int d = done.incrementAndGet();
                if (progress != null) progress.update(d, total, ok.get());
                if (d % 100 == 0 || d == total) {
                    double el = (System.currentTimeMillis() - start) / 1000.0;
                    double rate = el > 0 ? d / el : 0;
                    long eta = rate > 0 ? (long) ((total - d) / rate) : 0;
                    log.line(String.format(Locale.ROOT, "  %d/%d | %.1f тов/сек | ETA %dм %dс | с продавцами: %d",
                            d, total, rate, eta / 60, eta % 60, ok.get()));
                }
            }));
        }
        pool.shutdown();
        pool.awaitTermination(2, TimeUnit.HOURS);
        if (cancel != null && cancel.get()) throw new InterruptedException("Отменено");

        for (Item it : items) {
            FetchResult r = results.get(it.sku);
            if (r == null) r = errResult("not fetched");
            Map<String, Object> meta = new HashMap<>(r.meta);
            if (!r.offers.isEmpty()) rep.withSellers++;
            if (r.meta.get("pageError") != null) rep.partial.add(it.sku);
            if (r.error != null) rep.errors.add(new String[]{it.sku, it.model, r.error});
            else if (r.offers.isEmpty()) meta.put("warning", "в карточке нет продавцов");
            if (meta.get("warning") != null) log.line("  [!] " + it.sku + ": " + meta.get("warning"));
            if (r.error != null) continue;
            Object[] a = analyzeCard(it, r.offers, meta);
            @SuppressWarnings("unchecked") Map<String, Object> sm = (Map<String, Object>) a[0];
            @SuppressWarnings("unchecked") List<Map<String, Object>> rows = (List<Map<String, Object>>) a[1];
            if (!Boolean.TRUE.equals(sm.remove("_has_ours")) && !showAll) {
                rep.hidden++;
                rep.hiddenSummaries.add(sm);
                rep.hiddenRows.addAll(rows);
                continue;
            }
            sm.put("_upd", rep.created.getTime());
            rep.summaries.add(sm);
            rep.sellerRows.addAll(rows);
        }
        sortSummaries(rep.summaries);
        logStats(rep, log, start);
        return rep;
    }

    public static void sortSummaries(List<Map<String, Object>> l) {
        l.sort(Comparator.<Map<String, Object>, String>comparing(s -> String.valueOf(s.get("Категория")).toLowerCase(Locale.ROOT))
                .thenComparing(s -> String.valueOf(s.get("Серия / категория")))
                .thenComparing(s -> String.valueOf(s.get("Model"))));
    }

    static FetchResult errResult(String e) { FetchResult r = new FetchResult(); r.error = e; return r; }

    void logStats(Report rep, Log log, long start) {
        if (showAll) log.line("  Показываются и карточки без наших продавцов");
        else log.line("  Карточек без наших продавцов (скрыты): " + rep.hidden);
        if (!Boolean.FALSE.equals(bonusCfg.get("enabled")) && !rep.sellerRows.isEmpty()) {
            TreeMap<Double, Integer> pcts = new TreeMap<>();
            Set<String> cards = new HashSet<>(), srcs = new TreeSet<>();
            int withBonus = 0;
            for (Map<String, Object> r : rep.sellerRows) {
                Object p = r.get("Бонус, %");
                double k = p == null ? 0 : ((Number) p).doubleValue();
                pcts.merge(k, 1, Integer::sum);
                if (r.get("Бонус, ₸") != null) {
                    withBonus++;
                    cards.add(String.valueOf(r.get("Код Kaspi")));
                    if (!"".equals(r.get("_bonus_src"))) srcs.add(String.valueOf(r.get("_bonus_src")));
                }
            }
            StringBuilder b = new StringBuilder();
            for (Map.Entry<Double, Integer> e : pcts.entrySet()) {
                if (b.length() > 0) b.append(", ");
                b.append(fmtG(e.getKey())).append("% — ").append(e.getValue());
            }
            log.line("  Бонусы по предложениям: " + b);
            int higher = 0;
            for (Map<String, Object> s : rep.summaries) if (!"".equals(s.get("Бонус выше нашего у"))) higher++;
            log.line("  Конкуренты с бонусом выше нашего: " + higher + " карточек");
            if (withBonus > 0) log.line("  Бонусы продавцов: " + withBonus + " предложений в " + cards.size() + " карточках (поля: " + String.join("; ", srcs) + ")");
            else log.line("  [!] Бонусы продавцов в ответе API не найдены — проверьте api.body_extra.product в настройках.");
        }
        List<String> st = new ArrayList<>();
        for (String key : ourOrder) {
            int pres = 0, first = 0;
            for (Map<String, Object> s : rep.summaries) {
                if (s.get(key + "|Цена") != null) pres++;
                if (Integer.valueOf(1).equals(s.get(key + "|rank"))) first++;
            }
            st.add(key + ": в " + pres + " карточках, 1-е место в " + first);
        }
        log.line("  " + String.join(" | ", st));
        long el = (System.currentTimeMillis() - start) / 1000;
        log.line("✓ Готово за " + el / 60 + " мин " + el % 60 + " сек | Товаров: " + rep.total + " | Строк продавцов: "
                + rep.sellerRows.size() + " | Ошибок: " + rep.errors.size());
    }

    // ─── Excel ───────────────────────────────────────────────────────────

    public static void saveExcel(Report rep, OutputStream out) throws java.io.IOException {
        final String HDR = "1F4E79", BONUS_HDR = "C55A11";
        final String[] GRP = {"C00000", "2E75B6", "548235", "7030A0", "BF8F00"};
        final String GREEN = "C6EFCE", YELLOW = "FFEB9C", RED = "FFC7CE", OURROW = "DDEBF7", BONUSF = "FCE4D6";
        final String PCT1 = "0.0\"%\"", NUM = "#,##0", DELTA = "+#,##0;-#,##0;0", PCT = "+0.0%;-0.0%;0.0%";
        XlsxWriter.Style FONT = new XlsxWriter.Style().border(1);
        XlsxWriter.Style BOLD = FONT.bold(true);
        XlsxWriter.Style GREY = FONT.color("808080");
        XlsxWriter.Style HEAD = FONT.bold(true).color("FFFFFF").fill(HDR).center(true).wrap(true);
        List<String> ourOrder = rep.ourOrder, pricing = rep.pricing;

        XlsxWriter wb = new XlsxWriter();
        XlsxWriter.Sheet ws = wb.addSheet("Сводка");
        String[] base = {"Категория", "Серия / категория", "Brand", "Код 1С", "Model", "Код Kaspi", "Продавцов",
                "Kaspi Min.", "Продавец Kaspi Min.", "Мин. конкурент", "Конкурент с мин. ценой"};
        String[] sub = {"Цена", "Место", "Δ к min", "Δ к конкуренту"};
        String[] tail = {"Лучший из наших", "Мин среди наших", "Максимальная разница",
                "Наш бонус, %", "Макс. бонус конкурента, %", "Бонус выше нашего у",
                "Мин. конкурент с бонусами", "Конкурент (мин. с бонусами)", "Его цена без бонусов",
                "Его бонус, %", "Рекомендуемая цена", "Рек. цена с бонусами",
                "Отрыв с бонусами, %", "Рек. к нашей цене, ₸", "Комментарий"};
        Set<String> bonusTail = new HashSet<>(java.util.Arrays.asList("Наш бонус, %", "Макс. бонус конкурента, %", "Мин. конкурент с бонусами",
                "Конкурент (мин. с бонусами)", "Его цена без бонусов", "Его бонус, %",
                "Рекомендуемая цена", "Рек. цена с бонусами", "Отрыв с бонусами, %"));
        int col = 1;
        for (String nm : base) { ws.set(1, col, nm, HEAD); ws.set(2, col, null, HEAD); ws.merge(1, col, 2, col); col++; }
        Map<String, Integer> gStart = new LinkedHashMap<>();
        Map<String, String> gColor = new LinkedHashMap<>();
        for (int gi = 0; gi < ourOrder.size(); gi++) {
            String key = ourOrder.get(gi), color = GRP[gi % GRP.length];
            gStart.put(key, col); gColor.put(key, color);
            XlsxWriter.Style gh = HEAD.fill(color);
            for (int j = 0; j < sub.length; j++) { ws.set(1, col + j, j == 0 ? key : null, gh); ws.set(2, col + j, sub[j], gh); }
            ws.merge(1, col, 1, col + sub.length - 1);
            col += sub.length;
        }
        int tailStart = col;
        for (String nm : tail) {
            XlsxWriter.Style h = bonusTail.contains(nm) || nm.equals("Бонус выше нашего у") ? HEAD.fill(BONUS_HDR) : HEAD;
            ws.set(1, col, nm, h); ws.set(2, col, null, HEAD); ws.merge(1, col, 2, col); col++;
        }
        int lastCol = col - 1;

        int ri = 3;
        for (Map<String, Object> s : rep.summaries) {
            for (int c = 0; c < base.length; c++) {
                String nm = base[c];
                ws.set(ri, c + 1, s.get(nm), nm.equals("Kaspi Min.") || nm.equals("Мин. конкурент") ? FONT.fmt(NUM) : FONT);
            }
            for (String key : ourOrder) {
                int st = gStart.get(key);
                Object price = s.get(key + "|Цена"), rank = s.get(key + "|rank");
                Object dComp = s.get(key + "|Δ к конкуренту");
                Object[] vals = {price, s.get(key + "|Место"), s.get(key + "|Δ к min"), dComp};
                String[] fm = {NUM, null, DELTA, DELTA};
                String fill = null;
                if (Integer.valueOf(1).equals(rank)) fill = GREEN;
                else if (dComp instanceof Number && ((Number) dComp).doubleValue() > 0) fill = RED;
                else if (rank != null) fill = YELLOW;
                for (int k = 0; k < 4; k++) {
                    XlsxWriter.Style stl = price != null ? FONT : GREY;
                    if (fm[k] != null) stl = stl.fmt(fm[k]);
                    if (k == 1) stl = stl.center(true);
                    if (fill != null) stl = stl.fill(fill);
                    ws.set(ri, st + k, vals[k], stl);
                }
            }
            for (int j = 0; j < tail.length; j++) {
                String nm = tail[j];
                Object value = s.get(nm);
                String fmt = null;
                if (nm.equals("Мин среди наших") || nm.equals("Максимальная разница")) {
                    StringBuilder refs = new StringBuilder();
                    for (String k : pricing) {
                        if (refs.length() > 0) refs.append(',');
                        refs.append(XlsxWriter.ref(ri, gStart.get(k) + (nm.equals("Мин среди наших") ? 0 : 3)));
                    }
                    value = "=IF(COUNT(" + refs + ")=0,\"\",MIN(" + refs + "))";
                    fmt = nm.equals("Мин среди наших") ? NUM : DELTA;
                } else if (nm.equals("Мин. конкурент с бонусами") || nm.equals("Его цена без бонусов")
                        || nm.equals("Рекомендуемая цена") || nm.equals("Рек. цена с бонусами")) fmt = NUM;
                else if (nm.equals("Наш бонус, %") || nm.equals("Макс. бонус конкурента, %") || nm.equals("Его бонус, %")) fmt = PCT1;
                else if (nm.equals("Отрыв с бонусами, %")) fmt = "0.0%";
                else if (nm.equals("Рек. к нашей цене, ₸")) fmt = DELTA;
                XlsxWriter.Style stl = FONT;
                if (fmt != null) stl = stl.fmt(fmt);
                if (bonusTail.contains(nm)) stl = stl.fill(BONUSF);
                if (nm.equals("Бонус выше нашего у") && value != null && !"".equals(value)) stl = stl.fill(RED).bold(true).color("C00000");
                if (nm.equals("Рекомендуемая цена")) stl = stl.bold(true);
                ws.set(ri, tailStart + j, value, stl);
            }
            ri++;
        }
        double[] tw = {15, 13, 13, 9, 11, 26, 13, 22, 13, 9, 13, 13, 10, 12, 45};
        double[] bw = {16, 20, 9, 13, 38, 12, 10, 12, 22, 12, 22};
        int wc = 1;
        for (double w : bw) ws.width(wc++, w);
        for (int g = 0; g < ourOrder.size(); g++) for (double w : new double[]{11, 10, 11, 13}) ws.width(wc++, w);
        for (double w : tw) ws.width(wc++, w);
        ws.height(2, 30);
        ws.freeze("G3");
        if (!rep.summaries.isEmpty()) ws.autoFilter("A2:" + XlsxWriter.colName(lastCol) + (rep.summaries.size() + 2));

        // ── Все продавцы ──
        XlsxWriter.Sheet ws2 = wb.addSheet("Все продавцы");
        List<String> cols2 = new ArrayList<>(java.util.Arrays.asList("Код Kaspi", "Model", "Место", "Продавец", "Наш продавец", "Цена", "Δ к Kaspi Min.",
                "Бонус, %", "Бонус, ₸", "Цена с бонусами", "Разница с бонусами, ₸", "Место с бонусами", "Акция"));
        Set<String> bonusCols = new HashSet<>(java.util.Arrays.asList("Бонус, %", "Бонус, ₸", "Цена с бонусами", "Разница с бонусами, ₸", "Место с бонусами", "Акция"));
        Set<String> ourDelta = new HashSet<>();
        for (String k : ourOrder) { cols2.add("Δ к " + k); cols2.add("Δ к " + k + ", %"); ourDelta.add("Δ к " + k); ourDelta.add("Δ к " + k + ", %"); }
        cols2.add("Рейтинг"); cols2.add("Отзывов");
        for (int c = 0; c < cols2.size(); c++) {
            String nm = cols2.get(c);
            XlsxWriter.Style h = HEAD;
            for (String k : ourOrder) if (nm.equals("Δ к " + k) || nm.equals("Δ к " + k + ", %")) h = HEAD.fill(gColor.get(k));
            if (bonusCols.contains(nm)) h = HEAD.fill(BONUS_HDR);
            ws2.set(1, c + 1, nm, h);
        }
        Map<String, Integer> order = new HashMap<>();
        for (int k = 0; k < rep.summaries.size(); k++) order.put(String.valueOf(rep.summaries.get(k).get("Код Kaspi")), k);
        List<Map<String, Object>> rows = new ArrayList<>(rep.sellerRows);
        rows.sort(Comparator.<Map<String, Object>>comparingInt(r -> order.getOrDefault(String.valueOf(r.get("Код Kaspi")), Integer.MAX_VALUE))
                .thenComparingInt(r -> (Integer) r.get("Место"))
                .thenComparing(r -> "".equals(r.get("Наш продавец"))));
        String prev = null;
        int placeEffCol = cols2.indexOf("Место с бонусами") + 1;
        ri = 2;
        for (Map<String, Object> r : rows) {
            boolean ours = !"".equals(r.get("Наш продавец"));
            String sku = String.valueOf(r.get("Код Kaspi"));
            boolean newCard = prev != null && !sku.equals(prev);
            for (int c = 0; c < cols2.size(); c++) {
                String nm = cols2.get(c);
                Object v = r.get(nm);
                XlsxWriter.Style stl = (ours ? BOLD : FONT).border(newCard ? 2 : 1);
                if (nm.equals("Цена") || nm.equals("Бонус, ₸") || nm.equals("Цена с бонусами") || nm.equals("Разница с бонусами, ₸")) stl = stl.fmt(NUM);
                else if (nm.equals("Бонус, %")) stl = stl.fmt(PCT1);
                else if (nm.endsWith(", %")) stl = stl.fmt(PCT);
                else if (nm.startsWith("Δ")) stl = stl.fmt(DELTA);
                if (ours) stl = stl.fill(OURROW);
                else if (ourDelta.contains(nm) && v instanceof Number && ((Number) v).doubleValue() < 0) stl = stl.fill(RED);
                if (bonusCols.contains(nm) && r.get("Бонус, ₸") != null) stl = stl.fill(BONUSF);
                if (c + 1 == 3 || c + 1 == placeEffCol) stl = stl.center(true);
                if (c + 1 == placeEffCol && r.get("Место с бонусами") != null && (Integer) r.get("Место с бонусами") < (Integer) r.get("Место"))
                    stl = stl.bold(true).color("C00000");
                ws2.set(ri, c + 1, v, stl);
            }
            prev = sku;
            ri++;
        }
        double[] w2 = {12, 38, 7, 26, 13, 11, 12, 9, 10, 12, 11, 10, 22};
        wc = 1;
        for (double w : w2) ws2.width(wc++, w);
        for (int g = 0; g < ourOrder.size(); g++) { ws2.width(wc++, 12); ws2.width(wc++, 10); }
        ws2.width(wc++, 9); ws2.width(wc, 9);
        ws2.height(1, 30);
        ws2.freeze("E2");
        if (!rows.isEmpty()) ws2.autoFilter("A1:" + XlsxWriter.colName(cols2.size()) + (rows.size() + 1));

        // ── Ошибки ──
        XlsxWriter.Sheet ws3 = wb.addSheet("Ошибки");
        String[] h3 = {"Код Kaspi", "Model", "Ошибка"};
        for (int c = 0; c < 3; c++) ws3.set(1, c + 1, h3[c], HEAD);
        XlsxWriter.Style plain = new XlsxWriter.Style();
        ri = 2;
        for (String[] e : rep.errors) { for (int c = 0; c < 3; c++) ws3.set(ri, c + 1, e[c], plain); ri++; }
        if (rep.errors.isEmpty()) ws3.set(2, 1, "Ошибок нет", plain.color("808080"));
        ws3.width(1, 12); ws3.width(2, 40); ws3.width(3, 40);

        // ── Легенда ──
        XlsxWriter.Sheet ws4 = wb.addSheet("Легенда");
        String up = fmtG(rep.undercutPct);
        List<String> notPricing = new ArrayList<>();
        for (String k : ourOrder) if (!pricing.contains(k)) notPricing.add(k);
        String[][] legend = {
                {"Отчёт сформирован", new SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.ROOT).format(rep.created), null},
                {"Наши продавцы", String.join(", ", ourOrder), null},
                {"Место", "Позиция продавца по цене в карточке Kaspi: 1 — самая низкая цена. При одинаковой цене продавцы делят место. «нет» — продавца нет в карточке.", null},
                {"Δ к min", "Цена нашего продавца минус минимальная цена в карточке, ₸. 0 — мы на минимуме.", null},
                {"Δ к конкуренту", "Цена нашего продавца минус минимальная цена среди остальных (не наших) продавцов. Отрицательное — мы дешевле всех конкурентов.", null},
                {"Δ к <наш продавец>", "Лист «Все продавцы»: цена продавца минус цена нашего продавца. Отрицательное — продавец дешевле нас.", null},
                {"Мин среди наших", "Минимальная цена среди " + String.join(", ", pricing) + ".", null},
                {"Максимальная разница", "Наименьшее «Δ к конкуренту» среди " + String.join(", ", pricing) + ".", null},
                {"Наш бонус, %", "Бонус лучшего из наших продавцов (у кого ниже цена).", BONUSF},
                {"Макс. бонус конкурента, %", "Наибольший бонус среди конкурентов в карточке.", BONUSF},
                {"Бонус выше нашего у", "Конкуренты, у которых бонус больше нашего, — запустили свои бонусы сверх общей акции. Пусто — таких нет.", RED},
                {"Мин. конкурент с бонусами", "Минимальная цена с бонусами среди конкурентов (так видит покупатель в приложении); рядом — кто это, его цена без бонусов и его бонус.", BONUSF},
                {"Рекомендуемая цена", "Наибольшая цена, при которой НАША цена с бонусами минимум на " + up + " % ниже «Мин. конкурент с бонусами». Учитывает наш бонус и округление бонуса вниз. Процент — в настройках приложения (undercut_pct).", BONUSF},
                {"Рек. цена с бонусами", "Наша цена с бонусами при рекомендуемой цене.", BONUSF},
                {"Отрыв с бонусами, %", "Насколько наша цена с бонусами ниже конкурента (не меньше " + up + " %).", BONUSF},
                {"Рек. к нашей цене, ₸", "Рекомендуемая цена минус текущая цена лучшего из наших. Отрицательное — снижать, положительное — можно поднять.", null},
                {"Не за основу расчёта", notPricing.isEmpty() ? "—" : String.join(", ", notPricing), null},
                {"В отчёт не попадают", "Карточки, где нет ни одного из наших продавцов (" + String.join(", ", ourOrder) + ").", null},
                {"Сводка: зелёный", "Наш продавец на 1-м месте.", GREEN},
                {"Сводка: жёлтый", "Не 1-е место, но не дороже конкурентов (выше только другой наш продавец).", YELLOW},
                {"Сводка: красный", "Наш продавец дороже минимальной цены конкурентов.", RED},
                {"Все продавцы: красный", "Конкурент дешевле соответствующего нашего продавца.", RED},
                {"Все продавцы: голубой", "Строка нашего продавца.", OURROW},
                {"Бонус, % / Бонус, ₸", "Бонусы, которые продавец начисляет покупателю за этот товар (видны только в мобильном приложении Kaspi). Пусто — бонусов нет.", BONUSF},
                {"Разница с бонусами, ₸ / Акция", "Лист «Все продавцы»: цена минус цена с бонусами; код акции Kaspi. Разные коды или проценты у продавцов — кто-то запустил свой бонус.", BONUSF},
                {"Цена с бонусами", "Цена минус бонус продавца. Заполняется во всех строках карточки, если хотя бы у одного продавца есть бонус.", null},
                {"Место с бонусами", "Место по цене с бонусами — так продавцы стоят в приложении. Красным — продавец с бонусом обошёл тех, кто дешевле по обычной цене.", null},
        };
        for (int k = 0; k < legend.length; k++) {
            XlsxWriter.Style a = plain.bold(true);
            if (legend[k][2] != null) a = a.fill(legend[k][2]);
            ws4.set(k + 1, 1, legend[k][0], a);
            ws4.set(k + 1, 2, legend[k][1], plain.wrap(true).vtop(true));
        }
        ws4.width(1, 26); ws4.width(2, 95);

        wb.save(out);
    }

    // ─── Сохранение результата для экрана приложения ─────────────────────

    public static String reportToJson(Report rep) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("created", rep.created.getTime());
        m.put("ourOrder", rep.ourOrder);
        m.put("pricing", rep.pricing);
        m.put("undercutPct", rep.undercutPct);
        m.put("total", rep.total);
        m.put("hidden", rep.hidden);
        m.put("summaries", rep.summaries);
        m.put("sellerRows", rep.sellerRows);
        List<Object> er = new ArrayList<>();
        for (String[] e : rep.errors) er.add(java.util.Arrays.asList((Object[]) e));
        m.put("errors", er);
        return Json.write(m);
    }

    @SuppressWarnings("unchecked")
    public static Report reportFromJson(String s) {
        Map<String, Object> m = Json.obj(Json.parse(s));
        Report r = new Report();
        r.created = new Date(((Number) m.get("created")).longValue());
        r.ourOrder = new ArrayList<>(); for (Object o : Json.arr(m.get("ourOrder"))) r.ourOrder.add(String.valueOf(o));
        r.pricing = new ArrayList<>(); for (Object o : Json.arr(m.get("pricing"))) r.pricing.add(String.valueOf(o));
        r.undercutPct = ((Number) m.get("undercutPct")).doubleValue();
        r.total = ((Number) m.get("total")).intValue();
        r.hidden = ((Number) m.get("hidden")).intValue();
        for (Object o : Json.arr(m.get("summaries"))) r.summaries.add(normalizeInts(Json.obj(o)));
        for (Object o : Json.arr(m.get("sellerRows"))) r.sellerRows.add(normalizeInts(Json.obj(o)));
        for (Object o : Json.arr(m.get("errors"))) {
            List<Object> l = Json.arr(o);
            r.errors.add(new String[]{String.valueOf(l.get(0)), String.valueOf(l.get(1)), String.valueOf(l.get(2))});
        }
        return r;
    }

    /** После JSON целые приходят как Long — приводим к Integer, как при расчёте. */
    static Map<String, Object> normalizeInts(Map<String, Object> m) {
        for (Map.Entry<String, Object> e : m.entrySet())
            if (e.getValue() instanceof Long) {
                long v = (Long) e.getValue();
                if (v >= Integer.MIN_VALUE && v <= Integer.MAX_VALUE
                        && !e.getKey().equals("Мин. конкурент с бонусами") && !e.getKey().startsWith("Рек")) e.setValue((int) v);
            }
        return m;
    }

    /** Список уникальных ключей (для отладки). */
    static Set<String> keys(List<Map<String, Object>> l) { Set<String> s = new LinkedHashSet<>(); for (Map<String, Object> m : l) s.addAll(m.keySet()); return s; }
}
