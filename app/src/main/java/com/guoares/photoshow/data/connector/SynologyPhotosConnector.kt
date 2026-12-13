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
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException

class SynologyPhotosConnector(
    private val source: DataSourceEntity,
    private val credentials: SourceCredentials,
    httpClientFactory: HttpClientFactory
) : MediaConnector {

    override val sourceId: String = source.id
    private val client = httpClientFactory.clientFor(source.allowSelfSignedSsl)
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var sid: String? = null

    private val baseUrl: String by lazy {
        val raw = source.hostOrUrl.trim().trimEnd('/')
        if (raw.startsWith("http://") || raw.startsWith("https://")) raw else {
            val port = source.port ?: 5000
            "http://$raw:$port"
        }
    }

    private fun ensureSid(): String {
        sid?.let { return it }
        synchronized(this) {
            sid?.let { return it }
            val url = "$baseUrl/webapi/auth.cgi".toHttpUrl().newBuilder()
                .addQueryParameter("api", "SYNO.API.Auth")
                .addQueryParameter("version", "6")
                .addQueryParameter("method", "login")
                .addQueryParameter("account", credentials.username.trim())
                .addQueryParameter("passwd", credentials.password)
                .addQueryParameter("session", "Foto")
                .addQueryParameter("format", "sid")
                .build()
            client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("群晖登录失败: HTTP ${resp.code}")
                val obj = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                if (obj["success"]?.jsonPrimitive?.booleanOrNull != true) {
                    val code = obj["error"]?.jsonObject?.get("code")?.jsonPrimitive?.contentOrNull
                    throw IOException("群晖认证错误 (code=$code)，请检查账号密码或两步验证")
                }
                val newSid = obj["data"]?.jsonObject?.get("sid")?.jsonPrimitive?.contentOrNull
                    ?: throw IOException("群晖未返回 SID")
                sid = newSid
                return newSid
            }
        }
    }

    private fun queryEntry(params: Map<String, String>, retryOnAuth: Boolean = true): JsonObject {
        val currentSid = ensureSid()
        val urlBuilder = "$baseUrl/webapi/entry.cgi".toHttpUrl().newBuilder()
        params.forEach { (k, v) -> urlBuilder.addQueryParameter(k, v) }
        urlBuilder.addQueryParameter("_sid", currentSid)

        client.newCall(Request.Builder().url(urlBuilder.build()).build()).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("Synology Photos 请求失败: HTTP ${resp.code}")
            val obj = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
            if (obj["success"]?.jsonPrimitive?.booleanOrNull != true) {
                val errCode = obj["error"]?.jsonObject?.get("code")?.jsonPrimitive?.contentOrNull
                if ((errCode == "119" || errCode == "106") && retryOnAuth) {
                    sid = null
                    return queryEntry(params, retryOnAuth = false)
                }
                throw IOException("Synology Photos 错误: code=$errCode")
            }
            return obj
        }
    }

    override suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val entries = listFolder("0")
            "Synology Photos 连接成功，根目录共 ${entries.size} 个项目"
        }
    }

    override suspend fun listDirectory(path: String): Result<List<RemoteEntry>> = withContext(Dispatchers.IO) {
        runCatching {
            val folderId = path.trim().trim('/').ifBlank { "0" }
            listFolder(folderId)
        }
    }

    private fun listFolder(folderId: String): List<RemoteEntry> {
        val out = mutableListOf<RemoteEntry>()

        val foldersResp = queryEntry(
            mapOf(
                "api" to "SYNO.Foto.Browse.Folder",
                "version" to "2",
                "method" to "list",
                "id" to folderId,
                "offset" to "0",
                "limit" to "200"
            )
        )
        val folderList = foldersResp["data"]?.jsonObject?.get("list") as? JsonArray
        folderList?.forEach { el ->
            val f = el.jsonObject
            val id = f["id"]?.jsonPrimitive?.contentOrNull ?: return@forEach
            val rawName = f["name"]?.jsonPrimitive?.contentOrNull ?: "目录 $id"
            val name = rawName.substringAfterLast('/').ifBlank { rawName }
            if (MediaFileFilter.isIgnoredName(name)) return@forEach
            out += RemoteEntry(
                id = id,
                name = name,
                path = id,
                isDirectory = true
            )
        }

        val itemsResp = queryEntry(
            mapOf(
                "api" to "SYNO.Foto.Browse.Item",
                "version" to "2",
                "method" to "list",
                "folder_id" to folderId,
                "offset" to "0",
                "limit" to "300",
                "additional" to "[\"thumbnail\"]"
            )
        )
        val itemList = itemsResp["data"]?.jsonObject?.get("list") as? JsonArray
        itemList?.forEach { el ->
            val item = el.jsonObject
            val id = item["id"]?.jsonPrimitive?.contentOrNull ?: return@forEach
            val name = item["filename"]?.jsonPrimitive?.contentOrNull ?: return@forEach
            val typeStr = item["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val mediaType = if (typeStr == "video") MediaType.VIDEO else MediaFileFilter.detectMediaType(name) ?: return@forEach
            val size = item["filesize"]?.jsonPrimitive?.longOrNull ?: 0L
            val timeSec = item["time"]?.jsonPrimitive?.longOrNull ?: 0L
            val cacheKey = item["additional"]?.jsonObject
                ?.get("thumbnail")?.jsonObject
                ?.get("cache_key")?.jsonPrimitive?.contentOrNull.orEmpty()
            out += RemoteEntry(
                id = id,
                name = name,
                path = id,
                isDirectory = false,
                size = size,
                modifiedAt = timeSec * 1000L,
                mediaType = mediaType,
                extraId = cacheKey
            )
        }

        return out
    }

    override suspend fun scanMedia(
        folders: List<SelectedFolderEntity>,
        onProgress: (scannedCount: Int) -> Unit
    ): Result<List<MediaItemEntity>> = withContext(Dispatchers.IO) {
        runCatching {
            val targetFolders = if (folders.isEmpty()) {
                listOf(
                    SelectedFolderEntity(
                        id = "${sourceId}_root",
                        sourceId = sourceId,
                        folderPath = "0",
                        folderId = "0",
                        displayName = source.name,
                        includeSubfolders = true
                    )
                )
            } else {
                folders
            }
            val collected = LinkedHashMap<String, MediaItemEntity>()
            val visited = HashSet<String>()
            val queue = ArrayDeque<Pair<String, Boolean>>()
            targetFolders.forEach {
                val fid = it.folderId.ifBlank { it.folderPath }.trim('/').ifBlank { "0" }
                queue += fid to it.includeSubfolders
            }

            while (queue.isNotEmpty()) {
                val (fid, recursive) = queue.removeFirst()
                if (!visited.add(fid)) continue
                val entries = runCatching { listFolder(fid) }.getOrDefault(emptyList())
                for (entry in entries) {
                    if (entry.isDirectory) {
                        if (recursive) queue += entry.id to true
                    } else if (entry.mediaType != null) {
                        val id = MediaFileFilter.stableId(sourceId, entry.id)
                        collected[id] = MediaItemEntity(
                            id = id,
                            sourceId = sourceId,
                            remoteId = entry.id,
                            remotePath = entry.name,
                            folderPath = fid,
                            name = entry.name,
                            mediaType = entry.mediaType,
                            mimeType = MediaFileFilter.guessMimeType(entry.name, entry.mediaType),
                            sizeBytes = entry.size,
                            modifiedAt = entry.modifiedAt,
                            takenAt = entry.modifiedAt,
                            extraMeta = entry.extraId.orEmpty()
                        )
                        if (collected.size % 25 == 0) onProgress(collected.size)
                    }
                }
            }
            onProgress(collected.size)
            collected.values.toList()
        }
    }

    override suspend fun openThumbnailStream(item: MediaItemEntity): StreamHandle? {
        val currentSid = runCatching { ensureSid() }.getOrNull() ?: return null
        val url = buildThumbnailUrl(item.remoteId, item.extraMeta, "m", currentSid)
        return runCatching {
            HttpClientFactory.openHttpStream(client = client, url = url)
        }.getOrNull()
    }

    override suspend fun openDisplayImageStream(
        item: MediaItemEntity,
        quality: com.guoares.photoshow.domain.model.PhotoQualityMode
    ): StreamHandle {
        val currentSid = ensureSid()
        if (item.mediaType == MediaType.VIDEO || quality == com.guoares.photoshow.domain.model.PhotoQualityMode.ORIGINAL) {
            val url = "$baseUrl/webapi/entry.cgi".toHttpUrl().newBuilder()
                .addQueryParameter("api", "SYNO.Foto.Download")
                .addQueryParameter("version", "2")
                .addQueryParameter("method", "download")
                .addQueryParameter("item_id", "[${item.remoteId}]")
                .addQueryParameter("_sid", currentSid)
                .build()
                .toString()
            return HttpClientFactory.openHttpStream(client = client, url = url)
        }
        if (quality == com.guoares.photoshow.domain.model.PhotoQualityMode.DATA_SAVER_PROXY) {
            val mUrl = buildThumbnailUrl(item.remoteId, item.extraMeta, "m", currentSid)
            runCatching { return HttpClientFactory.openHttpStream(client = client, url = mUrl) }
        }
        val xlUrl = buildThumbnailUrl(item.remoteId, item.extraMeta, "xl", currentSid)
        return HttpClientFactory.openHttpStream(client = client, url = xlUrl)
    }

    override suspend fun openMediaStream(
        item: MediaItemEntity,
        offset: Long,
        length: Long
    ): StreamHandle {
        val currentSid = ensureSid()
        val url = if (item.mediaType == MediaType.PHOTO) {
            buildThumbnailUrl(item.remoteId, item.extraMeta, "xl", currentSid)
        } else {
            "$baseUrl/webapi/entry.cgi".toHttpUrl().newBuilder()
                .addQueryParameter("api", "SYNO.Foto.Download")
                .addQueryParameter("version", "2")
                .addQueryParameter("method", "download")
                .addQueryParameter("item_id", "[${item.remoteId}]")
                .addQueryParameter("_sid", currentSid)
                .build()
                .toString()
        }
        return HttpClientFactory.openHttpStream(
            client = client,
            url = url,
            offset = offset,
            length = length
        )
    }

    private fun buildThumbnailUrl(itemId: String, cacheKey: String, size: String, sidValue: String): String {
        val builder = "$baseUrl/webapi/entry.cgi".toHttpUrl().newBuilder()
            .addQueryParameter("api", "SYNO.Foto.Thumbnail")
            .addQueryParameter("version", "2")
            .addQueryParameter("method", "get")
            .addQueryParameter("mode", "download")
            .addQueryParameter("id", itemId)
            .addQueryParameter("type", "unit")
            .addQueryParameter("size", size)
            .addQueryParameter("_sid", sidValue)
        if (cacheKey.isNotBlank()) {
            builder.addQueryParameter("cache_key", cacheKey)
        }
        return builder.build().toString()
    }
}
