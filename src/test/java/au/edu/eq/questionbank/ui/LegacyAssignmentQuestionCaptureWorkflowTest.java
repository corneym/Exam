package au.edu.eq.questionbank.ui;

import static au.edu.eq.questionbank.service.workpackage.LegacyAssignmentCaptureFixture.question;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.testfx.api.FxRobot;
import org.testfx.framework.junit5.ApplicationExtension;
import org.testfx.framework.junit5.Start;
import org.testfx.util.WaitForAsyncUtils;

import au.edu.eq.questionbank.ApplicationConfig;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.QuestionResponseType;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableContentRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;
import au.edu.eq.questionbank.service.audit.QuestionCorpusWorkItem;
import au.edu.eq.questionbank.service.workpackage.AssignedQuestionCompletion;
import au.edu.eq.questionbank.service.workpackage.LegacyAssignmentCaptureFixture;
import au.edu.eq.questionbank.ui.audit.CorpusDashboardPane;
import au.edu.eq.questionbank.ui.capture.QuestionCapturePane;
import au.edu.eq.questionbank.ui.pdf.PdfWorkspacePane;
import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DialogPane;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.stage.Stage;
import javafx.stage.Window;

@Tag("ui")
@Tag("workflow-ui")
@ExtendWith(ApplicationExtension.class)
class LegacyAssignmentQuestionCaptureWorkflowTest {

	private QuestionBankApplication application;
	private LegacyAssignmentCaptureFixture fixture;
	private Stage stage;

	@Test
	void failedSaveRetainsQueueAndContentReportsCauseAndCanBeRetried(FxRobot robot) throws Exception {
		openAndStage(robot);
		Question original = question(fixture.contributorDatabase(), "6");
		var snapshots = new SqlitePortableContentRepository(fixture.contributorDatabase());
		var before = snapshots.snapshot(EntityType.QUESTION, original.getId()).record();
		try (var connection = fixture.contributorDatabase().openConnection();
				var statement = connection.createStatement()) {
			statement.execute("""
					CREATE TRIGGER fail_second_content BEFORE INSERT ON question_content_parts
					WHEN NEW.content_order = 1 BEGIN SELECT RAISE(ABORT, 'Injected legacy content failure'); END
					""");
		}
		Platform.runLater(() -> ((Button) stage.getScene().lookup("#save-question")).fire());
		WaitForAsyncUtils.waitFor(15, TimeUnit.SECONDS,
				() -> WaitForAsyncUtils.asyncFx(() -> failureDialog() != null).get());
		robot.interact(() -> {
			DialogPane dialog = failureDialog();
			TextArea details = (TextArea) dialog.getExpandableContent();
			assertTrue(details.getText().contains("Could not save question capture atomically"));
			assertTrue(details.getText().contains("Caused by:"));
			assertTrue(details.getText().contains("Injected legacy content failure"));
			assertFalse(details.isEditable());
			assertEquals("6", selected().getQuestionCode());
			assertTrue(pane().hasAcceptedRegions());
			((Button) dialog.lookupButton(ButtonType.OK)).fire();
		});
		assertEquals(before, snapshots.snapshot(EntityType.QUESTION, original.getId()).record());
		try (var connection = fixture.contributorDatabase().openConnection();
				var statement = connection.createStatement()) {
			statement.execute("DROP TRIGGER fail_second_content");
		}
		fire(robot, "#save-question");
		awaitCommittedAndAdvanced();
	}

	@Test
	void initialImportedQuestionSaveCommitsBeforeAdvancingQueue(FxRobot robot) throws Exception {
		openAndStage(robot);
		fire(robot, "#save-question");
		awaitCommittedAndAdvanced();
		assertEquals(3, new SqliteQuestionRepository(fixture.contributorDatabase()).findAll().size());
	}

