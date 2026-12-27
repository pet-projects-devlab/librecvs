/*
 * Copyright 2000-2015 JetBrains s.r.o.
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
package com.intellij.cvsSupport2.checkinProject;

import by.devlab.cvs.team.TeamFeaturesSettings;
import com.intellij.CvsBundle;
import com.intellij.cvsSupport2.config.CvsConfiguration;
import com.intellij.cvsSupport2.cvsoperations.cvsTagOrBranch.TagsHelper;
import com.intellij.cvsSupport2.cvsoperations.cvsTagOrBranch.ui.TagNameFieldOwner;
import com.intellij.cvsSupport2.ui.experts.importToCvs.CvsFieldValidator;
import com.intellij.openapi.project.Project;
import com.intellij.openapi.ui.InputException;
import com.intellij.openapi.ui.TextFieldWithBrowseButton;
import com.intellij.openapi.vcs.FilePath;
import com.intellij.openapi.vcs.ui.RefreshableOnComponent;

import javax.swing.*;
import java.awt.event.ActionEvent;
import java.awt.event.ActionListener;
import java.util.Collection;

public class AdditionalOptionsPanel implements RefreshableOnComponent, TagNameFieldOwner {

  private JPanel myPanel;
  private TextFieldWithBrowseButton myTagName;
  private JCheckBox myTag;
  private JLabel myErrorLabel;
  private JCheckBox myOverrideExisting;
  // LibreCVS upstream-patch: "Commit and tag with the current week"; when selected, the tag fields are not used.
  private JCheckBox myWeekTag;
  // LibreCVS upstream-patch: the weekly option is shown and used only while its Team workflow switch is on.
  private final TeamFeaturesSettings myTeamFeatures;

  private final CvsConfiguration myConfiguration;
  private boolean myIsCorrect = true;
  private String myErrorMessage;

  public AdditionalOptionsPanel(CvsConfiguration configuration, Collection<FilePath> files, Project project) {
    myConfiguration = configuration;
    myTeamFeatures = TeamFeaturesSettings.getInstance(project);
    TagsHelper.addChooseBranchAction(myTagName, files, project);
    myTag.addActionListener(new ActionListener() {
      @Override
      public void actionPerformed(ActionEvent e) {
        updateEnable();
      }
    });
    myWeekTag.addActionListener(e -> updateEnable());
    CvsFieldValidator.installOn(this, myTagName.getTextField(), myErrorLabel, new AbstractButton[]{myTag});
  }

  /** LibreCVS upstream-patch: a selected weekly option that its switch hides counts as not selected. */
  private boolean weekTagInEffect() {
    return myTeamFeatures.getWeeklyTag() && myWeekTag.isSelected();
  }

  private void updateEnable() {
    final boolean week = weekTagInEffect();
    myTag.setEnabled(!week);
    final boolean tag = myTag.isSelected() && !week;
    myTagName.setEnabled(tag);
    myOverrideExisting.setEnabled(tag);
  }

  @Override
  public void refresh() {
    myTagName.setText(myConfiguration.TAG_AFTER_PROJECT_COMMIT_NAME);
    myOverrideExisting.setSelected(false); // always reset override existing checkbox
    myWeekTag.setSelected(myConfiguration.TAG_WITH_CURRENT_WEEK);
    updateEnable();
  }

  @Override
  public void saveState() {
    if (!myIsCorrect) {
      throw new InputException(CvsBundle.message("error.message.incorrect.tag.name", myErrorMessage), myTagName);
    }
    myConfiguration.TAG_AFTER_PROJECT_COMMIT = myTag.isSelected();
    myConfiguration.OVERRIDE_EXISTING_TAG_FOR_PROJECT = myOverrideExisting.isSelected();
    myConfiguration.TAG_AFTER_PROJECT_COMMIT_NAME = myTagName.getText().trim();
    // LibreCVS upstream-patch: the remembered selection stays while the option is hidden.
    if (myTeamFeatures.getWeeklyTag()) {
      myConfiguration.TAG_WITH_CURRENT_WEEK = myWeekTag.isSelected();
    }
  }

  @Override
  public void restoreState() {
    refresh();
  }

  @Override
  public JComponent getComponent() {
    // LibreCVS upstream-patch: the IDE keeps this panel between commits and asks for the component each time it shows
    // the options, so a change of the switch is seen here.
    myWeekTag.setVisible(myTeamFeatures.getWeeklyTag());
    updateEnable();
    return myPanel;
  }

  @Override
  public void enableOkAction() {
    myIsCorrect = true;
  }

  @Override
  public void disableOkAction(String errorMessage) {
    myIsCorrect = false;
    myErrorMessage = errorMessage;
  }

  @Override
  public boolean tagFieldIsActive() {
    return myTag.isSelected() && !weekTagInEffect();
  }

  @org.jetbrains.annotations.TestOnly
  public JCheckBox weekTagCheckBox() {
    return myWeekTag;
  }
}