package com.guoares.photoshow.data.weather

import com.guoares.photoshow.data.connector.HttpClientFactory
import com.guoares.photoshow.domain.model.CitySearchResult
import com.guoares.photoshow.domain.model.WeatherInfo
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Request
import java.io.IOException

class WeatherRepository(
    private val httpClientFactory: HttpClientFactory
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun searchCity(query: String): Result<List<CitySearchResult>> = withContext(Dispatchers.IO) {
        runCatching {
            val trimmed = query.trim()
            if (trimmed.isEmpty()) return@runCatching emptyList()
            val url = "https://geocoding-api.open-meteo.com/v1/search".toHttpUrl().newBuilder()
                .addQueryParameter("name", trimmed)
                .addQueryParameter("count", "8")
                .addQueryParameter("language", "zh")
                .addQueryParameter("format", "json")
                .build()
            httpClientFactory.defaultClient.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("城市搜索失败: HTTP ${resp.code}")
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val results = root["results"] as? JsonArray ?: return@runCatching emptyList()
                results.mapNotNull { el ->
                    val obj = el.jsonObject
                    val name = obj["name"]?.jsonPrimitive?.contentOrNull ?: return@mapNotNull null
                    val lat = obj["latitude"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                    val lon = obj["longitude"]?.jsonPrimitive?.doubleOrNull ?: return@mapNotNull null
                    CitySearchResult(
                        name = name,
                        admin1 = obj["admin1"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        country = obj["country"]?.jsonPrimitive?.contentOrNull.orEmpty(),
                        latitude = lat,
                        longitude = lon
                    )
                }
            }
        }
    }

    suspend fun fetchCurrentWeather(
        cityName: String,
        lat: Double,
        lon: Double
    ): Result<WeatherInfo> = withContext(Dispatchers.IO) {
        runCatching {
            val url = "https://api.open-meteo.com/v1/forecast".toHttpUrl().newBuilder()
                .addQueryParameter("latitude", lat.toString())
                .addQueryParameter("longitude", lon.toString())
                .addQueryParameter("current", "temperature_2m,weather_code")
                .addQueryParameter("timezone", "auto")
                .build()
            httpClientFactory.defaultClient.newCall(Request.Builder().url(url).build()).execute().use { resp ->
                if (!resp.isSuccessful) throw IOException("天气请求失败: HTTP ${resp.code}")
                val root = json.parseToJsonElement(resp.body?.string().orEmpty()).jsonObject
                val current = root["current"]?.jsonObject
                    ?: throw IOException("天气数据为空")
                val temp = current["temperature_2m"]?.jsonPrimitive?.doubleOrNull ?: 0.0
                val code = current["weather_code"]?.jsonPrimitive?.intOrNull ?: 0
                WeatherInfo(
                    cityName = cityName,
                    temperatureC = temp,
                    weatherCode = code,
                    conditionText = describeWmoCode(code),
                    updatedAt = System.currentTimeMillis()
                )
            }
        }
    }

    companion object {
        fun describeWmoCode(code: Int): String = when (code) {
            0 -> "晴"
            1 -> "大部晴朗"
            2 -> "多云"
            3 -> "阴"
            45, 48 -> "雾"
            51, 53, 55 -> "毛毛雨"
            56, 57 -> "冻毛毛雨"
            61, 63, 65 -> "雨"
            66, 67 -> "冻雨"
            71, 73, 75, 77 -> "雪"
            80, 81, 82 -> "阵雨"
            85, 86 -> "阵雪"
            95, 96, 99 -> "雷阵雨"
            else -> "多云"
        }
    }
}
