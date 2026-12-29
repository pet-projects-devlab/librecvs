// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.cvsSupport2.actions;

import com.intellij.CvsBundle;
import com.intellij.cvsSupport2.CvsUtil;
import com.intellij.cvsSupport2.actions.actionVisibility.CvsActionVisibility;
import com.intellij.cvsSupport2.actions.cvsContext.CvsContext;
import com.intellij.cvsSupport2.actions.cvsContext.CvsContextAdapter;
import com.intellij.cvsSupport2.actions.cvsContext.CvsContextWrapper;
import com.intellij.cvsSupport2.application.CvsEntriesManager;
import com.intellij.cvsSupport2.cvshandlers.CvsHandler;
import com.intellij.cvsSupport2.ui.CvsTabbedWindow;
import com.intellij.cvsSupport2.ui.Options;
import com.intellij.cvsSupport2.util.CvsVfsUtil;
import com.intellij.openapi.actionSystem.AnAction;
import com.intellij.openapi.actionSystem.ActionUpdateThread;
import com.intellij.openapi.actionSystem.AnActionEvent;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.ModalityState;
import com.intellij.openapi.application.ReadAction;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.DumbAware;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.MessageType;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.vcs.FileStatusManager;
import com.intellij.openapi.vcs.changes.ChangeListManager;
import com.intellij.openapi.vcs.changes.VcsDirtyScopeManager;
import com.intellij.openapi.vcs.ui.Refreshable;
import com.intellij.openapi.vcs.ui.VcsBalloonProblemNotifier;
import com.intellij.openapi.vfs.VfsUtil;
import com.intellij.openapi.vfs.VirtualFile;
import com.intellij.util.containers.MultiMap;
import org.jetbrains.annotations.NotNull;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;

public final class IgnoreFileAction extends AnAction implements DumbAware {
  private static final Logger LOG = Logger.getInstance(IgnoreFileAction.class);

  private final CvsActionVisibility myVisibility = new CvsActionVisibility();

  public IgnoreFileAction() {
    myVisibility.canBePerformedOnSeveralFiles();
    myVisibility.addCondition(ActionOnSelectedElement.FILES_ARENT_UNDER_CVS);
    myVisibility.addCondition(ActionOnSelectedElement.FILES_ARE_NOT_IGNORED);
  }

  // LibreCVS upstream-patch: updates in the background, the IDE gives the selected files only there.
  @Override
  public @NotNull ActionUpdateThread getActionUpdateThread() {
    return ActionUpdateThread.BGT;
  }

  @Override
  public void update(@NotNull AnActionEvent e) {
    myVisibility.applyToEvent(e);
  }

  @Override
  public void actionPerformed(@NotNull AnActionEvent e) {
    final MultiMap<VirtualFile, VirtualFile> parentToSelectedChildren = new MultiMap<>();
    final CvsContext context = CvsContextWrapper.createCachedInstance(e);
    final VirtualFile[] selectedFiles = context.getSelectedFiles();
    // LibreCVS upstream-patch: the ignore files are read and written off the EDT, where that is a slow operation.
    ProgressManager.getInstance().runProcessWithProgressSynchronously(() -> {
      for (VirtualFile selectedFile : selectedFiles) {
        final VirtualFile parent = selectedFile.getParent();
        parentToSelectedChildren.putValue(parent, selectedFile);
        try {
          CvsUtil.ignoreFile(selectedFile);
        }
        catch (IOException e1) {
          final String message = CvsBundle.message("message.error.ignore.files", selectedFile.getPresentableUrl(), e1.getLocalizedMessage());
          VcsBalloonProblemNotifier.showOverChangesView(context.getProject(), message, MessageType.ERROR);
        }
      }
    }, CvsBundle.message("operation.description.ignore"), false, context.getProject());
    refreshFilesAndStatuses(context, parentToSelectedChildren);
  }

  private static void refreshPanel(CvsContext context) {
    final Refreshable refreshablePanel = context.getRefreshableDialog();
    if (refreshablePanel != null) {
      refreshablePanel.restoreState();
      refreshablePanel.refresh();
    }
  }

