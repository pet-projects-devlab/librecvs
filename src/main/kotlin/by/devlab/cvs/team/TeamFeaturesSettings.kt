package by.devlab.cvs.team

import com.intellij.openapi.components.PersistentStateComponent
import com.intellij.openapi.components.Service
import com.intellij.openapi.components.State
import com.intellij.openapi.components.Storage
import com.intellij.openapi.components.StoragePathMacros
import com.intellij.openapi.project.Project
import com.intellij.util.messages.Topic

/**
 * The project's switches of the team workflow features (capability team-features), personal and off by default. They
 * are edited in the "Team workflow" group of the CVS settings page.
 */
@Service(Service.Level.PROJECT)
@State(name = "LibreCVS.TeamFeatures", storages = [Storage(StoragePathMacros.WORKSPACE_FILE)])
class TeamFeaturesSettings(private val project: Project) : PersistentStateComponent<TeamFeaturesSettings.Switches> {

    /** The stored form of the switches; a new one replaces it on each change. */
    class Switches {
        var showTags: Boolean = false
        var copyFileList: Boolean = false
    }

    @Volatile
    private var switches = Switches()

    /** Whether the Repository view shows the tags of commits and files, and reads them from the server for that. */
    val showTags: Boolean get() = switches.showTags

    /** Whether the Repository view's context menu offers Copy File List. */
    val copyFileList: Boolean get() = switches.copyFileList

    /** Sets the switches; when [showTags] changes, tells [TeamFeaturesListener.TOPIC] on the calling thread. */
    fun update(showTags: Boolean, copyFileList: Boolean) {
        val changed = showTags != this.showTags
        switches = Switches().also {
            it.showTags = showTags
            it.copyFileList = copyFileList
        }
        if (changed) project.messageBus.syncPublisher(TeamFeaturesListener.TOPIC).showTagsChanged()
    }

    override fun getState(): Switches = switches

    override fun loadState(state: Switches) {
        switches = state
    }

    companion object {
        @JvmStatic
        fun getInstance(project: Project): TeamFeaturesSettings = project.getService(TeamFeaturesSettings::class.java)
    }
}

/** Hears of a change of [TeamFeaturesSettings.showTags], once the new value is in effect. */
fun interface TeamFeaturesListener {
    fun showTagsChanged()

    companion object {
        @JvmField
        @Topic.ProjectLevel
        val TOPIC: Topic<TeamFeaturesListener> = Topic(TeamFeaturesListener::class.java, Topic.BroadcastDirection.NONE)
    }
}
