package au.edu.eq.questionbank.ui.exam;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.testfx.api.FxRobot;
import org.testfx.framework.junit5.ApplicationExtension;
import org.testfx.framework.junit5.Start;

import au.edu.eq.questionbank.model.AnswerFile;
import au.edu.eq.questionbank.model.Exam;
import au.edu.eq.questionbank.model.ExamAssetExpectations;
import au.edu.eq.questionbank.model.ExamBooklet;
import au.edu.eq.questionbank.model.ExamBookletQuestionFormat;
import au.edu.eq.questionbank.model.ExamCaptureState;
import au.edu.eq.questionbank.model.ExamProvider;
import au.edu.eq.questionbank.model.SourceDocument;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.repository.ExamMetadataOptionsRepository;
import au.edu.eq.questionbank.repository.assessment.SqliteAnswerWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteExamWriter;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumWriter;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.ui.pdf.PdfWorkspacePane;
import javafx.event.ActionEvent;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.image.ImageView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.stage.Stage;

@Tag("ui")
@ExtendWith(ApplicationExtension.class)
class ExamAssetsPanePreviewTest {

	// Persisted fixtures used to prove that preview clearing is UI-only.
	private AnswerFile answerFile;
	private SqliteAnswerWriter answerWriter;
	private ExamBooklet booklet;
	private Exam exam;
	private SqliteExamWriter examWriter;
	@TempDir
	Path tempDirectory;
	private Subject workingSubject;

	// UI fixtures and chooser observations.
	private final AtomicBoolean answerChooserSawClearedPreview = new AtomicBoolean();
	private ExamAssetsPane examAssetsPane;
	private final AtomicInteger legacyImportRequests = new AtomicInteger();
	private PdfWorkspacePane pdfWorkspace;
	private Stage stage;
	private final AtomicBoolean questionChooserSawClearedPreview = new AtomicBoolean();
	private final AtomicInteger answerDeletionRequests = new AtomicInteger();
	private final AtomicInteger captureRequests = new AtomicInteger();
	private final AtomicInteger questionDeletionRequests = new AtomicInteger();

	@Test
	void addActionInvalidatesPendingLoadAndAllowsLaterPreview(FxRobot robot) throws Exception {
		Path stalePreview = createPdf("stale-preview.pdf");
		Path laterPreview = createPdf("later-preview.pdf");
		CountDownLatch loadCompleted = new CountDownLatch(1);
		AtomicReference<Throwable> loadFailure = new AtomicReference<>();
		Button addAnswer = robot.lookup("#exam-assets-add-answer-booklet").queryAs(Button.class);
		robot.interact(() -> {
			pdfWorkspace.openAnswerPdfAsync(stalePreview, failure -> {
				loadFailure.set(failure);
				loadCompleted.countDown();
			});

			// Semantic activation runs in the same FX turn, before the pending worker can
			// publish its result.
			answerChooserSawClearedPreview.set(false);
			addAnswer.fire();
		});
		assertTrue(loadCompleted.await(10, TimeUnit.SECONDS), "Pending PDF load did not complete");
		assertInstanceOf(CancellationException.class, loadFailure.get());
		assertTrue(answerChooserSawClearedPreview.get(), "Preview must clear before source selection");
		assertPdfWorkspaceCleared();

		// The stale worker must release its file and a later explicit preview must
		// still
		// open normally.
		Files.delete(stalePreview);
		robot.interact(() -> pdfWorkspace.openViewerPdf(laterPreview));
		assertEquals(PdfWorkspacePane.DocumentMode.VIEWER, pdfWorkspace.getDisplayedDocument());
		ImageView pageView = robot.lookup("#pdf-page-view").queryAs(ImageView.class);
		assertNotNull(pageView.getImage());
	}

	@Test
	void addActionsClearEitherDisplayedAssetWithoutChangingPersistence(FxRobot robot) throws Exception {
		Path questionPreview = createPdf("question-preview.pdf");
		Path answerPreview = createPdf("answer-preview.pdf");

		// Exercise every Question/Answer preview-to-add combination. The chooser
		// returns null so each action also proves that cancellation does not restore
		// the
		// old preview or start a structural transaction.
		assertAddClearsPreview(robot, questionPreview, "#exam-assets-add-question-booklet",
				questionChooserSawClearedPreview);
		assertAddClearsPreview(robot, answerPreview, "#exam-assets-add-question-booklet",
				questionChooserSawClearedPreview);
		assertAddClearsPreview(robot, questionPreview, "#exam-assets-add-answer-booklet",
				answerChooserSawClearedPreview);
		assertAddClearsPreview(robot, answerPreview, "#exam-assets-add-answer-booklet", answerChooserSawClearedPreview);

		// The clear operation must not delete, replace or unassign any saved asset.
		assertEquals(1, examWriter.findExamBooklets(exam).size());
		assertEquals(booklet.getId(), examWriter.findExamBooklets(exam).getFirst().getId());
		assertEquals(1, answerWriter.findAnswerFiles(exam).size());
		assertNotNull(answerWriter.findAnswerFile(booklet));
		assertEquals(answerFile.getId(), answerWriter.findAnswerFile(booklet).getId());
	}

