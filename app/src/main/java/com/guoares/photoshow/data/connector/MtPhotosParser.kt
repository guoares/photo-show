package com.guoares.photoshow.data.connector

import com.guoares.photoshow.data.local.SelectedFolderEntity
import com.guoares.photoshow.domain.model.MediaType
import com.guoares.photoshow.domain.model.PhotoQualityMode
import com.guoares.photoshow.domain.model.SourceCredentials
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.OffsetDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Serializable
enum class MtPhotosAuthMode(val label: String) {
    API_KEY("API Key（推荐）"),
    PASSWORD("账号密码"),
    SHARE_LINK("分享链接免密")
}

@Serializable
data class MtPhotosConfig(
    val authMode: MtPhotosAuthMode = MtPhotosAuthMode.API_KEY
)

@Serializable
data class MtPhotosItemMeta(
    val md5: String = "",
    val albumId: Long? = null,
    val shareKey: String? = null,
    val fileType: String = ""
)

enum class MtPhotosShareKind {
    AUTO,
    ALBUM,
    HOMEPAGE,
    FILES_LINK
}

data class ParsedShareInput(
    val baseUrl: String?,
    val shareKey: String,
    val kind: MtPhotosShareKind,
    val embeddedPwd: String? = null
)

data class MtAlbumDto(
    val id: Long,
    val name: String,
    val count: Int = 0,
    val cover: String = ""
)

data class MtFolderItemDto(
    val id: Long,
    val name: String,
    val path: String = "",
    val subFileNum: Int = 0,
    val mtimeMs: Long = 0L
)

data class MtFolderPageDto(
    val path: String = "",
    val folders: List<MtFolderItemDto> = emptyList(),
    val files: List<MtFileRefDto> = emptyList()
)

data class MtPersonDto(
    val id: Long,
    val name: String,
    val fileNum: Int = 0,
    val cover: String = "",
    val isHide: Boolean = false
)

data class MtAddressDto(
    val id: String,
    val name: String,
    val groupType: String = "city",
    val countryCode: String = "",
    val count: Int = 0
)

data class MtTimelineMonthDto(
    val month: String,
    val count: Int = 0
)

data class MtFileRefDto(
    val id: Long,
    val md5: String = "",
    val fileName: String = "",
    val fileType: String = "",
    val tokenAtMs: Long = 0L,
    val fileSize: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val durationSec: Double? = null,
    val filePath: String = ""
)

data class MtShareAlbumVisitDto(
    val albumId: Long = 0L,
    val name: String = "",
    val count: Int = 0,
    val authCode: String = "",
    val expiresInMs: Long = 0L,
    val msg: String? = null
)

data class MtShareHomepageItemDto(
    val targetType: String,
    val key: String,
    val title: String,
    val count: Int = 0,
    val passwordRequired: Boolean = false
)

data class MtShareHomepageVisitDto(
    val id: Long = 0L,
    val title: String = "",
    val authCode: String = "",
    val expiresInMs: Long = 0L,
    val items: List<MtShareHomepageItemDto> = emptyList(),
    val msg: String? = null
)

data class MtLocationTarget(
    val rawPath: String,
    val isCountry: Boolean,
    val countryCode: String,
    val cityOrLabel: String
)

data class MtSelectedDimensions(
    val peopleIds: List<Long> = emptyList(),
    val locations: List<MtLocationTarget> = emptyList(),
    val albumIds: List<Long> = emptyList(),
    val folderTargets: List<Pair<Long, Boolean>> = emptyList(),
    val months: List<String> = emptyList(),
    val hasWholeRoot: Boolean = false
)

data class MtPhotosSearchCriteria(
    val startDateMs: Long? = null,
    val endDateMs: Long? = null,
    val peopleIds: List<Long> = emptyList(),
    val peopleMatchAll: Boolean = false,
    val albumIds: List<Long> = emptyList(),
    val placeL0: String? = null,
    val placeL1: String? = null,
    val placeL2: String? = null,
    val photosOnly: Boolean = false
)

object MtPhotosParser {
    const val DEFAULT_PORT = 8063

    const val ROOT_ALBUMS = "albums"
    const val ROOT_FOLDERS = "folders"
    const val ROOT_PEOPLE = "people"
    const val ROOT_LOCATIONS = "locations"
    const val ROOT_TIMELINE = "timeline"

    const val PREFIX_ALBUM = "album:"
    const val PREFIX_FOLDER = "folder:"
    const val PREFIX_PERSON = "person:"
    const val PREFIX_LOC_CITY = "loc:city:"
    const val PREFIX_LOC_COUNTRY = "loc:country:"
    const val PREFIX_MONTH = "month:"
    const val PREFIX_SHARE_ALBUM = "share_album:"
    const val PREFIX_SHARE_FILES = "share_files:"

