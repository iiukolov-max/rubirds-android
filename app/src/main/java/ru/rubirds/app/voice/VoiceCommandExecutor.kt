package ru.rubirds.app.voice

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import ru.rubirds.app.data.local.TaxonEntity
import java.util.concurrent.atomic.AtomicLong

/** Minimal observation snapshot exposed to [VoiceCommandExecutor]. */
data class VoiceCardObs(
    val localObsId: String,
    val taxonCode: String,
    val ruName: String,
    val count: Int,
    val sortOrder: Int,
    val latName: String = "",
)

/**
 * Storage adapter implemented by both MainViewModel (wrapping RuBirdsRepository)
 * and JVM integration tests (wrapping an in-memory fake store).
 */
interface VoiceObservationBackend {
    suspend fun getCardObservations(cardLocalId: String): List<VoiceCardObs>
    suspend fun addOrIncrementConfirmed(cardLocalId: String, taxon: TaxonEntity, delta: Int): VoiceSaveResult
    suspend fun replaceCountConfirmed(cardLocalId: String, obs: VoiceCardObs, newCount: Int): VoiceSaveResult
    suspend fun replaceSpeciesConfirmed(cardLocalId: String, obs: VoiceCardObs, taxon: TaxonEntity): VoiceSaveResult =
        VoiceSaveResult.Failure("Исправление вида недоступно")
    suspend fun undoRecordConfirmed(record: VoiceOperationRecord): Boolean
    fun requestFreshPointFix(cardLocalId: String) {}
}

/** Active voice clarification context preserved across utterances. */
data class VoiceClarificationContext(
    val cardLocalId: String,
    val pendingItemId: String,
    val kind: Kind,
    val originalCount: VoiceCount,
    val speciesHint: String,
    val candidates: List<VoiceCandidate>,
) {
    enum class Kind { SPECIES, COUNT }
}

/** Result returned by [VoiceCommandExecutor.processUtterance] for UI notice & diagnostics. */
data class VoiceExecutionResult(
    val notice: String,
    val spokenText: String? = null,
    val state: VoiceDialogState,
    val autoAdded: List<String> = emptyList(),
    val pendingCount: Int = 0,
    val commandHandled: VoiceCommand? = null,
    val skippedReason: String? = null,
)

/**
 * Unified pure-Kotlin voice orchestrator shared by Android SpeechRecognizer and Vosk.
 *
 * Responsibilities:
 * - State machine (`LISTENING`, `PROCESSING`, `SAVING`, `SPEAKING`, `CLARIFYING_SPECIES`, `CLARIFYING_COUNT`, `PAUSED`, `STOPPED`, `ERROR`)
 * - Exhaustive `when` execution of ALL [VoiceCommand] variants
 * - Strictly routes recognized commands BEFORE [VoiceObservationParser]
 * - Confirmed async saves before journal/draft removal/TTS
 * - Grouped `batchId` undo via [VoiceOperationJournal]
 * - Per-card drafts via [VoiceDraftStore]
 * - Duplicate callback & stale session protection
 * - Voice clarification flow preserving pending item ID and count
 * - Automatic TTS confirmation in Hands-Free via [VoiceTtsSpeaker]
 */
