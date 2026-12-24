package me.sorihiko.dango.music

import net.sourceforge.jaad.aac.Decoder
import net.sourceforge.jaad.aac.SampleBuffer
import net.sourceforge.jaad.mp4.MP4Container
import net.sourceforge.jaad.mp4.api.AudioTrack
import java.io.ByteArrayInputStream

/**
 * AAC decoder for plain M4A files and fragmented MP4 (DASH audio) streams.
 * JAAD provides the AAC-LC bitstream decoder and reads the MP4 metadata. For fragmented files it does
 * not follow moof/trun, so access units are located here and fed to the same Decoder one by one.
 */
internal class Mp4Aac(private val bytes: ByteArray) : AudioDecoder {
    private data class Box(val type: String, val start: Int, val payload: Int, val end: Int)
    private data class Sample(val offset: Int, val size: Int)

    private val decoder: Decoder
    private val fragments: List<Sample>
    private val movieTrack: AudioTrack?
    private var sampleIndex = 0
    private val buffer = SampleBuffer()

    init {
        val movie = MP4Container(ByteArrayInputStream(bytes)).getMovie()
        val audio = movie.getTracks(AudioTrack.AudioCodec.AAC).firstOrNull() as? AudioTrack
            ?: throw SourceAccessException("Unsupported MP4 audio: AAC track is required.")
        decoder = Decoder(audio.decoderSpecificInfo)
        val parsed = fragmentSamples()
        if (parsed != null) {
            fragments = parsed
            movieTrack = null
        } else {
            fragments = emptyList()
            movieTrack = audio
        }
    }

    private fun u32(pos: Int): Long = ((bytes[pos].toLong() and 255) shl 24) or
        ((bytes[pos + 1].toLong() and 255) shl 16) or
        ((bytes[pos + 2].toLong() and 255) shl 8) or
        (bytes[pos + 3].toLong() and 255)

    private fun i32(pos: Int): Int = u32(pos).toInt()
    private fun u24(pos: Int): Int = ((bytes[pos].toInt() and 255) shl 16) or ((bytes[pos + 1].toInt() and 255) shl 8) or (bytes[pos + 2].toInt() and 255)
    private fun u64(pos: Int): Long = (u32(pos) shl 32) or u32(pos + 4)
    private fun type(pos: Int): String = String(bytes, pos, 4, Charsets.ISO_8859_1)

    private fun boxes(start: Int, end: Int): List<Box> {
        val result = ArrayList<Box>()
        var p = start
        while (p + 8 <= end) {
            var size = u32(p)
            val name = type(p + 4)
            var header = 8
            if (size == 1L) {
                if (p + 16 > end) break
                size = u64(p + 8)
                header = 16
            } else if (size == 0L) {
                size = (end - p).toLong()
            }
            if (size < header || size > end - p) break
            result.add(Box(name, p, p + header, (p + size).toInt()))
            p += size.toInt()
        }
        return result
    }

    /** Returns null for a plain MP4 (JAAD can read its sample table); empty list means a broken fragment. */
    private fun fragmentSamples(): List<Sample>? {
        val top = boxes(0, bytes.size)
        if (top.none { it.type == "moof" }) return null
        val result = ArrayList<Sample>()
        for (moof in top) {
            if (moof.type != "moof") continue
            for (traf in boxes(moof.payload, moof.end).filter { it.type == "traf" }) {
                var base = moof.start.toLong()
                var defaultSize = 0
                var running = base
                for (box in boxes(traf.payload, traf.end)) {
                    val p = box.payload
                    when (box.type) {
                        "tfhd" -> {
                            if (p + 8 > box.end) return emptyList()
                            val flags = u24(p + 1)
                            var c = p + 8
                            if (flags and 0x1 != 0) {
                                if (c + 8 > box.end) return emptyList()
                                base = u64(c); c += 8
                            }
                            if (flags and 0x2 != 0) c += 4
                            if (flags and 0x8 != 0) {
                                if (c + 4 > box.end) return emptyList()
                                c += 4
                            }
                            if (flags and 0x10 != 0) {
                                if (c + 4 > box.end) return emptyList()
                                defaultSize = u32(c).toInt(); c += 4
                            }
                            running = base
                        }
                        "trun" -> {
                            if (p + 8 > box.end) return emptyList()
                            val flags = u24(p + 1)
                            val count = u32(p + 4)
                            if (count > bytes.size) return emptyList()
                            var c = p + 8
                            var dataPtr = running
                            if (flags and 0x1 != 0) {
                                if (c + 4 > box.end) return emptyList()
                                dataPtr = base + i32(c); c += 4
                            }
                            if (flags and 0x4 != 0) c += 4
                            repeat(count.toInt()) {
                                if (flags and 0x100 != 0) {
                                    if (c + 4 > box.end) return emptyList()
                                    c += 4
                                }
                                val size = if (flags and 0x200 != 0) {
                                    if (c + 4 > box.end) return emptyList()
                                    u32(c).toInt().also { c += 4 }
                                } else defaultSize
                                if (flags and 0x400 != 0) c += 4
                                if (flags and 0x800 != 0) c += 4
                                if (size < 0 || dataPtr < 0 || dataPtr + size > bytes.size) return emptyList()
                                if (size > 0) result.add(Sample(dataPtr.toInt(), size))
                                dataPtr += size.toLong()
                                running = dataPtr
                            }
                        }
                    }
                }
            }
        }
        return result
    }

    private fun nextRaw(): ByteArray? {
        if (movieTrack == null) {
            if (sampleIndex >= fragments.size) return null
            val sample = fragments[sampleIndex++]
            return bytes.copyOfRange(sample.offset, sample.offset + sample.size)
        }
        val track = movieTrack
        if (!track.hasMoreFrames()) return null
        return track.readNextFrame()?.data
    }

    override fun read(): AudioDecoder.Frame? {
        var failures = 0
        while (failures <= 128) {
            val raw = nextRaw() ?: return null
            try {
                decoder.decodeFrame(raw, buffer)
                val pcm = buffer.data
                val rate = buffer.sampleRate
                val channels = buffer.channels
                if (rate !in 8000..192000 || channels !in 1..2 || pcm.size < channels * 2 || pcm.size % (channels * 2) != 0) {
                    throw IllegalStateException("Unsupported AAC audio format")
                }
                val pcm16 = ShortArray(pcm.size / 2)
                for (i in pcm16.indices) {
                    pcm16[i] = (((pcm[i * 2].toInt() and 255) shl 8) or (pcm[i * 2 + 1].toInt() and 255)).toShort()
                }
                if (pcm16.isEmpty()) continue
                return AudioDecoder.Frame(pcm16, pcm16.size, rate, channels)
            } catch (_: Exception) {
                failures++
            }
        }
        throw IllegalStateException("Too many damaged AAC audio frames")
    }

    override fun close() {}
}
