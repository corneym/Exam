package au.edu.eq.questionbank.ui.search;

import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.StringJoiner;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Predicate;
import java.util.function.Supplier;
import java.util.function.ToLongFunction;

import au.edu.eq.questionbank.ApplicationPaths;
import au.edu.eq.questionbank.diagnostics.PerformanceOperation;
import au.edu.eq.questionbank.diagnostics.PerformanceRecorder;
import au.edu.eq.questionbank.model.CurriculumLevel;
import au.edu.eq.questionbank.model.CurriculumNode;
import au.edu.eq.questionbank.model.Exam;
import au.edu.eq.questionbank.model.ExamBooklet;
import au.edu.eq.questionbank.model.ExamProvider;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.QuestionResponseType;
import au.edu.eq.questionbank.model.SharedQuestionContext;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.model.SyllabusVersion;
import au.edu.eq.questionbank.repository.assessment.QuestionOutputApplicabilityRepository;
import au.edu.eq.questionbank.repository.curriculum.CurriculumRepository;
import au.edu.eq.questionbank.service.retrieval.QuestionPreviewService;
import au.edu.eq.questionbank.service.retrieval.QuestionRetrievalResult;
import au.edu.eq.questionbank.service.retrieval.QuestionRetrievalService;
import au.edu.eq.questionbank.service.workpackage.ContributorCorpusScope;
import au.edu.eq.questionbank.ui.curriculum.DescriptorComboBoxSupport;
import javafx.animation.PauseTransition;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.beans.property.BooleanProperty;
import javafx.beans.property.ObjectProperty;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyObjectProperty;
import javafx.beans.property.SimpleBooleanProperty;
import javafx.beans.property.SimpleObjectProperty;
import javafx.concurrent.Task;
import javafx.embed.swing.SwingFXUtils;
import javafx.geometry.HPos;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.Tooltip;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.Duration;

/**
 * Curriculum-aware question search pane.
 * <p>
 * Searches automatically against the selected current-curriculum scope from
 * Subject through Unit, Topic, Subtopic and Descriptor. Retrieval runs away
 * from the JavaFX application thread and stale results are discarded when the
 * user changes search scope.
 * <p>
 * The visible workspace is arranged as two task columns. Search controls,
 * matching Questions and basic Question details occupy the left column.
 * Selected-Question classification, revision-output applicability and the
 * Question preview occupy the right column. This keeps the Search workflow
 * vertically compact without changing retrieval or editing semantics.
 */
public class QuestionSearchPane extends BorderPane {

	private static final int PANE_PADDING = 12;
	private static final int DETAIL_ROWS = 6;
	private static final int SECTION_SPACING = 4;
	private static final int SECTION_TOP_PADDING = 6;
	private static final int SELECTOR_COLUMN_GAP = 8;
	private static final int SELECTOR_ROW_GAP = 6;
	private static final double FILTERS_DIVIDER_POSITION = 0.34;
	private static final double RESULTS_DIVIDER_POSITION = 0.59;
	private static final double PREVIEW_DELAY_MILLIS = 40;
	private static final double OUTPUT_LIST_MIN_HEIGHT = 90.0;
	private static final double PREVIEW_VIEWPORT_MIN_HEIGHT = 96.0;
	private static final double PREVIEW_VIEWPORT_PREF_HEIGHT = 210.0;

	// Search services and scope.
	// Complete-bank retrieval is deliberately separate from current-curriculum
	// applicability retrieval. All Questions does not evaluate syllabus mappings.
	private final Supplier<List<Question>> allQuestionsSupplier;
	private final Supplier<ContributorCorpusScope> corpusScopeSupplier;
	private SyllabusVersion currentSyllabus;
	private final CurriculumRepository curriculumRepository;
	private QuestionSearchMetadataFilter metadataFilter;
	private final QuestionOutputApplicabilityRepository outputApplicabilityRepository;
	private final PerformanceRecorder performanceRecorder;
	private final QuestionPreviewService previewService;
	private final QuestionRetrievalService retrievalService;
	private final QuestionSearchNarrowing searchNarrowing;

	// Search inherits the workspace-level Working Subject. It does not own a
	// separate application-level Subject selection.
	private final Subject workingSubject;

	// Background tasks and request generations.
	private Task<?> activeHierarchyTask;
	private PerformanceOperation activeOutputApplicabilityOperation;
	private Task<List<QuestionOutputApplicabilityRow>> activeOutputApplicabilityTask;

	// Output applicability changes save immediately. Keep the active write separate
	// from the background task that reads applicability for a selected Question.
	private Task<Void> activeOutputApplicabilityUpdateTask;
	private PerformanceOperation activePreviewOperation;
	private Task<Optional<BufferedImage>> activePreviewTask;
	private PerformanceOperation activeSearchOperation;

	// Background Search tasks publish only UI-facing Search results.
	private Task<List<QuestionSearchResult>> activeSearchTask;
	private long filterCatalogueGeneration;
	private Task<QuestionSearchFilterCatalogue> filterCatalogueTask;
	private long hierarchyGeneration;
	private long outputApplicabilityGeneration;
	private long previewGeneration;
	private long searchGeneration;

	// Search publication and editing state.
	private boolean disposed;
	private QuestionSearchFilterCatalogue filterCatalogue;

	// Restoring the previously selected result after a cancelled navigation must
	// not recursively trigger another navigation decision.
	private boolean restoringResultSelection;
	private boolean updatingControls;
	private boolean updatingMetadataChoices;

	// Population of the selected-Question classification controls must not be
	// mistaken for a teacher edit.
	private boolean updatingSelectedClassification;

	// Controls and initial workflow state (initialisation order retained).
	private final Label syllabusValue = new Label();
	private final ComboBox<CurriculumNode> unitBox = new ComboBox<>();
	private final ComboBox<CurriculumNode> topicBox = new ComboBox<>();
	private final ComboBox<CurriculumNode> classificationBox = new ComboBox<>();
	private final ComboBox<CurriculumNode> descriptorBox = new ComboBox<>();
	private final Label statusLabel = new Label();
	private final Label selectedSyllabusValue = new Label();
	private final ComboBox<CurriculumNode> selectedUnitBox = new ComboBox<>();
	private final ComboBox<CurriculumNode> selectedTopicBox = new ComboBox<>();
	private final ComboBox<CurriculumNode> selectedSubtopicBox = new ComboBox<>();
	private final ComboBox<CurriculumNode> selectedDescriptorBox = new ComboBox<>();
	private final GridPane selectedClassificationPane = new GridPane();
	private final PauseTransition previewDelay = new PauseTransition(Duration.millis(PREVIEW_DELAY_MILLIS));
	private long outputApplicabilityDisplayedQuestionId = -1;
	private int descriptorQueueIndexToReselect = -1;
	private final ComboBox<QuestionSearchInclusionFilter> inclusionFilterBox = new ComboBox<>();

	// Search presentation uses its own result type so current-curriculum matches
	// and future all-bank results can coexist without weakening retrieval
	// semantics.
	private final ListView<QuestionSearchResult> resultsList = new ListView<>();
	private final TextArea detailsArea = new TextArea();
	private final ComboBox<QuestionSearchScope> searchScopeBox = new ComboBox<>();
	private final ImageView previewImageView = new ImageView();
	private final Label previewStatusLabel = new Label();
	private long questionIdToReselect = -1;
	private QuestionResponseType fixedResponseType;

	// Distinguish "no subjects exist" from "the initial subject load was cancelled
	// before completion". This lets Current syllabus restart an interrupted load.
	private final BooleanProperty classificationDirty = new SimpleBooleanProperty(false);

	// The containing Dialog owns the Save/Cancel decision because it owns modal
	// warnings and persistence errors.
	private BooleanSupplier classificationNavigationGuard = () -> false;
	private final Button saveClassificationButton = new Button("Save");

	// Revision-output applicability is loaded independently from Search results.
	// In All Questions scope the selected Question requires a separate
	// current-curriculum applicability lookup.
	private final ListView<QuestionOutputApplicabilityRow> outputApplicabilityList = new ListView<>();
	private final Label outputApplicabilityStatusLabel = new Label();
	private final Button includeOutputApplicabilityButton = new Button("Include");
	private final Button excludeOutputApplicabilityButton = new Button("Exclude");
	private final ComboBox<FilterOption<ExamBooklet>> bookletFilterBox = new ComboBox<>();
	private final Button clearMetadataFiltersButton = new Button("Clear filters");
	private final ComboBox<FilterOption<Exam>> examFilterBox = new ComboBox<>();
	private final Label metadataFilterStatus = new Label();
	private final ComboBox<FilterOption<SyllabusVersion>> originalSyllabusFilterBox = new ComboBox<>();
	private final ComboBox<FilterOption<ExamProvider>> providerFilterBox = new ComboBox<>();
	private final ComboBox<FilterOption<QuestionResponseType>> responseTypeFilterBox = new ComboBox<>();
	private final ComboBox<FilterOption<Integer>> yearFromFilterBox = new ComboBox<>();
	private final ComboBox<FilterOption<Integer>> yearToFilterBox = new ComboBox<>();
	private final ObjectProperty<Predicate<Question>> readOnlyQuestionPredicate = new SimpleObjectProperty<>(
			_ -> false);

	// The Dialog owns persistence and supplies the action that commits the pending
	// Descriptor refinement.
	private Runnable classificationSaveHandler = () -> {
		throw new IllegalStateException("Classification save handler is not configured");
	};
	private boolean examAvailableOnly;
	private Function<Question, List<Question>> examWholeQuestionResolver;

	/**
	 * Creates an unrestricted question-search pane.
	 *
	 * @param workingSubject                authoritative workspace Working Subject
	 * @param curriculumRepository          current curriculum hierarchy lookup
	 * @param retrievalService              curriculum-aware Question retrieval
	 * @param allQuestionsSupplier          complete stored Question retrieval
	 * @param previewService                stored Question image preview service
	 * @param outputApplicabilityRepository persisted per-Question revision-output
	 *                                      exclusions
	 * @throws NullPointerException if any dependency is {@code null}
	 */
	public QuestionSearchPane(Subject workingSubject, CurriculumRepository curriculumRepository,
			QuestionRetrievalService retrievalService, Supplier<List<Question>> allQuestionsSupplier,
			QuestionPreviewService previewService,
			QuestionOutputApplicabilityRepository outputApplicabilityRepository) {
		this(workingSubject, curriculumRepository, retrievalService, allQuestionsSupplier, previewService,
				outputApplicabilityRepository, QuestionSearchNarrowing.unrestricted());
	}

	/**
	 * Creates a question-search pane with immutable result narrowing.
	 *
	 * @param workingSubject                authoritative workspace Subject
	 * @param curriculumRepository          curriculum lookup
	 * @param retrievalService              curriculum-aware Question retrieval
	 * @param allQuestionsSupplier          complete Question retrieval
	 * @param previewService                Question preview service
	 * @param outputApplicabilityRepository output applicability persistence
	 * @param searchNarrowing               immutable result constraint
	 */
	public QuestionSearchPane(Subject workingSubject, CurriculumRepository curriculumRepository,
			QuestionRetrievalService retrievalService, Supplier<List<Question>> allQuestionsSupplier,
			QuestionPreviewService previewService, QuestionOutputApplicabilityRepository outputApplicabilityRepository,
			QuestionSearchNarrowing searchNarrowing) {
		this(workingSubject, curriculumRepository, retrievalService, allQuestionsSupplier, previewService,
				outputApplicabilityRepository, searchNarrowing,
				new PerformanceRecorder(false, ApplicationPaths.diagnosticsDirectory().resolve("performance.csv")),
				null);
	}

	/**
	 * Creates a question-search pane with shared performance diagnostics.
	 *
	 * @param workingSubject                authoritative workspace Subject
	 * @param curriculumRepository          curriculum lookup
	 * @param retrievalService              curriculum-aware Question retrieval
	 * @param allQuestionsSupplier          complete Question retrieval
	 * @param previewService                Question preview service
	 * @param outputApplicabilityRepository output applicability persistence
	 * @param searchNarrowing               immutable result constraint
	 * @param performanceRecorder           shared application recorder
	 */
	public QuestionSearchPane(Subject workingSubject, CurriculumRepository curriculumRepository,
			QuestionRetrievalService retrievalService, Supplier<List<Question>> allQuestionsSupplier,
			QuestionPreviewService previewService, QuestionOutputApplicabilityRepository outputApplicabilityRepository,
			QuestionSearchNarrowing searchNarrowing, PerformanceRecorder performanceRecorder) {
		this(workingSubject, curriculumRepository, retrievalService, allQuestionsSupplier, previewService,
				outputApplicabilityRepository, searchNarrowing, performanceRecorder, null);
	}

	/**
	 * Creates a question-search pane with fresh contributor corpus authority.
	 * Existing constructors retain unrestricted compatibility for non-application
	 * consumers.
	 *
	 * @param workingSubject                authoritative workspace Subject
	 * @param curriculumRepository          curriculum lookup
	 * @param retrievalService              curriculum-aware Question retrieval
	 * @param allQuestionsSupplier          complete Question retrieval
	 * @param previewService                Question preview service
	 * @param outputApplicabilityRepository output applicability persistence
	 * @param searchNarrowing               immutable result constraint
	 * @param performanceRecorder           shared application recorder
	 * @param corpusScopeSupplier           fresh operation-local corpus authority,
	 *                                      or null for unrestricted compatibility
	 * @throws NullPointerException if any required argument is null
	 */
	public QuestionSearchPane(Subject workingSubject, CurriculumRepository curriculumRepository,
			QuestionRetrievalService retrievalService, Supplier<List<Question>> allQuestionsSupplier,
			QuestionPreviewService previewService, QuestionOutputApplicabilityRepository outputApplicabilityRepository,
			QuestionSearchNarrowing searchNarrowing, PerformanceRecorder performanceRecorder,
			Supplier<ContributorCorpusScope> corpusScopeSupplier) {
		this.workingSubject = Objects.requireNonNull(workingSubject, "workingSubject");
		this.curriculumRepository = Objects.requireNonNull(curriculumRepository, "curriculumRepository");
		this.retrievalService = Objects.requireNonNull(retrievalService, "retrievalService");
		this.allQuestionsSupplier = Objects.requireNonNull(allQuestionsSupplier, "allQuestionsSupplier");
		this.previewService = Objects.requireNonNull(previewService, "previewService");
		this.outputApplicabilityRepository = Objects.requireNonNull(outputApplicabilityRepository,
				"outputApplicabilityRepository");
		this.corpusScopeSupplier = corpusScopeSupplier;
		this.searchNarrowing = Objects.requireNonNull(searchNarrowing, "searchNarrowing");
		this.metadataFilter = QuestionSearchMetadataFilter.unrestricted(workingSubject);
		this.performanceRecorder = Objects.requireNonNull(performanceRecorder, "performanceRecorder");
		setPadding(new Insets(PANE_PADDING));
		configureControls();
		configureHandlers();
		setCenter(createWorkspacePane());
		if (searchNarrowing.isDescriptorAssignmentQueue()) {

			// Descriptor assignment must include historical Questions that
			// are not applicable to the current syllabus.
			activateAllQuestionsScope();
		} else {
			startWorkingSubjectNavigation();
		}

		// Retain the newer metadata filter catalogue from main.
		startFilterCatalogueLoad();
	}

	private static <T> boolean samePersistedSelection(T first, T second, ToLongFunction<? super T> idExtractor) {
		if (first == null || second == null) {
			return first == second;
		}

		// Repository refreshes can reconstruct domain objects while
		// retaining their persistent identity.
		return idExtractor.applyAsLong(first) == idExtractor.applyAsLong(second);
	}

	ReadOnlyBooleanProperty classificationDirtyProperty() {

		// The containing Dialog uses this read-only state to alter action-button
		// availability without being able to mutate the edit state directly.
		return classificationDirty;
	}

