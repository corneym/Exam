package au.edu.eq.questionbank.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.testfx.api.FxRobot;
import org.testfx.framework.junit5.ApplicationExtension;
import org.testfx.framework.junit5.Start;
import org.testfx.util.WaitForAsyncUtils;

import javafx.event.Event;
import javafx.event.EventType;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.Dialog;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.input.KeyCode;
import javafx.scene.input.KeyEvent;
import javafx.scene.layout.VBox;
import javafx.stage.Modality;
import javafx.stage.Stage;

@Tag("ui")
@Tag("workflow-ui")
@ExtendWith(ApplicationExtension.class)
class SaveShortcutTest {

	private VBox root;

	private static void chord(Node target) {
		sendKey(target, KeyEvent.KEY_PRESSED, true, false);
		sendKey(target, KeyEvent.KEY_RELEASED, true, false);
	}

	private static void sendKey(Node target, EventType<KeyEvent> type, boolean control, boolean shift) {
		Event.fireEvent(target,
				new KeyEvent(type, KeyEvent.CHAR_UNDEFINED, "s", KeyCode.S, shift, control, false, false));
	}

	@Test
	void ambiguousSaveActionsAreNotInvoked(FxRobot robot) {
		AtomicInteger firstSaves = new AtomicInteger();
		AtomicInteger secondSaves = new AtomicInteger();
		robot.interact(() -> {
			VBox firstEditor = new VBox();
			VBox secondEditor = new VBox();
			TextField outsideEditors = new TextField();
			Button firstSave = SaveShortcut.create("Save", firstEditor);
			Button secondSave = SaveShortcut.create("Save", secondEditor);
			firstSave.setOnAction(_ -> firstSaves.incrementAndGet());
			secondSave.setOnAction(_ -> secondSaves.incrementAndGet());
			firstEditor.getChildren().add(firstSave);
			secondEditor.getChildren().add(secondSave);
			root.getChildren().addAll(outsideEditors, firstEditor, secondEditor);
			outsideEditors.requestFocus();
			chord(outsideEditors);
			assertEquals(0, firstSaves.get());
			assertEquals(0, secondSaves.get());

			// Removing one candidate makes the remaining Save unambiguous.
			secondEditor.setVisible(false);
			chord(outsideEditors);
			assertEquals(1, firstSaves.get());
			assertEquals(0, secondSaves.get());
		});
	}

	@Test
	void applicationModalDialogWithoutSaveBlocksParentShortcut(FxRobot robot) {
		AtomicInteger parentSaves = new AtomicInteger();
		robot.interact(() -> {
			Button parentSave = SaveShortcut.create("Save", root);
			parentSave.setOnAction(_ -> parentSaves.incrementAndGet());
			root.getChildren().add(parentSave);

			// Establish that the underlying shortcut works
			// before introducing the modal dialog.
			chord(root);
			assertEquals(1, parentSaves.get());
			Dialog<ButtonType> dialog = new Dialog<>();
			dialog.initOwner(root.getScene().getWindow());
			dialog.initModality(Modality.APPLICATION_MODAL);
			dialog.getDialogPane().getButtonTypes().add(ButtonType.CANCEL);
			TextField field = new TextField();
			dialog.getDialogPane().setContent(field);
			dialog.show();
			try {
				assertTrue(dialog.isShowing());

				// Neither an event directed at the underlying
				// scene nor one inside the modal dialog may save.
				chord(root);
				chord(field);
				assertEquals(1, parentSaves.get());
				assertTrue(dialog.isShowing());
			} finally {
				dialog.close();
			}
		});
	}

	@Test
	void disabledAncestorPreventsSave(FxRobot robot) {
		AtomicInteger saves = new AtomicInteger();
		robot.interact(() -> {
			VBox editor = new VBox();
			TextField field = new TextField();
			Button save = SaveShortcut.create("Save", editor);
			save.setOnAction(_ -> saves.incrementAndGet());
			editor.getChildren().addAll(field, save);
			root.getChildren().add(editor);
			editor.setDisable(true);
			chord(root);
			assertEquals(0, saves.get());
			editor.setDisable(false);
			chord(root);
			assertEquals(1, saves.get());
		});
	}

	@Test
	void existingTooltipIsPreserved(FxRobot robot) {
		robot.interact(() -> {
			Button save = SaveShortcut.create("Save", root);
			save.setTooltip(new Tooltip("Persist the current draft."));
			assertEquals("Persist the current draft.\n" + "Ctrl+S when Save is available.",
					save.getTooltip().getText());
		});
	}

