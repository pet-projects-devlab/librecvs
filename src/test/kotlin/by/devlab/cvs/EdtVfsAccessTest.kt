package by.devlab.cvs

import by.devlab.cvs.branches.BranchFixtures.refreshed
import by.devlab.cvs.branches.BranchListService
import by.devlab.cvs.branches.BranchMerger
import by.devlab.cvs.branches.BranchSwitcher
import by.devlab.cvs.branches.SwitchTarget
import by.devlab.cvs.branches.TestPrompts
import com.intellij.cvsSupport2.CvsUpdateEnvironment
import com.intellij.cvsSupport2.CvsVcs2
import com.intellij.cvsSupport2.application.CvsEntriesManager
import com.intellij.cvsSupport2.cvsIgnore.UserDirIgnores
import com.intellij.cvsSupport2.cvsstatuses.CvsEntriesListener
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Ref
import com.intellij.openapi.vcs.AbstractVcsHelper
import com.intellij.openapi.vcs.changes.ChangeListManagerImpl
import com.intellij.openapi.vcs.impl.AbstractVcsHelperImpl
import com.intellij.openapi.vcs.merge.MergeDialogCustomizer
import com.intellij.openapi.vcs.merge.MergeProvider
import com.intellij.openapi.vcs.update.FileGroup
import com.intellij.openapi.vcs.update.UpdatedFiles
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.newvfs.NewVirtualFile
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.replaceService
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.vcsUtil.VcsUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.netbeans.lib.cvsclient.admin.Entry
import java.nio.file.Path
import java.util.Collections

/**
 * Capability cvs-operations, requirement "CVS operations do not look files up on the UI thread". The platform reports
 * slow operations on the UI thread only in an IDE with a UI, so the tests force its check on.
 */
@TestApplication
class EdtVfsAccessTest {

    companion object {
        @JvmField
        @RegisterExtension
        val session = CvsTestSession()

        /** Makes `SlowOperations` report also in a headless IDE; read on each check. */
        const val FORBID = "intellij.idea.forbid.slow.ops"
    }

    private val project = projectFixture(tempPathFixture(), openAfterCreation = true)

    @Test
    @DisplayName("User ignore patterns are read")
    fun userIgnorePatternsAreRead() {
        // Stands for ~/.cvsignore: a file on disk in a folder the IDE has not listed.
        val folder = session.newDirectory("edt-home")
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folder)
        val file = folder.resolve(".cvsignore")
        TestData.write(file, "*.junk\n".toByteArray())

