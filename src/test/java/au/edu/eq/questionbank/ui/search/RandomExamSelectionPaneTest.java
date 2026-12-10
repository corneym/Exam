package au.edu.eq.questionbank.ui.search;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.testfx.api.FxRobot;
import org.testfx.framework.junit5.ApplicationExtension;
import org.testfx.framework.junit5.Start;
import org.testfx.util.WaitForAsyncUtils;

import au.edu.eq.questionbank.Constants;
import au.edu.eq.questionbank.diagnostics.PerformanceRecorder;
import au.edu.eq.questionbank.model.Answer;
import au.edu.eq.questionbank.model.CurriculumNode;
import au.edu.eq.questionbank.model.Exam;
import au.edu.eq.questionbank.model.ExamBooklet;
import au.edu.eq.questionbank.model.ExamProvider;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.QuestionRegion;
import au.edu.eq.questionbank.model.QuestionResponseType;
import au.edu.eq.questionbank.model.SourceDocument;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.model.Subtopic;
import au.edu.eq.questionbank.model.SyllabusVersion;
import au.edu.eq.questionbank.model.Topic;
import au.edu.eq.questionbank.model.Unit;
import au.edu.eq.questionbank.pdf.PdfStore;
import au.edu.eq.questionbank.pdf.QuestionExtractor;
import au.edu.eq.questionbank.repository.assessment.InMemoryQuestionOutputApplicabilityRepository;
import au.edu.eq.questionbank.repository.assessment.QuestionApplicabilityMatch;
import au.edu.eq.questionbank.repository.assessment.QuestionRetrievalRepository;
import au.edu.eq.questionbank.repository.curriculum.InMemoryCurriculumRepository;
import au.edu.eq.questionbank.service.retrieval.CurriculumSearchNodeExpansionService;
import au.edu.eq.questionbank.service.retrieval.QuestionPreviewService;
import au.edu.eq.questionbank.service.retrieval.QuestionRetrievalService;
import au.edu.eq.questionbank.service.workpackage.ContributorCorpusScope;
import au.edu.eq.questionbank.ui.model.ExamBuilderDraft;
import au.edu.eq.questionbank.ui.model.ExamBuilderDraft.Section;
import au.edu.eq.questionbank.ui.model.ExamSelectionOutcome;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionEngine;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionReport;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionRequest;
import javafx.application.Platform;
import javafx.event.ActionEvent;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.TabPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.layout.StackPane;
import javafx.stage.Stage;

@Tag("ui")
@ExtendWith(ApplicationExtension.class)
class RandomExamSelectionPaneTest {

	@TempDir
	Path tempDirectory;
	private Stage stage;

	private static void await(FxRobot robot, BooleanSupplier condition) throws TimeoutException {
		WaitForAsyncUtils.waitFor(Constants.TIMEOUT, TimeUnit.SECONDS, () -> {
			AtomicBoolean satisfied = new AtomicBoolean();
			robot.interact(() -> satisfied.set(condition.getAsBoolean()));
			return satisfied.get();
		});
	}

	private static CurriculumFixture curriculumFixture(String subjectName, int topicCount, boolean includeUnitFour) {
		Subject subject = new Subject(100, subjectName);
		SyllabusVersion syllabus = new SyllabusVersion(100, subject, "2025", true);
		Unit unitThree = new Unit(101, syllabus, "3", "Unit 3", 1);
		List<CurriculumNode> nodes = new ArrayList<>();
		nodes.add(unitThree);
		Subtopic primary = null;
		Subtopic secondary = null;
		for (int index = 0; index < topicCount; index++) {
			int number = index + 1;
			Topic topic = new Topic(201 + index, syllabus, unitThree, "3." + number, "Topic 3." + number, number);
			Subtopic subtopic = new Subtopic(301 + index, syllabus, topic, "3." + number + ".1",
					"Subtopic 3." + number + ".1", 1);
			nodes.add(topic);
			nodes.add(subtopic);
			if (index == 0) {
				primary = subtopic;
			}
		}
		if (includeUnitFour) {
			Unit unitFour = new Unit(102, syllabus, "4", "Unit 4", 2);
			Topic topicFour = new Topic(401, syllabus, unitFour, "4.1", "Topic 4.1", 1);
			secondary = new Subtopic(501, syllabus, topicFour, "4.1.1", "Subtopic 4.1.1", 1);
			nodes.add(unitFour);
			nodes.add(topicFour);
			nodes.add(secondary);
		}
		InMemoryCurriculumRepository repository = new InMemoryCurriculumRepository(List.of(subject), List.of(syllabus),
				nodes);
		return new CurriculumFixture(subject, repository, primary, secondary);
	}

