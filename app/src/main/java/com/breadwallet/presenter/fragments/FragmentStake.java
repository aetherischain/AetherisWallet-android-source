package com.breadwallet.presenter.fragments;

import android.app.Activity;
import android.content.Context;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.security.keystore.UserNotAuthenticatedException;
import android.text.TextUtils;
import android.util.Base64;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;

import com.breadwallet.R;
import com.breadwallet.presenter.entities.TransactionItem;
import com.breadwallet.presenter.interfaces.BRAuthCompletion;
import com.breadwallet.tools.animation.BRDialog;
import com.breadwallet.tools.manager.BRClipboardManager;
import com.breadwallet.tools.manager.BRSharedPrefs;
import com.breadwallet.tools.manager.ErrorReporter;
import com.breadwallet.tools.security.AuthManager;
import com.breadwallet.tools.security.BRKeyStore;
import com.breadwallet.tools.security.BRSender;
import com.breadwallet.tools.security.PostAuth;
import com.breadwallet.tools.threads.BRExecutor;
import com.breadwallet.tools.util.BRConstants;
import com.breadwallet.tools.util.TypesConverter;
import com.breadwallet.wallet.BRWalletManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.text.SimpleDateFormat;
import java.util.Arrays;
import java.util.Date;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import timber.log.Timber;

public class FragmentStake extends Fragment implements BRWalletManager.OnBalanceChanged {

    private static final long SAT_PER_AETH = 100_000_000L;
    private static final long DEFAULT_MIN_STAKE_SAT = 240L * SAT_PER_AETH;
    private static final long MIN_TOPUP_SAT = SAT_PER_AETH; // 1 AETH if already >= minStake
    private static final long MIN_UNSTAKE_SAT = 100_001L;   // > 0.001 AETH (matches backend > 100000 sat)
    private static final MediaType JSON_MEDIA_TYPE = MediaType.parse("application/json; charset=utf-8");

    private static final OkHttpClient HTTP_CLIENT = new OkHttpClient.Builder()
            .connectTimeout(15, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .build();

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final SecureRandom secureRandom = new SecureRandom();

    // UI views
    private TextView tvNodeStatusBadge;
    private TextView tvApy;
    private TextView tvPoolFee;
    private TextView tvMinStake;
    private TextView tvPoolTvl;

    private TextView tvStakerBadge;
    private TextView tvStakedBalance;
    private TextView tvRewardsBalance;
    private TextView tvPendingBalance;
    private TextView tvWithdrawableBalance;
    private TextView tvWalletBalance;
    private TextView tvDepositAddress;
    private TextView btnCopyDeposit;

    private EditText etStakeAmount;
    private TextView tvErrorHint;
    private Button btnRefreshStake;
    private Button btnPct25;
    private Button btnPct50;
    private Button btnMaxWallet;
    private Button btnAllStaked;
    private Button btnStartStake;
    private Button btnUnstake;
    private LinearLayout layoutLoading;
    private TextView tvLoadingMsg;
    private TextView tvRecentActivity;

    // Live state
    private String ownerAddress = "";
    private String depositAddress = "";
    private long minStakeSat = DEFAULT_MIN_STAKE_SAT;
    private int requiredConfirmations = 10;
    private int feePercent = 1;
    private long stakedSat = 0L;
    private long pendingSat = 0L;
    private long rewardSat = 0L;
    private long totalWithdrawableSat = 0L;
    private long walletSpendableSat = 0L;
    private long walletMaxOutputSat = 0L;
    private boolean actionInFlight = false;

    private final Runnable balanceRefreshPoolRunnable = () -> {
        if (isAdded() && getActivity() != null && getView() != null) {
            fetchPoolStatus();
        }
    };
    private final Runnable ownerRetryRunnable = () -> {
        if (isAdded() && getActivity() != null && getView() != null && TextUtils.isEmpty(ownerAddress)) {
            fetchPoolStatus();
        }
    };
    private final Runnable stakePostRefreshRunnable = () -> {
        if (isAdded() && getActivity() != null && getView() != null) {
            refreshWalletAndPoolStatus();
        }
    };

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        View rootView = inflater.inflate(R.layout.fragment_stake, container, false);
        bindViews(rootView);
        bindListeners();
        return rootView;
    }

