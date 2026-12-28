package app.videolooper

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import java.io.FileInputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.security.MessageDigest
import kotlin.math.min

data class ExportOptions(val durationSeconds: Int, val maxShortSide: Int, val keepAudio: Boolean)

/** Size as displayed, that is, after applying the clip's rotation. */
data class VideoInfo(
    val width: Int, val height: Int, val durationMs: Long, val frameRate: Float, val hasAudio: Boolean,
) {
    companion object {
        fun read(context: Context, uri: Uri): VideoInfo {
            val r = MediaMetadataRetriever()
            try {
                r.setDataSource(context, uri)
                fun long(key: Int) = r.extractMetadata(key)?.toLongOrNull() ?: 0
                val w = long(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt()
                val h = long(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt()
                val duration = long(MediaMetadataRetriever.METADATA_KEY_DURATION)
                if (w <= 0 || h <= 0 || duration <= 0) throw IOException("This file is not a readable video")
                val frames = long(MediaMetadataRetriever.METADATA_KEY_VIDEO_FRAME_COUNT)
                val sideways = long(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0L
                return VideoInfo(
                    width = if (sideways) h else w,
                    height = if (sideways) w else h,
                    durationMs = duration,
                    frameRate = if (frames > 0) frames * 1000f / duration else 30f,
                    hasAudio = r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO) != null,
                )
            } catch (e: RuntimeException) {
                throw IOException("This video could not be opened", e)
            } finally {
                r.release()
            }
        }
    }
}

/**
 * Identifies a clip by content rather than by address, because pickers can hand out different
 * addresses for one video. Samples the file instead of reading all of it.
 */
fun segmentKey(context: Context, uri: Uri, options: ExportOptions): String {
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update("v${Segment.FORMAT_VERSION}/${options.maxShortSide}/${options.keepAudio}".toByteArray())
    val descriptor = context.contentResolver.openFileDescriptor(uri, "r")
        ?: throw IOException("This video could not be opened")
    descriptor.use {
        FileInputStream(it.fileDescriptor).channel.use { channel ->
            val size = channel.size()
            digest.update(size.toString().toByteArray())
            val block = 256 * 1024
            for (i in 0..8) {
                val position = (size - block).coerceAtLeast(0) * i / 8
                val buffer = ByteBuffer.allocate(min(block.toLong(), size).toInt())
                while (buffer.hasRemaining() && channel.read(buffer, position + buffer.position()) > 0) Unit
                buffer.flip()
                digest.update(buffer)
            }
        }
    }
    return digest.digest().take(16).joinToString("") { "%02x".format(it) }
}
