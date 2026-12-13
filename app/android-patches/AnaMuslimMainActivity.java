package com.syr.anamuslim;

import android.animation.ValueAnimator;
import android.app.AlarmManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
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

import com.getcapacitor.BridgeActivity;

/**
 * Main Capacitor activity for «أنا مسلم SYR».
 * Loads https://b-xlrs.github.io/-/#/more in a WebView.
 *
 * The native splash overlay is dismissed ONLY when the loaded website calls
 * AnaMuslim.webReady() — there is no timeout fallback by design, so the
 * website must call it on load (the local public/index.html has a 7s
 * fallback for the offline page only).
 *
 * The JS bridge also exposes scheduleAdhan(), which sets an exact
 * AlarmManager alarm that fires even when the app is fully closed; the
 * alarm starts AdhanService, a foreground service that plays the adhan.
 */
public class AnaMuslimMainActivity extends BridgeActivity {
    private ViewGroup host;
    private View splash;
    private boolean released;
    private ValueAnimator splashProgressAnimator;
    private android.window.OnBackInvokedCallback backCallback;

    @Override
    public void onCreate(Bundle state) {
        super.onCreate(state);
        registerBackDispatcher();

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
            // Kept until the website calls AnaMuslim.webReady(). No timeout by design.
        } catch (Exception ignored) {
            splash = null;
        }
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

        int logoId = getResources().getIdentifier("icon", "drawable", getPackageName());
        if (logoId != 0) {
            ImageView logo = new ImageView(this);
            logo.setImageResource(logoId);
            logo.setScaleType(ImageView.ScaleType.CENTER_INSIDE);
            LinearLayout.LayoutParams logoParams = new LinearLayout.LayoutParams(dp(132), dp(132));
            logoParams.gravity = Gravity.CENTER_HORIZONTAL;
            logoParams.bottomMargin = dp(28);
            content.addView(logo, logoParams);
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
        welcomeBackground.setCornerRadius(dp(24));
        welcome.setBackground(welcomeBackground);
        content.addView(welcome, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        TextView title = new TextView(this);
        title.setText("أنا مسلم");
        title.setTextColor(Color.WHITE);
        title.setTextSize(38);
        title.setTypeface(null, android.graphics.Typeface.BOLD);
        title.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams titleParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        titleParams.topMargin = dp(22);
        content.addView(title, titleParams);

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
        progress.setProgress(60);
        progress.setProgressTintList(android.content.res.ColorStateList.valueOf(Color.rgb(201, 162, 39)));
        splashProgressAnimator = ValueAnimator.ofInt(24, 92);
        splashProgressAnimator.setDuration(1400L);
        splashProgressAnimator.setRepeatCount(ValueAnimator.INFINITE);
        splashProgressAnimator.setRepeatMode(ValueAnimator.REVERSE);
        splashProgressAnimator.addUpdateListener(animation ->
                progress.setProgress((Integer) animation.getAnimatedValue()));
        splashProgressAnimator.start();
        LinearLayout.LayoutParams progressParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, dp(9));
        progressParams.topMargin = dp(34);
        content.addView(progress, progressParams);

        TextView status = new TextView(this);
        status.setText("●  يتم تجهيز التطبيق");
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
            released = true;
            if (host != null && splash != null) {
                host.removeView(splash);
                splash = null;
            }
        });
    }

    private class AnaMuslimBridge {
        @JavascriptInterface
        public void webReady() {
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
