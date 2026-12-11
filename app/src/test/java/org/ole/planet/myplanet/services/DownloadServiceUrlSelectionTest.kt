package org.ole.planet.myplanet.services

import android.content.SharedPreferences
import io.mockk.every
import io.mockk.mockk
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pure-logic tests for [DownloadService.getNextUrl] / [DownloadService.getNextPriorityUrl].
 *
 * These exercise only companion-object selection logic against a mocked
 * [SharedPreferences]; they need no Android framework, so they run as plain
 * JUnit instead of under Robolectric (keeping them out of the per-class
 * SDK framework-load cost borne by [DownloadServiceTest]).
 */
class DownloadServiceUrlSelectionTest {

    private val mockPreferences: SharedPreferences = mockk(relaxed = true)

    @Test
    fun `test getNextUrl returns null when no urls`() {
        every { mockPreferences.getStringSet(DownloadService.PRIORITY_DOWNLOADS_KEY, emptySet()) } returns emptySet()
        val result = DownloadService.getNextUrl(mockPreferences, DownloadService.PRIORITY_DOWNLOADS_KEY, emptySet(), true)
        assertNull(result)
    }

    @Test
    // Since getNextUrl sorts the URLs, we expect 'http://example.com/file1' to be picked first deterministically.
    fun `test getNextUrl returns first valid url deterministically`() {
        val urlSet = setOf("http://example.com/file2", "http://example.com/file1")
        every { mockPreferences.getStringSet(DownloadService.PRIORITY_DOWNLOADS_KEY, emptySet()) } returns urlSet

        val result = DownloadService.getNextUrl(mockPreferences, DownloadService.PRIORITY_DOWNLOADS_KEY, emptySet(), true)
        assertNotNull(result)

        assertEquals("http://example.com/file1", result?.url)
        assertEquals(true, result?.isPriority)
    }

    @Test
    fun `test getNextUrl skips processed urls`() {
        val urlSet = setOf("http://example.com/file1", "http://example.com/file2")
        every { mockPreferences.getStringSet(DownloadService.PRIORITY_DOWNLOADS_KEY, emptySet()) } returns urlSet

        val processedUrls = setOf("http://example.com/file1")
        val result = DownloadService.getNextUrl(mockPreferences, DownloadService.PRIORITY_DOWNLOADS_KEY, processedUrls, true)

        assertNotNull(result)
        assertEquals("http://example.com/file2", result?.url)
    }

    @Test
    fun `test getNextUrl returns null if all urls are processed`() {
        val urlSet = setOf("http://example.com/file1", "http://example.com/file2")
        every { mockPreferences.getStringSet(DownloadService.PRIORITY_DOWNLOADS_KEY, emptySet()) } returns urlSet

        val processedUrls = setOf("http://example.com/file1", "http://example.com/file2")
        val result = DownloadService.getNextUrl(mockPreferences, DownloadService.PRIORITY_DOWNLOADS_KEY, processedUrls, true)

        assertNull(result)
    }

    @Test
    fun `test getNextUrl skips blank urls`() {
        val urlSet = setOf("   ", "http://example.com/file1")
        every { mockPreferences.getStringSet(DownloadService.PRIORITY_DOWNLOADS_KEY, emptySet()) } returns urlSet

        val result = DownloadService.getNextUrl(mockPreferences, DownloadService.PRIORITY_DOWNLOADS_KEY, emptySet(), true)
        assertNotNull(result)
        assertEquals("http://example.com/file1", result?.url)
    }

    @Test
    fun `test getNextUrl handles pending urls correctly`() {
        val urlSet = setOf("http://example.com/file2", "http://example.com/file1")
        every { mockPreferences.getStringSet(DownloadService.PENDING_DOWNLOADS_KEY, emptySet()) } returns urlSet

        val result = DownloadService.getNextUrl(mockPreferences, DownloadService.PENDING_DOWNLOADS_KEY, emptySet(), false)
        assertNotNull(result)

        assertEquals("http://example.com/file1", result?.url)
        assertEquals(false, result?.isPriority)
    }

    @Test
    fun `test getNextPriorityUrl returns null when queue is empty`() {
        val result = DownloadService.getNextPriorityUrl(emptyList())
        assertNull(result)
    }

    @Test
    fun `test getNextPriorityUrl returns single item`() {
        val queue = listOf(DownloadService.QueuedUrl("url1", true, 5))
        val result = DownloadService.getNextPriorityUrl(queue)
        assertNotNull(result)
        assertEquals("url1", result?.url)
        assertEquals(5, result?.priority)
    }

    @Test
    fun `test getNextPriorityUrl returns item with highest priority`() {
        val queue = listOf(
            DownloadService.QueuedUrl("url1", true, 5),
            DownloadService.QueuedUrl("url2", true, 10),
            DownloadService.QueuedUrl("url3", true, 3)
        )
        val result = DownloadService.getNextPriorityUrl(queue)
        assertNotNull(result)
        assertEquals("url2", result?.url)
        assertEquals(10, result?.priority)
    }

    @Test
    fun `test getNextPriorityUrl returns first item if multiple have same max priority`() {
        val queue = listOf(
            DownloadService.QueuedUrl("url1", true, 10),
            DownloadService.QueuedUrl("url2", true, 10),
            DownloadService.QueuedUrl("url3", true, 5)
        )
        val result = DownloadService.getNextPriorityUrl(queue)
        assertNotNull(result)
        assertEquals("url1", result?.url)
        assertEquals(10, result?.priority)
    }

    @Test
    fun `alternativeDownloadUrl routes a CouchDB-rooted path through the clone's db prefix`() {
        assertEquals(
            "https://u:p@clone.planet.gt:443/db/resources/abc/post.jpg",
            DownloadService.alternativeDownloadUrl("https://u:p@clone.planet.gt:443", "/resources/abc/post.jpg", "")
        )
    }

    @Test
    fun `alternativeDownloadUrl does not double the db prefix`() {
        assertEquals(
            "https://clone.planet.gt/db/resources/abc/post.jpg?rev=2",
            DownloadService.alternativeDownloadUrl("https://clone.planet.gt/", "/db/resources/abc/post.jpg", "?rev=2")
        )
        assertEquals(
            "https://clone.planet.gt/db/resources/abc/post.jpg",
            DownloadService.alternativeDownloadUrl("https://clone.planet.gt/db", "/resources/abc/post.jpg", "")
        )
    }

    @Test
    fun `isSyncOwned tells sync-queued urls from user-queued ones sharing the same queue`() {
        val syncUrl = "http://example.com/team/img_4519.jpg"
        val userUrl = "http://example.com/resources/math-game.html"
        every { mockPreferences.getStringSet(DownloadService.SYNC_DOWNLOADS_KEY, emptySet()) } returns setOf(syncUrl)

        assertTrue(DownloadService.isSyncOwned(mockPreferences, syncUrl))
        assertFalse(DownloadService.isSyncOwned(mockPreferences, userUrl))
    }

    @Test
    fun `isSyncOwned is false when nothing was queued by sync`() {
        every { mockPreferences.getStringSet(DownloadService.SYNC_DOWNLOADS_KEY, emptySet()) } returns null

        assertFalse(DownloadService.isSyncOwned(mockPreferences, "http://example.com/file1"))
    }
}
