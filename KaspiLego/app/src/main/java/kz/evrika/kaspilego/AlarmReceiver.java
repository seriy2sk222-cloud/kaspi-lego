package kz.evrika.kaspilego;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

import kz.evrika.kaspilego.core.Schedule;

/** Будильник расписания; также восстанавливает его после перезагрузки, обновления приложения и смены времени. */
public class AlarmReceiver extends BroadcastReceiver {
    static final String ACTION_RUN = "kz.evrika.kaspilego.RUN";

    @Override
    public void onReceive(Context c, Intent i) {
        String a = i == null ? null : i.getAction();
        if (!ACTION_RUN.equals(a)) {
            if (Intent.ACTION_TIME_CHANGED.equals(a) || Intent.ACTION_TIMEZONE_CHANGED.equals(a)) Engine.arm(c, 0);
            else Engine.checkMissed(c);
            return;
        }
        Schedule s = Engine.schedule(c);
        if (!s.enabled) return;
        Engine.arm(c, 0);                 // следующий запуск ставим сразу: он не зависит от исхода этого
        if (Engine.running) return;
        try { RunService.start(c, s.cats, true); }
        catch (Exception e) { Engine.notifyError(c, "Android не разрешил фоновый запуск. Откройте «Расписание» и снимите ограничение батареи."); }
    }
}
