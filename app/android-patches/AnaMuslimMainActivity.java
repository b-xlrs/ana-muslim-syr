package com.syr.anamuslim;

import android.Manifest;
import android.animation.ValueAnimator;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.location.Location;
import android.location.LocationListener;
import android.location.LocationManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.net.Uri;
import android.os.PowerManager;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;

import java.util.Locale;

import com.getcapacitor.BridgeActivity;

/**
 * Main Capacitor activity for «أنا مسلم SYR».
 * Loads https://b-xlrs.github.io/-/#/more in a WebView.
 *
 * The native splash overlay shows for exactly 3 seconds after launch, then
 * fades out (300ms) to reveal the website. A webReady() call from the
 * website before the 3s are up is ignored; one after 3s releases the splash
 * immediately. The local public/index.html mirror has the same 3s timing
 * (its fallback timer is 3000ms).
 *
 * The JS bridge also exposes scheduleAdhan(), which sets an exact
 * AlarmManager alarm that fires even when the app is fully closed; the
 * alarm starts AdhanService, a foreground service that plays the adhan.
 *
 * v1.4.0: the website syncs its prayer settings via
 * syncPrayerSettings(json) and the native side then owns the whole day
 * (PrayerScheduler — one exact alarm per prayer, a late-prayer reminder
 * and a daily rollover), plus an optional persistent countdown
 * notification (CountdownService). While the app is open and the site
 * has loaded, the site plays the adhan itself and the native alarm
 * receiver stays quiet (isSiteHandlingAdhan()).
 *
 * The bridge also exposes requestLocation(): the manifest declares no
 * location permission for the WebView itself, so navigator.geolocation
 * cannot work inside the app. requestLocation() fetches the device GPS
 * position natively (LocationManager, no Play Services — works on phones
 * without GMS) and returns it to the website via window.__anaLocation(lat,
 * lng, accuracy), or window.__anaLocationError(reason) with reason one of
 * 'denied' | 'disabled' | 'timeout' | 'unavailable'. It needs
 * ACCESS_FINE_LOCATION / ACCESS_COARSE_LOCATION in the manifest (added by
 * the CI workflow's manifest-patching step).
 */
public class AnaMuslimMainActivity extends BridgeActivity {
    private ViewGroup host;
    private View splash;
    private boolean released;
    private ValueAnimator splashProgressAnimator;
    private Handler splashHandler;
    private Runnable splashReleaseRunnable;
    private long splashStartedAt;
    private android.window.OnBackInvokedCallback backCallback;

    /* --- native location bridge (requestLocation) --- */
    private static final int LOCATION_REQUEST_CODE = 1001;
    private static final int NOTIF_REQUEST_CODE = 1002; /* POST_NOTIFICATIONS (Android 13+) */
    private static final long LOCATION_FRESH_MS = 120_000L; /* last-known fix max age */
    private static final long LOCATION_TIMEOUT_MS = 25_000L;
    /* A request that never settles (e.g. its permission result was lost
       when the activity was recreated) must not block later taps forever. */
    private static final long LOCATION_STUCK_MS = 30_000L;
    private long locationRequestStartedAt;
    private LocationManager locationManager;
    private LocationListener locationListener;
    private Handler locationTimeoutHandler;
    private Runnable locationTimeoutRunnable;
    private boolean locationInFlight;
    private boolean locationDelivered;

    /* --- v1.4.0: who plays the adhan? ---
       When the app is open AND the website has loaded, the website's own
       timer plays the adhan in the WebView — the native alarm receiver
       then stays quiet so the adhan never plays twice at once. */
    private static volatile boolean appVisible;
    private static volatile boolean siteReady;

    /** True when the website is loaded and visible: it handles the adhan. */
    public static boolean isSiteHandlingAdhan() {
        return appVisible && siteReady;
    }

    @Override
    public void onResume() {
        super.onResume();
        appVisible = true;
    }

