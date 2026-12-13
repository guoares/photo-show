package com.guoares.photoshow.data.connector

import com.guoares.photoshow.data.local.DataSourceEntity
import com.guoares.photoshow.data.local.MediaItemEntity
import com.guoares.photoshow.data.local.SelectedFolderEntity
import com.guoares.photoshow.domain.model.RemoteEntry
import com.guoares.photoshow.domain.model.SourceCredentials
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.share.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.IOException
import java.io.InputStream
import java.util.EnumSet
import java.util.concurrent.TimeUnit
import kotlin.math.min

class SmbConnector(
    private val source: DataSourceEntity,
    private val credentials: SourceCredentials
) : MediaConnector {

    override val sourceId: String = source.id

    private fun buildClient(): SMBClient {
        val config = SmbConfig.builder()
            .withSecurityProvider(com.hierynomus.security.bc.BCSecurityProvider())
            .withTimeout(20, TimeUnit.SECONDS)
            .withSoTimeout(30, TimeUnit.SECONDS)
            .build()
        return SMBClient(config)
    }

    private fun createAuthContext(): AuthenticationContext {
        val rawUser = credentials.username.trim()
        if (rawUser.isEmpty()) return AuthenticationContext.anonymous()
        return if (rawUser.contains("\\")) {
            val domain = rawUser.substringBefore("\\")
            val user = rawUser.substringAfter("\\")
            AuthenticationContext(user, credentials.password.toCharArray(), domain)
        } else {
            AuthenticationContext(rawUser, credentials.password.toCharArray(), "")
        }
    }

    private fun cleanHost(): String {
        return source.hostOrUrl.trim()
            .removePrefix("smb://")
            .removePrefix("//")
            .substringBefore("/")
            .substringBefore(":")
    }

    private fun resolveShareAndRelativePath(uiPath: String): Pair<String, String> {
        val share = source.shareName.trim().trim('/')
        val cleanPath = uiPath.trim().trim('/')
        if (share.isNotEmpty()) {
            return share to cleanPath.replace("/", "\\")
        }
        // Fallback: use first segment of rootPath / uiPath as share name
        val effective = cleanPath.ifEmpty { source.rootPath.trim().trim('/') }
        if (effective.isEmpty()) {
            throw IOException("请填写 SMB 共享目录名（Share Name，例如 photos 或 home）")
        }
        val first = effective.substringBefore('/')
        val rest = effective.substringAfter('/', "").replace("/", "\\")
        return first to rest
    }

    private inline fun <T> withDiskShare(shareName: String, block: (DiskShare) -> T): T {
        ensureBouncyCastle()
        val client = buildClient()
        try {
            val port = source.port ?: 445
            val connection: Connection = client.connect(cleanHost(), port)
            connection.use { conn ->
                val session: Session = conn.authenticate(createAuthContext())
                session.use { sess ->
                    val share = sess.connectShare(shareName) as? DiskShare
                        ?: throw IOException("共享 $shareName 不是文件共享目录")
                    share.use { diskShare ->
                        return block(diskShare)
                    }
                }
            }
        } finally {
            runCatching { client.close() }
        }
    }

    override suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val (shareName, relPath) = resolveShareAndRelativePath(source.rootPath)
            withDiskShare(shareName) { share ->
                val entries = share.list(relPath)
                    .count { !MediaFileFilter.isIgnoredName(it.fileName) }
                "SMB 连接成功（\\\\${cleanHost()}\\$shareName），共 $entries 个项目"
            }
        }
    }

    override suspend fun listDirectory(path: String): Result<List<RemoteEntry>> = withContext(Dispatchers.IO) {
        runCatching {
            val (shareName, relPath) = resolveShareAndRelativePath(path)
            withDiskShare(shareName) { share ->
                listInShare(share, relPath, path)
            }
        }
    }

    private fun listInShare(share: DiskShare, smbRelPath: String, uiDirPath: String): List<RemoteEntry> {
        val cleanUiDir = uiDirPath.trim('/').let { if (it.isEmpty()) "" else "/$it" }
        val entries = mutableListOf<RemoteEntry>()
        for (info in share.list(smbRelPath)) {
            val name = info.fileName ?: continue
            if (MediaFileFilter.isIgnoredName(name)) continue
            val isDir = (info.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value) != 0L
            val childUiPath = if (cleanUiDir.isEmpty()) "/$name" else "$cleanUiDir/$name"
            val modAt = runCatching { info.lastWriteTime.toEpochMillis() }.getOrDefault(0L)
            val mediaType = if (isDir) null else MediaFileFilter.detectMediaType(name)
            if (!isDir && mediaType == null) continue
            entries += RemoteEntry(
                id = childUiPath,
                name = name,
                path = childUiPath,
                isDirectory = isDir,
                size = info.endOfFile,
                modifiedAt = modAt,
                mediaType = mediaType
            )
        }
        return entries.sortedWith(compareBy<RemoteEntry> { !it.isDirectory }.thenBy { it.name.lowercase() })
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
                        folderPath = source.rootPath.ifBlank { "/" },
                        folderId = source.rootPath.ifBlank { "/" },
                        displayName = source.name,
                        includeSubfolders = true
                    )
                )
            } else {
                folders
            }

            val shareName = targetFolders.firstOrNull()?.let { resolveShareAndRelativePath(it.folderPath).first }
                ?: resolveShareAndRelativePath("/").first

            val collected = LinkedHashMap<String, MediaItemEntity>()
            val visited = HashSet<String>()
            val queue = ArrayDeque<Pair<String, Boolean>>()
            targetFolders.forEach { queue += it.folderPath to it.includeSubfolders }

            withDiskShare(shareName) { share ->
                while (queue.isNotEmpty()) {
                    val (dirPath, recursive) = queue.removeFirst()
                    if (!visited.add(dirPath)) continue
                    val (_, smbRelPath) = resolveShareAndRelativePath(dirPath)
                    val entries = runCatching { listInShare(share, smbRelPath, dirPath) }.getOrDefault(emptyList())
                    for (entry in entries) {
                        if (entry.isDirectory) {
                            if (recursive) queue += entry.path to true
                        } else if (entry.mediaType != null) {
                            val id = MediaFileFilter.stableId(sourceId, entry.path)
                            collected[id] = MediaItemEntity(
                                id = id,
                                sourceId = sourceId,
                                remoteId = entry.path,
                                remotePath = entry.path,
                                folderPath = dirPath,
                                name = entry.name,
                                mediaType = entry.mediaType,
                                mimeType = MediaFileFilter.guessMimeType(entry.name, entry.mediaType),
                                sizeBytes = entry.size,
                                modifiedAt = entry.modifiedAt
                            )
                            if (collected.size % 25 == 0) onProgress(collected.size)
                        }
                    }
                }
            }
            onProgress(collected.size)
            collected.values.toList()
        }
    }

    override suspend fun openMediaStream(
        item: MediaItemEntity,
        offset: Long,
        length: Long
    ): StreamHandle {
        ensureBouncyCastle()
        val (shareName, smbPath) = resolveShareAndRelativePath(item.remotePath)
        val client = buildClient()
        var connection: Connection? = null
        var session: Session? = null
        var share: DiskShare? = null
        var smbFile: File? = null
        try {
            connection = client.connect(cleanHost(), source.port ?: 445)
            session = connection.authenticate(createAuthContext())
            share = session.connectShare(shareName) as? DiskShare
                ?: throw IOException("SMB share $shareName is not a DiskShare")
            smbFile = share.openFile(
                smbPath,
                EnumSet.of(AccessMask.GENERIC_READ),
                null,
                SMB2ShareAccess.ALL,
                SMB2CreateDisposition.FILE_OPEN,
                null
            )
            val totalSize = smbFile.fileInformation.standardInformation.endOfFile
            val clampedOffset = offset.coerceIn(0L, totalSize)
            val remaining = (totalSize - clampedOffset).coerceAtLeast(0L)
            val streamLength = if (length > 0L) min(length, remaining) else remaining
            val input = SmbRandomAccessInputStream(
                client = client,
                connection = connection,
                session = session,
                share = share,
                smbFile = smbFile,
                startOffset = clampedOffset,
                maxBytes = streamLength
            )
            return StreamHandle(inputStream = input, contentLength = streamLength)
        } catch (t: Throwable) {
            runCatching { smbFile?.close() }
            runCatching { share?.close() }
            runCatching { session?.close() }
            runCatching { connection?.close() }
            runCatching { client.close() }
            throw t
        }
    }

    private class SmbRandomAccessInputStream(
        private val client: SMBClient,
        private val connection: Connection,
        private val session: Session,
        private val share: DiskShare,
        private val smbFile: File,
        startOffset: Long,
        private val maxBytes: Long
    ) : InputStream() {
        private var fileOffset = startOffset
        private var bytesReadTotal = 0L
        private var closed = false
        private val oneByte = ByteArray(1)

        override fun read(): Int {
            val count = read(oneByte, 0, 1)
            return if (count <= 0) -1 else (oneByte[0].toInt() and 0xFF)
        }

        override fun read(b: ByteArray, off: Int, len: Int): Int {
            if (closed || len == 0) return if (len == 0) 0 else -1
            val remaining = maxBytes - bytesReadTotal
            if (remaining <= 0L) return -1
            val toRead = min(len.toLong(), remaining).toInt()
            val n = smbFile.read(b, fileOffset, off, toRead)
            if (n <= 0) return -1
            fileOffset += n
            bytesReadTotal += n
            return n
        }

        override fun close() {
            if (closed) return
            closed = true
            runCatching { smbFile.close() }
            runCatching { share.close() }
            runCatching { session.close() }
            runCatching { connection.close() }
            runCatching { client.close() }
        }
    }

    companion object {
        @Volatile
        private var bcRegistered = false

        private fun ensureBouncyCastle() {
            if (!bcRegistered) {
                synchronized(this) {
                    if (!bcRegistered) {
                        runCatching {
                            val bcClass = Class.forName("org.bouncycastle.jce.provider.BouncyCastleProvider")
                            val provider = bcClass.getDeclaredConstructor().newInstance() as java.security.Provider
                            java.security.Security.removeProvider("BC")
                            java.security.Security.insertProviderAt(provider, 1)
                        }
                        bcRegistered = true
                    }
                }
            }
        }
    }
}
