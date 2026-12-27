package ru.rubirds.app.security

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AppThemeMode { LIGHT, DARK, NIGHT }

enum class TargetPriority { LIFER_FIRST, YEAR_FIRST, REGION_FIRST }

data class AppPreferences(
    val themeMode: AppThemeMode = AppThemeMode.LIGHT,
    val showLifers: Boolean = true,
    val showYearTargets: Boolean = true,
    val showRegionTargets: Boolean = true,
    val targetPriority: TargetPriority = TargetPriority.LIFER_FIRST,
    val defaultRegionCode: String = "",
    val defaultRegionName: String = "",
    val nearbyRadiusKm: Int = 30,
    val nearbyDays: Int = 30,
    val nearbySeasonMode: Boolean = false,
    val hideGpsByDefault: Boolean = false,
    val voiceBeepFeedback: Boolean = true,
    val catalogsEtag: String = "",
    val regionalStatusLoaded: Boolean = false,
    val introduced: Map<String, Set<String>> = emptyMap(),
    val hybridKeys: Set<String> = emptySet(),
    val hybridFlagsLoaded: Boolean = false,
    val lastCatalogsSyncAt: Long = 0L,
    val lastObservationsSyncIso: String = "",
    val lastObserverStatsJson: String = "",
)

class PrefsStore(context: Context) {
    private val prefs = context.getSharedPreferences("rubirds_prefs", Context.MODE_PRIVATE)
    private val _state = MutableStateFlow(read())
    val state: StateFlow<AppPreferences> = _state.asStateFlow()

    @Synchronized
    fun update(block: (AppPreferences) -> AppPreferences) {
        val next = block(_state.value)
        prefs.edit()
            .putString("themeMode", next.themeMode.name)
            .putBoolean("showLifers", next.showLifers)
            .putBoolean("showYearTargets", next.showYearTargets)
            .putBoolean("showRegionTargets", next.showRegionTargets)
            .putString("targetPriority", next.targetPriority.name)
            .putString("defaultRegionCode", next.defaultRegionCode)
            .putString("defaultRegionName", next.defaultRegionName)
            .putInt("nearbyRadiusKm", next.nearbyRadiusKm)
            .putInt("nearbyDays", next.nearbyDays)
            .putBoolean("nearbySeasonMode", next.nearbySeasonMode)
            .putBoolean("hideGpsByDefault", next.hideGpsByDefault)
            .putBoolean("voiceBeepFeedback", next.voiceBeepFeedback)
            .putString("catalogsEtag", next.catalogsEtag)
            .putBoolean("regionalStatusLoaded", next.regionalStatusLoaded)
            .putStringSet("introduced", next.introduced.map { (r, codes) -> r + ":" + codes.joinToString(",") }.toSet())
            .putStringSet("hybridKeys", next.hybridKeys)
            .putBoolean("hybridFlagsLoaded", next.hybridFlagsLoaded)
            .putLong("lastCatalogsSyncAt", next.lastCatalogsSyncAt)
            .putString("lastObservationsSyncIso", next.lastObservationsSyncIso)
            .putString("lastObserverStatsJson", next.lastObserverStatsJson)
            .apply()
        _state.value = next
    }

    private fun read(): AppPreferences {
        val theme = runCatching {
            AppThemeMode.valueOf(prefs.getString("themeMode", AppThemeMode.LIGHT.name) ?: AppThemeMode.LIGHT.name)
        }.getOrDefault(AppThemeMode.LIGHT)
        val priority = runCatching {
            TargetPriority.valueOf(prefs.getString("targetPriority", TargetPriority.LIFER_FIRST.name) ?: TargetPriority.LIFER_FIRST.name)
        }.getOrDefault(TargetPriority.LIFER_FIRST)
        return AppPreferences(
            themeMode = theme,
            showLifers = prefs.getBoolean("showLifers", true),
            showYearTargets = prefs.getBoolean("showYearTargets", true),
            showRegionTargets = prefs.getBoolean("showRegionTargets", true),
            targetPriority = priority,
            defaultRegionCode = prefs.getString("defaultRegionCode", "").orEmpty(),
            defaultRegionName = prefs.getString("defaultRegionName", "").orEmpty(),
            nearbyRadiusKm = prefs.getInt("nearbyRadiusKm", 30),
            nearbyDays = prefs.getInt("nearbyDays", 30),
            nearbySeasonMode = prefs.getBoolean("nearbySeasonMode", false),
            hideGpsByDefault = prefs.getBoolean("hideGpsByDefault", false),
            voiceBeepFeedback = prefs.getBoolean("voiceBeepFeedback", true),
            catalogsEtag = prefs.getString("catalogsEtag", "").orEmpty(),
            regionalStatusLoaded = prefs.getBoolean("regionalStatusLoaded", false),
            introduced = prefs.getStringSet("introduced", emptySet()).orEmpty().associate {
                it.substringBefore(':') to it.substringAfter(':').split(',').toSet()
            },
            hybridKeys = prefs.getStringSet("hybridKeys", emptySet()).orEmpty().toSet(),
            hybridFlagsLoaded = prefs.getBoolean("hybridFlagsLoaded", false),
            lastCatalogsSyncAt = prefs.getLong("lastCatalogsSyncAt", 0L),
            lastObservationsSyncIso = prefs.getString("lastObservationsSyncIso", "").orEmpty(),
            lastObserverStatsJson = prefs.getString("lastObserverStatsJson", "").orEmpty(),
        )
    }
}
