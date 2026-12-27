package ru.rubirds.app.security

import android.content.Context
import android.content.SharedPreferences
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import okhttp3.Credentials
import java.nio.charset.StandardCharsets

data class UserSession(
    val login: String,
    val observerCode: String,
    val observerName: String,
    val isOrnithologist: Boolean,
    val isAdmin: Boolean,
    val canWrite: Boolean,
)

class SessionStore internal constructor(private val prefs: SharedPreferences) {

    constructor(context: Context) : this(
        EncryptedSharedPreferences.create(
            context,
            FILE_NAME,
            MasterKey.Builder(context)
                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                .build(),
            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
        )
    )

    private val sessionTokenCounter = java.util.concurrent.atomic.AtomicLong(1L)
    @Volatile
    private var _sessionToken: Long = if (prefs.getString(KEY_LOGIN, "").orEmpty().isNotBlank()) sessionTokenCounter.incrementAndGet() else 0L

    private val _session = MutableStateFlow(readSession())
    val session: StateFlow<UserSession?> = _session.asStateFlow()

    fun currentSessionToken(): Long = _sessionToken

    fun hasCredentials(): Boolean {
        val u = prefs.getString(KEY_LOGIN, "").orEmpty()
        val p = prefs.getString(KEY_PASSWORD, "").orEmpty()
        return u.isNotBlank() && p.isNotEmpty()
    }

    fun getBasicAuthHeader(): String? {
        val u = prefs.getString(KEY_LOGIN, "").orEmpty()
        val p = prefs.getString(KEY_PASSWORD, "").orEmpty()
        if (u.isBlank() || p.isEmpty()) return null
        return Credentials.basic(u, p, StandardCharsets.UTF_8)
    }

    // Active field cards have no card_edit_sessions row. Keep the uncommitted
    // editor separately in the encrypted store and clear it on sign-out.
    fun readFieldDraft(owner: String, card: String, row: String): String {
        if (owner.isBlank() || owner != currentLogin()) return ""
        return prefs.getString("field:$owner:$card:$row", "").orEmpty()
    }

    fun writeFieldDraft(owner: String, card: String, row: String, json: String) {
        if (owner.isBlank() || owner != currentLogin()) return
        val key = "field:$owner:$card:$row"
        val editor = prefs.edit()
        if (json.isBlank()) editor.remove(key) else editor.putString(key, json)
        editor.apply()
    }

    fun currentLogin(): String = prefs.getString(KEY_LOGIN, "").orEmpty()

    fun saveAuthenticatedSession(
        login: String,
        password: String,
        observerCode: String,
        observerName: String,
        isOrnithologist: Boolean,
        isAdmin: Boolean,
        canWrite: Boolean,
    ) {
        prefs.edit()
            .putString(KEY_LOGIN, login.trim())
            .putString(KEY_PASSWORD, password)
            .putString(KEY_OBS_CODE, observerCode.trim())
            .putString(KEY_OBS_NAME, observerName.trim())
            .putBoolean(KEY_ORNITH, isOrnithologist)
            .putBoolean(KEY_ADMIN, isAdmin)
            .putBoolean(KEY_CAN_WRITE, canWrite)
            .apply()
        _sessionToken = sessionTokenCounter.incrementAndGet()
        _session.value = readSession()
    }

    fun acceptsObserver(code: String): Boolean {
        val owner = prefs.getString(KEY_OBS_CODE, "").orEmpty()
        return code.isNotBlank() && (owner.isBlank() || owner == code.trim())
    }

    fun clear() {
        // Retain the owner of the offline journal across sign-outs.
        val owner = prefs.getString(KEY_OBS_CODE, "")
        prefs.edit().clear().putString(KEY_OBS_CODE, owner).apply()
        _sessionToken = sessionTokenCounter.incrementAndGet()
        _session.value = null
    }

    private fun readSession(): UserSession? {
        val login = prefs.getString(KEY_LOGIN, "").orEmpty()
        val pw = prefs.getString(KEY_PASSWORD, "").orEmpty()
        if (login.isBlank() || pw.isEmpty()) return null
        return UserSession(
            login = login,
            observerCode = prefs.getString(KEY_OBS_CODE, "").orEmpty(),
            observerName = prefs.getString(KEY_OBS_NAME, "").orEmpty(),
            isOrnithologist = prefs.getBoolean(KEY_ORNITH, false),
            isAdmin = prefs.getBoolean(KEY_ADMIN, false),
            canWrite = prefs.getBoolean(KEY_CAN_WRITE, true),
        )
    }

    private companion object {
        const val FILE_NAME = "rubirds_secure_session"
        const val KEY_LOGIN = "login"
        const val KEY_PASSWORD = "password"
        const val KEY_OBS_CODE = "observer_code"
        const val KEY_OBS_NAME = "observer_name"
        const val KEY_ORNITH = "is_ornith"
        const val KEY_ADMIN = "is_admin"
        const val KEY_CAN_WRITE = "can_write"
    }
}
