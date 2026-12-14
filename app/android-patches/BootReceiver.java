package com.syr.anamuslim;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/** After a device restart, clock/timezone change or app update, re-schedule the adhan alarms. */
public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        String action = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_TIME_CHANGED.equals(action)
                || Intent.ACTION_TIMEZONE_CHANGED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)) {
            AdhanScheduler.rescheduleStored(context);
            /* v1.4.0: re-arm the whole autonomous day (no-op if the website
               never synced settings) and restart the countdown notification
               if the user enabled it. */
            try { PrayerScheduler.scheduleDay(context); } catch (Exception ignored) { }
            try { CountdownService.startIfEnabled(context); } catch (Exception ignored) { }
        }
    }
}
