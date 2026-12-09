package au.edu.eq.questionbank.ui.audit;

import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.stream.Collectors;

import au.edu.eq.questionbank.diagnostics.DashboardPerformanceScope;
import au.edu.eq.questionbank.model.Exam;
import au.edu.eq.questionbank.model.ExamAssetExpectations;
import au.edu.eq.questionbank.model.ExamBooklet;
import au.edu.eq.questionbank.model.ExamCaptureState;
import au.edu.eq.questionbank.model.ExamProvider;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.QuestionResponseType;
import au.edu.eq.questionbank.model.QuestionSourceOrder;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.service.audit.BookletCorpusFinding;
import au.edu.eq.questionbank.service.audit.BookletCorpusStatus;
import au.edu.eq.questionbank.service.audit.ExamApplicabilityReview;
import au.edu.eq.questionbank.service.audit.ExamCorpusStatus;
import au.edu.eq.questionbank.service.audit.McqExplanationCoverage;
import au.edu.eq.questionbank.service.audit.QuestionCorpusAudit;
import au.edu.eq.questionbank.service.audit.QuestionCorpusCompletionFilter;
import au.edu.eq.questionbank.service.audit.QuestionCorpusFilter;
import au.edu.eq.questionbank.service.audit.QuestionCorpusProblem;
import au.edu.eq.questionbank.service.audit.QuestionCorpusQueue;
import au.edu.eq.questionbank.service.audit.QuestionCorpusSummary;
import au.edu.eq.questionbank.service.audit.QuestionCorpusWorkItem;
import au.edu.eq.questionbank.service.curriculum.CurriculumMappingCoverage;
import au.edu.eq.questionbank.service.curriculum.CurriculumMappingLevelCoverage;
import javafx.beans.binding.Bindings;
import javafx.beans.property.ReadOnlyObjectWrapper;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.ListChangeListener;
import javafx.css.PseudoClass;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.ScrollBar;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SelectionMode;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TableCell;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableRow;
import javafx.scene.control.TableView;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;

/**
 * Displays the operational Exam -> booklet -> Question Corpus Dashboard.
 */
public final class CorpusDashboardPane extends VBox {

	private static final double SPACING = 8.0;
	private static final Insets PADDING = new Insets(10);
	private static final double EXAM_TABLE_HEIGHT = 190.0;
	private static final double BOOKLET_TABLE_HEIGHT = 190.0;
	private static final double QUESTION_TABLE_HEIGHT = 180.0;
	private static final double BOOKLETS_SECTION_MIN_WIDTH = 360.0;
	private static final double EXAMS_SECTION_MIN_WIDTH = 340.0;
	private static final PseudoClass BOOKLET_ROW_ATTENTION = PseudoClass.getPseudoClass("booklet-attention");
	private static final PseudoClass BOOKLET_ROW_CLEAR = PseudoClass.getPseudoClass("booklet-clear");
	private static final PseudoClass EXAM_ROW_ATTENTION = PseudoClass.getPseudoClass("exam-attention");
	private static final PseudoClass EXAM_ROW_CLEAR = PseudoClass.getPseudoClass("exam-clear");
	private static final PseudoClass QUESTION_ROW_ATTENTION = PseudoClass.getPseudoClass("question-attention");
	private static final PseudoClass QUESTION_ROW_CLEAR = PseudoClass.getPseudoClass("question-clear");
	private static final PseudoClass BOOKLET_ROW_PENDING = PseudoClass.getPseudoClass("booklet-pending");
	private static final PseudoClass EXAM_ROW_PENDING = PseudoClass.getPseudoClass("exam-pending");

	// Booklet scope must retain at least several immediately visible rows even when
	// the dialog is vertically constrained.
	private static final double BOOKLET_TABLE_MAX_HEIGHT = 280.0;
	private static final double BOOKLET_TABLE_MIN_HEIGHT = 125.0;
	private static final PseudoClass EXAM_ROW_ASSIGNED = PseudoClass.getPseudoClass("exam-assigned");

	// Corpus and curriculum snapshots.
	private boolean curriculumAvailable;
	private List<ExamCorpusStatus> examStatuses;

	// Curriculum mapping review is a Subject-level reporting dimension independent
	// of ordinary Question and Exam completeness.
	private List<CurriculumMappingCoverage> mappingCoverages;
	private List<Question> questions;
	private final Subject workingSubject;

	// Dashboard filters and workflow state.
	private boolean applicabilityReviewChangeInProgress;
	private boolean changingQuestionFilter;
	private boolean changingScopeFilters;
	private boolean examLifecycleChangeInProgress;
	private boolean mcqExplanationFilterActive;
	private boolean refreshingExamTable;
	private QuestionCorpusProblem selectedQuestionProblem;
	private boolean subjectWideQuestionWork;
	private boolean summaryQuestionFilterActive;
	private boolean uncapturedQuestionFilterActive;

	// Dashboard layout sections.
	private StackPane bookletsSection;
	private ScrollPane examEmptyStateScroll;
	private VBox examOperationalContent;
	private StackPane questionWorkSection;

	// Controls and initial workflow state (initialisation order retained).
	private final ComboBox<ExamProvider> providerBox = new ComboBox<>();
	private final ComboBox<Integer> yearBox = new ComboBox<>();
	private final ComboBox<ExamCaptureState> examStateBox = new ComboBox<>();
	private final Button clearFiltersButton = new Button("Clear");
	private final Button totalQuestionsButton = new Button();
	private final Button needsAttentionButton = new Button();
	private final Button missingContentButton = new Button();
	private final Button missingAnswerButton = new Button();
	private final Button missingDescriptorButton = new Button();
	private final Button missingQuestionsButton = new Button();
	private final Button sharedContextButton = new Button();
	private final TableView<ExamCorpusStatus> examTable = new TableView<>();
	private final Label selectedExamCountsLabel = new Label();
	private final TableView<BookletCorpusStatus> bookletTable = new TableView<>();
	private final Label selectedBookletLabel = new Label();
	private final Label bookletWarningLabel = new Label();
	private final ComboBox<QuestionCorpusCompletionFilter> questionViewBox = new ComboBox<>();
	private final Label questionResultCountLabel = new Label();
	private final TableView<QuestionCorpusWorkItem> questionTable = new TableView<>();
	private final Button selectAllUnknownButton = new Button("Select all unknown shown");
	private final Button setSelectedMultipleChoiceButton = new Button("Set selected: Multiple choice");
	private final Button setSelectedWrittenResponseButton = new Button("Set selected: Written");
	private final Label mcqExplanationCoverageLabel = new Label();
	private BiConsumer<List<Question>, QuestionResponseType> bulkResponseTypeHandler = (_, _) -> {
	};
	private final Button manageExamAssetsButton = new Button("Manage Exam / Assets");
	private BiConsumer<Exam, ExamBooklet> examAssetsHandler = (_, _) -> {
	};
	private Consumer<Question> answerCaptureHandler = _ -> {
	};
	private final Button captureQuestionsButton = new Button("Capture Questions");
	private final Button captureAnswersButton = new Button("Capture Answers");
	private final Button completeSelectedQuestionButton = new Button("Complete Selected Question");
	private Consumer<ExamBooklet> newQuestionCaptureHandler = _ -> {
	};
	private Consumer<Question> questionCorrectionHandler = _ -> {
	};
	private final Button addExamButton = new Button("Add Exam");
	private Runnable addExamHandler = () -> {
	};
	private final Label noExamsLabel = new Label("No Exams have been added.");
	private final Button completeSelectedAnswerButton = new Button("Complete Selected Answer");
	private final Button inspectBookletQuestionsButton = new Button("Inspect Questions");
	private final Button inspectExamQuestionsButton = new Button("Inspect Questions");
	private BiConsumer<Exam, ExamBooklet> questionInspectionHandler = (_, _) -> {
	};
	private Consumer<Question> bookletQuestionCorrectionHandler = _ -> {
	};
	private BiConsumer<ExamBooklet, Boolean> applicabilityReviewHandler = (_, _) -> {
	};
	private Set<Long> reviewedBookletIds = Set.of();
	private final Button assignDescriptorsButton = new Button("Assign Descriptors");
	private final Button assignQuestionWorkDescriptorsButton = new Button("Assign Descriptors");
	private Consumer<ExamBooklet> descriptorAssignmentHandler = _ -> {
	};
	private Consumer<List<Question>> questionWorkDescriptorAssignmentHandler = _ -> {
	};
	private final Label curriculumMappingSummaryLabel = new Label();
	private final Button addCurriculumButton = new Button("+");
	private Runnable addCurriculumHandler = () -> {
	};
	private final Button mapCurriculumButton = new Button("Map Curriculum");
	private Runnable mapCurriculumHandler = () -> {
	};
	private final Button examLifecycleButton = new Button("Mark Complete");
	private BiConsumer<Exam, ExamCaptureState> examLifecycleHandler = (_, _) -> {
	};
	private final Button captureMcqExplanationsButton = new Button("Capture MCQ Explanations");
	private Consumer<Question> mcqExplanationCaptureHandler = _ -> {
	};
	private final Button missingMcqExplanationButton = new Button();
	private final Label examLifecycleProgressLabel = new Label("Updating Exam state...");
	private final ProgressIndicator examLifecycleProgressIndicator = new ProgressIndicator();
	private final HBox examLifecycleProgressRow = new HBox(SPACING);
	private Long assignmentExamId;
	private final Button createContributorAssignmentButton = new Button("Create Contributor Assignment");
	private Consumer<Exam> createContributorAssignmentHandler = _ -> {
	};
	private final Button closeContributorAssignmentButton = new Button("Close Work Package");
	private Consumer<Exam> closeContributorAssignmentHandler = _ -> {
	};
	private Map<Long, String> coordinatorExamLocks = Map.of();
	private boolean importedSubjectReadOnly;
	private Set<Long> contributorBaselineQuestionIds = Set.of();
	private HBox curriculumHeader;
	private Set<Long> contributorBaselineAnswerIds = Set.of();
	private boolean authorityRefreshPending;

	/**
	 * Creates a Subject-scoped operational Dashboard from one persistence snapshot.
	 * <p>
	 * This compatibility constructor assumes curriculum is available for the
	 * Working Subject.
	 *
	 * @param workingSubject   authoritative application Subject
	 * @param examStatuses     structural Exam audit state
	 * @param questions        current Question corpus
	 * @param mappingCoverages curriculum mapping-review coverage
	 */
	public CorpusDashboardPane(Subject workingSubject, List<ExamCorpusStatus> examStatuses, List<Question> questions,
			List<CurriculumMappingCoverage> mappingCoverages) {

		// Existing callers predate explicit curriculum-presence reporting and therefore
		// retain their previous non-empty curriculum presentation.
		this(workingSubject, examStatuses, questions, mappingCoverages, true);
	}

	/**
	 * Creates a Subject-scoped operational Dashboard from one persistence snapshot.
	 *
	 * @param workingSubject      authoritative application Subject
	 * @param examStatuses        structural Exam audit state
	 * @param questions           current Question corpus
	 * @param mappingCoverages    curriculum mapping-review coverage
	 * @param curriculumAvailable whether at least one curriculum version exists for
	 *                            the Subject
	 */
	public CorpusDashboardPane(Subject workingSubject, List<ExamCorpusStatus> examStatuses, List<Question> questions,
			List<CurriculumMappingCoverage> mappingCoverages, boolean curriculumAvailable) {
		if (workingSubject == null) {
			throw new NullPointerException("workingSubject");
		}

		// Working Subject remains authoritative application state for calculated Exam,
		// Question and curriculum-mapping snapshots.
		this.workingSubject = workingSubject;
		this.examStatuses = statusesForWorkingSubject(examStatuses);
		this.questions = questionsForWorkingSubject(questions);
		this.mappingCoverages = mappingCoveragesForWorkingSubject(mappingCoverages);
		this.curriculumAvailable = curriculumAvailable;
		configureControls();
		configureActions();
		buildContent();
		populateFilterOptions();
		refreshDashboard();
	}

	CorpusDashboardPane(Subject workingSubject, List<ExamCorpusStatus> examStatuses, List<Question> questions) {

		// Existing callers without mapping information retain an explicit
		// not-applicable mapping-review state.
		this(workingSubject, examStatuses, questions, List.of());
	}

	/**
	 * Prepares this Dashboard for a contributor assignment transition without
	 * reconstructing its layout.
	 *
	 * <p>
	 * Previous ownership permissions and operational selections are invalidated
	 * immediately. The Dashboard remains disabled until the application publishes
	 * the replacement persistence and authority snapshot.
	 *
	 * @param examId next assigned Exam ID, or null when no assignment remains
	 * @throws IllegalArgumentException if a supplied Exam ID is non-positive
	 */
	public void beginContributorAssignmentRefresh(Long examId) {
		if (examId != null && examId < 1) {
			throw new IllegalArgumentException("Assignment Exam ID must be positive");
		}
		setDisable(true);
		restrictUntilAuthorityRefresh();
		assignmentExamId = examId;
		contributorBaselineQuestionIds = Set.of();
		contributorBaselineAnswerIds = Set.of();
		if (examId == null) {

			// Historical contributor records must not become ordinary work
			// merely because the final active assignment has ended.
			examStatuses = List.of();
			questions = List.of();
		}
		examTable.getSelectionModel().clearSelection();
		bookletTable.getSelectionModel().clearSelection();
		questionTable.getSelectionModel().clearSelection();
		changingScopeFilters = true;
		try {
			populateFilterOptions();
		} finally {
			changingScopeFilters = false;
		}
		clearFilters();
	}

	/**
	 * Mounts this Dashboard's existing Curriculum controls and status legend in an
	 * external application header without duplicating their state or handlers. A
	 * standalone Dashboard retains both sections until this method is called.
	 *
	 * @param destination host for the Curriculum and status legend sections
	 * @throws NullPointerException if the destination is null
	 */
	public void moveCurriculumSectionTo(StackPane destination) {
		Objects.requireNonNull(destination, "destination");
		if (curriculumHeader.getParent() == destination) {
			return;
		}

		// Transfer both sections together so the legend remains beside Curriculum.
		getChildren().remove(curriculumHeader);
		destination.getChildren().setAll(curriculumHeader);
	}

	/**
	 * Replaces the persistence-derived Dashboard data while preserving valid
	 * selections, filters and the existing Dashboard layout.
	 *
	 * @param updatedStatuses            refreshed Exam audit state
	 * @param updatedQuestions           refreshed Question corpus
	 * @param updatedMappingCoverages    refreshed curriculum mapping coverage
	 * @param updatedCurriculumAvailable whether curriculum is available
	 * @param preferredQuestionId        Question to select when visible, or a
	 *                                   non-positive value to preserve the existing
	 *                                   selection
	 */
	public void replaceData(List<ExamCorpusStatus> updatedStatuses, List<Question> updatedQuestions,
			List<CurriculumMappingCoverage> updatedMappingCoverages, boolean updatedCurriculumAvailable,
			long preferredQuestionId) {
		Long selectedExamId = selectedExamId();
		Long selectedBookletId = selectedBookletId();
		Long providerId = providerBox.getValue() == null ? null : providerBox.getValue().getId();
		Integer year = yearBox.getValue();
		ExamCaptureState examState = examStateBox.getValue();
		Set<Long> selectedQuestionIds = questionTable.getSelectionModel().getSelectedItems().stream()
				.map(item -> item.question().getId()).collect(Collectors.toSet());
		Map<ScrollBar, Double> scrollPositions = captureTableScrollPositions();

		// Replace the data without reconstructing the Dashboard
		// or its adjustable split panes.
		examStatuses = statusesForWorkingSubject(updatedStatuses);
		questions = questionsForWorkingSubject(updatedQuestions);
		mappingCoverages = mappingCoveragesForWorkingSubject(updatedMappingCoverages);
		curriculumAvailable = updatedCurriculumAvailable;
		changingScopeFilters = true;
		try {
			populateFilterOptions();
			providerBox.setValue(providerId == null ? null
					: providerBox.getItems().stream().filter(provider -> provider.getId() == providerId.longValue())
							.findFirst().orElse(null));
			yearBox.setValue(year != null && yearBox.getItems().contains(year) ? year : null);
			examStateBox.setValue(examState != null && examStateBox.getItems().contains(examState) ? examState : null);
		} finally {
			changingScopeFilters = false;
		}
		updateAddExamActionState();
		refreshSummaryControls();
		refreshCurriculumMappingSummary();
		refreshExamTable(selectedExamId, selectedBookletId);
		refreshQuestionWork();
		restoreTableScrollPositions(scrollPositions);

		// An explicitly requested Question takes precedence over
		// the previous selection after a correction workflow.
		QuestionCorpusWorkItem preferred = preferredQuestionId > 0
				? questionTable.getItems().stream().filter(item -> item.question().getId() == preferredQuestionId)
						.findFirst().orElse(null)
				: null;
		if (preferred != null) {
			questionTable.getSelectionModel().select(preferred);
			questionTable.scrollTo(preferred);
		} else {

			// Preserve every selected Question that still exists
			// within the refreshed display scope.
			for (QuestionCorpusWorkItem item : questionTable.getItems()) {
				if (selectedQuestionIds.contains(item.question().getId())) {
					questionTable.getSelectionModel().select(item);
				}
			}
		}
		updateBulkActionState();
		updateQuestionActionState();
	}

