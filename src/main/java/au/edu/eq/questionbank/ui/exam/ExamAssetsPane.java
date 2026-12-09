package au.edu.eq.questionbank.ui.exam;

import java.io.IOException;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

import au.edu.eq.questionbank.importer.legacy.LegacyBookletRequirement;
import au.edu.eq.questionbank.importer.legacy.LegacyMappedBookletRequirement;
import au.edu.eq.questionbank.model.AnswerFile;
import au.edu.eq.questionbank.model.Exam;
import au.edu.eq.questionbank.model.ExamAssetExpectations;
import au.edu.eq.questionbank.model.ExamBooklet;
import au.edu.eq.questionbank.model.ExamBookletQuestionFormat;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.repository.ExamMetadataOptionsRepository;
import au.edu.eq.questionbank.repository.assessment.SqliteAnswerWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteExamWriter;
import au.edu.eq.questionbank.ui.SaveShortcut;
import javafx.beans.binding.Bindings;
import javafx.event.EventHandler;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ContextMenu;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.MenuItem;
import javafx.scene.control.RadioButton;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.Toggle;
import javafx.scene.control.ToggleGroup;
import javafx.scene.control.Tooltip;
import javafx.scene.input.ContextMenuEvent;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.util.StringConverter;

/**
 * Presents the main-window Exam/Assets workspace for the current Working
 * Subject.
 * <p>
 * It provides the authoritative persisted Exam selection, lifecycle-safe
 * metadata correction, asset management and capture-booklet activation.
 */
public final class ExamAssetsPane extends VBox {

	private static final double EXAM_SELECTOR_MAX_WIDTH = 240.0;
	private static final double EXAM_SELECTOR_MIN_WIDTH = 120.0;
	private static final double ROW_SPACING = 4.0;
	private static final double SPACING = 8.0;
	private static final Insets SECTION_PADDING = new Insets(8);
	private static final String BORDER_STYLE = "-fx-border-color: #b0b0b0;-fx-border-width: 1;-fx-border-radius: 3;";
	private static final String HEADING_STYLE = "-fx-font-weight: bold;";
	private static final List<String> DEFAULT_BOOKLET_NAME_SUGGESTIONS = List.of("MCQ", "Paper 1", "Paper 2",
			"Topic Test");
	private static final String NO_ANSWER_BOOKLET = "No Answer Booklet";
	private static final String WORKSPACE_SECTION_STYLE = "-fx-border-color: #b0b0b0;" + "-fx-border-width: 1;"
			+ "-fx-border-radius: 3;";

	// Persistence and Exam correction.
	private final SqliteAnswerWriter answerWriter;
	private final ExamCorrectionHandler correctionHandler;
	private final SqliteExamWriter examWriter;
	private final ExamMetadataOptionsRepository optionsRepository;
	private boolean inspectionOnly;
	private final Button deleteExamButton = new Button("Delete Exam…");
	private Consumer<Exam> examDeletionHandler = _ -> {
	};

	// Asset selection and capture callbacks.
	private final Supplier<ExamBooklet> activeBookletSupplier;
	private final Consumer<AnswerFile> answerFileViewHandler;
	private final Consumer<ExamBooklet> bookletMetadataUpdatedHandler;
	private final Consumer<ExamBooklet> captureBookletHandler;
	private final Consumer<ExamBooklet> questionBookletViewHandler;

	// Asset creation and deletion callbacks.
	private final AnswerBookletCreationHandler answerBookletCreationHandler;
	private final Supplier<Path> answerBookletSourceChooser;
	private final Consumer<AnswerFile> answerFileDeleteHandler;
	private final Runnable examAssetPdfClearHandler;
	private Runnable legacyQuestionImportHandler = () -> {
	};
	private final QuestionBookletCreationHandler questionBookletCreationHandler;
	private final Consumer<ExamBooklet> questionBookletDeleteHandler;
	private final Supplier<Path> questionBookletSourceChooser;
	private final Runnable questionBookletSourcePreviewCloseHandler;
	private final Predicate<Path> questionBookletSourcePreviewHandler;

	// Exam and asset editing state.
	// Selecting an Exam while applying a preloaded Subject snapshot must not
	// trigger another synchronous SQLite read through the ordinary ComboBox
	// listener.
	private boolean applyingSubjectSnapshot;
	private boolean creatingNewExam;
	private QuestionBookletEditor editingBookletEditor;
	private boolean editingExamDetails;
	private Long lastLoadedExamId;
	private boolean legacyImportPending;
	private boolean legacyImportEnabled;
	private Long newExamReturnExamId;
	private PendingAnswerBookletEditor pendingAnswerBookletEditor;
	private PendingQuestionBookletEditor pendingQuestionBookletEditor;
	private boolean pendingQuestionBookletPreviewOpen;

	// Keep the persistence snapshot used to distinguish edited planning values from
	// the currently available asset counts.
	private ExamAssetExpectations selectedExamAssetExpectations;
	private Subject workingSubject;

	// Exam actions and Dashboard navigation.
	private Runnable corpusDashboardReturnHandler;
	private HBox examDetailsActionRow;
	private HBox newExamActionRow;

	// Controls and initial workflow state (initialisation order retained).
	private final ComboBox<Exam> examBox = new ComboBox<>();
	private final CheckBox legacyImportCheckBox = new CheckBox("Legacy import");
	private final Label stateLabel = new Label("State: —");
	private final ComboBox<String> providerField = new ComboBox<>();
	private final ComboBox<Integer> yearField = new ComboBox<>();
	private final Label yearValidation = new Label("Enter a four-digit year (1000–9999).");
	private final ComboBox<String> assessmentField = new ComboBox<>();
	private final VBox questionBookletsBox = new VBox(ROW_SPACING);
	private final VBox answerBookletsBox = new VBox(ROW_SPACING);
	private final Button editExamButton = new Button("Edit");
	private final Button cancelButton = new Button("Cancel");
	private final Button saveButton = SaveShortcut.create("Save", this, () -> this.editingExamDetails, () -> true);
	private final ToggleGroup questionBookletSelectionGroup = new ToggleGroup();
	private final Button useSelectedBookletButton = new Button("Use Selected Booklet for Capture");

	// Booklet labels from the selected Exam extend the standard reusable
	// suggestions.
	private List<String> bookletNameSuggestions = DEFAULT_BOOKLET_NAME_SUGGESTIONS;
	private final List<QuestionBookletEditor> questionBookletEditors = new ArrayList<>();
	private List<AnswerFile> availableAnswerFiles = List.of();
	private final Button addAnswerBookletButton = new Button("Add Answer Booklet");
	private final Button addQuestionBookletButton = new Button("Add Question Booklet");

	// A pending legacy preflight remains visible while the user creates the missing
	// authoritative Exam/booklet structure through the ordinary workspace controls.
	private final VBox legacyImportRequirementsBox = new VBox(ROW_SPACING);
	private final Button legacyImportRecheckButton = new Button("Recheck and Import");
	private final Button legacyImportCancelButton = new Button("Cancel Import");

	// Exam-level planning counts are distinct from each booklet's Expected
	// Questions value and are edited with the persisted Exam itself.
	private final TextField expectedAnswerBookletsField = new TextField();
	private final TextField expectedQuestionBookletsField = new TextField();
	private final List<Button> answerFileDeleteButtons = new ArrayList<>();
	private final Label legacyImportProgressLabel = new Label();
	private List<LegacyMappedBookletRequirement> legacyRequiredPapers = List.of();
	private Map<Long, String> selectedLegacyPaperCodes = Map.of();

	// New Exam is a workspace-level structural transaction. It reuses the existing
	// Exam Details controls but does not create another Subject selector.
	private final Button addNewExamButton = new Button("+");
	private final Button clearNewExamButton = new Button("Clear");
	private final Button cancelNewExamButton = new Button("Cancel");
	private final Button saveNewExamButton = SaveShortcut.create("Save Exam", this, () -> this.creatingNewExam,
			() -> true);
	private final Button returnToCorpusDashboardButton = new Button("Return to Corpus Dashboard");
	private Long assignedInspectionExamId;
	private Set<Long> visibleExamIds;
	private ExamVisibilityResolver visibleExamResolver;
	private Set<Long> coordinatorLockedExamIds = Set.of();
	private boolean subjectStructureReadOnly;
	private final Label inspectionStatusLabel = new Label();

	/**
	 * Creates the Exam/Assets workspace.
	 *
	 * @param examWriter                               authoritative Exam/booklet
	 *                                                 persistence
	 * @param answerWriter                             authoritative AnswerFile
	 *                                                 persistence
	 * @param optionsRepository                        reusable Exam metadata labels
	 * @param correctionHandler                        authoritative Exam metadata
	 *                                                 correction
	 * @param questionBookletDeleteHandler             deletes one persisted
	 *                                                 Question booklet
	 * @param questionBookletViewHandler               opens a Question booklet
	 *                                                 read-only
	 * @param answerFileDeleteHandler                  deletes one persisted Answer
	 *                                                 booklet
	 * @param answerFileViewHandler                    opens an Answer booklet
	 *                                                 read-only
	 * @param activeBookletSupplier                    current authoritative capture
	 *                                                 booklet
	 * @param captureBookletHandler                    activates a selected booklet
	 *                                                 for capture
	 * @param bookletMetadataUpdatedHandler            refreshes active capture
	 *                                                 state after booklet metadata
	 *                                                 correction
	 * @param answerBookletSourceChooser               chooses a source PDF for a
	 *                                                 new Answer booklet
	 * @param answerBookletCreationHandler             imports and persists the new
	 *                                                 Answer asset
	 * @param examAssetPdfClearHandler                 clears the displayed PDF when
	 *                                                 its Exam/Assets context is no
	 *                                                 longer current
	 * @param questionBookletSourceChooser             chooses a source PDF for a
	 *                                                 new Question booklet
	 * @param questionBookletSourcePreviewHandler      opens a selected,
	 *                                                 not-yet-persisted Question
	 *                                                 PDF for read-only inspection
	 * @param questionBookletSourcePreviewCloseHandler closes the temporary source
	 *                                                 preview and restores the
	 *                                                 previous PDF workspace
	 *                                                 document
	 * @param questionBookletCreationHandler           imports and persists a new
	 *                                                 Question booklet
	 * @throws NullPointerException if any argument is {@code null}
	 */
	public ExamAssetsPane(SqliteExamWriter examWriter, SqliteAnswerWriter answerWriter,
			ExamMetadataOptionsRepository optionsRepository, ExamCorrectionHandler correctionHandler,
			Consumer<ExamBooklet> questionBookletDeleteHandler, Consumer<ExamBooklet> questionBookletViewHandler,
			Consumer<AnswerFile> answerFileDeleteHandler, Consumer<AnswerFile> answerFileViewHandler,
			Runnable examAssetPdfClearHandler, Supplier<ExamBooklet> activeBookletSupplier,
			Consumer<ExamBooklet> captureBookletHandler, Consumer<ExamBooklet> bookletMetadataUpdatedHandler,
			Supplier<Path> answerBookletSourceChooser, AnswerBookletCreationHandler answerBookletCreationHandler,
			Supplier<Path> questionBookletSourceChooser, Predicate<Path> questionBookletSourcePreviewHandler,
			Runnable questionBookletSourcePreviewCloseHandler,
			QuestionBookletCreationHandler questionBookletCreationHandler) {
		if (examWriter == null) {
			throw new NullPointerException("examWriter");
		}
		if (answerWriter == null) {
			throw new NullPointerException("answerWriter");
		}
		if (optionsRepository == null) {
			throw new NullPointerException("optionsRepository");
		}
		if (correctionHandler == null) {
			throw new NullPointerException("correctionHandler");
		}
		if (questionBookletDeleteHandler == null) {
			throw new NullPointerException("questionBookletDeleteHandler");
		}
		if (questionBookletViewHandler == null) {
			throw new NullPointerException("questionBookletViewHandler");
		}
		if (answerFileDeleteHandler == null) {
			throw new NullPointerException("answerFileDeleteHandler");
		}
		if (answerFileViewHandler == null) {
			throw new NullPointerException("answerFileViewHandler");
		}
		if (examAssetPdfClearHandler == null) {
			throw new NullPointerException("examAssetPdfClearHandler");
		}
		if (activeBookletSupplier == null) {
			throw new NullPointerException("activeBookletSupplier");
		}
		if (captureBookletHandler == null) {
			throw new NullPointerException("captureBookletHandler");
		}
		if (bookletMetadataUpdatedHandler == null) {
			throw new NullPointerException("bookletMetadataUpdatedHandler");
		}
		if (answerBookletSourceChooser == null) {
			throw new NullPointerException("answerBookletSourceChooser");
		}
		if (answerBookletCreationHandler == null) {
			throw new NullPointerException("answerBookletCreationHandler");
		}
		if (questionBookletSourceChooser == null) {
			throw new NullPointerException("questionBookletSourceChooser");
		}
		if (questionBookletCreationHandler == null) {
			throw new NullPointerException("questionBookletCreationHandler");
		}
		if (questionBookletSourcePreviewHandler == null) {
			throw new NullPointerException("questionBookletSourcePreviewHandler");
		}
		if (questionBookletSourcePreviewCloseHandler == null) {
			throw new NullPointerException("questionBookletSourcePreviewCloseHandler");
		}
		this.examWriter = examWriter;
		this.answerWriter = answerWriter;
		this.optionsRepository = optionsRepository;
		this.correctionHandler = correctionHandler;
		this.questionBookletDeleteHandler = questionBookletDeleteHandler;
		this.questionBookletViewHandler = questionBookletViewHandler;
		this.answerFileDeleteHandler = answerFileDeleteHandler;
		this.answerFileViewHandler = answerFileViewHandler;
		this.examAssetPdfClearHandler = examAssetPdfClearHandler;
		this.activeBookletSupplier = activeBookletSupplier;
		this.captureBookletHandler = captureBookletHandler;
		this.bookletMetadataUpdatedHandler = bookletMetadataUpdatedHandler;

		// Source selection and managed PDF import are application responsibilities;
		// this pane coordinates only the editing transaction.
		this.questionBookletSourceChooser = questionBookletSourceChooser;
		this.questionBookletCreationHandler = questionBookletCreationHandler;

		// Native source selection and managed-file persistence remain
		// application-owned; this pane owns only the Exam/Assets editing workflow.
		this.answerBookletSourceChooser = answerBookletSourceChooser;
		this.answerBookletCreationHandler = answerBookletCreationHandler;

		// Preview and deletion both cross the application-owned persistence/PDF
		// boundary; the pane only exposes the user's structural intent.
		this.questionBookletSourcePreviewHandler = questionBookletSourcePreviewHandler;
		this.questionBookletSourcePreviewCloseHandler = questionBookletSourcePreviewCloseHandler;
		configureControls();
		buildContent();
		setId("exam-assets-workspace");
		setSpacing(SPACING);
	}

	/**
	 * Publishes a persistence-derived Subject snapshot when it belongs to the
	 * current Working Subject.
	 *
	 * @param snapshot authoritative Exam and booklet data
	 * @throws NullPointerException if snapshot is null
	 */
	public void applySubjectSnapshot(SubjectSnapshot snapshot) {
		if (snapshot == null) {
			throw new NullPointerException("snapshot");
		}
		if (!Objects.equals(workingSubject, snapshot.subject())) {
			return;
		}
		applyingSubjectSnapshot = true;
		try {
			examBox.getSelectionModel().clearSelection();
			examBox.getItems().clear();
			clearSelectedExam();
			refreshMetadataOptions();

			// Assignment mode exposes only the Exam that the
			// contributor is currently authorised to work on.
			List<Exam> visibleExams = snapshot.exams().stream()
					.filter(exam -> visibleExamIds == null || visibleExamIds.contains(exam.getId()))
					.filter(exam -> assignedInspectionExamId == null
							|| exam.getId() == assignedInspectionExamId.longValue())
					.toList();
			examBox.getItems().setAll(visibleExams);
			ExamSnapshot selectedExam = snapshot.selectedExam();
			if (selectedExam != null
					&& visibleExams.stream().anyMatch(exam -> exam.getId() == selectedExam.exam().getId())) {
				examBox.getSelectionModel().select(selectedExam.exam());
				applyExamSnapshot(selectedExam);
			}
			examBox.setDisable(assignedInspectionExamId != null);
			updateAddNewExamState();
		} finally {
			applyingSubjectSnapshot = false;
		}
	}

	/**
	 * Immediately removes presentation belonging to the previous Working Subject
	 * while its replacement persistence snapshot is loading.
	 *
	 * @param subject newly accepted Working Subject, or {@code null}
	 */
	public void beginSubjectRefresh(Subject subject) {
		creatingNewExam = false;
		newExamReturnExamId = null;
		workingSubject = subject;

		// A legacy workbook preflight belongs to exactly one Working Subject. Never
		// carry its unresolved Exam identities into another Subject.
		clearLegacyImportRequirements();
		restoreNormalExamPresentation();
		applyingSubjectSnapshot = true;
		try {

			// Old Subject data must disappear immediately rather than remain visible while
			// the replacement snapshot is being loaded.
			examBox.getSelectionModel().clearSelection();
			examBox.getItems().clear();
			clearSelectedExam();
			refreshMetadataOptions();
			updateAddNewExamState();
		} finally {
			applyingSubjectSnapshot = false;
		}
	}

	/**
	 * Removes any Dashboard return operation from this Exam/Assets session.
	 */
	public void clearCorpusDashboardReturnHandler() {

		// Ordinary Exam/Assets entry must never retain a callback belonging to an
		// earlier Dashboard correction session.
		corpusDashboardReturnHandler = null;
		updateCorpusDashboardReturnState();
	}

