package by.devlab.cvs.team

import by.devlab.cvs.branches.BranchFixtures
import com.intellij.cvsSupport2.CvsVcs2
import com.intellij.cvsSupport2.config.CvsConfiguration
import com.intellij.cvsSupport2.cvsoperations.common.CvsRootDiscoveryState
import com.intellij.ide.actions.ShowSettingsUtilImpl
import com.intellij.notification.Notification
import com.intellij.notification.NotificationType
import com.intellij.notification.Notifications
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.options.Configurable
import com.intellij.openapi.options.ConfigurableGroup
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.util.JDOMUtil
import com.intellij.openapi.vcs.VcsDirectoryMapping
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.replaceService
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.util.ui.UIUtil
import com.intellij.util.xmlb.XmlSerializer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import javax.swing.JCheckBox

/** Capability team-features: what happens once in a project when CVS first becomes active after the update. */
@TestApplication
class TeamFeaturesMigrationTest {

    private val project = projectFixture(tempPathFixture(), openAfterCreation = true)
    private val shown = LinkedBlockingQueue<Notification>()
    private val raised = mutableListOf<Notification>()
    private val disposable = Disposer.newDisposable()

    private val settings: TeamFeaturesSettings get() = TeamFeaturesSettings.getInstance(project.get())

    @BeforeEach
    fun collectNotifications() {
        project.get().messageBus.connect(disposable).subscribe(Notifications.TOPIC, object : Notifications {
            override fun notify(notification: Notification) {
                if (notification.groupId == "LibreCVS") shown += notification
            }
        })
    }

    @AfterEach
    fun closeNotifications() {
        Disposer.dispose(disposable)
        (raised + shown).forEach { it.expire() }
    }

    @Test
    @DisplayName("Weekly tag users keep the team features")
    fun weeklyTagUsersKeepTheTeamFeatures() {
        selectWeeklyTag()

        whileCvsIsActive { assertEquals(STAY_ON, onlyNotification().content) }

        assertEquals(ALL_ON, switches())
    }

    @Test
    @DisplayName("Other CVS projects learn of the switches")
    fun otherCvsProjectsLearnOfTheSwitches() {
        storeCvsRoots()

        whileCvsIsActive { assertEquals(NOW_OFF, onlyNotification().content) }

        assertEquals(ALL_OFF, switches())
    }

    @Test
    @DisplayName("Migration runs once")
    fun migrationRunsOnce() {
        selectWeeklyTag()
        whileCvsIsActive { onlyNotification() }
        settings.update(showTags = false, copyFileList = false, weeklyTag = false, putOnTag = false)
        val stored = XmlSerializer.serialize(settings.state)
        settings.loadState(XmlSerializer.deserialize(stored, TeamFeaturesSettings.Switches::class.java))

        whileCvsIsActive { assertNoNotification() }

        assertEquals(ALL_OFF, switches())
    }

    @Test
    @DisplayName("New projects get no notification")
    fun newProjectsGetNoNotification() {
        whileCvsIsActive { assertNoNotification() }
        storeCvsRoots()
        whileCvsIsActive { assertNoNotification() }

        assertEquals(ALL_OFF, switches())
    }

    @Test
    @DisplayName("Projects without CVS are left alone")
    fun projectsWithoutCvsAreLeftAlone() {
        selectWeeklyTag()

        assertNoNotification()
        assertEquals(ALL_OFF, switches())
        val untouched = JDOMUtil.write(XmlSerializer.serialize(TeamFeaturesSettings.Switches()))
        assertEquals(untouched, JDOMUtil.write(XmlSerializer.serialize(settings.state)), "stored values")
    }

    @Test
    @DisplayName("Notification opens the CVS settings")
    fun notificationOpensTheCvsSettings() {
        val opened = LinkedBlockingQueue<Configurable>()
        // Finds the page as the IDE does, but shows no dialog.
        ApplicationManager.getApplication().replaceService(ShowSettingsUtil::class.java, object : ShowSettingsUtilImpl() {
            override fun doShow(
                project: Project?,
                groupsProducer: () -> List<ConfigurableGroup>,
                configurableToSelectProducer: (List<ConfigurableGroup>) -> Configurable?,
                filter: String?,
            ) {
                opened += checkNotNull(configurableToSelectProducer(groupsProducer())) { "no such settings page" }
            }
        }, disposable)
        storeCvsRoots()
        val notification = whileCvsIsActive { onlyNotification() }

        BranchFixtures.click(notification, "Open CVS Settings")

        val page = checkNotNull(opened.poll(60, TimeUnit.SECONDS)) { "no settings opened" }
        runInEdtAndWait {
            val component = checkNotNull(page.createComponent())
            try {
                val texts = UIUtil.findComponentsOfType(component, JCheckBox::class.java).map { it.text }
                assertTrue("Show tags of commits and files in the Repository tab" in texts, "$page: $texts")
            } finally {
                page.disposeUIResources()
            }
        }
        assertTrue(notification.isExpired)
    }

    private fun selectWeeklyTag() {
        CvsConfiguration.getInstance(project.get()).TAG_WITH_CURRENT_WEEK = true
    }

    /** Stores a list of CVS roots, as a completed root discovery does. */
    private fun storeCvsRoots() {
        val mappings = listOf(VcsDirectoryMapping("C:/work/top", "CVS"))
        project.get().getService(CvsRootDiscoveryState::class.java)
            .store(mappings, mappings, listOf("C:/work/top"), listOf("C:/work/top"))
    }

    private fun <T> whileCvsIsActive(test: () -> T): T {
        val vcs = CvsVcs2.getInstance(project.get())
        vcs.doActivate()
        try {
            return test()
        } finally {
            vcs.doDeactivate()
        }
    }

    private fun onlyNotification(): Notification {
        val notification = checkNotNull(shown.poll(10, TimeUnit.SECONDS)) { "no LibreCVS notification" }
        raised += notification
        assertNoNotification()
        assertEquals(NotificationType.INFORMATION, notification.type)
        assertEquals(listOf("Open CVS Settings"), notification.actions.map { it.templateText })
        return notification
    }

    private fun assertNoNotification() = assertEquals(null, shown.poll(1, TimeUnit.SECONDS)?.content)

    /** Tag display, Copy File List, weekly tag, Put on Tag. */
    private fun switches() = listOf(settings.showTags, settings.copyFileList, settings.weeklyTag, settings.putOnTag)

    private companion object {
        val ALL_ON = List(4) { true }
        val ALL_OFF = List(4) { false }

        // The ">" of the path is escaped for the notification's HTML.
        const val STAY_ON = "LibreCVS team features (tags, Copy File List, weekly tag, Put on Tag) stay on in this project. " +
            "You can turn them off in Settings &gt; Version Control &gt; CVS."
        const val NOW_OFF = "LibreCVS team features (tags in the Repository tab, Copy File List, the weekly tag and Put on Tag) " +
            "are now off by default. Turn them on in Settings &gt; Version Control &gt; CVS."
    }
}
