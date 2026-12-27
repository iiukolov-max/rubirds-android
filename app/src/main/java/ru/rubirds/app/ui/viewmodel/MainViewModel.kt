package ru.rubirds.app.ui.viewmodel

import android.annotation.SuppressLint
import android.app.Application
import android.content.Context
import android.location.LocationManager
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import ru.rubirds.app.RuBirdsApp
import ru.rubirds.app.data.local.*
import ru.rubirds.app.data.remote.dto.*
import ru.rubirds.app.data.repository.AuthResult
import ru.rubirds.app.data.repository.applyingEditableSnapshot
import ru.rubirds.app.data.repository.toEntity
import ru.rubirds.app.data.sync.SyncWorker
import ru.rubirds.app.location.LiveTrackState
import ru.rubirds.app.location.TrackRecordingService
import ru.rubirds.app.security.AppPreferences
import ru.rubirds.app.security.AppThemeMode
import ru.rubirds.app.security.TargetPriority
import ru.rubirds.app.util.GeoUtils
import ru.rubirds.app.util.LatLon
import ru.rubirds.app.voice.AndroidSpeechEngine
import ru.rubirds.app.voice.AndroidVoiceTtsManager
import ru.rubirds.app.voice.BirdVoiceMatcher
import ru.rubirds.app.voice.DuplicateResolution
import ru.rubirds.app.voice.SpeechEngineState
import ru.rubirds.app.voice.SpeechHypothesis
import ru.rubirds.app.voice.VoiceCardObs
import ru.rubirds.app.voice.VoiceCommand
import ru.rubirds.app.voice.VoiceCommandExecutor
import ru.rubirds.app.voice.VoiceCommandParser
import ru.rubirds.app.voice.VoiceConfidenceTier
import ru.rubirds.app.voice.VoiceCount
import ru.rubirds.app.voice.VoiceCountKind
import ru.rubirds.app.voice.VoiceDiagnosticEntry
import ru.rubirds.app.voice.VoiceDialogState
import ru.rubirds.app.voice.VoiceDictionaryIndex
import ru.rubirds.app.voice.VoiceDraftStore
import ru.rubirds.app.voice.VoiceEngineState
import ru.rubirds.app.voice.VoiceObservationBackend
import ru.rubirds.app.voice.VoiceObservationParser
import ru.rubirds.app.voice.VoiceOperationJournal
import ru.rubirds.app.voice.VoiceOperationRecord
import ru.rubirds.app.voice.VoiceOperationType
import ru.rubirds.app.voice.VoiceParsedItem
import ru.rubirds.app.voice.VoiceResourceLoader
import ru.rubirds.app.voice.VoiceSaveResult
import ru.rubirds.app.voice.VoiceMatchResult
import java.util.Locale

data class AuthUiState(
    val loading: Boolean = false,
    val error: String = "",
)

data class NearbyUiState(
    val loading: Boolean = false,
    val stale: Boolean = false,
    val error: String = "",
    val radiusKm: Int = 30,
    val days: Int = 30,
    val seasonMode: Boolean = false,
    val centerMode: SearchCenterMode = SearchCenterMode.FOLLOW_GPS,
    val gpsLat: Double? = null,
    val gpsLon: Double? = null,
    val customLat: Double? = null,
    val customLon: Double? = null,
    val appliedOnlyMine: Boolean? = null,
    val appliedFilters: NearbyFilters? = null,
    val data: NearbyDataDto? = null,
) {
    val effectiveCenterLat: Double?
        get() = if (centerMode == SearchCenterMode.FIXED_POINT) customLat else (gpsLat ?: customLat)
    val effectiveCenterLon: Double?
        get() = if (centerMode == SearchCenterMode.FIXED_POINT) customLon else (gpsLon ?: customLon)
}

data class MapUiState(
    val loading: Boolean = false,
    val error: String = "",
    val onlyMine: Boolean = false,
    val showHotspots: Boolean = true,
    val filterTaxonCode: String = "",
    val data: MapDataDto? = null,
)

data class NearbyObservationsUiState(
    val loading: Boolean = false,
    val loadingMore: Boolean = false,
    val error: String = "",
    val title: String = "",
    val subtitle: String = "",
    val speciesChips: List<String> = emptyList(),
    val sort: String = "date",
    val total: Int = 0,
    val hasMore: Boolean = false,
    val items: List<NearbyObservationItemDto> = emptyList(),
    val contextKey: String = "",
)

class MainViewModel(application: Application) : AndroidViewModel(application) {
    private val container = (application as RuBirdsApp).container
    private val repo = container.repository
    suspend fun filteredStats(year: Int?, path: List<String>) = repo.filteredStats(year, path)
    private val prefsStore = container.prefsStore
    val mapDownloader = container.mapDownloader
    val voiceEngine = container.voiceEngine

    val session = repo.sessionFlow.stateIn(viewModelScope, SharingStarted.Eagerly, container.sessionStore.session.value)
    val prefs: StateFlow<AppPreferences> = repo.prefsFlow.stateIn(viewModelScope, SharingStarted.Eagerly, prefsStore.state.value)
    val species: StateFlow<List<TaxonEntity>> = repo.observeSpecies().stateIn(viewModelScope, SharingStarted.Lazily, emptyList())
    val regions: StateFlow<List<RegionEntity>> = repo.observeRegions().stateIn(viewModelScope, SharingStarted.Lazily, emptyList())
    val biotopes: StateFlow<List<BiotopeEntity>> = repo.observeBiotopes().stateIn(viewModelScope, SharingStarted.Lazily, emptyList())
    val weatherList: StateFlow<List<WeatherEntity>> = repo.observeWeather().stateIn(viewModelScope, SharingStarted.Lazily, emptyList())
    val criteria: StateFlow<List<BreedingCriterionEntity>> = repo.observeCriteria().stateIn(viewModelScope, SharingStarted.Lazily, emptyList())
    val personalSpecies: StateFlow<List<PersonalSpeciesEntity>> = repo.observePersonalSpecies().stateIn(viewModelScope, SharingStarted.Lazily, emptyList())
    val allCards: StateFlow<List<CardWithObservations>> = repo.observeAllCards().stateIn(viewModelScope, SharingStarted.Lazily, emptyList())
    val pendingSyncCount: StateFlow<Int> = repo.observePendingCount().stateIn(viewModelScope, SharingStarted.Lazily, 0)
    val offlineMaps: StateFlow<List<OfflineMapRegionEntity>> = repo.observeOfflineMaps().stateIn(viewModelScope, SharingStarted.Lazily, emptyList())
    val liveTrack: StateFlow<LiveTrackState> = TrackRecordingService.liveState
    val voiceState: StateFlow<VoiceEngineState> = voiceEngine.state