	/**
	 * Clears the pending legacy workbook workflow without changing any saved
	 * examination assets or Paper identities.
	 */
	public void clearLegacyImportRequirements() {
		legacyImportPending = false;
		legacyRequiredPapers = List.of();
		legacyImportRequirementsBox.getChildren().clear();
		legacyImportRequirementsBox.setVisible(false);
		legacyImportRequirementsBox.setManaged(false);
		legacyImportRecheckButton.setOnAction(null);
		legacyImportCancelButton.setOnAction(null);
		for (QuestionBookletEditor editor : questionBookletEditors) {
			editor.refreshLegacyPaperChoices();
		}
		updateAddNewExamState();
		updateQuestionBookletAddState();
		refreshQuestionBookletActionStates();
		updateUseSelectedBookletState();
	}

	/**
	 * Reports whether Exam / Assets currently owns unsaved structural work that
	 * must be saved or cancelled before navigation may leave the workspace.
	 *
	 * @return {@code true} while a structural transaction is active
	 */
	public boolean hasPendingStructuralWork() {

		// Expose only the navigation decision; ownership of the actual transaction
		// remains inside ExamAssetsPane.
		return structuralTransactionActive();
	}

	/**
	 * Reports whether the current workspace session prohibits structural
	 * modification and capture activation independently of ordinary authority.
	 *
	 * @return true during an explicit read-only inspection session
	 */
	public boolean isInspectionOnly() {
		return inspectionOnly;
	}

	/**
	 * Loads all persistence data needed for the initial Exam/Assets presentation of
	 * one Subject without touching JavaFX controls.
	 *
	 * @param subject Working Subject, or {@code null}
	 * @return immutable persistence snapshot
	 * @throws SQLException if the Exam hierarchy cannot be read
	 */
	public SubjectSnapshot loadSubjectSnapshot(Subject subject) throws SQLException {
		return loadSubjectSnapshot(subject, null);
	}

	/**
	 * Reloads the persisted Exams belonging to the current Working Subject for
	 * ordinary Exam / Assets navigation.
	 *
	 * <p>
	 * An explicit ordinary workspace entry ends any previous inspection-only
	 * session. Persisted structural authority continues to apply.
	 *
	 * @param subject authoritative application Subject, or {@code null}
	 * @throws SQLException if Exam persistence cannot be read
	 */
	public void refresh(Subject subject) throws SQLException {
		Long previousExamId = creatingNewExam || examBox.getValue() == null ? null
				: Long.valueOf(examBox.getValue().getId());
		inspectionOnly = false;
		creatingNewExam = false;
		newExamReturnExamId = null;
		workingSubject = subject;
		restoreNormalExamPresentation();

		// Direct workspace entry uses the same snapshot contract as asynchronous
		// Working Subject publication.
		applySubjectSnapshot(loadSubjectSnapshot(subject, previousExamId));
	}

	/**
	 * Makes an explicit return to the Corpus Dashboard available after structural
	 * correction.
	 *
	 * @param handler operation that reloads and reopens the Dashboard
	 */
	public void setCorpusDashboardReturnHandler(Runnable handler) {
		if (handler == null) {
			throw new NullPointerException("handler");
		}

		// Presence of this callback identifies Exam/Assets as a Dashboard-launched
		// correction session rather than an ordinary workspace visit.
		corpusDashboardReturnHandler = handler;
		updateCorpusDashboardReturnState();
	}

	/**
	 * Supplies the application-owned legacy Question metadata intake action.
	 *
	 * @param handler action that enters the existing legacy import workflow
	 * @throws NullPointerException if {@code handler} is {@code null}
	 */
	public void setLegacyQuestionImportHandler(Runnable handler) {
		if (handler == null) {
			throw new NullPointerException("handler");
		}
		legacyQuestionImportHandler = handler;
	}

	/**
	 * Controls whether new legacy Excel imports can be started from this pane.
	 * Existing imported data and pending import work are unaffected.
	 *
	 * @param enabled whether the application-wide option is enabled
	 */
	public void setLegacyImportEnabled(boolean enabled) {
		legacyImportEnabled = enabled;
		if (!enabled) {
			legacyImportCheckBox.setSelected(false);
		}
		updateAddNewExamState();
	}

	/**
	 * Configures structural ownership before loading the Exam Assets workspace from
	 * persistence.
	 *
	 * <p>
	 * Externally authoritative Subjects and locked Exams may be inspected but their
	 * structural metadata and assets may not be changed. An active contributor
	 * assignment additionally restricts the visible Exam catalogue to its assigned
	 * Exam.
	 *
	 * @param readOnlySubject whether the Subject is externally owned
	 * @param lockedExamIds   local identifiers of coordinator-locked Exams
	 * @param assignedExamId  assigned local Exam ID, or null outside contributor
	 *                        assignment mode
	 * @throws NullPointerException     if lockedExamIds or an element is null
	 * @throws IllegalArgumentException if assignedExamId is not positive
	 */
	public void setStructureAuthority(boolean readOnlySubject, Set<Long> lockedExamIds, Long assignedExamId) {
		setStructureAuthority(readOnlySubject, lockedExamIds, assignedExamId, null);
	}

	/**
	 * Configures structural ownership and exact Exam visibility before loading the
	 * workspace.
	 *
	 * @param readOnlySubject whether the Subject is externally owned
	 * @param lockedExamIds   local identifiers of coordinator-locked Exams
	 * @param assignedExamId  assigned local Exam ID, or null outside contributor
	 *                        assignment mode
	 * @param visibleExamIds  exact visible local Exam IDs, or null for
	 *                        compatibility with unrestricted callers
	 * @throws NullPointerException     if a supplied set or element is null
	 * @throws IllegalArgumentException if an Exam ID is not positive or the
	 *                                  assigned Exam is outside the visible set
	 */
	public void setStructureAuthority(boolean readOnlySubject, Set<Long> lockedExamIds, Long assignedExamId,
			Set<Long> visibleExamIds) {
		Objects.requireNonNull(lockedExamIds, "lockedExamIds");
		if (assignedExamId != null && assignedExamId < 1) {
			throw new IllegalArgumentException("Assigned Exam ID must be positive");
		}
		coordinatorLockedExamIds = Set.copyOf(lockedExamIds);
		this.visibleExamIds = visibleExamIds == null ? null : Set.copyOf(visibleExamIds);
		if (this.visibleExamIds != null && this.visibleExamIds.stream().anyMatch(id -> id < 1)) {
			throw new IllegalArgumentException("Visible Exam IDs must be positive");
		}
		if (assignedExamId != null && this.visibleExamIds != null && !this.visibleExamIds.contains(assignedExamId)) {
			throw new IllegalArgumentException("Assigned Exam must belong to the visible corpus");
		}
		assignedInspectionExamId = assignedExamId;
		subjectStructureReadOnly = readOnlySubject || assignedExamId != null;
	}

	/**
	 * Supplies fresh corpus visibility for direct Exam correction operations.
	 *
	 * @param resolver persistence-backed authority resolver, or {@code null} to use
	 *                 the latest configured snapshot
	 */
	public void setVisibleExamResolver(ExamVisibilityResolver resolver) {
		visibleExamResolver = resolver;
	}

	/**
	 * Opens Exam / Assets on one persisted Exam and optionally selects one of its
	 * Question booklets for ordinary management or capture navigation.
	 *
	 * <p>
	 * All persisted structural ownership and capture restrictions continue to
	 * apply.
	 *
	 * @param subject   authoritative Working Subject
	 * @param examId    persisted Exam identity
	 * @param bookletId persisted Question-booklet identity, or {@code null} for
	 *                  Exam-wide correction
	 * @throws SQLException             if Exam persistence cannot be read
	 * @throws NullPointerException     if Subject is null
	 * @throws IllegalArgumentException if an identity is invalid or does not belong
	 *                                  to the supplied Subject or Exam, or is
	 *                                  outside current corpus authority
	 */
	public void showForCorrection(Subject subject, long examId, Long bookletId) throws SQLException {
		openSelectedExamAssets(subject, examId, bookletId, ExamAssetsEntryMode.CORRECTION);
	}

	/**
	 * Opens the selected Dashboard Exam in the workspace mode permitted by its
	 * persisted lifecycle and configured corpus authority.
	 *
	 * <p>
	 * Editable coordinator Exams enter ordinary management. Completed Exams,
	 * coordinator-locked Exams, contributor Exams and externally authoritative
	 * Subjects enter inspection-only mode.
	 *
	 * @param subject   authoritative Working Subject
	 * @param examId    persisted Exam identity
	 * @param bookletId persisted Question-booklet identity, or {@code null} for
	 *                  Exam-wide navigation
	 * @throws SQLException             if Exam persistence cannot be read
	 * @throws NullPointerException     if Subject is null
	 * @throws IllegalArgumentException if an identity is invalid or does not belong
	 *                                  to the supplied Subject or Exam, or is
	 *                                  outside current corpus authority
	 * @throws IllegalStateException    if structural work is pending
	 */
	public void showForDashboardSelection(Subject subject, long examId, Long bookletId) throws SQLException {
		if (structuralTransactionActive()) {
			throw new IllegalStateException("Finish or cancel the current structural work before opening Exam assets.");
		}
		openSelectedExamAssets(subject, examId, bookletId, ExamAssetsEntryMode.DASHBOARD);
	}

	/**
	 * Opens a persisted Exam and its managed assets for read-only inspection.
	 *
	 * <p>
	 * Structural modification, Exam creation, legacy import and capture activation
	 * remain unavailable throughout this workspace session, independently of the
	 * user's ordinary capture or editing authority. Existing corpus visibility
	 * restrictions continue to apply.
	 *
	 * @param subject   authoritative Working Subject
	 * @param examId    persisted Exam identity
	 * @param bookletId persisted Question-booklet identity, or {@code null} for
	 *                  Exam-wide inspection
	 * @throws SQLException             if Exam persistence cannot be read
	 * @throws NullPointerException     if Subject is null
	 * @throws IllegalArgumentException if an identity is invalid or does not belong
	 *                                  to the supplied Subject or Exam, or is
	 *                                  outside current corpus authority
	 * @throws IllegalStateException    if structural work is pending
	 */
	public void showForInspection(Subject subject, long examId, Long bookletId) throws SQLException {
		if (structuralTransactionActive()) {
			throw new IllegalStateException(
					"Finish or cancel the current structural work before inspecting Exam assets.");
		}
		openSelectedExamAssets(subject, examId, bookletId, ExamAssetsEntryMode.INSPECTION);
	}

	/**
	 * Opens Exam / Assets with ordinary creation and optional Legacy import for one
	 * authoritative Subject. The compact + control starts the chosen workflow.
	 *
	 * @param subject Subject that will own the new Exam
	 * @throws SQLException          if the Subject's existing Exam hierarchy cannot
	 *                               be loaded
	 * @throws NullPointerException  if {@code subject} is {@code null}
	 * @throws IllegalStateException if the New Exam transaction cannot be started
	 */
	public void showForNewExam(Subject subject) throws SQLException {
		if (subject == null) {
			throw new NullPointerException("subject");
		}

		// Dashboard onboarding must not acquire the ordinary creation transaction
		// before the user can choose Legacy import, including for an empty Subject.
		refresh(subject);
		if (!canBeginNewExam()) {
			throw new IllegalStateException("A new Exam cannot be started while structural work is pending.");
		}
		legacyImportCheckBox.setSelected(false);
	}

	/**
	 * Presents unresolved Question-booklet identities reported by legacy workbook
	 * preflight.
	 *
	 * @param syllabusName  historical syllabus used by the workbook
	 * @param workbookPath  selected legacy workbook
	 * @param requirements  unresolved authoritative booklet identities
	 * @param recheckAction reruns preflight and imports when everything resolves
	 * @param cancelAction  abandons the pending legacy import
	 * @throws NullPointerException     if any argument is {@code null}
	 * @throws IllegalArgumentException if {@code syllabusName} is blank or
	 *                                  {@code requirements} is empty
	 */
	public void showLegacyImportRequirements(String syllabusName, Path workbookPath,
			List<LegacyBookletRequirement> requirements, Runnable recheckAction, Runnable cancelAction) {
		if (syllabusName == null) {
			throw new NullPointerException("syllabusName");
		}
		if (workbookPath == null) {
			throw new NullPointerException("workbookPath");
		}
		if (requirements == null) {
			throw new NullPointerException("requirements");
		}
		if (recheckAction == null) {
			throw new NullPointerException("recheckAction");
		}
		if (cancelAction == null) {
			throw new NullPointerException("cancelAction");
		}
		if (syllabusName.isBlank()) {
			throw new IllegalArgumentException("syllabusName must not be blank");
		}
		if (requirements.isEmpty()) {
			throw new IllegalArgumentException("requirements must not be empty");
		}
		legacyImportPending = true;
		Label heading = new Label("LEGACY IMPORT");
		heading.setStyle(HEADING_STYLE);
		Path filename = workbookPath.getFileName();
		Label context = new Label("Syllabus: " + syllabusName + "\nWorkbook: "
				+ (filename == null ? workbookPath.toString() : filename.toString()));
		context.setWrapText(true);
		Label instruction = new Label(
				"""
						Each requirement below must match a saved Question booklet by Provider, Year and booklet Name exactly.

						If its PDF is already present under a different Name, edit that existing booklet rather than adding another copy.

						Recheck and Import validates the saved Exam/Assets again and imports the Question metadata immediately once every requirement is satisfied.
						""");
		instruction.setId("exam-assets-legacy-import-instruction");
		instruction.setWrapText(true);
		VBox requirementRows = new VBox(ROW_SPACING);
		for (int index = 0; index < requirements.size(); index++) {
			LegacyBookletRequirement requirement = requirements.get(index);
			Label row = new Label(
					requirement.providerName() + " " + requirement.year() + " — " + requirement.bookletName());
			row.setId("exam-assets-legacy-import-requirement-" + index);
			row.setWrapText(true);
			requirementRows.getChildren().add(row);
		}
		Region actionSpacer = new Region();
		HBox.setHgrow(actionSpacer, Priority.ALWAYS);
		HBox actions = new HBox(SPACING, legacyImportCancelButton, actionSpacer, legacyImportRecheckButton);

		// Recheck performs no implicit structure creation. It reads saved Exam/Assets
		// again and imports only when every listed identity can be resolved.
		legacyImportRecheckButton.setOnAction(_ -> {
			if (canRecheckLegacyQuestionImport()) {
				recheckAction.run();
			}
		});
		legacyImportCancelButton.setOnAction(_ -> cancelAction.run());
		legacyImportRequirementsBox.getChildren().setAll(heading, context, instruction, requirementRows, actions);
		legacyImportRequirementsBox.setVisible(true);
		legacyImportRequirementsBox.setManaged(true);
		updateUseSelectedBookletState();
	}

	/**
	 * Presents the workbook-required Papers for the confirmed Exams.
	 *
	 * <p>
	 * The compact import footer stays visible while the user scrolls through saved
	 * Exam assets. Individual Paper links are edited in the corresponding Question
	 * Booklet rows rather than duplicated in the footer.
	 *
	 * @param syllabusName  historical syllabus
	 * @param workbookPath  retained workbook
	 * @param requirements  complete workbook Paper requirements
	 * @param recheckAction reloads and validates saved Paper links
	 * @param cancelAction  abandons the pending import
	 */
	public void showMappedLegacyImportRequirements(String syllabusName, Path workbookPath,
			List<LegacyMappedBookletRequirement> requirements, Runnable recheckAction, Runnable cancelAction) {
		Objects.requireNonNull(syllabusName, "syllabusName");
		Objects.requireNonNull(workbookPath, "workbookPath");
		Objects.requireNonNull(requirements, "requirements");
		Objects.requireNonNull(recheckAction, "recheckAction");
		Objects.requireNonNull(cancelAction, "cancelAction");
		if (syllabusName.isBlank() || requirements.isEmpty()) {
			throw new IllegalArgumentException("A syllabus and at least one Paper are required");
		}
		legacyImportPending = true;
		legacyRequiredPapers = List.copyOf(requirements);
		Label heading = new Label("LEGACY IMPORT");
		heading.setStyle(HEADING_STYLE);
		heading.setMinWidth(Region.USE_PREF_SIZE);
		Label context = new Label("Syllabus: " + syllabusName + "  |  Workbook: " + workbookPath.getFileName());
		context.setWrapText(true);
		context.setMinWidth(0);
		context.setTooltip(new Tooltip("Workbook: " + workbookPath));
		HBox headingRow = new HBox(SPACING, heading, context);
		HBox.setHgrow(context, Priority.ALWAYS);
		Label instructions = new Label(
				"Link each required Paper to a saved Question booklet, then choose Recheck and Import.");
		instructions.setId("exam-assets-legacy-import-instruction");
		instructions.setWrapText(true);
		instructions
				.setTooltip(new Tooltip("Select the confirmed Exam above. Add a Question booklet for a missing PDF, "
						+ "or use Save Paper Link on an existing booklet. "
						+ "Linked Papers are removed from the other available choices. "
						+ "Booklet names can be edited independently of their Paper links."));
		legacyImportProgressLabel.setId("exam-assets-legacy-import-progress");
		legacyImportProgressLabel.setWrapText(true);
		Region spacer = new Region();
		HBox.setHgrow(spacer, Priority.ALWAYS);
		HBox actions = new HBox(SPACING, legacyImportCancelButton, spacer, legacyImportRecheckButton);
		legacyImportRecheckButton.setOnAction(_ -> {
			if (canRecheckLegacyQuestionImport()) {
				recheckAction.run();
			}
		});
		legacyImportCancelButton.setOnAction(_ -> cancelAction.run());

		// The fixed footer shows only actionable summary information; saved
		// Question Booklet rows already expose the individual Legacy Paper links.
		legacyImportRequirementsBox.getChildren().setAll(headingRow, instructions, legacyImportProgressLabel, actions);
		legacyImportRequirementsBox.setVisible(true);
		legacyImportRequirementsBox.setManaged(true);
		for (QuestionBookletEditor editor : questionBookletEditors) {
			editor.refreshLegacyPaperChoices();
		}
		refreshLegacyImportPresentation();
		updateAddNewExamState();
		updateQuestionBookletAddState();
		refreshQuestionBookletActionStates();
		updateUseSelectedBookletState();
	}

