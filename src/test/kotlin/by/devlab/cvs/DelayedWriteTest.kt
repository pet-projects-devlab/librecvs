package by.devlab.cvs

import by.devlab.cvs.branches.BranchFixtures
import by.devlab.cvs.branches.BranchSwitcher
import by.devlab.cvs.branches.SwitchTarget
import by.devlab.cvs.branches.TestPrompts
import by.devlab.cvs.changeset.FileUpdateSettings
import by.devlab.cvs.update.ChangesetCutoff
import com.intellij.cvsSupport2.CvsUpdateEnvironment
import com.intellij.cvsSupport2.actions.merge.CvsMergeProvider
import com.intellij.cvsSupport2.checkinProject.CvsCheckinEnvironment
import com.intellij.cvsSupport2.checkinProject.CvsRollbackEnvironment
import com.intellij.cvsSupport2.config.CvsConfiguration
import com.intellij.cvsSupport2.cvshandlers.CommandCvsHandler
import com.intellij.cvsSupport2.cvsstatuses.CvsLocalContentBaseline
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.command.WriteCommandAction
import com.intellij.openapi.fileEditor.FileDocumentManager
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.util.Ref
import com.intellij.openapi.vcs.VcsException
import com.intellij.openapi.vcs.changes.Change
import com.intellij.openapi.vcs.changes.ChangeListManagerImpl
import com.intellij.openapi.vcs.changes.CommitContext
import com.intellij.openapi.vcs.changes.CurrentContentRevision
import com.intellij.openapi.vcs.changes.VcsDirtyScopeManager
import com.intellij.openapi.vcs.update.UpdatedFiles
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.moduleFixture
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.vcsUtil.VcsUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.EnumSource
import org.junit.jupiter.params.provider.ValueSource
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.attribute.FileTime
import java.time.Instant
import java.util.concurrent.TimeUnit

/**
 * Capability cvs-operations, requirement "CVS operations work on the saved content". Each test saves an edit while the
 * IDE's background writer is held, so that the disk still has the old text, and runs the operation as the IDE calls it.
 * The project's module holds the working copy, because Local History keeps content only for files of a project.
 */
@TestApplication
class DelayedWriteTest {

    companion object {
        @JvmField
        @RegisterExtension
        val session = CvsTestSession()

        const val BASE = "one\ntwo\nthree\nfour\nfive\nsix\nseven\n"
        val EDIT = BASE.replace("one\n", "one, alice's edit\n")
        val OLDER = BASE.replace("one\n", "one, alice's older edit\n")
        val THEIRS = BASE.replace("seven\n", "seven, bob's change\n")
        val BOTH = EDIT.replace("seven\n", "seven, bob's change\n")
    }

    private val projectPath = tempPathFixture()
    private val project = projectFixture(projectPath, openAfterCreation = true)
    private val module = project.moduleFixture(projectPath, addPathToSourceRoot = true)

    @ParameterizedTest(name = "Commit of an edit still being written (an older edit on disk: {0})")
    @ValueSource(booleans = [false, true])
    fun commitOfAnEditStillBeingWritten(olderOnDisk: Boolean) {
        val name = "delayed-commit-$olderOnDisk"
        val file = checkedOut(name)
        if (olderOnDisk) {
            saveInEditor(file, OLDER)
            awaitWritten(file)
        }

        whileBeingWritten(file, onDisk = if (olderOnDisk) OLDER else BASE) {
            commit(file)?.let { throw it }
        }

        val fresh = session.checkout("bob", name, session.newDirectory("$name-check"))
        assertEquals(EDIT, text(fresh.resolve("page.txt")))
    }

    @ParameterizedTest(name = "Rollback of an edit still being written (from the server: {0})")
    @ValueSource(booleans = [false, true])
    fun rollbackOfAnEditStillBeingWritten(fromServer: Boolean) {
        val file = checkedOut("delayed-rollback-$fromServer")
        val path = VcsUtil.getFilePath(file.toFile(), false)

        whileBeingWritten(file) {
            if (fromServer) {
                val configuration = CvsConfiguration.getInstance(project.get())
                session.run(CommandCvsHandler.createRestoreFilesHandler(arrayOf(path), configuration), project.get())
            } else {
                val errors = mutableListOf<VcsException>()
                assertTrue(CvsRollbackEnvironment.restoreLocally(project.get(), path, errors), "restored from Local History")
                assertTrue(errors.isEmpty(), "rollback errors: ${errors.map { it.message }}")
            }
        }

        assertEquals(BASE, text(file))
    }

