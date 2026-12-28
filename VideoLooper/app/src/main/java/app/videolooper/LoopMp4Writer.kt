package app.videolooper

import java.io.BufferedOutputStream
import java.io.ByteArrayOutputStream
import java.io.DataOutputStream
import java.io.FileOutputStream
import java.io.IOException
import java.nio.channels.FileChannel
import kotlin.math.min

/** Works out which samples each repetition contains so that the result lasts exactly [targetTicks]. */
class LoopPlan(val segment: Segment, val targetTicks: Long) {
    private val loopTicks = segment.loopTicks
    private val fullLoops: Long
    private val lastLoopTicks: Long
    val loopCount: Int

    /** Video samples in a shortened final loop, and the duration of its last sample. */
    private val lastLoopVideo: Int
    private val lastSampleTicks: Int

    init {
        require(targetTicks > 0 && loopTicks > 0)
        fullLoops = targetTicks / loopTicks
        lastLoopTicks = targetTicks % loopTicks
        loopCount = Math.toIntExact(fullLoops + if (lastLoopTicks > 0) 1 else 0)

        var start = 0L
        var count = 0
        var lastDuration = 0L
        while (count < segment.videoDurations.size && start < lastLoopTicks) {
            lastDuration = min(segment.videoDurations[count].toLong(), lastLoopTicks - start)
            start += segment.videoDurations[count]
            count++
        }
        lastLoopVideo = count
        lastSampleTicks = lastDuration.toInt()
    }

    private fun audioFramesUpTo(ticks: Long): Long {
        val rate = segment.audio?.sampleRate ?: return 0
        return ticks * rate / (VIDEO_TIMESCALE.toLong() * AAC_FRAME_SAMPLES)
    }

    val videoSampleCount: Long = fullLoops * segment.videoSizes.size + lastLoopVideo
    val audioSampleCount: Long = audioFramesUpTo(targetTicks)

    private fun sampleCount(loop: Int, track: Track): Int = when (track) {
        Track.VIDEO -> if (loop < fullLoops) segment.videoSizes.size else lastLoopVideo
        Track.AUDIO -> {
            val end = min((loop + 1L) * loopTicks, targetTicks)
            (audioFramesUpTo(end) - audioFramesUpTo(loop * loopTicks)).toInt()
        }
    }

    /** Visits every sample of [track] in the output, as an index into the segment. */
    inline fun forEachSample(track: Track, visit: (Int) -> Unit) {
        for (loop in 0 until loopCount) {
            for (i in 0 until samplesIn(loop, track)) visit(i)
        }
    }

    fun samplesIn(loop: Int, track: Track) = sampleCount(loop, track)

    /** Visits video sample durations, trimming the last one so the total is exact. */
    inline fun forEachVideoDuration(visit: (Int) -> Unit) {
        val total = videoSampleCount
        var n = 0L
        forEachSample(Track.VIDEO) { i ->
            n++
            visit(if (n == total) finalDuration() else segment.videoDurations[i])
        }
    }

    fun finalDuration() = if (lastLoopTicks > 0) lastSampleTicks else segment.videoDurations.last()

    /** Visits every chunk in file order: track, sample count, payload offset and byte length. */
    inline fun forEachChunk(visit: (Track, Int, Long, Long) -> Unit) {
        for (loop in 0 until loopCount) {
            val video = samplesIn(loop, Track.VIDEO)
            val audio = samplesIn(loop, Track.AUDIO)
            for (chunk in segment.chunks) {
                val limit = if (chunk.track == Track.VIDEO) video else audio
                val count = min(chunk.sampleCount, limit - chunk.firstSample)
                if (count <= 0) continue
                val sizes = segment.sizes(chunk.track)
                var bytes = 0L
                for (i in chunk.firstSample until chunk.firstSample + count) bytes += sizes[i]
                visit(chunk.track, count, chunk.offset, bytes)
            }
        }
    }
}

/**
 * Writes the looped MP4 in one sequential pass.
 *
 * Every table can be computed before any media is written, so the index goes at the front of the
 * file ("fast start", which YouTube recommends) without rewriting it afterwards. Offsets are 64-bit,
 * so files may exceed 4 GB. Media bytes go from the cached payload to the output with
 * [FileChannel.transferTo], which avoids copying them through the app's heap.
 */