class VoiceCommandExecutor(
    private val backend: VoiceObservationBackend,
    private val draftStore: VoiceDraftStore,
    private val journal: VoiceOperationJournal,
    private val ttsSpeaker: VoiceTtsSpeaker? = null,
    private val onStateChanged: ((VoiceDialogState) -> Unit)? = null,
    private val onPauseEngine: (() -> Unit)? = null,
    private val onResumeEngine: (() -> Unit)? = null,
    private val onStopEngine: (() -> Unit)? = null,
    private val automatic: Boolean = false,
    private val onOutcome: ((engine: String, hypotheses: List<SpeechHypothesis>, report: VoiceParseReport?, outcome: String) -> Unit)? = null,
    private val onDiagnostic: ((engine: String, hypotheses: List<SpeechHypothesis>, report: VoiceParseReport) -> Unit)? = null,
) {
    private val _dialogState = MutableStateFlow(VoiceDialogState.STOPPED)
    val dialogState: StateFlow<VoiceDialogState> = _dialogState.asStateFlow()

    private val _clarification = MutableStateFlow<VoiceClarificationContext?>(null)
    val clarification: StateFlow<VoiceClarificationContext?> = _clarification.asStateFlow()

    private val opSeq = AtomicLong(1L)
    private val itemSeq = AtomicLong(1L)
    private var lastProcessedKey: String? = null
    private var speechDone: CompletableDeferred<Unit>? = null

    private fun setState(state: VoiceDialogState) {
        _dialogState.value = state
        onStateChanged?.invoke(state)
    }

    fun markListening() {
        setState(VoiceDialogState.LISTENING)
    }

    fun markStopped() {
        _clarification.value = null
        lastProcessedKey = null
        speechDone?.complete(Unit)
        speechDone = null
        ttsSpeaker?.stop()
        setState(VoiceDialogState.STOPPED)
    }

    private fun speakIfEnabled(
        text: String,
        handsFreeSpeak: Boolean,
        sessionToken: Int,
        isSessionValid: (Int) -> Boolean,
    ) {
        if (!handsFreeSpeak || text.isBlank() || ttsSpeaker == null) return
        if (!isSessionValid(sessionToken)) return
        setState(VoiceDialogState.SPEAKING)
        val done = CompletableDeferred<Unit>()
        speechDone = done
        VoiceDiag.log("TTS", "speakIfEnabled text='$text' session=$sessionToken")
        try {
            ttsSpeaker.speak(
                text = text,
                sessionToken = sessionToken,
                isSessionValid = isSessionValid,
                onFinished = {
                    if (speechDone === done && isSessionValid(sessionToken) && _dialogState.value == VoiceDialogState.SPEAKING) {
                        val nextState = when (_clarification.value?.kind) {
                            VoiceClarificationContext.Kind.SPECIES -> VoiceDialogState.CLARIFYING_SPECIES
                            VoiceClarificationContext.Kind.COUNT -> VoiceDialogState.CLARIFYING_COUNT
                            null -> VoiceDialogState.LISTENING
                        }
                        setState(nextState)
                    }
                    VoiceDiag.log("TTS", "onFinished text='$text' state=${_dialogState.value}")
                    done.complete(Unit)
                },
            )
        } catch (err: Throwable) {
            VoiceDiag.log("ERROR", "TTS speakIfEnabled failed: ${err.javaClass.simpleName}: ${err.message}")
            if (_dialogState.value == VoiceDialogState.SPEAKING) setState(VoiceDialogState.LISTENING)
            done.complete(Unit)
        }
    }

    /**
     * Waits for the confirmation utterance started by [processUtterance] to complete.
     * Never waits forever: on timeout TTS is stopped and listening resumes.
     */
    suspend fun awaitSpeech(timeoutMs: Long = 15_000L): Boolean {
        val done = speechDone ?: return true
        val finished = withTimeoutOrNull(timeoutMs) { done.await() } != null
        if (!finished) {
            VoiceDiag.log("TTS", "awaitSpeech TIMEOUT ${timeoutMs}ms; stopping TTS and resuming listening")
            runCatching { ttsSpeaker?.stop() }
            if (_dialogState.value == VoiceDialogState.SPEAKING) setState(VoiceDialogState.LISTENING)
        }
        if (speechDone === done) speechDone = null
        return finished
    }

    /**
     * Main entry point for BOTH Android SpeechRecognizer and Vosk.
     * [deliveryKey] uniquely identifies a recognizer callback delivery so duplicate callbacks are ignored.
     */
    suspend fun processUtterance(
        cardLocalId: String,
        engineName: String,
        hypotheses: List<SpeechHypothesis>,
        parser: VoiceObservationParser,
        catalog: List<TaxonEntity>,
        regionalCodes: Set<String> = emptySet(),
        seasonalPriorityCodes: Set<String> = emptySet(),
        recentCodes: Set<String> = emptySet(),
        learned: Map<String, String> = emptyMap(),
        sessionToken: Int,
        isSessionValid: (Int) -> Boolean,
        handsFreeSpeak: Boolean = true,
        deliveryKey: String? = null,
    ): VoiceExecutionResult {
        if (!isSessionValid(sessionToken)) {
            return VoiceExecutionResult(
                notice = "",
                state = _dialogState.value,
                skippedReason = "stale_session",
            )
        }
        // Prevent duplicate callbacks from creating duplicate observations.
        if (deliveryKey != null && deliveryKey == lastProcessedKey) {
            return VoiceExecutionResult(
                notice = "",
                state = _dialogState.value,
                skippedReason = "duplicate_callback",
            )
        }
        // Prevent TTS self-recognition while speaker is active.
        if (_dialogState.value == VoiceDialogState.SPEAKING) {
            return VoiceExecutionResult(
                notice = "",
                state = _dialogState.value,
                skippedReason = "speaking",
            )
        }
        if (deliveryKey != null) lastProcessedKey = deliveryKey

        val primaryRaw = hypotheses.firstOrNull()?.text.orEmpty().replace("[unk]", " ").trim()
        val norm = VoiceTextNormalizer.normalize(primaryRaw)
        if (norm.isBlank()) {
            VoiceDiag.log("PARSE", "empty transcript after normalization raw='$primaryRaw'")
            if (automatic) {
                onOutcome?.invoke(engineName, hypotheses, null, "Речь не распознана")
                setState(VoiceDialogState.LISTENING)
                speakIfEnabled("Не разобрал.", handsFreeSpeak, sessionToken, isSessionValid)
            }
            return VoiceExecutionResult(
                notice = "Не разобрал. Повторите фразу.",
                state = VoiceDialogState.LISTENING,
                skippedReason = "empty_transcript",
            )
        }

        setState(VoiceDialogState.PROCESSING)

        // 1. Always check VoiceCommandParser FIRST so control commands NEVER go to the species parser.
        val command = VoiceCommandParser.parse(primaryRaw)
        val mutatesData = command is VoiceCommand.UndoLast || command is VoiceCommand.ReplaceSpecies ||
            command is VoiceCommand.ReplaceCount || command is VoiceCommand.AddCount
        val commandStart = norm.substringBefore(' ')
        val malformedCommand = command == null && commandStart in setOf(
            "отмени", "отменить", "удали", "убери", "исправь", "исправить", "замени", "заменить", "поменяй",
        )
        if (automatic && (malformedCommand || (mutatesData && hypotheses.drop(1).any {
                VoiceCommandParser.parse(it.text) != command
            }))) {
            val message = "Команду не разобрал."
            onOutcome?.invoke(engineName, hypotheses, null, message)
            setState(VoiceDialogState.LISTENING)
            speakIfEnabled(message, handsFreeSpeak, sessionToken, isSessionValid)
            return VoiceExecutionResult(message, state = _dialogState.value, skippedReason = "uncertain_command")
        }
        if (command != null) {
            // Special case: "отмени" while clarifying simply cancels the active clarification without touching saved obs.
            if (command is VoiceCommand.UndoLast && _clarification.value?.cardLocalId == cardLocalId) {
                val ctx = _clarification.value!!
                draftStore.removeItem(cardLocalId, ctx.pendingItemId)
                _clarification.value = null
                val msg = "Уточнение отменено."
                setState(VoiceDialogState.LISTENING)
                speakIfEnabled(msg, handsFreeSpeak, sessionToken, isSessionValid)
                return VoiceExecutionResult(msg, msg, _dialogState.value, commandHandled = command)
            }
            val result = executeCommand(
                command = command,
                cardLocalId = cardLocalId,
                parser = parser,
                catalog = catalog,
                sessionToken = sessionToken,
                isSessionValid = isSessionValid,
                handsFreeSpeak = handsFreeSpeak,
                regionalCodes = regionalCodes,
                seasonalPriorityCodes = seasonalPriorityCodes,
                recentCodes = recentCodes,
                learned = learned,
            )
            onOutcome?.invoke(engineName, hypotheses, null, "Команда: " + result.notice)
            return result
        }

        // 2. If a clarification context is active for THIS card, try to resolve it instead of treating as unrelated.
        val activeClar = _clarification.value?.takeIf { it.cardLocalId == cardLocalId }
        if (!automatic && activeClar != null) {
            val resolved = tryResolveClarification(
                ctx = activeClar,
                rawReply = primaryRaw,
                parser = parser,
                catalog = catalog,
                regionalCodes = regionalCodes,
                seasonalPriorityCodes = seasonalPriorityCodes,
                recentCodes = recentCodes,
                learned = learned,
                sessionToken = sessionToken,
                isSessionValid = isSessionValid,
                handsFreeSpeak = handsFreeSpeak,
            )
            if (resolved != null) return resolved
            // Failed clarification: postpone item in draft store without blocking subsequent birds!
            _clarification.value = null
        }

        // 3. Parse ornithological observations using the shared parser.
        val observations = backend.getCardObservations(cardLocalId)
        val existingCounts = observations
            .groupBy { it.taxonCode }
            .mapValues { (_, list) -> list.sumOf { it.count } }

        val report = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            parser.parseHypotheses(
                hypotheses = hypotheses,
                regionalCodes = regionalCodes,
                seasonalPriorityCodes = seasonalPriorityCodes,
                recentCodes = recentCodes,
                learned = learned,
                existingCountsByTaxon = existingCounts,
            )
        }
        if (!isSessionValid(sessionToken)) {
            return VoiceExecutionResult("", state = _dialogState.value, skippedReason = "stale_session_after_parse")
        }
        VoiceDiag.log(
            "PARSE",
            "engine=$engineName chosen='${report.chosenHypothesis}' items=${report.items.size} " +
                "unrecognized=${report.unrecognizedFragments.size} elapsedMs=${report.elapsedMs} " +
                "details=" + report.items.joinToString("; ") { item ->
                    "${item.speciesFragment}->${item.matchedTaxon?.ru ?: "нет"}|${item.count.kind}:${item.count.value ?: item.count.raw}|ready=${item.isReadyToSave()}|tier=${item.taxonTier}|level=${item.matchLevel}"
                },
        )
        onDiagnostic?.invoke(engineName, hypotheses, report)

        val autoAdded = mutableListOf<String>()
        val spokenParts = mutableListOf<String>()
        val pendingItems = mutableListOf<VoiceParsedItem>()
        val failedItems = mutableListOf<VoiceParsedItem>()
        val batchId = "b_${sessionToken}_${opSeq.getAndIncrement()}"

        // Keep a partially understood utterance together for explicit review.
        val allowAutoSave = !report.rawTranscript.contains("[unk]") &&
            report.unrecognizedFragments.isEmpty() && report.items.all { it.isReadyToSave() }
        for (item in report.items) {
            val bound = item.copy(
                id = "vi_${itemSeq.getAndIncrement()}",
                cardLocalId = cardLocalId,
            )
            if ((automatic || allowAutoSave) && bound.isReadyToSave()) {
                val safeTaxon = bound.matchedTaxon!!
                val safeCount = bound.count.value!!
                setState(VoiceDialogState.SAVING)
                if (!isSessionValid(sessionToken)) {
                    return VoiceExecutionResult("", state = _dialogState.value, skippedReason = "stale_session_before_save")
                }
                when (val saveRes = backend.addOrIncrementConfirmed(cardLocalId, safeTaxon, safeCount)) {
                    is VoiceSaveResult.Success -> {
                        VoiceDiag.log(
                            "SAVE",
                            "ok card=$cardLocalId taxon=${saveRes.taxonRu}(${saveRes.taxonCode}) delta=$safeCount " +
                                "previous=${saveRes.previousCount} new=${saveRes.newCount} type=${saveRes.type} obsId=${saveRes.localObsId}",
                        )
                        journal.record(
                            VoiceOperationRecord(
                                operationId = "op_${opSeq.getAndIncrement()}",
                                batchId = batchId,
                                cardLocalId = cardLocalId,
                                sessionId = sessionToken,
                                taxonCode = saveRes.taxonCode,
                                taxonRu = saveRes.taxonRu,
                                previousCount = saveRes.previousCount,
                                newCount = saveRes.newCount,
                                type = saveRes.type,
                                localObsId = saveRes.localObsId,
                            )
                        )
                        autoAdded += "${saveRes.taxonRu} ×$safeCount"
                        spokenParts += VoiceSpeechFormatter.confirmAdded(saveRes.taxonRu, safeCount)
                    }
                    is VoiceSaveResult.Failure -> {
                        VoiceDiag.log("SAVE", "FAILED card=$cardLocalId taxon=${safeTaxon.ru} delta=$safeCount reason=${saveRes.reason}")
                        failedItems += bound.copy(
                            isSaving = false,
                            lastSaveError = saveRes.reason,
                            notReadyReason = saveRes.reason,
                        )
                    }
                }
            } else {
                pendingItems += bound
            }
        }

        val allPending = pendingItems + failedItems
        if (automatic) {
            val skipped = allPending.size + report.unrecognizedFragments.size
            val cue = when {
                failedItems.isNotEmpty() -> "Ошибка сохранения."
                pendingItems.any { !it.count.isReadyToSave() && it.matchedTaxon != null } -> "Количество не разобрано."
                skipped > 0 || autoAdded.isEmpty() -> "Не разобрал."
                else -> ""
            }
            val confirmation = (spokenParts + listOf(cue).filter { it.isNotBlank() }).joinToString(" ")
            val notice = (autoAdded + listOf(cue).filter { it.isNotBlank() }).joinToString(" · ")
            val failures = failedItems.mapNotNull { it.lastSaveError }.joinToString()
            VoiceDiag.log(
                "SAVE",
                "utterance result added=${autoAdded.size} skipped=$skipped failures='$failures' confirmation='$confirmation'",
            )
            onOutcome?.invoke(engineName, hypotheses, report,
                "Записано: " + autoAdded.joinToString() + "; пропущено: " + skipped + "; " + failures)
            setState(VoiceDialogState.LISTENING)
            speakIfEnabled(confirmation, handsFreeSpeak, sessionToken, isSessionValid)
            return VoiceExecutionResult(notice, confirmation, _dialogState.value, autoAdded)
        }
        // Preserve drafts of ALL other cards; append only to [cardLocalId].
        if (allPending.isNotEmpty()) {
            draftStore.appendPending(cardLocalId, allPending)
        }
        if (report.unrecognizedFragments.isNotEmpty()) {
            draftStore.appendUnrecognized(cardLocalId, report.unrecognizedFragments)
        }

        // Trigger voice clarification for the first ambiguous species or missing count if nothing failed write.
        val firstClarify = pendingItems.firstOrNull {
            (it.matchedTaxon == null && it.candidates.isNotEmpty()) ||
                (it.matchedTaxon != null && !it.count.isReadyToSave())
        }
        var clarificationSpeech: String? = null
        if (firstClarify != null) {
            if (firstClarify.matchedTaxon == null && firstClarify.candidates.isNotEmpty()) {
                _clarification.value = VoiceClarificationContext(
                    cardLocalId = cardLocalId,
                    pendingItemId = firstClarify.id,
                    kind = VoiceClarificationContext.Kind.SPECIES,
                    originalCount = firstClarify.count,
                    speciesHint = firstClarify.speciesFragment,
                    candidates = firstClarify.candidates,
                )
                clarificationSpeech = "Уточните вид: ${firstClarify.speciesFragment}."
            } else if (firstClarify.matchedTaxon != null && !firstClarify.count.isReadyToSave()) {
                _clarification.value = VoiceClarificationContext(
                    cardLocalId = cardLocalId,
                    pendingItemId = firstClarify.id,
                    kind = VoiceClarificationContext.Kind.COUNT,
                    originalCount = firstClarify.count,
                    speciesHint = firstClarify.matchedTaxon.ru,
                    candidates = firstClarify.candidates,
                )
                clarificationSpeech = "Уточните количество: ${russianCatalogName(firstClarify.matchedTaxon.ru)}."
            }
        }

        val combinedSpeech = (spokenParts + listOfNotNull(clarificationSpeech))
            .joinToString(" ")
            .takeIf { it.isNotBlank() }

        val heard = report.chosenHypothesis.trim()
        val notice = when {
            failedItems.isNotEmpty() ->
                "Ошибка сохранения: ${failedItems.first().lastSaveError ?: "повторите попытку"}"
            autoAdded.isNotEmpty() && allPending.isEmpty() && report.unrecognizedFragments.isEmpty() ->
                "«$heard» → ${autoAdded.joinToString(", ")}"
            autoAdded.isNotEmpty() ->
                "«$heard» → ${autoAdded.joinToString(", ")} (часть требует уточнения)"
            firstClarify != null -> clarificationSpeech ?: "Уточните результат: «$heard»"
            allPending.isNotEmpty() -> "Уточните результат: «$heard»"
            else -> "Не распознано: «$heard»"
        }

        val nextState = when {
            failedItems.isNotEmpty() -> VoiceDialogState.ERROR
            _clarification.value?.kind == VoiceClarificationContext.Kind.SPECIES -> VoiceDialogState.CLARIFYING_SPECIES
            _clarification.value?.kind == VoiceClarificationContext.Kind.COUNT -> VoiceDialogState.CLARIFYING_COUNT
            else -> VoiceDialogState.LISTENING
        }
        setState(nextState)
        if (combinedSpeech != null) {
            speakIfEnabled(combinedSpeech, handsFreeSpeak, sessionToken, isSessionValid)
        }
        return VoiceExecutionResult(
            notice = notice,
            spokenText = combinedSpeech,
            state = _dialogState.value,
            autoAdded = autoAdded,
            pendingCount = allPending.size,
        )
    }

    /** Exhaustive execution of ALL [VoiceCommand] variants. */
    suspend fun executeCommand(
        command: VoiceCommand,
        cardLocalId: String,
        parser: VoiceObservationParser,
        catalog: List<TaxonEntity>,
        sessionToken: Int,
        isSessionValid: (Int) -> Boolean,
        handsFreeSpeak: Boolean = true,
        regionalCodes: Set<String> = emptySet(),
        seasonalPriorityCodes: Set<String> = emptySet(),
        recentCodes: Set<String> = emptySet(),
        learned: Map<String, String> = emptyMap(),
    ): VoiceExecutionResult {
        if (!isSessionValid(sessionToken)) {
            return VoiceExecutionResult("", state = _dialogState.value, skippedReason = "stale_session")
        }
        return when (command) {
            is VoiceCommand.AddCount -> handleAddCount(command, cardLocalId, parser, catalog, sessionToken, isSessionValid, handsFreeSpeak)
            is VoiceCommand.ReplaceCount -> handleReplaceCount(command, cardLocalId, parser, catalog, sessionToken, isSessionValid, handsFreeSpeak)
            is VoiceCommand.ReplaceSpecies -> handleReplaceSpecies(command, cardLocalId, parser, regionalCodes,
                seasonalPriorityCodes, recentCodes, learned, sessionToken, isSessionValid, handsFreeSpeak)
            is VoiceCommand.UndoLast -> handleUndoLast(cardLocalId, sessionToken, isSessionValid, handsFreeSpeak)
            is VoiceCommand.RepeatLast -> handleRepeatLast(cardLocalId, sessionToken, isSessionValid, handsFreeSpeak)
            is VoiceCommand.QuerySummary -> handleQuerySummary(cardLocalId, sessionToken, isSessionValid, handsFreeSpeak)
            is VoiceCommand.QuerySpeciesCount -> handleQuerySpeciesCount(cardLocalId, sessionToken, isSessionValid, handsFreeSpeak)
            is VoiceCommand.QuerySpecificSpecies -> handleQuerySpecificSpecies(command, cardLocalId, parser, sessionToken, isSessionValid, handsFreeSpeak)
            is VoiceCommand.Pause -> {
                onPauseEngine?.invoke()
                val msg = "Пауза."
                setState(VoiceDialogState.PAUSED)
                VoiceExecutionResult(msg, null, VoiceDialogState.PAUSED, commandHandled = command)
            }
            is VoiceCommand.Resume -> {
                setState(VoiceDialogState.LISTENING)
                onResumeEngine?.invoke()
                val msg = "Продолжаю слушать."
                speakIfEnabled(msg, handsFreeSpeak, sessionToken, isSessionValid)
                VoiceExecutionResult(msg, msg, _dialogState.value, commandHandled = command)
            }
            is VoiceCommand.Stop -> {
                markStopped()
                onStopEngine?.invoke()
                VoiceExecutionResult("Голосовой ввод остановлен.", null, VoiceDialogState.STOPPED, commandHandled = command)
            }
            is VoiceCommand.NewPoint -> {
                // P1.8: do NOT duplicate the last species without spatial/time semantics.
                // Preserve previous observations, request a fresh GPS fix, and prompt for the next species.
                backend.requestFreshPointFix(cardLocalId)
                val msg = "Новая точка. Назовите вид и количество."
                setState(VoiceDialogState.LISTENING)
                speakIfEnabled(msg, handsFreeSpeak, sessionToken, isSessionValid)
                VoiceExecutionResult(msg, msg, _dialogState.value, commandHandled = command)
            }
        }
    }

    private suspend fun handleReplaceSpecies(
        cmd: VoiceCommand.ReplaceSpecies,
        cardId: String,
        parser: VoiceObservationParser,
        regionalCodes: Set<String>,
        seasonalPriorityCodes: Set<String>,
        recentCodes: Set<String>,
        learned: Map<String, String>,
        token: Int,
        isValid: (Int) -> Boolean,
        speak: Boolean,
    ): VoiceExecutionResult {
        fun answer(text: String): VoiceExecutionResult {
            if (!isValid(token)) return VoiceExecutionResult("", state = _dialogState.value)
            setState(VoiceDialogState.LISTENING)
            speakIfEnabled(text, speak, token, isValid)
            return VoiceExecutionResult(text, text, _dialogState.value, commandHandled = cmd)
        }
        val previous = journal.latestRecordForCard(cardId) ?: return answer("Нет голосовой встречи для исправления.")
        val row = backend.getCardObservations(cardId).firstOrNull {
            it.localObsId == previous.localObsId && it.taxonCode == previous.taxonCode && it.count == previous.newCount
        } ?: return answer("Последняя встреча изменилась.")
        val name = VoiceTextNormalizer.tokens(row.ruName)
        if (cmd.previousHint != null && !name.containsAll(VoiceTextNormalizer.tokens(cmd.previousHint))) {
            return answer("Последняя встреча: " + russianCatalogName(row.ruName) + ". Исправление пропущено.")
        }
        val hint = cmd.newHint
        val expanded = name.mapIndexed { i, _ -> name.mapIndexed { j, word -> if (i == j) hint else word }.joinToString(" ") }
        val target = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
            (listOf(hint) + expanded).asSequence().mapNotNull { label ->
                parser.chooseAutomatic(parser.matchSpecies(label, regionalCodes, seasonalPriorityCodes, recentCodes, learned))
                    ?.takeIf { label == hint || it.level in setOf(VoiceMatchLevel.EXACT, VoiceMatchLevel.MORPHOLOGICAL, VoiceMatchLevel.WORD_ORDER, VoiceMatchLevel.ALIAS) }
            }.maxByOrNull { it.score }?.taxon
        } ?: return answer("Новый вид не разобран.")
        if (!isValid(token)) return VoiceExecutionResult("", state = _dialogState.value)
        return when (val write = backend.replaceSpeciesConfirmed(cardId, row, target)) {
            is VoiceSaveResult.Success -> {
                val id = "op_" + opSeq.getAndIncrement()
                journal.record(VoiceOperationRecord(id, id, cardId, token, write.taxonCode, write.taxonRu,
                    row.count, write.newCount, VoiceOperationType.REPLACE_SPECIES, write.localObsId,
                    previousTaxonCode = row.taxonCode, previousTaxonRu = row.ruName, previousTaxonLat = row.latName))
                answer(VoiceSpeechFormatter.confirmAdded(write.taxonRu, write.newCount))
            }
            is VoiceSaveResult.Failure -> answer("Не удалось исправить вид.")
        }
    }

    private suspend fun handleAddCount(
        cmd: VoiceCommand.AddCount,
        cardLocalId: String,
        parser: VoiceObservationParser,
        catalog: List<TaxonEntity>,
        sessionToken: Int,
        isSessionValid: (Int) -> Boolean,
        handsFreeSpeak: Boolean,
    ): VoiceExecutionResult {
        val obsList = backend.getCardObservations(cardLocalId)
        val targetObs = resolveTargetObs(obsList, cmd.speciesHint, parser, cardLocalId)
        if (targetObs == null) {
            val msg = "Сначала назовите вид."
            setState(VoiceDialogState.LISTENING)
            speakIfEnabled(msg, handsFreeSpeak, sessionToken, isSessionValid)
            return VoiceExecutionResult(msg, msg, _dialogState.value, commandHandled = cmd)
        }
        val newTotal = targetObs.count + cmd.delta
        if (newTotal !in 1..RussianNumberParser.MAX_ALLOWED_COUNT) {
            val msg = "Недопустимое количество."
            setState(VoiceDialogState.ERROR)
            return VoiceExecutionResult(msg, null, VoiceDialogState.ERROR, commandHandled = cmd)
        }
        setState(VoiceDialogState.SAVING)
        return when (val res = backend.replaceCountConfirmed(cardLocalId, targetObs, newTotal)) {
            is VoiceSaveResult.Success -> {
                journal.record(
                    VoiceOperationRecord(
                        operationId = "op_${opSeq.getAndIncrement()}",
                        batchId = "cmd_${sessionToken}_${opSeq.getAndIncrement()}",
                        cardLocalId = cardLocalId,
                        sessionId = sessionToken,
                        taxonCode = res.taxonCode,
                        taxonRu = res.taxonRu,
                        previousCount = res.previousCount,
                        newCount = res.newCount,
                        type = VoiceOperationType.INCREMENT,
                        localObsId = res.localObsId,
                    )
                )
                val speech = VoiceSpeechFormatter.confirmAdded(res.taxonRu, res.newCount)
                setState(VoiceDialogState.LISTENING)
                speakIfEnabled(speech, handsFreeSpeak, sessionToken, isSessionValid)
                VoiceExecutionResult("${res.taxonRu} × ${res.newCount}", speech, _dialogState.value, commandHandled = cmd)
            }
            is VoiceSaveResult.Failure -> {
                val msg = "Ошибка сохранения: ${res.reason}"
                setState(VoiceDialogState.ERROR)
                VoiceExecutionResult(msg, null, VoiceDialogState.ERROR, commandHandled = cmd)
            }
        }
    }

    private suspend fun handleReplaceCount(
        cmd: VoiceCommand.ReplaceCount,
        cardLocalId: String,
        parser: VoiceObservationParser,
        catalog: List<TaxonEntity>,
        sessionToken: Int,
        isSessionValid: (Int) -> Boolean,
        handsFreeSpeak: Boolean,
    ): VoiceExecutionResult {
        val obsList = backend.getCardObservations(cardLocalId)
        val targetObs = resolveTargetObs(obsList, cmd.speciesHint, parser, cardLocalId)
        if (targetObs == null) {
            val msg = if (cmd.speciesHint != null) {
                "Вид «${cmd.speciesHint}» не найден в карточке."
            } else {
                "Нет наблюдения для исправления."
            }
            setState(VoiceDialogState.LISTENING)
            speakIfEnabled(msg, handsFreeSpeak, sessionToken, isSessionValid)
            return VoiceExecutionResult(msg, msg, _dialogState.value, commandHandled = cmd)
        }
        setState(VoiceDialogState.SAVING)
        return when (val res = backend.replaceCountConfirmed(cardLocalId, targetObs, cmd.newCount)) {
            is VoiceSaveResult.Success -> {
                journal.record(
                    VoiceOperationRecord(
                        operationId = "op_${opSeq.getAndIncrement()}",
                        batchId = "rep_${sessionToken}_${opSeq.getAndIncrement()}",
                        cardLocalId = cardLocalId,
                        sessionId = sessionToken,
                        taxonCode = res.taxonCode,
                        taxonRu = res.taxonRu,
                        previousCount = res.previousCount,
                        newCount = res.newCount,
                        type = VoiceOperationType.REPLACE,
                        localObsId = res.localObsId,
                    )
                )
                val speech = VoiceSpeechFormatter.confirmReplaced(res.taxonRu, res.newCount)
                setState(VoiceDialogState.LISTENING)
                speakIfEnabled(speech, handsFreeSpeak, sessionToken, isSessionValid)
                VoiceExecutionResult(speech, speech, _dialogState.value, commandHandled = cmd)
            }
            is VoiceSaveResult.Failure -> {
                val msg = "Ошибка исправления: ${res.reason}"
                setState(VoiceDialogState.ERROR)
                VoiceExecutionResult(msg, null, VoiceDialogState.ERROR, commandHandled = cmd)
            }
        }
    }

    private suspend fun handleUndoLast(
        cardLocalId: String,
        sessionToken: Int,
        isSessionValid: (Int) -> Boolean,
        handsFreeSpeak: Boolean,
    ): VoiceExecutionResult {
        val batch = journal.popLatestBatchForCard(cardLocalId)
        if (batch.isEmpty()) {
            val msg = "Нет голосового действия для отмены."
            setState(VoiceDialogState.LISTENING)
            speakIfEnabled(msg, handsFreeSpeak, sessionToken, isSessionValid)
            return VoiceExecutionResult(msg, msg, _dialogState.value, commandHandled = VoiceCommand.UndoLast)
        }
        setState(VoiceDialogState.SAVING)
        val undoneNames = mutableListOf<String>()
        var skippedManual = 0
        for (rec in batch) {
            val ok = backend.undoRecordConfirmed(rec)
            if (ok) undoneNames += rec.taxonRu else skippedManual++
        }
        val speech = if (undoneNames.isNotEmpty()) {
            VoiceSpeechFormatter.confirmUndo(undoneNames)
        } else {
            "Последнее наблюдение было изменено вручную и не отменено."
        }
        val notice = if (skippedManual > 0 && undoneNames.isNotEmpty()) {
            "$speech (пропущено изменённых вручную: $skippedManual)"
        } else speech
        setState(VoiceDialogState.LISTENING)
        speakIfEnabled(speech, handsFreeSpeak, sessionToken, isSessionValid)
        return VoiceExecutionResult(notice, speech, _dialogState.value, commandHandled = VoiceCommand.UndoLast)
    }

    private suspend fun handleRepeatLast(
        cardLocalId: String,
        sessionToken: Int,
        isSessionValid: (Int) -> Boolean,
        handsFreeSpeak: Boolean,
    ): VoiceExecutionResult {
        val row = backend.getCardObservations(cardLocalId).maxByOrNull { it.sortOrder }
        val speech = if (row == null) "В карточке пока нет встреч."
        else VoiceSpeechFormatter.confirmAdded(row.ruName, row.count)
        setState(VoiceDialogState.LISTENING)
        speakIfEnabled(speech, handsFreeSpeak, sessionToken, isSessionValid)
        return VoiceExecutionResult(speech, speech, _dialogState.value, commandHandled = VoiceCommand.RepeatLast)
    }

    private suspend fun handleQuerySummary(
        cardLocalId: String,
        sessionToken: Int,
        isSessionValid: (Int) -> Boolean,
        handsFreeSpeak: Boolean,
    ): VoiceExecutionResult {
        val rows = backend.getCardObservations(cardLocalId)
        val speciesCount = rows.map { it.taxonCode }.distinct().size
        val total = rows.sumOf { it.count }
        val speech = VoiceSpeechFormatter.confirmSummary(speciesCount, total)
        setState(VoiceDialogState.LISTENING)
        speakIfEnabled(speech, handsFreeSpeak, sessionToken, isSessionValid)
        return VoiceExecutionResult(speech, speech, _dialogState.value, commandHandled = VoiceCommand.QuerySummary)
    }

    private suspend fun handleQuerySpeciesCount(
        cardLocalId: String,
        sessionToken: Int,
        isSessionValid: (Int) -> Boolean,
        handsFreeSpeak: Boolean,
    ): VoiceExecutionResult {
        val rows = backend.getCardObservations(cardLocalId)
        val speciesCount = rows.map { it.taxonCode }.distinct().size
        val speech = VoiceSpeechFormatter.confirmSpeciesOnlyCount(speciesCount)
        setState(VoiceDialogState.LISTENING)
        speakIfEnabled(speech, handsFreeSpeak, sessionToken, isSessionValid)
        return VoiceExecutionResult(speech, speech, _dialogState.value, commandHandled = VoiceCommand.QuerySpeciesCount)
    }

    private suspend fun handleQuerySpecificSpecies(
        cmd: VoiceCommand.QuerySpecificSpecies,
        cardLocalId: String,
        parser: VoiceObservationParser,
        sessionToken: Int,
        isSessionValid: (Int) -> Boolean,
        handsFreeSpeak: Boolean,
    ): VoiceExecutionResult {
        val rows = backend.getCardObservations(cardLocalId)
        val candidates = parser.matchSpecies(cmd.speciesHint, limit = 3)
        val topCode = candidates.firstOrNull()?.taxon?.code
        val matching = if (topCode != null) {
            rows.filter { it.taxonCode == topCode }
        } else {
            val hintNorm = VoiceTextNormalizer.normalize(cmd.speciesHint)
            rows.filter { VoiceTextNormalizer.normalize(it.ruName).contains(hintNorm) }
        }
        val speech = if (matching.isEmpty()) {
            "${cmd.speciesHint}: в карточке не отмечен."
        } else {
            val name = matching.first().ruName
            val total = matching.sumOf { it.count }
            VoiceSpeechFormatter.confirmAdded(name, total)
        }
        setState(VoiceDialogState.LISTENING)
        speakIfEnabled(speech, handsFreeSpeak, sessionToken, isSessionValid)
        return VoiceExecutionResult(speech, speech, _dialogState.value, commandHandled = cmd)
    }

    private suspend fun tryResolveClarification(
        ctx: VoiceClarificationContext,
        rawReply: String,
        parser: VoiceObservationParser,
        catalog: List<TaxonEntity>,
        regionalCodes: Set<String>,
        seasonalPriorityCodes: Set<String>,
        recentCodes: Set<String>,
        learned: Map<String, String>,
        sessionToken: Int,
        isSessionValid: (Int) -> Boolean,
        handsFreeSpeak: Boolean,
    ): VoiceExecutionResult? {
        val item = draftStore.findItem(ctx.cardLocalId, ctx.pendingItemId) ?: return null
        val normReply = VoiceTextNormalizer.normalize(rawReply)
        if (ctx.kind == VoiceClarificationContext.Kind.SPECIES) {
            val replyTokens = normReply.split(' ').filter { it.isNotEmpty() }
            if (replyTokens.isEmpty()) return null
            // Check against candidates directly (e.g. "весничка" matches "пеночка весничка")
            val directCand = ctx.candidates.filter { cand ->
                val cNorm = VoiceTextNormalizer.normalize(cand.taxon.ru)
                cNorm == normReply || cNorm.split(' ').any { it == normReply }
            }
            val chosenTaxon: TaxonEntity? = when {
                directCand.size == 1 -> directCand.first().taxon
                else -> {
                    val combined = "${ctx.speciesHint} $rawReply"
                    val parsedCombined = parser.matchSpecies(
                        phrase = combined,
                        regionalCodes = regionalCodes,
                        seasonalPriorityCodes = seasonalPriorityCodes,
                        recentCodes = recentCodes,
                        learned = learned,
                        limit = 3,
                    )
                    val top = parsedCombined.firstOrNull()
                    val second = parsedCombined.getOrNull(1)
                    if (top != null && top.score >= 95.0 && (second == null || top.score - second.score >= 4.0)) {
                        top.taxon
                    } else null
                }
            }
            if (chosenTaxon == null) return null

            val obsCount = backend.getCardObservations(ctx.cardLocalId)
                .filter { it.taxonCode == chosenTaxon.code }
                .sumOf { it.count }
            draftStore.replaceTaxon(ctx.cardLocalId, ctx.pendingItemId, chosenTaxon, obsCount.takeIf { it > 0 })
            val updatedItem = draftStore.findItem(ctx.cardLocalId, ctx.pendingItemId) ?: return null

            if (updatedItem.isReadyToSave()) {
                val countVal = updatedItem.count.value!!
                setState(VoiceDialogState.SAVING)
                return when (val saveRes = backend.addOrIncrementConfirmed(ctx.cardLocalId, chosenTaxon, countVal)) {
                    is VoiceSaveResult.Success -> {
                        draftStore.confirmSaved(ctx.cardLocalId, ctx.pendingItemId)
                        _clarification.value = null
                        journal.record(
                            VoiceOperationRecord(
                                operationId = "op_${opSeq.getAndIncrement()}",
                                batchId = "clar_${sessionToken}_${opSeq.getAndIncrement()}",
                                cardLocalId = ctx.cardLocalId,
                                sessionId = sessionToken,
                                taxonCode = saveRes.taxonCode,
                                taxonRu = saveRes.taxonRu,
                                previousCount = saveRes.previousCount,
                                newCount = saveRes.newCount,
                                type = saveRes.type,
                                localObsId = saveRes.localObsId,
                            )
                        )
                        val speech = VoiceSpeechFormatter.confirmAdded(saveRes.taxonRu, countVal)
                        setState(VoiceDialogState.LISTENING)
                        speakIfEnabled(speech, handsFreeSpeak, sessionToken, isSessionValid)
                        VoiceExecutionResult(speech, speech, _dialogState.value, autoAdded = listOf("${saveRes.taxonRu} ×$countVal"))
                    }
                    is VoiceSaveResult.Failure -> {
                        draftStore.restoreAfterFailure(ctx.cardLocalId, ctx.pendingItemId, saveRes.reason)
                        _clarification.value = null
                        val msg = "Ошибка сохранения: ${saveRes.reason}"
                        setState(VoiceDialogState.ERROR)
                        VoiceExecutionResult(msg, null, VoiceDialogState.ERROR, pendingCount = 1)
                    }
                }
            } else {
                // Taxon resolved, now ask for count.
                _clarification.value = ctx.copy(
                    kind = VoiceClarificationContext.Kind.COUNT,
                    speciesHint = chosenTaxon.ru,
                )
                val speech = "Уточните количество: ${russianCatalogName(chosenTaxon.ru)}."
                setState(VoiceDialogState.CLARIFYING_COUNT)
                speakIfEnabled(speech, handsFreeSpeak, sessionToken, isSessionValid)
                return VoiceExecutionResult(speech, speech, _dialogState.value, pendingCount = 1)
            }
        } else {
            // COUNT clarification
            val toks = normReply.split(' ').filter { it.isNotEmpty() }
            val parsedCount = RussianNumberParser.parseAt(toks, 0)
            if (parsedCount == null || parsedCount.second != toks.size || !parsedCount.first.isReadyToSave()) {
                return null
            }
            val safeCount = parsedCount.first.value!!
            draftStore.setCount(ctx.cardLocalId, ctx.pendingItemId, safeCount)
            val updated = draftStore.findItem(ctx.cardLocalId, ctx.pendingItemId) ?: return null
            val taxon = updated.matchedTaxon ?: return null
            setState(VoiceDialogState.SAVING)
            return when (val saveRes = backend.addOrIncrementConfirmed(ctx.cardLocalId, taxon, safeCount)) {
                is VoiceSaveResult.Success -> {
                    draftStore.confirmSaved(ctx.cardLocalId, ctx.pendingItemId)
                    _clarification.value = null
                    journal.record(
                        VoiceOperationRecord(
                            operationId = "op_${opSeq.getAndIncrement()}",
                            batchId = "clar_${sessionToken}_${opSeq.getAndIncrement()}",
                            cardLocalId = ctx.cardLocalId,
                            sessionId = sessionToken,
                            taxonCode = saveRes.taxonCode,
                            taxonRu = saveRes.taxonRu,
                            previousCount = saveRes.previousCount,
                            newCount = saveRes.newCount,
                            type = saveRes.type,
                            localObsId = saveRes.localObsId,
                        )
                    )
                    val speech = VoiceSpeechFormatter.confirmAdded(saveRes.taxonRu, safeCount)
                    setState(VoiceDialogState.LISTENING)
                    speakIfEnabled(speech, handsFreeSpeak, sessionToken, isSessionValid)
                    VoiceExecutionResult(speech, speech, _dialogState.value, autoAdded = listOf("${saveRes.taxonRu} ×$safeCount"))
                }
                is VoiceSaveResult.Failure -> {
                    draftStore.restoreAfterFailure(ctx.cardLocalId, ctx.pendingItemId, saveRes.reason)
                    _clarification.value = null
                    val msg = "Ошибка сохранения: ${saveRes.reason}"
                    setState(VoiceDialogState.ERROR)
                    VoiceExecutionResult(msg, null, VoiceDialogState.ERROR, pendingCount = 1)
                }
            }
        }
    }

    private fun resolveTargetObs(
        observations: List<VoiceCardObs>,
        speciesHint: String?,
        parser: VoiceObservationParser,
        cardLocalId: String,
    ): VoiceCardObs? {
        if (observations.isEmpty()) return null
        if (speciesHint.isNullOrBlank()) {
            val lastJournal = journal.latestRecordForCard(cardLocalId)
            if (lastJournal != null) {
                return observations.firstOrNull { it.localObsId == lastJournal.localObsId }
            }
            return observations.maxByOrNull { it.sortOrder }
        }
        val candidates = parser.matchSpecies(speciesHint, limit = 3)
        val topCode = candidates.firstOrNull()?.taxon?.code
        if (topCode != null) {
            observations.lastOrNull { it.taxonCode == topCode }?.let { return it }
        }
        val normHint = VoiceTextNormalizer.normalize(speciesHint)
        return observations.lastOrNull { VoiceTextNormalizer.normalize(it.ruName).contains(normHint) }
    }
}