        assertNoSlowOperations {
            val patterns = UserDirIgnores(file.toFile()).patterns
            assertTrue(patterns.single().doesMatch("a.junk"))
            await("the IDE knows the file, so that it notices edits") {
                LocalFileSystem.getInstance().findFileByNioFile(folder)!!.let { (it as NewVirtualFile).findChildIfCached(".cvsignore") } != null
            }
        }
    }

    @Test
    @DisplayName("Entry of a file the IDE has not loaded changes")
    fun entryOfAFileTheIdeHasNotLoadedChanges() {
        val copy = checkedOut("edt-entries")
        val root = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(copy)!!
        val dir = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(copy.resolve("dir"))!!
        val manager = CvsEntriesManager.getInstance()
        manager.cacheCvsAdminInfoIn(root)
        val told = Collections.synchronizedList(ArrayList<String>())
        val listener = object : CvsEntriesListener {
            override fun entriesChanged(parent: VirtualFile) = tell("in ${parent.name}")
            override fun entryChanged(file: VirtualFile) = tell(file.name)
            private fun tell(what: String) {
                told += if (ApplicationManager.getApplication().isDispatchThread) what else "$what off the UI thread"
            }
        }
        // On disk only: no refresh tells the IDE about these.
        val names = listOf("set1.txt", "removed.txt", "set2.txt")
        names.forEach { TestData.write(copy.resolve(it), "x\n".toByteArray()) }
        TestData.write(copy.resolve("dir/unloaded.txt"), "x\n".toByteArray())
        manager.addCvsEntriesListener(listener)
        try {
            assertNoSlowOperations {
                manager.setEntryForFile(root, Entry.createEntryForLine("/set1.txt/1.1/dummy//"))
                manager.removeEntryForFile(copy.toFile(), "removed.txt")
                manager.setEntryForFile(root, Entry.createEntryForLine("/set2.txt/1.1/dummy//"))
                manager.cacheCvsAdminInfoIn(dir)
                manager.clearCachedEntriesFor(dir)
                manager.setEntryForFile(root, Entry.createEntryForLine("/set1.txt/1.2/dummy//"))
                await("the listeners are told") { told.size >= 5 }
            }
        } finally {
            manager.removeCvsEntriesListener(listener)
        }
        assertEquals(listOf("set1.txt", "removed.txt", "set2.txt", "in dir", "set1.txt"), told)
    }

    @Test
    @DisplayName("Conflicts after an update open the merge dialog")
    fun conflictsAfterAnUpdateOpenTheMergeDialog() {
        val copy = checkedOut("edt-conflict")
        val roots = arrayOf(VcsUtil.getFilePath(copy.toFile(), true))
        val environment = CvsUpdateEnvironment(project.get())
        val updated = UpdatedFiles.create().also { environment.fillGroups(it) }
        val update = environment.updateDirectories(roots, updated, EmptyProgressIndicator(), Ref())
        // A conflict in a folder the IDE has not listed yet, put in place past the VFS.
        val folder = copy.resolve("late")
        val unseen = folder.resolve("two.txt")
        copy.resolve("dir").toFile().copyRecursively(folder.toFile())
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folder)
        assertTrue(unseen.toFile().setReadOnly())
        updated.getGroupById(FileGroup.MERGED_WITH_CONFLICT_ID)!!.add(unseen.toString(), CvsVcs2.getKey(), null)
        val shown = mutableListOf<Pair<String, Boolean>>()
        val disposable = Disposer.newDisposable()
        try {
            project.get().replaceService(AbstractVcsHelper::class.java, object : RecordingHelper(project.get()) {
                override fun shown(files: List<VirtualFile>) {
                    shown += files.map { it.name to it.isWritable }
                }
            }, disposable)

            assertNoSlowOperations { runInEdtAndWait { update.onRefreshFilesCompleted() } }
        } finally {
            Disposer.dispose(disposable)
        }
        assertEquals(listOf("two.txt" to true), shown, "files and whether they are writable")
    }

    @Test
    @DisplayName("Status after switch, merge and update")
    fun statusAfterSwitchMergeAndUpdate() {
        val p = project.get()
        val a = checkedOut("edt-status")
        session.branch("edt-status", "BR")
        val bob = session.checkout("bob", "edt-status", session.newDirectory("edt-status-bob"), tag = "BR")
        session.mapToCvs(p, bob)
        refreshed(p)
        BranchListService.getInstance(p).set(a, listOf("BR"), System.currentTimeMillis())
        TestData.edit(bob.resolve("one.txt"), "x\nfix\n".toByteArray())
        TestData.write(bob.resolve("dir/new.txt"), "n\n".toByteArray())
        session.add(p, bob.resolve("dir/new.txt"))
        session.commit(p, listOf("one.txt", "dir/new.txt").map(bob::resolve), "bob's change")
        session.removeAndCommit(p, bob.resolve("gone.txt"), "bob's removal")

        assertNoSlowOperations {
            assertTrue(BranchSwitcher(p, TestPrompts()).switch(SwitchTarget.Branch("BR"), listOf(a))!!.failed.isEmpty())
            assertEquals(emptySet<String>(), changed(a), "on the branch")
            assertTrue(BranchSwitcher(p, TestPrompts()).switch(SwitchTarget.Trunk, listOf(a))!!.failed.isEmpty())
            assertEquals(emptySet<String>(), changed(a), "back on the trunk")
            assertTrue(BranchMerger(p, TestPrompts()).merge(SwitchTarget.Branch("BR"), listOf(a))!!.failed.isEmpty())
            assertEquals(setOf("one.txt", "new.txt", "gone.txt"), changed(a), "after the merge")
            session.updateWith(p, a)
            assertEquals(setOf("one.txt", "new.txt", "gone.txt"), changed(a), "after the update")
        }
    }

    /** A new [module] with one.txt, gone.txt and dir/two.txt, checked out as alice and mapped to CVS. */
    private fun checkedOut(module: String): Path {
        session.useEncoding(Charsets.UTF_8)
        val seed = session.newDirectory("$module-seed")
        for (file in listOf("one.txt", "gone.txt", "dir/two.txt")) TestData.write(seed.resolve(file), "x\n".toByteArray())
        session.importModule("alice", seed, module)
        return session.checkout("alice", module, session.newDirectory("$module-a")).also { session.mapToCvs(project.get(), it) }
    }

    /** The names of the files below [root] the change list shows as changed, without a refresh from disk. */
    private fun changed(root: Path): Set<String> {
        val manager = ChangeListManagerImpl.getInstanceImpl(project.get()).apply { waitForUpdate() }
        return manager.getChangesIn(VcsUtil.getFilePath(root.toFile(), true))
            .map { (it.afterRevision ?: it.beforeRevision)!!.file.name }.toSet()
    }

    /** Runs [action], lets the UI thread finish what it queued and fails on a slow operation reported from the plugin. */
    private fun assertNoSlowOperations(action: () -> Unit) {
        val reported = Collections.synchronizedList(ArrayList<String>())
        val recorder = object : LoggedErrorProcessor() {
            override fun processError(category: String, message: String, details: Array<out String>, t: Throwable?): Set<Action> {
                if ("slow operation" !in message.lowercase()) return super.processError(category, message, details, t)
                val plugin = Throwable().stackTrace.filter {
                    (it.className.startsWith("com.intellij.cvsSupport2.") || it.className.startsWith("by.devlab.")) &&
                        !it.className.startsWith(EdtVfsAccessTest::class.java.name)
                }
                if (plugin.isNotEmpty()) reported += plugin.take(3).joinToString(" < ")
                return emptySet()
            }
        }
        System.setProperty(FORBID, "true")
        try {
            LoggedErrorProcessor.executeWith<Throwable>(recorder) {
                action()
                // What the plugin hands to the UI thread from a background thread arrives a moment later.
                repeat(10) {
                    ApplicationManager.getApplication().invokeAndWait { }
                    Thread.sleep(50)
                }
            }
        } finally {
            System.clearProperty(FORBID)
        }
        assertEquals(emptyList<String>(), reported.distinct(), "slow operations on the UI thread")
    }

    private fun await(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + 20_000_000_000
        while (!condition()) {
            check(System.nanoTime() < deadline) { "timed out: $what" }
            Thread.sleep(20)
        }
    }

    /** Records the files of the merge dialog instead of showing it. */
    private abstract class RecordingHelper(project: Project) : AbstractVcsHelperImpl(project) {
        abstract fun shown(files: List<VirtualFile>)

        override fun showMergeDialogWithResult(
            files: List<VirtualFile>, provider: MergeProvider, customizer: MergeDialogCustomizer,
        ): MergeDialogResult {
            shown(files)
            return object : MergeDialogResult {
                override fun getProcessedFiles(): List<VirtualFile> = emptyList()
                override fun shouldFinishMerge(): Boolean = false
            }
        }
    }
}
