package by.devlab.cvs.errors

import com.intellij.cvsSupport2.CvsVcs2
import com.intellij.cvsSupport2.application.CvsEntriesManager
import com.intellij.cvsSupport2.connections.CvsEnvironment
import com.intellij.cvsSupport2.errorHandling.CvsException
import com.intellij.notification.NotificationType
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.FilePath
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.vcs.VcsException

/** Tells a command that sent nothing because a CVS root of its files is in offline mode from one that succeeded. */
object OfflineRoots {

    /** The CVS roots of [project] in offline mode, each once and without its password. */
    fun of(project: Project): List<String> {
        val entries = CvsEntriesManager.getInstance()
        return ProjectLevelVcsManager.getInstance(project).getRootsUnderVcs(CvsVcs2.getInstance(project))
            .map { entries.getCvsConnectionSettingsFor(it) }
            .filter { it.isValid && it.isOffline }
            .map { CvsErrorPresenter.rootWithoutPassword(it.cvsRootAsString) }
            .distinct()
    }

    /** One warning that names the CVS roots of [project] in offline mode, for which a refresh loads nothing; none without them. */
    @JvmStatic
    fun warn(project: Project) {
        val roots = of(project)
        if (roots.isEmpty()) return
        val text = (listOf(CvsErrorPresenter.OFFLINE) + roots.map { "Offline CVS root: $it" }).joinToString("\n")
        CvsErrorNotifier.notify(project, "CVS Root Is Offline", text, type = NotificationType.WARNING)
    }

    /**
     * The offline-root error for the first of [files] whose directory belongs to a CVS root in offline mode, or null
     * when none does. The login of such a root answers "no" without an error, so the command does not start and
     * reports nothing.
     */
    @JvmStatic
    fun error(files: Array<FilePath>): CvsException? {
        val entries = CvsEntriesManager.getInstance()
        for (file in files) {
            val existing = file.virtualFile
            val directory = (if (existing != null && existing.isDirectory) existing else file.virtualFileParent) ?: continue
            val settings = entries.getCvsConnectionSettingsFor(directory)
            // The settings of a directory without a readable CVS root (e.g. one the commit pruned) are not valid and
            // always answer "offline".
            if (settings.isValid && settings.isOffline) return CvsException(CvsErrorPresenter.OFFLINE, settings.cvsRootAsString)
        }
        return null
    }

    /**
     * The offline-root error of a command whose login answered "no": null when the login [reported] an error itself,
     * else the error for the first of [roots] that is valid and in offline mode, else null (e.g. a login wait that
     * was interrupted).
     */
    @JvmStatic
    fun notStarted(roots: Collection<CvsEnvironment>, reported: List<VcsException>): CvsException? {
        if (reported.isNotEmpty()) return null
        val offline = roots.firstOrNull { it.isValid && it.isOffline } ?: return null
        return CvsException(CvsErrorPresenter.OFFLINE, offline.cvsRootAsString)
    }
}
