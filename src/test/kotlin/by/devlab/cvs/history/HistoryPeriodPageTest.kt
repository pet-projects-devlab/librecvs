package by.devlab.cvs.history

import by.devlab.cvs.history.CommittedChangesFixtures.initialDays
import by.devlab.cvs.history.CommittedChangesFixtures.setInitialDays
import com.intellij.cvsSupport2.CvsVcs2
import com.intellij.cvsSupport2.config.CvsConfiguration
import com.intellij.openapi.options.Configurable
import com.intellij.testFramework.junit5.TestApplication
import com.intellij.testFramework.junit5.fixture.projectFixture
import com.intellij.testFramework.junit5.fixture.tempPathFixture
import com.intellij.testFramework.runInEdtAndWait
import com.intellij.ui.JBIntSpinner
import com.intellij.util.ui.UIUtil
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DisplayName
import org.junit.jupiter.api.Test
import java.text.ParseException
import javax.swing.JCheckBox
import javax.swing.JComponent
import javax.swing.JSpinner

/** Capability cvs-operations, requirement "History period on the CVS settings page". */
@TestApplication
class HistoryPeriodPageTest {

    private val project = projectFixture(tempPathFixture(), openAfterCreation = true)

    @Test
    @DisplayName("History period is edited on the CVS page")
    fun historyPeriodIsEditedOnTheCvsPage() = onPage { page, component ->
        val field = field(component)
        assertEquals(listOf(90, 1, 720), listOf(field.number, field.min, field.max))
        assertFalse(page.isModified)

        field.number = 365

        assertTrue(page.isModified)
        assertEquals(90, initialDays(project.get()))
        page.apply()
        assertEquals(365, initialDays(project.get()))
        assertFalse(page.isModified)
    }

    @Test
    @DisplayName("Reset restores the history period")
    fun resetRestoresTheHistoryPeriod() {
        setInitialDays(project.get(), 30)
        onPage { page, component ->
            val field = field(component)
            for (change in listOf({ field.number = 365 }, { type(field, "365") }, { type(field, "x") })) {
                change()

                page.reset()

                assertEquals("30", text(field).text)
                assertEquals(30, field.number)
                assertFalse(page.isModified)
                assertEquals(30, initialDays(project.get()))
            }
        }
    }

    @Test
    @DisplayName("Typed period is taken over without leaving the field")
    fun typedPeriodIsTakenOverWithoutLeavingTheField() = onPage { page, component ->
        type(field(component), "365")

        assertTrue(page.isModified)
        page.apply()
        assertEquals(365, initialDays(project.get()))
        assertFalse(page.isModified)
    }

    @Test
    @DisplayName("Period outside 1 to 720 is not saved")
    fun periodOutside1To720IsNotSaved() = onPage { page, component ->
        val field = field(component)
        for (rejected in listOf("0", "721", "-5", "12x", "1,000", "3 65", "36.5", "abc", "", "99999999999", "4294967326")) {
            // One character at a time: the dialog asks for changes while the user types.
            for (length in 0..rejected.length) {
                type(field, rejected.take(length))
                page.isModified
            }
            assertFalse(page.isModified, "'$rejected'")
            // Another setting is saved although the period is rejected.
            val output = checkBox(component)
            output.isSelected = !output.isSelected

            page.apply()

            assertEquals(90, initialDays(project.get()), "'$rejected'")
            assertEquals(output.isSelected, CvsConfiguration.getInstance(project.get()).SHOW_OUTPUT, "'$rejected'")
            assertEquals("90", text(field).text, "'$rejected'")
            assertFalse(page.isModified, "'$rejected'")
        }
    }

    @Test
    @DisplayName("Period outside 1 to 720 is not saved (after Enter or a focus loss)")
    fun periodOutside1To720IsNotSavedAfterEnterOrAFocusLoss() = onPage { page, component ->
        val field = field(component)
        for (rejected in listOf("0", "721", "-5", "12x", "1,000", "3 65", "36.5", "abc", "", "4294967326")) {
            type(field, rejected)
            // What the text field does on Enter and when the focus leaves it.
            try {
                text(field).commitEdit()
            } catch (_: ParseException) {
                text(field).value = text(field).value
            }

            assertFalse(page.isModified, "'$rejected'")
            assertEquals("90", text(field).text, "'$rejected'")
        }
        type(field, "365")
        text(field).commitEdit()
        assertEquals(365, field.number)
        assertTrue(page.isModified)
    }

    @Test
    @DisplayName("Inaccessible period is shown as 90 and cannot be edited")
    fun inaccessiblePeriodIsShownAs90AndCannotBeEdited() {
        for (missing in listOf(NoClassDefFoundError("state"), NoSuchMethodError("setInitialDays"), ClassCastException("state"))) {
            assertFalse(HistoryPeriod.isAvailable({ throw missing }, {}), "read: $missing")
            assertFalse(HistoryPeriod.isAvailable({ 30 }, { throw missing }), "write: $missing")
        }
        assertTrue(HistoryPeriod.isAvailable({ 30 }, {}))

        // The panel asks for the period in use, which is then 90 (OfflineCacheTest).
        onPage { _, component ->
            val field = field(component)
            val period = HistoryPeriodField(field)

            period.show(90, false)

            assertFalse(field.isEnabled)
            assertEquals("90", text(field).text)
            type(field, "365")
            assertEquals(90, period.days(90), "a disabled field changes nothing")

            period.show(90, true)
            assertTrue(field.isEnabled)
        }
    }

    private fun field(component: JComponent): JBIntSpinner = UIUtil.findComponentsOfType(component, JBIntSpinner::class.java).single()

    private fun checkBox(component: JComponent): JCheckBox =
        UIUtil.findComponentsOfType(component, JCheckBox::class.java).single { it.text.startsWith("Show CVS server output") }

    private fun text(field: JBIntSpinner) = (field.editor as JSpinner.DefaultEditor).textField

    /** Puts [text] into the field as typing does: the field takes it over only on Enter or when the focus leaves it. */
    private fun type(field: JBIntSpinner, text: String) {
        text(field).text = text
    }

    private fun onPage(test: (Configurable, JComponent) -> Unit) = runInEdtAndWait {
        val page = checkNotNull(CvsVcs2.getInstance(project.get()).configurable)
        val component = checkNotNull(page.createComponent())
        try {
            test(page, component)
        } finally {
            page.disposeUIResources()
        }
    }
}
