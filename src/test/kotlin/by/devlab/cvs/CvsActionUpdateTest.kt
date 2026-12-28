package by.devlab.cvs

import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.DataSink
import com.intellij.openapi.actionSystem.UiDataProvider
import com.intellij.openapi.actionSystem.impl.PresentationFactory
import com.intellij.openapi.actionSystem.impl.Utils
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.runInEdtAndWait
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.nio.file.Files
import java.nio.file.Path
import javax.swing.JPanel

/**
 * Capability cvs-operations, requirement "CVS actions are available for the selected files": the CVS menu group is
 * expanded by the platform's action updater, with the selection given the way a tree view gives it (computed in the
 * background), so that an action updated on the EDT does not get it.
 */
@TestApplication
class CvsActionUpdateTest {

    companion object {
        @JvmField
        @RegisterExtension
        val session = CvsTestSession()

        val SETTINGS = listOf("GlobalSettings", "ConfigureCvsRoots")
    }

    private val projectPath = tempPathFixture()
    private val project = projectFixture(projectPath, openAfterCreation = true)

    @Test
    @DisplayName("Versioned file enables its actions")
    fun versionedFileEnablesItsActions() {
        val menu = menu(virtualFile(workingCopy("menu-versioned").resolve("a.txt")))

        for (id in listOf("Cvs.ToggleOffline", "Cvs.CreateBranch", "Cvs.CreateTag", "Cvs.DeleteTag", "Cvs.Checkout")) {
            assertEquals(true, menu[id], "$id in $menu")
        }
        // The other way round: the actions for an unversioned file see that this one is versioned.
        for (id in listOf("Cvs.Add", "Cvs.Ignore")) assertEquals(false, menu[id], "$id in $menu")
    }

    @Test
    @DisplayName("Unversioned file enables Add and Ignore")
    fun unversionedFileEnablesAddAndIgnore() {
        val copy = workingCopy("menu-unversioned")
        val menu = menu(virtualFile(Files.writeString(copy.resolve("new.txt"), "new\n")))

        for (id in listOf("Cvs.Add", "Cvs.Ignore")) assertEquals(true, menu[id], "$id in $menu")
    }

    @Test
    @DisplayName("Settings actions ignore the selection")
    fun settingsActionsIgnoreTheSelection() {
        workingCopy("menu-settings")
        val outside = virtualFile(Files.writeString(projectPath.get().resolve("outside.txt"), "outside\n"))

        for ((selection, menu) in mapOf("outside CVS" to menu(outside), "nothing" to menu())) {
            for (id in SETTINGS) assertEquals(true, menu[id], "$id with $selection selected in $menu")
        }
    }

    @Test
    @DisplayName("Actions that read the selection update in the background")
    fun actionsThatReadTheSelectionUpdateInTheBackground() {
        val manager = ActionManager.getInstance()
        val registered = manager.getActionIdList("").mapNotNull { id -> manager.getAction(id)?.let { id to it } }
            .filter { (_, action) -> action !is ActionGroup && action.javaClass.name.startsWith("com.intellij.cvsSupport2.") }
        assertTrue(registered.size > 25, "${registered.map { it.first }}")
        val editSource = Class.forName("com.intellij.cvsSupport2.cvsBrowser.ui.BrowserPanel\$EditSourceAction")
            .getDeclaredConstructor().apply { isAccessible = true }.newInstance() as AnAction

        val onEdt = (registered + ("EditSourceAction" to editSource)).filter { it.second.actionUpdateThread != ActionUpdateThread.BGT }

        assertEquals(emptyList<String>(), onEdt.map { it.first })
    }

    /** A working copy of a new [module] with the versioned file a.txt, mapped to CVS. */
    private fun workingCopy(module: String): Path {
        val seed = session.newDirectory("$module-seed")
        TestData.write(seed.resolve("a.txt"), "a\n".toByteArray())
        session.importModule("alice", seed, module)
        return session.checkout("alice", module, session.newDirectory("$module-a")).also { session.mapToCvs(project.get(), it) }
    }

    private fun virtualFile(file: Path): VirtualFile = LocalFileSystem.getInstance().refreshAndFindFileByNioFile(file)!!

    /** The visible actions of the CVS menu with [selection] selected: action id to whether it is enabled. */
    private fun menu(vararg selection: VirtualFile): Map<String, Boolean> {
        val panel = object : JPanel(), UiDataProvider {
            override fun uiDataSnapshot(sink: DataSink) {
                sink[CommonDataKeys.PROJECT] = project.get()
                if (selection.isNotEmpty()) sink.lazy(CommonDataKeys.VIRTUAL_FILE_ARRAY) { arrayOf(*selection) }
            }
        }
        val menu = mutableMapOf<String, Boolean>()
        runInEdtAndWait {
            val manager = ActionManager.getInstance()
            val presentations = PresentationFactory()
            val group = manager.getAction("CvsGlobalGroup") as ActionGroup
            val context = Utils.createAsyncDataContext(panel)
            for (action in Utils.expandActionGroup(group, presentations, context, ActionPlaces.MAIN_MENU, ActionUiKind.MAIN_MENU)) {
                manager.getId(action)?.let { menu[it] = presentations.getPresentation(action).isEnabled }
            }
        }
        return menu
    }
}
