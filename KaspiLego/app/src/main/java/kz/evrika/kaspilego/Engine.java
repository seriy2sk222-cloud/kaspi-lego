package kz.evrika.kaspilego;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;

import kz.evrika.kaspilego.core.Alerts;
import kz.evrika.kaspilego.core.Catalog;
import kz.evrika.kaspilego.core.Compare;
import kz.evrika.kaspilego.core.Json;
import kz.evrika.kaspilego.core.Parser;
import kz.evrika.kaspilego.core.Schedule;

/** Всё, что должно работать без открытого экрана: опрос, расписание, сравнение цен, уведомления. */
final class Engine {
    private Engine() { }

    static final String EXTRA_CHANGES = "changes";
    static final String CH_RUN = "run", CH_CHANGES = "changes", CH_ERRORS = "errors";
    static final int N_RUN = 1, N_CHANGES = 2, N_ERROR = 3;
    static final int MAX_TRIES = 3;
    static final long RETRY_MS = 10 * 60_000L, MISSED_MS = 3 * 3600_000L;

    static volatile boolean running;
    static volatile AtomicBoolean cancel = new AtomicBoolean(false);
    static final Handler UI = new Handler(Looper.getMainLooper());
    private static final Object REPORT_LOCK = new Object();

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("kaspi_lego", Context.MODE_PRIVATE); }
    static File file(Context c, String n) { return new File(c.getFilesDir(), n); }

    static void log(String msg) {
        StringBuilder b = MainActivity.logBuf;
        synchronized (b) {
            if (b.length() > 200000) b.delete(0, 100000);
            b.append(new SimpleDateFormat("HH:mm:ss", Locale.ROOT).format(new Date())).append(' ').append(msg).append('\n');
        }
    }

    static String configText(Context c) {
        String s = MainActivity.readText(file(c, "config.json"));
        return s == null ? Parser.DEFAULT_CONFIG_JSON : s;
    }

    /** Список товаров (вызывать в главном потоке). При первом запуске переносится из справочника LEGO в категорию «LEGO». */
    static Catalog catalog(Context c) {
        if (MainActivity.catalog != null) return MainActivity.catalog;
        File f = MainActivity.catalogFile(c);
        if (f.exists()) {
            try { return MainActivity.catalog = Catalog.fromJson(MainActivity.readText(f)); }
            catch (Exception e) { Toast.makeText(c, "Список товаров повреждён: " + e.getMessage(), Toast.LENGTH_LONG).show(); }
        }
        Catalog r = new Catalog();
        File ref = file(c, "reference.xlsx");
        try (InputStream in = ref.exists() ? new FileInputStream(ref) : c.getAssets().open("reference.xlsx")) {
            for (Parser.Item it : Parser.loadItems(in, m -> { })) {
                if (it.category.isEmpty()) it.category = "LEGO";
                if (it.brand.isEmpty()) it.brand = "LEGO";
                r.items.add(it);
            }
        } catch (Exception e) { Toast.makeText(c, "Справочник не прочитан: " + e.getMessage(), Toast.LENGTH_LONG).show(); }
        MainActivity.catalog = r;
        MainActivity.saveCatalog(c);
        return r;
    }

    static void loadReport(Context c) {
        synchronized (REPORT_LOCK) {
            File f = file(c, "last_report.json");
            if (MainActivity.report != null || !f.exists()) return;
            try { MainActivity.report = Parser.reportFromJson(MainActivity.readText(f)); } catch (Exception ignored) { }
        }
    }

    // ─── Опрос ───────────────────────────────────────────────────────────
    static final class RunFailed extends Exception {
        final boolean retry;
        RunFailed(String m, boolean retry) { super(m); this.retry = retry; }
    }

    static void stop() {
        cancel.set(true);
        log("Остановка…");
    }

    /** Запускает опрос в отдельном потоке (вызывать в главном потоке). cats == null — все категории. */
    static void start(Context ctx, Collection<String> cats, boolean scheduled, Runnable onDone) {
        final Context app = ctx.getApplicationContext();
        running = true;
        cancel = new AtomicBoolean(false);
        final AtomicBoolean my = cancel;
        synchronized (MainActivity.logBuf) { MainActivity.logBuf.setLength(0); }
        MainActivity.progDone = 0; MainActivity.progOk = 0; MainActivity.progTotal = 0;
        final Catalog cat = catalog(app);
        final List<Parser.Item> items = cat.inCategories(cats == null ? cat.categories().keySet() : cats);
        final Map<String, String> catOfSku = cat.skuToCategory();
        MainActivity.progTotal = items.size();
        log((scheduled ? "Запуск по расписанию · " : "") + "Категории: " + (cats == null ? "все" : String.join(", ", cats)) + " · товаров: " + items.size());
        new Thread(() -> {
            try {
                run(app, items, catOfSku, scheduled, my);
            } catch (InterruptedException e) {
                log("Остановлено.");
                if (scheduled) remember(app, "остановлено вручную");
            } catch (Throwable e) {
                String m = e instanceof RunFailed ? e.getMessage() : String.valueOf(e);
                log("[!] Ошибка: " + m);
                if (scheduled) try { failed(app, m, !(e instanceof RunFailed) || ((RunFailed) e).retry); } catch (Throwable t) { log("[!] " + t); }
            } finally {
                UI.post(() -> {
                    running = false;
                    if (MainActivity.uiHook != null) MainActivity.uiHook.run();
                    onDone.run();
                });
            }
        }, "kaspi-parser").start();
        if (MainActivity.uiHook != null) MainActivity.uiHook.run();
    }

    private static void run(Context app, List<Parser.Item> items, Map<String, String> catOfSku, boolean scheduled, AtomicBoolean my) throws Exception {
        if (items.isEmpty()) throw new RunFailed("в выбранных категориях нет товаров", false);
        Parser parser = new Parser(configText(app));
        loadReport(app);
        String err = parser.probe(items, Parser.HTTP, my);
        if (my.get()) throw new InterruptedException();
        if (err != null) throw new RunFailed("Kaspi не отвечает (" + err + "). Проверьте интернет.", true);
        Parser.Report rep = parser.run(items, Parser.HTTP, Engine::log,
                (d, t, ok) -> { MainActivity.progDone = d; MainActivity.progTotal = t; MainActivity.progOk = ok; }, my);
        // пустой ответ по всему списку — это сбой, а не «все цены пропали»: прошлый отчёт не трогаем
        if (rep.withSellers == 0 && (!rep.errors.isEmpty() || items.size() >= 20))
            throw new RunFailed("Kaspi не отдал продавцов ни по одной карточке", true);

        Alerts.Settings st = Alerts.Settings.fromJson(prefs(app).getString("alerts", null));
        Alerts.Result res = null;
        try { res = compare(app, parser, rep, st, catOfSku); }
        catch (Exception e) { log("[!] Сравнение цен не выполнено: " + e); }

        synchronized (REPORT_LOCK) {
            int kept = MainActivity.mergeOld(rep, MainActivity.report, items, catOfSku);
            if (kept > 0) log("  Из прошлого отчёта сохранено карточек других категорий: " + kept);
            try (OutputStream o = new FileOutputStream(file(app, "LEGO_Kaspi_prices.xlsx"))) { Parser.saveExcel(rep, o); }
            MainActivity.writeText(file(app, "last_report.json"), Parser.reportToJson(rep));
            rep.hiddenSummaries.clear();
            rep.hiddenRows.clear();
            MainActivity.report = rep;
        }
        UI.post(() -> MainActivity.fillNames(app, rep));
        if (!scheduled || schedule(app).saveExcel) {
            Uri u = exportToDownloads(app);
            log(u != null ? "  Excel сохранён: Загрузки/KaspiLEGO/" + prefs(app).getString("last_name", "")
                    : "  [!] Не удалось сохранить в «Загрузки» — кнопка «Отправить» всё равно работает.");
        } else prefs(app).edit().remove("last_uri").remove("last_name").apply();   // «Открыть Excel» сохранит свежий файл сам

        int n = res == null ? 0 : res.events.size();
        if (scheduled) {
            prefs(app).edit().putInt("sched_try", 0).apply();
            remember(app, "готово, карточек " + (items.size() - rep.errors.size()) + ", изменений " + n);
            nm(app).cancel(N_ERROR);
        }
        if (res != null && st.notify && (scheduled || MainActivity.visible == null)) notifyChanges(app, res, st);
    }

    static SimpleDateFormat stamp() { return new SimpleDateFormat("dd.MM HH:mm", Locale.ROOT); }

    private static void remember(Context c, String what) {
        prefs(c).edit().putString("sched_last", stamp().format(new Date()) + " — " + what).apply();
    }

    private static void failed(Context c, String why, boolean retry) {
        int n = prefs(c).getInt("sched_try", 0) + 1;
        if (retry && n < MAX_TRIES) {
            prefs(c).edit().putInt("sched_try", n).apply();
            remember(c, "ошибка: " + why + " — повтор через 10 мин");
            UI.post(() -> arm(c, System.currentTimeMillis() + RETRY_MS));
            return;
        }
        prefs(c).edit().putInt("sched_try", 0).apply();
        remember(c, "ошибка: " + why);
        if (Alerts.Settings.fromJson(prefs(c).getString("alerts", null)).errors) notifyError(c, why);
    }

    static Uri exportToDownloads(Context c) {
        String name = "Kaspi_prices_" + new SimpleDateFormat("yyyy-MM-dd_HHmm", Locale.ROOT).format(new Date()) + ".xlsx";
        try (InputStream in = new FileInputStream(file(c, "LEGO_Kaspi_prices.xlsx"))) {
            Uri u = MainActivity.saveToDownloads(c, name, MainActivity.readAll(in));
            if (u != null) prefs(c).edit().putString("last_uri", u.toString()).putString("last_name", name).apply();
            return u;
        } catch (Exception e) {
            log("[!] Загрузки: " + e.getMessage());
            return null;
        }
    }

    // ─── Сравнение с прошлым запуском ────────────────────────────────────
    private static Alerts.Result compare(Context c, Parser p, Parser.Report rep, Alerts.Settings st, Map<String, String> catOfSku) throws Exception {
        List<Compare.Group> groups = Compare.groups(p.cfg);
        // другой город или состав продавцов — прошлые цены несравнимы, начинаем заново
        Map<String, Object> sigMap = new LinkedHashMap<>();
        for (String k : new String[]{"city_code", "our_sellers", "compare_groups"}) sigMap.put(k, p.cfg.get(k));
        String sig = Json.write(sigMap);

        Map<String, Object> old = new LinkedHashMap<>();
        String txt = MainActivity.readText(file(c, "watch_state.json"));
        if (txt != null) {
            Map<String, Object> m = Json.obj(Json.parse(txt));
            if (sig.equals(m.get("sig"))) old = Json.obj(m.get("cards"));
        } else if (MainActivity.report != null) {
            old = Alerts.evaluate(MainActivity.report, groups, st, old, catOfSku.keySet()).state;   // первый раз — от последнего отчёта
        }
        Alerts.Result r = Alerts.evaluate(rep, groups, st, old, catOfSku.keySet());
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("sig", sig);
        m.put("cards", r.state);
        MainActivity.writeText(file(c, "watch_state.json"), Json.write(m));
        if (r.baseline) log("Изменения цен: базовые цены сохранены, сравнение — со следующего запуска");
        else log("Изменения цен: " + r.events.size());
        for (Map.Entry<Alerts.Kind, Integer> e : Alerts.counts(r.events).entrySet()) log("  " + e.getKey().shortTitle + ": " + e.getValue());
        if (!r.events.isEmpty()) {
            synchronized (Engine.class) {
                List<Alerts.Event> all = new ArrayList<>(r.events);
                all.addAll(events(c));
                MainActivity.writeText(file(c, "changes.json"), Alerts.eventsToJson(all));
                prefs(c).edit().putInt("unseen", prefs(c).getInt("unseen", 0) + r.events.size()).apply();
            }
        }
        return r;
    }

    static synchronized List<Alerts.Event> events(Context c) {
        try { return Alerts.eventsFromJson(MainActivity.readText(file(c, "changes.json"))); }
        catch (Exception e) { return new ArrayList<>(); }
    }

    static synchronized void clearEvents(Context c) {
        //noinspection ResultOfMethodCallIgnored
        file(c, "changes.json").delete();
    }

    // ─── Уведомления ─────────────────────────────────────────────────────
    static NotificationManager nm(Context c) { return (NotificationManager) c.getSystemService(Context.NOTIFICATION_SERVICE); }

    static void channels(Context c) {
        nm(c).createNotificationChannel(new NotificationChannel(CH_RUN, "Идёт опрос Kaspi", NotificationManager.IMPORTANCE_LOW));
        nm(c).createNotificationChannel(new NotificationChannel(CH_CHANGES, "Изменения цен", NotificationManager.IMPORTANCE_HIGH));
        nm(c).createNotificationChannel(new NotificationChannel(CH_ERRORS, "Ошибки запуска по расписанию", NotificationManager.IMPORTANCE_DEFAULT));
    }

    static PendingIntent open(Context c, boolean changes) {
        Intent i = new Intent(c, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        i.putExtra(EXTRA_CHANGES, changes);
        return PendingIntent.getActivity(c, changes ? 1 : 0, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    private static void notifyChanges(Context c, Alerts.Result r, Alerts.Settings st) {
        if (r.events.isEmpty() && !st.always) return;
        String title;
        StringBuilder text = new StringBuilder(), big = new StringBuilder();
        if (r.events.isEmpty()) {
            title = "Kaspi: цены проверены, изменений нет";
        } else {
            title = "Kaspi: изменений цен — " + r.events.size();
            for (Map.Entry<Alerts.Kind, Integer> e : Alerts.counts(r.events).entrySet()) {
                if (text.length() > 0) { text.append(" · "); big.append('\n'); }
                text.append(e.getKey().shortTitle).append(": ").append(e.getValue());
                big.append(e.getKey().shortTitle).append(": ").append(e.getValue());
            }
            boolean many = st.scopes.size() > 1;
            for (Alerts.Event e : r.events.subList(0, Math.min(4, r.events.size())))
                big.append("\n\n").append(e.model.isEmpty() ? e.sku : e.model).append(many ? " [" + e.scope + "]" : "").append('\n').append(Alerts.line(e));
            if (r.events.size() > 4) big.append("\n\n…и ещё ").append(r.events.size() - 4);
        }
        if (st.always) for (Map.Entry<String, int[]> t : r.totals.entrySet()) {
            String l = t.getKey() + ": " + Alerts.totalsLine(t.getValue());
            if (text.length() == 0) text.append(l);
            if (big.length() > 0) big.append('\n');
            big.append(l);
        }
        Notification n = new Notification.Builder(c, CH_CHANGES)
                .setSmallIcon(R.drawable.ic_stat)
                .setColor(0xFFF14635)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(big))
                .setContentIntent(open(c, !r.events.isEmpty()))
                .setAutoCancel(true)
                .setShowWhen(true)
                .build();
        nm(c).notify(N_CHANGES, n);
    }

    static void notifyError(Context c, String why) {
        channels(c);
        nm(c).notify(N_ERROR, new Notification.Builder(c, CH_ERRORS)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Kaspi: цены по расписанию не обновлены")
                .setContentText(why)
                .setStyle(new Notification.BigTextStyle().bigText(why))
                .setContentIntent(open(c, false))
                .setAutoCancel(true)
                .build());
    }

    // ─── Расписание ──────────────────────────────────────────────────────
    static Schedule schedule(Context c) {
        try { return Schedule.fromJson(prefs(c).getString("schedule", null)); }
        catch (Exception e) { return new Schedule(); }
    }

    static PendingIntent alarmIntent(Context c) {
        Intent i = new Intent(c, AlarmReceiver.class).setAction(AlarmReceiver.ACTION_RUN);
        return PendingIntent.getBroadcast(c, 0, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
    }

    /** Ставит будильник на ближайший запуск; notLater > 0 — на более ранний из двух сроков (повтор, пропущенный запуск). */
    static void arm(Context c, long notLater) {
        AlarmManager am = (AlarmManager) c.getSystemService(Context.ALARM_SERVICE);
        PendingIntent pi = alarmIntent(c);
        Schedule s = schedule(c);
        Long next = s.next(System.currentTimeMillis());
        if (s.enabled && notLater > 0 && (next == null || notLater < next)) next = notLater;
        prefs(c).edit().putLong("next_at", next == null ? 0 : next).apply();
        if (next == null) { am.cancel(pi); return; }
        if (Build.VERSION.SDK_INT >= 31 && !am.canScheduleExactAlarms()) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi);
        else am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, next, pi);
    }

    /** После перезагрузки, обновления или принудительной остановки: восстановить будильник, недавний пропуск наверстать. */
    static void checkMissed(Context c) {
        if (running || !schedule(c).enabled) return;
        long at = prefs(c).getLong("next_at", 0), now = System.currentTimeMillis();
        if (at > now) arm(c, at);                                   // ждёт своего часа (в том числе повтор)
        else arm(c, at > 0 && now - at < MISSED_MS ? now + 60_000 : 0);
    }

    static void renameScheduled(Context c, String from, String to) {
        Schedule s = schedule(c);
        if (s.cats == null || !s.cats.remove(from)) return;
        if (!s.cats.contains(to)) s.cats.add(to);
        prefs(c).edit().putString("schedule", s.toJson()).apply();
    }

    static String scheduleLine(Context c) {
        Schedule s = schedule(c);
        if (!s.enabled) return "Автозапуск выключен";
        long at = prefs(c).getLong("next_at", 0);
        return at == 0 ? "Автозапуск: период расписания закончился" : "Следующий автозапуск: " + stamp().format(new Date(at));
    }
}
