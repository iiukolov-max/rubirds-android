package ru.rubirds.app.voice

import ru.rubirds.app.data.local.TaxonEntity

enum class VoiceCountKind {
    /** No number was spoken — defaults explicitly to 1 at parse time. */
    DEFAULT_ONE,
    /** Explicit exact number ("два", "5", "сто двадцать три"). */
    EXACT,
    /** Approximate estimate ("около двадцати", "примерно сто"). */
    APPROXIMATE,
    /** Numeric range ("10-15", "от десяти до пятнадцати"). */
    RANGE,
    /** Lower bound ("не меньше десяти", "больше пятидесяти", "минимум десять"). */
    LOWER_BOUND,
    /** Upper bound ("не больше двадцати", "меньше десяти", "до двадцати"). */
    UPPER_BOUND,
    /** Explicitly unknown quantity ("несколько", "много", "стая"). */
    UNKNOWN,
    /** Negative, zero, conflicting, or out-of-range quantity ("-5", "минус пять", "ноль", "два три", "100001"). */
    INVALID,
}

data class VoiceCount(
    val value: Int? = null,
    val kind: VoiceCountKind = VoiceCountKind.DEFAULT_ONE,
    val min: Int? = null,
    val max: Int? = null,
    val raw: String = "",
    val needsConfirmation: Boolean = false,
    val reason: String = "",
) {
    /** Only DEFAULT_ONE and valid in-range EXACT counts are ready to save automatically. */
    fun isReadyToSave(): Boolean =
        (kind == VoiceCountKind.DEFAULT_ONE && value == 1 && !needsConfirmation) ||
            (kind == VoiceCountKind.EXACT && value != null && !needsConfirmation && value in 1..RussianNumberParser.MAX_ALLOWED_COUNT)

    /** Display string for UI preview chips and rows. */
    fun displayLabel(): String = when (kind) {
        VoiceCountKind.DEFAULT_ONE -> "1"
        VoiceCountKind.EXACT -> value?.toString() ?: "?"
        VoiceCountKind.APPROXIMATE -> if (value != null) "≈$value" else "?"
        VoiceCountKind.RANGE -> if (min != null && max != null) "$min–$max" else "?"
        VoiceCountKind.LOWER_BOUND -> if (min != null) "≥$min" else (if (value != null) "≥$value" else "?")
        VoiceCountKind.UPPER_BOUND -> if (max != null) "≤$max" else (if (value != null) "≤$value" else "?")
        VoiceCountKind.UNKNOWN -> "?"
        VoiceCountKind.INVALID -> "!"
    }
}

enum class VoiceConfidenceTier {
    HIGH,
    MEDIUM,
    LOW,
}

enum class VoiceMatchLevel {
    EXACT,
    LEARNED,
    ALIAS,
    MORPHOLOGICAL,
    WORD_ORDER,
    MISHEARING,
    FUZZY,
    PHONETIC,
    PARTIAL_GENUS,
    NONE,
}

data class SpeechHypothesis(
    val text: String,
    val confidence: Float? = null,
    val rank: Int = 0,
)

data class VoiceCandidate(
    val taxon: TaxonEntity,
    val score: Double,
    val level: VoiceMatchLevel,
    val matchedForm: String = "",
)

enum class DuplicateResolution {
    ADD,
    REPLACE,
}

enum class VoiceDialogState {
    LISTENING,
    PROCESSING,
    SAVING,
    SPEAKING,
    CLARIFYING_SPECIES,
    CLARIFYING_COUNT,
    PAUSED,
    STOPPED,
    ERROR,
}

sealed class VoiceSaveResult {
    data class Success(
        val localObsId: String,
        val taxonCode: String,
        val taxonRu: String,
        val previousCount: Int,
        val newCount: Int,
        val type: VoiceOperationType,
        val isLifer: Boolean = false,
        val isYearNew: Boolean = false,
    ) : VoiceSaveResult()

    data class Failure(val reason: String) : VoiceSaveResult()
}

data class VoiceParsedItem(
    val id: String,
    val rawFragment: String,
    val speciesFragment: String,
    val count: VoiceCount,
    val matchedTaxon: TaxonEntity? = null,
    val candidates: List<VoiceCandidate> = emptyList(),
    val tier: VoiceConfidenceTier = VoiceConfidenceTier.LOW,
    val taxonTier: VoiceConfidenceTier = tier,
    val matchLevel: VoiceMatchLevel = VoiceMatchLevel.NONE,
    val isAmbiguous: Boolean = false,
    val score: Double = 0.0,
    val existingCount: Int? = null,
    val duplicateResolution: DuplicateResolution? = null,
    val cardLocalId: String = "",
    val notReadyReason: String = "",
    val isSaving: Boolean = false,
    val lastSaveError: String? = null,
    val autoSelected: Boolean = false,
) {
    /**
     * Single canonical readiness predicate used across auto-add, manual commit,
     * CompactVoicePanel, Android SpeechRecognizer, and Vosk.
     */
    fun isReadyToSave(): Boolean =
        !isSaving &&
            matchedTaxon != null &&
            (autoSelected || (!isAmbiguous && taxonTier == VoiceConfidenceTier.HIGH)) &&
            count.isReadyToSave()
}

data class VoiceParseReport(
    val rawTranscript: String,
    val chosenHypothesis: String,
    val items: List<VoiceParsedItem>,
    val unrecognizedFragments: List<String>,
    val elapsedMs: Long,
    val coverageRatio: Double = 0.0,
)

data class VoiceDictionaryStats(
    val totalSpecies: Int,
    val coveredSpecies: Int,
    val coveragePercent: Double,
    val aliasCount: Int,
    val generatedFormsCount: Int,
    val conflictCount: Int,
    val conflicts: List<String>,
)

data class VoiceDiagnosticEntry(
    val timestampMs: Long,
    val sessionId: Int = 0,
    val engine: String,
    val rawTranscript: String,
    val hypotheses: List<SpeechHypothesis>,
    val chosenHypothesis: String,
    val itemsSummary: List<String>,
    val unrecognized: List<String>,
    val elapsedMs: Long,
)

enum class VoiceOperationType {
    ADD_NEW,
    INCREMENT,
    REPLACE,
    REPLACE_SPECIES,
}

data class VoiceOperationRecord(
    val operationId: String,
    val batchId: String,
    val cardLocalId: String,
    val sessionId: Int,
    val taxonCode: String,
    val taxonRu: String,
    val previousCount: Int,
    val newCount: Int,
    val type: VoiceOperationType,
    val localObsId: String = "",
    val timestampMs: Long = System.currentTimeMillis(),
    val previousTaxonCode: String = "",
    val previousTaxonRu: String = "",
    val previousTaxonLat: String = "",
)
