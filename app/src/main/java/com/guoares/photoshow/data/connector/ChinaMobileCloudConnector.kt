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
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import kotlin.random.Random

data class ChinaMobileAuthInfo(
    val prefix: String,
    val account: String,
    val tokenPart: String,
    val expiresAtMs: Long,
    val rawCleanToken: String
)

object ChinaMobileSigner {
    private const val B64_ALPHABET = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/"
    private const val RAND_CHARS = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ"

    fun randomString(length: Int = 16): String = buildString(length) {
        repeat(length) {
            append(RAND_CHARS[Random.nextInt(RAND_CHARS.length)])
        }
    }

    fun encodeURIComponent(str: String): String {
        return URLEncoder.encode(str, "UTF-8")
            .replace("+", "%20")
            .replace("%21", "!")
            .replace("%27", "'")
            .replace("%28", "(")
            .replace("%29", ")")
            .replace("%2A", "*")
            .replace("%7E", "~")
    }

    fun base64Encode(bytes: ByteArray): String {
        val sb = StringBuilder(((bytes.size + 2) / 3) * 4)
        var i = 0
        while (i < bytes.size) {
            val b0 = bytes[i++].toInt() and 0xFF
            val hasB1 = i < bytes.size
            val b1 = if (hasB1) bytes[i++].toInt() and 0xFF else 0
            val hasB2 = i < bytes.size
            val b2 = if (hasB2) bytes[i++].toInt() and 0xFF else 0

            sb.append(B64_ALPHABET[b0 shr 2])
            sb.append(B64_ALPHABET[((b0 and 0x03) shl 4) or (b1 shr 4)])
            sb.append(if (hasB1) B64_ALPHABET[((b1 and 0x0F) shl 2) or (b2 shr 6)] else '=')
            sb.append(if (hasB2) B64_ALPHABET[b2 and 0x3F] else '=')
        }
        return sb.toString()
    }

    fun base64Decode(input: String): ByteArray {
        val clean = input.trim().filter { !it.isWhitespace() }
        if (clean.isEmpty()) return ByteArray(0)
        val out = ArrayList<Byte>((clean.length * 3) / 4)
        var i = 0
        while (i + 3 < clean.length) {
            val c0 = B64_ALPHABET.indexOf(clean[i++])
            val c1 = B64_ALPHABET.indexOf(clean[i++])
            val ch2 = clean[i++]
            val ch3 = clean[i++]
            val c2 = if (ch2 == '=') -1 else B64_ALPHABET.indexOf(ch2)
            val c3 = if (ch3 == '=') -1 else B64_ALPHABET.indexOf(ch3)
            if (c0 < 0 || c1 < 0) break
            out.add(((c0 shl 2) or (c1 shr 4)).toByte())
            if (c2 >= 0) {
                out.add((((c1 and 0x0F) shl 4) or (c2 shr 2)).toByte())
                if (c3 >= 0) {
                    out.add((((c2 and 0x03) shl 6) or c3).toByte())
                }
            }
        }
        return out.toByteArray()
    }

    fun md5HexLower(str: String): String {
        val digest = MessageDigest.getInstance("MD5").digest(str.toByteArray(Charsets.UTF_8))
        return digest.joinToString("") { "%02x".format(it) }
    }

    fun calSign(body: String, ts: String, randStr: String): String {
        val encoded = encodeURIComponent(body)
        val sorted = encoded.toCharArray().sortedArray().concatToString()
        val b64 = base64Encode(sorted.toByteArray(Charsets.UTF_8))
        val combined = md5HexLower(b64) + md5HexLower("$ts:$randStr")
        return md5HexLower(combined).uppercase(Locale.ROOT)
    }

    fun parseAuthorization(rawAuth: String): ChinaMobileAuthInfo? {
        val clean = rawAuth.trim()
            .removePrefix("Basic ")
            .removePrefix("basic ")
            .trim()
        if (clean.isEmpty()) return null
        val decoded = runCatching { String(base64Decode(clean), Charsets.UTF_8) }.getOrNull()
            ?: return null
        val splits = decoded.split(":")
        if (splits.size < 3) return null
        val prefix = splits[0]
        val account = splits[1]
        val tokenPart = splits.drop(2).joinToString(":")
        val tokenFields = tokenPart.split("|")
        val expiresAt = tokenFields.getOrNull(3)?.toLongOrNull() ?: 0L
        return ChinaMobileAuthInfo(
            prefix = prefix,
            account = account,
            tokenPart = tokenPart,
            expiresAtMs = expiresAt,
            rawCleanToken = clean
        )
    }
}