	@AfterEach
	void closePdfWorkspace() throws Exception {
		pdfWorkspace.close();
	}

	@Test
	@SuppressWarnings("unchecked")
	void compactExamActionsRouteByLegacySelectionAndKeepLifecycleStatesLegible(FxRobot robot) throws Exception {
		Button addExam = robot.lookup("#exam-assets-add-new-exam").queryAs(Button.class);
		Button cancelNewExam = robot.lookup("#exam-assets-new-exam-cancel").queryAs(Button.class);
		Button saveNewExam = robot.lookup("#exam-assets-new-exam-save").queryAs(Button.class);
		CheckBox legacyImport = robot.lookup("#exam-assets-legacy-import").queryAs(CheckBox.class);
		ComboBox<Exam> examSelector = robot.lookup("#exam-assets-exam").queryAs(ComboBox.class);
		ComboBox<String> provider = robot.lookup("#exam-assets-provider").queryAs(ComboBox.class);
		ComboBox<Integer> year = robot.lookup("#exam-assets-year").queryAs(ComboBox.class);
		ComboBox<String> assessment = robot.lookup("#exam-assets-assessment").queryAs(ComboBox.class);
		Label state = robot.lookup("#exam-assets-state").queryAs(Label.class);
		HBox existingExamControls = robot.lookup("#exam-assets-existing-exam-controls").queryAs(HBox.class);
		HBox examCreationControls = robot.lookup("#exam-assets-exam-creation-controls").queryAs(HBox.class);
		assertEquals("+", addExam.getText());
		assertEquals("Add Exam", addExam.getAccessibleText());
		assertNotNull(addExam.getTooltip());
		assertFalse(legacyImport.isSelected());
		assertEquals(List.of(state, examSelector), existingExamControls.getChildren());
		assertEquals(List.of(addExam, legacyImport), examCreationControls.getChildren());

		// The compact selector still exposes the complete selected identity without
		// forcing the EXAM row to consume the available workspace width.
		assertTrue(examSelector.getWidth() <= 240.5);
		assertNotNull(examSelector.getTooltip());
		assertEquals("2026 QCAA A deliberately long External Assessment identity", examSelector.getTooltip().getText());

		// Unchecked + starts the ordinary New Exam transaction.
		robot.interact(addExam::fire);
		assertEquals("NEW EXAM", state.getText());
		assertEquals(0, legacyImportRequests.get());
		assertTrue(legacyImport.isDisabled());
		robot.interact(legacyImport::fire);
		assertFalse(legacyImport.isSelected());
		robot.interact(cancelNewExam::fire);
		assertEquals("State: ACTIVE", state.getText());
		assertFalse(legacyImport.isDisabled());

		// Toggling legacy mode alone is passive. Only the subsequent + action routes to
		// the application-owned importer, without creating or selecting another Exam.
		int persistedExamCount = examWriter.findExamsForSubject(workingSubject).size();
		Exam selectedExam = examSelector.getValue();
		robot.interact(legacyImport::fire);
		assertEquals(persistedExamCount, examWriter.findExamsForSubject(workingSubject).size());
		assertEquals(selectedExam, examSelector.getValue());
		assertEquals(0, legacyImportRequests.get());
		robot.interact(addExam::fire);
		assertEquals(1, legacyImportRequests.get());
		assertEquals(selectedExam, examSelector.getValue());

		// Saving an ordinary New Exam also ends the transaction and restores the mode
		// control. A failed or incomplete Save would leave it disabled.
		robot.interact(legacyImport::fire);
		robot.interact(addExam::fire);
		assertTrue(legacyImport.isDisabled());
		robot.interact(() -> {
			provider.getEditor().setText("QCAA");
			year.getSelectionModel().select(Integer.valueOf(2025));
			assessment.getEditor().setText("Saved compact-control Exam");
		});
		assertFalse(saveNewExam.isDisabled());
		robot.interact(saveNewExam::fire);
		assertFalse(legacyImport.isDisabled());
		assertEquals("State: ACTIVE", state.getText());

		// Both lifecycle values retain their full preferred width when the containing
		// stage is reduced.
		robot.interact(() -> stage.setWidth(560));
		assertEquals("State: ACTIVE", state.getText());
		assertTrue(state.getWidth() + 0.5 >= state.prefWidth(-1));
		Exam completedExam = new Exam(exam.getId(), exam.getSubject(), exam.getProvider(), exam.getYear(),
				exam.getName(), ExamCaptureState.COMPLETE);
		ExamAssetsPane.ExamSnapshot completedSnapshot = new ExamAssetsPane.ExamSnapshot(completedExam,
				new ExamAssetExpectations(null, 0, null, 0), List.of(), List.of());
		robot.interact(() -> examAssetsPane.applySubjectSnapshot(
				new ExamAssetsPane.SubjectSnapshot(workingSubject, List.of(completedExam), completedSnapshot)));
		assertEquals("State: COMPLETE", state.getText());
		assertTrue(state.getWidth() + 0.5 >= state.prefWidth(-1));
	}

