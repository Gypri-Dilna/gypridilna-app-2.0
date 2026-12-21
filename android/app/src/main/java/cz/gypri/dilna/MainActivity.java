package cz.gypri.dilna;

import android.Manifest;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.util.Log;
import android.view.View;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.PermissionRequest;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.widget.Toast;
import androidx.core.app.ActivityCompat;
import androidx.core.splashscreen.SplashScreen;
import androidx.core.content.ContextCompat;
import com.getcapacitor.BridgeActivity;
import com.getcapacitor.BridgeWebViewClient;
import com.google.android.gms.auth.api.signin.GoogleSignIn;
import com.google.android.gms.auth.api.signin.GoogleSignInAccount;
import com.google.android.gms.auth.api.signin.GoogleSignInClient;
import com.google.android.gms.auth.api.signin.GoogleSignInOptions;
import com.google.android.gms.common.api.ApiException;
import com.google.android.gms.tasks.Task;

public class MainActivity extends BridgeActivity {
    private static final String TAG = "MainActivity";
    private static final int RC_SIGN_IN = 9001;
    private static final int RC_CAMERA_PERMISSION = 9002;
    private static final String DEFAULT_WEB_CLIENT_ID = "1012530250854-aa1at0dleklpc133vd0841l2g9jn9ne6.apps.googleusercontent.com";

    private GoogleSignInClient googleSignInClient;
    private boolean pendingQuickUnlock = false;
    private PermissionRequest pendingPermissionRequest = null;
    private boolean webViewConfigured = false;
    private volatile boolean firstPageLoaded = false;
    private volatile String currentPageUrl = null;
    private volatile String pendingScanCode = null;
    private final long createdAt = System.currentTimeMillis();
    private static final long MAX_SPLASH_MS = 4000;

    @Override
    public void onCreate(Bundle savedInstanceState) {
        SplashScreen splash = SplashScreen.installSplashScreen(this);
        // Keep the branded splash until the web app has rendered (max 4 s) instead of a blank screen.
        splash.setKeepOnScreenCondition(() -> !firstPageLoaded && System.currentTimeMillis() - createdAt < MAX_SPLASH_MS);

        Intent launch = getIntent();
        boolean routedNatively = routeNativeIntent(launch);
        if (routedNatively) {
            // Don't let Capacitor hand the same deep link to the web app as well.
            setIntent(new Intent(Intent.ACTION_MAIN));
        }
        super.onCreate(savedInstanceState);
        setupWebView();
        if (!routedNatively) checkAndTriggerQuickUnlock(getIntent());
        // Camera permission is NOT requested at launch any more. It is requested only when the
        // scanner page actually asks for the camera (see onPermissionRequest below), so opening
        // the app or using NFC unlock never shows an unrelated camera dialog.
    }

    @Override
    protected void onNewIntent(Intent intent) {
        if (routeNativeIntent(intent)) {
            super.onNewIntent(new Intent(Intent.ACTION_MAIN));
            return;
        }
        super.onNewIntent(intent);
        setIntent(intent);
        if (bridge != null) {
            bridge.onNewIntent(intent);
        }
        checkAndTriggerQuickUnlock(intent);
    }

    /**
     * Handles deep links that have a native screen:
     *   gypridilna://item?code=X  -> open item X in the web app (result of the native scanner)
     *   gypridilna://scan         -> native scanner
     *   gypridilna://unlock       -> native unlock sheet (when a native session exists)
     * Returns true when the intent was fully handled here.
     */
    private boolean routeNativeIntent(Intent intent) {
        if (intent == null || intent.getData() == null) return false;
        Uri data = intent.getData();
        if (!"gypridilna".equals(data.getScheme())) return false;
        String host = data.getHost() != null ? data.getHost() : "";

        if ("item".equals(host)) {
            String code = data.getQueryParameter("code");
            if (code != null && !code.isEmpty()) deliverScanCode(code);
            return true;
        }
        if ("scan".equals(host)) {
            startActivity(ScannerActivity.intent(this));
            return true;
        }
        if ((host.contains("unlock")) && NativeSession.isLoggedIn(this)) {
            startActivity(UnlockActivity.intent(this));
            return true;
        }
        return false;
    }