    private void bindViews(View root) {
        tvNodeStatusBadge = root.findViewById(R.id.tv_node_status_badge);
        tvApy = root.findViewById(R.id.tv_apy);
        tvPoolFee = root.findViewById(R.id.tv_pool_fee);
        tvMinStake = root.findViewById(R.id.tv_min_stake);
        tvPoolTvl = root.findViewById(R.id.tv_pool_tvl);

        tvStakerBadge = root.findViewById(R.id.tv_staker_badge);
        tvStakedBalance = root.findViewById(R.id.tv_staked_balance);
        tvRewardsBalance = root.findViewById(R.id.tv_rewards_balance);
        tvPendingBalance = root.findViewById(R.id.tv_pending_balance);
        tvWithdrawableBalance = root.findViewById(R.id.tv_withdrawable_balance);
        tvWalletBalance = root.findViewById(R.id.tv_wallet_balance);
        tvDepositAddress = root.findViewById(R.id.tv_deposit_address);
        btnCopyDeposit = root.findViewById(R.id.btn_copy_deposit);

        etStakeAmount = root.findViewById(R.id.et_stake_amount);
        tvErrorHint = root.findViewById(R.id.tv_error_hint);
        btnRefreshStake = root.findViewById(R.id.btn_refresh_stake);
        btnPct25 = root.findViewById(R.id.btn_pct_25);
        btnPct50 = root.findViewById(R.id.btn_pct_50);
        btnMaxWallet = root.findViewById(R.id.btn_max_wallet);
        btnAllStaked = root.findViewById(R.id.btn_all_staked);
        btnStartStake = root.findViewById(R.id.btn_start_stake);
        btnUnstake = root.findViewById(R.id.btn_unstake);
        layoutLoading = root.findViewById(R.id.layout_loading);
        tvLoadingMsg = root.findViewById(R.id.tv_loading_msg);
        tvRecentActivity = root.findViewById(R.id.tv_recent_activity);
    }

    private void bindListeners() {
        btnRefreshStake.setOnClickListener(v -> {
            clearHint();
            refreshWalletAndPoolStatus();
        });

        btnCopyDeposit.setOnClickListener(v -> {
            Activity activity = getActivity();
            if (activity == null || TextUtils.isEmpty(depositAddress)) return;
            BRClipboardManager.putClipboard(activity, depositAddress);
            Toast.makeText(activity, R.string.Stake_copiedToast, Toast.LENGTH_SHORT).show();
        });

        btnPct25.setOnClickListener(v -> fillPercentage(25));
        btnPct50.setOnClickListener(v -> fillPercentage(50));
        btnMaxWallet.setOnClickListener(v -> fillMaxWallet());
        btnAllStaked.setOnClickListener(v -> fillAllStaked());

        btnStartStake.setOnClickListener(v -> onStakeClicked());
        btnUnstake.setOnClickListener(v -> onUnstakeClicked());
    }

    @Override
    public void onResume() {
        super.onResume();
        BRWalletManager.getInstance().addBalanceChangedListener(this);
        refreshWalletAndPoolStatus();
    }

    @Override
    public void onPause() {
        super.onPause();
        BRWalletManager.getInstance().removeListener(this);
        mainHandler.removeCallbacks(balanceRefreshPoolRunnable);
        mainHandler.removeCallbacks(ownerRetryRunnable);
        mainHandler.removeCallbacks(stakePostRefreshRunnable);
    }

    @Override
    public void onDestroyView() {
        mainHandler.removeCallbacksAndMessages(null);
        super.onDestroyView();
    }

    @Override
    public void onBalanceChanged(long balance) {
        Activity activity = getActivity();
        if (!isAdded() || activity == null) return;
        updateWalletBalanceAsync(activity);
        mainHandler.removeCallbacks(balanceRefreshPoolRunnable);
        mainHandler.postDelayed(balanceRefreshPoolRunnable, 1500);
    }

