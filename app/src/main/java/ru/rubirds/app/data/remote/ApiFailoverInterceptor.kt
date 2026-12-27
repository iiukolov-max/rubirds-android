package ru.rubirds.app.data.remote

import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.io.EOFException
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.ProtocolException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

internal enum class ApiOperationSafety {
    /** Read-only idempotent requests (GET/HEAD): safe to fail over on any transport/5xx error. */
    READ_IDEMPOTENT,

    /** State-changing requests (POST/PUT/DELETE/PATCH): fail over only on pre-execution failures, never on ambiguous read timeout / 504. */
    WRITE_STRICT,
}

/** R04: unified write failure classification shared by interceptor, repository, and SyncWorker. */
enum class WriteFailureKind {
    /** Confirmed failure before request reached 1C execution (connect/DNS/SSL/429). */
    PRE_SEND_RETRY,

    /** Ambiguous outcome after transmission (read timeout, EOF, reset, 502/503/504): requires reconciliation before re-sending. */
    AMBIGUOUS_RECONCILE,

    /** HTTP 401/403: stop retries until user re-authenticates. */
    AUTH_ERROR,

    /** HTTP 409 version conflict: keep both versions for explicit user resolution. */
    CONFLICT_409,

    /** Permanent 4xx / client error: do not retry automatically. */
    PERMANENT_ERROR,
}

fun classifyWriteFailure(err: Throwable, httpStatus: Int?): WriteFailureKind {
    if (httpStatus == 401 || httpStatus == 403) return WriteFailureKind.AUTH_ERROR
    if (httpStatus == 409) return WriteFailureKind.CONFLICT_409
    if (httpStatus == 429) return WriteFailureKind.PRE_SEND_RETRY
    if (httpStatus != null && httpStatus >= 500) return WriteFailureKind.AMBIGUOUS_RECONCILE
    if (httpStatus != null) return WriteFailureKind.PERMANENT_ERROR
    if (err is EOFException || err is ProtocolException) return WriteFailureKind.AMBIGUOUS_RECONCILE
    if (err is UnknownHostException || err is ConnectException || err is NoRouteToHostException || err is SSLException) {
        return WriteFailureKind.PRE_SEND_RETRY
    }
    if (err is SocketTimeoutException) {
        val msg = err.message.orEmpty().lowercase()
        return if (msg.contains("connect") && !msg.contains("read")) {
            WriteFailureKind.PRE_SEND_RETRY
        } else {
            WriteFailureKind.AMBIGUOUS_RECONCILE
        }
    }
    if (err is IOException) {
        val msg = err.message.orEmpty().lowercase()
        return if (msg.contains("failed to connect") || msg.contains("refused")) {
            WriteFailureKind.PRE_SEND_RETRY
        } else {
            WriteFailureKind.AMBIGUOUS_RECONCILE
        }
    }
    return WriteFailureKind.PERMANENT_ERROR
}

/**
 * Automatic client-side failover from primary www.ru-birds.ru to trusted Yandex CDN endpoints
 * (database2.ru-birds.ru/api/mobile/v1/, plus direct 1C /hs/mobile/v1/ for core endpoints).
 * Remembers the working fallback for 10 minutes so subsequent requests do not wait for
 * primary timeouts when direct Hetzner IPs are blocked.
 *
 * Stage C: classifies requests by retry safety so mutations (POST observations / mark-delete)
 * are never blindly replayed to another host after an ambiguous response drop (read timeout / EOF / 504).
 */
