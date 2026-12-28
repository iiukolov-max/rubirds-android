import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Test
import ru.rubirds.app.data.remote.ApiFailoverInterceptor
import java.io.IOException

class ApiFailoverTest {

    private fun fakeResponse(req: Request, code: Int, body: String): Response =
        Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("HTTP $code")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()

    @Test
    fun buildsOrderedCandidatesForCoreAndAnalyticsEndpoints() {
        val interceptor = ApiFailoverInterceptor(
            primaryBaseUrl = "https://www.ru-birds.ru/api/mobile/v1/",
            cdnGatewayBaseUrl = "https://database2.ru-birds.ru/api/mobile/v1/",
            cdnDirect1cBaseUrl = "https://database2.ru-birds.ru/hs/mobile/v1/",
        )

        val obsCandidates = interceptor.candidateUrlsFor("https://www.ru-birds.ru/api/mobile/v1/observations?limit=50".toHttpUrl())
        assertEquals(
            listOf(
                "https://www.ru-birds.ru/api/mobile/v1/observations?limit=50",
                "https://database2.ru-birds.ru/api/mobile/v1/observations?limit=50",
                "https://database2.ru-birds.ru/hs/mobile/v1/observations?limit=50",
            ),
            obsCandidates.map { it.toString() },
        )

        val nearbyCandidates = interceptor.candidateUrlsFor("https://www.ru-birds.ru/api/mobile/v1/nearby?lat=55.7&lon=37.6".toHttpUrl())
        assertEquals(
            listOf(
                "https://www.ru-birds.ru/api/mobile/v1/nearby?lat=55.7&lon=37.6",
                "https://database2.ru-birds.ru/api/mobile/v1/nearby?lat=55.7&lon=37.6",
            ),
            nearbyCandidates.map { it.toString() },
        )

        val otherUrl = "https://tile.openstreetmap.org/10/1/2.png".toHttpUrl()
        assertEquals(listOf(otherUrl), interceptor.candidateUrlsFor(otherUrl))
    }

    @Test
    fun failsoverPostWithBodyAndAuthAndSticksToCdnUntilExpiry() {
        var clock = 1_000L
        val seenCalls = mutableListOf<Triple<String, String?, String>>()
        var primaryBlocked = true

        val failover = ApiFailoverInterceptor(
            primaryBaseUrl = "https://www.ru-birds.ru/api/mobile/v1/",
            cdnGatewayBaseUrl = "https://database2.ru-birds.ru/api/mobile/v1/",
            cdnDirect1cBaseUrl = "https://database2.ru-birds.ru/hs/mobile/v1/",
            stickyDurationMs = 600_000L,
            nowMs = { clock },
        )

        val transport = Interceptor { chain ->
            val req = chain.request()
            val bodyText = req.body?.let { rb ->
                val buf = Buffer()
                rb.writeTo(buf)
                buf.readUtf8()
            }.orEmpty()
            seenCalls += Triple(req.url.toString(), req.header("Authorization"), bodyText)

            if (req.url.host == "www.ru-birds.ru" && primaryBlocked) {
                throw java.net.ConnectException("Failed to connect to www.ru-birds.ru")
            }
            fakeResponse(req, 200, """{"ok":true}""")
        }

        val client = OkHttpClient.Builder()
            .addInterceptor(failover)
            .addInterceptor(transport)
            .build()

        // 1. POST /observations when www.ru-birds.ru is blocked -> retries on database2.ru-birds.ru/api/mobile/v1/observations
        val postReq = Request.Builder()
            .url("https://www.ru-birds.ru/api/mobile/v1/observations")
            .header("Authorization", "Basic dXNlcjpwYXNz")
            .post("""{"externalId":"ABC1234567"}""".toRequestBody("application/json".toMediaType()))
            .build()
        client.newCall(postReq).execute().use { resp ->
            assertEquals(200, resp.code)
        }
        assertEquals(2, seenCalls.size)
        assertEquals("https://www.ru-birds.ru/api/mobile/v1/observations", seenCalls[0].first)
        assertEquals("https://database2.ru-birds.ru/api/mobile/v1/observations", seenCalls[1].first)
        assertEquals("Basic dXNlcjpwYXNz", seenCalls[1].second)
        assertEquals("""{"externalId":"ABC1234567"}""", seenCalls[1].third)

        // 2. Next request (/nearby) goes straight to Yandex CDN (sticky, no wait on blocked primary)
        seenCalls.clear()
        val nearbyReq = Request.Builder()
            .url("https://www.ru-birds.ru/api/mobile/v1/nearby?lat=55.7&lon=37.6")
            .header("Authorization", "Basic dXNlcjpwYXNz")
            .get()
            .build()
        client.newCall(nearbyReq).execute().use { resp ->
            assertEquals(200, resp.code)
        }
        assertEquals(1, seenCalls.size)
        assertEquals("https://database2.ru-birds.ru/api/mobile/v1/nearby?lat=55.7&lon=37.6", seenCalls[0].first)

        // 3. After sticky expiry and primary recovery, returns to www.ru-birds.ru
        seenCalls.clear()
        primaryBlocked = false
        clock += 600_001L
        client.newCall(nearbyReq).execute().use { resp ->
            assertEquals(200, resp.code)
        }
        assertEquals(1, seenCalls.size)
        assertEquals("https://www.ru-birds.ru/api/mobile/v1/nearby?lat=55.7&lon=37.6", seenCalls[0].first)
    }

