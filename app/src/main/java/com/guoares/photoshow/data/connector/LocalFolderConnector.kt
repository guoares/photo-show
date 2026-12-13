package com.guoares.photoshow.data.connector

import android.os.Environment
import com.guoares.photoshow.data.local.DataSourceEntity
import com.guoares.photoshow.data.local.MediaItemEntity
import com.guoares.photoshow.data.local.SelectedFolderEntity
import com.guoares.photoshow.domain.model.RemoteEntry
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.RandomAccessFile
import kotlin.math.min

class LocalFolderConnector(
    private val source: DataSourceEntity
) : MediaConnector {

    override val sourceId: String = source.id

    private fun rootDir(): File {
        val raw = source.hostOrUrl.ifBlank { source.rootPath }.trim()
        return if (raw.isBlank() || raw == "/") {
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DCIM)
        } else {
            File(raw)
        }
    }

    private fun resolvePath(path: String): File {
        val clean = path.trim()
        return if (clean.isBlank() || clean == "/") rootDir() else File(clean)
    }

    override suspend fun testConnection(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = rootDir()
            if (!dir.exists() || !dir.isDirectory) {
                throw IOException("本地目录不存在或无访问权限: ${dir.absolutePath}")
            }
            val count = dir.listFiles()?.count { !MediaFileFilter.isIgnoredName(it.name) } ?: 0
            "本地目录可读（${dir.absolutePath}），共 $count 个项目"
        }
    }

    override suspend fun listDirectory(path: String): Result<List<RemoteEntry>> = withContext(Dispatchers.IO) {
        runCatching {
            val dir = resolvePath(path)
            if (!dir.exists() || !dir.isDirectory) {
                throw IOException("目录无法访问: ${dir.absolutePath}")
            }
            val children = dir.listFiles().orEmpty()
            val out = mutableListOf<RemoteEntry>()
            for (file in children) {
                if (MediaFileFilter.isIgnoredName(file.name)) continue
                if (file.isDirectory) {
                    out += RemoteEntry(
                        id = file.absolutePath,
                        name = file.name,
                        path = file.absolutePath,
                        isDirectory = true,
                        modifiedAt = file.lastModified()
                    )
                } else {
                    val mediaType = MediaFileFilter.detectMediaType(file.name) ?: continue
                    out += RemoteEntry(
                        id = file.absolutePath,
                        name = file.name,
                        path = file.absolutePath,
                        isDirectory = false,
                        size = file.length(),
                        modifiedAt = file.lastModified(),
                        mediaType = mediaType
                    )
                }
            }
            out.sortedWith(compareBy<RemoteEntry> { !it.isDirectory }.thenBy { it.name.lowercase() })
        }
    }

    override suspend fun scanMedia(
        folders: List<SelectedFolderEntity>,
        onProgress: (scannedCount: Int) -> Unit
    ): Result<List<MediaItemEntity>> = withContext(Dispatchers.IO) {
        runCatching {
            val targetFolders = if (folders.isEmpty()) {
                val r = rootDir().absolutePath
                listOf(
                    SelectedFolderEntity(
                        id = "${sourceId}_root",
                        sourceId = sourceId,
                        folderPath = r,
                        folderId = r,
                        displayName = source.name,
                        includeSubfolders = true
                    )
                )
            } else {
                folders
            }
            val collected = LinkedHashMap<String, MediaItemEntity>()
            val visited = HashSet<String>()
            val queue = ArrayDeque<Pair<File, Boolean>>()
            targetFolders.forEach { queue += resolvePath(it.folderPath) to it.includeSubfolders }

            while (queue.isNotEmpty()) {
                val (dir, recursive) = queue.removeFirst()
                val canonical = runCatching { dir.canonicalPath }.getOrDefault(dir.absolutePath)
                if (!visited.add(canonical)) continue
                val children = dir.listFiles().orEmpty()
                for (file in children) {
                    if (MediaFileFilter.isIgnoredName(file.name)) continue
                    if (file.isDirectory) {
                        if (recursive) queue += file to true
                    } else {
                        val mediaType = MediaFileFilter.detectMediaType(file.name) ?: continue
                        val id = MediaFileFilter.stableId(sourceId, file.absolutePath)
                        collected[id] = MediaItemEntity(
                            id = id,
                            sourceId = sourceId,
                            remoteId = file.absolutePath,
                            remotePath = file.absolutePath,
                            folderPath = dir.absolutePath,
                            name = file.name,
                            mediaType = mediaType,
                            mimeType = MediaFileFilter.guessMimeType(file.name, mediaType),
                            sizeBytes = file.length(),
                            modifiedAt = file.lastModified()
                        )
                        if (collected.size % 25 == 0) onProgress(collected.size)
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
        val file = File(item.remotePath)
        if (!file.exists()) throw IOException("本地文件不存在: ${item.remotePath}")
        val raf = RandomAccessFile(file, "r")
        val total = raf.length()
        val start = offset.coerceIn(0L, total)
        raf.seek(start)
        val remaining = (total - start).coerceAtLeast(0L)
        val streamLen = if (length > 0L) min(length, remaining) else remaining
        val stream = object : InputStream() {
            private var readBytes = 0L
            private var closed = false

            override fun read(): Int {
                if (closed || readBytes >= streamLen) return -1
                val b = raf.read()
                if (b >= 0) readBytes++
                return b
            }

            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (closed || len == 0) return if (len == 0) 0 else -1
                val rem = streamLen - readBytes
                if (rem <= 0L) return -1
                val n = raf.read(b, off, min(len.toLong(), rem).toInt())
                if (n > 0) readBytes += n
                return n
            }

            override fun close() {
                if (!closed) {
                    closed = true
                    runCatching { raf.close() }
                }
            }
        }
        return StreamHandle(inputStream = stream, contentLength = streamLen)
    }
}