	private void applyExamSnapshot(ExamSnapshot snapshot) {
		Exam exam = snapshot.exam();
		selectedLegacyPaperCodes = snapshot.legacyPaperCodes();

		// Authoritative Exam metadata also repairs the local reusable suggestion cache.
		rememberPersistedExamMetadata(exam);
		stateLabel.setText("State: " + exam.getCaptureState());
		String providerName = exam.getProvider().getName();
		providerField.setValue(providerName);
		providerField.getEditor().setText(providerName);
		if (!yearField.getItems().contains(exam.getYear())) {

			// Historical years remain valid even when outside the standard suggestion
			// window.
			yearField.getItems().add(exam.getYear());
		}
		yearField.setValue(exam.getYear());
		String assessmentName = exam.getName();
		assessmentField.setValue(assessmentName);
		assessmentField.getEditor().setText(assessmentName);
		selectedExamAssetExpectations = snapshot.assetExpectations();
		expectedQuestionBookletsField
				.setText(formatExpectedAssetCount(selectedExamAssetExpectations.expectedQuestionBookletCount()));
		expectedAnswerBookletsField
				.setText(formatExpectedAssetCount(selectedExamAssetExpectations.expectedAnswerFileCount()));
		List<ExamBooklet> booklets = snapshot.booklets().stream().map(BookletSnapshot::booklet).toList();
		refreshBookletNameSuggestions(booklets);
		availableAnswerFiles = snapshot.answerFiles();
		answerFileDeleteButtons.clear();
		if (snapshot.booklets().isEmpty()) {
			questionBookletsBox.getChildren().setAll(new Label("No Question booklets recorded."));
		} else {
			List<Node> rows = new ArrayList<>();
			for (BookletSnapshot bookletSnapshot : snapshot.booklets()) {

				// All persistence was completed before publication; row construction is
				// JavaFX-only.
				rows.add(createQuestionBookletRow(bookletSnapshot.booklet(), bookletSnapshot.assignedAnswerFile()));
			}
			questionBookletsBox.getChildren().setAll(rows);
		}
		if (availableAnswerFiles.isEmpty()) {
			answerBookletsBox.getChildren().setAll(new Label("No Answer booklets recorded."));
		} else {
			answerBookletsBox.getChildren()
					.setAll(availableAnswerFiles.stream().map(this::createAnswerFileRow).toList());
		}
		setExamDetailsEditing(false);

		// Record the actual Exam loaded, independently of transient
		// ComboBox selection clearing during a persistence refresh.
		lastLoadedExamId = exam.getId();
		refreshLegacyImportPresentation();
	}

	private boolean assetExpectationsChanged() {
		if (selectedExamAssetExpectations == null) {
			return false;
		}

		// Compare editor text with the authoritative nullable planning values. Invalid
		// edited text still counts as dirty so Save can report its validation error.
		return !expectedQuestionBookletsField.getText().strip()
				.equals(formatExpectedAssetCount(selectedExamAssetExpectations.expectedQuestionBookletCount()))
				|| !expectedAnswerBookletsField.getText().strip()
						.equals(formatExpectedAssetCount(selectedExamAssetExpectations.expectedAnswerFileCount()));
	}

	private void beginAnswerBookletAdd() {
		Exam exam = examBox.getValue();
		if (!canBeginAnswerBookletAdd(exam)) {
			return;
		}

		// The existing Exam asset is no longer the user's current preview context once
		// an add workflow starts. Clear before opening the native chooser so the change
		// is immediate and any pending asynchronous load is invalidated.
		examAssetPdfClearHandler.run();
		Path sourcePath = answerBookletSourceChooser.get();
		if (sourcePath == null) {

			// Cancelling the native chooser leaves the workspace unchanged.
			return;
		}
		beginAnswerBookletAdd(sourcePath);
	}

	private void beginAnswerBookletAdd(Path sourcePath) {
		if (sourcePath == null) {
			throw new NullPointerException("sourcePath");
		}
		Exam exam = examBox.getValue();
		if (!canBeginAnswerBookletAdd(exam)) {
			return;
		}
		pendingAnswerBookletEditor = new PendingAnswerBookletEditor(exam, sourcePath);

		// Replace the empty-state label rather than displaying it beside a genuine
		// pending Answer asset.
		if (availableAnswerFiles.isEmpty()) {
			answerBookletsBox.getChildren().clear();
		}
		answerBookletsBox.getChildren().add(pendingAnswerBookletEditor.createRow());

		// A pending structural asset transaction owns the selected Exam until it is
		// either saved or cancelled.
		updateAnswerBookletAddState();

		// Starting an Answer asset also disables the competing Question-asset action.
		updateQuestionBookletAddState();
		refreshQuestionBookletActionStates();
		updateUseSelectedBookletState();
		editExamButton.setDisable(true);
		examBox.setDisable(true);
	}

	private void beginExamDetailsEdit() {
		Exam selectedExam = examBox.getValue();
		if (isStructureReadOnly(selectedExam)) {
			return;
		}

		// Restore authoritative values before beginning the edit.
		providerField.setValue(selectedExam.getProvider().getName());
		providerField.getEditor().setText(selectedExam.getProvider().getName());
		yearField.setValue(selectedExam.getYear());
		assessmentField.setValue(selectedExam.getName());
		assessmentField.getEditor().setText(selectedExam.getName());
		if (selectedExamAssetExpectations != null) {
			expectedQuestionBookletsField
					.setText(formatExpectedAssetCount(selectedExamAssetExpectations.expectedQuestionBookletCount()));
			expectedAnswerBookletsField
					.setText(formatExpectedAssetCount(selectedExamAssetExpectations.expectedAnswerFileCount()));
		}
		setExamDetailsEditing(true);
	}

	private void beginNewExam() {
		if (!canBeginNewExam()) {
			return;
		}

		// A new Exam has no source document. Also invalidate any pending preview
		// load before entering the transaction, including when it is later cancelled.
		examAssetPdfClearHandler.run();
		Exam selectedExam = examBox.getValue();
		newExamReturnExamId = selectedExam == null ? null : Long.valueOf(selectedExam.getId());
		creatingNewExam = true;

		// Remove the persisted Exam selection before exposing blank metadata fields.
		// The existing Exam catalogue remains loaded so Cancel can restore the prior
		// row.
		examBox.getSelectionModel().clearSelection();
		clearSelectedExam();
		showNewExamPresentation();

		// Dashboard return remains visible for a Dashboard-launched New Exam session
		// but
		// cannot abandon the active structural transaction.
		updateCorpusDashboardReturnState();
	}

	private void beginQuestionBookletAdd() {
		Exam exam = examBox.getValue();
		if (!canBeginQuestionBookletAdd(exam)) {
			return;
		}

		// Clear whichever Exam asset is displayed before source selection. A selected
		// Question source may subsequently open as the new read-only preview.
		examAssetPdfClearHandler.run();
		Path sourcePath = questionBookletSourceChooser.get();
		if (sourcePath == null) {

			// Cancelling native source selection leaves persistence and UI unchanged.
			return;
		}
		beginQuestionBookletAdd(sourcePath);
	}

	private void beginQuestionBookletAdd(Path sourcePath) {
		if (sourcePath == null) {
			throw new NullPointerException("sourcePath");
		}
		Exam exam = examBox.getValue();
		if (!canBeginQuestionBookletAdd(exam)) {
			return;
		}
		pendingQuestionBookletEditor = new PendingQuestionBookletEditor(exam, sourcePath);
		if (questionBookletEditors.isEmpty()) {

			// Remove the empty-state message before presenting a genuine pending asset.
			questionBookletsBox.getChildren().clear();
		}
		questionBookletsBox.getChildren().add(pendingQuestionBookletEditor.createRow());

		// Only one structural transaction may own the Exam at a time.
		updateQuestionBookletAddState();
		updateAnswerBookletAddState();
		refreshQuestionBookletActionStates();
		updateUseSelectedBookletState();
		editExamButton.setDisable(true);
		examBox.setDisable(true);

		// Open the selected source immediately so the user can inspect the booklet and
		// enter the total Expected Questions while looking at the actual PDF. This is
		// preview-only; the source does not become a persisted Exam asset until Save.
		pendingQuestionBookletPreviewOpen = questionBookletSourcePreviewHandler.test(sourcePath);
	}

	private void beginSelectedExamCreationAction() {
		if (!canBeginNewExam()) {
			return;
		}
		if (legacyImportEnabled && legacyImportCheckBox.isSelected()) {
			legacyQuestionImportHandler.run();
		} else {
			beginNewExam();
		}
	}

	private void buildContent() {
		HBox existingExamControls = new HBox(SPACING, stateLabel, examBox);
		existingExamControls.setId("exam-assets-existing-exam-controls");
		existingExamControls.setAlignment(Pos.CENTER_LEFT);
		HBox.setHgrow(examBox, Priority.ALWAYS);
		HBox examCreationControls = new HBox(SPACING, addNewExamButton, legacyImportCheckBox);
		examCreationControls.setId("exam-assets-exam-creation-controls");
		examCreationControls.setAlignment(Pos.CENTER_LEFT);
		Region examControlSpacer = new Region();
		HBox.setHgrow(examControlSpacer, Priority.ALWAYS);
		HBox examSelectorRow = new HBox(SPACING, existingExamControls, examControlSpacer, examCreationControls);
		examSelectorRow.setId("exam-assets-exam-selector-row");
		examSelectorRow.setAlignment(Pos.CENTER_LEFT);
		VBox examDetails = createExamDetailsSection();
		newExamActionRow = createNewExamActionRow();
		VBox examContent = new VBox(ROW_SPACING, examSelectorRow, examDetails, newExamActionRow);
		VBox examSection = createWorkspaceSection("exam-assets-exam-section", "EXAM", null, examContent);
		VBox questionBooklets = createQuestionBookletsSection();
		VBox answerBooklets = createAnswerBookletsSection();

		// Dashboard return is navigation, so keep it outside the scroll pane.
		HBox dashboardNavigation = new HBox(returnToCorpusDashboardButton);
		dashboardNavigation.setId("exam-assets-dashboard-navigation");
		dashboardNavigation.visibleProperty().bind(returnToCorpusDashboardButton.visibleProperty());
		dashboardNavigation.managedProperty().bind(returnToCorpusDashboardButton.managedProperty());

		// Inspection authority remains visible while the asset hierarchy scrolls.
		// Ordinary management must not reserve space for an unused explanation.
		inspectionStatusLabel.setId("exam-assets-inspection-status");
		inspectionStatusLabel.setStyle(HEADING_STYLE);
		inspectionStatusLabel.setWrapText(true);
		inspectionStatusLabel.setMinWidth(0);
		inspectionStatusLabel.setMaxWidth(Double.MAX_VALUE);
		inspectionStatusLabel.setVisible(false);
		inspectionStatusLabel.setManaged(false);

		// Only the Exam and booklet sections scroll. Adding a saved booklet
		// must never push the pending-import controls out of view.
		VBox body = new VBox(ROW_SPACING, examSection, questionBooklets, answerBooklets);
		body.setId("exam-assets-scroll-content");
		body.setFillWidth(true);
		ScrollPane bodyScroll = new ScrollPane(body);
		bodyScroll.setId("exam-assets-body-scroll");
		bodyScroll.setFitToWidth(true);
		bodyScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
		bodyScroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
		bodyScroll.setMinHeight(0);
		VBox.setVgrow(bodyScroll, Priority.ALWAYS);

		// The pending-import footer is a sibling of the structural scroll pane.
		// Visible/managed state is already maintained by the import workflow.
		getChildren().addAll(dashboardNavigation, inspectionStatusLabel, bodyScroll, legacyImportRequirementsBox);
	}

	private boolean canActivateCapture(Exam exam) {
		if (inspectionOnly || exam == null || exam.isComplete()) {
			return false;
		}

		// Outside inspection mode, an active contributor may use an issued
		// booklet for capture without acquiring structural editing permissions.
		if (assignedInspectionExamId != null) {
			return exam.getId() == assignedInspectionExamId.longValue();
		}
		return !isStructureReadOnly(exam);
	}

	private boolean canBeginAnswerBookletAdd(Exam exam) {
		return !isStructureReadOnly(exam) && !editingExamDetails && editingBookletEditor == null
				&& pendingAnswerBookletEditor == null && pendingQuestionBookletEditor == null;
	}

	private boolean canBeginNewExam() {
		return workingSubject != null && !inspectionOnly && !subjectStructureReadOnly && !legacyImportPending
				&& !creatingNewExam && !editingExamDetails && editingBookletEditor == null
				&& pendingQuestionBookletEditor == null && pendingAnswerBookletEditor == null;
	}

	private boolean canBeginQuestionBookletAdd(Exam exam) {
		if (isStructureReadOnly(exam) || editingExamDetails || editingBookletEditor != null
				|| pendingQuestionBookletEditor != null || pendingAnswerBookletEditor != null) {
			return false;
		}

		// A pending legacy import may add only required Papers.
		return !legacyImportPending || !remainingLegacyPaperNames(exam).isEmpty();
	}

	private void cancelExamDetailsEdit() {
		Exam selectedExam = examBox.getValue();
		if (!editingExamDetails || selectedExam == null) {
			return;
		}

		// Discard staged editor values by reloading the selected persisted Exam. This
		// deliberately stays inside Exam/Assets mode.
		loadSelectedExamSafely(selectedExam);
	}

	private void cancelNewExam() {
		if (!creatingNewExam) {
			return;
		}
		Long returnExamId = newExamReturnExamId;
		creatingNewExam = false;
		newExamReturnExamId = null;
		restoreNormalExamPresentation();

		// Cancelling removes the structural transaction and therefore makes the
		// Dashboard return action available again.
		updateCorpusDashboardReturnState();
		if (returnExamId != null) {
			Exam returnExam = examBox.getItems().stream().filter(exam -> exam.getId() == returnExamId.longValue())
					.findFirst().orElse(null);
			if (returnExam != null) {

				// Re-selecting through the normal ComboBox listener reconstructs all Exam
				// details and asset rows from authoritative persistence.
				examBox.getSelectionModel().select(returnExam);
				return;
			}
		}

		// No previous Exam existed, or it disappeared while the transaction was open.
		clearSelectedExam();
		updateAddNewExamState();
	}

	private boolean canRecheckLegacyQuestionImport() {
		return !inspectionOnly && !subjectStructureReadOnly && legacyImportPending && !creatingNewExam
				&& !editingExamDetails && editingBookletEditor == null && pendingQuestionBookletEditor == null
				&& pendingAnswerBookletEditor == null;
	}

	private void clearNewExamFields() {
		if (!creatingNewExam) {
			return;
		}
		providerField.getSelectionModel().clearSelection();
		providerField.setValue(null);
		providerField.getEditor().clear();
		yearField.getSelectionModel().clearSelection();
		yearField.setValue(null);
		assessmentField.getSelectionModel().clearSelection();
		assessmentField.setValue(null);
		assessmentField.getEditor().clear();

		// Asset expectations belong to the same New Exam transaction as Provider, Year
		// and Assessment, so Clear must discard them together.
		expectedQuestionBookletsField.clear();
		expectedAnswerBookletsField.clear();

		// Clearing returns the transaction to its incomplete state without leaving New
		// Exam mode.
		updateNewExamSaveState();
	}

	private void clearSelectedExam() {

		// A pending Answer-booklet draft belongs only to the Exam from which it was
		// started and cannot survive an Exam/Subject refresh.
		boolean closePendingQuestionPreview = pendingQuestionBookletPreviewOpen;

		// Pending structural drafts belong only to the Exam from which they were
		// started and never survive an authoritative workspace reload.
		pendingQuestionBookletEditor = null;
		pendingAnswerBookletEditor = null;
		pendingQuestionBookletPreviewOpen = false;
		if (closePendingQuestionPreview) {

			// PdfWorkspacePane retains the document displayed before VIEWER mode, so
			// cancelling or completing the pending add can restore that context cleanly.
			questionBookletSourcePreviewCloseHandler.run();
		}
		stateLabel.setText("State: —");
		providerField.getSelectionModel().clearSelection();
		providerField.setValue(null);
		providerField.getEditor().clear();
		yearField.getSelectionModel().clearSelection();
		yearField.setValue(null);
		assessmentField.getSelectionModel().clearSelection();
		assessmentField.setValue(null);
		assessmentField.getEditor().clear();
		expectedQuestionBookletsField.clear();
		expectedAnswerBookletsField.clear();
		selectedExamAssetExpectations = null;
		selectedLegacyPaperCodes = Map.of();

		// Row editors and their destructive actions belong only to the currently
		// displayed persisted Exam.
		editingBookletEditor = null;
		questionBookletEditors.clear();
		answerFileDeleteButtons.clear();
		bookletNameSuggestions = DEFAULT_BOOKLET_NAME_SUGGESTIONS;

		// Answer choices belong only to the Exam currently displayed.
		availableAnswerFiles = List.of();

		// Toggles from the previous Exam must not remain selectable after its visible
		// booklet rows have been discarded.
		questionBookletSelectionGroup.getToggles().clear();
		questionBookletsBox.getChildren().setAll(new Label("No Question booklets recorded."));
		answerBookletsBox.getChildren().setAll(new Label("No Answer booklets recorded."));

		// Recalculate structural actions after clearing all Exam-owned transient state.
		updateQuestionBookletAddState();
		updateAnswerBookletAddState();
		setExamDetailsEditing(false);
		updateUseSelectedBookletState();

		// New Exam availability follows the same cleared transaction state.
		updateAddNewExamState();
	}

