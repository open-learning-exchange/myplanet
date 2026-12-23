package org.ole.planet.myplanet.services.media

import kotlin.math.pow
import kotlin.math.roundToInt
import org.ole.planet.myplanet.model.MediaExportPlan
import org.ole.planet.myplanet.model.MediaSourceInfo

object MediaEditPlanner {
    const val TRIM_STEP_MS = 2_000L
    private const val DEFAULT_VIDEO_QUALITY = 720
    private const val MAX_VIDEO_SOUND_BITRATE = 128_000
    private const val DEFAULT_FRAME_RATE = 30
    private const val BITS_PER_PIXEL = 0.1
    private const val BITRATE_TOLERANCE = 1.02
    private const val INDEX_BYTES_PER_SECOND = 600L
    private const val WORTH_REENCODING_VIDEO = 0.8
    private const val WORTH_REENCODING_AUDIO = 0.9
    private val audioQualities = listOf(96, 128, 192, 320)
    private val videoQualities = listOf(480, 576, 720, 1080)

    fun qualities(info: MediaSourceInfo): List<Int> = if (info.isVideo) {
        videoQualities.filter { it <= info.shortSide }.ifEmpty { listOf(info.shortSide) }
    } else {
        audioQualities.filter { it * 1000 <= info.bitrate * BITRATE_TOLERANCE }
            .ifEmpty { listOf((info.bitrate / 1000.0).roundToInt().coerceAtLeast(1)) }
    }

    fun defaultQuality(info: MediaSourceInfo): Int {
        val options = qualities(info)
        return if (info.isVideo && DEFAULT_VIDEO_QUALITY in options) DEFAULT_VIDEO_QUALITY else options.last()
    }

    fun timelineMs(durationMs: Long): Long =
        ((durationMs + TRIM_STEP_MS - 1) / TRIM_STEP_MS).coerceAtLeast(1) * TRIM_STEP_MS

    fun canTrim(durationMs: Long): Boolean = timelineMs(durationMs) > TRIM_STEP_MS

    fun plan(info: MediaSourceInfo, quality: Int, startMs: Long, endMs: Long): MediaExportPlan {
        val isTrimmedAtEnd = endMs < info.durationMs
        val isTrimmed = startMs > 0 || isTrimmedAtEnd
        return if (info.isVideo) {
            planVideo(info, quality, startMs, endMs, isTrimmed, isTrimmedAtEnd)
        } else {
            val bitrate = minOf(quality * 1000, info.bitrate)
            val keepsOriginal = !isTrimmed && bitrate >= info.bitrate * WORTH_REENCODING_AUDIO
            MediaExportPlan(
                isVideo = false,
                startMs = startMs,
                endMs = endMs,
                isTrimmedAtEnd = isTrimmedAtEnd,
                shortSide = null,
                videoBitrate = 0,
                audioBitrate = bitrate,
                toneMapHdr = false,
                keepsOriginal = keepsOriginal,
                estimatedBytes = estimate(info, keepsOriginal, bitrate, endMs - startMs)
            )
        }
    }

    private fun planVideo(
        info: MediaSourceInfo, quality: Int, startMs: Long, endMs: Long, isTrimmed: Boolean, isTrimmedAtEnd: Boolean
    ): MediaExportPlan {
        val shortSide = minOf(quality, info.shortSide)
        val scale = shortSide.toDouble() / info.shortSide
        val pixels = shortSide * info.longSide * scale
        val frameRate = info.frameRate.takeIf { it > 0 } ?: DEFAULT_FRAME_RATE
        val sourceCap = info.bitrate * (scale * scale).pow(0.75)
        val videoBitrate = minOf(pixels * frameRate * BITS_PER_PIXEL, sourceCap).toInt().coerceAtLeast(1)
        val audioBitrate = when {
            !info.hasAudio -> 0
            info.audioBitrate > 0 -> minOf(info.audioBitrate, MAX_VIDEO_SOUND_BITRATE)
            else -> MAX_VIDEO_SOUND_BITRATE
        }
        val isScaled = shortSide < info.shortSide
        val keepsOriginal = !isTrimmed && !isScaled && videoBitrate >= info.bitrate * WORTH_REENCODING_VIDEO
        return MediaExportPlan(
            isVideo = true,
            startMs = startMs,
            endMs = endMs,
            isTrimmedAtEnd = isTrimmedAtEnd,
            shortSide = shortSide.takeIf { isScaled },
            videoBitrate = videoBitrate,
            audioBitrate = audioBitrate,
            toneMapHdr = info.isHdr,
            keepsOriginal = keepsOriginal,
            estimatedBytes = estimate(info, keepsOriginal, videoBitrate + audioBitrate, endMs - startMs)
        )
    }

    private fun estimate(info: MediaSourceInfo, keepsOriginal: Boolean, bitrate: Int, keptMs: Long): Long =
        if (keepsOriginal) info.sizeBytes else minOf((bitrate / 8L + INDEX_BYTES_PER_SECOND) * keptMs / 1_000, info.sizeBytes)
}
