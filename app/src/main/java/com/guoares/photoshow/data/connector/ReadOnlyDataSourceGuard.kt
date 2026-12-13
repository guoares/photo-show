package com.guoares.photoshow.data.connector

import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.share.DiskShare
import com.hierynomus.smbj.share.File as SmbFile
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.EnumSet
import java.util.Locale

/**
 * Thrown whenever any network or filesystem operation attempts to write, modify,
 * move, create, or delete data in a configured media data source.
 */
class ReadOnlyViolationException(message: String) : IOException(message)

/**
 * Mandatory global read-only guard for PhotoShow.
 * All HTTP traffic (via [ReadOnlyHttpInterceptor]), SMB reads, and local disk reads
 * pass through this guard to guarantee that data sources can never be altered.
 */
object ReadOnlyDataSourceGuard {

    private val ALLOWED_SAFE_HTTP_METHODS = setOf("GET", "HEAD", "OPTIONS", "PROPFIND")

    private val ALLOWED_RPC_QUERY_METHODS = setOf(
        "login", "logout", "list", "list_share", "get",
        "download", "filemetas", "info", "search", "query"
    )

    private val ALLOWED_READ_ONLY_POST_SUFFIXES = setOf(
        // MT Photos auth & read-only queries
        "/auth/login",
        "/auth/refresh",
        "/auth/auth_code",
        "/gateway/filesinfo",
        "/gateway/timelinemonth",
        "/gateway/filesinaddressv2timelinemonth",
        "/gateway/dayfilemore",
        "/gateway/searchv2",
        "/api-share/filesinfo",
        "/api-share/dayfilemore",
        // China Mobile Cloud (139) read-only RPCs
        "/tellin/authtokenrefresh.do",
        "/user/route/qryroutepolicy",
        "/file/list",
        "/file/getdownloadurl",
        // Tianyi Cloud (189) auth flow
        "/api/logbox/oauth2/appconf.do",
        "/api/logbox/config/encryptconf.do",
        "/api/logbox/oauth2/loginsubmit.do",
        // Aliyun Drive OpenAPI read-only RPCs
        "/oauth/access_token",
        "/adrive/v1.0/user/getdriveinfo",
        "/adrive/v1.0/openfile/list",
        "/adrive/v1.0/openfile/getdownloadurl",
        // 115 Cloud OpenAPI read-only RPCs
        "/open/refreshtoken",
        "/open/ufile/downurl"
    )

    private val ALLOWED_READ_ONLY_POST_PATTERNS = listOf(
        Regex(""".*/api-share/visit/fileslink/[^/]+$"""),
        Regex(""".*/api-share/visit/fileslinkfiles/[^/]+$""")
    )

    private val FORBIDDEN_MUTATION_SEGMENTS = setOf(
        "delete", "remove", "del", "create", "update", "upload", "move", "copy",
        "rename", "edit", "hide", "cancelhide", "trash", "reset", "clear",
        "merge", "split", "reassign", "setfoldercover", "addfiletoalbum",
        "removefilefromalbum", "deletefilespermanently", "hidefiles", "scan", "patch"
    )

    private val FORBIDDEN_MUTATION_SUBSTRINGS = listOf(
        "delete", "remove", "upload", "create", "rename", "trash"
    )

    fun validateHttpRequest(request: Request) {
        val httpMethod = request.method.uppercase(Locale.ROOT)
        val normalizedPath = request.url.encodedPath.trimEnd('/').lowercase(Locale.ROOT)

        if (httpMethod in ALLOWED_SAFE_HTTP_METHODS) {
            val rpcMethod = request.url.queryParameter("method")?.trim()?.lowercase(Locale.ROOT)
            if (!rpcMethod.isNullOrBlank() && rpcMethod !in ALLOWED_RPC_QUERY_METHODS) {
                throw ReadOnlyViolationException(
                    "只读保护拦截：禁止通过 $httpMethod 调用非只读 RPC method=$rpcMethod ($normalizedPath)"
                )
            }
            return
        }

        if (httpMethod == "POST") {
            val isExplicitlyAllowed = ALLOWED_READ_ONLY_POST_SUFFIXES.any { suffix ->
                normalizedPath == suffix || normalizedPath.endsWith(suffix)
            } || ALLOWED_READ_ONLY_POST_PATTERNS.any { it.matches(normalizedPath) }

            val segments = normalizedPath.split('/').filter { it.isNotEmpty() }
            val hasForbiddenSegment = segments.any { seg ->
                seg in FORBIDDEN_MUTATION_SEGMENTS ||
                    FORBIDDEN_MUTATION_SUBSTRINGS.any { bad -> seg.contains(bad) }
            }

            if (hasForbiddenSegment || !isExplicitlyAllowed) {
                throw ReadOnlyViolationException(
                    "只读保护拦截：禁止执行未在只读白名单内的 POST 请求 (${request.url.encodedPath})"
                )
            }
            return
        }

        throw ReadOnlyViolationException(
            "只读保护拦截：严禁对数据源发送 $httpMethod 请求 (${request.url.encodedPath})"
        )
    }

    fun openSmbFileReadOnly(share: DiskShare, smbPath: String): SmbFile {
        return share.openFile(
            smbPath,
            EnumSet.of(AccessMask.GENERIC_READ),
            null,
            SMB2ShareAccess.ALL,
            SMB2CreateDisposition.FILE_OPEN,
            null
        )
    }

    fun openLocalFileReadOnly(file: File): RandomAccessFile {
        return RandomAccessFile(file, "r")
    }
}

class ReadOnlyHttpInterceptor : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val req = chain.request()
        ReadOnlyDataSourceGuard.validateHttpRequest(req)
        return chain.proceed(req)
    }
}