	private void configureControls() {
		examBox.setId("exam-assets-exam");
		examBox.setAccessibleText("Existing Exam");
		examBox.setMinWidth(EXAM_SELECTOR_MIN_WIDTH);
		examBox.setPrefWidth(EXAM_SELECTOR_MAX_WIDTH);
		examBox.setMaxWidth(EXAM_SELECTOR_MAX_WIDTH);
		examBox.setConverter(new StringConverter<>() {

			@Override
			public Exam fromString(String text) {

				// Existing Exam selection is always persistence-backed.
				return null;
			}

			@Override
			public String toString(Exam exam) {
				return exam == null ? "" : formatExam(exam);
			}
		});
		examBox.setCellFactory(_ -> createExamCell());
		examBox.setButtonCell(createExamCell());
		examBox.valueProperty().addListener((_, _, exam) -> {
			examBox.setTooltip(exam == null ? null : new Tooltip(formatExam(exam)));

			// Ordinary user selection still loads synchronously. Snapshot publication
			// already contains the selected Exam hierarchy and must not read it twice.
			if (!applyingSubjectSnapshot) {
				loadSelectedExamSafely(exam);
			}
		});
		stateLabel.setId("exam-assets-state");
		stateLabel.setMinWidth(Region.USE_PREF_SIZE);
		stateLabel.setMaxWidth(Region.USE_PREF_SIZE);

		// Provider and Assessment use reusable suggestions but their persisted Exam
		// values remain authoritative.
		providerField.setId("exam-assets-provider");
		providerField.setEditable(true);
		providerField.setMaxWidth(Double.MAX_VALUE);
		assessmentField.setId("exam-assets-assessment");
		assessmentField.setEditable(true);
		assessmentField.setMaxWidth(Double.MAX_VALUE);

		// Provider and Assessment suggestions are reusable preferences rather than Exam
		// identity. Their popup rows therefore expose a non-destructive removal action.
		configureSuggestionRemoval(providerField, optionsRepository::removeProvider);
		configureSuggestionRemoval(assessmentField, optionsRepository::removeAssessment);
		yearField.setId("exam-assets-year");
		yearField.setMaxWidth(Double.MAX_VALUE);
		yearField.setEditable(true);
		yearField.setConverter(new ExamYearConverter());
		yearField.getItems().setAll(ExamYearConverter.defaultYears(Clock.systemDefaultZone()));
		yearField.setTooltip(new Tooltip("Choose a suggested year or enter another four-digit year."));
		yearValidation.setId("exam-assets-year-validation");
		yearValidation.setWrapText(true);
		yearValidation.visibleProperty()
				.bind(yearField.disabledProperty().not()
						.and(Bindings.createBooleanBinding(
								() -> ExamYearConverter.parse(yearField.getEditor().getText()) == null,
								yearField.getEditor().textProperty())));
		yearValidation.managedProperty().bind(yearValidation.visibleProperty());

		// Exam-level expectations are compact nullable whole-number planning fields.
		// They deliberately do not duplicate per-booklet Expected Questions.
		expectedQuestionBookletsField.setId("exam-assets-expected-question-booklets");
		expectedQuestionBookletsField.setPrefColumnCount(3);
		expectedQuestionBookletsField.setMaxWidth(Region.USE_PREF_SIZE);
		expectedAnswerBookletsField.setId("exam-assets-expected-answer-booklets");
		expectedAnswerBookletsField.setPrefColumnCount(3);
		expectedAnswerBookletsField.setMaxWidth(Region.USE_PREF_SIZE);

		// Save availability follows both identity metadata and Exam-level planning
		// metadata rather than merely the fact that Edit mode is active.
		providerField.getEditor().textProperty().addListener((_, _, _) -> updateExamMetadataActionStates());
		yearField.valueProperty().addListener((_, _, _) -> updateExamMetadataActionStates());
		yearField.getEditor().textProperty().addListener((_, _, _) -> updateExamMetadataActionStates());
		assessmentField.getEditor().textProperty().addListener((_, _, _) -> updateExamMetadataActionStates());
		expectedQuestionBookletsField.textProperty().addListener((_, _, _) -> updateExamMetadataActionStates());
		expectedAnswerBookletsField.textProperty().addListener((_, _, _) -> updateExamMetadataActionStates());
		questionBookletsBox.setId("exam-assets-question-booklets");
		answerBookletsBox.setId("exam-assets-answer-booklets");
		editExamButton.setId("exam-assets-edit");
		editExamButton.setOnAction(_ -> beginExamDetailsEdit());
		saveButton.setId("exam-assets-save");
		saveButton.setOnAction(_ -> saveExamDetails());
		cancelButton.setId("exam-assets-cancel");

		// Cancel discards only the staged Exam Details edit. Returning to Capture will
		// later be performed by Use Selected Booklet for Capture.
		cancelButton.setOnAction(_ -> cancelExamDetailsEdit());
		useSelectedBookletButton.setId("exam-assets-use-selected-booklet");
		useSelectedBookletButton.setMinWidth(Region.USE_PREF_SIZE);
		useSelectedBookletButton.setOnAction(_ -> useSelectedQuestionBookletForCapture());
		questionBookletSelectionGroup.selectedToggleProperty().addListener((_, _, _) -> {

			// Capture is available only when one persisted Question booklet is selected
			// and no Exam or booklet edit transaction is currently active.
			updateUseSelectedBookletState();
		});
		addAnswerBookletButton.setId("exam-assets-add-answer-booklet");
		addAnswerBookletButton.setMinWidth(Region.USE_PREF_SIZE);
		addQuestionBookletButton.setId("exam-assets-add-question-booklet");
		addQuestionBookletButton.setMinWidth(Region.USE_PREF_SIZE);
		addQuestionBookletButton.setTooltip(new Tooltip("Attach a Question PDF to the selected Exam. "
				+ "During legacy import, choose an unlinked workbook Paper."));

		// Source selection starts one temporary structural Question-booklet
		// transaction.
		addQuestionBookletButton.setOnAction(_ -> beginQuestionBookletAdd());
		updateQuestionBookletAddState();

		// Source selection starts one temporary Answer-booklet transaction.
		addAnswerBookletButton.setOnAction(_ -> beginAnswerBookletAdd());
		updateAnswerBookletAddState();
		addNewExamButton.setId("exam-assets-add-new-exam");
		addNewExamButton.setAccessibleText("Add Exam");
		addNewExamButton.setMinWidth(Region.USE_PREF_SIZE);
		addNewExamButton.setMaxWidth(Region.USE_PREF_SIZE);
		addNewExamButton.setPadding(new Insets(2, 7, 2, 7));
		addNewExamButton
				.setTooltip(new Tooltip("Add a new Exam, or start legacy import when Legacy import is selected."));
		addNewExamButton.setOnAction(_ -> beginSelectedExamCreationAction());
		legacyImportCheckBox.setId("exam-assets-legacy-import");
		legacyImportCheckBox.setMinWidth(Region.USE_PREF_SIZE);
		legacyImportCheckBox.setTooltip(
				new Tooltip("Select before pressing + to import legacy Question metadata for the Working Subject."));
		clearNewExamButton.setId("exam-assets-new-exam-clear");
		clearNewExamButton.setOnAction(_ -> clearNewExamFields());
		cancelNewExamButton.setId("exam-assets-new-exam-cancel");
		cancelNewExamButton.setOnAction(_ -> cancelNewExam());
		saveNewExamButton.setId("exam-assets-new-exam-save");
		saveNewExamButton.setOnAction(_ -> saveNewExam());
		legacyImportRecheckButton.setId("exam-assets-legacy-import-recheck");
		legacyImportRecheckButton.setMinWidth(Region.USE_PREF_SIZE);
		legacyImportRecheckButton
				.setTooltip(new Tooltip("Recheck the saved Exam, booklet counts and workbook Paper links. "
						+ "Import Question metadata only if all requirements are satisfied."));
		legacyImportCancelButton.setId("exam-assets-legacy-import-cancel");
		legacyImportCancelButton.setMinWidth(Region.USE_PREF_SIZE);
		legacyImportCancelButton.setTooltip(new Tooltip("Cancel this workbook import. Existing saved Exams, PDFs, "
				+ "Question booklets and Paper links are retained."));

		// The requirements section is dormant until workbook preflight reports
		// authoritative Exam/booklet structure that does not yet exist.
		legacyImportRequirementsBox.setId("exam-assets-legacy-import-requirements");
		legacyImportRequirementsBox.setPadding(SECTION_PADDING);
		legacyImportRequirementsBox.setStyle(WORKSPACE_SECTION_STYLE);
		legacyImportRequirementsBox.setVisible(false);
		legacyImportRequirementsBox.setManaged(false);
		returnToCorpusDashboardButton.setId("exam-assets-return-dashboard");
		returnToCorpusDashboardButton.setMinWidth(Region.USE_PREF_SIZE);
		returnToCorpusDashboardButton.setVisible(false);
		returnToCorpusDashboardButton.setManaged(false);
		returnToCorpusDashboardButton.setDisable(true);
		returnToCorpusDashboardButton.setOnAction(_ -> returnToCorpusDashboard());

		// New Exam cannot begin until Exam/Assets has been refreshed with an
		// authoritative Working Subject.
		updateAddNewExamState();
		updateNewExamSaveState();
		refreshMetadataOptions();
		clearSelectedExam();
	}

	private void configureSuggestionRemoval(ComboBox<String> field, Consumer<String> removalAction) {
		if (field == null) {
			throw new NullPointerException("field");
		}
		if (removalAction == null) {
			throw new NullPointerException("removalAction");
		}
		MenuItem removeItem = new MenuItem("Remove from suggestions");
		ContextMenu contextMenu = new ContextMenu(removeItem);
		contextMenu.setOnShowing(_ -> {
			String value = field.getEditor().getText().strip();

			// Only an actual persisted suggestion may be removed.
			boolean storedSuggestion = field.getItems().stream().anyMatch(existing -> existing.equalsIgnoreCase(value));
			removeItem.setDisable(inspectionOnly || subjectStructureReadOnly || !storedSuggestion);
		});
		removeItem.setOnAction(_ -> {
			String value = field.getEditor().getText().strip();
			boolean storedSuggestion = field.getItems().stream().anyMatch(existing -> existing.equalsIgnoreCase(value));

			// Recheck authority even if the menu was opened before
			// the workspace entered a restricted context.
			if (inspectionOnly || subjectStructureReadOnly || !storedSuggestion) {
				return;
			}

			// This action modifies only the reusable suggestion preference.
			// Persisted Exam metadata remains authoritative and unchanged.
			removalAction.accept(value);
			refreshMetadataOptions();
		});
		EventHandler<ContextMenuEvent> showRemovalMenu = event -> {
			if (inspectionOnly || subjectStructureReadOnly) {
				event.consume();
				return;
			}

			// Editable ComboBoxes may route a secondary click either to the
			// ComboBox itself or to its TextField editor.
			if (contextMenu.isShowing()) {
				contextMenu.hide();
			}
			Node anchor = event.getSource() instanceof Node node ? node : field;
			contextMenu.show(anchor, event.getScreenX(), event.getScreenY());
			event.consume();
		};

		// Expose the same semantic action through both parts of the editable control.
		field.setContextMenu(contextMenu);
		field.getEditor().setContextMenu(contextMenu);

		// Explicit handling avoids depending on JavaFX skin-specific context-menu
		// dispatch, which differs between desktop and Xvfb.
		field.setOnContextMenuRequested(showRemovalMenu);
		field.getEditor().setOnContextMenuRequested(showRemovalMenu);
	}

	private VBox createAnswerBookletsSection() {

		// The Add action creates an asset owned by this section, so present it directly
		// beside the ANSWER BOOKLETS heading instead of consuming another row.
		return createWorkspaceSection("exam-assets-answer-section", "ANSWER BOOKLETS", addAnswerBookletButton,
				answerBookletsBox);
	}

	private VBox createAnswerFileRow(AnswerFile answerFile) {
		Label heading = new Label(answerFile.getName());
		heading.setId("exam-assets-answer-heading-" + answerFile.getId());
		heading.setStyle(HEADING_STYLE);
		heading.setMinWidth(0);
		heading.setMaxWidth(Double.MAX_VALUE);
		heading.setTooltip(new Tooltip(sourceFileName(answerFile.getSourceDocument().getRelativePath())));
		Button viewButton = new Button("View");
		viewButton.setId("exam-assets-answer-view-" + answerFile.getId());
		viewButton.setMinWidth(Region.USE_PREF_SIZE);
		viewButton.setOnAction(_ -> answerFileViewHandler.accept(answerFile));
		Button deleteButton = new Button("Delete");
		deleteButton.setId("exam-assets-answer-delete-" + answerFile.getId());
		deleteButton.setMinWidth(Region.USE_PREF_SIZE);
		deleteButton.setUserData(answerFile);
		deleteButton.setOnAction(_ -> {
			if (structuralTransactionActive() || isStructureReadOnly(answerFile.getExam())) {
				return;
			}
			answerFileDeleteHandler.accept(answerFile);
		});
		deleteButton.setDisable(structuralTransactionActive() || isStructureReadOnly(answerFile.getExam()));
		answerFileDeleteButtons.add(deleteButton);
		HBox.setHgrow(heading, Priority.ALWAYS);
		HBox headingRow = new HBox(SPACING, heading, viewButton, deleteButton);
		headingRow.setId("exam-assets-answer-heading-row-" + answerFile.getId());
		CheckBox explanations = new CheckBox("Contains answer explanations");
		explanations.setId("exam-assets-answer-explanations-" + answerFile.getId());
		explanations.setSelected(answerFile.hasAnswerExplanations());

		// Preserve the authoritative metadata for inspection
		// while denying contributor changes to explanation requirements.
		explanations.setDisable(isStructureReadOnly(answerFile.getExam()));
		explanations.setOnAction(_ -> updateAnswerFileExplanationMetadata(answerFile, explanations));
		VBox row = new VBox(ROW_SPACING, headingRow, explanations);
		row.setId("exam-assets-answer-file-" + answerFile.getId());
		row.setPadding(SECTION_PADDING);
		row.setStyle(BORDER_STYLE);
		return row;
	}

	private ListCell<Exam> createExamCell() {
		return new ListCell<>() {

			@Override
			protected void updateItem(Exam exam, boolean empty) {
				super.updateItem(exam, empty);
				String identity = empty || exam == null ? null : formatExam(exam);
				setText(identity);
				setTooltip(identity == null ? null : new Tooltip(identity));
			}
		};
	}

	private VBox createExamDetailsSection() {
		deleteExamButton.setId("delete-exam");
		deleteExamButton.setVisible(false);
		deleteExamButton.managedProperty().bind(deleteExamButton.visibleProperty());
		deleteExamButton.setOnAction(_ -> examDeletionHandler.accept(examBox.getValue()));
		GridPane details = new GridPane();
		details.setHgap(SPACING);
		details.setVgap(ROW_SPACING);
		Label providerLabel = createNonShrinkingExamDetailsLabel("Provider", "exam-assets-provider-label");
		Label yearLabel = createNonShrinkingExamDetailsLabel("Year", "exam-assets-year-label");
		Label assessmentLabel = createNonShrinkingExamDetailsLabel("Assessment", "exam-assets-assessment-label");
		Label expectedQuestionBookletsLabel = createNonShrinkingExamDetailsLabel("Expected Question booklets",
				"exam-assets-expected-question-booklets-label");
		Label expectedAnswerBookletsLabel = createNonShrinkingExamDetailsLabel("Expected Answer booklets",
				"exam-assets-expected-answer-booklets-label");
		details.addRow(0, providerLabel, providerField);
		details.addRow(1, yearLabel, yearField);
		details.addRow(2, assessmentLabel, assessmentField);
		details.addRow(3, expectedQuestionBookletsLabel, expectedQuestionBookletsField);
		details.addRow(4, expectedAnswerBookletsLabel, expectedAnswerBookletsField);
		details.add(yearValidation, 1, 5);
		GridPane.setHgrow(providerField, Priority.ALWAYS);
		GridPane.setHgrow(yearField, Priority.ALWAYS);
		GridPane.setHgrow(assessmentField, Priority.ALWAYS);
		Region actionSpacer = new Region();
		HBox.setHgrow(actionSpacer, Priority.ALWAYS);

		// Capture activation belongs with the selected Exam and booklet context. Keep
		// it
		// on the left while persisted Exam correction retains Edit / Cancel / Save on
		// the right.
		examDetailsActionRow = new HBox(SPACING, useSelectedBookletButton, actionSpacer, deleteExamButton,
				editExamButton, cancelButton, saveButton);
		examDetailsActionRow.setId("exam-assets-details-actions");
		VBox section = createSection("Exam Details", new VBox(ROW_SPACING, details, examDetailsActionRow));
		section.setId("exam-assets-details-section");
		return section;
	}

	private HBox createNewExamActionRow() {
		Region actionSpacer = new Region();
		HBox.setHgrow(actionSpacer, Priority.ALWAYS);

		// Clear remains separate on the left while Cancel and Save Exam form the
		// transaction-completion controls on the right.
		HBox actionRow = new HBox(SPACING, clearNewExamButton, actionSpacer, cancelNewExamButton, saveNewExamButton);
		actionRow.setId("exam-assets-new-exam-actions");

		// Normal Exam browsing is the initial workspace state.
		actionRow.setVisible(false);
		actionRow.setManaged(false);
		return actionRow;
	}

	private Label createNonShrinkingExamDetailsLabel(String text, String id) {
		Label label = new Label(text);
		label.setId(id);

		// Exam Details labels describe authoritative metadata and must remain readable
		// instead of collapsing to an ellipsis beside expandable editors.
		label.setMinWidth(Region.USE_PREF_SIZE);
		return label;
	}

	private VBox createQuestionBookletRow(ExamBooklet booklet, AnswerFile assignedAnswerFile) {

		// Each editor receives the persisted Answer assignment separately from the
		// list of Answer assets that may be chosen.
		QuestionBookletEditor editor = new QuestionBookletEditor(booklet, assignedAnswerFile);
		questionBookletEditors.add(editor);
		return editor.createRow();
	}

