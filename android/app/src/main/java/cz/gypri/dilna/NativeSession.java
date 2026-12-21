package cz.gypri.dilna;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Login session shared between the web app and the native screens (unlock, scanner, widget, tile).
 *
 * The web app pushes its token here after login / token verification (GypriNative.setSession) and
 * clears it on logout, so the native screens can call the API without loading the WebView.
 * Nothing here is readable back from JavaScript.
 */
public final class NativeSession {
    public static final String DEFAULT_SERVER_URL = "https://access.gypridilna.cz";

    private static final String PREFS = "gypri_native_session";
    private static final String KEY_TOKEN = "token";
    private static final String KEY_USERNAME = "username";
    private static final String KEY_SERVER = "server_url";
    private static final String KEY_PC_SESSION = "pc_session";
    private static final String KEY_SCAN_MODE = "scan_mode";
    private static final String KEY_NFC_ENABLED = "nfc_unlock_enabled";

    private static final ExecutorService EXECUTOR = Executors.newCachedThreadPool();

    private NativeSession() {}

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    // --- Session -------------------------------------------------------------------------------

    public static void save(Context ctx, String token, String username, String serverUrl) {
        SharedPreferences.Editor e = prefs(ctx).edit();
        e.putString(KEY_TOKEN, token);
        e.putString(KEY_USERNAME, username);
        if (serverUrl != null && serverUrl.startsWith("https://")) {
            e.putString(KEY_SERVER, serverUrl.replaceAll("/+$", ""));
        }
        e.apply();
    }

    public static void clear(Context ctx) {
        prefs(ctx).edit().remove(KEY_TOKEN).remove(KEY_USERNAME).apply();
    }

    public static String token(Context ctx) { return prefs(ctx).getString(KEY_TOKEN, null); }
    public static String username(Context ctx) { return prefs(ctx).getString(KEY_USERNAME, null); }
    public static boolean isLoggedIn(Context ctx) {
        String t = token(ctx);
        return t != null && !t.isEmpty();
    }
    public static String serverUrl(Context ctx) { return prefs(ctx).getString(KEY_SERVER, DEFAULT_SERVER_URL); }

    // --- Scanner state -------------------------------------------------------------------------

    public static String pcSession(Context ctx) { return prefs(ctx).getString(KEY_PC_SESSION, null); }
    public static void setPcSession(Context ctx, String id) {
        if (id == null || id.trim().isEmpty()) prefs(ctx).edit().remove(KEY_PC_SESSION).apply();
        else prefs(ctx).edit().putString(KEY_PC_SESSION, id.trim()).apply();
    }
    public static boolean isPcMode(Context ctx) { return "pc".equals(prefs(ctx).getString(KEY_SCAN_MODE, "local")); }
    public static void setPcMode(Context ctx, boolean pc) { prefs(ctx).edit().putString(KEY_SCAN_MODE, pc ? "pc" : "local").apply(); }

    // --- Preferences mirrored from the web app -------------------------------------------------

    public static boolean isNfcUnlockEnabled(Context ctx) { return prefs(ctx).getBoolean(KEY_NFC_ENABLED, true); }
    public static void setNfcUnlockEnabled(Context ctx, boolean enabled) { prefs(ctx).edit().putBoolean(KEY_NFC_ENABLED, enabled).apply(); }

    // --- HTTP ----------------------------------------------------------------------------------

    public static final class Result {
        public final int status;       // HTTP status, or -1 for a network error
        public final JSONObject json;  // parsed body (never null)

        Result(int status, JSONObject json) {
            this.status = status;
            this.json = json != null ? json : new JSONObject();
        }

        public boolean ok() { return status >= 200 && status < 300; }
        public boolean unauthorized() { return status == 401; }
        public boolean networkError() { return status == -1; }

        /** Server-provided error message, if any. */
        public String message(String fallback) {
            String m = json.optString("message", "");
            if (m.isEmpty()) m = json.optString("detail", "");
            if (m.isEmpty()) m = json.optString("error", "");
            return m.isEmpty() ? fallback : m;
        }
    }

    public interface Callback { void done(Result result); }

    /** Runs a request on a background thread; callback is also called on that thread. */
    public static void requestAsync(Context ctx, String method, String path, JSONObject body, boolean auth, Callback cb) {
        final Context app = ctx.getApplicationContext();
        EXECUTOR.execute(() -> {
            Result r = request(app, method, path, body, auth);
            if (cb != null) cb.done(r);
        });
    }

    public static Result request(Context ctx, String method, String path, JSONObject body, boolean auth) {
        HttpURLConnection conn = null;
        try {
            URL url = new URL(serverUrl(ctx) + path);
            conn = (HttpURLConnection) url.openConnection();
            conn.setRequestMethod(method);
            conn.setConnectTimeout(6000);
            conn.setReadTimeout(8000);
            conn.setRequestProperty("Accept", "application/json");
            if (auth) {
                String token = token(ctx);
                if (token != null) conn.setRequestProperty("Authorization", "Bearer " + token);
            }
            if (body != null) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json");
                byte[] bytes = body.toString().getBytes(StandardCharsets.UTF_8);
                try (OutputStream os = conn.getOutputStream()) { os.write(bytes); }
            }
            int status = conn.getResponseCode();
            InputStream is = status >= 400 ? conn.getErrorStream() : conn.getInputStream();
            JSONObject json = null;
            if (is != null) {
                try (InputStream in = is) {
                    ByteArrayOutputStream buf = new ByteArrayOutputStream();
                    byte[] chunk = new byte[4096];
                    int n;
                    while ((n = in.read(chunk)) != -1) buf.write(chunk, 0, n);
                    String text = buf.toString("UTF-8").trim();
                    if (text.startsWith("{")) json = new JSONObject(text);
                } catch (Exception ignored) {}
            }
            if (status == 401 && auth) clear(ctx); // expired / revoked token
            return new Result(status, json);
        } catch (Exception e) {
            return new Result(-1, null);
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    public static String encodePath(String segment) {
        try {
            return URLEncoder.encode(segment, "UTF-8").replace("+", "%20");
        } catch (Exception e) {
            return segment;
        }
    }
}
