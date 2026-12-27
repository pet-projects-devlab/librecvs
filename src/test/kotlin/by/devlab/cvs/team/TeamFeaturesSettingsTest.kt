package by.devlab.cvs.team

import com.intellij.cvsSupport2.CvsVcs2
import com.intellij.openapi.components.State
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.JDOMUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ui.UIUtil
import com.intellij.util.xmlb.XmlSerializer
import org.jdom.Element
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
        for (checkbox in ALL) {
            turnOn()
            onPage { page, checkboxes ->
                assertFalse(page.isModified)

                checkboxes.getValue(checkbox).isSelected = true

                assertTrue(page.isModified, checkbox)
                assertEquals(emptySet<String>(), switchesOn(), "$checkbox before Apply")
                page.apply()
                assertEquals(setOf(checkbox), switchesOn(), checkbox)
                assertFalse(page.isModified, checkbox)
            }
        }
    }

    @Test
    @DisplayName("Reset restores the switches")
    fun resetRestoresTheSwitches() {
        turnOn(SHOW_TAGS, PUT_ON_TAG)
        onPage { page, checkboxes ->
            checkboxes.values.forEach { it.isSelected = !it.isSelected }

            page.reset()

            assertEquals(setOf(SHOW_TAGS, PUT_ON_TAG), checkboxes.filterValues { it.isSelected }.keys)
            assertFalse(page.isModified)
            assertEquals(setOf(SHOW_TAGS, PUT_ON_TAG), switchesOn())
        }
    }

    @Test
    @DisplayName("Switches are off by default")
    fun switchesAreOffByDefault() = assertEquals(emptySet<String>(), switchesOn())

    @Test
    @DisplayName("Switches are kept in the workspace file")
    fun switchesAreKeptInTheWorkspaceFile() {
        for (switch in ALL) {
            turnOn(switch)
            assertEquals(setOf(switch), switchesOn(loaded(XmlSerializer.serialize(settings.state))), switch)
        }
        // Stored by a build that had only the first two switches.
        val twoSwitches = JDOMUtil.load(
            """<component><option name="showTags" value="true"/><option name="copyFileList" value="true"/></component>""",
        )
        assertEquals(setOf(SHOW_TAGS, COPY_FILE_LIST), switchesOn(loaded(twoSwitches)))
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

            for (switch in ALL - SHOW_TAGS) {
                turnOn(switch)
                assertEquals(emptyList<Boolean>(), heard, switch)
            }
            turnOn(SHOW_TAGS)
            assertEquals(listOf(true), heard)
            turnOn()
            assertEquals(listOf(true, false), heard)
        } finally {
            Disposer.dispose(disposable)
        }
    }

    /** Turns on the switches of [checkboxes] and turns the others off. */
    private fun turnOn(vararg checkboxes: String) = settings.update(
        showTags = SHOW_TAGS in checkboxes,
        copyFileList = COPY_FILE_LIST in checkboxes,
        weeklyTag = WEEKLY_TAG in checkboxes,
        putOnTag = PUT_ON_TAG in checkboxes,
    )

    /** The checkbox texts of the switches that are on in [settings]. */
    private fun switchesOn(settings: TeamFeaturesSettings = this.settings): Set<String> = mapOf(
        SHOW_TAGS to settings.showTags,
        COPY_FILE_LIST to settings.copyFileList,
        WEEKLY_TAG to settings.weeklyTag,
        PUT_ON_TAG to settings.putOnTag,
    ).filterValues { it }.keys

    private fun loaded(state: Element) = TeamFeaturesSettings(project.get()).apply {
        loadState(XmlSerializer.deserialize(state, TeamFeaturesSettings.Switches::class.java))
    }

    /** Runs [test] on the project's CVS settings page and its switches by their texts. */
    private fun onPage(test: (Configurable, Map<String, JCheckBox>) -> Unit) = runInEdtAndWait {
        val page = checkNotNull(CvsVcs2.getInstance(project.get()).configurable)
        val component = checkNotNull(page.createComponent())
        try {
            val checkboxes = UIUtil.findComponentsOfType(component, JCheckBox::class.java).associateBy { it.text }
            assertEquals(ALL, checkboxes.keys.filter { it in ALL })
            test(page, ALL.associateWith(checkboxes::getValue))
        } finally {
            page.disposeUIResources()
        }
    }

    private companion object {
        const val SHOW_TAGS = "Show tags of commits and files in the Repository tab"
        const val COPY_FILE_LIST = "Copy File List in the context menu of a commit"
        const val WEEKLY_TAG = "\"Commit and tag with the current week\" in the commit options"
        const val PUT_ON_TAG = "Put on Tag for a commit in the Repository tab"

        /** In the order of the page. */
        val ALL = listOf(SHOW_TAGS, COPY_FILE_LIST, WEEKLY_TAG, PUT_ON_TAG)
    }
}
