package au.edu.eq.questionbank.ui.search;

import java.time.Year;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.Supplier;

import au.edu.eq.questionbank.diagnostics.PerformanceRecorder;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.SourceQuestion;
import au.edu.eq.questionbank.repository.assessment.QuestionOutputApplicabilityRepository;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionOutputApplicabilityRepository;
import au.edu.eq.questionbank.repository.curriculum.CurriculumRepository;
import au.edu.eq.questionbank.service.retrieval.QuestionPreviewService;
import au.edu.eq.questionbank.service.retrieval.QuestionRetrievalService;
import au.edu.eq.questionbank.service.workpackage.ContributorCorpusScope;
import au.edu.eq.questionbank.ui.ScreenAwareWindows;
import au.edu.eq.questionbank.ui.model.ExamBuilderDraft;
import au.edu.eq.questionbank.ui.model.ExamSelectionOutcome;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionEngine;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionPool;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionReport;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionRequest;
import javafx.geometry.Pos;
import javafx.geometry.Rectangle2D;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.Tab;
import javafx.scene.control.TabPane;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.Window;

/**
 * Read-only Question Search dialog for selecting multiple Questions for an
 * examination draft.
 *
 * <p>
 * Existing curriculum navigation, metadata filters and Question previews remain
 * available. The destination examination section fixes the permitted response
 * type.
 *
 * <p>
 * Pending selections persist across Search filter changes. The authoritative
 * examination draft is not modified by this dialog.
 */
public final class ExamQuestionSelectionDialog extends Dialog<List<Question>> {

	private final ButtonType addButtonType = new ButtonType("Add Selected Questions", ButtonBar.ButtonData.OK_DONE);
	private final Map<Long, Question> checkedQuestions = new LinkedHashMap<>();
	private final Button clearSelectionButton = new Button("Clear selection");
	private final ExamBuilderDraft draft;
	private final QuestionSearchPane searchPane;
	private final ExamBuilderDraft.Section section;
	private final Label selectionSummary = new Label();
	private final Supplier<List<Question>> allQuestionsSupplier;
	private List<Question> corpus;
	private final Map<Long, List<Question>> eligibleGroups = new HashMap<>();
	private final CheckBox availableOnlyCheckBox = new CheckBox("Show available questions only");
	private final int cohortYear;
	private final Set<Long> lockedQuestionIds;
	private final RandomExamSelectionPane randomPane;
	private final Tab randomTab = new Tab("Random selection");
	private ExamSelectionOutcome.Generated acceptedGenerated;
	private final ButtonType useCandidateButtonType = new ButtonType("Use Candidate", ButtonBar.ButtonData.OTHER);
	private final Supplier<ContributorCorpusScope> scopeSupplier;

	/**
	 * Creates a read-only examination Question selector without an external annual
	 * reservation snapshot.
	 *
	 * @param owner                         owning window
	 * @param draft                         current examination draft
	 * @param section                       destination examination section
	 * @param curriculumRepository          curriculum hierarchy lookup
	 * @param retrievalService              curriculum-aware Question retrieval
	 * @param allQuestionsSupplier          complete stored Question retrieval
	 * @param previewService                stored Question preview service
	 * @param outputApplicabilityRepository revision-output applicability lookup
	 * @param performanceRecorder           shared application diagnostics
	 * @throws NullPointerException if a required dependency is null
	 */
	public ExamQuestionSelectionDialog(Window owner, ExamBuilderDraft draft, ExamBuilderDraft.Section section,
			CurriculumRepository curriculumRepository, QuestionRetrievalService retrievalService,
			Supplier<List<Question>> allQuestionsSupplier, QuestionPreviewService previewService,
			QuestionOutputApplicabilityRepository outputApplicabilityRepository,
			PerformanceRecorder performanceRecorder) {
		this(owner, draft, section, curriculumRepository, retrievalService, allQuestionsSupplier, previewService,
				outputApplicabilityRepository, performanceRecorder, Year.now().getValue(), Set.of());
	}

