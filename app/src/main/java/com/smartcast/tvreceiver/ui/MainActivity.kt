package com.smartcast.tvreceiver.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.SurfaceTexture
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.smartcast.tvreceiver.R
import com.smartcast.tvreceiver.SmartCastApp
import com.smartcast.tvreceiver.dlna.DlnaControlListener
import com.smartcast.tvreceiver.dlna.DlnaRendererManager
import com.smartcast.tvreceiver.miracast.MiracastRtspListener
import com.smartcast.tvreceiver.miracast.MiracastSinkManager
import com.smartcast.tvreceiver.model.BlackBarBounds
import com.smartcast.tvreceiver.model.CastProtocol
import com.smartcast.tvreceiver.model.CropMode
import com.smartcast.tvreceiver.model.MiracastCapabilityState
import com.smartcast.tvreceiver.model.PlaybackState
import com.smartcast.tvreceiver.util.NetworkUtils
import com.smartcast.tvreceiver.video.FrameCropController
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity(), DlnaControlListener, MiracastRtspListener {

    private lateinit var app: SmartCastApp
    private lateinit var audioManager: AudioManager
    private lateinit var dlnaManager: DlnaRendererManager
    private lateinit var miracastManager: MiracastSinkManager
    private lateinit var cropController: FrameCropController

    // Views
    private lateinit var dashboardLayer: LinearLayout
    private lateinit var playbackLayer: FrameLayout
    private lateinit var videoTextureView: TextureView
    private lateinit var hudOverlay: LinearLayout

    private lateinit var tvDeviceName: TextView
    private lateinit var tvIpAddress: TextView
    private lateinit var badgeDlna: TextView
    private lateinit var tvDlnaEndpoint: TextView
    private lateinit var tvDlnaStatusLog: TextView
    private lateinit var badgeMiracast: TextView
    private lateinit var tvMiracastEndpoint: TextView
    private lateinit var tvMiracastStatusLog: TextView
    private lateinit var btnCropMode: Button
    private lateinit var btnToggleService: Button
    private lateinit var btnStartP2p: Button
    private lateinit var btnRenameDevice: Button
    private lateinit var btnDemoLetterbox: Button
    private lateinit var btnDemoPillarbox: Button

    private lateinit var tvHudTitle: TextView
    private lateinit var tvHudMeta: TextView
    private lateinit var btnHudPlayPause: Button
    private lateinit var btnHudCrop: Button
    private lateinit var btnHudStop: Button

    private val mainHandler = Handler(Looper.getMainLooper())
    private var mediaPlayer: MediaPlayer? = null
    private var surface: Surface? = null
    private var surfaceReady = false
    private var pendingUri: String? = null
    private var currentTitle: String = ""
    private var activeProtocol: CastProtocol = CastProtocol.NONE
    private var playbackState: PlaybackState = PlaybackState.STOPPED

    // Synthetic demo renderer for verifying automatic black-bar cropping
    private var demoRunning = false
    private var demoPillarbox = false
    private var demoTick = 0
    private val demoRunnable = object : Runnable {
        override fun run() {
            if (!demoRunning || !surfaceReady) return
            drawDemoFrame(demoPillarbox)
            demoTick++
            mainHandler.postDelayed(this, 80L)
        }
    }

    private val hideHudRunnable = Runnable {
        hudOverlay.visibility = View.GONE
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { results ->
        val granted = results.values.any { it }
        if (granted) {
            miracastManager.startWifiDirectGroup()
        } else {
            Toast.makeText(this, R.string.perm_wifi_needed, Toast.LENGTH_LONG).show()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        app = application as SmartCastApp
        audioManager = getSystemService(Context.AUDIO_SERVICE) as AudioManager

        bindViews()
        setupCropController()
        setupTextureView()
        setupManagers()
        setupListeners()
        refreshDashboardUi()

        dlnaManager.start()
        miracastManager.start()
        refreshDashboardUi()

        // Ensure first focus for D-pad TV remotes
        btnCropMode.requestFocus()
    }

    private fun bindViews() {
        dashboardLayer = findViewById(R.id.dashboardLayer)
        playbackLayer = findViewById(R.id.playbackLayer)
        videoTextureView = findViewById(R.id.videoTextureView)
        hudOverlay = findViewById(R.id.hudOverlay)

        tvDeviceName = findViewById(R.id.tvDeviceName)
        tvIpAddress = findViewById(R.id.tvIpAddress)
        badgeDlna = findViewById(R.id.badgeDlna)
        tvDlnaEndpoint = findViewById(R.id.tvDlnaEndpoint)
        tvDlnaStatusLog = findViewById(R.id.tvDlnaStatusLog)
        badgeMiracast = findViewById(R.id.badgeMiracast)
        tvMiracastEndpoint = findViewById(R.id.tvMiracastEndpoint)
        tvMiracastStatusLog = findViewById(R.id.tvMiracastStatusLog)

        btnCropMode = findViewById(R.id.btnCropMode)
        btnToggleService = findViewById(R.id.btnToggleService)
        btnStartP2p = findViewById(R.id.btnStartP2p)
        btnRenameDevice = findViewById(R.id.btnRenameDevice)
        btnDemoLetterbox = findViewById(R.id.btnDemoLetterbox)
        btnDemoPillarbox = findViewById(R.id.btnDemoPillarbox)

        tvHudTitle = findViewById(R.id.tvHudTitle)
        tvHudMeta = findViewById(R.id.tvHudMeta)
        btnHudPlayPause = findViewById(R.id.btnHudPlayPause)
        btnHudCrop = findViewById(R.id.btnHudCrop)
        btnHudStop = findViewById(R.id.btnHudStop)
    }

    private fun setupCropController() {
        cropController = FrameCropController(videoTextureView) { bounds, mode ->
            updateHudMeta(bounds, mode)
        }
    }

    private fun setupTextureView() {
        videoTextureView.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
            override fun onSurfaceTextureAvailable(st: SurfaceTexture, width: Int, height: Int) {
                surface = Surface(st)
                surfaceReady = true
                if (demoRunning) {
                    mainHandler.post(demoRunnable)
                } else {
                    pendingUri?.let { uri ->
                        pendingUri = null
                        prepareAndPlayMedia(uri)
                    }
                }
            }

            override fun onSurfaceTextureSizeChanged(st: SurfaceTexture, width: Int, height: Int) {
                // FrameCropController recalculates on next sample
            }

            override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                surfaceReady = false
                surface?.release()
                surface = null
                return true
            }

            override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
        }
    }

    private fun setupManagers() {
        dlnaManager = DlnaRendererManager(
            context = this,
            uuid = app.getDeviceUuid(),
            deviceNameProvider = { app.getDeviceName() },
            listener = this
        )
        miracastManager = MiracastSinkManager(
            context = this,
            rtspListener = this
        ) { state, msg ->
            runOnUiThread {
                tvMiracastStatusLog.text = msg
                when (state) {
                    MiracastCapabilityState.SYSTEM_API_AVAILABLE,
                    MiracastCapabilityState.SOURCE_CONNECTED -> {
                        badgeMiracast.setBackgroundResource(R.drawable.bg_badge_green)
                        badgeMiracast.setText(R.string.card_miracast_badge_p2p)
                    }
                    MiracastCapabilityState.P2P_READY_LIMITED -> {
                        badgeMiracast.setBackgroundResource(R.drawable.bg_badge_amber)
                        badgeMiracast.setText(R.string.card_miracast_badge_limited)
                    }
                    else -> {
                        badgeMiracast.setBackgroundResource(R.drawable.bg_badge_red)
                        badgeMiracast.setText(R.string.card_miracast_badge_limited)
                    }
                }
            }
        }
    }

    private fun setupListeners() {
        btnCropMode.setOnClickListener {
            cropController.cycleCropMode()
            refreshCropLabel()
        }
        btnToggleService.setOnClickListener {
            dlnaManager.restart()
            miracastManager.start()
            refreshDashboardUi()
        }
        btnStartP2p.setOnClickListener {
            requestWifiPermissionsAndStartP2p()
        }
        btnRenameDevice.setOnClickListener {
            showRenameDialog()
        }
        btnDemoLetterbox.setOnClickListener {
            startDemoPlayback(pillarbox = false)
        }
        btnDemoPillarbox.setOnClickListener {
            startDemoPlayback(pillarbox = true)
        }

        btnHudPlayPause.setOnClickListener {
            togglePlayPause()
            showHudTemporarily()
        }
        btnHudCrop.setOnClickListener {
            cropController.cycleCropMode()
            refreshCropLabel()
            showHudTemporarily()
        }
        btnHudStop.setOnClickListener {
            stopPlaybackAndReturnToDashboard()
        }
    }

    private fun refreshDashboardUi() {
        val ip = NetworkUtils.getLocalIpv4Address()
        tvDeviceName.text = getString(R.string.label_device_name, app.getDeviceName())
        tvIpAddress.text = getString(R.string.label_ip_address, ip)
        tvDlnaEndpoint.text = dlnaManager.endpointUrl
        tvMiracastEndpoint.text = "RTSP Sink: ${miracastManager.rtspPort} · Wi-Fi Direct"

        if (dlnaManager.isRunning) {
            badgeDlna.setBackgroundResource(R.drawable.bg_badge_green)
            badgeDlna.setText(R.string.card_dlna_badge_active)
        } else {
            badgeDlna.setBackgroundResource(R.drawable.bg_badge_red)
            badgeDlna.setText(R.string.card_dlna_badge_off)
        }
        refreshCropLabel()
    }

    private fun refreshCropLabel() {
        val modeLabel = getCropModeLabel(cropController.getCropMode())
        btnCropMode.text = getString(R.string.btn_crop_mode, modeLabel)
    }

    private fun getCropModeLabel(mode: CropMode): String {
        return when (mode) {
            CropMode.AUTO -> getString(R.string.crop_mode_auto)
            CropMode.FILL_CROP -> getString(R.string.crop_mode_fill)
            CropMode.ORIGINAL -> getString(R.string.crop_mode_original)
        }
    }

    private fun updateHudMeta(bounds: BlackBarBounds, mode: CropMode) {
        val modeLabel = getCropModeLabel(mode)
        val barText = if (bounds.hasSignificantBars()) {
            getString(
                R.string.label_black_bar_info,
                (bounds.topRatio * 100f).roundToInt(),
                (bounds.bottomRatio * 100f).roundToInt(),
                (bounds.leftRatio * 100f).roundToInt(),
                (bounds.rightRatio * 100f).roundToInt()
            )
        } else {
            getString(R.string.label_black_bar_none)
        }
        tvHudMeta.text = "${getString(R.string.label_crop_status, modeLabel)}  |  $barText"
    }

    private fun requestWifiPermissionsAndStartP2p() {
        val needed = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.NEARBY_WIFI_DEVICES)
                != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.NEARBY_WIFI_DEVICES)
            }
        } else {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION)
                != PackageManager.PERMISSION_GRANTED
            ) {
                needed.add(Manifest.permission.ACCESS_FINE_LOCATION)
            }
        }

        if (needed.isNotEmpty()) {
            permissionLauncher.launch(needed.toTypedArray())
        } else {
            miracastManager.startWifiDirectGroup()
        }
    }

    private fun showRenameDialog() {
        val input = EditText(this).apply {
            setText(app.getDeviceName())
            hint = getString(R.string.dialog_rename_hint)
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle(R.string.dialog_rename_title)
            .setView(input)
            .setPositiveButton(R.string.dialog_save) { _, _ ->
                val newName = input.text.toString().trim()
                if (newName.isNotEmpty()) {
                    app.setDeviceName(newName)
                    dlnaManager.restart()
                    refreshDashboardUi()
                }
            }
            .setNegativeButton(R.string.dialog_cancel, null)
            .show()
    }

    private fun enterPlaybackScreen(title: String, protocol: CastProtocol) {
        activeProtocol = protocol
        currentTitle = title
        tvHudTitle.text = title
        dashboardLayer.visibility = View.GONE
        playbackLayer.visibility = View.VISIBLE
        cropController.start()
        showHudTemporarily()
    }

    private fun showHudTemporarily() {
        hudOverlay.visibility = View.VISIBLE
        btnHudCrop.requestFocus()
        mainHandler.removeCallbacks(hideHudRunnable)
        mainHandler.postDelayed(hideHudRunnable, HUD_TIMEOUT_MS)
    }

    private fun startDemoPlayback(pillarbox: Boolean) {
        releaseMediaPlayer()
        demoPillarbox = pillarbox
        demoRunning = true
        demoTick = 0
        playbackState = PlaybackState.PLAYING
        val title = if (pillarbox) {
            getString(R.string.demo_title_pillarbox)
        } else {
            getString(R.string.demo_title_letterbox)
        }
        enterPlaybackScreen(title, CastProtocol.DEMO)
        if (surfaceReady) {
            mainHandler.post(demoRunnable)
        }
    }

    /**
     * Renders a colorful moving synthetic frame surrounded by uniform black letterbox
     * or pillarbox bars so BlackBarDetector can be visually verified immediately.
     */
    private fun drawDemoFrame(pillarbox: Boolean) {
        val s = surface ?: return
        val canvas: Canvas = try {
            s.lockCanvas(null)
        } catch (_: Exception) {
            return
        }
        try {
            val w = canvas.width.toFloat()
            val h = canvas.height.toFloat()
            canvas.drawColor(Color.BLACK)

            val left = if (pillarbox) w * 0.14f else 0f
            val right = if (pillarbox) w * 0.86f else w
            val top = if (pillarbox) 0f else h * 0.14f
            val bottom = if (pillarbox) h else h * 0.86f

            val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                shader = LinearGradient(
                    left, top, right, bottom,
                    Color.rgb(18, 52, 92),
                    Color.rgb(16, 148, 136),
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(left, top, right, bottom, bgPaint)

            // Moving indicator bar to confirm smooth frame updates
            val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.rgb(34, 211, 238)
            }
            val progress = (demoTick % 120) / 120f
            val cx = left + (right - left) * progress
            val cy = (top + bottom) * 0.5f
            canvas.drawCircle(cx, cy, (bottom - top) * 0.08f, barPaint)

            val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = Color.WHITE
                textSize = (bottom - top) * 0.075f
                textAlign = Paint.Align.CENTER
                isFakeBoldText = true
            }
            val label = if (pillarbox) "4:3 内容区域（左右黑边测试）" else "2.39:1 宽屏电影内容（上下黑边测试）"
            canvas.drawText(label, (left + right) * 0.5f, cy - (bottom - top) * 0.16f, textPaint)
        } finally {
            try {
                s.unlockCanvasAndPost(canvas)
            } catch (_: Exception) {
            }
        }
    }

    private fun prepareAndPlayMedia(uri: String) {
        demoRunning = false
        mainHandler.removeCallbacks(demoRunnable)
        releaseMediaPlayer()

        if (!surfaceReady || surface == null) {
            pendingUri = uri
            return
        }

        playbackState = PlaybackState.TRANSITIONING
        try {
            val mp = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build()
                )
                setSurface(surface)
                setDataSource(uri)
                setOnPreparedListener { player ->
                    player.start()
                    playbackState = PlaybackState.PLAYING
                    onDlnaLog("开始播放: $currentTitle")
                }
                setOnCompletionListener {
                    playbackState = PlaybackState.STOPPED
                }
                setOnErrorListener { _, what, extra ->
                    playbackState = PlaybackState.STOPPED
                    onDlnaLog("播放出错 ($what/$extra)")
                    true
                }
                prepareAsync()
            }
            mediaPlayer = mp
        } catch (e: Exception) {
            playbackState = PlaybackState.STOPPED
            onDlnaLog("无法加载媒体: ${e.message}")
        }
    }

    private fun togglePlayPause() {
        val mp = mediaPlayer ?: return
        if (mp.isPlaying) {
            mp.pause()
            playbackState = PlaybackState.PAUSED
        } else {
            mp.start()
            playbackState = PlaybackState.PLAYING
        }
    }

    private fun stopPlaybackAndReturnToDashboard() {
        demoRunning = false
        mainHandler.removeCallbacks(demoRunnable)
        mainHandler.removeCallbacks(hideHudRunnable)
        cropController.stop()
        releaseMediaPlayer()
        playbackState = PlaybackState.STOPPED
        activeProtocol = CastProtocol.NONE
        hudOverlay.visibility = View.GONE
        playbackLayer.visibility = View.GONE
        dashboardLayer.visibility = View.VISIBLE
        btnCropMode.requestFocus()
    }

    private fun releaseMediaPlayer() {
        try {
            mediaPlayer?.stop()
        } catch (_: Exception) {
        }
        try {
            mediaPlayer?.reset()
            mediaPlayer?.release()
        } catch (_: Exception) {
        }
        mediaPlayer = null
    }

    // ======================== TV Remote Key Handling ========================
    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        if (playbackLayer.visibility == View.VISIBLE) {
            when (keyCode) {
                KeyEvent.KEYCODE_BACK -> {
                    stopPlaybackAndReturnToDashboard()
                    return true
                }
                KeyEvent.KEYCODE_DPAD_CENTER,
                KeyEvent.KEYCODE_ENTER,
                KeyEvent.KEYCODE_MENU -> {
                    if (hudOverlay.visibility != View.VISIBLE) {
                        showHudTemporarily()
                        return true
                    }
                }
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                    togglePlayPause()
                    showHudTemporarily()
                    return true
                }
            }
        }
        return super.onKeyDown(keyCode, event)
    }

    // ======================== DlnaControlListener ========================
    override fun onSetTransportUri(uri: String, title: String, metadata: String) {
        runOnUiThread {
            enterPlaybackScreen(title, CastProtocol.DLNA)
            prepareAndPlayMedia(uri)
        }
    }

    override fun onPlay() {
        runOnUiThread {
            val mp = mediaPlayer
            if (mp != null && !mp.isPlaying) {
                mp.start()
                playbackState = PlaybackState.PLAYING
            }
        }
    }

    override fun onPause() {
        runOnUiThread {
            val mp = mediaPlayer
            if (mp != null && mp.isPlaying) {
                mp.pause()
                playbackState = PlaybackState.PAUSED
            }
        }
    }

    override fun onStop() {
        runOnUiThread {
            stopPlaybackAndReturnToDashboard()
        }
    }

    override fun onSeek(positionMs: Long) {
        runOnUiThread {
            try {
                mediaPlayer?.seekTo(positionMs.toInt())
            } catch (_: Exception) {
            }
        }
    }

    override fun onSetVolume(volumePercent: Int) {
        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        val target = ((volumePercent / 100f) * maxVol).roundToInt().coerceIn(0, maxVol)
        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, target, 0)
    }

    override fun onSetMute(muted: Boolean) {
        audioManager.adjustStreamVolume(
            AudioManager.STREAM_MUSIC,
            if (muted) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE,
            0
        )
    }

    override fun getPlaybackState(): PlaybackState = playbackState

    override fun getPositionMs(): Long {
        return try {
            mediaPlayer?.currentPosition?.toLong() ?: 0L
        } catch (_: Exception) {
            0L
        }
    }

    override fun getDurationMs(): Long {
        return try {
            mediaPlayer?.duration?.toLong()?.coerceAtLeast(0L) ?: 0L
        } catch (_: Exception) {
            0L
        }
    }

    override fun getVolumePercent(): Int {
        val max = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val cur = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)
        return ((cur.toFloat() / max) * 100f).roundToInt()
    }

    override fun isMuted(): Boolean {
        return audioManager.getStreamVolume(AudioManager.STREAM_MUSIC) == 0
    }

    override fun onDlnaLog(message: String) {
        runOnUiThread {
            tvDlnaStatusLog.text = message
        }
    }

    // ======================== MiracastRtspListener ========================
    override fun onRtspSessionStarted(clientIp: String, presentationUrl: String, rtpPort: Int) {
        runOnUiThread {
            tvMiracastStatusLog.text = "RTSP 会话已建立 ($clientIp · RTP:$rtpPort)"
        }
    }

    override fun onRtspSessionStopped(clientIp: String) {
        runOnUiThread {
            tvMiracastStatusLog.text = "WFD 连接已断开: $clientIp"
        }
    }

    override fun onMiracastLog(message: String) {
        runOnUiThread {
            tvMiracastStatusLog.text = message
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        demoRunning = false
        mainHandler.removeCallbacksAndMessages(null)
        cropController.stop()
        releaseMediaPlayer()
        dlnaManager.stop()
        miracastManager.stop()
    }

    companion object {
        private const val HUD_TIMEOUT_MS = 5000L
    }
}
