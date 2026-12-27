package by.devlab.cvs.history

import by.devlab.cvs.team.TeamFeaturesSettings
import by.devlab.vcs.FakeWorkingCopy
import com.intellij.cvsSupport2.changeBrowser.CvsChangeList
import com.intellij.cvsSupport2.changeBrowser.CvsCommittedChangesProvider
import com.intellij.cvsSupport2.config.CvsApplicationLevelConfiguration
import com.intellij.openapi.actionSystem.ActionGroup
import com.intellij.openapi.actionSystem.ActionManager
import com.intellij.openapi.actionSystem.AnAction
import com.intellij.openapi.actionSystem.AnActionEvent
import com.intellij.openapi.actionSystem.DefaultActionGroup
import com.intellij.openapi.actionSystem.Presentation
import com.intellij.openapi.actionSystem.ex.AnActionListener
import com.intellij.openapi.actionSystem.ex.CustomComponentAction
import com.intellij.openapi.actionSystem.impl.ActionToolbarImpl
import com.intellij.openapi.application.ApplicationManager
import com.intellij.openapi.util.Disposer
import com.intellij.openapi.vcs.FileStatus
import com.intellij.openapi.vcs.ProjectLevelVcsManager
import com.intellij.openapi.vcs.VcsDataKeys
import com.intellij.openapi.vcs.VcsDirectoryMapping
import com.intellij.openapi.vcs.changes.Change
import com.intellij.openapi.vcs.changes.ChangesUtil
import com.intellij.openapi.vcs.changes.committed.ChangeListFilteringStrategy
import com.intellij.openapi.vcs.changes.committed.CommittedChangeListDecorator
import com.intellij.openapi.vcs.changes.committed.CommittedChangeListsListener
import com.intellij.openapi.vcs.changes.committed.CommittedChangesBrowserUseCase
import com.intellij.openapi.vcs.changes.committed.CommittedChangesFilterComponent
import com.intellij.openapi.vcs.changes.committed.CommittedChangesFilterKey
import com.intellij.openapi.vcs.changes.committed.CommittedChangesTreeBrowser
import com.intellij.openapi.vcs.changes.committed.DecoratorManager
import com.intellij.openapi.vcs.changes.committed.ProjectCommittedChangesPanel
import com.intellij.openapi.vcs.changes.issueLinks.TreeLinkMouseListener
import com.intellij.openapi.vcs.changes.ui.ChangesTree
import com.intellij.openapi.vcs.changes.ui.VcsTreeModelData
import com.intellij.openapi.vfs.LocalFileSystem
import com.intellij.testFramework.PlatformTestUtil
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.ui.Graphics2DDelegate
import com.intellij.ui.JBColor
import com.intellij.ui.PopupHandler
import com.intellij.ui.SearchTextField
import com.intellij.ui.SimpleColoredComponent
import com.intellij.util.ui.UIUtil
import com.intellij.util.ui.tree.TreeUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotSame
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.awt.BorderLayout
import java.awt.Component
import java.awt.Cursor
import java.awt.Graphics
import java.awt.Graphics2D
import java.awt.Rectangle
import java.awt.event.MouseEvent
import java.awt.image.BufferedImage
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.util.function.Function
import javax.swing.JComponent
import javax.swing.JLabel
import javax.swing.JTree
import javax.swing.tree.DefaultMutableTreeNode
import javax.swing.tree.TreePath

/**
 * Capability repository-tags, requirements "Tags column" and "Changed files show the tags of their revision" (design
 * decisions 6-8): changesets built the way the committed-changes cache reads them, with tags put into
 * [RepositoryTags] by hand.
 */
@TestApplication
class RepositoryTagsViewTest {

    private val project = projectFixture(tempPathFixture(), openAfterCreation = true)

    @BeforeEach
    fun turnTheFeaturesOn() = TeamFeaturesSettings.getInstance(project.get()).update(showTags = true, copyFileList = true)

    private val tags: RepositoryTags get() = RepositoryTags.getInstance(project.get())

    @Test
    @DisplayName("Tags column matches the row")
    fun tagsColumnMatchesTheRow() {
        val changeset = changeset(file("m/a.txt", "1.2"), file("m/b.txt", "1.3"))
        tags.put(root(changeset), TagIndex.build(mapOf("m/a.txt" to listOf("TEST" to "1.2"))))

        val column = CvsCommittedChangesProvider(project.get()).columns.single { it.title == "Tags" }

        @Suppress("UNCHECKED_CAST")
        assertEquals("TEST · 1 untagged", (column as com.intellij.openapi.vcs.ChangeListColumn<CvsChangeList>).getValue(changeset))
    }

    @Test
    @DisplayName("No Tags column with the display off")
    fun noTagsColumnWithTheDisplayOff() {
        val provider = CvsCommittedChangesProvider(project.get())
        val columns = provider.columns.map { it.title }

        showTags(false)

        assertEquals(columns - "Tags", provider.columns.map { it.title })
    }

