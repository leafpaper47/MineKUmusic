package me.sorihiko.dango.music

import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import me.sorihiko.dango.DangoLogger
import java.net.URL
import java.security.MessageDigest
import java.util.Locale
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap

/**
 * Anonymous public Bilibili web API. Videos are searched through the WBI endpoint and their DASH
 * AAC audio track is played; no account, cookies, favourites or comments are used.
 */
object BilibiliApi {
    const val USER_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36"
    const val REFERER = "https://www.bilibili.com/"
    private const val API = "https://api.bilibili.com"

    internal val MIXIN_KEY_TAB = intArrayOf(
        46, 47, 18, 2, 53, 8, 23, 32, 15, 50, 10, 31, 58, 3, 45, 35,
        27, 43, 5, 49, 33, 9, 42, 19, 29, 28, 14, 39, 12, 38, 41, 13,
        37, 48, 7, 16, 24, 55, 40, 61, 26, 17, 0, 1, 60, 51, 30, 4,
        22, 25, 54, 21, 56, 59, 6, 63, 57, 62, 11, 36, 20, 34, 44, 52
    )

    internal data class VideoPage(val page: Int, val cid: Long, val durationMs: Long, val part: String)
    internal data class VideoInfo(val aid: Long, val bvid: String, val title: String, val picture: String, val owner: String, val pages: List<VideoPage>)
    private data class MixinKey(val value: String, val expiresAt: Long)

    @Volatile private var cachedKey: MixinKey? = null
    private val videos = ConcurrentHashMap<String, VideoInfo>()

    private fun md5Hex(text: String): String = MessageDigest.getInstance("MD5")
        .digest(text.toByteArray(Charsets.UTF_8))
        .joinToString("") { String.format(Locale.ROOT, "%02x", it.toInt() and 255) }

    private fun sanitize(value: String): String = value.replace(Regex("[!'()*]"), "")

    internal fun mixinKey(raw: String): String {
        if (raw.length < 64) throw IllegalStateException("Incomplete WBI key")
        return MIXIN_KEY_TAB.take(32).map { raw[it] }.joinToString("")
    }

    /** Returns the signed query string. Exposed for signature tests. */
    internal fun signedQuery(params: Map<String, String>, mixinKey: String, nowSeconds: Long): String {
        val sorted = TreeMap<String, String>()
        sorted.putAll(params)
        sorted["wts"] = nowSeconds.toString()
        val canonical = sorted.entries.joinToString("&") { (key, value) ->
            SourceHttp.enc(key) + "=" + SourceHttp.enc(sanitize(value))
        }
        return canonical + "&w_rid=" + md5Hex(canonical + mixinKey)
    }

    private fun keyFromNav(): String {
        val nav = SourceHttp.json("$API/x/web-interface/nav", REFERER, USER_AGENT)
        val img = nav.obj("data")?.obj("wbi_img")
        val imgUrl = img?.text("img_url").orEmpty()
        val subUrl = img?.text("sub_url").orEmpty()
        val raw = imgUrl.substringAfterLast('/').substringBeforeLast('.') + subUrl.substringAfterLast('/').substringBeforeLast('.')
        return mixinKey(raw)
    }

    private fun currentMixinKey(): String {
        val now = System.currentTimeMillis()
        cachedKey?.takeIf { it.expiresAt > now }?.let { return it.value }
        val key = keyFromNav()
        cachedKey = MixinKey(key, now + 6 * 60 * 60 * 1000L)
        return key
    }

    internal fun parseTimestamp(raw: String): Long {
        val value = raw.trim()
        if (value.isEmpty()) return 0L
        if (!value.contains(':')) {
            val seconds = value.toDoubleOrNull() ?: return 0L
            return if (seconds < 0) 0L else (seconds * 1000).toLong()
        }
        var total = 0L
        for (part in value.split(':')) {
            val number = part.toLongOrNull() ?: return 0L
            total = total * 60 + number
        }
        return if (total < 0) 0L else total * 1000
    }

    private fun httpsImage(raw: String): String {
        val value = raw.trim()
        return when {
            value.startsWith("//") -> "https:$value"
            value.startsWith("http://") -> "https://" + value.removePrefix("http://")
            else -> value
        }
    }

