package com.syr.anamuslim;

import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.widget.Toast;

/**
 * Receives the autonomous daily schedule's alarms (PrayerScheduler):
 *
 * - ACTION_PRAYER_ADHAN: at prayer time, start AdhanService to play the
 *   adhan — unless the app is open and the website has loaded, in which
 *   case the website's own timer plays it and the native service stays
 *   quiet (no double adhan). See AnaMuslimMainActivity.isSiteHandlingAdhan().
 * - ACTION_LATE_REMINDER: prayer time + N minutes — post a heads-up
 *   «هل صليت؟» notification with two buttons, even when the app is fully
 *   closed: «نعم، صليت» dismisses it, «لا، ذكّرني لاحقًا» snoozes it and
 *   asks again after 15 minutes (at most MAX_REPEATS times per prayer).
 *   Time-based only: the app cannot know whether the user actually prayed,
 *   which is exactly why it asks.
 * - ACTION_PRAYED_YES / ACTION_PRAYED_NO: the two notification buttons.
 * - ACTION_DAILY_RESCHEDULE: 00:30 every day — re-schedule the next day
 *   and restart the countdown service if it is enabled.
 *
 * The legacy single alarm still uses AdhanAlarmReceiver (request code
 * 1001); this receiver only handles the new scheduler's alarms
 * (request codes 1100+, 1200+, 1300) and the prayer-check buttons/snoozes
 * (2200+, 2300+, 2400+).
 */
