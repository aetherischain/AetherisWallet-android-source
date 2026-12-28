package com.breadwallet.presenter.history

import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.TextView
import androidx.browser.customtabs.CustomTabsIntent
import androidx.recyclerview.widget.RecyclerView
import com.breadwallet.R
import com.breadwallet.presenter.activities.BreadActivity
import com.breadwallet.presenter.base.BaseFragment
import com.breadwallet.tools.animation.BRAnimator
import com.breadwallet.tools.manager.BRApiManager
import com.breadwallet.tools.manager.BRSharedPrefs
import com.breadwallet.tools.manager.BRSharedPrefs.OnIsoChangedListener
import com.breadwallet.tools.manager.TxManager
import com.breadwallet.tools.security.BRKeyStore
import com.breadwallet.tools.sqlite.CurrencyDataSource
import com.breadwallet.tools.sqlite.TransactionDataSource.OnTxAddedListener
import com.breadwallet.tools.threads.BRExecutor
import com.breadwallet.tools.util.BRConstants
import com.breadwallet.wallet.BRPeerManager
import com.breadwallet.wallet.BRPeerManager.OnTxStatusUpdate
import com.breadwallet.wallet.BRWalletManager
import com.breadwallet.wallet.BRWalletManager.OnBalanceChanged
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import timber.log.Timber
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.DecimalFormat
import java.text.DecimalFormatSymbols
import java.util.Currency
import java.util.Locale
import java.util.concurrent.TimeUnit