class ChinaMobileCloudConnector(
    private val source: DataSourceEntity,
    private var credentials: SourceCredentials,
    httpClientFactory: HttpClientFactory,
    private val onCredentialsUpdated: (SourceCredentials) -> Unit = {}
) : MediaConnector {

    override val sourceId: String = source.id
    private val client = httpClientFactory.clientFor(source.allowSelfSignedSsl)
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var cachedPersonalHost: String? = null

    private fun currentAuthorization(): String {
        return credentials.token.ifBlank { credentials.password }.trim()
            .removePrefix("Basic ")
            .removePrefix("basic ")
            .trim()
    }

    private fun ensureReady(): String {
        val raw = currentAuthorization()
        val info = ChinaMobileSigner.parseAuthorization(raw)
            ?: throw IOException("移动云盘 Authorization 无效，请从 yun.139.com 复制正确的 Basic Authorization 令牌")

        val now = System.currentTimeMillis()
        if (info.expiresAtMs > 0L) {
            val remaining = info.expiresAtMs - now
            if (remaining < 0L) {
                throw IOException("移动云盘 Authorization 已过期，请重新从 yun.139.com 获取最新令牌")
            }
            if (remaining < 15L * 24 * 3600 * 1000) {
                runCatching { refreshAuthToken(info) }
            }
        }

        if (cachedPersonalHost.isNullOrBlank()) {
            queryRoutePolicy(info.account)
        }
        return cachedPersonalHost ?: throw IOException("无法获取移动云盘个人云服务路由地址")
    }

    private fun refreshAuthToken(info: ChinaMobileAuthInfo) {
        val xmlBody = "<root><token>${info.tokenPart}</token><account>${info.account}</account><clienttype>656</clienttype></root>"
        val req = Request.Builder()
            .url("https://aas.caiyun.feixin.10086.cn:443/tellin/authTokenRefresh.do")
            .post(xmlBody.toRequestBody("application/xml; charset=utf-8".toMediaType()))
            .build()
        client.newCall(req).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            val ret = Regex("<return>(.*?)</return>").find(body)?.groupValues?.getOrNull(1)
            val newToken = Regex("<token>(.*?)</token>").find(body)?.groupValues?.getOrNull(1)
            if (resp.isSuccessful && ret == "0" && !newToken.isNullOrBlank()) {
                val updatedAuth = ChinaMobileSigner.base64Encode(
                    "${info.prefix}:${info.account}:$newToken".toByteArray(Charsets.UTF_8)
                )
                credentials = credentials.copy(token = updatedAuth)
                onCredentialsUpdated(credentials)
            }
        }
    }

    private fun queryRoutePolicy(account: String) {
        val payload = buildJsonObject {
            put("userInfo", buildJsonObject {
                put("userType", 1)
                put("accountType", 1)
                put("accountName", account)
            })
            put("modAddrType", 1)
        }
        val resp = signedPost("https://user-njs.yun.139.com/user/route/qryRoutePolicy", payload, useNewHeaders = false)
        val policyList = resp["data"]?.jsonObject?.get("routePolicyList")?.jsonArray ?: return
        for (item in policyList) {
            val obj = item.jsonObject
            if (obj["modName"]?.jsonPrimitive?.contentOrNull == "personal") {
                val url = obj["httpsUrl"]?.jsonPrimitive?.contentOrNull?.trimEnd('/')
                if (!url.isNullOrBlank()) {
                    cachedPersonalHost = url
                    break
                }
            }
        }
    }

    private fun signedPost(url: String, bodyObj: JsonObject, useNewHeaders: Boolean = true): JsonObject {
        val bodyStr = bodyObj.toString()
        val ts = TIME_FMT.format(Instant.now().atZone(ZoneId.of("Asia/Shanghai")))
        val randStr = ChinaMobileSigner.randomString(16)
        val sign = ChinaMobileSigner.calSign(bodyStr, ts, randStr)
        val auth = currentAuthorization()

        val reqBuilder = Request.Builder()
            .url(url)
            .post(bodyStr.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .header("Accept", "application/json, text/plain, */*")
            .header("Authorization", "Basic $auth")
            .header("Cms-Device", "default")
            .header("Mcloud-Channel", "1000101")
            .header("Mcloud-Client", "10701")
            .header("Mcloud-Sign", "$ts,$randStr,$sign")
            .header("Mcloud-Version", "7.14.0")
            .header("Origin", "https://yun.139.com")
            .header("Referer", "https://yun.139.com/w/")
            .header("x-DeviceInfo", "||9|7.14.0|chrome|120.0.0.0|||windows 10||zh-CN|||")
            .header("x-huawei-channelSrc", "10000034")
            .header("x-inner-ntwk", "2")
            .header("x-m4c-caller", "PC")
            .header("x-m4c-src", "10002")
            .header("x-SvcType", "1")

        if (useNewHeaders) {
            reqBuilder
                .header("Caller", "web")
                .header("Mcloud-Route", "001")
                .header("X-Yun-Api-Version", "v1")
                .header("X-Yun-App-Channel", "10000034")
                .header("X-Yun-Channel-Source", "10000034")
                .header("X-Yun-Client-Info", "||9|7.14.0|chrome|120.0.0.0|||windows 10||zh-CN|||dW5kZWZpbmVk||")
                .header("X-Yun-Module-Type", "100")
                .header("X-Yun-Svc-Type", "1")
        } else {
            reqBuilder.header("Inner-Hcy-Router-Https", "1")
        }

        client.newCall(reqBuilder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("移动云盘请求失败: HTTP ${resp.code} ${raw.take(200)}")
            }
            val parsed = json.parseToJsonElement(raw).jsonObject
            val success = parsed["success"]?.jsonPrimitive?.booleanOrNull ?: true
            if (!success) {
                val msg = parsed["message"]?.jsonPrimitive?.contentOrNull ?: "未知错误"
                throw IOException("移动云盘接口错误: $msg")
            }
            return parsed
        }
    }

    private fun rootFolderId(): String {
        val raw = source.rootPath.trim()
        return if (raw.isBlank()) "/" else raw
    }

    override suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val host = ensureReady()
            val entries = listByFolderId(host, rootFolderId(), rootFolderId())
            "中国移动云盘连接成功，当前目录共 ${entries.size} 个项目"
        }
    }

    override suspend fun listDirectory(path: String): Result<List<RemoteEntry>> = withContext(Dispatchers.IO) {
        runCatching {
            val host = ensureReady()
            val folderId = path.trim().ifBlank { rootFolderId() }
            listByFolderId(host, folderId, folderId)
        }
    }

    private fun listByFolderId(host: String, parentFileId: String, logicalPath: String): List<RemoteEntry> {
        val out = mutableListOf<RemoteEntry>()
        var cursor = ""
        while (true) {
            val payload = buildJsonObject {
                put("imageThumbnailStyleList", buildJsonArray {
                    add(JsonPrimitive("Small"))
                    add(JsonPrimitive("Large"))
                })
                put("orderBy", "updated_at")
                put("orderDirection", "DESC")
                put("pageInfo", buildJsonObject {
                    put("pageCursor", cursor)
                    put("pageSize", 100)
                })
                put("parentFileId", parentFileId)
            }
            val resp = signedPost("$host/file/list", payload, useNewHeaders = true)
            val data = resp["data"]?.jsonObject ?: break
            val items = data["items"] as? JsonArray ?: break
            for (el in items) {
                val item = el.jsonObject
                val fileId = item["fileId"]?.jsonPrimitive?.contentOrNull ?: continue
                val name = item["name"]?.jsonPrimitive?.contentOrNull ?: continue
                if (MediaFileFilter.isIgnoredName(name)) continue
                val type = item["type"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val isDir = type == "folder"
                val size = item["size"]?.jsonPrimitive?.longOrNull ?: 0L
                val modAt = parseIsoMillis(item["updatedAt"]?.jsonPrimitive?.contentOrNull)
                val thumbs = item["thumbnailUrls"] as? JsonArray
                var thumbUrl: String? = null
                if (thumbs != null) {
                    for (t in thumbs) {
                        val tObj = t.jsonObject
                        val style = tObj["style"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        val u = tObj["url"]?.jsonPrimitive?.contentOrNull
                        if (!u.isNullOrBlank()) {
                            if (style.contains("Large", ignoreCase = true)) {
                                thumbUrl = u
                                break
                            } else if (thumbUrl == null) {
                                thumbUrl = u
                            }
                        }
                    }
                }
                val mediaType = if (isDir) null else MediaFileFilter.detectMediaType(name)
                if (!isDir && mediaType == null) continue

                out += RemoteEntry(
                    id = fileId,
                    name = name,
                    path = fileId,
                    isDirectory = isDir,
                    size = size,
                    modifiedAt = modAt,
                    mediaType = mediaType,
                    thumbnailUrl = thumbUrl,
                    extraId = "$logicalPath/$name"
                )
            }
            val nextCursor = data["nextPageCursor"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (nextCursor.isEmpty() || nextCursor == cursor) break
            cursor = nextCursor
        }
        return out.sortedWith(compareBy<RemoteEntry> { !it.isDirectory }.thenBy { it.name.lowercase() })
    }

    override suspend fun scanMedia(
        folders: List<SelectedFolderEntity>,
        onProgress: (scannedCount: Int) -> Unit
    ): Result<List<MediaItemEntity>> = withContext(Dispatchers.IO) {
        runCatching {
            val host = ensureReady()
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
                val fid = it.folderId.ifBlank { it.folderPath }.ifBlank { "/" }
                queue += fid to it.includeSubfolders
            }

            while (queue.isNotEmpty()) {
                val (fid, recursive) = queue.removeFirst()
                if (!visited.add(fid)) continue
                val entries = runCatching { listByFolderId(host, fid, fid) }.getOrDefault(emptyList())
                for (entry in entries) {
                    if (entry.isDirectory) {
                        if (recursive) queue += entry.id to true
                    } else if (entry.mediaType != null) {
                        val id = MediaFileFilter.stableId(sourceId, entry.id)
                        collected[id] = MediaItemEntity(
                            id = id,
                            sourceId = sourceId,
                            remoteId = entry.id,
                            remotePath = entry.extraId ?: entry.name,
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
        return runCatching {
            HttpClientFactory.openHttpStream(
                client = client,
                url = url,
                headers = mapOf("Referer" to "https://yun.139.com/")
            )
        }.getOrNull()
    }

    override suspend fun openMediaStream(
        item: MediaItemEntity,
        offset: Long,
        length: Long
    ): StreamHandle {
        val host = ensureReady()
        val resp = signedPost(
            url = "$host/file/getDownloadUrl",
            bodyObj = buildJsonObject { put("fileId", item.remoteId) },
            useNewHeaders = true
        )
        val data = resp["data"]?.jsonObject
            ?: throw IOException("移动云盘未返回文件下载地址")
        val cdnSwitch = data["cdnSwitch"]?.jsonPrimitive?.booleanOrNull == true
        val cdnUrl = data["cdnUrl"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val normalUrl = data["url"]?.jsonPrimitive?.contentOrNull.orEmpty()
        val downloadUrl = if (cdnSwitch && cdnUrl.isNotBlank()) cdnUrl else normalUrl
        if (downloadUrl.isBlank()) {
            throw IOException("移动云盘文件下载地址为空 (${item.name})")
        }
        return HttpClientFactory.openHttpStream(
            client = client,
            url = downloadUrl,
            headers = mapOf("Referer" to "https://yun.139.com/"),
            offset = offset,
            length = length
        )
    }

    private fun parseIsoMillis(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        return runCatching { Instant.parse(raw).toEpochMilli() }.getOrElse {
            runCatching {
                java.time.OffsetDateTime.parse(raw).toInstant().toEpochMilli()
            }.getOrDefault(0L)
        }
    }

    companion object {
        private val TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    }
}
