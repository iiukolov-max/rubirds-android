package ru.rubirds.app.data.repository

import kotlinx.serialization.Serializable
import ru.rubirds.app.data.local.*
import ru.rubirds.app.data.remote.dto.ServerCardDto
import ru.rubirds.app.data.remote.dto.ServerObservationDto
import ru.rubirds.app.data.remote.dto.ServerTrackPointDto
import ru.rubirds.app.util.GeoUtils
import ru.rubirds.app.util.GpsParseResult
import ru.rubirds.app.util.LatLon

@Serializable
data class EditableObservationSnapshot(
    val localObsId: String,
    val sortOrder: Int,
    val taxonCode: String,
    val ruName: String,
    val latName: String,
    val count: Int = 1,
    val note: String = "",
    val gps: String = "",
    val latitude: Double? = null,
    val longitude: Double? = null,
    val timeStr: String = "",
    val criterionCode: String = "",
    val biotopeCode: String = "",
    val notWild: Boolean = false,
    val serverRowIndex: Int? = null,
    // BUG-24: default is empty string so legacy RC1-RC3 JSON snapshots without "origin" are detected
    // and normalized safely against base Room data instead of silently becoming LOCAL_NEW!
    val origin: String = "",
    val rowIndexVersion: String = "",
    val baseMatchKey: String = "",
)

@Serializable
data class EditableCardSnapshot(
    val regionCode: String = "",
    val biotopeCode: String = "",
    val weatherCode: String = "",
    val route: String = "",
    val comment: String = "",
    val temperature: Double = 0.0,
    val fullList: Boolean = false,
    val hideGps: Boolean = false,
    val noGbif: Boolean = false,
    val useTrack: Boolean = true,
    val feeder: Boolean = false,
    val observersCsv: String = "",
    // RC8: explicit persisted intent to change common GPS point in edit session
    val commonGpsUpdateRequested: Boolean = false,
    val commonGpsBaselineRaw: String = "",
    val observations: List<EditableObservationSnapshot> = emptyList(),
)

/**
 * BUG-07: Persisted unfinished observation editor state so fields survive Android process death
 * before the user taps "Готово".
 */
@Serializable
data class DraftObservationEditorState(
    val localObsId: String,
    val taxonCode: String,
    val ruName: String,
    val latName: String,
    val countText: String,
    val notWild: Boolean,
    val criterionCode: String,
    val biotopeCode: String,
    val timeStr: String,
    val note: String,
    val lat: Double? = null,
    val lon: Double? = null,
)

fun ObservationEntity.toEditableSnapshot(): EditableObservationSnapshot =
    EditableObservationSnapshot(
        localObsId = localObsId,
        sortOrder = sortOrder,
        taxonCode = taxonCode,
        ruName = ruName,
        latName = latName,
        count = count,
        note = note,
        gps = gps,
        latitude = latitude,
        longitude = longitude,
        timeStr = timeStr,
        criterionCode = criterionCode,
        biotopeCode = biotopeCode,
        notWild = notWild,
        serverRowIndex = serverRowIndex,
        origin = origin,
        rowIndexVersion = rowIndexVersion,
        baseMatchKey = baseMatchKey,
    )

fun EditableObservationSnapshot.toEntity(cardLocalId: String): ObservationEntity =
    ObservationEntity(
        localObsId = localObsId,
        cardLocalId = cardLocalId,
        sortOrder = sortOrder,
        taxonCode = taxonCode,
        ruName = ruName,
        latName = latName,
        count = count,
        note = note,
        gps = gps,
        latitude = latitude,
        longitude = longitude,
        timeStr = timeStr,
        criterionCode = criterionCode,
        biotopeCode = biotopeCode,
        notWild = notWild,
        serverRowIndex = serverRowIndex,
        origin = origin.ifBlank { ObservationOrigin.SERVER_UNRESOLVED.name },
        rowIndexVersion = rowIndexVersion,
        baseMatchKey = baseMatchKey,
    )

fun buildObservationMatchKey(taxonCode: String, timeStr: String, gps: String): String =
    "${taxonCode.trim()}|${timeStr.trim()}|${gps.trim()}"

