package by.devlab.cvs.history

import by.devlab.cvs.branches.BranchFixtures
import com.intellij.openapi.project.Project
import com.intellij.openapi.util.Pair
import com.intellij.openapi.vcs.AbstractVcs
import com.intellij.openapi.vcs.CachingCommittedChangesProvider
import com.intellij.openapi.vcs.ChangeListColumn
import com.intellij.openapi.vcs.CommittedChangesProvider
import com.intellij.openapi.vcs.FilePath
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.vcs.RepositoryLocation
import com.intellij.openapi.vcs.VcsDirectoryMapping
import com.intellij.openapi.vcs.history.VcsRevisionNumber
import com.intellij.openapi.vcs.impl.ProjectLevelVcsManagerImpl
import com.intellij.openapi.vcs.versionBrowser.ChangeBrowserSettings
import com.intellij.openapi.vcs.versionBrowser.ChangesBrowserSettingsEditor
import com.intellij.openapi.vcs.versionBrowser.CommittedChangeList
import com.intellij.openapi.vcs.versionBrowser.CommittedChangeListImpl
import com.intellij.openapi.vfs.VirtualFile
import com.intellij.util.AsynchConsumer
import java.io.DataInput
import java.io.DataOutput
import java.nio.file.Path
import java.util.Date

/** Another version control system with a cached history of one commit, [COMMENT], dated yesterday. */
class StubVcs(project: Project) : AbstractVcs(project, NAME) {

    private val provider = Provider()

    /** Runs while the history is loaded. */
    var onLoad: () -> Unit = {}

    override fun getDisplayName(): String = NAME

    override fun getCommittedChangesProvider(): CommittedChangesProvider<out CommittedChangeList, *> = provider

    class Location : RepositoryLocation {
        override fun toPresentableString(): String = "stub-repository"
        override fun getKey(): String = "stub-repository"
    }

    private inner class Provider : CachingCommittedChangesProvider<CommittedChangeListImpl, ChangeBrowserSettings> {
        override fun getFormatVersion(): Int = 1
        override fun getChangelistTitle(): String? = null
        override fun refreshIncomingWithCommitted(): Boolean = true
        override fun createFilterUI(showDateFilter: Boolean): ChangesBrowserSettingsEditor<ChangeBrowserSettings> =
            throw UnsupportedOperationException()

        override fun getLocationFor(root: FilePath): RepositoryLocation = Location()
        override fun getColumns(): Array<ChangeListColumn<*>> = emptyArray()
        override fun getUnlimitedCountValue(): Int = 0
        override fun getOneList(file: VirtualFile, number: VcsRevisionNumber): Pair<CommittedChangeListImpl, FilePath>? = null

        override fun getCommittedChanges(
            settings: ChangeBrowserSettings, location: RepositoryLocation, maxCount: Int,
        ): List<CommittedChangeListImpl> {
            onLoad()
            return if (settings.STRICTLY_AFTER) emptyList() else listOf(changeset(COMMENT, yesterday()))
        }

        override fun loadCommittedChanges(
            settings: ChangeBrowserSettings, location: RepositoryLocation, maxCount: Int,
            consumer: AsynchConsumer<in CommittedChangeList>,
        ) {
            getCommittedChanges(settings, location, maxCount).forEach(consumer::consume)
            consumer.finished()
        }

        override fun writeChangeList(stream: DataOutput, list: CommittedChangeListImpl) {
            stream.writeUTF(list.comment)
            stream.writeLong(list.commitDate.time)
        }

        override fun readChangeList(location: RepositoryLocation, stream: DataInput): CommittedChangeListImpl =
            changeset(stream.readUTF(), Date(stream.readLong()))

        private fun yesterday() = Date(System.currentTimeMillis() - 24L * 60 * 60 * 1000)

        private fun changeset(comment: String, date: Date) = CommittedChangeListImpl(comment, comment, "stub", 1, date, emptyList())
    }

    companion object {
        const val NAME = "StubVcs"
        const val COMMENT = "commit of the other version control system"

        /** Runs [test] while [root] of [project] is mapped to this version control system, next to the other mappings. */
        fun mapped(project: Project, root: Path, test: (StubVcs) -> Unit) {
            val manager = ProjectLevelVcsManager.getInstance(project) as ProjectLevelVcsManagerImpl
            val vcs = StubVcs(project)
            manager.registerVcs(vcs)
            try {
                manager.directoryMappings += VcsDirectoryMapping(BranchFixtures.virtualFile(root).path, NAME)
                test(vcs)
            } finally {
                manager.directoryMappings = manager.directoryMappings.filter { it.vcs != NAME }
                manager.unregisterVcs(vcs)
            }
        }
    }
}
