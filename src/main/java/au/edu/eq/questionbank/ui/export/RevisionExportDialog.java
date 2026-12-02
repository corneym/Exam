package au.edu.eq.questionbank.ui.export;

import java.io.File;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiPredicate;
import java.util.function.Function;

import au.edu.eq.questionbank.model.CurriculumLevel;
import au.edu.eq.questionbank.model.CurriculumNode;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.service.revision.RevisionGroupingMode;
import javafx.application.Platform;
import javafx.geometry.Insets;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBoxTreeItem;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.control.TreeItem;
import javafx.scene.control.TreeView;
import javafx.scene.control.cell.CheckBoxTreeCell;
import javafx.scene.layout.GridPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.Window;

/**
 * Collects curriculum branch, grouping and destination choices for revision
 * exports scoped to the authoritative Working Subject.
 */
public final class RevisionExportDialog extends Dialog<ButtonType> {

	private static final double CURRICULUM_TREE_HEIGHT = 240;
	private static final double CURRICULUM_TREE_WIDTH = 440;
	private static final int FILE_CONTROL_SPACING = 6;
	private static final int FORM_COLUMN_GAP = 10;
	private static final int FORM_ROW_GAP = 8;
	private static final int FORM_PADDING = 10;
	private final TreeView<CurriculumNode> curriculumTree = new TreeView<>();
	private final BiPredicate<Subject, Set<Long>> descriptorGroupingAvailable;
	private final TextField destinationField = new TextField();
	private Path destinationParent;
	private final Button exportButton;
	private final Function<Subject, List<? extends CurriculumNode>> exportableNodes;
	private final ComboBox<RevisionGroupingMode> groupingBox = new ComboBox<>();
	private final RevisionExportPresentation presentation;
	private boolean selectionRefreshPending;
	private final Subject subject;
	private final Label subjectLabel = new Label();

	/**
	 * Creates a revision export dialog scoped to the authoritative Working Subject.
	 *
	 * @param owner                       owner window
	 * @param presentation                revision export presentation
	 * @param subject                     authoritative Working Subject
	 * @param exportableNodes             provider of eligible Units, Topics and
	 *                                    Subtopics, ordered with parents before
	 *                                    children
	 * @param descriptorGroupingAvailable capability check for the selected scope
	 * @throws NullPointerException  if presentation, subject or either provider is
	 *                               null
	 * @throws IllegalStateException if the curriculum provider returns invalid
	 *                               nodes or hierarchy relationships
	 */
	public RevisionExportDialog(Window owner, RevisionExportPresentation presentation, Subject subject,
			Function<Subject, List<? extends CurriculumNode>> exportableNodes,
			BiPredicate<Subject, Set<Long>> descriptorGroupingAvailable) {
		this.presentation = Objects.requireNonNull(presentation, "presentation");
		this.subject = Objects.requireNonNull(subject, "subject");
		this.exportableNodes = Objects.requireNonNull(exportableNodes, "exportableNodes");
		this.descriptorGroupingAvailable = Objects.requireNonNull(descriptorGroupingAvailable,
				"descriptorGroupingAvailable");
		setTitle(presentation.title);
		setHeaderText(presentation.header);
		setResizable(true);
		initOwner(owner);
		ButtonType exportButtonType = new ButtonType("Export", ButtonBar.ButtonData.OK_DONE);
		getDialogPane().getButtonTypes().addAll(exportButtonType, ButtonType.CANCEL);
		subjectLabel.setId(presentation.controlPrefix + "subject");
		subjectLabel.setText(subject.getName());
		curriculumTree.setId(presentation.controlPrefix + "units");
		curriculumTree.setShowRoot(false);
		curriculumTree.setCellFactory(CheckBoxTreeCell.forTreeView());
		curriculumTree.setPrefHeight(CURRICULUM_TREE_HEIGHT);
		curriculumTree.setPrefWidth(CURRICULUM_TREE_WIDTH);
		curriculumTree.setTooltip(new Tooltip("Select curriculum branches to include in the generated "
				+ presentation.outputDescription + ". Selecting a branch includes its descendants."));
		Label emptyLabel = new Label("No curriculum branches contain revision questions.");
		VBox curriculumBox = new VBox(4, curriculumTree, emptyLabel);
		VBox.setVgrow(curriculumTree, Priority.ALWAYS);
		groupingBox.setId(presentation.controlPrefix + "grouping");
		groupingBox.setPromptText("Select grouping");
		groupingBox.setMaxWidth(Double.MAX_VALUE);
		groupingBox.setTooltip(new Tooltip("Choose how Questions are organised in the generated "
				+ presentation.outputDescription + "; stored curriculum and Question data are unchanged."));
		destinationField.setId(presentation.controlPrefix + "destination");
		destinationField.setEditable(false);
		destinationField.setPromptText("Choose destination folder");
		Button browseButton = new Button("Browse...");
		browseButton.setId(presentation.controlPrefix + "browse");
		browseButton.setOnAction(_ -> chooseDestination(owner));
		HBox destinationBox = new HBox(FILE_CONTROL_SPACING, destinationField, browseButton);
		HBox.setHgrow(destinationField, Priority.ALWAYS);
		GridPane grid = new GridPane();
		grid.setHgap(FORM_COLUMN_GAP);
		grid.setVgap(FORM_ROW_GAP);
		grid.setPadding(new Insets(FORM_PADDING));
		grid.add(new Label("Subject:"), 0, 0);
		grid.add(subjectLabel, 1, 0);
		grid.add(new Label("Curriculum to include:"), 0, 1);
		grid.add(curriculumBox, 1, 1);
		grid.add(new Label("Group questions by:"), 0, 2);
		grid.add(groupingBox, 1, 2);
		grid.add(new Label("Destination parent:"), 0, 3);
		grid.add(destinationBox, 1, 3);
		GridPane.setHgrow(curriculumBox, Priority.ALWAYS);
		GridPane.setVgrow(curriculumBox, Priority.ALWAYS);
		getDialogPane().setContent(grid);
		exportButton = (Button) getDialogPane().lookupButton(exportButtonType);
		exportButton.setId(presentation.controlPrefix + "start");
		exportButton.setDisable(true);
		groupingBox.valueProperty().addListener((_, _, _) -> updateExportButton());
		refreshCurriculum();
		boolean empty = curriculumTree.getRoot().getChildren().isEmpty();
		emptyLabel.setVisible(empty);
		emptyLabel.setManaged(empty);
		curriculumTree.setDisable(empty);
		refreshGroupingModes();
		updateExportButton();
	}