	private static Question mcq(long id, Subtopic classification) {
		Subject subject = classification.getSyllabusVersion().getSubject();
		ExamBooklet booklet = new ExamBooklet(1, new Exam(1, subject, new ExamProvider(1, "QCAA"), 2025, "External"),
				"Paper 1", new SourceDocument(1, "questions.pdf"));
		Question question = new Question(id, booklet, Long.toString(id), "Random examination test Question", 1,
				List.of(new QuestionRegion(booklet, 1, 0.1, 0.1, 0.8, 0.2)), classification, false, null, null,
				QuestionResponseType.MULTIPLE_CHOICE);
		question.setAnswer(new Answer(id, "C", List.of()));
		return question;
	}

	private static TextField textField(FxRobot robot, String selector) {
		return robot.lookup(selector).queryAs(TextField.class);
	}

	@Start
	public void start(Stage stage) {
		this.stage = stage;
		stage.setScene(new Scene(new StackPane(), 900, 650));
		stage.show();
	}

	@Test
	void acceptingCandidateReturnsCompleteGeneratedOutcome(FxRobot robot) throws TimeoutException {
		CurriculumFixture fixture = curriculumFixture("Chemistry", 1, false);
		Question question = mcq(1001, fixture.primary());
		ExamBuilderDraft draft = new ExamBuilderDraft(fixture.subject());
		QuestionRetrievalRepository retrievalRepository = nodes -> nodes.contains(question.getClassification())
				? List.of(new QuestionApplicabilityMatch(question, question.getClassification()))
				: List.of();
		QuestionRetrievalService retrieval = new QuestionRetrievalService(retrievalRepository,
				new CurriculumSearchNodeExpansionService(fixture.repository()));
		QuestionPreviewService preview = new QuestionPreviewService(new PdfStore(tempDirectory),
				new QuestionExtractor());
		PerformanceRecorder recorder = new PerformanceRecorder(false, tempDirectory.resolve("performance.csv"));
		ContributorCorpusScope scope = new ContributorCorpusScope(fixture.subject().getId(),
				ContributorCorpusScope.Context.COORDINATOR, null, Set.of(question.getExam().getId()));
		AtomicReference<ExamQuestionSelectionDialog> holder = new AtomicReference<>();
		AtomicReference<Optional<ExamSelectionOutcome>> returned = new AtomicReference<>();
		robot.interact(() -> holder.set(new ExamQuestionSelectionDialog(stage, draft, Section.PAPER_ONE_WRITTEN,
				fixture.repository(), retrieval, () -> List.of(question), preview,
				new InMemoryQuestionOutputApplicabilityRepository(), recorder, 2026, Set.of(), () -> scope)));
		ExamQuestionSelectionDialog dialog = holder.get();
		Platform.runLater(() -> returned.set(dialog.showSelection()));
		try {
			await(robot, dialog::isShowing);
			TabPane modes = robot.lookup("#exam-question-selection-modes").queryAs(TabPane.class);
			robot.interact(() -> modes.getSelectionModel().select(1));
			Label status = robot.lookup("#random-exam-status").queryAs(Label.class);
			await(robot, () -> status.getText().equals("Current curriculum loaded."));
			ComboBox<?> composition = robot.lookup("#random-exam-composition").queryAs(ComboBox.class);
			ComboBox<?> strategy = robot.lookup("#random-exam-strategy").queryAs(ComboBox.class);
			TextField total = textField(robot, "#random-exam-total-marks");
			TextField tolerance = textField(robot, "#random-exam-total-tolerance");
			Label targetSummary = robot.lookup("#random-exam-target-summary").queryAs(Label.class);
			Button generate = robot.lookup("#random-exam-generate").queryButton();
			ButtonType useType = dialog.getDialogPane().getButtonTypes().stream()
					.filter(type -> type.getButtonData() == ButtonBar.ButtonData.OTHER).findFirst().orElseThrow();
			Button useCandidate = (Button) dialog.getDialogPane().lookupButton(useType);
			robot.interact(() -> {
				assertTrue(useCandidate.isDisabled());

				// Verify that Paper 1 includes the MCQ allocation.
				total.setText("110");
				assertTrue(targetSummary.getText().contains("Paper 1: 55 marks (MCQ 20 + written 35)"));
				assertTrue(targetSummary.getText().contains("Paper 2: 55 marks"));
				composition.getSelectionModel().select(0);
				strategy.getSelectionModel().select(2);
				total.setText("1");
				tolerance.setText("0");
				assertTrue(useCandidate.isDisabled());
				assertFalse(generate.isDisabled());
				generate.fire();
			});
			await(robot, () -> status.getText().equals("Compliant candidate generated."));
			robot.interact(() -> {
				assertFalse(useCandidate.isDisabled());

				// Generation alone has not modified the draft.
				assertTrue(draft.isEmpty());

				// Configuration changes invalidate candidate acceptance.
				total.setText("2");
				assertTrue(useCandidate.isDisabled());
				total.setText("1");
				generate.fire();
			});
			await(robot, () -> status.getText().equals("Compliant candidate generated."));
			robot.interact(useCandidate::fire);
			await(robot, () -> returned.get() != null);
			ExamSelectionOutcome outcome = returned.get().orElseThrow();
			assertTrue(outcome instanceof ExamSelectionOutcome.Generated);
			ExamSelectionOutcome.Generated generated = (ExamSelectionOutcome.Generated) outcome;
			assertEquals(List.of(question), generated.result().questions(Section.MULTIPLE_CHOICE));
			assertEquals(RandomExamSelectionRequest.Composition.MCQ_ONLY, generated.request().composition());
			assertTrue(generated.result().compliant());

			// Only the owning Exam Builder may publish the selection.
			assertTrue(draft.isEmpty());
		} finally {
			robot.interact(() -> {
				if (dialog.isShowing()) {
					Button cancel = (Button) dialog.getDialogPane().lookupButton(ButtonType.CANCEL);
					cancel.fire();
				}
			});
		}
	}