/**
 * BUG-24: Normalize decoded EditableCardSnapshot (including legacy RC1-RC3 JSON snapshots without origin/rowIndexVersion)
 * against the authoritative base card and observations in Room.
 * - Existing server rows NEVER turn into LOCAL_NEW.
 * - Unverified RC3 serverRowIndex without matching rowIndexVersion is cleared to SERVER_UNRESOLVED.
 * - Truly new rows (not in base Room observations and without serverRowIndex) receive LOCAL_NEW.
 * - User edits (count, note, time, etc.) are fully preserved.
 */
fun normalizeEditableSnapshot(
    snapshot: EditableCardSnapshot,
    baseBundle: CardWithObservations,
): EditableCardSnapshot {
    val card = baseBundle.card
    val isServerOrUncertainCard = card.serverId.isNotBlank() ||
        card.number.isNotBlank() ||
        card.serverVersion.isNotBlank() ||
        card.pendingOperationId.isNotBlank() ||
        card.conflictJson.isNotBlank()
    val baseById = baseBundle.observations.associateBy { it.localObsId }
    val normalizedObs = snapshot.observations.map { row ->
        val base = baseById[row.localObsId]
        if (base != null) {
            val baseLinked = isObservationLinkedToVersion(base, card.serverVersion)
            val safeOrigin = when {
                !isServerOrUncertainCard -> ObservationOrigin.LOCAL_NEW.name
                base.origin == ObservationOrigin.LOCAL_NEW.name -> ObservationOrigin.LOCAL_NEW.name
                baseLinked -> ObservationOrigin.SERVER_LINKED.name
                else -> ObservationOrigin.SERVER_UNRESOLVED.name
            }
            val safeRowIndex = if (safeOrigin == ObservationOrigin.SERVER_LINKED.name) base.serverRowIndex else null
            val safeRowVersion = if (safeOrigin == ObservationOrigin.SERVER_LINKED.name) base.rowIndexVersion else ""
            val safeBaseKey = when {
                safeOrigin == ObservationOrigin.SERVER_UNRESOLVED.name ->
                    row.baseMatchKey.ifBlank {
                        base.baseMatchKey.ifBlank { buildObservationMatchKey(base.taxonCode, base.timeStr, base.gps) }
                    }
                else -> ""
            }
            row.copy(
                origin = safeOrigin,
                serverRowIndex = safeRowIndex,
                rowIndexVersion = safeRowVersion,
                baseMatchKey = safeBaseKey,
            )
        } else {
            // Row added during edit session (not present in base Room table)
            val safeOrigin = when {
                !isServerOrUncertainCard -> ObservationOrigin.LOCAL_NEW.name
                row.origin == ObservationOrigin.LOCAL_NEW.name -> ObservationOrigin.LOCAL_NEW.name
                row.origin.isBlank() && row.serverRowIndex == null -> ObservationOrigin.LOCAL_NEW.name
                row.origin == ObservationOrigin.SERVER_LINKED.name &&
                    row.serverRowIndex != null &&
                    row.serverRowIndex >= 1 &&
                    card.serverVersion.isNotBlank() &&
                    row.rowIndexVersion == card.serverVersion -> ObservationOrigin.SERVER_LINKED.name
                else -> ObservationOrigin.SERVER_UNRESOLVED.name
            }
            val safeRowIndex = if (safeOrigin == ObservationOrigin.SERVER_LINKED.name) row.serverRowIndex else null
            val safeRowVersion = if (safeOrigin == ObservationOrigin.SERVER_LINKED.name) row.rowIndexVersion else ""
            row.copy(
                origin = safeOrigin,
                serverRowIndex = safeRowIndex,
                rowIndexVersion = safeRowVersion,
            )
        }
    }
    return snapshot.copy(observations = normalizedObs)
}

fun isGuaranteedLocalOnlyCard(card: CardEntity): Boolean =
    card.serverId.isBlank() &&
        card.number.isBlank() &&
        card.serverVersion.isBlank() &&
        card.pendingOperationId.isBlank() &&
        card.conflictJson.isBlank() &&
        card.syncState != CardSyncState.NEEDS_RECONCILIATION.name &&
        card.syncState != CardSyncState.SYNCED.name

