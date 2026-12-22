package kz.evrika.kaspilego;

import android.Manifest;
import android.annotation.SuppressLint;
import android.app.AlertDialog;
import android.app.DatePickerDialog;
import android.app.Dialog;
import android.app.TimePickerDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Build;
import android.os.PowerManager;
import android.provider.Settings;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Calendar;
import java.util.EnumMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import kz.evrika.kaspilego.core.Alerts;
import kz.evrika.kaspilego.core.Compare;
import kz.evrika.kaspilego.core.Parser;
import kz.evrika.kaspilego.core.Schedule;

/** Экраны «Расписание и уведомления» и «Изменения». */
final class AutoScreens {
    static final int[] EVERY = {15, 30, 60, 120, 180, 240, 360, 480, 720, 1440};

    final MainActivity a;
    AutoScreens(MainActivity a) { this.a = a; }

    // ─── Кирпичики ───────────────────────────────────────────────────────
    LinearLayout box() {
        LinearLayout l = new LinearLayout(a);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    LinearLayout row(View... v) {
        LinearLayout l = new LinearLayout(a);
        l.setGravity(Gravity.CENTER_VERTICAL);
        for (View x : v) l.addView(x, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return l;
    }

    TextView text(String s, int size, int color) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        return t;
    }

    void section(LinearLayout to, String s) {
        TextView t = text(s, 16, 0xFF1F4E79);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        t.setPadding(0, a.dp(16), 0, a.dp(4));
        to.addView(t);
    }

    CheckBox check(LinearLayout to, String s, boolean on) {
        CheckBox c = new CheckBox(a);
        c.setText(s);
        c.setChecked(on);
        c.setPadding(0, a.dp(4), 0, a.dp(4));
        to.addView(c);
        return c;
    }

    RadioButton radio(RadioGroup g, String s) {
        RadioButton r = new RadioButton(a);
        r.setText(s);
        r.setId(View.generateViewId());
        g.addView(r);
        return r;
    }

    Dialog screen(String title, LinearLayout root) {
        Dialog dlg = new Dialog(a, android.R.style.Theme_Material_Light_NoActionBar);
        root.setPadding(a.dp(12), a.dp(10), a.dp(12), a.dp(4));
        root.setBackgroundColor(Color.WHITE);
        LinearLayout top = new LinearLayout(a);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = text(title, 19, 0xFF1F4E79);
        t.setTypeface(Typeface.DEFAULT_BOLD);
        top.addView(t, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        top.addView(a.button("Закрыть", v -> dlg.dismiss()));
        root.addView(top);
        dlg.setContentView(root);
        return dlg;
    }

    // ─── Расписание и уведомления ────────────────────────────────────────
    void showSchedule() {
        final Schedule s = Engine.schedule(a);
        final Alerts.Settings al = Alerts.Settings.fromJson(Engine.prefs(a).getString("alerts", null));
        LinearLayout root = box();
        final Dialog dlg = screen("Расписание", root);
        LinearLayout b = box();
        ScrollView sv = new ScrollView(a);
        sv.addView(b);
        root.addView(sv, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        final CheckBox on = check(b, "Обновлять цены автоматически", s.enabled);
        on.setTextSize(16);
        b.addView(text("После сохранения приложение можно закрыть: запуски идут сами, в том числе после перезагрузки телефона. Нужен интернет.", 13, 0xFF666666));
        String last = Engine.prefs(a).getString("sched_last", "");
        if (!last.isEmpty()) b.addView(text("Последний автозапуск: " + last, 13, 0xFF444444));

        section(b, "Частота");
        RadioGroup mode = new RadioGroup(a);
        final RadioButton rEvery = radio(mode, "Через равные промежутки"), rTimes = radio(mode, "В указанное время");
        mode.check(s.byTimes ? rTimes.getId() : rEvery.getId());
        b.addView(mode);

        final LinearLayout everyBox = box(), timesBox = box();
        List<String> labels = new ArrayList<>();
        int sel = 3;
        for (int k = 0; k < EVERY.length; k++) { labels.add(Schedule.every(EVERY[k])); if (EVERY[k] == s.everyMin) sel = k; }
        final Spinner every = new Spinner(a);
        ArrayAdapter<String> ea = new ArrayAdapter<>(a, android.R.layout.simple_spinner_item, labels);
        ea.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        every.setAdapter(ea);
        every.setSelection(sel);
        everyBox.addView(every);
        final Button from = timeButton("С", s.from, v -> s.from = v), to = timeButton("До", s.to, v -> s.to = v);
        everyBox.addView(row(from, to));
        final TextView hint = text("Одинаковое время «С» и «До» — круглосуточно.", 12, 0xFF666666);
        everyBox.addView(hint);
        every.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                boolean daily = EVERY[pos] >= 1440;      // раз в сутки: нужно только время запуска
                to.setVisibility(daily ? View.GONE : View.VISIBLE);
                hint.setVisibility(daily ? View.GONE : View.VISIBLE);
            }
            @Override public void onNothingSelected(AdapterView<?> p) { }
        });
        List<String> ts = new ArrayList<>();
        for (int t : s.times) ts.add(Schedule.hm(t));
        final EditText times = a.field(timesBox, "Время запусков через запятую", String.join(", ", ts), false);
        times.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        b.addView(everyBox);
        b.addView(timesBox);
        final Runnable vis = () -> {
            everyBox.setVisibility(rEvery.isChecked() ? View.VISIBLE : View.GONE);
            timesBox.setVisibility(rTimes.isChecked() ? View.VISIBLE : View.GONE);
        };
        mode.setOnCheckedChangeListener((g, id) -> vis.run());
        vis.run();

        section(b, "Период");
        LinearLayout r1 = new LinearLayout(a), r2 = new LinearLayout(a);
        final CheckBox[] days = new CheckBox[7];
        for (int k = 0; k < 7; k++) {
            days[k] = new CheckBox(a);
            days[k].setText(Schedule.DAYS[k]);
            days[k].setChecked(s.days[k]);
            (k < 4 ? r1 : r2).addView(days[k], new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        r2.addView(new View(a), new LinearLayout.LayoutParams(0, 1, 1f));
        b.addView(r1);
        b.addView(r2);
        b.addView(row(dateButton("С даты", s.dateFrom, v -> s.dateFrom = v), dateButton("По дату", s.dateTo, v -> s.dateTo = v)));

        section(b, "Что обновлять");
        final Button cats = a.button("", null);
        cats.setText(catsLabel(s));
        cats.setOnClickListener(v -> pickCats(s, () -> cats.setText(catsLabel(s))));
        b.addView(cats);
        final CheckBox excel = check(b, "Сохранять Excel в «Загрузки» после каждого автозапуска", s.saveExcel);

        section(b, "Уведомления");
        final CheckBox notify = check(b, "Присылать уведомления об изменениях цен", al.notify);
        b.addView(text("О чём сообщать (сравнение с прошлым запуском):", 13, 0xFF444444));
        final Map<Alerts.Kind, CheckBox> kinds = new EnumMap<>(Alerts.Kind.class);
        for (Alerts.Kind k : Alerts.Kind.values()) kinds.put(k, check(b, k.title, al.kinds.contains(k)));
        final EditText pct = a.field(b, "Сообщать о снижении, росте и нашей цене при изменении от, %", Parser.fmtG(al.minPct), true);

        TextView who = text("С кем сравнивать:", 13, 0xFF444444);
        who.setPadding(0, a.dp(10), 0, 0);
        b.addView(who);
        final Map<String, CheckBox> scopes = new LinkedHashMap<>();
        scopes.put(Alerts.ALL, check(b, Alerts.ALL, al.scopes.contains(Alerts.ALL)));
        for (Compare.Group g : a.compareGroups())
            scopes.put(g.name, check(b, g.name + ": " + String.join(", ", g.base) + " против " + String.join(", ", g.sellers), al.scopes.contains(g.name)));
        RadioGroup basis = new RadioGroup(a);
        basis.setPadding(0, a.dp(8), 0, 0);
        final RadioButton plain = radio(basis, "Сравнивать цены без бонусов"), bonus = radio(basis, "Сравнивать цены с учётом бонусов");
        basis.check(al.withBonus ? bonus.getId() : plain.getId());
        b.addView(basis);
        final CheckBox always = check(b, "Присылать сводку после каждого запуска, даже если изменений нет", al.always);
        final CheckBox errors = check(b, "Сообщать, если автозапуск не удался", al.errors);
        b.addView(a.button("Звук и вид уведомлений…", v -> open(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                .putExtra(Settings.EXTRA_APP_PACKAGE, a.getPackageName()))));

        section(b, "Чтобы Android не мешал");
        b.addView(text("Снимите ограничение батареи. На Xiaomi, Huawei, Oppo, Vivo и Samsung дополнительно включите автозапуск приложения "
                + "или уберите его из «спящих». Не закрывайте приложение через «Остановить» в настройках: это отключает расписание до следующего открытия.", 13, 0xFF666666));
        b.addView(a.button(batteryFree() ? "Батарея: без ограничений ✓" : "Снять ограничение батареи", v -> askBattery()));

        root.addView(a.button("Сохранить", v -> {
            try {
                s.enabled = on.isChecked();
                s.byTimes = rTimes.isChecked();
                s.everyMin = EVERY[every.getSelectedItemPosition()];
                if (s.byTimes) s.times = Schedule.parseTimes(times.getText().toString());
                boolean any = false;
                for (int k = 0; k < 7; k++) any |= s.days[k] = days[k].isChecked();
                if (!any) throw new IllegalArgumentException("Отметьте хотя бы один день недели");
                if (!s.dateFrom.isEmpty() && !s.dateTo.isEmpty() && s.dateFrom.compareTo(s.dateTo) > 0)
                    throw new IllegalArgumentException("Дата «С» позже даты «По»");
                if (s.enabled && s.next(System.currentTimeMillis()) == null) throw new IllegalArgumentException("В этом периоде нет ни одного запуска");
                s.saveExcel = excel.isChecked();

                al.notify = notify.isChecked();
                al.kinds.clear();
                for (Map.Entry<Alerts.Kind, CheckBox> e : kinds.entrySet()) if (e.getValue().isChecked()) al.kinds.add(e.getKey());
                al.scopes.clear();
                for (Map.Entry<String, CheckBox> e : scopes.entrySet()) if (e.getValue().isChecked()) al.scopes.add(e.getKey());
                if (al.notify && al.scopes.isEmpty()) throw new IllegalArgumentException("Выберите, с кем сравнивать цены");
                String p = pct.getText().toString().replace(',', '.').trim();
                al.minPct = p.isEmpty() ? 0 : Double.parseDouble(p);
                al.withBonus = bonus.isChecked();
                al.always = always.isChecked();
                al.errors = errors.isChecked();
            } catch (NumberFormatException e) {
                a.toast("Порог в % должен быть числом");
                return;
            } catch (IllegalArgumentException e) {
                a.toast(e.getMessage());
                return;
            }
            Engine.prefs(a).edit().putString("schedule", s.toJson()).putString("alerts", al.toJson()).putInt("sched_try", 0).apply();
            Engine.arm(a, 0);
            a.refreshAll();
            dlg.dismiss();
            a.toast(s.enabled ? s.describe() + ". " + Engine.scheduleLine(a) : "Сохранено. Автозапуск выключен.");
            askPermissions(s.enabled, al.notify || al.errors);
        }));
        dlg.show();
    }

    interface IntSet { void set(int v); }
    interface StrSet { void set(String v); }

    Button timeButton(String label, int init, IntSet out) {
        final int[] cur = {init};
        final Button b = a.button(label + " " + Schedule.hm(init), null);
        b.setOnClickListener(v -> new TimePickerDialog(a, (p, h, m) -> {
            cur[0] = h * 60 + m;
            out.set(cur[0]);
            b.setText(label + " " + Schedule.hm(cur[0]));
        }, cur[0] / 60 % 24, cur[0] % 60, true).show());
        return b;
    }

    Button dateButton(String label, String init, StrSet out) {
        final String[] cur = {init};
        final Button b = a.button("", null);
        final Runnable show = () -> b.setText(label + ": " + (cur[0].isEmpty() ? "не задано" : Schedule.ru(cur[0])));
        show.run();
        b.setOnClickListener(v -> {
            Calendar c = Calendar.getInstance();
            if (!cur[0].isEmpty()) {
                String[] p = cur[0].split("-");
                c.set(Integer.parseInt(p[0]), Integer.parseInt(p[1]) - 1, Integer.parseInt(p[2]));
            }
            DatePickerDialog d = new DatePickerDialog(a, (p, y, m, day) -> {
                cur[0] = String.format(Locale.ROOT, "%04d-%02d-%02d", y, m + 1, day);
                out.set(cur[0]);
                show.run();
            }, c.get(Calendar.YEAR), c.get(Calendar.MONTH), c.get(Calendar.DAY_OF_MONTH));
            d.setButton(AlertDialog.BUTTON_NEUTRAL, "Не задано", (x, w) -> { cur[0] = ""; out.set(""); show.run(); });
            d.show();
        });
        return b;
    }

    String catsLabel(Schedule s) { return s.cats == null ? "Категории: все" : "Категории: " + String.join(", ", s.cats); }

    void pickCats(Schedule s, Runnable done) {
        final Map<String, Integer> m = a.catalog().categories();
        final List<String> names = new ArrayList<>(m.keySet());
        String[] labels = new String[names.size()];
        final boolean[] on = new boolean[names.size()];
        for (int i = 0; i < on.length; i++) {
            labels[i] = names.get(i) + " (" + m.get(names.get(i)) + ")";
            on[i] = s.cats == null || s.cats.contains(names.get(i));
        }
        new AlertDialog.Builder(a)
                .setTitle("Категории для автозапуска")
                .setMultiChoiceItems(labels, on, (d, w, c) -> on[w] = c)
                .setPositiveButton("Готово", (d, w) -> {
                    List<String> sel = new ArrayList<>();
                    for (int i = 0; i < on.length; i++) if (on[i]) sel.add(names.get(i));
                    if (sel.isEmpty()) { a.toast("Не выбрано ни одной категории"); return; }
                    s.cats = sel.size() == names.size() ? null : sel;      // все — значит и будущие тоже
                    done.run();
                })
                .setNeutralButton("Все категории", (d, w) -> { s.cats = null; done.run(); })
                .setNegativeButton("Отмена", null)
                .show();
    }

    // ─── Разрешения ──────────────────────────────────────────────────────
    boolean batteryFree() {
        return ((PowerManager) a.getSystemService(android.content.Context.POWER_SERVICE)).isIgnoringBatteryOptimizations(a.getPackageName());
    }

    void open(Intent i) {
        try { a.startActivity(i); } catch (Exception e) { a.toast("Откройте настройки телефона вручную"); }
    }

    @SuppressLint("BatteryLife")
    void askBattery() {
        open(batteryFree() ? new Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS)
                : new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + a.getPackageName())));
    }

    void askPermissions(boolean sched, boolean notify) {
        if (notify && Build.VERSION.SDK_INT >= 33 && a.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
            a.requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, 7);
        else if (notify && !Engine.nm(a).areNotificationsEnabled())
            a.toast("Уведомления приложения выключены в настройках телефона — включите их в «Звук и вид уведомлений»");
        if (sched && !batteryFree())
            new AlertDialog.Builder(a)
                    .setTitle("Работа в фоне")
                    .setMessage("Чтобы автозапуск срабатывал вовремя при закрытом приложении, разрешите работу без ограничений батареи.")
                    .setPositiveButton("Разрешить", (d, w) -> askBattery())
                    .setNegativeButton("Позже", null)
                    .show();
    }

    // ─── Журнал изменений ────────────────────────────────────────────────
    void showChanges() {
        final List<Alerts.Event> all = Engine.events(a), shown = new ArrayList<>();
        Engine.prefs(a).edit().putInt("unseen", 0).apply();
        Engine.nm(a).cancel(Engine.N_CHANGES);
        LinearLayout root = box();
        final Dialog dlg = screen("Изменения цен", root);

        final List<Alerts.Kind> kinds = new ArrayList<>(Alerts.counts(all).keySet());
        List<String> labels = new ArrayList<>();
        labels.add("Все изменения (" + all.size() + ")");
        for (Alerts.Kind k : kinds) labels.add(k.shortTitle + " (" + Alerts.counts(all).get(k) + ")");
        Spinner sp = new Spinner(a);
        ArrayAdapter<String> ad = new ArrayAdapter<>(a, android.R.layout.simple_spinner_item, labels);
        ad.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        sp.setAdapter(ad);
        root.addView(sp);

        final BaseAdapter la = new BaseAdapter() {
            @Override public int getCount() { return shown.size(); }
            @Override public Object getItem(int p) { return shown.get(p); }
            @Override public long getItemId(int p) { return p; }
            @Override public View getView(int p, View cv, ViewGroup parent) {
                LinearLayout v;
                if (cv instanceof LinearLayout) v = (LinearLayout) cv;
                else {
                    v = box();
                    v.setPadding(a.dp(4), a.dp(8), a.dp(4), a.dp(8));
                    TextView t = text("", 13, 0);
                    t.setTypeface(Typeface.DEFAULT_BOLD);
                    v.addView(t);
                    v.addView(text("", 15, 0xFF111111));
                    v.addView(text("", 13, 0xFF444444));
                }
                Alerts.Event e = shown.get(p);
                TextView t = (TextView) v.getChildAt(0);
                t.setText(e.kind.shortTitle + " · " + Engine.stamp().format(new java.util.Date(e.time))
                        + (Alerts.ALL.equals(e.scope) ? "" : " · " + e.scope));
                t.setTextColor(color(e.kind));
                ((TextView) v.getChildAt(1)).setText(e.model.isEmpty() ? e.sku : e.model);
                ((TextView) v.getChildAt(2)).setText(Alerts.line(e));
                return v;
            }
        };
        ListView list = new ListView(a);
        list.setAdapter(la);
        list.setOnItemClickListener((p, v, pos, id) -> card(shown.get(pos).sku));
        final TextView none = text("Изменений пока нет. Они появятся после второго обновления цен: приложение сравнивает каждый запуск с предыдущим.", 14, 0xFF666666);
        none.setPadding(a.dp(4), a.dp(20), a.dp(4), a.dp(20));
        none.setVisibility(all.isEmpty() ? View.VISIBLE : View.GONE);
        root.addView(none);
        root.addView(list, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        sp.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override public void onItemSelected(AdapterView<?> p, View v, int pos, long id) {
                shown.clear();
                for (Alerts.Event e : all) if (pos == 0 || e.kind == kinds.get(pos - 1)) shown.add(e);
                la.notifyDataSetChanged();
            }
            @Override public void onNothingSelected(AdapterView<?> p) { }
        });
        if (!all.isEmpty()) root.addView(a.button("Очистить журнал", v -> new AlertDialog.Builder(a)
                .setMessage("Удалить все записи об изменениях цен?")
                .setPositiveButton("Удалить", (d, w) -> { Engine.clearEvents(a); dlg.dismiss(); })
                .setNegativeButton("Отмена", null).show()));
        dlg.setOnDismissListener(d -> a.refreshAll());
        dlg.show();
    }

    static int color(Alerts.Kind k) {
        switch (k) {
            case ABOVE: case NO_OURS: case COMP_DOWN: case BONUS: return 0xFFC00000;
            case BELOW: case OURS_BACK: case COMP_UP: return 0xFF2E7D32;
            default: return 0xFF8A6D00;
        }
    }

    void card(String sku) {
        if (MainActivity.report != null)
            for (Map<String, Object> s : MainActivity.report.summaries)
                if (sku.equals(MainActivity.str(s.get("Код Kaspi")))) { a.showCard(s); return; }
        open(new Intent(Intent.ACTION_VIEW, Uri.parse("https://kaspi.kz/shop/p/-" + sku + "/")));
    }
}