    private void refreshWalletAndPoolStatus() {
        Activity activity = getActivity();
        if (activity == null) return;
        updateWalletBalanceAsync(activity);
        fetchPoolStatus();
    }

    private void updateWalletBalanceAsync(final Activity activity) {
        BRExecutor.getInstance().forLightWeightBackgroundTasks().execute(() -> {
            long bal = BRWalletManager.getInstance().getBalance(activity);
            if (bal <= 0) {
                bal = BRSharedPrefs.getCatchedBalance(activity);
            }
            long maxOut = -1L;
            if (BRWalletManager.getInstance().isCreated()) {
                try {
                    maxOut = BRWalletManager.getInstance().getMaxOutputAmount();
                } catch (Throwable t) {
                    Timber.w(t, "timber: getMaxOutputAmount failed");
                }
            }
            final long finalBal = Math.max(0L, bal);
            final long finalMax = maxOut > 0 ? maxOut : finalBal;

            mainHandler.post(() -> {
                if (!isAdded() || getActivity() == null || getView() == null) return;
                walletSpendableSat = finalBal;
                walletMaxOutputSat = finalMax;
                tvWalletBalance.setText(getString(R.string.Stake_walletAvailableFormat, formatDisplayAeth(finalBal)));
            });
        });
    }

    private void fetchPoolStatus() {
        final Activity activity = getActivity();
        if (activity == null) return;
        setLoading(true, getString(R.string.Stake_loadingStatus));

        BRExecutor.getInstance().forLightWeightBackgroundTasks().execute(() -> {
            String resolvedOwner = ownerAddress;
            if (TextUtils.isEmpty(resolvedOwner)) {
                byte[] mpk = BRKeyStore.getMasterPublicKey(activity);
                if (mpk != null && mpk.length > 0) {
                    String firstAddr = BRWalletManager.getFirstAddress(mpk);
                    if (!TextUtils.isEmpty(firstAddr)) {
                        resolvedOwner = firstAddr;
                    }
                }
            }

            if (TextUtils.isEmpty(resolvedOwner)) {
                // Wallet MPK not ready yet; retry briefly and still fetch general pool info
                fetchPoolInfoOnly();
                mainHandler.removeCallbacks(ownerRetryRunnable);
                mainHandler.postDelayed(ownerRetryRunnable, 1500);
                return;
            }

            ownerAddress = resolvedOwner;
            String url = BRConstants.STAKING_API_BASE + "/status/" + resolvedOwner;
            Request req = new Request.Builder().url(url).get().build();

            try (Response resp = HTTP_CLIENT.newCall(req).execute()) {
                ResponseBody body = resp.body();
                String bodyStr = body != null ? body.string() : "";
                if (!resp.isSuccessful()) {
                    throw new IOException("HTTP " + resp.code() + (bodyStr.isEmpty() ? "" : ": " + bodyStr));
                }
                JSONObject json = new JSONObject(bodyStr);
                if (!json.optBoolean("ok", false)) {
                    throw new IOException(json.optString("error", "Staking API returned error"));
                }
                applyStatusResponse(json);
            } catch (Exception e) {
                Timber.e(e, "timber: fetchPoolStatus failed");
                mainHandler.post(() -> {
                    if (!isAdded() || getActivity() == null || getView() == null) return;
                    setLoading(false, null);
                    tvNodeStatusBadge.setText(R.string.Stake_nodeOffline);
                    tvNodeStatusBadge.setTextColor(ContextCompat.getColor(requireContext(), R.color.red_text));
                    showHint(getString(R.string.Stake_poolSyncError, e.getMessage() != null ? e.getMessage() : ""));
                });
            }
        });
    }

