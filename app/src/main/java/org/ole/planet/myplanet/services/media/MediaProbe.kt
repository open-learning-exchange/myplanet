package org.ole.planet.myplanet.services.media

import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.util.Log
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withContext
import org.ole.planet.myplanet.model.MediaSourceInfo
import org.ole.planet.myplanet.utils.DispatcherProvider

class MediaProbe @Inject constructor(private val dispatcherProvider: DispatcherProvider) {
    suspend fun read(file: File): MediaSourceInfo? = withContext(dispatcherProvider.io) {
        val retriever = MediaMetadataRetriever()
        val extractor = MediaExtractor()
        try {
            retriever.setDataSource(file.absolutePath)
            extractor.setDataSource(file.absolutePath)
            val tracks = (0 until extractor.trackCount).map { extractor.getTrackFormat(it) }
            describe(file, retriever, tracks)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Unreadable media file", e)
            null
        } finally {
            extractor.release()
            retriever.release()
        }
    }

    private fun describe(file: File, retriever: MediaMetadataRetriever, tracks: List<MediaFormat>): MediaSourceInfo? {
        val video = tracks.firstOrNull { it.mime.startsWith("video/") }
        val audio = tracks.firstOrNull { it.mime.startsWith("audio/") }
        if (video == null && audio == null) return null
        val durationMs = retriever.number(MediaMetadataRetriever.METADATA_KEY_DURATION)
            ?: tracks.maxOf { if (it.containsKey(MediaFormat.KEY_DURATION)) it.getLong(MediaFormat.KEY_DURATION) / 1000 else 0L }
        if (durationMs <= 0) return null

        val sizeBytes = file.length()
        val averageBitrate = (sizeBytes * 8_000 / durationMs).coerceIn(1, Int.MAX_VALUE.toLong()).toInt()
        val audioBitrate = audio?.int(MediaFormat.KEY_BIT_RATE) ?: 0
        if (video == null) {
            val reported = retriever.number(MediaMetadataRetriever.METADATA_KEY_BITRATE)?.toInt()?.takeIf { it > 0 }
                ?: audioBitrate.takeIf { it > 0 }
            return MediaSourceInfo(
                isVideo = false,
                durationMs = durationMs,
                sizeBytes = sizeBytes,
                bitrate = minOf(reported ?: averageBitrate, averageBitrate)
            )
        }

        val width = retriever.number(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toInt()
            ?: video.int(MediaFormat.KEY_WIDTH) ?: return null
        val height = retriever.number(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toInt()
            ?: video.int(MediaFormat.KEY_HEIGHT) ?: return null
        if (width <= 0 || height <= 0) return null
        val videoBitrate = video.int(MediaFormat.KEY_BIT_RATE)?.takeIf { it > 0 } ?: averageBitrate
        val transfer = video.int(MediaFormat.KEY_COLOR_TRANSFER)
        return MediaSourceInfo(
            isVideo = true,
            durationMs = durationMs,
            sizeBytes = sizeBytes,
            bitrate = minOf(videoBitrate, averageBitrate),
            shortSide = minOf(width, height),
            longSide = maxOf(width, height),
            frameRate = video.int(MediaFormat.KEY_FRAME_RATE) ?: 0,
            hasAudio = audio != null,
            audioBitrate = audioBitrate,
            isHdr = transfer == MediaFormat.COLOR_TRANSFER_HLG || transfer == MediaFormat.COLOR_TRANSFER_ST2084
        )
    }

    private val MediaFormat.mime: String get() = getString(MediaFormat.KEY_MIME).orEmpty()

    private fun MediaFormat.int(key: String): Int? {
        if (!containsKey(key)) return null
        return try {
            getInteger(key)
        } catch (_: ClassCastException) {
            getFloat(key).toInt()
        }
    }

    private fun MediaMetadataRetriever.number(key: Int): Long? = extractMetadata(key)?.toLongOrNull()

    companion object {
        private const val TAG = "MediaProbe"
    }
}
