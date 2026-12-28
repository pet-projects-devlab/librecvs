package by.devlab.cvs.history;

import com.intellij.openapi.project.Project;
import com.intellij.ui.JBIntSpinner;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import javax.swing.JFormattedTextField;
import javax.swing.JSpinner;
import javax.swing.text.DefaultFormatterFactory;
import java.text.ParseException;

/**
 * The history period on the CVS settings page. The spinner takes over typed text only on Enter or when the focus leaves
 * it, and committing it earlier would save the 72 of a typed 721, so the text is read here without committing it. The
 * spinner's own number format would take over the 1 of "1,000", so the spinner reads its text in the same strict way.
 */
public final class HistoryPeriodField {
  private final JBIntSpinner myField;

  public HistoryPeriodField(@NotNull JBIntSpinner field) {
    myField = field;
  }

  public static @NotNull JBIntSpinner createSpinner() {
    JBIntSpinner spinner = new JBIntSpinner(HistoryPeriod.DEFAULT_DAYS, HistoryPeriod.MIN_DAYS, HistoryPeriod.MAX_DAYS);
    text(spinner).setFormatterFactory(new DefaultFormatterFactory(new JFormattedTextField.AbstractFormatter() {
      @Override
      public Object stringToValue(String text) throws ParseException {
        Integer days = parse(text);
        if (days == null) throw new ParseException(text, 0);
        return days;
      }

      @Override
      public String valueToString(Object value) {
        return value == null ? "" : value.toString();
      }
    }));
    return spinner;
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
    text(myField).setValue(days);
    myField.setEnabled(available);
  }

  /** The period in the field, or {@code saved} when it cannot be edited or its text is not a period. */
  int days(int saved) {
    Integer days = myField.isEnabled() ? parse(text(myField).getText()) : null;
    return days == null ? saved : days;
  }

  /** The period {@code text} names, or null when it is not a whole number in the range. */
  private static @Nullable Integer parse(@NotNull String text) {
    try {
      int days = Integer.parseInt(text.trim());
      return days >= HistoryPeriod.MIN_DAYS && days <= HistoryPeriod.MAX_DAYS ? days : null;
    }
    catch (NumberFormatException e) {
      return null;
    }
  }

  private static @NotNull JFormattedTextField text(@NotNull JBIntSpinner field) {
    return ((JSpinner.DefaultEditor)field.getEditor()).getTextField();
  }
}
