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
import android.media.AudioFocusRequest;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.PowerManager;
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
    public static final String EXTRA_PRAYER_KEY = "prayerKey";
    public static final String ACTION_STOP = "com.syr.anamuslim.ACTION_STOP_ADHAN";
    private static final String CHANNEL_ID = "adhan";
    private static final int NOTIF_ID = 2001;

    private MediaPlayer player;
    private PowerManager.WakeLock wakeLock;
    private AudioFocusRequest focusRequest;
    private boolean triedBundled;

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
        acquireWakeLock();
        requestAudioFocus();
        triedBundled = false;
        String prayerKey = intent != null ? intent.getStringExtra(EXTRA_PRAYER_KEY) : null;
        /* Playback chain, most reliable first:
           1. the downloaded recording in internal storage (offline-safe)
           2. the adhan bundled inside the APK (works with no network at
              all, even if the download never happened)
           3. streaming the URL as a last resort
           Any failure falls through to the bundled recording instead of
           silence. */
        File cached = AdhanScheduler.cachedAudioFileFor(this, url);
        if (cached.exists() && cached.length() > 50_000) {
            play(() -> player.setDataSource(cached.getAbsolutePath()), prayerKey);
        } else if (!playBundled(prayerKey)) {
            if (url != null && !url.isEmpty()) {
                play(() -> player.setDataSource(url), prayerKey);
            } else {
                stopPlayback();
                stopSelf();
            }
        }
        return START_NOT_STICKY;
    }

    private interface DataSourceSetter { void set() throws IOException; }

    private void play(DataSourceSetter setter, String prayerKey) {
        try {
            if (player != null) { try { player.release(); } catch (Exception ignored) { } }
            player = new MediaPlayer();
            /* USAGE_ALARM, not NOTIFICATION: the adhan must sound on the
               alarm stream (audible in silent/DND modes that mute
               notifications), like a clock alarm. */
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build());
            setter.set();
            player.setOnCompletionListener(mp -> { stopPlayback(); stopSelf(); });
            player.setOnErrorListener((mp, what, extra) -> {
                if (!triedBundled && playBundled(prayerKey)) return true;
                stopPlayback(); stopSelf(); return true;
            });
            player.setOnPreparedListener(mp -> {
                try { mp.start(); }
                catch (Exception e) {
                    if (!triedBundled && playBundled(prayerKey)) return;
                    stopPlayback(); stopSelf();
                }
            });
            player.prepareAsync();
        } catch (Exception e) {
            if (!triedBundled && playBundled(prayerKey)) return;
            stopPlayback();
            stopSelf();
        }
    }

    /** Play the recording bundled in the APK (res/raw), fully offline. */
    private boolean playBundled(String prayerKey) {
        triedBundled = true;
        String name = "fajr".equals(prayerKey) ? "adhan_fajr" : "adhan";
        int resId = getResources().getIdentifier(name, "raw", getPackageName());
        if (resId == 0 && !"adhan".equals(name)) {
            resId = getResources().getIdentifier("adhan", "raw", getPackageName());
        }
        if (resId == 0) return false;
        final int id = resId;
        play(() -> player.setDataSource(this,
                Uri.parse("android.resource://" + getPackageName() + "/" + id)), prayerKey);
        return true;
    }

    private void acquireWakeLock() {
        try {
            PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
            if (pm == null) return;
            wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ana-muslim:adhan");
            wakeLock.setReferenceCounted(false);
            wakeLock.acquire(10 * 60 * 1000L);
        } catch (Exception ignored) { }
    }

    private void requestAudioFocus() {
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am == null) return;
            if (Build.VERSION.SDK_INT >= 26) {
                focusRequest = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_ALARM)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                .build())
                        .build();
                am.requestAudioFocus(focusRequest);
            } else {
                am.requestAudioFocus(null, AudioManager.STREAM_ALARM,
                        AudioManager.AUDIOFOCUS_GAIN_TRANSIENT);
            }
        } catch (Exception ignored) { }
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
        try {
            if (wakeLock != null && wakeLock.isHeld()) wakeLock.release();
            wakeLock = null;
        } catch (Exception ignored) { }
        try {
            AudioManager am = (AudioManager) getSystemService(Context.AUDIO_SERVICE);
            if (am != null && Build.VERSION.SDK_INT >= 26 && focusRequest != null) {
                am.abandonAudioFocusRequest(focusRequest);
                focusRequest = null;
            }
        } catch (Exception ignored) { }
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