	@Test
	@SuppressWarnings("unchecked")
	void dashboardSelectionPreservesInspectionWhenChangingExam(FxRobot robot) throws Exception {
		Exam otherExam = examWriter.insertExam(workingSubject, exam.getProvider(), 2025, "Other editable assessment");
		robot.interact(() -> {
			examAssetsPane.setStructureAuthority(false, Set.of(exam.getId()), null,
					Set.of(exam.getId(), otherExam.getId()));
			assertDoesNotThrow(
					() -> examAssetsPane.showForDashboardSelection(workingSubject, exam.getId(), booklet.getId()));
			Node root = stage.getScene().getRoot();
			ComboBox<Exam> selector = (ComboBox<Exam>) root.lookup("#exam-assets-exam");
			Button edit = (Button) root.lookup("#exam-assets-edit");
			Button add = (Button) root.lookup("#exam-assets-add-new-exam");
			Label inspection = (Label) root.lookup("#exam-assets-inspection-status");
			assertEquals(exam.getId(), selector.getValue().getId());
			assertTrue(edit.isDisabled());
			assertTrue(add.isDisabled());
			assertTrue(inspection.isVisible());

			// Selecting another visible Exam must not implicitly upgrade
			// an inspection-only session to editable management.
			Exam editable = selector.getItems().stream().filter(candidate -> candidate.getId() == otherExam.getId())
					.findFirst().orElseThrow();
			selector.getSelectionModel().select(editable);
			assertEquals(otherExam.getId(), selector.getValue().getId());
			assertTrue(edit.isDisabled());
			assertTrue(add.isDisabled());
			assertTrue(inspection.isVisible());
			assertEquals("Read-only inspection — Return to Dashboard to manage an editable Exam", inspection.getText());

			// Explicit authorised Dashboard entry may begin management.
			assertDoesNotThrow(() -> examAssetsPane.showForDashboardSelection(workingSubject, otherExam.getId(), null));
			assertFalse(edit.isDisabled());
			assertFalse(add.isDisabled());
			assertFalse(inspection.isVisible());
			assertFalse(inspection.isManaged());
		});
	}

