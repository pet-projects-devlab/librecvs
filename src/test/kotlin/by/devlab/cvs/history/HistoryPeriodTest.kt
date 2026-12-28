package by.devlab.cvs.history

import by.devlab.cvs.CvsTestSession
import by.devlab.cvs.TestData
import by.devlab.cvs.branches.BranchFixtures
import by.devlab.cvs.errors.CvsErrorPresenter
import by.devlab.cvs.history.CommittedChangesFixtures.awaitCache
import by.devlab.cvs.history.CommittedChangesFixtures.daysAgo
import by.devlab.cvs.team.TeamFeaturesSettings
import com.intellij.cvsSupport2.CvsVcs2
import com.intellij.cvsSupport2.application.CvsEntriesManager
import com.intellij.cvsSupport2.changeBrowser.CvsChangeList
import com.intellij.notification.Notification
import com.intellij.notification.NotificationType
import com.intellij.notification.Notifications
import com.intellij.openapi.ui.TestDialog
import com.intellij.openapi.ui.TestDialogManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vcs.AbstractVcs
import com.intellij.openapi.vcs.RepositoryLocation
import com.intellij.openapi.vcs.changes.committed.CommittedChangesCache
import com.intellij.openapi.vcs.changes.committed.CommittedChangesListener
import com.intellij.openapi.vcs.versionBrowser.ChangeBrowserSettings
import com.intellij.openapi.vcs.versionBrowser.CommittedChangeList
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.vcsUtil.VcsUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertDoesNotThrow
import org.junit.jupiter.api.extension.RegisterExtension
import java.io.IOException
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * Capability cvs-operations: the history period of a project, its caches and the reload after a change, against the
 * platform's committed changes cache and the throwaway server.
 */
@TestApplication
class HistoryPeriodTest {

    companion object {
        @JvmField
        @RegisterExtension
        val session = CvsTestSession()

        const val PREPARATION = "bob's preparation"
    }

    private val project = projectFixture(tempPathFixture(), openAfterCreation = true)
    private val projectOfBob = projectFixture(tempPathFixture(), openAfterCreation = true)

    private val cache: CommittedChangesCache get() = CommittedChangesCache.getInstance(project.get())

    @Test
    @DisplayName("Return to an earlier period shows its history")
    fun returnToAnEarlierPeriodShowsItsHistory() {
        val copy = workingCopy("period-return", daysAgo(60))
        cache.refreshAllCaches()
        assertEquals(imported("period-return"), cached(copy))

        change(30)
        cache.refreshAllCaches()
        assertEquals(emptySet<String>(), cached(copy))

        // Offline, so that nothing but the cache can answer.
        offline(copy) {
            change(90)
            assertEquals(imported("period-return"), cached(copy))
        }
    }

    @Test
    @DisplayName("Return to an earlier period shows its history (the views are told before the server is asked)")
    fun viewsAreToldBeforeTheServerIsAsked() {
        workingCopy("period-first", daysAgo(60))
        val steps = CopyOnWriteArrayList<String>()
        StubVcs.mapped(project.get(), session.newDirectory("period-first-stub")) { stub ->
            cache.refreshAllCaches()
            change(30)
            stub.onLoad = { steps += "server asked" }
            val connection = project.get().messageBus.connect()
            connection.subscribe(CommittedChangesCache.COMMITTED_TOPIC, object : CommittedChangesListener {
                override fun changesLoaded(location: RepositoryLocation, changes: List<CommittedChangeList>) {
                    // A view reads the caches as the Repository tab does: it asks for caches, then for their commits.
                    cache.hasCachesForAnyRoot {
                        cache.getProjectChangesAsync(
                            ChangeBrowserSettings(), 0, true,
                            { read -> steps += if (read.any { it.comment.trim() == "Initial revision" }) "commits shown" else "nothing shown" }, {},
                        )
                    }
                }
            })
            try {
                change(90)
            } finally {
                connection.disconnect()
            }
        }

        assertEquals("commits shown", steps.first(), "$steps")
        assertTrue("server asked" in steps, "$steps")
    }

    @Test
    @DisplayName("History cached for 90 days stays in use after the plugin update")
    fun historyCachedFor90DaysStaysInUseAfterThePluginUpdate() {
        val location = session.repositoryLocation(project.get(), workingCopy("period-key", daysAgo(60)))
        assertEquals("period-key", location.key)

        // The platform keeps the location, so its key follows the setting.
        CommittedChangesFixtures.setInitialDays(project.get(), 365)
        assertEquals("period-key@365d", location.key)

        CommittedChangesFixtures.setInitialDays(project.get(), 90)
        assertEquals("period-key", location.key)
    }

