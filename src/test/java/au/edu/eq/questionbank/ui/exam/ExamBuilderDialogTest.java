package au.edu.eq.questionbank.ui.exam;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.print.PrinterException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Queue;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType0Font;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.testfx.api.FxRobot;
import org.testfx.framework.junit5.ApplicationExtension;
import org.testfx.framework.junit5.Start;
import org.testfx.util.WaitForAsyncUtils;

import au.edu.eq.questionbank.diagnostics.PerformanceRecorder;
import au.edu.eq.questionbank.model.Answer;
import au.edu.eq.questionbank.model.AnswerFile;
import au.edu.eq.questionbank.model.AnswerRegion;
import au.edu.eq.questionbank.model.Exam;
import au.edu.eq.questionbank.model.ExamBooklet;
import au.edu.eq.questionbank.model.ExamProvider;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.QuestionRegion;
import au.edu.eq.questionbank.model.QuestionResponseType;
import au.edu.eq.questionbank.model.SourceDocument;
import au.edu.eq.questionbank.model.SourceQuestion;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.model.Subtopic;
import au.edu.eq.questionbank.model.SyllabusVersion;
import au.edu.eq.questionbank.model.Topic;
import au.edu.eq.questionbank.model.Unit;
import au.edu.eq.questionbank.pdf.PdfStore;
import au.edu.eq.questionbank.pdf.PrintableAssessmentPlan;
import au.edu.eq.questionbank.pdf.PrintableExamSettings;
import au.edu.eq.questionbank.pdf.PrintableQuestionNumbering;
import au.edu.eq.questionbank.pdf.QuestionExtractor;
import au.edu.eq.questionbank.repository.assessment.SqliteAnswerWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteExamImporter;
import au.edu.eq.questionbank.repository.assessment.SqliteExamWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionOutputApplicabilityRepository;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionRepository;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumRepository;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumWriter;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.service.retrieval.CurriculumSearchNodeExpansionService;
import au.edu.eq.questionbank.service.retrieval.QuestionPreviewService;
import au.edu.eq.questionbank.service.retrieval.QuestionRetrievalService;
import au.edu.eq.questionbank.ui.model.ExamBuilderDraft;
import au.edu.eq.questionbank.ui.model.ExamBuilderDraftFile;
import au.edu.eq.questionbank.ui.model.ExamSelectionOutcome;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionEngine;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionPool;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionRequest;
import au.edu.eq.questionbank.ui.model.SqliteMockExamStore;
import au.edu.eq.questionbank.ui.pdf.PdfWorkspacePane;
import au.edu.eq.questionbank.ui.search.ExamQuestionSelectionDialog;
import javafx.application.Platform;
import javafx.event.ActionEvent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.image.ImageView;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;

@Tag("ui")
@ExtendWith(ApplicationExtension.class)
class ExamBuilderDialogTest {

	private Stage stage;
	private final Subject subject = new Subject(1, "Chemistry");
	@TempDir
	Path tempDirectory;

	private static ExamSelectionOutcome.Generated generatedMcqCandidate(List<Question> questions) {
		List<RandomExamSelectionPool.WholeQuestionCandidate> pool = questions.stream().map(question -> {
			var subtopic = question.getClassification();
			var topic = subtopic.getParent();
			var unit = topic.getParent();
			return new RandomExamSelectionPool.WholeQuestionCandidate(List.of(question),
					List.of(new RandomExamSelectionPool.MarkAttribution(question.getId(), unit.getId(), topic.getId(),
							subtopic.getId(), 0, question.getMarks())));
		}).toList();
		var subtopic = questions.getFirst().getClassification();
		var topic = subtopic.getParent();
		var unit = topic.getParent();
		int total = questions.stream().mapToInt(Question::getMarks).sum();
		RandomExamSelectionRequest request = new RandomExamSelectionRequest(
				RandomExamSelectionRequest.Composition.MCQ_ONLY, total, total, 0, 0, 0, 0,
				List.of(new RandomExamSelectionRequest.UnitAllocation(3, unit.getId(), 100,
						Map.of(topic.getId(), 100))),
				RandomExamSelectionRequest.SelectionStrategy.FULLY_RANDOM, 12345L);
		var result = RandomExamSelectionEngine.generate(request, pool);
		assertTrue(result.compliant());
		return new ExamSelectionOutcome.Generated(request, result);
	}

	@Start
	public void start(Stage stage) {
		this.stage = stage;
		stage.setScene(new Scene(new StackPane(), 400, 300));
		stage.show();
	}

	@Test
	void acceptsGeneratedCandidateOnlyAfterReplacementConfirmation(FxRobot robot) throws Exception {
		ManagedExamFixture fixture = createManagedExamFixture();
		ExamBuilderDraft draft = new ExamBuilderDraft(fixture.subject());
		var section = ExamBuilderDraft.Section.MULTIPLE_CHOICE;
		assertTrue(draft.add(section, fixture.first()));
		UUID examinationId = draft.getExaminationId();
		ExamSelectionOutcome.Generated generated = generatedMcqCandidate(List.of(fixture.second()));
		ExamBuilderDialog dialog = createManagedExamDialog(robot, fixture, draft, true,
				(_, _, _, _) -> Optional.empty());
		robot.interact(() -> dialog.configureCompleteQuestionSelector((_, _, _, locked) -> {
			assertTrue(locked.isEmpty());
			return Optional.of(generated);
		}));
		try {
			robot.interact(dialog::show);
			Button add = robot.lookup("#exam-builder-add").queryButton();
			Button save = robot.lookup("#exam-builder-save-managed").queryButton();
			Button finalise = robot.lookup("#exam-builder-finalise").queryButton();
			Label status = robot.lookup("#exam-builder-status").queryAs(Label.class);
			CheckBox includePaperTwo = robot.lookup("#exam-builder-include-paper-two").queryAs(CheckBox.class);

			// Cancelling the replacement must preserve the old draft.
			Platform.runLater(add::fire);
			answerManagedDialog(robot, "exam-builder-managed-confirmation", ButtonBar.ButtonData.CANCEL_CLOSE);
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
					() -> status.getText().startsWith("Random candidate not accepted."));
			assertEquals(List.of(fixture.first().getId()),
					draft.getQuestions(section).stream().map(Question::getId).toList());
			assertEquals(examinationId, draft.getExaminationId());

			// Confirming publishes the complete candidate.
			Platform.runLater(add::fire);
			answerManagedDialog(robot, "exam-builder-managed-confirmation", ButtonBar.ButtonData.OK_DONE);
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
					() -> status.getText().startsWith("Random candidate accepted"));

			// Candidate acceptance reloads authoritative Question
			// records. Compare persistent identifiers rather than
			// the Java object identities of reconstructed records.
			assertEquals(List.of(fixture.second().getId()),
					draft.getQuestions(section).stream().map(Question::getId).toList());
			assertEquals(fixture.second().getMarks(), draft.getTotalMarks(section));
			assertEquals(examinationId, draft.getExaminationId());
			assertFalse(draft.isFinalised());
			assertFalse(includePaperTwo.isSelected());
			assertTrue(fixture.store().lockedQuestionIds(fixture.subject(), 2026).isEmpty());

			// Saving retains the candidate without reserving it.
			robot.interact(save::fire);
			var saved = fixture.store().find(examinationId, fixture.subject()).orElseThrow();
			assertFalse(saved.draft().isFinalised());
			assertFalse(saved.includePaperTwo());
			assertEquals(List.of(fixture.second().getId()),
					saved.draft().getQuestions(section).stream().map(Question::getId).toList());
			assertTrue(fixture.store().lockedQuestionIds(fixture.subject(), 2026).isEmpty());