    @Test
    @DisplayName("Tags from before are not shown again")
    fun tagsFromBeforeAreNotShownAgain() {
        val changeset = changeset(file("m/a.txt", "1.2"), file("m/b.txt", "1.3"))
        tags.put(root(changeset), TagIndex.build(mapOf("m/a.txt" to listOf("TEST" to "1.2"))))

        showTags(false)
        showTags(true)

        assertEquals("", tags.rowText(changeset))
        assertEquals(listOf(FileStatus.MODIFIED, FileStatus.MODIFIED), changeset.changes.map { it.fileStatus })
    }

    @Test
    @DisplayName("Display off shows no tags")
    fun displayOffShowsNoTags() {
        val changeset = changeset(file("m/a.txt", "1.2"), file("m/b.txt", "1.3"))
        val index = TagIndex.build(mapOf("m/a.txt" to listOf("TEST" to "1.2")))
        onPanel { view ->
            tags.put(root(changeset), index)
            view.load(changeset)
            view.showRows(800) { rows -> assertEquals("TEST · 1 untaggedmessage", rows.single().before) }
            TreeUtil.selectNode(view.tree, view.nodes().single())
            view.awaitFiles("a.txt TEST", "b.txt red")

            showTags(false)

            view.awaitFiles("a.txt", "b.txt")
            view.showRows(800) { rows -> assertEquals("message", rows.single().before) }
            view.createFileField()

            // Tags also change while no commit is selected.
            view.tree.clearSelection()
            view.awaitFiles()
            showTags(true)
            tags.put(root(changeset), index)
            PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue()
            view.awaitFiles()
        }
        // And after the view is closed.
        showTags(false)
        runInEdtAndWait { PlatformTestUtil.dispatchAllInvocationEventsInIdeEventQueue() }
    }

    @Test
    @DisplayName("Files follow tags that arrive later")
    fun filesFollowTagsThatArriveLater() = onPanel { view ->
        val changeset = changeset(file("m/a.txt", "1.2"), file("m/b.txt", "1.3"), file("m/dir/c.txt", "1.4"))
        view.load(changeset)
        TreeUtil.selectNode(view.tree, view.nodes().single())
        view.awaitFiles("a.txt", "b.txt", "c.txt")
        view.selectFile("a.txt")
        view.collapseFolderOf("c.txt")

        tags.put(root(changeset), TagIndex.build(mapOf("m/a.txt" to listOf("TEST" to "1.2"))))

        view.awaitFiles("a.txt TEST", "b.txt red", "c.txt red")
        assertEquals(listOf("a.txt"), view.selectedFiles())
        assertFalse(view.isFolderExpanded("c.txt"), "the collapsed folder stays collapsed")
        assertTrue(view.isFolderExpanded("a.txt"), "the expanded folder stays expanded")
    }

    // The Repository panel installs the row decorator, repaints on new tags and removes it on dispose; the decorator
    // paints the row text, and nothing for an empty one.
    @Test
    @DisplayName("Row text painted on the commit row")
    fun rowTextPaintedOnTheCommitRow() {
        val manager = RecordingDecoratorManager()
        val auxiliary = CvsCommittedChangesProvider(project.get()).createActions(manager, null)
        val tagged = changeset(file("m/a.txt", "1.2"))
        val other = changeset(file("m/gone.txt", "1.2", "dead"))

        tags.put(root(tagged), TagIndex.build(mapOf("m/a.txt" to listOf("TEST" to "1.2"))))
        ApplicationManager.getApplication().invokeAndWait {}
        val installed = manager.decorators.toList()
        val repaints = manager.repaints

        assertTrue(installed.single() is TagRowDecorator, "$installed")
        assertTrue(repaints > 0, "the view is repainted when new tags arrive")
        val decorator = installed.single()
        assertEquals("TEST", (decorator.decorate(tagged) as TagRowDecorator.TextIcon).text)
        assertTrue(decorator.decorate(tagged)!!.iconWidth > 0)
        assertNull(decorator.decorate(other), "nothing for an empty row text")

        checkNotNull(auxiliary).calledOnViewDispose.run()

        assertEquals(emptyList<CommittedChangeListDecorator>(), manager.decorators)
    }

    @Test
    @DisplayName("Tagged file shows its tags")
    fun taggedFileShowsItsTags() {
        val changeset = changeset(file("m/a.txt", "1.2"))
        tags.put(root(changeset), TagIndex.build(mapOf("m/a.txt" to listOf("TEST" to "1.2", "D482026" to "1.2"))))

        val change = changeset.changes.single()

        assertEquals("D482026, TEST", change.getOriginText(project.get()))
        assertEquals(FileStatus.MODIFIED, change.fileStatus)
    }

