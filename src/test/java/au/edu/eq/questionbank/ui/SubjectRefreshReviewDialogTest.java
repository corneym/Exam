package au.edu.eq.questionbank.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.testfx.api.FxRobot;
import org.testfx.framework.junit5.ApplicationExtension;
import org.testfx.framework.junit5.Start;
import org.testfx.util.WaitForAsyncUtils;

import javafx.scene.Scene;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Label;
import javafx.scene.control.TableColumn;
import javafx.scene.control.TableView;
import javafx.scene.control.TextArea;
import javafx.scene.control.TitledPane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;

@Tag("ui")
@ExtendWith(ApplicationExtension.class)
class SubjectRefreshReviewDialogTest {

	private SubjectRefreshReviewDialog dialog;

	@AfterEach
	void closeDialog(FxRobot robot) {
		if (dialog != null) {
			robot.interact(dialog::close);
		}
	}

	@Test
	void reviewDisplaysCountsDetailsAndApprovalControls(FxRobot robot) throws Exception {
		TableView<SubjectRefreshReviewModel.Summary> summary = robot.lookup("#subject-refresh-summary")
				.queryTableView();
		TextArea details = robot.lookup("#subject-snapshot-refresh-comparison").queryAs(TextArea.class);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> WaitForAsyncUtils
				.asyncFx(() -> summary.getHeight() >= summary.getMinHeight() && details.getHeight() >= 100).get());
		robot.interact(() -> {
			assertEquals(List.of("Content", "Added", "Corrected", "Removed", "Revision only"),
					summary.getColumns().stream().map(TableColumn::getText).toList());
			var questions = summary.getItems().stream().filter(row -> "Questions".equals(row.category())).findFirst()
					.orElseThrow();

			// Verify the values supplied to the displayed table cells.
			assertEquals(List.of("Questions", "1", "1", "1", "0"), summary.getColumns().stream()
					.map(column -> column.getCellObservableValue(questions).getValue()).toList());
			assertFalse(summary.isEditable());
			assertFalse(details.isEditable());
			assertTrue(details.getText().contains("QCAA 2025 — External Assessment / Paper 1"));
			assertTrue(details.getText().contains("Added: Question 12"));
			assertTrue(details.getText().contains("Removed: Question 8"));
			assertTrue(details.getText().contains("Marks: 2 → 5"));
			assertEquals(Priority.NEVER, VBox.getVgrow(summary));
			assertEquals(Priority.ALWAYS, VBox.getVgrow(details));
			var pane = dialog.getDialogPane();
			Label notice = (Label) pane.lookup("#subject-refresh-notice");
			assertTrue(notice.isVisible());
			assertTrue(notice.getText().contains("verified full backup"));
			TitledPane technical = (TitledPane) pane.lookup("#subject-refresh-technical-details");
			assertFalse(technical.isExpanded());
			assertEquals(List.of(SubjectRefreshReviewDialog.APPROVE, ButtonType.CANCEL), pane.getButtonTypes());
			assertFalse(pane.lookupButton(SubjectRefreshReviewDialog.APPROVE).isDisabled());
			((ButtonBase) pane.lookupButton(ButtonType.CANCEL)).fire();
			assertFalse(dialog.isShowing());
			assertEquals(ButtonType.CANCEL, dialog.getResult());
		});
	}

	@Start
	void start(Stage stage) {
		stage.setScene(new Scene(new StackPane(), 900, 700));
		stage.show();
		dialog = new SubjectRefreshReviewDialog(stage, SubjectRefreshReviewModelTest.sampleReview());
		dialog.show();
	}
}
