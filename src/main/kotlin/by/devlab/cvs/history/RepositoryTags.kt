package by.devlab.cvs.history

import by.devlab.cvs.branches.CvsRunner
import by.devlab.cvs.errors.CvsErrorNotifier
import by.devlab.cvs.errors.CvsErrorPresenter
import by.devlab.cvs.team.TeamFeaturesListener
import by.devlab.cvs.team.TeamFeaturesSettings
import com.intellij.cvsSupport2.changeBrowser.CvsChangeList
import com.intellij.cvsSupport2.changeBrowser.CvsChangeList.FileRevision
import com.intellij.cvsSupport2.connections.CvsEnvironment
import com.intellij.cvsSupport2.connections.CvsRootProvider
import com.intellij.cvsSupport2.cvshandlers.CommandCvsHandler
import com.intellij.cvsSupport2.cvsoperations.common.CvsExecutionEnvironment
import com.intellij.cvsSupport2.cvsoperations.common.LocalPathIndifferentOperation
import com.intellij.cvsSupport2.cvsoperations.cvsLog.RlogCommand
import com.intellij.notification.Notification
import com.intellij.openapi.Disposable
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.components.Service
import com.intellij.openapi.diagnostic.logger
import com.intellij.openapi.progress.EmptyProgressIndicator
import com.intellij.openapi.progress.ProcessCanceledException
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.ProgressManager
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vcs.VcsException
import org.jetbrains.annotations.TestOnly
import org.netbeans.lib.cvsclient.command.Command
import org.netbeans.lib.cvsclient.command.log.LogInformation
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/**
 * The shown tags of the project's CVS roots for the Repository view (repository-tags design decisions 11, 12, 14, 17).
 *
 * Per CVS root (`CvsEnvironment.getCvsRootAsString()`) it keeps a [TagIndex] snapshot, replaced as a whole, read by
 * the row decorator, the Tags column and the changed-files tree. A history load reads the tags of its module with one
 * header-only `rlog -h` in the background, only while a Repository panel is open; tagging corrects them in place.
 *
 * While the tag display is off ([TeamFeaturesSettings.showTags]) it answers as if nothing was ever loaded, which is what
 * the views show then; turning the display off forgets the loaded tags (team-features-settings design decisions 9, 10).
 */
@Service(Service.Level.PROJECT)
class RepositoryTags(private val project: Project) : Disposable {

    private val indices = ConcurrentHashMap<String, TagIndex>()
    private val panels = ConcurrentHashMap<String, AtomicInteger>()
    private val listeners = CopyOnWriteArrayList<() -> Unit>()
    private val pending = ConcurrentHashMap.newKeySet<CompletableFuture<Unit>>()
    private val loads = AtomicInteger()

    /** The indicators of the reads of [reload] that have not ended: turning the display off cancels them. */
    private val running = ConcurrentHashMap.newKeySet<ProgressIndicator>()

    /** The open failure notification of a tag read, by CVS root and module. */
    private val failures = ConcurrentHashMap<Pair<String, String>, Notification>()

    private val displayed: Boolean get() = TeamFeaturesSettings.getInstance(project).showTags

    init {
        project.messageBus.connect(this).subscribe(TeamFeaturesListener.TOPIC, TeamFeaturesListener { if (!displayed) displayTurnedOff() })
    }

    /**
     * Cancels the running reads, so that the server does not work for nothing, and forgets the loaded tags, so that old
     * ones do not appear when the display is turned on again.
     */
    private fun displayTurnedOff() {
        running.forEach { it.cancel() }
        indices.clear()
        failures.keys.forEach { failures.remove(it)?.expire() }
        changed()
    }

    /** The loaded tags of [root], or null when they were never loaded (or every load failed) or the display is off. */
    fun index(root: String): TagIndex? = if (displayed) indices[root] else null

    /** The text the row of [changeset] shows: empty while the tags of its root are not loaded. */
    fun rowText(changeset: CvsChangeList): String =
        index(changeset.environment.cvsRootAsString)?.rowText(changeset.fileRevisions).orEmpty()

    /** The shown tags of [file] of [changeset]; empty while the tags of its root are not loaded. */
    fun tagsOf(changeset: CvsChangeList, file: FileRevision): List<String> =
        index(changeset.environment.cvsRootAsString)?.tagsOf(file.path(), file.number()).orEmpty()

