package app.videolooper

import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.IOException

const val VIDEO_TIMESCALE = 90_000
const val AAC_FRAME_SAMPLES = 1024

/** ISO/IEC 23001-8 colour codes, as stored in the MP4 `colr` box. */
data class ColorCodes(val primaries: Int, val transfer: Int, val matrix: Int, val fullRange: Boolean)

class VideoParams(
    val width: Int,
    val height: Int,
    val rotation: Int,
    val sps: ByteArray,
    val pps: ByteArray,
    val color: ColorCodes?,
)

class AudioParams(val sampleRate: Int, val channels: Int, val config: ByteArray)

enum class Track { VIDEO, AUDIO }

/** A run of consecutive samples of one track, stored contiguously in the payload. */
class Chunk(val track: Track, val firstSample: Int, val sampleCount: Int, val offset: Long)

/**
 * Index of one encoded loop. The sample bytes live in a separate payload file, already interleaved
 * and in MP4 (length-prefixed) form, so an export only has to copy byte ranges.
 *
 * Audio holds one frame more than fits in the loop, stored last in the payload. AAC frames rarely
 * divide the loop evenly, so [LoopPlan] includes that frame only in the loops that need it, which
 * keeps audio and video in sync no matter how many times the loop repeats.
 */
class Segment(
    val video: VideoParams,
    val videoSizes: IntArray,
    val videoDurations: IntArray,
    val keyframes: BooleanArray,
    val audio: AudioParams?,
    val audioSizes: IntArray,
    val chunks: List<Chunk>,
    val payloadSize: Long,
) {
    val loopTicks: Long = videoDurations.sumOf { it.toLong() }

    fun sizes(track: Track) = if (track == Track.VIDEO) videoSizes else audioSizes

    fun writeTo(out: DataOutputStream) = with(out) {
        writeInt(FORMAT_VERSION)
        writeInt(video.width); writeInt(video.height); writeInt(video.rotation)
        writeBytesWithLength(video.sps); writeBytesWithLength(video.pps)
        writeBoolean(video.color != null)
        video.color?.let {
            writeInt(it.primaries); writeInt(it.transfer); writeInt(it.matrix); writeBoolean(it.fullRange)
        }
        writeInt(videoSizes.size)
        for (i in videoSizes.indices) {
            writeInt(videoSizes[i]); writeInt(videoDurations[i]); writeBoolean(keyframes[i])
        }
        writeBoolean(audio != null)
        audio?.let { writeInt(it.sampleRate); writeInt(it.channels); writeBytesWithLength(it.config) }
        writeInt(audioSizes.size)
        audioSizes.forEach { writeInt(it) }
        writeInt(chunks.size)
        chunks.forEach {
            writeInt(it.track.ordinal); writeInt(it.firstSample); writeInt(it.sampleCount); writeLong(it.offset)
        }
        writeLong(payloadSize)
    }

    companion object {
        /** Raise this when the encoding or the file layout changes; it also invalidates old caches. */
        const val FORMAT_VERSION = 1

        fun readFrom(input: DataInputStream): Segment = with(input) {
            if (readInt() != FORMAT_VERSION) throw IOException("Old cache format")
            val width = readInt()
            val height = readInt()
            val rotation = readInt()
            val sps = readBytesWithLength()
            val pps = readBytesWithLength()
            val color = if (readBoolean()) ColorCodes(readInt(), readInt(), readInt(), readBoolean()) else null
            val count = readInt()
            val sizes = IntArray(count)
            val durations = IntArray(count)
            val keyframes = BooleanArray(count)
            for (i in 0 until count) {
                sizes[i] = readInt(); durations[i] = readInt(); keyframes[i] = readBoolean()
            }
            val audio = if (readBoolean()) AudioParams(readInt(), readInt(), readBytesWithLength()) else null
            val audioSizes = IntArray(readInt()) { readInt() }
            val chunks = List(readInt()) { Chunk(Track.entries[readInt()], readInt(), readInt(), readLong()) }
            Segment(
                VideoParams(width, height, rotation, sps, pps, color),
                sizes, durations, keyframes, audio, audioSizes, chunks, readLong(),
            )
        }

        private fun DataOutputStream.writeBytesWithLength(b: ByteArray) { writeInt(b.size); write(b) }
        private fun DataInputStream.readBytesWithLength() = ByteArray(readInt()).also { readFully(it) }
    }
}

object AnnexB {
    /** Splits start-code delimited H.264 data into its NAL units. */
    fun split(data: ByteArray, length: Int = data.size): List<ByteArray> {
        val units = mutableListOf<ByteArray>()
        var unitStart = -1
        var i = 0
        while (i + 2 < length) {
            if (data[i].toInt() == 0 && data[i + 1].toInt() == 0 && data[i + 2].toInt() == 1) {
                if (unitStart >= 0) units += unit(data, unitStart, i)
                unitStart = i + 3
                i += 3
            } else {
                i++
            }
        }
        if (unitStart < 0) throw IOException("H.264 data has no start codes")
        units += unit(data, unitStart, length)
        return units.filter { it.isNotEmpty() }
    }

    /** Converts one access unit to the 4-byte length-prefixed form that MP4 stores. */
    fun toLengthPrefixed(data: ByteArray, length: Int): ByteArray {
        val out = ByteArrayOutputStream(length + 16)
        val stream = DataOutputStream(out)
        for (nal in split(data, length)) {
            stream.writeInt(nal.size)
            stream.write(nal)
        }
        return out.toByteArray()
    }

    /** A NAL unit never ends in a zero byte, so trailing zeros belong to the next start code. */
    private fun unit(data: ByteArray, start: Int, end: Int): ByteArray {
        var last = end
        while (last > start && data[last - 1].toInt() == 0) last--
        return data.copyOfRange(start, last)
    }
}
