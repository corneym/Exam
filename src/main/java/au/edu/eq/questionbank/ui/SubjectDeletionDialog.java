package au.edu.eq.questionbank.ui;

import java.nio.file.Path;
import java.util.List;
import java.util.function.Consumer;

import au.edu.eq.questionbank.service.workpackage.SubjectDeletionService;
import javafx.concurrent.Task;
import javafx.scene.control.Alert;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ProgressIndicator;
import javafx.stage.Window;
import javafx.stage.FileChooser;

/** Confirmation and non-cancellable execution of a whole-Subject deletion. */
final class SubjectDeletionDialog {

	private SubjectDeletionDialog() {
	}

	static void show(Window owner, SubjectDeletionService service, SubjectDeletionService.Selection selection,
			Consumer<SubjectDeletionService.Result> completed, Runnable finished) {
		Path originalSnapshot = null;
		if (selection.requiresOriginalSnapshot()) {
			Alert legacy = new Alert(Alert.AlertType.INFORMATION,
					"This imported Subject predates recorded snapshot freshness evidence. Before deletion, select the exact last accepted .examwork archive. Its checksum must match the stored import history. If that archive is unavailable, deletion is blocked so the Subject cannot lose its safe reinstallation path.",
					ButtonType.OK, ButtonType.CANCEL);
			legacy.initOwner(owner);
			legacy.setTitle("Original Snapshot Required");
			legacy.getDialogPane().setId("subject-deletion-original-required");
			legacy.setHeaderText(selection.name());
			if (legacy.showAndWait().orElse(ButtonType.CANCEL) != ButtonType.OK) {
				finished.run();
				return;
			}
			FileChooser chooser = new FileChooser();
			chooser.setTitle("Select the exact last accepted Subject snapshot");
			chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Subject snapshots", "*.examwork"));
			var file = chooser.showOpenDialog(owner);
			if (file == null) {
				finished.run();
				return;
			}
			originalSnapshot = file.toPath();
		}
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
		Path acceptedArchive = originalSnapshot;
		Task<SubjectDeletionService.Result> task = new ApplicationBackgroundTask<>(
				() -> service.delete(selection, acceptedArchive));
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
						? "\n\nFile cleanup is pending. Restart to retry and see recovery details. Unrelated Subjects remain usable; reinstallation waits for cleanup. Changed files are preserved."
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

	static void showPendingCleanup(Window owner, List<SubjectDeletionService.PendingCleanup> pending) {
		if (pending.isEmpty())
			return;
		StringBuilder details = new StringBuilder(
				"Unrelated Subjects remain usable. Reinstallation of a deleted Subject waits for its cleanup. Surviving Exams remain available.\n\n");
		for (var item : pending) {
			details.append(item.subjectName()).append("\nOperation: ").append(item.operationId()).append("\nBackup: ")
					.append(item.backupPath()).append("\n").append(item.problem()).append("\n\n");
		}
		details.append(
				"Keep changed files safe. For an unreferenced changed file, move it outside the application data root or restore its original bytes from the backup, then restart to retry. Do not move files used by another Subject or a surviving Exam; investigate ownership conflicts first. Full backup restore replaces the whole installation.");
		Alert warning = new Alert(Alert.AlertType.WARNING, details.toString(), ButtonType.OK);
		warning.initOwner(owner);
		warning.setTitle("Managed Cleanup Pending");
		warning.getDialogPane().setId("subject-cleanup-pending");
		warning.setHeaderText("Some deleted Subject or Exam files were preserved for recovery.");
		warning.show();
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
