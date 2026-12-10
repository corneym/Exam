package au.edu.eq.questionbank.ui.search;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

import au.edu.eq.questionbank.model.CurriculumLevel;
import au.edu.eq.questionbank.model.CurriculumNode;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.model.SyllabusVersion;
import au.edu.eq.questionbank.repository.curriculum.CurriculumRepository;
import au.edu.eq.questionbank.ui.model.ExamBuilderDraft.Section;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionEngine.SearchResult;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionReport;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionReport.Comparison;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionRequest;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionRequest.Composition;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionRequest.SelectionStrategy;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionRequest.UnitAllocation;
import javafx.beans.property.ReadOnlyBooleanProperty;
import javafx.beans.property.ReadOnlyBooleanWrapper;
import javafx.collections.FXCollections;
import javafx.concurrent.Task;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.Separator;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;

/**
 * Configuration and read-only preview of a randomly generated examination.
 *
 * <p>
 * Repository access and candidate generation run on a dedicated background
 * executor. JavaFX controls and published results are confined to the JavaFX
 * application thread.
 */
final class RandomExamSelectionPane extends VBox {

	private Task<?> activeTask;
	private final Button cancelButton = new Button("Cancel generation");
	private final ComboBox<String> composition = new ComboBox<>();
	private final VBox configuration = new VBox(8);
	private final CurriculumRepository curriculumRepository;
	private CurriculumSnapshot curriculum;
	private ExecutorService executor;
	private final Button generateButton = new Button("Generate candidate");
	private final Function<RandomExamSelectionRequest, Preview> generator;
	private final TextField mcqMarks = new TextField("20");
	private final TextField paperTwoPercent = new TextField(
			Integer.toString(RandomExamSelectionRequest.DEFAULT_PAPER_TWO_PERCENT));
	private Preview preview;
	private final Button regenerateButton = new Button("Regenerate");
	private final TextArea results = new TextArea();
	private final TextField seed = new TextField(Long.toString(ThreadLocalRandom.current().nextLong()));
	private final Label status = new Label("Select Random selection to load the curriculum.");
	private final ComboBox<String> strategy = new ComboBox<>();
	private final Subject subject;
	private final Label targetSummary = new Label();
	private final TextField topicTolerance = new TextField(
			Integer.toString(RandomExamSelectionRequest.DEFAULT_TOPIC_TOLERANCE));
	private final TextField totalMarks = new TextField("60");
	private final TextField totalTolerance = new TextField(
			Integer.toString(RandomExamSelectionRequest.DEFAULT_TOTAL_MARKS_TOLERANCE));
	private final Map<Integer, UnitControls> unitControls = new LinkedHashMap<>();
	private final VBox unitDistribution = new VBox(8);
	private final TextField unitTolerance = new TextField(
			Integer.toString(RandomExamSelectionRequest.DEFAULT_UNIT_TOLERANCE));
	private boolean updating;
	private final Label validation = new Label();
	private String writtenCompositionMcq = "20";
	private final ReadOnlyBooleanWrapper candidateAvailable = new ReadOnlyBooleanWrapper(false);
	private final CheckBox autoBalancePercentages = new CheckBox("Auto-balance percentages");
	private final Map<TextField, String> pendingPercentageEdits = new LinkedHashMap<>();

	RandomExamSelectionPane(Subject subject, CurriculumRepository curriculumRepository,
			Function<RandomExamSelectionRequest, Preview> generator) {
		this.subject = Objects.requireNonNull(subject, "subject");
		this.curriculumRepository = Objects.requireNonNull(curriculumRepository, "curriculumRepository");
		this.generator = Objects.requireNonNull(generator, "generator");
		setId("random-exam-selection-pane");
		setSpacing(8);
		setPadding(new Insets(8));
		configureControls();
		configureLayout();
		configureListeners();
		updateControls();
	}

	void activate() {
		if (curriculum != null || activeTask != null) {
			return;
		}
		startTask(this::loadCurriculum, this::publishCurriculum, "Loading current curriculum...",
				"Curriculum loading cancelled.");
	}

	ReadOnlyBooleanProperty candidateAvailableProperty() {
		return candidateAvailable.getReadOnlyProperty();
	}

