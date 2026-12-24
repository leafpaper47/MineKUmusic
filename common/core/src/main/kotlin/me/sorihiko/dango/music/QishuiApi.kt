package me.sorihiko.dango.music

import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import me.sorihiko.dango.DangoLogger
import me.sorihiko.dango.lyrics.LyricLine
import me.sorihiko.dango.lyrics.LyricWord
import me.sorihiko.dango.lyrics.Lyrics
import me.sorihiko.dango.lyrics.LyricsProvider
import java.net.URL
import java.util.Locale

/**
 * Qishui (汽水音乐) guest access through its public H5 endpoints. No login, no device fingerprint
 * signing and no companion signing service: only what the anonymous web page receives is used.
 * Anonymous playback is limited to preview clips; paid/full streams are intentionally not handled.
 */
object QishuiApi {
    const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120 Safari/537.36"
    const val REFERER = "https://www.qishui.com/"
    private const val ANDROID_USER_AGENT = "com.luna.music/100198030 (Linux; U; Android 15; zh_CN_#Hans; ABR-AL80; Build/V417IR;tt-ok/3.12.13.19)"
    private const val TRACK_API = "https://api.qishui.com/luna/h5/track_v2"
    private const val SEARCH_API = "https://api.qishui.com/luna/search/track"

    /** Real tracks used as the guest-only "picks" playlist. Each one is resolved live when opened. */
    internal val FEATURED_IDS = listOf(
        "6934588485374314497",   // One Last Kiss - 宇多田ヒカル
        "7079108541549643812",   // 小半 - 陈粒
        "7079108880600401951",   // 虚拟 - 陈粒
        "7104219669103380494",   // 绝对占有 相对自由Demo - 陈粒
    )

    data class Stream(val url: String, val bitrate: Long, val durationMs: Long, val codec: String)

    private fun isHttpUrl(value: String): Boolean = try {
        val protocol = URL(value).protocol
        protocol == "https" || protocol == "http"
    } catch (_: Exception) { false }

    internal fun coverUrl(album: JsonObject?): String {
        val cover = album?.obj("url_cover") ?: return ""
        val uri = cover.text("uri").trim()
        if (uri.isEmpty()) return ""
        val prefix = cover.array("urls").firstOrNull { it.isJsonPrimitive }?.asString?.trim().orEmpty()
        if (prefix.isEmpty()) return ""
        val template = cover.text("template_prefix").trim()
        return if (template.isEmpty()) prefix + uri else prefix + uri + "~" + template + "-image.image?w=300&q=80"
    }

    internal fun parseTrack(raw: JsonObject?): NeteaseTrack? {
        if (raw == null) return null
        val id = raw.text("id").trim()
        if (id.isEmpty()) return null
        val name = cleanSourceText(raw.text("name")).trim().ifEmpty { id }
        val artists = raw.array("artists").mapNotNull { element ->
            if (!element.isJsonObject) return@mapNotNull null
            cleanSourceText(element.asJsonObject.text("name")).trim().takeIf { it.isNotEmpty() }
        }
        val album = raw.obj("album")
        val seconds = raw.number("duration")
        val durationMs = if (seconds in 1..999) seconds * 1000 else seconds
        val albumName = cleanSourceText(album?.text("name").orEmpty()).trim()
        val albumId = album?.text("id")?.trim().orEmpty()
        return NeteaseTrack(
            MusicSources.stableId(MusicSource.QISHUI, id),
            name,
            artists,
            durationMs.coerceAtLeast(0),
            coverUrl(album),
            MusicSource.QISHUI,
            id,
            id,
            albumId,
        ).apply { this.albumName = albumName }
    }

    private fun videoModel(player: JsonObject): JsonObject? {
        val element = player.get("video_model") ?: return null
        return try {
            when {
                element.isJsonObject -> element.asJsonObject
                element.isJsonPrimitive -> {
                    val text = element.asString.trim()
                    if (!text.startsWith("{")) null else JsonParser().parse(text).takeIf { it.isJsonObject }?.asJsonObject
                }
                else -> null
            }
        } catch (_: Exception) { null }
    }

