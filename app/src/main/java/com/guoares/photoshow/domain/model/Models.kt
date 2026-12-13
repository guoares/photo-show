package com.guoares.photoshow.domain.model

import com.guoares.photoshow.data.local.MediaItemEntity
import kotlinx.serialization.Serializable

enum class SourceCategory(val title: String) {
    NAS("家庭 NAS / 局域网"),
    CLOUD_DIRECT("国内主流云盘"),
    SELF_HOSTED("自建相册服务"),
    LOCAL("本地存储 / SD卡")
}

enum class SourceType(
    val displayName: String,
    val category: SourceCategory,
    val defaultPort: Int?,
    val helpHint: String
) {
    SMB(
        displayName = "SMB / NAS 局域网共享",
        category = SourceCategory.NAS,
        defaultPort = 445,
        helpHint = "填写局域网 IP（如 192.168.1.10）、共享名（如 photos）以及 NAS 账号密码（支持群晖、飞牛 fnOS、威联通、极空间、绿联等）"
    ),
    WEBDAV(
        displayName = "WebDAV 通用",
        category = SourceCategory.NAS,
        defaultPort = 5006,
        helpHint = "填写完整 WebDAV 地址（如 http://192.168.1.10:5005 或 Nextcloud /remote.php/dav/files/用户名）与账号密码"
    ),
    ALIST_WEBDAV(
        displayName = "Alist / OpenList（移动/天翼/夸克聚合）",
        category = SourceCategory.CLOUD_DIRECT,
        defaultPort = 5244,
        helpHint = "填写家中 NAS 部署的 Alist / OpenList WebDAV 地址（如 http://192.168.1.10:5244/dav）及账号密码，可稳定聚合夸克、移动、天翼等全网盘"
    ),
    CHINA_MOBILE_139(
        displayName = "中国移动云盘 (139直连)",
        category = SourceCategory.CLOUD_DIRECT,
        defaultPort = null,
        helpHint = "电脑浏览器登录 yun.139.com，按 F12 在网络请求 /file/list 的请求头中复制 Authorization（Basic 后面或完整内容均可），APP 内支持自动续期"
    ),
    CLOUD_189(
        displayName = "天翼云盘 (189直连)",
        category = SourceCategory.CLOUD_DIRECT,
        defaultPort = null,
        helpHint = "支持填入天翼账号和密码自动登录，或从网页版 cloud.189.cn 复制包含 COOKIE_LOGIN_USER 的 Cookie（免验证码更稳定）"
    ),
    ALIYUN_DRIVE(
        displayName = "阿里云盘 (开放平台)",
        category = SourceCategory.CLOUD_DIRECT,
        defaultPort = null,
        helpHint = "填入阿里云盘开放平台授权 RefreshToken（或 AccessToken + 可选 ClientId/Secret）"
    ),
    BAIDU_NETDISK(
        displayName = "百度网盘 (开放平台)",
        category = SourceCategory.CLOUD_DIRECT,
        defaultPort = null,
        helpHint = "填入百度网盘开放平台授权 AccessToken（及可选 RefreshToken / AppKey / SecretKey）"
    ),
    PAN_115(
        displayName = "115网盘 (开放平台)",
        category = SourceCategory.CLOUD_DIRECT,
        defaultPort = null,
        helpHint = "填入 115 开放平台授权 AccessToken（及可选 RefreshToken）"
    ),
    IMMICH(
        displayName = "Immich 自建相册",
        category = SourceCategory.SELF_HOSTED,
        defaultPort = 2283,
        helpHint = "填写 Immich 服务地址（如 http://192.168.1.10:2283）和用户 API Key"
    ),
    SYNOLOGY_PHOTOS(
        displayName = "群晖 Synology Photos",
        category = SourceCategory.SELF_HOSTED,
        defaultPort = 5000,
        helpHint = "填写群晖 DSM 地址（如 http://192.168.1.10:5000）以及群晖账号密码"
    ),
    MT_PHOTOS(
        displayName = "MT Photos 自建相册",
        category = SourceCategory.SELF_HOSTED,
        defaultPort = 8063,
        helpHint = "填写 MT Photos 服务地址（如 http://192.168.1.10:8063），支持 API Key（推荐长期挂机）、账号密码（支持 2FA 与 365 天免重登）或直接粘贴公开分享链接免密接入"
    ),
    LOCAL(
        displayName = "平板本地 / SD卡目录",
        category = SourceCategory.LOCAL,
        defaultPort = null,
        helpHint = "填写或选择平板本机存储或 TF/SD 卡路径（默认 /storage/emulated/0/DCIM）"
    )
}

enum class MediaType {
    PHOTO,
    VIDEO
}

enum class PortraitDisplayMode(val label: String) {
    BLUR_AMBIENT("毛玻璃背景填充"),
    DUAL_SIDE_BY_SIDE("智能竖图双拼"),
    FIT_CENTER("纯黑居中完整"),
    CENTER_CROP("裁切铺满屏幕")
}

enum class NightSleepMode(val label: String) {
    RELEASE_SCREEN_WAKE_ALARM("释放常亮真息屏 + 定时唤醒"),
    DIM_BLACK_OVERLAY("极暗背光纯黑遮罩")
}

enum class SlideshowOrder(val label: String) {
    SHUFFLE("智能随机轮播"),
    DATE_DESC("按时间倒序（最新优先）"),
    DATE_ASC("按时间正序（回忆顺序）"),
    NAME_ASC("按文件名顺序")
}

