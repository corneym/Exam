package au.edu.eq.questionbank.ui;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BooleanSupplier;
import java.util.function.Supplier;

import javafx.beans.value.ChangeListener;
import javafx.collections.ListChangeListener;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.stage.Modality;
import javafx.stage.PopupWindow;
import javafx.stage.Stage;
import javafx.stage.Window;

/**
 * Routes Ctrl+S to an explicitly registered Save control in the active JavaFX
 * editing context.
 *
 * <p>
 * The existing control remains responsible for validation, confirmation and
 * persistence. Hidden, disabled, inactive or ambiguous Save actions are not
 * invoked.
 *
 * <p>
 * All registration and event processing must occur on the JavaFX Application
 * Thread.
 */
public final class SaveShortcut {

	private static final Object SCENE_KEY = new Object();
	private static final Object TARGET_KEY = new Object();
	private static final String SHORTCUT_HINT = "Ctrl+S when Save is available.";

	private SaveShortcut() {
	}

	/**
	 * Creates a Save button associated with an editing context.
	 *
	 * @param text  button label
	 * @param scope editing context, or null to derive it from the layout
	 * @return the registered Save button
	 */
	public static Button create(String text, Node scope) {
		return create(text, scope, () -> true, () -> true);
	}

	/**
	 * Creates a Save button with additional workflow-specific guards.
	 *
	 * @param text   button label
	 * @param scope  editing context, or null to derive it from the layout
	 * @param active whether this action belongs to the current workflow
	 * @param ready  whether the active action is ready to execute
	 * @return the registered Save button
	 * @throws NullPointerException if either guard is null
	 */
	public static Button create(String text, Node scope, BooleanSupplier active, BooleanSupplier ready) {
		Button button = new Button(text);
		register(button, scope, active, ready);
		return button;
	}

	/**
	 * Creates a Save button type whose actual DialogPane control supports Ctrl+S.
	 *
	 * <p>
	 * The shortcut remains local to the dialog and invokes its normal result
	 * conversion and validation.
	 *
	 * @param pane owning dialog pane
	 * @param text button label
	 * @return the button type to add to the dialog
	 * @throws NullPointerException if the pane is null
	 */
	public static ButtonType dialogButton(DialogPane pane, String text) {
		Objects.requireNonNull(pane, "pane");
		ButtonType type = new ButtonType(text, ButtonBar.ButtonData.OK_DONE);

		// DialogPane creates its actual Button when the ButtonType
		// is added. Register that control rather than a separate action.
		pane.getButtonTypes().addListener((ListChangeListener<ButtonType>) _ -> {
			if (pane.getButtonTypes().contains(type) && pane.lookupButton(type) instanceof Button button) {
				register(button, pane, () -> true, () -> true);
			}
		});
		return type;
	}

	/**
	 * Configures a preferred editing context for a scene containing multiple
	 * workspaces.
	 *
	 * <p>
	 * The preferred context is consulted when keyboard focus does not identify a
	 * registered editing context.
	 *
	 * @param scene          application scene
	 * @param preferredScope current preferred context, or null from the supplier
	 *                       when no preference applies
	 * @throws NullPointerException if either argument is null
	 */
	public static void setPreferredScope(Scene scene, Supplier<Node> preferredScope) {
		Objects.requireNonNull(scene, "scene");
		state(scene).preferredScope = Objects.requireNonNull(preferredScope, "preferredScope");
	}

	private static void appendShortcutHint(Button button) {
		Tooltip tooltip = button.getTooltip();
		if (tooltip == null) {
			button.setTooltip(new Tooltip(SHORTCUT_HINT));
			return;
		}
		String text = tooltip.getText();
		if (text == null || text.isBlank()) {
			tooltip.setText(SHORTCUT_HINT);
		} else if (!text.contains(SHORTCUT_HINT)) {
			tooltip.setText(text + "\n" + SHORTCUT_HINT);
		}
	}

	private static int distance(Node node, Node ancestor) {
		int distance = 0;
		for (Node current = node; current != null; current = current.getParent()) {
			if (current == ancestor) {
				return distance;
			}
			distance++;
		}
		return -1;
	}

	private static boolean isVisibleInScene(Node node, Scene scene) {
		if (node == null || node.getScene() != scene) {
			return false;
		}

		// Node visibility alone does not account for hidden ancestors.
		for (Node current = node; current != null; current = current.getParent()) {
			if (!current.isVisible()) {
				return false;
			}
		}
		return true;
	}

	private static void register(Button button, Node scope, BooleanSupplier active, BooleanSupplier ready) {
		Objects.requireNonNull(active, "active");
		Objects.requireNonNull(ready, "ready");
		if (button.getProperties().containsKey(TARGET_KEY)) {
			return;
		}
		Target target = new Target(button, scope, active, ready);
		button.getProperties().put(TARGET_KEY, target);

		// Preserve existing tooltips, including ones assigned later
		// during the owning control's configuration.
		button.tooltipProperty().addListener((_, _, _) -> appendShortcutHint(button));
		appendShortcutHint(button);

		// Controls may move between scenes or be removed when a
		// workspace closes. Registration follows their scene membership.
		button.sceneProperty().addListener((_, oldScene, newScene) -> {
			if (oldScene != null) {
				State oldState = state(oldScene);
				oldState.targets.remove(button);
				if (oldState.armed == target) {
					oldState.armed = null;
				}
			}
			if (newScene != null) {
				state(newScene).targets.put(button, target);
			}
		});
		if (button.getScene() != null) {
			state(button.getScene()).targets.put(button, target);
		}
	}

