package com.guoares.photoshow.data.connector

import android.os.Build
import com.guoares.photoshow.data.local.DataSourceEntity
import com.guoares.photoshow.data.local.MediaItemEntity
import com.guoares.photoshow.data.local.SelectedFolderEntity
import com.guoares.photoshow.domain.model.FilterCombineMode
import com.guoares.photoshow.domain.model.MediaType
import com.guoares.photoshow.domain.model.PhotoQualityMode
import com.guoares.photoshow.domain.model.RemoteEntry
import com.guoares.photoshow.domain.model.SourceCredentials
import com.guoares.photoshow.domain.model.VideoPlaybackMode
import com.guoares.photoshow.util.MediaDateFilterUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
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

data class MtFilterCatalog(
    val people: List<MtPersonDto> = emptyList(),
    val locations: List<MtAddressDto> = emptyList(),
    val albums: List<MtAlbumDto> = emptyList()
)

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
    private val timelineExtraCache = ConcurrentHashMap<String, List<MtFileRefDto>>()
    private val noTranscodeIds = ConcurrentHashMap.newKeySet<String>()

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
                    val totalCount = fetchTotalMediaCount()
                    val verText = if (serverVer.isNotBlank()) " · 版本 $serverVer" else ""
                    val userText = if (userName.isNotBlank()) "用户 $userName" else "API Key 验证通过"
                    val countText = if (totalCount != null) " · 库内共 $totalCount 项媒体" else ""
                    "MT Photos 连接成功（$userText$verText$countText）"
                }

                MtPhotosAuthMode.PASSWORD -> {
                    val hasOtp = credentials.clientId.trim().isNotBlank()
                    ensureAccessToken(forceRefresh = hasOtp)
                    val userName = fetchUserLabel()
                    ensureAuthCode(forceRefresh = true)
                    val ver = fetchServerVersion()
                    val totalCount = fetchTotalMediaCount()
                    val verText = if (ver.isNotBlank()) " · 版本 $ver" else ""
                    val userText = if (userName.isNotBlank()) userName else credentials.username.trim()
                    val countText = if (totalCount != null) " · 库内共 $totalCount 项媒体" else ""
                    "MT Photos 登录成功（$userText$verText$countText · 已缓存 365 天免密会话）"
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
                val directRefs = if (page.files.isNotEmpty()) {
                    page.files
                } else {
                    runCatching { fetchFolderFilesRefs(folderId, includeSub = false) }.getOrDefault(emptyList())
                }
                val fileEntries = if (directRefs.isNotEmpty()) {
                    val hydrated = hydrateFilesInfo(directRefs.take(PREVIEW_LIMIT))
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
    ): Result<List<MediaItemEntity>> = scanMedia(folders, MediaScanFilter(), onProgress)

    override suspend fun scanMedia(
        folders: List<SelectedFolderEntity>,
        filter: MediaScanFilter,
        onProgress: (scannedCount: Int) -> Unit
    ): Result<List<MediaItemEntity>> = withContext(Dispatchers.IO) {
        runCatching {
            requireBaseUrl()
            val collected = LinkedHashMap<String, MediaItemEntity>()
            if (config.authMode == MtPhotosAuthMode.SHARE_LINK) {
                scanShareMedia(folders, collected, onProgress, filter)
            } else {
                val dims = MtPhotosParser.partitionSelectedTargets(folders)
                val hasFilterCondition = dims.peopleIds.isNotEmpty() ||
                    dims.locations.isNotEmpty() ||
                    dims.albumIds.isNotEmpty() ||
                    dims.folderTargets.isNotEmpty() ||
                    dims.months.isNotEmpty() ||
                    filter.startDateMs != null ||
                    filter.endDateMs != null ||
                    filter.photosOnly
                if (filter.combineMode == FilterCombineMode.INTERSECT_DIMENSIONS && hasFilterCondition) {
                    scanAuthenticatedIntersect(dims, filter, collected, onProgress)
                } else {
                    scanAuthenticatedMedia(folders, filter, collected, onProgress)
                }
            }
            onProgress(collected.size)
            collected.values.toList()
        }
    }

    suspend fun loadFilterCatalog(): Result<MtFilterCatalog> = withContext(Dispatchers.IO) {
        runCatching {
            requireBaseUrl()
            if (config.authMode == MtPhotosAuthMode.SHARE_LINK) {
                return@runCatching MtFilterCatalog()
            }
            coroutineScope {
                val peopleDeferred = async { runCatching { fetchPeopleList() }.getOrDefault(emptyList()) }
                val locDeferred = async { runCatching { fetchAddressList() }.getOrDefault(emptyList()) }
                val albumDeferred = async { runCatching { fetchAlbumsList() }.getOrDefault(emptyList()) }
                MtFilterCatalog(
                    people = peopleDeferred.await(),
                    locations = locDeferred.await(),
                    albums = albumDeferred.await()
                )
            }
        }
    }

    suspend fun previewCombinedMatchCount(
        folders: List<SelectedFolderEntity>,
        filter: MediaScanFilter
    ): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            requireBaseUrl()
            if (config.authMode == MtPhotosAuthMode.SHARE_LINK) {
                val collected = LinkedHashMap<String, MediaItemEntity>()
                scanShareMedia(folders, collected, {}, filter)
                return@runCatching collected.size
            }
            val dims = MtPhotosParser.partitionSelectedTargets(folders)
            val hasFilterCondition = dims.peopleIds.isNotEmpty() ||
                dims.locations.isNotEmpty() ||
                dims.albumIds.isNotEmpty() ||
                dims.folderTargets.isNotEmpty() ||
                dims.months.isNotEmpty() ||
                filter.startDateMs != null ||
                filter.endDateMs != null ||
                filter.photosOnly
            if (filter.combineMode == FilterCombineMode.INTERSECT_DIMENSIONS && hasFilterCondition) {
                val (refs, _) = resolveAuthenticatedCombinedRefs(dims, filter)
                val needsLocalHydrate = filter.startDateMs != null || filter.endDateMs != null || filter.photosOnly
                val finalRefs = if (needsLocalHydrate) {
                    hydrateFilesInfo(refs, albumId = dims.albumIds.singleOrNull())
                } else {
                    refs
                }
                return@runCatching finalRefs.count { ref ->
                    val mediaType = MtPhotosParser.detectMediaType(
                        fileName = ref.fileName,
                        fileType = ref.fileType,
                        durationSec = ref.durationSec,
                        hasMd5 = ref.md5.isNotBlank() || !needsLocalHydrate
                    ) ?: return@count false
                    if (filter.photosOnly && mediaType != MediaType.PHOTO) return@count false
                    MediaDateFilterUtil.matchesDateRange(ref.tokenAtMs, filter.startDateMs, filter.endDateMs)
                }
            }
            val collected = LinkedHashMap<String, MediaItemEntity>()
            scanAuthenticatedMedia(folders, filter, collected) {}
            collected.size
        }
    }

    private suspend fun scanShareMedia(
        folders: List<SelectedFolderEntity>,
        collected: LinkedHashMap<String, MediaItemEntity>,
        onProgress: (Int) -> Unit,
        filter: MediaScanFilter = MediaScanFilter()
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
                                    collectShareRefs(refs, "share_files:${item.key}", sub, null, collected, onProgress, filter)
                                } else {
                                    val sub = ensureShareSession(item.key, MtPhotosShareKind.ALBUM, false)
                                    val refs = fetchShareAlbumRefs(item.key, pwd, hydrateLimit = Int.MAX_VALUE)
                                    collectShareRefs(refs, "share_album:${item.key}", sub, pwd, collected, onProgress, filter)
                                }
                            }
                        }
                        MtPhotosShareKind.FILES_LINK -> {
                            val refs = fetchShareFilesLinkRefs(rootSession.shareKey, pwd, rootSession.singleFile)
                            collectShareRefs(refs, "", rootSession, null, collected, onProgress, filter)
                        }
                        else -> {
                            val refs = fetchShareAlbumRefs(rootSession.shareKey, pwd, hydrateLimit = Int.MAX_VALUE)
                            collectShareRefs(refs, "", rootSession, pwd, collected, onProgress, filter)
                        }
                    }
                }
                target.startsWith(MtPhotosParser.PREFIX_SHARE_ALBUM) -> {
                    val key = target.removePrefix(MtPhotosParser.PREFIX_SHARE_ALBUM)
                    val sub = ensureShareSession(key, MtPhotosShareKind.ALBUM, false)
                    val refs = fetchShareAlbumRefs(key, pwd, hydrateLimit = Int.MAX_VALUE)
                    collectShareRefs(refs, target, sub, pwd, collected, onProgress, filter)
                }
                target.startsWith(MtPhotosParser.PREFIX_SHARE_FILES) -> {
                    val key = target.removePrefix(MtPhotosParser.PREFIX_SHARE_FILES)
                    val sub = ensureShareSession(key, MtPhotosShareKind.FILES_LINK, false)
                    val refs = fetchShareFilesLinkRefs(key, pwd, sub.singleFile)
                    collectShareRefs(refs, target, sub, null, collected, onProgress, filter)
                }
            }
        }
    }

    private suspend fun scanAuthenticatedIntersect(
        dims: MtSelectedDimensions,
        filter: MediaScanFilter,
        collected: LinkedHashMap<String, MediaItemEntity>,
        onProgress: (Int) -> Unit
    ) {
        val (refs, locationMap) = resolveAuthenticatedCombinedRefs(dims, filter)
        if (refs.isEmpty()) return
        val folderSummary = buildCombinedFolderTag(dims)
        val singleAlbumId = dims.albumIds.singleOrNull()
        hydrateAndCollectAuth(
            refs = refs,
            folderPath = folderSummary,
            albumId = singleAlbumId,
            defaultLocation = null,
            collected = collected,
            onProgress = onProgress,
            filter = filter,
            locationOverrides = locationMap
        )
    }

    private fun buildCombinedFolderTag(dims: MtSelectedDimensions): String {
        return buildList {
            if (dims.peopleIds.isNotEmpty()) add("people:${dims.peopleIds.joinToString(",")}")
            if (dims.locations.isNotEmpty()) add("loc:${dims.locations.joinToString(",") { it.cityOrLabel }}")
            if (dims.albumIds.isNotEmpty()) add("album:${dims.albumIds.joinToString(",")}")
            if (dims.folderTargets.isNotEmpty()) add("folder:${dims.folderTargets.joinToString(",") { it.first.toString() }}")
            if (dims.months.isNotEmpty()) add("month:${dims.months.joinToString(",")}")
        }.joinToString("&").ifBlank { "combined" }
    }

    private suspend fun resolveAuthenticatedCombinedRefs(
        dims: MtSelectedDimensions,
        filter: MediaScanFilter
    ): Pair<List<MtFileRefDto>, Map<Long, String>> {
        val dimensionSets = mutableListOf<List<MtFileRefDto>>()
        val locationMap = HashMap<Long, String>()

        val hasDateOrPhotoConstraint = filter.startDateMs != null || filter.endDateMs != null || filter.photosOnly
        val hasSearchV2Criteria = dims.peopleIds.isNotEmpty() ||
            dims.locations.isNotEmpty() ||
            dims.albumIds.isNotEmpty() ||
            (hasDateOrPhotoConstraint && dims.folderTargets.isEmpty() && dims.months.isEmpty())

        if (hasSearchV2Criteria) {
            val searchAttempt = runCatching {
                executeSearchV2Combined(dims, filter, locationMap)
            }
            if (searchAttempt.isSuccess) {
                dimensionSets += searchAttempt.getOrThrow()
            } else {
                val err = searchAttempt.exceptionOrNull()
                if (!isSearchV2FallbackableError(err)) {
                    throw (err ?: IOException("MT Photos 联合检索失败"))
                }
                fallbackFetchNonFolderDimensions(dims, filter, dimensionSets, locationMap)
            }
        }

        if (dims.folderTargets.isNotEmpty()) {
            val folderUnion = LinkedHashMap<Long, MtFileRefDto>()
            for ((folderId, includeSub) in dims.folderTargets) {
                for (ref in fetchFolderFilesRefs(folderId, includeSub = includeSub)) {
                    val prev = folderUnion[ref.id]
                    folderUnion[ref.id] = if (prev == null) ref else mergeFileRef(prev, ref)
                }
            }
            dimensionSets += folderUnion.values.toList()
        }

        if (dims.months.isNotEmpty()) {
            val overlappingMonths = dims.months.filter {
                MediaDateFilterUtil.monthOverlapsDateRange(it, filter.startDateMs, filter.endDateMs)
            }
            if (overlappingMonths.isEmpty()) {
                return emptyList<MtFileRefDto>() to locationMap
            }
            val monthUnion = LinkedHashMap<Long, MtFileRefDto>()
            for (month in overlappingMonths) {
                for (ref in fetchTimelineMonthRefs(month)) {
                    val prev = monthUnion[ref.id]
                    monthUnion[ref.id] = if (prev == null) ref else mergeFileRef(prev, ref)
                }
            }
            dimensionSets += monthUnion.values.toList()
        }

        return MtPhotosParser.intersectRefSets(dimensionSets) to locationMap
    }

    private suspend fun executeSearchV2Combined(
        dims: MtSelectedDimensions,
        filter: MediaScanFilter,
        locationMap: MutableMap<Long, String>
    ): List<MtFileRefDto> {
        val galleryIds = getNumericGalleryIdsFallbackList()
        val albumIdList = dims.albumIds
        val peopleList = dims.peopleIds

        suspend fun queryOne(loc: MtLocationTarget?): List<MtFileRefDto> {
            val baseCriteria = MtPhotosSearchCriteria(
                startDateMs = filter.startDateMs,
                endDateMs = filter.endDateMs,
                peopleIds = peopleList,
                peopleMatchAll = filter.peopleMatchAll,
                albumIds = albumIdList,
                placeL0 = loc?.takeIf { it.isCountry }?.countryCode,
                placeL2 = loc?.takeIf { !it.isCountry }?.cityOrLabel,
                photosOnly = filter.photosOnly
            )
            val payload = attachGalleryIdsIfNeeded(MtPhotosParser.buildSearchV2Payload(baseCriteria), galleryIds)
            val primary = MtPhotosParser.parseGroupedOrFlatFileRefs(executeAuthPost("/gateway/searchV2", payload))
            if (primary.isNotEmpty() || loc == null || loc.isCountry) {
                return primary
            }
            // Retry with placeL1 (province / municipality) if city-level placeL2 returned empty
            val provinceCriteria = baseCriteria.copy(placeL1 = loc.cityOrLabel, placeL2 = null)
            val provPayload = attachGalleryIdsIfNeeded(MtPhotosParser.buildSearchV2Payload(provinceCriteria), galleryIds)
            return MtPhotosParser.parseGroupedOrFlatFileRefs(executeAuthPost("/gateway/searchV2", provPayload))
        }

        if (dims.locations.isEmpty()) {
            return queryOne(null)
        }

        val merged = LinkedHashMap<Long, MtFileRefDto>()
        for (loc in dims.locations) {
            val locRefs = queryOne(loc)
            for (ref in locRefs) {
                locationMap.putIfAbsent(ref.id, loc.cityOrLabel)
                val prev = merged[ref.id]
                merged[ref.id] = if (prev == null) ref else mergeFileRef(prev, ref)
            }
        }
        return merged.values.toList()
    }

    private fun attachGalleryIdsIfNeeded(baseJson: String, galleryIds: List<Long>): String {
        if (galleryIds.isEmpty()) return baseJson
        val obj = runCatching { json.parseToJsonElement(baseJson).jsonObject }.getOrNull() ?: return baseJson
        return buildJsonObject {
            for ((k, v) in obj.entries) put(k, v)
            putJsonArray("galleryIds") { galleryIds.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
        }.toString()
    }

    private suspend fun getNumericGalleryIdsFallbackList(): List<Long> {
        val raw = getNumericGalleryIdsFallback()
        if (raw.isBlank()) return emptyList()
        return raw.split('_').mapNotNull { it.toLongOrNull() }
    }

    private fun isSearchV2FallbackableError(err: Throwable?): Boolean {
        val msg = err?.message.orEmpty()
        return msg.contains("HTTP 400") ||
            msg.contains("HTTP 404") ||
            msg.contains("HTTP 405") ||
            msg.contains("HTTP 422") ||
            msg.contains("HTTP 501")
    }

    private suspend fun fallbackFetchNonFolderDimensions(
        dims: MtSelectedDimensions,
        filter: MediaScanFilter,
        dimensionSets: MutableList<List<MtFileRefDto>>,
        locationMap: MutableMap<Long, String>
    ) {
        if (dims.peopleIds.isNotEmpty()) {
            if (filter.peopleMatchAll) {
                for (pid in dims.peopleIds) {
                    dimensionSets += fetchPersonFileRefs(pid)
                }
            } else {
                val peopleUnion = LinkedHashMap<Long, MtFileRefDto>()
                for (pid in dims.peopleIds) {
                    for (ref in fetchPersonFileRefs(pid)) {
                        val prev = peopleUnion[ref.id]
                        peopleUnion[ref.id] = if (prev == null) ref else mergeFileRef(prev, ref)
                    }
                }
                dimensionSets += peopleUnion.values.toList()
            }
        }

        if (dims.locations.isNotEmpty()) {
            val locUnion = LinkedHashMap<Long, MtFileRefDto>()
            for (loc in dims.locations) {
                val (refs, locLabel) = fetchLocationRefs(loc.rawPath)
                for (ref in refs) {
                    locationMap.putIfAbsent(ref.id, locLabel)
                    val prev = locUnion[ref.id]
                    locUnion[ref.id] = if (prev == null) ref else mergeFileRef(prev, ref)
                }
            }
            dimensionSets += locUnion.values.toList()
        }

        if (dims.albumIds.isNotEmpty()) {
            val albumUnion = LinkedHashMap<Long, MtFileRefDto>()
            for (aid in dims.albumIds) {
                for (ref in fetchAlbumFlatRefs(aid)) {
                    val prev = albumUnion[ref.id]
                    albumUnion[ref.id] = if (prev == null) ref else mergeFileRef(prev, ref)
                }
            }
            dimensionSets += albumUnion.values.toList()
        }

        if (dims.peopleIds.isEmpty() && dims.locations.isEmpty() && dims.albumIds.isEmpty()) {
            val months = fetchTimelineMonths().filter {
                MediaDateFilterUtil.monthOverlapsDateRange(it.month, filter.startDateMs, filter.endDateMs)
            }
            val timelineUnion = LinkedHashMap<Long, MtFileRefDto>()
            for (m in months) {
                for (ref in fetchTimelineMonthRefs(m.month)) {
                    val prev = timelineUnion[ref.id]
                    timelineUnion[ref.id] = if (prev == null) ref else mergeFileRef(prev, ref)
                }
            }
            dimensionSets += timelineUnion.values.toList()
        }
    }

    private suspend fun scanAuthenticatedMedia(
        folders: List<SelectedFolderEntity>,
        filter: MediaScanFilter,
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
                    hydrateAndCollectAuth(refs, target, albumId = albumId, defaultLocation = null, collected, onProgress, filter)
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
                            onProgress,
                            filter
                        )
                    }
                }

                target.startsWith(MtPhotosParser.PREFIX_FOLDER) -> {
                    val folderId = target.removePrefix(MtPhotosParser.PREFIX_FOLDER).toLongOrNull() ?: continue
                    val refs = fetchFolderFilesRefs(folderId, includeSub = folder.includeSubfolders)
                    hydrateAndCollectAuth(refs, target, albumId = null, defaultLocation = null, collected, onProgress, filter)
                }

                target == MtPhotosParser.ROOT_FOLDERS -> {
                    val rootPage = fetchFolderPage(null)
                    hydrateAndCollectAuth(rootPage.files, target, albumId = null, defaultLocation = null, collected, onProgress, filter)
                    for (f in rootPage.folders) {
                        val refs = fetchFolderFilesRefs(f.id, includeSub = folder.includeSubfolders)
                        hydrateAndCollectAuth(
                            refs,
                            "${MtPhotosParser.PREFIX_FOLDER}${f.id}",
                            albumId = null,
                            defaultLocation = null,
                            collected,
                            onProgress,
                            filter
                        )
                    }
                }

                target.startsWith(MtPhotosParser.PREFIX_PERSON) -> {
                    val personId = target.removePrefix(MtPhotosParser.PREFIX_PERSON).toLongOrNull() ?: continue
                    val refs = fetchPersonFileRefs(personId)
                    hydrateAndCollectAuth(refs, target, albumId = null, defaultLocation = null, collected, onProgress, filter)
                }

                target.startsWith(MtPhotosParser.PREFIX_LOC_CITY) ||
                    target.startsWith(MtPhotosParser.PREFIX_LOC_COUNTRY) -> {
                    val (refs, locName) = fetchLocationRefs(target)
                    hydrateAndCollectAuth(refs, target, albumId = null, defaultLocation = locName, collected, onProgress, filter)
                }

                target.startsWith(MtPhotosParser.PREFIX_MONTH) -> {
                    val month = target.removePrefix(MtPhotosParser.PREFIX_MONTH)
                    if (!MediaDateFilterUtil.monthOverlapsDateRange(month, filter.startDateMs, filter.endDateMs)) continue
                    val refs = fetchTimelineMonthRefs(month)
                    hydrateAndCollectAuth(refs, target, albumId = null, defaultLocation = null, collected, onProgress, filter)
                }

                target == MtPhotosParser.ROOT_TIMELINE || target.isEmpty() -> {
                    val months = fetchTimelineMonths().filter {
                        MediaDateFilterUtil.monthOverlapsDateRange(it.month, filter.startDateMs, filter.endDateMs)
                    }
                    for (m in months) {
                        val refs = fetchTimelineMonthRefs(m.month)
                        hydrateAndCollectAuth(
                            refs,
                            "${MtPhotosParser.PREFIX_MONTH}${m.month}",
                            albumId = null,
                            defaultLocation = null,
                            collected,
                            onProgress,
                            filter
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
        }.getOrElse {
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

    override suspend fun openDisplayImageStream(
        item: MediaItemEntity,
        quality: PhotoQualityMode
    ): StreamHandle = withContext(Dispatchers.IO) {
        if (item.mediaType == MediaType.VIDEO) {
            return@withContext openVideoPlaybackStream(item, 0L, -1L, VideoPlaybackMode.ORIGINAL)
        }
        val urlBase = requireBaseUrl()
        val meta = MtPhotosParser.parseItemMeta(item.extraMeta)
        val headers = mediaRequestHeaders()
        openPhotoStreamWithQuality(item, meta, urlBase, headers, 0L, -1L, quality)
    }

    override suspend fun openVideoPlaybackStream(
        item: MediaItemEntity,
        offset: Long,
        length: Long,
        videoMode: VideoPlaybackMode
    ): StreamHandle = withContext(Dispatchers.IO) {
        val urlBase = requireBaseUrl()
        val meta = MtPhotosParser.parseItemMeta(item.extraMeta)
        val headers = mediaRequestHeaders()

        if (videoMode == VideoPlaybackMode.TRANSCODE_FIRST && item.remoteId !in noTranscodeIds) {
            val transcodeTry = runCatching {
                openStreamWithAuthCodeRetry(meta, headers, offset, length) { authCode, albumId ->
                    MtPhotosParser.buildDirectFileUrl(
                        baseUrl = urlBase,
                        fileId = item.remoteId,
                        md5 = meta.md5,
                        authCode = authCode,
                        type = "transcode",
                        albumId = albumId
                    )
                }
            }
            if (transcodeTry.isSuccess) {
                return@withContext transcodeTry.getOrThrow()
            }
            val msg = transcodeTry.exceptionOrNull()?.message.orEmpty()
            if (msg.startsWith("HTTP 400 ") ||
                msg.startsWith("HTTP 404 ") ||
                msg.startsWith("HTTP 410 ") ||
                msg.startsWith("HTTP 415 ") ||
                msg.startsWith("HTTP 500 ") ||
                msg.startsWith("HTTP 501 ") ||
                (offset == 0L && msg.startsWith("HTTP 416 "))
            ) {
                noTranscodeIds.add(item.remoteId)
            }
        }

        openOriginalVideoStream(item, meta, urlBase, headers, offset, length)
    }

    override suspend fun fetchLightweightMetadata(item: MediaItemEntity): RemoteMediaMetadata? =
        withContext(Dispatchers.IO) {
            val base = runCatching { requireBaseUrl() }.getOrNull() ?: return@withContext null
            val meta = MtPhotosParser.parseItemMeta(item.extraMeta)
            val safeMd5 = meta.md5.ifBlank { item.remoteId }
            val albumQuery = if (meta.albumId != null && meta.albumId > 0L) "?albumId=${meta.albumId}" else ""

            val raw: String? = if (config.authMode == MtPhotosAuthMode.SHARE_LINK) {
                val url = "$base/api-share/fileInfo/${item.remoteId}/$safeMd5$albumQuery"
                runCatching {
                    client.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                        if (resp.isSuccessful) resp.body?.string() else null
                    }
                }.getOrNull()
            } else {
                val primary = runCatching {
                    executeAuthGet("/gateway/fileInfo/${item.remoteId}/$safeMd5$albumQuery")
                }.getOrNull()
                primary ?: runCatching {
                    executeAuthGet("/gateway/fileInfoById/${item.remoteId}$albumQuery")
                }.getOrNull()
            }

            val parsed = raw?.let { MtPhotosParser.parseFileDetailMetadata(it) }
            if (parsed != null) return@withContext parsed

            // Avoid expensive 256KB binary header download for MT Photos items that already have basic metadata
            if (item.takenAt > 0L || item.width > 0 || item.height > 0) {
                return@withContext RemoteMediaMetadata(
                    takenAtMs = item.takenAt,
                    locationText = item.locationText,
                    width = item.width,
                    height = item.height
                )
            }
            null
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
            return@withContext openOriginalVideoStream(item, meta, urlBase, headers, offset, length)
        }
        openPhotoStreamWithQuality(item, meta, urlBase, headers, offset, length, PhotoQualityMode.ORIGINAL)
    }

    private suspend fun openOriginalVideoStream(
        item: MediaItemEntity,
        meta: MtPhotosItemMeta,
        urlBase: String,
        headers: Map<String, String>,
        offset: Long,
        length: Long
    ): StreamHandle {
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
                if (firstTry.isSuccess) return firstTry.getOrThrow()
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
                        if (retry.isSuccess) return retry.getOrThrow()
                    }
                }
            }
        }
        return openStreamWithAuthCodeRetry(meta, headers, offset, length) { authCode, albumId ->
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

    private suspend fun openPhotoStreamWithQuality(
        item: MediaItemEntity,
        meta: MtPhotosItemMeta,
        urlBase: String,
        headers: Map<String, String>,
        offset: Long,
        length: Long,
        quality: PhotoQualityMode
    ): StreamHandle {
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
            albumId = initialAlbumId,
            quality = quality
        ).size

        for (idx in 0 until candidateCount) {
            try {
                return openStreamWithAuthCodeRetry(meta, headers, offset, length) { authCode, albumId ->
                    val urls = MtPhotosParser.buildPhotoUrls(
                        baseUrl = urlBase,
                        fileId = item.remoteId,
                        md5 = meta.md5,
                        fileName = item.name,
                        fileType = meta.fileType,
                        authCode = authCode,
                        sdkInt = Build.VERSION.SDK_INT,
                        albumId = albumId,
                        quality = quality
                    )
                    urls[idx]
                }
            } catch (t: Throwable) {
                lastError = t
            }
        }
        throw (lastError ?: IOException("读取 MT Photos 图片流失败: ${item.name}"))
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
        val mergedHeaders = if (authCode.isNotBlank()) {
            headers + mapOf("Cookie" to "auth_code=$authCode")
        } else headers
        return try {
            HttpClientFactory.openHttpStream(client, url, mergedHeaders, offset, length)
        } catch (err: IOException) {
            val msg = err.message.orEmpty()
            if (msg.startsWith("HTTP 401 ") || msg.startsWith("HTTP 403 ")) {
                val (freshAuthCode, freshAlbumId) = resolveMediaAuth(meta, forceRefresh = true)
                val retryUrl = urlBuilder(freshAuthCode, freshAlbumId)
                val retryHeaders = if (freshAuthCode.isNotBlank()) {
                    headers + mapOf("Cookie" to "auth_code=$freshAuthCode")
                } else headers
                HttpClientFactory.openHttpStream(client, retryUrl, retryHeaders, offset, length)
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
                mapOf(
                    "Authorization" to "Bearer $token",
                    "jwt" to token
                )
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
                            val tok = credentials.token.trim()
                            header("Authorization", "Bearer $tok")
                            header("jwt", tok)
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
                val tok = credentials.token.trim()
                val req = Request.Builder()
                    .url("$base/auth/auth_code")
                    .header("Authorization", "Bearer $tok")
                    .header("jwt", tok)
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
            MtPhotosAuthMode.PASSWORD -> {
                val token = ensureAccessToken(false)
                reqBuilder.header("Authorization", "Bearer $token")
                reqBuilder.header("jwt", token)
            }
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
            MtPhotosAuthMode.PASSWORD -> {
                val token = ensureAccessToken(false)
                reqBuilder.header("Authorization", "Bearer $token")
                reqBuilder.header("jwt", token)
            }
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

    private suspend fun fetchTotalMediaCount(): Int? {
        val direct = runCatching {
            MtPhotosParser.parseTimelineCount(executeAuthGet("/gateway/filesInTimelineCount"))
        }.getOrNull()
        if (direct != null) return direct
        return runCatching {
            fetchTimelineMonths().sumOf { it.count }
        }.getOrNull()
    }

    private suspend fun getGalleryIdsParam(): String {
        return "all"
    }

    private suspend fun getNumericGalleryIdsFallback(): String {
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

    private suspend fun fetchAlbumFlatRefs(albumId: Long): List<MtFileRefDto> {
        val flat = runCatching {
            MtPhotosParser.parseGroupedOrFlatFileRefs(executeAuthGet("/api-album/filesFlat/$albumId"))
        }.getOrDefault(emptyList())
        if (flat.isNotEmpty()) return flat
        return runCatching {
            MtPhotosParser.parseGroupedOrFlatFileRefs(executeAuthGet("/api-album/filesV2/$albumId?listVer=v2"))
        }.getOrDefault(emptyList())
    }

    private suspend fun fetchFolderPage(folderId: Long?): MtFolderPageDto {
        val path = if (folderId == null) "/gateway/folders/root" else "/gateway/foldersV2/$folderId"
        return MtPhotosParser.parseFolderPage(executeAuthGet(path))
    }

    private suspend fun fetchFolderFilesRefs(folderId: Long, includeSub: Boolean): List<MtFileRefDto> {
        val query = if (includeSub) "" else "?withSub=no"
        return MtPhotosParser.parseGroupedOrFlatFileRefs(executeAuthGet("/gateway/folderFiles/$folderId$query"))
    }

    private suspend fun fetchPeopleList(): List<MtPersonDto> {
        val allParam = MtPhotosParser.urlEncodeQuery(getGalleryIdsParam())
        val attempts = listOf(
            "/gateway/peopleList?type=all&galleryIds=$allParam",
            "/gateway/peopleList?type=explore&galleryIds=$allParam",
            "/gateway/peopleList"
        )
        for (path in attempts) {
            val list = runCatching { MtPhotosParser.parsePeopleList(executeAuthGet(path)) }.getOrNull()
            if (!list.isNullOrEmpty()) return list
        }
        val numIds = getNumericGalleryIdsFallback()
        if (numIds.isNotBlank()) {
            val enc = MtPhotosParser.urlEncodeQuery(numIds)
            return runCatching {
                MtPhotosParser.parsePeopleList(executeAuthGet("/gateway/peopleList?type=all&galleryIds=$enc"))
            }.getOrDefault(emptyList())
        }
        return emptyList()
    }

    private suspend fun fetchPersonFileRefs(personId: Long): List<MtFileRefDto> {
        val galleryIds = MtPhotosParser.urlEncodeQuery(getGalleryIdsParam())
        return MtPhotosParser.parseGroupedOrFlatFileRefs(
            executeAuthGet("/gateway/peopleFileListV2?peopleId=$personId&galleryIds=$galleryIds")
        )
    }

    private suspend fun fetchAddressList(): List<MtAddressDto> {
        val allParam = MtPhotosParser.urlEncodeQuery(getGalleryIdsParam())
        val attempts = listOf(
            "/gateway/addressCountByCity?galleryIds=$allParam",
            "/gateway/addressCountByCity?type=explore&galleryIds=$allParam"
        )
        for (path in attempts) {
            val list = runCatching { MtPhotosParser.parseAddressList(executeAuthGet(path)) }.getOrNull()
            if (!list.isNullOrEmpty()) return list
        }
        val numIds = getNumericGalleryIdsFallback()
        if (numIds.isNotBlank()) {
            val enc = MtPhotosParser.urlEncodeQuery(numIds)
            return runCatching {
                MtPhotosParser.parseAddressList(executeAuthGet("/gateway/addressCountByCity?galleryIds=$enc"))
            }.getOrDefault(emptyList())
        }
        return emptyList()
    }

    private suspend fun fetchLocationRefs(virtualPath: String): Pair<List<MtFileRefDto>, String> {
        val galleryIds = getGalleryIdsParam()
        val encGalleryIds = MtPhotosParser.urlEncodeQuery(galleryIds)
        val isCountry = virtualPath.startsWith(MtPhotosParser.PREFIX_LOC_COUNTRY)
        val locType: String
        val locValue: String
        val label: String
        val locQuery: String
        if (isCountry) {
            val rest = virtualPath.removePrefix(MtPhotosParser.PREFIX_LOC_COUNTRY)
            val code = rest.substringBefore(':')
            label = rest.substringAfter(':', code)
            locType = "country"
            locValue = code
            locQuery = "type=country&countryCode=${MtPhotosParser.urlEncodeQuery(code)}"
        } else {
            val city = virtualPath.removePrefix(MtPhotosParser.PREFIX_LOC_CITY)
            label = city
            locType = "city"
            locValue = city
            locQuery = "type=city&city=${MtPhotosParser.urlEncodeQuery(city)}"
        }

        val directRefs = runCatching {
            val raw = executeAuthGet("/gateway/filesInAddressV2?galleryIds=$encGalleryIds&$locQuery")
            MtPhotosParser.parseGroupedOrFlatFileRefs(raw)
        }.getOrDefault(emptyList())
        if (directRefs.isNotEmpty()) return directRefs to label

        // Fallback to MT Photos v1.59+ official address timeline endpoints
        val tlRaw = runCatching {
            executeAuthGet("/gateway/filesInAddressV2Timeline?galleryIds=$encGalleryIds&platform=web&$locQuery")
        }.getOrNull().orEmpty()
        if (tlRaw.isBlank()) return emptyList<MtFileRefDto>() to label

        val byId = LinkedHashMap<Long, MtFileRefDto>()
        val extra = MtPhotosParser.parseTimelineExtra(tlRaw)
        extra.values.forEach { list -> list.forEach { byId[it.id] = it } }

        val months = MtPhotosParser.parseTimelineMonths(tlRaw)
        val missingMonths = months.map { it.month }.filter { it !in extra }
        for (chunk in missingMonths.chunked(6)) {
            val payload = buildJsonObject {
                putJsonArray("monthList") { chunk.forEach { add(kotlinx.serialization.json.JsonPrimitive(it)) } }
                put("platform", "web")
                put("galleryIds", galleryIds)
                put("type", locType)
                if (isCountry) put("countryCode", locValue) else put("city", locValue)
            }.toString()
            val monthRaw = runCatching {
                executeAuthPost("/gateway/filesInAddressV2TimelineMonth", payload)
            }.getOrNull().orEmpty()
            if (monthRaw.isNotBlank()) {
                MtPhotosParser.parseGroupedOrFlatFileRefs(monthRaw).forEach { ref ->
                    byId[ref.id] = ref
                }
            }
        }
        return byId.values.toList() to label
    }

    private suspend fun fetchTimelineMonths(): List<MtTimelineMonthDto> {
        val galleryIds = MtPhotosParser.urlEncodeQuery(getGalleryIdsParam())
        val raw = executeAuthGet("/gateway/timeline?platform=web&galleryIds=$galleryIds")
        val extra = MtPhotosParser.parseTimelineExtra(raw)
        if (extra.isNotEmpty()) {
            timelineExtraCache.putAll(extra)
        }
        val parsed = MtPhotosParser.parseTimelineMonths(raw)
        if (parsed.isNotEmpty()) return parsed

        val numIds = getNumericGalleryIdsFallback()
        if (numIds.isNotBlank()) {
            val numRaw = executeAuthGet("/gateway/timeline?platform=web&galleryIds=${MtPhotosParser.urlEncodeQuery(numIds)}")
            val numExtra = MtPhotosParser.parseTimelineExtra(numRaw)
            if (numExtra.isNotEmpty()) timelineExtraCache.putAll(numExtra)
            return MtPhotosParser.parseTimelineMonths(numRaw)
        }
        return emptyList()
    }

    private suspend fun fetchTimelineMonthRefs(month: String): List<MtFileRefDto> {
        val galleryIds = getGalleryIdsParam()
        val payload = buildJsonObject {
            putJsonArray("monthList") { add(kotlinx.serialization.json.JsonPrimitive(month)) }
            put("platform", "web")
            put("galleryIds", galleryIds)
        }.toString()
        val primary = runCatching {
            MtPhotosParser.parseGroupedOrFlatFileRefs(executeAuthPost("/gateway/timelineMonth", payload))
        }.getOrDefault(emptyList())
        if (primary.isNotEmpty()) return primary

        timelineExtraCache[month]?.takeIf { it.isNotEmpty() }?.let { return it }

        val legacyPayload = buildJsonObject {
            put("month", month)
            put("galleryIds", galleryIds)
        }.toString()
        return runCatching {
            MtPhotosParser.parseGroupedOrFlatFileRefs(executeAuthPost("/gateway/timelineMonth", legacyPayload))
        }.getOrDefault(emptyList())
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
            it.fileName.isBlank() || it.md5.isBlank() || it.width <= 0 || it.height <= 0 || it.fileSize <= 0L || it.tokenAtMs <= 0L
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
        onProgress: (Int) -> Unit,
        filter: MediaScanFilter = MediaScanFilter(),
        locationOverrides: Map<Long, String> = emptyMap()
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
                collected = collected,
                filter = filter,
                locationOverrides = locationOverrides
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
        onProgress: (Int) -> Unit,
        filter: MediaScanFilter = MediaScanFilter()
    ) {
        if (refs.isEmpty()) return
        for (chunk in refs.chunked(BATCH_SIZE)) {
            appendRefsToCollected(
                refs = chunk,
                folderPath = folderPath,
                albumId = session.albumId,
                shareKey = session.shareKey,
                defaultLocation = null,
                collected = collected,
                filter = filter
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
        collected: LinkedHashMap<String, MediaItemEntity>,
        filter: MediaScanFilter = MediaScanFilter(),
        locationOverrides: Map<Long, String> = emptyMap()
    ) {
        for (ref in refs) {
            val mediaType = MtPhotosParser.detectMediaType(
                fileName = ref.fileName,
                fileType = ref.fileType,
                durationSec = ref.durationSec,
                hasMd5 = ref.md5.isNotBlank()
            ) ?: continue
            if (filter.photosOnly && mediaType != MediaType.PHOTO) continue
            if (!MediaDateFilterUtil.matchesDateRange(ref.tokenAtMs, filter.startDateMs, filter.endDateMs)) continue

            val fileName = MtPhotosParser.inferDisplayFileName(ref.id, ref.fileName, ref.fileType, mediaType)
            val stableId = MediaFileFilter.stableId(sourceId, ref.id.toString())
            val metaJson = MtPhotosParser.encodeItemMeta(
                MtPhotosItemMeta(
                    md5 = ref.md5,
                    albumId = albumId,
                    shareKey = shareKey,
                    fileType = ref.fileType
                )
            )
            val effectiveLoc = locationOverrides[ref.id] ?: defaultLocation
            val hasLocAndTime = !effectiveLoc.isNullOrBlank() && ref.tokenAtMs > 0L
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
                locationText = effectiveLoc,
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
            val mediaType = MtPhotosParser.detectMediaType(
                fileName = ref.fileName,
                fileType = ref.fileType,
                durationSec = ref.durationSec,
                hasMd5 = ref.md5.isNotBlank()
            ) ?: return@mapNotNull null
            val fileName = MtPhotosParser.inferDisplayFileName(ref.id, ref.fileName, ref.fileType, mediaType)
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
