package by.devlab.cvs.history

import com.intellij.cvsSupport2.changeBrowser.CvsChangeList
import com.intellij.ide.DataManager
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.ActionUiKind
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.ex.ActionUtil
import com.intellij.openapi.actionSystem.impl.SimpleDataContext
import com.intellij.openapi.project.Project
import com.intellij.openapi.vcs.VcsBundle
import com.intellij.openapi.vcs.VcsDataKeys
import com.intellij.openapi.vcs.changes.committed.CommittedChangeListRenderer
import com.intellij.openapi.vcs.changes.committed.CommittedChangesTreeBrowser
import com.intellij.openapi.vcs.changes.issueLinks.IssueLinkRenderer
import com.intellij.openapi.vcs.changes.issueLinks.TreeLinkMouseListener
import com.intellij.openapi.vcs.versionBrowser.CommittedChangeList
import com.intellij.ui.SimpleTextAttributes
import com.intellij.util.text.DateFormatUtil
import java.awt.Font
import java.awt.FontMetrics
import javax.swing.JComponent

/**
 * Lays out a CVS row of the Repository list the way the platform's renderer does (label, branch, comment, committer and
 * date), but within the space the label leaves: the platform does not count the width of a decorator's icon and draws
 * the end of a long comment over the committer. It also draws a comment whole when not even its first word fits.
 */
class ChangesetRowRenderer(private val project: Project, private val decorator: TagRowDecorator) :
    CommittedChangeListRenderer(project, listOf(decorator)) {

    private val links = IssueLinkRenderer(project, this)

    override fun renderChangeList(tree: JComponent, changeList: CommittedChangeList) {
        if (changeList !is CvsChangeList) return super.renderChangeList(tree, changeList)
        val plain = tree.getFontMetrics(tree.font)
        val bold = tree.getFontMetrics(tree.font.deriveFont(Font.BOLD))
        val italic = tree.getFontMetrics(tree.font.deriveFont(Font.ITALIC))
        // Where the committer starts, as in the platform's renderer.
        val listWidth = tree.parent?.width ?: 100
        val column = listWidth - getRowX(myTree, 2) - dateWidth(plain) - bold.stringWidth(changeList.committerName) - 8
        var room = column - ipad.left

        val label = decorator.decorate(changeList)?.fitted(room - iconTextGap)
        if (label != null) {
            icon = label
            room -= label.iconWidth + iconTextGap
        }
        changeList.branch?.let { branch ->
            val text = cut("$branch ", italic, room)
            append(text, SimpleTextAttributes.GRAY_ITALIC_ATTRIBUTES)
            room -= italic.stringWidth(text)
        }
        appendComment(tree, changeList, plain, room)
        appendTextPadding(column)

        append(changeList.committerName, SimpleTextAttributes.REGULAR_BOLD_ATTRIBUTES)
        append(", " + DateFormatUtil.formatPrettyDateTime(changeList.commitDate), SimpleTextAttributes.REGULAR_ATTRIBUTES)
    }

    private fun appendComment(tree: JComponent, changeList: CvsChangeList, metrics: FontMetrics, room: Int) {
        val comment = getDescriptionOfChangeList(changeList.name.trim())
        if (comment.isEmpty()) {
            append(cut(VcsBundle.message("committed.changes.empty.comment"), metrics, room), SimpleTextAttributes.GRAYED_ATTRIBUTES)
            return
        }
        if (metrics.stringWidth(comment) < room) {
            links.appendTextWithLinks(comment)
            return
        }
        val more = VcsBundle.message("changes.browser.details.marker")
        // With a space before the committer too.
        val moreRoom = metrics.stringWidth(" $more ")
        val start = cutAtWord(comment, metrics, room - moreRoom)
        if (start.isEmpty()) {
            // Not even a letter fits beside the link: the link alone, or nothing.
            if (moreRoom <= room) append(more, SimpleTextAttributes.LINK_ATTRIBUTES, details(tree, changeList))
            else append("", SimpleTextAttributes.REGULAR_ATTRIBUTES)
            return
        }
        links.appendTextWithLinks(start)
        append(" ", SimpleTextAttributes.REGULAR_ATTRIBUTES)
        append(more, SimpleTextAttributes.LINK_ATTRIBUTES, details(tree, changeList))
    }

    /** What a click on the link of a cut comment runs: the IDE's own Show Details, for this changeset. */
    private fun details(tree: JComponent, changeList: CvsChangeList) = Runnable {
        val action = ActionManager.getInstance().getAction("CommittedChanges.Details") ?: return@Runnable
        val context = SimpleDataContext.builder().setParent(DataManager.getInstance().getDataContext(tree))
            .add(VcsDataKeys.CHANGE_LISTS, arrayOf(changeList))
            .build()
        ActionUtil.performAction(action, AnActionEvent.createEvent(action, context, null, "CommittedChangesTree", ActionUiKind.NONE, null))
    }

    private fun dateWidth(metrics: FontMetrics): Int = listOf(
        ", Yesterday 00:00 PM ", ", 00/00/00 00:00 PM ", DateFormatUtil.formatPrettyDateTime(DateFormatUtil.getSampleDateTime()),
    ).maxOf(metrics::stringWidth)

    companion object {
        /** Lets the list of [browser] show its rows, and find the links in them, with this renderer. */
        fun install(project: Project, browser: CommittedChangesTreeBrowser, decorator: TagRowDecorator) {
            val tree = browser.changesTree
            tree.cellRenderer = ChangesetRowRenderer(project, decorator)
            // The platform's listener looks for the links where its own renderer would draw them.
            tree.mouseListeners.filterIsInstance<TreeLinkMouseListener>().forEach { it.uninstall(tree) }
            tree.mouseMotionListeners.filterIsInstance<TreeLinkMouseListener>().forEach(tree::removeMouseMotionListener)
            TreeLinkMouseListener(ChangesetRowRenderer(project, decorator)).installOn(tree)
        }

        /** [text], or as much of its start as fits into [room] with an ellipsis after it; empty when nothing does. */
        fun cut(text: String, metrics: FontMetrics, room: Int): String {
            if (metrics.stringWidth(text) <= room) return text
            val length = fittingLength(text, metrics, room - metrics.stringWidth("…"))
            return if (length > 0) text.substring(0, length).trimEnd() + "…" else ""
        }

        /** The whole words of [text] that fit into [room]; the start of its first word with an ellipsis when none does. */
        private fun cutAtWord(text: String, metrics: FontMetrics, room: Int): String {
            val end = text.lastIndexOf(' ', fittingLength(text, metrics, room))
            return if (end > 0) text.substring(0, end) else cut(text, metrics, room)
        }

        private fun fittingLength(text: String, metrics: FontMetrics, room: Int): Int {
            var low = 0
            var high = text.length
            while (low < high) {
                val middle = (low + high + 1) / 2
                if (metrics.stringWidth(text.substring(0, middle)) <= room) low = middle else high = middle - 1
            }
            return if (low > 0 && text[low - 1].isHighSurrogate()) low - 1 else low
        }
    }
}