class LoopMp4Writer(private val plan: LoopPlan) {
    private val segment = plan.segment
    private val audio = segment.audio?.takeIf { plan.audioSampleCount > 0 }

    private val mediaBytes: Long = run {
        var total = 0L
        plan.forEachChunk { _, _, _, bytes -> total += bytes }
        total
    }
    private val ftyp = leaf("ftyp") {
        writeBytes("isom"); writeInt(0x200); writeBytes("isomiso2avc1mp41")
    }

    // Box sizes do not depend on the offset values, so the first pass only measures.
    private val headerSize: Long = ftyp.size + buildMoov(0).size + MDAT_HEADER
    val totalSize: Long = headerSize + mediaBytes

    /** [onProgress] gets bytes written so far; it may throw to abort. */
    fun write(payload: FileChannel, output: FileOutputStream, onProgress: (Long) -> Unit = {}) {
        val header = DataOutputStream(BufferedOutputStream(output, 1 shl 16))
        ftyp.write(header)
        buildMoov(headerSize).write(header)
        header.writeInt(1)
        header.writeBytes("mdat")
        header.writeLong(mediaBytes + MDAT_HEADER)
        header.flush()

        var written = headerSize
        var rangeStart = 0L
        var rangeLength = 0L
        val target = output.channel
        fun flushRange() {
            var position = rangeStart
            var remaining = rangeLength
            while (remaining > 0) {
                onProgress(written)
                val n = payload.transferTo(position, min(remaining, COPY_STEP), target)
                if (n <= 0) throw IOException("The cached loop is incomplete")
                position += n
                remaining -= n
                written += n
            }
        }
        // Neighbouring chunks are merged, so a full repetition is normally a single long copy.
        plan.forEachChunk { _, _, offset, bytes ->
            if (offset == rangeStart + rangeLength) {
                rangeLength += bytes
            } else {
                flushRange()
                rangeStart = offset
                rangeLength = bytes
            }
        }
        flushRange()
        onProgress(written)
    }

    private fun buildMoov(mediaOffset: Long): Box {
        val movieDuration = (plan.targetTicks * MOVIE_TIMESCALE / VIDEO_TIMESCALE).toInt()
        val tracks = mutableListOf(videoTrack(movieDuration, mediaOffset))
        audio?.let { tracks += audioTrack(it, mediaOffset) }
        val mvhd = leaf("mvhd") {
            writeInt(0); writeInt(0); writeInt(0)
            writeInt(MOVIE_TIMESCALE); writeInt(movieDuration)
            writeInt(0x00010000); writeShort(0x0100); writeShort(0); writeLong(0)
            writeMatrix(0, 0, 0)
            repeat(6) { writeInt(0) }
            writeInt(tracks.size + 1)
        }
        return container("moov", listOf(mvhd) + tracks)
    }

    private fun videoTrack(movieDuration: Int, mediaOffset: Long): Box {
        val v = segment.video
        val stsd = leaf("stsd") {
            writeInt(0); writeInt(1)
            val entry = body {
                writeInt(0); writeShort(0); writeShort(1)
                repeat(4) { writeInt(0) }
                writeShort(v.width); writeShort(v.height)
                writeInt(0x00480000); writeInt(0x00480000); writeInt(0)
                writeShort(1); write(ByteArray(32)); writeShort(0x18); writeShort(-1)
                writeBox("avcC", avcConfig(v))
                v.color?.let { c ->
                    writeBox("colr", body {
                        writeBytes("nclx")
                        writeShort(c.primaries); writeShort(c.transfer); writeShort(c.matrix)
                        writeByte(if (c.fullRange) 0x80 else 0)
                    })
                }
                writeBox("pasp", body { writeInt(1); writeInt(1) })
            }
            writeBox("avc1", entry)
        }

        var syncCount = 0L
        plan.forEachSample(Track.VIDEO) { if (segment.keyframes[it]) syncCount++ }
        val stss = table("stss", syncCount, 4) { out ->
            var number = 0
            plan.forEachSample(Track.VIDEO) {
                number++
                if (segment.keyframes[it]) out.writeInt(number)
            }
        }
        var runs = 0L
        videoDurationRuns { _, _ -> runs++ }
        val stts = table("stts", runs, 8) { out ->
            videoDurationRuns { count, delta -> out.writeInt(count); out.writeInt(delta) }
        }
        return track(
            id = 1, movieDuration, v.width, v.height, v.rotation, volume = 0,
            timescale = VIDEO_TIMESCALE, mediaDuration = plan.targetTicks,
            handler = "vide",
            mediaHeader = leaf("vmhd") { writeInt(1); writeLong(0) },
            tables = listOf(stsd, stts, stss) + layoutTables(Track.VIDEO, plan.videoSampleCount, mediaOffset),
        )
    }