	@Test
	void authorityChangesPreventRegenerationAndCandidateAcceptance(FxRobot robot) throws TimeoutException {
		CurriculumFixture fixture = curriculumFixture("Chemistry", 1, false);
		Question question = mcq(1001, fixture.primary());
		ExamBuilderDraft draft = new ExamBuilderDraft(fixture.subject());
		long subjectId = fixture.subject().getId();
		Set<Long> visibleExams = Set.of(question.getExam().getId());
		ContributorCorpusScope permitted = new ContributorCorpusScope(subjectId,
				ContributorCorpusScope.Context.COORDINATOR, null, visibleExams);
		AtomicReference<ContributorCorpusScope> currentScope = new AtomicReference<>(permitted);
		QuestionRetrievalRepository retrievalRepository = nodes -> nodes.contains(question.getClassification())
				? List.of(new QuestionApplicabilityMatch(question, question.getClassification()))
				: List.of();
		QuestionRetrievalService retrieval = new QuestionRetrievalService(retrievalRepository,
				new CurriculumSearchNodeExpansionService(fixture.repository()));
		QuestionPreviewService preview = new QuestionPreviewService(new PdfStore(tempDirectory),
				new QuestionExtractor());
		PerformanceRecorder recorder = new PerformanceRecorder(false, tempDirectory.resolve("performance.csv"));
		AtomicReference<ExamQuestionSelectionDialog> holder = new AtomicReference<>();
		AtomicReference<Optional<ExamSelectionOutcome>> returned = new AtomicReference<>();
		robot.interact(() -> holder.set(new ExamQuestionSelectionDialog(stage, draft, Section.PAPER_ONE_WRITTEN,
				fixture.repository(), retrieval, () -> List.of(question), preview,
				new InMemoryQuestionOutputApplicabilityRepository(), recorder, 2026, Set.of(), currentScope::get)));
		ExamQuestionSelectionDialog dialog = holder.get();
		Platform.runLater(() -> returned.set(dialog.showSelection()));
		try {
			await(robot, dialog::isShowing);
			TabPane modes = robot.lookup("#exam-question-selection-modes").queryAs(TabPane.class);
			robot.interact(() -> modes.getSelectionModel().select(1));
			Label status = robot.lookup("#random-exam-status").queryAs(Label.class);
			await(robot, () -> status.getText().equals("Current curriculum loaded."));
			ComboBox<?> composition = robot.lookup("#random-exam-composition").queryAs(ComboBox.class);
			ComboBox<?> strategy = robot.lookup("#random-exam-strategy").queryAs(ComboBox.class);
			TextField total = textField(robot, "#random-exam-total-marks");
			TextField tolerance = textField(robot, "#random-exam-total-tolerance");
			TextArea results = robot.lookup("#random-exam-results").queryAs(TextArea.class);
			Button generate = robot.lookup("#random-exam-generate").queryButton();
			Button useCandidate = robot.lookup("#random-exam-use-candidate").queryButton();
			robot.interact(() -> {
				composition.getSelectionModel().select(0);
				strategy.getSelectionModel().select(2);
				total.setText("1");
				tolerance.setText("0");
				generate.fire();
			});
			await(robot, () -> status.getText().equals("Compliant candidate generated."));
			robot.interact(() -> {
				assertFalse(useCandidate.isDisabled());
				assertTrue(draft.isEmpty());
			});

			// Revoke output authority while the selector remains open.
			currentScope.set(new ContributorCorpusScope(subjectId, ContributorCorpusScope.Context.ASSIGNMENT_ONLY, null,
					Set.of()));
			robot.interact(generate::fire);
			await(robot, () -> status.getText().startsWith("Operation failed:"));
			robot.interact(() -> {
				assertTrue(results.getText().isEmpty());
				assertTrue(useCandidate.isDisabled());
				assertTrue(draft.isEmpty());
			});

			// Restoring authority permits a fresh generation.
			currentScope.set(permitted);
			robot.interact(generate::fire);
			await(robot, () -> status.getText().equals("Compliant candidate generated."));
			robot.interact(() -> assertFalse(useCandidate.isDisabled()));

			// The context still permits output, but the selected Answer
			// has become prohibited since candidate generation.
			currentScope.set(new ContributorCorpusScope(subjectId, ContributorCorpusScope.Context.HOD, null,
					visibleExams, Set.of(), Set.of(question.getAnswer().getId())));
			robot.interact(useCandidate::fire);
			await(robot, () -> returned.get() != null);
			assertTrue(returned.get().isEmpty());
			assertTrue(draft.isEmpty());
			assertFalse(draft.isFinalised());
		} finally {
			robot.interact(() -> {
				if (dialog.isShowing()) {
					Button cancel = (Button) dialog.getDialogPane().lookupButton(ButtonType.CANCEL);
					cancel.fire();
				}
			});
		}
	}