	@Test
	void dashboardSelectionUsesCurrentAuthorityForEntryMode(FxRobot robot) {
		robot.interact(() -> {
			Node root = stage.getScene().getRoot();
			Button edit = (Button) root.lookup("#exam-assets-edit");
			Button add = (Button) root.lookup("#exam-assets-add-new-exam");
			Button capture = (Button) root.lookup("#exam-assets-use-selected-booklet");
			Label inspection = (Label) root.lookup("#exam-assets-inspection-status");

			// An editable coordinator Exam opens in management mode.
			examAssetsPane.setStructureAuthority(false, Set.of(), null, Set.of(exam.getId()));
			assertDoesNotThrow(
					() -> examAssetsPane.showForDashboardSelection(workingSubject, exam.getId(), booklet.getId()));
			assertFalse(edit.isDisabled());
			assertFalse(add.isDisabled());
			assertFalse(capture.isDisabled());
			assertFalse(inspection.isVisible());
			assertFalse(inspection.isManaged());

			// The same Exam becomes inspection-only while an outstanding
			// coordinator assignment protects its structure.
			examAssetsPane.setStructureAuthority(false, Set.of(exam.getId()), null, Set.of(exam.getId()));
			assertDoesNotThrow(
					() -> examAssetsPane.showForDashboardSelection(workingSubject, exam.getId(), booklet.getId()));
			assertTrue(edit.isDisabled());
			assertTrue(add.isDisabled());
			assertTrue(capture.isDisabled());
			assertTrue(inspection.isVisible());
			assertTrue(inspection.isManaged());
			assertEquals("Read-only inspection — Outstanding contributor assignment", inspection.getText());

			// Imported Subject authority also selects inspection mode.
			examAssetsPane.setStructureAuthority(true, Set.of(), null, Set.of(exam.getId()));
			assertDoesNotThrow(
					() -> examAssetsPane.showForDashboardSelection(workingSubject, exam.getId(), booklet.getId()));
			assertTrue(edit.isDisabled());
			assertTrue(add.isDisabled());
			assertTrue(capture.isDisabled());
			assertEquals("Read-only inspection — Subject is read-only", inspection.getText());

			// Contributor capture authority must not be exercised through
			// the Dashboard's asset inspection entry.
			examAssetsPane.setStructureAuthority(true, Set.of(), exam.getId(), Set.of(exam.getId()));
			assertDoesNotThrow(
					() -> examAssetsPane.showForDashboardSelection(workingSubject, exam.getId(), booklet.getId()));
			assertTrue(edit.isDisabled());
			assertTrue(add.isDisabled());
			assertTrue(capture.isDisabled());
			assertEquals("Read-only inspection — Contributor assignment", inspection.getText());
			capture.getOnAction().handle(new ActionEvent());
			assertEquals(0, captureRequests.get());

			// Fresh ordinary authority must override the previous
			// inspection session rather than inheriting its restriction.
			examAssetsPane.setStructureAuthority(false, Set.of(), null, Set.of(exam.getId()));
			assertDoesNotThrow(
					() -> examAssetsPane.showForDashboardSelection(workingSubject, exam.getId(), booklet.getId()));
			assertFalse(edit.isDisabled());
			assertFalse(add.isDisabled());
			assertFalse(capture.isDisabled());
			assertFalse(inspection.isVisible());
			assertFalse(inspection.isManaged());
			capture.fire();
			assertEquals(1, captureRequests.get());
		});
	}

	@Test
	@SuppressWarnings("unchecked")
	void exactCorpusAuthorityFiltersExamSelectionAndRejectsDirectOpening(FxRobot robot) throws Exception {
		Exam otherExam = new Exam(999, workingSubject, exam.getProvider(), 2025, "Inaccessible assignment");
		robot.interact(() -> {
			examAssetsPane.setStructureAuthority(true, Set.of(), null, Set.of(exam.getId()));
			examAssetsPane.applySubjectSnapshot(
					new ExamAssetsPane.SubjectSnapshot(workingSubject, List.of(exam, otherExam), null));
		});
		ComboBox<Exam> exams = robot.lookup("#exam-assets-exam").queryAs(ComboBox.class);
		assertEquals(List.of(exam), exams.getItems());
		assertThrows(IllegalArgumentException.class,
				() -> examAssetsPane.showForCorrection(workingSubject, otherExam.getId(), null));
	}

	@Test
	void inspectionDoesNotModifyMetadataSuggestions(FxRobot robot) throws Exception {
		ExamMetadataOptionsRepository options = new ExamMetadataOptionsRepository();

		// Use unique values so the regression does not depend on preferences
		// retained from earlier test executions or ordinary application use.
		String suffix = UUID.randomUUID().toString();
		String providerName = "Inspection provider " + suffix;
		String assessmentName = "Inspection assessment " + suffix;
		ExamProvider provider = examWriter.insertExamProvider(providerName);
		Exam inspectionExam = examWriter.insertExam(workingSubject, provider, 2025, assessmentName);
		try {
			assertFalse(options.getProviders().contains(providerName));
			assertFalse(options.getAssessments().contains(assessmentName));
			robot.interact(() -> {
				assertDoesNotThrow(
						() -> examAssetsPane.showForInspection(workingSubject, inspectionExam.getId(), null));
				Node root = stage.getScene().getRoot();
				ComboBox<?> providerField = (ComboBox<?>) root.lookup("#exam-assets-provider");
				ComboBox<?> assessmentField = (ComboBox<?>) root.lookup("#exam-assets-assessment");

				// Persisted values remain visible without becoming saved suggestions.
				assertEquals(providerName, providerField.getValue());
				assertEquals(assessmentName, assessmentField.getValue());
			});
			assertFalse(options.getProviders().contains(providerName));
			assertFalse(options.getAssessments().contains(assessmentName));

			// Ordinary management must retain its existing behaviour of making
			// encountered persisted metadata reusable.
			robot.interact(() -> assertDoesNotThrow(
					() -> examAssetsPane.showForCorrection(workingSubject, inspectionExam.getId(), null)));
			assertTrue(options.getProviders().contains(providerName));
			assertTrue(options.getAssessments().contains(assessmentName));
			robot.interact(() -> {
				assertDoesNotThrow(
						() -> examAssetsPane.showForInspection(workingSubject, inspectionExam.getId(), null));
				Node root = stage.getScene().getRoot();
				ComboBox<?> providerField = (ComboBox<?>) root.lookup("#exam-assets-provider");
				ComboBox<?> assessmentField = (ComboBox<?>) root.lookup("#exam-assets-assessment");

				// Direct context-menu action invocation must not bypass
				// the inspection-session restriction.
				providerField.getContextMenu().getItems().getFirst().getOnAction().handle(new ActionEvent());
				assessmentField.getContextMenu().getItems().getFirst().getOnAction().handle(new ActionEvent());
			});
			assertTrue(options.getProviders().contains(providerName));
			assertTrue(options.getAssessments().contains(assessmentName));
		} finally {
			options.removeProvider(providerName);
			options.removeAssessment(assessmentName);
		}
	}