fun extractCommonRawGps(gpsInHeader: Boolean?, observations: List<ObservationEntity>): String =
    when (val state = analyzeCommonGps(gpsInHeader, observations)) {
        is CommonGpsState.CommonConsistent -> state.sharedRawGps.trim()
        is CommonGpsState.CommonUnrecognized -> state.sharedRawGps.trim()
        else -> ""
    }

// BUG-28: match server COMMON_GPS_UNRESOLVED rule — common point edit is allowed only when source rows are consistent/unrecognized (never empty/inconsistent)
fun canEditCommonCardCoordinatesWithRows(
    cardGpsInHeader: Boolean?,
    observations: List<ObservationEntity>,
): Boolean {
    if (!canEditCommonCardCoordinates(cardGpsInHeader)) return false
    val state = analyzeCommonGps(cardGpsInHeader, observations)
    return state is CommonGpsState.CommonConsistent || state is CommonGpsState.CommonUnrecognized
}

// BUG-30: coordinate equivalence across formats ("55.75, 37.61" == "55.750000, 37.610000" == DMS)
fun areEquivalentCommonGps(rawA: String, rawB: String): Boolean {
    val a = rawA.trim()
    val b = rawB.trim()
    if (a.isBlank() || b.isBlank()) return false
    if (a == b) return true
    val resA = GeoUtils.resolveGps(a)
    val resB = GeoUtils.resolveGps(b)
    if (resA is GpsParseResult.Valid && resB is GpsParseResult.Valid) {
        return kotlin.math.abs(resA.lat - resB.lat) < 1e-6 &&
            kotlin.math.abs(resA.lon - resB.lon) < 1e-6
    }
    return false
}

// BUG-28 + BUG-29 + BUG-30: validate coordinates & base common GPS consistency; restore original raw GPS when reverting to equivalent point
fun applyCommonCoordinatesToSnapshot(
    snapshot: EditableCardSnapshot,
    baseBundle: CardWithObservations,
    lat: Double,
    lon: Double,
): EditableCardSnapshot? {
    if (!isValidCoordinatePair(lat, lon) || (lat == 0.0 && lon == 0.0)) return null
    if (!canEditCommonCardCoordinatesWithRows(baseBundle.card.gpsInHeader, baseBundle.observations)) return null
    val formatted = GeoUtils.formatGps(lat, lon)
    val baseline = snapshot.commonGpsBaselineRaw.ifBlank {
        baseBundle.card.commonGpsBaselineRaw.ifBlank {
            extractCommonRawGps(baseBundle.card.gpsInHeader, baseBundle.observations)
        }
    }
    val revertedToBaseline = baseline.isNotBlank() && areEquivalentCommonGps(formatted, baseline)
    val baseParsed = if (revertedToBaseline) GeoUtils.resolveGps(baseline) as? GpsParseResult.Valid else null
    val effectiveGps = if (revertedToBaseline) baseline else formatted
    val effectiveLat = baseParsed?.lat ?: lat
    val effectiveLon = baseParsed?.lon ?: lon
    val changedFromBaseline = !isGuaranteedLocalOnlyCard(baseBundle.card) && !revertedToBaseline
    return snapshot.copy(
        commonGpsUpdateRequested = changedFromBaseline,
        commonGpsBaselineRaw = if (changedFromBaseline) baseline else "",
        observations = snapshot.observations.map { row ->
            row.copy(gps = effectiveGps, latitude = effectiveLat, longitude = effectiveLon)
        },
    )
}

/**
 * BUG-31: Unified observation addition into an isolated edit session working copy.
 * Enforces the exact same CardPolicy.validateHistoricalCoordinates and copiedFromObsId checks
 * as RuBirdsRepository.addObservation.
 */
sealed class EditSessionAddResult {
    data class Added(val snapshot: EditableCardSnapshot) : EditSessionAddResult()
    data class Denied(val reason: String) : EditSessionAddResult()
}

