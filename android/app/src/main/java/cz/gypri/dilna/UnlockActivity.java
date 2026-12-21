package cz.gypri.dilna;

import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.VibrationEffect;
import android.os.Vibrator;
import android.view.View;
import android.view.animation.DecelerateInterpolator;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.TextView;

import androidx.appcompat.app.AppCompatActivity;
import androidx.core.content.ContextCompat;

import org.json.JSONObject;

/**
 * Native one-tap door unlock, shown as a bottom sheet over whatever is on screen.
 * Started from the home screen widget, the app shortcut, the quick settings tile and NFC tags,
 * so the door opens without loading the web app at all.
 */
public class UnlockActivity extends AppCompatActivity {
    public static final String EXTRA_FROM_NFC = "from_nfc";

    private static final long SUCCESS_CLOSE_DELAY_MS = 1300;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private View sheet;
    private View circle;
    private ProgressBar progress;
    private ImageView icon;
    private TextView title;
    private TextView subtitle;
    private View actions;
    private TextView primary;
    private TextView secondary;
    private SlideToUnlockView slider;
    private boolean inFlight = false;
    private boolean closing = false;

    public static Intent intent(Context ctx) {
        Intent i = new Intent(ctx, UnlockActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        return i;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        boolean fromNfc = isNfcLaunch(getIntent());
        if (fromNfc && !NativeSession.isNfcUnlockEnabled(this)) {
            // NFC quick unlock switched off in the app settings: ignore the tag.
            finish();
            return;
        }

        setContentView(R.layout.activity_unlock);
        sheet = findViewById(R.id.unlock_sheet);
        circle = findViewById(R.id.unlock_circle);
        progress = findViewById(R.id.unlock_progress);
        icon = findViewById(R.id.unlock_icon);
        title = findViewById(R.id.unlock_title);
        subtitle = findViewById(R.id.unlock_subtitle);
        actions = findViewById(R.id.unlock_actions);
        primary = findViewById(R.id.unlock_primary);
        secondary = findViewById(R.id.unlock_secondary);
        slider = findViewById(R.id.unlock_slider);
        slider.setLabel(getString(R.string.unlock_slider_label));
        slider.setOnUnlockListener(() -> {
            // Let the knob land at the end, then switch to the progress state.
            handler.postDelayed(() -> {
                slider.animate().alpha(0f).setDuration(150).withEndAction(() -> slider.setVisibility(View.INVISIBLE)).start();
                startUnlock();
            }, 220);
        });

        findViewById(R.id.unlock_root).setOnClickListener(v -> close());
        getOnBackPressedDispatcher().addCallback(this, new androidx.activity.OnBackPressedCallback(true) {
            @Override
            public void handleOnBackPressed() { close(); }
        });
        secondary.setOnClickListener(v -> openApp());

        // Slide the sheet up.
        sheet.setTranslationY(600f);
        sheet.post(() -> sheet.animate().translationY(0f).setDuration(260)
                .setInterpolator(new DecelerateInterpolator(2f)).start());

        if (fromNfc) {
            // Tapping a tag is already a deliberate action: unlock straight away.
            startUnlock();
        } else {
            // Widget, app shortcut and quick settings tile: confirm with the slider first.
            showConfirm();
        }
    }

    private void showConfirm() {
        if (!NativeSession.isLoggedIn(this)) {
            startUnlock(); // shows the "not logged in" state
            return;
        }
        tint(R.color.gd_teal, R.color.gd_teal_soft);
        icon.setImageResource(R.drawable.ic_lock_closed);
        progress.setVisibility(View.GONE);
        title.setText(R.string.unlock_confirm_title);
        String user = NativeSession.username(this);
        subtitle.setText(user != null ? user : "");
        actions.setVisibility(View.GONE);
        slider.setAlpha(1f);
        slider.setVisibility(View.VISIBLE);
        slider.reset();
    }

    private static boolean isNfcLaunch(Intent intent) {
        if (intent == null) return false;
        return intent.getBooleanExtra(EXTRA_FROM_NFC, false)
                || "android.nfc.action.NDEF_DISCOVERED".equals(intent.getAction());
    }

    private void startUnlock() {
        if (inFlight) return;

        if (!NativeSession.isLoggedIn(this)) {
            showError(R.drawable.ic_lock_closed, getString(R.string.login_required),
                    getString(R.string.login_required_sub), false);
            primary.setText(R.string.action_log_in);
            primary.setOnClickListener(v -> openApp());
            return;
        }

        inFlight = true;
        showProgress();
        vibrate(false);

        JSONObject body = new JSONObject();
        try { body.put("username", NativeSession.username(this)); } catch (Exception ignored) {}

        NativeSession.requestAsync(this, "POST", "/api/remote-opening", body, true, result ->
                handler.post(() -> {
                    inFlight = false;
                    if (isFinishing()) return;
                    if (result.ok()) {
                        showSuccess();
                    } else if (result.unauthorized()) {
                        showError(R.drawable.ic_lock_closed, getString(R.string.login_required),
                                getString(R.string.session_expired_sub), false);
                        primary.setText(R.string.action_log_in);
                        primary.setOnClickListener(v -> openApp());
                    } else if (result.networkError()) {
                        showError(R.drawable.ic_lock_closed, getString(R.string.unlock_failed),
                                getString(R.string.unlock_no_network), true);
                    } else if (result.status == 403) {
                        showError(R.drawable.ic_lock_closed, getString(R.string.unlock_failed),
                                result.message(getString(R.string.unlock_no_permission)), false);
                    } else {
                        showError(R.drawable.ic_lock_closed, getString(R.string.unlock_failed),
                                result.message(getString(R.string.unlock_no_network)), true);
                    }
                }));
    }

    private void showProgress() {
        tint(R.color.gd_teal, R.color.gd_teal_soft);
        icon.setImageResource(R.drawable.ic_lock_open);
        progress.setVisibility(View.VISIBLE);
        title.setText(R.string.unlock_in_progress);
        subtitle.setText(NativeSession.username(this) != null ? NativeSession.username(this) : "");
        actions.setVisibility(View.GONE);
    }

    private void showSuccess() {
        tint(R.color.gd_success, R.color.gd_success_soft);
        progress.setVisibility(View.GONE);
        icon.setImageResource(R.drawable.ic_check);
        icon.setScaleX(0.6f);
        icon.setScaleY(0.6f);
        icon.animate().scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(new DecelerateInterpolator()).start();
        title.setText(R.string.unlock_success);
        subtitle.setText(R.string.unlock_success_sub);
        actions.setVisibility(View.GONE);
        vibrate(true);
        handler.postDelayed(this::close, SUCCESS_CLOSE_DELAY_MS);
    }

    private void showError(int iconRes, String titleText, String subText, boolean canRetry) {
        tint(R.color.gd_error, R.color.gd_error_soft);
        progress.setVisibility(View.GONE);
        if (slider != null) slider.setVisibility(View.GONE);
        icon.setImageResource(iconRes);
        title.setText(titleText);
        subtitle.setText(subText);
        actions.setVisibility(View.VISIBLE);
        primary.setVisibility(View.VISIBLE);
        primary.setText(R.string.action_retry);
        primary.setOnClickListener(v -> startUnlock());
        if (!canRetry) {
            // No point retrying: offer only "open app" as the primary action.
            primary.setText(R.string.action_open_app);
            primary.setOnClickListener(v -> openApp());
            secondary.setVisibility(View.GONE);
        } else {
            secondary.setVisibility(View.VISIBLE);
        }
        vibrateError();
    }

    private void tint(int fg, int bg) {
        int fgColor = ContextCompat.getColor(this, fg);
        icon.setImageTintList(ColorStateList.valueOf(fgColor));
        circle.setBackgroundTintList(ColorStateList.valueOf(ContextCompat.getColor(this, bg)));
    }

    private void openApp() {
        Intent i = new Intent(this, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(i);
        finish();
        overridePendingTransition(0, 0);
    }

    private void close() {
        if (closing) return;
        closing = true;
        handler.removeCallbacksAndMessages(null);
        sheet.animate().translationY(sheet.getHeight()).setDuration(180).withEndAction(() -> {
            finish();
            overridePendingTransition(0, android.R.anim.fade_out);
        }).start();
    }

    private void vibrate(boolean success) {
        Vibrator v = (Vibrator) getSystemService(VIBRATOR_SERVICE);
        if (v == null || !v.hasVibrator()) return;
        if (Build.VERSION.SDK_INT >= 29) {
            v.vibrate(VibrationEffect.createPredefined(success ? VibrationEffect.EFFECT_DOUBLE_CLICK : VibrationEffect.EFFECT_CLICK));
        } else if (Build.VERSION.SDK_INT >= 26) {
            v.vibrate(success ? VibrationEffect.createWaveform(new long[]{0, 60, 50, 80}, -1)
                    : VibrationEffect.createOneShot(20, VibrationEffect.DEFAULT_AMPLITUDE));
        }
    }

    private void vibrateError() {
        Vibrator v = (Vibrator) getSystemService(VIBRATOR_SERVICE);
        if (v == null || !v.hasVibrator() || Build.VERSION.SDK_INT < 26) return;
        v.vibrate(VibrationEffect.createWaveform(new long[]{0, 120, 80, 120}, -1));
    }

    @Override
    protected void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        super.onDestroy();
    }
}