public class PrayerAlarmReceiver extends BroadcastReceiver {
    private static final String LATE_CHANNEL_ID = "late";
    private static final int LATE_NOTIF_BASE = 2100;
    private static final int RC_YES_BASE = 2200;
    private static final int RC_NO_BASE = 2300;
    private static final int RC_SNOOZE_BASE = 2400;
    private static final String ACTION_PRAYED_YES = "com.syr.anamuslim.ACTION_PRAYED_YES";
    private static final String ACTION_PRAYED_NO = "com.syr.anamuslim.ACTION_PRAYED_NO";
    private static final String EXTRA_REPEAT = "repeat";
    private static final int SNOOZE_MINUTES = 15;
    private static final int MAX_REPEATS = 3;

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        String action = intent.getAction();
        if (PrayerScheduler.ACTION_PRAYER_ADHAN.equals(action)) {
            onPrayerAdhan(context, intent);
        } else if (PrayerScheduler.ACTION_LATE_REMINDER.equals(action)) {
            onLateReminder(context, intent);
        } else if (ACTION_PRAYED_YES.equals(action)) {
            onPrayedYes(context, intent);
        } else if (ACTION_PRAYED_NO.equals(action)) {
            onPrayedNo(context, intent);
        } else if (PrayerScheduler.ACTION_DAILY_RESCHEDULE.equals(action)) {
            try { PrayerScheduler.scheduleDay(context); } catch (Exception ignored) { }
            try { CountdownService.startIfEnabled(context); } catch (Exception ignored) { }
        }
    }

    private void onPrayerAdhan(Context context, Intent intent) {
        /* The native service is the single adhan player, open or closed:
           the website skips its own in-app timer when the native bridge is
           present, so there is no double playback and no silent gap when
           the WebView timer is throttled or the site failed to load. */
        Intent service = new Intent(context, AdhanService.class);
        service.putExtra(AdhanService.EXTRA_TITLE,
                intent.getStringExtra(PrayerScheduler.EXTRA_TITLE));
        service.putExtra(AdhanService.EXTRA_URL,
                intent.getStringExtra(PrayerScheduler.EXTRA_URL));
        service.putExtra(AdhanService.EXTRA_PRAYER_KEY,
                intent.getStringExtra(PrayerScheduler.EXTRA_PRAYER_KEY));
        if (Build.VERSION.SDK_INT >= 26) {
            context.startForegroundService(service);
        } else {
            context.startService(service);
        }
    }

    private static int prayerIndex(String key) {
        if (key != null) {
            for (int i = 0; i < PrayerScheduler.PRAYER_KEYS.length; i++) {
                if (PrayerScheduler.PRAYER_KEYS[i].equals(key)) return i;
            }
        }
        return 0;
    }

    private static int piFlags() {
        return PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
    }

    private PendingIntent actionIntent(Context context, String action, Intent src, int requestCode) {
        Intent in = new Intent(context, PrayerAlarmReceiver.class);
        in.setAction(action);
        in.putExtra(PrayerScheduler.EXTRA_PRAYER_KEY,
                src.getStringExtra(PrayerScheduler.EXTRA_PRAYER_KEY));
        in.putExtra(PrayerScheduler.EXTRA_PRAYER_NAME,
                src.getStringExtra(PrayerScheduler.EXTRA_PRAYER_NAME));
        in.putExtra(PrayerScheduler.EXTRA_MINUTES,
                src.getIntExtra(PrayerScheduler.EXTRA_MINUTES, 15));
        in.putExtra(EXTRA_REPEAT, src.getIntExtra(EXTRA_REPEAT, 0));
        return PendingIntent.getBroadcast(context, requestCode, in, piFlags());
    }

    private void onLateReminder(Context context, Intent intent) {
        String name = intent.getStringExtra(PrayerScheduler.EXTRA_PRAYER_NAME);
        if (name == null) name = "الصلاة";
        int minutes = intent.getIntExtra(PrayerScheduler.EXTRA_MINUTES, 15);
        int repeat = intent.getIntExtra(EXTRA_REPEAT, 0);
        int index = prayerIndex(intent.getStringExtra(PrayerScheduler.EXTRA_PRAYER_KEY));
        createLateChannel(context);
        Intent openIntent = context.getPackageManager().getLaunchIntentForPackage(context.getPackageName());
        PendingIntent openPi = openIntent == null ? null :
                PendingIntent.getActivity(context, 2105, openIntent, piFlags());
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            b = new Notification.Builder(context, LATE_CHANNEL_ID);
        } else {
            b = new Notification.Builder(context);
        }
        String text = repeat > 0
                ? "ما زال وقت صلاة " + name + " قائمًا. هل صليتها؟"
                : "مرّت " + minutes + " دقيقة على أذان " + name + ". هل صليتها؟";
        b.setContentTitle("هل صليت صلاة " + name + "؟")
                .setContentText(text)
                .setStyle(new Notification.BigTextStyle().bigText(text))
                .setSmallIcon(smallIcon(context))
                .setCategory(Notification.CATEGORY_REMINDER)
                .setPriority(Notification.PRIORITY_HIGH)
                .setDefaults(Notification.DEFAULT_ALL)
                .setAutoCancel(true)
                .addAction(new Notification.Action.Builder(null, "نعم، صليت",
                        actionIntent(context, ACTION_PRAYED_YES, intent, RC_YES_BASE + index)).build());
        if (repeat < MAX_REPEATS) {
            b.addAction(new Notification.Action.Builder(null, "لا، ذكّرني لاحقًا",
                    actionIntent(context, ACTION_PRAYED_NO, intent, RC_NO_BASE + index)).build());
        }
        if (openPi != null) b.setContentIntent(openPi);
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.notify(LATE_NOTIF_BASE + index, b.build());
    }

    private void onPrayedYes(Context context, Intent intent) {
        int index = prayerIndex(intent.getStringExtra(PrayerScheduler.EXTRA_PRAYER_KEY));
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(LATE_NOTIF_BASE + index);
        try { Toast.makeText(context, "تقبّل الله صلاتك", Toast.LENGTH_SHORT).show(); }
        catch (Exception ignored) { }
    }

    private void onPrayedNo(Context context, Intent intent) {
        int index = prayerIndex(intent.getStringExtra(PrayerScheduler.EXTRA_PRAYER_KEY));
        int repeat = intent.getIntExtra(EXTRA_REPEAT, 0);
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.cancel(LATE_NOTIF_BASE + index);
        if (repeat >= MAX_REPEATS) return;
        /* Ask again in SNOOZE_MINUTES, with an exact alarm so it fires even
           when the app is fully closed and the phone is idle. */
        Intent again = new Intent(context, PrayerAlarmReceiver.class);
        again.setAction(PrayerScheduler.ACTION_LATE_REMINDER);
        again.putExtra(PrayerScheduler.EXTRA_PRAYER_KEY,
                intent.getStringExtra(PrayerScheduler.EXTRA_PRAYER_KEY));
        again.putExtra(PrayerScheduler.EXTRA_PRAYER_NAME,
                intent.getStringExtra(PrayerScheduler.EXTRA_PRAYER_NAME));
        again.putExtra(PrayerScheduler.EXTRA_MINUTES,
                intent.getIntExtra(PrayerScheduler.EXTRA_MINUTES, 15));
        again.putExtra(EXTRA_REPEAT, repeat + 1);
        PendingIntent pi = PendingIntent.getBroadcast(context, RC_SNOOZE_BASE + index, again, piFlags());
        AlarmManager am = (AlarmManager) context.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        long at = System.currentTimeMillis() + SNOOZE_MINUTES * 60_000L;
        try {
            if (Build.VERSION.SDK_INT >= 31 && am.canScheduleExactAlarms()) {
                am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            } else if (Build.VERSION.SDK_INT >= 23) {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
            } else {
                am.setExact(AlarmManager.RTC_WAKEUP, at, pi);
            }
        } catch (Exception ignored) { }
        try {
            Toast.makeText(context, "سنذكّرك بعد " + SNOOZE_MINUTES + " دقيقة",
                    Toast.LENGTH_SHORT).show();
        } catch (Exception ignored) { }
    }

    private int smallIcon(Context context) {
        int id = context.getResources().getIdentifier(
                "notification_icon", "drawable", context.getPackageName());
        return id != 0 ? id : android.R.drawable.ic_lock_idle_alarm;
    }

    private void createLateChannel(Context context) {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) context.getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(LATE_CHANNEL_ID, "هل صليت؟ — تذكير بالصلاة",
                NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription("يسألك بعد وقت الصلاة إن كنت صليتها، مع زرّي نعم ولا");
        ch.enableVibration(true);
        nm.createNotificationChannel(ch);
    }
}