    @Test
    @DisplayName("Untagged file is red")
    fun untaggedFileIsRed() {
        val changeset = changeset(file("m/b.txt", "1.3"))
        tags.put(root(changeset), TagIndex.build(mapOf("m/a.txt" to listOf("TEST" to "1.2"))))

        val change = changeset.changes.single()

        assertEquals(TaggedChange.UNTAGGED, change.fileStatus)
        assertEquals(JBColor.RED, change.fileStatus.color)
        assertNull(change.getOriginText(project.get()))
    }

    @Test
    @DisplayName("Removed file is not red")
    fun removedFileIsNotRed() {
        val changeset = changeset(file("m/gone.txt", "1.2", "dead"))
        tags.put(root(changeset), TagIndex.build(mapOf("m/a.txt" to listOf("TEST" to "1.2"))))

        assertEquals(FileStatus.DELETED, changeset.changes.single().fileStatus)
    }

    @Test
    @DisplayName("Nothing shown before the tags are loaded")
    fun nothingShownBeforeTheTagsAreLoaded() {
        val changeset = changeset(file("m/b.txt", "1.3"), file("m/c.txt", "1.1", added = true))

        assertEquals(listOf(FileStatus.MODIFIED, FileStatus.ADDED), changeset.changes.map { it.fileStatus })
        assertEquals(listOf(null, null), changeset.changes.map { it.getOriginText(project.get()) })
        assertEquals("", tags.rowText(changeset))
    }

    // The platform builds the Repository tab's changeset context menu from the CommittedChangesToolbar group, the popup
    // actions the VCS provider returns for the panel and Copy Revision Number; the test takes the group of the popup
    // handler the platform installed on the panel's changes tree, not a group named in plugin.xml.
    @Test
    @DisplayName("Copy File List in the context menu only")
    fun copyFileListInTheContextMenuOnly() {
        runInEdtAndWait {
            val panel = ProjectCommittedChangesPanel(project.get(), CvsCommittedChangesProvider(project.get()))
            try {
                val popup = actionIds(treePopupGroup(panel))
                val expected = listOf(
                    "LibreCVS.PutOnTag", "LibreCVS.UpdateToChangeset", "LibreCVS.MergeChangeset",
                    "LibreCVS.UndoChangeset", "LibreCVS.CopyFileList",
                )
                val start = popup.indexOf(expected.first())
                assertTrue(start >= 0, "no Put on Tag in the context menu: $popup")
                assertEquals(expected, popup.subList(start, minOf(popup.size, start + expected.size)), "$popup")

                val toolbars = UIUtil.findComponentsOfType(panel, ActionToolbarImpl::class.java)
                    .filter { it.place == "CommittedChangesTree" }
                assertEquals(1, toolbars.size, "the Repository toolbar")
                val toolbar = actionIds(toolbars.single().actionGroup)
                assertTrue("LibreCVS.UndoChangeset" in toolbar, "$toolbar")
                assertTrue("LibreCVS.CopyFileList" !in toolbar, "$toolbar")
            } finally {
                Disposer.dispose(panel)
            }
        }
    }

    @Test
    @DisplayName("File field finds changesets by file name or path")
    fun fileFieldFindsChangesetsByFileNameOrPath() = onPanel { view ->
        view.load(
            changeset(file("m/billing/InvoiceForm/App.jsp", "1.2"), message = "billing"),
            changeset(file("m/Other.txt", "1.3"), message = "other"),
        )
        // Mapped after the panel opened, so that the panel reads no tags from a server that does not exist.
        mapModuleTo("web")

        for (text in listOf("app.jsp", "billing/InvoiceForm", " billing\\invoiceform ", "m/billing", "/web/billing/")) {
            view.typeFile("")
            view.awaitShown("billing", "other")
            view.typeFile(text)
            view.awaitShown("billing")
        }
        view.typeFile("web/other")
        view.awaitShown("other")
        view.typeFile("nowhere.txt")
        view.awaitShown()

        // A toolbar too narrow for the field shows it once more in its overflow popup: another field with the same text.
        val inPopup = view.createFileField()
        assertNotSame(view.fileField, inPopup)
        assertEquals("nowhere.txt", inPopup.text)
        inPopup.textEditor.text = "app.jsp"
        assertEquals("app.jsp", view.fileField.text)
        view.awaitShown("billing")
    }

    @Test
    @DisplayName("File field works together with the IDE's search")
    fun fileFieldWorksTogetherWithTheIdeSearch() = onPanel { view ->
        view.load(
            changeset(file("m/a.txt", "1.2"), message = "login fix"),
            changeset(file("m/a.txt", "1.3"), message = "report"),
            changeset(file("m/b.txt", "1.2"), message = "login page"),
        )

        view.typeIdeSearch("login")
        view.awaitShown("login fix", "login page")
        view.typeFile("a.txt")
        view.awaitShown("login fix")
        view.typeIdeSearch("")
        view.awaitShown("login fix", "report")
        view.typeIdeSearch("login")
        view.awaitShown("login fix")
        view.typeFile("")
        view.awaitShown("login fix", "login page")
    }

