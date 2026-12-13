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
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException

class BaiduNetdiskConnector(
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
        if (refresh.isBlank() || credentials.clientId.isBlank() || credentials.clientSecret.isBlank()) {
            throw IOException("请填写百度网盘开放平台 AccessToken（如需自动续期请同时填写 RefreshToken、AppKey 与 SecretKey）")
        }
        val url = "https://openapi.baidu.com/oauth/2.0/token".toHttpUrl().newBuilder()
            .addQueryParameter("grant_type", "refresh_token")
            .addQueryParameter("refresh_token", refresh)
            .addQueryParameter("client_id", credentials.clientId.trim())
            .addQueryParameter("client_secret", credentials.clientSecret.trim())
            .build()
        client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IOException("百度网盘刷新 Token 失败: HTTP ${resp.code}")
            val obj = json.parseToJsonElement(raw).jsonObject
            val newAccess = obj["access_token"]?.jsonPrimitive?.contentOrNull
                ?: throw IOException("百度网盘未返回 access_token")
            val newRefresh = obj["refresh_token"]?.jsonPrimitive?.contentOrNull ?: refresh
            credentials = credentials.copy(token = newAccess, refreshToken = newRefresh)
            onCredentialsUpdated(credentials)
            return newAccess
        }
    }

    private fun getApi(urlBuilder: okhttp3.HttpUrl.Builder, retryRefresh: Boolean = true): JsonObject {
        val token = ensureAccessToken()
        val url = urlBuilder.setQueryParameter("access_token", token).build()
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", BAIDU_UA)
            .build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) throw IOException("百度网盘请求失败: HTTP ${resp.code}")
            val obj = json.parseToJsonElement(raw).jsonObject
            val errno = obj["errno"]?.jsonPrimitive?.intOrNull ?: 0
            if ((errno == -6 || errno == 111) && retryRefresh && credentials.refreshToken.isNotBlank()) {
                ensureAccessToken(forceRefresh = true)
                return getApi(url.newBuilder(), retryRefresh = false)
            }
            if (errno != 0) {
                val errmsg = obj["errmsg"]?.jsonPrimitive?.contentOrNull ?: "errno=$errno"
                throw IOException("百度网盘接口错误: $errmsg")
            }
            return obj
        }
    }

    private fun rootDir(): String {
        val raw = source.rootPath.trim()
        return if (raw.isBlank()) "/" else if (raw.startsWith("/")) raw else "/$raw"
    }

    override suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val entries = listPath(rootDir())
            "百度网盘连接成功，当前目录共 ${entries.size} 个项目"
        }
    }

    override suspend fun listDirectory(path: String): Result<List<RemoteEntry>> = withContext(Dispatchers.IO) {
        runCatching {
            val target = path.trim().ifBlank { rootDir() }
            listPath(if (target.startsWith("/")) target else "/$target")
        }
    }

    private fun listPath(dirPath: String): List<RemoteEntry> {
        val out = mutableListOf<RemoteEntry>()
        var start = 0
        val limit = 100
        while (true) {
            val builder = "https://pan.baidu.com/rest/2.0/xpan/file".toHttpUrl().newBuilder()
                .addQueryParameter("method", "list")
                .addQueryParameter("dir", dirPath)
                .addQueryParameter("order", "time")
                .addQueryParameter("desc", "1")
                .addQueryParameter("start", start.toString())
                .addQueryParameter("limit", limit.toString())
            val obj = getApi(builder)
            val arr = obj["list"] as? JsonArray ?: break
            if (arr.isEmpty()) break
            for (el in arr) {
                val item = el.jsonObject
                val fsId = item["fs_id"]?.jsonPrimitive?.contentOrNull ?: continue
                val name = item["server_filename"]?.jsonPrimitive?.contentOrNull ?: continue
                val path = item["path"]?.jsonPrimitive?.contentOrNull ?: continue
                if (MediaFileFilter.isIgnoredName(name)) continue
                val isDir = (item["isdir"]?.jsonPrimitive?.intOrNull ?: 0) == 1
                val mediaType = if (isDir) null else MediaFileFilter.detectMediaType(name)
                if (!isDir && mediaType == null) continue
                val size = item["size"]?.jsonPrimitive?.longOrNull ?: 0L
                val mtime = (item["server_mtime"]?.jsonPrimitive?.longOrNull ?: 0L) * 1000L
                val thumbs = item["thumbs"]?.jsonObject
                val thumbUrl = thumbs?.get("url3")?.jsonPrimitive?.contentOrNull
                    ?: thumbs?.get("url2")?.jsonPrimitive?.contentOrNull
                out += RemoteEntry(
                    id = fsId,
                    name = name,
                    path = path,
                    isDirectory = isDir,
                    size = size,
                    modifiedAt = mtime,
                    mediaType = mediaType,
                    thumbnailUrl = thumbUrl
                )
            }
            if (arr.size < limit) break
            start += arr.size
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
                        folderPath = rootDir(),
                        folderId = rootDir(),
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
            targetFolders.forEach { queue += it.folderPath to it.includeSubfolders }

            while (queue.isNotEmpty()) {
                val (dir, recursive) = queue.removeFirst()
                if (!visited.add(dir)) continue
                val entries = runCatching { listPath(dir) }.getOrDefault(emptyList())
                for (entry in entries) {
                    if (entry.isDirectory) {
                        if (recursive) queue += entry.path to true
                    } else if (entry.mediaType != null) {
                        val id = MediaFileFilter.stableId(sourceId, entry.id)
                        collected[id] = MediaItemEntity(
                            id = id,
                            sourceId = sourceId,
                            remoteId = entry.id,
                            remotePath = entry.path,
                            folderPath = dir,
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
        return runCatching {
            HttpClientFactory.openHttpStream(
                client = client,
                url = url,
                headers = mapOf("User-Agent" to BAIDU_UA)
            )
        }.getOrNull()
    }

    override suspend fun openMediaStream(
        item: MediaItemEntity,
        offset: Long,
        length: Long
    ): StreamHandle {
        val builder = "https://pan.baidu.com/rest/2.0/xpan/multimedia".toHttpUrl().newBuilder()
            .addQueryParameter("method", "filemetas")
            .addQueryParameter("fsids", "[${item.remoteId}]")
            .addQueryParameter("dlink", "1")
            .addQueryParameter("thumb", "1")
        val meta = getApi(builder)
        val arr = meta["list"] as? JsonArray
            ?: throw IOException("百度网盘未返回文件信息 (${item.name})")
        val dlink = arr.firstOrNull()?.jsonObject?.get("dlink")?.jsonPrimitive?.contentOrNull
            ?: throw IOException("百度网盘未返回 dlink (${item.name})")
        val token = ensureAccessToken()
        val downloadUrl = "$dlink&access_token=$token"
        return HttpClientFactory.openHttpStream(
            client = client,
            url = downloadUrl,
            headers = mapOf("User-Agent" to BAIDU_UA),
            offset = offset,
            length = length
        )
    }

    companion object {
        private const val BAIDU_UA = "pan.baidu.com"
    }
}
