package com.guoares.photoshow.data.connector

import com.guoares.photoshow.data.local.DataSourceEntity
import com.guoares.photoshow.data.local.MediaItemEntity
import com.guoares.photoshow.data.local.SelectedFolderEntity
import com.guoares.photoshow.domain.model.RemoteEntry
import com.guoares.photoshow.domain.model.SourceCredentials
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.time.Instant

class AliyunDriveConnector(
    private val source: DataSourceEntity,
    private var credentials: SourceCredentials,
    httpClientFactory: HttpClientFactory,
    private val onCredentialsUpdated: (SourceCredentials) -> Unit = {}
) : MediaConnector {

    override val sourceId: String = source.id
    private val client = httpClientFactory.clientFor(source.allowSelfSignedSsl)
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var cachedDriveId: String? = null

    private fun ensureAccessToken(forceRefresh: Boolean = false): String {
        val currentToken = credentials.token.trim()
        if (!forceRefresh && currentToken.isNotBlank()) return currentToken

        val refresh = credentials.refreshToken.trim()
        if (refresh.isBlank()) {
            throw IOException("请填写阿里云盘开放平台 AccessToken 或 RefreshToken")
        }
        val body = buildJsonObject {
            put("grant_type", "refresh_token")
            put("refresh_token", refresh)
            if (credentials.clientId.isNotBlank()) put("client_id", credentials.clientId.trim())
            if (credentials.clientSecret.isNotBlank()) put("client_secret", credentials.clientSecret.trim())
        }.toString()

        val req = Request.Builder()
            .url("https://openapi.alipan.com/oauth/access_token")
            .post(body.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("阿里云盘刷新 Token 失败: HTTP ${resp.code} ${raw.take(150)}")
            }
            val obj = json.parseToJsonElement(raw).jsonObject
            val newAccess = obj["access_token"]?.jsonPrimitive?.contentOrNull
                ?: throw IOException("阿里云盘未返回 access_token")
            val newRefresh = obj["refresh_token"]?.jsonPrimitive?.contentOrNull ?: refresh
            credentials = credentials.copy(token = newAccess, refreshToken = newRefresh)
            onCredentialsUpdated(credentials)
            return newAccess
        }
    }

    private fun postApi(path: String, payload: JsonObject, retryRefresh: Boolean = true): JsonObject {
        val token = ensureAccessToken(forceRefresh = false)
        val req = Request.Builder()
            .url("https://openapi.alipan.com$path")
            .header("Authorization", "Bearer $token")
            .post(payload.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (resp.code == 401 && retryRefresh && credentials.refreshToken.isNotBlank()) {
                ensureAccessToken(forceRefresh = true)
                return postApi(path, payload, retryRefresh = false)
            }
            if (!resp.isSuccessful) {
                throw IOException("阿里云盘请求失败: HTTP ${resp.code} ${raw.take(180)}")
            }
            return json.parseToJsonElement(raw).jsonObject
        }
    }

    private fun ensureDriveId(): String {
        cachedDriveId?.let { return it }
        val info = postApi("/adrive/v1.0/user/getDriveInfo", buildJsonObject { })
        val id = info["resource_drive_id"]?.jsonPrimitive?.contentOrNull
            ?: info["default_drive_id"]?.jsonPrimitive?.contentOrNull
            ?: throw IOException("未获取到阿里云盘 drive_id")
        cachedDriveId = id
        return id
    }

    private fun rootFolderId(): String {
        val raw = source.rootPath.trim()
        return if (raw.isBlank() || raw == "/") "root" else raw.trim('/')
    }

    override suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val driveId = ensureDriveId()
            val items = listFolder(driveId, rootFolderId())
            "阿里云盘连接成功（driveId=$driveId），当前目录共 ${items.size} 个项目"
        }
    }

    override suspend fun listDirectory(path: String): Result<List<RemoteEntry>> = withContext(Dispatchers.IO) {
        runCatching {
            val driveId = ensureDriveId()
            val folderId = path.trim().ifBlank { rootFolderId() }.let { if (it == "/") "root" else it }
            listFolder(driveId, folderId)
        }
    }

    private fun listFolder(driveId: String, parentFileId: String): List<RemoteEntry> {
        val out = mutableListOf<RemoteEntry>()
        var marker = ""
        while (true) {
            val payload = buildJsonObject {
                put("drive_id", driveId)
                put("parent_file_id", parentFileId)
                put("limit", 100)
                if (marker.isNotEmpty()) put("marker", marker)
                put("order_by", "updated_at")
                put("order_direction", "DESC")
            }
            val resp = postApi("/adrive/v1.0/openFile/list", payload)
            val items = resp["items"] as? JsonArray ?: break
            for (el in items) {
                val obj = el.jsonObject
                val id = obj["file_id"]?.jsonPrimitive?.contentOrNull ?: continue
                val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: continue
                if (MediaFileFilter.isIgnoredName(name)) continue
                val isDir = obj["type"]?.jsonPrimitive?.contentOrNull == "folder"
                val mediaType = if (isDir) null else MediaFileFilter.detectMediaType(name)
                if (!isDir && mediaType == null) continue
                val size = obj["size"]?.jsonPrimitive?.longOrNull ?: 0L
                val modAt = parseIso(obj["updated_at"]?.jsonPrimitive?.contentOrNull)
                val thumb = obj["thumbnail"]?.jsonPrimitive?.contentOrNull
                out += RemoteEntry(
                    id = id,
                    name = name,
                    path = id,
                    isDirectory = isDir,
                    size = size,
                    modifiedAt = modAt,
                    mediaType = mediaType,
                    thumbnailUrl = thumb
                )
            }
            val next = resp["next_marker"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (next.isEmpty()) break
            marker = next
        }
        return out.sortedWith(compareBy<RemoteEntry> { !it.isDirectory }.thenBy { it.name.lowercase() })
    }

    override suspend fun scanMedia(
        folders: List<SelectedFolderEntity>,
        onProgress: (scannedCount: Int) -> Unit
    ): Result<List<MediaItemEntity>> = withContext(Dispatchers.IO) {
        runCatching {
            val driveId = ensureDriveId()
            val targetFolders = if (folders.isEmpty()) {
                listOf(
                    SelectedFolderEntity(
                        id = "${sourceId}_root",
                        sourceId = sourceId,
                        folderPath = rootFolderId(),
                        folderId = rootFolderId(),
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
                val fid = it.folderId.ifBlank { it.folderPath }.let { p -> if (p == "/" || p.isBlank()) "root" else p }
                queue += fid to it.includeSubfolders
            }
            while (queue.isNotEmpty()) {
                val (fid, recursive) = queue.removeFirst()
                if (!visited.add(fid)) continue
                val entries = runCatching { listFolder(driveId, fid) }.getOrDefault(emptyList())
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
                            thumbnailUrl = entry.thumbnailUrl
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
        val url = item.thumbnailUrl?.takeIf { it.isNotBlank() } ?: return null
        return runCatching { HttpClientFactory.openHttpStream(client = client, url = url) }.getOrNull()
    }

    override suspend fun openMediaStream(
        item: MediaItemEntity,
        offset: Long,
        length: Long
    ): StreamHandle {
        val driveId = ensureDriveId()
        val resp = postApi(
            "/adrive/v1.0/openFile/getDownloadUrl",
            buildJsonObject {
                put("drive_id", driveId)
                put("file_id", item.remoteId)
            }
        )
        val url = resp["url"]?.jsonPrimitive?.contentOrNull
            ?: throw IOException("阿里云盘未返回下载链接 (${item.name})")
        return HttpClientFactory.openHttpStream(
            client = client,
            url = url,
            offset = offset,
            length = length
        )
    }

    private fun parseIso(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        return runCatching { Instant.parse(raw).toEpochMilli() }.getOrDefault(0L)
    }
}
