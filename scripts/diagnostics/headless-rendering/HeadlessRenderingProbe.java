import javafx.animation.AnimationTimer;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.scene.Scene;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ListCell;
import javafx.scene.layout.VBox;
import javafx.stage.Screen;
import javafx.stage.Stage;
import javafx.stage.Window;

/** Plain JavaFX reproducer for Exam issue 399; no Exam or TestFX classes. */
public final class HeadlessRenderingProbe extends Application {

	private ComboBox<String> box;
	private int frame;
	private String scenario;
	private Stage stage;
	private VBox root;
	private int steps;
	private int settledPulses;
	private long operationStarted;
	private double expectedWidth = 720;
	private double expectedX = 100;
	private double expectedY = 100;

	/** Creates the JavaFX launcher instance. */
	public HeadlessRenderingProbe() {
	}

	/**
	 * Launches one independent diagnostic process.
	 * @param args R01 to R07; optional number of layout steps (default 20)
	 */
	public static void main(String[] args) {
		launch(args);
	}

	/**
	 * Builds the ordinary stage and schedules rendering opportunities.
	 * @param primaryStage the diagnostic stage
	 */
	@Override
	public void start(Stage primaryStage) {
		scenario = getParameters().getRaw().getFirst();
		if (!scenario.matches("R0[1-7]")) {
			throw new IllegalArgumentException("Expected R01 to R07");
		}
		steps = getParameters().getRaw().size() > 1
				? Integer.parseInt(getParameters().getRaw().get(1)) : 20;
		if (steps < 1) {
			throw new IllegalArgumentException("Step count must be positive");
		}
		stage = primaryStage;
		root = new VBox();
		root.setStyle("-fx-background-color: #208040;");
		if (scenario.equals("R04") || scenario.equals("R05") || scenario.equals("R07")) {
			box = new ComboBox<>();
			for (int i = 0; i < 35; i++) {
				box.getItems().add(i + " " + "Ordinary JavaFX popup content. ".repeat(20));
			}
			box.setMaxWidth(Double.MAX_VALUE);
			if (scenario.equals("R07")) {
				box.setCellFactory(view -> new WrappingCell());
			}
			root.getChildren().add(box);
		}
		stage.setScene(new Scene(root, 720, 500));
		stage.setX(100);
		stage.setY(100);
		stage.show();
		System.out.printf("ENV java=%s javafx=%s platform=%s screen=%s scenario=%s%n",
				System.getProperty("java.runtime.version"), System.getProperty("javafx.runtime.version"),
				System.getProperty("glass.platform"), Screen.getPrimary().getBounds(), scenario);
		operationStarted = System.nanoTime();
		new ProbePulseTimer(this).start();
	}

	boolean advance(long now) {
		if (now - operationStarted > 10_000_000_000L) {
			System.err.println("PROBE_ERROR layout did not settle at step " + frame);
			Platform.exit();
			return false;
		}
		boolean settled = Math.abs(stage.getWidth() - expectedWidth) < 1
				&& Math.abs(root.getWidth() - expectedWidth) < 1
				&& Math.abs(stage.getX() - expectedX) < 1
				&& Math.abs(stage.getY() - expectedY) < 1
				&& !root.isNeedsLayout();
		settledPulses = settled ? settledPulses + 1 : 0;
		if (settledPulses < 2) {
			return true;
		}
		if (frame == steps) {
			System.out.println("PROBE_COMPLETE steps=" + frame);
			Platform.exit();
			return false;
		}
		step();
		settledPulses = 0;
		operationStarted = now;
		return true;
	}

	private void step() {
		for (Window window : Window.getWindows()) {
			System.out.printf("FRAME %d %s x=%.0f y=%.0f w=%.0f h=%.0f%n", frame,
					window.getClass().getSimpleName(), window.getX(), window.getY(),
					window.getWidth(), window.getHeight());
		}
		frame++;
		if ((scenario.equals("R02") && frame <= 2) || scenario.equals("R03") || scenario.equals("R05")) {
			expectedWidth = frame % 2 == 1 ? 360 : 720;
			stage.setWidth(expectedWidth);
		}
		if (box != null) {
			if (frame % 2 == 1) {
				box.show();
			} else {
				box.hide();
			}
		}
		if (scenario.equals("R06") && frame == 1) {
			expectedX = Screen.getPrimary().getBounds().getMaxX() - 150;
			expectedY = Screen.getPrimary().getBounds().getMaxY() - 150;
			stage.setX(expectedX);
			stage.setY(expectedY);
		}
		// Force fresh pixels even when dimensions stay constant. Observed layout
		// and pulse progression do not establish that pixel upload has completed.
		root.setStyle(frame % 2 == 0 ? "-fx-background-color: #208040;" : "-fx-background-color: #204080;");
	}
}

/** Advances only after observed dimensions and layout settle across pulses. */
final class ProbePulseTimer extends AnimationTimer {

	private final HeadlessRenderingProbe probe;

	ProbePulseTimer(HeadlessRenderingProbe probe) {
		this.probe = probe;
	}

	@Override
	public void handle(long now) {
		if (!probe.advance(now)) {
			stop();
		}
	}
}

/** Standard wrapping popup cell, independent of the application's custom skin. */
final class WrappingCell extends ListCell<String> {

	WrappingCell() {
		setWrapText(true);
		setPrefWidth(340);
	}

	@Override
	protected void updateItem(String item, boolean empty) {
		super.updateItem(item, empty);
		setText(empty ? null : item);
	}
}
