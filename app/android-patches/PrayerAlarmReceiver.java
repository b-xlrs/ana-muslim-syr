package com.syr.anamuslim;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;

/**
 * Receives the autonomous daily schedule's alarms (PrayerScheduler):
 *
 * - ACTION_PRAYER_ADHAN: at prayer time, start AdhanService to play the
 *   adhan — unless the app is open and the website has loaded, in which
 *   case the website's own timer plays it and the native service stays
 *   quiet (no double adhan). See AnaMuslimMainActivity.isSiteHandlingAdhan().
 * - ACTION_LATE_REMINDER: prayer time + N minutes — post a plain
 *   "you are late for prayer" notification. Time-based only: the app
 *   cannot know whether the user actually prayed.
 * - ACTION_DAILY_RESCHEDULE: 00:30 every day — re-schedule the next day
 *   and restart the countdown service if it is enabled.
 *
 * The legacy single alarm still uses AdhanAlarmReceiver (request code
 * 1001); this receiver only handles the new scheduler's alarms
 * (request codes 1100+, 1200+, 1300).
 */
public class PrayerAlarmReceiver extends BroadcastReceiver {
    private static final String LATE_CHANNEL_ID = "late";
    private static final int LATE_NOTIF_BASE = 2100;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        String action = intent.getAction();
        if (PrayerScheduler.ACTION_PRAYER_ADHAN.equals(action)) {
            onPrayerAdhan(context, intent);
        } else if (PrayerScheduler.ACTION_LATE_REMINDER.equals(action)) {
            onLateReminder(context, intent);
        } else if (PrayerScheduler.ACTION_DAILY_RESCHEDULE.equals(action)) {
            try { PrayerScheduler.scheduleDay(context); } catch (Exception ignored) { }
            try { CountdownService.startIfEnabled(context); } catch (Exception ignored) { }
        }
    }

    private void onPrayerAdhan(Context context, Intent intent) {
        /* The website plays the adhan itself while the app is open — do
           not play it a second time from the service. */
        if (AnaMuslimMainActivity.isSiteHandlingAdhan()) return;
        Intent service = new Intent(context, AdhanService.class);
        service.putExtra(AdhanService.EXTRA_TITLE,
                intent.getStringExtra(PrayerScheduler.EXTRA_TITLE));
        service.putExtra(AdhanService.EXTRA_URL,
                intent.getStringExtra(PrayerScheduler.EXTRA_URL));
        if (Build.VERSION.SDK_INT >= 26) {
            context.startForegroundService(service);
        } else {
            context.startService(service);
        }
    }

    private void onLateReminder(Context context, Intent intent) {
        String name = intent.getStringExtra(PrayerScheduler.EXTRA_PRAYER_NAME);
        if (name == null) name = "الصلاة";
        int minutes = intent.getIntExtra(PrayerScheduler.EXTRA_MINUTES, 15);
        String key = intent.getStringExtra(PrayerScheduler.EXTRA_PRAYER_KEY);
        int index = 0;
        if (key != null) {
            for (int i = 0; i < PrayerScheduler.PRAYER_KEYS.length; i++) {
                if (PrayerScheduler.PRAYER_KEYS[i].equals(key)) { index = i; break; }
            }
        }
        createLateChannel(context);
        Intent openIntent = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
        PendingIntent openPi = openIntent == null ? null :
                PendingIntent.getActivity(context, 2105, openIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            b = new Notification.Builder(context, LATE_CHANNEL_ID);
        } else {
            b = new Notification.Builder(context);
        }
        b.setContentTitle("تذكير بالصلاة")
                .setContentText("حان وقت صلاة " + name + " منذ " + minutes + " دقيقة")
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setAutoCancel(true);
        if (openPi != null) b.setContentIntent(openPi);
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(LATE_NOTIF_BASE + index, b.build());
    }

    private void createLateChannel(Context context) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(LATE_CHANNEL_ID, "تذكير التأخر عن الصلاة",
                NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription("تذكير بعد وقت الصلاة إن تأخرت عنها");
        nm.createNotificationChannel(ch);
    }
}
