package com.guoares.photoshow.util

import com.guoares.photoshow.data.local.MediaItemEntity
import com.guoares.photoshow.domain.model.MediaType
import com.guoares.photoshow.domain.model.PortraitDisplayMode
import com.guoares.photoshow.domain.model.SlideFrame
import com.guoares.photoshow.domain.model.SlideshowOrder
import com.guoares.photoshow.domain.model.VideoPlaybackMode
import kotlin.random.Random

object SlideshowQueuePlanner {

    fun buildQueue(
        items: List<MediaItemEntity>,
        order: SlideshowOrder,
        portraitMode: PortraitDisplayMode,
        randomSeed: Long = System.currentTimeMillis(),
        filterStartDate: String = "",
        filterEndDate: String = "",
        videoPlaybackMode: VideoPlaybackMode = VideoPlaybackMode.TRANSCODE_FIRST
    ): List<SlideFrame> {
        val (startMs, endMs) = MediaDateFilterUtil.normalizeRangeMs(filterStartDate, filterEndDate)
        val visible = items.filter { item ->
            if (item.isExcluded) return@filter false
            if (videoPlaybackMode == VideoPlaybackMode.SKIP_VIDEOS && item.mediaType == MediaType.VIDEO) {
                return@filter false
            }
            MediaDateFilterUtil.matchesDateRange(effectiveTime(item), startMs, endMs)
        }
        if (visible.isEmpty()) return emptyList()

        val ordered = when (order) {
            SlideshowOrder.SHUFFLE -> visible.shuffled(Random(randomSeed))
            SlideshowOrder.DATE_DESC -> visible.sortedWith(
                compareByDescending<MediaItemEntity> { effectiveTime(it) }.thenBy { it.name.lowercase() }
            )
            SlideshowOrder.DATE_ASC -> visible.sortedWith(
                compareBy<MediaItemEntity> { effectiveTime(it) }.thenBy { it.name.lowercase() }
            )
            SlideshowOrder.NAME_ASC -> visible.sortedBy { it.name.lowercase() }
        }

        if (portraitMode != PortraitDisplayMode.DUAL_SIDE_BY_SIDE) {
            return ordered.map { SlideFrame.Single(it) }
        }

        val frames = mutableListOf<SlideFrame>()
        var i = 0
        while (i < ordered.size) {
            val current = ordered[i]
            val next = ordered.getOrNull(i + 1)
            if (isPortraitPhoto(current) && next != null && isPortraitPhoto(next)) {
                frames += SlideFrame.DualPortrait(current, next)
                i += 2
            } else {
                frames += SlideFrame.Single(current)
                i += 1
            }
        }
        return frames
    }

    fun isPortraitPhoto(item: MediaItemEntity): Boolean {
        return item.mediaType == MediaType.PHOTO && item.width > 0 && item.height > item.width
    }

    private fun effectiveTime(item: MediaItemEntity): Long {
        return if (item.takenAt > 0L) item.takenAt else item.modifiedAt
    }
}
