package com.smartcast.tvreceiver.miracast

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.wifi.p2p.WifiP2pDevice
import android.net.wifi.p2p.WifiP2pManager
import android.os.Build
import android.os.Looper
import com.smartcast.tvreceiver.model.MiracastCapabilityState

/**
 * Manages Wi-Fi Direct (WifiP2pManager) lifecycle, the RTSP Sink server,
 * and checks whether this app holds system-level Miracast Sink privileges.
 */
class MiracastSinkManager(
    private val context: Context,
    private val rtspListener: MiracastRtspListener,
    private val onStateChanged: (MiracastCapabilityState, String) -> Unit
) {
    private val p2pManager: WifiP2pManager? =
        context.getSystemService(Context.WIFI_P2P_SERVICE) as? WifiP2pManager
    private var channel: WifiP2pManager.Channel? = null
    private var rtspServer: MiracastRtspSinkServer? = null
    private var receiverRegistered = false

    @Volatile
    var capabilityState: MiracastCapabilityState = MiracastCapabilityState.INITIALIZING
        private set

    val rtspPort: Int
        get() = rtspServer?.actualPort ?: WfdCapabilities.DEFAULT_RTSP_PORT

    private val hasSystemWfdPermission: Boolean
        get() = context.checkSelfPermission("android.permission.CONFIGURE_WIFI_DISPLAY") ==
            PackageManager.PERMISSION_GRANTED

    private val p2pReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            when (intent?.action) {
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> {
                    p2pManager?.requestConnectionInfo(channel) { info ->
                        if (info != null && info.groupFormed) {
                            val role = if (info.isGroupOwner) "GO" else "Client"
                            updateState(
                                MiracastCapabilityState.SOURCE_CONNECTED,
                                "Wi-Fi Direct 已组网 ($role): ${info.groupOwnerAddress?.hostAddress ?: ""}"
                            )
                        }
                    }
                }
                WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION -> {
                    val device: WifiP2pDevice? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(WifiP2pManager.EXTRA_WIFI_P2P_DEVICE, WifiP2pDevice::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(WifiP2pManager.EXTRA_WIFI_P2P_DEVICE)
                    }
                    if (device != null) {
                        rtspListener.onMiracastLog("本机 P2P 名称: ${device.deviceName}")
                    }
                }
            }
        }
    }

    fun start() {
        // Start RTSP Sink server (works without system privileges)
        if (rtspServer == null) {
            rtspServer = MiracastRtspSinkServer(rtspListener).also { it.start() }
        }

        if (p2pManager == null) {
            updateState(
                MiracastCapabilityState.UNAVAILABLE,
                "设备不支持 Wi-Fi Direct，仅保留 RTSP Sink 框架"
            )
            return
        }

        if (channel == null) {
            channel = p2pManager.initialize(context, Looper.getMainLooper(), null)
        }

        registerReceiverIfNeeded()

        val initialState = if (hasSystemWfdPermission) {
            MiracastCapabilityState.SYSTEM_API_AVAILABLE
        } else {
            MiracastCapabilityState.P2P_READY_LIMITED
        }
        val msg = if (hasSystemWfdPermission) {
            "已具备系统级 WFD 权限，RTSP Sink 端口 $rtspPort"
        } else {
            "Wi-Fi Direct 已就绪 · 非系统签名应用无法注册原生 WFD Sink (端口 $rtspPort)"
        }
        updateState(initialState, msg)
    }

    @SuppressLint("MissingPermission")
    fun startWifiDirectGroup() {
        val mgr = p2pManager ?: return
        val ch = channel ?: return
        try {
            mgr.createGroup(ch, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    rtspListener.onMiracastLog("Wi-Fi Direct 群组已创建，等待源端连接")
                    updateState(
                        if (hasSystemWfdPermission) MiracastCapabilityState.SYSTEM_API_AVAILABLE
                        else MiracastCapabilityState.P2P_READY_LIMITED,
                        "Wi-Fi Direct 群组已开启 · RTSP 端口 $rtspPort"
                    )
                }

                override fun onFailure(reason: Int) {
                    rtspListener.onMiracastLog("Wi-Fi Direct 建组失败 (错误码 $reason)，尝试发现设备")
                    discoverPeers()
                }
            })
        } catch (e: SecurityException) {
            rtspListener.onMiracastLog("缺少 Wi-Fi Direct 权限: ${e.message}")
        }
    }

    @SuppressLint("MissingPermission")
    fun discoverPeers() {
        val mgr = p2pManager ?: return
        val ch = channel ?: return
        try {
            mgr.discoverPeers(ch, object : WifiP2pManager.ActionListener {
                override fun onSuccess() {
                    rtspListener.onMiracastLog("正在搜索附近 Wi-Fi Direct 设备…")
                }

                override fun onFailure(reason: Int) {
                    rtspListener.onMiracastLog("搜索失败 (错误码 $reason)")
                }
            })
        } catch (e: SecurityException) {
            rtspListener.onMiracastLog("缺少附近设备/位置权限")
        }
    }

    fun stop() {
        rtspServer?.stop()
        rtspServer = null
        if (receiverRegistered) {
            try {
                context.unregisterReceiver(p2pReceiver)
            } catch (_: Exception) {
            }
            receiverRegistered = false
        }
        val mgr = p2pManager
        val ch = channel
        if (mgr != null && ch != null) {
            try {
                mgr.removeGroup(ch, null)
            } catch (_: Exception) {
            }
        }
    }

    private fun registerReceiverIfNeeded() {
        if (receiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION)
            addAction(WifiP2pManager.WIFI_P2P_THIS_DEVICE_CHANGED_ACTION)
        }
        context.registerReceiver(p2pReceiver, filter)
        receiverRegistered = true
    }

    private fun updateState(state: MiracastCapabilityState, message: String) {
        capabilityState = state
        onStateChanged(state, message)
    }
}