	/**
	 * Replaces the persistence-derived Dashboard data while retaining the current
	 * curriculum-availability state.
	 *
	 * @param updatedStatuses         refreshed Exam audit state
	 * @param updatedQuestions        refreshed Question corpus
	 * @param updatedMappingCoverages refreshed curriculum mapping coverage
	 * @param preferredQuestionId     Question to restore when still visible, or a
	 *                                non-positive value for no preferred Question
	 */
	public void replaceData(List<ExamCorpusStatus> updatedStatuses, List<Question> updatedQuestions,
			List<CurriculumMappingCoverage> updatedMappingCoverages, long preferredQuestionId) {

		// Callers that do not publish curriculum-presence information retain the
		// current
		// value from the Dashboard generation already on screen.
		replaceData(updatedStatuses, updatedQuestions, updatedMappingCoverages, curriculumAvailable,
				preferredQuestionId);
	}

	/**
	 * Temporarily restricts Dashboard operations while fresh authority information
	 * is being acquired.
	 *
	 * <p>
	 * The existing assignment indicators and displayed data remain visible. Exam
	 * asset navigation remains unavailable until a replacement authority snapshot
	 * has been published.
	 */
	public void restrictUntilAuthorityRefresh() {
		applyReadOnlyContext(coordinatorExamLocks, true, true);
	}

	/**
	 * Supplies the application-owned action for adding curriculum to the current
	 * Working Subject.
	 *
	 * @param handler operation that opens curriculum creation
	 * @throws NullPointerException if {@code handler} is {@code null}
	 */
	public void setAddCurriculumHandler(Runnable handler) {
		if (handler == null) {
			throw new NullPointerException("handler");
		}

		// Curriculum creation remains application-owned because it opens the existing
		// authoring workflow and refreshes authoritative persistence afterwards.
		addCurriculumHandler = handler;
	}

	/**
	 * Supplies the application-owned route for creating the first Exam for the
	 * current Subject.
	 *
	 * @param handler operation that opens the normal Exam / Assets New Exam
	 *                workflow
	 */
	public void setAddExamHandler(Runnable handler) {
		if (handler == null) {
			throw new NullPointerException("handler");
		}

		// Dashboard onboarding delegates to Exam / Assets rather than introducing a
		// second Exam-creation implementation.
		addExamHandler = handler;
	}

	/**
	 * Supplies the application-owned route for completing ordinary Answer work for
	 * a selected Question.
	 *
	 * @param handler operation receiving the Question whose Answer work should open
	 * @throws NullPointerException if {@code handler} is {@code null}
	 */
	public void setAnswerCaptureHandler(Consumer<Question> handler) {
		if (handler == null) {
			throw new NullPointerException("handler");
		}

		// Answer capture remains application-owned because it coordinates the shared
		// PDF workspace and capture lifecycle.
		answerCaptureHandler = handler;
	}

	/**
	 * Prevents duplicate review changes while background persistence and the
	 * subsequent Dashboard refresh are running.
	 *
	 * @param inProgress whether a review change is underway
	 */
	public void setApplicabilityReviewChangeInProgress(boolean inProgress) {
		applicabilityReviewChangeInProgress = inProgress;
		bookletTable.refresh();
		updateExamLifecycleActionState();
	}

	/**
	 * Supplies the application-owned persistence action for an explicit booklet
	 * applicability-review confirmation or clearing action.
	 *
	 * @param handler receives the selected booklet and requested state
	 */
	public void setApplicabilityReviewHandler(BiConsumer<ExamBooklet, Boolean> handler) {
		if (handler == null) {
			throw new NullPointerException("handler");
		}
		applicabilityReviewHandler = handler;
	}

	/**
	 * Replaces the explicit persisted review confirmations shown by the current
	 * Dashboard generation.
	 *
	 * @param reviewedIds booklet IDs with persisted confirmations
	 */
	public void setApplicabilityReviewState(Set<Long> reviewedIds) {
		if (reviewedIds == null) {
			throw new NullPointerException("reviewedIds");
		}
		reviewedBookletIds = Set.copyOf(reviewedIds);

		// Both status tables and lifecycle readiness depend on these IDs.
		examTable.refresh();
		refreshExamRowStyles();
		bookletTable.refresh();
		refreshBookletRowStyles();
		updateExamLifecycleActionState();
	}

	/**
	 * Restricts the Dashboard to one assigned Exam, or restores ordinary mode.
	 *
	 * <p>
	 * The restriction applies to Exam lists, summary counts, Question Work,
	 * structural actions and Exam lifecycle actions. Ordinary filters cannot
	 * broaden it. Republishing an unchanged scope preserves existing filters.
	 *
	 * @param examId assigned local Exam ID, or null for ordinary mode
	 * @throws IllegalArgumentException if the Exam is not in this Dashboard
	 */
	public void setAssignmentExamScope(Long examId) {
		if (examId != null) {
			if (examId.longValue() < 1) {
				throw new IllegalArgumentException("Assignment Exam ID must be positive");
			}
			boolean exists = examStatuses.stream().anyMatch(status -> status.exam().getId() == examId.longValue());
			if (!exists) {
				throw new IllegalArgumentException("Assigned Exam is unavailable on the Dashboard: " + examId);
			}
		}
		if (Objects.equals(assignmentExamId, examId)) {
			return;
		}
		assignmentExamId = examId;
		addCurriculumButton.setDisable(importedSubjectReadOnly || assignmentExamId != null);
		changingScopeFilters = true;
		try {
			populateFilterOptions();
		} finally {
			changingScopeFilters = false;
		}
		clearFilters();
	}

	/**
	 * Supplies Question correction initiated through a selected Question booklet's
	 * Capture Questions action.
	 *
	 * <p>
	 * The application must scope subsequent incomplete-Question navigation to the
	 * same persisted booklet.
	 *
	 * @param handler operation receiving the first outstanding Question belonging
	 *                to the selected booklet
	 * @throws NullPointerException if handler is null
	 */
	public void setBookletQuestionCorrectionHandler(Consumer<Question> handler) {
		bookletQuestionCorrectionHandler = Objects.requireNonNull(handler, "handler");
	}

	/**
	 * Supplies the persistence action for resolving the response type of selected
	 * Questions in bulk.
	 *
	 * @param handler operation receiving the selected Questions and replacement
	 *                response type
	 * @throws NullPointerException if {@code handler} is {@code null}
	 */
	public void setBulkResponseTypeHandler(BiConsumer<List<Question>, QuestionResponseType> handler) {
		if (handler == null) {
			throw new NullPointerException("handler");
		}

		// Bulk UNKNOWN resolution remains an existing operational Dashboard feature.
		bulkResponseTypeHandler = handler;
	}

	/**
	 * Sets the coordinator action that closes an active Exam assignment without
	 * receiving a contribution.
	 *
	 * @param handler receives the selected locked Exam
	 * @throws NullPointerException if handler is null
	 */
	public void setCloseContributorAssignmentHandler(Consumer<Exam> handler) {
		closeContributorAssignmentHandler = Objects.requireNonNull(handler, "handler");
	}

	/**
	 * Supplies the immutable Answer identities from the issued assignment.
	 * Republishing unchanged identities preserves current Question Work selections.
	 *
	 * @param answerIds positive local Answer identifiers
	 * @throws NullPointerException     if the set or an element is null
	 * @throws IllegalArgumentException if an identifier is not positive
	 */
	public void setContributorBaselineAnswerIds(Set<Long> answerIds) {
		Objects.requireNonNull(answerIds, "answerIds");
		for (Long id : answerIds) {
			Objects.requireNonNull(id, "answerIds element");
			if (id < 1) {
				throw new IllegalArgumentException("Answer IDs must be positive");
			}
		}
		Set<Long> replacement = Set.copyOf(answerIds);
		if (contributorBaselineAnswerIds.equals(replacement)) {
			return;
		}
		contributorBaselineAnswerIds = replacement;
		refreshQuestionWork();
	}

	/**
	 * Supplies the existing Questions included in the selected assignment baseline.
	 * <p>
	 * Coordinator-owned metadata remains read-only. Eligible empty issued Questions
	 * may receive their initial body content. Questions created after assignment
	 * installation retain their permitted capture actions. Republishing unchanged
	 * identities preserves current Question Work selections.
	 *
	 * @param questionIds local IDs of coordinator-issued Questions
	 * @throws NullPointerException     if the set or an element is null
	 * @throws IllegalArgumentException if an ID is not positive
	 */
	public void setContributorBaselineQuestionIds(Set<Long> questionIds) {
		Objects.requireNonNull(questionIds, "questionIds");
		for (Long id : questionIds) {
			Objects.requireNonNull(id, "questionIds element");
			if (id < 1) {
				throw new IllegalArgumentException("Question IDs must be positive");
			}
		}
		Set<Long> replacement = Set.copyOf(questionIds);
		if (contributorBaselineQuestionIds.equals(replacement)) {
			return;
		}
		contributorBaselineQuestionIds = replacement;
		refreshQuestionWork();
	}

	/**
	 * Supplies the coordinator-owned operation for issuing a whole-Exam contributor
	 * assignment.
	 *
	 * <p>
	 * The Dashboard supplies the selected Exam. The application handles contributor
	 * details, destination selection and package issuance.
	 *
	 * @param handler operation receiving the selected Exam
	 * @throws NullPointerException if handler is null
	 */
	public void setCreateContributorAssignmentHandler(Consumer<Exam> handler) {
		createContributorAssignmentHandler = Objects.requireNonNull(handler, "handler");
	}

	/**
	 * Supplies the existing Search workflow used to assign missing Descriptors
	 * within the selected Question booklet.
	 *
	 * @param handler operation receiving the authoritative selected booklet
	 * @throws NullPointerException if handler is null
	 */
	public void setDescriptorAssignmentHandler(Consumer<ExamBooklet> handler) {
		descriptorAssignmentHandler = Objects.requireNonNull(handler, "handler");
	}

	/**
	 * Supplies the application-owned route into Exam / Assets for the selected Exam
	 * and optional Question booklet.
	 *
	 * @param handler operation receiving the Exam and selected booklet context
	 * @throws NullPointerException if {@code handler} is {@code null}
	 */
	public void setExamAssetsHandler(BiConsumer<Exam, ExamBooklet> handler) {
		if (handler == null) {
			throw new NullPointerException("handler");
		}

		// Structural correction is owned by the existing Exam/Assets workspace.
		examAssetsHandler = handler;
	}

	/**
	 * Shows or clears the busy state for an application-owned Exam lifecycle
	 * operation.
	 *
	 * @param inProgress {@code true} while lifecycle persistence and Dashboard
	 *                   refresh are running
	 */
	public void setExamLifecycleChangeInProgress(boolean inProgress) {
		examLifecycleChangeInProgress = inProgress;
		setVisibleAndManaged(examLifecycleProgressRow, inProgress);

		// Lifecycle readiness remains authoritative when idle. While the operation is
		// running, the same action is locked to prevent duplicate persistence requests.
		updateExamLifecycleActionState();
	}

	/**
	 * Supplies the application-owned Exam lifecycle persistence action.
	 *
	 * @param handler operation receiving the selected Exam and requested
	 *                replacement lifecycle state
	 * @throws NullPointerException if {@code handler} is {@code null}
	 */
	public void setExamLifecycleHandler(BiConsumer<Exam, ExamCaptureState> handler) {
		if (handler == null) {
			throw new NullPointerException("handler");
		}

		// Dashboard selection identifies the Exam directly; lifecycle must not depend
		// on whichever booklet happens to be active in Capture.
		examLifecycleHandler = handler;
	}

	/**
	 * Supplies the application-owned action for reviewing curriculum mappings for
	 * the current Working Subject.
	 *
	 * @param handler operation that opens curriculum mapping review
	 * @throws NullPointerException if {@code handler} is {@code null}
	 */
	public void setMapCurriculumHandler(Runnable handler) {
		if (handler == null) {
			throw new NullPointerException("handler");
		}

		// Mapping review remains application-owned because it opens the existing
		// persistence-backed review workflow.
		mapCurriculumHandler = handler;
	}

	/**
	 * Supplies the application-owned route into existing MCQ explanation capture.
	 *
	 * @param handler operation receiving the first missing explanation Question to
	 *                open
	 * @throws NullPointerException if {@code handler} is {@code null}
	 */
	public void setMcqExplanationCaptureHandler(Consumer<Question> handler) {
		if (handler == null) {
			throw new NullPointerException("handler");
		}

		// Dashboard identifies explanation work, while AnswerCapturePane remains the
		// single owner of Answer-region editing and persistence.
		mcqExplanationCaptureHandler = handler;
	}

	/**
	 * Supplies the application-owned route for starting new Question capture for a
	 * selected Question booklet.
	 *
	 * @param handler operation receiving the booklet in which capture should start
	 * @throws NullPointerException if {@code handler} is {@code null}
	 */
	public void setNewQuestionCaptureHandler(Consumer<ExamBooklet> handler) {
		if (handler == null) {
			throw new NullPointerException("handler");
		}

		// New Question capture is booklet-level work because no Question row exists yet
		// for source Questions that have not been captured.
		newQuestionCaptureHandler = handler;
	}

	/**
	 * Supplies the general Question correction route.
	 *
	 * <p>
	 * The booklet callback initially shares this route for callers that have not
	 * installed a specialised booklet-entry handler.
	 *
	 * @param handler general Question correction operation
	 * @throws NullPointerException if handler is null
	 */
	public void setQuestionCorrectionHandler(Consumer<Question> handler) {
		Objects.requireNonNull(handler, "handler");
		questionCorrectionHandler = handler;
		bookletQuestionCorrectionHandler = handler;
	}

	/**
	 * Supplies the application-owned route into Question Search for a selected Exam
	 * or Question booklet.
	 *
	 * @param handler operation receiving the selected Exam and optional booklet;
	 *                {@code null} booklet means Exam-wide inspection
	 * @throws NullPointerException if {@code handler} is {@code null}
	 */
	public void setQuestionInspectionHandler(BiConsumer<Exam, ExamBooklet> handler) {
		if (handler == null) {
			throw new NullPointerException("handler");
		}

		// Dashboard owns the structural selection; Search owns retrieval and
		// inspection once that explicit scope has been handed off.
		questionInspectionHandler = handler;
	}

	/**
	 * Supplies the Search workflow for the missing-Descriptor Questions currently
	 * displayed in QUESTION WORK, potentially spanning several Exams and booklets.
	 *
	 * @param handler operation receiving an immutable snapshot of displayed
	 *                Questions that need Descriptors, independent of row selection
	 * @throws NullPointerException if handler is null
	 */
	public void setQuestionWorkDescriptorAssignmentHandler(Consumer<List<Question>> handler) {
		questionWorkDescriptorAssignmentHandler = Objects.requireNonNull(handler, "handler");
	}

	/**
	 * Applies authoritative read-only presentation to the Dashboard.
	 *
	 * <p>
	 * Active coordinator assignments are recorded by Exam ID. Imported Subjects are
	 * read-only throughout their Exam hierarchy. Searching, inspection, filtering
	 * and navigation remain subject to the applicable authority.
	 *
	 * Publishing this context completes any pending authority refresh.
	 *
	 * @param lockedExams     active Exam IDs mapped to contributor names
	 * @param subjectReadOnly whether the Subject is externally authoritative
	 * @throws NullPointerException     if the map or any entry contains null values
	 * @throws IllegalArgumentException if an Exam ID or name is invalid
	 */
	public void setReadOnlyContext(Map<Long, String> lockedExams, boolean subjectReadOnly) {
		applyReadOnlyContext(lockedExams, subjectReadOnly, false);
	}

	void replaceData(List<ExamCorpusStatus> updatedStatuses, List<Question> updatedQuestions) {

		// Ordinary refresh retains the current mapping snapshot unless the application
		// supplies a replacement generation explicitly.
		replaceData(updatedStatuses, updatedQuestions, mappingCoverages, -1L);
	}

	void replaceData(List<ExamCorpusStatus> updatedStatuses, List<Question> updatedQuestions,
			long preferredQuestionId) {

		// Correction-only callers preserve the current independent mapping snapshot.
		replaceData(updatedStatuses, updatedQuestions, mappingCoverages, preferredQuestionId);
	}

	private String answerAssetCount(ExamCorpusStatus status) {
		ExamAssetExpectations expectations = status.assetExpectations();
		return presentExpected(expectations.availableAnswerFileCount(), expectations.expectedAnswerFileCount());
	}

	private String answerFileLabel(BookletCorpusStatus status) {
		if (status.assignedAnswerFile() == null) {
			return "—";
		}

		// Display the authoritative booklet-to-AnswerFile relationship without
		// inventing a defect when no assignment exists.
		return status.assignedAnswerFile().getName();
	}

	private String answerStatusLabel(QuestionCorpusWorkItem item) {
		if (!item.status().responseTypeResolved()) {
			return "—";
		}

		// Answer completeness comes directly from the existing Question audit.
		return item.status().answerComplete() ? "OK" : "Missing";
	}

	private void applyBulkResponseType(QuestionResponseType responseType) {
		List<Question> selected = selectedQuestionsForBulkUpdate();
		if (selected.isEmpty()) {
			return;
		}

		// Persist only an explicit valid selection of currently unresolved response
		// types.
		bulkResponseTypeHandler.accept(selected, responseType);
	}

