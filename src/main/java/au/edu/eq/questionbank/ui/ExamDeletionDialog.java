package au.edu.eq.questionbank.ui;

import java.util.function.Consumer;

import au.edu.eq.questionbank.service.workpackage.ExamDeletionService;
import javafx.concurrent.Task;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ProgressIndicator;
import javafx.stage.Window;

/**
 * Explicit confirmation followed by non-cancellable, verified Exam deletion.
 */
final class ExamDeletionDialog {

	private ExamDeletionDialog() {
	}

	static void show(Window owner, ExamDeletionService service, ExamDeletionService.Selection selection,
			Runnable releaseViewer, Consumer<ExamDeletionService.Result> completed, Runnable finished) {
		String identity = selection.subjectName() + " — " + selection.providerName() + " " + selection.year() + " — "
				+ selection.examName();
		if (!confirm(owner, identity)) {
			finished.run();
			return;
		}
		try {

			// Windows may refuse to remove PDFs retained by the viewer. Release them
			// only after confirmation, before the background deletion starts.
			releaseViewer.run();
		} catch (RuntimeException failure) {
			finished.run();
			showFailure(owner, "Exam deletion could not start.", failure);
			return;
		}
		startDeletion(owner, service, selection, identity, completed, finished);
	}

	private static boolean confirm(Window owner, String identity) {
		ButtonType delete = new ButtonType("Delete Exam", ButtonBar.ButtonData.OK_DONE);
		Alert confirmation = new Alert(Alert.AlertType.CONFIRMATION, "", delete, ButtonType.CANCEL);
		confirmation.initOwner(owner);
		confirmation.setTitle("Delete Exam");
		confirmation.getDialogPane().setId("delete-exam-confirmation");
		confirmation.setHeaderText("Delete " + identity + "?");
		confirmation.setContentText("A verified full backup will be created first. All associated captured work, "
				+ "Booklets, Questions, Answers, Shared Context, classifications, review state and exclusively owned "
				+ "managed files will be permanently removed.\n\nThe Subject, curriculum, other Exams and shared files "
				+ "will be preserved. Portable identities will be permanently retired. Recreating the Exam creates new identities."
				+ "\n\nDeletion cannot be cancelled once started.");
		((Button) confirmation.getDialogPane().lookupButton(delete)).setDefaultButton(false);
		((Button) confirmation.getDialogPane().lookupButton(ButtonType.CANCEL)).setDefaultButton(true);
		return confirmation.showAndWait().orElse(ButtonType.CANCEL) == delete;
	}

	private static Alert progress(Window owner, String identity) {
		Alert progress = new Alert(Alert.AlertType.INFORMATION,
				"Creating and verifying a full backup, then removing Exam data.", ButtonType.CANCEL);
		progress.initOwner(owner);
		progress.setTitle("Deleting Exam");
		progress.setHeaderText(identity);
		progress.getDialogPane().setGraphic(new ProgressIndicator());
		progress.getDialogPane().lookupButton(ButtonType.CANCEL).setDisable(true);
		progress.setOnCloseRequest(event -> event.consume());
		return progress;
	}

	private static void startDeletion(Window owner, ExamDeletionService service,
			ExamDeletionService.Selection selection, String identity, Consumer<ExamDeletionService.Result> completed,
			Runnable finished) {
		Task<ExamDeletionService.Result> task = new ApplicationBackgroundTask<>(() -> service.delete(selection));
		Alert progress = progress(owner, identity);
		task.setOnSucceeded(_ -> {
			progress.setOnCloseRequest(null);
			progress.close();
			finished.run();
			var result = task.getValue();
			try {
				completed.accept(result);
				showSuccess(owner, identity, result);
			} catch (RuntimeException failure) {
				showFailure(owner, "Exam deleted; restart to refresh the display.", failure);
			}
		});
		task.setOnFailed(_ -> {
			progress.setOnCloseRequest(null);
			progress.close();
			finished.run();
			showFailure(owner, "The Exam could not be deleted.", task.getException());
		});
		Thread worker = new Thread(task, "exam-deletion");
		worker.setDaemon(true);
		progress.show();
		try {
			worker.start();
		} catch (RuntimeException failure) {
			progress.setOnCloseRequest(null);
			progress.close();
			finished.run();
			showFailure(owner, "Exam deletion could not start.", failure);
		}
	}

	private static void showSuccess(Window owner, String identity, ExamDeletionService.Result result) {
		Alert success = new Alert(Alert.AlertType.INFORMATION);
		success.initOwner(owner);
		success.setTitle("Exam Deleted");
		success.getDialogPane().setId("exam-deleted");
		success.setHeaderText(identity + " was deleted.");
		success.setContentText("Full backup:\n" + result.backupPath() + (result.cleanupPending()
				? "\n\nFile cleanup is pending. Restart to retry and see recovery details. Changed or reused files are preserved."
				: ""));
		success.show();
	}

	private static void showFailure(Window owner, String heading, Throwable failure) {
		Alert alert = new Alert(Alert.AlertType.ERROR);
		alert.initOwner(owner);
		alert.setTitle("Exam Deletion");
		alert.setHeaderText(heading);
		alert.setContentText(failure.getMessage());
		alert.show();
	}
}
