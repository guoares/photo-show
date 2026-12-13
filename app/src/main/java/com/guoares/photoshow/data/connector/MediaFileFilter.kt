package com.guoares.photoshow.data.connector

import com.guoares.photoshow.domain.model.MediaType
import java.security.MessageDigest
import java.util.Locale

object MediaFileFilter {
    private val PHOTO_EXTENSIONS = setOf(
        "jpg", "jpeg", "png", "webp", "heic", "heif", "gif", "bmp"
    )

    private val VIDEO_EXTENSIONS = setOf(
        "mp4", "mkv", "mov", "webm", "m4v", "3gp", "ts"
    )

    private val IGNORED_DIR_NAMES = setOf(
        ".", "..", "@eadir", "#recycle", ".trashes", "\$recycle.bin",
        "system volume information", ".thumbnails", ".thumbnail", "thumbs.db"
    )

    fun isIgnoredName(name: String): Boolean {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return true
        if (trimmed.startsWith(".")) return true
        return trimmed.lowercase(Locale.ROOT) in IGNORED_DIR_NAMES
    }

    fun detectMediaType(fileName: String, mimeType: String? = null): MediaType? {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        if (ext in PHOTO_EXTENSIONS) return MediaType.PHOTO
        if (ext in VIDEO_EXTENSIONS) return MediaType.VIDEO
        val mime = mimeType?.lowercase(Locale.ROOT).orEmpty()
        return when {
            mime.startsWith("image/") -> MediaType.PHOTO
            mime.startsWith("video/") -> MediaType.VIDEO
            else -> null
        }
    }

    fun guessMimeType(fileName: String, mediaType: MediaType): String {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        return when (ext) {
            "jpg", "jpeg" -> "image/jpeg"
            "png" -> "image/png"
            "webp" -> "image/webp"
            "heic", "heif" -> "image/heic"
            "gif" -> "image/gif"
            "bmp" -> "image/bmp"
            "mp4", "m4v" -> "video/mp4"
            "mkv" -> "video/x-matroska"
            "mov" -> "video/quicktime"
            "webm" -> "video/webm"
            "3gp" -> "video/3gpp"
            "ts" -> "video/mp2t"
            else -> if (mediaType == MediaType.VIDEO) "video/mp4" else "image/jpeg"
        }
    }

    fun stableId(sourceId: String, uniqueKey: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest("$sourceId::$uniqueKey".toByteArray(Charsets.UTF_8))
        return digest.take(16).joinToString("") { "%02x".format(it) }
    }
}
