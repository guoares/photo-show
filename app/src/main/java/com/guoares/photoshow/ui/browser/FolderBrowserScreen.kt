package com.guoares.photoshow.ui.browser

import android.app.DatePickerDialog
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.PlayCircleOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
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
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.DialogProperties
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.guoares.photoshow.PhotoShowApp
import com.guoares.photoshow.data.connector.MediaFileFilter
import com.guoares.photoshow.data.connector.MediaScanFilter
import com.guoares.photoshow.data.connector.MtFilterCatalog
import com.guoares.photoshow.data.connector.MtPhotosConnector
import com.guoares.photoshow.data.connector.MtPhotosParser
import com.guoares.photoshow.data.local.DataSourceEntity
import com.guoares.photoshow.data.local.MediaItemEntity
import com.guoares.photoshow.data.local.SelectedFolderEntity
import com.guoares.photoshow.domain.model.FilterCombineMode
import com.guoares.photoshow.domain.model.MediaType
import com.guoares.photoshow.domain.model.RemoteEntry
import com.guoares.photoshow.domain.model.SlideshowSettings
import com.guoares.photoshow.domain.model.SourceType
import com.guoares.photoshow.domain.model.VideoPlaybackMode
import com.guoares.photoshow.media.MediaImageRequest
import com.guoares.photoshow.util.MediaDateFilterUtil
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.util.Locale

