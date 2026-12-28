package ru.rubirds.app.data.repository

import ru.rubirds.app.data.local.CardEntity
import ru.rubirds.app.data.local.CardLifecycle
import ru.rubirds.app.data.local.CardSyncState
import ru.rubirds.app.data.local.ObservationEntity
import java.time.LocalDate
import kotlin.math.abs

internal fun canFinishOrUploadCard(observationsCount: Int): Boolean = observationsCount > 0

internal fun shouldDiscardEmptyLocalDraft(
    observationsCount: Int,
    trackPointsCount: Int,
    serverId: String,
    number: String,
    isRecordingTrack: Boolean,
): Boolean =
    observationsCount == 0 &&
        trackPointsCount == 0 &&
        serverId.isBlank() &&
        number.isBlank() &&
        !isRecordingTrack

/**
 * Parses the calendar day (YYYY-MM-DD) from card.dateIso.
 * Returns null if the date string is blank or invalid.
 */
internal fun parseCardCalendarDay(dateIso: String): LocalDate? {
    val head = dateIso.trim().take(10)
    if (head.length < 10) return null
    return runCatching { LocalDate.parse(head) }.getOrNull()
}

/**
 * C2: One card = one calendar day. Returns true only when card's calendar day
 * equals [today] (invalid, past, or future dates return false).
 */
internal fun isCardForToday(dateIso: String, today: LocalDate = LocalDate.now()): Boolean =
    parseCardCalendarDay(dateIso) == today

enum class CardOperation {
    FIELD_ADD_SPECIES,
    RETROSPECTIVE_ADD_SPECIES,
    EDIT_OBSERVATION,
    DELETE_OBSERVATION,
    USE_LIVE_GPS,
    VOICE_INPUT,
    RECORD_TRACK,
    FINISH_CARD,
    UPLOAD_CARD,
    EDIT_CARD_METADATA,
    MARK_DELETE,
}

sealed class PolicyResult {
    object Allowed : PolicyResult()
    data class Denied(val reason: String) : PolicyResult()
    val isAllowed: Boolean get() = this is Allowed
}

/** R03: explicit provenance of coordinates passed into domain/repository layer. */
enum class CoordinateSource {
    LIVE_GPS,
    CACHED_GPS,
    EXPLICIT_TODAY_GPS,
    MANUAL_MAP,
    COPIED_OBSERVATION,
    REUSED_CARD_POINT,
    UNKNOWN,
}

sealed class AddObservationResult {
    data class Added(val obs: ObservationEntity) : AddObservationResult()
    data class Denied(val reason: String) : AddObservationResult()
}

object CardPolicy {
    val HISTORICAL_ALLOWED_SOURCES = setOf(
        CoordinateSource.MANUAL_MAP,
        CoordinateSource.COPIED_OBSERVATION,
        CoordinateSource.REUSED_CARD_POINT,
    )

    /**
     * R02 + R03 + R15: for a completed/historical card, new observations MUST have an explicit
     * valid finite coordinate pair from an allowed historical source (never auto/cached GPS or unknown).
     * For a completed card of today's calendar day, explicit user-initiated GPS ([CoordinateSource.EXPLICIT_TODAY_GPS])
     * is allowed only when [allowExplicitTodayGps] is true.
     * For COPIED_OBSERVATION, a non-blank source observation ID is mandatory.
     */
    fun validateHistoricalCoordinates(
        lat: Double?,
        lon: Double?,
        source: CoordinateSource,
        copiedFromObsId: String? = null,
        allowExplicitTodayGps: Boolean = false,
    ): PolicyResult {
        if (source == CoordinateSource.LIVE_GPS || source == CoordinateSource.CACHED_GPS) {
            return PolicyResult.Denied("Карточка завершена. Укажите место наблюдения вручную")
        }
        if (source == CoordinateSource.EXPLICIT_TODAY_GPS) {
            if (!allowExplicitTodayGps) {
                return PolicyResult.Denied("Укажите место наблюдения на карте")
            }
            if (!isValidCoordinatePair(lat, lon)) {
                return PolicyResult.Denied("Укажите место наблюдения")
            }
            return PolicyResult.Allowed
        }
        if (source !in HISTORICAL_ALLOWED_SOURCES) {
            return PolicyResult.Denied("Укажите место наблюдения")
        }
        if (source == CoordinateSource.COPIED_OBSERVATION && copiedFromObsId.isNullOrBlank()) {
            return PolicyResult.Denied("Не указана исходная встреча для копирования координат.")
        }
        if (!isValidCoordinatePair(lat, lon)) {
            return PolicyResult.Denied("Укажите место наблюдения")
        }
        return PolicyResult.Allowed
    }