	/**
	 * Returns the selected parent directory for the generated output.
	 *
	 * @return selected parent directory, or null before selection
	 */
	public Path getDestinationParent() {
		return destinationParent;
	}

	/**
	 * Returns the selected presentation grouping mode.
	 *
	 * @return selected grouping mode, or null when no scope is selected
	 */
	public RevisionGroupingMode getGroupingMode() {
		return groupingBox.getValue();
	}

	/**
	 * Returns selected curriculum branches without redundant descendants.
	 * <p>
	 * A fully selected Unit or Topic represents its complete subtree. Partially
	 * selected branches are represented by their selected descendants.
	 *
	 * @return immutable selected Unit, Topic and Subtopic identifiers
	 */
	public Set<Long> getSelectedCurriculumNodeIds() {
		Set<Long> selectedIds = new LinkedHashSet<>();
		TreeItem<CurriculumNode> root = curriculumTree.getRoot();
		if (root != null) {
			for (TreeItem<CurriculumNode> child : root.getChildren()) {
				collectSelectedBranches((CheckBoxTreeItem<CurriculumNode>) child, selectedIds);
			}
		}
		return Set.copyOf(selectedIds);
	}

	/**
	 * Returns the authoritative Working Subject for this export.
	 *
	 * @return fixed export Subject
	 */
	public Subject getSelectedSubject() {
		return subject;
	}

	private void chooseDestination(Window owner) {
		File selected = createDestinationChooser().showDialog(owner);
		if (selected != null) {
			setDestinationParent(selected.toPath());
		}
	}

	private void collectSelectedBranches(CheckBoxTreeItem<CurriculumNode> item, Set<Long> selectedIds) {
		if (item.isSelected() && !item.isIndeterminate()) {

			// A completely selected branch already includes every descendant.
			selectedIds.add(item.getValue().getId());
			return;
		}
		for (TreeItem<CurriculumNode> child : item.getChildren()) {
			collectSelectedBranches((CheckBoxTreeItem<CurriculumNode>) child, selectedIds);
		}
	}

