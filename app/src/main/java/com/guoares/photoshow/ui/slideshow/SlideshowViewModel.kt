package com.guoares.photoshow.ui.slideshow

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.guoares.photoshow.PhotoShowApp
import com.guoares.photoshow.data.local.MediaItemEntity
import com.guoares.photoshow.domain.model.MediaType
import com.guoares.photoshow.domain.model.PortraitDisplayMode
import com.guoares.photoshow.domain.model.SlideFrame
import com.guoares.photoshow.domain.model.SlideshowOrder
import com.guoares.photoshow.domain.model.SlideshowSettings
import com.guoares.photoshow.domain.model.WeatherInfo
import com.guoares.photoshow.util.LunarCalendarUtil
import com.guoares.photoshow.util.SlideshowQueuePlanner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.TextStyle
import java.util.Locale
import kotlin.math.abs

data class SlideshowUiState(
    val frames: List<SlideFrame> = emptyList(),
    val currentIndex: Int = 0,
    val isPausedByUser: Boolean = false,
    val isSleepTime: Boolean = false,
    val settings: SlideshowSettings = SlideshowSettings(),
    val weather: WeatherInfo? = null,
    val clockText: String = "",
    val solarDateText: String = "",
    val lunarDateText: String = "",
    val burnInOffsetX: Int = 0,
    val burnInOffsetY: Int = 0,
    val toastMessage: String? = null,
    val isSyncing: Boolean = false
) {
    val currentFrame: SlideFrame?
        get() = frames.getOrNull(currentIndex)

    val nextFrame: SlideFrame?
        get() = if (frames.size > 1) frames[(currentIndex + 1) % frames.size] else null

    val isPlayingActive: Boolean
        get() = !isPausedByUser && !isSleepTime && frames.isNotEmpty()
}

class SlideshowViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as PhotoShowApp).container
    private val mediaItemDao = container.database.mediaItemDao()
    private val settingsRepo = container.settingsRepository
    private val exifExtractor = container.exifAndGeoExtractor
    private val weatherRepo = container.weatherRepository
    private val powerManager = container.powerScheduleManager

    private val _uiState = MutableStateFlow(SlideshowUiState())
    val uiState: StateFlow<SlideshowUiState> = _uiState.asStateFlow()

    private var shuffleSeed: Long = System.currentTimeMillis()
    private var lastSignature: String = ""
    private var lastOrder: SlideshowOrder? = null
    private var lastPortraitMode: PortraitDisplayMode? = null
    private var itemsById: Map<String, MediaItemEntity> = emptyMap()
    private var frameKeys: List<List<String>> = emptyList()

    private var photoAdvanceJob: Job? = null
    private var lastAutoSyncAt: Long = 0L

    init {
        observeData()
        startClockAndScheduleTicker()
        startWeatherTicker()
        startAutoSyncTicker()
    }

    private fun observeData() {
        viewModelScope.launch {
            combine(
                mediaItemDao.observeAllActive(),
                settingsRepo.settingsFlow
            ) { items, settings ->
                items to settings
            }.collect { (items, settings) ->
                itemsById = items.associateBy { it.id }
                val idSignature = items.joinToString(",") { it.id }
                val shouldRebuild = idSignature != lastSignature ||
                    settings.order != lastOrder ||
                    settings.portraitMode != lastPortraitMode

                val newFrames: List<SlideFrame>
                val nextIndex: Int
                if (shouldRebuild) {
                    val previousKey = _uiState.value.currentFrame?.stableKey
                    lastSignature = idSignature
                    lastOrder = settings.order
                    lastPortraitMode = settings.portraitMode
                    newFrames = SlideshowQueuePlanner.buildQueue(
                        items = items,
                        order = settings.order,
                        portraitMode = settings.portraitMode,
                        randomSeed = shuffleSeed
                    )
                    frameKeys = newFrames.map { frame ->
                        when (frame) {
                            is SlideFrame.Single -> listOf(frame.item.id)
                            is SlideFrame.DualPortrait -> listOf(frame.left.id, frame.right.id)
                        }
                    }
                    val preservedIdx = if (previousKey != null) {
                        newFrames.indexOfFirst { it.stableKey == previousKey }
                    } else -1
                    nextIndex = if (preservedIdx >= 0) preservedIdx else 0
                } else {
                    newFrames = frameKeys.mapNotNull { keys ->
                        when (keys.size) {
                            1 -> itemsById[keys[0]]?.let { SlideFrame.Single(it) }
                            2 -> {
                                val l = itemsById[keys[0]]
                                val r = itemsById[keys[1]]
                                if (l != null && r != null) SlideFrame.DualPortrait(l, r) else null
                            }
                            else -> null
                        }
                    }
                    nextIndex = if (newFrames.isEmpty()) 0 else _uiState.value.currentIndex.coerceIn(0, newFrames.lastIndex)
                }

                val isSleep = powerManager.isCurrentlySleepTime(settings)
                powerManager.syncWakeAlarm(settings)

                _uiState.update {
                    it.copy(
                        frames = newFrames,
                        currentIndex = nextIndex,
                        settings = settings,
                        isSleepTime = isSleep
                    )
                }
                if (shouldRebuild) {
                    schedulePhotoAdvanceIfNeeded()
                }
                enrichCurrentFrameExif()
            }
        }
    }

    private fun startClockAndScheduleTicker() {
        viewModelScope.launch {
            var tickCount = 0
            while (isActive) {
                val nowTime = LocalTime.now()
                val nowDate = LocalDate.now()
                val settings = _uiState.value.settings
                val pattern = if (settings.use24HourClock) "HH:mm" else "h:mm a"
                val clock = nowTime.format(DateTimeFormatter.ofPattern(pattern, Locale.CHINA))
                val weekDay = nowDate.dayOfWeek.getDisplayName(TextStyle.SHORT, Locale.CHINA)
                val solar = "${nowDate.monthValue}月${nowDate.dayOfMonth}日 $weekDay"
                val lunar = LunarCalendarUtil.toLunar(nowDate).formatChinese()
                val isSleep = powerManager.isCurrentlySleepTime(settings, nowTime)

                // Subtle anti-burn-in pixel shift every ~3 minutes
                val shiftStep = (tickCount / 18) % 4
                val (ox, oy) = when (shiftStep) {
                    0 -> 0 to 0
                    1 -> 6 to -4
                    2 -> -6 to 4
                    else -> 4 to 6
                }

                val wasSleep = _uiState.value.isSleepTime
                _uiState.update {
                    it.copy(
                        clockText = clock,
                        solarDateText = solar,
                        lunarDateText = lunar,
                        isSleepTime = isSleep,
                        burnInOffsetX = ox,
                        burnInOffsetY = oy
                    )
                }
                if (wasSleep != isSleep) {
                    schedulePhotoAdvanceIfNeeded()
                }
                tickCount++
                delay(10_000L)
            }
        }
    }

    private fun startWeatherTicker() {
        viewModelScope.launch {
            var lastCity = ""
            var lastFetchMs = 0L
            while (isActive) {
                val settings = _uiState.value.settings
                val now = System.currentTimeMillis()
                val cityKey = "${settings.weatherCity}:${settings.weatherLat}:${settings.weatherLon}"
                if (settings.showWeather && (cityKey != lastCity || now - lastFetchMs > 45 * 60 * 1000L)) {
                    lastCity = cityKey
                    lastFetchMs = now
                    weatherRepo.fetchCurrentWeather(
                        cityName = settings.weatherCity,
                        lat = settings.weatherLat,
                        lon = settings.weatherLon
                    ).onSuccess { weather ->
                        _uiState.update { it.copy(weather = weather) }
                    }
                }
                delay(60_000L)
            }
        }
    }

    private fun startAutoSyncTicker() {
        viewModelScope.launch {
            while (isActive) {
                val hours = _uiState.value.settings.autoRefreshHours
                if (hours > 0) {
                    val intervalMs = hours * 3600_000L
                    val now = System.currentTimeMillis()
                    if (lastAutoSyncAt > 0L && now - lastAutoSyncAt >= intervalMs && !_uiState.value.isSleepTime) {
                        lastAutoSyncAt = now
                        container.syncRepository.syncAllEnabled()
                    } else if (lastAutoSyncAt == 0L) {
                        lastAutoSyncAt = now
                    }
                }
                delay(15 * 60_000L)
            }
        }
    }

    fun jumpToItem(itemId: String) {
        val frames = _uiState.value.frames
        val idx = frames.indexOfFirst { frame ->
            when (frame) {
                is SlideFrame.Single -> frame.item.id == itemId
                is SlideFrame.DualPortrait -> frame.left.id == itemId || frame.right.id == itemId
            }
        }
        if (idx >= 0) {
            _uiState.update { it.copy(currentIndex = idx) }
            schedulePhotoAdvanceIfNeeded()
            enrichCurrentFrameExif()
        }
    }

    fun nextSlide() {
        val state = _uiState.value
        if (state.frames.isEmpty()) return
        val next = (state.currentIndex + 1) % state.frames.size
        _uiState.update { it.copy(currentIndex = next) }
        schedulePhotoAdvanceIfNeeded()
        enrichCurrentFrameExif()
    }

    fun prevSlide() {
        val state = _uiState.value
        if (state.frames.isEmpty()) return
        val prev = if (state.currentIndex - 1 < 0) state.frames.lastIndex else state.currentIndex - 1
        _uiState.update { it.copy(currentIndex = prev) }
        schedulePhotoAdvanceIfNeeded()
        enrichCurrentFrameExif()
    }

    fun togglePause() {
        _uiState.update { it.copy(isPausedByUser = !it.isPausedByUser) }
        schedulePhotoAdvanceIfNeeded()
    }

    fun toggleMute() {
        viewModelScope.launch {
            settingsRepo.update { it.copy(videoMuted = !it.videoMuted) }
        }
    }

    fun toggleFavoriteCurrent() {
        val frame = _uiState.value.currentFrame ?: return
        val primary = when (frame) {
            is SlideFrame.Single -> frame.item
            is SlideFrame.DualPortrait -> frame.left
        }
        viewModelScope.launch {
            val nextFav = !primary.isFavorite
            mediaItemDao.setFavorite(primary.id, nextFav)
            showToast(if (nextFav) "已收藏当前照片" else "已取消收藏")
        }
    }

    fun excludeCurrent() {
        val frame = _uiState.value.currentFrame ?: return
        val primary = when (frame) {
            is SlideFrame.Single -> frame.item
            is SlideFrame.DualPortrait -> frame.left
        }
        viewModelScope.launch {
            mediaItemDao.setExcluded(primary.id, true)
            showToast("已将「${primary.name}」移出轮播")
        }
    }

    fun reshuffle() {
        shuffleSeed = System.currentTimeMillis()
        lastOrder = null
        val items = itemsById.values.toList()
        val settings = _uiState.value.settings
        val rebuilt = SlideshowQueuePlanner.buildQueue(items, settings.order, settings.portraitMode, shuffleSeed)
        frameKeys = rebuilt.map { frame ->
            when (frame) {
                is SlideFrame.Single -> listOf(frame.item.id)
                is SlideFrame.DualPortrait -> listOf(frame.left.id, frame.right.id)
            }
        }
        _uiState.update { it.copy(frames = rebuilt, currentIndex = 0) }
        schedulePhotoAdvanceIfNeeded()
        showToast("已重新洗牌")
    }

    fun syncAllNow() {
        if (_uiState.value.isSyncing) return
        viewModelScope.launch {
            _uiState.update { it.copy(isSyncing = true) }
            val results = container.syncRepository.syncAllEnabled()
            val total = results.values.sumOf { it.getOrDefault(0) }
            _uiState.update { it.copy(isSyncing = false) }
            showToast("同步完成，共索引 $total 个媒体文件")
        }
    }

    fun onImageDecodedDimensions(item: MediaItemEntity, width: Int, height: Int) {
        if (width <= 0 || height <= 0) return
        if (item.width > 0 && item.height > 0) return
        if (abs(item.width - width) < 4 && abs(item.height - height) < 4) return
        viewModelScope.launch(Dispatchers.IO) {
            mediaItemDao.updateDimensions(item.id, width, height)
        }
    }

    fun onVideoEnded() {
        nextSlide()
    }

    fun onVideoError(itemName: String) {
        showToast("跳过无法解码的视频: $itemName")
        nextSlide()
    }

    fun clearToast() {
        _uiState.update { it.copy(toastMessage = null) }
    }

    fun wakeTemporarilyFromNightOverlay() {
        // User tapped screen during night overlay -> show brief toast / allow viewing settings
        _uiState.update { it.copy(isSleepTime = false) }
        schedulePhotoAdvanceIfNeeded()
    }

    private fun showToast(msg: String) {
        _uiState.update { it.copy(toastMessage = msg) }
    }

    private fun schedulePhotoAdvanceIfNeeded() {
        photoAdvanceJob?.cancel()
        val state = _uiState.value
        if (!state.isPlayingActive) return
        val frame = state.currentFrame ?: return

        val isVideo = frame is SlideFrame.Single && frame.item.mediaType == MediaType.VIDEO
        val delayMs = if (isVideo) {
            val maxSec = state.settings.maxVideoSeconds
            if (maxSec <= 0) return
            maxSec * 1000L
        } else {
            state.settings.intervalSeconds.coerceAtLeast(3) * 1000L
        }

        photoAdvanceJob = viewModelScope.launch {
            delay(delayMs)
            if (_uiState.value.isPlayingActive) {
                nextSlide()
            }
        }
    }

    private fun enrichCurrentFrameExif() {
        val frame = _uiState.value.currentFrame ?: return
        val itemsToEnrich = when (frame) {
            is SlideFrame.Single -> listOf(frame.item)
            is SlideFrame.DualPortrait -> listOf(frame.left, frame.right)
        }
        viewModelScope.launch(Dispatchers.IO) {
            for (item in itemsToEnrich) {
                if (!item.exifLoaded && item.mediaType == MediaType.PHOTO) {
                    exifExtractor.enrichIfNeeded(item)
                }
            }
        }
    }
}
