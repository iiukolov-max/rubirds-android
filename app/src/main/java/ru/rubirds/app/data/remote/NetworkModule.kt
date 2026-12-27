package ru.rubirds.app.data.remote

import com.jakewharton.retrofit2.converter.kotlinx.serialization.asConverterFactory
import kotlinx.serialization.json.Json
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import retrofit2.Retrofit
import ru.rubirds.app.BuildConfig
import ru.rubirds.app.data.remote.dto.ApiErrorDto
import ru.rubirds.app.security.SessionStore
import java.util.concurrent.TimeUnit

object NetworkModule {
    val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
        coerceInputValues = true
    }

    fun createOkHttp(sessionStore: SessionStore): OkHttpClient {
        val authInterceptor = Interceptor { chain ->
            val req = chain.request()
            if (req.header("Authorization") != null) {
                chain.proceed(req)
            } else {
                val hdr = sessionStore.getBasicAuthHeader()
                val next = if (hdr != null) {
                    req.newBuilder().header("Authorization", hdr).build()
                } else {
                    req
                }
                chain.proceed(next)
            }
        }
        val failoverInterceptor = ApiFailoverInterceptor(
            primaryBaseUrl = BuildConfig.API_BASE_URL,
            cdnGatewayBaseUrl = BuildConfig.API_FALLBACK_URL,
            cdnDirect1cBaseUrl = BuildConfig.ONEC_FALLBACK_URL,
        )
        return OkHttpClient.Builder()
            .addInterceptor(authInterceptor)
            .addInterceptor(failoverInterceptor)
            .followRedirects(false)
            .followSslRedirects(false)
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(75, TimeUnit.SECONDS)
            .writeTimeout(35, TimeUnit.SECONDS)
            .build()
    }

    fun createApi(client: OkHttpClient): RuBirdsApi {
        val contentType = "application/json".toMediaType()
        return Retrofit.Builder()
            .baseUrl(BuildConfig.API_BASE_URL)
            .client(client)
            .addConverterFactory(json.asConverterFactory(contentType))
            .build()
            .create(RuBirdsApi::class.java)
    }

    fun parseErrorMessage(raw: String?, fallback: String): String {
        if (raw.isNullOrBlank()) return fallback
        return runCatching {
            val dto = json.decodeFromString<ApiErrorDto>(raw)
            dto.error.ifBlank { fallback }
        }.getOrDefault(fallback)
    }
}