    private void fetchPoolInfoOnly() {
        Request req = new Request.Builder().url(BRConstants.STAKING_API_BASE + "/info").get().build();
        try (Response resp = HTTP_CLIENT.newCall(req).execute()) {
            ResponseBody body = resp.body();
            String bodyStr = body != null ? body.string() : "";
            if (!resp.isSuccessful()) return;
            JSONObject pool = new JSONObject(bodyStr);
            if (!pool.optBoolean("ok", false)) return;
            mainHandler.post(() -> {
                if (!isAdded() || getActivity() == null || getView() == null) return;
                setLoading(false, null);
                applyPoolOverviewUi(pool);
            });
        } catch (Exception e) {
            Timber.w(e, "timber: fetchPoolInfoOnly failed");
            mainHandler.post(() -> {
                if (!isAdded() || getView() == null) return;
                setLoading(false, null);
            });
        }
    }

    private void applyStatusResponse(final JSONObject json) {
        mainHandler.post(() -> {
            if (!isAdded() || getActivity() == null || getView() == null) return;
            setLoading(false, null);

            depositAddress = json.optString("depositAddress", "");
            stakedSat = json.optLong("stakedSat", 0L);
            pendingSat = json.optLong("pendingSat", 0L);
            rewardSat = json.optLong("rewardSat", 0L);
            totalWithdrawableSat = json.optLong("totalWithdrawableSat", stakedSat + rewardSat);
            boolean isActiveStaker = json.optBoolean("isActiveStaker", false);

            JSONObject pool = json.optJSONObject("pool");
            if (pool != null) {
                applyPoolOverviewUi(pool);
            }

            tvDepositAddress.setText(TextUtils.isEmpty(depositAddress) ? getString(R.string.Stake_unavailable) : depositAddress);
            tvStakedBalance.setText(formatDisplayAeth(stakedSat));
            tvRewardsBalance.setText("+" + formatDisplayAeth(rewardSat));
            tvPendingBalance.setText(formatDisplayAeth(pendingSat));
            tvWithdrawableBalance.setText(formatDisplayAeth(totalWithdrawableSat));

            if (isActiveStaker) {
                tvStakerBadge.setText(R.string.Stake_statusActive);
                tvStakerBadge.setTextColor(ContextCompat.getColor(requireContext(), R.color.green_text));
            } else if (pendingSat > 0) {
                tvStakerBadge.setText(R.string.Stake_statusPending);
                tvStakerBadge.setTextColor(ContextCompat.getColor(requireContext(), R.color.litecoin_litewallet_blue));
            } else {
                tvStakerBadge.setText(R.string.Stake_statusNotStaking);
                tvStakerBadge.setTextColor(ContextCompat.getColor(requireContext(), R.color.light_gray));
            }

            renderRecentActivity(json.optJSONArray("recentDeposits"), json.optJSONArray("recentWithdrawals"));
        });
    }

    private void applyPoolOverviewUi(JSONObject pool) {
        minStakeSat = pool.optLong("minStakeSat", DEFAULT_MIN_STAKE_SAT);
        requiredConfirmations = pool.optInt("requiredConfirmations", 10);
        feePercent = pool.optInt("feePercent", 1);
        long totalStakedSat = pool.optLong("totalStakedSat", 0L);
        int activeStakers = pool.optInt("activeStakers", 0);
        boolean nodeActive = pool.optBoolean("nodeStakingActive", false);
        double apy = pool.optDouble("estimatedApyPercent", 0.0);

        tvApy.setText(apy > 0 ? String.format(Locale.US, "%.2f%%", apy) : "--%");
        tvPoolFee.setText(String.format(Locale.US, "%d%%", feePercent));
        tvMinStake.setText(String.format(Locale.US, "%.0f AETH", (double) minStakeSat / SAT_PER_AETH));
        tvPoolTvl.setText(getString(R.string.Stake_poolTvlFormat, formatDisplayAeth(totalStakedSat), activeStakers));

        if (nodeActive) {
            tvNodeStatusBadge.setText(R.string.Stake_nodeActive);
            tvNodeStatusBadge.setTextColor(ContextCompat.getColor(requireContext(), R.color.green_text));
        } else {
            tvNodeStatusBadge.setText(R.string.Stake_nodeStandby);
            tvNodeStatusBadge.setTextColor(ContextCompat.getColor(requireContext(), R.color.litecoin_litewallet_blue));
        }
    }

