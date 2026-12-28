package by.devlab.cvs.history;

import com.intellij.cvsSupport2.changeBrowser.CvsCommittedChangesProvider;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.changes.committed.CommittedChangesCache;
import org.jetbrains.annotations.NotNull;

/**
 * The history period of a project: the number of days of commits the Repository tab loads. It is the IDE's own value
 * ({@code initialDays} of the committed changes cache), so its cache settings dialog and the CVS settings page agree.
 * Java, because the class of the cache's state is internal in Kotlin.
 */
public final class HistoryPeriod {
  private static final Logger LOG = Logger.getInstance(HistoryPeriod.class);

  /** The IDE's default, and the period in use when the IDE's value cannot be read. */
  public static final int DEFAULT_DAYS = 90;

  private HistoryPeriod() {
  }

  /** The period in use in {@code project}. */
  public static int days(@NotNull Project project) {
    return CvsCommittedChangesProvider.initialDays(() -> CommittedChangesCache.getInstance(project).getState().getInitialDays());
  }

  /**
   * The key under which the IDE caches the history of {@code module}. A period other than the default has a cache of its
   * own; the default keeps the key of the versions without the setting.
   */
  public static @NotNull String key(@NotNull String module, int days) {
    return days == DEFAULT_DAYS ? module : module + "@" + days + "d";
  }

  public static void apply(@NotNull Project project, int days) {
    write(() -> CommittedChangesCache.getInstance(project).getState().setInitialDays(days));
  }

  /** Runs {@code access}, a write of the IDE's value; false when an IDE update removed its class or member. */
  static boolean write(@NotNull Runnable access) {
    try {
      access.run();
      return true;
    }
    catch (LinkageError | ClassCastException e) {
      LOG.debug("Cannot write the initial days of the committed changes cache", e);
      return false;
    }
  }
}
