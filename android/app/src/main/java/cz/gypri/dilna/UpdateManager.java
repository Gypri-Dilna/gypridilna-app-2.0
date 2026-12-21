package cz.gypri.dilna;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.ProgressBar;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.LinearLayout;

import androidx.appcompat.app.AlertDialog;
import androidx.core.content.FileProvider;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Checks GitHub Releases for a newer APK, downloads it inside the app and hands it to the
 * Android installer. The download is verified against the SHA-256 GitHub publishes for the
 * file (and its size), so a corrupted download is never offered for installation; it is
 * downloaded again instead.
 */
public final class UpdateManager {
    private static final String LATEST_RELEASE_URL =
            "https://api.github.com/repos/Gypri-Dilna/gypridilna-app-2.0/releases/latest";
    private static final String PREFS = "gypri_updates";
    private static final String KEY_LAST_CHECK = "last_check";
    private static final String KEY_SKIPPED = "skipped_version_code";
    private static final long CHECK_INTERVAL_MS = 6L * 60 * 60 * 1000; // at most every 6 hours
    private static final int MAX_DOWNLOAD_ATTEMPTS = 2;

    private static final ExecutorService EXECUTOR = Executors.newSingleThreadExecutor();
    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static boolean running = false;
    private static File pendingInstall = null;

    private UpdateManager() {}

    /** Release info parsed from GitHub. */
    static final class Release {
        String versionName;
        long versionCode;
        String apkUrl;
        long apkSize;
        String sha256; // lowercase hex, may be null for old releases
        String notes;
    }

    // --- Public API ----------------------------------------------------------------------------

    /** Background check on app start / resume (throttled, silent when up to date). */
    public static void checkInBackground(Activity activity) {
        SharedPreferences p = prefs(activity);
        long now = System.currentTimeMillis();
        if (now - p.getLong(KEY_LAST_CHECK, 0) < CHECK_INTERVAL_MS) return;
        p.edit().putLong(KEY_LAST_CHECK, now).apply();
        check(activity, false);
    }

    /** Manual check from the settings screen: always reports the result. */
    public static void checkNow(Activity activity) {
        check(activity, true);
    }

    /** Called from onResume: continue an install that waited for the "unknown apps" permission. */
    public static void resumePendingInstall(Activity activity) {
        if (pendingInstall != null && pendingInstall.exists() && canInstall(activity)) {
            File f = pendingInstall;
            pendingInstall = null;
            launchInstaller(activity, f);
        }
    }

    public static String currentVersionName(Context ctx) {
        try {
            return ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "?";
        }
    }

    // --- Check ---------------------------------------------------------------------------------

    private static void check(Activity activity, boolean manual) {
        if (running) return;
        running = true;
        EXECUTOR.execute(() -> {
            Release r = fetchLatest();
            MAIN.post(() -> {
                running = false;
                if (activity.isFinishing()) return;
                long current = currentVersionCode(activity);
                if (r == null) {
                    if (manual) toast(activity, "Nepodařilo se ověřit aktualizace. Zkontrolujte připojení.");
                    return;
                }
                if (r.versionCode <= current || r.apkUrl == null) {
                    if (manual) toast(activity, "Máte nejnovější verzi (" + currentVersionName(activity) + ").");
                    return;
                }
                if (!manual && prefs(activity).getLong(KEY_SKIPPED, 0) == r.versionCode) return;
                offer(activity, r);
            });
        });
    }

