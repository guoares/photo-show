package com.guoares.photoshow.data.connector

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

class ReadOnlyDataSourceGuardTest {

    private val jsonBody = "{}".toRequestBody("application/json; charset=utf-8".toMediaType())

    @Test
    fun `allows safe GET HEAD OPTIONS and WebDAV PROPFIND requests`() {
        val methods = listOf("GET", "HEAD", "OPTIONS", "PROPFIND")
        for (method in methods) {
            val req = Request.Builder()
                .url("http://192.168.1.10:5244/dav/photos/")
                .method(method, if (method == "PROPFIND") jsonBody else null)
                .build()
            ReadOnlyDataSourceGuard.validateHttpRequest(req)
        }

        // Synology & Baidu read-only GET RPC methods
        val synoList = Request.Builder()
            .url("http://192.168.1.10:5000/webapi/entry.cgi?api=SYNO.Foto.Browse.Item&method=list")
            .build()
        val synoDownload = Request.Builder()
            .url("http://192.168.1.10:5000/webapi/entry.cgi?api=SYNO.Foto.Download&method=download")
            .build()
        val baiduList = Request.Builder()
            .url("https://pan.baidu.com/rest/2.0/xpan/file?method=list&dir=%2F")
            .build()
        ReadOnlyDataSourceGuard.validateHttpRequest(synoList)
        ReadOnlyDataSourceGuard.validateHttpRequest(synoDownload)
        ReadOnlyDataSourceGuard.validateHttpRequest(baiduList)
    }

    @Test
    fun `allows strictly audited read-only POST endpoints across all connectors`() {
        val allowedPostUrls = listOf(
            "http://192.168.1.10:8063/auth/login",
            "http://192.168.1.10:8063/auth/refresh",
            "http://192.168.1.10:8063/auth/auth_code",
            "http://192.168.1.10:8063/gateway/filesInfo",
            "https://nas.example.com/mt/gateway/timelineMonth",
            "http://192.168.1.10:8063/gateway/filesInAddressV2TimelineMonth",
            "http://192.168.1.10:8063/gateway/searchV2",
            "http://192.168.1.10:8063/api-share/filesInfo",
            "http://192.168.1.10:8063/api-share/visit/filesLink/shareKey123",
            "http://192.168.1.10:8063/api-share/visit/filesLinkFiles/shareKey123",
            "https://aas.caiyun.feixin.10086.cn/tellin/authTokenRefresh.do",
            "https://user-njs.yun.139.com/user/route/qryRoutePolicy",
            "https://personal-cloud.yun.139.com/file/list",
            "https://personal-cloud.yun.139.com/file/getDownloadUrl",
            "https://open.e.189.cn/api/logbox/oauth2/loginSubmit.do",
            "https://openapi.alipan.com/adrive/v1.0/openFile/list",
            "https://openapi.alipan.com/adrive/v1.0/openFile/getDownloadUrl",
            "https://proapi.115.com/open/ufile/downurl"
        )
        for (url in allowedPostUrls) {
            val req = Request.Builder().url(url).post(jsonBody).build()
            ReadOnlyDataSourceGuard.validateHttpRequest(req)
        }
    }

    @Test
    fun `blocks PUT DELETE PATCH and WebDAV write methods`() {
        val forbiddenMethods = listOf("PUT", "DELETE", "PATCH", "MKCOL", "MOVE", "COPY", "LOCK", "UNLOCK", "PROPPATCH")
        for (method in forbiddenMethods) {
            val body = if (method == "DELETE") null else jsonBody
            val req = Request.Builder()
                .url("http://192.168.1.10:5244/dav/photos/IMG_001.jpg")
                .method(method, body)
                .build()
            assertBlocked(req, "method $method")
        }
    }

    @Test
    fun `blocks non-whitelisted POST mutations and RPC write methods`() {
        val forbiddenPostUrls = listOf(
            "http://192.168.1.10:8063/api-album",
            "http://192.168.1.10:8063/gateway/deleteFilesPermanently",
            "http://192.168.1.10:8063/gateway/hideFiles",
            "http://192.168.1.10:8063/gateway/folders/create",
            "http://192.168.1.10:8063/gateway/people/merge",
            "http://192.168.1.10:8063/gateway/transcode",
            "http://192.168.1.10:8063/api-share/addFileToAlbum",
            "https://openapi.alipan.com/adrive/v1.0/openFile/delete",
            "https://personal-cloud.yun.139.com/file/delete"
        )
        for (url in forbiddenPostUrls) {
            assertBlocked(Request.Builder().url(url).post(jsonBody).build(), "POST $url")
        }

        val forbiddenRpc = listOf(
            "http://192.168.1.10:5000/webapi/entry.cgi?api=SYNO.Foto.Browse.Item&method=delete",
            "https://pan.baidu.com/rest/2.0/xpan/file?method=filemanager"
        )
        for (url in forbiddenRpc) {
            assertBlocked(Request.Builder().url(url).build(), "GET RPC $url")
        }
    }

