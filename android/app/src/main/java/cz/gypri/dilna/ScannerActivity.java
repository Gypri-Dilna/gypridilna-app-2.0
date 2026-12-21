package cz.gypri.dilna;

import android.Manifest;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.RectF;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.provider.Settings;
import android.view.View;
import android.view.WindowManager;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.appcompat.app.AppCompatActivity;
import androidx.camera.core.ZoomState;
import androidx.camera.mlkit.vision.MlKitAnalyzer;
import androidx.camera.view.CameraController;
import androidx.camera.view.LifecycleCameraController;
import androidx.camera.view.PreviewView;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;

import com.google.mlkit.vision.barcode.BarcodeScanner;
import com.google.mlkit.vision.barcode.BarcodeScannerOptions;
import com.google.mlkit.vision.barcode.BarcodeScanning;
import com.google.mlkit.vision.barcode.common.Barcode;

import org.json.JSONObject;

import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * Native QR scanner (CameraX + ML Kit). Opens in well under a second, focuses continuously and
 * supports pinch-to-zoom, tap-to-focus and the torch.
 *
 * "Na telefonu" mode: the first known code closes the scanner and opens the item in the app.
 * "Do PC" mode: scans are sent to the paired PC continuously; scanning the PC's PAIR: code pairs it.
 */
public class ScannerActivity extends AppCompatActivity {
    private static final int RC_CAMERA = 9101;
    private static final long SAME_CODE_COOLDOWN_MS = 3000;
    private static final long RESULT_CARD_MS = 2600;
    private static final long PING_INTERVAL_MS = 2000;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private ExecutorService analysisExecutor;
    private LifecycleCameraController controller;
    private BarcodeScanner barcodeScanner;

    private PreviewView preview;
    private ScannerOverlayView overlay;
    private ImageView torchButton;
    private View resultCard;
    private View resultCircle;
    private ImageView resultIcon;
    private TextView resultTitle;
    private TextView resultSub;
    private TextView hint;
    private TextView unpair;
    private TextView modeLocal;
    private TextView modePc;
    private View permissionPanel;

    private volatile boolean busy = false;
    private String lastCode = null;
    private long lastCodeAt = 0;
    private boolean torchOn = false;
    private boolean cameraStarted = false;
    private boolean resumed = false;