	@Test
	void balancesPercentagesOnCommitAndPreservesManualAllocations(FxRobot robot) throws TimeoutException {
		CurriculumFixture fixture = curriculumFixture("Chemistry", 3, true);
		AtomicReference<RandomExamSelectionPane> holder = new AtomicReference<>();
		robot.interact(() -> {
			RandomExamSelectionPane pane = new RandomExamSelectionPane(fixture.subject(), fixture.repository(), _ -> {
				throw new AssertionError("Candidate generation is not expected.");
			});
			holder.set(pane);
			stage.getScene().setRoot(pane);
			pane.activate();
		});
		RandomExamSelectionPane pane = holder.get();
		try {
			Label status = robot.lookup("#random-exam-status").queryAs(Label.class);
			await(robot, () -> status.getText().equals("Current curriculum loaded."));
			CheckBox autoBalance = robot.lookup("#random-exam-auto-balance").queryAs(CheckBox.class);
			CheckBox unitThree = robot.lookup("#random-exam-unit-3").queryAs(CheckBox.class);
			CheckBox unitFour = robot.lookup("#random-exam-unit-4").queryAs(CheckBox.class);
			TextField unitThreePercent = textField(robot, "#random-exam-unit-percent-3");
			TextField unitFourPercent = textField(robot, "#random-exam-unit-percent-4");
			TextField firstTopic = textField(robot, "#random-exam-topic-percent-201");
			TextField secondTopic = textField(robot, "#random-exam-topic-percent-202");
			TextField thirdTopic = textField(robot, "#random-exam-topic-percent-203");
			TextField unitFourTopic = textField(robot, "#random-exam-topic-percent-401");
			Button generate = robot.lookup("#random-exam-generate").queryButton();
			Button regenerate = robot.lookup("#random-exam-regenerate").queryButton();
			Label validation = robot.lookup("#random-exam-validation").queryAs(Label.class);
			robot.interact(() -> {
				assertTrue(autoBalance.isSelected());
				assertEquals("50", unitThreePercent.getText());
				assertEquals("50", unitFourPercent.getText());
				assertEquals(List.of("34", "33", "33"),
						List.of(firstTopic.getText(), secondTopic.getText(), thirdTopic.getText()));
				assertEquals("100", unitFourTopic.getText());
				assertTrue(unitFourTopic.isDisabled());
				assertFalse(generate.isDisabled());

				// Intermediate typing must not redistribute percentages.
				unitThreePercent.setText("5");
				assertEquals("50", unitFourPercent.getText());
				assertTrue(generate.isDisabled());
				assertTrue(regenerate.isDisabled());
				unitThreePercent.setText("55");
				assertEquals("50", unitFourPercent.getText());

				// Commit the percentage through the TextField's Enter action.
				unitThreePercent.fireEvent(new ActionEvent());
				assertEquals("55", unitThreePercent.getText());
				assertEquals("45", unitFourPercent.getText());
				assertFalse(generate.isDisabled());

				// Invalid Unit allocations must not affect the other Unit.
				for (String invalid : List.of("", "abc", "-1", "0", "100", "101")) {
					unitThreePercent.setText(invalid);
					unitThreePercent.fireEvent(new ActionEvent());
					assertEquals("45", unitFourPercent.getText(), invalid);
					assertTrue(generate.isDisabled(), invalid);
					assertTrue(regenerate.isDisabled(), invalid);
				}
				unitThreePercent.setText("55");
				unitThreePercent.fireEvent(new ActionEvent());
				assertFalse(generate.isDisabled());

				// Changing a Topic redistributes only its own Unit.
				firstTopic.setText("40");
				assertEquals("33", secondTopic.getText());
				assertEquals("33", thirdTopic.getText());
				firstTopic.fireEvent(new ActionEvent());
				assertEquals(List.of("40", "30", "30"),
						List.of(firstTopic.getText(), secondTopic.getText(), thirdTopic.getText()));
				assertEquals("55", unitThreePercent.getText());
				assertEquals("45", unitFourPercent.getText());
				assertEquals("100", unitFourTopic.getText());
				assertFalse(generate.isDisabled());
			});

			// Verify actual focus-loss commitment independently of Enter.
			robot.interact(firstTopic::requestFocus);
			await(robot, firstTopic::isFocused);
			robot.interact(() -> {
				firstTopic.setText("45");
				assertEquals("30", secondTopic.getText());
				assertEquals("30", thirdTopic.getText());
				assertTrue(generate.isDisabled());
				secondTopic.requestFocus();
			});
			await(robot, secondTopic::isFocused);
			robot.interact(() -> {

				// The indivisible remainder goes to the first other Topic.
				assertEquals(List.of("45", "28", "27"),
						List.of(firstTopic.getText(), secondTopic.getText(), thirdTopic.getText()));
				assertFalse(generate.isDisabled());

				// Invalid Topic values must not overwrite sibling allocations.
				for (String invalid : List.of("", "abc", "-1", "101")) {
					firstTopic.setText(invalid);
					firstTopic.fireEvent(new ActionEvent());
					assertEquals("28", secondTopic.getText(), invalid);
					assertEquals("27", thirdTopic.getText(), invalid);
					assertTrue(generate.isDisabled(), invalid);
				}

				// Unlike selected Units, Topics may legitimately receive zero.
				firstTopic.setText("0");
				firstTopic.fireEvent(new ActionEvent());
				assertEquals(List.of("0", "50", "50"),
						List.of(firstTopic.getText(), secondTopic.getText(), thirdTopic.getText()));
				assertFalse(generate.isDisabled());
				firstTopic.setText("100");
				firstTopic.fireEvent(new ActionEvent());
				assertEquals(List.of("100", "0", "0"),
						List.of(firstTopic.getText(), secondTopic.getText(), thirdTopic.getText()));
				assertFalse(generate.isDisabled());

				// Disable automatic balancing to enter a custom distribution.
				autoBalance.fire();
				assertFalse(autoBalance.isSelected());
				firstTopic.setText("40");
				firstTopic.fireEvent(new ActionEvent());
				assertEquals("0", secondTopic.getText());
				assertEquals("0", thirdTopic.getText());
				assertTrue(generate.isDisabled());
				secondTopic.setText("40");
				assertTrue(generate.isDisabled());
				thirdTopic.setText("20");
				thirdTopic.fireEvent(new ActionEvent());
				assertEquals(List.of("40", "40", "20"),
						List.of(firstTopic.getText(), secondTopic.getText(), thirdTopic.getText()));
				assertEquals("Configuration valid.", validation.getText());
				assertFalse(generate.isDisabled());
				assertFalse(regenerate.isDisabled());

				// Re-enabling automatic balancing preserves the manual values.
				autoBalance.fire();
				assertTrue(autoBalance.isSelected());
				assertEquals(List.of("40", "40", "20"),
						List.of(firstTopic.getText(), secondTopic.getText(), thirdTopic.getText()));

				// Committing an unchanged or restored value must not
				// redistribute an existing custom allocation.
				firstTopic.setText("41");
				firstTopic.setText("40");
				firstTopic.fireEvent(new ActionEvent());
				assertEquals(List.of("40", "40", "20"),
						List.of(firstTopic.getText(), secondTopic.getText(), thirdTopic.getText()));

				// A subsequent changed value resumes automatic balancing.
				thirdTopic.setText("30");
				thirdTopic.fireEvent(new ActionEvent());
				assertEquals(List.of("35", "35", "30"),
						List.of(firstTopic.getText(), secondTopic.getText(), thirdTopic.getText()));

				// Removing a Unit fixes the remaining Unit at 100%.
				unitFour.fire();
				assertEquals("100", unitThreePercent.getText());
				assertTrue(unitThreePercent.isDisabled());
				assertEquals("0", unitFourPercent.getText());
				assertTrue(unitFourPercent.isDisabled());
				assertEquals(List.of("35", "35", "30"),
						List.of(firstTopic.getText(), secondTopic.getText(), thirdTopic.getText()));
				assertFalse(generate.isDisabled());

				// Selecting both Units restores their initial equal distribution.
				unitFour.fire();
				assertEquals("50", unitThreePercent.getText());
				assertEquals("50", unitFourPercent.getText());
				assertFalse(unitThreePercent.isDisabled());
				assertFalse(unitFourPercent.isDisabled());
				assertEquals("100", unitFourTopic.getText());
				assertTrue(unitFourTopic.isDisabled());

				// At least one Unit must remain selected.
				unitThree.fire();
				unitFour.fire();
				assertEquals("0", unitThreePercent.getText());
				assertEquals("0", unitFourPercent.getText());
				assertTrue(generate.isDisabled());
				unitThree.fire();
				assertEquals("100", unitThreePercent.getText());
				assertTrue(unitThreePercent.isDisabled());
				assertFalse(generate.isDisabled());
			});
		} finally {
			robot.interact(pane::dispose);
		}
	}