	/**
	 * Creates a read-only examination Question selector using the annual
	 * reservation snapshot for the selected cohort year.
	 *
	 * <p>
	 * Selecting one constituent selects the entire top-level Question. A
	 * reservation affecting any constituent makes the whole Question unavailable.
	 *
	 * <p>
	 * Manual selection returns Questions for the requested section. Random
	 * selection generates and previews a candidate for the complete examination
	 * without modifying the existing draft.
	 *
	 * @param owner                         owning window
	 * @param draft                         current examination draft
	 * @param section                       destination examination section for
	 *                                      manual selection
	 * @param curriculumRepository          curriculum hierarchy lookup
	 * @param retrievalService              curriculum-aware Question retrieval
	 * @param allQuestionsSupplier          complete stored Question retrieval
	 * @param previewService                stored Question preview service
	 * @param outputApplicabilityRepository revision-output applicability lookup
	 * @param performanceRecorder           shared application diagnostics
	 * @param cohortYear                    examination cohort calendar year
	 * @param lockedQuestionIds             snapshot of unavailable Question
	 *                                      identifiers
	 * @throws NullPointerException     if a required dependency is null
	 * @throws IllegalArgumentException if cohortYear is not positive
	 */
	public ExamQuestionSelectionDialog(Window owner, ExamBuilderDraft draft, ExamBuilderDraft.Section section,
			CurriculumRepository curriculumRepository, QuestionRetrievalService retrievalService,
			Supplier<List<Question>> allQuestionsSupplier, QuestionPreviewService previewService,
			QuestionOutputApplicabilityRepository outputApplicabilityRepository,
			PerformanceRecorder performanceRecorder, int cohortYear, Set<Long> lockedQuestionIds) {
		this(owner, draft, section, curriculumRepository, retrievalService, allQuestionsSupplier, previewService,
				outputApplicabilityRepository, performanceRecorder, cohortYear, lockedQuestionIds, () -> {
					if (outputApplicabilityRepository instanceof SqliteQuestionOutputApplicabilityRepository sqlite) {
						return sqlite.resolveCorpusScope(draft.getSubject());
					}
					throw new IllegalStateException("Examination selection requires an authority resolver.");
				});
	}

	/**
	 * Creates an examination selector with fresh authority for search and
	 * acceptance.
	 *
	 * @param owner                         owning window
	 * @param draft                         destination draft
	 * @param section                       destination section
	 * @param curriculumRepository          curriculum lookup
	 * @param retrievalService              Question retrieval
	 * @param allQuestionsSupplier          complete persisted corpus
	 * @param previewService                preview renderer
	 * @param outputApplicabilityRepository output exclusions
	 * @param performanceRecorder           diagnostics
	 * @param cohortYear                    examination year
	 * @param lockedQuestionIds             annual reservation snapshot
	 * @param scopeSupplier                 fresh authoritative output scope
	 * @throws NullPointerException     if a required argument is null
	 * @throws IllegalArgumentException if cohortYear is not positive
	 */
	public ExamQuestionSelectionDialog(Window owner, ExamBuilderDraft draft, ExamBuilderDraft.Section section,
			CurriculumRepository curriculumRepository, QuestionRetrievalService retrievalService,
			Supplier<List<Question>> allQuestionsSupplier, QuestionPreviewService previewService,
			QuestionOutputApplicabilityRepository outputApplicabilityRepository,
			PerformanceRecorder performanceRecorder, int cohortYear, Set<Long> lockedQuestionIds,
			Supplier<ContributorCorpusScope> scopeSupplier) {
		if (cohortYear < 1) {
			throw new IllegalArgumentException("Cohort year must be positive.");
		}
		this.draft = Objects.requireNonNull(draft, "draft");
		this.scopeSupplier = Objects.requireNonNull(scopeSupplier, "scopeSupplier");
		this.section = Objects.requireNonNull(section, "section");
		this.allQuestionsSupplier = Objects.requireNonNull(allQuestionsSupplier, "allQuestionsSupplier");
		this.cohortYear = cohortYear;
		this.lockedQuestionIds = Set.copyOf(Objects.requireNonNull(lockedQuestionIds, "lockedQuestionIds"));
		initOwner(Objects.requireNonNull(owner, "owner"));
		searchPane = new QuestionSearchPane(draft.getSubject(), curriculumRepository, retrievalService, this::getCorpus,
				previewService, outputApplicabilityRepository,
				QuestionSearchNarrowing.forResponseType(section.responseType()), performanceRecorder,
				this::requireScope);
		searchPane.setId("exam-question-search-pane");

		// Exam Builder must not modify the source Question Bank.
		searchPane.setReadOnlyQuestionPredicate(_ -> true);
		randomPane = new RandomExamSelectionPane(draft.getSubject(), curriculumRepository,
				request -> generateRandomPreview(request, curriculumRepository, retrievalService,
						outputApplicabilityRepository));
		configureDialog();
		configureSelection();
		configureGeometry();
		setOnShowing(_ -> {
			randomTab.getTabPane().getSelectionModel().selectFirst();
			searchPane.resetToAllQuestionsOnOpen();
		});
		setOnHidden(_ -> {
			randomPane.dispose();
			searchPane.dispose();
		});
	}