	void dispose() {
		Task<?> task = activeTask;
		activeTask = null;

		// Invalidate the active operation before cancelling it
		// so a late completion cannot publish into a closed dialog.
		if (task != null) {
			task.cancel(true);
		}
		if (executor != null) {
			executor.shutdownNow();
			executor = null;
		}
		preview = null;
		results.clear();
		status.setText(
				curriculum == null ? "Select Random selection to load the curriculum." : "Candidate not generated.");
		updateControls();
	}

	Preview preview() {
		return preview;
	}

	private void appendComparison(StringBuilder text, String name, Comparison comparison, boolean percentage) {
		String valueUnit = percentage ? "%" : "";
		String deviationUnit = percentage ? " pp" : "";
		text.append(String.format(Locale.ROOT, "%s: requested %.2f%s; achieved %.2f%s; " + "deviation %+.2f%s", name,
				comparison.requested(), valueUnit, comparison.achieved(), valueUnit, comparison.deviation(),
				deviationUnit));
		if (comparison.mandatory()) {
			text.append(String.format(Locale.ROOT, "; tolerance ±%.2f%s; %s", comparison.tolerance(), deviationUnit,
					comparison.withinTolerance() ? "within tolerance" : "OUTSIDE TOLERANCE"));
		} else {
			text.append("; nominal mark target");
		}
		text.append('\n');
	}

	private void appendDistribution(StringBuilder text, RandomExamSelectionReport report) {
		text.append("\nCURRICULUM DISTRIBUTION\n");
		for (var unit : report.units()) {
			text.append('\n').append(nodeLabel(unit.unitId())).append('\n');
			appendComparison(text, "Unit marks", unit.marks(), false);
			appendComparison(text, "Unit percentage", unit.percentage(), true);
			for (var topic : unit.topics()) {
				text.append('\n').append(nodeLabel(topic.topicId())).append('\n');
				appendComparison(text, "Topic marks", topic.marks(), false);
				appendComparison(text, "Share of Unit", topic.percentage(), true);
				double attributedSubtopicMarks = 0.0;
				for (var subtopic : new TreeMap<>(topic.subtopicMarks()).entrySet()) {
					text.append(String.format(Locale.ROOT, "  %s: %.2f marks%n", nodeLabel(subtopic.getKey()),
							subtopic.getValue()));
					attributedSubtopicMarks += subtopic.getValue();
				}
				double unattributedSubtopicMarks = Math.max(0.0, topic.marks().achieved() - attributedSubtopicMarks);
				if (unattributedSubtopicMarks > 1.0e-9) {
					text.append(String.format(Locale.ROOT, "  Without Subtopic attribution: " + "%.2f marks%n",
							unattributedSubtopicMarks));
				}
				if (topic.availableDescriptors().isEmpty()) {
					text.append("  Descriptor coverage: " + "not applicable (none available)\n");
				} else {
					text.append(String.format(Locale.ROOT, "  Descriptor coverage: %d of %d " + "(%.1f%%)%n",
							topic.coveredDescriptors().size(), topic.availableDescriptors().size(),
							100.0 * topic.descriptorCoverage()));
					for (long descriptorId : new TreeSet<>(topic.availableDescriptors())) {
						text.append("    ").append(
								topic.coveredDescriptors().contains(descriptorId) ? "Covered: " : "Not covered: ")
								.append(nodeLabel(descriptorId)).append('\n');
					}
				}
			}
		}
	}

	private void appendSelectedQuestions(StringBuilder text, SearchResult result) {
		text.append("\nSELECTED WHOLE QUESTIONS\n");
		for (Section section : Section.values()) {
			text.append('\n').append(section).append('\n');
			if (result.candidates(section).isEmpty()) {
				text.append("  None\n");
				continue;
			}
			int number = 1;
			for (var candidate : result.candidates(section)) {
				text.append(String.format(Locale.ROOT, "  %d. %d marks%n", number++, candidate.marks()));
				for (Question question : candidate.questions()) {
					text.append(String.format(Locale.ROOT,
							"     Question %s — %d marks " + "(Question ID %d, Booklet ID %d)%n",
							question.getQuestionCode(), question.getMarks(), question.getId(),
							question.getBooklet().getId()));
				}
			}
		}
	}

	private void cancelGeneration() {
		if (activeTask != null) {
			activeTask.cancel(true);
		}
	}

