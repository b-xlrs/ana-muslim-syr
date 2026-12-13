package com.syr.anamuslim;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/** Fired by the exact AlarmManager alarm at prayer time. Starts the adhan service. */
public class AdhanAlarmReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        Intent service = new Intent(context, AdhanService.class);
        service.putExtra(AdhanService.EXTRA_TITLE,
                context.getSharedPreferences(AdhanScheduler.PREFS, Context.MODE_PRIVATE)
                        .getString(AdhanScheduler.KEY_TITLE, "حان موعد الصلاة"));
        service.putExtra(AdhanService.EXTRA_URL,
                context.getSharedPreferences(AdhanScheduler.PREFS, Context.MODE_PRIVATE)
                        .getString(AdhanScheduler.KEY_URL, ""));
        if (Build.VERSION.SDK_INT >= 26) {
            context.startForegroundService(service);
        } else {
            context.startService(service);
        }
    }
}
