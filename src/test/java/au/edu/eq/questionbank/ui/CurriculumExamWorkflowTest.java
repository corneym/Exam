package au.edu.eq.questionbank.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testfx.api.FxRobot;
import org.testfx.framework.junit5.Start;
import org.testfx.util.WaitForAsyncUtils;

import au.edu.eq.questionbank.ApplicationConfig;
import au.edu.eq.questionbank.Constants;
import au.edu.eq.questionbank.ManagedDataLayout;
import au.edu.eq.questionbank.model.AnswerFile;
import au.edu.eq.questionbank.model.CurriculumLevel;
import au.edu.eq.questionbank.model.CurriculumNode;
import au.edu.eq.questionbank.model.Descriptor;
import au.edu.eq.questionbank.model.Exam;
import au.edu.eq.questionbank.model.ExamAssetExpectations;
import au.edu.eq.questionbank.model.ExamBooklet;
import au.edu.eq.questionbank.model.ExamBookletQuestionFormat;
import au.edu.eq.questionbank.model.ExamCaptureState;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.QuestionRegion;
import au.edu.eq.questionbank.model.QuestionResponseType;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.model.Subtopic;
import au.edu.eq.questionbank.model.SyllabusVersion;
import au.edu.eq.questionbank.model.Topic;
import au.edu.eq.questionbank.pdf.PdfStore;
import au.edu.eq.questionbank.repository.assessment.BookletApplicabilityReviewRepository;
import au.edu.eq.questionbank.repository.assessment.SqliteAnswerWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteBookletApplicabilityReviewRepository;
import au.edu.eq.questionbank.repository.assessment.SqliteExamWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionRepository;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumMappingReviewWriter;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumRepository;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumWriter;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.repository.sqlite.SqliteDirectChanges;
import au.edu.eq.questionbank.service.audit.BookletCorpusStatus;
import au.edu.eq.questionbank.service.audit.ExamCorpusAuditService;
import au.edu.eq.questionbank.service.audit.ExamCorpusStatus;
import au.edu.eq.questionbank.service.audit.ExamLifecycleService;
import au.edu.eq.questionbank.service.document.SourceDocumentHashService;
import au.edu.eq.questionbank.ui.audit.CorpusDashboardPane;
import au.edu.eq.questionbank.ui.curriculum.CurriculumSelectorPane;
import au.edu.eq.questionbank.ui.exam.ExamAssetsPane;
import au.edu.eq.questionbank.ui.exam.ExamMetadataPane;
import au.edu.eq.questionbank.ui.model.CurriculumSelectionModel;
import au.edu.eq.questionbank.ui.pdf.PdfWorkspacePane;
import javafx.application.Platform;
import javafx.event.ActionEvent;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuItem;
import javafx.scene.control.RadioButton;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.control.ToggleGroup;
import javafx.scene.image.ImageView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;

@Tag("ui")
@Tag("workflow-ui")
class CurriculumExamWorkflowTest extends QuestionBankApplicationUiTestBase {

	@Test
	void addSubjectCreatesAndActivatesStandaloneWorkingSubject(FxRobot robot) throws Exception {
		Button addSubject = lookup(robot, "#add-subject", Button.class);
		ComboBox<Subject> subjects = comboBox(robot, "#curriculum-subject");

		// Open the real application Subject-creation action. The dialog is modal, so
		// schedule the control while leaving the test thread available to complete it.
		Platform.runLater(addSubject::fire);
		waitForDialogShowing(robot, "Add Subject");
		DialogPane dialog = showingDialogPane(robot, "Add Subject");
		Node editorNode = dialog.lookup("#new-subject-name");
		assertTrue(editorNode instanceof TextField);
		TextField subjectName = (TextField) editorNode;
		robot.interact(() -> subjectName.setText("Geography"));
		Node okNode = dialog.lookupButton(ButtonType.OK);
		assertTrue(okNode instanceof Button);
		robot.interact(((Button) okNode)::fire);
		WaitForAsyncUtils.waitForFxEvents();
		Subject geography = subjects.getItems().stream().filter(subject -> "Geography".equals(subject.getName()))
				.findFirst().orElseThrow(() -> new AssertionError("New Subject was not loaded into the selector"));

		// Creation must immediately establish the new Subject as authoritative
		// application context.
		assertEquals(geography, subjects.getValue());
		assertEquals(geography, field(application, "workingSubject", Subject.class));
		SqliteCurriculumRepository curriculumRepository = new SqliteCurriculumRepository(
				new SqliteDatabase(databasePath));

		// The Subject itself must be persisted independently of curriculum creation.
		assertTrue(curriculumRepository.findAllSubjects().stream()
				.anyMatch(subject -> subject.getId() == geography.getId() && "Geography".equals(subject.getName())));
		assertTrue(curriculumRepository.findVersionsForSubject(geography).isEmpty());

		// Subject creation must likewise create no implicit Exam structure.
		SqliteExamWriter storedExamWriter = new SqliteExamWriter(new SqliteDatabase(databasePath));
		assertTrue(storedExamWriter.findExamsForSubject(geography).isEmpty());

		// Wait for the asynchronous Dashboard generation rather than treating Subject
		// selection alone as proof that its persistence-backed home state has loaded.
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> robot.lookup("#corpus-dashboard-no-exams").tryQuery().map(Node::isVisible).orElse(false));
		Label noExams = lookup(robot, "#corpus-dashboard-no-exams", Label.class);
		Button addExam = lookup(robot, "#corpus-dashboard-add-exam", Button.class);
		Label curriculumStatus = lookup(robot, "#corpus-dashboard-mapping-review", Label.class);
		Button addCurriculum = lookup(robot, "#corpus-dashboard-add-curriculum", Button.class);
		Button mapCurriculum = lookup(robot, "#corpus-dashboard-map-curriculum", Button.class);

		// A new Subject has no curriculum yet. Exam creation remains unavailable until
		// that authoritative prerequisite has been added.
		assertEquals("Add curriculum before adding an Exam.", noExams.getText());
		assertTrue(noExams.isVisible());
		assertTrue(addExam.isDisable());

