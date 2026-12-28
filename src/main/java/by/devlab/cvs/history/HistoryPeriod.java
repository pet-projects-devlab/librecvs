package by.devlab.cvs.history;

import by.devlab.cvs.errors.OfflineRoots;
import com.intellij.cvsSupport2.CvsVcs2;
import com.intellij.cvsSupport2.changeBrowser.CvsCommittedChangesProvider;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.vcs.ProjectLevelVcsManager;
import com.intellij.openapi.vcs.RepositoryLocation;
import com.intellij.openapi.vcs.changes.committed.CommittedChangesCache;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.vcsUtil.VcsUtil;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.function.IntConsumer;
import java.util.function.IntSupplier;

/**
 * The history period of a project: the number of days of commits the Repository tab loads. It is the IDE's own value
 * ({@code initialDays} of the committed changes cache), so its cache settings dialog and the CVS settings page agree.
 * Java, because the class of the cache's state is internal in Kotlin.
 */
public final class HistoryPeriod {
  private static final Logger LOG = Logger.getInstance(HistoryPeriod.class);

  /** The range of the IDE's own dialog, which would reject other values. */
  public static final int MIN_DAYS = 1;
  public static final int MAX_DAYS = 720;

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

  /**
   * Saves a changed period and loads the CVS history for it in the background, as the Refresh button does. It neither
   * trims nor deletes the history of the earlier period. An unchanged period, or one that cannot be saved, loads nothing.
   */
  public static void apply(@NotNull Project project, int days) {
    CommittedChangesCache cache = CommittedChangesCache.getInstance(project);
    if (days == days(project) || !write(() -> cache.getState().setInitialDays(days))) return;
    if (!ProjectLevelVcsManager.getInstance(project).checkVcsIsActive(CvsVcs2.getKey().getName())) return;
    // The look-up of the CVS roots reads files. A settings dialog may still be open.
    ModalityState modality = ModalityState.defaultModalityState();
    ApplicationManager.getApplication().executeOnPooledThread(() -> announce(project, modality, () -> reload(project)));
  }

  /**
   * Loads the history after the open views have read the caches again, so that an earlier period shows its commits before
   * the server answers. A view asks for caches and reads them when it has the answer; the same question asked after it is
   * answered after it.
   */
  private static void reload(@NotNull Project project) {
    CommittedChangesCache cache = CommittedChangesCache.getInstance(project);
    cache.hasCachesForAnyRoot(ignored -> {
      cache.refreshAllCachesAsync(true, false);
      cache.refreshIncomingChangesAsync();
      // Answered after the refreshes above.
      cache.hasCachesForAnyRoot(refreshed -> ApplicationManager.getApplication().executeOnPooledThread(() -> reloaded(project)));
    });
  }

  /** Names the offline roots, for which nothing was loaded, and makes the open views read the caches again. */
  static void reloaded(@NotNull Project project) {
    if (project.isDisposed()) return;
    OfflineRoots.warn(project);
    announce(project, ModalityState.nonModal(), () -> {});
  }

  /**
   * Makes the open views read the caches again on the UI thread, then runs {@code next} there. The IDE does not announce a
   * load without commits, so a view would keep the commits of the earlier period.
   */
  private static void announce(@NotNull Project project, @NotNull ModalityState modality, @NotNull Runnable next) {
    if (project.isDisposed()) return;
    RepositoryLocation location = anyLocation(project);
    ApplicationManager.getApplication().invokeLater(() -> {
      if (location != null) {
        project.getMessageBus().syncPublisher(CommittedChangesCache.COMMITTED_TOPIC).changesLoaded(location, List.of());
      }
      next.run();
    }, modality, project.getDisposed());
  }

  private static @Nullable RepositoryLocation anyLocation(@NotNull Project project) {
    CvsVcs2 vcs = CvsVcs2.getInstance(project);
    for (VirtualFile root : ProjectLevelVcsManager.getInstance(project).getRootsUnderVcs(vcs)) {
      RepositoryLocation location = vcs.getCommittedChangesProvider().getLocationFor(VcsUtil.getFilePath(root));
      if (location != null) return location;
    }
    return null;
  }

  /** Whether the period can be read and saved; false when an IDE update removed the class or a member of its value. */
  public static boolean isAvailable(@NotNull Project project) {
    CommittedChangesCache cache = CommittedChangesCache.getInstance(project);
    return isAvailable(() -> cache.getState().getInitialDays(), days -> cache.getState().setInitialDays(days));
  }

  /** Writes back the value it reads, so that a missing setter is found before the user edits the field. */
  static boolean isAvailable(@NotNull IntSupplier read, @NotNull IntConsumer write) {
    return write(() -> write.accept(read.getAsInt()));
  }

  /** Runs {@code access} to the IDE's value; false when an IDE update removed its class or member. */
  static boolean write(@NotNull Runnable access) {
    try {
      access.run();
      return true;
    }
    catch (LinkageError | ClassCastException e) {
      LOG.debug("Cannot access the initial days of the committed changes cache", e);
      return false;
    }
  }
}
