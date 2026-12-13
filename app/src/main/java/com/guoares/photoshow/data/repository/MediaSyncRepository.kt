package com.guoares.photoshow.data.repository

import com.guoares.photoshow.data.connector.ConnectorRegistry
import com.guoares.photoshow.data.local.DataSourceDao
import com.guoares.photoshow.data.local.MediaItemDao
import com.guoares.photoshow.data.local.MediaItemEntity
import com.guoares.photoshow.data.local.SelectedFolderDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MediaSyncRepository(
    private val dataSourceDao: DataSourceDao,
    private val selectedFolderDao: SelectedFolderDao,
    private val mediaItemDao: MediaItemDao,
    private val connectorRegistry: ConnectorRegistry
) {
    suspend fun syncSource(
        sourceId: String,
        onProgress: (Int) -> Unit = {}
    ): Result<Int> = withContext(Dispatchers.IO) {
        val source = dataSourceDao.getById(sourceId)
            ?: return@withContext Result.failure(IllegalStateException("数据源不存在"))
        val connector = connectorRegistry.getOrCreate(source)
        val folders = selectedFolderDao.getBySource(sourceId)

        val scanResult = connector.scanMedia(folders, onProgress)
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
        val sources = dataSourceDao.getAll().filter { it.enabled }
        val results = LinkedHashMap<String, Result<Int>>()
        for (src in sources) {
            results[src.id] = syncSource(src.id)
        }
        results
    }
}
