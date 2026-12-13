package com.guoares.photoshow.ui.settings

import android.app.DatePickerDialog
import android.content.Intent
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.LocationCity
import androidx.compose.material.icons.filled.NightlightRound
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Wallpaper
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.guoares.photoshow.PhotoShowApp
import com.guoares.photoshow.domain.model.CitySearchResult
import com.guoares.photoshow.domain.model.ClockPosition
import com.guoares.photoshow.domain.model.FilterCombineMode
import com.guoares.photoshow.domain.model.NightSleepMode
import com.guoares.photoshow.domain.model.PhotoQualityMode
import com.guoares.photoshow.domain.model.PortraitDisplayMode
import com.guoares.photoshow.domain.model.SlideshowOrder
import com.guoares.photoshow.domain.model.SlideshowSettings
import com.guoares.photoshow.domain.model.VideoPlaybackMode
import com.guoares.photoshow.util.MediaDateFilterUtil
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    onBack: () -> Unit
) {
    val context = LocalContext.current
    val container = (context.applicationContext as PhotoShowApp).container
    val settingsRepo = container.settingsRepository
    val weatherRepo = container.weatherRepository
    val syncRepo = container.syncRepository
    val scope = rememberCoroutineScope()

    val settings by settingsRepo.settingsFlow.collectAsState(initial = SlideshowSettings())
    var showCityPicker by remember { mutableStateOf(false) }
    var isSyncing by remember { mutableStateOf(false) }
    var syncStatusText by remember { mutableStateOf<String?>(null) }

    fun update(block: (SlideshowSettings) -> SlideshowSettings) {
        scope.launch {
            settingsRepo.update(block)
        }
    }

    fun openDatePicker(initialIso: String, onPicked: (String) -> Unit) {
        val initDate = runCatching { LocalDate.parse(initialIso.trim()) }.getOrElse { LocalDate.now() }
        DatePickerDialog(
            context,
            { _, year, monthZero, day ->
                onPicked(String.format(Locale.US, "%04d-%02d-%02d", year, monthZero + 1, day))
            },
            initDate.year,
            initDate.monthValue - 1,
            initDate.dayOfMonth
        ).show()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("相框设置与无人值守管理") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 24.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp)
        ) {
            // Section 0: Quality & Data Saver
            SettingsSectionCard("画质与流量省流策略") {
                Text("照片显示画质档位", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PhotoQualityMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.photoQualityMode == mode,
                            onClick = { update { it.copy(photoQualityMode = mode) } },
                            label = { Text(mode.label) }
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = settings.photoQualityMode.description,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(Modifier.height(14.dp))
                Text("视频播放流量策略", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    VideoPlaybackMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.videoPlaybackMode == mode,
                            onClick = { update { it.copy(videoPlaybackMode = mode) } },
                            label = { Text(mode.label) }
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = settings.videoPlaybackMode.description,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            // Section 0.5: Shooting Date & Multi-Dimension Filters
            SettingsSectionCard("轮播筛选规则（拍摄日期与多维联动）") {
                val today = remember { LocalDate.now() }
                val dateSummary = MediaDateFilterUtil.formatRangeSummary(
                    settings.filterStartDate,
                    settings.filterEndDate
                )
                Text(
                    text = "当前拍摄日期范围：$dateSummary",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.Medium
                )
                Spacer(Modifier.height(8.dp))
                Text("拍摄起始日期（快捷设置）", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(Modifier.height(6.dp))
                val quickPresets = remember(today) {
                    listOf(
                        "" to "不限",
                        today.minusDays(30).toString() to "近30天",
                        today.minusMonths(3).toString() to "近3个月",
                        today.minusYears(1).toString() to "近1年",
                        LocalDate.of(today.year, 1, 1).toString() to "今年起"
                    )
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    quickPresets.forEach { (iso, label) ->
                        FilterChip(
                            selected = settings.filterStartDate == iso,
                            onClick = {
                                update {
                                    it.copy(
                                        filterStartDate = iso,
                                        filterEndDate = if (iso.isEmpty()) "" else it.filterEndDate
                                    )
                                }
                            },
                            label = { Text(label) }
                        )
                    }
                }
                Spacer(Modifier.height(8.dp))
                Row(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    OutlinedButton(
                        onClick = {
                            openDatePicker(settings.filterStartDate) { picked ->
                                update { it.copy(filterStartDate = picked) }
                            }
                        }
                    ) {
                        Icon(Icons.Default.DateRange, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (settings.filterStartDate.isBlank()) "指定起始日期..."
                            else "起始：${settings.filterStartDate}"
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            openDatePicker(settings.filterEndDate.ifBlank { settings.filterStartDate }) { picked ->
                                update { it.copy(filterEndDate = picked) }
                            }
                        }
                    ) {
                        Icon(Icons.Default.DateRange, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            if (settings.filterEndDate.isBlank()) "结束日期：至今"
                            else "结束：${settings.filterEndDate}"
                        )
                    }
                    if (settings.filterStartDate.isNotBlank() || settings.filterEndDate.isNotBlank()) {
                        TextButton(
                            onClick = {
                                update { it.copy(filterStartDate = "", filterEndDate = "") }
                            }
                        ) {
                            Text("清空日期")
                        }
                    }
                }

                Spacer(Modifier.height(12.dp))
                Text("多维度条件组合方式（与人物 / 地点 / 相册 / 目录联动）", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterCombineMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.filterCombineMode == mode,
                            onClick = { update { it.copy(filterCombineMode = mode) } },
                            label = { Text(mode.label) }
                        )
                    }
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = settings.filterCombineMode.description,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                Spacer(Modifier.height(8.dp))
                SwitchSettingRow(
                    title = "多个人物需同时同框出现 (AND)",
                    subtitle = "关闭时包含任一所选人物即命中 (OR)；开启时仅筛选同时包含所有已选人物的照片/视频",
                    checked = settings.filterPeopleMatchAll,
                    onCheckedChange = { v -> update { it.copy(filterPeopleMatchAll = v) } }
                )

                Spacer(Modifier.height(8.dp))
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Button(
                        enabled = !isSyncing,
                        onClick = {
                            scope.launch {
                                isSyncing = true
                                syncStatusText = "正在按最新筛选条件同步当前数据源..."
                                val resMap = syncRepo.syncAllEnabled()
                                syncStatusText = if (resMap.isEmpty()) {
                                    "当前未选中活跃播放数据源，请先在数据源管理中设置"
                                } else {
                                    val firstRes = resMap.values.first()
                                    firstRes.fold(
                                        onSuccess = { cnt -> "同步完成：当前共有 $cnt 项符合条件加入轮播" },
                                        onFailure = { err -> "同步失败：${err.message}" }
                                    )
                                }
                                isSyncing = false
                            }
                        }
                    ) {
                        if (isSyncing) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                        } else {
                            Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(16.dp))
                        }
                        Spacer(Modifier.width(6.dp))
                        Text(if (isSyncing) "同步中..." else "应用并重新同步当前数据源")
                    }
                    if (!syncStatusText.isNullOrBlank()) {
                        Text(
                            text = syncStatusText.orEmpty(),
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
            }

            // Section 1: Slideshow & Visuals
            SettingsSectionCard("轮播与视觉效果") {
                Text("照片切换停留时间", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(5 to "5秒", 10 to "10秒", 15 to "15秒", 30 to "30秒", 60 to "1分钟", 180 to "3分钟", 300 to "5分钟").forEach { (sec, label) ->
                        FilterChip(
                            selected = settings.intervalSeconds == sec,
                            onClick = { update { it.copy(intervalSeconds = sec) } },
                            label = { Text(label) }
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                Text("播放顺序", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    SlideshowOrder.entries.forEach { order ->
                        FilterChip(
                            selected = settings.order == order,
                            onClick = { update { it.copy(order = order) } },
                            label = { Text(order.label) }
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                Text("竖图展示策略（适配横屏摆台平板）", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    PortraitDisplayMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.portraitMode == mode,
                            onClick = { update { it.copy(portraitMode = mode) } },
                            label = { Text(mode.label) }
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                SwitchSettingRow(
                    title = "Ken Burns 温和缩放平移特效",
                    subtitle = "老旧低配平板如出现卡顿可关闭以降低 GPU 负载",
                    checked = settings.kenBurnsEnabled,
                    onCheckedChange = { v -> update { it.copy(kenBurnsEnabled = v) } }
                )
                SwitchSettingRow(
                    title = "视频默认静音播放",
                    subtitle = "挂墙常驻时避免突然大声播放视频声音",
                    checked = settings.videoMuted,
                    onCheckedChange = { v -> update { it.copy(videoMuted = v) } }
                )

                Spacer(Modifier.height(8.dp))
                Text("单个视频最长连播时长", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(30 to "30秒", 60 to "1分钟", 180 to "3分钟", 300 to "5分钟", 0 to "完整播完").forEach { (sec, label) ->
                        FilterChip(
                            selected = settings.maxVideoSeconds == sec,
                            onClick = { update { it.copy(maxVideoSeconds = sec) } },
                            label = { Text(label) }
                        )
                    }
                }
            }

            // Section 2: Clock, Weather & EXIF Overlay
            SettingsSectionCard("桌面摆台信息叠加") {
                Text("时钟与天气挂件位置", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ClockPosition.entries.forEach { pos ->
                        FilterChip(
                            selected = settings.clockPosition == pos,
                            onClick = { update { it.copy(clockPosition = pos) } },
                            label = { Text(pos.label) }
                        )
                    }
                }

                Spacer(Modifier.height(8.dp))
                SwitchSettingRow(
                    title = "使用 24 小时制时钟",
                    checked = settings.use24HourClock,
                    onCheckedChange = { v -> update { it.copy(use24HourClock = v) } }
                )
                SwitchSettingRow(
                    title = "显示中国农历日期",
                    checked = settings.showLunarDate,
                    onCheckedChange = { v -> update { it.copy(showLunarDate = v) } }
                )
                SwitchSettingRow(
                    title = "显示照片 EXIF 拍摄时间与地点",
                    subtitle = "MT Photos 仅拉取约 1KB 轻量元数据；其他源仅读取前 256KB 文件头",
                    checked = settings.showExifInfo,
                    onCheckedChange = { v -> update { it.copy(showExifInfo = v) } }
                )
                SwitchSettingRow(
                    title = "显示实时天气",
                    subtitle = "当前城市：${settings.weatherCity}",
                    checked = settings.showWeather,
                    onCheckedChange = { v -> update { it.copy(showWeather = v) } }
                )
                if (settings.showWeather) {
                    OutlinedButton(onClick = { showCityPicker = true }) {
                        Icon(Icons.Default.LocationCity, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text("搜索并切换天气城市（当前：${settings.weatherCity}）")
                    }
                }
            }

            // Section 3: Unattended Tablet Power & System Integration
            SettingsSectionCard("24 小时挂墙值守与定时息屏") {
                SwitchSettingRow(
                    title = "保持屏幕常亮 (Keep Screen On)",
                    subtitle = "防止平板在日间展示期间自动休眠锁屏",
                    checked = settings.keepScreenOn,
                    onCheckedChange = { v -> update { it.copy(keepScreenOn = v) } }
                )
                SwitchSettingRow(
                    title = "开机自动启动电子相册",
                    subtitle = "断电重启或通电开机后自动进入全屏轮播",
                    checked = settings.autoStartOnBoot,
                    onCheckedChange = { v -> update { it.copy(autoStartOnBoot = v) } }
                )

                Spacer(Modifier.height(6.dp))
                Text("后台自动重扫 NAS / 云盘新增照片周期", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                Spacer(Modifier.height(6.dp))
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf(0 to "手动同步", 6 to "每 6 小时", 12 to "每 12 小时", 24 to "每 24 小时").forEach { (hrs, label) ->
                        FilterChip(
                            selected = settings.autoRefreshHours == hrs,
                            onClick = { update { it.copy(autoRefreshHours = hrs) } },
                            label = { Text(label) }
                        )
                    }
                }

                Spacer(Modifier.height(10.dp))
                HorizontalDivider()
                Spacer(Modifier.height(10.dp))

                SwitchSettingRow(
                    title = "夜间定时息屏 / 省电休眠",
                    subtitle = "支持跨零点时段（例如 23:00 休眠至次日 07:00）",
                    checked = settings.nightScheduleEnabled,
                    onCheckedChange = { v -> update { it.copy(nightScheduleEnabled = v) } }
                )

                if (settings.nightScheduleEnabled) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                        horizontalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        TimeAdjusterBox(
                            label = "休眠时间",
                            hour = settings.sleepHour,
                            minute = settings.sleepMinute,
                            onHourDelta = { delta ->
                                update { it.copy(sleepHour = (it.sleepHour + delta + 24) % 24) }
                            },
                            onMinuteDelta = { delta ->
                                update { it.copy(sleepMinute = (it.sleepMinute + delta + 60) % 60) }
                            },
                            modifier = Modifier.weight(1f)
                        )
                        TimeAdjusterBox(
                            label = "唤醒时间",
                            hour = settings.wakeHour,
                            minute = settings.wakeMinute,
                            onHourDelta = { delta ->
                                update { it.copy(wakeHour = (it.wakeHour + delta + 24) % 24) }
                            },
                            onMinuteDelta = { delta ->
                                update { it.copy(wakeMinute = (it.wakeMinute + delta + 60) % 60) }
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }

                    Text("夜间省电策略", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                    Spacer(Modifier.height(6.dp))
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        NightSleepMode.entries.forEach { mode ->
                            FilterChip(
                                selected = settings.nightSleepMode == mode,
                                onClick = { update { it.copy(nightSleepMode = mode) } },
                                label = { Text(mode.label) }
                            )
                        }
                    }
                    if (settings.nightSleepMode == NightSleepMode.DIM_BLACK_OVERLAY) {
                        SwitchSettingRow(
                            title = "极暗模式显示微光夜钟",
                            checked = settings.showNightClock,
                            onCheckedChange = { v -> update { it.copy(showNightClock = v) } }
                        )
                    } else {
                        Text(
                            text = "提示：使用「释放常亮真息屏 + 定时唤醒」时，建议在平板系统设置中将屏幕锁定设为“无”，次日唤醒即可直接恢复相册。",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp)
                        )
                    }
                }

                Spacer(Modifier.height(12.dp))
                OutlinedButton(
                    onClick = {
                        runCatching {
                            context.startActivity(Intent(Settings.ACTION_DREAM_SETTINGS))
                        }
                    }
                ) {
                    Icon(Icons.Default.Wallpaper, contentDescription = null)
                    Spacer(Modifier.width(8.dp))
                    Text("跳转安卓系统「屏保 / Daydream」设置")
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }

    if (showCityPicker) {
        CitySearchDialog(
            initialCity = settings.weatherCity,
            onSearch = { q -> weatherRepo.searchCity(q) },
            onSelect = { city ->
                update {
                    it.copy(
                        weatherCity = city.name,
                        weatherLat = city.latitude,
                        weatherLon = city.longitude
                    )
                }
                showCityPicker = false
            },
            onDismiss = { showCityPicker = false }
        )
    }
}

@Composable
private fun SettingsSectionCard(
    title: String,
    content: @Composable () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}

@Composable
private fun SwitchSettingRow(
    title: String,
    subtitle: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(text = title, fontSize = 15.sp)
            if (!subtitle.isNullOrBlank()) {
                Text(text = subtitle, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun TimeAdjusterBox(
    label: String,
    hour: Int,
    minute: Int,
    onHourDelta: (Int) -> Unit,
    onMinuteDelta: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
        shape = RoundedCornerShape(12.dp),
        modifier = modifier
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Default.NightlightRound, contentDescription = null, modifier = Modifier.padding(end = 4.dp))
                Text(label, fontSize = 13.sp)
            }
            Spacer(Modifier.height(6.dp))
            Text(
                text = String.format(Locale.US, "%02d:%02d", hour, minute),
                fontSize = 26.sp,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                TextButton(onClick = { onHourDelta(-1) }) { Text("-1时") }
                TextButton(onClick = { onHourDelta(+1) }) { Text("+1时") }
                TextButton(onClick = { onMinuteDelta(+15) }) { Text("+15分") }
            }
        }
    }
}

@Composable
private fun CitySearchDialog(
    initialCity: String,
    onSearch: suspend (String) -> Result<List<CitySearchResult>>,
    onSelect: (CitySearchResult) -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf(initialCity) }
    var searching by remember { mutableStateOf(false) }
    var results by remember { mutableStateOf<List<CitySearchResult>>(emptyList()) }
    var errorMsg by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("搜索天气城市") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text("城市名称（支持中文）") },
                        placeholder = { Text("如：上海、杭州、成都") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(
                        enabled = !searching,
                        onClick = {
                            scope.launch {
                                searching = true
                                errorMsg = null
                                onSearch(query)
                                    .onSuccess { results = it }
                                    .onFailure { errorMsg = it.message }
                                searching = false
                            }
                        }
                    ) {
                        Text("搜索")
                    }
                }
                if (searching) {
                    CircularProgressIndicator(modifier = Modifier.align(Alignment.CenterHorizontally))
                }
                errorMsg?.let {
                    Text(it, color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                }
                LazyColumn(modifier = Modifier.height(200.dp)) {
                    items(results) { city ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable { onSelect(city) }
                                .padding(vertical = 10.dp, horizontal = 6.dp)
                        ) {
                            Text(city.displayLabel, fontSize = 14.sp)
                        }
                        HorizontalDivider()
                    }
                }
            }
        },
        confirmButton = {},
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("关闭") }
        }
    )
}