    private void renderRecentActivity(@Nullable JSONArray deposits, @Nullable JSONArray withdrawals) {
        StringBuilder sb = new StringBuilder();
        SimpleDateFormat sdf = new SimpleDateFormat("dd MMM HH:mm", Locale.getDefault());

        int count = 0;
        if (withdrawals != null) {
            for (int i = 0; i < withdrawals.length() && count < 4; i++) {
                JSONObject w = withdrawals.optJSONObject(i);
                if (w == null) continue;
                long amt = w.optLong("amount_sat", 0L);
                String status = w.optString("status", "");
                long ts = w.optLong("created_at", 0L) * 1000L;
                if (sb.length() > 0) sb.append('\n');
                sb.append(getString(R.string.Stake_unstakeActivityFormat, formatDisplayAeth(amt), status, ts > 0 ? sdf.format(new Date(ts)) : ""));
                count++;
            }
        }
        if (deposits != null) {
            for (int i = 0; i < deposits.length() && count < 8; i++) {
                JSONObject d = deposits.optJSONObject(i);
                if (d == null) continue;
                long amt = d.optLong("amount_sat", 0L);
                int confs = d.optInt("confirmations", 0);
                boolean credited = d.optInt("credited", 0) == 1;
                long ts = d.optLong("created_at", 0L) * 1000L;
                String state = credited ? getString(R.string.Stake_stateActive) : getString(R.string.Stake_stateConfFormat, confs, requiredConfirmations);
                if (sb.length() > 0) sb.append('\n');
                sb.append(getString(R.string.Stake_depositActivityFormat, formatDisplayAeth(amt), state, ts > 0 ? sdf.format(new Date(ts)) : ""));
                count++;
            }
        }
        tvRecentActivity.setText(sb.length() > 0 ? sb.toString() : getString(R.string.Stake_noActivity));
    }

    private void fillPercentage(int percent) {
        clearHint();
        long base = walletSpendableSat > 0 ? walletSpendableSat : totalWithdrawableSat;
        if (base <= 0) {
            showHint(getString(R.string.Stake_errNoBalanceForPct));
            return;
        }
        long targetSat = (base * percent) / 100L;
        if (percent == 100 && walletSpendableSat > 0 && walletMaxOutputSat > 0 && walletMaxOutputSat < targetSat) {
            targetSat = walletMaxOutputSat;
        }
        etStakeAmount.setText(formatInputAeth(targetSat));
    }

    private void fillMaxWallet() {
        clearHint();
        long target = walletMaxOutputSat > 0 ? walletMaxOutputSat : walletSpendableSat;
        if (target <= 0) {
            showHint(getString(R.string.Stake_errZeroWallet));
            return;
        }
        etStakeAmount.setText(formatInputAeth(target));
    }

    private void fillAllStaked() {
        clearHint();
        if (totalWithdrawableSat <= 0) {
            showHint(getString(R.string.Stake_errNoWithdrawable));
            return;
        }
        etStakeAmount.setText(formatInputAeth(totalWithdrawableSat));
    }

    private void onStakeClicked() {
        clearHint();
        hideKeyboard();
        final Activity activity = getActivity();
        if (activity == null || actionInFlight) return;

        if (TextUtils.isEmpty(depositAddress)) {
            showHint(getString(R.string.Stake_errDepositLoading));
            fetchPoolStatus();
            return;
        }

        long amountSat;
        try {
            amountSat = parseAmountToSatoshis(etStakeAmount.getText().toString());
        } catch (IllegalArgumentException e) {
            showHint(e.getMessage());
            return;
        }

        if (amountSat <= 0) {
            showHint(getString(R.string.Stake_errEnterAmount));
            return;
        }

        long projectedTotalSat = stakedSat + pendingSat + amountSat;
        if (projectedTotalSat < minStakeSat) {
            long minAeth = minStakeSat / SAT_PER_AETH;
            showHint(getString(R.string.Stake_errMinStake, minAeth));
            return;
        }

        if (amountSat < MIN_TOPUP_SAT) {
            showHint(getString(R.string.Stake_errMinDeposit));
            return;
        }

        if (walletSpendableSat > 0 && amountSat > walletSpendableSat) {
            showHint(getString(R.string.Stake_errExceedsWallet, formatDisplayAeth(walletSpendableSat)));
            return;
        }

        if (!BRWalletManager.getInstance().isCreated()) {
            showHint(getString(R.string.Stake_errWalletSyncing));
            return;
        }

        Timber.d("timber: initiating stake deposit of %d sat to %s", amountSat, depositAddress);
        TransactionItem item = new TransactionItem(depositAddress, null, amountSat, null, false, "Aetheris Staking Deposit");
        BRSender.getInstance().sendTransaction(activity, item);

        mainHandler.removeCallbacks(stakePostRefreshRunnable);
        mainHandler.postDelayed(stakePostRefreshRunnable, 4500);
    }