    @Test
    @DisplayName("Clearing the File field restores the list")
    fun clearingTheFileFieldRestoresTheList() = onPanel { view ->
        view.load(changeset(file("m/a.txt", "1.2"), message = "a"), changeset(file("m/b.txt", "1.2"), message = "b"))

        for (empty in listOf("", "  ")) {
            view.typeFile("a.txt")
            // Enter applies the text without the delay.
            view.fileField.textEditor.postActionEvent()
            assertEquals(listOf("a"), view.shown())
            view.typeFile(empty)
            view.awaitShown("a", "b")
        }
    }

    @Test
    @DisplayName("Newly loaded changesets are filtered")
    fun newlyLoadedChangesetsAreFiltered() = onPanel { view ->
        view.load(changeset(file("m/a.txt", "1.2"), message = "a2"), changeset(file("m/b.txt", "1.2"), message = "b2"))
        view.typeFile("a.txt")
        view.awaitShown("a2")

        view.load(changeset(file("m/a.txt", "1.3"), message = "a3"), changeset(file("m/b.txt", "1.3"), message = "b3"))
        assertEquals(listOf("a3"), view.shown())

        view.browser.append(
            listOf(changeset(file("m/a.txt", "1.4"), message = "a4"), changeset(file("m/b.txt", "1.4"), message = "b4"))
        )
        assertEquals(listOf("a3", "a4"), view.shown())
    }

    @Test
    @DisplayName("Found changeset shows all its files")
    fun foundChangesetShowsAllItsFiles() = onPanel { view ->
        view.load(
            changeset(file("m/a.txt", "1.2"), file("m/b.txt", "1.2"), message = "both"),
            changeset(file("m/c.txt", "1.2"), message = "c"),
        )
        view.typeFile("a.txt")
        view.awaitShown("both")

        TreeUtil.selectNode(view.tree, view.nodes().single())

        PlatformTestUtil.waitWithEventsDispatching(
            { "changed files: ${view.changedFiles()}" }, { view.changedFiles() == listOf("a.txt", "b.txt") }, 10,
        )
    }

    @Test
    @DisplayName("File field is three times as wide")
    fun fileFieldIsThreeTimesAsWide() = onPanel { view ->
        for (scale in listOf(1, 2)) {
            view.showToolbar(scale) { row ->
                row.resize(row.leastWidth + 3 * row.tenColumns)
                assertEquals(3 * row.tenColumns, row.field.width, "font scale $scale")
            }
            // The overflow popup creates a field of its own and gives it the width it asks for.
            val inPopup = view.createFileField()
            inPopup.textEditor.font = inPopup.textEditor.font.let { it.deriveFont(it.size2D * scale) }
            inPopup.parent.apply { size = preferredSize }.doLayout()
            assertEquals(3 * tenColumns(scale), inPopup.width, "in the popup, font scale $scale")
        }
    }

    @Test
    @DisplayName("File field shrinks and grows with the view")
    fun fileFieldShrinksAndGrowsWithTheView() = onPanel { view ->
        for (scale in listOf(1, 2)) {
            view.showToolbar(scale) { row ->
                val full = 2 * row.tenColumns
                val narrower = listOf(full + 200, full + 10, full - 10, row.tenColumns, 10, 1, 0)
                for (extra in narrower + narrower.reversed()) {
                    row.resize(row.leastWidth + extra)

                    val step = "font scale $scale, row ${row.width}, least ${row.leastWidth}"
                    assertEquals(row.toolbar.components.toList(), row.visible(), step)
                    assertEquals(minOf(row.width - row.leastWidth, full) + row.tenColumns, row.field.width, step)
                    assertEquals(row.buttonsAtFirst, row.buttons(), step)
                    assertEquals(row.ideSearch.preferredSize.width, row.ideSearch.width, step)
                }
            }
        }
    }

    @Test
    @DisplayName("Narrow toolbar keeps the other controls")
    fun narrowToolbarKeepsTheOtherControls() = onPanel { view ->
        view.showToolbar(1) { row ->
            for (missing in listOf(1, 60)) {
                row.resize(row.leastWidth - missing)

                assertEquals(row.toolbar.components.toList() - row.file, row.visible(), "row ${row.width}, least ${row.leastWidth}")
                assertEquals(row.buttonsAtFirst, row.buttons())
                assertEquals(row.ideSearch.preferredSize.width, row.ideSearch.width)
            }
            row.resize(row.leastWidth)
            assertTrue(row.file in row.visible(), "the field comes back when its least width fits")
        }
    }

    @Test
    @DisplayName("Long comment is cut before the committer")
    fun longCommentIsCutBeforeTheCommitter() = onRows(LONG) { view, rows ->
        for (width in listOf(1600, 1000, 800, 500)) {
            view.showRows(width) { drawn ->
                assertCommitterReadable(drawn, width)
                for ((label, row) in rows.zip(drawn)) {
                    assertTrue(row.before.startsWith(label), "width $width: $row")
                    val comment = row.before.removePrefix(label).trim()
                    assertTrue(comment.endsWith(" more…"), "width $width: $row")
                    assertTrue(row.texts.single { it.text == "more…" }.end <= row.committer.start - 2, "width $width: a gap in $row")
                    assertTrue(LONG.startsWith(comment.removeSuffix("more…").trim() + " "), "width $width: $row")
                }
            }
        }
    }