fun addObservationToEditSnapshot(
    bundle: CardWithObservations,
    snapshot: EditableCardSnapshot,
    taxon: TaxonEntity,
    delta: Int,
    explicitLat: Double?,
    explicitLon: Double?,
    coordinateSource: CoordinateSource,
    copiedFromObsId: String?,
    today: java.time.LocalDate = java.time.LocalDate.now(),
): EditSessionAddResult {
    val cardId = bundle.card.localId
    val existingObsEntities = snapshot.observations.map { it.toEntity(cardId) }
    val commonState = analyzeCommonGps(bundle.card.gpsInHeader, existingObsEntities)
    val (gpsStr, latVal, lonVal) = when (commonState) {
        is CommonGpsState.CommonConsistent -> {
            Triple(commonState.sharedRawGps, commonState.latLon.lat, commonState.latLon.lon)
        }
        is CommonGpsState.CommonUnrecognized -> {
            return EditSessionAddResult.Denied(
                "В карточке с общими координатами формат GPS не распознан. Добавление новых видов доступно после исправления в 1С."
            )
        }
        CommonGpsState.CommonInconsistent -> {
            return EditSessionAddResult.Denied(
                "В карточке с общими координатами значения GPS отсутствуют или противоречат друг другу. Исправьте карточку в 1С."
            )
        }
        CommonGpsState.UnknownMode -> {
            return EditSessionAddResult.Denied(
                "Режим координат карточки не подтверждён сервером. Обновите карточку с сервера перед добавлением видов."
            )
        }
        CommonGpsState.Individual -> {
            val resolvedLat: Double?
            val resolvedLon: Double?
            if (copiedFromObsId != null) {
                val src = snapshot.observations.firstOrNull { it.localObsId == copiedFromObsId }
                    ?: return EditSessionAddResult.Denied("Исходная встреча не найдена в этой карточке.")
                resolvedLat = src.latitude
                resolvedLon = src.longitude
            } else {
                resolvedLat = explicitLat
                resolvedLon = explicitLon
            }
            val allowExplicitTodayGps = CardPolicy.canUseExplicitCurrentGps(bundle.card, today)
            val coordCheck = CardPolicy.validateHistoricalCoordinates(
                resolvedLat,
                resolvedLon,
                coordinateSource,
                copiedFromObsId,
                allowExplicitTodayGps = allowExplicitTodayGps,
            )
            if (coordCheck is PolicyResult.Denied) {
                return EditSessionAddResult.Denied(coordCheck.reason)
            }
            Triple(GeoUtils.formatGps(resolvedLat!!, resolvedLon!!), resolvedLat, resolvedLon)
        }
    }
    val newObs = EditableObservationSnapshot(
        localObsId = java.util.UUID.randomUUID().toString(),
        sortOrder = snapshot.observations.size,
        taxonCode = taxon.code,
        ruName = taxon.ru,
        latName = taxon.lat,
        count = delta.coerceIn(1, 999_999),
        note = "",
        gps = gpsStr,
        latitude = latVal,
        longitude = lonVal,
        timeStr = "",
        criterionCode = "",
        biotopeCode = bundle.card.biotopeCode,
        notWild = false,
        serverRowIndex = null,
        origin = ObservationOrigin.LOCAL_NEW.name,
        rowIndexVersion = "",
    )
    return EditSessionAddResult.Added(snapshot.copy(observations = snapshot.observations + newObs))
}

fun CardWithObservations.toEditableSnapshot(): EditableCardSnapshot =
    EditableCardSnapshot(
        regionCode = card.regionCode,
        biotopeCode = card.biotopeCode,
        weatherCode = card.weatherCode,
        route = card.route,
        comment = card.comment,
        temperature = card.temperature,
        fullList = card.fullList,
        hideGps = card.hideGps,
        noGbif = card.noGbif,
        useTrack = card.useTrack,
        feeder = card.feeder,
        observersCsv = card.observersCsv,
        commonGpsUpdateRequested = card.commonGpsUpdatePending,
        commonGpsBaselineRaw = card.commonGpsBaselineRaw.ifBlank {
            extractCommonRawGps(card.gpsInHeader, observations)
        },
        observations = observations
            .sortedBy { it.sortOrder }
            .map { it.toEditableSnapshot() },
    )

fun CardWithObservations.applyingEditableSnapshot(snapshot: EditableCardSnapshot): CardWithObservations =
    copy(
        card = card.copy(
            regionCode = snapshot.regionCode,
            biotopeCode = snapshot.biotopeCode,
            weatherCode = snapshot.weatherCode,
            route = snapshot.route,
            comment = snapshot.comment,
            temperature = snapshot.temperature,
            fullList = snapshot.fullList,
            hideGps = snapshot.hideGps,
            noGbif = snapshot.noGbif,
            useTrack = snapshot.useTrack,
            feeder = snapshot.feeder,
            observersCsv = snapshot.observersCsv,
        ),
        observations = snapshot.observations.mapIndexed { idx, obs ->
            obs.copy(sortOrder = idx).toEntity(card.localId)
        },
    )