    /** Whether [file] of [changeset] is shown as untagged: never while the tags of its root are not loaded. */
    fun isUntagged(changeset: CvsChangeList, file: FileRevision): Boolean =
        index(changeset.environment.cvsRootAsString)?.isUntagged(file.path(), file.number(), file.removal()) ?: false

    /** A Repository panel showing [root] opened: history loads of that root read its tags from now on. */
    fun panelOpened(root: String) {
        panels.computeIfAbsent(root) { AtomicInteger() }.incrementAndGet()
    }

    /** A Repository panel showing [root] closed. */
    fun panelClosed(root: String) {
        panels[root]?.updateAndGet { maxOf(0, it - 1) }
    }

    /** Whether a Repository panel shows [root]. */
    private fun shown(root: String): Boolean = (panels[root]?.get() ?: 0) > 0

    /** The provider loaded the history of [module] of [environment]: reads its tags if a panel shows that root. */
    fun historyLoaded(environment: CvsEnvironment, module: String) {
        if (environment.isOffline || !shown(environment.cvsRootAsString)) return
        reload(environment, module)
    }

    /**
     * Reads the tags of every file of [module] with one `rlog -h` on a pooled thread; on success they replace that
     * module's paths in the root's snapshot and the listeners are told, on failure the root keeps what it had and the
     * user gets an error notification with Retry (no dialog). With the display off it reads nothing; turning the display
     * off cancels the read, which then changes and tells nothing.
     */
    fun reload(environment: CvsEnvironment, module: String): CompletableFuture<Unit> {
        val indicator = EmptyProgressIndicator()
        running += indicator
        // Only now: a display turned off after this check finds the indicator and cancels it.
        if (!displayed) {
            running -= indicator
            return CompletableFuture.completedFuture(Unit)
        }
        loads.incrementAndGet()
        val future = CompletableFuture<Unit>()
        pending += future
        future.whenComplete { _, _ -> pending -= future }
        ApplicationManager.getApplication().executeOnPooledThread {
            try {
                // Not runProcess: it starts the indicator, which forgets a cancel that came before.
                ProgressManager.getInstance().executeProcessUnderProgress({
                    load(environment, module, indicator) { failure -> notifyFailure(environment, module, failure, indicator) }
                }, indicator)
            } catch (_: ProcessCanceledException) {
                // The display was turned off.
            } finally {
                running -= indicator
                future.complete(Unit)
            }
        }
        return future
    }

    /**
     * Reads the tags of every file of [module] on the calling thread, also with the display off, and returns them, or null
     * when they could not be read; while the display is on the views get them too. A failure is logged and not notified:
     * the caller says itself what an incomplete read means. A cancel of the current progress indicator ends it with
     * [ProcessCanceledException].
     */
    fun load(environment: CvsEnvironment, module: String): TagIndex? = load(environment, module, null) {}

    /** [indicator] is that of a read for the display, null for another caller's. */
    private fun load(
        environment: CvsEnvironment, module: String, indicator: ProgressIndicator?, onFailure: (CvsRunner.Failure) -> Unit,
    ): TagIndex? = try {
        read(environment, module, indicator, onFailure)
    } catch (e: ProcessCanceledException) {
        throw e
    } catch (e: Throwable) {
        val cvsRoot = environment.cvsRootAsString
        val shownRoot = CvsErrorPresenter.rootWithoutPassword(cvsRoot)
        val details = CvsErrorPresenter.details(e, cvsRoot)
        // The messages of the failure may quote a password of the root: then the details stand in for the stack trace.
        if (shownRoot == cvsRoot) LOG.warn("Could not read the tags of $module from $shownRoot", e)
        else LOG.warn("Could not read the tags of $module from $shownRoot\n$details")
        onFailure(CvsRunner.Failure(CvsErrorPresenter.text(e), details))
        null
    }

    /** Whether the views may show what the read under [indicator] brings: not once the display was turned off. */
    private fun wanted(indicator: ProgressIndicator?): Boolean = displayed && indicator?.isCanceled != true

    /**
     * One error notification per root and module: a history load repeats the read, so a new failure closes the
     * notification of the previous one. Retry reads the tags of the same module again.
     */
    private fun notifyFailure(environment: CvsEnvironment, module: String, failure: CvsRunner.Failure, indicator: ProgressIndicator) {
        if (project.isDisposed || !wanted(indicator)) return
        val notification = CvsErrorNotifier.notify(project, "Cannot load the CVS tags", "$module: ${failure.text}", failure.details) {
            if (!project.isDisposed) reload(environment, module)
        }
        failures.put(environment.cvsRootAsString to module, notification)?.expire()
        // The display was turned off meanwhile and did not see this notification.
        if (!wanted(indicator)) notification.expire()
    }

