package au.edu.eq.questionbank.ui.export;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.testfx.api.FxToolkit.setupFixture;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Set;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.testfx.framework.junit5.ApplicationExtension;
import org.testfx.framework.junit5.Start;
import org.testfx.util.WaitForAsyncUtils;

import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.model.SyllabusVersion;
import au.edu.eq.questionbank.model.Unit;
import au.edu.eq.questionbank.service.revision.RevisionGroupingMode;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.Stage;

@Tag("ui")
@ExtendWith(ApplicationExtension.class)
class RevisionExportDialogTest {

	private Stage stage;
	@TempDir
	Path tempDir;

	@ParameterizedTest
	@EnumSource(RevisionExportPresentation.class)
	void defaultsToCurrentSubjectAndRequiresDestination(RevisionExportPresentation presentation) throws Exception {
		String prefix = presentation == RevisionExportPresentation.HTML ? "revision-export-" : "scorm-export-";
		Subject chemistry = new Subject(1, "Chemistry");
		SyllabusVersion syllabus = new SyllabusVersion(1, chemistry, "2025", true);
		Unit unit = new Unit(10, syllabus, "1", "Unit 1", 1);
		RevisionExportDialog[] holder = new RevisionExportDialog[1];
		setupFixture(() -> holder[0] = new RevisionExportDialog(stage, presentation, chemistry, _ -> List.of(unit),
				(_, _) -> true));
		RevisionExportDialog dialog = holder[0];
		Node subjectControl = dialog.getDialogPane().lookup("#" + prefix + "subject");
		Button exportButton = exportButton(dialog);

		// Subject is inherited from application context and is presentation-only inside
		// the export dialog.
		assertTrue(subjectControl instanceof Label);
		assertEquals("Chemistry", ((Label) subjectControl).getText());
		assertEquals(chemistry, dialog.getSelectedSubject());
		assertNull(dialog.getDestinationParent());
		assertTrue(exportButton.isDisabled());
		Path destination = tempDir.resolve("unused/../destination").toAbsolutePath().normalize();
		setupFixture(() -> invokeDialog(dialog, "setDestinationParent", new Class<?>[] { Path.class }, destination));
		WaitForAsyncUtils.waitForFxEvents();
		assertEquals(destination, dialog.getDestinationParent());
		assertFalse(exportButton.isDisabled());
	}

	@ParameterizedTest
	@EnumSource(RevisionExportPresentation.class)
	void descriptorGroupingIsOfferedOnlyWhenSubjectHasCompleteCoverage(RevisionExportPresentation presentation)
			throws Exception {
		String prefix = presentation == RevisionExportPresentation.HTML ? "revision-export-" : "scorm-export-";
		Subject chemistry = new Subject(1, "Chemistry");
		SyllabusVersion chemistrySyllabus = new SyllabusVersion(1, chemistry, "2025", true);
		Unit chemistryUnit = new Unit(10, chemistrySyllabus, "1", "Chemistry Unit", 1);
		RevisionExportDialog[] chemistryHolder = new RevisionExportDialog[1];
		setupFixture(() -> chemistryHolder[0] = new RevisionExportDialog(stage, presentation, chemistry,
				_ -> List.of(chemistryUnit), (_, _) -> true));
		RevisionExportDialog chemistryDialog = chemistryHolder[0];
		@SuppressWarnings("unchecked")
		ComboBox<RevisionGroupingMode> chemistryGroupingBox = (ComboBox<RevisionGroupingMode>) chemistryDialog
				.getDialogPane().lookup("#" + prefix + "grouping");
		assertEquals(List.of(RevisionGroupingMode.DESCRIPTOR, RevisionGroupingMode.SUBTOPIC),
				chemistryGroupingBox.getItems());
		assertEquals(RevisionGroupingMode.DESCRIPTOR, chemistryDialog.getGroupingMode());
		Subject physics = new Subject(2, "Physics");
		SyllabusVersion physicsSyllabus = new SyllabusVersion(2, physics, "2025", true);
		Unit physicsUnit = new Unit(20, physicsSyllabus, "1", "Physics Unit", 1);
		RevisionExportDialog[] physicsHolder = new RevisionExportDialog[1];
		setupFixture(() -> physicsHolder[0] = new RevisionExportDialog(stage, presentation, physics,
				_ -> List.of(physicsUnit), (_, _) -> false));
		RevisionExportDialog physicsDialog = physicsHolder[0];
		@SuppressWarnings("unchecked")
		ComboBox<RevisionGroupingMode> physicsGroupingBox = (ComboBox<RevisionGroupingMode>) physicsDialog
				.getDialogPane().lookup("#" + prefix + "grouping");

		// Descriptor grouping remains capability-driven, but Subject can no longer be
		// changed inside the export dialog.
		assertEquals(List.of(RevisionGroupingMode.SUBTOPIC), physicsGroupingBox.getItems());
		assertEquals(RevisionGroupingMode.SUBTOPIC, physicsDialog.getGroupingMode());
		assertEquals(physics, physicsDialog.getSelectedSubject());
	}

