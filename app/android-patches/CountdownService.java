package com.syr.anamuslim;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.content.Context;
import android.content.Intent;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;

import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;

/**
 * Persistent countdown notification (app v1.4.0).
 *
 * An ongoing foreground-service notification, visible in the notification
 * shade, on the lock screen and as a status-bar icon:
 *   «المتبقي على أذان العصر 01:23 — الاثنين 14 كانون الأول، 15:20»
 * i.e. the time left until the next adhan, plus today's weekday/date and
 * the current time. Tapping it opens the app. It is OFF by default — the
 * user turns it on from Settings («إشعار العد التنازلي الدائم»).
 *
 * Battery: one notification update per minute and nothing else — no wake
 * lock, no GPS, no network. The service is otherwise idle, and START_STICKY
 * lets the system restart it if the process is killed for memory.
 *
 * Android 14 foreground-service rules: the manifest declares this service
 * with android:foregroundServiceType="specialUse" (a countdown/ongoing
 * notification fits no other type) and the FOREGROUND_SERVICE_SPECIAL_USE
 * permission — both added by the CI workflow's manifest patch. The service
 * is started from the activity (always allowed), from the daily reschedule
 * alarm (exact-alarm exemption) and from boot (wrapped in try/catch: on
 * some devices a background start after boot is refused, and the next app
 * open starts it).
 */
public class CountdownService extends Service {
    private static final String CHANNEL_ID = "countdown";
    private static final int NOTIF_ID = 2005;
    private static final long TICK_MS = 60_000L;

    private Handler handler;
    private Runnable ticker;

    /** Start the service if the user enabled the countdown in Settings. */
    public static void startIfEnabled(Context ctx) {
        if (ctx == null) return;
        try {
            if (!PrayerScheduler.countdownOn(ctx)) return;
            Intent i = new Intent(ctx, CountdownService.class);
            if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i);
            else ctx.startService(i);
        } catch (Exception ignored) {
            /* ForegroundServiceStartNotAllowedException (background start
               refused, e.g. right after boot) and friends: the next app
               open or the daily reschedule alarm starts it instead. */
        }
    }

    public static void stop(Context ctx) {
        if (ctx == null) return;
        try { ctx.stopService(new Intent(ctx, CountdownService.class)); } catch (Exception ignored) { }
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        createChannel();
        startForeground(NOTIF_ID, buildNotification());
        startTicker();
        return START_STICKY;
    }

    private void startTicker() {
        if (handler != null) return;
        handler = new Handler(Looper.getMainLooper());
        ticker = new Runnable() {
            @Override public void run() {
                try {
                    /* The toggle may have been switched off while running. */
                    if (!PrayerScheduler.countdownOn(CountdownService.this)) {
                        stopSelf();
                        return;
                    }
                    NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
                    if (nm != null) nm.notify(NOTIF_ID, buildNotification());
                } catch (Exception ignored) { }
                if (handler != null) handler.postDelayed(ticker, TICK_MS);
            }
        };
        handler.postDelayed(ticker, TICK_MS);
    }

    /** App logo as a bitmap for the notification's large icon and the
        expanded (big-picture) background. Scaled down: the source icon is
        large and notifications do not need full resolution. */
    private Bitmap logoBitmap() {
        try {
            int id = getResources().getIdentifier("icon", "drawable", getPackageName());
            if (id == 0) return null;
            Bitmap bmp = BitmapFactory.decodeResource(getResources(), id);
            if (bmp == null) return null;
            int max = 512;
            if (bmp.getWidth() > max || bmp.getHeight() > max) {
                float scale = Math.min((float) max / bmp.getWidth(), (float) max / bmp.getHeight());
                bmp = Bitmap.createScaledBitmap(bmp,
                        Math.max(1, Math.round(bmp.getWidth() * scale)),
                        Math.max(1, Math.round(bmp.getHeight() * scale)), true);
            }
            return bmp;
        } catch (Exception e) {
            return null;
        }
    }

    private Notification buildNotification() {
        String text = countdownText();
        Intent openIntent = getPackageManager().getLaunchIntentForPackage(getPackageName());
        PendingIntent openPi = openIntent == null ? null :
                PendingIntent.getActivity(this, 2006, openIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            b = new Notification.Builder(this, CHANNEL_ID);
        } else {
            b = new Notification.Builder(this);
        }
        Bitmap logo = logoBitmap();
        b.setContentTitle("أنا مسلم SYR")
                .setContentText(text)
                .setSubText("موعد الأذان القادم")
                .setSmallIcon(smallIcon())
                .setOngoing(true)
                .setAutoCancel(false)
                .setShowWhen(false);
        if (logo != null) {
            /* Logo as large icon, and as the expanded notification's
               background picture (swipe/expand the notification to see it
               with the full countdown, day, date and adhan time). */
            b.setLargeIcon(logo);
            b.setStyle(new Notification.BigPictureStyle()
                    .bigPicture(logo)
                    .bigLargeIcon((Bitmap) null)
                    .setBigContentTitle("أنا مسلم SYR")
                    .setSummaryText(text));
        } else {
            b.setStyle(new Notification.BigTextStyle().bigText(text));
        }
        if (openPi != null) b.setContentIntent(openPi);
        return b.build();
    }

    /** «المتبقي على أذان العصر 01:23 — الاثنين 14 كانون الأول، 15:20» */
    private String countdownText() {
        long[] next = null;
        try { next = PrayerScheduler.nextPrayer(this); } catch (Exception ignored) { }
        if (next == null) return "افتح التطبيق لتحديث مواقيت الصلاة";
        String name = PrayerScheduler.PRAYER_NAMES[(int) next[0]];
        long remainMs = next[1] - System.currentTimeMillis();
        String remain;
        if (remainMs <= 0) {
            remain = "الآن";
        } else {
            long mins = remainMs / 60_000L;
            if (mins < 1) remain = "أقل من دقيقة";
            else remain = String.format(Locale.US, "%02d:%02d", mins / 60, mins % 60);
        }
        Date now = new Date();
        String day = new SimpleDateFormat("EEEE d MMMM yyyy", new Locale("ar")).format(now);
        String time = new SimpleDateFormat("HH:mm", Locale.US).format(now);
        String adhanAt = new SimpleDateFormat("HH:mm", Locale.US).format(new Date(next[1]));
        return "المتبقي على أذان " + name + " " + remain
                + " (الأذان الساعة " + adhanAt + ") — " + day + "، الآن " + time;
    }

    private int smallIcon() {
        int id = getResources().getIdentifier("notification_icon", "drawable", getPackageName());
        return id != 0 ? id : android.R.drawable.ic_lock_idle_alarm;
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "العد التنازلي للأذان",
                NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("إشعار ثابت يعرض الوقت المتبقي على الأذان التالي");
        ch.setSound(null, null);
        nm.createNotificationChannel(ch);
    }

    @Override
    public void onDestroy() {
        if (handler != null && ticker != null) handler.removeCallbacks(ticker);
        handler = null;
        ticker = null;
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