    private fun audioTrack(a: AudioParams, mediaOffset: Long): Box {
        val stsd = leaf("stsd") {
            writeInt(0); writeInt(1)
            writeBox("mp4a", body {
                writeInt(0); writeShort(0); writeShort(1)
                writeLong(0)
                writeShort(a.channels); writeShort(16); writeInt(0)
                writeInt(a.sampleRate shl 16)
                writeBox("esds", body { writeInt(0); write(audioDescriptor(a)) })
            })
        }
        val stts = leaf("stts") {
            writeInt(0); writeInt(1)
            writeInt(plan.audioSampleCount.toInt()); writeInt(AAC_FRAME_SAMPLES)
        }
        val mediaDuration = plan.audioSampleCount * AAC_FRAME_SAMPLES
        return track(
            id = 2, (mediaDuration * MOVIE_TIMESCALE / a.sampleRate).toInt(), 0, 0, 0, volume = 0x0100,
            timescale = a.sampleRate, mediaDuration = mediaDuration,
            handler = "soun",
            mediaHeader = leaf("smhd") { writeLong(0) },
            tables = listOf(stsd, stts) + layoutTables(Track.AUDIO, plan.audioSampleCount, mediaOffset),
        )
    }

    /** The tables that say where samples are: stsc, stsz and co64. */
    private fun layoutTables(track: Track, sampleCount: Long, mediaOffset: Long): List<Box> {
        var chunkCount = 0L
        plan.forEachChunk { t, _, _, _ -> if (t == track) chunkCount++ }
        var runs = 0L
        chunkRuns(track) { _, _ -> runs++ }
        val sizes = segment.sizes(track)
        return listOf(
            table("stsc", runs, 12) { out ->
                chunkRuns(track) { firstChunk, samples ->
                    out.writeInt(firstChunk); out.writeInt(samples); out.writeInt(1)
                }
            },
            Box("stsz", 12 + sampleCount * 4) { out ->
                out.writeInt(0); out.writeInt(0); out.writeInt(sampleCount.toInt())
                plan.forEachSample(track) { out.writeInt(sizes[it]) }
            },
            table("co64", chunkCount, 8) { out ->
                var position = mediaOffset
                plan.forEachChunk { t, _, _, bytes ->
                    if (t == track) out.writeLong(position)
                    position += bytes
                }
            },
        )
    }

    private inline fun chunkRuns(track: Track, emit: (Int, Int) -> Unit) {
        var chunk = 0
        var previous = -1
        plan.forEachChunk { t, samples, _, _ ->
            if (t == track) {
                chunk++
                if (samples != previous) {
                    emit(chunk, samples)
                    previous = samples
                }
            }
        }
    }

    private inline fun videoDurationRuns(emit: (Int, Int) -> Unit) {
        var count = 0
        var current = -1
        plan.forEachVideoDuration { d ->
            if (d != current) {
                if (count > 0) emit(count, current)
                current = d
                count = 0
            }
            count++
        }
        if (count > 0) emit(count, current)
    }

