package ru.rubirds.app.voice

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import ru.rubirds.app.data.local.TaxonEntity

/**
 * Pure-Kotlin per-card storage for pending voice drafts and unrecognized fragments.
 *
 * Never destroys drafts belonging to another card when switching cards, creating a new point,
 * or stopping voice mode. Also tracks [savingItemIds] to prevent duplicate concurrent commits.
 */
class VoiceDraftStore {
    private val _draftsByCard = MutableStateFlow<Map<String, List<VoiceParsedItem>>>(emptyMap())
    val draftsByCard: StateFlow<Map<String, List<VoiceParsedItem>>> = _draftsByCard.asStateFlow()

    private val _unrecognizedByCard = MutableStateFlow<Map<String, List<String>>>(emptyMap())
    val unrecognizedByCard: StateFlow<Map<String, List<String>>> = _unrecognizedByCard.asStateFlow()

    private val savingItemIds = mutableSetOf<String>()

    fun itemsForCard(cardLocalId: String): List<VoiceParsedItem> =
        if (cardLocalId.isBlank()) emptyList() else _draftsByCard.value[cardLocalId].orEmpty()

    fun unrecognizedForCard(cardLocalId: String): List<String> =
        if (cardLocalId.isBlank()) emptyList() else _unrecognizedByCard.value[cardLocalId].orEmpty()

    fun allCardIds(): Set<String> = _draftsByCard.value.keys + _unrecognizedByCard.value.keys

    fun appendPending(cardLocalId: String, items: List<VoiceParsedItem>) {
        if (cardLocalId.isBlank() || items.isEmpty()) return
        val bound = items.map { it.copy(cardLocalId = cardLocalId) }
        val cur = _draftsByCard.value
        val existing = cur[cardLocalId].orEmpty()
        _draftsByCard.value = cur + (cardLocalId to (existing + bound))
    }

    fun appendUnrecognized(cardLocalId: String, fragments: List<String>) {
        if (cardLocalId.isBlank() || fragments.isEmpty()) return
        val cur = _unrecognizedByCard.value
        val merged = (cur[cardLocalId].orEmpty() + fragments.filter { it.isNotBlank() }).distinct()
        _unrecognizedByCard.value = cur + (cardLocalId to merged)
    }

    fun clearCard(cardLocalId: String) {
        if (cardLocalId.isBlank()) return
        val items = _draftsByCard.value[cardLocalId].orEmpty()
        items.forEach { savingItemIds.remove(it.id) }
        _draftsByCard.value = _draftsByCard.value - cardLocalId
        _unrecognizedByCard.value = _unrecognizedByCard.value - cardLocalId
    }

    /** Atomically marks eligible ready items as saving and returns them. Prevents duplicate concurrent saves. */
    fun claimReadyForSave(cardLocalId: String): List<VoiceParsedItem> {
        val current = itemsForCard(cardLocalId)
        val ready = current.filter { it.isReadyToSave() && it.id !in savingItemIds }
        if (ready.isEmpty()) return emptyList()
        val ids = ready.map { it.id }.toSet()
        savingItemIds.addAll(ids)
        _draftsByCard.value = _draftsByCard.value + (
            cardLocalId to current.map { item ->
                if (item.id in ids) item.copy(isSaving = true, lastSaveError = null) else item
            }
        )
        return ready
    }

    /** Removes ONLY the item that was confirmed saved to storage. */
    fun confirmSaved(cardLocalId: String, itemId: String) {
        savingItemIds.remove(itemId)
        val current = itemsForCard(cardLocalId)
        val remaining = current.filterNot { it.id == itemId }
        _draftsByCard.value = if (remaining.isEmpty()) {
            _draftsByCard.value - cardLocalId
        } else {
            _draftsByCard.value + (cardLocalId to remaining)
        }
    }

    /** Restores a failed item so the user can retry saving it without losing data. */
    fun restoreAfterFailure(cardLocalId: String, itemId: String, error: String) {
        savingItemIds.remove(itemId)
        val current = itemsForCard(cardLocalId)
        if (current.isEmpty()) return
        _draftsByCard.value = _draftsByCard.value + (
            cardLocalId to current.map { item ->
                if (item.id == itemId) item.copy(isSaving = false, lastSaveError = error) else item
            }
        )
    }

    fun updateCount(cardLocalId: String, itemId: String, delta: Int) {
        val current = itemsForCard(cardLocalId)
        if (current.isEmpty()) return
        _draftsByCard.value = _draftsByCard.value + (
            cardLocalId to current.map { item ->
                if (item.id != itemId || item.isSaving) item
                else {
                    val next = ((item.count.value ?: 1) + delta).coerceIn(1, RussianNumberParser.MAX_ALLOWED_COUNT)
                    item.copy(
                        count = item.count.copy(
                            value = next,
                            kind = VoiceCountKind.EXACT,
                            needsConfirmation = false,
                            reason = "",
                        ),
                        notReadyReason = if (item.matchedTaxon != null && !item.isAmbiguous) "" else item.notReadyReason,
                    )
                }
            }
        )
    }

    fun setCount(cardLocalId: String, itemId: String, value: Int) {
        val safe = value.coerceIn(1, RussianNumberParser.MAX_ALLOWED_COUNT)
        val current = itemsForCard(cardLocalId)
        if (current.isEmpty()) return
        _draftsByCard.value = _draftsByCard.value + (
            cardLocalId to current.map { item ->
                if (item.id != itemId || item.isSaving) item
                else item.copy(
                    count = VoiceCount(
                        value = safe,
                        kind = VoiceCountKind.EXACT,
                        raw = safe.toString(),
                        needsConfirmation = false,
                    ),
                    notReadyReason = if (item.matchedTaxon != null && !item.isAmbiguous) "" else item.notReadyReason,
                )
            }
        )
    }

    fun replaceTaxon(cardLocalId: String, itemId: String, taxon: TaxonEntity, existingCount: Int?) {
        val current = itemsForCard(cardLocalId)
        if (current.isEmpty()) return
        _draftsByCard.value = _draftsByCard.value + (
            cardLocalId to current.map { item ->
                if (item.id != itemId || item.isSaving) item
                else {
                    val countReady = item.count.isReadyToSave()
                    item.copy(
                        matchedTaxon = taxon,
                        taxonTier = VoiceConfidenceTier.HIGH,
                        tier = if (countReady) VoiceConfidenceTier.HIGH else VoiceConfidenceTier.MEDIUM,
                        isAmbiguous = false,
                        notReadyReason = if (countReady) "" else item.count.reason.ifBlank { "Уточните количество" },
                        existingCount = existingCount,
                    )
                }
            }
        )
    }

    fun removeItem(cardLocalId: String, itemId: String) {
        savingItemIds.remove(itemId)
        val remaining = itemsForCard(cardLocalId).filterNot { it.id == itemId }
        _draftsByCard.value = if (remaining.isEmpty()) {
            _draftsByCard.value - cardLocalId
        } else {
            _draftsByCard.value + (cardLocalId to remaining)
        }
    }

    fun setDuplicateResolution(cardLocalId: String, itemId: String, resolution: DuplicateResolution) {
        val current = itemsForCard(cardLocalId)
        if (current.isEmpty()) return
        _draftsByCard.value = _draftsByCard.value + (
            cardLocalId to current.map { item ->
                if (item.id != itemId || item.isSaving) item else item.copy(duplicateResolution = resolution)
            }
        )
    }

    fun findItem(cardLocalId: String, itemId: String): VoiceParsedItem? =
        itemsForCard(cardLocalId).firstOrNull { it.id == itemId }
}