    /** The operations that bring bob's change into alice's file; for [SWITCH] and [MERGE] it is on a branch. */
    enum class Incoming { UPDATE, DATE, SWITCH, MERGE }

    @ParameterizedTest(name = "Update of a file still being written ({0})")
    @EnumSource
    fun updateOfAFileStillBeingWritten(incoming: Incoming) {
        val name = "delayed-${incoming.name.lowercase()}"
        val file = checkedOut(name)
        val branch = if (incoming == Incoming.SWITCH || incoming == Incoming.MERGE) "BR" else null
        if (branch != null) session.branch(name, branch)
        commitAsBob(name, branch)

        whileBeingWritten(file) {
            // The update step alone: a whole switch reloads the roots before it, which also writes the edit.
            val switcher = BranchSwitcher(project.get(), TestPrompts())
            when (incoming) {
                Incoming.UPDATE -> update(file.parent)
                Incoming.DATE -> switcher.update(file.parent, SwitchTarget.Date(ChangesetCutoff(Instant.now().plusSeconds(60))))
                Incoming.SWITCH -> switcher.update(file.parent, SwitchTarget.Branch("BR"))
                Incoming.MERGE -> {
                    val settings = FileUpdateSettings("BR", null, null, false)
                    val files = arrayOf(VcsUtil.getFilePath(file.toFile(), false))
                    session.run(CommandCvsHandler.createUpdateHandler(files, settings, project.get(), UpdatedFiles.create()), project.get())
                }
            }
        }

        assertEquals(BOTH, text(file))
        assertNotNull(change(file), "the file shows as modified")
    }

    @Test
    @DisplayName("Status over an accepted baseline while an edit is being written")
    fun statusOverAnAcceptedBaselineWhileAnEditIsBeingWritten() {
        val file = checkedOut("delayed-baseline")
        // The repository's content with another time: what the baseline accepts as unchanged.
        Files.setLastModifiedTime(file, FileTime.from(Instant.now().plusSeconds(60)))
        val baseline = CvsLocalContentBaseline.getInstance(project.get())
        baseline.rebuild(listOf(virtualFile(file).parent), EmptyProgressIndicator())
        assertTrue(baseline.isCurrentContentAccepted(virtualFile(file), session.revision(file)), "the baseline accepts the file")

        whileBeingWritten(file) {
            assertNotNull(change(file), "the file shows as modified")
        }
    }

    @Test
    @DisplayName("Merge dialog on a file still being written")
    fun mergeDialogOnAFileStillBeingWritten() {
        val file = checkedOut("delayed-merge-dialog")
        fun conflict(mine: String) = "<<<<<<< page.txt\n$mine\n=======\nbob's\n>>>>>>> 1.2\n"
        saveInEditor(file, conflict("alice's"))
        awaitWritten(file)
        val vf = virtualFile(file)

        whileBeingWritten(file, edit = conflict("alice's, corrected"), onDisk = conflict("alice's")) {
            val versions = CvsMergeProvider().loadRevisions(vf)
            assertEquals("alice's, corrected", String(versions.CURRENT).trim())
        }
    }

    @Test
    @DisplayName("Pending write fails")
    fun pendingWriteFails() {
        val name = "delayed-failure"
        val file = checkedOut(name)

        val error = try {
            whileBeingWritten(file, settle = false) {
                // Set behind the IDE's back, so that its write is refused.
                assertTrue(file.toFile().setWritable(false))
                commit(file)
            }
        } finally {
            file.toFile().setWritable(true)
        }

        assertNotNull(error, "the commit reports no error")
        assertTrue("head: 1.1\n" in session.server.cvs("rlog", "-h", "$name/page.txt").replace("\r", ""), "a new revision was committed")
    }

