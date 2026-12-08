package au.edu.eq.questionbank.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testfx.api.FxRobot;
import org.testfx.framework.junit5.Start;
import org.testfx.util.WaitForAsyncUtils;

import au.edu.eq.questionbank.ApplicationConfig;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumRepository;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumWriter;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.service.workpackage.SubjectDeletionService;
import au.edu.eq.questionbank.ui.audit.CorpusDashboardPane;
import au.edu.eq.questionbank.ui.curriculum.CurriculumSelectorPane;
import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DialogPane;
import javafx.scene.control.MenuBar;
import javafx.scene.control.MenuItem;
import javafx.scene.control.TableView;
import javafx.stage.Stage;

@Tag("ui")
@Tag("workflow-ui")
class SubjectDeletionWorkflowTest extends QuestionBankApplicationUiTestBase {

	private Path propertiesFile;

	@Override
	public void prepareFixture(UiLifecycleTrace trace) throws Exception {
		super.prepareFixture(trace);
		propertiesFile = applicationConfig.dataRoot().resolve("test-options.properties");
		ApplicationConfig.saveDataRoot(propertiesFile, applicationConfig.dataRoot());
	}

	@Override
	@Start
	void start(Stage stage) throws Exception {
		super.start(stage);
		setField(application, "applicationPropertiesFile", propertiesFile);
	}

	@Override
	boolean seedCurriculum() {
		return false;
	}

	@Test
	void optionsSaveAndCancelControlVisibilityWithoutPersistingPermission(FxRobot robot) throws Exception {
		String originalProperties = Files.readString(propertiesFile);
		robot.interact(() -> {
			assertFalse(deleteMenuItem().isVisible());
			assertTrue(primaryStage.getScene().getRoot().lookupAll("#delete-subject").isEmpty());
		});
		changeDeletionOption(robot, false, true, false);
		robot.interact(() -> assertFalse(deleteMenuItem().isVisible()));
		changeDeletionOption(robot, false, true, true);
		robot.interact(() -> {
			assertTrue(deleteMenuItem().isVisible());
			assertTrue(deleteMenuItem().isDisable(), "Deletion requires a selected Subject");
		});
		changeDeletionOption(robot, true, false, false);
		robot.interact(() -> assertTrue(deleteMenuItem().isVisible()));
		changeDeletionOption(robot, true, false, true);
		robot.interact(() -> assertFalse(deleteMenuItem().isVisible()));
		assertEquals(originalProperties, Files.readString(propertiesFile));
		assertEquals(0, deletionCount());
	}

	@Test
	void missingSelectionCannotInvokeDeletionEvenThroughDirectAction(FxRobot robot) throws Exception {
		changeDeletionOption(robot, false, true, true);
		robot.interact(() -> deleteMenuItem().fire());
		assertDisarmed(robot);
		assertEquals(0, deletionCount());
	}

	@Test
	void rejectedBusyInvocationStillConsumesPermission(FxRobot robot) throws Exception {
		prepare(robot);
		changeDeletionOption(robot, false, true, true);
		setField(application, "packageImportInProgress", true);
		try {
			robot.interact(() -> deleteMenuItem().fire());
		} finally {
			setField(application, "packageImportInProgress", false);
		}
		assertDisarmed(robot);
		assertEquals(0, deletionCount());
	}

	@Test
	void inspectionFailureDisarmsBeforeShowingError(FxRobot robot) throws Exception {
		prepare(robot);
		changeDeletionOption(robot, false, true, true);
		robot.interact(() -> comboBox(robot, "#curriculum-subject").getSelectionModel().selectLast());
		awaitDashboard(robot, 0);
		try (var connection = new SqliteDatabase(databasePath).openConnection();
				var statement = connection.createStatement()) {
			statement.execute("DELETE FROM subjects WHERE subject_name = 'Physics'");
		}
		Platform.runLater(() -> deleteMenuItem().fire());
		waitForDialogShowing(robot, "Delete Subject");
		DialogPane error = showingDialogPane(robot, "Delete Subject");
		robot.interact(() -> {
			assertFalse(deleteMenuItem().isVisible());
			assertEquals("The Subject cannot be deleted.", error.getHeaderText());
			((Button) error.lookupButton(ButtonType.OK)).fire();
		});
		assertDisarmed(robot);
		assertEquals(0, deletionCount());
	}

