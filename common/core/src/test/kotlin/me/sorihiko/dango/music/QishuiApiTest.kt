package me.sorihiko.dango.music

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QishuiApiTest {
    private fun sampleTrack(): JsonObject = JsonParser().parse("""{"id":"7079108541549643812","name":"小半","duration":297240,"artists":[{"name":"陈粒"}],"album":{"id":"6934588483559000065","name":"小梦大半","url_cover":{"uri":"tos-cn-v-2774c002/5af8c2f145914646b1ee21cbb98a38c9","urls":["https://p3-luna.douyinpic.com/img/"],"template_prefix":"tplv-b829550vbb"}}}""").asJsonObject

    @Test fun parsesTrackMetadataAndCover() {
        val track = QishuiApi.parseTrack(sampleTrack())
        assertNotNull(track)
        track!!
        assertEquals(MusicSources.stableId(MusicSource.QISHUI, "7079108541549643812"), track.id)
        assertEquals("小半", track.name)
        assertEquals(listOf("陈粒"), track.artists)
        assertEquals(297240L, track.durationMs)
        assertEquals("小梦大半", track.albumName)
        assertEquals("6934588483559000065", track.albumId)
        assertEquals(MusicSource.QISHUI, track.source)
        assertEquals("7079108541549643812", track.nativeId)
        assertEquals("qishui:7079108541549643812", track.key)
        assertEquals("https://p3-luna.douyinpic.com/img/tos-cn-v-2774c002/5af8c2f145914646b1ee21cbb98a38c9~tplv-b829550vbb-image.image?w=300&q=80", track.coverUrl)
    }

    @Test fun normalizesShortDurationsAndRejectsMissingId() {
        val short = sampleTrack().apply { addProperty("duration", 251) }
        assertEquals(251000L, QishuiApi.parseTrack(short)!!.durationMs)
        assertNull(QishuiApi.parseTrack(JsonObject()))
        assertNull(QishuiApi.parseTrack(null))
    }

    @Test fun selectsPlainAacStreamByBitrate() {
        val videoList = JsonArray()
        fun add(main: String, backup: String, codec: String, vtype: String, bitrate: Long, real: Long) {
            videoList.add(JsonObject().apply {
                addProperty("main_url", main)
                addProperty("backup_url", backup)
                add("video_meta", JsonObject().apply {
                    addProperty("codec_type", codec)
                    addProperty("vtype", vtype)
                    addProperty("bitrate", bitrate)
                    addProperty("real_bitrate", real)
                })
            })
        }
        add("https://cdn/flac", "", "flac", "flac", 990000L, 990000L)
        add("https://cdn/aac-low", "", "aac", "m4a", 66132L, 66132L)
        add("https://cdn/aac-high", "", "aac", "m4a", 129696L, 129696L)
        add("", "https://cdn/backup", "aac", "m4a", 90000L, 0L)
        add("https://cdn/wav", "", "wav", "wav", 800000L, 800000L)
        val model = JsonObject().apply {
            addProperty("video_duration", 30.047)
            add("video_list", videoList)
        }
        val player = JsonObject().apply { addProperty("video_model", model.toString()) }
        val streams = QishuiApi.parseStreams(player)
        assertEquals(3, streams.size)
        assertEquals("https://cdn/aac-high", streams[0].url)
        assertEquals(129696L, streams[0].bitrate)
        assertEquals(30047L, streams[0].durationMs)
        assertEquals("aac", streams[0].codec)
        assertEquals("https://cdn/backup", streams[1].url)
        assertEquals("https://cdn/aac-low", streams[2].url)
        assertTrue(streams.none { it.url.endsWith("flac") || it.url.endsWith("wav") })
        val objectPlayer = JsonObject().apply { add("video_model", model) }
        assertEquals(3, QishuiApi.parseStreams(objectPlayer).size)
        assertTrue(QishuiApi.parseStreams(JsonObject()).isEmpty())
    }

    @Test fun detectsPreviewClipsFromDuration() {
        assertTrue(QishuiApi.isTrial(297240L, 30047L))
        assertTrue(QishuiApi.isTrial(297240L, 0L))
        assertFalse(QishuiApi.isTrial(100000L, 100000L))
        assertFalse(QishuiApi.isTrial(100000L, 95000L))
        assertTrue(QishuiApi.isTrial(100000L, 94999L))
    }

    @Test fun convertsSodaKaraokeToTimedLines() {
        val soda = """[20840,1980]<0,210,0>初<210,150,0>め
[22820,2170]<0,200,0>な<200,200,0>ん"""
        val lines = QishuiApi.parseSoda(soda)
        assertEquals(2, lines.size)
        assertEquals(20840L, lines[0].timeMs)
        assertEquals("初め", lines[0].text)
        val words = lines[0].words
        assertNotNull(words)
        assertEquals(2, words!!.size)
        assertEquals(20840L, words[0].startMs)
        assertEquals(210L, words[0].durMs)
        assertEquals("初", words[0].text)
        assertEquals(21050L, words[1].startMs)
        assertEquals(150L, words[1].durMs)
        assertEquals("め", words[1].text)
        assertEquals(22820L, lines[1].timeMs)
        assertEquals("なん", lines[1].text)
    }

    @Test fun parsesLyricsAndAttachesTranslation() {
        val lyric = JsonObject().apply {
            addProperty("content", "[1000,500]<0,200,0>Hello <200,300,0>world")
            add("translations", JsonObject().apply { addProperty("cn", "[00:01.00]你好世界") })
        }
        val lyrics = QishuiApi.parseLyrics(JsonObject().apply { add("lyric", lyric) })
        assertNotNull(lyrics)
        lyrics!!
        assertEquals("Qishui Music", lyrics.sourceName)
        assertEquals(1, lyrics.lines.size)
        assertEquals(1000L, lyrics.lines[0].timeMs)
        assertEquals("Hello world", lyrics.lines[0].text)
        assertEquals(2, lyrics.lines[0].words?.size)
        assertEquals(1200L, lyrics.lines[0].words!![1].startMs)
        assertEquals("你好世界", lyrics.lines[0].translation)
        assertNull(QishuiApi.parseLyrics(JsonObject().apply { add("lyric", JsonObject()) }))
        assertNull(QishuiApi.parseLyrics(null))
    }

    @Test fun extractsTrackIdFromNumberLinkAndPath() {
        assertEquals("7079108541549643812", QishuiApi.extractTrackId("7079108541549643812"))
        assertEquals("6934588485374314497", QishuiApi.extractTrackId("https://www.qishui.com/share/track?track_id=6934588485374314497&from=share"))
        assertEquals("7104219669103380494", QishuiApi.extractTrackId("https://www.qishui.com/track/7104219669103380494"))
        assertNull(QishuiApi.extractTrackId("One Last Kiss"))
        assertNull(QishuiApi.extractTrackId("1234567"))
    }

    @Test fun guestPicksCanBeFilteredByKeyword() {
        val a = NeteaseTrack(1L, "小半", listOf("陈粒"), 0L, "")
        val b = NeteaseTrack(2L, "虚拟", listOf("陈粒"), 0L, "")
        val c = NeteaseTrack(3L, "One Last Kiss", listOf("宇多田ヒカル"), 0L, "")
        val all = listOf(a, b, c)
        assertEquals(listOf("小半", "虚拟"), QishuiApi.filterFeatured("陈粒", all).map { it.name })
        assertEquals(listOf("小半"), QishuiApi.filterFeatured(" 小半 ", all).map { it.name })
        assertEquals(listOf("One Last Kiss"), QishuiApi.filterFeatured("one last", all).map { it.name })
        assertTrue(QishuiApi.filterFeatured("不存在的歌手", all).isEmpty())
        assertTrue(QishuiApi.filterFeatured("   ", all).isEmpty())
    }

    @Test fun parsesKeywordSearchEnvelopeAndDeduplicates() {
        val data = JsonArray()
        repeat(2) {
            data.add(JsonObject().apply {
                add("entity", JsonObject().apply { add("track", sampleTrack().apply { addProperty("id", "7079108541549643812") }) })
            })
        }
        data.add(JsonObject().apply {
            add("entity", JsonObject().apply { add("track", sampleTrack().apply { addProperty("id", "7079108880600401951"); addProperty("name", "虚拟") }) })
        })
        val root = JsonObject().apply {
            add("result_groups", JsonArray().apply { add(JsonObject().apply { addProperty("id", "tracks"); add("data", data) }) })
        }
        val parsed = QishuiApi.parseSearch(root, 30)
        assertEquals(listOf("小半", "虚拟"), parsed.map { it.name })
        val error = JsonObject().apply { addProperty("status_code", 1000005); add("result_groups", JsonArray()) }
        assertTrue(QishuiApi.parseSearch(error, 30).isEmpty())
    }

    @Test fun qualityLabelUsesDecodedContainerKind() {
        val mp4 = "abcd".toByteArray() + "ftypM4A ".toByteArray()
        assertEquals("mp4", Mp3Probe.kind(mp4))
        assertEquals("AAC", PlaybackQuality.describe(mp4, 297240L))
    }

    @Test fun sourceRejectsForeignTracksAndReportsGuestLimits() {
        val foreign = NeteaseTrack(1L, "x", emptyList(), 0L, "", MusicSource.BODIAN)
        assertNull(QishuiMusicSource.songUrl(foreign))
        assertNull(QishuiMusicSource.lyrics(foreign))
        assertEquals(MusicSource.QISHUI, QishuiMusicSource.source)
        assertTrue(QishuiMusicSource.libraryWarning.contains("preview"))
        val picks = QishuiMusicSource.recommend()
        assertEquals(1, picks.size)
        assertEquals("Qishui guest picks", picks[0].name)
        assertEquals(4, picks[0].trackCount)
        assertTrue(QishuiMusicSource.playlistTracks(12345L).isEmpty())
    }
}