	/**
	 * Displays the selector and returns the explicitly accepted selection.
	 *
	 * <p>
	 * A manual outcome contains Questions for the requested section. A generated
	 * outcome contains the candidate for the entire examination. Closing or
	 * cancelling the dialog produces no selection.
	 *
	 * <p>
	 * This method must be invoked on the JavaFX application thread. It does not
	 * modify the existing examination draft.
	 *
	 * @return accepted selection outcome, or an empty optional if cancelled
	 */
	public Optional<ExamSelectionOutcome> showSelection() {
		acceptedGenerated = null;
		Optional<List<Question>> selected = showAndWait();
		if (acceptedGenerated != null) {
			return Optional.of(acceptedGenerated);
		}
		return selected.filter(questions -> !questions.isEmpty())
				.<ExamSelectionOutcome>map(ExamSelectionOutcome.Manual::new);
	}

	private void clearSelection() {
		checkedQuestions.clear();
		searchPane.refreshExamSelection();
		updateSelectionSummary();
	}

	private void configureDialog() {
		setTitle("Select Examination Questions");
		setHeaderText(section + " — Cohort " + cohortYear);
		setResizable(true);
		getDialogPane().setId("exam-question-selection-dialog");
		availableOnlyCheckBox.setId("exam-question-available-only");
		availableOnlyCheckBox.setTooltip(new Tooltip("Hide Questions that cannot be added " + "to this examination. "
				+ "Pending selections remain checked " + "when filters change."));
		availableOnlyCheckBox.selectedProperty()
				.addListener((_, _, selected) -> searchPane.setExamAvailableOnly(selected));
		selectionSummary.setId("exam-question-selection-summary");
		selectionSummary.setMaxWidth(Double.MAX_VALUE);
		clearSelectionButton.setId("exam-question-selection-clear");
		clearSelectionButton.setOnAction(_ -> clearSelection());
		HBox selectionRow = new HBox(12, selectionSummary, clearSelectionButton);
		selectionRow.setAlignment(Pos.CENTER_LEFT);
		HBox.setHgrow(selectionSummary, Priority.ALWAYS);
		VBox manualContent = new VBox(8, availableOnlyCheckBox, searchPane, selectionRow);
		VBox.setVgrow(searchPane, Priority.ALWAYS);
		Tab manualTab = new Tab("Manual selection", manualContent);
		manualTab.setId("exam-question-manual-tab");
		manualTab.setClosable(false);
		randomTab.setId("exam-question-random-tab");
		randomTab.setClosable(false);
		randomTab.setContent(randomPane);
		randomTab.setDisable(draft.isFinalised());
		TabPane modes = new TabPane(manualTab, randomTab);
		modes.setId("exam-question-selection-modes");
		getDialogPane().setContent(modes);
		getDialogPane().getButtonTypes().setAll(addButtonType, ButtonType.CANCEL);
		randomTab.selectedProperty().addListener((_, _, selected) -> {
			if (selected) {
				setHeaderText("Random examination selection — Cohort " + cohortYear);
				randomPane.activate();
			} else {
				setHeaderText(section + " — Cohort " + cohortYear);
			}

			// The existing Add action belongs only to manual
			// selection. Preserve pending manual selections.
			updateSelectionSummary();
		});
	}

	private void configureGeometry() {
		Rectangle2D bounds = ScreenAwareWindows.visualBounds(getOwner());
		double availableWidth = Math.max(300, bounds.getWidth() - 32);
		double availableHeight = Math.max(300, bounds.getHeight() - 48);
		getDialogPane().setMinWidth(Math.min(1100, availableWidth));
		getDialogPane().setPrefWidth(Math.min(1600, availableWidth));
		getDialogPane().setPrefHeight(Math.min(900, availableHeight));
	}