    internal fun decodeNumericEntities(text: String): String {
        if (!text.contains("&#")) return text
        fun codePoint(raw: String, radix: Int): String {
            val value = raw.toIntOrNull(radix) ?: return ""
            if (value <= 0 || value > 0x10FFFF || value in 0xD800..0xDFFF) return ""
            return String(Character.toChars(value))
        }
        val hex = Regex("&#x([0-9a-fA-F]{1,6});").replace(text) { codePoint(it.groupValues[1], 16) }
        return Regex("&#([0-9]{1,7});").replace(hex) { codePoint(it.groupValues[1], 10) }
    }

    internal fun titleText(raw: String): String = decodeNumericEntities(cleanSourceText(raw)).replace('\u00a0', ' ').trim()

    internal fun parseSearchTrack(item: JsonObject?): NeteaseTrack? {
        if (item == null) return null
        val bvid = item.text("bvid").trim()
        if (!bvid.matches(Regex("BV[0-9A-Za-z]{10}"))) return null
        val title = titleText(item.text("title"))
        if (title.isEmpty()) return null
        val owner = titleText(item.text("author"))
        val duration = parseTimestamp(item.text("duration"))
        val cover = httpsImage(item.text("pic"))
        val aid = item.text("aid").trim().toLongOrNull() ?: item.number("aid")
        return NeteaseTrack(
            MusicSources.stableId(MusicSource.BILIBILI, bvid),
            title,
            if (owner.isEmpty()) emptyList() else listOf(owner),
            duration,
            cover,
            MusicSource.BILIBILI,
            bvid,
            bvid,
            "",
        ).apply { sourceSongId = aid }
    }

    private fun apiError(root: JsonObject, what: String): Nothing {
        DangoLogger.warn("Bilibili {} failed: code={}", what, root.text("code"))
        throw SourceAccessException("Bilibili is unavailable. Please check your connection and retry.")
    }

    private inline fun <T> friendly(block: () -> T): T = try {
        block()
    } catch (e: SourceAccessException) {
        throw e
    } catch (e: Exception) {
        DangoLogger.warn("Bilibili request failed: {}", e.javaClass.simpleName)
        throw SourceAccessException("Bilibili is unavailable. Please check your connection and retry.")
    }

    fun search(keyword: String, limit: Int = 40): List<NeteaseTrack> {
        val query = keyword.trim()
        if (query.isEmpty()) return emptyList()
        val maximum = limit.coerceIn(1, 100)
        return friendly {
            val direct = Regex("BV[0-9A-Za-z]{10}").find(query)?.value
            if (direct != null) return@friendly videoTracks(direct, maximum)
            val result = ArrayList<NeteaseTrack>()
            val seen = HashSet<String>()
            var page = 1
            while (result.size < maximum && page <= 5) {
                val key = currentMixinKey()
                val signed = signedQuery(mapOf(
                    "search_type" to "video",
                    "keyword" to query,
                    "page" to page.toString(),
                ), key, System.currentTimeMillis() / 1000L)
                val root = SourceHttp.json("$API/x/web-interface/wbi/search/type?$signed", REFERER, USER_AGENT)
                if (root.number("code") != 0L) apiError(root, "search")
                val rows = root.obj("data")?.array("result") ?: JsonArray()
                if (rows.size() == 0) break
                for (element: JsonElement in rows) {
                    if (!element.isJsonObject) continue
                    val track = parseSearchTrack(element.asJsonObject) ?: continue
                    if (seen.add(track.nativeId)) result.add(track)
                    if (result.size >= maximum) break
                }
                page++
            }
            result
        }
    }

