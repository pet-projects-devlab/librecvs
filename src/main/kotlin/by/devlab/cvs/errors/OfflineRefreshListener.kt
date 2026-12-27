package by.devlab.cvs.errors

import com.intellij.notification.NotificationType
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.AnActionResult
import com.intellij.openapi.actionSystem.AnActionWrapper
import com.intellij.openapi.actionSystem.ex.AnActionListener

/**
 * Names the CVS roots in offline mode after the user ran Refresh on the Repository or the Incoming tab, which loads
 * nothing for them and reports nothing. It listens to the action because the committed changes provider cannot tell
 * that Refresh from a background one, which has to stay quiet.
 */
class OfflineRefreshListener : AnActionListener {

    override fun afterActionPerformed(action: AnAction, event: AnActionEvent, result: AnActionResult) {
        val project = event.project ?: return
        if (project.isDisposed) return
        // The shortcut of the Repository tab runs a wrapper, which has no id of its own.
        val refresh = if (action is AnActionWrapper) action.delegate else action
        if (ActionManager.getInstance().getId(refresh) !in REFRESH_ACTIONS) return
        val roots = OfflineRoots.of(project)
        if (roots.isEmpty()) return
        val text = (listOf(CvsErrorPresenter.OFFLINE) + roots.map { "Offline CVS root: $it" }).joinToString("\n")
        CvsErrorNotifier.notify(project, "CVS Root Is Offline", text, type = NotificationType.WARNING)
    }

    private companion object {
        val REFRESH_ACTIONS = setOf("CommittedChanges.Refresh", "IncomingChanges.Refresh")
    }
}