	@Test
	void issuedQuestionMetadataIsReadOnlyAndMultipartBodyCaptureSucceeds(FxRobot robot) throws Exception {
		openAndStage(robot);
		robot.interact(() -> {
			assertEquals("6", selected().getQuestionCode());
			assertIssuedMetadataControlsLocked();
		});
		fire(robot, "#save-question");
		awaitCommittedAndAdvanced();
		Question original = question(fixture.contributorDatabase(), "6a");
		assertFalse(original.hasSharedContext());
		assertFalse(original.isSharedContextUnresolved());
		assertTrue(original.getContentParts().isEmpty());
		var snapshots = new SqlitePortableContentRepository(fixture.contributorDatabase());
		var before = snapshots.snapshot(EntityType.QUESTION, original.getId()).record();
		robot.interact(() -> {

			// Queue advancement must establish the next Question's
			// ownership and prevent multipart context creation.
			assertEquals("6a", selected().getQuestionCode());
			assertIssuedMetadataControlsLocked();
			assertFalse(pane().isCapturingSharedContext());
			assertEquals("Add Region", ((Button) stage.getScene().lookup("#add-question-region")).getText());
		});
		for (double y : new double[] { .1, .5 }) {
			robot.interact(() -> pane().acceptSelection(
					new PdfWorkspacePane.RegionSelection(PdfWorkspacePane.DocumentMode.EXAM, 1, .1, y, .7, .2)));
			fire(robot, "#add-question-region");
		}
		robot.interact(() -> assertFalse(stage.getScene().lookup("#save-question").isDisabled()));
		fire(robot, "#save-question");
		WaitForAsyncUtils.waitFor(15, TimeUnit.SECONDS,
				() -> question(fixture.contributorDatabase(), "6a").getRegions().size() == 2);
		WaitForAsyncUtils.waitFor(15, TimeUnit.SECONDS,
				() -> WaitForAsyncUtils.asyncFx(() -> !pane().isSaveInProgress()).get());
		Question saved = question(fixture.contributorDatabase(), "6a");
		var after = snapshots.snapshot(EntityType.QUESTION, saved.getId()).record();
		assertEquals(original.getId(), saved.getId());
		assertEquals(before.recordId(), after.recordId());
		assertEquals(original.getQuestionCode(), saved.getQuestionCode());
		assertEquals(original.getMarks(), saved.getMarks());
		assertEquals(original.getClassification().getId(), saved.getClassification().getId());
		assertEquals(original.getResponseType(), saved.getResponseType());
		assertEquals(original.hasSourceQuestion(), saved.hasSourceQuestion());
		if (original.hasSourceQuestion()) {
			assertEquals(original.getSourceQuestion().getId(), saved.getSourceQuestion().getId());
		}
		assertFalse(saved.hasSharedContext());
		assertFalse(saved.isSharedContextUnresolved());
		assertEquals(3, new SqliteQuestionRepository(fixture.contributorDatabase()).findAll().size());
		fixture.contributorDatabase().verifyIntegrity();
	}

	@Start
	void start(Stage primary) throws Exception {
		stage = primary;
		fixture = LegacyAssignmentCaptureFixture.create(Files.createTempDirectory("legacy-assignment-ui-"), true);
		application = new QuestionBankApplication();
		var startup = QuestionBankApplication.class.getDeclaredMethod("startApplication", Stage.class,
				ApplicationConfig.class);
		startup.setAccessible(true);
		startup.invoke(application, stage, fixture.contributor());
	}

	@AfterEach
	void stop() throws Exception {
		if (application != null) {
			WaitForAsyncUtils.asyncFx(() -> {
				application.stop();
				return null;
			}).get();
		}
	}

	@Test
	void unknownIssuedResponseTypeCanEnterCaptureFromSelectedQuestionAction(FxRobot robot) throws Exception {
		var worker = fixture.contributorDatabase();
		Question original = question(worker, "6a");
		assertEquals(QuestionResponseType.UNKNOWN, original.getResponseType());
		var snapshots = new SqlitePortableContentRepository(worker);
		var before = snapshots.snapshot(EntityType.QUESTION, original.getId()).record();
		selectDashboardBooklet(robot);
		robot.interact(() -> {
			TableView<?> work = dashboardControl("questionTable", TableView.class);
			work.getSelectionModel().clearSelection();
			int selectedIndex = -1;
			for (int index = 0; index < work.getItems().size(); index++) {
				if (work.getItems().get(index) instanceof QuestionCorpusWorkItem item
						&& item.question().getId() == original.getId()) {
					selectedIndex = index;
					break;
				}
			}
			assertTrue(selectedIndex >= 0);
			work.getSelectionModel().select(selectedIndex);
		});
		Button complete = dashboardControl("completeSelectedQuestionButton", Button.class);
		robot.interact(() -> {
			assertFalse(complete.isDisabled());
			complete.fire();
		});
		WaitForAsyncUtils.waitFor(15, TimeUnit.SECONDS, () -> WaitForAsyncUtils.asyncFx(
				() -> selected() != null && selected().getId() == original.getId() && !pane().isSaveInProgress())
				.get());
		robot.interact(this::assertIssuedMetadataControlsLocked);
		robot.interact(() -> pane().acceptSelection(
				new PdfWorkspacePane.RegionSelection(PdfWorkspacePane.DocumentMode.EXAM, 1, .1, .4, .7, .2)));
		fire(robot, "#add-question-region");
		robot.interact(() -> assertFalse(stage.getScene().lookup("#save-question").isDisabled()));
		fire(robot, "#save-question");
		WaitForAsyncUtils.waitFor(15, TimeUnit.SECONDS, () -> question(worker, "6a").getRegions().size() == 1);
		WaitForAsyncUtils.waitFor(15, TimeUnit.SECONDS,
				() -> WaitForAsyncUtils.asyncFx(() -> !pane().isSaveInProgress()).get());
		Question saved = question(worker, "6a");
		assertEquals(original.getId(), saved.getId());
		assertEquals(QuestionResponseType.UNKNOWN, saved.getResponseType());
		var after = snapshots.snapshot(EntityType.QUESTION, saved.getId()).record();
		assertTrue(AssignedQuestionCompletion.permits(before, after));
		assertFalse(saved.hasSharedContext());
		assertEquals(3, new SqliteQuestionRepository(worker).findAll().size());
		worker.verifyIntegrity();
	}