	private static State state(Scene scene) {
		Object existing = scene.getProperties().get(SCENE_KEY);
		if (existing instanceof State state) {
			return state;
		}
		State created = new State(scene);
		scene.getProperties().put(SCENE_KEY, created);
		return created;
	}

	private static final class State {

		private Target armed;
		private boolean chordDown;
		private boolean handled;
		private Supplier<Node> preferredScope = () -> null;
		private final Scene scene;
		private final Map<Button, Target> targets = new LinkedHashMap<>();
		private final ChangeListener<Boolean> focusListener = (_, _, focused) -> {
			if (!focused) {
				resetChord();
			}
		};

		private State(Scene scene) {
			this.scene = scene;
			scene.addEventFilter(KeyEvent.KEY_PRESSED, this::keyPressed);
			scene.addEventFilter(KeyEvent.KEY_RELEASED, this::keyReleased);
			scene.windowProperty().addListener((_, oldWindow, newWindow) -> {
				resetChord();
				if (oldWindow != null) {
					oldWindow.focusedProperty().removeListener(focusListener);
				}
				if (newWindow != null) {
					newWindow.focusedProperty().addListener(focusListener);
				}
			});
			if (scene.getWindow() != null) {
				scene.getWindow().focusedProperty().addListener(focusListener);
			}
		}

		private boolean canFire(Target target) {
			return target != null && isWindowActive() && isVisibleInScene(target.button(), scene)
					&& !target.button().isDisabled() && target.active().getAsBoolean() && target.ready().getAsBoolean();
		}

		private boolean isBlockedByModalWindow(Window window) {
			for (Window candidate : Window.getWindows()) {
				if (!(candidate instanceof Stage modalStage) || !modalStage.isShowing()
						|| modalStage.getModality() == Modality.NONE) {
					continue;
				}

				// A modal window and its descendants are not blocked
				// by that modal window itself.
				if (isOwnedByOrSame(window, modalStage)) {
					continue;
				}
				if (modalStage.getModality() == Modality.APPLICATION_MODAL) {
					return true;
				}

				// Window modality blocks the owner and its ancestors,
				// rather than every unrelated application window.
				if (modalStage.getModality() == Modality.WINDOW_MODAL
						&& isOwnedByOrSame(modalStage.getOwner(), window)) {
					return true;
				}
			}
			return false;
		}

		private boolean isOwnedByOrSame(Window window, Window ancestor) {
			Window current = window;
			while (current != null) {
				if (current == ancestor) {
					return true;
				}

				// Traverse ownership across both ordinary stages
				// and popup windows.
				if (current instanceof Stage stage) {
					current = stage.getOwner();
				} else if (current instanceof PopupWindow popup) {
					current = popup.getOwnerWindow();
				} else {
					current = null;
				}
			}
			return false;
		}

		private boolean isWindowActive() {
			Window window = scene.getWindow();
			return window != null && window.isShowing() && window.isFocused() && !isBlockedByModalWindow(window);
		}

		private void keyPressed(KeyEvent event) {
			if (event.getCode() != KeyCode.S) {
				return;
			}
			if (chordDown) {
				if (handled) {
					event.consume();
				}
				return;
			}
			if (!event.isControlDown() || event.isShiftDown() || event.isAltDown() || event.isMetaDown()
					|| !isWindowActive()) {
				return;
			}
			chordDown = true;
			Target selected = selectTarget();
			handled = selected != null;
			if (canFire(selected)) {
				armed = selected;
			}
			if (handled) {
				event.consume();
			}
		}

		private void keyReleased(KeyEvent event) {
			if (event.getCode() != KeyCode.S || !chordDown) {
				return;
			}
			Target selected = armed;
			boolean consume = handled;

			// Clear the chord before firing the control because its
			// existing handler may enter a modal event loop.
			resetChord();
			if (consume) {
				event.consume();
			}

			// Do not save if the original target became unavailable
			// or the active editing context changed during the chord.
			if (canFire(selected) && selectTarget() == selected) {
				selected.button().fire();
			}
		}

		private void resetChord() {
			armed = null;
			chordDown = false;
			handled = false;
		}

		private Target selectTarget() {
			List<Target> candidates = targets.values().stream()
					.filter(target -> isVisibleInScene(target.button(), scene))
					.filter(target -> target.active().getAsBoolean()).toList();
			Node focus = scene.getFocusOwner();
			Target focusedTarget = null;
			int bestDistance = Integer.MAX_VALUE;
			boolean ambiguous = false;

			// The nearest enclosing editing context owns the shortcut.
			// Include disabled actions here so focus cannot silently
			// redirect an unavailable Save to another workspace.
			for (Target target : candidates) {
				int currentDistance = distance(focus, target.scope());
				if (currentDistance < 0) {
					continue;
				}
				if (currentDistance < bestDistance) {
					focusedTarget = target;
					bestDistance = currentDistance;
					ambiguous = false;
				} else if (currentDistance == bestDistance) {
					ambiguous = true;
				}
			}
			if (focusedTarget != null) {
				return ambiguous ? null : focusedTarget;
			}
			Node preferred = preferredScope.get();
			if (preferred != null) {
				candidates = candidates.stream().filter(target -> distance(target.scope(), preferred) >= 0).toList();
			}

			// Outside an identified context, only an unambiguous
			// Save action may be selected.
			return candidates.size() == 1 ? candidates.getFirst() : null;
		}
	}

	private record Target(Button button, Node explicitScope, BooleanSupplier active, BooleanSupplier ready) {

		private Node scope() {
			if (explicitScope != null) {
				return explicitScope;
			}

			// Inline editors normally place their Save button in an
			// action row inside the complete editor container.
			Node parent = button.getParent();
			if (parent == null) {
				return button;
			}
			return parent.getParent() == null ? parent : parent.getParent();
		}
	}
}
