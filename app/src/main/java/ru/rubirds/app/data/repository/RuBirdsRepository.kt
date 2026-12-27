package ru.rubirds.app.data.repository

import ru.rubirds.app.data.local.regionalExclusions

import android.content.Context
import androidx.room.withTransaction
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import okhttp3.Credentials
import ru.rubirds.app.data.local.*
import ru.rubirds.app.data.remote.NetworkModule
import ru.rubirds.app.data.remote.RuBirdsApi
import ru.rubirds.app.data.remote.dto.*
import ru.rubirds.app.security.PrefsStore
import ru.rubirds.app.security.SessionStore
import ru.rubirds.app.security.UserSession
import ru.rubirds.app.util.GeoUtils
import ru.rubirds.app.util.TextNormalize
import java.nio.charset.StandardCharsets
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

sealed class AuthResult {
    data class Success(val session: UserSession) : AuthResult()
    data class Failure(val message: String, val isAuthError: Boolean) : AuthResult()
}

class RuBirdsRepository(
    private val context: Context,
    private val db: RuBirdsDatabase,
    private val api: RuBirdsApi,
    private val sessionStore: SessionStore,
    private val prefsStore: PrefsStore,
) {
    private val catalogDao = db.catalogDao()
    private val cardDao = db.cardDao()
    private val editSessionDao = db.editSessionDao()
    private val offlineMapDao = db.offlineMapDao()
    private val editMutex = Mutex()
    private val inFlightUploadCardIds = java.util.Collections.synchronizedSet(mutableSetOf<String>())

    fun isCardUploadInFlight(localId: String): Boolean = inFlightUploadCardIds.contains(localId)
    fun observeActiveEditSessionIds(ownerLogin: String): Flow<List<String>> =
        editSessionDao.observeActiveSessionCardIds(ownerLogin)
    fun observeEditSession(ownerLogin: String, localId: String): Flow<CardEditSessionEntity?> =
        editSessionDao.observe(ownerLogin, localId)
    suspend fun getEditSession(ownerLogin: String, localId: String): CardEditSessionEntity? =
        editSessionDao.get(ownerLogin, localId)

    val sessionFlow = sessionStore.session
    val prefsFlow = prefsStore.state

    fun observeTaxons() = catalogDao.observeTaxons()
    fun observeSpecies(): Flow<List<TaxonEntity>> = catalogDao.observeSpecies()
    fun observeRegions(): Flow<List<RegionEntity>> = catalogDao.observeRegions()
    suspend fun getRegionsSnapshot(): List<RegionEntity> = withContext(Dispatchers.IO) { catalogDao.getRegions() }
    fun observeBiotopes(): Flow<List<BiotopeEntity>> = catalogDao.observeBiotopes()
    fun observeWeather(): Flow<List<WeatherEntity>> = catalogDao.observeWeather()
    fun observeCriteria(): Flow<List<BreedingCriterionEntity>> = catalogDao.observeCriteria()
    fun observePersonalSpecies(): Flow<List<PersonalSpeciesEntity>> = catalogDao.observePersonalSpecies()
    fun observeAllCards(): Flow<List<CardWithObservations>> = cardDao.observeAllCardsWithDetails()
    fun observeCard(localId: String): Flow<CardWithObservations?> = cardDao.observeCardWithDetails(localId)
    fun observePendingCount(): Flow<Int> = cardDao.observePendingCount()
    fun observeOfflineMaps(): Flow<List<OfflineMapRegionEntity>> = offlineMapDao.observeRegions()

    suspend fun login(login: String, password: String): AuthResult = withContext(Dispatchers.IO) {
        val trimmedLogin = login.trim()
        if (trimmedLogin.isEmpty() || password.isEmpty()) {
            return@withContext AuthResult.Failure("Введите логин и пароль RU-BIRDS.", isAuthError = true)
        }
        try {
            val authHeader = Credentials.basic(trimmedLogin, password, StandardCharsets.UTF_8)
            val resp = api.getMe(authHeader)
            if (resp.isSuccessful) {
                val body = resp.body()
                if (body != null && body.ok) {
                    if (!sessionStore.acceptsObserver(body.observerCode)) {
                        return@withContext AuthResult.Failure(
                            "На устройстве хранится журнал другого наблюдателя. Войдите в исходную учётную запись.",
                            isAuthError = true
                        )
                    }
                    sessionStore.saveAuthenticatedSession(
                        login = trimmedLogin,
                        password = password,
                        observerCode = body.observerCode,
                        observerName = body.observerName,
                        isOrnithologist = body.isOrnithologist,
                        isAdmin = body.isAdmin,
                        canWrite = body.canWrite,
                    )
                    val s = sessionStore.session.value!!
                    return@withContext AuthResult.Success(s)
                }
                val msg = body?.error?.ifBlank { "Ошибка входа." } ?: "Ошибка входа."
                return@withContext AuthResult.Failure(msg, isAuthError = true)
            } else {
                val errBody = resp.errorBody()?.string()
                val msg = NetworkModule.parseErrorMessage(
                    errBody,
                    if (resp.code() in listOf(401, 403)) "Неверный логин или пароль." else "Сервер вернул код ${resp.code()}."
                )
                return@withContext AuthResult.Failure(msg, isAuthError = resp.code() in listOf(401, 403))
            }
        } catch (e: Exception) {
            ru.rubirds.app.data.remote.NetworkErrorMapper.logDiagnostic("RuBirdsAuth", "login", e)
            return@withContext AuthResult.Failure(
                ru.rubirds.app.data.remote.NetworkErrorMapper.toUserMessage(e),
                isAuthError = false,
            )
        }
    }

    suspend fun logout() = withContext(Dispatchers.IO) {
        sessionStore.clear()
    }

    suspend fun seedOfflineMapCatalogIfEmpty() = withContext(Dispatchers.IO) {
        offlineMapDao.insertDefaults(OfflineRegionPresets.all())
    }

    suspend fun syncCatalogs(force: Boolean = false): Result<Boolean> = withContext(Dispatchers.IO) {
        runCatching {
            val existingCount = catalogDao.countTaxons()
            val curEtag = if (!force && existingCount > 0) prefsStore.state.value.catalogsEtag.ifBlank { null } else null
            val resp = try {
                api.getCatalogs(curEtag)
            } catch (timeout: java.net.SocketTimeoutException) {
                if (existingCount > 0) throw timeout
                journalProgress.value = "Повторная загрузка справочников…"
                kotlinx.coroutines.delay(1000)
                api.getCatalogs(curEtag)
            }
            if (resp.code() == 304) {
                prefsStore.update { it.copy(lastCatalogsSyncAt = System.currentTimeMillis()) }
                return@runCatching false
            }
            if (!resp.isSuccessful) {
                throw IllegalStateException(
                    NetworkModule.parseErrorMessage(resp.errorBody()?.string(), "HTTP ${resp.code()} при загрузке справочников")
                )
            }
            val dto = resp.body() ?: throw IllegalStateException("Пустой ответ справочников")
            check(dto.ok && dto.taxons.isNotEmpty() && dto.regions.isNotEmpty()) {
                "Справочники неполны. Сохранены предыдущие данные."
            }
            val newEtag = resp.headers()["ETag"].orEmpty()

            val taxons = dto.taxons.map { t ->
                val isSp = !t.isFolder && t.lat.trim().contains(' ')
                TaxonEntity(
                    code = t.code,
                    parentCode = t.parentCode,
                    isFolder = t.isFolder,
                    isSpecies = isSp,
                    ru = t.ru,
                    lat = t.lat,
                    ruNorm = TextNormalize.norm(t.ru),
                    latNorm = TextNormalize.norm(t.lat),
                    guid = t.guid,
                    rarity = t.rarity,
                    gbifKey = t.gbifKey,
                    thumb = t.thumb,
                )
            }
            val regions = dto.regions.map {
                RegionEntity(it.code, it.parentCode, it.name, it.regionCode, it.osmId)
            }
            val biotopes = dto.biotopes.map {
                BiotopeEntity(it.code, it.parentCode, it.isFolder, it.name)
            }
            val weather = dto.weather.map {
                WeatherEntity(it.code, it.name)
            }
            val criteria = dto.breedingCriteria.map {
                BreedingCriterionEntity(it.code, it.parentCode, it.isFolder, it.criterionCode, it.name, it.en)
            }
            val checklists = dto.checklists.flatMap { cl ->
                cl.items.map { item ->
                    RegionalChecklistEntryEntity(
                        regionCode = cl.regionCode,
                        taxonCode = item.taxonCode,
                        frequency = item.frequency,
                    )
                }
            }
            catalogDao.replaceAllCatalogs(taxons, regions, biotopes, weather, criteria, checklists)
            prefsStore.update {
                it.copy(
                    catalogsEtag = newEtag,
                    regionalStatusLoaded = dto.regionalStatusVersion >= 1,
                    introduced = if (dto.regionalStatusVersion >= 1) dto.regionalExclusions() else it.introduced,
                    hybridFlagsLoaded = dto.taxons.all { t -> t.isHybridComplex != null },
                    hybridKeys = if (dto.taxons.all { t -> t.isHybridComplex != null })
                        dto.taxons.filter { t -> t.isHybridComplex == true }
                            .map { t -> t.code.filterNot { c -> c.isWhitespace() }.trimStart('0') }.toSet()
                    else it.hybridKeys,
                    lastCatalogsSyncAt = System.currentTimeMillis(),
                )
            }
            true
        }
    }

    suspend fun filteredStats(year: Int?, path: List<String>): StatsDataDto {
        val response = api.getStats(year, path)
        check(response.ok && response.data.filterVersion == 1)
        return response.data
    }

    private fun isSameActiveSession(expectedOwner: String, expectedToken: Long): Boolean =
        expectedOwner.isNotBlank() &&
            currentOwnerLogin() == expectedOwner &&
            sessionStore.currentSessionToken() == expectedToken

    suspend fun syncPersonalStats(): Result<StatsDataDto> = withContext(Dispatchers.IO) {
        runCatching {
            val expectedOwner = currentOwnerLogin()
            val expectedToken = sessionStore.currentSessionToken()
            if (expectedOwner.isBlank()) throw IllegalStateException("Сессия завершена.")
            val env = api.getStats()
            if (!isSameActiveSession(expectedOwner, expectedToken)) {
                throw kotlinx.coroutines.CancellationException("Сессия пользователя изменена во время загрузки статистики.")
            }
            check(env.ok) { "Ошибка статистики" }
            val stats = env.data
            val lifeSet = stats.lifeSpeciesCodes.toSet()
            val yearSet = stats.yearSpeciesCodes.toSet()
            val entities = if (stats.speciesTimeline.isNotEmpty()) {
                stats.speciesTimeline.map { tl ->
                    PersonalSpeciesEntity(
                        taxonCode = tl.taxonCode,
                        firstDate = tl.firstDate,
                        lastDate = tl.lastDate,
                        encounters = tl.encounters,
                        inLifeList = true,
                        inCurrentYear = yearSet.contains(tl.taxonCode),
                    )
                }
            } else {
                lifeSet.map { code ->
                    PersonalSpeciesEntity(
                        taxonCode = code,
                        firstDate = "",
                        lastDate = "",
                        encounters = 1,
                        inLifeList = true,
                        inCurrentYear = yearSet.contains(code),
                    )
                }
            }
            catalogDao.replacePersonalSpecies(entities)
            prefsStore.update {
                it.copy(lastObserverStatsJson = NetworkModule.json.encodeToString(stats))
            }
            stats
        }
    }

    fun getCachedStats(): StatsDataDto? {
        val raw = prefsStore.state.value.lastObserverStatsJson
        if (raw.isBlank()) return null
        return runCatching { NetworkModule.json.decodeFromString<StatsDataDto>(raw) }.getOrNull()
    }

    private val syncMutex = Mutex()

    suspend fun hasPendingWrites(): Boolean = cardDao.getCardsByStates(
        listOf(CardSyncState.PENDING_DELETE.name, CardSyncState.PENDING_UPLOAD.name)
    ).isNotEmpty()

    private suspend fun freshExternalId(localId: String): String {
        var key: String
        do {
            key = CardExternalId.generateId()
        } while (cardDao.externalIdTaken(key, localId))
        return key
    }

    // Persist before the request so a timeout or process restart cannot change the key.
    private suspend fun prepareUpload(snapshot: CardEntity): CardEntity? = db.withTransaction {
        val current = cardDao.getCardWithDetails(snapshot.localId)?.card
        if (current != snapshot) return@withTransaction null
        val key = CardExternalId.forUpload(snapshot.externalId, snapshot.serverId.isNotBlank())
        if (snapshot.serverId.isNotBlank()) return@withTransaction snapshot
        if (cardDao.externalIdTaken(key, snapshot.localId)) {
            cardDao.upsertCard(snapshot.copy(
                syncState = CardSyncState.ERROR.name,
                lastError = "Совпадение идентификаторов карточек. Сверьте журнал с сайтом."
            ))
            return@withTransaction null
        }
        if (key == snapshot.externalId) return@withTransaction snapshot
        snapshot.copy(externalId = key).also { cardDao.upsertCard(it) }
    }

    private suspend fun syncPendingUploads(): Int = withContext(Dispatchers.IO) {
        // AUD-02 + RC7: pin both owner login AND monotonic sessionToken so logout, A->B->A, or same-login re-login
        // immediately aborts stale network work and never mutates Room under a new session.
        val expectedOwner = currentOwnerLogin()
        val expectedToken = sessionStore.currentSessionToken()
        if (expectedOwner.isBlank()) return@withContext 0
        var uploaded = 0
        val pending = cardDao.getCardsByStates(
            listOf(
                CardSyncState.PENDING_UPLOAD.name,
                CardSyncState.PENDING_DELETE.name,
            )
        )
        val meCaps = if (pending.isEmpty()) null else api.getMe().let {
            if (!it.isSuccessful) throw retrofit2.HttpException(it)
            it.body()
        }
        if (!isSameActiveSession(expectedOwner, expectedToken)) return@withContext uploaded
        val supported = pending.isEmpty() || meCaps?.cardVersions == true
        val serverSupportsRowMappingV1 = meCaps?.rowMappingV1 == true
        val serverSupportsCommonGpsUpdateV1 = meCaps?.commonGpsUpdateV1 == true
        for (bundle in pending) {
            if (!isSameActiveSession(expectedOwner, expectedToken)) return@withContext uploaded
            if (bundle.card.conflictJson.isNotBlank()) continue
            // Stage 4: never upload a card that currently has an isolated working edit session
            if (editSessionDao.hasAnySessionForCard(bundle.card.localId)) continue
            if (!supported) {
                cardDao.acceptUpload(bundle.card, bundle.card.copy(syncState = CardSyncState.ERROR.name,
                    lastError = "Для отправки требуется обновление MobileAPI в 1С"))
                continue
            }
            val card = if (bundle.card.syncState == CardSyncState.PENDING_UPLOAD.name) {
                prepareUpload(bundle.card) ?: continue
            } else bundle.card
            if (card.syncState == CardSyncState.PENDING_UPLOAD.name && bundle.observations.isEmpty()) {
                cardDao.acceptUpload(card, card.copy(syncState = CardSyncState.ERROR.name,
                    lastError = "Нет встреч. Проверьте карточку перед отправкой."))
                continue
            }
            inFlightUploadCardIds.add(card.localId)
            try {
            if (card.syncState == CardSyncState.PENDING_DELETE.name) {
                if (card.serverId.isBlank() && card.number.isBlank()) {
                    cardDao.deleteCardLocally(card.localId)
                    uploaded++
                    continue
                }
                val res = runCatching {
                    api.markDeleteCard(
                        MarkDeleteRequestDto(
                    expectedVersion = card.serverVersion,
                            id = card.serverId,
                            externalId = card.externalId,
                            number = card.number,
                            date = card.dateIso,
                        )
                    )
                }
                res.onSuccess { dto ->
                    if (dto.ok && dto.version.isNotBlank() && dto.id.isNotBlank() && (card.serverId.isBlank() || card.serverId == dto.id)) {
                        cardDao.acceptUpload(card,
                            card.copy(
                                serverId = dto.id.ifBlank { card.serverId },
                                number = dto.number.ifBlank { card.number },
                                deletionMark = true,
                                posted = false,
                                modifiedAt = dto.modifiedAt, serverVersion = dto.version,
                                syncState = CardSyncState.SYNCED.name,
                                pendingOperationId = "",
                                lastError = "",
                            )
                        )
                        uploaded++
                    } else {
                        cardDao.acceptUpload(card, card.copy(syncState = CardSyncState.ERROR.name, lastError = dto.error.ifBlank { "Сервер отклонил операцию" }))
                    }
                }.onFailure { err ->
                    if (err is kotlinx.coroutines.CancellationException) throw err
                    val httpErr = err as? retrofit2.HttpException
                    val status = httpErr?.code()
                    val rawErr = httpErr?.response()?.errorBody()?.string().orEmpty()
                    if (status == 409) {
                        handleHttp409(card, rawErr)
                        return@onFailure
                    }
                    if (status == 403) {
                        val parsedErr = parseApiError(rawErr)
                        cardDao.acceptUpload(card, card.copy(
                            syncState = CardSyncState.ERROR.name,
                            lastError = parsedErr?.error?.ifBlank { null } ?: "Недостаточно прав для изменения этой карточки (HTTP 403).",
                        ))
                        return@onFailure
                    }
                    val kind = ru.rubirds.app.data.remote.classifyWriteFailure(err, status)
                    when (kind) {
                        ru.rubirds.app.data.remote.WriteFailureKind.AUTH_ERROR -> {
                            cardDao.acceptUpload(card, card.copy(
                                syncState = CardSyncState.ERROR.name,
                                lastError = "Требуется повторный вход (HTTP $status).",
                            ))
                            return@withContext uploaded
                        }
                        ru.rubirds.app.data.remote.WriteFailureKind.AMBIGUOUS_RECONCILE -> {
                            cardDao.acceptUpload(card, card.copy(
                                syncState = CardSyncState.NEEDS_RECONCILIATION.name,
                                lastError = uncertainWriteMessage(status, parseApiError(rawErr), err),
                            ))
                        }
                        ru.rubirds.app.data.remote.WriteFailureKind.PRE_SEND_RETRY -> {
                            cardDao.acceptUpload(card, card.copy(
                                syncState = card.syncState,
                                lastError = formatSyncError(err, status, rawErr, bundle.observations),
                            ))
                        }
                        else -> {
                            cardDao.acceptUpload(card, card.copy(
                                syncState = CardSyncState.ERROR.name,
                                lastError = formatSyncError(err, status, rawErr, bundle.observations),
                            ))
                        }
                    }
                }
            } else {
                // Stage 2 + BUG-03 + BUG-10 + BUG-11 + BUG-15 + BUG-20 + T36:
                // Targeted GET backfill for unknown gpsInHeader and/or SERVER_UNRESOLVED observations,
                // applied atomically in a single transaction, then re-read as the exact uploadSnapshot
                // so backfill itself NEVER causes a second POST or snapshot mismatch.
                var uploadCard = card
                var currentObsList = bundle.observations.sortedBy { it.sortOrder }
                val hasUnresolvedRows = uploadCard.serverId.isNotBlank() && currentObsList.any { obs ->
                    obs.origin != ObservationOrigin.LOCAL_NEW.name &&
                        !isObservationLinkedToVersion(obs, uploadCard.serverVersion)
                }
                val needsRowIndexBackfill = serverSupportsRowMappingV1 && hasUnresolvedRows
                var probedRemote: ServerCardDto? = null
                if (uploadCard.serverId.isNotBlank() && (uploadCard.gpsInHeader == null || needsRowIndexBackfill)) {
                    val probe = runCatching { api.getObservations(id = uploadCard.serverId, limit = 1) }.getOrNull()
                    val remote = if (probe != null && probe.ok && probe.targeted && probe.matchState == "FOUND" && probe.items.size == 1 && probe.items[0].id == uploadCard.serverId) {
                        probe.items[0]
                    } else null
                    probedRemote = remote
                    if (remote != null && remote.version == uploadCard.serverVersion) {
                        val rowsToMatch = currentObsList.filter { obs ->
                            obs.origin != ObservationOrigin.LOCAL_NEW.name &&
                                !isObservationLinkedToVersion(obs, uploadCard.serverVersion)
                        }
                        val matched = if (needsRowIndexBackfill && remote.observations != null && rowsToMatch.isNotEmpty()) {
                            matchObservationRowIndicesUniquely(rowsToMatch, remote.observations)
                        } else null
                        val updatedBundle = backfillCardBeforeUpload(
                            localId = uploadCard.localId,
                            expectedOwner = currentOwnerLogin(),
                            expectedVersion = uploadCard.serverVersion,
                            expectedUpdatedAt = uploadCard.updatedLocallyAt,
                            expectedObsIds = currentObsList.map { it.localObsId },
                            newGpsInHeader = if (uploadCard.gpsInHeader == null) remote.gpsInHeader else null,
                            matchedRowIndices = matched,
                        )
                        if (updatedBundle != null) {
                            uploadCard = updatedBundle.card
                            currentObsList = updatedBundle.observations.sortedBy { it.sortOrder }
                        }
                    }
                }
                val effectiveGpsInHeader = uploadCard.gpsInHeader
                if (uploadCard.serverId.isNotBlank() && effectiveGpsInHeader == null) {
                    // BUG-03 + BUG-15: NEVER bypass GPS mode check, and preserve PENDING_UPLOAD queue intact until mode is known
                    cardDao.acceptUpload(uploadCard, uploadCard.copy(
                        syncState = CardSyncState.PENDING_UPLOAD.name,
                        lastError = "Ожидание подтверждения режима координат с сервера.",
                    ))
                    continue
                }
                var sendUpdateCommonGps = false
                var sendNewCommonGps = ""
                if (effectiveGpsInHeader == true) {
                    val common = analyzeCommonGps(true, currentObsList)
                    if (common !is CommonGpsState.CommonConsistent && common !is CommonGpsState.CommonUnrecognized) {
                        cardDao.acceptUpload(uploadCard, uploadCard.copy(
                            syncState = CardSyncState.ERROR.name,
                            lastError = "В карточке с общими координатами значения GPS отсутствуют или противоречат друг другу. Исправьте карточку в 1С.",
                        ))
                        continue
                    }
                    val isGuaranteedLocal = isGuaranteedLocalOnlyCard(uploadCard)
                    if (!isGuaranteedLocal && uploadCard.commonGpsUpdatePending) {
                        if (!serverSupportsCommonGpsUpdateV1 || !serverSupportsRowMappingV1) {
                            cardDao.acceptUpload(uploadCard, uploadCard.copy(
                                syncState = CardSyncState.ERROR.name,
                                lastError = "Сервер не поддерживает безопасное изменение общей точки карточки. Изменения сохранены на телефоне — обновите сервер 1С или верните прежние координаты.",
                            ))
                            continue
                        }
                        if (common is CommonGpsState.CommonConsistent) {
                            sendUpdateCommonGps = true
                            sendNewCommonGps = common.sharedRawGps
                        } else {
                            cardDao.acceptUpload(uploadCard, uploadCard.copy(
                                syncState = CardSyncState.ERROR.name,
                                lastError = "Новая общая точка карточки имеет некорректный формат координат.",
                            ))
                            continue
                        }
                    }
                }
                // BUG-20 + BUG-10 + BUG-26: NEVER upload an existing server card with unresolved rows,
                // REGARDLESS of whether the server advertises rowMappingV1 (protects against old/rolled-back 1C servers too!).
                val stillUnresolved = uploadCard.serverId.isNotBlank() && currentObsList.any { obs ->
                    obs.origin != ObservationOrigin.LOCAL_NEW.name &&
                        !isObservationLinkedToVersion(obs, uploadCard.serverVersion)
                }
                if (stillUnresolved) {
                    val reason = if (!serverSupportsRowMappingV1) {
                        "Сервер не поддерживает безопасное сопоставление строк. Изменения сохранены на телефоне."
                    } else {
                        "Не удалось сопоставить встречи. Изменения сохранены на телефоне"
                    }
                    val wrappedConflict = probedRemote?.let { rem ->
                        runCatching {
                            NetworkModule.json.encodeToString(
                                ApiErrorDto(
                                    ok = false,
                                    error = reason,
                                    errorCode = "VERSION_CONFLICT",
                                    current = rem,
                                )
                            )
                        }.getOrDefault("")
                    }.orEmpty()
                    val canStoreConflict = wrappedConflict.isNotBlank() && wrappedConflict.toByteArray().size < 850_000
                    cardDao.acceptUpload(uploadCard, uploadCard.copy(
                        syncState = CardSyncState.ERROR.name,
                        conflictJson = if (canStoreConflict) wrappedConflict else uploadCard.conflictJson,
                        lastError = reason,
                    ))
                    continue
                }
                val canUseRowMappingV1 = serverSupportsRowMappingV1
                // Task 02: send track ONLY on authentic first creation; never replace server track on routine edits
                val isFirstAuthenticCreate = uploadCard.serverId.isBlank() && uploadCard.number.isBlank() && uploadCard.serverVersion.isBlank()
                val trackDtos = if (isFirstAuthenticCreate) {
                    bundle.trackPoints.mapNotNull { tp ->
                        ServerTrackPointDto(
                            dt = tp.recordedAtIso,
                            gps = GeoUtils.formatGps(tp.latitude, tp.longitude),
                        )
                    }
                } else emptyList()
                val obsDtos = currentObsList.map { o ->
                    val isNewRow = uploadCard.serverId.isBlank() || o.origin == ObservationOrigin.LOCAL_NEW.name
                    val sourceIdx = if (isNewRow) null else o.serverRowIndex
                    SaveObservationRequestDto(
                        clientRowId = o.localObsId,
                        isNew = isNewRow,
                        sourceRowIndex = sourceIdx,
                        taxonCode = o.taxonCode,
                        count = o.count,
                        note = o.note,
                        gps = o.gps,
                        time = o.timeStr,
                        criterionCode = o.criterionCode,
                        biotopeCode = o.biotopeCode,
                        notWild = o.notWild,
                    )
                }
                val obsNames = uploadCard.observersCsv.split(',').map { it.trim() }.filter { it.isNotEmpty() }
                val req = SaveCardRequestDto(
                    expectedVersion = uploadCard.serverVersion,
                    id = uploadCard.serverId,
                    externalId = uploadCard.externalId,
                    date = uploadCard.dateIso,
                    regionCode = uploadCard.regionCode,
                    biotopeCode = uploadCard.biotopeCode,
                    weatherCode = uploadCard.weatherCode,
                    route = uploadCard.route,
                    comment = uploadCard.comment,
                    routeLengthKm = uploadCard.routeLengthKm,
                    temperature = uploadCard.temperature,
                    fullList = uploadCard.fullList,
                    hideGps = uploadCard.hideGps,
                    noGbif = uploadCard.noGbif,
                    useTrack = uploadCard.useTrack,
                    feeder = uploadCard.feeder,
                    gpsInHeader = effectiveGpsInHeader,
                    rowMappingV1 = canUseRowMappingV1,
                    updateCommonGps = sendUpdateCommonGps,
                    newCommonGps = sendNewCommonGps,
                    observers = obsNames,
                    observations = obsDtos,
                    track = trackDtos,
                    replaceTrack = isFirstAuthenticCreate && trackDtos.isNotEmpty(),
                )
                // Persist uncertainty BEFORE sending. If Room rolls back the acknowledgement
                // or the process dies, sync must reconcile instead of repeating the POST.
                val sending = uploadCard.copy(
                    syncState = CardSyncState.NEEDS_RECONCILIATION.name,
                    lastError = "Нет локального подтверждения отправки. Проверьте отправку перед повтором.",
                )
                val reserved = db.withTransaction {
                    if (cardDao.getCardWithDetails(uploadCard.localId)?.card != uploadCard ||
                        editSessionDao.hasAnySessionForCard(uploadCard.localId)) {
                        false
                    } else {
                        cardDao.upsertCard(sending)
                        true
                    }
                }
                if (!reserved) continue
                uploadCard = sending
                val res = runCatching { api.saveObservationCard(req) }
                if (!isSameActiveSession(expectedOwner, expectedToken)) return@withContext uploaded
                res.onSuccess { dto ->
                    if (dto.ok && dto.version.isNotBlank() && dto.id.isNotBlank() && (uploadCard.serverId.isBlank() || uploadCard.serverId == dto.id)) {
                        val syncedCard = uploadCard.copy(
                            serverId = dto.id,
                            number = dto.number,
                            externalId = dto.externalId.ifBlank { uploadCard.externalId },
                            posted = dto.posted,
                            deletionMark = dto.deletionMark,
                            gpsInHeader = dto.gpsInHeader ?: effectiveGpsInHeader,
                            modifiedAt = dto.modifiedAt,
                            serverVersion = dto.version,
                            syncState = CardSyncState.SYNCED.name,
                            pendingOperationId = "",
                            commonGpsUpdatePending = false,
                            commonGpsBaselineRaw = "",
                            lastError = "",
                        )
                        if (canUseRowMappingV1) {
                            val expectedIds = currentObsList.map { it.localObsId }
                            val mappingRes = validateRowMapping(expectedIds, dto.rowMapping)
                            if (mappingRes.isSuccess) {
                                // BUG-09 + BUG-11 + BUG-27: atomically update version AND observation row links; handle explicit outcome
                                when (cardDao.acceptUploadWithRowMapping(uploadCard, syncedCard, mappingRes.getOrThrow())) {
                                    AcceptUploadOutcome.ACCEPTED_EXACT,
                                    AcceptUploadOutcome.ACCEPTED_IN_FLIGHT_MERGED,
                                    -> uploaded++
                                    AcceptUploadOutcome.CARD_MISSING,
                                    AcceptUploadOutcome.VERSION_CHANGED,
                                    AcceptUploadOutcome.ROW_MISMATCH,
                                    -> Unit // DAO already moved card to NEEDS_RECONCILIATION preserving newer edits
                                }
                            } else {
                                // T34 + BUG-22: server saved document but did not return valid 1..N rowMapping -> NEEDS_RECONCILIATION
                                // Preserve pendingOperationId and never wipe newer local edits
                                cardDao.acceptUpload(
                                    uploadCard,
                                    uploadCard.copy(
                                        serverId = dto.id,
                                        number = dto.number,
                                        externalId = dto.externalId.ifBlank { uploadCard.externalId },
                                        gpsInHeader = dto.gpsInHeader ?: effectiveGpsInHeader,
                                        syncState = CardSyncState.NEEDS_RECONCILIATION.name,
                                        lastError = "Сервер сохранил карточку, но не вернул корректное соответствие строк. Выполните сверку.",
                                    )
                                )
                            }
                        } else {
                            if (cardDao.acceptUpload(uploadCard, syncedCard)) {
                                uploaded++
                            }
                        }
                    } else {
                        cardDao.acceptUpload(uploadCard, uploadCard.copy(syncState = CardSyncState.ERROR.name, lastError = dto.error.ifBlank { "Сервер отклонил операцию" }))
                    }
                }.onFailure { err ->
                    if (err is kotlinx.coroutines.CancellationException) throw err
                    val httpErr = err as? retrofit2.HttpException
                    val status = httpErr?.code()
                    val rawErr = httpErr?.response()?.errorBody()?.string().orEmpty()
                    if (status == 409) {
                        handleHttp409(uploadCard, rawErr)
                        return@onFailure
                    }
                    if (status == 403) {
                        val parsedErr = parseApiError(rawErr)
                        cardDao.acceptUpload(uploadCard, uploadCard.copy(
                            syncState = CardSyncState.ERROR.name,
                            lastError = parsedErr?.error?.ifBlank { null } ?: "Недостаточно прав для изменения этой карточки (HTTP 403).",
                        ))
                        return@onFailure
                    }
                    val kind = ru.rubirds.app.data.remote.classifyWriteFailure(err, status)
                    when (kind) {
                        ru.rubirds.app.data.remote.WriteFailureKind.AUTH_ERROR -> {
                            cardDao.acceptUpload(uploadCard, uploadCard.copy(
                                syncState = CardSyncState.ERROR.name,
                                lastError = "Требуется повторный вход (HTTP $status).",
                            ))
                            return@withContext uploaded
                        }
                        ru.rubirds.app.data.remote.WriteFailureKind.AMBIGUOUS_RECONCILE -> {
                            cardDao.acceptUpload(uploadCard, uploadCard.copy(
                                syncState = CardSyncState.NEEDS_RECONCILIATION.name,
                                lastError = uncertainWriteMessage(status, parseApiError(rawErr), err),
                            ))
                        }
                        ru.rubirds.app.data.remote.WriteFailureKind.PRE_SEND_RETRY -> {
                            cardDao.acceptUpload(uploadCard, uploadCard.copy(
                                syncState = CardSyncState.PENDING_UPLOAD.name,
                                lastError = formatSyncError(err, status, rawErr, currentObsList),
                            ))
                        }
                        else -> {
                            cardDao.acceptUpload(uploadCard, uploadCard.copy(
                                syncState = CardSyncState.ERROR.name,
                                lastError = formatSyncError(err, status, rawErr, currentObsList),
                            ))
                        }
                    }
                }
            }
            } finally {
                inFlightUploadCardIds.remove(card.localId)
            }
        }
        uploaded
    }

    private fun parseApiError(rawErrorBody: String): ApiErrorDto? = runCatching {
        if (rawErrorBody.isBlank()) null else NetworkModule.json.decodeFromString<ApiErrorDto>(rawErrorBody)
    }.getOrNull()

    // Tasks 07 & 10: handle HTTP 409 by specific errorCode (DELETED_CARD / VERSION_CONFLICT / CONFLICT) and large payloads
    private suspend fun handleHttp409(card: CardEntity, rawErr: String) {
        val dto = parseApiError(rawErr)
        when (dto?.errorCode) {
            "DELETED_CARD" -> {
                cardDao.acceptUpload(card, card.copy(
                    syncState = CardSyncState.ERROR.name,
                    conflictJson = "",
                    lastError = "Карточка помечена на удаление в 1С. Локальные исправления сохранены.",
                ))
            }
            "CONFLICT" -> {
                cardDao.acceptUpload(card, card.copy(
                    syncState = CardSyncState.ERROR.name,
                    conflictJson = "",
                    lastError = dto.error.ifBlank { "Ключ карточки неоднозначен. Автоматическое объединение запрещено." },
                ))
            }
            else -> {
                val remote = parseConflict(card, rawErr)
                when {
                    remote != null && rawErr.toByteArray().size < 850_000 -> {
                        cardDao.acceptUpload(card, card.copy(
                            syncState = CardSyncState.ERROR.name,
                            conflictJson = rawErr,
                            lastError = "Версии различаются. Нажмите «Сравнить версии».",
                        ))
                    }
                    remote != null -> {
                        // Task 07: payload too large for Room column -> keep local edits and offer targeted reconciliation
                        cardDao.acceptUpload(card, card.copy(
                            syncState = CardSyncState.NEEDS_RECONCILIATION.name,
                            conflictJson = "",
                            lastError = "Версии различаются, но серверная карточка слишком велика для локального кэша. Нажмите «Проверить отправку» или сверьте на сайте.",
                        ))
                    }
                    else -> {
                        cardDao.acceptUpload(card, card.copy(
                            syncState = CardSyncState.NEEDS_RECONCILIATION.name,
                            conflictJson = "",
                            lastError = "Версии различаются. Нажмите «Проверить отправку» для загрузки серверной версии.",
                        ))
                    }
                }
            }
        }
    }

    // Task 09: format sync error including 1-based row number and species name when server reports row/field
    private fun formatSyncError(
        err: Throwable,
        status: Int?,
        rawErrorBody: String,
        observations: List<ObservationEntity> = emptyList(),
    ): String {
        if (err is java.io.IOException) return "Нет связи. Повторим автоматически."
        val dto = parseApiError(rawErrorBody)
        val rowNum = dto?.row
        val rowPrefix = if (rowNum != null && rowNum > 0) {
            val isTrack = dto.field?.startsWith("track") == true
            if (isTrack) {
                "Точка трека $rowNum: "
            } else {
                val spName = observations.sortedBy { it.sortOrder }.getOrNull(rowNum - 1)?.ruName.orEmpty()
                if (spName.isNotBlank()) "Строка $rowNum ($spName): " else "Строка $rowNum: "
            }
        } else ""
        val serverMsg = when {
            dto != null && dto.error.isNotBlank() && dto.errorCode.isNotBlank() && !dto.error.contains(dto.errorCode) ->
                "$rowPrefix${dto.error} (${dto.errorCode})"
            dto != null && dto.error.isNotBlank() -> "$rowPrefix${dto.error}"
            dto != null && dto.errorCode.isNotBlank() -> "$rowPrefix${dto.errorCode}"
            rawErrorBody.isNotBlank() -> rawErrorBody.trim().take(180)
            else -> ""
        }
        return when {
            status == 429 -> "Слишком много запросов (HTTP 429). Повторим автоматически."
            status != null && status >= 500 -> if (serverMsg.isNotBlank()) "Ошибка сервера (HTTP $status): $serverMsg" else "Ошибка сервера (HTTP $status). Повторим автоматически."
            status != null && serverMsg.isNotBlank() -> serverMsg
            status != null -> "HTTP $status"
            else -> err.message ?: "Ошибка отправки"
        }
    }

    // T36: atomic transactional backfill of gpsInHeader and/or serverRowIndex before POST,
    // re-checking owner, serverVersion, updatedLocallyAt, and exact observation IDs.
    private suspend fun backfillCardBeforeUpload(
        localId: String,
        expectedOwner: String,
        expectedVersion: String,
        expectedUpdatedAt: Long,
        expectedObsIds: List<String>,
        newGpsInHeader: Boolean?,
        matchedRowIndices: Map<String, Int>?,
    ): CardWithObservations? = db.withTransaction {
        if (currentOwnerLogin() != expectedOwner) return@withTransaction null
        val latest = cardDao.getCardWithDetails(localId) ?: return@withTransaction null
        if (latest.card.serverVersion != expectedVersion ||
            latest.card.updatedLocallyAt != expectedUpdatedAt ||
            latest.observations.sortedBy { it.sortOrder }.map { it.localObsId } != expectedObsIds
        ) {
            return@withTransaction null
        }
        if (newGpsInHeader != null && latest.card.gpsInHeader == null) {
            cardDao.updateGpsInHeaderIfVersionMatches(localId, expectedVersion, newGpsInHeader)
        }
        if (!matchedRowIndices.isNullOrEmpty()) {
            for ((obsId, rIdx) in matchedRowIndices) {
                val updated = cardDao.updateObservationRowLink(
                    cardLocalId = localId,
                    localObsId = obsId,
                    rowIndex = rIdx,
                    origin = ObservationOrigin.SERVER_LINKED.name,
                    rowIndexVersion = expectedVersion,
                )
                if (updated != 1) {
                    throw IllegalStateException("Backfill mismatch for obs=$obsId in card=$localId")
                }
            }
        }
        cardDao.getCardWithDetails(localId)
    }

    suspend fun resolveConflict(snapshot: CardEntity, useServer: Boolean): Result<Boolean> = db.withTransaction {
        val bundle = cardDao.getCardWithDetails(snapshot.localId)
            ?: return@withTransaction Result.failure(IllegalStateException("Карточка изменилась. Сравните версии ещё раз."))
        val c = bundle.card
        if (c != snapshot) {
            return@withTransaction Result.failure(IllegalStateException("Карточка изменилась. Сравните версии ещё раз."))
        }
        val remote = parseConflict(c, c.conflictJson)
            ?: return@withTransaction Result.failure(IllegalStateException("Не удалось прочитать серверную версию. Выполните сверку."))
        if (useServer) {
            // R12 + BUG-12: preserve known local completedAt & reject incomplete remote payload
            val outcome = saveRemote(c.localId, remote, preservedCompletedAt = c.completedAt, preservedGpsInHeader = c.gpsInHeader)
            if (outcome != SaveRemoteOutcome.WRITTEN) {
                return@withTransaction Result.failure(IllegalStateException("Серверная версия неполна или повреждена. Локальные данные сохранены."))
            }
            Result.success(true)
        } else {
            // BUG-13 + T27 + T40: validate 3-way row mapping completely in memory BEFORE mutating Room!
            // If remote is incomplete, rows were added/modified ambiguously, or mapping fails,
            // keep serverVersion, indices, conflictJson, and queue completely untouched.
            val remoteObs = remote.observations
                ?: return@withTransaction Result.failure(IllegalStateException("Версии встреч различаются. Сравните их перед отправкой"))
            if (!validateServerObservationRowIndices(remoteObs, requireExplicitRowIndices = true)) {
                return@withTransaction Result.failure(IllegalStateException("Версии встреч различаются. Сравните их перед отправкой"))
            }
            val existingLocalRows = bundle.observations.filter { it.origin != ObservationOrigin.LOCAL_NEW.name }
            if (existingLocalRows.size != remoteObs.size) {
                return@withTransaction Result.failure(IllegalStateException("Версии встреч различаются. Сравните их перед отправкой"))
            }
            val matched = if (existingLocalRows.isEmpty()) {
                emptyMap()
            } else {
                matchObservationRowIndicesUniquely(existingLocalRows, remoteObs)
                    ?: return@withTransaction Result.failure(IllegalStateException("Версии встреч различаются. Сравните их перед отправкой"))
            }
            if (matched.size != existingLocalRows.size) {
                return@withTransaction Result.failure(IllegalStateException("Версии встреч различаются. Сравните их перед отправкой"))
            }
            // All checks passed -> apply atomically in one transaction
            for ((obsId, rIdx) in matched) {
                val updated = cardDao.updateObservationRowLink(
                    cardLocalId = c.localId,
                    localObsId = obsId,
                    rowIndex = rIdx,
                    origin = ObservationOrigin.SERVER_LINKED.name,
                    rowIndexVersion = remote.version,
                )
                if (updated != 1) {
                    throw IllegalStateException("Failed to re-link obs=$obsId during conflict resolution")
                }
            }
            cardDao.upsertCard(c.copy(
                serverId = remote.id,
                serverVersion = remote.version,
                number = remote.number,
                externalId = remote.externalId,
                gpsInHeader = remote.gpsInHeader ?: c.gpsInHeader,
                conflictJson = "",
                lastError = "",
                pendingOperationId = UUID.randomUUID().toString(),
                syncState = if (c.deletionMark) CardSyncState.PENDING_DELETE.name else CardSyncState.PENDING_UPLOAD.name,
            ))
            Result.success(false)
        }
    }

    private suspend fun saveRemote(
        localId: String,
        sc: ServerCardDto,
        preservedCompletedAt: Long = 0L,
        preservedGpsInHeader: Boolean? = null,
    ): SaveRemoteOutcome {
        // BUG-12 + BUG-19 + BUG-22: verify completeness across ALL import paths (missing observations/track or invalid rowIndex must not wipe local data or advance cursor)
        if (sc.id.isBlank() || sc.date.isBlank() || sc.version.isBlank()) {
            return SaveRemoteOutcome.REJECTED_INVALID
        }
        val remoteObs = sc.observations ?: return SaveRemoteOutcome.REJECTED_INVALID
        val remoteTrack = sc.track ?: return SaveRemoteOutcome.REJECTED_INVALID
        for (o in remoteObs) {
            if ((o.taxonCode.isBlank() && o.ru.isBlank()) || o.count < 0) {
                return SaveRemoteOutcome.REJECTED_INVALID
            }
        }
        if (!validateServerObservationRowIndices(remoteObs, requireExplicitRowIndices = false)) {
            return SaveRemoteOutcome.REJECTED_INVALID
        }
        val parsedTrack = ArrayList<TrackPointEntity>(remoteTrack.size)
        for (tp in remoteTrack) {
            val parsed = GeoUtils.resolveGps(tp.gps)
            if (parsed !is ru.rubirds.app.util.GpsParseResult.Valid) return SaveRemoteOutcome.REJECTED_INVALID
            parsedTrack.add(
                TrackPointEntity(
                    cardLocalId = localId,
                    recordedAtIso = tp.dt,
                    latitude = parsed.lat,
                    longitude = parsed.lon,
                )
            )
        }
        val cardEntity = CardEntity(
            localId = localId,
            serverId = sc.id,
            number = sc.number,
            externalId = sc.externalId,
            dateIso = sc.date,
            modifiedAt = sc.modifiedAt, serverVersion = sc.version,
            regionCode = sc.regionCode,
            biotopeCode = sc.biotopeCode,
            weatherCode = sc.weatherCode,
            route = sc.route,
            comment = sc.comment,
            routeLengthKm = sc.routeLengthKm,
            temperature = sc.temperature,
            fullList = sc.fullList,
            hideGps = sc.hideGps,
            noGbif = sc.noGbif,
            useTrack = sc.useTrack,
            feeder = sc.feeder,
            temporarilyHidden = sc.temporarilyHidden,
            gpsInHeader = sc.gpsInHeader ?: preservedGpsInHeader,
            posted = sc.posted,
            deletionMark = sc.deletionMark,
            observersCsv = sc.observers.joinToString(", "),
            syncState = CardSyncState.SYNCED.name,
            lifecycle = CardLifecycle.COMPLETED.name,
            completedAt = preservedCompletedAt,
            pendingOperationId = "",
            commonGpsUpdatePending = false,
            commonGpsBaselineRaw = "",
            lastError = "",
        )
        // BUG-20: NEVER fabricate serverRowIndex from array position (idx + 1).
        // Explicit rowIndex -> SERVER_LINKED + rowIndexVersion = sc.version; absent -> SERVER_UNRESOLVED.
        val obsEntities = remoteObs.mapIndexed { idx, o ->
            val parsed = GeoUtils.parseGps(o.gps)
            val explicitRowIndex = o.rowIndex?.takeIf { it >= 1 }
            ObservationEntity(
                localObsId = "${localId}_$idx",
                cardLocalId = localId,
                sortOrder = idx,
                taxonCode = o.taxonCode,
                ruName = o.ru,
                latName = o.lat,
                count = normalizeLegacyServerCount(o.count),
                note = o.note,
                gps = o.gps,
                latitude = parsed?.lat,
                longitude = parsed?.lon,
                timeStr = o.time,
                criterionCode = o.criterionCode,
                biotopeCode = o.biotopeCode,
                notWild = o.notWild,
                serverRowIndex = explicitRowIndex,
                origin = if (explicitRowIndex != null) ObservationOrigin.SERVER_LINKED.name else ObservationOrigin.SERVER_UNRESOLVED.name,
                rowIndexVersion = if (explicitRowIndex != null) sc.version else "",
            )
        }
        cardDao.saveServerCard(cardEntity, obsEntities, parsedTrack)
        return SaveRemoteOutcome.WRITTEN
    }

    val journalProgress = MutableStateFlow("")

    suspend fun pullServerObservations(fullRefresh: Boolean = false): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            val expectedOwner = currentOwnerLogin()
            val expectedToken = sessionStore.currentSessionToken()
            if (expectedOwner.isBlank()) throw IllegalStateException("Сессия завершена.")
            val since = if (fullRefresh) null else prefsStore.state.value.lastObservationsSyncIso.ifBlank { null }
            val limit = 200
            var written = 0
            var rejectedInvalid = 0
            val seen = hashSetOf<String>()
            suspend fun fetch(offset: Int, size: Int): ObservationsPageResponseDto {
                try {
                    return api.getObservations(since = since, limit = size, offset = offset)
                } catch (e: Exception) {
                    if (size <= 10 || !(e is java.net.SocketTimeoutException ||
                            (e is retrofit2.HttpException && e.code() in 500..504))) throw e
                    val step = if (size == 200) 50 else 10
                    val head = fetch(offset, step)
                    val rows = head.items.toMutableList()
                    for (pos in offset + step until minOf(offset + size, head.total) step step) {
                        val part = fetch(pos, step)
                        check(part.ok && part.offset == pos && part.total == head.total)
                        rows.addAll(part.items)
                    }
                    return head.copy(limit = size, items = rows)
                }
            }
            val first = fetch(0, limit)
            val total = first.total
            suspend fun applyPage(offset: Int, page: ObservationsPageResponseDto) {
                check(validJournalPage(page, offset, total, limit, seen)) {
                    "Состав журнала изменился. Повторите синхронизацию"
                }
                if (page.items.isEmpty()) return
                if (!isSameActiveSession(expectedOwner, expectedToken)) {
                    throw kotlinx.coroutines.CancellationException("Сессия пользователя изменена во время загрузки журнала.")
                }
                db.withTransaction {
                    if (!isSameActiveSession(expectedOwner, expectedToken)) {
                        throw kotlinx.coroutines.CancellationException("Сессия пользователя изменена во время загрузки журнала.")
                    }
                    for (sc in page.items) {
                        val existing = cardDao.findByServerId(sc.id)
                            ?: sc.externalId.takeIf { it.isNotBlank() }?.let {
                                cardDao.findByExternalId(it)?.takeIf { row -> row.serverId.isBlank() }
                            }
                        // R01-R02: NEVER overwrite local observations/track/deletionMark of a card with an unresolved operation!
                        // Store the fetched server edition separately in conflictJson so the user can compare both versions safely.
                        if (existing != null && existing.syncState == CardSyncState.NEEDS_RECONCILIATION.name) {
                            val identityMatches = (existing.serverId.isNotBlank() && existing.serverId == sc.id) ||
                                (existing.serverId.isBlank() && existing.externalId.isNotBlank() && existing.externalId == sc.externalId)
                            if (identityMatches) {
                                val wrapped = runCatching {
                                    NetworkModule.json.encodeToString(
                                        ApiErrorDto(ok = false, error = "Требуется сверка версий", errorCode = "VERSION_CONFLICT", current = sc)
                                    )
                                }.getOrDefault("")
                                val canStore = wrapped.isNotBlank() && wrapped.toByteArray().size < 900_000
                                cardDao.upsertCard(
                                    existing.copy(
                                        conflictJson = if (canStore) wrapped else existing.conflictJson,
                                        lastError = "Найдена серверная версия. Нажмите «Сравнить версии» для подтверждения.",
                                    )
                                )
                            }
                            continue
                        }
                        if (existing != null && editSessionDao.hasAnySessionForCard(existing.localId)) {
                            // Stage 4: protect base edition while user has an active edit session (SKIPPED_BY_POLICY)
                            if (existing.gpsInHeader == null && sc.gpsInHeader != null && existing.serverVersion == sc.version) {
                                cardDao.updateGpsInHeaderIfVersionMatches(existing.localId, existing.serverVersion, sc.gpsInHeader)
                            }
                            continue
                        }
                        if (!shouldImport(existing, sc)) {
                            // Stage 2: backfill missing gpsInHeader when server version is unchanged (SKIPPED_BY_POLICY)
                            if (existing != null && existing.gpsInHeader == null && sc.gpsInHeader != null && existing.serverVersion == sc.version) {
                                cardDao.updateGpsInHeaderIfVersionMatches(existing.localId, existing.serverVersion, sc.gpsInHeader)
                            }
                            continue
                        }
                        when (
                            saveRemote(
                                existing?.localId ?: sc.id,
                                sc,
                                preservedCompletedAt = existing?.completedAt ?: 0L,
                                preservedGpsInHeader = existing?.gpsInHeader,
                            )
                        ) {
                            SaveRemoteOutcome.WRITTEN -> written++
                            SaveRemoteOutcome.SKIPPED_BY_POLICY -> Unit
                            SaveRemoteOutcome.REJECTED_INVALID -> rejectedInvalid++
                        }
                    }
                }
                journalProgress.value = "Карточки · " + seen.size + " из " + total
            }
            applyPage(0, first)
            // Bound concurrent 1C reads. Keep only two decoded pages in memory.
            for (start in limit until total step (2 * limit)) coroutineScope {
                val secondOffset = start + limit
                val second = if (secondOffset < total) async {
                    fetch(secondOffset, limit)
                } else null
                applyPage(start, fetch(start, limit))
                if (second != null) applyPage(secondOffset, second.await())
            }
            check(seen.size == total)
            // BUG-19 + T41 + AUD-02 + RC7: NEVER advance lastObservationsSyncIso if ANY card was rejected or session changed!
            if (!isSameActiveSession(expectedOwner, expectedToken)) {
                throw kotlinx.coroutines.CancellationException("Сессия пользователя изменена во время загрузки журнала.")
            }
            if (rejectedInvalid > 0) {
                throw IllegalStateException("Загружено карточек: $written, пропущено некорректных: $rejectedInvalid. Повторите синхронизацию.")
            }
            if (first.serverTime.isNotBlank()) {
                prefsStore.update { it.copy(lastObservationsSyncIso = first.serverTime) }
            }
            written
        }
    }

    suspend fun syncAll(fullObservations: Boolean = false): Result<String> = syncMutex.withLock {
        journalProgress.value = "Проверяю обновления…"
        try {
            syncLocked(fullObservations)
        } finally {
            journalProgress.value = ""
        }
    }

    private suspend fun syncLocked(fullObservations: Boolean): Result<String> = coroutineScope {
        val prefs = prefsStore.state.value
        val needCatalog = !prefs.regionalStatusLoaded || !prefs.hybridFlagsLoaded || fullObservations || catalogDao.countTaxons() == 0 ||
            (System.currentTimeMillis() - prefs.lastCatalogsSyncAt > 12 * 3600_000L)
        val notes = mutableListOf<String>()
        var anyNetworkOk = false
        var firstError: Throwable? = null
        if (needCatalog) {
            journalProgress.value = "Справочники и чеклисты…"
            val catRes = syncCatalogs()
            catRes.onSuccess { updated ->
                anyNetworkOk = true
                if (updated) notes += "справочники обновлены"
            }.onFailure { err ->
                firstError = err
                ru.rubirds.app.data.remote.NetworkErrorMapper.logDiagnostic("RuBirdsSync", "syncCatalogs", err)
                notes += "справочники: " + ru.rubirds.app.data.remote.NetworkErrorMapper.toUserMessage(err)
            }
        }
        journalProgress.value = "Обмен карточками…"
        val uploaded = try {
            syncPendingUploads()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (err: Exception) {
            firstError = firstError ?: err
            ru.rubirds.app.data.remote.NetworkErrorMapper.logDiagnostic("RuBirdsSync", "syncPendingUploads", err)
            notes += "отправка: " + ru.rubirds.app.data.remote.NetworkErrorMapper.toUserMessage(err)
            0
        }
        if (uploaded > 0) {
            anyNetworkOk = true
            notes += "выгружено: $uploaded"
        }
        val statistics = async { syncPersonalStats() }
        val pulled = pullServerObservations(fullRefresh = fullObservations)
        pulled.onSuccess { cnt ->
            anyNetworkOk = true
            if (cnt > 0) notes += "карточек: $cnt"
        }.onFailure { err ->
            firstError = firstError ?: err
        }

        journalProgress.value = "Статистика…"
        val statsRes = statistics.await()
        statsRes.onSuccess {
            anyNetworkOk = true
        }.onFailure { err ->
            firstError = firstError ?: err
        }

        if (cardDao.getCardsByStates(listOf(CardSyncState.ERROR.name)).isNotEmpty()) {
            notes += "ошибки отправки — откройте журнал"
        }
        if (hasPendingWrites()) notes += "есть неотправленные изменения"
        if (pulled.isFailure) notes += "журнал не обновлён"
        if (statsRes.isFailure) notes += "статистика не обновлена"
        if (anyNetworkOk) {
            Result.success(
                if (notes.isEmpty()) "Данные актуальны"
                else notes.joinToString(" · ")
            )
        } else {
            Result.failure(firstError ?: IllegalStateException("Нет связи с сервером"))
        }
    }

    suspend fun getChecklistTaxonsForRegion(regionCode: String): List<RegionalChecklistEntryEntity> =
        withContext(Dispatchers.IO) {
            if (regionCode.isBlank()) emptyList() else catalogDao.getChecklistForRegion(regionCode)
        }

    suspend fun getEffectiveChecklistForRegion(
        regionCode: String,
        regions: List<RegionEntity>,
    ): Pair<String, List<RegionalChecklistEntryEntity>> = withContext(Dispatchers.IO) {
        if (regionCode.isBlank()) return@withContext "" to emptyList()
        val byCode = regions.associateBy { it.code }
        val start = byCode[regionCode]
        val direct = catalogDao.getChecklistForRegion(regionCode)
        if (direct.isNotEmpty() || start == null) {
            return@withContext (start?.name.orEmpty()) to direct
        }
        val root = ru.rubirds.app.ui.components.rootCountryOf(start, byCode)
        var cur: RegionEntity = start
        val visited = mutableSetOf(cur.code)
        while (cur.parentCode.isNotBlank()) {
            val parent = byCode[cur.parentCode] ?: break
            if (!visited.add(parent.code)) break
            if (parent.code == root.code) break
            val parentList = catalogDao.getChecklistForRegion(parent.code)
            if (parentList.isNotEmpty()) {
                return@withContext parent.name to parentList
            }
            cur = parent
        }
        start.name to emptyList()
    }

    suspend fun getCountryChecklistForRegion(
        regionCode: String,
        regions: List<RegionEntity>,
    ): Pair<String, List<RegionalChecklistEntryEntity>> = withContext(Dispatchers.IO) {
        if (regionCode.isBlank()) return@withContext "" to emptyList()
        val byCode = regions.associateBy { it.code }
        val start = byCode[regionCode] ?: return@withContext "" to emptyList()
        val root = ru.rubirds.app.ui.components.rootCountryOf(start, byCode)
        root.name to catalogDao.getChecklistForRegion(root.code)
    }

    // Task 06: targeted read-only reconciliation for a single card via GET observations?id=... or ?externalId=...
    // Never applies since, never moves journal cursor, never replays POST automatically.
    suspend fun reconcileSingleCard(localId: String): Result<String> = syncMutex.withLock {
        val expectedOwner = currentOwnerLogin()
        val expectedToken = sessionStore.currentSessionToken()
        if (expectedOwner.isBlank()) {
            return@withLock Result.failure(IllegalStateException("Необходимо войти в аккаунт."))
        }
        val current = cardDao.getCardWithDetails(localId)?.card
            ?: return@withLock Result.failure(IllegalStateException("Карточка не найдена."))
        if (current.syncState != CardSyncState.NEEDS_RECONCILIATION.name && current.conflictJson.isBlank()) {
            return@withLock Result.success("Карточка не требует сверки.")
        }
        journalProgress.value = "Адресная сверка карточки с сервером…"
        try {
            val supportsTargeted = runCatching {
                val meResp = api.getMe()
                meResp.isSuccessful && meResp.body()?.let { it.ok && it.targetedCardLookup } == true
            }.getOrDefault(false)

            // Older clients could keep a longer ID locally. Lookup and retry must use the same
            // key that 1C persists and prepareUpload sends. Never invent a key during reconciliation.
            val lookupKey = current.externalId.takeIf { it.isNotBlank() }
                ?.let { CardExternalId.forUpload(it, hasServerId = false) }
            if (supportsTargeted && (current.serverId.isNotBlank() || lookupKey != null)) {
                val resp = withContext(Dispatchers.IO) {
                    runCatching {
                        api.getObservations(
                            id = current.serverId.ifBlank { null },
                            externalId = if (current.serverId.isBlank()) lookupKey else null,
                        )
                    }
                }.getOrElse { err ->
                    return@withLock Result.failure(err)
                }
                // Guard against old server ignoring id/externalId and returning a normal journal page
                if (!resp.ok || !resp.targeted) {
                    return@withLock Result.failure(IllegalStateException("Сервер не вернул адресный ответ сверки. Локальные данные сохранены."))
                }
                return@withLock when (resp.matchState) {
                    "FOUND" -> {
                        val sc = resp.items.singleOrNull()
                            ?: return@withLock Result.failure(IllegalStateException("Некорректный адресный ответ сервера."))
                        val identityOk = (current.serverId.isNotBlank() && current.serverId == sc.id) ||
                            (current.serverId.isBlank() && lookupKey != null && lookupKey == sc.externalId)
                        if (!identityOk || sc.id.isBlank() || sc.version.isBlank()) {
                            return@withLock Result.failure(IllegalStateException("Идентификатор серверной карточки не совпадает. Автоматическое объединение запрещено."))
                        }
                        val wrapped = runCatching {
                            NetworkModule.json.encodeToString(
                                ApiErrorDto(ok = false, error = "Сверка версий", errorCode = "VERSION_CONFLICT", current = sc)
                            )
                        }.getOrDefault("")
                        if (!isSameActiveSession(expectedOwner, expectedToken)) {
                            return@withLock Result.failure(IllegalStateException("Сессия пользователя изменена во время сверки."))
                        }
                        if (wrapped.isNotBlank() && wrapped.toByteArray().size < 850_000) {
                            val stored = updateReconciledCard(current, expectedOwner, expectedToken) {
                                it.copy(
                                    externalId = if (it.serverId.isBlank()) requireNotNull(lookupKey) else it.externalId,
                                    conflictJson = wrapped,
                                    lastError = "Серверная версия получена. Нажмите «Сравнить версии» для явного выбора.",
                                )
                            }
                            stored.map { "Серверная версия получена. Нажмите «Сравнить версии» в журнале." }
                        } else {
                            Result.success("Серверная версия найдена (№ ${sc.number}, строк: ${sc.observations.orEmpty().size}), но слишком велика для локального кэша. Сверьте на сайте.")
                        }
                    }
                    "NOT_FOUND" -> {
                        if (resp.total != 0 || resp.items.isNotEmpty()) {
                            return@withLock Result.failure(IllegalStateException("Сервер вернул противоречивый результат сверки. Локальные данные сохранены."))
                        }
                        if (lookupKey == null || current.serverId.isNotBlank() || current.number.isNotBlank() ||
                            current.serverVersion.isNotBlank() || current.deletionMark || current.conflictJson.isNotBlank()
                        ) {
                            return@withLock Result.success("Серверная карточка не найдена. Локальные данные сохранены. Сверьте её в 1С.")
                        }
                        updateReconciledCard(current, expectedOwner, expectedToken) {
                            it.copy(
                                externalId = lookupKey,
                                syncState = CardSyncState.FINISHED.name,
                                lifecycle = CardLifecycle.COMPLETED.name,
                                lastError = "",
                            )
                        }.map { "Карточка не найдена на сервере. Нажмите «Отправить» в журнале." }
                    }
                    "AMBIGUOUS" -> {
                        Result.failure(IllegalStateException("На сервере найдено несколько карточек с таким ключом. Сверьте в 1С."))
                    }
                    else -> {
                        Result.failure(IllegalStateException("Неизвестный результат сверки (${resp.matchState}). Локальные данные сохранены."))
                    }
                }
            }

            // Fallback for older servers without targetedCardLookup: read-only journal sync (never overwrites local)
            val pullRes = pullServerObservations(fullRefresh = false)
            if (pullRes.isFailure) {
                return@withLock Result.failure(pullRes.exceptionOrNull() ?: IllegalStateException("Нет связи для сверки."))
            }
            val after = cardDao.getCardWithDetails(localId)?.card
            if (after != null && after.conflictJson.isNotBlank()) {
                Result.success("Получена серверная версия. Нажмите «Сравнить версии» в журнале.")
            } else {
                Result.success("Сверка выполнена. Серверная версия пока не обнаружена — локальные данные сохранены.")
            }
        } finally {
            journalProgress.value = ""
        }
    }

    // -------------------------------------------------------------------------
    private suspend fun updateReconciledCard(
        snapshot: CardEntity,
        owner: String,
        token: Long,
        transform: (CardEntity) -> CardEntity,
    ): Result<Unit> = db.withTransaction {
        if (!isSameActiveSession(owner, token) ||
            cardDao.getCardWithDetails(snapshot.localId)?.card != snapshot ||
            editSessionDao.hasAnySessionForCard(snapshot.localId)
        ) {
            return@withTransaction Result.failure(IllegalStateException("Карточка или сессия изменилась. Выполните сверку заново."))
        }
        val updated = transform(snapshot)
        if (updated.serverId.isBlank() && cardDao.externalIdTaken(updated.externalId, snapshot.localId)) {
            return@withTransaction Result.failure(IllegalStateException("Локальные карточки имеют одинаковый ключ. Сверьте их в 1С."))
        }
        cardDao.upsertCard(updated)
        Result.success(Unit)
    }

    // Stage 4 (4.0.51): Isolated working copy for editing completed cards
    // -------------------------------------------------------------------------

    private fun currentOwnerLogin(): String = sessionStore.session.value?.login?.trim().orEmpty()

    // BUG-25: Resolve serverRowIndex / gpsInHeader BEFORE opening edit session (network call outside Room transaction)
    private suspend fun tryPrefetchRowLinksBeforeEdit(localId: String) {
        val owner = currentOwnerLogin()
        if (owner.isBlank()) return
        val bundle = cardDao.getCardWithDetails(localId) ?: return
        val card = bundle.card
        if (card.serverId.isBlank()) return
        val obsList = bundle.observations.sortedBy { it.sortOrder }
        val rowsToMatch = obsList.filter { obs ->
            obs.origin != ObservationOrigin.LOCAL_NEW.name &&
                !isObservationLinkedToVersion(obs, card.serverVersion)
        }
        if (card.gpsInHeader != null && rowsToMatch.isEmpty()) return
        val probe = runCatching {
            withContext(Dispatchers.IO) { api.getObservations(id = card.serverId, limit = 1) }
        }.getOrNull() ?: return
        val remote = if (probe.ok && probe.targeted && probe.matchState == "FOUND" && probe.items.size == 1 && probe.items[0].id == card.serverId) {
            probe.items[0]
        } else return
        if (remote.version != card.serverVersion) return
        val matched = if (rowsToMatch.isNotEmpty() && remote.observations != null) {
            matchObservationRowIndicesUniquely(rowsToMatch, remote.observations)
        } else null
        backfillCardBeforeUpload(
            localId = card.localId,
            expectedOwner = owner,
            expectedVersion = card.serverVersion,
            expectedUpdatedAt = card.updatedLocallyAt,
            expectedObsIds = obsList.map { it.localObsId },
            newGpsInHeader = if (card.gpsInHeader == null) remote.gpsInHeader else null,
            matchedRowIndices = matched,
        )
    }

    suspend fun beginEdit(localId: String): Result<CardEditSessionEntity> {
        // BUG-25: attempt to resolve serverRowIndex online BEFORE creating the edit session
        tryPrefetchRowLinksBeforeEdit(localId)
        return editMutex.withLock {
            db.withTransaction {
                val owner = currentOwnerLogin()
                if (owner.isBlank()) return@withTransaction Result.failure(IllegalStateException("Необходимо войти в аккаунт."))
                val bundle = cardDao.getCardWithDetails(localId)
                    ?: return@withTransaction Result.failure(IllegalStateException("Карточка не найдена."))
                val existing = editSessionDao.get(owner, localId)
                if (existing != null) {
                    return@withTransaction Result.success(existing)
                }
                val check = canBeginEditSession(bundle.card, isUploadInFlight = isCardUploadInFlight(localId))
                if (check is PolicyResult.Denied) {
                    return@withTransaction Result.failure(IllegalStateException(check.reason))
                }
                // BUG-25 (offline) + BUG-24: normalize snapshot & preserve pre-edit baseMatchKey for any SERVER_UNRESOLVED row
                val snap = normalizeEditableSnapshot(bundle.toEditableSnapshot(), bundle)
                val json = NetworkModule.json.encodeToString(snap)
                val session = CardEditSessionEntity(
                    ownerLogin = owner,
                    cardLocalId = localId,
                    baseUpdatedLocallyAt = bundle.card.updatedLocallyAt,
                    baseServerVersion = bundle.card.serverVersion,
                    cardSnapshotJson = json,
                    hasChanges = false,
                    draftObservationJson = "",
                    updatedAt = System.currentTimeMillis(),
                )
                editSessionDao.upsert(session)
                Result.success(session)
            }
        }
    }

    // BUG-08 + BUG-25: explicitly remove PENDING_UPLOAD card from upload queue and begin isolated edit session
    suspend fun dequeueAndBeginEdit(localId: String): Result<CardEditSessionEntity> {
        tryPrefetchRowLinksBeforeEdit(localId)
        return syncMutex.withLock {
            editMutex.withLock {
                db.withTransaction {
                    val owner = currentOwnerLogin()
                    if (owner.isBlank()) return@withTransaction Result.failure(IllegalStateException("Необходимо войти в аккаунт."))
                    val bundle = cardDao.getCardWithDetails(localId)
                        ?: return@withTransaction Result.failure(IllegalStateException("Карточка не найдена."))
                    if (isCardUploadInFlight(localId)) {
                        return@withTransaction Result.failure(IllegalStateException("Карточка сейчас отправляется. Дождитесь завершения."))
                    }
                    val updatedCard = if (bundle.card.syncState == CardSyncState.PENDING_UPLOAD.name) {
                        val dequeued = bundle.card.copy(
                            syncState = CardSyncState.FINISHED.name,
                            pendingOperationId = "",
                            updatedLocallyAt = System.currentTimeMillis(),
                        )
                        cardDao.upsertCard(dequeued)
                        dequeued
                    } else {
                        bundle.card
                    }
                    val check = canBeginEditSession(updatedCard, isUploadInFlight = false)
                    if (check is PolicyResult.Denied) {
                        return@withTransaction Result.failure(IllegalStateException(check.reason))
                    }
                    val updatedBundle = bundle.copy(card = updatedCard)
                    val snap = normalizeEditableSnapshot(updatedBundle.toEditableSnapshot(), updatedBundle)
                    val session = CardEditSessionEntity(
                        ownerLogin = owner,
                        cardLocalId = localId,
                        baseUpdatedLocallyAt = updatedCard.updatedLocallyAt,
                        baseServerVersion = updatedCard.serverVersion,
                        cardSnapshotJson = NetworkModule.json.encodeToString(snap),
                        hasChanges = false,
                        draftObservationJson = "",
                        updatedAt = System.currentTimeMillis(),
                    )
                    editSessionDao.upsert(session)
                    Result.success(session)
                }
            }
        }
    }

    // BUG-06 + BUG-23: serialized atomic mutation with explicit EditMutationResult.
    // Never silently falls back to base card when cardSnapshotJson is corrupted; never returns success on missing session/row.
    suspend fun mutateEdit(
        localId: String,
        clearDraftObservation: Boolean = false,
        requiredObservationId: String? = null,
        transform: (CardWithObservations, EditableCardSnapshot) -> EditableCardSnapshot?,
    ): EditMutationResult = editMutex.withLock {
        try {
            db.withTransaction {
                val owner = currentOwnerLogin()
                if (owner.isBlank()) {
                    return@withTransaction EditMutationResult.WriteError("Необходимо войти в аккаунт.")
                }
                val existing = editSessionDao.get(owner, localId)
                    ?: return@withTransaction EditMutationResult.SessionMissing
                val bundle = cardDao.getCardWithDetails(localId)
                    ?: return@withTransaction EditMutationResult.WriteError("Карточка не найдена.")
                val rawSnap = runCatching {
                    NetworkModule.json.decodeFromString<EditableCardSnapshot>(existing.cardSnapshotJson)
                }.getOrElse {
                    return@withTransaction EditMutationResult.SnapshotCorrupted(
                        "Рабочая копия карточки повреждена. Исходные данные сохранены."
                    )
                }
                // BUG-24: normalize legacy RC1-RC3 snapshot origins against authoritative Room rows
                val currentSnap = normalizeEditableSnapshot(rawSnap, bundle)
                if (requiredObservationId != null && currentSnap.observations.none { it.localObsId == requiredObservationId }) {
                    return@withTransaction EditMutationResult.ObservationMissing
                }
                val nextSnap = transform(bundle, currentSnap)
                    ?: return@withTransaction EditMutationResult.NoChanges(existing)
                val baseSnap = bundle.toEditableSnapshot()
                val changed = nextSnap.hasMeaningfulChangesComparedTo(baseSnap)
                val updated = existing.copy(
                    cardSnapshotJson = NetworkModule.json.encodeToString(nextSnap),
                    hasChanges = changed,
                    draftObservationJson = if (clearDraftObservation) "" else existing.draftObservationJson,
                    updatedAt = System.currentTimeMillis(),
                )
                editSessionDao.upsert(updated)
                EditMutationResult.Saved(updated)
            }
        } catch (e: kotlinx.coroutines.CancellationException) {
            throw e
        } catch (e: Exception) {
            EditMutationResult.WriteError(e.message?.ifBlank { null } ?: "Не удалось сохранить изменения в рабочей копии.")
        }
    }

    // BUG-07: persist/clear unfinished observation editor fields separately inside the edit session
    suspend fun saveDraftObservation(localId: String, draftObsJson: String) = editMutex.withLock {
        db.withTransaction {
            val owner = currentOwnerLogin()
            if (owner.isBlank()) return@withTransaction
            val existing = editSessionDao.get(owner, localId) ?: return@withTransaction
            if (existing.draftObservationJson == draftObsJson) return@withTransaction
            editSessionDao.upsert(
                existing.copy(
                    draftObservationJson = draftObsJson,
                    updatedAt = System.currentTimeMillis(),
                )
            )
        }
    }

    suspend fun updateEdit(
        localId: String,
        snapshot: EditableCardSnapshot,
        draftObsJson: String = "",
    ): Result<CardEditSessionEntity> = editMutex.withLock {
        db.withTransaction {
            val owner = currentOwnerLogin()
            if (owner.isBlank()) return@withTransaction Result.failure(IllegalStateException("Необходимо войти в аккаунт."))
            val existing = editSessionDao.get(owner, localId)
                ?: return@withTransaction Result.failure(IllegalStateException("Сеанс редактирования не найден."))
            val bundle = cardDao.getCardWithDetails(localId)
                ?: return@withTransaction Result.failure(IllegalStateException("Карточка не найдена."))
            val baseSnap = bundle.toEditableSnapshot()
            val changed = snapshot.hasMeaningfulChangesComparedTo(baseSnap)
            val updated = existing.copy(
                cardSnapshotJson = NetworkModule.json.encodeToString(snapshot),
                hasChanges = changed,
                draftObservationJson = draftObsJson,
                updatedAt = System.currentTimeMillis(),
            )
            editSessionDao.upsert(updated)
            Result.success(updated)
        }
    }

    suspend fun commitEdit(localId: String): Result<CommitEditResult> = editMutex.withLock {
        db.withTransaction {
            val owner = currentOwnerLogin()
            if (owner.isBlank()) return@withTransaction Result.failure(IllegalStateException("Необходимо войти в аккаунт."))
            val session = editSessionDao.get(owner, localId)
                ?: return@withTransaction Result.success(CommitEditResult(CommitEditOutcome.NO_CHANGES_DISCARDED))
            val bundle = cardDao.getCardWithDetails(localId)
                ?: return@withTransaction Result.failure(IllegalStateException("Карточка не найдена."))
            if (isCardUploadInFlight(localId)) {
                return@withTransaction Result.failure(IllegalStateException("Дождитесь завершения отправки карточки."))
            }
            if (bundle.card.updatedLocallyAt != session.baseUpdatedLocallyAt ||
                bundle.card.serverVersion != session.baseServerVersion
            ) {
                return@withTransaction Result.success(
                    CommitEditResult(
                        CommitEditOutcome.STALE_BASE_CONFLICT,
                        "Карточка изменилась во время редактирования. Проверьте версию в журнале.",
                    )
                )
            }
            val rawSnap = runCatching {
                NetworkModule.json.decodeFromString<EditableCardSnapshot>(session.cardSnapshotJson)
            }.getOrElse {
                return@withTransaction Result.success(CommitEditResult(CommitEditOutcome.INVALID_DATA, "Не удалось прочитать рабочую копию."))
            }
            // BUG-24: normalize legacy RC1-RC3 snapshot origins against authoritative Room rows BEFORE committing
            val snap = normalizeEditableSnapshot(rawSnap, bundle)
            if (snap.observations.isEmpty()) {
                return@withTransaction Result.success(
                    CommitEditResult(CommitEditOutcome.INVALID_DATA, "В завершённой карточке должна остаться хотя бы одна встреча.")
                )
            }
            val baseSnap = bundle.toEditableSnapshot()
            if (!snap.hasMeaningfulChangesComparedTo(baseSnap)) {
                editSessionDao.delete(owner, localId)
                return@withTransaction Result.success(CommitEditResult(CommitEditOutcome.NO_CHANGES_DISCARDED, "Изменений нет"))
            }
            val nextObsEntities = snap.observations.mapIndexed { idx, o ->
                o.copy(sortOrder = idx).toEntity(localId)
            }
            var nextCommonGpsPending = false
            var nextCommonGpsBaseline = ""
            if (bundle.card.gpsInHeader == true) {
                val common = analyzeCommonGps(true, nextObsEntities)
                if (common !is CommonGpsState.CommonConsistent && common !is CommonGpsState.CommonUnrecognized) {
                    return@withTransaction Result.success(
                        CommitEditResult(
                            CommitEditOutcome.INVALID_DATA,
                            "В карточке с общими координатами все строки должны иметь одинаковый исходный GPS.",
                        )
                    )
                }
                if (!isGuaranteedLocalOnlyCard(bundle.card)) {
                    val baseline = snap.commonGpsBaselineRaw.ifBlank {
                        bundle.card.commonGpsBaselineRaw.ifBlank {
                            extractCommonRawGps(bundle.card.gpsInHeader, bundle.observations)
                        }
                    }
                    val currentRaw = extractCommonRawGps(true, nextObsEntities)
                    nextCommonGpsPending = snap.commonGpsUpdateRequested &&
                        (baseline.isBlank() || !areEquivalentCommonGps(currentRaw, baseline))
                    nextCommonGpsBaseline = if (nextCommonGpsPending) baseline else ""
                }
            }
            val nextCard = bundle.card.copy(
                regionCode = snap.regionCode,
                biotopeCode = snap.biotopeCode,
                weatherCode = snap.weatherCode,
                route = snap.route,
                comment = snap.comment,
                temperature = snap.temperature,
                fullList = snap.fullList,
                hideGps = snap.hideGps,
                noGbif = snap.noGbif,
                useTrack = snap.useTrack,
                feeder = snap.feeder,
                observersCsv = snap.observersCsv,
                lifecycle = CardLifecycle.COMPLETED.name,
                syncState = CardSyncState.FINISHED.name,
                commonGpsUpdatePending = nextCommonGpsPending,
                commonGpsBaselineRaw = nextCommonGpsBaseline,
                updatedLocallyAt = System.currentTimeMillis(),
            )
            cardDao.commitEditedCard(nextCard, nextObsEntities)
            editSessionDao.delete(owner, localId)
            Result.success(CommitEditResult(CommitEditOutcome.COMMITTED_WITH_CHANGES, "Изменения сохранены на устройстве"))
        }
    }

    suspend fun discardEdit(localId: String) = editMutex.withLock {
        db.withTransaction {
            val owner = currentOwnerLogin()
            if (owner.isNotBlank()) {
                editSessionDao.delete(owner, localId)
            }
        }
    }

    // Stage 2: backfill unknown gpsInHeader for an existing server card without replacing observations or queue
    suspend fun fetchUnknownGpsModeIfNeeded(localId: String): Result<Boolean?> = withContext(Dispatchers.IO) {
        val expectedOwner = currentOwnerLogin()
        val expectedToken = sessionStore.currentSessionToken()
        if (expectedOwner.isBlank()) return@withContext Result.success(null)
        val card = cardDao.getCardWithDetails(localId)?.card
            ?: return@withContext Result.failure(IllegalStateException("Карточка не найдена."))
        if (card.gpsInHeader != null) return@withContext Result.success(card.gpsInHeader)
        if (card.serverId.isBlank()) return@withContext Result.success(null)
        runCatching {
            val resp = api.getObservations(id = card.serverId, limit = 1)
            if (!isSameActiveSession(expectedOwner, expectedToken)) return@runCatching null
            if (!resp.ok || !resp.targeted || resp.matchState != "FOUND" || resp.items.size != 1) {
                return@runCatching null
            }
            val remote = resp.items[0]
            if (remote.id != card.serverId || remote.version != card.serverVersion) {
                return@runCatching null
            }
            val mode = remote.gpsInHeader ?: return@runCatching null
            cardDao.updateGpsInHeaderIfVersionMatches(card.localId, card.serverVersion, mode)
            mode
        }
    }

    // Stage 3: repair derived latitude/longitude cache when raw gps is valid but numeric cache is null
    suspend fun repairCachedLatLonIfNeeded(obs: ObservationEntity) = withContext(Dispatchers.IO) {
        if (obs.gps.isBlank() || (obs.latitude != null && obs.longitude != null)) return@withContext
        val parsed = GeoUtils.resolveGps(obs.gps)
        if (parsed is ru.rubirds.app.util.GpsParseResult.Valid) {
            cardDao.repairObservationCachedLatLon(obs.localObsId, parsed.lat, parsed.lon)
        }
    }

    // Stage 5 (R02): Explicit targeted restore from server preserving localId and completedAt
    suspend fun restoreFromServer(localId: String): Result<String> = syncMutex.withLock {
        val owner = currentOwnerLogin()
        val expectedToken = sessionStore.currentSessionToken()
        if (owner.isBlank()) {
            return@withLock Result.failure(IllegalStateException("Карточку восстановить не удалось. Данные на устройстве сохранены."))
        }
        val initialBundle = cardDao.getCardWithDetails(localId)
            ?: return@withLock Result.failure(IllegalStateException("Карточку восстановить не удалось. Данные на устройстве сохранены."))
        val hasSession = editSessionDao.hasAnySessionForCard(localId)
        val policy = canRestoreFromServer(
            card = initialBundle.card,
            hasActiveSession = hasSession,
            isUploadInFlight = isCardUploadInFlight(localId),
        )
        if (policy is PolicyResult.Denied) {
            return@withLock Result.failure(IllegalStateException(policy.reason))
        }
        val serverId = initialBundle.card.serverId
        val baseUpdatedAt = initialBundle.card.updatedLocallyAt
        val baseVersion = initialBundle.card.serverVersion

        // Network call happens OUTSIDE Room transaction
        val remoteRes = runCatching {
            val meResp = api.getMe()
            val meBody = meResp.body()
            if (!meResp.isSuccessful || meBody?.targetedCardLookup != true) {
                throw IllegalStateException("Адресное чтение карточки не поддерживается сервером.")
            }
            val resp = api.getObservations(id = serverId, limit = 1)
            if (!resp.ok || !resp.targeted || resp.matchState != "FOUND" || resp.items.size != 1) {
                throw IllegalStateException("Сервер не вернул запрошенную карточку.")
            }
            val sc = resp.items[0]
            validateServerCardForRestore(
                sc = sc,
                expectedServerId = serverId,
                requireExplicitRowIndices = meBody.rowMappingV1,
            ).getOrThrow()
        }
        val validated = remoteRes.getOrElse { err ->
            ru.rubirds.app.data.remote.NetworkErrorMapper.logDiagnostic("RuBirdsRestore", "restoreFromServer", err)
            val msg = if (err is IllegalStateException) {
                "Не удалось получить полную карточку с сервера. Локальные данные сохранены."
            } else {
                "Карточку восстановить не удалось. Данные на устройстве сохранены."
            }
            return@withLock Result.failure(IllegalStateException(msg))
        }
        val sc = validated.card

        // Re-check local revision, owner+sessionToken, active session, and queue state inside a single transaction
        db.withTransaction {
            if (!isSameActiveSession(owner, expectedToken)) {
                return@withTransaction Result.failure(IllegalStateException("Карточку восстановить не удалось. Данные на устройстве сохранены."))
            }
            val latest = cardDao.getCardWithDetails(localId)?.card
                ?: return@withTransaction Result.failure(IllegalStateException("Карточку восстановить не удалось. Данные на устройстве сохранены."))
            if (editSessionDao.hasAnySessionForCard(localId) ||
                latest.updatedLocallyAt != baseUpdatedAt ||
                latest.serverVersion != baseVersion ||
                latest.syncState == CardSyncState.PENDING_UPLOAD.name ||
                latest.syncState == CardSyncState.PENDING_DELETE.name
            ) {
                return@withTransaction Result.failure(IllegalStateException("Карточка была изменена во время загрузки. Данные на устройстве сохранены."))
            }
            val cardEntity = CardEntity(
                localId = localId,
                serverId = sc.id,
                number = sc.number,
                externalId = sc.externalId,
                dateIso = sc.date,
                modifiedAt = sc.modifiedAt,
                serverVersion = sc.version,
                regionCode = sc.regionCode,
                biotopeCode = sc.biotopeCode,
                weatherCode = sc.weatherCode,
                route = sc.route,
                comment = sc.comment,
                routeLengthKm = sc.routeLengthKm,
                temperature = sc.temperature,
                fullList = sc.fullList,
                hideGps = sc.hideGps,
                noGbif = sc.noGbif,
                useTrack = sc.useTrack,
                feeder = sc.feeder,
                temporarilyHidden = sc.temporarilyHidden,
                gpsInHeader = sc.gpsInHeader ?: latest.gpsInHeader,
                posted = sc.posted,
                deletionMark = sc.deletionMark,
                observersCsv = sc.observers.joinToString(", "),
                syncState = CardSyncState.SYNCED.name,
                lifecycle = CardLifecycle.COMPLETED.name,
                completedAt = latest.completedAt,
                pendingOperationId = "",
                commonGpsUpdatePending = false,
                commonGpsBaselineRaw = "",
                lastError = "",
            )
            // BUG-20: NEVER fabricate serverRowIndex from array position (idx + 1)
            val obsEntities = validated.observations.mapIndexed { idx, o ->
                val parsed = GeoUtils.parseGps(o.gps)
                val explicitRowIndex = o.rowIndex?.takeIf { it >= 1 }
                ObservationEntity(
                    localObsId = "${localId}_$idx",
                    cardLocalId = localId,
                    sortOrder = idx,
                    taxonCode = o.taxonCode,
                    ruName = o.ru,
                    latName = o.lat,
                    count = o.count,
                    note = o.note,
                    gps = o.gps,
                    latitude = parsed?.lat,
                    longitude = parsed?.lon,
                    timeStr = o.time,
                    criterionCode = o.criterionCode,
                    biotopeCode = o.biotopeCode,
                    notWild = o.notWild,
                    serverRowIndex = explicitRowIndex,
                    origin = if (explicitRowIndex != null) ObservationOrigin.SERVER_LINKED.name else ObservationOrigin.SERVER_UNRESOLVED.name,
                    rowIndexVersion = if (explicitRowIndex != null) sc.version else "",
                )
            }
            val trackEntities = validated.trackPoints.map { (tp, ll) ->
                TrackPointEntity(
                    cardLocalId = localId,
                    recordedAtIso = tp.dt,
                    latitude = ll.lat,
                    longitude = ll.lon,
                )
            }
            cardDao.saveServerCard(cardEntity, obsEntities, trackEntities)
            Result.success("Карточка восстановлена с сервера")
        }
    }

    // R10 + R13: scan all active candidates (no SQL LIMIT 1) so a recently edited yesterday draft never hides today's draft
    suspend fun latestDraft(today: LocalDate = LocalDate.now()): CardEntity? =
        cardDao.getActiveDraftCandidates().firstOrNull { CardPolicy.isActiveFieldCard(it, today) }

    suspend fun createFreshDraftCard(): CardEntity = db.withTransaction {
        val prefs = prefsStore.state.value
        val session = sessionStore.session.value
        val nowIso = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"))
        val localId = UUID.randomUUID().toString()
        val card = CardEntity(
            localId = localId,
            externalId = freshExternalId(localId),
            dateIso = nowIso,
            regionCode = prefs.defaultRegionCode,
            hideGps = prefs.hideGpsByDefault,
            useTrack = true,
            gpsInHeader = false,
            observersCsv = session?.observerName.orEmpty(),
            syncState = CardSyncState.DRAFT.name,
            lifecycle = CardLifecycle.ACTIVE.name,
            completedAt = 0L,
        )
        cardDao.upsertCard(card)
        card
    }

    suspend fun updateCard(card: CardEntity, today: LocalDate = LocalDate.now()): PolicyResult = db.withTransaction {
        val current = cardDao.getCardWithDetails(card.localId)?.card
            ?: return@withTransaction PolicyResult.Denied("Карточка не найдена.")
        val check = CardPolicy.check(current, CardOperation.EDIT_CARD_METADATA, today)
        if (!check.isAllowed) return@withTransaction check
        val sanitized = sanitizeUserCardUpdate(current, card, today)
        if (!hasCardContentChanges(current, sanitized)) return@withTransaction PolicyResult.Allowed
        touchCardModified(sanitized)
        PolicyResult.Allowed
    }

    suspend fun finishLocal(id: String, today: LocalDate = LocalDate.now()): PolicyResult = db.withTransaction {
        val bundle = cardDao.getCardWithDetails(id)
            ?: return@withTransaction PolicyResult.Denied("Карточка не найдена.")
        val check = CardPolicy.check(bundle.card, CardOperation.FINISH_CARD, today, bundle.observations.size)
        if (!check.isAllowed) return@withTransaction check
        val nowMs = System.currentTimeMillis()
        // R09 + R12: set completedAt ONLY when finishing an active card of the current day; never fabricate for yesterday/old cards
        val wasActiveToday = CardPolicy.isActiveFieldCard(bundle.card, today)
        val doneAt = when {
            bundle.card.completedAt > 0L -> bundle.card.completedAt
            wasActiveToday -> nowMs
            else -> 0L
        }
        val nextSync = if (bundle.card.syncState == CardSyncState.DRAFT.name || bundle.card.syncState == CardSyncState.ERROR.name) {
            CardSyncState.FINISHED.name
        } else {
            bundle.card.syncState
        }
        cardDao.upsertCard(
            bundle.card.copy(
                lifecycle = CardLifecycle.COMPLETED.name,
                completedAt = doneAt,
                syncState = nextSync,
                updatedLocallyAt = nowMs,
            )
        )
        PolicyResult.Allowed
    }

    suspend fun discardEmptyLocalDraft(localId: String): Boolean = db.withTransaction {
        val bundle = cardDao.getCardWithDetails(localId) ?: return@withTransaction false
        val c = bundle.card
        if (shouldDiscardEmptyLocalDraft(bundle.observations.size, bundle.trackPoints.size, c.serverId, c.number, isRecordingTrack = false)) {
            cardDao.deleteCardLocally(localId)
            true
        } else {
            false
        }
    }

    suspend fun pruneEmptyLocalDrafts(excludeId: String? = null) = db.withTransaction {
        val candidates = cardDao.getCardsByStates(listOf(CardSyncState.DRAFT.name, CardSyncState.FINISHED.name))
        for (bundle in candidates) {
            val c = bundle.card
            if (excludeId != null && c.localId == excludeId) continue
            if (shouldDiscardEmptyLocalDraft(bundle.observations.size, bundle.trackPoints.size, c.serverId, c.number, isRecordingTrack = false)) {
                cardDao.deleteCardLocally(c.localId)
            }
        }
    }

    suspend fun attachLocation(
        obs: ObservationEntity,
        lat: Double,
        lon: Double,
        today: LocalDate = LocalDate.now(),
    ): Boolean = db.withTransaction {
        if (!isValidCoordinatePair(lat, lon)) return@withTransaction false
        val b = cardDao.getCardWithDetails(obs.cardLocalId) ?: return@withTransaction false
        if (!CardPolicy.check(b.card, CardOperation.USE_LIVE_GPS, today).isAllowed) return@withTransaction false
        val row = b.observations.firstOrNull { it.localObsId == obs.localObsId } ?: return@withTransaction false
        if (row.latitude == null && row.longitude == null && row.gps.isBlank()) {
            cardDao.upsertObservation(row.copy(latitude = lat, longitude = lon, gps = GeoUtils.formatGps(lat, lon)))
            touchCardModified(b.card)
            true
        } else {
            false
        }
    }

    suspend fun voiceChange(cardId: String, expected: ObservationEntity?, delta: Int, today: LocalDate = LocalDate.now()): ObservationEntity? = db.withTransaction {
        val bundle = cardDao.getCardWithDetails(cardId) ?: return@withTransaction null
        if (!CardPolicy.check(bundle.card, CardOperation.VOICE_INPUT, today).isAllowed) return@withTransaction null
        val last = bundle.observations.maxByOrNull { it.sortOrder } ?: return@withTransaction null
        if (expected != null && last != expected) return@withTransaction null
        if (delta == 0) {
            if (!CardPolicy.check(bundle.card, CardOperation.DELETE_OBSERVATION, today, bundle.observations.size).isAllowed) {
                return@withTransaction null
            }
            cardDao.deleteObservation(last.localObsId)
        } else {
            if (last.count.toLong() + delta !in 1L..Int.MAX_VALUE.toLong()) return@withTransaction null
            cardDao.upsertObservation(last.copy(count = last.count + delta))
        }
        touchCardModified(bundle.card)
        last.copy(count = last.count + delta)
    }

    /**
     * Safely replaces the count of a specific observation row inside a transaction.
     * Returns confirmed previous/new counts or null if disallowed / row missing.
     */
    suspend fun voiceObservations(cardId: String): List<ObservationEntity> =
        cardDao.getCardWithDetails(cardId)?.observations.orEmpty()

    suspend fun replaceVoiceSpecies(
        cardId: String,
        localObsId: String,
        expectedTaxon: String,
        expectedCount: Int,
        taxon: TaxonEntity,
    ): ObservationEntity? = db.withTransaction {
        if (!taxon.isSpecies || taxon.isFolder) return@withTransaction null
        val bundle = cardDao.getCardWithDetails(cardId) ?: return@withTransaction null
        if (!CardPolicy.check(bundle.card, CardOperation.VOICE_INPUT, LocalDate.now()).isAllowed) return@withTransaction null
        val row = bundle.observations.firstOrNull {
            it.localObsId == localObsId && it.taxonCode == expectedTaxon && it.count == expectedCount
        } ?: return@withTransaction null
        val updated = row.copy(taxonCode = taxon.code, ruName = taxon.ru, latName = taxon.lat)
        cardDao.upsertObservation(updated)
        touchCardModified(bundle.card)
        updated
    }

    suspend fun replaceObservationCountConfirmed(
        cardId: String,
        localObsId: String,
        newCount: Int,
        today: LocalDate = LocalDate.now(),
    ): Pair<ObservationEntity, Int>? = db.withTransaction {
        if (newCount !in 1..Int.MAX_VALUE) return@withTransaction null
        val bundle = cardDao.getCardWithDetails(cardId) ?: return@withTransaction null
        if (!CardPolicy.check(bundle.card, CardOperation.VOICE_INPUT, today).isAllowed) return@withTransaction null
        val row = bundle.observations.firstOrNull { it.localObsId == localObsId } ?: return@withTransaction null
        val prev = row.count
        val updated = row.copy(count = newCount)
        cardDao.upsertObservation(updated)
        touchCardModified(bundle.card)
        updated to prev
    }

    /**
     * Safely undoes a single [VoiceOperationRecord] inside a transaction.
     * Protects unrelated manual edits: if the observation's current count no longer matches [expectedNewCount],
     * the undo is skipped and returns false.
     */
    suspend fun undoVoiceRecord(
        cardId: String,
        localObsId: String,
        taxonCode: String,
        previousCount: Int,
        expectedNewCount: Int,
        today: LocalDate = LocalDate.now(),
        previousTaxonCode: String = "",
        previousTaxonRu: String = "",
        previousTaxonLat: String = "",
    ): Boolean = db.withTransaction {
        val bundle = cardDao.getCardWithDetails(cardId) ?: return@withTransaction false
        if (!CardPolicy.check(bundle.card, CardOperation.VOICE_INPUT, today).isAllowed) return@withTransaction false
        val row = (if (localObsId.isNotEmpty()) bundle.observations.firstOrNull { it.localObsId == localObsId }
            else bundle.observations.lastOrNull { it.taxonCode == taxonCode })
            ?: return@withTransaction false
        if (row.taxonCode != taxonCode || row.count != expectedNewCount) return@withTransaction false
        if (previousTaxonCode.isNotBlank()) {
            cardDao.upsertObservation(row.copy(taxonCode = previousTaxonCode, ruName = previousTaxonRu, latName = previousTaxonLat))
        } else if (previousCount <= 0) {
            if (!CardPolicy.check(bundle.card, CardOperation.DELETE_OBSERVATION, today, bundle.observations.size).isAllowed) {
                return@withTransaction false
            }
            cardDao.deleteObservation(row.localObsId)
        } else {
            cardDao.upsertObservation(row.copy(count = previousCount))
        }
        touchCardModified(bundle.card)
        true
    }

    suspend fun incrementPoint(
        obs: ObservationEntity,
        today: LocalDate = LocalDate.now(),
        allowRetrospectiveEdit: Boolean = false,
    ): Boolean = db.withTransaction {
        val b = cardDao.getCardWithDetails(obs.cardLocalId) ?: return@withTransaction false
        val op = if (allowRetrospectiveEdit) CardOperation.EDIT_OBSERVATION else CardOperation.FIELD_ADD_SPECIES
        if (!CardPolicy.check(b.card, op, today).isAllowed) return@withTransaction false
        val row = b.observations.firstOrNull { it.localObsId == obs.localObsId } ?: return@withTransaction false
        cardDao.upsertObservation(row.copy(count = row.count + 1))
        touchCardModified(b.card)
        true
    }

    suspend fun addObservation(
        cardLocalId: String,
        taxon: TaxonEntity,
        delta: Int = 1,
        lat: Double? = null,
        lon: Double? = null,
        note: String = "",
        criterionCode: String = "",
        today: LocalDate = LocalDate.now(),
        allowRetrospectiveEdit: Boolean = false,
        coordinateSource: CoordinateSource = CoordinateSource.UNKNOWN,
        copiedFromObsId: String? = null,
        voiceInput: Boolean = false,
    ): AddObservationResult = db.withTransaction {
        val bundle = cardDao.getCardWithDetails(cardLocalId)
            ?: return@withTransaction AddObservationResult.Denied("Карточка не найдена.")
        if (voiceInput && !CardPolicy.check(bundle.card, CardOperation.VOICE_INPUT, today).isAllowed) {
            return@withTransaction AddObservationResult.Denied("Голосовая карточка закрыта.")
        }
        val isCompleted = CardPolicy.isCompletedCard(bundle.card, today)
        val op = if (isCompleted || allowRetrospectiveEdit) {
            CardOperation.RETROSPECTIVE_ADD_SPECIES
        } else {
            CardOperation.FIELD_ADD_SPECIES
        }
        val opCheck = CardPolicy.check(bundle.card, op, today)
        if (opCheck is PolicyResult.Denied) {
            return@withTransaction AddObservationResult.Denied(opCheck.reason)
        }

        // R03: when copying from another observation row, verify row belongs to the same card and re-read coordinates
        val resolvedLat: Double?
        val resolvedLon: Double?
        if (copiedFromObsId != null) {
            val src = bundle.observations.firstOrNull { it.localObsId == copiedFromObsId }
                ?: return@withTransaction AddObservationResult.Denied("Исходная встреча не найдена в этой карточке.")
            resolvedLat = src.latitude
            resolvedLon = src.longitude
        } else {
            resolvedLat = lat
            resolvedLon = lon
        }

        // R02 + R03 + R15: completed cards strictly require valid historical coordinates from an allowed source
        // (for today's completed card, explicit user-initiated GPS is allowed without auto-fill)
        if (isCompleted) {
            val allowExplicitTodayGps = CardPolicy.canUseExplicitCurrentGps(bundle.card, today)
            val coordCheck = CardPolicy.validateHistoricalCoordinates(
                resolvedLat,
                resolvedLon,
                coordinateSource,
                copiedFromObsId,
                allowExplicitTodayGps = allowExplicitTodayGps,
            )
            if (coordCheck is PolicyResult.Denied) {
                return@withTransaction AddObservationResult.Denied(coordCheck.reason)
            }
        } else if ((resolvedLat != null || resolvedLon != null) && !isValidCoordinatePair(resolvedLat, resolvedLon)) {
            return@withTransaction AddObservationResult.Denied("Некорректные координаты встречи.")
        }

        val validCoords = isValidCoordinatePair(resolvedLat, resolvedLon)
        // R09: historical rows never receive current phone time
        val nowTime = if (isCompleted) "" else LocalDateTime.now().format(DateTimeFormatter.ofPattern("HH:mm"))
        val gpsStr = if (validCoords) GeoUtils.formatGps(resolvedLat!!, resolvedLon!!) else ""
        val nextSort = (bundle.observations.maxOfOrNull { it.sortOrder } ?: -1) + 1
        val created = ObservationEntity(
            localObsId = UUID.randomUUID().toString(),
            cardLocalId = cardLocalId,
            sortOrder = nextSort,
            taxonCode = taxon.code,
            ruName = taxon.ru,
            latName = taxon.lat,
            count = delta.coerceAtLeast(1),
            note = note,
            gps = gpsStr,
            latitude = if (validCoords) resolvedLat else null,
            longitude = if (validCoords) resolvedLon else null,
            timeStr = nowTime,
            criterionCode = criterionCode,
        )
        cardDao.upsertObservation(created)
        touchCardModified(bundle.card)
        AddObservationResult.Added(created)
    }

    suspend fun updateObservation(
        obs: ObservationEntity,
        today: LocalDate = LocalDate.now(),
        explicitCoordinateChange: Boolean = false,
    ): PolicyResult = db.withTransaction {
        val bundle = cardDao.getCardWithDetails(obs.cardLocalId)
            ?: return@withTransaction PolicyResult.Denied("Карточка не найдена.")
        val check = CardPolicy.check(bundle.card, CardOperation.EDIT_OBSERVATION, today)
        if (!check.isAllowed) return@withTransaction check
        val current = bundle.observations.firstOrNull { it.localObsId == obs.localObsId }
            ?: return@withTransaction PolicyResult.Denied("Строка наблюдения не найдена.")

        if (explicitCoordinateChange && !canManuallyEditObservationCoordinates(bundle.card.gpsInHeader)) {
            val reason = when (bundle.card.gpsInHeader) {
                true -> "В карточке с общими координатами измените общую точку в свойствах карточки."
                else -> "Режим координат карточки не подтверждён сервером."
            }
            return@withTransaction PolicyResult.Denied(reason)
        }
        val resolvedCoords = resolveObservationCoordinateEdit(
            cardGpsInHeader = bundle.card.gpsInHeader,
            currentGps = current.gps,
            currentLat = current.latitude,
            currentLon = current.longitude,
            candidateGps = obs.gps,
            candidateLat = obs.latitude,
            candidateLon = obs.longitude,
            explicitCoordinateChange = explicitCoordinateChange,
        )

        // B6: ensure taxonCode / ruName / latName stay consistent with catalog when taxon changed
        val catalogTaxon = if (obs.taxonCode.trim() != current.taxonCode.trim() && obs.taxonCode.isNotBlank()) {
            catalogDao.getTaxon(obs.taxonCode)
        } else null
        // RC8: observation timeStr is immutable during editing (always keep current.timeStr)
        val edited = obs.copy(
            taxonCode = catalogTaxon?.code ?: obs.taxonCode,
            ruName = catalogTaxon?.ru ?: obs.ruName,
            latName = catalogTaxon?.lat ?: obs.latName,
            timeStr = current.timeStr,
            latitude = resolvedCoords.latitude,
            longitude = resolvedCoords.longitude,
            gps = resolvedCoords.gps,
            serverRowIndex = current.serverRowIndex,
            origin = current.origin,
            rowIndexVersion = current.rowIndexVersion,
            baseMatchKey = current.baseMatchKey,
        )
        if (!hasObservationContentChanges(current, edited)) return@withTransaction PolicyResult.Allowed
        cardDao.upsertObservation(edited)
        touchCardModified(bundle.card)
        PolicyResult.Allowed
    }

    // RC8: Atomically update common coordinates for ALL observations of a card with gpsInHeader == true
    suspend fun updateCommonCardCoordinates(
        cardLocalId: String,
        lat: Double,
        lon: Double,
        today: LocalDate = LocalDate.now(),
    ): PolicyResult = db.withTransaction {
        if (!isValidCoordinatePair(lat, lon) || (lat == 0.0 && lon == 0.0)) {
            return@withTransaction PolicyResult.Denied("Некорректные координаты.")
        }
        val bundle = cardDao.getCardWithDetails(cardLocalId)
            ?: return@withTransaction PolicyResult.Denied("Карточка не найдена.")
        val check = CardPolicy.check(bundle.card, CardOperation.EDIT_OBSERVATION, today)
        if (!check.isAllowed) return@withTransaction check
        if (!canEditCommonCardCoordinates(bundle.card.gpsInHeader)) {
            return@withTransaction PolicyResult.Denied("Изменение общей точки доступно только для карточек с общими координатами.")
        }
        if (!canEditCommonCardCoordinatesWithRows(bundle.card.gpsInHeader, bundle.observations)) {
            return@withTransaction PolicyResult.Denied("В карточке с общими координатами значения GPS отсутствуют или противоречат друг другу. Исправьте карточку в 1С.")
        }
        val formatted = GeoUtils.formatGps(lat, lon)
        val baseline = bundle.card.commonGpsBaselineRaw.ifBlank {
            extractCommonRawGps(bundle.card.gpsInHeader, bundle.observations)
        }
        val revertedToBaseline = baseline.isNotBlank() && areEquivalentCommonGps(formatted, baseline)
        val baseParsed = if (revertedToBaseline) GeoUtils.resolveGps(baseline) as? ru.rubirds.app.util.GpsParseResult.Valid else null
        val effectiveGps = if (revertedToBaseline) baseline else formatted
        val effectiveLat = baseParsed?.lat ?: lat
        val effectiveLon = baseParsed?.lon ?: lon
        val nextPending = !isGuaranteedLocalOnlyCard(bundle.card) && !revertedToBaseline
        val updatedObs = bundle.observations.map { row ->
            row.copy(gps = effectiveGps, latitude = effectiveLat, longitude = effectiveLon)
        }
        if (updatedObs.isNotEmpty()) {
            cardDao.upsertObservations(updatedObs)
        }
        touchCardModified(
            bundle.card.copy(
                commonGpsUpdatePending = nextPending,
                commonGpsBaselineRaw = if (nextPending) baseline else "",
            )
        )
        PolicyResult.Allowed
    }

    suspend fun removeObservation(
        localObsId: String,
        cardLocalId: String,
        today: LocalDate = LocalDate.now(),
    ): PolicyResult = db.withTransaction {
        val bundle = cardDao.getCardWithDetails(cardLocalId)
            ?: return@withTransaction PolicyResult.Denied("Карточка не найдена.")
        if (bundle.observations.none { it.localObsId == localObsId }) {
            return@withTransaction PolicyResult.Denied("Строка наблюдения не найдена.")
        }
        val check = CardPolicy.check(bundle.card, CardOperation.DELETE_OBSERVATION, today, bundle.observations.size)
        if (!check.isAllowed) return@withTransaction check
        cardDao.deleteObservation(localObsId)
        touchCardModified(bundle.card)
        PolicyResult.Allowed
    }

    private suspend fun touchCardModified(card: CardEntity) {
        val completed = CardPolicy.isExplicitlyCompleted(card)
        val nextLifecycle = if (completed) CardLifecycle.COMPLETED.name else CardLifecycle.ACTIVE.name
        val nextState = when {
            completed && (card.syncState == CardSyncState.SYNCED.name || card.syncState == CardSyncState.ERROR.name || card.syncState == CardSyncState.DRAFT.name) ->
                CardSyncState.FINISHED.name
            !completed && (card.syncState == CardSyncState.SYNCED.name || card.syncState == CardSyncState.ERROR.name) ->
                CardSyncState.DRAFT.name
            else -> card.syncState
        }
        cardDao.upsertCard(
            card.copy(
                lifecycle = nextLifecycle,
                syncState = nextState,
                updatedLocallyAt = System.currentTimeMillis(),
            )
        )
    }

    suspend fun queueCardForUpload(localId: String, today: LocalDate = LocalDate.now()): Boolean = db.withTransaction {
        val bundle = cardDao.getCardWithDetails(localId) ?: return@withTransaction false
        if (editSessionDao.hasAnySessionForCard(localId)) {
            return@withTransaction false
        }
        if (!CardPolicy.check(bundle.card, CardOperation.UPLOAD_CARD, today, bundle.observations.size).isAllowed) {
            return@withTransaction false
        }
        // R09 + R12: recalculate routeLengthKm and assign completedAt ONLY when finishing an active card of the current day
        val wasActiveToday = CardPolicy.isActiveFieldCard(bundle.card, today)
        val effectiveLen = if (wasActiveToday) {
            val len = GeoUtils.computeRouteLengthKm(
                bundle.trackPoints.map { ru.rubirds.app.util.LatLon(it.latitude, it.longitude) }
            )
            if (len > 0.0) len else bundle.card.routeLengthKm
        } else {
            bundle.card.routeLengthKm
        }
        val nowMs = System.currentTimeMillis()
        val doneAt = when {
            bundle.card.completedAt > 0L -> bundle.card.completedAt
            wasActiveToday -> nowMs
            else -> 0L
        }
        cardDao.upsertCard(
            bundle.card.copy(
                routeLengthKm = effectiveLen,
                lifecycle = CardLifecycle.COMPLETED.name,
                completedAt = doneAt,
                syncState = CardSyncState.PENDING_UPLOAD.name,
                pendingOperationId = UUID.randomUUID().toString(),
                lastError = "",
                updatedLocallyAt = nowMs,
            )
        )
        true
    }

    suspend fun markCardForDeletion(localId: String, today: LocalDate = LocalDate.now()): PolicyResult = db.withTransaction {
        val bundle = cardDao.getCardWithDetails(localId)
            ?: return@withTransaction PolicyResult.Denied("Карточка не найдена.")
        val check = CardPolicy.check(bundle.card, CardOperation.MARK_DELETE, today, bundle.observations.size)
        if (!check.isAllowed) return@withTransaction check
        val card = bundle.card
        // R06/V08: delete locally ONLY if card was provably never sent (no serverId, no number, no pendingOperationId, DRAFT/FINISHED)
        val neverSent = card.serverId.isBlank() &&
            card.number.isBlank() &&
            card.pendingOperationId.isBlank() &&
            (card.syncState == CardSyncState.DRAFT.name || card.syncState == CardSyncState.FINISHED.name)
        if (neverSent) {
            cardDao.deleteCardLocally(localId)
        } else {
            val nextState = if (card.serverId.isNotBlank() || card.number.isNotBlank()) {
                CardSyncState.PENDING_DELETE.name
            } else {
                // Creation was started without confirmed serverId -> preserve deletion intent and reconcile first
                CardSyncState.NEEDS_RECONCILIATION.name
            }
            cardDao.upsertCard(
                card.copy(
                    deletionMark = true,
                    lifecycle = CardLifecycle.COMPLETED.name,
                    syncState = nextState,
                    pendingOperationId = UUID.randomUUID().toString(),
                    lastError = if (nextState == CardSyncState.NEEDS_RECONCILIATION.name)
                        "Намерение удаления сохранено. Сверьте создание карточки перед удалением на сервере."
                    else "",
                    updatedLocallyAt = System.currentTimeMillis(),
                )
            )
        }
        PolicyResult.Allowed
    }

    suspend fun appendTrackPoint(
        cardLocalId: String,
        lat: Double,
        lon: Double,
        accuracyMeters: Float,
        speedMps: Float,
        today: LocalDate = LocalDate.now(),
    ): Boolean = db.withTransaction {
        val bundle = cardDao.getCardWithDetails(cardLocalId) ?: return@withTransaction false
        if (!CardPolicy.check(bundle.card, CardOperation.RECORD_TRACK, today).isAllowed) return@withTransaction false
        val existing = cardDao.getTrackPoints(cardLocalId)
        val last = existing.lastOrNull()
        val prevLatLon = last?.let { ru.rubirds.app.util.LatLon(it.latitude, it.longitude) }
        val nowMs = System.currentTimeMillis()
        val prevMs = last?.let {
            runCatching { LocalDateTime.parse(it.recordedAtIso).atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli() }.getOrNull()
        }
        if (!GeoUtils.shouldAcceptTrackPoint(prevLatLon, prevMs, lat, lon, nowMs, accuracyMeters)) {
            return@withTransaction false
        }
        val nowIso = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd'T'HH:mm:ss"))
        cardDao.insertTrackPoint(
            TrackPointEntity(
                cardLocalId = cardLocalId,
                recordedAtIso = nowIso,
                latitude = lat,
                longitude = lon,
                accuracyMeters = accuracyMeters,
                speedMps = speedMps,
            )
        )
        // Q1.4 / G1: O(1) incremental distance update without O(N^2) rescan, skipping gaps > 90s
        val isGap = prevMs != null && (nowMs - prevMs) > 90_000L
        val segKm = if (prevLatLon != null && !isGap) GeoUtils.haversineKm(prevLatLon.lat, prevLatLon.lon, lat, lon) else 0.0
        val len = ((bundle.card.routeLengthKm + segKm) * 1000.0).let { kotlin.math.round(it) / 1000.0 }
        cardDao.upsertCard(bundle.card.copy(routeLengthKm = len, useTrack = true, updatedLocallyAt = nowMs))
        true
    }

    suspend fun getSeasonalSpeciesForChecklist(
        regionCode: String,
        regionName: String,
        lat: Double?,
        lon: Double?,
    ): List<Pair<TaxonEntity, Double>> = withContext(Dispatchers.IO) {
        val allSpecies = catalogDao.getAllSpecies()
        val scoreMap = HashMap<String, Double>()

        if (regionCode.isNotBlank()) {
            for (cl in catalogDao.getChecklistForRegion(regionCode)) {
                scoreMap[cl.taxonCode.filterNot { it.isWhitespace() }] = (scoreMap[cl.taxonCode.filterNot { it.isWhitespace() }] ?: 0.0) + cl.frequency * 2.0 + 1.0
            }
        }

        val month = LocalDate.now().monthValue
        runCatching {
            val probs = api.getSeasonProbs(
                regionName = regionName.ifBlank { null },
                lat = lat,
                lon = lon,
                month = month,
            )
            check(probs.ok) { "Ошибка сезонных данных" }
            for (item in probs.data.items) {
                scoreMap[item.taxonCode] = (scoreMap[item.taxonCode] ?: 0.0) + item.score
            }
        }

        val existingLife = catalogDao.observePersonalSpecies().first().associateBy { it.taxonCode }
        allSpecies.map { sp ->
            val baseScore = scoreMap[sp.code.filterNot { it.isWhitespace() }] ?: 0.0
            val liferBonus = if (existingLife[sp.code.filterNot { it.isWhitespace() }] == null) 0.0 else 0.1
            sp to (baseScore + liferBonus)
        }.sortedWith(compareByDescending<Pair<TaxonEntity, Double>> { it.second }.thenBy { it.first.ru })
    }

    suspend fun fetchNearby(
        lat: Double,
        lon: Double,
        radiusKm: Int,
        days: Int,
        seasonMode: Boolean,
        regionName: String?,
        onlyMine: Boolean = false,
    ): Result<NearbyDataDto> = withContext(Dispatchers.IO) {
        runCatching {
            api.getNearby(
                lat = lat,
                lon = lon,
                radiusKm = radiusKm,
                days = days,
                seasonMode = if (seasonMode) 1 else 0,
                includeHiddenSquares = if (onlyMine) 0 else 1,
                regionName = regionName?.ifBlank { null },
                onlyMine = if (onlyMine) 1 else 0,
                apiVersion = 2,
            ).also { check(it.ok) { "Сервер отклонил запрос" } }.data.also { check(it.periodVersion == 1) { "Обновите сервер поиска рядом" } }.inSearchRadius(lat, lon, radiusKm)
        }
    }

    suspend fun fetchMap(
        goal: String?, region: String?, season: Boolean,
        south: Double,
        north: Double,
        west: Double,
        east: Double,
        taxonCode: String?,
        onlyMine: Boolean,
        includeHidden: Boolean,
        from: String?,
        centerLat: Double? = null,
        centerLon: Double? = null,
        radiusKm: Int? = null,
    ): Result<MapDataDto> = withContext(Dispatchers.IO) {
        runCatching {
            api.getMap(
                limit = 500, dateFrom = from, dateTo = from?.let { java.time.LocalDate.now().toString() },
                goal = goal, regionName = region, season = if (season) 1 else 0,
                south = south,
                north = north,
                west = west,
                east = east,
                centerLat = centerLat,
                centerLon = centerLon,
                radiusKm = radiusKm,
                taxonCode = taxonCode?.filterNot { it.isWhitespace() }?.ifBlank { null },
                onlyMine = if (onlyMine) 1 else 0,
                includeHidden = if (includeHidden && !onlyMine) 1 else 0,
            ).also { check(it.ok && it.data.periodVersion == 1) { "Обновите сервер карты" } }.data
        }
    }

    suspend fun fetchNearbyObservations(
        lat: Double,
        lon: Double,
        radiusKm: Int,
        days: Int,
        seasonMode: Boolean,
        onlyMine: Boolean = false,
        taxonCode: String? = null,
        goal: String? = null,
        regionName: String? = null,
        south: Double? = null,
        north: Double? = null,
        west: Double? = null,
        east: Double? = null,
        sort: String = "date",
        limit: Int = 30,
        offset: Int = 0,
    ): Result<NearbyObservationsPageDto> = withContext(Dispatchers.IO) {
        runCatching {
            api.getNearbyObservations(
                lat = lat,
                lon = lon,
                radiusKm = radiusKm,
                days = days,
                seasonMode = if (seasonMode) 1 else 0,
                onlyMine = if (onlyMine) 1 else 0,
                taxonCode = taxonCode?.filterNot { it.isWhitespace() }?.ifBlank { null },
                goal = goal?.ifBlank { null },
                regionName = regionName?.ifBlank { null },
                south = south,
                north = north,
                west = west,
                east = east,
                sort = sort,
                limit = limit,
                offset = offset,
            ).also { check(it.ok) { "Сервер отклонил запрос встреч" } }.data
        }
    }

    suspend fun fetchSpeciesInfo(taxonCode: String): Result<SpeciesInfoDataDto> = withContext(Dispatchers.IO) {
        runCatching { api.getSpeciesInfo(taxonCode.filterNot { it.isWhitespace() }).also { check(it.ok) { "Сервер отклонил запрос" } }.data }
    }
}

