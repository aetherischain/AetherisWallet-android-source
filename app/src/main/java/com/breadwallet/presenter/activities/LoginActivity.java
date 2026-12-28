package com.breadwallet.presenter.activities;

import static com.breadwallet.tools.util.BRConstants.PLATFORM_ON;
import static com.breadwallet.tools.util.BRConstants.SCANNER_REQUEST;

import android.Manifest;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AccelerateInterpolator;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.NonNull;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import com.breadwallet.BuildConfig;
import com.breadwallet.R;
import com.breadwallet.presenter.activities.camera.ScanQRActivity;
import com.breadwallet.presenter.activities.util.BRActivity;
import com.breadwallet.presenter.customviews.BRKeyboard;
import com.breadwallet.presenter.interfaces.BRAuthCompletion;
import com.breadwallet.tools.animation.BRAnimator;
import com.breadwallet.tools.animation.BRDialog;
import com.breadwallet.tools.animation.SpringAnimator;
import com.breadwallet.tools.manager.BRSharedPrefs;
import com.breadwallet.tools.security.AuthManager;
import com.breadwallet.tools.security.BRKeyStore;
import com.breadwallet.tools.threads.BRExecutor;
import com.breadwallet.tools.util.BRConstants;
import com.breadwallet.wallet.BRWalletManager;
import com.google.android.material.snackbar.Snackbar;
import com.platform.APIClient;
import timber.log.Timber;

public class LoginActivity extends BRActivity {

    private BRKeyboard keyboard;
    private LinearLayout pinLayout;
    private View dot1;
    private View dot2;
    private View dot3;
    private View dot4;
    private View dot5;
    private View dot6;
    private StringBuilder pin = new StringBuilder();
    private int pinLimit = 6;
    private static LoginActivity app;

    private ImageView unlockedImage;
    private TextView unlockedText;
    private TextView enterPinLabel;
    private TextView versionText;
    private View heroBrandCard;
    private View pinPanelCard;
    private View keypadCard;

    private ImageButton fingerPrint;
    private final Handler autoPromptHandler = new Handler(Looper.getMainLooper());
    private Runnable autoPromptRunnable;
    public static boolean appVisible = false;
    private boolean inputAllowed = true;

    public static LoginActivity getApp() {
        return app;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_pin);
        getWindow().setStatusBarColor(Color.parseColor("#060A1D"));
        getWindow().setNavigationBarColor(Color.parseColor("#060A1D"));
        View decorView = getWindow().getDecorView();
        decorView.setSystemUiVisibility(
            decorView.getSystemUiVisibility() & ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR
        );
        String pin = BRKeyStore.getPinCode(this);
        if (pin.isEmpty() || (pin.length() != 6 && pin.length() != 4)) {
            Intent intent = new Intent(this, SetPinActivity.class);
            intent.putExtra("noPin", true);
            startActivity(intent);
            if (!LoginActivity.this.isDestroyed()) finish();
            return;
        }
        if (BRKeyStore.getPinCode(this).length() == 4) pinLimit = 4;

        keyboard = findViewById(R.id.brkeyboard);
        pinLayout = findViewById(R.id.pinLayout);
        fingerPrint = findViewById(R.id.fingerprint_icon);
        versionText = findViewById(R.id.version_text);

        heroBrandCard = findViewById(R.id.hero_brand_card);
        pinPanelCard = findViewById(R.id.pin_panel_card);
        keypadCard = findViewById(R.id.keypad_card);

        unlockedImage = findViewById(R.id.unlocked_image);
        unlockedText = findViewById(R.id.unlocked_text);
        enterPinLabel = findViewById(R.id.enter_pin_label);

        dot1 = findViewById(R.id.dot1);
        dot2 = findViewById(R.id.dot2);
        dot3 = findViewById(R.id.dot3);
        dot4 = findViewById(R.id.dot4);
        dot5 = findViewById(R.id.dot5);
        dot6 = findViewById(R.id.dot6);

