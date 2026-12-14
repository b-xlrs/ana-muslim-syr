package com.syr.anamuslim;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.media.AudioAttributes;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.IBinder;

import java.io.File;
import java.io.IOException;

/**
 * Foreground service that plays the adhan at prayer time, even when the
 * app is fully closed. Shows an ongoing notification with a stop action.
 * Plays the cached audio file when present, otherwise streams the URL.
 */
public class AdhanService extends Service {
    public static final String EXTRA_TITLE = "title";
    public static final String EXTRA_URL = "audioUrl";
    public static final String ACTION_STOP = "com.syr.anamuslim.ACTION_STOP_ADHAN";
    private static final String CHANNEL_ID = "adhan";
    private static final int NOTIF_ID = 2001;

    private MediaPlayer player;

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopPlayback();
            stopSelf();
            return START_NOT_STICKY;
        }
        String title = intent != null ? intent.getStringExtra(EXTRA_TITLE) : null;
        if (title == null) title = "حان موعد الصلاة";
        String url = intent != null ? intent.getStringExtra(EXTRA_URL) : null;

        stopPlayback(); /* never overlap two adhans (before startForeground,
                           since stopPlayback also leaves foreground state) */
        createChannel();
        startForeground(NOTIF_ID, buildNotification(title));
        try {
            player = new MediaPlayer();
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            File cached = AdhanScheduler.cachedAudioFileFor(this, url);
            if (cached.exists() && cached.length() > 0) {
                player.setDataSource(cached.getAbsolutePath());
            } else if (url != null && !url.isEmpty()) {
                player.setDataSource(url);
            } else {
                stopSelf();
                return START_NOT_STICKY;
            }
            player.setOnCompletionListener(mp -> { stopPlayback(); stopSelf(); });
            player.setOnErrorListener((mp, what, extra) -> { stopPlayback(); stopSelf(); return true; });
            /* prepare() on a network stream can block the main thread for
               seconds; prepare asynchronously and start when ready. */
            player.setOnPreparedListener(mp -> { try { mp.start(); } catch (Exception e) { stopPlayback(); stopSelf(); } });
            player.prepareAsync();
        } catch (IOException | IllegalStateException e) {
            stopPlayback();
            stopSelf();
        }
        return START_NOT_STICKY;
    }

    private Notification buildNotification(String title) {
        Intent stopIntent = new Intent(this, AdhanService.class);
        stopIntent.setAction(ACTION_STOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent stopPi = PendingIntent.getService(this, 2002, stopIntent, flags);

        Intent openIntent = getPackageManager().getLaunchIntentForPackage(getPackageName());
        PendingIntent openPi = openIntent == null ? null :
                PendingIntent.getActivity(this, 2003, openIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0));

        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            b = new Notification.Builder(this, CHANNEL_ID);
        } else {
            b = new Notification.Builder(this);
        }
        b.setContentTitle(title)
                .setContentText("أنا مسلم SYR")
                .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
                .setOngoing(true)
                .setAutoCancel(false)
                .addAction(new Notification.Action.Builder(null, "إيقاف", stopPi).build());
        if (openPi != null) b.setContentIntent(openPi);
        return b.build();
    }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm == null) return;
        NotificationChannel ch = new NotificationChannel(CHANNEL_ID, "الأذان",
                NotificationManager.IMPORTANCE_HIGH);
        ch.setDescription("تنبيه الأذان عند موعد الصلاة");
        ch.setSound(null, null);
        nm.createNotificationChannel(ch);
    }

    private void stopPlayback() {
        try {
            if (player != null) {
                if (player.isPlaying()) player.stop();
                player.release();
                player = null;
            }
        } catch (Exception ignored) { }
        try { stopForeground(true); } catch (Exception ignored) { }
    }

    @Override
    public void onDestroy() {
        stopPlayback();
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