    /**
     * Explicit user-initiated GPS lookup (without auto-fill) is allowed only for cards of today's
     * calendar day (both active and completed). Past-day cards remain strictly restricted from GPS.
     */
    fun canUseExplicitCurrentGps(card: CardEntity, today: LocalDate = LocalDate.now()): Boolean =
        !card.deletionMark &&
            card.syncState != CardSyncState.PENDING_DELETE.name &&
            card.conflictJson.isBlank() &&
            isCardForToday(card.dateIso, today)
    fun isExplicitlyCompleted(card: CardEntity): Boolean =
        card.lifecycle == CardLifecycle.COMPLETED.name ||
            card.syncState in setOf(
                CardSyncState.FINISHED.name,
                CardSyncState.PENDING_UPLOAD.name,
                CardSyncState.NEEDS_RECONCILIATION.name,
                CardSyncState.SYNCED.name,
                CardSyncState.PENDING_DELETE.name,
            ) ||
            card.serverId.isNotBlank() ||
            card.number.isNotBlank() ||
            card.posted ||
            card.deletionMark

    fun isActiveFieldCard(card: CardEntity, today: LocalDate = LocalDate.now()): Boolean =
        !card.deletionMark &&
            card.conflictJson.isBlank() &&
            !isExplicitlyCompleted(card) &&
            isCardForToday(card.dateIso, today)

    fun isCompletedCard(card: CardEntity, today: LocalDate = LocalDate.now()): Boolean =
        !isActiveFieldCard(card, today)

    fun check(
        card: CardEntity,
        op: CardOperation,
        today: LocalDate = LocalDate.now(),
        observationsCount: Int = 1,
    ): PolicyResult {
        if (card.deletionMark || card.syncState == CardSyncState.PENDING_DELETE.name) {
            return PolicyResult.Denied("Карточка помечена на удаление.")
        }
        if (card.conflictJson.isNotBlank()) {
            val msg = if (op == CardOperation.MARK_DELETE) {
                "Сначала разрешите конфликт версий"
            } else {
                "У карточки есть неразрешённый конфликт версий."
            }
            return PolicyResult.Denied(msg)
        }
        val activeToday = isActiveFieldCard(card, today)
        return when (op) {
            CardOperation.FIELD_ADD_SPECIES,
            CardOperation.USE_LIVE_GPS,
            CardOperation.VOICE_INPUT,
            CardOperation.RECORD_TRACK -> {
                when {
                    activeToday -> PolicyResult.Allowed
                    !isExplicitlyCompleted(card) && !isCardForToday(card.dateIso, today) ->
                        PolicyResult.Denied("Начался новый день. Создайте новую карточку.")
                    else -> PolicyResult.Denied("Карточка завершена. Укажите место наблюдения вручную")
                }
            }
            CardOperation.RETROSPECTIVE_ADD_SPECIES,
            CardOperation.EDIT_OBSERVATION,
            CardOperation.EDIT_CARD_METADATA -> PolicyResult.Allowed
            CardOperation.DELETE_OBSERVATION -> {
                if (!activeToday && observationsCount <= 1) {
                    PolicyResult.Denied("Нельзя удалить последнюю строку завершённой карточки. Удалите карточку целиком.")
                } else {
                    PolicyResult.Allowed
                }
            }
            CardOperation.FINISH_CARD -> {
                when {
                    isExplicitlyCompleted(card) ->
                        PolicyResult.Denied("Карточка уже завершена.")
                    !canFinishOrUploadCard(observationsCount) ->
                        PolicyResult.Denied("Добавьте хотя бы один вид перед завершением карточки.")
                    else -> PolicyResult.Allowed
                }
            }
            CardOperation.UPLOAD_CARD -> {
                when {
                    card.syncState == CardSyncState.NEEDS_RECONCILIATION.name ->
                        PolicyResult.Denied("Требуется сверка отправки перед повторной выгрузкой.")
                    card.syncState == CardSyncState.PENDING_UPLOAD.name ->
                        PolicyResult.Denied("Карточка уже находится в очереди отправки.")
                    !canFinishOrUploadCard(observationsCount) ->
                        PolicyResult.Denied("Добавьте хотя бы один вид перед отправкой карточки.")
                    else -> PolicyResult.Allowed
                }
            }
            CardOperation.MARK_DELETE -> PolicyResult.Allowed
        }
    }
}