	@Test
	void restartingApplicationDefaultsToHiddenEvenWhenPreviouslyEnabled(FxRobot robot) throws Exception {
		changeDeletionOption(robot, false, true, true);
		String savedProperties = Files.readString(propertiesFile);
		robot.interact(() -> {
			try {
				application.stop();
				primaryStage.hide();
				application = new QuestionBankApplication();
				setField(application, "applicationPropertiesFile", propertiesFile);
				invoke(application, "startApplication", new Class<?>[] { Stage.class, ApplicationConfig.class },
						primaryStage, ApplicationConfig.load(propertiesFile));
				assertFalse(deleteMenuItem().isVisible());
			} catch (Exception failure) {
				throw new AssertionError(failure);
			}
		});
		changeDeletionOption(robot, false, false, false);
		assertEquals(savedProperties, Files.readString(propertiesFile));
	}

	@Test
	void invocationTargetsSubjectSelectedAfterEnabling(FxRobot robot) throws Exception {
		prepare(robot);
		changeDeletionOption(robot, false, true, true);
		robot.interact(() -> comboBox(robot, "#curriculum-subject").getSelectionModel().selectLast());
		awaitDashboard(robot, 0);
		DialogPane confirmation = invokeDeletion(robot);
		robot.interact(() -> {
			assertEquals("Delete Physics?", confirmation.getHeaderText());
			((Button) confirmation.lookupButton(ButtonType.CANCEL)).fire();
		});
		assertDisarmed(robot);
		assertEquals(0, deletionCount());
	}

	@Test
	void failedBackupLeavesSubjectIntactAndPermissionDisarmed(FxRobot robot) throws Exception {
		prepare(robot);
		Files.writeString(applicationConfig.dataRoot().resolve("backups"), "Blocked backup destination");
		DialogPane confirmation = openConfirmation(robot);
		confirmDeletion(robot, confirmation);
		waitForDialogShowing(robot, "Subject Deletion");
		DialogPane failure = showingDialogPane(robot, "Subject Deletion");
		robot.interact(() -> {
			assertEquals("The Subject could not be deleted.", failure.getHeaderText());
			((Button) failure.lookupButton(ButtonType.OK)).fire();
		});
		assertDisarmed(robot);
		assertEquals(0, deletionCount());
		assertEquals(2, new SqliteCurriculumRepository(new SqliteDatabase(databasePath)).findAllSubjects().size());
	}

	@Test
	void cancellationPreservesSubjectAndCreatesNoDeletionEvidence(FxRobot robot) throws Exception {
		prepare(robot);
		DialogPane confirmation = openConfirmation(robot);
		robot.interact(() -> ((Button) confirmation.lookupButton(ButtonType.CANCEL)).fire());
		assertDisarmed(robot);
		assertEquals(2, new SqliteCurriculumRepository(new SqliteDatabase(databasePath)).findAllSubjects().size());
		assertEquals(0, deletionCount());
		robot.interact(() -> assertEquals("Biology", comboBox(robot, "#curriculum-subject").getValue().toString()));
	}