fun EditableCardSnapshot.hasMeaningfulChangesComparedTo(base: EditableCardSnapshot): Boolean {
    if (regionCode != base.regionCode ||
        biotopeCode != base.biotopeCode ||
        weatherCode != base.weatherCode ||
        route != base.route ||
        comment != base.comment ||
        temperature != base.temperature ||
        fullList != base.fullList ||
        hideGps != base.hideGps ||
        noGbif != base.noGbif ||
        useTrack != base.useTrack ||
        feeder != base.feeder ||
        observersCsv != base.observersCsv
    ) {
        return true
    }
    val curObs = observations.sortedBy { it.sortOrder }
    val baseObs = base.observations.sortedBy { it.sortOrder }
    if (curObs.size != baseObs.size) return true
    return curObs.zip(baseObs).any { (a, b) ->
        a.localObsId != b.localObsId ||
            a.taxonCode != b.taxonCode ||
            a.count != b.count ||
            a.note != b.note ||
            a.gps != b.gps ||
            a.timeStr != b.timeStr ||
            a.criterionCode != b.criterionCode ||
            a.biotopeCode != b.biotopeCode ||
            a.notWild != b.notWild
    }
}

sealed class CommonGpsState {
    object Individual : CommonGpsState()
    object UnknownMode : CommonGpsState()
    data class CommonConsistent(val sharedRawGps: String, val latLon: LatLon) : CommonGpsState()
    data class CommonUnrecognized(val sharedRawGps: String) : CommonGpsState()
    object CommonInconsistent : CommonGpsState()
}

fun canManuallyEditObservationCoordinates(cardGpsInHeader: Boolean?): Boolean =
    cardGpsInHeader == false

fun canEditCommonCardCoordinates(cardGpsInHeader: Boolean?): Boolean =
    cardGpsInHeader == true

/**
 * RC8: Single authoritative coordinate resolution for editing an observation row.
 * Shared by MainViewModel (edit session) and RuBirdsRepository (direct update) — eliminates duplicate keepOldCoords.
 * - Does NOT depend on isCompletedCard, serverId, or observation date.
 * - gpsInHeader == null (unknown) or true (common header GPS): individual row coordinates are NEVER modified.
 * - gpsInHeader == false: coordinates change ONLY when explicitCoordinateChange == true and new coords are valid;
 *   otherwise the original raw gps string (including non-standard DMS) and lat/lon are preserved untouched.
 */
data class ResolvedCoordinateEdit(
    val gps: String,
    val latitude: Double?,
    val longitude: Double?,
)

fun resolveObservationCoordinateEdit(
    cardGpsInHeader: Boolean?,
    currentGps: String,
    currentLat: Double?,
    currentLon: Double?,
    candidateGps: String,
    candidateLat: Double?,
    candidateLon: Double?,
    explicitCoordinateChange: Boolean,
): ResolvedCoordinateEdit {
    if (!canManuallyEditObservationCoordinates(cardGpsInHeader) || !explicitCoordinateChange) {
        return ResolvedCoordinateEdit(
            gps = currentGps,
            latitude = currentLat,
            longitude = currentLon,
        )
    }
    if (isValidCoordinatePair(candidateLat, candidateLon)) {
        return ResolvedCoordinateEdit(
            gps = GeoUtils.formatGps(candidateLat!!, candidateLon!!),
            latitude = candidateLat,
            longitude = candidateLon,
        )
    }
    val parsedRaw = GeoUtils.resolveGps(candidateGps)
    if (parsedRaw is GpsParseResult.Valid) {
        return ResolvedCoordinateEdit(
            gps = GeoUtils.formatGps(parsedRaw.lat, parsedRaw.lon),
            latitude = parsedRaw.lat,
            longitude = parsedRaw.lon,
        )
    }
    return ResolvedCoordinateEdit(
        gps = currentGps,
        latitude = currentLat,
        longitude = currentLon,
    )
}