  private static void refreshFilesAndStatuses(final CvsContext context, final MultiMap<VirtualFile, VirtualFile> parentToSelectedChildren) {
    final Refreshable refreshablePanel = context.getRefreshableDialog();
    if (refreshablePanel != null) refreshablePanel.saveState();
    final ModalityState modality = ModalityState.defaultModalityState();
    final int[] refreshedParents = new int[]{0};
    final Collection<VirtualFile> createdCvsIgnoreFiles = new ArrayList<>();
    for (final VirtualFile parent : parentToSelectedChildren.keySet()) {
      final Runnable runnable = new Runnable() {
        // LibreCVS upstream-patch: the refresh calls this on the EDT inside its write action. The ignore file is looked
        // up and checked, which reads the disk, on a background thread; the rest runs on the EDT after the write action,
        // where the add may save files and show progress.
        @Override
        public void run() {
          ApplicationManager.getApplication().executeOnPooledThread(() -> {
            final Ref<VirtualFile> cvsIgnoreFile = new Ref<>();
            final Ref<Boolean> toBeAdded = new Ref<>(false);
            try {
              cvsIgnoreFile.set(findCvsIgnoreFile());
              toBeAdded.set(!cvsIgnoreFile.isNull() && isToBeAdded(cvsIgnoreFile.get()));
            }
            finally {
              ApplicationManager.getApplication().invokeLater(
                () -> parentRefreshed(cvsIgnoreFile.get(), toBeAdded.get()), modality, context.getProject().getDisposed());
            }
          });
        }

        private VirtualFile findCvsIgnoreFile() {
          final VirtualFile cvsIgnoreFile =
            CvsVfsUtil.refreshAndfFindChild(parent, CvsUtil.CVS_IGNORE_FILE);
          if (cvsIgnoreFile == null) {
            final String path = parent.getPath() + "/" + CvsUtil.CVS_IGNORE_FILE;
            LOG.error(CvsVfsUtil.findFileByPath(path) + " " + parent.getPath() + " " +
                      new File(VfsUtil.virtualToIoFile(parent), CvsUtil.CVS_IGNORE_FILE).isFile());
          }
          return cvsIgnoreFile;
        }

        private boolean isToBeAdded(VirtualFile cvsIgnoreFile) {
          return ReadAction.compute(() -> !context.getProject().isDisposed() && cvsIgnoreFile.isValid() &&
                                          !CvsUtil.fileIsUnderCvs(cvsIgnoreFile) &&
                                          !ChangeListManager.getInstance(context.getProject()).isIgnoredFile(cvsIgnoreFile) &&
                                          !CvsEntriesManager.getInstance().fileIsIgnored(cvsIgnoreFile));
        }

        private void parentRefreshed(VirtualFile cvsIgnoreFile, boolean toBeAdded) {
          if (toBeAdded && cvsIgnoreFile.isValid()) createdCvsIgnoreFiles.add(cvsIgnoreFile);
          if (cvsIgnoreFile != null) {
            for (final VirtualFile file : parentToSelectedChildren.get(parent)) {
              if (!file.isValid()) continue;
              FileStatusManager.getInstance(context.getProject()).fileStatusChanged(file);
              VcsDirtyScopeManager.getInstance(context.getProject()).fileDirty(file);
            }
          }
          refreshedParents[0]++;
          if (refreshedParents[0] == parentToSelectedChildren.size()) {
            // all parents are refreshed
            if (createdCvsIgnoreFiles.isEmpty()) {
              refreshPanel(context);
            }
            else {
              createAddFilesAction().actionPerformed(createContext(createdCvsIgnoreFiles, context));
            }
          }
        }

        private AddFileOrDirectoryAction createAddFilesAction() {
          return new AddFileOrDirectoryAction(CvsBundle.message("adding.cvsignore.files.to.cvs.action.name"), Options.ON_FILE_ADDING) {
            @Override
            protected void onActionPerformed(CvsContext context,
                                             CvsTabbedWindow tabbedWindow,
                                             boolean successfully,
                                             CvsHandler handler) {
              refreshPanel(context);
            }
          };
        }
      };
      parent.refresh(true, true, runnable);
    }
  }

  private static CvsContextAdapter createContext(final Collection<VirtualFile> createdCvsIgnoreFiles, final CvsContext context) {
    return new CvsContextAdapter() {
      @Override
      public VirtualFile @NotNull [] getSelectedFiles() {
        return VfsUtil.toVirtualFileArray(createdCvsIgnoreFiles);
      }

      @Override
      public Refreshable getRefreshableDialog() {
        return context.getRefreshableDialog();
      }

      @Override
      public Project getProject() {
        return context.getProject();
      }
    };
  }
}
