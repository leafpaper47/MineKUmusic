package me.sorihiko.dango.music

import com.google.gson.JsonParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class BodianApiTest {
    private fun obj(json: String) = JsonParser().parse(json).asJsonObject

    @Test fun trackKeepsIdentityArtistsCoverAndAlbum() {
        val wire = obj("""
            {"id":78932517,"musicRid":"MUSIC_78932517","name":"晴天","artists":[{"name":"周杰伦"},{"name":"Another"}],
             "artist":"fallback","duration":176,"album":"叶惠美","albumId":12345,
             "albumPic":"https://img.example/a.webp?x=1","albumPic120":"https://img.example/b.jpg","payInfo":{"paytype":0}}
        """.trimIndent())
        val track = BodianApi.parseTrack(wire)
        assertNotNull(track)
        track!!
        assertEquals(MusicSource.BODIAN, track.source)
        assertEquals("78932517", track.nativeId)
        assertEquals("78932517", track.mediaId)
        assertEquals(176000L, track.durationMs)
        assertEquals("晴天", track.name)
        assertEquals(listOf("周杰伦", "Another"), track.artists)
        assertEquals("叶惠美", track.albumName)
        assertEquals("12345", track.albumId)
        assertEquals(78932517L, track.sourceSongId)
        assertEquals("https://img.example/a.jpg?x=1", track.coverUrl)
        assertEquals("bodian:78932517", track.key)
        assertEquals(SourceIdentity.stableId(MusicSource.BODIAN, "78932517"), track.id)
    }

    @Test fun trackFallsBackToRidArtistStringAndAlbumInfo() {
        val track = BodianApi.parseTrack(obj("""
            {"rid":"MUSIC_437675153","songName":"Rock &amp; Roll","artist":"Singer A","duration":"215",
             "cover":"https://img.example/c.webp","albumInfo":{"name":"Album B"},"albumId":0}
        """.trimIndent()))
        assertNotNull(track)
        track!!
        assertEquals("437675153", track.nativeId)
        assertEquals("Rock & Roll", track.name)
        assertEquals(listOf("Singer A"), track.artists)
        assertEquals(215000L, track.durationMs)
        assertEquals("https://img.example/c.jpg", track.coverUrl)
        assertEquals("Album B", track.albumName)
        assertEquals("", track.albumId)
        assertEquals(437675153L, track.sourceSongId)
    }

    @Test fun invalidTracksAreSkipped() {
        assertNull(BodianApi.parseTrack(obj("""{"id":"","name":"No identity"}""")))
        assertNull(BodianApi.parseTrack(obj("""{"id":"MUSIC_","name":"Empty rid"}""")))
        val rows = JsonParser().parse("""[{"id":1,"name":"One"},{"name":"Missing id"},{"id":2,"name":"Two"}]""").asJsonArray
        assertEquals(listOf("1", "2"), BodianApi.tracksFrom(rows).map { it.nativeId })
    }

    @Test fun playlistUsesWireSourceTypeAndRegistersReference() {
        val playlist = BodianApi.parsePlaylist(obj("""
            {"id":72216693,"name":"推荐歌单","pic":"https://img.example/p.jpg","sourceType":13,"musicCount":92}
        """.trimIndent()), 4)
        assertNotNull(playlist)
        playlist!!
        assertEquals(SourceIdentity.stableId(MusicSource.BODIAN, "pl-13-72216693"), playlist.id)
        assertEquals("推荐歌单", playlist.name)
        assertEquals(92, playlist.trackCount)
        assertEquals("https://img.example/p.jpg", playlist.coverUrl)
        assertEquals(false, playlist.owned)
        val ref = BodianApi.playlistRef(playlist.id)
        assertNotNull(ref)
        assertEquals("72216693", ref!!.id)
        assertEquals(13, ref.source)
    }

    @Test fun playlistFallsBackToSourceThenDefault() {
        val fromWire = BodianApi.parsePlaylist(obj("""{"playlistId":3358370056,"title":"Search hit","sourceType":0,"source":4,"musicnum":"182"}"""), 9)
        assertNotNull(fromWire)
        fromWire!!
        assertEquals(SourceIdentity.stableId(MusicSource.BODIAN, "pl-4-3358370056"), fromWire.id)
        assertEquals(182, fromWire.trackCount)
        assertEquals(4, BodianApi.playlistRef(fromWire.id)!!.source)
        val fallback = BodianApi.parsePlaylist(obj("""{"id":99,"name":"Fallback","sourceType":0}"""), 5)
        assertNotNull(fallback)
        assertEquals(5, BodianApi.playlistRef(fallback!!.id)!!.source)
        assertNull(BodianApi.parsePlaylist(obj("""{"id":"","name":"No id"}"""), 4))
        assertNull(BodianApi.parsePlaylist(obj("""{"id":1,"name":""}"""), 4))
    }

    @Test fun bitrateLadderMatchesGuestReference() {
        assertEquals(listOf(128), BodianApi.bitrateLadder(AudioQuality.STANDARD))
        assertEquals(listOf(20000, 320, 128), BodianApi.bitrateLadder(AudioQuality.HIGH))
        assertEquals(listOf(2000, 20000, 128), BodianApi.bitrateLadder(AudioQuality.LOSSLESS))
    }

    @Test fun lyricRequestAndResponseDecode() {
        assertEquals("type=lyric&req=2&lrcx=0&rid=78932517&songname=&artist=&corp=kuwo&fromchannel=bodian",
            BodianApi.lyricRequestPlain(" 78932517 "))
        val lrc = "[00:03.31]词：周杰伦\n[00:03.31]曲：周杰伦"
        val encoded = Base64.getEncoder().encodeToString(lrc.toByteArray(Charsets.UTF_8))
        assertEquals(lrc, BodianApi.decodeLyricBody("""{"code":200,"data":{"content":"$encoded"}}"""))
        assertNull(BodianApi.decodeLyricBody("""{"code":200,"data":{}}"""))
        assertNull(BodianApi.decodeLyricBody("""{"code":200,"data":{"content":"@@@"}}"""))
        assertNull(BodianApi.decodeLyricBody("not json"))
        assertTrue(BodianApi.lyricText(" ") == null)
        assertNull(BodianApi.songUrl("not-a-number"))
    }
}
