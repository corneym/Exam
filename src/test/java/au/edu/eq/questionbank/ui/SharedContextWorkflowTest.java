package au.edu.eq.questionbank.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.TimeUnit;

import javax.imageio.ImageIO;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testfx.api.FxRobot;
import org.testfx.framework.junit5.Start;
import org.testfx.util.WaitForAsyncUtils;

import au.edu.eq.questionbank.ApplicationConfig;
import au.edu.eq.questionbank.Constants;
import au.edu.eq.questionbank.diagnostics.PerformanceRecorder;
import au.edu.eq.questionbank.model.CurriculumNode;
import au.edu.eq.questionbank.model.ExamBooklet;
import au.edu.eq.questionbank.model.ExamBookletQuestionFormat;
import au.edu.eq.questionbank.model.ImageSharedContextContentPart;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.QuestionRegion;
import au.edu.eq.questionbank.model.QuestionResponseType;
import au.edu.eq.questionbank.model.SharedContextStatus;
import au.edu.eq.questionbank.model.SharedQuestionContext;
import au.edu.eq.questionbank.model.SharedQuestionContextRegion;
import au.edu.eq.questionbank.model.SourceQuestion;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.repository.assessment.SqliteAnswerWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteExamWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionCaptureService;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionRepository;
import au.edu.eq.questionbank.repository.assessment.SqliteSharedQuestionContextRepository;
import au.edu.eq.questionbank.repository.assessment.SqliteSourceQuestionRepository;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.service.audit.QuestionCorpusWorkItem;
import au.edu.eq.questionbank.ui.capture.QuestionCapturePane;
import au.edu.eq.questionbank.ui.correction.LegacyQuestionSplitDialog;
import au.edu.eq.questionbank.ui.model.CurriculumSelectionModel;
import au.edu.eq.questionbank.ui.pdf.PdfWorkspacePane;
import javafx.application.Platform;
import javafx.geometry.Bounds;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.RadioButton;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.image.ImageView;
import javafx.scene.image.WritableImage;
import javafx.scene.input.Clipboard;
import javafx.scene.input.ClipboardContent;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Stage;

@Tag("ui")
@Tag("workflow-ui")
class SharedContextWorkflowTest extends QuestionBankApplicationUiTestBase {

	@Test
	void acceptedFirstQuestionRegionTogglesWithoutLosingLaterRegionsAndSavesContext(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		TextField questionCode = lookup(robot, "#question-code", TextField.class);
		TextField marks = lookup(robot, "#question-marks", TextField.class);
		CheckBox sharedContext = lookup(robot, "#first-region-shared-context", CheckBox.class);
		Label count = lookup(robot, "#question-region-count", Label.class);
		Button save = lookup(robot, "#save-question", Button.class);
		VBox previewBox = field(questionCapturePane(), "regionPreviewBox", VBox.class);
		robot.interact(() -> {
			questionCode.setText("41a");
			marks.setText("2");
		});

		// Capture three different source rectangles in A, B, C order.
		double[][] positions = { { 0.10, 0.10 }, { 0.35, 0.15 }, { 0.60, 0.20 } };
		for (double[] position : positions) {
			robot.interact(() -> questionCapturePane().acceptSelection(new PdfWorkspacePane.RegionSelection(
					PdfWorkspacePane.DocumentMode.EXAM, 1, position[0], position[1], 0.20, 0.15)));
			fireControl(robot, "#add-question-region");
		}
		assertEquals("Content parts: 3", count.getText());
		assertEquals(3, previewBox.getChildren().size());
		assertFalse(sharedContext.isSelected());

		// A becomes Shared Context. B and C remain ordinary content.
		fireControl(robot, sharedContext);
		assertTrue(sharedContext.isSelected());
		assertEquals("Content parts: 2", count.getText());
		assertEquals(3, previewBox.getChildren().size());
		assertEquals("question-shared-context-preview", previewBox.getChildren().get(0).getId());
		assertEquals("question-content-part-0", previewBox.getChildren().get(1).getId());
		assertEquals("question-content-part-1", previewBox.getChildren().get(2).getId());
		assertEquals(List.of(0.35, 0.60), pendingQuestionRegionsForTest().stream().map(QuestionRegion::x).toList());

		// Unticking restores A as the first Question region.
		fireControl(robot, sharedContext);
		assertFalse(sharedContext.isSelected());
		assertEquals("Content parts: 3", count.getText());
		assertEquals(3, previewBox.getChildren().size());
		assertEquals(List.of(0.10, 0.35, 0.60),
				pendingQuestionRegionsForTest().stream().map(QuestionRegion::x).toList());

		// Repeat both transitions. Neither may duplicate or lose A.
		for (int repetition = 0; repetition < 3; repetition++) {
			fireControl(robot, sharedContext);
			assertTrue(sharedContext.isSelected());
			assertEquals("Content parts: 2", count.getText());
			assertEquals(List.of(0.35, 0.60), pendingQuestionRegionsForTest().stream().map(QuestionRegion::x).toList());
			fireControl(robot, sharedContext);
			assertFalse(sharedContext.isSelected());
			assertEquals("Content parts: 3", count.getText());
			assertEquals(List.of(0.10, 0.35, 0.60),
					pendingQuestionRegionsForTest().stream().map(QuestionRegion::x).toList());
		}

		// Persist with A finally classified as Shared Context.
		fireControl(robot, sharedContext);
		assertEquals("Content parts: 2", count.getText());
		assertFalse(save.isDisabled());
		SqliteQuestionRepository repository = new SqliteQuestionRepository(new SqliteDatabase(databasePath));
		fireControl(robot, save);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> repository.findAll().stream().anyMatch(q -> "41a".equals(q.getQuestionCode())));
		Question restored = repository.findAll().stream().filter(q -> "41a".equals(q.getQuestionCode())).findFirst()
				.orElseThrow();
		assertTrue(restored.hasSharedContext());
		assertEquals(SharedContextStatus.PRESENT, restored.getSourceQuestion().getSharedContextStatus());
		assertEquals(1, restored.getSharedContext().getRegions().size());
		SharedQuestionContextRegion savedA = restored.getSharedContext().getRegions().getFirst();
		assertEquals(1, savedA.pageNumber());
		assertEquals(0.10, savedA.x());
		assertEquals(0.10, savedA.y());
		assertEquals(0.20, savedA.width());
		assertEquals(0.15, savedA.height());

