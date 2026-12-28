package app.videolooper

import android.content.Context
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.Effect
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.ChannelMixingAudioProcessor
import androidx.media3.common.audio.ChannelMixingMatrix
import androidx.media3.common.audio.SonicAudioProcessor
import androidx.media3.common.util.UnstableApi
import androidx.media3.effect.Presentation
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import kotlin.math.roundToInt
import kotlin.math.roundToLong

/** Turns the chosen clip into one YouTube-ready encoded loop. */
@OptIn(UnstableApi::class)
class SegmentEncoder(private val context: Context) {

    suspend fun encode(
        source: Uri, info: VideoInfo, options: ExportOptions, output: File, onProgress: (Float) -> Unit,
    ) = withContext(Dispatchers.Main) { // Transformer must be used from one thread with a looper
        val (width, height) = YouTubeFormat.outputSize(info.width, info.height, options.maxShortSide)
        val encoders = DefaultEncoderFactory.Builder(context)
            .setRequestedVideoEncoderSettings(
                VideoEncoderSettings.Builder()
                    .setBitrate(YouTubeFormat.videoBitrate(width, height, info.frameRate))
                    .setiFrameIntervalSeconds(YouTubeFormat.KEYFRAME_INTERVAL_SECONDS)
                    // Without B-frames the loop can be cut at any frame.
                    .setMaxBFrames(0)
                    .build(),
            )
            .setRequestedAudioEncoderSettings(
                AudioEncoderSettings.Builder().setBitrate(YouTubeFormat.AUDIO_BITRATE).build(),
            )
            .build()

        val item = EditedMediaItem.Builder(MediaItem.fromUri(source))
            .setRemoveAudio(!options.keepAudio)
            .setEffects(
                Effects(
                    audioProcessors(),
                    listOf<Effect>(
                        Presentation.createForWidthAndHeight(width, height, Presentation.LAYOUT_SCALE_TO_FIT),
                    ),
                ),
            )
            .build()
        val composition = Composition.Builder(EditedMediaItemSequence.Builder(item).build())
            .setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
            .build()

        val finished = CompletableDeferred<Unit>()
        val transformer = Transformer.Builder(context)
            .setVideoMimeType(MimeTypes.VIDEO_H264)
            .setAudioMimeType(MimeTypes.AUDIO_AAC)
            .setEncoderFactory(encoders)
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    finished.complete(Unit)
                }

