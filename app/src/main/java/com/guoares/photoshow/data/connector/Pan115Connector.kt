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
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.FormBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException

class Pan115Connector(
    private val source: DataSourceEntity,
    private var credentials: SourceCredentials,
    httpClientFactory: HttpClientFactory,
    private val onCredentialsUpdated: (SourceCredentials) -> Unit = {}
) : MediaConnector {

    override val sourceId: String = source.id
    private val client = httpClientFactory.clientFor(source.allowSelfSignedSsl)
    private val json = Json { ignoreUnknownKeys = true }

    private fun ensureAccessToken(forceRefresh: Boolean = false): String {
        val current = credentials.token.trim()
        if (!forceRefresh && current.isNotBlank()) return current
        val refresh = credentials.refreshToken.trim()
        if (refresh.isBlank()) {
            throw IOException("请填写 115 开放平台 AccessToken（或 RefreshToken）")
        }
        val req = Request.Builder()
            .url("https://passportapi.115.com/open/refreshToken")
            .post(FormBody.Builder().add("refresh_token", refresh).build())
            .build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IOException("115 刷新 Token 失败: HTTP ${resp.code}")
            val obj = json.parseToJsonElement(raw).jsonObject
            val data = obj["data"]?.jsonObject ?: throw IOException("115 刷新响应缺少 data")
            val newAccess = data["access_token"]?.jsonPrimitive?.contentOrNull
                ?: throw IOException("115 未返回 access_token")
            val newRefresh = data["refresh_token"]?.jsonPrimitive?.contentOrNull ?: refresh
            credentials = credentials.copy(token = newAccess, refreshToken = newRefresh)
            onCredentialsUpdated(credentials)
            return newAccess
        }
    }

    private fun request115(reqBuilder: Request.Builder, retryRefresh: Boolean = true): JsonObject {
        val token = ensureAccessToken()
        val req = reqBuilder
            .header("Authorization", "Bearer $token")
            .build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (resp.code == 401 && retryRefresh && credentials.refreshToken.isNotBlank()) {
                ensureAccessToken(forceRefresh = true)
                return request115(req.newBuilder(), retryRefresh = false)
            }
            if (!resp.isSuccessful) throw IOException("115 网盘请求失败: HTTP ${resp.code}")
            val obj = json.parseToJsonElement(raw).jsonObject
            val state = obj["state"]?.jsonPrimitive?.booleanOrNull ?: true
            if (!state) {
                val msg = obj["message"]?.jsonPrimitive?.contentOrNull ?: "115 接口返回错误"
                throw IOException("115 接口错误: $msg")
            }
            return obj
        }
    }

    private fun rootCid(): String {
        val raw = source.rootPath.trim()
        return if (raw.isBlank() || raw == "/") "0" else raw.trim('/')
    }

    override suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val entries = listFolder(rootCid())
            "115 网盘连接成功，当前目录共 ${entries.size} 个项目"
        }
    }

    override suspend fun listDirectory(path: String): Result<List<RemoteEntry>> = withContext(Dispatchers.IO) {
        runCatching {
            val cid = path.trim().ifBlank { rootCid() }.let { if (it == "/") "0" else it }
            listFolder(cid)
        }
    }

    private fun listFolder(cid: String): List<RemoteEntry> {
        val out = mutableListOf<RemoteEntry>()
        var offset = 0
        val limit = 100
        while (true) {
            val url = "https://proapi.115.com/open/ufile/files".toHttpUrl().newBuilder()
                .addQueryParameter("cid", cid)
                .addQueryParameter("limit", limit.toString())
                .addQueryParameter("offset", offset.toString())
                .addQueryParameter("show_dir", "1")
                .build()
            val obj = request115(Request.Builder().url(url))
            val arr = obj["data"] as? JsonArray ?: break
            if (arr.isEmpty()) break
            for (el in arr) {
                val item = el.jsonObject
                val fid = item["fid"]?.jsonPrimitive?.contentOrNull ?: continue
                val name = item["fn"]?.jsonPrimitive?.contentOrNull ?: continue
                if (MediaFileFilter.isIgnoredName(name)) continue
                val fc = item["fc"]?.jsonPrimitive?.contentOrNull ?: "1"
                val isDir = fc == "0"
                val mediaType = if (isDir) null else MediaFileFilter.detectMediaType(name)
                if (!isDir && mediaType == null) continue
                val size = item["fs"]?.jsonPrimitive?.longOrNull ?: 0L
                val modSec = item["upt"]?.jsonPrimitive?.longOrNull
                    ?: item["te"]?.jsonPrimitive?.longOrNull ?: 0L
                val pickCode = item["pc"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val thumb = item["thumb"]?.jsonPrimitive?.contentOrNull
                out += RemoteEntry(
                    id = fid,
                    name = name,
                    path = fid,
                    isDirectory = isDir,
                    size = size,
                    modifiedAt = modSec * 1000L,
                    mediaType = mediaType,
                    thumbnailUrl = thumb,
                    extraId = pickCode
                )
            }
            if (arr.size < limit) break
            offset += arr.size
        }
        return out.sortedWith(compareBy<RemoteEntry> { !it.isDirectory }.thenBy { it.name.lowercase() })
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
                        folderPath = rootCid(),
                        folderId = rootCid(),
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
                val cid = it.folderId.ifBlank { it.folderPath }.let { p -> if (p == "/" || p.isBlank()) "0" else p }
                queue += cid to it.includeSubfolders
            }
            while (queue.isNotEmpty()) {
                val (cid, recursive) = queue.removeFirst()
                if (!visited.add(cid)) continue
                val entries = runCatching { listFolder(cid) }.getOrDefault(emptyList())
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
                            folderPath = cid,
                            name = entry.name,
                            mediaType = entry.mediaType,
                            mimeType = MediaFileFilter.guessMimeType(entry.name, entry.mediaType),
                            sizeBytes = entry.size,
                            modifiedAt = entry.modifiedAt,
                            thumbnailUrl = entry.thumbnailUrl,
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
        val url = item.thumbnailUrl?.takeIf { it.isNotBlank() } ?: return null
        return runCatching { HttpClientFactory.openHttpStream(client = client, url = url) }.getOrNull()
    }

    override suspend fun openMediaStream(
        item: MediaItemEntity,
        offset: Long,
        length: Long
    ): StreamHandle {
        val pickCode = item.extraMeta.ifBlank { item.remoteId }
        val reqBuilder = Request.Builder()
            .url("https://proapi.115.com/open/ufile/downurl")
            .post(FormBody.Builder().add("pick_code", pickCode).build())
        val obj = request115(reqBuilder)
        val dataObj = obj["data"]?.jsonObject
            ?: throw IOException("115 未返回下载地址 (${item.name})")
        val fileEntry = dataObj[pickCode]?.jsonObject ?: dataObj.values.firstOrNull()?.jsonObject
        val url = fileEntry?.get("url")?.jsonObject?.get("url")?.jsonPrimitive?.contentOrNull
            ?: throw IOException("115 下载链接解析失败 (${item.name})")
        return HttpClientFactory.openHttpStream(
            client = client,
            url = url,
            offset = offset,
            length = length
        )
    }
}
