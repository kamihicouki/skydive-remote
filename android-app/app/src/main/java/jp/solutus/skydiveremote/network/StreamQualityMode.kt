package jp.solutus.skydiveremote.network

enum class StreamQualityMode(
    val prefKey: String,
    val wirePreset: String,
    val useH264: Boolean,
    val badgeLabel: String,
    val toastDescription: String
) {
    AUTO_ADAPTIVE(
        prefKey = "auto_adaptive",
        wirePreset = "auto",
        useH264 = false,
        badgeLabel = "Auto最適化",
        toastDescription = "Auto最適化（静止フレーム省略＋RTT自動画質＋ADPCM音声）"
    ),
    H264_HARDWARE(
        prefKey = "h264_hardware",
        wirePreset = "auto",
        useH264 = true,
        badgeLabel = "H.264高効率",
        toastDescription = "H.264ハードウェア映像＋ADPCM省帯域音声"
    ),
    LAN_HIGH(
        prefKey = "lan_high",
        wirePreset = "lan",
        useH264 = false,
        badgeLabel = "LAN高画質",
        toastDescription = "LAN高画質固定（1280px · 22fps）"
    ),
    MOBILE_SAVER(
        prefKey = "mobile_saver",
        wirePreset = "mobile",
        useH264 = false,
        badgeLabel = "Mobile省帯域",
        toastDescription = "Mobile省帯域固定（960px · 12fps）"
    );

    fun next(hostSupportsH264: Boolean): StreamQualityMode = when (this) {
        AUTO_ADAPTIVE -> if (hostSupportsH264) H264_HARDWARE else LAN_HIGH
        H264_HARDWARE -> LAN_HIGH
        LAN_HIGH -> MOBILE_SAVER
        MOBILE_SAVER -> AUTO_ADAPTIVE
    }

    companion object {
        fun fromPref(value: String?): StreamQualityMode {
            return entries.firstOrNull { it.prefKey == value } ?: AUTO_ADAPTIVE
        }
    }
}
