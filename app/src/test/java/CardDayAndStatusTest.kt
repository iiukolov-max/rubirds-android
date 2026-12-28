import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.rubirds.app.data.local.CardEntity
import ru.rubirds.app.data.local.CardSyncState
import ru.rubirds.app.data.local.ObservationEntity
import ru.rubirds.app.data.repository.canContinueFieldInput
import ru.rubirds.app.data.repository.hasCardContentChanges
import ru.rubirds.app.data.repository.hasObservationContentChanges
import ru.rubirds.app.data.repository.isCardForToday
import java.time.LocalDate

class CardDayAndStatusTest {

    private fun sampleCard(
        dateIso: String = "2026-12-24T08:15:00",
        syncState: String = CardSyncState.DRAFT.name,
        deletionMark: Boolean = false,
    ) = CardEntity(
        localId = "c1",
        externalId = "EXT0000001",
        dateIso = dateIso,
        regionCode = "50",
        route = "Лес",
        comment = "Тест",
        routeLengthKm = 1.25,
        syncState = syncState,
        deletionMark = deletionMark,
    )

    private fun sampleObs() = ObservationEntity(
        localObsId = "o1",
        cardLocalId = "c1",
        sortOrder = 0,
        taxonCode = "35720",
        ruName = "Большая синица",
        latName = "Parus major",
        count = 2,
        note = "пела",
        gps = "55.755800, 37.617300",
        latitude = 55.7558,
        longitude = 37.6173,
        timeStr = "08:20",
    )

    @Test
    fun c2_oneCardPerCalendarDayBoundaryAndInvalidDates() {
        val today = LocalDate.of(2026, 12, 24)
        val tomorrow = LocalDate.of(2026, 12, 25)
        val newYear = LocalDate.of(2027, 1, 1)

        assertTrue(isCardForToday("2026-12-24T23:59:59", today))
        assertFalse(isCardForToday("2026-12-24T23:59:59", tomorrow))
        assertFalse(isCardForToday("2026-12-31T23:59:00", newYear))
        assertFalse(isCardForToday("2026-12-25T00:01:00", today)) // future date blocked
        assertFalse(isCardForToday("", today))
        assertFalse(isCardForToday("bad-date", today))

        assertTrue(canContinueFieldInput(sampleCard("2026-12-24T08:00:00", CardSyncState.DRAFT.name), today))
        assertFalse(canContinueFieldInput(sampleCard("2026-12-23T23:59:00", CardSyncState.DRAFT.name), today))
        assertFalse(canContinueFieldInput(sampleCard("2026-12-24T08:00:00", CardSyncState.SYNCED.name), today))
        assertFalse(canContinueFieldInput(sampleCard("2026-12-24T08:00:00", CardSyncState.DRAFT.name, deletionMark = true), today))
    }

    @Test
    fun c3_unchangedCardAndObservationProduceNoDiff() {
        val c1 = sampleCard(syncState = CardSyncState.SYNCED.name)
        val cSame = c1.copy(updatedLocallyAt = c1.updatedLocallyAt + 99999L, routeLengthKm = 1.25001)
        assertFalse(hasCardContentChanges(c1, cSame))
        assertTrue(hasCardContentChanges(c1, c1.copy(comment = "Изменено")))
        assertTrue(hasCardContentChanges(c1, c1.copy(regionCode = "77")))
        assertTrue(hasCardContentChanges(c1, c1.copy(hideGps = !c1.hideGps)))

        val o1 = sampleObs()
        val oSame = o1.copy(latitude = 55.7558004, longitude = 37.6173004)
        assertFalse(hasObservationContentChanges(o1, oSame))
        assertTrue(hasObservationContentChanges(o1, o1.copy(count = 3)))
        assertTrue(hasObservationContentChanges(o1, o1.copy(note = "другая")))
        assertTrue(hasObservationContentChanges(o1, o1.copy(latitude = 55.7568)))
    }
}
