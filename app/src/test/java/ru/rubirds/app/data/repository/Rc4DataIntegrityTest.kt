package ru.rubirds.app.data.repository

import org.junit.Assert.*
import org.junit.Test
import ru.rubirds.app.data.local.*
import ru.rubirds.app.data.remote.dto.RowMappingEntryDto
import ru.rubirds.app.data.remote.dto.ServerCardDto
import ru.rubirds.app.data.remote.dto.ServerObservationDto

class Rc4DataIntegrityTest {

    // -------------------------------------------------------------------------
    // BUG-22 / T38: Strict 1..N rowIndex validation in validateRowMapping
    // -------------------------------------------------------------------------

    @Test
    fun `T38 validateRowMapping rejects out-of-range rowIndex 999`() {
        val res = validateRowMapping(
            expectedClientRowIds = listOf("r1", "r2", "r3"),
            rowMapping = listOf(
                RowMappingEntryDto("r1", 1),
                RowMappingEntryDto("r2", 2),
                RowMappingEntryDto("r3", 999),
            ),
        )
        assertTrue(res.isFailure)
    }

    @Test
    fun `T38 validateRowMapping rejects duplicate rowIndex 1-1-3`() {
        val res = validateRowMapping(
            expectedClientRowIds = listOf("r1", "r2", "r3"),
            rowMapping = listOf(
                RowMappingEntryDto("r1", 1),
                RowMappingEntryDto("r2", 1),
                RowMappingEntryDto("r3", 3),
            ),
        )
        assertTrue(res.isFailure)
    }

    @Test
    fun `T38 validateRowMapping rejects zero rowIndex 0-2-3`() {
        val res = validateRowMapping(
            expectedClientRowIds = listOf("r1", "r2", "r3"),
            rowMapping = listOf(
                RowMappingEntryDto("r1", 0),
                RowMappingEntryDto("r2", 2),
                RowMappingEntryDto("r3", 3),
            ),
        )
        assertTrue(res.isFailure)
    }

    @Test
    fun `T38 validateRowMapping rejects unknown clientRowId`() {
        val res = validateRowMapping(
            expectedClientRowIds = listOf("r1", "r2"),
            rowMapping = listOf(
                RowMappingEntryDto("r1", 1),
                RowMappingEntryDto("r999", 2),
            ),
        )
        assertTrue(res.isFailure)
    }

    @Test
    fun `T38 validateRowMapping accepts valid 1-to-N permutation`() {
        val res = validateRowMapping(
            expectedClientRowIds = listOf("r1", "r2", "r3"),
            rowMapping = listOf(
                RowMappingEntryDto("r1", 3),
                RowMappingEntryDto("r2", 1),
                RowMappingEntryDto("r3", 2),
            ),
        )
        assertTrue(res.isSuccess)
        assertEquals(mapOf("r1" to 3, "r2" to 1, "r3" to 2), res.getOrThrow())
    }

    // -------------------------------------------------------------------------
    // BUG-20 / BUG-10: Explicit observation origin & rowIndexVersion
    // -------------------------------------------------------------------------

    @Test
    fun `BUG-20 isObservationLinkedToVersion requires SERVER_LINKED and exact matching serverVersion`() {
        val linked = ObservationEntity(
            localObsId = "o1",
            cardLocalId = "c1",
            sortOrder = 0,
            taxonCode = "100",
            ruName = "Ворона",
            latName = "Corvus cornix",
            serverRowIndex = 2,
            origin = ObservationOrigin.SERVER_LINKED.name,
            rowIndexVersion = "v5",
        )
        assertTrue(isObservationLinkedToVersion(linked, "v5"))
        assertFalse(isObservationLinkedToVersion(linked, "v6"))
        assertFalse(isObservationLinkedToVersion(linked, ""))
        assertFalse(isObservationLinkedToVersion(linked.copy(origin = ObservationOrigin.SERVER_UNRESOLVED.name), "v5"))
        assertFalse(isObservationLinkedToVersion(linked.copy(origin = ObservationOrigin.LOCAL_NEW.name), "v5"))
        assertFalse(isObservationLinkedToVersion(linked.copy(serverRowIndex = null), "v5"))
        assertFalse(isObservationLinkedToVersion(linked.copy(serverRowIndex = 0), "v5"))
    }

