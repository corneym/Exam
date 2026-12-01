package au.edu.eq.questionbank.ui;

import static au.edu.eq.questionbank.service.workpackage.LegacyAssignmentCaptureFixture.question;
import static au.edu.eq.questionbank.service.workpackage.LegacyAssignmentCaptureFixture.request;
import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.testfx.api.FxRobot;
import org.testfx.framework.junit5.ApplicationExtension;
import org.testfx.framework.junit5.Start;
import org.testfx.util.WaitForAsyncUtils;

import au.edu.eq.questionbank.ApplicationConfig;
import au.edu.eq.questionbank.ManagedDataLayout;
import au.edu.eq.questionbank.repository.assessment.SqliteAnswerWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteExamWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionCaptureService;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableContentRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;
import au.edu.eq.questionbank.service.workpackage.ContributionExporter;
import au.edu.eq.questionbank.service.workpackage.ExchangeRecord;
import au.edu.eq.questionbank.service.workpackage.LegacyAssignmentCaptureFixture;
import au.edu.eq.questionbank.service.workpackage.MasterContributionIntake;
import au.edu.eq.questionbank.service.workpackage.WorkAssignmentLedger;
import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.DialogPane;
import javafx.scene.control.TableView;
import javafx.stage.Stage;
import javafx.stage.Window;

@Tag("ui")
@Tag("workflow-ui")
@ExtendWith(ApplicationExtension.class)
class LegacyContributionReviewWorkflowTest {

	private QuestionBankApplication application;
	private Path archive;
	private final Map<String, ExchangeRecord> completed = new HashMap<>();
	private LegacyAssignmentCaptureFixture fixture;
	private final Map<String, Long> masterIds = new HashMap<>();
	private Stage stage;

	@Start
	void start(Stage primary) throws Exception {
		stage = primary;
		Path directory = Files.createTempDirectory("legacy-contribution-review-");
		fixture = LegacyAssignmentCaptureFixture.create(directory);
		var worker = fixture.contributorDatabase();
		var capture = new SqliteQuestionCaptureService(worker);
		var snapshots = new SqlitePortableContentRepository(worker);
		for (String code : List.of("6", "6a")) {
			masterIds.put(code, question(fixture.database(), code).getId());
			var saved = capture.save(request(question(worker, code)));
			completed.put(code, snapshots.snapshot(EntityType.QUESTION, saved.getId()).record());
		}
		var template = request(question(worker, "6"));
		capture.save(new SqliteQuestionCaptureService.Request(SqliteQuestionCaptureService.Operation.NEW,
				template.booklet(), null, "12", template.marks(), template.regions(), template.classification(),
				template.responseType(), null, null, false));
		new SqliteAnswerWriter(worker, new SqliteExamWriter(worker)).insertAnswer(question(worker, "6"),
				"Physics answer", List.of());
		archive = directory.resolve("physics-contribution.examwork");
		new ContributionExporter(worker, new ManagedDataLayout(fixture.contributor().dataRoot()))
				.export(fixture.assignment(), archive);
		application = new QuestionBankApplication();
		var startup = QuestionBankApplication.class.getDeclaredMethod("startApplication", Stage.class,
				ApplicationConfig.class);
		startup.setAccessible(true);
		startup.invoke(application, stage, fixture.coordinator());
	}

	@AfterEach
	void stop() throws Exception {
		WaitForAsyncUtils.asyncFx(() -> {
			for (Window window : List.copyOf(Window.getWindows())) {
				if (window != stage && window.getScene() != null
						&& window.getScene().getRoot() instanceof DialogPane pane) {
					var close = pane.getButtonTypes().contains(ButtonType.CANCEL) ? ButtonType.CANCEL : ButtonType.OK;
					if (pane.lookupButton(close) instanceof Button button) {
						button.fire();
					}
				}
			}
			if (application != null) {
				application.stop();
			}
			return null;
		}).get();
	}

