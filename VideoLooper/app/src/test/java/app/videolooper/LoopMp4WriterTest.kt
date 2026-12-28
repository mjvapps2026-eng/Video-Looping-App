package app.videolooper

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.nio.ByteBuffer
import java.util.Random
import kotlin.math.abs

class LoopMp4WriterTest {
    @get:Rule val folder = TemporaryFolder()

    private class Clip(val segment: Segment, val payload: File, val video: List<ByteArray>, val audio: List<ByteArray>)

    private fun clip(frames: Int = 37, withAudio: Boolean = true): Clip {
        val random = Random(1)
        fun bytes(max: Int) = ByteArray(1 + random.nextInt(max)).also { random.nextBytes(it) }
        val video = List(frames) { bytes(900) }
        val durations = IntArray(frames) { if (it % 5 == 0) 3010 else 3000 }
        val ticks = durations.sumOf { it.toLong() }
        val fit = (ticks * 48000 / (90000L * 1024)).toInt()
        val audio = if (withAudio) List(fit + 1) { bytes(300) } else emptyList()

        val payload = ByteArrayOutputStream()
        val chunks = mutableListOf<Chunk>()
        fun chunk(track: Track, samples: List<ByteArray>, from: Int, to: Int) {
            if (to <= from) return
            chunks += Chunk(track, from, to - from, payload.size().toLong())
            samples.subList(from, to).forEach { payload.write(it) }
        }
        var a = 0
        for (start in 0 until frames step 15) {
            val end = minOf(start + 15, frames)
            chunk(Track.VIDEO, video, start, end)
            val next = if (withAudio) fit * end / frames else 0
            chunk(Track.AUDIO, audio, a, next)
            a = next
        }
        if (withAudio) chunk(Track.AUDIO, audio, fit, fit + 1)

        val file = folder.newFile().apply { writeBytes(payload.toByteArray()) }
        val segment = Segment(
            VideoParams(1920, 1080, 90, byteArrayOf(0x67, 100, 0, 40, 1), byteArrayOf(0x68, 2), ColorCodes(1, 1, 1, false)),
            IntArray(frames) { video[it].size }, durations, BooleanArray(frames) { it % 15 == 0 },
            if (withAudio) AudioParams(48000, 2, byteArrayOf(0x11, 0x90.toByte())) else null,
            IntArray(audio.size) { audio[it].size }, chunks, file.length(),
        )
        return Clip(segment, file, video, audio)
    }

    private fun write(clip: Clip, ticks: Long): ByteArray {
        val out = folder.newFile()
        val writer = LoopMp4Writer(LoopPlan(clip.segment, ticks))
        FileInputStream(clip.payload).channel.use { input ->
            FileOutputStream(out).use { writer.write(input, it) }
        }
        assertEquals("predicted size", writer.totalSize, out.length())
        return out.readBytes()
    }

    private class Atom(val type: String, val start: Int, val end: Int)

    private fun atoms(data: ByteArray, from: Int, to: Int): List<Atom> {
        val result = mutableListOf<Atom>()
        var p = from
        while (p < to) {
            val b = ByteBuffer.wrap(data)
            val size32 = b.getInt(p)
            val type = String(data, p + 4, 4, Charsets.ISO_8859_1)
            val header = if (size32 == 1) 16 else 8
            val size = if (size32 == 1) b.getLong(p + 8).toInt() else size32
            assertTrue("$type size", size >= header && p + size <= to)
            result += Atom(type, p + header, p + size)
            p += size
        }
        assertEquals(to, p)
        return result
    }

    /** An independent reader: resolves every sample through stsc, stsz and co64. */
    private class ParsedTrack(val samples: List<ByteArray>, val durations: List<Int>, val sync: List<Int>)

    private fun tracks(data: ByteArray): List<ParsedTrack> {
        val b = ByteBuffer.wrap(data)
        val top = atoms(data, 0, data.size)
        assertEquals("index must come before media", listOf("ftyp", "moov", "mdat"), top.map { it.type })
        val mdat = top[2]
        fun List<Atom>.get(type: String) = first { it.type == type }
        return atoms(data, top[1].start, top[1].end).filter { it.type == "trak" }.map { trak ->
            val mdia = atoms(data, trak.start, trak.end).get("mdia")
            val minf = atoms(data, mdia.start, mdia.end).get("minf")
            val stblAtom = atoms(data, minf.start, minf.end).get("stbl")
            val stbl = atoms(data, stblAtom.start, stblAtom.end)

            val stsz = stbl.get("stsz").start
            val sizes = List(b.getInt(stsz + 8)) { b.getInt(stsz + 12 + it * 4) }
            val co64 = stbl.get("co64").start
            val offsets = List(b.getInt(co64 + 4)) { b.getLong(co64 + 8 + it * 8) }
            val stsc = stbl.get("stsc").start
            val runs = List(b.getInt(stsc + 4)) { b.getInt(stsc + 8 + it * 12) to b.getInt(stsc + 12 + it * 12) }
            val samples = mutableListOf<ByteArray>()
            offsets.forEachIndexed { i, offset ->
                var position = offset.toInt()
                repeat(runs.last { it.first <= i + 1 }.second) {
                    val size = sizes[samples.size]
                    assertTrue(position >= mdat.start && position + size <= mdat.end)
                    samples += data.copyOfRange(position, position + size)
                    position += size
                }
            }
            assertEquals(sizes.size, samples.size)

            val stts = stbl.get("stts").start
            val durations = List(b.getInt(stts + 4)) {
                b.getInt(stts + 8 + it * 8) to b.getInt(stts + 12 + it * 8)
            }.flatMap { (count, delta) -> List(count) { delta } }
            assertEquals(sizes.size, durations.size)
            val sync = stbl.firstOrNull { it.type == "stss" }?.start?.let { s ->
                List(b.getInt(s + 4)) { b.getInt(s + 8 + it * 4) }
            }.orEmpty()
            ParsedTrack(samples, durations, sync)
        }
    }

