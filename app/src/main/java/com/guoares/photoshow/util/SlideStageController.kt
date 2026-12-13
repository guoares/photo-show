package com.guoares.photoshow.util

import com.guoares.photoshow.domain.model.SlideFrame

data class SlideStageLayer(
    val layerId: Long,
    val stableKey: String,
    val frame: SlideFrame,
    val startOpaque: Boolean
)

data class SlideStageSnapshot(
    val layers: List<SlideStageLayer> = emptyList(),
    val nextLayerId: Long = 1L
)

object SlideStageController {

    fun syncTarget(
        state: SlideStageSnapshot,
        targetFrame: SlideFrame,
        maxLayers: Int = 3
    ): SlideStageSnapshot {
        val cap = maxLayers.coerceAtLeast(2)
        if (state.layers.isEmpty()) {
            return SlideStageSnapshot(
                layers = listOf(
                    SlideStageLayer(
                        layerId = state.nextLayerId,
                        stableKey = targetFrame.stableKey,
                        frame = targetFrame,
                        startOpaque = true
                    )
                ),
                nextLayerId = state.nextLayerId + 1L
            )
        }

        if (state.layers.last().stableKey == targetFrame.stableKey) {
            val updated = state.layers.map { layer ->
                if (layer.stableKey == targetFrame.stableKey) layer.copy(frame = targetFrame) else layer
            }
            return if (updated == state.layers) state else state.copy(layers = updated)
        }

        val retained = state.layers.toMutableList()
        while (retained.size >= cap && retained.size >= 2) {
            retained.removeAt(1)
        }
        retained += SlideStageLayer(
            layerId = state.nextLayerId,
            stableKey = targetFrame.stableKey,
            frame = targetFrame,
            startOpaque = false
        )
        return SlideStageSnapshot(
            layers = retained,
            nextLayerId = state.nextLayerId + 1L
        )
    }

    fun onLayerOpaque(
        state: SlideStageSnapshot,
        opaqueLayerId: Long
    ): SlideStageSnapshot {
        val idx = state.layers.indexOfFirst { it.layerId == opaqueLayerId }
        if (idx < 0) return state
        if (idx == 0) {
            val base = state.layers[0]
            return if (base.startOpaque) {
                state
            } else {
                state.copy(layers = listOf(base.copy(startOpaque = true)) + state.layers.drop(1))
            }
        }
        val promoted = state.layers[idx].copy(startOpaque = true)
        val remaining = listOf(promoted) + state.layers.subList(idx + 1, state.layers.size)
        return state.copy(layers = remaining)
    }
}
