package au.edu.eq.questionbank.ui.exam;

import java.io.File;
import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.LocalDateTime;
import java.time.Year;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Supplier;

import au.edu.eq.questionbank.model.Exam;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.pdf.PrintableAssessmentPlan;
import au.edu.eq.questionbank.pdf.PrintableExamSettings;
import au.edu.eq.questionbank.pdf.PrintableQuestionNumbering;
import au.edu.eq.questionbank.ui.SaveShortcut;
import au.edu.eq.questionbank.ui.ScreenAwareWindows;
import au.edu.eq.questionbank.ui.model.ExamBuilderDraft;
import au.edu.eq.questionbank.ui.model.ExamBuilderDraftFile;
import au.edu.eq.questionbank.ui.model.ExamSelectionOutcome;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionRequest;
import au.edu.eq.questionbank.ui.model.SqliteMockExamStore;
import au.edu.eq.questionbank.ui.pdf.PdfWorkspacePane;
import javafx.concurrent.Task;
import javafx.event.ActionEvent;
import javafx.geometry.Insets;
import javafx.geometry.Orientation;
import javafx.geometry.Pos;
import javafx.geometry.Rectangle2D;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ChoiceDialog;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.Separator;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.FlowPane;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import javafx.stage.Window;
import javafx.util.StringConverter;

/**
 * Displays and edits the ordered Question selections for a mock examination
 * without modifying Question Bank records.
 */
public final class ExamBuilderDialog extends Dialog<Void> {

	private final Button addButton = new Button("Add Questions...");
	private final ExamBuilderDraft draft;
	private final Button moveDownButton = new Button("Move down");
	private final Button moveUpButton = new Button("Move up");
	private final ListView<PrintableQuestionNumbering.NumberedQuestion> questionList = new ListView<>();
	private final BiFunction<Window, ExamBuilderDraft.Section, Optional<List<Question>>> questionSelector;
	private final Button removeButton = new Button("Remove");
	private final ComboBox<ExamBuilderDraft.Section> sectionBox = new ComboBox<>();
	private final Label summaryLabel = new Label();
	private final Label totalLabel = new Label();
	private final Button transferButton = new Button();
	private final VBox workspace = new VBox(12);
	private final Button generateButton = new Button("Generate Examination...");
	private boolean generating;
	private GenerationAction generationAction;
	private Path managedDataRoot;
	private final TextField paperOnePerusalField = new TextField("5");
	private final TextField paperOneWorkingField = new TextField("90");
	private final TextField paperTwoPerusalField = new TextField("5");
	private final TextField paperTwoWorkingField = new TextField("90");
	private final Label statusLabel = new Label();
	private final TextField yearField = new TextField(Integer.toString(Year.now().getValue()));
	private boolean dirty;
	private ExamBuilderDraftFile draftFileService;
	private final Button openDraftButton = new Button("Open Draft...");
	private final Button saveDraftButton = SaveShortcut.create("Save Draft...", getDialogPane(),
			() -> this.managedStore == null || !this.managedWritable, () -> !this.generating && !this.printing);
	private final Supplier<List<Question>> corpusSupplier;
	private PrintableExamSettings committedSettings;
	private final Button deleteManagedDraftButton = new Button("Delete saved draft...");
	private final Button finaliseButton = new Button("Finalise examination...");
	private boolean managedIncludePaperTwo = true;
	private AnnualQuestionSelector managedQuestionSelector;
	private SqliteMockExamStore managedStore;
	private boolean managedWritable;
	private final Button newExamButton = new Button("New examination");
	private final Button openManagedExamButton = new Button("Open saved...");
	private final Button resetYearButton = new Button("Reset assessment year...");
	private final Button saveManagedExamButton = SaveShortcut.create("Save to Question Bank", getDialogPane(),
			() -> this.managedStore != null && this.managedWritable, () -> !this.generating && !this.printing);
	private final CheckBox includePaperTwoCheckBox = new CheckBox("Include Paper 2");
	private final Label paperTwoLabel = new Label("Paper 2");
	private final ComboBox<Path> previewFiles = new ComboBox<>();
	private final VBox previewPanel = new VBox(8);
	private long previewRequest;
	private final SplitPane previewSplit = new SplitPane();
	private final Label previewStatus = new Label("Generate the examination to preview its PDFs.");
	private final PdfWorkspacePane previewWorkspace = new PdfWorkspacePane();
	private Path previewedPdf;
	private PdfPrintAction printAction = GeneratedExamPdfPrinter::print;
	private final Button printButton = new Button("Print PDF...");
	private boolean printing;
	private final Label printStatus = new Label();
	private CompleteQuestionSelector completeQuestionSelector;
	private Runnable outputAuthority = () -> {
		throw new IllegalStateException("Examination output authority has not been configured.");
	};

	/**
	 * Creates an examination builder supporting standalone Question selection.
	 *
	 * <p>
	 * Use the constructor accepting a complete corpus supplier when multipart
	 * Question selection is required.
	 *
	 * @param owner            owning application window
	 * @param draft            editable examination selections
	 * @param questionSelector read-only selection operation
	 * @throws NullPointerException if any argument is null
	 */
	public ExamBuilderDialog(Window owner, ExamBuilderDraft draft,
			BiFunction<Window, ExamBuilderDraft.Section, Optional<List<Question>>> questionSelector) {
		this(owner, draft, questionSelector, null);
	}

	/**
	 * Creates an examination builder supporting complete top-level Question
	 * selection.
	 *
	 * @param owner            owning application window
	 * @param draft            editable examination selections
	 * @param questionSelector read-only selection operation
	 * @param corpusSupplier   complete stored Question retrieval, or null to permit
	 *                         standalone selections only
	 * @throws NullPointerException if owner, draft or questionSelector is null
	 */
	public ExamBuilderDialog(Window owner, ExamBuilderDraft draft,
			BiFunction<Window, ExamBuilderDraft.Section, Optional<List<Question>>> questionSelector,
			Supplier<List<Question>> corpusSupplier) {
		this.draft = Objects.requireNonNull(draft, "draft");
		this.questionSelector = Objects.requireNonNull(questionSelector, "questionSelector");
		this.corpusSupplier = corpusSupplier;
		initOwner(Objects.requireNonNull(owner, "owner"));
		configureDialog();
		configureControls();
		configureHandlers();
		configureLayout();
		refresh();
	}

	/**
	 * Configures a selector supporting both manual Question additions and complete
	 * generated examination candidates.
	 *
	 * <p>
	 * Call before displaying the Exam Builder. When configured, this selector
	 * supersedes the existing section-only selector for Question selection
	 * operations.
	 *
	 * @param selector selection operation supporting both modes
	 * @throws NullPointerException  if the selector is null
	 * @throws IllegalStateException if the dialog is already showing or the
	 *                               complete selector has already been configured
	 */
	public void configureCompleteQuestionSelector(CompleteQuestionSelector selector) {
		if (isShowing() || completeQuestionSelector != null) {
			throw new IllegalStateException(
					"The complete Question selector must be configured " + "once, before displaying the Exam Builder.");
		}
		completeQuestionSelector = Objects.requireNonNull(selector, "selector");
	}

	/**
	 * Enables saving and reopening examination drafts.
	 *
	 * <p>
	 * Call after configuring generation and before displaying the dialog.
	 *
	 * @param service portable examination draft-file service
	 * @throws NullPointerException  if service is null
	 * @throws IllegalStateException if generation has not been configured or
	 *                               draft-file controls already exist
	 */
	public void configureDraftFiles(ExamBuilderDraftFile service) {
		if (generationAction == null) {
			throw new IllegalStateException("Configure generation first.");
		}
		if (draftFileService != null) {
			throw new IllegalStateException("Draft-file controls are already configured.");
		}
		draftFileService = Objects.requireNonNull(service, "service");
		openDraftButton.setId("exam-builder-open-draft");
		saveDraftButton.setId("exam-builder-save-draft");
		openDraftButton.setOnAction(_ -> chooseOpenDraft());
		saveDraftButton.setOnAction(_ -> chooseSaveDraft());
		HBox fileActions = new HBox(8, openDraftButton, saveDraftButton);
		fileActions.setAlignment(Pos.CENTER_LEFT);
		workspace.getChildren().add(0, fileActions);

		// Metadata changes invalidate the previous finalisation
		// result as well as marking the draft as unsaved.
		for (TextField field : List.of(yearField, paperOnePerusalField, paperOneWorkingField, paperTwoPerusalField,
				paperTwoWorkingField)) {
			field.textProperty().addListener((_, _, _) -> {
				dirty = true;
				clearFinalisationFailure();
			});
		}
		setOnCloseRequest(event -> {

			// Do not close the examination while a native print
			// dialog or print submission is still active.
			if (generating || printing || !confirmDiscardChanges()) {
				event.consume();
			}
		});
		dirty = !draft.isEmpty();
	}

