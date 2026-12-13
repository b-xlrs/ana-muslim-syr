package com.syr.anamuslim;

import android.app.Activity;
import android.os.CancellationSignal;
import android.webkit.WebView;

import androidx.credentials.CredentialManager;
import androidx.credentials.CredentialManagerCallback;
import androidx.credentials.GetCredentialRequest;
import androidx.credentials.GetCredentialResponse;
import androidx.credentials.exceptions.GetCredentialException;

import com.google.android.libraries.identity.googleid.GetGoogleIdOption;
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential;

import java.util.concurrent.Executor;

/**
 * Native "Sign in with Google" for «أنا مسلم SYR».
 *
 * Google blocks OAuth sign-in inside a WebView, so the website cannot use
 * Google Identity Services here. Instead the app opens the system Google
 * account sheet (Credential Manager) and returns the Google ID token (JWT)
 * to the website through window.__anaGoogleToken(), which decodes it exactly
 * like the web GIS callback does. A cancelled sheet calls
 * window.__anaGoogleError('') and the website stays silent.
 *
 * Requires the same Web OAuth client ID as the website, plus an Android
 * OAuth client registered for this app (package com.syr.anamuslim, release
 * keystore SHA-1) in the same Google Cloud project — otherwise Google
 * rejects the request.
 */
public class GoogleSignInHelper {
    // Same Web OAuth client ID as the website (js/app.js GOOGLE_CLIENT_ID).
    private static final String WEB_CLIENT_ID =
            "124871052169-t1q5cfaln855act6btprksv24bbvgllm.apps.googleusercontent.com";

    public static void signIn(final Activity activity, final WebView webView) {
        try {
            GetGoogleIdOption option = new GetGoogleIdOption.Builder()
                    .setFilterByAuthorizedAccounts(false)
                    .setServerClientId(WEB_CLIENT_ID)
                    .setAutoSelectEnabled(false)
                    .build();
            GetCredentialRequest request = new GetCredentialRequest.Builder()
                    .addCredentialOption(option)
                    .build();
            CredentialManager cm = CredentialManager.create(activity);
            CancellationSignal signal = new CancellationSignal();
            Executor exec = activity.getMainExecutor();
            cm.getCredentialAsync(request, activity, signal, exec,
                    new CredentialManagerCallback<GetCredentialResponse, GetCredentialException>() {
                        @Override
                        public void onResult(GetCredentialResponse response) {
                            try {
                                GoogleIdTokenCredential cred = GoogleIdTokenCredential.createFrom(
                                        response.getCredential().getData());
                                postToken(webView, cred.getIdToken());
                            } catch (Exception e) {
                                postError(webView, "تعذّر قراءة بيانات الحساب");
                            }
                        }

                        @Override
                        public void onError(GetCredentialException e) {
                            // User cancelled the sheet, or no Google account on the device.
                            postError(webView, "");
                        }
                    });
        } catch (Exception e) {
            postError(webView, "تعذّر فتح تسجيل الدخول");
        }
    }

    private static void postToken(final WebView webView, final String token) {
        if (webView == null || token == null) return;
        // A JWT only contains base64url characters and dots, so it is safe to embed.
        final String js = "window.__anaGoogleToken && window.__anaGoogleToken('" + token + "')";
        webView.post(() -> webView.evaluateJavascript(js, null));
    }

    private static void postError(final WebView webView, final String message) {
        if (webView == null) return;
        final String msg = message == null ? "" : message.replace("'", "");
        final String js = "window.__anaGoogleError && window.__anaGoogleError('" + msg + "')";
        webView.post(() -> webView.evaluateJavascript(js, null));
    }
}
