package me.sorihiko.dango.music

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BilibiliApiTest {
    private val rawKey = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-_"

    @Test fun mixinKeyReordersFirst32TabPositions() {
        assertEquals(64, rawKey.length)
        val mixin = BilibiliApi.mixinKey(rawKey)
        assertEquals(32, mixin.length)
        assertTrue(mixin.startsWith("UVsc1ixG"))
        val expected = BilibiliApi.MIXIN_KEY_TAB.take(32).map { rawKey[it] }.joinToString("")
        assertEquals(expected, mixin)
    }

    @Test fun signedQuerySortsEncodesAndSigns() {
        val query = BilibiliApi.signedQuery(
            mapOf("search_type" to "video", "keyword" to "晴天 a!", "page" to "1"),
            "0123456789abcdef0123456789abcdef",
            1700000000L,
        )
        val canonical = "keyword=%E6%99%B4%E5%A4%A9+a&page=1&search_type=video&wts=1700000000"
        assertEquals(canonical + "&w_rid=37f73ca2cbb523a27fade0e8da1fc6a3", query)
    }

    @Test fun parsesBilibiliTimestamps() {
        assertEquals(317000L, BilibiliApi.parseTimestamp("5:17"))
        assertEquals(3723000L, BilibiliApi.parseTimestamp("01:02:03"))
        assertEquals(12500L, BilibiliApi.parseTimestamp("12.5"))
        assertEquals(0L, BilibiliApi.parseTimestamp(""))
        assertEquals(0L, BilibiliApi.parseTimestamp("unknown"))
    }

    @Test fun parsesSearchVideoIntoPlayableTrackIdentity() {
        val item = JsonObject().apply {
            addProperty("bvid", "BV1d4411N7zD")
            addProperty("aid", 55185686L)
            addProperty("title", "<em class='keyword'>周杰伦</em> - <em>晴天</em>")
            addProperty("author", "zyl2012_音乐无限")
            addProperty("duration", "5:17")
            addProperty("pic", "//i1.hdslb.com/bfs/archive/demo.jpg")
        }
        val track = BilibiliApi.parseSearchTrack(item)
        assertNotNull(track)
        track!!
        assertEquals(MusicSources.stableId(MusicSource.BILIBILI, "BV1d4411N7zD"), track.id)
        assertEquals("周杰伦 - 晴天", track.name)
        assertEquals(listOf("zyl2012_音乐无限"), track.artists)
        assertEquals(317000L, track.durationMs)
        assertEquals("https://i1.hdslb.com/bfs/archive/demo.jpg", track.coverUrl)
        assertEquals(MusicSource.BILIBILI, track.source)
        assertEquals("BV1d4411N7zD", track.nativeId)
        assertEquals("BV1d4411N7zD", track.mediaId)
        assertEquals(55185686L, track.sourceSongId)
        assertEquals("bilibili:BV1d4411N7zD", track.key)
    }

    @Test fun skipsAdvertisementsWithoutVideoId() {
        val item = JsonObject().apply {
            addProperty("bvid", "")
            addProperty("aid", "114514")
            addProperty("title", "推广视频")
            addProperty("author", "up")
            addProperty("duration", 30)
            addProperty("pic", "http://i0.hdslb.com/a.jpg")
        }
        assertNull(BilibiliApi.parseSearchTrack(item))
        item.addProperty("bvid", "BV123")
        assertNull(BilibiliApi.parseSearchTrack(item))
    }

    @Test fun decodesHtmlTitleAndNumericEntities() {
        assertEquals("𝐇i 折", BilibiliApi.titleText("<em>&#x1d407;i</em> &#25240;"))
        assertEquals("x & y", BilibiliApi.titleText("<b>x</b> &amp; y"))
        assertEquals("https://i0.hdslb.com/a.jpg", BilibiliApi.titleText("https://i0.hdslb.com/a.jpg"))
    }

    @Test fun prefersAacLcAndHonoursQuality() {
        val dash = JsonObject()
        val list = com.google.gson.JsonArray()
        fun add(codec: String, bandwidth: Long, url: String) {
            list.add(JsonObject().apply {
                addProperty("codecs", codec)
                addProperty("bandwidth", bandwidth)
                addProperty("baseUrl", url)
            })
        }
        add("mp4a.40.5", 38231L, "https://cdn/he-aac.m4s")
        add("mp4a.40.2", 84710L, "https://cdn/aac-low.m4s")
        add("mp4a.40.2", 169316L, "https://cdn/aac-high.m4s")
        add("mp4a.40.2", 999999L, "ftp://invalid/aac.m4s")
        add("mp4a.40.2", 80000L, "https://cdn/x.m4s")
        list.last().asJsonObject.remove("baseUrl")
        list.last().asJsonObject.addProperty("base_url", "https://cdn/aac-low.m4s")
        dash.add("audio", list)
        assertEquals("https://cdn/aac-high.m4s", BilibiliApi.aacUrl(dash, AudioQuality.HIGH))
        assertEquals("https://cdn/aac-high.m4s", BilibiliApi.aacUrl(dash, AudioQuality.LOSSLESS))
        assertEquals("https://cdn/aac-low.m4s", BilibiliApi.aacUrl(dash, AudioQuality.STANDARD))
        assertNull(BilibiliApi.aacUrl(JsonObject(), AudioQuality.HIGH))
    }

    @Test fun sourceRejectsForeignTracks() {
        val foreign = NeteaseTrack(1L, "x", emptyList(), 0L, "", MusicSource.BODIAN)
        assertNull(BilibiliMusicSource.songUrl(foreign))
        assertNull(BilibiliMusicSource.lyrics(foreign))
        assertEquals(MusicSource.BILIBILI, BilibiliMusicSource.source)
    }
}
