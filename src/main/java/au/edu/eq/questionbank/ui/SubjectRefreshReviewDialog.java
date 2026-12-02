package au.edu.eq.questionbank.ui;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

import au.edu.eq.questionbank.service.workpackage.SubjectRefreshPlan;
import au.edu.eq.questionbank.service.workpackage.SubjectSnapshotIntakePreview;
import au.edu.eq.questionbank.ui.SubjectRefreshReviewModel.Summary;
import javafx.beans.property.ReadOnlyStringWrapper;
import javafx.collections.FXCollections;
import javafx.geometry.Insets;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TitledPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Window;

/**
 * Presents a human-readable authoritative Subject refresh comparison.
 *
 * The dialog permits approval or cancellation but does not itself approve,
 * publish or modify Subject content.
 */
final class SubjectRefreshReviewDialog extends Dialog<ButtonType> {

	static final ButtonType APPROVE = new ButtonType("Approve Subject Refresh", ButtonBar.ButtonData.OK_DONE);

	/**
	 * Constructs the read-only review of an exact Subject refresh plan.
	 *
	 * @param owner  parent window
	 * @param review immutable comparison and asset ownership evidence
	 */
	SubjectRefreshReviewDialog(Window owner, SubjectSnapshotIntakePreview.RefreshReview review) {
		initOwner(Objects.requireNonNull(owner, "owner"));
		initModality(Modality.WINDOW_MODAL);
		Objects.requireNonNull(review, "review");
		SubjectRefreshPlan plan = review.plan();
		var evidence = plan.evidence();
		var preview = SubjectRefreshReviewModel.build(review);
		setTitle("Refresh Subject Snapshot");
		setHeaderText("Refresh " + evidence.incoming().fingerprint().subjectName());
		getDialogPane().setId("subject-snapshot-refresh-confirmation");
		Label authority = wrappedLabel("""
				Eligible newer snapshot from the established originating authority.
				Latest accepted snapshot: %s
				Incoming snapshot: %s
				The originating installation remains authoritative.
				The destination Subject will remain read-only.
				""".formatted(evidence.accepted().createdAt(), evidence.incoming().createdAt()).strip());
		authority.setId("subject-refresh-authority");
		Label summaryHeading = new Label("Change summary");
		summaryHeading.setStyle("-fx-font-weight: bold;");
		TableView<Summary> summaries = new TableView<>(FXCollections.observableArrayList(preview.summaries()));
		summaries.setId("subject-refresh-summary");
		summaries.setEditable(false);
		summaries.setColumnResizePolicy(TableView.CONSTRAINED_RESIZE_POLICY_FLEX_LAST_COLUMN);
		List<TableColumn<Summary, ?>> columns = new ArrayList<>();
		columns.add(textColumn("Content", Summary::category, 200));
		columns.add(textColumn("Added", row -> Long.toString(row.added()), 100));
		columns.add(textColumn("Corrected", row -> Long.toString(row.corrected()), 100));

		// Show removals only when the reviewed comparison contains them.
		if (preview.hasRemovals()) {
			columns.add(textColumn("Removed", row -> Long.toString(row.removed()), 100));
		}
		if (preview.hasRevisionOnlyChanges()) {
			columns.add(textColumn("Revision only", row -> Long.toString(row.revisionOnly()), 120));
		}
		summaries.getColumns().setAll(columns);
		summaries.setFixedCellSize(26);
		double summaryHeight = 36 + preview.summaries().size() * summaries.getFixedCellSize();
		summaries.setMinHeight(summaryHeight);
		summaries.setPrefHeight(summaryHeight);
		summaries.setMaxHeight(summaryHeight);
		VBox.setVgrow(summaries, Priority.NEVER);
		Label countExplanation = wrappedLabel(
				"Counts represent individual records and assets, not the number of affected Questions.");
		Label detailHeading = new Label("Detailed changes");
		detailHeading.setStyle("-fx-font-weight: bold;");
		TextArea comparison = new TextArea(preview.detailText());
		comparison.setId("subject-snapshot-refresh-comparison");
		comparison.setEditable(false);
		comparison.setWrapText(true);
		comparison.setMinHeight(100);
		comparison.setPrefHeight(220);
		comparison.setMaxHeight(Double.MAX_VALUE);
		comparison.positionCaret(0);
		TitledPane technical = technicalDetails(plan);
		Label notice = wrappedLabel("""
				Approval applies to this complete reviewed comparison.
				A verified full backup will be created automatically before publication.
				The archive, authority and destination will be revalidated before applying changes.
				Cancelling now will not change the database, publish assets or create a backup.
				Subject names cannot change during refresh. Unrelated Subjects remain protected.
				""".strip());
		notice.setId("subject-refresh-notice");
		VBox content = new VBox(8, authority, summaryHeading, summaries, countExplanation, detailHeading, comparison,
				technical, notice);
		content.setPadding(new Insets(12));
		VBox.setVgrow(comparison, Priority.ALWAYS);
		getDialogPane().setContent(content);
		getDialogPane().getButtonTypes().setAll(APPROVE, ButtonType.CANCEL);
		getDialogPane().setPrefWidth(900);
		getDialogPane().setPrefHeight(Math.max(680, 480 + summaryHeight));
		setResizable(true);
		setResultConverter(button -> button);
	}

	private static TitledPane technicalDetails(SubjectRefreshPlan plan) {
		var evidence = plan.evidence();
		var authority = evidence.authority();
		TextArea information = new TextArea("""
				Originating installation: %s
				Originating Subject identity: %s
				Accepted package: %s
				Incoming package: %s
				"""
				.formatted(authority.originInstallationId(), authority.originSubjectPortableId(),
						evidence.accepted().fingerprint().packageId(), evidence.incoming().fingerprint().packageId())
				.strip());
		information.setEditable(false);
		information.setWrapText(true);
		information.setPrefRowCount(4);
		TitledPane technical = new TitledPane("Technical authority details", information);
		technical.setId("subject-refresh-technical-details");
		technical.setExpanded(false);
		technical.setAnimated(false);
		return technical;
	}

	private static TableColumn<Summary, String> textColumn(String title, Function<Summary, String> value, int width) {
		TableColumn<Summary, String> column = new TableColumn<>(title);
		column.setCellValueFactory(cell -> new ReadOnlyStringWrapper(value.apply(cell.getValue())));
		column.setPrefWidth(width);
		column.setSortable(false);
		column.setReorderable(false);
		return column;
	}

	private static Label wrappedLabel(String text) {
		Label label = new Label(text);
		label.setWrapText(true);
		label.setMaxWidth(Double.MAX_VALUE);
		label.setMinHeight(Region.USE_PREF_SIZE);
		return label;
	}
}
