// Copyright 2000-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
package com.intellij.cvsSupport2.changeBrowser;

// LibreCVS upstream-patch: the history period is part of the key (history-period-setting).
import by.devlab.cvs.history.HistoryPeriod;
import com.intellij.cvsSupport2.connections.CvsEnvironment;
import com.intellij.openapi.vcs.RepositoryLocation;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.util.function.IntSupplier;

/**
 * @author yole
 */
public class CvsRepositoryLocation implements RepositoryLocation {
  private final VirtualFile myRootFile;
  private final CvsEnvironment myEnvironment;
  private final String myModuleName;
  private final IntSupplier myHistoryDays;

  public CvsRepositoryLocation(@Nullable final VirtualFile rootFile, final CvsEnvironment environment, final String moduleName) {
    this(rootFile, environment, moduleName, () -> HistoryPeriod.DEFAULT_DAYS);
  }

  // LibreCVS upstream-patch: the platform picks the history cache by the key, so each history period has its own cache
  // (history-period-setting). The platform keeps the location objects, hence a supplier.
  public CvsRepositoryLocation(@Nullable final VirtualFile rootFile, final CvsEnvironment environment, final String moduleName,
                               @NotNull final IntSupplier historyDays) {
    myHistoryDays = historyDays;
    myRootFile = rootFile;
    myEnvironment = environment;
    myModuleName = moduleName;
  }

  public CvsEnvironment getEnvironment() {
    return myEnvironment;
  }

  public String getModuleName() {
    return myModuleName;
  }

  @Nullable
  public VirtualFile getRootFile() {
    return myRootFile;
  }

  public String toString() {
    return myEnvironment.getCvsRootAsString() + "|" + myModuleName;
  }

  @Override
  public String toPresentableString() {
    return myModuleName;
  }

  @Override
  public String getKey() {
    return HistoryPeriod.key(myModuleName, myHistoryDays.getAsInt());
  }
}
