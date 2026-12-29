/*
 * Copyright 2000-2014 JetBrains s.r.o.
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package com.intellij.cvsSupport2.util;

import com.intellij.CvsBundle;
import com.intellij.openapi.application.ApplicationManager;
import com.intellij.openapi.application.PathManager;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.progress.ProgressManager;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.util.Ref;
import com.intellij.openapi.vfs.LocalFileSystem;
import com.intellij.openapi.vfs.VirtualFile;
import org.jetbrains.annotations.NotNull;
import org.jetbrains.annotations.Nullable;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.function.Supplier;

/**
 * author: lesya
 */
public class CvsVfsUtil {

  private static final Logger LOG = Logger.getInstance(CvsVfsUtil.class);

  public static VirtualFile findFileByPath(final String path) {
    return LocalFileSystem.getInstance().findFileByPath(path);
  }

  public static VirtualFile findChild(final VirtualFile file, final String name) {
    if (file == null) {
      return LocalFileSystem.getInstance().findFileByIoFile(new File(name));
    }
    else {
      return file.findChild(name);
    }
  }

  public static VirtualFile getParentFor(final File file) {
    return findFileByIoFile(file.getParentFile());
  }

  public static File getFileFor(final VirtualFile file) {
    if (file == null) return null;
    return new File(file.getPath());
  }

  public static File getFileFor(final VirtualFile parent, String name) {
    if (parent == null) {
      return new File(name);
    }
    else {
      return new File(parent.getPath(), name);
    }
  }

  public static VirtualFile findFileByIoFile(final File file) {
    if (file == null) return null;
    return LocalFileSystem.getInstance().findFileByIoFile(file);
  }

  public static VirtualFile refreshAndFindFileByIoFile(@NotNull final File file) {
    return LocalFileSystem.getInstance().refreshAndFindFileByIoFile(file);
  }

  /**
   * LibreCVS upstream-patch: finds files off the EDT, where that is a slow operation: under a modal progress when called
   * on the EDT, else in place. `action` names the action being prepared in the progress title.
   */
  public static <T> T computeOffEdt(@Nullable final Project project, final String action, final Supplier<T> lookup) {
    if (!ApplicationManager.getApplication().isDispatchThread()) return lookup.get();
    final Ref<T> result = new Ref<>();
    ProgressManager.getInstance().runProcessWithProgressSynchronously(
      () -> result.set(lookup.get()), CvsBundle.message("progress.text.preparing.for.action", action), false, project);
    return result.get();
  }

  public static VirtualFile @NotNull [] getChildrenOf(final VirtualFile directory) {
    if (!directory.isValid()) {
      return VirtualFile.EMPTY_ARRAY;
    }
    final VirtualFile[] children = directory.getChildren();
    return (children == null) ? VirtualFile.EMPTY_ARRAY : children;
  }

  public static long getTimeStamp(final VirtualFile file) {
    return file.getTimeStamp();
  }

  /**
   * LibreCVS upstream-patch: makes the IDE finish writing saved files. Since 2026.2 it writes them to disk in the
   * background, so code that reads or writes working files past the VFS calls this first; otherwise it sees the old
   * content, and the IDE's write later overwrites what it wrote.
   * <p>
   * {@link VirtualFile#toNioPath()} of any local file writes everything pending, since its caller is about to use the
   * disk. That is not documented, but it is public API and harmless in 2026.1; the platform's own
   * {@code ManagingFS.flushPendingUpdates()} is experimental and missing there. DelayedWriteTest fails if it stops working.
   *
   * @throws IOException when a saved file could not be written
   */
  public static void flushPendingWrites() throws IOException {
    final Path root = Path.of(PathManager.getHomePath()).toAbsolutePath().getRoot();
    final VirtualFile file = LocalFileSystem.getInstance().findFileByNioFile(root);
    if (file == null) throw new IOException("Cannot find " + root + " to finish writing the saved files");
    try {
      file.toNioPath();
    }
    catch (RuntimeException e) {
      throw e;
    }
    catch (Exception e) {
      // Kotlin code throws the IOException of a failed write undeclared.
      throw e instanceof IOException ? (IOException)e : new IOException(e);
    }
  }

  public static boolean isWritable(final VirtualFile virtualFile) {
    return virtualFile.isWritable();
  }

  public static String getPresentablePathFor(final VirtualFile root) {
    return root.getPresentableUrl();
  }

  public static VirtualFile refreshAndfFindChild(VirtualFile parent, String fileName) {
    return refreshAndFindFileByIoFile(new File(CvsVfsUtil.getFileFor(parent), fileName));
  }
}
