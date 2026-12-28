package by.devlab.cvs.history;

import com.intellij.openapi.project.Project;
import com.intellij.ui.JBIntSpinner;
import org.jetbrains.annotations.NotNull;

import javax.swing.JFormattedTextField;
import javax.swing.JSpinner;

/**
 * The history period on the CVS settings page. The spinner takes over typed text only on Enter or when the focus leaves
 * it, and committing it earlier would save the 72 of a typed 721, so the text is read here without committing it.
 */
public final class HistoryPeriodField {
  private final JBIntSpinner myField;

  public HistoryPeriodField(@NotNull JBIntSpinner field) {
    myField = field;
  }

  public static @NotNull JBIntSpinner createSpinner() {
    return new JBIntSpinner(HistoryPeriod.DEFAULT_DAYS, HistoryPeriod.MIN_DAYS, HistoryPeriod.MAX_DAYS);
  }

  public void reset(@NotNull Project project) {
    show(HistoryPeriod.days(project), HistoryPeriod.isAvailable(project));
  }

  public boolean isModified(@NotNull Project project) {
    int saved = HistoryPeriod.days(project);
    return days(saved) != saved;
  }

  /** Saves the period, if it was changed, and shows the saved one in place of a rejected text. */
  public void apply(@NotNull Project project) {
    HistoryPeriod.apply(project, days(HistoryPeriod.days(project)));
    reset(project);
  }

  void show(int days, boolean available) {
    myField.setNumber(days);
    // Also when the number did not change: the text may be a rejected one.
    text().setValue(days);
    myField.setEnabled(available);
  }

  /** The period in the field, or {@code saved} when it cannot be edited or its text is not a period. */
  int days(int saved) {
    if (!myField.isEnabled()) return saved;
    try {
      int days = Integer.parseInt(text().getText().trim());
      return days >= HistoryPeriod.MIN_DAYS && days <= HistoryPeriod.MAX_DAYS ? days : saved;
    }
    catch (NumberFormatException e) {
      return saved;
    }
  }

  private JFormattedTextField text() {
    return ((JSpinner.DefaultEditor)myField.getEditor()).getTextField();
  }
}