    val PURE_CONTAINER_PATHS = setOf(
        ROOT_ALBUMS,
        ROOT_FOLDERS,
        ROOT_PEOPLE,
        ROOT_LOCATIONS
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private val HEIC_EXTENSIONS = setOf("heic", "heif")
    private val RAW_EXTENSIONS = setOf(
        "dng", "raw", "cr2", "cr3", "arw", "nef", "raf", "orf", "rw2", "pef", "srw"
    )
    private val VIDEO_TYPE_TOKENS = setOf(
        "video", "mp4", "mov", "mkv", "webm", "m4v", "3gp", "ts", "avi",
        "flv", "mts", "m2ts", "wmv", "mpg", "mpeg", "rmvb", "asf", "vob",
        "f4v", "ogv", "qt", "hevc", "h264", "h265"
    )
    private val PHOTO_TYPE_TOKENS = setOf(
        "image", "photo", "jpeg", "jpg", "png", "webp", "gif", "bmp", "heic", "heif",
        "live", "livephoto", "livephotos", "motion", "motionphoto", "tif", "tiff",
        "avif", "jxl", "jfif"
    ) + RAW_EXTENSIONS

    private val DATE_TIME_SPACE_FMT = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")
    private val DATE_SLASH_SPACE_FMT = DateTimeFormatter.ofPattern("yyyy/MM/dd HH:mm:ss")

    fun parseConfig(credentials: SourceCredentials): MtPhotosConfig {
        if (credentials.extraJson.isNotBlank()) {
            val parsed = runCatching {
                json.decodeFromString<MtPhotosConfig>(credentials.extraJson)
            }.getOrNull()
            if (parsed != null) return parsed
        }
        val inferred = when {
            credentials.clientSecret.isNotBlank() -> MtPhotosAuthMode.SHARE_LINK
            (credentials.username.isNotBlank() && credentials.token.isBlank()) ||
                credentials.refreshToken.isNotBlank() -> MtPhotosAuthMode.PASSWORD
            else -> MtPhotosAuthMode.API_KEY
        }
        return MtPhotosConfig(authMode = inferred)
    }

    fun encodeConfig(config: MtPhotosConfig): String = json.encodeToString(config)

    fun parseItemMeta(raw: String): MtPhotosItemMeta {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return MtPhotosItemMeta()
        if (trimmed.startsWith("{")) {
            return runCatching {
                json.decodeFromString<MtPhotosItemMeta>(trimmed)
            }.getOrDefault(MtPhotosItemMeta())
        }
        return MtPhotosItemMeta(md5 = trimmed)
    }

    fun encodeItemMeta(meta: MtPhotosItemMeta): String = json.encodeToString(meta)

    fun normalizeBaseUrl(hostOrUrl: String, defaultPort: Int? = DEFAULT_PORT): String {
        val raw = hostOrUrl.trim().trimEnd('/')
        if (raw.isEmpty()) return ""
        val hasScheme = raw.startsWith("http://", ignoreCase = true) ||
            raw.startsWith("https://", ignoreCase = true)
        val candidate = if (hasScheme) raw else "http://$raw"
        val parsed = runCatching { URI(candidate) }.getOrNull() ?: return candidate.trimEnd('/')
        if (!hasScheme && defaultPort != null && parsed.port == -1 && !parsed.host.isNullOrBlank()) {
            val hostPart = if (parsed.host.contains(':') && !parsed.host.startsWith("[")) {
                "[${parsed.host}]"
            } else {
                parsed.host
            }
            val pathPart = parsed.rawPath.orEmpty().trimEnd('/')
            return "http://$hostPart:$defaultPort$pathPart"
        }
        return candidate.trimEnd('/')
    }

    fun parseShareInput(rawInput: String): ParsedShareInput? {
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return null

        val looksLikeUrl = trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true) ||
            trimmed.contains("/share", ignoreCase = true) ||
            trimmed.contains("shareHomepage", ignoreCase = true)

        if (!looksLikeUrl && !trimmed.contains('/')) {
            val cleanKey = trimmed.substringBefore('?').substringBefore('#').trim()
            return if (cleanKey.isNotEmpty()) {
                ParsedShareInput(baseUrl = null, shareKey = cleanKey, kind = MtPhotosShareKind.AUTO)
            } else null
        }

        val withScheme = if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            trimmed
        } else if (trimmed.startsWith("/")) {
            "http://placeholder.invalid$trimmed"
        } else {
            "http://$trimmed"
        }

        val uri = runCatching { URI(withScheme) }.getOrNull()
        val baseUrl = if (uri != null && !uri.scheme.isNullOrBlank() &&
            !uri.authority.isNullOrBlank() && uri.host != "placeholder.invalid"
        ) {
            "${uri.scheme}://${uri.authority}"
        } else null

        val fragment = uri?.rawFragment.orEmpty()
        val fragmentPath = fragment.substringBefore('?')
        val fragmentQuery = fragment.substringAfter('?', "")
        val queryPwd = extractQueryParam(uri?.rawQuery, "pwd")
            ?: extractQueryParam(fragmentQuery, "pwd")

        val routePath = if (fragmentPath.contains("share", ignoreCase = true)) {
            fragmentPath
        } else {
            uri?.rawPath ?: trimmed
        }

        val segments = routePath.split('/')
            .map { it.substringBefore('?').trim() }
            .filter { it.isNotEmpty() }

