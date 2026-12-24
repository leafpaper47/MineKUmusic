package me.sorihiko.dango.music

object PlaybackQuality {
    /** 设置里的默认音质 */
    @Volatile var default = AudioQuality.HIGH
    /** 播放栏上给当前这首临时选的；换歌时清掉 */
    @Volatile var override: AudioQuality? = null
    val wanted: AudioQuality get() = override ?: default

    /**
     * 实际拿到的音质（显示用）：FLAC 就是无损；MP3 按文件大小和时长估码率，
     * 接近 320 / 192 / 128 的就显示成那一档
     */
    fun describe(bytes: ByteArray, durationMs: Long): String {
        val kind = Mp3Probe.kind(bytes)
        if (kind == "flac") return "FLAC"
        // AAC 已经过实际解码验证；游客试听片段时长短于歌曲，不能按整首时长估算码率。
        if (kind == "mp4") return "AAC"
        if (durationMs <= 0) return ""
        val kbps = bytes.size * 8.0 / durationMs
        return when {
            kbps >= 280 -> "320K"
            kbps >= 170 -> "192K"
            kbps >= 100 -> "128K"
            else -> "${Math.round(kbps)}K"
        }
    }
}