    /** `page.txt` of a new module [name], checked out as alice long enough ago for an edit to count as a change. */
    private fun checkedOut(name: String): Path {
        module.get()
        val seed = session.newDirectory("$name-seed")
        TestData.write(seed.resolve("page.txt"), BASE.toByteArray())
        session.importModule("alice", seed, name)
        val copy = session.checkout("alice", name, projectPath.get())
        session.mapToCvs(project.get(), copy)
        val file = copy.resolve("page.txt")
        // Read once, so that Local History has the base content.
        virtualFile(file).contentsToByteArray()
        // CVS takes times within 3 seconds for equal.
        val written = Files.getLastModifiedTime(file).toMillis()
        while (System.currentTimeMillis() < written + 4000) Thread.sleep(100)
        return file
    }

    private fun commitAsBob(name: String, branch: String?) {
        val copy = session.checkout("bob", name, session.newDirectory("$name-bob"), branch)
        session.mapToCvs(project.get(), copy)
        TestData.edit(copy.resolve("page.txt"), THEIRS.toByteArray())
        session.commit(project.get(), listOf(copy.resolve("page.txt")), "bob's change")
    }

    /**
     * Saves [edit] in [file] and runs [operation] while the disk still has [onDisk]; then lets the IDE write what is
     * still pending and, with [settle], reloads the file. The operation must not refresh the file before it starts, so it
     * calls the plugin's environments directly, not the helpers of [session] that do.
     */
    private fun <T> whileBeingWritten(
        file: Path, edit: String = EDIT, onDisk: String = BASE, settle: Boolean = true, operation: () -> T,
    ): T {
        val result = BranchFixtures.holdFileWrites().use {
            saveInEditor(file, edit)
            assertEquals(onDisk, text(file), "the edit is on disk already: nothing is being written")
            operation()
        }
        if (settle) awaitWritten(file)
        return result
    }

    /** Types [text] into [file] and saves all documents, as the IDE does before Commit, Rollback and Update. */
    private fun saveInEditor(file: Path, text: String) = ApplicationManager.getApplication().invokeAndWait {
        val documents = FileDocumentManager.getInstance()
        val document = documents.getDocument(LocalFileSystem.getInstance().findFileByNioFile(file)!!)!!
        WriteCommandAction.runWriteCommandAction(project.get()) { document.setText(text) }
        documents.saveAllDocuments()
    }

    /** Waits until the IDE's own thread wrote everything, then reloads [file]; a refresh alone would do the writing itself. */
    private fun awaitWritten(file: Path) {
        val fileSystem = LocalFileSystem.getInstance()
        val unfinished = fileSystem.javaClass.getMethod("hasUnfinishedTasks")
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
        while (unfinished.invoke(fileSystem) as Boolean) {
            check(System.nanoTime() < deadline) { "the IDE did not write the file" }
            Thread.sleep(20)
        }
        virtualFile(file)
    }

    private fun commit(file: Path): VcsException? {
        val change = Change(null, CurrentContentRevision(VcsUtil.getFilePath(file.toFile(), false)))
        return CvsCheckinEnvironment(project.get()).commit(listOf(change), "alice's edit", CommitContext(), mutableSetOf())
            ?.firstOrNull { !it.isWarning }
    }

    private fun update(root: Path) {
        val roots = arrayOf(VcsUtil.getFilePath(root.toFile(), true))
        CvsUpdateEnvironment(project.get()).updateDirectories(roots, UpdatedFiles.create(), EmptyProgressIndicator(), Ref())
            .exceptions.firstOrNull { !it.isWarning }?.let { throw it }
    }

    /** What the change list shows for [file] after an update of the list, without a reload from disk. */
    private fun change(file: Path): Change? {
        val vf = LocalFileSystem.getInstance().findFileByNioFile(file)!!
        VcsDirtyScopeManager.getInstance(project.get()).fileDirty(vf)
        return ChangeListManagerImpl.getInstanceImpl(project.get()).apply { waitForUpdate() }.getChange(vf)
    }

    private fun text(file: Path): String = TestData.text(file, Charsets.UTF_8)

    /** The VFS file of [file], reloaded from disk. */
    private fun virtualFile(file: Path): VirtualFile = BranchFixtures.virtualFile(file)
}