    @Override
    public void onPause() {
        appVisible = false;
        super.onPause();
    }

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        registerBackDispatcher();
        /* Arm the adhan alarms first, before any WebView work, and ask for
           the permissions the adhan depends on. With the built-in defaults
           this works even on a first launch with no internet. */
        try { PrayerScheduler.scheduleDay(this); } catch (Exception ignored) { }
        requestAdhanPermissions();

        WebView webView = getBridge() != null ? getBridge().getWebView() : null;
        if (webView == null) return;

        getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        webView.setBackgroundColor(Color.rgb(11, 46, 37));
        webView.addJavascriptInterface(new AnaMuslimBridge(), "AnaMuslim");

        View parent = webView.getParent() instanceof View ? (View) webView.getParent() : null;
        if (!(parent instanceof ViewGroup)) return;

        host = (ViewGroup) parent;
        try {
            splash = createSplash();
            host.addView(splash, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            // Welcome screen: exactly 3s, then fade out. A webReady() call
            // before 3s is ignored; one after 3s releases immediately.
            splashStartedAt = SystemClock.uptimeMillis();
            splashHandler = new Handler(Looper.getMainLooper());
            splashReleaseRunnable = this::releaseSplash;
            splashHandler.postDelayed(splashReleaseRunnable, 3000L);
        } catch (Exception ignored) {
            splash = null;
        }

        /* Re-arm the whole day's adhan alarms on every app open (no-op if
           settings were never synced): opening the app always restores the
           schedule after an update, force-stop or clock change. */
        try { PrayerScheduler.scheduleDay(this); } catch (Exception ignored) { }
        /* v1.4.0: restart the persistent countdown notification if the
           user enabled it (starting it from the activity is always
           allowed; the service then updates it once a minute). */
        try { CountdownService.startIfEnabled(this); } catch (Exception ignored) { }
    }