		// B and C retain their original geometry and order.
		assertEquals(2, restored.getRegions().size());
		assertEquals(List.of(0.35, 0.60), restored.getRegions().stream().map(QuestionRegion::x).toList());
		assertEquals(List.of(0.15, 0.20), restored.getRegions().stream().map(QuestionRegion::y).toList());
		assertTrue(restored.getRegions().stream()
				.allMatch(region -> region.booklet().getId() == restored.getBooklet().getId()));
		assertEquals(1, new SqliteSharedQuestionContextRepository(new SqliteDatabase(databasePath))
				.findByBooklet(restored.getBooklet()).size());
	}

	@Test
	void acceptedQuestionContentShowsSharedContextBeforeQuestionParts(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		TextField questionCode = lookup(robot, "#question-code", TextField.class);
		TextField marks = lookup(robot, "#question-marks", TextField.class);
		CheckBox sharedContext = lookup(robot, "#first-region-shared-context", CheckBox.class);

		// Begin with a source rectangle and then classify that rectangle as the
		// multipart Question's Shared Context.
		dragRegionOnDisplayedPage(robot);
		robot.interact(() -> {
			questionCode.setText("24a");
			marks.setText("2");
		});
		fireControl(robot, sharedContext);
		fireControl(robot, "#add-question-region");
		WaitForAsyncUtils.waitForFxEvents();
		javafx.scene.layout.VBox previewBox = field(questionCapturePane(), "regionPreviewBox",
				javafx.scene.layout.VBox.class);

		// Shared Context is visible immediately but deliberately does not increment the
		// Question-specific content-part count.
		assertEquals("Content parts: 0", lookup(robot, "#question-region-count", Label.class).getText());
		assertEquals(1, previewBox.getChildren().size());
		assertEquals("question-shared-context-preview", previewBox.getChildren().getFirst().getId());

		// Add the actual Question body. Shared Context must remain first while the
		// Question region remains Part 1 of the editable content sequence.
		dragRegionOnDisplayedPage(robot);
		fireControl(robot, "#add-question-region");
		WaitForAsyncUtils.waitForFxEvents();
		assertEquals("Content parts: 1", lookup(robot, "#question-region-count", Label.class).getText());
		assertEquals(2, previewBox.getChildren().size());
		assertEquals("question-shared-context-preview", previewBox.getChildren().get(0).getId());
		assertEquals("question-content-part-0", previewBox.getChildren().get(1).getId());
		WaitForAsyncUtils.waitForFxEvents();
		ScrollPane acceptedContent = field(questionCapturePane(), "regionsScrollPane", ScrollPane.class);
		Bounds questionBounds = questionCapturePane().localToScene(questionCapturePane().getBoundsInLocal());
		Bounds acceptedBounds = acceptedContent.localToScene(acceptedContent.getBoundsInLocal());

		// The original defect was accepted Question content escaping its owning pane.
		// Dashboard capture now hides unrelated Answer controls, so containment within
		// the Question pane is the stable layout invariant.
		assertTrue(acceptedBounds.getMaxY() <= questionBounds.getMaxY() + 0.5,
				"Accepted Question content must remain inside the Question pane");
	}

	@Test
	void acceptedSharedContextTogglesBackToFirstQuestionRegionAndSavesWithoutContext(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		TextField questionCode = lookup(robot, "#question-code", TextField.class);
		TextField marks = lookup(robot, "#question-marks", TextField.class);
		CheckBox sharedContext = lookup(robot, "#first-region-shared-context", CheckBox.class);
		Label count = lookup(robot, "#question-region-count", Label.class);
		Button save = lookup(robot, "#save-question", Button.class);
		VBox previewBox = field(questionCapturePane(), "regionPreviewBox", VBox.class);
		robot.interact(() -> {
			questionCode.setText("42a");
			marks.setText("2");
		});

		// Select Shared Context before capturing region A.
		fireControl(robot, sharedContext);
		assertTrue(sharedContext.isSelected());
		robot.interact(() -> questionCapturePane().acceptSharedContextSelection(
				new PdfWorkspacePane.RegionSelection(PdfWorkspacePane.DocumentMode.EXAM, 1, 0.10, 0.10, 0.20, 0.15)));
		fireControl(robot, "#add-question-region");
		assertEquals("Content parts: 0", count.getText());
		assertEquals("question-shared-context-preview", previewBox.getChildren().getFirst().getId());
		assertTrue(save.isDisabled());

		// Capture subsequent Question regions B and C.
		double[][] positions = { { 0.35, 0.15 }, { 0.60, 0.20 } };
		for (double[] position : positions) {
			robot.interact(() -> questionCapturePane().acceptSelection(new PdfWorkspacePane.RegionSelection(
					PdfWorkspacePane.DocumentMode.EXAM, 1, position[0], position[1], 0.20, 0.15)));
			fireControl(robot, "#add-question-region");
		}
		assertEquals("Content parts: 2", count.getText());
		assertEquals(3, previewBox.getChildren().size());

		// Removing Shared Context must restore A before B and C.
		fireControl(robot, sharedContext);
		assertFalse(sharedContext.isSelected());
		assertEquals("Content parts: 3", count.getText());
		assertEquals(3, previewBox.getChildren().size());
		assertEquals(List.of(0.10, 0.35, 0.60),
				pendingQuestionRegionsForTest().stream().map(QuestionRegion::x).toList());
		for (int index = 0; index < 3; index++) {
			assertEquals("question-content-part-" + index, previewBox.getChildren().get(index).getId());
		}
		assertFalse(save.isDisabled());
		SqliteQuestionRepository repository = new SqliteQuestionRepository(new SqliteDatabase(databasePath));
		fireControl(robot, save);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> repository.findAll().stream().anyMatch(q -> "42a".equals(q.getQuestionCode())));
		Question restored = repository.findAll().stream().filter(q -> "42a".equals(q.getQuestionCode())).findFirst()
				.orElseThrow();
		assertTrue(restored.hasSourceQuestion());
		assertFalse(restored.hasSharedContext());
		assertEquals(SharedContextStatus.NONE, restored.getSourceQuestion().getSharedContextStatus());
		assertEquals(3, restored.getRegions().size());
		assertEquals(List.of(0.10, 0.35, 0.60), restored.getRegions().stream().map(QuestionRegion::x).toList());
		assertEquals(List.of(0.10, 0.15, 0.20), restored.getRegions().stream().map(QuestionRegion::y).toList());
		assertTrue(restored.getRegions().stream()
				.allMatch(region -> region.booklet().getId() == restored.getBooklet().getId()));

		// No abandoned Shared Context must have reached persistence.
		assertTrue(new SqliteSharedQuestionContextRepository(new SqliteDatabase(databasePath))
				.findByBooklet(restored.getBooklet()).isEmpty());
	}

	@Test
	void activeSharedContextCaptureBlocksWorkingSubjectChange(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		@SuppressWarnings("unchecked")
		ComboBox<Subject> workingSubjectBox = lookup(robot, "#curriculum-subject", ComboBox.class);
		Subject chemistry = workingSubjectBox.getValue();
		Subject physics = workingSubjectBox.getItems().stream().filter(subject -> "Physics".equals(subject.getName()))
				.findFirst().orElseThrow();
		CurriculumNode originalClassification = field(application, "curriculumSelectionModel",
				CurriculumSelectionModel.class).getClassification();
		TextField curriculumCode = lookup(robot, "#curriculum-code", TextField.class);
		String originalCode = curriculumCode.getText();

		// Start automatic shared-context capture without yet drawing a PDF region.
		// This isolates the shared-context transition guard from pending-selection
		// state.
		TextField questionCode = lookup(robot, "#question-code", TextField.class);
		TextField marks = lookup(robot, "#question-marks", TextField.class);
		robot.clickOn(questionCode).write("24a");
		robot.clickOn(marks).write("2");
		CheckBox sharedContext = lookup(robot, "#first-region-shared-context", CheckBox.class);
		fireControl(robot, sharedContext);
		assertTrue(sharedContext.isSelected());
		assertTrue(questionCapturePane().isCapturingSharedContext());
		CaptureSelectionState selectionState = field(application, "captureSelectionState", CaptureSelectionState.class);
		assertFalse(selectionState.hasPendingSelection());

		// Changing Working Subject would invalidate the booklet and curriculum context
		// needed by the active shared-context workflow, so reject the transition.
		Platform.runLater(() -> workingSubjectBox.setValue(physics));
		WaitForAsyncUtils.waitFor(Constants.TIMEOUT, TimeUnit.SECONDS,
				() -> robot.lookup("Capture work is in progress").tryQuery().isPresent());
		fireDialogButton(robot, "OK");

		// The rejected transition must preserve the complete shared-context capture
		// state and its existing Chemistry classification.
		assertEquals(chemistry, workingSubjectBox.getValue());
		assertTrue(sharedContext.isSelected());
		assertTrue(questionCapturePane().isCapturingSharedContext());
		assertEquals("24a", questionCode.getText());
		assertEquals("2", marks.getText());
		assertEquals(originalCode, curriculumCode.getText());
		assertEquals(originalClassification,
				field(application, "curriculumSelectionModel", CurriculumSelectionModel.class).getClassification());
		assertClassificationControlShows(robot, originalClassification);
	}

	@Test
	void cancellingSplitAfterStagingSharedContextAndFirstPartLeavesOriginalUnchanged(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		Question original = captureQuestion(robot, "70");
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteQuestionRepository questionRepository = new SqliteQuestionRepository(database);
		SqliteSourceQuestionRepository sourceQuestionRepository = new SqliteSourceQuestionRepository(database);
		SqliteSharedQuestionContextRepository contextRepository = new SqliteSharedQuestionContextRepository(database);
		Question storedBeforeSplit = questionRepository.findById(original.getId()).orElseThrow();
		assertEquals(1, storedBeforeSplit.getRegions().size());
		List<QuestionRegion> originalRegions = storedBeforeSplit.getRegions();
		Platform.runLater(() -> {
			try {
				invoke(application, "showQuestionSearch", new Class<?>[] { Stage.class, ApplicationConfig.class },
						primaryStage, applicationConfig);
			} catch (Exception exception) {
				throw new RuntimeException(exception);
			}
		});

		// Search inherits the authoritative application Working Subject and starts its
		// current-syllabus search automatically.
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> robot.lookup("#question-search-results").tryQuery().isPresent());

		// The captured Question must become available without a Search-local Subject
		// selection before the split workflow is started.
		ListView<Object> searchResults = listView(robot, "#question-search-results");
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> searchResults.getItems().stream()
				.anyMatch(result -> searchResultQuestion(result).getId() == original.getId()));

		// Select the Search UI result by its wrapped persistent Question identity.
		selectSearchResult(robot, original.getId());
		fireControlLater(robot, "#question-search-split-question");
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> robot.lookup("#legacy-split-shared-context-choice").tryQuery().isPresent());
		TextField partAMarks = lookup(robot, "#legacy-split-part-0-marks", TextField.class);
		TextField partBMarks = lookup(robot, "#legacy-split-part-1-marks", TextField.class);
		ComboBox<LegacyQuestionSplitDialog.SharedContextChoice> sharedContextChoice = comboBox(robot,
				"#legacy-split-shared-context-choice");
		robot.interact(() -> {
			partAMarks.setText("2");
			partBMarks.setText("3");
			sharedContextChoice.setValue(LegacyQuestionSplitDialog.SharedContextChoice.CAPTURE_NEW_SHARED_CONTEXT);
		});
		fireControl(robot, "#legacy-split-continue");
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> !robot.lookup("#question-search-results").tryQuery().isPresent());
		Button save = lookup(robot, "#save-question", Button.class);

		// Stage the shared context first.
		dragRegionOnDisplayedPage(robot);
		assertEquals("Add Context", lookup(robot, "#add-question-region", Button.class).getText());
		fireControl(robot, "#add-question-region");
		assertTrue(contextRepository.findByBooklet(original.getBooklet()).isEmpty());

		// Stage the complete first resulting part.
		dragRegionOnDisplayedPage(robot);
		fireControl(robot, "#add-question-region");
		assertFalse(save.isDisabled());
		assertEquals("Next Part", save.getText());
		fireControl(robot, save);
		WaitForAsyncUtils.waitForFxEvents();
		assertEquals("70b", lookup(robot, "#question-code", TextField.class).getText());
		assertEquals("Save Split", save.getText());

		// Both the shared context and 70a now exist only in transient split state.
		assertEquals(1, questionRepository.findAll().size());
		assertTrue(sourceQuestionRepository.findByBooklet(original.getBooklet()).isEmpty());
		assertTrue(contextRepository.findByBooklet(original.getBooklet()).isEmpty());

		// Cancel while the workflow is waiting for 70b.
		// Split cancellation synchronously resumes the modal Search workflow.
		fireControlLater(robot, "#cancel-question-edit");
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> robot.lookup("#question-search-results").tryQuery().isPresent());
		Question afterCancel = questionRepository.findById(original.getId()).orElseThrow();

		// The original persistent identity, code, metadata and source regions remain
		// exactly the legacy single Question that existed before the workflow.
		assertEquals(original.getId(), afterCancel.getId());
		assertEquals("70", afterCancel.getQuestionCode());
		assertEquals(original.getMarks(), afterCancel.getMarks());
		assertEquals(original.getClassification().getId(), afterCancel.getClassification().getId());
		assertEquals(original.getResponseType(), afterCancel.getResponseType());
		assertEquals(originalRegions.size(), afterCancel.getRegions().size());
		for (int index = 0; index < originalRegions.size(); index++) {
			QuestionRegion expectedRegion = originalRegions.get(index);
			QuestionRegion actualRegion = afterCancel.getRegions().get(index);

			// Repository reconstruction creates a new ExamBooklet object, so compare its
			// persistent identity rather than relying on QuestionRegion record equality.
			assertEquals(expectedRegion.booklet().getId(), actualRegion.booklet().getId());
			assertEquals(expectedRegion.pageNumber(), actualRegion.pageNumber());
			assertEquals(expectedRegion.x(), actualRegion.x());
			assertEquals(expectedRegion.y(), actualRegion.y());
			assertEquals(expectedRegion.width(), actualRegion.width());
			assertEquals(expectedRegion.height(), actualRegion.height());
		}
		assertFalse(afterCancel.hasSourceQuestion());
		assertFalse(afterCancel.hasSharedContext());

		// Cancelling transient capture must not leave any relationship rows behind.
		assertEquals(1, questionRepository.findAll().size());
		assertTrue(sourceQuestionRepository.findByBooklet(original.getBooklet()).isEmpty());
		assertTrue(contextRepository.findByBooklet(original.getBooklet()).isEmpty());
		fireDialogButton(robot, "Close");
	}

	@Test
	void capturesMultipartQuestionWithSharedSharedContext(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		TextField questionCode = lookup(robot, "#question-code", TextField.class);
		TextField marks = lookup(robot, "#question-marks", TextField.class);
		Button save = lookup(robot, "#save-question", Button.class);
		CheckBox sharedContext = lookup(robot, "#first-region-shared-context", CheckBox.class);
		Label sharedContextStatus = lookup(robot, "#shared-context-status", Label.class);
		SqliteQuestionRepository repository = new SqliteQuestionRepository(new SqliteDatabase(databasePath));

		// Deliberately draw first. Entering multipart intent must be able to transfer
		// this already-drawn rectangle to Shared Context capture.
		dragRegionOnDisplayedPage(robot);
		assertTrue(save.isDisabled());
		robot.clickOn(questionCode).write("24a");
		robot.clickOn(marks).write("2");
		assertTrue(sharedContext.isVisible());
		assertFalse(sharedContext.isSelected());
		fireControl(robot, sharedContext);
		assertTrue(sharedContext.isSelected());
		assertTrue(save.isDisabled());

		// The already-drawn rectangle becomes Shared Context rather than ordinary
		// Question content.
		fireControl(robot, "#add-question-region");
		assertEquals("Content parts: 0", lookup(robot, "#question-region-count", Label.class).getText());
		assertTrue(save.isDisabled());

		// Capture the actual 24a body.
		dragRegionOnDisplayedPage(robot);
		fireControl(robot, "#add-question-region");
		assertEquals("Content parts: 1", lookup(robot, "#question-region-count", Label.class).getText());
		assertFalse(save.isDisabled());
		fireControl(robot, save);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> repository.findAll().stream().anyMatch(question -> "24a".equals(question.getQuestionCode())));
		WaitForAsyncUtils.waitForFxEvents();
		Question restored = repository.findAll().stream().filter(question -> "24a".equals(question.getQuestionCode()))
				.findFirst().orElseThrow();
		assertTrue(restored.hasSourceQuestion());
		assertEquals("24", restored.getSourceQuestion().getSourceQuestionCode());
		assertEquals(SharedContextStatus.PRESENT, restored.getSourceQuestion().getSharedContextStatus());
		assertTrue(restored.hasSharedContext());
		assertEquals(1, restored.getSharedContext().getRegions().size());
		assertEquals(1, restored.getRegions().size());

		// New-Question capture remains active, but Classification is cleared between
		// Questions.
		selectFirst(robot, "#curriculum-unit");
		selectFirst(robot, "#curriculum-topic");
		selectFirstFinalClassification(robot);
		robot.interact(() -> {
			questionCode.setText("24b");
			marks.setText("2");
		});
		WaitForAsyncUtils.waitForFxEvents();

		// 24b resolves to the already-persisted SourceQuestion 24. The PRESENT
		// decision must therefore be reused rather than asking the same question again.
		assertFalse(sharedContext.isVisible());
		assertFalse(sharedContext.isManaged());
		assertTrue(sharedContextStatus.isVisible());
		assertTrue(sharedContextStatus.getText().contains("Question 24"));
		assertFalse(questionCapturePane().isCapturingSharedContext());

		// Only the part-specific body remains to be captured.
		dragRegionOnDisplayedPage(robot);
		fireControl(robot, "#add-question-region");
		fireControl(robot, "#save-question");
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> repository.findAll().stream().anyMatch(question -> "24b".equals(question.getQuestionCode())));
		Question restoredSecondPart = repository.findAll().stream()
				.filter(question -> "24b".equals(question.getQuestionCode())).findFirst().orElseThrow();
		assertTrue(restoredSecondPart.hasSourceQuestion());
		assertTrue(restoredSecondPart.hasSharedContext());
		assertEquals(restored.getSourceQuestion().getId(), restoredSecondPart.getSourceQuestion().getId());
		assertEquals(restored.getSharedContext().getId(), restoredSecondPart.getSharedContext().getId());

		// Reuse of the persisted decision must not create duplicate context rows.
		assertEquals(1, new SqliteSharedQuestionContextRepository(new SqliteDatabase(databasePath))
				.findByBooklet(restored.getBooklet()).size());
	}

	@Test
	void capturingMissingMixedSharedContextFromSearchLinksEveryPart(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet booklet = examMetadataPane().getBooklet();
		CurriculumNode classification = field(application, "curriculumSelectionModel", CurriculumSelectionModel.class)
				.getClassification();
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteQuestionRepository questions = new SqliteQuestionRepository(database);
		SqliteSourceQuestionRepository sources = new SqliteSourceQuestionRepository(database);
		SqliteSharedQuestionContextRepository contexts = new SqliteSharedQuestionContextRepository(database);
		SourceQuestion source = sources.save(booklet, "78");
		sources.updateSharedContextStatus(source, SharedContextStatus.NONE);
		Question first = questions.save(booklet, "78a", "", 2,
				List.of(new QuestionRegion(booklet, 1, 0.10, 0.30, 0.70, 0.10)), classification, false, source, null,
				QuestionResponseType.WRITTEN_RESPONSE);
		Question second = questions.save(booklet, "78b", "", 3,
				List.of(new QuestionRegion(booklet, 1, 0.10, 0.50, 0.70, 0.10)), classification, false, source, null,
				QuestionResponseType.WRITTEN_RESPONSE);
		Platform.runLater(() -> {
			try {
				invoke(application, "showQuestionSearch", new Class<?>[] { Stage.class, ApplicationConfig.class },
						primaryStage, applicationConfig);
			} catch (Exception exception) {
				throw new RuntimeException(exception);
			}
		});
		waitForDialogShowing(robot, "Search Questions");
		openMissingSharedContextCaptureFromSearch(robot, second.getId());

		// A real PDF gesture is intentional: the test verifies mixed source capture.
		dragRegionOnDisplayedPage(robot);
		fireControl(robot, "#add-shared-context-region");
		robot.interact(() -> {
			WritableImage image = new WritableImage(24, 12);
			image.getPixelWriter().setColor(0, 0, Color.BLUE);
			ClipboardContent content = new ClipboardContent();
			content.putImage(image);
			Clipboard.getSystemClipboard().setContent(content);
		});
		fireControl(robot, "#paste-shared-context-image");
		assertFalse(evaluateOnFx(robot, () -> Clipboard.getSystemClipboard().hasImage()));
		assertEquals("Content parts: 2", lookup(robot, "#shared-context-region-count", Label.class).getText());
		assertTrue(contexts.findByBooklet(booklet).isEmpty(), "Staging must not persist a context");
		fireControlLater(robot, "#save-shared-context");
		waitForDialogShowing(robot, "Search Questions");
		SharedQuestionContext saved = contexts.findByBooklet(booklet).getFirst();
		assertEquals(2, saved.getContentParts().size());
		assertTrue(saved.getContentParts().get(0) instanceof SharedQuestionContextRegion);
		assertTrue(saved.getContentParts().get(1) instanceof ImageSharedContextContentPart);
		for (Question original : List.of(first, second)) {
			Question linked = questions.findById(original.getId()).orElseThrow();
			assertEquals(original.getId(), linked.getId());
			assertEquals(original.getMarks(), linked.getMarks());
			assertEquals(source.getId(), linked.getSourceQuestion().getId());
			assertEquals(SharedContextStatus.PRESENT, linked.getSourceQuestion().getSharedContextStatus());
			assertEquals(saved.getId(), linked.getSharedContext().getId());
			assertEquals(saved.getContentParts(), linked.getSharedContext().getContentParts());
			assertEquals(original.getRegions().size(), linked.getRegions().size());
			QuestionRegion before = original.getRegions().getFirst();
			QuestionRegion after = linked.getRegions().getFirst();
			assertEquals(before.booklet().getId(), after.booklet().getId());
			assertEquals(before.pageNumber(), after.pageNumber());
			assertEquals(before.x(), after.x());
			assertEquals(before.y(), after.y());
			assertEquals(before.width(), after.width());
			assertEquals(before.height(), after.height());
		}
		closeDialog(robot, "Search Questions");
	}

	@Test
	void capturingMissingSharedContextFromSearchCanBeCancelledAndSaved(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet booklet = examMetadataPane().getBooklet();
		CurriculumNode classification = field(application, "curriculumSelectionModel", CurriculumSelectionModel.class)
				.getClassification();
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteQuestionRepository questions = new SqliteQuestionRepository(database);
		SqliteSourceQuestionRepository sources = new SqliteSourceQuestionRepository(database);
		SqliteSharedQuestionContextRepository contexts = new SqliteSharedQuestionContextRepository(database);
		SourceQuestion source = sources.save(booklet, "74");
		source = sources.updateSharedContextStatus(source, SharedContextStatus.NONE);
		Question partA = questions.save(booklet, "74a", "", 2,
				List.of(new QuestionRegion(booklet, 1, 0.10, 0.30, 0.70, 0.10)), classification, false, source, null,
				QuestionResponseType.WRITTEN_RESPONSE);
		Question partB = questions.save(booklet, "74b", "", 3,
				List.of(new QuestionRegion(booklet, 1, 0.10, 0.50, 0.70, 0.10)), classification, false, source, null,
				QuestionResponseType.WRITTEN_RESPONSE);
		Question partC = questions.save(booklet, "74c", "", 4,
				List.of(new QuestionRegion(booklet, 2, 0.10, 0.30, 0.70, 0.10)), classification, false, source, null,
				QuestionResponseType.WRITTEN_RESPONSE);
		long answerId = new SqliteAnswerWriter(database, new SqliteExamWriter(database))
				.insertAnswer(partB, "Captured answer", List.of()).getId();

		// Open Search through the real application workflow.
		Platform.runLater(() -> {
			try {
				invoke(application, "showQuestionSearch", new Class<?>[] { Stage.class, ApplicationConfig.class },
						primaryStage, applicationConfig);
			} catch (Exception exception) {
				throw new RuntimeException(exception);
			}
		});
		waitForDialogShowing(robot, "Search Questions");

		// Phase 1: stage a region, then cancel the correction.
		openMissingSharedContextCaptureFromSearch(robot, partB.getId());
		assertEquals(PdfWorkspacePane.DocumentMode.EXAM, pdfWorkspace().getDisplayedDocument());
		assertEquals("Save and Link Context", lookup(robot, "#save-shared-context", Button.class).getText());
		dragRegionOnDisplayedPage(robot);
		fireControl(robot, "#add-shared-context-region");
		assertEquals("Content parts: 1", lookup(robot, "#shared-context-region-count", Label.class).getText());

		// Staging one region must not yet create any context
		// or link any persisted Question.
		assertTrue(contexts.findByBooklet(booklet).isEmpty());
		fireControlLater(robot, "#cancel-shared-context");
		waitForDialogShowing(robot, "Search Questions");
		assertTrue(contexts.findByBooklet(booklet).isEmpty());
		assertEquals(SharedContextStatus.NONE,
				sources.findByBookletAndCode(booklet, "74").orElseThrow().getSharedContextStatus());
		for (Question original : List.of(partA, partB, partC)) {
			Question reloaded = questions.findById(original.getId()).orElseThrow();
			assertFalse(reloaded.hasSharedContext());
			assertEquals(original.getId(), reloaded.getId());
		}

		// Phase 2: reopen from a different part and capture
		// two context regions from two pages.
		openMissingSharedContextCaptureFromSearch(robot, partC.getId());
		TextField label = lookup(robot, "#shared-context-label", TextField.class);
		robot.interact(() -> label.setText("Question 74 shared context"));

		// Correction opens at the selected Question's stored page.
		// Navigate explicitly to page 1 for the first context region.
		robot.interact(() -> pdfWorkspace().showPage(PdfWorkspacePane.DocumentMode.EXAM, 1));
		WaitForAsyncUtils.waitForFxEvents();
		assertEquals(1, pdfWorkspace().getCurrentPageNumber());
		dragRegionOnDisplayedPage(robot);
		fireControl(robot, "#add-shared-context-region");
		robot.interact(() -> pdfWorkspace().showPage(PdfWorkspacePane.DocumentMode.EXAM, 2));
		WaitForAsyncUtils.waitForFxEvents();
		dragRegionOnDisplayedPage(robot);
		fireControl(robot, "#add-shared-context-region");
		assertEquals("Content parts: 2", lookup(robot, "#shared-context-region-count", Label.class).getText());
		assertTrue(lookup(robot, "#shared-context-region-preview-0", Node.class).isVisible());
		assertTrue(lookup(robot, "#shared-context-region-preview-1", Node.class).isVisible());

		// Even with both regions accepted, nothing should
		// be committed until Save and Link Context is pressed.
		assertTrue(contexts.findByBooklet(booklet).isEmpty());
		fireControlLater(robot, "#save-shared-context");
		waitForDialogShowing(robot, "Search Questions");
		List<SharedQuestionContext> savedContexts = contexts.findByBooklet(booklet);
		assertEquals(1, savedContexts.size());
		SharedQuestionContext saved = savedContexts.getFirst();
		assertEquals("Question 74 shared context", saved.getLabel());
		assertEquals(2, saved.getRegions().size());
		assertEquals(1, saved.getRegions().get(0).pageNumber());
		assertEquals(2, saved.getRegions().get(1).pageNumber());

		// All three original Question records must now
		// reference the same context without recapture.
		for (Question original : List.of(partA, partB, partC)) {
			Question reloaded = questions.findById(original.getId()).orElseThrow();
			assertEquals(original.getId(), reloaded.getId());
			assertEquals(original.getMarks(), reloaded.getMarks());
			assertEquals(original.getClassification().getId(), reloaded.getClassification().getId());
			assertEquals(original.getResponseType(), reloaded.getResponseType());
			assertEquals(source.getId(), reloaded.getSourceQuestion().getId());
			assertEquals(SharedContextStatus.PRESENT, reloaded.getSourceQuestion().getSharedContextStatus());
			assertEquals(saved.getId(), reloaded.getSharedContext().getId());

			// Compare persisted region values, not the
			// reconstructed ExamBooklet object references.
			assertEquals(1, reloaded.getRegions().size());
			QuestionRegion before = original.getRegions().getFirst();
			QuestionRegion after = reloaded.getRegions().getFirst();
			assertEquals(before.booklet().getId(), after.booklet().getId());
			assertEquals(before.pageNumber(), after.pageNumber());
			assertEquals(before.x(), after.x());
			assertEquals(before.y(), after.y());
			assertEquals(before.width(), after.width());
			assertEquals(before.height(), after.height());
		}
		Question reloadedB = questions.findById(partB.getId()).orElseThrow();
		assertTrue(reloadedB.hasAnswer());
		assertEquals(answerId, reloadedB.getAnswer().getId());
		assertEquals("Captured answer", reloadedB.getAnswer().getAnswerText());

		// The resumed Search must publish refreshed Question
		// objects, not the unlinked pre-correction snapshot.
		DialogPane searchDialog = showingDialogPane(robot, "Search Questions");
		@SuppressWarnings("unchecked")
		ListView<Object> searchResults = (ListView<Object>) searchDialog.lookup("#question-search-results");
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> searchResults.getItems().stream().anyMatch(result -> {
			Question question = searchResultQuestion(result);
			return question.getId() == partC.getId() && question.hasSharedContext()
					&& question.getSharedContext().getId() == saved.getId();
		}));
		closeDialog(robot, "Search Questions");
	}

	@Test
	void dashboardInspectionRefreshesCorrectedSharedContext(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet booklet = examMetadataPane().getBooklet();
		CurriculumNode classification = field(application, "curriculumSelectionModel", CurriculumSelectionModel.class)
				.getClassification();
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteQuestionRepository questions = new SqliteQuestionRepository(database);
		SqliteSourceQuestionRepository sources = new SqliteSourceQuestionRepository(database);
		SqliteSharedQuestionContextRepository contexts = new SqliteSharedQuestionContextRepository(database);
		SourceQuestion source = sources.updateSharedContextStatus(sources.save(booklet, "78"),
				SharedContextStatus.NONE);
		Question partA = questions.save(booklet, "78a", "", 2,
				List.of(new QuestionRegion(booklet, 1, 0.10, 0.30, 0.80, 0.12)), classification, false, source, null,
				QuestionResponseType.WRITTEN_RESPONSE);
		Question partB = questions.save(booklet, "78b", "", 3,
				List.of(new QuestionRegion(booklet, 1, 0.10, 0.50, 0.80, 0.12)), classification, false, source, null,
				QuestionResponseType.WRITTEN_RESPONSE);
		Question partC = questions.save(booklet, "78c", "", 4,
				List.of(new QuestionRegion(booklet, 1, 0.10, 0.70, 0.80, 0.12)), classification, false, source, null,
				QuestionResponseType.WRITTEN_RESPONSE);
		SharedQuestionContext existing = contexts.save(booklet, "Question 78 shared context",
				List.of(new SharedQuestionContextRegion(1, 0.10, 0.10, 0.80, 0.12)));

		// Initialise Dashboard from authoritative persistence.
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "refreshAndShowCorpusDashboardHome", new Class<?>[0]);
			return null;
		}).get();

		// The pre-correction Dashboard must actually contain
		// the three persisted Questions without Shared Context.
		Callable<Boolean> beforeCorrection = () -> evaluateOnFx(robot, () -> {
			Node node = primaryStage.getScene().getRoot().lookup("#corpus-dashboard-question-work");
			if (!(node instanceof TableView<?> table) || table.getItems().size() != 3) {
				return false;
			}
			return table.getItems().stream()
					.allMatch(item -> item instanceof QuestionCorpusWorkItem work
							&& work.question().getSourceQuestion() != null
							&& work.question().getSourceQuestion().getId() == partB.getSourceQuestion().getId()
							&& !work.question().hasSharedContext());
		});
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, beforeCorrection);

		// Enter Search through Dashboard rather than through
		// the ordinary Questions menu.
		Button inspect = lookup(robot, "#corpus-dashboard-inspect-exam-questions", Button.class);
		assertFalse(inspect.isDisabled());
		fireControlLater(inspect);
		waitForDialogShowing(robot, "Search Questions");
		selectSearchResult(robot, partB.getId());
		ImageView preview = lookupInShowingDialog(robot, "Search Questions", "#question-search-preview",
				ImageView.class);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> evaluateOnFx(robot, () -> preview.getImage() != null));
		double[] originalHeight = new double[1];
		robot.interact(() -> originalHeight[0] = preview.getImage().getHeight());

		// Request correction through the actual Search action.
		Button edit = lookupInShowingDialog(robot, "Search Questions", "#question-search-recapture-shared-context",
				Button.class);
		assertFalse(edit.isDisabled());
		fireControlLater(edit);
		waitForDialogShowing(robot, "Correct Shared Context");
		VBox affected = lookupInShowingDialog(robot, "Correct Shared Context", "#shared-context-correction-parts",
				VBox.class);
		assertEquals(3, affected.getChildren().size());
		RadioButton reuse = lookupInShowingDialog(robot, "Correct Shared Context", "#shared-context-correction-reuse",
				RadioButton.class);
		@SuppressWarnings("unchecked")
		ComboBox<SharedQuestionContext> available = lookupInShowingDialog(robot, "Correct Shared Context",
				"#shared-context-correction-existing-context", ComboBox.class);
		robot.interact(() -> {
			reuse.fire();
			available.setValue(existing);
		});
		Button confirm = lookupInShowingDialog(robot, "Correct Shared Context", "#shared-context-correction-continue",
				Button.class);
		assertFalse(confirm.isDisabled());
		fireControlLater(confirm);
		waitForDialogShowing(robot, "Search Questions");

		// The resumed Search must publish all three corrected
		// Question objects from persistence, not stale results.
		DialogPane searchDialog = showingDialogPane(robot, "Search Questions");
		@SuppressWarnings("unchecked")
		ListView<Object> results = (ListView<Object>) searchDialog.lookup("#question-search-results");
		WaitForAsyncUtils
				.waitFor(10, TimeUnit.SECONDS,
						() -> evaluateOnFx(robot, () -> List.of(partA, partB, partC).stream()
								.allMatch(original -> results.getItems().stream().map(this::searchResultQuestion)
										.anyMatch(question -> question.getId() == original.getId()
												&& question.hasSharedContext()
												&& question.getSharedContext().getId() == existing.getId()))));

		// Select a different result and return to part B,
		// ensuring the preview is rendered from refreshed state.
		selectSearchResult(robot, partA.getId());
		selectSearchResult(robot, partB.getId());
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> evaluateOnFx(robot,
				() -> preview.getImage() != null && preview.getImage().getHeight() > originalHeight[0]));
		closeDialog(robot, "Search Questions");

		// The successful correction must also refresh the
		// Dashboard's displayed work items asynchronously.
		Callable<Boolean> afterCorrection = () -> evaluateOnFx(robot, () -> {
			Node node = primaryStage.getScene().getRoot().lookup("#corpus-dashboard-question-work");
			if (!(node instanceof TableView<?> table) || table.getItems().size() != 3) {
				return false;
			}
			return table.getItems().stream().allMatch(item -> item instanceof QuestionCorpusWorkItem work
					&& work.question().hasSharedContext() && work.question().getSourceQuestion() != null
					&& work.question().getSourceQuestion().getId() == partB.getSourceQuestion().getId()
					&& work.question().getSourceQuestion().getSharedContextStatus() == SharedContextStatus.PRESENT
					&& work.question().getSharedContext().getId() == existing.getId()
					&& work.status().sharedContextResolved());
		});
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, afterCorrection);

		// The Dashboard still reports three Questions.
		Button total = lookup(robot, "#corpus-dashboard-summary-total", Button.class);
		assertEquals("3 Questions", total.getText());

		// Reuse must not duplicate a previously saved context.
		assertEquals(1, contexts.findByBooklet(booklet).size());
	}

	@Test
	void editingQuestionWithImageSharedContextStartsCleanAndTracksRevertedChanges(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet booklet = examMetadataPane().getBooklet();
		CurriculumNode classification = field(application, "curriculumSelectionModel", CurriculumSelectionModel.class)
				.getClassification();
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteQuestionRepository questions = new SqliteQuestionRepository(database);
		SqliteSourceQuestionRepository sources = new SqliteSourceQuestionRepository(database);
		SqliteSharedQuestionContextRepository contexts = new SqliteSharedQuestionContextRepository(database);
		BufferedImage image = new BufferedImage(6, 4, BufferedImage.TYPE_INT_ARGB);
		image.setRGB(1, 1, 0xFF008800);
		ByteArrayOutputStream output = new ByteArrayOutputStream();
		assertTrue(ImageIO.write(image, "png", output));
		SourceQuestion source = sources.save(booklet, "79");
		SharedQuestionContext context = contexts.saveContentParts(booklet, "Question 79 stimulus",
				List.of(new ImageSharedContextContentPart(output.toByteArray())));
		sources.updateSharedContextStatus(source, SharedContextStatus.PRESENT);
		Question saved = questions.save(booklet, "79a", "", 2,
				List.of(new QuestionRegion(booklet, 1, 0.12, 0.28, 0.70, 0.15)), classification, false, source, context,
				QuestionResponseType.WRITTEN_RESPONSE);
		robot.interact(() -> assertTrue(questionCapturePane().editQuestion(saved, () -> {
		})));
		Button update = lookup(robot, "#save-question", Button.class);
		TextField marks = lookup(robot, "#question-marks", TextField.class);
		assertEquals("Update Question", update.getText());
		assertNotNull(lookup(robot, "#question-shared-context-image-0", ImageView.class));
		assertTrue(update.isDisabled(), "Opening Edit Question without changes must be clean");
		robot.interact(() -> marks.setText("4"));
		assertFalse(update.isDisabled(), "A changed mark must enable Update Question");
		robot.interact(() -> marks.setText("2"));
		assertTrue(update.isDisabled(), "Reverting a change must restore the clean state");
		robot.interact(() -> ((Button) questionCapturePane().lookup("#cancel-question-edit")).fire());
		assertEquals(2, questions.findById(saved.getId()).orElseThrow().getMarks(),
				"Cancelling a clean edit must not persist anything");
	}

	@Test
	void failedMissingContextSaveRetainsRegionsAndCanBeRetried(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet booklet = examMetadataPane().getBooklet();
		CurriculumNode classification = field(application, "curriculumSelectionModel", CurriculumSelectionModel.class)
				.getClassification();
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteQuestionRepository questions = new SqliteQuestionRepository(database);
		SqliteSourceQuestionRepository sources = new SqliteSourceQuestionRepository(database);
		SqliteSharedQuestionContextRepository contexts = new SqliteSharedQuestionContextRepository(database);
		SourceQuestion source = sources.save(booklet, "75");
		sources.updateSharedContextStatus(source, SharedContextStatus.NONE);
		Question partA = questions.save(booklet, "75a", "", 2,
				List.of(new QuestionRegion(booklet, 1, 0.10, 0.30, 0.70, 0.10)), classification, false, source, null,
				QuestionResponseType.WRITTEN_RESPONSE);
		Question partB = questions.save(booklet, "75b", "", 3,
				List.of(new QuestionRegion(booklet, 1, 0.10, 0.50, 0.70, 0.10)), classification, false, source, null,
				QuestionResponseType.WRITTEN_RESPONSE);
		Platform.runLater(() -> {
			try {
				invoke(application, "showQuestionSearch", new Class<?>[] { Stage.class, ApplicationConfig.class },
						primaryStage, applicationConfig);
			} catch (Exception exception) {
				throw new RuntimeException(exception);
			}
		});
		waitForDialogShowing(robot, "Search Questions");
		openMissingSharedContextCaptureFromSearch(robot, partB.getId());
		dragRegionOnDisplayedPage(robot);
		fireControl(robot, "#add-shared-context-region");
		assertEquals("Content parts: 1", lookup(robot, "#shared-context-region-count", Label.class).getText());

		// Force the final source-status update to fail after
		// context creation and Question linking are attempted.
		try (Connection connection = database.openConnection(); Statement statement = connection.createStatement()) {
			statement.execute("""
					CREATE TRIGGER reject_context_correction
					BEFORE UPDATE OF shared_context_status
					ON source_questions
					WHEN NEW.shared_context_status = 'PRESENT'
					BEGIN
					    SELECT RAISE(ABORT,
					        'Forced context correction failure');
					END
					""");
		}
		fireControlLater(robot, "#save-shared-context");

		// The failure must be reported to the user, not
		// silently interpreted as a successful save.
		waitForDialogShowing(robot, "Warning");
		DialogPane warning = showingDialogPane(robot, "Warning");
		assertEquals("Shared Context could not be saved", warning.getHeaderText());
		Button acknowledge = (Button) warning.lookupButton(ButtonType.OK);
		fireControl(robot, acknowledge);
		waitForDialogHidden(robot, "Warning");

		// The transaction must have rolled back completely.
		assertTrue(contexts.findByBooklet(booklet).isEmpty());
		assertEquals(SharedContextStatus.NONE,
				sources.findByBookletAndCode(booklet, "75").orElseThrow().getSharedContextStatus());
		assertFalse(questions.findById(partA.getId()).orElseThrow().hasSharedContext());
		assertFalse(questions.findById(partB.getId()).orElseThrow().hasSharedContext());

		// The user must still have the accepted region and
		// an active correction workspace after the error.
		assertTrue(questionCapturePane().isCapturingSharedContext());
		assertEquals("Content parts: 1", lookup(robot, "#shared-context-region-count", Label.class).getText());
		assertEquals("Save and Link Context", lookup(robot, "#save-shared-context", Button.class).getText());

		// Remove the simulated database failure and retry
		// without capturing the PDF rectangle again.
		try (Connection connection = database.openConnection(); Statement statement = connection.createStatement()) {
			statement.execute("DROP TRIGGER reject_context_correction");
		}
		fireControlLater(robot, "#save-shared-context");
		waitForDialogShowing(robot, "Search Questions");
		List<SharedQuestionContext> savedContexts = contexts.findByBooklet(booklet);
		assertEquals(1, savedContexts.size());
		SharedQuestionContext saved = savedContexts.getFirst();
		assertEquals(1, saved.getRegions().size());
		Question reloadedA = questions.findById(partA.getId()).orElseThrow();
		Question reloadedB = questions.findById(partB.getId()).orElseThrow();
		assertEquals(saved.getId(), reloadedA.getSharedContext().getId());
		assertEquals(saved.getId(), reloadedB.getSharedContext().getId());
		assertEquals(SharedContextStatus.PRESENT, reloadedA.getSourceQuestion().getSharedContextStatus());
		assertEquals(partA.getId(), reloadedA.getId());
		assertEquals(partB.getId(), reloadedB.getId());
		closeDialog(robot, "Search Questions");
	}

	@Test
	void independentMcqAllowsQuestionCodeEntryAfterSharedContextCapture(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot, "Chemistry", "QCAA", 2024, "External Assessment", "Paper 1 MCQ",
				ExamBookletQuestionFormat.MULTIPLE_CHOICE);
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteQuestionRepository repository = new SqliteQuestionRepository(database);
		SqliteQuestionCaptureService captureService = new SqliteQuestionCaptureService(database);
		ExamBooklet booklet = examMetadataPane().getBooklet();
		assertNotNull(booklet);
		TextField questionCode = lookup(robot, "#question-code", TextField.class);
		CheckBox sharedContext = lookup(robot, "#first-region-shared-context", CheckBox.class);
		Button addRegion = lookup(robot, "#add-question-region", Button.class);
		Button save = lookup(robot, "#save-question", Button.class);
		Label contentCount = lookup(robot, "#question-region-count", Label.class);
		assertEquals("", questionCode.getText());
		assertFalse(questionCode.isDisabled());
		assertTrue(sharedContext.isVisible());
		assertFalse(sharedContext.isSelected());

		// Reproduce the reported workflow: draw the region before
		// entering a Question number or selecting Shared Context.
		dragRegionOnDisplayedPage(robot);
		fireControl(robot, sharedContext);
		assertTrue(sharedContext.isSelected());
		assertTrue(questionCapturePane().isCapturingSharedContext());
		assertEquals("Add Context", addRegion.getText());
		assertFalse(addRegion.isDisabled());
		fireControl(robot, addRegion);
		assertFalse(questionCapturePane().isCapturingSharedContext());
		assertEquals("Content parts: 0", contentCount.getText());

		// Accepting independent MCQ Shared Context must not lock
		// the Question number, even when no number has been entered.
		assertFalse(questionCode.isDisabled());
		assertEquals("", questionCode.getText());
		assertTrue(save.isDisabled());

		// Enter and correct the number after accepting Shared Context.
		robot.interact(() -> questionCode.setText("4"));
		assertFalse(questionCode.isDisabled());
		robot.interact(() -> questionCode.setText("5"));
		assertEquals("5", questionCode.getText());
		assertFalse(questionCode.isDisabled());
		assertTrue(sharedContext.isSelected());

		// Capture the Question-specific body separately.
		dragRegionOnDisplayedPage(robot);
		assertEquals("Add Region", addRegion.getText());
		fireControl(robot, addRegion);
		assertEquals("Content parts: 1", contentCount.getText());
		assertFalse(questionCode.isDisabled());
		assertFalse(save.isDisabled());
		fireControl(robot, save);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> repository.findAll().stream().anyMatch(question -> "5".equals(question.getQuestionCode())));
		WaitForAsyncUtils.waitForFxEvents();
		Question restored = repository.findAll().stream().filter(question -> "5".equals(question.getQuestionCode()))
				.findFirst().orElseThrow();

		// The independent MCQ retains its Shared Context without
		// acquiring a multipart SourceQuestion relationship.
		assertFalse(restored.hasSourceQuestion());
		assertTrue(restored.hasSharedContext());
		assertEquals(1, restored.getSharedContext().getRegions().size());
		assertEquals(1, restored.getRegions().size());

		// The captured context remains available for continuation
		// to the next MCQ.
		assertEquals(restored.getSharedContext().getId(),
				captureService.findPendingMcqSharedContext(booklet).orElseThrow().getId());
	}

	@Test
	void independentMcqsAutomaticallyReuseAndMayExtendSharedContext(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot, "Chemistry", "QCAA", 2024, "External Assessment", "Paper 1 MCQ",
				ExamBookletQuestionFormat.MULTIPLE_CHOICE);
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteQuestionRepository repository = new SqliteQuestionRepository(database);
		SqliteQuestionCaptureService captureService = new SqliteQuestionCaptureService(database);
		ExamBooklet booklet = examMetadataPane().getBooklet();
		assertNotNull(booklet);
		RadioButton multipleChoice = lookup(robot, "#question-response-type-multiple-choice", RadioButton.class);
		CheckBox sharedContext = lookup(robot, "#first-region-shared-context", CheckBox.class);
		TextField questionCode = lookup(robot, "#question-code", TextField.class);
		Button addRegion = lookup(robot, "#add-question-region", Button.class);

		// An MCQ-only booklet knows the response type before a Question number is
		// entered, so the continuation control must already be available.
		assertTrue(multipleChoice.isSelected());
		assertTrue(sharedContext.isVisible());
		assertEquals("Shared context with next question", sharedContext.getText());
		assertFalse(sharedContext.isSelected());
		robot.interact(() -> questionCode.setText("5"));
		fireControl(robot, sharedContext);
		assertTrue(sharedContext.isSelected());
		assertTrue(questionCapturePane().isCapturingSharedContext());

		// Question 5 creates the context exactly once. The first rectangle is context
		// rather
		// than an ordinary Question region.
		dragRegionOnDisplayedPage(robot);
		assertEquals("Add Context", addRegion.getText());
		fireControl(robot, addRegion);
		assertFalse(questionCapturePane().isCapturingSharedContext());
		assertEquals("Content parts: 0", lookup(robot, "#question-region-count", Label.class).getText());
		dragRegionOnDisplayedPage(robot);
		fireControl(robot, addRegion);
		fireControl(robot, "#save-question");
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> repository.findAll().stream().anyMatch(question -> "5".equals(question.getQuestionCode())));
		WaitForAsyncUtils.waitForFxEvents();
		Question questionFive = repository.findAll().stream().filter(question -> "5".equals(question.getQuestionCode()))
				.findFirst().orElseThrow();
		assertFalse(questionFive.hasSourceQuestion());
		assertTrue(questionFive.hasSharedContext());
		assertTrue(questionFive.getSharedContext().getLabel().startsWith("CTX-"));
		long contextId = questionFive.getSharedContext().getId();
		assertEquals(contextId, captureService.findPendingMcqSharedContext(booklet).orElseThrow().getId());

		// Question 6 receives Question 5's context automatically. Its unchecked
		// checkbox means that
		// the context stops after Question 6 unless the teacher explicitly extends it.
		selectFirst(robot, "#curriculum-unit");
		selectFirst(robot, "#curriculum-topic");
		selectFirstFinalClassification(robot);
		robot.interact(() -> questionCode.setText("6"));
		assertTrue(sharedContext.isVisible());
		assertFalse(sharedContext.isSelected());
		assertTrue(lookup(robot, "#shared-context-status", Label.class).getText()
				.contains("Using shared context from the previous question"));

		// Extend the existing context to Question 7. This must not start another
		// context
		// capture because Question 6 already inherited the stored one.
		fireControl(robot, sharedContext);
		assertTrue(sharedContext.isSelected());
		assertFalse(questionCapturePane().isCapturingSharedContext());
		dragRegionOnDisplayedPage(robot);
		assertEquals("Add Region", addRegion.getText());
		fireControl(robot, addRegion);
		fireControl(robot, "#save-question");
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> repository.findAll().stream().anyMatch(question -> "6".equals(question.getQuestionCode())));
		WaitForAsyncUtils.waitForFxEvents();
		Question questionSix = repository.findAll().stream().filter(question -> "6".equals(question.getQuestionCode()))
				.findFirst().orElseThrow();
		assertFalse(questionSix.hasSourceQuestion());
		assertTrue(questionSix.hasSharedContext());
		assertEquals(contextId, questionSix.getSharedContext().getId());
		assertEquals(contextId, captureService.findPendingMcqSharedContext(booklet).orElseThrow().getId());

		// Question 7 again inherits automatically. Leaving its checkbox unchecked
		// consumes the
		// persisted continuation after Question 7 is saved.
		selectFirst(robot, "#curriculum-unit");
		selectFirst(robot, "#curriculum-topic");
		selectFirstFinalClassification(robot);
		robot.interact(() -> questionCode.setText("7"));
		assertFalse(sharedContext.isSelected());
		assertTrue(lookup(robot, "#shared-context-status", Label.class).getText()
				.contains("Using shared context from the previous question"));
		dragRegionOnDisplayedPage(robot);
		fireControl(robot, addRegion);
		fireControl(robot, "#save-question");
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> repository.findAll().stream().anyMatch(question -> "7".equals(question.getQuestionCode())));
		WaitForAsyncUtils.waitForFxEvents();
		Question questionSeven = repository.findAll().stream()
				.filter(question -> "7".equals(question.getQuestionCode())).findFirst().orElseThrow();
		assertFalse(questionSeven.hasSourceQuestion());
		assertTrue(questionSeven.hasSharedContext());
		assertEquals(contextId, questionSeven.getSharedContext().getId());
		assertTrue(captureService.findPendingMcqSharedContext(booklet).isEmpty());
	}

	@Test
	void metadataSharedContextConversionMayKeepConvertedQuestionRegions(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet booklet = examMetadataPane().getBooklet();
		CurriculumSelectionModel model = field(application, "curriculumSelectionModel", CurriculumSelectionModel.class);
		CurriculumNode classification = model.getClassification();
		assertNotNull(booklet);
		assertNotNull(classification);
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteQuestionRepository questionRepository = new SqliteQuestionRepository(database);
		SqliteSharedQuestionContextRepository contextRepository = new SqliteSharedQuestionContextRepository(database);
		SharedQuestionContext context = contextRepository.save(booklet, "Q62 introductory material",
				List.of(new SharedQuestionContextRegion(1, 0.10, 0.10, 0.80, 0.20)));
		Question question = questionRepository.save(booklet, "62", "", 2,
				List.of(new QuestionRegion(booklet, 1, 0.10, 0.40, 0.80, 0.30)), classification, true, null, context);
		assertTrue(question.isSharedContextCaptureRequired());
		assertTrue(question.hasSharedContext());
		assertEquals(1, question.getRegions().size());

		// Open Search through the real modal application workflow.
		Platform.runLater(() -> {
			try {
				invoke(application, "showQuestionSearch", new Class<?>[] { Stage.class, ApplicationConfig.class },
						primaryStage, applicationConfig);
			} catch (Exception exception) {
				throw new RuntimeException(exception);
			}
		});
		waitForDialogShowing(robot, "Search Questions");

		// Select the persisted Question in the currently showing Search dialog.
		selectSearchResult(robot, question.getId());

		// Edit Metadata must be fired from the currently showing Search dialog. Earlier
		// hidden Search dialogs retain their controls during the complete test class.
		fireControlLaterInShowingDialog(robot, "Search Questions", "#question-search-edit-metadata");
		waitForDialogShowing(robot, "Edit Question Metadata");
		CheckBox sharedContext = lookupInShowingDialog(robot, "Edit Question Metadata",
				"#legacy-metadata-shared-context-required", CheckBox.class);
		assertTrue(sharedContext.isSelected());
		robot.interact(() -> sharedContext.setSelected(false));

		// Saving metadata commits the conversion and then opens the follow-up
		// Question Shared Context Converted dialog synchronously. Fire the Save control
		// belonging to the currently showing metadata dialog.
		fireControlLaterInShowingDialog(robot, "Edit Question Metadata", "#legacy-metadata-save");

		// Do not inspect SQLite until the scheduled save has actually reached the
		// conversion-decision dialog.
		waitForDialogShowing(robot, "Question Shared Context Converted");
		Question converted = questionRepository.findById(question.getId()).orElseThrow();
		assertFalse(converted.isSharedContextCaptureRequired());
		assertFalse(converted.hasSharedContext());
		assertEquals(2, converted.getRegions().size());
		assertEquals(0.10, converted.getRegions().get(0).y(), 0.000001);
		assertEquals(0.40, converted.getRegions().get(1).y(), 0.000001);
		assertTrue(contextRepository.findByBooklet(booklet).isEmpty());

		// Retain the safely converted ordinary Question regions.
		fireDialogButton(robot, "Keep converted regions");

		// Keeping the converted regions returns directly to Dashboard-backed Search.
		// Capture is detached completely, so its Cancel control is absent rather than
		// merely invisible.
		waitForDialogShowing(robot, "Search Questions");
		assertTrue(robot.lookup("#corpus-dashboard-home").tryQuery().isPresent());
		assertTrue(robot.lookup("#cancel-question-edit").tryQuery().isEmpty());
		Question retained = questionRepository.findById(question.getId()).orElseThrow();
		assertEquals(2, retained.getRegions().size());
		assertFalse(retained.hasSharedContext());

		// Close the actual showing Search dialog so its nested event loop unwinds.
		closeDialog(robot, "Search Questions");
	}

	@Test
	void metadataSharedContextConversionMayStartSafeCompleteQuestionRecapture(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet booklet = examMetadataPane().getBooklet();
		CurriculumSelectionModel model = field(application, "curriculumSelectionModel", CurriculumSelectionModel.class);
		CurriculumNode classification = model.getClassification();
		assertNotNull(booklet);
		assertNotNull(classification);
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteQuestionRepository questionRepository = new SqliteQuestionRepository(database);
		SqliteSharedQuestionContextRepository contextRepository = new SqliteSharedQuestionContextRepository(database);
		SharedQuestionContext context = contextRepository.save(booklet, "Q63 introductory material",
				List.of(new SharedQuestionContextRegion(1, 0.10, 0.10, 0.80, 0.20)));
		Question question = questionRepository.save(booklet, "63", "", 2,
				List.of(new QuestionRegion(booklet, 1, 0.10, 0.40, 0.80, 0.30)), classification, true, null, context);

		// Open Search Questions through the real application workflow.
		Platform.runLater(() -> {
			try {
				invoke(application, "showQuestionSearch", new Class<?>[] { Stage.class, ApplicationConfig.class },
						primaryStage, applicationConfig);
			} catch (Exception exception) {
				throw new RuntimeException(exception);
			}
		});

		// Select the Search UI result by its wrapped persistent Question identity.
		selectSearchResult(robot, question.getId());

		// Both actions belong to nested reusable dialogs. Scope each lookup to the
		// dialog that is actually showing so retained controls cannot receive it.
		fireControlLaterInShowingDialog(robot, "Search Questions", "#question-search-edit-metadata");
		waitForDialogShowing(robot, "Edit Question Metadata");
		CheckBox sharedContext = lookupInShowingDialog(robot, "Edit Question Metadata",
				"#legacy-metadata-shared-context-required", CheckBox.class);
		assertTrue(sharedContext.isSelected());
		robot.interact(() -> sharedContext.setSelected(false));
		fireControlLaterInShowingDialog(robot, "Edit Question Metadata", "#legacy-metadata-save");

		// Wait for the actual modal conversion decision rather than locating a
		// particular button node in the scene graph.
		waitForDialogShowing(robot, "Question Shared Context Converted");

		// Conversion has already committed before recapture is offered.
		Question converted = questionRepository.findById(question.getId()).orElseThrow();
		assertFalse(converted.isSharedContextCaptureRequired());
		assertFalse(converted.hasSharedContext());
		assertEquals(2, converted.getRegions().size());
		assertTrue(contextRepository.findByBooklet(booklet).isEmpty());
		fireDialogButton(robot, "Recapture complete question");
		WaitForAsyncUtils.waitForFxEvents();

		// Search is no longer active. Question Capture is now editing the existing
		// question, but its transient replacement region list is empty.
		assertFalse(robot.lookup("#question-search-results").tryQuery().isPresent());
		assertTrue(lookup(robot, "#cancel-question-edit", Button.class).isVisible());
		assertEquals("63", lookup(robot, "#question-code", TextField.class).getText());
		assertEquals("2", lookup(robot, "#question-marks", TextField.class).getText());
		assertEquals("Content parts: 0", lookup(robot, "#question-region-count", Label.class).getText());
		assertTrue(lookup(robot, "#save-question", Button.class).isDisable());

		// Starting recapture has not deleted the safely converted regions.
		Question duringRecapture = questionRepository.findById(question.getId()).orElseThrow();
		assertEquals(2, duringRecapture.getRegions().size());

		// Cancelling recapture must preserve that safe converted state and resume
		// Search Questions.
		// Cancelling recapture invokes the completion callback, which immediately
		// reopens the modal Search dialog.
		fireControlLater(robot, "#cancel-question-edit");
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> robot.lookup("#question-search-results").tryQuery().isPresent());
		Question afterCancel = questionRepository.findById(question.getId()).orElseThrow();
		assertEquals(2, afterCancel.getRegions().size());
		assertFalse(afterCancel.hasSharedContext());
		assertFalse(afterCancel.isSharedContextCaptureRequired());
		fireDialogButton(robot, "Close");
		WaitForAsyncUtils.waitForFxEvents();
	}

	@Test
	void multipartQuestionAutomaticallyCreatesSourceQuestion(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		Question saved = captureQuestion(robot, "24a");
		Question restored = new SqliteQuestionRepository(new SqliteDatabase(databasePath)).findById(saved.getId())
				.orElseThrow();
		assertTrue(restored.hasSourceQuestion());
		assertEquals("24", restored.getSourceQuestion().getSourceQuestionCode());
	}

	@Test
	void multipartQuestionWithoutSharedContextRecordsNone(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		TextField questionCode = lookup(robot, "#question-code", TextField.class);
		TextField marks = lookup(robot, "#question-marks", TextField.class);
		CheckBox sharedContext = lookup(robot, "#first-region-shared-context", CheckBox.class);
		SqliteQuestionRepository repository = new SqliteQuestionRepository(new SqliteDatabase(databasePath));
		robot.clickOn(questionCode).write("25a");
		robot.clickOn(marks).write("1");
		assertTrue(sharedContext.isVisible());
		assertFalse(sharedContext.isSelected());
		dragRegionOnDisplayedPage(robot);
		fireControl(robot, "#add-question-region");
		fireControl(robot, "#save-question");
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> repository.findAll().stream().anyMatch(question -> "25a".equals(question.getQuestionCode())));
		Question restored = repository.findAll().stream().filter(question -> "25a".equals(question.getQuestionCode()))
				.findFirst().orElseThrow();
		assertTrue(restored.hasSourceQuestion());
		assertEquals(SharedContextStatus.NONE, restored.getSourceQuestion().getSharedContextStatus());
		assertFalse(restored.hasSharedContext());

		// Prepare the next sequential part.
		selectFirst(robot, "#curriculum-unit");
		selectFirst(robot, "#curriculum-topic");
		selectFirstFinalClassification(robot);
		robot.interact(() -> {
			questionCode.setText("25b");
			marks.setText("1");
		});
		WaitForAsyncUtils.waitForFxEvents();

		// SourceQuestion 25 has already recorded NONE. Do not ask the teacher the
		// Shared Context question again for 25b.
		assertFalse(sharedContext.isVisible());
		assertFalse(sharedContext.isManaged());
		assertFalse(questionCapturePane().isCapturingSharedContext());
		dragRegionOnDisplayedPage(robot);
		fireControl(robot, "#add-question-region");
		fireControl(robot, "#save-question");
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> repository.findAll().stream().anyMatch(question -> "25b".equals(question.getQuestionCode())));
		Question secondPart = repository.findAll().stream().filter(question -> "25b".equals(question.getQuestionCode()))
				.findFirst().orElseThrow();
		assertTrue(secondPart.hasSourceQuestion());
		assertEquals(restored.getSourceQuestion().getId(), secondPart.getSourceQuestion().getId());
		assertEquals(SharedContextStatus.NONE, secondPart.getSourceQuestion().getSharedContextStatus());
		assertFalse(secondPart.hasSharedContext());
	}

	@Test
	void pendingMcqContextAppearsOnlyForImmediateSuccessor(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot, "Chemistry", "QCAA", 2024, "External Assessment", "Paper 1 MCQ",
				ExamBookletQuestionFormat.MULTIPLE_CHOICE);
		ExamBooklet booklet = examMetadataPane().getBooklet();
		CurriculumNode classification = field(application, "curriculumSelectionModel", CurriculumSelectionModel.class)
				.getClassification();
		assertNotNull(booklet);
		assertNotNull(classification);
		SqliteQuestionCaptureService service = new SqliteQuestionCaptureService(new SqliteDatabase(databasePath));
		service.save(new SqliteQuestionCaptureService.Request(SqliteQuestionCaptureService.Operation.NEW, booklet, null,
				"5", 1, List.of(new QuestionRegion(booklet, 1, 0.10, 0.30, 0.70, 0.12)), classification,
				QuestionResponseType.MULTIPLE_CHOICE, null, new SqliteQuestionCaptureService.PendingSharedContext(
						"CTX-5", List.of(new SharedQuestionContextRegion(1, 0.10, 0.10, 0.80, 0.15))),
				true));
		TextField questionCode = lookup(robot, "#question-code", TextField.class);
		Label contextStatus = lookup(robot, "#shared-context-status", Label.class);

		// Question 7 is not Question 5's immediate successor, so the pending context
		// must remain
		// invisible and unapplied.
		robot.interact(() -> questionCode.setText("7"));
		WaitForAsyncUtils.waitForFxEvents();
		assertFalse(contextStatus.isVisible());

		// The pending continuation is still waiting. Entering Question 6 now exposes
		// the
		// inherited context immediately.
		robot.interact(questionCode::clear);
		robot.interact(() -> questionCode.setText("6"));
		WaitForAsyncUtils.waitForFxEvents();
		assertTrue(contextStatus.isVisible());
		assertTrue(contextStatus.getText().contains("Using shared context from the previous question"));
	}

	@Test
	void replacingExamPdfInvalidatesBothAcceptedPreviewCaches(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		QuestionCapturePane pane = questionCapturePane();
		TextField code = lookup(robot, "#question-code", TextField.class);
		TextField marks = lookup(robot, "#question-marks", TextField.class);
		CheckBox sharedContext = lookup(robot, "#first-region-shared-context", CheckBox.class);
		VBox previews = field(pane, "regionPreviewBox", VBox.class);
		Path csv = Files.createTempDirectory("question-preview-source-").resolve("performance.csv");
		robot.interact(() -> {
			code.setText("87a");
			marks.setText("2");
			pane.setPerformanceRecorder(new PerformanceRecorder(true, csv));
		});
		fireControl(robot, sharedContext);
		robot.interact(() -> pane.acceptSharedContextSelection(
				new PdfWorkspacePane.RegionSelection(PdfWorkspacePane.DocumentMode.EXAM, 1, 0.10, 0.10, 0.20, 0.15)));
		fireControl(robot, "#add-question-region");
		robot.interact(() -> pane.acceptSelection(
				new PdfWorkspacePane.RegionSelection(PdfWorkspacePane.DocumentMode.EXAM, 1, 0.40, 0.20, 0.20, 0.15)));
		fireControl(robot, "#add-question-region");
		assertEquals(2, previews.getChildren().size());
		assertEquals(1L, countSuccessfulSharedPreviewExtracts(csv, "capture.question.shared-context.extract"));
		assertEquals(1L, countSuccessfulSharedPreviewExtracts(csv, "capture.question.region.extract"));
		Node originalContext = previews.getChildren().get(0);
		Node originalContent = previews.getChildren().get(1);
		ImageView originalContextImage = (ImageView) originalContext.lookup("#question-shared-context-image-0");
		ImageView originalContentImage = (ImageView) ((VBox) originalContent).getChildren().get(1);
		double originalContextWidth = originalContextImage.getImage().getWidth();
		double originalContentWidth = originalContentImage.getImage().getWidth();

		// A different page size makes use of stale source imagery observable.
		// Keep two pages so the replacement remains a valid Exam PDF fixture.
		Path replacement = Files.createTempFile("replacement-exam-preview-", ".pdf");
		try (PDDocument document = new PDDocument()) {
			document.addPage(new PDPage(new PDRectangle(300, 900)));
			document.addPage(new PDPage(new PDRectangle(300, 900)));
			document.save(replacement.toFile());
		}

		// Deliberately replace only the PDF workspace session, keeping the pending
		// region geometry unchanged to exercise the cache's session-identity guard.
		// Normal application replacement also clears pending Question capture.
		robot.interact(() -> pdfWorkspace().openExamPdf(replacement));

		// First exercise the Shared Context-only refresh path.
		WaitForAsyncUtils.asyncFx(() -> invoke(pane, "refreshSharedContextPreview", new Class<?>[0])).get();
		assertEquals(2L, countSuccessfulSharedPreviewExtracts(csv, "capture.question.shared-context.extract"));
		assertEquals(1L, countSuccessfulSharedPreviewExtracts(csv, "capture.question.region.extract"));
		Node replacedContext = previews.getChildren().getFirst();
		assertNotSame(originalContext, replacedContext);

		// Then exercise the full refresh path. The already refreshed Shared Context
		// remains reusable; the old ordinary-content cache must be invalidated.
		WaitForAsyncUtils.asyncFx(() -> invoke(pane, "refreshRegionPreviews", new Class<?>[0])).get();
		assertEquals(2, previews.getChildren().size());
		Node replacedContent = previews.getChildren().get(1);
		ImageView replacedContextImage = (ImageView) previews.getChildren().getFirst()
				.lookup("#question-shared-context-image-0");
		ImageView replacedContentImage = (ImageView) ((VBox) replacedContent).getChildren().get(1);
		assertSame(replacedContext, previews.getChildren().getFirst());
		assertNotSame(originalContent, replacedContent);
		assertNotSame(originalContextImage.getImage(), replacedContextImage.getImage());
		assertNotSame(originalContentImage.getImage(), replacedContentImage.getImage());
		assertNotEquals(originalContextWidth, replacedContextImage.getImage().getWidth(),
				"Shared Context must use the replacement PDF's page dimensions");
		assertNotEquals(originalContentWidth, replacedContentImage.getImage().getWidth(),
				"Ordinary Question content must use the replacement PDF's page dimensions");
		assertEquals(2L, countSuccessfulSharedPreviewExtracts(csv, "capture.question.shared-context.extract"));
		assertEquals(2L, countSuccessfulSharedPreviewExtracts(csv, "capture.question.region.extract"));

		// Repeat both refreshes. Neither may extract again for this session.
		WaitForAsyncUtils.asyncFx(() -> invoke(pane, "refreshSharedContextPreview", new Class<?>[0])).get();
		WaitForAsyncUtils.asyncFx(() -> invoke(pane, "refreshRegionPreviews", new Class<?>[0])).get();
		assertEquals(2L, countSuccessfulSharedPreviewExtracts(csv, "capture.question.shared-context.extract"));
		assertEquals(2L, countSuccessfulSharedPreviewExtracts(csv, "capture.question.region.extract"));

		// Application source replacement discards unsaved Question content; check
		// that the same public clear API releases both internal preview caches.
		robot.interact(pane::clearForNewPdf);
		assertTrue(previews.getChildren().isEmpty());
		assertNull(field(pane, "sharedContextPreviewNode", VBox.class));
		assertTrue(field(pane, "contentPreviewNodes", IdentityHashMap.class).isEmpty());
	}

	@Test
	void retroactiveSharedContextReuseFromSearch(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet booklet = examMetadataPane().getBooklet();
		CurriculumNode classification = field(application, "curriculumSelectionModel", CurriculumSelectionModel.class)
				.getClassification();
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteQuestionRepository questions = new SqliteQuestionRepository(database);
		SqliteSourceQuestionRepository sources = new SqliteSourceQuestionRepository(database);
		SqliteSharedQuestionContextRepository contexts = new SqliteSharedQuestionContextRepository(database);
		SourceQuestion source = sources.save(booklet, "73");
		source = sources.updateSharedContextStatus(source, SharedContextStatus.NONE);
		Question partA = questions.save(booklet, "73a", "", 2,
				List.of(new QuestionRegion(booklet, 1, 0.10, 0.30, 0.70, 0.10)), classification, false, source, null);
		Question partB = questions.save(booklet, "73b", "", 3,
				List.of(new QuestionRegion(booklet, 1, 0.10, 0.50, 0.70, 0.10)), classification, false, source, null);
		Question partC = questions.save(booklet, "73c", "", 4,
				List.of(new QuestionRegion(booklet, 2, 0.10, 0.30, 0.70, 0.10)), classification, false, source, null);
		SharedQuestionContext existing = contexts.save(booklet, "Existing Question 73 context",
				List.of(new SharedQuestionContextRegion(1, 0.10, 0.10, 0.70, 0.15)));
		Platform.runLater(() -> {
			try {
				invoke(application, "showQuestionSearch", new Class<?>[] { Stage.class, ApplicationConfig.class },
						primaryStage, applicationConfig);
			} catch (Exception exception) {
				throw new RuntimeException(exception);
			}
		});
		waitForDialogShowing(robot, "Search Questions");
		selectSearchResult(robot, partB.getId());
		Button edit = lookupInShowingDialog(robot, "Search Questions", "#question-search-recapture-shared-context",
				Button.class);
		assertFalse(edit.isDisabled());
		fireControlLater(edit);
		waitForDialogShowing(robot, "Correct Shared Context");

		// Review identifies all three persisted parts.
		VBox affectedParts = lookupInShowingDialog(robot, "Correct Shared Context", "#shared-context-correction-parts",
				VBox.class);
		assertEquals(3, affectedParts.getChildren().size());

		// Cancel must leave both the source decision and
		// every Question relationship untouched.
		Button cancel = (Button) showingDialogPane(robot, "Correct Shared Context").lookupButton(ButtonType.CANCEL);
		fireControlLater(cancel);
		waitForDialogShowing(robot, "Search Questions");
		assertEquals(SharedContextStatus.NONE,
				sources.findByBookletAndCode(booklet, "73").orElseThrow().getSharedContextStatus());
		assertFalse(questions.findById(partA.getId()).orElseThrow().hasSharedContext());
		assertFalse(questions.findById(partB.getId()).orElseThrow().hasSharedContext());
		assertFalse(questions.findById(partC.getId()).orElseThrow().hasSharedContext());

		// Reopen correction and explicitly select reuse.
		selectSearchResult(robot, partC.getId());
		edit = lookupInShowingDialog(robot, "Search Questions", "#question-search-recapture-shared-context",
				Button.class);
		fireControlLater(edit);
		waitForDialogShowing(robot, "Correct Shared Context");
		RadioButton reuse = lookupInShowingDialog(robot, "Correct Shared Context", "#shared-context-correction-reuse",
				RadioButton.class);
		@SuppressWarnings("unchecked")
		ComboBox<SharedQuestionContext> contextBox = lookupInShowingDialog(robot, "Correct Shared Context",
				"#shared-context-correction-existing-context", ComboBox.class);
		robot.interact(() -> {
			reuse.fire();
			contextBox.setValue(existing);
		});
		Button confirm = lookupInShowingDialog(robot, "Correct Shared Context", "#shared-context-correction-continue",
				Button.class);
		assertFalse(confirm.isDisabled());
		fireControlLater(confirm);

		// Persistence completes before Search is reopened.
		waitForDialogShowing(robot, "Search Questions");
		for (Question original : List.of(partA, partB, partC)) {
			Question reloaded = questions.findById(original.getId()).orElseThrow();
			assertEquals(original.getId(), reloaded.getId());
			assertEquals(original.getMarks(), reloaded.getMarks());
			assertEquals(existing.getId(), reloaded.getSharedContext().getId());
			assertEquals(source.getId(), reloaded.getSourceQuestion().getId());
			assertEquals(SharedContextStatus.PRESENT, reloaded.getSourceQuestion().getSharedContextStatus());
		}

		// Reuse must not create another context.
		assertEquals(1, contexts.findByBooklet(booklet).size());
		closeDialog(robot, "Search Questions");
	}

	@Test
	void searchSplitQuestionCapturesOneSharedSharedContextForAllParts(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		Question original = captureQuestion(robot, "67");
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteQuestionRepository repository = new SqliteQuestionRepository(database);
		SqliteSharedQuestionContextRepository contextRepository = new SqliteSharedQuestionContextRepository(database);

		// Enter the split workflow through Search rather than directly invoking the
		// capture pane.
		Platform.runLater(() -> {
			try {
				invoke(application, "showQuestionSearch", new Class<?>[] { Stage.class, ApplicationConfig.class },
						primaryStage, applicationConfig);
			} catch (Exception exception) {
				throw new RuntimeException(exception);
			}
		});

		// Search is a reusable Dialog, so retained controls from a hidden instance do
		// not prove that the modal Search window is actually showing.
		waitForDialogShowing(robot, "Search Questions");

		// Select the Search UI result by its wrapped persistent Question identity.
		selectSearchResult(robot, original.getId());
		fireControlLater(robot, "#question-search-split-question");
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> robot.lookup("#legacy-split-part-0-marks").tryQuery().isPresent());
		TextField partAMarks = lookup(robot, "#legacy-split-part-0-marks", TextField.class);
		TextField partBMarks = lookup(robot, "#legacy-split-part-1-marks", TextField.class);
		ComboBox<LegacyQuestionSplitDialog.SharedContextChoice> sharedContextChoice = comboBox(robot,
				"#legacy-split-shared-context-choice");
		Button continueButton = lookup(robot, "#legacy-split-continue", Button.class);
		robot.interact(() -> {
			partAMarks.setText("2");
			partBMarks.setText("3");
			sharedContextChoice.setValue(LegacyQuestionSplitDialog.SharedContextChoice.CAPTURE_NEW_SHARED_CONTEXT);
		});
		assertFalse(continueButton.isDisabled());
		fireControl(robot, continueButton);

		// Starting split capture hides Search. Check the actual Dialog window rather
		// than the reusable Dialog's retained result-list node.
		waitForDialogHidden(robot, "Search Questions");
		TextField questionCode = lookup(robot, "#question-code", TextField.class);
		Button save = lookup(robot, "#save-question", Button.class);
		assertEquals("67a", questionCode.getText());
		assertEquals("Next Part", save.getText());

		// The first PDF rectangle belongs to the shared context. Accepting it must not
		// create a Question region.
		dragRegionOnDisplayedPage(robot);
		assertEquals("Add Context", lookup(robot, "#add-question-region", Button.class).getText());
		fireControl(robot, "#add-question-region");
		assertEquals("Content parts: 0", lookup(robot, "#question-region-count", Label.class).getText());
		assertTrue(save.isDisabled());

		// The shared context is still transient. Nothing has been added to SQLite.
		assertTrue(contextRepository.findByBooklet(original.getBooklet()).isEmpty());
		assertEquals("67", repository.findById(original.getId()).orElseThrow().getQuestionCode());

		// Capture the actual 67a Question region.
		dragRegionOnDisplayedPage(robot);
		assertEquals("Add Region", lookup(robot, "#add-question-region", Button.class).getText());
		fireControl(robot, "#add-question-region");
		assertEquals("Content parts: 1", lookup(robot, "#question-region-count", Label.class).getText());
		assertFalse(save.isDisabled());
		fireControl(robot, save);
		WaitForAsyncUtils.waitForFxEvents();
		assertEquals("67b", questionCode.getText());
		assertEquals("Save Split", save.getText());

		// Completing 67a still must not persist either the split or its shared context.
		assertEquals(1, repository.findAll().size());
		assertTrue(contextRepository.findByBooklet(original.getBooklet()).isEmpty());

		// Capture the second Question part.
		dragRegionOnDisplayedPage(robot);
		fireControl(robot, "#add-question-region");
		assertFalse(save.isDisabled());
		fireControl(robot, save);

		// Successful split completion resumes the same modal Search Dialog. Wait for
		// its real Stage before inspecting the persisted split or attempting to close
		// it.
		waitForDialogShowing(robot, "Search Questions");
		List<Question> stored = repository.findAll();
		assertEquals(2, stored.size());
		Question partA = stored.stream().filter(question -> "67a".equals(question.getQuestionCode())).findFirst()
				.orElseThrow();
		Question partB = stored.stream().filter(question -> "67b".equals(question.getQuestionCode())).findFirst()
				.orElseThrow();
		assertTrue(partA.hasSourceQuestion());
		assertTrue(partB.hasSourceQuestion());
		assertEquals(partA.getSourceQuestion().getId(), partB.getSourceQuestion().getId());
		assertEquals("67", partA.getSourceQuestion().getSourceQuestionCode());
		assertEquals(SharedContextStatus.PRESENT, partA.getSourceQuestion().getSharedContextStatus());
		assertTrue(partA.hasSharedContext());
		assertTrue(partB.hasSharedContext());
		assertEquals(partA.getSharedContext().getId(), partB.getSharedContext().getId());
		assertEquals("Question 67 shared context", partA.getSharedContext().getLabel());
		assertEquals(1, partA.getSharedContext().getRegions().size());
		assertEquals(1, partA.getRegions().size());
		assertEquals(1, partB.getRegions().size());

		// Exactly one shared-context entity must have been created for the multipart
		// source Question.
		assertEquals(1, contextRepository.findByBooklet(original.getBooklet()).size());

		// Close the showing Search Dialog specifically; text lookup can match hidden
		// Close buttons retained by other reusable Dialog instances.
		closeDialog(robot, "Search Questions");
	}

	@SuppressWarnings("unchecked")
	@Test
	void searchSplitQuestionReusesExistingSharedSharedContext(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet booklet = examMetadataPane().getBooklet();
		CurriculumNode classification = field(application, "curriculumSelectionModel", CurriculumSelectionModel.class)
				.getClassification();
		assertNotNull(booklet);
		assertNotNull(classification);
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteQuestionRepository questionRepository = new SqliteQuestionRepository(database);
		SqliteSourceQuestionRepository sourceQuestionRepository = new SqliteSourceQuestionRepository(database);
		SqliteSharedQuestionContextRepository contextRepository = new SqliteSharedQuestionContextRepository(database);

		// The legacy single Question is the item that will be corrected into 68a and
		// 68b.
		Question original = questionRepository.save(booklet, "68", "", 5,
				List.of(new QuestionRegion(booklet, 1, 0.10, 0.30, 0.80, 0.30)), classification, true, null, null,
				QuestionResponseType.WRITTEN_RESPONSE);

		// An existing correct sibling establishes the SourceQuestion and shared
		// context that the split workflow must reuse.
		SourceQuestion sourceQuestion = sourceQuestionRepository.save(booklet, "68");
		sourceQuestion = sourceQuestionRepository.updateSharedContextStatus(sourceQuestion,
				SharedContextStatus.PRESENT);
		SharedQuestionContext existingContext = contextRepository.save(booklet, "Question 68 shared context",
				List.of(new SharedQuestionContextRegion(1, 0.10, 0.10, 0.80, 0.15)));
		Question existingPartC = questionRepository.save(booklet, "68c", "", 1,
				List.of(new QuestionRegion(booklet, 2, 0.10, 0.60, 0.80, 0.15)), classification, false, sourceQuestion,
				existingContext, QuestionResponseType.WRITTEN_RESPONSE);
		Platform.runLater(() -> {
			try {
				invoke(application, "showQuestionSearch", new Class<?>[] { Stage.class, ApplicationConfig.class },
						primaryStage, applicationConfig);
			} catch (Exception exception) {
				throw new RuntimeException(exception);
			}
		});
		waitForDialogShowing(robot, "Search Questions");

		// Selection and its action must both belong to the currently showing Search
		// dialog. Hidden Search dialogs from earlier workflows retain identical IDs.
		selectSearchResult(robot, original.getId());
		Button splitButton = lookupInShowingDialog(robot, "Search Questions", "#question-search-split-question",
				Button.class);
		assertFalse(splitButton.isDisabled());

		// Split opens another modal dialog synchronously, so leave the test thread
		// available to operate that new DialogPane.
		fireControlLater(splitButton);
		waitForDialogShowing(robot, "Split Question");
		ComboBox<LegacyQuestionSplitDialog.SharedContextChoice> sharedContextChoice = lookupInShowingDialog(robot,
				"Split Question", "#legacy-split-shared-context-choice", ComboBox.class);

		// Reuse is available because an established SourceQuestion already uses the
		// persisted shared context.
		assertTrue(sharedContextChoice.getItems()
				.contains(LegacyQuestionSplitDialog.SharedContextChoice.REUSE_EXISTING_SHARED_CONTEXT));
		TextField partAMarks = lookupInShowingDialog(robot, "Split Question", "#legacy-split-part-0-marks",
				TextField.class);
		TextField partBMarks = lookupInShowingDialog(robot, "Split Question", "#legacy-split-part-1-marks",
				TextField.class);
		robot.interact(() -> {
			partAMarks.setText("2");
			partBMarks.setText("3");
			sharedContextChoice.setValue(LegacyQuestionSplitDialog.SharedContextChoice.REUSE_EXISTING_SHARED_CONTEXT);
		});
		Button continueButton = lookupInShowingDialog(robot, "Split Question", "#legacy-split-continue", Button.class);
		assertFalse(continueButton.isDisabled());
		fireControl(robot, continueButton);
		TextField questionCode = lookup(robot, "#question-code", TextField.class);
		Button save = lookup(robot, "#save-question", Button.class);

		// Wait for the actual staged capture state rather than for retained Search
		// nodes to disappear.
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> "68a".equals(questionCode.getText()));
		assertEquals("Next Part", save.getText());
		assertEquals("Add Region", lookup(robot, "#add-question-region", Button.class).getText());

		// Capture and stage 68a.
		dragRegionOnDisplayedPage(robot);
		fireControl(robot, "#add-question-region");
		assertFalse(save.isDisabled());
		fireControl(robot, save);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> "68b".equals(questionCode.getText()));
		assertEquals("Save Split", save.getText());

		// Staging 68a must not persist the split or duplicate the shared context.
		assertEquals(1, contextRepository.findByBooklet(booklet).size());
		assertEquals("68", questionRepository.findById(original.getId()).orElseThrow().getQuestionCode());

		// Capture the final part and commit the complete split.
		dragRegionOnDisplayedPage(robot);
		fireControl(robot, "#add-question-region");
		assertFalse(save.isDisabled());
		fireControl(robot, save);

		// Successful split completion returns to the actual Search dialog.
		waitForDialogShowing(robot, "Search Questions");
		List<Question> storedQuestions = questionRepository.findAll();
		Question partA = storedQuestions.stream().filter(question -> "68a".equals(question.getQuestionCode()))
				.findFirst().orElseThrow();
		Question partB = storedQuestions.stream().filter(question -> "68b".equals(question.getQuestionCode()))
				.findFirst().orElseThrow();
		Question reloadedPartC = questionRepository.findById(existingPartC.getId()).orElseThrow();

		// All three Questions belong to the same SourceQuestion group.
		assertEquals(sourceQuestion.getId(), partA.getSourceQuestion().getId());
		assertEquals(sourceQuestion.getId(), partB.getSourceQuestion().getId());
		assertEquals(sourceQuestion.getId(), reloadedPartC.getSourceQuestion().getId());

		// Every member must reuse the exact existing shared context.
		assertEquals(existingContext.getId(), partA.getSharedContext().getId());
		assertEquals(existingContext.getId(), partB.getSharedContext().getId());
		assertEquals(existingContext.getId(), reloadedPartC.getSharedContext().getId());
		assertEquals(SharedContextStatus.PRESENT, partA.getSourceQuestion().getSharedContextStatus());

		// Reuse must not create a duplicate shared-context entity.
		assertEquals(1, contextRepository.findByBooklet(booklet).size());
		assertEquals(List.of("68a", "68b", "68c"),
				storedQuestions.stream().map(Question::getQuestionCode).sorted().toList());
		closeDialog(robot, "Search Questions");
	}

	@Test
	void sharedContextCropIsReusedWhileQuestionGrowsAcrossPages(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		QuestionCapturePane pane = questionCapturePane();
		TextField code = lookup(robot, "#question-code", TextField.class);
		TextField marks = lookup(robot, "#question-marks", TextField.class);
		CheckBox sharedContext = lookup(robot, "#first-region-shared-context", CheckBox.class);
		VBox previews = field(pane, "regionPreviewBox", VBox.class);
		Path csv = Files.createTempDirectory("question-shared-preview-count-").resolve("performance.csv");
		robot.interact(() -> {
			code.setText("86a");
			marks.setText("2");
			pane.setPerformanceRecorder(new PerformanceRecorder(true, csv));
		});

		// Accept one Shared Context region before any ordinary Question regions.
		fireControl(robot, sharedContext);
		robot.interact(() -> pane.acceptSharedContextSelection(
				new PdfWorkspacePane.RegionSelection(PdfWorkspacePane.DocumentMode.EXAM, 1, 0.10, 0.10, 0.20, 0.15)));
		fireControl(robot, "#add-question-region");
		assertEquals(1L, countSuccessfulSharedPreviewExtracts(csv, "capture.question.shared-context.extract"));
		assertEquals(0L, countSuccessfulSharedPreviewExtracts(csv, "capture.question.region.extract"));
		assertEquals(1, previews.getChildren().size());
		Node retainedContext = previews.getChildren().getFirst();
		ImageView retainedImage = (ImageView) retainedContext.lookup("#question-shared-context-image-0");
		assertNotNull(retainedImage);
		assertNotNull(retainedImage.getImage());
		for (int index = 0; index < 8; index++) {
			int page = index % 2 + 1;
			double x = 0.04 + index * 0.10;

			// Both pages are exercised using the existing two-page fixture.
			robot.interact(() -> pdfWorkspace().showPage(PdfWorkspacePane.DocumentMode.EXAM, page));
			robot.interact(
					() -> pane.acceptSelection(new PdfWorkspacePane.RegionSelection(PdfWorkspacePane.DocumentMode.EXAM,
							page, x, 0.12, 0.08, 0.18)));
			fireControl(robot, "#add-question-region");
			int accepted = index + 1;
			assertSame(retainedContext, previews.getChildren().getFirst(),
					"Ordinary content must not rebuild the preceding Shared Context");
			assertSame(retainedImage, previews.getChildren().getFirst().lookup("#question-shared-context-image-0"));
			assertEquals(accepted + 1, previews.getChildren().size());
			if (accepted == 1 || accepted == 2 || accepted == 4 || accepted == 8) {
				assertEquals(accepted, countSuccessfulSharedPreviewExtracts(csv, "capture.question.region.extract"));
				assertEquals(1L, countSuccessfulSharedPreviewExtracts(csv, "capture.question.shared-context.extract"),
						"Unchanged Shared Context must not be cropped again");
			}
		}

		// Both a presentation-only refresh and reorder/remove must retain the crop.
		WaitForAsyncUtils.asyncFx(() -> invoke(pane, "refreshSharedContextPreview", new Class<?>[0])).get();
		fireControl(robot, "#question-content-move-up-7");
		fireControl(robot, "#question-content-remove-3");
		assertSame(retainedContext, previews.getChildren().getFirst());
		assertEquals(8L, countSuccessfulSharedPreviewExtracts(csv, "capture.question.region.extract"));
		assertEquals(1L, countSuccessfulSharedPreviewExtracts(csv, "capture.question.shared-context.extract"));
		assertEquals(8, previews.getChildren().size());
	}

	@Test
	void sharedSharedContextCanBeRecapturedFromSearch(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet booklet = examMetadataPane().getBooklet();
		CurriculumNode classification = field(application, "curriculumSelectionModel", CurriculumSelectionModel.class)
				.getClassification();
		assertNotNull(booklet);
		assertNotNull(classification);
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteQuestionRepository questionRepository = new SqliteQuestionRepository(database);
		SqliteSharedQuestionContextRepository contextRepository = new SqliteSharedQuestionContextRepository(database);
		SharedQuestionContext originalContext = contextRepository.save(booklet, "Question 64 shared context",
				List.of(new SharedQuestionContextRegion(2, 0.10, 0.10, 0.50, 0.10)));
		Question question = questionRepository.save(booklet, "64a", "", 2,
				List.of(new QuestionRegion(booklet, 1, 0.10, 0.35, 0.70, 0.20)), classification, true, null,
				originalContext, QuestionResponseType.WRITTEN_RESPONSE);

		// Open Search through the real application workflow.
		Platform.runLater(() -> {
			try {
				invoke(application, "showQuestionSearch", new Class<?>[] { Stage.class, ApplicationConfig.class },
						primaryStage, applicationConfig);
			} catch (Exception exception) {
				throw new RuntimeException(exception);
			}
		});
		waitForDialogShowing(robot, "Search Questions");

		// Select the required Question in the showing Search dialog.
		selectSearchResult(robot, question.getId());
		Button recapture = lookup(robot, "#question-search-recapture-shared-context", Button.class);
		assertFalse(recapture.isDisabled());

		// This closes Search and transfers control to shared-context recapture.
		fireControl(robot, recapture);
		waitForDialogHidden(robot, "Search Questions");

		// Recapture opens the exam at the stored shared-context page.
		assertEquals(PdfWorkspacePane.DocumentMode.EXAM, pdfWorkspace().getDisplayedDocument());
		assertEquals(2, pdfWorkspace().getCurrentPageNumber());
		Button saveReplacement = lookup(robot, "#save-shared-context", Button.class);
		assertTrue(saveReplacement.isVisible());
		assertEquals("Save Replacement", saveReplacement.getText());
		TextField sharedContextLabel = lookup(robot, "#shared-context-label", TextField.class);

		// Existing context identity and naming remain read-only during region
		// replacement.
		assertFalse(sharedContextLabel.isVisible());
		assertFalse(sharedContextLabel.isManaged());
		assertEquals("Question 64 shared context", sharedContextLabel.getText());
		TextField questionCode = lookup(robot, "#question-code", TextField.class);
		TextField marks = lookup(robot, "#question-marks", TextField.class);
		RadioButton writtenResponse = lookup(robot, "#question-response-type-written", RadioButton.class);
		Node classificationContext = lookup(robot, "#classification-context", Node.class);

		// The linked Question remains visible as read-only context.
		assertEquals("64a", questionCode.getText());
		assertEquals("2", marks.getText());
		assertTrue(writtenResponse.isSelected());
		assertTrue(questionCode.isDisabled());
		assertTrue(marks.isDisabled());
		assertTrue(writtenResponse.isDisabled());
		assertClassificationControlShows(robot, classification);

		// Shared Context correction makes Question classification read-only without
		// disabling the application-level Working Subject container itself.
		assertTrue(classificationContext.isDisabled());
		assertTrue(lookup(robot, "#question-save-status", Label.class).getText()
				.contains("Recapturing shared context used by Question 64a"));

		// Beginning recapture must not alter the persisted original.
		SharedQuestionContext beforeReplacement = contextRepository.findByBooklet(booklet).stream()
				.filter(context -> context.getId() == originalContext.getId()).findFirst().orElseThrow();
		assertEquals(originalContext.getRegions(), beforeReplacement.getRegions());
		dragRegionOnDisplayedPage(robot);
		fireControl(robot, "#add-shared-context-region");

		// Saving invokes the completion callback, which immediately reopens the modal
		// Search dialog. Schedule it so the test thread remains free.
		fireControlLater(robot, "#save-shared-context");
		waitForDialogShowing(robot, "Search Questions");
		SharedQuestionContext replaced = contextRepository.findByBooklet(booklet).stream()
				.filter(context -> context.getId() == originalContext.getId()).findFirst().orElseThrow();
		assertEquals(originalContext.getId(), replaced.getId());
		assertFalse(originalContext.getRegions().equals(replaced.getRegions()));
		Question reloaded = questionRepository.findById(question.getId()).orElseThrow();

		// The Question continues to reference the same shared-context identity.
		assertEquals(originalContext.getId(), reloaded.getSharedContext().getId());
		closeDialog(robot, "Search Questions");
	}

	@Override
	@Start
	void start(Stage stage) throws Exception {
		super.start(stage);
	}

	@Test
	void unchangedSharedContextPreviewSurvivesContentChangesAndReleasesOnToggle(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		TextField questionCode = lookup(robot, "#question-code", TextField.class);
		TextField marks = lookup(robot, "#question-marks", TextField.class);
		CheckBox sharedContext = lookup(robot, "#first-region-shared-context", CheckBox.class);
		VBox previewBox = field(questionCapturePane(), "regionPreviewBox", VBox.class);
		robot.interact(() -> {
			questionCode.setText("61a");
			marks.setText("2");
		});

		// Capture region A directly as Shared Context.
		fireControl(robot, sharedContext);
		robot.interact(() -> questionCapturePane().acceptSharedContextSelection(
				new PdfWorkspacePane.RegionSelection(PdfWorkspacePane.DocumentMode.EXAM, 1, 0.10, 0.10, 0.20, 0.15)));
		fireControl(robot, "#add-question-region");
		assertEquals(1, previewBox.getChildren().size());
		Node originalContextPreview = previewBox.getChildren().getFirst();
		assertEquals("question-shared-context-preview", originalContextPreview.getId());
		ImageView originalContextImage = (ImageView) originalContextPreview.lookup("#question-shared-context-image-0");
		assertNotNull(originalContextImage);
		assertNotNull(originalContextImage.getImage());

		// Add ordinary Question regions B and C. Neither addition
		// changes the Shared Context image.
		double[][] positions = { { 0.35, 0.15 }, { 0.60, 0.20 } };
		for (int index = 0; index < positions.length; index++) {
			double[] position = positions[index];
			robot.interact(() -> questionCapturePane().acceptSelection(new PdfWorkspacePane.RegionSelection(
					PdfWorkspacePane.DocumentMode.EXAM, 1, position[0], position[1], 0.20, 0.15)));
			fireControl(robot, "#add-question-region");
			assertSame(originalContextPreview, previewBox.getChildren().getFirst(),
					"Accepting ordinary content must retain Shared Context");
			assertSame(originalContextImage,
					previewBox.getChildren().getFirst().lookup("#question-shared-context-image-0"));
			assertEquals(index + 2, previewBox.getChildren().size());
		}
		assertEquals("Content parts: 2", lookup(robot, "#question-region-count", Label.class).getText());

		// A Question-code change is not a neutral preview refresh: it
		// re-evaluates the Shared Context relationship and selection.
		// Exercise the separate Shared Context-only refresh path while
		// leaving the staged context and source PDF unchanged.
		WaitForAsyncUtils.asyncFx(() -> invoke(questionCapturePane(), "refreshSharedContextPreview", new Class<?>[0]))
				.get();
		assertSame(originalContextPreview, previewBox.getChildren().getFirst(),
				"Unchanged Shared Context must survive its own refresh");
		assertSame(originalContextImage,
				previewBox.getChildren().getFirst().lookup("#question-shared-context-image-0"));

		// Reclassify A as ordinary content. The old Shared Context
		// node and cached image must be discarded.
		fireControl(robot, sharedContext);
		assertFalse(sharedContext.isSelected());
		assertEquals(3, previewBox.getChildren().size());
		assertFalse(previewBox.getChildren().contains(originalContextPreview));
		assertNull(field(questionCapturePane(), "sharedContextPreviewNode", VBox.class));

		// Selecting Shared Context again creates a fresh preview
		// for A, while retaining the other Question regions.
		fireControl(robot, sharedContext);
		assertTrue(sharedContext.isSelected());
		assertEquals(3, previewBox.getChildren().size());
		Node replacementContextPreview = previewBox.getChildren().getFirst();
		assertEquals("question-shared-context-preview", replacementContextPreview.getId());
		assertNotSame(originalContextPreview, replacementContextPreview,
				"A discarded Shared Context must not retain its old node");
		assertEquals("Content parts: 2", lookup(robot, "#question-region-count", Label.class).getText());

		// Clearing the active PDF invalidates the complete transient
		// capture, including the cached Shared Context preview.
		robot.interact(questionCapturePane()::clearForNewPdf);
		assertTrue(previewBox.getChildren().isEmpty());
		assertNull(field(questionCapturePane(), "sharedContextPreviewNode", VBox.class));
		assertFalse(questionCapturePane().hasAcceptedRegions());
	}

	private long countSuccessfulSharedPreviewExtracts(Path csv, String operation) throws IOException {
		if (Files.notExists(csv)) {
			return 0L;
		}
		return Files.readAllLines(csv).stream().skip(1).map(line -> line.split(",", -1))
				.filter(columns -> columns.length == 7).filter(columns -> operation.equals(columns[3]))
				.filter(columns -> "true".equals(columns[5])).count();
	}

	private void openMissingSharedContextCaptureFromSearch(FxRobot robot, long questionId) throws Exception {
		selectSearchResult(robot, questionId);
		Button edit = lookupInShowingDialog(robot, "Search Questions", "#question-search-recapture-shared-context",
				Button.class);
		assertFalse(edit.isDisabled());
		fireControlLater(edit);
		waitForDialogShowing(robot, "Correct Shared Context");
		RadioButton captureNew = lookupInShowingDialog(robot, "Correct Shared Context",
				"#shared-context-correction-new", RadioButton.class);
		assertTrue(captureNew.isSelected());
		Button continueButton = lookupInShowingDialog(robot, "Correct Shared Context",
				"#shared-context-correction-continue", Button.class);
		assertFalse(continueButton.isDisabled());
		fireControlLater(continueButton);
		waitForDialogHidden(robot, "Correct Shared Context");
		WaitForAsyncUtils.waitForFxEvents();
		Button save = lookup(robot, "#save-shared-context", Button.class);
		assertTrue(save.isVisible());
		assertEquals("Save and Link Context", save.getText());
	}

	@SuppressWarnings("unchecked")
	private List<QuestionRegion> pendingQuestionRegionsForTest() throws Exception {
		return (List<QuestionRegion>) invoke(questionCapturePane(), "pendingQuestionRegions", new Class<?>[0]);
	}

	private Question searchResultQuestion(Object result) {
		try {

			// Whole-application workflow tests deliberately do not depend on the
			// package-private ui.search result wrapper. Read only the persisted Question
			// exposed through its existing package-private accessor.
			return (Question) invoke(result, "question", new Class<?>[0]);
		} catch (Exception exception) {
			throw new RuntimeException(exception);
		}
	}

	private void selectSearchResult(FxRobot robot, long questionId) throws Exception {

		// Search Questions is a reusable Dialog. Wait for the actual dialog window
		// rather than accepting retained nodes from an earlier hidden instance.
		waitForDialogShowing(robot, "Search Questions");
		DialogPane searchDialog = showingDialogPane(robot, "Search Questions");
		Node resultsNode = searchDialog.lookup("#question-search-results");
		if (!(resultsNode instanceof ListView<?> rawResults)) {
			throw new AssertionError("Showing Search Questions dialog has no results list");
		}
		@SuppressWarnings("unchecked")
		ListView<Object> results = (ListView<Object>) rawResults;

		// Wait until the showing Search dialog contains the requested persistent
		// Question, then select that exact result.
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> results.getItems().stream()
				.anyMatch(result -> searchResultQuestion(result).getId() == questionId));
		Object selectedResult = results.getItems().stream()
				.filter(result -> searchResultQuestion(result).getId() == questionId).findFirst().orElseThrow();
		robot.interact(() -> results.getSelectionModel().select(selectedResult));
	}
}