    @Test
    fun `BUG-20 matchObservationRowIndicesUniquely never fabricates rowIndex when remote rowIndex is null`() {
        val local = listOf(
            ObservationEntity(
                localObsId = "o1",
                cardLocalId = "c1",
                sortOrder = 0,
                taxonCode = "100",
                ruName = "Ворона",
                latName = "Corvus cornix",
                gps = "55.75, 37.61",
                timeStr = "08:00",
                origin = ObservationOrigin.SERVER_UNRESOLVED.name,
            ),
        )
        val remoteMissingIndex = listOf(
            ServerObservationDto(
                taxonCode = "100",
                ru = "Ворона",
                lat = "Corvus cornix",
                count = 1,
                gps = "55.75, 37.61",
                time = "08:00",
                rowIndex = null,
            ),
        )
        assertNull(matchObservationRowIndicesUniquely(local, remoteMissingIndex))

        val remoteValid = listOf(remoteMissingIndex[0].copy(rowIndex = 1))
        assertEquals(mapOf("o1" to 1), matchObservationRowIndicesUniquely(local, remoteValid))
    }

    @Test
    fun `BUG-22 validateServerObservationRowIndices enforces exact 1-to-N when required`() {
        val valid = listOf(
            ServerObservationDto(taxonCode = "1", ru = "A", lat = "A a", rowIndex = 1),
            ServerObservationDto(taxonCode = "2", ru = "B", lat = "B b", rowIndex = 2),
        )
        assertTrue(validateServerObservationRowIndices(valid, requireExplicitRowIndices = true))

        val gap = listOf(
            ServerObservationDto(taxonCode = "1", ru = "A", lat = "A a", rowIndex = 1),
            ServerObservationDto(taxonCode = "2", ru = "B", lat = "B b", rowIndex = 99),
        )
        assertFalse(validateServerObservationRowIndices(gap, requireExplicitRowIndices = true))
        assertFalse(validateServerObservationRowIndices(gap, requireExplicitRowIndices = false))

        val partial = listOf(
            ServerObservationDto(taxonCode = "1", ru = "A", lat = "A a", rowIndex = 1),
            ServerObservationDto(taxonCode = "2", ru = "B", lat = "B b", rowIndex = null),
        )
        assertFalse(validateServerObservationRowIndices(partial, requireExplicitRowIndices = false))

        val legacyNone = listOf(
            ServerObservationDto(taxonCode = "1", ru = "A", lat = "A a", rowIndex = null),
            ServerObservationDto(taxonCode = "2", ru = "B", lat = "B b", rowIndex = null),
        )
        assertTrue(validateServerObservationRowIndices(legacyNone, requireExplicitRowIndices = false))
        assertFalse(validateServerObservationRowIndices(legacyNone, requireExplicitRowIndices = true))
    }

    @Test
    fun `BUG-22 validateServerCardForRestore rejects missing rowIndex under rowMappingV1`() {
        val sc = ServerCardDto(
            id = "srv-1",
            number = "10",
            date = "2026-12-26T08:00:00",
            version = "v2",
            observations = listOf(
                ServerObservationDto(taxonCode = "100", ru = "Ворона", lat = "Corvus cornix", count = 1, rowIndex = null),
            ),
            track = emptyList(),
        )
        assertTrue(validateServerCardForRestore(sc, "srv-1", requireExplicitRowIndices = false).isSuccess)
        assertTrue(validateServerCardForRestore(sc, "srv-1", requireExplicitRowIndices = true).isFailure)
        val scWithIndex = sc.copy(
            observations = listOf(sc.observations!![0].copy(rowIndex = 1)),
        )
        assertTrue(validateServerCardForRestore(scWithIndex, "srv-1", requireExplicitRowIndices = true).isSuccess)
    }

    @Test
    fun `BUG-20 editable snapshot preserves origin and rowIndexVersion round-trip`() {
        val entity = ObservationEntity(
            localObsId = "obs-1",
            cardLocalId = "card-1",
            sortOrder = 0,
            taxonCode = "100",
            ruName = "Ворона",
            latName = "Corvus cornix",
            serverRowIndex = 3,
            origin = ObservationOrigin.SERVER_LINKED.name,
            rowIndexVersion = "v7",
        )
        val roundTrip = entity.toEditableSnapshot().toEntity("card-1")
        assertEquals(ObservationOrigin.SERVER_LINKED.name, roundTrip.origin)
        assertEquals("v7", roundTrip.rowIndexVersion)
        assertEquals(3, roundTrip.serverRowIndex)
    }

    @Test
    fun `MIGRATION_6_7_STATEMENTS adds origin and rowIndexVersion and isolates server rows`() {
        val sql = RuBirdsDatabase.MIGRATION_6_7_STATEMENTS.joinToString("\n")
        assertTrue(sql.contains("ADD COLUMN origin"))
        assertTrue(sql.contains("ADD COLUMN rowIndexVersion"))
        assertTrue(sql.contains("SERVER_UNRESOLVED"))
        assertTrue(sql.contains("LOCAL_NEW"))
    }
}
