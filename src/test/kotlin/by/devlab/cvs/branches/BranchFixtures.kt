package by.devlab.cvs.branches

import by.devlab.cvs.TestCvsServer
import by.devlab.cvs.errors.CvsErrorNotifier
import by.devlab.vcs.FakeWorkingCopy
import com.intellij.cvsSupport2.CvsVcs2
import com.intellij.cvsSupport2.config.CvsApplicationLevelConfiguration
import com.intellij.notification.Notification
import com.intellij.notification.NotificationAction
import com.intellij.notification.Notifications
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.vcs.VcsDirectoryMapping
import com.intellij.openapi.vcs.changes.ChangeListManager
import com.intellij.openapi.vcs.changes.ChangeListManagerImpl
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.openapi.vfs.VfsUtilCore
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.testFramework.TestActionEvent
import com.intellij.testFramework.runInEdtAndWait
import org.junit.jupiter.api.Assertions.assertTrue
import org.netbeans.lib.cvsclient.connection.PServerPasswordScrambler
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.nio.file.attribute.FileTime
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.io.path.createDirectories
import kotlin.time.Duration.Companion.seconds

/** Shared setup of the branch-indicator tests: fake working copies mapped to CVS in a test project. */
object BranchFixtures {

    const val REPOSITORY = ":pserver:anonymous@cvs.example.invalid:/cvsroot"

    /** A fake working copy [name] under [parent] of module [name], on [tag] (a `CVS/Tag` line) or the trunk. */
    fun workingCopy(parent: Path, name: String, tag: String? = null): Path {
        val root = FakeWorkingCopy.write(parent.resolve(name).createDirectories(), REPOSITORY, name)
        if (tag != null) FakeWorkingCopy.tag(root, tag)
        return root
    }

    /** Replaces the CVS mappings of [project] with [dirs]. */
    fun mapToCvs(project: Project, vararg dirs: Path) {
        ProjectLevelVcsManager.getInstance(project).directoryMappings =
            dirs.map { VcsDirectoryMapping(virtualFile(it).path, CvsVcs2.getKey().name) }
    }

