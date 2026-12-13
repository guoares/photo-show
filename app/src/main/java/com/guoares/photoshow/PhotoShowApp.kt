package com.guoares.photoshow

import android.app.Application
import coil.ImageLoader
import com.guoares.photoshow.data.connector.ConnectorRegistry
import com.guoares.photoshow.data.connector.HttpClientFactory
import com.guoares.photoshow.data.local.AppDatabase
import com.guoares.photoshow.data.local.CryptoCredentialStore
import com.guoares.photoshow.data.local.SettingsRepository
import com.guoares.photoshow.data.repository.MediaSyncRepository
import com.guoares.photoshow.data.weather.WeatherRepository
import com.guoares.photoshow.media.ConnectorMedia3DataSource
import com.guoares.photoshow.media.ExifAndGeoExtractor
import com.guoares.photoshow.media.PhotoShowImageLoaderFactory
import com.guoares.photoshow.system.PowerScheduleManager

class AppContainer(application: Application) {
    val database: AppDatabase = AppDatabase.build(application)
    val credentialStore: CryptoCredentialStore = CryptoCredentialStore(application)
    val settingsRepository: SettingsRepository = SettingsRepository(application)
    val httpClientFactory: HttpClientFactory = HttpClientFactory()
    val connectorRegistry: ConnectorRegistry = ConnectorRegistry(
        dataSourceDao = database.dataSourceDao(),
        credentialStore = credentialStore,
        httpClientFactory = httpClientFactory
    )
    val syncRepository: MediaSyncRepository = MediaSyncRepository(
        dataSourceDao = database.dataSourceDao(),
        selectedFolderDao = database.selectedFolderDao(),
        mediaItemDao = database.mediaItemDao(),
        connectorRegistry = connectorRegistry,
        settingsRepository = settingsRepository
    )
    val imageLoader: ImageLoader = PhotoShowImageLoaderFactory.create(
        context = application,
        connectorRegistry = connectorRegistry
    )
    val media3DataSourceFactory: ConnectorMedia3DataSource.Factory =
        ConnectorMedia3DataSource.Factory(
            mediaItemDao = database.mediaItemDao(),
            connectorRegistry = connectorRegistry,
            settingsRepository = settingsRepository
        )
    val exifAndGeoExtractor: ExifAndGeoExtractor = ExifAndGeoExtractor(
        context = application,
        connectorRegistry = connectorRegistry,
        mediaItemDao = database.mediaItemDao(),
        geoCacheDao = database.geoCacheDao(),
        httpClientFactory = httpClientFactory
    )
    val weatherRepository: WeatherRepository = WeatherRepository(httpClientFactory)
    val powerScheduleManager: PowerScheduleManager = PowerScheduleManager(application)
}

class PhotoShowApp : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}