	@Test
	void inspectionModeDoesNotRemoveOrdinaryContributorCaptureAuthority(FxRobot robot) {
		robot.interact(() -> {
			examAssetsPane.setStructureAuthority(true, Set.of(), exam.getId(), Set.of(exam.getId()));
			assertDoesNotThrow(() -> examAssetsPane.showForCorrection(workingSubject, exam.getId(), booklet.getId()));
			Node root = stage.getScene().getRoot();
			Button capture = (Button) root.lookup("#exam-assets-use-selected-booklet");
			Button edit = (Button) root.lookup("#exam-assets-edit");

			// Contributors possess capture authority without structural authority.
			assertFalse(capture.isDisabled());
			assertTrue(edit.isDisabled());
			capture.fire();
			assertEquals(1, captureRequests.get());
			assertDoesNotThrow(() -> examAssetsPane.showForInspection(workingSubject, exam.getId(), booklet.getId()));
			assertTrue(capture.isDisabled());
			assertTrue(edit.isDisabled());
			capture.getOnAction().handle(new ActionEvent());
			assertEquals(1, captureRequests.get());

			// An ordinary authorised entry restores capture permission,
			// but not structural ownership.
			assertDoesNotThrow(() -> examAssetsPane.showForCorrection(workingSubject, exam.getId(), booklet.getId()));
			assertFalse(capture.isDisabled());
			assertTrue(edit.isDisabled());
			capture.fire();
			assertEquals(2, captureRequests.get());
		});
	}

