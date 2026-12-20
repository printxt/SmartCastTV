package com.smartcast.tvreceiver.miracast

import android.util.Log
import java.io.BufferedReader
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.atomic.AtomicBoolean

interface MiracastRtspListener {
    fun onRtspSessionStarted(clientIp: String, presentationUrl: String, rtpPort: Int)
    fun onRtspSessionStopped(clientIp: String)
    fun onMiracastLog(message: String)
}

/**
 * RTSP Sink server implementing the Wi-Fi Display (Miracast) M1-M9 handshake skeleton.
 * Note: Receiving real MPEG-TS/RTP H.264 frames from stock Android phones requires either:
 *  - Platform-signed WFD Sink registration (`CONFIGURE_WIFI_DISPLAY` / `WifiP2pWfdInfo`), or
 *  - A vendor Miracast SDK / custom ROM exposing the P2P WFD Sink IE element.
 */
class MiracastRtspSinkServer(
    private val listener: MiracastRtspListener,
    private val rtspPort: Int = WfdCapabilities.DEFAULT_RTSP_PORT,
    private val rtpPort: Int = WfdCapabilities.DEFAULT_RTP_PORT
) {
    private val running = AtomicBoolean(false)
    private var serverSocket: ServerSocket? = null
    private var acceptThread: Thread? = null

    @Volatile
    var actualPort: Int = rtspPort
        private set

    fun start(): Int {
        if (running.get()) return actualPort
        var socket: ServerSocket? = null
        var boundPort = rtspPort
        for (port in rtspPort..(rtspPort + 5)) {
            try {
                socket = ServerSocket(port).apply { reuseAddress = true }
                boundPort = port
                break
            } catch (_: Exception) {
            }
        }
        if (socket == null) {
            socket = ServerSocket(0).apply { reuseAddress = true }
            boundPort = socket.localPort
        }
        actualPort = boundPort
        serverSocket = socket
        running.set(true)

        acceptThread = Thread({
            while (running.get()) {
                try {
                    val client = socket.accept()
                    Thread({ handleRtspClient(client) }, "SmartCast-WFD-RTSP").apply {
                        isDaemon = true
                        start()
                    }
                } catch (e: Exception) {
                    if (running.get()) Log.w(TAG, "RTSP accept error: ${e.message}")
                }
            }
        }, "SmartCast-WFD-Accept").apply {
            isDaemon = true
            start()
        }

        listener.onMiracastLog("RTSP Sink 监听端口已开启: $actualPort")
        return actualPort
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        try {
            serverSocket?.close()
        } catch (_: Exception) {
        }
        serverSocket = null
    }

    private fun handleRtspClient(socket: Socket) {
        val clientIp = socket.inetAddress?.hostAddress ?: "unknown"
        var presentationUrl = "rtsp://$clientIp/wfd1.0/streamid=0"
        var activeRtpPort = rtpPort
        listener.onMiracastLog("WFD Source 已连接: $clientIp")

        socket.use { s ->
            try {
                val reader = BufferedReader(InputStreamReader(s.getInputStream(), Charsets.UTF_8))
                val output = s.getOutputStream()
                var sessionId = "10000001"

                while (running.get()) {
                    val requestLine = reader.readLine() ?: break
                    if (requestLine.isBlank()) continue
                    val parts = requestLine.split(" ")
                    if (parts.size < 2) continue
                    val method = parts[0].uppercase()

                    val headers = mutableMapOf<String, String>()
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (line.isEmpty()) break
                        val idx = line.indexOf(":")
                        if (idx > 0) {
                            headers[line.substring(0, idx).trim().lowercase()] =
                                line.substring(idx + 1).trim()
                        }
                    }
                    val cseq = headers["cseq"] ?: "1"
                    val contentLength = headers["content-length"]?.toIntOrNull() ?: 0
                    val body = if (contentLength > 0 && contentLength < 65536) {
                        val chars = CharArray(contentLength)
                        var read = 0
                        while (read < contentLength) {
                            val n = reader.read(chars, read, contentLength - read)
                            if (n <= 0) break
                            read += n
                        }
                        String(chars, 0, read)
                    } else {
                        ""
                    }

                    when (method) {
                        "OPTIONS" -> {
                            sendRtspResponse(
                                output = output,
                                cseq = cseq,
                                extraHeaders = mapOf(
                                    "Public" to "org.wfa.wfd1.0, GET_PARAMETER, SET_PARAMETER, SETUP, PLAY, PAUSE, TEARDOWN"
                                )
                            )
                        }
                        "GET_PARAMETER" -> {
                            val requested = body.lines().map { it.trim() }.filter { it.isNotEmpty() }
                            val respBody = WfdCapabilities.buildM3GetParameterResponse(requested, activeRtpPort)
                            sendRtspResponse(
                                output = output,
                                cseq = cseq,
                                contentType = "text/parameters",
                                body = respBody
                            )
                        }
                        "SET_PARAMETER" -> {
                            body.lines().forEach { line ->
                                if (line.startsWith("wfd_presentation_URL:", ignoreCase = true)) {
                                    presentationUrl = line.substringAfter(":").trim().substringBefore(" ")
                                }
                                if (line.startsWith("wfd_client_rtp_ports:", ignoreCase = true)) {
                                    Regex("\\s(\\d{4,5})\\s").find(line)?.groupValues?.get(1)
                                        ?.toIntOrNull()?.let { activeRtpPort = it }
                                }
                            }
                            sendRtspResponse(output = output, cseq = cseq)
                        }
                        "SETUP" -> {
                            sendRtspResponse(
                                output = output,
                                cseq = cseq,
                                extraHeaders = mapOf(
                                    "Session" to "$sessionId;timeout=30",
                                    "Transport" to "RTP/AVP/UDP;unicast;client_port=$activeRtpPort"
                                )
                            )
                        }
                        "PLAY" -> {
                            sendRtspResponse(
                                output = output,
                                cseq = cseq,
                                extraHeaders = mapOf("Session" to sessionId)
                            )
                            listener.onRtspSessionStarted(clientIp, presentationUrl, activeRtpPort)
                        }
                        "PAUSE" -> {
                            sendRtspResponse(
                                output = output,
                                cseq = cseq,
                                extraHeaders = mapOf("Session" to sessionId)
                            )
                        }
                        "TEARDOWN" -> {
                            sendRtspResponse(output = output, cseq = cseq)
                            break
                        }
                        else -> sendRtspResponse(output = output, cseq = cseq)
                    }
                }
            } catch (e: Exception) {
                Log.d(TAG, "RTSP session closed: ${e.message}")
            } finally {
                listener.onRtspSessionStopped(clientIp)
            }
        }
    }

    private fun sendRtspResponse(
        output: OutputStream,
        cseq: String,
        contentType: String? = null,
        body: String = "",
        extraHeaders: Map<String, String> = emptyMap()
    ) {
        val bytes = body.toByteArray(Charsets.UTF_8)
        val sb = StringBuilder()
        sb.append("RTSP/1.0 200 OK\r\n")
        sb.append("CSeq: ").append(cseq).append("\r\n")
        for ((k, v) in extraHeaders) {
            sb.append(k).append(": ").append(v).append("\r\n")
        }
        if (bytes.isNotEmpty() && contentType != null) {
            sb.append("Content-Type: ").append(contentType).append("\r\n")
            sb.append("Content-Length: ").append(bytes.size).append("\r\n")
        }
        sb.append("\r\n")
        output.write(sb.toString().toByteArray(Charsets.UTF_8))
        if (bytes.isNotEmpty()) {
            output.write(bytes)
        }
        output.flush()
    }

    companion object {
        private const val TAG = "MiracastRtspSink"
    }
}