    @Test
    @DisplayName("History of another version control system is kept")
    fun historyOfAnotherVersionControlSystemIsKept() {
        workingCopy("period-other", daysAgo(60))
        val other = session.newDirectory("period-stub")
        StubVcs.mapped(project.get(), other) { stub ->
            cache.refreshAllCaches()
            assertEquals(setOf(StubVcs.COMMENT), cached(other, stub))

            change(30)

            assertEquals(setOf(StubVcs.COMMENT), cached(other, stub))
        }
    }

    @Test
    @DisplayName("Longer period loads older commits")
    fun longerPeriodLoadsOlderCommits() {
        val copy = workingCopy("period-longer", daysAgo(60))
        CommittedChangesFixtures.setInitialDays(project.get(), 30)
        cache.refreshAllCaches()
        assertEquals(emptySet<String>(), cached(copy))

        for (days in listOf(90, 365)) {
            change(days)

            assertEquals(imported("period-longer"), cached(copy), "$days days")
        }
    }

    @Test
    @DisplayName("Unchanged period loads nothing")
    fun unchangedPeriodLoadsNothing() {
        val copy = workingCopy("period-same", daysAgo(60))

        val seen = observed { change(90, reloads = 0) }

        assertNull(cached(copy))
        assertEquals(emptyList<List<String>>(), seen.loads)
    }

    @Test
    @DisplayName("Period without commits empties the Repository tab")
    fun periodWithoutCommitsEmptiesTheRepositoryTab() {
        val copy = workingCopy("period-empty", daysAgo(60))
        cache.refreshAllCaches()

        val seen = observed { change(30) }

        assertEquals(emptyList<String>(), seen.loads.last())
        assertEquals(emptySet<String>(), cached(copy))
        assertEquals(emptyList<String>(), seen.warnings)
    }

    @Test
    @DisplayName("Period without commits empties the Repository tab (of the root without commits only)")
    fun periodWithoutCommitsKeepsTheCommitsOfTheOtherRoot() {
        val old = workingCopy("period-old", daysAgo(60))
        val recent = workingCopy("period-recent", daysAgo(10))
        cache.refreshAllCaches()

        // The last announcement comes after both roots are loaded, so the tab then shows what the caches hold.
        val seen = observed { change(30) }

        assertEquals(emptyList<String>(), seen.loads.last())
        assertEquals(emptySet<String>(), cached(old))
        assertEquals(imported("period-recent"), cached(recent))
    }

    @Test
    @DisplayName("Unreachable server keeps the new period")
    fun unreachableServerKeepsTheNewPeriod() {
        val copy = workingCopy("period-unreachable", daysAgo(60))
        CommittedChangesFixtures.setInitialDays(project.get(), 30)

        // The server drops every connection; the failure is reported as that of a Refresh, in a dialog.
        session.server.onConnection = { throw IOException("the test server cannot be reached") }
        val previous = TestDialogManager.setTestDialog(TestDialog.OK)
        try {
            change(90)
        } finally {
            TestDialogManager.setTestDialog(previous)
            session.server.onConnection = {}
        }

        assertEquals(90, CommittedChangesFixtures.initialDays(project.get()))
        assertNull(cached(copy))

        cache.refreshAllCaches()
        assertEquals(imported("period-unreachable"), cached(copy))
    }

    @Test
    @DisplayName("Tags and incoming commits with a period other than 90 days")
    fun tagsAndIncomingCommitsWithAPeriodOtherThan90Days() {
        TeamFeaturesSettings.getInstance(project.get()).update(showTags = true)
        val tags = RepositoryTags.getInstance(project.get())
        tags.panelOpened(session.server.cvsRoot("alice"))
        val copy = workingCopy("period-views", daysAgo(200))
        session.server.cvs("rtag", "-r", "1.1", "PROD", "period-views")
        commitAsBob(copy, "bob's commit")

        change(365)
        tags.awaitLoads()

        assertEquals(imported("period-views") + PREPARATION + "bob's commit", cached(copy))
        val rows = changesets(copy).associate { it.comment.trim() to tags.rowText(it as CvsChangeList) }
        assertTrue("PROD" in rows.getValue("Initial revision"), "$rows")
        assertTrue("bob's commit" in incoming(), "Incoming: ${incoming()}")
    }

