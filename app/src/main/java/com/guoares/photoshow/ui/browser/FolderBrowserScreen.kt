package com.guoares.photoshow.ui.browser

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.PlayCircleOutline
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Sync
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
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
import coil.compose.AsyncImage
import coil.request.ImageRequest
import com.guoares.photoshow.PhotoShowApp
import com.guoares.photoshow.data.connector.MediaFileFilter
import com.guoares.photoshow.data.connector.MtPhotosParser
import com.guoares.photoshow.data.local.DataSourceEntity
import com.guoares.photoshow.data.local.MediaItemEntity
import com.guoares.photoshow.data.local.SelectedFolderEntity
import com.guoares.photoshow.domain.model.MediaType
import com.guoares.photoshow.domain.model.RemoteEntry
import com.guoares.photoshow.domain.model.SourceType
import com.guoares.photoshow.media.MediaImageRequest
import kotlinx.coroutines.launch

private data class Breadcrumb(val path: String, val label: String)

@OptIn(ExperimentalMaterial3Api::class)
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
    val scope = rememberCoroutineScope()

    val sources by dataSourceDao.observeAll().collectAsState(initial = emptyList())
    var activeSource by remember(sources, initialSourceId) {
        mutableStateOf(
            sources.firstOrNull { it.id == initialSourceId } ?: sources.firstOrNull()
        )
    }

    val currentSrc = activeSource
    val selectedFolders by (currentSrc?.let { folderDao.observeBySource(it.id) }
        ?: kotlinx.coroutines.flow.flowOf(emptyList())).collectAsState(initial = emptyList())
    val selectedKeys = remember(selectedFolders) {
        selectedFolders.map { it.folderId.ifBlank { it.folderPath } }.toSet()
    }

    var breadcrumbs by remember(currentSrc?.id) {
        val initPath = currentSrc?.let { defaultRootFor(it) } ?: "/"
        mutableStateOf(listOf(Breadcrumb(initPath, currentSrc?.name ?: "根目录")))
    }
    var entries by remember { mutableStateOf<List<RemoteEntry>>(emptyList()) }
    var loadingDir by remember { mutableStateOf(false) }
    var errorText by remember { mutableStateOf<String?>(null) }
    var syncProgressText by remember { mutableStateOf<String?>(null) }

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
                        Button(
                            onClick = {
                                scope.launch {
                                    syncProgressText = "正在扫描已选目录..."
                                    container.syncRepository.syncSource(currentSrc.id) { count ->
                                        syncProgressText = "正在扫描：已发现 $count 个媒体..."
                                    }.onSuccess { total ->
                                        syncProgressText = "同步完成，共 $total 个照片/视频"
                                    }.onFailure { err ->
                                        syncProgressText = "同步失败: ${err.message}"
                                    }
                                }
                            },
                            modifier = Modifier.padding(end = 12.dp)
                        ) {
                            Icon(Icons.Default.Sync, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(6.dp))
                            Text("同步已选目录 (${selectedFolders.size})")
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
                    FilterChip(
                        selected = src.id == currentSrc.id,
                        onClick = {
                            activeSource = src
                            breadcrumbs = listOf(Breadcrumb(defaultRootFor(src), src.name))
                        },
                        label = { Text(src.name) }
                    )
                }
            }

            // Breadcrumb bar + refresh
            Row(
                modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp),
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