	@Test
	void cancellationPreventsPublicationAndAllowsRegeneration(FxRobot robot) throws Exception {
		CurriculumFixture fixture = curriculumFixture("Physics", 1, false);
		CountDownLatch generationStarted = new CountDownLatch(1);
		CountDownLatch generationInterrupted = new CountDownLatch(1);
		CountDownLatch releaseGeneration = new CountDownLatch(1);
		AtomicInteger calls = new AtomicInteger();
		AtomicBoolean generationOnFxThread = new AtomicBoolean();
		AtomicReference<RandomExamSelectionPane> holder = new AtomicReference<>();
		robot.interact(() -> {
			RandomExamSelectionPane pane = new RandomExamSelectionPane(fixture.subject(), fixture.repository(),
					request -> {
						generationOnFxThread.set(Platform.isFxApplicationThread());
						if (calls.incrementAndGet() == 1) {
							generationStarted.countDown();
							try {
								releaseGeneration.await();
							} catch (InterruptedException failure) {
								generationInterrupted.countDown();
								Thread.currentThread().interrupt();
								throw new CancellationException("Test generation cancelled.");
							}
						}
						var result = RandomExamSelectionEngine.generate(request, List.of(), 1, 1);
						var report = RandomExamSelectionReport.evaluate(request, result.selections(), List.of());
						return new RandomExamSelectionPane.Preview(request, result, report);
					});
			holder.set(pane);
			stage.getScene().setRoot(pane);
			pane.activate();
		});
		RandomExamSelectionPane pane = holder.get();
		try {
			Label status = robot.lookup("#random-exam-status").queryAs(Label.class);
			await(robot, () -> status.getText().equals("Current curriculum loaded."));
			TextField unitPercent = textField(robot, "#random-exam-unit-percent-3");
			TextField topicPercent = textField(robot, "#random-exam-topic-percent-201");
			TextField seed = textField(robot, "#random-exam-seed");
			Button generate = robot.lookup("#random-exam-generate").queryButton();
			Button cancel = robot.lookup("#random-exam-cancel").queryButton();
			Button regenerate = robot.lookup("#random-exam-regenerate").queryButton();
			TextArea results = robot.lookup("#random-exam-results").queryAs(TextArea.class);
			robot.interact(() -> {
				assertEquals("100", unitPercent.getText());
				assertTrue(unitPercent.isDisabled());
				assertEquals("100", topicPercent.getText());
				assertFalse(generate.isDisabled());
			});
			String originalSeed = seed.getText();
			robot.interact(generate::fire);
			assertTrue(generationStarted.await(Constants.TIMEOUT, TimeUnit.SECONDS));
			assertFalse(generationOnFxThread.get());
			robot.interact(() -> {
				assertTrue(generate.isDisabled());
				assertTrue(regenerate.isDisabled());
				assertFalse(cancel.isDisabled());
			});
			robot.interact(cancel::fire);
			assertTrue(generationInterrupted.await(Constants.TIMEOUT, TimeUnit.SECONDS));
			await(robot, () -> status.getText().equals("Generation cancelled."));
			robot.interact(() -> {
				assertNull(pane.preview());
				assertTrue(results.getText().isEmpty());
				assertFalse(regenerate.isDisabled());
			});

			// Regeneration creates a new seed and starts a new
			// background operation after the cancellation.
			robot.interact(regenerate::fire);
			await(robot, () -> status.getText().startsWith("Best-effort candidate generated."));
			robot.interact(() -> {
				assertNotEquals(originalSeed, seed.getText());
				assertEquals(2, calls.get());
				assertFalse(pane.preview().report().compliant());
				assertTrue(results.getText().contains("does not establish mathematical infeasibility"));
				assertTrue(results.getText().contains("MANDATORY CONSTRAINTS"));
				assertTrue(cancel.isDisabled());
			});
		} finally {
			robot.interact(pane::dispose);
			releaseGeneration.countDown();
		}
	}