    private fun loadVideo(bvid: String): VideoInfo {
        videos[bvid]?.let { return it }
        val root = SourceHttp.json("$API/x/web-interface/view?bvid=$bvid", REFERER, USER_AGENT)
        if (root.number("code") != 0L) apiError(root, "view")
        val data = root.obj("data") ?: apiError(root, "view data")
        val title = titleText(data.text("title"))
        val aid = data.text("aid").trim().toLongOrNull() ?: data.number("aid")
        val owner = titleText(data.obj("owner")?.text("name").orEmpty())
        val pages = ArrayList<VideoPage>()
        for (element in data.array("pages")) {
            if (!element.isJsonObject) continue
            val page = element.asJsonObject
            val number = page.number("page").toInt()
            val cid = page.number("cid")
            if (number <= 0 || cid <= 0) continue
            val seconds = page.number("duration").coerceAtLeast(0)
            pages.add(VideoPage(number, cid, seconds * 1000L, titleText(page.text("part"))))
        }
        if (pages.isEmpty()) {
            val cid = data.number("cid")
            val seconds = data.number("duration").coerceAtLeast(0)
            if (cid > 0) pages.add(VideoPage(1, cid, seconds * 1000L, title))
        }
        if (aid <= 0 || pages.isEmpty()) apiError(root, "view data")
        val info = VideoInfo(aid, bvid, title.ifEmpty { bvid }, httpsImage(data.text("pic")), owner, pages)
        if (videos.size > 256) videos.clear()
        videos[bvid] = info
        return info
    }

    internal fun videoTracks(bvid: String, limit: Int = 100): List<NeteaseTrack> {
        val info = loadVideo(bvid)
        return info.pages.take(limit.coerceAtLeast(1)).map { page ->
            val native = if (page.page <= 1) info.bvid else info.bvid + "_p" + page.page
            val name = if (page.page > 1 && page.part.isNotEmpty() && page.part != info.title) info.title + " - " + page.part else info.title
            NeteaseTrack(
                MusicSources.stableId(MusicSource.BILIBILI, native),
                name,
                if (info.owner.isEmpty()) emptyList() else listOf(info.owner),
                page.durationMs,
                info.picture,
                MusicSource.BILIBILI,
                native,
                native,
                "",
            ).apply { sourceSongId = info.aid }
        }
    }

    private fun isHttpUrl(value: String): Boolean = try {
        val protocol = URL(value).protocol
        protocol == "https" || protocol == "http"
    } catch (_: Exception) { false }

    internal fun aacUrl(dash: JsonObject?, quality: AudioQuality): String? {
        if (dash == null) return null
        val candidates = ArrayList<Pair<Long, String>>()
        for (element in dash.array("audio")) {
            if (!element.isJsonObject) continue
            val audio = element.asJsonObject
            val codecs = audio.text("codecs").trim()
            if (!codecs.startsWith("mp4a.40.2")) continue
            val url = audio.text("baseUrl").ifBlank { audio.text("base_url") }.trim()
            if (!isHttpUrl(url)) continue
            candidates.add(audio.number("bandwidth") to url)
        }
        if (candidates.isEmpty()) return null
        return if (quality == AudioQuality.STANDARD) candidates.minByOrNull { it.first }?.second
        else candidates.maxByOrNull { it.first }?.second
    }

    fun songUrl(track: NeteaseTrack): NeteaseApi.SongUrl? = friendly {
        val match = Regex("^(BV[0-9A-Za-z]{10})(?:_p([0-9]+))?$").matchEntire(track.nativeId) ?: return@friendly null
        val bvid = match.groupValues[1]
        val wantedPage = match.groupValues[2].toIntOrNull() ?: 1
        val info = loadVideo(bvid)
        val page = info.pages.firstOrNull { it.page == wantedPage } ?: info.pages.firstOrNull() ?: return@friendly null
        val root = SourceHttp.json("$API/x/player/playurl?fnval=80&avid=${info.aid}&cid=${page.cid}", REFERER, USER_AGENT)
        if (root.number("code") != 0L) return@friendly null
        val url = aacUrl(root.obj("data")?.obj("dash"), PlaybackQuality.wanted) ?: return@friendly null
        NeteaseApi.SongUrl(url, false)
    }
}

/** Bilibili: public video search; playback uses the AAC-LC audio track of the video. Guest only. */
object BilibiliMusicSource : MusicSourceApi {
    override val source = MusicSource.BILIBILI

    override fun search(query: String) = BilibiliApi.search(query)

    override fun songUrl(track: NeteaseTrack): NeteaseApi.SongUrl? {
        if (track.source != source) return null
        return BilibiliApi.songUrl(track)
    }

    override fun lyrics(track: NeteaseTrack) = null
}
