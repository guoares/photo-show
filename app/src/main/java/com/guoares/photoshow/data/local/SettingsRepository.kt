package com.guoares.photoshow.data.local

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.doublePreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.guoares.photoshow.domain.model.ClockPosition
import com.guoares.photoshow.domain.model.FilterCombineMode
import com.guoares.photoshow.domain.model.NightSleepMode
import com.guoares.photoshow.domain.model.PhotoQualityMode
import com.guoares.photoshow.domain.model.PortraitDisplayMode
import com.guoares.photoshow.domain.model.SlideshowOrder
import com.guoares.photoshow.domain.model.SlideshowSettings
import com.guoares.photoshow.domain.model.VideoPlaybackMode
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map

private val Context.settingsDataStore: DataStore<Preferences> by preferencesDataStore(name = "photoshow_settings")

class SettingsRepository(private val context: Context) {

    val settingsFlow: Flow<SlideshowSettings> = context.settingsDataStore.data.map { prefs ->
        SlideshowSettings(
            intervalSeconds = prefs[KEY_INTERVAL] ?: 12,
            order = enumValueOrDefault(prefs[KEY_ORDER], SlideshowOrder.SHUFFLE),
            kenBurnsEnabled = prefs[KEY_KEN_BURNS] ?: true,
            portraitMode = enumValueOrDefault(prefs[KEY_PORTRAIT_MODE], PortraitDisplayMode.BLUR_AMBIENT),
            photoQualityMode = enumValueOrDefault(prefs[KEY_PHOTO_QUALITY], PhotoQualityMode.BALANCED_HD),
            videoPlaybackMode = enumValueOrDefault(prefs[KEY_VIDEO_PLAYBACK_MODE], VideoPlaybackMode.TRANSCODE_FIRST),
            videoMuted = prefs[KEY_VIDEO_MUTED] ?: false,
            maxVideoSeconds = prefs[KEY_MAX_VIDEO_SECONDS] ?: 180,
            filterStartDate = prefs[KEY_FILTER_START_DATE] ?: "",
            filterEndDate = prefs[KEY_FILTER_END_DATE] ?: "",
            filterCombineMode = enumValueOrDefault(prefs[KEY_FILTER_COMBINE_MODE], FilterCombineMode.INTERSECT_DIMENSIONS),
            filterPeopleMatchAll = prefs[KEY_FILTER_PEOPLE_MATCH_ALL] ?: false,
            keepScreenOn = prefs[KEY_KEEP_SCREEN_ON] ?: true,
            clockPosition = enumValueOrDefault(prefs[KEY_CLOCK_POS], ClockPosition.TOP_RIGHT),
            use24HourClock = prefs[KEY_24H_CLOCK] ?: true,
            showLunarDate = prefs[KEY_LUNAR_DATE] ?: true,
            showWeather = prefs[KEY_SHOW_WEATHER] ?: true,
            weatherCity = prefs[KEY_WEATHER_CITY] ?: "北京",
            weatherLat = prefs[KEY_WEATHER_LAT] ?: 39.9042,
            weatherLon = prefs[KEY_WEATHER_LON] ?: 116.4074,
            showExifInfo = prefs[KEY_SHOW_EXIF] ?: true,
            nightScheduleEnabled = prefs[KEY_NIGHT_ENABLED] ?: false,
            sleepHour = prefs[KEY_SLEEP_HOUR] ?: 23,
            sleepMinute = prefs[KEY_SLEEP_MINUTE] ?: 0,
            wakeHour = prefs[KEY_WAKE_HOUR] ?: 7,
            wakeMinute = prefs[KEY_WAKE_MINUTE] ?: 0,
            nightSleepMode = enumValueOrDefault(prefs[KEY_NIGHT_MODE], NightSleepMode.DIM_BLACK_OVERLAY),
            showNightClock = prefs[KEY_SHOW_NIGHT_CLOCK] ?: true,
            autoStartOnBoot = prefs[KEY_AUTO_BOOT] ?: false,
            autoRefreshHours = prefs[KEY_AUTO_REFRESH_HOURS] ?: 6
        )
    }

    suspend fun getCurrent(): SlideshowSettings = settingsFlow.first()

