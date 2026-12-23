package org.ole.planet.myplanet.services.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.ole.planet.myplanet.model.MediaSourceInfo

class MediaEditPlannerTest {
    private fun audio(bitrate: Int, durationMs: Long = 60_000) =
        MediaSourceInfo(isVideo = false, durationMs = durationMs, sizeBytes = bitrate * durationMs / 8_000, bitrate = bitrate)

    private fun video(shortSide: Int, longSide: Int, bitrate: Int, durationMs: Long = 60_000) = MediaSourceInfo(
        isVideo = true, durationMs = durationMs, sizeBytes = (bitrate + 128_000L) * durationMs / 8_000, bitrate = bitrate,
        shortSide = shortSide, longSide = longSide, frameRate = 30, audioBitrate = 128_000
    )

    @Test
    fun `audio offers no preset above the source`() {
        assertEquals(listOf(96, 128, 192, 320), MediaEditPlanner.qualities(audio(1_411_000)))
        assertEquals(listOf(96, 128), MediaEditPlanner.qualities(audio(160_000)))
        assertEquals(listOf(96, 128), MediaEditPlanner.qualities(audio(127_400)))
        assertEquals(listOf(64), MediaEditPlanner.qualities(audio(64_000)))
    }

    @Test
    fun `video offers no preset above the source and measures portrait clips by their short side`() {
        assertEquals(listOf(480, 576, 720, 1080), MediaEditPlanner.qualities(video(1080, 1920, 17_000_000)))
        assertEquals(listOf(480, 576, 720), MediaEditPlanner.qualities(video(720, 1280, 8_000_000)))
        assertEquals(listOf(360), MediaEditPlanner.qualities(video(360, 640, 800_000)))
    }

    @Test
    fun `full hd defaults to 720p and smaller sources to their best preset`() {
        assertEquals(720, MediaEditPlanner.defaultQuality(video(1080, 1920, 17_000_000)))
        assertEquals(576, MediaEditPlanner.defaultQuality(video(576, 1024, 3_000_000)))
        assertEquals(192, MediaEditPlanner.defaultQuality(audio(192_000)))
    }

    @Test
    fun `an untouched clip at its own quality keeps the original file and size`() {
        val info = audio(128_000)
        val plan = MediaEditPlanner.plan(info, 128, 0, info.durationMs)

        assertTrue(plan.keepsOriginal)
        assertEquals(info.sizeBytes, plan.estimatedBytes)
    }

    @Test
    fun `the estimate covers only the kept part`() {
        val plan = MediaEditPlanner.plan(audio(128_000), 128, 10_000, 40_000)

        assertFalse(plan.keepsOriginal)
        assertTrue(plan.isTrimmedAtEnd)
        assertEquals(498_000L, plan.estimatedBytes)
    }

    @Test
    fun `encoded bitrate never exceeds the source`() {
        val plan = MediaEditPlanner.plan(audio(127_400), 128, 2_000, 60_000)

        assertEquals(127_400, plan.audioBitrate)
        assertFalse(plan.isTrimmedAtEnd)
        val clip = video(720, 1280, 900_000)
        assertTrue(MediaEditPlanner.plan(clip, 720, 2_000, 60_000).videoBitrate <= 900_000)
    }

    @Test
    fun `lower video quality scales down and shrinks the estimate`() {
        val info = video(1080, 1920, 17_000_000)
        val sizes = MediaEditPlanner.qualities(info).map { MediaEditPlanner.plan(info, it, 0, info.durationMs).estimatedBytes }

        assertEquals(sizes.sorted(), sizes)
        assertTrue(sizes.last() < info.sizeBytes)
        assertEquals(480, MediaEditPlanner.plan(info, 480, 0, info.durationMs).shortSide)
        assertNull(MediaEditPlanner.plan(info, 1080, 0, info.durationMs).shortSide)
    }

    @Test
    fun `timeline rounds up to whole two second steps`() {
        assertEquals(2_000L, MediaEditPlanner.timelineMs(900))
        assertEquals(8_000L, MediaEditPlanner.timelineMs(8_000))
        assertEquals(10_000L, MediaEditPlanner.timelineMs(8_001))
        assertFalse(MediaEditPlanner.canTrim(2_000))
        assertTrue(MediaEditPlanner.canTrim(3_000))
    }
}
