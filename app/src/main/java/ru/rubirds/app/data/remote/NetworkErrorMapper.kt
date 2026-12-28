package ru.rubirds.app.data.remote

import android.util.Log
import kotlinx.serialization.SerializationException
import retrofit2.HttpException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException

/**
 * Translates low-level network/serialization/runtime exceptions into concise,
 * user-facing Russian messages without leaking Java class names or stack traces.
 */
object NetworkErrorMapper {
    const val MSG_NO_NETWORK = "Нет подключения к интернету"
    const val MSG_SERVER_UNAVAILABLE = "Сервер временно недоступен"
    const val MSG_AUTH_REQUIRED = "Необходимо повторно войти"
    const val MSG_BAD_RESPONSE = "Не удалось обработать ответ сервера"
    const val MSG_INTERNAL = "Не удалось обновить данные"

    fun toUserMessage(err: Throwable?, fallback: String = MSG_INTERNAL): String {
        if (err == null) return fallback
        val chain = generateSequence(err) { it.cause }.take(6).toList()

        // 1. Explicit HTTP status codes
        chain.firstNotNullOfOrNull { it as? HttpException }?.let { http ->
            return when (http.code()) {
                401, 403 -> MSG_AUTH_REQUIRED
                in 500..599, 408, 429 -> MSG_SERVER_UNAVAILABLE
                else -> MSG_INTERNAL
            }
        }

        // 2. Serialization / response format errors
        if (chain.any { it is SerializationException }) {
            return MSG_BAD_RESPONSE
        }

        // 3. No internet / DNS / unreachable host
        if (chain.any {
                it is UnknownHostException ||
                    it is NoRouteToHostException ||
                    it is ConnectException ||
                    it is SocketException
            }
        ) {
            return MSG_NO_NETWORK
        }

        // 4. Timeouts / TLS / other I/O failures (server temporarily unavailable)
        if (chain.any {
                it is SocketTimeoutException ||
                    it is InterruptedIOException ||
                    it is SSLException ||
                    it is IOException
            }
        ) {
            return MSG_SERVER_UNAVAILABLE
        }

        // 5. Controlled Russian domain/server messages raised by repository (e.g. HTTP 401/500 messages)
        val raw = err.message?.trim().orEmpty()
        if (raw.isNotEmpty() && isSafeLocalizedMessage(raw)) {
            if (raw.contains("401") || raw.contains("403") || raw.contains("авториз", ignoreCase = true)) {
                return MSG_AUTH_REQUIRED
            }
            if (raw.contains("500") || raw.contains("502") || raw.contains("503") || raw.contains("504") ||
                raw.contains("HTTP 5", ignoreCase = true)
            ) {
                return MSG_SERVER_UNAVAILABLE
            }
            if (raw.contains("нет связи", ignoreCase = true) || raw.contains("нет сети", ignoreCase = true)) {
                return MSG_NO_NETWORK
            }
        }

        // 6. Never leak Java exceptions (ClassCastException, NullPointerException, etc.)
        return fallback
    }

    private fun isSafeLocalizedMessage(msg: String): Boolean {
        val hasCyrillic = msg.any { it in '\u0400'..'\u04FF' }
        val looksTechnical = msg.contains("java.") ||
            msg.contains("kotlin.") ||
            msg.contains("retrofit2.") ||
            msg.contains("okhttp3.") ||
            msg.contains("kotlinx.") ||
            msg.contains("Exception") ||
            msg.contains("Error:") ||
            msg.contains("cannot be cast")
        return hasCyrillic && !looksTechnical
    }

    fun logDiagnostic(tag: String, operation: String, err: Throwable) {
        runCatching {
            Log.e(tag, "Operation '$operation' failed: ${err.javaClass.name}", err)
        }
    }
}