	private void commitPercentageEdit(TextField field, List<TextField> group, int minimum) {
		boolean edited = pendingPercentageEdits.remove(field) != null;
		if (!edited || updating || !autoBalancePercentages.isSelected()) {
			return;
		}
		try {
			if (field.isDisabled() || !group.contains(field) || group.size() < 2) {
				return;
			}
			int percentage;
			try {
				percentage = readInteger(field, "Percentage");
			} catch (IllegalArgumentException failure) {

				// Leave invalid input visible for correction without
				// changing any other percentage fields.
				return;
			}
			int otherCount = group.size() - 1;

			// Every other selected Unit must retain at least 1%.
			// Topics may receive zero.
			if (percentage < minimum || percentage > 100 - minimum * otherCount) {
				return;
			}
			int remaining = 100 - percentage;
			int base = remaining / otherCount;
			int remainder = remaining % otherCount;
			updating = true;
			try {
				for (TextField other : group) {
					if (other == field) {
						continue;
					}

					// Distribute any indivisible percentage points in
					// the existing display order for deterministic totals.
					int allocation = base;
					if (remainder > 0) {
						allocation++;
						remainder--;
					}
					pendingPercentageEdits.remove(other);
					other.setText(Integer.toString(allocation));
				}
			} finally {
				updating = false;
			}
		} finally {

			// Validate the completed allocation once all related
			// percentage fields have been updated.
			configurationChanged();
		}
	}

	private void configurationChanged() {
		if (updating) {
			return;
		}
		if (preview != null) {
			preview = null;
			results.clear();
			status.setText("Configuration changed. Generate a new candidate.");
		}
		updateControls();
	}

	private void configureControls() {
		autoBalancePercentages.setId("random-exam-auto-balance");
		autoBalancePercentages.setSelected(true);
		autoBalancePercentages.setWrapText(true);
		autoBalancePercentages.setTooltip(new Tooltip("Automatically distribute the remaining percentage "
				+ "when Enter is pressed or a percentage field loses focus. "
				+ "Disable to enter a custom distribution."));
		composition.setId("random-exam-composition");
		composition.setItems(
				FXCollections.observableArrayList("MCQ only", "MCQ + P1 written", "MCQ + P1 written + P2 written"));
		composition.getSelectionModel().select(2);
		composition.setMaxWidth(Double.MAX_VALUE);
		strategy.setId("random-exam-strategy");
		strategy.setItems(
				FXCollections.observableArrayList("Subtopic balanced", "Descriptor balanced", "Fully random"));
		strategy.getSelectionModel().selectFirst();
		strategy.setMaxWidth(Double.MAX_VALUE);
		totalMarks.setId("random-exam-total-marks");
		mcqMarks.setId("random-exam-mcq-marks");
		paperTwoPercent.setId("random-exam-p2-percent");
		totalTolerance.setId("random-exam-total-tolerance");
		unitTolerance.setId("random-exam-unit-tolerance");
		topicTolerance.setId("random-exam-topic-tolerance");
		seed.setId("random-exam-seed");
		generateButton.setId("random-exam-generate");
		regenerateButton.setId("random-exam-regenerate");
		cancelButton.setId("random-exam-cancel");
		results.setId("random-exam-results");
		results.setEditable(false);
		results.setWrapText(true);
		results.setPromptText("Generate a candidate to inspect its examination marks, "
				+ "curriculum distribution and selected Questions.");
		status.setId("random-exam-status");
		validation.setId("random-exam-validation");
		targetSummary.setId("random-exam-target-summary");
		status.setWrapText(true);
		validation.setWrapText(true);
		targetSummary.setWrapText(true);
		unitDistribution.setId("random-exam-unit-distribution");
		generateButton.setOnAction(_ -> generate(false));
		regenerateButton.setOnAction(_ -> generate(true));
		cancelButton.setOnAction(_ -> cancelGeneration());
	}

