package com.guoares.photoshow.media

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.os.Build
import coil.ImageLoader
import coil.decode.DataSource
import coil.decode.ImageSource
import coil.disk.DiskCache
import coil.fetch.FetchResult
import coil.fetch.Fetcher
import coil.fetch.SourceResult
import coil.key.Keyer
import coil.memory.MemoryCache
import coil.request.Options
import com.guoares.photoshow.data.connector.ConnectorRegistry
import com.guoares.photoshow.data.connector.LocalFolderConnector
import com.guoares.photoshow.data.connector.StreamHandle
import com.guoares.photoshow.data.local.MediaItemEntity
import com.guoares.photoshow.domain.model.MediaType
import com.guoares.photoshow.domain.model.PhotoQualityMode
import okio.buffer
import okio.source
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.FilterInputStream

data class MediaImageRequest(
    val item: MediaItemEntity,
    val preferThumbnail: Boolean = false,
    val photoQuality: PhotoQualityMode = PhotoQualityMode.BALANCED_HD
)

class MediaImageKeyer : Keyer<MediaImageRequest> {
    override fun key(data: MediaImageRequest, options: Options): String {
        val mode = if (data.preferThumbnail) "thumb" else "disp_${data.photoQuality.name}"
        return "media_${data.item.id}_${data.item.modifiedAt}_$mode"
    }
}

class ConnectorCoilFetcher(
    private val request: MediaImageRequest,
    private val options: Options,
    private val connectorRegistry: ConnectorRegistry
) : Fetcher {

    override suspend fun fetch(): FetchResult? {
        val item = request.item
        val connector = connectorRegistry.getConnector(item.sourceId) ?: return null

        var handle: StreamHandle? = null
        if (request.preferThumbnail) {
            handle = connector.openThumbnailStream(item)
            if (handle == null && item.mediaType == MediaType.VIDEO) {
                if (connector is LocalFolderConnector) {
                    val videoThumbBytes = extractLocalVideoThumb(item.remotePath)
                    if (videoThumbBytes != null) {
                        val src = ByteArrayInputStream(videoThumbBytes).source().buffer()
                        return SourceResult(
                            source = ImageSource(src, options.context),
                            mimeType = "image/jpeg",
                            dataSource = DataSource.DISK
                        )
                    }
                }
                return null
            }
        }

        if (handle == null) {
            if (item.mediaType == MediaType.VIDEO) return null
            handle = connector.openDisplayImageStream(item, request.photoQuality)
        }

        val stream = object : FilterInputStream(handle.inputStream) {
            override fun close() {
                handle.close()
            }
        }
        return SourceResult(
            source = ImageSource(stream.source().buffer(), options.context),
            mimeType = item.mimeType.ifBlank { null },
            dataSource = DataSource.NETWORK
        )
    }

    private fun extractLocalVideoThumb(path: String): ByteArray? = runCatching {
        val retriever = MediaMetadataRetriever()
        try {
            retriever.setDataSource(path)
            val bmp = retriever.getFrameAtTime(1_000_000L, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                ?: return null
            val out = ByteArrayOutputStream()
            bmp.compress(Bitmap.CompressFormat.JPEG, 80, out)
            bmp.recycle()
            out.toByteArray()
        } finally {
            runCatching { retriever.release() }
        }
    }.getOrNull()

    class Factory(
        private val connectorRegistry: ConnectorRegistry
    ) : Fetcher.Factory<MediaImageRequest> {
        override fun create(
            data: MediaImageRequest,
            options: Options,
            imageLoader: ImageLoader
        ): Fetcher = ConnectorCoilFetcher(data, options, connectorRegistry)
    }
}

object PhotoShowImageLoaderFactory {
    fun create(
        context: Context,
        connectorRegistry: ConnectorRegistry
    ): ImageLoader {
        val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
        val isLowRam = am?.isLowRamDevice == true
        val memFraction = if (isLowRam) 0.12 else 0.18

        return ImageLoader.Builder(context)
            .components {
                add(MediaImageKeyer())
                add(ConnectorCoilFetcher.Factory(connectorRegistry))
            }
            .memoryCache {
                MemoryCache.Builder(context)
                    .maxSizePercent(memFraction)
                    .build()
            }
            .diskCache {
                DiskCache.Builder()
                    .directory(context.cacheDir.resolve("image_cache"))
                    .maxSizeBytes(250L * 1024L * 1024L)
                    .build()
            }
            // Hardware bitmaps on Android 8.0-8.1 cannot be software-sampled for StackBlur
            .allowHardware(Build.VERSION.SDK_INT >= Build.VERSION_CODES.P)
            .crossfade(false)
            .build()
    }
}