    private fun track(
        id: Int, movieDuration: Int, width: Int, height: Int, rotation: Int, volume: Int,
        timescale: Int, mediaDuration: Long, handler: String, mediaHeader: Box, tables: List<Box>,
    ): Box {
        val tkhd = leaf("tkhd") {
            writeInt(7) // enabled, in movie, in preview
            writeInt(0); writeInt(0); writeInt(id); writeInt(0); writeInt(movieDuration)
            writeLong(0); writeShort(0); writeShort(0); writeShort(volume); writeShort(0)
            writeMatrix(rotation, width, height)
            writeInt(width shl 16); writeInt(height shl 16)
        }
        val mdhd = leaf("mdhd") {
            writeInt(0); writeInt(0); writeInt(0)
            writeInt(timescale); writeInt(mediaDuration.toInt()) // unsigned 32-bit; 12 h fits
            writeShort(0x55C4); writeShort(0) // language "und"
        }
        val hdlr = leaf("hdlr") {
            writeInt(0); writeInt(0); writeBytes(handler)
            repeat(3) { writeInt(0) }
            writeBytes("VideoLooper"); writeByte(0)
        }
        val dref = leaf("dref") {
            writeInt(0); writeInt(1); writeBox("url ", body { writeInt(1) })
        }
        val minf = container(
            "minf", listOf(mediaHeader, container("dinf", listOf(dref)), container("stbl", tables)),
        )
        return container("trak", listOf(tkhd, container("mdia", listOf(mdhd, hdlr, minf))))
    }

    private fun avcConfig(v: VideoParams) = body {
        writeByte(1)
        write(v.sps, 1, 3) // profile, compatibility, level
        writeByte(0xFF); writeByte(0xE1)
        writeShort(v.sps.size); write(v.sps)
        writeByte(1); writeShort(v.pps.size); write(v.pps)
        if (v.sps[1].toInt() == 100) { // High profile also states 4:2:0 and 8 bits
            writeByte(0xFD); writeByte(0xF8); writeByte(0xF8); writeByte(0)
        }
    }

    private fun audioDescriptor(a: AudioParams): ByteArray {
        val config = a.config
        return body {
            writeByte(3); writeByte(3 + 2 + 13 + 2 + config.size + 3)
            writeShort(2); writeByte(0)
            writeByte(4); writeByte(13 + 2 + config.size)
            writeByte(0x40); writeByte(0x15); writeByte(0); writeShort(0)
            writeInt(YouTubeFormat.AUDIO_BITRATE); writeInt(YouTubeFormat.AUDIO_BITRATE)
            writeByte(5); writeByte(config.size); write(config)
            writeByte(6); writeByte(1); writeByte(2)
        }
    }

    private class Box(val type: String, bodySize: Long, val writeBody: (DataOutputStream) -> Unit) {
        val size = bodySize + 8
        fun write(out: DataOutputStream) {
            out.writeInt(Math.toIntExact(size))
            out.writeBytes(type)
            writeBody(out)
        }
    }

    private fun body(write: DataOutputStream.() -> Unit): ByteArray =
        ByteArrayOutputStream().also { DataOutputStream(it).write() }.toByteArray()

    private fun leaf(type: String, write: DataOutputStream.() -> Unit): Box {
        val bytes = body(write)
        return Box(type, bytes.size.toLong()) { it.write(bytes) }
    }

    private fun table(type: String, entries: Long, entrySize: Int, write: (DataOutputStream) -> Unit) =
        Box(type, 8 + entries * entrySize) { out ->
            out.writeInt(0); out.writeInt(entries.toInt())
            write(out)
        }

    private fun container(type: String, children: List<Box>) =
        Box(type, children.sumOf { it.size }) { out -> children.forEach { it.write(out) } }

    private fun DataOutputStream.writeBox(type: String, body: ByteArray) {
        writeInt(body.size + 8); writeBytes(type); write(body)
    }

    private fun DataOutputStream.writeMatrix(rotation: Int, width: Int, height: Int) {
        val one = 0x00010000
        val m = when (rotation) {
            90 -> intArrayOf(0, one, -one, 0, height, 0)
            180 -> intArrayOf(-one, 0, 0, -one, width, height)
            270 -> intArrayOf(0, -one, one, 0, 0, width)
            else -> intArrayOf(one, 0, 0, one, 0, 0)
        }
        writeInt(m[0]); writeInt(m[1]); writeInt(0)
        writeInt(m[2]); writeInt(m[3]); writeInt(0)
        writeInt(m[4] shl 16); writeInt(m[5] shl 16); writeInt(0x40000000)
    }

    private companion object {
        const val MOVIE_TIMESCALE = 1000
        const val MDAT_HEADER = 16L
        const val COPY_STEP = 8L shl 20
    }
}
