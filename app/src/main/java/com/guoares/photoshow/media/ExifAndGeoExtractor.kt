package com.guoares.photoshow.media

import android.content.Context
import android.location.Geocoder
import androidx.exifinterface.media.ExifInterface
import com.guoares.photoshow.data.connector.ConnectorRegistry
import com.guoares.photoshow.data.connector.HttpClientFactory
import com.guoares.photoshow.data.connector.MtPhotosConnector
import com.guoares.photoshow.data.local.GeoCacheDao
import com.guoares.photoshow.data.local.GeoCacheEntity
import com.guoares.photoshow.data.local.MediaItemDao
import com.guoares.photoshow.data.local.MediaItemEntity
import com.guoares.photoshow.domain.model.MediaType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Request
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

class ExifAndGeoExtractor(
    private val context: Context,
    private val connectorRegistry: ConnectorRegistry,
    private val mediaItemDao: MediaItemDao,
    private val geoCacheDao: GeoCacheDao,
    private val httpClientFactory: HttpClientFactory
) {
    private val json = Json { ignoreUnknownKeys = true }
    private val inFlightIds = ConcurrentHashMap.newKeySet<String>()

    suspend fun enrichIfNeeded(item: MediaItemEntity): MediaItemEntity = withContext(Dispatchers.IO) {
        if (item.exifLoaded || item.mediaType != MediaType.PHOTO) return@withContext item
        if (!inFlightIds.add(item.id)) return@withContext item
        try {
            val connector = connectorRegistry.getConnector(item.sourceId) ?: return@withContext item

        val lightweight = runCatching { connector.fetchLightweightMetadata(item) }.getOrNull()
        if (lightweight != null) {
            val nextTakenAt = if (lightweight.takenAtMs > 0L) lightweight.takenAtMs else item.takenAt
            val nextLocation = lightweight.locationText?.takeIf { it.isNotBlank() } ?: item.locationText
            val nextWidth = if (lightweight.width > 0) lightweight.width else item.width
            val nextHeight = if (lightweight.height > 0) lightweight.height else item.height
            mediaItemDao.updateExifAndGeo(item.id, nextTakenAt, nextLocation, nextWidth, nextHeight)
            return@withContext item.copy(
                takenAt = nextTakenAt,
                locationText = nextLocation,
                width = nextWidth,
                height = nextHeight,
                exifLoaded = true
            )
        }
        if (connector is MtPhotosConnector) {
            mediaItemDao.updateExifAndGeo(item.id, item.takenAt, item.locationText, item.width, item.height)
            return@withContext item.copy(exifLoaded = true)
        }

        val headerBytes = runCatching {
            connector.openMediaStream(item, offset = 0L, length = 262_144L).use { handle ->
                val out = ByteArrayOutputStream()
                val buf = ByteArray(16_384)
                var total = 0
                while (total < 262_144) {
                    val n = handle.inputStream.read(buf)
                    if (n <= 0) break
                    out.write(buf, 0, n)
                    total += n
                }
                out.toByteArray()
            }
        }.getOrNull()

        if (headerBytes == null || headerBytes.isEmpty()) {
            mediaItemDao.updateExifAndGeo(item.id, item.takenAt, item.locationText, item.width, item.height)
            return@withContext item.copy(exifLoaded = true)
        }

        var takenAt = item.takenAt
        var width = item.width
        var height = item.height
        var locationText = item.locationText

        runCatching {
            val exif = ExifInterface(ByteArrayInputStream(headerBytes))

            val dateStr = exif.getAttribute(ExifInterface.TAG_DATETIME_ORIGINAL)
                ?: exif.getAttribute(ExifInterface.TAG_DATETIME_DIGITIZED)
                ?: exif.getAttribute(ExifInterface.TAG_DATETIME)
            val parsedDate = parseExifDate(dateStr)
            if (parsedDate > 0L) takenAt = parsedDate

            val rawW = exif.getAttributeInt(ExifInterface.TAG_IMAGE_WIDTH, 0)
            val rawH = exif.getAttributeInt(ExifInterface.TAG_IMAGE_LENGTH, 0)
            if (rawW > 0 && rawH > 0) {
                val orientation = exif.getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
                val rotated = orientation == ExifInterface.ORIENTATION_ROTATE_90 ||
                    orientation == ExifInterface.ORIENTATION_ROTATE_270 ||
                    orientation == ExifInterface.ORIENTATION_TRANSPOSE ||
                    orientation == ExifInterface.ORIENTATION_TRANSVERSE
                width = if (rotated) rawH else rawW
                height = if (rotated) rawW else rawH
            }

            if (locationText.isNullOrBlank()) {
                val latLong = exif.latLong
                if (latLong != null && latLong.size == 2) {
                    locationText = resolveLocationName(latLong[0], latLong[1])
                }
            }
        }

            mediaItemDao.updateExifAndGeo(item.id, takenAt, locationText, width, height)
            item.copy(
                takenAt = takenAt,
                width = width,
                height = height,
                locationText = locationText,
                exifLoaded = true
            )
        } finally {
            inFlightIds.remove(item.id)
        }
    }

    private suspend fun resolveLocationName(lat: Double, lon: Double): String? {
        val key = String.format(Locale.US, "%.2f,%.2f", lat, lon)
        geoCacheDao.get(key)?.let { return it.locationName }

        val fromAndroid = runCatching {
            if (!Geocoder.isPresent()) return@runCatching null
            @Suppress("DEPRECATION")
            val addresses = Geocoder(context, Locale.SIMPLIFIED_CHINESE).getFromLocation(lat, lon, 1)
            val addr = addresses?.firstOrNull() ?: return@runCatching null
            val parts = listOfNotNull(
                addr.locality ?: addr.subAdminArea ?: addr.adminArea,
                addr.subLocality
            ).map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            parts.take(2).joinToString(" · ").ifBlank { addr.countryName }
        }.getOrNull()

        val resolved = fromAndroid ?: reverseGeocodeFallback(lat, lon)
        if (!resolved.isNullOrBlank()) {
            geoCacheDao.upsert(
                GeoCacheEntity(
                    coordKey = key,
                    locationName = resolved,
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
        return resolved
    }

    private fun reverseGeocodeFallback(lat: Double, lon: Double): String? = runCatching {
        val url = "https://api.bigdatacloud.net/data/reverse-geocode-client" +
            "?latitude=$lat&longitude=$lon&localityLanguage=zh"
        httpClientFactory.defaultClient.newCall(Request.Builder().url(url).build()).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val obj = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
            val city = obj["city"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val locality = obj["locality"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val admin = obj["principalSubdivision"]?.jsonPrimitive?.contentOrNull.orEmpty()
            val country = obj["countryName"]?.jsonPrimitive?.contentOrNull.orEmpty()
            listOf(city.ifBlank { admin }, locality)
                .map { it.trim() }
                .filter { it.isNotBlank() }
                .distinct()
                .take(2)
                .joinToString(" · ")
                .ifBlank { country.ifBlank { null } }
        }
    }.getOrNull()

    private fun parseExifDate(raw: String?): Long {
        if (raw.isNullOrBlank()) return 0L
        return runCatching {
            LocalDateTime.parse(raw.trim(), EXIF_DATE_FMT)
                .atZone(ZoneId.systemDefault())
                .toInstant()
                .toEpochMilli()
        }.getOrDefault(0L)
    }

    companion object {
        private val EXIF_DATE_FMT = DateTimeFormatter.ofPattern("yyyy:MM:dd HH:mm:ss")
    }
}
