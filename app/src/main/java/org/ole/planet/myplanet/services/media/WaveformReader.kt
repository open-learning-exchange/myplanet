package org.ole.planet.myplanet.services.media

import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.Log
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.ole.planet.myplanet.utils.DispatcherProvider

class WaveformReader @Inject constructor(private val dispatcherProvider: DispatcherProvider) {
    suspend fun read(file: File, timelineMs: Long, barCount: Int, onPartial: (List<Float>) -> Unit): List<Float> = withContext(dispatcherProvider.io) {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(file.absolutePath)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("audio/")
            } ?: return@withContext emptyList()
            extractor.selectTrack(track)
            val format = extractor.getTrackFormat(track)
            codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME).orEmpty())
            codec.configure(format, null, null, 0)
            codec.start()
            WaveformAccumulator(barCount, timelineMs * 1000).also { decode(extractor, codec, format, it, onPartial) }.bars()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Log.w(TAG, "Could not read waveform", e)
            emptyList()
        } finally {
            codec?.release()
            extractor.release()
        }
    }

    private suspend fun decode(extractor: MediaExtractor, codec: MediaCodec, sourceFormat: MediaFormat, waveform: WaveformAccumulator, onPartial: (List<Float>) -> Unit) {
        val info = MediaCodec.BufferInfo()
        var format = sourceFormat
        var samples = ShortArray(0)
        var inputDone = false
        var lastPartial = TimeSource.Monotonic.markNow()
        while (true) {
            currentCoroutineContext().ensureActive()
            while (!inputDone) {
                val inputIndex = codec.dequeueInputBuffer(0)
                if (inputIndex < 0) break
                inputDone = feed(extractor, codec, inputIndex)
            }
            val index = codec.dequeueOutputBuffer(info, TIMEOUT_US)
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) format = codec.outputFormat
            if (index < 0) continue
            val buffer = codec.getOutputBuffer(index)
            if (buffer != null && info.size > 0) {
                buffer.position(info.offset).limit(info.offset + info.size)
                val isFloat = format.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                    format.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                val count = info.size / if (isFloat) Float.SIZE_BYTES else Short.SIZE_BYTES
                if (samples.size < count) samples = ShortArray(count)
                copySamples(buffer, isFloat, samples, count)
                waveform.add(
                    samples, count, info.presentationTimeUs,
                    format.getInteger(MediaFormat.KEY_CHANNEL_COUNT), format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                )
            }
            codec.releaseOutputBuffer(index, false)
            if (lastPartial.elapsedNow() >= PARTIAL_INTERVAL) {
                onPartial(waveform.bars())
                lastPartial = TimeSource.Monotonic.markNow()
            }
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return
        }
    }

    private fun feed(extractor: MediaExtractor, codec: MediaCodec, index: Int): Boolean {
        val size = codec.getInputBuffer(index)?.let { extractor.readSampleData(it, 0) } ?: -1
        if (size < 0) {
            codec.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            return true
        }
        codec.queueInputBuffer(index, 0, size, extractor.sampleTime, 0)
        extractor.advance()
        return false
    }

    private fun copySamples(buffer: ByteBuffer, isFloat: Boolean, target: ShortArray, count: Int) {
        buffer.order(ByteOrder.nativeOrder())
        if (isFloat) {
            val floats = buffer.asFloatBuffer()
            for (i in 0 until count) {
                target[i] = (floats.get() * Short.MAX_VALUE).toInt()
                    .coerceIn(Short.MIN_VALUE.toInt(), Short.MAX_VALUE.toInt()).toShort()
            }
        } else {
            buffer.asShortBuffer().get(target, 0, count)
        }
    }

    companion object {
        private const val TAG = "WaveformReader"
        private const val TIMEOUT_US = 5_000L
        private val PARTIAL_INTERVAL = 500.milliseconds
    }
}