    private void onUnstakeClicked() {
        clearHint();
        hideKeyboard();
        final Activity activity = getActivity();
        if (activity == null || actionInFlight) return;

        if (TextUtils.isEmpty(ownerAddress)) {
            showHint(getString(R.string.Stake_errAddressInit));
            fetchPoolStatus();
            return;
        }

        if (totalWithdrawableSat <= 0) {
            showHint(getString(R.string.Stake_errNoWithdrawableRewards));
            return;
        }

        final long amountSat;
        try {
            amountSat = parseAmountToSatoshis(etStakeAmount.getText().toString());
        } catch (IllegalArgumentException e) {
            showHint(e.getMessage());
            return;
        }

        if (amountSat < MIN_UNSTAKE_SAT) {
            showHint(getString(R.string.Stake_errMinWithdraw));
            return;
        }

        if (amountSat > totalWithdrawableSat) {
            showHint(getString(R.string.Stake_errExceedsWithdrawable, formatDisplayAeth(totalWithdrawableSat)));
            return;
        }

        final String promptMsg = getString(R.string.Stake_confirmUnstakeFormat, formatDisplayAeth(amountSat));
        AuthManager.getInstance().authPrompt(activity, "", promptMsg, false, false, new BRAuthCompletion() {
            @Override
            public void onComplete() {
                mainHandler.post(() -> {
                    if (!isAdded() || getActivity() == null || getView() == null) return;
                    startSignedUnstake(activity, amountSat);
                });
            }

            @Override
            public void onCancel() {
                mainHandler.post(() -> {
                    if (!isAdded() || getActivity() == null || getView() == null) return;
                    showHint(getString(R.string.Stake_errUnstakeCancelled));
                });
            }
        });
    }