private data class Breadcrumb(val path: String, val label: String)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun FolderBrowserScreen(
    initialSourceId: String?,
    onBack: () -> Unit,
    onPlayItem: (itemId: String) -> Unit
) {
    val context = LocalContext.current
    val container = (context.applicationContext as PhotoShowApp).container
    val dataSourceDao = container.database.dataSourceDao()
    val folderDao = container.database.selectedFolderDao()
    val settingsRepo = container.settingsRepository
    val scope = rememberCoroutineScope()

    val sources by dataSourceDao.observeAll().collectAsState(initial = emptyList())
    val settings by settingsRepo.settingsFlow.collectAsState(initial = SlideshowSettings())
    var selectedSourceId by remember(initialSourceId) { mutableStateOf(initialSourceId) }
    val currentSrc = remember(sources, selectedSourceId) {
        sources.firstOrNull { it.id == selectedSourceId }
            ?: sources.firstOrNull { it.enabled }
            ?: sources.firstOrNull()
    }

    val selectedFolders by (currentSrc?.let { folderDao.observeBySource(it.id) }
        ?: kotlinx.coroutines.flow.flowOf(emptyList())).collectAsState(initial = emptyList())
    val selectedKeys = remember(selectedFolders) {
        selectedFolders.map { it.folderId.ifBlank { it.folderPath } }.toSet()
    }
    val selectedDims = remember(selectedFolders) {
        MtPhotosParser.partitionSelectedTargets(selectedFolders)
    }

    var breadcrumbs by remember(currentSrc?.id) {
        val initPath = currentSrc?.let { defaultRootFor(it) } ?: "/"
        mutableStateOf(listOf(Breadcrumb(initPath, currentSrc?.name ?: "根目录")))
    }
    var entries by remember { mutableStateOf<List<RemoteEntry>>(emptyList()) }
    var loadingDir by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var syncProgressText by remember { mutableStateOf<String?>(null) }
    var showFilterDialog by remember { mutableStateOf(false) }

    fun loadDirectory(src: DataSourceEntity, path: String) {
        scope.launch {
            loadingDir = true
            errorText = null
            val connector = container.connectorRegistry.getOrCreate(src)
            connector.listDirectory(path)
                .onSuccess { list ->
                    entries = list
                }
                .onFailure { err ->
                    errorText = err.message ?: "读取目录失败"
                    entries = emptyList()
                }
            loadingDir = false
        }
    }

    fun triggerSyncForCurrentSource(src: DataSourceEntity) {
        scope.launch {
            syncProgressText = "正在设为当前播放源并按筛选条件扫描..."
            dataSourceDao.setActiveOnly(src.id)
            container.syncRepository.syncSource(src.id) { count ->
                syncProgressText = "正在扫描：已匹配 $count 个媒体..."
            }.onSuccess { total ->
                syncProgressText = "同步完成，共 $total 个照片/视频将参与轮播"
            }.onFailure { err ->
                syncProgressText = "同步失败: ${err.message}"
            }
        }
    }

    LaunchedEffect(currentSrc?.id, breadcrumbs.lastOrNull()?.path) {
        val src = currentSrc ?: return@LaunchedEffect
        val targetPath = breadcrumbs.lastOrNull()?.path ?: defaultRootFor(src)
        loadDirectory(src, targetPath)
    }

    val dirEntries = remember(entries) { entries.filter { it.isDirectory } }
    val mediaEntries = remember(entries) { entries.filter { !it.isDirectory && it.mediaType != null } }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("目录浏览与照片挑选") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    if (currentSrc != null) {
                        OutlinedButton(
                            onClick = { showFilterDialog = true },
                            modifier = Modifier.padding(end = 8.dp)
                        ) {
                            Icon(Icons.Default.Tune, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("联合条件筛选")
                        }
                        Button(
                            onClick = { triggerSyncForCurrentSource(currentSrc) },
                            modifier = Modifier.padding(end = 12.dp)
                        ) {
                            Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("同步并设为播放 (${selectedFolders.size})")
                        }
                    }
                }
            )
        }
    ) { padding ->
        if (currentSrc == null) {
            Box(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center
            ) {
                Text("请先在「数据源管理」中添加 NAS 或云盘", color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            return@Scaffold
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
        ) {
            // Source selector chips
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.padding(vertical = 6.dp)
            ) {
                items(sources, key = { it.id }) { src ->
                    val label = if (src.enabled) "${src.name}（当前播放）" else src.name
                    FilterChip(
                        selected = src.id == currentSrc.id,
                        onClick = {
                            selectedSourceId = src.id
                            breadcrumbs = listOf(Breadcrumb(defaultRootFor(src), src.name))
                        },
                        label = { Text(label) }
                    )
                }
            }

            // Combined filter summary bar
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    val dateSummary = MediaDateFilterUtil.formatRangeSummary(
                        settings.filterStartDate,
                        settings.filterEndDate
                    )
                    val modeText = if (settings.filterCombineMode == FilterCombineMode.INTERSECT_DIMENSIONS) {
                        "跨维度交集 (AND)"
                    } else {
                        "多目录并集 (OR)"
                    }
                    val detailText = if (currentSrc.type == SourceType.MT_PHOTOS) {
                        buildList {
                            add("拍摄日期：$dateSummary")
                            if (selectedDims.peopleIds.isNotEmpty()) {
                                val rel = if (settings.filterPeopleMatchAll) "同框AND" else "任一OR"
                                add("人物：${selectedDims.peopleIds.size} 位($rel)")
                            }
                            if (selectedDims.locations.isNotEmpty()) {
                                add("地点：${selectedDims.locations.size} 处")
                            }
                            if (selectedDims.albumIds.isNotEmpty()) {
                                add("相册：${selectedDims.albumIds.size} 个")
                            }
                            if (selectedDims.folderTargets.isNotEmpty()) {
                                add("文件夹：${selectedDims.folderTargets.size} 个")
                            }
                            add("模式：$modeText")
                        }.joinToString("  ·  ")
                    } else {
                        "拍摄日期：$dateSummary  ·  已选目录：${selectedFolders.size} 个"
                    }
                    Text(
                        text = detailText,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.weight(1f).padding(end = 8.dp),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    TextButton(onClick = { showFilterDialog = true }) {
                        Text("设置条件")
                    }
                }
            }

            // Breadcrumb bar + refresh
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                LazyRow(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    items(breadcrumbs.size) { idx ->
                        val crumb = breadcrumbs[idx]
                        if (idx > 0) {
                            Icon(
                                Icons.Default.ChevronRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        TextButton(onClick = { breadcrumbs = breadcrumbs.take(idx + 1) }) {
                            Text(crumb.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                IconButton(onClick = {
                    val path = breadcrumbs.lastOrNull()?.path ?: defaultRootFor(currentSrc)
                    loadDirectory(currentSrc, path)
                }) {
                    Icon(Icons.Default.Refresh, contentDescription = "刷新目录")
                }
            }

            if (!syncProgressText.isNullOrBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(10.dp),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp)
                ) {
                    Text(
                        text = syncProgressText.orEmpty(),
                        fontSize = 13.sp,
                        modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp)
                    )
                }
            }

            if (loadingDir) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else if (!errorText.isNullOrBlank()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(errorText.orEmpty(), color = MaterialTheme.colorScheme.error)
                }
            } else {
                // Split view on tablet: left folders (38%), right grid thumbnails (62%)
                Row(
                    modifier = Modifier.fillMaxSize(),
                    horizontalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    // Left column: Subfolders with checkboxes
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(0.38f).fillMaxSize()
                    ) {
                        Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
                            val curCrumb = breadcrumbs.lastOrNull()
                            val curRawPath = curCrumb?.path.orEmpty()
                            val curKey = curRawPath.ifBlank { "/" }
                            val curChecked = curKey in selectedKeys
                            val hideCurCheckbox = isMtPhotosPureContainer(currentSrc.type, curRawPath, dirEntries)
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    text = "目录勾选（加入轮播）",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 14.sp,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                if (hideCurCheckbox) {
                                    Text(
                                        text = "点击分类进入子项",
                                        fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                } else {
                                    FilterChip(
                                        selected = curChecked,
                                        onClick = {
                                            scope.launch {
                                                val recId = MediaFileFilter.stableId(currentSrc.id, "folder::$curKey")
                                                if (!curChecked) {
                                                    folderDao.upsert(
                                                        SelectedFolderEntity(
                                                            id = recId,
                                                            sourceId = currentSrc.id,
                                                            folderPath = curKey,
                                                            folderId = curKey,
                                                            displayName = curCrumb?.label ?: currentSrc.name,
                                                            includeSubfolders = true
                                                        )
                                                    )
                                                } else {
                                                    folderDao.deleteById(recId)
                                                }
                                            }
                                        },
                                        label = { Text(if (curChecked) "已选当前目录" else "勾选当前目录", fontSize = 11.sp) }
                                    )
                                }
                            }
                            Spacer(Modifier.height(6.dp))
                            HorizontalDivider()
                            if (dirEntries.isEmpty()) {
                                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text("无子文件夹", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                                }
                            } else {
                                LazyColumn(modifier = Modifier.fillMaxSize()) {
                                    items(dirEntries, key = { it.id }) { dir ->
                                        val dirKey = dir.id.ifBlank { dir.path }
                                        val checked = dirKey in selectedKeys
                                        val isPureContainer = isMtPhotosContainerRow(currentSrc.type, dirKey)
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .clickable {
                                                    breadcrumbs = breadcrumbs + Breadcrumb(dir.path, dir.name)
                                                }
                                                .padding(vertical = 8.dp, horizontal = 4.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Icon(
                                                Icons.Default.Folder,
                                                contentDescription = null,
                                                tint = Color(0xFFE8B86D),
                                                modifier = Modifier.size(22.dp)
                                            )
                                            Spacer(Modifier.width(10.dp))
                                            Text(
                                                text = dir.name,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.weight(1f),
                                                fontSize = 14.sp
                                            )
                                            if (isPureContainer) {
                                                Icon(
                                                    imageVector = Icons.Default.ChevronRight,
                                                    contentDescription = "进入",
                                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    modifier = Modifier.padding(end = 8.dp)
                                                )
                                            } else {
                                                Checkbox(
                                                    checked = checked,
                                                    onCheckedChange = { wantChecked ->
                                                        scope.launch {
                                                            val recId = MediaFileFilter.stableId(currentSrc.id, "folder::$dirKey")
                                                            if (wantChecked) {
                                                                folderDao.upsert(
                                                                    SelectedFolderEntity(
                                                                        id = recId,
                                                                        sourceId = currentSrc.id,
                                                                        folderPath = dir.path,
                                                                        folderId = dir.id,
                                                                        displayName = dir.name,
                                                                        includeSubfolders = true
                                                                    )
                                                                )
                                                            } else {
                                                                folderDao.deleteById(recId)
                                                            }
                                                        }
                                                    }
                                                )
                                            }
                                        }
                                        HorizontalDivider(color = Color.White.copy(alpha = 0.05f))
                                    }
                                }
                            }
                        }
                    }

                    // Right column: Media grid preview
                    Surface(
                        color = MaterialTheme.colorScheme.surface,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.weight(0.62f).fillMaxSize()
                    ) {
                        Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
                            Text(
                                text = "当前目录媒体预览 (${mediaEntries.size}) · 点击立即播放",
                                fontWeight = FontWeight.SemiBold,
                                fontSize = 14.sp,
                                color = MaterialTheme.colorScheme.secondary
                            )
                            Spacer(Modifier.height(8.dp))
                            if (mediaEntries.isEmpty()) {
                                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                                    Text("当前目录无照片或视频", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                                }
                            } else {
                                val folderPath = breadcrumbs.lastOrNull()?.path ?: "/"
                                LazyVerticalGrid(
                                    columns = GridCells.Adaptive(minSize = 136.dp),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp),
                                    contentPadding = PaddingValues(bottom = 16.dp)
                                ) {
                                    items(mediaEntries, key = { it.id }) { entry ->
                                        val mType = entry.mediaType ?: MediaType.PHOTO
                                        val previewItem = remember(entry.id) {
                                            MediaItemEntity(
                                                id = MediaFileFilter.stableId(currentSrc.id, entry.id),
                                                sourceId = currentSrc.id,
                                                remoteId = entry.id,
                                                remotePath = entry.path,
                                                folderPath = folderPath,
                                                name = entry.name,
                                                mediaType = mType,
                                                mimeType = MediaFileFilter.guessMimeType(entry.name, mType),
                                                sizeBytes = entry.size,
                                                modifiedAt = entry.modifiedAt,
                                                thumbnailUrl = entry.thumbnailUrl,
                                                extraMeta = entry.extraId.orEmpty()
                                            )
                                        }
                                        MediaPreviewTile(
                                            item = previewItem,
                                            imageLoader = container.imageLoader,
                                            onClick = {
                                                scope.launch {
                                                    // Ensure item exists in Room so Slideshow can play it right away
                                                    container.database.mediaItemDao().upsertAll(listOf(previewItem))
                                                    onPlayItem(previewItem.id)
                                                }
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showFilterDialog && currentSrc != null) {
        if (currentSrc.type == SourceType.MT_PHOTOS) {
            val mtConnector = remember(currentSrc.id) {
                container.connectorRegistry.getOrCreate(currentSrc) as? MtPhotosConnector
            }
            MtPhotosCombinedFilterDialog(
                source = currentSrc,
                connector = mtConnector,
                selectedFolders = selectedFolders,
                selectedKeys = selectedKeys,
                settings = settings,
                onUpdateSettings = { transform ->
                    scope.launch { settingsRepo.update(transform) }
                },
                onToggleEntry = { key, displayName, wantChecked ->
                    scope.launch {
                        val recId = MediaFileFilter.stableId(currentSrc.id, "folder::$key")
                        if (wantChecked) {
                            folderDao.upsert(
                                SelectedFolderEntity(
                                    id = recId,
                                    sourceId = currentSrc.id,
                                    folderPath = key,
                                    folderId = key,
                                    displayName = displayName,
                                    includeSubfolders = true
                                )
                            )
                        } else {
                            folderDao.deleteById(recId)
                        }
                    }
                },
                onSaveAndSync = {
                    showFilterDialog = false
                    triggerSyncForCurrentSource(currentSrc)
                },
                onDismiss = { showFilterDialog = false }
            )
        } else {
            DateRangeFilterDialog(
                sourceName = currentSrc.name,
                settings = settings,
                onUpdateSettings = { transform ->
                    scope.launch { settingsRepo.update(transform) }
                },
                onSaveAndSync = {
                    showFilterDialog = false
                    triggerSyncForCurrentSource(currentSrc)
                },
                onDismiss = { showFilterDialog = false }
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DateRangeEditorSection(
    settings: SlideshowSettings,
    onUpdateSettings: ((SlideshowSettings) -> SlideshowSettings) -> Unit
) {
    val context = LocalContext.current
    val today = remember { LocalDate.now() }

    fun openPicker(initialIso: String, onPicked: (String) -> Unit) {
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

    Text("1. 拍摄日期范围（空表示不限）", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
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
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        quickPresets.forEach { (iso, label) ->
            FilterChip(
                selected = settings.filterStartDate == iso,
                onClick = {
                    onUpdateSettings {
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
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        OutlinedButton(
            onClick = {
                openPicker(settings.filterStartDate) { picked ->
                    onUpdateSettings { it.copy(filterStartDate = picked) }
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
                openPicker(settings.filterEndDate.ifBlank { settings.filterStartDate }) { picked ->
                    onUpdateSettings { it.copy(filterEndDate = picked) }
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
                    onUpdateSettings { it.copy(filterStartDate = "", filterEndDate = "") }
                }
            ) {
                Text("清空日期")
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun MtPhotosCombinedFilterDialog(
    source: DataSourceEntity,
    connector: MtPhotosConnector?,
    selectedFolders: List<SelectedFolderEntity>,
    selectedKeys: Set<String>,
    settings: SlideshowSettings,
    onUpdateSettings: ((SlideshowSettings) -> SlideshowSettings) -> Unit,
    onToggleEntry: (key: String, displayName: String, wantChecked: Boolean) -> Unit,
    onSaveAndSync: () -> Unit,
    onDismiss: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var catalog by remember { mutableStateOf(MtFilterCatalog()) }
    var loadingCatalog by remember { mutableStateOf(true) }
    var catalogError by remember { mutableStateOf<String?>(null) }
    var searchKeyword by remember { mutableStateOf("") }
    var previewCountText by remember { mutableStateOf<String?>(null) }
    var previewing by remember { mutableStateOf(false) }

    LaunchedEffect(source.id) {
        if (connector == null) {
            loadingCatalog = false
            return@LaunchedEffect
        }
        loadingCatalog = true
        catalogError = null
        connector.loadFilterCatalog()
            .onSuccess { catalog = it }
            .onFailure { catalogError = it.message ?: "读取人物/地点/相册列表失败" }
        loadingCatalog = false
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
        modifier = Modifier.widthIn(min = 460.dp, max = 760.dp).padding(16.dp),
        title = { Text("MT Photos 联合条件筛选（${source.name}）") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                DateRangeEditorSection(
                    settings = settings,
                    onUpdateSettings = onUpdateSettings
                )

                HorizontalDivider()

                Text("2. 多维度组合逻辑", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterCombineMode.entries.forEach { mode ->
                        FilterChip(
                            selected = settings.filterCombineMode == mode,
                            onClick = { onUpdateSettings { it.copy(filterCombineMode = mode) } },
                            label = { Text(mode.label) }
                        )
                    }
                }
                Text(
                    text = settings.filterCombineMode.description,
                    fontSize = 12.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                HorizontalDivider()

                if (loadingCatalog) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text("正在加载人物、地点与相册列表...", fontSize = 13.sp)
                    }
                } else {
                    if (!catalogError.isNullOrBlank()) {
                        Text(
                            text = catalogError.orEmpty(),
                            color = MaterialTheme.colorScheme.error,
                            fontSize = 12.sp
                        )
                    }

                    OutlinedTextField(
                        value = searchKeyword,
                        onValueChange = { searchKeyword = it },
                        label = { Text("快速过滤人物 / 地点 / 相册名称") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    val kw = searchKeyword.trim()

                    // 3. People
                    val peopleFiltered = remember(catalog.people, kw) {
                        if (kw.isEmpty()) catalog.people
                        else catalog.people.filter { it.name.contains(kw, ignoreCase = true) }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text("3. 人物筛选（仅已命名 ${catalog.people.size}）", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Text(
                                text = if (settings.filterPeopleMatchAll) "同时同框 (AND)" else "包含任一 (OR)",
                                fontSize = 12.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(Modifier.width(6.dp))
                            Switch(
                                checked = settings.filterPeopleMatchAll,
                                onCheckedChange = { v -> onUpdateSettings { it.copy(filterPeopleMatchAll = v) } }
                            )
                        }
                    }
                    if (peopleFiltered.isEmpty()) {
                        Text(
                            text = if (catalog.people.isEmpty()) {
                                "暂无已命名人物（在 MT Photos 中为人物命名后即可在此筛选）"
                            } else {
                                "未找到匹配的已命名人物"
                            },
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            peopleFiltered.forEach { person ->
                                val key = "${MtPhotosParser.PREFIX_PERSON}${person.id}"
                                val selected = key in selectedKeys
                                FilterChip(
                                    selected = selected,
                                    onClick = {
                                        onToggleEntry(key, "${person.name} (${person.fileNum})", !selected)
                                    },
                                    label = { Text("${person.name} (${person.fileNum})") }
                                )
                            }
                        }
                    }

                    HorizontalDivider()

                    // 4. Locations
                    val locsFiltered = remember(catalog.locations, kw) {
                        if (kw.isEmpty()) catalog.locations
                        else catalog.locations.filter { it.name.contains(kw, ignoreCase = true) }
                    }
                    Text("4. 地点筛选 (${catalog.locations.size})", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    if (locsFiltered.isEmpty()) {
                        Text("暂无可选地点", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            locsFiltered.forEach { addr ->
                                val key = if (addr.groupType.equals("country", ignoreCase = true) && addr.countryCode.isNotBlank()) {
                                    "${MtPhotosParser.PREFIX_LOC_COUNTRY}${addr.countryCode}:${addr.name}"
                                } else {
                                    "${MtPhotosParser.PREFIX_LOC_CITY}${addr.name}"
                                }
                                val selected = key in selectedKeys
                                FilterChip(
                                    selected = selected,
                                    onClick = {
                                        onToggleEntry(key, "${addr.name} (${addr.count})", !selected)
                                    },
                                    label = { Text("${addr.name} (${addr.count})") }
                                )
                            }
                        }
                    }

                    HorizontalDivider()

                    // 5. Albums
                    val albumsFiltered = remember(catalog.albums, kw) {
                        if (kw.isEmpty()) catalog.albums
                        else catalog.albums.filter { it.name.contains(kw, ignoreCase = true) }
                    }
                    Text("5. 相册筛选 (${catalog.albums.size})", fontWeight = FontWeight.SemiBold, fontSize = 14.sp)
                    if (albumsFiltered.isEmpty()) {
                        Text("暂无可选相册", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    } else {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            albumsFiltered.forEach { album ->
                                val key = "${MtPhotosParser.PREFIX_ALBUM}${album.id}"
                                val selected = key in selectedKeys
                                FilterChip(
                                    selected = selected,
                                    onClick = {
                                        onToggleEntry(key, "${album.name} (${album.count})", !selected)
                                    },
                                    label = { Text("${album.name} (${album.count})") }
                                )
                            }
                        }
                    }
                }

                if (!previewCountText.isNullOrBlank()) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.6f),
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = previewCountText.orEmpty(),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                        )
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    enabled = !previewing && connector != null,
                    onClick = {
                        if (connector == null) return@OutlinedButton
                        scope.launch {
                            previewing = true
                            previewCountText = "正在统计联合条件命中数..."
                            val (startMs, endMs) = MediaDateFilterUtil.normalizeRangeMs(
                                settings.filterStartDate,
                                settings.filterEndDate
                            )
                            val filter = MediaScanFilter(
                                startDateMs = startMs,
                                endDateMs = endMs,
                                combineMode = settings.filterCombineMode,
                                peopleMatchAll = settings.filterPeopleMatchAll,
                                photosOnly = settings.videoPlaybackMode == VideoPlaybackMode.SKIP_VIDEOS
                            )
                            connector.previewCombinedMatchCount(selectedFolders, filter)
                                .onSuccess { count ->
                                    previewCountText = "当前联合条件预计命中：$count 个照片/视频"
                                }
                                .onFailure { err ->
                                    previewCountText = "预览失败：${err.message}"
                                }
                            previewing = false
                        }
                    }
                ) {
                    Text(if (previewing) "计算中..." else "预览命中数")
                }
                Button(onClick = onSaveAndSync) {
                    Text("保存并立即同步")
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭")
            }
        }
    )
}

@Composable
private fun DateRangeFilterDialog(
    sourceName: String,
    settings: SlideshowSettings,
    onUpdateSettings: ((SlideshowSettings) -> SlideshowSettings) -> Unit,
    onSaveAndSync: () -> Unit,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("轮播筛选条件（$sourceName）") },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                DateRangeEditorSection(
                    settings = settings,
                    onUpdateSettings = onUpdateSettings
                )
                HorizontalDivider()
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text("跳过视频（仅播照片）", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        Text("节省公网流媒体流量", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                    Switch(
                        checked = settings.videoPlaybackMode == VideoPlaybackMode.SKIP_VIDEOS,
                        onCheckedChange = { skip ->
                            onUpdateSettings {
                                it.copy(
                                    videoPlaybackMode = if (skip) VideoPlaybackMode.SKIP_VIDEOS
                                    else VideoPlaybackMode.TRANSCODE_FIRST
                                )
                            }
                        }
                    )
                }
            }
        },
        confirmButton = {
            Button(onClick = onSaveAndSync) {
                Text("保存并同步")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("关闭")
            }
        }
    )
}

@Composable
private fun MediaPreviewTile(
    item: MediaItemEntity,
    imageLoader: coil.ImageLoader,
    onClick: () -> Unit
) {
    val context = LocalContext.current
    val req = remember(item.id) {
        ImageRequest.Builder(context)
            .data(MediaImageRequest(item, preferThumbnail = true))
            .size(320, 320)
            .build()
    }
    Box(
        modifier = Modifier
            .aspectRatio(1f)
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF1A1E29))
            .clickable(onClick = onClick)
    ) {
        AsyncImage(
            model = req,
            imageLoader = imageLoader,
            contentDescription = item.name,
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxSize()
        )
        if (item.mediaType == MediaType.VIDEO) {
            Icon(
                imageVector = Icons.Default.PlayCircleOutline,
                contentDescription = "视频",
                tint = Color.White.copy(alpha = 0.9f),
                modifier = Modifier.size(38.dp).align(Alignment.Center)
            )
        }
        Box(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color.Black.copy(alpha = 0.55f))
                .padding(horizontal = 6.dp, vertical = 4.dp)
        ) {
            Text(
                text = item.name,
                color = Color.White,
                fontSize = 11.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

private fun defaultRootFor(source: DataSourceEntity): String {
    return when (source.type) {
        SourceType.CLOUD_189 -> source.rootPath.ifBlank { "-11" }
        SourceType.ALIYUN_DRIVE -> source.rootPath.ifBlank { "root" }
        SourceType.PAN_115 -> source.rootPath.ifBlank { "0" }
        SourceType.IMMICH, SourceType.MT_PHOTOS -> ""
        SourceType.SYNOLOGY_PHOTOS -> "0"
        SourceType.LOCAL -> source.hostOrUrl.ifBlank { source.rootPath }.ifBlank { "/storage/emulated/0/DCIM" }
        else -> source.rootPath.ifBlank { "/" }
    }
}

private fun isMtPhotosPureContainer(
    sourceType: SourceType,
    path: String,
    dirEntries: List<RemoteEntry>
): Boolean {
    if (sourceType != SourceType.MT_PHOTOS) return false
    val clean = path.trim().trim('/')
    if (clean in MtPhotosParser.PURE_CONTAINER_PATHS) return true
    return clean.isEmpty() && dirEntries.any {
        it.id == MtPhotosParser.ROOT_ALBUMS || it.id == MtPhotosParser.ROOT_FOLDERS
    }
}

private fun isMtPhotosContainerRow(sourceType: SourceType, entryId: String): Boolean {
    if (sourceType != SourceType.MT_PHOTOS) return false
    return entryId.trim().trim('/') in MtPhotosParser.PURE_CONTAINER_PATHS
}
