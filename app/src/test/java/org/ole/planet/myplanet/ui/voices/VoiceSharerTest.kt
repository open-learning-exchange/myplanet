package org.ole.planet.myplanet.ui.voices

import android.app.Activity
import android.app.Application
import android.content.Intent
import android.net.Uri
import androidx.core.content.FileProvider
import androidx.core.content.IntentCompat
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkAll
import java.io.File
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.ole.planet.myplanet.model.DownloadResult
import org.ole.planet.myplanet.model.News
import org.ole.planet.myplanet.repository.DownloadRepository
import org.ole.planet.myplanet.services.SharedPrefManager
import org.ole.planet.myplanet.ui.onboarding.OnboardingActivity
import org.ole.planet.myplanet.utils.FileUtils
import org.ole.planet.myplanet.utils.TestDispatcherProvider
import org.ole.planet.myplanet.utils.TestTimeProvider
import org.ole.planet.myplanet.utils.UrlUtils
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class VoiceSharerTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private val downloadRepository = mockk<DownloadRepository>()
    private val spm = mockk<SharedPrefManager>(relaxed = true)
    private val timeProvider = TestTimeProvider(System.currentTimeMillis())
    private val sharer = VoiceSharer(downloadRepository, spm, TestDispatcherProvider(dispatcher), timeProvider)
    private lateinit var context: Activity

    @Before
    fun setUp() {
        context = Robolectric.buildActivity(Activity::class.java).setup().get()
        every { spm.getCommunityName() } returns "learning"
        every { spm.getCouchdbUrl() } returns "https://satellite:1234@planet.learning.ole.org:443"
        clearFileProviderCache()
        mockkObject(UrlUtils)
        every { UrlUtils.getUrl() } returns "https://satellite:1234@planet.learning.ole.org:443/db"
        every { UrlUtils.header } returns "Basic abc"
        mockkObject(FileUtils)
        every { FileUtils.getExternalFilesDir(any()) } returns File(context.filesDir, "external")
    }

    @After
    fun tearDown() {
        unmockkAll()
        File(context.cacheDir, "shared_images").deleteRecursively()
        context.filesDir.deleteRecursively()
    }

    // FileProvider remembers its folders statically, but Robolectric gives every test new ones.
    private fun clearFileProviderCache() {
        val cache = FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
        (cache.get(null) as MutableMap<*, *>).clear()
    }

    private fun voice(vararg images: Pair<String, String>) = News().apply {
        id = "local"
        _id = "remote"
        message = "**Hello**"
        this.images = images.joinToString(",", "[", "]") { (id, name) -> """{"resourceId":"$id","filename":"$name"}""" }
    }

    private suspend fun shareAndCapture(news: News): Intent {
        sharer.share(context, news, "Ada")
        val chooser = shadowOf(context).nextStartedActivity
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        return IntentCompat.getParcelableExtra(chooser, Intent.EXTRA_INTENT, Intent::class.java)!!
    }

    private fun stubDownload(vararg bytes: Byte) {
        coEvery { downloadRepository.downloadFileResponse(any(), any(), any(), any(), any()) } answers {
            DownloadResult.Success(bytes.toResponseBody(), 200)
        }
    }

    @Test
    fun `text voice is shared with its link and without server credentials`() = runTest(dispatcher) {
        val intent = shareAndCapture(voice())

        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals("text/plain", intent.type)
        val text = intent.getStringExtra(Intent.EXTRA_TEXT)!!
        val html = intent.getStringExtra(Intent.EXTRA_HTML_TEXT)!!
        assertTrue(text.startsWith("Voice - Planet - learning\n\nAda\n\nHello\n\n"))
        assertTrue(text.endsWith("https://planet.learning.ole.org/voices/remote"))
        assertTrue(html.contains("<strong>Hello</strong>"))
        assertFalse((text + html).contains("1234"))
    }

    @Test
    fun `voice that was never uploaded has no link`() = runTest(dispatcher) {
        val intent = shareAndCapture(voice().apply { _id = null })

        assertFalse(intent.getStringExtra(Intent.EXTRA_TEXT)!!.contains("/voices/"))
    }

    @Test
    fun `missing image is downloaded with the login and attached`() = runTest(dispatcher) {
        stubDownload(1, 2, 3)

        val intent = shareAndCapture(voice("res" to "my photo.jpg"))

        coVerify {
            downloadRepository.downloadFileResponse(match { it.endsWith("/db/resources/res/my%20photo.jpg") }, "Basic abc", any(), any(), false)
        }
        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals("image/*", intent.type)
        assertTrue(intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        val stream = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)!!
        assertEquals("content", stream.scheme)
        assertArrayEquals(byteArrayOf(1, 2, 3), context.contentResolver.openInputStream(stream)!!.use { it.readBytes() })
    }

    @Test
    fun `images already on the device are attached offline and in order`() = runTest(dispatcher) {
        listOf("a", "b").forEach {
            File(context.filesDir, "external/ole/$it/$it.jpg").apply { parentFile!!.mkdirs() }.writeText(it)
        }

        val intent = shareAndCapture(voice("a" to "a.jpg", "b" to "b.jpg"))

        assertEquals(Intent.ACTION_SEND_MULTIPLE, intent.action)
        val streams = IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java)!!
        assertEquals(listOf("a.jpg", "b.jpg"), streams.map { it.lastPathSegment })
        assertEquals(2, intent.clipData!!.itemCount)
        coVerify(exactly = 0) { downloadRepository.downloadFileResponse(any(), any(), any(), any(), any()) }
    }

    @Test
    fun `image listed as attachment and inline is attached once`() = runTest(dispatcher) {
        stubDownload(1)

        val intent = shareAndCapture(voice("res" to "p.jpg").apply { message = "Hi\n![](resources/res/p.jpg)" })

        assertEquals(Intent.ACTION_SEND, intent.action)
        assertEquals(1, intent.clipData!!.itemCount)
    }

    @Test
    fun `text is still shared when the image cannot be downloaded`() = runTest(dispatcher) {
        coEvery { downloadRepository.downloadFileResponse(any(), any(), any(), any(), any()) } returns DownloadResult.Error("offline")

        val intent = shareAndCapture(voice("res" to "p.jpg"))

        assertEquals("text/plain", intent.type)
        assertFalse(intent.hasExtra(Intent.EXTRA_STREAM))
    }

    @Test
    fun `image names pointing outside the resource folder are ignored`() = runTest(dispatcher) {
        File(context.filesDir, "external/secret.xml").apply { parentFile!!.mkdirs() }.writeText("secret")

        val intent = shareAndCapture(voice(".." to "secret.xml", "res" to "../../secret.xml"))

        assertEquals("text/plain", intent.type)
        assertFalse(intent.hasExtra(Intent.EXTRA_STREAM))
    }

    @Test
    fun `only old shared copies are cleaned up`() = runTest(dispatcher) {
        val root = File(context.cacheDir, "shared_images")
        val old = File(root, "old").apply { mkdirs(); setLastModified(timeProvider.now() - 48 * 3_600_000L) }
        val recent = File(root, "recent").apply { mkdirs() }
        stubDownload(1)

        shareAndCapture(voice("res" to "p.jpg"))

        assertFalse(old.exists())
        assertTrue(recent.exists())
    }

    @Test
    fun `shared link is one the app can open`() {
        val link = UrlUtils.getVoiceUrl(spm, "remote")!!
        val view = Intent(Intent.ACTION_VIEW, Uri.parse(link)).addCategory(Intent.CATEGORY_BROWSABLE)

        val handlers = context.packageManager.queryIntentActivities(view, 0).map { it.activityInfo.name }

        assertEquals(listOf(OnboardingActivity::class.java.name), handlers)
    }
}