	@Test
	void deletionRefreshesChoicesAndDashboardIncludingLastSubject(FxRobot robot) throws Exception {
		prepare(robot);
		deleteAndAwait(robot);
		assertNull(field(application, "corpusDashboardPane", CorpusDashboardPane.class));
		assertTrue(robot.lookup("#corpus-dashboard-exams").queryAll().isEmpty());
		ComboBox<Subject> subjects = comboBox(robot, "#curriculum-subject");
		robot.interact(() -> {
			assertEquals(1, subjects.getItems().size());
			assertEquals("Physics", subjects.getItems().getFirst().getName());
			subjects.getSelectionModel().selectFirst();
		});
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> evaluateOnFx(robot, () -> {
			var node = primaryStage.getScene().getRoot().lookup("#corpus-dashboard-exams");
			return node instanceof TableView<?> table && table.getItems().isEmpty();
		}));
		deleteAndAwait(robot);
		robot.interact(() -> {
			assertTrue(subjects.getItems().isEmpty());
			assertNull(subjects.getValue());
			assertTrue(deleteMenuItem().isDisable());
		});
		assertEquals(2, deletionCount());
		assertNull(field(application, "workingSubject", Subject.class));
		assertNull(field(application, "corpusDashboardPane", CorpusDashboardPane.class));
		assertTrue(new SqliteCurriculumRepository(new SqliteDatabase(databasePath)).findAllSubjects().isEmpty());
	}

	private void prepare(FxRobot robot) throws Exception {
		var writer = new SqliteCurriculumWriter(new SqliteDatabase(databasePath));
		Subject biology = writer.insertSubject("Biology");
		writer.insertSubject("Physics");
		try (var connection = new SqliteDatabase(databasePath).openConnection();
				var statement = connection.createStatement()) {
			statement.execute("INSERT INTO exam_providers (id, provider_name) VALUES (1, 'Synthetic provider')");
			statement.execute("INSERT INTO exams (subject_id, provider_id, exam_year, exam_name) VALUES ("
					+ biology.getId() + ", 1, 2026, 'Synthetic exam')");
		}
		var selector = field(application, "curriculumSelectorPane", CurriculumSelectorPane.class);
		robot.interact(() -> {
			selector.refreshSubjects();
			selector.selectSubject(biology);
		});
		awaitDashboard(robot, 1);
	}

	private void awaitDashboard(FxRobot robot, int examCount) throws Exception {
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> evaluateOnFx(robot, () -> {
			var node = primaryStage.getScene().getRoot().lookup("#corpus-dashboard-exams");
			return node instanceof TableView<?> table && table.getItems().size() == examCount;
		}));
	}

	@Test
	void legacyEvidenceWarningCanBeCancelledWithoutStartingDeletion(FxRobot robot) throws Exception {
		prepare(robot);
		AtomicBoolean finished = new AtomicBoolean();
		var selection = new SubjectDeletionService.Selection(1, UUID.randomUUID(), "Biology", UUID.randomUUID(), true);
		Platform.runLater(() -> SubjectDeletionDialog.show(primaryStage, new SubjectDeletionService(applicationConfig),
				selection, _ -> {
					throw new AssertionError("Cancellation must not delete");
				}, () -> finished.set(true)));
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> !robot.lookup("#subject-deletion-original-required").queryAll().isEmpty());
		DialogPane warning = robot.lookup("#subject-deletion-original-required").queryAs(DialogPane.class);
		robot.interact(() -> {
			assertTrue(warning.getContentText().contains("deletion is blocked"));
			assertTrue(warning.getContentText().contains("exact last accepted"));
			((Button) warning.lookupButton(ButtonType.CANCEL)).fire();
		});
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, finished::get);
		assertEquals(0, deletionCount());
		assertEquals(2, new SqliteCurriculumRepository(new SqliteDatabase(databasePath)).findAllSubjects().size());
	}

	@Test
	void pendingCleanupShowsSubjectBackupAndSafeRecoveryInstructions(FxRobot robot) {
		UUID operation = UUID.randomUUID();
		var backup = applicationConfig.dataRoot().resolve("backups/synthetic.zip");
		robot.interact(() -> SubjectDeletionDialog.showPendingCleanup(primaryStage,
				List.of(new SubjectDeletionService.PendingCleanup(operation, "Biology", backup,
						"Changed file: synthetic.pdf"))));
		DialogPane warning = robot.lookup("#subject-cleanup-pending").queryAs(DialogPane.class);
		robot.interact(() -> {
			String message = warning.getContentText();
			assertTrue(message.contains("Biology"));
			assertTrue(message.contains(operation.toString()));
			assertTrue(message.contains(backup.toString()));
			assertTrue(message.contains("Unrelated Subjects remain usable"));
			assertTrue(message.contains("Do not move files used by another Subject"));
			assertTrue(message.contains("restart to retry"));
			((Button) warning.lookupButton(ButtonType.OK)).fire();
		});
	}

	private DialogPane openConfirmation(FxRobot robot) throws Exception {
		changeDeletionOption(robot, false, true, true);
		return invokeDeletion(robot);
	}

	private DialogPane invokeDeletion(FxRobot robot) throws Exception {
		robot.interact(() -> {
			assertTrue(deleteMenuItem().isVisible());
			assertFalse(deleteMenuItem().isDisable());
		});
		Platform.runLater(() -> deleteMenuItem().fire());
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> !robot.lookup("#delete-subject-confirmation").queryAll().isEmpty());
		robot.interact(() -> assertFalse(deleteMenuItem().isVisible(), "Disarm before confirmation is answered"));
		return robot.lookup("#delete-subject-confirmation").queryAs(DialogPane.class);
	}

	private void deleteAndAwait(FxRobot robot) throws Exception {
		DialogPane confirmation = openConfirmation(robot);
		confirmDeletion(robot, confirmation);
		WaitForAsyncUtils.waitFor(30, TimeUnit.SECONDS, () -> !robot.lookup("#subject-deleted").queryAll().isEmpty());
		DialogPane success = robot.lookup("#subject-deleted").queryAs(DialogPane.class);
		robot.interact(() -> ((Button) success.lookupButton(ButtonType.OK)).fire());
		assertFalse(field(application, "packageImportInProgress", Boolean.class));
		assertDisarmed(robot);
	}

	private void confirmDeletion(FxRobot robot, DialogPane confirmation) {
		robot.interact(() -> {
			ButtonType action = confirmation.getButtonTypes().stream()
					.filter(type -> type.getButtonData() == ButtonBar.ButtonData.OK_DONE).findFirst().orElseThrow();
			((Button) confirmation.lookupButton(action)).fire();
		});
	}

	private MenuItem deleteMenuItem() {
		return fileMenuItems().stream().filter(item -> "delete-subject".equals(item.getId())).findFirst().orElseThrow();
	}

	private List<MenuItem> fileMenuItems() {
		MenuBar menuBar = (MenuBar) primaryStage.getScene().getRoot().lookup(".menu-bar");
		return menuBar.getMenus().getFirst().getItems();
	}

	private void changeDeletionOption(FxRobot robot, boolean expected, boolean selected, boolean save) {
		Platform.runLater(() -> fileMenuItems().stream().filter(item -> "Op_tions...".equals(item.getText()))
				.findFirst().orElseThrow().fire());
		waitForDialogShowing(robot, "Options");
		DialogPane options = showingDialogPane(robot, "Options");
		robot.interact(() -> {
			CheckBox checkbox = (CheckBox) options.lookup("#subject-deletion-enabled");
			assertEquals(expected, checkbox.isSelected());
			checkbox.setSelected(selected);
			ButtonType action = save ? options.getButtonTypes().stream()
					.filter(type -> type.getButtonData() == ButtonBar.ButtonData.OK_DONE).findFirst().orElseThrow()
					: ButtonType.CANCEL;
			((Button) options.lookupButton(action)).fire();
		});
		waitForDialogHidden(robot, "Options");
	}

	private void assertDisarmed(FxRobot robot) {
		robot.interact(() -> assertFalse(deleteMenuItem().isVisible()));
		changeDeletionOption(robot, false, false, false);
		robot.interact(() -> deleteMenuItem().fire());
		assertTrue(robot.lookup("#delete-subject-confirmation").queryAll().isEmpty());
	}

	private int deletionCount() throws Exception {
		try (var connection = new SqliteDatabase(databasePath).openConnection();
				var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT COUNT(*) FROM subject_deletions")) {
			rows.next();
			return rows.getInt(1);
		}
	}
}