		// Curriculum absence is distinct from a curriculum whose mapping review is not
		// applicable. Creation remains available while mapping remains unavailable.
		assertEquals("No curriculum has been added.", curriculumStatus.getText());
		assertEquals("+", addCurriculum.getText());
		assertFalse(addCurriculum.isDisable());
		assertTrue(mapCurriculum.isDisable());
	}

	@Test
	void applicationStartsOnCorpusDashboardHome(FxRobot robot) {
		Node home = robot.lookup("#corpus-dashboard-home").query();
		Node dashboardSection = robot.lookup("#corpus-dashboard-home-section").query();
		Node subjectHost = robot.lookup("#corpus-dashboard-subject-host").query();
		Node subjectContext = robot.lookup("#working-subject-context").query();
		ComboBox<Subject> subjects = comboBox(robot, "#curriculum-subject");

		// The application opens on its operational home surface before any Subject has
		// been chosen.
		assertTrue(home.isVisible());
		assertNull(subjects.getValue());
		assertTrue(robot.lookup("#corpus-dashboard-no-subject").tryQuery().isPresent());

		// The one authoritative Subject row now belongs inside the Dashboard title
		// region rather than a full-width strip above the application.
		assertEquals(subjectHost, subjectContext.getParent());
		assertNotNull(dashboardSection);
		assertTrue(robot.lookup("#corpus-dashboard-refresh").tryQuery().isEmpty());

		// Capture remains constructed and reusable, but it is not the startup surface.
		assertTrue(robot.lookup("#workspace-split-pane").tryQuery().isEmpty());
	}

	@Test
	void canSelectAndPersistHistoricalSyllabusClassification(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet originalBooklet = examMetadataPane().getBooklet();
		assertNotNull(originalBooklet);
		CurriculumSelectionModel model = field(application, "curriculumSelectionModel", CurriculumSelectionModel.class);
		ComboBox<Subject> subjects = comboBox(robot, "#curriculum-subject");
		ComboBox<SyllabusVersion> syllabuses = comboBox(robot, "#curriculum-syllabus");
		ComboBox<CurriculumNode> units = comboBox(robot, "#curriculum-unit");
		ComboBox<CurriculumNode> topics = comboBox(robot, "#curriculum-topic");
		ComboBox<CurriculumNode> subtopics = comboBox(robot, "#curriculum-subtopic");
		ComboBox<CurriculumNode> descriptors = comboBox(robot, "#curriculum-descriptor");
		assertEquals(2, syllabuses.getItems().size());
		assertNotNull(syllabuses.getValue());
		assertEquals("2025", syllabuses.getValue().getName());
		assertEquals(1, units.getItems().size());
		assertEquals("1", units.getItems().getFirst().getCode());
		assertTrue(subtopics.getItems().isEmpty());
		assertNotNull(descriptors.getValue());
		assertEquals("2025", model.getClassification().getSyllabusVersion().getName());
		SyllabusVersion historicalSelection = selectSyllabus(robot, "2019");
		WaitForAsyncUtils.waitForFxEvents();
		assertEquals("2019", syllabuses.getValue().getName());
		assertEquals(1, units.getItems().size());
		assertEquals("3", units.getItems().getFirst().getCode());
		assertTrue(topics.getItems().isEmpty());
		assertTrue(subtopics.getItems().isEmpty());
		assertTrue(descriptors.getItems().isEmpty());
		assertFalse(units.isDisabled());
		assertTrue(topics.isDisabled());
		assertTrue(subtopics.isDisabled());
		assertTrue(descriptors.isDisabled());
		assertNull(units.getValue());
		assertNull(topics.getValue());
		assertNull(subtopics.getValue());
		assertNull(descriptors.getValue());
		assertNull(model.getUnit());
		assertNull(model.getTopic());
		assertNull(model.getSubtopic());
		assertNull(model.getDescriptor());
		assertNull(model.getClassification());
		assertEquals("Chemistry", subjects.getValue().getName());
		assertEquals(subjects.getValue(), model.getSubject());
		assertEquals(originalBooklet, examMetadataPane().getBooklet());
		selectFirst(robot, "#curriculum-unit");
		selectFirst(robot, "#curriculum-topic");
		selectFirstFinalClassification(robot);
		CurriculumNode historicalClassification = model.getClassification();
		assertNotNull(historicalClassification);
		assertEquals("3.1.1", historicalClassification.getCode());
		assertEquals(historicalSelection, historicalClassification.getSyllabusVersion());
		Question question = captureQuestion(robot, "H1");
		Question restored = new SqliteQuestionRepository(new SqliteDatabase(databasePath)).findById(question.getId())
				.orElseThrow();
		assertEquals(historicalClassification.getId(), restored.getClassification().getId());
		assertEquals(historicalSelection, restored.getClassification().getSyllabusVersion());
		assertFalse(restored.getClassification().getSyllabusVersion().isCurrent());
		assertEquals(2024, restored.getExam().getYear());
		assertEquals(historicalSelection, syllabuses.getValue());
		assertEquals(historicalSelection, model.getSyllabusVersion());
		assertNull(model.getClassification());
		assertFalse(units.isDisabled());
	}

	@Test
	void canSelectSubjectWithOnlyHistoricalSyllabus(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ComboBox<Subject> subjects = comboBox(robot, "#curriculum-subject");
		ComboBox<SyllabusVersion> syllabuses = comboBox(robot, "#curriculum-syllabus");
		ComboBox<CurriculumNode> units = comboBox(robot, "#curriculum-unit");
		selectSubject(robot, "Biology");
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> {
			AtomicBoolean loaded = new AtomicBoolean();
			robot.interact(() ->

			// Biology deliberately has one historical syllabus and no current version.
			// Wait for that observable snapshot rather than assuming one FX pulse is
			// sufficient for the background persistence work.
			loaded.set(subjects.getValue() != null && "Biology".equals(subjects.getValue().getName())
					&& syllabuses.getItems().size() == 1 && "2019".equals(syllabuses.getItems().getFirst().getName())
					&& syllabuses.getValue() == null));
			return loaded.get();
		});
		assertEquals("Biology", subjects.getValue().getName());
		assertNull(examMetadataPane().getBooklet());
		assertEquals(1, syllabuses.getItems().size());
		assertEquals("2019", syllabuses.getItems().getFirst().getName());
		assertNull(syllabuses.getValue());
		assertFalse(syllabuses.isDisabled());
		assertTrue(units.getItems().isEmpty());
		assertTrue(units.isDisabled());
		SyllabusVersion historical = syllabuses.getItems().getFirst();
		robot.interact(() -> syllabuses.setValue(historical));
		WaitForAsyncUtils.waitForFxEvents();

		// Explicit historical-syllabus selection remains an ordinary curriculum
		// navigation operation after the Working Subject snapshot has completed.
		assertEquals(historical, syllabuses.getValue());
		assertEquals(1, units.getItems().size());
		assertEquals("2", units.getItems().getFirst().getCode());
		assertFalse(units.isDisabled());
		selectFirst(robot, "#curriculum-unit");
		selectFirst(robot, "#curriculum-topic");
		selectFirstFinalClassification(robot);
		CurriculumSelectionModel model = field(application, "curriculumSelectionModel", CurriculumSelectionModel.class);
		assertEquals(historical, model.getClassification().getSyllabusVersion());
		assertEquals("2.1.1", model.getClassification().getCode());
	}

	@Test
	void capturesQuestionWithSubtopicClassification(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot, "Physics");
		Question savedQuestion = captureQuestion(robot, "P1");
		assertEquals("Physics", savedQuestion.getExam().getSubject().getName());
		assertEquals(CurriculumLevel.SUBTOPIC, savedQuestion.getClassification().getLevel());
		assertEquals(savedQuestion.getExam().getSubject(),
				savedQuestion.getClassification().getSyllabusVersion().getSubject());
	}

	@Test
	void captureWorkspaceKeepsSubjectAndActiveExamFixedAboveScrollableWork(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "showCaptureWorkspaceMode", new Class<?>[0]);
			return null;
		}).get();
		WaitForAsyncUtils.waitForFxEvents();
		BorderPane preview = field(application, "workspacePreviewPane", BorderPane.class);
		Node subjectHost = lookup(robot, "#workspace-subject-host", Node.class);
		VBox captureMode = lookup(robot, "#capture-workspace-mode", VBox.class);
		Node activeExam = lookup(robot, "#active-exam-context", Node.class);
		ScrollPane captureScroll = lookup(robot, "#capture-workspace-scroll", ScrollPane.class);
		Node captureWork = lookup(robot, "#capture-workspace", Node.class);

		// Working Subject belongs to the permanent left-workspace header and therefore
		// cannot move when the Capture body scrolls.
		assertSame(subjectHost, preview.getTop());

		// Active Exam / Booklet and the scroll pane are siblings. Only Classification,
		// Question and Answer content is inside the scrollable viewport.
		assertSame(captureMode, activeExam.getParent());
		assertSame(captureMode, captureScroll.getParent());
		assertSame(captureWork, captureScroll.getContent());
	}

	@Test
	void changingSubjectInvalidatesPreviouslySetExamMetadata(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		assertNotNull(examMetadataPane().getBooklet());
		PdfWorkspacePane workspace = pdfWorkspace();
		var pageView = lookup(robot, "#pdf-page-view", javafx.scene.image.ImageView.class);
		var pageLabel = lookup(robot, "#pdf-page-label", javafx.scene.control.Label.class);
		assertTrue(workspace.hasExamPdf());
		assertNotNull(pageView.getImage());
		ComboBox<Subject> subjects = comboBox(robot, "#curriculum-subject");
		selectSubject(robot, "Physics");

		// Accepted Subject change invalidates its previous Exam and PDF immediately;
		// it does not wait for the asynchronous Subject snapshot to finish loading.
		assertNull(examMetadataPane().getBooklet());
		assertEquals("Physics", subjects.getValue().getName());
		assertFalse(workspace.hasExamPdf());
		assertNull(workspace.getAnswerPdfSession());
		assertNull(pageView.getImage());
		assertEquals("No PDF selected", pageLabel.getText());
	}

	@Test
	void clearingSyllabusThenSubjectClearsDependentControls(FxRobot robot) throws Exception {

		// Classification is now a specialised Capture surface rather than startup
		// content. Enter Capture before testing its syllabus hierarchy.
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "showCaptureWorkspaceMode", new Class<?>[0]);
			return null;
		}).get();

		// Dynamic re-parenting is complete on the FX thread, but TestFX selector lookup
		// needs the following JavaFX pulse before querying the newly mounted subtree.
		WaitForAsyncUtils.waitForFxEvents();
		ComboBox<Subject> subjects = comboBox(robot, "#curriculum-subject");
		ComboBox<SyllabusVersion> syllabuses = comboBox(robot, "#curriculum-syllabus");
		ComboBox<CurriculumNode> units = comboBox(robot, "#curriculum-unit");
		ComboBox<CurriculumNode> topics = comboBox(robot, "#curriculum-topic");
		ComboBox<CurriculumNode> subtopics = comboBox(robot, "#curriculum-subtopic");
		ComboBox<CurriculumNode> descriptors = comboBox(robot, "#curriculum-descriptor");
		selectSubject(robot, "Chemistry");
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> {
			AtomicBoolean loaded = new AtomicBoolean();
			robot.interact(() ->

			// Chemistry's current syllabus and root Unit prove that asynchronous
			// curriculum publication has completed.
			loaded.set(subjects.getValue() != null && "Chemistry".equals(subjects.getValue().getName())
					&& syllabuses.getItems().size() == 2 && syllabuses.getValue() != null
					&& "2025".equals(syllabuses.getValue().getName()) && !units.getItems().isEmpty()));
			return loaded.get();
		});

		// Classification controls are deliberately inactive while Question capture is
		// idle. Start the production new-Question state directly because ordinary new
		// capture is now entered from Dashboard or Exam/Assets rather than a local
		// button.
		robot.interact(questionCapturePane()::startNewQuestionCapture);
		selectFirst(robot, "#curriculum-unit");
		selectFirst(robot, "#curriculum-topic");
		selectFirstFinalClassification(robot);
		CurriculumSelectionModel model = field(application, "curriculumSelectionModel", CurriculumSelectionModel.class);
		robot.interact(() -> syllabuses.getSelectionModel().clearSelection());
		assertEquals("Chemistry", subjects.getValue().getName());
		assertEquals(subjects.getValue(), model.getSubject());
		assertNull(syllabuses.getValue());
		assertNull(model.getSyllabusVersion());
		assertNull(model.getUnit());
		assertNull(model.getTopic());
		assertNull(model.getSubtopic());
		assertNull(model.getDescriptor());
		assertNull(model.getClassification());
		assertFalse(syllabuses.isDisabled());
		assertEquals(2, syllabuses.getItems().size());
		for (ComboBox<CurriculumNode> box : List.of(units, topics, subtopics, descriptors)) {
			assertNull(box.getValue());
			assertTrue(box.getItems().isEmpty());
			assertTrue(box.isDisabled());
		}
		selectSyllabus(robot, "2019");
		selectFirst(robot, "#curriculum-unit");
		selectFirst(robot, "#curriculum-topic");
		selectFirstFinalClassification(robot);
		robot.interact(() ->

		// Clearing Working Subject is itself an accepted Subject transition, but it
		// requires no replacement persistence snapshot.
		subjects.getSelectionModel().clearSelection());
		assertNull(model.getSubject());
		assertNull(model.getSyllabusVersion());
		assertNull(model.getUnit());
		assertNull(model.getTopic());
		assertNull(model.getSubtopic());
		assertNull(model.getDescriptor());
		assertNull(model.getClassification());
		assertNull(syllabuses.getValue());
		assertTrue(syllabuses.getItems().isEmpty());
		assertTrue(syllabuses.isDisabled());
		for (ComboBox<CurriculumNode> box : List.of(units, topics, subtopics, descriptors)) {
			assertNull(box.getValue());
			assertTrue(box.getItems().isEmpty());
			assertTrue(box.isDisabled());
		}

		// Clearing the authoritative application Subject must also clear the Subject
		// used to filter both capture queues.
		assertNull(field(application, "workingSubject", Subject.class));
		assertNull(field(questionCapturePane(), "workingSubject", Subject.class));
		assertNull(field(answerCapturePane(), "workingSubject", Subject.class));
	}

	@Test
	void completeExamAnswerExplanationMetadataIsReadOnlyUntilReactivation(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet booklet = examMetadataPane().getBooklet();
		Exam exam = booklet.getExam();
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteExamWriter examWriter = new SqliteExamWriter(database);
		SqliteAnswerWriter answerWriter = new SqliteAnswerWriter(database, examWriter);
		AnswerFile answerFile = answerWriter.findOrCreateAnswerFile(booklet, "Marking guide",
				"Chemistry/2024/marking-guide.pdf");
		assertFalse(answerFile.hasAnswerExplanations());

		// Establish a historical COMPLETE Exam with an
		// existing Answer booklet.
		persistHistoricalCompleteState(database, exam);
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "showExamAssetsMode", new Class<?>[0]);
			return null;
		}).get();
		WaitForAsyncUtils.waitForFxEvents();
		CheckBox explanations = lookup(robot, "#exam-assets-answer-explanations-" + answerFile.getId(), CheckBox.class);
		Button view = lookup(robot, "#exam-assets-answer-view-" + answerFile.getId(), Button.class);

		// Inspection remains possible, but explanation
		// metadata cannot be modified.
		assertFalse(view.isDisabled());
		assertTrue(explanations.isDisabled());
		assertFalse(explanations.isSelected());

		// Bypass the disabled presentation control deliberately
		// to exercise the persistence-action guard.
		robot.interact(() -> {
			explanations.setSelected(true);
			explanations.getOnAction().handle(new ActionEvent(explanations, explanations));
		});

		// The UI must restore the original recorded state.
		assertFalse(explanations.isSelected());

		// Most importantly, the persisted Answer metadata
		// must remain unchanged.
		AnswerFile unchanged = answerWriter.findAnswerFiles(exam).stream()
				.filter(file -> file.getId() == answerFile.getId()).findFirst().orElseThrow();
		assertFalse(unchanged.hasAnswerExplanations());

		// Reactivation must restore normal metadata editing.
		examWriter.setExamCaptureState(exam, ExamCaptureState.ACTIVE);
		ExamAssetsPane assets = field(application, "examAssetsPane", ExamAssetsPane.class);
		robot.interact(() -> {
			try {
				assets.refresh(exam.getSubject());
			} catch (SQLException exception) {
				throw new RuntimeException(exception);
			}
		});
		CheckBox activeExplanations = lookup(robot, "#exam-assets-answer-explanations-" + answerFile.getId(),
				CheckBox.class);
		assertFalse(activeExplanations.isDisabled());
		assertFalse(activeExplanations.isSelected());

		// The same action must now work on an ACTIVE Exam.
		robot.interact(activeExplanations::fire);
		AnswerFile updated = answerWriter.findAnswerFiles(exam).stream()
				.filter(file -> file.getId() == answerFile.getId()).findFirst().orElseThrow();
		assertTrue(updated.hasAnswerExplanations());
	}

	@Test
	void completeExamBookletCanBeViewedButNotActivatedForCapture(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet booklet = examMetadataPane().getBooklet();
		assertNotNull(booklet);
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteExamWriter examWriter = new SqliteExamWriter(database);

		// Establish a persisted COMPLETE Exam.
		persistHistoricalCompleteState(database, booklet.getExam());

		// Open the authoritative Exam/Assets workflow with
		// the completed Exam and its booklet selected.
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "showExamAssetsMode", new Class<?>[] { Exam.class, ExamBooklet.class, Runnable.class },
					booklet.getExam(), booklet, (Runnable) () -> {
					});
			return null;
		}).get();
		WaitForAsyncUtils.waitForFxEvents();
		ExamAssetsPane assets = field(application, "examAssetsPane", ExamAssetsPane.class);
		RadioButton selection = lookup(robot, "#exam-assets-question-select-" + booklet.getId(), RadioButton.class);
		Button useSelected = lookup(robot, "#exam-assets-use-selected-booklet", Button.class);
		Button view = lookup(robot, "#exam-assets-question-view-" + booklet.getId(), Button.class);
		assertTrue(selection.isSelected());

		// COMPLETE prevents capture activation but does not
		// prevent selecting or viewing the source booklet.
		assertTrue(useSelected.isDisabled());
		assertFalse(view.isDisabled());
		robot.interact(view::fire);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> evaluateOnFx(robot,
				() -> pdfWorkspace().getDisplayedDocument() == PdfWorkspacePane.DocumentMode.VIEWER));
		assertNotNull(lookup(robot, "#exam-assets-workspace", Node.class));

		// Bypass the disabled button deliberately to verify
		// the handler itself also refuses capture activation.
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(assets, "useSelectedQuestionBookletForCapture", new Class<?>[0]);
			return null;
		}).get();
		WaitForAsyncUtils.waitForFxEvents();
		assertEquals(PdfWorkspacePane.DocumentMode.VIEWER, pdfWorkspace().getDisplayedDocument());
		assertNotNull(lookup(robot, "#exam-assets-workspace", Node.class));

		// Reactivating the Exam restores normal capture access.
		examWriter.setExamCaptureState(booklet.getExam(), ExamCaptureState.ACTIVE);
		WaitForAsyncUtils.asyncFx(() -> {
			assets.showForCorrection(booklet.getExam().getSubject(), booklet.getExam().getId(), booklet.getId());
			return null;
		}).get();
		WaitForAsyncUtils.waitForFxEvents();
		Button reactivatedUseSelected = lookup(robot, "#exam-assets-use-selected-booklet", Button.class);
		assertFalse(reactivatedUseSelected.isDisabled());
		assertFalse(view.isDisabled());
	}

	@Test
	void completeExamRemainsAccessibleAndStructuralEditingIsLocked(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		Exam originalExam = examMetadataPane().getBooklet().getExam();
		SqliteDatabase database = new SqliteDatabase(databasePath);

		// Establish a persisted COMPLETE Exam without relying on
		// corpus-completion eligibility. It is the only Exam.
		persistHistoricalCompleteState(database, originalExam);
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "refreshAndShowCorpusDashboardHome", new Class<?>[0]);
			return null;
		}).get();
		Node dashboardRoot = primaryStage.getScene().getRoot();

		// Wait for publication of the persisted COMPLETE Exam and
		// its newly authorised inspection route.
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> evaluateOnFx(robot, () -> {
			Node tableNode = dashboardRoot.lookup("#corpus-dashboard-exams");
			if (!(tableNode instanceof TableView<?> table) || table.getItems().size() != 1) {
				return false;
			}
			if (!(table.getItems().getFirst() instanceof ExamCorpusStatus status)) {
				return false;
			}
			Node action = dashboardRoot.lookup("#corpus-dashboard-manage-exam-assets");
			return status.exam().getId() == originalExam.getId() && status.exam().isComplete()
					&& table.getSelectionModel().getSelectedItem() == status && action instanceof Button button
					&& !button.isDisabled() && "View Exam / Assets".equals(button.getText());
		}));
		Button manage = lookupOnFx(robot, dashboardRoot, "#corpus-dashboard-manage-exam-assets", Button.class);

		// COMPLETE must not disable navigation to Exam / Assets.
		assertFalse(manage.isDisabled());
		assertEquals("View Exam / Assets", manage.getText());
		robot.interact(manage::fire);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> nodePresentOnFx(robot, dashboardRoot, "#exam-assets-workspace"));
		ComboBox<Exam> exams = comboBox(robot, "#exam-assets-exam");
		Button edit = lookup(robot, "#exam-assets-edit", Button.class);
		Button addQuestion = lookup(robot, "#exam-assets-add-question-booklet", Button.class);
		Button addAnswer = lookup(robot, "#exam-assets-add-answer-booklet", Button.class);
		Button addNew = lookup(robot, "#exam-assets-add-new-exam", Button.class);
		Button capture = lookup(robot, "#exam-assets-use-selected-booklet", Button.class);
		Label inspection = lookup(robot, "#exam-assets-inspection-status", Label.class);
		assertEquals(originalExam.getId(), exams.getValue().getId());
		assertTrue(exams.getValue().isComplete());
		assertTrue(inspection.isVisible());
		assertEquals("Read-only inspection — Completed Exam", inspection.getText());

		// The completed Exam's inspection session must not grant
		// editing, creation or capture authority.
		assertTrue(edit.isDisabled());
		assertTrue(addQuestion.isDisabled());
		assertTrue(addAnswer.isDisabled());
		assertTrue(addNew.isDisabled());
		assertTrue(capture.isDisabled());

		// A retained managed PDF must not permit region capture while
		// the Exam / Assets workspace is active.
		WaitForAsyncUtils.asyncFx(() -> {
			assertEquals(Boolean.FALSE, invoke(application, "isRegionSelectionAvailable",
					new Class<?>[] { PdfWorkspacePane.DocumentMode.class }, PdfWorkspacePane.DocumentMode.EXAM));
			assertEquals(Boolean.FALSE, invoke(application, "isRegionSelectionAvailable",
					new Class<?>[] { PdfWorkspacePane.DocumentMode.class }, PdfWorkspacePane.DocumentMode.ANSWER));
			return null;
		}).get();
		Button returnButton = lookup(robot, "#exam-assets-return-dashboard", Button.class);
		assertFalse(returnButton.isDisabled());
		robot.interact(returnButton::fire);

		// New Exam creation remains available from its independent Dashboard
		// action even when every previously persisted Exam is COMPLETE.
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> evaluateOnFx(robot, () -> {
			Node add = dashboardRoot.lookup("#corpus-dashboard-add-exam-existing");
			Node view = dashboardRoot.lookup("#corpus-dashboard-manage-exam-assets");
			return add instanceof Button addButton && !addButton.isDisabled() && view instanceof Button viewButton
					&& !viewButton.isDisabled() && "View Exam / Assets".equals(viewButton.getText());
		}));
		Button dashboardAdd = lookupOnFx(robot, dashboardRoot, "#corpus-dashboard-add-exam-existing", Button.class);
		robot.interact(dashboardAdd::fire);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> evaluateOnFx(robot, () -> {
			Node add = dashboardRoot.lookup("#exam-assets-add-new-exam");
			return add instanceof Button button && !button.isDisabled();
		}));

		// Explicit creation entry ends inspection without weakening the
		// existing restrictions on the completed Exam itself.
		assertFalse(inspection.isVisible());
		assertTrue(edit.isDisabled());
		assertFalse(addNew.isDisabled());
		robot.interact(addNew::fire);
		ComboBox<String> provider = comboBox(robot, "#exam-assets-provider");
		ComboBox<Integer> year = comboBox(robot, "#exam-assets-year");
		ComboBox<String> assessment = comboBox(robot, "#exam-assets-assessment");
		TextField expectedQuestions = lookup(robot, "#exam-assets-expected-question-booklets", TextField.class);
		TextField expectedAnswers = lookup(robot, "#exam-assets-expected-answer-booklets", TextField.class);
		Button saveNew = lookup(robot, "#exam-assets-new-exam-save", Button.class);
		robot.interact(() -> {
			provider.getEditor().setText("Sprint 22 Provider");
			year.setValue(year.getItems().getFirst());
			assessment.getEditor().setText("Sprint 22 Assessment");
			expectedQuestions.setText("1");
			expectedAnswers.setText("0");
		});
		assertFalse(saveNew.isDisabled());
		robot.interact(saveNew::fire);

		// Successful creation must publish the new ACTIVE Exam.
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> evaluateOnFx(robot, () -> exams.getItems().size() == 2
				&& exams.getValue() != null && exams.getValue().getId() != originalExam.getId()));
		Exam activeExam = exams.getValue();
		assertFalse(activeExam.isComplete());
		assertFalse(edit.isDisabled());
		assertFalse(addQuestion.isDisabled());
		assertFalse(addAnswer.isDisabled());

		// Switching back to the original COMPLETE Exam must
		// immediately restore the structural restrictions.
		Exam completedExam = exams.getItems().stream().filter(exam -> exam.getId() == originalExam.getId()).findFirst()
				.orElseThrow();
		robot.interact(() -> exams.getSelectionModel().select(completedExam));
		assertTrue(edit.isDisabled());
		assertTrue(addQuestion.isDisabled());
		assertTrue(addAnswer.isDisabled());

		// Ordinary management may switch back to an editable Exam.
		robot.interact(() -> exams.getSelectionModel().select(activeExam));
		assertFalse(edit.isDisabled());
		assertFalse(addQuestion.isDisabled());
		assertFalse(addAnswer.isDisabled());

		// Confirm the new Exam was actually persisted.
		SqliteExamWriter writer = new SqliteExamWriter(database);
		assertTrue(writer.findExamsForSubject(originalExam.getSubject()).stream()
				.anyMatch(exam -> exam.getId() == activeExam.getId() && !exam.isComplete()));
	}

	@Test
	void corpusAuditInheritsWorkingSubject(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		Subject workingSubject = field(application, "workingSubject", Subject.class);
		assertNotNull(workingSubject);
		WaitForAsyncUtils.asyncFx(() -> {

			// Corpus Dashboard is the application home surface, so return directly to it
			// rather than reconstructing the retired Questions-menu navigation action.
			invoke(application, "refreshAndShowCorpusDashboardHome", new Class<?>[0]);
			return null;
		}).get();
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> robot.lookup("#corpus-dashboard-exams").tryQuery().isPresent());
		Node home = lookup(robot, "#corpus-dashboard-home", Node.class);
		ComboBox<Subject> subjects = comboBox(robot, "#curriculum-subject");
		assertTrue(home.isVisible());
		assertEquals(workingSubject, subjects.getValue());

		// The authoritative selector is reparented into Home; no second Dashboard
		// Subject filter exists.
		assertNull(home.lookup("#corpus-dashboard-filter-subject"));
	}

	@Test
	void corpusDashboardRefreshesPersistedMappingReviewStatusWithoutChangingCorpusCompleteness(FxRobot robot)
			throws Exception {
		prepareExamAndClassification(robot);
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteCurriculumRepository curriculumRepository = new SqliteCurriculumRepository(database);
		Subject chemistry = curriculumRepository.findAllSubjects().stream()
				.filter(subject -> "Chemistry".equals(subject.getName())).findFirst().orElseThrow();
		SyllabusVersion sourceVersion = curriculumRepository.findVersionsForSubject(chemistry).stream()
				.filter(version -> "2019".equals(version.getName())).findFirst().orElseThrow();
		SyllabusVersion targetVersion = curriculumRepository.findVersionsForSubject(chemistry).stream()
				.filter(SyllabusVersion::isCurrent).findFirst().orElseThrow();
		CurriculumNode sourceDescriptor = curriculumRepository.findByCode(sourceVersion, "3.1.1").orElseThrow();
		WaitForAsyncUtils.asyncFx(() -> {

			// Dashboard is Home, so use its application-owned return/refresh boundary
			// instead of the retired Questions-menu navigation item.
			invoke(application, "refreshAndShowCorpusDashboardHome", new Class<?>[0]);
			return null;
		}).get();
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> evaluateOnFx(robot, () -> {
			Node root = primaryStage.getScene().getRoot();
			Node mappingNode = root.lookup("#corpus-dashboard-mapping-review");
			Node attentionNode = root.lookup("#corpus-dashboard-summary-attention");

			// The Dashboard snapshot is loaded asynchronously. Wait for
			// both controls and the expected initial mapping-review state.
			return mappingNode instanceof Label mapping && attentionNode instanceof Button
					&& mapping.getText().contains("2019 → 2025") && mapping.getText().contains("0/1 resolved")
					&& mapping.getText().contains("1 remaining");
		}));
		Label mappingReview = lookup(robot, "#corpus-dashboard-mapping-review", Label.class);
		Button needsAttention = lookup(robot, "#corpus-dashboard-summary-attention", Button.class);
		assertTrue(mappingReview.getText().contains("2019 → 2025"));
		assertTrue(mappingReview.getText().contains("0/1 resolved"));
		assertTrue(mappingReview.getText().contains("1 remaining"));
		String corpusAttentionBeforeReview = needsAttention.getText();

		// Persist one real mapping-review decision and then exercise the same automatic
		// Dashboard refresh used when a curriculum workflow returns home.
		new SqliteCurriculumMappingReviewWriter(database).confirmNoMatch(sourceDescriptor, targetVersion);
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "refreshCorpusDashboardHome", new Class<?>[] { long.class }, -1L);
			return null;
		}).get();
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> evaluateOnFx(robot, () -> {
			Node root = primaryStage.getScene().getRoot();
			Node mappingNode = root.lookup("#corpus-dashboard-mapping-review");
			Node attentionNode = root.lookup("#corpus-dashboard-summary-attention");

			// Verify the refreshed mapping state and unchanged Question
			// completeness together, using the current scene graph.
			return mappingNode instanceof Label refreshedMapping && attentionNode instanceof Button refreshedAttention
					&& refreshedMapping.getText().contains("complete (1/1 resolved)")
					&& corpusAttentionBeforeReview.equals(refreshedAttention.getText());
		}));

		// Mapping review remains independent of ordinary corpus completeness.
		assertEquals(corpusAttentionBeforeReview, needsAttention.getText());
	}

	@Test
	void corpusDashboardRemainsUsableWithoutWorkingSubject(FxRobot robot) throws Exception {
		ComboBox<Subject> subjects = comboBox(robot, "#curriculum-subject");
		robot.interact(() -> subjects.getSelectionModel().clearSelection());
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> robot.lookup("#corpus-dashboard-no-subject").tryQuery().isPresent());
		assertNull(field(application, "workingSubject", Subject.class));

		// Dashboard is already Home. Clearing Subject replaces its Subject-scoped
		// content with the normal no-Subject onboarding state.
		assertTrue(robot.lookup("#corpus-dashboard-home").tryQuery().isPresent());
		assertTrue(robot.lookup("#corpus-dashboard-no-subject").tryQuery().isPresent());
		assertTrue(robot.lookup("#curriculum-subject").tryQuery().isPresent());
		assertTrue(robot.lookup("#corpus-dashboard-exams").tryQuery().isEmpty());
	}

	@Test
	void dashboardAnswerCaptureCanReturnWithoutSaving(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		Question question = captureQuestion(robot, "DASH-ANSWER");
		AtomicBoolean returned = new AtomicBoolean();
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "startDashboardAnswerCapture", new Class<?>[] { Question.class, Runnable.class },
					question, (Runnable) () -> returned.set(true));
			return null;
		}).get();
		ApplicationBusyOverlay overlay = (ApplicationBusyOverlay) primaryStage.getScene().getRoot();
		ComboBox<Question> unanswered = unansweredQuestions(robot);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> evaluateOnFx(robot, () -> unanswered.getValue() != null
				&& unanswered.getValue().getId() == question.getId() && !overlay.isBusy()));
		Button returnToDashboard = lookup(robot, "#return-corpus-dashboard", Button.class);
		assertTrue(returnToDashboard.isVisible());
		assertTrue(returnToDashboard.isManaged());

		// The user can recognise an accidental Answer-capture route and return without
		// needing to save or switch capture modes.
		robot.interact(returnToDashboard::fire);
		assertTrue(returned.get());
		assertFalse(returnToDashboard.isVisible());
		assertFalse(returnToDashboard.isManaged());
	}

	@Test
	void dashboardAnswerCaptureHidesClassificationUntilReturn(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		Question question = captureQuestion(robot, "DASH-CLASSIFICATION");
		Node classification = robot.lookup("#classification-context").query();
		assertTrue(classification.isVisible());
		assertTrue(classification.isManaged());
		assertFalse(classification.isDisable());
		AtomicBoolean returned = new AtomicBoolean();
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "startDashboardAnswerCapture", new Class<?>[] { Question.class, Runnable.class },
					question, (Runnable) () -> returned.set(true));
			return null;
		}).get();
		ApplicationBusyOverlay overlay = (ApplicationBusyOverlay) primaryStage.getScene().getRoot();
		ComboBox<Question> unanswered = unansweredQuestions(robot);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> evaluateOnFx(robot, () -> unanswered.getValue() != null
				&& unanswered.getValue().getId() == question.getId() && !overlay.isBusy()));

		// Answer capture uses already-persisted Question classification. Classification
		// is therefore removed from layout entirely rather than merely disabled.
		assertFalse(classification.isVisible());
		assertFalse(classification.isManaged());
		Button returnToDashboard = lookup(robot, "#return-corpus-dashboard", Button.class);
		robot.interact(returnToDashboard::fire);
		assertTrue(returned.get());

		// Ending the Dashboard task restores the reusable Capture workspace state for
		// whichever specialised workflow is entered next.
		assertTrue(classification.isVisible());
		assertTrue(classification.isManaged());
		assertFalse(classification.isDisable());
	}

	@Test
	void dashboardEmptyExamStateStartsNormalNewExamWorkflow(FxRobot robot) throws Exception {
		ComboBox<Subject> subjects = comboBox(robot, "#curriculum-subject");
		robot.interact(() -> subjects.getSelectionModel().selectFirst());

		// A newly selected Subject has curriculum fixture data but no Exam records.
		// Wait
		// for the asynchronous Dashboard generation before inspecting its onboarding
		// UI.
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> robot.lookup("#corpus-dashboard-add-exam").tryQuery().isPresent());
		Label noExams = lookup(robot, "#corpus-dashboard-no-exams", Label.class);
		Button addExam = lookup(robot, "#corpus-dashboard-add-exam", Button.class);
		assertEquals("No Exams have been added.", noExams.getText());
		assertFalse(addExam.isDisable());
		robot.interact(addExam::fire);
		WaitForAsyncUtils.waitForFxEvents();
		fireControl(robot, "#exam-assets-add-new-exam");
		Label examState = lookup(robot, "#exam-assets-state", Label.class);
		Label readOnlySubject = lookup(robot, "#working-subject-value", Label.class);
		Button cancelNewExam = lookup(robot, "#exam-assets-new-exam-cancel", Button.class);
		Button returnToDashboard = lookup(robot, "#exam-assets-return-dashboard", Button.class);

		// Dashboard onboarding must enter the same New Exam transaction already owned
		// by
		// Exam / Assets rather than constructing a second Exam-entry form.
		assertEquals("NEW EXAM", examState.getText());
		assertEquals(subjects.getValue().getName(), readOnlySubject.getText());
		assertTrue(readOnlySubject.isVisible());
		assertTrue(returnToDashboard.isVisible());
		assertTrue(returnToDashboard.isDisable());
		robot.interact(cancelNewExam::fire);

		// Cancelling the unsaved structural transaction makes the Dashboard route
		// usable
		// again without creating an Exam.
		assertFalse(returnToDashboard.isDisable());
		robot.interact(returnToDashboard::fire);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> robot.lookup("#corpus-dashboard-no-exams").tryQuery().isPresent());
		assertEquals("No Exams have been added.", lookup(robot, "#corpus-dashboard-no-exams", Label.class).getText());
	}

	@Test
	void dashboardExamAssetsFitsInitialWorkspaceWidth(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet booklet = examMetadataPane().getBooklet();
		assertNotNull(booklet);
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "showExamAssetsMode", new Class<?>[] { Exam.class, ExamBooklet.class, Runnable.class },
					booklet.getExam(), booklet, (Runnable) () -> {
					});
			return null;
		}).get();
		WaitForAsyncUtils.waitForFxEvents();
		ExamAssetsPane assets = field(application, "examAssetsPane", ExamAssetsPane.class);
		BorderPane preview = field(application, "workspacePreviewPane", BorderPane.class);
		Node subjectHost = lookup(robot, "#workspace-subject-host", Node.class);
		Node navigation = lookup(robot, "#exam-assets-dashboard-navigation", Node.class);
		Button returnButton = lookup(robot, "#exam-assets-return-dashboard", Button.class);
		ScrollPane bodyScroll = lookup(robot, "#exam-assets-body-scroll", ScrollPane.class);
		Node body = lookup(robot, "#exam-assets-scroll-content", Node.class);

		// Working Subject remains outside the complete mode-specific work area.
		assertSame(subjectHost, preview.getTop());

		// Dashboard navigation and structural content are siblings, so scrolling the
		// Exam/Assets body cannot move the route back to the Dashboard.
		assertSame(assets, navigation.getParent());
		assertSame(assets, bodyScroll.getParent());
		assertSame(navigation, returnButton.getParent());
		assertSame(body, bodyScroll.getContent());
		assertTrue(returnButton.isVisible());

		// The structural workspace must still fit within the normal left side of the
		// application after introducing its internal scroll boundary.
		assertTrue(assets.getWidth() <= preview.getWidth() + 0.5, "Exam / Assets must fit inside the left workspace");
	}

	@Test
	void dashboardExamAssetsPlacesNavigationAndCaptureActionsWithExamDetails(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet booklet = examMetadataPane().getBooklet();
		assertNotNull(booklet);
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "showExamAssetsMode", new Class<?>[] { Exam.class, ExamBooklet.class, Runnable.class },
					booklet.getExam(), booklet, (Runnable) () -> {
					});
			return null;
		}).get();
		WaitForAsyncUtils.waitForFxEvents();
		Node workspace = lookup(robot, "#exam-assets-workspace", Node.class);
		Node dashboardNavigation = lookup(robot, "#exam-assets-dashboard-navigation", Node.class);
		Button returnToDashboard = lookup(robot, "#exam-assets-return-dashboard", Button.class);
		Node examSection = lookup(robot, "#exam-assets-exam-section", Node.class);
		HBox detailsActions = lookup(robot, "#exam-assets-details-actions", HBox.class);
		Button useSelected = lookup(robot, "#exam-assets-use-selected-booklet", Button.class);
		Button edit = lookup(robot, "#exam-assets-edit", Button.class);
		Button cancel = lookup(robot, "#exam-assets-cancel", Button.class);
		Button save = lookup(robot, "#exam-assets-save", Button.class);
		robot.interact(() -> {
			primaryStage.getScene().getRoot().applyCss();
			primaryStage.getScene().getRoot().layout();

			// Navigation and the EXAM section have different parents after the
			// ScrollPane boundary. Compare laid-out bounds in the same scene space.
			assertSame(workspace, dashboardNavigation.getParent());
			assertSame(dashboardNavigation, returnToDashboard.getParent());
			assertTrue(
					dashboardNavigation.localToScene(dashboardNavigation.getBoundsInLocal()).getMaxY() <= examSection
							.localToScene(examSection.getBoundsInLocal()).getMinY(),
					"Dashboard navigation must be above the EXAM section");

			// Capture activation shares the Exam Details action row, left of the
			// correction transaction controls.
			assertSame(detailsActions, useSelected.getParent());
			assertSame(detailsActions, edit.getParent());
			assertSame(detailsActions, cancel.getParent());
			assertSame(detailsActions, save.getParent());
			assertTrue(detailsActions.getChildren().indexOf(useSelected) < detailsActions.getChildren().indexOf(edit));
			assertTrue(detailsActions.getChildren().indexOf(edit) < detailsActions.getChildren().indexOf(cancel));
			assertTrue(detailsActions.getChildren().indexOf(cancel) < detailsActions.getChildren().indexOf(save));
		});
	}

	@Test
	void dashboardExamAssetsReturnWaitsForStructuralWorkToFinish(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet booklet = examMetadataPane().getBooklet();
		assertNotNull(booklet);
		AtomicInteger returned = new AtomicInteger();
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "showExamAssetsMode", new Class<?>[] { Exam.class, ExamBooklet.class, Runnable.class },
					booklet.getExam(), booklet, (Runnable) returned::incrementAndGet);
			return null;
		}).get();

		// Exam/Assets now contains an internal ScrollPane. Allow its skin/content
		// subtree
		// to participate in the scene before querying structural controls.
		WaitForAsyncUtils.waitForFxEvents();
		Button returnToDashboard = lookup(robot, "#exam-assets-return-dashboard", Button.class);
		assertTrue(returnToDashboard.isVisible());
		assertTrue(returnToDashboard.isManaged());
		assertFalse(returnToDashboard.isDisable());
		Button editExam = lookup(robot, "#exam-assets-edit", Button.class);

		// A staged structural edit must disable Dashboard return rather than silently
		// discarding the user's work.
		robot.interact(editExam::fire);
		assertTrue(returnToDashboard.isDisable());
		Button cancelEdit = lookup(robot, "#exam-assets-cancel", Button.class);
		robot.interact(cancelEdit::fire);
		assertFalse(returnToDashboard.isDisable());

		// Once the structural workspace is settled, the configured return operation
		// runs exactly once and removes itself from Exam/Assets.
		robot.interact(returnToDashboard::fire);
		assertEquals(1, returned.get());
		assertFalse(returnToDashboard.isVisible());
		assertFalse(returnToDashboard.isManaged());
	}

	@Test
	void dashboardLifecycleChangeRemainsResponsiveWhilePersistenceIsBlocked(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet originalBooklet = examMetadataPane().getBooklet();
		assertNotNull(originalBooklet);
		long examId = originalBooklet.getExam().getId();
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteExamWriter writer = new SqliteExamWriter(database);

		// Establish a historical COMPLETE declaration without using
		// the Dashboard action under test.
		persistHistoricalCompleteState(database, originalBooklet.getExam());
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "refreshAndShowCorpusDashboardHome", new Class<?>[0]);
			return null;
		}).get();
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> evaluateOnFx(robot, () -> robot.lookup("#corpus-dashboard-exam-lifecycle").tryQuery()
						.filter(Button.class::isInstance).map(Button.class::cast)
						.map(button -> "Mark Active".equals(button.getText()) && !button.isDisabled()).orElse(false)));
		Button lifecycle = lookup(robot, "#corpus-dashboard-exam-lifecycle", Button.class);
		HBox progressRow = lookup(robot, "#corpus-dashboard-exam-lifecycle-progress", HBox.class);
		TableView<?> exams = lookup(robot, "#corpus-dashboard-exams", TableView.class);
		assertTrue(evaluateOnFx(robot, () -> selectedExamHasState(exams, examId, ExamCaptureState.COMPLETE)));
		try (Connection lockConnection = database.openConnection();
				Statement lockStatement = lockConnection.createStatement()) {

			// Hold SQLite's write lock so lifecycle persistence
			// cannot finish immediately.
			lockStatement.execute("BEGIN EXCLUSIVE");
			fireControl(robot, lifecycle);
			WaitForAsyncUtils.waitFor(2, TimeUnit.SECONDS,
					() -> evaluateOnFx(robot, () -> progressRow.isVisible() && lifecycle.isDisabled()));
			AtomicBoolean fxResponsive = new AtomicBoolean(false);
			robot.interact(() -> fxResponsive.set(true));

			// JavaFX must remain responsive while persistence is blocked.
			assertTrue(fxResponsive.get());
			assertTrue(evaluateOnFx(robot, progressRow::isVisible));
			assertTrue(evaluateOnFx(robot, lifecycle::isDisabled));
			lockStatement.execute("COMMIT");
		}
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> evaluateOnFx(robot,
						() -> !progressRow.isVisible() && selectedExamHasState(exams, examId, ExamCaptureState.ACTIVE)
								&& "Mark Complete".equals(lifecycle.getText())));

		// The retained Dashboard must publish the updated lifecycle state
		// without losing the selected Exam.
		assertFalse(evaluateOnFx(robot, progressRow::isVisible));
		assertFalse(evaluateOnFx(robot, progressRow::isManaged));
		assertTrue(evaluateOnFx(robot, () -> selectedExamHasState(exams, examId, ExamCaptureState.ACTIVE)));
		ExamBooklet reloaded = writer
				.findExamBookletBySourceDocumentPath(originalBooklet.getSourceDocument().getRelativePath());
		assertNotNull(reloaded);
		assertFalse(reloaded.getExam().isComplete());

		// Capture's retained immutable booklet snapshot must also
		// reflect the successful lifecycle change.
		assertFalse(examMetadataPane().getBooklet().getExam().isComplete());
	}

	@Test
	void dashboardLifecycleFailureClearsBusyState(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet originalBooklet = examMetadataPane().getBooklet();
		assertNotNull(originalBooklet);
		long examId = originalBooklet.getExam().getId();
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteExamWriter realWriter = new SqliteExamWriter(database);

		// Establish a historical COMPLETE declaration so the Dashboard
		// exposes Mark Active without a completion confirmation dialog.
		persistHistoricalCompleteState(database, originalBooklet.getExam());
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "refreshAndShowCorpusDashboardHome", new Class<?>[0]);
			return null;
		}).get();
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> evaluateOnFx(robot, () -> robot.lookup("#corpus-dashboard-exam-lifecycle").tryQuery()
						.filter(Button.class::isInstance).map(Button.class::cast)
						.map(button -> "Mark Active".equals(button.getText()) && !button.isDisabled()).orElse(false)));
		Button lifecycle = lookup(robot, "#corpus-dashboard-exam-lifecycle", Button.class);
		HBox progressRow = lookup(robot, "#corpus-dashboard-exam-lifecycle-progress", HBox.class);
		TableView<?> exams = lookup(robot, "#corpus-dashboard-exams", TableView.class);
		assertTrue(evaluateOnFx(robot, () -> selectedExamHasState(exams, examId, ExamCaptureState.COMPLETE)));

		// An existing directory cannot be opened as a SQLite database.
		// Replace only the lifecycle persistence dependency.
		Path invalidDatabasePath = Files
				.createDirectory(databasePath.getParent().resolve("invalid-lifecycle-database"));
		ExamLifecycleService originalLifecycleService = field(application, "examLifecycleService",
				ExamLifecycleService.class);
		SqliteExamWriter failingWriter = new SqliteExamWriter(new SqliteDatabase(invalidDatabasePath));
		ExamLifecycleService failingLifecycleService = new ExamLifecycleService(failingWriter,
				field(application, "corpusDashboardAuditService", ExamCorpusAuditService.class),
				field(application, "bookletApplicabilityReviewRepository", BookletApplicabilityReviewRepository.class));
		setField(application, "examLifecycleService", failingLifecycleService);
		try {
			fireControl(robot, lifecycle);
			waitForDialogShowing(robot, "Exam State");

			// Failure must clear progress without changing the selected
			// Exam's displayed lifecycle state.
			assertFalse(evaluateOnFx(robot, progressRow::isVisible));
			assertFalse(evaluateOnFx(robot, progressRow::isManaged));
			assertFalse(evaluateOnFx(robot, lifecycle::isDisabled));
			assertTrue(evaluateOnFx(robot, () -> selectedExamHasState(exams, examId, ExamCaptureState.COMPLETE)));
			assertFalse(field(application, "corpusDashboardLifecycleChangeRunning", Boolean.class));
			DialogPane error = showingDialogPane(robot, "Exam State");
			Node okNode = error.lookupButton(ButtonType.OK);
			assertTrue(okNode instanceof Button);
			robot.interact(((Button) okNode)::fire);
			waitForDialogHidden(robot, "Exam State");

			// Failed persistence must leave authoritative state unchanged.
			ExamBooklet reloaded = realWriter
					.findExamBookletBySourceDocumentPath(originalBooklet.getSourceDocument().getRelativePath());
			assertNotNull(reloaded);
			assertTrue(reloaded.getExam().isComplete());
		} finally {
			setField(application, "examLifecycleService", originalLifecycleService);
		}
	}

	@Test
	void dashboardNewQuestionCaptureReturnClosesManagedPdf(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet booklet = examMetadataPane().getBooklet();
		assertNotNull(booklet);
		AtomicBoolean returned = new AtomicBoolean();
		Boolean started = WaitForAsyncUtils
				.asyncFx(() -> (Boolean) invoke(application, "showDashboardNewQuestionCapture",
						new Class<?>[] { ExamBooklet.class, ApplicationConfig.class, Runnable.class }, booklet,
						applicationConfig, (Runnable) () -> returned.set(true)))
				.get();
		assertTrue(started.booleanValue());
		ImageView pageView = lookup(robot, "#pdf-page-view", ImageView.class);
		Button returnToDashboard = lookup(robot, "#return-corpus-dashboard", Button.class);
		ApplicationBusyOverlay overlay = (ApplicationBusyOverlay) primaryStage.getScene().getRoot();

		// PDF rendering completes before the separate Question-corpus refresh.
		// Both operations must finish before Return becomes actionable.
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> evaluateOnFx(robot,
				() -> pageView.getImage() != null && !overlay.isBusy() && !returnToDashboard.isDisabled()));
		fireControl(robot, returnToDashboard);

		// The real Dashboard return action must execute.
		assertTrue(returned.get());

		// The managed PDF must be closed, not merely hidden.
		assertTrue(evaluateOnFx(robot, () -> pageView.getImage() == null));
	}

	@Test
	void dashboardStructuralRouteOpensRequestedExamAndBooklet(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet booklet = examMetadataPane().getBooklet();
		assertNotNull(booklet);
		ExamAssetsPane assets = field(application, "examAssetsPane", ExamAssetsPane.class);

		// Exercise the application-level structural route rather than manipulating the
		// Exam/Assets controls directly.
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "showExamAssetsMode", new Class<?>[] { Exam.class, ExamBooklet.class, Runnable.class },
					booklet.getExam(), booklet, (Runnable) () -> {
					});
			return null;
		}).get();
		@SuppressWarnings("unchecked")
		ComboBox<Exam> exams = field(assets, "examBox", ComboBox.class);
		ToggleGroup bookletSelection = field(assets, "questionBookletSelectionGroup", ToggleGroup.class);
		assertNotNull(exams.getValue());
		assertEquals(booklet.getExam().getId(), exams.getValue().getId());
		assertNotNull(bookletSelection.getSelectedToggle());
		assertTrue(bookletSelection.getSelectedToggle().getUserData() instanceof ExamBooklet);
		ExamBooklet selectedBooklet = (ExamBooklet) bookletSelection.getSelectedToggle().getUserData();
		assertEquals(booklet.getId(), selectedBooklet.getId());

		// Structural routing selects the booklet for management but must not itself
		// change authoritative capture activation.
		assertEquals(booklet.getId(), examMetadataPane().getBooklet().getId());
	}

	@Test
	void examAssetsEditsExamLevelAssetExpectationsAndKeepsLabelsReadable(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "showExamAssetsMode", new Class<?>[0]);
			return null;
		}).get();

		// The structural form now lives inside the Exam/Assets body ScrollPane, so wait
		// for that subtree to be realised before selector-based inspection.
		WaitForAsyncUtils.waitForFxEvents();
		Label providerLabel = lookup(robot, "#exam-assets-provider-label", Label.class);
		Label expectedQuestionLabel = lookup(robot, "#exam-assets-expected-question-booklets-label", Label.class);
		Label expectedAnswerLabel = lookup(robot, "#exam-assets-expected-answer-booklets-label", Label.class);

		// Exam Details labels must retain their complete text beside expandable
		// editors.
		assertEquals(Region.USE_PREF_SIZE, providerLabel.getMinWidth());
		assertEquals(Region.USE_PREF_SIZE, expectedQuestionLabel.getMinWidth());
		assertEquals(Region.USE_PREF_SIZE, expectedAnswerLabel.getMinWidth());
		TextField expectedQuestions = lookup(robot, "#exam-assets-expected-question-booklets", TextField.class);
		TextField expectedAnswers = lookup(robot, "#exam-assets-expected-answer-booklets", TextField.class);
		Button edit = lookup(robot, "#exam-assets-edit", Button.class);
		Button save = lookup(robot, "#exam-assets-save", Button.class);
		assertTrue(expectedQuestions.isDisabled());
		assertTrue(expectedAnswers.isDisabled());
		robot.interact(edit::fire);
		assertFalse(expectedQuestions.isDisabled());
		assertFalse(expectedAnswers.isDisabled());
		robot.interact(() -> {

			// These are Exam-level asset expectations, not Expected Questions within an
			// individual Question booklet.
			expectedQuestions.setText("1");
			expectedAnswers.setText("0");
		});
		assertFalse(save.isDisable());
		robot.interact(save::fire);
		ExamAssetsPane assets = field(application, "examAssetsPane", ExamAssetsPane.class);
		@SuppressWarnings("unchecked")
		ComboBox<Exam> exams = field(assets, "examBox", ComboBox.class);
		Exam persistedExam = exams.getValue();
		assertNotNull(persistedExam);
		SqliteExamWriter writer = new SqliteExamWriter(new SqliteDatabase(databasePath));
		ExamAssetExpectations expectations = writer.findExamAssetExpectations(persistedExam);
		assertEquals(Integer.valueOf(1), expectations.expectedQuestionBookletCount());
		assertEquals(Integer.valueOf(0), expectations.expectedAnswerFileCount());
	}

	@Test
	void examBuilderOpensForAuthoritativeWorkingSubject(FxRobot robot) throws Exception {
		ComboBox<Subject> subjects = comboBox(robot, "#curriculum-subject");
		Subject subject = subjects.getItems().stream().filter(item -> "Chemistry".equals(item.getName())).findFirst()
				.orElseThrow();
		robot.interact(() -> subjects.setValue(subject));
		assertEquals(subject, field(application, "workingSubject", Subject.class));
		Menu questionMenu = (Menu) invoke(application, "createQuestionMenu",
				new Class<?>[] { Stage.class, ApplicationConfig.class }, primaryStage, applicationConfig);
		MenuItem builder = questionMenu.getItems().stream()
				.filter(item -> "questions-exam-builder".equals(item.getId())).findFirst().orElseThrow();
		Platform.runLater(builder::fire);
		waitForDialogShowing(robot, "Exam Builder");
		DialogPane pane = showingDialogPane(robot, "Exam Builder");
		assertNotNull(pane);
		assertTrue(pane.getHeaderText().contains("Chemistry"));
		Button generate = (Button) pane.lookup("#exam-builder-generate");
		assertNotNull(generate);
		assertTrue(generate.isDisabled());
		Button open = (Button) pane.lookup("#exam-builder-open-draft");
		Button save = (Button) pane.lookup("#exam-builder-save-draft");
		assertNotNull(open);
		assertNotNull(save);
		assertFalse(open.isDisabled());
		assertFalse(save.isDisabled());
		Button close = (Button) pane.lookupButton(ButtonType.CLOSE);
		robot.interact(close::fire);
		waitForDialogHidden(robot, "Exam Builder");
		assertEquals(subject, field(application, "workingSubject", Subject.class));
	}

	@Test
	@SuppressWarnings("unchecked")
	void importedExamPdfUsesSubjectFirstAssessmentHierarchy(FxRobot robot) throws Exception {
		ExamMetadataPane pane = examMetadataPane();
		ComboBox<Subject> subjectField = field(pane, "subjectField", ComboBox.class);
		ComboBox<String> providerField = field(pane, "providerField", ComboBox.class);
		ComboBox<Integer> yearField = field(pane, "yearField", ComboBox.class);
		ComboBox<String> assessmentField = field(pane, "assessmentField", ComboBox.class);
		ComboBox<String> bookletField = field(pane, "bookletField", ComboBox.class);
		ComboBox<ExamBookletQuestionFormat> questionFormatField = field(pane, "questionFormatField", ComboBox.class);
		Subject chemistry = subjectField.getItems().stream().filter(subject -> "Chemistry".equals(subject.getName()))
				.findFirst().orElseThrow();
		WaitForAsyncUtils.asyncFx(() -> {

			// Exercise the actual ExamMetadataPane intake boundary rather than creating a
			// persisted fixture directly through PdfStore.
			invoke(pane, "stageExamPdf", new Class<?>[] { Path.class }, examPdf);
			subjectField.setValue(chemistry);
			providerField.getEditor().setText("QCAA");
			yearField.setValue(2024);
			assessmentField.getEditor().setText("External Assessment");
			bookletField.getEditor().setText("Paper 1 MCQ");
			questionFormatField.setValue(ExamBookletQuestionFormat.MIXED);
			return null;
		}).get();
		Boolean confirmed = (Boolean) WaitForAsyncUtils.asyncFx(() -> invoke(pane, "confirmDetails", new Class<?>[0]))
				.get();
		assertTrue(confirmed.booleanValue());
		WaitForAsyncUtils.waitForFxEvents();
		Path expectedPath = applicationConfig.dataRoot()
				.resolve("subjects/Chemistry/exams/QCAA/2024/External Assessment").resolve(examPdf.getFileName());
		assertTrue(Files.isRegularFile(expectedPath));
		ExamBooklet booklet = pane.getBooklet();
		assertNotNull(booklet);
		ManagedDataLayout layout = new ManagedDataLayout(applicationConfig.dataRoot());
		assertEquals(layout.relativePath(expectedPath), booklet.getSourceDocument().getRelativePath());

		// Fresh Exam import records the SHA-256 identity of the final Subject-first
		// managed PDF.
		String expectedHash = new SourceDocumentHashService().sha256(expectedPath);
		assertEquals(expectedHash, booklet.getSourceDocument().getContentSha256());
	}

	@Test
	void knownManagedExamPdfReusesStoredMetadataAndBooklet(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet original = examMetadataPane().getBooklet();
		assertNotNull(original);
		long originalExamId = original.getExam().getId();
		long originalBookletId = original.getId();
		long originalSourceDocumentId = original.getSourceDocument().getId();
		SqliteExamWriter writer = new SqliteExamWriter(new SqliteDatabase(databasePath));
		assertEquals(1, writer.findAllExamBooklets().size());

		// The current normal workflow reopens a persisted booklet through Exam/Assets
		// rather than by selecting its managed PDF through the retired import dialog.
		fireControl(robot, "#change-exam-assets");
		WaitForAsyncUtils.waitForFxEvents();
		RadioButton selectedBooklet = lookup(robot, "#exam-assets-question-select-" + originalBookletId,
				RadioButton.class);
		assertTrue(selectedBooklet.isSelected());
		Button useSelected = lookup(robot, "#exam-assets-use-selected-booklet", Button.class);
		assertFalse(useSelected.isDisabled());
		fireControl(robot, useSelected);
		WaitForAsyncUtils.waitForFxEvents();
		ExamBooklet reopened = examMetadataPane().getBooklet();
		assertNotNull(reopened);

		// Activating an existing Exam/Assets row must retain every authoritative
		// persistent identity rather than importing another Exam, booklet or source.
		assertEquals(originalExamId, reopened.getExam().getId());
		assertEquals(originalBookletId, reopened.getId());
		assertEquals(originalSourceDocumentId, reopened.getSourceDocument().getId());
		assertEquals(original.getExam().getProvider().getName(), reopened.getExam().getProvider().getName());
		assertEquals(original.getExam().getYear(), reopened.getExam().getYear());
		assertEquals(original.getExam().getName(), reopened.getExam().getName());
		assertEquals(original.getName(), reopened.getName());

		// A fresh repository read proves capture activation did not manufacture a
		// duplicate persisted hierarchy.
		assertEquals(1, writer.findAllExamBooklets().size());
		assertEquals(PdfWorkspacePane.DocumentMode.EXAM, pdfWorkspace().getDisplayedDocument());
	}

	@Test
	void legacyUnspecifiedBookletRequiresFormatWhenOpened(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet originalBooklet = examMetadataPane().getBooklet();
		assertNotNull(originalBooklet);

		// Existing Questions must retain their own persisted response type when the
		// migrated booklet later acquires explicit format metadata.
		Question existingQuestion = captureQuestion(robot, "OLD1");
		assertEquals(QuestionResponseType.WRITTEN_RESPONSE, existingQuestion.getResponseType());
		SqliteDatabase database = new SqliteDatabase(databasePath);

		// Simulate a booklet migrated from a schema that had no Question-format field.
		try (Connection connection = database.openConnection();
				PreparedStatement statement = connection.prepareStatement("""
						UPDATE exam_booklets
						SET question_format = 'UNSPECIFIED'
						WHERE id = ?
						""")) {
			statement.setLong(1, originalBooklet.getId());
			assertEquals(1, SqliteDirectChanges.executeUpdate(statement));
		}
		SqliteExamWriter writer = new SqliteExamWriter(database);
		ExamBooklet legacyBooklet = writer
				.findExamBookletBySourceDocumentPath(originalBooklet.getSourceDocument().getRelativePath());
		assertNotNull(legacyBooklet);
		assertEquals(ExamBookletQuestionFormat.UNSPECIFIED, legacyBooklet.getQuestionFormat());

		// Exam/Assets is now the authoritative place for resolving migrated structural
		// metadata such as an unspecified Question-booklet format.
		fireControl(robot, "#change-exam-assets");
		WaitForAsyncUtils.waitForFxEvents();
		long bookletId = originalBooklet.getId();
		RadioButton multipleChoice = lookup(robot, "#exam-assets-question-format-mcq-" + bookletId, RadioButton.class);
		RadioButton writtenResponse = lookup(robot, "#exam-assets-question-format-written-" + bookletId,
				RadioButton.class);
		RadioButton both = lookup(robot, "#exam-assets-question-format-both-" + bookletId, RadioButton.class);
		Button edit = lookup(robot, "#exam-assets-question-edit-" + bookletId, Button.class);
		Button save = lookup(robot, "#exam-assets-question-save-" + bookletId, Button.class);

		// UNSPECIFIED is migration-only state. Exam/Assets represents it as no selected
		// normal format rather than exposing UNSPECIFIED as a user choice.
		assertFalse(multipleChoice.isSelected());
		assertFalse(writtenResponse.isSelected());
		assertFalse(both.isSelected());
		assertTrue(multipleChoice.isDisabled());
		assertTrue(writtenResponse.isDisabled());
		assertTrue(both.isDisabled());
		fireControl(robot, edit);
		assertFalse(both.isDisabled());

		// A migrated booklet cannot be saved from Edit mode until a real supported
		// Question format has been deliberately selected.
		assertTrue(save.isDisabled());
		fireControl(robot, both);
		assertFalse(save.isDisabled());
		fireControl(robot, save);
		WaitForAsyncUtils.waitForFxEvents();
		ExamBooklet persisted = writer
				.findExamBookletBySourceDocumentPath(originalBooklet.getSourceDocument().getRelativePath());
		assertNotNull(persisted);

		// Both in the UI maps to MIXED in authoritative persistence.
		assertEquals(ExamBookletQuestionFormat.MIXED, persisted.getQuestionFormat());
		Question reloadedExisting = new SqliteQuestionRepository(database).findById(existingQuestion.getId())
				.orElseThrow();

		// Correcting booklet structure must never rewrite an existing Question's
		// independently persisted response type.
		assertEquals(QuestionResponseType.WRITTEN_RESPONSE, reloadedExisting.getResponseType());
	}

	@Test
	void mappingReviewDoesNotOpenForSingleSyllabusWorkingSubject(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		selectSubject(robot, "Biology");
		ComboBox<Subject> subjects = comboBox(robot, "#curriculum-subject");
		ComboBox<SyllabusVersion> syllabuses = comboBox(robot, "#curriculum-syllabus");
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> {
			AtomicBoolean loaded = new AtomicBoolean();
			robot.interact(() -> loaded.set(subjects.getValue() != null
					&& "Biology".equals(subjects.getValue().getName()) && syllabuses.getItems().size() == 1));
			return loaded.get();
		});
		assertEquals("Biology", subjects.getValue().getName());
		assertEquals(1, syllabuses.getItems().size());
		assertEquals("Biology", field(application, "workingSubject", Subject.class).getName());
		Menu curriculumMenu = (Menu) invoke(application, "createCurriculumMenu",
				new Class<?>[] { Stage.class, ApplicationConfig.class }, primaryStage, applicationConfig);
		MenuItem reviewMappings = curriculumMenu.getItems().stream()
				.filter(item -> "_Review Mappings...".equals(item.getText())).findFirst()
				.orElseThrow(() -> new AssertionError("Curriculum -> Review Mappings menu item not found"));

		// The real application action is modal, so schedule it while keeping the test
		// thread available to inspect the prerequisite message.
		Platform.runLater(reviewMappings::fire);
		waitForDialogShowing(robot, "Curriculum Mapping");
		DialogPane unavailable = showingDialogPane(robot, "Curriculum Mapping");
		assertEquals("Mapping review is not available.", unavailable.getHeaderText());
		assertTrue(unavailable.getContentText().contains("At least two syllabus versions"));
		assertTrue(unavailable.getContentText().contains("Biology"));

		// Reaching this alert proves the application stopped before constructing the
		// actual mapping-review dialog.
		assertNull(unavailable.lookup("#curriculum-mapping-coverage"));
		Node okNode = unavailable.lookupButton(ButtonType.OK);
		assertTrue(okNode instanceof Button);
		robot.interact(((Button) okNode)::fire);
		waitForDialogHidden(robot, "Curriculum Mapping");
	}

	@Test
	void markingActiveExamCompletePersistsStateAndBlocksStructuralChange(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet activeBooklet = examMetadataPane().getBooklet();
		assertNotNull(activeBooklet);
		assertFalse(activeBooklet.getExam().isComplete());

		// Establish valid capture, asset expectations and an explicit
		// applicability review before requesting the real completion transition.
		prepareCompletionEligibleBooklet(activeBooklet);
		Platform.runLater(() -> {
			try {

				// Exercise the application handler now owned by Dashboard lifecycle rather
				// than the retired Exam-menu action.
				invoke(application, "changeCorpusDashboardExamState",
						new Class<?>[] { Exam.class, ExamCaptureState.class }, activeBooklet.getExam(),
						ExamCaptureState.COMPLETE);
			} catch (Exception exception) {
				throw new RuntimeException(exception);
			}
		});
		waitForDialogShowing(robot, "Mark Exam Complete");
		fireDialogButton(robot, "Mark Complete");
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> examMetadataPane().getBooklet() != null
				&& examMetadataPane().getBooklet().getExam().isComplete());
		ExamBooklet completedBooklet = examMetadataPane().getBooklet();
		assertNotNull(completedBooklet);
		assertTrue(completedBooklet.getExam().isComplete());
		SqliteExamWriter writer = new SqliteExamWriter(new SqliteDatabase(databasePath));
		ExamBooklet reloaded = writer
				.findExamBookletBySourceDocumentPath(activeBooklet.getSourceDocument().getRelativePath());
		assertNotNull(reloaded);

		// A fresh persistence read proves Dashboard lifecycle handling committed
		// COMPLETE rather than changing only application state.
		assertTrue(reloaded.getExam().isComplete());

		// Booklet planning is structural and is therefore locked by COMPLETE.
		assertThrows(IllegalStateException.class,
				() -> writer.updateExamBookletPlanning(reloaded, reloaded.getQuestionFormat(), 20));
	}

	@Test
	void newExamBookletPersistsSelectedQuestionFormat(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot, "Chemistry", "QCAA", 2024, "External Assessment", "Paper 1",
				ExamBookletQuestionFormat.MULTIPLE_CHOICE);
		ExamBooklet booklet = examMetadataPane().getBooklet();
		assertNotNull(booklet);

		// The active object must immediately expose the explicit format selected while
		// importing the booklet.
		assertEquals(ExamBookletQuestionFormat.MULTIPLE_CHOICE, booklet.getQuestionFormat());
		SqliteExamWriter writer = new SqliteExamWriter(new SqliteDatabase(databasePath));
		ExamBooklet restored = writer
				.findExamBookletBySourceDocumentPath(booklet.getSourceDocument().getRelativePath());

		// Re-reading from SQLite proves the UI selection was persisted rather than
		// existing only in the JavaFX form or active domain object.
		assertNotNull(restored);
		assertEquals(ExamBookletQuestionFormat.MULTIPLE_CHOICE, restored.getQuestionFormat());
	}

	@Test
	void newExamPersistsAssetExpectationsOnFirstSave(FxRobot robot) throws Exception {
		ComboBox<Subject> subjects = comboBox(robot, "#curriculum-subject");
		robot.interact(() -> subjects.getSelectionModel().selectFirst());
		Subject subject = subjects.getValue();
		assertNotNull(subject);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> robot.lookup("#corpus-dashboard-add-exam").tryQuery().isPresent());
		Button addExam = lookup(robot, "#corpus-dashboard-add-exam", Button.class);
		robot.interact(addExam::fire);
		WaitForAsyncUtils.waitForFxEvents();
		fireControl(robot, "#exam-assets-add-new-exam");
		ComboBox<String> provider = comboBox(robot, "#exam-assets-provider");
		ComboBox<Integer> year = comboBox(robot, "#exam-assets-year");
		ComboBox<String> assessment = comboBox(robot, "#exam-assets-assessment");
		TextField expectedQuestions = lookup(robot, "#exam-assets-expected-question-booklets", TextField.class);
		TextField expectedAnswers = lookup(robot, "#exam-assets-expected-answer-booklets", TextField.class);
		Button save = lookup(robot, "#exam-assets-new-exam-save", Button.class);

		// Initial planning belongs to New Exam itself. None of these values should
		// require the teacher to save identity first and then enter Edit mode.
		assertFalse(expectedQuestions.isDisabled());
		assertFalse(expectedAnswers.isDisabled());
		robot.interact(() -> {
			provider.getEditor().setText("New Exam Provider");
			year.setValue(year.getItems().getFirst());
			assessment.getEditor().setText("New Exam Assessment");
			expectedQuestions.setText("2");
			expectedAnswers.setText("1");
		});
		assertFalse(save.isDisabled());
		robot.interact(save::fire);
		ExamAssetsPane assets = field(application, "examAssetsPane", ExamAssetsPane.class);
		@SuppressWarnings("unchecked")
		ComboBox<Exam> exams = field(assets, "examBox", ComboBox.class);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> exams.getValue() != null);
		Exam created = exams.getValue();
		SqliteExamWriter writer = new SqliteExamWriter(new SqliteDatabase(databasePath));
		ExamAssetExpectations expectations = writer.findExamAssetExpectations(created);

		// One Save must persist both Exam identity and its initial asset plan.
		assertEquals(subject.getId(), created.getSubject().getId());
		assertEquals(Integer.valueOf(2), expectations.expectedQuestionBookletCount());
		assertEquals(Integer.valueOf(1), expectations.expectedAnswerFileCount());

		// Reloaded fields prove the visible Exam/Assets state also came back from
		// persistence rather than retaining staged New Exam text.
		assertEquals("2", expectedQuestions.getText());
		assertEquals("1", expectedAnswers.getText());
		assertTrue(expectedQuestions.isDisabled());
		assertTrue(expectedAnswers.isDisabled());
	}

	@Test
	void reactivatingCompletedExamRestoresStructuralEditing(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet originalBooklet = examMetadataPane().getBooklet();
		assertNotNull(originalBooklet);

		// Establish the normal completion eligibility requirements.
		prepareCompletionEligibleBooklet(originalBooklet);
		Platform.runLater(() -> {
			try {
				invoke(application, "changeCorpusDashboardExamState",
						new Class<?>[] { Exam.class, ExamCaptureState.class }, originalBooklet.getExam(),
						ExamCaptureState.COMPLETE);
			} catch (Exception exception) {
				throw new RuntimeException(exception);
			}
		});
		waitForDialogShowing(robot, "Mark Exam Complete");
		fireDialogButton(robot, "Mark Complete");
		CorpusDashboardPane dashboard = field(application, "corpusDashboardPane", CorpusDashboardPane.class);
		assertNotNull(dashboard);
		HBox lifecycleProgress = field(dashboard, "examLifecycleProgressRow", HBox.class);

		// The capture snapshot becomes COMPLETE before the background
		// Dashboard refresh finishes. Wait for both the positive state
		// transition and completion of the first lifecycle operation.
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> evaluateOnFx(robot, () -> examMetadataPane().getBooklet() != null
						&& examMetadataPane().getBooklet().getExam().isComplete() && !lifecycleProgress.isVisible()));
		Exam completedExam = examMetadataPane().getBooklet().getExam();
		WaitForAsyncUtils.asyncFx(() -> {

			// Reactivation must now be accepted because the preceding
			// lifecycle operation has finished completely.
			invoke(application, "changeCorpusDashboardExamState", new Class<?>[] { Exam.class, ExamCaptureState.class },
					completedExam, ExamCaptureState.ACTIVE);
			return null;
		}).get();

		// Verify the second positive transition and its completed refresh.
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> evaluateOnFx(robot, () -> examMetadataPane().getBooklet() != null
						&& !examMetadataPane().getBooklet().getExam().isComplete() && !lifecycleProgress.isVisible()));
		ExamBooklet activeBooklet = examMetadataPane().getBooklet();
		assertNotNull(activeBooklet);
		assertFalse(activeBooklet.getExam().isComplete());
		SqliteExamWriter writer = new SqliteExamWriter(new SqliteDatabase(databasePath));
		ExamBooklet reloaded = writer
				.findExamBookletBySourceDocumentPath(originalBooklet.getSourceDocument().getRelativePath());
		assertNotNull(reloaded);

		// Reactivation must be persisted, not merely reflected in the UI.
		assertFalse(reloaded.getExam().isComplete());

		// Structural editing must be available again after reactivation.
		ExamBooklet replanned = writer.updateExamBookletPlanning(reloaded, reloaded.getQuestionFormat(), 20);
		assertEquals(Integer.valueOf(20), replanned.getExpectedQuestionCount());
	}

	@Test
	void refreshingSubjectsReloadsVersionsWithoutReplacingHistoricalSelection(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet originalBooklet = examMetadataPane().getBooklet();
		SyllabusVersion historical = selectSyllabus(robot, "2019");
		selectFirst(robot, "#curriculum-unit");
		selectFirst(robot, "#curriculum-topic");
		selectFirstFinalClassification(robot);
		CurriculumSelectionModel model = field(application, "curriculumSelectionModel", CurriculumSelectionModel.class);
		CurriculumNode classification = model.getClassification();
		SqliteCurriculumWriter writer = new SqliteCurriculumWriter(new SqliteDatabase(databasePath));
		SyllabusVersion imported = writer.insertSyllabusVersion(historical.getSubject(), "2015", false);
		writer.insertSubject("Astronomy");
		CurriculumSelectorPane pane = field(application, "curriculumSelectorPane", CurriculumSelectorPane.class);
		ComboBox<SyllabusVersion> syllabuses = comboBox(robot, "#curriculum-syllabus");
		ComboBox<CurriculumNode> units = comboBox(robot, "#curriculum-unit");
		robot.interact(pane::refreshSubjects);
		assertEquals(3, syllabuses.getItems().size());
		assertTrue(syllabuses.getItems().contains(imported));
		assertEquals(historical, syllabuses.getValue());
		assertEquals(historical, model.getSyllabusVersion());
		assertEquals(historical.getSubject(), model.getSubject());
		assertEquals(classification, model.getClassification());
		assertClassificationControlShows(robot, classification);
		assertEquals("3", units.getItems().getFirst().getCode());
		assertEquals(originalBooklet, examMetadataPane().getBooklet());
		assertEquals(4, comboBox(robot, "#curriculum-subject").getItems().size());
	}

	@Test
	void replacesActiveQuestionPdfAfterExplicitImpactConfirmation(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet originalBooklet = examMetadataPane().getBooklet();
		assertNotNull(originalBooklet);
		Question originalQuestion = captureQuestion(robot, "REPLACE1");
		assertFalse(originalQuestion.getRegions().isEmpty());
		long questionId = originalQuestion.getId();
		long bookletId = originalBooklet.getId();
		long sourceDocumentId = originalBooklet.getSourceDocument().getId();
		Path replacementPdf = createReplacementQuestionPdf(
				databasePath.getParent().resolve("replacement-question-booklet.pdf"));
		String replacementHash = new SourceDocumentHashService().sha256(replacementPdf);
		assertFalse(replacementHash.equals(originalBooklet.getSourceDocument().getContentSha256()));

		// Invoke the production replacement workflow with an explicit path so this
		// behavioural test does not automate the platform-native FileChooser.
		Platform.runLater(() -> {
			try {
				invoke(application, "replaceActiveQuestionPdf",
						new Class<?>[] { Stage.class, ApplicationConfig.class, Path.class }, primaryStage,
						applicationConfig, replacementPdf);
			} catch (Exception exception) {
				throw new RuntimeException(exception);
			}
		});
		waitForDialogShowing(robot, "Replace Question PDF");
		DialogPane confirmation = showingDialogPane(robot, "Replace Question PDF");
		assertNotNull(confirmation);
		assertEquals("Existing PDF-derived capture will be invalidated.", confirmation.getHeaderText());
		ButtonType replaceButton = confirmation.getButtonTypes().stream()
				.filter(buttonType -> "Replace PDF".equals(buttonType.getText())).findFirst().orElseThrow();
		Node replaceNode = confirmation.lookupButton(replaceButton);
		assertTrue(replaceNode instanceof Button);

		// Fire the DialogPane-owned semantic action rather than locating rendered text.
		robot.interact(((Button) replaceNode)::fire);
		waitForDialogShowing(robot, "Question PDF Replaced");
		DialogPane success = showingDialogPane(robot, "Question PDF Replaced");
		assertNotNull(success);
		Node okNode = success.lookupButton(ButtonType.OK);
		assertTrue(okNode instanceof Button);
		robot.interact(((Button) okNode)::fire);
		waitForDialogHidden(robot, "Question PDF Replaced");
		WaitForAsyncUtils.waitForFxEvents();
		Question reloaded = new SqliteQuestionRepository(new SqliteDatabase(databasePath)).findById(questionId)
				.orElseThrow();

		// The old PDF coordinates are invalidated without deleting Question identity or
		// ordinary metadata.
		assertEquals(questionId, reloaded.getId());
		assertEquals("REPLACE1", reloaded.getQuestionCode());
		assertEquals(originalQuestion.getMarks(), reloaded.getMarks());
		assertEquals(originalQuestion.getClassification().getId(), reloaded.getClassification().getId());
		assertEquals(originalQuestion.getResponseType(), reloaded.getResponseType());
		assertTrue(reloaded.getRegions().isEmpty());
		ExamBooklet activeBooklet = examMetadataPane().getBooklet();
		assertNotNull(activeBooklet);

		// Replacement does not manufacture a new Booklet or SourceDocument identity.
		assertEquals(bookletId, activeBooklet.getId());
		assertEquals(sourceDocumentId, activeBooklet.getSourceDocument().getId());
		assertEquals(replacementHash, activeBooklet.getSourceDocument().getContentSha256());
		Path managedPdf = new PdfStore(pdfDataRoot).resolve(activeBooklet.getSourceDocument().getRelativePath());

		// The managed asset now contains the selected replacement bytes and the
		// workspace has successfully reopened that valid PDF.
		assertEquals(replacementHash, new SourceDocumentHashService().sha256(managedPdf));
		assertEquals(PdfWorkspacePane.DocumentMode.EXAM, pdfWorkspace().getDisplayedDocument());
	}

	@Test
	void resettingClassificationWithoutSyllabusKeepsUnitsDisabled(FxRobot robot) throws Exception {

		// Classification controls live in the Capture workspace now that Dashboard is
		// the application home surface.
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "showCaptureWorkspaceMode", new Class<?>[0]);
			return null;
		}).get();

		// Allow the dynamically mounted Capture subtree to participate in the scene
		// before TestFX performs selector-based lookup.
		WaitForAsyncUtils.waitForFxEvents();
		CurriculumSelectorPane pane = field(application, "curriculumSelectorPane", CurriculumSelectorPane.class);

		// This test exercises CurriculumSelectorPane dependency state rather than the
		// application's idle-capture state, so activate the same Question state entered
		// by Dashboard or Exam/Assets capture.
		robot.interact(questionCapturePane()::startNewQuestionCapture);
		ComboBox<CurriculumNode> units = comboBox(robot, "#curriculum-unit");
		ComboBox<SyllabusVersion> syllabuses = comboBox(robot, "#curriculum-syllabus");
		robot.interact(pane::clearClassificationBelowSubject);
		assertTrue(units.isDisabled());
		selectSubject(robot, "Biology");
		robot.interact(pane::clearClassificationBelowSubject);
		assertTrue(units.isDisabled());
		assertNull(syllabuses.getValue());
		assertFalse(syllabuses.isDisabled());
	}

	@Test
	@SuppressWarnings("unchecked")
	void searchClassificationSaveRefreshesDashboardOnlyAfterPersistedChange(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet booklet = examMetadataPane().getBooklet();
		assertNotNull(booklet);
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteCurriculumRepository curriculumRepository = new SqliteCurriculumRepository(database);
		SqliteCurriculumWriter curriculumWriter = new SqliteCurriculumWriter(database);
		SyllabusVersion currentVersion = curriculumRepository.findVersionsForSubject(booklet.getExam().getSubject())
				.stream().filter(SyllabusVersion::isCurrent).findFirst().orElseThrow();
		Topic topic = (Topic) curriculumRepository.findByCode(currentVersion, "1.1").orElseThrow();
		Subtopic subtopic = curriculumWriter.insertSubtopic(topic, "1.1.2", "Search refinement subtopic", 2);
		Descriptor descriptor = curriculumWriter.insertDescriptor(subtopic, "1.1.2.1", "Search refinement descriptor",
				1);
		SqliteQuestionRepository questionRepository = new SqliteQuestionRepository(database);
		Question question = questionRepository.save(booklet, "SEARCH-Q", "", 1, List.of(), subtopic, false, null, null,
				QuestionResponseType.WRITTEN_RESPONSE);
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "refreshAndShowCorpusDashboardHome", new Class<?>[0]);
			return null;
		}).get();
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> robot.lookup("#corpus-dashboard-booklets").tryQuery().isPresent());
		TableView<BookletCorpusStatus> bookletTable = lookup(robot, "#corpus-dashboard-booklets", TableView.class);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> evaluateOnFx(robot,
				() -> bookletTable.getItems().stream().anyMatch(status -> status.booklet().getId() == booklet.getId()
						&& status.questionsWithoutDescriptorCount() == 1)));

		// Enter Search through the real application action. showAndWait() is modal, so
		// leave the test thread available to operate the Search dialog.
		Menu questionMenu = (Menu) invoke(application, "createQuestionMenu",
				new Class<?>[] { Stage.class, ApplicationConfig.class }, primaryStage, applicationConfig);
		MenuItem searchItem = questionMenu.getItems().stream().filter(item -> "_Search...".equals(item.getText()))
				.findFirst().orElseThrow();
		Platform.runLater(searchItem::fire);
		waitForDialogShowing(robot, "Search Questions");

		// Reproduce the reported workflow explicitly: Questions -> Search -> All
		// Questions. The second Search scope is the all-bank scope.
		ComboBox<Object> searchScope = lookupInShowingDialog(robot, "Search Questions", "#question-search-scope",
				ComboBox.class);
		robot.interact(() -> searchScope.getSelectionModel().selectLast());
		ListView<?> results = lookupInShowingDialog(robot, "Search Questions", "#question-search-results",
				ListView.class);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> evaluateOnFx(robot, () -> results.getItems().size() == 1));
		robot.interact(() -> results.getSelectionModel().selectFirst());
		ComboBox<CurriculumNode> selectedDescriptor = lookupInShowingDialog(robot, "Search Questions",
				"#question-search-selected-descriptor", ComboBox.class);

		// Search reloads curriculum nodes from its own repository. Compare persistent
		// identity rather than depending on the fixture's object instance.
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> evaluateOnFx(robot, () -> selectedDescriptor.getItems()
				.stream().anyMatch(candidate -> candidate.getId() == descriptor.getId())));
		CurriculumNode[] searchDescriptor = new CurriculumNode[1];
		robot.interact(() -> searchDescriptor[0] = selectedDescriptor.getItems().stream()
				.filter(candidate -> candidate.getId() == descriptor.getId()).findFirst().orElseThrow());
		robot.interact(() -> selectedDescriptor.setValue(searchDescriptor[0]));
		Button saveClassification = lookupInShowingDialog(robot, "Search Questions",
				"#question-search-save-classification", Button.class);
		assertFalse(saveClassification.isDisable());
		fireControl(robot, saveClassification);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> questionRepository.findAll().stream().anyMatch(candidate -> candidate.getId() == question.getId()
						&& candidate.getClassification().getId() == descriptor.getId()));

		// Persistence alone must not force a hidden Dashboard reload for every inline
		// Save. The existing snapshot remains until Search closes.
		assertTrue(evaluateOnFx(robot,
				() -> bookletTable.getItems().stream().anyMatch(status -> status.booklet().getId() == booklet.getId()
						&& status.questionsWithoutDescriptorCount() == 1)));
		closeDialog(robot, "Search Questions");

		// Closing a changed Search session requests one authoritative Dashboard
		// refresh,
		// so descriptor coverage updates without restarting the application.
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> evaluateOnFx(robot,
				() -> bookletTable.getItems().stream().anyMatch(status -> status.booklet().getId() == booklet.getId()
						&& status.questionsWithoutDescriptorCount() == 0)));
		Long refreshGenerationBeforeUnchangedSearch = field(application, "corpusDashboardRefreshGeneration",
				Long.class);

		// A second Search session that persists nothing must not create another
		// Dashboard refresh merely because its dialog closes.
		Platform.runLater(searchItem::fire);
		waitForDialogShowing(robot, "Search Questions");
		closeDialog(robot, "Search Questions");
		WaitForAsyncUtils.waitForFxEvents();
		assertEquals(refreshGenerationBeforeUnchangedSearch.longValue(),
				field(application, "corpusDashboardRefreshGeneration", Long.class).longValue());
	}

	@Test
	void searchQuestionsRequiresWorkingSubject(FxRobot robot) throws Exception {
		ComboBox<Subject> subjects = comboBox(robot, "#curriculum-subject");

		// Reproduce the production failure state explicitly: Search remains a valid
		// menu action even though no authoritative Working Subject is selected.
		robot.interact(() -> subjects.getSelectionModel().clearSelection());
		WaitForAsyncUtils.waitForFxEvents();
		assertNull(field(application, "workingSubject", Subject.class));

		// Build and fire the real Questions menu action rather than calling the Search
		// dialog constructor directly, because the defect occurred in application
		// wiring.
		Menu questionMenu = (Menu) invoke(application, "createQuestionMenu",
				new Class<?>[] { Stage.class, ApplicationConfig.class }, primaryStage, applicationConfig);
		MenuItem searchItem = questionMenu.getItems().stream().filter(item -> "_Search...".equals(item.getText()))
				.findFirst().orElseThrow(() -> new AssertionError("Questions -> Search menu item not found"));

		// Search normally enters a modal showAndWait() loop, so schedule the action and
		// leave the test thread available to inspect the prerequisite warning.
		Platform.runLater(searchItem::fire);
		waitForDialogShowing(robot, "Search Questions");
		DialogPane warning = showingDialogPane(robot, "Search Questions");
		assertEquals("No Working Subject is selected.", warning.getHeaderText());

		// Resolve the warning through its actual DialogPane button so the test remains
		// deterministic under both desktop JavaFX and the headless CI harness.
		Node okNode = warning.lookupButton(ButtonType.OK);
		assertTrue(okNode instanceof Button);
		robot.interact(((Button) okNode)::fire);
		WaitForAsyncUtils.waitForFxEvents();

		// A missing Working Subject must stop before the actual Search surface is
		// built.
		assertTrue(robot.lookup("#question-search-results").tryQuery().isEmpty());
	}

	@Override
	@Start
	void start(Stage stage) throws Exception {
		super.start(stage);
	}

	@Test
	void subjectChangeInvalidatesDashboardExamAssetsReturn(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ExamBooklet booklet = examMetadataPane().getBooklet();
		assertNotNull(booklet);
		AtomicInteger returned = new AtomicInteger();
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "showExamAssetsMode", new Class<?>[] { Exam.class, ExamBooklet.class, Runnable.class },
					booklet.getExam(), booklet, (Runnable) returned::incrementAndGet);
			return null;
		}).get();
		Button returnToDashboard = lookup(robot, "#exam-assets-return-dashboard", Button.class);
		assertTrue(returnToDashboard.isVisible());
		ComboBox<Subject> subjects = comboBox(robot, "#curriculum-subject");
		Subject otherSubject = subjects.getItems().stream().filter(subject -> !subject.equals(subjects.getValue()))
				.findFirst().orElseThrow();

		// Changing the authoritative Working Subject invalidates the Dashboard session
		// from which Exam/Assets was originally launched.
		robot.interact(() -> subjects.setValue(otherSubject));
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> !returnToDashboard.isVisible());
		assertFalse(returnToDashboard.isVisible());
		assertFalse(returnToDashboard.isManaged());
		assertEquals(0, returned.get());
		Node busyOverlay = lookup(robot, "#workspace-busy-overlay", Node.class);

		// No stale transition from the previous Subject may leave the workspace covered
		// by an indefinite spinner.
		assertFalse(busyOverlay.isVisible());
	}

	@Test
	void typedFutureYearPersistsAndHistoricalExamRemainsEditable(FxRobot robot) throws Exception {
		ComboBox<Subject> subjects = comboBox(robot, "#curriculum-subject");
		robot.interact(() -> subjects.getSelectionModel().selectFirst());
		Subject subject = subjects.getValue();
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> robot.lookup("#corpus-dashboard-add-exam").tryQuery().isPresent());
		fireControl(robot, "#corpus-dashboard-add-exam");

		// Explicitly start ordinary creation when Dashboard entry offers the mode
		// chooser.
		fireControl(robot, "#exam-assets-add-new-exam");
		ComboBox<String> provider = comboBox(robot, "#exam-assets-provider");
		ComboBox<Integer> year = comboBox(robot, "#exam-assets-year");
		ComboBox<String> assessment = comboBox(robot, "#exam-assets-assessment");
		Button save = lookup(robot, "#exam-assets-new-exam-save", Button.class);
		Label validation = lookup(robot, "#exam-assets-year-validation", Label.class);
		assertEquals(2020, year.getItems().getFirst());
		assertTrue(year.isEditable());
		robot.interact(() -> {
			provider.getEditor().setText("Future provider");
			assessment.getEditor().setText("Future assessment");
			for (String invalid : List.of("", "203", "20300", "tomorrow")) {
				year.getEditor().setText(invalid);
				assertTrue(save.isDisabled());
				assertTrue(validation.isVisible());
			}
			year.getEditor().setText("2030");
			assertFalse(save.isDisabled());
			save.fire();
		});
		SqliteExamWriter writer = new SqliteExamWriter(new SqliteDatabase(databasePath));
		assertEquals(2030, writer.findExamsForSubject(subject).getFirst().getYear());
		ExamAssetsPane assets = field(application, "examAssetsPane", ExamAssetsPane.class);
		Exam historical = writer.createExam(subject, "Historical provider", 1998, "Historical assessment", null, null);
		WaitForAsyncUtils.asyncFx(() -> {
			assets.showForCorrection(subject, historical.getId(), null);
			return null;
		}).get();
		fireControl(robot, "#exam-assets-edit");
		assertEquals("1998", year.getEditor().getText());
		robot.interact(() -> assessment.getEditor().setText("Corrected historical assessment"));
		fireControl(robot, "#exam-assets-save");
		Exam restored = writer.findExamsForSubject(subject).stream().filter(exam -> exam.getId() == historical.getId())
				.findFirst().orElseThrow();
		assertEquals(1998, restored.getYear());
		assertEquals("Corrected historical assessment", restored.getName());
	}

	@Test
	void workingSubjectLoadFailureLeavesNewSubjectVisibleButDependentStateEmpty(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot);
		ComboBox<Subject> subjects = comboBox(robot, "#curriculum-subject");
		ComboBox<SyllabusVersion> syllabuses = comboBox(robot, "#curriculum-syllabus");
		ComboBox<CurriculumNode> units = comboBox(robot, "#curriculum-unit");
		Subject physics = subjects.getItems().stream().filter(subject -> "Physics".equals(subject.getName()))
				.findFirst().orElseThrow();
		CurriculumSelectionModel model = field(application, "curriculumSelectionModel", CurriculumSelectionModel.class);
		setField(application, "workingSubjectCurriculumSnapshotLoader",
				(Function<Subject, CurriculumSelectionModel.SubjectSnapshot>) _ -> {

					// Simulate a persistence failure before any new Subject-dependent
					// curriculum or Question data can be published.
					throw new IllegalStateException("Synthetic curriculum load failure");
				});
		robot.interact(() ->

		// Direct selection is deterministic because pointer behaviour is not under
		// test.
		subjects.getSelectionModel().select(physics));
		waitForDialogShowing(robot, "Working Subject");
		DialogPane errorDialog = showingDialogPane(robot, "Working Subject");
		assertNotNull(errorDialog);
		assertEquals("Data for the Working Subject could not be loaded.", errorDialog.getHeaderText());

		// The accepted Subject itself remains authoritative even though its dependent
		// persistence snapshot failed.
		assertEquals(physics, subjects.getValue());
		assertEquals(physics, field(application, "workingSubject", Subject.class));
		assertEquals(physics, model.getSubject());
		assertEquals(physics, field(questionCapturePane(), "workingSubject", Subject.class));
		assertEquals(physics, field(answerCapturePane(), "workingSubject", Subject.class));

		// Previous Chemistry state was cleared synchronously before the worker ran, so
		// failure cannot leave it presented as if it belonged to Physics.
		assertNull(model.getSyllabusVersion());
		assertNull(model.getClassification());
		assertTrue(syllabuses.getItems().isEmpty());
		assertNull(syllabuses.getValue());
		assertTrue(units.getItems().isEmpty());
		assertNull(examMetadataPane().getBooklet());
		Node okNode = errorDialog.lookupButton(ButtonType.OK);
		assertTrue(okNode instanceof Button);

		// Close the actual DialogPane-owned control without pointer hit-testing.
		robot.interact(((Button) okNode)::fire);
		waitForDialogHidden(robot, "Working Subject");
	}

	@Test
	void workspaceBusyOverlayShowsAndClears(FxRobot robot) throws Exception {
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "showCaptureWorkspaceMode", new Class<?>[0]);
			invoke(application, "showWorkspaceBusy", new Class<?>[] { String.class }, "Opening Question booklet...");
			return null;
		}).get();
		ApplicationBusyOverlay applicationOverlay = (ApplicationBusyOverlay) primaryStage.getScene().getRoot();
		Node overlay = lookup(robot, "#workspace-busy-overlay", Node.class);
		Label message = lookup(robot, "#workspace-busy-label", Label.class);

		// Logical busy state begins immediately.
		assertTrue(evaluateOnFx(robot, applicationOverlay::isBusy));
		assertEquals("Opening Question booklet...", message.getText());

		// The visual presentation must appear after the intentional
		// 180 ms delay while the operation remains active.
		WaitForAsyncUtils.waitFor(Constants.TIMEOUT, TimeUnit.SECONDS, () -> evaluateOnFx(robot, overlay::isVisible));
		assertTrue(evaluateOnFx(robot, overlay::isManaged));
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "hideWorkspaceBusy", new Class<?>[0]);
			return null;
		}).get();
		assertFalse(evaluateOnFx(robot, applicationOverlay::isBusy));
		assertFalse(evaluateOnFx(robot, overlay::isVisible));
		assertFalse(evaluateOnFx(robot, overlay::isManaged));

		// The overlay remains permanently mounted at application root.
		assertEquals(applicationOverlay, overlay.getParent());
	}

	private Path createReplacementQuestionPdf(Path path) throws Exception {
		try (PDDocument document = new PDDocument()) {

			// Use three blank pages so the replacement is a valid but byte-distinct PDF
			// from the standard two-page Exam fixture.
			document.addPage(new PDPage());
			document.addPage(new PDPage());
			document.addPage(new PDPage());
			document.save(path.toFile());
		}
		return path;
	}

	private void persistHistoricalCompleteState(SqliteDatabase database, Exam exam) throws SQLException {

		// Recreate a pre-applicability-review COMPLETE declaration.
		// This is fixture setup, not a valid modern completion transition.
		try (Connection connection = database.openConnection();
				PreparedStatement statement = connection.prepareStatement("""
						UPDATE exams
						SET capture_state = 'COMPLETE'
						WHERE id = ?
						  AND subject_id = ?
						""")) {
			statement.setLong(1, exam.getId());
			statement.setLong(2, exam.getSubject().getId());
			assertEquals(1, SqliteDirectChanges.executeUpdate(statement));
		}
	}

	private void prepareCompletionEligibleBooklet(ExamBooklet booklet) throws Exception {
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteExamWriter examWriter = new SqliteExamWriter(database);

		// One planned booklet containing one top-level Question.
		// A multiple-choice Answer requires no separate Answer PDF.
		examWriter.updateExamBookletPlanning(booklet, booklet.getQuestionFormat(), 1);
		examWriter.updateExamAssetExpectations(booklet.getExam(), 1, 0);
		CurriculumSelectionModel selectionModel = field(application, "curriculumSelectionModel",
				CurriculumSelectionModel.class);
		CurriculumNode classification = selectionModel.getClassification();
		assertNotNull(classification);
		assertEquals(CurriculumLevel.DESCRIPTOR, classification.getLevel());
		SqliteQuestionRepository questionRepository = new SqliteQuestionRepository(database);
		Question question = questionRepository.save(booklet, "COMPLETE-Q1", "", 1,
				List.of(new QuestionRegion(booklet, 1, 0.10, 0.10, 0.70, 0.20)), classification, false, null, null,
				QuestionResponseType.MULTIPLE_CHOICE);
		SqliteAnswerWriter answerWriter = new SqliteAnswerWriter(database, examWriter);
		answerWriter.insertAnswer(question, "A", List.of());

		// Attest only after completing all source and Answer edits,
		// because those edits invalidate earlier confirmations.
		SqliteBookletApplicabilityReviewRepository reviewRepository = new SqliteBookletApplicabilityReviewRepository(
				database);
		reviewRepository.setReviewed(booklet.getId(), true);
		assertTrue(reviewRepository.isReviewed(booklet.getId()));

		// Check the real corpus audit before exercising the UI.
		// A failed fixture now gives a direct assertion failure
		// rather than a misleading asynchronous UI timeout.
		ExamCorpusAuditService auditService = new ExamCorpusAuditService(examWriter, answerWriter, questionRepository,
				new PdfStore(pdfDataRoot));
		ExamCorpusStatus status = auditService.assessSubject(booklet.getExam().getSubject()).stream()
				.filter(candidate -> candidate.exam().getId() == booklet.getExam().getId()).findFirst().orElseThrow();
		assertTrue(status.isReadyForCompletion(),
				"The lifecycle test fixture must satisfy " + "ordinary corpus completion requirements.");
		assertTrue(
				auditService.isApplicabilityReviewed(status,
						reviewRepository.findReviewedBookletIds(booklet.getExam().getId())),
				"The lifecycle test fixture must have valid " + "persisted applicability reviews.");
	}

	private boolean selectedExamHasState(TableView<?> exams, long examId, ExamCaptureState state) {
		int selectedIndex = exams.getSelectionModel().getSelectedIndex();
		if (selectedIndex < 0 || !(exams.getSelectionModel().getSelectedItem() instanceof ExamCorpusStatus selected)) {
			return false;
		}
		if (selected.exam().getId() != examId || selected.declaredCaptureState() != state) {
			return false;
		}

		// Verify both the selected audit snapshot and the value
		// actually supplied to the visible State column.
		return exams.getColumns().stream().filter(column -> "State".equals(column.getText()))
				.anyMatch(column -> state.name().equals(column.getCellData(selectedIndex)));
	}

	private void selectSubject(FxRobot robot, String subjectName) {
		ComboBox<Subject> subjects = comboBox(robot, "#curriculum-subject");
		Subject selectedSubject = null;
		for (Subject subject : subjects.getItems()) {
			if (subjectName.equals(subject.getName())) {
				selectedSubject = subject;
				break;
			}
		}
		assertNotNull(selectedSubject);
		Subject subjectSelection = selectedSubject;
		robot.interact(() -> subjects.setValue(subjectSelection));
	}

	private SyllabusVersion selectSyllabus(FxRobot robot, String name) {
		ComboBox<SyllabusVersion> syllabuses = comboBox(robot, "#curriculum-syllabus");
		for (SyllabusVersion version : syllabuses.getItems()) {
			if (name.equals(version.getName())) {
				robot.interact(() -> syllabuses.setValue(version));
				return version;
			}
		}
		throw new AssertionError("Syllabus not found: " + name);
	}
}
