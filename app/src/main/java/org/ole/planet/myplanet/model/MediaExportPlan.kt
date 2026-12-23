package org.ole.planet.myplanet.model

data class MediaExportPlan(
    val isVideo: Boolean,
    val startMs: Long,
    val endMs: Long,
    val isTrimmedAtEnd: Boolean,
    val shortSide: Int?,
    val videoBitrate: Int,
    val audioBitrate: Int,
    val toneMapHdr: Boolean,
    val keepsOriginal: Boolean,
    val estimatedBytes: Long
)
