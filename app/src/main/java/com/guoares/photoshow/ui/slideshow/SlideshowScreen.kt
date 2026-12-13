package com.guoares.photoshow.ui.slideshow

import android.content.Context
import android.os.Build
import android.view.LayoutInflater
import androidx.annotation.OptIn
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.CloudQueue
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.FavoriteBorder
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PhotoLibrary
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material.icons.filled.WbSunny
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.ui.PlayerView
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.request.ImageRequest
import coil.size.Precision
import coil.size.Scale
import com.guoares.photoshow.PhotoShowApp
import com.guoares.photoshow.R
import com.guoares.photoshow.data.local.MediaItemEntity
import com.guoares.photoshow.domain.model.ClockPosition
import com.guoares.photoshow.domain.model.MediaType
import com.guoares.photoshow.domain.model.NightSleepMode
import com.guoares.photoshow.domain.model.PhotoQualityMode
import com.guoares.photoshow.domain.model.PortraitDisplayMode
import com.guoares.photoshow.domain.model.SlideFrame
import com.guoares.photoshow.domain.model.SlideshowSettings
import com.guoares.photoshow.domain.model.VideoPlaybackMode
import com.guoares.photoshow.media.ConnectorMedia3DataSource
import com.guoares.photoshow.media.MediaImageRequest
import com.guoares.photoshow.media.StackBlurTransformation
import com.guoares.photoshow.util.SlideStageController
import com.guoares.photoshow.util.SlideStageSnapshot
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlin.math.roundToInt

