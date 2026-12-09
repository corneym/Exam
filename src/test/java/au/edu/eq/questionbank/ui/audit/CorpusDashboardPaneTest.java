package au.edu.eq.questionbank.ui.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.testfx.api.FxRobot;
import org.testfx.framework.junit5.ApplicationExtension;
import org.testfx.framework.junit5.Start;
import org.testfx.util.WaitForAsyncUtils;

import au.edu.eq.questionbank.Constants;
import au.edu.eq.questionbank.model.Answer;
import au.edu.eq.questionbank.model.AnswerFile;
import au.edu.eq.questionbank.model.AnswerRegion;
import au.edu.eq.questionbank.model.CurriculumLevel;
import au.edu.eq.questionbank.model.Descriptor;
import au.edu.eq.questionbank.model.Exam;
import au.edu.eq.questionbank.model.ExamAssetExpectations;
import au.edu.eq.questionbank.model.ExamBooklet;
import au.edu.eq.questionbank.model.ExamBookletQuestionFormat;
import au.edu.eq.questionbank.model.ExamCaptureState;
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
import au.edu.eq.questionbank.service.audit.BookletCorpusAudit;
import au.edu.eq.questionbank.service.audit.BookletCorpusFinding;
import au.edu.eq.questionbank.service.audit.BookletCorpusStatus;
import au.edu.eq.questionbank.service.audit.ExamCorpusAudit;
import au.edu.eq.questionbank.service.audit.ExamCorpusFinding;
import au.edu.eq.questionbank.service.audit.ExamCorpusStatus;
import au.edu.eq.questionbank.service.audit.McqExplanationCoverage;
import au.edu.eq.questionbank.service.audit.McqExplanationSummary;
import au.edu.eq.questionbank.service.audit.QuestionCorpusCompletionFilter;
import au.edu.eq.questionbank.service.audit.QuestionCorpusProblem;
import au.edu.eq.questionbank.service.audit.QuestionCorpusSummary;
import au.edu.eq.questionbank.service.audit.QuestionCorpusWorkItem;
import au.edu.eq.questionbank.service.curriculum.CurriculumMappingCoverage;
import au.edu.eq.questionbank.service.curriculum.CurriculumMappingLevelCoverage;
import javafx.css.PseudoClass;
import javafx.event.ActionEvent;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.stage.Stage;

@Tag("ui")
@ExtendWith(ApplicationExtension.class)
class CorpusDashboardPaneTest {

	private CorpusDashboardPane pane;
	private Fixture fixture;

