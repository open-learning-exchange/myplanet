package org.ole.planet.myplanet.services.media

import android.content.Context
import android.net.Uri
import android.os.Build
import androidx.annotation.OptIn
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.Clock
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSourceBitmapLoader
import androidx.media3.effect.Presentation
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.extractor.DefaultExtractorsFactory
import androidx.media3.transformer.AudioEncoderSettings
import androidx.media3.transformer.Composition
import androidx.media3.transformer.DefaultAssetLoaderFactory
import androidx.media3.transformer.DefaultDecoderFactory
import androidx.media3.transformer.DefaultEncoderFactory
import androidx.media3.transformer.EditedMediaItem
import androidx.media3.transformer.EditedMediaItemSequence
import androidx.media3.transformer.Effects
import androidx.media3.transformer.ExportException
import androidx.media3.transformer.ExportResult
import androidx.media3.transformer.InAppMp4Muxer
import androidx.media3.transformer.ProgressHolder
import androidx.media3.transformer.Transformer
import androidx.media3.transformer.VideoEncoderSettings
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import javax.inject.Inject
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.ole.planet.myplanet.model.MediaExportPlan
import org.ole.planet.myplanet.utils.DispatcherProvider

@OptIn(UnstableApi::class)
class MediaExporter @Inject constructor(@ApplicationContext private val context: Context, private val dispatcherProvider: DispatcherProvider) {
    suspend fun export(source: File, output: File, plan: MediaExportPlan, onProgress: (Int) -> Unit) {
        val clipping = MediaItem.ClippingConfiguration.Builder().setStartPositionMs(plan.startMs)
        if (plan.isTrimmedAtEnd) clipping.setEndPositionMs(plan.endMs)
        val mediaItem = MediaItem.Builder()
            .setUri(Uri.fromFile(source))
            .setClippingConfiguration(clipping.build())
            .build()
        val videoEffects = listOfNotNull(plan.shortSide?.let { Presentation.createForShortSide(it) })
        val item = EditedMediaItem.Builder(mediaItem)
            .setRemoveVideo(!plan.isVideo)
            .setEffects(Effects(emptyList(), videoEffects))
            .build()

        val encoders = DefaultEncoderFactory.Builder(context)
        if (plan.audioBitrate > 0) {
            encoders.setRequestedAudioEncoderSettings(AudioEncoderSettings.Builder().setBitrate(plan.audioBitrate).build())
        }
        val transformer = Transformer.Builder(context).setAudioMimeType(MimeTypes.AUDIO_AAC)
        if (plan.isVideo) {
            encoders.setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(plan.videoBitrate).build())
            transformer.setVideoMimeType(MimeTypes.VIDEO_H264)
        }
        transformer.setEncoderFactory(encoders.build())
        transformer.setMuxerFactory(muxers(isLarge = plan.estimatedBytes >= STREAMABLE_FROM_BYTES))
        run(transformer, composition(item, plan.toneMapHdr), output, onProgress)
    }

    suspend fun rewrap(source: File, output: File) {
        val item = EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(source))).setRemoveVideo(true).build()
        run(Transformer.Builder(context).setMuxerFactory(muxers(isLarge = false)), composition(item, toneMapHdr = false), output) {}
    }

    private fun muxers(isLarge: Boolean) = InAppMp4Muxer.Factory().setAttemptStreamableOutputEnabled(isLarge)

    private fun composition(item: EditedMediaItem, toneMapHdr: Boolean): Composition {
        val builder = Composition.Builder(EditedMediaItemSequence.Builder(item).build())
        if (toneMapHdr && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setHdrMode(Composition.HDR_MODE_TONE_MAP_HDR_TO_SDR_USING_OPEN_GL)
        }
        return builder.build()
    }

    private suspend fun run(builder: Transformer.Builder, composition: Composition, output: File, onProgress: (Int) -> Unit) = withContext(dispatcherProvider.main) {
        val finished = CompletableDeferred<Unit>()
        val transformer = builder
            .setAssetLoaderFactory(
                DefaultAssetLoaderFactory(
                    context, DefaultDecoderFactory.Builder(context).build(), Clock.DEFAULT,
                    seekableSourceFactory(context), DataSourceBitmapLoader.Builder(context).build()
                )
            )
            .addListener(object : Transformer.Listener {
                override fun onCompleted(composition: Composition, exportResult: ExportResult) {
                    finished.complete(Unit)
                }

                override fun onError(composition: Composition, exportResult: ExportResult, exportException: ExportException) {
                    finished.completeExceptionally(exportException)
                }
            })
            .build()
        var succeeded = false
        try {
            transformer.start(composition, output.absolutePath)
            coroutineScope {
                val progress = launch {
                    val holder = ProgressHolder()
                    while (true) {
                        if (transformer.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) onProgress(holder.progress)
                        delay(PROGRESS_INTERVAL)
                    }
                }
                finished.await()
                progress.cancel()
            }
            succeeded = true
        } finally {
            if (!succeeded) {
                transformer.cancel()
                output.delete()
            }
        }
    }

    companion object {
        private const val STREAMABLE_FROM_BYTES = 8_000_000L
        private val PROGRESS_INTERVAL = 200.milliseconds

        fun seekableSourceFactory(context: Context): DefaultMediaSourceFactory = DefaultMediaSourceFactory(context, DefaultExtractorsFactory().setConstantBitrateSeekingEnabled(true))
    }
}