			// The existing finalisation workflow creates reservations.
			Platform.runLater(finalise::fire);
			answerManagedDialog(robot, "exam-builder-managed-confirmation", ButtonBar.ButtonData.OK_DONE);
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> status.getText().startsWith("Examination finalised"));
			assertTrue(draft.isFinalised());
			assertEquals(Set.of(fixture.second().getId()), fixture.store().lockedQuestionIds(fixture.subject(), 2026));
			assertTrue(add.isDisabled());
		} finally {
			robot.interact(() -> {
				dialog.setOnCloseRequest(null);
				dialog.close();
			});
		}
	}

	@Test
	void addsReordersRemovesAndTransfersQuestions(FxRobot robot) {
		ExamBuilderDraft draft = new ExamBuilderDraft(subject);
		Question first = createQuestion(1, "7", 1, QuestionResponseType.MULTIPLE_CHOICE);
		Question second = createQuestion(2, "8", 1, QuestionResponseType.MULTIPLE_CHOICE);
		Question written = createQuestion(3, "21", 4, QuestionResponseType.WRITTEN_RESPONSE);
		Queue<List<Question>> available = new ArrayDeque<>();
		available.add(List.of(first, second));
		available.add(List.of(written));
		AtomicReference<ExamBuilderDialog> holder = new AtomicReference<>();
		robot.interact(
				() -> holder.set(new ExamBuilderDialog(stage, draft, (_, _) -> Optional.ofNullable(available.poll()))));
		ExamBuilderDialog dialog = holder.get();
		try {
			robot.interact(dialog::show);
			Button add = robot.lookup("#exam-builder-add").queryButton();
			Button up = robot.lookup("#exam-builder-up").queryButton();
			Button down = robot.lookup("#exam-builder-down").queryButton();
			Button remove = robot.lookup("#exam-builder-remove").queryButton();
			Button transfer = robot.lookup("#exam-builder-transfer").queryButton();
			ComboBox<ExamBuilderDraft.Section> sectionBox = robot.lookup("#exam-builder-section").queryComboBox();
			ListView<PrintableQuestionNumbering.NumberedQuestion> questions = robot.lookup("#exam-builder-questions")
					.queryListView();
			Label total = robot.lookup("#exam-builder-total").queryAs(Label.class);
			var mcqSection = ExamBuilderDraft.Section.MULTIPLE_CHOICE;
			assertTrue(up.isDisabled());
			assertTrue(remove.isDisabled());

			// One chooser confirmation adds both Questions.
			robot.interact(add::fire);
			assertEquals(List.of(first, second), draft.getQuestions(mcqSection));
			assertEquals(2, questions.getItems().size());
			assertFalse(up.isDisabled());
			assertTrue(down.isDisabled());
			robot.interact(up::fire);
			assertEquals(List.of(second, first), draft.getQuestions(mcqSection));
			assertEquals(second.getId(), questions.getItems().getFirst().question().getId());
			assertTrue(up.isDisabled());
			robot.interact(remove::fire);
			assertEquals(List.of(first), draft.getQuestions(mcqSection));
			assertTrue(total.getText().contains("Total: 1 marks"));
			robot.interact(() -> sectionBox.setValue(ExamBuilderDraft.Section.PAPER_ONE_WRITTEN));
			robot.interact(add::fire);
			assertEquals("2", questions.getItems().getFirst().label());
			assertFalse(transfer.isDisabled());
			robot.interact(transfer::fire);
			assertEquals(ExamBuilderDraft.Section.PAPER_TWO_WRITTEN, sectionBox.getValue());
			assertTrue(draft.getQuestions(ExamBuilderDraft.Section.PAPER_ONE_WRITTEN).isEmpty());
			assertEquals(List.of(written), draft.getQuestions(ExamBuilderDraft.Section.PAPER_TWO_WRITTEN));
			assertEquals("1", questions.getItems().getFirst().label());
			assertTrue(total.getText().contains("Total: 5 marks"));
		} finally {
			robot.interact(dialog::close);
		}
	}

	@Test
	void addsWholeMultipartSelectionFromChooser(FxRobot robot) {
		ExamBuilderDraft draft = new ExamBuilderDraft(subject);
		Question standalone = createQuestion(30, "25", 4, QuestionResponseType.WRITTEN_RESPONSE);
		SourceQuestion source = new SourceQuestion(1, standalone.getBooklet(), "21");
		Question partA = createQuestion(10, "21a", 2, QuestionResponseType.WRITTEN_RESPONSE, source);
		Question partB = createQuestion(20, "21b", 3, QuestionResponseType.WRITTEN_RESPONSE, source);
		List<Question> corpus = List.of(partB, standalone, partA);
		Queue<List<Question>> available = new ArrayDeque<>();

		// Simulate a filtered chooser returning only one
		// visible constituent of the multipart Question.
		available.add(List.of(partB));

		// Simulate a subsequent attempt to select another
		// constituent of the already selected Question.
		available.add(List.of(partA));
		AtomicReference<ExamBuilderDialog> holder = new AtomicReference<>();
		robot.interact(() -> {
			ExamBuilderDialog dialog = new ExamBuilderDialog(stage, draft,
					(_, _) -> Optional.ofNullable(available.poll()), () -> corpus);

			// Configure generation as the production application
			// does, ensuring the status label is in the scene graph.
			dialog.configureOutputAuthority(() -> {
			});
			dialog.configureGeneration((_, _, _) -> {
				throw new AssertionError("PDF generation is not expected in this test.");
			}, tempDirectory);
			holder.set(dialog);
		});
		ExamBuilderDialog dialog = holder.get();
		var paperOne = ExamBuilderDraft.Section.PAPER_ONE_WRITTEN;
		var paperTwo = ExamBuilderDraft.Section.PAPER_TWO_WRITTEN;
		try {
			robot.interact(dialog::show);
			Button add = robot.lookup("#exam-builder-add").queryButton();
			ComboBox<ExamBuilderDraft.Section> sectionBox = robot.lookup("#exam-builder-section").queryComboBox();
			ListView<PrintableQuestionNumbering.NumberedQuestion> questions = robot.lookup("#exam-builder-questions")
					.queryListView();
			Label total = robot.lookup("#exam-builder-total").queryAs(Label.class);
			Label status = robot.lookup("#exam-builder-status").queryAs(Label.class);
			robot.interact(() -> sectionBox.setValue(paperOne));
			robot.interact(add::fire);
			assertEquals(List.of(partA, partB), draft.getQuestions(paperOne));
			assertEquals(2, questions.getItems().size());
			assertEquals(List.of("1(a)", "1(b)"),
					questions.getItems().stream().map(PrintableQuestionNumbering.NumberedQuestion::label).toList());
			assertEquals("1 selected Questions — Total: 5 marks", total.getText());
			robot.interact(() -> sectionBox.setValue(paperTwo));
			robot.interact(add::fire);
			assertTrue(draft.getQuestions(paperTwo).isEmpty());
			assertTrue(status.getText().contains("unavailable"));
			assertEquals(List.of(partA, partB), draft.getQuestions(paperOne));
			assertEquals(1, draft.getTopLevelSelectedCount());
		} finally {
			robot.interact(dialog::close);
		}
	}

	@Test
	void assessmentYearResetReleasesFutureCohortOnly(FxRobot robot) throws Exception {
		ManagedExamFixture fixture = createManagedExamFixture();
		SqliteMockExamStore store = fixture.store();
		var section = ExamBuilderDraft.Section.MULTIPLE_CHOICE;

		// Establish an existing reservation for the actual calendar year.
		ExamBuilderDraft current = new ExamBuilderDraft(fixture.subject());
		assertTrue(current.add(section, fixture.first()));
		store.finalise(current, new PrintableExamSettings(fixture.subject().getName(), 2026, 5, 90, 5, 90), true);
		ExamBuilderDraft draft = new ExamBuilderDraft(fixture.subject());
		AtomicInteger observedYear = new AtomicInteger();
		AtomicReference<Set<Long>> observedLocks = new AtomicReference<>(Set.of());
		ExamBuilderDialog dialog = createManagedExamDialog(robot, fixture, draft, true, (_, _, year, locked) -> {
			observedYear.set(year);
			observedLocks.set(locked);
			return Optional.of(List.of(fixture.second()));
		});
		try {
			robot.interact(dialog::show);
			Button add = robot.lookup("#exam-builder-add").queryButton();
			Button finalise = robot.lookup("#exam-builder-finalise").queryButton();
			Button reset = robot.lookup("#exam-builder-reset-year").queryButton();
			Button newExam = robot.lookup("#exam-builder-new").queryButton();
			TextField year = robot.lookup("#exam-builder-year").queryAs(TextField.class);
			Label status = robot.lookup("#exam-builder-status").queryAs(Label.class);
			assertEquals(2026, store.currentYear());
			assertEquals("2026", year.getText());
			assertEquals("Reset assessment year...", reset.getText());

			// Invalid assessment years must be rejected before confirmation.
			for (String invalid : List.of("0", "not a year")) {
				String expectedMessage = invalid.equals("0") ? "Assessment year must be positive."
						: "Assessment year must be a whole number.";
				robot.interact(() -> year.setText(invalid));
				Platform.runLater(reset::fire);
				WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
						() -> status.getText().equals("Cannot reset annual reservations: " + expectedMessage)
								|| robot.lookup("#exam-builder-managed-confirmation").tryQuery().isPresent());
				boolean confirmationShown = robot.lookup("#exam-builder-managed-confirmation").tryQuery().isPresent();

				// Close an unexpected modal dialog before reporting failure.
				if (confirmationShown) {
					answerManagedDialog(robot, "exam-builder-managed-confirmation", ButtonBar.ButtonData.CANCEL_CLOSE);
				}
				assertFalse(confirmationShown);
				assertEquals("Cannot reset annual reservations: " + expectedMessage, status.getText());
				assertEquals(Set.of(fixture.first().getId()), store.lockedQuestionIds(fixture.subject(), 2026));
			}

			// Prepare and finalise a future examination through the UI.
			robot.interact(() -> year.setText("2027"));
			robot.interact(add::fire);
			assertEquals(2027, observedYear.get());
			assertTrue(observedLocks.get().isEmpty());
			assertEquals(1, draft.getTotalSelectedCount());
			UUID futureExamId = draft.getExaminationId();
			Platform.runLater(finalise::fire);
			answerManagedDialog(robot, "exam-builder-managed-confirmation", ButtonBar.ButtonData.OK_DONE);
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> status.getText().startsWith("Examination finalised"));
			assertTrue(draft.isFinalised());
			assertEquals("2027", year.getText());
			assertFalse(year.isEditable());
			assertEquals(Set.of(fixture.second().getId()), store.lockedQuestionIds(fixture.subject(), 2027));

			// Confirmation must identify the selected assessment year,
			// rather than the calendar year.
			Platform.runLater(reset::fire);
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
					() -> robot.lookup("#exam-builder-managed-confirmation").tryQuery().isPresent());
			DialogPane confirmation = robot.lookup("#exam-builder-managed-confirmation").queryAs(DialogPane.class);
			String header = confirmation.getHeaderText();
			answerManagedDialog(robot, "exam-builder-managed-confirmation", ButtonBar.ButtonData.CANCEL_CLOSE);
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
					() -> robot.lookup("#exam-builder-managed-confirmation").tryQuery().isEmpty());
			assertEquals("Release " + fixture.subject().getName() + " reservations for 2027?", header);

			// Cancellation must retain both years' reservations.
			assertEquals(Set.of(fixture.first().getId()), store.lockedQuestionIds(fixture.subject(), 2026));
			assertEquals(Set.of(fixture.second().getId()), store.lockedQuestionIds(fixture.subject(), 2027));

			// Confirm the future-year reset.
			Platform.runLater(reset::fire);
			answerManagedDialog(robot, "exam-builder-managed-confirmation", ButtonBar.ButtonData.OK_DONE);
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
					() -> status.getText().startsWith("Annual reservations released"));
			assertTrue(status.getText().contains("2027"));
			assertTrue(store.lockedQuestionIds(fixture.subject(), 2027).isEmpty());
			assertEquals(Set.of(fixture.first().getId()), store.lockedQuestionIds(fixture.subject(), 2026));

			// Resetting reservations must not reopen a finalised examination.
			assertTrue(draft.isFinalised());
			assertTrue(add.isDisabled());
			assertTrue(store.find(futureExamId, fixture.subject()).orElseThrow().draft().isFinalised());

			// A new examination for 2027 must receive a fresh reservation
			// snapshot and permit the previously reserved Question.
			robot.interact(newExam::fire);
			robot.interact(() -> year.setText("2027"));
			robot.interact(add::fire);
			assertNotEquals(futureExamId, draft.getExaminationId());
			assertFalse(draft.isFinalised());
			assertEquals(2027, observedYear.get());
			assertTrue(observedLocks.get().isEmpty());
			assertEquals(1, draft.getTotalSelectedCount());
			assertEquals(fixture.second().getId(), draft.getQuestions(section).getFirst().getId());
			fixture.database().verifyIntegrity();
		} finally {
			robot.interact(() -> {

				// The regenerated draft deliberately contains unsaved
				// changes. Do not open a discard confirmation during
				// test cleanup or conceal an earlier assertion failure.
				dialog.setOnCloseRequest(null);
				dialog.close();
			});
		}
	}

	@Test
	void defaultsBothPerusalTimesToFiveMinutes(FxRobot robot) {
		ExamBuilderDraft draft = new ExamBuilderDraft(subject);
		AtomicReference<ExamBuilderDialog> holder = new AtomicReference<>();
		robot.interact(() -> {
			ExamBuilderDialog dialog = new ExamBuilderDialog(stage, draft, (_, _) -> Optional.empty());
			dialog.configureOutputAuthority(() -> {
			});
			dialog.configureGeneration((_, _, _) -> {
			}, tempDirectory);
			holder.set(dialog);
		});
		ExamBuilderDialog dialog = holder.get();
		try {
			robot.interact(dialog::show);
			TextField paperOne = robot.lookup("#exam-builder-paper-one-perusal").queryAs(TextField.class);
			TextField paperTwo = robot.lookup("#exam-builder-paper-two-perusal").queryAs(TextField.class);
			assertEquals("5", paperOne.getText());
			assertEquals("5", paperTwo.getText());
		} finally {
			robot.interact(dialog::close);
		}
	}

	@Test
	void failedPdfPreviewDoesNotRetainPreviouslyDisplayedPage(FxRobot robot) throws Exception {
		ExamBuilderDraft draft = new ExamBuilderDraft(subject);
		Question written = createQuestion(1, "21", 4, QuestionResponseType.WRITTEN_RESPONSE);
		assertTrue(draft.add(ExamBuilderDraft.Section.PAPER_ONE_WRITTEN, written));
		Path dataRoot = Files.createDirectory(tempDirectory.resolve("data"));
		Path destination = Files.createDirectory(tempDirectory.resolve("generated"));
		AtomicInteger printCalls = new AtomicInteger();
		AtomicReference<ExamBuilderDialog> holder = new AtomicReference<>();
		robot.interact(() -> {
			ExamBuilderDialog dialog = new ExamBuilderDialog(stage, draft, (_, _) -> Optional.empty());
			dialog.configureOutputAuthority(() -> {
			});
			dialog.configureGeneration((settings, _, output) -> {
				createPreviewPdf(output.resolve(settings.outputFilename("Paper-1")), "Valid Paper 1 questions.");

				// Simulate output that exists but cannot
				// be opened as a valid PDF.
				Files.writeString(output.resolve(settings.outputFilename("Marking-Guide")), "Invalid PDF data.");
			}, dataRoot);
			dialog.setPrintAction(_ -> {
				printCalls.incrementAndGet();
				return true;
			});
			holder.set(dialog);
		});
		ExamBuilderDialog dialog = holder.get();
		String paperFilename = "Chemistry-2026-Mock-Paper-1.pdf";
		String guideFilename = "Chemistry-2026-Mock-Marking-Guide.pdf";
		try {
			robot.interact(dialog::show);
			TextField year = robot.lookup("#exam-builder-year").queryAs(TextField.class);
			robot.interact(() -> {
				year.setText("2026");
				dialog.startGeneration(destination);
			});
			awaitGeneratedPreview(robot, paperFilename);
			ComboBox<Path> files = robot.lookup("#exam-builder-preview-file").queryComboBox();
			PdfWorkspacePane viewer = robot.lookup("#exam-builder-pdf-preview").queryAs(PdfWorkspacePane.class);
			Label status = robot.lookup("#exam-builder-preview-status").queryAs(Label.class);
			Label printStatus = robot.lookup("#exam-builder-print-status").queryAs(Label.class);
			ImageView pageImage = robot.lookup("#pdf-page-view").queryAs(ImageView.class);
			Button print = robot.lookup("#exam-builder-print-pdf").queryButton();
			assertEquals(List.of(paperFilename, guideFilename),
					files.getItems().stream().map(path -> path.getFileName().toString()).toList());
			assertTrue(viewer.extractDisplayedPageText().contains("Valid Paper 1 questions."));
			assertFalse(print.isDisabled());
			Path invalid = files.getItems().stream().filter(path -> path.getFileName().toString().equals(guideFilename))
					.findFirst().orElseThrow();
			robot.interact(() -> {
				files.setValue(invalid);

				// A document switch immediately invalidates
				// the previously loaded printable document.
				assertTrue(print.isDisabled());
				print.fire();
			});
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
					() -> status.getText().startsWith("Cannot preview " + guideFilename + ":"));
			assertFalse(viewer.isVisible());
			assertNull(pageImage.getImage());
			assertTrue(print.isDisabled());
			robot.interact(print::fire);
			assertEquals(0, printCalls.get());

			// Return to a valid generated document.
			selectGeneratedPreview(robot, files, paperFilename);
			assertTrue(viewer.isVisible());
			assertFalse(print.isDisabled());
			assertTrue(viewer.extractDisplayedPageText().contains("Valid Paper 1 questions."));
			robot.interact(print::fire);
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
					() -> printStatus.getText().equals("Print request submitted: " + paperFilename)
							&& !print.isDisabled());
			assertEquals(1, printCalls.get());

			// Metadata changes must invalidate print eligibility
			// even when the earlier generated file still exists.
			Path previouslyGenerated = files.getValue();
			robot.interact(() -> year.setText("2028"));
			assertTrue(files.getItems().isEmpty());
			assertFalse(viewer.isVisible());
			assertNull(pageImage.getImage());
			assertTrue(print.isDisabled());
			robot.interact(print::fire);
			assertEquals(1, printCalls.get());
			assertTrue(Files.isRegularFile(previouslyGenerated));
			assertFalse(draft.isFinalised());
			assertEquals(1, draft.getTotalSelectedCount());
		} finally {
			robot.interact(dialog::close);
		}
	}

	@Test
	void finalisedExaminationDisablesEditingControls(FxRobot robot) throws Exception {
		SqliteDatabase database = new SqliteDatabase(tempDirectory.resolve("finalised-ui.db"));
		database.initialiseSchema();
		SqliteCurriculumWriter curriculum = new SqliteCurriculumWriter(database);
		Subject chemistry = curriculum.insertSubject("Chemistry");
		SyllabusVersion syllabus = curriculum.insertSyllabusVersion(chemistry, "2025", true);
		Unit unit = curriculum.insertUnit(syllabus, "3", "Unit 3", 1);
		Topic topic = curriculum.insertTopic(unit, "3.1", "Equilibrium", 1);
		Subtopic subtopic = curriculum.insertSubtopic(topic, "3.1.1", "Equilibrium", 1);
		SqliteExamWriter examWriter = new SqliteExamWriter(database);
		ExamBooklet booklet = new SqliteExamImporter(database, examWriter).importExam(chemistry, "QCAA", 2025,
				"External Assessment", "Paper 1", "questions.pdf");
		SqliteQuestionRepository questions = new SqliteQuestionRepository(database);
		Question saved = questions.save(booklet, "21", "", 4,
				List.of(new QuestionRegion(booklet, 1, 0.1, 0.1, 0.8, 0.2)), subtopic, false, null, null,
				QuestionResponseType.WRITTEN_RESPONSE);
		SqliteAnswerWriter answers = new SqliteAnswerWriter(database, examWriter);
		AnswerFile answerFile = answers.findOrCreateAnswerFile(booklet, "Marking guide", "answers.pdf");
		answers.insertAnswer(saved, null, List.of(new AnswerRegion(answerFile, 1, 0.1, 0.1, 0.8, 0.2)));
		Question question = questions.findById(saved.getId()).orElseThrow();
		ExamBuilderDraft draft = new ExamBuilderDraft(chemistry);
		var section = ExamBuilderDraft.Section.PAPER_ONE_WRITTEN;
		assertTrue(draft.addWholeQuestion(section, question, List.of(question)));
		PrintableExamSettings settings = new PrintableExamSettings("Chemistry", 2026, 5, 60, 5, 75);
		new SqliteMockExamStore(database).finalise(draft, settings, true);
		AtomicReference<ExamBuilderDialog> holder = new AtomicReference<>();
		robot.interact(() -> {
			ExamBuilderDialog dialog = new ExamBuilderDialog(stage, draft, (_, _) -> Optional.empty());

			// The metadata fields and generation controls must
			// actually be attached to the dialog under test.
			dialog.configureOutputAuthority(() -> {
			});
			dialog.configureGeneration((_, _, _) -> {
				throw new AssertionError("PDF generation is not expected in this test.");
			}, tempDirectory);
			holder.set(dialog);
		});
		ExamBuilderDialog dialog = holder.get();
		try {
			robot.interact(dialog::show);
			ComboBox<ExamBuilderDraft.Section> sectionBox = robot.lookup("#exam-builder-section").queryComboBox();
			ListView<PrintableQuestionNumbering.NumberedQuestion> questionList = robot.lookup("#exam-builder-questions")
					.queryListView();
			robot.interact(() -> {
				sectionBox.setValue(section);
				questionList.getSelectionModel().selectFirst();
			});
			assertEquals(1, questionList.getItems().size());
			assertTrue(dialog.getHeaderText().contains("FINALISED"));
			for (String id : List.of("#exam-builder-add", "#exam-builder-up", "#exam-builder-down",
					"#exam-builder-remove", "#exam-builder-transfer")) {
				assertTrue(robot.lookup(id).queryButton().isDisabled(), id);
			}
			for (String id : List.of("#exam-builder-year", "#exam-builder-paper-one-perusal",
					"#exam-builder-paper-one-working", "#exam-builder-paper-two-perusal",
					"#exam-builder-paper-two-working")) {
				TextField field = robot.lookup(id).queryAs(TextField.class);
				assertFalse(field.isEditable(), id);
			}
			assertFalse(sectionBox.isDisabled());
			assertFalse(robot.lookup("#exam-builder-generate").queryButton().isDisabled());
			assertEquals(List.of(question.getId()), draft.getQuestions(section).stream().map(Question::getId).toList());
		} finally {
			robot.interact(dialog::close);
		}
	}

	@Test
	void generatedCandidateRejectsReservationCreatedWhileSelectorWasOpen(FxRobot robot) throws Exception {
		ManagedExamFixture fixture = createManagedExamFixture();
		ExamBuilderDraft draft = new ExamBuilderDraft(fixture.subject());
		UUID examinationId = draft.getExaminationId();
		ExamSelectionOutcome.Generated generated = generatedMcqCandidate(List.of(fixture.first(), fixture.second()));
		ExamBuilderDialog dialog = createManagedExamDialog(robot, fixture, draft, true,
				(_, _, _, _) -> Optional.empty());
		robot.interact(() -> dialog.configureCompleteQuestionSelector((_, _, year, locked) -> {
			assertTrue(locked.isEmpty());

			// Simulate another examination reserving
			// a Question after the chooser opened.
			ExamBuilderDraft competing = new ExamBuilderDraft(fixture.subject());
			assertTrue(competing.add(ExamBuilderDraft.Section.MULTIPLE_CHOICE, fixture.second()));
			PrintableExamSettings settings = new PrintableExamSettings(fixture.subject().getName(), year, 5, 60, 5, 60);
			try {
				fixture.store().finalise(competing, settings, false);
			} catch (SQLException failure) {
				throw new IllegalStateException(failure);
			}
			return Optional.of(generated);
		}));
		try {
			robot.interact(dialog::show);
			Button add = robot.lookup("#exam-builder-add").queryButton();
			Label status = robot.lookup("#exam-builder-status").queryAs(Label.class);
			robot.interact(add::fire);
			assertTrue(status.getText().contains("already reserved"));

			// No partial candidate replacement is permitted.
			assertTrue(draft.isEmpty());
			assertEquals(examinationId, draft.getExaminationId());
			assertEquals(Set.of(fixture.second().getId()), fixture.store().lockedQuestionIds(fixture.subject(), 2026));
		} finally {
			robot.interact(() -> {
				dialog.setOnCloseRequest(null);
				dialog.close();
			});
		}
	}

	@Test
	void generatedPdfPreviewSwitchesDocumentsAndPages(FxRobot robot) throws Exception {
		ExamBuilderDraft draft = new ExamBuilderDraft(subject);
		Question mcq = createQuestion(1, "7", 1, QuestionResponseType.MULTIPLE_CHOICE);
		Question paperOne = createQuestion(2, "21", 4, QuestionResponseType.WRITTEN_RESPONSE);
		Question paperTwo = createQuestion(3, "22", 3, QuestionResponseType.WRITTEN_RESPONSE);
		assertTrue(draft.add(ExamBuilderDraft.Section.MULTIPLE_CHOICE, mcq));
		assertTrue(draft.add(ExamBuilderDraft.Section.PAPER_ONE_WRITTEN, paperOne));
		assertTrue(draft.add(ExamBuilderDraft.Section.PAPER_TWO_WRITTEN, paperTwo));
		Path dataRoot = Files.createDirectory(tempDirectory.resolve("data"));
		Path destination = Files.createDirectory(tempDirectory.resolve("generated"));
		AtomicInteger generationCalls = new AtomicInteger();
		AtomicReference<ExamBuilderDialog> holder = new AtomicReference<>();
		robot.interact(() -> {
			ExamBuilderDialog dialog = new ExamBuilderDialog(stage, draft, (_, _) -> Optional.empty());
			dialog.configureOutputAuthority(() -> {
			});
			dialog.configureGeneration((settings, plan, output) -> {
				generationCalls.incrementAndGet();
				createGeneratedPreviewDocuments(settings, plan, output);
			}, dataRoot);
			holder.set(dialog);
		});
		ExamBuilderDialog dialog = holder.get();
		String mcqFilename = "Chemistry-2026-Mock-MCQ.pdf";
		String paperOneFilename = "Chemistry-2026-Mock-Paper-1.pdf";
		String paperTwoFilename = "Chemistry-2026-Mock-Paper-2.pdf";
		String guideFilename = "Chemistry-2026-Mock-Marking-Guide.pdf";
		try {
			robot.interact(dialog::show);
			TextField year = robot.lookup("#exam-builder-year").queryAs(TextField.class);
			robot.interact(() -> {
				year.setText("2026");
				dialog.startGeneration(destination);
			});
			awaitGeneratedPreview(robot, paperOneFilename);
			ComboBox<Path> files = robot.lookup("#exam-builder-preview-file").queryComboBox();
			PdfWorkspacePane viewer = robot.lookup("#exam-builder-pdf-preview").queryAs(PdfWorkspacePane.class);
			Label previewStatus = robot.lookup("#exam-builder-preview-status").queryAs(Label.class);
			Label generationStatus = robot.lookup("#exam-builder-status").queryAs(Label.class);
			ImageView pageImage = robot.lookup("#pdf-page-view").queryAs(ImageView.class);
			Path firstOutput = awaitGeneratedDirectory(generationStatus);
			assertEquals(destination.toRealPath(), firstOutput.getParent());
			assertEquals(List.of(mcqFilename, paperOneFilename, paperTwoFilename, guideFilename),
					files.getItems().stream().map(path -> path.getFileName().toString()).toList());
			assertTrue(files.getItems().stream().allMatch(path -> path.getParent().equals(firstOutput)));
			assertEquals(paperOneFilename, files.getValue().getFileName().toString());
			assertEquals(PdfWorkspacePane.DocumentMode.VIEWER, viewer.getDisplayedDocument());
			assertEquals(1, viewer.getCurrentPageNumber());
			assertTrue(viewer.extractDisplayedPageText().contains("Paper 1 page one."));
			Button next = robot.lookup("#next-pdf-page").queryButton();
			Button previous = robot.lookup("#previous-pdf-page").queryButton();
			assertTrue(previous.isDisabled());
			assertFalse(next.isDisabled());
			robot.interact(next::fire);
			assertEquals(2, viewer.getCurrentPageNumber());
			assertTrue(viewer.extractDisplayedPageText().contains("Paper 1 page two."));
			assertTrue(next.isDisabled());
			robot.interact(previous::fire);
			assertEquals(1, viewer.getCurrentPageNumber());
			TextField pageNumber = robot.lookup("#pdf-page-number").queryAs(TextField.class);
			robot.interact(() -> {
				pageNumber.setText("2");
				pageNumber.fireEvent(new ActionEvent());
			});
			assertEquals(2, viewer.getCurrentPageNumber());
			assertTrue(viewer.extractDisplayedPageText().contains("Paper 1 page two."));
			selectGeneratedPreview(robot, files, guideFilename);
			assertEquals(1, viewer.getCurrentPageNumber());
			assertTrue(viewer.extractDisplayedPageText().contains("Combined examination answers."));
			selectGeneratedPreview(robot, files, mcqFilename);
			assertTrue(viewer.extractDisplayedPageText().contains("Multiple choice questions."));
			selectGeneratedPreview(robot, files, paperTwoFilename);
			assertTrue(viewer.extractDisplayedPageText().contains("Paper 2 questions."));
			assertEquals(1, generationCalls.get());
			assertEquals(3, draft.getTotalSelectedCount());
			assertFalse(draft.isFinalised());
			byte[] originalPaper = Files.readAllBytes(firstOutput.resolve(paperOneFilename));
			byte[] originalGuide = Files.readAllBytes(firstOutput.resolve(guideFilename));

			// Metadata changes invalidate the current preview
			// without deleting the previously generated PDFs.
			robot.interact(() -> year.setText("2028"));
			assertTrue(files.getItems().isEmpty());
			assertTrue(files.isDisabled());
			assertFalse(viewer.isVisible());
			assertNull(pageImage.getImage());
			assertTrue(previewStatus.getText().contains("Generate the examination"));
			assertTrue(Files.isRegularFile(firstOutput.resolve(paperOneFilename)));
			assertTrue(Files.isRegularFile(firstOutput.resolve(guideFilename)));

			// Reuse the same parent directory. Generation must
			// succeed and publish a different examination directory.
			robot.interact(() -> dialog.startGeneration(destination));
			String updatedPaperOneFilename = "Chemistry-2028-Mock-Paper-1.pdf";
			awaitGeneratedPreview(robot, updatedPaperOneFilename);
			Path secondOutput = awaitGeneratedDirectory(generationStatus);
			assertEquals(2, generationCalls.get());
			assertNotEquals(firstOutput, secondOutput);
			assertEquals(destination.toRealPath(), secondOutput.getParent());
			assertTrue(secondOutput.getFileName().toString().startsWith("Chemistry - Mock 2028 - "));
			assertEquals(
					List.of("Chemistry-2028-Mock-MCQ.pdf", "Chemistry-2028-Mock-Paper-1.pdf",
							"Chemistry-2028-Mock-Paper-2.pdf", "Chemistry-2028-Mock-Marking-Guide.pdf"),
					files.getItems().stream().map(path -> path.getFileName().toString()).toList());
			assertEquals(secondOutput, files.getValue().getParent());
			assertTrue(files.getItems().stream().allMatch(path -> path.getParent().equals(secondOutput)));
			assertArrayEquals(originalPaper, Files.readAllBytes(firstOutput.resolve(paperOneFilename)));
			assertArrayEquals(originalGuide, Files.readAllBytes(firstOutput.resolve(guideFilename)));

			// Changing selected Questions must also clear the preview.
			ComboBox<ExamBuilderDraft.Section> sections = robot.lookup("#exam-builder-section").queryComboBox();
			ListView<PrintableQuestionNumbering.NumberedQuestion> questions = robot.lookup("#exam-builder-questions")
					.queryListView();
			Button remove = robot.lookup("#exam-builder-remove").queryButton();
			robot.interact(() -> {
				sections.setValue(ExamBuilderDraft.Section.PAPER_ONE_WRITTEN);
				questions.getSelectionModel().selectFirst();
			});
			robot.interact(remove::fire);
			assertTrue(draft.getQuestions(ExamBuilderDraft.Section.PAPER_ONE_WRITTEN).isEmpty());
			assertTrue(files.getItems().isEmpty());
			assertFalse(viewer.isVisible());
			assertNull(pageImage.getImage());
			assertTrue(Files.isRegularFile(secondOutput.resolve(updatedPaperOneFilename)));
		} finally {
			robot.interact(dialog::close);
		}
	}

	@Test
	void generatesAndAcceptsCandidateUsingAuthoritativeRepositories(FxRobot robot) throws Exception {
		ManagedExamFixture fixture = createManagedExamFixture();
		SqliteQuestionRepository questions = new SqliteQuestionRepository(fixture.database());
		SqliteCurriculumRepository curriculum = new SqliteCurriculumRepository(fixture.database());
		SqliteQuestionOutputApplicabilityRepository exclusions = new SqliteQuestionOutputApplicabilityRepository(
				fixture.database());
		SqliteExamWriter examWriter = new SqliteExamWriter(fixture.database());
		SqliteAnswerWriter answerWriter = new SqliteAnswerWriter(fixture.database(), examWriter);
		ExamBooklet booklet = fixture.first().getBooklet();
		var classification = fixture.first().getClassification();
		Question third = questions.save(booklet, "3", "", 1,
				List.of(new QuestionRegion(booklet, 1, 0.1, 0.7, 0.8, 0.2)), classification, false, null, null,
				QuestionResponseType.MULTIPLE_CHOICE);
		answerWriter.insertAnswer(third, "C", List.of());
		Question available = questions.findById(third.getId()).orElseThrow();
		var section = ExamBuilderDraft.Section.MULTIPLE_CHOICE;

		// Reserve the first Question through the existing
		// authoritative examination finalisation workflow.
		ExamBuilderDraft competing = new ExamBuilderDraft(fixture.subject());
		assertTrue(competing.add(section, fixture.first()));
		fixture.store().finalise(competing, new PrintableExamSettings(fixture.subject().getName(), 2026, 5, 60, 5, 60),
				false);

		// Explicit revision-output exclusion makes the second
		// Question ineligible for random curriculum selection.
		exclusions.setExcluded(fixture.second(), fixture.second().getClassification(), true);
		ExamBuilderDraft draft = new ExamBuilderDraft(fixture.subject());
		UUID examinationId = draft.getExaminationId();
		QuestionRetrievalService retrieval = new QuestionRetrievalService(questions,
				new CurriculumSearchNodeExpansionService(curriculum));
		QuestionPreviewService preview = new QuestionPreviewService(new PdfStore(tempDirectory),
				new QuestionExtractor());
		PerformanceRecorder recorder = new PerformanceRecorder(false, tempDirectory.resolve("performance.csv"));
		AtomicReference<ExamQuestionSelectionDialog> selectorHolder = new AtomicReference<>();
		ExamBuilderDialog dialog = createManagedExamDialog(robot, fixture, draft, true,
				(_, _, _, _) -> Optional.empty());
		robot.interact(() -> dialog.configureCompleteQuestionSelector((owner, destination, year, locked) -> {
			assertEquals(2026, year);
			assertEquals(Set.of(fixture.first().getId()), locked);
			ExamQuestionSelectionDialog selector = new ExamQuestionSelectionDialog(owner, draft, destination,
					curriculum, retrieval, questions::findAll, preview, exclusions, recorder, year, locked);
			selectorHolder.set(selector);
			return selector.showSelection();
		}));
		try {
			robot.interact(dialog::show);
			Button add = robot.lookup("#exam-builder-add").queryButton();
			Label builderStatus = robot.lookup("#exam-builder-status").queryAs(Label.class);

			// Open the actual modal Question selector.
			Platform.runLater(add::fire);
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
					() -> robot.lookup("#exam-question-selection-modes").tryQuery().isPresent());
			TabPane modes = robot.lookup("#exam-question-selection-modes").queryAs(TabPane.class);
			robot.interact(() -> modes.getSelectionModel().select(1));
			Label generationStatus = robot.lookup("#random-exam-status").queryAs(Label.class);
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
					() -> generationStatus.getText().equals("Current curriculum loaded."));
			ComboBox<?> composition = robot.lookup("#random-exam-composition").queryAs(ComboBox.class);
			ComboBox<?> strategy = robot.lookup("#random-exam-strategy").queryAs(ComboBox.class);
			TextField total = robot.lookup("#random-exam-total-marks").queryAs(TextField.class);
			TextField tolerance = robot.lookup("#random-exam-total-tolerance").queryAs(TextField.class);
			TextField seed = robot.lookup("#random-exam-seed").queryAs(TextField.class);
			TextArea results = robot.lookup("#random-exam-results").queryAs(TextArea.class);
			Button generate = robot.lookup("#random-exam-generate").queryButton();
			robot.interact(() -> {
				composition.getSelectionModel().select(0);
				strategy.getSelectionModel().select(2);
				total.setText("1");
				tolerance.setText("0");
				seed.setText("12345");
				assertFalse(generate.isDisabled());
				generate.fire();
			});
			WaitForAsyncUtils.waitFor(15, TimeUnit.SECONDS,
					() -> generationStatus.getText().equals("Compliant candidate generated."));
			robot.interact(() -> {
				String report = results.getText();

				// Exactly one of the three stored Questions
				// satisfies both eligibility restrictions.
				assertTrue(report.contains("Question ID " + available.getId() + ","));
				assertFalse(report.contains("Question ID " + fixture.first().getId() + ","));
				assertFalse(report.contains("Question ID " + fixture.second().getId() + ","));
				assertTrue(draft.isEmpty());
			});
			ExamQuestionSelectionDialog selector = selectorHolder.get();
			ButtonType useType = selector.getDialogPane().getButtonTypes().stream()
					.filter(type -> type.getButtonData() == ButtonBar.ButtonData.OTHER).findFirst().orElseThrow();
			Button useCandidate = (Button) selector.getDialogPane().lookupButton(useType);
			assertFalse(useCandidate.isDisabled());
			robot.interact(useCandidate::fire);
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
					() -> builderStatus.getText().startsWith("Random candidate accepted"));
			assertEquals(List.of(available.getId()),
					draft.getQuestions(section).stream().map(Question::getId).toList());
			assertEquals(1, draft.getTotalMarks(section));
			assertEquals(examinationId, draft.getExaminationId());
			assertFalse(draft.isFinalised());
			CheckBox includePaperTwo = robot.lookup("#exam-builder-include-paper-two").queryAs(CheckBox.class);
			assertFalse(includePaperTwo.isSelected());

			// Accepting the candidate has not reserved its Question.
			assertEquals(Set.of(fixture.first().getId()), fixture.store().lockedQuestionIds(fixture.subject(), 2026));
			Button save = robot.lookup("#exam-builder-save-managed").queryButton();
			robot.interact(save::fire);
			var saved = fixture.store().find(examinationId, fixture.subject()).orElseThrow();
			assertFalse(saved.includePaperTwo());
			assertFalse(saved.draft().isFinalised());
			assertEquals(List.of(available.getId()),
					saved.draft().getQuestions(section).stream().map(Question::getId).toList());

			// Saving must preserve the existing reservation and
			// must not create a reservation for the accepted candidate.
			assertEquals(Set.of(fixture.first().getId()), fixture.store().lockedQuestionIds(fixture.subject(), 2026));

			// Random generation and acceptance must not alter
			// the authoritative revision-output exclusion.
			assertEquals(Set.of(classification.getId()), exclusions.findExcludedCurrentNodeIds(fixture.second()));
			fixture.database().verifyIntegrity();
		} finally {
			robot.interact(() -> {
				ExamQuestionSelectionDialog selector = selectorHolder.get();
				if (selector != null && selector.isShowing()) {
					Button cancel = (Button) selector.getDialogPane().lookupButton(ButtonType.CANCEL);
					cancel.fire();
				}
				dialog.setOnCloseRequest(null);
				dialog.close();
			});
		}
	}

	@Test
	void generationUsesCurrentSettingsAndPlan(FxRobot robot) throws Exception {
		ExamBuilderDraft draft = new ExamBuilderDraft(subject);
		Question mcq = createQuestion(1, "7", 1, QuestionResponseType.MULTIPLE_CHOICE);
		assertTrue(draft.add(ExamBuilderDraft.Section.MULTIPLE_CHOICE, mcq));
		Path dataRoot = Files.createDirectory(tempDirectory.resolve("data"));
		Path destination = Files.createDirectory(tempDirectory.resolve("generated"));

		// Existing files in the selected parent directory
		// must neither prevent generation nor be overwritten.
		Path existingPdf = destination.resolve("MCQ.pdf");
		Files.writeString(existingPdf, "Existing examination output");
		AtomicReference<PrintableExamSettings> settingsUsed = new AtomicReference<>();
		AtomicReference<PrintableAssessmentPlan> planUsed = new AtomicReference<>();
		AtomicBoolean generatedOnFxThread = new AtomicBoolean(true);
		AtomicInteger generationCalls = new AtomicInteger();
		AtomicReference<ExamBuilderDialog> holder = new AtomicReference<>();
		robot.interact(() -> {
			ExamBuilderDialog dialog = new ExamBuilderDialog(stage, draft, (_, _) -> Optional.empty());
			dialog.configureOutputAuthority(() -> {
			});
			dialog.configureGeneration((settings, plan, output) -> {
				generatedOnFxThread.set(Platform.isFxApplicationThread());
				settingsUsed.set(settings);
				planUsed.set(plan);
				int generation = generationCalls.incrementAndGet();
				Files.writeString(output.resolve("generated.marker"), "Generation " + generation);
			}, dataRoot);
			holder.set(dialog);
		});
		ExamBuilderDialog dialog = holder.get();
		try {
			robot.interact(dialog::show);
			TextField year = robot.lookup("#exam-builder-year").queryAs(TextField.class);
			TextField workingTime = robot.lookup("#exam-builder-paper-one-working").queryAs(TextField.class);
			Label status = robot.lookup("#exam-builder-status").queryAs(Label.class);
			Button generate = robot.lookup("#exam-builder-generate").queryButton();
			assertFalse(generate.isDisabled());
			robot.interact(() -> {
				year.setText("invalid");
				dialog.startGeneration(destination);
			});
			assertTrue(status.getText().contains("must be a whole number"));
			assertNull(settingsUsed.get());
			robot.interact(() -> {
				year.setText("2027");
				workingTime.setText("60");
				dialog.startGeneration(dataRoot);
			});
			assertTrue(status.getText().contains("outside the managed"));
			assertNull(settingsUsed.get());
			assertEquals(0, generationCalls.get());

			// Invalid requests must not create output subdirectories.
			try (var children = Files.list(destination)) {
				assertEquals(0, children.filter(Files::isDirectory).count());
			}
			robot.interact(() -> dialog.startGeneration(destination));
			Path firstOutput = awaitGeneratedDirectory(status);
			assertEquals(destination.toRealPath(), firstOutput.getParent());
			assertTrue(firstOutput.getFileName().toString()
					.matches("Chemistry - Mock 2027 - " + "\\d{4}-\\d{2}-\\d{2}_\\d{2}-\\d{2}-\\d{2}" + "( - \\d+)?"));
			assertEquals("Generation 1", Files.readString(firstOutput.resolve("generated.marker")));
			assertFalse(generatedOnFxThread.get());
			assertEquals("Chemistry", settingsUsed.get().subject());
			assertEquals(2027, settingsUsed.get().year());
			assertEquals(60, settingsUsed.get().paperOneWorkingMinutes());
			assertEquals(1, planUsed.get().getMultipleChoiceCount());
			assertEquals(mcq.getId(), planUsed.get().getMultipleChoice().getFirst().question().getId());
			assertFalse(generate.isDisabled());

			// Repeat without changing the Subject, cohort, settings
			// or selections. A unique directory is still required.
			robot.interact(() -> dialog.startGeneration(destination));
			Path secondOutput = awaitGeneratedDirectory(status);
			assertEquals(2, generationCalls.get());
			assertNotEquals(firstOutput, secondOutput);
			assertEquals(destination.toRealPath(), secondOutput.getParent());
			assertEquals("Generation 2", Files.readString(secondOutput.resolve("generated.marker")));
			assertEquals("Generation 1", Files.readString(firstOutput.resolve("generated.marker")));
			assertEquals("Existing examination output", Files.readString(existingPdf));
			try (var children = Files.list(destination)) {
				assertEquals(2, children.filter(Files::isDirectory).count());
			}
			assertFalse(generate.isDisabled());
		} finally {
			robot.interact(dialog::close);
		}
	}

	@Test
	void managedChooserRevalidatesReservationsCreatedWhileOpen(FxRobot robot) throws Exception {
		ManagedExamFixture fixture = createManagedExamFixture();
		ExamBuilderDraft draft = new ExamBuilderDraft(fixture.subject());
		var section = ExamBuilderDraft.Section.MULTIPLE_CHOICE;
		List<Question> corpus = List.of(fixture.first(), fixture.second());
		ExamBuilderDialog dialog = createManagedExamDialog(robot, fixture, draft, true,
				(_, destination, year, locked) -> {
					assertTrue(locked.isEmpty());

					// Simulate a reservation committed by another
					// examination after the selection snapshot was taken.
					ExamBuilderDraft competing = new ExamBuilderDraft(fixture.subject());
					assertTrue(competing.addWholeQuestion(destination, fixture.first(), corpus));
					try {
						fixture.store().finalise(competing,
								new PrintableExamSettings(fixture.subject().getName(), year, 5, 90, 5, 90), true);
					} catch (SQLException failure) {
						throw new IllegalStateException(failure);
					}

					// Deliberately return one eligible Question and one
					// newly reserved Question. Neither should be added.
					return Optional.of(List.of(fixture.second(), fixture.first()));
				});
		try {
			robot.interact(dialog::show);
			Button add = robot.lookup("#exam-builder-add").queryButton();
			Label status = robot.lookup("#exam-builder-status").queryAs(Label.class);
			robot.interact(add::fire);
			assertTrue(status.getText().contains("already reserved"));
			assertTrue(draft.getQuestions(section).isEmpty());
			assertEquals(Set.of(fixture.first().getId()), fixture.store().lockedQuestionIds(fixture.subject(), 2026));
		} finally {
			robot.interact(dialog::close);
		}
	}

	@Test
	void managedExaminationLifecycleAndAnnualReset(FxRobot robot) throws Exception {
		ManagedExamFixture fixture = createManagedExamFixture();
		SqliteMockExamStore store = fixture.store();
		ExamBuilderDraft draft = new ExamBuilderDraft(fixture.subject());
		List<Question> _ = List.of(fixture.first(), fixture.second());
		var section = ExamBuilderDraft.Section.MULTIPLE_CHOICE;
		AtomicReference<Question> candidate = new AtomicReference<>(fixture.first());
		AtomicReference<Set<Long>> observedLocks = new AtomicReference<>(Set.of());
		AtomicInteger observedYear = new AtomicInteger();
		ExamBuilderDialog dialog = createManagedExamDialog(robot, fixture, draft, true, (_, _, year, locked) -> {
			observedYear.set(year);
			observedLocks.set(locked);
			return Optional.of(List.of(candidate.get()));
		});
		try {
			robot.interact(dialog::show);
			Button add = robot.lookup("#exam-builder-add").queryButton();
			Button save = robot.lookup("#exam-builder-save-managed").queryButton();
			Button open = robot.lookup("#exam-builder-open-managed").queryButton();
			Button newExam = robot.lookup("#exam-builder-new").queryButton();
			Button finalise = robot.lookup("#exam-builder-finalise").queryButton();
			Button reset = robot.lookup("#exam-builder-reset-year").queryButton();
			Button delete = robot.lookup("#exam-builder-delete-managed").queryButton();
			TextField year = robot.lookup("#exam-builder-year").queryAs(TextField.class);
			Label status = robot.lookup("#exam-builder-status").queryAs(Label.class);
			assertEquals("2026", year.getText());
			assertTrue(finalise.isDisabled());
			robot.interact(add::fire);
			assertEquals(2026, observedYear.get());
			assertTrue(observedLocks.get().isEmpty());
			assertEquals(List.of(fixture.first().getId()),
					draft.getQuestions(section).stream().map(Question::getId).toList());
			UUID firstExamId = draft.getExaminationId();
			robot.interact(save::fire);
			assertTrue(store.find(firstExamId, fixture.subject()).isPresent());
			assertTrue(store.lockedQuestionIds(fixture.subject(), 2026).isEmpty());
			assertFalse(finalise.isDisabled());

			// Cancelling finalisation must not create reservations.
			Platform.runLater(finalise::fire);
			answerManagedDialog(robot, "exam-builder-managed-confirmation", ButtonBar.ButtonData.CANCEL_CLOSE);
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
					() -> robot.lookup("#exam-builder-managed-confirmation").tryQuery().isEmpty());
			assertFalse(draft.isFinalised());
			assertTrue(store.lockedQuestionIds(fixture.subject(), 2026).isEmpty());

			// Explicit finalisation creates the annual reservation.
			Platform.runLater(finalise::fire);
			answerManagedDialog(robot, "exam-builder-managed-confirmation", ButtonBar.ButtonData.OK_DONE);
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> status.getText().startsWith("Examination finalised"));
			assertTrue(draft.isFinalised());
			assertTrue(add.isDisabled());
			assertTrue(save.isDisabled());
			assertTrue(finalise.isDisabled());
			assertFalse(year.isEditable());
			assertEquals(Set.of(fixture.first().getId()), store.lockedQuestionIds(fixture.subject(), 2026));

			// A new examination must have a different persistent identity.
			robot.interact(newExam::fire);
			UUID secondExamId = draft.getExaminationId();
			assertNotEquals(firstExamId, secondExamId);
			assertFalse(draft.isFinalised());
			assertTrue(draft.isEmpty());
			assertEquals("2026", year.getText());
			assertTrue(year.isEditable());

			// The deliberately bypassed chooser returns a locked
			// Question. The owning dialog must independently reject it.
			robot.interact(add::fire);
			assertEquals(Set.of(fixture.first().getId()), observedLocks.get());
			assertTrue(draft.isEmpty());
			assertTrue(status.getText().contains("already reserved"));

			// Selecting an unrelated eligible Question is allowed.
			candidate.set(fixture.second());
			robot.interact(add::fire);
			robot.interact(save::fire);
			assertTrue(store.find(secondExamId, fixture.subject()).isPresent());
			assertEquals(Set.of(fixture.first().getId()), store.lockedQuestionIds(fixture.subject(), 2026));

			// Open the first, finalised examination from managed storage.
			robot.interact(newExam::fire);
			Platform.runLater(open::fire);
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
					() -> robot.lookup("#exam-builder-managed-choice").tryQuery().isPresent());
			DialogPane chooser = robot.lookup("#exam-builder-managed-choice").queryAs(DialogPane.class);

			// Both examinations have the same year. The summary order
			// presents the finalised examination before the editable draft.
			answerManagedDialog(robot, chooser.getId(), ButtonBar.ButtonData.OK_DONE);
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
					() -> status.getText().startsWith("Finalised examination opened"));
			assertEquals(firstExamId, draft.getExaminationId());
			assertTrue(draft.isFinalised());
			assertTrue(add.isDisabled());

			// Cancelling an annual reset must retain the reservations.
			Platform.runLater(reset::fire);
			answerManagedDialog(robot, "exam-builder-managed-confirmation", ButtonBar.ButtonData.CANCEL_CLOSE);
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
					() -> robot.lookup("#exam-builder-managed-confirmation").tryQuery().isEmpty());
			assertEquals(Set.of(fixture.first().getId()), store.lockedQuestionIds(fixture.subject(), 2026));
			Platform.runLater(reset::fire);
			answerManagedDialog(robot, "exam-builder-managed-confirmation", ButtonBar.ButtonData.OK_DONE);
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
					() -> status.getText().startsWith("Annual reservations released"));
			assertTrue(store.lockedQuestionIds(fixture.subject(), 2026).isEmpty());

			// Reset releases usage, not the committed examination.
			assertTrue(draft.isFinalised());
			assertTrue(store.find(firstExamId, fixture.subject()).orElseThrow().draft().isFinalised());
			assertTrue(add.isDisabled());
			robot.interact(newExam::fire);
			candidate.set(fixture.first());
			robot.interact(add::fire);
			assertTrue(observedLocks.get().isEmpty());
			assertEquals(1, draft.getTotalSelectedCount());

			// Save the newly reusable Question as a third draft.
			robot.interact(save::fire);
			UUID thirdExamId = draft.getExaminationId();

			// The deletion chooser defaults to the current saved draft.
			Platform.runLater(delete::fire);
			answerManagedDialog(robot, "exam-builder-managed-choice", ButtonBar.ButtonData.OK_DONE);
			answerManagedDialog(robot, "exam-builder-managed-confirmation", ButtonBar.ButtonData.OK_DONE);
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> status.getText().startsWith("Saved draft deleted"));
			assertTrue(store.find(thirdExamId, fixture.subject()).isEmpty());
			assertTrue(draft.isEmpty());
			assertNotEquals(thirdExamId, draft.getExaminationId());
			assertTrue(store.find(firstExamId, fixture.subject()).isPresent());
			assertTrue(store.find(secondExamId, fixture.subject()).isPresent());
			assertTrue(store.lockedQuestionIds(fixture.subject(), 2026).isEmpty());
			fixture.database().verifyIntegrity();
		} finally {
			robot.interact(dialog::close);
		}
	}

	@Test
	void managedFinalisationRejectsConflictingOlderDraft(FxRobot robot) throws Exception {
		ManagedExamFixture fixture = createManagedExamFixture();
		SqliteMockExamStore store = fixture.store();
		var section = ExamBuilderDraft.Section.MULTIPLE_CHOICE;
		List<Question> corpus = List.of(fixture.first(), fixture.second());
		PrintableExamSettings settings = new PrintableExamSettings(fixture.subject().getName(), 2026, 5, 90, 5, 90);
		ExamBuilderDraft older = new ExamBuilderDraft(fixture.subject());
		assertTrue(older.addSelections(section, corpus, corpus));
		store.saveDraft(older, settings, true);
		ExamBuilderDraft committed = new ExamBuilderDraft(fixture.subject());
		assertTrue(committed.addWholeQuestion(section, fixture.first(), corpus));
		store.finalise(committed, settings, true);
		ExamBuilderDialog dialog = createManagedExamDialog(robot, fixture, older, true,
				(_, _, _, _) -> Optional.empty());
		try {
			robot.interact(dialog::show);
			Button finalise = robot.lookup("#exam-builder-finalise").queryButton();
			Button remove = robot.lookup("#exam-builder-remove").queryButton();
			Label status = robot.lookup("#exam-builder-status").queryAs(Label.class);
			TextField year = robot.lookup("#exam-builder-year").queryAs(TextField.class);
			ListView<PrintableQuestionNumbering.NumberedQuestion> questions = robot.lookup("#exam-builder-questions")
					.queryListView();

			// The confirmation and subsequent error dialog both
			// use modal workflows. Do not block the test thread.
			Platform.runLater(finalise::fire);
			answerManagedDialog(robot, "exam-builder-managed-confirmation", ButtonBar.ButtonData.OK_DONE);
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
					() -> robot.lookup("#exam-builder-finalisation-error").tryQuery().isPresent());
			TextArea details = robot.lookup("#exam-builder-finalisation-details").queryAs(TextArea.class);
			assertTrue(details.getText().contains("already reserved"));
			assertTrue(details.getText().contains("Paper 1 — Multiple choice — generated Q1"));
			assertTrue(details.getText().contains("Source: QCAA 2025 — External Assessment"));
			assertTrue(details.getText().contains("Booklet: Paper 1"));
			assertTrue(details.getText().contains("Original Question: Q1"));
			assertTrue(details.getText().contains(committed.getExaminationId().toString()));
			assertFalse(details.isEditable());
			assertTrue(details.isWrapText());
			answerManagedDialog(robot, "exam-builder-finalisation-error", ButtonBar.ButtonData.OK_DONE);
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
					() -> robot.lookup("#exam-builder-finalisation-error").tryQuery().isEmpty());
			assertTrue(status.getText().startsWith("Cannot finalise examination:"));
			assertFalse(older.isFinalised());
			assertEquals(2, older.getTotalSelectedCount());
			assertFalse(finalise.isDisabled());
			assertEquals(Set.of(fixture.first().getId()), store.lockedQuestionIds(fixture.subject(), 2026));

			// Changing metadata must clear the obsolete validation result.
			robot.interact(() -> year.setText("2027"));
			assertEquals("Examination changed. Finalise again to check reservations.", status.getText());

			// Return to the original cohort and verify that
			// the reservation still genuinely prevents finalisation.
			robot.interact(() -> year.setText("2026"));
			Platform.runLater(finalise::fire);
			answerManagedDialog(robot, "exam-builder-managed-confirmation", ButtonBar.ButtonData.OK_DONE);
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
					() -> robot.lookup("#exam-builder-finalisation-error").tryQuery().isPresent());
			answerManagedDialog(robot, "exam-builder-finalisation-error", ButtonBar.ButtonData.OK_DONE);
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
					() -> robot.lookup("#exam-builder-finalisation-error").tryQuery().isEmpty());
			assertTrue(status.getText().startsWith("Cannot finalise examination:"));

			// Remove the conflicting Question through the actual
			// editing control, not by modifying the underlying model.
			robot.interact(() -> questions.getSelectionModel().selectFirst());
			assertFalse(remove.isDisabled());
			robot.interact(remove::fire);
			assertEquals(List.of(fixture.second().getId()),
					older.getQuestions(section).stream().map(Question::getId).toList());
			assertEquals("Examination changed. Finalise again to check reservations.", status.getText());
			assertFalse(older.isFinalised());
			Platform.runLater(finalise::fire);
			answerManagedDialog(robot, "exam-builder-managed-confirmation", ButtonBar.ButtonData.OK_DONE);
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> status.getText().startsWith("Examination finalised"));
			assertTrue(older.isFinalised());
			assertEquals(Set.of(fixture.first().getId(), fixture.second().getId()),
					store.lockedQuestionIds(fixture.subject(), 2026));
			assertTrue(remove.isDisabled());
		} finally {
			robot.interact(() -> {
				dialog.setOnCloseRequest(null);
				dialog.close();
			});
		}
	}

	@Test
	void managedPaperTwoInclusionSurvivesSaveOpenAndFinalisation(FxRobot robot) throws Exception {
		ManagedExamFixture fixture = createManagedExamFixture();
		ExamBuilderDraft draft = new ExamBuilderDraft(fixture.subject());
		var section = ExamBuilderDraft.Section.MULTIPLE_CHOICE;
		var paperTwo = ExamBuilderDraft.Section.PAPER_TWO_WRITTEN;
		assertTrue(draft.add(section, fixture.first()));
		UUID examinationId = draft.getExaminationId();
		ExamBuilderDraftFile files = new ExamBuilderDraftFile(new SqlitePortableIdentityRepository(fixture.database()),
				new SqliteQuestionRepository(fixture.database()), fixture.store());
		PrintableExamSettings settings = new PrintableExamSettings(fixture.subject().getName(), 2026, 5, 90, 5, 90);

		// Simulate an external file saved before Paper 2 was excluded.
		Path staleFile = tempDirectory.resolve("before-exclusion.exam.json");
		files.save(staleFile, draft, settings, true);
		ExamBuilderDialog dialog = createManagedExamDialog(robot, fixture, draft, true,
				(_, _, _, _) -> Optional.empty());
		try {
			robot.interact(dialog::show);
			CheckBox includePaperTwo = robot.lookup("#exam-builder-include-paper-two").queryAs(CheckBox.class);
			ComboBox<ExamBuilderDraft.Section> sections = robot.lookup("#exam-builder-section").queryComboBox();
			Button save = robot.lookup("#exam-builder-save-managed").queryButton();
			Button open = robot.lookup("#exam-builder-open-managed").queryButton();
			Button newExam = robot.lookup("#exam-builder-new").queryButton();
			Button finalise = robot.lookup("#exam-builder-finalise").queryButton();
			Label status = robot.lookup("#exam-builder-status").queryAs(Label.class);
			assertTrue(includePaperTwo.isSelected());
			assertTrue(sections.getItems().contains(paperTwo));
			robot.interact(includePaperTwo::fire);
			assertFalse(includePaperTwo.isSelected());
			assertFalse(sections.getItems().contains(paperTwo));
			robot.interact(save::fire);
			var saved = fixture.store().find(examinationId, fixture.subject()).orElseThrow();
			assertFalse(saved.includePaperTwo());
			assertFalse(saved.draft().isFinalised());
			assertTrue(fixture.store().lockedQuestionIds(fixture.subject(), 2026).isEmpty());

			// A new examination defaults to Paper 2 included.
			robot.interact(newExam::fire);
			assertNotEquals(examinationId, draft.getExaminationId());
			assertTrue(includePaperTwo.isSelected());
			assertTrue(sections.getItems().contains(paperTwo));

			// Reopen the saved Paper 1-only draft.
			Platform.runLater(open::fire);
			answerManagedDialog(robot, "exam-builder-managed-choice", ButtonBar.ButtonData.OK_DONE);
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
					() -> status.getText().startsWith("Saved examination draft opened"));
			assertEquals(examinationId, draft.getExaminationId());
			assertFalse(includePaperTwo.isSelected());
			assertFalse(sections.getItems().contains(paperTwo));
			assertFalse(includePaperTwo.isDisabled());
			Platform.runLater(finalise::fire);
			answerManagedDialog(robot, "exam-builder-managed-confirmation", ButtonBar.ButtonData.OK_DONE);
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> status.getText().startsWith("Examination finalised"));
			assertTrue(draft.isFinalised());
			assertFalse(includePaperTwo.isSelected());
			assertTrue(includePaperTwo.isDisabled());
			assertFalse(sections.getItems().contains(paperTwo));
			var committed = fixture.store().find(examinationId, fixture.subject()).orElseThrow();
			assertFalse(committed.includePaperTwo());
			assertTrue(committed.draft().isFinalised());
			assertEquals(Set.of(fixture.first().getId()), fixture.store().lockedQuestionIds(fixture.subject(), 2026));

			// The managed finalised definition must override
			// the older external file's Paper 2 setting.
			var reopenedStaleFile = files.load(staleFile, fixture.subject());
			assertTrue(reopenedStaleFile.draft().isFinalised());
			assertFalse(reopenedStaleFile.includePaperTwo());
			assertEquals(examinationId, reopenedStaleFile.draft().getExaminationId());

			// Reopen the committed Paper 1-only examination.
			robot.interact(newExam::fire);
			assertTrue(includePaperTwo.isSelected());
			Platform.runLater(open::fire);
			answerManagedDialog(robot, "exam-builder-managed-choice", ButtonBar.ButtonData.OK_DONE);
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
					() -> status.getText().startsWith("Finalised examination opened"));
			assertEquals(examinationId, draft.getExaminationId());
			assertTrue(draft.isFinalised());
			assertFalse(includePaperTwo.isSelected());
			assertTrue(includePaperTwo.isDisabled());
			assertFalse(sections.getItems().contains(paperTwo));
			fixture.database().verifyIntegrity();
		} finally {
			robot.interact(() -> {

				// Do not open an unrelated discard confirmation
				// during cleanup after a failed assertion.
				dialog.setOnCloseRequest(null);
				dialog.close();
			});
		}
	}

	@Test
	void movesTransfersAndRemovesEntireMultipartQuestion(FxRobot robot) {
		ExamBuilderDraft draft = new ExamBuilderDraft(subject);
		Question standalone = createQuestion(30, "25", 4, QuestionResponseType.WRITTEN_RESPONSE);
		SourceQuestion source = new SourceQuestion(1, standalone.getBooklet(), "21");
		Question partA = createQuestion(10, "21a", 2, QuestionResponseType.WRITTEN_RESPONSE, source);
		Question partB = createQuestion(20, "21b", 3, QuestionResponseType.WRITTEN_RESPONSE, source);
		List<Question> corpus = List.of(partA, partB, standalone);
		var paperOne = ExamBuilderDraft.Section.PAPER_ONE_WRITTEN;
		var paperTwo = ExamBuilderDraft.Section.PAPER_TWO_WRITTEN;
		assertTrue(draft.addWholeQuestion(paperOne, partA, corpus));
		assertTrue(draft.addWholeQuestion(paperOne, standalone, corpus));
		AtomicReference<ExamBuilderDialog> holder = new AtomicReference<>();
		robot.interact(() -> holder.set(new ExamBuilderDialog(stage, draft, (_, _) -> Optional.empty())));
		ExamBuilderDialog dialog = holder.get();
		try {
			robot.interact(dialog::show);
			Button up = robot.lookup("#exam-builder-up").queryButton();
			Button down = robot.lookup("#exam-builder-down").queryButton();
			Button remove = robot.lookup("#exam-builder-remove").queryButton();
			Button transfer = robot.lookup("#exam-builder-transfer").queryButton();
			ComboBox<ExamBuilderDraft.Section> sectionBox = robot.lookup("#exam-builder-section").queryComboBox();
			ListView<PrintableQuestionNumbering.NumberedQuestion> questions = robot.lookup("#exam-builder-questions")
					.queryListView();
			robot.interact(() -> {
				sectionBox.setValue(paperOne);
				questions.getSelectionModel().select(1);
			});

			// The second constituent part is selected,
			// but the entire Question is at the top.
			assertTrue(up.isDisabled());
			assertFalse(down.isDisabled());
			robot.interact(down::fire);
			assertEquals(List.of(standalone, partA, partB), draft.getQuestions(paperOne));
			robot.interact(() -> questions.getSelectionModel().select(1));

			// The first constituent part is selected,
			// but the entire Question is at the bottom.
			assertTrue(down.isDisabled());
			assertFalse(up.isDisabled());
			robot.interact(up::fire);
			assertEquals(List.of(partA, partB, standalone), draft.getQuestions(paperOne));
			robot.interact(() -> questions.getSelectionModel().select(1));
			robot.interact(transfer::fire);
			assertEquals(paperTwo, sectionBox.getValue());
			assertEquals(List.of(standalone), draft.getQuestions(paperOne));
			assertEquals(List.of(partA, partB), draft.getQuestions(paperTwo));
			assertTrue(up.isDisabled());
			assertTrue(down.isDisabled());
			assertEquals(List.of("1(a)", "1(b)"),
					questions.getItems().stream().map(PrintableQuestionNumbering.NumberedQuestion::label).toList());
			robot.interact(remove::fire);
			assertTrue(draft.getQuestions(paperTwo).isEmpty());
			assertTrue(questions.getItems().isEmpty());
			assertTrue(remove.isDisabled());
			assertTrue(transfer.isDisabled());
			assertEquals(List.of(partA, partB), draft.eligibleWholeQuestion(paperOne, partA, corpus));
		} finally {
			robot.interact(dialog::close);
		}
	}

	@Test
	void nonAuthoritativeSubjectDisablesManagedWrites(FxRobot robot) throws Exception {
		ManagedExamFixture fixture = createManagedExamFixture();
		ExamBuilderDraft draft = new ExamBuilderDraft(fixture.subject());
		ExamBuilderDialog dialog = createManagedExamDialog(robot, fixture, draft, false,
				(_, _, _, _) -> Optional.empty());
		try {
			robot.interact(dialog::show);
			for (String id : List.of("#exam-builder-save-managed", "#exam-builder-delete-managed",
					"#exam-builder-finalise", "#exam-builder-reset-year")) {
				assertTrue(robot.lookup(id).queryButton().isDisabled(), id);
			}

			// Independent portable drafting and managed inspection
			// remain available for imported Subject snapshots.
			assertFalse(robot.lookup("#exam-builder-add").queryButton().isDisabled());
			assertFalse(robot.lookup("#exam-builder-new").queryButton().isDisabled());
			assertFalse(robot.lookup("#exam-builder-open-managed").queryButton().isDisabled());
			assertFalse(robot.lookup("#exam-builder-save-draft").queryButton().isDisabled());
		} finally {
			robot.interact(dialog::close);
		}
	}

	@Test
	void optionalPaperTwoProtectsSelectionsAndControlsGeneration(FxRobot robot) throws Exception {
		ExamBuilderDraft draft = new ExamBuilderDraft(subject);
		var paperOne = ExamBuilderDraft.Section.PAPER_ONE_WRITTEN;
		var paperTwo = ExamBuilderDraft.Section.PAPER_TWO_WRITTEN;
		Question first = createQuestion(1, "21", 4, QuestionResponseType.WRITTEN_RESPONSE);
		Question second = createQuestion(2, "22", 3, QuestionResponseType.WRITTEN_RESPONSE);
		assertTrue(draft.add(paperOne, first));
		assertTrue(draft.add(paperTwo, second));
		Path dataRoot = Files.createDirectory(tempDirectory.resolve("data"));
		Path destination = Files.createDirectory(tempDirectory.resolve("generated"));
		AtomicReference<PrintableExamSettings> settingsUsed = new AtomicReference<>();
		AtomicReference<PrintableAssessmentPlan> planUsed = new AtomicReference<>();
		AtomicReference<ExamBuilderDialog> holder = new AtomicReference<>();
		robot.interact(() -> {
			ExamBuilderDialog dialog = new ExamBuilderDialog(stage, draft, (_, _) -> Optional.empty());
			dialog.configureOutputAuthority(() -> {
			});
			dialog.configureGeneration((settings, plan, output) -> {
				settingsUsed.set(settings);
				planUsed.set(plan);
				Files.writeString(output.resolve("generated.marker"), "Generation completed.");
			}, dataRoot);
			holder.set(dialog);
		});
		ExamBuilderDialog dialog = holder.get();
		try {
			robot.interact(dialog::show);
			CheckBox includePaperTwo = robot.lookup("#exam-builder-include-paper-two").queryAs(CheckBox.class);
			ComboBox<ExamBuilderDraft.Section> sections = robot.lookup("#exam-builder-section").queryComboBox();
			ListView<PrintableQuestionNumbering.NumberedQuestion> questions = robot.lookup("#exam-builder-questions")
					.queryListView();
			Button transfer = robot.lookup("#exam-builder-transfer").queryButton();
			TextField perusal = robot.lookup("#exam-builder-paper-two-perusal").queryAs(TextField.class);
			TextField working = robot.lookup("#exam-builder-paper-two-working").queryAs(TextField.class);
			Label paperTwoLabel = robot.lookup("#exam-builder-paper-two-label").queryAs(Label.class);
			Label summary = robot.lookup("#exam-builder-summary").queryAs(Label.class);
			Label total = robot.lookup("#exam-builder-total").queryAs(Label.class);
			Label status = robot.lookup("#exam-builder-status").queryAs(Label.class);
			assertTrue(includePaperTwo.isSelected());
			assertTrue(sections.getItems().contains(paperTwo));
			assertTrue(perusal.isVisible());
			assertTrue(working.isVisible());

			// Excluding populated Paper 2 must be refused.
			robot.interact(includePaperTwo::fire);
			assertTrue(includePaperTwo.isSelected());
			assertTrue(status.getText().contains("Cannot exclude Paper 2"));
			assertEquals(List.of(first), draft.getQuestions(paperOne));
			assertEquals(List.of(second), draft.getQuestions(paperTwo));
			assertEquals(2, draft.getTopLevelSelectedCount());

			// Transfer the Question using the actual UI action.
			robot.interact(() -> {
				sections.setValue(paperTwo);
				questions.getSelectionModel().selectFirst();
			});
			assertFalse(transfer.isDisabled());
			robot.interact(transfer::fire);
			assertEquals(List.of(first, second), draft.getQuestions(paperOne));
			assertTrue(draft.getQuestions(paperTwo).isEmpty());

			// Invalid timing values for an excluded paper
			// must not prevent generation.
			robot.interact(() -> {
				sections.setValue(paperTwo);
				perusal.setText("-5");
				working.setText("invalid");
			});
			robot.interact(includePaperTwo::fire);
			assertFalse(includePaperTwo.isSelected());
			assertEquals(List.of(ExamBuilderDraft.Section.MULTIPLE_CHOICE, paperOne), List.copyOf(sections.getItems()));
			assertEquals(paperOne, sections.getValue());
			assertFalse(paperTwoLabel.isVisible());
			assertFalse(paperTwoLabel.isManaged());
			assertFalse(perusal.isVisible());
			assertFalse(perusal.isManaged());
			assertFalse(working.isVisible());
			assertFalse(working.isManaged());
			assertFalse(transfer.isVisible());
			assertFalse(transfer.isManaged());
			assertFalse(summary.getText().contains("Paper 2"));
			assertEquals("2 selected Questions — Total: 7 marks", total.getText());
			robot.interact(() -> dialog.startGeneration(destination));
			Path actualOutput = awaitGeneratedDirectory(status);
			assertEquals(destination.toRealPath(), actualOutput.getParent());
			assertTrue(Files.isRegularFile(actualOutput.resolve("generated.marker")));
			assertFalse(Files.exists(destination.resolve("generated.marker")));
			assertEquals(2, planUsed.get().getPaperOneQuestionCount());
			assertEquals(7, planUsed.get().getPaperOneTotalMarks());
			assertTrue(planUsed.get().getPaperTwo().isEmpty());
			assertEquals(5, settingsUsed.get().paperTwoPerusalMinutes());
			assertEquals(90, settingsUsed.get().paperTwoWorkingMinutes());

			// Re-enabling Paper 2 must not move Questions back.
			robot.interact(includePaperTwo::fire);
			assertTrue(includePaperTwo.isSelected());
			assertTrue(sections.getItems().contains(paperTwo));
			assertTrue(perusal.isVisible());
			assertTrue(working.isVisible());
			assertTrue(draft.getQuestions(paperTwo).isEmpty());
			assertEquals(List.of(first, second), draft.getQuestions(paperOne));
			assertEquals(2, draft.getTopLevelSelectedCount());
		} finally {
			robot.interact(dialog::close);
		}
	}

	@Test
	void paperOneOnlyPreviewExcludesOtherFilesAndCreatesNoReservations(FxRobot robot) throws Exception {
		ManagedExamFixture fixture = createManagedExamFixture();
		ExamBuilderDraft draft = new ExamBuilderDraft(fixture.subject());
		assertTrue(draft.add(ExamBuilderDraft.Section.MULTIPLE_CHOICE, fixture.first()));
		UUID examinationId = draft.getExaminationId();
		Path dataRoot = Files.createDirectory(tempDirectory.resolve("data"));
		Path destination = Files.createDirectory(tempDirectory.resolve("generated"));
		String mcqFilename = "Chemistry-2026-Mock-MCQ.pdf";
		String paperOneFilename = "Chemistry-2026-Mock-Paper-1.pdf";
		String paperTwoFilename = "Chemistry-2026-Mock-Paper-2.pdf";
		String guideFilename = "Chemistry-2026-Mock-Marking-Guide.pdf";

		// Existing Paper 2 and unrelated PDFs in the parent
		// directory must remain untouched and unlisted.
		Path oldPaperTwo = destination.resolve(paperTwoFilename);
		createPreviewPdf(oldPaperTwo, "Previous examination Paper 2.");
		byte[] originalPaperTwo = Files.readAllBytes(oldPaperTwo);
		createPreviewPdf(destination.resolve("Unrelated.pdf"), "Unrelated PDF.");
		SqliteQuestionRepository questions = new SqliteQuestionRepository(fixture.database());
		SqlitePortableIdentityRepository identities = new SqlitePortableIdentityRepository(fixture.database());
		AtomicReference<ExamBuilderDialog> holder = new AtomicReference<>();
		robot.interact(() -> {
			ExamBuilderDialog dialog = new ExamBuilderDialog(stage, draft, (_, _) -> Optional.empty(),
					questions::findAll);
			dialog.configureOutputAuthority(() -> {
			});
			dialog.configureGeneration(
					(settings, plan, output) -> createGeneratedPreviewDocuments(settings, plan, output), dataRoot);
			TextField year = (TextField) dialog.getDialogPane().getContent().lookup("#exam-builder-year");
			year.setText(Integer.toString(fixture.store().currentYear()));
			dialog.configureDraftFiles(new ExamBuilderDraftFile(identities, questions, fixture.store()));
			dialog.configureManagedExams(fixture.store(), true, (_, _, _, _) -> Optional.empty());
			holder.set(dialog);
		});
		ExamBuilderDialog dialog = holder.get();
		try {
			robot.interact(dialog::show);
			CheckBox includePaperTwo = robot.lookup("#exam-builder-include-paper-two").queryAs(CheckBox.class);
			Button save = robot.lookup("#exam-builder-save-managed").queryButton();
			Button newExam = robot.lookup("#exam-builder-new").queryButton();
			Label generationStatus = robot.lookup("#exam-builder-status").queryAs(Label.class);
			robot.interact(includePaperTwo::fire);
			assertFalse(includePaperTwo.isSelected());
			robot.interact(save::fire);
			var stored = fixture.store().find(examinationId, fixture.subject()).orElseThrow();
			assertFalse(stored.includePaperTwo());
			assertFalse(stored.draft().isFinalised());
			assertTrue(fixture.store().lockedQuestionIds(fixture.subject(), 2026).isEmpty());
			robot.interact(() -> dialog.startGeneration(destination));
			awaitGeneratedPreview(robot, paperOneFilename);
			Path actualOutput = awaitGeneratedDirectory(generationStatus);
			ComboBox<Path> files = robot.lookup("#exam-builder-preview-file").queryComboBox();
			PdfWorkspacePane viewer = robot.lookup("#exam-builder-pdf-preview").queryAs(PdfWorkspacePane.class);
			ImageView pageImage = robot.lookup("#pdf-page-view").queryAs(ImageView.class);
			assertEquals(destination.toRealPath(), actualOutput.getParent());
			assertEquals(List.of(mcqFilename, paperOneFilename, guideFilename),
					files.getItems().stream().map(path -> path.getFileName().toString()).toList());
			assertTrue(files.getItems().stream().allMatch(path -> path.getParent().equals(actualOutput)));
			assertFalse(Files.exists(actualOutput.resolve(paperTwoFilename)));
			assertFalse(Files.exists(actualOutput.resolve("Unrelated.pdf")));
			assertArrayEquals(originalPaperTwo, Files.readAllBytes(oldPaperTwo));
			selectGeneratedPreview(robot, files, guideFilename);
			assertTrue(viewer.extractDisplayedPageText().contains("Combined examination answers."));
			assertTrue(fixture.store().lockedQuestionIds(fixture.subject(), 2026).isEmpty());
			assertFalse(draft.isFinalised());

			// Starting another examination invalidates the preview
			// without deleting generated output or the saved draft.
			robot.interact(newExam::fire);
			assertNotEquals(examinationId, draft.getExaminationId());
			assertTrue(draft.isEmpty());
			assertTrue(files.getItems().isEmpty());
			assertFalse(viewer.isVisible());
			assertNull(pageImage.getImage());
			assertTrue(Files.isRegularFile(actualOutput.resolve(guideFilename)));
			assertTrue(fixture.store().find(examinationId, fixture.subject()).isPresent());
			assertTrue(fixture.store().lockedQuestionIds(fixture.subject(), 2026).isEmpty());
		} finally {
			robot.interact(() -> {
				dialog.setOnCloseRequest(null);
				dialog.close();
			});
		}
	}

	@Test
	void printingUsesCurrentPreviewAndDoesNotChangeExaminationLifecycle(FxRobot robot) throws Exception {
		ManagedExamFixture fixture = createManagedExamFixture();
		SqliteMockExamStore store = fixture.store();
		ExamBuilderDraft draft = new ExamBuilderDraft(fixture.subject());
		var section = ExamBuilderDraft.Section.MULTIPLE_CHOICE;
		assertTrue(draft.add(section, fixture.first()));
		UUID examinationId = draft.getExaminationId();
		Path dataRoot = Files.createDirectory(tempDirectory.resolve("data"));
		Path destination = Files.createDirectory(tempDirectory.resolve("generated"));
		SqliteQuestionRepository questions = new SqliteQuestionRepository(fixture.database());
		SqlitePortableIdentityRepository identities = new SqlitePortableIdentityRepository(fixture.database());
		AtomicInteger generationCalls = new AtomicInteger();
		AtomicInteger printCalls = new AtomicInteger();
		AtomicReference<Path> printedDocument = new AtomicReference<>();
		AtomicBoolean printedOnFxThread = new AtomicBoolean(true);
		CountDownLatch printEntered = new CountDownLatch(1);
		CountDownLatch allowCancellation = new CountDownLatch(1);
		AtomicReference<ExamBuilderDialog> holder = new AtomicReference<>();
		robot.interact(() -> {
			ExamBuilderDialog dialog = new ExamBuilderDialog(stage, draft, (_, _) -> Optional.empty(),
					questions::findAll);
			dialog.configureOutputAuthority(() -> {
			});
			dialog.configureGeneration((settings, plan, output) -> {
				generationCalls.incrementAndGet();
				createGeneratedPreviewDocuments(settings, plan, output);
			}, dataRoot);
			TextField year = (TextField) dialog.getDialogPane().getContent().lookup("#exam-builder-year");
			year.setText(Integer.toString(store.currentYear()));
			dialog.configureDraftFiles(new ExamBuilderDraftFile(identities, questions, store));
			dialog.configureManagedExams(store, true, (_, _, _, _) -> Optional.empty());
			dialog.setPrintAction(document -> {
				printedDocument.set(document);
				printedOnFxThread.set(Platform.isFxApplicationThread());
				int request = printCalls.incrementAndGet();
				if (request == 1) {

					// Hold the first print request open long enough
					// to verify the application's busy-state controls.
					printEntered.countDown();
					if (!allowCancellation.await(10, TimeUnit.SECONDS)) {
						throw new IllegalStateException("Timed out waiting to cancel printing.");
					}
					return false;
				}
				if (request == 3) {
					throw new PrinterException("Injected printer failure");
				}
				return true;
			});
			holder.set(dialog);
		});
		ExamBuilderDialog dialog = holder.get();
		String mcqFilename = "Chemistry-2026-Mock-MCQ.pdf";
		String paperOneFilename = "Chemistry-2026-Mock-Paper-1.pdf";
		String guideFilename = "Chemistry-2026-Mock-Marking-Guide.pdf";
		try {
			robot.interact(dialog::show);
			Button save = robot.lookup("#exam-builder-save-managed").queryButton();
			Button finalise = robot.lookup("#exam-builder-finalise").queryButton();
			Button newExam = robot.lookup("#exam-builder-new").queryButton();
			Button generate = robot.lookup("#exam-builder-generate").queryButton();
			Button close = (Button) dialog.getDialogPane().lookupButton(ButtonType.CLOSE);
			Label generationStatus = robot.lookup("#exam-builder-status").queryAs(Label.class);
			robot.interact(save::fire);
			assertFalse(store.find(examinationId, fixture.subject()).orElseThrow().draft().isFinalised());
			assertTrue(store.lockedQuestionIds(fixture.subject(), 2026).isEmpty());
			robot.interact(() -> dialog.startGeneration(destination));
			awaitGeneratedPreview(robot, paperOneFilename);
			Path originalOutput = awaitGeneratedDirectory(generationStatus);
			ComboBox<Path> files = robot.lookup("#exam-builder-preview-file").queryComboBox();
			Button print = robot.lookup("#exam-builder-print-pdf").queryButton();
			Label printStatus = robot.lookup("#exam-builder-print-status").queryAs(Label.class);
			PdfWorkspacePane viewer = robot.lookup("#exam-builder-pdf-preview").queryAs(PdfWorkspacePane.class);
			assertFalse(print.isDisabled());
			selectGeneratedPreview(robot, files, guideFilename);
			Path guide = files.getValue();
			assertEquals(originalOutput.resolve(guideFilename), guide);
			byte[] originalGuide = Files.readAllBytes(guide);
			robot.interact(print::fire);
			assertTrue(printEntered.await(10, TimeUnit.SECONDS));
			assertEquals(1, printCalls.get());
			assertEquals(guide, printedDocument.get());
			assertFalse(printedOnFxThread.get());

			// Native printing must prevent competing examination
			// operations and document switching.
			assertTrue(print.isDisabled());
			assertTrue(files.isDisabled());
			assertTrue(generate.isDisabled());
			assertTrue(newExam.isDisabled());
			assertTrue(finalise.isDisabled());
			assertTrue(close.isDisabled());

			// The package-visible generation entry point must
			// also reject a competing request during printing.
			robot.interact(() -> dialog.startGeneration(destination));
			assertEquals(1, generationCalls.get());
			allowCancellation.countDown();
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
					() -> printStatus.getText().equals("Printing cancelled.") && !print.isDisabled());
			assertFalse(files.isDisabled());
			assertFalse(generate.isDisabled());
			assertFalse(finalise.isDisabled());
			assertFalse(close.isDisabled());
			assertEquals(guide, files.getValue());
			assertTrue(viewer.extractDisplayedPageText().contains("Combined examination answers."));
			assertArrayEquals(originalGuide, Files.readAllBytes(guide));
			assertFalse(draft.isFinalised());
			assertTrue(store.lockedQuestionIds(fixture.subject(), 2026).isEmpty());

			// Switch to the student PDF and move to its second page.
			selectGeneratedPreview(robot, files, paperOneFilename);
			Path paperOne = files.getValue();
			Button next = robot.lookup("#next-pdf-page").queryButton();
			robot.interact(next::fire);
			assertEquals(2, viewer.getCurrentPageNumber());
			robot.interact(print::fire);
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
					() -> printStatus.getText().equals("Print request submitted: " + paperOneFilename)
							&& !print.isDisabled());
			assertEquals(2, printCalls.get());

			// Printing targets the complete PDF, not a screenshot
			// or a temporary file containing the displayed page.
			assertEquals(paperOne, printedDocument.get());
			assertEquals(2, viewer.getCurrentPageNumber());
			assertTrue(viewer.extractDisplayedPageText().contains("Paper 1 page two."));
			assertFalse(draft.isFinalised());
			assertTrue(store.lockedQuestionIds(fixture.subject(), 2026).isEmpty());
			assertFalse(store.find(examinationId, fixture.subject()).orElseThrow().draft().isFinalised());

			// Simulate a printer failure. The viewer and
			// examination controls must remain reusable.
			robot.interact(print::fire);
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
					() -> printStatus.getText().contains("Injected printer failure") && !print.isDisabled());
			assertEquals(3, printCalls.get());
			assertEquals(paperOne, printedDocument.get());
			assertFalse(close.isDisabled());
			assertEquals(2, viewer.getCurrentPageNumber());
			assertFalse(draft.isFinalised());
			assertTrue(store.lockedQuestionIds(fixture.subject(), 2026).isEmpty());

			// Finalisation remains a separate explicit operation.
			Platform.runLater(finalise::fire);
			answerManagedDialog(robot, "exam-builder-managed-confirmation", ButtonBar.ButtonData.OK_DONE);
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
					() -> generationStatus.getText().startsWith("Examination finalised"));
			assertTrue(draft.isFinalised());
			Set<Long> expectedReservations = Set.of(fixture.first().getId());
			assertEquals(expectedReservations, store.lockedQuestionIds(fixture.subject(), 2026));

			// Reconstructing a finalised examination invalidates
			// the previous generated preview and print selection.
			assertTrue(print.isDisabled());
			assertTrue(files.getItems().isEmpty());
			robot.interact(() -> dialog.startGeneration(destination));
			awaitGeneratedPreview(robot, paperOneFilename);
			Path committedOutput = awaitGeneratedDirectory(generationStatus);
			assertNotEquals(originalOutput, committedOutput);
			assertFalse(print.isDisabled());
			selectGeneratedPreview(robot, files, mcqFilename);
			Path committedMcq = files.getValue();
			robot.interact(print::fire);
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
					() -> printStatus.getText().equals("Print request submitted: " + mcqFilename)
							&& !print.isDisabled());
			assertEquals(4, printCalls.get());
			assertEquals(committedMcq, printedDocument.get());
			assertEquals(committedOutput.resolve(mcqFilename), committedMcq);
			assertTrue(draft.isFinalised());
			assertEquals(expectedReservations, store.lockedQuestionIds(fixture.subject(), 2026));
			assertEquals(examinationId, draft.getExaminationId());

			// Another examination must not inherit print eligibility.
			robot.interact(newExam::fire);
			assertTrue(draft.isEmpty());
			assertFalse(draft.isFinalised());
			assertTrue(print.isDisabled());
			assertTrue(files.getItems().isEmpty());
			assertTrue(Files.isRegularFile(guide));
			assertTrue(Files.isRegularFile(committedMcq));
			assertEquals(expectedReservations, store.lockedQuestionIds(fixture.subject(), 2026));
			fixture.database().verifyIntegrity();
		} finally {
			allowCancellation.countDown();
			robot.interact(() -> {
				dialog.setOnCloseRequest(null);
				dialog.close();
			});
		}
	}

	@Test
	void staleDialogCannotGenerateOrPrintAfterAuthorityChanges(FxRobot robot) throws Exception {
		ExamBuilderDraft draft = new ExamBuilderDraft(subject);
		assertTrue(draft.add(ExamBuilderDraft.Section.MULTIPLE_CHOICE,
				createQuestion(1, "7", 1, QuestionResponseType.MULTIPLE_CHOICE)));
		AtomicBoolean permitted = new AtomicBoolean(true);
		AtomicInteger generations = new AtomicInteger();
		AtomicInteger prints = new AtomicInteger();
		Path dataRoot = Files.createDirectory(tempDirectory.resolve("stale-data"));
		Path destination = Files.createDirectory(tempDirectory.resolve("stale-output"));
		AtomicReference<ExamBuilderDialog> holder = new AtomicReference<>();
		robot.interact(() -> {
			ExamBuilderDialog dialog = new ExamBuilderDialog(stage, draft, (_, _) -> Optional.empty());
			dialog.configureOutputAuthority(() -> {
				if (!permitted.get()) {
					throw new IllegalStateException("Contributor context");
				}
			});
			dialog.configureGeneration((settings, plan, output) -> {
				generations.incrementAndGet();
				createGeneratedPreviewDocuments(settings, plan, output);
			}, dataRoot);
			dialog.setPrintAction(_ -> {
				prints.incrementAndGet();
				return true;
			});
			TextField year = (TextField) dialog.getDialogPane().getContent().lookup("#exam-builder-year");
			year.setText("2026");
			holder.set(dialog);
			dialog.show();
			dialog.startGeneration(destination);
		});
		ExamBuilderDialog dialog = holder.get();
		try {
			awaitGeneratedPreview(robot, "Chemistry-2026-Mock-Paper-1.pdf");
			Button print = robot.lookup("#exam-builder-print-pdf").queryButton();
			assertFalse(print.isDisabled());
			permitted.set(false);
			robot.interact(print::fire);
			assertEquals(0, prints.get());
			assertTrue(print.isDisabled());
			robot.interact(() -> dialog.startGeneration(destination));
			assertEquals(1, generations.get());
			assertTrue(robot.lookup("#exam-builder-status").queryAs(Label.class).getText()
					.contains("Contributor context"));
		} finally {
			robot.interact(dialog::close);
		}
	}

	private void answerManagedDialog(FxRobot robot, String dialogId, ButtonBar.ButtonData buttonData)
			throws TimeoutException {
		String selector = "#" + dialogId;
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> robot.lookup(selector).tryQuery().isPresent());
		DialogPane pane = robot.lookup(selector).queryAs(DialogPane.class);
		ButtonType buttonType = pane.getButtonTypes().stream().filter(type -> type.getButtonData() == buttonData)
				.findFirst().orElseThrow();
		ButtonBase button = (ButtonBase) pane.lookupButton(buttonType);
		assertFalse(button.isDisabled());

		// The choice or confirmation may resume an outer modal workflow.
		// Schedule semantic activation rather than blocking the test thread.
		Platform.runLater(button::fire);
	}

	private Path awaitGeneratedDirectory(Label status) throws TimeoutException {
		String prefix = "Examination generated: ";
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> status.getText().startsWith(prefix));
		return Path.of(status.getText().substring(prefix.length()));
	}

	private void awaitGeneratedPreview(FxRobot robot, String filename) throws TimeoutException {
		try {
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> {
				AtomicBoolean ready = new AtomicBoolean();
				robot.interact(() -> {

					// Loading can finish before the newly visible ScrollPane skin
					// exposes its content. Wait for the actual rendered preview too.
					boolean showing = robot.lookup("#exam-builder-preview-status").tryQuery().filter(
							node -> node instanceof Label label && label.getText().equals("Showing " + filename))
							.isPresent();
					ready.set(showing && robot.lookup("#pdf-page-view").tryQuery()
							.filter(node -> node instanceof ImageView view && view.getImage() != null).isPresent());
				});
				return ready.get();
			});
		} catch (TimeoutException failure) {
			AtomicReference<String> state = new AtomicReference<>();
			robot.interact(
					() -> state.set("Generation: " + robot.lookup("#exam-builder-status").queryAs(Label.class).getText()
							+ "; preview: " + robot.lookup("#exam-builder-preview-status").tryQuery()
									.map(node -> ((Label) node).getText()).orElse("not displayed")));
			Thread.getAllStackTraces().forEach((thread, stack) -> {
				if (thread.getName().equals("mock-examination-generation")) {
					System.err.println("Generation worker " + thread.threadId() + ": " + thread.getState());
					for (StackTraceElement frame : stack) {
						System.err.println("\tat " + frame);
					}
				}
			});
			throw new AssertionError("Expected preview of " + filename + ". " + state.get(), failure);
		}
	}

	private void createGeneratedPreviewDocuments(PrintableExamSettings settings, PrintableAssessmentPlan plan,
			Path outputDirectory) throws IOException {
		boolean hasMcq = plan.getMultipleChoiceCount() > 0;
		boolean hasPaperOne = hasMcq || !plan.getPaperOne().isEmpty();
		boolean hasPaperTwo = !plan.getPaperTwo().isEmpty();
		if (hasMcq) {
			createPreviewPdf(outputDirectory.resolve(settings.outputFilename("MCQ")), "Multiple choice questions.");
		}
		if (hasPaperOne) {
			createPreviewPdf(outputDirectory.resolve(settings.outputFilename("Paper-1")), "Paper 1 page one.",
					"Paper 1 page two.");
		}
		if (hasPaperTwo) {
			createPreviewPdf(outputDirectory.resolve(settings.outputFilename("Paper-2")), "Paper 2 questions.");
		}
		createPreviewPdf(outputDirectory.resolve(settings.outputFilename("Marking-Guide")),
				"Combined examination answers.");
	}

	private ExamBuilderDialog createManagedExamDialog(FxRobot robot, ManagedExamFixture fixture, ExamBuilderDraft draft,
			boolean locallyAuthoritative, ExamBuilderDialog.AnnualQuestionSelector selector) {
		SqliteQuestionRepository questions = new SqliteQuestionRepository(fixture.database());
		SqlitePortableIdentityRepository identities = new SqlitePortableIdentityRepository(fixture.database());
		AtomicReference<ExamBuilderDialog> holder = new AtomicReference<>();
		robot.interact(() -> {
			ExamBuilderDialog dialog = new ExamBuilderDialog(stage, draft, (_, _) -> Optional.empty(),
					questions::findAll);
			dialog.configureOutputAuthority(() -> {
			});
			dialog.configureGeneration((_, _, _) -> {
				throw new AssertionError("PDF generation is not expected.");
			}, tempDirectory);

			// Align the fixture metadata with the controlled clock
			// before the portable draft dirty listeners are installed.
			TextField year = (TextField) dialog.getDialogPane().getContent().lookup("#exam-builder-year");
			year.setText(Integer.toString(fixture.store().currentYear()));
			dialog.configureDraftFiles(new ExamBuilderDraftFile(identities, questions, fixture.store()));
			dialog.configureManagedExams(fixture.store(), locallyAuthoritative, selector);
			holder.set(dialog);
		});
		return holder.get();
	}

	private ManagedExamFixture createManagedExamFixture() throws Exception {
		SqliteDatabase database = new SqliteDatabase(tempDirectory.resolve("managed-exam.db"));
		database.initialiseSchema();
		SqliteCurriculumWriter curriculum = new SqliteCurriculumWriter(database);
		Subject chemistry = curriculum.insertSubject("Chemistry");
		SyllabusVersion syllabus = curriculum.insertSyllabusVersion(chemistry, "2025", true);
		Unit unit = curriculum.insertUnit(syllabus, "3", "Unit 3", 1);
		Topic topic = curriculum.insertTopic(unit, "3.1", "Equilibrium", 1);
		Subtopic subtopic = curriculum.insertSubtopic(topic, "3.1.1", "Equilibrium", 1);
		SqliteExamWriter examWriter = new SqliteExamWriter(database);
		ExamBooklet booklet = new SqliteExamImporter(database, examWriter).importExam(chemistry, "QCAA", 2025,
				"External Assessment", "Paper 1", "questions.pdf");
		SqliteQuestionRepository questions = new SqliteQuestionRepository(database);
		Question first = questions.save(booklet, "1", "", 1,
				List.of(new QuestionRegion(booklet, 1, 0.1, 0.1, 0.8, 0.2)), subtopic, false, null, null,
				QuestionResponseType.MULTIPLE_CHOICE);
		Question second = questions.save(booklet, "2", "", 1,
				List.of(new QuestionRegion(booklet, 1, 0.1, 0.4, 0.8, 0.2)), subtopic, false, null, null,
				QuestionResponseType.MULTIPLE_CHOICE);
		SqliteAnswerWriter answers = new SqliteAnswerWriter(database, examWriter);
		answers.insertAnswer(first, "A", List.of());
		answers.insertAnswer(second, "B", List.of());
		Question firstQuestion = questions.findById(first.getId()).orElseThrow();
		Question secondQuestion = questions.findById(second.getId()).orElseThrow();
		Clock clock = Clock.fixed(Instant.parse("2026-11-28T01:00:00Z"), ZoneId.of("Australia/Brisbane"));
		return new ManagedExamFixture(database, chemistry, new SqliteMockExamStore(database, clock), firstQuestion,
				secondQuestion);
	}

	private void createPreviewPdf(Path path, String... pageTexts) throws IOException {

		// Use genuine PDFBox documents so the preview tests
		// exercise actual PDF loading, rendering and page navigation.
		try (PDDocument document = new PDDocument();
				var fontData = PDType0Font.class
						.getResourceAsStream("/org/apache/pdfbox/resources/ttf/LiberationSans-Regular.ttf")) {
			assertNotNull(fontData, "PDFBox bundled fixture font");

			// Embed the fixture font so first-use system-font discovery cannot consume
			// the asynchronous preview deadline on a fresh Windows runner.
			PDType0Font font = PDType0Font.load(document, fontData);
			for (String text : pageTexts) {
				PDPage page = new PDPage(new PDRectangle(300, 300));
				document.addPage(page);
				try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
					stream.beginText();
					stream.setFont(font, 12);
					stream.newLineAtOffset(40, 250);
					stream.showText(text);
					stream.endText();
				}
			}
			document.save(path.toFile());
		}
	}

	private Question createQuestion(long id, String code, int marks, QuestionResponseType responseType) {
		return createQuestion(id, code, marks, responseType, null);
	}

	private Question createQuestion(long id, String code, int marks, QuestionResponseType responseType,
			SourceQuestion sourceQuestion) {
		SyllabusVersion syllabus = new SyllabusVersion(1, subject, "2025", true);
		Unit unit = new Unit(1, syllabus, "3", "Unit 3", 1);
		Topic topic = new Topic(2, syllabus, unit, "3.1", "Equilibrium", 1);
		Subtopic subtopic = new Subtopic(3, syllabus, topic, "3.1.1", "Equilibrium", 1);
		Exam exam = new Exam(1, subject, new ExamProvider(1, "QCAA"), 2025, "External");
		ExamBooklet booklet = new ExamBooklet(1, exam, "Paper 1", new SourceDocument(1, "questions.pdf"));
		Question question = new Question(id, booklet, code, "", marks,
				List.of(new QuestionRegion(booklet, 1, 0.1, 0.1, 0.8, 0.2)), subtopic, false, sourceQuestion, null,
				responseType);
		if (responseType == QuestionResponseType.MULTIPLE_CHOICE) {
			question.setAnswer(new Answer(id, "C", List.of()));
		} else {
			AnswerFile answerFile = new AnswerFile(1, exam, "Marking guide", new SourceDocument(2, "answers.pdf"));
			question.setAnswer(new Answer(id, null, List.of(new AnswerRegion(answerFile, 1, 0.1, 0.1, 0.8, 0.2))));
		}
		return question;
	}

	private void selectGeneratedPreview(FxRobot robot, ComboBox<Path> files, String filename) throws TimeoutException {
		Path selected = files.getItems().stream().filter(path -> path.getFileName().toString().equals(filename))
				.findFirst().orElseThrow();
		robot.interact(() -> files.setValue(selected));
		awaitGeneratedPreview(robot, filename);
	}

	private record ManagedExamFixture(SqliteDatabase database, Subject subject, SqliteMockExamStore store,
			Question first, Question second) {
	}
}