    @Test
    @DisplayName("Short comment is shown in full")
    fun shortCommentIsShownInFull() = onRows("short fix") { view, rows ->
        for (width in listOf(1600, 800)) {
            view.showRows(width) { drawn ->
                assertCommitterReadable(drawn, width)
                assertEquals(rows.map { it + "short fix" }, drawn.map { it.before }, "width $width")
            }
        }
    }

    @Test
    @DisplayName("Row without room for the comment")
    fun rowWithoutRoomForTheComment() = onRows("w".repeat(400)) { view, _ ->
        for (width in listOf(800, 500, 320, 280, 250, 230)) {
            view.showRows(width) { drawn -> assertCommitterReadable(drawn, width) }
        }
    }

    @Test
    @DisplayName("Link of a cut comment works")
    fun linkOfACutCommentWorks() = onRows(LONG) { view, _ ->
        view.showRows(800) { drawn ->
            for (row in drawn) {
                assertTrue(view.isLinkAt(row.texts.single { it.text == "more…" }), "$row")
                assertFalse(view.isLinkAt(row.committer), "$row")
            }
            val opened = mutableListOf<String?>()
            val connection = ApplicationManager.getApplication().messageBus.connect()
            try {
                connection.subscribe(AnActionListener.TOPIC, object : AnActionListener {
                    override fun beforeActionPerformed(action: AnAction, event: AnActionEvent) {
                        opened += ActionManager.getInstance().getId(action)
                        assertEquals(LONG, event.getData(VcsDataKeys.CHANGE_LISTS)?.single()?.comment)
                    }
                })
                view.click(drawn.last().texts.single { it.text == "more…" })
            } finally {
                connection.disconnect()
            }
            assertEquals(listOf<String?>("CommittedChanges.Details"), opened)
        }
    }

    /** Runs [test] on a panel with one changeset with [comment] for each row text the tags give: none, a tag, a count, both. */
    private fun onRows(comment: String, test: (RepositoryView, List<String>) -> Unit) = onPanel { view ->
        val changesets = listOf(
            changeset(file("m/gone.txt", "1.2", "dead"), message = comment),
            changeset(file("m/a.txt", "1.2"), message = comment),
            changeset(file("m/b.txt", "1.2"), message = comment),
            changeset(file("m/a.txt", "1.2"), file("m/b.txt", "1.2"), message = comment),
        )
        tags.put(root(changesets[0]), TagIndex.build(mapOf("m/a.txt" to listOf("D522026" to "1.2"))))
        view.load(*changesets.toTypedArray())
        test(view, listOf("", "D522026", "1 untagged", "D522026 · 1 untagged"))
    }

    /** Nothing is drawn over the committer and the date, which are drawn in full and at the same place in every row. */
    private fun assertCommitterReadable(rows: List<DrawnRow>, width: Int) {
        assertEquals(4, rows.size)
        for (row in rows) {
            assertEquals(rows.first().committer.start, row.committer.start, 1.0, "width $width: the committer of $row")
            for (text in row.texts.filter { it.start < row.committer.start }) {
                assertTrue(text.end <= row.committer.start + 1, "width $width: '${text.text}' over the committer in $row")
            }
            assertTrue(row.texts.last().text.startsWith(", "), "$row")
            assertTrue(row.texts.last().end <= width, "width $width: the date of $row")
        }
    }

    /** A text drawn in the changeset list, from [start] to [end] in the coordinates of the list, at the height [y]. */
    private data class DrawnText(val text: String, val start: Double, val end: Double, val y: Int)

    /** The texts of a changeset row from left to right as painted. */
    private data class DrawnRow(val texts: List<DrawnText>) {
        val committer: DrawnText get() = texts.last { it.text == "alice" }

        /** What is drawn before the committer. */
        val before: String get() = texts.takeWhile { it != committer }.joinToString("") { it.text }
    }

    /** Records the texts of the list row [row] painted on [graphics]. */
    private class TextRecorder(graphics: Graphics2D, private val row: Rectangle, private val texts: MutableList<DrawnText>) :
        Graphics2DDelegate(graphics) {

        override fun create(): Graphics = TextRecorder(myDelegate.create() as Graphics2D, row, texts)

        override fun drawString(text: String, x: Int, y: Int) = drawString(text, x.toFloat(), y.toFloat())

        override fun drawString(text: String, x: Float, y: Float) {
            val start = row.x + transform.translateX + x
            texts += DrawnText(text, start, start + font.getStringBounds(text, fontRenderContext).width, row.y + row.height / 2)
            myDelegate.drawString(text, x, y)
        }
    }