	void classificationDiscarded() {
		QuestionSearchResult selected = resultsList.getSelectionModel().getSelectedItem();

		// Discard means return the classification controls to the authoritative
		// persisted state, not merely clear the dirty flag.
		showSelectedClassification(selected);
	}

	void classificationSaved(long questionId) {
		Question selected = getSelectedQuestion();
		if (selected == null || selected.getId() != questionId) {
			throw new IllegalStateException("Saved classification does not belong to the selected Question");
		}

		// Persistence has succeeded. Clear the dirty state without starting a search;
		// the caller decides whether to refresh the current Question or continue to
		// another intended navigation target.
		classificationDirty.set(false);
		selectedDescriptorBox.setDisable(true);
	}

	void configureExamSelection(QuestionResponseType responseType,
			Function<Question, List<Question>> resolveWholeQuestion, Function<Question, String> unavailableReason,
			Map<Long, Question> checkedQuestions, Runnable selectionChanged) {
		fixedResponseType = Objects.requireNonNull(responseType, "responseType");
		examWholeQuestionResolver = Objects.requireNonNull(resolveWholeQuestion, "resolveWholeQuestion");
		Objects.requireNonNull(unavailableReason, "unavailableReason");
		Objects.requireNonNull(checkedQuestions, "checkedQuestions");
		Objects.requireNonNull(selectionChanged, "selectionChanged");
		boolean previouslyUpdating = updatingMetadataChoices;
		updatingMetadataChoices = true;
		try {
			String label = responseType == QuestionResponseType.MULTIPLE_CHOICE ? "Multiple Choice"
					: "Written Response";

			// Ordinary metadata filtering cannot broaden the
			// destination section's permitted response type.
			responseTypeFilterBox.getItems().setAll(List.of(new FilterOption<>(responseType, label)));
			responseTypeFilterBox.getSelectionModel().selectFirst();
			responseTypeFilterBox.setDisable(true);
		} finally {
			updatingMetadataChoices = previouslyUpdating;
		}
		resultsList.setCellFactory(_ -> new ListCell<>() {

			private final CheckBox checkBox = new CheckBox();
			{
				checkBox.setOnAction(_ -> {
					QuestionSearchResult item = getItem();
					if (item == null) {
						return;
					}
					Question question = item.question();
					List<Question> group = resolveWholeQuestion.apply(question);
					if (group.isEmpty()) {
						checkBox.setSelected(false);
						return;
					}
					if (checkBox.isSelected()) {

						// Include every constituent, even if Search
						// currently hides some of its rows.
						for (Question constituent : group) {
							checkedQuestions.putIfAbsent(constituent.getId(), constituent);
						}
						resultsList.getSelectionModel().select(item);
					} else {
						for (Question constituent : group) {
							checkedQuestions.remove(constituent.getId());
						}
					}
					selectionChanged.run();
					resultsList.refresh();
				});
			}

			@Override
			protected void updateItem(QuestionSearchResult item, boolean empty) {
				super.updateItem(item, empty);
				if (empty || item == null) {
					setText(null);
					setGraphic(null);
					setOpacity(1.0);
					checkBox.setId(null);
					checkBox.setTooltip(null);
					return;
				}
				Question question = item.question();
				List<Question> group = resolveWholeQuestion.apply(question);
				boolean allowed = !group.isEmpty();
				checkBox.setId("exam-question-check-" + question.getId());
				checkBox.setDisable(!allowed);
				checkBox.setSelected(checkedQuestions.containsKey(question.getId()));
				String text = questionSearchResultText(item) + " — " + question.getMarks()
						+ (question.getMarks() == 1 ? " mark" : " marks");
				if (!allowed) {
					String reason = unavailableReason.apply(question);
					text += " (" + reason + ")";
					checkBox.setTooltip(new Tooltip(reason));
				} else if (group.size() > 1) {
					int totalMarks = group.stream().mapToInt(Question::getMarks).sum();
					checkBox.setTooltip(new Tooltip(
							"Select entire multipart Question: " + group.size() + " parts, " + totalMarks + " marks"));
				} else {
					checkBox.setTooltip(null);
				}

				// The row remains inspectable when unavailable,
				// but its selection control cannot be activated.
				setOpacity(allowed ? 1.0 : 0.55);
				setText(text);
				setGraphic(checkBox);
			}
		});
		applyMetadataFilters();
	}

	/**
	 * Cancels outstanding loads and clears results and previews. Idempotent; late
	 * task completions are ignored through generation and task-identity checks.
	 * Must be called on the JavaFX application thread.
	 */
	void dispose() {
		if (disposed) {
			return;
		}
		disposed = true;
		cancelFilterCatalogueLoad();
		cancelActiveHierarchyLoad();
		cancelActiveSearch();
		cancelActivePreview();
		cancelActiveOutputApplicabilityLoad();
		resultsList.getItems().clear();
		detailsArea.clear();
		clearPreview();
		clearOutputApplicability();
		statusLabel.setText("");
	}

	CurriculumNode getPendingClassification() {
		if (!classificationDirty.get()) {
			return null;
		}
		Question question = getSelectedQuestion();
		CurriculumNode descriptor = selectedDescriptorBox.getValue();
		if (question == null || descriptor == null) {
			throw new IllegalStateException("Dirty classification edit has no selected Question or Descriptor");
		}
		CurriculumNode original = question.getClassification();

		// Search is permitted to refine only Subtopic -> child Descriptor. Broader
		// reclassification remains the responsibility of Edit Question.
		if (original.getLevel() != CurriculumLevel.SUBTOPIC || descriptor.getLevel() != CurriculumLevel.DESCRIPTOR
				|| !original.equals(descriptor.getParent())) {
			throw new IllegalStateException("Pending Descriptor is not a child of the Question's stored Subtopic");
		}
		return descriptor;
	}

	/**
	 * @return the selected persisted question, or {@code null} when no result is
	 *         selected
	 */
	Question getSelectedQuestion() {
		QuestionSearchResult result = resultsList.getSelectionModel().getSelectedItem();

		// Editing workflows operate on the authoritative persisted Question regardless
		// of which Search scope produced the visible result.
		return result == null ? null : result.question();
	}

	boolean isAnswerVisible(Question question) {
		if (question == null) {
			return false;
		}
		ContributorCorpusScope scope = resolveCorpusScope();
		return scope == null || scope.includesAnswer(question);
	}

	boolean isQuestionVisible(Question question) {
		if (question == null) {
			return false;
		}
		ContributorCorpusScope scope = resolveCorpusScope();
		return scope == null || scope.includes(question);
	}

	boolean isClassificationDirty() {
		return classificationDirty.get();
	}

	boolean isSelectedQuestionReadOnly() {
		return isQuestionReadOnly(getSelectedQuestion());
	}

	/**
	 * Repeats the most specific active search and reselects the edited question if
	 * it still matches. Has no effect after disposal.
	 *
	 * @param questionId the persistent identifier to reselect
	 */
	void refreshAfterEdit(long questionId) {
		if (disposed) {
			return;
		}
		questionIdToReselect = questionId;
		descriptorQueueIndexToReselect = -1;
		if (searchNarrowing.isDescriptorAssignmentQueue()) {

			// Remember the edited Question's old position before the
			// refreshed queue removes it. The replacement row at this
			// position becomes the next outstanding Question.
			for (int index = 0; index < resultsList.getItems().size(); index++) {
				if (resultsList.getItems().get(index).question().getId() == questionId) {
					descriptorQueueIndexToReselect = index;
					break;
				}
			}
		}

		// Retain the accepted generation until authoritative retrieval
		// finishes. A failed refresh must not silently discard the queue.
		refreshAutomaticSearch();
		startFilterCatalogueLoad();
	}

	void refreshExamSelection() {
		resultsList.refresh();
	}

	/**
	 * Starts a newly opened Search session in All Questions scope. Invoked by the
	 * owning Dialog on every show, including reshow of an existing Dialog instance.
	 *
	 * The immutable Working Subject and Dashboard launch narrowing remain
	 * unchanged.
	 */
	void resetToAllQuestionsOnOpen() {
		if (disposed) {
			return;
		}

		// Set the scope without invoking the ordinary ComboBox handler.
		// The reset below must run exactly once, even when the scope
		// was already All Questions on the previous opening.
		updatingControls = true;
		try {
			searchScopeBox.setValue(QuestionSearchScope.ALL_QUESTIONS);
		} finally {
			updatingControls = false;
		}

		// Cancel searches and hierarchy loads from the previous scope.
		// Generation checks prevent their late results from appearing.
		prepareSearchScopeTransition();

		// Always requery the authoritative Working Subject. Existing
		// Exam/booklet narrowing remains applied by the Search pipeline.
		synchroniseInclusionFilterForScope();
		activateAllQuestionsScope();
		startFilterCatalogueLoad();
	}

	/**
	 * @return the selected search result property, whose value may be {@code null}
	 */
	ReadOnlyObjectProperty<QuestionSearchResult> selectedResultProperty() {

		// Dialog action enablement depends only on whether Search has a selected
		// result;
		// the result's scope remains an internal Search concern.
		return resultsList.getSelectionModel().selectedItemProperty();
	}

	void setClassificationNavigationGuard(BooleanSupplier classificationNavigationGuard) {
		if (classificationNavigationGuard == null) {
			throw new NullPointerException("classificationNavigationGuard");
		}

		// Search delegates the decision but retains responsibility for restoring or
		// continuing the attempted result selection.
		this.classificationNavigationGuard = classificationNavigationGuard;
	}

	void setClassificationSaveHandler(Runnable classificationSaveHandler) {
		if (classificationSaveHandler == null) {
			throw new NullPointerException("classificationSaveHandler");
		}

		// Retain only the persistence action; classification state remains owned by
		// this Pane.
		this.classificationSaveHandler = classificationSaveHandler;
	}

	void setExamAvailableOnly(boolean availableOnly) {
		if (disposed || examWholeQuestionResolver == null || examAvailableOnly == availableOnly) {
			return;
		}
		examAvailableOnly = availableOnly;

		// Use the existing asynchronous Search generation mechanism.
		// Pending checked Questions are not part of the displayed result list.
		refreshAutomaticSearch();
	}

	/**
	 * Changes the Search-local metadata constraints.
	 *
	 * The filter must belong to the authoritative Working Subject. Changing it
	 * starts a new asynchronous Search generation.
	 *
	 * @param filter immutable metadata filter snapshot
	 * @throws NullPointerException     if filter is null
	 * @throws IllegalArgumentException if its Subject differs
	 * @throws IllegalStateException    if classification editing is pending
	 */
	void setMetadataFilter(QuestionSearchMetadataFilter filter) {
		Objects.requireNonNull(filter, "filter");
		if (!workingSubject.equals(filter.workingSubject())) {
			throw new IllegalArgumentException("Metadata filter belongs to another Working Subject");
		}
		if (disposed) {
			return;
		}
		if (classificationDirty.get()) {
			throw new IllegalStateException("Resolve the pending classification edit first");
		}
		metadataFilter = filter;

		// The existing Search dispatcher cancels and supersedes
		// the previous generation. Do not filter the displayed
		// ListView directly.
		refreshAutomaticSearch();
	}

	void setReadOnlyQuestionPredicate(Predicate<Question> predicate) {
		if (classificationDirty.get()) {
			throw new IllegalStateException("Resolve the pending classification before changing editing permissions");
		}
		readOnlyQuestionPredicate.set(Objects.requireNonNull(predicate, "predicate"));

		// Recalculate editing permissions for any already selected Question.
		showSelectedClassification(resultsList.getSelectionModel().getSelectedItem());
		updateOutputApplicabilityActionState();
	}

	private void activateAllQuestionsScope() {

		// Lower hierarchy controls represent current-syllabus applicability and are
		// unavailable while all stored Questions for the Working Subject are shown.
		setCurriculumControlsDisabled(true);
		startAllQuestionsSearch();
	}

	private void activateCurrentSyllabusScope() {

		// Restore only hierarchy controls whose parent state is already available,
		// then repeat the most specific valid current-syllabus Search.
		restoreCurriculumControlState();
		startMostSpecificCurrentSyllabusSearch();
	}

	private void applyMetadataFilters() {
		if (disposed || classificationDirty.get()) {
			return;
		}
		QuestionSearchMetadataFilter filter = new QuestionSearchMetadataFilter(workingSubject,
				optionValue(providerFilterBox), optionValue(yearFromFilterBox), optionValue(yearToFilterBox),
				optionValue(examFilterBox), optionValue(bookletFilterBox), optionValue(responseTypeFilterBox),
				optionValue(originalSyllabusFilterBox));

		// Catalogue reloads can reconstruct metadata objects,
		// even when the selected persistent identities are
		// unchanged. Do not start a redundant Search generation.
		if (sameMetadataConstraints(metadataFilter, filter)) {
			metadataFilter = filter;
			return;
		}
		setMetadataFilter(filter);
	}

	private void cancelActiveHierarchyLoad() {
		hierarchyGeneration++;
		if (activeHierarchyTask != null) {
			activeHierarchyTask.cancel();
			activeHierarchyTask = null;
		}
	}

	private void cancelActiveOutputApplicabilityLoad() {
		outputApplicabilityGeneration++;
		if (activeOutputApplicabilityTask != null) {
			activeOutputApplicabilityTask.cancel(false);
			activeOutputApplicabilityTask = null;
		}
		if (activeOutputApplicabilityOperation != null) {

			// Superseded selections are unsuccessful even when the
			// background database retrieval continues to completion.
			activeOutputApplicabilityOperation.failed();
			activeOutputApplicabilityOperation.close();
			activeOutputApplicabilityOperation = null;
		}
	}

	private void cancelActivePreview() {
		previewGeneration++;

		// Discard any preview that has not yet entered a worker.
		// Clear the handler so it does not retain an obsolete Question.
		previewDelay.stop();
		previewDelay.setOnFinished(null);
		if (activePreviewTask != null) {

			// Do not interrupt an already-running PDFBox operation.
			activePreviewTask.cancel(false);
			activePreviewTask = null;
		}
		if (activePreviewOperation != null) {

			// Superseded requests, including those cancelled before
			// rendering began, are unsuccessful diagnostic operations.
			activePreviewOperation.failed();
			activePreviewOperation.close();
			activePreviewOperation = null;
		}
	}

	private void cancelActiveSearch() {
		searchGeneration++;
		if (activeSearchOperation != null) {

			// Superseded work has not produced an accepted Search result.
			activeSearchOperation.failed();
			activeSearchOperation.close();
			activeSearchOperation = null;
		}
		if (activeSearchTask != null) {
			activeSearchTask.cancel();
			activeSearchTask = null;
		}
	}

	private void cancelFilterCatalogueLoad() {
		filterCatalogueGeneration++;
		if (filterCatalogueTask != null) {
			filterCatalogueTask.cancel();
			filterCatalogueTask = null;
		}
	}

	private void clearBelowClassification() {
		updatingControls = true;
		try {

			// Changing Subtopic or Descriptor classification invalidates only the
			// optional Descriptor refinement control beneath it.
			resetDescriptorBox();
		} finally {
			updatingControls = false;
		}
	}

	private void clearBelowTopic() {
		updatingControls = true;
		try {
			resetClassificationBox();
			resetDescriptorBox();
		} finally {
			updatingControls = false;
		}
	}

	private void clearBelowUnit() {
		updatingControls = true;
		try {

			// Changing Unit invalidates every lower curriculum selector.
			resetTopicBox();
			resetClassificationBox();
			resetDescriptorBox();
		} finally {
			updatingControls = false;
		}
	}

	private void clearMetadataFilters() {
		if (classificationDirty.get() || disposed) {
			return;
		}
		updatingMetadataChoices = true;
		try {
			providerFilterBox.getSelectionModel().selectFirst();
			yearFromFilterBox.getSelectionModel().selectFirst();
			yearToFilterBox.getSelectionModel().selectFirst();
			examFilterBox.getSelectionModel().selectFirst();
			bookletFilterBox.getSelectionModel().selectFirst();
			responseTypeFilterBox.getSelectionModel().selectFirst();
			originalSyllabusFilterBox.getSelectionModel().selectFirst();
			inclusionFilterBox.getSelectionModel().select(QuestionSearchInclusionFilter.ALL);
			refreshExamAndBookletFilters();
		} finally {
			updatingMetadataChoices = false;
		}
		applyMetadataFilters();
	}