	private void configureLayout() {
		Label explanation = new Label("Generate a complete candidate examination using "
				+ "current-syllabus applicability. " + "Paper 1 includes all MCQ marks. "
				+ "The existing draft remains unchanged " + "until a candidate is accepted.");
		explanation.setWrapText(true);
		Label allocationExplanation = new Label("Topic percentages are relative to their Unit. "
				+ "Press Enter or leave a percentage field to apply automatic balancing.");
		allocationExplanation.setWrapText(true);
		configuration.getChildren().addAll(new Label("EXAMINATION CONFIGURATION"), fieldRow("Composition", composition),
				fieldRow("Total marks", totalMarks), fieldRow("Exact MCQ marks", mcqMarks),
				fieldRow("Paper 2 share of total marks (%)", paperTwoPercent), targetSummary, new Separator(),
				new Label("TOLERANCES"), fieldRow("Total / written-paper marks (±)", totalTolerance),
				fieldRow("Unit percentage points (±)", unitTolerance),
				fieldRow("Topic percentage points (±)", topicTolerance), new Separator(),
				new Label("CURRICULUM DISTRIBUTION"), autoBalancePercentages, allocationExplanation, unitDistribution,
				new Separator(), new Label("RANDOMISATION"), fieldRow("Strategy", strategy), fieldRow("Seed", seed),
				validation);
		configuration.setPadding(new Insets(8));
		ScrollPane configurationScroll = new ScrollPane(configuration);
		configurationScroll.setFitToWidth(true);
		configurationScroll.setMinWidth(280);
		Label resultsHeading = new Label("CANDIDATE RESULTS");
		VBox resultsPanel = new VBox(8, resultsHeading, results);
		resultsPanel.setPadding(new Insets(8));
		VBox.setVgrow(results, Priority.ALWAYS);
		SplitPane split = new SplitPane(configurationScroll, resultsPanel);
		split.setDividerPositions(0.46);
		VBox.setVgrow(split, Priority.ALWAYS);
		HBox actions = new HBox(8, generateButton, regenerateButton, cancelButton);
		actions.setAlignment(Pos.CENTER_LEFT);
		Label previewNotice = new Label("Use Candidate to transfer the generated examination "
				+ "into the editable draft. Questions are not " + "reserved until the examination is finalised.");
		previewNotice.setWrapText(true);
		getChildren().addAll(explanation, split, actions, status, previewNotice);
	}

	private void configureListeners() {
		autoBalancePercentages.selectedProperty().addListener((_, _, _) -> {

			// Switching modes must not redistribute existing percentages.
			// Only subsequent edits in automatic mode initiate balancing.
			pendingPercentageEdits.clear();
			updateControls();
		});
		composition.getSelectionModel().selectedIndexProperty().addListener((_, oldValue, newValue) -> {
			updating = true;
			try {
				if (newValue.intValue() == 0) {
					writtenCompositionMcq = mcqMarks.getText();
					mcqMarks.setText(totalMarks.getText());
				} else if (oldValue.intValue() == 0) {
					mcqMarks.setText(writtenCompositionMcq);
				}
			} finally {
				updating = false;
			}
			configurationChanged();
		});
		totalMarks.textProperty().addListener((_, _, newValue) -> {
			if (composition.getSelectionModel().getSelectedIndex() == 0) {
				mcqMarks.setText(newValue);
			}
			configurationChanged();
		});
		for (TextField field : List.of(mcqMarks, paperTwoPercent, totalTolerance, unitTolerance, topicTolerance,
				seed)) {
			field.textProperty().addListener((_, _, _) -> configurationChanged());
		}
		strategy.getSelectionModel().selectedIndexProperty().addListener((_, _, _) -> configurationChanged());
	}

	private void configurePercentageField(TextField field, Supplier<List<TextField>> groupSupplier, int minimum) {
		field.textProperty().addListener((_, oldValue, newValue) -> {
			if (updating || !autoBalancePercentages.isSelected() || field.isDisabled()) {
				pendingPercentageEdits.remove(field);
			} else {

				// Retain the value from before the current edit so
				// restoring the original text does not rebalance peers.
				String original = pendingPercentageEdits.computeIfAbsent(field, _ -> oldValue);
				if (Objects.equals(original, newValue)) {
					pendingPercentageEdits.remove(field);
				}
			}

			// Invalidate an existing candidate immediately, even
			// though percentage redistribution waits for commitment.
			configurationChanged();
		});
		field.setOnAction(event -> {
			if (autoBalancePercentages.isSelected()) {
				commitPercentageEdit(field, groupSupplier.get(), minimum);
				event.consume();
			}
		});
		field.focusedProperty().addListener((_, _, focused) -> {
			if (!focused) {
				commitPercentageEdit(field, groupSupplier.get(), minimum);
			}
		});
	}

