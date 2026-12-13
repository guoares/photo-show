package com.guoares.photoshow.data.local

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import com.guoares.photoshow.domain.model.MediaType
import com.guoares.photoshow.domain.model.SourceType
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "data_sources")
data class DataSourceEntity(
    @PrimaryKey val id: String,
    val name: String,
    val type: SourceType,
    val hostOrUrl: String,
    val port: Int? = null,
    val shareName: String = "",
    val rootPath: String = "/",
    val allowSelfSignedSsl: Boolean = false,
    val enabled: Boolean = true,
    val lastSyncedAt: Long = 0L,
    val mediaCount: Int = 0
)

@Entity(tableName = "selected_folders")
data class SelectedFolderEntity(
    @PrimaryKey val id: String,
    val sourceId: String,
    val folderPath: String,
    val folderId: String,
    val displayName: String,
    val includeSubfolders: Boolean = true
)

@Entity(tableName = "media_items")
data class MediaItemEntity(
    @PrimaryKey val id: String,
    val sourceId: String,
    val remoteId: String,
    val remotePath: String,
    val folderPath: String,
    val name: String,
    val mediaType: MediaType,
    val mimeType: String = "",
    val sizeBytes: Long = 0L,
    val modifiedAt: Long = 0L,
    val takenAt: Long = 0L,
    val width: Int = 0,
    val height: Int = 0,
    val thumbnailUrl: String? = null,
    val locationText: String? = null,
    val isFavorite: Boolean = false,
    val isExcluded: Boolean = false,
    val exifLoaded: Boolean = false,
    val extraMeta: String = ""
)

@Entity(tableName = "geo_cache")
data class GeoCacheEntity(
    @PrimaryKey val coordKey: String,
    val locationName: String,
    val updatedAt: Long
)

class AppTypeConverters {
    @TypeConverter
    fun fromSourceType(type: SourceType): String = type.name

    @TypeConverter
    fun toSourceType(raw: String): SourceType =
        runCatching { SourceType.valueOf(raw) }.getOrDefault(SourceType.WEBDAV)

    @TypeConverter
    fun fromMediaType(type: MediaType): String = type.name

    @TypeConverter
    fun toMediaType(raw: String): MediaType =
        runCatching { MediaType.valueOf(raw) }.getOrDefault(MediaType.PHOTO)
}

@Dao
interface DataSourceDao {
    @Query("SELECT * FROM data_sources ORDER BY name ASC")
    fun observeAll(): Flow<List<DataSourceEntity>>

    @Query("SELECT * FROM data_sources ORDER BY name ASC")
    suspend fun getAll(): List<DataSourceEntity>

    @Query("SELECT * FROM data_sources WHERE enabled = 1 ORDER BY name ASC LIMIT 1")
    fun observeActiveSource(): Flow<DataSourceEntity?>

    @Query("SELECT * FROM data_sources WHERE enabled = 1 ORDER BY name ASC LIMIT 1")
    suspend fun getActiveSource(): DataSourceEntity?

    @Query("UPDATE data_sources SET enabled = CASE WHEN id = :sourceId THEN 1 ELSE 0 END")
    suspend fun setActiveOnly(sourceId: String)

    @Query("SELECT * FROM data_sources WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): DataSourceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(source: DataSourceEntity)

    @Query("UPDATE data_sources SET lastSyncedAt = :syncedAt, mediaCount = :count WHERE id = :sourceId")
    suspend fun updateSyncStats(sourceId: String, syncedAt: Long, count: Int)

    @Query("DELETE FROM data_sources WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface SelectedFolderDao {
    @Query("SELECT * FROM selected_folders WHERE sourceId = :sourceId ORDER BY folderPath ASC")
    fun observeBySource(sourceId: String): Flow<List<SelectedFolderEntity>>

    @Query("SELECT * FROM selected_folders WHERE sourceId = :sourceId ORDER BY folderPath ASC")
    suspend fun getBySource(sourceId: String): List<SelectedFolderEntity>

    @Query("SELECT * FROM selected_folders")
    suspend fun getAll(): List<SelectedFolderEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(folder: SelectedFolderEntity)

    @Query("DELETE FROM selected_folders WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM selected_folders WHERE sourceId = :sourceId")
    suspend fun deleteBySource(sourceId: String)
}

@Dao
interface MediaItemDao {
    @Query(
        """
        SELECT m.* FROM media_items m
        INNER JOIN selected_folders f ON m.sourceId = f.sourceId
        INNER JOIN data_sources s ON m.sourceId = s.id
        WHERE s.enabled = 1 AND m.isExcluded = 0
        GROUP BY m.id
        """
    )
    fun observeActiveFromSelected(): Flow<List<MediaItemEntity>>

    @Query(
        """
        SELECT m.* FROM media_items m
        INNER JOIN data_sources s ON m.sourceId = s.id
        WHERE s.enabled = 1 AND m.isExcluded = 0
        """
    )
    fun observeAllActive(): Flow<List<MediaItemEntity>>

    @Query("SELECT * FROM media_items WHERE sourceId = :sourceId AND isExcluded = 0")
    fun observeActiveBySource(sourceId: String): Flow<List<MediaItemEntity>>

    @Query("SELECT * FROM media_items WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): MediaItemEntity?

    @Query("SELECT * FROM media_items WHERE sourceId = :sourceId")
    suspend fun getBySource(sourceId: String): List<MediaItemEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(items: List<MediaItemEntity>)

    @Query("UPDATE media_items SET isFavorite = :favorite WHERE id = :id")
    suspend fun setFavorite(id: String, favorite: Boolean)

    @Query("UPDATE media_items SET isExcluded = :excluded WHERE id = :id")
    suspend fun setExcluded(id: String, excluded: Boolean)

    @Query("UPDATE media_items SET width = :width, height = :height WHERE id = :id")
    suspend fun updateDimensions(id: String, width: Int, height: Int)

    @Query(
        """
        UPDATE media_items
        SET takenAt = CASE WHEN :takenAt > 0 THEN :takenAt ELSE takenAt END,
            locationText = COALESCE(:locationText, locationText),
            width = CASE WHEN :width > 0 THEN :width ELSE width END,
            height = CASE WHEN :height > 0 THEN :height ELSE height END,
            exifLoaded = 1
        WHERE id = :id
        """
    )
    suspend fun updateExifAndGeo(
        id: String,
        takenAt: Long,
        locationText: String?,
        width: Int,
        height: Int
    )

    @Query("DELETE FROM media_items WHERE sourceId = :sourceId")
    suspend fun deleteBySource(sourceId: String)
}

@Dao
interface GeoCacheDao {
    @Query("SELECT * FROM geo_cache WHERE coordKey = :key LIMIT 1")
    suspend fun get(key: String): GeoCacheEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(entry: GeoCacheEntity)
}

@Database(
    entities = [
        DataSourceEntity::class,
        SelectedFolderEntity::class,
        MediaItemEntity::class,
        GeoCacheEntity::class
    ],
    version = 1,
    exportSchema = false
)
@TypeConverters(AppTypeConverters::class)
abstract class AppDatabase : RoomDatabase() {
    abstract fun dataSourceDao(): DataSourceDao
    abstract fun selectedFolderDao(): SelectedFolderDao
    abstract fun mediaItemDao(): MediaItemDao
    abstract fun geoCacheDao(): GeoCacheDao

    companion object {
        fun build(context: Context): AppDatabase =
            Room.databaseBuilder(context.applicationContext, AppDatabase::class.java, "photoshow.db")
                .fallbackToDestructiveMigration()
                .build()
    }
}
