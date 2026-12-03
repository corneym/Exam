package au.edu.eq.questionbank.ui;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testfx.api.FxRobot;
import org.testfx.framework.junit5.Start;
import org.testfx.util.WaitForAsyncUtils;

import au.edu.eq.questionbank.ApplicationConfig;
import au.edu.eq.questionbank.LegacyImportPreferences;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumRepository;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.ui.exam.ExamAssetsPane;
import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.DialogPane;
import javafx.scene.control.MenuBar;
import javafx.scene.layout.HBox;
import javafx.stage.Stage;

@Tag("ui")
@Tag("workflow-ui")
class LegacyImportOptionsWorkflowTest extends QuestionBankApplicationUiTestBase {

	@Override
	@Start
	void start(Stage stage) throws Exception {
		super.start(stage);
	}

	@Test
	void saveUpdatesLayoutImmediatelyAndCancelLeavesPreferenceUnchanged(FxRobot robot) throws Exception {
		openExamAssets(robot);
		ExamAssetsPane pane = field(application, "examAssetsPane", ExamAssetsPane.class);
		Path properties = field(application, "applicationPropertiesFile", Path.class);
		String original = Files.readString(properties);
		assertVisibility(robot, pane, false);
		changeOption(robot, primaryStage, false, true, false);
		assertVisibility(robot, pane, false);
		assertEquals(original, Files.readString(properties));
		changeOption(robot, primaryStage, false, true, true);
		assertVisibility(robot, pane, true);
		assertTrue(LegacyImportPreferences.load(properties));
		robot.interact(() -> legacyControl(pane).setSelected(true));
		changeOption(robot, primaryStage, true, false, false);
		assertVisibility(robot, pane, true);
		assertTrue(LegacyImportPreferences.load(properties));
		changeOption(robot, primaryStage, true, false, true);
		assertVisibility(robot, pane, false);
		robot.interact(() -> assertFalse(legacyControl(pane).isSelected()));
		assertFalse(LegacyImportPreferences.load(properties));
		assertTrue(primaryStage.isShowing());
	}

	@Test
	void restartingRestoresEachSavedStateInOptionsAndExamAssets(FxRobot robot) throws Exception {
		Path properties = field(application, "applicationPropertiesFile", Path.class);
		boolean previous = false;
		for (boolean enabled : new boolean[] { true, false }) {
			changeOption(robot, primaryStage, previous, enabled, true);
			robot.interact(() -> {
				try {
					application.stop();
					primaryStage.hide();
					application = new QuestionBankApplication();
					setField(application, "applicationPropertiesFile", properties);
					invoke(application, "startApplication", new Class<?>[] { Stage.class, ApplicationConfig.class },
							primaryStage, ApplicationConfig.load(properties));
				} catch (Exception failure) {
					throw new AssertionError(failure);
				}
			});
			assertVisibility(robot, field(application, "examAssetsPane", ExamAssetsPane.class), enabled);
			changeOption(robot, primaryStage, enabled, !enabled, false);
			assertEquals(enabled, LegacyImportPreferences.load(properties));
			previous = enabled;
		}
	}

	@Test
	void disabledLaunchersReturnWithoutOpeningDialogsOrChangingPendingWork(FxRobot robot) throws Exception {
		robot.interact(() -> {
			try {
				invoke(application, "showLegacyQuestionImportFromExamAssets", new Class<?>[0]);
				invoke(application, "importLegacyQuestionMetadata",
						new Class<?>[] { Stage.class, ApplicationConfig.class, boolean.class }, primaryStage,
						applicationConfig, true);
				assertFalse(field(application, "legacyQuestionImportDashboardOwned", Boolean.class));
			} catch (Exception failure) {
				throw new AssertionError(failure);
			}
		});
		assertTrue(robot.lookup("#legacy-question-import-workbook").tryQuery().isEmpty());
	}

