import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import ru.rubirds.app.data.remote.ApiFailoverInterceptor
import ru.rubirds.app.data.remote.ApiOperationSafety
import java.io.EOFException
import java.net.ConnectException
import java.net.SocketTimeoutException

class StageCSafeSyncTest {

    private fun fakeResponse(req: Request, code: Int, body: String): Response =
        Response.Builder()
            .request(req)
            .protocol(Protocol.HTTP_1_1)
            .code(code)
            .message("HTTP $code")
            .body(body.toResponseBody("application/json".toMediaType()))
            .build()

    private fun newInterceptor() = ApiFailoverInterceptor(
        primaryBaseUrl = "https://www.ru-birds.ru/api/mobile/v1/",
        cdnGatewayBaseUrl = "https://database2.ru-birds.ru/api/mobile/v1/",
        cdnDirect1cBaseUrl = "https://database2.ru-birds.ru/hs/mobile/v1/",
    )

    @Test
    fun t11_postReadTimeoutAndEofAnd504DoNotBlindlyFailoverToSecondHost() {
        // Read timeout after POST observations must NOT replay to CDN
        val seen1 = mutableListOf<String>()
        val client1 = OkHttpClient.Builder()
            .addInterceptor(newInterceptor())
            .addInterceptor(Interceptor { chain ->
                seen1 += chain.request().url.toString()
                throw SocketTimeoutException("read timed out")
            })
            .build()
        val postReq = Request.Builder()
            .url("https://www.ru-birds.ru/api/mobile/v1/observations")
            .post("""{"externalId":"EXT1"}""".toRequestBody("application/json".toMediaType()))
            .build()
        try {
            client1.newCall(postReq).execute()
            fail("Expected SocketTimeoutException")
        } catch (_: SocketTimeoutException) {
            // expected
        }
        assertEquals(listOf("https://www.ru-birds.ru/api/mobile/v1/observations"), seen1)

        // EOFException after POST mark-delete must NOT replay to CDN
        val seen2 = mutableListOf<String>()
        val client2 = OkHttpClient.Builder()
            .addInterceptor(newInterceptor())
            .addInterceptor(Interceptor { chain ->
                seen2 += chain.request().url.toString()
                throw EOFException("unexpected end of stream")
            })
            .build()
        val delReq = Request.Builder()
            .url("https://www.ru-birds.ru/api/mobile/v1/observations/mark-delete")
            .post("""{"id":"srv-1"}""".toRequestBody("application/json".toMediaType()))
            .build()
        try {
            client2.newCall(delReq).execute()
            fail("Expected EOFException")
        } catch (_: EOFException) {
            // expected
        }
        assertEquals(listOf("https://www.ru-birds.ru/api/mobile/v1/observations/mark-delete"), seen2)

        // HTTP 504 on POST must NOT blindly replay to CDN
        val seen3 = mutableListOf<String>()
        val client3 = OkHttpClient.Builder()
            .addInterceptor(newInterceptor())
            .addInterceptor(Interceptor { chain ->
                seen3 += chain.request().url.toString()
                fakeResponse(chain.request(), 504, """{"ok":false}""")
            })
            .build()
        client3.newCall(postReq).execute().use { resp ->
            assertEquals(504, resp.code)
        }
        assertEquals(listOf("https://www.ru-birds.ru/api/mobile/v1/observations"), seen3)
    }

    @Test
    fun t11_getReadTimeoutAndPostConnectFailureStillFailoverToTrustedCdn() {
        val interceptor = newInterceptor()
        assertEquals(
            ApiOperationSafety.READ_IDEMPOTENT,
            interceptor.classify(Request.Builder().url("https://www.ru-birds.ru/api/mobile/v1/observations").get().build()),
        )
        assertEquals(
            ApiOperationSafety.WRITE_STRICT,
            interceptor.classify(
                Request.Builder()
                    .url("https://www.ru-birds.ru/api/mobile/v1/observations")
                    .post("{}".toRequestBody("application/json".toMediaType()))
                    .build()
            ),
        )
        assertTrue(interceptor.canFailoverOnException(ApiOperationSafety.READ_IDEMPOTENT, SocketTimeoutException("read timed out")))
        assertFalse(interceptor.canFailoverOnException(ApiOperationSafety.WRITE_STRICT, SocketTimeoutException("read timed out")))
        assertTrue(interceptor.canFailoverOnException(ApiOperationSafety.WRITE_STRICT, ConnectException("Failed to connect")))
        assertTrue(interceptor.canFailoverOnException(ApiOperationSafety.WRITE_STRICT, SocketTimeoutException("connect timed out")))
    }

    @Test
    fun neverDowngradesHttpsApiToPlainHttpFallback() {
        val unsafeFallback = ApiFailoverInterceptor(
            primaryBaseUrl = "https://www.ru-birds.ru/api/mobile/v1/",
            cdnGatewayBaseUrl = "http://evil.example.com/api/mobile/v1/",
            cdnDirect1cBaseUrl = "http://evil.example.com/hs/mobile/v1/",
        )
        val candidates = unsafeFallback.candidateUrlsFor("https://www.ru-birds.ru/api/mobile/v1/observations".toHttpUrl())
        assertEquals(listOf("https://www.ru-birds.ru/api/mobile/v1/observations"), candidates.map { it.toString() })
    }
}
