package com.guoares.photoshow.data.repository

import com.guoares.photoshow.data.connector.ConnectorRegistry
import com.guoares.photoshow.data.connector.MediaScanFilter
import com.guoares.photoshow.data.local.DataSourceDao
import com.guoares.photoshow.data.local.MediaItemDao
import com.guoares.photoshow.data.local.SelectedFolderDao
import com.guoares.photoshow.data.local.SettingsRepository
import com.guoares.photoshow.domain.model.VideoPlaybackMode
import com.guoares.photoshow.util.MediaDateFilterUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MediaSyncRepository(
    private val dataSourceDao: DataSourceDao,
    private val selectedFolderDao: SelectedFolderDao,
    private val mediaItemDao: MediaItemDao,
    private val connectorRegistry: ConnectorRegistry,
    private val settingsRepository: SettingsRepository
) {
    suspend fun syncSource(
        sourceId: String,
        onProgress: (Int) -> Unit = {}
    ): Result<Int> = withContext(Dispatchers.IO) {
        val source = dataSourceDao.getById(sourceId)
            ?: return@withContext Result.failure(IllegalStateException("数据源不存在"))
        val connector = connectorRegistry.getOrCreate(source)
        val folders = selectedFolderDao.getBySource(sourceId)
        val settings = settingsRepository.getCurrent()
        val (startMs, endMs) = MediaDateFilterUtil.normalizeRangeMs(
            settings.filterStartDate,
            settings.filterEndDate
        )
        val filter = MediaScanFilter(
            startDateMs = startMs,
            endDateMs = endMs,
            combineMode = settings.filterCombineMode,
            peopleMatchAll = settings.filterPeopleMatchAll,
            photosOnly = settings.videoPlaybackMode == VideoPlaybackMode.SKIP_VIDEOS
        )

        val scanResult = connector.scanMedia(folders, filter, onProgress)
        scanResult.map { scanned ->
            val existingById = mediaItemDao.getBySource(sourceId).associateBy { it.id }
            val merged = scanned.map { item ->
                val old = existingById[item.id]
                if (old != null) {
                    item.copy(
                        isFavorite = old.isFavorite,
                        isExcluded = old.isExcluded,
                        width = if (old.width > 0) old.width else item.width,
                        height = if (old.height > 0) old.height else item.height,
                        takenAt = if (old.takenAt > 0L) old.takenAt else item.takenAt,
                        locationText = old.locationText ?: item.locationText,
                        exifLoaded = old.exifLoaded || item.exifLoaded
                    )
                } else {
                    item
                }
            }
            mediaItemDao.deleteBySource(sourceId)
            if (merged.isNotEmpty()) {
                merged.chunked(250).forEach { chunk ->
                    mediaItemDao.upsertAll(chunk)
                }
            }
            dataSourceDao.updateSyncStats(sourceId, System.currentTimeMillis(), merged.size)
            merged.size
        }
    }

    suspend fun syncAllEnabled(): Map<String, Result<Int>> = withContext(Dispatchers.IO) {
        val activeSource = dataSourceDao.getActiveSource() ?: return@withContext emptyMap()
        mapOf(activeSource.id to syncSource(activeSource.id))
    }
}
