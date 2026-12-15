package com.syr.anamuslim;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.os.Build;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

/**
 * Sets (and re-sets after reboot) the exact AlarmManager alarm that fires
 * the adhan even when the app is fully closed.
 *
 * The alarm time, title and audio URL are stored in SharedPreferences so
 * BootReceiver can re-schedule them after a device restart. The audio is
 * downloaded to the app cache at schedule time so playback at prayer time
 * does not depend on the network.
 *
 * Exact alarms need SCHEDULE_EXACT_ALARM (Android 12+): if the user/system
 * revoked it, we fall back to setAndAllowWhileIdle (inexact, best effort).
 * USE_EXACT_ALARM is declared in the manifest for this exact use case.
 */
public class AdhanScheduler {
    public static final String PREFS = "ana_muslim_adhan";
    public static final String KEY_AT = "at";
    public static final String KEY_TITLE = "title";
    public static final String KEY_URL = "url";
    public static final int REQUEST_CODE = 1001;
    public static final String ACTION_ADHAN = "com.syr.anamuslim.ACTION_ADHAN";

    public static void schedule(Context ctx, long epochMillis, String title, String audioUrl) {
        if (epochMillis <= System.currentTimeMillis()) return;
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        prefs.edit()
                .putLong(KEY_AT, epochMillis)
                .putString(KEY_TITLE, title)
                .putString(KEY_URL, audioUrl)
                .apply();

        // Download the adhan audio now, so it plays from cache at prayer time.
        ensureCached(ctx, audioUrl);

        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am == null) return;
        PendingIntent pi = alarmIntent(ctx);
        if (Build.VERSION.SDK_INT >= 31 && am.canScheduleExactAlarms()) {
            am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, epochMillis, pi);
        } else if (Build.VERSION.SDK_INT >= 23) {
            am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, epochMillis, pi);
        } else {
            am.setExact(AlarmManager.RTC_WAKEUP, epochMillis, pi);
        }
    }

    public static void cancel(Context ctx) {
        ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply();
        AlarmManager am = (AlarmManager) ctx.getSystemService(Context.ALARM_SERVICE);
        if (am != null) am.cancel(alarmIntent(ctx));
    }

    /** Re-schedule the stored alarm (called after boot). No-op if none stored. */
    public static void rescheduleStored(Context ctx) {
        SharedPreferences prefs = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
        long at = prefs.getLong(KEY_AT, 0);
        if (at <= System.currentTimeMillis()) return;
        schedule(ctx, at, prefs.getString(KEY_TITLE, "حان موعد الصلاة"),
                prefs.getString(KEY_URL, ""));
    }

    static PendingIntent alarmIntent(Context ctx) {
        Intent intent = new Intent(ctx, AdhanAlarmReceiver.class);
        intent.setAction(ACTION_ADHAN);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        return PendingIntent.getBroadcast(ctx, REQUEST_CODE, intent, flags);
    }

    static File cachedAudioFile(Context ctx) {
        /* Internal files dir, not the cache dir: Android may purge the
           cache at any time, which silently broke offline playback. */
        return new File(ctx.getFilesDir(), "adhan.mp3");
    }

    /** Cache file for one specific recording. Each URL gets its own file,
        so changing the adhan voice (or Fajr vs. the other prayers) never
        plays a stale recording cached for a different URL. */
    static File cachedAudioFileFor(Context ctx, String audioUrl) {
        if (audioUrl == null || audioUrl.isEmpty()) return cachedAudioFile(ctx);
        return new File(ctx.getFilesDir(), "adhan-" + Integer.toHexString(audioUrl.hashCode()) + ".mp3");
    }

    /** Download a recording to its cache file in the background (no-op if
        already cached). Safe to call repeatedly. */
    public static void ensureCached(Context ctx, String audioUrl) {
        if (audioUrl == null || audioUrl.isEmpty()) return;
        final Context app = ctx.getApplicationContext();
        final String url = audioUrl;
        new Thread(() -> downloadToCache(app, url)).start();
    }

    private static void downloadToCache(Context ctx, String audioUrl) {
        if (audioUrl == null || audioUrl.isEmpty()) return;
        File out = cachedAudioFileFor(ctx, audioUrl);
        if (out.exists() && out.length() > 50_000) return; // already cached
        /* Retry a few times and download to a temp file first: a partial
           download must never be mistaken for a complete recording. */
        for (int attempt = 0; attempt < 3; attempt++) {
            File tmp = new File(out.getAbsolutePath() + ".tmp");
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(audioUrl).openConnection();
                conn.setConnectTimeout(15000);
                conn.setReadTimeout(30000);
                conn.setRequestProperty("User-Agent", "AnaMuslimSYR/1.6 (Android)");
                if (conn.getResponseCode() != HttpURLConnection.HTTP_OK) continue;
                try (InputStream in = conn.getInputStream();
                     FileOutputStream fos = new FileOutputStream(tmp)) {
                    byte[] buf = new byte[8192];
                    int n;
                    while ((n = in.read(buf)) != -1) fos.write(buf, 0, n);
                }
                if (tmp.length() > 50_000) {
                    if (out.exists()) out.delete();
                    if (tmp.renameTo(out)) return;
                }
                tmp.delete();
            } catch (Exception ignored) {
                try { tmp.delete(); } catch (Exception ignored2) { }
            }
            try { Thread.sleep(5_000L * (attempt + 1)); } catch (Exception ignored) { }
        }
    }
}