	private void assertIssuedMetadataControlsLocked() {
		var scene = stage.getScene();
		assertTrue(scene.lookup("#question-code").isDisabled());
		assertTrue(scene.lookup("#question-marks").isDisabled());
		assertTrue(scene.lookup("#classification-context").isDisabled());
		assertTrue(scene.lookup("#question-response-type-multiple-choice").isDisabled());
		assertTrue(scene.lookup("#question-response-type-written").isDisabled());
		var sharedContextOption = (CheckBox) scene.lookup("#first-region-shared-context");
		assertFalse(sharedContextOption.isVisible());
		assertFalse(sharedContextOption.isManaged());
		assertTrue(sharedContextOption.isDisabled());
		assertFalse(sharedContextOption.isSelected());

		// Even attempted semantic activation of the disabled control
		// must not initiate a Shared Context workflow.
		sharedContextOption.fire();
		assertFalse(sharedContextOption.isSelected());
		assertFalse(pane().isCapturingSharedContext());
	}

	private void awaitCommittedAndAdvanced() throws Exception {
		WaitForAsyncUtils.waitFor(15, TimeUnit.SECONDS,
				() -> question(fixture.contributorDatabase(), "6").getRegions().size() == 2);
		WaitForAsyncUtils.waitFor(15, TimeUnit.SECONDS, () -> WaitForAsyncUtils.asyncFx(
				() -> selected() != null && selected().getQuestionCode().equals("6a") && !pane().isSaveInProgress())
				.get());
	}

	private <T> T dashboardControl(String name, Class<T> type) {
		try {
			var dashboardField = QuestionBankApplication.class.getDeclaredField("corpusDashboardPane");
			dashboardField.setAccessible(true);
			Object dashboard = dashboardField.get(application);
			var controlField = CorpusDashboardPane.class.getDeclaredField(name);
			controlField.setAccessible(true);
			return type.cast(controlField.get(dashboard));
		} catch (ReflectiveOperationException failure) {
			throw new AssertionError(failure);
		}
	}

	private DialogPane failureDialog() {
		for (Window window : Window.getWindows()) {
			if (window.getScene() != null && window.getScene().getRoot() instanceof DialogPane dialog
					&& "Question could not be saved.".equals(dialog.getHeaderText())) {
				return dialog;
			}
		}
		return null;
	}

	private void fire(FxRobot robot, String id) {
		robot.interact(() -> ((Button) stage.getScene().lookup(id)).fire());
	}

	private void openAndStage(FxRobot robot) throws Exception {
		selectDashboardBooklet(robot);
		Question imported = question(fixture.contributorDatabase(), "6");
		Button capture = dashboardControl("captureQuestionsButton", Button.class);

		// Exercise the actual Dashboard action rather than invoking
		// the application capture route reflectively.
		robot.interact(() -> {
			assertFalse(capture.isDisabled());
			capture.fire();
		});
		WaitForAsyncUtils.waitFor(15, TimeUnit.SECONDS, () -> WaitForAsyncUtils
				.asyncFx(() -> selected() != null && selected().getId() == imported.getId()).get());
		for (double y : new double[] { .1, .5 }) {

			// Supply the selection geometry through the production
			// selection boundary, since pointer hit-testing is not
			// the behaviour under test.
			robot.interact(() -> pane().acceptSelection(
					new PdfWorkspacePane.RegionSelection(PdfWorkspacePane.DocumentMode.EXAM, 1, .1, y, .7, .2)));
			fire(robot, "#add-question-region");
		}
		robot.interact(() -> assertFalse(stage.getScene().lookup("#save-question").isDisabled()));
	}

	private QuestionCapturePane pane() {
		try {
			var field = QuestionBankApplication.class.getDeclaredField("questionCapturePane");
			field.setAccessible(true);
			return (QuestionCapturePane) field.get(application);
		} catch (ReflectiveOperationException failure) {
			throw new AssertionError(failure);
		}
	}

	private void selectDashboardBooklet(FxRobot robot) throws Exception {
		WaitForAsyncUtils.waitFor(15, TimeUnit.SECONDS, () -> WaitForAsyncUtils.asyncFx(() -> {
			if (!(stage.getScene().getRoot() instanceof ApplicationBusyOverlay overlay) || overlay.isBusy()) {
				return false;
			}
			var node = stage.getScene().lookup("#corpus-dashboard-exams");
			return node instanceof TableView<?> table && !table.getItems().isEmpty();
		}).get());
		robot.interact(() -> {
			TableView<?> exams = dashboardControl("examTable", TableView.class);
			TableView<?> booklets = dashboardControl("bookletTable", TableView.class);
			assertEquals(1, exams.getItems().size());
			exams.getSelectionModel().selectFirst();
			assertEquals(1, booklets.getItems().size());
			booklets.getSelectionModel().selectFirst();
		});
	}

	private Question selected() {
		var node = stage.getScene().lookup("#imported-question");
		return node instanceof ComboBox<?> box && box.getValue() instanceof Question question ? question : null;
	}
}
