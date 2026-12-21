package me.sorihiko.dango.music

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import me.sorihiko.dango.DangoLogger
import me.sorihiko.dango.lyrics.Lyrics
import me.sorihiko.dango.lyrics.LyricsProvider
import java.net.HttpURLConnection
import java.net.URL
import java.util.Base64
import java.util.Locale
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

/**
 * Guest-only public transport for Bodian Music (Kuwo). The app API is used without an account:
 * no login, tokens, favourites, cloud drive or user playlists are read or written here.
 */
object BodianApi {
    const val USER_AGENT = "Dart/3.3 (dart:io)"
    const val REFERER = "https://www.kuwo.cn/"
    private const val API = "https://bd-api.kuwo.cn/api/"
    private const val LYRIC = "https://mlyric.kuwo.cn/mobi.s"
    private const val MAX_PLAYLIST_TRACKS = 1000

    private class ApiException(val code: Int, message: String) : RuntimeException(message)

    data class PlaylistRef(val id: String, val source: Int)

    /** Public playlist IDs are anonymous hashes of the raw id; keep the wire reference for playback. */
    private val playlistRefs = ConcurrentHashMap<Long, PlaylistRef>()

    /** The app sends an anonymous install id; a per-process random hex id is accepted for guest calls. */
    private val deviceId: String by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        UUID.randomUUID().toString().replace("-", "")
    }

    internal fun bitrateLadder(quality: AudioQuality): List<Int> = when (quality) {
        AudioQuality.STANDARD -> listOf(128)
        AudioQuality.HIGH -> listOf(20000, 320, 128)
        AudioQuality.LOSSLESS -> listOf(2000, 20000, 128)
    }

    private fun first(vararg values: String): String = values.firstOrNull { it.isNotBlank() }?.trim().orEmpty()

    private fun longOr(wire: JsonObject, key: String, fallback: Long): Long =
        wire.get(key)?.takeIf { it.isJsonPrimitive }?.asString?.trim()?.toLongOrNull() ?: fallback

    internal fun parseTrack(wire: JsonObject?): NeteaseTrack? {
        if (wire == null) return null
        var nativeId = first(wire.text("id"), wire.text("rid"), wire.text("musicRid"))
        if (nativeId.startsWith("MUSIC_")) nativeId = nativeId.substring("MUSIC_".length)
        if (nativeId.isEmpty()) return null
        val names = wire.array("artists").mapNotNull { item ->
            if (!item.isJsonObject) return@mapNotNull null
            cleanSourceText(item.asJsonObject.text("name")).trim().takeIf { it.isNotEmpty() }
        }
        val fallbackArtist = cleanSourceText(wire.text("artist")).trim()
        val artists = when {
            names.isNotEmpty() -> names
            fallbackArtist.isNotEmpty() -> listOf(fallbackArtist)
            else -> emptyList()
        }
        val cover = first(wire.text("albumPic"), wire.text("albumPic120"), wire.text("cover"), wire.text("pic"))
            .replace(Regex("(?i)\\.webp(?=\$|[?#])"), ".jpg")
        val name = cleanSourceText(first(wire.text("name"), wire.text("songName"))).trim()
        val album = cleanSourceText(first(wire.text("album"), wire.obj("albumInfo")?.text("name").orEmpty())).trim()
        val seconds = longOr(wire, "duration", 0L).coerceAtLeast(0L)
        val durationMs = if (seconds > Long.MAX_VALUE / 1000L) Long.MAX_VALUE else seconds * 1000L
        val albumId = wire.text("albumId").trim().toLongOrNull()?.takeIf { it > 0L }?.toString().orEmpty()
        return NeteaseTrack(
            MusicSources.stableId(MusicSource.BODIAN, nativeId),
            name,
            artists,
            durationMs,
            cover,
            MusicSource.BODIAN,
            nativeId,
            nativeId,
            albumId,
        ).apply {
            albumName = album
            sourceSongId = nativeId.toLongOrNull()?.takeIf { it > 0L } ?: 0L
        }
    }

    internal fun tracksFrom(rows: JsonArray): List<NeteaseTrack> = rows.mapNotNull { item ->
        if (item.isJsonObject) parseTrack(item.asJsonObject) else null
    }

    internal fun parsePlaylist(wire: JsonObject?, defaultSource: Int): NeteasePlaylist? {
        if (wire == null) return null
        val rawId = first(wire.text("id"), wire.text("playlistId"))
        var name = cleanSourceText(first(wire.text("name"), wire.text("title"))).trim()
        if (rawId.isEmpty() || name.isEmpty()) return null
        var source = wire.text("sourceType").trim().toIntOrNull() ?: 0
        if (source <= 0) source = wire.text("source").trim().toIntOrNull() ?: defaultSource
        if (source <= 0) source = defaultSource
        val cover = first(wire.text("pic"), wire.text("cover"), wire.text("albumPic"))
        val count = longOr(wire, "musicCount", longOr(wire, "musicnum", longOr(wire, "total", 0L)))
        val platformId = "pl-$source-$rawId"
        val id = MusicSources.stableId(MusicSource.BODIAN, platformId)
        playlistRefs[id] = PlaylistRef(rawId, source)
        return NeteasePlaylist(id, name, count.coerceIn(0L, Int.MAX_VALUE.toLong()).toInt(), cover, false)
    }

    internal fun playlistsFrom(rows: JsonArray, defaultSource: Int): List<NeteasePlaylist> = rows.mapNotNull { item ->
        if (item.isJsonObject) parsePlaylist(item.asJsonObject, defaultSource) else null
    }

    private fun apiUrl(path: String, params: Map<String, String>): String {
        val query = params.entries.joinToString("&") { (key, value) -> "${SourceHttp.enc(key)}=${SourceHttp.enc(value)}" }
        return "$API$path" + if (query.isEmpty()) "" else "?$query"
    }

    private fun request(path: String, params: Map<String, String> = emptyMap()): JsonObject {
        val url = apiUrl(path, params)
        val conn = URL(url).openConnection() as HttpURLConnection
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 8000
            conn.readTimeout = 15000
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("plat", "win")
            conn.setRequestProperty("channel", "W1")
            conn.setRequestProperty("ver", "1.1.7")
            conn.setRequestProperty("svrver", "13")
            conn.setRequestProperty("api-ver", "application/json")
            conn.setRequestProperty("brand", "Windows")
            conn.setRequestProperty("net", "wifi")
            conn.setRequestProperty("devid", deviceId)
            conn.setRequestProperty("qimei36", deviceId)
            conn.setRequestProperty("Accept", "application/json")
            conn.setRequestProperty("Accept-Encoding", "identity")
            val code = conn.responseCode
            val stream = if (code in 200..299) conn.inputStream else conn.errorStream
            val text = stream?.bufferedReader(Charsets.UTF_8)?.use { it.readText() }.orEmpty()
            if (code != 200) throw ApiException(code, "HTTP $code")
            val envelope = JsonParser().parse(text).asJsonObject
            val result = envelope.text("code").trim().toIntOrNull() ?: -1
            if (result != 200) throw ApiException(result, envelope.text("msg").ifEmpty { "API error $result" })
            return envelope.obj("data") ?: JsonObject()
        } catch (e: ApiException) {
            throw e
        } catch (e: Exception) {
            // Do not surface raw transport messages: they can contain the signed request URL.
            throw ApiException(-1, e.javaClass.simpleName)
        } finally {
            conn.disconnect()
        }
    }

    private inline fun <T> friendly(block: () -> T): T = try {
        block()
    } catch (e: ApiException) {
        DangoLogger.warn("Bodian request failed: code={}", e.code)
        throw SourceAccessException(
            if (e.code == 20012 || e.code == 20018 || e.code == 20019) "This song is not available to guest listeners. Try another song."
            else "Bodian Music is unavailable. Please check your connection and retry."
        )
    }

    fun search(keyword: String, limit: Int = 40): List<NeteaseTrack> {
        val query = keyword.trim()
        if (query.isEmpty()) return emptyList()
        val count = limit.coerceIn(1, 100)
        return friendly {
            val data = request("search/music/list", linkedMapOf(
                "keyword" to query, "pn" to "0", "rn" to count.toString(), "correct" to "1"
            ))
            tracksFrom(data.array("resultList"))
        }
    }

    /** Optional playlist search; useful for discovery and covered by the same anonymous endpoint. */
    fun searchPlaylists(keyword: String, limit: Int = 20): List<NeteasePlaylist> {
        val query = keyword.trim()
        if (query.isEmpty()) return emptyList()
        val count = limit.coerceIn(1, 100)
        return friendly {
            val data = request("search/playlist/list", linkedMapOf(
                "keyword" to query, "pn" to "1", "rn" to count.toString()
            ))
            val rows = data.get("playLists")?.takeIf { it.isJsonArray }?.asJsonArray ?: data.array("resultList")
            playlistsFrom(rows, 4)
        }
    }

    /** Public recommendation wall. Account-personalised modules are deliberately not requested. */
    fun recommendPlaylists(limit: Int = 100): List<NeteasePlaylist> {
        val maximum = limit.coerceIn(1, 100)
        return friendly {
            val data = request("service/home/module", linkedMapOf("moduleId" to "2"))
            val merged = LinkedHashMap<Long, NeteasePlaylist>()
            for (rows in listOf(data.array("songList"), data.array("playLists"))) {
                for (playlist in playlistsFrom(rows, 4)) merged.putIfAbsent(playlist.id, playlist)
            }
            merged.values.take(maximum)
        }
    }

    internal fun playlistRef(id: Long): PlaylistRef? = playlistRefs[id]

    fun playlistTracks(id: Long, limit: Int = MAX_PLAYLIST_TRACKS): List<NeteaseTrack> {
        val ref = playlistRefs[id] ?: return emptyList()
        val maximum = limit.coerceIn(1, MAX_PLAYLIST_TRACKS)
        return friendly {
            val result = ArrayList<NeteaseTrack>()
            var page = 1
            while (result.size < maximum) {
                val remaining = (maximum - result.size).coerceAtMost(100)
                val data = request("service/playlist/${SourceHttp.enc(ref.id)}/musicList", linkedMapOf(
                    "pn" to page.toString(), "rn" to remaining.toString(), "source" to ref.source.toString()
                ))
                val rows = data.get("list")?.takeIf { it.isJsonArray }?.asJsonArray ?: break
                if (rows.size() == 0) break
                val before = result.size
                result.addAll(tracksFrom(rows))
                if (rows.size() < 100 || result.size == before) break
                page++
            }
            result.take(maximum)
        }
    }

    fun songUrl(trackId: String, quality: AudioQuality = PlaybackQuality.wanted): NeteaseApi.SongUrl? {
        val musicId = trackId.trim().removePrefix("MUSIC_")
        if (musicId.isEmpty() || !musicId.matches(Regex("[0-9]{1,30}"))) return null
        for (bitrate in bitrateLadder(quality)) {
            try {
                val data = request("play/music/v2/audioUrl", linkedMapOf(
                    "devId" to deviceId, "musicId" to musicId, "br" to bitrate.toString(), "freeSign" to ""
                ))
                val format = data.text("format").trim().lowercase(Locale.ROOT)
                val url = first(data.text("audioHttpsUrl"), data.text("audioUrl"))
                // Guest FLAC masters can exceed 100 MB; the player downloads into memory, so use MP3 streams only.
                if (!isHttpUrl(url) || format != "mp3") continue
                return NeteaseApi.SongUrl(url, false)
            } catch (e: ApiException) {
                if (e.code == 20012 || e.code == 20018 || e.code == 20019) continue
                DangoLogger.warn("Bodian audio URL unavailable: code={}", e.code)
                return null
            } catch (e: Exception) {
                DangoLogger.warn("Bodian audio URL failed: {}", e.javaClass.simpleName)
                return null
            }
        }
        return null
    }

    private fun isHttpUrl(value: String): Boolean = try {
        val protocol = URL(value).protocol
        protocol == "https" || protocol == "http"
    } catch (_: Exception) {
        false
    }

    internal fun lyricRequestPlain(trackId: String): String =
        "type=lyric&req=2&lrcx=0&rid=${trackId.trim()}&songname=&artist=&corp=kuwo&fromchannel=bodian"

    internal fun decodeLyricBody(body: String): String? = try {
        val root = JsonParser().parse(body).asJsonObject
        val content = root.obj("data")?.text("content").orEmpty()
        if (content.isEmpty()) null else String(Base64.getDecoder().decode(content), Charsets.UTF_8)
    } catch (_: Exception) {
        null
    }

    /** Returns the plain LRC text, or null when the song has no public lyric. */
    fun lyricText(trackId: String): String? {
        val id = trackId.trim().removePrefix("MUSIC_")
        if (id.isEmpty()) return null
        val encoded = Base64.getEncoder().encodeToString(lyricRequestPlain(id).toByteArray(Charsets.UTF_8))
        val url = "$LYRIC?f=bodian&q=${SourceHttp.enc(encoded)}"
        val conn = try { URL(url).openConnection() as HttpURLConnection } catch (_: Exception) { return null }
        try {
            conn.instanceFollowRedirects = false
            conn.connectTimeout = 8000
            conn.readTimeout = 15000
            conn.setRequestProperty("User-Agent", USER_AGENT)
            conn.setRequestProperty("Accept-Encoding", "identity")
            val code = conn.responseCode
            if (code != 200) return null
            val body = conn.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
            return decodeLyricBody(body)
        } catch (e: Exception) {
            DangoLogger.warn("Bodian lyric request failed: {}", e.javaClass.simpleName)
            return null
        } finally {
            conn.disconnect()
        }
    }
}

/** Bodian Music: public catalogue, guest MP3 playback and timed lyrics. Guest mode only. */
object BodianMusicSource : MusicSourceApi {
    override val source = MusicSource.BODIAN
    override val libraryWarning = "Guest playback: only free songs are available. Paid or VIP songs need the official app."

    override fun search(query: String) = BodianApi.search(query)
    override fun recommend() = BodianApi.recommendPlaylists(100)

    override fun songUrl(track: NeteaseTrack): NeteaseApi.SongUrl? {
        if (track.source != source) return null
        return BodianApi.songUrl(track.nativeId, PlaybackQuality.wanted)
    }

    override fun lyrics(track: NeteaseTrack): Lyrics? {
        if (track.source != source) return null
        val text = BodianApi.lyricText(track.nativeId) ?: return null
        val lines = try { LyricsProvider.parseLrc(text) } catch (_: Exception) { emptyList() }
        return if (lines.isEmpty()) null else Lyrics(lines, source.label)
    }

    override fun playlistTracks(id: Long) = BodianApi.playlistTracks(id)
}