	@Test
	void focusSelectsTheOwningWorkspace(FxRobot robot) {
		AtomicInteger questionSaves = new AtomicInteger();
		AtomicInteger answerSaves = new AtomicInteger();
		robot.interact(() -> {
			VBox questionEditor = new VBox();
			VBox answerEditor = new VBox();
			TextField questionField = new TextField();
			TextField answerField = new TextField();
			Button saveQuestion = SaveShortcut.create("Save Question", questionEditor);
			Button saveAnswer = SaveShortcut.create("Save Answer", answerEditor);
			saveQuestion.setOnAction(_ -> questionSaves.incrementAndGet());
			saveAnswer.setOnAction(_ -> answerSaves.incrementAndGet());
			questionEditor.getChildren().addAll(questionField, saveQuestion);
			answerEditor.getChildren().addAll(answerField, saveAnswer);
			root.getChildren().addAll(questionEditor, answerEditor);
			questionField.requestFocus();
			assertSame(questionField, root.getScene().getFocusOwner());
			chord(questionField);
			assertEquals(1, questionSaves.get());
			assertEquals(0, answerSaves.get());
			answerField.requestFocus();
			assertSame(answerField, root.getScene().getFocusOwner());
			chord(answerField);
			assertEquals(1, questionSaves.get());
			assertEquals(1, answerSaves.get());
			saveAnswer.setDisable(true);
			chord(answerField);

			// An unavailable Answer Save must not redirect to Question.
			assertEquals(1, questionSaves.get());
			assertEquals(1, answerSaves.get());
		});
	}

	@Test
	void hiddenAndDetachedControlsCannotSave(FxRobot robot) {
		AtomicInteger saves = new AtomicInteger();
		robot.interact(() -> {
			VBox editor = new VBox();
			Button save = SaveShortcut.create("Save", editor);
			save.setOnAction(_ -> saves.incrementAndGet());
			editor.getChildren().add(save);
			root.getChildren().add(editor);
			editor.setVisible(false);
			chord(root);
			assertEquals(0, saves.get());
			editor.setVisible(true);
			chord(root);
			assertEquals(1, saves.get());
			root.getChildren().remove(editor);
			chord(root);
			assertEquals(1, saves.get());
			root.getChildren().add(editor);
			chord(root);

			// Reattaching a workspace must not duplicate registration.
			assertEquals(2, saves.get());
		});
	}

	@Test
	void modalEditorOwnsItsSaveShortcut(FxRobot robot) {
		AtomicInteger parentSaves = new AtomicInteger();
		AtomicReference<Dialog<ButtonType>> dialogReference = new AtomicReference<>();
		AtomicReference<ButtonType> saveTypeReference = new AtomicReference<>();
		robot.interact(() -> {
			Button parentSave = SaveShortcut.create("Save", root);
			parentSave.setOnAction(_ -> parentSaves.incrementAndGet());
			root.getChildren().add(parentSave);
			Dialog<ButtonType> dialog = new Dialog<>();
			dialog.initOwner(root.getScene().getWindow());
			dialog.initModality(Modality.WINDOW_MODAL);
			ButtonType saveType = SaveShortcut.dialogButton(dialog.getDialogPane(), "Save");
			dialog.getDialogPane().getButtonTypes().addAll(saveType, ButtonType.CANCEL);
			dialog.getDialogPane().setContent(new TextField());
			dialog.setResultConverter(type -> type);
			dialogReference.set(dialog);
			saveTypeReference.set(saveType);
			dialog.show();
		});
		try {
			WaitForAsyncUtils.waitForFxEvents();
			robot.interact(() -> {
				Dialog<ButtonType> dialog = dialogReference.get();

				// The underlying application must not save while
				// its modal editor owns keyboard focus.
				chord(root);
				assertEquals(0, parentSaves.get());
				TextField field = (TextField) dialog.getDialogPane().getContent();
				field.requestFocus();
				chord(field);
				assertEquals(saveTypeReference.get(), dialog.getResult());
				assertFalse(dialog.isShowing());
				assertEquals(0, parentSaves.get());
			});
		} finally {
			robot.interact(() -> {
				Dialog<ButtonType> dialog = dialogReference.get();
				if (dialog != null && dialog.isShowing()) {
					dialog.close();
				}
			});
		}
	}