    private void startSignedUnstake(final Activity activity, final long amountSat) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post(() -> startSignedUnstake(activity, amountSat));
            return;
        }
        if (!isAdded() || getActivity() == null || getView() == null) return;
        setBusy(true, getString(R.string.Stake_signingUnstake));

        final Runnable unstakeWork = new Runnable() {
            @Override
            public void run() {
                byte[] nullTerminatedSeed = null;
                try {
                    PostAuth.getInstance().setStakeUnstakeTasks(this, () -> {
                        mainHandler.post(() -> {
                            if (isAdded() && getActivity() != null && getView() != null) {
                                setBusy(false, null);
                                showHint(getString(R.string.Stake_errUnlockCancelled));
                            }
                        });
                    });

                    byte[] rawPhrase = BRKeyStore.getPhrase(activity, BRConstants.STAKE_UNSTAKE_REQUEST_CODE);
                    PostAuth.getInstance().setStakeUnstakeTasks(null, null);

                    if (rawPhrase == null || rawPhrase.length < 10) {
                        throw new IllegalStateException(getString(R.string.Stake_errKeyStorePhrase));
                    }
                    nullTerminatedSeed = TypesConverter.getNullTerminatedPhrase(rawPhrase);

                    long timestampMs = System.currentTimeMillis();
                    String nonce = generateHexNonce(16);
                    String message = "aetheris-stake:unstake:" + ownerAddress + ":" + amountSat + ":" + timestampMs + ":" + nonce;

                    byte[] signatureBytes = BRWalletManager.getInstance().signMessageWithFirstKey(nullTerminatedSeed, message);
                    if (signatureBytes == null || signatureBytes.length != 65) {
                        throw new IllegalStateException(getString(R.string.Stake_errSignFailed));
                    }
                    String signatureBase64 = Base64.encodeToString(signatureBytes, Base64.NO_WRAP);

                    JSONObject payload = new JSONObject();
                    payload.put("ownerAddress", ownerAddress);
                    payload.put("amountSat", amountSat);
                    payload.put("timestampMs", timestampMs);
                    payload.put("nonce", nonce);
                    payload.put("signature", signatureBase64);

                    Request req = new Request.Builder()
                            .url(BRConstants.STAKING_API_BASE + "/unstake")
                            .post(RequestBody.create(payload.toString(), JSON_MEDIA_TYPE))
                            .build();

                    try (Response resp = HTTP_CLIENT.newCall(req).execute()) {
                        ResponseBody body = resp.body();
                        String bodyStr = body != null ? body.string() : "";
                        JSONObject json = bodyStr.isEmpty() ? new JSONObject() : new JSONObject(bodyStr);
                        if (!resp.isSuccessful() || !json.optBoolean("ok", false)) {
                            String err = json.optString("error", "HTTP " + resp.code());
                            throw new IOException(err);
                        }

                        final String txid = json.optString("txid", "");
                        final long sentSat = json.optLong("sentSat", amountSat);

                        BRWalletManager.getInstance().refreshBalance(activity);

                        mainHandler.post(() -> {
                            if (!isAdded() || getActivity() == null || getView() == null || activity.isFinishing() || activity.isDestroyed()) return;
                            setBusy(false, null);
                            etStakeAmount.setText("");
                            BRDialog.showCustomDialog(
                                    activity,
                                    getString(R.string.Stake_successTitle),
                                    getString(R.string.Stake_unstakeSuccessFormat, formatDisplayAeth(sentSat), txid),
                                    getString(R.string.Stake_okButton),
                                    null,
                                    brDialogView -> brDialogView.dismissWithAnimation(),
                                    null,
                                    null,
                                    0
                            );
                            refreshWalletAndPoolStatus();
                        });
                    }
                } catch (UserNotAuthenticatedException e) {
                    // Android KeyStore lockscreen was launched with STAKE_UNSTAKE_REQUEST_CODE;
                    // PostAuth.onStakeUnstakeAuth() will resume this Runnable automatically once unlocked.
                    Timber.i("timber: awaiting OS KeyStore authentication for unstake");
                } catch (Exception e) {
                    PostAuth.getInstance().setStakeUnstakeTasks(null, null);
                    Timber.e(e, "timber: startSignedUnstake error");
                    final String msg = e.getMessage() != null ? e.getMessage() : getString(R.string.Stake_errUnstakeFailed);
                    ErrorReporter.reportTyped(activity, "staking_error", "FragmentStake.unstake", msg, e);
                    mainHandler.post(() -> {
                        if (!isAdded() || getActivity() == null || getView() == null || activity.isFinishing() || activity.isDestroyed()) return;
                        setBusy(false, null);
                        showHint(msg);
                        BRDialog.showCustomDialog(
                                activity,
                                getString(R.string.Stake_errorTitle),
                                msg,
                                getString(R.string.Stake_okButton),
                                null,
                                brDialogView -> brDialogView.dismissWithAnimation(),
                                null,
                                null,
                                0
                        );
                    });
                } finally {
                    if (nullTerminatedSeed != null) {
                        Arrays.fill(nullTerminatedSeed, (byte) 0);
                    }
                }
            }
        };

        BRExecutor.getInstance().forLightWeightBackgroundTasks().execute(unstakeWork);
    }

    private long parseAmountToSatoshis(String raw) {
        String clean = raw == null ? "" : raw.trim().replace(",", ".").replace(" ", "");
        if (clean.isEmpty()) {
            throw new IllegalArgumentException(getString(R.string.Stake_errEnterAmountGeneric));
        }
        try {
            BigDecimal aeth = new BigDecimal(clean);
            if (aeth.compareTo(BigDecimal.ZERO) <= 0) {
                throw new IllegalArgumentException(getString(R.string.Stake_errAmountPositive));
            }
            if (aeth.scale() > 8) {
                throw new IllegalArgumentException(getString(R.string.Stake_errMaxDecimals));
            }
            return aeth.multiply(BigDecimal.valueOf(SAT_PER_AETH))
                    .setScale(0, RoundingMode.UNNECESSARY)
                    .longValueExact();
        } catch (NumberFormatException | ArithmeticException e) {
            if (e.getMessage() != null && e.getMessage().contains("Rounding necessary")) {
                throw new IllegalArgumentException(getString(R.string.Stake_errMaxDecimals));
            }
            throw new IllegalArgumentException(getString(R.string.Stake_errInvalidFormat));
        }
    }

    private String generateHexNonce(int byteLen) {
        byte[] bytes = new byte[byteLen];
        secureRandom.nextBytes(bytes);
        StringBuilder sb = new StringBuilder(byteLen * 2);
        for (byte b : bytes) {
            sb.append(String.format(Locale.US, "%02x", b));
        }
        return sb.toString();
    }

    private static String formatDisplayAeth(long sat) {
        BigDecimal bd = BigDecimal.valueOf(sat).divide(BigDecimal.valueOf(SAT_PER_AETH), 4, RoundingMode.HALF_UP);
        DecimalFormatSymbols symbols = DecimalFormatSymbols.getInstance(Locale.US);
        DecimalFormat df = new DecimalFormat("#,##0.0000", symbols);
        return df.format(bd) + " AETH";
    }

    private static String formatInputAeth(long sat) {
        BigDecimal bd = BigDecimal.valueOf(sat).divide(BigDecimal.valueOf(SAT_PER_AETH), 8, RoundingMode.DOWN).stripTrailingZeros();
        if (bd.compareTo(BigDecimal.ZERO) == 0) return "0";
        return bd.toPlainString();
    }

    private void setLoading(boolean visible, @Nullable String msg) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post(() -> setLoading(visible, msg));
            return;
        }
        if (actionInFlight || !isAdded() || getView() == null || layoutLoading == null) return;
        layoutLoading.setVisibility(visible ? View.VISIBLE : View.GONE);
        if (msg != null && tvLoadingMsg != null) {
            tvLoadingMsg.setText(msg);
        }
    }

    private void setBusy(boolean busy, @Nullable String msg) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post(() -> setBusy(busy, msg));
            return;
        }
        actionInFlight = busy;
        if (!isAdded() || getView() == null) return;
        if (btnStartStake != null) btnStartStake.setEnabled(!busy);
        if (btnUnstake != null) btnUnstake.setEnabled(!busy);
        if (btnRefreshStake != null) btnRefreshStake.setEnabled(!busy);
        if (layoutLoading != null) layoutLoading.setVisibility(busy ? View.VISIBLE : View.GONE);
        if (msg != null && tvLoadingMsg != null) {
            tvLoadingMsg.setText(msg);
        }
    }

    private void showHint(String message) {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post(() -> showHint(message));
            return;
        }
        if (!isAdded() || getView() == null || tvErrorHint == null) return;
        tvErrorHint.setText(message);
        tvErrorHint.setVisibility(View.VISIBLE);
    }

    private void clearHint() {
        if (Looper.myLooper() != Looper.getMainLooper()) {
            mainHandler.post(this::clearHint);
            return;
        }
        if (!isAdded() || getView() == null || tvErrorHint == null) return;
        tvErrorHint.setText("");
        tvErrorHint.setVisibility(View.GONE);
    }

    private void hideKeyboard() {
        Activity activity = getActivity();
        View view = getView();
        if (activity == null || view == null) return;
        InputMethodManager imm = (InputMethodManager) activity.getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) {
            imm.hideSoftInputFromWindow(view.getWindowToken(), 0);
        }
    }
}