enum class ClockPosition(val label: String) {
    TOP_RIGHT("右上角"),
    BOTTOM_RIGHT("右下角"),
    TOP_LEFT("左上角"),
    HIDDEN("隐藏时钟")
}

@Serializable
data class SourceCredentials(
    val username: String = "",
    val password: String = "",
    val token: String = "",
    val refreshToken: String = "",
    val clientId: String = "",
    val clientSecret: String = "",
    val cookie: String = "",
    val extraJson: String = ""
)

data class RemoteEntry(
    val id: String,
    val name: String,
    val path: String,
    val isDirectory: Boolean,
    val size: Long = 0L,
    val modifiedAt: Long = 0L,
    val mediaType: MediaType? = null,
    val thumbnailUrl: String? = null,
    val extraId: String? = null
)

enum class PhotoQualityMode(val label: String, val description: String) {
    DATA_SAVER_PROXY(
        label = "省流预览图（省流 90%+）",
        description = "优先使用 MT Photos 预览图 (proxy) 或云盘缩略图，单张约 150~400KB，适合公网或流量敏感环境"
    ),
    BALANCED_HD(
        label = "高清预览图（推荐，省流约 80%）",
        description = "优先使用 MT Photos 高清预览图 (hd) / Immich 与群晖高清预览，清晰度匹配平板，未生成时自动回退"
    ),
    ORIGINAL(
        label = "无损原图（最高画质）",
        description = "直接读取原始照片（RAW 与 Android 8 以下 HEIC 仍自动兼容回退）"
    )
}

enum class VideoPlaybackMode(val label: String, val description: String) {
    TRANSCODE_FIRST(
        label = "优先转码低码率（推荐）",
        description = "MT Photos 优先只读播放服务端已生成的转码版本，无转码副本时自动回退原画"
    ),
    ORIGINAL(
        label = "原画直连播放",
        description = "直接串流原始视频文件，适合千兆局域网"
    ),
    POSTER_ONLY(
        label = "仅显示视频封面（零视频流量）",
        description = "轮播到视频时按普通照片展示高清封面图，不消耗视频流量"
    ),
    SKIP_VIDEOS(
        label = "跳过视频（仅播照片）",
        description = "轮播与联合筛选中自动跳过所有视频"
    )
}

enum class FilterCombineMode(val label: String, val description: String) {
    INTERSECT_DIMENSIONS(
        label = "跨维度联合交集（推荐）",
        description = "拍摄日期 ∧ 人物 ∧ 地点 ∧ 相册/文件夹 同时满足才加入轮播；未勾选的维度不限制"
    ),
    UNION_ALL(
        label = "多目录合并并集",
        description = "勾选的所有相册/人物/地点/文件夹各自合并加入，并统一按拍摄日期范围过滤"
    )
}

data class SlideshowSettings(
    val intervalSeconds: Int = 12,
    val order: SlideshowOrder = SlideshowOrder.SHUFFLE,
    val kenBurnsEnabled: Boolean = true,
    val portraitMode: PortraitDisplayMode = PortraitDisplayMode.BLUR_AMBIENT,
    val photoQualityMode: PhotoQualityMode = PhotoQualityMode.BALANCED_HD,
    val videoPlaybackMode: VideoPlaybackMode = VideoPlaybackMode.TRANSCODE_FIRST,
    val videoMuted: Boolean = false,
    val maxVideoSeconds: Int = 180,
    val filterStartDate: String = "",
    val filterEndDate: String = "",
    val filterCombineMode: FilterCombineMode = FilterCombineMode.INTERSECT_DIMENSIONS,
    val filterPeopleMatchAll: Boolean = false,
    val keepScreenOn: Boolean = true,
    val clockPosition: ClockPosition = ClockPosition.TOP_RIGHT,
    val use24HourClock: Boolean = true,
    val showLunarDate: Boolean = true,
    val showWeather: Boolean = true,
    val weatherCity: String = "北京",
    val weatherLat: Double = 39.9042,
    val weatherLon: Double = 116.4074,
    val showExifInfo: Boolean = true,
    val nightScheduleEnabled: Boolean = false,
    val sleepHour: Int = 23,
    val sleepMinute: Int = 0,
    val wakeHour: Int = 7,
    val wakeMinute: Int = 0,
    val nightSleepMode: NightSleepMode = NightSleepMode.DIM_BLACK_OVERLAY,
    val showNightClock: Boolean = true,
    val autoStartOnBoot: Boolean = false,
    val autoRefreshHours: Int = 6
)

data class WeatherInfo(
    val cityName: String,
    val temperatureC: Double,
    val weatherCode: Int,
    val conditionText: String,
    val updatedAt: Long
)

data class CitySearchResult(
    val name: String,
    val admin1: String,
    val country: String,
    val latitude: Double,
    val longitude: Double
) {
    val displayLabel: String
        get() = listOf(name, admin1, country).filter { it.isNotBlank() }.distinct().joinToString(" · ")
}

sealed class SlideFrame {
    abstract val stableKey: String

    data class Single(val item: MediaItemEntity) : SlideFrame() {
        override val stableKey: String = item.id
    }

    data class DualPortrait(
        val left: MediaItemEntity,
        val right: MediaItemEntity
    ) : SlideFrame() {
        override val stableKey: String = "${left.id}|${right.id}"
    }
}
