package app.videolooper

import kotlin.math.min
import kotlin.math.roundToInt

/** Output settings based on YouTube's recommended upload encoding settings (SDR). */
object YouTubeFormat {
    const val AUDIO_SAMPLE_RATE = 48_000
    const val AUDIO_BITRATE = 384_000
    const val KEYFRAME_INTERVAL_SECONDS = 0.5f

    /** YouTube accepts at most 12 hours per video. */
    const val MAX_DURATION_SECONDS = 12 * 3600

    /** Accounts that are not phone-verified are limited to 15 minutes. */
    const val UNVERIFIED_LIMIT_SECONDS = 15 * 60

    /** Never upscales, keeps the aspect ratio, and returns even dimensions as H.264 needs. */
    fun outputSize(width: Int, height: Int, maxShortSide: Int): Pair<Int, Int> {
        val scale = min(1.0, maxShortSide.toDouble() / min(width, height))
        fun even(v: Int) = ((v * scale / 2).roundToInt() * 2).coerceAtLeast(2)
        return even(width) to even(height)
    }

    fun videoBitrate(width: Int, height: Int, frameRate: Float): Int {
        val highFrameRate = frameRate > 35f
        val shortSide = min(width, height)
        val mbps = when {
            shortSide > 1440 -> if (highFrameRate) 60.0 else 40.0
            shortSide > 1080 -> if (highFrameRate) 24.0 else 16.0
            shortSide > 720 -> if (highFrameRate) 12.0 else 8.0
            shortSide > 480 -> if (highFrameRate) 7.5 else 5.0
            else -> if (highFrameRate) 4.0 else 2.5
        }
        return (mbps * 1_000_000).toInt()
    }

    fun estimatedBytes(videoBitrate: Int, withAudio: Boolean, seconds: Int): Long =
        (videoBitrate.toLong() + if (withAudio) AUDIO_BITRATE else 0) * seconds / 8
}
