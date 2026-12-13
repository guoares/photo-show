package com.guoares.photoshow.data.connector

import com.guoares.photoshow.data.local.MediaItemEntity
import com.guoares.photoshow.data.local.SelectedFolderEntity
import com.guoares.photoshow.domain.model.FilterCombineMode
import com.guoares.photoshow.domain.model.PhotoQualityMode
import com.guoares.photoshow.domain.model.RemoteEntry
import com.guoares.photoshow.domain.model.VideoPlaybackMode
import java.io.Closeable
import java.io.InputStream

class StreamHandle(
    val inputStream: InputStream,
    val contentLength: Long = -1L,
    private val extraCloseable: Closeable? = null
) : Closeable {
    override fun close() {
        runCatching { inputStream.close() }
        runCatching { extraCloseable?.close() }
    }
}

data class RemoteMediaMetadata(
    val takenAtMs: Long = 0L,
    val locationText: String? = null,
    val width: Int = 0,
    val height: Int = 0
)

data class MediaScanFilter(
    val startDateMs: Long? = null,
    val endDateMs: Long? = null,
    val combineMode: FilterCombineMode = FilterCombineMode.INTERSECT_DIMENSIONS,
    val peopleMatchAll: Boolean = false,
    val photosOnly: Boolean = false
)

/**
 * Unified read-only connector contract for all NAS, cloud storage, self-hosted photo servers,
 * and local directories.
 *
 * MANDATORY INVARIANT: Implementations must remain strictly read-only at all times and must never
 * create, modify, rename, move, upload, or delete any file or metadata on a data source.
 */
interface MediaConnector {
    val sourceId: String

    suspend fun testConnection(): Result<String>

    suspend fun listDirectory(path: String): Result<List<RemoteEntry>>

    suspend fun scanMedia(
        folders: List<SelectedFolderEntity>,
        onProgress: (scannedCount: Int) -> Unit = {}
    ): Result<List<MediaItemEntity>>

    suspend fun scanMedia(
        folders: List<SelectedFolderEntity>,
        filter: MediaScanFilter,
        onProgress: (scannedCount: Int) -> Unit = {}
    ): Result<List<MediaItemEntity>> = scanMedia(folders, onProgress)

    suspend fun openThumbnailStream(item: MediaItemEntity): StreamHandle? = null

    suspend fun openDisplayImageStream(
        item: MediaItemEntity,
        quality: PhotoQualityMode
    ): StreamHandle {
        if (quality == PhotoQualityMode.DATA_SAVER_PROXY) {
            openThumbnailStream(item)?.let { return it }
        }
        return openMediaStream(item, offset = 0L, length = -1L)
    }

    suspend fun openVideoPlaybackStream(
        item: MediaItemEntity,
        offset: Long = 0L,
        length: Long = -1L,
        videoMode: VideoPlaybackMode
    ): StreamHandle = openMediaStream(item, offset = offset, length = length)

    suspend fun fetchLightweightMetadata(item: MediaItemEntity): RemoteMediaMetadata? = null

    suspend fun openMediaStream(
        item: MediaItemEntity,
        offset: Long = 0L,
        length: Long = -1L
    ): StreamHandle
}