    /** Opens a scanned item in the web app, or queues it until the page is ready. */
    private void deliverScanCode(String code) {
        pendingScanCode = code;
        runOnUiThread(() -> {
            if (bridge == null || bridge.getWebView() == null || !firstPageLoaded) return;
            String js = "(function(){ if (typeof window.gypriOpenScannedCode === 'function') {" +
                    " window.gypriOpenScannedCode(" + org.json.JSONObject.quote(code) + "); return 'ok'; } return 'pending'; })();";
            bridge.getWebView().evaluateJavascript(js, value -> {
                if (value != null && value.contains("ok")) pendingScanCode = null;
            });
        });
    }

    @Override
    public void onResume() {
        super.onResume();
        setupWebView(); // no-op once configured
        UpdateManager.resumePendingInstall(this);
        if (firstPageLoaded) UpdateManager.checkInBackground(this);
        if (pendingQuickUnlock) {
            pendingQuickUnlock = false;
            triggerQuickUnlockInWebView();
        }
    }

    private void checkAndTriggerQuickUnlock(Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        String data = intent.getDataString();
        Log.d(TAG, "checkAndTriggerQuickUnlock -> action: " + action + ", data: " + data);

        boolean isUnlock = false;
        if (data != null && (data.contains("unlock") || data.contains("quick-unlock"))) {
            isUnlock = true;
        } else if ("android.nfc.action.NDEF_DISCOVERED".equals(action)) {
            isUnlock = true;
        }

        if (isUnlock) {
            pendingQuickUnlock = true;
            triggerQuickUnlockInWebView();
        }
    }

    private void triggerQuickUnlockInWebView() {
        runOnUiThread(() -> {
            if (bridge != null && bridge.getWebView() != null) {
                bridge.getWebView().evaluateJavascript(
                    "(function() {" +
                    "  if (typeof window.triggerQuickUnlock === 'function') {" +
                    "    window.triggerQuickUnlock();" +
                    "  } else {" +
                    "    window.dispatchEvent(new CustomEvent('gypri-quick-unlock'));" +
                    "  }" +
                    "})();",
                    null
                );
            }
        });
    }

    private void setupWebView() {
        if (webViewConfigured) return;
        if (bridge != null && bridge.getWebView() != null) {
            webViewConfigured = true;
            WebView webView = bridge.getWebView();
            // Capacitor always starts on our server (capacitor.config server.url).
            if (currentPageUrl == null) currentPageUrl = NativeSession.DEFAULT_SERVER_URL + "/";
            WebSettings settings = webView.getSettings();

            // Native feel: dark background (no white flash), no overscroll glow, no long-press buzz.
            webView.setBackgroundColor(Color.parseColor("#1B1F26"));
            webView.setOverScrollMode(View.OVER_SCROLL_NEVER);
            webView.setHapticFeedbackEnabled(false);

            // 1. Remove '; wv' from User-Agent
            String ua = settings.getUserAgentString();
            if (ua != null && ua.contains("; wv")) {
                settings.setUserAgentString(ua.replace("; wv", ""));
            }

            // 2. Enable settings
            settings.setSupportMultipleWindows(true);
            settings.setJavaScriptCanOpenWindowsAutomatically(true);
            settings.setDomStorageEnabled(true);
            settings.setDatabaseEnabled(true);

            // Cookies & Autofill
            CookieManager cookieManager = CookieManager.getInstance();
            cookieManager.setAcceptCookie(true);
            cookieManager.setAcceptThirdPartyCookies(webView, true);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                webView.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_YES);
            }

            // 3. Register Native Google Auth Interface into WebView JavaScript
            webView.addJavascriptInterface(new GoogleAuthInterface(), "AndroidGoogleAuth");
            webView.addJavascriptInterface(new GypriNativeInterface(), "GypriNative");