	@Test
	@SuppressWarnings("unchecked")
	void assetNavigationRemainsUnavailableUntilAuthorityIsPublished(FxRobot robot) {
		TableView<ExamCorpusStatus> exams = robot.lookup("#corpus-dashboard-exams").queryAs(TableView.class);
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);
		Button manageAssets = robot.lookup("#corpus-dashboard-manage-exam-assets").queryButton();
		AtomicReference<Exam> routedExam = new AtomicReference<>();
		AtomicReference<ExamBooklet> routedBooklet = new AtomicReference<>();
		robot.interact(() -> {
			pane.setExamAssetsHandler((exam, booklet) -> {
				routedExam.set(exam);
				routedBooklet.set(booklet);
			});
			exams.getSelectionModel().select(fixture.activeExamStatus);
			booklets.getSelectionModel().select(fixture.activePaperStatus);
			pane.setReadOnlyContext(Map.of(), false);
			assertFalse(manageAssets.isDisabled());
			manageAssets.fire();
			assertEquals(fixture.activeExam.getId(), routedExam.get().getId());
			assertEquals(fixture.activePaper.getId(), routedBooklet.get().getId());
			routedExam.set(null);
			routedBooklet.set(null);

			// Retain the visible selection but invalidate its authority.
			pane.restrictUntilAuthorityRefresh();
			assertNotNull(exams.getSelectionModel().getSelectedItem());
			assertTrue(manageAssets.isDisabled());
			manageAssets.fire();
			assertNull(routedExam.get());

			// Direct handler invocation must not bypass the navigation restriction.
			manageAssets.getOnAction().handle(new ActionEvent());
			assertNull(routedExam.get());
			assertNull(routedBooklet.get());

			// Changing selection during refresh must not restore stale authority.
			exams.getSelectionModel().select(fixture.completeExamStatus);
			assertTrue(manageAssets.isDisabled());
			exams.getSelectionModel().select(fixture.activeExamStatus);
			booklets.getSelectionModel().select(fixture.activePaperStatus);
			assertTrue(manageAssets.isDisabled());

			// Publishing the replacement authority restores valid navigation.
			pane.setReadOnlyContext(Map.of(), false);
			assertFalse(manageAssets.isDisabled());
			manageAssets.fire();
			assertEquals(fixture.activeExam.getId(), routedExam.get().getId());
			assertEquals(fixture.activePaper.getId(), routedBooklet.get().getId());
		});
	}

	@Test
	@SuppressWarnings("unchecked")
	void assignDescriptorsRequiresSelectedBookletWithOutstandingClassification(FxRobot robot) {
		Button assign = robot.lookup("#corpus-dashboard-assign-descriptors").queryButton();
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);
		AtomicReference<ExamBooklet> requested = new AtomicReference<>();
		robot.interact(() -> pane.setDescriptorAssignmentHandler(requested::set));

		// An Exam is initially selected, but no booklet has been selected.
		assertTrue(assign.isDisable());

		// Paper 1 is already fully classified.
		robot.interact(() -> booklets.getSelectionModel().select(fixture.paper1Status));
		assertTrue(assign.isDisable());

		// Paper 2 has three Questions without Descriptors.
		robot.interact(() -> booklets.getSelectionModel().select(fixture.paper2Status));
		assertFalse(assign.isDisable());
		robot.interact(assign::fire);
		assertNotNull(requested.get());
		assertEquals(fixture.paper2.getId(), requested.get().getId());

		// Simulate an authoritative refreshed audit snapshot in which
		// the outstanding classification work has been completed.
		BookletCorpusStatus classifiedPaper2 = new BookletCorpusStatus(fixture.paper2,
				fixture.paper2Status.questionPdfAvailable(), fixture.paper2Status.assignedAnswerFile(),
				fixture.paper2Status.encounteredTopLevelQuestionCount(), fixture.paper2Status.questionPartCount(), 0,
				fixture.paper2Status.questionSummary(), fixture.paper2Status.mcqExplanationCoverage(),
				fixture.paper2Status.findings());
		ExamCorpusStatus refreshedExam = new ExamCorpusStatus(fixture.completeExam,
				fixture.completeExamStatus.assetExpectations(), List.of(fixture.paper1Status, classifiedPaper2),
				fixture.completeExamStatus.questionSummary(), fixture.completeExamStatus.mcqExplanationSummary(),
				fixture.completeExamStatus.findings());
		requested.set(null);
		robot.interact(() -> {
			pane.replaceData(List.of(refreshedExam), fixture.questions());
			booklets.getSelectionModel().select(classifiedPaper2);
		});
		assertEquals(0, classifiedPaper2.questionsWithoutDescriptorCount());
		assertTrue(assign.isDisable());

		// Disabled controls must not route further classification work.
		assertNull(requested.get());
		robot.interact(() -> booklets.getSelectionModel().clearSelection());
		assertTrue(assign.isDisable());
	}

	@Test
	@SuppressWarnings("unchecked")
	void assignmentModeDisablesCoordinatorActionsButRetainsCapture(FxRobot robot) {
		Button addExam = robot.lookup("#corpus-dashboard-add-exam").queryButton();
		Button addCurriculum = robot.lookup("#corpus-dashboard-add-curriculum").queryButton();
		Button mapCurriculum = robot.lookup("#corpus-dashboard-map-curriculum").queryButton();
		Button manageAssets = robot.lookup("#corpus-dashboard-manage-exam-assets").queryButton();
		Button lifecycle = robot.lookup("#corpus-dashboard-exam-lifecycle").queryButton();
		Button captureQuestions = robot.lookup("#corpus-dashboard-capture-questions").queryButton();
		TableView<ExamCorpusStatus> exams = robot.lookup("#corpus-dashboard-exams").queryAs(TableView.class);
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);
		AtomicReference<Exam> requestedExam = new AtomicReference<>();
		AtomicReference<ExamBooklet> requestedBooklet = new AtomicReference<>();
		robot.interact(() -> {
			pane.setExamAssetsHandler((exam, booklet) -> {
				requestedExam.set(exam);
				requestedBooklet.set(booklet);
			});
			pane.setAssignmentExamScope(fixture.activeExam.getId());
		});
		assertTrue(addExam.isDisable());
		assertTrue(addCurriculum.isDisable());
		assertTrue(mapCurriculum.isDisable());
		assertTrue(lifecycle.isDisable());

		// Assigned Exam assets remain accessible for inspection.
		assertFalse(manageAssets.isDisable());
		assertEquals("View Exam / Assets", manageAssets.getText());
		robot.interact(() -> booklets.getSelectionModel().select(fixture.activePaperStatus));

		// Legitimate contributor capture remains available from the Dashboard.
		assertFalse(captureQuestions.isDisable());
		robot.interact(manageAssets::fire);
		assertNotNull(requestedExam.get());
		assertNotNull(requestedBooklet.get());
		assertEquals(fixture.activeExam.getId(), requestedExam.get().getId());
		assertEquals(fixture.activePaper.getId(), requestedBooklet.get().getId());

		// Exiting assignment mode restores ordinary coordinator controls.
		// Explicitly select an ACTIVE Exam before checking the management label.
		robot.interact(() -> {
			pane.setAssignmentExamScope(null);
			exams.getSelectionModel().select(fixture.activeExamStatus);
		});
		assertFalse(addExam.isDisable());
		assertFalse(addCurriculum.isDisable());
		assertFalse(mapCurriculum.isDisable());
		assertEquals("Manage Exam / Assets", manageAssets.getText());
	}

	@Test
	@SuppressWarnings("unchecked")
	void assignmentScopeShowsOnlyTheAssignedExamAndQuestionWork(FxRobot robot) {
		TableView<ExamCorpusStatus> exams = robot.lookup("#corpus-dashboard-exams").queryAs(TableView.class);
		TableView<QuestionCorpusWorkItem> work = robot.lookup("#corpus-dashboard-question-work")
				.queryAs(TableView.class);
		assertEquals(2, exams.getItems().size());
		robot.interact(() -> pane.setAssignmentExamScope(fixture.activeExam.getId()));
		assertEquals(1, exams.getItems().size());
		assertEquals(fixture.activeExam.getId(), exams.getItems().getFirst().exam().getId());
		assertEquals(fixture.activeExam.getId(), exams.getSelectionModel().getSelectedItem().exam().getId());
		assertTrue(work.getItems().stream()
				.allMatch(item -> item.question().getExam().getId() == fixture.activeExam.getId()));

		// Ordinary mode recovers the complete Subject scope.
		robot.interact(() -> pane.setAssignmentExamScope(null));
		assertEquals(2, exams.getItems().size());
	}

	@Test
	void bookletActionsSeparateCaptureFromInspectionAndScrollWhenNarrow(FxRobot robot) {
		ScrollPane actions = robot.lookup("#corpus-dashboard-booklet-actions-scroll").queryAs(ScrollPane.class);
		HBox row = (HBox) actions.getContent();
		Button captureQuestions = robot.lookup("#corpus-dashboard-capture-questions").queryButton();
		Button captureAnswers = robot.lookup("#corpus-dashboard-capture-answers").queryButton();
		Button captureMcq = robot.lookup("#corpus-dashboard-capture-mcq-explanations").queryButton();
		Button assign = robot.lookup("#corpus-dashboard-assign-descriptors").queryButton();
		Button inspect = robot.lookup("#corpus-dashboard-inspect-booklet-questions").queryButton();
		Region spacer = robot.lookup("#corpus-dashboard-booklet-action-spacer").queryAs(Region.class);

		// Capture actions precede Inspection in both layout and keyboard order.
		assertEquals(List.of(captureQuestions, captureAnswers, captureMcq, assign, spacer, inspect), row.getChildren());
		assertEquals(Priority.ALWAYS, HBox.getHgrow(spacer));
		assertFalse(spacer.isFocusTraversable());
		assertTrue(actions.isFitToWidth());
		assertEquals(Region.USE_PREF_SIZE, row.getMinWidth(), 0.001);

		// Exercise the row at a width with ample space without depending
		// on the virtual display's physical screen resolution.
		robot.interact(() -> {
			pane.applyCss();
			pane.layout();
			double wideWidth = row.prefWidth(-1) + 100;
			row.resize(wideWidth, row.prefHeight(wideWidth));
			row.layout();
			assertTrue(spacer.getWidth() >= 50, "The spacer should separate Capture and Inspect");
			assertEquals(row.getWidth(), inspect.getBoundsInParent().getMaxX(), 2.0);
			assertTrue(captureMcq.getBoundsInParent().getMaxX() < inspect.getBoundsInParent().getMinX());
		});

		// At narrow widths, preserve access to every action through
		// horizontal scrolling rather than overlapping the buttons.
		robot.interact(() -> pane.getScene().getWindow().setWidth(820));
		WaitForAsyncUtils.waitForFxEvents();
		robot.interact(() -> {
			pane.applyCss();
			pane.layout();
		});
		assertTrue(actions.getViewportBounds().getWidth() > 0);
		assertTrue(row.getLayoutBounds().getWidth() > actions.getViewportBounds().getWidth() + 5,
				"The narrow booklet section should scroll horizontally");
		robot.interact(() -> actions.setHvalue(actions.getHmax()));
		assertEquals(actions.getHmax(), actions.getHvalue(), 0.001);
	}

	@Test
	void bookletInspectionRequiresPersistedQuestions(FxRobot robot) {
		Button inspect = robot.lookup("#corpus-dashboard-inspect-booklet-questions").queryButton();
		Button captureQuestions = robot.lookup("#corpus-dashboard-capture-questions").queryButton();
		@SuppressWarnings("unchecked")
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);
		BookletCorpusStatus emptyBooklet = new BookletCorpusStatus(fixture.activePaper, true, null, 0, 0, 0,
				new QuestionCorpusSummary(0, 0, 0, 0, 0, 0, 0), new McqExplanationCoverage(false, 0, 0),
				EnumSet.noneOf(BookletCorpusFinding.class));
		ExamCorpusStatus emptyExam = new ExamCorpusStatus(fixture.activeExam, new ExamAssetExpectations(1, 1, 0, 0),
				List.of(emptyBooklet), new QuestionCorpusSummary(0, 0, 0, 0, 0, 0, 0),
				new McqExplanationSummary(0, 0, 0), EnumSet.noneOf(ExamCorpusFinding.class));
		robot.interact(() -> {
			pane.replaceData(List.of(emptyExam), List.of());
			booklets.getSelectionModel().selectFirst();
		});

		// The booklet is selected but contains no persisted Questions.
		// New capture remains available; inspection does not.
		assertTrue(inspect.isDisable());
		assertFalse(captureQuestions.isDisable());

		// Inspection becomes available for an ordinary populated booklet.
		robot.interact(() -> {
			pane.replaceData(List.of(fixture.activeExamStatus), fixture.questions());
			booklets.getSelectionModel().selectFirst();
		});
		assertFalse(inspect.isDisable());

		// Removing the booklet selection disables Inspection again.
		robot.interact(() -> booklets.getSelectionModel().clearSelection());
		assertTrue(inspect.isDisable());
	}

	@Test
	@SuppressWarnings("unchecked")
	void bookletReviewCheckboxControlsDerivedExamStatus(FxRobot robot) {
		BookletCorpusStatus readyBooklet = new BookletCorpusStatus(fixture.activePaper, true, null, 10, 10, 0,
				new QuestionCorpusSummary(10, 10, 0, 0, 0, 0, 0), new McqExplanationCoverage(false, 0, 0),
				EnumSet.noneOf(BookletCorpusFinding.class));
		ExamCorpusStatus readyExam = new ExamCorpusStatus(fixture.activeExam, new ExamAssetExpectations(1, 1, 0, 0),
				List.of(readyBooklet), new QuestionCorpusSummary(10, 10, 0, 0, 0, 0, 0),
				new McqExplanationSummary(0, 0, 0), EnumSet.noneOf(ExamCorpusFinding.class));
		AtomicReference<ExamBooklet> requestedBooklet = new AtomicReference<>();
		AtomicReference<Boolean> requestedState = new AtomicReference<>();
		robot.interact(() -> {
			pane.setApplicabilityReviewHandler((booklet, reviewed) -> {
				requestedBooklet.set(booklet);
				requestedState.set(reviewed);
			});
			pane.replaceData(List.of(readyExam), List.of());
		});
		TableView<ExamCorpusStatus> exams = robot.lookup("#corpus-dashboard-exams").queryAs(TableView.class);
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);
		TableColumn<ExamCorpusStatus, String> examReview = exams.getColumns().stream()
				.filter(column -> "Applicability Reviewed".equals(column.getText()))
				.map(column -> (TableColumn<ExamCorpusStatus, String>) column).findFirst().orElseThrow();
		TableColumn<BookletCorpusStatus, Boolean> bookletReview = booklets.getColumns().stream()
				.filter(column -> "Applicability Reviewed".equals(column.getText()))
				.map(column -> (TableColumn<BookletCorpusStatus, Boolean>) column).findFirst().orElseThrow();
		Button lifecycle = robot.lookup("#corpus-dashboard-exam-lifecycle").queryButton();
		assertEquals("—", examReview.getCellData(readyExam));
		assertFalse(bookletReview.getCellData(readyBooklet));
		assertTrue(lifecycle.isDisable());

		// Bring the checkbox column into view before semantic activation.
		robot.interact(() -> booklets.scrollToColumn(bookletReview));
		WaitForAsyncUtils.waitForFxEvents();
		CheckBox checkBox = robot.lookup("#corpus-dashboard-applicability-reviewed-31").queryAs(CheckBox.class);
		assertFalse(checkBox.isDisable());
		robot.interact(checkBox::fire);
		assertEquals(fixture.activePaper.getId(), requestedBooklet.get().getId());
		assertEquals(Boolean.TRUE, requestedState.get());

		// A callback request is not itself persisted state.
		assertTrue(lifecycle.isDisable());

		// Simulate the new authoritative persistence snapshot.
		robot.interact(() -> pane.setApplicabilityReviewState(Set.of(fixture.activePaper.getId())));
		assertEquals("✓", examReview.getCellData(readyExam));
		assertTrue(bookletReview.getCellData(readyBooklet));
		assertFalse(lifecycle.isDisable());
		checkBox = robot.lookup("#corpus-dashboard-applicability-reviewed-31").queryAs(CheckBox.class);
		CheckBox confirmedCheckBox = checkBox;
		robot.interact(confirmedCheckBox::fire);
		assertEquals(Boolean.FALSE, requestedState.get());
		robot.interact(() -> pane.setApplicabilityReviewState(Set.of()));
		assertEquals("—", examReview.getCellData(readyExam));
		assertFalse(bookletReview.getCellData(readyBooklet));
		assertTrue(lifecycle.isDisable());
	}

	@Test
	@SuppressWarnings("unchecked")
	void bookletRowColoursFollowAuditAndReviewState(FxRobot robot) {
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);
		ExamBooklet unknownBooklet = new ExamBooklet(80, fixture.activeExam, "Unknown count",
				new SourceDocument(81, "Chemistry/2024/unknown.pdf"), ExamBookletQuestionFormat.WRITTEN_RESPONSE);
		ExamBooklet readyOne = new ExamBooklet(82, fixture.activeExam, "Ready one",
				new SourceDocument(83, "Chemistry/2024/ready-one.pdf"), ExamBookletQuestionFormat.WRITTEN_RESPONSE, 10);
		ExamBooklet readyTwo = new ExamBooklet(84, fixture.activeExam, "Ready two",
				new SourceDocument(85, "Chemistry/2024/ready-two.pdf"), ExamBookletQuestionFormat.WRITTEN_RESPONSE, 10);
		BookletCorpusStatus unknown = new BookletCorpusStatus(unknownBooklet, true, null, 0, 0, 0,
				new QuestionCorpusSummary(0, 0, 0, 0, 0, 0, 0), new McqExplanationCoverage(false, 0, 0),
				EnumSet.noneOf(BookletCorpusFinding.class));
		BookletCorpusStatus completeOne = new BookletCorpusStatus(readyOne, true, null, 10, 10, 0,
				new QuestionCorpusSummary(10, 10, 0, 0, 0, 0, 0), new McqExplanationCoverage(false, 0, 0),
				EnumSet.noneOf(BookletCorpusFinding.class));
		BookletCorpusStatus completeTwo = new BookletCorpusStatus(readyTwo, true, null, 10, 10, 0,
				new QuestionCorpusSummary(10, 10, 0, 0, 0, 0, 0), new McqExplanationCoverage(false, 0, 0),
				EnumSet.noneOf(BookletCorpusFinding.class));
		ExamCorpusStatus examStatus = ExamCorpusAudit.assess(fixture.activeExam, new ExamAssetExpectations(4, 4, 0, 0),
				List.of(fixture.activePaperStatus, unknown, completeOne, completeTwo));
		robot.interact(() -> {
			pane.replaceData(List.of(examStatus), List.of());
			pane.setApplicabilityReviewState(Set.of());
			pane.setAssignmentExamScope(fixture.activeExam.getId());
			booklets.getSelectionModel().clearSelection();
			pane.applyCss();
			pane.layout();
		});
		int problemIndex = booklets.getItems().indexOf(fixture.activePaperStatus);
		int unknownIndex = booklets.getItems().indexOf(unknown);
		int firstIndex = booklets.getItems().indexOf(completeOne);
		int secondIndex = booklets.getItems().indexOf(completeTwo);
		assertTrue(problemIndex >= 0);
		assertTrue(unknownIndex >= 0);
		assertTrue(firstIndex >= 0);
		assertTrue(secondIndex >= 0);
		robot.interact(() -> {

			// The worker can distinguish outstanding capture from
			// capture that is ready for coordinator review.
			assertWorkflowRowState(booklets, problemIndex, "booklet", "attention");
			assertWorkflowRowState(booklets, unknownIndex, "booklet", "attention");
			assertWorkflowRowState(booklets, firstIndex, "booklet", "pending");
			assertWorkflowRowState(booklets, secondIndex, "booklet", "pending");
			CheckBox review = (CheckBox) booklets
					.lookup("#corpus-dashboard-applicability-reviewed-" + readyOne.getId());
			assertNotNull(review);
			assertTrue(review.isDisabled());
			Color firstColour = (Color) dashboardRowAt(booklets, firstIndex).getBackground().getFills().getFirst()
					.getFill();
			Color secondColour = (Color) dashboardRowAt(booklets, secondIndex).getBackground().getFills().getFirst()
					.getFill();
			assertEquals(Color.web(firstIndex % 2 == 0 ? "#fff8df" : "#fff0c8"), firstColour);
			assertEquals(Color.web(secondIndex % 2 == 0 ? "#fff8df" : "#fff0c8"), secondColour);
			assertFalse(firstColour.equals(secondColour));

			// Ordinary selection must take precedence over yellow.
			booklets.getSelectionModel().select(completeOne);
			booklets.requestFocus();
			pane.applyCss();
			pane.layout();
			Color selectedColour = (Color) dashboardRowAt(booklets, firstIndex).getBackground().getFills().getFirst()
					.getFill();
			assertFalse(firstColour.equals(selectedColour));
			assertTrue(dashboardRowAt(booklets, firstIndex).isSelected());
		});
		BookletCorpusStatus newlyCaptured = new BookletCorpusStatus(fixture.activePaper, true, null, 10, 10, 0,
				new QuestionCorpusSummary(10, 10, 0, 0, 0, 0, 0), new McqExplanationCoverage(false, 0, 0),
				EnumSet.noneOf(BookletCorpusFinding.class));
		ExamCorpusStatus updatedExam = ExamCorpusAudit.assess(fixture.activeExam, new ExamAssetExpectations(4, 4, 0, 0),
				List.of(newlyCaptured, unknown, completeOne, completeTwo));
		robot.interact(() -> {

			// Publish the updated capture audit without reconstructing
			// the Dashboard or requiring the user to reselect a booklet.
			pane.replaceData(List.of(updatedExam), List.of());
			booklets.getSelectionModel().clearSelection();
			pane.applyCss();
			pane.layout();
			assertWorkflowRowState(booklets, booklets.getItems().indexOf(newlyCaptured), "booklet", "pending");

			// A coordinator receiving the same audit snapshot must
			// also see yellow rather than a neutral row.
			pane.setAssignmentExamScope(null);
			pane.setReadOnlyContext(Map.of(), false);
			booklets.getSelectionModel().clearSelection();
			pane.applyCss();
			pane.layout();
			assertWorkflowRowState(booklets, booklets.getItems().indexOf(newlyCaptured), "booklet", "pending");
			CheckBox review = (CheckBox) booklets
					.lookup("#corpus-dashboard-applicability-reviewed-" + readyOne.getId());
			assertNotNull(review);
			assertFalse(review.isDisabled());
		});
		robot.interact(() -> {

			// A recorded review cannot override unknown expectations.
			pane.setApplicabilityReviewState(Set.of(unknownBooklet.getId(), readyOne.getId(), readyTwo.getId()));
			pane.applyCss();
			pane.layout();
			assertWorkflowRowState(booklets, unknownIndex, "booklet", "attention");
			assertWorkflowRowState(booklets, firstIndex, "booklet", "clear");
			assertWorkflowRowState(booklets, secondIndex, "booklet", "clear");
			Color firstColour = (Color) dashboardRowAt(booklets, firstIndex).getBackground().getFills().getFirst()
					.getFill();
			Color secondColour = (Color) dashboardRowAt(booklets, secondIndex).getBackground().getFills().getFirst()
					.getFill();
			assertEquals(Color.web(firstIndex % 2 == 0 ? "#f1f8f1" : "#e5f1e5"), firstColour);
			assertEquals(Color.web(secondIndex % 2 == 0 ? "#f1f8f1" : "#e5f1e5"), secondColour);
			assertFalse(firstColour.equals(secondColour));
		});
		robot.interact(() -> {

			// Revocation restores yellow immediately, rather than
			// leaving an outdated green or neutral row.
			pane.setApplicabilityReviewState(Set.of());
			pane.applyCss();
			pane.layout();
			assertWorkflowRowState(booklets, firstIndex, "booklet", "pending");
			assertWorkflowRowState(booklets, secondIndex, "booklet", "pending");
			assertWorkflowRowState(booklets, unknownIndex, "booklet", "attention");
		});
	}

	@Test
	@SuppressWarnings("unchecked")
	void bookletRowRemainsRedWhileRequiredMcqExplanationsAreMissing(FxRobot robot) {
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);
		BookletCorpusStatus missingExplanations = fixture.paper1Status;
		ExamCorpusStatus incompleteExam = ExamCorpusAudit.assess(fixture.completeExam,
				new ExamAssetExpectations(1, 1, 1, 1), List.of(missingExplanations));
		BookletCorpusStatus capturedExplanations = new BookletCorpusStatus(fixture.paper1, true, fixture.markingGuide,
				20, 20, 0, new QuestionCorpusSummary(20, 20, 0, 0, 0, 0, 0), new McqExplanationCoverage(true, 2, 2),
				EnumSet.noneOf(BookletCorpusFinding.class));
		ExamCorpusStatus updatedExam = ExamCorpusAudit.assess(fixture.completeExam,
				new ExamAssetExpectations(1, 1, 1, 1), List.of(capturedExplanations));
		robot.interact(() -> {
			pane.replaceData(List.of(incompleteExam), List.of());
			pane.setApplicabilityReviewState(Set.of(fixture.paper1.getId()));
			pane.applyCss();
			pane.layout();

			// A stale confirmation and a declared COMPLETE Exam
			// cannot conceal missing required explanation content.
			assertWorkflowRowState(booklets, 0, "booklet", "attention");
			pane.setApplicabilityReviewState(Set.of());
			pane.replaceData(List.of(updatedExam), List.of());
			pane.applyCss();
			pane.layout();
			assertWorkflowRowState(booklets, 0, "booklet", "pending");
			pane.setApplicabilityReviewState(Set.of(fixture.paper1.getId()));
			pane.applyCss();
			pane.layout();
			assertWorkflowRowState(booklets, 0, "booklet", "clear");
		});
	}

	@Test
	@SuppressWarnings("unchecked")
	void bookletTableDistinguishesCountsProblemsAndNotApplicableValues(FxRobot robot) {
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);

		// Found and expected top-level Question counts belong in one column.
		assertTrue(booklets.getColumns().stream()
				.noneMatch(column -> "Expected".equals(column.getText()) || "Found".equals(column.getText())));
		TableColumn<BookletCorpusStatus, String> questions = booklets.getColumns().stream()
				.filter(column -> "Questions".equals(column.getText()))
				.map(column -> (TableColumn<BookletCorpusStatus, String>) column).findFirst().orElseThrow();
		TableColumn<BookletCorpusStatus, String> descriptors = booklets.getColumns().stream()
				.filter(column -> "No descriptor".equals(column.getText()))
				.map(column -> (TableColumn<BookletCorpusStatus, String>) column).findFirst().orElseThrow();
		TableColumn<BookletCorpusStatus, String> explanations = booklets.getColumns().stream()
				.filter(column -> "MCQ explanations".equals(column.getText()))
				.map(column -> (TableColumn<BookletCorpusStatus, String>) column).findFirst().orElseThrow();
		TableColumn<BookletCorpusStatus, String> problems = booklets.getColumns().stream()
				.filter(column -> "Problems".equals(column.getText()))
				.map(column -> (TableColumn<BookletCorpusStatus, String>) column).findFirst().orElseThrow();
		ExamBooklet unknownBooklet = new ExamBooklet(80, fixture.activeExam, "Unknown count",
				new SourceDocument(81, "Chemistry/2024/unknown.pdf"), ExamBookletQuestionFormat.WRITTEN_RESPONSE);
		BookletCorpusStatus unknown = new BookletCorpusStatus(unknownBooklet, true, null, 0, 0, 0,
				new QuestionCorpusSummary(0, 0, 0, 0, 0, 0, 0), new McqExplanationCoverage(false, 0, 0),
				EnumSet.of(BookletCorpusFinding.MISSING_EXPECTED_TOP_LEVEL_QUESTION_COUNT));
		BookletCorpusStatus emptyKnown = new BookletCorpusStatus(fixture.paper2, true, fixture.markingGuide, 0, 0, 0,
				new QuestionCorpusSummary(0, 0, 0, 0, 0, 0, 0), new McqExplanationCoverage(true, 0, 0),
				EnumSet.of(BookletCorpusFinding.EXPECTED_TOP_LEVEL_QUESTION_COUNT_MISMATCH));
		BookletCorpusStatus complete = new BookletCorpusStatus(fixture.activePaper, true, null, 10, 10, 0,
				new QuestionCorpusSummary(10, 10, 0, 0, 0, 0, 0), new McqExplanationCoverage(false, 0, 0),
				EnumSet.noneOf(BookletCorpusFinding.class));

		// Zero captured and an unknown expectation are different states.
		assertEquals("0 / ?", questions.getCellData(unknown));
		assertEquals("0 / 30", questions.getCellData(emptyKnown));
		assertEquals("10 / 10", questions.getCellData(complete));
		assertEquals("29 / 30", questions.getCellData(fixture.paper2Status));

		// No Questions means descriptor coverage is not yet applicable.
		assertEquals("—", descriptors.getCellData(unknown));
		assertEquals("—", descriptors.getCellData(emptyKnown));
		assertEquals("0", descriptors.getCellData(complete));
		assertEquals("3", descriptors.getCellData(fixture.paper2Status));

		// Written-response booklets have no MCQ explanation requirement.
		assertEquals("—", explanations.getCellData(emptyKnown));
		assertEquals("—", explanations.getCellData(fixture.paper2Status));

		// A booklet with MCQs and required explanations retains coverage.
		assertEquals("1 / 2", explanations.getCellData(fixture.paper1Status));

		// Problems incorporates audit findings, not only incomplete Questions.
		assertEquals("Yes", problems.getCellData(unknown));
		assertEquals("Yes", problems.getCellData(emptyKnown));
		assertEquals("Yes", problems.getCellData(fixture.paper2Status));
		assertEquals("—", problems.getCellData(complete));
	}

	@Test
	@SuppressWarnings("unchecked")
	void bookletTableReportsQuestionsWithoutDescriptorClassification(FxRobot robot) {
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);
		TableColumn<BookletCorpusStatus, String> noDescriptorColumn = booklets.getColumns().stream()
				.filter(column -> "No descriptor".equals(column.getText()))
				.map(column -> (TableColumn<BookletCorpusStatus, String>) column).findFirst().orElseThrow();

		// A genuine zero means that captured Questions are classified.
		// A non-zero value identifies outstanding descriptor classification.
		assertEquals("0", noDescriptorColumn.getCellData(fixture.paper1Status));
		assertEquals("3", noDescriptorColumn.getCellData(fixture.paper2Status));
	}

	@Test
	@SuppressWarnings("unchecked")
	void captureQuestionsAtExpectedCountStartsCaptureWithoutPrematureWarning(FxRobot robot) {
		AtomicReference<ExamBooklet> routedBooklet = new AtomicReference<>();
		BookletCorpusStatus atExpectedCount = new BookletCorpusStatus(fixture.activePaper, true, null, 10, 10, 0,
				new QuestionCorpusSummary(10, 10, 0, 0, 0, 0, 0), new McqExplanationCoverage(false, 0, 0),
				EnumSet.noneOf(BookletCorpusFinding.class));
		robot.interact(() -> pane.setNewQuestionCaptureHandler(routedBooklet::set));
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);
		Button captureQuestions = robot.lookup("#corpus-dashboard-capture-questions").queryButton();
		robot.interact(() -> {
			booklets.getItems().setAll(atExpectedCount);
			booklets.getSelectionModel().select(atExpectedCount);
		});
		assertFalse(captureQuestions.isDisable());

		// Expected-count confirmation now occurs after the proposed new Question
		// code is known, not when entering the selected booklet.
		robot.interact(captureQuestions::fire);
		assertNotNull(routedBooklet.get());
		assertEquals(fixture.activePaper.getId(), routedBooklet.get().getId());
		assertTrue(robot.lookup("#corpus-dashboard-capture-count-confirmation").tryQuery().isEmpty());
	}

	@Test
	@SuppressWarnings("unchecked")
	void captureQuestionsCompletesExistingQuestionWorkBeforeOfferingNewQuestion(FxRobot robot) {
		AtomicReference<Question> generalCorrection = new AtomicReference<>();
		AtomicReference<Question> bookletCorrection = new AtomicReference<>();
		AtomicReference<ExamBooklet> routedNewBooklet = new AtomicReference<>();
		BookletCorpusStatus atExpectedWithExistingWork = new BookletCorpusStatus(fixture.paper2, true,
				fixture.markingGuide, 30, 34, fixture.paper2Status.questionsWithoutDescriptorCount(),
				fixture.paper2Status.questionSummary(), fixture.paper2Status.mcqExplanationCoverage(),
				EnumSet.noneOf(BookletCorpusFinding.class));
		robot.interact(() -> {
			pane.setNewQuestionCaptureHandler(routedNewBooklet::set);
			pane.setQuestionCorrectionHandler(generalCorrection::set);
			pane.setBookletQuestionCorrectionHandler(bookletCorrection::set);
		});
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);
		Button captureQuestions = robot.lookup("#corpus-dashboard-capture-questions").queryButton();
		robot.interact(() -> {
			booklets.getItems().setAll(atExpectedWithExistingWork);
			booklets.getSelectionModel().select(atExpectedWithExistingWork);
		});
		assertFalse(captureQuestions.isDisable());
		robot.interact(captureQuestions::fire);

		// The booklet-specific route owns this action.
		assertNotNull(bookletCorrection.get());
		assertEquals("Q7", bookletCorrection.get().getQuestionCode());
		assertEquals(fixture.paper2.getId(), bookletCorrection.get().getBooklet().getId());

		// General correction must not receive booklet-entry work.
		assertNull(generalCorrection.get());

		// Existing incomplete work must not create another Question.
		assertNull(routedNewBooklet.get());

		// Completing an existing Question must not warn about
		// increasing the top-level Question count.
		assertTrue(robot.lookup("#corpus-dashboard-capture-count-confirmation").tryQuery().isEmpty());
	}

	@Test
	@SuppressWarnings("unchecked")
	void clearRestoresFullHierarchyAfterSummaryDrillDown(FxRobot robot) {
		TableView<ExamCorpusStatus> exams = robot.lookup("#corpus-dashboard-exams").queryAs(TableView.class);
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);
		TableView<QuestionCorpusWorkItem> questions = robot.lookup("#corpus-dashboard-question-work")
				.queryAs(TableView.class);
		ComboBox<QuestionCorpusCompletionFilter> questionView = robot.lookup("#corpus-dashboard-question-view")
				.queryAs(ComboBox.class);
		Button missingAnswers = robot.lookup("#corpus-dashboard-summary-missing-answer").queryButton();
		Button clear = robot.lookup("#corpus-dashboard-clear-filters").queryButton();

		// Missing Answers deliberately narrows all three Dashboard hierarchy levels.
		robot.interact(missingAnswers::fire);
		assertEquals(1, exams.getItems().size());

		// A headline drill-down has Subject scope until an Exam is
		// deliberately selected. No single Exam owns the displayed work.
		assertNull(exams.getSelectionModel().getSelectedItem());
		assertTrue(booklets.getItems().isEmpty());
		assertEquals(2, questions.getItems().size());

		// Clear means remove every Dashboard-local restriction, not merely the
		// Provider/Year/Exam-state controls.
		robot.interact(clear::fire);
		assertEquals(2, exams.getItems().size());
		assertEquals(2, booklets.getItems().size());
		assertEquals(4, questions.getItems().size());
		assertEquals(QuestionCorpusCompletionFilter.ALL, questionView.getValue());
	}

	@Test
	@SuppressWarnings("unchecked")
	void completedExamCannotChangeApplicabilityOrIssueAssignment(FxRobot robot) {
		BookletCorpusStatus readyBooklet = new BookletCorpusStatus(fixture.paper1, true, fixture.markingGuide, 20, 20,
				0, new QuestionCorpusSummary(20, 20, 0, 0, 0, 0, 0), new McqExplanationCoverage(true, 20, 20),
				EnumSet.noneOf(BookletCorpusFinding.class));
		ExamCorpusStatus completedStatus = new ExamCorpusStatus(fixture.completeExam,
				new ExamAssetExpectations(1, 1, 1, 1), List.of(readyBooklet),
				new QuestionCorpusSummary(20, 20, 0, 0, 0, 0, 0), new McqExplanationSummary(1, 20, 20),
				EnumSet.noneOf(ExamCorpusFinding.class));
		AtomicReference<Boolean> requestedReview = new AtomicReference<>();
		AtomicReference<Exam> requestedAssignment = new AtomicReference<>();
		robot.interact(() -> {
			pane.setApplicabilityReviewHandler((_, reviewed) -> requestedReview.set(reviewed));
			pane.setCreateContributorAssignmentHandler(requestedAssignment::set);
			pane.replaceData(List.of(completedStatus), List.of());
			pane.setApplicabilityReviewState(Set.of(fixture.paper1.getId()));
		});
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);
		TableColumn<BookletCorpusStatus, Boolean> reviewedColumn = booklets.getColumns().stream()
				.filter(column -> "Applicability Reviewed".equals(column.getText()))
				.map(column -> (TableColumn<BookletCorpusStatus, Boolean>) column).findFirst().orElseThrow();
		robot.interact(() -> booklets.scrollToColumn(reviewedColumn));
		WaitForAsyncUtils.waitForFxEvents();
		CheckBox review = robot.lookup("#corpus-dashboard-applicability-reviewed-20").queryAs(CheckBox.class);
		Button issue = robot.lookup("#corpus-dashboard-create-contributor-assignment").queryButton();
		Button lifecycle = robot.lookup("#corpus-dashboard-exam-lifecycle").queryButton();
		assertTrue(review.isSelected());
		assertTrue(review.isDisabled());
		assertTrue(issue.isDisabled());
		assertFalse(lifecycle.isDisabled());
		assertEquals("Mark Active", lifecycle.getText());
		robot.interact(review::fire);
		robot.interact(issue::fire);
		assertNull(requestedReview.get());
		assertNull(requestedAssignment.get());

		// A missing confirmation is also locked while COMPLETE.
		robot.interact(() -> pane.setApplicabilityReviewState(Set.of()));
		CheckBox unreviewed = robot.lookup("#corpus-dashboard-applicability-reviewed-20").queryAs(CheckBox.class);
		assertFalse(unreviewed.isSelected());
		assertTrue(unreviewed.isDisabled());
	}

	@Test
	@SuppressWarnings("unchecked")
	void contributorCanCaptureMissingAnswersWithoutChangingIssuedQuestions(FxRobot robot) {
		Question baseline = fixture.question(910, fixture.activePaper, "Q9", QuestionResponseType.WRITTEN_RESPONSE,
				true, false);
		Question worker = fixture.question(911, fixture.activePaper, "Q10", QuestionResponseType.WRITTEN_RESPONSE, true,
				false);
		AtomicReference<Question> routed = new AtomicReference<>();
		Button captureAnswers = robot.lookup("#corpus-dashboard-capture-answers").queryButton();
		Button completeAnswer = robot.lookup("#corpus-dashboard-complete-answer").queryButton();
		Button completeQuestion = robot.lookup("#corpus-dashboard-complete-question").queryButton();
		Button assignDescriptors = robot.lookup("#corpus-dashboard-assign-descriptors").queryButton();
		Button inspect = robot.lookup("#corpus-dashboard-inspect-exam-questions").queryButton();
		TableView<ExamCorpusStatus> exams = robot.lookup("#corpus-dashboard-exams").queryAs(TableView.class);
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);
		TableView<QuestionCorpusWorkItem> work = robot.lookup("#corpus-dashboard-question-work")
				.queryAs(TableView.class);
		robot.interact(() -> {
			pane.setAnswerCaptureHandler(routed::set);
			pane.replaceData(List.of(fixture.activeExamStatus), List.of(baseline));
			pane.setAssignmentExamScope(fixture.activeExam.getId());
			pane.setContributorBaselineQuestionIds(Set.of(baseline.getId()));
			pane.setContributorBaselineAnswerIds(Set.of());
			exams.getSelectionModel().clearAndSelect(0);
		});
		robot.interact(() -> booklets.getSelectionModel().clearAndSelect(0));
		robot.interact(() -> {
			assertEquals(1, work.getItems().size());
			assertEquals(baseline.getId(), work.getItems().getFirst().question().getId());
			work.getSelectionModel().clearAndSelect(0);
		});
		robot.interact(() -> {
			assertEquals(1, work.getSelectionModel().getSelectedItems().size());
			assertFalse(captureAnswers.isDisabled(),
					"Booklet Answer capture must permit an issued Question " + "without an Answer");
			assertFalse(completeAnswer.isDisabled(),
					"Selected Answer capture must permit an issued Question " + "without an Answer");
			assertTrue(completeQuestion.isDisabled(), "Issued Question content must remain protected");
			assertTrue(assignDescriptors.isDisabled(), "Bulk Descriptor assignment must remain unavailable");
			assertFalse(inspect.isDisabled(), "Exam inspection must remain available");
		});
		robot.interact(captureAnswers::fire);
		assertNotNull(routed.get());
		assertEquals(baseline.getId(), routed.get().getId());
		routed.set(null);
		robot.interact(completeAnswer::fire);
		assertNotNull(routed.get());
		assertEquals(baseline.getId(), routed.get().getId());

		// Introduce another unanswered Question and verify source ordering.
		robot.interact(() -> {
			pane.replaceData(List.of(fixture.activeExamStatus), List.of(worker, baseline));
			exams.getSelectionModel().clearAndSelect(0);
		});
		robot.interact(() -> booklets.getSelectionModel().clearAndSelect(0));
		routed.set(null);
		robot.interact(captureAnswers::fire);
		assertNotNull(routed.get());
		assertEquals(baseline.getId(), routed.get().getId(),
				"Answer capture must start with the first source-ordered " + "Question regardless of repository order");

		// An existing issued Answer must remain protected, even when
		// its written-response content is incomplete.
		robot.interact(() -> {
			baseline.setAnswer(new Answer(912, "Issued answer", List.of()));
			pane.setContributorBaselineAnswerIds(Set.of(912L));
			pane.replaceData(List.of(fixture.activeExamStatus), List.of(baseline, worker));
			exams.getSelectionModel().clearAndSelect(0);
		});
		robot.interact(() -> booklets.getSelectionModel().clearAndSelect(0));
		robot.interact(() -> {
			QuestionCorpusWorkItem baselineItem = work.getItems().stream()
					.filter(item -> item.question().getId() == baseline.getId()).findFirst().orElseThrow();
			work.getSelectionModel().clearAndSelect(work.getItems().indexOf(baselineItem));
		});
		robot.interact(() -> {
			assertTrue(completeAnswer.isDisabled(), "An existing issued Answer must remain protected");
			assertFalse(captureAnswers.isDisabled(), "Contributor-owned unanswered Questions remain eligible");
		});
		routed.set(null);
		robot.interact(captureAnswers::fire);
		assertNotNull(routed.get());
		assertEquals(worker.getId(), routed.get().getId());
		robot.interact(() -> {
			QuestionCorpusWorkItem workerItem = work.getItems().stream()
					.filter(item -> item.question().getId() == worker.getId()).findFirst().orElseThrow();
			work.getSelectionModel().clearAndSelect(work.getItems().indexOf(workerItem));
		});
		robot.interact(() -> {
			assertEquals(1, work.getSelectionModel().getSelectedItems().size());
			assertFalse(completeAnswer.isDisabled(),
					"Selected contributor-owned Question must permit " + "Answer capture");
		});
		routed.set(null);
		robot.interact(completeAnswer::fire);
		assertNotNull(routed.get());
		assertEquals(worker.getId(), routed.get().getId());
	}

	@Test
	@SuppressWarnings("unchecked")
	void coordinatorCanIssueOnlyFromSelectedExam(FxRobot robot) {
		Button createAssignment = robot.lookup("#corpus-dashboard-create-contributor-assignment").queryButton();
		TableView<ExamCorpusStatus> exams = robot.lookup("#corpus-dashboard-exams").queryAs(TableView.class);
		AtomicReference<Exam> requested = new AtomicReference<>();
		robot.interact(() -> pane.setCreateContributorAssignmentHandler(requested::set));

		// The initially selected fixture Exam is COMPLETE.
		assertTrue(createAssignment.isDisabled());

		// Issuance uses the actual selected Exam identity.
		robot.interact(() -> exams.getSelectionModel().select(fixture.activeExamStatus));
		assertFalse(createAssignment.isDisabled());
		robot.interact(createAssignment::fire);
		assertEquals(fixture.activeExam.getId(), requested.get().getId());
		requested.set(null);

		// No Exam selected means no issuance.
		robot.interact(() -> exams.getSelectionModel().clearSelection());
		assertTrue(createAssignment.isDisabled());
		robot.interact(createAssignment::fire);
		assertNull(requested.get());

		// An active contributor assignment cannot issue
		// another coordinator assignment.
		robot.interact(() -> pane.setAssignmentExamScope(fixture.activeExam.getId()));
		assertTrue(createAssignment.isDisabled());
		robot.interact(createAssignment::fire);
		assertNull(requested.get());
	}

	@Test
	void curriculumMappingReviewIsSeparateFromCorpusCompleteness(FxRobot robot) {
		Label mappingReview = robot.lookup("#corpus-dashboard-mapping-review").queryAs(Label.class);
		Button needsAttention = robot.lookup("#corpus-dashboard-summary-attention").queryButton();

		// Mapping review reports the historical-to-current syllabus pair and its own
		// unresolved work.
		assertTrue(mappingReview.getText().contains("2019 \u2192 2025"));
		assertTrue(mappingReview.getText().contains("11/15 resolved"));
		assertTrue(mappingReview.getText().contains("4 remaining"));
		assertTrue(mappingReview.getText().contains("3 unreviewed"));
		assertTrue(mappingReview.getText().contains("1 inconsistent"));

		// Four outstanding mapping reviews must not become four additional incomplete
		// Questions.
		assertEquals("3 Need attention", needsAttention.getText());
	}

	@Test
	void curriculumSectionPlacesMappingReviewBesideActions(FxRobot robot) {
		HBox actionsRow = robot.lookup("#corpus-dashboard-curriculum-actions-row").queryAs(HBox.class);
		Button addCurriculum = robot.lookup("#corpus-dashboard-add-curriculum").queryButton();
		Button mapCurriculum = robot.lookup("#corpus-dashboard-map-curriculum").queryButton();
		Label mappingReviewLabel = robot.lookup("#corpus-dashboard-mapping-review-label").queryAs(Label.class);
		Label mappingSummary = robot.lookup("#corpus-dashboard-mapping-review").queryAs(Label.class);
		robot.interact(() -> {

			// The existing controls retain their horizontal order.
			assertEquals(List.of(addCurriculum, mapCurriculum, mappingReviewLabel, mappingSummary),
					actionsRow.getChildren());
			assertEquals("Mapping review", mappingReviewLabel.getText());
			assertEquals(Pos.CENTER_LEFT, actionsRow.getAlignment());
			assertEquals(Priority.ALWAYS, HBox.getHgrow(mappingSummary));

			// Prevent a long summary from increasing the header height,
			// while retaining its complete text for inspection.
			assertFalse(mappingSummary.isWrapText());
			assertNotNull(mappingSummary.getTooltip());
			assertEquals(mappingSummary.getText(), mappingSummary.getTooltip().getText());
			assertEquals(mappingSummary.getText(), mappingSummary.getAccessibleText());
			assertTrue(mappingSummary.getText().contains("11/15 resolved"));
			assertTrue(addCurriculum.isVisible());
			assertTrue(mapCurriculum.isVisible());
			assertTrue(mappingReviewLabel.isVisible());
			assertTrue(mappingSummary.isVisible());
		});
	}

	@Test
	void curriculumSectionRoutesAuthoringAndMappingActions(FxRobot robot) {
		AtomicReference<Boolean> addCalled = new AtomicReference<>(Boolean.FALSE);
		AtomicReference<Boolean> mapCalled = new AtomicReference<>(Boolean.FALSE);
		robot.interact(() -> {
			pane.setAddCurriculumHandler(() -> addCalled.set(Boolean.TRUE));
			pane.setMapCurriculumHandler(() -> mapCalled.set(Boolean.TRUE));
		});
		Button addCurriculum = robot.lookup("#corpus-dashboard-add-curriculum").queryButton();
		Button mapCurriculum = robot.lookup("#corpus-dashboard-map-curriculum").queryButton();
		assertFalse(addCurriculum.isDisable());
		assertFalse(mapCurriculum.isDisable());
		assertEquals(addCurriculum.getParent(), mapCurriculum.getParent());
		robot.interact(addCurriculum::fire);
		robot.interact(mapCurriculum::fire);

		// Dashboard controls delegate to the existing application-owned workflows.
		assertTrue(addCalled.get().booleanValue());
		assertTrue(mapCalled.get().booleanValue());
	}

	@Test
	void dashboardExamAndBookletDividerCanResizeAndFollowWindow(FxRobot robot) throws TimeoutException {
		SplitPane hierarchy = robot.lookup("#corpus-dashboard-hierarchy-row").queryAs(SplitPane.class);
		Node examsSection = robot.lookup("#corpus-dashboard-exams-section").query();
		Node bookletsSection = robot.lookup("#corpus-dashboard-booklets-section").query();
		AtomicReference<double[]> widths = new AtomicReference<>();

		// Use enough horizontal space for a meaningful divider movement
		// without either section encountering its minimum width.
		robot.interact(() -> pane.getScene().getWindow().setWidth(1200));
		WaitForAsyncUtils.waitFor(Constants.TIMEOUT, TimeUnit.SECONDS, () -> {
			robot.interact(() -> {
				pane.applyCss();
				pane.layout();
				widths.set(new double[] { hierarchy.getWidth(), examsSection.getBoundsInParent().getWidth(),
						bookletsSection.getBoundsInParent().getWidth() });
			});
			return widths.get()[0] > 1100 && widths.get()[1] >= 339 && widths.get()[2] >= 359;
		});
		double[] initial = widths.get();
		assertEquals(0.5, hierarchy.getDividerPositions()[0], 0.05);
		assertTrue(Math.abs(initial[1] - initial[2]) < 30.0);

		// Relocate the divider while respecting the minimum booklet width.
		robot.interact(() -> hierarchy.setDividerPositions(0.60));
		try {
			WaitForAsyncUtils.waitFor(Constants.TIMEOUT, TimeUnit.SECONDS, () -> {
				robot.interact(() -> {
					hierarchy.requestLayout();
					pane.layout();
					widths.set(new double[] { hierarchy.getWidth(), examsSection.getBoundsInParent().getWidth(),
							bookletsSection.getBoundsInParent().getWidth() });
				});
				return widths.get()[1] > initial[1] + 30 && widths.get()[2] < initial[2] - 30;
			});
		} catch (TimeoutException failure) {
			double[] measured = widths.get();
			throw new AssertionError("Divider did not reallocate panel widths. " + "Initial: exams=" + initial[1]
					+ ", booklets=" + initial[2] + "; measured: hierarchy=" + measured[0] + ", exams=" + measured[1]
					+ ", booklets=" + measured[2], failure);
		}
		double[] adjusted = widths.get();

		// Verify that shrinking the window reallocates the existing sections,
		// without violating their minimum width constraints.
		robot.interact(() -> pane.getScene().getWindow().setWidth(940));
		WaitForAsyncUtils.waitFor(Constants.TIMEOUT, TimeUnit.SECONDS, () -> {
			robot.interact(() -> {
				pane.applyCss();
				pane.layout();
				widths.set(new double[] { hierarchy.getWidth(), examsSection.getBoundsInParent().getWidth(),
						bookletsSection.getBoundsInParent().getWidth() });
			});
			return widths.get()[0] < adjusted[0] - 150 && widths.get()[1] < adjusted[1] - 25;
		});
		double[] narrower = widths.get();
		assertTrue(narrower[1] < adjusted[1] - 25);
		assertTrue(narrower[1] >= 339.0);
		assertTrue(narrower[2] >= 359.0);
	}

	@Test
	void dashboardLabelsRemainReadableAfterDividerResize(FxRobot robot) {
		ScrollPane filters = robot.lookup("#corpus-dashboard-exam-filters-scroll").queryAs(ScrollPane.class);
		SplitPane workSplit = robot.lookup("#corpus-dashboard-work-split").queryAs(SplitPane.class);
		HBox filterRow = (HBox) filters.getContent();
		Label provider = (Label) filterRow.getChildren().get(0);
		Label year = (Label) filterRow.getChildren().get(2);
		Label examState = (Label) filterRow.getChildren().get(4);
		Label selectedSummary = robot.lookup("#corpus-dashboard-selected-exam-counts").queryAs(Label.class);
		robot.interact(() -> {
			pane.getScene().getWindow().setWidth(820);
			workSplit.setDividerPositions(0.65);
		});
		WaitForAsyncUtils.waitForFxEvents();
		robot.interact(() -> {
			pane.applyCss();
			pane.layout();
			for (Label label : List.of(provider, year, examState, selectedSummary)) {
				assertTrue(label.getTextFill() instanceof Color, label.getText());
				Color colour = (Color) label.getTextFill();
				assertTrue(colour.getBrightness() < 0.65, label.getText() + " has unreadable text: " + colour);
			}
		});
	}

	@Test
	void dashboardPlacesCurriculumAboveAdjustableWorkSplit(FxRobot robot) {
		HBox curriculumHeader = robot.lookup("#corpus-dashboard-curriculum-header").queryAs(HBox.class);
		Node curriculumSection = robot.lookup("#corpus-dashboard-curriculum-section").query();
		Node legend = robot.lookup("#corpus-dashboard-status-legend").query();
		Node summaryRow = robot.lookup("#corpus-dashboard-summary-row").query();
		ScrollPane summaryScroll = robot.lookup("#corpus-dashboard-summary-scroll").queryAs(ScrollPane.class);
		SplitPane hierarchyRow = robot.lookup("#corpus-dashboard-hierarchy-row").queryAs(SplitPane.class);
		Node examsSection = robot.lookup("#corpus-dashboard-exams-section").query();
		Node bookletsSection = robot.lookup("#corpus-dashboard-booklets-section").query();
		Node questionSection = robot.lookup("#corpus-dashboard-question-work-section").query();
		SplitPane workSplit = robot.lookup("#corpus-dashboard-work-split").queryAs(SplitPane.class);
		robot.interact(() -> {

			// Curriculum and its legend occupy one horizontal header.
			assertEquals(List.of(curriculumSection, legend), curriculumHeader.getChildren());
			assertEquals(summaryRow, summaryScroll.getContent());
			assertTrue(pane.getChildren().indexOf(curriculumHeader) < pane.getChildren().indexOf(summaryScroll));
			assertTrue(pane.getChildren().indexOf(summaryScroll) < pane.getChildren().indexOf(workSplit));
			assertEquals(Orientation.HORIZONTAL, hierarchyRow.getOrientation());
			assertEquals(2, hierarchyRow.getItems().size());
			assertEquals(examsSection, hierarchyRow.getItems().get(0));
			assertEquals(bookletsSection, hierarchyRow.getItems().get(1));
			assertEquals(1, hierarchyRow.getDividers().size());
			assertEquals(Orientation.VERTICAL, workSplit.getOrientation());
			assertEquals(2, workSplit.getItems().size());
			assertEquals(hierarchyRow, workSplit.getItems().get(0));
			assertEquals(questionSection, workSplit.getItems().get(1));
			assertEquals(1, workSplit.getDividers().size());
			assertEquals(Priority.ALWAYS, VBox.getVgrow(workSplit));
		});
	}

	@Test
	void dashboardTableDataIsCentred(FxRobot robot) {
		TableView<?> exams = robot.lookup("#corpus-dashboard-exams").queryAs(TableView.class);
		TableView<?> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);
		TableView<?> questionWork = robot.lookup("#corpus-dashboard-question-work").queryAs(TableView.class);

		// Every Dashboard data column uses the same centred presentation. The test
		// checks the cell factory directly so it does not depend on viewport size,
		// scrolling or CSS timing.
		assertCentredColumns(exams);
		assertCentredColumns(booklets);
		assertCentredColumns(questionWork);
	}

	@Test
	void dashboardUsesTitledSectionsAndSingleQuestionActionRow(FxRobot robot) {
		Node examsSection = robot.lookup("#corpus-dashboard-exams-section").query();
		Node bookletsSection = robot.lookup("#corpus-dashboard-booklets-section").query();
		Node questionSection = robot.lookup("#corpus-dashboard-question-work-section").query();
		Node curriculumSection = robot.lookup("#corpus-dashboard-curriculum-section").query();
		Button completeQuestion = robot.lookup("#corpus-dashboard-complete-question").queryButton();
		Button completeAnswer = robot.lookup("#corpus-dashboard-complete-answer").queryButton();
		Button selectUnknown = robot.lookup("#corpus-dashboard-select-all-unknown").queryButton();
		Button multipleChoice = robot.lookup("#corpus-dashboard-set-multiple-choice").queryButton();
		Button writtenResponse = robot.lookup("#corpus-dashboard-set-written-response").queryButton();

		// Major Dashboard responsibilities remain visually separated even though Exam
		// and booklet structure now share one horizontal hierarchy row.
		assertNotNull(examsSection);
		assertNotNull(bookletsSection);
		assertNotNull(questionSection);
		assertNotNull(curriculumSection);

		// Manual persistence refresh has been replaced by automatic refresh on Subject
		// change and return from Dashboard-owned workflows.
		assertTrue(robot.lookup("#corpus-dashboard-refresh").tryQuery().isEmpty());

		// All selected-Question correction and response-type actions occupy one compact
		// action row beneath the Question Work table.
		assertEquals(completeQuestion.getParent(), completeAnswer.getParent());
		assertEquals(completeQuestion.getParent(), selectUnknown.getParent());
		assertEquals(completeQuestion.getParent(), multipleChoice.getParent());
		assertEquals(completeQuestion.getParent(), writtenResponse.getParent());
	}

	@Test
	@SuppressWarnings("unchecked")
	void displaysApprovedExamAndBookletHierarchy(FxRobot robot) {
		TableView<ExamCorpusStatus> exams = robot.lookup("#corpus-dashboard-exams").queryAs(TableView.class);
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);
		Label selectedCounts = robot.lookup("#corpus-dashboard-selected-exam-counts").queryAs(Label.class);
		Label selectedBooklet = robot.lookup("#corpus-dashboard-selected-booklet").queryAs(Label.class);
		assertEquals(2, exams.getItems().size());
		assertEquals("Question Booklets", exams.getColumns().get(4).getText());
		assertEquals("Answer Booklets", exams.getColumns().get(5).getText());
		assertEquals("Question PDF", booklets.getColumns().get(2).getText());
		assertEquals(fixture.completeExamStatus, exams.getSelectionModel().getSelectedItem());

		// Exam identity and lifecycle are communicated by the
		// selected table row, not duplicated beneath the table.
		assertEquals("COMPLETE", exams.getColumns().get(3).getCellData(fixture.completeExamStatus));
		assertTrue(robot.lookup("#corpus-dashboard-selected-exam").tryQuery().isEmpty());
		assertTrue(robot.lookup("#corpus-dashboard-selected-exam-state").tryQuery().isEmpty());
		assertFalse(selectedCounts.getText().contains("Question booklets:"));
		assertFalse(selectedCounts.getText().contains("Answer booklets:"));
		assertTrue(selectedCounts.getText().contains("Questions: 54"));
		assertTrue(selectedCounts.getText().contains("Need work: 4"));
		assertEquals(2, booklets.getItems().size());
		assertNull(booklets.getSelectionModel().getSelectedItem());
		assertEquals("Selected booklet: QCAA 2025 — External Assessment — All booklets", selectedBooklet.getText());
	}

	@Test
	void emptyExamControlsRetainTheirScrollableContainer(FxRobot robot) {
		ScrollPane emptyExamScroll = robot.lookup("#corpus-dashboard-empty-exam-scroll").queryAs(ScrollPane.class);
		Button addExam = robot.lookup("#corpus-dashboard-add-exam").queryButton();

		// Start from the ordinary populated-Exam state.
		assertFalse(emptyExamScroll.isManaged());
		robot.interact(() -> pane.replaceData(List.of(), List.of(), List.of(), true, -1L));
		WaitForAsyncUtils.waitForFxEvents();

		// Empty-Exam onboarding retains only ordinary Exam creation. Legacy intake now
		// belongs to the Exam/Assets EXAM controls.
		assertTrue(emptyExamScroll.isVisible());
		assertTrue(emptyExamScroll.isManaged());
		assertEquals("corpus-dashboard-exam-empty-state", emptyExamScroll.getContent().getId());
		assertEquals(emptyExamScroll.getContent(), addExam.getParent());
		assertTrue(robot.lookup("#corpus-dashboard-import-legacy-questions").tryQuery().isEmpty());

		// Returning to a populated Exam must remove the empty-state container
		// rather than leaving a blank scroll area.
		robot.interact(() -> pane.replaceData(List.of(fixture.completeExamStatus, fixture.activeExamStatus),
				fixture.questions()));
		WaitForAsyncUtils.waitForFxEvents();
		assertFalse(emptyExamScroll.isVisible());
		assertFalse(emptyExamScroll.isManaged());
	}

	@Test
	@SuppressWarnings("unchecked")
	void emptyExamRemainsVisibleUnderMatchingFilters(FxRobot robot) {
		ExamCorpusStatus emptyExam = new ExamCorpusStatus(fixture.activeExam,
				new ExamAssetExpectations(null, 0, null, 0), List.of(), new QuestionCorpusSummary(0, 0, 0, 0, 0, 0, 0),
				new McqExplanationSummary(0, 0, 0), EnumSet.noneOf(ExamCorpusFinding.class));
		TableView<ExamCorpusStatus> exams = robot.lookup("#corpus-dashboard-exams").queryAs(TableView.class);
		ComboBox<Integer> years = robot.lookup("#corpus-dashboard-filter-year").queryAs(ComboBox.class);
		ComboBox<ExamCaptureState> states = robot.lookup("#corpus-dashboard-filter-exam-state").queryAs(ComboBox.class);
		Button clear = robot.lookup("#corpus-dashboard-clear-filters").queryButton();

		// Publish an empty Exam independently of any Question.
		robot.interact(() -> pane.replaceData(List.of(emptyExam), List.of()));
		assertEquals(1, exams.getItems().size());
		assertEquals(fixture.activeExam.getId(), exams.getItems().getFirst().exam().getId());

		// Matching lifecycle state must preserve the row.
		robot.interact(() -> states.setValue(ExamCaptureState.ACTIVE));
		assertEquals(1, exams.getItems().size());

		// A deliberately non-matching lifecycle filter excludes it.
		robot.interact(() -> states.setValue(ExamCaptureState.COMPLETE));
		assertTrue(exams.getItems().isEmpty());

		// Clear restores the structural Exam even though there
		// are still no Question or booklet records.
		robot.interact(clear::fire);
		assertEquals(1, exams.getItems().size());
		assertEquals(fixture.activeExam.getId(), exams.getItems().getFirst().exam().getId());

		// A matching year must also preserve visibility.
		robot.interact(() -> years.setValue(fixture.activeExam.getYear()));
		assertEquals(1, exams.getItems().size());
		assertEquals(0, exams.getItems().getFirst().questionSummary().totalQuestions());
	}

	@Test
	void emptySubjectCorpusOffersExamOnlyAfterCurriculumExists(FxRobot robot) {
		AtomicReference<Boolean> addExamCalled = new AtomicReference<>(Boolean.FALSE);
		AtomicReference<Boolean> addCurriculumCalled = new AtomicReference<>(Boolean.FALSE);
		robot.interact(() -> {
			pane.setAddExamHandler(() -> addExamCalled.set(Boolean.TRUE));
			pane.setAddCurriculumHandler(() -> addCurriculumCalled.set(Boolean.TRUE));

			// A newly created Subject has neither curriculum nor Exam structure.
			pane.replaceData(List.of(), List.of(), List.of(), false, -1L);
		});
		Label noExams = robot.lookup("#corpus-dashboard-no-exams").queryAs(Label.class);
		Button addExam = robot.lookup("#corpus-dashboard-add-exam").queryButton();
		Label curriculumStatus = robot.lookup("#corpus-dashboard-mapping-review").queryAs(Label.class);
		Button addCurriculum = robot.lookup("#corpus-dashboard-add-curriculum").queryButton();
		Button mapCurriculum = robot.lookup("#corpus-dashboard-map-curriculum").queryButton();
		Node examOperationalContent = robot.lookup("#corpus-dashboard-exam-operational-content").query();
		Node bookletsSection = robot.lookup("#corpus-dashboard-booklets-section").query();
		Node questionSection = robot.lookup("#corpus-dashboard-question-work-section").query();

		// Curriculum is the first valid onboarding step. Exam creation remains visible
		// as context but cannot be invoked before that prerequisite exists.
		assertEquals("No curriculum has been added.", curriculumStatus.getText());
		assertFalse(addCurriculum.isDisable());
		assertTrue(mapCurriculum.isDisable());
		assertEquals("Add curriculum before adding an Exam.", noExams.getText());
		assertTrue(addExam.isDisable());
		assertFalse(examOperationalContent.isVisible());
		assertFalse(examOperationalContent.isManaged());
		assertFalse(bookletsSection.isVisible());
		assertFalse(bookletsSection.isManaged());
		assertFalse(questionSection.isVisible());
		assertFalse(questionSection.isManaged());
		robot.interact(addExam::fire);
		assertFalse(addExamCalled.get().booleanValue());
		robot.interact(addCurriculum::fire);
		assertTrue(addCurriculumCalled.get().booleanValue());
		robot.interact(() -> {

			// Once curriculum exists, the same empty Subject can proceed to Exam creation
			// without recreating the Dashboard or changing Subject.
			pane.replaceData(List.of(), List.of(), List.of(), true, -1L);
		});
		assertEquals("No mapping review is currently available.", curriculumStatus.getText());
		assertEquals("No Exams have been added.", noExams.getText());
		assertFalse(addExam.isDisable());
		robot.interact(addExam::fire);
		assertTrue(addExamCalled.get().booleanValue());
	}

	@Test
	void examLifecycleActionUsesSelectedExamAuditState(FxRobot robot) {
		AtomicReference<Exam> routedExam = new AtomicReference<>();
		AtomicReference<ExamCaptureState> routedState = new AtomicReference<>();
		robot.interact(() -> pane.setExamLifecycleHandler((exam, state) -> {
			routedExam.set(exam);
			routedState.set(state);
		}));
		Button lifecycle = robot.lookup("#corpus-dashboard-exam-lifecycle").queryButton();

		// The initially selected COMPLETE Exam can always be reopened even when its
		// current audit reports unfinished corpus work.
		assertEquals("Mark Active", lifecycle.getText());
		assertFalse(lifecycle.isDisable());
		robot.interact(lifecycle::fire);
		assertEquals(fixture.completeExam.getId(), routedExam.get().getId());
		assertEquals(ExamCaptureState.ACTIVE, routedState.get());
		robot.interact(() -> pane.replaceData(List.of(fixture.activeExamStatus), List.of()));

		// ACTIVE lifecycle alone is insufficient. This fixture still has structural
		// count mismatches.
		assertEquals("Mark Complete", lifecycle.getText());
		assertTrue(lifecycle.isDisable());
		BookletCorpusStatus missingDescriptor = new BookletCorpusStatus(fixture.activePaper, true, null, 10, 10, 1,
				new QuestionCorpusSummary(10, 10, 0, 0, 0, 0, 0), new McqExplanationCoverage(false, 0, 0),
				EnumSet.noneOf(BookletCorpusFinding.class));
		ExamCorpusStatus classificationIncompleteExam = new ExamCorpusStatus(fixture.activeExam,
				new ExamAssetExpectations(1, 1, 0, 0), List.of(missingDescriptor),
				new QuestionCorpusSummary(10, 10, 0, 0, 0, 0, 0), new McqExplanationSummary(0, 0, 0),
				EnumSet.noneOf(ExamCorpusFinding.class));
		robot.interact(() -> pane.replaceData(List.of(classificationIncompleteExam), List.of()));

		// Matching structural and ordinary Question counts are still insufficient while
		// even one Question has not reached descriptor-level classification.
		assertEquals("Mark Complete", lifecycle.getText());
		assertTrue(lifecycle.isDisable());
		BookletCorpusStatus readyBooklet = new BookletCorpusStatus(fixture.activePaper, true, null, 10, 10, 0,
				new QuestionCorpusSummary(10, 10, 0, 0, 0, 0, 0), new McqExplanationCoverage(false, 0, 0),
				EnumSet.noneOf(BookletCorpusFinding.class));
		ExamCorpusStatus readyExam = new ExamCorpusStatus(fixture.activeExam, new ExamAssetExpectations(1, 1, 0, 0),
				List.of(readyBooklet), new QuestionCorpusSummary(10, 10, 0, 0, 0, 0, 0),
				new McqExplanationSummary(0, 0, 0), EnumSet.noneOf(ExamCorpusFinding.class));
		robot.interact(() -> pane.replaceData(List.of(readyExam), List.of()));

		// Complete structural and Question capture is still insufficient
		// until the teacher has explicitly reviewed applicability.
		assertEquals("Mark Complete", lifecycle.getText());
		assertTrue(lifecycle.isDisable());
		robot.interact(() -> pane.setApplicabilityReviewState(Set.of(fixture.activePaper.getId())));

		// The review confirmation completes the remaining lifecycle gate.
		assertFalse(lifecycle.isDisable());
		routedExam.set(null);
		routedState.set(null);
		robot.interact(lifecycle::fire);
		assertEquals(fixture.activeExam.getId(), routedExam.get().getId());
		assertEquals(ExamCaptureState.COMPLETE, routedState.get());
	}

	@Test
	@SuppressWarnings("unchecked")
	void examRowColoursFollowCompletionAndReviewState(FxRobot robot) {
		TableView<ExamCorpusStatus> exams = robot.lookup("#corpus-dashboard-exams").queryAs(TableView.class);
		BookletCorpusStatus readyBooklet = new BookletCorpusStatus(fixture.activePaper, true, null, 10, 10, 0,
				new QuestionCorpusSummary(10, 10, 0, 0, 0, 0, 0), new McqExplanationCoverage(false, 0, 0),
				EnumSet.noneOf(BookletCorpusFinding.class));
		ExamCorpusStatus readyExam = ExamCorpusAudit.assess(fixture.activeExam, new ExamAssetExpectations(1, 1, 0, 0),
				List.of(readyBooklet));
		ExamCorpusStatus unknownExam = new ExamCorpusStatus(fixture.completeExam,
				new ExamAssetExpectations(null, 0, null, 0), List.of(), new QuestionCorpusSummary(0, 0, 0, 0, 0, 0, 0),
				new McqExplanationSummary(0, 0, 0), EnumSet.noneOf(ExamCorpusFinding.class));
		Exam completedExam = new Exam(fixture.activeExam.getId(), fixture.activeExam.getSubject(),
				fixture.activeExam.getProvider(), fixture.activeExam.getYear(), fixture.activeExam.getName(),
				ExamCaptureState.COMPLETE);
		ExamBooklet completedBooklet = new ExamBooklet(fixture.activePaper.getId(), completedExam, "Paper 1",
				new SourceDocument(32, "Chemistry/2024/paper1.pdf"), ExamBookletQuestionFormat.MIXED, 10);
		BookletCorpusStatus completedBookletStatus = new BookletCorpusStatus(completedBooklet, true, null, 10, 10, 0,
				new QuestionCorpusSummary(10, 10, 0, 0, 0, 0, 0), new McqExplanationCoverage(false, 0, 0),
				EnumSet.noneOf(BookletCorpusFinding.class));
		ExamCorpusStatus completedStatus = ExamCorpusAudit.assess(completedExam, new ExamAssetExpectations(1, 1, 0, 0),
				List.of(completedBookletStatus));
		robot.interact(() -> {
			pane.replaceData(List.of(unknownExam, fixture.activeExamStatus), List.of());
			pane.setApplicabilityReviewState(Set.of());
			exams.getSelectionModel().clearSelection();
			pane.applyCss();
			pane.layout();
			assertWorkflowRowState(exams, exams.getItems().indexOf(unknownExam), "exam", "attention");
			assertWorkflowRowState(exams, exams.getItems().indexOf(fixture.activeExamStatus), "exam", "attention");

			// Assignment takes precedence over outstanding audit problems.
			pane.setReadOnlyContext(Map.of(fixture.activeExam.getId(), "Test Contributor"), false);
			pane.applyCss();
			pane.layout();
			int assignedIndex = exams.getItems().indexOf(fixture.activeExamStatus);
			assertWorkflowRowState(exams, assignedIndex, "exam", "assigned");
			Color assignedColour = (Color) dashboardRowAt(exams, assignedIndex).getBackground().getFills().getFirst()
					.getFill();
			assertEquals(Color.web(assignedIndex % 2 == 0 ? "#dcecff" : "#cee3fb"), assignedColour);
		});
		robot.interact(() -> {

			// Simulate publication of the returned audit snapshot while
			// the coordinator's assignment lock is still present.
			pane.replaceData(List.of(unknownExam, readyExam), List.of());
			exams.getSelectionModel().clearSelection();
			pane.applyCss();
			pane.layout();
			assertWorkflowRowState(exams, exams.getItems().indexOf(readyExam), "exam", "assigned");

			// Release of the assignment exposes the updated audit state.
			pane.setReadOnlyContext(Map.of(), false);
			pane.applyCss();
			pane.layout();
			int readyIndex = exams.getItems().indexOf(readyExam);
			assertWorkflowRowState(exams, readyIndex, "exam", "pending");
			Color expectedYellow = Color.web(readyIndex % 2 == 0 ? "#fff8df" : "#fff0c8");
			Color actualYellow = (Color) dashboardRowAt(exams, readyIndex).getBackground().getFills().getFirst()
					.getFill();
			assertEquals(expectedYellow, actualYellow);

			// Even fully reviewed capture remains yellow while ACTIVE.
			pane.setApplicabilityReviewState(Set.of(fixture.activePaper.getId()));
			pane.applyCss();
			pane.layout();
			assertWorkflowRowState(exams, readyIndex, "exam", "pending");
			exams.getSelectionModel().select(readyExam);
			exams.requestFocus();
			pane.applyCss();
			pane.layout();
			Color selectedColour = (Color) dashboardRowAt(exams, readyIndex).getBackground().getFills().getFirst()
					.getFill();
			assertFalse(expectedYellow.equals(selectedColour));
			assertTrue(dashboardRowAt(exams, readyIndex).isSelected());
		});
		robot.interact(() -> {

			// A persisted lifecycle transition to COMPLETE is the
			// final requirement for green.
			pane.replaceData(List.of(unknownExam, completedStatus), List.of());
			exams.getSelectionModel().clearSelection();
			pane.applyCss();
			pane.layout();
			int completedIndex = exams.getItems().indexOf(completedStatus);
			assertWorkflowRowState(exams, completedIndex, "exam", "clear");
			Color expectedGreen = Color.web(completedIndex % 2 == 0 ? "#f1f8f1" : "#e5f1e5");
			Color actualGreen = (Color) dashboardRowAt(exams, completedIndex).getBackground().getFills().getFirst()
					.getFill();
			assertEquals(expectedGreen, actualGreen);
			exams.getSelectionModel().select(completedStatus);
			exams.requestFocus();
			pane.applyCss();
			pane.layout();
			Color selectedColour = (Color) dashboardRowAt(exams, completedIndex).getBackground().getFills().getFirst()
					.getFill();
			assertFalse(expectedGreen.equals(selectedColour));

			// A persisted reactivation restores yellow.
			pane.replaceData(List.of(unknownExam, readyExam), List.of());
			exams.getSelectionModel().clearSelection();
			pane.applyCss();
			pane.layout();
			assertWorkflowRowState(exams, exams.getItems().indexOf(readyExam), "exam", "pending");

			// Revoking review on a reactivated Exam also remains yellow.
			pane.setApplicabilityReviewState(Set.of());
			pane.applyCss();
			pane.layout();
			assertWorkflowRowState(exams, exams.getItems().indexOf(readyExam), "exam", "pending");
		});
		BookletCorpusStatus regressedBooklet = new BookletCorpusStatus(completedBooklet, true, null, 9, 9, 0,
				new QuestionCorpusSummary(9, 9, 0, 0, 0, 0, 0), new McqExplanationCoverage(false, 0, 0),
				EnumSet.of(BookletCorpusFinding.EXPECTED_TOP_LEVEL_QUESTION_COUNT_MISMATCH));
		ExamCorpusStatus regressedExam = ExamCorpusAudit.assess(completedExam, new ExamAssetExpectations(1, 1, 0, 0),
				List.of(regressedBooklet));
		robot.interact(() -> {
			pane.replaceData(List.of(unknownExam, regressedExam), List.of());
			pane.setApplicabilityReviewState(Set.of(completedBooklet.getId()));
			exams.getSelectionModel().clearSelection();
			pane.applyCss();
			pane.layout();

			// A declared COMPLETE Exam with newly discovered audit
			// problems must not retain a misleading green status.
			assertWorkflowRowState(exams, exams.getItems().indexOf(regressedExam), "exam", "attention");
			assertWorkflowRowState(exams, exams.getItems().indexOf(unknownExam), "exam", "attention");

			// Removing items must not leave status pseudo-classes on
			// any of the empty rows reused by the virtualised table.
			pane.replaceData(List.of(regressedExam), List.of());
			pane.applyCss();
			pane.layout();
			for (Node node : exams.lookupAll(".table-row-cell")) {
				if (node instanceof TableRow<?> row && row.isEmpty()) {
					for (String state : List.of("attention", "pending", "clear", "assigned")) {
						assertFalse(row.getPseudoClassStates().contains(PseudoClass.getPseudoClass("exam-" + state)));
					}
				}
			}
		});
	}

	@Test
	@SuppressWarnings("unchecked")
	void examStateFilterChangesSummaryExamAndQuestionScope(FxRobot robot) {
		TableView<ExamCorpusStatus> exams = robot.lookup("#corpus-dashboard-exams").queryAs(TableView.class);
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);
		TableView<QuestionCorpusWorkItem> questions = robot.lookup("#corpus-dashboard-question-work")
				.queryAs(TableView.class);
		ComboBox<ExamCaptureState> state = robot.lookup("#corpus-dashboard-filter-exam-state").queryAs(ComboBox.class);
		robot.interact(() -> state.setValue(ExamCaptureState.ACTIVE));
		assertEquals(1, exams.getItems().size());
		assertEquals(fixture.activeExamStatus, exams.getSelectionModel().getSelectedItem());
		assertEquals(1, booklets.getItems().size());
		assertEquals("ACTIVE", exams.getColumns().get(3).getCellData(fixture.activeExamStatus));

		// The representative ACTIVE Question is complete, so the default Needs
		// attention view contains no Question work.
		assertEquals(0, questions.getItems().size());
		Button total = robot.lookup("#corpus-dashboard-summary-total").queryButton();
		Button attention = robot.lookup("#corpus-dashboard-summary-attention").queryButton();
		assertEquals("1 Questions", total.getText());
		assertEquals("0 Need attention", attention.getText());
	}

	@Test
	void examWorkCountsDescriptorAndExplanationOverlapOnce(FxRobot robot) {
		SyllabusVersion syllabus = new SyllabusVersion(600, fixture.chemistry, "2025", true);
		Unit unit = new Unit(601, syllabus, "1", "Unit 1", 1);
		Topic topic = new Topic(602, syllabus, unit, "1.1", "Topic 1", 1);
		Subtopic subtopic = new Subtopic(603, syllabus, topic, "1.1.0", "Subtopic", 1);
		List<QuestionRegion> regions = List.of(new QuestionRegion(fixture.paper1, 1, 0.1, 0.1, 0.7, 0.2));
		Question unclassified = new Question(604, fixture.paper1, "Q99", "", 1, regions, subtopic, false, null, null,
				QuestionResponseType.MULTIPLE_CHOICE);
		unclassified.setAnswer(new Answer(605, "A", List.of()));
		ExamAssetExpectations expectations = new ExamAssetExpectations(1, 1, 1, 1);
		BookletCorpusStatus initialBooklet = BookletCorpusAudit.assess(fixture.paper1, List.of(unclassified),
				fixture.markingGuide, true);
		ExamCorpusStatus initialExam = ExamCorpusAudit.assess(fixture.completeExam, expectations,
				List.of(initialBooklet));
		Label selectedCounts = robot.lookup("#corpus-dashboard-selected-exam-counts").queryAs(Label.class);
		robot.interact(() -> pane.replaceData(List.of(initialExam), List.of(unclassified)));

		// The same Question needs classification and an MCQ explanation.
		// Exam Work must count the Question only once.
		assertEquals(1, initialExam.questionSummary().incompleteQuestions());
		assertEquals(1, initialBooklet.questionsWithoutDescriptorCount());
		assertTrue(selectedCounts.getText().contains("Need work: 1"));
		Question classified = new Question(604, fixture.paper1, "Q99", "", 1, regions, fixture.classification, false,
				null, null, QuestionResponseType.MULTIPLE_CHOICE);
		classified.setAnswer(new Answer(606, "A", List.of()));
		BookletCorpusStatus classifiedBooklet = BookletCorpusAudit.assess(fixture.paper1, List.of(classified),
				fixture.markingGuide, true);
		ExamCorpusStatus classifiedExam = ExamCorpusAudit.assess(fixture.completeExam, expectations,
				List.of(classifiedBooklet));
		robot.interact(() -> pane.replaceData(List.of(classifiedExam), List.of(classified)));

		// Classification work has finished, but explanation work remains.
		assertEquals(0, classifiedBooklet.questionsWithoutDescriptorCount());
		assertEquals(0, classifiedExam.questionSummary().incompleteQuestions());
		assertTrue(selectedCounts.getText().contains("Need work: 1"));
		Question explained = new Question(604, fixture.paper1, "Q99", "", 1, regions, fixture.classification, false,
				null, null, QuestionResponseType.MULTIPLE_CHOICE);
		explained.setAnswer(
				new Answer(607, "A", List.of(new AnswerRegion(fixture.markingGuide, 1, 0.1, 0.1, 0.7, 0.2))));
		BookletCorpusStatus completedBooklet = BookletCorpusAudit.assess(fixture.paper1, List.of(explained),
				fixture.markingGuide, true);
		ExamCorpusStatus completedExam = ExamCorpusAudit.assess(fixture.completeExam, expectations,
				List.of(completedBooklet));
		robot.interact(() -> pane.replaceData(List.of(completedExam), List.of(explained)));
		assertTrue(selectedCounts.getText().contains("Need work: 0"));
	}

	@Test
	@SuppressWarnings("unchecked")
	void explicitCaptureActionsUseBookletAndQuestionScope(FxRobot robot) {
		AtomicReference<ExamBooklet> questionCapture = new AtomicReference<>();
		AtomicReference<Question> answerCapture = new AtomicReference<>();
		AtomicReference<Question> questionCorrection = new AtomicReference<>();
		robot.interact(() -> {
			pane.setAnswerCaptureHandler(answerCapture::set);
			pane.setNewQuestionCaptureHandler(questionCapture::set);
			pane.setQuestionCorrectionHandler(questionCorrection::set);
		});
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);
		TableView<QuestionCorpusWorkItem> questions = robot.lookup("#corpus-dashboard-question-work")
				.queryAs(TableView.class);
		Button captureAnswers = robot.lookup("#corpus-dashboard-capture-answers").queryButton();
		Button captureQuestions = robot.lookup("#corpus-dashboard-capture-questions").queryButton();
		Button completeAnswer = robot.lookup("#corpus-dashboard-complete-answer").queryButton();
		Button completeQuestion = robot.lookup("#corpus-dashboard-complete-question").queryButton();

		// No booklet selection means there is no unambiguous booklet-level capture
		// target.
		assertTrue(captureAnswers.isDisable());
		assertTrue(captureQuestions.isDisable());
		robot.interact(() -> booklets.getSelectionModel().select(fixture.paper2Status));

		// COMPLETE blocks creation of genuinely new Questions, but this booklet already
		// contains Question-side completion work. Capture Questions therefore remains
		// available and routes to that persisted work rather than adding another
		// Question.
		assertFalse(captureQuestions.isDisable());
		assertFalse(captureAnswers.isDisable());
		robot.interact(captureAnswers::fire);

		// Booklet-level sequential Answer capture still chooses the first Question
		// whose
		// ordinary Answer workflow is immediately ready.
		assertEquals("Q12", answerCapture.get().getQuestionCode());
		QuestionCorpusWorkItem missingAnswer = questions.getItems().stream()
				.filter(item -> "Q12".equals(item.question().getQuestionCode())).findFirst().orElseThrow();
		robot.interact(() -> {
			questions.getSelectionModel().clearSelection();
			questions.getSelectionModel().select(missingAnswer);
		});

		// A row containing only missing Answer work exposes only Answer completion.
		assertFalse(completeAnswer.isDisable());
		assertTrue(completeQuestion.isDisable());
		answerCapture.set(null);
		robot.interact(completeAnswer::fire);
		assertEquals("Q12", answerCapture.get().getQuestionCode());
		QuestionCorpusWorkItem missingContentAndAnswer = questions.getItems().stream()
				.filter(item -> "Q7".equals(item.question().getQuestionCode())).findFirst().orElseThrow();
		robot.interact(() -> {
			questions.getSelectionModel().clearSelection();
			questions.getSelectionModel().select(missingContentAndAnswer);
		});

		// Question content and Answer capture are independent. When both are missing,
		// either task can be performed first from the selected Question Work row.
		assertFalse(completeAnswer.isDisable());
		assertFalse(completeQuestion.isDisable());
		answerCapture.set(null);
		robot.interact(completeAnswer::fire);
		assertEquals("Q7", answerCapture.get().getQuestionCode());
		questionCorrection.set(null);
		robot.interact(completeQuestion::fire);
		assertEquals("Q7", questionCorrection.get().getQuestionCode());
		ComboBox<ExamCaptureState> state = robot.lookup("#corpus-dashboard-filter-exam-state").queryAs(ComboBox.class);
		robot.interact(() -> state.setValue(ExamCaptureState.ACTIVE));
		robot.interact(() -> booklets.getSelectionModel().select(fixture.activePaperStatus));
		assertFalse(captureQuestions.isDisable());
		robot.interact(captureQuestions::fire);
		assertEquals(fixture.activePaper.getId(), questionCapture.get().getId());
	}

	@Test
	@SuppressWarnings("unchecked")
	void headlineTotalShowsFiveHundredQuestionsAcrossExams(FxRobot robot) {
		List<Question> manyQuestions = new ArrayList<>();

		// Both Exams contribute to the headline count. This is
		// deliberately larger than the ordinary small test fixture.
		for (int number = 1; number <= 500; number++) {
			ExamBooklet booklet = number % 2 == 0 ? fixture.paper1 : fixture.activePaper;
			manyQuestions.add(fixture.question(5000 + number, booklet, "Q" + number,
					QuestionResponseType.MULTIPLE_CHOICE, true, false));
		}
		robot.interact(
				() -> pane.replaceData(List.of(fixture.completeExamStatus, fixture.activeExamStatus), manyQuestions));
		Button total = robot.lookup("#corpus-dashboard-summary-total").queryButton();
		TableView<QuestionCorpusWorkItem> work = robot.lookup("#corpus-dashboard-question-work")
				.queryAs(TableView.class);
		TableView<ExamCorpusStatus> exams = robot.lookup("#corpus-dashboard-exams").queryAs(TableView.class);
		ComboBox<QuestionCorpusCompletionFilter> show = robot.lookup("#corpus-dashboard-question-view")
				.queryAs(ComboBox.class);
		Label count = robot.lookup("#corpus-dashboard-question-count").queryAs(Label.class);
		assertEquals("500 Questions", total.getText());
		robot.interact(total::fire);
		assertEquals(QuestionCorpusCompletionFilter.ALL, show.getValue());
		assertEquals(500, work.getItems().size());
		assertEquals("Showing 500 Questions", count.getText());
		assertNull(exams.getSelectionModel().getSelectedItem());
		assertEquals(2, work.getItems().stream().map(item -> item.question().getExam().getId()).distinct().count());
	}

	@Test
	void horizontalScrollRowsKeepLabelsReadableAfterResize(FxRobot robot) {
		ScrollPane filters = robot.lookup("#corpus-dashboard-exam-filters-scroll").queryAs(ScrollPane.class);
		Label providerLabel = (Label) ((HBox) filters.getContent()).getChildren().get(0);
		Label selectedSummary = robot.lookup("#corpus-dashboard-selected-exam-counts").queryAs(Label.class);
		robot.interact(() -> pane.getScene().getWindow().setWidth(820));
		WaitForAsyncUtils.waitForFxEvents();
		robot.interact(pane::applyCss);
		Color providerText = (Color) providerLabel.getTextFill();
		Color summaryText = (Color) selectedSummary.getTextFill();
		assertTrue(providerText.getBrightness() < 0.65, "Provider label has insufficient contrast: " + providerText);
		assertTrue(summaryText.getBrightness() < 0.65, "Exam summary has insufficient contrast: " + summaryText);
	}

	@Test
	@SuppressWarnings("unchecked")
	void importedSubjectPermitsAssetInspectionButNotCaptureOrCreation(FxRobot robot) {
		TableView<ExamCorpusStatus> exams = robot.lookup("#corpus-dashboard-exams").queryAs(TableView.class);
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);
		Button view = robot.lookup("#corpus-dashboard-manage-exam-assets").queryButton();
		Button add = robot.lookup("#corpus-dashboard-add-exam-existing").queryButton();
		Button capture = robot.lookup("#corpus-dashboard-capture-questions").queryButton();
		AtomicReference<Exam> requestedExam = new AtomicReference<>();
		AtomicReference<ExamBooklet> requestedBooklet = new AtomicReference<>();
		robot.interact(() -> {
			pane.setExamAssetsHandler((exam, booklet) -> {
				requestedExam.set(exam);
				requestedBooklet.set(booklet);
			});
			exams.getSelectionModel().select(fixture.activeExamStatus);
			booklets.getSelectionModel().select(fixture.activePaperStatus);
			pane.setReadOnlyContext(Map.of(), true);
			assertEquals("View Exam / Assets", view.getText());
			assertFalse(view.isDisabled());
			assertTrue(add.isDisabled());
			assertTrue(capture.isDisabled());
			view.fire();
			assertEquals(fixture.activeExam.getId(), requestedExam.get().getId());
			assertEquals(fixture.activePaper.getId(), requestedBooklet.get().getId());
			requestedExam.set(null);
			requestedBooklet.set(null);

			// Confirm that a temporarily restricted Subject cannot be mistaken
			// for a successfully resolved imported Subject.
			pane.restrictUntilAuthorityRefresh();
			assertTrue(view.isDisabled());
			view.fire();
			view.getOnAction().handle(new ActionEvent());
			assertNull(requestedExam.get());
			assertNull(requestedBooklet.get());

			// Publishing confirmed imported authority restores inspection only.
			pane.setReadOnlyContext(Map.of(), true);
			assertFalse(view.isDisabled());
			assertTrue(add.isDisabled());
			assertTrue(capture.isDisabled());
			view.fire();
			assertEquals(fixture.activeExam.getId(), requestedExam.get().getId());
			assertEquals(fixture.activePaper.getId(), requestedBooklet.get().getId());
		});
	}

	@Test
	@SuppressWarnings("unchecked")
	void incompleteBookletCannotBeConfirmedReviewed(FxRobot robot) {
		TableView<ExamCorpusStatus> exams = robot.lookup("#corpus-dashboard-exams").queryAs(TableView.class);
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);

		// Test incomplete capture independently of the COMPLETE
		// lifecycle restriction introduced in this batch.
		robot.interact(() -> exams.getSelectionModel().select(fixture.activeExamStatus));
		TableColumn<BookletCorpusStatus, Boolean> reviewedColumn = booklets.getColumns().stream()
				.filter(column -> "Applicability Reviewed".equals(column.getText()))
				.map(column -> (TableColumn<BookletCorpusStatus, Boolean>) column).findFirst().orElseThrow();
		robot.interact(() -> booklets.scrollToColumn(reviewedColumn));
		WaitForAsyncUtils.waitForFxEvents();
		CheckBox checkBox = robot.lookup("#corpus-dashboard-applicability-reviewed-31").queryAs(CheckBox.class);
		assertFalse(checkBox.isSelected());
		assertTrue(checkBox.isDisabled());
		assertTrue(checkBox.getTooltip().getText().contains("classification"));
	}

	@Test
	@SuppressWarnings("unchecked")
	void inspectQuestionsRoutesSelectedExamAndBookletScope(FxRobot robot) {
		AtomicReference<Exam> routedExam = new AtomicReference<>();
		AtomicReference<ExamBooklet> routedBooklet = new AtomicReference<>();
		robot.interact(() -> pane.setQuestionInspectionHandler((exam, booklet) -> {
			routedExam.set(exam);
			routedBooklet.set(booklet);
		}));
		Button inspectExam = robot.lookup("#corpus-dashboard-inspect-exam-questions").queryButton();
		Button inspectBooklet = robot.lookup("#corpus-dashboard-inspect-booklet-questions").queryButton();
		Button manageExamAssets = robot.lookup("#corpus-dashboard-manage-exam-assets").queryButton();
		Button captureQuestions = robot.lookup("#corpus-dashboard-capture-questions").queryButton();
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);

		// The Dashboard automatically selects the first visible Exam. Inspection is
		// read-only, so COMPLETE lifecycle does not disable the Exam-level route.
		assertFalse(inspectExam.isDisable());
		assertTrue(inspectBooklet.isDisable());
		assertEquals(manageExamAssets.getParent(), inspectExam.getParent());
		robot.interact(inspectExam::fire);
		assertEquals(fixture.completeExam.getId(), routedExam.get().getId());
		assertNull(routedBooklet.get());

		// Selecting a booklet exposes a separate booklet-level inspection route in
		// the same action row as booklet capture.
		routedExam.set(null);
		robot.interact(() -> booklets.getSelectionModel().select(fixture.paper2Status));
		assertFalse(inspectBooklet.isDisable());
		assertEquals(captureQuestions.getParent(), inspectBooklet.getParent());
		robot.interact(inspectBooklet::fire);
		assertEquals(fixture.completeExam.getId(), routedExam.get().getId());
		assertEquals(fixture.paper2.getId(), routedBooklet.get().getId());

		// Clearing Exam structure leaves neither inspection action with a valid target.
		robot.interact(() -> pane.replaceData(List.of(), List.of()));
		assertTrue(inspectExam.isDisable());
		assertTrue(inspectBooklet.isDisable());
	}

	@Test
	void legacyQuestionImportControlIsAbsentFromDashboard(FxRobot robot) {
		assertTrue(robot.lookup("#corpus-dashboard-import-legacy-questions").tryQuery().isEmpty());
		robot.interact(() -> pane.replaceData(List.of(), List.of(), List.of(), false, -1L));
		assertTrue(robot.lookup("#corpus-dashboard-import-legacy-questions").tryQuery().isEmpty());
	}

	@Test
	void lifecycleBusyStateShowsProgressAndPreventsDuplicateAction(FxRobot robot) {
		AtomicReference<Exam> routedExam = new AtomicReference<>();
		robot.interact(() -> pane.setExamLifecycleHandler((exam, _) -> routedExam.set(exam)));
		Button lifecycle = robot.lookup("#corpus-dashboard-exam-lifecycle").queryButton();
		HBox progressRow = robot.lookup("#corpus-dashboard-exam-lifecycle-progress").queryAs(HBox.class);
		ProgressIndicator progress = robot.lookup("#corpus-dashboard-exam-lifecycle-progress-indicator")
				.queryAs(ProgressIndicator.class);
		Label progressLabel = robot.lookup("#corpus-dashboard-exam-lifecycle-progress-label").queryAs(Label.class);

		// The initially selected COMPLETE Exam is normally available for reactivation.
		assertEquals("Mark Active", lifecycle.getText());
		assertFalse(lifecycle.isDisable());
		assertFalse(progressRow.isVisible());
		assertFalse(progressRow.isManaged());
		robot.interact(() -> pane.setExamLifecycleChangeInProgress(true));

		// Busy feedback is visible inside Question Work and the lifecycle command is
		// locked before another persistence request can be issued.
		assertTrue(progressRow.isVisible());
		assertTrue(progressRow.isManaged());
		assertTrue(progress.isVisible());
		assertEquals("Updating Exam state...", progressLabel.getText());
		assertTrue(lifecycle.isDisable());
		robot.interact(lifecycle::fire);
		assertNull(routedExam.get());
		robot.interact(() -> pane.setExamLifecycleChangeInProgress(false));

		// Clearing busy state restores the normal lifecycle rule for the unchanged
		// selected Exam.
		assertFalse(progressRow.isVisible());
		assertFalse(progressRow.isManaged());
		assertFalse(lifecycle.isDisable());
		robot.interact(lifecycle::fire);
		assertNotNull(routedExam.get());
		assertEquals(fixture.completeExam.getId(), routedExam.get().getId());
	}

	@Test
	@SuppressWarnings("unchecked")
	void lockedCoordinatorExamRemainsInspectableButCannotBeModified(FxRobot robot) {
		TableView<ExamCorpusStatus> exams = robot.lookup("#corpus-dashboard-exams").queryAs(TableView.class);
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);
		Button manage = robot.lookup("#corpus-dashboard-manage-exam-assets").queryButton();
		Button issue = robot.lookup("#corpus-dashboard-create-contributor-assignment").queryButton();
		Button close = robot.lookup("#corpus-dashboard-close-assignment").queryButton();
		Button inspect = robot.lookup("#corpus-dashboard-inspect-exam-questions").queryButton();
		Button capture = robot.lookup("#corpus-dashboard-capture-questions").queryButton();
		Button lifecycle = robot.lookup("#corpus-dashboard-exam-lifecycle").queryButton();
		AtomicReference<Exam> requestedExam = new AtomicReference<>();
		AtomicReference<ExamBooklet> requestedBooklet = new AtomicReference<>();
		robot.interact(() -> {
			pane.setExamAssetsHandler((exam, booklet) -> {
				requestedExam.set(exam);
				requestedBooklet.set(booklet);
			});
			exams.getSelectionModel().select(fixture.activeExamStatus);
			booklets.getSelectionModel().select(fixture.activePaperStatus);
			pane.setReadOnlyContext(Map.of(fixture.activeExam.getId(), "Test Contributor"), false);
		});
		assertFalse(manage.isDisabled());
		assertEquals("View Exam / Assets", manage.getText());
		assertTrue(issue.isDisabled());
		assertTrue(capture.isDisabled());
		assertTrue(lifecycle.isDisabled());
		assertFalse(close.isDisabled());
		assertFalse(inspect.isDisabled());

		// A locked Exam may be inspected without granting editing or capture.
		robot.interact(manage::fire);
		assertEquals(fixture.activeExam.getId(), requestedExam.get().getId());
		assertEquals(fixture.activePaper.getId(), requestedBooklet.get().getId());
		Label selectedSummary = robot.lookup("#corpus-dashboard-selected-exam-counts").queryAs(Label.class);
		assertTrue(selectedSummary.getText().contains("ASSIGNED to Test Contributor"));
		assertEquals("ASSIGNED", exams.getColumns().get(3).getCellData(fixture.activeExamStatus));

		// Removing the lock restores ordinary coordinator management.
		robot.interact(() -> pane.setReadOnlyContext(Map.of(), false));
		assertFalse(manage.isDisabled());
		assertEquals("Manage Exam / Assets", manage.getText());
		assertFalse(issue.isDisabled());
		assertTrue(close.isDisabled());
		assertFalse(capture.isDisabled());
		assertFalse(selectedSummary.getText().contains("ASSIGNED to"));
		assertEquals("ACTIVE", exams.getColumns().get(3).getCellData(fixture.activeExamStatus));
	}

	@Test
	@SuppressWarnings("unchecked")
	void manageExamAssetsRequiresSelectedExam(FxRobot robot) {
		AtomicReference<Exam> routedExam = new AtomicReference<>();
		AtomicReference<ExamBooklet> routedBooklet = new AtomicReference<>();
		robot.interact(() -> pane.setExamAssetsHandler((exam, booklet) -> {
			routedExam.set(exam);
			routedBooklet.set(booklet);
		}));
		Button manageAssets = robot.lookup("#corpus-dashboard-manage-exam-assets").queryButton();
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);
		TableView<ExamCorpusStatus> exams = robot.lookup("#corpus-dashboard-exams").queryAs(TableView.class);

		// The initially selected Exam is COMPLETE.
		// It remains accessible through the read-only inspection route.
		assertEquals(fixture.completeExam.getId(), exams.getSelectionModel().getSelectedItem().exam().getId());
		assertFalse(manageAssets.isDisable());
		assertEquals("View Exam / Assets", manageAssets.getText());
		robot.interact(manageAssets::fire);
		assertNotNull(routedExam.get());
		assertEquals(fixture.completeExam.getId(), routedExam.get().getId());
		assertNull(routedBooklet.get());

		// A selected booklet belonging to the COMPLETE Exam
		// must also be passed through for read-only inspection.
		routedExam.set(null);
		routedBooklet.set(null);
		robot.interact(() -> booklets.getSelectionModel().select(fixture.paper1Status));
		assertFalse(manageAssets.isDisable());
		robot.interact(manageAssets::fire);
		assertEquals(fixture.completeExam.getId(), routedExam.get().getId());
		assertEquals(fixture.paper1.getId(), routedBooklet.get().getId());

		// Replace the COMPLETE Exam with an ACTIVE Exam.
		// Normal management access must remain available.
		routedExam.set(null);
		routedBooklet.set(null);
		robot.interact(() -> pane.replaceData(List.of(fixture.activeExamStatus), List.of()));
		assertFalse(manageAssets.isDisable());
		assertEquals("Manage Exam / Assets", manageAssets.getText());
		robot.interact(manageAssets::fire);
		assertEquals(fixture.activeExam.getId(), routedExam.get().getId());
		assertNull(routedBooklet.get());

		// Explicit booklet selection must still be preserved
		// when routing the ACTIVE Exam into Exam / Assets.
		routedExam.set(null);
		routedBooklet.set(null);
		robot.interact(() -> booklets.getSelectionModel().select(fixture.activePaperStatus));
		robot.interact(manageAssets::fire);
		assertEquals(fixture.activeExam.getId(), routedExam.get().getId());
		assertEquals(fixture.activePaper.getId(), routedBooklet.get().getId());

		// With no selected Exam there is no valid navigation target.
		routedExam.set(null);
		routedBooklet.set(null);
		robot.interact(() -> exams.getSelectionModel().clearSelection());
		assertTrue(manageAssets.isDisable());
		robot.interact(manageAssets::fire);
		assertNull(routedExam.get());
		assertNull(routedBooklet.get());
	}

	@Test
	@SuppressWarnings("unchecked")
	void missingDescriptorSummaryDrillsDownAndRefreshes(FxRobot robot) {
		Question missingComplete = questionWithoutDescriptor(950, fixture.paper2, "Q90");
		Question missingActive = questionWithoutDescriptor(951, fixture.activePaper, "Q91");
		List<Question> initial = new ArrayList<>(fixture.questions());
		initial.add(missingComplete);
		initial.add(missingActive);
		List<ExamCorpusStatus> statuses = List.of(fixture.completeExamStatus, fixture.activeExamStatus);
		TableView<ExamCorpusStatus> exams = robot.lookup("#corpus-dashboard-exams").queryAs(TableView.class);
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);
		TableView<QuestionCorpusWorkItem> questions = robot.lookup("#corpus-dashboard-question-work")
				.queryAs(TableView.class);
		Button missingDescriptors = robot.lookup("#corpus-dashboard-summary-missing-descriptors").queryButton();
		robot.interact(() -> pane.replaceData(statuses, initial));
		assertEquals("2 Missing descriptors", missingDescriptors.getText());

		// The Subject-level summary exposes every matching Question,
		// including Questions under different Exams.
		robot.interact(missingDescriptors::fire);
		assertEquals(2, exams.getItems().size());
		assertNull(exams.getSelectionModel().getSelectedItem());
		assertTrue(booklets.getItems().isEmpty());
		assertEquals(2, questions.getItems().size());
		assertTrue(questions.getItems().stream().anyMatch(item -> item.question().getId() == missingComplete.getId()));
		assertTrue(questions.getItems().stream().anyMatch(item -> item.question().getId() == missingActive.getId()));

		// Selecting an Exam deliberately narrows the existing Descriptor
		// filter to that examination.
		robot.interact(() -> exams.getSelectionModel().select(fixture.activeExamStatus));
		assertEquals(1, booklets.getItems().size());
		assertEquals(fixture.activePaper.getId(), booklets.getItems().getFirst().booklet().getId());
		assertEquals(1, questions.getItems().size());
		assertEquals(missingActive.getId(), questions.getItems().getFirst().question().getId());

		// A fresh authoritative snapshot simulates the result of the first
		// successfully persisted classification.
		Descriptor resolvedDescriptor = new Descriptor(1950, missingComplete.getClassification().getSyllabusVersion(),
				(Subtopic) missingComplete.getClassification(), "1.1.950.1", "Resolved Descriptor", 1);
		Question resolvedComplete = new Question(missingComplete.getId(), fixture.paper2, "Q90", "", 2,
				missingComplete.getRegions(), resolvedDescriptor, false, null, null,
				QuestionResponseType.WRITTEN_RESPONSE);
		List<Question> afterFirstSave = new ArrayList<>(fixture.questions());
		afterFirstSave.add(resolvedComplete);
		afterFirstSave.add(missingActive);
		robot.interact(() -> pane.replaceData(statuses, afterFirstSave));
		assertEquals("1 Missing descriptors", missingDescriptors.getText());
		assertEquals(1, exams.getItems().size());
		assertEquals(fixture.activeExam.getId(), exams.getItems().getFirst().exam().getId());
		assertEquals(1, questions.getItems().size());
		assertEquals(missingActive.getId(), questions.getItems().getFirst().question().getId());

		// Resolving the final outstanding classification reaches zero work.
		Descriptor resolvedActiveDescriptor = new Descriptor(1951,
				missingActive.getClassification().getSyllabusVersion(), (Subtopic) missingActive.getClassification(),
				"1.1.951.1", "Resolved Descriptor", 1);
		Question resolvedActive = new Question(missingActive.getId(), fixture.activePaper, "Q91", "", 2,
				missingActive.getRegions(), resolvedActiveDescriptor, false, null, null,
				QuestionResponseType.WRITTEN_RESPONSE);
		List<Question> afterFinalSave = new ArrayList<>(fixture.questions());
		afterFinalSave.add(resolvedComplete);
		afterFinalSave.add(resolvedActive);
		robot.interact(() -> pane.replaceData(statuses, afterFinalSave));
		assertEquals("0 Missing descriptors", missingDescriptors.getText());
		assertTrue(exams.getItems().isEmpty());
		assertTrue(questions.getItems().isEmpty());
	}

	@Test
	@SuppressWarnings("unchecked")
	void missingDescriptorSummaryRespectsStructuralFilters(FxRobot robot) {
		Question missingComplete = questionWithoutDescriptor(960, fixture.paper2, "Q92");
		Question missingActive = questionWithoutDescriptor(961, fixture.activePaper, "Q93");
		List<Question> questions = new ArrayList<>(fixture.questions());
		questions.add(missingComplete);
		questions.add(missingActive);

		// Include another provider with no matching Questions to exercise the
		// same structural Provider boundary used by other summary controls.
		ExamProvider neap = new ExamProvider(970, "NEAP");
		Exam otherExam = new Exam(971, fixture.chemistry, neap, 2025, "Practice Examination", ExamCaptureState.ACTIVE);
		ExamCorpusStatus otherStatus = new ExamCorpusStatus(otherExam, new ExamAssetExpectations(null, 0, null, 0),
				List.of(), new QuestionCorpusSummary(0, 0, 0, 0, 0, 0, 0), new McqExplanationSummary(0, 0, 0),
				EnumSet.noneOf(ExamCorpusFinding.class));
		robot.interact(() -> pane
				.replaceData(List.of(fixture.completeExamStatus, fixture.activeExamStatus, otherStatus), questions));
		Button missingDescriptors = robot.lookup("#corpus-dashboard-summary-missing-descriptors").queryButton();
		ComboBox<ExamProvider> providers = robot.lookup("#corpus-dashboard-filter-provider").queryAs(ComboBox.class);
		ComboBox<Integer> years = robot.lookup("#corpus-dashboard-filter-year").queryAs(ComboBox.class);
		ComboBox<ExamCaptureState> states = robot.lookup("#corpus-dashboard-filter-exam-state").queryAs(ComboBox.class);
		assertEquals("2 Missing descriptors", missingDescriptors.getText());
		robot.interact(() -> providers.setValue(neap));
		assertEquals("0 Missing descriptors", missingDescriptors.getText());
		robot.interact(() -> providers.setValue(fixture.qcaa));
		assertEquals("2 Missing descriptors", missingDescriptors.getText());
		robot.interact(() -> years.setValue(2024));
		assertEquals("1 Missing descriptors", missingDescriptors.getText());
		robot.interact(() -> states.setValue(ExamCaptureState.COMPLETE));
		assertEquals("0 Missing descriptors", missingDescriptors.getText());
		robot.interact(() -> years.setValue(null));
		assertEquals("1 Missing descriptors", missingDescriptors.getText());
		robot.interact(() -> states.setValue(null));
		assertEquals("2 Missing descriptors", missingDescriptors.getText());
	}

	@Test
	@SuppressWarnings("unchecked")
	void missingExpectedBookletCountShowsActionableWarning(FxRobot robot) {
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);
		Label warning = robot.lookup("#corpus-dashboard-booklet-warning").queryAs(Label.class);
		ExamBooklet unknownBooklet = new ExamBooklet(90, fixture.activeExam, "Unknown expectations",
				new SourceDocument(91, "Chemistry/2024/unknown.pdf"), ExamBookletQuestionFormat.WRITTEN_RESPONSE);
		BookletCorpusStatus unknown = new BookletCorpusStatus(unknownBooklet, true, null, 0, 0, 0,
				new QuestionCorpusSummary(0, 0, 0, 0, 0, 0, 0), new McqExplanationCoverage(false, 0, 0),
				EnumSet.of(BookletCorpusFinding.MISSING_EXPECTED_TOP_LEVEL_QUESTION_COUNT));
		robot.interact(() -> {
			booklets.getItems().setAll(unknown);
			booklets.getSelectionModel().select(unknown);
		});

		// A problem indicator must have an actionable explanation.
		assertTrue(warning.isVisible());
		assertTrue(warning.getText().contains("Expected top-level Question count has not been recorded"));
		assertTrue(warning.getText().contains("Manage Exam / Assets"));
	}

	@Test
	@SuppressWarnings("unchecked")
	void missingMcqExplanationsAreReportedAndRoutedAsSeparateExamWork(FxRobot robot) {
		AtomicReference<Question> routedQuestion = new AtomicReference<>();
		robot.interact(() -> pane.setMcqExplanationCaptureHandler(routedQuestion::set));
		Button missingExplanations = robot.lookup("#corpus-dashboard-summary-missing-mcq-explanations").queryButton();
		TableView<ExamCorpusStatus> exams = robot.lookup("#corpus-dashboard-exams").queryAs(TableView.class);
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);
		TableView<QuestionCorpusWorkItem> questions = robot.lookup("#corpus-dashboard-question-work")
				.queryAs(TableView.class);

		// Subject-level explanation reporting is one actionable missing-work count.
		// Detailed captured/eligible coverage belongs to the booklet hierarchy.
		assertEquals("1 Missing MCQ explanations", missingExplanations.getText());
		assertTrue(robot.lookup("#corpus-dashboard-summary-mcq-explanations").tryQuery().isEmpty());
		TableColumn<BookletCorpusStatus, String> explanationColumn = booklets.getColumns().stream()
				.filter(column -> "MCQ explanations".equals(column.getText()))
				.map(column -> (TableColumn<BookletCorpusStatus, String>) column).findFirst().orElseThrow();

		// Before drill-down, booklet coverage identifies where explanation work
		// remains.
		assertEquals("1 / 2", explanationColumn.getCellData(fixture.paper1Status));
		robot.interact(missingExplanations::fire);

		// Explanation drill-down narrows the complete structural hierarchy to the Exam
		// and booklet that own the outstanding explanation work.
		assertEquals(1, exams.getItems().size());
		assertEquals(fixture.completeExam.getId(), exams.getItems().getFirst().exam().getId());

		// The headline first shows Subject-wide Question Work.
		// Select the relevant Exam before inspecting its booklet rows.
		assertNull(exams.getSelectionModel().getSelectedItem());
		assertEquals(1, questions.getItems().size());
		robot.interact(() -> exams.getSelectionModel().selectFirst());
		assertEquals(1, booklets.getItems().size());
		assertEquals(fixture.paper1.getId(), booklets.getItems().getFirst().booklet().getId());
		TableColumn<BookletCorpusStatus, String> bookletProblemColumn = booklets.getColumns().stream()
				.filter(column -> "Problems".equals(column.getText()))
				.map(column -> (TableColumn<BookletCorpusStatus, String>) column).findFirst().orElseThrow();

		// Question Booklets indicates outstanding work without repeating
		// the detailed problem description shown in Question Work.
		assertEquals("Yes", bookletProblemColumn.getCellData(booklets.getItems().getFirst()));
		assertEquals(1, questions.getItems().size());
		assertEquals("Q1", questions.getItems().getFirst().question().getQuestionCode());
		TableColumn<QuestionCorpusWorkItem, String> problemColumn = questions.getColumns().stream()
				.filter(column -> "Problem".equals(column.getText()))
				.map(column -> (TableColumn<QuestionCorpusWorkItem, String>) column).findFirst().orElseThrow();
		assertEquals("Missing MCQ explanation", problemColumn.getCellData(questions.getItems().getFirst()));
		Button selectedAction = robot.lookup("#corpus-dashboard-complete-answer").queryButton();

		// Selecting the work item changes the Answer-side action to the explanation
		// task and enables the exact-Question route.
		robot.interact(() -> questions.getSelectionModel().selectFirst());
		assertEquals("Capture Explanation", selectedAction.getText());
		assertFalse(selectedAction.isDisabled());

		// Selected-Question entry routes the exact missing explanation Question.
		robot.interact(selectedAction::fire);
		assertNotNull(routedQuestion.get());
		assertEquals("Q1", routedQuestion.get().getQuestionCode());
		routedQuestion.set(null);
		robot.interact(() -> booklets.getSelectionModel().selectFirst());
		Button bookletAction = robot.lookup("#corpus-dashboard-capture-mcq-explanations").queryButton();
		assertFalse(bookletAction.isDisabled());

		// Booklet-level entry begins at the first missing MCQ and lets the existing
		// retrofit workflow advance from there.
		robot.interact(bookletAction::fire);
		assertNotNull(routedQuestion.get());
		assertEquals("Q1", routedQuestion.get().getQuestionCode());
	}

	@Test
	@SuppressWarnings("unchecked")
	void missingQuestionContentUsesExplicitDashboardWording(FxRobot robot) {
		Button missingContentSummary = robot.lookup("#corpus-dashboard-summary-missing-content").queryButton();
		TableView<QuestionCorpusWorkItem> questions = robot.lookup("#corpus-dashboard-question-work")
				.queryAs(TableView.class);

		// The summary must describe the missing part of an existing Question rather
		// than implying that the Question record itself is absent.
		assertEquals("1 Missing question content", missingContentSummary.getText());
		QuestionCorpusWorkItem missingContent = questions.getItems().stream()
				.filter(item -> "Q7".equals(item.question().getQuestionCode())).findFirst().orElseThrow();
		TableColumn<QuestionCorpusWorkItem, ?> problemColumn = questions.getColumns().stream()
				.filter(column -> "Problem".equals(column.getText())).findFirst().orElseThrow();

		// Question Work uses the same explicit terminology while retaining any other
		// independent problems reported for the row.
		String problemText = String.valueOf(problemColumn.getCellObservableValue(missingContent).getValue());
		assertTrue(problemText.contains("Missing question content"));
		assertTrue(problemText.contains("Missing answer"));
	}

	@Test
	@SuppressWarnings("unchecked")
	void missingQuestionsSummaryFiltersExamsBeforeCapture(FxRobot robot) {
		AtomicReference<ExamBooklet> captureRequest = new AtomicReference<>();
		Button missingQuestions = robot.lookup("#corpus-dashboard-summary-missing-questions").queryButton();
		Button captureQuestions = robot.lookup("#corpus-dashboard-capture-questions").queryButton();
		Button clearFilters = robot.lookup("#corpus-dashboard-clear-filters").queryButton();
		TableView<ExamCorpusStatus> exams = robot.lookup("#corpus-dashboard-exams").queryAs(TableView.class);
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);

		// Add an Exam without missing Questions. The summary filter
		// must exclude it rather than blindly showing every Exam.
		Exam finishedExam = new Exam(900, fixture.chemistry, fixture.qcaa, 2023, "Finished Exam",
				ExamCaptureState.ACTIVE);
		ExamBooklet finishedBooklet = new ExamBooklet(901, finishedExam, "Paper 1",
				new SourceDocument(902, "Chemistry/2023/paper1.pdf"), ExamBookletQuestionFormat.WRITTEN_RESPONSE, 1);
		BookletCorpusStatus finishedBookletStatus = new BookletCorpusStatus(finishedBooklet, true, null, 1, 1, 0,
				new QuestionCorpusSummary(1, 1, 0, 0, 0, 0, 0), new McqExplanationCoverage(false, 0, 0), Set.of());
		ExamCorpusStatus finishedStatus = ExamCorpusAudit.assess(finishedExam, new ExamAssetExpectations(1, 1, 0, 0),
				List.of(finishedBookletStatus));
		robot.interact(() -> {
			pane.setNewQuestionCaptureHandler(captureRequest::set);
			pane.replaceData(List.of(fixture.completeExamStatus, fixture.activeExamStatus, finishedStatus),
					fixture.questions());
		});
		assertEquals(3, exams.getItems().size());
		assertEquals("3 Missing Questions", missingQuestions.getText());

		// The summary button filters the hierarchy only.
		robot.interact(missingQuestions::fire);
		assertEquals(2, exams.getItems().size());
		assertTrue(exams.getItems().contains(fixture.completeExamStatus));
		assertTrue(exams.getItems().contains(fixture.activeExamStatus));
		assertFalse(exams.getItems().contains(finishedStatus));
		assertNull(captureRequest.get());

		// The user chooses an Exam. Only relevant booklets appear.
		robot.interact(() -> exams.getSelectionModel().select(fixture.completeExamStatus));
		assertEquals(List.of(fixture.paper2Status), List.copyOf(booklets.getItems()));
		assertEquals("3 Missing Questions", missingQuestions.getText());
		assertNull(captureRequest.get());

		// Selecting a different Exam remains the user's decision.
		robot.interact(() -> exams.getSelectionModel().select(fixture.activeExamStatus));
		assertEquals(List.of(fixture.activePaperStatus), List.copyOf(booklets.getItems()));
		assertNull(captureRequest.get());

		// Selecting a booklet still must not launch capture.
		robot.interact(() -> booklets.getSelectionModel().select(fixture.activePaperStatus));
		assertNull(captureRequest.get());
		assertFalse(captureQuestions.isDisable());

		// Only the explicit Capture Questions action starts capture.
		robot.interact(captureQuestions::fire);
		assertEquals(fixture.activePaper, captureRequest.get());

		// Replace the authoritative audit generation after capture.
		BookletCorpusStatus refreshedBooklet = new BookletCorpusStatus(fixture.activePaper, true, null, 10, 10, 0,
				new QuestionCorpusSummary(10, 10, 0, 0, 0, 0, 0), new McqExplanationCoverage(false, 0, 0), Set.of());
		ExamCorpusStatus refreshedActiveExam = ExamCorpusAudit.assess(fixture.activeExam,
				new ExamAssetExpectations(2, 1, 0, 0), List.of(refreshedBooklet));
		robot.interact(() -> pane.replaceData(List.of(fixture.completeExamStatus, refreshedActiveExam, finishedStatus),
				fixture.questions()));

		// The active drill-down recalculates from the fresh snapshot.
		assertEquals("1 Missing Questions", missingQuestions.getText());
		assertEquals(List.of(fixture.completeExamStatus), List.copyOf(exams.getItems()));

		// Clear restores the original structural Exam scope.
		robot.interact(clearFilters::fire);
		assertEquals(3, exams.getItems().size());
	}

	@Test
	void narrowDashboardRetainsScrollableControls(FxRobot robot) {
		ScrollPane filters = robot.lookup("#corpus-dashboard-exam-filters-scroll").queryAs(ScrollPane.class);
		ScrollPane examActions = robot.lookup("#corpus-dashboard-exam-actions-scroll").queryAs(ScrollPane.class);
		ScrollPane bookletActions = robot.lookup("#corpus-dashboard-booklet-actions-scroll").queryAs(ScrollPane.class);
		Button lifecycle = robot.lookup("#corpus-dashboard-exam-lifecycle").queryButton();
		Button captureMcq = robot.lookup("#corpus-dashboard-capture-mcq-explanations").queryButton();

		// Wrapping the rows must preserve their existing button containers.
		assertEquals(examActions.getContent(), lifecycle.getParent());
		assertEquals(bookletActions.getContent(), captureMcq.getParent());
		robot.interact(() -> pane.getScene().getWindow().setWidth(820));
		WaitForAsyncUtils.waitForFxEvents();
		for (ScrollPane scroll : List.of(filters, examActions, bookletActions)) {
			assertEquals(ScrollPane.ScrollBarPolicy.AS_NEEDED, scroll.getHbarPolicy());
			assertEquals(ScrollPane.ScrollBarPolicy.NEVER, scroll.getVbarPolicy());

			// There must be a real viewport and more content width than fits
			// within it. This verifies that the controls remain scrollable.
			assertTrue(scroll.getViewportBounds().getWidth() > 0, scroll.getId());
			assertTrue(scroll.getContent().getLayoutBounds().getWidth() > scroll.getViewportBounds().getWidth() + 5,
					scroll.getId() + " should require horizontal scrolling");
			robot.interact(() -> scroll.setHvalue(scroll.getHmax()));
			WaitForAsyncUtils.waitForFxEvents();
			assertEquals(scroll.getHmax(), scroll.getHvalue(), 0.001);
		}

		// Selected-scope descriptions must wrap rather than force the
		// hierarchy to expand beyond the available width.
		Label examCounts = robot.lookup("#corpus-dashboard-selected-exam-counts").queryAs(Label.class);
		Label selectedBooklet = robot.lookup("#corpus-dashboard-selected-booklet").queryAs(Label.class);
		assertTrue(examCounts.isWrapText());
		assertTrue(selectedBooklet.isWrapText());
	}

	@Test
	@SuppressWarnings("unchecked")
	void needsWorkReflectsAuthoritativeExamCompletion(FxRobot robot) {
		TableView<ExamCorpusStatus> exams = robot.lookup("#corpus-dashboard-exams").queryAs(TableView.class);
		ExamCorpusStatus unknownCounts = new ExamCorpusStatus(fixture.activeExam,
				new ExamAssetExpectations(null, 0, null, 0), List.of(), new QuestionCorpusSummary(0, 0, 0, 0, 0, 0, 0),
				new McqExplanationSummary(0, 0, 0), EnumSet.noneOf(ExamCorpusFinding.class));
		ExamCorpusStatus missingBooklets = new ExamCorpusStatus(fixture.activeExam,
				new ExamAssetExpectations(1, 0, 0, 0), List.of(), new QuestionCorpusSummary(0, 0, 0, 0, 0, 0, 0),
				new McqExplanationSummary(0, 0, 0), EnumSet.noneOf(ExamCorpusFinding.class));
		ExamCorpusStatus excessBooklets = new ExamCorpusStatus(fixture.completeExam,
				new ExamAssetExpectations(1, 2, 1, 1), fixture.completeExamStatus.bookletStatuses(),
				fixture.completeExamStatus.questionSummary(), fixture.completeExamStatus.mcqExplanationSummary(),
				fixture.completeExamStatus.findings());
		BookletCorpusStatus readyBooklet = new BookletCorpusStatus(fixture.activePaper, true, null, 10, 10, 0,
				new QuestionCorpusSummary(10, 10, 0, 0, 0, 0, 0), new McqExplanationCoverage(false, 0, 0),
				EnumSet.noneOf(BookletCorpusFinding.class));
		ExamCorpusStatus exactCounts = new ExamCorpusStatus(fixture.activeExam, new ExamAssetExpectations(1, 1, 0, 0),
				List.of(readyBooklet), new QuestionCorpusSummary(10, 10, 0, 0, 0, 0, 0),
				new McqExplanationSummary(0, 0, 0), EnumSet.noneOf(ExamCorpusFinding.class));

		// The Needs Work column must reflect structural incompleteness
		// even when no Questions have been captured.
		robot.interact(() -> pane.replaceData(List.of(unknownCounts, missingBooklets), List.of()));
		TableColumn<ExamCorpusStatus, String> needsWork = exams.getColumns().stream()
				.filter(column -> "Needs Work".equals(column.getText()))
				.map(column -> (TableColumn<ExamCorpusStatus, String>) column).findFirst().orElseThrow();
		assertEquals("Yes", needsWork.getCellData(unknownCounts));
		assertEquals("Yes", needsWork.getCellData(missingBooklets));
		robot.interact(() -> pane.replaceData(List.of(excessBooklets), fixture.questions()));
		assertEquals("Yes", needsWork.getCellData(excessBooklets));

		// Matching asset counts do not eliminate outstanding
		// capture or classification requirements.
		robot.interact(() -> pane.replaceData(List.of(fixture.completeExamStatus), fixture.questions()));
		assertFalse(fixture.completeExamStatus.isReadyForCompletion());
		assertEquals("Yes", needsWork.getCellData(fixture.completeExamStatus));

		// Corpus completion alone no longer closes all operational work.
		robot.interact(() -> pane.replaceData(List.of(exactCounts), List.of()));
		assertTrue(exactCounts.isReadyForCompletion());
		assertEquals("Yes", needsWork.getCellData(exactCounts));
		robot.interact(() -> pane.setApplicabilityReviewState(Set.of(fixture.activePaper.getId())));

		// Explicit applicability review closes the final work dimension.
		assertEquals("—", needsWork.getCellData(exactCounts));
	}

	@Test
	void questionWorkColoursIncludeMissingMcqExplanations(FxRobot robot) {
		@SuppressWarnings("unchecked")
		TableView<ExamCorpusStatus> exams = robot.lookup("#corpus-dashboard-exams").queryAs(TableView.class);
		@SuppressWarnings("unchecked")
		TableView<QuestionCorpusWorkItem> questions = robot.lookup("#corpus-dashboard-question-work")
				.queryAs(TableView.class);
		Button showAll = robot.lookup("#corpus-dashboard-summary-total").queryButton();
		PseudoClass attention = PseudoClass.getPseudoClass("question-attention");
		PseudoClass clear = PseudoClass.getPseudoClass("question-clear");

		// Include ordinarily complete Questions as well as incomplete ones.
		robot.interact(showAll::fire);
		WaitForAsyncUtils.waitForFxEvents();
		QuestionCorpusWorkItem mcq = questions.getItems().stream().filter(item -> item.question().getId() == 200)
				.findFirst().orElseThrow();
		QuestionCorpusWorkItem incomplete = questions.getItems().stream().filter(item -> item.question().getId() == 201)
				.findFirst().orElseThrow();
		int mcqIndex = questions.getItems().indexOf(mcq);
		int incompleteIndex = questions.getItems().indexOf(incomplete);

		// Q1 has an ordinary complete MCQ answer, but its booklet
		// requires an explanation region which has not been captured.
		assertTrue(mcq.status().isComplete());
		TableColumn<QuestionCorpusWorkItem, ?> problemColumn = questions.getColumns().stream()
				.filter(column -> "Problem".equals(column.getText())).findFirst().orElseThrow();
		assertEquals("Missing MCQ explanation", problemColumn.getCellData(mcqIndex));
		robot.interact(() -> {
			pane.applyCss();
			pane.layout();
		});
		TableRow<?> mcqRow = dashboardRowAt(questions, mcqIndex);
		TableRow<?> incompleteRow = dashboardRowAt(questions, incompleteIndex);
		assertTrue(mcqRow.getPseudoClassStates().contains(attention));
		assertFalse(mcqRow.getPseudoClassStates().contains(clear));

		// Missing Question content also receives the problem colour.
		assertFalse(incomplete.status().isComplete());
		assertTrue(incompleteRow.getPseudoClassStates().contains(attention));
		Color expectedMcqRed = Color.web(mcqIndex % 2 == 0 ? "#fff2f1" : "#fae7e5");
		Color actualMcqRed = (Color) mcqRow.getBackground().getFills().getFirst().getFill();
		assertEquals(expectedMcqRed, actualMcqRed);

		// Selected rows must not retain the red background.
		robot.interact(() -> {
			questions.getSelectionModel().select(mcqIndex);
			questions.requestFocus();
			pane.applyCss();
			pane.layout();
		});
		TableRow<?> selectedRow = dashboardRowAt(questions, mcqIndex);
		assertTrue(selectedRow.isSelected());
		Color selectionColour = (Color) selectedRow.getBackground().getFills().getFirst().getFill();
		assertFalse(expectedMcqRed.equals(selectionColour));

		// Change Exam scope. A normally complete Question without a
		// required explanation must become green, not inherit red.
		robot.interact(() -> {
			exams.getSelectionModel().select(fixture.activeExamStatus);
			pane.applyCss();
			pane.layout();
		});
		assertEquals(1, questions.getItems().size());
		assertEquals(204, questions.getItems().getFirst().question().getId());
		assertTrue(questions.getItems().getFirst().status().isComplete());
		TableRow<?> completeRow = dashboardRowAt(questions, 0);
		assertTrue(completeRow.getPseudoClassStates().contains(clear));
		assertFalse(completeRow.getPseudoClassStates().contains(attention));
		Color green = (Color) completeRow.getBackground().getFills().getFirst().getFill();
		assertEquals(Color.web("#f1f8f1"), green);
	}

	@Test
	@SuppressWarnings("unchecked")
	void questionWorkDescriptorAssignmentUsesDisplayedScopeAndDisablesAtZero(FxRobot robot) {
		Question first = questionWithoutDescriptor(980, fixture.paper1, "Q98");
		Question sibling = questionWithoutDescriptor(981, fixture.paper2, "Q99");
		Question otherExam = questionWithoutDescriptor(982, fixture.activePaper, "Q100");
		List<Question> corpus = new ArrayList<>(fixture.questions());
		corpus.addAll(List.of(first, sibling, otherExam));
		AtomicReference<List<Question>> requested = new AtomicReference<>();
		robot.interact(() -> {
			pane.replaceData(List.of(fixture.completeExamStatus, fixture.activeExamStatus), corpus);
			pane.setQuestionWorkDescriptorAssignmentHandler(requested::set);
		});
		Button assign = robot.lookup("#corpus-dashboard-question-work-assign-descriptors").queryButton();
		Button headline = robot.lookup("#corpus-dashboard-summary-missing-descriptors").queryButton();
		Button allQuestions = robot.lookup("#corpus-dashboard-summary-total").queryButton();
		TableView<ExamCorpusStatus> exams = robot.lookup("#corpus-dashboard-exams").queryAs(TableView.class);
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);
		TableView<QuestionCorpusWorkItem> work = robot.lookup("#corpus-dashboard-question-work")
				.queryAs(TableView.class);
		ComboBox<ExamProvider> providers = robot.lookup("#corpus-dashboard-filter-provider").queryAs(ComboBox.class);
		ComboBox<Integer> years = robot.lookup("#corpus-dashboard-filter-year").queryAs(ComboBox.class);
		ComboBox<ExamCaptureState> states = robot.lookup("#corpus-dashboard-filter-exam-state").queryAs(ComboBox.class);

		// Displaying classified rows alongside missing Descriptors must only enqueue
		// the latter. A single row selection must not narrow the displayed work set.
		robot.interact(allQuestions::fire);
		assertTrue(work.getItems().size() > 3);
		robot.interact(() -> work.getSelectionModel().selectFirst());
		assertDescriptorAssignment(robot, assign, requested, List.of(980L, 981L, 982L));
		List<Question> originalSnapshot = requested.get();
		robot.interact(headline::fire);
		assertDescriptorAssignment(robot, assign, requested, List.of(980L, 981L, 982L));

		// Structural filters are inherited from the actual displayed work rows.
		robot.interact(() -> years.getSelectionModel().select(Integer.valueOf(2024)));
		assertDescriptorAssignment(robot, assign, requested, List.of(982L));
		robot.interact(() -> states.getSelectionModel().select(ExamCaptureState.COMPLETE));
		assertDescriptorAssignment(robot, assign, requested, List.of());
		robot.interact(() -> years.setValue(null));
		assertDescriptorAssignment(robot, assign, requested, List.of(980L, 981L));
		robot.interact(() -> states.setValue(null));
		robot.interact(() -> providers.setValue(new ExamProvider(998, "Other provider")));
		assertDescriptorAssignment(robot, assign, requested, List.of());
		robot.interact(() -> providers.getSelectionModel().select(fixture.qcaa));
		assertDescriptorAssignment(robot, assign, requested, List.of(980L, 981L, 982L));

		// Explicit Exam and booklet selections narrow the next invocation only.
		robot.interact(() -> exams.getSelectionModel().select(fixture.completeExamStatus));
		assertDescriptorAssignment(robot, assign, requested, List.of(980L, 981L));
		robot.interact(() -> booklets.getSelectionModel().select(fixture.paper2Status));
		assertDescriptorAssignment(robot, assign, requested, List.of(981L));
		assertEquals(List.of(980L, 981L, 982L), originalSnapshot.stream().map(Question::getId).sorted().toList());
		robot.interact(() -> pane.replaceData(List.of(fixture.completeExamStatus), fixture.questions()));
		assertDescriptorAssignment(robot, assign, requested, List.of());
	}

	@Test
	void questionWorkOffersDescriptorAssignmentAfterHeadlineDrillDown(FxRobot robot) {
		Question missing = questionWithoutDescriptor(980, fixture.paper2, "Q98");
		robot.interact(() -> pane.replaceData(List.of(fixture.completeExamStatus), List.of(missing)));
		Button headline = robot.lookup("#corpus-dashboard-summary-missing-descriptors").queryButton();
		robot.interact(headline::fire);
		Node section = robot.lookup("#corpus-dashboard-question-work-section").query();
		Node action = section.lookup("#corpus-dashboard-question-work-assign-descriptors");
		assertNotNull(action, "QUESTION WORK must offer its own Descriptor assignment action");
		assertTrue(action instanceof Button);
		assertFalse(action.isDisabled());
		ScrollPane actions = (ScrollPane) section.lookup("#corpus-dashboard-question-actions-scroll");
		assertNotNull(actions, "Question actions must remain accessible through horizontal scrolling");
		HBox row = (HBox) actions.getContent();
		assertEquals(List.of(section.lookup("#corpus-dashboard-complete-question"),
				section.lookup("#corpus-dashboard-complete-answer"), action,
				section.lookup("#corpus-dashboard-select-all-unknown"),
				section.lookup("#corpus-dashboard-set-multiple-choice"),
				section.lookup("#corpus-dashboard-set-written-response")), row.getChildren());
		Node table = section.lookup("#corpus-dashboard-question-work");
		assertEquals(table.getParent(), actions.getParent());
		assertTrue(table.getParent().getChildrenUnmodifiable().indexOf(table) < table.getParent()
				.getChildrenUnmodifiable().indexOf(actions),
				"The shared action row must follow the Question Work table");
		assertEquals(ScrollPane.ScrollBarPolicy.AS_NEEDED, actions.getHbarPolicy());
		assertEquals(ScrollPane.ScrollBarPolicy.NEVER, actions.getVbarPolicy());
		robot.interact(() -> pane.getScene().getWindow().setWidth(820));
		WaitForAsyncUtils.waitForFxEvents();
		robot.interact(() -> {
			pane.applyCss();
			pane.layout();
			assertTrue(actions.localToScene(actions.getBoundsInLocal()).getMinY() >= table
					.localToScene(table.getBoundsInLocal()).getMaxY());
			double viewportWidth = actions.getViewportBounds().getWidth();
			double overflow = row.getWidth() - viewportWidth;
			assertTrue(viewportWidth > 0);
			assertTrue(overflow > 5, "The narrow Question Work action row must scroll");
			Node viewport = actions.lookup(".viewport");
			for (Node control : row.getChildren()) {
				Button button = (Button) control;
				assertTrue(button.isVisible() && button.isManaged());
				assertTrue(button.getWidth() >= button.prefWidth(-1) - 1,
						button.getText() + " must retain its natural width");

				// Scroll each button into view using layout coordinates, not pointer
				// hit-testing.
				double offset = button.getBoundsInParent().getMinX();
				actions.setHvalue(
						actions.getHmin() + Math.min(1, offset / overflow) * (actions.getHmax() - actions.getHmin()));
				actions.layout();
				assertTrue(button.localToScene(button.getBoundsInLocal())
						.getMinX() >= viewport.localToScene(viewport.getBoundsInLocal()).getMinX() - 1);
				assertTrue(
						button.localToScene(button.getBoundsInLocal())
								.getMaxX() <= viewport.localToScene(viewport.getBoundsInLocal()).getMaxX() + 1,
						button.getText() + " must be reachable within the viewport");
			}
		});
	}

	@Test
	@SuppressWarnings("unchecked")
	void questionWorkShowsSourceColumnsAndNaturalSourceSort(FxRobot robot) {
		TableView<QuestionCorpusWorkItem> questions = robot.lookup("#corpus-dashboard-question-work")
				.queryAs(TableView.class);

		// Every Question Work row exposes the source hierarchy needed to distinguish
		// identical Question codes belonging to different Exams or booklets.
		assertEquals(
				List.of("Provider", "Year", "Exam", "Booklet", "Question", "Type", "Content", "Answer",
						"Shared Context", "Problem"),
				questions.getColumns().stream().map(TableColumn::getText).toList());

		// Dashboard default sorting preserves complete source hierarchy before
		// comparing
		// Question codes.
		assertEquals(List.of("Provider", "Year", "Exam", "Booklet", "Question"),
				questions.getSortOrder().stream().map(TableColumn::getText).toList());
		TableColumn<QuestionCorpusWorkItem, String> questionColumn = (TableColumn<QuestionCorpusWorkItem, String>) questions
				.getColumns().get(4);

		// The visible Question column uses numeric-aware ordering with alphabetic parts
		// rather than ordinary lexical String ordering.
		assertTrue(questionColumn.getComparator().compare("1", "10") < 0);
		assertTrue(questionColumn.getComparator().compare("10", "21") < 0);
		assertTrue(questionColumn.getComparator().compare("21", "22") < 0);
		assertTrue(questionColumn.getComparator().compare("22", "22a") < 0);
		assertTrue(questionColumn.getComparator().compare("22a", "22b") < 0);
	}

	@Test
	@SuppressWarnings("unchecked")
	void scopeChangeClearsQuestionSelectionBeforeRebuildingWork(FxRobot robot) {
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);
		TableView<QuestionCorpusWorkItem> questions = robot.lookup("#corpus-dashboard-question-work")
				.queryAs(TableView.class);
		ComboBox<QuestionCorpusCompletionFilter> view = robot.lookup("#corpus-dashboard-question-view")
				.queryAs(ComboBox.class);
		Button completeQuestion = robot.lookup("#corpus-dashboard-complete-question").queryButton();
		robot.interact(() -> {
			view.setValue(QuestionCorpusCompletionFilter.ALL);
			booklets.getSelectionModel().select(fixture.paper2Status);
		});
		QuestionCorpusWorkItem missingContent = questions.getItems().stream()
				.filter(item -> "Q7".equals(item.question().getQuestionCode())).findFirst().orElseThrow();
		robot.interact(() -> questions.getSelectionModel().select(missingContent));
		assertFalse(completeQuestion.isDisable());

		// Paper 1 also has a visible Question in ALL mode. This reproduces the original
		// defect: carrying the selected row index into the new scope could make an
		// action
		// target a Question the teacher never selected.
		robot.interact(() -> booklets.getSelectionModel().select(fixture.paper1Status));
		assertNull(questions.getSelectionModel().getSelectedItem());
		assertTrue(completeQuestion.isDisable());
	}

	@Test
	@SuppressWarnings("unchecked")
	void selectedBookletLabelFollowsExamAndBookletSelections(FxRobot robot) {
		TableView<ExamCorpusStatus> exams = robot.lookup("#corpus-dashboard-exams").queryAs(TableView.class);
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);
		Label selectedBooklet = robot.lookup("#corpus-dashboard-selected-booklet").queryAs(Label.class);

		// The first Exam is selected automatically, with all booklets in scope.
		assertEquals(fixture.completeExamStatus, exams.getSelectionModel().getSelectedItem());
		assertNull(booklets.getSelectionModel().getSelectedItem());
		assertEquals("Selected booklet: QCAA 2025 — External Assessment — All booklets", selectedBooklet.getText());

		// Selecting a booklet retains the Exam identity.
		robot.interact(() -> booklets.getSelectionModel().select(fixture.paper2Status));
		assertEquals("Selected booklet: QCAA 2025 — External Assessment — Paper 2", selectedBooklet.getText());

		// Changing Exams removes the previous booklet selection and identity.
		robot.interact(() -> exams.getSelectionModel().select(fixture.activeExamStatus));
		assertNull(booklets.getSelectionModel().getSelectedItem());
		assertEquals("Selected booklet: QCAA 2024 — External Assessment — All booklets", selectedBooklet.getText());

		// A booklet selected under the second Exam uses that Exam's identity.
		robot.interact(() -> booklets.getSelectionModel().select(fixture.activePaperStatus));
		assertEquals("Selected booklet: QCAA 2024 — External Assessment — Paper 1", selectedBooklet.getText());

		// Persistence refresh must preserve a still-valid Exam/booklet scope.
		robot.interact(() -> pane.replaceData(List.of(fixture.completeExamStatus, fixture.activeExamStatus),
				fixture.questions()));
		assertEquals("Selected booklet: QCAA 2024 — External Assessment — Paper 1", selectedBooklet.getText());

		// Clearing only the booklet selection restores all-booklets scope.
		robot.interact(() -> booklets.getSelectionModel().clearSelection());
		assertEquals("Selected booklet: QCAA 2024 — External Assessment — All booklets", selectedBooklet.getText());

		// Returning to the original Exam must not restore a stale booklet.
		robot.interact(() -> exams.getSelectionModel().select(fixture.completeExamStatus));
		assertNull(booklets.getSelectionModel().getSelectedItem());
		assertEquals("Selected booklet: QCAA 2025 — External Assessment — All booklets", selectedBooklet.getText());

		// Explicitly clearing Exam selection must remove its identity.
		robot.interact(() -> exams.getSelectionModel().clearSelection());
		assertTrue(booklets.getItems().isEmpty());
		assertEquals("Selected booklet: No Exam selected", selectedBooklet.getText());

		// Reselecting an Exam must initialise the booklet scope correctly.
		robot.interact(() -> exams.getSelectionModel().select(fixture.activeExamStatus));
		assertEquals("Selected booklet: QCAA 2024 — External Assessment — All booklets", selectedBooklet.getText());

		// Removing all Exams must not leave any selected Exam information.
		robot.interact(() -> pane.replaceData(List.of(), List.of()));
		assertNull(exams.getSelectionModel().getSelectedItem());
		assertTrue(booklets.getItems().isEmpty());
		assertEquals("Selected booklet: No Exam selected", selectedBooklet.getText());
	}

	@Test
	void selectsVisibleUnknownQuestionsForBulkResponseTypeResolution(FxRobot robot) {
		AtomicReference<List<Question>> selectedQuestions = new AtomicReference<>();
		AtomicReference<QuestionResponseType> selectedResponseType = new AtomicReference<>();
		robot.interact(() -> pane.setBulkResponseTypeHandler((questions, responseType) -> {
			selectedQuestions.set(List.copyOf(questions));
			selectedResponseType.set(responseType);
		}));
		Button selectUnknown = robot.lookup("#corpus-dashboard-select-all-unknown").queryButton();
		Button writtenResponse = robot.lookup("#corpus-dashboard-set-written-response").queryButton();
		robot.interact(selectUnknown::fire);
		assertFalse(writtenResponse.isDisable());
		robot.interact(writtenResponse::fire);
		assertEquals(1, selectedQuestions.get().size());
		assertEquals("Q18a", selectedQuestions.get().getFirst().getQuestionCode());
		assertEquals(QuestionResponseType.WRITTEN_RESPONSE, selectedResponseType.get());
	}

	@Start
	void start(Stage stage) {
		fixture = new Fixture();

		// Dashboard tests include representative mapping-review work beside ordinary
		// Exam and Question audit state.
		pane = new CorpusDashboardPane(fixture.chemistry, List.of(fixture.completeExamStatus, fixture.activeExamStatus),
				fixture.questions(), List.of(fixture.mappingCoverage));
		stage.setScene(new Scene(pane, 1100, 850));
		stage.show();
	}

	@Test
	void statusLegendUsesCompactTwoByTwoLayout(FxRobot robot) {
		HBox header = robot.lookup("#corpus-dashboard-curriculum-header").queryAs(HBox.class);
		Region curriculum = robot.lookup("#corpus-dashboard-curriculum-section").queryAs(Region.class);
		Region legend = robot.lookup("#corpus-dashboard-status-legend").queryAs(Region.class);
		GridPane grid = robot.lookup("#corpus-dashboard-status-legend-grid").queryAs(GridPane.class);
		robot.interact(() -> {
			pane.applyCss();
			pane.layout();
			assertEquals(List.of(curriculum, legend), header.getChildren());
			assertEquals(4, grid.getChildren().size());
			List<String> identifiers = List.of("assigned", "attention", "pending", "complete");
			List<String> labels = List.of("Assigned", "Outstanding work", "Awaiting finalisation", "Complete");
			List<String> colours = List.of("#dcecff", "#fae7e5", "#fff8df", "#e5f1e5");
			List<String> borders = List.of("#b0b0b0", "#c46862", "#b0b0b0", "#659b69");
			for (int index = 0; index < identifiers.size(); index++) {
				String id = identifiers.get(index);
				HBox entry = (HBox) grid.lookup("#corpus-dashboard-status-legend-" + id);
				assertNotNull(entry);
				Integer column = GridPane.getColumnIndex(entry);
				Integer row = GridPane.getRowIndex(entry);
				assertEquals(index % 2, column == null ? 0 : column.intValue());
				assertEquals(index / 2, row == null ? 0 : row.intValue());
				Region swatch = (Region) entry.getChildren().getFirst();
				Label label = (Label) entry.getChildren().get(1);
				assertEquals(labels.get(index), label.getText());
				assertEquals(24.0, swatch.getWidth(), 0.5);
				assertEquals(14.0, swatch.getHeight(), 0.5);
				assertEquals(Color.web(colours.get(index)), swatch.getBackground().getFills().getFirst().getFill());
				assertEquals(Color.web(borders.get(index)), swatch.getBorder().getStrokes().getFirst().getTopStroke());
			}

			// The larger swatches must not increase the header height.
			assertTrue(legend.getBoundsInParent().getMinX() >= curriculum.getBoundsInParent().getMaxX());
			assertTrue(legend.prefHeight(legend.getWidth()) <= curriculum.prefHeight(curriculum.getWidth()) + 1.0);
			assertTrue(header.getHeight() <= curriculum.prefHeight(curriculum.getWidth()) + 1.0);
		});
		robot.interact(() -> {

			// Empty Subjects must retain the same compact legend.
			pane.replaceData(List.of(), List.of(), List.of(), false, -1L);
			pane.applyCss();
			pane.layout();
			assertTrue(legend.isVisible());
			assertTrue(legend.isManaged());
			assertEquals(4, grid.getChildren().size());
			assertTrue(header.getHeight() <= curriculum.prefHeight(curriculum.getWidth()) + 1.0);
		});
	}

	@Test
	@SuppressWarnings("unchecked")
	void subjectSummaryDrillDownNarrowsExamBookletAndQuestionRows(FxRobot robot) {
		TableView<ExamCorpusStatus> exams = robot.lookup("#corpus-dashboard-exams").queryAs(TableView.class);
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);
		TableView<QuestionCorpusWorkItem> questions = robot.lookup("#corpus-dashboard-question-work")
				.queryAs(TableView.class);
		Button missingAnswers = robot.lookup("#corpus-dashboard-summary-missing-answer").queryButton();
		String subjectCount = missingAnswers.getText();

		// The Subject-level Missing Answers summary shows every matching
		// Question, even when the earlier selected Exam was narrower.
		robot.interact(missingAnswers::fire);
		assertTrue(exams.getItems().stream().allMatch(status -> status.questionSummary().missingAnswer() > 0));
		assertNull(exams.getSelectionModel().getSelectedItem());
		assertTrue(booklets.getItems().isEmpty());
		assertEquals(2, questions.getItems().size());
		assertTrue(questions.getItems().stream()
				.allMatch(item -> item.status().hasProblem(QuestionCorpusProblem.MISSING_ANSWER)));
		assertEquals(subjectCount, missingAnswers.getText());
	}

	@Test
	@SuppressWarnings("unchecked")
	void summaryButtonsShowAllMatchingQuestionsThenNarrowToExamAndBooklet(FxRobot robot) {

		// Add a genuinely incomplete Question in the second Exam,
		// so a Subject-wide Need attention count cannot accidentally
		// pass by showing only the first Exam.
		Question activeIncomplete = fixture.question(205, fixture.activePaper, "Q3",
				QuestionResponseType.WRITTEN_RESPONSE, false, false);
		List<Question> allQuestions = new ArrayList<>(fixture.questions());
		allQuestions.add(activeIncomplete);
		List<Question> activeQuestions = allQuestions.stream()
				.filter(question -> question.getBooklet().getId() == fixture.activePaper.getId()).toList();
		BookletCorpusStatus updatedActiveBooklet = BookletCorpusAudit.assess(fixture.activePaper, activeQuestions, null,
				true);
		ExamCorpusStatus updatedActiveExam = ExamCorpusAudit.assess(fixture.activeExam,
				new ExamAssetExpectations(2, 1, 0, 0), List.of(updatedActiveBooklet));
		List<ExamCorpusStatus> statuses = List.of(fixture.completeExamStatus, updatedActiveExam);
		robot.interact(() -> pane.replaceData(statuses, allQuestions));
		TableView<ExamCorpusStatus> exams = robot.lookup("#corpus-dashboard-exams").queryAs(TableView.class);
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);
		TableView<QuestionCorpusWorkItem> work = robot.lookup("#corpus-dashboard-question-work")
				.queryAs(TableView.class);
		ComboBox<QuestionCorpusCompletionFilter> show = robot.lookup("#corpus-dashboard-question-view")
				.queryAs(ComboBox.class);
		ComboBox<Integer> years = robot.lookup("#corpus-dashboard-filter-year").queryAs(ComboBox.class);
		Label count = robot.lookup("#corpus-dashboard-question-count").queryAs(Label.class);
		Button total = robot.lookup("#corpus-dashboard-summary-total").queryButton();
		Button attention = robot.lookup("#corpus-dashboard-summary-attention").queryButton();
		assertEquals("6 Questions", total.getText());
		assertEquals("4 Need attention", attention.getText());

		// Subject-wide All Questions must include both Exams.
		robot.interact(total::fire);
		assertEquals(QuestionCorpusCompletionFilter.ALL, show.getValue());
		assertEquals(6, work.getItems().size());
		assertEquals("Showing 6 Questions", count.getText());
		assertNull(exams.getSelectionModel().getSelectedItem());
		assertTrue(booklets.getItems().isEmpty());

		// Choosing an Exam narrows All Questions to that Exam.
		robot.interact(() -> exams.getSelectionModel().select(fixture.completeExamStatus));
		assertEquals(4, work.getItems().size());
		assertEquals("Showing 4 Questions", count.getText());

		// Choosing a booklet narrows further.
		robot.interact(() -> booklets.getSelectionModel().select(fixture.paper1Status));
		assertEquals(1, work.getItems().size());
		assertEquals(fixture.paper1.getId(), work.getItems().getFirst().question().getBooklet().getId());

		// A headline click discards the previous Exam/booklet scope.
		robot.interact(attention::fire);
		assertEquals(QuestionCorpusCompletionFilter.INCOMPLETE, show.getValue());
		assertEquals(4, work.getItems().size());
		assertEquals("Showing 4 Questions", count.getText());
		assertNull(exams.getSelectionModel().getSelectedItem());
		assertTrue(booklets.getItems().isEmpty());
		assertTrue(work.getItems().stream().anyMatch(item -> item.question().getId() == activeIncomplete.getId()));

		// A persistence refresh must preserve the Subject-wide scope.
		robot.interact(() -> pane.replaceData(statuses, allQuestions));
		assertEquals(4, work.getItems().size());
		assertNull(exams.getSelectionModel().getSelectedItem());

		// Structural filters apply to both the headline and its rows.
		robot.interact(() -> years.setValue(2024));
		assertEquals("1 Need attention", attention.getText());
		assertEquals(1, work.getItems().size());
		assertEquals(activeIncomplete.getId(), work.getItems().getFirst().question().getId());
		robot.interact(() -> years.setValue(null));
		assertEquals("4 Need attention", attention.getText());
		assertEquals(4, work.getItems().size());

		// Selecting the active Exam switches to its own incomplete work.
		robot.interact(() -> exams.getSelectionModel().select(updatedActiveExam));
		assertEquals(1, work.getItems().size());
		assertEquals("Showing 1 Questions", count.getText());
		robot.interact(() -> booklets.getSelectionModel().select(updatedActiveBooklet));
		assertEquals(1, work.getItems().size());
		assertEquals(activeIncomplete.getId(), work.getItems().getFirst().question().getId());
	}

	@Test
	void summaryRowScrollsAtNarrowWidths(FxRobot robot) {
		ScrollPane summaryScroll = robot.lookup("#corpus-dashboard-summary-scroll").queryAs(ScrollPane.class);
		Node summaryRow = robot.lookup("#corpus-dashboard-summary-row").query();
		Button missingDescriptors = robot.lookup("#corpus-dashboard-summary-missing-descriptors").queryButton();
		assertEquals(summaryRow, summaryScroll.getContent());
		assertEquals(summaryRow, missingDescriptors.getParent());
		robot.interact(() -> pane.getScene().getWindow().setWidth(820));
		WaitForAsyncUtils.waitForFxEvents();
		assertEquals(ScrollPane.ScrollBarPolicy.AS_NEEDED, summaryScroll.getHbarPolicy());
		assertEquals(ScrollPane.ScrollBarPolicy.NEVER, summaryScroll.getVbarPolicy());
		assertTrue(summaryScroll.getViewportBounds().getWidth() > 0);
		assertTrue(summaryRow.getLayoutBounds().getWidth() > summaryScroll.getViewportBounds().getWidth() + 5);
		robot.interact(() -> summaryScroll.setHvalue(summaryScroll.getHmax()));
		WaitForAsyncUtils.waitForFxEvents();
		assertEquals(summaryScroll.getHmax(), summaryScroll.getHvalue(), 0.001);
	}

	@Test
	@SuppressWarnings("unchecked")
	void totalQuestionsRestoresEmptyExamAfterSummaryDrillDown(FxRobot robot) {
		ExamCorpusStatus emptyExam = new ExamCorpusStatus(fixture.activeExam,
				new ExamAssetExpectations(null, 0, null, 0), List.of(), new QuestionCorpusSummary(0, 0, 0, 0, 0, 0, 0),
				new McqExplanationSummary(0, 0, 0), EnumSet.noneOf(ExamCorpusFinding.class));
		TableView<ExamCorpusStatus> exams = robot.lookup("#corpus-dashboard-exams").queryAs(TableView.class);
		Button missingAnswers = robot.lookup("#corpus-dashboard-summary-missing-answer").queryButton();
		Button needsAttention = robot.lookup("#corpus-dashboard-summary-attention").queryButton();
		Button totalQuestions = robot.lookup("#corpus-dashboard-summary-total").queryButton();

		// One Exam has captured Questions and another has no
		// Question or booklet records.
		robot.interact(() -> pane.replaceData(List.of(fixture.completeExamStatus, emptyExam), fixture.questions()
				.stream().filter(question -> question.getExam().getId() == fixture.completeExam.getId()).toList()));
		assertEquals(2, exams.getItems().size());
		robot.interact(missingAnswers::fire);
		assertEquals(1, exams.getItems().size());
		assertEquals(fixture.completeExam.getId(), exams.getItems().getFirst().exam().getId());
		robot.interact(totalQuestions::fire);

		// All Questions must restore the structural Exam
		// hierarchy, including the Exam with no Questions.
		assertEquals(2, exams.getItems().size());
		assertTrue(exams.getItems().stream().anyMatch(status -> status.exam().getId() == fixture.activeExam.getId()));
		robot.interact(needsAttention::fire);
		assertEquals(1, exams.getItems().size());
		robot.interact(totalQuestions::fire);
		assertEquals(2, exams.getItems().size());
		assertTrue(exams.getItems().stream().anyMatch(status -> status.exam().getId() == fixture.activeExam.getId()));
	}

	@Test
	@SuppressWarnings("unchecked")
	void unansweredMcqsAppearInExplanationWorkAndRouteToCapture(FxRobot robot) {
		ExamBooklet booklet = fixture.activePaper;
		AnswerFile explanations = new AnswerFile(950, fixture.activeExam, "Solutions",
				new SourceDocument(951, "Chemistry/2024/solutions.pdf"), true);
		Question unanswered = fixture.question(952, booklet, "1", QuestionResponseType.MULTIPLE_CHOICE, true, false);
		Question answered = fixture.question(953, booklet, "2", QuestionResponseType.MULTIPLE_CHOICE, true, false);
		answered.setAnswer(new Answer(954, "B", List.of()));
		Question explained = fixture.question(955, booklet, "3", QuestionResponseType.MULTIPLE_CHOICE, true, false);
		explained.setAnswer(new Answer(956, "C", List.of(new AnswerRegion(explanations, 1, 0.10, 0.10, 0.70, 0.20))));
		Question written = fixture.question(957, booklet, "4", QuestionResponseType.WRITTEN_RESPONSE, true, false);
		List<Question> sourceQuestions = List.of(unanswered, answered, explained, written);
		BookletCorpusStatus bookletStatus = BookletCorpusAudit.assess(booklet, sourceQuestions, explanations, true);
		ExamCorpusStatus examStatus = ExamCorpusAudit.assess(fixture.activeExam, new ExamAssetExpectations(1, 1, 1, 1),
				List.of(bookletStatus));
		AtomicReference<Question> routed = new AtomicReference<>();
		robot.interact(() -> {
			pane.setMcqExplanationCaptureHandler(routed::set);
			pane.replaceData(List.of(examStatus), sourceQuestions);
		});
		Button missingExplanations = robot.lookup("#corpus-dashboard-summary-missing-mcq-explanations").queryButton();
		assertEquals("2 Missing MCQ explanations", missingExplanations.getText());
		robot.interact(missingExplanations::fire);
		TableView<QuestionCorpusWorkItem> questions = robot.lookup("#corpus-dashboard-question-work")
				.queryAs(TableView.class);
		assertEquals(2, questions.getItems().size());
		assertEquals(Set.of(unanswered.getId(), answered.getId()),
				questions.getItems().stream().map(item -> item.question().getId()).collect(Collectors.toSet()));
		QuestionCorpusWorkItem unansweredItem = questions.getItems().stream()
				.filter(item -> item.question().getId() == unanswered.getId()).findFirst().orElseThrow();
		robot.interact(() -> questions.getSelectionModel().select(unansweredItem));
		Button selectedAction = robot.lookup("#corpus-dashboard-complete-answer").queryButton();
		assertEquals("Capture Explanation", selectedAction.getText());
		assertFalse(selectedAction.isDisabled());
		robot.interact(selectedAction::fire);
		assertNotNull(routed.get());
		assertEquals(unanswered.getId(), routed.get().getId());
		routed.set(null);
		TableView<ExamCorpusStatus> exams = robot.lookup("#corpus-dashboard-exams").queryAs(TableView.class);
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);
		robot.interact(() -> {
			exams.getSelectionModel().selectFirst();
			booklets.getSelectionModel().selectFirst();
		});
		Button bookletAction = robot.lookup("#corpus-dashboard-capture-mcq-explanations").queryButton();
		assertFalse(bookletAction.isDisabled());
		robot.interact(bookletAction::fire);
		assertNotNull(routed.get());
		assertEquals(unanswered.getId(), routed.get().getId());
	}

	@Test
	void uncapturedQuestionSummaryRemainsDistinctFromMissingContent(FxRobot robot) {
		Button missingQuestions = robot.lookup("#corpus-dashboard-summary-missing-questions").queryButton();
		Button missingContent = robot.lookup("#corpus-dashboard-summary-missing-content").queryButton();

		// The existing fixture has one uncaptured Question in Paper 2
		// and two in the ACTIVE Exam's booklet.
		assertEquals("3 Missing Questions", missingQuestions.getText());

		// Existing Question-content defects remain a separate dimension.
		assertEquals("1 Missing question content", missingContent.getText());
		assertFalse(missingQuestions.isDisable());
	}

	@Test
	@SuppressWarnings("unchecked")
	void uncapturedSummaryRespectsExamScopeAndUnknownExpectations(FxRobot robot) {
		Button missingQuestions = robot.lookup("#corpus-dashboard-summary-missing-questions").queryButton();
		ComboBox<ExamCaptureState> state = robot.lookup("#corpus-dashboard-filter-exam-state").queryAs(ComboBox.class);
		robot.interact(() -> state.setValue(ExamCaptureState.ACTIVE));
		assertEquals("2 Missing Questions", missingQuestions.getText());
		ExamBooklet unknownBooklet = new ExamBooklet(900, fixture.activeExam, "Unplanned booklet",
				new SourceDocument(901, "Chemistry/2024/unplanned.pdf"));
		BookletCorpusStatus unknownStatus = BookletCorpusAudit.assess(unknownBooklet, List.of(), null, true);
		ExamCorpusStatus updatedActiveExam = ExamCorpusAudit.assess(fixture.activeExam,
				new ExamAssetExpectations(2, 2, 0, 0), List.of(fixture.activePaperStatus, unknownStatus));
		robot.interact(
				() -> pane.replaceData(List.of(fixture.completeExamStatus, updatedActiveExam), fixture.questions()));
		assertEquals("2 Missing Questions (+1 booklet unknown)", missingQuestions.getText());

		// Changing the structural filter changes the total.
		robot.interact(() -> state.setValue(ExamCaptureState.COMPLETE));
		assertEquals("1 Missing Questions", missingQuestions.getText());
	}

	@Test
	@SuppressWarnings("unchecked")
	void unknownExpectationsRemainInMissingQuestionsDrillDown(FxRobot robot) {
		Exam unknownExam = new Exam(930, fixture.chemistry, fixture.qcaa, 2022, "Unplanned Exam",
				ExamCaptureState.ACTIVE);
		ExamBooklet unknownBooklet = new ExamBooklet(931, unknownExam, "Paper 1",
				new SourceDocument(932, "Chemistry/2022/paper1.pdf"));
		BookletCorpusStatus unknownBookletStatus = BookletCorpusAudit.assess(unknownBooklet, List.of(), null, true);
		ExamCorpusStatus unknownExamStatus = ExamCorpusAudit.assess(unknownExam, new ExamAssetExpectations(1, 1, 0, 0),
				List.of(unknownBookletStatus));
		Button missingQuestions = robot.lookup("#corpus-dashboard-summary-missing-questions").queryButton();
		TableView<ExamCorpusStatus> exams = robot.lookup("#corpus-dashboard-exams").queryAs(TableView.class);
		TableView<BookletCorpusStatus> booklets = robot.lookup("#corpus-dashboard-booklets").queryAs(TableView.class);
		ComboBox<Integer> years = robot.lookup("#corpus-dashboard-filter-year").queryAs(ComboBox.class);
		robot.interact(
				() -> pane.replaceData(List.of(fixture.completeExamStatus, unknownExamStatus), fixture.questions()));
		assertEquals("1 Missing Questions (+1 booklet unknown)", missingQuestions.getText());
		robot.interact(missingQuestions::fire);

		// Restrict the structural scope to the unknown-only Exam.
		robot.interact(() -> years.setValue(2022));
		assertEquals("0 Missing Questions (+1 booklet unknown)", missingQuestions.getText());
		assertFalse(missingQuestions.isDisable());
		assertEquals(List.of(unknownExamStatus), List.copyOf(exams.getItems()));
		assertEquals(List.of(unknownBookletStatus), List.copyOf(booklets.getItems()));
	}

	@Test
	@SuppressWarnings("unchecked")
	void unknownTypeRemainsActionableWithoutHeadlineButton(FxRobot robot) {
		assertTrue(robot.lookup("#corpus-dashboard-summary-unknown-type").tryQuery().isEmpty());
		Button needsAttention = robot.lookup("#corpus-dashboard-summary-attention").queryButton();
		TableView<QuestionCorpusWorkItem> questions = robot.lookup("#corpus-dashboard-question-work")
				.queryAs(TableView.class);
		Button selectUnknown = robot.lookup("#corpus-dashboard-select-all-unknown").queryButton();
		Button setWritten = robot.lookup("#corpus-dashboard-set-written-response").queryButton();
		robot.interact(needsAttention::fire);
		QuestionCorpusWorkItem unknown = questions.getItems().stream()
				.filter(item -> item.question().getResponseType() == QuestionResponseType.UNKNOWN).findFirst()
				.orElseThrow();
		TableColumn<QuestionCorpusWorkItem, ?> problemColumn = questions.getColumns().stream()
				.filter(column -> "Problem".equals(column.getText())).findFirst().orElseThrow();
		assertTrue(String.valueOf(problemColumn.getCellObservableValue(unknown).getValue()).contains("Unknown type"));

		// The exceptional historical-data correction path remains intact.
		assertFalse(selectUnknown.isDisable());
		robot.interact(selectUnknown::fire);
		assertTrue(questions.getSelectionModel().getSelectedItems().contains(unknown));
		assertFalse(setWritten.isDisable());
	}

	@Test
	@SuppressWarnings("unchecked")
	void unsetExpectedCountsAreShownExplicitly(FxRobot robot) {
		ExamCorpusStatus unsetExpectations = new ExamCorpusStatus(fixture.completeExam,
				new ExamAssetExpectations(null, 2, null, 1), fixture.completeExamStatus.bookletStatuses(),
				fixture.completeExamStatus.questionSummary(), fixture.completeExamStatus.mcqExplanationSummary(),
				EnumSet.noneOf(ExamCorpusFinding.class));
		robot.interact(
				() -> pane.replaceData(List.of(unsetExpectations, fixture.activeExamStatus), fixture.questions()));
		TableView<ExamCorpusStatus> exams = robot.lookup("#corpus-dashboard-exams").queryAs(TableView.class);
		TableColumn<ExamCorpusStatus, ?> questionBooklets = exams.getColumns().stream()
				.filter(column -> "Question Booklets".equals(column.getText())).findFirst().orElseThrow();
		TableColumn<ExamCorpusStatus, ?> answerBooklets = exams.getColumns().stream()
				.filter(column -> "Answer Booklets".equals(column.getText())).findFirst().orElseThrow();

		// Missing expectations remain distinguishable from zero,
		// even though the redundant summary counts have been removed.
		robot.interact(() -> {
			assertTrue(exams.getItems().contains(unsetExpectations));
			assertEquals("2 / not recorded", questionBooklets.getCellData(unsetExpectations));
			assertEquals("1 / not recorded", answerBooklets.getCellData(unsetExpectations));
		});
	}

	@SuppressWarnings({ "rawtypes", "unchecked" })
	private void assertCentredColumns(TableView<?> table) {
		for (TableColumn column : table.getColumns()) {
			TableCell cell = (TableCell) column.getCellFactory().call(column);

			// A column without the centred factory would retain JavaFX's ordinary
			// left-aligned data-cell presentation.
			assertEquals(Pos.CENTER, cell.getAlignment(), table.getId() + " — " + column.getText());
		}
	}

	private void assertDescriptorAssignment(FxRobot robot, Button action, AtomicReference<List<Question>> requested,
			List<Long> expectedIds) {
		requested.set(null);
		assertEquals(expectedIds.isEmpty(), action.isDisabled());
		robot.interact(action::fire);
		if (expectedIds.isEmpty()) {
			assertNull(requested.get());
		} else {
			assertNotNull(requested.get());
			assertEquals(expectedIds, requested.get().stream().map(Question::getId).sorted().toList());
		}
	}

	private void assertWorkflowRowState(TableView<?> table, int index, String scope, String expectedState) {
		assertTrue(index >= 0);
		TableRow<?> row = dashboardRowAt(table, index);

		// Each populated row must have exactly one workflow status.
		// This also detects stale pseudo-classes retained by reused rows.
		for (String state : List.of("attention", "pending", "clear", "assigned")) {
			PseudoClass pseudoClass = PseudoClass.getPseudoClass(scope + "-" + state);
			assertEquals(state.equals(expectedState), row.getPseudoClassStates().contains(pseudoClass),
					scope + " row " + index + ": " + state);
		}
	}

	private TableRow<?> dashboardRowAt(TableView<?> table, int index) {
		return table.lookupAll(".table-row-cell").stream()
				.filter(node -> node instanceof TableRow<?> row && row.getIndex() == index && !row.isEmpty())
				.map(node -> (TableRow<?>) node).findFirst().orElseThrow();
	}

	private Question questionWithoutDescriptor(long id, ExamBooklet booklet, String code) {
		Subtopic subtopic = new Subtopic(id + 1000, fixture.classification.getSyllabusVersion(),
				(Topic) fixture.classification.getParent(), "1.1." + id, "Unclassified Subtopic", 2);
		return new Question(id, booklet, code, "", 2, List.of(new QuestionRegion(booklet, 1, 0.10, 0.10, 0.70, 0.20)),
				subtopic, false, null, null, QuestionResponseType.WRITTEN_RESPONSE);
	}

	private static final class Fixture {

		private final Subject chemistry = new Subject(1, "Chemistry");
		private final ExamProvider qcaa = new ExamProvider(2, "QCAA");
		private final Descriptor classification = classification(chemistry, 100);
		private final Exam completeExam = new Exam(10, chemistry, qcaa, 2025, "External Assessment",
				ExamCaptureState.COMPLETE);
		private final ExamBooklet paper1 = new ExamBooklet(20, completeExam, "Paper 1",
				new SourceDocument(21, "Chemistry/2025/paper1.pdf"), ExamBookletQuestionFormat.MULTIPLE_CHOICE, 20);
		private final ExamBooklet paper2 = new ExamBooklet(22, completeExam, "Paper 2",
				new SourceDocument(23, "Chemistry/2025/paper2.pdf"), ExamBookletQuestionFormat.WRITTEN_RESPONSE, 30);
		private final AnswerFile markingGuide = new AnswerFile(24, completeExam, "Marking guide",
				new SourceDocument(25, "Chemistry/2025/answers.pdf"), true);
		private final BookletCorpusStatus paper1Status = new BookletCorpusStatus(paper1, true, markingGuide, 20, 20, 0,
				new QuestionCorpusSummary(20, 20, 0, 0, 0, 0, 0), new McqExplanationCoverage(true, 2, 1),
				EnumSet.noneOf(BookletCorpusFinding.class));
		private final BookletCorpusStatus paper2Status = new BookletCorpusStatus(paper2, true, markingGuide, 29, 34, 3,
				new QuestionCorpusSummary(34, 31, 3, 1, 2, 1, 1), new McqExplanationCoverage(true, 0, 0),
				EnumSet.of(BookletCorpusFinding.EXPECTED_TOP_LEVEL_QUESTION_COUNT_MISMATCH));
		private final ExamCorpusStatus completeExamStatus = new ExamCorpusStatus(completeExam,
				new ExamAssetExpectations(2, 2, 1, 1), List.of(paper1Status, paper2Status),
				new QuestionCorpusSummary(54, 51, 3, 1, 2, 1, 1), new McqExplanationSummary(2, 2, 1),
				EnumSet.noneOf(ExamCorpusFinding.class));
		private final Exam activeExam = new Exam(30, chemistry, qcaa, 2024, "External Assessment",
				ExamCaptureState.ACTIVE);
		private final ExamBooklet activePaper = new ExamBooklet(31, activeExam, "Paper 1",
				new SourceDocument(32, "Chemistry/2024/paper1.pdf"), ExamBookletQuestionFormat.MIXED, 10);
		private final BookletCorpusStatus activePaperStatus = new BookletCorpusStatus(activePaper, true, null, 8, 8, 0,
				new QuestionCorpusSummary(8, 8, 0, 0, 0, 0, 0), new McqExplanationCoverage(false, 0, 0),
				EnumSet.of(BookletCorpusFinding.EXPECTED_TOP_LEVEL_QUESTION_COUNT_MISMATCH));
		private final ExamCorpusStatus activeExamStatus = new ExamCorpusStatus(activeExam,
				new ExamAssetExpectations(2, 1, 0, 0), List.of(activePaperStatus),
				new QuestionCorpusSummary(8, 8, 0, 0, 0, 0, 0), new McqExplanationSummary(0, 0, 0),
				EnumSet.of(ExamCorpusFinding.EXPECTED_QUESTION_BOOKLET_COUNT_MISMATCH));

		// Mapping coverage deliberately contains unresolved work so the Dashboard test
		// can prove that it remains separate from ordinary Question completeness.
		private final SyllabusVersion historicalSyllabus = new SyllabusVersion(400, chemistry, "2019", false);
		private final SyllabusVersion currentSyllabus = new SyllabusVersion(401, chemistry, "2025", true);
		private final CurriculumMappingCoverage mappingCoverage = new CurriculumMappingCoverage(historicalSyllabus,
				currentSyllabus, new CurriculumMappingLevelCoverage(CurriculumLevel.DESCRIPTOR, 10, 6, 1, 2, 1, 0),
				new CurriculumMappingLevelCoverage(CurriculumLevel.SUBTOPIC, 5, 3, 1, 1, 0, 2));

		private static Descriptor classification(Subject subject, long baseId) {
			SyllabusVersion syllabus = new SyllabusVersion(baseId, subject, "2025", true);
			Unit unit = new Unit(baseId + 1, syllabus, "1", "Unit 1", 1);
			Topic topic = new Topic(baseId + 2, syllabus, unit, "1.1", "Topic 1", 1);

			// Dashboard tests need only one valid persisted classification shared by
			// their representative Chemistry Questions.
			return new Descriptor(baseId + 3, syllabus, topic, "1.1.1", "Descriptor", 1);
		}

		private Question question(long id, ExamBooklet booklet, String code, QuestionResponseType responseType,
				boolean contentCaptured, boolean sharedContextRequired) {
			List<QuestionRegion> regions = contentCaptured
					? List.of(new QuestionRegion(booklet, 1, 0.10, 0.10, 0.70, 0.20))
					: List.of();
			int marks = responseType == QuestionResponseType.MULTIPLE_CHOICE ? 1 : 2;

			// Representative Questions drive the operational work table independently
			// of the larger aggregate counts used to exercise Exam/booklet presentation.
			return new Question(id, booklet, code, "", marks, regions, classification, sharedContextRequired, null,
					null, responseType);
		}

		private List<Question> questions() {
			Question completeMcq = question(200, paper1, "Q1", QuestionResponseType.MULTIPLE_CHOICE, true, false);
			completeMcq.setAnswer(new Answer(300, "A", List.of()));
			Question missingContent = question(201, paper2, "Q7", QuestionResponseType.WRITTEN_RESPONSE, false, false);
			Question missingAnswer = question(202, paper2, "Q12", QuestionResponseType.WRITTEN_RESPONSE, true, false);
			Question unknownShared = question(203, paper2, "Q18a", QuestionResponseType.UNKNOWN, true, true);
			Question activeComplete = question(204, activePaper, "Q2", QuestionResponseType.MULTIPLE_CHOICE, true,
					false);
			activeComplete.setAnswer(new Answer(301, "B", List.of()));
			return List.of(unknownShared, activeComplete, missingAnswer, completeMcq, missingContent);
		}
	}
}