fun analyzeCommonGps(gpsInHeader: Boolean?, observations: List<ObservationEntity>): CommonGpsState {
    return when (gpsInHeader) {
        null -> CommonGpsState.UnknownMode
        false -> CommonGpsState.Individual
        true -> {
            if (observations.isEmpty()) return CommonGpsState.CommonInconsistent
            val distinct = observations.map { it.gps.trim() }.distinct()
            if (distinct.size != 1 || distinct[0].isBlank()) {
                return CommonGpsState.CommonInconsistent
            }
            val raw = distinct[0]
            when (val parsed = GeoUtils.resolveGps(raw)) {
                is GpsParseResult.Valid -> CommonGpsState.CommonConsistent(raw, parsed.toLatLon())
                else -> CommonGpsState.CommonUnrecognized(raw)
            }
        }
    }
}

fun requiresDequeueBeforeEdit(card: CardEntity): Boolean =
    card.lifecycle == CardLifecycle.COMPLETED.name &&
        card.syncState == CardSyncState.PENDING_UPLOAD.name &&
        !card.deletionMark &&
        card.conflictJson.isBlank()

fun canBeginEditSession(card: CardEntity, isUploadInFlight: Boolean): PolicyResult {
    if (isUploadInFlight) {
        return PolicyResult.Denied("Дождитесь завершения отправки карточки.")
    }
    if (card.lifecycle != CardLifecycle.COMPLETED.name) {
        return PolicyResult.Denied("Активный черновик редактируется напрямую.")
    }
    if (card.deletionMark || card.syncState == CardSyncState.PENDING_DELETE.name) {
        return PolicyResult.Denied("Карточка помечена на удаление.")
    }
    if (card.conflictJson.isNotBlank()) {
        return PolicyResult.Denied("Сначала разрешите конфликт версий в журнале.")
    }
    if (card.syncState == CardSyncState.NEEDS_RECONCILIATION.name) {
        return PolicyResult.Denied("Сначала выполните сверку карточки с сервером.")
    }
    if (card.syncState == CardSyncState.PENDING_UPLOAD.name) {
        return PolicyResult.Denied("Карточка ожидает отправки. Сначала снимите её с очереди отправки.")
    }
    return PolicyResult.Allowed
}

fun canRestoreFromServer(
    card: CardEntity,
    hasActiveSession: Boolean,
    isUploadInFlight: Boolean,
): PolicyResult {
    if (card.serverId.isBlank()) {
        return PolicyResult.Denied("Карточка ещё не синхронизирована с сервером.")
    }
    if (hasActiveSession) {
        return PolicyResult.Denied("Сначала сохраните или отмените текущий сеанс редактирования.")
    }
    if (isUploadInFlight) {
        return PolicyResult.Denied("Дождитесь завершения текущей отправки карточки.")
    }
    if (card.deletionMark || card.syncState == CardSyncState.PENDING_DELETE.name) {
        return PolicyResult.Denied("Карточка помечена на удаление. Выполните сверку или снимите пометку в 1С.")
    }
    if (card.syncState == CardSyncState.PENDING_UPLOAD.name || card.syncState == CardSyncState.NEEDS_RECONCILIATION.name) {
        return PolicyResult.Denied("Сначала завершите отправку или выполните сверку карточки.")
    }
    return PolicyResult.Allowed
}

/**
 * BUG-02: Strict completeness validation of a server card BEFORE touching Room.
 * Distinguishes missing arrays (null) from explicitly empty arrays ([]),
 * and rejects any card where even one track point fails to parse.
 */
data class ValidatedServerCardForRestore(
    val card: ServerCardDto,
    val observations: List<ServerObservationDto>,
    val trackPoints: List<Pair<ServerTrackPointDto, LatLon>>,
)

/**
 * Legacy 1C cards can store 0 adults; 1C posting treats 0 as 1 and MobileAPI serializes it as count=0.
 * Normalize such rows to 1 on import instead of rejecting the whole card/journal.
 */
internal fun normalizeLegacyServerCount(count: Int): Int = if (count == 0) 1 else count

