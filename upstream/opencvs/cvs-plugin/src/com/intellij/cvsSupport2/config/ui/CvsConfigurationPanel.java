/*
 * Copyright 2000-2011 JetBrains s.r.o.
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
package com.intellij.cvsSupport2.config.ui;

import by.devlab.cvs.history.HistoryPeriodField;
import by.devlab.cvs.team.TeamFeaturesSettings;
import com.intellij.CvsBundle;
import com.intellij.cvsSupport2.config.CvsApplicationLevelConfiguration;
import com.intellij.cvsSupport2.config.CvsConfiguration;
import com.intellij.cvsSupport2.config.CvsRootConfiguration;
import com.intellij.cvsSupport2.keywordSubstitution.KeywordSubstitutionWrapper;
import com.intellij.openapi.diagnostic.Logger;
import com.intellij.openapi.fileChooser.FileChooserDescriptor;
import com.intellij.openapi.fileChooser.FileChooserDescriptorFactory;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.TextComponentAccessor;
import com.intellij.openapi.ui.TextFieldWithBrowseButton;
import com.intellij.cvsSupport2.Options;
import com.intellij.ui.JBIntSpinner;
import org.jetbrains.annotations.NotNull;

import javax.swing.*;
import java.util.ArrayList;
import java.util.HashSet;

/**
 * author: lesya
 */
public class CvsConfigurationPanel {

  private static final Logger LOG = Logger.getInstance(CvsConfigurationPanel.class);

  private JPanel myPanel;

  private JCheckBox myMakeNewFilesReadOnly;
  private JComboBox myDefaultTextFileKeywordSubstitution;
  private JCheckBox myShowOutput;

  private ArrayList<CvsRootConfiguration> myConfigurations;
  private JButton myConfigureGlobalButton;

  private JRadioButton myGetLatestVersionOnMergedWithConflict;
  private JRadioButton mySkipOnMergedWithConflict;
  private JRadioButton myShowDialogOnMergedWithConflict;
  private final JRadioButton[] myOnFileMergedWithConflictGroup;

  // LibreCVS upstream-patch: the "Team workflow" group (team-features).
  private JCheckBox myShowTags;
  private JCheckBox myCopyFileList;
  private JCheckBox myWeeklyTag;
  private JCheckBox myPutOnTag;
  private final TeamFeaturesSettings myTeamFeatures;

  // LibreCVS upstream-patch: the history period (history-period-setting).
  private JBIntSpinner myHistoryPeriod;
  private final HistoryPeriodField myHistoryPeriodField;
  private final Project myProject;

  public CvsConfigurationPanel(final Project project) {
    myTeamFeatures = TeamFeaturesSettings.getInstance(project);
    // LibreCVS upstream-patch: the history period (history-period-setting).
    myProject = project;
    myHistoryPeriodField = new HistoryPeriodField(myHistoryPeriod);
    myHistoryPeriod.setToolTipText(CvsBundle.message("tooltip.history.period"));
    myOnFileMergedWithConflictGroup = new JRadioButton[]{
      myShowDialogOnMergedWithConflict,
      myGetLatestVersionOnMergedWithConflict,
      mySkipOnMergedWithConflict
    };

    myConfigureGlobalButton.addActionListener(e -> {
      final ConfigureCvsGlobalSettingsDialog dialog = new ConfigureCvsGlobalSettingsDialog(project);
      dialog.show();
    });
  }

  // LibreCVS upstream-patch: called by the form for its custom components (history-period-setting).
  private void createUIComponents() {
    myHistoryPeriod = HistoryPeriodField.createSpinner();
  }

  public static void addBrowseHandler(Project project, final TextFieldWithBrowseButton field, final String title) {
    final FileChooserDescriptor descriptor = FileChooserDescriptorFactory.createSingleFileNoJarsDescriptor();
    // LibreCVS upstream-patch: the title goes through the descriptor; the title/description overload is scheduled for
    // removal (the description was null).
    field.addBrowseFolderListener(project, descriptor.withTitle(title), new TextComponentAccessor<JTextField>() {
      @Override
      public String getText(JTextField textField) {
        String text = textField.getText();
        if (!text.isEmpty()) {
          text = CvsApplicationLevelConfiguration.convertToIOFilePath(text);
        }
        return text;
      }

      @Override
      public void setText(JTextField textField, @NotNull String text) {
        textField.setText(text);
      }
    });
  }