	private DirectoryChooser createDestinationChooser() {
		DirectoryChooser chooser = new DirectoryChooser();
		chooser.setTitle(presentation.chooserTitle);
		if (destinationParent != null) {
			File current = destinationParent.toFile();
			if (current.isDirectory()) {
				chooser.setInitialDirectory(current);
			}
		}
		return chooser;
	}

	private void queueSelectionRefresh() {
		if (selectionRefreshPending) {
			return;
		}
		selectionRefreshPending = true;
		exportButton.setDisable(true);

		// Checkbox propagation can update several ancestors and descendants.
		// Recheck grouping once, after the entire selection has settled.
		Platform.runLater(() -> {
			selectionRefreshPending = false;
			refreshGroupingModes();
			updateExportButton();
		});
	}

	private void refreshCurriculum() {
		List<? extends CurriculumNode> nodes = exportableNodes.apply(subject);
		if (nodes == null) {
			throw new IllegalStateException("Exportable curriculum provider returned null");
		}
		CheckBoxTreeItem<CurriculumNode> root = new CheckBoxTreeItem<>();
		Map<Long, CheckBoxTreeItem<CurriculumNode>> items = new LinkedHashMap<>();
		for (CurriculumNode node : nodes) {
			if (node == null) {
				throw new IllegalStateException("Exportable curriculum provider returned a null node");
			}
			if (!subject.equals(node.getSyllabusVersion().getSubject())) {
				throw new IllegalStateException("Exportable curriculum node belongs to another Subject");
			}
			if (node.getLevel() == CurriculumLevel.DESCRIPTOR) {
				throw new IllegalStateException("Descriptors are not selectable curriculum branches");
			}
			CheckBoxTreeItem<CurriculumNode> item = new CheckBoxTreeItem<>(node);
			if (items.putIfAbsent(node.getId(), item) != null) {
				throw new IllegalStateException("Duplicate exportable curriculum node: " + node.getId());
			}
			if (node.getLevel() == CurriculumLevel.UNIT) {
				root.getChildren().add(item);
			} else {
				CheckBoxTreeItem<CurriculumNode> parent = items.get(node.getParent().getId());
				if (parent == null) {
					throw new IllegalStateException("Exportable curriculum parent is missing");
				}
				parent.getChildren().add(item);
			}
		}
		root.setExpanded(true);
		curriculumTree.setRoot(root);

		// Preserve existing export behaviour: initially include all eligible
		// Units and their descendants.
		if (!root.getChildren().isEmpty()) {
			root.setSelected(true);
		}

		// Register listeners only after initial selection has propagated.
		for (CheckBoxTreeItem<CurriculumNode> item : items.values()) {
			item.selectedProperty().addListener((_, _, _) -> queueSelectionRefresh());
			item.indeterminateProperty().addListener((_, _, _) -> queueSelectionRefresh());
		}
	}

	private void refreshGroupingModes() {
		RevisionGroupingMode previous = groupingBox.getValue();
		Set<Long> selectedNodeIds = getSelectedCurriculumNodeIds();
		if (selectedNodeIds.isEmpty()) {
			groupingBox.getItems().clear();
			groupingBox.setValue(null);
			return;
		}
		boolean descriptorAvailable = descriptorGroupingAvailable.test(subject, selectedNodeIds);
		if (descriptorAvailable) {
			groupingBox.getItems().setAll(RevisionGroupingMode.DESCRIPTOR, RevisionGroupingMode.SUBTOPIC);
		} else {
			groupingBox.getItems().setAll(RevisionGroupingMode.SUBTOPIC);
		}

		// Retain the user's previous grouping whenever it remains valid.
		if (previous != null && groupingBox.getItems().contains(previous)) {
			groupingBox.setValue(previous);
		} else if (descriptorAvailable) {
			groupingBox.setValue(RevisionGroupingMode.DESCRIPTOR);
		} else {
			groupingBox.setValue(RevisionGroupingMode.SUBTOPIC);
		}
	}

	private void setDestinationParent(Path destinationParent) {
		if (destinationParent == null) {
			throw new NullPointerException("destinationParent");
		}
		Path normalized = destinationParent.toAbsolutePath().normalize();
		this.destinationParent = normalized;
		destinationField.setText(normalized.toString());
		updateExportButton();
	}

	private void updateExportButton() {
		exportButton.setDisable(selectionRefreshPending || groupingBox.getValue() == null || destinationParent == null
				|| getSelectedCurriculumNodeIds().isEmpty());
	}
}