	/**
	 * Enables examination metadata entry, optional Paper 2 and PDF generation.
	 *
	 * <p>
	 * Call once before displaying the dialog. Generated files must be placed
	 * outside the application's managed data root.
	 *
	 * @param action          examination generation operation
	 * @param managedDataRoot authoritative managed data directory
	 * @throws NullPointerException  if either argument is null
	 * @throws IllegalStateException if generation is already configured
	 */
	public void configureGeneration(GenerationAction action, Path managedDataRoot) {
		if (generationAction != null) {
			throw new IllegalStateException("Generation is already configured.");
		}
		this.generationAction = Objects.requireNonNull(action, "action");
		this.managedDataRoot = Objects.requireNonNull(managedDataRoot, "managedDataRoot");
		yearField.setId("exam-builder-year");
		paperOnePerusalField.setId("exam-builder-paper-one-perusal");
		paperOneWorkingField.setId("exam-builder-paper-one-working");
		paperTwoPerusalField.setId("exam-builder-paper-two-perusal");
		paperTwoWorkingField.setId("exam-builder-paper-two-working");
		paperTwoLabel.setId("exam-builder-paper-two-label");
		includePaperTwoCheckBox.setId("exam-builder-include-paper-two");
		includePaperTwoCheckBox.setSelected(managedIncludePaperTwo);
		includePaperTwoCheckBox.setTooltip(new Tooltip(
				"Include a second written-response paper. " + "Transfer or remove its Questions before excluding it."));
		includePaperTwoCheckBox.setOnAction(_ -> changePaperTwoInclusion());
		generateButton.setId("exam-builder-generate");
		statusLabel.setId("exam-builder-status");
		statusLabel.setWrapText(true);
		GridPane metadata = new GridPane();
		metadata.setHgap(12);
		metadata.setVgap(8);
		for (TextField field : List.of(yearField, paperOnePerusalField, paperOneWorkingField, paperTwoPerusalField,
				paperTwoWorkingField)) {
			field.setPrefColumnCount(6);
			field.setMaxWidth(90);
		}
		metadata.add(new Label("Assessment year"), 0, 0);
		metadata.add(yearField, 1, 0);
		metadata.add(includePaperTwoCheckBox, 2, 0);
		metadata.add(new Label("Perusal (minutes)"), 1, 1);
		metadata.add(new Label("Working (minutes)"), 2, 1);
		metadata.add(new Label("Paper 1"), 0, 2);
		metadata.add(paperOnePerusalField, 1, 2);
		metadata.add(paperOneWorkingField, 2, 2);
		metadata.add(paperTwoLabel, 0, 3);
		metadata.add(paperTwoPerusalField, 1, 3);
		metadata.add(paperTwoWorkingField, 2, 3);
		workspace.getChildren().addAll(0, List.of(metadata, new Separator()));
		workspace.getChildren().addAll(new Separator(), generateButton, statusLabel);
		generateButton.setOnAction(_ -> chooseGenerationDirectory());
		setOnCloseRequest(event -> {
			if (generating || printing) {
				event.consume();
			}
		});
		updatePaperTwoControls();
		updateActionState();
	}

	/**
	 * Enables managed examination access, annual Question reservations and
	 * coordinator-controlled finalisation.
	 *
	 * <p>
	 * Configure generation and portable draft files before calling this method.
	 * Imported Subjects retain local file-based drafting but cannot modify
	 * authoritative examination usage.
	 *
	 * @param store                managed examination persistence boundary
	 * @param locallyAuthoritative whether managed writes are permitted
	 * @param selector             Question selector accepting annual reservation
	 *                             information
	 * @throws NullPointerException  if store or selector is null
	 * @throws IllegalStateException if required controls are not configured or
	 *                               managed examination controls already exist
	 */
	public void configureManagedExams(SqliteMockExamStore store, boolean locallyAuthoritative,
			AnnualQuestionSelector selector) {
		if (generationAction == null || draftFileService == null) {
			throw new IllegalStateException("Configure generation and draft files first.");
		}
		if (managedStore != null) {
			throw new IllegalStateException("Managed examination controls are already configured.");
		}
		managedStore = Objects.requireNonNull(store, "store");
		managedQuestionSelector = Objects.requireNonNull(selector, "selector");
		managedWritable = locallyAuthoritative;
		newExamButton.setId("exam-builder-new");
		saveManagedExamButton.setId("exam-builder-save-managed");
		openManagedExamButton.setId("exam-builder-open-managed");
		deleteManagedDraftButton.setId("exam-builder-delete-managed");
		finaliseButton.setId("exam-builder-finalise");
		resetYearButton.setId("exam-builder-reset-year");
		newExamButton.setOnAction(_ -> newExamination());
		saveManagedExamButton.setOnAction(_ -> saveManagedExamination());
		openManagedExamButton.setOnAction(_ -> openManagedExamination());
		deleteManagedDraftButton.setOnAction(_ -> deleteManagedDraft());
		finaliseButton.setOnAction(_ -> finaliseExamination());
		resetYearButton.setOnAction(_ -> resetAnnualReservations());
		saveManagedExamButton.setTooltip(new Tooltip(
				"Save this draft to the managed Question Bank. " + "No Questions are reserved until finalisation."));
		finaliseButton.setTooltip(new Tooltip(
				"Make the examination read-only and reserve its Questions " + "for the selected cohort year."));
		resetYearButton.setTooltip(
				new Tooltip("Release this Subject's reservations for the year shown in the Assessment Year field. "
						+ "Saved examinations and historical usage remain recorded."));
		FlowPane fileActions = new FlowPane(8, 8, newExamButton, saveManagedExamButton, openManagedExamButton,
				deleteManagedDraftButton);
		fileActions.setAlignment(Pos.CENTER_LEFT);
		FlowPane lifecycleActions = new FlowPane(8, 8, finaliseButton, resetYearButton);
		lifecycleActions.setAlignment(Pos.CENTER_LEFT);
		workspace.getChildren().addAll(0, List.of(fileActions, lifecycleActions));
		if (draft.isEmpty() && !draft.isFinalised()) {

			// Use the same calendar as the persistence boundary.
			yearField.setText(Integer.toString(store.currentYear()));
			dirty = false;
		}
		if (!managedWritable) {
			statusLabel.setText("Imported Subject: portable drafting and inspection are "
					+ "available, but managed finalisation and annual "
					+ "reset require the authoritative installation.");
		}
		updateActionState();
	}

	/**
	 * Configures fresh authority checks for actions and asynchronous output
	 * completion.
	 *
	 * @param authority operation that throws when the opening context or current
	 *                  corpus is invalid
	 * @throws NullPointerException if authority is null
	 */
	public void configureOutputAuthority(Runnable authority) {
		outputAuthority = Objects.requireNonNull(authority, "authority");
		printAction = path -> GeneratedExamPdfPrinter.print(path, outputAuthority);
		getDialogPane().addEventFilter(ActionEvent.ACTION, event -> {
			if (event.getTarget() != getDialogPane().lookupButton(ButtonType.CLOSE) && !allowOutput()) {
				event.consume();
			}
		});
	}

	void setPrintAction(PdfPrintAction action) {
		if (printing) {
			throw new IllegalStateException("A print request is already active.");
		}
		printAction = Objects.requireNonNull(action, "action");
	}

