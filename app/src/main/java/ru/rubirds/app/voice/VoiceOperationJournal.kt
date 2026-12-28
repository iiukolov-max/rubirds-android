package ru.rubirds.app.voice

/**
 * Pure-Kotlin operation journal supporting grouped batch undo per voice phrase.
 *
 * Only confirmed successful writes should be recorded here (from Android Speech, Vosk,
 * manual draft commit, voice clarification, increment, and replace commands).
 */
class VoiceOperationJournal(private val maxEntries: Int = 100) {
    private val records = ArrayDeque<VoiceOperationRecord>()

    fun record(entry: VoiceOperationRecord) {
        records.addLast(entry)
        while (records.size > maxEntries) records.removeFirst()
    }

    fun allRecords(): List<VoiceOperationRecord> = records.toList()

    fun latestRecordForCard(cardLocalId: String): VoiceOperationRecord? =
        records.lastOrNull { it.cardLocalId == cardLocalId }

    fun latestBatchForCard(cardLocalId: String): List<VoiceOperationRecord> {
        val last = latestRecordForCard(cardLocalId) ?: return emptyList()
        return records.filter { it.cardLocalId == cardLocalId && it.batchId == last.batchId }
    }

    /**
     * Pops the latest batch for [cardLocalId] and returns its operations in reverse chronological order
     * so callers can undo multi-species phrases safely without touching unrelated manual edits.
     */
    fun popLatestBatchForCard(cardLocalId: String): List<VoiceOperationRecord> {
        val last = latestRecordForCard(cardLocalId) ?: return emptyList()
        val targetBatchId = last.batchId
        val popped = mutableListOf<VoiceOperationRecord>()
        val kept = ArrayDeque<VoiceOperationRecord>(records.size)
        for (r in records) {
            if (r.cardLocalId == cardLocalId && r.batchId == targetBatchId) {
                popped.add(r)
            } else {
                kept.addLast(r)
            }
        }
        records.clear()
        records.addAll(kept)
        return popped.asReversed()
    }

    fun clear() = records.clear()
}
