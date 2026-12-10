package org.ole.planet.myplanet.services

import android.app.Application
import android.content.Context
import androidx.core.net.toUri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceInputStream
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.SimpleCache
import androidx.test.core.app.ApplicationProvider
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.ole.planet.myplanet.repository.ResourcesRepository
import org.ole.planet.myplanet.utils.FileUtils
import org.ole.planet.myplanet.utils.TestDispatcherProvider
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class, UnstableApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ResourceStreamCacheTest {

    private val url = "http://host/db/resources/abc123/clip.mp4"
    private val content = ByteArray(64 * 1024) { (it % 251).toByte() }

    private lateinit var context: Context
    private lateinit var resourcesRepository: ResourcesRepository
    private lateinit var streamCache: ResourceStreamCache
    private var upstreamBytes = 0L

    private val upstream = DataSource.Factory {
        ByteArrayDataSource(content).apply {
            addTransferListener(object : TransferListener {
                override fun onTransferInitializing(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
                override fun onTransferStart(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
                override fun onTransferEnd(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean) {}
                override fun onBytesTransferred(source: DataSource, dataSpec: DataSpec, isNetwork: Boolean, bytesTransferred: Int) {
                    upstreamBytes += bytesTransferred
                }
            })
        }
    }

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        resourcesRepository = mockk(relaxed = true)
        val dispatcher = UnconfinedTestDispatcher()
        streamCache = ResourceStreamCache(context, resourcesRepository, TestDispatcherProvider(dispatcher), TestScope(dispatcher))
        FileUtils.getSDPathFromUrl(context, url).delete()
    }

    @After
    fun tearDown() {
        (streamCache.cache as SimpleCache).release()
        FileUtils.getSDPathFromUrl(context, url).delete()
    }

    private fun streamThroughPlayer(length: Int) {
        val dataSpec = DataSpec.Builder().setUri(url.toUri()).setPosition(0).setLength(length.toLong()).build()
        DataSourceInputStream(streamCache.wrap(upstream).createDataSource(), dataSpec).use { it.readBytes() }
    }

    @Test
    fun `fully streamed file is saved without fetching it again`() {
        streamThroughPlayer(content.size)
        upstreamBytes = 0L

        streamCache.saveForOffline(url, upstream)

        assertEquals(0L, upstreamBytes)
        assertArrayEquals(content, FileUtils.getSDPathFromUrl(context, url).readBytes())
        coVerify(exactly = 1) { resourcesRepository.markResourceOfflineByUrl(url) }
        assertEquals(0L, streamCache.cache.getCachedBytes(url, 0, content.size.toLong()))
    }

    @Test
    fun `partly streamed file fetches only the part never streamed`() {
        val streamed = content.size / 4
        streamThroughPlayer(streamed)
        upstreamBytes = 0L

        streamCache.saveForOffline(url, upstream)

        assertEquals((content.size - streamed).toLong(), upstreamBytes)
        assertArrayEquals(content, FileUtils.getSDPathFromUrl(context, url).readBytes())
    }

    @Test
    fun `range still locked by the closing player is read from the network instead of failing`() {
        val streamed = content.size / 4
        streamThroughPlayer(streamed)
        val playerLock = streamCache.cache.startReadWriteNonBlocking(url, streamed.toLong(), C.LENGTH_UNSET.toLong())
        upstreamBytes = 0L

        streamCache.saveForOffline(url, upstream)
        playerLock?.let { streamCache.cache.releaseHoleSpan(it) }

        assertArrayEquals(content, FileUtils.getSDPathFromUrl(context, url).readBytes())
        assertEquals((content.size - streamed).toLong(), upstreamBytes)
        coVerify(exactly = 1) { resourcesRepository.markResourceOfflineByUrl(url) }
    }

    @Test
    fun `cache keys never carry the server credentials`() {
        val withCredentials = "http://satellite:secretpin@host/db/resources/abc123/clip.mp4"
        val dataSpec = DataSpec.Builder().setUri(withCredentials.toUri()).setPosition(0).setLength(1024).build()
        DataSourceInputStream(streamCache.wrap(upstream).createDataSource(), dataSpec).use { it.readBytes() }

        assertEquals(setOf(url), streamCache.cache.keys)
    }

    @Test
    fun `file already saved is neither fetched nor marked again`() {
        FileUtils.getSDPathFromUrl(context, url).apply {
            parentFile?.mkdirs()
            writeBytes(content)
        }
        streamThroughPlayer(content.size / 2)
        upstreamBytes = 0L

        streamCache.saveForOffline(url, upstream)

        assertEquals(0L, upstreamBytes)
        coVerify(exactly = 0) { resourcesRepository.markResourceOfflineByUrl(any()) }
        assertEquals(0L, streamCache.cache.getCachedBytes(url, 0, content.size.toLong()))
    }
}