	private VBox createQuestionBookletsSection() {

		// The Add action creates an asset owned by this section, so present it directly
		// beside the QUESTION BOOKLETS heading instead of consuming another row.
		return createWorkspaceSection("exam-assets-question-section", "QUESTION BOOKLETS", addQuestionBookletButton,
				questionBookletsBox);
	}

	private VBox createSection(String headingText, javafx.scene.Node content) {
		Label heading = new Label(headingText);
		heading.setStyle(HEADING_STYLE);
		VBox section = new VBox(ROW_SPACING, heading, content);
		return section;
	}

	private VBox createWorkspaceSection(String id, String headingText, Node headingAction, Node content) {
		if (id == null) {
			throw new NullPointerException("id");
		}
		if (headingText == null) {
			throw new NullPointerException("headingText");
		}
		if (content == null) {
			throw new NullPointerException("content");
		}
		Label heading = new Label(headingText);
		heading.setId(id + "-heading");
		heading.setStyle(HEADING_STYLE);
		Region headingSpacer = new Region();
		HBox.setHgrow(headingSpacer, Priority.ALWAYS);
		HBox headingRow = new HBox(SPACING, heading, headingSpacer);
		headingRow.setId(id + "-heading-row");

		// Section-level actions sit on the same visual row as their section heading
		// rather than consuming a separate row beneath the section contents.
		if (headingAction != null) {
			headingRow.getChildren().add(headingAction);
		}

		// Major Exam/Assets areas need one explicit visual boundary around their
		// heading, section action and all controls owned by that area.
		VBox section = new VBox(ROW_SPACING, headingRow, content);
		section.setId(id);
		section.setPadding(SECTION_PADDING);
		section.setStyle(WORKSPACE_SECTION_STYLE);
		return section;
	}

	private String defaultAnswerBookletName(Path sourcePath) {
		Path filenamePath = sourcePath.getFileName();
		if (filenamePath == null) {
			return "";
		}
		String filename = filenamePath.toString();
		int extensionSeparator = filename.lastIndexOf('.');
		if (extensionSeparator <= 0) {

			// A filename without an extension is already the best available default
			// descriptive name.
			return filename;
		}

		// Strip only the final extension; retain any earlier periods as part of the
		// original asset name.
		return filename.substring(0, extensionSeparator);
	}

	private String defaultQuestionBookletName(Path sourcePath) {
		Path filenamePath = sourcePath.getFileName();
		if (filenamePath == null) {
			return "";
		}
		String filename = filenamePath.toString();
		int extensionSeparator = filename.lastIndexOf('.');
		if (extensionSeparator <= 0) {

			// A filename without an extension is already the best available initial name.
			return filename;
		}

		// Strip only the final extension so meaningful periods inside the filename are
		// retained.
		return filename.substring(0, extensionSeparator);
	}

	private String editedText(ComboBox<String> field) {

		// Editable ComboBoxes keep newly typed values in their editor until committed,
		// so read the editor rather than assuming getValue() has already changed.
		return field.getEditor().getText().strip();
	}

	private boolean examIdentityChanged(Exam persistedExam) {
		String providerName = editedText(providerField);
		Integer year = ExamYearConverter.parse(yearField.getEditor().getText());
		String assessmentName = editedText(assessmentField);

		// Provider, Year and Assessment remain the filesystem-affecting Exam identity.
		return !providerName.equals(persistedExam.getProvider().getName()) || year == null
				|| year.intValue() != persistedExam.getYear() || !assessmentName.equals(persistedExam.getName());
	}

	private String formatExam(Exam exam) {

		// Match the agreed compact selector presentation: year, provider and
		// assessment identify one persisted Exam without repeating Subject.
		return "%d %s %s".formatted(exam.getYear(), exam.getProvider().getName(), exam.getName());
	}

	private String formatExpectedAssetCount(Integer value) {

		// Blank text is the editable representation of persisted "not recorded".
		return value == null ? "" : value.toString();
	}

	private boolean isExamDetailsDirty() {
		Exam persistedExam = examBox.getValue();
		if (!editingExamDetails || persistedExam == null) {
			return false;
		}

		// One Save owns both ordinary Exam identity and its Exam-level asset planning
		// fields, while booklet-specific metadata remains in booklet editors.
		return examIdentityChanged(persistedExam) || assetExpectationsChanged();
	}

	private boolean isNewExamDetailsComplete() {

		// No persisted Exam can be created without its inherited Subject and complete
		// Provider / Year / Assessment identity.
		return workingSubject != null && !editedText(providerField).isBlank()
				&& ExamYearConverter.parse(yearField.getEditor().getText()) != null
				&& !editedText(assessmentField).isBlank();
	}

	private boolean isStructureReadOnly(Exam exam) {
		return inspectionOnly || exam == null || exam.isComplete() || subjectStructureReadOnly
				|| coordinatorLockedExamIds.contains(exam.getId());
	}

	private String legacyPaperCode(String bookletName) {
		return switch (bookletName) {
		case "MCQ booklet", "MCQ" -> "MCQ";
		case "Paper 1" -> "1";
		case "Paper 2" -> "2";
		default -> throw new IllegalArgumentException("Unsupported legacy Paper name: " + bookletName);
		};
	}

	private String legacyPaperName(String paperCode) {
		return switch (paperCode) {
		case "MCQ" -> "MCQ booklet";
		case "1" -> "Paper 1";
		case "2" -> "Paper 2";
		default -> throw new IllegalArgumentException("Unsupported legacy Paper code: " + paperCode);
		};
	}

	private ExamSnapshot loadExamSnapshot(Exam exam) throws SQLException {
		List<ExamBooklet> booklets = List.copyOf(examWriter.findExamBooklets(exam));
		List<AnswerFile> answerFiles = List.copyOf(answerWriter.findAnswerFiles(exam));
		List<BookletSnapshot> bookletSnapshots = new ArrayList<>();
		for (ExamBooklet booklet : booklets) {
			bookletSnapshots.add(new BookletSnapshot(booklet, answerWriter.findAnswerFile(booklet)));
		}
		ExamAssetExpectations expectations = examWriter.findExamAssetExpectations(exam);
		Map<Long, String> paperCodes = examWriter.findLegacyPaperCodes(exam);

		// Read authoritative Paper identity with the other persisted
		// values, rather than querying SQLite while building JavaFX rows.
		return new ExamSnapshot(exam, expectations, bookletSnapshots, answerFiles, paperCodes);
	}

	private void loadSelectedExam(Exam exam) throws SQLException {
		clearSelectedExam();
		if (exam == null) {
			return;
		}

		// Ordinary user selection retains its existing synchronous persistence path.
		// Subject transitions instead preload this same immutable structure off-thread.
		applyExamSnapshot(loadExamSnapshot(exam));
	}

	private void loadSelectedExamSafely(Exam exam) {

		// Compare persisted identities rather than presentation objects.
		// Reloading the same Exam must not discard its PDF preview.
		if (exam != null && lastLoadedExamId != null && lastLoadedExamId.longValue() != exam.getId()) {

			// An old Exam's PDF must disappear before the replacement
			// Exam's assets are presented, including when loading fails.
			examAssetPdfClearHandler.run();
		}
		try {
			loadSelectedExam(exam);
		} catch (SQLException exception) {
			clearSelectedExam();
			Alert alert = new Alert(Alert.AlertType.ERROR);
			alert.setTitle("Exam / Assets");
			alert.setHeaderText("Exam assets could not be loaded.");
			alert.setContentText(exception.getMessage());
			alert.showAndWait();
		}
	}

	private SubjectSnapshot loadSubjectSnapshot(Subject subject, Long preferredExamId) throws SQLException {
		if (subject == null) {

			// Clearing Working Subject requires no persistence lookup.
			return new SubjectSnapshot(null, List.of(), null);
		}
		List<Exam> exams = List.copyOf(examWriter.findExamsForSubject(subject));
		if (exams.isEmpty()) {
			return new SubjectSnapshot(subject, exams, null);
		}
		Exam selectedExam = null;
		if (preferredExamId != null) {

			// Preserve an existing selection when refreshing the same Subject.
			selectedExam = exams.stream().filter(exam -> exam.getId() == preferredExamId.longValue()).findFirst()
					.orElse(null);
		}
		if (selectedExam == null) {

			// Repository ordering already identifies the preferred initial Exam.
			selectedExam = exams.getFirst();
		}
		return new SubjectSnapshot(subject, exams, loadExamSnapshot(selectedExam));
	}

	private void openSelectedExamAssets(Subject subject, long examId, Long bookletId, ExamAssetsEntryMode entryMode)
			throws SQLException {
		if (subject == null) {
			throw new NullPointerException("subject");
		}
		if (examId <= 0) {
			throw new IllegalArgumentException("examId must be positive");
		}
		if (bookletId != null && bookletId.longValue() <= 0) {
			throw new IllegalArgumentException("bookletId must be positive when supplied");
		}
		Objects.requireNonNull(entryMode, "entryMode");
		if (visibleExamResolver != null) {
			Set<Long> resolved = Set.copyOf(visibleExamResolver.resolve(subject));
			if (resolved.stream().anyMatch(id -> id < 1)) {
				throw new IllegalArgumentException("Visible Exam IDs must be positive");
			}
			visibleExamIds = resolved;
		}
		if (visibleExamIds != null && !visibleExamIds.contains(examId)) {
			throw new IllegalArgumentException("Exam is outside the current corpus authority");
		}
		if (assignedInspectionExamId != null && assignedInspectionExamId.longValue() != examId) {
			throw new IllegalArgumentException("Exam is outside the current contributor assignment");
		}

		// Reload from persistence using persistent identity rather than relying
		// on the Dashboard's snapshot objects.
		SubjectSnapshot snapshot = loadSubjectSnapshot(subject, Long.valueOf(examId));
		if (snapshot.selectedExam() == null || snapshot.selectedExam().exam().getId() != examId) {
			throw new IllegalArgumentException("Exam does not belong to the Working Subject");
		}
		if (bookletId != null && snapshot.selectedExam().booklets().stream()
				.noneMatch(bookletSnapshot -> bookletSnapshot.booklet().getId() == bookletId.longValue())) {
			throw new IllegalArgumentException("Question booklet does not belong to the selected Exam");
		}
		Exam persistedExam = snapshot.selectedExam().exam();

		// Dashboard entry derives its mode from the newly loaded Exam and
		// configured authority, not from a potentially stale Dashboard object.
		// The previous session's inspection flag must not influence this decision.
		inspectionOnly = switch (entryMode) {
		case CORRECTION -> false;
		case INSPECTION -> true;
		case DASHBOARD -> subjectStructureReadOnly || assignedInspectionExamId != null || persistedExam.isComplete()
				|| coordinatorLockedExamIds.contains(persistedExam.getId());
		};
		creatingNewExam = false;
		newExamReturnExamId = null;
		workingSubject = subject;
		restoreNormalExamPresentation();

		// Establish the session restriction before constructing metadata
		// editors or publishing the selected booklet.
		applySubjectSnapshot(snapshot);
		if (bookletId != null && !selectQuestionBooklet(bookletId.longValue())) {
			throw new IllegalArgumentException("Question booklet does not belong to the selected Exam");
		}
	}

	private Integer parseExpectedAssetCount(TextField field, String label, boolean zeroAllowed) {
		String text = field.getText().strip();
		if (text.isBlank()) {

			// Blank explicitly retains the persisted "not recorded" state.
			return null;
		}
		try {
			int value = Integer.parseInt(text);
			int minimum = zeroAllowed ? 0 : 1;
			if (value < minimum) {
				throw new IllegalArgumentException(
						label + (zeroAllowed ? " must be zero or greater." : " must be one or greater."));
			}
			return Integer.valueOf(value);
		} catch (NumberFormatException exception) {
			throw new IllegalArgumentException(label + " must be a whole number.");
		}
	}

	private void refreshAnswerFileDeleteStates() {
		boolean transactionActive = structuralTransactionActive();
		for (Button deleteButton : answerFileDeleteButtons) {
			Object value = deleteButton.getUserData();
			if (!(value instanceof AnswerFile answerFile)) {
				deleteButton.setDisable(true);
				continue;
			}
			deleteButton.setDisable(transactionActive || isStructureReadOnly(answerFile.getExam()));
		}
	}

	private void refreshBookletNameSuggestions(List<ExamBooklet> booklets) {
		LinkedHashSet<String> suggestions = new LinkedHashSet<>(DEFAULT_BOOKLET_NAME_SUGGESTIONS);

		// Persisted custom labels become reusable suggestions for other booklets in
		// this Exam without restricting the user to a fixed vocabulary.
		for (ExamBooklet booklet : booklets) {
			suggestions.add(booklet.getName());
		}
		bookletNameSuggestions = List.copyOf(suggestions);
	}

	private void refreshLegacyImportPresentation() {
		if (!legacyImportPending) {
			return;
		}
		Exam exam = examBox.getValue();
		if (exam == null || selectedExamAssetExpectations == null) {
			legacyImportProgressLabel.setText("Select a confirmed Exam to link its workbook Papers.");
			return;
		}
		List<String> required = requiredLegacyPaperNames(exam);
		if (required.isEmpty()) {
			legacyImportProgressLabel.setText("The selected Exam is not required by this workbook.");
			return;
		}
		int linked = (int) required.stream()
				.filter(name -> selectedLegacyPaperCodes.containsValue(legacyPaperCode(name))).count();
		int attached = selectedExamAssetExpectations.availableQuestionBookletCount();
		legacyImportProgressLabel.setText("Expected Question booklets: %d | ".formatted(required.size())
				+ "Attached: %d / %d | ".formatted(attached, required.size())
				+ "Linked Papers: %d / %d".formatted(linked, required.size()));
	}

	private void refreshMetadataOptions() {
		String providerValue = providerField.getValue();
		String providerText = providerField.getEditor().getText();
		String assessmentValue = assessmentField.getValue();
		String assessmentText = assessmentField.getEditor().getText();

		// Preferences supply suggestions only. Replacing their item lists must not
		// replace persisted Exam metadata or staged editor text.
		providerField.getItems().setAll(optionsRepository.getProviders());
		assessmentField.getItems().setAll(optionsRepository.getAssessments());
		if (providerValue != null) {
			providerField.setValue(providerValue);
		}
		providerField.getEditor().setText(providerText);
		if (assessmentValue != null) {
			assessmentField.setValue(assessmentValue);
		}
		assessmentField.getEditor().setText(assessmentText);
	}

	private void refreshQuestionBookletActionStates() {

		// Row-level action availability depends on whether another structural edit is
		// currently active, so refresh all visible editors together.
		for (QuestionBookletEditor editor : questionBookletEditors) {
			editor.updateActionState();
		}

		// Answer asset deletion participates in the same structural transaction lock.
		refreshAnswerFileDeleteStates();

		// New Exam is another structural workspace operation and follows the same
		// transaction exclusion rules.
		updateAddNewExamState();
	}

	private void reloadSubjectExams(Subject subject, Long preferredExamId) throws SQLException {
		examBox.getSelectionModel().clearSelection();
		examBox.getItems().clear();
		clearSelectedExam();

		// Suggestions are user preferences rather than Exam identity and may have
		// changed
		// after creating or correcting another Exam.
		refreshMetadataOptions();
		if (subject == null) {
			updateAddNewExamState();
			return;
		}
		List<Exam> exams = examWriter.findExamsForSubject(subject);
		examBox.getItems().setAll(exams);
		if (exams.isEmpty()) {
			updateAddNewExamState();
			return;
		}
		Exam selectedExam = null;
		if (preferredExamId != null) {

			// A newly created or previously selected Exam wins over repository ordering.
			selectedExam = exams.stream().filter(exam -> exam.getId() == preferredExamId.longValue()).findFirst()
					.orElse(null);
		}
		if (selectedExam == null) {

			// Repository ordering already presents the newest available Exam first.
			selectedExam = exams.getFirst();
		}
		examBox.getSelectionModel().select(selectedExam);
		updateAddNewExamState();
	}

	private List<String> remainingLegacyPaperNames(Exam exam) {
		return requiredLegacyPaperNames(exam).stream()
				.filter(name -> !selectedLegacyPaperCodes.containsValue(legacyPaperCode(name))).toList();
	}

	private void rememberPersistedExamMetadata(Exam exam) {

		// Inspection displays persisted metadata without modifying the
		// reusable suggestion repository.
		if (inspectionOnly) {
			return;
		}
		String providerName = exam.getProvider().getName();
		String assessmentName = exam.getName();
		boolean providerMissing = optionsRepository.getProviders().stream()
				.noneMatch(existing -> existing.equalsIgnoreCase(providerName));
		boolean assessmentMissing = optionsRepository.getAssessments().stream()
				.noneMatch(existing -> existing.equalsIgnoreCase(assessmentName));
		if (!providerMissing && !assessmentMissing) {

			// Avoid rebuilding the ComboBox item lists when the local cache already
			// contains both authoritative values.
			return;
		}
		if (providerMissing) {

			// Encountering authoritative persisted metadata makes it reusable locally.
			optionsRepository.addProvider(providerName);
		}
		if (assessmentMissing) {

			// Assessment values follow the same local-cache rule as Provider values.
			optionsRepository.addAssessment(assessmentName);
		}

		// Make newly discovered authoritative values available to the ComboBoxes
		// during this same Exam load rather than waiting for another workspace refresh.
		refreshMetadataOptions();
	}

	private List<String> requiredLegacyPaperNames(Exam exam) {
		if (exam == null || !legacyImportPending) {
			return List.of();
		}
		LinkedHashSet<String> names = new LinkedHashSet<>();
		for (LegacyMappedBookletRequirement requirement : legacyRequiredPapers) {
			if (requirement.key().year() == exam.getYear()
					&& requirement.identity().providerName().equals(exam.getProvider().getName())
					&& requirement.identity().examName().equals(exam.getName()) && workingSubject != null
					&& exam.getSubject().getId() == workingSubject.getId()) {
				names.add(requirement.bookletName());
			}
		}
		return List.copyOf(names);
	}