    /** Extracts plain AAC/M4A streams from track_player.video_model, highest bitrate first. */
    internal fun parseStreams(player: JsonObject?): List<Stream> {
        if (player == null) return emptyList()
        val model = videoModel(player) ?: return emptyList()
        val durationMs = ((model.text("video_duration").toDoubleOrNull() ?: 0.0) * 1000).toLong().coerceAtLeast(0)
        val streams = ArrayList<Stream>()
        for (element in model.array("video_list")) {
            if (!element.isJsonObject) continue
            val item = element.asJsonObject
            val meta = item.obj("video_meta")
            val codecType = meta?.text("codec_type").orEmpty().lowercase(Locale.ROOT)
            val vtype = meta?.text("vtype").orEmpty().lowercase(Locale.ROOT)
            val format = item.text("format").lowercase(Locale.ROOT)
            val textual = codecType + " " + vtype + " " + format
            if (textual.contains("flac") || textual.contains("wav") || textual.contains("opus")) continue
            val aac = codecType.contains("aac") || codecType.contains("mp4a") || vtype == "m4a" || vtype == "mp4a" || format == "m4a" || format == "aac"
            if (!aac) continue
            val url = item.text("main_url").ifBlank { item.text("mainUrl") }
                .ifBlank { item.text("backup_url") }.ifBlank { item.text("backupUrl") }.trim()
            if (!isHttpUrl(url)) continue
            val bitrate = meta?.number("real_bitrate")?.takeIf { it > 0 } ?: meta?.number("bitrate") ?: 0L
            streams.add(Stream(url, bitrate, durationMs, "aac"))
        }
        return streams.sortedWith(compareByDescending<Stream> { it.bitrate }.thenBy { it.codec })
    }

    internal fun isTrial(declaredDurationMs: Long, streamDurationMs: Long): Boolean =
        declaredDurationMs <= 0 || streamDurationMs <= 0 || streamDurationMs + 5000 < declaredDurationMs

