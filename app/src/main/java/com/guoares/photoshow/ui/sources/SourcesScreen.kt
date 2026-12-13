package com.guoares.photoshow.ui.sources

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.ErrorOutline
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Lock
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Storage
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.guoares.photoshow.PhotoShowApp
import com.guoares.photoshow.data.connector.MtPhotosAuthMode
import com.guoares.photoshow.data.connector.MtPhotosConfig
import com.guoares.photoshow.data.connector.MtPhotosParser
import com.guoares.photoshow.data.local.DataSourceEntity
import com.guoares.photoshow.domain.model.SourceCredentials
import com.guoares.photoshow.domain.model.SourceType
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SourcesScreen(
    onBack: () -> Unit,
    onOpenBrowser: (sourceId: String) -> Unit
) {
    val context = LocalContext.current
    val container = (context.applicationContext as PhotoShowApp).container
    val dataSourceDao = container.database.dataSourceDao()
    val credentialStore = container.credentialStore
    val syncRepo = container.syncRepository
    val scope = rememberCoroutineScope()

    val sources by dataSourceDao.observeAll().collectAsState(initial = emptyList())
    val activeSourceId = remember(sources) { sources.firstOrNull { it.enabled }?.id }
    LaunchedEffect(sources) {
        if (sources.count { it.enabled } > 1 && activeSourceId != null) {
            dataSourceDao.setActiveOnly(activeSourceId)
        }
    }
    var editingSource by remember { mutableStateOf<DataSourceEntity?>(null) }
    var showEditor by remember { mutableStateOf(false) }
    var syncingId by remember { mutableStateOf<String?>(null) }
    var statusBanner by remember { mutableStateOf<String?>(null) }

    val storagePermissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        arrayOf(Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO)
    } else {
        arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
    }
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { granted ->
        val ok = granted.values.any { it }
        statusBanner = if (ok) "已获得本地媒体读取权限，可同步本地目录" else "未授予本地存储权限，本地目录可能无法读取"
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("数据源管理（NAS & 云盘）") },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回")
                    }
                },
                actions = {
                    Button(
                        onClick = {
                            editingSource = null
                            showEditor = true
                        },
                        modifier = Modifier.padding(end = 12.dp)
                    ) {
                        Icon(Icons.Default.Add, contentDescription = null)
                        Spacer(Modifier.width(6.dp))
                        Text("添加数据源")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 20.dp, vertical = 12.dp)
        ) {
            Surface(
                color = Color(0xFF172820),
                shape = RoundedCornerShape(10.dp),
                modifier = Modifier.fillMaxWidth().padding(bottom = 10.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 14.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Lock,
                        contentDescription = null,
                        tint = Color(0xFF6DD58C),
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "全局强制只读保护已启用：本应用在网络与文件层严禁对 NAS、云盘或本地源执行任何修改、移动或删除操作",
                        fontSize = 12.sp,
                        color = Color(0xFFA8E6BF)
                    )
                }
            }
            if (!statusBanner.isNullOrBlank()) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.fillMaxWidth().padding(bottom = 12.dp)
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(statusBanner.orEmpty(), modifier = Modifier.weight(1f), fontSize = 14.sp)
                        TextButton(onClick = { statusBanner = null }) { Text("关闭") }
                    }
                }
            }

            if (sources.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        Icon(Icons.Default.Storage, contentDescription = null, modifier = Modifier.size(56.dp), tint = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.height(12.dp))
                        Text("尚未配置任何 NAS 或云盘数据源", fontSize = 18.sp, fontWeight = FontWeight.Medium)
                        Spacer(Modifier.height(8.dp))
                        Text(
                            "支持 SMB、WebDAV/Alist、中国移动云盘 (139)、天翼云盘 (189)、阿里云盘、百度/115、MT Photos、Immich、群晖 Photos 与本地相册",
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 14.sp
                        )
                        Spacer(Modifier.height(20.dp))
                        Button(onClick = {
                            editingSource = null
                            showEditor = true
                        }) {
                            Icon(Icons.Default.Add, contentDescription = null)
                            Spacer(Modifier.width(6.dp))
                            Text("立即添加第一个数据源")
                        }
                    }
                }
            } else {
                LazyVerticalGrid(
                    columns = GridCells.Adaptive(minSize = 360.dp),
                    contentPadding = PaddingValues(bottom = 24.dp),
                    horizontalArrangement = Arrangement.spacedBy(16.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    items(sources, key = { it.id }) { source ->
                        SourceCard(
                            source = source,
                            isActive = source.id == activeSourceId,
                            isSyncing = syncingId == source.id,
                            onSelectActive = {
                                scope.launch {
                                    dataSourceDao.setActiveOnly(source.id)
                                    statusBanner = "已将「${source.name}」设为当前轮播数据源"
                                }
                            },
                            onBrowse = {
                                if (source.type == SourceType.LOCAL) {
                                    val missing = storagePermissions.any {
                                        ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
                                    }
                                    if (missing) permissionLauncher.launch(storagePermissions)
                                }
                                onOpenBrowser(source.id)
                            },
                            onSync = {
                                if (source.type == SourceType.LOCAL) {
                                    val missing = storagePermissions.any {
                                        ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
                                    }
                                    if (missing) permissionLauncher.launch(storagePermissions)
                                }
                                scope.launch {
                                    syncingId = source.id
                                    dataSourceDao.setActiveOnly(source.id)
                                    syncRepo.syncSource(source.id)
                                        .onSuccess { count ->
                                            statusBanner = "「${source.name}」已设为当前播放源并同步成功，共索引 $count 个照片/视频"
                                        }
                                        .onFailure { err ->
                                            statusBanner = "「${source.name}」同步失败: ${err.message}"
                                        }
                                    syncingId = null
                                }
                            },
                            onEdit = {
                                editingSource = source
                                showEditor = true
                            },
                            onDelete = {
                                scope.launch {
                                    val wasActive = source.id == activeSourceId
                                    container.database.mediaItemDao().deleteBySource(source.id)
                                    container.database.selectedFolderDao().deleteBySource(source.id)
                                    dataSourceDao.deleteById(source.id)
                                    credentialStore.delete(source.id)
                                    container.connectorRegistry.invalidate(source.id)
                                    if (wasActive) {
                                        val remaining = dataSourceDao.getAll().firstOrNull()
                                        if (remaining != null) {
                                            dataSourceDao.setActiveOnly(remaining.id)
                                        }
                                    }
                                }
                            }
                        )
                    }
                }
            }
        }
    }

    if (showEditor) {
        val initialCreds = remember(editingSource?.id) {
            editingSource?.let { credentialStore.get(it.id) } ?: SourceCredentials()
        }
        SourceEditorDialog(
            existing = editingSource,
            initialCredentials = initialCreds,
            onDismiss = { showEditor = false },
            onSave = { entity, creds ->
                scope.launch {
                    if (entity.type == SourceType.LOCAL) {
                        val missing = storagePermissions.any {
                            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
                        }
                        if (missing) permissionLauncher.launch(storagePermissions)
                    }
                    credentialStore.save(entity.id, creds)
                    dataSourceDao.upsert(entity)
                    val setActive = editingSource == null || entity.enabled || sources.none { it.enabled }
                    if (setActive) {
                        dataSourceDao.setActiveOnly(entity.id)
                    }
                    container.connectorRegistry.invalidate(entity.id)
                    showEditor = false
                    statusBanner = if (setActive) {
                        "已保存「${entity.name}」并设为当前播放源，可点击「挑目录」或「同步」"
                    } else {
                        "已保存「${entity.name}」配置"
                    }
                }
            }
        )
    }
}

