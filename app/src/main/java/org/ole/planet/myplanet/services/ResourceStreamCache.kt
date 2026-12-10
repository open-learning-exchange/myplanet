package org.ole.planet.myplanet.services

import android.content.Context
import android.net.Uri
import android.util.Log
import androidx.annotation.OptIn
import androidx.annotation.VisibleForTesting
import androidx.core.net.toUri
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheKeyFactory
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import dagger.hilt.android.qualifiers.ApplicationContext
import java.io.File
import java.io.IOException
import java.util.Collections
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.ole.planet.myplanet.di.ApplicationScope
import org.ole.planet.myplanet.repository.ResourcesRepository
import org.ole.planet.myplanet.utils.DispatcherProvider
import org.ole.planet.myplanet.utils.DownloadUtils
import org.ole.planet.myplanet.utils.FileUtils

@OptIn(UnstableApi::class)
@Singleton
class ResourceStreamCache @Inject constructor(
    @ApplicationContext private val context: Context,
    private val resourcesRepository: ResourcesRepository,
    private val dispatcherProvider: DispatcherProvider,
    @ApplicationScope private val applicationScope: CoroutineScope
) {
    private val inFlight: MutableSet<String> = Collections.synchronizedSet(mutableSetOf())

    @VisibleForTesting
    internal val cache: Cache by lazy {
        SimpleCache(
            File(context.filesDir, CACHE_DIR),
            LeastRecentlyUsedCacheEvictor(MAX_CACHE_BYTES),
            StandaloneDatabaseProvider(context)
        )
    }

    suspend fun warmUp() {
        withContext(dispatcherProvider.io) { cache }
    }

    fun wrap(upstream: DataSource.Factory): DataSource.Factory =
        CacheDataSource.Factory()
            .setCache(cache)
            .setCacheKeyFactory(cacheKeyFactory)
            .setUpstreamDataSourceFactory(upstream)
            .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)

    fun saveForOffline(url: String, authCookie: String) {
        val upstream = DefaultHttpDataSource.Factory()
            .setUserAgent("ExoPlayer")
            .setAllowCrossProtocolRedirects(true)
            .setDefaultRequestProperties(mapOf("Cookie" to authCookie))
        saveForOffline(url, upstream)
    }

    @VisibleForTesting
    internal fun saveForOffline(url: String, upstream: DataSource.Factory) {
        if (!inFlight.add(url)) return
        applicationScope.launch {
            try {
                withContext(dispatcherProvider.io) { completeAndExport(url, upstream) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "saveForOffline: could not save ${FileUtils.getFileNameFromUrl(url)}", e)
            } finally {
                inFlight.remove(url)
            }
        }
    }

    private suspend fun completeAndExport(url: String, upstream: DataSource.Factory) {
        val finalFile = FileUtils.getSDPathFromUrl(context, url)
        val dataSpec = DataSpec(url.toUri())
        val key = cacheKeyFactory.buildCacheKey(dataSpec)
        if (FileUtils.checkFileExist(context, url) || url in DownloadUtils.queuedDownloadUrls(context)) {
            cache.removeResource(key)
            return
        }

        var fetchedBytes = 0L
        val counted = DataSource.Factory {
            upstream.createDataSource().apply {
                addTransferListener(object : TransferListener {
                    override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
                    override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
                    override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
                    override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
                        fetchedBytes += bytesTransferred
                    }
                })
            }
        }

        finalFile.parentFile?.mkdirs()
        val tempFile = File(finalFile.parentFile, "${finalFile.name}$TEMP_SUFFIX")
        DataSourceInputStream(wrap(counted).createDataSource(), dataSpec).use { input ->
            tempFile.outputStream().use { output -> input.copyTo(output) }
        }
        if (tempFile.length() <= 0L) {
            tempFile.delete()
            throw IOException("Cached copy of ${finalFile.name} is empty")
        }
        if (!tempFile.renameTo(finalFile)) {
            tempFile.copyTo(finalFile, overwrite = true)
            tempFile.delete()
        }
        resourcesRepository.markResourceOfflineByUrl(url)
        cache.removeResource(key)
        Log.d(TAG, "saveForOffline: saved ${finalFile.name} (${finalFile.length()}B): ${finalFile.length() - fetchedBytes}B reused from the stream, ${fetchedBytes}B fetched")
    }
    
    private val cacheKeyFactory = CacheKeyFactory { dataSpec ->
        dataSpec.key ?: withoutUserInfo(dataSpec.uri)
    }

    private fun withoutUserInfo(uri: Uri): String {
        val authority = uri.encodedAuthority ?: return uri.toString()
        return uri.buildUpon().encodedAuthority(authority.substringAfterLast('@')).build().toString()
    }

    companion object {
        private const val TAG = "ResourceStreamCache"
        private const val CACHE_DIR = "media_stream_cache"
        private const val TEMP_SUFFIX = ".stream.tmp"
        private const val MAX_CACHE_BYTES = 256L * 1024 * 1024
    }
}