internal class ApiFailoverInterceptor(
    primaryBaseUrl: String,
    cdnGatewayBaseUrl: String,
    cdnDirect1cBaseUrl: String,
    private val stickyDurationMs: Long = 10 * 60_000L,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
) : Interceptor {

    private val primaryBase: HttpUrl = primaryBaseUrl.toHttpUrl()
    private val cdnGatewayBase: HttpUrl = cdnGatewayBaseUrl.toHttpUrl()
    private val cdnDirect1cBase: HttpUrl = cdnDirect1cBaseUrl.toHttpUrl()

    @Volatile
    private var preferCdnUntilMs: Long = 0L

    private val direct1cPrefixes = listOf("me", "catalogs", "observations")

    internal fun classify(request: Request): ApiOperationSafety {
        val m = request.method.uppercase()
        return if (m == "GET" || m == "HEAD") ApiOperationSafety.READ_IDEMPOTENT else ApiOperationSafety.WRITE_STRICT
    }

    internal fun canFailoverOnHttpCode(safety: ApiOperationSafety, code: Int, isGatewayMissing: Boolean): Boolean {
        if (isGatewayMissing) return true
        return when (safety) {
            ApiOperationSafety.READ_IDEMPOTENT -> code in listOf(502, 503, 504)
            // R04/V11: 502/503/504 on writes are ambiguous outcomes — never blindly replay to another host before reconciliation
            ApiOperationSafety.WRITE_STRICT -> false
        }
    }

    internal fun canFailoverOnException(safety: ApiOperationSafety, io: IOException): Boolean {
        if (safety == ApiOperationSafety.READ_IDEMPOTENT) return true
        // R04: single unified classification with repository/SyncWorker
        return classifyWriteFailure(io, null) == WriteFailureKind.PRE_SEND_RETRY
    }

    internal fun candidateUrlsFor(originalUrl: HttpUrl): List<HttpUrl> {
        val primaryPrefix = primaryBase.encodedPath.trimEnd('/')
        val path = originalUrl.encodedPath
        if (originalUrl.host != primaryBase.host || !path.startsWith("$primaryPrefix/")) {
            return listOf(originalUrl)
        }
        val relPath = path.removePrefix("$primaryPrefix/")
        val requireHttps = primaryBase.isHttps
        val cdnGatewayUrl = if (!requireHttps || cdnGatewayBase.isHttps) rewriteBase(originalUrl, cdnGatewayBase, relPath) else null
        val is1cEndpoint = direct1cPrefixes.any { relPath == it || relPath.startsWith("$it/") }
        val cdnDirectUrl = if (is1cEndpoint && (!requireHttps || cdnDirect1cBase.isHttps)) rewriteBase(originalUrl, cdnDirect1cBase, relPath) else null

        val stickyCdn = nowMs() < preferCdnUntilMs
        val list = mutableListOf<HttpUrl>()
        if (stickyCdn) {
            if (cdnGatewayUrl != null) list += cdnGatewayUrl
            if (cdnDirectUrl != null) list += cdnDirectUrl
            list += originalUrl
        } else {
            list += originalUrl
            if (cdnGatewayUrl != null) list += cdnGatewayUrl
            if (cdnDirectUrl != null) list += cdnDirectUrl
        }
        return list
    }

    private fun rewriteBase(original: HttpUrl, targetBase: HttpUrl, relPath: String): HttpUrl {
        val basePath = targetBase.encodedPath.trimEnd('/')
        return original.newBuilder()
            .scheme(targetBase.scheme)
            .host(targetBase.host)
            .port(targetBase.port)
            .encodedPath("$basePath/$relPath")
            .build()
    }

    override fun intercept(chain: Interceptor.Chain): Response {
        val original = chain.request()
        val candidates = candidateUrlsFor(original.url)
        if (candidates.size == 1) {
            return chain.proceed(original)
        }
        val safety = classify(original)

        var lastException: IOException? = null
        var lastResponse: Response? = null

        for ((idx, targetUrl) in candidates.withIndex()) {
            val isLast = idx == candidates.lastIndex
            val req = if (targetUrl == original.url) original else original.newBuilder().url(targetUrl).build()
            try {
                val resp = chain.proceed(req)
                val isGatewayMissing = targetUrl.host == cdnGatewayBase.host &&
                    targetUrl.port == cdnGatewayBase.port &&
                    targetUrl.encodedPath.startsWith(cdnGatewayBase.encodedPath.trimEnd('/') + "/") &&
                    resp.code == 404
                if (!isLast && canFailoverOnHttpCode(safety, resp.code, isGatewayMissing)) {
                    resp.close()
                    lastResponse = null
                    continue
                }
                if (targetUrl.host == cdnGatewayBase.host && targetUrl.port == cdnGatewayBase.port) {
                    preferCdnUntilMs = nowMs() + stickyDurationMs
                } else if (targetUrl.host == primaryBase.host && targetUrl.port == primaryBase.port) {
                    preferCdnUntilMs = 0L
                }
                return resp
            } catch (io: IOException) {
                lastException = io
                if (isLast || !canFailoverOnException(safety, io)) throw io
            }
        }
        lastResponse?.let { return it }
        throw lastException ?: IOException("All API endpoints unreachable")
    }
}
