package kz.evrika.kaspilego;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.AutoCompleteTextView;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicBoolean;

import kz.evrika.kaspilego.core.Catalog;
import kz.evrika.kaspilego.core.Compare;
import kz.evrika.kaspilego.core.Json;
import kz.evrika.kaspilego.core.Parser;
import kz.evrika.kaspilego.core.XlsxWriter;

public class MainActivity extends Activity {

    static final int REQ_IMPORT = 2;
    static final String ALL = "Все категории";
    static final String[] FILTERS = {"Все карточки", "Снижать цену", "Можно поднять", "Бонус конкурента выше нашего",
            "Мы не на 1-м месте", "Мы на 1-м месте"};

    // состояние живёт в статике — переживает пересоздание экрана
    static Parser.Report report;
    static Thread job;
    static AtomicBoolean cancel;
    static final StringBuilder logBuf = new StringBuilder();
    static int progDone, progTotal, progOk;
    static Catalog catalog;

    TextView status, logView, empty;
    ProgressBar progress;
    Button runBtn;
    ListView list;
    EditText search;
    Spinner filter, catFilter;
    final List<String> catNames = new ArrayList<>(), catLabels = new ArrayList<>();
    Runnable productsRefresh;   // обновить открытый экран «Товары»
    String productsCat = ALL;   // выбранная там категория
    CardAdapter adapter;
    final List<Map<String, Object>> shown = new ArrayList<>();

    // ─── Файлы ───────────────────────────────────────────────────────────
    File configFile() { return new File(getFilesDir(), "config.json"); }
    File referenceFile() { return new File(getFilesDir(), "reference.xlsx"); }   // старый загруженный справочник (для переноса)
    static File catalogFile(Context c) { return new File(c.getFilesDir(), "catalog.json"); }
    File reportJson() { return new File(getFilesDir(), "last_report.json"); }
    File reportXlsx() { return new File(getFilesDir(), "LEGO_Kaspi_prices.xlsx"); }
    SharedPreferences prefs() { return getSharedPreferences("kaspi_lego", MODE_PRIVATE); }

    String readText(File f) {
        try (InputStream in = new FileInputStream(f)) { return new String(readAll(in), StandardCharsets.UTF_8); }
        catch (Exception e) { return null; }
    }

    static byte[] readAll(InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        byte[] b = new byte[16384];
        int n;
        while ((n = in.read(b)) > 0) o.write(b, 0, n);
        return o.toByteArray();
    }

    static void writeText(File f, String s) throws java.io.IOException {
        try (OutputStream o = new FileOutputStream(f)) { o.write(s.getBytes(StandardCharsets.UTF_8)); }
    }

    String configText() {
        String s = readText(configFile());
        return s == null ? Parser.DEFAULT_CONFIG_JSON : s;
    }

    InputStream openReference() throws java.io.IOException {
        if (referenceFile().exists()) return new FileInputStream(referenceFile());
        return getAssets().open("reference.xlsx");
    }

    /** Список товаров. При первом запуске переносится из справочника LEGO в категорию «LEGO». */
    Catalog catalog() {
        if (catalog != null) return catalog;
        File f = catalogFile(this);
        if (f.exists()) {
            try { catalog = Catalog.fromJson(readText(f)); return catalog; }
            catch (Exception e) { toast("Список товаров повреждён: " + e.getMessage()); }
        }
        catalog = new Catalog();
        try (InputStream in = openReference()) {
            for (Parser.Item it : Parser.loadItems(in, m -> { })) {
                if (it.category.isEmpty()) it.category = "LEGO";
                if (it.brand.isEmpty()) it.brand = "LEGO";
                catalog.items.add(it);
            }
        } catch (Exception e) { toast("Справочник не прочитан: " + e.getMessage()); }
        saveCatalog(this);
        return catalog;
    }

    static void saveCatalog(Context c) {
        if (catalog == null) return;
        try { writeText(catalogFile(c), catalog.toJson()); }
        catch (Exception e) { Toast.makeText(c, "Не сохранено: " + e.getMessage(), Toast.LENGTH_LONG).show(); }
    }

