package au.edu.eq.questionbank.ui;

import java.nio.file.Files;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.testfx.api.FxRobot;
import org.testfx.framework.junit5.ApplicationExtension;
import org.testfx.framework.junit5.Start;
import org.testfx.util.WaitForAsyncUtils;

import au.edu.eq.questionbank.ApplicationConfig;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.repository.identity.SqlitePortableContentRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;
import au.edu.eq.questionbank.service.audit.QuestionCorpusWorkItem;
import au.edu.eq.questionbank.service.workpackage.AssignedQuestionCompletion;
import au.edu.eq.questionbank.service.workpackage.LegacyAssignmentCaptureFixture;
import au.edu.eq.questionbank.service.workpackage.SqliteContributorAssignmentSessionRepository;
import au.edu.eq.questionbank.ui.audit.CorpusDashboardPane;
import au.edu.eq.questionbank.ui.capture.QuestionCapturePane;
import au.edu.eq.questionbank.ui.pdf.PdfWorkspacePane;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TableView;
import javafx.stage.Stage;

@Tag("ui")
@Tag("workflow-ui")
@ExtendWith(ApplicationExtension.class)
class IssuedRelationshipQuestionCaptureWorkflowTest {

	private QuestionBankApplication application;
	private LegacyAssignmentCaptureFixture fixture;
	private Stage stage;

	@Test
	void issuedRelationshipsRemainUnchangedDuringQueueEntryAndCapture(FxRobot robot) throws Exception {
		var worker = fixture.contributorDatabase();
		var snapshots = new SqlitePortableContentRepository(worker);
		Question originalA = question("6a");
		Question originalB = question("6b");
		Question originalC = question("6c");
		Question originalD = question("6d");
		Assertions.assertTrue(originalA.hasSourceQuestion());
		Assertions.assertFalse(originalA.hasSharedContext());
		Assertions.assertTrue(originalB.hasSharedContext());
		Assertions.assertFalse(originalC.hasSourceQuestion());
		Assertions.assertFalse(originalC.hasSharedContext());
		Assertions.assertTrue(originalD.isSharedContextUnresolved());
		var beforeA = snapshots.snapshot(EntityType.QUESTION, originalA.getId()).record();
		var beforeB = snapshots.snapshot(EntityType.QUESTION, originalB.getId()).record();
		var beforeC = snapshots.snapshot(EntityType.QUESTION, originalC.getId()).record();
		var beforeD = snapshots.snapshot(EntityType.QUESTION, originalD.getId()).record();
		var baseline = new SqliteContributorAssignmentSessionRepository(worker).readBaseline(fixture.assignment());
		openQuestion(robot, originalA);

		// Queue entry must neither inherit a sibling's context
		// nor create a previously missing SourceQuestion relationship.
		Assertions.assertEquals(beforeA, snapshots.snapshot(EntityType.QUESTION, originalA.getId()).record());
		Assertions.assertEquals(beforeB, snapshots.snapshot(EntityType.QUESTION, originalB.getId()).record());
		Assertions.assertEquals(beforeC, snapshots.snapshot(EntityType.QUESTION, originalC.getId()).record());
		Assertions.assertEquals(beforeD, snapshots.snapshot(EntityType.QUESTION, originalD.getId()).record());
		robot.interact(() -> {
			assertContextCreationUnavailable();
			Assertions.assertNull(stage.getScene().lookup("#question-shared-context-preview"));
		});
		captureAndSave(robot, "6a");
		awaitSelected("6b");
		robot.interact(() -> {
			assertContextCreationUnavailable();

			// The existing coordinator-owned context must
			// remain visible for reference.
			Assertions.assertNotNull(stage.getScene().lookup("#question-shared-context-preview"));
		});
		captureAndSave(robot, "6b");
		awaitSelected("6c");
		robot.interact(() -> {
			assertContextCreationUnavailable();

			// No context from the previous Question may survive
			// the transition to an issued Question without one.
			Assertions.assertNull(stage.getScene().lookup("#question-shared-context-preview"));
		});
		captureAndSave(robot, "6c");
		awaitSelected("6d");
		robot.interact(() -> {
			assertContextCreationUnavailable();
			Assertions.assertTrue(stage.getScene().lookup("#save-question").isDisabled());
			var status = (Label) stage.getScene().lookup("#shared-context-status");
			Assertions.assertTrue(status.getText().contains("coordinator"));

			// The worker can leave an unresolved issued Question
			// and continue other eligible work.
			var queue = (ComboBox<?>) stage.getScene().lookup("#imported-question");
			for (int index = 0; index < queue.getItems().size(); index++) {
				if (queue.getItems().get(index) instanceof Question q && q.getQuestionCode().equals("6")) {
					queue.getSelectionModel().select(index);
					break;
				}
			}
		});
		awaitSelected("6");
		var afterA = snapshots.snapshot(EntityType.QUESTION, originalA.getId()).record();
		var afterB = snapshots.snapshot(EntityType.QUESTION, originalB.getId()).record();
		var afterC = snapshots.snapshot(EntityType.QUESTION, originalC.getId()).record();
		Assertions.assertTrue(AssignedQuestionCompletion.permits(beforeA, afterA));
		Assertions.assertTrue(AssignedQuestionCompletion.permits(beforeB, afterB));
		Assertions.assertTrue(AssignedQuestionCompletion.permits(beforeC, afterC));
		Assertions.assertEquals(beforeD, snapshots.snapshot(EntityType.QUESTION, originalD.getId()).record());
		Assertions.assertFalse(question("6a").hasSharedContext());
		Assertions.assertEquals(originalB.getSharedContext().getId(), question("6b").getSharedContext().getId());
		Assertions.assertFalse(question("6c").hasSourceQuestion());
		Assertions.assertFalse(question("6c").hasSharedContext());
		var finalBaseline = new SqliteContributorAssignmentSessionRepository(worker).readBaseline(fixture.assignment());
		Assertions.assertArrayEquals(baseline.records(), finalBaseline.records());
		Assertions.assertArrayEquals(baseline.assets(), finalBaseline.assets());
		worker.verifyIntegrity();
	}