    private val _authUi = MutableStateFlow(AuthUiState())
    val authUi: StateFlow<AuthUiState> = _authUi.asStateFlow()

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val _activeCardId = MutableStateFlow<String?>(null)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val activeEditSessionCardIds: StateFlow<Set<String>> = session
        .flatMapLatest { s ->
            val login = s?.login?.trim().orEmpty()
            if (login.isBlank()) flowOf(emptySet()) else repo.observeActiveEditSessionIds(login).map { it.toSet() }
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, emptySet())

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val activeEditSession: StateFlow<CardEditSessionEntity?> = combine(_activeCardId, session) { id, s ->
        id to s?.login?.trim().orEmpty()
    }.flatMapLatest { (id, login) ->
        if (id == null || login.isBlank()) flowOf(null) else repo.observeEditSession(login, id)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val activeEditHasChanges: StateFlow<Boolean> = activeEditSession
        .map { it?.hasChanges == true }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    val activeEditDraftObservationJson: StateFlow<String> = activeEditSession
        .map { it?.draftObservationJson.orEmpty() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, "")

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val _baseActiveCard: StateFlow<CardWithObservations?> = _activeCardId
        .flatMapLatest { id -> if (id == null) flowOf(null) else repo.observeCard(id) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    val activeCard: StateFlow<CardWithObservations?> = combine(_baseActiveCard, activeEditSession) { base, editSess ->
        if (base == null || editSess == null || base.card.lifecycle != CardLifecycle.COMPLETED.name) {
            base
        } else {
            val snap = runCatching {
                ru.rubirds.app.data.remote.NetworkModule.json.decodeFromString<ru.rubirds.app.data.repository.EditableCardSnapshot>(
                    editSess.cardSnapshotJson
                )
            }.getOrNull()
            if (snap != null) base.applyingEditableSnapshot(snap) else base
        }
    }.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private fun decodeActiveEditSnapshot(): ru.rubirds.app.data.repository.EditableCardSnapshot? {
        val sess = activeEditSession.value ?: return null
        return runCatching {
            ru.rubirds.app.data.remote.NetworkModule.json.decodeFromString<ru.rubirds.app.data.repository.EditableCardSnapshot>(
                sess.cardSnapshotJson
            )
        }.getOrNull()
    }

    fun beginEditActiveCard(onStarted: (Boolean) -> Unit = {}) {
        val cardId = _activeCardId.value ?: return
        viewModelScope.launch {
            val res = repo.beginEdit(cardId)
            res.onSuccess {
                onStarted(true)
            }.onFailure { err ->
                _syncMessage.value = err.message ?: "Не удалось начать редактирование."
                onStarted(false)
            }
        }
    }

    // BUG-08: dequeue PENDING_UPLOAD card and begin isolated edit session
    fun dequeueAndBeginEditActiveCard(onStarted: (Boolean) -> Unit = {}) {
        val cardId = _activeCardId.value ?: return
        viewModelScope.launch {
            val res = repo.dequeueAndBeginEdit(cardId)
            res.onSuccess {
                onStarted(true)
            }.onFailure { err ->
                _syncMessage.value = err.message ?: "Не удалось снять карточку с очереди."
                onStarted(false)
            }
        }
    }

    // BUG-07: persist unfinished observation editor fields
    fun readFieldDraft(owner: String, card: String, row: String) =
        container.sessionStore.readFieldDraft(owner, card, row)

    fun writeFieldDraft(owner: String, card: String, row: String, json: String) =
        container.sessionStore.writeFieldDraft(owner, card, row, json)

    fun saveDraftObservation(draftJson: String) {
        val cardId = _activeCardId.value ?: return
        viewModelScope.launch {
            repo.saveDraftObservation(cardId, draftJson)
        }
    }

    fun commitEditActiveCard(onDone: (ru.rubirds.app.data.repository.CommitEditOutcome) -> Unit = {}) {
        val cardId = _activeCardId.value ?: return
        viewModelScope.launch {
            cardWrite?.join()
            pointWrites.toList().forEach { it.join() }
            val res = repo.commitEdit(cardId)
            res.onSuccess { r ->
                if (r.message.isNotBlank()) _syncMessage.value = r.message
                onDone(r.outcome)
            }.onFailure { err ->
                _syncMessage.value = err.message ?: "Не удалось сохранить изменения."
                onDone(ru.rubirds.app.data.repository.CommitEditOutcome.INVALID_DATA)
            }
        }
    }

    fun discardEditActiveCard(onDone: () -> Unit = {}) {
        val cardId = _activeCardId.value ?: return
        viewModelScope.launch {
            cardWrite?.join()
            pointWrites.toList().forEach { it.join() }
            repo.discardEdit(cardId)
            _syncMessage.value = "Изменения отменены"
            onDone()
        }
    }

    fun restoreCardFromServer(localId: String, onDone: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val res = repo.restoreFromServer(localId)
            res.onSuccess { msg ->
                _syncMessage.value = msg
                reloadSeasonalScores()
                onDone(true)
            }.onFailure { err ->
                _syncMessage.value = err.message ?: "Карточку восстановить не удалось. Данные на устройстве сохранены."
                onDone(false)
            }
        }
    }

    fun fetchUnknownGpsMode(localId: String) {
        viewModelScope.launch {
            repo.fetchUnknownGpsModeIfNeeded(localId)
        }
    }

    private val _seasonalScores = MutableStateFlow<Map<String, Double>>(emptyMap())
    val seasonalScores: StateFlow<Map<String, Double>> = _seasonalScores.asStateFlow()

    private val _syncMessage = MutableStateFlow<String?>(null)
    val syncMessage: StateFlow<String?> = _syncMessage.asStateFlow()

    // V02 / BUG-003: single observable calendar day synced with system time/date/timezone and next local midnight
    private val _currentDay = MutableStateFlow(java.time.LocalDate.now())
    val currentDay: StateFlow<java.time.LocalDate> = _currentDay.asStateFlow()
    private var midnightJob: kotlinx.coroutines.Job? = null
    private val timeChangeReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: android.content.Intent?) {
            refreshCurrentDay()
            scheduleNextMidnightTick()
        }
    }
    private var timeReceiverRegistered = false

    fun refreshCurrentDay() {
        val nowDay = java.time.LocalDate.now()
        if (_currentDay.value != nowDay) {
            _currentDay.value = nowDay
        }
        enforceDayBoundaryIfNeeded()
    }

    private fun scheduleNextMidnightTick() {
        midnightJob?.cancel()
        midnightJob = viewModelScope.launch {
            while (true) {
                val zone = java.time.ZoneId.systemDefault()
                val now = java.time.ZonedDateTime.now(zone)
                val nextMidnight = now.toLocalDate().plusDays(1).atStartOfDay(zone)
                val waitMs = java.time.Duration.between(now, nextMidnight).toMillis().coerceAtLeast(1_000L) + 500L
                kotlinx.coroutines.delay(waitMs)
                refreshCurrentDay()
            }
        }
    }

    private val _catalogError = MutableStateFlow<String?>(null)
    val catalogError: StateFlow<String?> = _catalogError.asStateFlow()

    private val _isSyncing = MutableStateFlow(false)
    val isSyncing: StateFlow<Boolean> = _isSyncing.asStateFlow()

    private val _regionChecklistCodes = MutableStateFlow<List<RegionalChecklistEntryEntity>>(emptyList())
    val regionChecklistCodes: StateFlow<List<RegionalChecklistEntryEntity>> = _regionChecklistCodes.asStateFlow()

    private val _regionChecklistName = MutableStateFlow("")
    val regionChecklistName: StateFlow<String> = _regionChecklistName.asStateFlow()

    private val _countryChecklistCodes = MutableStateFlow<Pair<String, List<RegionalChecklistEntryEntity>>>("" to emptyList())
    val countryChecklistCodes: StateFlow<Pair<String, List<RegionalChecklistEntryEntity>>> = _countryChecklistCodes.asStateFlow()

    private val _liferBanner = MutableStateFlow<String?>(null)
    val liferBanner: StateFlow<String?> = _liferBanner.asStateFlow()

    private val _nearbyUi = MutableStateFlow(
        NearbyUiState(
            radiusKm = prefsStore.state.value.nearbyRadiusKm,
            days = prefsStore.state.value.nearbyDays,
            seasonMode = prefsStore.state.value.nearbySeasonMode,
        )
    )
    val nearbyUi: StateFlow<NearbyUiState> = _nearbyUi.asStateFlow()

    private val _mapUi = MutableStateFlow(MapUiState())
    val mapUi: StateFlow<MapUiState> = _mapUi.asStateFlow()

    private val _nearbyObsUi = MutableStateFlow(NearbyObservationsUiState())
    val nearbyObsUi: StateFlow<NearbyObservationsUiState> = _nearbyObsUi.asStateFlow()

    val statsUi: StateFlow<StatsDataDto?> = prefs.map { it.lastObserverStatsJson }
        .distinctUntilChanged().map { repo.getCachedStats() }
        .stateIn(viewModelScope, SharingStarted.Eagerly, repo.getCachedStats())
    val listCatalog = combine(repo.observeTaxons(), statsUi) { all, stats ->
        val keys = stats?.lifeSpeciesCodes.orEmpty().map(::speciesKey).toSet()
        all.filter { it.isSpecies || speciesKey(it.code) in keys }
    }.flowOn(kotlinx.coroutines.Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())
    val seen = combine(allCards, personalSpecies, statsUi, listCatalog, prefs.map { it.hybridKeys to it.introduced }.distinctUntilChanged()) { cards, personal, stats, catalog, rules ->
        val (excluded, introduced) = rules
        val regionList = regions.value
        val year = java.time.LocalDate.now().year.toString()
        val local = cards.filterNot { it.card.deletionMark }.flatMap { card ->
            val regional = introducedKeysForRegionChain(card.card.regionCode, regionList, introduced)
            card.observations.filterNot { speciesKey(it.taxonCode) in regional }.map { it.taxonCode to card.card.dateIso.startsWith(year) }
        }
        seenHistory(stats, personal, local, catalog.map { it.code }, excluded)
    }.flowOn(kotlinx.coroutines.Dispatchers.Default).stateIn(viewModelScope, SharingStarted.Eagerly, SeenHistory())

    private val _voiceSuggestions = MutableStateFlow<List<VoiceMatchResult>>(emptyList())
    val voiceSuggestions: StateFlow<List<VoiceMatchResult>> = _voiceSuggestions.asStateFlow()

    private val _selectedSpeciesDetail = MutableStateFlow<Pair<TaxonEntity, SpeciesInfoDataDto?>?>(null)
    val selectedSpeciesDetail: StateFlow<Pair<TaxonEntity, SpeciesInfoDataDto?>?> = _selectedSpeciesDetail.asStateFlow()

    private val _currentGps = MutableStateFlow<LatLon?>(null)
    val currentGps: StateFlow<LatLon?> = _currentGps.asStateFlow()

    init {
        scheduleNextMidnightTick()
        runCatching {
            val filter = android.content.IntentFilter().apply {
                addAction(android.content.Intent.ACTION_DATE_CHANGED)
                addAction(android.content.Intent.ACTION_TIME_CHANGED)
                addAction(android.content.Intent.ACTION_TIMEZONE_CHANGED)
            }
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                application.registerReceiver(timeChangeReceiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                @Suppress("UnspecifiedRegisterReceiverFlag")
                application.registerReceiver(timeChangeReceiver, filter)
            }
            timeReceiverRegistered = true
        }
        viewModelScope.launch {
            repo.seedOfflineMapCatalogIfEmpty()
        }
        viewModelScope.launch {
            if (container.sessionStore.hasCredentials()) {
                repo.pruneEmptyLocalDrafts()
                val card = repo.latestDraft()
                _activeCardId.value = card?.localId
                refreshAll(full = false)
            }
        }
        viewModelScope.launch {
            liveTrack.collect { st ->
                if (st.lastLat != null && st.lastLon != null) {
                    val ll = LatLon(st.lastLat, st.lastLon)
                    _currentGps.value = ll
                    val activeId = _activeCardId.value
                    if (activeId != null && st.isRecording && st.activeCardId == activeId) {
                        maybeCheckRegionCrossing(activeId, ll)
                    }
                }
            }
        }
    }

    fun signIn(login: String, password: String) {
        viewModelScope.launch {
            if (_authUi.value.loading) return@launch
            _authUi.value = AuthUiState(loading = true)
            when (val res = repo.login(login, password)) {
                is AuthResult.Success -> {
                    _authUi.value = AuthUiState(loading = false)
                    val card = repo.latestDraft()
                    _activeCardId.value = card?.localId
                    refreshAll(full = prefsStore.state.value.lastObservationsSyncIso.isBlank())
                }
                is AuthResult.Failure -> {
                    _authUi.value = AuthUiState(loading = false, error = res.message)
                }
            }
        }
    }

    fun signOut() {
        viewModelScope.launch {
            TrackRecordingService.stop(getApplication())
            stopVoiceFlow()
            mapDownloader.cancelAllDownloads()
            repo.logout()
            _activeCardId.value = null
        }
    }

    val journalProgress = repo.journalProgress
    fun refreshAll(full: Boolean = false) {
        if (_isSyncing.value) return
        viewModelScope.launch {
            _isSyncing.value = true
            _catalogError.value = null
            val res = repo.syncAll(fullObservations = full)
            res.onSuccess { msg ->
                _syncMessage.value = msg

                if (msg.contains("справочники:")) {
                    _catalogError.value = msg
                }
                reloadSeasonalScores()
            }.onFailure { err ->
                ru.rubirds.app.data.remote.NetworkErrorMapper.logDiagnostic("RuBirdsSync", "refreshAll", err)
                val txt = ru.rubirds.app.data.remote.NetworkErrorMapper.toUserMessage(err)
                _catalogError.value = txt
                _syncMessage.value = txt
            }
            _isSyncing.value = false
        }
    }

    fun refreshCatalogsOnly() {
        viewModelScope.launch {
            _isSyncing.value = true
            _catalogError.value = null
            val res = repo.syncCatalogs(force = true)
            res.onSuccess {
                _syncMessage.value = "Справочники обновлены"
                reloadSeasonalScores()
            }.onFailure { err ->
                ru.rubirds.app.data.remote.NetworkErrorMapper.logDiagnostic("RuBirdsSync", "refreshCatalogsOnly", err)
                val txt = ru.rubirds.app.data.remote.NetworkErrorMapper.toUserMessage(err)
                _catalogError.value = txt
                _syncMessage.value = txt
            }
            _isSyncing.value = false
        }
    }

    fun clearSyncMessage() {
        _syncMessage.value = null
    }

    fun clearLiferBanner() {
        _liferBanner.value = null
    }

    fun reloadSeasonalScores() {
        viewModelScope.launch {
            val card = activeCard.value?.card
            val regCode = card?.regionCode ?: prefs.value.defaultRegionCode
            val regName = regions.value.firstOrNull { it.code == regCode }?.name ?: prefs.value.defaultRegionName
            val gps = _currentGps.value ?: readLastKnownLocation()
            val allRegions = regions.value.ifEmpty { repo.getRegionsSnapshot() }
            val (effRegName, effRegList) = repo.getEffectiveChecklistForRegion(regCode, allRegions)
            _regionChecklistName.value = effRegName.ifBlank { regName }
            _regionChecklistCodes.value = effRegList
            _countryChecklistCodes.value = repo.getCountryChecklistForRegion(regCode, allRegions)
            val list = repo.getSeasonalSpeciesForChecklist(
                regionCode = regCode,
                regionName = regName,
                lat = gps?.lat,
                lon = gps?.lon,
            )
            _seasonalScores.value = list.associate { it.first.code to it.second }
        }
    }

    fun updateDefaultRegion(regionCode: String, regionName: String) {
        prefsStore.update { it.copy(defaultRegionCode = regionCode, defaultRegionName = regionName) }
        reloadSeasonalScores()
    }

    @SuppressLint("MissingPermission")
    fun readLastKnownLocation(
        maxAgeMs: Long = 5 * 60_000L,
        maxAccuracyM: Float = 500f,
    ): LatLon? {
        val lm = getApplication<Application>().getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val nowNs = android.os.SystemClock.elapsedRealtimeNanos()
        val candidates = ru.rubirds.app.location.LocationFixSelector.lastKnownProviders(lm).mapNotNull { provider ->
            runCatching { lm.getLastKnownLocation(provider) }.getOrNull()?.let {
                ru.rubirds.app.location.LocationFixSelector.toCandidate(it, nowNs)
            }
        }
        val best = ru.rubirds.app.location.LocationFixSelector.pickBest(candidates, maxAgeMs, maxAccuracyM) ?: return null
        val ll = LatLon(best.lat, best.lon)
        _currentGps.value = ll
        return ll
    }

    fun requestFreshLocation(onResult: (LatLon?) -> Unit) {
        viewModelScope.launch {
            val fresh = pointLocation(warn = false)
            onResult(fresh)
        }
    }

    fun startNewDraftCard() {
        viewModelScope.launch {
            TrackRecordingService.stop(getApplication())
            _liferBanner.value = null
            repo.pruneEmptyLocalDrafts()
            val fresh = repo.createFreshDraftCard()
            val list = regions.value
            val normalizedCode = if (fresh.regionCode.isNotBlank() && list.isNotEmpty()) {
                val byCode = list.associateBy { it.code }
                byCode[fresh.regionCode]?.let {
                    ru.rubirds.app.ui.components.elevateToRegionLevel(it, byCode).code
                } ?: fresh.regionCode
            } else {
                fresh.regionCode
            }
            if (normalizedCode != fresh.regionCode) {
                repo.updateCard(fresh.copy(regionCode = normalizedCode))
            }
            autoRegionId = fresh.localId
            _activeCardId.value = fresh.localId
            reloadSeasonalScores()
            detectRegion()
        }
    }

    private var autoRegionId: String? = null
    val currentCountry = MutableStateFlow("")
    val detectedRegionCode = MutableStateFlow("")
    private val _regionCrossing = MutableStateFlow<ru.rubirds.app.ui.components.RegionCrossingPrompt?>(null)
    val regionCrossing: StateFlow<ru.rubirds.app.ui.components.RegionCrossingPrompt?> = _regionCrossing.asStateFlow()
    private var dismissedCrossingKey: String? = null
    private var lastCrossCheckMs: Long = 0L
    private var lastCrossCheckPos: LatLon? = null

    val frequentRegionCodes: StateFlow<List<String>> =
        combine(allCards, regions) { cards, regs ->
            ru.rubirds.app.ui.components.computeFrequentRegionCodes(
                cards.map { it.card.regionCode },
                regs,
                limit = 5,
            )
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    fun selectRegion(code: String) {
        autoRegionId = null
        _regionCrossing.value = null
        updateActiveCard { it.copy(regionCode = code) }
    }

    fun dismissRegionCrossing() {
        val p = _regionCrossing.value
        if (p != null) {
            dismissedCrossingKey = "${p.cardLocalId}:${p.currentRegionCode}->${p.detectedRegionCode}"
        }
        _regionCrossing.value = null
    }

    fun switchCardRegionToCountry() {
        val p = _regionCrossing.value ?: return
        _regionCrossing.value = null
        dismissedCrossingKey = null
        selectRegion(p.countryCode)
        _syncMessage.value = "Регион карточки изменён на «${p.countryName}»"
    }

    fun createNewCardForCrossing() {
        val p = _regionCrossing.value ?: return
        _regionCrossing.value = null
        dismissedCrossingKey = null
        viewModelScope.launch {
            val wasTracking = liveTrack.value.isRecording && liveTrack.value.activeCardId == p.cardLocalId
            if (wasTracking) TrackRecordingService.stop(getApplication())
            cardWrite?.join()
            pointWrites.toList().forEach { it.join() }
            repo.finishLocal(p.cardLocalId)
            _liferBanner.value = null
            val fresh = repo.createFreshDraftCard()
            repo.updateCard(fresh.copy(regionCode = p.detectedRegionCode))
            autoRegionId = null
            _activeCardId.value = fresh.localId
            reloadSeasonalScores()
            if (wasTracking) TrackRecordingService.start(getApplication(), fresh.localId)
            _syncMessage.value = "Создана новая карточка: ${p.detectedRegionName}"
        }
    }

    private fun maybeCheckRegionCrossing(cardId: String, ll: LatLon) {
        val now = System.currentTimeMillis()
        val prev = lastCrossCheckPos
        val movedFar = prev == null || GeoUtils.haversineKm(prev.lat, prev.lon, ll.lat, ll.lon) >= 1.5
        if (!movedFar && now - lastCrossCheckMs < 60_000L) return
        lastCrossCheckMs = now
        lastCrossCheckPos = ll
        viewModelScope.launch { resolveRegion(cardId, ll, checkCrossing = true) }
    }

    fun detectRegion() {
        val id = _activeCardId.value ?: return
        viewModelScope.launch {
            val p = pointLocation(false) ?: return@launch
            resolveRegion(id, p, checkCrossing = false)
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun resolveRegion(id: String, p: LatLon, checkCrossing: Boolean = false) {
        val address = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            runCatching {
                android.location.Geocoder(getApplication<Application>(), java.util.Locale("ru"))
                    .getFromLocation(p.lat, p.lon, 1)?.firstOrNull()
            }.getOrNull()
        } ?: return
        if (_activeCardId.value != id) return
        val list = regions.value
        val country = list.singleOrNull { it.name.equals(address.countryName, true) }
            ?: list.singleOrNull { it.regionCode.isNotBlank() && it.regionCode.equals(address.countryCode, true) }
            ?: return
        currentCountry.value = country.code
        val chosen = ru.rubirds.app.ui.components.matchRegionByAddress(list, country, address.adminArea, address.locality)
        detectedRegionCode.value = chosen.code
        val bundle = activeCard.value
        if (bundle?.card?.localId != id) return
        if (id == autoRegionId && bundle.observations.isEmpty()) {
            autoRegionId = null
            updateActiveCard { it.copy(regionCode = chosen.code) }
            return
        }
        if (!checkCrossing) return
        val byCode = list.associateBy { it.code }
        val prompt = ru.rubirds.app.ui.components.detectOblastCrossing(
            cardLocalId = id,
            cardRegionCode = bundle.card.regionCode,
            detectedRegion = chosen,
            country = country,
            byCode = byCode,
        )
        if (prompt != null) {
            val key = "${prompt.cardLocalId}:${prompt.currentRegionCode}->${prompt.detectedRegionCode}"
            if (key != dismissedCrossingKey && _regionCrossing.value?.detectedRegionCode != prompt.detectedRegionCode) {
                _regionCrossing.value = prompt
            }
        }
    }

    fun openCardForEditing(localId: String) {
        viewModelScope.launch {
            _liferBanner.value = null
            _regionCrossing.value = null
            _activeCardId.value = localId
            reloadSeasonalScores()
            // Stage 2 & 3: repair derived lat/lon cache and backfill unknown gpsInHeader safely
            val bundle = allCards.value.firstOrNull { it.card.localId == localId }
            bundle?.observations?.forEach { obs ->
                if (obs.gps.isNotBlank() && (obs.latitude == null || obs.longitude == null)) {
                    repo.repairCachedLatLonIfNeeded(obs)
                }
            }
            if (bundle != null && bundle.card.gpsInHeader == null && bundle.card.serverId.isNotBlank()) {
                repo.fetchUnknownGpsModeIfNeeded(localId)
            }
        }
    }

    private var cardWrite: kotlinx.coroutines.Job? = null

    fun updateActiveCard(transform: (CardEntity) -> CardEntity) {
        val current = activeCard.value?.card ?: return
        cardWrite = viewModelScope.launch {
            if (activeEditSession.value != null && current.lifecycle == CardLifecycle.COMPLETED.name) {
                var newRegionCode = current.regionCode
                val mutRes = repo.mutateEdit(current.localId) { bundle, snap ->
                    val currentProjected = bundle.applyingEditableSnapshot(snap).card
                    val updated = transform(currentProjected)
                    val sanitized = ru.rubirds.app.data.repository.sanitizeUserCardUpdate(currentProjected, updated)
                    newRegionCode = sanitized.regionCode
                    snap.copy(
                        regionCode = sanitized.regionCode,
                        biotopeCode = sanitized.biotopeCode,
                        weatherCode = sanitized.weatherCode,
                        route = sanitized.route,
                        comment = sanitized.comment,
                        temperature = sanitized.temperature,
                        fullList = sanitized.fullList,
                        hideGps = sanitized.hideGps,
                        noGbif = sanitized.noGbif,
                        useTrack = sanitized.useTrack,
                        feeder = sanitized.feeder,
                        observersCsv = sanitized.observersCsv,
                    )
                }
                when (mutRes) {
                    is ru.rubirds.app.data.repository.EditMutationResult.SnapshotCorrupted -> _syncMessage.value = mutRes.message
                    is ru.rubirds.app.data.repository.EditMutationResult.WriteError -> _syncMessage.value = mutRes.message
                    else -> Unit
                }
                if (newRegionCode != current.regionCode) {
                    reloadSeasonalScores()
                }
                return@launch
            }
            val updated = transform(current)
            val res = repo.updateCard(updated)
            if (res is ru.rubirds.app.data.repository.PolicyResult.Denied) {
                _syncMessage.value = res.reason
                return@launch
            }
            if (updated.regionCode != current.regionCode) {
                reloadSeasonalScores()
            }
        }
    }

    private val pointWrites = mutableListOf<kotlinx.coroutines.Job>()

    fun enforceDayBoundaryIfNeeded(): Boolean {
        val bundle = activeCard.value ?: return false
        if (ru.rubirds.app.data.repository.isCardForToday(bundle.card.dateIso)) return false
        if (liveTrack.value.isRecording && liveTrack.value.activeCardId == bundle.card.localId) {
            TrackRecordingService.stop(getApplication())
        }
        if (voiceState.value is VoiceEngineState.Listening) {
            stopVoiceFlow()
        }
        return true
    }

    fun incrementPoint(obs: ObservationEntity, allowRetrospectiveEdit: Boolean = false) {
        val c = activeCard.value?.card
        if (!allowRetrospectiveEdit && c != null && !ru.rubirds.app.data.repository.isCardForToday(c.dateIso)) {
            enforceDayBoundaryIfNeeded()
            _syncMessage.value = "Начался новый день. Создайте новую карточку."
            return
        }
        pointWrites.removeAll { it.isCompleted }
        pointWrites += viewModelScope.launch {
            if (activeEditSession.value != null && c != null && c.lifecycle == CardLifecycle.COMPLETED.name) {
                // BUG-06 + BUG-23: serialized atomic increment inside editMutex + Room transaction
                val mutRes = repo.mutateEdit(c.localId, requiredObservationId = obs.localObsId) { _, snap ->
                    val nextObs = snap.observations.map { row ->
                        if (row.localObsId == obs.localObsId) row.copy(count = (row.count + 1).coerceAtMost(999_999)) else row
                    }
                    snap.copy(observations = nextObs)
                }
                when (mutRes) {
                    is ru.rubirds.app.data.repository.EditMutationResult.SnapshotCorrupted -> _syncMessage.value = mutRes.message
                    is ru.rubirds.app.data.repository.EditMutationResult.WriteError -> _syncMessage.value = mutRes.message
                    else -> Unit
                }
                return@launch
            }
            repo.incrementPoint(obs, allowRetrospectiveEdit = allowRetrospectiveEdit)
        }
    }

    fun leaveChecklist() {
        stopVoiceFlow()
        val bundle = activeCard.value ?: return
        val c = bundle.card
        val trackingThis = liveTrack.value.isRecording && liveTrack.value.activeCardId == c.localId
        if (ru.rubirds.app.data.repository.shouldDiscardEmptyLocalDraft(
                observationsCount = bundle.observations.size,
                trackPointsCount = bundle.trackPoints.size,
                serverId = c.serverId,
                number = c.number,
                isRecordingTrack = trackingThis,
            )
        ) {
            _activeCardId.value = null
            autoRegionId = null
            viewModelScope.launch {
                cardWrite?.join()
                repo.discardEmptyLocalDraft(c.localId)
            }
        }
    }

    fun finishLocal() {
        val bundle = activeCard.value ?: return
        val id = bundle.card.localId
        val check = ru.rubirds.app.data.repository.CardPolicy.check(
            bundle.card,
            ru.rubirds.app.data.repository.CardOperation.FINISH_CARD,
            observationsCount = bundle.observations.size,
        )
        if (check is ru.rubirds.app.data.repository.PolicyResult.Denied) {
            _syncMessage.value = check.reason
            return
        }
        TrackRecordingService.stop(getApplication())
        stopVoiceFlow()
        _activeCardId.value = null
        viewModelScope.launch {
            cardWrite?.join()
            val res = repo.finishLocal(id)
            if (res is ru.rubirds.app.data.repository.PolicyResult.Denied) {
                _syncMessage.value = res.reason
            }
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private suspend fun pointLocation(warn: Boolean = true): LatLon? {
        val app = getApplication<Application>()
        val lm = app.getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val providers = ru.rubirds.app.location.LocationFixSelector.activeProviders(lm)
        val bestCandidate = kotlinx.coroutines.withTimeoutOrNull(8000L) {
            kotlinx.coroutines.suspendCancellableCoroutine<ru.rubirds.app.location.LocationCandidate?> { cont ->
                val signals = providers.map { androidx.core.os.CancellationSignal() }
                val mainHandler = android.os.Handler(android.os.Looper.getMainLooper())
                var remaining = providers.size
                var bestFallback: ru.rubirds.app.location.LocationCandidate? = null
                val refineDeadline = Runnable {
                    if (cont.isActive) {
                        signals.forEach { it.cancel() }
                        cont.resumeWith(Result.success(bestFallback))
                    }
                }
                cont.invokeOnCancellation {
                    mainHandler.removeCallbacks(refineDeadline)
                    signals.forEach { it.cancel() }
                }
                fun finish(result: ru.rubirds.app.location.LocationCandidate?) {
                    if (!cont.isActive) return
                    mainHandler.removeCallbacks(refineDeadline)
                    signals.forEach { it.cancel() }
                    cont.resumeWith(Result.success(result))
                }
                fun accept(fix: android.location.Location?) {
                    if (!cont.isActive) return
                    val cand = fix?.let { ru.rubirds.app.location.LocationFixSelector.toCandidate(it) }
                    if (cand != null) {
                        // Precise fresh fix (GPS or accurate Fused <= 35m) -> accept immediately
                        if (ru.rubirds.app.location.LocationFixSelector.isPrecise(cand)) {
                            finish(cand)
                            return
                        }
                        // Fast coarse/network fix (<= 300m, <= 60s) -> keep as fallback, give GPS 2.5s to refine
                        if (ru.rubirds.app.location.LocationFixSelector.isAcceptable(cand, 60_000L, 300f)) {
                            if (ru.rubirds.app.location.LocationFixSelector.shouldReplace(bestFallback, cand)) {
                                bestFallback = cand
                                _currentGps.value = LatLon(cand.lat, cand.lon)
                            }
                            mainHandler.removeCallbacks(refineDeadline)
                            mainHandler.postDelayed(refineDeadline, 2500L)
                        }
                    }
                    if (--remaining <= 0) {
                        finish(bestFallback)
                    }
                }
                if (providers.isEmpty()) {
                    finish(null)
                    return@suspendCancellableCoroutine
                }
                providers.forEachIndexed { i, provider ->
                    runCatching {
                        androidx.core.location.LocationManagerCompat.getCurrentLocation(
                            lm,
                            provider,
                            signals[i],
                            androidx.core.content.ContextCompat.getMainExecutor(app),
                        ) { accept(it) }
                    }.onFailure { accept(null) }
                }
            }
        }
        val resolved = bestCandidate?.let { LatLon(it.lat, it.lon) }
            ?: readLastKnownLocation(maxAgeMs = 120_000L, maxAccuracyM = 350f)
        if (resolved != null) {
            _currentGps.value = resolved
        } else if (warn) {
            android.widget.Toast.makeText(app, "Нет свежих координат. Укажите точку вручную.", android.widget.Toast.LENGTH_LONG).show()
        }
        return resolved
    }

    /**
     * Confirmed suspend write used by voice flows (Android Speech, Vosk, manual draft commit,
     * voice clarification). Returns [VoiceSaveResult] ONLY after the DB write actually succeeds or fails.
     * Existing manual UI callers continue using [addOrIncrementSpecies].
     */
    suspend fun addOrIncrementSpeciesConfirmed(
        cardId: String,
        taxon: TaxonEntity,
        delta: Int = 1,
        explicitLat: Double? = null,
        explicitLon: Double? = null,
        allowRetrospectiveEdit: Boolean = false,
        allowGps: Boolean = true,
        coordinateSource: ru.rubirds.app.data.repository.CoordinateSource =
            if (allowGps && !allowRetrospectiveEdit) ru.rubirds.app.data.repository.CoordinateSource.LIVE_GPS
            else ru.rubirds.app.data.repository.CoordinateSource.UNKNOWN,
        copiedFromObsId: String? = null,
    ): VoiceSaveResult {
        val activeC = activeCard.value?.takeIf { it.card.localId == cardId }?.card
        if (!allowRetrospectiveEdit && activeC != null && !ru.rubirds.app.data.repository.isCardForToday(activeC.dateIso)) {
            enforceDayBoundaryIfNeeded()
            val msg = "Начался новый день. Создайте новую карточку."
            _syncMessage.value = msg
            return VoiceSaveResult.Failure(msg)
        }
        val cardObs = activeCard.value?.takeIf { it.card.localId == cardId }?.observations.orEmpty()
        val alreadyInCard = cardObs.any { it.taxonCode == taxon.code }
        val history = seen.value
        val introducedForCard = introducedKeysForRegionChain(activeC?.regionCode, regions.value, prefs.value.introduced)
        val isIntroducedHere = speciesKey(taxon.code) in introducedForCard
        val isLifeLifer = !isIntroducedHere && history.isLifer(taxon.code)
        val cardYear = activeC?.dateIso?.let { ru.rubirds.app.data.repository.parseCardCalendarDay(it)?.year }
        val currentYear = java.time.LocalDate.now().year
        val isYearNew = !isIntroducedHere && history.complete &&
            cardYear == currentYear &&
            speciesKey(taxon.code) !in history.year

        return try {
            val addRes = repo.addObservation(
                cardLocalId = cardId,
                taxon = taxon,
                delta = delta,
                lat = explicitLat,
                lon = explicitLon,
                allowRetrospectiveEdit = allowRetrospectiveEdit,
                coordinateSource = coordinateSource,
                copiedFromObsId = copiedFromObsId,
                voiceInput = !allowRetrospectiveEdit,
            )
            when (addRes) {
                is ru.rubirds.app.data.repository.AddObservationResult.Added -> {
                    val created = addRes.obs
                    if (!alreadyInCard && (isLifeLifer || isYearNew)) {
                        _liferBanner.value = when {
                            isLifeLifer -> "Новый лайфер: ${taxon.ru}!"
                            else -> "Новый вид года: ${taxon.ru}!"
                        }
                    }
                    if (prefs.value.voiceBeepFeedback) {
                        triggerVoiceFeedback(!alreadyInCard && isLifeLifer)
                    }
                    val canUseLiveGps = allowGps && !allowRetrospectiveEdit &&
                        activeC != null && ru.rubirds.app.data.repository.CardPolicy.isActiveFieldCard(activeC)
                    if (canUseLiveGps && (explicitLat == null || explicitLon == null)) {
                        viewModelScope.launch {
                            val ll = pointLocation(warn = false) ?: return@launch
                            if (repo.attachLocation(created, ll.lat, ll.lon)) {
                                resolveRegion(cardId, ll, checkCrossing = true)
                            }
                        }
                    }
                    VoiceSaveResult.Success(
                        localObsId = created.localObsId,
                        taxonCode = created.taxonCode,
                        taxonRu = created.ruName,
                        previousCount = 0,
                        newCount = created.count,
                        type = VoiceOperationType.ADD_NEW,
                        isLifer = !alreadyInCard && isLifeLifer,
                        isYearNew = !alreadyInCard && isYearNew,
                    )
                }
                is ru.rubirds.app.data.repository.AddObservationResult.Denied -> {
                    _syncMessage.value = addRes.reason
                    VoiceSaveResult.Failure(addRes.reason)
                }
            }
        } catch (e: Exception) {
            VoiceSaveResult.Failure(e.localizedMessage ?: "Ошибка записи наблюдения")
        }
    }

    fun addOrIncrementSpecies(
        taxon: TaxonEntity,
        delta: Int = 1,
        explicitLat: Double? = null,
        explicitLon: Double? = null,
        fromVoice: Boolean = false,
        allowRetrospectiveEdit: Boolean = false,
        allowGps: Boolean = true,
        coordinateSource: ru.rubirds.app.data.repository.CoordinateSource =
            if (allowGps && !allowRetrospectiveEdit) ru.rubirds.app.data.repository.CoordinateSource.LIVE_GPS
            else ru.rubirds.app.data.repository.CoordinateSource.UNKNOWN,
        copiedFromObsId: String? = null,
    ) {
        val cardId = _activeCardId.value ?: return
        val activeC = activeCard.value?.card
        if (!allowRetrospectiveEdit && activeC != null && !ru.rubirds.app.data.repository.isCardForToday(activeC.dateIso)) {
            enforceDayBoundaryIfNeeded()
            _syncMessage.value = "Начался новый день. Создайте новую карточку."
            return
        }
        pointWrites.removeAll { it.isCompleted }
        pointWrites += viewModelScope.launch {
            val alreadyInCard = activeCard.value?.observations?.any { it.taxonCode == taxon.code } == true
            val history = seen.value
            val introducedForCard = introducedKeysForRegionChain(activeC?.regionCode, regions.value, prefs.value.introduced)
            val isIntroducedHere = speciesKey(taxon.code) in introducedForCard
            val isLifeLifer = !isIntroducedHere && history.isLifer(taxon.code)
            // R11: determine year from card date; disable "Новый вид года" for cards of previous years
            val cardYear = activeC?.dateIso?.let { ru.rubirds.app.data.repository.parseCardCalendarDay(it)?.year }
            val currentYear = java.time.LocalDate.now().year
            val isYearNew = !isIntroducedHere && history.complete &&
                cardYear == currentYear &&
                speciesKey(taxon.code) !in history.year

            if (activeEditSession.value != null && activeC != null && activeC.lifecycle == CardLifecycle.COMPLETED.name) {
                // Stage 4 + BUG-06 + R03 + Section 4: atomic add into isolated working copy
                var deniedMsg: String? = null
                var addedOk = false
                repo.mutateEdit(cardId) { bundle, snap ->
                    when (
                        val addEditRes = ru.rubirds.app.data.repository.addObservationToEditSnapshot(
                            bundle = bundle,
                            snapshot = snap,
                            taxon = taxon,
                            delta = delta,
                            explicitLat = explicitLat,
                            explicitLon = explicitLon,
                            coordinateSource = coordinateSource,
                            copiedFromObsId = copiedFromObsId,
                            today = java.time.LocalDate.now(),
                        )
                    ) {
                        is ru.rubirds.app.data.repository.EditSessionAddResult.Added -> {
                            addedOk = true
                            addEditRes.snapshot
                        }
                        is ru.rubirds.app.data.repository.EditSessionAddResult.Denied -> {
                            deniedMsg = addEditRes.reason
                            null
                        }
                    }
                }
                if (deniedMsg != null) {
                    _syncMessage.value = deniedMsg
                    return@launch
                }
                if (addedOk && !alreadyInCard && (isLifeLifer || isYearNew)) {
                    _liferBanner.value = when {
                        isLifeLifer -> "Новый лайфер: ${taxon.ru}!"
                        else -> "Новый вид года: ${taxon.ru}!"
                    }
                }
                return@launch
            }

            val addRes = repo.addObservation(
                cardLocalId = cardId,
                taxon = taxon,
                delta = delta,
                lat = explicitLat,
                lon = explicitLon,
                allowRetrospectiveEdit = allowRetrospectiveEdit,
                coordinateSource = coordinateSource,
                copiedFromObsId = copiedFromObsId,
            )
            val created = when (addRes) {
                is ru.rubirds.app.data.repository.AddObservationResult.Added -> addRes.obs
                is ru.rubirds.app.data.repository.AddObservationResult.Denied -> {
                    _syncMessage.value = addRes.reason
                    return@launch
                }
            }

            if (!alreadyInCard && (isLifeLifer || isYearNew)) {
                _liferBanner.value = when {
                    isLifeLifer -> "Новый лайфер: ${taxon.ru}!"
                    else -> "Новый вид года: ${taxon.ru}!"
                }
            }
            if (fromVoice && cardId == _activeCardId.value) {
                undoVoice = created to 0
                voiceNotice.value = "Добавлено · " + taxon.ru + " × " + delta
            }
            if (fromVoice && prefs.value.voiceBeepFeedback) {
                triggerVoiceFeedback(!alreadyInCard && isLifeLifer)
            }
            val canUseLiveGps = allowGps && !allowRetrospectiveEdit &&
                activeC != null && ru.rubirds.app.data.repository.CardPolicy.isActiveFieldCard(activeC)
            if (canUseLiveGps && (explicitLat == null || explicitLon == null)) {
                val ll = pointLocation() ?: return@launch
                // R03: only trigger region check and voice undo update if attachLocation actually succeeded
                val attached = repo.attachLocation(created, ll.lat, ll.lon)
                if (attached) {
                    undoVoice?.takeIf { it.first.localObsId == created.localObsId }?.let { (row, change) ->
                        undoVoice = row.copy(latitude = ll.lat, longitude = ll.lon,
                            gps = GeoUtils.formatGps(ll.lat, ll.lon)) to change
                    }
                    viewModelScope.launch { resolveRegion(cardId, ll, checkCrossing = true) }
                }
            } else if (canUseLiveGps && explicitLat != null && explicitLon != null) {
                viewModelScope.launch { resolveRegion(cardId, LatLon(explicitLat, explicitLon), checkCrossing = true) }
            }
        }
    }

    fun updateObservation(
        obs: ObservationEntity,
        explicitCoordinateChange: Boolean = false,
        onSaved: (Boolean) -> Unit = {},
    ) {
        viewModelScope.launch {
            val c = activeCard.value?.card
            if (activeEditSession.value != null && c != null && c.lifecycle == CardLifecycle.COMPLETED.name) {
                if (explicitCoordinateChange && !ru.rubirds.app.data.repository.canManuallyEditObservationCoordinates(c.gpsInHeader)) {
                    _syncMessage.value = when (c.gpsInHeader) {
                        true -> "В карточке с общими координатами измените общую точку в свойствах карточки."
                        else -> "Режим координат карточки не подтверждён сервером."
                    }
                    onSaved(false)
                    return@launch
                }
                // BUG-23 + RC8: unified resolveObservationCoordinateEdit + immutable timeStr
                val res = repo.mutateEdit(
                    localId = c.localId,
                    clearDraftObservation = true,
                    requiredObservationId = obs.localObsId,
                ) { bundle, snap ->
                    val cur = snap.observations.firstOrNull { it.localObsId == obs.localObsId } ?: return@mutateEdit null
                    val resolvedCoords = ru.rubirds.app.data.repository.resolveObservationCoordinateEdit(
                        cardGpsInHeader = bundle.card.gpsInHeader,
                        currentGps = cur.gps,
                        currentLat = cur.latitude,
                        currentLon = cur.longitude,
                        candidateGps = obs.gps,
                        candidateLat = obs.latitude,
                        candidateLon = obs.longitude,
                        explicitCoordinateChange = explicitCoordinateChange,
                    )
                    val updatedRow = cur.copy(
                        taxonCode = obs.taxonCode,
                        ruName = obs.ruName,
                        latName = obs.latName,
                        count = obs.count.coerceIn(1, 999_999),
                        note = obs.note,
                        gps = resolvedCoords.gps,
                        latitude = resolvedCoords.latitude,
                        longitude = resolvedCoords.longitude,
                        timeStr = cur.timeStr,
                        criterionCode = obs.criterionCode,
                        biotopeCode = obs.biotopeCode,
                        notWild = obs.notWild,
                    )
                    val nextList = snap.observations.map { if (it.localObsId == cur.localObsId) updatedRow else it }
                    snap.copy(observations = nextList)
                }
                when (res) {
                    is ru.rubirds.app.data.repository.EditMutationResult.Saved,
                    is ru.rubirds.app.data.repository.EditMutationResult.NoChanges,
                    -> onSaved(true)
                    ru.rubirds.app.data.repository.EditMutationResult.SessionMissing -> {
                        _syncMessage.value = "Сеанс редактирования не найден. Откройте редактирование заново."
                        onSaved(false)
                    }
                    ru.rubirds.app.data.repository.EditMutationResult.ObservationMissing -> {
                        _syncMessage.value = "Строка наблюдения не найдена в рабочей копии."
                        onSaved(false)
                    }
                    is ru.rubirds.app.data.repository.EditMutationResult.SnapshotCorrupted -> {
                        _syncMessage.value = res.message
                        onSaved(false)
                    }
                    is ru.rubirds.app.data.repository.EditMutationResult.WriteError -> {
                        _syncMessage.value = res.message
                        onSaved(false)
                    }
                }
                return@launch
            }
            val res = repo.updateObservation(obs, explicitCoordinateChange = explicitCoordinateChange)
            if (res is ru.rubirds.app.data.repository.PolicyResult.Denied) {
                _syncMessage.value = res.reason
                onSaved(false)
                return@launch
            }
            val lat = obs.latitude
            val lon = obs.longitude
            if (explicitCoordinateChange && lat != null && lon != null && obs.cardLocalId == _activeCardId.value &&
                c != null && ru.rubirds.app.data.repository.CardPolicy.isActiveFieldCard(c)
            ) {
                resolveRegion(obs.cardLocalId, LatLon(lat, lon), checkCrossing = true)
            }
            onSaved(true)
        }
    }

    fun updateCommonCardCoordinates(lat: Double, lon: Double, onDone: (Boolean) -> Unit = {}) {
        viewModelScope.launch {
            val c = activeCard.value?.card
            if (c == null) {
                onDone(false)
                return@launch
            }
            if (!ru.rubirds.app.data.repository.isValidCoordinatePair(lat, lon) || (lat == 0.0 && lon == 0.0)) {
                _syncMessage.value = "Некорректные координаты."
                onDone(false)
                return@launch
            }
            if (!ru.rubirds.app.data.repository.canEditCommonCardCoordinates(c.gpsInHeader)) {
                _syncMessage.value = "Изменение общей точки доступно только для карточек с общими координатами."
                onDone(false)
                return@launch
            }
            if (activeEditSession.value != null && c.lifecycle == CardLifecycle.COMPLETED.name) {
                var deniedReason: String? = null
                val res = repo.mutateEdit(c.localId) { bundle, snap ->
                    val updated = ru.rubirds.app.data.repository.applyCommonCoordinatesToSnapshot(snap, bundle, lat, lon)
                    if (updated == null) {
                        deniedReason = "В карточке с общими координатами значения GPS отсутствуют или противоречат друг другу. Исправьте карточку в 1С."
                    }
                    updated
                }
                if (deniedReason != null) {
                    _syncMessage.value = deniedReason
                    onDone(false)
                    return@launch
                }
                when (res) {
                    is ru.rubirds.app.data.repository.EditMutationResult.Saved,
                    is ru.rubirds.app.data.repository.EditMutationResult.NoChanges,
                    -> {
                        _syncMessage.value = "Общая точка карточки обновлена"
                        onDone(true)
                    }
                    is ru.rubirds.app.data.repository.EditMutationResult.SnapshotCorrupted -> {
                        _syncMessage.value = res.message
                        onDone(false)
                    }
                    is ru.rubirds.app.data.repository.EditMutationResult.WriteError -> {
                        _syncMessage.value = res.message
                        onDone(false)
                    }
                    else -> {
                        _syncMessage.value = "Не удалось обновить общую точку карточки."
                        onDone(false)
                    }
                }
                return@launch
            }
            when (val res = repo.updateCommonCardCoordinates(c.localId, lat, lon)) {
                is ru.rubirds.app.data.repository.PolicyResult.Denied -> {
                    _syncMessage.value = res.reason
                    onDone(false)
                }
                ru.rubirds.app.data.repository.PolicyResult.Allowed -> {
                    _syncMessage.value = "Общая точка карточки обновлена"
                    onDone(true)
                }
            }
        }
    }

    fun removeObservation(obs: ObservationEntity) {
        viewModelScope.launch {
            val c = activeCard.value?.card
            if (activeEditSession.value != null && c != null && c.lifecycle == CardLifecycle.COMPLETED.name) {
                var deniedMsg: String? = null
                repo.mutateEdit(c.localId, clearDraftObservation = true) { bundle, snap ->
                    if (bundle.card.gpsInHeader == null && bundle.card.serverId.isNotBlank()) {
                        deniedMsg = "Режим координат карточки не подтверждён сервером. Изменение состава встреч временно недоступно."
                        return@mutateEdit null
                    }
                    if (snap.observations.size <= 1) {
                        deniedMsg = "Нельзя удалить последний вид завершённой карточки."
                        return@mutateEdit null
                    }
                    val nextList = snap.observations
                        .filterNot { it.localObsId == obs.localObsId }
                        .mapIndexed { idx, row -> row.copy(sortOrder = idx) }
                    snap.copy(observations = nextList)
                }
                if (deniedMsg != null) _syncMessage.value = deniedMsg
                return@launch
            }
            val res = repo.removeObservation(obs.localObsId, obs.cardLocalId)
            if (res is ru.rubirds.app.data.repository.PolicyResult.Denied) {
                _syncMessage.value = res.reason
            }
        }
    }

    fun uploadActiveCard() {
        val bundle = activeCard.value ?: return
        val cardId = bundle.card.localId
        if (!ru.rubirds.app.data.repository.canFinishOrUploadCard(bundle.observations.size)) {
            _syncMessage.value = "Нельзя отправить карточку без видов."
            return
        }
        viewModelScope.launch {
            if (liveTrack.value.activeCardId == cardId && liveTrack.value.isRecording) {
                TrackRecordingService.stop(getApplication())
            }
            cardWrite?.join()
            pointWrites.toList().forEach { it.join() }
            if (repo.queueCardForUpload(cardId)) {
                SyncWorker.enqueueOneShot(getApplication())
                _syncMessage.value = "Карточка в очереди. Статус отправки — в журнале."
            } else {
                _syncMessage.value = "Нельзя отправить карточку без видов."
            }
        }
    }

    fun uploadSpecificCard(localId: String) {
        viewModelScope.launch {
            pointWrites.toList().forEach { it.join() }
            if (repo.queueCardForUpload(localId)) {
                SyncWorker.enqueueOneShot(getApplication())
                _syncMessage.value = "Карточка в очереди."
            } else {
                _syncMessage.value = "Нельзя отправить карточку без видов."
            }
        }
    }

    fun resolveConflict(card: ru.rubirds.app.data.local.CardEntity, useServer: Boolean) {
        viewModelScope.launch {
            val res = repo.resolveConflict(card, useServer)
            if (res.isFailure) {
                _syncMessage.value = res.exceptionOrNull()?.message ?: "Версии встреч различаются. Сравните их перед отправкой"
            } else if (!useServer) {
                SyncWorker.enqueueOneShot(getApplication())
                _syncMessage.value = "Карточка в очереди отправки"
            } else {
                _syncMessage.value = "Сохранена версия с сайта"
            }
        }
    }

    fun markCardDelete(localId: String) {
        viewModelScope.launch {
            when (val res = repo.markCardForDeletion(localId)) {
                is ru.rubirds.app.data.repository.PolicyResult.Denied -> {
                    _syncMessage.value = res.reason
                }
                ru.rubirds.app.data.repository.PolicyResult.Allowed -> {
                    SyncWorker.enqueueOneShot(getApplication())
                    if (_activeCardId.value == localId) {
                        _activeCardId.value = repo.latestDraft()?.localId
                    }
                    _syncMessage.value = "Карточка помечена на удаление."
                }
            }
        }
    }

    // R08: targeted read-only reconciliation for a single card (no blind POST replay)
    fun reconcileCard(localId: String) {
        viewModelScope.launch {
            val res = repo.reconcileSingleCard(localId)
            res.onSuccess { msg -> _syncMessage.value = msg }
                .onFailure { err ->
                    ru.rubirds.app.data.remote.NetworkErrorMapper.logDiagnostic("RuBirdsSync", "reconcileCard", err)
                    _syncMessage.value = ru.rubirds.app.data.remote.NetworkErrorMapper.toUserMessage(err, "Не удалось выполнить сверку.")
                }
        }
    }

    fun toggleTrackRecording() {
        val cardId = _activeCardId.value ?: return
        val cur = liveTrack.value
        if (cur.isRecording && cur.activeCardId == cardId) {
            TrackRecordingService.stop(getApplication())
        } else {
            val activeC = activeCard.value?.card
            if (activeC != null && !ru.rubirds.app.data.repository.isCardForToday(activeC.dateIso)) {
                _syncMessage.value = "Начался новый день. Создайте новую карточку."
                return
            }
            TrackRecordingService.start(getApplication(), cardId)
        }
    }

    private var voiceSession = 0
    private var undoVoice: Pair<ObservationEntity, Int>? = null
    private var pendingVoice: Pair<String, Int>? = null
    private var autoReplacePending: Boolean = false
    private val dictionary by lazy {
        getApplication<Application>().getSharedPreferences("voice_aliases_v1", Context.MODE_PRIVATE)
    }
    val voiceNotice = MutableStateFlow("")
    val voicePending = MutableStateFlow(false)
    val speechEngine = AndroidSpeechEngine(getApplication())
    private val offlineMic = ru.rubirds.app.voice.OfflineMicrophone()
    private val tinyAsr = ru.rubirds.app.voice.TinyAsrSpeechRecognitionEngine(getApplication())
    private val offlineVosk = ru.rubirds.app.voice.VoskSpeechRecognitionEngine(getApplication())
    private var smartVoiceJob: kotlinx.coroutines.Job? = null
    private var spoken: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    val smartVoiceActive = MutableStateFlow(false)
    val canCorrectVoice = MutableStateFlow(false)
    private val smartVoiceError = MutableStateFlow("")
    val speechState: StateFlow<SpeechEngineState> =
        combine(offlineMic.state, smartVoiceActive, smartVoiceError) { mic, active, error ->
            when {
                error.isNotBlank() -> SpeechEngineState.Error(error)
                !active -> SpeechEngineState.Idle
                mic is SpeechEngineState.Idle -> SpeechEngineState.Processing
                else -> mic
            }
        }.stateIn(viewModelScope, SharingStarted.Eagerly, SpeechEngineState.Idle)

    val voiceDraftStore = VoiceDraftStore()

    val voiceOpJournal = VoiceOperationJournal(maxEntries = 100)

    /** Active-card view of pending voice drafts (filtering never destroys other cards' drafts). */
    val voiceDraftItems: StateFlow<List<VoiceParsedItem>> =
        combine(voiceDraftStore.draftsByCard, _activeCardId) { byCard, activeId ->
            if (activeId.isNullOrBlank()) emptyList() else byCard[activeId].orEmpty()
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /** Active-card view of unrecognized voice fragments (bound per card). */
    val voiceUnrecognized: StateFlow<List<String>> =
        combine(voiceDraftStore.unrecognizedByCard, _activeCardId) { byCard, activeId ->
            if (activeId.isNullOrBlank()) emptyList() else byCard[activeId].orEmpty()
        }.stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    val voiceLastTranscript = MutableStateFlow("")
    val voiceDiagnostics = MutableStateFlow<List<VoiceDiagnosticEntry>>(emptyList())
    private val voiceItemSeq = java.util.concurrent.atomic.AtomicLong(1L)
    private var smartVoiceSessionId = 0
    private var cachedVoiceCatalogKey: Long = 0L
    private var cachedVoiceIndex: VoiceDictionaryIndex? = null
    private var cachedVoiceParser: VoiceObservationParser? = null

    private val voiceTtsManager: AndroidVoiceTtsManager by lazy {
        AndroidVoiceTtsManager(
            context = getApplication(),
            scope = viewModelScope,
            onPauseRecognition = {
                speechEngine.stop()
                voiceEngine.stopListening()
            },
            onResumeRecognition = resume@{ token ->
                if (token == smartVoiceSessionId && smartVoiceActive.value) {
                    spoken?.complete(Unit)
                    return@resume
                }
                val id = _activeCardId.value
                if (token == voiceSession && id != null && voiceEngine.state.value !is VoiceEngineState.Listening) {
                    if (voiceExecutor.dialogState.value != VoiceDialogState.PAUSED &&
                        voiceExecutor.dialogState.value != VoiceDialogState.STOPPED
                    ) {
                        startVoiceFlow(constrained)
                    }
                }
            },
        )
    }

    private val voiceBackend = object : VoiceObservationBackend {
        override suspend fun getCardObservations(cardLocalId: String): List<VoiceCardObs> =
            repo.voiceObservations(cardLocalId).map {
                VoiceCardObs(it.localObsId, it.taxonCode, it.ruName, it.count, it.sortOrder, it.latName)
            }

        override suspend fun replaceSpeciesConfirmed(
            cardLocalId: String, obs: VoiceCardObs, taxon: TaxonEntity,
        ): VoiceSaveResult {
            val row = repo.replaceVoiceSpecies(cardLocalId, obs.localObsId, obs.taxonCode, obs.count, taxon)
                ?: return VoiceSaveResult.Failure("Не удалось заменить вид")
            return VoiceSaveResult.Success(row.localObsId, row.taxonCode, row.ruName, row.count, row.count,
                VoiceOperationType.REPLACE_SPECIES)
        }

        override suspend fun addOrIncrementConfirmed(
            cardLocalId: String,
            taxon: TaxonEntity,
            delta: Int,
        ): VoiceSaveResult = addOrIncrementSpeciesConfirmed(cardLocalId, taxon, delta)

        override suspend fun replaceCountConfirmed(
            cardLocalId: String,
            obs: VoiceCardObs,
            newCount: Int,
        ): VoiceSaveResult {
            val res = repo.replaceObservationCountConfirmed(cardLocalId, obs.localObsId, newCount)
                ?: return VoiceSaveResult.Failure("Не удалось обновить количество")
            return VoiceSaveResult.Success(
                localObsId = res.first.localObsId,
                taxonCode = res.first.taxonCode,
                taxonRu = res.first.ruName,
                previousCount = res.second,
                newCount = res.first.count,
                type = VoiceOperationType.REPLACE,
            )
        }

        override suspend fun undoRecordConfirmed(record: VoiceOperationRecord): Boolean =
            repo.undoVoiceRecord(
                cardId = record.cardLocalId,
                localObsId = record.localObsId,
                taxonCode = record.taxonCode,
                previousCount = record.previousCount,
                expectedNewCount = record.newCount,
                previousTaxonCode = record.previousTaxonCode,
                previousTaxonRu = record.previousTaxonRu,
                previousTaxonLat = record.previousTaxonLat,
            )

        override fun requestFreshPointFix(cardLocalId: String) {
            viewModelScope.launch {
                val ll = pointLocation(warn = false) ?: return@launch
                resolveRegion(cardLocalId, ll, checkCrossing = true)
            }
        }
    }

    val voiceExecutor: VoiceCommandExecutor by lazy {
        VoiceCommandExecutor(
            backend = voiceBackend,
            draftStore = voiceDraftStore,
            journal = voiceOpJournal,
            ttsSpeaker = voiceTtsManager,
            onPauseEngine = {
                speechEngine.stop()
                voiceEngine.stopListening()
            },
            onResumeEngine = {
                if (!smartVoiceActive.value) startVoiceFlow(constrained)
            },
            onStopEngine = {
                stopVoiceFlow()
            },
            automatic = true,
            onOutcome = { engine, hyps, report, outcome ->
                recordVoiceDiagnostic(engine, hyps, report, outcome)
            },
        )
    }

    val voiceDialogState: StateFlow<VoiceDialogState> get() = voiceExecutor.dialogState

    private fun computeCatalogContentKey(
        catalog: List<TaxonEntity>,
        aliases: Map<String, List<String>>,
        errors: Map<String, String>,
    ): Long {
        // Generator version + phonetic version + full catalog/alias/error content hash
        var hash = 1125899906842597L xor 0x2026122702L
        for (sp in catalog) {
            hash = 31L * hash + sp.code.hashCode()
            hash = 31L * hash + sp.ru.hashCode()
            hash = 31L * hash + sp.ruNorm.hashCode()
        }
        for ((k, v) in aliases) {
            hash = 31L * hash + k.hashCode()
            hash = 31L * hash + v.hashCode()
        }
        for ((k, v) in errors) {
            hash = 31L * hash + k.hashCode()
            hash = 31L * hash + v.hashCode()
        }
        return hash xor (catalog.size.toLong() shl 32)
    }

    private fun ensureVoiceParser(catalog: List<TaxonEntity>): Pair<VoiceDictionaryIndex, VoiceObservationParser> {
        val app = getApplication<Application>()
        val aliases = VoiceResourceLoader.loadAliases(app)
        val errors = VoiceResourceLoader.loadRecognitionErrors(app)
        val key = computeCatalogContentKey(catalog, aliases, errors)
        val existingIdx = cachedVoiceIndex
        val existingParser = cachedVoiceParser
        if (existingIdx != null && existingParser != null && cachedVoiceCatalogKey == key) {
            return existingIdx to existingParser
        }
        val idx = VoiceDictionaryIndex(catalog, aliases, errors)
        val parser = VoiceObservationParser(idx)
        cachedVoiceCatalogKey = key
        cachedVoiceIndex = idx
        cachedVoiceParser = parser
        return idx to parser
    }

    private fun recordVoiceDiagnostic(
        engine: String,
        hypotheses: List<SpeechHypothesis>,
        report: ru.rubirds.app.voice.VoiceParseReport?,
        outcome: String,
    ) {
        if (!ru.rubirds.app.BuildConfig.DEBUG) return
        val entry = VoiceDiagnosticEntry(
            timestampMs = System.currentTimeMillis(),
            sessionId = smartVoiceSessionId,
            engine = engine,
            rawTranscript = hypotheses.firstOrNull()?.text.orEmpty(),
            hypotheses = hypotheses,
            chosenHypothesis = report?.chosenHypothesis.orEmpty(),
            itemsSummary = report?.items.orEmpty().map { item ->
                item.speciesFragment + " -> " + (item.matchedTaxon?.ru ?: "нет") +
                    " · " + item.count.displayLabel() + " · " + item.matchLevel +
                    " · " + item.candidates.joinToString { it.taxon.ru + "=" + "%.1f".format(it.score) }
            } + outcome,
            unrecognized = report?.unrecognizedFragments.orEmpty(),
            elapsedMs = report?.elapsedMs ?: 0L,
        )
        voiceDiagnostics.value = (listOf(entry) + voiceDiagnostics.value).take(100)
    }

    private fun currentVoiceParser(index: VoiceDictionaryIndex) = VoiceObservationParser(
        index, automatic = true, regionalFrequency = regionChecklistCodes.value.associate { it.taxonCode to it.frequency },
    )

    fun startSmartVoice(offline: Boolean) {
        val id = _activeCardId.value ?: return
        val card = activeCard.value?.card ?: return
        if (!ru.rubirds.app.data.repository.CardPolicy.isActiveFieldCard(card)) return
        val catalog = species.value
        if (catalog.isEmpty()) {
            voiceNotice.value = "Сначала загрузите справочник видов"
            return
        }
        val previous = smartVoiceJob
        stopVoiceFlow()
        val chosen = getApplication<Application>().getSharedPreferences("rubirds_voice_prefs", Context.MODE_PRIVATE)
            .getString("asr_engine", "vosk")
        val engine = if (chosen == "tinyasr") tinyAsr else offlineVosk
        smartVoiceActive.value = true
        val sessionId = ++smartVoiceSessionId
        fun valid(token: Int) = token == smartVoiceSessionId && smartVoiceActive.value && _activeCardId.value == id
        smartVoiceJob = viewModelScope.launch {
            try {
                previous?.join()
                val (index, _) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) { ensureVoiceParser(catalog) }
                var round = 0L
                while (valid(sessionId)) {
                    voiceExecutor.markListening()
                    val heard = offlineMic.listen(engine)
                    if (!valid(sessionId)) break
                    val final = heard.finalHypotheses
                    voiceLastTranscript.value = final.firstOrNull()?.text.orEmpty()
                    val completion = kotlinx.coroutines.CompletableDeferred<Unit>()
                    spoken = completion
                    val result = voiceExecutor.processUtterance(
                        cardLocalId = id,
                        engineName = engine.modelVersion,
                        hypotheses = final,
                        parser = currentVoiceParser(index),
                        catalog = catalog,
                        regionalCodes = regionChecklistCodes.value.map { it.taxonCode }.toSet(),
                        seasonalPriorityCodes = seasonalScores.value.filterValues { it >= 2.0 }.keys,
                        recentCodes = personalSpecies.value.sortedByDescending { it.lastDate }.take(40).map { it.taxonCode }.toSet(),
                        learned = dictionary.all.mapValues { it.value.toString() },
                        sessionToken = sessionId,
                        isSessionValid = ::valid,
                        handsFreeSpeak = true,
                        deliveryKey = "$sessionId:" + (++round),
                    )
                    if (!valid(sessionId)) break
                    voiceNotice.value = result.notice
                    canCorrectVoice.value = voiceOpJournal.latestRecordForCard(id) != null
                    if (result.state == VoiceDialogState.PAUSED || result.state == VoiceDialogState.STOPPED) break
                    if (result.state == VoiceDialogState.SPEAKING) completion.await()
                    spoken = null
                    kotlinx.coroutines.delay(120)
                }
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (e: Exception) {
                if (valid(sessionId)) smartVoiceError.value = e.localizedMessage ?: "Голосовой ввод недоступен."
                recordVoiceDiagnostic(engine.modelVersion, emptyList(), null, "Ошибка: " + e.javaClass.simpleName)
            } catch (e: LinkageError) {
                if (valid(sessionId)) smartVoiceError.value = "Не удалось запустить TinyASR на этом устройстве."
                recordVoiceDiagnostic(engine.modelVersion, emptyList(), null, "Нативная библиотека недоступна")
            } finally {
                if (sessionId == smartVoiceSessionId) {
                    smartVoiceActive.value = false
                    spoken = null
                }
            }
        }
    }

    fun finishSmartVoice() = stopVoiceFlow()
    fun cancelSmartVoice() = stopVoiceFlow()

    fun correctLastVoiceSpecies(taxon: TaxonEntity) {
        val cardId = _activeCardId.value ?: return
        val previous = voiceOpJournal.latestRecordForCard(cardId) ?: return
        stopVoiceFlow()
        viewModelScope.launch {
            val row = voiceBackend.getCardObservations(cardId).firstOrNull {
                it.localObsId == previous.localObsId && it.taxonCode == previous.taxonCode && it.count == previous.newCount
            } ?: return@launch
            val result = voiceBackend.replaceSpeciesConfirmed(cardId, row, taxon)
            if (result is VoiceSaveResult.Success) {
                val id = java.util.UUID.randomUUID().toString()
                voiceOpJournal.record(VoiceOperationRecord(id, id, cardId, smartVoiceSessionId, result.taxonCode,
                    result.taxonRu, row.count, result.newCount, VoiceOperationType.REPLACE_SPECIES, row.localObsId,
                    previousTaxonCode = row.taxonCode, previousTaxonRu = row.ruName, previousTaxonLat = row.latName))
                voiceNotice.value = result.taxonRu + " × " + result.newCount
            }
        }
    }

    fun dismissVoiceDraft() {
        stopVoiceFlow()
        val id = _activeCardId.value
        if (!id.isNullOrBlank()) {
            voiceDraftStore.clearCard(id)
        }
        voiceLastTranscript.value = ""
    }

    fun updateVoiceDraftCount(itemId: String, delta: Int) {
        val id = _activeCardId.value ?: return
        voiceDraftStore.updateCount(id, itemId, delta)
    }

    fun setVoiceDraftCount(itemId: String, value: Int) {
        val id = _activeCardId.value ?: return
        voiceDraftStore.setCount(id, itemId, value)
    }

    fun replaceVoiceDraftTaxon(itemId: String, taxon: TaxonEntity) {
        val id = _activeCardId.value ?: return
        val existingCounts = activeCard.value
            ?.takeIf { it.card.localId == id }
            ?.observations
            ?.groupBy { it.taxonCode }
            ?.mapValues { (_, list) -> list.sumOf { it.count } }
            .orEmpty()
        val item = voiceDraftStore.findItem(id, itemId)
        if (item != null) {
            val phrase = item.speciesFragment.trim().lowercase()
            val idx = cachedVoiceIndex
            val isAmbiguousWord = idx != null && !phrase.contains(' ') && idx.isAmbiguousSingleWord(phrase)
            if (phrase.length in 3..100 && !isAmbiguousWord && species.value.none { it.ruNorm == phrase }) {
                dictionary.edit().putString(phrase, taxon.code).apply()
            }
        }
        voiceDraftStore.replaceTaxon(id, itemId, taxon, existingCounts[taxon.code])
    }

    fun removeVoiceDraftItem(itemId: String) {
        val id = _activeCardId.value ?: return
        voiceDraftStore.removeItem(id, itemId)
    }

    fun setVoiceDraftDuplicateResolution(itemId: String, resolution: DuplicateResolution) {
        val id = _activeCardId.value ?: return
        voiceDraftStore.setDuplicateResolution(id, itemId, resolution)
    }

    fun commitVoiceDraft() {
        val activeId = _activeCardId.value ?: return
        val claimed = voiceDraftStore.claimReadyForSave(activeId)
        if (claimed.isEmpty()) return
        val batchId = "commit_${System.currentTimeMillis()}"
        viewModelScope.launch {
            var savedCount = 0
            var failedCount = 0
            for (item in claimed) {
                val taxon = item.matchedTaxon
                val count = item.count.value
                if (taxon == null || count == null) {
                    voiceDraftStore.restoreAfterFailure(activeId, item.id, "Неполные данные наблюдения")
                    failedCount++
                    continue
                }
                // Re-verify card ID at write time so items are never saved to the wrong card
                val targetCardId = item.cardLocalId.ifBlank { activeId }
                if (targetCardId != _activeCardId.value) {
                    voiceDraftStore.restoreAfterFailure(targetCardId, item.id, "Активная карточка изменилась")
                    failedCount++
                    continue
                }
                val existingObs = activeCard.value
                    ?.takeIf { it.card.localId == targetCardId }
                    ?.observations
                    ?.firstOrNull { it.taxonCode == taxon.code }

                val saveRes = if (existingObs != null && item.duplicateResolution == DuplicateResolution.REPLACE) {
                    val rep = repo.replaceObservationCountConfirmed(targetCardId, existingObs.localObsId, count)
                    if (rep != null) {
                        VoiceSaveResult.Success(
                            localObsId = rep.first.localObsId,
                            taxonCode = rep.first.taxonCode,
                            taxonRu = rep.first.ruName,
                            previousCount = rep.second,
                            newCount = rep.first.count,
                            type = VoiceOperationType.REPLACE,
                        )
                    } else {
                        VoiceSaveResult.Failure("Не удалось заменить количество")
                    }
                } else {
                    addOrIncrementSpeciesConfirmed(targetCardId, taxon, count)
                }

                when (saveRes) {
                    is VoiceSaveResult.Success -> {
                        voiceDraftStore.confirmSaved(targetCardId, item.id)
                        voiceOpJournal.record(
                            VoiceOperationRecord(
                                operationId = "op_${voiceItemSeq.getAndIncrement()}",
                                batchId = batchId,
                                cardLocalId = targetCardId,
                                sessionId = smartVoiceSessionId,
                                taxonCode = saveRes.taxonCode,
                                taxonRu = saveRes.taxonRu,
                                previousCount = saveRes.previousCount,
                                newCount = saveRes.newCount,
                                type = saveRes.type,
                                localObsId = saveRes.localObsId,
                            )
                        )
                        savedCount++
                    }
                    is VoiceSaveResult.Failure -> {
                        voiceDraftStore.restoreAfterFailure(targetCardId, item.id, saveRes.reason)
                        failedCount++
                    }
                }
            }
            voiceNotice.value = when {
                savedCount > 0 && failedCount == 0 -> "Сохранено наблюдений: $savedCount"
                savedCount > 0 -> "Сохранено: $savedCount, ошибок: $failedCount"
                else -> "Не удалось сохранить наблюдения. Повторите попытку."
            }
        }
    }
    private var constrained = true

    private fun clearPending() {
        pendingVoice = null
        autoReplacePending = false
        voicePending.value = false
        _voiceSuggestions.value = emptyList()
    }

    fun resetVoiceDictionary() {
        dictionary.edit().clear().apply()
        clearPending()
        voiceNotice.value = "Личные подсказки удалены"
        if (voiceState.value is VoiceEngineState.Listening) startVoiceFlow(constrained)
    }

    fun dismissVoiceChoice() {
        clearPending()
        voiceNotice.value = "Выбор отменён"
    }

    fun chooseVoiceTaxon(taxon: TaxonEntity) {
        val (phrase, count) = pendingVoice ?: return
        val replaceLast = autoReplacePending
        val id = _activeCardId.value ?: return
        val last = undoVoice?.takeIf { it.first.cardLocalId == id }
        clearPending()
        if (phrase.length in 3..100 && species.value.none { it.ruNorm == phrase }) {
            dictionary.edit().putString(phrase, taxon.code).apply()
        }
        viewModelScope.launch {
            if (replaceLast && last != null) {
                repo.voiceChange(id, last.first, 0)
                undoVoice = null
            }
            val saveRes = addOrIncrementSpeciesConfirmed(id, taxon, count)
            if (saveRes is VoiceSaveResult.Success) {
                voiceOpJournal.record(
                    VoiceOperationRecord(
                        operationId = "op_${voiceItemSeq.getAndIncrement()}",
                        batchId = "pick_${System.currentTimeMillis()}",
                        cardLocalId = id,
                        sessionId = voiceSession,
                        taxonCode = saveRes.taxonCode,
                        taxonRu = saveRes.taxonRu,
                        previousCount = saveRes.previousCount,
                        newCount = saveRes.newCount,
                        type = saveRes.type,
                        localObsId = saveRes.localObsId,
                    )
                )
                voiceNotice.value = "${saveRes.taxonRu} × ${saveRes.newCount}"
            } else if (saveRes is VoiceSaveResult.Failure) {
                voiceNotice.value = "Ошибка сохранения: ${saveRes.reason}"
            }
        }
    }

    fun startVoiceFlow(useDictionary: Boolean) {
        val id = _activeCardId.value ?: return
        val activeC = activeCard.value?.card
        if (activeC != null && !ru.rubirds.app.data.repository.isCardForToday(activeC.dateIso)) {
            _syncMessage.value = "Начался новый день. Создайте новую карточку."
            return
        }
        if (species.value.isEmpty()) {
            voiceNotice.value = "Сначала загрузите справочник видов"
            return
        }
        constrained = useDictionary
        val token = ++voiceSession
        voiceTtsManager.stop()
        voiceEngine.stopListening()
        clearPending()
        voiceExecutor.markListening()
        viewModelScope.launch {
            if (!voiceEngine.ensureModelLoaded() || token != voiceSession) return@launch
            val (idx, _) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                ensureVoiceParser(species.value)
            }
            val grammar = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                if (useDictionary) {
                    idx.buildVoskGrammar(
                        personalPhrases = dictionary.all.keys,
                        includeCommands = true,
                        includeNumbers = true,
                    )
                } else emptyList()
            }
            if (token != voiceSession || id != _activeCardId.value) return@launch
            voiceEngine.startListening(grammar) { phrase ->
                if (token == voiceSession && id == _activeCardId.value) handleVoicePhrase(phrase, id, token)
            }
        }
    }

    fun stopVoiceFlow() {
        smartVoiceSessionId++
        speechEngine.stop()
        smartVoiceActive.value = false
        smartVoiceError.value = ""
        smartVoiceJob?.cancel()
        spoken?.cancel()
        spoken = null
        voiceSession++
        voiceEngine.stopListening()
        voiceTtsManager.stop()
        voiceExecutor.markStopped()
        clearPending()
        voiceNotice.value = ""
    }

    private fun repeatLast(id: String) {
        val token = voiceSession
        viewModelScope.launch {
            val (_, parser) = ensureVoiceParser(species.value)
            val res = voiceExecutor.executeCommand(
                command = VoiceCommand.RepeatLast,
                cardLocalId = id,
                parser = parser,
                catalog = species.value,
                sessionToken = token,
                isSessionValid = { t -> t == voiceSession && _activeCardId.value == id },
                handsFreeSpeak = true,
            )
            voiceNotice.value = res.notice
        }
    }

    private var phraseJob: kotlinx.coroutines.Job? = null
    private fun handleVoicePhrase(raw: String, id: String, token: Int) {
        val previous = phraseJob
        phraseJob = viewModelScope.launch {
            previous?.join()
            if (voiceSession != token || _activeCardId.value != id) return@launch
            clearPending()
            val catalog = species.value
            val (_, parser) = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                ensureVoiceParser(catalog)
            }
            val priority = seasonalScores.value.filterValues { it >= 2.0 }.keys
            val regionalCodes = regionChecklistCodes.value.map { it.taxonCode }.toSet()
            val recentCodes = personalSpecies.value.sortedByDescending { it.lastDate }.take(40).map { it.taxonCode }.toSet()
            val learned = dictionary.all.mapValues { it.value.toString() }

            val result = voiceExecutor.processUtterance(
                cardLocalId = id,
                engineName = "VoskOffline",
                hypotheses = listOf(SpeechHypothesis(raw)),
                parser = parser,
                catalog = catalog,
                regionalCodes = regionalCodes,
                seasonalPriorityCodes = priority,
                recentCodes = recentCodes,
                learned = learned,
                sessionToken = token,
                isSessionValid = { t -> t == voiceSession && _activeCardId.value == id },
                handsFreeSpeak = true,
                deliveryKey = "vosk_${token}_${System.currentTimeMillis() / 300}_${raw.hashCode()}",
            )
            if (result.notice.isNotBlank()) {
                voiceNotice.value = result.notice
            }
        }
    }

    @Suppress("DEPRECATION")
    private fun triggerVoiceFeedback(isLifer: Boolean) {
        runCatching {
            val vib = getApplication<Application>().getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            if (vib != null && vib.hasVibrator()) {
                val ms = if (isLifer) 180L else 60L
                vib.vibrate(VibrationEffect.createOneShot(ms, VibrationEffect.DEFAULT_AMPLITUDE))
            }
        }
        runCatching {
            val tg = ToneGenerator(AudioManager.STREAM_NOTIFICATION, 75)
            tg.startTone(if (isLifer) ToneGenerator.TONE_PROP_ACK else ToneGenerator.TONE_PROP_BEEP, 130)
        }
    }

    private var nearbyJob: kotlinx.coroutines.Job? = null
    private var nearbySource: NearbyDataDto? = null

    private var nearbyGen = 0L
    private var mapGen = 0L
    private var nearbyObsGen = 0L

    fun refreshNearby(
        lat: Double? = null,
        lon: Double? = null,
        radiusKm: Int = _nearbyUi.value.radiusKm,
        days: Int = _nearbyUi.value.days,
        seasonMode: Boolean = _nearbyUi.value.seasonMode,
        regionOverride: String? = null,
        onlyMine: Boolean = _mapUi.value.onlyMine,
        setFixedCenter: Boolean? = null,
    ) {
        nearbyJob?.cancel()
        val gen = ++nearbyGen
        nearbyJob = viewModelScope.launch {
            val prev = _nearbyUi.value
            val nextMode = when {
                setFixedCenter == true -> SearchCenterMode.FIXED_POINT
                setFixedCenter == false -> SearchCenterMode.FOLLOW_GPS
                else -> prev.centerMode
            }
            val targetLatLon = when {
                lat != null && lon != null -> LatLon(lat, lon)
                nextMode == SearchCenterMode.FIXED_POINT && prev.customLat != null && prev.customLon != null ->
                    LatLon(prev.customLat, prev.customLon)
                nextMode == SearchCenterMode.FOLLOW_GPS && prev.gpsLat != null && prev.gpsLon != null ->
                    LatLon(prev.gpsLat, prev.gpsLon)
                else -> _currentGps.value ?: readLastKnownLocation() ?: pointLocation(warn = false) ?: run {
                    if (shouldAcceptResponse(gen, nearbyGen)) {
                        _nearbyUi.value = prev.copy(
                            loading = false,
                            stale = false,
                            centerMode = nextMode,
                            error = "Нет координат. Удерживайте точку на карте для поиска.",
                        )
                    }
                    return@launch
                }
            }
            prefsStore.update {
                it.copy(nearbyRadiusKm = radiusKm, nearbyDays = days, nearbySeasonMode = seasonMode)
            }
            // R07: when switching to onlyMine=true from all-users data, clear stale public data immediately
            val dropStalePublic = onlyMine && prev.appliedOnlyMine != true
            val keptData = if (dropStalePublic) null else prev.data
            _nearbyUi.value = prev.copy(
                loading = true,
                stale = keptData != null,
                error = "",
                radiusKm = radiusKm,
                days = days,
                seasonMode = seasonMode,
                centerMode = nextMode,
                customLat = if (nextMode == SearchCenterMode.FIXED_POINT) targetLatLon.lat else prev.customLat,
                customLon = if (nextMode == SearchCenterMode.FIXED_POINT) targetLatLon.lon else prev.customLon,
                gpsLat = if (nextMode == SearchCenterMode.FOLLOW_GPS) targetLatLon.lat else prev.gpsLat,
                gpsLon = if (nextMode == SearchCenterMode.FOLLOW_GPS) targetLatLon.lon else prev.gpsLon,
                data = keptData,
            )
            val regName = regionOverride?.ifBlank { null } ?: prefs.value.defaultRegionName.ifBlank { null }
            val res = repo.fetchNearby(targetLatLon.lat, targetLatLon.lon, radiusKm, days, seasonMode, regName, onlyMine)
            if (!shouldAcceptResponse(gen, nearbyGen)) return@launch
            res.onSuccess { dto ->
                nearbySource = dto
                _nearbyUi.value = _nearbyUi.value.copy(
                    loading = false,
                    stale = false,
                    error = "",
                    appliedOnlyMine = onlyMine,
                    appliedFilters = NearbyFilters(
                        days = days,
                        seasonMode = seasonMode,
                        radiusKm = radiusKm,
                        regionName = regName.orEmpty(),
                        onlyMine = onlyMine,
                        centerMode = nextMode,
                    ),
                    data = applyTargetFilterAndSort(dto),
                )
                // R12: if GPS moved significantly (>= 250m) while request was in flight, schedule one follow-up
                val liveGps = _currentGps.value
                if (nextMode == SearchCenterMode.FOLLOW_GPS && liveGps != null &&
                    shouldRefreshForGpsMove(targetLatLon, liveGps)
                ) {
                    refreshNearby(
                        lat = liveGps.lat,
                        lon = liveGps.lon,
                        radiusKm = radiusKm,
                        days = days,
                        seasonMode = seasonMode,
                        regionOverride = regionOverride,
                        onlyMine = onlyMine,
                        setFixedCenter = false,
                    )
                }
            }.onFailure { err ->
                ru.rubirds.app.data.remote.NetworkErrorMapper.logDiagnostic("RuBirdsSync", "refreshNearby", err)
                // D4/R07: keep previous compatible snapshot with error message so user never sees false "0 видов"
                _nearbyUi.value = _nearbyUi.value.copy(
                    loading = false,
                    stale = false,
                    error = ru.rubirds.app.data.remote.NetworkErrorMapper.toUserMessage(err),
                )
            }
        }
    }

    private fun applyTargetFilterAndSort(dto: NearbyDataDto): NearbyDataDto =
        dto.copy(species = dto.species.sortedWith(compareBy<NearbySpeciesDto> {
            when {
                it.isLifer -> 0
                it.isRegionTarget -> 1
                it.isYearTarget -> 2
                else -> 3
            }
        }.thenBy { it.isHidden }.thenBy { it.minDistKm ?: Double.MAX_VALUE }).distinctBy { speciesKey(it.taxonCode) })

    private var mapFilter: List<Any?>? = null
    private var mapRequest: kotlinx.coroutines.Job? = null
    fun loadMapViewport(
        from: String?,
        south: Double,
        north: Double,
        west: Double,
        east: Double,
        onlyMine: Boolean = _mapUi.value.onlyMine,
        taxonCode: String = _mapUi.value.filterTaxonCode,
        goal: String? = null,
        season: Boolean = false,
        regionOverride: String? = null,
    ) {
        mapRequest?.cancel()
        val gen = ++mapGen
        val region = regionOverride?.ifBlank { null } ?: prefs.value.defaultRegionName.ifBlank { null }
        val cLat = _nearbyUi.value.effectiveCenterLat
        val cLon = _nearbyUi.value.effectiveCenterLon
        val cRad = if (cLat != null && cLon != null) _nearbyUi.value.radiusKm else null
        val filter = listOf(taxonCode, onlyMine, from, goal, season, region, cLat, cLon, cRad)
        val previous = _mapUi.value.data.takeIf { mapFilter == filter }
        mapFilter = filter
        mapRequest = viewModelScope.launch {
            _mapUi.value = _mapUi.value.copy(
                loading = true,
                error = "",
                onlyMine = onlyMine,
                data = previous ?: _mapUi.value.data,
                filterTaxonCode = taxonCode,
            )
            val res = repo.fetchMap(
                goal, region, season, south, north, west, east, taxonCode, onlyMine, false, from,
                centerLat = cLat, centerLon = cLon, radiusKm = cRad,
            )
            if (!shouldAcceptResponse(gen, mapGen)) return@launch
            res.onSuccess { dto ->
                _mapUi.value = _mapUi.value.copy(loading = false, error = "", data = dto)
            }.onFailure { err ->
                ru.rubirds.app.data.remote.NetworkErrorMapper.logDiagnostic("RuBirdsSync", "loadMapViewport", err)
                _mapUi.value = _mapUi.value.copy(
                    loading = false,
                    error = ru.rubirds.app.data.remote.NetworkErrorMapper.toUserMessage(err),
                )
            }
        }
    }

    fun toggleMapOnlyMine(onlyMine: Boolean) {
        if (_mapUi.value.onlyMine == onlyMine) return
        // R07: immediately clear public map/species snapshots when switching to onlyMine=true
        _mapUi.value = _mapUi.value.copy(
            onlyMine = onlyMine,
            data = if (onlyMine) null else _mapUi.value.data,
        )
        if (onlyMine) {
            _nearbyUi.value = _nearbyUi.value.copy(data = null, appliedOnlyMine = null)
        }
        val q = lastNearbyObsQuery
        val cur = _nearbyObsUi.value
        if (q != null && cur.title.isNotBlank()) {
            loadNearbyObservations(
                title = cur.title,
                subtitle = cur.subtitle,
                speciesChips = cur.speciesChips,
                lat = q.lat,
                lon = q.lon,
                radiusKm = q.radiusKm,
                days = q.days,
                seasonMode = q.seasonMode,
                onlyMine = onlyMine,
                taxonCode = q.taxonCode,
                goal = if (onlyMine) null else q.goal,
                regionName = q.regionName,
                south = q.south,
                north = q.north,
                west = q.west,
                east = q.east,
                sort = cur.sort,
            )
        }
    }

    private var nearbyObsJob: kotlinx.coroutines.Job? = null
    private data class NearbyObsQuery(
        val lat: Double,
        val lon: Double,
        val radiusKm: Int,
        val days: Int,
        val seasonMode: Boolean,
        val onlyMine: Boolean,
        val taxonCode: String?,
        val goal: String?,
        val regionName: String?,
        val south: Double?,
        val north: Double?,
        val west: Double?,
        val east: Double?,
    )
    private var lastNearbyObsQuery: NearbyObsQuery? = null

    fun loadNearbyObservations(
        title: String,
        subtitle: String,
        speciesChips: List<String> = emptyList(),
        lat: Double,
        lon: Double,
        radiusKm: Int,
        days: Int,
        seasonMode: Boolean,
        onlyMine: Boolean,
        taxonCode: String? = null,
        goal: String? = null,
        regionName: String? = null,
        south: Double? = null,
        north: Double? = null,
        west: Double? = null,
        east: Double? = null,
        sort: String = "date",
    ) {
        val q = NearbyObsQuery(lat, lon, radiusKm, days, seasonMode, onlyMine, taxonCode, goal, regionName, south, north, west, east)
        lastNearbyObsQuery = q
        val ctxKey = "${q.hashCode()}:$sort"
        nearbyObsJob?.cancel()
        val gen = ++nearbyObsGen
        nearbyObsJob = viewModelScope.launch {
            _nearbyObsUi.value = NearbyObservationsUiState(
                loading = true,
                title = title,
                subtitle = subtitle,
                speciesChips = speciesChips,
                sort = sort,
                contextKey = ctxKey,
            )
            val res = repo.fetchNearbyObservations(
                lat = lat, lon = lon, radiusKm = radiusKm, days = days, seasonMode = seasonMode,
                onlyMine = onlyMine, taxonCode = taxonCode, goal = goal, regionName = regionName,
                south = south, north = north, west = west, east = east,
                sort = sort, limit = 30, offset = 0,
            )
            if (!shouldAcceptResponse(gen, nearbyObsGen)) return@launch
            res.onSuccess { page ->
                _nearbyObsUi.value = _nearbyObsUi.value.copy(
                    loading = false,
                    error = "",
                    total = page.total,
                    hasMore = page.hasMore,
                    items = page.items,
                )
            }.onFailure { err ->
                ru.rubirds.app.data.remote.NetworkErrorMapper.logDiagnostic("RuBirdsSync", "loadNearbyObservations", err)
                _nearbyObsUi.value = _nearbyObsUi.value.copy(
                    loading = false,
                    error = ru.rubirds.app.data.remote.NetworkErrorMapper.toUserMessage(err),
                )
            }
        }
    }

    fun loadMoreNearbyObservations() {
        val cur = _nearbyObsUi.value
        val q = lastNearbyObsQuery ?: return
        if (cur.loading || cur.loadingMore || !cur.hasMore) return
        val offset = cur.items.size
        nearbyObsJob?.cancel()
        val gen = ++nearbyObsGen
        nearbyObsJob = viewModelScope.launch {
            _nearbyObsUi.value = cur.copy(loadingMore = true, error = "")
            val res = repo.fetchNearbyObservations(
                lat = q.lat, lon = q.lon, radiusKm = q.radiusKm, days = q.days, seasonMode = q.seasonMode,
                onlyMine = q.onlyMine, taxonCode = q.taxonCode, goal = q.goal, regionName = q.regionName,
                south = q.south, north = q.north, west = q.west, east = q.east,
                sort = cur.sort, limit = 30, offset = offset,
            )
            if (!shouldAcceptResponse(gen, nearbyObsGen)) return@launch
            res.onSuccess { page ->
                val merged = (cur.items + page.items).distinctBy { it.id }
                _nearbyObsUi.value = _nearbyObsUi.value.copy(
                    loadingMore = false,
                    total = page.total,
                    hasMore = page.hasMore,
                    items = merged,
                )
            }.onFailure { err ->
                ru.rubirds.app.data.remote.NetworkErrorMapper.logDiagnostic("RuBirdsSync", "loadMoreNearbyObservations", err)
                _nearbyObsUi.value = _nearbyObsUi.value.copy(
                    loadingMore = false,
                    error = ru.rubirds.app.data.remote.NetworkErrorMapper.toUserMessage(err),
                )
            }
        }
    }

    fun setNearbyObservationsSort(sort: String) {
        val cur = _nearbyObsUi.value
        val q = lastNearbyObsQuery ?: return
        if (cur.sort == sort) return
        loadNearbyObservations(
            title = cur.title,
            subtitle = cur.subtitle,
            speciesChips = cur.speciesChips,
            lat = q.lat, lon = q.lon, radiusKm = q.radiusKm, days = q.days, seasonMode = q.seasonMode,
            onlyMine = q.onlyMine, taxonCode = q.taxonCode, goal = q.goal, regionName = q.regionName,
            south = q.south, north = q.north, west = q.west, east = q.east,
            sort = sort,
        )
    }

    fun clearNearbyObservations() {
        nearbyObsJob?.cancel()
        lastNearbyObsQuery = null
        _nearbyObsUi.value = NearbyObservationsUiState()
    }

    fun openSpeciesDetail(taxon: TaxonEntity) {
        _selectedSpeciesDetail.value = taxon to null
        viewModelScope.launch {
            val res = repo.fetchSpeciesInfo(taxon.code)
            res.onSuccess { info ->
                _selectedSpeciesDetail.value = taxon to info
            }
        }
    }

    fun closeSpeciesDetail() {
        _selectedSpeciesDetail.value = null
    }

    fun setThemeMode(mode: AppThemeMode) {
        prefsStore.update { it.copy(themeMode = mode) }
    }

    fun updateTargetPreferences(
        showLifers: Boolean = prefs.value.showLifers,
        showYearTargets: Boolean = prefs.value.showYearTargets,
        showRegionTargets: Boolean = prefs.value.showRegionTargets,
        priority: TargetPriority = prefs.value.targetPriority,
        hideGpsByDefault: Boolean = prefs.value.hideGpsByDefault,
        voiceBeepFeedback: Boolean = prefs.value.voiceBeepFeedback,
    ) {
        prefsStore.update {
            it.copy(
                showLifers = showLifers,
                showYearTargets = showYearTargets,
                showRegionTargets = showRegionTargets,
                targetPriority = priority,
                hideGpsByDefault = hideGpsByDefault,
                voiceBeepFeedback = voiceBeepFeedback,
            )
        }
        nearbySource?.let { old ->
            _nearbyUi.value = _nearbyUi.value.copy(data = applyTargetFilterAndSort(old))
        }
    }

    fun startOfflineRegionDownload(regionId: String) {
        mapDownloader.startDownload(regionId)
    }

    fun cancelOfflineRegionDownload(regionId: String) {
        mapDownloader.cancelDownload(regionId)
    }

    fun removeOfflineRegion(regionId: String) {
        viewModelScope.launch { mapDownloader.removeRegion(regionId) }
    }

    override fun onCleared() {
        cancelSmartVoice()
        stopVoiceFlow()
        midnightJob?.cancel()
        if (timeReceiverRegistered) {
            runCatching { getApplication<Application>().unregisterReceiver(timeChangeReceiver) }
            timeReceiverRegistered = false
        }
        val listening = smartVoiceJob
        if (listening != null && !listening.isCompleted) {
            listening.invokeOnCompletion { tinyAsr.close(); offlineVosk.close() }
        } else {
            tinyAsr.close()
            offlineVosk.close()
        }
        voiceEngine.release()
        speechEngine.release()
        voiceTtsManager.shutdown()
        super.onCleared()
    }
}

internal fun speciesKey(code: String): String = code.filterNot { it.isWhitespace() }.trimStart('0')

/**
 * Collects normalized keys of species marked as introduced in [regionCode]
 * or any of its parent regions (including the root country, e.g. Russia).
 */
internal fun introducedKeysForRegionChain(
    regionCode: String?,
    regions: List<RegionEntity>,
    introducedMap: Map<String, Set<String>>,
): Set<String> {
    if (regionCode.isNullOrBlank() || introducedMap.isEmpty()) return emptySet()
    val out = mutableSetOf<String>()
    val byCode = regions.associateBy { it.code }
    val visited = mutableSetOf<String>()
    var cur: String? = regionCode
    while (!cur.isNullOrBlank() && visited.add(cur)) {
        out += introducedMap[speciesKey(cur)].orEmpty()
        cur = byCode[cur]?.parentCode
    }
    return out
}

data class SeenHistory(
    val life: Set<String> = emptySet(),
    val year: Set<String> = emptySet(),
    val complete: Boolean = false,
    val excluded: Set<String> = emptySet()
) {
    fun isLifer(code: String) = complete && speciesKey(code).isNotEmpty() && speciesKey(code) !in excluded && speciesKey(code) !in life
}

internal fun seenHistory(stats: StatsDataDto?, personal: List<PersonalSpeciesEntity>,
                         local: List<Pair<String, Boolean>>, catalog: List<String>, excluded: Set<String> = emptySet()): SeenHistory {
    val server = (stats?.lifeSpeciesCodes.orEmpty() + stats?.speciesTimeline.orEmpty().map { it.taxonCode })
        .map(::speciesKey).filter { it.isNotEmpty() }.toSet()
    val year = stats?.yearSpeciesCodes.orEmpty().map(::speciesKey).toMutableSet()
    val life = server.toMutableSet()
    personal.forEach {
        if (it.inLifeList) life.add(speciesKey(it.taxonCode))
        if (it.inCurrentYear) year.add(speciesKey(it.taxonCode))
    }
    local.forEach { (code, current) ->
        life.add(speciesKey(code))
        if (current) year.add(speciesKey(code))
    }
    year.remove("")
    life.remove("")
    year.removeAll(excluded)
    life.removeAll(excluded)
    life.addAll(year)
    val known = catalog.map(::speciesKey).toSet()
    return SeenHistory(life, year, stats?.found == true && server.size >= stats.lifeCount &&
        known.isNotEmpty() && known.containsAll(life), excluded)
}
