package com.guoares.photoshow.data.connector

import com.guoares.photoshow.data.local.DataSourceEntity
import com.guoares.photoshow.data.local.MediaItemEntity
import com.guoares.photoshow.data.local.SelectedFolderEntity
import com.guoares.photoshow.domain.model.RemoteEntry
import com.guoares.photoshow.domain.model.SourceCredentials
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URI
import java.net.URLEncoder

class WebDavConnector(
    private val source: DataSourceEntity,
    private val credentials: SourceCredentials,
    httpClientFactory: HttpClientFactory
) : MediaConnector {

    override val sourceId: String = source.id
    private val client = httpClientFactory.clientFor(source.allowSelfSignedSsl)

    private val baseOriginAndRoot: Pair<String, String> by lazy {
        val rawUrl = source.hostOrUrl.trim().trimEnd('/')
        val withScheme = if (rawUrl.startsWith("http://") || rawUrl.startsWith("https://")) {
            rawUrl
        } else {
            val portPart = source.port?.let { ":$it" }.orEmpty()
            "http://$rawUrl$portPart"
        }
        val uri = URI(withScheme)
        val portSuffix = if (uri.port != -1) ":${uri.port}" else ""
        val origin = "${uri.scheme}://${uri.host}$portSuffix"
        val basePath = WebDavXmlParser.normalizePath(uri.path ?: "/")
        origin to basePath
    }

    private fun authHeaders(): Map<String, String> {
        if (credentials.username.isBlank() && credentials.password.isBlank()) return emptyMap()
        return mapOf("Authorization" to Credentials.basic(credentials.username, credentials.password))
    }

    private fun buildUrlForDavPath(davPath: String, asDirectory: Boolean = false): String {
        val origin = baseOriginAndRoot.first
        val normalized = WebDavXmlParser.normalizePath(davPath)
        val encodedSegments = normalized.split('/')
            .filter { it.isNotEmpty() }
            .joinToString("/") { segment ->
                URLEncoder.encode(segment, "UTF-8").replace("+", "%20")
            }
        val joined = if (encodedSegments.isEmpty()) "$origin/" else "$origin/$encodedSegments"
        return if (asDirectory && !joined.endsWith("/")) "$joined/" else joined
    }

    private fun resolveInitialPath(path: String): String {
        val normalized = WebDavXmlParser.normalizePath(path)
        val rootPath = baseOriginAndRoot.second
        return if (normalized == "/" && rootPath != "/") rootPath else normalized
    }

    override suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val entries = propfind(resolveInitialPath(source.rootPath.ifBlank { "/" }))
            "WebDAV 连接成功，当前根目录共 ${entries.size} 个项目"
        }
    }

    override suspend fun listDirectory(path: String): Result<List<RemoteEntry>> = withContext(Dispatchers.IO) {
        runCatching {
            propfind(resolveInitialPath(path))
        }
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
                        folderPath = resolveInitialPath(source.rootPath),
                        folderId = resolveInitialPath(source.rootPath),
                        displayName = source.name,
                        includeSubfolders = true
                    )
                )
            } else {
                folders
            }

            val collected = LinkedHashMap<String, MediaItemEntity>()
            val visitedDirs = HashSet<String>()
            val queue = ArrayDeque<Pair<String, Boolean>>()
            for (folder in targetFolders) {
                queue += resolveInitialPath(folder.folderPath) to folder.includeSubfolders
            }

            while (queue.isNotEmpty()) {
                val (dirPath, recursive) = queue.removeFirst()
                if (!visitedDirs.add(dirPath)) continue
                val entries = runCatching { propfind(dirPath) }.getOrDefault(emptyList())
                for (entry in entries) {
                    if (entry.isDirectory) {
                        if (recursive) queue += entry.path to true
                    } else if (entry.mediaType != null) {
                        val id = MediaFileFilter.stableId(sourceId, entry.path)
                        collected[id] = MediaItemEntity(
                            id = id,
                            sourceId = sourceId,
                            remoteId = entry.path,
                            remotePath = entry.path,
                            folderPath = dirPath,
                            name = entry.name,
                            mediaType = entry.mediaType,
                            mimeType = MediaFileFilter.guessMimeType(entry.name, entry.mediaType),
                            sizeBytes = entry.size,
                            modifiedAt = entry.modifiedAt
                        )
                        if (collected.size % 25 == 0) onProgress(collected.size)
                    }
                }
            }
            onProgress(collected.size)
            collected.values.toList()
        }
    }

    override suspend fun openThumbnailStream(item: MediaItemEntity): StreamHandle? = null

    override suspend fun openMediaStream(
        item: MediaItemEntity,
        offset: Long,
        length: Long
    ): StreamHandle {
        val url = buildUrlForDavPath(item.remotePath, asDirectory = false)
        return HttpClientFactory.openHttpStream(
            client = client,
            url = url,
            headers = authHeaders(),
            offset = offset,
            length = length
        )
    }

    private fun propfind(davPath: String): List<RemoteEntry> {
        val url = buildUrlForDavPath(davPath, asDirectory = true)
        val body = PROPFIND_BODY.toRequestBody("application/xml; charset=utf-8".toMediaType())
        val reqBuilder = Request.Builder()
            .url(url)
            .method("PROPFIND", body)
            .header("Depth", "1")
        authHeaders().forEach { (k, v) -> reqBuilder.header(k, v) }

        client.newCall(reqBuilder.build()).execute().use { resp ->
            if (!resp.isSuccessful && resp.code != 207) {
                throw IOException("WebDAV PROPFIND 失败: HTTP ${resp.code} ($url)")
            }
            val xml = resp.body?.string().orEmpty()
            return WebDavXmlParser.parsePropfind(xml, url)
        }
    }

    companion object {
        private const val PROPFIND_BODY = """<?xml version="1.0" encoding="utf-8" ?>
<D:propfind xmlns:D="DAV:">
  <D:prop>
    <D:displayname/>
    <D:getcontentlength/>
    <D:getcontenttype/>
    <D:getlastmodified/>
    <D:resourcetype/>
  </D:prop>
</D:propfind>"""
    }
}
