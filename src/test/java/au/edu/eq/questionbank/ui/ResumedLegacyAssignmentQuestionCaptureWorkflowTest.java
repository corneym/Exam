package au.edu.eq.questionbank.ui;

import java.nio.file.Files;
import java.util.List;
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
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionCaptureService;
import au.edu.eq.questionbank.repository.identity.SqlitePortableContentRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;
import au.edu.eq.questionbank.service.workpackage.AssignedQuestionCompletion;
import au.edu.eq.questionbank.service.workpackage.LegacyAssignmentCaptureFixture;
import au.edu.eq.questionbank.ui.capture.QuestionCapturePane;
import au.edu.eq.questionbank.ui.pdf.PdfWorkspacePane;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.stage.Stage;

@Tag("ui")
@Tag("workflow-ui")
@ExtendWith(ApplicationExtension.class)
class ResumedLegacyAssignmentQuestionCaptureWorkflowTest {

	private QuestionBankApplication application;
	private LegacyAssignmentCaptureFixture fixture;
	private Stage stage;

	@Test
	void resumedAssignmentOffersOnlyOutstandingIssuedQuestion(FxRobot robot) throws Exception {
		var worker = fixture.contributorDatabase();
		var snapshots = new SqlitePortableContentRepository(worker);
		var savedA = LegacyAssignmentCaptureFixture.question(worker, "6a");
		var pendingB = LegacyAssignmentCaptureFixture.question(worker, "6b");
		var beforeA = snapshots.snapshot(EntityType.QUESTION, savedA.getId()).record();
		var beforeB = snapshots.snapshot(EntityType.QUESTION, pendingB.getId()).record();
		openQuestion(robot, pendingB);
		robot.interact(() -> {
			var queue = (ComboBox<?>) stage.getScene().lookup("#imported-question");
			var codes = queue.getItems().stream().map(item -> ((Question) item).getQuestionCode()).toList();
			Assertions.assertEquals(List.of("6b"), codes);
			Assertions.assertTrue(stage.getScene().lookup("#classification-context").isDisabled());
			Assertions.assertTrue(stage.getScene().lookup("#question-response-type-written").isDisabled());
			var context = (CheckBox) stage.getScene().lookup("#first-region-shared-context");
			Assertions.assertFalse(context.isVisible());
			Assertions.assertTrue(context.isDisabled());
			Assertions.assertFalse(pane().isCapturingSharedContext());
		});
		robot.interact(() -> pane().acceptSelection(
				new PdfWorkspacePane.RegionSelection(PdfWorkspacePane.DocumentMode.EXAM, 1, .1, .4, .7, .2)));
		robot.interact(() -> ((Button) stage.getScene().lookup("#add-question-region")).fire());
		robot.interact(() -> {
			var save = (Button) stage.getScene().lookup("#save-question");
			Assertions.assertFalse(save.isDisabled());
			save.fire();
		});
		WaitForAsyncUtils.waitFor(15, TimeUnit.SECONDS,
				() -> LegacyAssignmentCaptureFixture.question(worker, "6b").getRegions().size() == 1);
		WaitForAsyncUtils.waitFor(15, TimeUnit.SECONDS,
				() -> WaitForAsyncUtils.asyncFx(() -> !pane().isSaveInProgress()).get());

		// The resumed capture must leave earlier completed
		// work and all issued relationships unchanged.
		Assertions.assertEquals(beforeA, snapshots.snapshot(EntityType.QUESTION, savedA.getId()).record());
		var afterB = snapshots.snapshot(EntityType.QUESTION, pendingB.getId()).record();
		Assertions.assertTrue(AssignedQuestionCompletion.permits(beforeB, afterB));
		Assertions.assertFalse(LegacyAssignmentCaptureFixture.question(worker, "6b").hasSharedContext());
		worker.verifyIntegrity();
	}

	@Start
	void start(Stage primary) throws Exception {
		stage = primary;
		fixture = LegacyAssignmentCaptureFixture
				.createWithTwoUncapturedParts(Files.createTempDirectory("resumed-assignment-ui-"));
		var worker = fixture.contributorDatabase();
		var capture = new SqliteQuestionCaptureService(worker);

		// Prepare persisted work representing an earlier
		// contributor capture session.
		for (String code : List.of("6", "6a")) {
			capture.save(LegacyAssignmentCaptureFixture.request(LegacyAssignmentCaptureFixture.question(worker, code)));
		}

		// Start a fresh application instance against the
		// existing contributor installation.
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

	private void openQuestion(FxRobot robot, Question question) throws Exception {
		WaitForAsyncUtils.waitFor(15, TimeUnit.SECONDS, () -> WaitForAsyncUtils
				.asyncFx(() -> stage.getScene().lookup("#corpus-dashboard-exams") != null).get());
		var route = QuestionBankApplication.class.getDeclaredMethod("showCorpusDashboardQuestionCorrection",
				Question.class, boolean.class);
		route.setAccessible(true);
		robot.interact(() -> {
			try {
				route.invoke(application, question, true);
			} catch (ReflectiveOperationException failure) {
				throw new AssertionError(failure);
			}
		});
		WaitForAsyncUtils.waitFor(15, TimeUnit.SECONDS, () -> WaitForAsyncUtils.asyncFx(() -> {
			var node = stage.getScene().lookup("#imported-question");
			return node instanceof ComboBox<?> queue && queue.getValue() instanceof Question selected
					&& selected.getId() == question.getId();
		}).get());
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
}