	void startGeneration(Path destination) {
		if (!allowOutput()) {
			return;
		}
		if (generating || printing || generationAction == null || draft.isEmpty()) {
			return;
		}
		invalidateGeneratedPreview();
		PrintableExamSettings settings;
		PrintableAssessmentPlan plan;
		Path parentDirectory;
		try {
			settings = readSettings();
			plan = draft.buildPlan();
			if (!managedIncludePaperTwo && !plan.getPaperTwo().isEmpty()) {
				throw new IllegalStateException("Paper 2 is excluded but contains Questions.");
			}
			parentDirectory = destination.toRealPath();
			requireOutsideManagedData(parentDirectory);
			if (!Files.isDirectory(parentDirectory)) {
				throw new IOException("Select an existing output directory.");
			}
		} catch (IOException | IllegalArgumentException | IllegalStateException failure) {
			statusLabel.setText("Cannot generate: " + failure.getMessage());
			return;
		}
		GenerationAction action = generationAction;
		generating = true;
		workspace.setDisable(true);
		getDialogPane().lookupButton(ButtonType.CLOSE).setDisable(true);
		statusLabel.setText("Generating examination PDFs...");

		// Create a unique output directory for every generation.
		// The selected directory is only the parent destination.
		Task<GeneratedOutput> task = new Task<>() {

			@Override
			protected GeneratedOutput call() throws IOException {
				outputAuthority.run();
				Path outputDirectory = createGenerationDirectory(parentDirectory, settings);
				try {
					requireOutsideManagedData(outputDirectory);
					action.generate(settings, plan, outputDirectory);

					// Use the same immutable settings that generated the
					// documents when resolving their filenames.
					return new GeneratedOutput(outputDirectory, generatedPdfPaths(settings, plan, outputDirectory));
				} catch (IOException | RuntimeException failure) {

					// Report the actual output location if generation
					// fails. Retain partially produced files.
					throw new IOException(
							"Output directory: " + outputDirectory + " — "
									+ Objects.toString(failure.getMessage(), failure.getClass().getSimpleName()),
							failure);
				}
			}
		};
		task.setOnSucceeded(_ -> {
			GeneratedOutput output = task.getValue();
			finishGeneration("Examination generated: " + output.directory());
			if (allowOutput()) {
				publishGeneratedPreview(settings, output.documents());
			}
		});
		task.setOnFailed(_ -> {
			Throwable failure = task.getException();
			finishGeneration("Generation failed: " + (failure == null ? "Unknown error"
					: Objects.toString(failure.getMessage(), failure.getClass().getSimpleName())));
		});
		task.setOnCancelled(_ -> finishGeneration("Generation cancelled."));
		Thread worker = new Thread(task, "mock-examination-generation");

		// Do not abandon PDF publication solely because the
		// JavaFX application thread is terminating.
		worker.setDaemon(false);
		worker.start();
	}

	private void acceptGeneratedCandidate(ExamSelectionOutcome.Generated generated, int cohortYear)
			throws SQLException {
		if (draft.isFinalised() || generating) {
			return;
		}
		if (corpusSupplier == null) {
			throw new IllegalStateException(
					"Complete candidate acceptance requires " + "the authoritative Question corpus.");
		}
		var result = generated.result();
		var request = generated.request();
		boolean replacing = !draft.isEmpty();
		boolean bestEffort = !result.compliant();
		if (replacing || bestEffort) {
			StringBuilder message = new StringBuilder();
			if (replacing) {
				message.append("All existing Question selections will be replaced.\n\n");
			}
			message.append(
					"The generated candidate contains %d whole Questions ".formatted(result.wholeQuestionCount()));
			message.append("worth %d marks.\n\n".formatted(result.totalMarks()));
			if (bestEffort) {
				message.append("WARNING: This candidate does not satisfy " + "all mandatory generation constraints.\n\n"
						+ "Review and manually adjust its Questions " + "before finalising the examination.\n\n");
			}
			message.append("The examination identity and assessment settings "
					+ "will be preserved. No Questions will be " + "reserved by accepting this candidate.");
			if (!confirmManagedAction("Use generated candidate",
					replacing ? "Replace the current examination selections?" : "Accept this best-effort candidate?",
					message.toString(), "Use Candidate")) {
				statusLabel.setText("Random candidate not accepted. " + "Existing draft unchanged.");
				return;
			}
		}

		// Re-read the authoritative corpus and reservation state
		// after the selector and any confirmation dialog have closed.
		List<Question> corpus = List.copyOf(corpusSupplier.get());
		Set<Long> currentLocks = managedStore == null ? Set.of()
				: managedStore.lockedQuestionIds(draft.getSubject(), cohortYear);
		draft.replaceWithGeneratedSelection(result, corpus, currentLocks);

		// Composition is determined by the accepted configuration,
		// not by the section from which the selector was opened.
		managedIncludePaperTwo = request.composition() == RandomExamSelectionRequest.Composition.MCQ_P1_P2;
		updatePaperTwoControls();

		// Select the first populated section, including MCQ-only
		// candidates and best-effort candidates with missing sections.
		for (ExamBuilderDraft.Section section : ExamBuilderDraft.Section.values()) {
			if (!draft.getQuestions(section).isEmpty()) {
				sectionBox.setValue(section);
				break;
			}
		}
		changed();
		var selectedSection = sectionBox.getValue();
		if (selectedSection != null && !draft.getQuestions(selectedSection).isEmpty()) {
			selectQuestion(draft.getQuestions(selectedSection).getFirst().getId());
		}
		statusLabel.setText(bestEffort
				? "Best-effort candidate accepted. " + "Review its mandatory constraint failures "
						+ "before finalising."
				: "Random candidate accepted — "
						+ "%d Questions, %d marks. ".formatted(draft.getTopLevelSelectedCount(), result.totalMarks())
						+ "The examination remains an editable draft.");
	}

	private void addQuestion() {
		if (draft.isFinalised() || generating) {
			return;
		}
		ExamBuilderDraft.Section section = sectionBox.getValue();
		if (section == null) {
			return;
		}

		// A programmatic section selection must not bypass
		// the explicit Paper 2 exclusion.
		if (!managedIncludePaperTwo && section == ExamBuilderDraft.Section.PAPER_TWO_WRITTEN) {
			statusLabel.setText("Paper 2 is excluded.");
			return;
		}
		try {
			int cohortYear = managedStore == null && completeQuestionSelector == null ? 0
					: readInteger(yearField, "Assessment year");
			if ((managedStore != null || completeQuestionSelector != null) && cohortYear < 1) {
				throw new IllegalArgumentException("Assessment year must be positive.");
			}
			Window owner = getDialogPane().getScene().getWindow();
			List<Question> selected;
			if (completeQuestionSelector != null) {
				Set<Long> locked = managedStore == null ? Set.of()
						: managedStore.lockedQuestionIds(draft.getSubject(), cohortYear);
				Optional<ExamSelectionOutcome> selection = completeQuestionSelector.select(owner, section, cohortYear,
						locked);
				if (selection.isEmpty()) {
					return;
				}
				ExamSelectionOutcome outcome = selection.orElseThrow();
				if (outcome instanceof ExamSelectionOutcome.Generated generated) {
					acceptGeneratedCandidate(generated, cohortYear);
					return;
				}
				selected = ((ExamSelectionOutcome.Manual) outcome).questions();
			} else {

				// Preserve the existing section-specific selection API.
				Optional<List<Question>> selection;
				if (managedStore == null) {
					selection = questionSelector.apply(owner, section);
				} else {
					Set<Long> locked = managedStore.lockedQuestionIds(draft.getSubject(), cohortYear);
					selection = managedQuestionSelector.select(owner, section, cohortYear, locked);
				}
				selected = selection.orElse(List.of());
			}
			if (selected.isEmpty()) {
				return;
			}

			// Retrieve the full authoritative corpus rather
			// than relying on the filtered chooser results.
			List<Question> corpus = corpusSupplier == null
					? selected.stream().filter(question -> question.getSourceQuestion() == null).toList()
					: List.copyOf(corpusSupplier.get());
			if (managedStore != null) {

				// Revalidate reservations that may have changed
				// while the chooser was open.
				Set<Long> currentLocks = managedStore.lockedQuestionIds(draft.getSubject(), cohortYear);
				for (Question candidate : selected) {
					List<Question> group = draft.eligibleWholeQuestion(section, candidate, corpus);
					if (group.stream().anyMatch(question -> currentLocks.contains(question.getId()))) {
						statusLabel.setText("Question " + candidate.getQuestionCode()
								+ " is already reserved for cohort " + cohortYear + ". Reopen the selector.");
						return;
					}
				}
			}
			if (!draft.addSelections(section, selected, corpus)) {
				statusLabel.setText("The selection contains an unavailable, " + "incomplete or duplicate Question.");
				return;
			}
			changed();
			selectQuestion(selected.getLast().getId());
		} catch (SQLException | RuntimeException failure) {
			statusLabel.setText("Cannot add selected Questions: " + failure.getMessage());
		}
	}

	private boolean allowOutput() {
		try {
			outputAuthority.run();
			return true;
		} catch (RuntimeException failure) {
			invalidateGeneratedPreview();
			workspace.setDisable(true);
			statusLabel.setText("Examination unavailable: " + failure.getMessage());
			return false;
		}
	}