        keyboard.addOnInsertListener(key -> handleClick(key));
        keyboard.setBRButtonTextColor(R.color.white);
        keyboard.setShowDot(false);
        keyboard.setBRButtonBackgroundResId(R.drawable.bg_cosmic_key_btn);
        keyboard.setDeleteImage(getDrawable(R.drawable.ic_delete_white));
        versionText.setText(BRConstants.APP_VERSION_NAME_CODE);

        findViewById(R.id.scanQRCodeImgBut).setOnClickListener(v -> {
            if (!BRAnimator.isClickAllowed()) return;
            try {
                // Check if the camera permission is granted
                if (
                    ContextCompat.checkSelfPermission(
                        app,
                        Manifest.permission.CAMERA
                    ) !=
                    PackageManager.PERMISSION_GRANTED
                ) {
                    if (
                        ActivityCompat.shouldShowRequestPermissionRationale(
                            app,
                            Manifest.permission.CAMERA
                        )
                    ) {
                        BRDialog.showCustomDialog(
                            app,
                            getString(
                                R.string.Send_cameraUnavailabeTitle_android
                            ),
                            getString(
                                R.string.Send_cameraUnavailabeMessage_android
                            ),
                            getString(R.string.AccessibilityLabels_close),
                            null,
                            brDialogView -> brDialogView.dismiss(),
                            null,
                            null,
                            0
                        );
                    } else {
                        ActivityCompat.requestPermissions(
                            app,
                            new String[] { Manifest.permission.CAMERA },
                            BRConstants.CAMERA_REQUEST_ID
                        );
                    }
                } else {
                    Intent intent = new Intent(app, ScanQRActivity.class);
                    app.startActivityForResult(intent, SCANNER_REQUEST);
                    app.overridePendingTransition(R.anim.fade_up, 0);
                }
            } catch (Exception e) {
                Timber.e(e);
            }
        });

        final boolean useFingerprint =
            AuthManager.isFingerPrintAvailableAndSetup(this) &&
            BRSharedPrefs.getUseFingerprint(this);
        fingerPrint.setVisibility(useFingerprint ? View.VISIBLE : View.GONE);

        if (useFingerprint) {
            fingerPrint.setOnClickListener(v ->
                AuthManager.getInstance()
                    .authPrompt(
                        LoginActivity.this,
                        "",
                        "",
                        false,
                        true,
                        new BRAuthCompletion() {
                            @Override
                            public void onComplete() {
                                unlockWallet();
                            }

                            @Override
                            public void onCancel() {}
                        }
                    )
            );
        }