  public void updateFrom(CvsConfiguration config, CvsApplicationLevelConfiguration appLevelConfiguration) {
    myConfigurations = new ArrayList<>(appLevelConfiguration.CONFIGURATIONS);
    myShowOutput.setSelected(config.SHOW_OUTPUT);
    myMakeNewFilesReadOnly.setSelected(config.MAKE_NEW_FILES_READONLY);
    myOnFileMergedWithConflictGroup[config.SHOW_CORRUPTED_PROJECT_FILES].setSelected(true);
    // LibreCVS upstream-patch: the "Team workflow" group (team-features).
    myShowTags.setSelected(myTeamFeatures.getShowTags());
    myCopyFileList.setSelected(myTeamFeatures.getCopyFileList());
    myWeeklyTag.setSelected(myTeamFeatures.getWeeklyTag());
    myPutOnTag.setSelected(myTeamFeatures.getPutOnTag());
    // LibreCVS upstream-patch: the history period (history-period-setting).
    myHistoryPeriodField.reset(myProject);

    myDefaultTextFileKeywordSubstitution.removeAllItems();
    for (final KeywordSubstitutionWrapper keywordSubstitution : KeywordSubstitutionWrapper.values()) {
      myDefaultTextFileKeywordSubstitution.addItem(keywordSubstitution);
    }
    myDefaultTextFileKeywordSubstitution.setSelectedItem(
      KeywordSubstitutionWrapper.getValue(config.DEFAULT_TEXT_FILE_SUBSTITUTION));
  }

  @Options.Values
  private static int getSelected(JRadioButton[] group) {
    if (group[0].isSelected()) return Options.SHOW_DIALOG;
    if (group[1].isSelected()) return Options.PERFORM_ACTION_AUTOMATICALLY;
    if (group[2].isSelected()) return Options.DO_NOTHING;
    LOG.assertTrue(false);
    return -1;
  }

  public void saveTo(CvsConfiguration config, CvsApplicationLevelConfiguration appLevelConfiguration) {
    appLevelConfiguration.CONFIGURATIONS = myConfigurations;

    config.MAKE_NEW_FILES_READONLY = myMakeNewFilesReadOnly.isSelected();
    config.DEFAULT_TEXT_FILE_SUBSTITUTION = selectedSubstitution();

    config.SHOW_OUTPUT = myShowOutput.isSelected();
    config.SHOW_CORRUPTED_PROJECT_FILES = getSelected(myOnFileMergedWithConflictGroup);
    // LibreCVS upstream-patch: the "Team workflow" group (team-features).
    myTeamFeatures.update(myShowTags.isSelected(), myCopyFileList.isSelected(),
                          myWeeklyTag.isSelected(), myPutOnTag.isSelected());
    // LibreCVS upstream-patch: the history period (history-period-setting).
    myHistoryPeriodField.apply(myProject);
  }

  private String selectedSubstitution() {
    return ((KeywordSubstitutionWrapper)myDefaultTextFileKeywordSubstitution.getSelectedItem()).getSubstitution().toString();
  }

  public boolean equalsTo(CvsConfiguration config,
                          CvsApplicationLevelConfiguration appLevelConfiguration) {
    return new HashSet<>(appLevelConfiguration.CONFIGURATIONS).equals(new HashSet<>(myConfigurations))
           && config.MAKE_NEW_FILES_READONLY == myMakeNewFilesReadOnly.isSelected()
           && config.SHOW_OUTPUT == myShowOutput.isSelected()
           && config.SHOW_CORRUPTED_PROJECT_FILES == getSelected(myOnFileMergedWithConflictGroup)
           && config.DEFAULT_TEXT_FILE_SUBSTITUTION.equals(selectedSubstitution())
           // LibreCVS upstream-patch: the "Team workflow" group (team-features).
           && myTeamFeatures.getShowTags() == myShowTags.isSelected()
           && myTeamFeatures.getCopyFileList() == myCopyFileList.isSelected()
           && myTeamFeatures.getWeeklyTag() == myWeeklyTag.isSelected()
           && myTeamFeatures.getPutOnTag() == myPutOnTag.isSelected()
           // LibreCVS upstream-patch: the history period (history-period-setting).
           && !myHistoryPeriodField.isModified(myProject);
  }

  public JComponent getPanel() {
    return myPanel;
  }

}
