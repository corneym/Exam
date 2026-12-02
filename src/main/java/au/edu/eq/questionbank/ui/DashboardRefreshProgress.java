package au.edu.eq.questionbank.ui;

import java.util.Objects;

import javafx.animation.PauseTransition;
import javafx.geometry.Pos;
import javafx.scene.control.Label;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.layout.HBox;
import javafx.util.Duration;

/**
 * Provides delayed, generation-owned progress feedback for Corpus Dashboard
 * refreshes.
 *
 * This presentation does not modify operational eligibility or application-wide
 * busy state. All lifecycle operations must occur on the JavaFX application
 * thread.
 */
final class DashboardRefreshProgress extends HBox {

	private static final Duration DEFAULT_DISPLAY_DELAY = Duration.millis(180);
	private static final double INDICATOR_SIZE = 18;
	private static final double SPACING = 8;
	private long activeGeneration;
	private final PauseTransition appearanceDelay;
	private long latestGeneration;

	DashboardRefreshProgress() {
		this(DEFAULT_DISPLAY_DELAY);
	}

	DashboardRefreshProgress(Duration displayDelay) {
		super(SPACING);
		Objects.requireNonNull(displayDelay, "displayDelay");
		if (displayDelay.lessThan(Duration.ZERO) || displayDelay.isIndefinite() || displayDelay.isUnknown()) {
			throw new IllegalArgumentException("displayDelay must be finite and non-negative");
		}
		setId("corpus-dashboard-refresh-progress");
		setAlignment(Pos.CENTER_LEFT);
		setMouseTransparent(true);
		ProgressIndicator indicator = new ProgressIndicator(ProgressIndicator.INDETERMINATE_PROGRESS);
		indicator.setId("corpus-dashboard-refresh-progress-indicator");
		indicator.setMinSize(INDICATOR_SIZE, INDICATOR_SIZE);
		indicator.setPrefSize(INDICATOR_SIZE, INDICATOR_SIZE);
		indicator.setMaxSize(INDICATOR_SIZE, INDICATOR_SIZE);
		Label statusLabel = new Label("Refreshing Corpus Dashboard...");
		statusLabel.setId("corpus-dashboard-refresh-progress-label");
		getChildren().setAll(indicator, statusLabel);
		setVisible(false);
		managedProperty().bind(visibleProperty());
		appearanceDelay = new PauseTransition(displayDelay);
		appearanceDelay.setOnFinished(_ -> {
			if (activeGeneration != 0) {
				setVisible(true);
			}
		});
	}

	/**
	 * Begins progress for a newer Dashboard refresh generation.
	 *
	 * Superseding a pending refresh retains the existing display delay. Superseding
	 * a visible refresh retains its visible presentation.
	 *
	 * @param generation positive Dashboard refresh generation
	 */
	void begin(long generation) {
		if (generation <= 0) {
			throw new IllegalArgumentException("Refresh generation must be positive");
		}

		// An obsolete request cannot reacquire progress ownership.
		if (generation <= latestGeneration) {
			return;
		}
		boolean alreadyPending = activeGeneration != 0;
		latestGeneration = generation;
		activeGeneration = generation;

		// Preserve continuous feedback across overlapping refreshes.
		if (!alreadyPending) {
			appearanceDelay.playFromStart();
		}
	}

	/**
	 * Finishes progress only when the supplied generation still owns it.
	 *
	 * @param generation Dashboard refresh generation being completed
	 */
	void finish(long generation) {
		if (!owns(generation)) {
			return;
		}
		activeGeneration = 0;
		appearanceDelay.stop();
		setVisible(false);
	}

	/**
	 * Returns whether a refresh currently owns progress.
	 *
	 * @return true while refresh progress is pending or visible
	 */
	boolean isPending() {
		return activeGeneration != 0;
	}

	/**
	 * Determines whether the supplied generation owns progress.
	 *
	 * @param generation Dashboard refresh generation
	 * @return true only for the active generation
	 */
	boolean owns(long generation) {
		return generation != 0 && generation == activeGeneration;
	}
}