    /** The laid-out row of the toolbar and the IDE's search field, with the font of the File field [scale] times as large. */
    private class ToolbarRow(private val panel: JComponent, val toolbar: ActionToolbarImpl, val ideSearch: JComponent, scale: Int) {
        val file = toolbar.components.single { UIUtil.findComponentOfType(it as JComponent, SearchTextField::class.java) != null } as JComponent
        val field = checkNotNull(UIUtil.findComponentOfType(file, SearchTextField::class.java))
        val tenColumns = tenColumns(scale)

        init {
            field.textEditor.font = field.textEditor.font.let { it.deriveFont(it.size2D * scale) }
        }

        /** The width of the row in which everything fits with a ten-column File field. */
        val leastWidth: Int = run {
            val label = checkNotNull(UIUtil.findComponentOfType(file, JLabel::class.java))
            val gap = (file.layout as BorderLayout).hgap + file.insets.left + file.insets.right
            (toolbar.components.toList() - file).sumOf { it.preferredSize.width } + toolbar.insets.left + toolbar.insets.right +
                label.preferredSize.width + gap + tenColumns + ideSearch.preferredSize.width
        }

        val width: Int get() = toolbar.parent.width

        val buttonsAtFirst = run { resize(leastWidth + 1000); buttons() }

        fun visible(): List<Component> =
            toolbar.components.filter { Rectangle(0, 0, toolbar.width, toolbar.height).contains(it.bounds) }

        /** The places and sizes of everything on the toolbar but the File field. */
        fun buttons(): List<Rectangle> = (toolbar.components.toList() - file).map { it.bounds }

        /** Resizes the view until the row gets [width]. */
        fun resize(width: Int) {
            // The row gets a share of the view: it is above the list, beside the changed files. A pixel more for the view
            // is at most one more for the row.
            var missing = width - this.width
            while (missing != 0) {
                panel.setSize(panel.width + missing, 400)
                panel.validate()
                missing = width - this.width
            }
        }
    }

    /** A real Repository panel of the CVS provider and its two search fields. */
    private class RepositoryView(private val panel: JComponent) {
        val browser = checkNotNull(UIUtil.findComponentOfType(panel, CommittedChangesTreeBrowser::class.java))
        val tree: JTree = UIUtil.findComponentsOfType(panel, JTree::class.java).single { it.javaClass.simpleName == "ChangesBrowserTree" }
        private val changes = checkNotNull(UIUtil.findComponentOfType(panel, ChangesTree::class.java))
        private val ideSearch = checkNotNull(UIUtil.findComponentOfType(panel, CommittedChangesFilterComponent::class.java))

        /** The search field of the toolbar action labelled File; a headless toolbar does not lay its components out. */
        fun createFileField(): SearchTextField = UIUtil.findComponentsOfType(panel, ActionToolbarImpl::class.java)
            .single { it.place == "CommittedChangesTree" }
            .let { toolbar -> (toolbar.actionGroup as DefaultActionGroup).getChildActionsOrStubs().toList() }
            .filterIsInstance<CustomComponentAction>()
            .map { it.createCustomComponent(Presentation(), "CommittedChangesTree") }
            .firstOrNull { component -> UIUtil.findComponentsOfType(component, JLabel::class.java).any { it.text == "File:" } }
            ?.let { UIUtil.findComponentOfType(it, SearchTextField::class.java) }
            ?: error("no File field on the Repository toolbar")

        val fileField = createFileField()

        /** Runs [test] on the laid-out toolbar row. */
        fun showToolbar(fontScale: Int, test: (ToolbarRow) -> Unit) {
            val toolbar = UIUtil.findComponentsOfType(panel, ActionToolbarImpl::class.java).single { it.place == "CommittedChangesTree" }
            panel.addNotify()
            try {
                PlatformTestUtil.waitForFuture(toolbar.updateActionsAsync())
                test(ToolbarRow(panel, toolbar, ideSearch, fontScale))
            } finally {
                panel.removeNotify()
            }
        }

        /** Runs [test] on the changeset rows as painted in a list [width] pixels wide. */
        fun showRows(width: Int, test: (List<DrawnRow>) -> Unit) {
            panel.addNotify()
            try {
                // The list gets a share of the view.
                var missing = width
                while (missing != 0) {
                    panel.setSize(panel.width + missing, 400)
                    panel.validate()
                    missing = width - tree.parent.width
                }
                // The platform does this when the list hears that it was resized.
                TreeUtil.invalidateCacheAndRepaint(tree.ui)
                test(nodes().map { paint(TreePath(it.path)) })
            } finally {
                panel.removeNotify()
            }
        }

        private fun paint(path: TreePath): DrawnRow {
            val bounds = checkNotNull(tree.getPathBounds(path))
            val cell = tree.cellRenderer
                .getTreeCellRendererComponent(tree, path.lastPathComponent, false, false, true, tree.getRowForPath(path), false)
            cell.setBounds(0, 0, bounds.width, bounds.height)
            val texts = mutableListOf<DrawnText>()
            val graphics = BufferedImage(bounds.width, bounds.height, BufferedImage.TYPE_INT_ARGB).createGraphics()
            try {
                cell.paint(TextRecorder(graphics, bounds, texts))
            } finally {
                graphics.dispose()
            }
            return DrawnRow(texts.sortedBy { it.start })
        }