	private void applyMcqExplanationFilter() {
		changingQuestionFilter = true;
		try {
			questionViewBox.setValue(QuestionCorpusCompletionFilter.ALL);
		} finally {
			changingQuestionFilter = false;
		}
		selectedQuestionProblem = null;
		mcqExplanationFilterActive = true;
		summaryQuestionFilterActive = true;
		subjectWideQuestionWork = true;
		uncapturedQuestionFilterActive = false;
		refreshDashboard();
	}

	private void applyQuestionFilter(QuestionCorpusCompletionFilter completion, QuestionCorpusProblem problem) {
		changingQuestionFilter = true;
		try {
			questionViewBox.setValue(completion);
		} finally {
			changingQuestionFilter = false;
		}
		mcqExplanationFilterActive = false;
		selectedQuestionProblem = problem;
		summaryQuestionFilterActive = completion != QuestionCorpusCompletionFilter.ALL || problem != null;

		// A headline click is always a fresh Subject-wide drill-down.
		// The previously selected Exam must not restrict the result.
		subjectWideQuestionWork = true;
		uncapturedQuestionFilterActive = false;
		refreshDashboard();
	}

	private void applyReadOnlyContext(Map<Long, String> lockedExams, boolean subjectReadOnly, boolean refreshPending) {
		Objects.requireNonNull(lockedExams, "lockedExams");
		for (Map.Entry<Long, String> entry : lockedExams.entrySet()) {
			Long examId = Objects.requireNonNull(entry.getKey(), "examId");
			String contributor = Objects.requireNonNull(entry.getValue(), "contributor");
			if (examId < 1 || contributor.isBlank()) {
				throw new IllegalArgumentException("Invalid assigned Exam details");
			}
		}
		boolean locksChanged = !coordinatorExamLocks.equals(lockedExams);
		coordinatorExamLocks = Map.copyOf(lockedExams);

		// Temporary authority restrictions must remain distinguishable from
		// a successfully resolved read-only Subject.
		authorityRefreshPending = refreshPending;
		importedSubjectReadOnly = subjectReadOnly;
		addCurriculumButton.setDisable(importedSubjectReadOnly || assignmentExamId != null);
		updateAddExamActionState();
		refreshCurriculumMappingSummary();

		// Only repaint assignment-dependent table cells when
		// the durable lock information has actually changed.
		if (locksChanged) {
			examTable.refresh();
		}
		refreshExamRowStyles();
		bookletTable.refresh();
		updateCaptureActionState();
		updateExamAssetsActionState();
		updateExamLifecycleActionState();
		updateBulkActionState();
		updateQuestionActionState();
		List<Question> outstanding = missingDescriptorQuestionsShown();
		assignQuestionWorkDescriptorsButton
				.setDisable(importedSubjectReadOnly || assignmentExamId != null || isSelectedExamReadOnly()
						|| outstanding.isEmpty() || outstanding.stream().anyMatch(this::isQuestionReadOnly));
		updateSelectedExamSummary(examTable.getSelectionModel().getSelectedItem());
	}

	private void applyUncapturedQuestionFilter() {
		changingQuestionFilter = true;
		try {
			questionViewBox.setValue(QuestionCorpusCompletionFilter.ALL);
		} finally {
			changingQuestionFilter = false;
		}

		// These expected Questions have no persisted Question rows.
		// Continue to identify their Exams and booklets instead.
		selectedQuestionProblem = null;
		mcqExplanationFilterActive = false;
		summaryQuestionFilterActive = false;
		subjectWideQuestionWork = false;
		uncapturedQuestionFilterActive = true;
		refreshDashboard();
	}

	private void assignQuestionWorkDescriptors() {
		List<Question> outstanding = missingDescriptorQuestionsShown();
		if (!outstanding.isEmpty()) {

			// The rendered work list already applies every Dashboard scope and filter.
			// Snapshot it at invocation rather than rebuilding a booklet-only query.
			questionWorkDescriptorAssignmentHandler.accept(outstanding);
		}
	}

	private void assignSelectedBookletDescriptors() {
		BookletCorpusStatus selected = bookletTable.getSelectionModel().getSelectedItem();
		if (selected == null || selected.questionsWithoutDescriptorCount() == 0) {
			return;
		}

		// The Dashboard owns the selected booklet identity.
		// Search owns the outstanding classification queue and persistence.
		descriptorAssignmentHandler.accept(selected.booklet());
	}

	private String bookletProblemLabel(BookletCorpusStatus status) {

		// Use the authoritative booklet audit so structural findings,
		// incomplete Questions and missing MCQ explanations all count.
		return status.requiresAttention() ? "Yes" : "—";
	}

	private BookletCorpusStatus bookletStatusFor(Question question) {
		if (question == null) {
			return null;
		}

		// Dashboard audit state is already the authoritative Subject snapshot. Match by
		// persistent identities because repository reads may reconstruct domain
		// objects.
		for (ExamCorpusStatus examStatus : examStatuses) {
			if (examStatus.exam().getId() != question.getExam().getId()) {
				continue;
			}
			for (BookletCorpusStatus bookletStatus : examStatus.bookletStatuses()) {
				if (bookletStatus.booklet().getId() == question.getBooklet().getId()) {
					return bookletStatus;
				}
			}
		}
		return null;
	}

	private String bookletWarningText(BookletCorpusStatus status) {
		StringBuilder text = new StringBuilder();
		if (status.hasFinding(BookletCorpusFinding.MISSING_QUESTION_PDF)) {
			text.append("Question PDF is missing. Use Manage Exam / Assets before Question capture.");
		}
		if (status.hasFinding(BookletCorpusFinding.MISSING_EXPECTED_TOP_LEVEL_QUESTION_COUNT)) {
			if (!text.isEmpty()) {
				text.append("  ");
			}
			text.append("Expected top-level Question count has not been recorded. ")
					.append("Set the expected count in Manage Exam / Assets.");
		}
		if (status.hasFinding(BookletCorpusFinding.EXPECTED_TOP_LEVEL_QUESTION_COUNT_MISMATCH)) {
			if (!text.isEmpty()) {
				text.append("  ");
			}

			// A mismatch may indicate either incomplete capture or
			// incorrect planning metadata; do not assume which one.
			text.append("Expected ").append(status.expectedTopLevelQuestionCount())
					.append(" top-level Questions; encountered ").append(status.encounteredTopLevelQuestionCount())
					.append(". ");
			if (status.booklet().getExam().isComplete()) {
				text.append("If Questions are missing, reactivate the Exam in ")
						.append("Manage Exam / Assets, then use Capture Questions. ");
			} else {
				text.append("If Questions are missing, use Capture Questions. ");
			}
			text.append("If the expected count is wrong, correct it in Manage Exam / Assets.");
		}
		return text.toString();
	}

	private void buildContent() {
		curriculumHeader = buildCurriculumHeader();
		HBox summaryRow = buildSummaryRow();
		ScrollPane summaryScroll = createHorizontalScrollRow("corpus-dashboard-summary-scroll", summaryRow);
		SplitPane hierarchyRow = buildHierarchyRow();
		StackPane questionSection = buildQuestionWorkSection();
		SplitPane workSplit = buildWorkSplit(hierarchyRow, questionSection);

		// Standalone Dashboard usage retains both header sections.
		// The application home transfers them together to its shared header.
		getChildren().addAll(curriculumHeader, summaryScroll, workSplit);
		setSpacing(SPACING);
		setPadding(PADDING);
	}

	private HBox buildCurriculumHeader() {
		StackPane curriculum = buildCurriculumSection();
		StackPane legend = buildStatusLegendSection();
		HBox header = new HBox(SPACING, curriculum, legend);
		header.setId("corpus-dashboard-curriculum-header");
		header.setAlignment(Pos.CENTER_LEFT);
		header.setFillHeight(true);

		// Curriculum receives the remaining horizontal space while the
		// compact legend retains its natural width at the right-hand edge.
		HBox.setHgrow(curriculum, Priority.ALWAYS);
		legend.setMinWidth(Region.USE_PREF_SIZE);
		legend.setMaxWidth(Region.USE_PREF_SIZE);
		return header;
	}

	private StackPane buildCurriculumSection() {
		Label mappingReviewLabel = createBoldLabel("Mapping review");
		mappingReviewLabel.setId("corpus-dashboard-mapping-review-label");
		mappingReviewLabel.setMinWidth(Region.USE_PREF_SIZE);
		HBox curriculumActionsRow = new HBox(SPACING, addCurriculumButton, mapCurriculumButton, mappingReviewLabel,
				curriculumMappingSummaryLabel);
		curriculumActionsRow.setId("corpus-dashboard-curriculum-actions-row");
		curriculumActionsRow.setAlignment(Pos.CENTER_LEFT);

		// Preserve the Curriculum controls and allow the summary to use
		// the space remaining after allocation of the status legend.
		HBox.setHgrow(curriculumMappingSummaryLabel, Priority.ALWAYS);
		curriculumMappingSummaryLabel.setMaxWidth(Double.MAX_VALUE);
		return createTitledSection("corpus-dashboard-curriculum-section", "CURRICULUM", curriculumActionsRow);
	}

	private SplitPane buildHierarchyRow() {
		HBox examFilterRow = new HBox(SPACING, createBoldLabel("Provider"), providerBox, createBoldLabel("Year"),
				yearBox, createBoldLabel("Exam state"), examStateBox, clearFiltersButton);
		examFilterRow.setId("corpus-dashboard-exam-filter-row");
		examFilterRow.setAlignment(Pos.CENTER_LEFT);
		ScrollPane examFilterScroll = createHorizontalScrollRow("corpus-dashboard-exam-filters-scroll", examFilterRow);
		HBox examEmptyStateRow = new HBox(SPACING, noExamsLabel, addExamButton);
		examEmptyStateRow.setId("corpus-dashboard-exam-empty-state");
		examEmptyStateRow.setAlignment(Pos.CENTER_LEFT);
		examEmptyStateScroll = createHorizontalScrollRow("corpus-dashboard-empty-exam-scroll", examEmptyStateRow);

		// Exam creation must remain independently accessible even when
		// every existing Exam is restricted to read-only inspection.
		HBox selectedExamTitleRow = new HBox(SPACING, manageExamAssetsButton, createAddExamToExistingCorpusButton(),
				createContributorAssignmentButton, closeContributorAssignmentButton, inspectExamQuestionsButton,
				examLifecycleButton);
		selectedExamTitleRow.setAlignment(Pos.CENTER_LEFT);
		ScrollPane examActionsScroll = createHorizontalScrollRow("corpus-dashboard-exam-actions-scroll",
				selectedExamTitleRow);
		examOperationalContent = new VBox(SPACING, examFilterScroll, examTable, examActionsScroll,
				selectedExamCountsLabel);
		examOperationalContent.setId("corpus-dashboard-exam-operational-content");
		bookletWarningLabel.setWrapText(true);
		setVisibleAndManaged(bookletWarningLabel, false);

		// Keep Capture actions together on the left and Inspection on the right.
		// The spacer expands only when the booklet section has spare width.
		Region bookletInspectionSpacer = new Region();
		bookletInspectionSpacer.setId("corpus-dashboard-booklet-action-spacer");
		bookletInspectionSpacer.setFocusTraversable(false);
		HBox.setHgrow(bookletInspectionSpacer, Priority.ALWAYS);
		HBox bookletActionsRow = new HBox(SPACING, captureQuestionsButton, captureAnswersButton,
				captureMcqExplanationsButton, assignDescriptorsButton, bookletInspectionSpacer,
				inspectBookletQuestionsButton);
		bookletActionsRow.setAlignment(Pos.CENTER_LEFT);

		// Preserve natural button widths when the user narrows the section.
		bookletActionsRow.setMinWidth(Region.USE_PREF_SIZE);
		ScrollPane bookletActionsScroll = createHorizontalScrollRow("corpus-dashboard-booklet-actions-scroll",
				bookletActionsRow);

		// Fill the viewport when space is available so the spacer can push
		// Inspect Questions right. Respect the row minimum when space is tight,
		// allowing horizontal scrolling instead of clipping controls.
		bookletActionsScroll.setFitToWidth(true);
		StackPane examsSection = createTitledSection("corpus-dashboard-exams-section", "EXAMS", examEmptyStateScroll,
				examOperationalContent);
		bookletsSection = createTitledSection("corpus-dashboard-booklets-section", "QUESTION BOOKLETS", bookletTable,
				selectedBookletLabel, bookletWarningLabel, bookletActionsScroll);

		// SplitPane owns horizontal layout. The minimum widths prevent either
		// work area collapsing to an unusable sliver.
		examsSection.setMinWidth(EXAMS_SECTION_MIN_WIDTH);
		examsSection.setMaxWidth(Double.MAX_VALUE);
		bookletsSection.setMinWidth(BOOKLETS_SECTION_MIN_WIDTH);
		bookletsSection.setMaxWidth(Double.MAX_VALUE);
		SplitPane hierarchyRow = new SplitPane(examsSection, bookletsSection);
		hierarchyRow.setId("corpus-dashboard-hierarchy-row");
		hierarchyRow.setOrientation(Orientation.HORIZONTAL);
		hierarchyRow.setDividerPositions(0.5);
		return hierarchyRow;
	}

	private StackPane buildQuestionWorkSection() {
		HBox questionFilterRow = new HBox(SPACING, createBoldLabel("Show"), questionViewBox, questionResultCountLabel);
		questionFilterRow.setAlignment(Pos.CENTER_LEFT);

		// Lifecycle progress remains visible even when Question Work contains no rows,
		// which is common immediately before marking a complete Exam ACTIVE.
		examLifecycleProgressRow.getChildren().setAll(examLifecycleProgressIndicator, examLifecycleProgressLabel);
		examLifecycleProgressRow.setAlignment(Pos.CENTER_LEFT);

		// Selected Question work exposes direct Question and Answer completion together
		// with Descriptor assignment and the existing bulk response-type actions.
		HBox questionActionsRow = new HBox(SPACING, completeSelectedQuestionButton, completeSelectedAnswerButton,
				assignQuestionWorkDescriptorsButton, selectAllUnknownButton, setSelectedMultipleChoiceButton,
				setSelectedWrittenResponseButton);
		questionActionsRow.setAlignment(Pos.CENTER_LEFT);
		questionActionsRow.setMinWidth(Region.USE_PREF_SIZE);
		ScrollPane questionActionsScroll = createHorizontalScrollRow("corpus-dashboard-question-actions-scroll",
				questionActionsRow);
		mcqExplanationCoverageLabel.setWrapText(true);
		setVisibleAndManaged(mcqExplanationCoverageLabel, false);
		questionWorkSection = createTitledSection("corpus-dashboard-question-work-section", "QUESTION WORK",
				questionFilterRow, examLifecycleProgressRow, questionTable, questionActionsScroll,
				mcqExplanationCoverageLabel);
		return questionWorkSection;
	}

	private StackPane buildStatusLegendSection() {
		GridPane legend = new GridPane();
		legend.setId("corpus-dashboard-status-legend-grid");
		legend.setHgap(10);
		legend.setVgap(1);
		legend.setAlignment(Pos.CENTER_LEFT);
		legend.add(createStatusLegendEntry("assigned", "Assigned", "dashboard-status-swatch-blue"), 0, 0);
		legend.add(createStatusLegendEntry("attention", "Outstanding work", "dashboard-status-swatch-red"), 1, 0);
		legend.add(createStatusLegendEntry("pending", "Awaiting finalisation", "dashboard-status-swatch-yellow"), 0, 1);
		legend.add(createStatusLegendEntry("complete", "Complete", "dashboard-status-swatch-green"), 1, 1);

		// Compact vertical padding accommodates two legend rows within
		// the existing single-row Curriculum header height.
		StackPane section = createTitledSection("corpus-dashboard-status-legend", "STATUS LEGEND",
				new Insets(12, 8, 2, 8), legend);
		section.getStylesheets().add(CorpusDashboardPane.class.getResource("booklet-row-status.css").toExternalForm());
		return section;
	}

	private HBox buildSummaryRow() {

		// Uncaptured Questions are structural booklet work, whereas missing
		// Question content concerns already-persisted Question records.
		HBox summaryRow = new HBox(SPACING, totalQuestionsButton, needsAttentionButton, missingQuestionsButton,
				missingContentButton, missingAnswerButton, missingDescriptorButton, sharedContextButton,
				missingMcqExplanationButton);
		summaryRow.setId("corpus-dashboard-summary-row");
		summaryRow.setAlignment(Pos.CENTER_LEFT);
		return summaryRow;
	}

	private SplitPane buildWorkSplit(SplitPane hierarchyRow, StackPane questionSection) {

		// The outer divider continues to control hierarchy versus Question Work
		// height. The nested divider controls Exam versus booklet width.
		SplitPane workSplit = new SplitPane(hierarchyRow, questionSection);
		workSplit.setId("corpus-dashboard-work-split");
		workSplit.setOrientation(Orientation.VERTICAL);
		workSplit.setDividerPositions(0.45);
		VBox.setVgrow(bookletTable, Priority.ALWAYS);
		VBox.setVgrow(questionTable, Priority.ALWAYS);
		VBox.setVgrow(workSplit, Priority.ALWAYS);
		return workSplit;
	}