    private fun read(
        environment: CvsEnvironment, module: String, indicator: ProgressIndicator?, onFailure: (CvsRunner.Failure) -> Unit,
    ): TagIndex? {
        if (project.isDisposed) return null
        val operation = TagsOperation(environment, module)
        val missing = mutableListOf<String>()
        val failure = CvsRunner.failure(project, CommandCvsHandler("Load tags", operation, false), offlineDetails = true, onMessage = { message ->
            if (CANNOT_FIND.matches(message.trim())) missing += message.trim()
        }) ?: missing.firstOrNull()?.let { CvsRunner.Failure(CvsErrorPresenter.text(VcsException(it)), it) }
        if (failure != null) {
            val shownRoot = CvsErrorPresenter.rootWithoutPassword(environment.cvsRootAsString)
            LOG.warn("Could not read the tags of $module from $shownRoot: ${failure.text}")
            onFailure(failure)
            return null
        }
        val loaded = TagIndex.build(operation.names)
        var shown = false
        indices.compute(environment.cvsRootAsString) { _, current ->
            // Checked in here: turning the display off clears the indices after it changed what this check sees.
            shown = wanted(indicator)
            if (shown) (current ?: TagIndex.EMPTY).replacing(module, loaded) else current
        }
        if (!shown) return loaded
        // The tags are read: a notification of an earlier failure of this read says nothing true any more.
        failures.remove(environment.cvsRootAsString to module)?.expire()
        changed()
        return loaded
    }

    /**
     * [tag] was put on the revisions [heads] (repository path → revision) of [root]: with [move] it leaves the other
     * revisions of those paths, otherwise only paths without it get it (design decisions 14, 17b). Skipped when the
     * root's tags were never loaded.
     */
    fun tagged(root: String, tag: String, heads: Map<String, String>, move: Boolean) {
        if (heads.isEmpty()) return
        val updated = indices.computeIfPresent(root) { _, index -> if (move) index.moved(tag, heads) else index.added(tag, heads) }
        if (updated != null) changed()
    }

    /** Calls [listener] (on any thread) whenever shown tags change, until [parent] is disposed. */
    fun addListener(parent: Disposable, listener: () -> Unit) {
        listeners += listener
        Disposer.register(parent) { listeners -= listener }
    }

    private fun changed() = listeners.forEach { it() }

    /** How many tag reads were started. */
    @get:TestOnly
    val loadCount: Int get() = loads.get()

    /** Waits for the tag reads started so far. */
    @TestOnly
    fun awaitLoads() {
        pending.toList().forEach { it.get(120, TimeUnit.SECONDS) }
    }

    /** Puts [index] as the loaded tags of [root]. */
    @TestOnly
    fun put(root: String, index: TagIndex) {
        indices[root] = index
        changed()
    }

    override fun dispose() {
        running.forEach { it.cancel() }
        listeners.clear()
    }

    /** `rlog -h <module>`: the symbolic names of every file, without `-S` (cvs 1.11 then drops every header) or `-N`. */
    private class TagsOperation(environment: CvsEnvironment, private val module: String) :
        LocalPathIndifferentOperation(environment) {
        /** Repository path → (tag, revision) pairs of every file read so far. */
        val names = HashMap<String, List<Pair<String, String>>>()

        override fun createCommand(root: CvsRootProvider, environment: CvsExecutionEnvironment): Command =
            RlogCommand().apply {
                setModuleName(module)
                setHeadersOnly(true)
                setNoTags(false)
                setSuppressEmptyHeaders(false)
            }

        override fun getOperationName(): String = "rlog"

        override fun fileInfoGenerated(info: Any?) {
            super.fileInfoGenerated(info)
            if (info !is LogInformation) return
            val path = TagIndex.repositoryPath(myEnvironment.repository, info.rcsFileName, module) ?: return
            names[path] = info.allSymbolicNames.map { it.name to it.revision }
        }
    }

    companion object {
        @JvmStatic
        fun getInstance(project: Project): RepositoryTags = project.getService(RepositoryTags::class.java)

        /** "cvs rlog: cannot find module `module' - ignored" (also from `cvs server`). */
        private val CANNOT_FIND = Regex("""\S+ [^:]+: cannot find module `.+' - ignored""")

        private val LOG = logger<RepositoryTags>()
    }
}
