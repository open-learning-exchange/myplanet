package org.ole.planet.myplanet.model

data class MediaSourceInfo(
    val isVideo: Boolean,
    val durationMs: Long,
    val sizeBytes: Long,
    val bitrate: Int,
    val shortSide: Int = 0,
    val longSide: Int = 0,
    val frameRate: Int = 0,
    val hasAudio: Boolean = true,
    val audioBitrate: Int = 0,
    val isHdr: Boolean = false
)
