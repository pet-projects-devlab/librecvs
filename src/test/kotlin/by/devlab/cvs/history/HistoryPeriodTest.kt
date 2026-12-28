package by.devlab.cvs.history

import by.devlab.cvs.CvsTestSession
import by.devlab.cvs.branches.BranchFixtures
import by.devlab.cvs.history.CommittedChangesFixtures.awaitCache
import by.devlab.cvs.history.CommittedChangesFixtures.daysAgo
import com.intellij.cvsSupport2.CvsVcs2
import com.intellij.cvsSupport2.application.CvsEntriesManager
import com.intellij.openapi.vcs.AbstractVcs
import com.intellij.openapi.vcs.changes.committed.CommittedChangesCache
import com.intellij.openapi.vcs.versionBrowser.ChangeBrowserSettings
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.vcsUtil.VcsUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.nio.file.Path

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
    }

    private val project = projectFixture(tempPathFixture(), openAfterCreation = true)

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

    /** Applies [days] as the settings page does and waits for what that starts. */
    private fun change(days: Int) {
        runInEdtAndWait { HistoryPeriod.apply(project.get(), days) }
        awaitCache(project.get())
    }

    /** The comments of the commits of [root] in the cache of the period in use, or null when that cache does not exist. */
    private fun cached(root: Path, vcs: AbstractVcs = CvsVcs2.getInstance(project.get())): Set<String>? {
        val provider = checkNotNull(vcs.committedChangesProvider)
        val file = BranchFixtures.virtualFile(root)
        val location = checkNotNull(provider.getLocationFor(VcsUtil.getFilePath(file)))
        return cache.getChanges(ChangeBrowserSettings(), file, vcs, 0, true, provider, location)?.mapTo(mutableSetOf()) { it.comment.trim() }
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