        for (i in segments.indices) {
            val seg = segments[i].lowercase(Locale.ROOT)
            val next = segments.getOrNull(i + 1)
            val next2 = segments.getOrNull(i + 2)
            when {
                (seg == "share-homepage" || seg == "sharehomepage") && !next.isNullOrBlank() -> {
                    return ParsedShareInput(baseUrl, urlDecode(next), MtPhotosShareKind.HOMEPAGE, queryPwd)
                }
                seg == "share" && next != null -> {
                    return when (next.lowercase(Locale.ROOT)) {
                        "album", "sharealbum" -> if (!next2.isNullOrBlank()) {
                            ParsedShareInput(baseUrl, urlDecode(next2), MtPhotosShareKind.ALBUM, queryPwd)
                        } else null
                        "files", "fileslink", "sharefiles" -> if (!next2.isNullOrBlank()) {
                            ParsedShareInput(baseUrl, urlDecode(next2), MtPhotosShareKind.FILES_LINK, queryPwd)
                        } else null
                        "homepage" -> if (!next2.isNullOrBlank()) {
                            ParsedShareInput(baseUrl, urlDecode(next2), MtPhotosShareKind.HOMEPAGE, queryPwd)
                        } else null
                        else -> ParsedShareInput(baseUrl, urlDecode(next), MtPhotosShareKind.AUTO, queryPwd)
                    }
                }
                (seg == "fileslink" || seg == "sharefiles") && !next.isNullOrBlank() -> {
                    return ParsedShareInput(baseUrl, urlDecode(next), MtPhotosShareKind.FILES_LINK, queryPwd)
                }
            }
        }