	@Start
	void start(Stage primary) throws Exception {
		stage = primary;
		fixture = LegacyAssignmentCaptureFixture
				.createWithIncompleteRelationships(Files.createTempDirectory("issued-relationships-ui-"));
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

	private void assertContextCreationUnavailable() {
		var option = (CheckBox) stage.getScene().lookup("#first-region-shared-context");
		Assertions.assertFalse(option.isVisible());
		Assertions.assertFalse(option.isManaged());
		Assertions.assertTrue(option.isDisabled());
		Assertions.assertFalse(option.isSelected());
		Assertions.assertFalse(pane().isCapturingSharedContext());
	}

	private void awaitSelected(String code) throws Exception {
		WaitForAsyncUtils.waitFor(15, TimeUnit.SECONDS, () -> WaitForAsyncUtils.asyncFx(() -> {
			Question selected = selected();
			return selected != null && selected.getQuestionCode().equals(code) && !pane().isSaveInProgress();
		}).get());
	}

	private void captureAndSave(FxRobot robot, String code) throws Exception {
		robot.interact(() -> pane().acceptSelection(
				new PdfWorkspacePane.RegionSelection(PdfWorkspacePane.DocumentMode.EXAM, 1, .1, .4, .7, .2)));
		robot.interact(() -> ((Button) stage.getScene().lookup("#add-question-region")).fire());
		robot.interact(() -> {
			var save = (Button) stage.getScene().lookup("#save-question");
			Assertions.assertFalse(save.isDisabled());
			save.fire();
		});
		WaitForAsyncUtils.waitFor(15, TimeUnit.SECONDS, () -> question(code).getRegions().size() == 1);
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

	private void openQuestion(FxRobot robot, Question question) throws Exception {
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
			exams.getSelectionModel().selectFirst();
			booklets.getSelectionModel().selectFirst();
			TableView<?> work = dashboardControl("questionTable", TableView.class);
			Button complete = dashboardControl("completeSelectedQuestionButton", Button.class);

			// First verify that an issued Question explicitly requiring
			// missing Shared Context cannot enter correction.
			int blockedIndex = -1;
			int targetIndex = -1;
			for (int index = 0; index < work.getItems().size(); index++) {
				if (work.getItems().get(index) instanceof QuestionCorpusWorkItem item) {
					if (item.question().getQuestionCode().equals("6d")) {
						blockedIndex = index;
					}
					if (item.question().getId() == question.getId()) {
						targetIndex = index;
					}
				}
			}
			Assertions.assertTrue(blockedIndex >= 0);
			Assertions.assertTrue(targetIndex >= 0);
			work.getSelectionModel().clearAndSelect(blockedIndex);
			Assertions.assertTrue(complete.isDisabled());
			complete.fire();
			Assertions.assertNotNull(stage.getScene().lookup("#corpus-dashboard-exams"));

			// An eligible issued Question in the same booklet must
			// remain available for initial body capture.
			work.getSelectionModel().clearAndSelect(targetIndex);
			Assertions.assertFalse(complete.isDisabled());
			complete.fire();
		});
		awaitSelected(question.getQuestionCode());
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

	private Question question(String code) {
		return LegacyAssignmentCaptureFixture.question(fixture.contributorDatabase(), code);
	}

	private Question selected() {
		var node = stage.getScene().lookup("#imported-question");
		return node instanceof ComboBox<?> box && box.getValue() instanceof Question question ? question : null;
	}
}
