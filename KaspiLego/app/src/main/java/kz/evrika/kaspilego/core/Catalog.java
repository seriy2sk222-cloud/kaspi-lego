package kz.evrika.kaspilego.core;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/** Список товаров для парсинга: хранится в приложении (catalog.json), у каждого товара своя категория. */
public final class Catalog {

    public static final String NO_CAT = "Без категории";

    public final List<Parser.Item> items = new ArrayList<>();

    public static String cat(Parser.Item it) {
        return it.category == null || it.category.trim().isEmpty() ? NO_CAT : it.category.trim();
    }

    public static String cleanCat(String s) {
        return s == null || s.trim().isEmpty() ? NO_CAT : s.trim();
    }

    public static Catalog fromJson(String s) {
        Catalog c = new Catalog();
        for (Object o : Json.arr(Json.obj(Json.parse(s)).get("items"))) {
            Map<String, Object> m = Json.obj(o);
            Parser.Item it = new Parser.Item();
            it.sku = Parser.cleanStr(m.get("sku"));
            if (it.sku.isEmpty()) continue;
            it.model = Parser.cleanStr(m.get("model"));
            it.code1c = Parser.cleanStr(m.get("code1c"));
            it.brand = Parser.cleanStr(m.get("brand"));
            it.series = Parser.cleanStr(m.get("series"));
            it.category = cleanCat(Parser.cleanStr(m.get("category")));
            if (c.find(it.sku) == null) c.items.add(it);
        }
        return c;
    }

    public String toJson() {
        List<Object> l = new ArrayList<>();
        for (Parser.Item it : items) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("sku", it.sku);
            m.put("model", it.model);
            m.put("code1c", it.code1c);
            m.put("brand", it.brand);
            m.put("series", it.series);
            m.put("category", cat(it));
            l.add(m);
        }
        Map<String, Object> root = new LinkedHashMap<>();
        root.put("version", 1);
        root.put("items", l);
        return Json.write(root);
    }

    public Parser.Item find(String sku) {
        for (Parser.Item it : items) if (it.sku.equals(sku)) return it;
        return null;
    }

    /** Категории по алфавиту с количеством товаров. */
    public Map<String, Integer> categories() {
        TreeMap<String, Integer> m = new TreeMap<>((a, b) -> a.toLowerCase(Locale.ROOT).compareTo(b.toLowerCase(Locale.ROOT)));
        for (Parser.Item it : items) m.merge(cat(it), 1, Integer::sum);
        return new LinkedHashMap<>(m);
    }

    /** Копии товаров выбранных категорий — для фонового парсинга. */
    public List<Parser.Item> inCategories(Collection<String> cats) {
        List<Parser.Item> r = new ArrayList<>();
        for (Parser.Item it : items) if (cats.contains(cat(it))) r.add(copy(it));
        return r;
    }

    public Map<String, String> skuToCategory() {
        Map<String, String> m = new LinkedHashMap<>();
        for (Parser.Item it : items) m.put(it.sku, cat(it));
        return m;
    }

    public static Parser.Item copy(Parser.Item s) {
        Parser.Item it = new Parser.Item();
        it.sku = s.sku; it.model = s.model; it.code1c = s.code1c; it.brand = s.brand;
        it.series = s.series; it.category = cat(s);
        return it;
    }

    /** Добавляет новые товары, у существующих (тот же код Kaspi) обновляет категорию и непустые поля. {добавлено, обновлено} */
    public int[] merge(List<Parser.Item> add) {
        int added = 0, updated = 0;
        for (Parser.Item n : add) {
            if (n.sku == null || n.sku.isEmpty()) continue;
            Parser.Item e = find(n.sku);
            if (e == null) {
                Parser.Item c = copy(n);
                items.add(c);
                added++;
            } else {
                if (!n.model.isEmpty()) e.model = n.model;
                if (!n.code1c.isEmpty()) e.code1c = n.code1c;
                if (!n.brand.isEmpty()) e.brand = n.brand;
                if (!n.series.isEmpty()) e.series = n.series;
                e.category = cat(n);
                updated++;
            }
        }
        return new int[]{added, updated};
    }

    public int removeCategory(String category) {
        int n = items.size();
        items.removeIf(it -> cat(it).equals(category));
        return n - items.size();
    }

    public int renameCategory(String from, String to) {
        int n = 0;
        for (Parser.Item it : items) if (cat(it).equals(from)) { it.category = cleanCat(to); n++; }
        return n;
    }
}
