package com.guoares.photoshow.data.connector

import android.os.Build
import com.guoares.photoshow.data.local.DataSourceEntity
import com.guoares.photoshow.data.local.MediaItemEntity
import com.guoares.photoshow.data.local.SelectedFolderEntity
import com.guoares.photoshow.domain.model.MediaType
import com.guoares.photoshow.domain.model.RemoteEntry
import com.guoares.photoshow.domain.model.SourceCredentials
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

class MtPhotosConnector(
    private val source: DataSourceEntity,
    initialCredentials: SourceCredentials,
    httpClientFactory: HttpClientFactory,
    private val onCredentialsUpdated: (SourceCredentials) -> Unit = {}
) : MediaConnector {

    override val sourceId: String = source.id
    private val client = httpClientFactory.clientFor(source.allowSelfSignedSsl)
    private val json = Json { ignoreUnknownKeys = true }

    @Volatile
    private var credentials: SourceCredentials = initialCredentials

    private val config: MtPhotosConfig = MtPhotosParser.parseConfig(initialCredentials)
    private val parsedShare: ParsedShareInput? = if (config.authMode == MtPhotosAuthMode.SHARE_LINK) {
        MtPhotosParser.parseShareInput(initialCredentials.clientSecret)
    } else null

    private val sharePassword: String
        get() = credentials.password.ifBlank { parsedShare?.embeddedPwd.orEmpty() }

    private val baseUrl: String by lazy {
        val explicit = MtPhotosParser.normalizeBaseUrl(
            source.hostOrUrl,
            source.port ?: MtPhotosParser.DEFAULT_PORT
        )
        if (explicit.isNotBlank()) explicit else parsedShare?.baseUrl.orEmpty().trimEnd('/')
    }

    private val authMutex = Mutex()

    @Volatile
    private var cachedAuthCode: String = ""

    @Volatile
    private var authCodeFetchedAtMs: Long = 0L

    @Volatile
    private var cachedGalleryIds: String? = null

    private data class ShareSession(
        val kind: MtPhotosShareKind,
        val shareKey: String,
        val albumId: Long?,
        val title: String,
        val count: Int,
        val authCode: String,
        val expiresAtMs: Long,
        val homepageItems: List<MtShareHomepageItemDto> = emptyList(),
        val singleFile: MtFileRefDto? = null
    )

    private val shareSessions = ConcurrentHashMap<String, ShareSession>()

    private data class CachedStreamLink(
        val url: String,
        val expiresAtMs: Long
    )

    private val streamLinkCache = ConcurrentHashMap<String, CachedStreamLink>()

    private fun requireBaseUrl(): String {
        if (baseUrl.isBlank()) {
            val hint = if (config.authMode == MtPhotosAuthMode.SHARE_LINK) {
                "请填写包含完整域名的分享链接，或在「服务地址」中填写 MT Photos 地址"
            } else {
                "请先填写 MT Photos 服务地址（如 http://192.168.1.10:8063）"
            }
            throw IOException(hint)
        }
        return baseUrl
    }

    override suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val url = requireBaseUrl()
            when (config.authMode) {
                MtPhotosAuthMode.API_KEY -> {
                    val apiKey = credentials.token.trim()
                    if (apiKey.isBlank()) throw IOException("请填写 MT Photos API Key")
                    val serverVer = fetchServerVersion()
                    val userName = fetchUserLabel()
                    ensureAuthCode(forceRefresh = true)
                    val verText = if (serverVer.isNotBlank()) " · 版本 $serverVer" else ""
                    val userText = if (userName.isNotBlank()) "用户 $userName" else "API Key 验证通过"
                    "MT Photos 连接成功（$userText$verText）"
                }

                MtPhotosAuthMode.PASSWORD -> {
                    val hasOtp = credentials.clientId.trim().isNotBlank()
                    ensureAccessToken(forceRefresh = hasOtp)
                    val userName = fetchUserLabel()
                    ensureAuthCode(forceRefresh = true)
                    val ver = fetchServerVersion()
                    val verText = if (ver.isNotBlank()) " · 版本 $ver" else ""
                    val userText = if (userName.isNotBlank()) userName else credentials.username.trim()
                    "MT Photos 登录成功（$userText$verText · 已缓存 365 天免密会话）"
                }

                MtPhotosAuthMode.SHARE_LINK -> {
                    val share = parsedShare
                        ?: throw IOException("请粘贴 MT Photos 分享链接或分享码")
                    val session = ensureShareSession(share.shareKey, share.kind, forceRefresh = true)
                    when (session.kind) {
                        MtPhotosShareKind.HOMEPAGE ->
                            "MT Photos 分享主页连接成功（《${session.title.ifBlank { "分享主页" }}》· ${session.homepageItems.size} 个子项目）"
                        else ->
                            "MT Photos 分享连接成功（《${session.title.ifBlank { "分享相册" }}》· 共 ${session.count} 项，地址：$url）"
                    }
                }
            }
        }
    }

    override suspend fun listDirectory(path: String): Result<List<RemoteEntry>> = withContext(Dispatchers.IO) {
        runCatching {
            requireBaseUrl()
            val clean = path.trim().trim('/')
            if (config.authMode == MtPhotosAuthMode.SHARE_LINK) {
                listShareDirectory(clean)
            } else {
                listAuthenticatedDirectory(clean)
            }
        }
    }

    private suspend fun listShareDirectory(cleanPath: String): List<RemoteEntry> {
        val share = parsedShare ?: throw IOException("请先配置 MT Photos 分享链接")
        val pwd = sharePassword
        val rootSession = ensureShareSession(share.shareKey, share.kind, forceRefresh = false)

        if (cleanPath.isEmpty()) {
            return when (rootSession.kind) {
                MtPhotosShareKind.HOMEPAGE -> {
                    rootSession.homepageItems.map { item ->
                        val prefix = if (item.targetType == "file_share") {
                            MtPhotosParser.PREFIX_SHARE_FILES
                        } else {
                            MtPhotosParser.PREFIX_SHARE_ALBUM
                        }
                        val subPath = "$prefix${item.key}"
                        val lockHint = if (item.passwordRequired) " [需提取码]" else ""
                        RemoteEntry(
                            id = subPath,
                            name = "${item.title} (${item.count})$lockHint",
                            path = subPath,
                            isDirectory = true
                        )
                    }
                }
                MtPhotosShareKind.FILES_LINK -> {
                    val refs = fetchShareFilesLinkRefs(rootSession.shareKey, pwd, rootSession.singleFile)
                    toPreviewRemoteEntries(
                        refs = refs.take(PREVIEW_LIMIT),
                        authCode = rootSession.authCode,
                        albumId = null,
                        shareKey = rootSession.shareKey
                    )
                }
                else -> {
                    val refs = fetchShareAlbumRefs(rootSession.shareKey, pwd, hydrateLimit = PREVIEW_LIMIT)
                    toPreviewRemoteEntries(
                        refs = refs.take(PREVIEW_LIMIT),
                        authCode = rootSession.authCode,
                        albumId = rootSession.albumId,
                        shareKey = rootSession.shareKey
                    )
                }
            }
        }

        return when {
            cleanPath.startsWith(MtPhotosParser.PREFIX_SHARE_ALBUM) -> {
                val key = cleanPath.removePrefix(MtPhotosParser.PREFIX_SHARE_ALBUM)
                val subSession = ensureShareSession(key, MtPhotosShareKind.ALBUM, forceRefresh = false)
                val refs = fetchShareAlbumRefs(key, pwd, hydrateLimit = PREVIEW_LIMIT)
                toPreviewRemoteEntries(
                    refs = refs.take(PREVIEW_LIMIT),
                    authCode = subSession.authCode,
                    albumId = subSession.albumId,
                    shareKey = key
                )
            }
            cleanPath.startsWith(MtPhotosParser.PREFIX_SHARE_FILES) -> {
                val key = cleanPath.removePrefix(MtPhotosParser.PREFIX_SHARE_FILES)
                val subSession = ensureShareSession(key, MtPhotosShareKind.FILES_LINK, forceRefresh = false)
                val refs = fetchShareFilesLinkRefs(key, pwd, subSession.singleFile)
                toPreviewRemoteEntries(
                    refs = refs.take(PREVIEW_LIMIT),
                    authCode = subSession.authCode,
                    albumId = null,
                    shareKey = key
                )
            }
            else -> emptyList()
        }
    }

    private suspend fun listAuthenticatedDirectory(cleanPath: String): List<RemoteEntry> {
        if (cleanPath.isEmpty()) {
            return listOf(
                RemoteEntry(
                    id = MtPhotosParser.ROOT_ALBUMS,
                    name = "我的相册 & 收藏夹",
                    path = MtPhotosParser.ROOT_ALBUMS,
                    isDirectory = true
                ),
                RemoteEntry(
                    id = MtPhotosParser.ROOT_FOLDERS,
                    name = "文件夹视图（NAS 目录）",
                    path = MtPhotosParser.ROOT_FOLDERS,
                    isDirectory = true
                ),
                RemoteEntry(
                    id = MtPhotosParser.ROOT_PEOPLE,
                    name = "人物相册",
                    path = MtPhotosParser.ROOT_PEOPLE,
                    isDirectory = true
                ),
                RemoteEntry(
                    id = MtPhotosParser.ROOT_LOCATIONS,
                    name = "地点相册",
                    path = MtPhotosParser.ROOT_LOCATIONS,
                    isDirectory = true
                ),
                RemoteEntry(
                    id = MtPhotosParser.ROOT_TIMELINE,
                    name = "按月时间线（勾选可全库同步）",
                    path = MtPhotosParser.ROOT_TIMELINE,
                    isDirectory = true
                )
            )
        }

        return when {
            cleanPath == MtPhotosParser.ROOT_ALBUMS -> {
                fetchAlbumsList().map { album ->
                    val entryId = "${MtPhotosParser.PREFIX_ALBUM}${album.id}"
                    RemoteEntry(
                        id = entryId,
                        name = "${album.name} (${album.count})",
                        path = entryId,
                        isDirectory = true
                    )
                }
            }

            cleanPath.startsWith(MtPhotosParser.PREFIX_ALBUM) -> {
                val albumId = cleanPath.removePrefix(MtPhotosParser.PREFIX_ALBUM).toLongOrNull()
                    ?: return emptyList()
                val refs = fetchAlbumFlatRefs(albumId)
                val hydrated = hydrateFilesInfo(refs.take(PREVIEW_LIMIT), albumId = albumId)
                val authCode = ensureAuthCode()
                toPreviewRemoteEntries(hydrated, authCode = authCode, albumId = albumId)
            }

            cleanPath == MtPhotosParser.ROOT_FOLDERS -> {
                val page = fetchFolderPage(null)
                val authCode = ensureAuthCode()
                val dirEntries = page.folders.map { folder ->
                    val entryId = "${MtPhotosParser.PREFIX_FOLDER}${folder.id}"
                    val label = if (folder.subFileNum > 0) "${folder.name} (${folder.subFileNum})" else folder.name
                    RemoteEntry(
                        id = entryId,
                        name = label,
                        path = entryId,
                        isDirectory = true,
                        modifiedAt = folder.mtimeMs
                    )
                }
                val fileEntries = if (page.files.isNotEmpty()) {
                    val hydrated = hydrateFilesInfo(page.files.take(PREVIEW_LIMIT))
                    toPreviewRemoteEntries(hydrated, authCode = authCode)
                } else emptyList()
                dirEntries + fileEntries
            }

            cleanPath.startsWith(MtPhotosParser.PREFIX_FOLDER) -> {
                val folderId = cleanPath.removePrefix(MtPhotosParser.PREFIX_FOLDER).toLongOrNull()
                    ?: return emptyList()
                val page = fetchFolderPage(folderId)
                val authCode = ensureAuthCode()
                val dirEntries = page.folders.map { folder ->
                    val entryId = "${MtPhotosParser.PREFIX_FOLDER}${folder.id}"
                    val label = if (folder.subFileNum > 0) "${folder.name} (${folder.subFileNum})" else folder.name
                    RemoteEntry(
                        id = entryId,
                        name = label,
                        path = entryId,
                        isDirectory = true,
                        modifiedAt = folder.mtimeMs
                    )
                }
                val fileEntries = if (page.files.isNotEmpty()) {
                    val hydrated = hydrateFilesInfo(page.files.take(PREVIEW_LIMIT))
                    toPreviewRemoteEntries(hydrated, authCode = authCode)
                } else emptyList()
                dirEntries + fileEntries
            }

            cleanPath == MtPhotosParser.ROOT_PEOPLE -> {
                fetchPeopleList().map { person ->
                    val entryId = "${MtPhotosParser.PREFIX_PERSON}${person.id}"
                    RemoteEntry(
                        id = entryId,
                        name = "${person.name} (${person.fileNum})",
                        path = entryId,
                        isDirectory = true
                    )
                }
            }

            cleanPath.startsWith(MtPhotosParser.PREFIX_PERSON) -> {
                val personId = cleanPath.removePrefix(MtPhotosParser.PREFIX_PERSON).toLongOrNull()
                    ?: return emptyList()
                val refs = fetchPersonFileRefs(personId)
                val hydrated = hydrateFilesInfo(refs.take(PREVIEW_LIMIT))
                val authCode = ensureAuthCode()
                toPreviewRemoteEntries(hydrated, authCode = authCode)
            }

            cleanPath == MtPhotosParser.ROOT_LOCATIONS -> {
                fetchAddressList().map { addr ->
                    val entryId = if (addr.groupType.equals("country", ignoreCase = true) && addr.countryCode.isNotBlank()) {
                        "${MtPhotosParser.PREFIX_LOC_COUNTRY}${addr.countryCode}:${addr.name}"
                    } else {
                        "${MtPhotosParser.PREFIX_LOC_CITY}${addr.name}"
                    }
                    RemoteEntry(
                        id = entryId,
                        name = "${addr.name} (${addr.count})",
                        path = entryId,
                        isDirectory = true
                    )
                }
            }

            cleanPath.startsWith(MtPhotosParser.PREFIX_LOC_CITY) ||
                cleanPath.startsWith(MtPhotosParser.PREFIX_LOC_COUNTRY) -> {
                val (refs, _) = fetchLocationRefs(cleanPath)
                val hydrated = hydrateFilesInfo(refs.take(PREVIEW_LIMIT))
                val authCode = ensureAuthCode()
                toPreviewRemoteEntries(hydrated, authCode = authCode)
            }

            cleanPath == MtPhotosParser.ROOT_TIMELINE -> {
                fetchTimelineMonths().map { m ->
                    val entryId = "${MtPhotosParser.PREFIX_MONTH}${m.month}"
                    RemoteEntry(
                        id = entryId,
                        name = "${m.month} (${m.count})",
                        path = entryId,
                        isDirectory = true
                    )
                }
            }

            cleanPath.startsWith(MtPhotosParser.PREFIX_MONTH) -> {
                val month = cleanPath.removePrefix(MtPhotosParser.PREFIX_MONTH)
                val refs = fetchTimelineMonthRefs(month)
                val hydrated = hydrateFilesInfo(refs.take(PREVIEW_LIMIT))
                val authCode = ensureAuthCode()
                toPreviewRemoteEntries(hydrated, authCode = authCode)
            }

            else -> emptyList()
        }
    }

    override suspend fun scanMedia(
        folders: List<SelectedFolderEntity>,
        onProgress: (scannedCount: Int) -> Unit
    ): Result<List<MediaItemEntity>> = withContext(Dispatchers.IO) {
        runCatching {
            requireBaseUrl()
            val collected = LinkedHashMap<String, MediaItemEntity>()
            if (config.authMode == MtPhotosAuthMode.SHARE_LINK) {
                scanShareMedia(folders, collected, onProgress)
            } else {
                scanAuthenticatedMedia(folders, collected, onProgress)
            }
            onProgress(collected.size)
            collected.values.toList()
        }
    }

    private suspend fun scanShareMedia(
        folders: List<SelectedFolderEntity>,
        collected: LinkedHashMap<String, MediaItemEntity>,
        onProgress: (Int) -> Unit
    ) {
        val share = parsedShare ?: throw IOException("请先配置 MT Photos 分享链接")
        val pwd = sharePassword
        val rootSession = ensureShareSession(share.shareKey, share.kind, forceRefresh = false)

        val targets = if (folders.isEmpty()) {
            if (rootSession.kind == MtPhotosShareKind.HOMEPAGE) {
                rootSession.homepageItems
                    .filter { !it.passwordRequired }
                    .map { item ->
                        if (item.targetType == "file_share") {
                            "${MtPhotosParser.PREFIX_SHARE_FILES}${item.key}"
                        } else {
                            "${MtPhotosParser.PREFIX_SHARE_ALBUM}${item.key}"
                        }
                    }
            } else {
                listOf("")
            }
        } else {
            folders.map { it.folderId.ifBlank { it.folderPath }.trim().trim('/') }
        }

        for (target in targets) {
            when {
                target.isEmpty() -> {
                    when (rootSession.kind) {
                        MtPhotosShareKind.HOMEPAGE -> {
                            for (item in rootSession.homepageItems.filter { !it.passwordRequired }) {
                                if (item.targetType == "file_share") {
                                    val sub = ensureShareSession(item.key, MtPhotosShareKind.FILES_LINK, false)
                                    val refs = fetchShareFilesLinkRefs(item.key, pwd, sub.singleFile)
                                    collectShareRefs(refs, "share_files:${item.key}", sub, null, collected, onProgress)
                                } else {
                                    val sub = ensureShareSession(item.key, MtPhotosShareKind.ALBUM, false)
                                    val refs = fetchShareAlbumRefs(item.key, pwd, hydrateLimit = Int.MAX_VALUE)
                                    collectShareRefs(refs, "share_album:${item.key}", sub, pwd, collected, onProgress)
                                }
                            }
                        }
                        MtPhotosShareKind.FILES_LINK -> {
                            val refs = fetchShareFilesLinkRefs(rootSession.shareKey, pwd, rootSession.singleFile)
                            collectShareRefs(refs, "", rootSession, null, collected, onProgress)
                        }
                        else -> {
                            val refs = fetchShareAlbumRefs(rootSession.shareKey, pwd, hydrateLimit = Int.MAX_VALUE)
                            collectShareRefs(refs, "", rootSession, pwd, collected, onProgress)
                        }
                    }
                }
                target.startsWith(MtPhotosParser.PREFIX_SHARE_ALBUM) -> {
                    val key = target.removePrefix(MtPhotosParser.PREFIX_SHARE_ALBUM)
                    val sub = ensureShareSession(key, MtPhotosShareKind.ALBUM, false)
                    val refs = fetchShareAlbumRefs(key, pwd, hydrateLimit = Int.MAX_VALUE)
                    collectShareRefs(refs, target, sub, pwd, collected, onProgress)
                }
                target.startsWith(MtPhotosParser.PREFIX_SHARE_FILES) -> {
                    val key = target.removePrefix(MtPhotosParser.PREFIX_SHARE_FILES)
                    val sub = ensureShareSession(key, MtPhotosShareKind.FILES_LINK, false)
                    val refs = fetchShareFilesLinkRefs(key, pwd, sub.singleFile)
                    collectShareRefs(refs, target, sub, null, collected, onProgress)
                }
            }
        }
    }

    private suspend fun scanAuthenticatedMedia(
        folders: List<SelectedFolderEntity>,
        collected: LinkedHashMap<String, MediaItemEntity>,
        onProgress: (Int) -> Unit
    ) {
        val effectiveFolders = if (folders.isEmpty()) {
            listOf(
                SelectedFolderEntity(
                    id = "default_timeline",
                    sourceId = sourceId,
                    folderPath = MtPhotosParser.ROOT_TIMELINE,
                    folderId = MtPhotosParser.ROOT_TIMELINE,
                    displayName = "全部时间线"
                )
            )
        } else folders

        for (folder in effectiveFolders) {
            val target = folder.folderId.ifBlank { folder.folderPath }.trim().trim('/')
            when {
                target.startsWith(MtPhotosParser.PREFIX_ALBUM) -> {
                    val albumId = target.removePrefix(MtPhotosParser.PREFIX_ALBUM).toLongOrNull() ?: continue
                    val refs = fetchAlbumFlatRefs(albumId)
                    hydrateAndCollectAuth(refs, target, albumId = albumId, defaultLocation = null, collected, onProgress)
                }

                target == MtPhotosParser.ROOT_ALBUMS -> {
                    for (album in fetchAlbumsList()) {
                        val refs = fetchAlbumFlatRefs(album.id)
                        hydrateAndCollectAuth(
                            refs,
                            "${MtPhotosParser.PREFIX_ALBUM}${album.id}",
                            albumId = album.id,
                            defaultLocation = null,
                            collected,
                            onProgress
                        )
                    }
                }

                target.startsWith(MtPhotosParser.PREFIX_FOLDER) -> {
                    val folderId = target.removePrefix(MtPhotosParser.PREFIX_FOLDER).toLongOrNull() ?: continue
                    val refs = fetchFolderFilesRefs(folderId, includeSub = folder.includeSubfolders)
                    hydrateAndCollectAuth(refs, target, albumId = null, defaultLocation = null, collected, onProgress)
                }

                target == MtPhotosParser.ROOT_FOLDERS -> {
                    val rootPage = fetchFolderPage(null)
                    hydrateAndCollectAuth(rootPage.files, target, albumId = null, defaultLocation = null, collected, onProgress)
                    for (f in rootPage.folders) {
                        val refs = fetchFolderFilesRefs(f.id, includeSub = folder.includeSubfolders)
                        hydrateAndCollectAuth(
                            refs,
                            "${MtPhotosParser.PREFIX_FOLDER}${f.id}",
                            albumId = null,
                            defaultLocation = null,
                            collected,
                            onProgress
                        )
                    }
                }

                target.startsWith(MtPhotosParser.PREFIX_PERSON) -> {
                    val personId = target.removePrefix(MtPhotosParser.PREFIX_PERSON).toLongOrNull() ?: continue
                    val refs = fetchPersonFileRefs(personId)
                    hydrateAndCollectAuth(refs, target, albumId = null, defaultLocation = null, collected, onProgress)
                }

                target.startsWith(MtPhotosParser.PREFIX_LOC_CITY) ||
                    target.startsWith(MtPhotosParser.PREFIX_LOC_COUNTRY) -> {
                    val (refs, locName) = fetchLocationRefs(target)
                    hydrateAndCollectAuth(refs, target, albumId = null, defaultLocation = locName, collected, onProgress)
                }

                target.startsWith(MtPhotosParser.PREFIX_MONTH) -> {
                    val month = target.removePrefix(MtPhotosParser.PREFIX_MONTH)
                    val refs = fetchTimelineMonthRefs(month)
                    hydrateAndCollectAuth(refs, target, albumId = null, defaultLocation = null, collected, onProgress)
                }

                target == MtPhotosParser.ROOT_TIMELINE || target.isEmpty() -> {
                    val months = fetchTimelineMonths()
                    for (m in months) {
                        val refs = fetchTimelineMonthRefs(m.month)
                        hydrateAndCollectAuth(
                            refs,
                            "${MtPhotosParser.PREFIX_MONTH}${m.month}",
                            albumId = null,
                            defaultLocation = null,
                            collected,
                            onProgress
                        )
                    }
                }
            }
        }
    }

    override suspend fun openThumbnailStream(item: MediaItemEntity): StreamHandle? = withContext(Dispatchers.IO) {
        val urlBase = runCatching { requireBaseUrl() }.getOrNull() ?: return@withContext null
        val meta = MtPhotosParser.parseItemMeta(item.extraMeta)
        val headers = mediaRequestHeaders()

        runCatching {
            openStreamWithAuthCodeRetry(meta, headers) { authCode, albumId ->
                MtPhotosParser.buildThumbnailUrl(
                    baseUrl = urlBase,
                    fileId = item.remoteId,
                    md5 = meta.md5,
                    mediaType = item.mediaType,
                    authCode = authCode,
                    albumId = albumId
                )
            }
        }.getOrElse { firstErr ->
            if (item.mediaType == MediaType.VIDEO) {
                runCatching {
                    openStreamWithAuthCodeRetry(meta, headers) { authCode, albumId ->
                        MtPhotosParser.buildThumbnailUrl(
                            baseUrl = urlBase,
                            fileId = item.remoteId,
                            md5 = meta.md5,
                            mediaType = MediaType.PHOTO,
                            authCode = authCode,
                            albumId = albumId
                        )
                    }
                }.getOrNull()
            } else {
                null
            }
        }
    }

    override suspend fun openMediaStream(
        item: MediaItemEntity,
        offset: Long,
        length: Long
    ): StreamHandle = withContext(Dispatchers.IO) {
        val urlBase = requireBaseUrl()
        val meta = MtPhotosParser.parseItemMeta(item.extraMeta)
        val headers = mediaRequestHeaders()

        if (item.mediaType == MediaType.VIDEO) {
            if (config.authMode != MtPhotosAuthMode.SHARE_LINK) {
                val streamUrl = runCatching { getOrFetchVideoStreamLink(item.remoteId, meta.albumId) }.getOrNull()
                if (!streamUrl.isNullOrBlank()) {
                    val sameOriginHeaders = if (streamUrl.startsWith(urlBase, ignoreCase = true)) headers else emptyMap()
                    val firstTry = runCatching {
                        HttpClientFactory.openHttpStream(
                            client = client,
                            url = streamUrl,
                            headers = sameOriginHeaders,
                            offset = offset,
                            length = length
                        )
                    }
                    if (firstTry.isSuccess) return@withContext firstTry.getOrThrow()
                    val errMsg = firstTry.exceptionOrNull()?.message.orEmpty()
                    if (errMsg.startsWith("HTTP 401") || errMsg.startsWith("HTTP 403") || errMsg.startsWith("HTTP 404") || errMsg.startsWith("HTTP 410")) {
                        streamLinkCache.remove(item.remoteId)
                        val refreshed = runCatching { getOrFetchVideoStreamLink(item.remoteId, meta.albumId, forceRefresh = true) }.getOrNull()
                        if (!refreshed.isNullOrBlank()) {
                            val retry = runCatching {
                                HttpClientFactory.openHttpStream(
                                    client = client,
                                    url = refreshed,
                                    headers = if (refreshed.startsWith(urlBase, ignoreCase = true)) headers else emptyMap(),
                                    offset = offset,
                                    length = length
                                )
                            }
                            if (retry.isSuccess) return@withContext retry.getOrThrow()
                        }
                    }
                }
            }
            return@withContext openStreamWithAuthCodeRetry(meta, headers, offset, length) { authCode, albumId ->
                MtPhotosParser.buildDirectFileUrl(
                    baseUrl = urlBase,
                    fileId = item.remoteId,
                    md5 = meta.md5,
                    authCode = authCode,
                    type = "ori",
                    albumId = albumId
                )
            }
        }

        // Photo path: Original-first with API < 28 HEIC and RAW transparent fallback
        var lastError: Throwable? = null
        val (_, initialAlbumId) = resolveMediaAuth(meta, forceRefresh = false)
        val candidateCount = MtPhotosParser.buildPhotoUrls(
            baseUrl = urlBase,
            fileId = item.remoteId,
            md5 = meta.md5,
            fileName = item.name,
            fileType = meta.fileType,
            authCode = "placeholder",
            sdkInt = Build.VERSION.SDK_INT,
            albumId = initialAlbumId
        ).size

        for (idx in 0 until candidateCount) {
            try {
                return@withContext openStreamWithAuthCodeRetry(meta, headers, offset, length) { authCode, albumId ->
                    val urls = MtPhotosParser.buildPhotoUrls(
                        baseUrl = urlBase,
                        fileId = item.remoteId,
                        md5 = meta.md5,
                        fileName = item.name,
                        fileType = meta.fileType,
                        authCode = authCode,
                        sdkInt = Build.VERSION.SDK_INT,
                        albumId = albumId
                    )
                    urls[idx]
                }
            } catch (t: Throwable) {
                lastError = t
            }
        }
        throw (lastError ?: IOException("读取 MT Photos 原图流失败: ${item.name}"))
    }

    private suspend fun openStreamWithAuthCodeRetry(
        meta: MtPhotosItemMeta,
        headers: Map<String, String>,
        offset: Long = 0L,
        length: Long = -1L,
        urlBuilder: (authCode: String, albumId: Long?) -> String
    ): StreamHandle {
        val (authCode, albumId) = resolveMediaAuth(meta, forceRefresh = false)
        val url = urlBuilder(authCode, albumId)
        return try {
            HttpClientFactory.openHttpStream(client, url, headers, offset, length)
        } catch (err: IOException) {
            val msg = err.message.orEmpty()
            if (msg.startsWith("HTTP 401 ") || msg.startsWith("HTTP 403 ")) {
                val (freshAuthCode, freshAlbumId) = resolveMediaAuth(meta, forceRefresh = true)
                val retryUrl = urlBuilder(freshAuthCode, freshAlbumId)
                HttpClientFactory.openHttpStream(client, retryUrl, headers, offset, length)
            } else {
                throw err
            }
        }
    }

    private suspend fun mediaRequestHeaders(): Map<String, String> {
        return when (config.authMode) {
            MtPhotosAuthMode.API_KEY -> mapOf("x-api-key" to credentials.token.trim())
            MtPhotosAuthMode.PASSWORD -> {
                val token = ensureAccessToken(forceRefresh = false)
                mapOf("Authorization" to "Bearer $token")
            }
            MtPhotosAuthMode.SHARE_LINK -> emptyMap()
        }
    }

    private suspend fun resolveMediaAuth(meta: MtPhotosItemMeta, forceRefresh: Boolean): Pair<String, Long?> {
        if (config.authMode == MtPhotosAuthMode.SHARE_LINK) {
            val key = meta.shareKey?.takeIf { it.isNotBlank() } ?: parsedShare?.shareKey
                ?: throw IOException("缺少分享会话 Key")
            val existingKind = shareSessions[key]?.kind ?: parsedShare?.kind ?: MtPhotosShareKind.AUTO
            val session = ensureShareSession(key, existingKind, forceRefresh = forceRefresh)
            return session.authCode to (meta.albumId ?: session.albumId)
        }
        val authCode = ensureAuthCode(forceRefresh = forceRefresh)
        return authCode to meta.albumId
    }

    private suspend fun getOrFetchVideoStreamLink(
        fileId: String,
        albumId: Long?,
        forceRefresh: Boolean = false
    ): String {
        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            val cached = streamLinkCache[fileId]
            if (cached != null && now < cached.expiresAtMs - 30_000L) {
                return cached.url
            }
        }
        val base = requireBaseUrl()
        val path = buildString {
            append("/gateway/fileStreamLink/").append(fileId)
            if (albumId != null && albumId > 0L) {
                append("?shareAlbumId=").append(albumId)
            }
        }
        val raw = executeAuthGet(path)
        val obj = json.parseToJsonElement(raw).jsonObject
        val link = obj["link"]?.jsonPrimitive?.contentOrNull?.trim().orEmpty()
        if (link.isBlank()) throw IOException("未返回视频串流地址")
        val ttlSec = obj["ttl"]?.jsonPrimitive?.longOrNull ?: 600L
        val resolved = MtPhotosParser.resolveStreamLink(base, link)
        val ttlMs = (ttlSec * 1000L).coerceAtLeast(60_000L)
        streamLinkCache[fileId] = CachedStreamLink(url = resolved, expiresAtMs = now + ttlMs)
        return resolved
    }

    private suspend fun ensureAccessToken(forceRefresh: Boolean): String {
        val current = credentials.token.trim()
        if (!forceRefresh && current.isNotBlank()) return current

        return authMutex.withLock {
            val latest = credentials.token.trim()
            if (!forceRefresh && latest.isNotBlank()) return@withLock latest

            val base = requireBaseUrl()
            val storedRefresh = credentials.refreshToken.trim()
            if (forceRefresh && storedRefresh.isNotBlank()) {
                val refreshPayload = buildJsonObject {
                    put("token", storedRefresh)
                }.toString()
                val refreshReq = Request.Builder()
                    .url("$base/auth/refresh")
                    .post(refreshPayload.toRequestBody(JSON_MEDIA_TYPE))
                    .build()
                val refreshed = runCatching {
                    client.newCall(refreshReq).execute().use { resp ->
                        if (!resp.isSuccessful) return@use null
                        val body = resp.body?.string().orEmpty()
                        json.parseToJsonElement(body).jsonObject
                    }
                }.getOrNull()
                if (refreshed != null) {
                    val newAccess = refreshed["access_token"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    if (newAccess.isNotBlank()) {
                        val newRefresh = refreshed["refresh_token"]?.jsonPrimitive?.contentOrNull ?: storedRefresh
                        val newAuthCode = refreshed["auth_code"]?.jsonPrimitive?.contentOrNull.orEmpty()
                        if (newAuthCode.isNotBlank()) {
                            cachedAuthCode = newAuthCode
                            authCodeFetchedAtMs = System.currentTimeMillis()
                        }
                        val updatedCreds = credentials.copy(
                            token = newAccess,
                            refreshToken = newRefresh,
                            clientId = ""
                        )
                        credentials = updatedCreds
                        onCredentialsUpdated(updatedCreds)
                        return@withLock newAccess
                    }
                }
            }

            val user = credentials.username.trim()
            val pass = credentials.password
            if (user.isBlank() || pass.isEmpty()) {
                throw IOException("请填写 MT Photos 用户名和密码")
            }
            val otp = credentials.clientId.trim()
            val loginPayload = buildJsonObject {
                put("username", user)
                put("password", pass)
                if (otp.isNotBlank()) put("otp", otp)
                put("dev", true)
            }.toString()
            val loginReq = Request.Builder()
                .url("$base/auth/login")
                .post(loginPayload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            client.newCall(loginReq).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("MT Photos 登录失败: HTTP ${resp.code} ${extractErrorMsg(raw)}")
                }
                val obj = json.parseToJsonElement(raw).jsonObject
                val newAccess = obj["access_token"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (newAccess.isBlank()) {
                    val msg = obj["msg"]?.jsonPrimitive?.contentOrNull ?: obj["message"]?.jsonPrimitive?.contentOrNull
                    throw IOException("MT Photos 登录失败: ${msg ?: raw.take(150)}")
                }
                val newRefresh = obj["refresh_token"]?.jsonPrimitive?.contentOrNull.orEmpty()
                val newAuthCode = obj["auth_code"]?.jsonPrimitive?.contentOrNull.orEmpty()
                if (newAuthCode.isNotBlank()) {
                    cachedAuthCode = newAuthCode
                    authCodeFetchedAtMs = System.currentTimeMillis()
                }
                val updatedCreds = credentials.copy(
                    token = newAccess,
                    refreshToken = newRefresh,
                    clientId = ""
                )
                credentials = updatedCreds
                onCredentialsUpdated(updatedCreds)
                newAccess
            }
        }
    }

    private suspend fun ensureAuthCode(forceRefresh: Boolean = false): String {
        val now = System.currentTimeMillis()
        if (!forceRefresh && cachedAuthCode.isNotBlank() && now - authCodeFetchedAtMs < AUTH_CODE_TTL_MS) {
            return cachedAuthCode
        }
        return authMutex.withLock {
            val curTime = System.currentTimeMillis()
            if (!forceRefresh && cachedAuthCode.isNotBlank() && curTime - authCodeFetchedAtMs < AUTH_CODE_TTL_MS) {
                return@withLock cachedAuthCode
            }

            val base = requireBaseUrl()
            val payload = when (config.authMode) {
                MtPhotosAuthMode.API_KEY -> {
                    val apiKey = credentials.token.trim()
                    if (apiKey.isBlank()) throw IOException("请填写 MT Photos API Key")
                    buildJsonObject { put("api_key", apiKey) }.toString()
                }
                MtPhotosAuthMode.PASSWORD -> {
                    if (credentials.refreshToken.isBlank()) {
                        // Obtain token + refresh_token synchronously under authMutex is already unsafe to re-enter Mutex;
                        // so check refreshToken before or call login helper without re-locking.
                        ""
                    } else {
                        buildJsonObject { put("refresh_token", credentials.refreshToken.trim()) }.toString()
                    }
                }
                MtPhotosAuthMode.SHARE_LINK -> ""
            }

            if (config.authMode == MtPhotosAuthMode.PASSWORD && payload.isBlank()) {
                // Need initial login first outside mutex
                ""
            } else {
                val req = Request.Builder()
                    .url("$base/auth/auth_code")
                    .apply {
                        if (config.authMode == MtPhotosAuthMode.API_KEY) {
                            header("x-api-key", credentials.token.trim())
                        } else if (credentials.token.isNotBlank()) {
                            header("Authorization", "Bearer ${credentials.token.trim()}")
                        }
                    }
                    .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .build()
                val fetched = runCatching {
                    client.newCall(req).execute().use { resp ->
                        val raw = resp.body?.string().orEmpty()
                        if (!resp.isSuccessful) {
                            throw IOException("获取 auth_code 失败: HTTP ${resp.code} ${extractErrorMsg(raw)}")
                        }
                        val obj = json.parseToJsonElement(raw).jsonObject
                        obj["auth_code"]?.jsonPrimitive?.contentOrNull.orEmpty()
                    }
                }
                val code = fetched.getOrNull().orEmpty()
                if (code.isNotBlank()) {
                    cachedAuthCode = code
                    authCodeFetchedAtMs = System.currentTimeMillis()
                    return@withLock code
                }
                if (config.authMode == MtPhotosAuthMode.API_KEY) {
                    throw (fetched.exceptionOrNull() ?: IOException("MT Photos 未返回 auth_code，请确认 API Key 有效"))
                }
            }
            ""
        }.ifBlank {
            // PASSWORD mode fallback when refreshToken was missing or expired
            ensureAccessToken(forceRefresh = true)
            if (cachedAuthCode.isNotBlank()) {
                cachedAuthCode
            } else {
                val base = requireBaseUrl()
                val refresh = credentials.refreshToken.trim()
                val payload = buildJsonObject { put("refresh_token", refresh) }.toString()
                val req = Request.Builder()
                    .url("$base/auth/auth_code")
                    .header("Authorization", "Bearer ${credentials.token.trim()}")
                    .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                    .build()
                client.newCall(req).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        throw IOException("获取 MT Photos auth_code 失败: HTTP ${resp.code} ${extractErrorMsg(raw)}")
                    }
                    val obj = json.parseToJsonElement(raw).jsonObject
                    val code = obj["auth_code"]?.jsonPrimitive?.contentOrNull
                        ?: throw IOException("MT Photos 未返回 auth_code")
                    cachedAuthCode = code
                    authCodeFetchedAtMs = System.currentTimeMillis()
                    code
                }
            }
        }
    }

    private suspend fun ensureShareSession(
        shareKey: String,
        hintKind: MtPhotosShareKind,
        forceRefresh: Boolean
    ): ShareSession {
        val now = System.currentTimeMillis()
        if (!forceRefresh) {
            val cached = shareSessions[shareKey]
            if (cached != null && now < cached.expiresAtMs - 10L * 60_000L) {
                return cached
            }
        }
        return authMutex.withLock {
            val curNow = System.currentTimeMillis()
            if (!forceRefresh) {
                val cached = shareSessions[shareKey]
                if (cached != null && curNow < cached.expiresAtMs - 10L * 60_000L) {
                    return@withLock cached
                }
            }

            val base = requireBaseUrl()
            val pwd = sharePassword
            val pwdQuery = if (pwd.isNotBlank()) "?pwd=${MtPhotosParser.urlEncodeQuery(pwd)}" else ""

            fun throwIfShareError(msg: String?): Nothing? {
                if (msg.isNullOrBlank()) return null
                when (msg.trim().lowercase()) {
                    "need password", "password error", "wrong password" -> {
                        val hint = if (pwd.isBlank()) {
                            "该 MT Photos 分享链接设置了提取密码，请在「密码/提取码」栏填写后重试"
                        } else {
                            "分享提取密码错误，请核对后重试"
                        }
                        throw IOException(hint)
                    }
                    "expired" -> throw IOException("该 MT Photos 分享链接已过期")
                }
                return null
            }

            if (hintKind == MtPhotosShareKind.ALBUM || hintKind == MtPhotosShareKind.AUTO) {
                val albumReq = Request.Builder()
                    .url("$base/api-share/visit/album/${MtPhotosParser.urlEncodeQuery(shareKey)}$pwdQuery")
                    .build()
                val albumAttempt = client.newCall(albumReq).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) {
                        val dto = MtPhotosParser.parseShareAlbumVisit(raw, curNow)
                        throwIfShareError(dto.msg)
                        if (dto.msg == null && dto.authCode.isNotBlank()) {
                            ShareSession(
                                kind = MtPhotosShareKind.ALBUM,
                                shareKey = shareKey,
                                albumId = dto.albumId.takeIf { it > 0L },
                                title = dto.name,
                                count = dto.count,
                                authCode = dto.authCode,
                                expiresAtMs = dto.expiresInMs
                            )
                        } else null
                    } else if (hintKind == MtPhotosShareKind.ALBUM) {
                        throw IOException("访问分享相册失败: HTTP ${resp.code} ${extractErrorMsg(raw)}")
                    } else null
                }
                if (albumAttempt != null) {
                    shareSessions[shareKey] = albumAttempt
                    return@withLock albumAttempt
                }
            }

            if (hintKind == MtPhotosShareKind.HOMEPAGE || hintKind == MtPhotosShareKind.AUTO) {
                val homeReq = Request.Builder()
                    .url("$base/api-share-homepage/visit/${MtPhotosParser.urlEncodeQuery(shareKey)}$pwdQuery")
                    .build()
                val homeAttempt = client.newCall(homeReq).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) {
                        val dto = MtPhotosParser.parseShareHomepageVisit(raw, curNow)
                        throwIfShareError(dto.msg)
                        if (dto.msg == null && dto.authCode.isNotBlank()) {
                            ShareSession(
                                kind = MtPhotosShareKind.HOMEPAGE,
                                shareKey = shareKey,
                                albumId = null,
                                title = dto.title,
                                count = dto.items.size,
                                authCode = dto.authCode,
                                expiresAtMs = dto.expiresInMs,
                                homepageItems = dto.items
                            )
                        } else null
                    } else if (hintKind == MtPhotosShareKind.HOMEPAGE) {
                        throw IOException("访问分享主页失败: HTTP ${resp.code} ${extractErrorMsg(raw)}")
                    } else null
                }
                if (homeAttempt != null) {
                    shareSessions[shareKey] = homeAttempt
                    return@withLock homeAttempt
                }
            }

            if (hintKind == MtPhotosShareKind.FILES_LINK || hintKind == MtPhotosShareKind.AUTO) {
                val filesReq = Request.Builder()
                    .url("$base/api-share/visit/filesLink/${MtPhotosParser.urlEncodeQuery(shareKey)}$pwdQuery")
                    .post("{}".toRequestBody(JSON_MEDIA_TYPE))
                    .build()
                val filesAttempt = client.newCall(filesReq).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (resp.isSuccessful) {
                        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
                        val msg = obj?.get("msg")?.jsonPrimitive?.contentOrNull
                        throwIfShareError(msg)
                        val authCode = obj?.get("auth_code")?.jsonPrimitive?.contentOrNull.orEmpty()
                        if (msg.isNullOrBlank() && authCode.isNotBlank()) {
                            val singleFile = (obj?.get("file") as? JsonObject)?.let {
                                MtPhotosParser.parseFileRefObject(it)
                            }
                            ShareSession(
                                kind = MtPhotosShareKind.FILES_LINK,
                                shareKey = shareKey,
                                albumId = null,
                                title = singleFile?.fileName ?: "分享文件",
                                count = if (singleFile != null) 1 else 0,
                                authCode = authCode,
                                expiresAtMs = curNow + 12L * 3600L * 1000L,
                                singleFile = singleFile
                            )
                        } else null
                    } else if (hintKind == MtPhotosShareKind.FILES_LINK) {
                        throw IOException("访问文件分享失败: HTTP ${resp.code} ${extractErrorMsg(raw)}")
                    } else null
                }
                if (filesAttempt != null) {
                    shareSessions[shareKey] = filesAttempt
                    return@withLock filesAttempt
                }
            }

            throw IOException("未找到该 MT Photos 分享链接（可能已失效或地址有误）")
        }
    }

    private suspend fun executeAuthGet(pathAndQuery: String, retryOn401: Boolean = true): String {
        val base = requireBaseUrl()
        val reqBuilder = Request.Builder().url("$base$pathAndQuery")
        when (config.authMode) {
            MtPhotosAuthMode.API_KEY -> reqBuilder.header("x-api-key", credentials.token.trim())
            MtPhotosAuthMode.PASSWORD -> reqBuilder.header("Authorization", "Bearer ${ensureAccessToken(false)}")
            MtPhotosAuthMode.SHARE_LINK -> Unit
        }
        return client.newCall(reqBuilder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (resp.code == 401 && retryOn401 && config.authMode == MtPhotosAuthMode.PASSWORD) {
                ensureAccessToken(forceRefresh = true)
                return executeAuthGet(pathAndQuery, retryOn401 = false)
            }
            if (!resp.isSuccessful) {
                throw IOException("MT Photos 请求失败 ($pathAndQuery): HTTP ${resp.code} ${extractErrorMsg(raw)}")
            }
            raw
        }
    }

    private suspend fun executeAuthPost(pathAndQuery: String, jsonBody: String, retryOn401: Boolean = true): String {
        val base = requireBaseUrl()
        val reqBuilder = Request.Builder()
            .url("$base$pathAndQuery")
            .post(jsonBody.toRequestBody(JSON_MEDIA_TYPE))
        when (config.authMode) {
            MtPhotosAuthMode.API_KEY -> reqBuilder.header("x-api-key", credentials.token.trim())
            MtPhotosAuthMode.PASSWORD -> reqBuilder.header("Authorization", "Bearer ${ensureAccessToken(false)}")
            MtPhotosAuthMode.SHARE_LINK -> Unit
        }
        return client.newCall(reqBuilder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (resp.code == 401 && retryOn401 && config.authMode == MtPhotosAuthMode.PASSWORD) {
                ensureAccessToken(forceRefresh = true)
                return executeAuthPost(pathAndQuery, jsonBody, retryOn401 = false)
            }
            if (!resp.isSuccessful) {
                throw IOException("MT Photos 请求失败 ($pathAndQuery): HTTP ${resp.code} ${extractErrorMsg(raw)}")
            }
            raw
        }
    }

    private fun fetchServerVersion(): String = runCatching {
        val base = requireBaseUrl()
        client.newCall(Request.Builder().url("$base/api-info").build()).execute().use { resp ->
            if (!resp.isSuccessful) return@use ""
            val obj = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
            obj["version"]?.jsonPrimitive?.contentOrNull.orEmpty()
        }
    }.getOrDefault("")

    private suspend fun fetchUserLabel(): String {
        val userRaw = runCatching { executeAuthGet("/gateway/userInfo") }.getOrNull()
        if (!userRaw.isNullOrBlank()) {
            val obj = runCatching { json.parseToJsonElement(userRaw).jsonObject }.getOrNull()
            val nick = obj?.get("nickname")?.jsonPrimitive?.contentOrNull.orEmpty()
            val uname = obj?.get("username")?.jsonPrimitive?.contentOrNull.orEmpty()
            if (nick.isNotBlank() || uname.isNotBlank()) return nick.ifBlank { uname }
        }
        // Fallback probe on /api-album so we verify real API access even if userInfo differs across versions
        executeAuthGet("/api-album")
        return ""
    }

    private suspend fun getGalleryIdsParam(): String {
        cachedGalleryIds?.let { return it }
        val raw = runCatching { executeAuthGet("/gateway/myGalleryList") }.getOrNull().orEmpty()
        val ids = runCatching {
            json.parseToJsonElement(raw).jsonArray.mapNotNull { el ->
                (el as? JsonObject)?.get("id")?.jsonPrimitive?.longOrNull?.toString()
                    ?: (el as? JsonObject)?.get("id")?.jsonPrimitive?.contentOrNull
            }
        }.getOrDefault(emptyList())
        val joined = ids.joinToString("_")
        cachedGalleryIds = joined
        return joined
    }

    private suspend fun fetchAlbumsList(): List<MtAlbumDto> =
        MtPhotosParser.parseAlbums(executeAuthGet("/api-album"))

    private suspend fun fetchAlbumFlatRefs(albumId: Long): List<MtFileRefDto> =
        MtPhotosParser.parseGroupedOrFlatFileRefs(executeAuthGet("/api-album/filesFlat/$albumId"))

    private suspend fun fetchFolderPage(folderId: Long?): MtFolderPageDto {
        val path = if (folderId == null) "/gateway/folders/root" else "/gateway/foldersV2/$folderId"
        return MtPhotosParser.parseFolderPage(executeAuthGet(path))
    }

    private suspend fun fetchFolderFilesRefs(folderId: Long, includeSub: Boolean): List<MtFileRefDto> {
        val query = if (includeSub) "" else "?withSub=no"
        return MtPhotosParser.parseGroupedOrFlatFileRefs(executeAuthGet("/gateway/folderFiles/$folderId$query"))
    }

    private suspend fun fetchPeopleList(): List<MtPersonDto> {
        val galleryIds = MtPhotosParser.urlEncodeQuery(getGalleryIdsParam())
        val raw = runCatching {
            executeAuthGet("/gateway/peopleList?galleryIds=$galleryIds&type=")
        }.getOrElse {
            executeAuthGet("/gateway/peopleList?galleryIds=$galleryIds&type=all")
        }
        return MtPhotosParser.parsePeopleList(raw)
    }

    private suspend fun fetchPersonFileRefs(personId: Long): List<MtFileRefDto> =
        MtPhotosParser.parseGroupedOrFlatFileRefs(executeAuthGet("/gateway/peopleFileListV2?peopleId=$personId"))

    private suspend fun fetchAddressList(): List<MtAddressDto> {
        val galleryIds = MtPhotosParser.urlEncodeQuery(getGalleryIdsParam())
        return MtPhotosParser.parseAddressList(
            executeAuthGet("/gateway/addressCountByCity?galleryIds=$galleryIds&type=city")
        )
    }

    private suspend fun fetchLocationRefs(virtualPath: String): Pair<List<MtFileRefDto>, String> {
        val galleryIds = MtPhotosParser.urlEncodeQuery(getGalleryIdsParam())
        return if (virtualPath.startsWith(MtPhotosParser.PREFIX_LOC_COUNTRY)) {
            val rest = virtualPath.removePrefix(MtPhotosParser.PREFIX_LOC_COUNTRY)
            val code = rest.substringBefore(':')
            val label = rest.substringAfter(':', code)
            val raw = executeAuthGet(
                "/gateway/filesInAddressV2?galleryIds=$galleryIds&type=country&countryCode=${MtPhotosParser.urlEncodeQuery(code)}"
            )
            MtPhotosParser.parseGroupedOrFlatFileRefs(raw) to label
        } else {
            val city = virtualPath.removePrefix(MtPhotosParser.PREFIX_LOC_CITY)
            val raw = executeAuthGet(
                "/gateway/filesInAddressV2?galleryIds=$galleryIds&type=city&city=${MtPhotosParser.urlEncodeQuery(city)}"
            )
            MtPhotosParser.parseGroupedOrFlatFileRefs(raw) to city
        }
    }

    private suspend fun fetchTimelineMonths(): List<MtTimelineMonthDto> {
        val galleryIds = getGalleryIdsParam()
        val query = if (galleryIds.isNotBlank()) "?galleryIds=${MtPhotosParser.urlEncodeQuery(galleryIds)}" else ""
        return MtPhotosParser.parseTimelineMonths(executeAuthGet("/gateway/timeline$query"))
    }

    private suspend fun fetchTimelineMonthRefs(month: String): List<MtFileRefDto> {
        val galleryIds = getGalleryIdsParam()
        val payload = buildJsonObject {
            put("month", month)
            if (galleryIds.isNotBlank()) put("galleryIds", galleryIds)
        }.toString()
        return MtPhotosParser.parseGroupedOrFlatFileRefs(executeAuthPost("/gateway/timelineMonth", payload))
    }

    private suspend fun fetchShareAlbumRefs(
        shareKey: String,
        pwd: String,
        hydrateLimit: Int
    ): List<MtFileRefDto> {
        val pwdQuery = if (pwd.isNotBlank()) "?pwd=${MtPhotosParser.urlEncodeQuery(pwd)}" else ""
        val base = requireBaseUrl()
        val flatReq = Request.Builder()
            .url("$base/api-share/visit/albumFilesFlat/${MtPhotosParser.urlEncodeQuery(shareKey)}$pwdQuery")
            .build()
        var refs = client.newCall(flatReq).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IOException("读取分享相册文件列表失败: HTTP ${resp.code} ${extractErrorMsg(raw)}")
            }
            MtPhotosParser.parseGroupedOrFlatFileRefs(raw)
        }
        // Fallback to grouped albumFiles if albumFilesFlat omits MD5 values
        if (refs.isNotEmpty() && refs.first().md5.isBlank()) {
            val groupedReq = Request.Builder()
                .url("$base/api-share/visit/albumFiles/${MtPhotosParser.urlEncodeQuery(shareKey)}$pwdQuery")
                .build()
            val groupedRefs = runCatching {
                client.newCall(groupedReq).execute().use { resp ->
                    if (resp.isSuccessful) MtPhotosParser.parseGroupedOrFlatFileRefs(resp.body?.string().orEmpty())
                    else emptyList()
                }
            }.getOrDefault(emptyList())
            if (groupedRefs.isNotEmpty()) {
                val byId = groupedRefs.associateBy { it.id }
                refs = refs.map { ref -> mergeFileRef(ref, byId[ref.id]) }
            }
        }
        val toHydrate = refs.take(hydrateLimit)
        val hydrated = hydrateShareFilesInfo(toHydrate, shareKey, pwd)
        if (hydrateLimit >= refs.size) return hydrated
        val hydratedMap = hydrated.associateBy { it.id }
        return refs.map { hydratedMap[it.id] ?: it }
    }

    private suspend fun fetchShareFilesLinkRefs(
        shareKey: String,
        pwd: String,
        singleFile: MtFileRefDto?
    ): List<MtFileRefDto> {
        val pwdQuery = if (pwd.isNotBlank()) "?pwd=${MtPhotosParser.urlEncodeQuery(pwd)}" else ""
        val base = requireBaseUrl()
        val req = Request.Builder()
            .url("$base/api-share/visit/filesLinkFiles/${MtPhotosParser.urlEncodeQuery(shareKey)}$pwdQuery")
            .post("{}".toRequestBody(JSON_MEDIA_TYPE))
            .build()
        val list = runCatching {
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) emptyList()
                else MtPhotosParser.parseGroupedOrFlatFileRefs(resp.body?.string().orEmpty())
            }
        }.getOrDefault(emptyList())
        if (list.isNotEmpty()) return list
        return listOfNotNull(singleFile)
    }

    private suspend fun hydrateShareFilesInfo(
        refs: List<MtFileRefDto>,
        shareKey: String,
        pwd: String
    ): List<MtFileRefDto> {
        if (refs.isEmpty()) return emptyList()
        val base = requireBaseUrl()
        val mergedById = LinkedHashMap<Long, MtFileRefDto>(refs.size)
        refs.forEach { mergedById[it.id] = it }

        for (chunk in refs.chunked(BATCH_SIZE)) {
            val payload = buildJsonObject {
                putJsonArray("ids") { chunk.forEach { add(kotlinx.serialization.json.JsonPrimitive(it.id)) } }
                put("key", shareKey)
                if (pwd.isNotBlank()) put("pwd", pwd)
            }.toString()
            val req = Request.Builder()
                .url("$base/api-share/filesInfo")
                .post(payload.toRequestBody(JSON_MEDIA_TYPE))
                .build()
            val details = runCatching {
                client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) emptyList()
                    else MtPhotosParser.parseFilesInfo(resp.body?.string().orEmpty())
                }
            }.getOrDefault(emptyList())
            for (detail in details) {
                val baseRef = mergedById[detail.id]
                mergedById[detail.id] = if (baseRef != null) mergeFileRef(baseRef, detail) else detail
            }
        }
        return refs.map { mergedById[it.id] ?: it }
    }

    private suspend fun hydrateFilesInfo(
        refs: List<MtFileRefDto>,
        albumId: Long? = null
    ): List<MtFileRefDto> {
        if (refs.isEmpty()) return emptyList()
        val needsHydration = refs.filter {
            it.fileName.isBlank() || it.md5.isBlank() || it.width <= 0 || it.height <= 0 || it.fileSize <= 0L
        }
        if (needsHydration.isEmpty()) return refs

        val mergedById = LinkedHashMap<Long, MtFileRefDto>(refs.size)
        refs.forEach { mergedById[it.id] = it }

        for (chunk in needsHydration.chunked(BATCH_SIZE)) {
            val payload = buildJsonObject {
                putJsonArray("ids") { chunk.forEach { add(kotlinx.serialization.json.JsonPrimitive(it.id)) } }
                if (albumId != null && albumId > 0L) put("albumId", albumId)
            }.toString()
            val raw = runCatching { executeAuthPost("/gateway/filesInfo", payload) }.getOrNull().orEmpty()
            if (raw.isNotBlank()) {
                for (detail in MtPhotosParser.parseFilesInfo(raw)) {
                    val baseRef = mergedById[detail.id]
                    mergedById[detail.id] = if (baseRef != null) mergeFileRef(baseRef, detail) else detail
                }
            }
        }
        return refs.map { mergedById[it.id] ?: it }
    }

    private suspend fun hydrateAndCollectAuth(
        refs: List<MtFileRefDto>,
        folderPath: String,
        albumId: Long?,
        defaultLocation: String?,
        collected: LinkedHashMap<String, MediaItemEntity>,
        onProgress: (Int) -> Unit
    ) {
        if (refs.isEmpty()) return
        for (chunk in refs.chunked(BATCH_SIZE)) {
            val hydrated = hydrateFilesInfo(chunk, albumId = albumId)
            appendRefsToCollected(
                refs = hydrated,
                folderPath = folderPath,
                albumId = albumId,
                shareKey = null,
                defaultLocation = defaultLocation,
                collected = collected
            )
            onProgress(collected.size)
        }
    }

    private fun collectShareRefs(
        refs: List<MtFileRefDto>,
        folderPath: String,
        session: ShareSession,
        pwd: String?,
        collected: LinkedHashMap<String, MediaItemEntity>,
        onProgress: (Int) -> Unit
    ) {
        if (refs.isEmpty()) return
        for (chunk in refs.chunked(BATCH_SIZE)) {
            appendRefsToCollected(
                refs = chunk,
                folderPath = folderPath,
                albumId = session.albumId,
                shareKey = session.shareKey,
                defaultLocation = null,
                collected = collected
            )
            onProgress(collected.size)
        }
    }

    private fun appendRefsToCollected(
        refs: List<MtFileRefDto>,
        folderPath: String,
        albumId: Long?,
        shareKey: String?,
        defaultLocation: String?,
        collected: LinkedHashMap<String, MediaItemEntity>
    ) {
        for (ref in refs) {
            val fileName = ref.fileName.ifBlank {
                if (ref.fileType.isNotBlank()) "${ref.id}.${ref.fileType.lowercase()}" else "${ref.id}.jpg"
            }
            val mediaType = MtPhotosParser.detectMediaType(fileName, ref.fileType, ref.durationSec) ?: continue
            val stableId = MediaFileFilter.stableId(sourceId, ref.id.toString())
            val metaJson = MtPhotosParser.encodeItemMeta(
                MtPhotosItemMeta(
                    md5 = ref.md5,
                    albumId = albumId,
                    shareKey = shareKey,
                    fileType = ref.fileType
                )
            )
            val hasLocAndTime = !defaultLocation.isNullOrBlank() && ref.tokenAtMs > 0L
            collected[stableId] = MediaItemEntity(
                id = stableId,
                sourceId = sourceId,
                remoteId = ref.id.toString(),
                remotePath = ref.filePath.ifBlank { ref.id.toString() },
                folderPath = folderPath,
                name = fileName,
                mediaType = mediaType,
                mimeType = MediaFileFilter.guessMimeType(fileName, mediaType),
                sizeBytes = ref.fileSize,
                modifiedAt = ref.tokenAtMs,
                takenAt = ref.tokenAtMs,
                width = ref.width,
                height = ref.height,
                thumbnailUrl = null,
                locationText = defaultLocation,
                exifLoaded = hasLocAndTime && ref.width > 0 && ref.height > 0,
                extraMeta = metaJson
            )
        }
    }

    private fun toPreviewRemoteEntries(
        refs: List<MtFileRefDto>,
        authCode: String,
        albumId: Long? = null,
        shareKey: String? = null
    ): List<RemoteEntry> {
        val base = requireBaseUrl()
        return refs.mapNotNull { ref ->
            val fileName = ref.fileName.ifBlank {
                if (ref.fileType.isNotBlank()) "${ref.id}.${ref.fileType.lowercase()}" else "${ref.id}.jpg"
            }
            val mediaType = MtPhotosParser.detectMediaType(fileName, ref.fileType, ref.durationSec)
                ?: return@mapNotNull null
            val metaJson = MtPhotosParser.encodeItemMeta(
                MtPhotosItemMeta(
                    md5 = ref.md5,
                    albumId = albumId,
                    shareKey = shareKey,
                    fileType = ref.fileType
                )
            )
            RemoteEntry(
                id = ref.id.toString(),
                name = fileName,
                path = ref.filePath.ifBlank { ref.id.toString() },
                isDirectory = false,
                size = ref.fileSize,
                modifiedAt = ref.tokenAtMs,
                mediaType = mediaType,
                thumbnailUrl = MtPhotosParser.buildThumbnailUrl(
                    baseUrl = base,
                    fileId = ref.id.toString(),
                    md5 = ref.md5,
                    mediaType = mediaType,
                    authCode = authCode,
                    albumId = albumId
                ),
                extraId = metaJson
            )
        }
    }

    private fun mergeFileRef(base: MtFileRefDto, extra: MtFileRefDto?): MtFileRefDto {
        if (extra == null) return base
        return MtFileRefDto(
            id = base.id,
            md5 = extra.md5.ifBlank { base.md5 },
            fileName = extra.fileName.ifBlank { base.fileName },
            fileType = extra.fileType.ifBlank { base.fileType },
            tokenAtMs = if (extra.tokenAtMs > 0L) extra.tokenAtMs else base.tokenAtMs,
            fileSize = if (extra.fileSize > 0L) extra.fileSize else base.fileSize,
            width = if (extra.width > 0) extra.width else base.width,
            height = if (extra.height > 0) extra.height else base.height,
            durationSec = extra.durationSec ?: base.durationSec,
            filePath = extra.filePath.ifBlank { base.filePath }
        )
    }

    private fun extractErrorMsg(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        val parsed = runCatching {
            val obj = json.parseToJsonElement(trimmed).jsonObject
            obj["message"]?.jsonPrimitive?.contentOrNull
                ?: obj["msg"]?.jsonPrimitive?.contentOrNull
        }.getOrNull()
        return (parsed ?: trimmed).take(140)
    }

    companion object {
        private const val PREVIEW_LIMIT = 200
        private const val BATCH_SIZE = 200
        private const val AUTH_CODE_TTL_MS = 20L * 3600L * 1000L
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