    @Test
    @DisplayName("Told of an empty load the views keep their data")
    fun toldOfAnEmptyLoadTheViewsKeepTheirData() {
        TeamFeaturesSettings.getInstance(project.get()).update(showTags = true)
        val tags = RepositoryTags.getInstance(project.get())
        val root = session.server.cvsRoot("alice")
        tags.panelOpened(root)
        workingCopy("period-quiet", daysAgo(60), user = "bob")
        val busy = workingCopy("period-busy", daysAgo(10))
        session.server.cvs("rtag", "-r", "1.1", "PROD", "period-busy")
        val other = session.newDirectory("period-told-stub")
        StubVcs.mapped(project.get(), other) { stub ->
            cache.refreshAllCaches()
            commitAsBob(busy, "bob's commit")
            cache.refreshAllCaches()
            cache.refreshIncomingChanges()
            tags.awaitLoads()
            fun data() = Triple(
                incoming().toSet(),
                changesets(busy).associate { it.comment.trim() to tags.rowText(it as CvsChangeList) },
                cached(other, stub),
            )
            val before = data()
            assertTrue("bob's commit" in before.first, "$before")
            assertTrue("PROD" in before.second.getValue("Initial revision"), "$before")
            assertEquals(setOf(StubVcs.COMMENT), before.third)

            val seen = observed { change(30) }
            tags.awaitLoads()

            assertEquals(emptyList<String>(), seen.loads.last())
            // The period is left out: the root without commits had its old ones in the Incoming list.
            assertEquals(before.copy(first = before.first - imported("period-quiet")), data())
        }
    }

    @Test
    @DisplayName("Period changed with one root offline")
    fun periodChangedWithOneRootOffline() {
        val alices = workingCopy("period-offline", daysAgo(200))
        val bobs = workingCopy("period-online", daysAgo(200), user = "bob")

        val seen = observed { offline(alices) { change(365) } }

        assertEquals(imported("period-online"), cached(bobs))
        assertEquals(emptySet<String>(), cached(alices))
        val warning = seen.warnings.single()
        assertEquals(
            listOf(CvsErrorPresenter.OFFLINE.replace(">", "&gt;"), "Offline CVS root: ${session.server.cvsRoot("alice")}"),
            warning.split("<br>"),
        )
    }

    @Test
    @DisplayName("Offline root loads the new period when online again")
    fun offlineRootLoadsTheNewPeriodWhenOnlineAgain() {
        val copy = workingCopy("period-online-again", daysAgo(60))
        CommittedChangesFixtures.setInitialDays(project.get(), 30)
        cache.refreshAllCaches()

        val seen = observed { offline(copy) { change(90) } }
        assertEquals(emptySet<String>(), cached(copy))
        assertEquals(1, seen.warnings.size)

        cache.refreshAllCaches()
        assertEquals(imported("period-online-again"), cached(copy))
    }

    @Test
    @DisplayName("Longer period loads older commits (the last of two changes wins)")
    fun theLastOfTwoChangesWins() {
        val copy = workingCopy("period-twice", daysAgo(60))
        val other = session.newDirectory("period-twice-stub")
        StubVcs.mapped(project.get(), other) { stub ->
            stub.onLoad = {
                stub.onLoad = {}
                HistoryPeriod.apply(project.get(), 365)
            }

            // The second change comes while the first one loads.
            change(30, reloads = 2)

            assertEquals(365, CommittedChangesFixtures.initialDays(project.get()))
            assertEquals(imported("period-twice"), cached(copy))
        }
    }

    @Test
    @DisplayName("Longer period loads older commits (nothing is loaded without a CVS root)")
    fun nothingIsLoadedWithoutACvsRoot() {
        val other = session.newDirectory("period-no-cvs-stub")
        StubVcs.mapped(project.get(), other) { stub ->
            val seen = observed { change(365, reloads = 0) }

            assertEquals(365, CommittedChangesFixtures.initialDays(project.get()))
            assertNull(cached(other, stub))
            assertEquals(emptyList<List<String>>(), seen.loads)
            assertEquals(emptyList<String>(), seen.warnings)
        }
    }

    @Test
    @DisplayName("Period changed with one root offline (the project is closed meanwhile)")
    fun theProjectIsClosedMeanwhile() {
        val copy = workingCopy("period-closed", daysAgo(200))
        val closed = project.get()
        offline(copy) {
            runInEdtAndWait {
                HistoryPeriod.apply(closed, 365)
                PlatformTestUtil.forceCloseProjectWithoutSaving(closed)
            }
            assertTrue(closed.isDisposed)
            settle()

            // The last step of the reload may get its turn only now; an exception fails the test, as does one it logs.
            assertDoesNotThrow { HistoryPeriod.reloaded(closed) }
        }
    }