    /** The VFS file for [path], refreshed from disk first. */
    fun virtualFile(path: Path): VirtualFile =
        checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(path)) { "no VFS file for $path" }
            .also { it.refresh(false, it.isDirectory) }

    /**
     * Runs [action] while [project]'s change list cannot finish an update (it is frozen) and the local-changes check
     * waits only one second for it: the change list is still updating when the check reads it.
     */
    fun <T> stillUpdating(project: Project, action: () -> T): T {
        val manager = ChangeListManager.getInstance(project) as ChangeListManagerImpl
        val wait = LocalChanges.wait
        manager.freeze("test: the change list is still updating")
        LocalChanges.wait = 1.seconds
        try {
            return action()
        } finally {
            LocalChanges.wait = wait
            manager.unfreeze()
        }
    }

    /**
     * Keeps the IDE from writing saved files to disk in the background until closed: the VFS postpones those writes
     * (IntelliJ IDEA 2026.2 and later), and only a refresh or another flush runs them earlier. The writer is private to
     * the platform, hence the reflection.
     */
    fun holdFileWrites(): AutoCloseable {
        fun field(owner: Any, name: String): Any =
            owner.javaClass.getDeclaredField(name).apply { isAccessible = true }.get(owner)
        val writer = field(field(LocalFileSystem.getInstance(), "ioTasksExecutor"), "pendingTasksExecutor") as ExecutorService
        val held = CountDownLatch(1)
        val released = CountDownLatch(1)
        writer.execute {
            held.countDown()
            released.await(2, TimeUnit.MINUTES)
        }
        assertTrue(held.await(1, TimeUnit.MINUTES), "the background writer is held")
        return AutoCloseable { released.countDown() }
    }

    /** The project's branch state service after a full refresh. */
    fun refreshed(project: Project): BranchStateService =
        BranchStateService.getInstance(project).apply {
            refresh()
            awaitRefresh()
        }

    /**
     * Points every `CVS/Root` of [root] at a local [port] (by default a closed one), with a password for it so that no
     * login is asked.
     */
    fun unreachable(root: Path, port: Int = ServerSocket(0, 50, InetAddress.getLoopbackAddress()).use { it.localPort }) {
        val cvsRoot = ":pserver:alice@127.0.0.1:$port/cvsroot"
        for (file in rootFiles(root)) {
            replacedRoots.putIfAbsent(file, Files.readString(file))
            Files.writeString(file, "$cvsRoot\n")
        }
        // OpenCVS reads CVS/Root through the VFS, so the IDE must see the new files.
        virtualFile(root).refresh(false, true)
        val scrambled = PServerPasswordScrambler.getInstance().scramble(TestCvsServer.PASSWORD)
        val passwordFile = Path.of(CvsApplicationLevelConfiguration.getInstance().PATH_TO_PASSWORD_FILE)
        Files.writeString(passwordFile, "$cvsRoot $scrambled\n", StandardOpenOption.APPEND)
    }

    /** Puts back the `CVS/Root` files of [root] that [unreachable] replaced, so that the server can be reached again. */
    fun reachable(root: Path) {
        for (file in rootFiles(root)) replacedRoots.remove(file)?.let { Files.writeString(file, it) }
        virtualFile(root).refresh(false, true)
    }

    /** The `CVS/Root` files [unreachable] replaced, with what they held. */
    private val replacedRoots = ConcurrentHashMap<Path, String>()

    private fun rootFiles(root: Path): List<Path> = Files.walk(root).use { paths ->
        paths.filter { it.fileName.toString() == "Root" && it.parent.fileName.toString() == "CVS" }.toList()
    }

    /** Chooses the action [text] of [notification] on the UI thread, as a click on its link does. */
    fun click(notification: Notification, text: String) {
        val action = notification.actions.single { it.templateText == text } as NotificationAction
        runInEdtAndWait { action.actionPerformed(TestActionEvent.createTestEvent(), notification) }
    }

    /** The texts of [notification]'s actions, in order. */
    fun actions(notification: Notification): List<String?> = notification.actions.map { it.templateText }

    /** Chooses Show Details of [notification] and returns the text its window would show. */
    fun details(notification: Notification): String {
        val shown = mutableListOf<String>()
        val previous = CvsErrorNotifier.showDetails
        CvsErrorNotifier.showDetails = { _, details -> shown += details }
        try {
            click(notification, "Show Details")
        } finally {
            CvsErrorNotifier.showDetails = previous
        }
        return shown.single()
    }

    /**
     * Chooses Retry of [notification], waits until the branch operation it queues in [project] has ended and returns
     * the one notification that operation shows.
     */
    fun retried(project: Project, notification: Notification): Notification {
        val (_, next) = notified(project) { click(notification, "Retry") }
        assertTrue(notification.isExpired, "Retry closes its notification")
        awaitIdle(project)
        return next
    }

    /** Waits until no branch operation runs in [project]. */
    fun awaitIdle(project: Project) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(120)
        while (BranchOperations.getInstance(project).isRunning) {
            check(System.nanoTime() < deadline) { "the branch operation did not finish" }
            Thread.sleep(50)
        }
    }

    /** Runs [action] and returns its result with the one LibreCVS notification it shows in [project]. */
    fun <T> notified(project: Project, action: () -> T): Pair<T, Notification> {
        val shown = LinkedBlockingQueue<Notification>()
        val disposable = Disposer.newDisposable()
        try {
            project.messageBus.connect(disposable).subscribe(Notifications.TOPIC, object : Notifications {
                override fun notify(notification: Notification) {
                    if (notification.groupId == "LibreCVS") shown += notification
                }
            })
            val result = action()
            val notification = checkNotNull(shown.poll(60, TimeUnit.SECONDS)) { "no LibreCVS notification" }
            assertTrue(shown.poll(1, TimeUnit.SECONDS) == null, "more than one notification")
            return result to notification
        } finally {
            Disposer.dispose(disposable)
        }
    }

    /**
     * A file two folders deep in the unversioned folder `build` of [root], known to the VFS with an old timestamp;
     * [changeOnDisk] rewrites it on disk behind the VFS with the timestamp [NEW]. Whether the IDE took the change in
     * tells whether the root was reloaded as a whole (targeted-post-update-refresh).
     */
    class BehindVfs(root: Path) {
        val file: Path = root.resolve("build/classes/out.txt")

        init {
            Files.createDirectories(file.parent)
            Files.writeString(file, "old\n")
            Files.setLastModifiedTime(file, FileTime.fromMillis(OLD))
            virtualFile(root).refresh(false, true)
            check(vfsTimestamp() == OLD) { "the VFS does not see $file" }
        }

        fun changeOnDisk() {
            Files.writeString(file, "new, longer\n")
            Files.setLastModifiedTime(file, FileTime.fromMillis(NEW))
        }

        /** The timestamp the VFS holds for [file], without reloading it. */
        fun vfsTimestamp(): Long = checkNotNull(LocalFileSystem.getInstance().findFileByNioFile(file)) { "no VFS file for $file" }.timeStamp

        companion object {
            const val OLD = 1_600_000_000_000L
            const val NEW = 1_700_000_000_000L
        }
    }

    /** The text the VFS holds for [path] (its cached content, unless a refresh saw the file change), with `\n` lines. */
    fun vfsText(path: Path): String =
        VfsUtilCore.loadText(checkNotNull(LocalFileSystem.getInstance().findFileByNioFile(path)) { "no VFS file for $path" })
            .replace("\r\n", "\n")
}