                override fun onError(
                    composition: Composition, exportResult: ExportResult, exportException: ExportException,
                ) {
                    finished.completeExceptionally(
                        IOException("This phone could not convert the video (${exportException.errorCodeName})", exportException),
                    )
                }
            })
            .build()

        transformer.start(composition, output.path)
        try {
            val holder = ProgressHolder()
            while (!finished.isCompleted) {
                if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) {
                    onProgress(holder.progress / 100f)
                }
                delay(200)
            }
            finished.await()
        } finally {
            if (!finished.isCompleted) transformer.cancel()
        }
    }

    private fun audioProcessors(): List<AudioProcessor> {
        val toStereo = ChannelMixingAudioProcessor()
        for (channels in 1..6) {
            try {
                toStereo.putChannelMixingMatrix(ChannelMixingMatrix.createForConstantGain(channels, 2))
            } catch (_: UnsupportedOperationException) {
                // No standard down-mix for this layout; the export reports an error if it is used.
            }
        }
        val to48k = SonicAudioProcessor().apply { setOutputSampleRateHz(YouTubeFormat.AUDIO_SAMPLE_RATE) }
        return listOf(toStereo, to48k)
    }

    /** Copies the encoded samples of [mp4] into [payload], interleaved, and returns their index. */
    fun buildSegment(mp4: File, payload: File): Segment {
        val video = TrackReader(mp4, "video/")
        val audio = TrackReader(mp4, "audio/")
        try {
            val videoFormat = video.format ?: throw IOException("The converted file has no video")
            if (videoFormat.getString(MediaFormat.KEY_MIME) != MediaFormat.MIMETYPE_VIDEO_AVC) {
                throw IOException("This phone could not produce H.264 video")
            }

            val times = video.scanTimes()
            if (times.isEmpty()) throw IOException("The converted file has no video frames")
            val durations = frameDurations(times)
            val loopTicks = durations.sumOf { it.toLong() }

            val audioFormat = audio.format
            val audioParams = audioFormat?.let {
                AudioParams(
                    it.getInteger(MediaFormat.KEY_SAMPLE_RATE),
                    it.getInteger(MediaFormat.KEY_CHANNEL_COUNT),
                    it.getByteBuffer("csd-0")?.toBytes() ?: throw IOException("Audio setup data is missing"),
                )
            }
            // One frame more than fits; see Segment.
            val audioCount = audioParams?.let {
                (loopTicks * it.sampleRate / (VIDEO_TIMESCALE.toLong() * AAC_FRAME_SAMPLES)).toInt() + 1
            } ?: 0
            val audioSource = audioParams?.let { AudioFrames(audio, it, times.first()) }

            val videoSizes = IntArray(times.size)
            val keyframes = BooleanArray(times.size)
            val audioSizes = IntArray(audioCount)
            val chunks = mutableListOf<Chunk>()
            var offset = 0L

            BufferedOutputStream(payload.outputStream(), 1 shl 18).use { out ->
                var v = 0
                var a = 0
                var videoTicks = 0L
                while (v < times.size) {
                    val firstVideo = v
                    val videoOffset = offset
                    val groupEnd = videoTicks + VIDEO_TIMESCALE / 2
                    while (v < times.size && videoTicks < groupEnd) {
                        keyframes[v] = video.isKeyframe
                        val raw = video.read() ?: throw IOException("The converted video ended early")
                        val sample = AnnexB.toLengthPrefixed(raw, raw.size)
                        out.write(sample)
                        videoSizes[v] = sample.size
                        offset += sample.size
                        videoTicks += durations[v]
                        v++
                    }
                    chunks += Chunk(Track.VIDEO, firstVideo, v - firstVideo, videoOffset)

                    if (audioParams != null && audioSource != null) {
                        val upTo = (videoTicks * audioParams.sampleRate /
                            (VIDEO_TIMESCALE.toLong() * AAC_FRAME_SAMPLES)).toInt()
                        val firstAudio = a
                        val audioOffset = offset
                        while (a < upTo) {
                            val frame = audioSource.next()
                            out.write(frame)
                            audioSizes[a++] = frame.size
                            offset += frame.size
                        }
                        if (a > firstAudio) {
                            chunks += Chunk(Track.AUDIO, firstAudio, a - firstAudio, audioOffset)
                        }
                    }
                }
                if (audioSource != null) {
                    val frame = audioSource.next()
                    out.write(frame)
                    audioSizes[a] = frame.size
                    chunks += Chunk(Track.AUDIO, a, 1, offset)
                    offset += frame.size
                }
            }
            if (!keyframes[0]) throw IOException("The converted video does not start on a key frame")

            return Segment(
                videoParams(videoFormat), videoSizes, durations, keyframes,
                audioParams, audioSizes, chunks, offset,
            )
        } finally {
            video.release()
            audio.release()
        }
    }

    private fun frameDurations(timesUs: LongArray): IntArray {
        val ticks = LongArray(timesUs.size) {
            ((timesUs[it] - timesUs[0]) * VIDEO_TIMESCALE / 1_000_000.0).roundToLong()
        }
        val last = ticks.lastIndex
        val average = if (last > 0) (ticks[last].toDouble() / last).roundToInt() else VIDEO_TIMESCALE / 30
        return IntArray(ticks.size) { i ->
            val duration = if (i < last) (ticks[i + 1] - ticks[i]).toInt() else average
            if (duration <= 0) throw IOException("The converted video has frames out of order")
            duration
        }
    }

    private fun videoParams(f: MediaFormat): VideoParams {
        val parameterSets = listOf("csd-0", "csd-1").flatMap { key ->
            f.getByteBuffer(key)?.toBytes()?.let { AnnexB.split(it) }.orEmpty()
        }
        fun nal(type: Int) = parameterSets.firstOrNull { it[0].toInt() and 0x1F == type }
            ?: throw IOException("Video setup data is missing")
        return VideoParams(
            f.getInteger(MediaFormat.KEY_WIDTH), f.getInteger(MediaFormat.KEY_HEIGHT),
            f.getInteger(MediaFormat.KEY_ROTATION, 0), nal(7), nal(8), colorCodes(f),
        )
    }

    private fun colorCodes(f: MediaFormat): ColorCodes? {
        if (f.getInteger(MediaFormat.KEY_COLOR_TRANSFER, 0) != MediaFormat.COLOR_TRANSFER_SDR_VIDEO) return null
        val fullRange = f.getInteger(MediaFormat.KEY_COLOR_RANGE, 0) == MediaFormat.COLOR_RANGE_FULL
        return when (f.getInteger(MediaFormat.KEY_COLOR_STANDARD, 0)) {
            MediaFormat.COLOR_STANDARD_BT709 -> ColorCodes(1, 1, 1, fullRange)
            MediaFormat.COLOR_STANDARD_BT601_PAL -> ColorCodes(5, 6, 6, fullRange)
            MediaFormat.COLOR_STANDARD_BT601_NTSC -> ColorCodes(6, 6, 6, fullRange)
            else -> null
        }
    }

    /** Audio frames lined up with the loop, padded when the clip's sound ends before its picture. */
    private class AudioFrames(private val reader: TrackReader, params: AudioParams, videoStartUs: Long) {
        private val silence = if (params.channels == 1) SILENT_MONO else SILENT_STEREO
        private var last: ByteArray? = null
        private var missing = 0

        init {
            // AAC encoders emit about two frames of lead-in. Left in, they are a gap at every seam.
            val lateStart = (videoStartUs * params.sampleRate / 1_000_000.0 / AAC_FRAME_SAMPLES).roundToInt()
            repeat(ENCODER_LEAD_IN_FRAMES + lateStart) { reader.read() }
        }

        fun next(): ByteArray {
            reader.read()?.let { last = it; return it }
            missing++
            // The skipped lead-in leaves the end a little short; hold the sound rather than drop out.
            return last?.takeIf { missing <= ENCODER_LEAD_IN_FRAMES + 1 } ?: silence
        }
    }

    private class TrackReader(file: File, mimePrefix: String) {
        private val extractor = MediaExtractor().apply { setDataSource(file.path) }
        private var buffer = ByteBuffer.allocate(1 shl 20)
        val format: MediaFormat?

        init {
            val index = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith(mimePrefix) == true
            }
            format = index?.let { extractor.selectTrack(it); extractor.getTrackFormat(it) }
        }

        val isKeyframe get() = extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0

        fun scanTimes(): LongArray {
            val times = ArrayList<Long>()
            while (extractor.sampleTime >= 0) {
                times += extractor.sampleTime
                if (!extractor.advance()) break
            }
            extractor.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
            return times.toLongArray()
        }

        fun read(): ByteArray? {
            val size = extractor.sampleSize
            if (size < 0) return null
            if (size > buffer.capacity()) buffer = ByteBuffer.allocate(size.toInt() * 2)
            buffer.clear()
            val n = extractor.readSampleData(buffer, 0)
            if (n < 0) return null
            extractor.advance()
            return buffer.array().copyOf(n)
        }

        fun release() = extractor.release()
    }

    private companion object {
        const val ENCODER_LEAD_IN_FRAMES = 2
        val SILENT_STEREO = byteArrayOf(0x21, 0x00, 0x49, 0x90.toByte(), 0x02, 0x19, 0x00, 0x23, 0x80.toByte())
        val SILENT_MONO = byteArrayOf(0x00, 0xC8.toByte(), 0x00, 0x80.toByte(), 0x23, 0x80.toByte())

        fun ByteBuffer.toBytes() = duplicate().let { b -> b.rewind(); ByteArray(b.remaining()).also { b.get(it) } }
    }
}
