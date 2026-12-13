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
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.FormBody
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.security.KeyFactory
import java.security.spec.X509EncodedKeySpec
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import kotlin.random.Random

class Cloud189Connector(
    private val source: DataSourceEntity,
    private val credentials: SourceCredentials,
    private val httpClientFactory: HttpClientFactory
) : MediaConnector {

    override val sourceId: String = source.id
    private val json = Json { ignoreUnknownKeys = true }

    private val cookieStore = ConcurrentHashMap<String, MutableList<Cookie>>()
    private val memoryCookieJar = object : CookieJar {
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            val host = url.host
            val list = cookieStore.getOrPut(host) { mutableListOf() }
            synchronized(list) {
                for (cookie in cookies) {
                    list.removeAll { it.name == cookie.name && it.domain == cookie.domain }
                    list.add(cookie)
                }
            }
        }

        override fun loadForRequest(url: HttpUrl): List<Cookie> {
            val out = mutableListOf<Cookie>()
            cookieStore.forEach { (domain, list) ->
                if (url.host == domain || url.host.endsWith(".$domain")) {
                    synchronized(list) {
                        out.addAll(list)
                    }
                }
            }
            return out
        }
    }

    private val sessionClient: OkHttpClient by lazy {
        httpClientFactory.clientFor(source.allowSelfSignedSsl)
            .newBuilder()
            .cookieJar(memoryCookieJar)
            .build()
    }

    @Volatile
    private var loggedIn = false

    private fun rootFolderId(): String {
        val raw = source.rootPath.trim()
        return if (raw.isBlank() || raw == "/") "-11" else raw.trim('/')
    }

    private fun hasCookieAuth(): Boolean = credentials.cookie.isNotBlank()

    private fun ensureSession() {
        if (hasCookieAuth()) return
        if (loggedIn) return
        synchronized(this) {
            if (!loggedIn) {
                performRsaLogin()
                loggedIn = true
            }
        }
    }

    private fun performRsaLogin() {
        val user = credentials.username.trim()
        val pass = credentials.password
        if (user.isEmpty() || pass.isEmpty()) {
            throw IOException("请填写天翼云盘网页 Cookie，或填写天翼账号与密码")
        }
        val loginPageUrl =
            "https://cloud.189.cn/api/portal/loginUrl.action?redirectURL=https%3A%2F%2Fcloud.189.cn%2Fmain.action"
        val redirectHttpUrl: HttpUrl
        sessionClient.newCall(
            Request.Builder()
                .url(loginPageUrl)
                .header("Referer", "https://cloud.189.cn/")
                .header("User-Agent", WEB_UA)
                .build()
        ).execute().use { resp ->
            redirectHttpUrl = resp.request.url
            if (redirectHttpUrl.toString().startsWith("https://cloud.189.cn/web/main")) {
                return
            }
        }

        val lt = redirectHttpUrl.queryParameter("lt").orEmpty()
        val reqId = redirectHttpUrl.queryParameter("reqId").orEmpty()
        val appId = redirectHttpUrl.queryParameter("appId").orEmpty()
        if (lt.isEmpty() || appId.isEmpty()) {
            throw IOException("天翼云盘登录初始化失败，请改用网页 Cookie 登录（F12 复制 cloud.189.cn Cookie）")
        }

        val appConfReq = Request.Builder()
            .url("https://open.e.189.cn/api/logbox/oauth2/appConf.do")
            .header("lt", lt)
            .header("reqid", reqId)
            .header("referer", redirectHttpUrl.toString())
            .header("origin", "https://open.e.189.cn")
            .header("User-Agent", WEB_UA)
            .post(
                FormBody.Builder()
                    .add("version", "2.0")
                    .add("appKey", appId)
                    .build()
            )
            .build()
        val appConfJson = sessionClient.newCall(appConfReq).execute().use { resp ->
            json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
        }
        if (appConfJson["result"]?.jsonPrimitive?.contentOrNull != "0") {
            val msg = appConfJson["msg"]?.jsonPrimitive?.contentOrNull ?: "appConf 失败"
            throw IOException("天翼云盘登录配置错误: $msg")
        }
        val appData = appConfJson["data"]?.jsonObject ?: throw IOException("appConf data 为空")

        val encReq = Request.Builder()
            .url("https://open.e.189.cn/api/logbox/config/encryptConf.do")
            .header("lt", lt)
            .header("reqid", reqId)
            .header("referer", redirectHttpUrl.toString())
            .header("origin", "https://open.e.189.cn")
            .header("User-Agent", WEB_UA)
            .post(FormBody.Builder().add("appId", appId).build())
            .build()
        val encJson = sessionClient.newCall(encReq).execute().use { resp ->
            json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
        }
        val encData = encJson["data"]?.jsonObject ?: throw IOException("encryptConf data 为空")
        val pre = encData["pre"]?.jsonPrimitive?.contentOrNull ?: "{RSA}"
        val pubKey = encData["pubKey"]?.jsonPrimitive?.contentOrNull
            ?: throw IOException("未返回天翼云盘 RSA 公钥")

        val encUser = pre + rsaEncryptHexLower(user, pubKey)
        val encPass = pre + rsaEncryptHexLower(pass, pubKey)

        val submitBody = FormBody.Builder()
            .add("version", "v2.0")
            .add("apToken", "")
            .add("appKey", appId)
            .add("accountType", appData["accountType"]?.jsonPrimitive?.contentOrNull ?: "01")
            .add("userName", encUser)
            .add("epd", encPass)
            .add("captchaType", "")
            .add("validateCode", "")
            .add("smsValidateCode", "")
            .add("captchaToken", "")
            .add("returnUrl", appData["returnUrl"]?.jsonPrimitive?.contentOrNull.orEmpty())
            .add("mailSuffix", appData["mailSuffix"]?.jsonPrimitive?.contentOrNull.orEmpty())
            .add("dynamicCheck", "FALSE")
            .add("clientType", (appData["clientType"]?.jsonPrimitive?.intOrNull ?: 10010).toString())
            .add("cb_SaveName", "3")
            .add("isOauth2", (appData["isOauth2"]?.jsonPrimitive?.booleanOrNull ?: true).toString())
            .add("state", "")
            .add("paramId", appData["paramId"]?.jsonPrimitive?.contentOrNull.orEmpty())
            .build()

        val submitReq = Request.Builder()
            .url("https://open.e.189.cn/api/logbox/oauth2/loginSubmit.do")
            .header("lt", lt)
            .header("reqid", reqId)
            .header("referer", redirectHttpUrl.toString())
            .header("origin", "https://open.e.189.cn")
            .header("User-Agent", WEB_UA)
            .post(submitBody)
            .build()

        val submitJson = sessionClient.newCall(submitReq).execute().use { resp ->
            json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
        }
        val resCode = submitJson["result"]?.jsonPrimitive?.intOrNull ?: -1
        if (resCode != 0) {
            val msg = submitJson["msg"]?.jsonPrimitive?.contentOrNull ?: "需要验证码或账号密码有误"
            throw IOException("天翼云盘登录失败: $msg（如触发图形验证码，请改用网页 Cookie 登录）")
        }
        val toUrl = submitJson["toUrl"]?.jsonPrimitive?.contentOrNull
        if (!toUrl.isNullOrBlank()) {
            sessionClient.newCall(
                Request.Builder().url(toUrl).header("User-Agent", WEB_UA).build()
            ).execute().close()
        }
    }

    private fun rsaEncryptHexLower(plaintext: String, pubKeyBase64: String): String {
        val cleanKey = pubKeyBase64
            .replace("-----BEGIN PUBLIC KEY-----", "")
            .replace("-----END PUBLIC KEY-----", "")
            .replace("\n", "")
            .replace("\r", "")
            .trim()
        val keyBytes = ChinaMobileSigner.base64Decode(cleanKey)
        val pubKey = KeyFactory.getInstance("RSA").generatePublic(X509EncodedKeySpec(keyBytes))
        val cipher = Cipher.getInstance("RSA/ECB/PKCS1Padding")
        cipher.init(Cipher.ENCRYPT_MODE, pubKey)
        val encrypted = cipher.doFinal(plaintext.toByteArray(Charsets.UTF_8))
        return encrypted.joinToString("") { "%02x".format(it) }
    }

    private fun apiGet(url: String, allowRetryLogin: Boolean = true): JsonObject {
        ensureSession()
        val reqBuilder = Request.Builder()
            .url(url)
            .header("Accept", "application/json;charset=UTF-8")
            .header("Referer", "https://cloud.189.cn/")
            .header("User-Agent", WEB_UA)
        if (hasCookieAuth()) {
            reqBuilder.header("Cookie", credentials.cookie.trim())
        }
        sessionClient.newCall(reqBuilder.build()).execute().use { resp ->
            val body = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("天翼云盘请求失败: HTTP ${resp.code}")
            }
            val obj = json.parseToJsonElement(body).jsonObject
            val errorCode = obj["errorCode"]?.jsonPrimitive?.contentOrNull.orEmpty()
            if (errorCode == "InvalidSessionKey" && !hasCookieAuth() && allowRetryLogin) {
                loggedIn = false
                ensureSession()
                return apiGet(url, allowRetryLogin = false)
            }
            val resCode = obj["res_code"]?.jsonPrimitive?.intOrNull ?: 0
            if (resCode != 0) {
                val msg = obj["res_message"]?.jsonPrimitive?.contentOrNull ?: errorCode.ifEmpty { "接口错误 $resCode" }
                throw IOException("天翼云盘接口异常: $msg")
            }
            return obj
        }
    }

    private fun noCacheParam(): String = "0.${Random.nextLong(10000000000000000L, 99999999999999999L)}"

    override suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val entries = listFolder(rootFolderId())
            "天翼云盘连接成功，当前目录共 ${entries.size} 个项目"
        }
    }

    override suspend fun listDirectory(path: String): Result<List<RemoteEntry>> = withContext(Dispatchers.IO) {
        runCatching {
            val folderId = path.trim().ifBlank { rootFolderId() }
            listFolder(folderId)
        }
    }

    private fun listFolder(folderId: String): List<RemoteEntry> {
        val out = mutableListOf<RemoteEntry>()
        var page = 1
        while (true) {
            val url = "https://cloud.189.cn/api/open/file/listFiles.action" +
                "?noCache=${noCacheParam()}&pageSize=60&pageNum=$page&mediaType=0" +
                "&folderId=$folderId&iconOption=5&orderBy=lastOpTime&descending=true"
            val root = apiGet(url)
            val ao = root["fileListAO"]?.jsonObject ?: break
            val count = ao["count"]?.jsonPrimitive?.intOrNull ?: 0
            val folders = ao["folderList"] as? JsonArray
            val files = ao["fileList"] as? JsonArray

            folders?.forEach { el ->
                val f = el.jsonObject
                val id = f["id"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                val name = f["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                if (MediaFileFilter.isIgnoredName(name)) return@forEach
                val modAt = parse189Time(f["lastOpTime"]?.jsonPrimitive?.contentOrNull)
                out += RemoteEntry(
                    id = id,
                    name = name,
                    path = id,
                    isDirectory = true,
                    size = 0L,
                    modifiedAt = modAt
                )
            }

            files?.forEach { el ->
                val f = el.jsonObject
                val id = f["id"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                val name = f["name"]?.jsonPrimitive?.contentOrNull ?: return@forEach
                if (MediaFileFilter.isIgnoredName(name)) return@forEach
                val mediaType = MediaFileFilter.detectMediaType(name) ?: return@forEach
                val size = f["size"]?.jsonPrimitive?.longOrNull ?: 0L
                val modAt = parse189Time(f["lastOpTime"]?.jsonPrimitive?.contentOrNull)
                val icon = f["icon"]?.jsonObject
                val thumbUrl = icon?.get("largeUrl")?.jsonPrimitive?.contentOrNull
                    ?: icon?.get("smallUrl")?.jsonPrimitive?.contentOrNull
                out += RemoteEntry(
                    id = id,
                    name = name,
                    path = id,
                    isDirectory = false,
                    size = size,
                    modifiedAt = modAt,
                    mediaType = mediaType,
                    thumbnailUrl = normalizeHttps(thumbUrl)
                )
            }

            val loadedCount = (folders?.size ?: 0) + (files?.size ?: 0)
            if (count == 0 || loadedCount == 0 || out.size >= count) break
            page++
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
                val fid = it.folderId.ifBlank { it.folderPath }.ifBlank { "-11" }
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
                client = sessionClient,
                url = url,
                headers = buildHeaderMap()
            )
        }.getOrNull()
    }

    override suspend fun openMediaStream(
        item: MediaItemEntity,
        offset: Long,
        length: Long
    ): StreamHandle {
        val infoUrl = "https://cloud.189.cn/api/portal/getFileInfo.action?noCache=${noCacheParam()}&fileId=${item.remoteId}"
        val infoJson = apiGet(infoUrl)
        val rawUrl = infoJson["downloadUrl"]?.jsonPrimitive?.contentOrNull
            ?: infoJson["fileDownloadUrl"]?.jsonPrimitive?.contentOrNull
            ?: throw IOException("天翼云盘未返回文件下载地址 (${item.name})")

        val initialUrl = normalizeHttps(rawUrl)
            ?: throw IOException("天翼云盘下载地址格式异常")
        val finalUrl = resolveRedirectUrl(initialUrl)

        return HttpClientFactory.openHttpStream(
            client = sessionClient,
            url = finalUrl,
            headers = mapOf("User-Agent" to WEB_UA, "Referer" to "https://cloud.189.cn/"),
            offset = offset,
            length = length
        )
    }

    private fun resolveRedirectUrl(startUrl: String): String {
        var current = startUrl
        val noRedir = sessionClient.newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .build()
        repeat(3) {
            val req = Request.Builder()
                .url(current)
                .header("User-Agent", WEB_UA)
                .header("Referer", "https://cloud.189.cn/")
                .apply {
                    if (hasCookieAuth() && current.toHttpUrlOrNull()?.host?.endsWith("cloud.189.cn") == true) {
                        header("Cookie", credentials.cookie.trim())
                    }
                }
                .build()
            noRedir.newCall(req).execute().use { resp ->
                if (resp.code in 300..399) {
                    val loc = resp.header("Location")
                    if (!loc.isNullOrBlank()) {
                        current = normalizeHttps(loc) ?: loc
                        return@use
                    }
                }
                return current
            }
        }
        return current
    }

    private fun buildHeaderMap(): Map<String, String> = buildMap {
        put("Referer", "https://cloud.189.cn/")
        put("User-Agent", WEB_UA)
        if (hasCookieAuth()) put("Cookie", credentials.cookie.trim())
    }

    private fun normalizeHttps(url: String?): String? {
        if (url.isNullOrBlank()) return null
        val fixed = if (url.startsWith("//")) "https:$url" else url
        return fixed.replaceFirst("http://", "https://")
    }

    private fun parse189Time(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        return runCatching {
            LocalDateTime.parse(raw, TIME_FMT).atZone(ZoneId.of("Asia/Shanghai")).toInstant().toEpochMilli()
        }.getOrDefault(0L)
    }

    companion object {
        private const val WEB_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"
        private val TIME_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    }
}
