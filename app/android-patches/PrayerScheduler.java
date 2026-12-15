package com.syr.anamuslim;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import org.json.JSONObject;

import java.util.Calendar;

/**
 * Autonomous daily adhan schedule (app v1.4.0).
 *
 * The old flow scheduled ONE adhan at a time from the website, so the chain
 * broke if the user never opened the app. This scheduler owns the whole
 * day instead: the website syncs its prayer settings once (bridge method
 * AnaMuslim.syncPrayerSettings), and the native side then computes all
 * prayer times itself (PrayerTimesNative, adhan-java) and arms one exact
 * alarm per enabled prayer, plus a late-prayer reminder alarm per prayer
 * and a daily 00:30 rollover alarm that schedules the next day. It
 * survives reboot (BootReceiver re-schedules the whole day) and never
 * needs the app opened.
 *
 * Double-playback rule: once this scheduler is active (settings synced),
 * it is the ONLY owner of adhan alarms. The website checks
 * AnaMuslim.hasNativeSchedule() and skips its own legacy single-alarm
 * scheduleAdhan() call, and activating the scheduler cancels the legacy
 * alarm. The website's own in-app timer (fireAdhan) is a separate path
 * that only runs while the page is open; when the app is open AND the
 * site has loaded, the native alarm receiver skips playback and lets the
 * site play it (AnaMuslimMainActivity.isSiteHandlingAdhan()).
 *
 * Settings JSON (from the website), all fields optional with sane defaults:
 *   {"lat":33.5,"lng":36.3,"method":"MuslimWorldLeague",
 *    "adhan":{"fajr":true,"dhuhr":true,"asr":true,"maghrib":true,"isha":true},
 *    "adhanSound":true,"adhanUrl":"https://...","fajrUrl":"https://...",
 *    "lateOn":true,"lateMinutes":15,"countdownOn":false}
 * "adhanSound":false means no adhan alarms at all (the user turned the
 * adhan sound off); late reminders and the countdown are independent of it.
 */
public final class PrayerScheduler {
    private PrayerScheduler() { }

    public static final String PREFS = "ana_muslim_prayer";
    private static final String KEY_JSON = "syncJson";

    public static final String ACTION_PRAYER_ADHAN = "com.syr.anamuslim.ACTION_PRAYER_ADHAN";
    public static final String ACTION_LATE_REMINDER = "com.syr.anamuslim.ACTION_LATE_REMINDER";
    public static final String ACTION_DAILY_RESCHEDULE = "com.syr.anamuslim.ACTION_DAILY_RESCHEDULE";
    public static final String EXTRA_PRAYER_KEY = "prayerKey";
    public static final String EXTRA_PRAYER_NAME = "prayerName";
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_URL = "audioUrl";
    public static final String EXTRA_MINUTES = "lateMinutes";

    public static final int RC_ADHAN_BASE = 1100;
    public static final int RC_LATE_BASE = 1200;
    /* Tomorrow's alarms MUST use different request codes from today's:
       PendingIntent identity ignores extras, so reusing RC_ADHAN_BASE + i
       for tomorrow would REPLACE today's still-pending alarm for the same
       prayer and today's adhan would never fire. */
    public static final int RC_ADHAN_TOMORROW_BASE = 1150;
    public static final int RC_LATE_TOMORROW_BASE = 1250;
    public static final int RC_ROLLOVER = 1300;

    public static final String[] PRAYER_KEYS = PrayerTimesNative.KEYS;
    public static final String[] PRAYER_NAMES = {"الفجر", "الظهر", "العصر", "المغرب", "العشاء"};

