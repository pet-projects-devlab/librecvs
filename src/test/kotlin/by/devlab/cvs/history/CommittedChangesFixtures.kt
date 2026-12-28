package by.devlab.cvs.history

import by.devlab.cvs.CvsTestSession
import by.devlab.cvs.TestData
import com.intellij.openapi.components.SimplePersistentStateComponent
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.changes.committed.CommittedChangesCache
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.runInEdtAndWait
import org.junit.jupiter.api.Assertions.assertTrue
import java.nio.file.Files
import java.nio.file.Path
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Shared setup of the tests that read the platform's committed changes cache. */
object CommittedChangesFixtures {

    /** A working copy of a new [module] of [user], mapped to CVS, whose import the server dates [importedAt] (RCS format, UTC). */
    fun workingCopy(session: CvsTestSession, project: Project, module: String, importedAt: String, user: String = "alice"): Path {
        val seed = session.newDirectory("$module-seed")
        TestData.write(seed.resolve("a.txt"), "one\n".toByteArray())
        session.importModule(user, seed, module)
        val history = session.server.repositoryFile("$module/a.txt,v")
        history.toFile().setWritable(true)
        val text = Files.readString(history, Charsets.ISO_8859_1)
        Files.writeString(history, text.replace(Regex("date\\s+[0-9.]+;"), "date\t$importedAt;"), Charsets.ISO_8859_1)
        val copy = session.checkout(user, module, session.newDirectory("$module-copy"))
        session.mapToCvs(project, copy)
        return copy
    }

    /** The time [days] days ago in the format of an RCS file. */
    fun daysAgo(days: Long): String =
        LocalDateTime.now(ZoneOffset.UTC).minusDays(days).format(DateTimeFormatter.ofPattern("yyyy.MM.dd.HH.mm.ss"))

    /**
     * The days of the IDE's own cache settings dialog. The state class of the IDE is Kotlin-internal, so the tests reach
     * it by reflection.
     */
    fun initialDays(project: Project): Int {
        val state = state(project)
        return state.javaClass.getMethod("getInitialDays").invoke(state) as Int
    }

    fun setInitialDays(project: Project, days: Int) {
        val state = state(project)
        state.javaClass.getMethod("setInitialDays", Int::class.java).invoke(state, days)
    }

    private fun state(project: Project): Any {
        val cache: SimplePersistentStateComponent<*> = CommittedChangesCache.getInstance(project)
        return cache.state
    }

    /** Waits until the refresh the test queued is over: the cache runs its tasks one after another. */
    fun awaitCache(project: Project) {
        val cache = CommittedChangesCache.getInstance(project)
        // The first round trip lets a refresh that starts behind a check of the caches queue its tasks.
        repeat(3) {
            val done = CountDownLatch(1)
            cache.hasCachesForAnyRoot { done.countDown() }
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60)
            while (!done.await(50, TimeUnit.MILLISECONDS)) {
                assertTrue(System.nanoTime() < deadline, "the committed changes were not refreshed in time")
                runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }
            }
        }
    }
}