	private boolean canCaptureAnswer(Question question) {
		if (question == null || isExamReadOnly(question.getExam().getId())) {
			return false;
		}
		if (assignmentExamId == null) {
			return true;
		}
		if (question.getExam().getId() != assignmentExamId.longValue()) {
			return false;
		}

		// Protect the issued Answer itself rather than
		// inferring Answer ownership from its parent Question.
		return !question.hasAnswer() || !contributorBaselineAnswerIds.contains(question.getAnswer().getId());
	}

	private boolean canCaptureIssuedQuestionBody(Question question) {
		if (question == null || assignmentExamId == null) {
			return false;
		}
		if (authorityRefreshPending || isExamReadOnly(question.getExam().getId())
				|| question.getExam().getId() != assignmentExamId.longValue() || question.getExam().isComplete()) {
			return false;
		}

		// Baseline ownership permits initial body capture only.
		// It does not permit replacement content, source recapture
		// or correction of unresolved Shared Context metadata.
		return contributorBaselineQuestionIds.contains(question.getId()) && question.getContentParts().isEmpty()
				&& !question.isSourceCaptureRequired() && !question.isSharedContextUnresolved();
	}

	private boolean canCompleteSelectedAnswer(QuestionCorpusWorkItem item) {
		if (item == null) {
			return false;
		}

		// Question-body capture and Answer capture are independent work items. Once the
		// response type is known, a missing Answer can be completed before or after any
		// missing Question content or Shared Context work.
		return item.status().hasProblem(QuestionCorpusProblem.MISSING_ANSWER) && item.status().responseTypeResolved();
	}

	private boolean canCompleteSelectedQuestion(QuestionCorpusWorkItem item) {
		if (item == null || authorityRefreshPending) {
			return false;
		}
		Question question = item.question();
		if (isExamReadOnly(question.getExam().getId())) {
			return false;
		}
		if (assignmentExamId != null && question.getExam().getId() != assignmentExamId.longValue()) {
			return false;
		}

		// Initial assigned body capture is not metadata correction.
		if (canCaptureIssuedQuestionBody(question)) {
			return true;
		}
		if (isQuestionReadOnly(question) || !item.status().responseTypeResolved()) {
			return false;
		}

		// Ordinary Question correction retains its existing
		// eligibility requirements.
		return item.status().hasProblem(QuestionCorpusProblem.MISSING_QUESTION_CONTENT)
				|| item.status().hasProblem(QuestionCorpusProblem.UNRESOLVED_SHARED_CONTEXT);
	}

	private void captureAnswers() {
		Question question = firstMissingAnswerQuestion();
		if (question == null) {
			return;
		}

		// Begin with the first source-ordered ready Question in the selected booklet.
		answerCaptureHandler.accept(question);
	}

	private void captureMcqExplanations() {
		BookletCorpusStatus selected = bookletTable.getSelectionModel().getSelectedItem();
		Question question = firstMissingMcqExplanationQuestion(selected);
		if (question == null) {
			return;
		}

		// Booklet-level entry starts at the first source-ordered outstanding MCQ. The
		// existing AnswerCapturePane retrofit workflow advances through the remainder.
		mcqExplanationCaptureHandler.accept(question);
	}

	private void captureQuestions() {
		BookletCorpusStatus selected = bookletTable.getSelectionModel().getSelectedItem();
		if (selected == null || captureQuestionsButton.isDisable()) {
			return;
		}
		Question existingQuestionWork = firstQuestionCaptureWorkQuestion(selected);
		if (existingQuestionWork != null) {

			// Booklet Capture Questions first resolves existing unfinished Question
			// content within the selected source booklet.
			bookletQuestionCorrectionHandler.accept(existingQuestionWork);
			return;
		}

		// Do not warn before a Question code exists. Parts of an existing
		// source Question do not increase its top-level count.
		newQuestionCaptureHandler.accept(selected.booklet());
	}

	private Map<ScrollBar, Double> captureTableScrollPositions() {
		Map<ScrollBar, Double> positions = new HashMap<>();
		for (TableView<?> table : List.of(examTable, bookletTable, questionTable)) {
			for (Node node : table.lookupAll(".scroll-bar")) {
				if (node instanceof ScrollBar scrollBar) {
					positions.put(scrollBar, scrollBar.getValue());
				}
			}
		}
		return positions;
	}

	private <S> void centreTableColumns(TableView<S> table) {
		for (TableColumn<S, ?> column : table.getColumns()) {

			// Dashboard table values are compact operational data rather than prose.
			// Apply one consistent centred presentation without changing value factories,
			// comparators, sorting or selection behaviour.
			configureCentredCell(column);
		}
	}

	private void changeSelectedExamState() {
		ExamCorpusStatus selected = examTable.getSelectionModel().getSelectedItem();
		if (selected == null || applicabilityReviewChangeInProgress || examLifecycleChangeInProgress) {
			return;
		}
		if (selected.declaredCaptureState() == ExamCaptureState.COMPLETE) {
			examLifecycleHandler.accept(selected.exam(), ExamCaptureState.ACTIVE);
			return;
		}

		// BOTH ordinary corpus readiness and deliberate applicability
		// review are required before allowing this action.
		if (!selected.isReadyForCompletion() || !isExamApplicabilityReviewed(selected)) {
			return;
		}
		examLifecycleHandler.accept(selected.exam(), ExamCaptureState.COMPLETE);
	}

	private void clearFilters() {
		changingScopeFilters = true;
		changingQuestionFilter = true;
		try {
			providerBox.setValue(null);
			yearBox.setValue(null);
			examStateBox.setValue(null);
			questionViewBox.setValue(QuestionCorpusCompletionFilter.ALL);
			selectedQuestionProblem = null;
			mcqExplanationFilterActive = false;
			summaryQuestionFilterActive = false;
			subjectWideQuestionWork = false;
			uncapturedQuestionFilterActive = false;
		} finally {
			changingQuestionFilter = false;
			changingScopeFilters = false;
		}
		refreshDashboard();
	}

	private void clearSelectedExam() {
		updateSelectedExamSummary(null);
		bookletTable.getItems().clear();
		updateSelectedBookletLabel(null);
		setVisibleAndManaged(bookletWarningLabel, false);
		setVisibleAndManaged(mcqExplanationCoverageLabel, false);

		// No selected Exam or booklet can supply capture, structural or lifecycle work.
		updateCaptureActionState();
		updateExamAssetsActionState();
		updateExamLifecycleActionState();
	}

	private void completeSelectedAnswer() {
		QuestionCorpusWorkItem selected = singleSelectedQuestionWorkItem();
		if (selected == null || !canCaptureAnswer(selected.question())) {
			return;
		}
		if (isMissingMcqExplanation(selected.question())) {
			mcqExplanationCaptureHandler.accept(selected.question());
			return;
		}
		if (canCompleteSelectedAnswer(selected)) {
			answerCaptureHandler.accept(selected.question());
		}
	}

	private void completeSelectedQuestion() {
		QuestionCorpusWorkItem selected = singleSelectedQuestionWorkItem();

		// Recheck eligibility at the action boundary as well
		// as when updating the button's disabled state.
		if (completeSelectedQuestionButton.isDisabled() || !canCompleteSelectedQuestion(selected)) {
			return;
		}

		// Complete exactly the Question explicitly selected
		// in the current scope.
		questionCorrectionHandler.accept(selected.question());
	}

	private String completionLabel(QuestionCorpusCompletionFilter completion) {
		return switch (completion) {
		case ALL -> "All Questions";
		case COMPLETE -> "Complete";
		case INCOMPLETE -> "Needs attention";
		};
	}

	private void configureActions() {
		configureCommandActions();
		configureFilterActions();
		configureQuestionWorkActions();
		configureSelectionActions();
	}

	private void configureBookletTable() {
		bookletTable.setId("corpus-dashboard-booklets");
		bookletTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
		bookletTable.setMinHeight(BOOKLET_TABLE_MIN_HEIGHT);
		bookletTable.setPrefHeight(BOOKLET_TABLE_HEIGHT);
		bookletTable.setMaxHeight(BOOKLET_TABLE_MAX_HEIGHT);
		TableColumn<BookletCorpusStatus, String> bookletColumn = new TableColumn<>("Booklet");
		bookletColumn.setCellValueFactory(data -> new ReadOnlyStringWrapper(data.getValue().booklet().getName()));
		TableColumn<BookletCorpusStatus, String> formatColumn = new TableColumn<>("Format");
		formatColumn.setCellValueFactory(
				data -> new ReadOnlyStringWrapper(data.getValue().booklet().getQuestionFormat().toString()));
		TableColumn<BookletCorpusStatus, String> pdfColumn = new TableColumn<>("Question PDF");
		pdfColumn.setCellValueFactory(
				data -> new ReadOnlyStringWrapper(data.getValue().questionPdfAvailable() ? "Available" : "MISSING"));
		TableColumn<BookletCorpusStatus, String> answerFileColumn = new TableColumn<>("Answer file");
		answerFileColumn.setCellValueFactory(data -> new ReadOnlyStringWrapper(answerFileLabel(data.getValue())));
		TableColumn<BookletCorpusStatus, String> questionsColumn = new TableColumn<>("Questions");
		questionsColumn.setCellValueFactory(data -> {
			BookletCorpusStatus status = data.getValue();
			Integer expected = status.expectedTopLevelQuestionCount();
			String expectedText = expected == null ? "?" : expected.toString();
			return new ReadOnlyStringWrapper(status.encounteredTopLevelQuestionCount() + " / " + expectedText);
		});
		TableColumn<BookletCorpusStatus, Number> partsColumn = new TableColumn<>("Parts");
		partsColumn.setCellValueFactory(data -> new ReadOnlyObjectWrapper<>(data.getValue().questionPartCount()));
		TableColumn<BookletCorpusStatus, String> noDescriptorColumn = new TableColumn<>("No descriptor");
		noDescriptorColumn.setCellValueFactory(data -> {
			BookletCorpusStatus status = data.getValue();
			String value = status.questionPartCount() == 0 ? "—"
					: Integer.toString(status.questionsWithoutDescriptorCount());
			return new ReadOnlyStringWrapper(value);
		});
		TableColumn<BookletCorpusStatus, String> mcqExplanationColumn = new TableColumn<>("MCQ explanations");
		mcqExplanationColumn
				.setCellValueFactory(data -> new ReadOnlyStringWrapper(mcqExplanationCoverageText(data.getValue())));
		TableColumn<BookletCorpusStatus, String> problemsColumn = new TableColumn<>("Problems");
		problemsColumn.setCellValueFactory(data -> new ReadOnlyStringWrapper(bookletProblemLabel(data.getValue())));
		TableColumn<BookletCorpusStatus, Boolean> reviewedColumn = new TableColumn<>("Applicability Reviewed");
		reviewedColumn.setCellValueFactory(
				data -> new ReadOnlyObjectWrapper<>(isBookletApplicabilityReviewed(data.getValue())));
		bookletTable.getColumns()
				.setAll(List.<TableColumn<BookletCorpusStatus, ?>>of(bookletColumn, formatColumn, pdfColumn,
						answerFileColumn, questionsColumn, partsColumn, noDescriptorColumn, mcqExplanationColumn,
						problemsColumn, reviewedColumn));
		centreTableColumns(bookletTable);

		// Apply this factory AFTER the standard centred-cell setup,
		// otherwise the ordinary text factory would replace the checkbox.
		reviewedColumn.setCellFactory(_ -> createApplicabilityReviewCell());
		bookletTable.setRowFactory(_ -> createBookletStatusRow());
		bookletTable.getStylesheets()
				.add(CorpusDashboardPane.class.getResource("booklet-row-status.css").toExternalForm());
	}

	private void configureBulkResponseTypeControls() {
		selectAllUnknownButton.setId("corpus-dashboard-select-all-unknown");
		setSelectedMultipleChoiceButton.setId("corpus-dashboard-set-multiple-choice");
		setSelectedWrittenResponseButton.setId("corpus-dashboard-set-written-response");
		selectAllUnknownButton
				.setTooltip(new Tooltip("Select every currently shown Question whose response type is Unknown."));
		setSelectedMultipleChoiceButton
				.setTooltip(new Tooltip("Set the selected unresolved Questions to Multiple choice."));
		setSelectedWrittenResponseButton
				.setTooltip(new Tooltip("Set the selected unresolved Questions to Written response."));
		setSelectedMultipleChoiceButton.setDisable(true);
		setSelectedWrittenResponseButton.setDisable(true);
	}

	private void configureCaptureAndLifecycleControls() {
		captureAnswersButton.setId("corpus-dashboard-capture-answers");
		captureAnswersButton.setTooltip(new Tooltip(
				"Start with the selected booklet, then continue through ready unanswered Questions in the selected Exam."));
		captureAnswersButton.setDisable(true);
		captureMcqExplanationsButton.setId("corpus-dashboard-capture-mcq-explanations");
		captureMcqExplanationsButton.setTooltip(
				new Tooltip("Capture required MCQ explanation regions for the selected explanation-capable booklet."));
		captureMcqExplanationsButton.setDisable(true);
		captureQuestionsButton.setId("corpus-dashboard-capture-questions");
		captureQuestionsButton.setTooltip(new Tooltip(
				"Start new Question capture for the selected booklet. COMPLETE Exams must be reactivated first."));
		captureQuestionsButton.setDisable(true);
		completeSelectedQuestionButton.setId("corpus-dashboard-complete-question");
		completeSelectedQuestionButton.setTooltip(new Tooltip(
				"Complete missing Question content or unresolved Shared Context for the selected Question."));
		completeSelectedQuestionButton.setDisable(true);
		assignDescriptorsButton.setId("corpus-dashboard-assign-descriptors");
		assignDescriptorsButton.setTooltip(
				new Tooltip("Open the remaining Questions without Descriptors " + "in the selected booklet."));
		assignDescriptorsButton.setDisable(true);
		assignQuestionWorkDescriptorsButton.setId("corpus-dashboard-question-work-assign-descriptors");
		assignQuestionWorkDescriptorsButton.setTooltip(new Tooltip(
				"Assign Descriptors to the Questions currently shown in QUESTION WORK that still need one."));
		assignQuestionWorkDescriptorsButton.setMinWidth(Region.USE_PREF_SIZE);
		assignQuestionWorkDescriptorsButton.setDisable(true);
		inspectBookletQuestionsButton.setId("corpus-dashboard-inspect-booklet-questions");
		inspectBookletQuestionsButton
				.setTooltip(new Tooltip("Open Question Search narrowed to the selected Question booklet."));
		inspectBookletQuestionsButton.disableProperty().bind(Bindings.createBooleanBinding(() -> {
			BookletCorpusStatus selected = bookletTable.getSelectionModel().getSelectedItem();

			// Inspection requires persisted Questions. An empty booklet
			// may still permit new Question capture, but not inspection.
			return selected == null || selected.questionSummary().totalQuestions() == 0;
		}, bookletTable.getSelectionModel().selectedItemProperty()));
		inspectExamQuestionsButton.setId("corpus-dashboard-inspect-exam-questions");
		inspectExamQuestionsButton.setTooltip(new Tooltip("Open Question Search narrowed to the selected Exam."));
		inspectExamQuestionsButton.disableProperty()
				.bind(examTable.getSelectionModel().selectedItemProperty().isNull());
		manageExamAssetsButton.setId("corpus-dashboard-manage-exam-assets");
		manageExamAssetsButton.setTooltip(new Tooltip("Open the selected Exam or booklet in Exam / Assets."));
		manageExamAssetsButton.setDisable(true);
		examLifecycleButton.setId("corpus-dashboard-exam-lifecycle");
		examLifecycleButton.setMinWidth(Region.USE_PREF_SIZE);
		examLifecycleButton.setTooltip(new Tooltip("Change the lifecycle state of the selected Exam."));
		examLifecycleButton.setDisable(true);
	}

	private <S, T> void configureCentredCell(TableColumn<S, T> column) {
		column.setCellFactory(_ -> {
			TableCell<S, T> cell = new TableCell<S, T>() {

				@Override
				protected void updateItem(T item, boolean empty) {
					super.updateItem(item, empty);
					setText(empty || item == null ? null : item.toString());
					setGraphic(null);
				}
			};

			// Set alignment once for the reusable cell; ordinary TableView updates do
			// not need to repeat presentation configuration.
			cell.setAlignment(Pos.CENTER);
			return cell;
		});
	}

	private void configureCommandActions() {
		addExamButton.setOnAction(_ -> addExamHandler.run());
		createContributorAssignmentButton.setOnAction(_ -> {
			ExamCorpusStatus selected = examTable.getSelectionModel().getSelectedItem();
			if (selected == null || assignmentExamId != null || createContributorAssignmentButton.isDisabled()) {
				return;
			}

			// Issuance is always Exam-wide, never booklet-specific.
			createContributorAssignmentHandler.accept(selected.exam());
		});
		closeContributorAssignmentButton.setOnAction(_ -> {
			ExamCorpusStatus selected = examTable.getSelectionModel().getSelectedItem();
			if (selected != null && !closeContributorAssignmentButton.isDisabled()) {
				closeContributorAssignmentHandler.accept(selected.exam());
			}
		});
		assignDescriptorsButton.setOnAction(_ -> assignSelectedBookletDescriptors());
		assignQuestionWorkDescriptorsButton.setOnAction(_ -> assignQuestionWorkDescriptors());
		inspectBookletQuestionsButton.setOnAction(_ -> inspectSelectedBookletQuestions());
		inspectExamQuestionsButton.setOnAction(_ -> inspectSelectedExamQuestions());
		manageExamAssetsButton.setOnAction(_ -> manageSelectedExamAssets());
		examLifecycleButton.setOnAction(_ -> changeSelectedExamState());
		addCurriculumButton.setOnAction(_ -> addCurriculumHandler.run());
		mapCurriculumButton.setOnAction(_ -> mapCurriculumHandler.run());
	}