        if (useFingerprint) {
            autoPromptRunnable = () -> {
                if (
                    fingerPrint != null &&
                    !isFinishing() &&
                    !isDestroyed() &&
                    !getSupportFragmentManager().isStateSaved()
                ) {
                    fingerPrint.performClick();
                }
            };
            autoPromptHandler.postDelayed(autoPromptRunnable, 500);
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        updateDots();

        appVisible = true;
        app = this;
        inputAllowed = true;
        if (!BRWalletManager.getInstance().isCreated()) {
            BRExecutor.getInstance()
                .forBackgroundTasks()
                .execute(() ->
                    BRWalletManager.getInstance().initWallet(LoginActivity.this)
                );
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        appVisible = false;
        if (autoPromptRunnable != null) {
            autoPromptHandler.removeCallbacks(autoPromptRunnable);
        }
    }

    private void handleClick(String key) {
        if (!inputAllowed) {
            Timber.d("timber: handleClick: input not allowed");
            return;
        }
        if (key == null) {
            Timber.d("timber: handleClick: key is null! ");
            return;
        }

        if (key.isEmpty()) {
            handleDeleteClick();
        } else if (Character.isDigit(key.charAt(0))) {
            handleDigitClick(Integer.parseInt(key.substring(0, 1)));
        } else {
            Timber.d("timber: handleClick: oops: %s", key);
        }
    }

    private void handleDigitClick(Integer dig) {
        if (pin.length() < pinLimit) pin.append(dig);
        updateDots();
    }

    private void handleDeleteClick() {
        if (pin.length() > 0) pin.deleteCharAt(pin.length() - 1);
        updateDots();
    }

    @Override
    public void onBackPressed() {
        if (getFragmentManager().getBackStackEntryCount() > 0) {
            super.onBackPressed();
        } else {
            finishAffinity();
        }
    }

    private void unlockWallet() {
        pin = new StringBuilder();
        if (heroBrandCard != null) {
            heroBrandCard
                .animate()
                .alpha(0f)
                .translationY(-300)
                .setInterpolator(new AccelerateInterpolator());
        }
        if (pinPanelCard != null) {
            pinPanelCard
                .animate()
                .alpha(0f)
                .translationY(-400)
                .setInterpolator(new AccelerateInterpolator());
        }
        if (keypadCard != null) {
            keypadCard
                .animate()
                .alpha(0f)
                .translationY(1200)
                .setInterpolator(new AccelerateInterpolator());
        } else {
            pinLayout
                .animate()
                .translationY(-2000)
                .setInterpolator(new AccelerateInterpolator());
            enterPinLabel
                .animate()
                .translationY(-1800)
                .setInterpolator(new AccelerateInterpolator());
            keyboard
                .animate()
                .translationY(2000)
                .setInterpolator(new AccelerateInterpolator());
        }
        unlockedImage
            .animate()
            .alpha(1f)
            .setListener(
                new AnimatorListenerAdapter() {
                    @Override
                    public void onAnimationEnd(Animator animation) {
                        super.onAnimationEnd(animation);
                        new Handler(Looper.getMainLooper())
                            .postDelayed(
                                () -> {
                                    if (isFinishing() || isDestroyed()) return;
                                    Intent intent = new Intent(
                                        LoginActivity.this,
                                        BreadActivity.class
                                    );
                                    startActivity(intent);
                                    overridePendingTransition(
                                        R.anim.fade_up,
                                        R.anim.fade_down
                                    );
                                    if (!LoginActivity.this.isDestroyed()) {
                                        LoginActivity.this.finish();
                                    }
                                },
                                350
                            );
                    }
                }
            );
        unlockedText.animate().alpha(1f);
    }

    private void showFailedToUnlock() {
        SpringAnimator.failShakeAnimation(LoginActivity.this, pinLayout);
        pin = new StringBuilder();
        new Handler()
            .postDelayed(
                () -> {
                    inputAllowed = true;
                    updateDots();
                },
                1000
            );
    }

    private void updateDots() {
        AuthManager.getInstance()
            .updateDots(
                this,
                pinLimit,
                pin.toString(),
                dot1,
                dot2,
                dot3,
                dot4,
                dot5,
                dot6,
                R.drawable.ic_cosmic_pin_dot_empty,
                R.drawable.ic_cosmic_pin_dot_filled,
                () -> {
                    inputAllowed = false;
                    if (
                        AuthManager.getInstance()
                            .checkAuth(pin.toString(), LoginActivity.this)
                    ) {
                        AuthManager.getInstance()
                            .authSuccess(LoginActivity.this);
                        unlockWallet();
                    } else {
                        AuthManager.getInstance().authFail(LoginActivity.this);
                        showFailedToUnlock();
                    }
                }
            );
    }

    @Override
    public void onRequestPermissionsResult(
        int requestCode,
        @NonNull String[] permissions,
        @NonNull int[] grantResults
    ) {
        super.onRequestPermissionsResult(
            requestCode,
            permissions,
            grantResults
        );

        switch (requestCode) {
            case BRConstants.CAMERA_REQUEST_ID: {
                // If request is cancelled, the result arrays are empty.
                if (
                    grantResults.length > 0 &&
                    grantResults[0] == PackageManager.PERMISSION_GRANTED
                ) {
                    BRAnimator.openScanner(this, BRConstants.SCANNER_REQUEST);
                    // permission was granted, yay! Do the
                    // contacts-related task you need to do.
                } else {
                    Timber.i(
                        "timber: onRequestPermissionsResult: permission isn't granted for: %s",
                        requestCode
                    );
                    // permission denied, boo! Disable the
                    // functionality that depends on this permission.
                }
                return;
            }
            // other 'case' lines to check for other
            // permissions this app might request
        }
    }

    @Override
    protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
    }
}