	private void configureSelection() {
		Button addButton = (Button) getDialogPane().lookupButton(addButtonType);
		addButton.setId("exam-question-selection-add");
		addButton.setTooltip(
				new Tooltip("Add all checked eligible Questions. " + "Selecting any constituent part selects "
						+ "the entire multipart Question. " + "Selections remain checked " + "when filters change."));

		getDialogPane().getButtonTypes().add(1, useCandidateButtonType);
		Button useCandidateButton = (Button) getDialogPane().lookupButton(useCandidateButtonType);
		useCandidateButton.setId("random-exam-use-candidate");
		useCandidateButton.setTooltip(new Tooltip("Accept the complete generated examination candidate. "
				+ "This does not finalise the examination " + "or reserve its Questions."));

		// Manual and random selection have separate acceptance actions.
		addButton.visibleProperty().bind(randomTab.selectedProperty().not());
		addButton.managedProperty().bind(addButton.visibleProperty());
		useCandidateButton.visibleProperty().bind(randomTab.selectedProperty());
		useCandidateButton.managedProperty().bind(useCandidateButton.visibleProperty());
		useCandidateButton.disableProperty()
				.bind(randomTab.selectedProperty().not().or(randomPane.candidateAvailableProperty().not()));

		searchPane.configureExamSelection(section.responseType(), this::resolveWholeQuestion, this::unavailableReason,
				checkedQuestions, this::updateSelectionSummary);

		setResultConverter(buttonType -> {
			if (buttonType == useCandidateButtonType) {
				RandomExamSelectionPane.Preview preview = randomPane.preview();

				if (randomTab.isSelected() && randomPane.candidateAvailableProperty().get() && preview != null
						&& isGeneratedCandidateAuthorised(preview)) {

					// Preserve the generated outcome independently
					// of the existing single-section return contract.
					acceptedGenerated = new ExamSelectionOutcome.Generated(preview.request(), preview.result());
				}

				return null;
			}

			if (buttonType != addButtonType || randomTab.isSelected() || checkedQuestions.isEmpty()) {
				return null;
			}

			try {
				ContributorCorpusScope scope = requireScope();
				if (checkedQuestions.values().stream().anyMatch(question -> !scope.includesAnswer(question))) {
					return null;
				}
			} catch (RuntimeException failure) {
				return null;
			}

			// Validate complete pending groups before returning
			// them to the owning examination.
			for (Question question : checkedQuestions.values()) {
				List<Question> group = resolveWholeQuestion(question);
				if (group.isEmpty()
						|| group.stream().anyMatch(candidate -> !checkedQuestions.containsKey(candidate.getId()))) {
					return null;
				}
			}

			return List.copyOf(checkedQuestions.values());
		});

		updateSelectionSummary();
	}

	private RandomExamSelectionPane.Preview generateRandomPreview(RandomExamSelectionRequest request,
			CurriculumRepository curriculumRepository, QuestionRetrievalService retrievalService,
			QuestionOutputApplicabilityRepository outputApplicabilityRepository) {

		// Every generation obtains current authority and a fresh corpus,
		// independently of the cached manual-selection corpus.
		ContributorCorpusScope scope = requireScope();

		List<Question> currentCorpus = scope.selectWholeOutputQuestions(allQuestionsSupplier.get());

		// Generate against a separate empty draft. Questions already
		// in the current editable draft remain available for a
		// proposed complete replacement.
		ExamBuilderDraft generationDraft = new ExamBuilderDraft(draft.getSubject());

		var pool = RandomExamSelectionPool.load(request, generationDraft, currentCorpus, lockedQuestionIds,
				curriculumRepository, retrievalService, outputApplicabilityRepository);

		var result = RandomExamSelectionEngine.generate(request, pool);

		RandomExamSelectionReport report = RandomExamSelectionReport.evaluate(request, result.selections(), pool);

		// Generation may take time. Do not return a candidate generated
		// under authority that has changed during the operation.
		if (!scope.equals(requireScope())) {
			throw new IllegalStateException(
					"Examination authority changed during generation. Generate a new candidate.");
		}

		return new RandomExamSelectionPane.Preview(request, result, report);
	}

	private synchronized List<Question> getCorpus() {
		if (corpus == null) {

			// Search and filter-catalogue background tasks may
			// request the corpus concurrently. Retrieve it only
			// once for the lifetime of this selection dialog.
			corpus = List.copyOf(allQuestionsSupplier.get());
		}
		return corpus;
	}