	private HBox fieldRow(String description, Node control) {
		Label label = new Label(description);
		label.setWrapText(true);
		label.setPrefWidth(215);
		label.setMinWidth(145);
		HBox row = new HBox(8, label, control);
		row.setAlignment(Pos.CENTER_LEFT);
		HBox.setHgrow(control, Priority.ALWAYS);
		return row;
	}

	private void generate(boolean newSeed) {
		if (activeTask != null || curriculum == null) {
			return;
		}
		RandomExamSelectionRequest request;
		try {
			request = readRequest();
			if (newSeed) {
				long previousSeed = request.randomSeed();
				long nextSeed;
				do {
					nextSeed = ThreadLocalRandom.current().nextLong();
				} while (nextSeed == previousSeed);
				seed.setText(Long.toString(nextSeed));
				request = readRequest();
			}
		} catch (IllegalArgumentException failure) {
			validation.setText(failure.getMessage());
			updateControls();
			return;
		}
		preview = null;
		results.clear();

		// Capture the immutable request on the JavaFX thread.
		// The worker must not read JavaFX controls.
		RandomExamSelectionRequest snapshot = request;
		startTask(() -> generator.apply(snapshot), this::publishPreview, "Generating candidate examination...",
				"Generation cancelled.");
	}

	private CurriculumSnapshot loadCurriculum() {
		List<SyllabusVersion> currentVersions = curriculumRepository.findVersionsForSubject(subject).stream()
				.filter(SyllabusVersion::isCurrent).toList();
		if (currentVersions.size() != 1) {
			throw new IllegalStateException("The Working Subject must have exactly one " + "current syllabus.");
		}
		SyllabusVersion current = currentVersions.getFirst();
		List<CurriculumNode> units = new ArrayList<>();
		Map<Long, List<CurriculumNode>> topics = new LinkedHashMap<>();
		Map<Long, String> labels = new LinkedHashMap<>();
		for (CurriculumNode unit : curriculumRepository.findRootNodes(current)) {
			String code = unit.getCode().trim();
			if (unit.getLevel() != CurriculumLevel.UNIT || (!"3".equals(code) && !"4".equals(code))) {
				continue;
			}
			boolean duplicate = units.stream().anyMatch(existing -> existing.getCode().trim().equals(code));
			if (duplicate) {
				throw new IllegalStateException("Duplicate curriculum Unit " + code);
			}
			List<CurriculumNode> children = curriculumRepository.findChildren(unit).stream()
					.filter(node -> node.getLevel() == CurriculumLevel.TOPIC).toList();
			if (children.isEmpty()) {
				continue;
			}
			units.add(unit);
			topics.put(unit.getId(), children);
			labels.put(unit.getId(), unit.getCode() + " " + unit.getName());
			for (CurriculumNode topic : children) {
				labels.put(topic.getId(), topic.getCode() + " " + topic.getName());
			}
		}
		if (units.isEmpty()) {
			throw new IllegalStateException("No Unit 3 or Unit 4 Topics exist " + "in the current syllabus.");
		}
		for (CurriculumNode node : curriculumRepository.findReviewNodes(current)) {
			labels.put(node.getId(), node.getCode() + " " + node.getName());
		}
		return new CurriculumSnapshot(List.copyOf(units), Map.copyOf(topics), Map.copyOf(labels));
	}

	private String nodeLabel(long nodeId) {
		if (curriculum == null) {
			return "Curriculum node " + nodeId;
		}
		return curriculum.labels().getOrDefault(nodeId, "Curriculum node " + nodeId);
	}