	private void restoreNormalExamPresentation() {

		// The normal persisted-Exam editing controls replace the New Exam transaction
		// controls whenever creation ends or the Working Subject changes.
		if (examDetailsActionRow != null) {
			examDetailsActionRow.setVisible(true);
			examDetailsActionRow.setManaged(true);
		}
		if (newExamActionRow != null) {
			newExamActionRow.setVisible(false);
			newExamActionRow.setManaged(false);
		}
		examBox.setDisable(false);
		updateAddNewExamState();
	}

	private void returnToCorpusDashboard() {
		if (corpusDashboardReturnHandler == null || structuralTransactionActive()) {

			// Never abandon unsaved Exam/booklet work merely because this workspace was
			// originally opened from the Dashboard.
			updateCorpusDashboardReturnState();
			return;
		}

		// Consume the session callback before invoking it so later ordinary
		// Exam/Assets use cannot reopen an obsolete Dashboard.
		Runnable handler = corpusDashboardReturnHandler;
		clearCorpusDashboardReturnHandler();
		handler.run();
	}

	private void saveExamDetails() {
		Exam selectedExam = examBox.getValue();
		if (!editingExamDetails || selectedExam == null) {
			return;
		}
		String providerName = editedText(providerField);
		Integer year = ExamYearConverter.parse(yearField.getEditor().getText());
		String assessmentName = editedText(assessmentField);
		if (providerName.isBlank() || year == null || assessmentName.isBlank()) {
			showCorrectionError("Complete Provider, Year and Assessment before saving.");
			return;
		}
		Integer expectedQuestionBooklets;
		Integer expectedAnswerBooklets;
		try {
			expectedQuestionBooklets = parseExpectedAssetCount(expectedQuestionBookletsField,
					"Expected Question booklets", false);
			expectedAnswerBooklets = parseExpectedAssetCount(expectedAnswerBookletsField, "Expected Answer booklets",
					true);
		} catch (IllegalArgumentException exception) {
			showCorrectionError(exception.getMessage());
			return;
		}
		boolean identityChanged = examIdentityChanged(selectedExam);
		boolean expectationsChanged = assetExpectationsChanged();
		try {
			Exam corrected = selectedExam;
			if (identityChanged) {

				// Filesystem-moving Exam identity correction remains isolated from a
				// planning-only Save.
				corrected = correctionHandler.correct(selectedExam, providerName, year.intValue(), assessmentName);

				// Retain useful suggestions independently of the Exam identity itself.
				optionsRepository.addProvider(corrected.getProvider().getName());
				optionsRepository.addAssessment(corrected.getName());
			}
			if (expectationsChanged) {
				if (corrected.isComplete()) {

					// Exam-level expectations describe structure and therefore use the same
					// ACTIVE-only lifecycle rule as structural asset creation.
					throw new IllegalStateException(
							"Reactivate the Exam before changing expected Question or Answer booklet counts.");
				}
				examWriter.updateExamAssetExpectations(corrected, expectedQuestionBooklets, expectedAnswerBooklets);
			}

			// A fresh repository read proves both identity and planning fields are
			// presenting authoritative persistence rather than staged editor values.
			refresh(corrected.getSubject());
			setExamDetailsEditing(false);
		} catch (SQLException | IOException | IllegalArgumentException | IllegalStateException exception) {
			showCorrectionError(exception.getMessage());
		}
	}

	private void saveNewExam() {
		if (!creatingNewExam || !isNewExamDetailsComplete()) {
			return;
		}
		String providerName = editedText(providerField);
		Integer year = ExamYearConverter.parse(yearField.getEditor().getText());
		String assessmentName = editedText(assessmentField);
		Integer expectedQuestionBooklets;
		Integer expectedAnswerBooklets;
		try {

			// New Exam accepts the same optional planning values and validation rules as
			// later Exam Details correction.
			expectedQuestionBooklets = parseExpectedAssetCount(expectedQuestionBookletsField,
					"Expected Question booklets", false);
			expectedAnswerBooklets = parseExpectedAssetCount(expectedAnswerBookletsField, "Expected Answer booklets",
					true);
		} catch (IllegalArgumentException exception) {
			showNewExamError(exception.getMessage());
			return;
		}
		try {

			// Persist identity and initial structural expectations together so New Exam
			// does not require an immediate follow-up Edit.
			Exam created = examWriter.createExam(workingSubject, providerName, year.intValue(), assessmentName,
					expectedQuestionBooklets, expectedAnswerBooklets);

			// Successful manual entry also enriches the reusable suggestions presented by
			// subsequent Exam creation and correction workflows.
			optionsRepository.addProvider(created.getProvider().getName());
			optionsRepository.addAssessment(created.getName());
			long createdExamId = created.getId();
			creatingNewExam = false;
			newExamReturnExamId = null;
			restoreNormalExamPresentation();

			// The newly persisted Exam ends the New Exam transaction. A Dashboard-launched
			// session may now return and refresh its authoritative Subject snapshot.
			updateCorpusDashboardReturnState();

			// Reload from SQLite so the visible planning values prove that the single Save
			// committed both identity and structural expectations.
			reloadSubjectExams(workingSubject, Long.valueOf(createdExamId));
		} catch (SQLException | IllegalArgumentException exception) {

			// Failed creation leaves every entered identity and planning value staged so
			// the teacher can correct the form without starting again.
			showNewExamError(exception.getMessage());
		}
	}

	private boolean selectQuestionBooklet(long bookletId) {
		for (Toggle toggle : questionBookletSelectionGroup.getToggles()) {
			Object userData = toggle.getUserData();
			if (userData instanceof ExamBooklet booklet && booklet.getId() == bookletId) {

				// Selection identifies the structural target without activating that
				// booklet for Question capture.
				questionBookletSelectionGroup.selectToggle(toggle);
				updateUseSelectedBookletState();
				return true;
			}
		}
		return false;
	}

	private void setExamDetailsEditing(boolean editing) {
		Exam selectedExam = examBox.getValue();
		boolean readOnly = isStructureReadOnly(selectedExam);
		editingExamDetails = editing && !readOnly;

		// Identity and planning values remain visible even
		// when structural authority prohibits editing.
		providerField.setDisable(!editingExamDetails);
		yearField.setDisable(!editingExamDetails);
		assessmentField.setDisable(!editingExamDetails);
		expectedQuestionBookletsField.setDisable(!editingExamDetails);
		expectedAnswerBookletsField.setDisable(!editingExamDetails);
		editExamButton.setDisable(editingExamDetails || readOnly);
		cancelButton.setDisable(!editingExamDetails);
		updateExamDetailsSaveState();

		// An active contributor assignment fixes the Exam scope.
		examBox.setDisable(editingExamDetails || assignedInspectionExamId != null);
		refreshQuestionBookletActionStates();
		updateUseSelectedBookletState();
		updateQuestionBookletAddState();
		updateAnswerBookletAddState();
		updateInspectionStatus(selectedExam);
	}

	private void showAnswerFileError(String header, String message) {

		// AnswerFile metadata errors belong to the asset being edited rather than the
		// Exam Details or Question-booklet structural transactions.
		Alert alert = new Alert(Alert.AlertType.ERROR);
		alert.setTitle("Exam / Assets");
		alert.setHeaderText(header);
		alert.setContentText(message);
		alert.showAndWait();
	}

	private void showBookletError(String message) {

		// A failed save leaves the row in Edit mode so the proposed values can be
		// corrected without having to re-enter the transaction.
		Alert alert = new Alert(Alert.AlertType.ERROR);
		alert.setTitle("Exam / Assets");
		alert.setHeaderText("Question booklet metadata could not be saved.");
		alert.setContentText(message);
		alert.showAndWait();
	}

	private void showCorrectionError(String message) {

		// Keep the user in edit mode after failure so the proposed correction can be
		// adjusted without re-entering the workflow.
		Alert alert = new Alert(Alert.AlertType.ERROR);
		alert.setTitle("Exam / Assets");
		alert.setHeaderText("Exam metadata could not be saved.");
		alert.setContentText(message);
		alert.showAndWait();
	}

	private void showNewExamError(String message) {
		Alert alert = new Alert(Alert.AlertType.ERROR);
		alert.setTitle("Exam / Assets");
		alert.setHeaderText("The new Exam could not be saved.");
		alert.setContentText(message == null || message.isBlank() ? "Exam creation failed." : message);

		// A failed Save keeps the New Exam transaction active so entered metadata can
		// be
		// corrected without starting again.
		alert.showAndWait();
	}

	private void showNewExamPresentation() {
		stateLabel.setText("NEW EXAM");
		clearNewExamFields();

		// New Exam owns both identity and initial structural planning. Subject remains
		// inherited from the permanent Working Subject control.
		providerField.setDisable(false);
		yearField.setDisable(false);
		assessmentField.setDisable(false);
		expectedQuestionBookletsField.setDisable(false);
		expectedAnswerBookletsField.setDisable(false);
		examBox.setDisable(true);
		examDetailsActionRow.setVisible(false);
		examDetailsActionRow.setManaged(false);
		newExamActionRow.setVisible(true);
		newExamActionRow.setManaged(true);
		questionBookletsBox.getChildren().setAll(new Label("Save the Exam before adding Question booklets."));
		answerBookletsBox.getChildren().setAll(new Label("Save the Exam before adding Answer booklets."));

		// Asset rows still require a persisted Exam identity even though their expected
		// counts may now be declared before that first Save.
		addQuestionBookletButton.setDisable(true);
		addAnswerBookletButton.setDisable(true);
		useSelectedBookletButton.setDisable(true);
		updateAddNewExamState();
		updateNewExamSaveState();
	}

	private String sourceFileName(String relativePath) {
		Path path = Path.of(relativePath);
		Path fileName = path.getFileName();

		// Defensive fallback keeps a malformed-but-readable path visible rather than
		// presenting an empty source label.
		return fileName == null ? relativePath : fileName.toString();
	}

	private boolean structuralTransactionActive() {

		// Every staged structural operation must be saved or cancelled before the
		// workspace may return to a persistence-derived Dashboard.
		return creatingNewExam || editingExamDetails || editingBookletEditor != null
				|| pendingQuestionBookletEditor != null || pendingAnswerBookletEditor != null || legacyImportPending;
	}

	private void updateAddNewExamState() {

		// The enabled creation mode and its action remain unavailable whenever
		// another structural transaction currently owns the Exam/Assets workspace.
		// This prevents an in-progress ordinary New Exam from changing into a legacy
		// import before it is saved or cancelled.
		boolean creationAvailable = canBeginNewExam();
		addNewExamButton.setDisable(!creationAvailable);
		legacyImportCheckBox.setVisible(legacyImportEnabled);
		legacyImportCheckBox.setManaged(legacyImportEnabled);
		legacyImportCheckBox.setDisable(!legacyImportEnabled || !creationAvailable);
	}

	private void updateAnswerBookletAddState() {
		Exam exam = examBox.getValue();

		// COMPLETE Exams remain inspectable but cannot acquire additional structural
		// assets until explicitly reactivated.
		addAnswerBookletButton.setDisable(!canBeginAnswerBookletAdd(exam));
	}

	private void updateAnswerFileExplanationMetadata(AnswerFile answerFile, CheckBox explanations) {
		boolean persistedValue = answerFile.hasAnswerExplanations();

		// Recheck authority at action time rather than relying
		// exclusively on the checkbox's disabled state.
		if (isStructureReadOnly(answerFile.getExam())) {
			explanations.setSelected(persistedValue);
			return;
		}
		boolean requestedValue = explanations.isSelected();
		if (requestedValue == persistedValue) {
			return;
		}
		try {
			answerWriter.setContainsAnswerExplanations(answerFile, requestedValue);
		} catch (SQLException | IllegalArgumentException exception) {
			explanations.setSelected(persistedValue);
			showAnswerFileError("Answer explanation metadata could not be saved.", exception.getMessage());
		}
	}

	private void updateCorpusDashboardReturnState() {
		boolean available = corpusDashboardReturnHandler != null;
		returnToCorpusDashboardButton.setVisible(available);
		returnToCorpusDashboardButton.setManaged(available);
		returnToCorpusDashboardButton.setDisable(!available || structuralTransactionActive());
	}

	private void updateExamDetailsSaveState() {

		// Save represents a real persistence operation, so it remains unavailable
		// until the staged Exam Details differ from authoritative persistence.
		saveButton
				.setDisable(!isExamDetailsDirty() || ExamYearConverter.parse(yearField.getEditor().getText()) == null);
	}

	/**
	 * Applies the session-only deletion switch; no preference is persisted.
	 *
	 * @param enabled whether the deliberately armed action is visible
	 */
	public void setExamDeletionEnabled(boolean enabled) {
		deleteExamButton.setVisible(enabled);
		updateUseSelectedBookletState();
	}

	/**
	 * Installs the application-owned deletion workflow.
	 *
	 * @param handler invocation callback receiving the currently selected Exam
	 */
	public void setExamDeletionHandler(Consumer<Exam> handler) {
		examDeletionHandler = Objects.requireNonNull(handler, "handler");
	}

	private void updateExamMetadataActionStates() {

		// The same metadata fields serve existing-Exam correction and New Exam
		// creation, but each transaction has independent Save rules.
		updateExamDetailsSaveState();
		updateNewExamSaveState();
	}

	private void updateInspectionStatus(Exam exam) {
		inspectionStatusLabel.setVisible(inspectionOnly);
		inspectionStatusLabel.setManaged(inspectionOnly);
		if (!inspectionOnly) {
			inspectionStatusLabel.setText("");
			return;
		}
		String reason;
		if (assignedInspectionExamId != null) {
			reason = "Contributor assignment";
		} else if (subjectStructureReadOnly) {
			reason = "Subject is read-only";
		} else if (exam != null && coordinatorLockedExamIds.contains(exam.getId())) {
			reason = "Outstanding contributor assignment";
		} else if (exam != null && exam.isComplete()) {
			reason = "Completed Exam";
		} else {

			// Selecting another Exam during an inspection visit must not
			// silently acquire management permissions.
			reason = "Return to Dashboard to manage an editable Exam";
		}
		inspectionStatusLabel.setText("Read-only inspection — " + reason);
	}

	private void updateNewExamSaveState() {

		// Save Exam becomes available only while the New Exam transaction is active and
		// every required identity field is complete.
		saveNewExamButton.setDisable(!creatingNewExam || !isNewExamDetailsComplete());
	}

	private void updateQuestionBookletAddState() {

		// Button availability is derived from the complete current transaction state.
		addQuestionBookletButton.setDisable(!canBeginQuestionBookletAdd(examBox.getValue()));
	}

	private void updateUseSelectedBookletState() {
		deleteExamButton.setDisable(structuralTransactionActive() || isStructureReadOnly(examBox.getValue()));
		boolean transactionActive = structuralTransactionActive();
		Toggle selectedToggle = questionBookletSelectionGroup.getSelectedToggle();
		boolean captureAvailable = selectedToggle != null && selectedToggle.getUserData() instanceof ExamBooklet booklet
				&& canActivateCapture(booklet.getExam());

		// Capture navigation remains independent of permission
		// to change the booklet's structure.
		useSelectedBookletButton.setDisable(transactionActive || !captureAvailable);
		legacyImportRecheckButton.setDisable(!canRecheckLegacyQuestionImport());
		refreshAnswerFileDeleteStates();
		updateCorpusDashboardReturnState();
	}

	private void useSelectedQuestionBookletForCapture() {
		Toggle selectedToggle = questionBookletSelectionGroup.getSelectedToggle();
		if (selectedToggle == null) {
			return;
		}
		Object selectedValue = selectedToggle.getUserData();
		if (!(selectedValue instanceof ExamBooklet booklet)) {
			throw new IllegalStateException("Selected Question booklet has no persisted ExamBooklet");
		}
		if (!canActivateCapture(booklet.getExam()) || structuralTransactionActive()) {
			return;
		}
		captureBookletHandler.accept(booklet);
	}

	/**
	 * Imports and persists one new Answer booklet selected through Exam/Assets.
	 */
	@FunctionalInterface
	public interface AnswerBookletCreationHandler {

		/**
		 * Creates one AnswerFile for an existing Exam.
		 *
		 * @param exam                       owning Exam
		 * @param sourcePath                 user-selected PDF source
		 * @param name                       Answer booklet name
		 * @param containsAnswerExplanations whether explanations are present
		 * @return persisted AnswerFile
		 * @throws IOException  if the source cannot be imported or hashed
		 * @throws SQLException if persistence fails
		 */
		AnswerFile create(Exam exam, Path sourcePath, String name, boolean containsAnswerExplanations)
				throws IOException, SQLException;
	}

	/**
	 * Persistence snapshot for one Question booklet and its current AnswerFile
	 * assignment.
	 *
	 * @param booklet            persisted Question booklet
	 * @param assignedAnswerFile currently assigned AnswerFile, or {@code null}
	 */
	public record BookletSnapshot(ExamBooklet booklet, AnswerFile assignedAnswerFile) {

		/**
		 * Validates the immutable booklet snapshot.
		 */
		public BookletSnapshot {
			if (booklet == null) {
				throw new NullPointerException("booklet");
			}
		}
	}

	/**
	 * Performs one authoritative Exam metadata correction.
	 */
	@FunctionalInterface
	public interface ExamCorrectionHandler {

		/**
		 * Corrects one persisted Exam.
		 *
		 * @param exam           Exam being corrected
		 * @param providerName   corrected provider
		 * @param year           corrected year
		 * @param assessmentName corrected assessment name
		 * @return corrected Exam with the same persistent identity
		 * @throws SQLException if persistence fails
		 * @throws IOException  if managed PDF relocation fails
		 */
		Exam correct(Exam exam, String providerName, int year, String assessmentName) throws SQLException, IOException;
	}

