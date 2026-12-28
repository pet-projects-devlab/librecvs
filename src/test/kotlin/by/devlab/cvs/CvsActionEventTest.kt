package by.devlab.cvs

import com.intellij.cvsSupport2.CvsVcs2
import com.intellij.cvsSupport2.actions.AddFileOrDirectoryAction
import com.intellij.cvsSupport2.actions.IgnoreFileAction
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.vcs.VcsShowConfirmationOption
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.runInEdtAndWait
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.nio.file.Path
import kotlin.io.path.exists

/**
 * Capability cvs-operations, requirement "CVS actions act on the files selected in the IDE": the CVS Add action, run
 * through an action event the way a menu runs it, adds the file the event's data selects, and CVS Ignore ignores it
 * (requirement "CVS actions are available for the selected files"), against the throwaway server.
 */
@TestApplication
class CvsActionEventTest {

    companion object {
        @JvmField
        @RegisterExtension
        val session = CvsTestSession()
    }

    private val project = projectFixture(tempPathFixture(), openAfterCreation = true)

    @Test
    @DisplayName("Add from the menu adds the selected file")
    fun addFromTheMenuAddsTheSelectedFile() {
        val copy = workingCopyWithNewFile("menuadd")

        perform(AddFileOrDirectoryAction(), copy.resolve("new.txt")) { "/new.txt/" in entries(copy) }

        assertTrue("/new.txt/" in entries(copy), "new.txt was not added: ${entries(copy)}")
    }

    @Test
    @DisplayName("Ignore writes and adds the ignore file")
    fun ignoreWritesAndAddsTheIgnoreFile() {
        val copy = workingCopyWithNewFile("menuignore")

        // An error the IDE would show fails the test: the test framework rethrows logged errors.
        perform(IgnoreFileAction(), copy.resolve("new.txt")) { "/.cvsignore/" in entries(copy) }

        assertTrue(copy.resolve(".cvsignore").exists(), "no .cvsignore")
        assertEquals("new.txt", TestData.text(copy.resolve(".cvsignore"), Charsets.UTF_8).trim())
        assertTrue("/.cvsignore/" in entries(copy), ".cvsignore was not added: ${entries(copy)}")
    }

    private fun entries(copy: Path): String = TestData.text(copy.resolve("CVS").resolve("Entries"), Charsets.UTF_8)

    /** A mapped working copy of a new [module] with the unversioned file new.txt. */
    private fun workingCopyWithNewFile(module: String): Path {
        val seed = session.newDirectory("$module-seed")
        TestData.write(seed.resolve("a.txt"), "a\n".toByteArray())
        session.importModule("alice", seed, module)
        return session.checkout("alice", module, session.newDirectory("$module-a")).also { session.mapToCvs(project.get(), it) }
    }

    /** Performs [action] on [file] through an action event and waits up to 20 s until [done]. */
    private fun perform(action: AnAction, file: Path, done: () -> Boolean) {
        val vcs = CvsVcs2.getInstance(project.get())
        val addOptions = vcs.addOptions
        val confirmation = vcs.addConfirmation
        val (previousOptions, previousConfirmation) = addOptions.value to confirmation.value
        // Add without the options dialog, which a headless test cannot answer, and keep the automatic add from
        // adding the new file before the action does.
        addOptions.value = false
        confirmation.value = VcsShowConfirmationOption.Value.DO_NOTHING_SILENTLY
        try {
            TestData.write(file, "new\n".toByteArray())
            val selected = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file)!!
            // The selection as a project view gives it; the platform's data rules derive the VCS keys from it.
            val data = SimpleDataContext.builder()
                .add(CommonDataKeys.PROJECT, project.get())
                .add(CommonDataKeys.VIRTUAL_FILE_ARRAY, arrayOf(selected))
                .build()
            runInEdtAndWait {
                action.actionPerformed(TestActionEvent.createTestEvent(action, data))
                val deadline = System.nanoTime() + 20_000_000_000
                PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
                while (!done() && System.nanoTime() < deadline) {
                    Thread.sleep(50)
                    PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
                }
            }
        } finally {
            addOptions.value = previousOptions
            confirmation.value = previousConfirmation
        }
    }
}
