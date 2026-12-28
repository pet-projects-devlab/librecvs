package by.devlab.cvs.errors

import by.devlab.cvs.branches.BranchReport
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test

/** Capability error-reporting, requirement "Joined texts have no doubled punctuation": the lines of a branch report. */
class JoinedTextsTest {

    @Test
    @DisplayName("Failures of several roots are joined")
    fun failuresOfSeveralRootsAreJoined() {
        assertEquals("Failed: a: The server refused; b: Repeat it.", report(failed = listOf("a" to "The server refused.", "b" to "Repeat it.")))
        assertEquals("Failed: a: Wait; b: no period", report(failed = listOf("a" to "Wait... ", "b" to "no period")), "several periods")
        assertEquals("Failed: a: Repeat it.", report(failed = listOf("a" to "Repeat it.")), "a single failure keeps its text")
    }

    @Test
    @DisplayName("Skipped and cancelled roots are joined")
    fun skippedAndCancelledRootsAreJoined() {
        val texts = listOf("a" to "One.", "b" to "Two.")

        assertEquals("Cancelled: a: One; b: Two.\nSkipped: a: One; b: Two.", report(skipped = texts, cancelled = texts))
    }

    private fun report(
        failed: List<Pair<String, String>> = emptyList(),
        skipped: List<Pair<String, String>> = emptyList(),
        cancelled: List<Pair<String, String>> = emptyList(),
    ): String = BranchReport("Switch", emptyList(), skipped, emptyList(), failed, cancelled = cancelled).text()
}