    // ─── Экран ───────────────────────────────────────────────────────────
    int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(10), dp(10), dp(10), dp(4));
        root.setBackgroundColor(Color.WHITE);

        TextView title = new TextView(this);
        title.setText("Kaspi — цены и бонусы");
        title.setTextSize(19);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(0xFF1F4E79);
        root.addView(title);

        status = new TextView(this);
        status.setTextSize(13);
        status.setTextColor(0xFF444444);
        status.setPadding(0, dp(2), 0, dp(6));
        root.addView(status);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        runBtn = button("Обновить цены", v -> onRun());
        row.addView(runBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.3f));
        row.addView(button("Товары", v -> showProducts()), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(button("ТОП-4", v -> showCompare()), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(row);
        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.addView(button("Открыть Excel", v -> openExcel()), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row2.addView(button("Отправить Excel", v -> shareExcel()), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row2.addView(button("⚙", v -> showSettings()), new LinearLayout.LayoutParams(dp(52), ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(row2);

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setVisibility(View.GONE);
        root.addView(progress);

        logView = new TextView(this);
        logView.setTextSize(11);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setTextColor(0xFF333333);
        logView.setBackgroundColor(0xFFF3F3F3);
        logView.setPadding(dp(6), dp(4), dp(6), dp(4));
        logView.setMaxLines(6);
        logView.setVisibility(View.GONE);
        logView.setOnClickListener(v -> showLog());
        root.addView(logView);

        LinearLayout frow = new LinearLayout(this);
        frow.setOrientation(LinearLayout.HORIZONTAL);
        frow.setPadding(0, dp(6), 0, dp(4));
        filter = new Spinner(this);
        ArrayAdapter<String> fa = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, FILTERS);
        fa.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        filter.setAdapter(fa);
        filter.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) { applyFilter(); }
            @Override public void onNothingSelected(AdapterView<?> p) { }
        });
        catFilter = new Spinner(this);
        catFilter.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) { applyFilter(); }
            @Override public void onNothingSelected(AdapterView<?> p) { }
        });
        frow.addView(catFilter, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        frow.addView(filter, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(frow);
        search = new EditText(this);
        search.setHint("Поиск: модель, код");
        search.setSingleLine(true);
        search.setTextSize(14);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { applyFilter(); }
            @Override public void afterTextChanged(Editable s) { }
        });
        root.addView(search);

        empty = new TextView(this);
        empty.setText("Отчёта ещё нет. Проверьте список в «Товары» и нажмите «Обновить цены» — можно выбрать одну или несколько категорий.");
        empty.setPadding(dp(4), dp(20), dp(4), dp(20));
        empty.setTextColor(0xFF666666);
        root.addView(empty);

        list = new ListView(this);
        adapter = new CardAdapter();
        list.setAdapter(adapter);
        list.setOnItemClickListener((p, v, pos, id) -> showCard(shown.get(pos)));
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        setContentView(root);

        if (report == null && reportJson().exists()) {
            try { report = Parser.reportFromJson(readText(reportJson())); } catch (Exception e) { report = null; }
        }
        refreshAll();
        if (job != null && job.isAlive()) startUiTicker();
    }

    Button button(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(14);
        b.setOnClickListener(l);
        return b;
    }

    void refreshAll() {
        boolean running = job != null && job.isAlive();
        runBtn.setText(running ? "Остановить" : "Обновить цены");
        progress.setVisibility(running ? View.VISIBLE : View.GONE);
        if (running) {
            progress.setMax(Math.max(1, progTotal));
            progress.setProgress(progDone);
        }
        synchronized (logBuf) {
            logView.setVisibility(logBuf.length() > 0 ? View.VISIBLE : View.GONE);
            String s = logBuf.toString();
            String[] lines = s.split("\n");
            StringBuilder tail = new StringBuilder();
            for (int i = Math.max(0, lines.length - 6); i < lines.length; i++) tail.append(lines[i]).append(i < lines.length - 1 ? "\n" : "");
            logView.setText(tail);
        }
        if (running) status.setText(String.format(Locale.ROOT, "Опрос Kaspi: %d из %d, с продавцами: %d", progDone, progTotal, progOk));
        else if (report != null) {
            int down = 0, up = 0, higher = 0;
            for (Map<String, Object> s : report.summaries) {
                Double d = dbl(s.get("Рек. к нашей цене, ₸"));
                if (d != null && d < 0) down++;
                if (d != null && d > 0) up++;
                if (!"".equals(str(s.get("Бонус выше нашего у")))) higher++;
            }
            status.setText(new SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.ROOT).format(report.created)
                    + " · карточек " + report.summaries.size() + " · снижать " + down + " · поднять " + up
                    + (higher > 0 ? " · бонус выше нашего: " + higher : "")
                    + (report.errors.isEmpty() ? "" : " · ошибок " + report.errors.size()));
        } else status.setText("Товаров: " + catalog().items.size() + " · категорий: " + catalog().categories().size());
        empty.setVisibility(report == null ? View.VISIBLE : View.GONE);
        updateCatFilter();
        applyFilter();
    }

    void applyFilter() {
        if (adapter == null) return;
        shown.clear();
        if (report != null) {
            String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
            int f = filter.getSelectedItemPosition();
            String cat = selectedCat();
            for (Map<String, Object> s : report.summaries) {
                if (cat != null && !cat.equals(catOf(s))) continue;
                if (!q.isEmpty()) {
                    String hay = (str(s.get("Model")) + " " + str(s.get("Код Kaspi")) + " " + str(s.get("Код 1С")) + " " + str(s.get("Серия / категория"))).toLowerCase(Locale.ROOT);
                    if (!hay.contains(q)) continue;
                }
                Double d = dbl(s.get("Рек. к нашей цене, ₸"));
                boolean first = isFirst(s);
                if (f == 1 && !(d != null && d < 0)) continue;
                if (f == 2 && !(d != null && d > 0)) continue;
                if (f == 3 && "".equals(str(s.get("Бонус выше нашего у")))) continue;
                if (f == 4 && first) continue;
                if (f == 5 && !first) continue;
                shown.add(s);
            }
        }
        adapter.notifyDataSetChanged();
    }

    static String catOf(Map<String, Object> s) {
        Object c = s.get("Категория");
        return c == null || "".equals(c) ? Catalog.NO_CAT : String.valueOf(c);
    }

    String selectedCat() {
        int p = catFilter.getSelectedItemPosition();
        return p <= 0 || p >= catNames.size() ? null : catNames.get(p);
    }

    /** Пересобирает список категорий в фильтре (по текущему отчёту), сохраняя выбор. */
    void updateCatFilter() {
        TreeSet<String> cats = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
        if (report != null) for (Map<String, Object> s : report.summaries) cats.add(catOf(s));
        List<String> names = new ArrayList<>();
        names.add(ALL);
        names.addAll(cats);
        List<String> labels = new ArrayList<>();
        for (String n : names) {
            int k = 0;
            if (report != null) for (Map<String, Object> s : report.summaries) if (n.equals(ALL) || n.equals(catOf(s))) k++;
            labels.add(n + " (" + k + ")");
        }
        if (labels.equals(catLabels)) return;
        String keep = selectedCat();
        catNames.clear();
        catNames.addAll(names);
        catLabels.clear();
        catLabels.addAll(labels);
        ArrayAdapter<String> a = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, labels);
        a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        catFilter.setAdapter(a);
        int idx = keep == null ? 0 : Math.max(0, names.indexOf(keep));
        catFilter.setSelection(idx);
    }

    boolean isFirst(Map<String, Object> s) {
        for (String k : report.pricing) if (Integer.valueOf(1).equals(asInt(s.get(k + "|rank")))) return true;
        return false;
    }

    // ─── Запуск парсинга ─────────────────────────────────────────────────
    void log(String msg) {
        synchronized (logBuf) {
            if (logBuf.length() > 200000) logBuf.delete(0, 100000);
            logBuf.append(new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new Date())).append(' ').append(msg).append('\n');
        }
    }

    void onRun() {
        if (job != null && job.isAlive()) {
            if (cancel != null) cancel.set(true);
            log("Остановка…");
            refreshAll();
            return;
        }
        Catalog c = catalog();
        if (c.items.isEmpty()) { toast("Список товаров пуст — добавьте товары в «Товары»."); return; }
        Map<String, Integer> cats = c.categories();
        if (cats.size() == 1) { startRun(new HashSet<>(cats.keySet())); return; }
        chooseCategories(cats);
    }

    /** Диалог выбора категорий для парсинга (выбор запоминается). */
    void chooseCategories(Map<String, Integer> cats) {
        final List<String> names = new ArrayList<>(cats.keySet());
        final String[] labels = new String[names.size()];
        final boolean[] checked = new boolean[names.size()];
        Set<String> saved = prefs().getStringSet("run_cats", null);
        for (int i = 0; i < names.size(); i++) {
            labels[i] = names.get(i) + " (" + cats.get(names.get(i)) + ")";
            checked[i] = saved == null || saved.isEmpty() || saved.contains(names.get(i));
        }
        AlertDialog d = new AlertDialog.Builder(this)
                .setTitle("Какие категории обновить?")
                .setMultiChoiceItems(labels, checked, (dlg, w, on) -> checked[w] = on)
                .setPositiveButton("Запустить", (dlg, w) -> {
                    Set<String> sel = new LinkedHashSet<>();
                    for (int i = 0; i < names.size(); i++) if (checked[i]) sel.add(names.get(i));
                    if (sel.isEmpty()) { toast("Не выбрано ни одной категории"); return; }
                    prefs().edit().putStringSet("run_cats", new HashSet<>(sel)).apply();
                    startRun(sel);
                })
                .setNeutralButton("Все / ничего", null)
                .setNegativeButton("Отмена", null)
                .show();
        d.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener(v -> {
            boolean all = true;
            for (boolean b : checked) all &= b;
            for (int i = 0; i < checked.length; i++) { checked[i] = !all; d.getListView().setItemChecked(i, !all); }
        });
    }

    void startRun(Set<String> cats) {
        final Parser parser;
        try { parser = new Parser(configText()); }
        catch (Exception e) { toast("Ошибка в настройках: " + e.getMessage()); return; }
        final List<Parser.Item> items = catalog().inCategories(cats);
        final Map<String, String> catOfSku = catalog().skuToCategory();
        if (items.isEmpty()) { toast("В выбранных категориях нет товаров"); return; }
        synchronized (logBuf) { logBuf.setLength(0); }
        log("Категории: " + String.join(", ", cats) + " · товаров: " + items.size());
        progDone = 0; progTotal = items.size(); progOk = 0;
        cancel = new AtomicBoolean(false);
        final AtomicBoolean myCancel = cancel;
        final Context app = getApplicationContext();
        final Parser.Report old = report;
        job = new Thread(() -> {
            try {
                Parser.Report rep = parser.run(items, Parser.HTTP, this::log, (d, t, ok) -> { progDone = d; progTotal = t; progOk = ok; }, myCancel);
                int kept = mergeOld(rep, old, items, catOfSku);
                if (kept > 0) log("  Из прошлого отчёта сохранено карточек других категорий: " + kept);
                try (OutputStream o = new FileOutputStream(reportXlsx())) { Parser.saveExcel(rep, o); }
                writeText(reportJson(), Parser.reportToJson(rep));
                report = rep;
                ui.post(() -> fillNames(app, rep));
                Uri u = exportToDownloads(app);
                log("  Excel сохранён: Загрузки/KaspiLEGO/" + prefs().getString("last_name", ""));
                if (u == null) log("  [!] Не удалось сохранить в «Загрузки» — кнопка «Отправить» всё равно работает.");
            } catch (InterruptedException e) {
                log("Остановлено.");
            } catch (Throwable e) {
                log("[!] Ошибка: " + e);
            }
        }, "kaspi-parser");
        job.start();
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        startUiTicker();
    }

    /** Переносит из прошлого отчёта карточки, которые сейчас не обновлялись (другие категории). */
    static int mergeOld(Parser.Report rep, Parser.Report old, List<Parser.Item> items, Map<String, String> catOfSku) {
        if (old == null || !old.ourOrder.equals(rep.ourOrder)) return 0;
        Set<String> run = new HashSet<>();
        for (Parser.Item it : items) run.add(it.sku);
        Set<String> keep = new HashSet<>();
        for (Map<String, Object> s : old.summaries) {
            String sku = str(s.get("Код Kaspi"));
            if (run.contains(sku) || !catOfSku.containsKey(sku)) continue;
            s.put("Категория", catOfSku.get(sku));
            if (s.get("_upd") == null) s.put("_upd", old.created.getTime());
            rep.summaries.add(s);
            keep.add(sku);
        }
        for (Map<String, Object> r : old.sellerRows) if (keep.contains(str(r.get("Код Kaspi")))) rep.sellerRows.add(r);
        for (String[] e : old.errors) if (!run.contains(e[0]) && catOfSku.containsKey(e[0])) rep.errors.add(e);
        if (!keep.isEmpty()) Parser.sortSummaries(rep.summaries);
        return keep.size();
    }

    /** Товарам без названия подставляем название из карточки Kaspi. */
    static void fillNames(Context c, Parser.Report rep) {
        if (catalog == null) return;
        boolean changed = false;
        for (Map<String, Object> s : rep.summaries) {
            Parser.Item it = catalog.find(str(s.get("Код Kaspi")));
            String m = str(s.get("Model"));
            if (it != null && it.model.isEmpty() && !m.isEmpty()) { it.model = m; changed = true; }
        }
        if (changed) saveCatalog(c);
    }

    final android.os.Handler ui = new android.os.Handler(android.os.Looper.getMainLooper());

    void startUiTicker() {
        ui.removeCallbacksAndMessages(null);
        ui.post(new Runnable() {
            @Override public void run() {
                refreshAll();
                if (job != null && job.isAlive()) ui.postDelayed(this, 500);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }
        });
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    // ─── Excel: Загрузки, открыть, отправить ─────────────────────────────
    Uri exportToDownloads(Context ctx) {
        String name = "Kaspi_prices_" + new SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.ROOT).format(new Date()) + ".xlsx";
        try (InputStream in = new FileInputStream(reportXlsx())) {
            Uri u = saveToDownloads(ctx, name, readAll(in));
            if (u != null) prefs().edit().putString("last_uri", u.toString()).putString("last_name", name).apply();
            return u;
        } catch (Exception e) {
            log("[!] Загрузки: " + e.getMessage());
            return null;
        }
    }

    static Uri saveToDownloads(Context ctx, String name, byte[] data) throws java.io.IOException {
        {
            ContentResolver cr = ctx.getContentResolver();
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            cv.put(MediaStore.MediaColumns.MIME_TYPE, XLSX);
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/KaspiLEGO");
            Uri u = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (u == null) return null;
            try (OutputStream o = cr.openOutputStream(u)) {
                if (o == null) return null;
                o.write(data);
            }
            return u;
        }
    }

    static final String XLSX = "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";

    Uri lastExcel() {
        String s = prefs().getString("last_uri", null);
        if (s == null) return null;
        Uri u = Uri.parse(s);
        try (InputStream in = getContentResolver().openInputStream(u)) { return in == null ? null : u; }
        catch (Exception e) {
            // файл удалили из «Загрузок» — сохраним заново
            return reportXlsx().exists() ? exportToDownloads(this) : null;
        }
    }

    void openExcel() {
        Uri u = lastExcel();
        if (u == null) { toast("Отчёта ещё нет — нажмите «Обновить цены»."); return; }
        Intent i = new Intent(Intent.ACTION_VIEW);
        i.setDataAndType(u, XLSX);
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try { startActivity(i); }
        catch (Exception e) { toast("Нет приложения для Excel. Установите Excel, Google Таблицы или WPS Office."); }
    }

    void shareExcel() {
        Uri u = lastExcel();
        if (u == null) { toast("Отчёта ещё нет — нажмите «Обновить цены»."); return; }
        Intent i = new Intent(Intent.ACTION_SEND);
        i.setType(XLSX);
        i.putExtra(Intent.EXTRA_STREAM, u);
        i.putExtra(Intent.EXTRA_SUBJECT, "Kaspi — цены " + new SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.ROOT).format(report != null ? report.created : new Date()));
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        startActivity(Intent.createChooser(i, "Отправить отчёт"));
    }

    // ─── Карточка: все продавцы ──────────────────────────────────────────
    void showCard(Map<String, Object> s) {
        String sku = str(s.get("Код Kaspi"));
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(14), dp(8), dp(14), dp(8));

        Object rec = s.get("Рекомендуемая цена");
        TextView head = new TextView(this);
        StringBuilder h = new StringBuilder();
        h.append("Категория: ").append(catOf(s));
        if (s.get("_upd") instanceof Number)
            h.append(" · обновлено ").append(new SimpleDateFormat("dd.MM HH:mm", Locale.ROOT).format(new Date(((Number) s.get("_upd")).longValue())));
        h.append('\n');
        h.append("Код Kaspi: ").append(sku).append("   1С: ").append(str(s.get("Код 1С"))).append('\n');
        h.append("Лучший из наших: ").append(str(s.get("Лучший из наших")))
         .append(", наш бонус ").append(pct(s.get("Наш бонус, %"))).append('\n');
        h.append("Мин. конкурент с бонусами: ").append(money(s.get("Мин. конкурент с бонусами")))
         .append(" — ").append(str(s.get("Конкурент (мин. с бонусами)")))
         .append(" (без бонусов ").append(money(s.get("Его цена без бонусов"))).append(", бонус ").append(pct(s.get("Его бонус, %"))).append(")\n");
        h.append("Рекомендуемая цена: ").append(money(rec)).append(" (с бонусами ").append(money(s.get("Рек. цена с бонусами")))
         .append(", к нашей ").append(delta(s.get("Рек. к нашей цене, ₸"))).append(" ₸)");
        if (!"".equals(str(s.get("Бонус выше нашего у")))) h.append("\nБонус выше нашего: ").append(str(s.get("Бонус выше нашего у")));
        if (!"".equals(str(s.get("Комментарий")))) h.append("\n").append(str(s.get("Комментарий")));
        head.setText(h);
        head.setTextSize(13);
        head.setTextColor(0xFF222222);
        box.addView(head);

        LinearLayout table = new LinearLayout(this);
        table.setOrientation(LinearLayout.VERTICAL);
        table.setPadding(0, dp(10), 0, 0);
        table.addView(sellerLine(new String[]{"#", "Продавец", "Цена", "Бонус", "С бонус.", "# с б."}, true, false, false));
        for (Map<String, Object> r : report.sellerRows) {
            if (!sku.equals(str(r.get("Код Kaspi")))) continue;
            boolean ours = !"".equals(str(r.get("Наш продавец")));
            Integer rank = asInt(r.get("Место")), rankEff = asInt(r.get("Место с бонусами"));
            table.addView(sellerLine(new String[]{
                    str(rank), str(r.get("Продавец")), money(r.get("Цена")),
                    r.get("Бонус, %") == null ? "—" : pct(r.get("Бонус, %")),
                    money(r.get("Цена с бонусами")), rankEff == null ? "" : String.valueOf(rankEff)},
                    false, ours, rankEff != null && rank != null && rankEff < rank));
        }
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.addView(table);
        box.addView(hs);
        ScrollView sv = new ScrollView(this);
        sv.addView(box);

        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(str(s.get("Model")))
                .setView(sv)
                .setPositiveButton("Закрыть", null)
                .setNeutralButton("Открыть на Kaspi", (d, w) -> {
                    try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://kaspi.kz/shop/p/-" + sku + "/"))); }
                    catch (Exception e) { toast("Не удалось открыть ссылку"); }
                });
        if (rec != null) b.setNegativeButton("Копировать рек. цену", (d, w) -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            cm.setPrimaryClip(ClipData.newPlainText("Рекомендуемая цена", str(rec)));
            toast("Скопировано: " + str(rec));
        });
        b.show();
    }

    LinearLayout sellerLine(String[] cells, boolean header, boolean ours, boolean overtook) {
        int[] w = {30, 150, 72, 52, 72, 40};
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setPadding(0, dp(3), 0, dp(3));
        if (header) l.setBackgroundColor(0xFF1F4E79);
        else if (ours) l.setBackgroundColor(0xFFDDEBF7);
        for (int i = 0; i < cells.length; i++) {
            TextView t = new TextView(this);
            t.setText(cells[i]);
            t.setTextSize(12);
            t.setSingleLine(true);
            t.setPadding(dp(3), 0, dp(3), 0);
            t.setGravity(i >= 2 ? Gravity.END : Gravity.START);
            t.setTextColor(header ? Color.WHITE : 0xFF222222);
            if (header || ours) t.setTypeface(Typeface.DEFAULT_BOLD);
            if (i == 5 && overtook) { t.setTextColor(0xFFC00000); t.setTypeface(Typeface.DEFAULT_BOLD); }
            l.addView(t, new LinearLayout.LayoutParams(dp(w[i]), ViewGroup.LayoutParams.WRAP_CONTENT));
        }
        return l;
    }

    void showLog() {
        TextView t = new TextView(this);
        synchronized (logBuf) { t.setText(logBuf.toString()); }
        t.setTextSize(11);
        t.setTypeface(Typeface.MONOSPACE);
        t.setTextIsSelectable(true);
        t.setPadding(dp(12), dp(8), dp(12), dp(8));
        ScrollView sv = new ScrollView(this);
        sv.addView(t);
        new AlertDialog.Builder(this).setTitle("Журнал").setView(sv).setPositiveButton("Закрыть", null).show();
    }

    // ─── Настройки ───────────────────────────────────────────────────────
    void showSettings() {
        Map<String, Object> cfg;
        try { cfg = Json.obj(Json.parse(configText())); }
        catch (Exception e) { cfg = Json.obj(Json.parse(Parser.DEFAULT_CONFIG_JSON)); }
        final Map<String, Object> c = cfg;

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(8), dp(18), dp(8));
        final EditText under = field(box, "Отрыв от конкурента с бонусами, %", c.get("undercut_pct") == null ? "4" : Parser.cleanStr(c.get("undercut_pct")), true);
        final EditText workers = field(box, "Одновременных запросов (1–64)", c.get("max_workers") == null ? "16" : Parser.cleanStr(c.get("max_workers")), true);
        final EditText city = field(box, "Код города Kaspi (Алматы 750000000)", c.get("city_code") == null ? "750000000" : Parser.cleanStr(c.get("city_code")), true);

        final CheckBox showAll = new CheckBox(this);
        showAll.setText("Показывать карточки, где нет наших продавцов");
        showAll.setChecked(Boolean.TRUE.equals(c.get("show_without_ours")));
        showAll.setPadding(0, dp(10), 0, dp(6));
        box.addView(showAll);
        box.addView(button("Наши продавцы и API (JSON)…", v -> showJsonEditor()));
        ScrollView sv = new ScrollView(this);
        sv.addView(box);

        new AlertDialog.Builder(this)
                .setTitle("Настройки")
                .setView(sv)
                .setPositiveButton("Сохранить", (d, w) -> {
                    try {
                        c.put("undercut_pct", Double.parseDouble(under.getText().toString().replace(',', '.').trim()));
                        c.put("max_workers", Long.parseLong(workers.getText().toString().trim()));
                        c.put("city_code", city.getText().toString().trim());
                        c.put("show_without_ours", showAll.isChecked());
                        writeText(configFile(), Json.pretty(c));
                        toast("Сохранено. Применится при следующем обновлении.");
                    } catch (Exception e) { toast("Не сохранено: " + e.getMessage()); }
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    EditText field(LinearLayout box, String label, String value, boolean numeric) {
        TextView l = new TextView(this);
        l.setText(label);
        l.setPadding(0, dp(8), 0, 0);
        box.addView(l);
        EditText e = new EditText(this);
        e.setText(value);
        e.setSingleLine(true);
        if (numeric) e.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL);
        box.addView(e);
        return e;
    }

    void showJsonEditor() {
        final EditText e = new EditText(this);
        e.setText(configText());
        e.setTypeface(Typeface.MONOSPACE);
        e.setTextSize(12);
        e.setGravity(Gravity.TOP);
        e.setMinLines(12);
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        new AlertDialog.Builder(this)
                .setTitle("config.json")
                .setView(e)
                .setPositiveButton("Сохранить", (d, w) -> {
                    try {
                        String t = e.getText().toString();
                        new Parser(t); // проверка
                        writeText(configFile(), t);
                        toast("Сохранено");
                    } catch (Exception ex) { toast("Ошибка в JSON: " + ex.getMessage()); }
                })
                .setNeutralButton("По умолчанию", (d, w) -> {
                    //noinspection ResultOfMethodCallIgnored
                    configFile().delete();
                    toast("Настройки сброшены");
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    // ─── Экран «ТОП-4»: сравнение с конкурентами ────────────────────────
    String cmpGroup = null, cmpCat = ALL;

    List<Compare.Group> compareGroups() {
        try { return Compare.groups(new Parser(configText()).cfg); }
        catch (Exception e) { return Compare.groups(new Parser(null).cfg); }
    }

    void showCompare() {
        if (report == null) { toast("Сначала нажмите «Обновить цены» — сравнение строится по последнему отчёту."); return; }
        final List<Compare.Group> groups = compareGroups();
        if (groups.isEmpty()) { toast("Группы сравнения не заданы (compare_groups в настройках JSON)"); return; }

        final Dialog dlg = new Dialog(this, android.R.style.Theme_Material_Light_NoActionBar);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(10), dp(10), dp(10), dp(4));
        root.setBackgroundColor(Color.WHITE);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        final TextView title = new TextView(this);
        title.setTextSize(17);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(0xFF1F4E79);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(button("Excel", v -> compareExcel(groups)));
        top.addView(button("Закрыть", v -> dlg.dismiss()));
        root.addView(top);

        final TextView sub = new TextView(this);
        sub.setTextSize(12);
        sub.setTextColor(0xFF666666);
        root.addView(sub);

        LinearLayout fr = new LinearLayout(this);
        fr.setOrientation(LinearLayout.HORIZONTAL);
        final Spinner gSp = new Spinner(this), cSp = new Spinner(this);
        fr.addView(gSp, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        fr.addView(cSp, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(fr);
        final Spinner modeSp = new Spinner(this);
        ArrayAdapter<String> ma = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item,
                new String[]{"Все позиции", "Мы дороже конкурента", "Мы дешевле всех из группы"});
        ma.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        modeSp.setAdapter(ma);
        root.addView(modeSp);
        final EditText q = new EditText(this);
        q.setHint("Поиск: модель, код");
        q.setSingleLine(true);
        q.setTextSize(14);
        root.addView(q);

        List<String> gl = new ArrayList<>();
        for (Compare.Group g : groups) gl.add(g.name);
        ArrayAdapter<String> ga = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, gl);
        ga.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        gSp.setAdapter(ga);
        int gi = cmpGroup == null ? 0 : Math.max(0, gl.indexOf(cmpGroup));
        gSp.setSelection(gi);

        final List<Compare.Row> all = new ArrayList<>(), shownRows = new ArrayList<>();
        final List<String> cNames = new ArrayList<>();
        final Compare.Group[] cur = {groups.get(gi)};
        final BaseAdapter ad = new BaseAdapter() {
            @Override public int getCount() { return shownRows.size(); }
            @Override public Object getItem(int p) { return shownRows.get(p); }
            @Override public long getItemId(int p) { return p; }
            @Override public View getView(int pos, View convert, ViewGroup parent) {
                LinearLayout v;
                TextView t1, t2, t3;
                if (convert instanceof LinearLayout) {
                    v = (LinearLayout) convert;
                    t1 = (TextView) v.getChildAt(0); t2 = (TextView) v.getChildAt(1); t3 = (TextView) v.getChildAt(2);
                } else {
                    v = new LinearLayout(MainActivity.this);
                    v.setOrientation(LinearLayout.VERTICAL);
                    v.setPadding(dp(4), dp(8), dp(4), dp(8));
                    t1 = new TextView(MainActivity.this); t1.setTextSize(15); t1.setTypeface(Typeface.DEFAULT_BOLD); t1.setTextColor(0xFF111111);
                    t2 = new TextView(MainActivity.this); t2.setTextSize(12); t2.setTextColor(0xFF777777);
                    t3 = new TextView(MainActivity.this); t3.setTextSize(13);
                    v.addView(t1); v.addView(t2); v.addView(t3);
                }
                Compare.Row r = shownRows.get(pos);
                Compare.Group g = cur[0];
                t1.setText(str(r.summary.get("Model")));
                StringBuilder b2 = new StringBuilder(catOf(r.summary) + " · " + str(r.summary.get("Код Kaspi")) + "\n");
                for (String b : g.base) b2.append(b).append(' ').append(money(r.price.get(b))).append("   ");
                t2.setText(b2.toString().trim());
                android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder();
                for (String c : g.sellers) {
                    Integer cp = r.price.get(c);
                    if (cp == null) continue;
                    if (sb.length() > 0) sb.append('\n');
                    int st = sb.length();
                    sb.append(c).append(' ').append(money(cp));
                    boolean dearer = false;
                    for (String b : g.base) {
                        Integer d = Compare.delta(r, b, c);
                        if (d == null) continue;
                        sb.append(" · ").append(g.base.size() > 1 ? b + " " : "")
                          .append(d > 0 ? "дороже на " + money(d) : d < 0 ? "дешевле на " + money(-d) : "равно");
                        if (d > 0) dearer = true;
                    }
                    sb.setSpan(new android.text.style.ForegroundColorSpan(dearer ? 0xFFC00000 : 0xFF2E7D32), st, sb.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
                t3.setText(sb);
                v.setBackgroundColor(pos % 2 == 0 ? Color.WHITE : 0xFFF7F9FC);
                return v;
            }
        };
        ListView lv = new ListView(this);
        lv.setAdapter(ad);
        lv.setOnItemClickListener((p, v, pos, id) -> showCard(shownRows.get(pos).summary));
        root.addView(lv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        final Runnable filter = () -> {
            shownRows.clear();
            String qq = q.getText().toString().trim().toLowerCase(Locale.ROOT);
            int mode = modeSp.getSelectedItemPosition();
            int dearerCnt = 0;
            for (Compare.Row r : all) {
                boolean dearer = false, cheapest = true;
                for (String b : cur[0].base) for (String c : cur[0].sellers) {
                    Integer d = Compare.delta(r, b, c);
                    if (d != null && d > 0) dearer = true;
                    if (d != null && d >= 0) cheapest = false;
                }
                if (dearer) dearerCnt++;
                if (!ALL.equals(cmpCat) && !cmpCat.equals(catOf(r.summary))) continue;
                if (!qq.isEmpty() && !(str(r.summary.get("Model")) + " " + str(r.summary.get("Код Kaspi"))).toLowerCase(Locale.ROOT).contains(qq)) continue;
                if (mode == 1 && !dearer) continue;
                if (mode == 2 && !cheapest) continue;
                shownRows.add(r);
            }
            ad.notifyDataSetChanged();
            title.setText(cur[0].name + ": " + shownRows.size());
            sub.setText(String.join(", ", cur[0].base) + " против " + String.join(", ", cur[0].sellers)
                    + " · общих карточек " + all.size() + " · мы дороже в " + dearerCnt);
        };
        final Runnable load = () -> {
            all.clear();
            all.addAll(Compare.rows(report, cur[0]));
            TreeSet<String> cats = new TreeSet<>(String.CASE_INSENSITIVE_ORDER);
            for (Compare.Row r : all) cats.add(catOf(r.summary));
            cNames.clear();
            cNames.add(ALL);
            cNames.addAll(cats);
            if (!cNames.contains(cmpCat)) cmpCat = ALL;
            ArrayAdapter<String> ca = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, cNames);
            ca.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            cSp.setAdapter(ca);
            cSp.setSelection(cNames.indexOf(cmpCat));
            filter.run();
        };
        gSp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                cur[0] = groups.get(pos);
                cmpGroup = cur[0].name;
                load.run();
            }
            @Override public void onNothingSelected(AdapterView<?> p) { }
        });
        AdapterView.OnItemSelectedListener re = new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                if (p == cSp && pos < cNames.size()) cmpCat = cNames.get(pos);
                filter.run();
            }
            @Override public void onNothingSelected(AdapterView<?> p) { }
        };
        cSp.setOnItemSelectedListener(re);
        modeSp.setOnItemSelectedListener(re);
        q.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { filter.run(); }
            @Override public void afterTextChanged(Editable s) { }
        });
        load.run();
        dlg.setContentView(root);
        dlg.show();
    }

    /** Отдельный Excel: лист на каждую группу (ТОП-4, 2-е кабинеты ТОП-4). */
    void compareExcel(List<Compare.Group> groups) {
        try {
            XlsxWriter wb = new XlsxWriter();
            for (Compare.Group g : groups) Compare.addSheet(wb, report, g);
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            wb.save(bo);
            String name = "Kaspi_TOP4_" + new SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.ROOT).format(report.created) + ".xlsx";
            final Uri u = saveToDownloads(this, name, bo.toByteArray());
            if (u == null) { toast("Не удалось сохранить в «Загрузки»"); return; }
            new AlertDialog.Builder(this)
                    .setMessage("Отчёт ТОП-4 сохранён: Загрузки/KaspiLEGO/" + name)
                    .setPositiveButton("Отправить", (d, x) -> {
                        Intent i = new Intent(Intent.ACTION_SEND);
                        i.setType(XLSX);
                        i.putExtra(Intent.EXTRA_STREAM, u);
                        i.putExtra(Intent.EXTRA_SUBJECT, "Kaspi ТОП-4 — " + new SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.ROOT).format(report.created));
                        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        startActivity(Intent.createChooser(i, "Отправить отчёт ТОП-4"));
                    })
                    .setNeutralButton("Открыть", (d, x) -> {
                        Intent i = new Intent(Intent.ACTION_VIEW);
                        i.setDataAndType(u, XLSX);
                        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        try { startActivity(i); } catch (Exception e) { toast("Нет приложения для Excel"); }
                    })
                    .setNegativeButton("Закрыть", null)
                    .show();
        } catch (Exception e) {
            toast("Ошибка отчёта: " + e.getMessage());
        }
    }

    // ─── Экран «Товары» ──────────────────────────────────────────────────
    void showProducts() {
        final Dialog dlg = new Dialog(this, android.R.style.Theme_Material_Light_NoActionBar);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(10), dp(10), dp(10), dp(4));
        root.setBackgroundColor(Color.WHITE);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        final TextView title = new TextView(this);
        title.setTextSize(19);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(0xFF1F4E79);
        top.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(button("Закрыть", v -> dlg.dismiss()));
        root.addView(top);

        LinearLayout bt = new LinearLayout(this);
        bt.setOrientation(LinearLayout.HORIZONTAL);
        bt.addView(button("+ Добавить", v -> editItem(null)), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.2f));
        bt.addView(button("Категории", v -> manageCategories()), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.1f));
        bt.addView(button("Excel…", v -> excelMenu()), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.9f));
        root.addView(bt);

        final Spinner pCat = new Spinner(this);
        root.addView(pCat);
        final EditText pSearch = new EditText(this);
        pSearch.setHint("Поиск: название, код Kaspi, 1С");
        pSearch.setSingleLine(true);
        pSearch.setTextSize(14);
        root.addView(pSearch);

        final List<Parser.Item> pShown = new ArrayList<>();
        final List<String> pNames = new ArrayList<>();
        final BaseAdapter pAdapter = new BaseAdapter() {
            @Override public int getCount() { return pShown.size(); }
            @Override public Object getItem(int p) { return pShown.get(p); }
            @Override public long getItemId(int p) { return p; }
            @Override public View getView(int pos, View convert, ViewGroup parent) {
                LinearLayout v;
                TextView t1, t2;
                if (convert instanceof LinearLayout) {
                    v = (LinearLayout) convert;
                    t1 = (TextView) v.getChildAt(0); t2 = (TextView) v.getChildAt(1);
                } else {
                    v = new LinearLayout(MainActivity.this);
                    v.setOrientation(LinearLayout.VERTICAL);
                    v.setPadding(dp(4), dp(8), dp(4), dp(8));
                    t1 = new TextView(MainActivity.this); t1.setTextSize(15); t1.setTextColor(0xFF111111);
                    t2 = new TextView(MainActivity.this); t2.setTextSize(12); t2.setTextColor(0xFF777777);
                    v.addView(t1); v.addView(t2);
                }
                Parser.Item it = pShown.get(pos);
                t1.setText(it.model.isEmpty() ? "(название придёт с Kaspi)" : it.model);
                t2.setText(Catalog.cat(it) + " · Kaspi " + it.sku + (it.code1c.isEmpty() ? "" : " · 1С " + it.code1c)
                        + (it.brand.isEmpty() ? "" : " · " + it.brand));
                v.setBackgroundColor(pos % 2 == 0 ? Color.WHITE : 0xFFF7F9FC);
                return v;
            }
        };
        ListView pList = new ListView(this);
        pList.setAdapter(pAdapter);
        pList.setOnItemClickListener((p, v, pos, id) -> editItem(pShown.get(pos)));
        root.addView(pList, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        final Runnable filterList = () -> {
            pShown.clear();
            String q = pSearch.getText().toString().trim().toLowerCase(Locale.ROOT);
            for (Parser.Item it : catalog().items) {
                if (!ALL.equals(productsCat) && !productsCat.equals(Catalog.cat(it))) continue;
                if (!q.isEmpty() && !(it.model + " " + it.sku + " " + it.code1c + " " + it.brand).toLowerCase(Locale.ROOT).contains(q)) continue;
                pShown.add(it);
            }
            pAdapter.notifyDataSetChanged();
            title.setText("Товары: " + pShown.size() + (pShown.size() != catalog().items.size() ? " из " + catalog().items.size() : ""));
        };
        productsRefresh = () -> {
            Map<String, Integer> cats = catalog().categories();
            if (!ALL.equals(productsCat) && !cats.containsKey(productsCat)) productsCat = ALL;
            pNames.clear();
            pNames.add(ALL);
            pNames.addAll(cats.keySet());
            List<String> labels = new ArrayList<>();
            labels.add(ALL + " (" + catalog().items.size() + ")");
            for (Map.Entry<String, Integer> e : cats.entrySet()) labels.add(e.getKey() + " (" + e.getValue() + ")");
            ArrayAdapter<String> a = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, labels);
            a.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
            pCat.setAdapter(a);
            pCat.setSelection(Math.max(0, pNames.indexOf(productsCat)));
            filterList.run();
        };
        pCat.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                if (pos < pNames.size()) productsCat = pNames.get(pos);
                filterList.run();
            }
            @Override public void onNothingSelected(AdapterView<?> p) { }
        });
        pSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { filterList.run(); }
            @Override public void afterTextChanged(Editable s) { }
        });
        productsRefresh.run();
        dlg.setContentView(root);
        dlg.setOnDismissListener(d -> { productsRefresh = null; refreshAll(); });
        dlg.show();
    }

    void productsChanged() {
        saveCatalog(this);
        pruneReport();
        if (productsRefresh != null) productsRefresh.run();
        refreshAll();
    }

    /** Убирает из отчёта товары, которых больше нет в списке, и обновляет их категории. */
    void pruneReport() {
        if (report == null || (job != null && job.isAlive())) return;
        Map<String, String> cats = catalog().skuToCategory();
        Set<String> keep = new HashSet<>();
        report.summaries.removeIf(s -> {
            String sku = str(s.get("Код Kaspi"));
            if (!cats.containsKey(sku)) return true;
            s.put("Категория", cats.get(sku));
            keep.add(sku);
            return false;
        });
        report.sellerRows.removeIf(r -> !keep.contains(str(r.get("Код Kaspi"))));
        report.errors.removeIf(e -> !cats.containsKey(e[0]));
        Parser.sortSummaries(report.summaries);
        try { writeText(reportJson(), Parser.reportToJson(report)); } catch (Exception ignored) { }
    }

    String defaultCat() { return ALL.equals(productsCat) ? "" : productsCat; }

    /** Поле категории с подсказками из существующих категорий. */
    AutoCompleteTextView catField(LinearLayout box, String label, String value) {
        TextView l = new TextView(this);
        l.setText(label);
        l.setPadding(0, dp(8), 0, 0);
        box.addView(l);
        final AutoCompleteTextView e = new AutoCompleteTextView(this);
        e.setSingleLine(true);
        e.setText(value);
        e.setHint("например: LEGO, Смартфоны, Пылесосы");
        e.setThreshold(1);
        List<String> cats = new ArrayList<>(catalog().categories().keySet());
        e.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_dropdown_item_1line, cats));
        e.setOnClickListener(v -> { if (!cats.isEmpty()) e.showDropDown(); });
        e.setOnFocusChangeListener((v, f) -> { if (f && !cats.isEmpty()) e.post(e::showDropDown); });
        box.addView(e);
        return e;
    }

    /** Добавление (it == null) или правка товара. */
    void editItem(final Parser.Item it) {
        final boolean isNew = it == null;
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(8), dp(18), dp(8));
        final EditText skuF = field(box, isNew ? "Ссылки или коды Kaspi — по одной в строке, можно сразу несколько" : "Ссылка или код Kaspi",
                isNew ? "" : it.sku, false);
        if (isNew) {
            skuF.setSingleLine(false);
            skuF.setMinLines(3);
            skuF.setGravity(Gravity.TOP);
            skuF.setHint("https://kaspi.kz/shop/p/...-123456789/");
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            try {
                ClipData cd = cm.getPrimaryClip();
                String clip = cd != null && cd.getItemCount() > 0 && cd.getItemAt(0).getText() != null ? cd.getItemAt(0).getText().toString() : "";
                if (clip.contains("kaspi.kz") && !Parser.extractSku(clip).isEmpty()) skuF.setText(clip.trim());
            } catch (Exception ignored) { }
        }
        final EditText nameF = field(box, "Название (можно пусто — возьмём с Kaspi)", isNew ? "" : it.model, false);
        final EditText c1F = field(box, "Код 1С (необязательно)", isNew ? "" : it.code1c, false);
        final EditText brandF = field(box, "Бренд (необязательно)", isNew ? "" : it.brand, false);
        final AutoCompleteTextView catF = catField(box, "Категория", isNew ? defaultCat() : Catalog.cat(it));
        ScrollView sv = new ScrollView(this);
        sv.addView(box);

        AlertDialog.Builder b = new AlertDialog.Builder(this)
                .setTitle(isNew ? "Новый товар" : "Товар")
                .setView(sv)
                .setPositiveButton("Сохранить", null)
                .setNegativeButton("Отмена", null);
        if (!isNew) b.setNeutralButton("Удалить", (d, w) -> new AlertDialog.Builder(this)
                .setMessage("Удалить «" + (it.model.isEmpty() ? it.sku : it.model) + "» из списка?")
                .setPositiveButton("Удалить", (d2, w2) -> { catalog().items.remove(it); productsChanged(); toast("Удалено"); })
                .setNegativeButton("Отмена", null).show());
        final AlertDialog d = b.show();
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(v -> {
            String cat = Catalog.cleanCat(catF.getText().toString());
            String name = nameF.getText().toString().trim(), c1 = c1F.getText().toString().trim(), brand = brandF.getText().toString().trim();
            if (isNew) {
                List<String> skus = new ArrayList<>();
                int bad = 0;
                for (String line : skuF.getText().toString().split("[\\n\\r\\s,;]+")) {
                    if (line.trim().isEmpty()) continue;
                    String sku = Parser.extractSku(line);
                    if (sku.isEmpty()) bad++;
                    else if (!skus.contains(sku)) skus.add(sku);
                }
                if (skus.isEmpty()) { toast("Не найден код Kaspi. Вставьте ссылку на товар или его код (цифры)."); return; }
                List<Parser.Item> add = new ArrayList<>();
                for (String sku : skus) {
                    Parser.Item n = new Parser.Item();
                    n.sku = sku;
                    n.category = cat;
                    n.brand = brand;
                    if (skus.size() == 1) { n.model = name; n.code1c = c1; }
                    add.add(n);
                }
                int[] r = catalog().merge(add);
                productsCat = cat;
                productsChanged();
                toast("Добавлено: " + r[0] + (r[1] > 0 ? ", уже были в списке (обновлены): " + r[1] : "") + (bad > 0 ? ", не распознано строк: " + bad : ""));
            } else {
                String sku = Parser.extractSku(skuF.getText().toString());
                if (sku.isEmpty()) { toast("Не найден код Kaspi"); return; }
                Parser.Item other = catalog().find(sku);
                if (other != null && other != it) { toast("Товар с кодом " + sku + " уже есть: " + Catalog.cat(other)); return; }
                it.sku = sku; it.model = name; it.code1c = c1; it.brand = brand; it.category = cat;
                productsChanged();
            }
            d.dismiss();
        });
    }

    void manageCategories() {
        final Map<String, Integer> cats = catalog().categories();
        if (cats.isEmpty()) { toast("Категорий пока нет — добавьте товар"); return; }
        final List<String> names = new ArrayList<>(cats.keySet());
        String[] labels = new String[names.size()];
        for (int i = 0; i < names.size(); i++) labels[i] = names.get(i) + " (" + cats.get(names.get(i)) + ")";
        new AlertDialog.Builder(this)
                .setTitle("Категории — нажмите, чтобы изменить")
                .setItems(labels, (d, w) -> {
                    final String name = names.get(w);
                    new AlertDialog.Builder(this)
                            .setTitle(name + " (" + cats.get(name) + ")")
                            .setItems(new String[]{"Переименовать / объединить", "Удалить категорию вместе с товарами"}, (d2, w2) -> {
                                if (w2 == 0) renameCategory(name);
                                else new AlertDialog.Builder(this)
                                        .setMessage("Удалить категорию «" + name + "» и все её товары (" + cats.get(name) + ")?")
                                        .setPositiveButton("Удалить", (d3, w3) -> {
                                            int n = catalog().removeCategory(name);
                                            productsChanged();
                                            toast("Удалено товаров: " + n);
                                        })
                                        .setNegativeButton("Отмена", null).show();
                            }).show();
                })
                .setNegativeButton("Закрыть", null)
                .show();
    }

    void renameCategory(String from) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(8), dp(18), dp(8));
        final AutoCompleteTextView f = catField(box, "Новое название (существующее — товары объединятся)", from);
        new AlertDialog.Builder(this)
                .setTitle("Категория «" + from + "»")
                .setView(box)
                .setPositiveButton("Сохранить", (d, w) -> {
                    String to = Catalog.cleanCat(f.getText().toString());
                    int n = catalog().renameCategory(from, to);
                    if (productsCat.equals(from)) productsCat = to;
                    productsChanged();
                    toast("Перенесено товаров: " + n);
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    void excelMenu() {
        new AlertDialog.Builder(this)
                .setTitle("Список товаров и Excel")
                .setItems(new String[]{"Выгрузить список в Excel", "Импорт из файла Excel (.xlsx)"}, (d, w) -> {
                    if (w == 0) exportCatalog();
                    else pickImport();
                })
                .setNegativeButton("Закрыть", null)
                .show();
    }

    void pickImport() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{XLSX, "application/octet-stream"});
        try { startActivityForResult(i, REQ_IMPORT); }
        catch (Exception e) { toast("Нет приложения для выбора файла"); }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_IMPORT || res != RESULT_OK || data == null || data.getData() == null) return;
        try (InputStream in = getContentResolver().openInputStream(data.getData())) {
            if (in == null) throw new java.io.IOException("файл не открылся");
            importItems(Parser.loadItems(in, m -> { }), "файл");
        } catch (Exception e) {
            toast("Не удалось прочитать файл: " + e.getMessage());
        }
    }

    void importItems(final List<Parser.Item> items, String source) {
        if (items.isEmpty()) { toast("В файле не найдено ни одного кода Kaspi (нужна колонка «Код Kaspi» или ссылки)."); return; }
        int withCat = 0;
        for (Parser.Item it : items) if (!it.category.isEmpty()) withCat++;
        final int wc = withCat;

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(8), dp(18), dp(8));
        TextView info = new TextView(this);
        info.setText("Найдено товаров: " + items.size()
                + (wc > 0 ? "\nКатегория указана в файле у " + wc + " — она и будет использована." : "")
                + "\nСейчас в приложении: " + catalog().items.size());
        box.addView(info);
        final AutoCompleteTextView catF = wc == items.size() ? null
                : catField(box, "Категория для товаров" + (wc > 0 ? " без категории в файле" : ""), defaultCat());
        RadioGroup mode = new RadioGroup(this);
        mode.setPadding(0, dp(10), 0, 0);
        final RadioButton all = new RadioButton(this);
        all.setText("Заменить весь список содержимым файла (старые позиции удаляются)");
        all.setId(View.generateViewId());
        final RadioButton cat1 = new RadioButton(this);
        cat1.setText("Заменить только категории, которые есть в файле");
        cat1.setId(View.generateViewId());
        final RadioButton add = new RadioButton(this);
        add.setText("Только добавить новые и обновить совпадающие");
        add.setId(View.generateViewId());
        mode.addView(all); mode.addView(cat1); mode.addView(add);
        mode.check(all.getId());
        box.addView(mode);
        new AlertDialog.Builder(this)
                .setTitle("Импорт: " + source)
                .setView(box)
                .setPositiveButton("Импортировать", (d, w) -> {
                    String cat = catF == null ? Catalog.NO_CAT : Catalog.cleanCat(catF.getText().toString());
                    for (Parser.Item it : items) if (it.category.isEmpty()) it.category = cat;
                    int before = catalog().items.size(), removed = 0;
                    if (all.isChecked()) { removed = before; catalog().items.clear(); }
                    else if (cat1.isChecked()) {
                        Set<String> cats = new HashSet<>();
                        for (Parser.Item it : items) cats.add(Catalog.cat(it));
                        for (String c : cats) removed += catalog().removeCategory(c);
                    }
                    catalog().merge(items);
                    productsCat = ALL;
                    productsChanged();
                    int now = catalog().items.size();
                    toast("Импорт выполнен. Было позиций: " + before + ", стало: " + now
                            + (add.isChecked() ? "" : " (старых удалено " + removed + ", из файла " + items.size() + ")"));
                })
                .setNegativeButton("Отмена", null)
                .show();
    }

    void exportCatalog() {
        try {
            XlsxWriter wb = new XlsxWriter();
            XlsxWriter.Sheet ws = wb.addSheet("Товары");
            XlsxWriter.Style head = new XlsxWriter.Style().border(1).bold(true).color("FFFFFF").fill("1F4E79").center(true);
            XlsxWriter.Style cell = new XlsxWriter.Style().border(1);
            String[] h = {"Категория", "Наименование", "Бренд", "Код 1С", "Код Kaspi", "Ссылка"};
            double[] w = {18, 50, 12, 15, 13, 45};
            for (int c = 0; c < h.length; c++) { ws.set(1, c + 1, h[c], head); ws.width(c + 1, w[c]); }
            int r = 2;
            for (Parser.Item it : catalog().items) {
                Object[] v = {Catalog.cat(it), it.model, it.brand, it.code1c, it.sku, "https://kaspi.kz/shop/p/-" + it.sku + "/"};
                for (int c = 0; c < v.length; c++) ws.set(r, c + 1, v[c], cell);
                r++;
            }
            ws.freeze("A2");
            if (r > 2) ws.autoFilter("A1:F" + (r - 1));
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            wb.save(bo);
            String name = "Kaspi_tovary_" + new SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.ROOT).format(new Date()) + ".xlsx";
            Uri u = saveToDownloads(this, name, bo.toByteArray());
            if (u == null) { toast("Не удалось сохранить в «Загрузки»"); return; }
            new AlertDialog.Builder(this)
                    .setMessage("Список сохранён: Загрузки/KaspiLEGO/" + name + "\nЕго можно править в Excel и загрузить обратно через «Импорт».")
                    .setPositiveButton("Отправить", (d, x) -> {
                        Intent i = new Intent(Intent.ACTION_SEND);
                        i.setType(XLSX);
                        i.putExtra(Intent.EXTRA_STREAM, u);
                        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                        startActivity(Intent.createChooser(i, "Отправить список"));
                    })
                    .setNegativeButton("Закрыть", null)
                    .show();
        } catch (Exception e) {
            toast("Ошибка выгрузки: " + e.getMessage());
        }
    }

    // ─── Список карточек ─────────────────────────────────────────────────
    class CardAdapter extends BaseAdapter {
        @Override public int getCount() { return shown.size(); }
        @Override public Object getItem(int p) { return shown.get(p); }
        @Override public long getItemId(int p) { return p; }

        @Override
        public View getView(int pos, View convert, ViewGroup parent) {
            LinearLayout v;
            TextView t1, t2, t3, t4;
            if (convert instanceof LinearLayout) {
                v = (LinearLayout) convert;
                t1 = (TextView) v.getChildAt(0); t2 = (TextView) v.getChildAt(1);
                t3 = (TextView) v.getChildAt(2); t4 = (TextView) v.getChildAt(3);
            } else {
                v = new LinearLayout(MainActivity.this);
                v.setOrientation(LinearLayout.VERTICAL);
                v.setPadding(dp(4), dp(8), dp(4), dp(8));
                t1 = new TextView(MainActivity.this); t1.setTextSize(15); t1.setTypeface(Typeface.DEFAULT_BOLD); t1.setTextColor(0xFF111111);
                t2 = new TextView(MainActivity.this); t2.setTextSize(12); t2.setTextColor(0xFF777777);
                t3 = new TextView(MainActivity.this); t3.setTextSize(13);
                t4 = new TextView(MainActivity.this); t4.setTextSize(13);
                v.addView(t1); v.addView(t2); v.addView(t3); v.addView(t4);
            }
            Map<String, Object> s = shown.get(pos);
            t1.setText(str(s.get("Model")));
            t2.setText(catOf(s) + " · " + str(s.get("Код Kaspi")) + " · " + str(s.get("Серия / категория")) + " · продавцов " + str(s.get("Продавцов")));

            android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder();
            for (String k : report.ourOrder) {
                if (s.get(k + "|Цена") == null) continue;
                if (sb.length() > 0) sb.append("   ");
                int st = sb.length();
                sb.append(k).append(' ').append(money(s.get(k + "|Цена"))).append(" (").append(str(s.get(k + "|Место"))).append(')');
                Integer rank = asInt(s.get(k + "|rank"));
                Double dc = dbl(s.get(k + "|Δ к конкуренту"));
                int bg = rank != null && rank == 1 ? 0xFFC6EFCE : (dc != null && dc > 0 ? 0xFFFFC7CE : 0xFFFFEB9C);
                sb.setSpan(new android.text.style.BackgroundColorSpan(bg), st, sb.length(), android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
            t3.setText(sb);

            Double d = dbl(s.get("Рек. к нашей цене, ₸"));
            StringBuilder r = new StringBuilder();
            r.append("Конкурент с бонусами ").append(money(s.get("Мин. конкурент с бонусами")));
            String who = str(s.get("Конкурент (мин. с бонусами)"));
            if (!who.isEmpty()) r.append(" (").append(who.length() > 22 ? who.substring(0, 22) + "…" : who).append(')');
            r.append("\nРек. цена ").append(money(s.get("Рекомендуемая цена")));
            if (d != null) r.append("  ").append(d < 0 ? "снизить на " : d > 0 ? "можно поднять на " : "без изменений").append(d != 0 ? money(Math.abs(d)) + " ₸" : "");
            String hb = str(s.get("Бонус выше нашего у"));
            if (!hb.isEmpty()) r.append("\n⚠ Бонус выше нашего: ").append(hb);
            t4.setText(r);
            t4.setTextColor(!hb.isEmpty() ? 0xFFC00000 : (d != null && d < 0 ? 0xFFB03A00 : (d != null && d > 0 ? 0xFF2E7D32 : 0xFF333333)));
            GradientDrawable line = new GradientDrawable();
            line.setColor(pos % 2 == 0 ? Color.WHITE : 0xFFF7F9FC);
            v.setBackground(line);
            return v;
        }
    }

    // ─── Форматирование ──────────────────────────────────────────────────
    static String str(Object o) {
        if (o == null) return "";
        if (o instanceof Double) return Parser.fmtG((Double) o);
        return String.valueOf(o);
    }

    static Double dbl(Object o) { return o instanceof Number ? ((Number) o).doubleValue() : null; }

    static Integer asInt(Object o) { return o instanceof Number ? ((Number) o).intValue() : null; }

    static String money(Object o) {
        Double d = dbl(o);
        if (d == null) return "—";
        return String.format(Locale.ROOT, "%,d", Math.round(d)).replace(',', ' ');
    }

    static String delta(Object o) {
        Double d = dbl(o);
        if (d == null) return "—";
        return (d > 0 ? "+" : d < 0 ? "−" : "") + money(Math.abs(d));
    }

    static String pct(Object o) {
        Double d = dbl(o);
        return d == null ? "0 %" : Parser.fmtG(d) + " %";
    }

    void toast(String s) { runOnUiThread(() -> Toast.makeText(this, s, Toast.LENGTH_LONG).show()); }
}