	/**
	 * Complete persisted snapshot for one selected Exam.
	 *
	 * @param exam              authoritative Exam
	 * @param assetExpectations expected and available asset counts
	 * @param booklets          saved Question booklet snapshots
	 * @param answerFiles       saved Answer assets
	 * @param legacyPaperCodes  saved Paper identities by booklet ID
	 */
	public record ExamSnapshot(Exam exam, ExamAssetExpectations assetExpectations, List<BookletSnapshot> booklets,
			List<AnswerFile> answerFiles, Map<Long, String> legacyPaperCodes) {

		/**
		 * Preserves the original four-argument snapshot constructor.
		 *
		 * @param exam              authoritative Exam
		 * @param assetExpectations persisted asset counts
		 * @param booklets          saved booklets
		 * @param answerFiles       saved Answer assets
		 */
		public ExamSnapshot(Exam exam, ExamAssetExpectations assetExpectations, List<BookletSnapshot> booklets,
				List<AnswerFile> answerFiles) {
			this(exam, assetExpectations, booklets, answerFiles, Map.of());
		}

		/**
		 * Validates the snapshot and creates immutable copies of its collections.
		 *
		 * @param exam              authoritative persisted Exam
		 * @param assetExpectations persisted Exam asset expectations
		 * @param booklets          saved Question booklet snapshots
		 * @param answerFiles       saved Answer assets
		 * @param legacyPaperCodes  saved legacy Paper identities by booklet ID
		 */
		public ExamSnapshot {
			Objects.requireNonNull(exam, "exam");
			Objects.requireNonNull(assetExpectations, "assetExpectations");
			Objects.requireNonNull(booklets, "booklets");
			Objects.requireNonNull(answerFiles, "answerFiles");
			Objects.requireNonNull(legacyPaperCodes, "legacyPaperCodes");
			booklets = List.copyOf(booklets);
			answerFiles = List.copyOf(answerFiles);
			legacyPaperCodes = Map.copyOf(legacyPaperCodes);
		}
	}

	/** Resolves exact visible Exam identities for one current Subject operation. */
	@FunctionalInterface
	public interface ExamVisibilityResolver {

		/**
		 * Resolves a fresh corpus visibility snapshot.
		 *
		 * @param subject current Working Subject
		 * @return exact visible local Exam identities
		 * @throws SQLException if authority cannot be resolved
		 */
		Set<Long> resolve(Subject subject) throws SQLException;
	}

	/**
	 * Imports and persists one Question booklet through Exam/Assets.
	 */
	@FunctionalInterface
	public interface QuestionBookletCreationHandler {

		/**
		 * Creates a Question booklet, optionally assigning a saved AnswerFile and, for
		 * legacy intake, its workbook Paper identity in one transaction.
		 *
		 * @param exam                  owning Exam
		 * @param sourcePath            selected source PDF
		 * @param name                  editable booklet Name
		 * @param questionFormat        explicit booklet Type
		 * @param expectedQuestionCount top-level count, or null
		 * @param legacyPaperCode       MCQ, 1, 2, or null for ordinary creation
		 * @param answerFile            existing Answer booklet of this Exam, or null
		 * @return persisted booklet
		 * @throws IOException  if the PDF cannot be imported
		 * @throws SQLException if persistence fails
		 */
		ExamBooklet create(Exam exam, Path sourcePath, String name, ExamBookletQuestionFormat questionFormat,
				Integer expectedQuestionCount, String legacyPaperCode, AnswerFile answerFile)
				throws IOException, SQLException;
	}

	/**
	 * Persistence snapshot required to present Exam/Assets for one Working Subject.
	 *
	 * @param subject      authoritative Working Subject, or {@code null} when
	 *                     cleared
	 * @param exams        Exams belonging to that Subject
	 * @param selectedExam complete snapshot for the Exam to display, or
	 *                     {@code null}
	 */
	public record SubjectSnapshot(Subject subject, List<Exam> exams, ExamSnapshot selectedExam) {

		/**
		 * Validates and freezes the Subject snapshot.
		 */
		public SubjectSnapshot {
			if (exams == null) {
				throw new NullPointerException("exams");
			}

			// Do not expose a mutable repository result across the worker/FX boundary.
			exams = List.copyOf(exams);
		}
	}

	private enum ExamAssetsEntryMode {
		CORRECTION, DASHBOARD, INSPECTION
	}

	private final class PendingQuestionBookletEditor {

		private final Exam exam;
		private final Path sourcePath;
		private final ComboBox<String> nameField = new ComboBox<>();
		private final ToggleGroup formatGroup = new ToggleGroup();
		private final RadioButton mcqButton = new RadioButton("MCQ");
		private final RadioButton writtenButton = new RadioButton("Written Response");
		private final RadioButton bothButton = new RadioButton("Both");
		private final TextField expectedField = new TextField();
		private final Button cancelButton = new Button("Cancel");
		private final Button saveButton = SaveShortcut.create("Save", null, () -> pendingQuestionBookletEditor == this,
				() -> true);
		private final ComboBox<AnswerAssignmentChoice> answerField = new ComboBox<>();

		private PendingQuestionBookletEditor(Exam exam, Path sourcePath) {
			this.exam = exam;
			this.sourcePath = sourcePath;
			configureControls();
		}

		private void cancel() {

			// Nothing has been persisted yet; restore the selected Exam directly from
			// authoritative storage.
			pendingQuestionBookletEditor = null;
			loadSelectedExamSafely(exam);
		}

		private void configureControls() {
			nameField.setId("exam-assets-new-question-name");
			nameField.setMaxWidth(Double.MAX_VALUE);
			if (legacyImportPending) {

				// The confirmed workbook supplies only currently unlinked Papers.
				List<String> available = remainingLegacyPaperNames(exam);
				nameField.setTooltip(new Tooltip("Choose a required workbook Paper not yet linked to another booklet. "
						+ "Once saved, the booklet Name can be edited independently of its Paper link."));
				nameField.setEditable(false);
				nameField.getItems().setAll(available);
				nameField.setValue(available.size() == 1 ? available.getFirst() : null);
			} else {
				nameField.setEditable(true);
				nameField.getItems().setAll(bookletNameSuggestions);
				String defaultName = defaultQuestionBookletName(sourcePath);
				nameField.setValue(defaultName);
				nameField.getEditor().setText(defaultName);
			}
			mcqButton.setId("exam-assets-new-question-format-mcq");
			writtenButton.setId("exam-assets-new-question-format-written");
			bothButton.setId("exam-assets-new-question-format-both");
			mcqButton.setToggleGroup(formatGroup);
			writtenButton.setToggleGroup(formatGroup);
			bothButton.setToggleGroup(formatGroup);
			mcqButton.setUserData(ExamBookletQuestionFormat.MULTIPLE_CHOICE);
			writtenButton.setUserData(ExamBookletQuestionFormat.WRITTEN_RESPONSE);
			bothButton.setUserData(ExamBookletQuestionFormat.MIXED);
			answerField.setId("exam-assets-new-question-answer");
			answerField.setMaxWidth(Double.MAX_VALUE);
			answerField.setTooltip(new Tooltip("Optionally link an existing Answer booklet from this Exam now. "
					+ "Choose No Answer Booklet if none has been added yet."));
			List<AnswerAssignmentChoice> answerChoices = new ArrayList<>();
			answerChoices.add(new AnswerAssignmentChoice(null, NO_ANSWER_BOOKLET));
			for (AnswerFile available : ExamAssetsPane.this.availableAnswerFiles) {

				// This snapshot was loaded for the selected Exam; keep the identity check
				// explicit so a stale UI snapshot cannot offer another Exam's Answer file.
				if (available.getExam().getId() == exam.getId()) {
					answerChoices.add(new AnswerAssignmentChoice(available, available.getName()));
				}
			}
			answerField.getItems().setAll(answerChoices);
			answerField.getSelectionModel().selectFirst();
			expectedField.setId("exam-assets-new-question-expected");
			expectedField.setPrefColumnCount(2);
			expectedField.setMaxWidth(Region.USE_PREF_SIZE);
			cancelButton.setId("exam-assets-new-question-cancel");
			saveButton.setId("exam-assets-new-question-save");
			cancelButton.setOnAction(_ -> cancel());
			saveButton.setOnAction(_ -> save());
			nameField.getEditor().textProperty().addListener((_, _, _) -> updateSaveState());
			nameField.valueProperty().addListener((_, _, _) -> updateSaveState());
			formatGroup.selectedToggleProperty().addListener((_, _, _) -> updateSaveState());
			expectedField.textProperty().addListener((_, _, _) -> updateSaveState());
			updateSaveState();
		}

		private VBox createRow() {
			Label heading = new Label("New Question Booklet");
			heading.setStyle(HEADING_STYLE);
			Label sourceLabel = new Label(sourceFileName(sourcePath.toString()));
			sourceLabel.setId("exam-assets-new-question-source");
			HBox formatControls = new HBox(SPACING, mcqButton, writtenButton, bothButton);
			formatControls.setId("exam-assets-new-question-format-row");
			GridPane metadata = new GridPane();
			metadata.setHgap(SPACING);
			metadata.setVgap(ROW_SPACING);
			metadata.addRow(0, new Label("Name"), nameField);
			metadata.addRow(1, new Label("Type"), formatControls);
			metadata.addRow(2, new Label("Answer"), answerField);
			metadata.addRow(3, new Label("Expected Questions"), expectedField);
			GridPane.setHgrow(nameField, Priority.ALWAYS);
			GridPane.setHgrow(answerField, Priority.ALWAYS);
			Region actionSpacer = new Region();
			HBox.setHgrow(actionSpacer, Priority.ALWAYS);
			HBox actions = new HBox(SPACING, actionSpacer, cancelButton, saveButton);

			// Expected count may remain blank until the source has been inspected.
			VBox row = new VBox(ROW_SPACING, heading, sourceLabel, metadata, actions);
			row.setId("exam-assets-new-question-booklet");
			row.setPadding(SECTION_PADDING);
			row.setStyle(BORDER_STYLE);
			return row;
		}

		private Integer expectedQuestionCount() {
			String text = expectedField.getText().strip();
			if (text.isBlank()) {

				// Blank deliberately means the booklet still requires source review.
				return null;
			}
			try {
				int count = Integer.parseInt(text);
				if (count < 1 || count > 99) {
					throw new IllegalArgumentException("Expected Questions must be between 1 and 99 when supplied.");
				}
				return count;
			} catch (NumberFormatException exception) {
				throw new IllegalArgumentException("Expected Questions must be a positive whole number.");
			}
		}

		private boolean hasValidValues() {
			String name = selectedBookletName();
			if (name.isBlank() || selectedFormat() == null) {
				return false;
			}
			if (legacyImportPending && !remainingLegacyPaperNames(exam).contains(name)) {

				// Do not allow typed or stale names to bypass the
				// workbook's authoritative remaining Paper choices.
				return false;
			}
			try {
				expectedQuestionCount();
				return true;
			} catch (IllegalArgumentException exception) {
				return false;
			}
		}

		private void save() {
			if (saveButton.isDisabled()) {
				return;
			}
			try {
				String name = selectedBookletName();
				String paperCode = legacyImportPending ? legacyPaperCode(name) : null;
				ExamBooklet created = questionBookletCreationHandler.create(exam, sourcePath, name, selectedFormat(),
						expectedQuestionCount(), paperCode, selectedAnswerFile());
				pendingQuestionBookletEditor = null;

				// Reload the same transaction's booklet, legacy Paper and Answer link
				// before rebuilding the saved editing row and entering inspection.
				loadSelectedExamSafely(exam);
				selectQuestionBooklet(created.getId());
				questionBookletViewHandler.accept(created);
			} catch (IOException | SQLException | IllegalArgumentException | IllegalStateException exception) {
				String message = exception.getMessage();
				if (message == null || message.isBlank()) {
					message = exception.getClass().getSimpleName();
				}

				// Keep the pending editor and chosen Answer visible for correction.
				showBookletError(message);
			}
		}

		private AnswerFile selectedAnswerFile() {
			AnswerAssignmentChoice selected = answerField.getValue();

			// The deliberate No Answer Booklet option is represented by null.
			return selected == null ? null : selected.answerFile();
		}

		private String selectedBookletName() {
			String name = legacyImportPending ? nameField.getValue() : nameField.getEditor().getText();
			return name == null ? "" : name.strip();
		}

		private ExamBookletQuestionFormat selectedFormat() {
			Toggle selected = formatGroup.getSelectedToggle();
			if (selected == null) {
				return null;
			}

			// Every Type toggle carries the exact persisted enum value.
			return (ExamBookletQuestionFormat) selected.getUserData();
		}

		private void updateSaveState() {

			// Source selection is already complete; Save depends only on valid structural
			// metadata.
			saveButton.setDisable(!hasValidValues());
		}
	}

	// Keep a real object for the No Answer Booklet choice so selection is distinct
	// from an uninitialised ComboBox value.
	private record AnswerAssignmentChoice(AnswerFile answerFile, String label) {

		@Override
		public String toString() {
			return label;
		}
	}

	private final class PendingAnswerBookletEditor {

		private final Exam exam;
		private final Path sourcePath;
		private final TextField nameField = new TextField();
		private final CheckBox explanationsField = new CheckBox("Contains answer explanations");
		private final Button cancelButton = new Button("Cancel");
		private final Button saveButton = SaveShortcut.create("Save", null, () -> pendingAnswerBookletEditor == this,
				() -> true);

		private PendingAnswerBookletEditor(Exam exam, Path sourcePath) {
			this.exam = exam;
			this.sourcePath = sourcePath;
			configureControls();
		}

		private void cancel() {

			// Nothing has been persisted yet. Re-read the Exam to restore exactly its
			// authoritative Answer rows and Question-booklet Answer choices.
			pendingAnswerBookletEditor = null;
			loadSelectedExamSafely(exam);
		}

		private void configureControls() {
			nameField.setId("exam-assets-new-answer-name");
			nameField.setText(defaultAnswerBookletName(sourcePath));
			nameField.setMaxWidth(Double.MAX_VALUE);
			explanationsField.setId("exam-assets-new-answer-explanations");
			cancelButton.setId("exam-assets-new-answer-cancel");
			saveButton.setId("exam-assets-new-answer-save");
			cancelButton.setOnAction(_ -> cancel());
			saveButton.setOnAction(_ -> save());

			// A blank descriptive name cannot become a persisted AnswerFile.
			nameField.textProperty().addListener((_, _, _) -> updateSaveState());
			updateSaveState();
		}

		private VBox createRow() {
			Label heading = new Label("New Answer Booklet");
			heading.setStyle(HEADING_STYLE);
			Label sourceLabel = new Label(sourceFileName(sourcePath.toString()));
			sourceLabel.setId("exam-assets-new-answer-source");
			GridPane metadata = new GridPane();
			metadata.setHgap(SPACING);
			metadata.setVgap(ROW_SPACING);
			metadata.addRow(0, new Label("Name"), nameField);
			GridPane.setHgrow(nameField, Priority.ALWAYS);
			Region actionSpacer = new Region();
			HBox.setHgrow(actionSpacer, Priority.ALWAYS);
			HBox actions = new HBox(SPACING, actionSpacer, cancelButton, saveButton);

			// The selected source remains visible while the user supplies only the
			// metadata that is not derivable from the PDF itself.
			VBox row = new VBox(ROW_SPACING, heading, sourceLabel, metadata, explanationsField, actions);
			row.setId("exam-assets-new-answer-booklet");
			row.setPadding(SECTION_PADDING);
			row.setStyle(BORDER_STYLE);
			return row;
		}

		private void save() {
			String name = nameField.getText().strip();
			if (name.isBlank()) {
				return;
			}
			try {
				answerBookletCreationHandler.create(exam, sourcePath, name, explanationsField.isSelected());
				pendingAnswerBookletEditor = null;

				// Rebuild both sections so the new Answer asset is immediately available
				// in every Question booklet's Answer dropdown.
				loadSelectedExamSafely(exam);
			} catch (IOException | SQLException | IllegalArgumentException | IllegalStateException exception) {
				String message = exception.getMessage();
				if (message == null || message.isBlank()) {
					message = exception.getClass().getSimpleName();
				}

				// Leave the pending editor intact so metadata can be corrected or the
				// operation cancelled after a failed persistence attempt.
				showAnswerFileError("Answer booklet could not be added.", message);
			}
		}

		private void updateSaveState() {

			// The source has already been selected; only a meaningful Answer asset name
			// is required before persistence can proceed.
			saveButton.setDisable(nameField.getText().isBlank());
		}
	}

	private final class QuestionBookletEditor {

		// Booklet assignment and editing state.
		private AnswerFile assignedAnswerFile;
		private ExamBooklet booklet;
		private boolean editing;

		// Controls and initial workflow state (initialisation order retained).
		private final RadioButton selectionButton = new RadioButton();
		private final Label heading = new Label();
		private final ComboBox<String> nameField = new ComboBox<>();
		private final ToggleGroup formatGroup = new ToggleGroup();
		private final RadioButton mcqButton = new RadioButton("MCQ");
		private final RadioButton writtenButton = new RadioButton("Written Response");
		private final RadioButton bothButton = new RadioButton("Both");
		private final TextField expectedField = new TextField();
		private final Button viewButton = new Button("View");
		private final Button editButton = new Button("Edit");
		private final Button cancelButton = new Button("Cancel");
		private final Button saveButton = SaveShortcut.create("Save", null, () -> this.editing, () -> true);
		private final ComboBox<AnswerAssignmentChoice> answerField = new ComboBox<>();
		private final Button deleteButton = new Button("Delete");
		private final ComboBox<String> legacyPaperField = new ComboBox<>();
		private final Button legacyPaperSaveButton = SaveShortcut.create("Save Paper Link", null,
				() -> !this.legacyPaperField.isDisabled(), () -> true);
		private final HBox legacyPaperRow = new HBox(SPACING, new Label("Legacy Paper"), legacyPaperField,
				legacyPaperSaveButton);

