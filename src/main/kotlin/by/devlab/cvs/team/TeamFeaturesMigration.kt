package by.devlab.cvs.team

import by.devlab.cvs.errors.CvsErrorNotifier
import com.intellij.cvsSupport2.config.CvsConfiguration
import com.intellij.cvsSupport2.cvsoperations.common.CvsRootDiscoveryState
import com.intellij.notification.NotificationAction
import com.intellij.notification.NotificationType
import com.intellij.openapi.options.ShowSettingsUtil
import com.intellij.openapi.project.Project

/**
 * The change from features that were always on to the switches of [TeamFeaturesSettings], once for each project: a
 * project that uses the weekly tag gets all switches turned on, and a project from before the switches is told about
 * them.
 */
object TeamFeaturesMigration {

    /** Called when CVS becomes active in [project], before the root discovery can store its first result. */
    @JvmStatic
    fun run(project: Project) {
        val settings = TeamFeaturesSettings.getInstance(project)
        if (settings.migrated) return
        settings.recordMigration()
        val weeklyTag = CvsConfiguration.getInstance(project).TAG_WITH_CURRENT_WEEK
        val usedBefore = weeklyTag || project.getService(CvsRootDiscoveryState::class.java).result != null
        if (weeklyTag) settings.update(showTags = true, copyFileList = true, weeklyTag = true, putOnTag = true)
        if (usedBefore) notify(project, if (weeklyTag) STAY_ON else NOW_OFF)
    }

    private fun notify(project: Project, text: String) {
        CvsErrorNotifier.notification("", text, type = NotificationType.INFORMATION)
            .addAction(NotificationAction.createSimpleExpiring("Open CVS Settings") {
                ShowSettingsUtil.getInstance().showSettingsDialog(project, SETTINGS_PAGE)
            })
            .notify(project)
    }

    /** The name of the page in the settings tree: the display name of the VCS. */
    private const val SETTINGS_PAGE = "CVS"

    private const val STAY_ON = "LibreCVS team features (tags, Copy File List, weekly tag, Put on Tag) stay on in this " +
        "project. You can turn them off in Settings > Version Control > CVS."
    private const val NOW_OFF = "LibreCVS team features (tags in the Repository tab, Copy File List, the weekly tag and " +
        "Put on Tag) are now off by default. Turn them on in Settings > Version Control > CVS."
}
