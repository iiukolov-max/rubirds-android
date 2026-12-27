import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.rubirds.app.data.remote.ApiFailoverInterceptor
import ru.rubirds.app.data.remote.NetworkModule
import ru.rubirds.app.data.remote.WriteFailureKind
import ru.rubirds.app.data.remote.classifyWriteFailure
import ru.rubirds.app.data.remote.dto.ApiErrorDto
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

/**
 * V04 / T06: Real local dual-server (primary + fallback CDN) TCP/HTTP tests using java.net.ServerSocket
 * verifying ApiFailoverInterceptor + WriteFailureKind across 401, 403, 400, 409 VERSION_CONFLICT,
 * 409 DELETED_CARD, 500, 502, 503, 504, read-timeout after write, EOF after write, and pre-send connect failure.
 */
class V04NetworkFaultAndConflictTest {

    private class LocalHttpStub(private val handler: () -> Pair<Int, String>) : AutoCloseable {
        @Volatile var received = ""
        val server = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        val running = AtomicBoolean(true)
        val url: String = "http://127.0.0.1:${server.localPort}/api/mobile/v1/"
        private val worker = Thread {
            while (running.get()) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    try {
                        sock.soTimeout = 2000
                        val rawIn = sock.getInputStream()
                        val headerBuf = java.io.ByteArrayOutputStream()
                        var prev3 = 0; var prev2 = 0; var prev1 = 0
                        while (true) {
                            val b = rawIn.read()
                            if (b == -1) break
                            headerBuf.write(b)
                            if (prev3 == '\r'.code && prev2 == '\n'.code && prev1 == '\r'.code && b == '\n'.code) break
                            prev3 = prev2; prev2 = prev1; prev1 = b
                        }
                        val headerText = headerBuf.toString(Charsets.ISO_8859_1.name())
                        var contentLen = 0
                        for (line in headerText.split("\r\n")) {
                            if (line.startsWith("Content-Length:", ignoreCase = true)) {
                                contentLen = line.substringAfter(":").trim().toIntOrNull() ?: 0
                            }
                        }
                        if (contentLen > 0) {
                            val bodyBytes = ByteArray(contentLen)
                            var read = 0
                            while (read < contentLen) {
                                val n = rawIn.read(bodyBytes, read, contentLen - read)
                                if (n <= 0) break
                                read += n
                                if (read == contentLen) received = String(bodyBytes, Charsets.UTF_8)
                            }
                        }
                        val (code, body) = handler()
                        if (code == -1) {
                            Thread.sleep(1200)
                            sock.close()
                            return@Thread
                        }
                        if (code == -2) {
                            sock.close()
                            return@Thread
                        }
                        val bytes = body.toByteArray(Charsets.UTF_8)
                        val header = "HTTP/1.1 $code OK\r\n" +
                            "Content-Type: application/json; charset=utf-8\r\n" +
                            "Content-Length: ${bytes.size}\r\n" +
                            "Connection: close\r\n\r\n"
                        val out = sock.getOutputStream()
                        out.write(header.toByteArray(Charsets.US_ASCII))
                        out.write(bytes)
                        out.flush()
                        sock.close()
                    } catch (_: Throwable) {
                        runCatching { sock.close() }
                    }
                }.apply { isDaemon = true; start() }
            }
        }.apply { isDaemon = true; start() }

        override fun close() {
            running.set(false)
            runCatching { server.close() }
            runCatching { worker.join(500) }
        }
    }

    private fun client(primary: String, fallback: String): OkHttpClient =
        OkHttpClient.Builder()
            .connectTimeout(1, TimeUnit.SECONDS)
            .readTimeout(500, TimeUnit.MILLISECONDS)
            .writeTimeout(1, TimeUnit.SECONDS)
            .addInterceptor(ApiFailoverInterceptor(primary, fallback, fallback))
            .build()

    @Test
    fun t06_postNeverFailsOverOn502_503_504_409_401_403_400_andClassifiesCorrectly() {
        val primaryHits = AtomicInteger(0)
        val fallbackHits = AtomicInteger(0)
        var nextStatus = 502
        var nextBody = """{"ok":false,"errorCode":"BAD_GATEWAY","error":"Bad Gateway"}"""

        LocalHttpStub {
            primaryHits.incrementAndGet()
            nextStatus to nextBody
        }.use { srv1 ->
            LocalHttpStub {
                fallbackHits.incrementAndGet()
                200 to """{"ok":true}"""
            }.use { srv2 ->
                val http = client(srv1.url, srv2.url)
                val jsonType = "application/json".toMediaType()

                val cases = listOf(
                    Triple(401, """{"ok":false,"errorCode":"UNAUTHORIZED","error":"Auth"}""", WriteFailureKind.AUTH_ERROR),
                    Triple(403, """{"ok":false,"errorCode":"FORBIDDEN","error":"Forbidden"}""", WriteFailureKind.AUTH_ERROR),
                    Triple(400, """{"ok":false,"errorCode":"INVALID_COUNT","error":"Row 2","row":2,"field":"count"}""", WriteFailureKind.PERMANENT_ERROR),
                    Triple(409, """{"ok":false,"errorCode":"VERSION_CONFLICT","error":"Conflict"}""", WriteFailureKind.CONFLICT_409),
                    Triple(409, """{"ok":false,"errorCode":"DELETED_CARD","error":"Deleted"}""", WriteFailureKind.CONFLICT_409),
                    Triple(500, """{"ok":false,"errorCode":"SAVE_ERROR","error":"500"}""", WriteFailureKind.AMBIGUOUS_RECONCILE),
                    Triple(502, """{"ok":false,"errorCode":"BAD_GATEWAY","error":"502"}""", WriteFailureKind.AMBIGUOUS_RECONCILE),
                    Triple(503, """{"ok":false,"errorCode":"UNAVAILABLE","error":"503"}""", WriteFailureKind.AMBIGUOUS_RECONCILE),
                    Triple(504, """{"ok":false,"errorCode":"TIMEOUT","error":"504"}""", WriteFailureKind.AMBIGUOUS_RECONCILE),
                )

                for ((code, body, expectedKind) in cases) {
                    primaryHits.set(0)
                    fallbackHits.set(0)
                    nextStatus = code
                    nextBody = body
                    val req = Request.Builder()
                        .url(srv1.url + "observations")
                        .post("""{"externalId":"ext-1"}""".toRequestBody(jsonType))
                        .build()
                    http.newCall(req).execute().use { resp ->
                        assertEquals("HTTP code for $code", code, resp.code)
                        assertEquals("Primary must be hit once for POST $code", 1, primaryHits.get())
                        assertEquals("Fallback MUST NOT be hit for POST $code", 0, fallbackHits.get())
                        assertEquals(expectedKind, classifyWriteFailure(RuntimeException(), resp.code))
                        if (code == 400) {
                            val dto = NetworkModule.json.decodeFromString(ApiErrorDto.serializer(), resp.body!!.string())
                            assertEquals(2, dto.row)
                            assertEquals("count", dto.field)
                        }
                    }
                }

                // Contrast: GET on 502 MUST failover to fallback CDN
                primaryHits.set(0)
                fallbackHits.set(0)
                nextStatus = 502
                val getReq = Request.Builder().url(srv1.url + "observations?externalId=ext-1").get().build()
                http.newCall(getReq).execute().use { resp ->
                    assertEquals(200, resp.code)
                    assertEquals(1, primaryHits.get())
                    assertEquals(1, fallbackHits.get())
                }
            }
        }
    }

    @Test
    fun t06_postReadTimeoutAndConnectionResetAfterWriteNeverFailoverAndClassifyAsAmbiguous() {
        val primaryHits = AtomicInteger(0)
        val fallbackHits = AtomicInteger(0)
        var mode = -1

        LocalHttpStub {
            primaryHits.incrementAndGet()
            mode to ""
        }.use { srv1 ->
            LocalHttpStub {
                fallbackHits.incrementAndGet()
                200 to """{"ok":true}"""
            }.use { srv2 ->
                val http = client(srv1.url, srv2.url)
                val jsonType = "application/json".toMediaType()

                mode = -1
                primaryHits.set(0)
                fallbackHits.set(0)
                val err1 = runCatching {
                    http.newCall(Request.Builder().url(srv1.url + "observations").post("{}".toRequestBody(jsonType)).build()).execute()
                }.exceptionOrNull()
                assertTrue("Expected timeout exception", err1 != null)
                assertEquals(1, primaryHits.get())
                assertEquals("No blind failover on POST read timeout", 0, fallbackHits.get())
                assertEquals(WriteFailureKind.AMBIGUOUS_RECONCILE, classifyWriteFailure(err1!!, null))

                mode = -2
                primaryHits.set(0)
                fallbackHits.set(0)
                val err2 = runCatching {
                    http.newCall(Request.Builder().url(srv1.url + "observations").post("{}".toRequestBody(jsonType)).build()).execute()
                }.exceptionOrNull()
                assertTrue("Expected IO/EOF exception", err2 != null)
                assertEquals(1, primaryHits.get())
                assertEquals("No blind failover on POST EOF/reset", 0, fallbackHits.get())
                assertEquals(WriteFailureKind.AMBIGUOUS_RECONCILE, classifyWriteFailure(err2!!, null))
            }
        }
    }

    @Test
    fun t06_preSendConnectRefusedAllowsFailoverToSecondaryHost() {
        val deadPort = ServerSocket(0).use { it.localPort }
        val deadUrl = "http://127.0.0.1:$deadPort/api/mobile/v1/"
        val fallbackHits = AtomicInteger(0)
        LocalHttpStub {
            fallbackHits.incrementAndGet()
            200 to """{"ok":true,"id":"srv-99","version":"v1"}"""
        }.use { srv2 ->
            val http = client(deadUrl, srv2.url)
            val jsonType = "application/json".toMediaType()
            val req = Request.Builder()
                .url(deadUrl + "observations")
                .post("""{"externalId":"ext-connect-refused"}""".toRequestBody(jsonType))
                .build()
            http.newCall(req).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals(1, fallbackHits.get())
            }
        }
    }

    @Test fun auditCyrillicBody() {
        val payload = """{"name":"Щур, ёлка, Москва 🐦"}"""
        LocalHttpStub { 200 to payload }.use { server ->
            val req = Request.Builder().url(server.url + "observations")
                .post(payload.toRequestBody("application/json".toMediaType())).build()
            OkHttpClient().newCall(req).execute().use {
                assertEquals(200, it.code)
                assertEquals(payload, it.body!!.string())
                assertEquals(payload, server.received)
            }
        }
    }
}