	private void clearOutputApplicability() {
		outputApplicabilityDisplayedQuestionId = -1;
		outputApplicabilityList.getItems().clear();
		outputApplicabilityList.getSelectionModel().clearSelection();
		outputApplicabilityStatusLabel.setText("");
		updateOutputApplicabilityActionState();
	}

	private void clearPreview() {
		previewImageView.setImage(null);
		previewStatusLabel.setText("");
	}

	private void clearResults() {
		cancelActiveOutputApplicabilityLoad();
		resultsList.getItems().clear();
		detailsArea.clear();
		clearOutputApplicability();
	}

	private void clearSelectedClassification() {
		updatingSelectedClassification = true;
		try {

			// Clear the displayed stored hierarchy as one controlled update so ComboBox
			// action handlers cannot interpret programmatic changes as teacher edits.
			selectedSyllabusValue.setText("");
			setSingleValue(selectedUnitBox, null);
			setSingleValue(selectedTopicBox, null);
			setSingleValue(selectedSubtopicBox, null);
			setSingleValue(selectedDescriptorBox, null);

			// Descriptor refinement becomes available again only after another selected
			// Question has supplied a valid stored Subtopic and Descriptor choices.
			selectedDescriptorBox.setDisable(true);
			classificationDirty.set(false);
		} finally {
			updatingSelectedClassification = false;
		}
		selectedClassificationPane.setVisible(false);
		selectedClassificationPane.setManaged(false);
	}

	private void clearWorkingSubjectNavigation() {
		cancelActiveHierarchyLoad();
		invalidateCurrentSearch();
		updatingControls = true;
		try {

			// Reloading the Working Subject invalidates every current-syllabus selector
			// beneath it while leaving the workspace Subject itself unchanged.
			currentSyllabus = null;
			syllabusValue.setText("No current syllabus");
			resetUnitBox();
			resetTopicBox();
			resetClassificationBox();
			resetDescriptorBox();
		} finally {
			updatingControls = false;
		}
	}

	private <T> void completeHierarchyLoad(Task<T> task, long generation, Consumer<T> onSucceeded) {

		// Ignore a hierarchy loaded for a selection that has since changed or been
		// disposed.
		if (generation != hierarchyGeneration || task != activeHierarchyTask) {
			return;
		}
		activeHierarchyTask = null;
		statusLabel.setText("");
		onSucceeded.accept(task.getValue());
	}

	private void completeOutputApplicabilityLoad(Task<List<QuestionOutputApplicabilityRow>> task, long generation,
			long questionId, long preferredNodeId) {

		// Only the current selection is permitted to publish results.
		if (generation != outputApplicabilityGeneration || task != activeOutputApplicabilityTask) {
			return;
		}
		activeOutputApplicabilityTask = null;
		PerformanceOperation operation = activeOutputApplicabilityOperation;
		activeOutputApplicabilityOperation = null;
		try {
			Question selectedQuestion = getSelectedQuestion();
			if (selectedQuestion == null || selectedQuestion.getId() != questionId) {
				operation.failed();
				return;
			}
			List<QuestionOutputApplicabilityRow> rows = task.getValue();
			outputApplicabilityList.getItems().setAll(rows);
			outputApplicabilityDisplayedQuestionId = questionId;
			if (rows.isEmpty()) {
				outputApplicabilityList.getSelectionModel().clearSelection();
			} else {
				int selectedIndex = 0;

				// Preserve the existing placement when
				// refreshing the same Question. If that placement
				// has disappeared, use the first remaining row.
				for (int index = 0; index < rows.size(); index++) {
					if (rows.get(index).currentNode().getId() == preferredNodeId) {
						selectedIndex = index;
						break;
					}
				}
				outputApplicabilityList.getSelectionModel().select(selectedIndex);
			}
			updateOutputApplicabilityStatus();
			updateOutputApplicabilityActionState();
			operation.resultCount(rows.size());
		} catch (RuntimeException | Error failure) {
			operation.failed();
			throw failure;
		} finally {
			operation.close();
		}
	}

	private void completeOutputApplicabilityUpdate(Task<Void> task, long questionId, CurriculumNode currentNode,
			boolean excluded) {
		if (task != activeOutputApplicabilityUpdateTask) {
			return;
		}
		activeOutputApplicabilityUpdateTask = null;
		if (disposed) {
			return;
		}

		// Only update the detail pane when it still belongs
		// to the Question whose placement was saved.
		if (isSelectedQuestion(questionId)) {
			if (!replaceOutputApplicabilityRow(currentNode, excluded)) {

				// An intervening load may have replaced the row.
				// Re-read rather than inventing detail state.
				reloadSelectedOutputApplicability();
			}
		} else {
			updateOutputApplicabilityActionState();
		}

		// The persisted change may alter Search membership.
		// Re-evaluate the active filter even if the teacher
		// selected another Question while saving.
		if (searchScopeBox.getValue() == QuestionSearchScope.CURRENT_SYLLABUS
				&& inclusionFilterBox.getValue() != QuestionSearchInclusionFilter.ALL) {
			refreshAutomaticSearch();
		}
	}

	private void completePreview(Task<Optional<BufferedImage>> task, long generation) {

		// A late image must never replace the preview for a newer selection.
		if (generation != previewGeneration || task != activePreviewTask) {
			return;
		}
		activePreviewTask = null;
		PerformanceOperation operation = activePreviewOperation;
		activePreviewOperation = null;
		try (PerformanceOperation publication = performanceRecorder.start("search.preview.publish", operation.id())) {
			try {

				// Rendering can finish after submission or removal has revoked access.
				if (!retainVisibleSelection(getSelectedQuestion())) {
					publication.failed();
					operation.failed();
					return;
				}
				Optional<BufferedImage> preview = task.getValue();
				if (preview.isEmpty()) {
					previewStatusLabel.setText("No stored question image.");
					publication.resultCount(0);
					operation.resultCount(0);
					return;
				}

				// Conversion from BufferedImage to a JavaFX Image occurs
				// on the JavaFX application thread.
				Image image = SwingFXUtils.toFXImage(preview.get(), null);
				previewImageView.setImage(image);
				previewStatusLabel.setText("");
				publication.resultCount(1);
				operation.resultCount(1);
			} catch (RuntimeException | Error failure) {
				publication.failed();
				operation.failed();
				throw failure;
			}
		} finally {

			// The end-to-end timer includes JavaFX image conversion
			// and publication, not merely background rendering.
			operation.close();
		}
	}

	private void completeSearch(Task<List<QuestionSearchResult>> task, long generation) {
		if (generation != searchGeneration || task != activeSearchTask) {
			return;
		}
		PerformanceOperation operation = activeSearchOperation;
		try {
			activeSearchTask = null;
			List<QuestionSearchResult> results = visibleResults(task.getValue());

			// Apply examination availability only in Exam Builder mode.
			// Eligibility uses the complete corpus and the current draft.
			// Resolve it on the JavaFX thread rather than allowing background
			// retrieval to access mutable draft or pending-selection state.
			if (examAvailableOnly && examWholeQuestionResolver != null) {
				results = results.stream()
						.filter(result -> !examWholeQuestionResolver.apply(result.question()).isEmpty()).toList();
			}
			if (searchNarrowing.isDescriptorAssignmentQueue()) {

				// Preserve authoritative Descriptor queue membership.
				resultsList.getItems().setAll(results);
				reselectEditedQuestion(results);
			} else if (!publishEditedResultInPlace(results)) {

				// Preserve the ordinary inspection selection contract.
				resultsList.getItems().setAll(results);
				reselectEditedQuestion(results);
			}
			updateSearchStatus();
			if (operation != null) {
				operation.resultCount(results.size());
			}
		} catch (RuntimeException | Error failure) {
			if (operation != null) {
				operation.failed();
			}

			// A successful worker is not authority to retain old results when the
			// fresh publication check fails. Match background retrieval failure.
			clearResults();
			statusLabel.setText(failureStatusText("Question search failed", failure));
			if (failure instanceof Error error) {
				throw error;
			}
		} finally {
			if (operation != null) {
				operation.close();
			}
			activeSearchOperation = null;
		}
	}

	private void configureControls() {
		configureSearchScopeControl();
		configureSearchHierarchyControls();
		configureMetadataFilters();
		configureSelectedClassificationControls();
		configureResultsControls();
		configureOutputApplicabilityControls();
		configurePreviewControls();
	}

	private <T> void configureFilterCombo(ComboBox<FilterOption<T>> box, String id, String allLabel) {
		box.setId(id);
		box.getItems().setAll(List.of(new FilterOption<T>(null, allLabel)));
		box.getSelectionModel().selectFirst();
		box.setButtonCell(new DisplayListCell<>(FilterOption::label));
		box.setCellFactory(_ -> new DisplayListCell<>(FilterOption::label));
		box.setMaxWidth(Double.MAX_VALUE);
		box.setDisable(true);
	}

	private void configureHandlers() {
		searchScopeBox.setOnAction(_ -> handleSearchScopeSelection());
		inclusionFilterBox.setOnAction(_ -> handleInclusionFilterSelection());
		providerFilterBox.setOnAction(_ -> handleMetadataFilterChange(MetadataField.PROVIDER));
		yearFromFilterBox.setOnAction(_ -> handleMetadataFilterChange(MetadataField.FROM_YEAR));
		yearToFilterBox.setOnAction(_ -> handleMetadataFilterChange(MetadataField.TO_YEAR));
		examFilterBox.setOnAction(_ -> handleMetadataFilterChange(MetadataField.EXAM));
		bookletFilterBox.setOnAction(_ -> handleMetadataFilterChange(MetadataField.BOOKLET));
		responseTypeFilterBox.setOnAction(_ -> handleMetadataFilterChange(MetadataField.RESPONSE));
		originalSyllabusFilterBox.setOnAction(_ -> handleMetadataFilterChange(MetadataField.ORIGINAL_SYLLABUS));
		clearMetadataFiltersButton.setOnAction(_ -> clearMetadataFilters());
		unitBox.setOnAction(_ -> handleUnitSelection());
		topicBox.setOnAction(_ -> handleTopicSelection());
		classificationBox.setOnAction(_ -> handleClassificationSelection());
		descriptorBox.setOnAction(_ -> handleDescriptorSelection());
		unitBox.setOnMousePressed(_ -> handleUnitBoxMousePress());
		topicBox.setOnMousePressed(_ -> handleTopicBoxMousePress());
		classificationBox.setOnMousePressed(_ -> handleClassificationBoxMousePress());
		descriptorBox.setOnMousePressed(_ -> handleDescriptorBoxMousePress());

		// Only a previously blank Descriptor may be refined directly from Search.
		selectedDescriptorBox.setOnAction(_ -> handleSelectedDescriptorSelection());

		// Persistence remains outside the Pane; this button delegates the action to
		// the containing Dialog.
		saveClassificationButton.setOnAction(_ -> classificationSaveHandler.run());

		// Dirty classification state controls which Search navigation remains
		// available until the pending Descriptor is saved.
		classificationDirty.addListener((_, _, _) -> updateClassificationEditLock());
		resultsList.getSelectionModel().selectedItemProperty()
				.addListener((_, oldResult, newResult) -> handleResultSelection(oldResult, newResult));
		outputApplicabilityList.getSelectionModel().selectedItemProperty()
				.addListener((_, _, _) -> updateOutputApplicabilityActionState());
		includeOutputApplicabilityButton.setOnAction(_ -> handleOutputApplicabilityChange(false));
		excludeOutputApplicabilityButton.setOnAction(_ -> handleOutputApplicabilityChange(true));
	}

	private void configureMetadataFilters() {
		configureFilterCombo(providerFilterBox, "question-search-provider-filter", "All providers");
		configureFilterCombo(yearFromFilterBox, "question-search-year-from-filter", "Any year");
		configureFilterCombo(yearToFilterBox, "question-search-year-to-filter", "Any year");
		configureFilterCombo(examFilterBox, "question-search-exam-filter", "All exams");
		configureFilterCombo(bookletFilterBox, "question-search-booklet-filter", "All booklets");
		configureFilterCombo(originalSyllabusFilterBox, "question-search-original-syllabus-filter",
				"All original syllabuses");
		configureFilterCombo(responseTypeFilterBox, "question-search-response-type-filter", "All response types");
		responseTypeFilterBox.getItems()
				.setAll(List.of(new FilterOption<QuestionResponseType>(null, "All response types"),
						new FilterOption<>(QuestionResponseType.MULTIPLE_CHOICE, "Multiple Choice"),
						new FilterOption<>(QuestionResponseType.WRITTEN_RESPONSE, "Written Response")));
		responseTypeFilterBox.getSelectionModel().selectFirst();
		responseTypeFilterBox.setDisable(false);
		inclusionFilterBox.setId("question-search-inclusion-filter");
		inclusionFilterBox.getItems().setAll(List.of(QuestionSearchInclusionFilter.values()));
		inclusionFilterBox.getSelectionModel().select(QuestionSearchInclusionFilter.ALL);
		inclusionFilterBox.setButtonCell(new DisplayListCell<>(QuestionSearchInclusionFilter::displayText));
		inclusionFilterBox.setCellFactory(_ -> new DisplayListCell<>(QuestionSearchInclusionFilter::displayText));
		inclusionFilterBox.setTooltip(new Tooltip(
				"Filter Questions by revision-output inclusion within the selected current-curriculum scope."));
		inclusionFilterBox.setMaxWidth(Double.MAX_VALUE);
		inclusionFilterBox.setDisable(searchScopeBox.getValue() != QuestionSearchScope.CURRENT_SYLLABUS);
		clearMetadataFiltersButton.setId("question-search-clear-metadata-filters");
		metadataFilterStatus.setId("question-search-metadata-filter-status");
		metadataFilterStatus.setWrapText(true);
	}

	private void configureOutputApplicabilityControls() {
		outputApplicabilityList.setId("question-search-output-applicability");
		outputApplicabilityStatusLabel.setId("question-search-output-applicability-status");

		// Each row represents one current-curriculum placement derived for the
		// selected Question.
		// A preferred height alone can be discarded when a large
		// Question preview puts pressure on the parent layout.
		outputApplicabilityList.setMinHeight(OUTPUT_LIST_MIN_HEIGHT);
		outputApplicabilityList.setPrefHeight(110);
		outputApplicabilityList.setCellFactory(_ -> new DisplayListCell<>(this::outputApplicabilityText));
		outputApplicabilityList.setTooltip(new Tooltip(
				"Current-curriculum placements used for Revision Output; changes here do not alter Question classification."));
		includeOutputApplicabilityButton.setId("question-search-output-include");
		excludeOutputApplicabilityButton.setId("question-search-output-exclude");
		includeOutputApplicabilityButton.setTooltip(new Tooltip(
				"Include the selected placement in Revision Output; this does not alter Question classification."));
		excludeOutputApplicabilityButton.setTooltip(new Tooltip(
				"Exclude the selected placement from Revision Output; this does not alter Question classification."));

		// Action labels must remain readable when the right-hand column is narrow.
		includeOutputApplicabilityButton.setMinWidth(Region.USE_PREF_SIZE);
		excludeOutputApplicabilityButton.setMinWidth(Region.USE_PREF_SIZE);

		// No action is available until a placement has loaded.
		// The first available placement will be selected automatically.
		includeOutputApplicabilityButton.setDisable(true);
		excludeOutputApplicabilityButton.setDisable(true);
	}