	@Test
	void inspectionModePreventsStructuralChangesAndCaptureActivation(FxRobot robot) throws Exception {
		AtomicInteger returnRequests = new AtomicInteger();
		robot.interact(() -> {

			// Even a locally authoritative coordinator must remain read-only
			// when explicitly entering an inspection session.
			examAssetsPane.setStructureAuthority(false, Set.of(), null, Set.of(exam.getId()));
			assertDoesNotThrow(() -> examAssetsPane.showForInspection(workingSubject, exam.getId(), booklet.getId()));
			examAssetsPane.setCorpusDashboardReturnHandler(returnRequests::incrementAndGet);
		});
		robot.interact(() -> {
			Node root = stage.getScene().getRoot();
			List<String> protectedControls = List.of("#exam-assets-edit", "#exam-assets-add-new-exam",
					"#exam-assets-legacy-import", "#exam-assets-add-question-booklet",
					"#exam-assets-add-answer-booklet", "#exam-assets-provider", "#exam-assets-year",
					"#exam-assets-assessment", "#exam-assets-expected-question-booklets",
					"#exam-assets-expected-answer-booklets", "#exam-assets-question-edit-" + booklet.getId(),
					"#exam-assets-question-delete-" + booklet.getId(), "#exam-assets-question-save-" + booklet.getId(),
					"#exam-assets-question-name-" + booklet.getId(),
					"#exam-assets-question-expected-" + booklet.getId(),
					"#exam-assets-question-answer-" + booklet.getId(),
					"#exam-assets-question-format-mcq-" + booklet.getId(),
					"#exam-assets-question-format-written-" + booklet.getId(),
					"#exam-assets-question-format-both-" + booklet.getId(),
					"#exam-assets-answer-delete-" + answerFile.getId(),
					"#exam-assets-answer-explanations-" + answerFile.getId(), "#exam-assets-use-selected-booklet");
			for (String selector : protectedControls) {
				Node control = root.lookup(selector);
				assertNotNull(control, selector);
				assertTrue(control.isDisabled(), selector);
			}

			// The persisted Answer association remains visible.
			ComboBox<?> association = (ComboBox<?>) root.lookup("#exam-assets-question-answer-" + booklet.getId());
			assertNotNull(association.getValue());
			assertEquals(answerFile.getName(), association.getValue().toString());

			// Inspection retains both PDF entry points and booklet selection.
			assertFalse(root.lookup("#exam-assets-question-view-" + booklet.getId()).isDisabled());
			assertFalse(root.lookup("#exam-assets-answer-view-" + answerFile.getId()).isDisabled());
			assertFalse(root.lookup("#exam-assets-question-select-" + booklet.getId()).isDisabled());
			Button capture = (Button) root.lookup("#exam-assets-use-selected-booklet");
			Button questionDelete = (Button) root.lookup("#exam-assets-question-delete-" + booklet.getId());
			Button answerDelete = (Button) root.lookup("#exam-assets-answer-delete-" + answerFile.getId());
			capture.fire();
			questionDelete.fire();
			answerDelete.fire();

			// Direct handler invocation proves that disabled controls are not
			// the sole protection against capture or deletion.
			capture.getOnAction().handle(new ActionEvent());
			questionDelete.getOnAction().handle(new ActionEvent());
			answerDelete.getOnAction().handle(new ActionEvent());
			assertEquals(0, captureRequests.get());
			assertEquals(0, questionDeletionRequests.get());
			assertEquals(0, answerDeletionRequests.get());
			Button returnButton = (Button) root.lookup("#exam-assets-return-dashboard");
			assertFalse(returnButton.isDisabled());
			returnButton.fire();
			assertEquals(1, returnRequests.get());
		});
		assertEquals(1, examWriter.findExamsForSubject(workingSubject).size());
		assertEquals(1, examWriter.findExamBooklets(exam).size());
		assertEquals(1, answerWriter.findAnswerFiles(exam).size());
		assertEquals(answerFile.getId(), answerWriter.findAnswerFile(booklet).getId());
	}

	@Test
	void inspectionRejectsBookletOutsideSelectedExam(FxRobot robot) throws Exception {
		Exam otherExam = examWriter.insertExam(workingSubject, exam.getProvider(), 2025, "Other assessment");
		SourceDocument otherSource = examWriter.insertSourceDocument("subjects/Chemistry/other-question.pdf");
		ExamBooklet otherBooklet = examWriter.insertExamBooklet(otherExam, otherSource, "Other Paper",
				ExamBookletQuestionFormat.WRITTEN_RESPONSE, 5);
		robot.interact(() -> {
			examAssetsPane.setStructureAuthority(false, Set.of(), null, Set.of(exam.getId(), otherExam.getId()));
			assertThrows(IllegalArgumentException.class,
					() -> examAssetsPane.showForInspection(workingSubject, exam.getId(), otherBooklet.getId()));
			assertFalse(examAssetsPane.hasPendingStructuralWork());
			assertDoesNotThrow(() -> examAssetsPane.showForInspection(workingSubject, exam.getId(), booklet.getId()));
			Node root = stage.getScene().getRoot();
			ComboBox<?> selector = (ComboBox<?>) root.lookup("#exam-assets-exam");
			assertEquals(exam.getId(), ((Exam) selector.getValue()).getId());
			assertNotNull(root.lookup("#exam-assets-question-view-" + booklet.getId()));
			assertNull(root.lookup("#exam-assets-question-view-" + otherBooklet.getId()));
		});
	}

	@Test
	void disablingLegacyModeRestoresOrdinaryCreationEvenWithStaleSelection(FxRobot robot) throws Exception {
		robot.interact(() -> {
			CheckBox legacy = (CheckBox) stage.getScene().getRoot().lookup("#exam-assets-legacy-import");
			legacy.setSelected(true);
			examAssetsPane.setLegacyImportEnabled(false);
			assertFalse(legacy.isSelected());
			assertFalse(legacy.isVisible());
			assertFalse(legacy.isManaged());

			// A stale selection cannot route the ordinary + action to legacy import.
			legacy.setSelected(true);
			((Button) stage.getScene().getRoot().lookup("#exam-assets-add-new-exam")).fire();
			assertEquals(0, legacyImportRequests.get());
			assertEquals("NEW EXAM", ((Label) stage.getScene().getRoot().lookup("#exam-assets-state")).getText());
		});
		assertEquals(1, examWriter.findExamsForSubject(workingSubject).size());
	}