    @Test
    fun fallsBackToDirect1cOnCdnGateway503AndDoesNotRetry401Or409() {
        val seenUrls = mutableListOf<String>()
        val failover = ApiFailoverInterceptor(
            primaryBaseUrl = "https://www.ru-birds.ru/api/mobile/v1/",
            cdnGatewayBaseUrl = "https://database2.ru-birds.ru/api/mobile/v1/",
            cdnDirect1cBaseUrl = "https://database2.ru-birds.ru/hs/mobile/v1/",
        )

        val transport = Interceptor { chain ->
            val req = chain.request()
            seenUrls += req.url.toString()
            when {
                req.url.encodedPath.endsWith("/me") && req.url.host == "www.ru-birds.ru" ->
                    fakeResponse(req, 401, """{"ok":false}""")
                req.url.host == "www.ru-birds.ru" ->
                    throw IOException("timeout")
                req.url.encodedPath.startsWith("/api/mobile/v1/") ->
                    fakeResponse(req, 503, """{"ok":false}""")
                else ->
                    fakeResponse(req, 200, """{"ok":true}""")
            }
        }

        val client = OkHttpClient.Builder()
            .addInterceptor(failover)
            .addInterceptor(transport)
            .build()

        // 401 on primary must NOT failover
        client.newCall(Request.Builder().url("https://www.ru-birds.ru/api/mobile/v1/me").get().build()).execute().use {
            assertEquals(401, it.code)
        }
        assertEquals(listOf("https://www.ru-birds.ru/api/mobile/v1/me"), seenUrls)

        // Primary ConnectException + CDN gateway 503 on GET /observations -> falls back to /hs/mobile/v1/observations
        seenUrls.clear()
        val getReq = Request.Builder()
            .url("https://www.ru-birds.ru/api/mobile/v1/observations?limit=50")
            .get()
            .build()
        client.newCall(getReq).execute().use {
            assertEquals(200, it.code)
        }
        assertEquals(
            listOf(
                "https://www.ru-birds.ru/api/mobile/v1/observations?limit=50",
                "https://database2.ru-birds.ru/api/mobile/v1/observations?limit=50",
                "https://database2.ru-birds.ru/hs/mobile/v1/observations?limit=50",
            ),
            seenUrls,
        )
    }
}