    /**
     * Notifications (Android 13+) and a battery-optimization exemption are
     * what let the adhan fire on time with the app closed; aggressive OEM
     * battery managers otherwise defer or drop the alarm/service. Asked
     * once, then never nagged again.
     */
    private void requestAdhanPermissions() {
        try {
            if (Build.VERSION.SDK_INT >= 33
                    && ContextCompat.checkSelfPermission(this,
                            Manifest.permission.POST_NOTIFICATIONS)
                            != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(this,
                        new String[]{Manifest.permission.POST_NOTIFICATIONS},
                        NOTIF_REQUEST_CODE);
            }
        } catch (Exception ignored) { }
        try {
            if (Build.VERSION.SDK_INT >= 23) {
                PowerManager pm = (PowerManager) getSystemService(Context.POWER_SERVICE);
                SharedPreferences prefs = getSharedPreferences("ana_muslim_prayer", Context.MODE_PRIVATE);
                if (pm != null && !pm.isIgnoringBatteryOptimizations(getPackageName())
                        && !prefs.getBoolean("batteryExemptionAsked", false)) {
                    prefs.edit().putBoolean("batteryExemptionAsked", true).apply();
                    Intent intent = new Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS);
                    intent.setData(Uri.parse("package:" + getPackageName()));
                    startActivity(intent);
                }
            }
        } catch (Exception ignored) { }
    }

    private void registerBackDispatcher() {
        if (Build.VERSION.SDK_INT >= 33) {
            backCallback = this::handleBackNavigation;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,
                    backCallback);
        }
    }

    private void unregisterBackDispatcher() {
        if (Build.VERSION.SDK_INT >= 33 && backCallback != null) {
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);
            backCallback = null;
        }
    }

    private void handleBackNavigation() {
        WebView webView = getBridge() != null ? getBridge().getWebView() : null;
        if (webView == null) { finish(); return; }
        android.webkit.WebBackForwardList history = webView.copyBackForwardList();
        if (webView.canGoBack() && history.getCurrentIndex() > 0) { webView.goBack(); return; }
        finish();
    }

    @Override
    public void onBackPressed() {
        handleBackNavigation();
    }

    @Override
    public void onDestroy() {
        unregisterBackDispatcher();
        cleanupLocation();
        if (splashHandler != null) {
            splashHandler.removeCallbacksAndMessages(null);
            splashHandler = null;
        }
        splashReleaseRunnable = null;
        if (splashProgressAnimator != null) {
            splashProgressAnimator.cancel();
            splashProgressAnimator = null;
        }
        super.onDestroy();
    }

    private View createSplash() {
        FrameLayout box = new FrameLayout(this);
        GradientDrawable background = new GradientDrawable(
                GradientDrawable.Orientation.TL_BR,
                new int[]{Color.rgb(11, 46, 37), Color.rgb(18, 63, 49), Color.rgb(11, 46, 37)});
        box.setBackground(background);

        LinearLayout content = new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setGravity(Gravity.CENTER_HORIZONTAL);
        content.setPadding(dp(24), dp(28), dp(24), dp(28));
        FrameLayout.LayoutParams contentParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.CENTER);
        box.addView(content, contentParams);

        // Basmala, small and gold at the very top.
        TextView basmala = new TextView(this);
        basmala.setText("بِسْمِ اللَّهِ الرَّحْمَٰنِ الرَّحِيمِ");
        basmala.setTextColor(Color.rgb(232, 201, 90));
        basmala.setTextSize(15);
        basmala.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams basmalaParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        basmalaParams.bottomMargin = dp(22);
        content.addView(basmala, basmalaParams);

        int logoId = getResources().getIdentifier("icon", "drawable", getPackageName());
        if (logoId != 0) {
            // Soft gold radial glow behind a larger logo.
            FrameLayout logoWrap = new FrameLayout(this);
            LinearLayout.LayoutParams wrapParams = new LinearLayout.LayoutParams(dp(184), dp(184));
            wrapParams.gravity = Gravity.CENTER_HORIZONTAL;
            wrapParams.bottomMargin = dp(26);
            View glow = new View(this);
            GradientDrawable glowBg = new GradientDrawable();
            glowBg.setShape(GradientDrawable.OVAL);
            glowBg.setGradientType(GradientDrawable.RADIAL_GRADIENT);
            glowBg.setGradientCenter(0.5f, 0.5f);
            glowBg.setGradientRadius(dp(92));
            glowBg.setColors(new int[]{
                    Color.argb(120, 201, 162, 39),
                    Color.argb(45, 201, 162, 39),
                    Color.TRANSPARENT});
            glow.setBackground(glowBg);
            logoWrap.addView(glow, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT));
            ImageView logo = new ImageView(this);
            logo.setImageResource(logoId);
            logo.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            FrameLayout.LayoutParams logoParams = new FrameLayout.LayoutParams(dp(160), dp(160));
            logoParams.gravity = Gravity.CENTER;
            logoWrap.addView(logo, logoParams);
            content.addView(logoWrap, wrapParams);
        }

        TextView welcome = new TextView(this);
        welcome.setText("القرآن ومواقيت الصلاة");
        welcome.setTextColor(Color.rgb(232, 201, 90));
        welcome.setTextSize(14);
        welcome.setGravity(Gravity.CENTER);
        welcome.setTypeface(null, android.graphics.Typeface.BOLD);
        welcome.setPadding(dp(22), dp(11), dp(22), dp(11));
        GradientDrawable welcomeBackground = new GradientDrawable();
        welcomeBackground.setColor(Color.rgb(20, 58, 44));
        welcomeBackground.setStroke(dp(1), Color.argb(90, 201, 162, 39));
        welcomeBackground.setCornerRadius(dp(24));
        welcome.setBackground(welcomeBackground);
        content.addView(welcome, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout titleRow = new LinearLayout(this);
        titleRow.setOrientation(LinearLayout.HORIZONTAL);
        titleRow.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams titleRowParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleRowParams.topMargin = dp(22);
        content.addView(titleRow, titleRowParams);

        TextView title = new TextView(this);
        title.setText("أنا مسلم");
        title.setTextColor(Color.WHITE);
        title.setTextSize(38);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setGravity(Gravity.CENTER);
        titleRow.addView(title, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView syr = new TextView(this);
        syr.setText("SYR");
        syr.setTextColor(Color.rgb(232, 201, 90));
        syr.setTextSize(13);
        syr.setTypeface(null, android.graphics.Typeface.BOLD);
        syr.setGravity(Gravity.CENTER);
        syr.setLetterSpacing(0.35f);
        syr.setPadding(dp(8), dp(5), dp(8), dp(5));
        GradientDrawable syrBackground = new GradientDrawable();
        syrBackground.setColor(Color.TRANSPARENT);
        syrBackground.setStroke(dp(1), Color.argb(140, 201, 162, 39));
        syrBackground.setCornerRadius(dp(8));
        syr.setBackground(syrBackground);
        LinearLayout.LayoutParams syrParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        syrParams.setMarginStart(dp(10));
        syrParams.gravity = Gravity.CENTER_VERTICAL;
        titleRow.addView(syr, syrParams);

        TextView description = new TextView(this);
        description.setText("مصحفك ومواقيت صلاتك وأذكارك، مع أذان يصلك في وقته حتى والتطبيق مغلق.");
        description.setTextColor(Color.rgb(205, 220, 210));
        description.setTextSize(14);
        description.setGravity(Gravity.CENTER);
        description.setLineSpacing(0, 1.25f);
        LinearLayout.LayoutParams descriptionParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        descriptionParams.topMargin = dp(8);
        content.addView(description, descriptionParams);

        LinearLayout features = new LinearLayout(this);
        features.setOrientation(LinearLayout.HORIZONTAL);
        features.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams featuresParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        featuresParams.topMargin = dp(28);
        content.addView(features, featuresParams);
        addFeature(features, "القرآن الكريم", "☪");
        addFeature(features, "مواقيت الصلاة", "🕌");
        addFeature(features, "أذان في وقته", "🔔");

        ProgressBar progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setProgress(0);
        progress.setProgressTintList(android.content.res.ColorStateList.valueOf(Color.rgb(201, 162, 39)));
        // Determinate: 0 → 100% over the 3s the splash is shown.
        splashProgressAnimator = ValueAnimator.ofInt(0, 100);
        splashProgressAnimator.setDuration(3000L);
        splashProgressAnimator.addUpdateListener(animation ->
                progress.setProgress((Integer) animation.getAnimatedValue()));
        splashProgressAnimator.start();
        LinearLayout.LayoutParams progressParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(9));
        progressParams.topMargin = dp(34);
        content.addView(progress, progressParams);

        TextView status = new TextView(this);
        status.setText("●  يتم تجهيز التطبيق…");
        status.setTextColor(Color.rgb(232, 201, 90));
        status.setTextSize(13);
        status.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams statusParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        statusParams.topMargin = dp(15);
        content.addView(status, statusParams);
        return box;
    }

    private void addFeature(LinearLayout parent, String label, String symbol) {
        TextView feature = new TextView(this);
        feature.setText(symbol + "  " + label);
        feature.setTextColor(Color.rgb(220, 232, 224));
        feature.setTextSize(11);
        feature.setGravity(Gravity.CENTER);
        feature.setPadding(dp(9), dp(10), dp(9), dp(10));
        GradientDrawable featureBackground = new GradientDrawable();
        featureBackground.setColor(Color.rgb(16, 44, 34));
        featureBackground.setStroke(dp(1), Color.rgb(60, 90, 70));
        featureBackground.setCornerRadius(dp(22));
        feature.setBackground(featureBackground);
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        params.setMargins(dp(3), 0, dp(3), 0);
        parent.addView(feature, params);
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == NOTIF_REQUEST_CODE) return; /* nothing to do with the answer */
        if (requestCode != LOCATION_REQUEST_CODE) return;
        boolean granted = false;
        if (grantResults != null) {
            for (int r : grantResults) {
                if (r == PackageManager.PERMISSION_GRANTED) { granted = true; break; }
            }
        }
        if (granted) startLocationFetch();
        else reportLocationError("denied");
    }

    /* ---------- native location bridge ---------- */

    /* Entry point called from the website (AnaMuslim.requestLocation()).
       Runs on the JS thread, so everything below is posted to the UI thread. */
    private void requestLocationFlow() {
        if (locationInFlight) {
            if (SystemClock.uptimeMillis() - locationRequestStartedAt > LOCATION_STUCK_MS) {
                cleanupLocation(); /* previous request never settled: unstick */
            } else {
                return; /* one fetch at a time */
            }
        }
        locationRequestStartedAt = SystemClock.uptimeMillis();
        locationDelivered = false;
        locationInFlight = true;
        boolean fine = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        boolean coarse = ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION)
                == PackageManager.PERMISSION_GRANTED;
        if (!fine && !coarse) {
            /* One runtime request only — the outcome is reported in
               onRequestPermissionsResult; never loop the prompt. */
            ActivityCompat.requestPermissions(this,
                    new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION},
                    LOCATION_REQUEST_CODE);
            return;
        }
        startLocationFetch();
    }

    private void startLocationFetch() {
        LocationManager lm;
        try {
            lm = (LocationManager) getSystemService(Context.LOCATION_SERVICE);
        } catch (Exception e) {
            reportLocationError("unavailable");
            return;
        }
        if (lm == null) { reportLocationError("unavailable"); return; }
        locationManager = lm;
        boolean gpsOn = false, netOn = false;
        try { gpsOn = lm.isProviderEnabled(LocationManager.GPS_PROVIDER); } catch (Exception ignored) { }
        try { netOn = lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER); } catch (Exception ignored) { }
        if (!gpsOn && !netOn) { reportLocationError("disabled"); return; }
        /* Fast path: a fresh, accurate last-known fix — no waiting. */
        Location fresh = lastKnownLocation(lm, true);
        if (fresh != null) { deliverLocation(fresh); return; }
        /* Single fresh fix: GPS first (high accuracy), network as fallback.
           Whichever fires first wins — deliverLocation() guards duplicates. */
        locationListener = new LocationListener() {
            @Override public void onLocationChanged(Location location) { deliverLocation(location); }
            @Override public void onProviderEnabled(String provider) { }
            @Override public void onProviderDisabled(String provider) { }
        };
        try {
            if (gpsOn) lm.requestSingleUpdate(LocationManager.GPS_PROVIDER, locationListener, Looper.getMainLooper());
            if (netOn) lm.requestSingleUpdate(LocationManager.NETWORK_PROVIDER, locationListener, Looper.getMainLooper());
        } catch (SecurityException e) {
            reportLocationError("denied");
            return;
        } catch (Exception e) {
            reportLocationError("unavailable");
            return;
        }
        /* Timeout: fall back to any last-known fix, else report 'timeout'. */
        locationTimeoutHandler = new Handler(Looper.getMainLooper());
        locationTimeoutRunnable = () -> {
            Location stale = lastKnownLocation(lm, false);
            if (stale != null) deliverLocation(stale);
            else reportLocationError("timeout");
        };
        locationTimeoutHandler.postDelayed(locationTimeoutRunnable, LOCATION_TIMEOUT_MS);
    }

    /* Best last-known fix from GPS then network. When freshOnly, the fix
       must be under LOCATION_FRESH_MS old and carry an accuracy. The
       passive provider is included: a fix another app recently obtained
       (e.g. Maps) is often the fastest one available indoors. */
    private Location lastKnownLocation(LocationManager lm, boolean freshOnly) {
        Location best = null;
        for (String provider : new String[]{LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER}) {
            Location loc;
            try { loc = lm.getLastKnownLocation(provider); } catch (Exception e) { continue; }
            if (loc == null) continue;
            if (freshOnly && (!loc.hasAccuracy()
                    || System.currentTimeMillis() - loc.getTime() > LOCATION_FRESH_MS)) continue;
            if (best == null || loc.getTime() > best.getTime()) best = loc;
        }
        return best;
    }

    private void deliverLocation(Location loc) {
        if (loc == null || locationDelivered) return;
        locationDelivered = true;
        cleanupLocation();
        try {
            WebView webView = getBridge() != null ? getBridge().getWebView() : null;
            if (webView == null) return;
            final String js = "window.__anaLocation && window.__anaLocation("
                    + String.format(Locale.US, "%f", loc.getLatitude()) + ", "
                    + String.format(Locale.US, "%f", loc.getLongitude()) + ", "
                    + (loc.hasAccuracy() ? String.format(Locale.US, "%f", loc.getAccuracy()) : "-1") + ")";
            webView.post(() -> {
                try { webView.evaluateJavascript(js, null); } catch (Exception ignored) { }
            });
        } catch (Exception ignored) { }
    }

    private void reportLocationError(String reason) {
        if (locationDelivered) return;
        locationDelivered = true;
        cleanupLocation();
        try {
            WebView webView = getBridge() != null ? getBridge().getWebView() : null;
            if (webView == null) return;
            final String safe = reason == null ? "unavailable" : reason.replace("'", "");
            final String js = "window.__anaLocationError && window.__anaLocationError('" + safe + "')";
            webView.post(() -> {
                try { webView.evaluateJavascript(js, null); } catch (Exception ignored) { }
            });
        } catch (Exception ignored) { }
    }

    /* Remove location updates and the timeout; always called when a location
       request ends (success, error, timeout) or the activity is destroyed. */
    private void cleanupLocation() {
        locationInFlight = false;
        if (locationTimeoutHandler != null && locationTimeoutRunnable != null) {
            locationTimeoutHandler.removeCallbacks(locationTimeoutRunnable);
        }
        locationTimeoutHandler = null;
        locationTimeoutRunnable = null;
        if (locationManager != null && locationListener != null) {
            try { locationManager.removeUpdates(locationListener); } catch (Exception ignored) { }
        }
        locationListener = null;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void applyScreenCaptureProtection(boolean protectedScreen) {
        if (protectedScreen) {
            getWindow().setFlags(
                    android.view.WindowManager.LayoutParams.FLAG_SECURE,
                    android.view.WindowManager.LayoutParams.FLAG_SECURE);
        } else {
            getWindow().clearFlags(android.view.WindowManager.LayoutParams.FLAG_SECURE);
        }
    }

    private void releaseSplash() {
        runOnUiThread(() -> {
            if (released) return;
            if (splashProgressAnimator != null) {
                splashProgressAnimator.cancel();
                splashProgressAnimator = null;
            }
            if (splashHandler != null && splashReleaseRunnable != null) {
                splashHandler.removeCallbacks(splashReleaseRunnable);
            }
            released = true;
            if (host != null && splash != null) {
                final View gone = splash;
                splash = null;
                // Short fade, then remove the overlay.
                gone.animate().alpha(0f).setDuration(300).withEndAction(() -> {
                    if (host != null) host.removeView(gone);
                }).start();
            }
        });
    }

    private class AnaMuslimBridge {
        @JavascriptInterface
        public void webReady() {
            // The website has loaded: it can play the adhan itself while
            // the app is open (see isSiteHandlingAdhan()).
            siteReady = true;
            // The splash shows for a full 3s; ignore an early webReady() —
            // the timer releases it. A late one releases immediately.
            if (SystemClock.uptimeMillis() - splashStartedAt < 3000L) return;
            releaseSplash();
        }

        /**
         * Called by the website when it computes the next prayer time.
         * epochMillis: prayer time in ms since epoch. title: e.g. "حان موعد صلاة الفجر".
         * audioUrl: the adhan audio URL (downloaded to cache now, played from cache later).
         */
        @JavascriptInterface
        public void scheduleAdhan(long epochMillis, String title, String audioUrl) {
            try {
                AdhanScheduler.schedule(AnaMuslimMainActivity.this, epochMillis,
                        title == null ? "حان موعد الصلاة" : title,
                        audioUrl == null ? "" : audioUrl);
            } catch (Exception ignored) { }
        }

        @JavascriptInterface
        public void cancelAdhan() {
            try { AdhanScheduler.cancel(AnaMuslimMainActivity.this); } catch (Exception ignored) { }
        }

        /**
         * v1.4.0 — autonomous daily schedule. The website sends its prayer
         * settings as JSON (location, method, enabled prayers, adhan sound
         * + audio URLs, late-reminder and countdown toggles); the native
         * side stores them, computes all prayer times itself and arms one
         * exact alarm per prayer, rolling to the next day on its own. See
         * PrayerScheduler for the format and the double-playback rule.
         */
        @JavascriptInterface
        public void syncPrayerSettings(String json) {
            try { PrayerScheduler.syncFromJson(AnaMuslimMainActivity.this, json); } catch (Exception ignored) { }
        }

        /** v1.4.0 — true once the native daily scheduler owns the alarms. */
        @JavascriptInterface
        public boolean hasNativeSchedule() {
            try { return PrayerScheduler.isActive(AnaMuslimMainActivity.this); } catch (Exception e) { return false; }
        }

        /**
         * v1.4.0 — ask for the Android notification permission (Android 13+).
         * Plain notifications (e.g. the late-prayer reminder) are blocked
         * without it; the foreground-service notifications (adhan, countdown)
         * are exempt. No-op when already granted or on older Android.
         */
        @JavascriptInterface
        public void requestNotifications() {
            if (Build.VERSION.SDK_INT < 33) return;
            try {
                if (ContextCompat.checkSelfPermission(AnaMuslimMainActivity.this,
                        Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
                    ActivityCompat.requestPermissions(AnaMuslimMainActivity.this,
                            new String[]{Manifest.permission.POST_NOTIFICATIONS},
                            NOTIF_REQUEST_CODE);
                }
            } catch (Exception ignored) { }
        }

        /**
         * Native GPS location for the website: the WebView has no location
         * permission of its own, so navigator.geolocation cannot work inside
         * the app. Returns the device position via window.__anaLocation(lat,
         * lng, accuracy), or window.__anaLocationError(reason) with reason
         * one of 'denied' | 'disabled' | 'timeout' | 'unavailable'.
         * Uses LocationManager only (no Play Services).
         */
        @JavascriptInterface
        public void requestLocation() {
            runOnUiThread(() -> {
                try { requestLocationFlow(); }
                catch (Exception ignored) { reportLocationError("unavailable"); }
            });
        }

        /**
         * Native "Sign in with Google": opens the system Google account sheet
         * (Credential Manager) and returns the ID token to the website via
         * window.__anaGoogleToken(). Google blocks OAuth inside a WebView,
         * so the website's GIS button cannot work here on its own.
         */
        @JavascriptInterface
        public void googleSignIn() {
            try {
                WebView webView = getBridge() != null ? getBridge().getWebView() : null;
                if (webView == null) return;
                GoogleSignInHelper.signIn(AnaMuslimMainActivity.this, webView);
            } catch (Exception ignored) { }
        }

        @JavascriptInterface
        public void setScreenCaptureProtection(boolean protectedScreen) {
            runOnUiThread(() -> applyScreenCaptureProtection(protectedScreen));
        }

        @JavascriptInterface
        public void setScreenshotProtectionEnabled(boolean enabled) {
            runOnUiThread(() -> applyScreenCaptureProtection(enabled));
        }

        @JavascriptInterface
        public void setScreenCaptureAllowed(boolean allowed) {
            runOnUiThread(() -> applyScreenCaptureProtection(!allowed));
        }
    }

    /** SharedPreferences keys for the stored adhan alarm. */
    static SharedPreferences adhanPrefs(Context ctx) {
        return ctx.getSharedPreferences("ana_muslim_adhan", Context.MODE_PRIVATE);
    }
}
