package by.devlab.cvs

import com.intellij.cvsSupport2.CvsVcs2
import com.intellij.cvsSupport2.config.CvsApplicationLevelConfiguration
import com.intellij.openapi.vcs.CachingCommittedChangesProvider
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.nio.charset.Charset
import java.nio.file.Files
import java.nio.file.Path

/**
 * Capability cvs-operations, requirement "Commit comments are decoded in the encoding they were written in": one
 * repository whose comments were written by clients with different encodings. The fixture's own `cvs` commits the
 * comments from files, so that the repository holds exactly these bytes, and nothing re-encodes them on the way.
 */
@TestApplication
class MessageEncodingTest {

    companion object {
        @JvmField
        @RegisterExtension
        val session = CvsTestSession()

        val WINDOWS_1251: Charset = Charset.forName("windows-1251")

        const val ENGLISH = "Hello from example.org"
        const val UTF8 = "Привет из UTF-8: ёЁ, щЩ, ъЪ"
        const val CP1251 = "Привет из windows-1251: ёЁ, щЩ, ъЪ"
        const val UTF8_LINES = "First line\nПривет\nlast line, строка №3"

        // The last line's bytes alone are also valid UTF-8 (D2 B0): only the whole comment tells the encoding.
        const val CP1251_LINES = "First line\nПривет\nТ° = 20"
    }

    private val project = projectFixture(tempPathFixture(), openAfterCreation = true)

    @Test
    @DisplayName("Comments in different encodings read correctly; UTF-8 comment whose bytes are also windows-1251 text")
    fun commentsInDifferentEncodingsReadCorrectly() {
        // Decoding and encoding again gives the same bytes: every byte of the comment is a windows-1251 character.
        val bytes = UTF8.toByteArray()
        assertArrayEquals(bytes, String(bytes, WINDOWS_1251).toByteArray(WINDOWS_1251))
        val file = committed("mixed", ENGLISH to Charsets.US_ASCII, UTF8 to Charsets.UTF_8, CP1251 to WINDOWS_1251)
        useCharset(WINDOWS_1251.name())

        assertEquals(listOf(CP1251, UTF8, ENGLISH), history(file, 3), "History")
        val changesets = session.changesets(project.get(), file.parent).map { it.comment.trimEnd() }
        assertEquals(setOf(CP1251, UTF8, ENGLISH), changesets.filterNot { it.startsWith("Initial ") }.toSet(), "Repository")
        val tooltips = tooltips(file)
        listOf(ENGLISH, UTF8, CP1251).forEachIndexed { index, comment ->
            assertTrue(comment in tooltips[index + 1], "Annotate tooltip of line ${index + 2}: ${tooltips[index + 1]}")
        }
    }

    @Test
    @DisplayName("Comment mixing English and Russian lines")
    fun commentMixingEnglishAndRussianLines() {
        val file = committed("lines", UTF8_LINES to Charsets.UTF_8, CP1251_LINES to WINDOWS_1251)
        useCharset(WINDOWS_1251.name())

        assertEquals(listOf(CP1251_LINES, UTF8_LINES), history(file, 2))
    }

    @Test
    @DisplayName("Windows-1251 comment with the Charset UTF-8")
    fun windows1251CommentWithTheCharsetUtf8() {
        val file = committed("utf8", UTF8 to Charsets.UTF_8, CP1251 to WINDOWS_1251, CP1251_LINES to WINDOWS_1251)
        val native = System.getProperty("native.encoding")
        System.setProperty("native.encoding", "Cp1251")
        try {
            for (charset in listOf("UTF-8", CvsApplicationLevelConfiguration.DEFAULT)) {
                useCharset(charset)
                assertEquals(listOf(CP1251_LINES, CP1251, UTF8), history(file, 3), "Charset $charset")
            }
        } finally {
            if (native == null) System.clearProperty("native.encoding") else System.setProperty("native.encoding", native)
        }
    }

    @Test
    @DisplayName("Cached comments are loaded again")
    fun cachedCommentsAreLoadedAgain() {
        // The IDE drops a changeset cache whose stored format version differs from the provider's.
        val provider = CvsVcs2.getInstance(project.get()).committedChangesProvider as CachingCommittedChangesProvider<*, *>
        assertNotEquals(3, provider.formatVersion)
    }

    /** Not `session.useEncoding`: the server must hand out the stored bytes, not re-encoded ones. */
    private fun useCharset(name: String) {
        CvsApplicationLevelConfiguration.getInstance().ENCODING = name
    }

    /** The comments of the newest [count] revisions of [file], newest first. */
    private fun history(file: Path, count: Int): List<String> =
        session.history(project.get(), file).take(count).map { it.message }

    private fun tooltips(file: Path): List<String> {
        val provider = checkNotNull(CvsVcs2.getInstance(project.get()).annotationProvider)
        val annotation = provider.annotate(checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file)))
        try {
            return (0 until annotation.lineCount).map { annotation.getToolTip(it).orEmpty() }
        } finally {
            annotation.dispose()
        }
    }

    /** `readme.txt` of a new [module], one more line and revision per comment, checked out through the plugin. */
    private fun committed(module: String, vararg comments: Pair<String, Charset>): Path {
        val seed = session.newDirectory("$module-seed")
        Files.write(seed.resolve("readme.txt"), "line 0\n".toByteArray())
        session.importModule("alice", seed, module)
        val direct = session.newDirectory("$module-direct")
        session.server.cvs("checkout", module, workingDirectory = direct)
        comments.forEachIndexed { index, (text, charset) ->
            val lines = (0..index + 1).joinToString("") { "line $it\n" }
            TestData.edit(direct.resolve("$module/readme.txt"), lines.toByteArray())
            val comment = Files.write(direct.resolve("comment.txt"), text.toByteArray(charset))
            session.server.cvs("commit", "-F", TestCvsServer.msysPath(comment), workingDirectory = direct.resolve(module))
        }
        val copy = session.checkout("alice", module, session.newDirectory("$module-copy"))
        session.mapToCvs(project.get(), copy)
        return copy.resolve("readme.txt")
    }
}