    /** Converts Qishui's soda karaoke format ([lineStartMs,lineDurMs] + <offset,dur,0>word) to lyric lines. */
    internal fun parseSoda(soda: String): List<LyricLine> {
        val out = ArrayList<LyricLine>()
        val header = Regex("""^\s*\[(\d+),(\d+)\](.*)$""")
        val wordPattern = Regex("""<(\-?\d+),(\-?\d+)(?:,\-?\d+)?>([^<]*)""")
        for (rawLine in soda.split(Regex("""\r?\n"""))) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val found = header.matchEntire(line)
            if (found == null) {
                val plain = cleanSourceText(line.replace(Regex("""<[^>]*>"""), "")).trim()
                if (plain.isNotEmpty()) out.add(LyricLine(0L, plain))
                continue
            }
            val start = found.groupValues[1].toLongOrNull() ?: continue
            val body = found.groupValues[3]
            val words = ArrayList<LyricWord>()
            var index = 0
            while (true) {
                val word = wordPattern.find(body, index) ?: break
                index = word.range.last + 1
                val text = cleanSourceText(word.groupValues[3])
                val offset = word.groupValues[1].toLongOrNull() ?: 0L
                val duration = word.groupValues[2].toLongOrNull() ?: 0L
                if (text.isEmpty()) continue
                words.add(LyricWord(start + offset.coerceAtLeast(0), duration.coerceAtLeast(0), text))
            }
            val text = if (words.isNotEmpty()) words.joinToString("") { it.text }.trim() else cleanSourceText(body).trim()
            if (text.isEmpty()) continue
            out.add(LyricLine(start, text, words.takeIf { it.isNotEmpty() }))
        }
        return out
    }

    internal fun translationText(lyric: JsonObject): String {
        val translations = lyric.obj("translations") ?: lyric.obj("translation") ?: return ""
        for ((_, value) in translations.entrySet()) {
            if (value != null && value.isJsonPrimitive && value.asJsonPrimitive.isString) {
                val text = value.asString.trim()
                if (text.isNotEmpty()) return text
            }
        }
        return ""
    }

    internal fun parseLyrics(root: JsonObject?): Lyrics? {
        val lyric = root?.obj("lyric") ?: return null
        val content = lyric.text("content").trim()
        if (content.isEmpty()) return null
        val translated = translationText(lyric)
        val sodaLines = if (Regex("""(?m)^\s*\[\d+,\d+\]""").containsMatchIn(content)) parseSoda(content) else emptyList()
        var lines: List<LyricLine> = when {
            sodaLines.isNotEmpty() -> if (translated.isEmpty()) sodaLines else LyricsProvider.withTranslation(sodaLines, LyricsProvider.parseLrc(translated))
            translated.isNotEmpty() && !content.contains("<") -> LyricsProvider.withTranslation(LyricsProvider.parseLrc(content), LyricsProvider.parseLrc(translated))
            else -> LyricsProvider.parseLrc(content)
        }
        if (lines.isEmpty()) return null
        return Lyrics(lines, MusicSource.QISHUI.label)
    }

    /** Accepts a bare numeric track ID, or a share link containing track_id=<id> or /track/<id>. */
    internal fun extractTrackId(query: String): String? {
        val text = query.trim()
        if (text.length >= 8 && text.all { it.isDigit() }) return text
        Regex("""[?&]track_id=(\d{8,})""").find(text)?.let { return it.groupValues[1] }
        Regex("""/track/(\d{8,})""").find(text)?.let { return it.groupValues[1] }
        return null
    }

    internal fun filterFeatured(query: String, tracks: List<NeteaseTrack>): List<NeteaseTrack> {
        val tokens = query.trim().lowercase(Locale.ROOT).split(Regex("""\s+""")).filter { it.isNotEmpty() }
        if (tokens.isEmpty()) return emptyList()
        return tracks.filter { track ->
            val haystack = (track.name + " " + track.artists.joinToString(" ") + " " + track.albumName).lowercase(Locale.ROOT)
            tokens.all { haystack.contains(it) }
        }
    }

    internal fun parseSearch(root: JsonObject, maximum: Int): List<NeteaseTrack> {
        val code = root.text("status_code").toIntOrNull() ?: 0
        if (code != 0) return emptyList()
        val result = ArrayList<NeteaseTrack>()
        val seen = HashSet<String>()
        for (group in root.array("result_groups")) {
            if (!group.isJsonObject) continue
            for (row in group.asJsonObject.array("data")) {
                if (!row.isJsonObject) continue
                val entity = row.asJsonObject.obj("entity") ?: continue
                val track = entity.obj("track") ?: entity.obj("track_wrapper")?.obj("track") ?: continue
                val parsed = parseTrack(track) ?: continue
                if (seen.add(parsed.nativeId)) result.add(parsed)
                if (result.size >= maximum) return result
            }
        }
        return result
    }

    private fun fetchPayload(trackId: String): JsonObject? {
        if (trackId.isEmpty()) return null
        return try {
            val url = TRACK_API + "?track_id=" + SourceHttp.enc(trackId) + "&media_type=track&device_platform=web"
            val root = SourceHttp.json(url, REFERER, USER_AGENT)
            val code = root.text("status_code").toIntOrNull() ?: 0
            if (code != 0) {
                DangoLogger.warn("Qishui track {} unavailable: status_code={}", trackId, code)
                null
            } else root
        } catch (e: Exception) {
            DangoLogger.warn("Qishui track {} request failed: {}", trackId, e.javaClass.simpleName)
            null
        }
    }

    /** Best-effort anonymous keyword search. Upstream frequently returns an empty body to guests. */
    private fun onlineSearch(query: String, maximum: Int): List<NeteaseTrack> {
        val params = linkedMapOf(
            "device_platform" to "android", "os" to "android", "ssmix" to "a",
            "aid" to "386088", "app_name" to "luna", "version_code" to "100198030",
            "version_name" to "19.8.0", "device_type" to "ABR-AL80", "device_brand" to "HUAWEI",
            "os_api" to "35", "os_version" to "15", "ac" to "wifi", "device_model" to "ABR-AL80",
            "package" to "com.luna.music", "iid" to "2204957404569386", "device_id" to "2204957404565290",
            "q" to query, "query" to query, "cursor" to "0", "count" to maximum.toString(),
        )
        val url = SEARCH_API + "?" + params.entries.joinToString("&") { SourceHttp.enc(it.key) + "=" + SourceHttp.enc(it.value) }
        val body = SourceHttp.bytes(url, REFERER, 4 * 1024 * 1024, ANDROID_USER_AGENT) ?: return emptyList()
        if (body.isEmpty()) return emptyList()
        val root = JsonParser().parse(String(body, Charsets.UTF_8)).asJsonObject
        return parseSearch(root, maximum)
    }

    private fun featuredTracks(): List<NeteaseTrack> = FEATURED_IDS.mapNotNull { fetchPayload(it)?.obj("track")?.let { track -> parseTrack(track) } }

    fun search(query: String, limit: Int = 30): List<NeteaseTrack> {
        val text = query.trim()
        if (text.isEmpty()) return emptyList()
        val maximum = limit.coerceIn(1, 100)
        extractTrackId(text)?.let { id ->
            return fetchPayload(id)?.obj("track")?.let { parseTrack(it) }?.let { listOf(it) } ?: emptyList()
        }
        val online = try { onlineSearch(text, maximum) } catch (e: Exception) {
            DangoLogger.warn("Qishui keyword search unavailable: {}", e.javaClass.simpleName)
            emptyList()
        }
        if (online.isNotEmpty()) return online.take(maximum)
        return filterFeatured(text, featuredTracks()).take(maximum)
    }

    fun songUrl(track: NeteaseTrack): NeteaseApi.SongUrl? {
        val root = fetchPayload(track.nativeId) ?: return null
        val rawTrack = root.obj("track")
        val declared = rawTrack?.number("duration")?.let { if (it in 1..999) it * 1000 else it } ?: track.durationMs
        val stream = parseStreams(root.obj("track_player")).firstOrNull() ?: return null
        return NeteaseApi.SongUrl(stream.url, isTrial(declared, stream.durationMs))
    }

    fun lyrics(track: NeteaseTrack): Lyrics? = parseLyrics(fetchPayload(track.nativeId))

    fun playlistTracks(id: Long): List<NeteaseTrack> {
        if (id != MusicSources.stableId(MusicSource.QISHUI, "guest-picks")) return emptyList()
        return featuredTracks()
    }

    fun recommended(): List<NeteasePlaylist> = listOf(
        NeteasePlaylist(MusicSources.stableId(MusicSource.QISHUI, "guest-picks"), "Qishui guest picks", FEATURED_IDS.size, "", false)
    )
}

/** Qishui: guest preview clips, ID/link lookup, a small guest-picks playlist and lyrics. */
object QishuiMusicSource : MusicSourceApi {
    override val source = MusicSource.QISHUI
    override val libraryWarning: String get() = "Qishui guest mode plays preview clips only; full songs need the official app. Keyword search may be limited without login; enter a numeric track ID or share link, or choose a guest pick."

    override fun search(query: String) = QishuiApi.search(query)

    override fun songUrl(track: NeteaseTrack): NeteaseApi.SongUrl? {
        if (track.source != source) return null
        return QishuiApi.songUrl(track)
    }

    override fun lyrics(track: NeteaseTrack): Lyrics? {
        if (track.source != source) return null
        return QishuiApi.lyrics(track)
    }

    override fun recommend(): List<NeteasePlaylist> = QishuiApi.recommended()

    override fun playlistTracks(id: Long): List<NeteaseTrack> = QishuiApi.playlistTracks(id)
}
