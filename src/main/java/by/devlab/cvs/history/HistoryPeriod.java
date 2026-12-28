package by.devlab.cvs.history;

import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.changes.committed.CommittedChangesCache;
import org.jetbrains.annotations.NotNull;

/** The number of days of commits the Repository tab loads. */
public final class HistoryPeriod {

  private HistoryPeriod() {
  }

  public static void apply(@NotNull Project project, int days) {
    CommittedChangesCache.getInstance(project).getState().setInitialDays(days);
  }
}