	private void configurePreviewControls() {
		previewImageView.setId("question-search-preview");
		previewStatusLabel.setId("question-search-preview-status");

		// Preview width is controlled by the containing preview pane. Preserve the
		// source aspect ratio while allowing long Questions to scroll vertically.
		previewImageView.setPreserveRatio(true);
		previewImageView.setSmooth(true);
	}

	private <T> void configurePromptDisplay(ComboBox<T> comboBox) {

		// Preserve the explicit prompt in the button area whenever the hierarchy has
		// no selected value.
		comboBox.setButtonCell(new DisplayListCell<>(item -> item.toString(), comboBox::getPromptText));
	}

	private void configureResultsControls() {
		resultsList.setId("question-search-results");

		// Search result labels describe persisted source identity. The current Search
		// scope affects why a Question matched, not the identity displayed here.
		resultsList.setCellFactory(_ -> new DisplayListCell<>(this::questionSearchResultText));
		detailsArea.setId("question-search-details");
		detailsArea.setEditable(false);
		detailsArea.setWrapText(true);
		detailsArea.setPrefRowCount(DETAIL_ROWS);
	}

	private void configureSearchHierarchyControls() {
		unitBox.setId("question-search-unit");
		topicBox.setId("question-search-topic");
		classificationBox.setId("question-search-classification");
		descriptorBox.setId("question-search-descriptor");
		statusLabel.setId("question-search-status");
		unitBox.setPromptText("Select unit");
		topicBox.setPromptText("Select topic");
		classificationBox.setPromptText("Select subtopic or descriptor");
		descriptorBox.setPromptText("Select descriptor");
		String hierarchyTooltip = "Narrows results within the current Syllabus; it does not change stored Question classifications.";
		unitBox.setTooltip(new Tooltip(hierarchyTooltip));
		topicBox.setTooltip(new Tooltip(hierarchyTooltip));
		classificationBox.setTooltip(new Tooltip(hierarchyTooltip));
		descriptorBox.setTooltip(new Tooltip(hierarchyTooltip));
		configurePromptDisplay(unitBox);
		configurePromptDisplay(topicBox);
		configurePromptDisplay(classificationBox);
		configurePromptDisplay(descriptorBox);
		DescriptorComboBoxSupport.configure(descriptorBox);
		DescriptorComboBoxSupport.configure(classificationBox);
		unitBox.setMaxWidth(Double.MAX_VALUE);
		topicBox.setMaxWidth(Double.MAX_VALUE);
		classificationBox.setMaxWidth(Double.MAX_VALUE);
		descriptorBox.setMaxWidth(Double.MAX_VALUE);
		syllabusValue.setText("No current syllabus");

		// Curriculum navigation begins from the workspace Working Subject. Deeper
		// controls become available as that Subject's current hierarchy is loaded.
		unitBox.setDisable(true);
		topicBox.setDisable(true);
		classificationBox.setDisable(true);
		descriptorBox.setDisable(true);
	}

	private void configureSearchScopeControl() {
		searchScopeBox.setId("question-search-scope");
		searchScopeBox.getItems().setAll(QuestionSearchScope.values());
		boolean assignmentQueue = searchNarrowing.isDescriptorAssignmentQueue();
		searchScopeBox
				.setValue(assignmentQueue ? QuestionSearchScope.ALL_QUESTIONS : QuestionSearchScope.CURRENT_SYLLABUS);
		searchScopeBox.setMaxWidth(Double.MAX_VALUE);
		searchScopeBox.setDisable(assignmentQueue);
		searchScopeBox.setTooltip(
				new Tooltip(assignmentQueue ? "Descriptor assignment examines the outstanding Questions in this queue."
						: "Current Syllabus searches by current curriculum; "
								+ "All Questions searches all stored Questions " + "for the Working Subject."));
		searchScopeBox.setButtonCell(new DisplayListCell<>(QuestionSearchScope::displayText));
		searchScopeBox.setCellFactory(_ -> new DisplayListCell<>(QuestionSearchScope::displayText));
	}

	private void configureSelectedClassificationControls() {
		selectedSyllabusValue.setId("question-search-selected-syllabus");
		selectedUnitBox.setId("question-search-selected-unit");
		selectedTopicBox.setId("question-search-selected-topic");
		selectedSubtopicBox.setId("question-search-selected-subtopic");
		selectedDescriptorBox.setId("question-search-selected-descriptor");
		selectedClassificationPane.setId("question-search-selected-classification");
		selectedUnitBox.setPromptText("No unit");
		selectedTopicBox.setPromptText("No topic");
		selectedSubtopicBox.setPromptText("No subtopic");
		selectedDescriptorBox.setPromptText("No descriptor");
		selectedDescriptorBox.setTooltip(new Tooltip(
				"Refine a Subtopic-classified Question to a child Descriptor; the change is not stored until Save."));
		configurePromptDisplay(selectedUnitBox);
		configurePromptDisplay(selectedTopicBox);
		configurePromptDisplay(selectedSubtopicBox);
		configurePromptDisplay(selectedDescriptorBox);
		selectedUnitBox.setMaxWidth(Double.MAX_VALUE);
		selectedTopicBox.setMaxWidth(Double.MAX_VALUE);
		selectedSubtopicBox.setMaxWidth(Double.MAX_VALUE);
		selectedDescriptorBox.setMaxWidth(Double.MAX_VALUE);

		// The stored hierarchy is informational. Only a previously blank Descriptor
		// may become editable when a Subtopic-classified Question is selected.
		selectedUnitBox.setDisable(true);
		selectedTopicBox.setDisable(true);
		selectedSubtopicBox.setDisable(true);
		selectedDescriptorBox.setDisable(true);
		saveClassificationButton.setId("question-search-save-classification");
		saveClassificationButton
				.setTooltip(new Tooltip("Persist the selected Descriptor as this Question's classification."));

		// Preserve the complete Save label when it occupies its own row
		// beneath the Descriptor selector.
		saveClassificationButton.setMinWidth(Region.USE_PREF_SIZE);

		// Save becomes meaningful only when the selected Descriptor differs from the
		// persisted Question classification.
		saveClassificationButton.disableProperty()
				.bind(Bindings.createBooleanBinding(() -> !classificationDirty.get() || isSelectedQuestionReadOnly(),
						classificationDirty, resultsList.getSelectionModel().selectedItemProperty(),
						readOnlyQuestionPredicate));
		selectedClassificationPane.setVisible(false);
		selectedClassificationPane.setManaged(false);
	}

	private VBox createFiltersColumn() {
		VBox filters = createSearchFilterPane();
		ScrollPane scroll = new ScrollPane(filters);
		scroll.setId("question-search-filters-scroll");
		scroll.setFitToWidth(true);
		scroll.setFitToHeight(false);
		scroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
		scroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
		scroll.setMinHeight(0);

		// Normal desktop height shows the entire filter form. At reduced
		// height, only this full column scrolls; results and preview remain
		// independently visible in their own columns.
		VBox column = new VBox(scroll);
		column.setId("question-search-left-column");
		column.setPadding(new Insets(PANE_PADDING));
		column.setMinWidth(320);
		column.setMinHeight(0);
		VBox.setVgrow(scroll, Priority.ALWAYS);
		return column;
	}

	private VBox createMatchingQuestionsPane() {
		Label resultsLabel = new Label("Matching questions");
		resultsLabel.setStyle("-fx-font-weight: bold;");
		VBox pane = new VBox(SECTION_SPACING, resultsLabel, resultsList);
		pane.setId("question-search-results-section");
		pane.setPadding(new Insets(PANE_PADDING));

		// Matching Questions own the available height in the upper left result
		// section, preserving the existing scrolling ListView behaviour.
		VBox.setVgrow(resultsList, Priority.ALWAYS);
		return pane;
	}

	private VBox createMetadataFilterContent() {
		GridPane source = new GridPane();
		source.setHgap(SELECTOR_COLUMN_GAP);
		source.setVgap(SELECTOR_ROW_GAP);
		source.addRow(0, createSelectorLabel("Provider"), providerFilterBox);

		// Both year limits belong to one compact row without hiding either
		// filter or changing the existing range-correction handlers.
		Label yearSeparator = new Label("to");
		HBox years = new HBox(SECTION_SPACING, yearFromFilterBox, yearSeparator, yearToFilterBox);
		years.setAlignment(Pos.CENTER_LEFT);
		yearFromFilterBox.setMinWidth(0);
		yearToFilterBox.setMinWidth(0);
		HBox.setHgrow(yearFromFilterBox, Priority.ALWAYS);
		HBox.setHgrow(yearToFilterBox, Priority.ALWAYS);
		source.addRow(1, createSelectorLabel("Year"), years);
		source.addRow(2, createSelectorLabel("Exam"), examFilterBox);
		source.addRow(3, createSelectorLabel("Booklet"), bookletFilterBox);
		GridPane.setHgrow(providerFilterBox, Priority.ALWAYS);
		GridPane.setHgrow(years, Priority.ALWAYS);
		GridPane.setHgrow(examFilterBox, Priority.ALWAYS);
		GridPane.setHgrow(bookletFilterBox, Priority.ALWAYS);
		GridPane attributes = new GridPane();
		attributes.setHgap(SELECTOR_COLUMN_GAP);
		attributes.setVgap(SELECTOR_ROW_GAP);
		attributes.addRow(0, createSelectorLabel("Response type"), responseTypeFilterBox);
		attributes.addRow(1, createSelectorLabel("Original syllabus"), originalSyllabusFilterBox);
		attributes.addRow(2, createSelectorLabel("Revision output"), inclusionFilterBox);
		GridPane.setHgrow(responseTypeFilterBox, Priority.ALWAYS);
		GridPane.setHgrow(originalSyllabusFilterBox, Priority.ALWAYS);
		GridPane.setHgrow(inclusionFilterBox, Priority.ALWAYS);
		Label sourceHeading = new Label("Source");
		sourceHeading.setStyle("-fx-font-weight: bold;");
		Label attributesHeading = new Label("Question attributes");
		attributesHeading.setStyle("-fx-font-weight: bold;");
		VBox content = new VBox(SECTION_SPACING, sourceHeading, source, attributesHeading, attributes,
				clearMetadataFiltersButton, metadataFilterStatus);
		content.setId("question-search-metadata-filters");
		content.setPadding(new Insets(SECTION_TOP_PADDING, 0, 0, 0));
		return content;
	}

	private VBox createOutputApplicabilityPane() {
		Label outputApplicabilityLabel = new Label("Revision output applicability");
		outputApplicabilityLabel.setStyle("-fx-font-weight: bold;");
		HBox outputApplicabilityActions = new HBox(SECTION_SPACING, includeOutputApplicabilityButton,
				excludeOutputApplicabilityButton);
		outputApplicabilityActions.setId("question-search-output-actions");
		VBox pane = new VBox(SECTION_SPACING, outputApplicabilityLabel, outputApplicabilityStatusLabel,
				outputApplicabilityList, outputApplicabilityActions);
		pane.setId("question-search-output-section");
		pane.setPadding(new Insets(SECTION_TOP_PADDING, 0, 0, 0));

		// Reserve enough height for the list, status and action row.
		// A tall preview must not compress these into one another.
		pane.setMinHeight(Region.USE_PREF_SIZE);

		// The list scrolls internally rather than absorbing all
		// of the vertical space in the Search column.
		VBox.setVgrow(outputApplicabilityList, Priority.NEVER);
		return pane;
	}

	@SuppressWarnings("unused")
	private VBox createQuestionDetailsPane() {
		Label detailsLabel = new Label("Question details");
		detailsLabel.setStyle("-fx-font-weight: bold;");
		VBox pane = new VBox(SECTION_SPACING, detailsLabel, detailsArea);
		pane.setId("question-search-details-section");
		pane.setPadding(new Insets(PANE_PADDING));

		// Question details consume the space made available by the lower half of
		// the left column.
		VBox.setVgrow(detailsArea, Priority.ALWAYS);
		return pane;
	}

	private VBox createQuestionPreviewPane() {
		Label label = new Label("Question Preview");
		label.setId("question-search-preview-heading");
		label.setStyle("-fx-font-weight: bold;");

		// Marks belong to the selected Question rather than to the
		// asynchronously rendered image. Binding the heading to the
		// result selection also handles in-place metadata corrections.
		label.textProperty().bind(Bindings.createStringBinding(() -> {
			QuestionSearchResult selected = resultsList.getSelectionModel().getSelectedItem();
			if (selected == null) {
				return "Question Preview";
			}
			int marks = selected.question().getMarks();
			return "Question Preview — " + marks + (marks == 1 ? " mark" : " marks");
		}, resultsList.getSelectionModel().selectedItemProperty()));
		ScrollPane previewPane = new ScrollPane(previewImageView);
		previewPane.setId("question-search-preview-scroll");

		// ImageView is explicitly sized to the viewport.
		// Do not let ScrollPane separately resize its content.
		previewPane.setFitToWidth(false);

		// Reserve the vertical scrollbar width permanently.
		// Otherwise a tall image can create a feedback loop:
		// scrollbar appears -> viewport narrows -> image shrinks
		// -> scrollbar disappears -> viewport widens -> repeat.
		previewPane.setVbarPolicy(ScrollPane.ScrollBarPolicy.ALWAYS);
		previewPane.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);

		// The source image must not determine the preferred
		// height of the entire right-hand Search column.
		previewPane.setMinHeight(PREVIEW_VIEWPORT_MIN_HEIGHT);
		previewPane.setPrefHeight(PREVIEW_VIEWPORT_PREF_HEIGHT);
		previewPane.setMaxHeight(Double.MAX_VALUE);