@Composable
fun SlideshowScreen(
    uiState: SlideshowUiState,
    imageLoader: ImageLoader,
    isDreamMode: Boolean = false,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    onTogglePause: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleFavorite: () -> Unit,
    onExcludeCurrent: () -> Unit,
    onReshuffle: () -> Unit,
    onSyncNow: () -> Unit,
    onImageDimensions: (MediaItemEntity, Int, Int) -> Unit,
    onVideoEnded: () -> Unit,
    onVideoError: (String) -> Unit,
    onClearToast: () -> Unit,
    onWakeOverlayTap: () -> Unit,
    onNavigateSources: () -> Unit,
    onNavigateBrowser: () -> Unit,
    onNavigateSettings: () -> Unit,
    onClearDateFilter: () -> Unit = {},
    onExitDream: () -> Unit = {}
) {
    val context = LocalContext.current
    val config = LocalConfiguration.current
    val localDensity = LocalDensity.current
    val maxPxW = with(localDensity) { config.screenWidthDp.dp.roundToPx().coerceIn(800, 1920) }
    val maxPxH = with(localDensity) { config.screenHeightDp.dp.roundToPx().coerceIn(600, 1440) }
    var hudVisible by remember { mutableStateOf(false) }

    // Preload next slide (main image + blur backdrop) with exact rendering request parameters
    LaunchedEffect(
        uiState.nextFrame?.stableKey,
        uiState.settings.photoQualityMode,
        uiState.settings.videoPlaybackMode,
        uiState.settings.portraitMode,
        maxPxW,
        maxPxH
    ) {
        val next = uiState.nextFrame ?: return@LaunchedEffect
        val posterOnly = uiState.settings.videoPlaybackMode == VideoPlaybackMode.POSTER_ONLY
        val useBlurBackdrop = uiState.settings.portraitMode == PortraitDisplayMode.BLUR_AMBIENT ||
            uiState.settings.portraitMode == PortraitDisplayMode.DUAL_SIDE_BY_SIDE
        when (next) {
            is SlideFrame.Single -> {
                val isPhoto = next.item.mediaType == MediaType.PHOTO
                if (isPhoto || posterOnly) {
                    imageLoader.enqueue(
                        buildSingleMainImageRequest(
                            context = context,
                            item = next.item,
                            maxPxW = maxPxW,
                            maxPxH = maxPxH,
                            portraitMode = uiState.settings.portraitMode,
                            photoQuality = uiState.settings.photoQualityMode,
                            forceThumbnail = !isPhoto
                        )
                    )
                    if (useBlurBackdrop) {
                        imageLoader.enqueue(
                            buildBlurBackdropImageRequest(
                                context = context,
                                item = next.item,
                                radius = 14,
                                darkOverlayAlpha = 0x52
                            )
                        )
                    }
                }
            }
            is SlideFrame.DualPortrait -> {
                imageLoader.enqueue(
                    buildBlurBackdropImageRequest(
                        context = context,
                        item = next.left,
                        radius = 16,
                        darkOverlayAlpha = 0x58
                    )
                )
                imageLoader.enqueue(
                    buildDualPortraitCardImageRequest(
                        context = context,
                        item = next.left,
                        photoQuality = uiState.settings.photoQualityMode
                    )
                )
                imageLoader.enqueue(
                    buildDualPortraitCardImageRequest(
                        context = context,
                        item = next.right,
                        photoQuality = uiState.settings.photoQualityMode
                    )
                )
            }
        }
    }

    // Auto-hide HUD after 4.5s
    LaunchedEffect(hudVisible, uiState.currentIndex, uiState.isPausedByUser) {
        if (hudVisible) {
            delay(4500L)
            hudVisible = false
        }
    }

    // Auto-clear toast
    LaunchedEffect(uiState.toastMessage) {
        if (uiState.toastMessage != null) {
            delay(2600L)
            onClearToast()
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .pointerInput(uiState.frames.size, isDreamMode) {
                var totalDrag = 0f
                detectHorizontalDragGestures(
                    onDragStart = { totalDrag = 0f },
                    onHorizontalDrag = { _, dragAmount -> totalDrag += dragAmount },
                    onDragEnd = {
                        if (totalDrag > 75f) onPrev()
                        else if (totalDrag < -75f) onNext()
                    }
                )
            }
            .pointerInput(isDreamMode, uiState.isSleepTime) {
                detectTapGestures(
                    onTap = {
                        if (uiState.isSleepTime) {
                            onWakeOverlayTap()
                        } else if (isDreamMode) {
                            onExitDream()
                        } else {
                            hudVisible = !hudVisible
                        }
                    }
                )
            }
    ) {
        val currentFrame = uiState.currentFrame
        if (currentFrame == null) {
            val hasDateFilter = uiState.settings.filterStartDate.isNotBlank() ||
                uiState.settings.filterEndDate.isNotBlank()
            EmptyGalleryView(
                isSyncing = uiState.isSyncing,
                activeSourceName = uiState.activeSourceName,
                totalItemsBeforeFilter = uiState.totalItemsBeforeFilter,
                hasDateFilter = hasDateFilter,
                onClearDateFilter = onClearDateFilter,
                onNavigateSources = onNavigateSources,
                onNavigateBrowser = onNavigateBrowser,
                onSyncNow = onSyncNow
            )
        } else {
            val isCurrentVideo = currentFrame is SlideFrame.Single && currentFrame.item.mediaType == MediaType.VIDEO
            val playVideoStream = isCurrentVideo && uiState.settings.videoPlaybackMode != VideoPlaybackMode.POSTER_ONLY
            if (playVideoStream) {
                val videoItem = (currentFrame as SlideFrame.Single).item
                VideoSlideView(
                    item = videoItem,
                    muted = uiState.settings.videoMuted,
                    paused = !uiState.isPlayingActive,
                    onEnded = onVideoEnded,
                    onError = { onVideoError(videoItem.name) }
                )
            } else {
                SlideDissolveStage(
                    currentFrame = currentFrame,
                    settings = uiState.settings,
                    maxPxW = maxPxW,
                    maxPxH = maxPxH,
                    animateKenBurns = uiState.isPlayingActive && uiState.settings.kenBurnsEnabled,
                    imageLoader = imageLoader,
                    onDimensions = onImageDimensions
                )
            }

            // Clock + Lunar + Weather overlay
            if (uiState.settings.clockPosition != ClockPosition.HIDDEN) {
                ClockAndWeatherOverlay(
                    uiState = uiState,
                    modifier = Modifier
                        .align(
                            when (uiState.settings.clockPosition) {
                                ClockPosition.TOP_RIGHT -> Alignment.TopEnd
                                ClockPosition.BOTTOM_RIGHT -> Alignment.BottomEnd
                                ClockPosition.TOP_LEFT -> Alignment.TopStart
                                ClockPosition.HIDDEN -> Alignment.TopEnd
                            }
                        )
                        .padding(28.dp)
                        .offset {
                            IntOffset(
                                (uiState.burnInOffsetX * density).roundToInt(),
                                (uiState.burnInOffsetY * density).roundToInt()
                            )
                        }
                )
            }

            // Bottom-left EXIF date & location badge
            if (uiState.settings.showExifInfo) {
                ExifInfoOverlay(
                    frame = currentFrame,
                    posterOnly = uiState.settings.videoPlaybackMode == VideoPlaybackMode.POSTER_ONLY,
                    modifier = Modifier
                        .align(Alignment.BottomStart)
                        .padding(28.dp)
                        .offset {
                            IntOffset(
                                (uiState.burnInOffsetX * density).roundToInt(),
                                (uiState.burnInOffsetY * density).roundToInt()
                            )
                        }
                )
            }
        }

        // Paused indicator badge
        if (uiState.isPausedByUser && !uiState.isSleepTime && currentFrame != null) {
            Surface(
                color = Color.Black.copy(alpha = 0.6f),
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = 20.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Icon(Icons.Default.Pause, contentDescription = null, tint = Color(0xFFE8B86D), modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text("已暂停", color = Color.White, fontSize = 13.sp)
                }
            }
        }

        // Floating HUD Control Bar
        AnimatedVisibility(
            visible = hudVisible && !isDreamMode && !uiState.isSleepTime && currentFrame != null,
            enter = fadeIn(tween(200)),
            exit = fadeOut(tween(250)),
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = 28.dp, start = 24.dp, end = 24.dp)
        ) {
            FloatingControlBar(
                isPaused = uiState.isPausedByUser,
                isMuted = uiState.settings.videoMuted,
                isFavorite = when (currentFrame) {
                    is SlideFrame.Single -> currentFrame.item.isFavorite
                    is SlideFrame.DualPortrait -> currentFrame.left.isFavorite
                    null -> false
                },
                currentIndex = uiState.currentIndex,
                totalCount = uiState.frames.size,
                onPrev = onPrev,
                onTogglePause = onTogglePause,
                onNext = onNext,
                onReshuffle = onReshuffle,
                onToggleMute = onToggleMute,
                onToggleFavorite = onToggleFavorite,
                onExcludeCurrent = onExcludeCurrent,
                onNavigateBrowser = onNavigateBrowser,
                onNavigateSources = onNavigateSources,
                onNavigateSettings = onNavigateSettings
            )
        }

        // Toast pill
        AnimatedVisibility(
            visible = uiState.toastMessage != null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier
                .align(Alignment.TopCenter)
                .padding(top = 64.dp)
        ) {
            Surface(
                color = Color(0xCC181C26),
                shape = RoundedCornerShape(24.dp),
                shadowElevation = 6.dp
            ) {
                Text(
                    text = uiState.toastMessage.orEmpty(),
                    color = Color.White,
                    fontSize = 14.sp,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 10.dp)
                )
            }
        }

        // Night sleep overlay for DIM_BLACK_OVERLAY mode (or temporary black screen)
        if (uiState.isSleepTime && uiState.settings.nightSleepMode == NightSleepMode.DIM_BLACK_OVERLAY) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
                    .clickable { onWakeOverlayTap() }
            ) {
                if (uiState.settings.showNightClock) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier
                            .align(Alignment.Center)
                            .offset {
                                IntOffset(
                                    (uiState.burnInOffsetX * density).roundToInt(),
                                    (uiState.burnInOffsetY * density).roundToInt()
                                )
                            }
                    ) {
                        Text(
                            text = uiState.clockText,
                            color = Color(0xFF4B505E),
                            fontSize = 68.sp,
                            fontWeight = FontWeight.Light
                        )
                        Spacer(Modifier.height(6.dp))
                        Text(
                            text = "${uiState.solarDateText} · ${uiState.lunarDateText}（轻触屏幕唤醒）",
                            color = Color(0xFF393E49),
                            fontSize = 15.sp
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun SlideDissolveStage(
    currentFrame: SlideFrame,
    settings: SlideshowSettings,
    maxPxW: Int,
    maxPxH: Int,
    animateKenBurns: Boolean,
    imageLoader: ImageLoader,
    onDimensions: (MediaItemEntity, Int, Int) -> Unit
) {
    var stageSnapshot by remember {
        mutableStateOf(SlideStageController.syncTarget(SlideStageSnapshot(), currentFrame))
    }
    if (stageSnapshot.layers.lastOrNull()?.stableKey != currentFrame.stableKey ||
        stageSnapshot.layers.lastOrNull()?.frame != currentFrame
    ) {
        stageSnapshot = SlideStageController.syncTarget(stageSnapshot, currentFrame)
    }

    val topLayerId = stageSnapshot.layers.lastOrNull()?.layerId

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        for (layer in stageSnapshot.layers) {
            key(layer.layerId) {
                val alphaAnim = remember { Animatable(if (layer.startOpaque) 1f else 0f) }
                var contentReady by remember { mutableStateOf(layer.startOpaque) }
                val isTopTarget = layer.layerId == topLayerId

                LaunchedEffect(isTopTarget) {
                    if (!isTopTarget) return@LaunchedEffect
                    if (!contentReady) {
                        withTimeoutOrNull(1200L) {
                            snapshotFlow { contentReady }.first { it }
                        }
                    }
                    if (alphaAnim.value < 1f) {
                        alphaAnim.animateTo(
                            targetValue = 1f,
                            animationSpec = tween(durationMillis = 850, easing = LinearEasing)
                        )
                    }
                    stageSnapshot = SlideStageController.onLayerOpaque(stageSnapshot, layer.layerId)
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .graphicsLayer { alpha = alphaAnim.value }
                ) {
                    when (val frame = layer.frame) {
                        is SlideFrame.Single -> {
                            SinglePhotoSlideView(
                                item = frame.item,
                                settings = settings,
                                maxPxW = maxPxW,
                                maxPxH = maxPxH,
                                animateKenBurns = animateKenBurns,
                                forceThumbnail = frame.item.mediaType == MediaType.VIDEO,
                                imageLoader = imageLoader,
                                onDimensions = onDimensions,
                                onSlideReady = { contentReady = true }
                            )
                        }
                        is SlideFrame.DualPortrait -> {
                            DualPortraitSlideView(
                                left = frame.left,
                                right = frame.right,
                                photoQuality = settings.photoQualityMode,
                                imageLoader = imageLoader,
                                onDimensions = onDimensions,
                                onSlideReady = { contentReady = true }
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun buildSingleMainImageRequest(
    context: Context,
    item: MediaItemEntity,
    maxPxW: Int,
    maxPxH: Int,
    portraitMode: PortraitDisplayMode,
    photoQuality: PhotoQualityMode,
    forceThumbnail: Boolean
): ImageRequest {
    val scale = if (portraitMode == PortraitDisplayMode.CENTER_CROP) Scale.FILL else Scale.FIT
    return ImageRequest.Builder(context)
        .data(
            MediaImageRequest(
                item = item,
                preferThumbnail = forceThumbnail,
                photoQuality = photoQuality
            )
        )
        .size(maxPxW, maxPxH)
        .scale(scale)
        .precision(Precision.INEXACT)
        .build()
}

private fun buildBlurBackdropImageRequest(
    context: Context,
    item: MediaItemEntity,
    radius: Int,
    darkOverlayAlpha: Int
): ImageRequest {
    return ImageRequest.Builder(context)
        .data(MediaImageRequest(item, preferThumbnail = true))
        .size(256, 256)
        .scale(Scale.FILL)
        .precision(Precision.INEXACT)
        .transformations(
            StackBlurTransformation(
                radius = radius,
                maxEdgePx = 128,
                darkOverlayAlpha = darkOverlayAlpha
            )
        )
        .build()
}

private fun buildDualPortraitCardImageRequest(
    context: Context,
    item: MediaItemEntity,
    photoQuality: PhotoQualityMode
): ImageRequest {
    return ImageRequest.Builder(context)
        .data(MediaImageRequest(item, preferThumbnail = false, photoQuality = photoQuality))
        .size(1200, 1440)
        .scale(Scale.FILL)
        .precision(Precision.INEXACT)
        .build()
}

@Composable
private fun SinglePhotoSlideView(
    item: MediaItemEntity,
    settings: SlideshowSettings,
    maxPxW: Int,
    maxPxH: Int,
    animateKenBurns: Boolean,
    forceThumbnail: Boolean = false,
    imageLoader: ImageLoader,
    onDimensions: (MediaItemEntity, Int, Int) -> Unit,
    onSlideReady: () -> Unit = {}
) {
    val context = LocalContext.current
    val useBlurBackdrop = settings.portraitMode == PortraitDisplayMode.BLUR_AMBIENT ||
        settings.portraitMode == PortraitDisplayMode.DUAL_SIDE_BY_SIDE
    val fgScale = if (settings.portraitMode == PortraitDisplayMode.CENTER_CROP) {
        ContentScale.Crop
    } else {
        ContentScale.Fit
    }

    val blurRequest = remember(item.id, item.modifiedAt) {
        buildBlurBackdropImageRequest(
            context = context,
            item = item,
            radius = 14,
            darkOverlayAlpha = 0x52
        )
    }

    val mainRequest = remember(
        item.id,
        item.modifiedAt,
        maxPxW,
        maxPxH,
        settings.portraitMode,
        settings.photoQualityMode,
        forceThumbnail
    ) {
        buildSingleMainImageRequest(
            context = context,
            item = item,
            maxPxW = maxPxW,
            maxPxH = maxPxH,
            portraitMode = settings.portraitMode,
            photoQuality = settings.photoQualityMode,
            forceThumbnail = forceThumbnail
        )
    }

    var mainReady by remember(item.id) { mutableStateOf(false) }
    var blurReady by remember(item.id) { mutableStateOf(!useBlurBackdrop) }
    val effectiveBlurReady = blurReady || !useBlurBackdrop
    val currentOnSlideReady by rememberUpdatedState(onSlideReady)

    LaunchedEffect(item.id, mainReady, effectiveBlurReady) {
        if (mainReady) {
            if (!effectiveBlurReady) {
                delay(180L)
            }
            currentOnSlideReady()
        }
    }

    val kenBurnsScale = remember(item.id) { Animatable(1f) }
    val kenBurnsOffsetX = remember(item.id) { Animatable(0f) }
    val targetPan = remember(item.id) { if ((item.id.hashCode() and 1) == 0) 18f else -18f }

    LaunchedEffect(item.id, animateKenBurns, settings.intervalSeconds) {
        if (animateKenBurns) {
            val durMs = settings.intervalSeconds.coerceAtLeast(3) * 1000
            kenBurnsScale.snapTo(1f)
            kenBurnsOffsetX.snapTo(0f)
            coroutineScope {
                launch {
                    kenBurnsScale.animateTo(
                        targetValue = 1.09f,
                        animationSpec = tween(durationMillis = durMs, easing = LinearEasing)
                    )
                }
                launch {
                    kenBurnsOffsetX.animateTo(
                        targetValue = targetPan,
                        animationSpec = tween(durationMillis = durMs, easing = LinearEasing)
                    )
                }
            }
        } else {
            kenBurnsScale.snapTo(1f)
            kenBurnsOffsetX.snapTo(0f)
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        if (useBlurBackdrop) {
            AsyncImage(
                model = blurRequest,
                imageLoader = imageLoader,
                contentDescription = null,
                contentScale = ContentScale.Crop,
                onSuccess = {
                    blurReady = true
                    if (mainReady) currentOnSlideReady()
                },
                onError = {
                    blurReady = true
                    if (mainReady) currentOnSlideReady()
                },
                modifier = Modifier.fillMaxSize()
            )
        }

        AsyncImage(
            model = mainRequest,
            imageLoader = imageLoader,
            contentDescription = item.name,
            contentScale = fgScale,
            onSuccess = { state ->
                mainReady = true
                if (effectiveBlurReady) currentOnSlideReady()
                val d = state.result.drawable
                onDimensions(item, d.intrinsicWidth, d.intrinsicHeight)
            },
            onError = {
                mainReady = true
                if (effectiveBlurReady) currentOnSlideReady()
            },
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer {
                    scaleX = kenBurnsScale.value
                    scaleY = kenBurnsScale.value
                    translationX = kenBurnsOffsetX.value
                }
        )
    }
}

@Composable
private fun DualPortraitSlideView(
    left: MediaItemEntity,
    right: MediaItemEntity,
    photoQuality: PhotoQualityMode,
    imageLoader: ImageLoader,
    onDimensions: (MediaItemEntity, Int, Int) -> Unit,
    onSlideReady: () -> Unit = {}
) {
    val context = LocalContext.current
    val blurRequest = remember(left.id, left.modifiedAt) {
        buildBlurBackdropImageRequest(
            context = context,
            item = left,
            radius = 16,
            darkOverlayAlpha = 0x58
        )
    }

    var blurReady by remember(left.id) { mutableStateOf(false) }
    var leftReady by remember(left.id) { mutableStateOf(false) }
    var rightReady by remember(right.id) { mutableStateOf(false) }
    val currentOnSlideReady by rememberUpdatedState(onSlideReady)

    LaunchedEffect(left.id, right.id, leftReady, rightReady, blurReady) {
        if (leftReady && rightReady) {
            if (!blurReady) {
                delay(180L)
            }
            currentOnSlideReady()
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        AsyncImage(
            model = blurRequest,
            imageLoader = imageLoader,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            onSuccess = {
                blurReady = true
                if (leftReady && rightReady) currentOnSlideReady()
            },
            onError = {
                blurReady = true
                if (leftReady && rightReady) currentOnSlideReady()
            },
            modifier = Modifier.fillMaxSize()
        )
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 24.dp, vertical = 22.dp),
            horizontalArrangement = Arrangement.spacedBy(18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            PortraitFrameCard(
                item = left,
                photoQuality = photoQuality,
                imageLoader = imageLoader,
                onDimensions = onDimensions,
                onReady = {
                    leftReady = true
                    if (rightReady && blurReady) currentOnSlideReady()
                },
                modifier = Modifier.weight(1f).fillMaxHeight()
            )
            PortraitFrameCard(
                item = right,
                photoQuality = photoQuality,
                imageLoader = imageLoader,
                onDimensions = onDimensions,
                onReady = {
                    rightReady = true
                    if (leftReady && blurReady) currentOnSlideReady()
                },
                modifier = Modifier.weight(1f).fillMaxHeight()
            )
        }
    }
}

@Composable
private fun PortraitFrameCard(
    item: MediaItemEntity,
    photoQuality: PhotoQualityMode,
    imageLoader: ImageLoader,
    onDimensions: (MediaItemEntity, Int, Int) -> Unit,
    onReady: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val request = remember(item.id, item.modifiedAt, photoQuality) {
        buildDualPortraitCardImageRequest(
            context = context,
            item = item,
            photoQuality = photoQuality
        )
    }
    Box(
        modifier = modifier
            .shadow(16.dp, RoundedCornerShape(14.dp))
            .clip(RoundedCornerShape(14.dp))
            .background(Color(0xFF10131A))
    ) {
        AsyncImage(
            model = request,
            imageLoader = imageLoader,
            contentDescription = item.name,
            contentScale = ContentScale.Crop,
            onSuccess = { s ->
                onReady()
                onDimensions(item, s.result.drawable.intrinsicWidth, s.result.drawable.intrinsicHeight)
            },
            onError = {
                onReady()
            },
            modifier = Modifier.fillMaxSize()
        )
    }
}

@OptIn(UnstableApi::class)
@Composable
private fun VideoSlideView(
    item: MediaItemEntity,
    muted: Boolean,
    paused: Boolean,
    onEnded: () -> Unit,
    onError: () -> Unit
) {
    val context = LocalContext.current
    val container = (context.applicationContext as PhotoShowApp).container
    var isBuffering by remember(item.id) { mutableStateOf(true) }

    val player = remember(item.id) {
        ExoPlayer.Builder(context)
            .setMediaSourceFactory(DefaultMediaSourceFactory(container.media3DataSourceFactory))
            .build()
    }

    LaunchedEffect(muted) {
        player.volume = if (muted) 0f else 1f
    }

    LaunchedEffect(paused) {
        player.playWhenReady = !paused
    }

    DisposableEffect(item.id) {
        val listener = object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                isBuffering = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_ENDED) {
                    onEnded()
                }
            }

            override fun onPlayerError(error: PlaybackException) {
                onError()
            }
        }
        player.addListener(listener)
        val uri = ConnectorMedia3DataSource.buildMediaUri(item.sourceId, item.id)
        player.setMediaItem(MediaItem.fromUri(uri))
        player.volume = if (muted) 0f else 1f
        player.playWhenReady = !paused
        player.prepare()

        onDispose {
            player.removeListener(listener)
            player.release()
        }
    }

    Box(modifier = Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            factory = { ctx ->
                val view = LayoutInflater.from(ctx).inflate(R.layout.view_exo_texture, null, false) as PlayerView
                view.player = player
                view
            },
            update = { view ->
                if (view.player !== player) {
                    view.player = player
                }
            },
            modifier = Modifier.fillMaxSize()
        )
        if (isBuffering) {
            CircularProgressIndicator(
                color = Color(0xFFE8B86D),
                modifier = Modifier.align(Alignment.Center)
            )
        }
    }
}

@Composable
private fun ClockAndWeatherOverlay(
    uiState: SlideshowUiState,
    modifier: Modifier = Modifier
) {
    val shadowStyle = Shadow(
        color = Color.Black.copy(alpha = 0.85f),
        offset = Offset(1.5f, 2f),
        blurRadius = 6f
    )
    val alignEnd = uiState.settings.clockPosition == ClockPosition.TOP_RIGHT ||
        uiState.settings.clockPosition == ClockPosition.BOTTOM_RIGHT

    Column(
        horizontalAlignment = if (alignEnd) Alignment.End else Alignment.Start,
        modifier = modifier
            .background(
                brush = Brush.verticalGradient(
                    listOf(Color.Black.copy(alpha = 0.34f), Color.Black.copy(alpha = 0.16f))
                ),
                shape = RoundedCornerShape(16.dp)
            )
            .padding(horizontal = 18.dp, vertical = 12.dp)
    ) {
        Text(
            text = uiState.clockText,
            style = TextStyle(
                color = Color.White,
                fontSize = 46.sp,
                fontWeight = FontWeight.Light,
                shadow = shadowStyle
            )
        )
        val dateParts = buildList {
            if (uiState.solarDateText.isNotBlank()) add(uiState.solarDateText)
            if (uiState.settings.showLunarDate && uiState.lunarDateText.isNotBlank()) add(uiState.lunarDateText)
        }.joinToString("  ·  ")
        if (dateParts.isNotBlank()) {
            Text(
                text = dateParts,
                style = TextStyle(
                    color = Color(0xFFEBEFF5),
                    fontSize = 15.sp,
                    shadow = shadowStyle
                )
            )
        }
        val weather = uiState.weather
        if (uiState.settings.showWeather && weather != null) {
            Spacer(Modifier.height(4.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = if (weather.weatherCode <= 1) Icons.Default.WbSunny else Icons.Default.CloudQueue,
                    contentDescription = null,
                    tint = Color(0xFFE8B86D),
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "${weather.cityName}  ${weather.conditionText}  ${weather.temperatureC.roundToInt()}°C",
                    style = TextStyle(
                        color = Color(0xFFE8B86D),
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Medium,
                        shadow = shadowStyle
                    )
                )
            }
        }
    }
}

@Composable
private fun ExifInfoOverlay(
    frame: SlideFrame,
    posterOnly: Boolean = false,
    modifier: Modifier = Modifier
) {
    val label = remember(frame, posterOnly) {
        when (frame) {
            is SlideFrame.Single -> formatItemLabel(frame.item, posterOnly)
            is SlideFrame.DualPortrait -> {
                val leftText = formatItemLabel(frame.left, posterOnly)
                val rightText = formatItemLabel(frame.right, posterOnly)
                listOf(leftText, rightText).filter { it.isNotBlank() }.distinct().joinToString("   |   ")
            }
        }
    }
    if (label.isBlank()) return

    Surface(
        color = Color.Black.copy(alpha = 0.42f),
        shape = RoundedCornerShape(14.dp),
        modifier = modifier
    ) {
        Text(
            text = label,
            color = Color(0xFFF3F5F8),
            fontSize = 14.sp,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
        )
    }
}

private fun formatItemLabel(item: MediaItemEntity, posterOnly: Boolean = false): String {
    val ts = if (item.takenAt > 0L) item.takenAt else item.modifiedAt
    val dateStr = if (ts > 0L) {
        Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault())
            .format(DateTimeFormatter.ofPattern("yyyy年MM月dd日"))
    } else ""
    val loc = item.locationText.orEmpty()
    val typeTag = when {
        item.mediaType == MediaType.VIDEO && posterOnly -> "视频封面 · "
        item.mediaType == MediaType.VIDEO -> "视频 · "
        else -> ""
    }
    return when {
        dateStr.isNotBlank() && loc.isNotBlank() -> "$typeTag$dateStr · $loc"
        dateStr.isNotBlank() -> "$typeTag$dateStr"
        loc.isNotBlank() -> "$typeTag$loc"
        else -> "$typeTag${item.name}"
    }
}

@Composable
private fun FloatingControlBar(
    isPaused: Boolean,
    isMuted: Boolean,
    isFavorite: Boolean,
    currentIndex: Int,
    totalCount: Int,
    onPrev: () -> Unit,
    onTogglePause: () -> Unit,
    onNext: () -> Unit,
    onReshuffle: () -> Unit,
    onToggleMute: () -> Unit,
    onToggleFavorite: () -> Unit,
    onExcludeCurrent: () -> Unit,
    onNavigateBrowser: () -> Unit,
    onNavigateSources: () -> Unit,
    onNavigateSettings: () -> Unit
) {
    Surface(
        color = Color(0xDD141821),
        shape = RoundedCornerShape(28.dp),
        shadowElevation = 12.dp
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            IconButton(onClick = onPrev) {
                Icon(Icons.Default.SkipPrevious, contentDescription = "上一张", tint = Color.White)
            }
            IconButton(
                onClick = onTogglePause,
                modifier = Modifier.background(Color(0xFFE8B86D), CircleShape)
            ) {
                Icon(
                    imageVector = if (isPaused) Icons.Default.PlayArrow else Icons.Default.Pause,
                    contentDescription = if (isPaused) "播放" else "暂停",
                    tint = Color(0xFF1A1408)
                )
            }
            IconButton(onClick = onNext) {
                Icon(Icons.Default.SkipNext, contentDescription = "下一张", tint = Color.White)
            }
            Spacer(Modifier.width(6.dp))
            Text(
                text = "${currentIndex + 1}/$totalCount",
                color = Color(0xFFA8B1C2),
                fontSize = 13.sp
            )
            Spacer(Modifier.width(8.dp))
            IconButton(onClick = onReshuffle) {
                Icon(Icons.Default.Shuffle, contentDescription = "重新洗牌", tint = Color.White)
            }
            IconButton(onClick = onToggleMute) {
                Icon(
                    imageVector = if (isMuted) Icons.AutoMirrored.Filled.VolumeOff else Icons.AutoMirrored.Filled.VolumeUp,
                    contentDescription = "静音切换",
                    tint = if (isMuted) Color(0xFFEF6C6C) else Color.White
                )
            }
            IconButton(onClick = onToggleFavorite) {
                Icon(
                    imageVector = if (isFavorite) Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                    contentDescription = "收藏",
                    tint = if (isFavorite) Color(0xFFEF6C6C) else Color.White
                )
            }
            IconButton(onClick = onExcludeCurrent) {
                Icon(Icons.Default.VisibilityOff, contentDescription = "移出轮播", tint = Color.White)
            }
            Spacer(Modifier.width(8.dp))
            IconButton(onClick = onNavigateBrowser) {
                Icon(Icons.Default.FolderOpen, contentDescription = "目录与照片挑选", tint = Color(0xFFE8B86D))
            }
            IconButton(onClick = onNavigateSources) {
                Icon(Icons.Default.Storage, contentDescription = "数据源管理", tint = Color(0xFF6BA6D8))
            }
            IconButton(onClick = onNavigateSettings) {
                Icon(Icons.Default.Settings, contentDescription = "相框设置", tint = Color.White)
            }
        }
    }
}

@Composable
private fun EmptyGalleryView(
    isSyncing: Boolean,
    activeSourceName: String?,
    totalItemsBeforeFilter: Int,
    hasDateFilter: Boolean,
    onClearDateFilter: () -> Unit,
    onNavigateSources: () -> Unit,
    onNavigateBrowser: () -> Unit,
    onSyncNow: () -> Unit
) {
    val isFilterEmpty = activeSourceName != null && totalItemsBeforeFilter > 0
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(
                Brush.radialGradient(
                    colors = listOf(Color(0xFF1A2030), Color(0xFF0A0B0E))
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            color = Color(0xCC141821),
            shape = RoundedCornerShape(24.dp),
            modifier = Modifier.padding(32.dp)
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.padding(horizontal = 40.dp, vertical = 36.dp)
            ) {
                Icon(
                    imageVector = Icons.Default.PhotoLibrary,
                    contentDescription = null,
                    tint = Color(0xFFE8B86D),
                    modifier = Modifier.size(64.dp)
                )
                Spacer(Modifier.height(16.dp))
                Text(
                    text = if (isFilterEmpty) {
                        "当前筛选条件下暂无匹配媒体"
                    } else {
                        "欢迎使用 PhotoShow 电子相册"
                    },
                    style = MaterialTheme.typography.headlineSmall,
                    color = Color.White,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(Modifier.height(10.dp))
                Text(
                    text = if (isFilterEmpty) {
                        "当前数据源「$activeSourceName」共有 $totalItemsBeforeFilter 项已索引媒体，请放宽拍摄日期范围或调整人物/地点/视频筛选条件"
                    } else {
                        "支持家庭 NAS（SMB / WebDAV / MT Photos / Immich / 群晖 Photos）、国内云盘（移动云盘 / 天翼云盘 / 阿里云盘 / 百度 / 115 / Alist）与平板本地相册"
                    },
                    color = Color(0xFFA8B1C2),
                    fontSize = 15.sp
                )
                Spacer(Modifier.height(28.dp))
                Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    if (isFilterEmpty && hasDateFilter) {
                        Button(
                            onClick = onClearDateFilter,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE8B86D))
                        ) {
                            Text("清除拍摄日期限制", color = Color(0xFF1A1408), fontWeight = FontWeight.SemiBold)
                        }
                        OutlinedButton(onClick = onNavigateBrowser) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null, tint = Color.White)
                            Spacer(Modifier.width(8.dp))
                            Text("调整联合筛选条件", color = Color.White)
                        }
                    } else {
                        Button(
                            onClick = onNavigateSources,
                            colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFE8B86D))
                        ) {
                            Icon(Icons.Default.Storage, contentDescription = null, tint = Color(0xFF1A1408))
                            Spacer(Modifier.width(8.dp))
                            Text("选择 / 添加数据源", color = Color(0xFF1A1408), fontWeight = FontWeight.SemiBold)
                        }
                        OutlinedButton(onClick = onNavigateBrowser) {
                            Icon(Icons.Default.FolderOpen, contentDescription = null, tint = Color.White)
                            Spacer(Modifier.width(8.dp))
                            Text("浏览并设置筛选", color = Color.White)
                        }
                    }
                    OutlinedButton(onClick = onSyncNow, enabled = !isSyncing) {
                        Icon(Icons.Default.Refresh, contentDescription = null, tint = Color(0xFF6BA6D8))
                        Spacer(Modifier.width(8.dp))
                        Text(if (isSyncing) "同步中..." else "立即同步索引", color = Color(0xFF6BA6D8))
                    }
                }
            }
        }
    }
}