fun validateServerCardForRestore(
    sc: ServerCardDto,
    expectedServerId: String,
    requireExplicitRowIndices: Boolean = false,
): Result<ValidatedServerCardForRestore> {
    if (sc.id.isBlank() || sc.id != expectedServerId || sc.date.isBlank() || sc.version.isBlank()) {
        return Result.failure(IllegalStateException("Неполные обязательные реквизиты карточки или несовпадение ID."))
    }
    if (sc.deletionMark) {
        return Result.failure(IllegalStateException("Карточка помечена на удаление на сервере."))
    }
    val obsList = sc.observations
        ?: return Result.failure(IllegalStateException("В ответе сервера отсутствует список встреч."))
    val trackList = sc.track
        ?: return Result.failure(IllegalStateException("В ответе сервера отсутствует трек (отличаем отсутствие поля от пустого массива)."))
    for ((idx, o) in obsList.withIndex()) {
        if (o.taxonCode.isBlank() && o.ru.isBlank()) {
            return Result.failure(IllegalStateException("Некорректная строка встречи #${idx + 1}."))
        }
        if (o.count < 0) {
            return Result.failure(IllegalStateException("Некорректное количество особей в строке #${idx + 1}."))
        }
    }
    if (!validateServerObservationRowIndices(obsList, requireExplicitRowIndices)) {
        return Result.failure(IllegalStateException("Сервер вернул некорректные номера строк встреч (rowIndex)."))
    }
    val parsedTrack = ArrayList<Pair<ServerTrackPointDto, LatLon>>(trackList.size)
    for ((idx, tp) in trackList.withIndex()) {
        val parsed = GeoUtils.resolveGps(tp.gps)
        if (parsed !is GpsParseResult.Valid) {
            return Result.failure(IllegalStateException("Не удалось разобрать точку трека #${idx + 1}."))
        }
        parsedTrack.add(tp to parsed.toLatLon())
    }
    val normalizedObs = obsList.map { o ->
        val normalized = normalizeLegacyServerCount(o.count)
        if (normalized == o.count) o else o.copy(count = normalized)
    }
    return Result.success(
        ValidatedServerCardForRestore(sc.copy(observations = normalizedObs), normalizedObs, parsedTrack)
    )
}

/**
 * BUG-20 + BUG-22: Validate explicit 1..N rowIndex values returned by GET observations.
 * Never fabricates missing rowIndex from array position.
 */
fun validateServerObservationRowIndices(
    observations: List<ServerObservationDto>,
    requireExplicitRowIndices: Boolean,
): Boolean {
    if (observations.isEmpty()) return true
    val anyPresent = observations.any { it.rowIndex != null }
    if (!anyPresent) return !requireExplicitRowIndices
    if (observations.any { it.rowIndex == null }) return false
    val indices = observations.mapNotNull { it.rowIndex }
    if (indices.size != observations.size) return false
    return indices.toSet() == (1..observations.size).toSet()
}

/**
 * BUG-20: True only when observation has a confirmed 1-based serverRowIndex bound to the card's exact serverVersion.
 */
fun isObservationLinkedToVersion(obs: ObservationEntity, serverVersion: String): Boolean =
    obs.origin == ObservationOrigin.SERVER_LINKED.name &&
        obs.serverRowIndex != null &&
        obs.serverRowIndex >= 1 &&
        serverVersion.isNotBlank() &&
        obs.rowIndexVersion == serverVersion

/**
 * BUG-23: Explicit typed result for atomic edit session mutations (no silent null/fallback).
 */
sealed class EditMutationResult {
    data class Saved(val session: CardEditSessionEntity) : EditMutationResult()
    data class NoChanges(val session: CardEditSessionEntity) : EditMutationResult()
    object SessionMissing : EditMutationResult()
    object ObservationMissing : EditMutationResult()
    data class SnapshotCorrupted(val message: String) : EditMutationResult()
    data class WriteError(val message: String) : EditMutationResult()
}

/**
 * BUG-19: Explicit outcome of importing a single remote card during journal sync.
 */
enum class SaveRemoteOutcome {
    WRITTEN,
    SKIPPED_BY_POLICY,
    REJECTED_INVALID,
}

/**
 * Resolves GPS for an observation consistently across list, editor, and map picker (Stage 3).
 */
