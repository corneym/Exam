package au.edu.eq.questionbank.ui;

import java.util.function.Consumer;

import au.edu.eq.questionbank.service.workpackage.SubjectDeletionService;
import javafx.concurrent.Task;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ProgressIndicator;
import javafx.stage.Window;

/** Confirmation and non-cancellable execution of a whole-Subject deletion. */
final class SubjectDeletionDialog {

	private SubjectDeletionDialog() {
	}

	static void show(Window owner, SubjectDeletionService service, SubjectDeletionService.Selection selection,
			Consumer<SubjectDeletionService.Result> completed, Runnable finished) {
		ButtonType delete = new ButtonType("Delete Subject", ButtonBar.ButtonData.OK_DONE);
		Alert confirmation = new Alert(Alert.AlertType.CONFIRMATION, "", delete, ButtonType.CANCEL);
		confirmation.initOwner(owner);
		confirmation.setTitle("Delete Subject");
		confirmation.getDialogPane().setId("delete-subject-confirmation");
		confirmation.setHeaderText("Delete " + selection.name() + "?");
		confirmation.setContentText((selection.originInstallationId() == null
				? "Locally authoritative Subject. Its identities will be permanently retired."
				: "Imported read-only Subject. Only this local copy will be removed. The originating installation is unaffected. A newly exported authoritative snapshot can reinstall it.")
				+ "\n\nA verified full backup will be created first. Exams, Questions, Answers, curriculum, drafts and exclusively owned managed files will be removed. Finalised mock examinations and historical usage, assignment and exchange evidence will be preserved; reservations will be released."
				+ "\n\nDeletion cannot be cancelled once started.");
		if (confirmation.showAndWait().orElse(ButtonType.CANCEL) != delete) {
			finished.run();
			return;
		}
		Task<SubjectDeletionService.Result> task = new ApplicationBackgroundTask<>(() -> service.delete(selection));
		Alert progress = new Alert(Alert.AlertType.INFORMATION,
				"Creating and verifying a full backup, then removing Subject data.", ButtonType.CANCEL);
		progress.initOwner(owner);
		progress.setTitle("Deleting Subject");
		progress.setHeaderText(selection.name());
		progress.getDialogPane().setGraphic(new ProgressIndicator());
		progress.getDialogPane().lookupButton(ButtonType.CANCEL).setDisable(true);
		progress.setOnCloseRequest(event -> event.consume());
		task.setOnSucceeded(_ -> {
			progress.setOnCloseRequest(null);
			progress.close();
			finished.run();
			var result = task.getValue();
			try {
				completed.accept(result);
				Alert success = new Alert(Alert.AlertType.INFORMATION);
				success.initOwner(owner);
				success.setTitle("Subject Deleted");
				success.getDialogPane().setId("subject-deleted");
				success.setHeaderText(selection.name() + " was deleted.");
				success.setContentText("Full backup:\n" + result.backupPath() + (result.cleanupPending()
						? "\n\nFile cleanup is pending. Restart the application to retry cleanup before importing a replacement snapshot."
						: ""));
				success.show();
			} catch (RuntimeException failure) {
				showFailure(owner, "Subject deleted; restart to refresh the display.", failure);
			}
		});
		task.setOnFailed(_ -> {
			progress.setOnCloseRequest(null);
			progress.close();
			finished.run();
			showFailure(owner, "The Subject could not be deleted.", task.getException());
		});
		Thread worker = new Thread(task, "subject-deletion");
		worker.setDaemon(true);
		progress.show();
		try {
			worker.start();
		} catch (RuntimeException failure) {
			progress.setOnCloseRequest(null);
			progress.close();
			finished.run();
			showFailure(owner, "Subject deletion could not start.", failure);
		}
	}

	private static void showFailure(Window owner, String heading, Throwable failure) {
		Alert alert = new Alert(Alert.AlertType.ERROR);
		alert.initOwner(owner);
		alert.setTitle("Subject Deletion");
		alert.setHeaderText(heading);
		alert.setContentText(failure.getMessage());
		alert.show();
	}
}
