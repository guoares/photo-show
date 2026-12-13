package com.guoares.photoshow.util

import com.guoares.photoshow.data.local.MediaItemEntity
import com.guoares.photoshow.domain.model.MediaType
import com.guoares.photoshow.domain.model.PortraitDisplayMode
import com.guoares.photoshow.domain.model.SlideFrame
import com.guoares.photoshow.domain.model.SlideshowOrder
import com.guoares.photoshow.domain.model.VideoPlaybackMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

class SlideshowQueuePlannerTest {

    private fun photo(
        id: String,
        w: Int,
        h: Int,
        takenAt: Long = 0L,
        modifiedAt: Long = 0L,
        excluded: Boolean = false
    ) = MediaItemEntity(
        id = id,
        sourceId = "s1",
        remoteId = id,
        remotePath = "/$id.jpg",
        folderPath = "/",
        name = "$id.jpg",
        mediaType = MediaType.PHOTO,
        width = w,
        height = h,
        takenAt = takenAt,
        modifiedAt = modifiedAt,
        isExcluded = excluded
    )

    private fun video(id: String, takenAt: Long = 0L) =
        MediaItemEntity(
            id = id,
            sourceId = "s1",
            remoteId = id,
            remotePath = "/$id.mp4",
            folderPath = "/",
            name = "$id.mp4",
            mediaType = MediaType.VIDEO,
            width = 1080,
            height = 1920,
            takenAt = takenAt
        )

    @Test
    fun `filters excluded items and pairs adjacent portrait photos in dual mode`() {
        val items = listOf(
            photo("p1", 1080, 1920, takenAt = 100), // portrait
            photo("p2", 1080, 1920, takenAt = 200), // portrait -> pairs with p1
            photo("excluded", 1080, 1920, takenAt = 250, excluded = true),
            photo("land", 1920, 1080, takenAt = 300), // landscape
            photo("p3", 1080, 1920, takenAt = 400), // portrait followed by video -> single
            video("v1", takenAt = 500),
            photo("p4", 1080, 1920, takenAt = 600) // trailing portrait -> single
        )

        val frames = SlideshowQueuePlanner.buildQueue(
            items = items,
            order = SlideshowOrder.DATE_ASC,
            portraitMode = PortraitDisplayMode.DUAL_SIDE_BY_SIDE
        )

        assertEquals(5, frames.size)
        assertTrue(frames[0] is SlideFrame.DualPortrait)
        assertEquals("p1", (frames[0] as SlideFrame.DualPortrait).left.id)
        assertEquals("p2", (frames[0] as SlideFrame.DualPortrait).right.id)

        assertTrue(frames[1] is SlideFrame.Single)
        assertEquals("land", (frames[1] as SlideFrame.Single).item.id)

        assertTrue(frames[2] is SlideFrame.Single)
        assertEquals("p3", (frames[2] as SlideFrame.Single).item.id)

        assertTrue(frames[3] is SlideFrame.Single)
        assertEquals("v1", (frames[3] as SlideFrame.Single).item.id)

        assertTrue(frames[4] is SlideFrame.Single)
        assertEquals("p4", (frames[4] as SlideFrame.Single).item.id)
    }

    @Test
    fun `shuffle preserves all visible items with deterministic seed`() {
        val items = (1..20).map { photo("item_$it", 1920, 1080) }
        val q1 = SlideshowQueuePlanner.buildQueue(items, SlideshowOrder.SHUFFLE, PortraitDisplayMode.BLUR_AMBIENT, randomSeed = 42L)
        val q2 = SlideshowQueuePlanner.buildQueue(items, SlideshowOrder.SHUFFLE, PortraitDisplayMode.BLUR_AMBIENT, randomSeed = 42L)
        assertEquals(20, q1.size)
        assertEquals(q1.map { it.stableKey }, q2.map { it.stableKey })
        assertEquals(items.map { it.id }.toSet(), q1.map { (it as SlideFrame.Single).item.id }.toSet())
    }

    @Test
    fun `filters by shooting start and end dates and skips videos when SKIP_VIDEOS selected`() {
        val zone = ZoneId.systemDefault()
        val jan01 = LocalDate.of(2025, 1, 1).atStartOfDay(zone).plusHours(10).toInstant().toEpochMilli()
        val mar15 = LocalDate.of(2025, 3, 15).atStartOfDay(zone).plusHours(12).toInstant().toEpochMilli()
        val jun20 = LocalDate.of(2025, 6, 20).atStartOfDay(zone).plusHours(15).toInstant().toEpochMilli()

        val items = listOf(
            photo("before", 1920, 1080, takenAt = jan01),
            photo("inside_taken", 1920, 1080, takenAt = mar15),
            photo("inside_modified_fallback", 1920, 1080, takenAt = 0L, modifiedAt = mar15 + 1000L),
            video("vid_inside", takenAt = mar15 + 2000L),
            photo("after", 1920, 1080, takenAt = jun20)
        )

        val dateFilteredAll = SlideshowQueuePlanner.buildQueue(
            items = items,
            order = SlideshowOrder.DATE_ASC,
            portraitMode = PortraitDisplayMode.FIT_CENTER,
            filterStartDate = "2025-03-01",
            filterEndDate = "2025-04-01",
            videoPlaybackMode = VideoPlaybackMode.TRANSCODE_FIRST
        )
        assertEquals(
            listOf("inside_taken", "inside_modified_fallback", "vid_inside"),
            dateFilteredAll.map { (it as SlideFrame.Single).item.id }
        )

        val skipVideos = SlideshowQueuePlanner.buildQueue(
            items = items,
            order = SlideshowOrder.DATE_ASC,
            portraitMode = PortraitDisplayMode.FIT_CENTER,
            filterStartDate = "2025-03-01",
            videoPlaybackMode = VideoPlaybackMode.SKIP_VIDEOS
        )
        assertEquals(
            listOf("inside_taken", "inside_modified_fallback", "after"),
            skipVideos.map { (it as SlideFrame.Single).item.id }
        )
    }
}
