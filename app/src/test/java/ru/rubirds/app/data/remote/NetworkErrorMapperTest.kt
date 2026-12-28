package ru.rubirds.app.data.remote

import kotlinx.serialization.SerializationException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test
import retrofit2.HttpException
import retrofit2.Response
import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class NetworkErrorMapperTest {

    @Test
    fun mapsOfflineErrorsToNoNetwork() {
        assertEquals(NetworkErrorMapper.MSG_NO_NETWORK, NetworkErrorMapper.toUserMessage(UnknownHostException("www.ru-birds.ru")))
        assertEquals(NetworkErrorMapper.MSG_NO_NETWORK, NetworkErrorMapper.toUserMessage(ConnectException("Failed to connect")))
        assertEquals(NetworkErrorMapper.MSG_NO_NETWORK, NetworkErrorMapper.toUserMessage(NoRouteToHostException("No route")))
    }

    @Test
    fun mapsServerAndTimeoutErrorsToServerUnavailable() {
        val http502 = HttpException(Response.error<String>(502, "bad gateway".toResponseBody("text/plain".toMediaType())))
        val http503 = HttpException(Response.error<String>(503, "unavailable".toResponseBody("text/plain".toMediaType())))
        assertEquals(NetworkErrorMapper.MSG_SERVER_UNAVAILABLE, NetworkErrorMapper.toUserMessage(http502))
        assertEquals(NetworkErrorMapper.MSG_SERVER_UNAVAILABLE, NetworkErrorMapper.toUserMessage(http503))
        assertEquals(NetworkErrorMapper.MSG_SERVER_UNAVAILABLE, NetworkErrorMapper.toUserMessage(SocketTimeoutException("timeout")))
        assertEquals(NetworkErrorMapper.MSG_SERVER_UNAVAILABLE, NetworkErrorMapper.toUserMessage(IOException("reset by peer")))
    }

    @Test
    fun mapsAuthErrorsToReauthRequired() {
        val http401 = HttpException(Response.error<String>(401, "unauth".toResponseBody("text/plain".toMediaType())))
        val http403 = HttpException(Response.error<String>(403, "forbidden".toResponseBody("text/plain".toMediaType())))
        assertEquals(NetworkErrorMapper.MSG_AUTH_REQUIRED, NetworkErrorMapper.toUserMessage(http401))
        assertEquals(NetworkErrorMapper.MSG_AUTH_REQUIRED, NetworkErrorMapper.toUserMessage(http403))
    }

    @Test
    fun mapsSerializationErrorsToBadResponse() {
        assertEquals(
            NetworkErrorMapper.MSG_BAD_RESPONSE,
            NetworkErrorMapper.toUserMessage(SerializationException("Unexpected JSON token")),
        )
    }

    @Test
    fun neverLeaksRawJavaExceptionsToUser() {
        val r8Cast = ClassCastException("java.lang.Class cannot be cast to java.lang.reflect.ParameterizedType")
        val msg = NetworkErrorMapper.toUserMessage(r8Cast)
        assertEquals(NetworkErrorMapper.MSG_INTERNAL, msg)
        assertFalse(msg.contains("java.lang"))
        assertFalse(msg.contains("ParameterizedType"))
        assertFalse(msg.contains("ClassCastException"))
    }
}