@Composable
private fun SourceCard(
    source: DataSourceEntity,
    isActive: Boolean,
    isSyncing: Boolean,
    onSelectActive: () -> Unit,
    onBrowse: () -> Unit,
    onSync: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        shape = RoundedCornerShape(16.dp)
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = source.name,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(4.dp))
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceVariant,
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = source.type.displayName,
                            color = MaterialTheme.colorScheme.primary,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                        )
                    }
                }
                FilterChip(
                    selected = isActive,
                    onClick = onSelectActive,
                    leadingIcon = if (isActive) {
                        { Icon(Icons.Default.CheckCircle, contentDescription = null, modifier = Modifier.size(16.dp)) }
                    } else null,
                    label = {
                        Text(if (isActive) "当前播放源" else "设为播放源", fontSize = 12.sp)
                    }
                )
            }

            Spacer(Modifier.height(10.dp))
            if (source.hostOrUrl.isNotBlank()) {
                Text(
                    text = source.hostOrUrl + if (source.shareName.isNotBlank()) " / ${source.shareName}" else "",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    fontSize = 13.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            val syncText = if (source.lastSyncedAt > 0L) {
                val timeStr = Instant.ofEpochMilli(source.lastSyncedAt)
                    .atZone(ZoneId.systemDefault())
                    .format(DateTimeFormatter.ofPattern("MM-dd HH:mm"))
                "已索引 ${source.mediaCount} 项 · 上次同步 $timeStr"
            } else {
                "尚未同步媒体索引"
            }
            Text(text = syncText, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 12.sp)

            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Button(onClick = onBrowse, modifier = Modifier.weight(1f)) {
                    Icon(Icons.Default.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("挑目录", fontSize = 13.sp)
                }
                OutlinedButton(onClick = onSync, enabled = !isSyncing, modifier = Modifier.weight(1f)) {
                    if (isSyncing) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(Modifier.width(4.dp))
                    Text(if (isSyncing) "同步中" else "同步", fontSize = 13.sp)
                }
                IconButton(onClick = onEdit) {
                    Icon(Icons.Default.Edit, contentDescription = "编辑")
                }
                IconButton(onClick = onDelete) {
                    Icon(Icons.Default.Delete, contentDescription = "删除", tint = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SourceEditorDialog(
    existing: DataSourceEntity?,
    initialCredentials: SourceCredentials,
    onDismiss: () -> Unit,
    onSave: (DataSourceEntity, SourceCredentials) -> Unit
) {
    val context = LocalContext.current
    val container = (context.applicationContext as PhotoShowApp).container
    val scope = rememberCoroutineScope()

    var selectedType by remember { mutableStateOf(existing?.type ?: SourceType.SMB) }
    var name by remember { mutableStateOf(existing?.name ?: "家庭 NAS") }
    var hostOrUrl by remember { mutableStateOf(existing?.hostOrUrl ?: "") }
    var portText by remember { mutableStateOf(existing?.port?.toString() ?: (existing?.type?.defaultPort?.toString().orEmpty())) }
    var shareName by remember { mutableStateOf(existing?.shareName ?: "") }
    var rootPath by remember { mutableStateOf(existing?.rootPath ?: "/") }
    var allowSelfSigned by remember { mutableStateOf(existing?.allowSelfSignedSsl ?: false) }

    var username by remember { mutableStateOf(initialCredentials.username) }
    var password by remember { mutableStateOf(initialCredentials.password) }
    var token by remember { mutableStateOf(initialCredentials.token) }
    var refreshToken by remember { mutableStateOf(initialCredentials.refreshToken) }
    var clientId by remember { mutableStateOf(initialCredentials.clientId) }
    var clientSecret by remember { mutableStateOf(initialCredentials.clientSecret) }
    var cookie by remember { mutableStateOf(initialCredentials.cookie) }

    val initialMtConfig = remember(existing?.id, initialCredentials.extraJson) {
        if (existing?.type == SourceType.MT_PHOTOS) {
            MtPhotosParser.parseConfig(initialCredentials)
        } else {
            MtPhotosConfig()
        }
    }
    var mtAuthMode by remember(existing?.id) { mutableStateOf(initialMtConfig.authMode) }
    var mtApiKey by remember(existing?.id) {
        mutableStateOf(
            if (existing?.type == SourceType.MT_PHOTOS && initialMtConfig.authMode == MtPhotosAuthMode.API_KEY) {
                initialCredentials.token
            } else ""
        )
    }
    var mtJwtToken by remember(existing?.id) {
        mutableStateOf(
            if (existing?.type == SourceType.MT_PHOTOS && initialMtConfig.authMode == MtPhotosAuthMode.PASSWORD) {
                initialCredentials.token
            } else ""
        )
    }
    var mtJwtRefresh by remember(existing?.id) {
        mutableStateOf(
            if (existing?.type == SourceType.MT_PHOTOS && initialMtConfig.authMode == MtPhotosAuthMode.PASSWORD) {
                initialCredentials.refreshToken
            } else ""
        )
    }
    var mtOtp by remember(existing?.id) {
        mutableStateOf(
            if (existing?.type == SourceType.MT_PHOTOS) initialCredentials.clientId else ""
        )
    }
    var mtShareInput by remember(existing?.id) {
        mutableStateOf(
            if (existing?.type == SourceType.MT_PHOTOS) initialCredentials.clientSecret else ""
        )
    }
    var mtSharePwd by remember(existing?.id) {
        mutableStateOf(
            if (existing?.type == SourceType.MT_PHOTOS && initialMtConfig.authMode == MtPhotosAuthMode.SHARE_LINK) {
                initialCredentials.password
            } else ""
        )
    }

    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<Result<String>?>(null) }

    fun buildCandidate(): Pair<DataSourceEntity, SourceCredentials> {
        val id = existing?.id ?: UUID.randomUUID().toString()
        val effectiveHost = if (selectedType == SourceType.MT_PHOTOS &&
            mtAuthMode == MtPhotosAuthMode.SHARE_LINK &&
            hostOrUrl.trim().isBlank()
        ) {
            MtPhotosParser.parseShareInput(mtShareInput)?.baseUrl.orEmpty()
        } else {
            hostOrUrl.trim()
        }
        val effectiveRoot = if (selectedType == SourceType.MT_PHOTOS) {
            ""
        } else {
            rootPath.trim().ifBlank { "/" }
        }
        val entity = DataSourceEntity(
            id = id,
            name = name.trim().ifBlank { selectedType.displayName },
            type = selectedType,
            hostOrUrl = effectiveHost,
            port = portText.trim().toIntOrNull(),
            shareName = shareName.trim(),
            rootPath = effectiveRoot,
            allowSelfSignedSsl = allowSelfSigned,
            enabled = existing?.enabled ?: true,
            lastSyncedAt = existing?.lastSyncedAt ?: 0L,
            mediaCount = existing?.mediaCount ?: 0
        )
        val creds = if (selectedType == SourceType.MT_PHOTOS) {
            val extraJson = MtPhotosParser.encodeConfig(MtPhotosConfig(mtAuthMode))
            when (mtAuthMode) {
                MtPhotosAuthMode.API_KEY -> SourceCredentials(
                    token = mtApiKey.trim(),
                    extraJson = extraJson
                )
                MtPhotosAuthMode.PASSWORD -> SourceCredentials(
                    username = username.trim(),
                    password = password,
                    token = mtJwtToken.trim(),
                    refreshToken = mtJwtRefresh.trim(),
                    clientId = mtOtp.trim(),
                    extraJson = extraJson
                )
                MtPhotosAuthMode.SHARE_LINK -> SourceCredentials(
                    password = mtSharePwd,
                    clientSecret = mtShareInput.trim(),
                    extraJson = extraJson
                )
            }
        } else {
            SourceCredentials(
                username = username.trim(),
                password = password,
                token = token.trim(),
                refreshToken = refreshToken.trim(),
                clientId = clientId.trim(),
                clientSecret = clientSecret.trim(),
                cookie = cookie.trim()
            )
        }
        return entity to creds
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) "添加照片与视频数据源" else "编辑数据源") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text("选择接入协议 / 网盘类型", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    SourceType.entries.forEach { t ->
                        FilterChip(
                            selected = selectedType == t,
                            onClick = {
                                selectedType = t
                                testResult = null
                                if (existing == null) {
                                    name = when (t) {
                                        SourceType.SMB -> "家庭 NAS (SMB)"
                                        SourceType.WEBDAV -> "家庭 NAS (WebDAV)"
                                        SourceType.ALIST_WEBDAV -> "Alist 全网盘聚合"
                                        SourceType.CHINA_MOBILE_139 -> "中国移动云盘"
                                        SourceType.CLOUD_189 -> "天翼云盘"
                                        SourceType.ALIYUN_DRIVE -> "阿里云盘"
                                        SourceType.BAIDU_NETDISK -> "百度网盘"
                                        SourceType.PAN_115 -> "115 网盘"
                                        SourceType.IMMICH -> "Immich 相册"
                                        SourceType.SYNOLOGY_PHOTOS -> "群晖 Photos"
                                        SourceType.MT_PHOTOS -> "MT Photos 相册"
                                        SourceType.LOCAL -> "平板本地相册"
                                    }
                                    portText = t.defaultPort?.toString().orEmpty()
                                    rootPath = when (t) {
                                        SourceType.CLOUD_189 -> "-11"
                                        SourceType.ALIYUN_DRIVE -> "root"
                                        SourceType.PAN_115 -> "0"
                                        SourceType.MT_PHOTOS -> ""
                                        SourceType.LOCAL -> "/storage/emulated/0/DCIM"
                                        else -> "/"
                                    }
                                    if (t == SourceType.LOCAL) {
                                        hostOrUrl = "/storage/emulated/0/DCIM"
                                    } else if (hostOrUrl.startsWith("/storage")) {
                                        hostOrUrl = ""
                                    }
                                }
                            },
                            label = { Text(t.displayName, fontSize = 12.sp) }
                        )
                    }
                }

                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = RoundedCornerShape(10.dp)
                ) {
                    Text(
                        text = selectedType.helpHint,
                        fontSize = 12.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(10.dp)
                    )
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("显示名称") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                when (selectedType) {
                    SourceType.SMB -> {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = hostOrUrl,
                                onValueChange = { hostOrUrl = it },
                                label = { Text("NAS IP / 主机名") },
                                placeholder = { Text("192.168.1.10") },
                                singleLine = true,
                                modifier = Modifier.weight(2f)
                            )
                            OutlinedTextField(
                                value = portText,
                                onValueChange = { portText = it },
                                label = { Text("端口") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        OutlinedTextField(
                            value = shareName,
                            onValueChange = { shareName = it },
                            label = { Text("SMB 共享文件夹名 (Share Name)") },
                            placeholder = { Text("photos 或 home") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = rootPath,
                            onValueChange = { rootPath = it },
                            label = { Text("起始子路径") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = username,
                                onValueChange = { username = it },
                                label = { Text("用户名") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = password,
                                onValueChange = { password = it },
                                label = { Text("密码") },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    SourceType.WEBDAV, SourceType.ALIST_WEBDAV -> {
                        OutlinedTextField(
                            value = hostOrUrl,
                            onValueChange = { hostOrUrl = it },
                            label = { Text("WebDAV 地址 URL") },
                            placeholder = {
                                Text(
                                    if (selectedType == SourceType.ALIST_WEBDAV) {
                                        "http://192.168.1.10:5244/dav"
                                    } else {
                                        "http://192.168.1.10:5005"
                                    }
                                )
                            },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = rootPath,
                            onValueChange = { rootPath = it },
                            label = { Text("起始路径") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = username,
                                onValueChange = { username = it },
                                label = { Text("用户名") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = password,
                                onValueChange = { password = it },
                                label = { Text("密码") },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        SelfSignedSwitchRow(allowSelfSigned) { allowSelfSigned = it }
                    }

                    SourceType.CHINA_MOBILE_139 -> {
                        OutlinedTextField(
                            value = token,
                            onValueChange = { token = it },
                            label = { Text("Authorization 授权令牌 (yun.139.com)") },
                            placeholder = { Text("粘贴请求头 Authorization 的值") },
                            minLines = 2,
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = rootPath,
                            onValueChange = { rootPath = it },
                            label = { Text("根文件夹 ID（默认 /）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    SourceType.CLOUD_189 -> {
                        OutlinedTextField(
                            value = cookie,
                            onValueChange = { cookie = it },
                            label = { Text("网页 Cookie（推荐，免验证码，cloud.189.cn）") },
                            placeholder = { Text("COOKIE_LOGIN_USER=...; ...") },
                            minLines = 2,
                            maxLines = 4,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = username,
                                onValueChange = { username = it },
                                label = { Text("天翼账号（无Cookie时填）") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = password,
                                onValueChange = { password = it },
                                label = { Text("登录密码") },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        OutlinedTextField(
                            value = rootPath,
                            onValueChange = { rootPath = it },
                            label = { Text("根文件夹 ID（默认 -11）") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    SourceType.ALIYUN_DRIVE, SourceType.BAIDU_NETDISK, SourceType.PAN_115 -> {
                        OutlinedTextField(
                            value = token,
                            onValueChange = { token = it },
                            label = { Text("AccessToken") },
                            minLines = 1,
                            maxLines = 3,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = refreshToken,
                            onValueChange = { refreshToken = it },
                            label = { Text("RefreshToken（用于自动续期）") },
                            minLines = 1,
                            maxLines = 3,
                            modifier = Modifier.fillMaxWidth()
                        )
                        if (selectedType != SourceType.PAN_115) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedTextField(
                                    value = clientId,
                                    onValueChange = { clientId = it },
                                    label = { Text("ClientId / AppKey（可选）") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                OutlinedTextField(
                                    value = clientSecret,
                                    onValueChange = { clientSecret = it },
                                    label = { Text("ClientSecret（可选）") },
                                    visualTransformation = PasswordVisualTransformation(),
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        }
                        OutlinedTextField(
                            value = rootPath,
                            onValueChange = { rootPath = it },
                            label = { Text("根目录 / FolderID") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }

                    SourceType.IMMICH -> {
                        OutlinedTextField(
                            value = hostOrUrl,
                            onValueChange = { hostOrUrl = it },
                            label = { Text("Immich 服务地址") },
                            placeholder = { Text("http://192.168.1.10:2283") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        OutlinedTextField(
                            value = token,
                            onValueChange = { token = it },
                            label = { Text("Immich API Key") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        SelfSignedSwitchRow(allowSelfSigned) { allowSelfSigned = it }
                    }

                    SourceType.SYNOLOGY_PHOTOS -> {
                        OutlinedTextField(
                            value = hostOrUrl,
                            onValueChange = { hostOrUrl = it },
                            label = { Text("群晖 DSM 地址") },
                            placeholder = { Text("http://192.168.1.10:5000") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = username,
                                onValueChange = { username = it },
                                label = { Text("DSM 账号") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            OutlinedTextField(
                                value = password,
                                onValueChange = { password = it },
                                label = { Text("DSM 密码") },
                                visualTransformation = PasswordVisualTransformation(),
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        SelfSignedSwitchRow(allowSelfSigned) { allowSelfSigned = it }
                    }

                    SourceType.MT_PHOTOS -> {
                        Text(
                            "MT Photos 鉴权模式",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            MtPhotosAuthMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = mtAuthMode == mode,
                                    onClick = {
                                        mtAuthMode = mode
                                        testResult = null
                                    },
                                    label = { Text(mode.label, fontSize = 12.sp) }
                                )
                            }
                        }

                        when (mtAuthMode) {
                            MtPhotosAuthMode.API_KEY -> {
                                OutlinedTextField(
                                    value = hostOrUrl,
                                    onValueChange = { hostOrUrl = it },
                                    label = { Text("MT Photos 服务地址") },
                                    placeholder = { Text("http://192.168.1.10:8063") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = mtApiKey,
                                    onValueChange = { mtApiKey = it },
                                    label = { Text("API Key（管理后台获取）") },
                                    placeholder = { Text("sk_live_...") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }

                            MtPhotosAuthMode.PASSWORD -> {
                                OutlinedTextField(
                                    value = hostOrUrl,
                                    onValueChange = { hostOrUrl = it },
                                    label = { Text("MT Photos 服务地址") },
                                    placeholder = { Text("http://192.168.1.10:8063") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    OutlinedTextField(
                                        value = username,
                                        onValueChange = {
                                            username = it
                                            mtJwtToken = ""
                                            mtJwtRefresh = ""
                                        },
                                        label = { Text("用户名") },
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                    OutlinedTextField(
                                        value = password,
                                        onValueChange = {
                                            password = it
                                            mtJwtToken = ""
                                            mtJwtRefresh = ""
                                        },
                                        label = { Text("密码") },
                                        visualTransformation = PasswordVisualTransformation(),
                                        singleLine = true,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                                OutlinedTextField(
                                    value = mtOtp,
                                    onValueChange = { mtOtp = it },
                                    label = { Text("两步验证码 OTP（未开启可留空）") },
                                    placeholder = { Text("6位动态验证码") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                if (mtJwtToken.isNotBlank()) {
                                    Text(
                                        text = "已缓存 365 天免密会话，保存后重启平板无需再次登录",
                                        fontSize = 12.sp,
                                        color = Color(0xFF6DD58C)
                                    )
                                }
                            }

                            MtPhotosAuthMode.SHARE_LINK -> {
                                OutlinedTextField(
                                    value = mtShareInput,
                                    onValueChange = { mtShareInput = it },
                                    label = { Text("分享链接或分享码（支持相册 / 分享主页 / 文件）") },
                                    placeholder = { Text("http://192.168.1.10:8063/share/xxx") },
                                    minLines = 2,
                                    maxLines = 3,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = hostOrUrl,
                                    onValueChange = { hostOrUrl = it },
                                    label = { Text("服务地址（粘贴完整链接可留空自动识别）") },
                                    placeholder = { Text("http://192.168.1.10:8063") },
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                                OutlinedTextField(
                                    value = mtSharePwd,
                                    onValueChange = { mtSharePwd = it },
                                    label = { Text("提取密码（无密码留空）") },
                                    visualTransformation = PasswordVisualTransformation(),
                                    singleLine = true,
                                    modifier = Modifier.fillMaxWidth()
                                )
                            }
                        }

                        SelfSignedSwitchRow(allowSelfSigned) { allowSelfSigned = it }
                    }

                    SourceType.LOCAL -> {
                        OutlinedTextField(
                            value = hostOrUrl,
                            onValueChange = {
                                hostOrUrl = it
                                rootPath = it
                            },
                            label = { Text("本地相册 / SD 卡路径") },
                            placeholder = { Text("/storage/emulated/0/DCIM") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                // Connection test row
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    OutlinedButton(
                        enabled = !testing,
                        onClick = {
                            val (entity, creds) = buildCandidate()
                            scope.launch {
                                testing = true
                                // Save temporary credentials to run testConnection via registry
                                val tempId = "__test_${entity.id}"
                                val testEntity = entity.copy(id = tempId)
                                container.connectorRegistry.invalidate(tempId)
                                container.credentialStore.save(tempId, creds)
                                val connector = container.connectorRegistry.getOrCreate(testEntity)
                                val res = connector.testConnection()
                                testResult = res
                                if (res.isSuccess &&
                                    selectedType == SourceType.MT_PHOTOS &&
                                    mtAuthMode == MtPhotosAuthMode.PASSWORD
                                ) {
                                    val updated = container.credentialStore.get(tempId)
                                    if (updated.token.isNotBlank()) {
                                        mtJwtToken = updated.token
                                        mtJwtRefresh = updated.refreshToken
                                        mtOtp = ""
                                    }
                                }
                                container.connectorRegistry.invalidate(tempId)
                                container.credentialStore.delete(tempId)
                                testing = false
                            }
                        }
                    ) {
                        if (testing) {
                            CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            Spacer(Modifier.width(6.dp))
                        }
                        Text(if (testing) "正在测试..." else "测试连接")
                    }
                    testResult?.let { res ->
                        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.weight(1f)) {
                            Icon(
                                imageVector = if (res.isSuccess) Icons.Default.CheckCircle else Icons.Default.ErrorOutline,
                                contentDescription = null,
                                tint = if (res.isSuccess) Color(0xFF6DD58C) else MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = res.getOrElse { it.message ?: "连接失败" },
                                color = if (res.isSuccess) Color(0xFF6DD58C) else MaterialTheme.colorScheme.error,
                                fontSize = 12.sp
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = {
                val (entity, creds) = buildCandidate()
                onSave(entity, creds)
            }) {
                Text("保存")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text("取消")
            }
        }
    )
}

@Composable
private fun SelfSignedSwitchRow(checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text("允许局域网自签名 HTTPS 证书", fontSize = 13.sp)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