        fun click(text: DrawnText) {
            val x = ((text.start + text.end) / 2).toInt()
            val clicked = MouseEvent(tree, MouseEvent.MOUSE_CLICKED, 0L, 0, x, text.y, x, text.y, 1, false, MouseEvent.BUTTON1)
            tree.mouseMotionListeners.filterIsInstance<TreeLinkMouseListener>().forEach { it.onClick(clicked, 1) }
        }

        /** Whether the list shows the link cursor with the mouse over [text]. */
        fun isLinkAt(text: DrawnText): Boolean {
            val x = ((text.start + text.end) / 2).toInt()
            val moved = MouseEvent(tree, MouseEvent.MOUSE_MOVED, 0L, 0, x, text.y, x, text.y, 0, false, MouseEvent.NOBUTTON)
            tree.mouseMotionListeners.filterIsInstance<TreeLinkMouseListener>().forEach { it.mouseMoved(moved) }
            return tree.cursor.type == Cursor.HAND_CURSOR
        }

        fun load(vararg lists: CvsChangeList) = browser.setItems(lists.toList(), CommittedChangesBrowserUseCase.COMMITTED)

        fun typeFile(text: String) {
            fileField.textEditor.text = text
        }

        fun typeIdeSearch(text: String) {
            ideSearch.setFilter(text)
            ideSearch.filter()
        }

        fun nodes(): List<DefaultMutableTreeNode> =
            TreeUtil.treeNodeTraverser(tree.model.root as DefaultMutableTreeNode).filterIsInstance<DefaultMutableTreeNode>()
                .filter { it.userObject is CvsChangeList }

        /** The comments of the changesets in the list, sorted. */
        fun shown(): List<String> = nodes().map { (it.userObject as CvsChangeList).comment }.sorted()

        fun awaitShown(vararg comments: String) =
            PlatformTestUtil.waitWithEventsDispatching({ "shown: ${shown()}, not ${comments.toList()}" }, { shown() == comments.toList() }, 10)

        fun changedFiles(): List<String> =
            VcsTreeModelData.all(changes).userObjects(Change::class.java).map { ChangesUtil.getFilePath(it).name }.sorted()

        /** Waits until the changed-files tree draws exactly [files]: a name, its tags and `red` when it is in red. */
        fun awaitFiles(vararg files: String) =
            PlatformTestUtil.waitWithEventsDispatching({ "files: ${drawnFiles()}, not ${files.toList()}" }, { drawnFiles() == files.toList() }, 10)

        private fun drawnFiles(): List<String> = fileNodes().map { node ->
            val row = changes.getRowForPath(TreePath(node.path))
            val cell = changes.cellRenderer.getTreeCellRendererComponent(changes, node, false, false, true, row, false)
            val text = checkNotNull(UIUtil.findComponentOfType(cell as JComponent, SimpleColoredComponent::class.java))
            val fragments = text.iterator()
            val name = fragments.next()
            val red = fragments.textAttributes.fgColor == JBColor.RED
            val tag = "TEST".takeIf { it in text.getCharSequence(false).removePrefix(name) }
            listOfNotNull(name.trim(), tag, "red".takeIf { red }).joinToString(" ")
        }.sorted()

        fun selectFile(name: String) = TreeUtil.selectNode(changes, fileNode(name))

        fun selectedFiles(): List<String> =
            VcsTreeModelData.selected(changes).userObjects(Change::class.java).map { ChangesUtil.getFilePath(it).name }

        fun collapseFolderOf(name: String) {
            changes.collapsePath(folder(name))
            assertFalse(isFolderExpanded(name))
        }

        fun isFolderExpanded(name: String): Boolean = changes.isExpanded(folder(name))

        private fun folder(name: String) = TreePath(fileNode(name).path).parentPath

        private fun fileNode(name: String) = fileNodes().single { ChangesUtil.getFilePath(it.userObject as Change).name == name }

        private fun fileNodes(): List<DefaultMutableTreeNode> =
            TreeUtil.treeNodeTraverser(changes.model.root as DefaultMutableTreeNode).filterIsInstance<DefaultMutableTreeNode>()
                .filter { it.userObject is Change }
    }

    private fun showTags(on: Boolean) = TeamFeaturesSettings.getInstance(project.get()).update(showTags = on, copyFileList = true)

    private fun onPanel(test: (RepositoryView) -> Unit) = runInEdtAndWait {
        val panel = ProjectCommittedChangesPanel(project.get(), CvsCommittedChangesProvider(project.get()))
        try {
            test(RepositoryView(panel))
        } finally {
            Disposer.dispose(panel)
        }
    }