	private boolean isGeneratedCandidateAuthorised(RandomExamSelectionPane.Preview preview) {
		try {
			ContributorCorpusScope scope = requireScope();

			// Reject previously generated content that is no longer
			// permitted, even when the dialog remains open.
			for (ExamBuilderDraft.Section section : ExamBuilderDraft.Section.values()) {
				if (preview.result().questions(section).stream()
						.anyMatch(question -> !scope.includesAnswer(question))) {
					return false;
				}
			}

			List<Question> currentCorpus = scope.selectWholeOutputQuestions(allQuestionsSupplier.get());

			// Validate current Question membership, marks and eligibility
			// using an independent draft. The real examination is unchanged.
			ExamBuilderDraft validationDraft = new ExamBuilderDraft(draft.getSubject());

			validationDraft.replaceWithGeneratedSelection(preview.result(), currentCorpus, lockedQuestionIds);

			return scope.equals(requireScope());

		} catch (RuntimeException failure) {

			// Missing authority, unavailable Questions or changed multipart
			// membership must prevent candidate acceptance.
			return false;
		}
	}

	private ContributorCorpusScope requireScope() {
		ContributorCorpusScope scope = Objects.requireNonNull(scopeSupplier.get(), "output scope");
		if (!scope.permitsOutput() || scope.subjectId() != draft.getSubject().getId()) {
			throw new IllegalStateException("Examination selection is unavailable in the current context.");
		}
		return scope;
	}

	private List<Question> resolveWholeQuestion(Question question) {
		ContributorCorpusScope scope;
		try {
			scope = requireScope();
		} catch (RuntimeException failure) {
			return List.of();
		}
		List<Question> cached = eligibleGroups.get(question.getId());
		if (cached != null) {
			return cached.stream().allMatch(scope::includesAnswer) ? cached : List.of();
		}
		List<Question> group = draft.eligibleWholeQuestion(section, question, getCorpus());

		// Reject the entire group if any constituent is already
		// reserved, including constituents hidden by Search filters.
		List<Question> resolved = group.stream().anyMatch(
				candidate -> lockedQuestionIds.contains(candidate.getId()) || !scope.includesAnswer(candidate))
						? List.of()
						: group;
		eligibleGroups.put(question.getId(), resolved);
		for (Question constituent : group) {
			eligibleGroups.put(constituent.getId(), resolved);
		}
		return resolved;
	}

	private boolean sameSourceGroup(Question first, Question second) {
		if (first.getId() == second.getId()) {
			return true;
		}
		if (first.getBooklet().getId() != second.getBooklet().getId()) {
			return false;
		}
		SourceQuestion firstSource = first.getSourceQuestion();
		SourceQuestion secondSource = second.getSourceQuestion();
		return firstSource != null && secondSource != null && firstSource.getId() == secondSource.getId();
	}

	private String unavailableReason(Question question) {
		if (draft.contains(question.getId())) {
			return "Already in this draft";
		}
		if (lockedQuestionIds.contains(question.getId())) {
			return "Committed for cohort " + cohortYear;
		}

		// A previously reserved constituent may have become part of
		// a different source group after a corpus correction.
		boolean groupReserved = getCorpus().stream().filter(candidate -> lockedQuestionIds.contains(candidate.getId()))
				.anyMatch(candidate -> sameSourceGroup(question, candidate));
		if (groupReserved) {
			return "Committed for cohort " + cohortYear;
		}
		return "Whole question unavailable";
	}

	private void updateSelectionSummary() {
		int count = 0;
		boolean valid = true;
		for (Question question : checkedQuestions.values()) {
			List<Question> group = resolveWholeQuestion(question);
			if (group.isEmpty()
					|| group.stream().anyMatch(candidate -> !checkedQuestions.containsKey(candidate.getId()))) {
				valid = false;
				continue;
			}

			// Count each top-level Question once, using its
			// first constituent as the group representative.
			if (group.getFirst().getId() == question.getId()) {
				count++;
			}
		}
		int marks = checkedQuestions.values().stream().mapToInt(Question::getMarks).sum();
		selectionSummary.setText("%d selected — %d %s".formatted(count, marks, marks == 1 ? "mark" : "marks"));
		Button addButton = (Button) getDialogPane().lookupButton(addButtonType);
		addButton.setDisable(randomTab.isSelected() || count == 0 || !valid);
		clearSelectionButton.setDisable(checkedQuestions.isEmpty());
	}
}
