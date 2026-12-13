package com.guoares.photoshow.data.connector

import com.guoares.photoshow.data.local.MediaItemEntity
import com.guoares.photoshow.data.local.SelectedFolderEntity
import com.guoares.photoshow.domain.model.RemoteEntry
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

interface MediaConnector {
    val sourceId: String

    suspend fun testConnection(): Result<String>

    suspend fun listDirectory(path: String): Result<List<RemoteEntry>>

    suspend fun scanMedia(
        folders: List<SelectedFolderEntity>,
        onProgress: (scannedCount: Int) -> Unit = {}
    ): Result<List<MediaItemEntity>>

    suspend fun openThumbnailStream(item: MediaItemEntity): StreamHandle? = null

    suspend fun openMediaStream(
        item: MediaItemEntity,
        offset: Long = 0L,
        length: Long = -1L
    ): StreamHandle
}