            // 4. WebChromeClient: Handle Google Sign-In popup & WebRTC/Camera permissions
            webView.setWebChromeClient(new WebChromeClient() {
                @Override
                public boolean onCreateWindow(WebView view, boolean isDialog, boolean isUserGesture, android.os.Message resultMsg) {
                    Log.d(TAG, "onCreateWindow intercepted -> launching native Google Sign-In bottom sheet");
                    startGoogleSignIn(DEFAULT_WEB_CLIENT_ID);
                    return false;
                }

                @Override
                public void onPermissionRequest(final PermissionRequest request) {
                    Log.d(TAG, "WebChromeClient onPermissionRequest for resources: " + java.util.Arrays.toString(request.getResources()));
                    MainActivity.this.runOnUiThread(() -> {
                        boolean needsCamera = false;
                        for (String r : request.getResources()) {
                            if (PermissionRequest.RESOURCE_VIDEO_CAPTURE.equals(r)) {
                                needsCamera = true;
                                break;
                            }
                        }

                        // The web app only ever needs the camera; anything else (microphone, protected
                        // media, MIDI) is denied instead of being granted blindly.
                        if (!needsCamera) {
                            request.deny();
                            return;
                        }

                        if (ContextCompat.checkSelfPermission(MainActivity.this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                            Log.d(TAG, "Camera permission already granted -> granting WebView request");
                            request.grant(new String[]{PermissionRequest.RESOURCE_VIDEO_CAPTURE});
                        } else {
                            Log.d(TAG, "Camera permission not granted -> requesting runtime permission");
                            if (pendingPermissionRequest != null && pendingPermissionRequest != request) {
                                pendingPermissionRequest.deny();
                            }
                            pendingPermissionRequest = request;
                            ActivityCompat.requestPermissions(MainActivity.this, new String[]{Manifest.permission.CAMERA}, RC_CAMERA_PERMISSION);
                        }
                    });
                }

                @Override
                public void onPermissionRequestCanceled(PermissionRequest request) {
                    super.onPermissionRequestCanceled(request);
                    if (pendingPermissionRequest == request) {
                        pendingPermissionRequest = null;
                    }
                }
            });

            // 5. Custom WebViewClient: Intercept all connection errors and load dark Gypri offline page
            settings.setAllowFileAccess(true);
            settings.setAllowContentAccess(true);
            webView.setWebViewClient(new BridgeWebViewClient(bridge) {
                @Override
                public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                    currentPageUrl = url;
                    super.onPageStarted(view, url, favicon);
                }

                @Override
                public void onPageFinished(WebView view, String url) {
                    super.onPageFinished(view, url);
                    currentPageUrl = url;
                    if (!firstPageLoaded) {
                        // Look for a new release once the app is on screen (throttled to every 6 h).
                        view.postDelayed(() -> UpdateManager.checkInBackground(MainActivity.this), 1500);
                    }
                    firstPageLoaded = true;
                    String code = pendingScanCode;
                    if (code != null) {
                        // Give React a moment to mount before handing over the scanned code.
                        view.postDelayed(() -> deliverScanCode(code), 600);
                    }
                }

                @Override
                public void onReceivedError(WebView view, WebResourceRequest request, WebResourceError error) {
                    if (request != null && request.isForMainFrame()) {
                        showOfflinePage(view);
                        return;
                    }
                    super.onReceivedError(view, request, error);
                }

                @Override
                public void onReceivedError(WebView view, int errorCode, String description, String failingUrl) {
                    showOfflinePage(view);
                }

                @Override
                public void onReceivedHttpError(WebView view, WebResourceRequest request, WebResourceResponse errorResponse) {
                    if (request != null && request.isForMainFrame() && errorResponse != null && errorResponse.getStatusCode() >= 500) {
                        showOfflinePage(view);
                        return;
                    }
                    super.onReceivedHttpError(view, request, errorResponse);
                }
            });
        }
    }

    private void showOfflinePage(WebView view) {
        runOnUiThread(() -> {
            Log.d(TAG, "Server connection failed -> loading custom dark offline page");
            if (view != null) {
                view.loadUrl("file:///android_asset/server_offline.html");
            }
        });
    }

    public class GoogleAuthInterface {
        @JavascriptInterface
        public void signInWithGoogle(String webClientId) {
            runOnUiThread(() -> {
                startGoogleSignIn(webClientId);
            });
        }

        @JavascriptInterface
        public void openAppSettings() {
            openAppDetailsSettings();
        }

        @JavascriptInterface
        public void closeApp() {
            runOnUiThread(() -> {
                finishAffinity();
            });
        }
    }

    /** True when the WebView currently shows our own server (bridge calls from other pages are ignored). */
    private boolean isTrustedPage() {
        String url = currentPageUrl;
        if (url == null) return false;
        try {
            Uri page = Uri.parse(url);
            Uri server = Uri.parse(NativeSession.DEFAULT_SERVER_URL);
            return "https".equals(page.getScheme()) && server.getHost() != null && server.getHost().equalsIgnoreCase(page.getHost());
        } catch (Exception e) {
            return false;
        }
    }

    private static String originOf(String url) {
        Uri u = Uri.parse(url);
        return u.getScheme() + "://" + u.getHost() + (u.getPort() > 0 ? ":" + u.getPort() : "");
    }

    /** Bridge used by the web app (window.GypriNative) to talk to the native screens. */
    public class GypriNativeInterface {
        @JavascriptInterface
        public void setSession(String token, String username) {
            if (!isTrustedPage() || token == null || token.isEmpty()) return;
            NativeSession.save(MainActivity.this, token, username, originOf(currentPageUrl));
        }

        @JavascriptInterface
        public void clearSession() {
            if (!isTrustedPage()) return;
            NativeSession.clear(MainActivity.this);
        }

        @JavascriptInterface
        public void openScanner() {
            if (!isTrustedPage()) return;
            runOnUiThread(() -> {
                startActivity(ScannerActivity.intent(MainActivity.this));
                overridePendingTransition(android.R.anim.fade_in, 0);
            });
        }

        @JavascriptInterface
        public String consumePendingScanCode() {
            if (!isTrustedPage()) return null;
            String code = pendingScanCode;
            pendingScanCode = null;
            return code;
        }

        @JavascriptInterface
        public void setPairedPcSession(String sessionId) {
            if (!isTrustedPage()) return;
            NativeSession.setPcSession(MainActivity.this, sessionId);
        }

        @JavascriptInterface
        public void setNfcUnlockEnabled(boolean enabled) {
            if (!isTrustedPage()) return;
            NativeSession.setNfcUnlockEnabled(MainActivity.this, enabled);
        }

        @JavascriptInterface
        public boolean canPinWidget() {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return false;
            AppWidgetManager mgr = getSystemService(AppWidgetManager.class);
            return mgr != null && mgr.isRequestPinAppWidgetSupported();
        }

        @JavascriptInterface
        public void pinWidget() {
            if (!isTrustedPage() || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return;
            runOnUiThread(() -> {
                AppWidgetManager mgr = getSystemService(AppWidgetManager.class);
                if (mgr != null && mgr.isRequestPinAppWidgetSupported()) {
                    mgr.requestPinAppWidget(new ComponentName(MainActivity.this, QuickActionsWidget.class), null, null);
                }
            });
        }

        @JavascriptInterface
        public void openAppSettings() {
            openAppDetailsSettings();
        }

        @JavascriptInterface
        public String getAppVersion() {
            return UpdateManager.currentVersionName(MainActivity.this);
        }

        @JavascriptInterface
        public void checkForUpdates() {
            if (!isTrustedPage()) return;
            runOnUiThread(() -> UpdateManager.checkNow(MainActivity.this));
        }
    }

    private void openAppDetailsSettings() {
        runOnUiThread(() -> {
            try {
                Intent intent = new Intent(android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS);
                intent.setData(Uri.fromParts("package", getPackageName(), null));
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(intent);
            } catch (Exception e) {
                Log.e(TAG, "Could not open app settings", e);
            }
        });
    }

    private void startGoogleSignIn(String webClientId) {
        String clientId = (webClientId != null && !webClientId.trim().isEmpty()) ? webClientId.trim() : DEFAULT_WEB_CLIENT_ID;

        try {
            GoogleSignInOptions gso = new GoogleSignInOptions.Builder(GoogleSignInOptions.DEFAULT_SIGN_IN)
                .requestIdToken(clientId)
                .requestEmail()
                .build();

            googleSignInClient = GoogleSignIn.getClient(MainActivity.this, gso);

            // Clear previous session cache so account picker always appears
            googleSignInClient.signOut().addOnCompleteListener(task -> {
                Intent signInIntent = googleSignInClient.getSignInIntent();
                startActivityForResult(signInIntent, RC_SIGN_IN);
            });
        } catch (Exception e) {
            Log.e(TAG, "Error initializing Google Sign-In", e);
            Toast.makeText(MainActivity.this, "Chyba inicializace Google Sign-In: " + e.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    @Override
    public void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);

        if (requestCode == RC_SIGN_IN) {
            Task<GoogleSignInAccount> task = GoogleSignIn.getSignedInAccountFromIntent(data);
            try {
                GoogleSignInAccount account = task.getResult(ApiException.class);
                if (account != null) {
                    String idToken = account.getIdToken();
                    String email = account.getEmail();
                    Log.d(TAG, "Native Google Sign-In SUCCESS for user: " + email);
                    if (idToken != null && !idToken.isEmpty()) {
                        deliverGoogleTokenToWebView(idToken, email);
                    } else {
                        Toast.makeText(this, "Google nevrátil ID token pro účet " + email, Toast.LENGTH_LONG).show();
                    }
                }
            } catch (ApiException e) {
                int code = e.getStatusCode();
                Log.e(TAG, "Native Google Sign-In failed with status code: " + code, e);
                if (code == 12501 || code == 12502) {
                    // User simply dismissed or canceled the account picker dialog
                    return;
                }
                String msg = "Chyba přihlášení Google (kód: " + code + ")";
                if (code == 10) {
                    msg = "Chyba konfigurace Google (kód 10): Zkontrolujte SHA-1 otisk certifikátu v Google Cloud Console.";
                } else if (code == 12500) {
                    msg = "Přihlášení přes Google na tomto zařízení selhalo (kód 12500). Aktualizujte Služby Google Play, nebo se přihlaste heslem.";
                }
                final String finalMsg = msg;
                runOnUiThread(() -> {
                    Toast.makeText(MainActivity.this, finalMsg, Toast.LENGTH_LONG).show();
                    if (bridge != null && bridge.getWebView() != null) {
                        bridge.getWebView().evaluateJavascript(
                            "if (window.handleGoogleError) { window.handleGoogleError('" + finalMsg.replace("'", "\\'") + "'); }",
                            null
                        );
                    }
                });
            }
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);

        if (requestCode == RC_CAMERA_PERMISSION) {
            if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) {
                Log.d(TAG, "Camera permission granted by user via native dialog");
                if (pendingPermissionRequest != null) {
                    runOnUiThread(() -> {
                        if (pendingPermissionRequest != null) {
                            pendingPermissionRequest.grant(new String[]{PermissionRequest.RESOURCE_VIDEO_CAPTURE});
                            pendingPermissionRequest = null;
                        }
                    });
                }
            } else {
                Log.w(TAG, "Camera permission denied by user via native dialog");
                if (pendingPermissionRequest != null) {
                    runOnUiThread(() -> {
                        if (pendingPermissionRequest != null) {
                            pendingPermissionRequest.deny();
                            pendingPermissionRequest = null;
                        }
                    });
                }
            }
        }
    }

    private void deliverGoogleTokenToWebView(String idToken, String email) {
        runOnUiThread(() -> {
            if (bridge != null && bridge.getWebView() != null) {
                // Execute self-contained asynchronous login flow directly inside the WebView
                String script = "(async function() {" +
                    "  const token = '" + idToken + "';" +
                    "  if (typeof window.handleGoogleCredential === 'function') {" +
                    "    window.handleGoogleCredential(token);" +
                    "    return;" +
                    "  }" +
                    "  try {" +
                    "    const res = await fetch('/api/google-login', {" +
                    "      method: 'POST'," +
                    "      headers: { 'Content-Type': 'application/json' }," +
                    "      body: JSON.stringify({ credential: token })" +
                    "    });" +
                    "    const data = await res.json();" +
                    "    if (res.ok && data.status === 'success' && data.token) {" +
                    "      localStorage.setItem('gypri_auth_token', data.token);" +
                    "      if (data.user) {" +
                    "        localStorage.setItem('savedUser', JSON.stringify(data.user));" +
                    "      }" +
                    "      window.location.reload();" +
                    "    } else {" +
                    "      alert(data.detail || data.message || 'E-mail není autorizován pro žádného uživatele systému.');" +
                    "    }" +
                    "  } catch(err) {" +
                    "    alert('Chyba komunikace se serverem: ' + err);" +
                    "  }" +
                    "})();";
                bridge.getWebView().evaluateJavascript(script, null);
            }
        });
    }
}
