package app.videolooper

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.os.StatFs
import android.provider.MediaStore
import android.text.format.Formatter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.min

sealed interface ExportStatus {
    data object Idle : ExportStatus
    data class Encoding(val progress: Float) : ExportStatus
    data class Saving(val progress: Float) : ExportStatus
    data class Done(val uri: Uri, val bytes: Long, val reusedLoop: Boolean) : ExportStatus
    data class Failed(val message: String) : ExportStatus

    val isRunning get() = this is Encoding || this is Saving
}

class LoopExporter(private val context: Context) {
    private val cache = SegmentCache(File(context.cacheDir, "loops"))

    suspend fun export(
        source: Uri, options: ExportOptions, onStatus: (ExportStatus) -> Unit,
    ): ExportStatus.Done = withContext(Dispatchers.IO) {
        onStatus(ExportStatus.Encoding(0f))
        cache.prepare()
        val key = segmentKey(context, source, options)
        val cached = cache.find(key)
        val entry = cached ?: encodeLoop(key, source, options, onStatus)
        cache.trim(cacheLimit(), keepKey = key)

        val writer = LoopMp4Writer(LoopPlan(entry.segment, options.durationSeconds.toLong() * VIDEO_TIMESCALE))
        val free = StatFs(Environment.getExternalStorageDirectory().path).availableBytes
        if (writer.totalSize + SPARE_BYTES > free) {
            throw IOException(
                "Not enough space: this video needs ${size(writer.totalSize)} and ${size(free)} is free. " +
                    "Choose a shorter length or a lower resolution.",
            )
        }
        val uri = save(writer, entry.payload, options, onStatus)
        ExportStatus.Done(uri, writer.totalSize, reusedLoop = cached != null)
    }

    private suspend fun encodeLoop(
        key: String, source: Uri, options: ExportOptions, onStatus: (ExportStatus) -> Unit,
    ): SegmentCache.Entry {
        val encoder = SegmentEncoder(context)
        val mp4 = cache.tempFile("encoded")
        val payload = cache.tempFile("payload")
        try {
            encoder.encode(source, VideoInfo.read(context, source), options, mp4) {
                onStatus(ExportStatus.Encoding(it))
            }
            return cache.store(key, encoder.buildSegment(mp4, payload), payload)
        } finally {
            mp4.delete()
            payload.delete()
        }
    }

    /** Writes straight into the gallery entry, so the large file never exists twice. */
    private suspend fun save(
        writer: LoopMp4Writer, payload: File, options: ExportOptions, onStatus: (ExportStatus) -> Unit,
    ): Uri {
        val job = currentCoroutineContext()
        val resolver = context.contentResolver
        val s = options.durationSeconds
        val stamp = SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(Date())
        val length = String.format(Locale.US, "%dh%02dm%02ds", s / 3600, s / 60 % 60, s % 60)
        val values = ContentValues().apply {
            put(MediaStore.Video.Media.DISPLAY_NAME, "Loop_${length}_$stamp.mp4")
            put(MediaStore.Video.Media.MIME_TYPE, "video/mp4")
            put(MediaStore.Video.Media.RELATIVE_PATH, "${Environment.DIRECTORY_MOVIES}/Video Looper")
            put(MediaStore.Video.Media.IS_PENDING, 1)
        }
        val collection = MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        val uri = resolver.insert(collection, values) ?: throw IOException("Could not create the video file")
        try {
            val descriptor = resolver.openFileDescriptor(uri, "rw")
                ?: throw IOException("Could not open the video file")
            descriptor.use { pfd ->
                FileInputStream(payload).channel.use { input ->
                    FileOutputStream(pfd.fileDescriptor).use { output ->
                        var lastPercent = -1L
                        writer.write(input, output) { written ->
                            job.ensureActive()
                            val percent = written * 100 / writer.totalSize
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onStatus(ExportStatus.Saving(percent / 100f))
                            }
                        }
                        output.fd.sync()
                    }
                }
            }
            resolver.update(uri, ContentValues().apply { put(MediaStore.Video.Media.IS_PENDING, 0) }, null, null)
            return uri
        } catch (e: Throwable) {
            resolver.delete(uri, null, null)
            throw e
        }
    }

    private fun cacheLimit() = min(MAX_CACHE_BYTES, context.cacheDir.usableSpace / 10)

    private fun size(bytes: Long) = Formatter.formatShortFileSize(context, bytes)

    private companion object {
        const val MAX_CACHE_BYTES = 1L shl 30
        const val SPARE_BYTES = 200L shl 20
    }
}
