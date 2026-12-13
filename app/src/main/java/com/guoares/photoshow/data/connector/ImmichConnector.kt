package com.guoares.photoshow.data.connector

import com.guoares.photoshow.data.local.DataSourceEntity
import com.guoares.photoshow.data.local.MediaItemEntity
import com.guoares.photoshow.data.local.SelectedFolderEntity
import com.guoares.photoshow.domain.model.MediaType
import com.guoares.photoshow.domain.model.RemoteEntry
import com.guoares.photoshow.domain.model.SourceCredentials
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import java.io.IOException
import java.time.Instant

class ImmichConnector(
    private val source: DataSourceEntity,
    private val credentials: SourceCredentials,
    httpClientFactory: HttpClientFactory
) : MediaConnector {

    override val sourceId: String = source.id
    private val client = httpClientFactory.clientFor(source.allowSelfSignedSsl)
    private val json = Json { ignoreUnknownKeys = true }

    private val baseUrl: String by lazy {
        val raw = source.hostOrUrl.trim().trimEnd('/')
        val withScheme = if (raw.startsWith("http://") || raw.startsWith("https://")) raw else {
            val port = source.port?.let { ":$it" }.orEmpty()
            "http://$raw$port"
        }
        withScheme.trimEnd('/')
    }

    private fun authHeaders(): Map<String, String> = mapOf("x-api-key" to credentials.token.trim())

    override suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url("$baseUrl/api/albums")
                .header("x-api-key", credentials.token.trim())
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("Immich 连接失败: HTTP ${resp.code}")
                val albums = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonArray
                "Immich 连接成功，共发现 ${albums.size} 个相册"
            }
        }
    }

    override suspend fun listDirectory(path: String): Result<List<RemoteEntry>> = withContext(Dispatchers.IO) {
        runCatching {
            val clean = path.trim().trim('/')
            if (clean.isEmpty()) {
                val albums = fetchAlbums()
                listOf(
                    RemoteEntry(
                        id = ALL_TIMELINE_ID,
                        name = "全部时间线照片与视频 (最新)",
                        path = ALL_TIMELINE_ID,
                        isDirectory = true
                    )
                ) + albums
            } else if (clean == ALL_TIMELINE_ID) {
                fetchTimelineAssets()
            } else {
                fetchAlbumAssets(clean)
            }
        }
    }

    private fun fetchAlbums(): List<RemoteEntry> {
        val req = Request.Builder()
            .url("$baseUrl/api/albums")
            .header("x-api-key", credentials.token.trim())
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("获取 Immich 相册列表失败: HTTP ${resp.code}")
            val arr = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonArray
            return arr.mapNotNull { el ->
                val obj = el.jsonObject
                val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                val name = obj["albumName"]?.jsonPrimitive?.contentOrNull ?: "未命名相册"
                val count = obj["assetCount"]?.jsonPrimitive?.intOrNull ?: 0
                RemoteEntry(
                    id = id,
                    name = "$name ($count)",
                    path = id,
                    isDirectory = true
                )
            }
        }
    }

    private fun fetchAlbumAssets(albumId: String): List<RemoteEntry> {
        val req = Request.Builder()
            .url("$baseUrl/api/albums/$albumId")
            .header("x-api-key", credentials.token.trim())
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("获取 Immich 相册详情失败: HTTP ${resp.code}")
            val obj = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
            val assets = obj["assets"] as? JsonArray ?: return emptyList()
            return parseAssetEntries(assets)
        }
    }

    private fun fetchTimelineAssets(): List<RemoteEntry> {
        val req = Request.Builder()
            .url("$baseUrl/api/assets?take=300")
            .header("x-api-key", credentials.token.trim())
            .build()
        client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("获取 Immich 资产失败: HTTP ${resp.code}")
            val arr = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonArray
            return parseAssetEntries(arr)
        }
    }

    private fun parseAssetEntries(arr: JsonArray): List<RemoteEntry> {
        return arr.mapNotNull { el ->
            val obj = el.jsonObject
            val id = obj["id"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
            val name = obj["originalFileName"]?.jsonPrimitive?.contentOrNull ?: "$id.jpg"
            val typeStr = obj["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val mediaType = if (typeStr.equals("VIDEO", ignoreCase = true)) MediaType.VIDEO else MediaType.PHOTO
            val createdStr = obj["fileCreatedAt"]?.jsonPrimitive?.contentOrNull
                ?: obj["localDateTime"]?.jsonPrimitive?.contentOrNull
            val modAt = parseIso(createdStr)
            val exif = obj["exifInfo"]?.jsonObject
            val city = exif?.get("city")?.jsonPrimitive?.contentOrNull
            val country = exif?.get("country")?.jsonPrimitive?.contentOrNull
            val loc = listOfNotNull(city, country).filter { it.isNotBlank() }.joinToString(" · ")
            RemoteEntry(
                id = id,
                name = name,
                path = id,
                isDirectory = false,
                modifiedAt = modAt,
                mediaType = mediaType,
                thumbnailUrl = "$baseUrl/api/assets/$id/thumbnail?size=preview",
                extraId = loc.ifBlank { null }
            )
        }
    }

    override suspend fun scanMedia(
        folders: List<SelectedFolderEntity>,
        onProgress: (scannedCount: Int) -> Unit
    ): Result<List<MediaItemEntity>> = withContext(Dispatchers.IO) {
        runCatching {
            val targetIds = if (folders.isEmpty()) listOf(ALL_TIMELINE_ID) else folders.map {
                it.folderId.ifBlank { it.folderPath }.trim('/')
            }
            val collected = LinkedHashMap<String, MediaItemEntity>()
            for (folderId in targetIds) {
                val entries = if (folderId == ALL_TIMELINE_ID || folderId.isEmpty()) {
                    fetchTimelineAssets()
                } else {
                    fetchAlbumAssets(folderId)
                }
                for (entry in entries) {
                    val mediaType = entry.mediaType ?: continue
                    val id = MediaFileFilter.stableId(sourceId, entry.id)
                    collected[id] = MediaItemEntity(
                        id = id,
                        sourceId = sourceId,
                        remoteId = entry.id,
                        remotePath = entry.id,
                        folderPath = folderId,
                        name = entry.name,
                        mediaType = mediaType,
                        mimeType = MediaFileFilter.guessMimeType(entry.name, mediaType),
                        modifiedAt = entry.modifiedAt,
                        takenAt = entry.modifiedAt,
                        thumbnailUrl = entry.thumbnailUrl,
                        locationText = entry.extraId,
                        exifLoaded = !entry.extraId.isNullOrBlank() || entry.modifiedAt > 0L
                    )
                    if (collected.size % 25 == 0) onProgress(collected.size)
                }
            }
            onProgress(collected.size)
            collected.values.toList()
        }
    }

    override suspend fun openThumbnailStream(item: MediaItemEntity): StreamHandle? {
        val url = item.thumbnailUrl ?: "$baseUrl/api/assets/${item.remoteId}/thumbnail?size=preview"
        return runCatching {
            HttpClientFactory.openHttpStream(client = client, url = url, headers = authHeaders())
        }.getOrNull()
    }

    override suspend fun openDisplayImageStream(
        item: MediaItemEntity,
        quality: com.guoares.photoshow.domain.model.PhotoQualityMode
    ): StreamHandle {
        val url = if (quality == com.guoares.photoshow.domain.model.PhotoQualityMode.ORIGINAL || item.mediaType == MediaType.VIDEO) {
            "$baseUrl/api/assets/${item.remoteId}/original"
        } else {
            "$baseUrl/api/assets/${item.remoteId}/thumbnail?size=preview"
        }
        return HttpClientFactory.openHttpStream(
            client = client,
            url = url,
            headers = authHeaders()
        )
    }

    override suspend fun openMediaStream(
        item: MediaItemEntity,
        offset: Long,
        length: Long
    ): StreamHandle {
        val url = if (item.mediaType == MediaType.PHOTO) {
            // Preview size keeps old tablet memory safe while remaining crisp on 1080p/2K screens
            "$baseUrl/api/assets/${item.remoteId}/thumbnail?size=preview"
        } else {
            "$baseUrl/api/assets/${item.remoteId}/original"
        }
        return HttpClientFactory.openHttpStream(
            client = client,
            url = url,
            headers = authHeaders(),
            offset = offset,
            length = length
        )
    }

    private fun parseIso(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        return runCatching { Instant.parse(raw).toEpochMilli() }.getOrDefault(0L)
    }

    companion object {
        private const val ALL_TIMELINE_ID = "__all_timeline__"
    }
}
