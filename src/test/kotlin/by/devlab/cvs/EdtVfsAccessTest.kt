package by.devlab.cvs

import by.devlab.cvs.branches.BranchFixtures.refreshed
import by.devlab.cvs.branches.BranchListService
import by.devlab.cvs.branches.BranchMerger
import by.devlab.cvs.branches.BranchSwitcher
import by.devlab.cvs.branches.SwitchTarget
import by.devlab.cvs.branches.TestPrompts
import com.intellij.cvsSupport2.CvsUpdateEnvironment
import com.intellij.cvsSupport2.CvsVcs2
import com.intellij.cvsSupport2.actions.AddFileOrDirectoryAction
import com.intellij.cvsSupport2.actions.IgnoreFileAction
import com.intellij.cvsSupport2.actions.ImportAction
import com.intellij.cvsSupport2.actions.MigrateCvsRootAction
import com.intellij.cvsSupport2.actions.RemoveLocallyFileOrDirectoryAction
import com.intellij.cvsSupport2.actions.cvsContext.CvsContextAdapter
import com.intellij.cvsSupport2.application.CvsEntriesManager
import com.intellij.cvsSupport2.config.CvsApplicationLevelConfiguration
import com.intellij.cvsSupport2.config.ImportConfiguration
import com.intellij.cvsSupport2.cvsBrowser.CheckoutHelper
import com.intellij.cvsSupport2.cvsExecution.CvsOperationExecutor
import com.intellij.cvsSupport2.cvsIgnore.UserDirIgnores
import com.intellij.cvsSupport2.cvshandlers.CommandCvsHandler
import com.intellij.cvsSupport2.cvshandlers.CvsHandler
import com.intellij.cvsSupport2.cvsoperations.cvsAdd.ui.AddOneFileOptionsDialog
import com.intellij.cvsSupport2.cvsoperations.cvsEdit.EditorInfo
import com.intellij.cvsSupport2.cvsoperations.cvsEdit.ui.EditorsPanel
import com.intellij.cvsSupport2.cvsoperations.cvsImport.ImportDetails
import com.intellij.cvsSupport2.cvsoperations.cvsTagOrBranch.TagsHelper
import com.intellij.cvsSupport2.cvsoperations.cvsTagOrBranch.TagsProviderOnVirtualFiles
import com.intellij.cvsSupport2.cvsoperations.cvsTagOrBranch.ui.SelectTagDialog
import com.intellij.cvsSupport2.cvsstatuses.CvsEntriesListener
import com.intellij.cvsSupport2.keywordSubstitution.KeywordSubstitutionWrapper
import com.intellij.cvsSupport2.ui.MigrateRootDialog
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataContext
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.actionSystem.impl.Utils
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.application.ReadAction
import com.intellij.openapi.fileChooser.FileChooserDescriptor
import com.intellij.openapi.fileChooser.FileChooserDialog
import com.intellij.openapi.fileChooser.FileChooserFactory
import com.intellij.openapi.fileChooser.impl.FileChooserFactoryImpl
import com.intellij.openapi.fileEditor.OpenFileDescriptor
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.project.Project
import com.intellij.openapi.ui.DialogWrapper
import com.intellij.openapi.ui.DialogWrapperPeer
import com.intellij.openapi.ui.DialogWrapperPeerFactory
import com.intellij.openapi.ui.impl.DialogWrapperPeerFactoryImpl
import com.intellij.openapi.ui.impl.DialogWrapperPeerImpl
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.Ref
import com.intellij.openapi.vcs.AbstractVcsHelper
import com.intellij.openapi.vcs.FilePath
import com.intellij.openapi.vcs.FileStatus
import com.intellij.openapi.vcs.FileStatusManager
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.vcs.VcsShowConfirmationOption
import com.intellij.openapi.vcs.changes.ChangeListManagerImpl
import com.intellij.openapi.vcs.impl.AbstractVcsHelperImpl
import com.intellij.openapi.vcs.merge.MergeDialogCustomizer
import com.intellij.openapi.vcs.merge.MergeProvider
import com.intellij.openapi.vcs.update.FileGroup
import com.intellij.openapi.vcs.update.UpdatedFiles
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtil
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.openapi.vfs.VirtualFileManager
import com.intellij.openapi.vfs.newvfs.BulkFileListener
import com.intellij.openapi.vfs.newvfs.NewVirtualFile
import com.intellij.openapi.vfs.newvfs.events.VFileEvent
import com.intellij.testFramework.LoggedErrorProcessor
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.replaceService
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.ui.UiInterceptors
import com.intellij.ui.awt.RelativePoint
import com.intellij.ui.table.TableView
import com.intellij.util.ui.UIUtil
import com.intellij.vcsUtil.VcsUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import org.netbeans.lib.cvsclient.admin.Entry
import org.netbeans.lib.cvsclient.util.IIgnoreFileFilter
import java.awt.Component
import java.nio.file.Path
import java.util.Collections
import javax.swing.JComboBox
import javax.swing.JComponent
import javax.swing.JPanel
import kotlin.io.path.exists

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

    @Test
    @DisplayName("Ignore offers to add the ignore file")
    fun ignoreOffersToAddTheIgnoreFile() {
        val copy = checkedOut("edt-ignore")
        val file = copy.resolve("dir/new.junk")

        val offers = performWithDialog(IgnoreFileAction(), file, "x\n".toByteArray(), ".cvsignore")

        assertEquals(listOf(KeywordSubstitutionWrapper.KEYWORD_EXPANSION), offers)
        assertTrue(copy.resolve("dir/.cvsignore").let { TestData.text(it, Charsets.UTF_8).trim() == "new.junk" })
        ChangeListManagerImpl.getInstanceImpl(project.get()).waitForUpdate()
        val ignored = LocalFileSystem.getInstance().findFileByNioFile(file)!!
        assertEquals(FileStatus.IGNORED, FileStatusManager.getInstance(project.get()).getStatus(ignored))

        // The ignore file is versioned now: the next file goes into it, and there is nothing to offer.
        val again = performWithDialog(IgnoreFileAction(), copy.resolve("dir/other.junk"), "x\n".toByteArray(), ".cvsignore")
        assertEquals(emptyList<Any?>(), again)
        assertEquals(listOf("new.junk", "other.junk"), TestData.text(copy.resolve("dir/.cvsignore"), Charsets.UTF_8).trim().lines())

        // Not mapped, so no status update lists the folder first: the IDE does not know whether it has a .cvsignore.
        val unlisted = session.checkout("alice", "edt-ignore", session.newDirectory("edt-ignore-b"))
        performWithDialog(IgnoreFileAction(), unlisted.resolve("dir/new.junk"), "x\n".toByteArray(), ".cvsignore")
    }

    @Test
    @DisplayName("Add dialog proposes the keyword substitution")
    fun addDialogProposesTheKeywordSubstitution() {
        val copy = checkedOut("edt-add")
        val binary = copy.resolve("dir/image.qqq")
        val text = copy.resolve("dir/notes.qqq2")

        val forBinary = performWithDialog(AddFileOrDirectoryAction(), binary, ByteArray(64) { (it % 7).toByte() }, "image.qqq")
        val forText = performWithDialog(
            AddFileOrDirectoryAction(), text, "text\n".toByteArray(), "notes.qqq2", KeywordSubstitutionWrapper.NO_SUBSTITUTION,
        )

        assertEquals(listOf(KeywordSubstitutionWrapper.BINARY), forBinary)
        assertEquals("-kb", session.keywordSubstitution(binary))
        assertEquals(listOf(KeywordSubstitutionWrapper.KEYWORD_EXPANSION), forText)
        assertEquals("-ko", session.keywordSubstitution(text), "the choice of the dialog")
    }

    @Test
    @DisplayName("Checkout after an import maps the imported folder")
    fun checkoutAfterAnImportMapsTheImportedFolder() {
        val p = project.get()
        session.useEncoding(Charsets.UTF_8)
        val base = Path.of(p.basePath!!)
        val folder = base.resolve("edt-import")
        TestData.write(folder.resolve("one.txt"), "x\n".toByteArray())
        val late = folder.resolve("late.txt")
        val details = ImportDetails(
            folder.toFile(), "vendor", "start", "import", "edt-import", session.environment("alice"), emptyList(),
            IIgnoreFileFilter { _, _ -> false },
        )
        session.run(CommandCvsHandler.createImportHandler(details))
        // A listed folder, as an open project has it: a new file in it is found only by a refresh.
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(folder)!!.children
        val configuration = ImportConfiguration.getInstance()
        val checkout = configuration.CHECKOUT_AFTER_IMPORT
        configuration.CHECKOUT_AFTER_IMPORT = true
        val action = ImportAction()
        // The wizard, which a headless test cannot show, sets the details.
        ImportAction::class.java.getDeclaredField("myImportDetails").apply { isAccessible = true }.set(action, details)
        val finished = ImportAction::class.java.declaredMethods.single { it.name == "onActionPerformed" }.apply { isAccessible = true }
        val context = object : CvsContextAdapter() {
            /** Asked for by the finished checkout before it refreshes the folder: leaves a file there only that refresh finds. */
            override fun getProject(): Project {
                val checkoutFinished = Throwable().stackTrace.any {
                    it.className.startsWith(ImportAction::class.java.name + "$") && it.methodName == "onActionPerformed"
                }
                if (checkoutFinished && !late.exists()) {
                    TestData.write(late, "x\n".toByteArray())
                    VfsUtil.markDirty(false, false, LocalFileSystem.getInstance().findFileByNioFile(folder)!!)
                }
                return p
            }
        }
        try {
            assertNoSlowOperations {
                runInEdtAndWait { finished.invoke(action, context, null, true, CvsHandler.NULL) }
                await("the folder is mapped to CVS") {
                    ProjectLevelVcsManager.getInstance(p).getDirectoryMappings().any { it.directory.endsWith("/edt-import") && it.vcs == "CVS" }
                }
            }
        } finally {
            configuration.CHECKOUT_AFTER_IMPORT = checkout
        }
        assertNotNull((LocalFileSystem.getInstance().findFileByNioFile(folder) as NewVirtualFile).findChildIfCached("late.txt"), "refreshed")
        assertEquals("1.1.1.1", session.revision(folder.resolve("one.txt")))
    }

    @Test
    @DisplayName("Migrate CVS root reaches a folder the IDE does not know")
    fun migrateCvsRootReachesAFolderTheIdeDoesNotKnow() {
        val copy = checkedOut("edt-migrate", mapped = false)
        // A mapping turns the entries cache on, which must notice the new root.
        session.mapToCvs(project.get(), copy.resolve("dir"))
        unknownFolder(copy)
        val selected = LocalFileSystem.getInstance().findFileByNioFile(copy)!!
        // The entries cache loads the CVS folders it has read after the next refresh; here at once.
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(copy.resolve("CVS/Root"))
        val manager = CvsEntriesManager.getInstance()
        assertEquals(session.server.cvsRoot("alice"), manager.getCvsConnectionSettingsFor(selected).cvsRootAsString)
        val target = session.environment("bob")
        val configurations = CvsApplicationLevelConfiguration.getInstance()
        val previous = configurations.CONFIGURATIONS
        configurations.CONFIGURATIONS = mutableListOf(target)
        val action = MigrateCvsRootAction()
        val data = SimpleDataContext.builder()
            .add(CommonDataKeys.PROJECT, project.get())
            .add(CommonDataKeys.VIRTUAL_FILE, selected)
            .add(CommonDataKeys.VIRTUAL_FILE_ARRAY, arrayOf(selected))
            .build()
        try {
            confirming(MigrateRootDialog::class.java) {
                assertNoSlowOperations {
                    runInEdtAndWait { action.actionPerformed(TestActionEvent.createTestEvent(action, data)) }
                    await("the IDE takes the new root") {
                        manager.getCvsConnectionSettingsFor(selected).cvsRootAsString == target.cvsRootAsString
                    }
                    await("the IDE knows the new folder") { (selected as NewVirtualFile).findChildIfCached("late") != null }
                }
            }
        } finally {
            configurations.CONFIGURATIONS = previous
        }
        for (folder in listOf("", "dir/", "late/")) {
            assertEquals(target.cvsRootAsString, TestData.text(copy.resolve("${folder}CVS/Root"), Charsets.UTF_8).trim(), folder)
        }
    }

    @Test
    @DisplayName("Remove schedules a file of a folder the IDE has not listed")
    fun removeSchedulesAFileOfAFolderTheIdeHasNotListed() {
        // Mapped for its entries only: a mapping of the whole copy would make the IDE list the folder.
        val copy = checkedOut("edt-remove", mapped = false)
        session.mapToCvs(project.get(), copy.resolve("dir"))
        val file = unlistedFolder(copy).resolve("two.txt")
        assertTrue(file.toFile().delete())
        val context = object : CvsContextAdapter() {
            override fun getProject(): Project = this@EdtVfsAccessTest.project.get()
            override fun getDeletedFileNames(): Collection<String> = listOf(file.toString())
        }
        val confirmation = CvsVcs2.getInstance(project.get()).removeConfirmation
        val previous = confirmation.value
        confirmation.value = VcsShowConfirmationOption.Value.SHOW_CONFIRMATION
        val offered = mutableListOf<String>()
        val disposable = Disposer.newDisposable()
        try {
            project.get().replaceService(AbstractVcsHelper::class.java, object : AbstractVcsHelperImpl(project.get()) {
                override fun selectFilePathsToProcess(
                    files: List<FilePath>, title: String?, prompt: String?, singleFileTitle: String?, singleFilePromptTemplate: String?,
                    confirmationOption: VcsShowConfirmationOption, okActionName: String?, cancelActionName: String?,
                ): Collection<FilePath> = files.also { offered += it.map(FilePath::getName) }
            }, disposable)
            CvsOperationExecutor.forcePathForTests(CvsOperationExecutor.ExecutionPath.SYNCHRONOUS, disposable)
            assertNoSlowOperations {
                runInEdtAndWait { RemoveLocallyFileOrDirectoryAction.createAutomaticallyAction().setAutoSave(false).actionPerformed(context) }
                await("the removal is scheduled") {
                    "/two.txt/-1.1.1.1/" in TestData.text(file.resolveSibling("CVS/Entries"), Charsets.UTF_8)
                }
            }
        } finally {
            Disposer.dispose(disposable)
            confirmation.value = previous
        }
        assertEquals(listOf("two.txt"), offered)
    }

    @Test
    @DisplayName("Checkout proposes the last folder")
    fun checkoutProposesTheLastFolder() {
        val last = session.newDirectory("edt-checkout").resolve("projects/last").also { it.toFile().mkdirs() }
        val proposed = mutableListOf<String?>()
        val disposable = Disposer.newDisposable()
        try {
            ApplicationManager.getApplication().replaceService(FileChooserFactory::class.java, object : FileChooserFactoryImpl() {
                override fun createFileChooser(descriptor: FileChooserDescriptor, project: Project?, parent: Component?) =
                    object : FileChooserDialog {
                        override fun choose(project: Project?, vararg toSelect: VirtualFile?): Array<VirtualFile> {
                            proposed += toSelect.firstOrNull()?.path
                            return toSelect.filterNotNull().toTypedArray()
                        }
                    }
            }, disposable)
            val helper = CheckoutHelper(session.environment("alice"), JPanel())
            assertNoSlowOperations {
                runInEdtAndWait {
                    assertEquals("last", helper.chooseCheckoutLocation(last.toString())?.name)
                    assertNull(helper.chooseCheckoutLocation(last.resolve("missing").toString()))
                }
            }
        } finally {
            Disposer.dispose(disposable)
        }
        assertEquals(listOf(last.toString().replace('\\', '/'), null), proposed)
    }

    @Test
    @DisplayName("Editors list opens the file")
    fun editorsListOpensTheFile() {
        val copy = checkedOut("edt-editors", mapped = false)
        val folder = unlistedFolder(copy)
        val editor = EditorInfo.createOn("dir/two.txt\talice\tTue Dec 29 10:00:00 2026 GMT\thost\t$folder")!!
        val opened = mutableListOf<String?>()
        lateinit var table: TableView<*>
        assertNoSlowOperations {
            val context = Ref<DataContext>()
            runInEdtAndWait {
                val panel = EditorsPanel(project.get(), listOf(editor))
                table = UIUtil.findComponentOfType(panel, TableView::class.java)!!
                table.setRowSelectionInterval(0, 0)
                // As a double click takes it; the file is asked for in the background.
                context.set(Utils.createAsyncDataContext(table))
            }
            opened += ReadAction.compute<String?, RuntimeException> { target(context.get()) }
        }
        assertEquals(listOf<String?>("two.txt"), opened)
        assertNoSlowOperations {
            await("the file is loaded") {
                LocalFileSystem.getInstance().findFileByNioFile(folder)?.let { (it as NewVirtualFile).findChildIfCached("two.txt") } != null
            }
            // The Enter key asks for it on the UI thread.
            runInEdtAndWait { opened += target(Utils.createAsyncDataContext(table)) }
        }
        assertEquals(listOf("two.txt", "two.txt"), opened)

        // Enter right after the list appears, with the file possibly not loaded yet: slower, but the file still opens.
        val unloaded = unlistedFolder(checkedOut("edt-editors-enter", mapped = false)).resolve("two.txt")
        val other = EditorInfo.createOn("two.txt\talice\tTue Dec 29 10:00:00 2026 GMT\thost\t${unloaded.parent}")!!
        runInEdtAndWait {
            table = UIUtil.findComponentOfType(EditorsPanel(project.get(), listOf(other)), TableView::class.java)!!
            table.setRowSelectionInterval(0, 0)
            assertEquals("two.txt", target(Utils.createAsyncDataContext(table)))
        }
    }

    @Test
    @DisplayName("Tag chooser lists the tags of one file")
    fun tagChooserListsTheTagsOfOneFile() {
        val copy = checkedOut("edt-tags", mapped = false)
        session.branch("edt-tags", "BR")
        val file = VcsUtil.getFilePath(unknownFolder(copy).resolve("two.txt").toFile(), false)
        val disposable = Disposer.newDisposable()
        var chosen: String? = null
        try {
            CvsOperationExecutor.forcePathForTests(CvsOperationExecutor.ExecutionPath.SYNCHRONOUS, disposable)
            confirming(SelectTagDialog::class.java) {
                assertNoSlowOperations {
                    runInEdtAndWait { chosen = TagsHelper.chooseBranch(TagsProviderOnVirtualFiles(listOf(file)), project.get()) }
                }
            }
        } finally {
            Disposer.dispose(disposable)
        }
        assertEquals("BR", chosen)
    }

    /** A copy of dir in [copy], made past the VFS after the IDE has listed [copy]: only a refresh finds it. */
    private fun unknownFolder(copy: Path): Path {
        LocalFileSystem.getInstance().refreshAndFindFileByNioFile(copy)!!.children
        return copy.resolve("late").also { copy.resolve("dir").toFile().copyRecursively(it.toFile()) }
    }

    /** The [unknownFolder] of [copy] after the IDE has found it, but not its files. */
    private fun unlistedFolder(copy: Path): Path =
        unknownFolder(copy).also { LocalFileSystem.getInstance().refreshAndFindFileByNioFile(it) }

    /** The name of the file the data [context] navigates to. */
    private fun target(context: DataContext): String? =
        (context.getData(CommonDataKeys.NAVIGATABLE_ARRAY)?.single() as OpenFileDescriptor?)?.file?.name

    /** Runs [action] with every [dialog] answered with OK. */
    private fun <T : DialogWrapper> confirming(dialog: Class<T>, action: () -> Unit) {
        val disposable = Disposer.newDisposable()
        try {
            ApplicationManager.getApplication().replaceService(DialogWrapperPeerFactory::class.java, ModalPeers(), disposable)
            UiInterceptors.registerPersistent(disposable, object : UiInterceptors.PersistentUiInterceptor<T>(dialog) {
                override fun shouldIntercept(component: T) = true
                override fun doIntercept(component: T, point: RelativePoint?) = component.close(DialogWrapper.OK_EXIT_CODE)
            })
            action()
        } finally {
            Disposer.dispose(disposable)
        }
    }

    /**
     * Writes [content] to the new [file], runs [action] on it with the add dialogs on and waits until [added] has a CVS
     * entry. Every add dialog is confirmed, after choosing [choice] if given; returns what each proposed. Fails on a slow
     * operation.
     */
    private fun performWithDialog(
        action: AnAction, file: Path, content: ByteArray, added: String, choice: KeywordSubstitutionWrapper? = null,
    ): List<Any?> {
        val vcs = CvsVcs2.getInstance(project.get())
        val (options, confirmation) = vcs.addOptions.value to vcs.addConfirmation.value
        val proposed = Collections.synchronizedList(ArrayList<Any?>())
        val disposable = Disposer.newDisposable()
        try {
            // The automatic add must not take the new file before the action does.
            vcs.addConfirmation.value = VcsShowConfirmationOption.Value.DO_NOTHING_SILENTLY
            TestData.write(file, content)
            val selected = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file)!!
            ApplicationManager.getApplication().invokeAndWait { }
            vcs.addOptions.value = true
            vcs.addConfirmation.value = VcsShowConfirmationOption.Value.SHOW_CONFIRMATION
            ApplicationManager.getApplication().replaceService(DialogWrapperPeerFactory::class.java, ModalPeers(), disposable)
            UiInterceptors.registerPersistent(disposable, object : UiInterceptors.PersistentUiInterceptor<AddOneFileOptionsDialog>(AddOneFileOptionsDialog::class.java) {
                override fun shouldIntercept(component: AddOneFileOptionsDialog) = true
                override fun doIntercept(component: AddOneFileOptionsDialog, point: RelativePoint?) {
                    assertTrue(added in component.title, component.title)
                    // A headless dialog has no content pane, so its panel is read directly.
                    val panel = AddOneFileOptionsDialog::class.java.getDeclaredField("myPanel").apply { isAccessible = true }.get(component)
                    val combo = UIUtil.findComponentOfType(panel as JComponent, JComboBox::class.java)!!
                    proposed += combo.selectedItem
                    if (choice != null) combo.selectedItem = choice
                    component.close(DialogWrapper.OK_EXIT_CODE)
                }
            })
            val data = SimpleDataContext.builder()
                .add(CommonDataKeys.PROJECT, project.get())
                .add(CommonDataKeys.VIRTUAL_FILE_ARRAY, arrayOf(selected))
                .build()
            assertNoSlowOperations {
                runInEdtAndWait { action.actionPerformed(TestActionEvent.createTestEvent(action, data)) }
                await("$added is added to CVS") {
                    "/$added/" in TestData.text(file.resolveSibling("CVS").resolve("Entries"), Charsets.UTF_8)
                }
            }
        } finally {
            Disposer.dispose(disposable)
            vcs.addOptions.value = options
            vcs.addConfirmation.value = confirmation
        }
        return proposed
    }

    /** A new [module] with one.txt, gone.txt and dir/two.txt, checked out as alice and, if [mapped], mapped to CVS, which lists it. */
    private fun checkedOut(module: String, mapped: Boolean = true): Path {
        session.useEncoding(Charsets.UTF_8)
        val seed = session.newDirectory("$module-seed")
        for (file in listOf("one.txt", "gone.txt", "dir/two.txt")) TestData.write(seed.resolve(file), "x\n".toByteArray())
        session.importModule("alice", seed, module)
        return session.checkout("alice", module, session.newDirectory("$module-a")).also { if (mapped) session.mapToCvs(project.get(), it) }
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
                pluginStack()?.let { reported += it }
                return emptySet()
            }
        }
        System.setProperty(FORBID, "true")
        val disposable = Disposer.newDisposable()
        try {
            // A synchronous refresh on the UI thread scans the disk there, but the platform does not report it.
            // Its events reach this listener under RefreshQueueImpl.execute, with the caller still on the stack; those of an
            // asynchronous refresh arrive outside it, possibly while a modal progress of the plugin handles events.
            ApplicationManager.getApplication().messageBus.connect(disposable).subscribe(VirtualFileManager.VFS_CHANGES, object : BulkFileListener {
                override fun after(events: List<VFileEvent>) {
                    val synchronous = Throwable().stackTrace.any { it.className.endsWith(".RefreshQueueImpl") && it.methodName.startsWith("execute") }
                    if (synchronous && ApplicationManager.getApplication().isDispatchThread) pluginStack()?.let { reported += "synchronous refresh: $it" }
                }
            })
            LoggedErrorProcessor.executeWith<Throwable>(recorder) {
                action()
                // What the plugin hands to the UI thread from a background thread arrives a moment later.
                repeat(10) {
                    ApplicationManager.getApplication().invokeAndWait { }
                    Thread.sleep(50)
                }
            }
        } finally {
            Disposer.dispose(disposable)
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

    /** Headless dialogs say they are not modal, which `showAndGet` refuses before an interceptor sees the dialog. */
    private class ModalPeers : DialogWrapperPeerFactoryImpl() {
        override fun createPeer(wrapper: DialogWrapper, project: Project?, canBeParent: Boolean): DialogWrapperPeer =
            object : DialogWrapperPeerImpl(wrapper, project, canBeParent) {
                override fun isModal() = true
            }

        override fun createPeer(
            wrapper: DialogWrapper, project: Project?, canBeParent: Boolean, ideModalityType: DialogWrapper.IdeModalityType,
        ): DialogWrapperPeer = object : DialogWrapperPeerImpl(wrapper, project, canBeParent, ideModalityType) {
            override fun isModal() = true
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

/** The top plugin frames of the current stack, or null when the plugin is not on it. */
private fun pluginStack(): String? = Throwable().stackTrace
    .filter {
        (it.className.startsWith("com.intellij.cvsSupport2.") || it.className.startsWith("by.devlab.")) &&
            !it.className.startsWith("by.devlab.cvs.EdtVfsAccessTest")
    }
    .takeIf { it.isNotEmpty() }?.take(3)?.joinToString(" < ")