/**
 * C2: Field input (adding species, incrementing counts, recording track, voice dictation)
 * is allowed only for a non-deleted active local draft created for today's calendar day.
 */
internal fun canContinueFieldInput(
    card: CardEntity,
    today: LocalDate = LocalDate.now(),
): Boolean = CardPolicy.isActiveFieldCard(card, today)

/**
 * B3: Sanitizes user-initiated card metadata edits so protected fields
 * (date, server/sync identifiers, and accounting metadata on completed cards) cannot be overwritten.
 */
internal fun sanitizeUserCardUpdate(
    current: CardEntity,
    proposed: CardEntity,
    today: LocalDate = LocalDate.now(),
): CardEntity {
    val activeToday = CardPolicy.isActiveFieldCard(current, today)
    return if (activeToday) {
        current.copy(
            regionCode = proposed.regionCode,
            biotopeCode = proposed.biotopeCode,
            weatherCode = proposed.weatherCode,
            route = proposed.route,
            comment = proposed.comment,
            routeLengthKm = proposed.routeLengthKm,
            temperature = proposed.temperature,
            fullList = proposed.fullList,
            hideGps = proposed.hideGps,
            noGbif = proposed.noGbif,
            useTrack = proposed.useTrack,
            feeder = proposed.feeder,
            observersCsv = proposed.observersCsv,
        )
    } else {
        // Completed card: date, region, route, routeLengthKm, useTrack, observersCsv are protected from ordinary editor (Task 01)
        current.copy(
            biotopeCode = proposed.biotopeCode,
            weatherCode = proposed.weatherCode,
            comment = proposed.comment,
            temperature = proposed.temperature,
            fullList = proposed.fullList,
            hideGps = proposed.hideGps,
            noGbif = proposed.noGbif,
            feeder = proposed.feeder,
        )
    }
}

internal fun isValidCoordinatePair(lat: Double?, lon: Double?): Boolean {
    if (lat == null || lon == null) return false
    if (!lat.isFinite() || !lon.isFinite()) return false
    return lat in -90.0..90.0 && lon in -180.0..180.0
}

/**
 * C3: Checks whether any meaningful content field of [CardEntity] changed.
 * Ignores sync metadata and floating-point formatting noise.
 */
