package au.edu.eq.questionbank.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testfx.api.FxRobot;
import org.testfx.api.FxToolkit;
import org.testfx.framework.junit5.Start;
import org.testfx.util.WaitForAsyncUtils;

import au.edu.eq.questionbank.ApplicationConfig;
import au.edu.eq.questionbank.Constants;
import au.edu.eq.questionbank.ManagedDataLayout;
import au.edu.eq.questionbank.diagnostics.PerformanceRecorder;
import au.edu.eq.questionbank.importer.legacy.LegacyBookletRequirement;
import au.edu.eq.questionbank.importer.legacy.LegacyExamIdentity;
import au.edu.eq.questionbank.importer.legacy.LegacyExamKey;
import au.edu.eq.questionbank.importer.legacy.LegacyMappedBookletRequirement;
import au.edu.eq.questionbank.importer.legacy.LegacyQuestionImportResult;
import au.edu.eq.questionbank.model.AnswerFile;
import au.edu.eq.questionbank.model.AnswerRegion;
import au.edu.eq.questionbank.model.CurriculumNode;
import au.edu.eq.questionbank.model.Exam;
import au.edu.eq.questionbank.model.ExamBooklet;
import au.edu.eq.questionbank.model.ExamBookletQuestionFormat;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.QuestionResponseType;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.model.SyllabusVersion;
import au.edu.eq.questionbank.pdf.PdfStore;
import au.edu.eq.questionbank.repository.ExamMetadataOptionsRepository;
import au.edu.eq.questionbank.repository.assessment.QuestionRepository;
import au.edu.eq.questionbank.repository.assessment.SqliteAnswerWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteExamImporter;
import au.edu.eq.questionbank.repository.assessment.SqliteExamWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionRepository;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.service.audit.BookletCorpusAudit;
import au.edu.eq.questionbank.service.audit.BookletCorpusStatus;
import au.edu.eq.questionbank.service.curriculum.DescriptorLookupService.DescriptorMatch;
import au.edu.eq.questionbank.ui.exam.ExamAssetsPane;
import au.edu.eq.questionbank.ui.model.CurriculumSelectionModel;
import au.edu.eq.questionbank.ui.pdf.PdfWorkspacePane;
import javafx.animation.AnimationTimer;
import javafx.application.Platform;
import javafx.event.EventHandler;
import javafx.scene.Node;
import javafx.scene.Parent;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.MenuItem;
import javafx.scene.control.RadioButton;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleButton;
import javafx.scene.input.ContextMenuEvent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.stage.Window;

@Tag("ui")
@Tag("workflow-ui")
class CaptureWorkspaceLayoutTest extends QuestionBankApplicationUiTestBase {

	@Test
	void acceptedAnswerRegionUsesContentHeightImmediately(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		Question question = captureQuestion(robot, "1");
		ComboBox<Question> unansweredQuestions = unansweredQuestions(robot);
		robot.interact(() -> unansweredQuestions.getSelectionModel().select(question));
		openAnswerPdfForTest(question);

		// Use a shallow region so the required preview area remains clearly below
		// the 300 px maximum viewport height.
		robot.interact(() -> answerCapturePane().acceptSelection(
				new PdfWorkspacePane.RegionSelection(PdfWorkspacePane.DocumentMode.ANSWER, 1, 0.10, 0.10, 0.70, 0.05)));
		fireControl(robot, "#add-answer-region");
		WaitForAsyncUtils.waitForFxEvents();
		javafx.scene.control.ScrollPane regionsPane = field(answerCapturePane(), "answerRegionsScrollPane",
				javafx.scene.control.ScrollPane.class);
		javafx.scene.layout.VBox regionList = field(answerCapturePane(), "answerRegionListBox",
				javafx.scene.layout.VBox.class);
		assertTrue(regionsPane.isVisible());
		assertTrue(regionsPane.isManaged());

		// The preview must acquire its content-derived height without requiring an
		// unrelated window or SplitPane resize to force another layout pass.
		double expectedHeight = Math.min(300.0, regionList.prefHeight(regionList.getWidth()) + 4.0);
		assertTrue(expectedHeight > 4.0, "Accepted Answer content must have a measurable preferred height");
		assertEquals(expectedHeight, regionsPane.getPrefHeight(), 1.0);
		assertTrue(regionsPane.getPrefHeight() < 300.0,
				"One small Answer region must not claim the full maximum viewport");
	}

	@Test
	void acceptedQuestionContentRemainsBoundedAcrossReducedWindowHeight(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);

		// Two substantial source regions deliberately make accepted content taller than
		// the Question pane's permitted local viewport.
		robot.interact(() -> questionCapturePane().acceptSelection(
				new PdfWorkspacePane.RegionSelection(PdfWorkspacePane.DocumentMode.EXAM, 1, 0.10, 0.05, 0.70, 0.35)));
		fireControl(robot, "#add-question-region");
		robot.interact(() -> questionCapturePane().acceptSelection(
				new PdfWorkspacePane.RegionSelection(PdfWorkspacePane.DocumentMode.EXAM, 1, 0.10, 0.55, 0.70, 0.35)));
		fireControl(robot, "#add-question-region");
		WaitForAsyncUtils.waitForFxEvents();
		ScrollPane regionsPane = field(questionCapturePane(), "regionsScrollPane", ScrollPane.class);
		VBox regionList = field(questionCapturePane(), "regionPreviewBox", VBox.class);

		// Accepted content receives a useful viewport but cannot force the Question
		// section to grow indefinitely.
		assertTrue(regionsPane.isVisible());
		assertTrue(regionsPane.isManaged());
		assertEquals(96.0, regionsPane.getMinHeight(), 0.1);
		assertEquals(300.0, regionsPane.getMaxHeight(), 0.1);
		assertTrue(regionsPane.getPrefHeight() >= 96.0);
		assertTrue(regionsPane.getPrefHeight() <= 300.0);
		assertEquals(ScrollPane.ScrollBarPolicy.AS_NEEDED, regionsPane.getVbarPolicy());

		// This fixture deliberately exceeds the local viewport so accepted content must
		// use its own scrolling rather than enlarging the complete Question pane.
		assertTrue(regionList.getLayoutBounds().getHeight() > regionsPane.getPrefHeight());
		robot.interact(() -> {
			primaryStage.setHeight(560.0);

			// Reduced application height reproduces the real failure mode without
			// changing the horizontal Capture/PDF split.
			primaryStage.getScene().getRoot().applyCss();
			primaryStage.getScene().getRoot().layout();
		});
		WaitForAsyncUtils.waitForFxEvents();

