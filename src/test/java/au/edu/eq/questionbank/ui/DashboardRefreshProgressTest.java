package au.edu.eq.questionbank.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.testfx.api.FxRobot;
import org.testfx.framework.junit5.ApplicationExtension;
import org.testfx.framework.junit5.Start;
import org.testfx.util.WaitForAsyncUtils;

import javafx.animation.PauseTransition;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.layout.VBox;
import javafx.stage.Stage;
import javafx.util.Duration;

@Tag("ui")
@ExtendWith(ApplicationExtension.class)
class DashboardRefreshProgressTest {

	private Button operationalButton;
	private DashboardRefreshProgress progress;

	@Test
	void fastRefreshDoesNotFlash(FxRobot robot) throws Exception {
		AtomicInteger visibleTransitions = new AtomicInteger();
		CountDownLatch verificationDelay = new CountDownLatch(1);
		robot.interact(() -> {
			progress.visibleProperty().addListener((_, _, visible) -> {
				if (visible) {
					visibleTransitions.incrementAndGet();
				}
			});
			progress.begin(1);
			assertTrue(progress.isPending());
			assertTrue(progress.owns(1));
			assertFalse(progress.isVisible());
			progress.finish(1);
			assertFalse(progress.isPending());
			assertFalse(progress.isVisible());
			assertFalse(progress.isManaged());

			// Wait beyond the original appearance delay without blocking
			// the JavaFX application thread.
			PauseTransition verification = new PauseTransition(Duration.millis(350));
			verification.setOnFinished(_ -> verificationDelay.countDown());
			verification.play();
		});
		assertTrue(verificationDelay.await(10, TimeUnit.SECONDS));
		robot.interact(() -> {
			assertEquals(0, visibleTransitions.get());
			assertFalse(progress.isPending());
			assertFalse(progress.isVisible());
			assertFalse(progress.isManaged());
		});
	}

	@Test
	void invalidGenerationIsRejected(FxRobot robot) {
		robot.interact(() -> {
			assertThrows(IllegalArgumentException.class, () -> progress.begin(0));
			assertThrows(IllegalArgumentException.class, () -> progress.begin(-1));
			assertFalse(progress.isPending());
			assertFalse(progress.isVisible());
		});
	}

	@Test
	void obsoleteGenerationCannotRestartCompletedProgress(FxRobot robot) {
		robot.interact(() -> {
			progress.begin(2);
			progress.finish(2);
			progress.begin(1);
			progress.begin(2);
			assertFalse(progress.isPending());
			assertFalse(progress.isVisible());
			assertFalse(progress.owns(1));
			assertFalse(progress.owns(2));
			progress.begin(3);
			assertTrue(progress.isPending());
			assertTrue(progress.owns(3));
			progress.finish(3);
			assertFalse(progress.isPending());
		});
	}

	@Test
	void pendingRefreshDisplaysProgressAndClearsOnCompletion(FxRobot robot) throws Exception {
		robot.interact(() -> {
			progress.begin(1);
			assertTrue(progress.isPending());
			assertTrue(progress.owns(1));
			assertFalse(progress.isVisible());
			assertFalse(progress.isManaged());
		});
		awaitVisible();
		robot.interact(() -> {
			assertTrue(progress.isPending());
			assertTrue(progress.isManaged());
			progress.finish(1);
			assertFalse(progress.isPending());
			assertFalse(progress.isVisible());
			assertFalse(progress.isManaged());
			assertFalse(progress.owns(1));
		});
	}

	@Test
	void progressDoesNotDetermineOperationalEligibility(FxRobot robot) throws Exception {
		robot.interact(() -> {
			operationalButton.setDisable(true);
			progress.begin(1);
		});
		awaitVisible();
		robot.interact(() -> {
			assertTrue(operationalButton.isDisabled());
			progress.finish(1);

			// Progress completion cannot grant operational authority.
			assertTrue(operationalButton.isDisabled());
			assertFalse(progress.isVisible());
			operationalButton.setDisable(false);
			progress.begin(2);

			// The progress component is not an application-wide
			// interaction shield.
			assertFalse(operationalButton.isDisabled());
			progress.finish(2);
			assertFalse(operationalButton.isDisabled());
		});
	}

	@Start
	void start(Stage stage) {
		progress = new DashboardRefreshProgress();
		operationalButton = new Button("Operational action");
		VBox root = new VBox(progress, operationalButton);
		stage.setScene(new Scene(root, 600, 300));
		stage.show();
	}

	@Test
	void supersededPendingRefreshCannotClearNewerProgress(FxRobot robot) throws Exception {
		robot.interact(() -> {
			progress.begin(1);
			progress.begin(2);
			progress.finish(1);
			assertTrue(progress.isPending());
			assertTrue(progress.owns(2));
			assertFalse(progress.owns(1));
			assertFalse(progress.isVisible());
		});
		awaitVisible();
		robot.interact(() -> {
			assertTrue(progress.owns(2));
			progress.finish(2);
			assertFalse(progress.isPending());
			assertFalse(progress.isVisible());

			// Repeated completion is harmless.
			progress.finish(2);
			progress.finish(1);
			assertFalse(progress.isPending());
			assertFalse(progress.isVisible());
		});
	}

	@Test
	void visibleProgressRemainsVisibleAcrossSupersession(FxRobot robot) throws Exception {
		robot.interact(() -> progress.begin(1));
		awaitVisible();
		robot.interact(() -> {
			progress.begin(2);
			assertTrue(progress.isVisible());
			assertTrue(progress.owns(2));

			// A late completion must not hide its successor.
			progress.finish(1);
			assertTrue(progress.isVisible());
			assertTrue(progress.owns(2));
			progress.finish(2);
			assertFalse(progress.isVisible());
			assertFalse(progress.isPending());
			assertFalse(progress.isManaged());
		});
	}

	private void awaitVisible() throws Exception {
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> WaitForAsyncUtils.asyncFx(() -> progress.isVisible()).get());
	}
}
