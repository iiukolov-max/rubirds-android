import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import ru.rubirds.app.util.TextNormalize

class SearchPrefixS1Test {

    @Test
    fun s1_wordPrefixMatchesPositiveCases() {
        assertTrue(TextNormalize.matchScore("Большая синица", "Parus major", "бо си") > 0)
        assertTrue(TextNormalize.matchScore("Большая синица", "Parus major", "БО") > 0)
        assertTrue(TextNormalize.matchScore("Большая синица", "Parus major", "си") > 0)
        assertTrue(TextNormalize.matchScore("Большая синица", "Parus major", "б с") > 0)
        assertTrue(TextNormalize.matchScore("Большая синица", "Parus major", "си бо") > 0)
        assertTrue(TextNormalize.matchScore("Большая синица", "Parus major", "pa ma") > 0)
        assertTrue(TextNormalize.matchScore("Большая синица", "Parus major", "большая   синица") > 0)
        assertTrue(TextNormalize.matchScore("Чёрный дрозд", "Turdus merula", "черный") > 0)
        assertTrue(TextNormalize.matchScore("Пеночка-теньковка", "Phylloscopus collybita", "тен") > 0)
    }

    @Test
    fun s1_midWordSubstringsReturnZero() {
        assertEquals(0, TextNormalize.matchScore("Большая синица", "Parus major", "ца"))
        assertEquals(0, TextNormalize.matchScore("Большая синица", "Parus major", "ини"))
        assertEquals(0, TextNormalize.matchScore("Большая синица", "Parus major", "бо ца"))
        assertEquals(0, TextNormalize.matchScore("Большая синица", "Parus major", "jor"))
        assertEquals(0, TextNormalize.matchScore("Большая синица", "Parus major", "ар"))
    }
}