	@Test
	void receivedLegacyCompletionCanBeReviewedCancelledRetriedAndMerged(FxRobot robot) throws Exception {
		WaitForAsyncUtils.waitFor(15, TimeUnit.SECONDS,
				() -> WaitForAsyncUtils.asyncFx(
						() -> stage.getScene().getRoot() instanceof ApplicationBusyOverlay overlay && !overlay.isBusy())
						.get());
		var ledger = new WorkAssignmentLedger(fixture.database());
		byte[] baseline = ledger.readBaseline(fixture.assignment()).records();

		// Reproduce the durable state left when an earlier display failed after intake.
		new MasterContributionIntake(fixture.database()).receive(archive);
		assertEquals(1, countRows("contribution_intake_packages"));
		assertEquals(0, countRows("contribution_review_batches"));
		openReview();
		DialogPane review = awaitDialog("Review Contribution", "Contribution Review");
		assertEquals("QCAA 2020 External Assessment", review.getHeaderText(), review.getContentText());
		assertReviewContents(robot, review);
		assertEquals(1, countRows("contribution_intake_packages"));
		assertEquals(4, countRows("contribution_intake_proposals"));
		assertEquals(0, countRows("contribution_review_batches"));
		assertTrue(question(fixture.database(), "6").getContentParts().isEmpty());
		robot.interact(() -> ((Button) review.lookupButton(ButtonType.CANCEL)).fire());

		// Receipt already exists before display/approval. Reopening the identical
		// archive must resume that receipt, including after a failed earlier display.
		var receipt = new MasterContributionIntake(fixture.database()).receive(archive);
		assertTrue(receipt.duplicate());
		openReview();
		DialogPane retry = awaitDialog("Review Contribution", "Contribution Review");
		assertReviewContents(robot, retry);
		Platform.runLater(() -> ((Button) retry.lookupButton(MasterContributionReviewDialog.MERGE)).fire());
		DialogPane result = awaitDialog("Contribution Merged", "Contribution Merge Failed");
		assertEquals("The contribution has been merged successfully.", result.getHeaderText(), result.getContentText());
		assertTrue(result.getContentText().contains("Verified backup:"));
		assertTrue(result.getContentText().contains("Returned records merged: 4"));
		robot.interact(() -> ((Button) result.lookupButton(ButtonType.OK)).fire());
		for (String code : List.of("6", "6a")) {
			var saved = question(fixture.database(), code);
			var actual = new SqlitePortableContentRepository(fixture.database())
					.snapshot(EntityType.QUESTION, saved.getId()).record();
			assertEquals(masterIds.get(code).longValue(), saved.getId());
			assertEquals(completed.get(code).recordId(), actual.recordId());
			assertEquals(completed.get(code).values(), actual.values());
		}
		assertEquals(4, new SqliteQuestionRepository(fixture.database()).findAll().size());
		assertEquals("Physics answer", question(fixture.database(), "6").getAnswer().getAnswerText());
		assertEquals(WorkAssignmentLedger.State.COMPLETE, ledger.find(fixture.assignment()).orElseThrow().state());
		assertEquals(0, countRows("exam_work_assignment_exam_locks"));
		assertEquals(1, countRows("contribution_intake_packages"));
		assertEquals(1, countRows("contribution_review_batches"));
		assertArrayEquals(baseline, ledger.readBaseline(fixture.assignment()).records());

		// Once applied, the closed assignment is rejected during intake, before
		// review eligibility is assessed. It must not record or apply another return.
		openReview();
		DialogPane rejected = awaitDialog("Contribution Intake Failed");
		assertEquals("The contributor return could not be received.", rejected.getHeaderText());
		assertTrue(
				rejected.getContentText()
						.contains("Contribution requires an active locally issued assignment with its Exam lock"),
				rejected.getContentText());
		robot.interact(() -> ((Button) rejected.lookupButton(ButtonType.OK)).fire());
		assertEquals(1, countRows("contribution_intake_packages"));
		assertEquals(4, countRows("contribution_intake_proposals"));
		assertEquals(1, countRows("contribution_review_batches"));
		assertEquals(4, new SqliteQuestionRepository(fixture.database()).findAll().size());
		assertEquals(WorkAssignmentLedger.State.COMPLETE, ledger.find(fixture.assignment()).orElseThrow().state());
		assertArrayEquals(baseline, ledger.readBaseline(fixture.assignment()).records());
		fixture.database().verifyIntegrity();
	}

	private void assertReviewContents(FxRobot robot, DialogPane review) {
		robot.interact(() -> {
			assertFalse(review.lookupButton(MasterContributionReviewDialog.MERGE).isDisabled());
			@SuppressWarnings("unchecked")
			var table = (TableView<MasterContributionReviewDialog.ReturnedItem>) review
					.lookup("#contribution-review-records");
			assertEquals(4, table.getItems().size());
			assertEquals(2, table.getItems().stream()
					.filter(item -> item.description().equals("Completed existing Question")).count());
			assertTrue(table.getItems().stream()
					.anyMatch(item -> item.item().equals("Question 12") && item.description().equals("New Question")));
		});
	}

	private DialogPane awaitDialog(String... titles) throws Exception {
		List<String> terminalTitles = new ArrayList<>(List.of(titles));
		terminalTitles.addAll(List.of("Contribution Intake Failed", "Contribution Review", "Contribution Merge Failed",
				"Coordinator Contribution", "Dashboard Refresh", "Contribution Not Available"));
		String[] observedTitles = terminalTitles.toArray(String[]::new);
		try {
			WaitForAsyncUtils.waitFor(45, TimeUnit.SECONDS,
					() -> WaitForAsyncUtils.asyncFx(() -> findDialog(observedTitles) != null).get());
		} catch (TimeoutException failure) {
			throw new AssertionError("Expected dialog " + List.of(titles) + "; showing: "
					+ WaitForAsyncUtils.asyncFx(this::describeDialogs).get(), failure);
		}
		return WaitForAsyncUtils.asyncFx(() -> {
			DialogPane pane = findDialog(observedTitles);
			String title = ((Stage) pane.getScene().getWindow()).getTitle();
			assertTrue(List.of(titles).contains(title),
					() -> "Expected dialog " + List.of(titles) + "; showing: " + describeDialogs());
			return pane;
		}).get();
	}

	private long countRows(String table) throws Exception {
		try (var connection = fixture.database().openConnection();
				var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
			assertTrue(rows.next());
			return rows.getLong(1);
		}
	}

	private String describeDialogs() {
		List<String> descriptions = new ArrayList<>();
		for (Window window : Window.getWindows()) {
			if (window instanceof Stage dialog && window.getScene().getRoot() instanceof DialogPane pane) {
				descriptions.add(dialog.getTitle() + " [" + pane.getHeaderText() + "] " + pane.getContentText());
			}
		}
		return descriptions.toString();
	}

	private DialogPane findDialog(String... titles) {
		for (Window window : Window.getWindows()) {
			if (window instanceof Stage dialog && List.of(titles).contains(dialog.getTitle())
					&& window.getScene().getRoot() instanceof DialogPane pane) {
				return pane;
			}
		}
		return null;
	}

	private void openReview() throws Exception {
		var route = QuestionBankApplication.class.getDeclaredMethod("startCoordinatorContributionReview", Stage.class,
				ApplicationConfig.class, Path.class);
		route.setAccessible(true);
		WaitForAsyncUtils.asyncFx(() -> {
			route.invoke(application, stage, fixture.coordinator(), archive);
			return null;
		}).get();
	}
}