    private static Release fetchLatest() {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(LATEST_RELEASE_URL).openConnection();
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(10000);
            conn.setRequestProperty("Accept", "application/vnd.github+json");
            conn.setRequestProperty("User-Agent", "GypriDilna-Android");
            if (conn.getResponseCode() != 200) return null;
            JSONObject json;
            try (InputStream in = conn.getInputStream()) {
                ByteArrayOutputStream buf = new ByteArrayOutputStream();
                byte[] chunk = new byte[8192];
                int n;
                while ((n = in.read(chunk)) != -1) buf.write(chunk, 0, n);
                json = new JSONObject(buf.toString("UTF-8"));
            }
            Release r = new Release();
            r.versionName = json.optString("tag_name", "").replaceFirst("^v", "");
            r.versionCode = versionCodeFromName(r.versionName);
            r.notes = json.optString("body", "");
            JSONArray assets = json.optJSONArray("assets");
            if (assets != null) {
                for (int i = 0; i < assets.length(); i++) {
                    JSONObject a = assets.getJSONObject(i);
                    if (a.optString("name").endsWith(".apk")) {
                        r.apkUrl = a.optString("browser_download_url", null);
                        r.apkSize = a.optLong("size", -1);
                        String digest = a.optString("digest", "");
                        if (digest.startsWith("sha256:")) r.sha256 = digest.substring(7).toLowerCase(Locale.ROOT);
                        break;
                    }
                }
            }
            return r.versionCode > 0 ? r : null;
        } catch (Exception e) {
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    /** Same scheme as the release workflow: 1.2.3 -> 10203. */
    static long versionCodeFromName(String name) {
        Matcher m = Pattern.compile("^(\\d+)\\.(\\d+)(?:\\.(\\d+))?$").matcher(name);
        if (!m.matches()) return -1;
        long major = Long.parseLong(m.group(1));
        long minor = Long.parseLong(m.group(2));
        long patch = m.group(3) != null ? Long.parseLong(m.group(3)) : 0;
        return major * 10000 + minor * 100 + patch;
    }

    @SuppressWarnings("deprecation")
    private static long currentVersionCode(Context ctx) {
        try {
            PackageInfo info = ctx.getPackageManager().getPackageInfo(ctx.getPackageName(), 0);
            return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
        } catch (Exception e) {
            return Long.MAX_VALUE;
        }
    }

    // --- UI ------------------------------------------------------------------------------------

    private static void offer(Activity activity, Release r) {
        String notes = r.notes == null ? "" : r.notes.trim();
        if (notes.length() > 500) notes = notes.substring(0, 500) + "…";
        String msg = "Je k dispozici verze " + r.versionName + " (máte " + currentVersionName(activity) + ")."
                + (r.apkSize > 0 ? "\nVelikost: " + (r.apkSize / (1024 * 1024)) + " MB" : "")
                + (notes.isEmpty() ? "" : "\n\n" + notes);
        new AlertDialog.Builder(activity)
                .setTitle("Nová verze aplikace")
                .setMessage(msg)
                .setPositiveButton("Aktualizovat", (d, w) -> download(activity, r))
                .setNegativeButton("Později", null)
                .setNeutralButton("Přeskočit", (d, w) -> prefs(activity).edit().putLong(KEY_SKIPPED, r.versionCode).apply())
                .show();
    }

    private static void download(Activity activity, Release r) {
        int pad = (int) (24 * activity.getResources().getDisplayMetrics().density);
        LinearLayout box = new LinearLayout(activity);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(pad, pad / 2, pad, 0);
        ProgressBar bar = new ProgressBar(activity, null, android.R.attr.progressBarStyleHorizontal);
        bar.setMax(1000);
        TextView label = new TextView(activity);
        label.setText("Stahuji…");
        label.setPadding(0, pad / 3, 0, 0);
        box.addView(bar);
        box.addView(label);

        AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle("Aktualizace " + r.versionName)
                .setView(box)
                .setCancelable(false)
                .show();

        EXECUTOR.execute(() -> {
            File dir = new File(activity.getCacheDir(), "updates");
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
            File[] old = dir.listFiles();
            if (old != null) for (File f : old) //noinspection ResultOfMethodCallIgnored
                f.delete();
            File target = new File(dir, "gypri-dilna-" + r.versionName + ".apk");

            String error = null;
            for (int attempt = 1; attempt <= MAX_DOWNLOAD_ATTEMPTS; attempt++) {
                final int a = attempt;
                MAIN.post(() -> label.setText(a == 1 ? "Stahuji…" : "Soubor byl poškozený, stahuji znovu…"));
                error = downloadVerified(r, target, (done, total) -> MAIN.post(() -> {
                    if (total > 0) bar.setProgress((int) (done * 1000 / total));
                    label.setText(String.format(Locale.ROOT, "%.1f / %.1f MB", done / 1048576.0, Math.max(total, 0) / 1048576.0));
                }));
                if (error == null) break;
            }
            final String finalError = error;
            MAIN.post(() -> {
                dialog.dismiss();
                if (activity.isFinishing()) return;
                if (finalError != null) {
                    //noinspection ResultOfMethodCallIgnored
                    target.delete();
                    new AlertDialog.Builder(activity)
                            .setTitle("Aktualizace se nezdařila")
                            .setMessage(finalError)
                            .setPositiveButton("Zkusit znovu", (d, w) -> download(activity, r))
                            .setNegativeButton("Zavřít", null)
                            .show();
                    return;
                }
                install(activity, target);
            });
        });
    }

    private interface Progress { void update(long done, long total); }

    /** Downloads to {@code target}; returns null on success or a user-facing error. */
    private static String downloadVerified(Release r, File target, Progress progress) {
        HttpURLConnection conn = null;
        try {
            conn = (HttpURLConnection) new URL(r.apkUrl).openConnection();
            conn.setConnectTimeout(10000);
            conn.setReadTimeout(20000);
            conn.setRequestProperty("User-Agent", "GypriDilna-Android");
            conn.setInstanceFollowRedirects(true);
            if (conn.getResponseCode() != 200) return "Server vrátil chybu " + conn.getResponseCode() + ".";
            long total = r.apkSize > 0 ? r.apkSize : conn.getContentLength();
            MessageDigest sha = MessageDigest.getInstance("SHA-256");
            long done = 0, lastReport = 0;
            try (InputStream in = conn.getInputStream(); FileOutputStream out = new FileOutputStream(target)) {
                byte[] buf = new byte[64 * 1024];
                int n;
                while ((n = in.read(buf)) != -1) {
                    out.write(buf, 0, n);
                    sha.update(buf, 0, n);
                    done += n;
                    if (done - lastReport > 256 * 1024) { lastReport = done; progress.update(done, total); }
                }
                out.getFD().sync();
            }
            progress.update(done, total);
            if (r.apkSize > 0 && done != r.apkSize) return "Stažený soubor má špatnou velikost.";
            if (r.sha256 != null) {
                StringBuilder hex = new StringBuilder();
                for (byte b : sha.digest()) hex.append(String.format("%02x", b));
                if (!hex.toString().equals(r.sha256)) return "Stažený soubor je poškozený (kontrolní součet nesouhlasí).";
            }
            return null;
        } catch (Exception e) {
            return "Stahování se přerušilo. Zkontrolujte připojení k internetu.";
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    // --- Install -------------------------------------------------------------------------------

    private static boolean canInstall(Context ctx) {
        return Build.VERSION.SDK_INT < 26 || ctx.getPackageManager().canRequestPackageInstalls();
    }

    private static void install(Activity activity, File apk) {
        if (!canInstall(activity)) {
            pendingInstall = apk;
            new AlertDialog.Builder(activity)
                    .setTitle("Povolit instalaci")
                    .setMessage("Pro instalaci aktualizace povolte aplikaci Gypri Dílna instalovat aplikace. Pak se vraťte zpět.")
                    .setPositiveButton("Otevřít nastavení", (d, w) -> {
                        Intent i = new Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                                Uri.parse("package:" + activity.getPackageName()));
                        activity.startActivity(i);
                    })
                    .setNegativeButton("Zrušit", (d, w) -> pendingInstall = null)
                    .show();
            return;
        }
        launchInstaller(activity, apk);
    }

    private static void launchInstaller(Activity activity, File apk) {
        try {
            Uri uri = FileProvider.getUriForFile(activity, activity.getPackageName() + ".fileprovider", apk);
            Intent i = new Intent(Intent.ACTION_VIEW);
            i.setDataAndType(uri, "application/vnd.android.package-archive");
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
            activity.startActivity(i);
        } catch (Exception e) {
            toast(activity, "Instalaci se nepodařilo spustit.");
        }
    }

    // --- Helpers -------------------------------------------------------------------------------

    private static SharedPreferences prefs(Context ctx) {
        return ctx.getApplicationContext().getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private static void toast(Context ctx, String msg) {
        Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show();
    }
}