    /** Checks the module `m` of the changesets' repository out as [folder] of the project (administrative files only). */
    private fun mapModuleTo(folder: String) {
        val copy = FakeWorkingCopy.write(Files.createDirectories(Path.of(project.get().basePath!!, folder)), CVSROOT, "m")
        val directory = checkNotNull(LocalFileSystem.getInstance().refreshAndFindFileByNioFile(copy))
        ProjectLevelVcsManager.getInstance(project.get()).setDirectoryMappings(listOf(VcsDirectoryMapping(directory.path, "CVS")))
    }

    /** The action group of the context menu the platform installed on the changeset tree of [panel]. */
    private fun treePopupGroup(panel: JComponent): ActionGroup {
        for (tree in UIUtil.findComponentsOfType(panel, JComponent::class.java)) {
            for (handler in tree.mouseListeners.filterIsInstance<PopupHandler>()) {
                val values = generateSequence<Class<*>>(handler.javaClass) { it.superclass }
                    .flatMap { it.declaredFields.asSequence() }
                    .onEach { it.isAccessible = true }
                    .map { it.get(handler) }
                    .toList()
                if ("CommittedChangesTreePopup" !in values) continue
                values.filterIsInstance<ActionGroup>().firstOrNull()?.let { return it }
                @Suppress("UNCHECKED_CAST")
                values.filterIsInstance<Function<*, *>>().firstOrNull()
                    ?.let { return (it as Function<ActionManager, ActionGroup>).apply(ActionManager.getInstance()) }
            }
        }
        error("no CommittedChangesTreePopup context menu installed on the Repository panel")
    }

    /** The ids of the actions of [group], with its non-popup subgroups flattened as a menu shows them. */
    private fun actionIds(group: ActionGroup): List<String> {
        val manager = ActionManager.getInstance()
        val children: List<AnAction> =
            if (group is DefaultActionGroup) group.getChildActionsOrStubs().toList() else group.getChildren(null).toList()
        return children.flatMap { child ->
            val id = manager.getId(child)
            when {
                child is ActionGroup && !child.templatePresentation.isPopupGroup -> listOfNotNull(id) + actionIds(child)
                else -> listOfNotNull(id)
            }
        }
    }

    private class RecordingDecoratorManager : DecoratorManager {
        val decorators = mutableListOf<CommittedChangeListDecorator>()
        @Volatile
        var repaints = 0

        override fun install(decorator: CommittedChangeListDecorator) {
            decorators += decorator
        }

        override fun remove(decorator: CommittedChangeListDecorator) {
            decorators -= decorator
        }

        override fun repaintTree() {
            repaints++
        }

        override fun reportLoadedLists(listener: CommittedChangeListsListener) = Unit

        override fun removeFilteringStrategy(key: CommittedChangesFilterKey) = Unit

        override fun setFilteringStrategy(filteringStrategy: ChangeListFilteringStrategy): Boolean = false
    }

    /** One file of a changeset: its repository path, revision, state and whether its revision added it. */
    private class File(val path: String, val revision: String, val state: String, val added: Boolean)

    private fun file(path: String, revision: String, state: String = "Exp", added: Boolean = false) = File(path, revision, state, added)

    private fun root(changeset: CvsChangeList): String = changeset.environment.cvsRootAsString

    /** A changeset of [files] read from the stream format of the committed-changes cache. */
    private fun changeset(vararg files: File, message: String = "message"): CvsChangeList {
        val bytes = ByteArrayOutputStream()
        DataOutputStream(bytes).use { out ->
            out.writeLong(0L)
            out.writeLong(0L)
            out.writeLong(1L)
            out.writeUTF(message)
            out.writeUTF("alice")
            out.writeUTF("m")
            out.writeInt(files.size)
            for (file in files) {
                out.writeUTF(file.path)
                out.writeUTF(file.revision)
                out.writeLong(0L)
                out.writeUTF("alice")
                out.writeUTF(file.state)
                // An added revision has no line counts.
                out.writeUTF(if (file.added) "" else "+1 -1")
                out.writeUTF("message")
                out.writeUTF("")
                out.writeUTF("")
            }
        }
        val environment = CvsApplicationLevelConfiguration.createNewConfiguration(CvsApplicationLevelConfiguration.getInstance())
            .apply { CVS_ROOT = CVSROOT }
        return CvsChangeList(project.get(), environment, null, DataInputStream(bytes.toByteArray().inputStream()))
    }

    private companion object {
        const val CVSROOT = ":pserver:alice@localhost:/repo"

        /** A comment too long for any list of the tests. */
        val LONG = "orders keep the layout of the seller ".repeat(12).trim()

        /** The width of an IDE search field of ten columns with a font [scale] times as large as the default. */
        fun tenColumns(scale: Int): Int = SearchTextField(false).run {
            textEditor.columns = 10
            textEditor.font = textEditor.font.let { it.deriveFont(it.size2D * scale) }
            preferredSize.width
        }
    }
}