	private void configureControls() {
		configureCurriculumControls();
		configureExamAndBookletControls();
		configureFilterControls();
		configureSummaryControls();
		configureExamTable();
		configureBookletTable();
		configureQuestionWorkControls();
		configureBulkResponseTypeControls();
		configureCaptureAndLifecycleControls();
		configureExamLifecycleProgressControls();
	}

	private void configureCurriculumControls() {
		curriculumMappingSummaryLabel.setId("corpus-dashboard-mapping-review");
		curriculumMappingSummaryLabel.setWrapText(false);
		curriculumMappingSummaryLabel.setMinWidth(80);
		curriculumMappingSummaryLabel.setPrefWidth(180);

		// Keep the complete mapping summary accessible without wrapping
		// it onto additional lines and increasing the header height.
		Tooltip mappingSummaryTooltip = new Tooltip();
		mappingSummaryTooltip.textProperty().bind(curriculumMappingSummaryLabel.textProperty());
		curriculumMappingSummaryLabel.setTooltip(mappingSummaryTooltip);
		curriculumMappingSummaryLabel.accessibleTextProperty().bind(curriculumMappingSummaryLabel.textProperty());
		addCurriculumButton.setId("corpus-dashboard-add-curriculum");
		addCurriculumButton.setAccessibleText("Add Curriculum");
		addCurriculumButton.setTooltip(new Tooltip("Add curriculum to the current Subject."));
		addCurriculumButton.setPadding(new Insets(2, 7, 2, 7));
		addCurriculumButton.setMinWidth(Region.USE_PREF_SIZE);
		addCurriculumButton.setMaxWidth(Region.USE_PREF_SIZE);
		mapCurriculumButton.setId("corpus-dashboard-map-curriculum");
		mapCurriculumButton.setMinWidth(Region.USE_PREF_SIZE);
		mapCurriculumButton
				.setTooltip(new Tooltip("Review mappings between historical and current curriculum versions."));
	}

	private void configureExamAndBookletControls() {
		noExamsLabel.setId("corpus-dashboard-no-exams");
		noExamsLabel.setWrapText(true);
		addExamButton.setId("corpus-dashboard-add-exam");
		addExamButton.setTooltip(new Tooltip("Add an Exam to the current Subject."));
		addExamButton.setMinWidth(Region.USE_PREF_SIZE);
		createContributorAssignmentButton.setId("corpus-dashboard-create-contributor-assignment");
		createContributorAssignmentButton.setMinWidth(Region.USE_PREF_SIZE);
		createContributorAssignmentButton.setDisable(true);
		createContributorAssignmentButton.setTooltip(new Tooltip("Issue the selected complete Exam structure and PDFs "
				+ "for offline Question capture and classification."));
		closeContributorAssignmentButton.setId("corpus-dashboard-close-assignment");
		closeContributorAssignmentButton.setDisable(true);
		closeContributorAssignmentButton
				.setTooltip(new Tooltip("Close the selected active work package without importing a return. "
						+ "The Exam will be unlocked and late contributions will not be accepted."));

		// Status labels must remain readable as the adjacent panel grows or
		// shrinks, rather than forcing the enclosing section to be wider.
		selectedExamCountsLabel.setStyle("-fx-font-weight: bold;");
		selectedExamCountsLabel.setWrapText(true);
		selectedExamCountsLabel.setId("corpus-dashboard-selected-exam-counts");
		selectedBookletLabel.setStyle("-fx-font-weight: bold;");
		selectedBookletLabel.setWrapText(true);
		selectedBookletLabel.setId("corpus-dashboard-selected-booklet");
		bookletWarningLabel.setId("corpus-dashboard-booklet-warning");
		mcqExplanationCoverageLabel.setId("corpus-dashboard-mcq-coverage");
	}

	private void configureExamLifecycleProgressControls() {
		examLifecycleProgressRow.setId("corpus-dashboard-exam-lifecycle-progress");
		examLifecycleProgressIndicator.setId("corpus-dashboard-exam-lifecycle-progress-indicator");
		examLifecycleProgressLabel.setId("corpus-dashboard-exam-lifecycle-progress-label");

		// Keep the indicator compact so progress feedback does not consume meaningful
		// Question Work space.
		examLifecycleProgressIndicator.setPrefSize(18, 18);
		examLifecycleProgressIndicator.setMaxSize(18, 18);
		setVisibleAndManaged(examLifecycleProgressRow, false);
	}

	private void configureExamTable() {
		examTable.setId("corpus-dashboard-exams");
		examTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
		examTable.setPrefHeight(EXAM_TABLE_HEIGHT);
		TableColumn<ExamCorpusStatus, Number> yearColumn = new TableColumn<>("Year");
		yearColumn.setCellValueFactory(data -> new ReadOnlyObjectWrapper<>(data.getValue().exam().getYear()));
		TableColumn<ExamCorpusStatus, String> providerColumn = new TableColumn<>("Provider");
		providerColumn
				.setCellValueFactory(data -> new ReadOnlyStringWrapper(data.getValue().exam().getProvider().getName()));
		TableColumn<ExamCorpusStatus, String> assessmentColumn = new TableColumn<>("Assessment");
		assessmentColumn.setCellValueFactory(data -> new ReadOnlyStringWrapper(data.getValue().exam().getName()));
		TableColumn<ExamCorpusStatus, String> stateColumn = new TableColumn<>("State");
		stateColumn.setCellValueFactory(data -> new ReadOnlyStringWrapper(
				coordinatorExamLocks.containsKey(data.getValue().exam().getId()) ? "ASSIGNED"
						: data.getValue().declaredCaptureState().name()));
		TableColumn<ExamCorpusStatus, String> questionBookletsColumn = new TableColumn<>("Question Booklets");
		questionBookletsColumn
				.setCellValueFactory(data -> new ReadOnlyStringWrapper(questionAssetCount(data.getValue())));
		TableColumn<ExamCorpusStatus, String> answerBookletsColumn = new TableColumn<>("Answer Booklets");
		answerBookletsColumn.setCellValueFactory(data -> new ReadOnlyStringWrapper(answerAssetCount(data.getValue())));
		TableColumn<ExamCorpusStatus, String> reviewedColumn = new TableColumn<>("Applicability Reviewed");
		reviewedColumn.setCellValueFactory(
				data -> new ReadOnlyStringWrapper(isExamApplicabilityReviewed(data.getValue()) ? "✓" : "—"));
		TableColumn<ExamCorpusStatus, String> workColumn = new TableColumn<>("Needs Work");
		workColumn.setCellValueFactory(data -> new ReadOnlyStringWrapper(workLabel(data.getValue())));

		// The Exam status is derived and intentionally has no editable control.
		examTable.getColumns()
				.setAll(List.<TableColumn<ExamCorpusStatus, ?>>of(yearColumn, providerColumn, assessmentColumn,
						stateColumn, questionBookletsColumn, answerBookletsColumn, reviewedColumn, workColumn));
		centreTableColumns(examTable);

		// Apply authoritative Exam readiness without changing table-cell
		// content, selection or lifecycle controls.
		examTable.setRowFactory(_ -> createExamStatusRow());
		examTable.getStylesheets()
				.add(CorpusDashboardPane.class.getResource("booklet-row-status.css").toExternalForm());
	}

	private void configureFilterActions() {
		clearFiltersButton.setOnAction(_ -> clearFilters());
		providerBox.valueProperty().addListener((_, _, _) -> {
			if (!changingScopeFilters) {
				refreshDashboard();
			}
		});
		yearBox.valueProperty().addListener((_, _, _) -> {
			if (!changingScopeFilters) {
				refreshDashboard();
			}
		});
		examStateBox.valueProperty().addListener((_, _, _) -> {
			if (!changingScopeFilters) {
				refreshDashboard();
			}
		});
		totalQuestionsButton.setOnAction(_ -> applyQuestionFilter(QuestionCorpusCompletionFilter.ALL, null));
		needsAttentionButton.setOnAction(_ -> applyQuestionFilter(QuestionCorpusCompletionFilter.INCOMPLETE, null));
		missingQuestionsButton.setOnAction(_ -> applyUncapturedQuestionFilter());
		missingContentButton.setOnAction(_ -> applyQuestionFilter(QuestionCorpusCompletionFilter.INCOMPLETE,
				QuestionCorpusProblem.MISSING_QUESTION_CONTENT));
		missingAnswerButton.setOnAction(_ -> applyQuestionFilter(QuestionCorpusCompletionFilter.INCOMPLETE,
				QuestionCorpusProblem.MISSING_ANSWER));
		missingDescriptorButton.setOnAction(_ -> applyQuestionFilter(QuestionCorpusCompletionFilter.INCOMPLETE,
				QuestionCorpusProblem.MISSING_DESCRIPTOR));
		sharedContextButton.setOnAction(_ -> applyQuestionFilter(QuestionCorpusCompletionFilter.INCOMPLETE,
				QuestionCorpusProblem.UNRESOLVED_SHARED_CONTEXT));
		missingMcqExplanationButton.setOnAction(_ -> applyMcqExplanationFilter());
		questionViewBox.valueProperty().addListener((_, _, _) -> {
			if (changingQuestionFilter) {
				return;
			}
			mcqExplanationFilterActive = false;
			selectedQuestionProblem = null;
			summaryQuestionFilterActive = false;
			uncapturedQuestionFilterActive = false;
			refreshDashboard();
		});
	}

	private void configureFilterControls() {
		providerBox.setId("corpus-dashboard-filter-provider");
		yearBox.setId("corpus-dashboard-filter-year");
		examStateBox.setId("corpus-dashboard-filter-exam-state");
		clearFiltersButton.setId("corpus-dashboard-clear-filters");
		providerBox.setPromptText("All providers");
		yearBox.setPromptText("All years");
		examStateBox.setPromptText("All");
		examStateBox.getItems().setAll(ExamCaptureState.values());
		providerBox.setConverter(new QuestionCorpusAuditFilterConverter<>(ExamProvider::getName));
	}

	private void configureQuestionWorkActions() {
		captureAnswersButton.setOnAction(_ -> captureAnswers());
		captureMcqExplanationsButton.setOnAction(_ -> captureMcqExplanations());
		captureQuestionsButton.setOnAction(_ -> captureQuestions());
		completeSelectedAnswerButton.setOnAction(_ -> completeSelectedAnswer());
		completeSelectedQuestionButton.setOnAction(_ -> completeSelectedQuestion());
		selectAllUnknownButton.setOnAction(_ -> selectAllUnknownShown());
		setSelectedMultipleChoiceButton.setOnAction(_ -> applyBulkResponseType(QuestionResponseType.MULTIPLE_CHOICE));
		setSelectedWrittenResponseButton.setOnAction(_ -> applyBulkResponseType(QuestionResponseType.WRITTEN_RESPONSE));
	}

	private void configureQuestionWorkControls() {
		completeSelectedAnswerButton.setId("corpus-dashboard-complete-answer");
		completeSelectedAnswerButton.setTooltip(new Tooltip("Complete the missing Answer for the selected Question."));
		completeSelectedAnswerButton.setDisable(true);
		questionViewBox.setId("corpus-dashboard-question-view");
		questionResultCountLabel.setId("corpus-dashboard-question-count");
		questionTable.setId("corpus-dashboard-question-work");
		questionViewBox.getItems().setAll(QuestionCorpusCompletionFilter.values());
		questionViewBox.setValue(QuestionCorpusCompletionFilter.INCOMPLETE);
		questionViewBox.setConverter(new QuestionCorpusAuditFilterConverter<>(this::completionLabel));
		questionTable.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);

		// The structural hierarchy is now compact enough for Question Work to use the
		// remaining Dashboard height rather than being artificially capped.
		questionTable.setPrefHeight(QUESTION_TABLE_HEIGHT);
		questionTable.setMaxHeight(Double.MAX_VALUE);
		questionTable.getSelectionModel().setSelectionMode(SelectionMode.MULTIPLE);

		// Question Work can span several Exams and booklets, so each row carries enough
		// source context to identify the Question without relying on its code alone.
		TableColumn<QuestionCorpusWorkItem, String> providerColumn = new TableColumn<>("Provider");
		providerColumn.setCellValueFactory(
				data -> new ReadOnlyStringWrapper(data.getValue().question().getExam().getProvider().getName()));
		TableColumn<QuestionCorpusWorkItem, Number> yearColumn = new TableColumn<>("Year");
		yearColumn.setCellValueFactory(
				data -> new ReadOnlyObjectWrapper<Number>(data.getValue().question().getExam().getYear()));
		TableColumn<QuestionCorpusWorkItem, String> examColumn = new TableColumn<>("Exam");
		examColumn
				.setCellValueFactory(data -> new ReadOnlyStringWrapper(data.getValue().question().getExam().getName()));
		TableColumn<QuestionCorpusWorkItem, String> bookletColumn = new TableColumn<>("Booklet");
		bookletColumn.setCellValueFactory(
				data -> new ReadOnlyStringWrapper(data.getValue().question().getBooklet().getName()));
		TableColumn<QuestionCorpusWorkItem, String> questionColumn = new TableColumn<>("Question");
		questionColumn
				.setCellValueFactory(data -> new ReadOnlyStringWrapper(data.getValue().question().getQuestionCode()));

		// Lexical String sorting would put 10 before 2. Reuse the model's natural
		// Question-code rule for both default and user-requested Question sorting.
		questionColumn.setComparator(QuestionSourceOrder.questionCodeComparator());
		TableColumn<QuestionCorpusWorkItem, String> typeColumn = new TableColumn<>("Type");
		typeColumn
				.setCellValueFactory(data -> new ReadOnlyStringWrapper(responseTypeLabel(data.getValue().question())));
		TableColumn<QuestionCorpusWorkItem, String> contentColumn = new TableColumn<>("Content");
		contentColumn.setCellValueFactory(data -> new ReadOnlyStringWrapper(
				data.getValue().status().questionContentCaptured() ? "OK" : "MISSING"));
		TableColumn<QuestionCorpusWorkItem, String> answerColumn = new TableColumn<>("Answer");
		answerColumn.setCellValueFactory(data -> new ReadOnlyStringWrapper(answerStatusLabel(data.getValue())));
		TableColumn<QuestionCorpusWorkItem, String> sharedContextColumn = new TableColumn<>("Shared Context");
		sharedContextColumn.setCellValueFactory(data -> new ReadOnlyStringWrapper(
				data.getValue().status().sharedContextResolved() ? "Resolved" : "UNRESOLVED"));
		TableColumn<QuestionCorpusWorkItem, String> problemColumn = new TableColumn<>("Problem");
		problemColumn.setCellValueFactory(data -> new ReadOnlyStringWrapper(problemsLabel(data.getValue())));

		// Use the collection overload because the source columns deliberately use mixed
		// String and numeric value types.
		questionTable.getColumns()
				.setAll(List.<TableColumn<QuestionCorpusWorkItem, ?>>of(providerColumn, yearColumn, examColumn,
						bookletColumn, questionColumn, typeColumn, contentColumn, answerColumn, sharedContextColumn,
						problemColumn));
		centreTableColumns(questionTable);

		// Default presentation preserves complete source hierarchy. Users can still
		// change table sorting explicitly afterwards.
		questionTable.getSortOrder().setAll(List.<TableColumn<QuestionCorpusWorkItem, ?>>of(providerColumn, yearColumn,
				examColumn, bookletColumn, questionColumn));

