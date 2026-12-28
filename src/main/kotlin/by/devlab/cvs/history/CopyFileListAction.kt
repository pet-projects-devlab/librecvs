package by.devlab.cvs.history

import by.devlab.cvs.branches.BranchStateService
import by.devlab.cvs.changeset.ChangesetMerger
import by.devlab.cvs.history.ChangesetFileList.WorkingCopy
import by.devlab.cvs.tagging.WeekTag
import by.devlab.cvs.team.TeamFeaturesSettings
import by.devlab.cvs.update.UpdateToChangesetAction
import com.intellij.cvsSupport2.changeBrowser.CvsChangeList
import com.intellij.notification.NotificationGroupManager
import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionUpdateThread
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.ide.CopyPasteManager
import com.intellij.openapi.progress.ProgressIndicator
import com.intellij.openapi.progress.Task
import com.intellij.openapi.project.DumbAwareAction
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.text.StringUtil
import com.intellij.openapi.vcs.VcsDataKeys
import java.awt.datatransfer.StringSelection
import java.nio.file.Path
import java.time.LocalDate

/**
 * "Copy File List" in the Repository view's context menu (repository-tags, requirement "Copy File List of a
 * changeset"): copies the files of the selected CVS changesets and those whose newest selected revision lacks the week
 * tag of its commit, reading the tags of the involved modules first when they are not loaded. It works on tags of its
 * own: with the tag display off none are ever loaded and each use reads them, and turning the display off meanwhile does
 * not change the text (team-features-settings design decision 15).
 */
class CopyFileListAction(
    private val commitDate: (CvsChangeList) -> LocalDate = { WeekTag.localDate(it.commitDate) },
) : DumbAwareAction() {

    override fun getActionUpdateThread(): ActionUpdateThread = ActionUpdateThread.BGT

    /** Shown for a CVS changeset selection of one or more changesets while its switch is on, and then enabled. */
    override fun update(e: AnActionEvent) {
        val lists = e.getData(VcsDataKeys.CHANGE_LISTS)
        val project = e.project
        e.presentation.isVisible = project != null && TeamFeaturesSettings.getInstance(project).copyFileList &&
            !lists.isNullOrEmpty() && lists.all { it is CvsChangeList }
        e.presentation.isEnabled = e.presentation.isVisible
    }

    override fun actionPerformed(e: AnActionEvent) {
        val project = e.project ?: return
        val lists = e.getData(VcsDataKeys.CHANGE_LISTS)
        if (lists.isNullOrEmpty() || !lists.all { it is CvsChangeList }) return
        val changesets = lists.map { it as CvsChangeList }
        val tags = HashMap<String, TagIndex>()
        for (root in changesets.map { it.environment.cvsRootAsString }) {
            RepositoryTags.getInstance(project).index(root)?.let { tags[root] = it }
        }
        val dates = changesets.map(commitDate)
        object : Task.Backgroundable(project, "Copying the file list", true) {
            override fun run(indicator: ProgressIndicator) {
                val failed = loadMissingTags(project, changesets, tags, indicator)
                indicator.checkCanceled()
                val base = project.basePath?.let { real(Path.of(it)) }
                val copies = HashMap<String, List<WorkingCopy>>()
                val selected = changesets.zip(dates).map { (changeset, date) ->
                    val root = changeset.environment.cvsRootAsString
                    val rootCopies = copies.getOrPut(root) { workingCopies(project, changeset) }
                    ChangesetFileList.Selected(root, changeset.fileRevisions, tags[root], date) { path ->
                        ChangesetFileList.displayPath(path, rootCopies, base)
                    }
                }
                val text = ChangesetFileList.text(selected)
                CopyPasteManager.getInstance().setContents(StringSelection(text))
                if (failed.isNotEmpty()) warn(project, failed)
            }
        }.queue()
    }

    /**
     * Reads, once each, the tags of every top-level module of [changesets] (per repository) whose tags are not in
     * [tags] (by CVS root) and adds them there; the modules that failed.
     */
    private fun loadMissingTags(
        project: Project, changesets: List<CvsChangeList>, tags: MutableMap<String, TagIndex>, indicator: ProgressIndicator,
    ): List<String> {
        val missing = changesets.flatMap { changeset ->
            val root = changeset.environment.cvsRootAsString
            changeset.fileRevisions.filterNot { it.removal() }.map { it.path() }
                .filter { tags[root]?.covers(it) != true }
                .map { Triple(root, it.trimStart('/').substringBefore('/'), changeset) }
        }.distinctBy { it.first to it.second }
        return missing.filter { (root, module, changeset) ->
            indicator.checkCanceled()
            indicator.text = "Loading the tags of $module"
            val loaded = RepositoryTags.getInstance(project).load(changeset.environment, module)
            if (loaded != null) tags[root] = (tags[root] ?: TagIndex.EMPTY).replacing(module, loaded)
            loaded == null
        }.map { it.second }.distinct()
    }

    /** The project's CVS working copies on the repository of [changeset] with their module paths. */
    private fun workingCopies(project: Project, changeset: CvsChangeList): List<WorkingCopy> =
        BranchStateService.getInstance(project).roots().map { it.path }
            .filter { UpdateToChangesetAction.sameRepository(it, changeset) }
            .mapNotNull { root -> ChangesetMerger.modulePath(root)?.let { WorkingCopy(real(root), it) } }

    private fun warn(project: Project, modules: List<String>) {
        NotificationGroupManager.getInstance().getNotificationGroup("LibreCVS")
            .createNotification(
                "Copy File List",
                StringUtil.escapeXmlEntities(
                    "The tags of ${modules.joinToString(", ")} could not be read: the not-tagged list may be incomplete."
                ),
                NotificationType.WARNING,
            )
            .notify(project)
    }

    /** [path] with its real name (long names, resolved links) when it exists, so that paths of one folder agree. */
    private fun real(path: Path): Path = try {
        path.toRealPath()
    } catch (_: Exception) {
        path.toAbsolutePath().normalize()
    }
}