	@Test
	void enablingKeepsSubjectAndAssignmentRestrictions(FxRobot robot) throws Exception {
		ExamAssetsPane pane = field(application, "examAssetsPane", ExamAssetsPane.class);
		changeOption(robot, primaryStage, false, true, true);
		robot.interact(() -> {
			assertTrue(legacyControl(pane).isDisabled(), "No Working Subject is selected");
			try {
				pane.refresh(
						new SqliteCurriculumRepository(new SqliteDatabase(databasePath)).findAllSubjects().getFirst());
			} catch (Exception failure) {
				throw new AssertionError(failure);
			}
			assertFalse(legacyControl(pane).isDisabled());
			pane.setStructureAuthority(true, Set.of(), null, Set.of());
			pane.setLegacyImportEnabled(false);
			pane.setLegacyImportEnabled(true);
			assertTrue(legacyControl(pane).isDisabled());
			pane.setStructureAuthority(false, Set.of(), 1L, Set.of(1L));
			pane.setLegacyImportEnabled(true);
			assertTrue(legacyControl(pane).isDisabled());
			pane.setStructureAuthority(false, Set.of(), null, Set.of());
			pane.setLegacyImportEnabled(true);
			assertFalse(legacyControl(pane).isDisabled());
		});
		assertVisibility(robot, pane, true);
	}

	static void changeOption(FxRobot robot, Stage stage, boolean expected, boolean selected, boolean save) {
		Platform.runLater(() -> {
			MenuBar menu = (MenuBar) stage.getScene().getRoot().lookup(".menu-bar");
			menu.getMenus().getFirst().getItems().stream().filter(item -> "Op_tions...".equals(item.getText()))
					.findFirst().orElseThrow().fire();
		});
		waitForDialogShowing(robot, "Options");
		DialogPane options = showingDialogPane(robot, "Options");
		robot.interact(() -> {
			CheckBox checkbox = (CheckBox) options.lookup("#legacy-excel-import-enabled");
			assertEquals("Enable legacy Excel import", checkbox.getText());
			assertEquals(expected, checkbox.isSelected());
			checkbox.setSelected(selected);
			ButtonType action = save ? options.getButtonTypes().stream()
					.filter(type -> type.getButtonData() == ButtonBar.ButtonData.OK_DONE).findFirst().orElseThrow()
					: ButtonType.CANCEL;
			((Button) options.lookupButton(action)).fire();
		});
		waitForDialogHidden(robot, "Options");
	}

	private void openExamAssets(FxRobot robot) throws Exception {
		robot.interact(() -> comboBox(robot, "#curriculum-subject").getSelectionModel().selectFirst());
		WaitForAsyncUtils.waitFor(30, TimeUnit.SECONDS, () -> evaluateOnFx(robot, () -> {
			var button = primaryStage.getScene().getRoot().lookup("#corpus-dashboard-add-exam");
			return button instanceof Button add && !add.isDisabled();
		}));
		fireControl(robot, "#corpus-dashboard-add-exam");
		WaitForAsyncUtils.waitFor(30, TimeUnit.SECONDS, () -> evaluateOnFx(robot,
				() -> primaryStage.getScene().getRoot().lookup("#exam-assets-workspace") != null));
	}

	private static CheckBox legacyControl(ExamAssetsPane pane) {
		return assertDoesNotThrow(() -> field(pane, "legacyImportCheckBox", CheckBox.class));
	}

	private static void assertVisibility(FxRobot robot, ExamAssetsPane pane, boolean enabled) {
		robot.interact(() -> {
			CheckBox legacy = legacyControl(pane);
			assertEquals(enabled, legacy.isVisible());
			assertEquals(enabled, legacy.isManaged());
			HBox row = (HBox) legacy.getParent();
			assertEquals(enabled ? 2 : 1, row.getChildren().stream().filter(javafx.scene.Node::isManaged).count());
			if (!enabled) {
				assertTrue(legacy.isDisabled());
			}
		});
	}
}