    /** What the listeners of the committed changes and of the LibreCVS notifications were told. */
    private class Seen {
        /** The comments of each announced load. */
        val loads = CopyOnWriteArrayList<List<String>>()
        val warnings = CopyOnWriteArrayList<String>()
    }

    private fun observed(run: () -> Unit): Seen {
        val seen = Seen()
        val disposable = Disposer.newDisposable()
        try {
            val bus = project.get().messageBus.connect(disposable)
            bus.subscribe(CommittedChangesCache.COMMITTED_TOPIC, object : CommittedChangesListener {
                override fun changesLoaded(location: RepositoryLocation, changes: List<CommittedChangeList>) {
                    seen.loads += changes.map { it.comment.trim() }
                }
            })
            bus.subscribe(Notifications.TOPIC, object : Notifications {
                override fun notify(notification: Notification) {
                    if (notification.groupId == "LibreCVS" && notification.type == NotificationType.WARNING) seen.warnings += notification.content
                }
            })
            run()
        } finally {
            Disposer.dispose(disposable)
        }
        return seen
    }

    /**
     * Applies [days] as the settings page does and waits for the ends of [reloads] reloads. The views are told of a load
     * without commits before and after each.
     */
    private fun change(days: Int, reloads: Int = 1) {
        val told = AtomicInteger()
        val connection = project.get().messageBus.connect()
        connection.subscribe(CommittedChangesCache.COMMITTED_TOPIC, object : CommittedChangesListener {
            override fun changesLoaded(location: RepositoryLocation, changes: List<CommittedChangeList>) {
                if (changes.isEmpty()) told.incrementAndGet()
            }
        })
        try {
            runInEdtAndWait { HistoryPeriod.apply(project.get(), days) }
            awaitCache(project.get())
            if (reloads == 0) settle()
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(20)
            while (told.get() < 2 * reloads && System.nanoTime() < deadline) settle(50)
            assertEquals(2 * reloads, told.get(), "announcements of a reload")
        } finally {
            connection.disconnect()
        }
    }

    /** Gives what runs in the background and on the UI thread [millis] to happen. */
    private fun settle(millis: Long = 1000) {
        Thread.sleep(millis)
        runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }
    }

    /**
     * Commits a change of the file of the working copy [of] from one of bob in a project of his own. An earlier commit of
     * his ([PREPARATION]) is updated into [of] first: the platform never lists a change to a file still at its import
     * revision as incoming.
     */
    private fun commitAsBob(of: Path, message: String) {
        val module = of.fileName.toString()
        val copy = session.checkout("bob", module, session.newDirectory("$module-bob"))
        session.mapToCvs(projectOfBob.get(), copy)
        for (text in listOf(PREPARATION, message)) {
            TestData.edit(copy.resolve("a.txt"), "$text\n".toByteArray())
            session.commit(projectOfBob.get(), listOf(copy.resolve("a.txt")), text)
            if (text == PREPARATION) session.update(project.get(), of)
        }
    }

    private fun incoming(): List<String> = cache.loadIncomingChanges(false).map { it.comment.trim() }

    /** The comments of the commits of [root] in the cache of the period in use, or null when that cache does not exist. */
    private fun cached(root: Path, vcs: AbstractVcs = CvsVcs2.getInstance(project.get())): Set<String>? =
        cachedChangesets(root, vcs)?.mapTo(mutableSetOf()) { it.comment.trim() }

    private fun changesets(root: Path): List<CommittedChangeList> = checkNotNull(cachedChangesets(root, CvsVcs2.getInstance(project.get())))

    private fun cachedChangesets(root: Path, vcs: AbstractVcs): List<CommittedChangeList>? {
        val provider = checkNotNull(vcs.committedChangesProvider)
        val file = BranchFixtures.virtualFile(root)
        val location = checkNotNull(provider.getLocationFor(VcsUtil.getFilePath(file)))
        return cache.getChanges(ChangeBrowserSettings(), file, vcs, 0, true, provider, location)
    }

    private fun imported(module: String) = setOf("Initial import of $module", "Initial revision")

    private fun <T> offline(root: Path, run: () -> T): T {
        val settings = CvsEntriesManager.getInstance().getCvsConnectionSettingsFor(BranchFixtures.virtualFile(root))
        settings.setOffline(true)
        try {
            return run()
        } finally {
            settings.setOffline(false)
        }
    }

    private fun workingCopy(module: String, importedAt: String, user: String = "alice"): Path =
        CommittedChangesFixtures.workingCopy(session, project.get(), module, importedAt, user)
}
