package com.breadwallet.presenter.terminal

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.fragment.app.Fragment
import com.breadwallet.R
import com.breadwallet.tools.manager.BRSharedPrefs
import com.breadwallet.tools.sqlite.PeerDataSource
import com.breadwallet.tools.threads.BRExecutor
import com.breadwallet.wallet.BRPeerManager
import java.net.InetAddress
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Locale

class TerminalFragment : Fragment() {

    private lateinit var syncStatusText: TextView
    private lateinit var nodesListText: TextView
    private lateinit var syncProgressBar: ProgressBar
    private lateinit var refreshPeersBtn: Button
    private val handler = Handler(Looper.getMainLooper())
    private var cachedDbPeerCount: Int = 0

    private val updateRunnable = object : Runnable {
        override fun run() {
            updateStatus()
            handler.postDelayed(this, 2000)
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View? {
        val view = inflater.inflate(R.layout.fragment_terminal, container, false)
        syncStatusText = view.findViewById(R.id.sync_status_text)
        nodesListText = view.findViewById(R.id.nodes_list_text)
        syncProgressBar = view.findViewById(R.id.sync_progress_bar)
        refreshPeersBtn = view.findViewById(R.id.btn_refresh_peers)

        refreshPeersBtn.setOnClickListener {
            val ctx = context ?: return@setOnClickListener
            refreshPeersBtn.isEnabled = false
            Toast.makeText(ctx, getString(R.string.Terminal_refreshingToast), Toast.LENGTH_SHORT).show()
            BRExecutor.getInstance().forLightWeightBackgroundTasks().execute {
                try {
                    PeerDataSource.getInstance(ctx).deleteAllPeers()
                    BRPeerManager.getInstance().updateFixedPeer(ctx)
                } finally {
                    handler.post {
                        if (isAdded) {
                            refreshPeersBtn.isEnabled = true
                            updateStatus()
                        }
                    }
                }
            }
        }
        return view
    }

    override fun onResume() {
        super.onResume()
        BRExecutor.getInstance().forLightWeightBackgroundTasks().execute {
            val ctx = context ?: return@execute
            cachedDbPeerCount = PeerDataSource.getInstance(ctx).allPeers.size
        }
        handler.post(updateRunnable)
    }

    override fun onPause() {
        super.onPause()
        handler.removeCallbacks(updateRunnable)
    }

    private fun updateStatus() {
        val context = context ?: return
        val currentHeight = BRPeerManager.getCurrentBlockHeight()
        val estimatedHeight = BRPeerManager.getEstimatedBlockHeight()
        val startHeight = BRSharedPrefs.getStartHeight(context)
        val progressRaw = BRPeerManager.syncProgress(startHeight)
        val progress = (progressRaw * 100).toInt().coerceIn(0, 100)

        val isConnected = BRPeerManager.getInstance().isConnected
        val downloadPeer = BRPeerManager.getInstance().currentPeerName ?: "-"

        val statusWord = if (isConnected) {
            getString(R.string.Terminal_statusConnected)
        } else {
            getString(R.string.Terminal_statusConnecting)
        }
        syncStatusText.text = getString(
            R.string.Terminal_statusFormat,
            statusWord,
            progress,
            currentHeight,
            estimatedHeight,
            downloadPeer,
            cachedDbPeerCount
        )
        syncProgressBar.progress = progress

        val peers = BRPeerManager.getInstance().connectedPeers
        val nodesInfo = StringBuilder()
        if (peers != null && peers.isNotEmpty()) {
            nodesInfo.append(getString(R.string.Terminal_totalPeersFormat, peers.size)).append("\n\n")
            for (peer in peers) {
                try {
                    val addrBytes = peer.peerAddress
                    val host = InetAddress.getByAddress(addrBytes).hostAddress?.replace("/", "") ?: "unknown"
                    val portBytes = peer.peerPort
                    val port = if (portBytes != null && portBytes.size >= 2) {
                        ByteBuffer.wrap(portBytes, 0, 2).order(ByteOrder.nativeOrder()).short.toInt() and 0xFFFF
                    } else {
                        25198
                    }
                    nodesInfo.append("> ").append(host).append(':').append(port).append('\n')
                } catch (_: Exception) {
                    nodesInfo.append("> ").append(getString(R.string.Terminal_unknownPeer)).append('\n')
                }
            }
        } else {
            nodesInfo.append(getString(R.string.Terminal_searchingPeers))
        }
        nodesListText.text = nodesInfo.toString()
    }
}