	@Test
	void selectorGeneratesWholeExaminationWithoutChangingDraft(FxRobot robot) throws TimeoutException {
		CurriculumFixture fixture = curriculumFixture("Chemistry", 3, true);
		Question available = mcq(1001, fixture.primary());
		Question locked = mcq(1002, fixture.primary());
		Question retained = mcq(1003, fixture.secondary());
		List<Question> corpus = List.of(available, locked, retained);
		ExamBuilderDraft draft = new ExamBuilderDraft(fixture.subject());
		assertTrue(draft.add(Section.MULTIPLE_CHOICE, retained));
		var originalIdentity = draft.getExaminationId();
		QuestionRetrievalRepository retrievalRepository = nodes -> corpus.stream()
				.filter(question -> nodes.contains(question.getClassification()))
				.map(question -> new QuestionApplicabilityMatch(question, question.getClassification())).toList();
		QuestionRetrievalService retrieval = new QuestionRetrievalService(retrievalRepository,
				new CurriculumSearchNodeExpansionService(fixture.repository()));
		QuestionPreviewService preview = new QuestionPreviewService(new PdfStore(tempDirectory),
				new QuestionExtractor());
		PerformanceRecorder recorder = new PerformanceRecorder(false, tempDirectory.resolve("performance.csv"));
		ContributorCorpusScope scope = new ContributorCorpusScope(fixture.subject().getId(),
				ContributorCorpusScope.Context.COORDINATOR, null, Set.of(available.getExam().getId()));
		AtomicReference<ExamQuestionSelectionDialog> holder = new AtomicReference<>();
		robot.interact(() -> {
			ExamQuestionSelectionDialog dialog = new ExamQuestionSelectionDialog(stage, draft,
					Section.PAPER_ONE_WRITTEN, fixture.repository(), retrieval, () -> corpus, preview,
					new InMemoryQuestionOutputApplicabilityRepository(), recorder, 2026, Set.of(locked.getId()),
					() -> scope);
			holder.set(dialog);
			dialog.show();
		});
		ExamQuestionSelectionDialog dialog = holder.get();
		try {
			TabPane modes = robot.lookup("#exam-question-selection-modes").queryAs(TabPane.class);
			ButtonType addType = dialog.getDialogPane().getButtonTypes().stream()
					.filter(type -> type.getButtonData() == ButtonBar.ButtonData.OK_DONE).findFirst().orElseThrow();
			Button add = (Button) dialog.getDialogPane().lookupButton(addType);
			CheckBox availableOnly = robot.lookup("#exam-question-available-only").queryAs(CheckBox.class);
			robot.interact(() -> {
				assertEquals(0, modes.getSelectionModel().getSelectedIndex());
				availableOnly.fire();
				modes.getSelectionModel().select(1);
			});
			Label status = robot.lookup("#random-exam-status").queryAs(Label.class);
			await(robot, () -> status.getText().equals("Current curriculum loaded."));
			ComboBox<?> composition = robot.lookup("#random-exam-composition").queryAs(ComboBox.class);
			ComboBox<?> strategy = robot.lookup("#random-exam-strategy").queryAs(ComboBox.class);
			CheckBox autoBalance = robot.lookup("#random-exam-auto-balance").queryAs(CheckBox.class);
			CheckBox unitFour = robot.lookup("#random-exam-unit-4").queryAs(CheckBox.class);
			TextField unitThreePercent = textField(robot, "#random-exam-unit-percent-3");
			TextField unitFourPercent = textField(robot, "#random-exam-unit-percent-4");
			TextField firstTopic = textField(robot, "#random-exam-topic-percent-201");
			TextField secondTopic = textField(robot, "#random-exam-topic-percent-202");
			TextField thirdTopic = textField(robot, "#random-exam-topic-percent-203");
			TextField total = textField(robot, "#random-exam-total-marks");
			TextField mcqMarks = textField(robot, "#random-exam-mcq-marks");
			TextField paperTwoPercent = textField(robot, "#random-exam-p2-percent");
			TextField tolerance = textField(robot, "#random-exam-total-tolerance");
			Label validation = robot.lookup("#random-exam-validation").queryAs(Label.class);
			Button generate = robot.lookup("#random-exam-generate").queryButton();
			Button useCandidate = robot.lookup("#random-exam-use-candidate").queryButton();
			TextArea results = robot.lookup("#random-exam-results").queryAs(TextArea.class);
			robot.interact(() -> {
				assertEquals(3, composition.getItems().size());
				assertEquals(3, strategy.getItems().size());
				assertEquals("50", unitThreePercent.getText());
				assertEquals("50", unitFourPercent.getText());
				assertTrue(autoBalance.isSelected());

				// Three Topics are discovered from the curriculum,
				// rather than relying on a fixed two-Topic layout.
				assertEquals("34", firstTopic.getText());
				assertEquals("33", secondTopic.getText());
				assertEquals("33", thirdTopic.getText());
				assertTrue(add.isDisabled());

				// MCQ-only selection has no written-paper targets.
				composition.getSelectionModel().select(0);
				strategy.getSelectionModel().select(2);
				unitFour.fire();
				total.setText("1");
				tolerance.setText("0");
				assertEquals("1", mcqMarks.getText());
				assertTrue(mcqMarks.isDisabled());
				assertTrue(paperTwoPercent.isDisabled());
				assertEquals("100", unitThreePercent.getText());
				assertTrue(unitThreePercent.isDisabled());

				// Deliberately construct invalid totals in manual mode.
				autoBalance.fire();
				assertFalse(autoBalance.isSelected());
				firstTopic.setText("100");
				assertTrue(generate.isDisabled());
				assertNotEquals("Configuration valid.", validation.getText());
				secondTopic.setText("0");
				thirdTopic.setText("0");
				assertEquals("Configuration valid.", validation.getText());
				assertFalse(generate.isDisabled());
				assertTrue(useCandidate.isDisabled());
				generate.fire();
			});
			await(robot, () -> status.getText().equals("Compliant candidate generated."));
			robot.interact(() -> {
				String report = results.getText();
				assertTrue(report.contains("All mandatory examination constraints " + "are satisfied."));
				assertTrue(report.contains("CURRICULUM DISTRIBUTION"));
				assertTrue(report.contains("OPTIONAL BALANCING"));
				assertTrue(report.contains("Question ID " + available.getId() + ","));

				// Annual reservations remain enforced.
				assertFalse(report.contains("Question ID " + locked.getId() + ","));

				// The existing draft selection belongs to the
				// excluded Unit 4 and is not part of this candidate.
				assertFalse(report.contains("Question ID " + retained.getId() + ","));
				assertTrue(add.isDisabled());
				assertFalse(useCandidate.isDisabled());
				assertEquals(originalIdentity, draft.getExaminationId());
				assertEquals(List.of(retained), draft.getQuestions(Section.MULTIPLE_CHOICE));
				assertEquals(1, draft.getTotalSelectedCount());
				assertFalse(draft.isFinalised());

				// Editing an allocation must invalidate the existing candidate.
				firstTopic.setText("99");
				assertTrue(results.getText().isEmpty());
				assertTrue(status.getText().startsWith("Configuration changed."));
				assertTrue(useCandidate.isDisabled());
				assertTrue(generate.isDisabled());

				// Restoring a valid allocation does not restore a stale candidate.
				firstTopic.setText("100");
				assertFalse(generate.isDisabled());
				assertTrue(useCandidate.isDisabled());

				// Other configuration changes continue to invalidate candidates.
				total.setText("2");
				assertTrue(results.getText().isEmpty());
				assertTrue(status.getText().startsWith("Configuration changed."));

				// Returning to Manual preserves its existing state.
				modes.getSelectionModel().selectFirst();
				assertTrue(availableOnly.isSelected());
			});
		} finally {
			robot.interact(() -> {
				Button close = (Button) dialog.getDialogPane().lookupButton(ButtonType.CANCEL);
				close.fire();
			});
		}
		assertEquals(originalIdentity, draft.getExaminationId());
		assertEquals(List.of(retained), draft.getQuestions(Section.MULTIPLE_CHOICE));
		assertNull(dialog.getResult());
	}

	private record CurriculumFixture(Subject subject, InMemoryCurriculumRepository repository, Subtopic primary,
			Subtopic secondary) {
	}
}