	private void changed() {
		dirty = true;

		// The earlier finalisation result described a different
		// examination selection and must not remain current.
		clearFinalisationFailure();
		invalidateGeneratedPreview();
		refresh();
	}

	private void changePaperTwoInclusion() {
		if (draft.isFinalised() || generating) {
			includePaperTwoCheckBox.setSelected(managedIncludePaperTwo);
			return;
		}
		boolean requested = includePaperTwoCheckBox.isSelected();
		if (!requested && !draft.getQuestions(ExamBuilderDraft.Section.PAPER_TWO_WRITTEN).isEmpty()) {

			// Never silently discard or relocate selected Questions.
			includePaperTwoCheckBox.setSelected(true);
			statusLabel.setText("Cannot exclude Paper 2 while it contains Questions. "
					+ "Transfer its Questions to Paper 1 " + "or remove them first.");
			return;
		}
		if (requested == managedIncludePaperTwo) {
			return;
		}
		managedIncludePaperTwo = requested;
		updatePaperTwoControls();
		changed();
		statusLabel.setText(requested ? "Paper 2 included." : "Paper 2 excluded. No Paper 2 PDF will be generated.");
	}

	private void chooseGenerationDirectory() {
		try {

			// Validate the examination metadata before opening
			// the destination chooser.
			readSettings();
		} catch (IllegalArgumentException failure) {
			statusLabel.setText(failure.getMessage());
			return;
		}
		DirectoryChooser chooser = new DirectoryChooser();
		chooser.setTitle("Select Parent Directory for Examination Output");
		File destination = chooser.showDialog(getDialogPane().getScene().getWindow());
		if (destination != null) {
			startGeneration(destination.toPath());
		}
	}

	private void chooseOpenDraft() {
		FileChooser chooser = createDraftChooser();
		chooser.setTitle("Open Examination Draft");
		File selected = chooser.showOpenDialog(getDialogPane().getScene().getWindow());
		if (selected == null) {
			return;
		}
		if (!confirmDiscardChanges()) {
			return;
		}
		try {
			openDraft(selected.toPath());
		} catch (IOException | IllegalArgumentException failure) {
			statusLabel.setText("Cannot open draft: " + failure.getMessage());
		}
	}

	private Optional<SqliteMockExamStore.ExamSummary> chooseSavedExamination(boolean draftsOnly) throws SQLException {
		List<SqliteMockExamStore.ExamSummary> summaries = managedStore.findExaminationSummaries(draft.getSubject())
				.stream().filter(summary -> !draftsOnly || !summary.isFinalised()).toList();
		if (summaries.isEmpty()) {
			statusLabel.setText(
					draftsOnly ? "No saved editable examinations." : "No saved examinations for this Subject.");
			return Optional.empty();
		}
		SqliteMockExamStore.ExamSummary initial = summaries.stream()
				.filter(summary -> summary.examinationId().equals(draft.getExaminationId())).findFirst()
				.orElse(summaries.getFirst());
		ChoiceDialog<SqliteMockExamStore.ExamSummary> chooser = new ChoiceDialog<>(initial, summaries);
		chooser.initOwner(getDialogPane().getScene().getWindow());
		chooser.setTitle(draftsOnly ? "Delete saved draft" : "Open saved examination");
		chooser.setHeaderText(draftsOnly ? "Select an editable saved examination" : "Select an examination to open");
		chooser.setContentText("Examination:");
		chooser.getDialogPane().setId("exam-builder-managed-choice");
		chooser.setResizable(true);
		return chooser.showAndWait();
	}