	@Test
	void legacyModeDoesNotEnterOrdinaryCreationOrClearItsPreview(FxRobot robot) throws Exception {
		Path preview = createPdf("legacy-mode.pdf");
		Button add = robot.lookup("#exam-assets-add-new-exam").queryAs(Button.class);
		CheckBox legacy = robot.lookup("#exam-assets-legacy-import").queryAs(CheckBox.class);
		robot.interact(() -> {
			pdfWorkspace.openViewerPdf(preview);
			legacy.fire();
			add.fire();
		});
		assertEquals(1, legacyImportRequests.get());
		assertEquals(PdfWorkspacePane.DocumentMode.VIEWER, pdfWorkspace.getDisplayedDocument());
		assertNotNull(robot.lookup("#pdf-page-view").queryAs(ImageView.class).getImage());
		assertEquals(1, examWriter.findExamsForSubject(workingSubject).size());
	}

	@Test
	void newExamClearsQuestionAndAnswerPreviewsAndCancellationDoesNotRestoreThem(FxRobot robot) throws Exception {
		Button add = robot.lookup("#exam-assets-add-new-exam").queryAs(Button.class);
		Button cancel = robot.lookup("#exam-assets-new-exam-cancel").queryAs(Button.class);
		for (String name : List.of("question-preview.pdf", "answer-preview.pdf")) {
			Path preview = createPdf(name);
			robot.interact(() -> pdfWorkspace.openViewerPdf(preview));
			assertNotNull(robot.lookup("#pdf-page-view").queryAs(ImageView.class).getImage());
			robot.interact(add::fire);
			assertPdfWorkspaceCleared();
			assertNull(robot.lookup("#pdf-page-view").queryAs(ImageView.class).getImage());
			robot.interact(cancel::fire);
			assertPdfWorkspaceCleared();
			assertTrue(Files.exists(preview));
			robot.interact(() -> pdfWorkspace.openViewerPdf(preview));
			assertNotNull(robot.lookup("#pdf-page-view").queryAs(ImageView.class).getImage());
		}
		assertEquals(1, examWriter.findExamsForSubject(workingSubject).size());
		assertEquals(booklet.getId(), examWriter.findExamBooklets(exam).getFirst().getId());
		assertEquals(answerFile.getId(), answerWriter.findAnswerFile(booklet).getId());
	}

	@Test
	void newExamInvalidatesPendingPreviewBeforeCancellationAndAllowsLaterSelection(FxRobot robot) throws Exception {
		Path stale = createPdf("pending-new-exam.pdf");
		CountDownLatch completed = new CountDownLatch(1);
		AtomicReference<Throwable> failure = new AtomicReference<>();
		Button add = robot.lookup("#exam-assets-add-new-exam").queryAs(Button.class);
		Button cancel = robot.lookup("#exam-assets-new-exam-cancel").queryAs(Button.class);
		robot.interact(() -> {
			pdfWorkspace.openAnswerPdfAsync(stale, result -> {
				failure.set(result);
				completed.countDown();
			});

			// The worker cannot publish between these actions in the same FX turn.
			add.fire();
			cancel.fire();
		});
		assertTrue(completed.await(10, TimeUnit.SECONDS));
		assertInstanceOf(CancellationException.class, failure.get());
		assertPdfWorkspaceCleared();
		robot.interact(() -> pdfWorkspace.openViewerPdf(stale));
		assertNotNull(robot.lookup("#pdf-page-view").queryAs(ImageView.class).getImage());
	}

	@Test
	void ordinaryManagementEntryClearsInspectionOnlyRestriction(FxRobot robot) {
		robot.interact(() -> {
			examAssetsPane.setStructureAuthority(false, Set.of(), null, Set.of(exam.getId()));
			assertDoesNotThrow(() -> examAssetsPane.showForInspection(workingSubject, exam.getId(), booklet.getId()));
			Node root = stage.getScene().getRoot();
			Button edit = (Button) root.lookup("#exam-assets-edit");
			Button add = (Button) root.lookup("#exam-assets-add-new-exam");
			Button capture = (Button) root.lookup("#exam-assets-use-selected-booklet");
			assertTrue(edit.isDisabled());
			assertTrue(add.isDisabled());
			assertTrue(capture.isDisabled());
			assertDoesNotThrow(() -> examAssetsPane.showForCorrection(workingSubject, exam.getId(), booklet.getId()));
			assertFalse(edit.isDisabled());
			assertFalse(add.isDisabled());
			assertFalse(capture.isDisabled());
			capture.fire();
			assertEquals(1, captureRequests.get());

			// General Exam / Assets entry must also end inspection-only mode.
			assertDoesNotThrow(() -> examAssetsPane.showForInspection(workingSubject, exam.getId(), booklet.getId()));
			assertTrue(add.isDisabled());
			assertDoesNotThrow(() -> examAssetsPane.refresh(workingSubject));
			assertFalse(edit.isDisabled());
			assertFalse(add.isDisabled());
		});
	}