    /** True once the website has synced settings at least once. */
    public static boolean isActive(Context ctx) {
        return ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).contains(KEY_JSON);
    }

    private static JSONObject stored(Context ctx) {
        try {
            String raw = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY_JSON, null);
            if (raw == null) return defaults();
            return new JSONObject(raw);
        } catch (Exception e) {
            return defaults();
        }
    }

    /**
     * Built-in defaults (Damascus, Muslim World League, every prayer on).
     * The adhan must work even if the website never loaded (first launch
     * offline, site unreachable): previously scheduleDay() returned early
     * when nothing was synced, so no alarm existed at all and the adhan
     * never fired. The website sync overwrites these as soon as it loads.
     */
    private static JSONObject defaults() {
        try {
            return new JSONObject("{\"lat\":33.5138,\"lng\":36.2765,"
                    + "\"method\":\"MuslimWorldLeague\",\"adhanSound\":true,"
                    + "\"adhanUrl\":\"https://cdn.aladhan.com/audio/adhans/a1.mp3\","
                    + "\"fajrUrl\":\"https://cdn.aladhan.com/audio/adhans/fajr.mp3\","
                    + "\"lateOn\":true,\"lateMinutes\":15,\"countdownOn\":false}");
        } catch (Exception e) {
            return null;
        }
    }

    /**
     * Store synced settings from the website. Returns true if the settings
     * actually changed (so the caller can skip re-arming identical alarms).
     * Re-schedules the day and starts/stops the countdown service.
     */
    public static boolean syncFromJson(Context ctx, String json) {
        if (json == null) return false;
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        String old = prefs.getString(KEY_JSON, null);
        boolean changed = !json.equals(old);
        if (changed) prefs.edit().putString(KEY_JSON, json).apply();
        /* Even when settings are identical, re-arm the alarms: they may have
           been lost (app update, force-stop, clock/timezone change) and
           opening the app must always restore the schedule. */
        try { scheduleDay(ctx); } catch (Exception ignored) { }
        try {
            if (countdownOn(ctx)) CountdownService.startIfEnabled(ctx);
            else CountdownService.stop(ctx);
        } catch (Exception ignored) { }
        return changed;
    }

    public static boolean countdownOn(Context ctx) {
        JSONObject j = stored(ctx);
        return j != null && j.optBoolean("countdownOn", false);
    }

    public static boolean prayerEnabled(Context ctx, int index) {
        JSONObject j = stored(ctx);
        if (j == null) return false;
        JSONObject a = j.optJSONObject("adhan");
        if (a == null) return true;
        return a.optBoolean(PRAYER_KEYS[index], true);
    }

    /** Next enabled prayer: {index, epochMillis}, or null if none computable. */
    public static long[] nextPrayer(Context ctx) {
        JSONObject j = stored(ctx);
        if (j == null) return null;
        double lat = j.optDouble("lat", Double.NaN);
        double lng = j.optDouble("lng", Double.NaN);
        if (!Double.isFinite(lat) || !Double.isFinite(lng)) return null;
        String method = j.optString("method", "MuslimWorldLeague");
        long now = System.currentTimeMillis();
        Calendar today = PrayerTimesNative.today();
        for (int off = 0; off <= 1; off++) {
            long[] times = PrayerTimesNative.timesForDay(lat, lng, method,
                    PrayerTimesNative.plusDays(today, off));
            if (times == null) return null;
            for (int i = 0; i < PRAYER_KEYS.length; i++) {
                if (!prayerEnabled(ctx, i)) continue;
                if (times[i] > now) return new long[]{i, times[i]};
            }
        }
        return null;
    }

    /** Arm today's + tomorrow's alarms. Safe to call repeatedly. */
    public static void scheduleDay(Context ctx) {
        JSONObject j = stored(ctx);
        if (j == null) return;
        double lat = j.optDouble("lat", Double.NaN);
        double lng = j.optDouble("lng", Double.NaN);
        if (!Double.isFinite(lat) || !Double.isFinite(lng)) return;
        String method = j.optString("method", "MuslimWorldLeague");
        boolean sound = j.optBoolean("adhanSound", true);
        String adhanUrl = j.optString("adhanUrl", "");
        String fajrUrl = j.optString("fajrUrl", adhanUrl);
        boolean lateOn = j.optBoolean("lateOn", true);
        int lateMinutes = j.optInt("lateMinutes", 15);
        if (lateMinutes < 1) lateMinutes = 15;

        /* The legacy single alarm is dead once this scheduler is active. */
        try { AdhanScheduler.cancel(ctx); } catch (Exception ignored) { }
        /* Pre-download both adhan sounds now (while we may have network) so
           playback at prayer time never depends on connectivity, and Fajr
           keeps its own recording instead of reusing a stale cached file. */
        try { AdhanScheduler.ensureCached(ctx, adhanUrl); } catch (Exception ignored) { }
        try { AdhanScheduler.ensureCached(ctx, fajrUrl); } catch (Exception ignored) { }

        cancelAllAlarms(ctx);
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        long now = System.currentTimeMillis();
        Calendar today = PrayerTimesNative.today();
        for (int off = 0; off <= 1; off++) {
            long[] times = PrayerTimesNative.timesForDay(lat, lng, method,
                    PrayerTimesNative.plusDays(today, off));
            if (times == null) continue;
            for (int i = 0; i < PRAYER_KEYS.length; i++) {
                if (!prayerEnabled(ctx, i)) continue;
                long at = times[i];
                if (sound && at > now) {
                    String url = PRAYER_KEYS[i].equals("fajr") ? fajrUrl : adhanUrl;
                    Intent in = alarmIntent(ctx, ACTION_PRAYER_ADHAN);
                    in.putExtra(EXTRA_PRAYER_KEY, PRAYER_KEYS[i]);
                    in.putExtra(EXTRA_PRAYER_NAME, PRAYER_NAMES[i]);
                    in.putExtra(EXTRA_TITLE, "حان موعد صلاة " + PRAYER_NAMES[i]);
                    in.putExtra(EXTRA_URL, url == null ? "" : url);
                    setExact(ctx, am, in, at, (off == 0 ? RC_ADHAN_BASE : RC_ADHAN_TOMORROW_BASE) + i);
                }
                if (lateOn && at + lateMinutes * 60_000L > now) {
                    Intent in = alarmIntent(ctx, ACTION_LATE_REMINDER);
                    in.putExtra(EXTRA_PRAYER_KEY, PRAYER_KEYS[i]);
                    in.putExtra(EXTRA_PRAYER_NAME, PRAYER_NAMES[i]);
                    in.putExtra(EXTRA_MINUTES, lateMinutes);
                    setExact(ctx, am, in, at + lateMinutes * 60_000L, (off == 0 ? RC_LATE_BASE : RC_LATE_TOMORROW_BASE) + i);
                }
            }
        }
        /* Rollover: re-schedule the next day at 00:30, so the chain never
           depends on the app being opened. */
        long rollover = PrayerTimesNative.atTime(PrayerTimesNative.plusDays(today, 1), 0, 30);
        Intent in = alarmIntent(ctx, ACTION_DAILY_RESCHEDULE);
        setExact(ctx, am, in, rollover, RC_ROLLOVER);
    }

    /** Cancel every alarm this scheduler owns (not the legacy one). */
    public static void cancelAllAlarms(Context ctx) {
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        for (int i = 0; i < PRAYER_KEYS.length; i++) {
            am.cancel(pendingIntent(ctx, alarmIntent(ctx, ACTION_PRAYER_ADHAN), RC_ADHAN_BASE + i));
            am.cancel(pendingIntent(ctx, alarmIntent(ctx, ACTION_PRAYER_ADHAN), RC_ADHAN_TOMORROW_BASE + i));
            am.cancel(pendingIntent(ctx, alarmIntent(ctx, ACTION_LATE_REMINDER), RC_LATE_BASE + i));
            am.cancel(pendingIntent(ctx, alarmIntent(ctx, ACTION_LATE_REMINDER), RC_LATE_TOMORROW_BASE + i));
        }
        am.cancel(pendingIntent(ctx, alarmIntent(ctx, ACTION_DAILY_RESCHEDULE), RC_ROLLOVER));
    }

    /* The request code lives on the PendingIntent, not the Intent:
       two alarms for the same action differ by request code only. */
    private static Intent alarmIntent(Context ctx, String action) {
        Intent intent = new Intent(ctx, PrayerAlarmReceiver.class);
        intent.setAction(action);
        return intent;
    }

    private static PendingIntent pendingIntent(Context ctx, Intent intent, int requestCode) {
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(ctx, requestCode, intent, flags);
    }

    private static void setExact(Context ctx, AlarmManager am, Intent intent, long at, int requestCode) {
        PendingIntent pi = pendingIntent(ctx, intent, requestCode);
        /* setAlarmClock is the strongest alarm Android offers: it is exempt
           from Doze and battery-optimization deferral and does not need the
           exact-alarm permission, which is exactly what a prayer adhan is.
           Fall back to exact/inexact alarms only if it is refused. */
        try {
            Intent show = ctx.getPackageManager().getLaunchIntentForPackage(ctx.getPackageName());
            PendingIntent showPi = show == null ? pi : PendingIntent.getActivity(ctx, 0, show,
                    PendingIntent.FLAG_UPDATE_CURRENT
                            | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
            am.setAlarmClock(new AlarmManager.AlarmClockInfo(at, showPi), pi);
            return;
        } catch (Exception ignored) { }
        if (Build.VERSION.SDK_INT >= 31) {
            try {
                if (am.canScheduleExactAlarms()) {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
                    return;
                }
            } catch (Exception ignored) { }
        }
        if (Build.VERSION.SDK_INT >= 23) am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi);
        else am.setExact(AlarmManager.RTC_WAKEUP, at, pi);
    }
}