		// Restore either the exact assigned AnswerFile or the explicit No Answer
		// Booklet option.
		private QuestionBookletEditor(ExamBooklet booklet, AnswerFile assignedAnswerFile) {
			this.booklet = booklet;
			this.assignedAnswerFile = assignedAnswerFile;

			// Configure controls owned by this booklet row before persisted values are
			// applied to them.
			configureEditorControls();
			applyPersistedValues();
			setEditing(false);
		}

		private void applyPersistedValues() {
			heading.setText(booklet.getName());
			nameField.setValue(booklet.getName());
			nameField.getEditor().setText(booklet.getName());
			formatGroup.selectToggle(null);
			switch (booklet.getQuestionFormat()) {
			case MULTIPLE_CHOICE -> mcqButton.setSelected(true);
			case WRITTEN_RESPONSE -> writtenButton.setSelected(true);
			case MIXED -> bothButton.setSelected(true);
			case UNSPECIFIED -> {

				// Legacy UNSPECIFIED data remains visible as an unselected Type until the
				// user deliberately classifies the booklet.
			}
			}
			expectedField.setText(
					booklet.getExpectedQuestionCount() == null ? "" : booklet.getExpectedQuestionCount().toString());
			AnswerAssignmentChoice matchingChoice = answerField.getItems().stream()
					.filter(choice -> sameAnswerAssignment(choice.answerFile(), assignedAnswerFile)).findFirst()
					.orElse(null);
			if (matchingChoice == null) {

				// Do not assume the choice list is populated. If construction order or stale
				// persisted data means the matching entry is absent, create the exact choice
				// required to represent the authoritative assignment.
				if (assignedAnswerFile == null) {
					matchingChoice = new AnswerAssignmentChoice(null, NO_ANSWER_BOOKLET);
					answerField.getItems().add(0, matchingChoice);
				} else {
					matchingChoice = new AnswerAssignmentChoice(assignedAnswerFile, assignedAnswerFile.getName());
					answerField.getItems().add(matchingChoice);
				}
			}
			answerField.setValue(matchingChoice);
			refreshLegacyPaperChoices();
		}

		private void beginEdit() {
			if (isStructureReadOnly(booklet.getExam()) || editingBookletEditor != null || editingExamDetails
					|| pendingQuestionBookletEditor != null || pendingAnswerBookletEditor != null) {
				return;
			}

			// Only one structural row edit may be staged.
			editingBookletEditor = this;
			setEditing(true);
			editExamButton.setDisable(true);
			refreshQuestionBookletActionStates();
			updateUseSelectedBookletState();
			updateQuestionBookletAddState();
			updateAnswerBookletAddState();

			// Inspect the authoritative PDF without activating
			// this booklet for Question capture.
			questionBookletViewHandler.accept(booklet);
		}

		private void cancelEdit() {

			// Cancel restores the last authoritative persisted values without writing.
			applyPersistedValues();
			editingBookletEditor = null;
			setEditing(false);
			setExamDetailsEditing(false);
			refreshQuestionBookletActionStates();
			updateUseSelectedBookletState();
			updateQuestionBookletAddState();
			updateAnswerBookletAddState();
		}

		private void configureEditorControls() {
			long bookletId = booklet.getId();
			selectionButton.setId("exam-assets-question-select-" + bookletId);
			selectionButton.setToggleGroup(questionBookletSelectionGroup);

			// Store the authoritative booklet object on the selection control so capture
			// activation does not need to reconstruct domain state from presentation text.
			selectionButton.setUserData(booklet);
			nameField.setId("exam-assets-question-name-" + bookletId);
			nameField.setEditable(true);
			nameField.setMaxWidth(Double.MAX_VALUE);
			nameField.getItems().setAll(bookletNameSuggestions);
			legacyPaperField.setId("exam-assets-question-legacy-paper-" + bookletId);
			legacyPaperField.setMaxWidth(Double.MAX_VALUE);
			legacyPaperField.setTooltip(new Tooltip("Identify the workbook Paper represented by this saved booklet. "
					+ "The persisted link survives booklet Name changes and repeat imports. "
					+ "Papers linked elsewhere in this Exam cannot be chosen."));
			legacyPaperSaveButton.setId("exam-assets-question-legacy-link-" + bookletId);
			legacyPaperSaveButton.setMinWidth(Region.USE_PREF_SIZE);
			legacyPaperSaveButton.setTooltip(new Tooltip("Save the selected Paper identity for this booklet. "
					+ "The link is normally assigned once and reused when importing the workbook again."));
			legacyPaperSaveButton.setOnAction(_ -> saveLegacyPaperLink());
			legacyPaperField.valueProperty().addListener((_, _, _) -> updateLegacyPaperLinkActionState());
			mcqButton.setId("exam-assets-question-format-mcq-" + bookletId);
			writtenButton.setId("exam-assets-question-format-written-" + bookletId);
			bothButton.setId("exam-assets-question-format-both-" + bookletId);
			mcqButton.setToggleGroup(formatGroup);
			writtenButton.setToggleGroup(formatGroup);
			bothButton.setToggleGroup(formatGroup);

			// Each radio button carries the exact enum value that will be persisted.
			mcqButton.setUserData(ExamBookletQuestionFormat.MULTIPLE_CHOICE);
			writtenButton.setUserData(ExamBookletQuestionFormat.WRITTEN_RESPONSE);
			bothButton.setUserData(ExamBookletQuestionFormat.MIXED);
			expectedField.setId("exam-assets-question-expected-" + bookletId);
			expectedField.setPrefColumnCount(2);
			expectedField.setMaxWidth(Region.USE_PREF_SIZE);
			answerField.setId("exam-assets-question-answer-" + bookletId);
			answerField.setMaxWidth(Double.MAX_VALUE);
			List<AnswerAssignmentChoice> answerChoices = new ArrayList<>();
			answerChoices.add(new AnswerAssignmentChoice(null, NO_ANSWER_BOOKLET));

			// Answer assets are loaded once for the selected Exam and shared by every
			// Question-booklet editor.
			for (AnswerFile answerFile : ExamAssetsPane.this.availableAnswerFiles) {
				answerChoices.add(new AnswerAssignmentChoice(answerFile, answerFile.getName()));
			}
			answerField.getItems().setAll(answerChoices);
			viewButton.setId("exam-assets-question-view-" + bookletId);
			viewButton.setMinWidth(Region.USE_PREF_SIZE);
			viewButton.setOnAction(_ -> questionBookletViewHandler.accept(booklet));
			deleteButton.setId("exam-assets-question-delete-" + bookletId);
			deleteButton.setMinWidth(Region.USE_PREF_SIZE);
			deleteButton.setOnAction(_ -> {

				// Recheck structural authority rather than relying exclusively
				// on the disabled state of the Delete control.
				if (isStructureReadOnly(booklet.getExam()) || creatingNewExam || editingExamDetails
						|| editingBookletEditor != null || pendingQuestionBookletEditor != null
						|| pendingAnswerBookletEditor != null) {
					return;
				}

				// Deletion retains the existing application confirmation.
				// It must be possible to remove an extra saved booklet
				// while resolving a pending legacy import.
				questionBookletDeleteHandler.accept(booklet);
			});
			editButton.setId("exam-assets-question-edit-" + bookletId);
			cancelButton.setId("exam-assets-question-cancel-" + bookletId);
			saveButton.setId("exam-assets-question-save-" + bookletId);
			editButton.setOnAction(_ -> beginEdit());
			cancelButton.setOnAction(_ -> cancelEdit());
			saveButton.setOnAction(_ -> saveEdit());

			// Save becomes available only when the staged row differs from persistence and
			// all entered values remain valid.
			nameField.getEditor().textProperty().addListener((_, _, _) -> updateActionState());
			formatGroup.selectedToggleProperty().addListener((_, _, _) -> updateActionState());
			expectedField.textProperty().addListener((_, _, _) -> updateActionState());
			answerField.valueProperty().addListener((_, _, _) -> updateActionState());
			ExamBooklet activeBooklet = activeBookletSupplier.get();
			if (activeBooklet != null && activeBooklet.getId() == bookletId) {

				// Re-entering Exam/Assets preserves the current capture booklet as the
				// initially selected Question booklet.
				selectionButton.setSelected(true);
			}
		}

		private VBox createRow() {
			heading.setStyle(HEADING_STYLE);
			heading.setId("exam-assets-question-heading-" + booklet.getId());
			heading.setMinWidth(0);
			heading.setMaxWidth(110);
			Label source = new Label(sourceFileName(booklet.getSourceDocument().getRelativePath()));
			source.setId("exam-assets-question-source-" + booklet.getId());
			source.setMinWidth(0);
			source.setMaxWidth(Double.MAX_VALUE);
			source.setTooltip(new Tooltip(source.getText()));
			HBox.setHgrow(source, Priority.ALWAYS);
			HBox headingRow = new HBox(SPACING, selectionButton, heading, source, viewButton, deleteButton);
			headingRow.setId("exam-assets-question-heading-row-" + booklet.getId());
			HBox formatControls = new HBox(SPACING, mcqButton, writtenButton, bothButton);
			formatControls.setId("exam-assets-question-format-row-" + booklet.getId());
			GridPane metadata = new GridPane();
			metadata.setId("exam-assets-question-metadata-" + booklet.getId());
			metadata.setHgap(SPACING);
			metadata.setVgap(ROW_SPACING);
			metadata.addRow(0, new Label("Name"), nameField);
			metadata.addRow(1, new Label("Type"), formatControls);
			metadata.addRow(2, new Label("Answer"), answerField);
			GridPane.setHgrow(nameField, Priority.ALWAYS);
			GridPane.setHgrow(answerField, Priority.ALWAYS);

			// The legacy link row occupies no layout space outside
			// a pending legacy workbook import.
			legacyPaperRow.setId("exam-assets-question-legacy-row-" + booklet.getId());
			HBox.setHgrow(legacyPaperField, Priority.ALWAYS);
			Label expectedLabel = new Label("Expected Questions");
			expectedLabel.setMinWidth(Region.USE_PREF_SIZE);
			Region actionSpacer = new Region();
			HBox.setHgrow(actionSpacer, Priority.ALWAYS);
			HBox expectedActionsRow = new HBox(SPACING, expectedLabel, expectedField, actionSpacer, editButton,
					cancelButton, saveButton);
			expectedActionsRow.setId("exam-assets-question-expected-actions-" + booklet.getId());
			VBox row = new VBox(ROW_SPACING, headingRow, metadata, legacyPaperRow, expectedActionsRow);
			row.setId("exam-assets-question-booklet-" + booklet.getId());
			row.setPadding(SECTION_PADDING);
			row.setStyle(BORDER_STYLE);
			return row;
		}

		private Integer editedExpectedQuestionCount() {
			String text = expectedField.getText().strip();
			if (text.isBlank()) {

				// Null remains meaningful for a booklet that has not yet been reviewed.
				return null;
			}
			try {
				int count = Integer.parseInt(text);
				if (count < 1 || count > 99) {

					// Expected top-level Question counts are deliberately constrained to the
					// agreed two-digit range.
					throw new IllegalArgumentException("Expected Questions must be between 1 and 99 when supplied.");
				}
				return count;
			} catch (NumberFormatException exception) {
				throw new IllegalArgumentException("Expected Questions must be a positive whole number.");
			}
		}

		private String editedName() {
			return nameField.getEditor().getText().strip();
		}

		private boolean hasValidEditedValues() {
			if (editedName().isBlank() || selectedFormat() == null) {
				return false;
			}
			try {
				editedExpectedQuestionCount();
				return true;
			} catch (IllegalArgumentException exception) {

				// Invalid numeric text is staged visibly but cannot be persisted.
				return false;
			}
		}

		private boolean isDirty() {
			return !editedName().equals(booklet.getName()) || selectedFormat() != booklet.getQuestionFormat()
					|| !java.util.Objects.equals(safeEditedExpectedQuestionCount(), booklet.getExpectedQuestionCount())
					|| !sameAnswerAssignment(selectedAnswerFile(), assignedAnswerFile);
		}

		private void refreshLegacyPaperChoices() {
			List<String> required = requiredLegacyPaperNames(booklet.getExam());
			boolean visible = legacyImportPending && !required.isEmpty();
			legacyPaperRow.setVisible(visible);
			legacyPaperRow.setManaged(visible);
			if (!visible) {
				legacyPaperField.getItems().clear();
				legacyPaperField.setValue(null);
				legacyPaperSaveButton.setDisable(true);
				return;
			}
			String current = selectedLegacyPaperCodes.get(booklet.getId());
			List<String> choices = new ArrayList<>();
			choices.add("(Not linked)");
			for (String name : required) {
				String code = legacyPaperCode(name);
				boolean linkedElsewhere = selectedLegacyPaperCodes.entrySet().stream()
						.anyMatch(entry -> entry.getKey() != booklet.getId() && code.equals(entry.getValue()));
				if (!linkedElsewhere) {
					choices.add(name);
				}
			}

			// Preserve a historical Paper identity in the editor even
			// when it is not required by this workbook, so the user
			// can explicitly correct or unlink it.
			String selected = current == null ? "(Not linked)" : legacyPaperName(current);
			if (!choices.contains(selected)) {
				choices.add(selected);
			}
			legacyPaperField.getItems().setAll(choices);
			legacyPaperField.setValue(selected);
			updateLegacyPaperLinkActionState();
		}

		private Integer safeEditedExpectedQuestionCount() {
			try {
				return editedExpectedQuestionCount();
			} catch (IllegalArgumentException exception) {

				// Invalid text is always considered different from authoritative
				// persistence, while Save remains disabled by validation.
				return Integer.MIN_VALUE;
			}
		}

		private boolean sameAnswerAssignment(AnswerFile first, AnswerFile second) {
			if (first == null || second == null) {
				return first == second;
			}

			// Persistent identity, rather than object instance, defines the assignment.
			return first.getId() == second.getId();
		}

		private void saveEdit() {
			if (!editing || saveButton.isDisabled()) {
				return;
			}
			try {
				ExamBookletQuestionFormat format = selectedFormat();
				Integer expectedQuestionCount = editedExpectedQuestionCount();

				// Metadata and Answer assignment are committed by one repository transaction
				// so Save cannot leave only part of the row updated.
				ExamBooklet updated = answerWriter.updateBookletConfiguration(booklet, editedName(), format,
						expectedQuestionCount, selectedAnswerFile());
				bookletMetadataUpdatedHandler.accept(updated);
				editingBookletEditor = null;

				// Re-read both Question and Answer relationships from persistence after the
				// successful transaction.
				loadSelectedExamSafely(updated.getExam());
			} catch (SQLException | IllegalArgumentException | IllegalStateException exception) {
				showBookletError(exception.getMessage());
			}
		}

		private void saveLegacyPaperLink() {
			if (legacyPaperSaveButton.isDisabled()) {
				return;
			}
			String selected = legacyPaperField.getValue();
			String paperCode = "(Not linked)".equals(selected) ? null : legacyPaperCode(selected);
			try {

				// Only the persisted Paper identity changes.
				// Booklet Name, Type, Answer and PDF are untouched.
				examWriter.updateLegacyPaperCode(booklet, paperCode);
				loadSelectedExamSafely(booklet.getExam());
			} catch (SQLException | IllegalArgumentException | IllegalStateException exception) {
				showBookletError(exception.getMessage());
			}
		}

		private AnswerFile selectedAnswerFile() {
			AnswerAssignmentChoice choice = answerField.getValue();

			// A missing or explicit No Answer Booklet choice both mean no assignment.
			return choice == null ? null : choice.answerFile();
		}

		private ExamBookletQuestionFormat selectedFormat() {
			Toggle selected = formatGroup.getSelectedToggle();
			if (selected == null) {
				return null;
			}

			// Every Type toggle stores the exact persisted enum value it represents.
			return (ExamBookletQuestionFormat) selected.getUserData();
		}

		private void setEditing(boolean editing) {
			this.editing = editing;
			nameField.setDisable(!editing);
			mcqButton.setDisable(!editing);
			writtenButton.setDisable(!editing);
			bothButton.setDisable(!editing);
			expectedField.setDisable(!editing);
			answerField.setDisable(!editing);
			updateActionState();
		}

		private void updateActionState() {
			boolean readOnly = isStructureReadOnly(booklet.getExam());
			boolean anotherStructuralTransaction = editingExamDetails || pendingQuestionBookletEditor != null
					|| pendingAnswerBookletEditor != null
					|| (editingBookletEditor != null && editingBookletEditor != this);
			editButton.setDisable(editing || readOnly || anotherStructuralTransaction);

			// Structural deletion follows the same ownership
			// restrictions as metadata correction.
			deleteButton.setDisable(editing || readOnly || anotherStructuralTransaction);
			cancelButton.setDisable(!editing);
			saveButton.setDisable(readOnly || !editing || !hasValidEditedValues() || !isDirty());
			updateLegacyPaperLinkActionState();
		}

		private void updateLegacyPaperLinkActionState() {
			boolean unavailable = !legacyImportPending || isStructureReadOnly(booklet.getExam()) || creatingNewExam
					|| editingExamDetails || editingBookletEditor != null || pendingQuestionBookletEditor != null
					|| pendingAnswerBookletEditor != null;
			String selected = legacyPaperField.getValue();
			String selectedCode = selected == null || "(Not linked)".equals(selected) ? null
					: legacyPaperCode(selected);
			String storedCode = selectedLegacyPaperCodes.get(booklet.getId());
			legacyPaperField.setDisable(unavailable);
			legacyPaperSaveButton.setDisable(unavailable || Objects.equals(selectedCode, storedCode));
		}
	}
}