	@Start
	void start(Stage stage) throws Exception {
		this.stage = stage;
		SqliteDatabase database = new SqliteDatabase(tempDirectory.resolve("exam-assets-preview.db"));
		database.initialiseSchema();
		SqliteCurriculumWriter curriculumWriter = new SqliteCurriculumWriter(database);
		workingSubject = curriculumWriter.insertSubject("Chemistry");
		examWriter = new SqliteExamWriter(database);
		answerWriter = new SqliteAnswerWriter(database, examWriter);
		ExamProvider provider = examWriter.insertExamProvider("QCAA");
		exam = examWriter.insertExam(workingSubject, provider, 2026,
				"A deliberately long External Assessment identity");
		SourceDocument questionSource = examWriter.insertSourceDocument("subjects/Chemistry/question.pdf");
		booklet = examWriter.insertExamBooklet(exam, questionSource, "Paper 1",
				ExamBookletQuestionFormat.WRITTEN_RESPONSE, 10);
		answerFile = answerWriter.findOrCreateAnswerFile(booklet, "Marking guide", "subjects/Chemistry/answer.pdf");
		pdfWorkspace = new PdfWorkspacePane();
		examAssetsPane = new ExamAssetsPane(examWriter, answerWriter, new ExamMetadataOptionsRepository(),
				(currentExam, _, _, _) -> currentExam, _ -> questionDeletionRequests.incrementAndGet(), _ -> {
				}, _ -> answerDeletionRequests.incrementAndGet(), _ -> {
				}, pdfWorkspace::clearDocuments, () -> null, _ -> captureRequests.incrementAndGet(), _ -> {
				}, () -> {
					answerChooserSawClearedPreview.set(pdfWorkspaceCleared());
					return null;
				}, (_, _, _, _) -> null, () -> {
					questionChooserSawClearedPreview.set(pdfWorkspaceCleared());
					return null;
				}, _ -> false, () -> {
				}, (_, _, _, _, _, _, _) -> null);
		examAssetsPane.setLegacyImportEnabled(true);
		examAssetsPane.setLegacyQuestionImportHandler(legacyImportRequests::incrementAndGet);
		examAssetsPane.refresh(workingSubject);
		BorderPane root = new BorderPane();
		root.setLeft(examAssetsPane);
		root.setCenter(pdfWorkspace);
		stage.setScene(new Scene(root, 1100, 720));
		stage.show();
	}

	private void assertAddClearsPreview(FxRobot robot, Path previewPath, String addButtonSelector,
			AtomicBoolean chooserObservation) {
		Button addButton = robot.lookup(addButtonSelector).queryAs(Button.class);
		robot.interact(() -> {
			pdfWorkspace.openViewerPdf(previewPath);
			chooserObservation.set(false);
		});
		assertEquals(PdfWorkspacePane.DocumentMode.VIEWER, pdfWorkspace.getDisplayedDocument());

		// The workflow test exercises the control's semantic action; pointer
		// hit-testing
		// is unrelated to the reported defect.
		robot.interact(addButton::fire);
		assertTrue(chooserObservation.get(), "Preview must clear before source selection");
		assertPdfWorkspaceCleared();
	}

	private void assertPdfWorkspaceCleared() {
		assertTrue(pdfWorkspaceCleared());
		assertEquals(PdfWorkspacePane.DocumentMode.EXAM, pdfWorkspace.getDisplayedDocument());
		assertNull(pdfWorkspace.getExamPdfSession());
		assertNull(pdfWorkspace.getAnswerPdfSession());
	}

	private Path createPdf(String name) throws Exception {
		Path path = tempDirectory.resolve(name);
		try (PDDocument document = new PDDocument()) {
			document.addPage(new PDPage());
			document.save(path.toFile());
		}
		return path;
	}

	private boolean pdfWorkspaceCleared() {
		return pdfWorkspace.getDisplayedDocument() == PdfWorkspacePane.DocumentMode.EXAM
				&& pdfWorkspace.getExamPdfSession() == null && pdfWorkspace.getAnswerPdfSession() == null;
	}
}
