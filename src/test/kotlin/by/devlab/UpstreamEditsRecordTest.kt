package by.devlab

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assumptions.assumeTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The record of upstream edits (README "Upstream edits"): every file that differs from the last squashed OpenCVS
 * import carries the `LibreCVS upstream-patch` marker (GUI Designer `.form` files excepted), so that an OpenCVS
 * update finds each edit and its reason in the file.
 */
class UpstreamEditsRecordTest {

    @Test
    @DisplayName("unmarked edited file fails the check")
    fun unmarkedEditedFileFailsTheCheck() {
        val problems = recordProblems(
            listOf("a/Marked.java", "a/Plain.java", "a/Panel.form"),
            mapOf("a/Marked.java" to "// $MARKER: why", "a/Plain.java" to "class Plain", "a/Panel.form" to "<form/>")::getValue,
        )

        assertEquals(listOf("a/Plain.java: no '$MARKER' marker"), problems)
    }

    @Test
    @DisplayName("complete record passes")
    fun completeRecordPasses() {
        val root = File(System.getProperty("user.dir"))
        assumeTrue(git(root, "rev-parse", "--git-dir") != null, "the sources are not a git checkout")
        val base = git(root, "log", "-1", "--format=%H", "--grep=^Squashed 'upstream/opencvs/'")?.trim().orEmpty()
        if (base.isEmpty()) {
            assumeTrue(git(root, "rev-parse", "--is-shallow-repository")?.trim() != "true", "shallow clone without the OpenCVS import")
            throw AssertionError("no \"Squashed 'upstream/opencvs/'\" commit in the history")
        }
        val files = git(root, "diff", "--name-only", base, "HEAD:upstream/opencvs")!!.lines().filter { it.isNotBlank() }

        val problems = recordProblems(files) { File(root, "upstream/opencvs/$it").readText() }

        assertEquals("", problems.joinToString("\n"), "${problems.size} of ${files.size} edited upstream files")
    }

    companion object {
        const val MARKER = "LibreCVS upstream-patch"

        /** One line per edited file that lacks the marker. */
        fun recordProblems(files: List<String>, contentOf: (String) -> String): List<String> =
            files.filter { !it.endsWith(".form") && MARKER !in contentOf(it) }.map { "$it: no '$MARKER' marker" }

        private fun git(dir: File, vararg args: String): String? {
            val process = try {
                ProcessBuilder(listOf("git", "-c", "core.quotePath=false") + args).directory(dir).redirectErrorStream(false).start()
            } catch (e: Exception) {
                return null
            }
            val output = process.inputStream.bufferedReader().readText()
            process.errorStream.readAllBytes()
            process.waitFor(60, TimeUnit.SECONDS)
            return if (process.exitValue() == 0) output else null
        }
    }
}
