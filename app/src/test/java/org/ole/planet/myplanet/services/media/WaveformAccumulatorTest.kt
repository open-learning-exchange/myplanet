package org.ole.planet.myplanet.services.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WaveformAccumulatorTest {
    private fun second(level: Short) = ShortArray(1_000) { if (it % 2 == 0) level else (-level).toShort() }

    @Test
    fun `silence at both ends stays flat around the loud middle`() {
        val waveform = WaveformAccumulator(barCount = 4, timelineUs = 4_000_000)
        listOf<Short>(0, 16_000, 8_000, 0).forEachIndexed { index, level ->
            waveform.add(second(level), 1_000, index * 1_000_000L, channels = 1, sampleRate = 1_000)
        }

        val bars = waveform.bars()

        assertEquals(0f, bars[0], 0.001f)
        assertEquals(1f, bars[1], 0.001f)
        assertEquals(0.5f, bars[2], 0.001f)
        assertEquals(0f, bars[3], 0.001f)
    }

    @Test
    fun `one stereo buffer spreads over the bars it covers`() {
        val waveform = WaveformAccumulator(barCount = 2, timelineUs = 1_000_000)
        val samples = ShortArray(2_000) { if (it < 1_000) 0 else 10_000 }

        waveform.add(samples, samples.size, 0, channels = 2, sampleRate = 1_000)

        assertEquals(listOf(0f, 1f), waveform.bars())
    }

    @Test
    fun `parts that are not decoded yet are told apart from silence`() {
        val waveform = WaveformAccumulator(barCount = 2, timelineUs = 2_000_000)
        waveform.add(second(0), 1_000, 0, channels = 1, sampleRate = 1_000)

        assertEquals(listOf(0f, WaveformAccumulator.NO_SOUND_YET), waveform.bars())
    }

    @Test
    fun `faint noise is not blown up to full height`() {
        val waveform = WaveformAccumulator(barCount = 1, timelineUs = 1_000_000)
        waveform.add(second(10), 1_000, 0, channels = 1, sampleRate = 1_000)

        assertTrue(waveform.bars().single() < 0.1f)
    }
}