	@ParameterizedTest
	@EnumSource(RevisionExportPresentation.class)
	void selectsAllNonEmptyUnitsAndRechecksGroupingForSubset(RevisionExportPresentation presentation) throws Exception {
		String prefix = presentation == RevisionExportPresentation.HTML ? "revision-export-" : "scorm-export-";
		Subject chemistry = new Subject(1, "Chemistry");
		SyllabusVersion syllabus = new SyllabusVersion(1, chemistry, "2025", true);
		Unit completeUnit = new Unit(10, syllabus, "1", "Complete Unit", 1);
		Unit incompleteUnit = new Unit(20, syllabus, "2", "Incomplete Unit", 2);
		RevisionExportDialog[] holder = new RevisionExportDialog[1];
		setupFixture(() -> holder[0] = new RevisionExportDialog(stage, presentation, chemistry,
				_ -> List.of(completeUnit, incompleteUnit),
				(_, selectedUnitIds) -> selectedUnitIds.equals(Set.of(completeUnit.getId()))));
		RevisionExportDialog dialog = holder[0];
		@SuppressWarnings("unchecked")
		ComboBox<RevisionGroupingMode> groupingBox = (ComboBox<RevisionGroupingMode>) dialog.getDialogPane()
				.lookup("#" + prefix + "grouping");
		assertEquals(Set.of(completeUnit.getId(), incompleteUnit.getId()), dialog.getSelectedUnitIds());
		assertEquals(List.of(RevisionGroupingMode.SUBTOPIC), groupingBox.getItems());
		ScrollPane units = (ScrollPane) dialog.getDialogPane().lookup("#" + prefix + "units");
		VBox unitBox = (VBox) units.getContent();
		CheckBox incompleteUnitBox = unitBox.getChildren().stream()
				.filter(node -> (prefix + "unit-20").equals(node.getId())).map(node -> (CheckBox) node).findFirst()
				.orElseThrow();
		assertNotNull(groupingBox.getTooltip());
		assertTrue(groupingBox.getTooltip().getText().contains("stored curriculum and Question data are unchanged"));
		assertNotNull(incompleteUnitBox.getTooltip());
		assertTrue(incompleteUnitBox.getTooltip().getText()
				.contains(presentation == RevisionExportPresentation.HTML ? "generated revision site"
						: "generated SCORM package"));
		setupFixture(() -> incompleteUnitBox.setSelected(false));
		WaitForAsyncUtils.waitForFxEvents();
		assertEquals(Set.of(completeUnit.getId()), dialog.getSelectedUnitIds());
		assertEquals(List.of(RevisionGroupingMode.DESCRIPTOR, RevisionGroupingMode.SUBTOPIC), groupingBox.getItems());
		assertEquals(RevisionGroupingMode.SUBTOPIC, dialog.getGroupingMode());
		setupFixture(() -> {
			groupingBox.getSelectionModel().select(RevisionGroupingMode.DESCRIPTOR);
			incompleteUnitBox.fire();
		});
		assertEquals(Set.of(completeUnit.getId(), incompleteUnit.getId()), dialog.getSelectedUnitIds());
		assertEquals(List.of(RevisionGroupingMode.SUBTOPIC), groupingBox.getItems());
		assertEquals(RevisionGroupingMode.SUBTOPIC, dialog.getGroupingMode());
	}

	@ParameterizedTest
	@CsvSource({
			"HTML, revision-export-, Export Revision HTML, Create a student revision website, Choose Revision Export Destination",
			"SCORM, scorm-export-, Export Revision SCORM, Create a SCORM 1.2 revision package for QLearn, Choose SCORM Export Destination" })
	void preservesPresentationChooserAndCancellation(RevisionExportPresentation presentation, String prefix,
			String title, String header, String chooserTitle) throws Exception {
		Subject subject = new Subject(2, "Physics");
		Unit unit = new Unit(20, new SyllabusVersion(2, subject, "2025", true), "1", "Physics Unit", 1);
		setupFixture(() -> {
			RevisionExportDialog dialog = new RevisionExportDialog(stage, presentation, subject, selected -> {
				assertEquals(subject, selected);
				return List.of(unit);
			}, (_, _) -> true);
			assertEquals(title, dialog.getTitle());
			assertEquals(header, dialog.getHeaderText());
			assertEquals(stage, dialog.getOwner());
			assertEquals(prefix + "start", exportButton(dialog).getId());
			assertNotNull(dialog.getDialogPane().lookup("#" + prefix + "browse"));
			TextField destination = (TextField) dialog.getDialogPane().lookup("#" + prefix + "destination");
			assertFalse(destination.isEditable());
			assertEquals("Choose destination folder", destination.getPromptText());
			DirectoryChooser chooser = (DirectoryChooser) invokeDialog(dialog, "createDestinationChooser",
					new Class<?>[0]);
			assertEquals(chooserTitle, chooser.getTitle());
			assertNull(chooser.getInitialDirectory());
			Path selected = tempDir.resolve("child/..");
			invokeDialog(dialog, "setDestinationParent", new Class<?>[] { Path.class }, selected);
			assertEquals(tempDir.toAbsolutePath().normalize(), dialog.getDestinationParent());
			assertEquals(dialog.getDestinationParent().toString(), destination.getText());
			chooser = (DirectoryChooser) invokeDialog(dialog, "createDestinationChooser", new Class<?>[0]);
			assertEquals(tempDir.toFile(), chooser.getInitialDirectory());
			assertFalse(exportButton(dialog).isDisabled());
			dialog.show();
			((Button) dialog.getDialogPane().lookupButton(ButtonType.CANCEL)).fire();
			assertFalse(dialog.isShowing());
			assertEquals(ButtonType.CANCEL, dialog.getResult());
		});
	}