	@Test
	void plainSAndCtrlShiftSAreNotSaveShortcuts(FxRobot robot) {
		AtomicInteger saves = new AtomicInteger();
		robot.interact(() -> {
			TextField field = new TextField();
			Button save = SaveShortcut.create("Save", root);
			save.setOnAction(_ -> saves.incrementAndGet());
			root.getChildren().addAll(field, save);
			field.requestFocus();
			sendKey(field, KeyEvent.KEY_PRESSED, false, false);
			sendKey(field, KeyEvent.KEY_RELEASED, false, false);
			sendKey(field, KeyEvent.KEY_PRESSED, true, true);
			sendKey(field, KeyEvent.KEY_RELEASED, true, true);
			assertEquals(0, saves.get());
			chord(field);
			assertEquals(1, saves.get());
		});
	}

	@Test
	void preferredWorkspaceOwnsShortcutOutsideEditorFocus(FxRobot robot) {
		AtomicInteger questionSaves = new AtomicInteger();
		AtomicInteger answerSaves = new AtomicInteger();
		robot.interact(() -> {
			VBox questionEditor = new VBox();
			VBox answerEditor = new VBox();
			TextField documentControl = new TextField();
			Button questionSave = SaveShortcut.create("Save Question", questionEditor);
			Button answerSave = SaveShortcut.create("Save Answer", answerEditor);
			questionSave.setOnAction(_ -> questionSaves.incrementAndGet());
			answerSave.setOnAction(_ -> answerSaves.incrementAndGet());
			questionEditor.getChildren().add(questionSave);
			answerEditor.getChildren().add(answerSave);
			root.getChildren().addAll(documentControl, questionEditor, answerEditor);
			documentControl.requestFocus();
			SaveShortcut.setPreferredScope(root.getScene(), () -> questionEditor);
			chord(documentControl);
			assertEquals(1, questionSaves.get());
			assertEquals(0, answerSaves.get());
			SaveShortcut.setPreferredScope(root.getScene(), () -> answerEditor);
			chord(documentControl);
			assertEquals(1, questionSaves.get());
			assertEquals(1, answerSaves.get());
			answerSave.setDisable(true);
			chord(documentControl);
			assertEquals(1, questionSaves.get());
			assertEquals(1, answerSaves.get());
		});
	}

	@Test
	void repeatedKeyPressesProduceOnlyOneSave(FxRobot robot) {
		AtomicInteger saves = new AtomicInteger();
		robot.interact(() -> {
			Button save = SaveShortcut.create("Save", root);
			save.setOnAction(_ -> saves.incrementAndGet());
			root.getChildren().add(save);
			sendKey(save, KeyEvent.KEY_PRESSED, true, false);
			sendKey(save, KeyEvent.KEY_PRESSED, true, false);
			sendKey(save, KeyEvent.KEY_PRESSED, true, false);
			assertEquals(0, saves.get());
			sendKey(save, KeyEvent.KEY_RELEASED, true, false);
			assertEquals(1, saves.get());
			sendKey(save, KeyEvent.KEY_RELEASED, true, false);
			assertEquals(1, saves.get());
			chord(save);
			assertEquals(2, saves.get());
		});
	}

	@Test
	void saveDoesNotExecuteWhenReadinessChangesDuringChord(FxRobot robot) {
		AtomicInteger saves = new AtomicInteger();
		AtomicBoolean ready = new AtomicBoolean(true);
		robot.interact(() -> {
			Button save = SaveShortcut.create("Save", root, () -> true, ready::get);
			save.setOnAction(_ -> saves.incrementAndGet());
			root.getChildren().add(save);
			sendKey(save, KeyEvent.KEY_PRESSED, true, false);
			ready.set(false);
			sendKey(save, KeyEvent.KEY_RELEASED, true, false);
			assertEquals(0, saves.get());
			ready.set(true);
			chord(save);
			assertEquals(1, saves.get());
		});
	}

	@Start
	void start(Stage stage) {
		root = new VBox(8);
		stage.setScene(new Scene(root, 500, 400));
		stage.show();
		stage.requestFocus();
	}

	@Test
	void workflowGuardPreventsInactiveSave(FxRobot robot) {
		AtomicInteger saves = new AtomicInteger();
		AtomicBoolean active = new AtomicBoolean(false);
		AtomicBoolean ready = new AtomicBoolean(false);
		robot.interact(() -> {
			Button save = SaveShortcut.create("Save", root, active::get, ready::get);
			save.setOnAction(_ -> saves.incrementAndGet());
			root.getChildren().add(save);
			chord(save);
			assertEquals(0, saves.get());
			active.set(true);
			chord(save);
			assertEquals(0, saves.get());
			ready.set(true);
			chord(save);
			assertEquals(1, saves.get());
		});
	}
}
