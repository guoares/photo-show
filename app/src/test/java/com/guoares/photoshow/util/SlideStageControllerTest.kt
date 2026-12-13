package com.guoares.photoshow.util

import com.guoares.photoshow.data.local.MediaItemEntity
import com.guoares.photoshow.domain.model.MediaType
import com.guoares.photoshow.domain.model.SlideFrame
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SlideStageControllerTest {

    private fun photo(
        id: String,
        exifLoaded: Boolean = false,
        locationText: String? = null,
        width: Int = 0,
        height: Int = 0,
        isFavorite: Boolean = false
    ): MediaItemEntity = MediaItemEntity(
        id = id,
        sourceId = "s1",
        remoteId = id,
        remotePath = "/photos/$id.jpg",
        folderPath = "/photos",
        name = "$id.jpg",
        mediaType = MediaType.PHOTO,
        width = width,
        height = height,
        locationText = locationText,
        isFavorite = isFavorite,
        exifLoaded = exifLoaded
    )

    @Test
    fun `initial frame mounts opaque with single layer and same stableKey metadata update keeps layerId unchanged`() {
        val initialA = SlideFrame.Single(photo("A"))
        val state1 = SlideStageController.syncTarget(SlideStageSnapshot(), initialA)
        assertEquals(1, state1.layers.size)
        assertTrue(state1.layers[0].startOpaque)
        val originalLayerId = state1.layers[0].layerId

        val enrichedA = SlideFrame.Single(
            photo(
                id = "A",
                exifLoaded = true,
                locationText = "杭州市 · 西湖区",
                width = 4032,
                height = 3024,
                isFavorite = true
            )
        )
        val state2 = SlideStageController.syncTarget(state1, enrichedA)
        assertEquals(1, state2.layers.size)
        assertEquals(originalLayerId, state2.layers[0].layerId)
        assertTrue(state2.layers[0].startOpaque)
        assertEquals(enrichedA, state2.layers[0].frame)
    }

    @Test
    fun `transition keeps outgoing base opaque and handles mid-fade metadata update without third layer`() {
        val frameA = SlideFrame.Single(photo("A", exifLoaded = true))
        val frameB = SlideFrame.Single(photo("B", exifLoaded = false))
        val s1 = SlideStageController.syncTarget(SlideStageSnapshot(), frameA)
        val s2 = SlideStageController.syncTarget(s1, frameB)

        assertEquals(2, s2.layers.size)
        assertEquals("A", s2.layers[0].stableKey)
        assertTrue(s2.layers[0].startOpaque)
        assertEquals("B", s2.layers[1].stableKey)
        assertFalse(s2.layers[1].startOpaque)
        val bLayerId = s2.layers[1].layerId

        val enrichedB = SlideFrame.Single(photo("B", exifLoaded = true, locationText = "成都市"))
        val s3 = SlideStageController.syncTarget(s2, enrichedB)
        assertEquals(2, s3.layers.size)
        assertEquals(bLayerId, s3.layers[1].layerId)
        assertEquals(enrichedB, s3.layers[1].frame)

        val s4 = SlideStageController.onLayerOpaque(s3, bLayerId)
        assertEquals(1, s4.layers.size)
        assertEquals(bLayerId, s4.layers[0].layerId)
        assertTrue(s4.layers[0].startOpaque)
        assertEquals("B", s4.layers[0].stableKey)
    }

    @Test
    fun `rapid skipping preserves opaque base layer, caps layer count, and assigns unique layerIds`() {
        val a = SlideFrame.Single(photo("A"))
        val b = SlideFrame.Single(photo("B"))
        val c = SlideFrame.Single(photo("C"))
        val d = SlideFrame.Single(photo("D"))

        var s = SlideStageController.syncTarget(SlideStageSnapshot(), a)
        s = SlideStageController.syncTarget(s, b)
        s = SlideStageController.syncTarget(s, c)
        assertEquals(3, s.layers.size)

        s = SlideStageController.syncTarget(s, d, maxLayers = 3)
        assertEquals(3, s.layers.size)
        assertEquals("A", s.layers[0].stableKey)
        assertTrue(s.layers[0].startOpaque)
        assertEquals("C", s.layers[1].stableKey)
        assertEquals("D", s.layers[2].stableKey)
        assertFalse(s.layers[2].startOpaque)

        val topId = s.layers.last().layerId
        val settled = SlideStageController.onLayerOpaque(s, topId)
        assertEquals(1, settled.layers.size)
        assertEquals("D", settled.layers[0].stableKey)
        assertEquals(topId, settled.layers[0].layerId)
        assertTrue(settled.layers[0].startOpaque)
    }

    @Test
    fun `back-swipe to A while A is still base creates distinct top layerId and settles cleanly`() {
        val a = SlideFrame.Single(photo("A"))
        val b = SlideFrame.Single(photo("B"))

        var s = SlideStageController.syncTarget(SlideStageSnapshot(), a)
        val baseLayerId = s.layers[0].layerId
        s = SlideStageController.syncTarget(s, b)
        s = SlideStageController.syncTarget(s, a)

        assertEquals(3, s.layers.size)
        assertEquals(3, s.layers.map { it.layerId }.distinct().size)
        val topLayerId = s.layers.last().layerId
        assertNotEquals(baseLayerId, topLayerId)
        assertEquals("A", s.layers.last().stableKey)

        val settled = SlideStageController.onLayerOpaque(s, topLayerId)
        assertEquals(1, settled.layers.size)
        assertEquals(topLayerId, settled.layers[0].layerId)
        assertTrue(settled.layers[0].startOpaque)
    }
}