		// Fit horizontally while preserving the source aspect
		// ratio. Excess height is handled by vertical scrolling.
		previewImageView.fitWidthProperty().bind(Bindings.createDoubleBinding(
				() -> Math.max(0.0, previewPane.getViewportBounds().getWidth()), previewPane.viewportBoundsProperty()));
		VBox pane = new VBox(SECTION_SPACING, label, previewStatusLabel, previewPane);
		pane.setId("question-search-preview-section");
		pane.setPadding(new Insets(SECTION_TOP_PADDING, 0, 0, 0));
		VBox.setVgrow(previewPane, Priority.ALWAYS);
		return pane;
	}

	private VBox createResultsColumn() {
		VBox results = createMatchingQuestionsPane();
		results.setMinHeight(0);
		VBox column = new VBox(results);
		column.setId("question-search-results-column");
		column.setMinWidth(210);
		column.setMinHeight(0);
		VBox.setVgrow(results, Priority.ALWAYS);
		return column;
	}

	private VBox createRightColumn() {
		GridPane classificationPane = createSelectedClassificationPane();
		VBox outputApplicabilityPane = createOutputApplicabilityPane();
		VBox previewPane = createQuestionPreviewPane();

		// Classification and placement actions retain their minimum heights.
		// The preview alone takes the remaining vertical space, preserving the
		// scrollbar/aspect-ratio protection introduced for #124.
		VBox rightColumn = new VBox(SECTION_SPACING, classificationPane, outputApplicabilityPane, previewPane);
		rightColumn.setId("question-search-right-column");
		rightColumn.setPadding(new Insets(PANE_PADDING));
		rightColumn.setMinWidth(400);
		rightColumn.setMinHeight(0);
		VBox.setVgrow(previewPane, Priority.ALWAYS);
		return rightColumn;
	}

	private VBox createSearchFilterPane() {
		Label heading = new Label("Question Search");
		heading.setStyle("-fx-font-weight: bold;");

		// All controls live in the same Filters form. There is no TitledPane,
		// expander or nested metadata ScrollPane.
		VBox pane = new VBox(SECTION_SPACING, heading, createSelectionPane(), createMetadataFilterContent());
		pane.setId("question-search-filter-section");
		pane.setFillWidth(true);
		return pane;
	}

	private GridPane createSelectedClassificationPane() {
		selectedClassificationPane.setHgap(SELECTOR_COLUMN_GAP);
		selectedClassificationPane.setVgap(SELECTOR_ROW_GAP);
		selectedClassificationPane.setPadding(new Insets(SECTION_TOP_PADDING, 0, PANE_PADDING, 0));
		Label heading = new Label("Selected question classification");
		heading.setStyle("-fx-font-weight: bold;");
		selectedClassificationPane.add(heading, 0, 0, 2, 1);

		// All classification labels occupy the first column.
		// Their shared column width keeps the drop-downs aligned.
		selectedClassificationPane.add(createSelectorLabel("Syllabus"), 0, 1);
		selectedClassificationPane.add(selectedSyllabusValue, 1, 1);
		selectedClassificationPane.add(createSelectorLabel("Unit"), 0, 2);
		selectedClassificationPane.add(selectedUnitBox, 1, 2);
		selectedClassificationPane.add(createSelectorLabel("Topic"), 0, 3);
		selectedClassificationPane.add(selectedTopicBox, 1, 3);
		selectedClassificationPane.add(createSelectorLabel("Subtopic"), 0, 4);
		selectedClassificationPane.add(selectedSubtopicBox, 1, 4);
		selectedClassificationPane.add(createSelectorLabel("Descriptor"), 0, 5);
		selectedClassificationPane.add(selectedDescriptorBox, 1, 5);

		// Save remains directly below Descriptor, but starts in the
		// selector column rather than beneath the classification labels.
		selectedClassificationPane.add(saveClassificationButton, 1, 6);
		GridPane.setHalignment(saveClassificationButton, HPos.LEFT);

		// The label column takes its natural width.
		// Every classification drop-down expands into the second column.
		GridPane.setHgrow(selectedUnitBox, Priority.ALWAYS);
		GridPane.setHgrow(selectedTopicBox, Priority.ALWAYS);
		GridPane.setHgrow(selectedSubtopicBox, Priority.ALWAYS);
		GridPane.setHgrow(selectedDescriptorBox, Priority.ALWAYS);
		return selectedClassificationPane;
	}

	private GridPane createSelectionPane() {
		GridPane pane = new GridPane();
		pane.setHgap(SELECTOR_COLUMN_GAP);
		pane.setVgap(SELECTOR_ROW_GAP);
		pane.setPadding(new Insets(0, 0, PANE_PADDING, 0));
		int row = 0;
		if (searchNarrowing.isRestricted()) {
			Label narrowingValue = new Label(searchNarrowing.description());
			narrowingValue.setId("question-search-narrowing");
			narrowingValue.setWrapText(true);
			pane.add(createSelectorLabel("Narrowed to"), 0, row);
			pane.add(narrowingValue, 1, row++);
		}
		pane.add(createSelectorLabel("Search scope"), 0, row);
		pane.add(searchScopeBox, 1, row++);
		pane.add(createSelectorLabel("Current syllabus"), 0, row);
		pane.add(syllabusValue, 1, row++);
		pane.add(createSelectorLabel("Unit"), 0, row);
		pane.add(unitBox, 1, row++);
		pane.add(createSelectorLabel("Topic"), 0, row);
		pane.add(topicBox, 1, row++);
		pane.add(createSelectorLabel("Subtopic / Descriptor"), 0, row);
		pane.add(classificationBox, 1, row++);
		pane.add(createSelectorLabel("Descriptor"), 0, row);
		pane.add(descriptorBox, 1, row++);
		pane.add(statusLabel, 1, row);

		// The Subject is supplied by the workspace, so every visible selector now
		// represents only Search-local scope beneath that Subject.
		GridPane.setHgrow(searchScopeBox, Priority.ALWAYS);
		GridPane.setHgrow(unitBox, Priority.ALWAYS);
		GridPane.setHgrow(topicBox, Priority.ALWAYS);
		GridPane.setHgrow(classificationBox, Priority.ALWAYS);
		GridPane.setHgrow(descriptorBox, Priority.ALWAYS);
		return pane;
	}

	private Label createSelectorLabel(String text) {
		Label label = new Label(text);

		// Selector labels describe the controls beside them and must not collapse to
		// ellipses when the Dialog is resized.
		label.setMinWidth(Region.USE_PREF_SIZE);
		return label;
	}

	private SplitPane createWorkspacePane() {
		VBox filtersColumn = createFiltersColumn();
		VBox resultsColumn = createResultsColumn();
		VBox selectedQuestionColumn = createRightColumn();
		SplitPane workspace = new SplitPane(filtersColumn, resultsColumn, selectedQuestionColumn);
		workspace.setId("question-search-workspace");
		workspace.setOrientation(Orientation.HORIZONTAL);
		workspace.setDividerPositions(FILTERS_DIVIDER_POSITION, RESULTS_DIVIDER_POSITION);
		return workspace;
	}

	private String currentApplicabilityText(QuestionSearchResult result) {
		if (result.scope() == QuestionSearchScope.ALL_QUESTIONS) {

			// All Questions deliberately does not evaluate curriculum mappings, so an
			// empty applicability list in this scope is not evidence of inapplicability.
			return "Not evaluated in All Questions scope.";
		}
		StringJoiner applicability = new StringJoiner(System.lineSeparator());
		for (CurriculumNode node : result.currentApplicability()) {
			applicability.add(nodeDescription(node));
		}
		return applicability.toString();
	}

	private String displayQuestionText(Question question) {
		String questionText = question.getQuestionText();

		// Stored image-only Questions remain meaningful Search results even when no
		// transcribed text has been entered.
		if (questionText.isBlank()) {
			return "No transcribed question text.";
		}
		return questionText;
	}

	private void displaySelectedResult(QuestionSearchResult result) {
		if (result != null && !retainVisibleSelection(result.question())) {
			return;
		}
		try (PerformanceOperation operation = performanceRecorder.start("search.selection.details")) {
			try {

				// These operations run synchronously on the JavaFX thread.
				showResultDetails(result);
				showSelectedClassification(result);
				operation.resultCount(result == null ? 0 : 1);
			} catch (RuntimeException | Error failure) {
				operation.failed();
				throw failure;
			}
		}

		// Revision-output applicability loads independently in the background.
		startOutputApplicabilityLoad(result);
	}

	private <T> void failHierarchyLoad(Task<T> task, long generation) {
		if (generation != hierarchyGeneration || task != activeHierarchyTask) {
			return;
		}
		activeHierarchyTask = null;
		invalidateCurrentSearch();

		// Preserve the existing user-visible failure wording while centralising the
		// optional exception-detail formatting.
		statusLabel.setText(failureStatusText("Curriculum navigation failed", task.getException()));
	}

	private void failOutputApplicabilityLoad(Task<List<QuestionOutputApplicabilityRow>> task, long generation,
			long questionId) {
		if (generation != outputApplicabilityGeneration || task != activeOutputApplicabilityTask) {
			return;
		}
		activeOutputApplicabilityTask = null;
		PerformanceOperation operation = activeOutputApplicabilityOperation;
		activeOutputApplicabilityOperation = null;
		try {
			operation.failed();
			if (!isSelectedQuestion(questionId)) {
				return;
			}
			outputApplicabilityStatusLabel
					.setText(failureStatusText("Revision output applicability unavailable", task.getException()));
			outputApplicabilityList.getItems().clear();

			// Failed retrieval must not leave actions enabled against stale data.
			updateOutputApplicabilityActionState();
		} finally {
			operation.close();
		}
	}

	private void failOutputApplicabilityUpdate(Task<Void> task, long questionId) {
		if (task != activeOutputApplicabilityUpdateTask) {
			return;
		}
		activeOutputApplicabilityUpdateTask = null;
		if (disposed) {
			return;
		}
		if (isSelectedQuestion(questionId)) {
			outputApplicabilityStatusLabel.setText(
					failureStatusText("Revision output applicability could not be saved", task.getException()));
		}

		// The row still represents the last successfully persisted state, so restore
		// whichever Include or Exclude action remains valid for that state.
		updateOutputApplicabilityActionState();
	}

	private void failPreview(Task<Optional<BufferedImage>> task, long generation) {
		if (generation != previewGeneration || task != activePreviewTask) {
			return;
		}
		activePreviewTask = null;
		PerformanceOperation operation = activePreviewOperation;
		activePreviewOperation = null;
		try {
			operation.failed();
			previewStatusLabel.setText(failureStatusText("Question preview unavailable", task.getException()));
		} finally {
			operation.close();
		}
	}

	private void failSearch(Task<List<QuestionSearchResult>> task, long generation) {
		if (generation != searchGeneration || task != activeSearchTask) {
			return;
		}
		PerformanceOperation operation = activeSearchOperation;
		try {
			activeSearchTask = null;
			clearResults();
			statusLabel.setText(failureStatusText("Question search failed", task.getException()));
		} finally {
			if (operation != null) {
				operation.failed();
				operation.close();
			}
			activeSearchOperation = null;
		}
	}

	private String failureStatusText(String summary, Throwable failure) {
		if (failure == null || failure.getMessage() == null || failure.getMessage().isBlank()) {

			// A useful fixed summary must still be shown when the exception provides no
			// user-readable detail.
			return summary + ".";
		}
		return summary + ": " + failure.getMessage();
	}

	private List<QuestionSearchResult> filterSearchResults(List<QuestionSearchResult> sourceResults,
			QuestionSearchMetadataFilter metadataSnapshot, QuestionSearchInclusionFilter inclusionSnapshot,
			long parentOperationId) {

		// Preserve the authoritative Working Subject,
		// Dashboard narrowing and Search-local metadata filters.
		List<QuestionSearchResult> metadataMatches = visibleResults(sourceResults).stream().filter(
				result -> searchNarrowing.includes(result.question()) && metadataSnapshot.matches(result.question()))
				.toList();

		// The All state never performs exclusion retrieval.
		// Neither does an empty metadata result set.
		if (inclusionSnapshot == QuestionSearchInclusionFilter.ALL || metadataMatches.isEmpty()) {
			return metadataMatches;
		}
		try (PerformanceOperation operation = performanceRecorder.start("search.inclusion.filter", parentOperationId)) {
			try {

				// Read all applicable exclusions in bulk,
				// once for this Search generation.
				Map<Long, Set<Long>> exclusions = outputApplicabilityRepository.findExcludedCurrentNodeIdsForQuestions(
						metadataMatches.stream().map(QuestionSearchResult::question).toList());

				// Each result already carries the placements
				// matched within this curriculum search scope.
				List<QuestionSearchResult> filtered = inclusionSnapshot.filter(metadataMatches, exclusions);
				operation.resultCount(filtered.size());
				return filtered;
			} catch (RuntimeException | Error failure) {
				operation.failed();
				throw failure;
			}
		}
	}

	private List<CurriculumNode> findCompleteCurrentApplicability(Question question, long parentOperationId) {
		requireVisible(question);

		// Revision Output must include every current Subject placement,
		// regardless of the visible Search filter, All Questions mode
		// or immutable Dashboard launch constraint.
		return retrievalService.findCurrentApplicabilityForQuestion(question, parentOperationId);
	}

	private SyllabusVersion findCurrentSyllabus(Subject subject) {
		List<SyllabusVersion> versions = curriculumRepository.findVersionsForSubject(subject);
		SyllabusVersion currentVersion = null;
		for (SyllabusVersion version : versions) {
			if (!version.isCurrent()) {
				continue;
			}

			// Search navigation requires one unambiguous current syllabus. Multiple
			// current versions indicate invalid curriculum state rather than a UI choice.
			if (currentVersion != null) {
				throw new IllegalStateException("Subject has multiple current syllabus versions");
			}
			currentVersion = version;
		}
		return currentVersion;
	}

	private void handleClassificationBoxMousePress() {
		if (!updatingControls && classificationBox.getValue() != null) {
			Platform.runLater(this::handleClassificationSelection);
		}
	}

	private void handleClassificationSelection() {
		if (updatingControls) {
			return;
		}
		cancelActiveHierarchyLoad();
		invalidateCurrentSearch();
		CurriculumNode classification = classificationBox.getValue();
		clearBelowClassification();
		if (classification == null) {
			return;
		}

		// A Descriptor is already the most specific Search classification, so no
		// additional hierarchy load is required.
		if (classification.getLevel() != CurriculumLevel.SUBTOPIC) {
			startAutomaticSearch(classification);
			return;
		}

		// A Subtopic may expose child Descriptors while still acting as the current
		// Search scope itself.
		startHierarchyLoad(() -> curriculumRepository.findChildren(classification),
				children -> showDescriptors(classification, children));
	}

	private void handleDescriptorBoxMousePress() {
		if (!updatingControls && descriptorBox.getValue() != null) {
			Platform.runLater(this::handleDescriptorSelection);
		}
	}

	private void handleDescriptorSelection() {
		if (updatingControls) {
			return;
		}
		cancelActiveHierarchyLoad();
		startAutomaticSearch(descriptorBox.getValue());
	}

	private void handleInclusionFilterSelection() {
		if (disposed || updatingMetadataChoices || classificationDirty.get()) {
			return;
		}
		if (searchScopeBox.getValue() != QuestionSearchScope.CURRENT_SYLLABUS) {

			// All Questions must never calculate or apply
			// current-curriculum inclusion state.
			synchroniseInclusionFilterForScope();
			return;
		}

		// The standard Search dispatcher invalidates the
		// previous task and retains stale-result protection.
		refreshAutomaticSearch();
	}

	private void handleMetadataFilterChange(MetadataField field) {
		if (updatingMetadataChoices || disposed || classificationDirty.get()) {
			return;
		}
		updatingMetadataChoices = true;
		try {
			Integer from = optionValue(yearFromFilterBox);
			Integer to = optionValue(yearToFilterBox);

			// When the teacher crosses an existing year boundary,
			// remove the opposite boundary rather than constructing
			// an invalid year range.
			if (from != null && to != null && from > to) {
				if (field == MetadataField.FROM_YEAR) {
					yearToFilterBox.getSelectionModel().selectFirst();
				} else if (field == MetadataField.TO_YEAR) {
					yearFromFilterBox.getSelectionModel().selectFirst();
				}
			}
			if (field == MetadataField.PROVIDER || field == MetadataField.FROM_YEAR || field == MetadataField.TO_YEAR
					|| field == MetadataField.EXAM) {

				// Changing upstream source criteria may invalidate
				// the selected Exam or Booklet.
				refreshExamAndBookletFilters();
			}
		} finally {
			updatingMetadataChoices = false;
		}
		applyMetadataFilters();
	}

	private void handleOutputApplicabilityChange(boolean excluded) {
		if (disposed || classificationDirty.get() || activeOutputApplicabilityUpdateTask != null) {
			return;
		}
		Question question = getSelectedQuestion();
		QuestionOutputApplicabilityRow row = outputApplicabilityList.getSelectionModel().getSelectedItem();
		if (question == null || isQuestionReadOnly(question) || row == null || row.excluded() == excluded) {
			return;
		}

		// Capture the selected objects before starting the
		// background persistence operation.
		startOutputApplicabilityUpdate(question, row.currentNode(), excluded);
	}

	private void handleResultSelection(QuestionSearchResult oldResult, QuestionSearchResult newResult) {
		if (restoringResultSelection) {
			return;
		}
		if (classificationDirty.get() && oldResult != null && newResult != null
				&& oldResult.question().getId() != newResult.question().getId()) {

			// ListView is still completing its selection transaction here. Defer the
			// dirty-edit decision until JavaFX has finished changing the selection.
			Platform.runLater(() -> resolveDirtyResultNavigation(oldResult, newResult));
			return;
		}
		displaySelectedResult(newResult);
	}

	private void handleSearchScopeSelection() {
		if (updatingControls || disposed) {
			return;
		}
		if (searchNarrowing.isDescriptorAssignmentQueue()) {

			// Prevent even programmatic scope changes from replacing the
			// complete outstanding queue with an applicability subset.
			updatingControls = true;
			try {
				searchScopeBox.setValue(QuestionSearchScope.ALL_QUESTIONS);
			} finally {
				updatingControls = false;
			}
			return;
		}
		prepareSearchScopeTransition();
		synchroniseInclusionFilterForScope();
		if (searchScopeBox.getValue() == QuestionSearchScope.ALL_QUESTIONS) {
			activateAllQuestionsScope();
			return;
		}
		activateCurrentSyllabusScope();
	}

	private void handleSelectedDescriptorSelection() {
		if (updatingSelectedClassification || disposed || isSelectedQuestionReadOnly()) {
			return;
		}
		Question question = getSelectedQuestion();
		CurriculumNode descriptor = selectedDescriptorBox.getValue();
		if (question == null || descriptor == null) {
			classificationDirty.set(false);
			return;
		}
		CurriculumNode original = question.getClassification();

		// A valid inline edit can only refine the selected Question's stored
		// Subtopic to one of its immediate Descriptor children.
		if (original.getLevel() != CurriculumLevel.SUBTOPIC || descriptor.getLevel() != CurriculumLevel.DESCRIPTOR
				|| !original.equals(descriptor.getParent())) {
			throw new IllegalStateException("Selected Descriptor is not valid for this Question");
		}
		classificationDirty.set(true);
	}

	private void handleTopicBoxMousePress() {
		if (!updatingControls && topicBox.getValue() != null) {
			Platform.runLater(this::handleTopicSelection);
		}
	}

	private void handleTopicSelection() {
		if (updatingControls) {
			return;
		}
		cancelActiveHierarchyLoad();
		invalidateCurrentSearch();
		CurriculumNode topic = topicBox.getValue();
		clearBelowTopic();
		if (topic == null) {
			return;
		}
		startHierarchyLoad(() -> curriculumRepository.findChildren(topic),
				classifications -> showClassifications(topic, classifications));
	}

	private void handleUnitBoxMousePress() {
		if (!updatingControls && unitBox.getValue() != null) {
			Platform.runLater(this::handleUnitSelection);
		}
	}

	private void handleUnitSelection() {
		if (updatingControls) {
			return;
		}
		cancelActiveHierarchyLoad();
		invalidateCurrentSearch();
		CurriculumNode unit = unitBox.getValue();
		clearBelowUnit();
		if (unit == null) {
			return;
		}
		startHierarchyLoad(() -> curriculumRepository.findChildren(unit), topics -> showTopics(unit, topics));
	}

	private void invalidateCurrentSearch() {
		cancelActiveSearch();
		cancelActivePreview();

		// Clearing Search results also invalidates any selected Question's separate
		// revision-output applicability request.
		clearResults();
		clearPreview();
		statusLabel.setText("");
	}

	private boolean isQuestionReadOnly(Question question) {
		return question != null && (question.getExam().isComplete() || !isQuestionVisible(question)
				|| readOnlyQuestionPredicate.get().test(question));
	}

	private boolean isRequestedResultStillSelected(QuestionSearchResult requestedResult) {
		QuestionSearchResult currentResult = resultsList.getSelectionModel().getSelectedItem();

		// A later user action may supersede the deferred navigation request before it
		// gets its turn on the JavaFX application thread.
		return currentResult != null && currentResult.question().getId() == requestedResult.question().getId();
	}

	private boolean isSelectedQuestion(long questionId) {
		Question selectedQuestion = getSelectedQuestion();

		// Persistent Question identity determines whether an asynchronous completion
		// still belongs to the currently displayed result.
		return selectedQuestion != null && selectedQuestion.getId() == questionId;
	}

	private List<QuestionOutputApplicabilityRow> loadOutputApplicability(QuestionSearchResult result,
			long parentOperationId) {
		try (PerformanceOperation retrievalOperation = performanceRecorder
				.start("search.output-applicability.retrieval", parentOperationId)) {
			try {
				Question question = result.question();
				List<CurriculumNode> currentApplicability;
				try (PerformanceOperation subjectOperation = performanceRecorder
						.start("search.output-applicability.subject", retrievalOperation.id())) {
					try {
						currentApplicability = findCompleteCurrentApplicability(question, subjectOperation.id());
						subjectOperation.resultCount(currentApplicability.size());
					} catch (RuntimeException | Error failure) {
						subjectOperation.failed();
						throw failure;
					}
				}
				Set<Long> excludedCurrentNodeIds;
				try (PerformanceOperation exclusionsOperation = performanceRecorder
						.start("search.output-applicability.exclusions", retrievalOperation.id())) {
					try {
						excludedCurrentNodeIds = outputApplicabilityRepository.findExcludedCurrentNodeIds(question);
						if (excludedCurrentNodeIds == null) {
							throw new IllegalStateException(
									"Question output applicability repository " + "returned null");
						}
						exclusionsOperation.resultCount(excludedCurrentNodeIds.size());
					} catch (RuntimeException | Error failure) {
						exclusionsOperation.failed();
						throw failure;
					}
				}

				// Preserve the existing order and exclusion semantics.
				List<QuestionOutputApplicabilityRow> rows = currentApplicability.stream()
						.map(currentNode -> new QuestionOutputApplicabilityRow(currentNode,
								excludedCurrentNodeIds.contains(currentNode.getId())))
						.toList();
				retrievalOperation.resultCount(rows.size());
				return rows;
			} catch (RuntimeException | Error failure) {
				retrievalOperation.failed();
				throw failure;
			}
		}
	}

	private SubjectNavigation loadSubjectNavigation(Subject subject) {
		SyllabusVersion currentVersion = findCurrentSyllabus(subject);
		if (currentVersion == null) {

			// A Subject without a current syllabus still produces a valid navigation
			// result so the UI can report that state without treating it as a failure.
			return new SubjectNavigation(null, List.of());
		}
		List<CurriculumNode> units = curriculumRepository.findRootNodes(currentVersion);
		return new SubjectNavigation(currentVersion, units);
	}

	private boolean matchesExamFilters(Exam exam) {
		ExamProvider provider = optionValue(providerFilterBox);
		Integer from = optionValue(yearFromFilterBox);
		Integer to = optionValue(yearToFilterBox);
		if (provider != null && exam.getProvider().getId() != provider.getId()) {
			return false;
		}
		if (from != null && exam.getYear() < from) {
			return false;
		}
		if (to != null && exam.getYear() > to) {
			return false;
		}
		return true;
	}

	private CurriculumNode mostSpecificSelectedCurriculumNode() {
		CurriculumNode descriptor = descriptorBox.getValue();
		if (descriptor != null) {
			return descriptor;
		}
		CurriculumNode classification = classificationBox.getValue();
		if (classification != null) {
			return classification;
		}
		CurriculumNode topic = topicBox.getValue();
		if (topic != null) {
			return topic;
		}
		return unitBox.getValue();
	}

	private String nodeDescription(CurriculumNode node) {
		return node.getSyllabusVersion().getName() + " " + node.getCode() + " " + node.getName();
	}

	private <T> T optionValue(ComboBox<FilterOption<T>> box) {
		FilterOption<T> option = box.getValue();
		return option == null ? null : option.value();
	}

	private String outputApplicabilityText(QuestionOutputApplicabilityRow row) {
		String state = row.excluded() ? "Excluded" : "Included";
		return state + " — " + nodeDescription(row.currentNode());
	}

	private Void persistOutputApplicabilityChange(Question question, CurriculumNode currentNode, boolean excluded) {
		if (isQuestionReadOnly(question)) {
			throw new IllegalStateException("Revision output applicability is read-only "
					+ "while the Exam is complete or assigned, " + "or its Subject is externally authoritative.");
		}
		outputApplicabilityRepository.setExcluded(question, currentNode, excluded);
		return null;
	}

	private void populateSelectedClassificationControls(QuestionClassificationPath path) {
		updatingSelectedClassification = true;
		try {
			selectedSyllabusValue.setText(path.classification().getSyllabusVersion().getName());
			setSingleValue(selectedUnitBox, path.unit());
			setSingleValue(selectedTopicBox, path.topic());
			setSingleValue(selectedSubtopicBox, path.subtopic());
			selectedDescriptorBox.getItems().setAll(path.descriptorChoices());
			selectedDescriptorBox.setValue(path.descriptor());

			// Descriptor selection becomes editable only for a stored Subtopic with
			// valid child Descriptors.
			selectedDescriptorBox.setDisable(!path.descriptorRefinementAvailable() || isSelectedQuestionReadOnly());
			classificationDirty.set(false);
		} finally {
			updatingSelectedClassification = false;
		}
	}

	private void prepareSearchScopeTransition() {

		// A scope transition invalidates hierarchy and Search work belonging to the
		// previous scope so late asynchronous results cannot restore stale UI state.
		cancelActiveHierarchyLoad();
		invalidateCurrentSearch();
	}

	private boolean previewSourceUnchanged(Question previous, Question updated) {
		if (previous.getBooklet().getId() != updated.getBooklet().getId()) {
			return false;
		}
		if (!previous.getContentParts().equals(updated.getContentParts())) {
			return false;
		}
		SharedQuestionContext previousContext = previous.getSharedContext();
		SharedQuestionContext updatedContext = updated.getSharedContext();
		if (previousContext == null || updatedContext == null) {
			return previousContext == null && updatedContext == null;
		}

		// The same shared-context identity and regions mean
		// classification or metadata changes do not require
		// another expensive preview render.
		return previousContext.getId() == updatedContext.getId()
				&& previousContext.getRegions().equals(updatedContext.getRegions());
	}

	private boolean publishEditedResultInPlace(List<QuestionSearchResult> refreshedResults) {
		if (questionIdToReselect < 1 || resultsList.getItems().size() != refreshedResults.size()) {
			return false;
		}
		int editedIndex = -1;
		for (int index = 0; index < refreshedResults.size(); index++) {
			QuestionSearchResult previous = resultsList.getItems().get(index);
			QuestionSearchResult updated = refreshedResults.get(index);

			// A changed result set or ordering needs the ordinary
			// full publication path. Do not retain out-of-scope rows.
			if (previous.question().getId() != updated.question().getId() || previous.scope() != updated.scope()) {
				return false;
			}
			if (updated.question().getId() == questionIdToReselect) {
				editedIndex = index;
			}
		}
		if (editedIndex < 0) {
			return false;
		}
		QuestionSearchResult previous = resultsList.getItems().get(editedIndex);
		QuestionSearchResult updated = refreshedResults.get(editedIndex);
		SharedQuestionContext previousContext = previous.question().getSharedContext();
		SharedQuestionContext updatedContext = updated.question().getSharedContext();

		// Shared Context changes can affect multiple Questions, including
		// other parts of the same SourceQuestion and independent Questions
		// reusing the context. Refresh every result rather than replacing
		// only the selected Question and leaving stale relationships.
		boolean sharedContextChanged = (previousContext == null) != (updatedContext == null);
		if (!sharedContextChanged && previousContext != null && updatedContext != null) {
			sharedContextChanged = previousContext.getId() != updatedContext.getId()
					|| !previousContext.getRegions().equals(updatedContext.getRegions())
					|| !Objects.equals(previousContext.getLabel(), updatedContext.getLabel());
		}
		if (sharedContextChanged) {

			// Let completeSearch() publish the entire refreshed result set
			// and reselect the edited Question using its persistent ID.
			return false;
		}
		QuestionSearchResult selected = resultsList.getSelectionModel().getSelectedItem();
		boolean editedQuestionWasSelected = selected != null
				&& selected.question().getId() == updated.question().getId();
		boolean keepPreview = previewSourceUnchanged(previous.question(), updated.question());

		// Suppress transient selection notifications while the
		// selected row is replaced with its persisted version.
		restoringResultSelection = true;
		try {
			resultsList.getItems().set(editedIndex, updated);
			if (editedQuestionWasSelected) {
				resultsList.getSelectionModel().select(updated);
			}
		} finally {
			restoringResultSelection = false;
		}
		questionIdToReselect = -1;
		if (editedQuestionWasSelected) {

			// Refresh textual and classification information without
			// restarting the preview when its source is unchanged.
			if (keepPreview) {
				detailsArea.setText(questionDetailsText(updated));
			} else {
				showResultDetails(updated);
			}
			showSelectedClassification(updated);

			// Applicability can change when a classification changes.
			// Always reload it from authoritative persistence.
			startOutputApplicabilityLoad(updated);
		} else {

			// Preserve the existing refreshAfterEdit contract when
			// the caller requested another Question to be selected.
			resultsList.getSelectionModel().select(updated);
			resultsList.scrollTo(editedIndex);
		}
		return true;
	}

	private String questionDetailsText(QuestionSearchResult result) {
		Question question = result.question();

		// Keep details construction separate from selection handling so Search state
		// changes and presentation formatting remain independent concerns.
		return """
				Question: %s
				Marks: %d

				Original classification:
				%s

				Current applicability:
				%s

				Question text:
				%s
				""".formatted(question.getQuestionCode(), question.getMarks(),
				nodeDescription(question.getClassification()), currentApplicabilityText(result),
				displayQuestionText(question));
	}

	private String questionSearchResultText(QuestionSearchResult result) {
		Question question = result.question();
		return question.getExam().getProvider().getName() + " " + question.getExam().getYear() + " "
				+ question.getExam().getName() + " - " + question.getBooklet().getName() + " - "
				+ question.getQuestionCode();
	}

	private void refreshAutomaticSearch() {
		if (searchScopeBox.getValue() == QuestionSearchScope.ALL_QUESTIONS) {

			// Retain accepted results while the replacement generation loads.
			startAutomaticSearch(() -> {
				List<Question> questions = allQuestionsSupplier.get().stream()
						.filter(question -> workingSubject.equals(question.getExam().getSubject())).toList();
				return QuestionSearchResult.allQuestionResults(questions);
			}, false);
			return;
		}
		CurriculumNode selectedNode = mostSpecificSelectedCurriculumNode();
		if (selectedNode != null) {
			startAutomaticSearch(sourceOperation -> retrieveCurrentSyllabus(
					parentId -> retrievalService.findQuestionsApplicableTo(selectedNode, parentId), sourceOperation),
					false);
			return;
		}
		if (currentSyllabus == null) {
			startWorkingSubjectNavigation();
			return;
		}
		startAutomaticSearch(sourceOperation -> retrieveCurrentSyllabus(
				parentId -> retrievalService.findQuestionsApplicableTo(workingSubject, parentId), sourceOperation),
				false);
	}

	private void refreshExamAndBookletFilters() {
		if (filterCatalogue == null) {
			return;
		}
		List<Exam> exams = filterCatalogue.exams().stream().filter(this::matchesExamFilters).toList();
		replaceFilterOptions(examFilterBox, "All exams", exams, Exam::getId,
				exam -> "%s %d — %s".formatted(exam.getProvider().getName(), exam.getYear(), exam.getName()));
		Exam selectedExam = optionValue(examFilterBox);
		List<ExamBooklet> booklets = filterCatalogue.booklets().stream()
				.filter(booklet -> matchesExamFilters(booklet.getExam()))
				.filter(booklet -> selectedExam == null || booklet.getExam().getId() == selectedExam.getId()).toList();
		replaceFilterOptions(bookletFilterBox, "All booklets", booklets, ExamBooklet::getId,
				booklet -> "%s %d — %s — %s".formatted(booklet.getExam().getProvider().getName(),
						booklet.getExam().getYear(), booklet.getExam().getName(), booklet.getName()));
	}

	private void reloadSelectedOutputApplicability() {
		QuestionSearchResult selectedResult = resultsList.getSelectionModel().getSelectedItem();
		if (selectedResult != null) {

			// Re-read the authoritative persisted applicability for the still-selected
			// Question when the expected in-memory row is no longer present.
			startOutputApplicabilityLoad(selectedResult);
			return;
		}
		clearOutputApplicability();
	}

	private <T> void replaceFilterOptions(ComboBox<FilterOption<T>> box, String allLabel, List<T> values,
			Function<T, ?> key, Function<T, String> label) {
		T previous = optionValue(box);
		Object previousKey = previous == null ? null : key.apply(previous);
		List<FilterOption<T>> options = new ArrayList<>();
		options.add(new FilterOption<>(null, allLabel));
		for (T value : values) {
			options.add(new FilterOption<>(value, label.apply(value)));
		}
		FilterOption<T> selection = options.getFirst();
		if (previousKey != null) {
			for (FilterOption<T> candidate : options) {
				if (candidate.value() != null && Objects.equals(previousKey, key.apply(candidate.value()))) {
					selection = candidate;
					break;
				}
			}
		}
		box.getItems().setAll(options);
		box.getSelectionModel().select(selection);
		box.setDisable(values.isEmpty());
	}

	private boolean replaceOutputApplicabilityRow(CurriculumNode currentNode, boolean excluded) {
		for (int index = 0; index < outputApplicabilityList.getItems().size(); index++) {
			QuestionOutputApplicabilityRow existing = outputApplicabilityList.getItems().get(index);
			if (existing.currentNode().getId() != currentNode.getId()) {
				continue;
			}
			QuestionOutputApplicabilityRow updated = new QuestionOutputApplicabilityRow(existing.currentNode(),
					excluded);

			// Replace only the persisted placement and retain its selection so the
			// teacher can immediately reverse the Include/Exclude decision.
			outputApplicabilityList.getItems().set(index, updated);
			outputApplicabilityList.getSelectionModel().select(index);
			updateOutputApplicabilityStatus();
			updateOutputApplicabilityActionState();
			return true;
		}
		return false;
	}

	private void reselectEditedQuestion(List<QuestionSearchResult> results) {
		if (searchNarrowing.isDescriptorAssignmentQueue()) {
			long editedId = questionIdToReselect;
			int previousIndex = descriptorQueueIndexToReselect;
			questionIdToReselect = -1;
			descriptorQueueIndexToReselect = -1;
			if (results.isEmpty()) {

				// No outstanding Questions remain. The status label
				// provides the explicit completion state.
				resultsList.getSelectionModel().clearSelection();
				return;
			}
			if (editedId > 0) {
				for (int index = 0; index < results.size(); index++) {
					QuestionSearchResult result = results.get(index);
					if (result.question().getId() == editedId) {

						// An edit that did not remove the Question retains
						// that Question rather than advancing incorrectly.
						resultsList.getSelectionModel().select(index);
						resultsList.scrollTo(index);
						return;
					}
				}
			}

			// The edited Question has left the queue. Advance to the
			// next row at its former position, wrapping to the final
			// surviving row when the removed Question was last.
			int nextIndex = previousIndex < 0 ? 0 : Math.min(previousIndex, results.size() - 1);
			resultsList.getSelectionModel().select(nextIndex);
			resultsList.scrollTo(nextIndex);
			return;
		}

		// Ordinary Inspect Questions retains its established behaviour.
		if (questionIdToReselect < 1) {
			return;
		}
		long questionId = questionIdToReselect;
		questionIdToReselect = -1;
		for (QuestionSearchResult result : results) {

			// Reconstructed repository objects retain persistent identity.
			if (result.question().getId() != questionId) {
				continue;
			}
			resultsList.getSelectionModel().select(result);
			resultsList.scrollTo(result);
			return;
		}
	}

	private void resetClassificationBox() {
		resetSearchHierarchyBox(classificationBox, "Select subtopic or descriptor");
	}

	private void resetDescriptorBox() {
		resetSearchHierarchyBox(descriptorBox, "Select descriptor");
	}

	private <T> void resetSearchHierarchyBox(ComboBox<T> comboBox, String promptText) {

		// A hierarchy reset removes both the selected value and every choice that
		// belonged to the previously selected parent node.
		comboBox.getSelectionModel().clearSelection();
		comboBox.setValue(null);
		comboBox.getItems().clear();
		comboBox.setPromptText(promptText);

		// The control remains unavailable until its parent selection loads a new set
		// of valid curriculum choices.
		comboBox.setDisable(true);
	}

	private void resetTopicBox() {
		resetSearchHierarchyBox(topicBox, "Select topic");
	}

	private void resetUnitBox() {
		resetSearchHierarchyBox(unitBox, "Select unit");
	}

	private QuestionClassificationPath resolveDescriptorClassification(CurriculumNode descriptor) {
		CurriculumNode parent = descriptor.getParent();
		CurriculumNode topic;
		CurriculumNode subtopic = null;

		// Historical curricula may place a Descriptor beneath either a Subtopic or
		// directly beneath a Topic, so both stored structures remain supported.
		if (parent.getLevel() == CurriculumLevel.SUBTOPIC) {
			subtopic = parent;
			topic = subtopic.getParent();
		} else if (parent.getLevel() == CurriculumLevel.TOPIC) {
			topic = parent;
		} else {
			throw new IllegalStateException("Descriptor has invalid parent level " + parent.getLevel());
		}
		CurriculumNode unit = topic.getParent();

		// An already stored Descriptor is informational in Search and therefore has
		// no alternative refinement choices.
		return new QuestionClassificationPath(descriptor, unit, topic, subtopic, descriptor, List.of(descriptor));
	}

	private void resolveDirtyResultNavigation(QuestionSearchResult oldResult, QuestionSearchResult requestedResult) {
		if (disposed || !isRequestedResultStillSelected(requestedResult)) {
			return;
		}
		if (!classificationDirty.get()) {

			// The edit may have been resolved before this deferred callback ran. The
			// requested Question can therefore be displayed immediately.
			displaySelectedResult(requestedResult);
			return;
		}
		restoreResultSelection(oldResult);

		// Save / Discard Changes / Cancel is owned by the Dialog rather than by the
		// ListView selection listener.
		if (!classificationNavigationGuard.getAsBoolean()) {
			return;
		}

		// Save or Discard succeeded. Re-run the active Search and reselect the
		// Question the teacher originally attempted to navigate to.
		refreshAfterEdit(requestedResult.question().getId());
	}

	private QuestionClassificationPath resolveSelectedClassificationPath(CurriculumNode classification) {
		if (classification.getLevel() == CurriculumLevel.SUBTOPIC) {
			return resolveSubtopicClassification(classification);
		}
		if (classification.getLevel() == CurriculumLevel.DESCRIPTOR) {
			return resolveDescriptorClassification(classification);
		}
		throw new IllegalStateException("Question classification must be a Subtopic or Descriptor");
	}

	private QuestionClassificationPath resolveSubtopicClassification(CurriculumNode subtopic) {
		CurriculumNode topic = subtopic.getParent();
		CurriculumNode unit = topic.getParent();

		// A Subtopic-classified Question may be refined only to one of that
		// Subtopic's own Descriptors.
		List<CurriculumNode> descriptorChoices = curriculumRepository.findChildren(subtopic).stream()
				.filter(node -> node.getLevel() == CurriculumLevel.DESCRIPTOR).toList();
		return new QuestionClassificationPath(subtopic, unit, topic, subtopic, null, descriptorChoices);
	}

	private void restoreCurriculumControlState() {

		// Re-enable only controls whose parent hierarchy has actually been loaded.
		setCurriculumControlsDisabled(false);
	}

	private void restoreResultSelection(QuestionSearchResult result) {
		restoringResultSelection = true;
		try {

			// Restore the Question that owns the dirty Descriptor without recursively
			// treating this programmatic selection as another navigation request.
			resultsList.getSelectionModel().select(result);
		} finally {
			restoringResultSelection = false;
		}
	}

	private List<QuestionSearchResult> retrieveCurrentSyllabus(Function<Long, List<QuestionRetrievalResult>> loader,
			PerformanceOperation parentOperation) {
		List<QuestionRetrievalResult> retrieved;
		try (PerformanceOperation operation = performanceRecorder.start("search.applicability", parentOperation.id())) {
			try {

				// Pass the applicability operation ID into the service.
				retrieved = loader.apply(operation.id());
				operation.resultCount(retrieved.size());
			} catch (RuntimeException | Error failure) {
				operation.failed();
				throw failure;
			}
		}
		try (PerformanceOperation operation = performanceRecorder.start("search.conversion", parentOperation.id())) {
			try {
				List<QuestionSearchResult> converted = QuestionSearchResult.currentSyllabusResults(retrieved);
				operation.resultCount(converted.size());
				return converted;
			} catch (RuntimeException | Error failure) {
				operation.failed();
				throw failure;
			}
		}
	}

	private ContributorCorpusScope resolveCorpusScope() {
		if (corpusScopeSupplier == null) {
			return null;
		}
		ContributorCorpusScope scope = Objects.requireNonNull(corpusScopeSupplier.get(),
				"corpusScopeSupplier returned null");
		if (scope.subjectId() != workingSubject.getId()) {
			throw new IllegalStateException("Question Search authority belongs to another Working Subject");
		}
		return scope;
	}

	private void requireVisible(Question question) {
		Objects.requireNonNull(question, "question");
		ContributorCorpusScope scope = resolveCorpusScope();
		if (scope != null && !scope.includes(question)) {
			throw new IllegalStateException("The selected Question is outside the current corpus authority");
		}
	}

	private boolean retainVisibleSelection(Question question) {
		try {
			if (isQuestionVisible(question)) {
				return true;
			}
		} catch (RuntimeException failure) {

			// Unavailable authority must fail closed, just like an excluded Question.
		}
		clearResults();
		clearPreview();
		clearSelectedClassification();
		statusLabel.setText("Question access changed. Search again in the current Work Assignment.");
		return false;
	}

	private List<QuestionSearchResult> visibleResults(List<QuestionSearchResult> results) {
		Objects.requireNonNull(results, "results");
		ContributorCorpusScope scope = resolveCorpusScope();
		if (scope == null) {
			return results;
		}
		return results.stream().filter(result -> scope.includes(result.question())).toList();
	}

	private List<Question> visibleQuestions(List<Question> questions) {
		Objects.requireNonNull(questions, "questions");
		ContributorCorpusScope scope = resolveCorpusScope();
		return scope == null ? questions : scope.selectQuestions(questions);
	}

	private boolean sameMetadataConstraints(QuestionSearchMetadataFilter first, QuestionSearchMetadataFilter second) {
		return first.workingSubject().equals(second.workingSubject())
				&& Objects.equals(first.fromYear(), second.fromYear())
				&& Objects.equals(first.toYear(), second.toYear()) && first.responseType() == second.responseType()
				&& samePersistedSelection(first.provider(), second.provider(), ExamProvider::getId)
				&& samePersistedSelection(first.exam(), second.exam(), Exam::getId)
				&& samePersistedSelection(first.booklet(), second.booklet(), ExamBooklet::getId)
				&& samePersistedSelection(first.originalSyllabus(), second.originalSyllabus(), SyllabusVersion::getId);
	}

	private void setCurriculumControlsDisabled(boolean disabled) {

		// Every visible hierarchy control is below the fixed workspace Working
		// Subject. All Questions disables the complete current-syllabus hierarchy.
		unitBox.setDisable(disabled || currentSyllabus == null || unitBox.getItems().isEmpty());
		topicBox.setDisable(disabled || unitBox.getValue() == null || topicBox.getItems().isEmpty());
		classificationBox.setDisable(disabled || topicBox.getValue() == null || classificationBox.getItems().isEmpty());
		descriptorBox
				.setDisable(disabled || classificationBox.getValue() == null || descriptorBox.getItems().isEmpty());
	}

	private <T> void setSingleValue(ComboBox<T> comboBox, T value) {
		comboBox.getItems().clear();
		if (value != null) {

			// Selected-classification controls contain only the authoritative node for
			// that level rather than presenting alternative navigation choices.
			comboBox.getItems().add(value);
		}
		comboBox.setValue(value);
	}

	private void showClassifications(CurriculumNode topic, List<CurriculumNode> classifications) {
		updatingControls = true;
		try {
			classificationBox.getItems().setAll(classifications);
			classificationBox.setDisable(classifications.isEmpty());
		} finally {
			updatingControls = false;
		}
		startAutomaticSearch(topic);
	}

	private void showDescriptors(CurriculumNode classification, List<CurriculumNode> children) {
		updatingControls = true;
		try {
			descriptorBox.getItems().setAll(children);
			descriptorBox.setDisable(children.isEmpty());
		} finally {
			updatingControls = false;
		}
		startAutomaticSearch(classification);
	}

	private void showResultDetails(QuestionSearchResult result) {
		if (disposed) {
			return;
		}
		cancelActivePreview();
		clearPreview();
		if (result == null) {
			detailsArea.clear();
			return;
		}
		Question question = result.question();
		detailsArea.setText(questionDetailsText(result));
		startQuestionPreview(question);
	}

	private void showSelectedClassification(QuestionSearchResult result) {
		clearSelectedClassification();
		if (result == null) {
			return;
		}
		QuestionClassificationPath path = resolveSelectedClassificationPath(result.question().getClassification());
		populateSelectedClassificationControls(path);
		selectedClassificationPane.setVisible(true);
		selectedClassificationPane.setManaged(true);
	}

	private void showSubjectNavigation(Subject subject, SubjectNavigation navigation) {
		currentSyllabus = navigation.currentSyllabus();
		if (currentSyllabus == null) {
			statusLabel.setText("No current syllabus available.");
			return;
		}
		syllabusValue.setText(currentSyllabus.getName());
		updatingControls = true;
		try {
			unitBox.getItems().setAll(navigation.units());
			unitBox.getSelectionModel().clearSelection();
			unitBox.setValue(null);
			unitBox.setDisable(navigation.units().isEmpty());
		} finally {
			updatingControls = false;
		}
		startAutomaticSearch(subject);
	}

	private void showTopics(CurriculumNode unit, List<CurriculumNode> topics) {
		updatingControls = true;
		try {
			topicBox.getItems().setAll(topics);
			topicBox.setDisable(topics.isEmpty());
		} finally {
			updatingControls = false;
		}
		startAutomaticSearch(unit);
	}

	private void startAllQuestionsSearch() {

		// All Questions means all persisted Questions belonging to the authoritative
		// workspace Working Subject. Cross-Subject searching is not a Search-local
		// concern.
		startAutomaticSearch(() -> {
			List<Question> questions = allQuestionsSupplier.get().stream()
					.filter(question -> workingSubject.equals(question.getExam().getSubject())).toList();
			return QuestionSearchResult.allQuestionResults(questions);
		});
	}

	private void startAutomaticSearch(CurriculumNode currentNode) {
		if (disposed) {
			return;
		}
		if (currentNode == null) {
			cancelActiveSearch();
			clearResults();
			statusLabel.setText("");
			return;
		}
		startAutomaticSearch(
				sourceOperation -> retrieveCurrentSyllabus(
						parentId -> retrievalService.findQuestionsApplicableTo(currentNode, parentId), sourceOperation),
				true);
	}

	private void startAutomaticSearch(Function<PerformanceOperation, List<QuestionSearchResult>> retrieval,
			boolean clearVisibleResults) {
		cancelActiveSearch();
		if (clearVisibleResults) {
			clearResults();
		}
		long generation = searchGeneration;

		// Capture Search-local filters on the JavaFX thread.
		// Background work must never read mutable ComboBox state.
		QuestionSearchMetadataFilter metadataSnapshot = metadataFilter;

		// Capture both the Search scope and inclusion choice.
		// All Questions, including Descriptor assignment, ignores
		// current-syllabus inclusion restrictions.
		QuestionSearchInclusionFilter inclusionSnapshot = searchScopeBox
				.getValue() == QuestionSearchScope.CURRENT_SYLLABUS
						? Objects.requireNonNullElse(inclusionFilterBox.getValue(), QuestionSearchInclusionFilter.ALL)
						: QuestionSearchInclusionFilter.ALL;
		statusLabel.setText("Searching...");
		PerformanceOperation refreshOperation = performanceRecorder.start("search.refresh");
		activeSearchOperation = refreshOperation;
		Task<List<QuestionSearchResult>> task = new BackgroundTask<>(() -> {
			try (PerformanceOperation retrievalOperation = performanceRecorder.start("search.retrieval",
					refreshOperation.id())) {
				try {
					List<QuestionSearchResult> sourceResults;
					try (PerformanceOperation sourceOperation = performanceRecorder.start("search.source",
							retrievalOperation.id())) {
						try {
							sourceResults = retrieval.apply(sourceOperation);
							sourceOperation.resultCount(sourceResults.size());
						} catch (RuntimeException | Error failure) {
							sourceOperation.failed();
							throw failure;
						}
					}
					List<QuestionSearchResult> filteredResults;
					try (PerformanceOperation filterOperation = performanceRecorder.start("search.filter",
							retrievalOperation.id())) {
						try {

							// This method combines immutable Dashboard
							// narrowing, metadata filtering and inclusion.
							filteredResults = filterSearchResults(sourceResults, metadataSnapshot, inclusionSnapshot,
									filterOperation.id());
							filterOperation.resultCount(filteredResults.size());
						} catch (RuntimeException | Error failure) {
							filterOperation.failed();
							throw failure;
						}
					}
					retrievalOperation.resultCount(filteredResults.size());
					return filteredResults;
				} catch (RuntimeException | Error failure) {
					retrievalOperation.failed();
					refreshOperation.failed();
					throw failure;
				}
			}
		});
		activeSearchTask = task;
		task.setOnSucceeded(_ -> completeSearch(task, generation));
		task.setOnFailed(_ -> failSearch(task, generation));
		task.setOnCancelled(_ -> {
			if (generation != searchGeneration || task != activeSearchTask) {
				return;
			}
			cancelActiveSearch();
		});
		try {
			startBackgroundTask("question-search", task);
		} catch (RuntimeException | Error failure) {
			refreshOperation.failed();
			refreshOperation.close();
			activeSearchOperation = null;
			activeSearchTask = null;
			throw failure;
		}
	}

	private void startAutomaticSearch(Subject subject) {
		if (subject == null) {
			cancelActiveSearch();
			clearResults();
			statusLabel.setText("");
			return;
		}
		startAutomaticSearch(
				sourceOperation -> retrieveCurrentSyllabus(
						parentId -> retrievalService.findQuestionsApplicableTo(subject, parentId), sourceOperation),
				true);
	}

	private void startAutomaticSearch(Supplier<List<QuestionSearchResult>> retrieval) {
		startAutomaticSearch(retrieval, true);
	}

	private void startAutomaticSearch(Supplier<List<QuestionSearchResult>> retrieval, boolean clearVisibleResults) {
		startAutomaticSearch(_ -> retrieval.get(), clearVisibleResults);
	}

	private void startBackgroundTask(String threadName, Task<?> task) {

		// Search background work uses virtual threads consistently while Task retains
		// responsibility for JavaFX success, failure and cancellation state.
		Thread.ofVirtual().name(threadName).start(task);
	}

	private void startCurrentSyllabusSubjectSearch() {

		// A scope transition may have cancelled the Working Subject hierarchy load.
		// Restore that hierarchy before attempting a broad current-syllabus search.
		if (currentSyllabus == null) {
			startWorkingSubjectNavigation();
			return;
		}

		// Subject-level Search means applicability anywhere in the Working Subject's
		// current syllabus.
		startAutomaticSearch(workingSubject);
	}

	private void startFilterCatalogueLoad() {
		if (disposed) {
			return;
		}
		cancelFilterCatalogueLoad();
		long generation = filterCatalogueGeneration;
		metadataFilterStatus.setText("Loading filter choices...");

		// Loading all source metadata must never block a JavaFX
		// layout pulse or a current-syllabus Search.
		Task<QuestionSearchFilterCatalogue> task = new BackgroundTask<>(() -> QuestionSearchFilterCatalogue
				.fromQuestions(visibleQuestions(allQuestionsSupplier.get()), workingSubject, searchNarrowing));
		filterCatalogueTask = task;
		task.setOnSucceeded(_ -> {
			if (disposed || generation != filterCatalogueGeneration || task != filterCatalogueTask) {
				return;
			}
			filterCatalogueTask = null;
			filterCatalogue = task.getValue();
			updatingMetadataChoices = true;
			try {
				replaceFilterOptions(providerFilterBox, "All providers", filterCatalogue.providers(),
						ExamProvider::getId, ExamProvider::getName);
				replaceFilterOptions(yearFromFilterBox, "Any year", filterCatalogue.years(), year -> year,
						Object::toString);
				replaceFilterOptions(yearToFilterBox, "Any year", filterCatalogue.years(), year -> year,
						Object::toString);
				replaceFilterOptions(originalSyllabusFilterBox, "All original syllabuses",
						filterCatalogue.originalSyllabuses(), SyllabusVersion::getId, SyllabusVersion::getName);
				refreshExamAndBookletFilters();
			} finally {
				updatingMetadataChoices = false;
			}
			metadataFilterStatus.setText(filterCatalogue.exams().isEmpty() ? "No stored Questions available." : "");

			// If a previous choice is no longer available,
			// publish the corrected immutable filter snapshot.
			applyMetadataFilters();
		});
		task.setOnFailed(_ -> {
			if (disposed || generation != filterCatalogueGeneration || task != filterCatalogueTask) {
				return;
			}
			filterCatalogueTask = null;
			metadataFilterStatus.setText("Could not load filter choices.");
		});
		startBackgroundTask("question-search-filter-catalogue", task);
	}

	private <T> void startHierarchyLoad(Supplier<T> loader, Consumer<T> onSucceeded) {
		if (disposed) {
			return;
		}
		cancelActiveHierarchyLoad();
		long generation = hierarchyGeneration;
		statusLabel.setText("Loading curriculum...");
		Task<T> task = new BackgroundTask<>(loader::get);
		activeHierarchyTask = task;
		task.setOnSucceeded(_ -> completeHierarchyLoad(task, generation, onSucceeded));
		task.setOnFailed(_ -> failHierarchyLoad(task, generation));
		startBackgroundTask("curriculum-navigation", task);
	}

	private void startMostSpecificCurrentSyllabusSearch() {
		CurriculumNode selectedNode = mostSpecificSelectedCurriculumNode();
		if (selectedNode != null) {
			startAutomaticSearch(selectedNode);
			return;
		}
		startCurrentSyllabusSubjectSearch();
	}

	private void startOutputApplicabilityLoad(QuestionSearchResult result) {

		// Preserve a placement only when reloading the same Question.
		// A newly selected Question must receive its own default row.
		QuestionOutputApplicabilityRow previousSelection = outputApplicabilityList.getSelectionModel()
				.getSelectedItem();
		long preferredNodeId = result != null && result.question().getId() == outputApplicabilityDisplayedQuestionId
				&& previousSelection != null ? previousSelection.currentNode().getId() : -1;
		cancelActiveOutputApplicabilityLoad();
		clearOutputApplicability();
		if (disposed || result == null) {
			return;
		}
		long generation = outputApplicabilityGeneration;
		long questionId = result.question().getId();
		outputApplicabilityStatusLabel.setText("Loading revision output applicability...");
		PerformanceOperation operation = performanceRecorder.start("search.output-applicability.load");
		activeOutputApplicabilityOperation = operation;
		Task<List<QuestionOutputApplicabilityRow>> task = new BackgroundTask<>(
				() -> loadOutputApplicability(result, operation.id()));
		activeOutputApplicabilityTask = task;
		task.setOnSucceeded(_ -> completeOutputApplicabilityLoad(task, generation, questionId, preferredNodeId));
		task.setOnFailed(_ -> failOutputApplicabilityLoad(task, generation, questionId));
		task.setOnCancelled(_ -> {
			if (generation != outputApplicabilityGeneration || task != activeOutputApplicabilityTask) {
				return;
			}
			cancelActiveOutputApplicabilityLoad();
		});
		try {
			startBackgroundTask("question-output-applicability", task);
		} catch (RuntimeException | Error failure) {
			operation.failed();
			operation.close();
			activeOutputApplicabilityOperation = null;
			activeOutputApplicabilityTask = null;
			throw failure;
		}
	}

	private void startOutputApplicabilityUpdate(Question question, CurriculumNode currentNode, boolean excluded) {
		if (activeOutputApplicabilityUpdateTask != null) {
			throw new IllegalStateException("Revision output applicability update is already in progress");
		}
		outputApplicabilityStatusLabel.setText("Saving revision output applicability...");
		Task<Void> task = new BackgroundTask<>(() -> persistOutputApplicabilityChange(question, currentNode, excluded));
		activeOutputApplicabilityUpdateTask = task;
		updateOutputApplicabilityActionState();
		task.setOnSucceeded(_ -> completeOutputApplicabilityUpdate(task, question.getId(), currentNode, excluded));
		task.setOnFailed(_ -> failOutputApplicabilityUpdate(task, question.getId()));
		startBackgroundTask("question-output-applicability-save", task);
	}

	private void startPreviewRendering(Question question, long generation, PerformanceOperation operation) {

		// The timer may have been invalidated by a newer selection
		// or disposal. Never start a worker for that request.
		if (disposed || generation != previewGeneration || activePreviewOperation != operation) {
			return;
		}
		try {
			Task<Optional<BufferedImage>> task = new BackgroundTask<>(() -> {
				requireVisible(question);

				// Measure actual rendering independently of
				// the preceding coalescing delay.
				try (PerformanceOperation rendering = performanceRecorder.start("search.preview.render",
						operation.id())) {
					try {
						Optional<BufferedImage> preview = previewService.loadPreview(question);
						rendering.resultCount(preview.isPresent() ? 1 : 0);
						return preview;
					} catch (Exception | Error failure) {
						rendering.failed();
						throw failure;
					}
				}
			});
			activePreviewTask = task;
			task.setOnSucceeded(_ -> completePreview(task, generation));
			task.setOnFailed(_ -> failPreview(task, generation));
			startBackgroundTask("question-preview", task);
		} catch (RuntimeException | Error failure) {

			// Fail the enclosing operation when worker creation
			// or launch fails before normal Task completion.
			activePreviewTask = null;
			activePreviewOperation = null;
			operation.failed();
			operation.close();
			throw failure;
		}
	}

	private void startQuestionPreview(Question question) {
		if (disposed) {
			return;
		}

		// The authoritative content includes both PDF regions and stored
		// clipboard images. A clipboard-only Question has no PDF regions
		// but still requires a preview.
		if (question.getContentParts().isEmpty()) {
			previewStatusLabel.setText("No stored question image.");
			return;
		}
		long generation = previewGeneration;

		// Start the end-to-end measurement at selection time.
		// Cancelled pending previews will be recorded as failed
		// loads without a corresponding rendering operation.
		PerformanceOperation operation = performanceRecorder.start("search.preview.load");
		activePreviewOperation = operation;
		previewStatusLabel.setText("Loading preview...");
		try {
			previewDelay.setOnFinished(_ -> {

				// Release the handler's reference to the Question
				// before handing the request to its worker.
				previewDelay.setOnFinished(null);
				startPreviewRendering(question, generation, operation);
			});

			// Restart the short delay for the latest selection.
			// Earlier pending preview requests have already been
			// cancelled by showResultDetails().
			previewDelay.playFromStart();
		} catch (RuntimeException | Error failure) {
			cancelActivePreview();
			throw failure;
		}
	}

	private void startWorkingSubjectNavigation() {
		if (disposed) {
			return;
		}

		// Working Subject belongs to the application workspace. Search reloads only
		// the curriculum hierarchy beneath that fixed Subject.
		clearWorkingSubjectNavigation();
		startHierarchyLoad(() -> loadSubjectNavigation(workingSubject),
				navigation -> showSubjectNavigation(workingSubject, navigation));
	}

	private void synchroniseInclusionFilterForScope() {
		boolean currentScope = searchScopeBox.getValue() == QuestionSearchScope.CURRENT_SYLLABUS;
		if (!currentScope) {
			boolean previouslyUpdating = updatingMetadataChoices;
			updatingMetadataChoices = true;
			try {

				// An inclusion restriction must never remain
				// active while viewing All Questions.
				inclusionFilterBox.getSelectionModel().select(QuestionSearchInclusionFilter.ALL);
			} finally {
				updatingMetadataChoices = previouslyUpdating;
			}
		}
		inclusionFilterBox.setDisable(!currentScope || classificationDirty.get());
	}

	private void updateClassificationEditLock() {
		boolean dirty = classificationDirty.get();
		providerFilterBox.setDisable(dirty);
		yearFromFilterBox.setDisable(dirty);
		yearToFilterBox.setDisable(dirty);
		examFilterBox.setDisable(dirty);
		bookletFilterBox.setDisable(dirty);
		responseTypeFilterBox.setDisable(dirty || fixedResponseType != null);
		originalSyllabusFilterBox.setDisable(dirty);
		clearMetadataFiltersButton.setDisable(dirty);

		// Revision-output filtering remains available only
		// within the Current syllabus scope.
		inclusionFilterBox.setDisable(dirty || searchScopeBox.getValue() != QuestionSearchScope.CURRENT_SYLLABUS);

		// Preserve result navigation while a pending
		// classification edit is resolved.
		resultsList.setDisable(false);
		if (dirty) {
			searchScopeBox.setDisable(true);
			unitBox.setDisable(true);
			topicBox.setDisable(true);
			classificationBox.setDisable(true);
			descriptorBox.setDisable(true);
			return;
		}
		searchScopeBox.setDisable(searchNarrowing.isDescriptorAssignmentQueue());
		if (searchScopeBox.getValue() == QuestionSearchScope.ALL_QUESTIONS) {
			unitBox.setDisable(true);
			topicBox.setDisable(true);
			classificationBox.setDisable(true);
			descriptorBox.setDisable(true);
			return;
		}
		restoreCurriculumControlState();
	}

	private void updateOutputApplicabilityActionState() {
		QuestionOutputApplicabilityRow selected = outputApplicabilityList.getSelectionModel().getSelectedItem();
		boolean saving = activeOutputApplicabilityUpdateTask != null;
		boolean editingClassification = classificationDirty.get();
		boolean readOnly = isSelectedQuestionReadOnly();
		outputApplicabilityList.setDisable(saving);
		includeOutputApplicabilityButton
				.setDisable(saving || editingClassification || readOnly || selected == null || !selected.excluded());
		excludeOutputApplicabilityButton
				.setDisable(saving || editingClassification || readOnly || selected == null || selected.excluded());
	}

	private void updateOutputApplicabilityStatus() {
		List<QuestionOutputApplicabilityRow> rows = List.copyOf(outputApplicabilityList.getItems());
		if (rows.isEmpty()) {
			outputApplicabilityStatusLabel.setText("No current revision applicability.");
			return;
		}
		long excludedCount = rows.stream().filter(QuestionOutputApplicabilityRow::excluded).count();
		long includedCount = rows.size() - excludedCount;
		String placementWord = rows.size() == 1 ? "placement" : "placements";
		outputApplicabilityStatusLabel.setText("%d current %s: %d included, %d excluded.".formatted(rows.size(),
				placementWord, includedCount, excludedCount));
	}

	private void updateSearchStatus() {
		int resultCount = resultsList.getItems().size();
		if (searchNarrowing.isDescriptorAssignmentQueue()) {
			if (resultCount == 0) {
				statusLabel.setText("Descriptor assignment complete.");
			} else if (resultCount == 1) {
				statusLabel.setText("1 Question still needs a Descriptor in this queue.");
			} else {
				statusLabel.setText(resultCount + " Questions still need a Descriptor in this queue.");
			}
			return;
		}
		if (resultCount == 0) {
			statusLabel.setText("No questions found.");
		} else if (resultCount == 1) {
			statusLabel.setText("1 question found.");
		} else {
			statusLabel.setText(resultCount + " questions found.");
		}
	}

	private enum MetadataField {
		PROVIDER, FROM_YEAR, TO_YEAR, EXAM, BOOKLET, RESPONSE, ORIGINAL_SYLLABUS
	}

	private record FilterOption<T>(T value, String label) {

		@Override
		public String toString() {
			return label;
		}
	}
}