    @Test
    fun `interceptor in HttpClientFactory aborts write requests before network`() {
        val client = HttpClientFactory().defaultClient
        val req = Request.Builder()
            .url("http://127.0.0.1:1/gateway/deleteFilesPermanently")
            .post(jsonBody)
            .build()
        try {
            client.newCall(req).execute().close()
            fail("Expected ReadOnlyViolationException to abort execution before touching network")
        } catch (_: ReadOnlyViolationException) {
            // Expected
        }
    }

    @Test
    fun `static codebase and manifest audit forbids write permissions and write operations`() {
        val manifestFile = resolveProjectFile("src/main/AndroidManifest.xml")
        assertTrue("AndroidManifest.xml must exist", manifestFile.exists())
        val manifestText = manifestFile.readText()
        assertFalse(manifestText.contains("WRITE_EXTERNAL_STORAGE"))
        assertFalse(manifestText.contains("MANAGE_EXTERNAL_STORAGE"))
        assertFalse(manifestText.contains("WRITE_MEDIA_STORAGE"))

        val connectorDir = resolveProjectFile("src/main/java/com/guoares/photoshow/data/connector")
        assertTrue("Connector directory must exist", connectorDir.isDirectory)
        val ktFiles = connectorDir.listFiles { f -> f.isFile && f.extension == "kt" }.orEmpty()
        assertTrue(ktFiles.isNotEmpty())

        val guardFile = ktFiles.firstOrNull { it.name == "ReadOnlyDataSourceGuard.kt" }
            ?: error("ReadOnlyDataSourceGuard.kt must exist")
        val guardText = guardFile.readText()
        assertTrue(guardText.contains("AccessMask.GENERIC_READ"))
        assertTrue(guardText.contains("SMB2CreateDisposition.FILE_OPEN"))
        assertTrue(guardText.contains("""RandomAccessFile(file, "r")"""))

        val forbiddenHttpCallRegex = Regex("""\.(put|delete|patch)\s*\(""")
        val forbiddenWebDavRegex = Regex(
            """\.method\s*\(\s*"(PUT|DELETE|PATCH|MKCOL|MOVE|COPY|LOCK|UNLOCK|PROPPATCH)"\s*,""",
            RegexOption.IGNORE_CASE
        )
        val forbiddenLiterals = listOf(
            "FileOutputStream",
            "FileWriter",
            "BufferedWriter",
            "Files.write",
            "Files.delete",
            ".writeBytes(",
            ".writeText(",
            ".createNewFile(",
            ".renameTo(",
            "GENERIC_WRITE",
            "FILE_WRITE_DATA",
            "FILE_OVERWRITE",
            "FILE_SUPERSEDE",
            "FILE_CREATE",
            "share.rm(",
            "share.rmdir(",
            "share.mkdir(",
            "deleteOnClose",
            "share.openFile(",
            "RandomAccessFile"
        )

        for (file in ktFiles) {
            if (file.name == "ReadOnlyDataSourceGuard.kt") continue
            val content = file.readText()
            assertFalse(
                "Forbidden HTTP write method call found in ${file.name}",
                forbiddenHttpCallRegex.containsMatchIn(content)
            )
            assertFalse(
                "Forbidden WebDAV write method call found in ${file.name}",
                forbiddenWebDavRegex.containsMatchIn(content)
            )
            for (literal in forbiddenLiterals) {
                assertFalse(
                    "Forbidden write API '$literal' found in ${file.name}",
                    content.contains(literal)
                )
            }
        }
    }

    private fun resolveProjectFile(appRelativePath: String): File {
        val direct = File(appRelativePath)
        if (direct.exists()) return direct
        return File("app/$appRelativePath")
    }

    private fun assertBlocked(req: Request, label: String) {
        try {
            ReadOnlyDataSourceGuard.validateHttpRequest(req)
            fail("Expected ReadOnlyViolationException for $label")
        } catch (_: ReadOnlyViolationException) {
            // Expected
        }
    }
}
