package com.breadwallet.tools.adapter;

import android.app.Activity;
import android.content.Context;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.RelativeLayout;
import android.widget.TextView;

import androidx.constraintlayout.widget.ConstraintLayout;
import androidx.core.content.ContextCompat;
import androidx.recyclerview.widget.RecyclerView;

import com.breadwallet.R;
import com.breadwallet.presenter.entities.CurrencyEntity;
import com.breadwallet.presenter.entities.TxItem;
import com.breadwallet.tools.manager.BRSharedPrefs;
import com.breadwallet.tools.manager.PromptManager;
import com.breadwallet.tools.manager.TxManager;
import com.breadwallet.tools.sqlite.CurrencyDataSource;
import com.breadwallet.tools.threads.BRExecutor;
import com.breadwallet.tools.util.BRDateUtil;
import com.breadwallet.tools.util.Utils;
import com.breadwallet.wallet.BRPeerManager;
import com.platform.tools.KVStoreManager;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.text.DecimalFormat;
import java.text.DecimalFormatSymbols;
import java.util.ArrayList;
import java.util.Currency;
import java.util.Date;
import java.util.List;
import java.util.Locale;

import timber.log.Timber;

public class TransactionListAdapter
    extends RecyclerView.Adapter<RecyclerView.ViewHolder> {

    private static final long SAT_PER_AETH = 100_000_000L;

    private final Context mContext;
    private final int txResId;
    private final int syncingResId;
    private final int promptResId;
    private List<TxItem> backUpFeed;
    private List<TxItem> itemFeed;
    private final int txType = 0;
    private final int promptType = 1;
    private final int syncingType = 2;
    private boolean updatingReverseTxHash;
    private boolean updatingData;
    private int maxVisibleCount = Integer.MAX_VALUE;

    public TransactionListAdapter(Context mContext, List<TxItem> items) {
        this.txResId = R.layout.tx_item;
        this.syncingResId = R.layout.syncing_item;
        this.promptResId = R.layout.prompt_item;
        this.mContext = mContext;

        items = new ArrayList<>();
        init(items);
    }

    public void setItems(List<TxItem> items) {
        init(items);
    }

    public void setMaxVisibleCount(int maxCount) {
        this.maxVisibleCount = maxCount <= 0 ? Integer.MAX_VALUE : maxCount;
        notifyDataSetChanged();
    }

    private String lastQuery = "";
    private boolean[] lastSwitches = new boolean[]{false, false, false, false};

    private void init(List<TxItem> items) {
        if (items == null) items = new ArrayList<>();
        if (itemFeed == null) itemFeed = new ArrayList<>();
        if (backUpFeed == null) backUpFeed = new ArrayList<>();
        this.backUpFeed = new ArrayList<>(items);
        if (!Utils.isNullOrEmpty(lastQuery) || lastSwitches[0] || lastSwitches[1] || lastSwitches[2] || lastSwitches[3]) {
            filter(lastQuery, lastSwitches);
        } else {
            this.itemFeed = items;
        }
        updateTxHashes();
    }

    public void updateData() {
        if (updatingData) return;
        updatingData = true;
        BRExecutor.getInstance()
            .forLightWeightBackgroundTasks()
            .execute(new Runnable() {
                @Override
                public void run() {
                    long s = System.currentTimeMillis();
                    List<TxItem> newItems = new ArrayList<>(itemFeed);
                    for (int i = 0; i < newItems.size(); i++) {
                        TxItem item = newItems.get(i);
                        item.metaData = KVStoreManager.getInstance()
                            .getTxMetaData(mContext, item.getTxHash());
                        item.txReversed = Utils.reverseHex(
                            Utils.bytesToHex(item.getTxHash())
                        );
                    }
                    backUpFeed = newItems;
                    Timber.d(
                        "timber: updateData: newItems: %d, took: %s",
                        newItems.size(),
                        System.currentTimeMillis() - s
                    );
                    updatingData = false;
                }
            });
    }

    private void updateTxHashes() {
        if (updatingReverseTxHash) return;
        updatingReverseTxHash = true;
    }

    public List<TxItem> getItems() {
        return itemFeed;
    }

    @Override
    public RecyclerView.ViewHolder onCreateViewHolder(
        ViewGroup parent,
        int viewType
    ) {
        LayoutInflater inflater = ((Activity) mContext).getLayoutInflater();
        if (viewType == txType) {
            return new TxHolder(inflater.inflate(txResId, parent, false));
        } else if (viewType == promptType) {
            return new PromptHolder(inflater.inflate(promptResId, parent, false));
        } else if (viewType == syncingType) {
            return new SyncingProgressViewHolder(inflater.inflate(syncingResId, parent, false));
        }
        return null;
    }

    @Override
    public void onBindViewHolder(RecyclerView.ViewHolder holder, int position) {
        switch (holder.getItemViewType()) {
            case txType:
                setTexts((TxHolder) holder, position);
                break;
            case promptType:
                setPrompt((PromptHolder) holder);
                break;
            case syncingType:
                setSyncing((SyncingProgressViewHolder) holder);
                break;
        }
    }

    @Override
    public int getItemViewType(int position) {
        if (
            position == 0 &&
            TxManager.getInstance().currentPrompt ==
            PromptManager.PromptItem.SYNCING
        ) {
            return syncingType;
        } else if (
            position == 0 && TxManager.getInstance().currentPrompt != null
        ) {
            return promptType;
        } else {
            return txType;
        }
    }

    @Override
    public int getItemCount() {
        int total = TxManager.getInstance().currentPrompt == null
            ? itemFeed.size()
            : itemFeed.size() + 1;
        return Math.min(total, maxVisibleCount);
    }

    private void setTexts(final TxHolder holder, int position) {
        int idx = TxManager.getInstance().currentPrompt == null ? position : position - 1;
        TxItem item = itemFeed.get(idx);
        item.metaData = KVStoreManager.getInstance()
            .getTxMetaData(mContext, item.getTxHash());
        String commentString = (item.metaData == null || item.metaData.comment == null)
            ? ""
            : item.metaData.comment;

        boolean received = item.getSent() == 0;
        boolean isStaking = commentString.toLowerCase(Locale.US).contains("staking");

        if (isStaking) {
            holder.arrowIcon.setImageResource(R.drawable.ic_shield);
            holder.arrowIcon.setColorFilter(ContextCompat.getColor(mContext, R.color.cosmic_green));
            holder.sentReceived.setText(mContext.getString(R.string.Tx_stakingLabel));
        } else if (received) {
            holder.arrowIcon.setImageResource(R.drawable.ic_action_receive);
            holder.arrowIcon.setColorFilter(ContextCompat.getColor(mContext, R.color.cosmic_accent_blue));
            holder.sentReceived.setText(mContext.getString(R.string.Tx_receivedLabel));
        } else {
            holder.arrowIcon.setImageResource(R.drawable.ic_action_send);
            holder.arrowIcon.setColorFilter(ContextCompat.getColor(mContext, R.color.cosmic_red));
            holder.sentReceived.setText(mContext.getString(R.string.Tx_sentLabel));
        }

        String addr = "";
        if (received && item.getFrom() != null && item.getFrom().length > 0 && item.getFrom()[0] != null) {
            addr = item.getFrom()[0];
        } else if (item.getTo() != null && item.getTo().length > 0 && item.getTo()[0] != null) {
            addr = item.getTo()[0];
        }
        String shortAddr = shortenAddress(addr);

        int blockHeight = item.getBlockHeight();
        int confirms = blockHeight == Integer.MAX_VALUE
            ? 0
            : BRSharedPrefs.getLastBlockHeight(mContext) - blockHeight + 1;

        String statusLabel;
        if (!item.isValid()) {
            statusLabel = mContext.getString(R.string.Transaction_invalid);
        } else if (confirms <= 0) {
            int relayCount = BRPeerManager.getRelayCount(item.getTxHash());
            statusLabel = relayCount <= 0 ? "0%" : (relayCount == 1 ? "20%" : "40%");
        } else if (confirms == 1) {
            statusLabel = "60%";
        } else if (confirms == 2) {
            statusLabel = "80%";
        } else {
            statusLabel = mContext.getString(R.string.Transaction_complete);
        }

        long timeStamp = item.getTimeStamp() == 0
            ? System.currentTimeMillis()
            : item.getTimeStamp() * 1000L;
        CharSequence timeSpan = BRDateUtil.getCustomSpan(new Date(timeStamp));

        String dirPrefix = received
            ? mContext.getString(R.string.Tx_fromPrefix) + " "
            : mContext.getString(R.string.Tx_toPrefix) + " ";
        StringBuilder sub = new StringBuilder();
        if (!shortAddr.isEmpty()) {
            sub.append(dirPrefix).append(shortAddr).append(" · ");
        }
        sub.append(timeSpan).append(" · ").append(statusLabel);
        holder.account.setText(sub.toString());

        long satoshisAmount = received
            ? item.getReceived()
            : Math.max(0L, item.getSent() - item.getReceived());

        String sign = received ? "+" : "-";
        holder.amount.setText(sign + formatAeth(satoshisAmount));
        holder.amount.setTextColor(
            ContextCompat.getColor(mContext, received ? R.color.cosmic_green : R.color.cosmic_red)
        );

        String fiatText = formatFiat(satoshisAmount, sign);
        holder.timestamp.setText(fiatText);

        holder.divider.setVisibility(position == getItemCount() - 1 ? View.GONE : View.VISIBLE);
    }

    private String shortenAddress(String addr) {
        if (addr == null) return "";
        String trimmed = addr.trim();
        if (trimmed.length() <= 14) return trimmed;
        return trimmed.substring(0, 7) + "…" + trimmed.substring(trimmed.length() - 6);
    }

    private String formatAeth(long sat) {
        BigDecimal bd = BigDecimal.valueOf(sat).divide(BigDecimal.valueOf(SAT_PER_AETH), 4, RoundingMode.HALF_UP)
            .stripTrailingZeros();
        if (bd.scale() < 2) {
            bd = bd.setScale(2, RoundingMode.UNNECESSARY);
        }
        DecimalFormatSymbols symbols = DecimalFormatSymbols.getInstance(Locale.US);
        DecimalFormat df = new DecimalFormat("#,##0.00##", symbols);
        return df.format(bd) + " AETH";
    }

    private String formatFiat(long sat, String sign) {
        String iso = BRSharedPrefs.getIsoSymbol(mContext);
        CurrencyDataSource ds = CurrencyDataSource.getInstance(mContext);
        CurrencyEntity ent = ds.getCurrencyByIso(iso);
        if (ent == null || ent.rate <= 0f) {
            ent = ds.getCurrencyByIso("USD");
            iso = "USD";
        }
        String sym = "$";
        try {
            sym = Currency.getInstance(iso).getSymbol();
        } catch (Exception ignored) {
        }
        if (ent == null || ent.rate <= 0f) {
            return sign + sym + "0.00";
        }
        double value = (sat / (double) SAT_PER_AETH) * ent.rate;
        return sign + sym + DecimalFormatSymbolsHolder.format(value) + " " + iso;
    }

    private static class DecimalFormatSymbolsHolder {
        static String format(double v) {
            return new DecimalFormat("#,##0.00", DecimalFormatSymbols.getInstance(Locale.US)).format(v);
        }
    }

    private void setPrompt(final PromptHolder prompt) {
        prompt.mainLayout.setVisibility(View.GONE);
    }

    private void setSyncing(final SyncingProgressViewHolder syncing) {
        TxManager.getInstance().syncingProgressViewHolder = syncing;
        syncing.mainLayout.setBackgroundResource(R.drawable.bg_cosmic_card);
    }

    public void filterBy(String query, boolean[] switches) {
        filter(query, switches);
    }

    public void resetFilter() {
        lastQuery = "";
        lastSwitches = new boolean[]{false, false, false, false};
        itemFeed = backUpFeed;
        notifyDataSetChanged();
    }

    private void filter(final String query, final boolean[] switches) {
        long start = System.currentTimeMillis();
        String lowerQuery = query == null ? "" : query.toLowerCase(Locale.US).trim();
        lastQuery = lowerQuery;
        lastSwitches = switches != null ? switches : new boolean[]{false, false, false, false};
        if (
            Utils.isNullOrEmpty(lowerQuery) &&
            !lastSwitches[0] &&
            !lastSwitches[1] &&
            !lastSwitches[2] &&
            !lastSwitches[3]
        ) {
            resetFilter();
            return;
        }
        int switchesON = 0;
        for (boolean i : switches) if (i) switchesON++;

        final List<TxItem> filteredList = new ArrayList<>();
        for (int i = 0; i < backUpFeed.size(); i++) {
            TxItem item = backUpFeed.get(i);
            boolean matchesHash =
                item.getTxHashHexReversed() != null &&
                item.getTxHashHexReversed().toLowerCase(Locale.US).contains(lowerQuery);
            String from0 = (item.getFrom() != null && item.getFrom().length > 0 && item.getFrom()[0] != null)
                ? item.getFrom()[0].toLowerCase(Locale.US) : "";
            String to0 = (item.getTo() != null && item.getTo().length > 0 && item.getTo()[0] != null)
                ? item.getTo()[0].toLowerCase(Locale.US) : "";
            boolean matchesAddress = from0.contains(lowerQuery) || to0.contains(lowerQuery);
            boolean matchesMemo =
                item.metaData != null &&
                item.metaData.comment != null &&
                item.metaData.comment.toLowerCase(Locale.US).contains(lowerQuery);

            if (matchesHash || matchesAddress || matchesMemo) {
                if (switchesON == 0) {
                    filteredList.add(item);
                } else {
                    boolean willAdd = true;
                    if (switches[0] && (item.getSent() - item.getReceived() <= 0)) {
                        willAdd = false;
                    }
                    if (switches[1] && (item.getSent() - item.getReceived() > 0)) {
                        willAdd = false;
                    }
                    int confirms = item.getBlockHeight() == Integer.MAX_VALUE
                        ? 0
                        : BRSharedPrefs.getLastBlockHeight(mContext) - item.getBlockHeight() + 1;
                    if (switches[2] && confirms >= 6) willAdd = false;
                    if (switches[3] && confirms < 6) willAdd = false;
                    if (willAdd) filteredList.add(item);
                }
            }
        }
        itemFeed = filteredList;
        notifyDataSetChanged();

        Timber.d(
            "timber: filter: %s took: %s",
            query,
            System.currentTimeMillis() - start
        );
    }

    private class TxHolder extends RecyclerView.ViewHolder {

        public LinearLayout mainLayout;
        public TextView sentReceived;
        public TextView amount;
        public TextView account;
        public TextView timestamp;
        public ImageView arrowIcon;
        public View divider;

        public TxHolder(View view) {
            super(view);
            mainLayout = view.findViewById(R.id.main_layout);
            sentReceived = view.findViewById(R.id.sent_received);
            amount = view.findViewById(R.id.amount);
            account = view.findViewById(R.id.account);
            timestamp = view.findViewById(R.id.timestamp);
            arrowIcon = view.findViewById(R.id.arrow_icon);
            divider = view.findViewById(R.id.tx_divider);
        }
    }

    public class PromptHolder extends RecyclerView.ViewHolder {

        public RelativeLayout mainLayout;

        public PromptHolder(View view) {
            super(view);
            mainLayout = (RelativeLayout) view.findViewById(R.id.main_layout);
        }
    }

    public class SyncingProgressViewHolder extends RecyclerView.ViewHolder {

        public RelativeLayout mainLayout;
        public ConstraintLayout constraintLayout;
        public TextView date;
        public TextView label;
        public ProgressBar progress;
        public TextView blockheightView;

        public SyncingProgressViewHolder(View view) {
            super(view);
            mainLayout = (RelativeLayout) view.findViewById(R.id.main_layout);
            constraintLayout = (ConstraintLayout) view.findViewById(R.id.syncing_layout);
            date = view.findViewById(R.id.sync_date);
            progress = (ProgressBar) view.findViewById(R.id.sync_progress);
            label = view.findViewById(R.id.syncing_label);
        }
    }
}