	private void publishCurriculum(CurriculumSnapshot snapshot) {
		updating = true;
		try {
			curriculum = snapshot;
			pendingPercentageEdits.clear();
			unitControls.clear();
			unitDistribution.getChildren().clear();
			for (CurriculumNode unit : snapshot.units()) {
				String unitCode = unit.getCode() == null ? "" : unit.getCode().trim();
				int number;
				try {
					number = Integer.parseInt(unitCode);
				} catch (NumberFormatException e) {
					number = Math.toIntExact(unit.getId());
				}
				CheckBox selected = new CheckBox("Unit " + number + " — " + unit.getName());
				selected.setId("random-exam-unit-" + number);
				selected.setSelected(true);
				selected.setWrapText(true);
				TextField unitPercent = new TextField();
				unitPercent.setId("random-exam-unit-percent-" + number);
				VBox topicBox = new VBox(6);
				VBox unitBox = new VBox(6, selected, fieldRow("Unit share (%)", unitPercent), topicBox);
				Map<Long, TextField> topicFields = new LinkedHashMap<>();
				List<CurriculumNode> topics = snapshot.topics().get(unit.getId());
				int base = 100 / topics.size();
				int remainder = 100 % topics.size();
				for (int index = 0; index < topics.size(); index++) {
					CurriculumNode topic = topics.get(index);
					int initialPercent = base + (index < remainder ? 1 : 0);
					TextField topicPercent = new TextField(Integer.toString(initialPercent));
					topicPercent.setId("random-exam-topic-percent-" + topic.getId());
					topicPercent.setDisable(topics.size() == 1);
					topicFields.put(topic.getId(), topicPercent);
					topicBox.getChildren()
							.add(fieldRow(topic.getCode() + " " + topic.getName() + " (%)", topicPercent));

					// Topic redistribution is confined to the containing
					// selected Unit. Individual Topics may receive zero.
					configurePercentageField(topicPercent,
							() -> selected.isSelected() ? List.copyOf(topicFields.values()) : List.of(), 0);
				}
				UnitControls controls = new UnitControls(number, unit.getId(), selected, unitPercent, topicBox,
						topicFields);
				unitControls.put(number, controls);
				unitDistribution.getChildren().add(unitBox);
				selected.selectedProperty().addListener((_, _, _) -> unitSelectionChanged());

				// Selected Units share the complete examination allocation.
				configurePercentageField(unitPercent, this::selectedUnitPercentageFields, 1);
			}
			resetUnitPercentages();
		} finally {
			updating = false;
		}
		status.setText("Current curriculum loaded.");
		updateControls();
	}

	private void publishPreview(Preview generated) {
		preview = Objects.requireNonNull(generated, "generated");
		RandomExamSelectionReport report = preview.report();
		SearchResult result = preview.result();
		StringBuilder text = new StringBuilder();
		text.append(report.summary()).append('\n');
		text.append("Seed: ").append(preview.request().randomSeed()).append('\n');
		text.append("Evaluated candidates: ").append(result.evaluatedCandidates()).append('\n');
		text.append("Selected whole Questions: ").append(result.wholeQuestionCount()).append("\n\nEXAMINATION MARKS\n");
		appendComparison(text, "Total marks", report.total(), false);
		Comparison mcq = report.sections().get(Section.MULTIPLE_CHOICE);
		Comparison paperOneWritten = report.sections().get(Section.PAPER_ONE_WRITTEN);
		Comparison paperTwo = report.sections().get(Section.PAPER_TWO_WRITTEN);

		// The combined Paper 1 figure is informational.
		// Its component sections retain their mandatory constraints.
		Comparison paperOneTotal = new Comparison(preview.request().paperOneTotalMarks(),
				mcq.achieved() + paperOneWritten.achieved(), 0, false);
		appendComparison(text, "Paper 1 total (MCQ + written)", paperOneTotal, false);
		appendComparison(text, "  MCQ", mcq, false);
		appendComparison(text, "  P1 written", paperOneWritten, false);
		appendComparison(text, "Paper 2 total", paperTwo, false);
		text.append("\nMANDATORY CONSTRAINTS\n");
		if (report.failures().isEmpty()) {
			text.append("All satisfied.\n");
		} else {
			for (var failure : report.failures()) {
				String description = switch (failure.kind()) {
				case EMPTY_EXAMINATION -> "No examination marks selected";
				case EXCLUDED_CURRICULUM -> "Excluded curriculum placement";
				case MISSING_PAPER_ONE -> "Required Paper 1 is missing";
				case MISSING_PAPER_TWO -> "Required Paper 2 is missing";
				case MCQ_MARKS -> "Exact MCQ target not achieved";
				case PAPER_ONE_MARKS -> "Paper 1 marks outside tolerance";
				case PAPER_TWO_MARKS -> "Paper 2 marks outside tolerance";
				case TOPIC_DISTRIBUTION -> "Topic distribution outside tolerance";
				case TOTAL_MARKS -> "Total marks outside tolerance";
				case UNIT_DISTRIBUTION -> "Unit distribution outside tolerance";
				};
				text.append("  ").append(description).append(" — ").append(failure.scope()).append('\n');
			}
		}
		appendDistribution(text, report);
		text.append("\nOPTIONAL BALANCING\n");
		if (preview.request().strategy() == SelectionStrategy.FULLY_RANDOM) {
			text.append("No optional balancing objective applied.\n");
		} else if (report.optionalPenalty() <= 1.0e-9) {
			text.append("Optional balancing objective achieved.\n");
		} else {
			text.append("Optional balancing remains imperfect. " + "This is not a mandatory constraint failure.\n");
			text.append(String.format(Locale.ROOT, "Optional imbalance score: %.4f%n", report.optionalPenalty()));
		}
		appendSelectedQuestions(text, result);
		results.setText(text.toString());
		results.positionCaret(0);
		status.setText(report.compliant() ? "Compliant candidate generated."
				: "Best-effort candidate generated. " + "Review mandatory constraint failures.");
	}