class HistoryFragment :
        BaseFragment<HistoryPresenter>(),
        OnBalanceChanged,
        OnTxStatusUpdate,
        OnIsoChangedListener,
        OnTxAddedListener,
        HistoryView {

    companion object {
        private const val SAT_PER_AETH = 100_000_000L
        private const val COLLAPSED_TX_LIMIT = 5
        private const val QUTRADE_WEB_URL = "https://qutrade.io/en/?market=aeth_usdt"
        private val HTTP_CLIENT = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    private val mainHandler = Handler(Looper.getMainLooper())

    private lateinit var recyclerView: RecyclerView
    private lateinit var heroBalanceCard: View
    private lateinit var btnHomeMenu: ImageButton
    private lateinit var currencyPill: TextView
    private lateinit var totalBalanceAmount: TextView
    private lateinit var totalBalanceSub: TextView
    private lateinit var assetWalletAeth: TextView
    private lateinit var assetWalletFiat: TextView
    private lateinit var assetStakeAeth: TextView
    private lateinit var assetStakeApy: TextView
    private lateinit var assetPriceUsd: TextView
    private lateinit var veziTotTxt: TextView
    private lateinit var txSearchInput: EditText
    private lateinit var emptyTxTxt: TextView

    private var spendableSat: Long = 0L
    private var stakingTotalSat: Long = 0L
    private var stakingApyPercent: Double = 0.0
    private var aethUsdPrice: Double = 0.0
    private var showAllTxs: Boolean = false

    private var lastStatusUpdateMs: Long = 0L
    private var lastSummaryRefreshMs: Long = 0L

    private val adapterObserver = object : RecyclerView.AdapterDataObserver() {
        override fun onChanged() = updateEmptyState()
        override fun onItemRangeInserted(positionStart: Int, itemCount: Int) = updateEmptyState()
        override fun onItemRangeRemoved(positionStart: Int, itemCount: Int) = updateEmptyState()
    }

    override fun onCreateView(
            inflater: LayoutInflater,
            container: ViewGroup?,
            savedInstanceState: Bundle?,
    ): View {
        return inflater.inflate(R.layout.fragment_history, container, false)
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        recyclerView = view.findViewById(R.id.recyclerView)
        heroBalanceCard = view.findViewById(R.id.heroBalanceCard)
        btnHomeMenu = view.findViewById(R.id.btnHomeMenu)
        currencyPill = view.findViewById(R.id.currencyPill)
        totalBalanceAmount = view.findViewById(R.id.totalBalanceAmount)
        totalBalanceSub = view.findViewById(R.id.totalBalanceSub)
        assetWalletAeth = view.findViewById(R.id.assetWalletAeth)
        assetWalletFiat = view.findViewById(R.id.assetWalletFiat)
        assetStakeAeth = view.findViewById(R.id.assetStakeAeth)
        assetStakeApy = view.findViewById(R.id.assetStakeApy)
        assetPriceUsd = view.findViewById(R.id.assetPriceUsd)
        veziTotTxt = view.findViewById(R.id.veziTotTxt)
        txSearchInput = view.findViewById(R.id.txSearchInput)
        emptyTxTxt = view.findViewById(R.id.emptyTxTxt)

        val btnTrimite = view.findViewById<View>(R.id.btnTrimite)
        val btnPrimeste = view.findViewById<View>(R.id.btnPrimeste)
        val btnCumpara = view.findViewById<View>(R.id.btnCumpara)
        val cardAethWallet = view.findViewById<View>(R.id.cardAethWallet)
        val cardAethStake = view.findViewById<View>(R.id.cardAethStake)
        val cardAethPrice = view.findViewById<View>(R.id.cardAethPrice)

        val breadActivity = requireActivity() as BreadActivity
        TxManager.getInstance().init(breadActivity, recyclerView)
        TxManager.getInstance().adapter?.setMaxVisibleCount(COLLAPSED_TX_LIMIT)
        TxManager.getInstance().adapter?.registerAdapterDataObserver(adapterObserver)

        btnHomeMenu.setOnClickListener {
            if (BRAnimator.isClickAllowed()) {
                BRAnimator.showMenuFragment(breadActivity)
            }
        }

        val swapDisplayCurrency = View.OnClickListener {
            if (!BRAnimator.isClickAllowed()) return@OnClickListener
            val nextPref = !BRSharedPrefs.getPreferredLTC(breadActivity)
            BRSharedPrefs.putPreferredLTC(breadActivity, nextPref)
            BRSharedPrefs.notifyIsoChanged("")
            renderSummary()
        }
        heroBalanceCard.setOnClickListener(swapDisplayCurrency)
        currencyPill.setOnClickListener(swapDisplayCurrency)

        cardAethWallet.setOnClickListener {
            if (BRAnimator.isClickAllowed()) {
                BRAnimator.showReceiveFragment(breadActivity, true)
            }
        }
        cardAethStake.setOnClickListener {
            if (BRAnimator.isClickAllowed()) {
                breadActivity.selectStakeTab()
            }
        }
        cardAethPrice.setOnClickListener { openQuTrade() }

        btnTrimite.setOnClickListener {
            if (BRAnimator.isClickAllowed()) {
                BRAnimator.showSendFragment(breadActivity, null)
            }
        }
        btnPrimeste.setOnClickListener {
            if (BRAnimator.isClickAllowed()) {
                BRAnimator.showReceiveFragment(breadActivity, true)
            }
        }
        btnCumpara.setOnClickListener { openQuTrade() }

        veziTotTxt.setOnClickListener { toggleTransactionsExpansion() }
        txSearchInput.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                val query = s?.toString()?.trim().orEmpty()
                val adapter = TxManager.getInstance().adapter ?: return
                if (query.isEmpty()) {
                    adapter.resetFilter()
                } else {
                    adapter.filterBy(query, booleanArrayOf(false, false, false, false))
                }
                updateEmptyState()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    override fun onDestroyView() {
        try {
            TxManager.getInstance().adapter?.unregisterAdapterDataObserver(adapterObserver)
        } catch (_: Exception) {
        }
        super.onDestroyView()
    }

    private fun openQuTrade() {
        val ctx = context ?: return
        val customTabsIntent = CustomTabsIntent.Builder().build()
        customTabsIntent.launchUrl(ctx, Uri.parse(QUTRADE_WEB_URL))
    }

    private fun toggleTransactionsExpansion() {
        showAllTxs = !showAllTxs
        val adapter = TxManager.getInstance().adapter
        if (showAllTxs) {
            adapter?.setMaxVisibleCount(Int.MAX_VALUE)
            veziTotTxt.setText(R.string.Home_collapse)
            txSearchInput.visibility = View.VISIBLE
        } else {
            adapter?.setMaxVisibleCount(COLLAPSED_TX_LIMIT)
            veziTotTxt.setText(R.string.Home_viewAll)
            txSearchInput.setText("")
            txSearchInput.visibility = View.GONE
            adapter?.resetFilter()
        }
        updateEmptyState()
    }

    private fun updateEmptyState() {
        if (!isAdded || view == null) return
        val count = TxManager.getInstance().adapter?.itemCount ?: 0
        emptyTxTxt.visibility = if (count == 0) View.VISIBLE else View.GONE
    }

    private fun addObservers() {
        BRWalletManager.getInstance().addBalanceChangedListener(this)
        BRPeerManager.getInstance().addStatusUpdateListener(this)
        BRSharedPrefs.addIsoChangedListener(this)
    }

    private fun removeObservers() {
        BRWalletManager.getInstance().removeListener(this)
        BRPeerManager.getInstance().removeListener(this)
        BRSharedPrefs.removeListener(this)
    }

    private fun registerAnalyticsError(errorString: String) {
        Timber.d("History Fragment: RegisterError : %s", errorString)
    }

    override fun onResume() {
        super.onResume()
        addObservers()

        if (this.activity == null) {
            registerAnalyticsError("null_in_history_fragment_on_resume")
        } else {
            TxManager.getInstance().onResume(this.activity)
            refreshSummaryData()
        }
    }

    override fun onPause() {
        super.onPause()
        removeObservers()
        mainHandler.removeCallbacksAndMessages(null)
    }

    override fun onBalanceChanged(balance: Long) {
        updateUI()
        refreshSummaryData()
    }

    override fun onStatusUpdate() {
        val now = System.currentTimeMillis()
        if (now - lastStatusUpdateMs < 2500L) {
            return
        }
        lastStatusUpdateMs = now
        val act = activity ?: return
        BRExecutor.getInstance().forBackgroundTasks().execute {
            TxManager.getInstance().updateTxList(act)
        }
        if (now - lastSummaryRefreshMs >= 5000L) {
            lastSummaryRefreshMs = now
            refreshSummaryData()
        }
    }

    override fun onIsoChanged(iso: String) {
        updateUI()
        refreshSummaryData()
    }

    override fun onTxAdded() {
        BRExecutor.getInstance().forBackgroundTasks().execute {
            if (this.activity == null) {
                registerAnalyticsError("null_in_history_fragment_on_tx_added")
            } else {
                TxManager.getInstance().updateTxList(this.activity)
            }
        }
        refreshSummaryData()
    }

    private fun updateUI() {
        BRExecutor.getInstance().forLightWeightBackgroundTasks().execute {
            if (this.activity == null) {
                registerAnalyticsError("null_in_history_fragment_update_ui")
            } else {
                Thread.currentThread().name =
                        Thread.currentThread().name + "HistoryFragment:updateUI"
                TxManager.getInstance().updateTxList(this.activity)
            }
        }
    }

    private fun refreshSummaryData() {
        val act = activity ?: return
        BRExecutor.getInstance().forLightWeightBackgroundTasks().execute {
            var walletBal = BRWalletManager.getInstance().getBalance(act)
            if (walletBal <= 0L) {
                walletBal = BRSharedPrefs.getCatchedBalance(act)
            }
            spendableSat = walletBal.coerceAtLeast(0L)

            val iso = BRSharedPrefs.getIsoSymbol(act)
            val ds = CurrencyDataSource.getInstance(act)
            var rateEntity = ds.getCurrencyByIso(iso)
            if (rateEntity == null || rateEntity.rate <= 0f) {
                rateEntity = ds.getCurrencyByIso("USD")
            }
            var liveRate = rateEntity?.rate?.toDouble() ?: 0.0
            if (liveRate <= 0.0) {
                try {
                    val fetched = BRApiManager.fetchAethPriceFromQuTrade(act)
                    if (fetched > 0.0) liveRate = fetched
                } catch (_: Exception) {
                }
            }
            if (liveRate > 0.0) {
                aethUsdPrice = liveRate
            }

            try {
                val mpk = BRKeyStore.getMasterPublicKey(act)
                if (mpk != null && mpk.isNotEmpty()) {
                    val firstAddr = BRWalletManager.getFirstAddress(mpk)
                    if (!firstAddr.isNullOrEmpty()) {
                        val req = Request.Builder()
                            .url("${BRConstants.STAKING_API_BASE}/status/$firstAddr")
                            .get()
                            .build()
                        HTTP_CLIENT.newCall(req).execute().use { resp ->
                            val bodyStr = resp.body?.string().orEmpty()
                            if (resp.isSuccessful && bodyStr.isNotEmpty()) {
                                val json = JSONObject(bodyStr)
                                if (json.optBoolean("ok", false)) {
                                    val staked = json.optLong("stakedSat", 0L)
                                    val pending = json.optLong("pendingSat", 0L)
                                    val reward = json.optLong("rewardSat", 0L)
                                    stakingTotalSat = staked + pending + reward
                                    val pool = json.optJSONObject("pool")
                                    if (pool != null) {
                                        stakingApyPercent = pool.optDouble("estimatedApyPercent", 0.0)
                                    }
                                }
                            }
                        }
                    }
                }
            } catch (e: Exception) {
                Timber.d(e, "timber: staking summary fetch skipped")
            }

            mainHandler.post { renderSummary() }
        }
    }

    private fun renderSummary() {
        val act = activity ?: return
        if (!isAdded || view == null) return

        val iso = BRSharedPrefs.getIsoSymbol(act)
        val aethPreferred = BRSharedPrefs.getPreferredLTC(act)
        val ds = CurrencyDataSource.getInstance(act)
        val selectedEntity = ds.getCurrencyByIso(iso)
        val effectiveIso = if (selectedEntity != null && selectedEntity.rate > 0f) iso else "USD"
        val effectiveRate = if (selectedEntity != null && selectedEntity.rate > 0f) selectedEntity.rate.toDouble() else aethUsdPrice

        val totalPortfolioSat = spendableSat + stakingTotalSat
        val primaryPortfolioAeth = formatAeth(totalPortfolioSat, 2)
        val primaryPortfolioFiat = formatFiat(totalPortfolioSat, effectiveRate, effectiveIso)

        currencyPill.text = if (aethPreferred) "AETH ⇄ $effectiveIso" else "$effectiveIso ⇄ AETH"
        if (aethPreferred) {
            totalBalanceAmount.text = primaryPortfolioAeth
        } else {
            totalBalanceAmount.text = primaryPortfolioFiat
        }

        val subParts = StringBuilder()
        if (aethPreferred) {
            subParts.append(primaryPortfolioFiat)
        } else {
            subParts.append(primaryPortfolioAeth)
        }
        if (stakingTotalSat > 0L) {
            subParts.append("  ·  ").append(getString(R.string.Home_availableLabel)).append(": ").append(formatAethShort(spendableSat))
                .append("  ·  ").append(getString(R.string.Home_stakingShortLabel)).append(": ").append(formatAethShort(stakingTotalSat))
        } else if (effectiveRate > 0.0) {
            subParts.append("  ·  1 AETH = ").append(formatUnitPrice(effectiveRate, "USD"))
        }
        totalBalanceSub.text = subParts.toString()

        assetWalletAeth.text = formatAeth(spendableSat, 2)
        assetWalletFiat.text = formatFiat(spendableSat, effectiveRate, effectiveIso)
        assetStakeAeth.text = formatAeth(stakingTotalSat, 2)
        assetStakeApy.text = if (stakingApyPercent > 0.0) {
            String.format(Locale.US, "APY %.1f%%", stakingApyPercent)
        } else {
            getString(R.string.Home_minStakeShort)
        }
        assetPriceUsd.text = if (aethUsdPrice > 0.0) formatUnitPrice(aethUsdPrice, "USD") else "$--"
    }

    private fun formatAeth(sat: Long, minDecimals: Int): String {
        val bd = BigDecimal.valueOf(sat).divide(BigDecimal.valueOf(SAT_PER_AETH), 4, RoundingMode.HALF_UP)
        val symbols = DecimalFormatSymbols.getInstance(Locale.US)
        val pattern = if (minDecimals >= 4) "#,##0.0000" else "#,##0.00##"
        return DecimalFormat(pattern, symbols).format(bd) + " AETH"
    }

    private fun formatAethShort(sat: Long): String {
        val bd = BigDecimal.valueOf(sat).divide(BigDecimal.valueOf(SAT_PER_AETH), 2, RoundingMode.HALF_UP)
        return DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.US)).format(bd)
    }

    private fun formatFiat(sat: Long, rate: Double, isoCode: String): String {
        val symbol = try {
            Currency.getInstance(isoCode).symbol
        } catch (_: Exception) {
            "$"
        }
        if (rate <= 0.0) return "${symbol}0.00"
        val value = (sat.toDouble() / SAT_PER_AETH) * rate
        return symbol + DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.US)).format(value)
    }

    private fun formatUnitPrice(rate: Double, isoCode: String): String {
        val symbol = try {
            Currency.getInstance(isoCode).symbol
        } catch (_: Exception) {
            "$"
        }
        val df = DecimalFormat("#,##0.########", DecimalFormatSymbols.getInstance(Locale.US))
        return symbol + df.format(rate)
    }

    override fun initPresenter() = HistoryPresenter(this)
}
