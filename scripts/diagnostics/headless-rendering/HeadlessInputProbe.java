import javafx.animation.KeyFrame;
import javafx.animation.Timeline;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.geometry.Point2D;
import javafx.scene.Scene;
import javafx.scene.control.TextField;
import javafx.scene.input.ClipboardContent;
import javafx.scene.input.KeyCode;
import javafx.scene.input.MouseButton;
import javafx.scene.input.TransferMode;
import javafx.scene.layout.Pane;
import javafx.scene.paint.Color;
import javafx.scene.robot.Robot;
import javafx.scene.shape.Rectangle;
import javafx.stage.Stage;
import javafx.util.Duration;

/** Exercises real Glass keyboard, pointer, screen pixels and drag/drop delivery. */
public final class HeadlessInputProbe extends Application {

	private static int failures;
	private boolean dragDetected;
	private int drags;
	private boolean dropped;
	private int phase;

	/** Creates a diagnostic application. */
	public HeadlessInputProbe() {
	}

	/**
	 * Runs one fresh process and reports missing input delivery through its exit code.
	 * @param args unused
	 */
	public static void main(String[] args) {
		launch(args);
		if (failures != 0) {
			System.exit(1);
		}
	}

	/**
	 * Displays three independent input targets within the virtual screen.
	 * @param stage diagnostic stage
	 */
	@Override
	public void start(Stage stage) {
		TextField field = new TextField();
		field.resizeRelocate(20, 20, 200, 30);
		Rectangle drag = new Rectangle(20, 100, 120, 80);
		drag.setFill(Color.GREEN);
		drag.setOnMouseDragged(event -> drags++);
		Rectangle source = new Rectangle(20, 240, 120, 80);
		source.setFill(Color.ORANGE);
		Rectangle target = new Rectangle(300, 240, 120, 80);
		target.setFill(Color.DODGERBLUE);
		configureDragDrop(source, target);
		Pane root = new Pane(field, drag, source, target);
		stage.setScene(new Scene(root, 720, 500));
		stage.setX(100);
		stage.setY(100);
		stage.show();
		Robot robot = new Robot();
		System.out.printf("INPUT_ENV java=%s javafx=%s platform=%s%n", System.getProperty("java.runtime.version"),
				System.getProperty("javafx.runtime.version"), System.getProperty("glass.platform"));
		Timeline timeline = new Timeline(new KeyFrame(Duration.millis(200), event -> step(robot, root, field)));
		timeline.setCycleCount(15);
		timeline.setOnFinished(event -> {
			System.out.println("PROBE_COMPLETE input failures=" + failures);
			Platform.exit();
		});
		timeline.play();
	}

	private void check(String capability, boolean passed) {
		System.out.println("CAPABILITY " + capability + "=" + passed);
		if (!passed) {
			failures++;
		}
	}

	private void configureDragDrop(Rectangle source, Rectangle target) {
		source.setOnDragDetected(event -> {
			dragDetected = true;
			ClipboardContent content = new ClipboardContent();
			content.putString("probe");
			source.startDragAndDrop(TransferMode.COPY).setContent(content);
			event.consume();
		});
		target.setOnDragOver(event -> {
			event.acceptTransferModes(TransferMode.COPY);
			event.consume();
		});
		target.setOnDragDropped(event -> {
			dropped = "probe".equals(event.getDragboard().getString());
			event.setDropCompleted(dropped);
			event.consume();
		});
	}

	private void step(Robot robot, Pane root, TextField field) {
		Point2D dragPoint = root.localToScreen(80, 140);
		Point2D sourcePoint = root.localToScreen(80, 280);
		Point2D targetPoint = root.localToScreen(360, 280);
		switch (++phase) {
			case 1 -> field.requestFocus();
			case 2 -> {
				robot.keyPress(KeyCode.A);
				robot.keyRelease(KeyCode.A);
			}
			case 3 -> {
				check("keyboard", "a".equalsIgnoreCase(field.getText()));
				check("screen-pixel", Color.DODGERBLUE.equals(robot.getPixelColor(targetPoint)));
			}
			case 4 -> robot.mouseMove(dragPoint);
			case 5 -> robot.mousePress(MouseButton.PRIMARY);
			case 6 -> robot.mouseMove(dragPoint.add(50, 0));
			case 7 -> robot.mouseRelease(MouseButton.PRIMARY);
			case 8 -> check("pointer-drag", drags > 0);
			case 9 -> robot.mouseMove(sourcePoint);
			case 10 -> robot.mousePress(MouseButton.PRIMARY);
			case 11 -> robot.mouseMove(sourcePoint.add(20, 0));
			case 12 -> robot.mouseMove(targetPoint);
			case 13 -> robot.mouseRelease(MouseButton.PRIMARY);
			case 14 -> {
				System.out.println("DRAG_STATE detected=" + dragDetected + " dropped=" + dropped);
				check("native-drag-drop", dragDetected && dropped);
			}
			default -> {
			}
		}
	}
}