	private int readInteger(TextField field, String description) {
		try {
			return Integer.parseInt(field.getText().trim());
		} catch (NumberFormatException failure) {
			throw new IllegalArgumentException(description + " must be a whole number.", failure);
		}
	}

	private RandomExamSelectionRequest readRequest() {
		if (curriculum == null) {
			throw new IllegalArgumentException("Current curriculum has not been loaded.");
		}
		if (!pendingPercentageEdits.isEmpty()) {
			throw new IllegalArgumentException("Finish editing percentages by pressing Enter or leaving the field.");
		}
		Composition selectedComposition = switch (composition.getSelectionModel().getSelectedIndex()) {
		case 0 -> Composition.MCQ_ONLY;
		case 1 -> Composition.MCQ_P1;
		case 2 -> Composition.MCQ_P1_P2;
		default -> throw new IllegalArgumentException("Select an examination composition.");
		};
		SelectionStrategy selectedStrategy = switch (strategy.getSelectionModel().getSelectedIndex()) {
		case 0 -> SelectionStrategy.SUBTOPIC_BALANCED;
		case 1 -> SelectionStrategy.DESCRIPTOR_BALANCED;
		case 2 -> SelectionStrategy.FULLY_RANDOM;
		default -> throw new IllegalArgumentException("Select a randomisation strategy.");
		};
		List<UnitAllocation> allocations = new ArrayList<>();
		for (UnitControls unit : unitControls.values()) {
			if (!unit.selected().isSelected()) {
				continue;
			}
			Map<Long, Integer> percentages = new LinkedHashMap<>();
			for (var topic : unit.topicPercentages().entrySet()) {
				percentages.put(topic.getKey(),
						readInteger(topic.getValue(), nodeLabel(topic.getKey()) + " percentage"));
			}
			allocations.add(new UnitAllocation(unit.number(), unit.unitId(),
					readInteger(unit.percentage(), "Unit " + unit.number() + " percentage"), percentages));
		}
		long randomSeed;
		try {
			randomSeed = Long.parseLong(seed.getText().trim());
		} catch (NumberFormatException failure) {
			throw new IllegalArgumentException("Seed must be a valid 64-bit whole number.", failure);
		}
		return new RandomExamSelectionRequest(selectedComposition, readInteger(totalMarks, "Total marks"),
				readInteger(mcqMarks, "MCQ marks"),
				selectedComposition == Composition.MCQ_P1_P2
						? readInteger(paperTwoPercent, "Paper 2 percentage of total marks")
						: 0,
				readInteger(totalTolerance, "Total mark tolerance"), readInteger(unitTolerance, "Unit tolerance"),
				readInteger(topicTolerance, "Topic tolerance"), allocations, selectedStrategy, randomSeed);
	}

	private void resetUnitPercentages() {
		long selectedCount = unitControls.values().stream().filter(unit -> unit.selected().isSelected()).count();
		for (UnitControls unit : unitControls.values()) {
			boolean selected = unit.selected().isSelected();

			// The Unit selection has changed, so any pending Unit
			// percentage edit belongs to the previous allocation group.
			pendingPercentageEdits.remove(unit.percentage());
			if (!selected) {
				unit.topicPercentages().values().forEach(pendingPercentageEdits::remove);
			}
			unit.percentage().setText(selected ? selectedCount == 1 ? "100" : "50" : "0");
			unit.percentage().setDisable(!selected || selectedCount == 1);
			unit.topicBox().setVisible(selected);
			unit.topicBox().setManaged(selected);
		}
	}

