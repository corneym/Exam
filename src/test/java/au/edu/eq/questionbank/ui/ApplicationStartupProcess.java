package au.edu.eq.questionbank.ui;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.Method;
import java.util.List;

import au.edu.eq.questionbank.ApplicationConfig;
import au.edu.eq.questionbank.ApplicationDataLock;
import au.edu.eq.questionbank.ApplicationPaths;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.collections.ListChangeListener;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.DialogPane;
import javafx.stage.Stage;
import javafx.stage.Window;

/**
 * Separate-process fixture exercising the real application start/stop methods.
 */
public final class ApplicationStartupProcess {

	private ApplicationStartupProcess() {
	}

	/** Starts the fixture's JavaFX lifecycle. */
	public static void main(String[] args) {
		Application.launch(ObservedApplication.class, args);
	}

	/**
	 * Observes production startup without replacing its configuration or locking.
	 */
	public static final class ObservedApplication extends QuestionBankApplication {

		/** Creates the JavaFX fixture. */
		public ObservedApplication() {
		}

		@Override
		public void start(Stage stage) throws Exception {
			Window.getWindows().addListener((ListChangeListener<Window>) change -> {
				while (change.next()) {
					for (Window window : List.copyOf(change.getAddedSubList())) {
						Platform.runLater(() -> acknowledgeDialog(window));
					}
				}
			});
			super.start(stage);
			if (!stage.isShowing()) {
				System.out.println("NOT_STARTED");
				try (var owner = ApplicationDataLock
						.tryAcquire(ApplicationConfig.load(ApplicationPaths.propertiesFile()).dataRoot())) {
					System.out.println("FAILED_START_LOCK_RELEASED: " + (owner != null));
				} catch (IOException inaccessible) {
					System.out.println("LOCK_ACCESS_FAILED: " + inaccessible.getMessage());
				}
				return;
			}
			System.out.println("STARTED");
			Thread commands = new Thread(() -> {
				try {
					String command = new BufferedReader(new InputStreamReader(System.in)).readLine();
					Platform.runLater(() -> {
						if ("restart".equals(command)) {
							try {
								Method restart = QuestionBankApplication.class
										.getDeclaredMethod("restartApplicationAfterShutdown");
								restart.setAccessible(true);
								restart.invoke(this);
							} catch (ReflectiveOperationException failure) {
								throw new AssertionError(failure);
							}
						} else {
							Platform.exit();
						}
					});
				} catch (Exception failure) {
					throw new AssertionError(failure);
				}
			}, "startup-test-command");
			commands.setDaemon(true);
			commands.start();
		}

		@Override
		public void stop() throws Exception {
			super.stop();
			System.out.println("STOPPED");
		}

		private void acknowledgeDialog(Window window) {
			if (window.getScene() == null || !(window.getScene().lookup(".dialog-pane") instanceof DialogPane pane)) {
				return;
			}
			System.out.println("DIALOG: " + ((Stage) window).getTitle() + " | " + pane.getContentText());
			if ("Restart Unavailable".equals(((Stage) window).getTitle())) {
				try (var owner = ApplicationDataLock
						.tryAcquire(ApplicationConfig.load(ApplicationPaths.propertiesFile()).dataRoot())) {
					System.out.println("RESTART_LOCK_RELEASED: " + (owner != null));
				} catch (Exception failure) {
					throw new AssertionError(failure);
				}
			}
			((Button) pane.lookupButton(ButtonType.OK)).fire();
		}
	}
}