        val fallbackKey = segments.lastOrNull()?.let { urlDecode(it) }.orEmpty()
        return if (fallbackKey.isNotEmpty()) {
            ParsedShareInput(baseUrl, fallbackKey, MtPhotosShareKind.AUTO, queryPwd)
        } else null
    }

    fun parseAlbums(body: String): List<MtAlbumDto> {
        val arr = extractArrayOrField(body, "list", "result") ?: return emptyList()
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj.longVal("id") ?: return@mapNotNull null
            val name = obj.str("name").ifBlank { "未命名相册 #$id" }
            val count = obj.intVal("count")
                ?: obj.intVal("fileNums")
                ?: obj.intVal("fileNum")
                ?: 0
            val cover = obj.str("cover")
            MtAlbumDto(id = id, name = name, count = count, cover = cover)
        }
    }

    fun parseFolderPage(body: String): MtFolderPageDto {
        val element = runCatching { json.parseToJsonElement(body) }.getOrNull() ?: return MtFolderPageDto()
        val currentPath: String
        val folderArray: JsonArray?
        val fileArray: JsonArray?
        when (element) {
            is JsonArray -> {
                currentPath = ""
                folderArray = element
                fileArray = null
            }
            is JsonObject -> {
                currentPath = element.str("path")
                folderArray = (element["folderList"] as? JsonArray) ?: (element["list"] as? JsonArray)
                fileArray = element["fileList"] as? JsonArray
            }
            else -> return MtFolderPageDto()
        }
        val folders = folderArray.orEmpty().mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj.longVal("id") ?: return@mapNotNull null
            val name = obj.str("name").ifBlank { "文件夹 #$id" }
            val path = obj.str("path").ifBlank { name }
            val subNum = obj.intVal("subFileNum") ?: 0
            val mtime = parseTimestampMs(obj.str("mtime"))
            MtFolderItemDto(id = id, name = name, path = path, subFileNum = subNum, mtimeMs = mtime)
        }
        val files = fileArray.orEmpty().mapNotNull { el ->
            (el as? JsonObject)?.let(::parseFileRefObject)
        }
        return MtFolderPageDto(path = currentPath, folders = folders, files = files)
    }

    fun parseGroupedOrFlatFileRefs(body: String): List<MtFileRefDto> {
        val element = runCatching { json.parseToJsonElement(body) }.getOrNull() ?: return emptyList()
        return parseGroupedOrFlatFileRefsElement(element)
    }

    fun parseGroupedOrFlatFileRefsElement(element: JsonElement): List<MtFileRefDto> {
        val byId = LinkedHashMap<Long, MtFileRefDto>()

        fun addRef(ref: MtFileRefDto) {
            val existing = byId[ref.id]
            byId[ref.id] = if (existing == null) ref else mergeRefs(existing, ref)
        }

        fun collectElement(el: JsonElement) {
            when (el) {
                is JsonPrimitive -> {
                    el.longOrNull?.let { id -> addRef(MtFileRefDto(id = id)) }
                }
                is JsonArray -> {
                    for (item in el) {
                        collectElement(item)
                    }
                }
                is JsonObject -> {
                    val hasGroupArrays = (el["list"] is JsonArray) ||
                        (el["files"] is JsonArray) ||
                        (el["ids"] is JsonArray)
                    val hasDirectFileMd5 = el.str("MD5").isNotBlank() || el.str("md5").isNotBlank()
                    val resultArr = el["result"] as? JsonArray
                    val fileListArr = el["fileList"] as? JsonArray

                    when {
                        hasGroupArrays && !hasDirectFileMd5 -> {
                            (el["list"] as? JsonArray)?.let(::collectElement)
                            (el["files"] as? JsonArray)?.let(::collectElement)
                            (el["ids"] as? JsonArray)?.let(::collectElement)
                        }
                        resultArr != null -> collectElement(resultArr)
                        fileListArr != null -> collectElement(fileListArr)
                        el.longVal("id") != null || el.longVal("fileId") != null -> {
                            parseFileRefObject(el)?.let(::addRef)
                        }
                        else -> {
                            for ((key, value) in el.entries) {
                                if (key == "duplicateFiles") continue
                                if (value is JsonObject || value is JsonArray) {
                                    collectElement(value)
                                }
                            }
                        }
                    }
                }
                else -> Unit
            }
        }

        collectElement(element)
        return byId.values.toList()
    }

    fun parsePeopleList(body: String): List<MtPersonDto> {
        val arr = extractArrayOrField(body, "list", "result") ?: return emptyList()
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val isHide = obj.boolVal("isHide") ?: obj.boolVal("is_hide") ?: false
            if (isHide) return@mapNotNull null
            val id = obj.longVal("id") ?: return@mapNotNull null
            val name = obj.str("name").trim()
            if (name.isEmpty()) return@mapNotNull null
            val fileNum = obj.intVal("fileNums")
                ?: obj.intVal("fileNum")
                ?: obj.intVal("file_nums")
                ?: obj.intVal("file_num")
                ?: obj.intVal("count")
                ?: 0
            val cover = obj.str("cover")
            MtPersonDto(id = id, name = name, fileNum = fileNum, cover = cover, isHide = false)
        }
    }

    fun parseAddressList(body: String): List<MtAddressDto> {
        val arr = extractArrayOrField(body, "list", "result") ?: return emptyList()
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val id = obj.str("id").ifBlank { return@mapNotNull null }
            val name = obj.str("name").ifBlank { id }
            val groupType = obj.str("groupType").ifBlank {
                if (id.startsWith("country:", ignoreCase = true)) "country" else "city"
            }
            val countryCode = obj.str("countryCode").ifBlank {
                if (groupType == "country") id.substringAfter("country:", "") else ""
            }
            val count = obj.intVal("count")
                ?: obj.intVal("fileNums")
                ?: obj.intVal("fileNum")
                ?: 0
            MtAddressDto(
                id = id,
                name = name,
                groupType = groupType,
                countryCode = countryCode,
                count = count
            )
        }
    }

    fun parseTimelineMonths(body: String): List<MtTimelineMonthDto> {
        val arr = extractArrayOrField(body, "list", "result") ?: return emptyList()
        return arr.mapNotNull { el ->
            val obj = el as? JsonObject ?: return@mapNotNull null
            val mField = obj.str("m")
            val rawMonthStr = obj.str("month")
            val yearNum = obj.intVal("year")
            val monthNum = obj.intVal("month")
            val monthKey = when {
                mField.isNotBlank() -> mField
                rawMonthStr.contains('-') -> rawMonthStr
                yearNum != null && monthNum != null && monthNum in 1..12 -> {
                    "%04d-%02d".format(Locale.US, yearNum, monthNum)
                }
                else -> ""
            }
            if (monthKey.isBlank()) return@mapNotNull null
            val count = obj.intVal("count") ?: 0
            MtTimelineMonthDto(month = monthKey, count = count)
        }
    }

    fun parseTimelineExtra(body: String): Map<String, List<MtFileRefDto>> {
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return emptyMap()
        val extraObj = root["extra"] as? JsonObject ?: return emptyMap()
        val out = LinkedHashMap<String, List<MtFileRefDto>>(extraObj.size)
        for ((monthKey, monthVal) in extraObj.entries) {
            val refs = parseGroupedOrFlatFileRefsElement(monthVal)
            if (refs.isNotEmpty()) {
                out[monthKey] = refs
            }
        }
        return out
    }

    fun parseTimelineCount(body: String): Int? {
        val el = runCatching { json.parseToJsonElement(body) }.getOrNull() ?: return null
        return when (el) {
            is JsonPrimitive -> el.intOrNull ?: el.contentOrNull?.trim()?.toIntOrNull()
            is JsonObject -> el.intVal("count") ?: el.intVal("totalCount")
            else -> null
        }
    }

    fun parseFilesInfo(body: String): List<MtFileRefDto> {
        val element = runCatching { json.parseToJsonElement(body) }.getOrNull() ?: return emptyList()
        val arr = when (element) {
            is JsonArray -> element
            is JsonObject -> (element["list"] as? JsonArray) ?: (element["result"] as? JsonArray) ?: JsonArray(emptyList())
            else -> JsonArray(emptyList())
        }
        return arr.mapNotNull { el ->
            (el as? JsonObject)?.let(::parseFileRefObject)
        }
    }

    fun parseShareAlbumVisit(body: String, nowMs: Long = System.currentTimeMillis()): MtShareAlbumVisitDto {
        val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return MtShareAlbumVisitDto(msg = "invalid json")
        val msg = obj.str("msg").ifBlank { null }
        val albumId = obj.longVal("id") ?: 0L
        val name = obj.str("name")
        val count = obj.intVal("count") ?: 0
        val authCode = obj.str("auth_code")
        val expiresMs = normalizeExpiryMs(obj.longVal("expires_in") ?: 0L, nowMs)
        return MtShareAlbumVisitDto(
            albumId = albumId,
            name = name,
            count = count,
            authCode = authCode,
            expiresInMs = expiresMs,
            msg = msg
        )
    }

    fun parseShareHomepageVisit(body: String, nowMs: Long = System.currentTimeMillis()): MtShareHomepageVisitDto {
        val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull()
            ?: return MtShareHomepageVisitDto(msg = "invalid json")
        val msg = obj.str("msg").ifBlank { null }
        val id = obj.longVal("id") ?: 0L
        val title = obj.str("title")
        val authCode = obj.str("auth_code")
        val expiresMs = normalizeExpiryMs(obj.longVal("expires_in") ?: 0L, nowMs)
        val items = (obj["items"] as? JsonArray).orEmpty().mapNotNull { el ->
            val itemObj = el as? JsonObject ?: return@mapNotNull null
            val key = itemObj.str("key").ifBlank { return@mapNotNull null }
            MtShareHomepageItemDto(
                targetType = itemObj.str("targetType").ifBlank { "album_share" },
                key = key,
                title = itemObj.str("title").ifBlank { "分享相册" },
                count = itemObj.intVal("count") ?: 0,
                passwordRequired = itemObj.boolVal("passwordRequired") ?: false
            )
        }
        return MtShareHomepageVisitDto(
            id = id,
            title = title,
            authCode = authCode,
            expiresInMs = expiresMs,
            items = items,
            msg = msg
        )
    }

    fun parseFileRefObject(obj: JsonObject): MtFileRefDto? {
        val id = obj.longVal("id") ?: obj.longVal("fileId") ?: return null
        val md5 = obj.str("MD5").ifBlank { obj.str("md5") }
        val filePath = obj.str("filePath")
        val rawName = obj.str("fileName").ifBlank {
            filePath.substringAfterLast('/', "").substringAfterLast('\\', "")
        }
        val fileType = obj.str("fileType")
        val fileSize = obj.longVal("fileSize") ?: 0L
        val duration = obj.doubleVal("duration")
        val tokenAt = parseTimestampMs(obj.str("tokenAt"))
        val rawW = obj.intVal("width") ?: 0
        val rawH = obj.intVal("height") ?: 0
        val rawRotate = obj.intVal("m_rotate") ?: obj.intVal("R") ?: 0
        val normRotate = ((rawRotate % 360) + 360) % 360
        val swapDims = (normRotate == 90 || normRotate == 270) && rawW > 0 && rawH > 0
        val width = if (swapDims) rawH else rawW
        val height = if (swapDims) rawW else rawH
        return MtFileRefDto(
            id = id,
            md5 = md5,
            fileName = rawName,
            fileType = fileType,
            tokenAtMs = tokenAt,
            fileSize = fileSize,
            width = width,
            height = height,
            durationSec = duration,
            filePath = filePath
        )
    }

    fun parseTimestampMs(raw: String?): Long {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return 0L
        val numeric = trimmed.toLongOrNull()
        if (numeric != null) {
            return if (trimmed.length <= 10) numeric * 1000L else numeric
        }
        runCatching { return Instant.parse(trimmed).toEpochMilli() }
        runCatching { return OffsetDateTime.parse(trimmed).toInstant().toEpochMilli() }
        runCatching {
            return LocalDateTime.parse(trimmed, DateTimeFormatter.ISO_LOCAL_DATE_TIME)
                .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }
        runCatching {
            return LocalDateTime.parse(trimmed, DATE_TIME_SPACE_FMT)
                .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }
        runCatching {
            return LocalDateTime.parse(trimmed, DATE_SLASH_SPACE_FMT)
                .atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }
        runCatching {
            return LocalDate.parse(trimmed, DateTimeFormatter.ISO_LOCAL_DATE)
                .atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        }
        return 0L
    }

    fun detectMediaType(
        fileName: String,
        fileType: String?,
        durationSec: Double? = null,
        hasMd5: Boolean = false
    ): MediaType? {
        if ((durationSec ?: 0.0) > 0.0) return MediaType.VIDEO
        val ft = fileType?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (ft in VIDEO_TYPE_TOKENS || ft.startsWith("video/")) return MediaType.VIDEO
        MediaFileFilter.detectMediaType(fileName)?.let { return it }
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext in RAW_EXTENSIONS) return MediaType.PHOTO
        if (ft in PHOTO_TYPE_TOKENS || ft.startsWith("image/")) return MediaType.PHOTO
        if (hasMd5) return MediaType.PHOTO
        return null
    }

    fun inferDisplayFileName(
        id: Long,
        fileName: String,
        fileType: String?,
        mediaType: MediaType
    ): String {
        if (fileName.isNotBlank()) return fileName
        val ft = fileType?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val ext = when {
            ft.isBlank() || ft in setOf("image", "photo", "video", "live", "livephoto", "livephotos", "motion", "motionphoto") -> {
                if (mediaType == MediaType.VIDEO) "mp4" else "jpg"
            }
            ft.contains('/') -> ft.substringAfter('/').ifBlank { "jpg" }
            else -> ft
        }
        return "$id.$ext"
    }

    private fun extractArrayOrField(body: String, vararg fieldNames: String): JsonArray? {
        val el = runCatching { json.parseToJsonElement(body) }.getOrNull() ?: return null
        return when (el) {
            is JsonArray -> el
            is JsonObject -> fieldNames.firstNotNullOfOrNull { key -> el[key] as? JsonArray }
            else -> null
        }
    }

    private fun mergeRefs(base: MtFileRefDto, extra: MtFileRefDto): MtFileRefDto {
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

    fun isHeicFormat(fileName: String, fileType: String?): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext in HEIC_EXTENSIONS) return true
        val ft = fileType?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return ft == "heic" || ft == "heif" || ft == "image/heic" || ft == "image/heif"
    }

    fun isRawFormat(fileName: String, fileType: String?): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext in RAW_EXTENSIONS) return true
        val ft = fileType?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return ft in RAW_EXTENSIONS || ft == "raw"
    }

    fun isGifFormat(fileName: String, fileType: String?): Boolean {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext == "gif") return true
        val ft = fileType?.trim()?.lowercase(Locale.ROOT).orEmpty()
        return ft == "gif" || ft == "image/gif"
    }

    fun buildThumbnailUrl(
        baseUrl: String,
        fileId: String,
        md5: String,
        mediaType: MediaType,
        authCode: String,
        albumId: Long? = null
    ): String {
        val cleanBase = baseUrl.trimEnd('/')
        val safeMd5 = urlEncodePath(md5.ifBlank { fileId })
        val thumbType = if (mediaType == MediaType.VIDEO) "poster" else "s260"
        val sb = StringBuilder("$cleanBase/gateway/$thumbType/$safeMd5?auth_code=${urlEncodeQuery(authCode)}&id=${urlEncodeQuery(fileId)}")
        if (albumId != null && albumId > 0L) {
            sb.append("&albumId=").append(albumId)
        }
        return sb.toString()
    }

    fun buildPhotoUrls(
        baseUrl: String,
        fileId: String,
        md5: String,
        fileName: String,
        fileType: String?,
        authCode: String,
        sdkInt: Int,
        albumId: Long? = null,
        quality: PhotoQualityMode = PhotoQualityMode.ORIGINAL
    ): List<String> {
        val safeMd5 = md5.ifBlank { fileId }
        val isRaw = isRawFormat(fileName, fileType)
        val isLegacyHeic = isHeicFormat(fileName, fileType) && sdkInt < 28
        val isGif = isGifFormat(fileName, fileType)

        return when (quality) {
            PhotoQualityMode.DATA_SAVER_PROXY -> when {
                isRaw -> listOf(
                    buildDirectFileUrl(baseUrl, fileId, md5, authCode, type = "proxy", albumId = albumId),
                    buildDirectFileUrl(baseUrl, fileId, md5, authCode, type = "hd", albumId = albumId),
                    buildJpegUrl(baseUrl, safeMd5, authCode, albumId)
                )
                isLegacyHeic -> listOf(
                    buildDirectFileUrl(baseUrl, fileId, md5, authCode, type = "proxy", albumId = albumId),
                    buildJpegUrl(baseUrl, safeMd5, authCode, albumId),
                    buildDirectFileUrl(baseUrl, fileId, md5, authCode, type = "hd", albumId = albumId)
                )
                isGif -> listOf(
                    buildDirectFileUrl(baseUrl, fileId, md5, authCode, type = "proxy", albumId = albumId),
                    buildDirectFileUrl(baseUrl, fileId, md5, authCode, type = "ori", albumId = albumId)
                )
                else -> listOf(
                    buildDirectFileUrl(baseUrl, fileId, md5, authCode, type = "proxy", albumId = albumId),
                    buildDirectFileUrl(baseUrl, fileId, md5, authCode, type = "hd", albumId = albumId),
                    buildDirectFileUrl(baseUrl, fileId, md5, authCode, type = "ori", albumId = albumId)
                )
            }
            PhotoQualityMode.BALANCED_HD -> when {
                isRaw -> listOf(
                    buildDirectFileUrl(baseUrl, fileId, md5, authCode, type = "hd", albumId = albumId),
                    buildDirectFileUrl(baseUrl, fileId, md5, authCode, type = "proxy", albumId = albumId),
                    buildJpegUrl(baseUrl, safeMd5, authCode, albumId)
                )
                isLegacyHeic -> listOf(
                    buildDirectFileUrl(baseUrl, fileId, md5, authCode, type = "hd", albumId = albumId),
                    buildDirectFileUrl(baseUrl, fileId, md5, authCode, type = "proxy", albumId = albumId),
                    buildJpegUrl(baseUrl, safeMd5, authCode, albumId)
                )
                isGif -> listOf(
                    buildDirectFileUrl(baseUrl, fileId, md5, authCode, type = "ori", albumId = albumId),
                    buildDirectFileUrl(baseUrl, fileId, md5, authCode, type = "hd", albumId = albumId)
                )
                else -> listOf(
                    buildDirectFileUrl(baseUrl, fileId, md5, authCode, type = "hd", albumId = albumId),
                    buildDirectFileUrl(baseUrl, fileId, md5, authCode, type = "proxy", albumId = albumId),
                    buildDirectFileUrl(baseUrl, fileId, md5, authCode, type = "ori", albumId = albumId)
                )
            }
            PhotoQualityMode.ORIGINAL -> when {
                isRaw -> listOf(
                    buildDirectFileUrl(baseUrl, fileId, md5, authCode, type = "hd", albumId = albumId),
                    buildJpegUrl(baseUrl, safeMd5, authCode, albumId)
                )
                isLegacyHeic -> listOf(
                    buildJpegUrl(baseUrl, safeMd5, authCode, albumId),
                    buildDirectFileUrl(baseUrl, fileId, md5, authCode, type = "hd", albumId = albumId)
                )
                else -> listOf(
                    buildDirectFileUrl(baseUrl, fileId, md5, authCode, type = "ori", albumId = albumId)
                )
            }
        }
    }

    fun parseFileDetailMetadata(body: String): RemoteMediaMetadata? {
        val obj = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val tokenAtMs = parseTimestampMs(obj.str("tokenAt"))
        val rawW = obj.intVal("width") ?: 0
        val rawH = obj.intVal("height") ?: 0
        val rawRotate = obj.intVal("m_rotate") ?: obj.intVal("R") ?: 0
        val normRotate = ((rawRotate % 360) + 360) % 360
        val swapDims = (normRotate == 90 || normRotate == 270) && rawW > 0 && rawH > 0
        val width = if (swapDims) rawH else rawW
        val height = if (swapDims) rawW else rawH

        val gpsObj = obj["gpsInfo"] as? JsonObject ?: obj
        val province = gpsObj.str("province")
        val city = gpsObj.str("city")
        val district = gpsObj.str("district")
        val township = gpsObj.str("township")
        val country = gpsObj.str("country")
        val parts = listOf(country, province, city, district, township)
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        val locationText = parts.takeLast(3).joinToString(" · ").ifBlank { null }

        return RemoteMediaMetadata(
            takenAtMs = tokenAtMs,
            locationText = locationText,
            width = width,
            height = height
        )
    }

    fun partitionSelectedTargets(folders: List<SelectedFolderEntity>): MtSelectedDimensions {
        val peopleIds = LinkedHashSet<Long>()
        val locations = LinkedHashMap<String, MtLocationTarget>()
        val albumIds = LinkedHashSet<Long>()
        val folderTargets = LinkedHashMap<Long, Boolean>()
        val months = LinkedHashSet<String>()
        var hasWholeRoot = false

        for (folder in folders) {
            val raw = folder.folderId.ifBlank { folder.folderPath }.trim().trim('/')
            when {
                raw.startsWith(PREFIX_PERSON) -> {
                    raw.removePrefix(PREFIX_PERSON).toLongOrNull()?.let { peopleIds += it }
                }
                raw.startsWith(PREFIX_LOC_CITY) -> {
                    val city = raw.removePrefix(PREFIX_LOC_CITY).trim()
                    if (city.isNotEmpty()) {
                        locations[raw] = MtLocationTarget(
                            rawPath = raw,
                            isCountry = false,
                            countryCode = "",
                            cityOrLabel = city
                        )
                    }
                }
                raw.startsWith(PREFIX_LOC_COUNTRY) -> {
                    val rest = raw.removePrefix(PREFIX_LOC_COUNTRY)
                    val code = rest.substringBefore(':').trim()
                    val label = rest.substringAfter(':', code).trim()
                    if (code.isNotEmpty()) {
                        locations[raw] = MtLocationTarget(
                            rawPath = raw,
                            isCountry = true,
                            countryCode = code,
                            cityOrLabel = label
                        )
                    }
                }
                raw.startsWith(PREFIX_ALBUM) -> {
                    raw.removePrefix(PREFIX_ALBUM).toLongOrNull()?.let { albumIds += it }
                }
                raw.startsWith(PREFIX_FOLDER) -> {
                    raw.removePrefix(PREFIX_FOLDER).toLongOrNull()?.let { fid ->
                        val prev = folderTargets[fid] ?: false
                        folderTargets[fid] = prev || folder.includeSubfolders
                    }
                }
                raw.startsWith(PREFIX_MONTH) -> {
                    val m = raw.removePrefix(PREFIX_MONTH).trim()
                    if (m.isNotEmpty()) months += m
                }
                raw == ROOT_TIMELINE || raw == ROOT_ALBUMS || raw == ROOT_FOLDERS || raw.isEmpty() -> {
                    hasWholeRoot = true
                }
            }
        }

        return MtSelectedDimensions(
            peopleIds = peopleIds.toList(),
            locations = locations.values.toList(),
            albumIds = albumIds.toList(),
            folderTargets = folderTargets.entries.map { it.key to it.value },
            months = months.toList(),
            hasWholeRoot = hasWholeRoot
        )
    }

    fun buildSearchV2Payload(criteria: MtPhotosSearchCriteria): String {
        return buildJsonObject {
            criteria.startDateMs?.let { put("tokenAtStart", it) }
            criteria.endDateMs?.let { put("tokenAtEnd", it) }
            if (criteria.peopleIds.isNotEmpty()) {
                putJsonArray("people") { criteria.peopleIds.forEach { add(JsonPrimitive(it)) } }
                put("peopleUseOr", !criteria.peopleMatchAll)
            }
            if (criteria.albumIds.isNotEmpty()) {
                putJsonArray("albumIds") { criteria.albumIds.forEach { add(JsonPrimitive(it)) } }
                put("albumUseOr", true)
            }
            criteria.placeL0?.takeIf { it.isNotBlank() }?.let { put("placeL0", it) }
            criteria.placeL1?.takeIf { it.isNotBlank() }?.let { put("placeL1", it) }
            criteria.placeL2?.takeIf { it.isNotBlank() }?.let { put("placeL2", it) }
            if (criteria.photosOnly) {
                put("fileType", "image")
            }
        }.toString()
    }

    fun intersectRefSets(sets: List<List<MtFileRefDto>>): List<MtFileRefDto> {
        if (sets.isEmpty()) return emptyList()
        val firstMap = LinkedHashMap<Long, MtFileRefDto>()
        for (ref in sets[0]) {
            val prev = firstMap[ref.id]
            firstMap[ref.id] = if (prev == null) ref else mergeRefs(prev, ref)
        }
        if (sets.size == 1) return firstMap.values.toList()

        var commonIds: MutableSet<Long> = firstMap.keys.toMutableSet()
        val allMerged = LinkedHashMap<Long, MtFileRefDto>(firstMap)

        for (i in 1 until sets.size) {
            val nextSet = sets[i]
            val nextIds = HashSet<Long>(nextSet.size)
            for (ref in nextSet) {
                nextIds += ref.id
                val existing = allMerged[ref.id]
                allMerged[ref.id] = if (existing == null) ref else mergeRefs(existing, ref)
            }
            commonIds.retainAll(nextIds)
            if (commonIds.isEmpty()) return emptyList()
        }

        return commonIds.mapNotNull { allMerged[it] }
    }

    fun buildDirectFileUrl(
        baseUrl: String,
        fileId: String,
        md5: String,
        authCode: String,
        type: String = "ori",
        albumId: Long? = null
    ): String {
        val cleanBase = baseUrl.trimEnd('/')
        val safeMd5 = urlEncodePath(md5.ifBlank { fileId })
        val sb = StringBuilder(
            "$cleanBase/gateway/file/${urlEncodePath(fileId)}/$safeMd5?auth_code=${urlEncodeQuery(authCode)}&type=${urlEncodeQuery(type)}"
        )
        if (albumId != null && albumId > 0L) {
            sb.append("&albumId=").append(albumId)
        }
        return sb.toString()
    }

    fun buildJpegUrl(
        baseUrl: String,
        md5: String,
        authCode: String,
        albumId: Long? = null
    ): String {
        val cleanBase = baseUrl.trimEnd('/')
        val sb = StringBuilder("$cleanBase/gateway/jpeg/${urlEncodePath(md5)}?auth_code=${urlEncodeQuery(authCode)}")
        if (albumId != null && albumId > 0L) {
            sb.append("&albumId=").append(albumId)
        }
        return sb.toString()
    }

    fun resolveStreamLink(baseUrl: String, rawLink: String): String {
        val trimmed = rawLink.trim()
        if (trimmed.startsWith("http://", ignoreCase = true) ||
            trimmed.startsWith("https://", ignoreCase = true)
        ) {
            return trimmed
        }
        val cleanBase = baseUrl.trimEnd('/')
        val cleanRel = trimmed.trimStart('/')
        return "$cleanBase/$cleanRel"
    }

    fun urlEncodeQuery(value: String): String = URLEncoder.encode(value, "UTF-8")

    private fun urlEncodePath(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    private fun urlDecode(value: String): String =
        runCatching { URLDecoder.decode(value, "UTF-8") }.getOrDefault(value)

    private fun extractQueryParam(rawQuery: String?, key: String): String? {
        if (rawQuery.isNullOrBlank()) return null
        return rawQuery.split('&')
            .firstOrNull { it.substringBefore('=') == key }
            ?.substringAfter('=', "")
            ?.let(::urlDecode)
            ?.ifBlank { null }
    }

    private fun normalizeExpiryMs(rawExpiry: Long, nowMs: Long): Long {
        if (rawExpiry <= 0L) return nowMs + 12L * 3600L * 1000L
        return when {
            rawExpiry < 1_000_000_000L -> nowMs + rawExpiry * 1000L
            rawExpiry < 10_000_000_000L -> rawExpiry * 1000L
            else -> rawExpiry
        }
    }

    private fun JsonObject.str(key: String): String {
        val el: JsonElement = this[key] ?: return ""
        if (el is JsonNull) return ""
        return (el as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
    }

    private fun JsonObject.longVal(key: String): Long? {
        val el = this[key] ?: return null
        if (el is JsonNull) return null
        val p = el as? JsonPrimitive ?: return null
        return p.longOrNull ?: p.doubleOrNull?.toLong() ?: p.contentOrNull?.trim()?.toLongOrNull()
    }

    private fun JsonObject.intVal(key: String): Int? {
        val el = this[key] ?: return null
        if (el is JsonNull) return null
        val p = el as? JsonPrimitive ?: return null
        return p.intOrNull ?: p.doubleOrNull?.toInt() ?: p.contentOrNull?.trim()?.toIntOrNull()
    }

    private fun JsonObject.doubleVal(key: String): Double? {
        val el = this[key] ?: return null
        if (el is JsonNull) return null
        val p = el as? JsonPrimitive ?: return null
        return p.doubleOrNull ?: p.contentOrNull?.trim()?.toDoubleOrNull()
    }

    private fun JsonObject.boolVal(key: String): Boolean? {
        val el = this[key] ?: return null
        if (el is JsonNull) return null
        val p = el as? JsonPrimitive ?: return null
        return p.booleanOrNull ?: p.contentOrNull?.trim()?.lowercase(Locale.ROOT)?.let {
            when (it) {
                "true", "1" -> true
                "false", "0" -> false
                else -> null
            }
        }
    }
}