    public static Intent intent(Context ctx) {
        Intent i = new Intent(ctx, ScannerActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return i;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        setContentView(R.layout.activity_scanner);

        preview = findViewById(R.id.scanner_preview);
        overlay = findViewById(R.id.scanner_overlay);
        torchButton = findViewById(R.id.scanner_torch);
        resultCard = findViewById(R.id.scanner_result);
        resultCircle = findViewById(R.id.scanner_result_circle);
        resultIcon = findViewById(R.id.scanner_result_icon);
        resultTitle = findViewById(R.id.scanner_result_title);
        resultSub = findViewById(R.id.scanner_result_sub);
        hint = findViewById(R.id.scanner_hint);
        unpair = findViewById(R.id.scanner_unpair);
        modeLocal = findViewById(R.id.scanner_mode_local);
        modePc = findViewById(R.id.scanner_mode_pc);
        permissionPanel = findViewById(R.id.scanner_permission);

        View top = findViewById(R.id.scanner_top);
        View bottom = findViewById(R.id.scanner_bottom);
        final int topPad = top.getPaddingTop();
        final int bottomPad = bottom.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(findViewById(android.R.id.content), (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            top.setPadding(top.getPaddingLeft(), topPad + bars.top, top.getPaddingRight(), top.getPaddingBottom());
            bottom.setPadding(bottom.getPaddingLeft(), bottom.getPaddingTop(), bottom.getPaddingRight(), bottomPad + bars.bottom);
            return insets;
        });

        findViewById(R.id.scanner_close).setOnClickListener(v -> finish());
        findViewById(R.id.scanner_permission_close).setOnClickListener(v -> finish());
        torchButton.setOnClickListener(v -> toggleTorch());
        modeLocal.setOnClickListener(v -> setMode(false));
        modePc.setOnClickListener(v -> setMode(true));
        unpair.setOnClickListener(v -> {
            sendDisconnect();
            NativeSession.setPcSession(this, null);
            renderMode();
        });

        renderMode();

        if (!NativeSession.isLoggedIn(this)) {
            // Lookups need a login; send the user to the app to sign in.
            openMainActivity(null);
            return;
        }

        if (hasCameraPermission()) {
            startCamera();
        } else {
            ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.CAMERA}, RC_CAMERA);
        }
    }

    // --- Camera --------------------------------------------------------------------------------

    private boolean hasCameraPermission() {
        return ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED;
    }

    private void startCamera() {
        if (cameraStarted) return;
        cameraStarted = true;
        permissionPanel.setVisibility(View.GONE);

        analysisExecutor = Executors.newSingleThreadExecutor();
        barcodeScanner = BarcodeScanning.getClient(new BarcodeScannerOptions.Builder()
                .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                .build());

        controller = new LifecycleCameraController(this);
        controller.setEnabledUseCases(CameraController.IMAGE_ANALYSIS);
        controller.setImageAnalysisBackpressureStrategy(androidx.camera.core.ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST);
        controller.setImageAnalysisAnalyzer(analysisExecutor, new MlKitAnalyzer(
                Collections.singletonList(barcodeScanner),
                ImageAnalysisCoordinates.VIEW,
                analysisExecutor,
                result -> {
                    List<Barcode> codes = result.getValue(barcodeScanner);
                    if (codes == null || codes.isEmpty() || busy) return;
                    Barcode best = pickBarcode(codes);
                    if (best != null && best.getRawValue() != null) {
                        String value = best.getRawValue().trim();
                        handler.post(() -> onCode(value));
                    }
                }));
        controller.setPinchToZoomEnabled(true);
        controller.setTapToFocusEnabled(true);
        try {
            controller.bindToLifecycle(this);
        } catch (Exception e) {
            showCameraError();
            return;
        }
        preview.setController(controller);

        controller.getInitializationFuture().addListener(() -> {
            try {
                // A slight zoom helps with the small labels on the boxes.
                ZoomState zoom = controller.getZoomState().getValue();
                if (zoom != null && zoom.getMaxZoomRatio() >= 1.6f) controller.setZoomRatio(1.6f);
                boolean hasTorch = controller.getCameraInfo() != null && controller.getCameraInfo().hasFlashUnit();
                torchButton.setVisibility(hasTorch ? View.VISIBLE : View.INVISIBLE);
            } catch (Exception ignored) {}
        }, ContextCompat.getMainExecutor(this));
    }

    /** Coordinate system constant kept in one place (MlKitAnalyzer uses view coordinates). */
    private static final class ImageAnalysisCoordinates {
        static final int VIEW = androidx.camera.core.ImageAnalysis.COORDINATE_SYSTEM_VIEW_REFERENCED;
    }

    /** Prefer the code inside the viewfinder, closest to its centre (shelves have many labels). */
    private Barcode pickBarcode(List<Barcode> codes) {
        RectF frame = overlay.getFrame();
        if (frame.isEmpty()) return codes.get(0);
        float cx = frame.centerX(), cy = frame.centerY();
        Barcode best = null;
        float bestDist = Float.MAX_VALUE;
        for (Barcode b : codes) {
            Rect box = b.getBoundingBox();
            if (box == null) continue;
            if (!frame.contains(box.exactCenterX(), box.exactCenterY())) continue;
            float dx = box.exactCenterX() - cx, dy = box.exactCenterY() - cy;
            float d = dx * dx + dy * dy;
            if (d < bestDist) { bestDist = d; best = b; }
        }
        return best;
    }

    private void toggleTorch() {
        if (controller == null) return;
        torchOn = !torchOn;
        controller.enableTorch(torchOn);
        torchButton.setImageResource(torchOn ? R.drawable.ic_flash_on : R.drawable.ic_flash_off);
        torchButton.setImageTintList(ColorStateList.valueOf(ContextCompat.getColor(this, torchOn ? R.color.gd_teal : R.color.gd_text)));
    }

    private void showCameraError() {
        permissionPanel.setVisibility(View.VISIBLE);
        ((TextView) findViewById(R.id.scanner_permission_title)).setText(R.string.camera_error);
        ((TextView) findViewById(R.id.scanner_permission_sub)).setText("");
        TextView button = findViewById(R.id.scanner_permission_button);
        button.setText(R.string.action_retry);
        button.setOnClickListener(v -> recreate());
    }

    private void showPermissionDenied() {
        permissionPanel.setVisibility(View.VISIBLE);
        TextView button = findViewById(R.id.scanner_permission_button);
        boolean canAskAgain = ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.CAMERA);
        if (canAskAgain) {
            button.setText(R.string.action_allow_camera);
            button.setOnClickListener(v -> ActivityCompat.requestPermissions(this, new String[]{Manifest.permission.CAMERA}, RC_CAMERA));
        } else {
            button.setText(R.string.action_open_settings);
            button.setOnClickListener(v -> {
                Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", getPackageName(), null));
                startActivity(i);
            });
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != RC_CAMERA) return;
        if (grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED) startCamera();
        else showPermissionDenied();
    }

    // --- Modes ---------------------------------------------------------------------------------

    private void setMode(boolean pc) {
        if (NativeSession.isPcMode(this) == pc) return;
        if (!pc) sendDisconnect();
        NativeSession.setPcMode(this, pc);
        renderMode();
        tick();
    }

    private void renderMode() {
        boolean pc = NativeSession.isPcMode(this);
        String session = NativeSession.pcSession(this);
        styleSegment(modeLocal, !pc);
        styleSegment(modePc, pc);
        if (!pc) {
            hint.setText(R.string.scan_hint_local);
            unpair.setVisibility(View.GONE);
        } else if (session == null) {
            hint.setText(R.string.scan_hint_pc_unpaired);
            unpair.setVisibility(View.GONE);
        } else {
            hint.setText(getString(R.string.scan_hint_pc_paired, session));
            unpair.setVisibility(View.VISIBLE);
        }
        restartPing();
    }

    private void styleSegment(TextView tv, boolean selected) {
        tv.setBackgroundResource(selected ? R.drawable.bg_segment_selected : 0);
        tv.setTextColor(selected ? Color.parseColor("#101215") : ContextCompat.getColor(this, R.color.gd_text));
    }

    // --- Scan handling -------------------------------------------------------------------------

    private void onCode(String code) {
        if (busy || code.isEmpty()) return;
        long now = System.currentTimeMillis();
        if (code.equals(lastCode) && now - lastCodeAt < SAME_CODE_COOLDOWN_MS) return;
        lastCode = code;
        lastCodeAt = now;
        busy = true;

        if (code.startsWith("PAIR:")) {
            String session = code.substring(5).trim();
            NativeSession.setPcSession(this, session);
            NativeSession.setPcMode(this, true);
            renderMode();
            feedback(true, getString(R.string.scan_paired), session);
            release(RESULT_CARD_MS / 2);
            return;
        }

        final boolean pcMode = NativeSession.isPcMode(this);
        final String pcSession = NativeSession.pcSession(this);
        if (pcMode && pcSession == null) {
            feedback(false, getString(R.string.scan_need_pairing), getString(R.string.scan_hint_pc_unpaired));
            release(RESULT_CARD_MS);
            return;
        }

        final String lookupCode = code.toUpperCase(java.util.Locale.ROOT);
        NativeSession.requestAsync(this, "GET", "/api/inventory/lookup/" + NativeSession.encodePath(lookupCode), null, true, result -> {
            if (result.unauthorized()) {
                handler.post(() -> openMainActivity(null));
                return;
            }
            if (result.networkError()) {
                handler.post(() -> { feedback(false, getString(R.string.scan_error), code); release(RESULT_CARD_MS); });
                return;
            }
            if (!result.ok()) {
                handler.post(() -> { feedback(false, getString(R.string.scan_not_found), code); release(RESULT_CARD_MS); });
                return;
            }

            String title = result.json.optString("title", code);
            String location = result.json.optString("location_code", "");
            String subtitle = location.isEmpty() ? code : location;

            if (!pcMode) {
                handler.post(() -> {
                    feedback(true, title, subtitle);
                    // Short moment to see the confirmation, then open the item in the app.
                    handler.postDelayed(() -> openMainActivity(code), 350);
                });
                return;
            }

            JSONObject body = new JSONObject();
            try {
                body.put("session_id", pcSession);
                body.put("qr_code", code);
            } catch (Exception ignored) {}
            NativeSession.Result sent = NativeSession.request(this, "POST", "/api/inventory/remote-scan", body, false);
            handler.post(() -> {
                if (sent.ok()) feedback(true, title, subtitle + "  ·  " + getString(R.string.scan_sent_to_pc));
                else feedback(false, getString(R.string.scan_error), code);
                release(RESULT_CARD_MS);
            });
        });
    }

    private void release(long afterMs) {
        handler.postDelayed(() -> busy = false, Math.min(afterMs, 900));
    }

    private final Runnable hideCard = () -> resultCard.animate().alpha(0f).translationY(16f).setDuration(180)
            .withEndAction(() -> resultCard.setVisibility(View.INVISIBLE)).start();

    private void feedback(boolean success, String title, String sub) {
        int fg = ContextCompat.getColor(this, success ? R.color.gd_success : R.color.gd_error);
        int bg = ContextCompat.getColor(this, success ? R.color.gd_success_soft : R.color.gd_error_soft);
        resultIcon.setImageResource(success ? R.drawable.ic_check : R.drawable.ic_alert);
        resultIcon.setImageTintList(ColorStateList.valueOf(fg));
        resultCircle.setBackgroundTintList(ColorStateList.valueOf(bg));
        resultTitle.setText(title);
        resultSub.setText(sub);
        overlay.flash(fg);
        handler.postDelayed(() -> overlay.setFrameColor(ContextCompat.getColor(this, R.color.gd_teal)), 700);

        handler.removeCallbacks(hideCard);
        resultCard.animate().cancel();
        if (resultCard.getVisibility() != View.VISIBLE) {
            resultCard.setAlpha(0f);
            resultCard.setTranslationY(16f);
            resultCard.setVisibility(View.VISIBLE);
        }
        resultCard.animate().alpha(1f).translationY(0f).setDuration(200).setInterpolator(new DecelerateInterpolator()).start();
        handler.postDelayed(hideCard, RESULT_CARD_MS);

        vibrate(success);
    }

    private void vibrate(boolean success) {
        Vibrator v = (Vibrator) getSystemService(VIBRATOR_SERVICE);
        if (v == null || !v.hasVibrator() || Build.VERSION.SDK_INT < 26) return;
        if (success) {
            if (Build.VERSION.SDK_INT >= 29) v.vibrate(VibrationEffect.createPredefined(VibrationEffect.EFFECT_DOUBLE_CLICK));
            else v.vibrate(VibrationEffect.createWaveform(new long[]{0, 50, 40, 70}, -1));
        } else {
            v.vibrate(VibrationEffect.createWaveform(new long[]{0, 120, 80, 120}, -1));
        }
    }

    /** Opens the app; with a code, the web app shows that item. */
    private void openMainActivity(String code) {
        Intent i = new Intent(this, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        if (code != null) {
            i.setAction(Intent.ACTION_VIEW);
            i.setData(Uri.parse("gypridilna://item?code=" + Uri.encode(code)));
        }
        startActivity(i);
        finish();
        overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
    }

    // --- PC heartbeat (keeps "Mobilní skener připojen" on the PC) ------------------------------

    private final Runnable pingLoop = new Runnable() {
        @Override
        public void run() {
            tick();
            handler.postDelayed(this, PING_INTERVAL_MS);
        }
    };

    private void tick() {
        String session = NativeSession.pcSession(this);
        if (!resumed || !NativeSession.isPcMode(this) || session == null) return;
        JSONObject body = new JSONObject();
        try {
            body.put("session_id", session);
            body.put("device_name", Build.MODEL != null ? Build.MODEL : "Android");
        } catch (Exception ignored) {}
        NativeSession.requestAsync(this, "POST", "/api/inventory/remote-scan/ping", body, false, null);
    }

    private void restartPing() {
        handler.removeCallbacks(pingLoop);
        if (resumed && NativeSession.isPcMode(this) && NativeSession.pcSession(this) != null) handler.post(pingLoop);
    }

    private void sendDisconnect() {
        String session = NativeSession.pcSession(this);
        if (session == null) return;
        JSONObject body = new JSONObject();
        try { body.put("session_id", session); } catch (Exception ignored) {}
        NativeSession.requestAsync(this, "POST", "/api/inventory/remote-scan/disconnect", body, false, null);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        if (!cameraStarted && hasCameraPermission() && NativeSession.isLoggedIn(this)) startCamera();
        restartPing();
    }

    @Override
    protected void onPause() {
        resumed = false;
        handler.removeCallbacks(pingLoop);
        if (NativeSession.isPcMode(this)) sendDisconnect();
        if (torchOn) toggleTorch();
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (barcodeScanner != null) barcodeScanner.close();
        if (analysisExecutor != null) analysisExecutor.shutdown();
        super.onDestroy();
    }
}
