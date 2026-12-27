package by.devlab.cvs.history

import by.devlab.cvs.CvsTestSession
import by.devlab.cvs.TestData
import by.devlab.cvs.branches.BranchFixtures
import com.intellij.cvsSupport2.application.CvsEntriesManager
import com.intellij.cvsSupport2.changeBrowser.CvsCommittedChangesProvider
import com.intellij.openapi.components.SimplePersistentStateComponent
import com.intellij.openapi.vcs.RepositoryLocation
import com.intellij.openapi.vcs.changes.committed.CommittedChangesCache
import com.intellij.openapi.vcs.changes.committed.CommittedChangesListener
import com.intellij.openapi.vcs.versionBrowser.CommittedChangeList
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.runInEdtAndWait
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.CopyOnWriteArrayList

/**
 * Capability cvs-operations, requirement "Refresh of an empty committed changes cache loads the initial period",
 * against the throwaway server.
 */
@TestApplication
class OfflineCacheTest {

    companion object {
        @JvmField
        @RegisterExtension
        val session = CvsTestSession()
    }

    private val project = projectFixture(tempPathFixture(), openAfterCreation = true)

    @Test
    @DisplayName("Online Refresh after an offline first Refresh loads the initial period")
    fun onlineRefreshAfterAnOfflineFirstRefreshLoadsTheInitialPeriod() {
        val copy = workingCopy("offline-first", "2001.02.03.04.05.06")
        TestData.edit(copy.resolve("a.txt"), "two\n".toByteArray())
        session.commit(project.get(), listOf(copy.resolve("a.txt")), "recent commit")
        val settings = CvsEntriesManager.getInstance().getCvsConnectionSettingsFor(BranchFixtures.virtualFile(copy))

        settings.setOffline(true)
        try {
            assertEquals(emptyList<String>(), refresh())
        } finally {
            settings.setOffline(false)
        }

        assertEquals(listOf("recent commit"), refresh())
    }

    @Test
    @DisplayName("Online root without commits in the initial period stays empty until the period covers one")
    fun onlineRootWithoutCommitsInTheInitialPeriodStaysEmptyUntilThePeriodCoversOne() {
        val sixtyDaysAgo = LocalDateTime.now(ZoneOffset.UTC).minusDays(60)
        workingCopy("quiet", sixtyDaysAgo.format(DateTimeFormatter.ofPattern("yyyy.MM.dd.HH.mm.ss")))
        setInitialDays(30)

        assertEquals(emptyList<String>(), refresh())
        assertEquals(emptyList<String>(), refresh())

        setInitialDays(90)
        assertEquals(setOf("Initial import of quiet", "Initial revision"), refresh().toSet())
    }

    @Test
    @DisplayName("Unreadable initial period falls back to 90 days")
    fun unreadableInitialPeriodFallsBackTo90Days() {
        for (missing in listOf(NoClassDefFoundError("state"), NoSuchMethodError("getInitialDays"))) {
            assertEquals(90, CvsCommittedChangesProvider.initialDays { throw missing })
        }
    }

    /** The state class of the IDE is Kotlin-internal, so the setting of the cache settings dialog is set by reflection. */
    private fun setInitialDays(days: Int) {
        val cache: SimplePersistentStateComponent<*> = CommittedChangesCache.getInstance(project.get())
        cache.state.javaClass.getMethod("setInitialDays", Int::class.java).invoke(cache.state, days)
    }

    /** The comments of the changesets one Refresh of all caches loaded. */
    private fun refresh(): List<String> {
        val loaded = CopyOnWriteArrayList<String>()
        val connection = project.get().messageBus.connect()
        connection.subscribe(CommittedChangesCache.COMMITTED_TOPIC, object : CommittedChangesListener {
            override fun changesLoaded(location: RepositoryLocation, changes: List<CommittedChangeList>) {
                changes.mapTo(loaded) { it.comment.trim() }
            }
        })
        try {
            CommittedChangesCache.getInstance(project.get()).refreshAllCaches()
            runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }
        } finally {
            connection.disconnect()
        }
        return loaded.toList()
    }

    /** A working copy of a new module whose import the server dates [importedAt] (RCS format, UTC). */
    private fun workingCopy(module: String, importedAt: String): Path {
        val seed = session.newDirectory("$module-seed")
        TestData.write(seed.resolve("a.txt"), "one\n".toByteArray())
        session.importModule("alice", seed, module)
        val history = session.server.repositoryFile("$module/a.txt,v")
        history.toFile().setWritable(true)
        val text = Files.readString(history, Charsets.ISO_8859_1)
        Files.writeString(history, text.replace(Regex("date\\s+[0-9.]+;"), "date\t$importedAt;"), Charsets.ISO_8859_1)
        val copy = session.checkout("alice", module, session.newDirectory("$module-copy"))
        session.mapToCvs(project.get(), copy)
        return copy
    }
}
