package com.guoares.photoshow.media

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import com.guoares.photoshow.data.connector.ConnectorRegistry
import com.guoares.photoshow.data.connector.StreamHandle
import com.guoares.photoshow.data.local.MediaItemDao
import com.guoares.photoshow.data.local.SettingsRepository
import com.guoares.photoshow.domain.model.VideoPlaybackMode
import kotlinx.coroutines.runBlocking
import java.io.IOException

@OptIn(UnstableApi::class)
class ConnectorMedia3DataSource(
    private val mediaItemDao: MediaItemDao,
    private val connectorRegistry: ConnectorRegistry,
    private val settingsRepository: SettingsRepository
) : BaseDataSource(/* isNetwork = */ true) {

    private var currentUri: Uri? = null
    private var streamHandle: StreamHandle? = null
    private var bytesRemaining: Long = C.LENGTH_UNSET.toLong()
    private var opened = false

    override fun open(dataSpec: DataSpec): Long {
        val uri = dataSpec.uri
        currentUri = uri
        transferInitializing(dataSpec)

        val itemId = uri.lastPathSegment
            ?: throw IOException("Invalid PhotoShow media URI: $uri")

        val result = runBlocking {
            val item = mediaItemDao.getById(itemId)
                ?: throw IOException("Media item not found: $itemId")
            val connector = connectorRegistry.getConnector(item.sourceId)
                ?: throw IOException("Connector not found: ${item.sourceId}")
            val videoMode = runCatching { settingsRepository.getCurrent().videoPlaybackMode }
                .getOrDefault(VideoPlaybackMode.TRANSCODE_FIRST)
            val handle = connector.openVideoPlaybackStream(
                item = item,
                offset = dataSpec.position,
                length = if (dataSpec.length == C.LENGTH_UNSET.toLong()) -1L else dataSpec.length,
                videoMode = videoMode
            )
            Triple(item, handle, videoMode)
        }

        val item = result.first
        val handle = result.second
        val videoMode = result.third
        streamHandle = handle

        bytesRemaining = when {
            dataSpec.length != C.LENGTH_UNSET.toLong() -> dataSpec.length
            handle.contentLength >= 0L -> handle.contentLength
            videoMode == VideoPlaybackMode.ORIGINAL && item.sizeBytes > dataSpec.position -> {
                item.sizeBytes - dataSpec.position
            }
            else -> C.LENGTH_UNSET.toLong()
        }

        opened = true
        transferStarted(dataSpec)
        return bytesRemaining
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val handle = streamHandle ?: return C.RESULT_END_OF_INPUT

        val toRead = if (bytesRemaining == C.LENGTH_UNSET.toLong()) {
            length
        } else {
            minOf(length.toLong(), bytesRemaining).toInt()
        }
        val readCount = handle.inputStream.read(buffer, offset, toRead)
        if (readCount == -1) return C.RESULT_END_OF_INPUT
        if (bytesRemaining != C.LENGTH_UNSET.toLong()) {
            bytesRemaining -= readCount
        }
        bytesTransferred(readCount)
        return readCount
    }

    override fun getUri(): Uri? = currentUri

    override fun close() {
        currentUri = null
        try {
            streamHandle?.close()
        } finally {
            streamHandle = null
            if (opened) {
                opened = false
                transferEnded()
            }
        }
    }

    class Factory(
        private val mediaItemDao: MediaItemDao,
        private val connectorRegistry: ConnectorRegistry,
        private val settingsRepository: SettingsRepository
    ) : DataSource.Factory {
        override fun createDataSource(): DataSource =
            ConnectorMedia3DataSource(mediaItemDao, connectorRegistry, settingsRepository)
    }

    companion object {
        fun buildMediaUri(sourceId: String, itemId: String): Uri =
            Uri.parse("photoshow://media/$sourceId/$itemId")
    }
}
