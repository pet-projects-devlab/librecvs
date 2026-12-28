package by.devlab.cvs.history;

import com.intellij.ui.JBIntSpinner;
import org.jetbrains.annotations.NotNull;

/** The history period on the CVS settings page. */
public final class HistoryPeriodField {
  public HistoryPeriodField(@NotNull JBIntSpinner field) {
  }

  void show(int days, boolean available) {
  }

  int days(int saved) {
    return 0;
  }
}