    suspend fun update(transform: (SlideshowSettings) -> SlideshowSettings) {
        val next = transform(getCurrent())
        context.settingsDataStore.edit { prefs ->
            prefs[KEY_INTERVAL] = next.intervalSeconds
            prefs[KEY_ORDER] = next.order.name
            prefs[KEY_KEN_BURNS] = next.kenBurnsEnabled
            prefs[KEY_PORTRAIT_MODE] = next.portraitMode.name
            prefs[KEY_PHOTO_QUALITY] = next.photoQualityMode.name
            prefs[KEY_VIDEO_PLAYBACK_MODE] = next.videoPlaybackMode.name
            prefs[KEY_VIDEO_MUTED] = next.videoMuted
            prefs[KEY_MAX_VIDEO_SECONDS] = next.maxVideoSeconds
            prefs[KEY_FILTER_START_DATE] = next.filterStartDate.trim()
            prefs[KEY_FILTER_END_DATE] = next.filterEndDate.trim()
            prefs[KEY_FILTER_COMBINE_MODE] = next.filterCombineMode.name
            prefs[KEY_FILTER_PEOPLE_MATCH_ALL] = next.filterPeopleMatchAll
            prefs[KEY_KEEP_SCREEN_ON] = next.keepScreenOn
            prefs[KEY_CLOCK_POS] = next.clockPosition.name
            prefs[KEY_24H_CLOCK] = next.use24HourClock
            prefs[KEY_LUNAR_DATE] = next.showLunarDate
            prefs[KEY_SHOW_WEATHER] = next.showWeather
            prefs[KEY_WEATHER_CITY] = next.weatherCity
            prefs[KEY_WEATHER_LAT] = next.weatherLat
            prefs[KEY_WEATHER_LON] = next.weatherLon
            prefs[KEY_SHOW_EXIF] = next.showExifInfo
            prefs[KEY_NIGHT_ENABLED] = next.nightScheduleEnabled
            prefs[KEY_SLEEP_HOUR] = next.sleepHour
            prefs[KEY_SLEEP_MINUTE] = next.sleepMinute
            prefs[KEY_WAKE_HOUR] = next.wakeHour
            prefs[KEY_WAKE_MINUTE] = next.wakeMinute
            prefs[KEY_NIGHT_MODE] = next.nightSleepMode.name
            prefs[KEY_SHOW_NIGHT_CLOCK] = next.showNightClock
            prefs[KEY_AUTO_BOOT] = next.autoStartOnBoot
            prefs[KEY_AUTO_REFRESH_HOURS] = next.autoRefreshHours
        }
    }

    private inline fun <reified T : Enum<T>> enumValueOrDefault(raw: String?, default: T): T {
        if (raw.isNullOrBlank()) return default
        return runCatching { enumValueOf<T>(raw) }.getOrDefault(default)
    }

    companion object {
        private val KEY_INTERVAL = intPreferencesKey("interval_seconds")
        private val KEY_ORDER = stringPreferencesKey("slideshow_order")
        private val KEY_KEN_BURNS = booleanPreferencesKey("ken_burns_enabled")
        private val KEY_PORTRAIT_MODE = stringPreferencesKey("portrait_mode")
        private val KEY_PHOTO_QUALITY = stringPreferencesKey("photo_quality_mode")
        private val KEY_VIDEO_PLAYBACK_MODE = stringPreferencesKey("video_playback_mode")
        private val KEY_VIDEO_MUTED = booleanPreferencesKey("video_muted")
        private val KEY_MAX_VIDEO_SECONDS = intPreferencesKey("max_video_seconds")
        private val KEY_FILTER_START_DATE = stringPreferencesKey("filter_start_date")
        private val KEY_FILTER_END_DATE = stringPreferencesKey("filter_end_date")
        private val KEY_FILTER_COMBINE_MODE = stringPreferencesKey("filter_combine_mode")
        private val KEY_FILTER_PEOPLE_MATCH_ALL = booleanPreferencesKey("filter_people_match_all")
        private val KEY_KEEP_SCREEN_ON = booleanPreferencesKey("keep_screen_on")
        private val KEY_CLOCK_POS = stringPreferencesKey("clock_position")
        private val KEY_24H_CLOCK = booleanPreferencesKey("use_24h_clock")
        private val KEY_LUNAR_DATE = booleanPreferencesKey("show_lunar_date")
        private val KEY_SHOW_WEATHER = booleanPreferencesKey("show_weather")
        private val KEY_WEATHER_CITY = stringPreferencesKey("weather_city")
        private val KEY_WEATHER_LAT = doublePreferencesKey("weather_lat")
        private val KEY_WEATHER_LON = doublePreferencesKey("weather_lon")
        private val KEY_SHOW_EXIF = booleanPreferencesKey("show_exif")
        private val KEY_NIGHT_ENABLED = booleanPreferencesKey("night_schedule_enabled")
        private val KEY_SLEEP_HOUR = intPreferencesKey("sleep_hour")
        private val KEY_SLEEP_MINUTE = intPreferencesKey("sleep_minute")
        private val KEY_WAKE_HOUR = intPreferencesKey("wake_hour")
        private val KEY_WAKE_MINUTE = intPreferencesKey("wake_minute")
        private val KEY_NIGHT_MODE = stringPreferencesKey("night_sleep_mode")
        private val KEY_SHOW_NIGHT_CLOCK = booleanPreferencesKey("show_night_clock")
        private val KEY_AUTO_BOOT = booleanPreferencesKey("auto_start_on_boot")
        private val KEY_AUTO_REFRESH_HOURS = intPreferencesKey("auto_refresh_hours")
    }
}