private val onecWriteErrorId = Regex(
    "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}"
)

internal fun uncertainWriteMessage(status: Int?, error: ApiErrorDto?, failure: Throwable): String {
    val detail = when {
        status == 500 && error?.errorCode == "SAVE_ERROR" -> {
            val incident = onecWriteErrorId.find(error.error)?.value
            "1С сообщила об ошибке записи" + (incident?.let { " (код $it)" } ?: " (HTTP 500)")
        }
        status != null -> "Сервер вернул HTTP $status"
        failure is java.net.SocketTimeoutException -> "Истекло время ожидания подтверждения"
        failure is java.io.EOFException || failure is java.net.ProtocolException -> "Получен неполный ответ сервера"
        else -> "Подтверждение записи не получено"
    }
    return "$detail. Карточка сохранена на телефоне. Нажмите «Проверить отправку»."
}

internal fun parseConflict(card: CardEntity, raw: String): ServerCardDto? = runCatching {
    val error = NetworkModule.json.decodeFromString<ApiErrorDto>(raw)
    error.current?.takeIf {
        error.errorCode == "VERSION_CONFLICT" && it.version.isNotBlank() && it.id.isNotBlank() &&
            (if (card.serverId.isNotBlank()) card.serverId == it.id
             else card.externalId.isNotBlank() && card.externalId == it.externalId)
    }
}.getOrNull()

internal fun shouldImport(existing: CardEntity?, remote: ServerCardDto): Boolean {
    if (existing == null) return true
    if (existing.syncState != CardSyncState.SYNCED.name || existing.conflictJson.isNotBlank()) return false
    return remote.version.isBlank() || existing.serverVersion != remote.version ||
        existing.serverId != remote.id || existing.deletionMark != remote.deletionMark
}

internal fun validJournalPage(page: ObservationsPageResponseDto, offset: Int, total: Int,
                              limit: Int, seen: MutableSet<String>): Boolean {
    if (!page.ok || page.offset != offset || page.total != total || offset != seen.size ||
        page.items.size != minOf(limit, total - offset)) return false
    return page.items.all { it.id.isNotBlank() && seen.add(it.id) }
}
