package org.ole.planet.myplanet.services.media

import kotlin.math.sqrt

class WaveformAccumulator(private val barCount: Int, private val timelineUs: Long) {
    private val energy = DoubleArray(barCount)
    private val counts = LongArray(barCount)

    fun add(samples: ShortArray, size: Int, startUs: Long, channels: Int, sampleRate: Int) {
        val usPerSample = 1_000_000.0 / (sampleRate.toDouble() * channels)
        for (i in 0 until size) {
            val bar = ((startUs + i * usPerSample) * barCount / timelineUs).toInt()
            if (bar !in 0 until barCount) continue
            val value = samples[i] / FULL_SCALE
            energy[bar] += value * value
            counts[bar]++
        }
    }

    fun bars(): List<Float> {
        val loudness = DoubleArray(barCount) { if (counts[it] == 0L) NO_SOUND_YET.toDouble() else sqrt(energy[it] / counts[it]) }
        val loudest = loudness.max().coerceAtLeast(QUIETEST_PEAK)
        return loudness.map { if (it < 0) NO_SOUND_YET else (it / loudest).toFloat() }
    }

    companion object {
        const val NO_SOUND_YET = -1f
        private const val FULL_SCALE = 32768.0
        private const val QUIETEST_PEAK = 0.005
    }
}
