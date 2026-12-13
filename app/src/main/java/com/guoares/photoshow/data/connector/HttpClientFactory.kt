package com.guoares.photoshow.data.connector

import android.annotation.SuppressLint
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.IOException
import java.security.SecureRandom
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.SSLContext
import javax.net.ssl.TrustManager
import javax.net.ssl.X509TrustManager

class HttpClientFactory {

    val defaultClient: OkHttpClient = OkHttpClient.Builder()
        .addInterceptor(ReadOnlyHttpInterceptor())
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(45, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    val noRedirectClient: OkHttpClient = defaultClient.newBuilder()
        .followRedirects(false)
        .followSslRedirects(false)
        .build()

    val trustAllLanClient: OkHttpClient by lazy { buildTrustAllLanClient() }

    @SuppressLint("CustomX509TrustManager", "TrustAllX509TrustManager")
    private fun buildTrustAllLanClient(): OkHttpClient {
        val trustManager = object : X509TrustManager {
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, authType: String?) = Unit
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
        }
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(null, arrayOf<TrustManager>(trustManager), SecureRandom())
        }
        return defaultClient.newBuilder()
            .sslSocketFactory(sslContext.socketFactory, trustManager)
            .hostnameVerifier { _, _ -> true }
            .build()
    }

    fun clientFor(allowSelfSignedSsl: Boolean): OkHttpClient =
        if (allowSelfSignedSsl) trustAllLanClient else defaultClient

    companion object {
        fun openHttpStream(
            client: OkHttpClient,
            url: String,
            headers: Map<String, String> = emptyMap(),
            offset: Long = 0L,
            length: Long = -1L
        ): StreamHandle {
            val builder = Request.Builder().url(url)
            headers.forEach { (k, v) -> builder.header(k, v) }
            if (offset > 0L || length > 0L) {
                val rangeValue = if (length > 0L) {
                    "bytes=$offset-${offset + length - 1}"
                } else {
                    "bytes=$offset-"
                }
                builder.header("Range", rangeValue)
            }
            val response: Response = client.newCall(builder.build()).execute()
            if (!response.isSuccessful) {
                val code = response.code
                response.close()
                throw IOException("HTTP $code when streaming $url")
            }
            val body = response.body ?: run {
                response.close()
                throw IOException("Empty HTTP response body for $url")
            }
            val contentLength = parseContentLength(response, body.contentLength())
            return StreamHandle(
                inputStream = body.byteStream(),
                contentLength = contentLength,
                extraCloseable = response
            )
        }

        private fun parseContentLength(response: Response, fallbackBodyLen: Long): Long {
            val contentRange = response.header("Content-Range")
            if (!contentRange.isNullOrBlank() && response.code == 206) {
                // e.g. bytes 0-1023/5000
                val rangePart = contentRange.substringAfter("bytes ", "").substringBefore("/")
                val bounds = rangePart.split("-")
                if (bounds.size == 2) {
                    val start = bounds[0].trim().toLongOrNull()
                    val end = bounds[1].trim().toLongOrNull()
                    if (start != null && end != null && end >= start) {
                        return end - start + 1
                    }
                }
            }
            return fallbackBodyLen
        }
    }
}