internal fun hasCardContentChanges(before: CardEntity, after: CardEntity): Boolean {
    if (before.dateIso != after.dateIso) return true
    if (before.regionCode != after.regionCode) return true
    if (before.biotopeCode != after.biotopeCode) return true
    if (before.weatherCode != after.weatherCode) return true
    if (before.route != after.route) return true
    if (before.comment != after.comment) return true
    if (before.fullList != after.fullList) return true
    if (before.hideGps != after.hideGps) return true
    if (before.noGbif != after.noGbif) return true
    if (before.useTrack != after.useTrack) return true
    if (before.feeder != after.feeder) return true
    if (before.observersCsv != after.observersCsv) return true
    if (abs(before.routeLengthKm - after.routeLengthKm) > 1e-4) return true
    val t1 = before.temperature
    val t2 = after.temperature
    if ((t1 == null) != (t2 == null)) return true
    if (t1 != null && t2 != null && abs(t1 - t2) > 1e-4) return true
    return false
}

private fun sameCoord(a: Double?, b: Double?): Boolean {
    if (a == null && b == null) return true
    if (a == null || b == null) return false
    return abs(a - b) <= 1e-6
}

/**
 * C3: Checks whether any meaningful content field of [ObservationEntity] changed.
 */
internal fun hasObservationContentChanges(before: ObservationEntity, after: ObservationEntity): Boolean {
    if (before.taxonCode.trim() != after.taxonCode.trim()) return true
    if (before.ruName.trim() != after.ruName.trim()) return true
    if (before.latName.trim() != after.latName.trim()) return true
    if (before.count != after.count) return true
    if (before.note != after.note) return true
    if (before.timeStr != after.timeStr) return true
    if (before.criterionCode != after.criterionCode) return true
    if (before.biotopeCode != after.biotopeCode) return true
    if (before.notWild != after.notWild) return true
    if (!sameCoord(before.latitude, after.latitude)) return true
    if (!sameCoord(before.longitude, after.longitude)) return true
    if (before.latitude == null && after.latitude == null && before.gps.trim() != after.gps.trim()) return true
    return false
}

internal data class OutOfChecklistWarning(
    val missingInCountry: List<String> = emptyList(),
    val missingInRegionOnly: List<String> = emptyList(),
    val regionName: String = "",
    val countryName: String = "",
) {
    val isEmpty: Boolean get() = missingInCountry.isEmpty() && missingInRegionOnly.isEmpty()
}

private fun normChecklistTaxonKey(code: String): String =
    code.filterNot { it.isWhitespace() }.trimStart('0')

internal fun findOutOfChecklistSpecies(
    observations: List<ObservationEntity>,
    regionChecklistCodes: Collection<String>,
    countryChecklistCodes: Collection<String>,
    regionName: String = "",
    countryName: String = "",
    introducedInRegionCodes: Collection<String> = emptyList(),
): OutOfChecklistWarning {
    val regSet = regionChecklistCodes.map(::normChecklistTaxonKey).filter { it.isNotEmpty() }.toSet()
    val countrySet = countryChecklistCodes.map(::normChecklistTaxonKey).filter { it.isNotEmpty() }.toSet()
    val introducedSet = introducedInRegionCodes.map(::normChecklistTaxonKey).filter { it.isNotEmpty() }.toSet()
    if (regSet.isEmpty() && countrySet.isEmpty()) {
        return OutOfChecklistWarning(regionName = regionName, countryName = countryName)
    }
    val missingCountry = LinkedHashSet<String>()
    val missingRegion = LinkedHashSet<String>()
    for (obs in observations) {
        if (obs.notWild) continue
        val key = normChecklistTaxonKey(obs.taxonCode)
        if (key.isEmpty()) continue
        // Вид, присутствующий в списке выбранного региона (в т.ч. интродуцент), не вызывает предупреждение
        if (key in introducedSet) continue
        if (regSet.isNotEmpty() && key in regSet) continue
        val label = obs.ruName.ifBlank { obs.latName.ifBlank { obs.taxonCode } }
        when {
            countrySet.isNotEmpty() && key !in countrySet -> missingCountry += label
            regSet.isNotEmpty() && key !in regSet -> missingRegion += label
        }
    }
    return OutOfChecklistWarning(
        missingInCountry = missingCountry.toList(),
        missingInRegionOnly = missingRegion.toList(),
        regionName = regionName,
        countryName = countryName,
    )
}
