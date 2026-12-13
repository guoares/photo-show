package com.guoares.photoshow.data.connector

import com.guoares.photoshow.data.local.CryptoCredentialStore
import com.guoares.photoshow.data.local.DataSourceDao
import com.guoares.photoshow.data.local.DataSourceEntity
import com.guoares.photoshow.domain.model.SourceType
import java.util.concurrent.ConcurrentHashMap

class ConnectorRegistry(
    private val dataSourceDao: DataSourceDao,
    private val credentialStore: CryptoCredentialStore,
    private val httpClientFactory: HttpClientFactory
) {
    private val cache = ConcurrentHashMap<String, MediaConnector>()

    suspend fun getConnector(sourceId: String): MediaConnector? {
        cache[sourceId]?.let { return it }
        val source = dataSourceDao.getById(sourceId) ?: return null
        return createConnector(source).also { cache[sourceId] = it }
    }

    fun getOrCreate(source: DataSourceEntity): MediaConnector {
        cache[source.id]?.let { return it }
        return createConnector(source).also { cache[source.id] = it }
    }

    fun invalidate(sourceId: String) {
        cache.remove(sourceId)
    }

    private fun createConnector(source: DataSourceEntity): MediaConnector {
        val creds = credentialStore.get(source.id)
        return when (source.type) {
            SourceType.SMB -> SmbConnector(source, creds)
            SourceType.WEBDAV,
            SourceType.ALIST_WEBDAV -> WebDavConnector(source, creds, httpClientFactory)
            SourceType.CHINA_MOBILE_139 -> ChinaMobileCloudConnector(source, creds, httpClientFactory) { updated ->
                credentialStore.save(source.id, updated)
            }
            SourceType.CLOUD_189 -> Cloud189Connector(source, creds, httpClientFactory)
            SourceType.ALIYUN_DRIVE -> AliyunDriveConnector(source, creds, httpClientFactory) { updated ->
                credentialStore.save(source.id, updated)
            }
            SourceType.BAIDU_NETDISK -> BaiduNetdiskConnector(source, creds, httpClientFactory) { updated ->
                credentialStore.save(source.id, updated)
            }
            SourceType.PAN_115 -> Pan115Connector(source, creds, httpClientFactory) { updated ->
                credentialStore.save(source.id, updated)
            }
            SourceType.IMMICH -> ImmichConnector(source, creds, httpClientFactory)
            SourceType.SYNOLOGY_PHOTOS -> SynologyPhotosConnector(source, creds, httpClientFactory)
            SourceType.MT_PHOTOS -> MtPhotosConnector(source, creds, httpClientFactory) { updated ->
                credentialStore.save(source.id, updated)
            }
            SourceType.LOCAL -> LocalFolderConnector(source)
        }
    }
}