	private List<TextField> selectedUnitPercentageFields() {
		return unitControls.values().stream().filter(unit -> unit.selected().isSelected()).map(UnitControls::percentage)
				.toList();
	}

	private <T> void startTask(Callable<T> operation, Consumer<T> onSuccess, String runningMessage,
			String cancelledMessage) {
		if (activeTask != null) {
			return;
		}
		if (executor == null || executor.isShutdown()) {
			executor = Executors.newSingleThreadExecutor(runnable -> {
				Thread thread = new Thread(runnable, "random-examination-selection");
				thread.setDaemon(true);
				return thread;
			});
		}
		Task<T> task = new Task<>() {

			@Override
			protected T call() throws Exception {
				return operation.call();
			}
		};
		activeTask = task;
		status.setText(runningMessage);
		task.setOnSucceeded(_ -> {
			if (activeTask != task) {
				return;
			}
			activeTask = null;
			try {
				onSuccess.accept(task.getValue());
			} catch (RuntimeException failure) {
				status.setText("Unable to publish result: " + failure.getMessage());
			}
			updateControls();
		});
		task.setOnFailed(_ -> {
			if (activeTask != task) {
				return;
			}
			activeTask = null;
			Throwable failure = task.getException();
			String message = failure.getMessage();
			status.setText("Operation failed: " + (message == null ? failure.getClass().getSimpleName() : message));
			updateControls();
		});
		task.setOnCancelled(_ -> {
			if (activeTask != task) {
				return;
			}
			activeTask = null;
			status.setText(cancelledMessage);
			updateControls();
		});
		updateControls();

		// A single worker serialises cancelled and subsequent operations
		// even when the underlying repository does not immediately
		// respond to thread interruption.
		executor.execute(task);
	}

	private void unitSelectionChanged() {
		if (updating) {
			return;
		}
		updating = true;
		try {
			resetUnitPercentages();
		} finally {
			updating = false;
		}
		configurationChanged();
	}

	private void updateControls() {
		boolean busy = activeTask != null;
		boolean loaded = curriculum != null;
		configuration.setDisable(busy || !loaded);
		cancelButton.setDisable(!busy || !loaded);
		int compositionIndex = composition.getSelectionModel().getSelectedIndex();
		mcqMarks.setDisable(compositionIndex == 0);
		paperTwoPercent.setDisable(compositionIndex != 2);
		boolean valid = false;
		if (loaded) {
			try {
				RandomExamSelectionRequest request = readRequest();
				targetSummary.setText("Paper 1: %d marks (MCQ %d + written %d)".formatted(request.paperOneTotalMarks(),
						request.mcqMarks(), request.targetMarks(Section.PAPER_ONE_WRITTEN))
						+ "\nPaper 2: %d marks".formatted(request.targetMarks(Section.PAPER_TWO_WRITTEN)));
				validation.setText("Configuration valid.");
				valid = true;
			} catch (IllegalArgumentException failure) {
				targetSummary.setText("Correct the configuration " + "to calculate paper targets.");
				validation.setText(failure.getMessage());
			}
		} else {
			targetSummary.setText("");
			validation.setText("Current curriculum required.");
		}
		generateButton.setDisable(busy || !valid);
		regenerateButton.setDisable(busy || !valid);

		// Only a completed, non-empty candidate matching the
		// current configuration can be explicitly accepted.
		candidateAvailable.set(!busy && valid && preview != null && preview.result().wholeQuestionCount() > 0);
	}

	record Preview(RandomExamSelectionRequest request, SearchResult result, RandomExamSelectionReport report) {

		Preview {
			Objects.requireNonNull(request, "request");
			Objects.requireNonNull(result, "result");
			Objects.requireNonNull(report, "report");
			if (result.compliant() != report.compliant()) {
				throw new IllegalStateException("Candidate and report compliance disagree.");
			}
		}
	}

	private record CurriculumSnapshot(List<CurriculumNode> units, Map<Long, List<CurriculumNode>> topics,
			Map<Long, String> labels) {
	}

	private record UnitControls(int number, long unitId, CheckBox selected, TextField percentage, VBox topicBox,
			Map<Long, TextField> topicPercentages) {
	}
}