		// The local viewport remains bounded after the surrounding Capture workspace
		// becomes vertically scrollable.
		assertTrue(regionsPane.getHeight() + 1.0 >= regionsPane.getMinHeight());
		assertTrue(regionsPane.getHeight() <= regionsPane.getMaxHeight() + 1.0);
		assertTrue(regionList.getLayoutBounds().getHeight() > regionsPane.getHeight());
	}

	@Test
	void activeExamBookletIsVisibleAndCanOpenExamAssetsWorkspace(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		Label activeExam = lookup(robot, "#active-exam-booklet", Label.class);
		Node activeContext = lookup(robot, "#active-exam-context", Node.class);
		Button changeExam = lookup(robot, "#change-exam-assets", Button.class);

		// Capture mode continues to identify the authoritative active Exam/booklet.
		assertEquals("QCAA 2024 External Assessment — Paper 1 MCQ [ACTIVE]", activeExam.getText());
		assertTrue(isDescendantOf(activeExam, activeContext));
		assertFalse(changeExam.isDisabled());
		assertEquals("Change Exam", changeExam.getText());
		VBox activeBox = (VBox) activeContext;
		assertEquals(2, activeBox.getChildren().size());
		Node headerRow = activeBox.getChildren().getFirst();
		assertTrue(headerRow instanceof javafx.scene.layout.HBox);
		assertEquals(headerRow, changeExam.getParent());
		assertEquals(activeBox, activeExam.getParent());

		// The production Change Exam action now replaces Capture mode with the
		// main-window Exam/Assets workspace.
		fireControl(robot, changeExam);
		WaitForAsyncUtils.waitForFxEvents();
		Parent modeHost = lookup(robot, "#workspace-mode-host", Parent.class);
		Node examAssets = lookup(robot, "#exam-assets-workspace", Node.class);
		assertEquals(modeHost, examAssets.getParent());

		// Working Subject remains permanent application context outside the swappable
		// workspace.
		Node workingSubject = lookup(robot, "#working-subject-context", Node.class);
		assertFalse(isDescendantOf(workingSubject, examAssets));
		ComboBox<?> examSelector = lookup(robot, "#exam-assets-exam", ComboBox.class);
		Label state = lookup(robot, "#exam-assets-state", Label.class);
		ComboBox<?> provider = lookup(robot, "#exam-assets-provider", ComboBox.class);
		ComboBox<?> year = lookup(robot, "#exam-assets-year", ComboBox.class);
		ComboBox<?> assessment = lookup(robot, "#exam-assets-assessment", ComboBox.class);
		VBox questionBooklets = lookup(robot, "#exam-assets-question-booklets", VBox.class);

		// The screen must be populated from the persisted Exam hierarchy, not merely
		// display an empty shell.
		assertFalse(examSelector.getItems().isEmpty());
		assertFalse(examSelector.getSelectionModel().isEmpty());
		assertEquals("State: ACTIVE", state.getText());

		// Exam Details initially display persisted values but cannot be modified until
		// the explicit Edit action is entered.
		assertEquals("QCAA", provider.getValue());
		assertEquals(2024, year.getValue());
		assertEquals("External Assessment", assessment.getValue());
		assertTrue(provider.isDisabled());
		assertTrue(year.isDisabled());
		assertTrue(assessment.isDisabled());
		assertEquals(1, questionBooklets.getChildren().size());
		assertEquals("QCAA 2024 External Assessment — Paper 1 MCQ [ACTIVE]", activeExam.getText());
	}

	@Test
	void answerActionsKeepFullWidthAtMinimumWorkspaceWidth(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		Question question = captureQuestion(robot, "1");
		ComboBox<Question> unansweredQuestions = unansweredQuestions(robot);
		robot.interact(() -> unansweredQuestions.getSelectionModel().select(question));
		openAnswerPdfForTest(question);

		// Force the capture workspace down to its configured minimum width so this test
		// exercises the narrowest supported production layout.
		javafx.scene.control.SplitPane splitPane = field(application, "workspaceSplitPane",
				javafx.scene.control.SplitPane.class);
		robot.interact(() -> {
			splitPane.setDividerPosition(0, 0.0);
			primaryStage.getScene().getRoot().applyCss();
			primaryStage.getScene().getRoot().layout();
		});
		WaitForAsyncUtils.waitForFxEvents();

		// Create a pending Answer selection so selection actions, status and save
		// controls are simultaneously present in their real capture state.
		dragRegionOnDisplayedPage(robot);
		Button addRegion = lookup(robot, "#add-answer-region", Button.class);
		Button clearSelection = lookup(robot, "#clear-answer-selection", Button.class);
		Button saveAnswer = lookup(robot, "#save-answer", Button.class);
		Label status = lookup(robot, "#answer-region-status", Label.class);

		// JavaFX HBox layout honours each child's minimum width. These controls use
		// USE_PREF_SIZE as their minimum, so compare their allocated width with the
		// actual minimum width JavaFX computes for their laid-out height.
		assertTrue(addRegion.getWidth() + 0.5 >= addRegion.minWidth(addRegion.getHeight()),
				"Add Region must not be compressed below its readable minimum width");
		assertTrue(clearSelection.getWidth() + 0.5 >= clearSelection.minWidth(clearSelection.getHeight()),
				"Clear must not be compressed below its readable minimum width");
		assertTrue(saveAnswer.getWidth() + 0.5 >= saveAnswer.minWidth(saveAnswer.getHeight()),
				"Save Answer must not be compressed below its readable minimum width");

		// Variable-length status text belongs on its own wrapping row so it cannot
		// consume horizontal space needed by either set of action buttons.
		assertTrue(status.isWrapText());
		assertFalse(status.getParent() == addRegion.getParent(),
				"Answer status must not share the selection-action row");
		assertFalse(status.getParent() == saveAnswer.getParent(), "Answer status must not share the save-action row");
	}

	@Test
	void answerExplanationMetadataCanBeChangedAndReloaded(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet booklet = examMetadataPane().getBooklet();
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteExamWriter examWriter = new SqliteExamWriter(database);
		SqliteAnswerWriter answerWriter = new SqliteAnswerWriter(database, examWriter);
		AnswerFile answerFile = answerWriter.findOrCreateAnswerFile(booklet, "Marking guide",
				"Chemistry/2024/marking-guide.pdf");

		// Enter the real Exam/Assets workspace after the AnswerFile has been persisted.
		fireControl(robot, "#change-exam-assets");
		WaitForAsyncUtils.waitForFxEvents();
		CheckBox explanations = lookup(robot, "#exam-assets-answer-explanations-" + answerFile.getId(), CheckBox.class);
		VBox row = lookup(robot, "#exam-assets-answer-file-" + answerFile.getId(), VBox.class);
		HBox headingRow = lookup(robot, "#exam-assets-answer-heading-row-" + answerFile.getId(), HBox.class);
		Label heading = lookup(robot, "#exam-assets-answer-heading-" + answerFile.getId(), Label.class);
		Button view = lookup(robot, "#exam-assets-answer-view-" + answerFile.getId(), Button.class);
		Button delete = lookup(robot, "#exam-assets-answer-delete-" + answerFile.getId(), Button.class);

		// Two visual rows: bold title and actions, then explanation metadata.
		assertEquals(List.of(headingRow, explanations), row.getChildren());
		assertEquals(List.of(heading, view, delete), headingRow.getChildren());
		assertEquals(answerFile.getName(), heading.getText());

		// The persisted source filename is retained for inspection on hover.
		assertEquals("marking-guide.pdf", heading.getTooltip().getText());

		// Newly created AnswerFiles default to no recorded explanations.
		assertFalse(explanations.isSelected());

		// Use semantic activation because this test concerns metadata behaviour rather
		// than pointer hit-testing.
		fireControl(robot, explanations);
		WaitForAsyncUtils.waitForFxEvents();
		AnswerFile persisted = answerWriter.findAnswerFiles(booklet.getExam()).stream()
				.filter(candidate -> candidate.getId() == answerFile.getId()).findFirst().orElseThrow();
		assertTrue(persisted.hasAnswerExplanations());

		// Return to Capture through the production transition, then reopen Exam/Assets
		// so the checkbox must be reconstructed from persistence rather than retained
		// local control state.
		fireControl(robot, "#exam-assets-use-selected-booklet");
		WaitForAsyncUtils.waitForFxEvents();
		fireControl(robot, "#change-exam-assets");
		WaitForAsyncUtils.waitForFxEvents();
		CheckBox reloaded = lookup(robot, "#exam-assets-answer-explanations-" + answerFile.getId(), CheckBox.class);
		assertTrue(reloaded.isSelected());
	}

	@Test
	void answerPdfSourceRemainsReadableAtMinimumWorkspaceWidth(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		Question question = captureQuestion(robot, "1");
		ComboBox<Question> unansweredQuestions = unansweredQuestions(robot);
		robot.interact(() -> unansweredQuestions.getSelectionModel().select(question));
		Label selectedPdf = lookup(robot, "#selected-answer-pdf", Label.class);
		javafx.scene.layout.VBox pdfControls = lookup(robot, "#answer-pdf-controls", javafx.scene.layout.VBox.class);

		// Answer capture must expose no second source-selection control.
		assertTrue(robot.lookup("#choose-answer-pdf").tryQuery().isEmpty());
		robot.interact(() -> selectedPdf
				.setText("Queensland-Chemistry-External-Assessment-2024-Marking-Guide-With-A-Very-Long-Filename.pdf"));
		javafx.scene.control.SplitPane splitPane = field(application, "workspaceSplitPane",
				javafx.scene.control.SplitPane.class);
		robot.interact(() -> {

			// Force the capture pane to the application's configured minimum width, then
			// perform a complete CSS/layout pass before measuring source presentation.
			splitPane.setDividerPosition(0, 0.0);
			primaryStage.getScene().getRoot().applyCss();
			primaryStage.getScene().getRoot().layout();
		});
		WaitForAsyncUtils.waitForFxEvents();

		// The authoritative source filename remains readable without introducing a
		// capture-side Choose PDF action.
		assertTrue(selectedPdf.isWrapText());
		assertEquals(pdfControls, selectedPdf.getParent());
		assertTrue(selectedPdf.getWidth() <= pdfControls.getWidth() + 0.5,
				"Selected Answer PDF filename must stay within the Answer controls width");
	}

	@Test
	void answerQuestionStatusWrapsAtMinimumWorkspaceWidth(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		Question question = captureQuestion(robot, "1");
		ComboBox<Question> unansweredQuestions = unansweredQuestions(robot);
		robot.interact(() -> unansweredQuestions.getSelectionModel().select(question));
		Label status = lookup(robot, "#selected-answer-question", Label.class);

		// Use a deliberately long status representative of the longer Answer workflow
		// messages that must remain readable at the supported minimum workspace width.
		String longStatus = "Answering 1 — 1 mark — response type unresolved; "
				+ "use Edit Metadata before capturing an answer.";
		robot.interact(() -> status.setText(longStatus));
		javafx.scene.control.SplitPane splitPane = field(application, "workspaceSplitPane",
				javafx.scene.control.SplitPane.class);
		robot.interact(() -> {

			// Force the capture workspace to its configured minimum width.
			splitPane.setDividerPosition(0, 0.0);
			primaryStage.getScene().getRoot().applyCss();
			primaryStage.getScene().getRoot().layout();
		});
		WaitForAsyncUtils.waitForFxEvents();

		// The status must retain its complete logical text and use wrapping rather
		// than relying on ellipsis truncation.
		assertEquals(longStatus, status.getText());
		assertTrue(status.isWrapText());

		// The label must remain contained within the Answer pane rather than forcing
		// the narrow workspace wider.
		assertTrue(status.getWidth() <= answerCapturePane().getWidth() + 0.5,
				"Answer question status must remain within the Answer pane width");
	}

	@Test
	void cancellingExamDetailsEditRestoresMetadataAndStaysInExamAssets(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		fireControl(robot, "#change-exam-assets");
		WaitForAsyncUtils.waitForFxEvents();
		@SuppressWarnings("unchecked")
		ComboBox<String> provider = lookup(robot, "#exam-assets-provider", ComboBox.class);
		@SuppressWarnings("unchecked")
		ComboBox<Integer> year = lookup(robot, "#exam-assets-year", ComboBox.class);
		@SuppressWarnings("unchecked")
		ComboBox<String> assessment = lookup(robot, "#exam-assets-assessment", ComboBox.class);
		Button edit = lookup(robot, "#exam-assets-edit", Button.class);
		Button cancel = lookup(robot, "#exam-assets-cancel", Button.class);

		// Persisted Exam metadata must be visible before editing begins.
		assertEquals("QCAA", provider.getValue());
		assertEquals("QCAA", provider.getEditor().getText());
		assertEquals(Integer.valueOf(2024), year.getValue());
		assertEquals("External Assessment", assessment.getValue());
		assertEquals("External Assessment", assessment.getEditor().getText());
		fireControl(robot, edit);

		// Entering Edit must preserve rather than clear the existing Exam metadata.
		assertEquals("QCAA", provider.getEditor().getText());
		assertEquals(Integer.valueOf(2024), year.getValue());
		assertEquals("External Assessment", assessment.getEditor().getText());
		robot.interact(() -> {
			provider.getEditor().setText("Temporary Provider");
			assessment.getEditor().setText("Temporary Assessment");
		});
		fireControl(robot, cancel);
		WaitForAsyncUtils.waitForFxEvents();

		// Cancel discards staged changes but remains in the Exam/Assets workspace.
		assertTrue(robot.lookup("#exam-assets-workspace").tryQuery().isPresent());
		assertTrue(robot.lookup("#capture-workspace-mode").tryQuery().isEmpty());
		assertEquals("QCAA", provider.getValue());
		assertEquals("QCAA", provider.getEditor().getText());
		assertEquals(Integer.valueOf(2024), year.getValue());
		assertEquals("External Assessment", assessment.getValue());
		assertEquals("External Assessment", assessment.getEditor().getText());

		// Re-entering Edit must still begin from the persisted values.
		fireControl(robot, edit);
		assertEquals("QCAA", provider.getEditor().getText());
		assertEquals(Integer.valueOf(2024), year.getValue());
		assertEquals("External Assessment", assessment.getEditor().getText());
	}

	@Test
	void cancellingNewExamRestoresPreviousExam(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		fireControl(robot, "#change-exam-assets");
		WaitForAsyncUtils.waitForFxEvents();
		@SuppressWarnings("unchecked")
		ComboBox<Exam> examSelector = lookup(robot, "#exam-assets-exam", ComboBox.class);
		Exam original = examSelector.getValue();
		Button addNewExam = lookup(robot, "#exam-assets-add-new-exam", Button.class);
		Button cancel = lookup(robot, "#exam-assets-new-exam-cancel", Button.class);
		fireControl(robot, addNewExam);
		@SuppressWarnings("unchecked")
		ComboBox<String> assessment = lookup(robot, "#exam-assets-assessment", ComboBox.class);
		robot.interact(() -> assessment.getEditor().setText("Unsaved Exam"));
		fireControl(robot, cancel);
		WaitForAsyncUtils.waitForFxEvents();

		// Cancel restores the exact persisted Exam that was selected before creation
		// began and must not leave the staged metadata behind.
		assertNotNull(examSelector.getValue());
		assertEquals(original.getId(), examSelector.getValue().getId());
		assertEquals(original.getName(), assessment.getValue());
		assertTrue(assessment.isDisabled());
		assertFalse(examSelector.isDisabled());
	}

	@Test
	void captureModeIsHostedBelowApplicationSubject(FxRobot robot) throws Exception {
		showCaptureWorkspaceForTest();
		Node workingSubject = lookup(robot, "#working-subject-context", Node.class);
		Node modeHost = lookup(robot, "#workspace-mode-host", Node.class);
		Node captureMode = lookup(robot, "#capture-workspace-mode", Node.class);
		Node activeExam = lookup(robot, "#active-exam-context", Node.class);
		ScrollPane captureScroll = lookup(robot, "#capture-workspace-scroll", ScrollPane.class);
		Node captureWorkspace = lookup(robot, "#capture-workspace", Node.class);

		// Working Subject remains permanent application context outside the swappable
		// mode host.
		assertFalse(isDescendantOf(workingSubject, modeHost));

		// Active Exam remains fixed within Capture mode while only Classification,
		// Question and Answer work is owned by the internal ScrollPane.
		assertEquals(modeHost, captureMode.getParent());
		assertEquals(captureMode, activeExam.getParent());
		assertEquals(captureMode, captureScroll.getParent());
		assertEquals(captureWorkspace, captureScroll.getContent());

		// Both fixed and scrollable Capture content still belong to the same mode while
		// Subject remains outside it.
		assertTrue(isDescendantOf(activeExam, modeHost));
		assertTrue(isDescendantOf(captureWorkspace, modeHost));
		assertFalse(isDescendantOf(workingSubject, captureMode));
	}

	@Test
	void captureWorkspaceContainsSeparateClassificationQuestionAndAnswerSections(FxRobot robot) throws Exception {
		showCaptureWorkspaceForTest();
		Node captureWorkspace = lookup(robot, "#capture-workspace", Node.class);
		Node workingSubject = lookup(robot, "#working-subject-context", Node.class);
		Node activeExam = lookup(robot, "#active-exam-context", Node.class);
		Node classification = lookup(robot, "#classification-context", Node.class);
		Label classificationHeading = (Label) ((Parent) classification).lookup(".label");
		assertEquals("Classification", classificationHeading.getText());

		// Application-level Subject and Exam/booklet context deliberately remain
		// outside the capture-workspace boundary.
		assertFalse(isDescendantOf(workingSubject, captureWorkspace));
		assertFalse(isDescendantOf(activeExam, captureWorkspace));

		// Classification, Question and Answer are three distinct section containers
		// directly grouped by the larger capture workspace.
		assertEquals(captureWorkspace, classification.getParent());
		assertEquals(captureWorkspace, questionCapturePane().getParent());
		assertEquals(captureWorkspace, answerCapturePane().getParent());

		// Re-parenting Classification must not move Working Subject with it.
		ComboBox<?> subject = lookup(robot, "#curriculum-subject", ComboBox.class);
		ComboBox<?> syllabus = lookup(robot, "#curriculum-syllabus", ComboBox.class);
		assertTrue(isDescendantOf(subject, workingSubject));
		assertTrue(isDescendantOf(syllabus, classification));
	}

	@Test
	void changingExamClearsAssetPdfPreview(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet originalBooklet = examMetadataPane().getBooklet();
		Exam originalExam = originalBooklet.getExam();
		SqliteExamWriter writer = new SqliteExamWriter(new SqliteDatabase(databasePath));
		Exam mockExam = writer.createExam(originalExam.getSubject(), originalExam.getProvider().getName(),
				originalExam.getYear(), "Mock Examination");
		fireControl(robot, "#change-exam-assets");
		WaitForAsyncUtils.waitForFxEvents();
		@SuppressWarnings("unchecked")
		ComboBox<Exam> exams = lookup(robot, "#exam-assets-exam", ComboBox.class);
		Exam originalChoice = exams.getItems().stream().filter(exam -> exam.getId() == originalExam.getId()).findFirst()
				.orElseThrow();
		Exam mockChoice = exams.getItems().stream().filter(exam -> exam.getId() == mockExam.getId()).findFirst()
				.orElseThrow();
		robot.interact(() -> exams.getSelectionModel().select(originalChoice));

		// First display the original Exam's Question PDF.
		fireControl(robot, "#exam-assets-question-view-" + originalBooklet.getId());
		assertEquals(PdfWorkspacePane.DocumentMode.VIEWER, pdfWorkspace().getDisplayedDocument());

		// Switching Exams must discard both the previous viewer and
		// underlying capture PDF, even if the new Exam has no booklets.
		robot.interact(() -> exams.getSelectionModel().select(mockChoice));
		assertEquals(mockExam.getId(), exams.getValue().getId());
		assertNull(pdfWorkspace().getExamPdfSession());
		assertNull(pdfWorkspace().getAnswerPdfSession());
		assertEquals(PdfWorkspacePane.DocumentMode.EXAM, pdfWorkspace().getDisplayedDocument());

		// Returning to the original Exam must allow normal inspection.
		robot.interact(() -> exams.getSelectionModel().select(originalChoice));
		fireControl(robot, "#exam-assets-question-view-" + originalBooklet.getId());
		assertEquals(PdfWorkspacePane.DocumentMode.VIEWER, pdfWorkspace().getDisplayedDocument());

		// Inspection must not change persisted capture identity.
		assertEquals(originalBooklet.getId(), examMetadataPane().getBooklet().getId());
	}

	@Test
	void dashboardCaptureRoutesExposeOnlyTaskRelevantSections(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		Node classification = lookup(robot, "#classification-context", Node.class);
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "showDashboardQuestionCaptureWorkspace", new Class<?>[0]);
			return null;
		}).get();
		WaitForAsyncUtils.waitForFxEvents();

		// Question capture requires Classification and Question controls but no Answer
		// controls.
		assertTrue(classification.isVisible());
		assertTrue(classification.isManaged());
		assertTrue(questionCapturePane().isVisible());
		assertTrue(questionCapturePane().isManaged());
		assertFalse(answerCapturePane().isVisible());
		assertFalse(answerCapturePane().isManaged());
		Exam exam = examMetadataPane().getBooklet().getExam();
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "showDashboardAnswerCaptureWorkspace", new Class<?>[] { Exam.class }, exam);
			return null;
		}).get();
		WaitForAsyncUtils.waitForFxEvents();

		// Answer capture uses persisted Question classification and therefore needs
		// only
		// Answer controls.
		assertFalse(classification.isVisible());
		assertFalse(classification.isManaged());
		assertFalse(questionCapturePane().isVisible());
		assertFalse(questionCapturePane().isManaged());
		assertTrue(answerCapturePane().isVisible());
		assertTrue(answerCapturePane().isManaged());
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "showCaptureWorkspaceMode", new Class<?>[0]);
			return null;
		}).get();

		// Generic Capture remains available and restores the reusable full workspace.
		assertTrue(classification.isVisible());
		assertTrue(questionCapturePane().isVisible());
		assertTrue(answerCapturePane().isVisible());
	}

	@Test
	void dashboardCorrectionOpensSubjectFirstMockPdf(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		Exam externalExam = examMetadataPane().getBooklet().getExam();
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteExamWriter writer = new SqliteExamWriter(database);
		SqliteExamImporter importer = new SqliteExamImporter(database, writer);

		// Reproduce the production layout: the Mock PDF belongs under
		// dataRoot/subjects, not under the old PDF root.
		PdfStore store = new PdfStore(new ManagedDataLayout(applicationConfig.dataRoot()),
				applicationConfig.pdfDataRoot());
		Path sourcePdf = createPdf(pdfDataRoot.resolve("mock-question-source.pdf"), 3);
		Path managedPdf = store.importExamPdf(sourcePdf, externalExam.getSubject().getName(),
				externalExam.getProvider().getName(), externalExam.getYear(), "Mock Examination");
		String relativePath = store.relativePath(managedPdf);
		assertTrue(Files.isRegularFile(managedPdf));
		assertFalse(Files.exists(applicationConfig.pdfDataRoot().resolve(relativePath)));
		ExamBooklet mockBooklet = importer.importExam(externalExam.getSubject(), externalExam.getProvider().getName(),
				externalExam.getYear(), "Mock Examination", "MCQ", relativePath,
				ExamBookletQuestionFormat.MULTIPLE_CHOICE);
		CurriculumNode classification = field(application, "curriculumSelectionModel", CurriculumSelectionModel.class)
				.getClassification();
		Question mockQuestion = new SqliteQuestionRepository(database).save(mockBooklet, "1", "", 1, List.of(),
				classification, false, null, null, QuestionResponseType.MULTIPLE_CHOICE);

		// Exercise the actual Dashboard correction route, including
		// asynchronous PDF opening and capture-context activation.
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "showCorpusDashboardQuestionCorrection", new Class<?>[] { Question.class },
					mockQuestion);
			return null;
		}).get();
		ComboBox<Question> importedQuestions = comboBox(robot, "#imported-question");
		WaitForAsyncUtils
				.waitFor(10, TimeUnit.SECONDS,
						() -> evaluateOnFx(robot, () -> importedQuestions.getValue() != null
								&& importedQuestions.getValue().getId() == mockQuestion.getId()
								&& examMetadataPane().getBooklet() != null
								&& examMetadataPane().getBooklet().getId() == mockBooklet.getId()
								&& pdfWorkspace().getDisplayedDocument() == PdfWorkspacePane.DocumentMode.EXAM));
		assertEquals("Mock Examination", examMetadataPane().getBooklet().getExam().getName());
		assertEquals(mockBooklet.getId(), importedQuestions.getValue().getBooklet().getId());

		// The other examination's identity must remain unchanged.
		assertEquals("External Assessment", externalExam.getName());
	}

	@Test
	void dashboardLegacyPreflightRequirementsRemainInExamAssetsUntilResolved(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		fireControl(robot, "#change-exam-assets");
		WaitForAsyncUtils.waitForFxEvents();
		ExamAssetsPane pane = field(application, "examAssetsPane", ExamAssetsPane.class);
		AtomicBoolean rechecked = new AtomicBoolean(false);
		AtomicBoolean cancelled = new AtomicBoolean(false);
		List<LegacyBookletRequirement> requirements = List.of(new LegacyBookletRequirement("QCAA", 2020, "Paper 1"),
				new LegacyBookletRequirement("QCAA", 2020, "Paper 2"));
		robot.interact(() -> pane.showLegacyImportRequirements("2019", Path.of("legacy-questions.xlsx"), requirements,
				() -> rechecked.set(true), () -> {
					cancelled.set(true);

					// The pane-level callback owns clearing this synthetic pending
					// preflight. Application-level Dashboard return is covered separately.
					pane.clearLegacyImportRequirements();
				}));
		VBox status = lookup(robot, "#exam-assets-legacy-import-requirements", VBox.class);
		Button recheck = lookup(robot, "#exam-assets-legacy-import-recheck", Button.class);
		Button cancel = lookup(robot, "#exam-assets-legacy-import-cancel", Button.class);
		Label instruction = lookup(robot, "#exam-assets-legacy-import-instruction", Label.class);
		Label firstRequirement = lookup(robot, "#exam-assets-legacy-import-requirement-0", Label.class);
		Label secondRequirement = lookup(robot, "#exam-assets-legacy-import-requirement-1", Label.class);

		// Dashboard-started preflight still uses Exam/Assets for authoritative
		// structural
		// resolution even though the duplicate import launcher has been retired.
		assertTrue(status.isVisible());
		assertTrue(status.isManaged());
		assertTrue(robot.lookup("#exam-assets-import-legacy-questions").tryQuery().isEmpty());
		assertTrue(instruction.getText().contains("booklet Name exactly"));
		assertTrue(instruction.getText().contains("edit that existing booklet"));
		assertTrue(instruction.getText().contains("imports the Question metadata immediately"));
		assertEquals("QCAA 2020 — Paper 1", firstRequirement.getText());
		assertEquals("QCAA 2020 — Paper 2", secondRequirement.getText());

		// Recheck and Cancel remain the only actions belonging to a pending preflight.
		assertFalse(recheck.isDisabled());
		fireControl(robot, recheck);
		assertTrue(rechecked.get());
		fireControl(robot, cancel);
		assertTrue(cancelled.get());
		assertFalse(status.isVisible());
		assertFalse(status.isManaged());
		assertTrue(robot.lookup("#exam-assets-workspace").tryQuery().isPresent());
	}

	@Test
	void dashboardNewQuestionPartsDoNotWarnAtExpectedTopLevelCount(FxRobot robot) throws Exception {
		ExamBooklet booklet = openDashboardNewQuestionCaptureAtExpectedCount(robot);
		SqliteQuestionRepository repository = new SqliteQuestionRepository(new SqliteDatabase(databasePath));
		TextField questionCode = lookup(robot, "#question-code", TextField.class);
		Button save = lookup(robot, "#save-question", Button.class);

		// The same exact part cannot be captured again. This is ordinary
		// duplicate-code validation, independent of the expected-count warning.
		stageDashboardQuestionRegion(robot, "9a");
		assertTrue(save.isDisabled());
		assertTrue(lookup(robot, "#question-code-status", Label.class).isVisible());

		// Correct the proposed part before saving. Source 9 already exists,
		// so 9b adds a Question record but no new top-level Question.
		robot.interact(() -> questionCode.setText("9b"));
		assertFalse(save.isDisabled());
		fireControl(robot, save);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> repository.findAll().stream()
						.anyMatch(question -> question.getBooklet().getId() == booklet.getId()
								&& "9b".equals(question.getQuestionCode())));
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> evaluateOnFx(robot, () -> questionCode.getText().isEmpty()
				&& !((ApplicationBusyOverlay) primaryStage.getScene().getRoot()).isBusy()));
		assertFalse(nodePresentOnFx(robot, primaryStage.getScene().getRoot(), "#question-capture-count-confirmation"));
		Question partA = repository.findAll().stream().filter(
				question -> question.getBooklet().getId() == booklet.getId() && "9a".equals(question.getQuestionCode()))
				.findFirst().orElseThrow();
		Question partB = repository.findAll().stream().filter(
				question -> question.getBooklet().getId() == booklet.getId() && "9b".equals(question.getQuestionCode()))
				.findFirst().orElseThrow();
		assertTrue(partA.hasSourceQuestion());
		assertTrue(partB.hasSourceQuestion());
		assertEquals(partA.getSourceQuestion().getId(), partB.getSourceQuestion().getId());

		// Sequential new capture remains active; adding 9c is likewise
		// a second new part, not a new numbered source Question.
		stageDashboardQuestionRegion(robot, "9c");
		fireControl(robot, save);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> repository.findAll().stream()
						.anyMatch(question -> question.getBooklet().getId() == booklet.getId()
								&& "9c".equals(question.getQuestionCode())));
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> evaluateOnFx(robot, () -> questionCode.getText().isEmpty()
				&& !((ApplicationBusyOverlay) primaryStage.getScene().getRoot()).isBusy()));
		Question partC = repository.findAll().stream().filter(
				question -> question.getBooklet().getId() == booklet.getId() && "9c".equals(question.getQuestionCode()))
				.findFirst().orElseThrow();
		assertEquals(partA.getSourceQuestion().getId(), partC.getSourceQuestion().getId());
		assertEquals(3, repository.findAll().stream()
				.filter(question -> question.getBooklet().getId() == booklet.getId()).count());
		assertEquals(1, BookletCorpusAudit.assess(booklet, repository.findAll(), null, true)
				.encounteredTopLevelQuestionCount());
	}

	@Test
	void dashboardNewTopLevelQuestionWarnsOnSaveAndPreservesDraftOnCancel(FxRobot robot) throws Exception {
		ExamBooklet booklet = openDashboardNewQuestionCaptureAtExpectedCount(robot);
		SqliteQuestionRepository repository = new SqliteQuestionRepository(new SqliteDatabase(databasePath));
		Button save = lookup(robot, "#save-question", Button.class);
		TextField questionCode = lookup(robot, "#question-code", TextField.class);
		stageDashboardQuestionRegion(robot, "10");
		assertFalse(save.isDisabled());

		// showAndWait must not block the test thread. Wait for the actual
		// Save-time confirmation, not a transient overlay flag.
		Platform.runLater(save::fire);
		waitForDialogShowing(robot, "Capture Questions");
		DialogPane warning = showingDialogPane(robot, "Capture Questions");
		assertEquals("question-capture-count-confirmation", warning.getId());
		assertTrue(warning.getContentText().contains("Question 10 introduces a new top-level Question"));
		assertTrue(warning.getContentText().contains("Expected top-level Questions: 1"));
		assertTrue(warning.getContentText().contains("Already encountered: 1"));
		Button cancel = (Button) warning.lookupButton(ButtonType.CANCEL);
		robot.interact(cancel::fire);
		waitForDialogHidden(robot, "Capture Questions");

		// Cancel must neither persist 10 nor throw away the accepted region
		// or entered Question code. The teacher may correct or retry.
		assertFalse(repository.findAll().stream().anyMatch(question -> question.getBooklet().getId() == booklet.getId()
				&& "10".equals(question.getQuestionCode())));
		assertEquals("10", questionCode.getText());
		assertTrue(questionCapturePane().hasAcceptedRegions());
		assertFalse(save.isDisabled());
		Platform.runLater(save::fire);
		waitForDialogShowing(robot, "Capture Questions");
		warning = showingDialogPane(robot, "Capture Questions");
		Button proceed = (Button) warning.getButtonTypes().stream()
				.filter(type -> "Save New Question".equals(type.getText())).map(warning::lookupButton).findFirst()
				.orElseThrow();
		robot.interact(proceed::fire);
		waitForDialogHidden(robot, "Capture Questions");
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> repository.findAll().stream()
						.anyMatch(question -> question.getBooklet().getId() == booklet.getId()
								&& "10".equals(question.getQuestionCode())));
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> evaluateOnFx(robot, () -> questionCode.getText().isEmpty()
				&& !((ApplicationBusyOverlay) primaryStage.getScene().getRoot()).isBusy()));
		assertEquals(2, BookletCorpusAudit.assess(booklet, repository.findAll(), null, true)
				.encounteredTopLevelQuestionCount());
	}

	@Test
	void dashboardQuestionCorrectionShowsBusyAndContinuesWithNextQuestion(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet booklet = examMetadataPane().getBooklet();
		CurriculumNode classification = field(application, "curriculumSelectionModel", CurriculumSelectionModel.class)
				.getClassification();
		SqliteQuestionRepository repository = new SqliteQuestionRepository(new SqliteDatabase(databasePath));
		Question first = repository.save(booklet, "41", "", 1, List.of(), classification, false, null, null,
				QuestionResponseType.WRITTEN_RESPONSE);
		Question second = repository.save(booklet, "42", "", 1, List.of(), classification, false, null, null,
				QuestionResponseType.WRITTEN_RESPONSE);
		Node busyOverlay = lookup(robot, "#workspace-busy-overlay", Node.class);
		Label busyLabel = lookup(robot, "#workspace-busy-label", Label.class);
		ApplicationBusyOverlay applicationOverlay = (ApplicationBusyOverlay) primaryStage.getScene().getRoot();
		AtomicBoolean busyWasStarted = new AtomicBoolean(false);
		AtomicReference<String> busyMessage = new AtomicReference<>();
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "showCorpusDashboardQuestionCorrection", new Class<?>[] { Question.class }, first);

			// Busy ownership begins immediately. The visual spinner
			// appears only if the operation exceeds 180 milliseconds.
			busyWasStarted.set(applicationOverlay.isBusy());
			busyMessage.set(busyLabel.getText());
			return null;
		}).get();
		ComboBox<Question> importedQuestions = comboBox(robot, "#imported-question");

		// Completion of the transition is observable when the requested persisted
		// Question owns the imported queue and the busy overlay has been dismissed.
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> evaluateOnFx(robot, () -> importedQuestions.getValue() != null
						&& importedQuestions.getValue().getId() == first.getId() && !applicationOverlay.isBusy()));
		assertTrue(busyWasStarted.get());
		assertEquals("Opening Question booklet...", busyMessage.get());
		assertFalse(evaluateOnFx(robot, busyOverlay::isVisible));
		Button returnDashboard = lookup(robot, "#return-corpus-dashboard", Button.class);
		ToggleButton importedEntry = lookup(robot, "#capture-mode-imported", ToggleButton.class);
		Label queueLabel = lookup(robot, "#imported-question-queue-label", Label.class);
		assertTrue(returnDashboard.isVisible());
		assertTrue(returnDashboard.isManaged());
		assertFalse(importedEntry.isVisible());
		assertEquals("Question(s) awaiting capture", queueLabel.getText());
		dragRegionOnDisplayedPage(robot);
		fireControl(robot, "#add-question-region");
		fireControl(robot, "#save-question");

		// Saving one Dashboard-selected imported Question remains in capture and
		// advances
		// directly to the next outstanding Question rather than navigating home.
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> importedQuestions.getValue() != null && importedQuestions.getValue().getId() == second.getId());
		assertEquals(second.getId(), importedQuestions.getValue().getId());
		assertTrue(returnDashboard.isVisible());
		assertTrue(robot.lookup("#capture-workspace-mode").tryQuery().isPresent());
		assertFalse(repository.findById(first.getId()).orElseThrow().getContentParts().isEmpty());

		// Dashboard return is now an explicit teacher decision.
		fireControl(robot, returnDashboard);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> robot.lookup("#corpus-dashboard-home").tryQuery().isPresent());
		assertTrue(robot.lookup("#corpus-dashboard-home").tryQuery().isPresent());
	}

	@Test
	void dashboardReturnAllowsEmptyRequiredSharedContextAndProtectsAcceptedContext(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet booklet = examMetadataPane().getBooklet();
		CurriculumNode classification = field(application, "curriculumSelectionModel", CurriculumSelectionModel.class)
				.getClassification();
		SqliteQuestionRepository repository = new SqliteQuestionRepository(new SqliteDatabase(databasePath));

		// Persist a legacy-style incomplete Question that explicitly
		// requires Shared Context but has no captured regions.
		Question question = repository.save(booklet, "9a", "", 2, List.of(), classification, true, null, null,
				QuestionResponseType.WRITTEN_RESPONSE);
		assertTrue(question.isSharedContextUnresolved());
		ApplicationBusyOverlay overlay = (ApplicationBusyOverlay) primaryStage.getScene().getRoot();
		CaptureSelectionState selectionState = field(application, "captureSelectionState", CaptureSelectionState.class);

		// Open the actual Dashboard Question-correction workflow.
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "showCorpusDashboardQuestionCorrection", new Class<?>[] { Question.class }, question);
			return null;
		}).get();
		ComboBox<Question> imported = comboBox(robot, "#imported-question");
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> evaluateOnFx(robot,
						() -> imported.getValue() != null && imported.getValue().getId() == question.getId()
								&& questionCapturePane().isCapturingSharedContext() && !overlay.isBusy()));

		// The Shared Context workflow has started automatically,
		// but the teacher has not selected or accepted any region.
		assertFalse(selectionState.hasPendingSelection());
		assertFalse(questionCapturePane().hasAcceptedRegions());
		assertTrue(questionCapturePane().isCapturingSharedContext());
		Button returnDashboard = lookup(robot, "#return-corpus-dashboard", Button.class);

		// This previously produced "Capture work is in progress".
		fireControl(robot, returnDashboard);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> robot.lookup("#corpus-dashboard-home").tryQuery().isPresent());
		assertFalse(questionCapturePane().isCapturingSharedContext());

		// Abandoning empty capture must not change persisted metadata.
		assertTrue(repository.findById(question.getId()).orElseThrow().isSharedContextUnresolved());

		// Re-enter the same Question to verify that actual unsaved
		// Shared Context regions are still protected.
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "showCorpusDashboardQuestionCorrection", new Class<?>[] { Question.class }, question);
			return null;
		}).get();
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> evaluateOnFx(robot,
						() -> imported.getValue() != null && imported.getValue().getId() == question.getId()
								&& questionCapturePane().isCapturingSharedContext() && !overlay.isBusy()));

		// A PDF drag is intentional here: this test must establish
		// that a genuine Shared Context region was accepted.
		dragRegionOnDisplayedPage(robot);
		fireControl(robot, "#add-question-region");
		assertTrue(questionCapturePane().hasAcceptedRegions());

		// Modal warning: schedule the action rather than blocking
		// the test thread with a nested JavaFX event loop.
		Platform.runLater(returnDashboard::fire);
		WaitForAsyncUtils.waitFor(Constants.TIMEOUT, TimeUnit.SECONDS,
				() -> robot.lookup("Capture work is in progress").tryQuery().isPresent());
		DialogPane warning = robot.lookup(".dialog-pane").queryAs(DialogPane.class);
		assertEquals("Capture work is in progress", warning.getHeaderText());

		// Dismiss the exact dialog action using its DialogPane.
		Button ok = (Button) warning.lookupButton(ButtonType.OK);
		robot.interact(ok::fire);

		// Genuine unsaved capture must leave the teacher in Capture.
		assertTrue(robot.lookup("#capture-workspace-mode").tryQuery().isPresent());
		assertTrue(questionCapturePane().hasAcceptedRegions());

		// The accepted context is still transient; no save occurred.
		assertTrue(repository.findById(question.getId()).orElseThrow().isSharedContextUnresolved());
	}

	@Test
	void dashboardSelectedAnswerCaptureTargetsQuestionAndRemainsSequential(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		Question first = captureQuestion(robot, "1");
		selectFirst(robot, "#curriculum-unit");
		selectFirst(robot, "#curriculum-topic");
		selectFirstFinalClassification(robot);
		Question second = captureQuestion(robot, "2");
		AtomicInteger dashboardReturns = new AtomicInteger();

		// Reflection receives its arguments as Object values, so give the callback its
		// functional-interface type before passing it through the varargs boundary.
		Runnable dashboardReturn = dashboardReturns::incrementAndGet;

		// Enter the same application-owned Answer workflow used by the Dashboard's
		// Complete Selected Answer action for one exact persisted Question.
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "startDashboardAnswerCapture", new Class<?>[] { Question.class, Runnable.class }, first,
					dashboardReturn);
			return null;
		}).get();
		ApplicationBusyOverlay applicationOverlay = (ApplicationBusyOverlay) primaryStage.getScene().getRoot();
		ComboBox<Question> preparedAnswerTarget = unansweredQuestions(robot);

		// The asynchronous entry is complete only when the exact
		// requested Question is selected and the overlay is idle.
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> evaluateOnFx(robot, () -> preparedAnswerTarget.getValue() != null
						&& preparedAnswerTarget.getValue().getId() == first.getId() && !applicationOverlay.isBusy()));
		ComboBox<Question> unanswered = unansweredQuestions(robot);
		Button returnDashboard = lookup(robot, "#return-corpus-dashboard", Button.class);
		Node classification = lookup(robot, "#classification-context", Node.class);

		// The selected Dashboard row, rather than merely the first Question in the
		// Exam,
		// must become the active Answer target.
		assertNotNull(unanswered.getValue());
		assertEquals(first.getId(), unanswered.getValue().getId());

		// Dashboard-owned Answer work exposes only the Answer task and keeps explicit
		// navigation back to Home available.
		assertFalse(classification.isVisible());
		assertFalse(classification.isManaged());
		assertFalse(questionCapturePane().isVisible());
		assertFalse(questionCapturePane().isManaged());
		assertTrue(answerCapturePane().isVisible());
		assertTrue(answerCapturePane().isManaged());
		assertTrue(returnDashboard.isVisible());
		assertTrue(returnDashboard.isManaged());

		// Persist an Answer through the pane's normal asynchronous save transition. The
		// regression concerns Dashboard ownership and queue advancement rather than PDF
		// region hit-testing, so the direct text-answer save avoids unrelated gestures.
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(answerCapturePane(), "saveAnswer", new Class<?>[] { Question.class, String.class }, first, "A");
			return null;
		}).get();

		// Saving the selected Question must continue with the next unanswered Question
		// rather than automatically returning to the Dashboard.
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> unanswered.getValue() != null && unanswered.getValue().getId() == second.getId());
		WaitForAsyncUtils.waitForFxEvents();
		assertEquals(0, dashboardReturns.get());
		assertEquals(second.getId(), unanswered.getValue().getId());
		assertTrue(returnDashboard.isVisible());
		assertTrue(robot.lookup("#capture-workspace-mode").tryQuery().isPresent());
		Question storedFirst = new SqliteQuestionRepository(new SqliteDatabase(databasePath)).findById(first.getId())
				.orElseThrow();
		assertTrue(storedFirst.hasAnswer());

		// Returning to the Dashboard remains an explicit user action after sequential
		// Answer capture has advanced.
		fireControl(robot, returnDashboard);
		WaitForAsyncUtils.waitForFxEvents();
		assertEquals(1, dashboardReturns.get());
		assertFalse(returnDashboard.isVisible());
		assertFalse(returnDashboard.isManaged());
	}

	@Test
	void deletingAnswerBookletCascadesAnswersAndManagedPdf(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		Question question = captureQuestion(robot, "1");
		ExamBooklet booklet = question.getBooklet();

		// Use genuinely different bytes so duplicate-content protection does not
		// obscure
		// the deletion workflow being exercised.
		Path answerSource = createPdf(databasePath.getParent().resolve("delete-answer-source.pdf"), 3);
		AnswerFile answerFile = (AnswerFile) invoke(application, "importAnswerBookletFromExamAssets",
				new Class<?>[] { Exam.class, Path.class, String.class, boolean.class, ApplicationConfig.class },
				booklet.getExam(), answerSource, "Delete Test Answers", false, applicationConfig);
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteExamWriter examWriter = new SqliteExamWriter(database);
		SqliteAnswerWriter answerWriter = new SqliteAnswerWriter(database, examWriter);
		answerWriter.assignAnswerFile(booklet, answerFile);
		answerWriter.insertAnswer(question, "Stored answer",
				List.of(new AnswerRegion(answerFile, 1, 0.10, 0.10, 0.70, 0.20)));
		PdfStore pdfStore = new PdfStore(new ManagedDataLayout(applicationConfig.dataRoot()), pdfDataRoot);
		Path managedPdf = pdfStore.resolve(answerFile.getSourceDocument().getRelativePath());
		assertTrue(Files.isRegularFile(managedPdf));
		fireControl(robot, "#change-exam-assets");
		WaitForAsyncUtils.waitForFxEvents();
		Button delete = lookup(robot, "#exam-assets-answer-delete-" + answerFile.getId(), Button.class);
		assertFalse(delete.isDisabled());

		// Deletion is destructive and therefore must enter the explicit confirmation
		// dialog before persistence changes.
		fireControlLater(delete);
		waitForDialogShowing(robot, "Delete Answer Booklet");
		fireDialogButton(robot, "Delete Answer Booklet");
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> answerWriter.findAnswerFiles(booklet.getExam()).stream()
				.noneMatch(file -> file.getId() == answerFile.getId()));
		assertNull(answerWriter.findAnswerFile(booklet));
		Question reloaded = new SqliteQuestionRepository(database).findById(question.getId()).orElseThrow();

		// The Question itself survives, but Answer metadata and the managed Answer
		// asset
		// are gone.
		assertFalse(reloaded.hasAnswer());
		assertFalse(Files.exists(managedPdf));
		assertTrue(robot.lookup("#exam-assets-answer-file-" + answerFile.getId()).tryQuery().isEmpty());
	}

	@Test
	void deletingQuestionBookletCascadesQuestionsAndManagedPdf(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		Question question = captureQuestion(robot, "1");
		ExamBooklet booklet = question.getBooklet();
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteExamWriter examWriter = new SqliteExamWriter(database);
		SqliteQuestionRepository questionRepository = new SqliteQuestionRepository(database);
		Path managedPdf = new PdfStore(pdfDataRoot).resolve(booklet.getSourceDocument().getRelativePath());
		assertTrue(Files.isRegularFile(managedPdf));
		assertTrue(questionRepository.findById(question.getId()).isPresent());
		fireControl(robot, "#change-exam-assets");
		WaitForAsyncUtils.waitForFxEvents();
		Button delete = lookup(robot, "#exam-assets-question-delete-" + booklet.getId(), Button.class);
		assertFalse(delete.isDisabled());

		// Schedule the ordinary control because its handler enters a modal confirmation
		// loop that the test thread must remain free to complete.
		fireControlLater(delete);
		waitForDialogShowing(robot, "Delete Question Booklet");
		fireDialogButton(robot, "Delete Booklet");
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> questionRepository.findById(question.getId()).isEmpty());

		// The booklet, its Question graph and its managed source must all disappear.
		assertTrue(
				examWriter.findAllExamBooklets().stream().noneMatch(candidate -> candidate.getId() == booklet.getId()));
		assertFalse(Files.exists(managedPdf));
		assertNull(examMetadataPane().getBooklet());
		assertTrue(robot.lookup("#exam-assets-question-booklet-" + booklet.getId()).tryQuery().isEmpty());
	}

	@Test
	void descriptorSearchResultsKeepCaptureLayoutStable(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);

		// Supply actual accepted Question content so the Descriptor
		// results and content previews participate in the same layout.
		robot.interact(() -> questionCapturePane().acceptSelection(
				new PdfWorkspacePane.RegionSelection(PdfWorkspacePane.DocumentMode.EXAM, 1, 0.10, 0.05, 0.70, 0.35)));
		fireControl(robot, "#add-question-region");
		robot.interact(() -> questionCapturePane().acceptSelection(
				new PdfWorkspacePane.RegionSelection(PdfWorkspacePane.DocumentMode.EXAM, 1, 0.10, 0.55, 0.70, 0.35)));
		fireControl(robot, "#add-question-region");
		WaitForAsyncUtils.waitForFxEvents();
		ScrollPane captureScroll = lookup(robot, "#capture-workspace-scroll", ScrollPane.class);
		Node classification = lookup(robot, "#classification-context", Node.class);
		ScrollPane partsScroll = field(questionCapturePane(), "regionsScrollPane", ScrollPane.class);
		VBox previewList = field(questionCapturePane(), "regionPreviewBox", VBox.class);
		TextField search = lookup(robot, "#curriculum-descriptor-search", TextField.class);
		Label status = lookup(robot, "#curriculum-descriptor-search-status", Label.class);
		ListView<DescriptorMatch> results = listView(robot, "#curriculum-descriptor-search-results");
		List<Node> originalPreviews = List.copyOf(previewList.getChildren());
		assertEquals(2, originalPreviews.size());
		assertTrue(partsScroll.isVisible());

		// The outer viewport must reserve scrollbar width regardless
		// of the number of matching Descriptors.
		assertEquals(ScrollPane.ScrollBarPolicy.ALWAYS, captureScroll.getVbarPolicy());

		// Case 1: a genuine asynchronous Descriptor search.
		robot.interact(() -> search.setText("Descriptor"));
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> evaluateOnFx(robot, () -> results.isVisible()
				&& !results.getItems().isEmpty() && captureScroll.getViewportBounds().getWidth() > 0));
		assertCaptureLayoutSettles(robot, captureScroll, classification, results, partsScroll);

		// Case 2: stress the result ListView with many long, wrapped
		// hierarchy paths while keeping the original search active.
		//
		// These synthetic matches are used only to exercise layout;
		// the genuine search and selection are tested separately.
		robot.interact(() -> {
			DescriptorMatch original = results.getItems().getFirst();
			List<DescriptorMatch> longMatches = new ArrayList<>();
			for (int i = 0; i < 40; i++) {
				String hierarchy = ("Unit One / Topic One / " + "Classification hierarchy with "
						+ "substantial descriptive wording / ").repeat(5) + "Descriptor " + i;
				longMatches.add(new DescriptorMatch(original.descriptor(), hierarchy));
			}
			results.getItems().setAll(longMatches);
			captureScroll.setMaxHeight(270.0);
		});
		WaitForAsyncUtils.waitForFxEvents();
		assertEquals(40, results.getItems().size());
		assertTrue(results.isVisible());
		assertCaptureLayoutSettles(robot, captureScroll, classification, results, partsScroll);

		// Case 3: change the available vertical viewport without
		// resizing the native Stage. This avoids headless framebuffer
		// enlargement issues encountered in earlier UI tests.
		robot.interact(() -> captureScroll.setMaxHeight(390.0));
		assertCaptureLayoutSettles(robot, captureScroll, classification, results, partsScroll);

		// Case 4: no results. The status remains visible and the
		// result ListView becomes unmanaged.
		robot.interact(() -> search.setText("unmatched-descriptor-sentinel-210"));
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> evaluateOnFx(robot, () -> "No matching Descriptors.".equals(status.getText())
						&& !results.isVisible() && !results.isManaged()));
		assertCaptureLayoutSettles(robot, captureScroll, classification, results, partsScroll);

		// Case 5: restore a genuine result and complete selection.
		robot.interact(() -> search.setText("Descriptor"));
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> evaluateOnFx(robot, () -> results.isVisible() && !results.getItems().isEmpty()));
		assertCaptureLayoutSettles(robot, captureScroll, classification, results, partsScroll);
		DescriptorMatch selected = results.getItems().getFirst();
		robot.interact(() -> {
			results.getSelectionModel().selectFirst();
			results.fireEvent(new KeyEvent(KeyEvent.KEY_PRESSED, "", "", KeyCode.ENTER, false, false, false, false));
		});

		// Issue #191: selection clears the search.
		assertEquals("", search.getText());
		assertFalse(results.isVisible());

		// Issue #189: selecting through search retains the code and
		// the authoritative classification hierarchy.
		TextField code = lookup(robot, "#curriculum-code", TextField.class);
		assertEquals(selected.descriptor().getCode(), code.getText());

		// The accepted Question previews must not be destroyed or
		// replaced merely because Descriptor search was displayed.
		assertEquals(originalPreviews, List.copyOf(previewList.getChildren()));
		assertEquals(ScrollPane.ScrollBarPolicy.ALWAYS, captureScroll.getVbarPolicy());
	}

	@Test
	void editingQuestionBookletUsesInspectionWithoutChangingCaptureBooklet(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet activeBooklet = examMetadataPane().getBooklet();
		fireControl(robot, "#change-exam-assets");
		WaitForAsyncUtils.waitForFxEvents();
		fireControl(robot, "#exam-assets-question-edit-" + activeBooklet.getId());
		WaitForAsyncUtils.waitForFxEvents();

		// Structural configuration opens the authoritative booklet for read-only
		// inspection but must not change capture identity.
		assertEquals(activeBooklet.getId(), examMetadataPane().getBooklet().getId());
		PdfWorkspacePane.DocumentMode displayedDocument = field(pdfWorkspace(), "displayedDocument",
				PdfWorkspacePane.DocumentMode.class);
		assertEquals(PdfWorkspacePane.DocumentMode.VIEWER, displayedDocument);
	}

	@Test
	void examAssetsCanAddAnswerBookletWithExplanationMetadata(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet booklet = examMetadataPane().getBooklet();

		// The successful Add path needs genuinely new content. Copying examPdf would
		// correctly trigger duplicate-content rejection instead.
		Path answerSource = createPdf(pdfDataRoot.resolve("marking-guide.pdf"), 3);
		fireControl(robot, "#change-exam-assets");
		WaitForAsyncUtils.waitForFxEvents();
		ExamAssetsPane examAssetsPane = field(application, "examAssetsPane", ExamAssetsPane.class);

		// Bypass only the native chooser. The rest of the real Exam/Assets editing
		// and application persistence workflow remains under test.
		robot.interact(() -> {
			try {
				invoke(examAssetsPane, "beginAnswerBookletAdd", new Class<?>[] { Path.class }, answerSource);
			} catch (Exception exception) {
				throw new RuntimeException(exception);
			}
		});
		TextField name = lookup(robot, "#exam-assets-new-answer-name", TextField.class);
		CheckBox explanations = lookup(robot, "#exam-assets-new-answer-explanations", CheckBox.class);
		Button save = lookup(robot, "#exam-assets-new-answer-save", Button.class);
		robot.interact(() -> name.setText("Marking Guide"));
		fireControl(robot, explanations);
		assertFalse(save.isDisabled());
		fireControl(robot, save);
		WaitForAsyncUtils.waitForFxEvents();
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteExamWriter examWriter = new SqliteExamWriter(database);
		SqliteAnswerWriter answerWriter = new SqliteAnswerWriter(database, examWriter);
		List<AnswerFile> answerFiles = answerWriter.findAnswerFiles(booklet.getExam());
		assertEquals(1, answerFiles.size());
		AnswerFile stored = answerFiles.getFirst();
		assertEquals("Marking Guide", stored.getName());
		assertTrue(stored.hasAnswerExplanations());
		ManagedDataLayout managedDataLayout = new ManagedDataLayout(applicationConfig.dataRoot());
		Path expectedPath = managedDataLayout.examDirectory(booklet.getExam().getSubject().getName(),
				booklet.getExam().getProvider().getName(), booklet.getExam().getYear(), booklet.getExam().getName())
				.resolve(answerSource.getFileName());
		assertTrue(Files.isRegularFile(expectedPath));
		assertEquals(managedDataLayout.relativePath(expectedPath), stored.getSourceDocument().getRelativePath());

		// The normal persisted Answer row replaces the temporary editor after Save.
		CheckBox persistedExplanations = lookup(robot, "#exam-assets-answer-explanations-" + stored.getId(),
				CheckBox.class);
		assertTrue(persistedExplanations.isSelected());
		@SuppressWarnings("unchecked")
		ComboBox<Object> answerChoice = lookup(robot, "#exam-assets-question-answer-" + booklet.getId(),
				ComboBox.class);

		// Reloading the Exam after creation must also publish the new asset immediately
		// to Question-booklet assignment choices.
		assertTrue(answerChoice.getItems().stream().anyMatch(item -> "Marking Guide".equals(item.toString())));
	}

	@Test
	void examAssetsCanAddQuestionBookletAndEnterInspection(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet activeBooklet = examMetadataPane().getBooklet();

		// Paper 2 must represent genuinely new source content. A byte-for-byte copy of
		// the active booklet is deliberately rejected by duplicate-content protection.
		Path questionSource = createPdf(pdfDataRoot.resolve("paper2.pdf"), 4);
		fireControl(robot, "#change-exam-assets");
		WaitForAsyncUtils.waitForFxEvents();
		ExamAssetsPane examAssetsPane = field(application, "examAssetsPane", ExamAssetsPane.class);

		// Bypass only the native FileChooser. The real pending-editor, persistence,
		// reload and inspection workflow remains under test.
		robot.interact(() -> {
			try {
				invoke(examAssetsPane, "beginQuestionBookletAdd", new Class<?>[] { Path.class }, questionSource);
			} catch (Exception exception) {
				throw new RuntimeException(exception);
			}
		});
		WaitForAsyncUtils.waitForFxEvents();
		PdfWorkspacePane.DocumentMode pendingDocument = field(pdfWorkspace(), "displayedDocument",
				PdfWorkspacePane.DocumentMode.class);

		// Inspection begins before Save so Expected Questions can be entered while the
		// selected source booklet is visible.
		assertEquals(PdfWorkspacePane.DocumentMode.VIEWER, pendingDocument);

		// Merely inspecting the proposed source must not activate it for capture.
		assertEquals(activeBooklet.getId(), examMetadataPane().getBooklet().getId());
		@SuppressWarnings("unchecked")
		ComboBox<String> name = lookup(robot, "#exam-assets-new-question-name", ComboBox.class);
		RadioButton written = lookup(robot, "#exam-assets-new-question-format-written", RadioButton.class);
		TextField expected = lookup(robot, "#exam-assets-new-question-expected", TextField.class);
		Button save = lookup(robot, "#exam-assets-new-question-save", Button.class);
		robot.interact(() -> {
			name.getEditor().setText("Paper 2");

			// Three-digit values are outside the agreed expected-count range.
			expected.setText("100");
		});
		fireControl(robot, written);
		assertTrue(save.isDisabled());
		robot.interact(() -> expected.setText("12"));
		assertFalse(save.isDisabled());
		fireControl(robot, save);
		WaitForAsyncUtils.waitForFxEvents();
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteExamWriter examWriter = new SqliteExamWriter(database);
		List<ExamBooklet> booklets = examWriter.findExamBooklets(activeBooklet.getExam());
		ExamBooklet created = booklets.stream().filter(booklet -> "Paper 2".equals(booklet.getName())).findFirst()
				.orElseThrow();
		assertEquals(ExamBookletQuestionFormat.WRITTEN_RESPONSE, created.getQuestionFormat());
		assertEquals(Integer.valueOf(12), created.getExpectedQuestionCount());
		assertNotNull(created.getSourceDocument().getContentSha256());
		ManagedDataLayout managedDataLayout = new ManagedDataLayout(applicationConfig.dataRoot());
		Path expectedPath = managedDataLayout.examDirectory(created.getExam().getSubject().getName(),
				created.getExam().getProvider().getName(), created.getExam().getYear(), created.getExam().getName())
				.resolve(questionSource.getFileName());
		assertTrue(Files.isRegularFile(expectedPath));
		assertEquals(managedDataLayout.relativePath(expectedPath), created.getSourceDocument().getRelativePath());
		RadioButton selected = lookup(robot, "#exam-assets-question-select-" + created.getId(), RadioButton.class);
		assertTrue(selected.isSelected());

		// Inspection must not silently replace the authoritative capture booklet.
		assertEquals(activeBooklet.getId(), examMetadataPane().getBooklet().getId());
		PdfWorkspacePane.DocumentMode displayedDocument = field(pdfWorkspace(), "displayedDocument",
				PdfWorkspacePane.DocumentMode.class);

		// Newly persisted Question booklets enter read-only inspection immediately.
		assertEquals(PdfWorkspacePane.DocumentMode.VIEWER, displayedDocument);
		Button useSelected = lookup(robot, "#exam-assets-use-selected-booklet", Button.class);
		assertFalse(useSelected.isDisabled());
		fireControl(robot, useSelected);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> examMetadataPane().getBooklet() != null
				&& examMetadataPane().getBooklet().getId() == created.getId());
		WaitForAsyncUtils.waitForFxEvents();

		// Capture activation must resolve the newly persisted data-root-relative
		// source,
		// not reinterpret it beneath the former PDF root.
		assertEquals(created.getId(), examMetadataPane().getBooklet().getId());
		assertEquals(PdfWorkspacePane.DocumentMode.EXAM, pdfWorkspace().getDisplayedDocument());
	}

	@Test
	void examAssetsCanCorrectAndReloadAssessment(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		fireControl(robot, "#change-exam-assets");
		WaitForAsyncUtils.waitForFxEvents();
		@SuppressWarnings("unchecked")
		ComboBox<String> assessment = lookup(robot, "#exam-assets-assessment", ComboBox.class);
		Button edit = lookup(robot, "#exam-assets-edit", Button.class);
		Button save = lookup(robot, "#exam-assets-save", Button.class);

		// Existing metadata is protected and there is initially nothing to save.
		assertTrue(assessment.isDisabled());
		assertTrue(save.isDisabled());
		fireControl(robot, edit);

		// Entering Edit alone is not a data change.
		assertFalse(assessment.isDisabled());
		assertTrue(save.isDisabled());
		robot.interact(() -> assessment.getEditor().setText("Topic Test 1"));

		// Save becomes available only after the staged value differs from persistence.
		assertFalse(save.isDisabled());
		robot.interact(() -> assessment.getEditor().setText("External Assessment"));

		// Reverting the edit to the persisted value removes the dirty state.
		assertTrue(save.isDisabled());
		robot.interact(() -> assessment.getEditor().setText("Topic Test 1"));
		assertFalse(save.isDisabled());
		fireControl(robot, save);
		WaitForAsyncUtils.waitForFxEvents();
		assertEquals("Topic Test 1", assessment.getValue());
		assertTrue(assessment.isDisabled());
		assertTrue(save.isDisabled());
		ComboBox<Subject> subjects = comboBox(robot, "#curriculum-subject");
		Subject workingSubject = subjects.getValue();
		SqliteExamWriter writer = new SqliteExamWriter(new SqliteDatabase(databasePath));
		Exam reloaded = writer.findExamByProviderAndYear(workingSubject, "QCAA", 2024);

		// A fresh repository read proves Save corrected persistence rather than merely
		// changing the visible editor.
		assertNotNull(reloaded);
		assertEquals("Topic Test 1", reloaded.getName());
	}

	@Test
	void examAssetsCanCreateNewExamWithoutDuplicateSubjectSelector(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		fireControl(robot, "#change-exam-assets");
		WaitForAsyncUtils.waitForFxEvents();
		Exam existingExam = examMetadataPane().getBooklet().getExam();
		Node workspace = lookup(robot, "#exam-assets-workspace", Node.class);
		Node workingSubjectContext = lookup(robot, "#working-subject-context", Node.class);
		Button addNewExam = lookup(robot, "#exam-assets-add-new-exam", Button.class);
		@SuppressWarnings("unchecked")
		ComboBox<Exam> examSelector = lookup(robot, "#exam-assets-exam", ComboBox.class);
		@SuppressWarnings("unchecked")
		ComboBox<String> provider = lookup(robot, "#exam-assets-provider", ComboBox.class);
		@SuppressWarnings("unchecked")
		ComboBox<Integer> year = lookup(robot, "#exam-assets-year", ComboBox.class);
		@SuppressWarnings("unchecked")
		ComboBox<String> assessment = lookup(robot, "#exam-assets-assessment", ComboBox.class);
		Button clear = lookup(robot, "#exam-assets-new-exam-clear", Button.class);
		Button save = lookup(robot, "#exam-assets-new-exam-save", Button.class);
		Button cancel = lookup(robot, "#exam-assets-new-exam-cancel", Button.class);
		HBox newExamActions = lookup(robot, "#exam-assets-new-exam-actions", HBox.class);
		VBox examSection = lookup(robot, "#exam-assets-exam-section", VBox.class);
		Button addQuestion = lookup(robot, "#exam-assets-add-question-booklet", Button.class);
		Button addAnswer = lookup(robot, "#exam-assets-add-answer-booklet", Button.class);

		// Working Subject remains permanent application context rather than becoming a
		// second selector owned by New Exam.
		assertFalse(isDescendantOf(workingSubjectContext, workspace));
		fireControl(robot, addNewExam);
		WaitForAsyncUtils.waitForFxEvents();
		assertTrue(examSelector.isDisabled());
		assertFalse(provider.isDisabled());
		assertFalse(year.isDisabled());
		assertFalse(assessment.isDisabled());
		assertTrue(addQuestion.isDisabled());
		assertTrue(addAnswer.isDisabled());
		assertTrue(save.isDisabled());
		Label state = lookup(robot, "#exam-assets-state", Label.class);
		assertEquals("NEW EXAM", state.getText());

		// Clear, Cancel and Save Exam operate on the EXAM transaction and therefore
		// belong inside the bordered EXAM section rather than below all asset sections.
		assertTrue(isDescendantOf(newExamActions, examSection));
		assertEquals(newExamActions, clear.getParent());
		assertEquals(newExamActions, cancel.getParent());
		assertEquals(newExamActions, save.getParent());
		robot.interact(() -> {
			provider.getEditor().setText("QCAA");
			year.getSelectionModel().select(Integer.valueOf(2023));
			assessment.getEditor().setText("Temporary Exam");
		});
		assertFalse(save.isDisabled());

		// Clear remains inside the New Exam transaction and removes all staged identity
		// values without restoring the previous Exam.
		fireControl(robot, clear);
		assertTrue(provider.getEditor().getText().isBlank());
		assertNull(year.getValue());
		assertTrue(assessment.getEditor().getText().isBlank());
		assertTrue(save.isDisabled());
		robot.interact(() -> {
			provider.getEditor().setText("QCAA");
			year.getSelectionModel().select(Integer.valueOf(2023));
			assessment.getEditor().setText("Mock Exam");
		});
		assertFalse(save.isDisabled());
		fireControl(robot, save);
		WaitForAsyncUtils.waitForFxEvents();
		Exam selected = examSelector.getValue();
		assertNotNull(selected);
		assertNotEquals(existingExam.getId(), selected.getId());
		assertEquals(2023, selected.getYear());
		assertEquals("QCAA", selected.getProvider().getName());
		assertEquals("Mock Exam", selected.getName());
		assertEquals("State: ACTIVE", state.getText());

		// Once the Exam has a real persistent identity its ordinary asset workflows
		// become immediately available.
		assertFalse(addQuestion.isDisabled());
		assertFalse(addAnswer.isDisabled());
		ComboBox<Subject> subjects = comboBox(robot, "#curriculum-subject");
		SqliteExamWriter writer = new SqliteExamWriter(new SqliteDatabase(databasePath));
		Exam reloaded = writer.findExamByProviderAndYear(subjects.getValue(), "QCAA", 2023);

		// A fresh repository lookup proves Save Exam created the authoritative Exam
		// rather than only adding a selector item.
		assertNotNull(reloaded);
		assertEquals("Mock Exam", reloaded.getName());
	}

	@Test
	void examAssetsCanEditQuestionBookletMetadata(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet original = examMetadataPane().getBooklet();
		assertNotNull(original);
		fireControl(robot, "#change-exam-assets");
		WaitForAsyncUtils.waitForFxEvents();
		@SuppressWarnings("unchecked")
		ComboBox<String> name = lookup(robot, "#exam-assets-question-name-" + original.getId(), ComboBox.class);
		RadioButton written = lookup(robot, "#exam-assets-question-format-written-" + original.getId(),
				RadioButton.class);
		RadioButton mcq = lookup(robot, "#exam-assets-question-format-mcq-" + original.getId(), RadioButton.class);
		RadioButton both = lookup(robot, "#exam-assets-question-format-both-" + original.getId(), RadioButton.class);
		HBox formatRow = lookup(robot, "#exam-assets-question-format-row-" + original.getId(), HBox.class);

		// MCQ, Written Response and Both are alternative values for one field and must
		// therefore occupy one compact horizontal row rather than three vertical rows.
		assertEquals(formatRow, mcq.getParent());
		assertEquals(formatRow, written.getParent());
		assertEquals(formatRow, both.getParent());
		assertEquals(3, formatRow.getChildren().size());
		TextField expected = lookup(robot, "#exam-assets-question-expected-" + original.getId(), TextField.class);
		Button edit = lookup(robot, "#exam-assets-question-edit-" + original.getId(), Button.class);
		Button save = lookup(robot, "#exam-assets-question-save-" + original.getId(), Button.class);

		// Persisted structural metadata starts protected and Save has no work to do.
		assertTrue(name.isDisabled());
		assertTrue(written.isDisabled());
		assertTrue(expected.isDisabled());
		assertTrue(save.isDisabled());
		fireControl(robot, edit);

		// Entering Edit alone must not create a dirty row.
		assertFalse(name.isDisabled());
		assertFalse(written.isDisabled());
		assertFalse(expected.isDisabled());
		assertTrue(save.isDisabled());
		robot.interact(() -> name.getEditor().setText("Paper 1"));
		fireControl(robot, written);
		robot.interact(() -> expected.setText("10"));
		assertFalse(save.isDisabled());
		fireControl(robot, save);
		WaitForAsyncUtils.waitForFxEvents();
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteExamWriter writer = new SqliteExamWriter(database);
		ExamBooklet reloaded = writer.findExamBooklets(original.getExam()).stream()
				.filter(booklet -> booklet.getId() == original.getId()).findFirst().orElseThrow();

		// A fresh persistence read proves that all three editable structural values
		// were committed under the original booklet identity and source document.
		assertEquals("Paper 1", reloaded.getName());
		assertEquals(ExamBookletQuestionFormat.WRITTEN_RESPONSE, reloaded.getQuestionFormat());
		assertEquals(Integer.valueOf(10), reloaded.getExpectedQuestionCount());
		assertEquals(original.getSourceDocument().getId(), reloaded.getSourceDocument().getId());

		// Because this was the active booklet, Capture context must also hold the
		// authoritative replacement object rather than its stale pre-edit snapshot.
		assertEquals("Paper 1", examMetadataPane().getBooklet().getName());
		assertEquals(ExamBookletQuestionFormat.WRITTEN_RESPONSE, examMetadataPane().getBooklet().getQuestionFormat());

		// Saving booklet metadata deliberately leaves the user in Exam/Assets. Verify
		// the rebuilt row shows the authoritative persisted values rather than looking
		// for Capture-only controls that are not currently in the scene graph.
		assertTrue(robot.lookup("#exam-assets-workspace").tryQuery().isPresent());
		@SuppressWarnings("unchecked")
		ComboBox<String> reloadedName = lookup(robot, "#exam-assets-question-name-" + original.getId(), ComboBox.class);
		RadioButton reloadedWritten = lookup(robot, "#exam-assets-question-format-written-" + original.getId(),
				RadioButton.class);
		TextField reloadedExpected = lookup(robot, "#exam-assets-question-expected-" + original.getId(),
				TextField.class);
		assertEquals("Paper 1", reloadedName.getValue());
		assertTrue(reloadedWritten.isSelected());
		assertEquals("10", reloadedExpected.getText());

		// The rebuilt row returns to protected view mode after its successful save.
		assertTrue(reloadedName.isDisabled());
		assertTrue(reloadedWritten.isDisabled());
		assertTrue(reloadedExpected.isDisabled());
	}

	@Test
	void examAssetsCanRemoveMetadataSuggestionsWithoutChangingExam(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet activeBooklet = examMetadataPane().getBooklet();
		Exam originalExam = activeBooklet.getExam();
		ExamAssetsPane examAssetsPane = field(application, "examAssetsPane", ExamAssetsPane.class);
		ExamMetadataOptionsRepository optionsRepository = field(examAssetsPane, "optionsRepository",
				ExamMetadataOptionsRepository.class);
		String persistedProvider = originalExam.getProvider().getName();
		String persistedAssessment = originalExam.getName();

		// Start with both local suggestions removed. Opening the authoritative Exam
		// must
		// repopulate them even though no new Exam metadata is being saved.
		optionsRepository.removeProvider(persistedProvider);
		optionsRepository.removeAssessment(persistedAssessment);
		assertFalse(optionsRepository.getProviders().stream().anyMatch(persistedProvider::equalsIgnoreCase));
		assertFalse(optionsRepository.getAssessments().stream().anyMatch(persistedAssessment::equalsIgnoreCase));
		fireControl(robot, "#change-exam-assets");
		WaitForAsyncUtils.waitForFxEvents();
		@SuppressWarnings("unchecked")
		ComboBox<String> provider = lookup(robot, "#exam-assets-provider", ComboBox.class);
		@SuppressWarnings("unchecked")
		ComboBox<String> assessment = lookup(robot, "#exam-assets-assessment", ComboBox.class);
		Button edit = lookup(robot, "#exam-assets-edit", Button.class);
		Button cancel = lookup(robot, "#exam-assets-cancel", Button.class);

		// Loading persisted metadata must backfill missing local suggestions.
		assertTrue(optionsRepository.getProviders().stream().anyMatch(persistedProvider::equalsIgnoreCase));
		assertTrue(optionsRepository.getAssessments().stream().anyMatch(persistedAssessment::equalsIgnoreCase));
		assertTrue(provider.getItems().stream().anyMatch(persistedProvider::equalsIgnoreCase));
		assertTrue(assessment.getItems().stream().anyMatch(persistedAssessment::equalsIgnoreCase));
		assertEquals(persistedProvider, provider.getEditor().getText());
		assertEquals(persistedAssessment, assessment.getEditor().getText());
		fireControl(robot, edit);
		ContextMenu providerMenu = provider.getEditor().getContextMenu();
		assertNotNull(providerMenu);
		ContextMenuEvent providerRequest = new ContextMenuEvent(ContextMenuEvent.CONTEXT_MENU_REQUESTED, 0.0, 0.0, 0.0,
				0.0, false, null);
		EventHandler<? super ContextMenuEvent> providerContextHandler = provider.getEditor()
				.getOnContextMenuRequested();
		assertNotNull(providerContextHandler);
		robot.interact(() -> {

			// Invoke the production context-menu handler directly so the regression covers
			// the right-click action without depending on native popup timing under Xvfb.
			providerContextHandler.handle(providerRequest);
		});
		assertTrue(providerRequest.isConsumed());
		MenuItem removeProvider = providerMenu.getItems().getFirst();
		assertEquals("Remove from suggestions", removeProvider.getText());
		assertFalse(removeProvider.isDisable());
		robot.interact(removeProvider::fire);
		WaitForAsyncUtils.waitForFxEvents();
		assertFalse(optionsRepository.getProviders().stream().anyMatch(persistedProvider::equalsIgnoreCase));
		assertFalse(provider.getItems().stream().anyMatch(persistedProvider::equalsIgnoreCase));

		// Removing the reusable suggestion must not alter the authoritative value shown
		// for the currently loaded Exam.
		assertEquals(persistedProvider, provider.getEditor().getText());
		ContextMenu assessmentMenu = assessment.getEditor().getContextMenu();
		assertNotNull(assessmentMenu);
		ContextMenuEvent assessmentRequest = new ContextMenuEvent(ContextMenuEvent.CONTEXT_MENU_REQUESTED, 0.0, 0.0,
				0.0, 0.0, false, null);
		EventHandler<? super ContextMenuEvent> assessmentContextHandler = assessment.getEditor()
				.getOnContextMenuRequested();
		assertNotNull(assessmentContextHandler);
		robot.interact(() -> {

			// Assessment must expose the same explicit context-menu removal path.
			assessmentContextHandler.handle(assessmentRequest);
		});
		assertTrue(assessmentRequest.isConsumed());
		MenuItem removeAssessment = assessmentMenu.getItems().getFirst();
		assertEquals("Remove from suggestions", removeAssessment.getText());
		assertFalse(removeAssessment.isDisable());
		robot.interact(removeAssessment::fire);
		WaitForAsyncUtils.waitForFxEvents();
		assertFalse(optionsRepository.getAssessments().stream().anyMatch(persistedAssessment::equalsIgnoreCase));
		assertFalse(assessment.getItems().stream().anyMatch(persistedAssessment::equalsIgnoreCase));
		assertEquals(persistedAssessment, assessment.getEditor().getText());
		SqliteExamWriter writer = new SqliteExamWriter(new SqliteDatabase(databasePath));
		Exam persisted = writer.findExamByProviderAndYear(originalExam.getSubject(), persistedProvider,
				originalExam.getYear());
		assertNotNull(persisted);

		// Suggestion removal is local preference maintenance only. SQLite Exam metadata
		// must remain unchanged throughout the operation.
		assertEquals(persistedAssessment, persisted.getName());
		fireControl(robot, cancel);
		WaitForAsyncUtils.waitForFxEvents();

		// Cancel reloads the authoritative persisted Exam. Because both values are now
		// absent locally, that reload must restore them to the suggestion cache.
		assertTrue(optionsRepository.getProviders().stream().anyMatch(persistedProvider::equalsIgnoreCase));
		assertTrue(optionsRepository.getAssessments().stream().anyMatch(persistedAssessment::equalsIgnoreCase));
		assertTrue(provider.getItems().stream().anyMatch(persistedProvider::equalsIgnoreCase));
		assertTrue(assessment.getItems().stream().anyMatch(persistedAssessment::equalsIgnoreCase));
		assertEquals(persistedProvider, provider.getEditor().getText());
		assertEquals(persistedAssessment, assessment.getEditor().getText());
	}

	@Test
	void examAssetsCanViewQuestionAndAnswerBookletsWithoutChangingCaptureBooklet(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet activeBooklet = examMetadataPane().getBooklet();
		assertNotNull(activeBooklet);

		// Create one persisted AnswerFile so this test exercises both asset types in
		// the real Exam/Assets hierarchy.
		Question question = captureQuestion(robot, "1");
		openAnswerPdfForTest(question);

		// Answer persistence shares the same Exam writer because both operate on the
		// authoritative Exam/source-document hierarchy.
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteExamWriter examWriter = new SqliteExamWriter(database);
		SqliteAnswerWriter answerWriter = new SqliteAnswerWriter(database, examWriter);
		AnswerFile answerFile = answerWriter.findAnswerFiles(activeBooklet.getExam()).getFirst();
		fireControl(robot, "#change-exam-assets");
		WaitForAsyncUtils.waitForFxEvents();
		Node examAssets = lookup(robot, "#exam-assets-workspace", Node.class);
		Button questionView = lookup(robot, "#exam-assets-question-view-" + activeBooklet.getId(), Button.class);
		fireControl(robot, questionView);
		WaitForAsyncUtils.waitForFxEvents();

		// View uses the shared read-only PDF mode while leaving Exam/Assets visible.
		assertEquals(PdfWorkspacePane.DocumentMode.VIEWER, pdfWorkspace().getDisplayedDocument());
		assertTrue(examAssets.getScene() != null);
		assertTrue(robot.lookup("#exam-assets-workspace").tryQuery().isPresent());

		// Inspection must not silently replace the active capture booklet.
		assertEquals(activeBooklet.getId(), examMetadataPane().getBooklet().getId());
		Button answerView = lookup(robot, "#exam-assets-answer-view-" + answerFile.getId(), Button.class);
		fireControl(robot, answerView);
		WaitForAsyncUtils.waitForFxEvents();

		// Answer assets use the same VIEWER mode rather than entering Answer capture.
		assertEquals(PdfWorkspacePane.DocumentMode.VIEWER, pdfWorkspace().getDisplayedDocument());
		assertTrue(robot.lookup("#exam-assets-workspace").tryQuery().isPresent());
		assertEquals(activeBooklet.getId(), examMetadataPane().getBooklet().getId());
	}

	@Test
	void examAssetsPrimarySectionsOwnTheirHeadingsAndControls(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		fireControl(robot, "#change-exam-assets");
		WaitForAsyncUtils.waitForFxEvents();
		VBox examSection = lookup(robot, "#exam-assets-exam-section", VBox.class);
		VBox questionSection = lookup(robot, "#exam-assets-question-section", VBox.class);
		VBox answerSection = lookup(robot, "#exam-assets-answer-section", VBox.class);
		Node examHeading = lookup(robot, "#exam-assets-exam-section-heading", Node.class);
		Node questionHeading = lookup(robot, "#exam-assets-question-section-heading", Node.class);
		Node answerHeading = lookup(robot, "#exam-assets-answer-section-heading", Node.class);
		HBox questionHeadingRow = lookup(robot, "#exam-assets-question-section-heading-row", HBox.class);
		HBox answerHeadingRow = lookup(robot, "#exam-assets-answer-section-heading-row", HBox.class);
		Node examSelector = lookup(robot, "#exam-assets-exam", Node.class);
		Node examDetails = lookup(robot, "#exam-assets-details-section", Node.class);
		Node questionBooklets = lookup(robot, "#exam-assets-question-booklets", Node.class);
		Button addQuestionBooklet = lookup(robot, "#exam-assets-add-question-booklet", Button.class);
		Node answerBooklets = lookup(robot, "#exam-assets-answer-booklets", Node.class);
		Button addAnswerBooklet = lookup(robot, "#exam-assets-add-answer-booklet", Button.class);

		// Each logical area owns its heading, contents and section-specific actions
		// inside the same bordered container.
		assertTrue(isDescendantOf(examHeading, examSection));
		assertTrue(isDescendantOf(examSelector, examSection));
		assertTrue(isDescendantOf(examDetails, examSection));
		assertTrue(isDescendantOf(questionHeading, questionSection));
		assertTrue(isDescendantOf(questionBooklets, questionSection));
		assertTrue(isDescendantOf(addQuestionBooklet, questionSection));
		assertTrue(isDescendantOf(answerHeading, answerSection));
		assertTrue(isDescendantOf(answerBooklets, answerSection));
		assertTrue(isDescendantOf(addAnswerBooklet, answerSection));

		// Section creation actions share the heading row rather than using a separate
		// action row below the persisted asset rows.
		assertEquals(questionHeadingRow, questionHeading.getParent());
		assertEquals(questionHeadingRow, addQuestionBooklet.getParent());
		assertEquals(answerHeadingRow, answerHeading.getParent());
		assertEquals(answerHeadingRow, addAnswerBooklet.getParent());

		// The primary section itself owns the visible border; individual persisted
		// asset rows may retain their own more local borders.
		assertTrue(examSection.getStyle().contains("-fx-border-width: 1"));
		assertTrue(questionSection.getStyle().contains("-fx-border-width: 1"));
		assertTrue(answerSection.getStyle().contains("-fx-border-width: 1"));
	}

	@Test
	void examAssetsQuestionCaptureScopesQueueToSelectedMockBooklet(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet externalBooklet = examMetadataPane().getBooklet();
		Exam externalExam = externalBooklet.getExam();
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteExamWriter writer = new SqliteExamWriter(database);
		SqliteExamImporter importer = new SqliteExamImporter(database, writer);
		SqliteQuestionRepository repository = new SqliteQuestionRepository(database);
		CurriculumNode classification = field(application, "curriculumSelectionModel", CurriculumSelectionModel.class)
				.getClassification();

		// Persist incomplete metadata under External Assessment.
		Question externalQuestion = repository.save(externalBooklet, "1", "", 1, List.of(), classification, false, null,
				null, QuestionResponseType.WRITTEN_RESPONSE);
		PdfStore store = new PdfStore(new ManagedDataLayout(applicationConfig.dataRoot()),
				applicationConfig.pdfDataRoot());
		Path mockSource = createPdf(pdfDataRoot.resolve("mock-mcq-source.pdf"), 3);
		Path mockStored = store.importExamPdf(mockSource, externalExam.getSubject().getName(),
				externalExam.getProvider().getName(), externalExam.getYear(), "Mock Examination");
		ExamBooklet mockMcq = importer.importExam(externalExam.getSubject(), externalExam.getProvider().getName(),
				externalExam.getYear(), "Mock Examination", "MCQ", store.relativePath(mockStored),
				ExamBookletQuestionFormat.MULTIPLE_CHOICE);
		Question mockQuestion = repository.save(mockMcq, "1", "", 1, List.of(), classification, false, null, null,
				QuestionResponseType.MULTIPLE_CHOICE);

		// Add a second booklet under the SAME Mock examination.
		Path mockPaper1Source = createPdf(pdfDataRoot.resolve("mock-paper1-source.pdf"), 4);
		Path mockPaper1Stored = store.importExamPdf(mockPaper1Source, externalExam.getSubject().getName(),
				externalExam.getProvider().getName(), externalExam.getYear(), "Mock Examination");
		ExamBooklet mockPaper1 = importer.importExam(externalExam.getSubject(), externalExam.getProvider().getName(),
				externalExam.getYear(), "Mock Examination", "Paper 1", store.relativePath(mockPaper1Stored),
				ExamBookletQuestionFormat.WRITTEN_RESPONSE);
		repository.save(mockPaper1, "1", "", 1, List.of(), classification, false, null, null,
				QuestionResponseType.WRITTEN_RESPONSE);

		// Sample Examination is a third distinct persisted Exam.
		Path sampleSource = createPdf(pdfDataRoot.resolve("sample-mcq-source.pdf"), 5);
		Path sampleStored = store.importExamPdf(sampleSource, externalExam.getSubject().getName(),
				externalExam.getProvider().getName(), externalExam.getYear(), "Sample Examination");
		ExamBooklet sampleMcq = importer.importExam(externalExam.getSubject(), externalExam.getProvider().getName(),
				externalExam.getYear(), "Sample Examination", "MCQ", store.relativePath(sampleStored),
				ExamBookletQuestionFormat.MULTIPLE_CHOICE);
		repository.save(sampleMcq, "1", "", 1, List.of(), classification, false, null, null,
				QuestionResponseType.MULTIPLE_CHOICE);

		// Enter the real Exam/Assets workflow.
		fireControl(robot, "#change-exam-assets");
		@SuppressWarnings("unchecked")
		ComboBox<Exam> examSelector = lookup(robot, "#exam-assets-exam", ComboBox.class);
		robot.interact(() -> {
			Exam selectedMock = examSelector.getItems().stream()
					.filter(exam -> exam.getId() == mockMcq.getExam().getId()).findFirst().orElseThrow();
			examSelector.getSelectionModel().select(selectedMock);
		});
		WaitForAsyncUtils.waitForFxEvents();
		RadioButton mockSelection = lookup(robot, "#exam-assets-question-select-" + mockMcq.getId(), RadioButton.class);
		fireControl(robot, mockSelection);
		Button useSelected = lookup(robot, "#exam-assets-use-selected-booklet", Button.class);
		assertFalse(useSelected.isDisabled());
		fireControl(robot, useSelected);
		ComboBox<Question> imported = comboBox(robot, "#imported-question");

		// Wait for the real asynchronous PDF and corpus loading,
		// not merely for the entry button to have fired.
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> evaluateOnFx(robot,
						() -> examMetadataPane().getBooklet() != null
								&& examMetadataPane().getBooklet().getId() == mockMcq.getId()
								&& pdfWorkspace().getDisplayedDocument() == PdfWorkspacePane.DocumentMode.EXAM
								&& imported.getItems().size() == 1
								&& imported.getItems().getFirst().getId() == mockQuestion.getId()));
		assertEquals(mockMcq.getId(), examMetadataPane().getBooklet().getId());
		assertEquals("Mock Examination", examMetadataPane().getBooklet().getExam().getName());

		// The queue must contain exactly one Question: Mock MCQ.
		assertEquals(List.of(mockQuestion.getId()), imported.getItems().stream().map(Question::getId).toList());
		assertFalse(imported.getItems().stream().anyMatch(question -> question.getId() == externalQuestion.getId()));
		Label queueLabel = lookup(robot, "#imported-question-queue-label", Label.class);
		assertEquals("Question(s) awaiting capture — QCAA 2024 — Mock Examination — MCQ", queueLabel.getText());

		// The initial capture PDF and imported queue must agree
		// on the persisted booklet identity.
		assertTrue(imported.getItems().stream().allMatch(question -> question.getBooklet().getId() == mockMcq.getId()));
	}

	@Test
	void examAssetsRejectsAnswerContentAlreadyManagedAsQuestionPdf(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet existing = examMetadataPane().getBooklet();
		Path managedQuestionPdf = new PdfStore(pdfDataRoot).resolve(existing.getSourceDocument().getRelativePath());
		Path externalCopy = databasePath.getParent().resolve("different-answer-filename.pdf");
		Files.copy(managedQuestionPdf, externalCopy);
		fireControl(robot, "#change-exam-assets");
		WaitForAsyncUtils.waitForFxEvents();
		ExamAssetsPane examAssetsPane = field(application, "examAssetsPane", ExamAssetsPane.class);
		robot.interact(() -> {
			try {
				invoke(examAssetsPane, "beginAnswerBookletAdd", new Class<?>[] { Path.class }, externalCopy);
			} catch (Exception exception) {
				throw new RuntimeException(exception);
			}
		});
		TextField name = lookup(robot, "#exam-assets-new-answer-name", TextField.class);
		Button save = lookup(robot, "#exam-assets-new-answer-save", Button.class);
		robot.interact(() -> name.setText("Duplicate Answers"));
		assertFalse(save.isDisabled());

		// The content hash is already owned by the Question source. Add Answer must
		// surface that conflict rather than create another managed source.
		fireControlLater(save);
		waitForDialogShowing(robot, "Exam / Assets");
		DialogPane dialog = showingDialogPane(robot, "Exam / Assets");
		assertEquals("Answer booklet could not be added.", dialog.getHeaderText());
		assertTrue(dialog.getContentText().contains("already managed"));
		fireDialogButton(robot, "OK");
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteAnswerWriter answerWriter = new SqliteAnswerWriter(database, new SqliteExamWriter(database));

		// A Question PDF cannot silently become a new AnswerFile merely because the
		// selected external filename is different.
		assertTrue(answerWriter.findAnswerFiles(existing.getExam()).isEmpty());
		fireControl(robot, "#exam-assets-new-answer-cancel");
	}

	@Test
	void examAssetsRejectsDuplicateQuestionBookletContent(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet existing = examMetadataPane().getBooklet();
		assertNotNull(existing);
		Path managedPdf = new PdfStore(pdfDataRoot).resolve(existing.getSourceDocument().getRelativePath());
		Path externalCopy = databasePath.getParent().resolve("different-question-filename.pdf");
		Files.copy(managedPdf, externalCopy);
		fireControl(robot, "#change-exam-assets");
		WaitForAsyncUtils.waitForFxEvents();
		ExamAssetsPane examAssetsPane = field(application, "examAssetsPane", ExamAssetsPane.class);

		// Bypass only the native FileChooser. The pending editor and real production
		// persistence callback remain under test.
		robot.interact(() -> {
			try {
				invoke(examAssetsPane, "beginQuestionBookletAdd", new Class<?>[] { Path.class }, externalCopy);
			} catch (Exception exception) {
				throw new RuntimeException(exception);
			}
		});
		@SuppressWarnings("unchecked")
		ComboBox<String> name = lookup(robot, "#exam-assets-new-question-name", ComboBox.class);
		RadioButton written = lookup(robot, "#exam-assets-new-question-format-written", RadioButton.class);
		TextField expected = lookup(robot, "#exam-assets-new-question-expected", TextField.class);
		Button save = lookup(robot, "#exam-assets-new-question-save", Button.class);
		robot.interact(() -> {
			name.getEditor().setText("Duplicate Paper");
			expected.setText("12");
		});
		fireControl(robot, written);
		assertFalse(save.isDisabled());

		// Save opens a modal error because the selected bytes already belong to the
		// persisted managed booklet.
		fireControlLater(save);
		waitForDialogShowing(robot, "Exam / Assets");
		DialogPane dialog = showingDialogPane(robot, "Exam / Assets");
		assertEquals("Question booklet metadata could not be saved.", dialog.getHeaderText());
		assertTrue(dialog.getContentText().contains("already managed"));
		fireDialogButton(robot, "OK");
		SqliteExamWriter writer = new SqliteExamWriter(new SqliteDatabase(databasePath));

		// Rejection must not create another SourceDocument/Booklet relationship.
		assertEquals(1, writer.findExamBooklets(existing.getExam()).size());

		// A failed Add remains staged so the user can choose another source or cancel.
		assertTrue(robot.lookup("#exam-assets-new-question-booklet").tryQuery().isPresent());
		fireControl(robot, "#exam-assets-new-question-cancel");
	}

	@Test
	void examAssetsUsesWorkingSubjectWithoutLegacyImportLauncher(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ComboBox<Subject> subjects = comboBox(robot, "#curriculum-subject");
		Subject workingSubject = subjects.getValue();
		assertNotNull(workingSubject);
		fireControl(robot, "#change-exam-assets");
		WaitForAsyncUtils.waitForFxEvents();
		Label readOnlySubject = lookup(robot, "#working-subject-value", Label.class);

		// Exam/Assets inherits the authoritative application Subject but no longer
		// exposes a competing Legacy Import entry point. Dashboard owns that action.
		assertEquals(workingSubject.getName(), readOnlySubject.getText());
		assertTrue(robot.lookup("#exam-assets-import-legacy-questions").tryQuery().isEmpty());
	}

	@Test
	void examDetailsOwnEditCancelAndSaveActions(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		fireControl(robot, "#change-exam-assets");
		WaitForAsyncUtils.waitForFxEvents();
		Node detailsSection = lookup(robot, "#exam-assets-details-section", Node.class);
		Node actionRow = lookup(robot, "#exam-assets-details-actions", Node.class);
		Button edit = lookup(robot, "#exam-assets-edit", Button.class);
		Button cancel = lookup(robot, "#exam-assets-cancel", Button.class);
		Button save = lookup(robot, "#exam-assets-save", Button.class);

		// All three controls operate on the same Exam Details edit transaction and
		// therefore belong to the same action row inside that section.
		assertEquals(actionRow, edit.getParent());
		assertEquals(actionRow, cancel.getParent());
		assertEquals(actionRow, save.getParent());
		assertTrue(isDescendantOf(actionRow, detailsSection));

		// The persisted Exam starts in view mode: Edit begins a transaction while
		// Cancel and Save have nothing to act on yet.
		assertFalse(edit.isDisabled());
		assertTrue(cancel.isDisabled());
		assertTrue(save.isDisabled());
		fireControl(robot, edit);

		// Entering Edit makes cancellation available, but Save remains unavailable
		// until one of the persisted metadata values actually changes.
		assertTrue(edit.isDisabled());
		assertFalse(cancel.isDisabled());
		assertTrue(save.isDisabled());
		fireControl(robot, cancel);

		// Cancelling restores the normal Exam Details state without leaving the
		// Exam/Assets workspace.
		assertFalse(edit.isDisabled());
		assertTrue(cancel.isDisabled());
		assertTrue(save.isDisabled());
		assertTrue(robot.lookup("#exam-assets-workspace").tryQuery().isPresent());
	}

	@Test
	void legacyImportRefreshPublishesOneOffFxQuestionSnapshotToBothCapturePanes(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ComboBox<Subject> subjects = comboBox(robot, "#curriculum-subject");
		Subject subject = subjects.getValue();
		assertNotNull(subject);
		ExamBooklet booklet = examMetadataPane().getBooklet();
		CurriculumNode classification = field(application, "curriculumSelectionModel", CurriculumSelectionModel.class)
				.getClassification();
		SqliteQuestionRepository repository = new SqliteQuestionRepository(new SqliteDatabase(databasePath));

		// Represent newly imported metadata: the Question has no source content or
		// Answer yet, so it belongs simultaneously to Question and Answer work queues.
		Question imported = repository.save(booklet, "91", "", 2, List.of(), classification, false, null, null,
				QuestionResponseType.WRITTEN_RESPONSE);
		AtomicInteger reads = new AtomicInteger();
		AtomicBoolean persistenceRanOnFxThread = new AtomicBoolean(false);
		Supplier<List<Question>> loader = () -> {
			reads.incrementAndGet();
			if (Platform.isFxApplicationThread()) {

				// Post-import corpus loading must retain the #75 off-FX persistence rule.
				persistenceRanOnFxThread.set(true);
			}
			return repository.findAll();
		};
		setField(application, "workingSubjectQuestionSnapshotLoader", loader);
		robot.interact(() -> {
			try {

				// Exercise the exact application boundary used after successful atomic
				// legacy metadata import.
				invoke(application, "startLegacyQuestionCaptureRefresh",
						new Class<?>[] { Subject.class, LegacyQuestionImportResult.class }, subject,
						new LegacyQuestionImportResult(1, 0, 0));
			} catch (Exception exception) {
				throw new RuntimeException(exception);
			}
		});
		ToggleButton importedAction = lookup(robot, "#capture-mode-imported", ToggleButton.class);
		ComboBox<Question> importedQuestions = comboBox(robot, "#imported-question");
		ComboBox<Question> unansweredQuestions = unansweredQuestions(robot);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> {
			AtomicBoolean applied = new AtomicBoolean();
			robot.interact(() ->

			// Both visible queues must contain the Question produced by the same one-read
			// corpus publication before the success dialog is dismissed.
			applied.set(importedAction.isVisible()
					&& importedQuestions.getItems().stream().anyMatch(question -> question.getId() == imported.getId())
					&& unansweredQuestions.getItems().stream()
							.anyMatch(question -> question.getId() == imported.getId())));
			return applied.get();
		});
		assertEquals(1, reads.get());
		assertFalse(persistenceRanOnFxThread.get());
		waitForDialogShowing(robot, "Legacy Question Import");
		DialogPane resultDialog = showingDialogPane(robot, "Legacy Question Import");
		assertEquals("Legacy Question metadata imported.", resultDialog.getHeaderText());

		// Close the real DialogPane-owned action; pointer behaviour is irrelevant.
		fireDialogButton(robot, "OK");
		waitForDialogHidden(robot, "Legacy Question Import");
	}

	@Test
	void legacyNewQuestionBookletCanAssignExistingAnswerAndPaperTogether(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		Exam exam = examMetadataPane().getBooklet().getExam();
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteExamWriter writer = new SqliteExamWriter(database);
		SqliteAnswerWriter answers = new SqliteAnswerWriter(database, writer);
		AnswerFile guide = answers.findOrCreateAnswerFile(exam, "Marking Guide",
				"Chemistry/QCAA/2024/legacy-marking-guide.pdf");
		Path source = createPdf(pdfDataRoot.resolve("new-legacy-paper-2.pdf"), 3);
		fireControl(robot, "#change-exam-assets");
		ExamAssetsPane pane = field(application, "examAssetsPane", ExamAssetsPane.class);
		LegacyMappedBookletRequirement requirement = new LegacyMappedBookletRequirement(
				new LegacyExamKey("QCAA", exam.getYear()),
				new LegacyExamIdentity(exam.getProvider().getName(), exam.getName()), "Paper 2");
		WaitForAsyncUtils.asyncFx(() -> {
			pane.showMappedLegacyImportRequirements("2019", Path.of("legacy.xlsx"), List.of(requirement), () -> {
			}, pane::clearLegacyImportRequirements);
			return null;
		}).get();
		robot.interact(() -> {
			try {
				invoke(pane, "beginQuestionBookletAdd", new Class<?>[] { Path.class }, source);
			} catch (Exception exception) {
				throw new RuntimeException(exception);
			}
		});
		@SuppressWarnings("unchecked")
		ComboBox<String> name = lookup(robot, "#exam-assets-new-question-name", ComboBox.class);
		@SuppressWarnings("unchecked")
		ComboBox<Object> answer = lookup(robot, "#exam-assets-new-question-answer", ComboBox.class);
		RadioButton written = lookup(robot, "#exam-assets-new-question-format-written", RadioButton.class);
		Button save = lookup(robot, "#exam-assets-new-question-save", Button.class);
		assertEquals("Paper 2", name.getValue());
		assertEquals("No Answer Booklet", answer.getValue().toString());
		robot.interact(() -> answer.getSelectionModel().select(1));
		fireControl(robot, written);
		assertFalse(save.isDisabled());
		fireControl(robot, save);
		WaitForAsyncUtils.waitForFxEvents();
		ExamBooklet created = writer.findExamBooklets(exam).stream()
				.filter(booklet -> "Paper 2".equals(booklet.getName())).findFirst().orElseThrow();
		assertEquals("2", writer.findLegacyPaperCodes(exam).get(created.getId()));
		assertEquals(guide.getId(), answers.findAnswerFile(created).getId());
		@SuppressWarnings("unchecked")
		ComboBox<Object> savedAnswer = lookup(robot, "#exam-assets-question-answer-" + created.getId(), ComboBox.class);
		assertEquals("Marking Guide", savedAnswer.getValue().toString());
	}

	@Test
	void mainWorkspaceUsesExpandedInitialHeight(FxRobot robot) {

		// The additional application and Exam context introduced above the capture
		// panes requires more initial vertical space than the former 840 px layout.
		WaitForAsyncUtils.waitForFxEvents();
		robot.interact(() -> assertEquals(900.0, primaryStage.getScene().getHeight(), 1.0));
	}

	@Test
	void restartedWorkspaceDoesNotInheritResizedStageGeometry(FxRobot robot) throws Exception {
		Stage previousStage = primaryStage;
		robot.interact(() -> {

			// Reproduce geometry left by a prior resize or screen-fitting fixture.
			previousStage.setMinHeight(560.0);
			previousStage.setMaxHeight(560.0);
			previousStage.setHeight(560.0);
			previousStage.setWidth(800.0);
		});
		stopApplication();
		WaitForAsyncUtils.asyncFx(() -> {
			start(previousStage);
			return null;
		}).get();
		WaitForAsyncUtils.waitForFxEvents();
		robot.interact(() -> {
			assertNotSame(previousStage, primaryStage);
			assertFalse(previousStage.isShowing());
			assertEquals(1400.0, primaryStage.getScene().getWidth(), 1.0);
			assertEquals(900.0, primaryStage.getScene().getHeight(), 1.0);
		});
	}

	@Test
	void mappedLegacyImportFooterStaysVisibleWhileBookletsScroll(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		Exam exam = examMetadataPane().getBooklet().getExam();
		long existingBookletId = examMetadataPane().getBooklet().getId();
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteExamWriter writer = new SqliteExamWriter(database);
		SqliteExamImporter importer = new SqliteExamImporter(database, writer);

		// Make the Exam/Assets list taller than the available viewport.
		for (int index = 1; index <= 8; index++) {
			importer.importExam(exam.getSubject(), exam.getProvider().getName(), exam.getYear(), exam.getName(),
					"Extra booklet " + index,
					"Chemistry/" + exam.getYear() + "/extra-question-booklet-" + index + ".pdf");
		}
		fireControl(robot, "#change-exam-assets");
		ExamAssetsPane pane = field(application, "examAssetsPane", ExamAssetsPane.class);
		LegacyExamKey key = new LegacyExamKey(exam.getProvider().getName(), exam.getYear());
		LegacyExamIdentity identity = new LegacyExamIdentity(exam.getProvider().getName(), exam.getName());
		LegacyMappedBookletRequirement requirement = new LegacyMappedBookletRequirement(key, identity, "Paper 1");
		AtomicInteger rechecks = new AtomicInteger();
		WaitForAsyncUtils.asyncFx(() -> {
			pane.showForCorrection(exam.getSubject(), exam.getId(), null);
			pane.showMappedLegacyImportRequirements("2019", Path.of("legacy.xlsx"), List.of(requirement),
					rechecks::incrementAndGet, pane::clearLegacyImportRequirements);
			return null;
		}).get();
		ScrollPane bodyScroll = lookup(robot, "#exam-assets-body-scroll", ScrollPane.class);
		VBox body = lookup(robot, "#exam-assets-scroll-content", VBox.class);
		VBox footer = lookup(robot, "#exam-assets-legacy-import-requirements", VBox.class);
		Button recheck = lookup(robot, "#exam-assets-legacy-import-recheck", Button.class);
		Button cancel = lookup(robot, "#exam-assets-legacy-import-cancel", Button.class);
		Button addBooklet = lookup(robot, "#exam-assets-add-question-booklet", Button.class);
		ComboBox<?> paperChoice = lookup(robot, "#exam-assets-question-legacy-paper-" + existingBookletId,
				ComboBox.class);
		Button savePaperLink = lookup(robot, "#exam-assets-question-legacy-link-" + existingBookletId, Button.class);
		Label progress = lookup(robot, "#exam-assets-legacy-import-progress", Label.class);
		Label instructions = lookup(robot, "#exam-assets-legacy-import-instruction", Label.class);

		// The Exam and booklet sections remain in the same scroll pane.
		assertEquals(body, bodyScroll.getContent());
		assertNotNull(body.lookup("#exam-assets-exam-section"));
		assertNotNull(body.lookup("#exam-assets-question-booklets"));
		assertNotNull(body.lookup("#exam-assets-answer-booklets"));

		// The footer is separate from the scroll pane and no longer
		// contains a duplicate individual-Paper details view.
		assertEquals(pane, footer.getParent());
		assertFalse(body.getChildren().contains(footer));
		assertNull(footer.lookup("#exam-assets-legacy-import-paper-details"));
		assertNull(footer.lookup("#exam-assets-legacy-import-paper-scroll"));
		assertTrue(footer.isVisible());
		assertTrue(footer.isManaged());
		assertTrue(recheck.isVisible());
		assertTrue(cancel.isVisible());

		// Critical progress and next action remain immediately visible.
		assertTrue(progress.getText().contains("Expected Question booklets: 1"));
		assertTrue(progress.getText().contains("Attached:"));
		assertTrue(progress.getText().contains("Linked Papers:"));
		assertTrue(instructions.getText().contains("Recheck and Import"));

		// All the Paper-link actions still explain what they do.
		assertNotNull(recheck.getTooltip());
		assertNotNull(cancel.getTooltip());
		assertNotNull(addBooklet.getTooltip());
		assertNotNull(paperChoice.getTooltip());
		assertNotNull(savePaperLink.getTooltip());
		AtomicReference<Double> footerY = new AtomicReference<>();
		robot.interact(() -> {
			primaryStage.getScene().getRoot().applyCss();
			primaryStage.getScene().getRoot().layout();
			assertTrue(
					bodyScroll.getContent().getLayoutBounds().getHeight() > bodyScroll.getViewportBounds().getHeight(),
					"The test needs genuine structural scrolling");
			footerY.set(footer.localToScene(footer.getBoundsInLocal()).getMinY());
			bodyScroll.setVvalue(1.0);
		});
		WaitForAsyncUtils.waitForFxEvents();
		robot.interact(() -> {
			primaryStage.getScene().getRoot().layout();
			assertEquals(footerY.get(), footer.localToScene(footer.getBoundsInLocal()).getMinY(), 1.0);
			assertTrue(recheck.localToScene(recheck.getBoundsInLocal()).getMaxY() <= primaryStage.getScene().getHeight()
					+ 1.0);
			assertTrue(cancel.localToScene(cancel.getBoundsInLocal()).getMaxY() <= primaryStage.getScene().getHeight()
					+ 1.0);
		});

		// Recheck still uses the original import callback.
		assertFalse(recheck.isDisabled());
		fireControl(robot, recheck);
		assertEquals(1, rechecks.get());
		fireControl(robot, cancel);
		assertFalse(footer.isVisible());
		assertFalse(footer.isManaged());
		assertEquals(body, bodyScroll.getContent());
	}

	@Test
	void mappedLegacyRequirementsUseSavedPaperLinks(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		Exam exam = examMetadataPane().getBooklet().getExam();
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteExamWriter writer = new SqliteExamWriter(database);
		SqliteExamImporter importer = new SqliteExamImporter(database, writer);

		// An existing booklet has a custom Name.
		ExamBooklet custom = importer.importExam(exam.getSubject(), exam.getProvider().getName(), exam.getYear(),
				exam.getName(), "Trial Paper A", "Chemistry/" + exam.getYear() + "/trial-paper-a.pdf");

		// A separate Exam has an unrelated booklet.
		ExamBooklet wrongExam = importer.importExam(exam.getSubject(), exam.getProvider().getName(), exam.getYear(),
				"Mock Examination", "Mock Paper A", "Chemistry/" + exam.getYear() + "/mock-paper-a.pdf");
		fireControl(robot, "#change-exam-assets");
		ExamAssetsPane pane = field(application, "examAssetsPane", ExamAssetsPane.class);
		LegacyExamKey key = new LegacyExamKey("QCAA", exam.getYear());
		LegacyExamIdentity identity = new LegacyExamIdentity(exam.getProvider().getName(), exam.getName());
		LegacyMappedBookletRequirement requirement = new LegacyMappedBookletRequirement(key, identity, "Paper 1");
		AtomicInteger rechecks = new AtomicInteger();

		// Use the current five-argument API. Recheck is a Runnable;
		// it no longer submits transient booklet-ID selections.
		WaitForAsyncUtils.asyncFx(() -> {
			pane.showForCorrection(exam.getSubject(), exam.getId(), null);
			pane.showMappedLegacyImportRequirements("2019", Path.of("legacy.xlsx"), List.of(requirement),
					rechecks::incrementAndGet, pane::clearLegacyImportRequirements);
			return null;
		}).get();

		// The former arbitrary booklet-ID mapping UI is gone.
		assertTrue(robot.lookup("#exam-assets-legacy-import-booklet-0").tryQuery().isEmpty());
		@SuppressWarnings("unchecked")
		ComboBox<String> paperChoice = lookup(robot, "#exam-assets-question-legacy-paper-" + custom.getId(),
				ComboBox.class);

		// Only workbook-required Paper identities are offered.
		assertEquals("(Not linked)", paperChoice.getValue());
		assertTrue(paperChoice.getItems().contains("Paper 1"));
		assertFalse(paperChoice.getItems().contains("Mock Paper A"));

		// Link the saved booklet without renaming it.
		robot.interact(() -> paperChoice.getSelectionModel().select("Paper 1"));
		fireControl(robot, "#exam-assets-question-legacy-link-" + custom.getId());
		WaitForAsyncUtils.waitForFxEvents();

		// The link is stored in SQLite, not in a UI selection map.
		assertEquals("1", writer.findLegacyPaperCodes(exam).get(custom.getId()));

		// The unrelated Exam remains untouched.
		assertTrue(writer.findLegacyPaperCodes(wrongExam.getExam()).isEmpty());
		ExamBooklet saved = writer.findExamBooklets(exam).stream().filter(booklet -> booklet.getId() == custom.getId())
				.findFirst().orElseThrow();
		assertEquals("Trial Paper A", saved.getName());
		assertEquals(custom.getSourceDocument().getRelativePath(), saved.getSourceDocument().getRelativePath());
		Label progress = lookup(robot, "#exam-assets-legacy-import-progress", Label.class);
		assertTrue(progress.getText().contains("Linked Papers: 1 / 1"));

		// The Exam has an additional saved booklet. The progress
		// must distinguish attachments from correctly linked Papers.
		assertTrue(progress.getText().contains("Attached: 2 / 1"));

		// The linked Paper must no longer be available for another
		// saved booklet in the same Exam.
		ExamBooklet original = writer.findExamBooklets(exam).stream()
				.filter(booklet -> booklet.getId() != custom.getId()).findFirst().orElseThrow();
		@SuppressWarnings("unchecked")
		ComboBox<String> otherChoice = lookup(robot, "#exam-assets-question-legacy-paper-" + original.getId(),
				ComboBox.class);
		assertFalse(otherChoice.getItems().contains("Paper 1"));

		// Recheck requests a fresh persistence-based validation.
		fireControl(robot, "#exam-assets-legacy-import-recheck");
		assertEquals(1, rechecks.get());
		fireControl(robot, "#exam-assets-legacy-import-cancel");
		VBox requirements = lookup(robot, "#exam-assets-legacy-import-requirements", VBox.class);
		assertFalse(requirements.isVisible());
		assertFalse(requirements.isManaged());
	}

	@Test
	void multipleChoiceControlsRemainReadableAtMinimumWorkspaceWidth(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);

		// Select MCQ before using the existing capture helper. The helper supplies its
		// written-response default only when no response type has already been chosen.
		RadioButton multipleChoice = lookup(robot, "#question-response-type-multiple-choice", RadioButton.class);
		fireControl(robot, multipleChoice);
		Question question = captureQuestion(robot, "1");
		ComboBox<Question> unansweredQuestions = unansweredQuestions(robot);
		robot.interact(() -> unansweredQuestions.getSelectionModel().select(question));

		// Exercise the multiple-choice controls at the minimum supported capture
		// workspace width.
		javafx.scene.control.SplitPane splitPane = field(application, "workspaceSplitPane",
				javafx.scene.control.SplitPane.class);
		robot.interact(() -> {
			splitPane.setDividerPosition(0, 0.0);
			primaryStage.getScene().getRoot().applyCss();
			primaryStage.getScene().getRoot().layout();
		});
		WaitForAsyncUtils.waitForFxEvents();
		javafx.scene.layout.VBox controls = lookup(robot, "#multiple-choice-answer-controls",
				javafx.scene.layout.VBox.class);
		Label label = lookup(robot, "#multiple-choice-answer-label", Label.class);
		Button clearChoice = lookup(robot, "#clear-answer-choice", Button.class);
		Node answerA = lookup(robot, "#answer-choice-a", Node.class);
		Node answerB = lookup(robot, "#answer-choice-b", Node.class);
		Node answerC = lookup(robot, "#answer-choice-c", Node.class);
		Node answerD = lookup(robot, "#answer-choice-d", Node.class);

		// The descriptive prompt occupies its own row while all compact answer choices
		// share a second row. This prevents the prompt from squeezing the controls.
		assertTrue(controls.isVisible());
		assertEquals(controls, label.getParent());
		assertEquals(answerA.getParent(), answerB.getParent());
		assertEquals(answerA.getParent(), answerC.getParent());
		assertEquals(answerA.getParent(), answerD.getParent());
		assertEquals(answerA.getParent(), clearChoice.getParent());
		assertFalse(label.getParent() == clearChoice.getParent(),
				"Multiple-choice prompt must not compete with the choice controls");

		// Clear choice is the widest action on the choice row and therefore provides
		// the useful regression check that the row is not being compressed.
		assertTrue(clearChoice.getWidth() + 0.5 >= clearChoice.minWidth(clearChoice.getHeight()),
				"Clear choice must remain fully readable at minimum workspace width");
	}

	@Test
	void newQuestionBookletCanAssignExistingAnswerBeforeFirstSave(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet first = examMetadataPane().getBooklet();
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteExamWriter writer = new SqliteExamWriter(database);
		SqliteAnswerWriter answers = new SqliteAnswerWriter(database, writer);
		AnswerFile guide = answers.findOrCreateAnswerFile(first.getExam(), "Marking Guide",
				"Chemistry/QCAA/2024/guide-for-new-booklet.pdf");
		Path source = createPdf(pdfDataRoot.resolve("new-booklet-with-answer.pdf"), 4);
		fireControl(robot, "#change-exam-assets");
		ExamAssetsPane pane = field(application, "examAssetsPane", ExamAssetsPane.class);
		robot.interact(() -> {
			try {
				invoke(pane, "beginQuestionBookletAdd", new Class<?>[] { Path.class }, source);
			} catch (Exception exception) {
				throw new RuntimeException(exception);
			}
		});
		@SuppressWarnings("unchecked")
		ComboBox<String> name = lookup(robot, "#exam-assets-new-question-name", ComboBox.class);
		@SuppressWarnings("unchecked")
		ComboBox<Object> answer = lookup(robot, "#exam-assets-new-question-answer", ComboBox.class);
		RadioButton written = lookup(robot, "#exam-assets-new-question-format-written", RadioButton.class);
		Button save = lookup(robot, "#exam-assets-new-question-save", Button.class);
		assertEquals(2, answer.getItems().size());
		assertEquals("No Answer Booklet", answer.getItems().getFirst().toString());
		assertEquals("No Answer Booklet", answer.getValue().toString());
		assertEquals("Marking Guide", answer.getItems().get(1).toString());
		robot.interact(() -> {
			name.getEditor().setText("Paper 2");
			answer.getSelectionModel().select(1);
		});
		fireControl(robot, written);
		assertFalse(save.isDisabled());
		fireControl(robot, save);
		WaitForAsyncUtils.waitForFxEvents();
		ExamBooklet created = writer.findExamBooklets(first.getExam()).stream()
				.filter(booklet -> "Paper 2".equals(booklet.getName())).findFirst().orElseThrow();
		assertEquals(guide.getId(), answers.findAnswerFile(created).getId());
		@SuppressWarnings("unchecked")
		ComboBox<Object> savedAnswer = lookup(robot, "#exam-assets-question-answer-" + created.getId(), ComboBox.class);
		assertEquals("Marking Guide", savedAnswer.getValue().toString());
		assertEquals(0, writer.findLegacyPaperCodes(first.getExam()).size());
	}

	@Test
	void oneAnswerBookletCanBeAssignedToSeveralQuestionBooklets(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet firstBooklet = examMetadataPane().getBooklet();
		assertNotNull(firstBooklet);
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteExamWriter examWriter = new SqliteExamWriter(database);
		SqliteExamImporter examImporter = new SqliteExamImporter(database, examWriter);
		SqliteAnswerWriter answerWriter = new SqliteAnswerWriter(database, examWriter);

		// Create another managed Question PDF for a second booklet belonging to the
		// same Exam.
		Path firstQuestionPdf = pdfDataRoot.resolve(firstBooklet.getSourceDocument().getRelativePath());
		Path secondQuestionPdf = firstQuestionPdf.resolveSibling("paper-2-answer-assignment-test.pdf");
		Files.copy(firstQuestionPdf, secondQuestionPdf);
		ExamBooklet secondBooklet = examImporter.importExam(firstBooklet.getExam().getSubject(),
				firstBooklet.getExam().getProvider().getName(), firstBooklet.getExam().getYear(),
				firstBooklet.getExam().getName(), "Paper 2", pdfDataRoot.relativize(secondQuestionPdf).toString(),
				ExamBookletQuestionFormat.WRITTEN_RESPONSE);

		// Register one independent Answer asset without assigning it to either
		// Question booklet.
		Path answerPdf = firstQuestionPdf.resolveSibling("marking-guide-assignment-test.pdf");
		Files.copy(firstQuestionPdf, answerPdf);
		AnswerFile markingGuide = answerWriter.findOrCreateAnswerFile(firstBooklet.getExam(), "Marking Guide",
				pdfDataRoot.relativize(answerPdf).toString());
		fireControl(robot, "#change-exam-assets");
		WaitForAsyncUtils.waitForFxEvents();
		@SuppressWarnings("unchecked")
		ComboBox<Object> firstAnswer = lookup(robot, "#exam-assets-question-answer-" + firstBooklet.getId(),
				ComboBox.class);
		Button firstEdit = lookup(robot, "#exam-assets-question-edit-" + firstBooklet.getId(), Button.class);
		Button firstSave = lookup(robot, "#exam-assets-question-save-" + firstBooklet.getId(), Button.class);

		// No Answer Booklet must be the first deliberate choice.
		assertEquals("No Answer Booklet", firstAnswer.getItems().getFirst().toString());
		fireControl(robot, firstEdit);

		// The only registered Answer asset follows No Answer Booklet.
		robot.interact(() -> firstAnswer.getSelectionModel().select(1));
		assertEquals("Marking Guide", firstAnswer.getValue().toString());
		assertFalse(firstSave.isDisabled());
		fireControl(robot, firstSave);
		WaitForAsyncUtils.waitForFxEvents();
		assertEquals(markingGuide.getId(), answerWriter.findAnswerFile(firstBooklet).getId());

		// Saving the first row rebuilds the workspace, so look up the second row from
		// the new scene graph before assigning the same AnswerFile.
		@SuppressWarnings("unchecked")
		ComboBox<Object> secondAnswer = lookup(robot, "#exam-assets-question-answer-" + secondBooklet.getId(),
				ComboBox.class);
		Button secondEdit = lookup(robot, "#exam-assets-question-edit-" + secondBooklet.getId(), Button.class);
		Button secondSave = lookup(robot, "#exam-assets-question-save-" + secondBooklet.getId(), Button.class);
		fireControl(robot, secondEdit);
		robot.interact(() -> secondAnswer.getSelectionModel().select(1));
		fireControl(robot, secondSave);
		WaitForAsyncUtils.waitForFxEvents();

		// The relationship is many-booklets-to-one-AnswerFile rather than exclusive
		// ownership by one Question booklet.
		assertEquals(markingGuide.getId(), answerWriter.findAnswerFile(firstBooklet).getId());
		assertEquals(markingGuide.getId(), answerWriter.findAnswerFile(secondBooklet).getId());

		// The assignment can also be removed explicitly while no persisted Answer
		// regions depend on it.
		@SuppressWarnings("unchecked")
		ComboBox<Object> reloadedFirstAnswer = lookup(robot, "#exam-assets-question-answer-" + firstBooklet.getId(),
				ComboBox.class);
		Button reloadedFirstEdit = lookup(robot, "#exam-assets-question-edit-" + firstBooklet.getId(), Button.class);
		Button reloadedFirstSave = lookup(robot, "#exam-assets-question-save-" + firstBooklet.getId(), Button.class);
		fireControl(robot, reloadedFirstEdit);
		robot.interact(() -> reloadedFirstAnswer.getSelectionModel().select(0));
		assertEquals("No Answer Booklet", reloadedFirstAnswer.getValue().toString());
		fireControl(robot, reloadedFirstSave);
		WaitForAsyncUtils.waitForFxEvents();
		assertNull(answerWriter.findAnswerFile(firstBooklet));

		// Removing it from one booklet must not disturb another booklet that shares
		// the same AnswerFile.
		assertEquals(markingGuide.getId(), answerWriter.findAnswerFile(secondBooklet).getId());
	}

	@Test
	void questionActionsKeepFullWidthAtMinimumWorkspaceWidth(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);

		// Create a pending Question selection so Add Region is in its ordinary
		// actionable state.
		dragRegionOnDisplayedPage(robot);
		javafx.scene.control.SplitPane splitPane = field(application, "workspaceSplitPane",
				javafx.scene.control.SplitPane.class);
		robot.interact(() -> {

			// Force the capture workspace to the application's configured minimum
			// width before measuring the remaining Question actions.
			splitPane.setDividerPosition(0, 0.0);
			primaryStage.getScene().getRoot().applyCss();
			primaryStage.getScene().getRoot().layout();
		});
		WaitForAsyncUtils.waitForFxEvents();
		Button addRegion = lookup(robot, "#add-question-region", Button.class);
		Button addFromClipboard = lookup(robot, "#paste-question-image", Button.class);
		Button saveQuestion = lookup(robot, "#save-question", Button.class);
		assertEquals("Add Region", addRegion.getText());
		assertEquals("Add From Clipboard", addFromClipboard.getText());

		// Both Question-content creation actions must remain fully readable.
		assertTrue(addRegion.getWidth() + 0.5 >= addRegion.minWidth(addRegion.getHeight()),
				"Add Region must remain fully readable at minimum workspace width");
		assertTrue(addFromClipboard.getWidth() + 0.5 >= addFromClipboard.minWidth(addFromClipboard.getHeight()),
				"Add From Clipboard must remain fully readable at minimum workspace width");
		assertTrue(saveQuestion.getWidth() + 0.5 >= saveQuestion.minWidth(saveQuestion.getHeight()),
				"Save Question must remain fully readable at minimum workspace width");

		// The two content-creation actions share a row, while persistence remains
		// separate.
		assertEquals(addRegion.getParent(), addFromClipboard.getParent());
		assertFalse(addRegion.getParent() == saveQuestion.getParent(),
				"Question content actions must not share the Save row");
	}

	@Test
	void questionBookletMetadataUsesCompactAssetRows(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet booklet = examMetadataPane().getBooklet();
		long id = booklet.getId();
		fireControl(robot, "#change-exam-assets");
		WaitForAsyncUtils.waitForFxEvents();
		VBox row = lookup(robot, "#exam-assets-question-booklet-" + id, VBox.class);
		HBox top = lookup(robot, "#exam-assets-question-heading-row-" + id, HBox.class);
		GridPane metadata = lookup(robot, "#exam-assets-question-metadata-" + id, GridPane.class);
		HBox legacyPaperRow = lookup(robot, "#exam-assets-question-legacy-row-" + id, HBox.class);
		HBox bottom = lookup(robot, "#exam-assets-question-expected-actions-" + id, HBox.class);
		RadioButton selection = lookup(robot, "#exam-assets-question-select-" + id, RadioButton.class);
		Label heading = lookup(robot, "#exam-assets-question-heading-" + id, Label.class);
		Label filename = lookup(robot, "#exam-assets-question-source-" + id, Label.class);
		Button view = lookup(robot, "#exam-assets-question-view-" + id, Button.class);
		Button delete = lookup(robot, "#exam-assets-question-delete-" + id, Button.class);
		@SuppressWarnings("unchecked")
		ComboBox<String> name = lookup(robot, "#exam-assets-question-name-" + id, ComboBox.class);
		ComboBox<?> answer = lookup(robot, "#exam-assets-question-answer-" + id, ComboBox.class);
		TextField expected = lookup(robot, "#exam-assets-question-expected-" + id, TextField.class);
		Button edit = lookup(robot, "#exam-assets-question-edit-" + id, Button.class);
		Button cancel = lookup(robot, "#exam-assets-question-cancel-" + id, Button.class);
		Button save = lookup(robot, "#exam-assets-question-save-" + id, Button.class);

		// First visible line: selection, booklet label, PDF filename, View and
		// Delete, in that order.
		assertEquals(List.of(selection, heading, filename, view, delete), top.getChildren());
		assertEquals(booklet.getName(), heading.getText());
		assertEquals(booklet.getSourceDocument().getRelativePath().replace('\\', '/').replaceAll("^.*/", ""),
				filename.getText());

		// Name, Type and Answer occupy the original metadata rows.
		assertEquals(metadata, name.getParent());
		assertEquals(Integer.valueOf(0), GridPane.getRowIndex(name));
		assertEquals(Integer.valueOf(1), GridPane.getColumnIndex(name));
		assertEquals(metadata, answer.getParent());
		assertEquals(Integer.valueOf(2), GridPane.getRowIndex(answer));

		// Expected Questions and transaction actions share the last visible row.
		assertEquals(List.of(expected, edit, cancel, save), bottom.getChildren().stream()
				.filter(node -> node == expected || node == edit || node == cancel || node == save).toList());

		// Retain the inactive legacy editor in the scene graph, but verify that
		// it occupies no layout space outside a pending legacy import.
		assertEquals(row, legacyPaperRow.getParent());
		assertFalse(legacyPaperRow.isVisible());
		assertFalse(legacyPaperRow.isManaged());
		assertEquals(List.of(top, metadata, bottom), row.getChildren().stream().filter(Node::isManaged).toList());

		// Ordinary booklet editing behaviour remains unchanged.
		assertTrue(name.isDisabled());
		assertTrue(expected.isDisabled());
		robot.interact(edit::fire);
		assertFalse(name.isDisabled());
		assertFalse(expected.isDisabled());
		robot.interact(cancel::fire);
		assertTrue(name.isDisabled());
		assertTrue(expected.isDisabled());
	}

	@Test
	void questionMetadataRemainsReadableAtMinimumWorkspaceWidth(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		javafx.scene.control.SplitPane splitPane = field(application, "workspaceSplitPane",
				javafx.scene.control.SplitPane.class);
		robot.interact(() -> {

			// Exercise Question metadata at the minimum supported workspace width.
			splitPane.setDividerPosition(0, 0.0);
			primaryStage.getScene().getRoot().applyCss();
			primaryStage.getScene().getRoot().layout();
		});
		WaitForAsyncUtils.waitForFxEvents();
		Label questionLabel = lookup(robot, "#question-code-label", Label.class);
		Label marksLabel = lookup(robot, "#question-marks-label", Label.class);
		Label responseTypeLabel = lookup(robot, "#question-response-type-label", Label.class);
		TextField questionCode = lookup(robot, "#question-code", TextField.class);
		RadioButton multipleChoice = lookup(robot, "#question-response-type-multiple-choice", RadioButton.class);
		RadioButton writtenResponse = lookup(robot, "#question-response-type-written", RadioButton.class);

		// The shorter Question label and compact field leave sufficient room for
		// all first-row metadata without compressing its labels.
		assertEquals("Question", questionLabel.getText());
		assertTrue(questionCode.getPrefWidth() <= 80.0);
		assertTrue(questionLabel.getWidth() + 0.5 >= questionLabel.minWidth(questionLabel.getHeight()));
		assertTrue(marksLabel.getWidth() + 0.5 >= marksLabel.minWidth(marksLabel.getHeight()));

		// Response type has its own row and all three labels remain fully readable.
		assertEquals(multipleChoice.getParent(), writtenResponse.getParent());
		assertEquals(multipleChoice.getParent(), responseTypeLabel.getParent());
		assertTrue(multipleChoice.getWidth() + 0.5 >= multipleChoice.minWidth(multipleChoice.getHeight()));
		assertTrue(writtenResponse.getWidth() + 0.5 >= writtenResponse.minWidth(writtenResponse.getHeight()));
	}

	@Test
	void questionSaveRefreshFailureClearsOverlayBeforeWarningDialog(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		stageQuestionForBusyTest(robot, "119");
		CountDownLatch readStarted = new CountDownLatch(1);
		CountDownLatch releaseRead = new CountDownLatch(1);
		AtomicInteger reads = installControlledQuestionRead(readStarted, releaseRead, true);
		ApplicationBusyOverlay overlay = (ApplicationBusyOverlay) primaryStage.getScene().getRoot();
		Node shield = overlay.lookup("#workspace-busy-overlay");
		Button save = lookup(robot, "#save-question", Button.class);
		try {
			fireControl(robot, save);

			// The only full-corpus read now occurs after commit.
			assertTrue(readStarted.await(Constants.TIMEOUT, TimeUnit.SECONDS));
			WaitForAsyncUtils.waitFor(Constants.TIMEOUT, TimeUnit.SECONDS,
					() -> evaluateOnFx(robot, shield::isVisible));
			assertTrue(evaluateOnFx(robot, overlay::isBusy));
		} finally {
			releaseRead.countDown();
		}
		AtomicReference<DialogPane> warning = new AtomicReference<>();
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> {
			robot.interact(() -> {
				for (Window window : Window.getWindows()) {
					if (!window.isShowing() || window.getScene() == null) {
						continue;
					}
					Node root = window.getScene().getRoot();
					DialogPane dialog = root instanceof DialogPane pane ? pane
							: root.lookup(".dialog-pane") instanceof DialogPane pane ? pane : null;
					if (dialog != null
							&& "Question saved; lists could not be fully refreshed.".equals(dialog.getHeaderText())) {
						warning.set(dialog);
						break;
					}
				}
			});
			return warning.get() != null;
		});

		// The overlay must be dismissed before the warning appears.
		assertFalse(evaluateOnFx(robot, overlay::isBusy));
		assertFalse(evaluateOnFx(robot, shield::isVisible));
		assertFalse(evaluateOnFx(robot, questionCapturePane()::isDisabled));
		assertFalse(evaluateOnFx(robot, questionCapturePane()::isSaveInProgress));
		assertEquals(1, reads.get());
		SqliteQuestionRepository repository = new SqliteQuestionRepository(new SqliteDatabase(databasePath));
		List<Question> savedQuestions = repository.findAll().stream()
				.filter(question -> "119".equals(question.getQuestionCode())).toList();

		// The Question committed before the injected refresh failure.
		assertEquals(1, savedQuestions.size());
		long savedId = savedQuestions.getFirst().getId();
		String warningText = warning.get().getContentText();
		assertTrue(warningText.contains("ID " + savedId));
		assertTrue(warningText.contains("Do not save it again"));
		Button ok = (Button) warning.get().lookupButton(ButtonType.OK);
		robot.interact(ok::fire);
		WaitForAsyncUtils.waitForFxEvents();
		Label status = lookup(robot, "#question-save-status", Label.class);
		assertTrue(status.getText().contains("Saved 119"));
		assertTrue(status.getText().contains("list refresh failed"));

		// Normal successful-save cleanup must have occurred despite
		// the failed post-commit refresh.
		TextField questionCode = lookup(robot, "#question-code", TextField.class);
		assertEquals("", questionCode.getText());
		assertEquals(1,
				repository.findAll().stream().filter(question -> "119".equals(question.getQuestionCode())).count());
	}

	@Test
	void questionSaveUsesApplicationOverlayAndPreventsDuplicateSave(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		stageQuestionForBusyTest(robot, "119");
		CountDownLatch readStarted = new CountDownLatch(1);
		CountDownLatch releaseRead = new CountDownLatch(1);
		AtomicInteger reads = installControlledQuestionRead(readStarted, releaseRead, false);
		ApplicationBusyOverlay overlay = (ApplicationBusyOverlay) primaryStage.getScene().getRoot();
		Node shield = overlay.lookup("#workspace-busy-overlay");
		Label message = (Label) overlay.lookup("#workspace-busy-label");
		Button save = lookup(robot, "#save-question", Button.class);
		try {
			fireControl(robot, save);
			assertTrue(readStarted.await(Constants.TIMEOUT, TimeUnit.SECONDS));

			// Logical busy protection starts before the delayed
			// visual overlay becomes visible.
			assertTrue(evaluateOnFx(robot, overlay::isBusy));
			assertTrue(evaluateOnFx(robot, save::isDisabled));
			WaitForAsyncUtils.waitFor(Constants.TIMEOUT, TimeUnit.SECONDS,
					() -> evaluateOnFx(robot, shield::isVisible));
			assertEquals("Saving Question...", message.getText());

			// A second activation cannot start another save.
			robot.interact(save::fire);
			assertEquals(1, reads.get());
		} finally {
			releaseRead.countDown();
		}
		SqliteQuestionRepository repository = new SqliteQuestionRepository(new SqliteDatabase(databasePath));
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> repository.findAll().stream().anyMatch(question -> "119".equals(question.getQuestionCode()))
						&& evaluateOnFx(robot, () -> !overlay.isBusy()));
		long savedCount = repository.findAll().stream().filter(question -> "119".equals(question.getQuestionCode()))
				.count();
		assertEquals(1L, savedCount);

		// Issue #149 removed the pre-save full-corpus read.
		// The sole intercepted read is the post-save refresh.
		assertEquals(1, reads.get());
		assertFalse(evaluateOnFx(robot, shield::isVisible));
		assertFalse(evaluateOnFx(robot, questionCapturePane()::isSaveInProgress));
		assertFalse(evaluateOnFx(robot, questionCapturePane()::isDisabled));
	}

	@Test
	void questionStatusWrapsAtMinimumWorkspaceWidth(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		Label status = lookup(robot, "#question-save-status", Label.class);

		// Use a deliberately long message representative of Question capture,
		// edit and shared-context workflow status text.
		String longStatus = "Shared context captured — select the remaining question "
				+ "region or regions before saving this question.";
		robot.interact(() -> status.setText(longStatus));
		javafx.scene.control.SplitPane splitPane = field(application, "workspaceSplitPane",
				javafx.scene.control.SplitPane.class);
		robot.interact(() -> {

			// Exercise the status label at the minimum supported workspace width.
			splitPane.setDividerPosition(0, 0.0);
			primaryStage.getScene().getRoot().applyCss();
			primaryStage.getScene().getRoot().layout();
		});
		WaitForAsyncUtils.waitForFxEvents();

		// The complete logical status message must remain present and wrapping enabled.
		assertEquals(longStatus, status.getText());
		assertTrue(status.isWrapText());

		// The status must remain within the Question pane rather than forcing the
		// narrow workspace wider.
		assertTrue(status.getWidth() <= questionCapturePane().getWidth() + 0.5,
				"Question status must remain within the Question pane width");
	}

	@Test
	void rapidWorkingSubjectChangesDiscardStaleExamAssetsSnapshot(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		fireControl(robot, "#change-exam-assets");
		WaitForAsyncUtils.waitForFxEvents();
		ComboBox<Subject> subjects = comboBox(robot, "#curriculum-subject");
		Subject physics = subjects.getItems().stream().filter(subject -> "Physics".equals(subject.getName()))
				.findFirst().orElseThrow();
		Subject biology = subjects.getItems().stream().filter(subject -> "Biology".equals(subject.getName()))
				.findFirst().orElseThrow();
		SqliteExamWriter writer = new SqliteExamWriter(new SqliteDatabase(databasePath));
		Exam physicsExam = writer.createExam(physics, "NEAP", 2024, "Physics Trial");
		Exam biologyExam = writer.createExam(biology, "School", 2024, "Biology Trial");
		ExamAssetsPane examAssetsPane = field(application, "examAssetsPane", ExamAssetsPane.class);
		@SuppressWarnings("unchecked")
		ComboBox<Exam> examSelector = lookup(robot, "#exam-assets-exam", ComboBox.class);
		CountDownLatch physicsStarted = new CountDownLatch(1);
		CountDownLatch releasePhysics = new CountDownLatch(1);
		CountDownLatch physicsFinished = new CountDownLatch(1);
		CountDownLatch biologyFinished = new CountDownLatch(1);
		AtomicBoolean persistenceRanOnFxThread = new AtomicBoolean(false);
		Function<Subject, ExamAssetsPane.SubjectSnapshot> loader = subject -> {
			if (Platform.isFxApplicationThread()) {

				// Any true result proves persistence escaped back onto JavaFX.
				persistenceRanOnFxThread.set(true);
			}
			if (physics.equals(subject)) {
				physicsStarted.countDown();
				try {

					// Hold the first Subject load so the second selection can complete
					// first and exercise stale-result suppression deterministically.
					if (!releasePhysics.await(Constants.TIMEOUT, TimeUnit.SECONDS)) {
						throw new AssertionError("Timed out waiting to release Physics Exam/Assets load");
					}
				} catch (InterruptedException exception) {
					Thread.currentThread().interrupt();
					throw new RuntimeException(exception);
				}
			}
			try {
				ExamAssetsPane.SubjectSnapshot snapshot = examAssetsPane.loadSubjectSnapshot(subject);
				if (physics.equals(subject)) {
					physicsFinished.countDown();
				} else if (biology.equals(subject)) {
					biologyFinished.countDown();
				}
				return snapshot;
			} catch (SQLException exception) {
				throw new RuntimeException(exception);
			}
		};
		setField(application, "workingSubjectExamAssetsSnapshotLoader", loader);
		robot.interact(() ->

		// Direct ComboBox selection is deterministic because pointer behaviour is not
		// under test.
		subjects.getSelectionModel().select(physics));
		assertTrue(physicsStarted.await(Constants.TIMEOUT, TimeUnit.SECONDS));
		assertFalse(persistenceRanOnFxThread.get());
		AtomicBoolean previousExamCleared = new AtomicBoolean();
		robot.interact(() ->

		// While Physics persistence is blocked, Chemistry Exam data must already have
		// disappeared from the visible workspace.
		previousExamCleared.set(examSelector.getItems().isEmpty()));
		assertTrue(previousExamCleared.get());
		robot.interact(() ->

		// A later accepted Subject selection must be able to proceed while the first
		// persistence task is still blocked.
		subjects.getSelectionModel().select(biology));
		assertTrue(biologyFinished.await(Constants.TIMEOUT, TimeUnit.SECONDS));
		WaitForAsyncUtils.waitForFxEvents();
		assertEquals(biologyExam.getId(), examSelector.getValue().getId());
		assertEquals("Biology", examSelector.getValue().getSubject().getName());

		// Let the older Physics task finish after Biology is already authoritative.
		releasePhysics.countDown();
		assertTrue(physicsFinished.await(Constants.TIMEOUT, TimeUnit.SECONDS));
		WaitForAsyncUtils.waitForFxEvents();
		assertFalse(persistenceRanOnFxThread.get());

		// Completion of the stale first task must not restore Physics Exam data.
		assertEquals(biologyExam.getId(), examSelector.getValue().getId());
		assertNotEquals(physicsExam.getId(), examSelector.getValue().getId());
		assertEquals("Biology", examSelector.getValue().getSubject().getName());
	}

	@Test
	void returningFromExamAssetInspectionReleasesViewerButRetainsManagedExam(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet activeBooklet = examMetadataPane().getBooklet();
		assertNotNull(activeBooklet);
		assertTrue(pdfWorkspace().hasExamPdf());
		var managedSession = pdfWorkspace().getExamPdfSession();
		fireControl(robot, "#change-exam-assets");
		Node root = primaryStage.getScene().getRoot();
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> nodePresentOnFx(robot, root, "#exam-assets-workspace"));
		Button view = lookup(robot, "#exam-assets-question-view-" + activeBooklet.getId(), Button.class);
		fireControl(robot, view);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> evaluateOnFx(robot,
				() -> pdfWorkspace().getDisplayedDocument() == PdfWorkspacePane.DocumentMode.VIEWER));
		Button returnButton = lookup(robot, "#exam-assets-return-dashboard", Button.class);
		assertFalse(returnButton.isDisabled());
		fireControl(robot, returnButton);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> evaluateOnFx(robot, () -> root.lookup("#corpus-dashboard-exams") != null
						&& pdfWorkspace().getDisplayedDocument() == PdfWorkspacePane.DocumentMode.EXAM));
		robot.interact(() -> {

			// Closing the temporary viewer must not discard the
			// independently managed capture document or its booklet identity.
			assertTrue(pdfWorkspace().hasExamPdf());
			assertSame(managedSession, pdfWorkspace().getExamPdfSession());
			assertEquals(activeBooklet.getId(), examMetadataPane().getBooklet().getId());
		});
	}

	@Test
	void selectedExamAssetsBookletCanBecomeActiveCaptureBooklet(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet originalBooklet = examMetadataPane().getBooklet();
		assertNotNull(originalBooklet);

		// Add a second persisted booklet to the same Exam so the test proves that row
		// selection, rather than the previously active booklet, drives the transition.
		Path firstStoredPdf = pdfDataRoot.resolve(originalBooklet.getSourceDocument().getRelativePath());
		Path secondStoredPdf = firstStoredPdf.resolveSibling("paper-2-test.pdf");
		Files.copy(firstStoredPdf, secondStoredPdf);
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteExamWriter examWriter = new SqliteExamWriter(database);
		SqliteExamImporter examImporter = new SqliteExamImporter(database, examWriter);
		ExamBooklet secondBooklet = examImporter.importExam(originalBooklet.getExam().getSubject(),
				originalBooklet.getExam().getProvider().getName(), originalBooklet.getExam().getYear(),
				originalBooklet.getExam().getName(), "Paper 2", pdfDataRoot.relativize(secondStoredPdf).toString(),
				ExamBookletQuestionFormat.WRITTEN_RESPONSE);
		fireControl(robot, "#change-exam-assets");
		WaitForAsyncUtils.waitForFxEvents();
		RadioButton secondSelection = lookup(robot, "#exam-assets-question-select-" + secondBooklet.getId(),
				RadioButton.class);
		Button useSelected = lookup(robot, "#exam-assets-use-selected-booklet", Button.class);

		// The existing active booklet is preselected, but the user can explicitly
		// choose
		// another persisted Question booklet.
		assertFalse(useSelected.isDisabled());
		fireControl(robot, secondSelection);
		assertTrue(secondSelection.isSelected());

		// Inspecting the selected booklet must remain separate from activating it.
		fireControl(robot, "#exam-assets-question-view-" + secondBooklet.getId());
		WaitForAsyncUtils.waitForFxEvents();
		assertEquals(PdfWorkspacePane.DocumentMode.VIEWER, pdfWorkspace().getDisplayedDocument());
		assertEquals(originalBooklet.getId(), examMetadataPane().getBooklet().getId());
		fireControl(robot, useSelected);
		WaitForAsyncUtils.waitForFxEvents();

		// Successful activation closes VIEWER mode, opens the selected Question source
		// for capture and returns the existing live Capture workspace to the mode host.
		assertEquals(PdfWorkspacePane.DocumentMode.EXAM, pdfWorkspace().getDisplayedDocument());
		assertEquals(secondBooklet.getId(), examMetadataPane().getBooklet().getId());
		assertTrue(robot.lookup("#capture-workspace-mode").tryQuery().isPresent());
		assertTrue(robot.lookup("#exam-assets-workspace").tryQuery().isEmpty());
		Label activeExam = lookup(robot, "#active-exam-booklet", Label.class);
		assertEquals("QCAA 2024 External Assessment — Paper 2 [ACTIVE]", activeExam.getText());
	}

	@Test
	void specialisedWorkspaceShowsSubjectReadOnlyAndDashboardRestoresEditing(FxRobot robot) throws Exception {
		showCaptureWorkspaceForTest();
		@SuppressWarnings("unchecked")
		ComboBox<Subject> subjects = lookup(robot, "#curriculum-subject", ComboBox.class);
		Button addSubject = lookup(robot, "#add-subject", Button.class);
		Label readOnlySubject = lookup(robot, "#working-subject-value", Label.class);

		// Capture and Exam / Assets may display Subject context but cannot change it.
		assertFalse(subjects.isVisible());
		assertFalse(subjects.isManaged());
		assertFalse(addSubject.isVisible());
		assertFalse(addSubject.isManaged());
		assertTrue(readOnlySubject.isVisible());
		assertTrue(readOnlySubject.isManaged());
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "showCorpusDashboardHome", new Class<?>[0]);
			return null;
		}).get();
		WaitForAsyncUtils.waitForFxEvents();

		// Returning home restores the one authoritative editing surface.
		assertTrue(subjects.isVisible());
		assertTrue(subjects.isManaged());
		assertTrue(addSubject.isVisible());
		assertTrue(addSubject.isManaged());
		assertFalse(readOnlySubject.isVisible());
		assertFalse(readOnlySubject.isManaged());
	}

	@Override
	@Start
	void start(Stage stage) throws Exception {

		// TestFX reuses its primary Stage, including explicit sizes and constraints
		// from other methods/classes. Let production choose the Scene size on a fresh
		// Stage rather than forcing the dimensions that this class asserts.
		Stage workspaceStage = new Stage(stage.getStyle());
		FxToolkit.toolkitContext().setRegisteredStage(workspaceStage);
		super.start(workspaceStage);
	}

	@Override
	@AfterEach
	void stopApplication() throws Exception {
		try {
			super.stopApplication();
		} finally {
			if (primaryStage != null) {
				WaitForAsyncUtils.asyncFx(primaryStage::close).get(FxToolkit.toolkitContext().getSetupTimeoutInMillis(),
						TimeUnit.MILLISECONDS);
			}
		}
	}

	@Test
	void workingSubjectChangeClearsPendingLegacyImportRequirements(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		fireControl(robot, "#change-exam-assets");
		WaitForAsyncUtils.waitForFxEvents();
		ExamAssetsPane pane = field(application, "examAssetsPane", ExamAssetsPane.class);
		robot.interact(() -> pane.showLegacyImportRequirements("2019", Path.of("legacy-questions.xlsx"),
				List.of(new LegacyBookletRequirement("QCAA", 2020, "Paper 1")), () -> {
				}, () -> {
				}));
		VBox status = lookup(robot, "#exam-assets-legacy-import-requirements", VBox.class);
		assertTrue(status.isManaged());
		ComboBox<Subject> subjects = comboBox(robot, "#curriculum-subject");
		Subject physics = subjects.getItems().stream().filter(subject -> "Physics".equals(subject.getName()))
				.findFirst().orElseThrow();
		robot.interact(() ->

		// Direct selection exercises Working Subject semantics rather than ComboBox
		// pointer behaviour.
		subjects.getSelectionModel().select(physics));
		WaitForAsyncUtils.waitFor(Constants.TIMEOUT, TimeUnit.SECONDS, () -> !status.isManaged());

		// Requirements derived from Chemistry must not survive after Physics becomes
		// the authoritative application Subject.
		assertFalse(status.isVisible());
		assertFalse(status.isManaged());
	}

	@Test
	void workingSubjectContextUsesSingleSubjectRow(FxRobot robot) {
		ComboBox<?> subject = lookup(robot, "#curriculum-subject", ComboBox.class);
		Label readOnlySubject = lookup(robot, "#working-subject-value", Label.class);
		Label subjectLabel = lookup(robot, "#working-subject-label", Label.class);
		Button addSubject = lookup(robot, "#add-subject", Button.class);
		Parent workingSubjectContext = lookup(robot, "#working-subject-context", Parent.class);

		// Subject context still occupies exactly one application-context row. The
		// editable selector and read-only presentation share the same value position.
		assertEquals(1, workingSubjectContext.getChildrenUnmodifiable().size());
		Node subjectRow = workingSubjectContext.getChildrenUnmodifiable().getFirst();
		assertTrue(subjectRow instanceof javafx.scene.layout.GridPane);
		assertEquals(subjectRow, subjectLabel.getParent());
		assertEquals("Subject", subjectLabel.getText());

		// The selector and read-only value are alternatives in one StackPane. That
		// value and the compact + action then share the control side of the same row.
		Parent subjectValue = subject.getParent();
		assertTrue(subjectValue instanceof javafx.scene.layout.StackPane);
		assertEquals(subjectValue, readOnlySubject.getParent());
		assertEquals(subjectValue.getParent(), addSubject.getParent());
		assertEquals(subjectRow, addSubject.getParent().getParent());
		assertEquals("+", addSubject.getText());
		assertEquals("Add Subject", addSubject.getTooltip().getText());

		// Subject remains the visual heading for application-level context.
		primaryStage.getScene().getRoot().applyCss();
		assertTrue(subjectLabel.getFont().getStyle().contains("Bold"));
	}

	@Test
	void workingSubjectCurriculumRefreshRunsOffFxThreadAndDiscardsStaleSnapshot(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ComboBox<Subject> subjects = comboBox(robot, "#curriculum-subject");
		Subject physics = subjects.getItems().stream().filter(subject -> "Physics".equals(subject.getName()))
				.findFirst().orElseThrow();
		Subject biology = subjects.getItems().stream().filter(subject -> "Biology".equals(subject.getName()))
				.findFirst().orElseThrow();
		CurriculumSelectionModel model = field(application, "curriculumSelectionModel", CurriculumSelectionModel.class);
		ComboBox<SyllabusVersion> syllabuses = comboBox(robot, "#curriculum-syllabus");
		ComboBox<CurriculumNode> units = comboBox(robot, "#curriculum-unit");
		CountDownLatch physicsStarted = new CountDownLatch(1);
		CountDownLatch releasePhysics = new CountDownLatch(1);
		CountDownLatch physicsFinished = new CountDownLatch(1);
		CountDownLatch biologyFinished = new CountDownLatch(1);
		AtomicBoolean persistenceRanOnFxThread = new AtomicBoolean(false);
		Function<Subject, CurriculumSelectionModel.SubjectSnapshot> loader = subject -> {
			if (Platform.isFxApplicationThread()) {

				// Curriculum persistence must never move back onto the JavaFX thread.
				persistenceRanOnFxThread.set(true);
			}
			if (physics.equals(subject)) {
				physicsStarted.countDown();
				try {

					// Hold the older Subject so Biology can become authoritative first.
					if (!releasePhysics.await(Constants.TIMEOUT, TimeUnit.SECONDS)) {
						throw new AssertionError("Timed out waiting to release Physics curriculum load");
					}
				} catch (InterruptedException exception) {
					Thread.currentThread().interrupt();
					throw new RuntimeException(exception);
				}
			}
			CurriculumSelectionModel.SubjectSnapshot snapshot = model.loadSubjectSnapshot(subject);
			if (physics.equals(subject)) {
				physicsFinished.countDown();
			} else if (biology.equals(subject)) {
				biologyFinished.countDown();
			}
			return snapshot;
		};
		setField(application, "workingSubjectCurriculumSnapshotLoader", loader);
		try {
			robot.interact(() ->

			// Direct selection tests application state rather than mouse hit-testing.
			subjects.getSelectionModel().select(physics));
			assertTrue(physicsStarted.await(Constants.TIMEOUT, TimeUnit.SECONDS));
			assertFalse(persistenceRanOnFxThread.get());
			AtomicBoolean previousCurriculumCleared = new AtomicBoolean();
			robot.interact(() ->

			// Chemistry choices must disappear before the blocked Physics persistence
			// operation completes.
			previousCurriculumCleared.set(
					syllabuses.getItems().isEmpty() && syllabuses.getValue() == null && units.getItems().isEmpty()));
			assertTrue(previousCurriculumCleared.get());
			robot.interact(() ->

			// The later Biology selection must proceed while Physics is still blocked.
			subjects.getSelectionModel().select(biology));
			assertTrue(biologyFinished.await(Constants.TIMEOUT, TimeUnit.SECONDS));
			WaitForAsyncUtils.waitFor(Constants.TIMEOUT, TimeUnit.SECONDS, () -> {
				AtomicBoolean biologyApplied = new AtomicBoolean();
				robot.interact(() ->

				// Biology has one historical syllabus and deliberately no current
				// syllabus in the shared workflow fixture.
				biologyApplied.set(biology.equals(subjects.getValue()) && biology.equals(model.getSubject())
						&& syllabuses.getItems().size() == 1
						&& biology.equals(syllabuses.getItems().getFirst().getSubject())
						&& syllabuses.getValue() == null && units.getItems().isEmpty()));
				return biologyApplied.get();
			});

			// Now let the obsolete Physics worker complete.
			releasePhysics.countDown();
			assertTrue(physicsFinished.await(Constants.TIMEOUT, TimeUnit.SECONDS));
			WaitForAsyncUtils.waitForFxEvents();
			assertFalse(persistenceRanOnFxThread.get());

			// Completion of the stale worker must not restore Physics curriculum data.
			assertEquals(biology, subjects.getValue());
			assertEquals(biology, model.getSubject());
			assertEquals(1, syllabuses.getItems().size());
			assertEquals(biology, syllabuses.getItems().getFirst().getSubject());
			assertNull(syllabuses.getValue());
			assertTrue(units.getItems().isEmpty());
		} finally {
			releasePhysics.countDown();
		}
	}

	@Test
	void workingSubjectIsVisuallySeparateFromClassification(FxRobot robot) throws Exception {
		showCaptureWorkspaceForTest();
		ComboBox<?> subject = lookup(robot, "#curriculum-subject", ComboBox.class);
		Node workingSubjectContext = lookup(robot, "#working-subject-context", Node.class);
		Node classificationContext = lookup(robot, "#classification-context", Node.class);

		// The Subject selector belongs to application context, not inside the
		// Question-classification section.
		assertTrue(isDescendantOf(subject, workingSubjectContext));
		assertFalse(isDescendantOf(subject, classificationContext));
		ComboBox<?> syllabus = lookup(robot, "#curriculum-syllabus", ComboBox.class);

		// Syllabus selection still belongs to classification within the already
		// selected Subject.
		assertTrue(isDescendantOf(syllabus, classificationContext));
	}

	@Test
	void workingSubjectRefreshRecordsCorrelatedDiagnostics(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		Path csv = Files.createTempDirectory("working-subject-diagnostics-").resolve("performance.csv");
		setField(application, "performanceRecorder", new PerformanceRecorder(true, csv));
		ComboBox<Subject> subjects = comboBox(robot, "#curriculum-subject");
		Subject physics = subjects.getItems().stream().filter(subject -> "Physics".equals(subject.getName()))
				.findFirst().orElseThrow();

		// Exercise the real Subject selection. Do not bypass
		// the application-owned asynchronous refresh route.
		robot.interact(() -> subjects.getSelectionModel().select(physics));

		// The parent CSV record is emitted only after publication
		// of the completed Subject snapshot.
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> {
			if (!Files.isRegularFile(csv)) {
				return false;
			}
			try {
				return Files.readAllLines(csv).stream()
						.anyMatch(line -> line.contains(",workingSubject.refresh,") && line.contains(",true,"));
			} catch (IOException exception) {
				return false;
			}
		});
		WaitForAsyncUtils.waitForFxEvents();
		List<String[]> rows = Files.readAllLines(csv).stream().skip(1).map(line -> line.split(",", -1)).toList();
		String[] parent = rows.stream().filter(row -> row[3].equals("workingSubject.refresh")).findFirst()
				.orElseThrow();
		assertEquals("0", parent[2]);
		assertEquals("true", parent[5]);
		for (String phase : List.of("workingSubject.curriculum", "workingSubject.questions",
				"workingSubject.publish")) {
			String[] child = rows.stream().filter(row -> row[3].equals(phase)).findFirst().orElseThrow();
			assertEquals(parent[1], child[2], phase);
			assertEquals("true", child[5], phase);
		}
		CurriculumSelectionModel model = field(application, "curriculumSelectionModel", CurriculumSelectionModel.class);
		assertEquals(physics, model.getSubject());
		assertEquals(physics, subjects.getValue());
	}

	private void assertCaptureLayoutSettles(FxRobot robot, ScrollPane captureScroll, Node classification,
			ListView<DescriptorMatch> results, ScrollPane partsScroll) throws InterruptedException {
		List<double[]> samples = new ArrayList<>();
		CountDownLatch completed = new CountDownLatch(1);
		AnimationTimer timer = new AnimationTimer() {

			private int pulses;

			@Override
			public void handle(long now) {

				// Record the geometry of the connected layout surfaces.
				// All measurements occur on the JavaFX application thread.
				samples.add(new double[] { captureScroll.getViewportBounds().getWidth(),
						captureScroll.getViewportBounds().getHeight(), classification.getLayoutBounds().getWidth(),
						classification.getLayoutBounds().getHeight(), results.getWidth(), results.getHeight(),
						partsScroll.getWidth(), partsScroll.getHeight() });
				pulses++;
				if (pulses >= 20) {
					stop();
					completed.countDown();
				}
			}
		};
		robot.interact(timer::start);
		try {
			assertTrue(completed.await(10, TimeUnit.SECONDS), "JavaFX did not produce the required layout samples");
		} finally {
			robot.interact(timer::stop);
		}
		assertEquals(20, samples.size());

		// Allow ten pulses for the layout transition. Once settled,
		// none of the connected panes should keep alternating size.
		double[] settled = samples.get(10);
		assertTrue(settled[0] > 0.0 && settled[1] > 0.0, "The Capture viewport must have usable dimensions");
		for (int sampleIndex = 11; sampleIndex < samples.size(); sampleIndex++) {
			double[] measured = samples.get(sampleIndex);
			for (int dimension = 0; dimension < settled.length; dimension++) {
				assertEquals(settled[dimension], measured[dimension], 0.75,
						"Capture layout continued resizing: " + "sample=" + sampleIndex + ", dimension=" + dimension);
			}
		}
	}

	private Path createPdf(Path path, int pageCount) throws Exception {
		if (pageCount < 1) {
			throw new IllegalArgumentException("pageCount must be positive");
		}
		try (PDDocument document = new PDDocument()) {

			// Different page counts guarantee different PDF content hashes rather than
			// relying on filenames to make otherwise identical test documents distinct.
			for (int page = 0; page < pageCount; page++) {
				document.addPage(new PDPage());
			}
			document.save(path.toFile());
		}
		return path;
	}

	private AtomicInteger installControlledQuestionRead(CountDownLatch readStarted, CountDownLatch releaseRead,
			boolean failFirstRead) throws Exception {
		QuestionRepository original = field(questionCapturePane(), "questionRepository", QuestionRepository.class);
		AtomicInteger reads = new AtomicInteger();
		QuestionRepository controlled = (QuestionRepository) Proxy.newProxyInstance(
				QuestionRepository.class.getClassLoader(), new Class<?>[] { QuestionRepository.class },
				(_, method, arguments) -> {
					if ("findAll".equals(method.getName()) && reads.incrementAndGet() == 1) {
						readStarted.countDown();
						try {
							if (!releaseRead.await(10, TimeUnit.SECONDS)) {
								throw new IllegalStateException("Timed out waiting to release save worker");
							}
						} catch (InterruptedException exception) {
							Thread.currentThread().interrupt();
							throw new IllegalStateException("Question save worker interrupted", exception);
						}
						if (failFirstRead) {
							throw new IllegalStateException("Injected Question save read failure");
						}
					}
					try {
						return method.invoke(original, arguments);
					} catch (InvocationTargetException exception) {
						throw exception.getCause();
					}
				});
		setField(questionCapturePane(), "questionRepository", controlled);
		return reads;
	}

	private boolean isDescendantOf(Node node, Node ancestor) {
		Parent parent = node.getParent();
		while (parent != null) {
			if (parent == ancestor) {
				return true;
			}
			parent = parent.getParent();
		}
		return false;
	}

	private ExamBooklet openDashboardNewQuestionCaptureAtExpectedCount(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot, "Chemistry", "QCAA", 2025, "External Assessment", "Paper 1",
				ExamBookletQuestionFormat.WRITTEN_RESPONSE);
		Question initial = captureQuestion(robot, "9a");
		assertTrue(initial.hasSourceQuestion());

		// Construct a genuine persisted 1/1 count. One part of one source
		// Question counts as one top-level Question.
		SqliteExamWriter writer = new SqliteExamWriter(new SqliteDatabase(databasePath));
		ExamBooklet booklet = writer.updateExamBookletPlanning(initial.getBooklet(),
				initial.getBooklet().getQuestionFormat(), 1);
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "refreshAndShowCorpusDashboardHome", new Class<?>[0]);
			return null;
		}).get();
		Node root = primaryStage.getScene().getRoot();
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> evaluateOnFx(robot, () -> {
			Node node = root.lookup("#corpus-dashboard-booklets");
			if (!(node instanceof TableView<?> table) || table.getItems().size() != 1) {
				return false;
			}
			if (!(table.getItems().getFirst() instanceof BookletCorpusStatus status)) {
				return false;
			}
			return status.booklet().getId() == booklet.getId()
					&& Integer.valueOf(1).equals(status.expectedTopLevelQuestionCount())
					&& status.encounteredTopLevelQuestionCount() == 1;
		}));
		@SuppressWarnings("unchecked")
		TableView<BookletCorpusStatus> booklets = lookupOnFx(robot, root, "#corpus-dashboard-booklets",
				TableView.class);
		robot.interact(() -> booklets.getSelectionModel().selectFirst());
		Button capture = lookupOnFx(robot, root, "#corpus-dashboard-capture-questions", Button.class);
		assertFalse(capture.isDisabled());
		fireControl(robot, capture);

		// This used to warn immediately at 1/1. The code has not been entered
		// yet, so source-part versus new-top-level cannot be determined.
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> evaluateOnFx(robot,
						() -> root.lookup("#capture-workspace") != null && examMetadataPane().getBooklet() != null
								&& examMetadataPane().getBooklet().getId() == booklet.getId()
								&& pdfWorkspace().getDisplayedDocument() == PdfWorkspacePane.DocumentMode.EXAM
								&& !((ApplicationBusyOverlay) root).isBusy()));
		assertFalse(nodePresentOnFx(robot, root, "#question-capture-count-confirmation"));
		return booklet;
	}

	private void stageDashboardQuestionRegion(FxRobot robot, String code) throws Exception {
		TextField questionCode = lookup(robot, "#question-code", TextField.class);
		TextField marks = lookup(robot, "#question-marks", TextField.class);
		robot.interact(() -> {
			questionCode.setText(code);
			marks.setText("1");
		});

		// A newly opened capture workspace restores the same authoritative
		// Subject but needs a selected classification for the new part.
		selectFirst(robot, "#curriculum-unit");
		selectFirst(robot, "#curriculum-topic");
		selectFirstFinalClassification(robot);

		// PDF-region selection is intentionally geometric; ordinary
		// control activation is performed through fireControl.
		dragRegionOnDisplayedPage(robot);
		fireControl(robot, "#add-question-region");
		assertTrue(questionCapturePane().hasAcceptedRegions());
	}

	private void stageQuestionForBusyTest(FxRobot robot, String code) throws Exception {
		TextField questionCode = lookup(robot, "#question-code", TextField.class);
		TextField marks = lookup(robot, "#question-marks", TextField.class);
		robot.interact(() -> {
			questionCode.setText(code);
			marks.setText("1");
		});

		// Region geometry is genuinely pointer-based behaviour.
		dragRegionOnDisplayedPage(robot);
		fireControl(robot, "#add-question-region");
		Button save = lookup(robot, "#save-question", Button.class);
		assertFalse(save.isDisabled());
	}
}