	@ParameterizedTest
	@EnumSource(RevisionExportPresentation.class)
	void emptySelectionDisablesExportAndRestoresGrouping(RevisionExportPresentation presentation) throws Exception {
		Subject subject = new Subject(2, "Physics");
		Unit unit = new Unit(20, new SyllabusVersion(2, subject, "2025", true), "1", "Unit", 1);
		setupFixture(() -> {
			RevisionExportDialog dialog = new RevisionExportDialog(stage, presentation, subject, _ -> List.of(unit),
					(selected, ids) -> {
						assertEquals(subject, selected);
						assertEquals(Set.of(20L), ids);
						return true;
					});
			invokeDialog(dialog, "setDestinationParent", new Class<?>[] { Path.class }, tempDir);
			ScrollPane scroll = (ScrollPane) dialog.getDialogPane().getContent().lookup(".scroll-pane");
			CheckBox checkbox = (CheckBox) ((VBox) scroll.getContent()).getChildren().getFirst();
			checkbox.fire();
			assertEquals(Set.of(), dialog.getSelectedUnitIds());
			assertNull(dialog.getGroupingMode());
			assertTrue(exportButton(dialog).isDisabled());
			checkbox.fire();
			assertEquals(RevisionGroupingMode.DESCRIPTOR, dialog.getGroupingMode());
			assertFalse(exportButton(dialog).isDisabled());
		});
	}

	@ParameterizedTest
	@EnumSource(RevisionExportPresentation.class)
	void validatesUnitProvidersAndDestinationSelection(RevisionExportPresentation presentation) throws Exception {
		Subject subject = new Subject(2, "Physics");
		Subject other = new Subject(3, "Biology");
		Unit foreign = new Unit(30, new SyllabusVersion(3, other, "2025", true), "1", "Unit", 1);
		Path file = Files.writeString(tempDir.resolve("file"), "not a directory");
		setupFixture(() -> {
			assertThrows(IllegalStateException.class,
					() -> new RevisionExportDialog(stage, presentation, subject, _ -> null, (_, _) -> true));
			assertThrows(IllegalStateException.class, () -> new RevisionExportDialog(stage, presentation, subject,
					_ -> Arrays.asList((Unit) null), (_, _) -> true));
			assertThrows(IllegalStateException.class, () -> new RevisionExportDialog(stage, presentation, subject,
					_ -> List.of(foreign), (_, _) -> true));
			RevisionExportDialog empty = new RevisionExportDialog(stage, presentation, subject, _ -> List.of(),
					(_, _) -> {
						throw new AssertionError("No capability lookup for empty Units");
					});
			assertEquals(Set.of(), empty.getSelectedUnitIds());
			assertNull(empty.getGroupingMode());
			invokeDialog(empty, "setDestinationParent", new Class<?>[] { Path.class }, file);
			assertTrue(exportButton(empty).isDisabled());
			DirectoryChooser chooser = (DirectoryChooser) invokeDialog(empty, "createDestinationChooser",
					new Class<?>[0]);
			assertNull(chooser.getInitialDirectory());
			assertThrows(NullPointerException.class,
					() -> invokeDialog(empty, "setDestinationParent", new Class<?>[] { Path.class }, (Object) null));
		});
	}

	private static Button exportButton(RevisionExportDialog dialog) {
		ButtonType type = dialog.getDialogPane().getButtonTypes().stream()
				.filter(button -> button.getButtonData() == ButtonBar.ButtonData.OK_DONE).findFirst().orElseThrow();
		return (Button) dialog.getDialogPane().lookupButton(type);
	}

	private static Object invokeDialog(RevisionExportDialog dialog, String name, Class<?>[] types,
			Object... arguments) {
		try {
			Method method = RevisionExportDialog.class.getDeclaredMethod(name, types);
			method.setAccessible(true);
			return method.invoke(dialog, arguments);
		} catch (InvocationTargetException exception) {
			if (exception.getCause() instanceof RuntimeException cause) {
				throw cause;
			}
			throw new AssertionError(exception.getCause());
		} catch (ReflectiveOperationException exception) {
			throw new AssertionError(exception);
		}
	}

	@Start
	void start(Stage stage) {
		this.stage = stage;
		stage.setScene(new Scene(new StackPane(), 400, 300));
		stage.show();
	}
}