fun resolveObservationGps(obs: ObservationEntity, accessRestricted: Boolean = false): GpsParseResult {
    if (accessRestricted) return GpsParseResult.AccessRestricted
    val byRaw = GeoUtils.resolveGps(obs.gps, accessRestricted = false)
    if (byRaw !is GpsParseResult.Empty) return byRaw
    val la = obs.latitude
    val lo = obs.longitude
    if (la != null && lo != null && !(la == 0.0 && lo == 0.0) && la in -90.0..90.0 && lo in -180.0..180.0) {
        return GpsParseResult.Valid(la, lo)
    }
    return GpsParseResult.Empty
}

enum class CommitEditOutcome {
    COMMITTED_WITH_CHANGES,
    NO_CHANGES_DISCARDED,
    STALE_BASE_CONFLICT,
    INVALID_DATA,
}

data class CommitEditResult(
    val outcome: CommitEditOutcome,
    val message: String = "",
)

/**
 * BUG-09 + BUG-22 / T34 + T38: Strict validation of server rowMapping response after save.
 * Verifies exact 1-to-1 coverage of every sent clientRowId AND exact set equality of rowIndex == 1..N.
 */
fun validateRowMapping(
    expectedClientRowIds: List<String>,
    rowMapping: List<ru.rubirds.app.data.remote.dto.RowMappingEntryDto>?,
): Result<Map<String, Int>> {
    if (rowMapping == null) {
        return Result.failure(IllegalStateException("Сервер не вернул соответствие строк (rowMapping)."))
    }
    if (rowMapping.size != expectedClientRowIds.size) {
        return Result.failure(IllegalStateException("Неполное соответствие строк: ожидалось ${expectedClientRowIds.size}, получено ${rowMapping.size}."))
    }
    val expectedSet = expectedClientRowIds.toSet()
    val result = LinkedHashMap<String, Int>(rowMapping.size)
    val usedIndices = HashSet<Int>(rowMapping.size)
    for (entry in rowMapping) {
        val cid = entry.clientRowId.trim()
        if (cid.isEmpty() || cid !in expectedSet || cid in result) {
            return Result.failure(IllegalStateException("Некорректный или дублирующийся clientRowId в rowMapping."))
        }
        if (entry.rowIndex !in 1..expectedClientRowIds.size || !usedIndices.add(entry.rowIndex)) {
            return Result.failure(IllegalStateException("Некорректный или дублирующийся rowIndex=${entry.rowIndex} в rowMapping (ожидалось 1..${expectedClientRowIds.size})."))
        }
        result[cid] = entry.rowIndex
    }
    if (result.size != expectedSet.size || usedIndices != (1..expectedClientRowIds.size).toSet()) {
        return Result.failure(IllegalStateException("Набор rowIndex не совпадает с 1..${expectedClientRowIds.size}."))
    }
    return Result.success(result)
}

/**
 * BUG-10 + BUG-13 + BUG-20: Uniquely match local observations to remote observations by (taxonCode|timeStr|gps)
 * using ONLY explicit remote rowIndex (never fabricating idx + 1).
 * Returns null on any missing rowIndex, invalid 1..N range, duplicate/ambiguous key, or unmatched row.
 */
fun matchObservationRowIndicesUniquely(
    localObs: List<ObservationEntity>,
    remoteObs: List<ServerObservationDto>,
): Map<String, Int>? {
    if (!validateServerObservationRowIndices(remoteObs, requireExplicitRowIndices = true)) {
        return null
    }
    val remoteByKey = HashMap<String, MutableList<Int>>()
    for (ro in remoteObs) {
        val rIdx = ro.rowIndex ?: return null
        val key = "${ro.taxonCode.trim()}|${ro.time.trim()}|${ro.gps.trim()}"
        remoteByKey.getOrPut(key) { mutableListOf() }.add(rIdx)
    }
    val localKeys = localObs.associate { lo ->
        lo.localObsId to lo.baseMatchKey.ifBlank { buildObservationMatchKey(lo.taxonCode, lo.timeStr, lo.gps) }
    }
    val localKeyCount = localKeys.values.groupingBy { it }.eachCount()
    val matched = LinkedHashMap<String, Int>()
    for (lo in localObs) {
        val key = localKeys.getValue(lo.localObsId)
        val candidates = remoteByKey[key] ?: return null
        if (candidates.size != 1 || (localKeyCount[key] ?: 0) != 1) {
            return null // ambiguous
        }
        matched[lo.localObsId] = candidates[0]
    }
    return matched
}
