package com.smartcast.tvreceiver.miracast

/**
 * Wi-Fi Display (Miracast) Sink capability declarations used during RTSP M3 negotiation.
 * Represents standard CEA 720p/1080p H.264 + LPCM/AAC Sink parameters.
 */
object WfdCapabilities {

    const val DEFAULT_RTSP_PORT = 7236
    const val DEFAULT_RTP_PORT = 1028

    fun buildM3GetParameterResponse(requestedParams: List<String>, rtpPort: Int = DEFAULT_RTP_PORT): String {
        val sb = StringBuilder()
        val wantsAll = requestedParams.isEmpty()

        fun wants(key: String) = wantsAll || requestedParams.any { it.equals(key, ignoreCase = true) }

        if (wants("wfd_video_formats")) {
            // H.264 Constrained Baseline Profile (CBP) & High Profile (CHP), 720p30/60 & 1080p30
            sb.append("wfd_video_formats: 00 00 02 04 0001FFFF 3FFFFFFF 00000000 00 0000 0000 00 none none\r\n")
        }
        if (wants("wfd_audio_codecs")) {
            // LPCM 48kHz 2ch & AAC 48kHz 2ch
            sb.append("wfd_audio_codecs: LPCM 00000003 00, AAC 00000001 00\r\n")
        }
        if (wants("wfd_client_rtp_ports")) {
            sb.append("wfd_client_rtp_ports: RTP/AVP/UDP;unicast $rtpPort 0 mode=play\r\n")
        }
        if (wants("wfd_content_protection")) {
            // Non-system apps cannot access hardware HDCP2.x TEE keys without vendor SDK
            sb.append("wfd_content_protection: none\r\n")
        }
        if (wants("wfd_uibc_capability")) {
            sb.append("wfd_uibc_capability: none\r\n")
        }
        if (wants("wfd_standby_resume_capability")) {
            sb.append("wfd_standby_resume_capability: none\r\n")
        }
        if (wants("wfd_3d_video_formats")) {
            sb.append("wfd_3d_video_formats: none\r\n")
        }
        if (wants("wfd_coupled_sink")) {
            sb.append("wfd_coupled_sink: none\r\n")
        }
        if (wants("wfd_I2C")) {
            sb.append("wfd_I2C: none\r\n")
        }
        return sb.toString()
    }
}