	private void chooseSaveDraft() {
		try {
			readSettings();
		} catch (IllegalArgumentException failure) {
			statusLabel.setText(failure.getMessage());
			return;
		}
		FileChooser chooser = createDraftChooser();
		chooser.setTitle("Save Examination Draft");
		chooser.setInitialFileName(draft.getSubject().getName() + "-mock-exam.exam.json");
		File selected = chooser.showSaveDialog(getDialogPane().getScene().getWindow());
		if (selected == null) {
			return;
		}
		Path destination = selected.toPath();
		if (!destination.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".exam.json")) {
			destination = destination.resolveSibling(destination.getFileName() + ".exam.json");
		}
		if (Files.exists(destination)) {
			Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
			confirm.initOwner(getDialogPane().getScene().getWindow());
			confirm.setTitle("Replace Examination Draft");
			confirm.setHeaderText("Replace the existing draft file?");
			confirm.setContentText(destination.toString());
			if (confirm.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) {
				return;
			}
		}
		try {
			saveDraft(destination);
		} catch (IOException | IllegalArgumentException failure) {
			statusLabel.setText("Cannot save draft: " + failure.getMessage());
		}
	}

	private void clearFinalisationFailure() {
		String message = statusLabel.getText();
		if (message != null && message.startsWith("Cannot finalise examination:")) {
			statusLabel.setText("Examination changed. Finalise again to check reservations.");
		}
	}

	private void configureControls() {
		addButton.setId("exam-builder-add");
		moveDownButton.setId("exam-builder-down");
		moveUpButton.setId("exam-builder-up");
		questionList.setId("exam-builder-questions");
		removeButton.setId("exam-builder-remove");
		sectionBox.setId("exam-builder-section");
		summaryLabel.setId("exam-builder-summary");
		totalLabel.setId("exam-builder-total");
		transferButton.setId("exam-builder-transfer");
		sectionBox.getItems().setAll(ExamBuilderDraft.Section.values());
		sectionBox.getSelectionModel().selectFirst();
		sectionBox.setMaxWidth(Double.MAX_VALUE);
		summaryLabel.setWrapText(true);
		questionList.setCellFactory(_ -> new ListCell<>() {

			@Override
			protected void updateItem(PrintableQuestionNumbering.NumberedQuestion item, boolean empty) {
				super.updateItem(item, empty);
				if (empty || item == null) {
					setText(null);
					setGraphic(null);
					return;
				}
				Question question = item.question();
				Exam exam = question.getExam();
				String generatedLabel = item.label().replace("(", "");
				setText("%s    %s %d — %s — %s — Q%s    [%d %s]".formatted(generatedLabel, exam.getProvider().getName(),
						exam.getYear(), exam.getName(), question.getBooklet().getName(), question.getQuestionCode(),
						question.getMarks(), question.getMarks() == 1 ? "mark" : "marks"));
			}
		});
	}

	private void configureDialog() {
		setTitle("Exam Builder");
		setHeaderText("Mock examination — " + draft.getSubject().getName());
		setResizable(true);
		getDialogPane().setId("exam-builder-dialog");
		getDialogPane().getButtonTypes().setAll(ButtonType.CLOSE);
		Rectangle2D bounds = ScreenAwareWindows.visualBounds(getOwner());
		getDialogPane().setPrefWidth(Math.min(1100, bounds.getWidth() - 32));
		getDialogPane().setPrefHeight(Math.min(740, bounds.getHeight() - 48));
	}

	private void configureGeneratedPreview() {
		previewPanel.setId("exam-builder-preview-panel");
		previewPanel.setPadding(new Insets(12));
		previewPanel.setMinWidth(0);
		previewFiles.setId("exam-builder-preview-file");
		previewFiles.setMaxWidth(Double.MAX_VALUE);
		previewFiles.setDisable(true);
		previewFiles.setPromptText("Select generated PDF");
		previewFiles.setConverter(new StringConverter<>() {

			@Override
			public Path fromString(String filename) {

				// The selector is non-editable. Only generated
				// examination paths may be selected.
				return null;
			}

			@Override
			public String toString(Path path) {
				return path == null ? "" : path.getFileName().toString();
			}
		});
		previewFiles.valueProperty().addListener((_, _, path) -> showGeneratedPreview(path));
		printButton.setId("exam-builder-print-pdf");
		printButton.setDisable(true);
		printButton.setTooltip(new Tooltip("Print the selected generated PDF using the "
				+ "printer and page settings chosen in the print dialog."));
		printButton.setOnAction(_ -> printGeneratedPreview());
		printStatus.setId("exam-builder-print-status");
		printStatus.setWrapText(true);
		previewStatus.setId("exam-builder-preview-status");
		previewStatus.setWrapText(true);
		previewWorkspace.setId("exam-builder-pdf-preview");
		previewWorkspace.setMinWidth(0);
		previewWorkspace.setVisible(false);
		previewWorkspace.setManaged(false);

		// This workspace is solely for document inspection.
		previewWorkspace.setSelectionAvailable(_ -> false);
		previewWorkspace.setSelectionCursorEnabled(false);
		VBox.setVgrow(previewWorkspace, Priority.ALWAYS);
		HBox documentActions = new HBox(8, previewFiles, printButton);
		documentActions.setAlignment(Pos.CENTER_LEFT);
		HBox.setHgrow(previewFiles, Priority.ALWAYS);
		Label title = new Label("Generated PDF preview");
		previewPanel.getChildren().setAll(title, documentActions, previewStatus, printStatus, new Separator(),
				previewWorkspace);
		previewSplit.setId("exam-builder-preview-split");
		previewSplit.setOrientation(Orientation.HORIZONTAL);

		// Metadata changes invalidate both preview and print eligibility.
		for (TextField field : List.of(yearField, paperOnePerusalField, paperOneWorkingField, paperTwoPerusalField,
				paperTwoWorkingField)) {
			field.textProperty().addListener((_, _, _) -> invalidateGeneratedPreview());
		}

		// Release PDF sessions and invalidate outstanding loads
		// when the dialog closes, without deleting generated files.
		setOnHidden(_ -> invalidateGeneratedPreview());
	}

	private void configureHandlers() {
		addButton.setOnAction(_ -> addQuestion());
		removeButton.setOnAction(_ -> removeQuestion());
		moveUpButton.setOnAction(_ -> moveQuestion(-1));
		moveDownButton.setOnAction(_ -> moveQuestion(1));
		transferButton.setOnAction(_ -> transferQuestion());
		sectionBox.valueProperty().addListener((_, _, _) -> refresh());
		questionList.getSelectionModel().selectedItemProperty().addListener((_, _, _) -> updateActionState());
	}

	private void configureLayout() {
		HBox sectionRow = new HBox(8, sectionBox, addButton);
		sectionRow.setAlignment(Pos.CENTER_LEFT);
		HBox.setHgrow(sectionBox, Priority.ALWAYS);
		FlowPane questionActions = new FlowPane(8, 8, moveUpButton, moveDownButton, removeButton, transferButton);
		workspace.setPadding(new Insets(12));
		workspace.getChildren().setAll(summaryLabel, new Separator(), sectionRow, questionList, questionActions,
				new Separator(), totalLabel);
		VBox.setVgrow(questionList, Priority.ALWAYS);

		// Retain the existing full-width builder layout until
		// the first successful generation produces previewable PDFs.
		getDialogPane().setContent(workspace);
		configureGeneratedPreview();
	}

	private boolean confirmDiscardChanges() {
		if (!dirty) {
			return true;
		}
		Alert confirm = new Alert(Alert.AlertType.CONFIRMATION);
		confirm.initOwner(getDialogPane().getScene().getWindow());
		confirm.setTitle("Unsaved Examination Draft");
		confirm.setHeaderText("Discard unsaved examination changes?");
		confirm.setContentText("Save the current draft first if you " + "want to retain these selections.");
		ButtonType discard = new ButtonType("Discard Changes", ButtonBar.ButtonData.OK_DONE);
		confirm.getButtonTypes().setAll(discard, ButtonType.CANCEL);
		return confirm.showAndWait().orElse(ButtonType.CANCEL) == discard;
	}

	private boolean confirmManagedAction(String title, String header, String message, String actionText) {
		Alert confirmation = new Alert(Alert.AlertType.CONFIRMATION);
		confirmation.initOwner(getDialogPane().getScene().getWindow());
		confirmation.setTitle(title);
		confirmation.setHeaderText(header);
		confirmation.setContentText(message);
		confirmation.getDialogPane().setId("exam-builder-managed-confirmation");
		ButtonType confirm = new ButtonType(actionText, ButtonBar.ButtonData.OK_DONE);
		confirmation.getButtonTypes().setAll(confirm, ButtonType.CANCEL);
		return confirmation.showAndWait().orElse(ButtonType.CANCEL) == confirm;
	}

	private FileChooser createDraftChooser() {
		FileChooser chooser = new FileChooser();
		chooser.getExtensionFilters()
				.setAll(new FileChooser.ExtensionFilter("Examination drafts (*.exam.json)", "*.exam.json"));
		return chooser;
	}

	private Path createGenerationDirectory(Path parentDirectory, PrintableExamSettings settings) throws IOException {

		// Remove characters unsuitable for directory names while
		// retaining letters and numbers from international Subject names.
		String subjectName = settings.subject().replaceAll("[^\\p{L}\\p{N} _-]+", "_").replaceAll("\\s+", " ").strip();
		if (subjectName.isBlank()) {
			subjectName = "Examination";
		}

		// Limit Subject-name length to avoid unnecessarily long
		// output paths without splitting a Unicode character.
		if (subjectName.codePointCount(0, subjectName.length()) > 60) {
			subjectName = subjectName.substring(0, subjectName.offsetByCodePoints(0, 60)).strip();
		}
		String timestamp = LocalDateTime.now().format(DateTimeFormatter.ofPattern("uuuu-MM-dd_HH-mm-ss", Locale.ROOT));
		String baseName = "%s - Mock %d - %s".formatted(subjectName, settings.year(), timestamp);
		int sequence = 1;
		while (true) {
			String directoryName = sequence == 1 ? baseName
					: baseName + " - " + String.format(Locale.ROOT, "%02d", sequence);
			Path candidate = parentDirectory.resolve(directoryName);
			try {

				// Atomic directory creation protects against simultaneous
				// generation requests. Never reuse an existing directory.
				return Files.createDirectory(candidate);
			} catch (FileAlreadyExistsException collision) {
				sequence++;
			}
		}
	}

	private void deleteManagedDraft() {
		if (managedStore == null || !managedWritable || generating) {
			return;
		}
		try {
			Optional<SqliteMockExamStore.ExamSummary> chosen = chooseSavedExamination(true);
			if (chosen.isEmpty()) {
				return;
			}
			SqliteMockExamStore.ExamSummary summary = chosen.orElseThrow();
			boolean current = summary.examinationId().equals(draft.getExaminationId());
			String message = "The saved draft will be deleted from the Question Bank. "
					+ "No annual reservations will be created or released.";
			if (current) {
				message += " Any unsaved changes to this examination " + "will also be discarded.";
			}
			if (!confirmManagedAction("Delete saved draft", "Delete " + summary + "?", message, "Delete draft")) {
				return;
			}
			if (!managedStore.deleteDraft(summary.examinationId(), draft.getSubject())) {
				statusLabel.setText("The selected draft no longer exists.");
				return;
			}
			if (current) {
				startNewExamination();
			}
			statusLabel.setText("Saved draft deleted. Annual reservations are unchanged.");
		} catch (SQLException | RuntimeException failure) {
			statusLabel.setText("Cannot delete saved draft: " + failure.getMessage());
		}
	}

	private void finaliseExamination() {
		if (managedStore == null || !managedWritable || draft.isFinalised() || draft.isEmpty() || generating) {
			return;
		}
		SqliteMockExamStore.StoredExam stored;
		try {
			PrintableExamSettings settings = readSettings();
			if (!confirmManagedAction("Finalise examination",
					"Finalise this examination for cohort " + settings.year() + "?",
					"%d top-level Questions will be reserved for this Subject ".formatted(
							draft.getTopLevelSelectedCount()) + "and cohort year. The examination will become "
							+ "read-only. Its Questions cannot be selected "
							+ "for another examination in that cohort until " + "the annual reservations are reset.",
					"Finalise examination")) {
				return;
			}

			// Validate the complete current examination and create
			// all reservations in one database transaction.
			stored = managedStore.finalise(draft, settings, managedIncludePaperTwo);
		} catch (SQLException | RuntimeException failure) {
			showFinalisationFailure(failure);
			return;
		}
		try {
			publishExamination(stored.draft(), stored.settings(), stored.includePaperTwo(),
					"Examination finalised for cohort " + stored.settings().year() + ".");
		} catch (RuntimeException failure) {

			// Persistence has already succeeded. Do not incorrectly
			// report this as a rejected database finalisation.
			statusLabel.setText("Examination finalised, but its display could not "
					+ "be refreshed. Reopen the saved examination.");
			updateActionState();
		}
	}

	private void finishGeneration(String message) {
		generating = false;
		workspace.setDisable(false);
		getDialogPane().lookupButton(ButtonType.CLOSE).setDisable(false);
		statusLabel.setText(message);
		updateActionState();
	}

	private void finishPrinting(String message) {
		printing = false;
		workspace.setDisable(false);
		previewPanel.setDisable(false);
		getDialogPane().lookupButton(ButtonType.CLOSE).setDisable(false);
		printStatus.setText(message);
		updateActionState();
		updatePrintActionState();
	}

	private List<Path> generatedPdfPaths(PrintableExamSettings settings, PrintableAssessmentPlan plan,
			Path outputDirectory) {
		List<Path> expected = new ArrayList<>();
		boolean hasMcq = plan.getMultipleChoiceCount() > 0;
		boolean hasPaperOne = hasMcq || !plan.getPaperOne().isEmpty();
		boolean hasPaperTwo = !plan.getPaperTwo().isEmpty();
		if (hasMcq) {
			expected.add(outputDirectory.resolve(settings.outputFilename("MCQ")));
		}
		if (hasPaperOne) {
			expected.add(outputDirectory.resolve(settings.outputFilename("Paper-1")));
		}
		if (hasPaperTwo) {
			expected.add(outputDirectory.resolve(settings.outputFilename("Paper-2")));
		}
		expected.add(outputDirectory.resolve(settings.outputFilename("Marking-Guide")));

		// Use the known output contract and actual files, rather
		// than indiscriminately listing PDFs from the directory.
		return expected.stream().filter(path -> Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)).toList();
	}

	private void invalidateGeneratedPreview() {
		previewRequest++;
		previewedPdf = null;
		printButton.setDisable(true);
		printStatus.setText("");
		boolean hadPreview = !previewFiles.getItems().isEmpty() || previewSplit.getItems().contains(previewPanel);
		previewFiles.getSelectionModel().clearSelection();
		previewFiles.getItems().clear();
		previewFiles.setDisable(true);
		previewWorkspace.setVisible(false);
		previewWorkspace.setManaged(false);
		previewStatus.setText("Generate the examination to preview its current PDFs.");
		if (!hadPreview) {
			return;
		}
		try {

			// Also invalidate pending asynchronous viewer loads
			// and release the currently displayed PDF session.
			previewWorkspace.clearDocuments();
		} catch (RuntimeException failure) {
			previewStatus.setText("Preview cleared. Unable to close the previous PDF: " + failure.getMessage());
		}
	}

	private void moveQuestion(int offset) {
		long questionId = selectedQuestionId();
		if (questionId <= 0) {
			return;
		}
		ExamBuilderDraft.Section section = sectionBox.getValue();
		int destination = draft.adjacentWholeQuestionIndex(section, questionId, offset);
		if (destination >= 0 && draft.move(section, questionId, destination)) {
			changed();
			selectQuestion(questionId);
		}
	}

	private void newExamination() {
		if (managedStore == null || generating) {
			return;
		}
		if (!confirmDiscardChanges()) {
			return;
		}
		startNewExamination();
	}

	private void openDraft(Path file) throws IOException {
		ExamBuilderDraftFile.LoadedDraft loaded = draftFileService.load(file, draft.getSubject());

		// The file service already resolves finalised identities
		// against the authoritative managed examination store.
		publishExamination(loaded.draft(), loaded.settings(), loaded.includePaperTwo(),
				loaded.draft().isFinalised() ? "Finalised examination opened (read-only): " + file
						: "Examination draft opened: " + file);
	}

	private void openManagedExamination() {
		if (managedStore == null || generating) {
			return;
		}
		try {
			Optional<SqliteMockExamStore.ExamSummary> chosen = chooseSavedExamination(false);
			if (chosen.isEmpty()) {
				return;
			}
			if (!confirmDiscardChanges()) {
				return;
			}
			SqliteMockExamStore.ExamSummary summary = chosen.orElseThrow();
			SqliteMockExamStore.StoredExam stored = managedStore.find(summary.examinationId(), draft.getSubject())
					.orElseThrow(() -> new IllegalStateException("The selected examination no longer exists."));
			publishExamination(stored.draft(), stored.settings(), stored.includePaperTwo(),
					stored.draft().isFinalised() ? "Finalised examination opened (read-only)."
							: "Saved examination draft opened.");
		} catch (SQLException | RuntimeException failure) {
			statusLabel.setText("Cannot open saved examination: " + failure.getMessage());
		}
	}

	private void printGeneratedPreview() {
		if (!allowOutput()) {
			return;
		}
		if (generating || printing || previewedPdf == null || !previewWorkspace.isVisible()
				|| !previewFiles.getItems().contains(previewedPdf) || !previewedPdf.equals(previewFiles.getValue())) {
			return;
		}
		Path document = previewedPdf;
		if (!Files.isRegularFile(document, LinkOption.NOFOLLOW_LINKS)) {

			// Never substitute another generated PDF when the
			// selected file has disappeared.
			previewedPdf = null;
			printButton.setDisable(true);
			printStatus.setText("Cannot print: the generated PDF is no longer available.");
			return;
		}
		PdfPrintAction action = printAction;
		printing = true;

		// Prevent examination edits, document switching and closure
		// until the print dialog or print submission finishes.
		workspace.setDisable(true);
		previewPanel.setDisable(true);
		getDialogPane().lookupButton(ButtonType.CLOSE).setDisable(true);
		updatePrintActionState();
		printStatus.setText("Opening print dialog for " + document.getFileName() + "...");
		Task<Boolean> task = new Task<>() {

			@Override
			protected Boolean call() throws Exception {

				// Use only the captured file path. Never read
				// JavaFX controls from the print worker.
				outputAuthority.run();
				return action.print(document);
			}
		};
		task.setOnSucceeded(_ -> {
			String message = Boolean.TRUE.equals(task.getValue()) ? "Print request submitted: " + document.getFileName()
					: "Printing cancelled.";
			finishPrinting(message);
		});
		task.setOnFailed(_ -> {
			Throwable failure = task.getException();
			finishPrinting("Cannot print " + document.getFileName() + ": " + (failure == null ? "Unknown error"
					: Objects.toString(failure.getMessage(), failure.getClass().getSimpleName())));
		});
		task.setOnCancelled(_ -> finishPrinting("Printing cancelled."));
		Thread worker = new Thread(task, "mock-examination-print");

		// Do not abandon a submitted print job merely because
		// the JavaFX application thread is terminating.
		worker.setDaemon(false);
		worker.start();
	}

	private void publishExamination(ExamBuilderDraft replacement, PrintableExamSettings settings,
			boolean includePaperTwo, String message) {
		if (!includePaperTwo && !replacement.getQuestions(ExamBuilderDraft.Section.PAPER_TWO_WRITTEN).isEmpty()) {
			throw new IllegalArgumentException("Paper 2 is excluded but contains Questions.");
		}

		// A reconstructed managed or portable examination may
		// contain refreshed source content. Never associate the
		// previous generated files with the reconstructed model.
		invalidateGeneratedPreview();

		// Preserve the original draft object referenced by
		// the application and Question selection callbacks.
		draft.replaceWith(replacement);
		committedSettings = draft.isFinalised() ? settings : null;
		managedIncludePaperTwo = includePaperTwo;
		yearField.setText(Integer.toString(settings.year()));
		paperOnePerusalField.setText(Integer.toString(settings.paperOnePerusalMinutes()));
		paperOneWorkingField.setText(Integer.toString(settings.paperOneWorkingMinutes()));
		paperTwoPerusalField.setText(Integer.toString(settings.paperTwoPerusalMinutes()));
		paperTwoWorkingField.setText(Integer.toString(settings.paperTwoWorkingMinutes()));
		updatePaperTwoControls();
		sectionBox.getSelectionModel().selectFirst();
		refresh();

		// Metadata changes may fire the ordinary dirty listeners.
		// Clear dirty only after publishing the complete definition.
		dirty = false;
		statusLabel.setText(message);
	}

	private void publishGeneratedPreview(PrintableExamSettings settings, List<Path> documents) {
		Objects.requireNonNull(documents, "documents");
		if (documents.isEmpty()) {
			return;
		}
		if (getDialogPane().getContent() != previewSplit) {

			// Detach the original workspace before making it
			// a child of the integrated split pane.
			getDialogPane().setContent(null);
			previewSplit.getItems().setAll(workspace, previewPanel);
			getDialogPane().setContent(previewSplit);
			previewSplit.setDividerPositions(0.48);
		}
		previewFiles.getItems().setAll(documents);
		previewFiles.setDisable(false);
		previewStatus.setText("Select a generated PDF.");

		// Prefer the Paper 1 response book when present.
		// Otherwise select the first generated document.
		String paperOneFilename = settings.outputFilename("Paper-1");
		Path preferred = documents.stream().filter(path -> path.getFileName().toString().equals(paperOneFilename))
				.findFirst().orElse(documents.getFirst());
		previewFiles.getSelectionModel().select(preferred);
	}

	private int readInteger(TextField field, String description) {
		try {
			return Integer.parseInt(field.getText().trim());
		} catch (NumberFormatException failure) {
			throw new IllegalArgumentException(description + " must be a whole number.", failure);
		}
	}

	private PrintableExamSettings readSettings() {
		if (draft.isFinalised() && committedSettings != null) {

			// Preserve the authoritative committed metadata.
			return committedSettings;
		}
		int paperTwoPerusal = managedIncludePaperTwo ? readInteger(paperTwoPerusalField, "Paper 2 perusal time")
				: readUnusedPaperTwoTime(paperTwoPerusalField, 0, 5);
		int paperTwoWorking = managedIncludePaperTwo ? readInteger(paperTwoWorkingField, "Paper 2 working time")
				: readUnusedPaperTwoTime(paperTwoWorkingField, 1, 90);
		return new PrintableExamSettings(draft.getSubject().getName(), readInteger(yearField, "Assessment year"),
				readInteger(paperOnePerusalField, "Paper 1 perusal time"),
				readInteger(paperOneWorkingField, "Paper 1 working time"), paperTwoPerusal, paperTwoWorking);
	}

	private int readUnusedPaperTwoTime(TextField field, int minimum, int defaultValue) {
		try {
			int value = Integer.parseInt(field.getText().trim());

			// Retain valid times for possible re-enablement.
			return value >= minimum ? value : defaultValue;
		} catch (NumberFormatException failure) {

			// Invalid hidden metadata must not prevent a
			// Paper 1-only examination from being saved or generated.
			return defaultValue;
		}
	}

	private void refresh() {
		long previousId = selectedQuestionId();
		ExamBuilderDraft.Section section = sectionBox.getValue();
		if (draft.isEmpty() || section == null) {
			questionList.getItems().clear();
		} else {
			PrintableAssessmentPlan plan = draft.buildPlan();

			// Retain the same numbering plan used for PDF generation.
			var numbered = switch (section) {
			case MULTIPLE_CHOICE -> plan.getMultipleChoice();
			case PAPER_ONE_WRITTEN -> plan.getPaperOne();
			case PAPER_TWO_WRITTEN -> plan.getPaperTwo();
			};
			questionList.getItems().setAll(numbered);
		}
		int mcqMarks = draft.getTotalMarks(ExamBuilderDraft.Section.MULTIPLE_CHOICE);
		int paperOneMarks = draft.getTotalMarks(ExamBuilderDraft.Section.PAPER_ONE_WRITTEN);
		int paperTwoMarks = draft.getTotalMarks(ExamBuilderDraft.Section.PAPER_TWO_WRITTEN);
		String summary = "Paper 1 MCQ: %d marks    |    ".formatted(mcqMarks)
				+ "Paper 1 written: %d marks".formatted(paperOneMarks);
		if (managedIncludePaperTwo) {
			summary += "    |    Paper 2 written: %d marks".formatted(paperTwoMarks);
		}
		summaryLabel.setText(summary);
		totalLabel.setText("%d selected Questions — Total: %d marks".formatted(draft.getTopLevelSelectedCount(),
				mcqMarks + paperOneMarks + paperTwoMarks));
		selectQuestion(previousId);
		updateActionState();
	}

	private void removeQuestion() {
		long questionId = selectedQuestionId();
		if (questionId > 0 && draft.remove(sectionBox.getValue(), questionId)) {
			changed();
		}
	}

	private void requireOutsideManagedData(Path existingDirectory) throws IOException {
		Path destination = existingDirectory.toRealPath();
		Path managedRoot = managedDataRoot.toRealPath();

		// Resolve real paths so a directory alias or symbolic
		// link cannot redirect output into managed source assets.
		if (destination.startsWith(managedRoot)) {
			throw new IOException("Select a destination outside the " + "managed Question Bank data directory.");
		}
	}

	private void resetAnnualReservations() {
		if (managedStore == null || !managedWritable || generating) {
			return;
		}
		try {
			int assessmentYear = readInteger(yearField, "Assessment year");
			if (assessmentYear < 1) {
				throw new IllegalArgumentException("Assessment year must be positive.");
			}

			// Capture the selected Subject and assessment year before
			// confirmation so the confirmed scope is also the released scope.
			Subject subject = draft.getSubject();
			if (!confirmManagedAction("Reset annual Question reservations",
					"Release " + subject.getName() + " reservations for " + assessmentYear + "?",
					"Questions committed to examinations for this Subject and "
							+ "assessment year will become eligible for reuse. "
							+ "This may allow students to encounter Questions "
							+ "they have previously seen. Finalised examinations "
							+ "remain read-only and historical usage is retained. "
							+ "Reservations for other years and Subjects are unchanged.",
					"Reset annual reservations")) {
				return;
			}
			int released = managedStore.resetAssessmentYear(subject, assessmentYear);
			statusLabel.setText(released == 0 ? "No active reservations for " + assessmentYear + "."
					: "Annual reservations released for " + assessmentYear + ". Historical examinations retained.");

			// Each new selector obtains a fresh reservation snapshot.
			// Do not alter the current examination or mark it editable.
			updateActionState();
		} catch (SQLException | RuntimeException failure) {
			statusLabel.setText("Cannot reset annual reservations: " + failure.getMessage());
		}
	}

	private void saveDraft(Path file) throws IOException {
		Path destination = file.toAbsolutePath().normalize();
		requireOutsideManagedData(destination.getParent());
		draftFileService.save(destination, draft, readSettings(), managedIncludePaperTwo);
		dirty = false;
		statusLabel.setText("Examination draft saved: " + destination);
	}

	private void saveManagedExamination() {
		if (managedStore == null || !managedWritable || draft.isFinalised() || generating) {
			return;
		}
		try {
			SqliteMockExamStore.StoredExam stored = managedStore.saveDraft(draft, readSettings(),
					managedIncludePaperTwo);
			publishExamination(stored.draft(), stored.settings(), stored.includePaperTwo(),
					"Examination draft saved to the Question Bank. " + "No Questions reserved.");
		} catch (SQLException | RuntimeException failure) {
			statusLabel.setText("Cannot save examination: " + failure.getMessage());
		}
	}

	private long selectedQuestionId() {
		var selected = questionList.getSelectionModel().getSelectedItem();
		return selected == null ? -1 : selected.question().getId();
	}

	private void selectQuestion(long questionId) {
		questionList.getSelectionModel().clearSelection();
		for (var item : questionList.getItems()) {
			if (item.question().getId() == questionId) {
				questionList.getSelectionModel().select(item);
				questionList.scrollTo(item);
				return;
			}
		}
	}

	private void showFinalisationFailure(Throwable failure) {
		String message = Objects.toString(failure.getMessage(), failure.getClass().getSimpleName());

		// Keep the ordinary status label short. Detailed
		// diagnostics belong in a scrollable, resizable dialog.
		statusLabel.setText("Cannot finalise examination: see details.");
		updateActionState();
		TextArea details = new TextArea(message);
		details.setId("exam-builder-finalisation-details");
		details.setEditable(false);
		details.setWrapText(true);
		details.setPrefColumnCount(64);
		details.setPrefRowCount(14);
		details.setMaxWidth(Double.MAX_VALUE);
		details.setMaxHeight(Double.MAX_VALUE);
		Alert alert = new Alert(Alert.AlertType.ERROR, "", ButtonType.OK);
		alert.initOwner(getDialogPane().getScene().getWindow());
		alert.setTitle("Examination Finalisation");
		alert.setHeaderText("Cannot finalise examination");
		alert.setResizable(true);
		DialogPane pane = alert.getDialogPane();
		pane.setId("exam-builder-finalisation-error");
		pane.setContent(details);
		GridPane.setHgrow(details, Priority.ALWAYS);
		GridPane.setVgrow(details, Priority.ALWAYS);
		Rectangle2D bounds = ScreenAwareWindows.visualBounds(getOwner());
		pane.setPrefWidth(Math.min(740, bounds.getWidth() - 48));
		details.positionCaret(0);
		alert.showAndWait();
	}

	private void showGeneratedPreview(Path path) {
		if (path != null && !allowOutput()) {
			return;
		}
		long request = ++previewRequest;

		// Printing is unavailable until the new selected PDF
		// has actually loaded and rendered successfully.
		previewedPdf = null;
		printButton.setDisable(true);
		printStatus.setText("");
		previewWorkspace.setVisible(false);
		previewWorkspace.setManaged(false);
		try {

			// Do not display the previous document under
			// the newly selected document's name.
			previewWorkspace.clearDocuments();
		} catch (RuntimeException failure) {
			previewStatus.setText("Unable to clear the previous PDF: " + failure.getMessage());
			return;
		}
		if (path == null || !previewFiles.getItems().contains(path)) {
			previewStatus.setText("Generate the examination to preview its current PDFs.");
			return;
		}
		previewStatus.setText("Loading " + path.getFileName() + "...");
		previewWorkspace.openViewerPdfAsync(path, failure -> {

			// A newer selection, examination edit or closure
			// supersedes this asynchronous completion.
			if (request != previewRequest || !Objects.equals(previewFiles.getValue(), path) || !allowOutput()) {
				return;
			}
			if (failure != null) {
				previewStatus.setText("Cannot preview " + path.getFileName() + ": "
						+ Objects.toString(failure.getMessage(), failure.getClass().getSimpleName()));
				return;
			}
			previewedPdf = path;
			previewWorkspace.setManaged(true);
			previewWorkspace.setVisible(true);
			updatePrintActionState();
			previewStatus.setText("Showing " + path.getFileName());
		});
	}

	private void startNewExamination() {
		ExamBuilderDraft replacement = new ExamBuilderDraft(draft.getSubject());
		PrintableExamSettings settings = new PrintableExamSettings(draft.getSubject().getName(),
				managedStore.currentYear(), 5, 90, 5, 90);
		publishExamination(replacement, settings, true, "New examination draft.");
	}

	private void transferQuestion() {
		ExamBuilderDraft.Section source = sectionBox.getValue();
		ExamBuilderDraft.Section destination = transferTarget();
		long questionId = selectedQuestionId();
		if (destination != null && questionId > 0 && draft.transfer(source, destination, questionId)) {
			changed();
			sectionBox.setValue(destination);
			selectQuestion(questionId);
		}
	}

	private ExamBuilderDraft.Section transferTarget() {
		if (!managedIncludePaperTwo) {
			return null;
		}
		ExamBuilderDraft.Section section = sectionBox.getValue();
		if (section == null) {
			return null;
		}
		return switch (section) {
		case MULTIPLE_CHOICE -> null;
		case PAPER_ONE_WRITTEN -> ExamBuilderDraft.Section.PAPER_TWO_WRITTEN;
		case PAPER_TWO_WRITTEN -> ExamBuilderDraft.Section.PAPER_ONE_WRITTEN;
		};
	}

	private void updateActionState() {
		boolean readOnly = draft.isFinalised();
		long questionId = selectedQuestionId();
		boolean selected = questionId > 0;
		ExamBuilderDraft.Section section = sectionBox.getValue();
		boolean sectionAvailable = section != null
				&& (managedIncludePaperTwo || section != ExamBuilderDraft.Section.PAPER_TWO_WRITTEN);
		setHeaderText("Mock examination — " + draft.getSubject().getName() + (readOnly ? " — FINALISED" : " — DRAFT"));
		addButton.setDisable(readOnly || generating || !sectionAvailable);
		moveUpButton.setDisable(
				readOnly || generating || !selected || draft.adjacentWholeQuestionIndex(section, questionId, -1) < 0);
		moveDownButton.setDisable(
				readOnly || generating || !selected || draft.adjacentWholeQuestionIndex(section, questionId, 1) < 0);
		removeButton.setDisable(readOnly || generating || !selected);
		ExamBuilderDraft.Section target = transferTarget();
		transferButton.setVisible(target != null);
		transferButton.setManaged(target != null);
		transferButton.setDisable(readOnly || generating || !selected || target == null);
		transferButton.setText(
				target == ExamBuilderDraft.Section.PAPER_TWO_WRITTEN ? "Transfer to Paper 2" : "Transfer to Paper 1");
		includePaperTwoCheckBox.setDisable(readOnly || generating);
		for (TextField field : List.of(yearField, paperOnePerusalField, paperOneWorkingField)) {
			field.setEditable(!readOnly && !generating);
		}
		for (TextField field : List.of(paperTwoPerusalField, paperTwoWorkingField)) {
			field.setEditable(managedIncludePaperTwo && !readOnly && !generating);
		}
		generateButton.setDisable(generationAction == null || draft.isEmpty() || generating);
		boolean managed = managedStore != null;
		newExamButton.setDisable(!managed || generating);
		openManagedExamButton.setDisable(!managed || generating);
		saveManagedExamButton.setDisable(!managed || !managedWritable || readOnly || generating);
		deleteManagedDraftButton.setDisable(!managed || !managedWritable || generating);
		finaliseButton.setDisable(!managed || !managedWritable || readOnly || draft.isEmpty() || generating);

		// Annual reset remains independent of the displayed
		// examination's lifecycle and paper structure.
		resetYearButton.setDisable(!managed || !managedWritable || generating);
	}

	private void updatePaperTwoControls() {
		includePaperTwoCheckBox.setSelected(managedIncludePaperTwo);
		paperTwoLabel.setVisible(managedIncludePaperTwo);
		paperTwoLabel.setManaged(managedIncludePaperTwo);
		for (TextField field : List.of(paperTwoPerusalField, paperTwoWorkingField)) {
			field.setVisible(managedIncludePaperTwo);
			field.setManaged(managedIncludePaperTwo);
		}
		ExamBuilderDraft.Section previousSection = sectionBox.getValue();
		List<ExamBuilderDraft.Section> sections = managedIncludePaperTwo ? List.of(ExamBuilderDraft.Section.values())
				: List.of(ExamBuilderDraft.Section.MULTIPLE_CHOICE, ExamBuilderDraft.Section.PAPER_ONE_WRITTEN);
		if (!sectionBox.getItems().equals(sections)) {
			sectionBox.getItems().setAll(sections);

			// Preserve the current section where possible.
			// Excluding the selected Paper 2 returns to Paper 1.
			sectionBox.setValue(previousSection != null && sections.contains(previousSection) ? previousSection
					: ExamBuilderDraft.Section.PAPER_ONE_WRITTEN);
		}
	}

	private void updatePrintActionState() {
		boolean currentDocument = previewedPdf != null && previewWorkspace.isVisible()
				&& previewFiles.getItems().contains(previewedPdf) && previewedPdf.equals(previewFiles.getValue());
		printButton.setDisable(generating || printing || !currentDocument);
	}

	/**
	 * Selects whole Questions for a specified examination section, taking annual
	 * reservations into account.
	 */
	@FunctionalInterface
	public interface AnnualQuestionSelector {

		/**
		 * Opens a Question selection operation.
		 *
		 * @param owner             owning window
		 * @param section           destination examination section
		 * @param cohortYear        examination cohort calendar year
		 * @param lockedQuestionIds snapshot of reserved Question identifiers
		 * @return selected Questions, or empty when selection is cancelled
		 */
		Optional<List<Question>> select(Window owner, ExamBuilderDraft.Section section, int cohortYear,
				Set<Long> lockedQuestionIds);
	}

	/**
	 * Opens a Question selector supporting manual selections and generated complete
	 * examination candidates.
	 */
	@FunctionalInterface
	public interface CompleteQuestionSelector {

		/**
		 * Opens the selector with the current annual reservation snapshot.
		 *
		 * @param owner             owning window
		 * @param section           destination section for manual selection
		 * @param cohortYear        examination cohort calendar year
		 * @param lockedQuestionIds snapshot of reserved Question identifiers
		 * @return accepted selection outcome, or empty if cancelled
		 */
		Optional<ExamSelectionOutcome> select(Window owner, ExamBuilderDraft.Section section, int cohortYear,
				Set<Long> lockedQuestionIds);
	}

	/**
	 * Performs PDF generation using an immutable numbered assessment plan and
	 * validated examination metadata.
	 */
	@FunctionalInterface
	public interface GenerationAction {

		/**
		 * Generates the examination documents.
		 *
		 * @param settings    examination metadata
		 * @param plan        validated and numbered examination selections
		 * @param destination output directory
		 * @throws IOException if document generation fails
		 */
		void generate(PrintableExamSettings settings, PrintableAssessmentPlan plan, Path destination)
				throws IOException;
	}

	@FunctionalInterface
	interface PdfPrintAction {

		boolean print(Path document) throws Exception;
	}

	private record GeneratedOutput(Path directory, List<Path> documents) {

		private GeneratedOutput {
			Objects.requireNonNull(directory, "directory");
			documents = List.copyOf(documents);
		}
	}
}
