package by.devlab.cvs.errors

import by.devlab.cvs.CvsTestSession
import by.devlab.cvs.TestData
import by.devlab.cvs.branches.BranchFixtures
import com.intellij.cvsSupport2.application.CvsEntriesManager
import com.intellij.notification.Notification
import com.intellij.notification.NotificationType
import com.intellij.notification.Notifications
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionPlaces
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.AnActionResult
import com.intellij.openapi.actionSystem.CommonDataKeys
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.ex.AnActionListener
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.application.ApplicationManager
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
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.nio.file.Path
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * Capability error-reporting, requirement "Refresh of the committed changes names the offline roots", against the
 * throwaway server. The CVS roots of alice and bob differ, so one can be offline while the other is online.
 */
@TestApplication
class OfflineRefreshTest {

    companion object {
        @JvmField
        @RegisterExtension
        val session = CvsTestSession()

        const val REPOSITORY = "CommittedChanges.Refresh"
        const val INCOMING = "IncomingChanges.Refresh"
    }

    private val project = projectFixture(tempPathFixture(), openAfterCreation = true)

    @Test
    @DisplayName("Repository Refresh names the offline root")
    fun repositoryRefreshNamesTheOfflineRoot() {
        val one = workingCopy("alice", "refresh-one")
        workingCopy("alice", "refresh-two")

        // The button runs the action itself, the shortcut of the tab a wrapper of it.
        for (refresh in listOf(action(REPOSITORY), ActionUtil.wrap(REPOSITORY))) {
            val shown = notificationsOf { offline(one) { performed(refresh) } }

            assertNames(shown, "alice")
        }
    }

    @Test
    @DisplayName("Refresh loads the online root and names the offline one")
    fun refreshLoadsTheOnlineRootAndNamesTheOfflineOne() {
        val offline = workingCopy("alice", "refresh-offline")
        val online = workingCopy("bob", "refresh-online")
        CommittedChangesCache.getInstance(project.get()).refreshAllCaches()
        commit(offline, "commit on the offline root")
        commit(online, "commit on the online root")
        val loaded = CopyOnWriteArrayList<String>()
        val connection = project.get().messageBus.connect()
        connection.subscribe(CommittedChangesCache.COMMITTED_TOPIC, object : CommittedChangesListener {
            override fun changesLoaded(location: RepositoryLocation, changes: List<CommittedChangeList>) {
                changes.mapTo(loaded) { it.comment.trim() }
            }
        })

        try {
            val shown = notificationsOf {
                offline(offline) {
                    runInEdtAndWait { ActionUtil.performAction(action(INCOMING), event(action(INCOMING))) }
                    awaitCache()
                }
            }

            assertEquals(listOf("commit on the online root"), loaded.toList())
            assertNames(shown, "alice")
        } finally {
            connection.disconnect()
        }
    }

    @Test
    @DisplayName("Background refresh of an offline root stays quiet")
    fun backgroundRefreshOfAnOfflineRootStaysQuiet() {
        val copy = workingCopy("alice", "refresh-background")
        val cache = CommittedChangesCache.getInstance(project.get())
        cache.refreshAllCaches()

        val shown = notificationsOf {
            offline(copy) {
                cache.refreshAllCachesAsync(false, true)
                cache.refreshIncomingChangesAsync()
                awaitCache()
            }
        }

        assertEquals(emptyList<String>(), shown.map { it.content })
    }

    @Test
    @DisplayName("Refresh on online roots shows no notification")
    fun refreshOnOnlineRootsShowsNoNotification() {
        workingCopy("alice", "refresh-all-online")

        assertEquals(emptyList<String>(), notificationsOf { performed(action(REPOSITORY)) }.map { it.content })
    }

    /** One warning with the offline text that names the CVS root of [user] once and no other user's root. */
    private fun assertNames(shown: List<Notification>, user: String) {
        val notification = shown.singleOrNull() ?: throw AssertionError("notifications: ${shown.map { it.content }}")
        assertEquals(NotificationType.WARNING, notification.type)
        val lines = notification.content.split("<br>")
        assertEquals(CvsErrorPresenter.OFFLINE.replace(">", "&gt;"), lines.first())
        assertEquals(listOf(session.server.cvsRoot(user)), lines.drop(1).map { it.substringAfter(": ") })
        assertFalse(lines.drop(1).isEmpty())
    }

    private fun action(id: String): AnAction = checkNotNull(ActionManager.getInstance().getAction(id)) { "no action $id" }

    private fun event(action: AnAction): AnActionEvent = AnActionEvent.createEvent(
        action, SimpleDataContext.getSimpleContext(CommonDataKeys.PROJECT, project.get()), null, ActionPlaces.UNKNOWN,
        ActionUiKind.NONE, null,
    )

    /** What the IDE tells its listeners after [action] ran; the Repository action itself needs the open tool window. */
    private fun performed(action: AnAction) = runInEdtAndWait {
        ApplicationManager.getApplication().messageBus.syncPublisher(AnActionListener.TOPIC)
            .afterActionPerformed(action, event(action), AnActionResult.PERFORMED)
    }

    private fun notificationsOf(run: () -> Unit): List<Notification> {
        val shown = CopyOnWriteArrayList<Notification>()
        val connection = project.get().messageBus.connect()
        connection.subscribe(Notifications.TOPIC, object : Notifications {
            override fun notify(notification: Notification) {
                if (notification.groupId == "LibreCVS") shown += notification
            }
        })
        try {
            run()
            runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }
        } finally {
            connection.disconnect()
        }
        return shown
    }

    /** Waits until the refresh the test queued is over: the cache runs its tasks one after another. */
    private fun awaitCache() {
        val cache = CommittedChangesCache.getInstance(project.get())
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

    private fun <T> offline(root: Path, run: () -> T): T {
        val settings = CvsEntriesManager.getInstance().getCvsConnectionSettingsFor(BranchFixtures.virtualFile(root))
        settings.setOffline(true)
        try {
            return run()
        } finally {
            settings.setOffline(false)
        }
    }

    private fun workingCopy(user: String, module: String): Path {
        val seed = session.newDirectory("$module-seed")
        TestData.write(seed.resolve("a.txt"), "one\n".toByteArray())
        session.importModule(user, seed, module)
        val copy = session.checkout(user, module, session.newDirectory("$module-copy"))
        session.mapToCvs(project.get(), copy)
        return copy
    }

    private fun commit(copy: Path, message: String) {
        TestData.edit(copy.resolve("a.txt"), "$message\n".toByteArray())
        session.commit(project.get(), listOf(copy.resolve("a.txt")), message)
    }
}
