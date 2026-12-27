package by.devlab.cvs.team

import com.intellij.cvsSupport2.CvsVcs2
import com.intellij.openapi.components.State
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.util.Disposer
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ui.UIUtil
import com.intellij.util.xmlb.XmlSerializer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import javax.swing.JCheckBox

/** Capability team-features: the switches of the team workflow features and their group on the CVS settings page. */
@TestApplication
class TeamFeaturesSettingsTest {

    private val project = projectFixture(tempPathFixture(), openAfterCreation = true)

    private val settings: TeamFeaturesSettings get() = TeamFeaturesSettings.getInstance(project.get())

    @Test
    @DisplayName("Switches are edited on the CVS page")
    fun switchesAreEditedOnTheCvsPage() {
        for ((checkbox, expected) in listOf(SHOW_TAGS to (true to false), COPY_FILE_LIST to (false to true))) {
            settings.update(showTags = false, copyFileList = false)
            onPage { page, checkboxes ->
                assertFalse(page.isModified)

                checkboxes.getValue(checkbox).isSelected = true

                assertTrue(page.isModified, checkbox)
                assertEquals(false to false, switches(), "$checkbox before Apply")
                page.apply()
                assertEquals(expected, switches(), checkbox)
                assertFalse(page.isModified, checkbox)
            }
        }
    }

    @Test
    @DisplayName("Reset restores the switches")
    fun resetRestoresTheSwitches() {
        settings.update(showTags = true, copyFileList = false)
        onPage { page, checkboxes ->
            checkboxes.values.forEach { it.isSelected = !it.isSelected }

            page.reset()

            assertEquals(mapOf(SHOW_TAGS to true, COPY_FILE_LIST to false), checkboxes.mapValues { it.value.isSelected })
            assertFalse(page.isModified)
            assertEquals(true to false, switches())
        }
    }

    @Test
    @DisplayName("Switches are off by default")
    fun switchesAreOffByDefault() = assertEquals(false to false, switches())

    @Test
    @DisplayName("Switches are kept in the workspace file")
    fun switchesAreKeptInTheWorkspaceFile() {
        settings.update(showTags = false, copyFileList = true)

        val loaded = TeamFeaturesSettings(project.get())
        loaded.loadState(XmlSerializer.deserialize(XmlSerializer.serialize(settings.state), TeamFeaturesSettings.Switches::class.java))

        assertEquals(false to true, loaded.showTags to loaded.copyFileList)
        val stored = TeamFeaturesSettings::class.java.getAnnotation(State::class.java)
        assertEquals("LibreCVS.TeamFeatures", stored.name)
        assertEquals(listOf(StoragePathMacros.WORKSPACE_FILE), stored.storages.map { it.value })
    }

    // Open Repository views follow the tag display through this topic (design decision 6).
    @Test
    @DisplayName("Switches are edited on the CVS page (listeners hear of the tag display only)")
    fun listenersHearOfTheTagDisplayOnly() {
        val heard = mutableListOf<Boolean>()
        val disposable = Disposer.newDisposable()
        try {
            project.get().messageBus.connect(disposable)
                .subscribe(TeamFeaturesListener.TOPIC, TeamFeaturesListener { heard += settings.showTags })

            settings.update(showTags = false, copyFileList = true)
            assertEquals(emptyList<Boolean>(), heard)
            settings.update(showTags = true, copyFileList = true)
            assertEquals(listOf(true), heard)
            settings.update(showTags = false, copyFileList = false)
            assertEquals(listOf(true, false), heard)
        } finally {
            Disposer.dispose(disposable)
        }
    }

    private fun switches(): Pair<Boolean, Boolean> = settings.showTags to settings.copyFileList

    /** Runs [test] on the project's CVS settings page and its two switches by their texts. */
    private fun onPage(test: (Configurable, Map<String, JCheckBox>) -> Unit) = runInEdtAndWait {
        val page = checkNotNull(CvsVcs2.getInstance(project.get()).configurable)
        val component = checkNotNull(page.createComponent())
        try {
            val checkboxes = UIUtil.findComponentsOfType(component, JCheckBox::class.java).associateBy { it.text }
            test(page, listOf(SHOW_TAGS, COPY_FILE_LIST).associateWith { checkNotNull(checkboxes[it]) { "no '$it' in ${checkboxes.keys}" } })
        } finally {
            page.disposeUIResources()
        }
    }

    private companion object {
        const val SHOW_TAGS = "Show tags of commits and files in the Repository tab"
        const val COPY_FILE_LIST = "Copy File List in the context menu of a commit"
    }
}