		// Keep row colouring independent of table cells, sorting and selection.
		questionTable.setRowFactory(_ -> createQuestionWorkStatusRow());
		questionTable.getStylesheets()
				.add(CorpusDashboardPane.class.getResource("booklet-row-status.css").toExternalForm());
	}

	private void configureSelectionActions() {
		examTable.getSelectionModel().selectedItemProperty().addListener((_, _, selected) -> {
			if (selected == null) {
				clearSelectedExam();
				refreshQuestionWork();
				return;
			}

			// An explicit Exam choice ends Subject-wide Question Work.
			// Programmatic selection during a persistence refresh does not.
			if (!refreshingExamTable) {
				subjectWideQuestionWork = false;
			}
			showSelectedExam(selected, null);
			refreshQuestionWork();
		});
		bookletTable.getSelectionModel().selectedItemProperty().addListener((_, _, selected) -> {
			if (selected == null) {
				updateSelectedBookletLabel(null);
				setVisibleAndManaged(bookletWarningLabel, false);
				setVisibleAndManaged(mcqExplanationCoverageLabel, false);
				updateCaptureActionState();
				updateExamAssetsActionState();
				refreshQuestionWork();
				return;
			}

			// Selecting a saved booklet is an intentional narrowing
			// of the currently displayed Question Work scope.
			if (!refreshingExamTable) {
				subjectWideQuestionWork = false;
			}
			showSelectedBooklet(selected);
			refreshQuestionWork();
		});
		questionTable.getSelectionModel().getSelectedItems()
				.addListener((ListChangeListener<QuestionCorpusWorkItem>) _ -> {
					updateBulkActionState();
					updateQuestionActionState();
				});
	}

	private void configureSummaryControls() {
		totalQuestionsButton.setId("corpus-dashboard-summary-total");
		needsAttentionButton.setId("corpus-dashboard-summary-attention");
		missingQuestionsButton.setId("corpus-dashboard-summary-missing-questions");
		missingQuestionsButton.setTooltip(new Tooltip("Show Exams with uncaptured expected Questions or booklets "
				+ "whose expected Question counts are unknown."));
		missingContentButton.setId("corpus-dashboard-summary-missing-content");
		missingAnswerButton.setId("corpus-dashboard-summary-missing-answer");
		missingDescriptorButton.setId("corpus-dashboard-summary-missing-descriptors");
		missingDescriptorButton
				.setTooltip(new Tooltip("Show Questions that have not been classified to a Descriptor."));
		sharedContextButton.setId("corpus-dashboard-summary-shared-context");
		missingMcqExplanationButton.setId("corpus-dashboard-summary-missing-mcq-explanations");
		missingMcqExplanationButton.setTooltip(new Tooltip(
				"Show MCQs still missing required explanation regions, " + "including MCQs without an Answer."));
	}

	private Button createAddExamToExistingCorpusButton() {
		Button button = new Button("Add Exam");
		button.setId("corpus-dashboard-add-exam-existing");
		button.setMinWidth(Region.USE_PREF_SIZE);
		button.setTooltip(new Tooltip("Add an Exam to the current Subject."));

		// Both Dashboard creation entry points share the existing
		// curriculum and Subject authority decision.
		button.disableProperty().bind(addExamButton.disableProperty());
		button.setOnAction(_ -> {
			if (authorityRefreshPending || button.isDisabled()) {
				return;
			}

			// Reuse the existing application-owned Exam creation workflow.
			addExamHandler.run();
		});
		return button;
	}

	private TableCell<BookletCorpusStatus, Boolean> createApplicabilityReviewCell() {
		return new TableCell<>() {

			private final CheckBox checkBox = new CheckBox();
			{
				setAlignment(Pos.CENTER);
				checkBox.setOnAction(_ -> {
					BookletCorpusStatus status = getTableRow() == null ? null : getTableRow().getItem();
					if (status == null || applicabilityReviewChangeInProgress || assignmentExamId != null
							|| status.booklet().getExam().isComplete()
							|| isExamReadOnly(status.booklet().getExam().getId())) {
						return;
					}
					boolean recorded = reviewedBookletIds.contains(status.booklet().getId());
					if (!recorded && !ExamApplicabilityReview.eligibleForReview(status)) {
						return;
					}

					// The application persists the change asynchronously.
					// Only a refreshed authoritative snapshot confirms it.
					applicabilityReviewHandler.accept(status.booklet(), !recorded);
				});
			}

			@Override
			protected void updateItem(Boolean reviewed, boolean empty) {
				super.updateItem(reviewed, empty);
				BookletCorpusStatus status = getTableRow() == null ? null : getTableRow().getItem();
				if (empty || status == null) {
					setGraphic(null);
					setText(null);
					setTooltip(null);
					return;
				}
				long bookletId = status.booklet().getId();
				boolean recorded = reviewedBookletIds.contains(bookletId);
				boolean eligible = ExamApplicabilityReview.eligibleForReview(status);
				checkBox.setId("corpus-dashboard-applicability-reviewed-" + bookletId);
				checkBox.setSelected(recorded && eligible);
				checkBox.setDisable(applicabilityReviewChangeInProgress || assignmentExamId != null
						|| status.booklet().getExam().isComplete() || isExamReadOnly(status.booklet().getExam().getId())
						|| (!recorded && !eligible));
				String explanation;
				if (status.booklet().getExam().isComplete()) {
					explanation = "Exam is complete. Reactivate it before " + "changing applicability review.";
				} else if (!eligible) {
					explanation = "Finish the booklet's expected Question "
							+ "capture, classification and required content "
							+ "before confirming applicability review.";
				} else if (recorded) {
					explanation = "Applicability reviewed. " + "Uncheck to require another review.";
				} else {
					explanation = "Confirm that all Questions and their " + "Revision Output Include/Exclude decisions "
							+ "have been inspected.";
				}
				Tooltip tooltip = new Tooltip(explanation);
				checkBox.setTooltip(tooltip);
				setTooltip(tooltip);
				setText(null);
				setGraphic(checkBox);
			}
		};
	}

	private Label createBoldLabel(String text) {
		Label label = new Label(text);

		// Dashboard field names should remain visually distinct from the values they
		// describe.
		label.setStyle("-fx-font-weight: bold;");
		return label;
	}

	private TableRow<BookletCorpusStatus> createBookletStatusRow() {
		TableRow<BookletCorpusStatus> row = new TableRow<>();

		// JavaFX reuses rows when scrolling and replacing table content.
		row.itemProperty().addListener((_, _, _) -> updateBookletRowState(row));
		row.emptyProperty().addListener((_, _, _) -> updateBookletRowState(row));
		return row;
	}

	private TableRow<ExamCorpusStatus> createExamStatusRow() {
		TableRow<ExamCorpusStatus> row = new TableRow<>();
		row.itemProperty().addListener((_, _, _) -> updateExamRowState(row));
		row.emptyProperty().addListener((_, _, _) -> updateExamRowState(row));
		return row;
	}

	private ScrollPane createHorizontalScrollRow(String id, HBox content) {
		ScrollPane scrollPane = new ScrollPane(content);
		scrollPane.setId(id);

		// Retain the natural width of the controls so that narrow panels
		// scroll horizontally rather than clipping or shrinking buttons.
		scrollPane.setFitToWidth(false);
		scrollPane.setFitToHeight(true);
		scrollPane.setHbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
		scrollPane.setVbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);

		// Let the enclosing SplitPane control the available width.
		scrollPane.setMinWidth(0);
		scrollPane.setMaxWidth(Double.MAX_VALUE);

		// Use the default JavaFX theme styling. In particular, do not
		// override background-related CSS lookups used by text colours.
		return scrollPane;
	}

	private TableRow<QuestionCorpusWorkItem> createQuestionWorkStatusRow() {
		TableRow<QuestionCorpusWorkItem> row = new TableRow<>();

		// Virtualised rows must discard the previous Question's colour state
		// whenever JavaFX assigns another item or empties the row.
		row.itemProperty().addListener((_, _, _) -> updateQuestionWorkRowState(row));
		row.emptyProperty().addListener((_, _, _) -> updateQuestionWorkRowState(row));
		return row;
	}

	private HBox createStatusLegendEntry(String id, String text, String colourClass) {
		Region swatch = new Region();
		swatch.setId("corpus-dashboard-status-swatch-" + id);
		swatch.getStyleClass().addAll("dashboard-status-swatch", colourClass);
		swatch.setMinSize(24, 14);
		swatch.setPrefSize(24, 14);
		swatch.setMaxSize(24, 14);
		Label label = new Label(text);
		label.setStyle("-fx-font-size: 11px;");
		label.setMinWidth(Region.USE_PREF_SIZE);
		HBox entry = new HBox(4, swatch, label);
		entry.setId("corpus-dashboard-status-legend-" + id);
		entry.setAlignment(Pos.CENTER_LEFT);
		return entry;
	}

	private StackPane createTitledSection(String id, String title, Insets bodyPadding, Node... content) {
		Label titleLabel = new Label(title);
		titleLabel.setStyle("-fx-font-weight: bold; -fx-background-color: -fx-background; -fx-padding: 0 5 0 5;");
		VBox body = new VBox(SPACING, content);
		body.setPadding(bodyPadding);
		body.setStyle("-fx-border-color: #b0b0b0; -fx-border-width: 1; -fx-border-radius: 3;");

		// Retain the existing titled-border appearance while allowing
		// compact sections to specify their own body padding.
		StackPane section = new StackPane(body, titleLabel);
		section.setId(id);
		section.setPadding(new Insets(4, 0, 0, 0));
		StackPane.setAlignment(titleLabel, Pos.TOP_LEFT);
		StackPane.setMargin(titleLabel, new Insets(-3, 0, 0, 10));
		return section;
	}

	private StackPane createTitledSection(String id, String title, Node... content) {
		return createTitledSection(id, title, new Insets(14, 10, 10, 10), content);
	}

	private int examWorkCount(ExamCorpusStatus status) {
		int workCount = status.questionSummary().incompleteQuestions();
		long examId = status.exam().getId();
		for (Question question : questions) {
			if (question.getExam().getId() != examId) {
				continue;
			}
			if (!isMissingMcqExplanation(question)) {
				continue;
			}

			// A Question with both an ordinary corpus problem and a
			// missing explanation is already included in incompleteQuestions.
			// Add only explanation work that is not counted elsewhere.
			if (QuestionCorpusAudit.assess(question).isComplete()) {
				workCount++;
			}
		}
		return workCount;
	}

	private List<BookletCorpusStatus> filteredBookletStatuses(ExamCorpusStatus status) {
		if (uncapturedQuestionFilterActive) {

			// Show only booklets contributing known missing Questions
			// or requiring an expectation to be recorded.
			return status.bookletStatuses().stream().filter(this::hasUncapturedOrUnknownQuestions).toList();
		}
		if (!summaryQuestionFilterActive) {
			return status.bookletStatuses();
		}
		Set<Long> matchingBookletIds = new HashSet<>();
		for (QuestionCorpusWorkItem item : summaryFilteredQuestionWork()) {
			if (item.question().getExam().getId() == status.exam().getId()) {
				matchingBookletIds.add(item.question().getBooklet().getId());
			}
		}
		return status.bookletStatuses().stream()
				.filter(bookletStatus -> matchingBookletIds.contains(bookletStatus.booklet().getId())).toList();
	}

	private List<ExamCorpusStatus> filteredExamStatuses() {
		List<ExamCorpusStatus> scoped = scopeFilteredExamStatuses();
		if (uncapturedQuestionFilterActive) {

			// Keep Exams with at least one relevant booklet.
			// The headline totals remain based on structural scope,
			// not this drill-down.
			return scoped.stream()
					.filter(status -> status.bookletStatuses().stream().anyMatch(this::hasUncapturedOrUnknownQuestions))
					.toList();
		}
		if (!summaryQuestionFilterActive) {
			return scoped;
		}
		Set<Long> matchingExamIds = new HashSet<>();
		for (QuestionCorpusWorkItem item : summaryFilteredQuestionWork()) {
			matchingExamIds.add(item.question().getExam().getId());
		}
		return scoped.stream().filter(status -> matchingExamIds.contains(status.exam().getId())).toList();
	}

	private List<Question> filteredSummaryQuestions() {
		Set<Long> visibleExamIds = new HashSet<>();
		for (ExamCorpusStatus status : scopeFilteredExamStatuses()) {
			visibleExamIds.add(status.exam().getId());
		}

		// Headline counts follow only the ordinary structural filters. Selecting one of
		// those headline counts must not recalculate the number printed on the button.
		return questions.stream().filter(question -> visibleExamIds.contains(question.getExam().getId())).toList();
	}

	private Question firstMissingAnswerQuestion() {
		BookletCorpusStatus selected = bookletTable.getSelectionModel().getSelectedItem();
		if (selected == null) {
			return null;
		}
		QuestionCorpusFilter filter = new QuestionCorpusFilter(workingSubject.getId(), null, null,
				selected.booklet().getId(), QuestionCorpusCompletionFilter.INCOMPLETE,
				QuestionCorpusProblem.MISSING_ANSWER);
		return QuestionCorpusQueue.build(questions, filter).stream().filter(item -> canCaptureAnswer(item.question()))
				.filter(item -> item.status().questionContentCaptured() && item.status().sharedContextResolved()
						&& item.status().responseTypeResolved())
				.map(QuestionCorpusWorkItem::question).findFirst().orElse(null);
	}

	private Question firstMissingMcqExplanationQuestion(BookletCorpusStatus bookletStatus) {
		if (bookletStatus == null || !bookletStatus.mcqExplanationCoverage().explanationCapable()) {
			return null;
		}
		return questions.stream().filter(question -> question.getBooklet().getId() == bookletStatus.booklet().getId())
				.filter(this::canCaptureAnswer).filter(this::isMissingMcqExplanation)
				.sorted(QuestionSourceOrder.comparator()).findFirst().orElse(null);
	}

	private Question firstQuestionCaptureWorkQuestion(BookletCorpusStatus selected) {
		if (selected == null || authorityRefreshPending) {
			return null;
		}
		if (isExamReadOnly(selected.booklet().getExam().getId())) {
			return null;
		}
		if (assignmentExamId != null && selected.booklet().getExam().getId() != assignmentExamId.longValue()) {
			return null;
		}
		QuestionCorpusFilter filter = new QuestionCorpusFilter(workingSubject.getId(), null, null,
				selected.booklet().getId(), QuestionCorpusCompletionFilter.INCOMPLETE, null);
		return QuestionCorpusQueue.build(questions, filter).stream().filter(item -> {
			Question question = item.question();

			// Eligible issued Questions must enter initial body
			// capture before falling back to new Question capture.
			if (canCaptureIssuedQuestionBody(question)) {
				return true;
			}

			// Preserve ordinary imported Question eligibility.
			// Other read-only Questions cannot be corrected.
			return !isQuestionReadOnly(question)
					&& (item.status().hasProblem(QuestionCorpusProblem.MISSING_QUESTION_CONTENT)
							|| item.status().hasProblem(QuestionCorpusProblem.UNRESOLVED_SHARED_CONTEXT));
		}).map(QuestionCorpusWorkItem::question).findFirst().orElse(null);
	}

	private String formatCurriculumMappingCoverage(CurriculumMappingCoverage coverage) {
		CurriculumMappingLevelCoverage descriptors = coverage.descriptorCoverage();
		CurriculumMappingLevelCoverage subtopics = coverage.subtopicCoverage();
		int total = descriptors.total() + subtopics.total();
		int reviewed = descriptors.deliberatelyReviewed() + subtopics.deliberatelyReviewed();
		int unreviewed = descriptors.unreviewed() + subtopics.unreviewed();
		int inconsistent = descriptors.inconsistent() + subtopics.inconsistent();
		int remaining = unreviewed + inconsistent;
		String pair = coverage.sourceVersion().getName() + " \u2192 " + coverage.targetVersion().getName();

		// A syllabus pair with no applicable Descriptor or Subtopic source nodes has no
		// review work and must not be presented as incomplete.
		if (total == 0) {
			return pair + ": not applicable";
		}

		// Completed mapping review remains independent of Question/Exam completeness.
		if (remaining == 0) {
			return pair + ": complete (" + reviewed + "/" + total + " resolved)";
		}
		return pair + ": " + reviewed + "/" + total + " resolved; " + remaining + " remaining (" + unreviewed
				+ " unreviewed, " + inconsistent + " inconsistent)";
	}

	private boolean hasUncapturedOrUnknownQuestions(BookletCorpusStatus status) {
		Integer missing = status.uncapturedTopLevelQuestionCount();

		// Unknown is retained for planning review, but never added
		// to the known numeric Question shortfall.
		return missing == null || missing.intValue() > 0;
	}

	private void inspectSelectedBookletQuestions() {
		ExamCorpusStatus selectedExam = examTable.getSelectionModel().getSelectedItem();
		BookletCorpusStatus selectedBooklet = bookletTable.getSelectionModel().getSelectedItem();
		if (selectedExam == null || selectedBooklet == null) {
			return;
		}

		// Booklet inspection retains the owning Exam as context while narrowing Search
		// to the explicitly selected Question booklet.
		questionInspectionHandler.accept(selectedExam.exam(), selectedBooklet.booklet());
	}

	private void inspectSelectedExamQuestions() {
		ExamCorpusStatus selectedExam = examTable.getSelectionModel().getSelectedItem();
		if (selectedExam == null) {
			return;
		}

		// A null booklet deliberately means all Questions belonging to this Exam.
		questionInspectionHandler.accept(selectedExam.exam(), null);
	}

	private boolean isBookletApplicabilityReviewed(BookletCorpusStatus status) {

		// A persisted confirmation alone cannot overcome a known
		// incomplete or invalid booklet audit.
		return reviewedBookletIds.contains(status.booklet().getId())
				&& ExamApplicabilityReview.eligibleForReview(status);
	}

	private boolean isExamApplicabilityReviewed(ExamCorpusStatus status) {
		return ExamApplicabilityReview.allBookletsReviewed(status.assetExpectations(), status.bookletStatuses(),
				reviewedBookletIds);
	}

	private boolean isExamReadOnly(long examId) {
		return importedSubjectReadOnly || coordinatorExamLocks.containsKey(examId);
	}

	private boolean isMissingMcqExplanation(Question question) {
		if (question == null || question.getResponseType() != QuestionResponseType.MULTIPLE_CHOICE) {
			return false;
		}
		BookletCorpusStatus bookletStatus = bookletStatusFor(question);
		if (bookletStatus == null || !bookletStatus.mcqExplanationCoverage().explanationCapable()) {
			return false;
		}

		// Explanation completeness is independent of A-D Answer completeness.
		return !question.hasAnswer() || question.getAnswer().getRegions().isEmpty();
	}

	private boolean isQuestionReadOnly(Question question) {
		if (question == null) {
			return false;
		}
		return isExamReadOnly(question.getExam().getId())
				|| (assignmentExamId != null && contributorBaselineQuestionIds.contains(question.getId()));
	}

	private boolean isSelectedExamReadOnly() {
		ExamCorpusStatus selected = examTable.getSelectionModel().getSelectedItem();
		return selected != null && isExamReadOnly(selected.exam().getId());
	}

	private void manageSelectedExamAssets() {
		ExamCorpusStatus selectedExam = examTable.getSelectionModel().getSelectedItem();

		// Recheck navigation availability at the action boundary rather than
		// relying exclusively on normal JavaFX button activation.
		if (authorityRefreshPending || manageExamAssetsButton.isDisabled() || selectedExam == null) {
			return;
		}
		BookletCorpusStatus selectedBooklet = bookletTable.getSelectionModel().getSelectedItem();

		// Exam / Assets is a general Dashboard management route, not merely a repair
		// action. Preserve booklet scope whenever the user has deliberately selected
		// one.
		ExamBooklet targetBooklet = selectedBooklet == null ? null : selectedBooklet.booklet();
		examAssetsHandler.accept(selectedExam.exam(), targetBooklet);
	}

	private List<CurriculumMappingCoverage> mappingCoveragesForWorkingSubject(
			List<CurriculumMappingCoverage> sourceCoverages) {
		if (sourceCoverages == null) {
			throw new NullPointerException("mappingCoverages");
		}
		for (CurriculumMappingCoverage coverage : sourceCoverages) {
			if (coverage == null) {
				throw new NullPointerException("mappingCoverages contains null");
			}
		}

		// Persistent Subject identity is the authoritative Dashboard boundary for
		// mapping review just as it is for Exam and Question state.
		return sourceCoverages.stream()
				.filter(coverage -> coverage.sourceVersion().getSubject().getId() == workingSubject.getId()
						&& coverage.targetVersion().getSubject().getId() == workingSubject.getId())
				.toList();
	}

	private String mcqExplanationCoverageText(BookletCorpusStatus status) {
		McqExplanationCoverage coverage = status.mcqExplanationCoverage();

		// With no eligible MCQs, there is no explanation-coverage denominator.
		// This includes empty and written-response-only booklets.
		if (!coverage.explanationCapable() || coverage.eligibleQuestionCount() == 0) {
			return "—";
		}
		return coverage.capturedExplanationCount() + " / " + coverage.eligibleQuestionCount();
	}

	private List<Question> missingDescriptorQuestionsShown() {
		return questionTable.getItems().stream()
				.filter(item -> item.status().hasProblem(QuestionCorpusProblem.MISSING_DESCRIPTOR))
				.map(QuestionCorpusWorkItem::question).toList();
	}

	private List<QuestionCorpusWorkItem> missingMcqExplanationWorkItems(List<Question> sourceQuestions) {

		// Reuse ordinary Question audit status for all existing columns. Explanation
		// absence is a separate Dashboard work dimension rather than a new
		// QuestionCorpusProblem.
		return sourceQuestions.stream().filter(this::isMissingMcqExplanation)
				.map(question -> new QuestionCorpusWorkItem(question, QuestionCorpusAudit.assess(question))).toList();
	}

	private String nullableCount(Integer count) {

		// An absent planning count is different from zero. State that explicitly
		// rather than displaying the same dash used elsewhere for "no problem".
		return count == null ? "not recorded" : count.toString();
	}

	private void populateFilterOptions() {
		List<ExamCorpusStatus> availableStatuses = examStatuses.stream()
				.filter(status -> assignmentExamId == null || status.exam().getId() == assignmentExamId.longValue())
				.toList();
		Map<Long, ExamProvider> providers = new LinkedHashMap<>();
		for (ExamCorpusStatus status : availableStatuses) {
			ExamProvider provider = status.exam().getProvider();
			providers.putIfAbsent(provider.getId(), provider);
		}
		providerBox.getItems().setAll(providers.values().stream()
				.sorted(Comparator.comparing(ExamProvider::getName).thenComparingLong(ExamProvider::getId)).toList());
		yearBox.getItems().setAll(availableStatuses.stream().map(status -> status.exam().getYear()).distinct()
				.sorted(Comparator.reverseOrder()).toList());
	}

	private String presentExpected(int present, Integer expected) {
		return present + " / " + nullableCount(expected);
	}

	private String problemLabel(QuestionCorpusProblem problem) {
		return switch (problem) {
		case MISSING_QUESTION_CONTENT -> "Missing question content";
		case MISSING_ANSWER -> "Missing answer";
		case UNRESOLVED_SHARED_CONTEXT -> "Shared Context";
		case UNKNOWN_RESPONSE_TYPE -> "Unknown type";
		case MISSING_DESCRIPTOR -> "Missing descriptor";
		};
	}

	private String problemsLabel(QuestionCorpusWorkItem item) {
		StringBuilder text = new StringBuilder();
		for (QuestionCorpusProblem problem : QuestionCorpusProblem.values()) {
			if (!item.status().hasProblem(problem)) {
				continue;
			}
			if (!text.isEmpty()) {
				text.append(", ");
			}
			text.append(problemLabel(problem));
		}
		if (isMissingMcqExplanation(item.question())) {
			if (!text.isEmpty()) {
				text.append(", ");
			}

			// Required explanation absence is deliberately a Dashboard work dimension,
			// not a false MISSING_ANSWER audit problem.
			text.append("Missing MCQ explanation");
		}
		return text.isEmpty() ? "—" : text.toString();
	}

	private String questionAssetCount(ExamCorpusStatus status) {
		ExamAssetExpectations expectations = status.assetExpectations();
		return presentExpected(expectations.availableQuestionBookletCount(),
				expectations.expectedQuestionBookletCount());
	}

	private List<Question> questionsForSelectedScope() {
		ExamCorpusStatus selectedExam = examTable.getSelectionModel().getSelectedItem();
		if (selectedExam == null) {
			return List.of();
		}
		BookletCorpusStatus selectedBooklet = bookletTable.getSelectionModel().getSelectedItem();
		return questions.stream().filter(question -> question.getExam().getId() == selectedExam.exam().getId())
				.filter(question -> selectedBooklet == null
						|| question.getBooklet().getId() == selectedBooklet.booklet().getId())
				.toList();
	}

	private List<Question> questionsForWorkingSubject(List<Question> sourceQuestions) {
		if (sourceQuestions == null) {
			throw new NullPointerException("questions");
		}
		for (Question question : sourceQuestions) {
			if (question == null) {
				throw new NullPointerException("questions contains null");
			}
		}

		// Persistent Subject identity is authoritative across reconstructed repository
		// domain objects.
		return sourceQuestions.stream()
				.filter(question -> question.getExam().getSubject().getId() == workingSubject.getId()).toList();
	}

	private QuestionCorpusFilter questionWorkFilter() {
		QuestionCorpusCompletionFilter completion = questionViewBox.getValue();

		// Questions have already been narrowed to selected Exam/booklet scope, so the
		// domain filter only needs Subject and ordinary completeness/problem criteria.
		return new QuestionCorpusFilter(workingSubject.getId(), null, null, null, completion, selectedQuestionProblem);
	}

	private void refreshBookletRowStyles() {

		// Re-evaluate existing visible rows when persisted review state changes.
		// Newly created and reused rows are covered by their property listeners.
		for (Node node : bookletTable.lookupAll(".table-row-cell")) {
			if (node instanceof TableRow<?> row) {
				updateBookletRowState(row);
			}
		}
	}

	private void refreshCurriculumMappingSummary() {
		if (!curriculumAvailable) {

			// No syllabus version exists for this Subject yet. Distinguish that onboarding
			// state from a valid curriculum that simply has no historical mapping pair.
			mapCurriculumButton.setDisable(true);
			curriculumMappingSummaryLabel.setText("No curriculum has been added.");
			return;
		}
		mapCurriculumButton
				.setDisable(importedSubjectReadOnly || assignmentExamId != null || mappingCoverages.isEmpty());
		if (mappingCoverages.isEmpty()) {

			// Curriculum exists, but no historical-to-current pair currently requires
			// mapping review.
			curriculumMappingSummaryLabel.setText("No mapping review is currently available.");
			return;
		}
		StringBuilder summary = new StringBuilder();
		for (CurriculumMappingCoverage coverage : mappingCoverages) {
			if (!summary.isEmpty()) {
				summary.append("    |    ");
			}
			summary.append(formatCurriculumMappingCoverage(coverage));
		}

		// Mapping review is deliberately displayed without changing any corpus summary
		// counts or ordinary Question-work filters.
		curriculumMappingSummaryLabel.setText(summary.toString());
	}

	private void refreshDashboard() {
		Long preferredExamId = selectedExamId();
		Long preferredBookletId = selectedBookletId();

		// Curriculum availability controls whether Exam creation is a valid next
		// action.
		updateAddExamActionState();
		refreshSummaryControls();

		// Curriculum mapping review is a parallel Subject status dimension rather than
		// part of Exam or Question completeness.
		refreshCurriculumMappingSummary();
		refreshExamTable(preferredExamId, preferredBookletId);
		refreshQuestionWork();
	}

	private void refreshExamRowStyles() {

		// Review confirmations can change without replacing Exam records.
		for (Node node : examTable.lookupAll(".table-row-cell")) {
			if (node instanceof TableRow<?> row) {
				updateExamRowState(row);
			}
		}
	}

	private void refreshExamTable(Long preferredExamId, Long preferredBookletId) {
		try (var _ = DashboardPerformanceScope.start("dashboard.selection.exams")) {
			updateExamEmptyState();
			List<ExamCorpusStatus> filtered = filteredExamStatuses();
			refreshingExamTable = true;
			try {
				examTable.getItems().setAll(filtered);
				if (subjectWideQuestionWork) {

					// Subject-wide Question Work has no selected Exam.
					examTable.getSelectionModel().clearSelection();
					clearSelectedExam();
					return;
				}
				ExamCorpusStatus preferred = preferredExamId == null ? null
						: filtered.stream().filter(status -> status.exam().getId() == preferredExamId.longValue())
								.findFirst().orElse(null);
				if (preferred != null) {
					examTable.getSelectionModel().select(preferred);
					showSelectedExam(preferred, preferredBookletId);
					return;
				}
				if (!filtered.isEmpty()) {
					ExamCorpusStatus first = filtered.getFirst();
					examTable.getSelectionModel().select(first);

					// Rebuild the Booklet presentation explicitly even when
					// JavaFX retains the same selected table index.
					showSelectedExam(first, null);
					return;
				}
				examTable.getSelectionModel().clearSelection();
				clearSelectedExam();
			} finally {
				refreshingExamTable = false;
			}
		}
	}

	private void refreshQuestionWork() {
		try (var _ = DashboardPerformanceScope.start("dashboard.selection.questions")) {
			List<QuestionCorpusWorkItem> workItems;
			if (subjectWideQuestionWork) {

				// The exact same Subject and structural scope supplies both
				// the headline count and its displayed Question records.
				workItems = summaryFilteredQuestionWork();
			} else if (mcqExplanationFilterActive) {
				workItems = missingMcqExplanationWorkItems(questionsForSelectedScope());
			} else {

				// An explicit Exam/booklet selection narrows Question Work
				// without discarding the requested completeness filter.
				workItems = QuestionCorpusQueue.build(questionsForSelectedScope(), questionWorkFilter());
			}
			questionTable.getItems().setAll(workItems);
			questionTable.sort();

			// Never carry a previous row selection into a different scope,
			// where the same row index could represent another Question.
			questionTable.getSelectionModel().clearSelection();
			questionResultCountLabel.setText(String.format("Showing %d Questions", workItems.size()));
			List<Question> missingDescriptors = missingDescriptorQuestionsShown();
			assignQuestionWorkDescriptorsButton.setDisable(importedSubjectReadOnly || assignmentExamId != null
					|| isSelectedExamReadOnly() || missingDescriptors.isEmpty()
					|| missingDescriptors.stream().anyMatch(this::isQuestionReadOnly));
			updateBulkActionState();
			updateCaptureActionState();
			updateQuestionActionState();
		}
	}

	private void refreshSummaryControls() {
		List<Question> summaryQuestions = filteredSummaryQuestions();
		QuestionCorpusSummary summary = QuestionCorpusQueue.summarise(summaryQuestions);
		totalQuestionsButton.setText(summary.totalQuestions() + " Questions");
		needsAttentionButton.setText(summary.incompleteQuestions() + " Need attention");
		List<ExamCorpusStatus> scopedExams = scopeFilteredExamStatuses();
		int uncaptured = scopedExams.stream().mapToInt(ExamCorpusStatus::knownUncapturedTopLevelQuestionCount).sum();
		int unknownBooklets = scopedExams.stream().mapToInt(ExamCorpusStatus::unknownQuestionExpectationBookletCount)
				.sum();

		// The numeric total includes only known shortfalls. An unknown
		// expectation cannot be interpreted as zero outstanding Questions.
		String missingQuestionsText = uncaptured + " Missing Questions";
		if (unknownBooklets > 0) {
			missingQuestionsText += " (+" + unknownBooklets + " booklet" + (unknownBooklets == 1 ? "" : "s")
					+ " unknown)";
		}
		missingQuestionsButton.setText(missingQuestionsText);
		missingQuestionsButton.setDisable(uncaptured == 0 && unknownBooklets == 0);
		missingContentButton.setText(summary.missingQuestionContent() + " Missing question content");
		missingAnswerButton.setText(summary.missingAnswer() + " Missing answers");

		// Preserve the existing independent classification audit.
		long missingDescriptors = summaryQuestions.stream().filter(
				question -> QuestionCorpusAudit.assess(question).hasProblem(QuestionCorpusProblem.MISSING_DESCRIPTOR))
				.count();
		missingDescriptorButton.setText(missingDescriptors + " Missing descriptors");
		sharedContextButton.setText(summary.unresolvedSharedContext() + " Shared Context");
		int missingExplanations = scopedExams.stream()
				.mapToInt(status -> status.mcqExplanationSummary().missingExplanationCount()).sum();
		missingMcqExplanationButton.setText(missingExplanations + " Missing MCQ explanations");
	}

	private String responseTypeLabel(Question question) {
		return switch (question.getResponseType()) {
		case MULTIPLE_CHOICE -> "Multiple choice";
		case WRITTEN_RESPONSE -> "Written";
		case UNKNOWN -> "UNKNOWN";
		};
	}

	private void restoreTableScrollPositions(Map<ScrollBar, Double> positions) {

		// Update table layout before restoring the existing scrollbars.
		// A shorter refreshed table may require a smaller scroll value.
		layout();
		positions.forEach((scrollBar, value) -> {
			if (scrollBar.getScene() != null) {
				scrollBar.setValue(Math.max(scrollBar.getMin(), Math.min(scrollBar.getMax(), value)));
			}
		});
	}

	private List<ExamCorpusStatus> scopeFilteredExamStatuses() {
		ExamProvider provider = providerBox.getValue();
		Integer year = yearBox.getValue();
		ExamCaptureState state = examStateBox.getValue();

		// Assignment scope is an additional mandatory restriction.
		// Ordinary Provider/Year/State filters may narrow it further
		// but can never expose another Exam.
		return examStatuses.stream()
				.filter(status -> assignmentExamId == null || status.exam().getId() == assignmentExamId.longValue())
				.filter(status -> provider == null || status.exam().getProvider().getId() == provider.getId())
				.filter(status -> year == null || status.exam().getYear() == year.intValue())
				.filter(status -> state == null || status.declaredCaptureState() == state).toList();
	}

	private void selectAllUnknownShown() {
		questionTable.getSelectionModel().clearSelection();
		for (int index = 0; index < questionTable.getItems().size(); index++) {
			QuestionCorpusWorkItem item = questionTable.getItems().get(index);
			if (item.question().getResponseType() == QuestionResponseType.UNKNOWN) {
				questionTable.getSelectionModel().select(index);
			}
		}
		updateBulkActionState();
	}

	private Long selectedBookletId() {
		BookletCorpusStatus selected = bookletTable.getSelectionModel().getSelectedItem();
		return selected == null ? null : Long.valueOf(selected.booklet().getId());
	}

	private Long selectedExamId() {
		ExamCorpusStatus selected = examTable.getSelectionModel().getSelectedItem();
		return selected == null ? null : Long.valueOf(selected.exam().getId());
	}

	private List<Question> selectedQuestionsForBulkUpdate() {
		List<QuestionCorpusWorkItem> selected = List.copyOf(questionTable.getSelectionModel().getSelectedItems());
		if (selected.isEmpty()) {
			return List.of();
		}

		// Reject the whole selection rather than overwriting any already-authoritative
		// response type.
		if (selected.stream().anyMatch(item -> item.question().getResponseType() != QuestionResponseType.UNKNOWN)) {
			return List.of();
		}
		return selected.stream().map(QuestionCorpusWorkItem::question).toList();
	}

	private void setVisibleAndManaged(Node node, boolean visible) {
		node.setVisible(visible);
		node.setManaged(visible);
	}

	private void showSelectedBooklet(BookletCorpusStatus status) {
		updateSelectedBookletLabel(status);
		String warning = bookletWarningText(status);
		bookletWarningLabel.setText(warning);
		setVisibleAndManaged(bookletWarningLabel, !warning.isBlank());
		if (status.mcqExplanationCoverage().explanationCapable()) {
			mcqExplanationCoverageLabel
					.setText(String.format("MCQ explanation coverage for selected booklet: %d / %d eligible Questions",
							status.mcqExplanationCoverage().capturedExplanationCount(),
							status.mcqExplanationCoverage().eligibleQuestionCount()));
		} else {
			mcqExplanationCoverageLabel.setText("MCQ explanation coverage for selected booklet: not available");
		}
		setVisibleAndManaged(mcqExplanationCoverageLabel, true);

		// Structural investigation and operational capture remain independent actions
		// for the same selected booklet.
		updateCaptureActionState();
		updateExamAssetsActionState();
	}

	private void showSelectedExam(ExamCorpusStatus status, Long preferredBookletId) {
		updateSelectedExamSummary(status);
		List<BookletCorpusStatus> displayedBooklets = filteredBookletStatuses(status);
		bookletTable.getItems().setAll(displayedBooklets);
		bookletTable.getSelectionModel().clearSelection();
		updateSelectedBookletLabel(null);
		setVisibleAndManaged(bookletWarningLabel, false);
		setVisibleAndManaged(mcqExplanationCoverageLabel, false);

		// Booklet capture requires an explicit booklet selection. Exam-wide structural
		// management and lifecycle operate directly from the selected Exam.
		updateCaptureActionState();
		updateExamAssetsActionState();
		updateExamLifecycleActionState();
		if (preferredBookletId == null) {
			return;
		}
		BookletCorpusStatus preferred = displayedBooklets.stream()
				.filter(bookletStatus -> bookletStatus.booklet().getId() == preferredBookletId.longValue()).findFirst()
				.orElse(null);
		if (preferred != null) {
			bookletTable.getSelectionModel().select(preferred);
			showSelectedBooklet(preferred);
		}
	}

	private QuestionCorpusWorkItem singleSelectedQuestionWorkItem() {
		List<QuestionCorpusWorkItem> selected = List.copyOf(questionTable.getSelectionModel().getSelectedItems());

		// Direct capture actions operate on exactly one explicit Question.
		// Multi-selection
		// remains reserved for the existing bulk UNKNOWN response-type workflow.
		return selected.size() == 1 ? selected.getFirst() : null;
	}

	private List<ExamCorpusStatus> statusesForWorkingSubject(List<ExamCorpusStatus> statuses) {
		if (statuses == null) {
			throw new NullPointerException("examStatuses");
		}
		for (ExamCorpusStatus status : statuses) {
			if (status == null) {
				throw new NullPointerException("examStatuses contains null");
			}
		}

		// Persistent Subject identity is the authoritative Dashboard boundary.
		return statuses.stream().filter(status -> status.exam().getSubject().getId() == workingSubject.getId())
				.toList();
	}

	private List<QuestionCorpusWorkItem> summaryFilteredQuestionWork() {
		if (mcqExplanationFilterActive) {

			// Explanation drill-down uses the same Provider/Year/Exam-state Subject scope
			// as the other headline indicators, but not ordinary Question incompleteness.
			return missingMcqExplanationWorkItems(filteredSummaryQuestions());
		}

		// Summary buttons are calculated over Provider/Year/Exam-state scope rather
		// than over an already selected Exam or booklet.
		QuestionCorpusFilter filter = new QuestionCorpusFilter(workingSubject.getId(), null, null, null,
				questionViewBox.getValue(), selectedQuestionProblem);
		return QuestionCorpusQueue.build(filteredSummaryQuestions(), filter);
	}

	private void updateAddExamActionState() {

		// All required Exam structure is issued by the coordinator.
		if (assignmentExamId != null || importedSubjectReadOnly) {
			addExamButton.setDisable(true);
			noExamsLabel.setText(assignmentExamId != null ? "The assigned Exam is supplied by the coordinator."
					: "This Subject is an imported read-only snapshot.");
			return;
		}
		addExamButton.setDisable(!curriculumAvailable);
		if (!curriculumAvailable) {
			noExamsLabel.setText("Add curriculum before adding an Exam.");
			return;
		}
		noExamsLabel.setText("No Exams have been added.");
	}

	private void updateBookletRowState(TableRow<?> row) {
		BookletCorpusStatus status = row.isEmpty() || !(row.getItem() instanceof BookletCorpusStatus booklet) ? null
				: booklet;

		// An audit finding or incomplete review eligibility represents
		// outstanding corpus work, independently of the review checkbox.
		boolean attention = status != null
				&& (status.requiresAttention() || !ExamApplicabilityReview.eligibleForReview(status));
		boolean clear = status != null && !attention && isBookletApplicabilityReviewed(status);
		boolean pending = status != null && !attention && !clear;

		// Explicitly reset every state because JavaFX reuses table rows.
		row.pseudoClassStateChanged(BOOKLET_ROW_ATTENTION, attention);
		row.pseudoClassStateChanged(BOOKLET_ROW_PENDING, pending);
		row.pseudoClassStateChanged(BOOKLET_ROW_CLEAR, clear);
	}

	private void updateBulkActionState() {
		boolean readOnly = importedSubjectReadOnly || assignmentExamId != null || isSelectedExamReadOnly();
		boolean unknownVisible = questionTable.getItems().stream()
				.anyMatch(item -> item.question().getResponseType() == QuestionResponseType.UNKNOWN
						&& !isQuestionReadOnly(item.question()));
		selectAllUnknownButton.setDisable(readOnly || !unknownVisible);
		List<Question> selected = selectedQuestionsForBulkUpdate();
		boolean validSelection = !readOnly && !selected.isEmpty()
				&& selected.stream().noneMatch(this::isQuestionReadOnly);
		setSelectedMultipleChoiceButton.setDisable(!validSelection);
		setSelectedWrittenResponseButton.setDisable(!validSelection);
	}

	private void updateCaptureActionState() {
		try (var _ = DashboardPerformanceScope.start("dashboard.eligibility.booklet")) {
			BookletCorpusStatus selected = bookletTable.getSelectionModel().getSelectedItem();
			if (importedSubjectReadOnly || isSelectedExamReadOnly()) {
				assignDescriptorsButton.setDisable(true);
				captureQuestionsButton.setDisable(true);
				captureAnswersButton.setDisable(true);
				captureMcqExplanationsButton.setDisable(true);
				return;
			}

			// Workers cannot bulk-correct the classifications of issued Questions.
			// They can classify new work in the ordinary capture workspace.
			assignDescriptorsButton.setDisable(
					assignmentExamId != null || selected == null || selected.questionsWithoutDescriptorCount() == 0);
			Question existingQuestionWork = firstQuestionCaptureWorkQuestion(selected);
			boolean questionCaptureAvailable = selected != null && selected.questionPdfAvailable()
					&& (existingQuestionWork != null || !selected.booklet().getExam().isComplete());
			captureQuestionsButton.setDisable(!questionCaptureAvailable);
			captureAnswersButton.setDisable(selected == null || firstMissingAnswerQuestion() == null);
			captureMcqExplanationsButton
					.setDisable(selected == null || firstMissingMcqExplanationQuestion(selected) == null);
		}
	}

	private void updateExamAssetsActionState() {
		ExamCorpusStatus selectedExam = examTable.getSelectionModel().getSelectedItem();
		boolean selected = selectedExam != null;
		boolean locked = selected && isSelectedExamReadOnly();
		boolean complete = selected && selectedExam.declaredCaptureState() == ExamCaptureState.COMPLETE;
		boolean coordinatorContext = assignmentExamId == null;

		// Read-only authority changes the permitted workspace mode,
		// rather than preventing inspection of authorised Exam assets.
		boolean inspection = importedSubjectReadOnly || !coordinatorContext || locked || complete;
		manageExamAssetsButton.setText(inspection ? "View Exam / Assets" : "Manage Exam / Assets");
		boolean outsideAssignment = selected && assignmentExamId != null
				&& selectedExam.exam().getId() != assignmentExamId.longValue();

		// Inspection is available only for a valid selection whose
		// current corpus authority has been established.
		manageExamAssetsButton.setDisable(authorityRefreshPending || !selected || outsideAssignment);

		// Inspection does not grant assignment creation or lifecycle authority.
		createContributorAssignmentButton.setDisable(!selected || !coordinatorContext || locked || complete);
		boolean hasActiveLock = selected && coordinatorExamLocks.containsKey(selectedExam.exam().getId());
		closeContributorAssignmentButton.setDisable(!coordinatorContext || importedSubjectReadOnly || !hasActiveLock);
	}

	private void updateExamEmptyState() {
		boolean noExams = examStatuses.isEmpty();

		// Hide the complete scroll container so an empty scroll area does
		// not remain visible when normal Exam operations are displayed.
		setVisibleAndManaged(examEmptyStateScroll, noExams);
		setVisibleAndManaged(examOperationalContent, !noExams);
		setVisibleAndManaged(bookletsSection, !noExams);
		setVisibleAndManaged(questionWorkSection, !noExams);
	}

	private void updateExamLifecycleActionState() {
		ExamCorpusStatus selected = examTable.getSelectionModel().getSelectedItem();
		if (assignmentExamId != null) {

			// Contributor assignment completion is independent of the
			// authoritative Exam's ACTIVE/COMPLETE lifecycle.
			examLifecycleButton.setText("Coordinator only");
			examLifecycleButton.setDisable(true);
			examLifecycleButton.setTooltip(new Tooltip("Only the coordinator changes Exam lifecycle state."));
			return;
		}
		ExamCorpusStatus selectedExam = examTable.getSelectionModel().getSelectedItem();
		if (selectedExam != null && isSelectedExamReadOnly()) {
			examLifecycleButton.setDisable(true);
			examLifecycleButton.setTooltip(new Tooltip("This Exam is read-only while assigned or imported. "
					+ "Its authoritative lifecycle cannot be changed here."));
			return;
		}
		if (selected == null) {
			examLifecycleButton.setText("Mark Complete");
			examLifecycleButton.setDisable(true);
			examLifecycleButton.setTooltip(new Tooltip("Select an Exam before changing its lifecycle state."));
			return;
		}
		if (examLifecycleChangeInProgress || applicabilityReviewChangeInProgress) {
			examLifecycleButton.setDisable(true);
			examLifecycleButton.setTooltip(new Tooltip("An Exam or booklet status change is in progress."));
			return;
		}
		if (selected.declaredCaptureState() == ExamCaptureState.COMPLETE) {
			examLifecycleButton.setText("Mark Active");
			examLifecycleButton.setDisable(false);
			examLifecycleButton.setTooltip(new Tooltip("Reactivate this Exam for structural changes."));
			return;
		}
		boolean corpusReady = selected.isReadyForCompletion();
		boolean reviewsComplete = isExamApplicabilityReviewed(selected);
		boolean ready = corpusReady && reviewsComplete;
		examLifecycleButton.setText("Mark Complete");
		examLifecycleButton.setDisable(!ready);
		String message;
		if (!corpusReady) {
			message = "Complete expected assets, Question counts " + "and remaining Question work first.";
		} else if (!reviewsComplete) {
			message = "Every expected Question booklet must have " + "Applicability Reviewed confirmed.";
		} else {
			message = "Mark this fully captured and reviewed Exam complete.";
		}
		examLifecycleButton.setTooltip(new Tooltip(message));
	}

	private void updateExamRowState(TableRow<?> row) {
		ExamCorpusStatus status = row.isEmpty() || !(row.getItem() instanceof ExamCorpusStatus exam) ? null : exam;

		// An active coordinator assignment takes precedence over audit colours.
		boolean assigned = status != null && coordinatorExamLocks.containsKey(status.exam().getId());
		boolean ready = status != null && !assigned && !status.requiresAttention() && status.isReadyForCompletion()
				&& !status.bookletStatuses().isEmpty();
		boolean attention = status != null && !assigned && !ready;

		// An Exam is green only when its authoritative audit and review
		// requirements are satisfied and it has been explicitly marked COMPLETE.
		boolean clear = ready && isExamApplicabilityReviewed(status) && status.exam().isComplete();
		boolean pending = ready && !clear;
		row.pseudoClassStateChanged(EXAM_ROW_ASSIGNED, assigned);
		row.pseudoClassStateChanged(EXAM_ROW_ATTENTION, attention);
		row.pseudoClassStateChanged(EXAM_ROW_PENDING, pending);
		row.pseudoClassStateChanged(EXAM_ROW_CLEAR, clear);
		row.setTooltip(assigned ? new Tooltip(
				"ASSIGNED to " + coordinatorExamLocks.get(status.exam().getId()) + ". This Exam is locked for editing.")
				: null);
	}

	private void updateQuestionActionState() {
		try (var _ = DashboardPerformanceScope.start("dashboard.eligibility.question")) {
			QuestionCorpusWorkItem selected = singleSelectedQuestionWorkItem();
			if (selected == null || importedSubjectReadOnly || isSelectedExamReadOnly()) {
				completeSelectedQuestionButton.setDisable(true);
				completeSelectedAnswerButton.setText("Complete Selected Answer");
				completeSelectedAnswerButton.setDisable(true);
				return;
			}
			Question question = selected.question();

			// Question eligibility distinguishes initial body capture
			// from ordinary metadata correction. Answer authority
			// remains independent.
			completeSelectedQuestionButton.setDisable(!canCompleteSelectedQuestion(selected));
			if (canCaptureIssuedQuestionBody(question)) {
				completeSelectedQuestionButton.setTooltip(
						new Tooltip("Capture the missing Question body. " + "Issued metadata is coordinator-owned."));
			} else if (assignmentExamId != null && contributorBaselineQuestionIds.contains(question.getId())
					&& question.isSharedContextUnresolved()) {
				completeSelectedQuestionButton
						.setTooltip(new Tooltip("The coordinator must resolve " + "the missing Shared Context."));
			} else {
				completeSelectedQuestionButton.setTooltip(new Tooltip("Complete missing Question content "
						+ "or unresolved Shared Context " + "for the selected Question."));
			}
			if (isMissingMcqExplanation(question)) {
				completeSelectedAnswerButton.setText("Capture Explanation");
				completeSelectedAnswerButton
						.setTooltip(new Tooltip("Capture the missing MCQ explanation " + "for the selected Question."));
				completeSelectedAnswerButton.setDisable(!canCaptureAnswer(question));
			} else {
				completeSelectedAnswerButton.setText("Complete Selected Answer");
				completeSelectedAnswerButton
						.setTooltip(new Tooltip("Complete the missing Answer " + "for the selected Question."));
				completeSelectedAnswerButton
						.setDisable(!canCaptureAnswer(question) || !canCompleteSelectedAnswer(selected));
			}
		}
	}

	private void updateQuestionWorkRowState(TableRow<?> row) {
		QuestionCorpusWorkItem item = row.isEmpty() || !(row.getItem() instanceof QuestionCorpusWorkItem workItem)
				? null
				: workItem;

		// An ordinarily complete MCQ may still require an explanation.
		// This matches the existing Question Work Problem column.
		boolean attention = item != null && (!item.status().isComplete() || isMissingMcqExplanation(item.question()));
		boolean clear = item != null && !attention;
		row.pseudoClassStateChanged(QUESTION_ROW_ATTENTION, attention);
		row.pseudoClassStateChanged(QUESTION_ROW_CLEAR, clear);
	}

	private void updateSelectedBookletLabel(BookletCorpusStatus bookletStatus) {
		ExamCorpusStatus examStatus = examTable.getSelectionModel().getSelectedItem();
		if (examStatus == null) {
			selectedBookletLabel.setText("Selected booklet: No Exam selected");
			return;
		}
		Exam exam = examStatus.exam();
		String bookletName = bookletStatus == null ? "All booklets" : bookletStatus.booklet().getName();

		// Always derive the Exam identity from the current selection so
		// changing Exams cannot retain the previous Exam's display.
		selectedBookletLabel.setText(String.format("Selected booklet: %s %d — %s — %s", exam.getProvider().getName(),
				exam.getYear(), exam.getName(), bookletName));
	}

	private void updateSelectedExamSummary(ExamCorpusStatus status) {
		if (status == null) {
			selectedExamCountsLabel.setText("");
			setVisibleAndManaged(selectedExamCountsLabel, false);
			return;
		}

		// Exam identity, lifecycle and booklet counts already
		// appear in the table. Retain only additional information.
		String summary = String.format("Questions: %d     Need work: %d", status.questionSummary().totalQuestions(),
				examWorkCount(status));
		String contributor = coordinatorExamLocks.get(status.exam().getId());
		if (contributor != null) {
			summary += "     ASSIGNED to " + contributor;
		}
		selectedExamCountsLabel.setText(summary);
		setVisibleAndManaged(selectedExamCountsLabel, true);
	}

	private String workLabel(ExamCorpusStatus status) {

		// An Exam with completed Question capture still requires work
		// until every expected booklet has been explicitly reviewed.
		return status.isReadyForCompletion() && isExamApplicabilityReviewed(status) ? "—" : "Yes";
	}
}
