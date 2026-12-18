package kz.evrika.kaspilego;

import android.app.Activity;
import android.app.AlertDialog;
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
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import kz.evrika.kaspilego.core.Json;
import kz.evrika.kaspilego.core.Parser;

public class MainActivity extends Activity {

    static final int REQ_REFERENCE = 1;
    static final String[] FILTERS = {"Все карточки", "Снижать цену", "Можно поднять", "Бонус конкурента выше нашего",
            "Мы не на 1-м месте", "Мы на 1-м месте"};

    // состояние живёт в статике — переживает пересоздание экрана
    static Parser.Report report;
    static Thread job;
    static AtomicBoolean cancel;
    static final StringBuilder logBuf = new StringBuilder();
    static int progDone, progTotal, progOk;

    TextView status, logView, empty;
    ProgressBar progress;
    Button runBtn;
    ListView list;
    EditText search;
    Spinner filter;
    CardAdapter adapter;
    final List<Map<String, Object>> shown = new ArrayList<>();

    // ─── Файлы ───────────────────────────────────────────────────────────
    File configFile() { return new File(getFilesDir(), "config.json"); }
    File referenceFile() { return new File(getFilesDir(), "reference.xlsx"); }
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

    void writeText(File f, String s) throws java.io.IOException {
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
        title.setText("LEGO на Kaspi — цены и бонусы");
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
        row.addView(button("Excel", v -> openExcel()), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.8f));
        row.addView(button("Отправить", v -> shareExcel()), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(button("⚙", v -> showSettings()), new LinearLayout.LayoutParams(dp(52), ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(row);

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
        frow.addView(filter, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        search = new EditText(this);
        search.setHint("Поиск: модель, код");
        search.setSingleLine(true);
        search.setTextSize(14);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int a, int b, int c) { }
            @Override public void onTextChanged(CharSequence s, int a, int b, int c) { applyFilter(); }
            @Override public void afterTextChanged(Editable s) { }
        });
        frow.addView(search, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        root.addView(frow);

        empty = new TextView(this);
        empty.setText("Отчёта ещё нет. Нажмите «Обновить цены» — приложение опросит Kaspi по всем карточкам справочника (около 1–3 минут).");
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
        } else status.setText("Справочник: " + (referenceFile().exists() ? "загруженный вами" : "встроенный (462 карточки)"));
        empty.setVisibility(report == null ? View.VISIBLE : View.GONE);
        applyFilter();
    }

    void applyFilter() {
        if (adapter == null) return;
        shown.clear();
        if (report != null) {
            String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
            int f = filter.getSelectedItemPosition();
            for (Map<String, Object> s : report.summaries) {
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
        final Parser parser;
        try { parser = new Parser(configText()); }
        catch (Exception e) { toast("Ошибка в настройках: " + e.getMessage()); return; }
        synchronized (logBuf) { logBuf.setLength(0); }
        progDone = 0; progTotal = 0; progOk = 0;
        cancel = new AtomicBoolean(false);
        final AtomicBoolean myCancel = cancel;
        final Context app = getApplicationContext();
        job = new Thread(() -> {
            try {
                List<Parser.Item> items;
                try (InputStream in = openReference()) { items = Parser.loadItems(in, this::log); }
                if (items.isEmpty()) { log("[!] В справочнике нет товаров с кодом Kaspi."); return; }
                progTotal = items.size();
                Parser.Report rep = parser.run(items, Parser.HTTP, this::log, (d, t, ok) -> { progDone = d; progTotal = t; progOk = ok; }, myCancel);
                try (OutputStream o = new FileOutputStream(reportXlsx())) { Parser.saveExcel(rep, o); }
                writeText(reportJson(), Parser.reportToJson(rep));
                report = rep;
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
        try {
            String name = "LEGO_Kaspi_prices_" + new SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.ROOT).format(new Date()) + ".xlsx";
            ContentResolver cr = ctx.getContentResolver();
            ContentValues cv = new ContentValues();
            cv.put(MediaStore.MediaColumns.DISPLAY_NAME, name);
            cv.put(MediaStore.MediaColumns.MIME_TYPE, XLSX);
            cv.put(MediaStore.MediaColumns.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/KaspiLEGO");
            Uri u = cr.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
            if (u == null) return null;
            try (OutputStream o = cr.openOutputStream(u); InputStream in = new FileInputStream(reportXlsx())) {
                if (o == null) return null;
                o.write(readAll(in));
            }
            prefs().edit().putString("last_uri", u.toString()).putString("last_name", name).apply();
            return u;
        } catch (Exception e) {
            log("[!] Загрузки: " + e.getMessage());
            return null;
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
        i.putExtra(Intent.EXTRA_SUBJECT, "LEGO Kaspi — цены " + new SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.ROOT).format(report != null ? report.created : new Date()));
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

        TextView ref = new TextView(this);
        ref.setText("Справочник: " + (referenceFile().exists() ? "загруженный вами (" + referenceFile().length() / 1024 + " КБ)" : "встроенный «Справочник LEGO.xlsx»"));
        ref.setPadding(0, dp(12), 0, dp(4));
        box.addView(ref);
        box.addView(button("Загрузить справочник (.xlsx)", v -> pickReference()));
        if (referenceFile().exists()) box.addView(button("Вернуть встроенный справочник", v -> {
            //noinspection ResultOfMethodCallIgnored
            referenceFile().delete();
            toast("Будет использоваться встроенный справочник");
            refreshAll();
        }));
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

    void pickReference() {
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{XLSX, "application/octet-stream"});
        try { startActivityForResult(i, REQ_REFERENCE); }
        catch (Exception e) { toast("Нет приложения для выбора файла"); }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != REQ_REFERENCE || res != RESULT_OK || data == null || data.getData() == null) return;
        try (InputStream in = getContentResolver().openInputStream(data.getData())) {
            if (in == null) throw new java.io.IOException("файл не открылся");
            byte[] bytes = readAll(in);
            List<Parser.Item> items = Parser.loadItems(new java.io.ByteArrayInputStream(bytes), m -> { });
            if (items.isEmpty()) { toast("В файле не найдено ни одного кода Kaspi — справочник не заменён."); return; }
            try (OutputStream o = new FileOutputStream(referenceFile())) { o.write(bytes); }
            toast("Справочник загружен: " + items.size() + " карточек");
            refreshAll();
        } catch (Exception e) {
            toast("Не удалось прочитать файл: " + e.getMessage());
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
            t2.setText(str(s.get("Код Kaspi")) + " · " + str(s.get("Серия / категория")) + " · продавцов " + str(s.get("Продавцов")));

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