    private fun check(clip: Clip, ticks: Long) {
        val parsed = tracks(write(clip, ticks))
        val video = parsed[0]
        assertEquals("exact length", ticks, video.durations.sumOf { it.toLong() })
        video.samples.forEachIndexed { i, s -> assertArrayEquals(clip.video[i % clip.video.size], s) }
        assertEquals(video.samples.indices.filter { it % clip.video.size % 15 == 0 }.map { it + 1 }, video.sync)

        if (clip.audio.isEmpty()) {
            assertEquals(1, parsed.size)
            return
        }
        // Follow the audio through every loop: it restarts with the picture and never drifts.
        val audio = parsed[1].samples
        val frameTicks = 1024 * 90000.0 / 48000
        assertTrue(abs(audio.size * frameTicks - ticks) <= frameTicks)
        var n = 0
        var loop = 0
        while (n < audio.size) {
            assertTrue("drift in loop $loop", abs(n * frameTicks - loop.toDouble() * clip.segment.loopTicks) <= frameTicks)
            var i = 0
            while (n < audio.size && i < clip.audio.size && audio[n].contentEquals(clip.audio[i])) { n++; i++ }
            assertTrue("loop $loop has $i frames", i >= clip.audio.size - 1 || n == audio.size)
            loop++
        }
    }

    @Test fun wholeLoops() = clip().let { check(it, it.segment.loopTicks * 6) }

    @Test fun endsPartWayThroughALoop() = clip().let { check(it, it.segment.loopTicks * 50 + 40_321) }

    @Test fun shorterThanOneLoop() = check(clip(), 50_000)

    @Test fun manyLoops() = check(clip(), 600L * VIDEO_TIMESCALE)

    @Test fun withoutAudio() = check(clip(withAudio = false), 30L * VIDEO_TIMESCALE)

    @Test fun twelveHoursIsPlannedWithoutOverflow() {
        val clip = clip()
        val ticks = YouTubeFormat.MAX_DURATION_SECONDS.toLong() * VIDEO_TIMESCALE
        val writer = LoopMp4Writer(LoopPlan(clip.segment, ticks))
        val loops = ticks / clip.segment.loopTicks
        assertTrue(writer.totalSize > loops * (clip.segment.payloadSize - 300))
        assertTrue(ticks < 1L shl 32)
    }

    @Test fun cacheReturnsWhatWasStoredAndDropsTheOldest() {
        val clip = clip()
        val dir = folder.newFolder()
        val cache = SegmentCache(dir).apply { prepare() }
        for (key in listOf("old", "new")) {
            val temp = cache.tempFile("payload")
            clip.payload.copyTo(temp)
            cache.store(key, clip.segment, temp)
        }
        File(dir, "old.index").setLastModified(1_000)
        val found = cache.find("new")!!.segment
        assertArrayEquals(serialize(clip.segment), serialize(found))
        cache.trim(clip.segment.payloadSize, keepKey = "new")
        assertEquals(null, cache.find("old"))
        assertTrue(cache.find("new") != null)

        File(dir, "new.payload").writeBytes(byteArrayOf(1))
        assertEquals("damaged entries are ignored", null, cache.find("new"))
    }

    private fun serialize(s: Segment): ByteArray {
        val bytes = ByteArrayOutputStream().also { s.writeTo(DataOutputStream(it)) }.toByteArray()
        Segment.readFrom(DataInputStream(ByteArrayInputStream(bytes)))
        return bytes
    }

    @Test fun convertsStartCodesToLengths() {
        val input = byteArrayOf(0, 0, 0, 1, 0x67, 5, 0, 0, 1, 0x65, 7, 8)
        assertArrayEquals(
            byteArrayOf(0, 0, 0, 2, 0x67, 5, 0, 0, 0, 3, 0x65, 7, 8),
            AnnexB.toLengthPrefixed(input, input.size),
        )
    }

    @Test fun outputSizes() {
        assertEquals(1920 to 1080, YouTubeFormat.outputSize(3840, 2160, 1080))
        assertEquals(1080 to 1920, YouTubeFormat.outputSize(1080, 1920, 2160))
        assertEquals(8_000_000, YouTubeFormat.videoBitrate(1920, 1080, 30f))
        assertEquals(12_000_000, YouTubeFormat.videoBitrate(1080, 1920, 60f))
    }
}
