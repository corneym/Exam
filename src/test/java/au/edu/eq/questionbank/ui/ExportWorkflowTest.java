package au.edu.eq.questionbank.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Constructor;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.testfx.api.FxRobot;
import org.testfx.framework.junit5.Start;
import org.testfx.util.WaitForAsyncUtils;

import au.edu.eq.questionbank.ApplicationConfig;
import au.edu.eq.questionbank.diagnostics.PerformanceRecorder;
import au.edu.eq.questionbank.model.CurriculumNode;
import au.edu.eq.questionbank.model.ExamBooklet;
import au.edu.eq.questionbank.model.QuestionRegion;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.model.Subtopic;
import au.edu.eq.questionbank.model.SyllabusVersion;
import au.edu.eq.questionbank.model.Topic;
import au.edu.eq.questionbank.model.Unit;
import au.edu.eq.questionbank.repository.assessment.SqliteExamImporter;
import au.edu.eq.questionbank.repository.assessment.SqliteExamWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionRepository;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumRepository;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumWriter;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.service.revision.RevisionCorpusStatistics;
import au.edu.eq.questionbank.service.revision.RevisionGroupingMode;
import javafx.application.Platform;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBoxTreeItem;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuBar;
import javafx.scene.control.MenuItem;
import javafx.scene.control.TreeView;
import javafx.stage.Stage;

@Tag("ui")
@Tag("workflow-ui")
class ExportWorkflowTest extends QuestionBankApplicationUiTestBase {

	private static void assertExportDiagnostics(Path csv, String outerName, String workName, boolean successful)
			throws Exception {
		assertTrue(Files.isRegularFile(csv));
		List<String[]> rows = Files.readAllLines(csv).stream().skip(1).map(line -> line.split(",", -1)).toList();
		String[] parent = rows.stream().filter(row -> row[3].equals(outerName)).findFirst().orElseThrow();
		String[] worker = rows.stream().filter(row -> row[3].equals(workName)).findFirst().orElseThrow();
		assertEquals("0", parent[2]);

		// The worker must be correlated with its enclosing
		// asynchronous user-visible export operation.
		assertEquals(parent[1], worker[2]);
		assertEquals(Boolean.toString(successful), parent[5]);
		assertEquals(Boolean.toString(successful), worker[5]);
		if (successful) {
			assertTrue(Long.parseLong(parent[6]) >= 0);
			assertTrue(Long.parseLong(worker[6]) >= 0);
		}
	}

	@ParameterizedTest
	@CsvSource({ "-revision, '', physics-biology-revision", "-revision-scorm, .zip, physics-biology-revision-scorm.zip",
			"-revision, .pdf, physics-biology-revision.pdf" })
	void destinationNormalisesNamesAndSkipsFilesAndDirectories(String suffix, String extension, String expected)
			throws Exception {
		Path parent = Files.createTempDirectory("revision-names-");
		Subject subject = new Subject(500, " --Physics & BIOLOGY-- ");
		Class<?>[] types = { Path.class, Subject.class, String.class, String.class };
		Path first = (Path) invoke(application, "revisionOutputDestination", types, parent.resolve("unused/.."),
				subject, suffix, extension);
		assertEquals(parent.resolve(expected), first);
		Files.writeString(first, "existing file");
		String base = "physics-biology" + suffix;
		Files.createDirectory(parent.resolve(base + "-2" + extension));
		assertEquals(parent.resolve(base + "-3" + extension),
				invoke(application, "revisionOutputDestination", types, parent, subject, suffix, extension));
		assertEquals(parent.resolve("subject-501" + suffix + extension), invoke(application,
				"revisionOutputDestination", types, parent, new Subject(501, "!!!"), suffix, extension));
		assertEquals("existing file", Files.readString(first));
	}

	@Test
	void exportMenuContainsRevisionHtmlCommand(FxRobot robot) throws Exception {
		MenuBar menuBar = robot.lookup(".menu-bar").queryAs(MenuBar.class);
		MenuItem exportItem = menuBar.getMenus().stream().flatMap(menu -> menu.getItems().stream())
				.filter(item -> "export-revision-html".equals(item.getId())).findFirst().orElseThrow();
		assertEquals("_Revision HTML...", exportItem.getText());
		assertTrue(exportItem.isDisable());
		selectWorkingSubject(robot);
		assertFalse(exportItem.isDisable());
	}

	@Test
	void exportMenuContainsRevisionScormCommand(FxRobot robot) throws Exception {
		MenuBar menuBar = robot.lookup(".menu-bar").queryAs(MenuBar.class);
		MenuItem exportItem = menuBar.getMenus().stream().flatMap(menu -> menu.getItems().stream())
				.filter(item -> "export-revision-scorm".equals(item.getId())).findFirst().orElseThrow();
		assertEquals("Revision _SCORM...", exportItem.getText());
		assertTrue(exportItem.isDisable());
		selectWorkingSubject(robot);
		assertFalse(exportItem.isDisable());
	}

	@Test
	void failedHtmlExportRestoresMenu(FxRobot robot) throws Exception {
		Path csv = Files.createTempDirectory("html-failed-diagnostics-").resolve("performance.csv");
		setField(application, "performanceRecorder", new PerformanceRecorder(true, csv));
		Subject chemistry = selectWorkingSubject(robot);
		Path exportParent = Files.createTempDirectory("html-ui-failure-");
		Path destination = Files.createDirectory(exportParent.resolve("existing-site"));
		Files.writeString(destination.resolve("keep.txt"), "existing output");
		MenuItem exportItem = field(application, "revisionExportMenuItem", MenuItem.class);
		AtomicBoolean disabledWhileStarting = new AtomicBoolean();
		robot.interact(() -> {
			try {
				invoke(application, "startRevisionExport",
						new Class<?>[] { Stage.class, ApplicationConfig.class, Subject.class, Path.class,
								RevisionGroupingMode.class, Set.class },
						primaryStage, applicationConfig, chemistry, destination, null, null);
				disabledWhileStarting.set(exportItem.isDisable());
			} catch (Exception exception) {
				throw new RuntimeException(exception);
			}
		});
		assertTrue(disabledWhileStarting.get());

		// Wait specifically for the failure dialog, not the
		// earlier progress dialog with the same window title.
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> {
			DialogPane dialog = showingDialogPane(robot, "Export Revision HTML");
			return dialog != null && dialog.getButtonTypes().contains(ButtonType.OK);
		});
		DialogPane dialog = showingDialogPane(robot, "Export Revision HTML");
		assertEquals("The revision export could not be completed.", dialog.getHeaderText());
		assertFalse(dialog.getContentText().isBlank());
		Node okNode = dialog.lookupButton(ButtonType.OK);
		assertTrue(okNode instanceof Button);
		robot.interact(((Button) okNode)::fire);
		waitForDialogHidden(robot, "Export Revision HTML");
		assertEquals("existing output", Files.readString(destination.resolve("keep.txt")));
		assertFalse(field(application, "revisionExportRunning", Boolean.class).booleanValue());
		assertFalse(exportItem.isDisable());

		// Failure must be recorded at both layers without
		// changing ordinary menu restoration behaviour.
		assertExportDiagnostics(csv, "revision.html.export", "revision.html.export.work", false);
	}

	@Test
	void failedPdfExportRestoresMenu(FxRobot robot) throws Exception {
		Path csv = Files.createTempDirectory("pdf-failed-diagnostics-").resolve("performance.csv");
		setField(application, "performanceRecorder", new PerformanceRecorder(true, csv));
		Subject chemistry = selectWorkingSubject(robot);
		Path destination = Files.createTempDirectory("pdf-ui-failure-").resolve("existing.pdf");
		Files.writeString(destination, "existing PDF content");
		MenuItem exportItem = field(application, "revisionPdfExportMenuItem", MenuItem.class);
		AtomicBoolean disabledWhileStarting = new AtomicBoolean();
		robot.interact(() -> {
			try {
				invoke(application, "startRevisionPdfExport",
						new Class<?>[] { Stage.class, ApplicationConfig.class, Subject.class, Path.class,
								RevisionGroupingMode.class, Set.class },
						primaryStage, applicationConfig, chemistry, destination, RevisionGroupingMode.SUBTOPIC,
						Set.of(1L));
				disabledWhileStarting.set(exportItem.isDisable());
			} catch (Exception failure) {
				throw new RuntimeException(failure);
			}
		});
		assertTrue(disabledWhileStarting.get());
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> {
			DialogPane dialog = showingDialogPane(robot, "Export Revision PDF");
			return dialog != null && dialog.getButtonTypes().contains(ButtonType.OK);
		});
		DialogPane dialog = showingDialogPane(robot, "Export Revision PDF");
		assertEquals("The revision PDF could not be completed.", dialog.getHeaderText());
		assertFalse(dialog.getContentText().isBlank());
		assertEquals("existing PDF content", Files.readString(destination));

		// Running state must be restored before the user acknowledges the error.
		assertFalse(field(application, "revisionPdfExportRunning", Boolean.class));
		assertFalse(exportItem.isDisable());
		robot.interact(((Button) dialog.lookupButton(ButtonType.OK))::fire);
		waitForDialogHidden(robot, "Export Revision PDF");
		assertExportDiagnostics(csv, "revision.pdf.export", "revision.pdf.export.work", false);
	}

	@Test
	void failedScormExportRestoresMenu(FxRobot robot) throws Exception {
		Path csv = Files.createTempDirectory("scorm-failed-diagnostics-").resolve("performance.csv");
		setField(application, "performanceRecorder", new PerformanceRecorder(true, csv));
		Subject chemistry = selectWorkingSubject(robot);
		Path exportParent = Files.createTempDirectory("scorm-ui-failure-");
		Path destination = exportParent.resolve("not-a-zip.txt");
		MenuItem exportItem = field(application, "scormExportMenuItem", MenuItem.class);
		AtomicBoolean disabledWhileStarting = new AtomicBoolean();
		robot.interact(() -> {
			try {
				invoke(application, "startScormExport",
						new Class<?>[] { Stage.class, ApplicationConfig.class, Subject.class, Path.class,
								RevisionGroupingMode.class, Set.class },
						primaryStage, applicationConfig, chemistry, destination, null, null);
				disabledWhileStarting.set(exportItem.isDisable());
			} catch (Exception exception) {
				throw new RuntimeException(exception);
			}
		});
		assertTrue(disabledWhileStarting.get());

		// Wait specifically for the failure dialog, not the
		// earlier progress dialog with the same window title.
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> {
			DialogPane dialog = showingDialogPane(robot, "Export Revision SCORM");
			return dialog != null && dialog.getButtonTypes().contains(ButtonType.OK);
		});
		DialogPane dialog = showingDialogPane(robot, "Export Revision SCORM");
		assertEquals("The SCORM export could not be completed.", dialog.getHeaderText());
		assertFalse(dialog.getContentText().isBlank());
		Node okNode = dialog.lookupButton(ButtonType.OK);
		assertTrue(okNode instanceof Button);
		robot.interact(((Button) okNode)::fire);
		waitForDialogHidden(robot, "Export Revision SCORM");
		assertFalse(Files.exists(destination));
		assertFalse(field(application, "scormExportRunning", Boolean.class).booleanValue());
		assertFalse(exportItem.isDisable());

		// Failure must be recorded at both layers without
		// changing ordinary menu restoration behaviour.
		assertExportDiagnostics(csv, "revision.scorm.export", "revision.scorm.export.work", false);
	}

	@Test
	@SuppressWarnings("unchecked")
	void packageWorkflowMenusAreDiscoverable(FxRobot robot) throws Exception {
		MenuBar menuBar = robot.lookup(".menu-bar").queryAs(MenuBar.class);
		Menu fileMenu = menuBar.getMenus().stream().filter(menu -> "_File".equals(menu.getText())).findFirst()
				.orElseThrow();
		Menu importMenu = menuBar.getMenus().stream().filter(menu -> "_Import".equals(menu.getText())).findFirst()
				.orElseThrow();
		Menu exportMenu = menuBar.getMenus().stream().filter(menu -> "E_xport".equals(menu.getText())).findFirst()
				.orElseThrow();

		// Each supported archive type has its own explicit import
		// operation. The former automatically routed command is absent.
		assertEquals(List.of("import-subject-snapshot", "import-work-assignment", "import-contribution"),
				importMenu.getItems().stream().map(MenuItem::getId).toList());
		assertEquals(List.of("Import _Subject Snapshot...", "Import _Work Assignment...", "Import _Contribution..."),
				importMenu.getItems().stream().map(MenuItem::getText).toList());
		assertFalse(importMenu.getItems().get(0).isDisable());
		assertFalse(importMenu.getItems().get(1).isDisable());
		assertTrue(importMenu.getItems().get(2).isDisable());
		MenuItem subjectExport = exportMenu.getItems().stream()
				.filter(item -> "export-subject-snapshot".equals(item.getId())).findFirst().orElseThrow();
		MenuItem contributionExport = exportMenu.getItems().stream()
				.filter(item -> "export-assignment-contribution".equals(item.getId())).findFirst().orElseThrow();
		assertEquals("Export Working _Subject Snapshot...", subjectExport.getText());
		assertEquals("Export Assignment _Contribution...", contributionExport.getText());

		// No assignment exists in the ordinary application fixture.
		assertTrue(contributionExport.isDisable());

		// Legacy receipt export is deliberately absent.
		assertFalse(exportMenu.getItems().stream().anyMatch(item -> "export-import-receipt".equals(item.getId())));

		// Do not duplicate package commands under File.
		assertFalse(
				fileMenu.getItems().stream()
						.anyMatch(item -> item.getId() != null && (item.getId().contains("subject-snapshot")
								|| item.getId().contains("contributor-assignment")
								|| item.getId().contains("import-work-assignment")
								|| item.getId().contains("import-contribution"))));
		assertFalse(
				fileMenu.getItems().stream().anyMatch(item -> "file-review-subject-snapshots".equals(item.getId())));
		ComboBox<Subject> subjectPicker = robot.lookup("#curriculum-subject").queryAs(ComboBox.class);

		// Snapshot export is unavailable until a Working Subject
		// has been chosen.
		if (subjectPicker.getValue() == null) {
			assertTrue(subjectExport.isDisable());
		}
		Subject chemistry = subjectPicker.getItems().stream().filter(subject -> "Chemistry".equals(subject.getName()))
				.findFirst().orElseThrow();

		// Chemistry belongs to this local installation, so its
		// complete Subject snapshot can be exported.
		robot.interact(() -> subjectPicker.getSelectionModel().select(chemistry));
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> evaluateOnFx(robot, () -> !subjectExport.isDisable()));
		assertTrue(evaluateOnFx(robot, () -> !subjectExport.isDisable()));

		// Selecting an authoritative Subject does not issue or install
		// an assignment. Both Contribution operations remain unavailable.
		assertTrue(evaluateOnFx(robot, () -> importMenu.getItems().get(2).isDisable()));
		assertTrue(evaluateOnFx(robot, contributionExport::isDisable));
	}

	@Test
	void revisionExportDestinationAvoidsExistingExport() throws Exception {
		Subject chemistry = new Subject(500, "Chemistry");
		Path parent = Files.createTempDirectory("revision-destination-");
		Path first = (Path) invoke(application, "revisionOutputDestination",
				new Class<?>[] { Path.class, Subject.class, String.class, String.class }, parent, chemistry,
				"-revision", "");
		assertEquals(parent.resolve("chemistry-revision"), first);
		Files.createDirectories(first);
		Path second = (Path) invoke(application, "revisionOutputDestination",
				new Class<?>[] { Path.class, Subject.class, String.class, String.class }, parent, chemistry,
				"-revision", "");
		assertEquals(parent.resolve("chemistry-revision-2"), second);
	}

	@Test
	void revisionExportDoesNotStartWhenOneIsAlreadyRunning(FxRobot robot) throws Exception {
		Subject chemistry = selectWorkingSubject(robot);
		Path exportParent = Files.createTempDirectory("revision-ui-duplicate-");
		Path destination = exportParent.resolve("should-not-exist");
		setField(application, "revisionExportRunning", Boolean.TRUE);
		robot.interact(() -> {
			try {
				invoke(application, "startRevisionExport",
						new Class<?>[] { Stage.class, ApplicationConfig.class, Subject.class, Path.class,
								RevisionGroupingMode.class, Set.class },
						primaryStage, applicationConfig, chemistry, destination, null, null);
			} catch (Exception e) {
				throw new RuntimeException(e);
			}
		});
		assertFalse(Files.exists(destination));
		setField(application, "revisionExportRunning", Boolean.FALSE);
	}

	@Test
	void revisionHtmlDialogUsesAuthoritativeWorkingSubject(FxRobot robot) throws Exception {
		Subject chemistry = selectWorkingSubject(robot);
		assertEquals(chemistry, field(application, "workingSubject", Subject.class));
		MenuItem exportItem = field(application, "revisionExportMenuItem", MenuItem.class);

		// The export dialog is modal, so schedule the real menu action and leave the
		// test thread available to inspect it.
		Platform.runLater(exportItem::fire);
		waitForDialogShowing(robot, "Export Revision HTML");
		DialogPane dialog = showingDialogPane(robot, "Export Revision HTML");
		Node subjectControl = dialog.lookup("#revision-export-subject");
		assertTrue(subjectControl instanceof Label);
		assertEquals("Chemistry", ((Label) subjectControl).getText());

		// Existing export choices remain available while Subject itself is fixed.
		assertTrue(dialog.lookup("#revision-export-units") != null);
		assertTrue(dialog.lookup("#revision-export-grouping") != null);
		assertTrue(dialog.lookup("#revision-export-destination") != null);
		Node cancelNode = dialog.lookupButton(ButtonType.CANCEL);
		assertTrue(cancelNode instanceof Button);
		robot.interact(((Button) cancelNode)::fire);
		waitForDialogHidden(robot, "Export Revision HTML");
	}

	@Test
	void revisionHtmlExportRunsFromApplicationAndRestoresMenu(FxRobot robot) throws Exception {
		Path csv = Files.createTempDirectory("revision-html-diagnostics-").resolve("performance.csv");
		setField(application, "performanceRecorder", new PerformanceRecorder(true, csv));
		Subject chemistry = selectWorkingSubject(robot);
		Path exportParent = Files.createTempDirectory("revision-ui-export-");
		Path destination = exportParent.resolve("chemistry-revision");
		MenuItem exportItem = field(application, "revisionExportMenuItem", MenuItem.class);
		AtomicBoolean disabledWhileStarting = new AtomicBoolean();
		robot.interact(() -> {
			try {
				invoke(application, "startRevisionExport",
						new Class<?>[] { Stage.class, ApplicationConfig.class, Subject.class, Path.class,
								RevisionGroupingMode.class, Set.class },
						primaryStage, applicationConfig, chemistry, destination, null, null);
				disabledWhileStarting.set(exportItem.isDisable());
			} catch (Exception exception) {
				throw new RuntimeException(exception);
			}
		});
		assertTrue(disabledWhileStarting.get());

		// The completion dialog appears only after the
		// export has published its output and restored the menu.
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> {
			DialogPane dialog = showingDialogPane(robot, "Export Revision HTML");
			return dialog != null && dialog.getButtonTypes().contains(ButtonType.OK);
		});
		assertTrue(Files.isRegularFile(destination.resolve("index.html")));
		assertTrue(Files.isRegularFile(destination.resolve(Path.of("assets", "revision.css"))));
		DialogPane dialog = showingDialogPane(robot, "Export Revision HTML");
		assertEquals("Revision website exported successfully.", dialog.getHeaderText());
		assertTrue(
				dialog.getContentText().startsWith("Export location:\n" + destination + "\n\nApplicable questions:"));
		assertTrue(dialog.getContentText().contains("\nExportable questions:"));
		assertTrue(dialog.getContentText().contains("\nAwaiting question capture:"));
		assertTrue(dialog.getContentText().contains("\nQuestions without answers:"));
		assertTrue(dialog.getContentText().contains("\nShared context review flags:"));
		Node okNode = dialog.lookupButton(ButtonType.OK);
		assertTrue(okNode instanceof Button);
		robot.interact(((Button) okNode)::fire);
		waitForDialogHidden(robot, "Export Revision HTML");
		assertFalse(field(application, "revisionExportRunning", Boolean.class).booleanValue());
		assertFalse(exportItem.isDisable());
		assertExportDiagnostics(csv, "revision.html.export", "revision.html.export.work", true);
	}

	@Test
	void revisionHtmlExportWithoutCurrentSyllabusShowsUnavailableMessage(FxRobot robot) throws Exception {
		SqliteCurriculumWriter writer = new SqliteCurriculumWriter(new SqliteDatabase(databasePath));
		Subject newSubject = writer.insertSubject("Geography");
		setField(application, "workingSubject", newSubject);
		Platform.runLater(() -> {
			try {
				invoke(application, "showRevisionExportDialog", new Class<?>[] { Stage.class, ApplicationConfig.class },
						primaryStage, applicationConfig);
			} catch (Exception exception) {
				throw new RuntimeException(exception);
			}
		});
		waitForDialogShowing(robot, "Export Revision HTML");
		DialogPane unavailable = showingDialogPane(robot, "Export Revision HTML");
		assertEquals("Revision export is not available.", unavailable.getHeaderText());
		assertTrue(unavailable.getContentText().contains("Geography"));
		assertTrue(unavailable.getContentText().contains("no current syllabus version"));

		// The prerequisite message is reached before RevisionExportDialog is
		// constructed, so no export-specific controls can have been created.
		assertNull(unavailable.lookup("#revision-export-units"));
		Node okNode = unavailable.lookupButton(ButtonType.OK);
		assertTrue(okNode instanceof Button);
		robot.interact(((Button) okNode)::fire);
		waitForDialogHidden(robot, "Export Revision HTML");
	}

	@Test
	void revisionPdfExportRunsFromApplicationAndRestoresMenu(FxRobot robot) throws Exception {
		Path csv = Files.createTempDirectory("pdf-export-diagnostics-").resolve("performance.csv");
		setField(application, "performanceRecorder", new PerformanceRecorder(true, csv));
		Subject chemistry = selectWorkingSubject(robot);
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteCurriculumRepository curriculum = new SqliteCurriculumRepository(database);
		var syllabus = curriculum.findVersionsForSubject(chemistry).stream().filter(SyllabusVersion::isCurrent)
				.findFirst().orElseThrow();
		CurriculumNode classification = curriculum.findByCode(syllabus, "1.1.1").orElseThrow();
		SqliteExamWriter exams = new SqliteExamWriter(database);
		ExamBooklet booklet = new SqliteExamImporter(database, exams).importExam(chemistry, "QCAA", 2025,
				"Revision PDF test", "Paper 1", pdfDataRoot.relativize(examPdf).toString().replace('\\', '/'));
		new SqliteQuestionRepository(database).save(booklet, "1", "", 2,
				List.of(new QuestionRegion(booklet, 1, 0.0, 0.0, 1.0, 1.0)), classification, false);
		Path destination = Files.createTempDirectory("revision-pdf-ui-").resolve("chemistry-revision.pdf");
		MenuItem exportItem = field(application, "revisionPdfExportMenuItem", MenuItem.class);
		AtomicBoolean disabledWhileStarting = new AtomicBoolean();
		robot.interact(() -> {
			try {
				invoke(application, "startRevisionPdfExport",
						new Class<?>[] { Stage.class, ApplicationConfig.class, Subject.class, Path.class,
								RevisionGroupingMode.class, Set.class },
						primaryStage, applicationConfig, chemistry, destination, RevisionGroupingMode.DESCRIPTOR,
						Set.of(classification.getParent().getId()));
				disabledWhileStarting.set(exportItem.isDisable());
			} catch (Exception failure) {
				throw new RuntimeException(failure);
			}
		});
		assertTrue(disabledWhileStarting.get());
		WaitForAsyncUtils.waitFor(15, TimeUnit.SECONDS, () -> {
			DialogPane dialog = showingDialogPane(robot, "Export Revision PDF");
			return dialog != null && dialog.getButtonTypes().contains(ButtonType.OK);
		});
		DialogPane dialog = showingDialogPane(robot, "Export Revision PDF");
		assertEquals("Revision PDF exported successfully.", dialog.getHeaderText());
		assertTrue(Files.isRegularFile(destination));
		assertTrue(dialog.getContentText().contains("PDF file:\n" + destination));
		assertTrue(dialog.getContentText().contains("Exportable questions: 1"));
		assertTrue(dialog.getContentText().contains("Pages:"));
		assertFalse(field(application, "revisionPdfExportRunning", Boolean.class));
		assertFalse(exportItem.isDisable());
		try (PDDocument document = Loader.loadPDF(destination.toFile())) {
			assertTrue(document.getNumberOfPages() >= 2);
			String text = new PDFTextStripper().getText(document);
			assertTrue(text.contains("Question 1 (2 marks)"));
			assertTrue(text.contains("Answer not yet available."));
		}
		robot.interact(((Button) dialog.lookupButton(ButtonType.OK))::fire);
		waitForDialogHidden(robot, "Export Revision PDF");
		assertExportDiagnostics(csv, "revision.pdf.export", "revision.pdf.export.work", true);
	}

	@Test
	void revisionPdfMenuOpensSharedCurriculumSelector(FxRobot robot) throws Exception {
		MenuBar menuBar = robot.lookup(".menu-bar").queryAs(MenuBar.class);
		MenuItem exportItem = menuBar.getMenus().stream().flatMap(menu -> menu.getItems().stream())
				.filter(item -> "export-revision-pdf".equals(item.getId())).findFirst().orElseThrow();
		assertEquals("Revision _PDF...", exportItem.getText());
		assertTrue(exportItem.isDisable());
		Subject chemistry = selectWorkingSubject(robot);
		assertEquals(chemistry, field(application, "workingSubject", Subject.class));
		assertFalse(exportItem.isDisable());
		Platform.runLater(exportItem::fire);
		waitForDialogShowing(robot, "Export Revision PDF");
		DialogPane dialog = showingDialogPane(robot, "Export Revision PDF");
		Node subjectControl = dialog.lookup("#pdf-export-subject");
		assertTrue(subjectControl instanceof Label);
		assertEquals("Chemistry", ((Label) subjectControl).getText());
		assertTrue(dialog.lookup("#pdf-export-units") instanceof TreeView<?>);
		assertTrue(dialog.lookup("#pdf-export-grouping") instanceof ComboBox<?>);
		assertTrue(dialog.lookup("#pdf-export-destination") != null);
		robot.interact(((Button) dialog.lookupButton(ButtonType.CANCEL))::fire);
		waitForDialogHidden(robot, "Export Revision PDF");
	}

	@Test
	void revisionPdfSelectorLoadsOnceAcrossSelectionChanges(FxRobot robot) throws Exception {
		Path csv = Files.createTempDirectory("revision-selector-diagnostics-").resolve("performance.csv");
		setField(application, "performanceRecorder", new PerformanceRecorder(true, csv));
		Subject chemistry = selectWorkingSubject(robot);
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteCurriculumRepository curriculum = new SqliteCurriculumRepository(database);
		SqliteCurriculumWriter curriculumWriter = new SqliteCurriculumWriter(database);
		SyllabusVersion syllabus = curriculum.findVersionsForSubject(chemistry).stream()
				.filter(SyllabusVersion::isCurrent).findFirst().orElseThrow();
		CurriculumNode firstClassification = curriculum.findByCode(syllabus, "1.1.1").orElseThrow();
		Unit secondUnit = curriculumWriter.insertUnit(syllabus, "2", "Second Unit", 2);
		Topic secondTopic = curriculumWriter.insertTopic(secondUnit, "2.1", "Second Topic", 1);
		Subtopic broaderClassification = curriculumWriter.insertSubtopic(secondTopic, "2.1.1", "Broader classification",
				1);
		SqliteExamWriter exams = new SqliteExamWriter(database);
		ExamBooklet booklet = new SqliteExamImporter(database, exams).importExam(chemistry, "QCAA", 2025,
				"Revision selector test", "Paper 1", pdfDataRoot.relativize(examPdf).toString().replace('\\', '/'));
		SqliteQuestionRepository questions = new SqliteQuestionRepository(database);
		questions.save(booklet, "1", "", 2, List.of(new QuestionRegion(booklet, 1, 0.0, 0.0, 0.5, 1.0)),
				firstClassification, false);
		questions.save(booklet, "2", "", 2, List.of(new QuestionRegion(booklet, 1, 0.5, 0.0, 0.5, 1.0)),
				broaderClassification, false);
		MenuItem exportItem = field(application, "revisionPdfExportMenuItem", MenuItem.class);
		Platform.runLater(exportItem::fire);
		waitForDialogShowing(robot, "Export Revision PDF");
		DialogPane dialog = showingDialogPane(robot, "Export Revision PDF");
		@SuppressWarnings("unchecked")
		TreeView<CurriculumNode> tree = (TreeView<CurriculumNode>) dialog.lookup("#pdf-export-units");
		@SuppressWarnings("unchecked")
		ComboBox<RevisionGroupingMode> grouping = (ComboBox<RevisionGroupingMode>) dialog
				.lookup("#pdf-export-grouping");
		CheckBoxTreeItem<CurriculumNode> secondUnitItem = (CheckBoxTreeItem<CurriculumNode>) tree.getRoot()
				.getChildren().stream().filter(item -> item.getValue().getId() == secondUnit.getId()).findFirst()
				.orElseThrow();
		assertEquals(List.of(RevisionGroupingMode.SUBTOPIC), grouping.getItems());
		for (int iteration = 0; iteration < 3; iteration++) {
			robot.interact(() -> secondUnitItem.setSelected(false));
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
					() -> evaluateOnFx(robot, () -> grouping.getItems().contains(RevisionGroupingMode.DESCRIPTOR)));
			robot.interact(() -> secondUnitItem.setSelected(true));
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> evaluateOnFx(robot,
					() -> grouping.getItems().equals(List.of(RevisionGroupingMode.SUBTOPIC))));
		}
		robot.interact(((Button) dialog.lookupButton(ButtonType.CANCEL))::fire);
		waitForDialogHidden(robot, "Export Revision PDF");
		List<String[]> rows = Files.readAllLines(csv).stream().skip(1).map(line -> line.split(",", -1)).toList();
		assertEquals(1, rows.stream().filter(row -> row[3].equals("revision.selector.prepare")).count());
		assertEquals(1, rows.stream().filter(row -> row[3].equals("revision.selector.prepare.work")).count());
	}

	@Test
	void revisionScormDialogUsesAuthoritativeWorkingSubject(FxRobot robot) throws Exception {
		Subject chemistry = selectWorkingSubject(robot);
		assertEquals(chemistry, field(application, "workingSubject", Subject.class));
		MenuItem exportItem = field(application, "scormExportMenuItem", MenuItem.class);
		Platform.runLater(exportItem::fire);
		waitForDialogShowing(robot, "Export Revision SCORM");
		DialogPane dialog = showingDialogPane(robot, "Export Revision SCORM");
		Node subjectControl = dialog.lookup("#scorm-export-subject");
		assertTrue(subjectControl instanceof Label);
		assertEquals("Chemistry", ((Label) subjectControl).getText());
		assertTrue(dialog.lookup("#scorm-export-units") != null);
		assertTrue(dialog.lookup("#scorm-export-grouping") != null);
		assertTrue(dialog.lookup("#scorm-export-destination") != null);
		Node cancelNode = dialog.lookupButton(ButtonType.CANCEL);
		assertTrue(cancelNode instanceof Button);
		robot.interact(((Button) cancelNode)::fire);
		waitForDialogHidden(robot, "Export Revision SCORM");
	}

	@Test
	void revisionScormExportRunsFromApplicationAndRestoresMenu(FxRobot robot) throws Exception {
		Path csv = Files.createTempDirectory("revision-scorm-diagnostics-").resolve("performance.csv");
		setField(application, "performanceRecorder", new PerformanceRecorder(true, csv));
		Subject chemistry = selectWorkingSubject(robot);
		Path exportParent = Files.createTempDirectory("scorm-ui-export-");
		Path destination = exportParent.resolve("chemistry-revision-scorm.zip");
		MenuItem exportItem = field(application, "scormExportMenuItem", MenuItem.class);
		AtomicBoolean disabledWhileStarting = new AtomicBoolean();
		robot.interact(() -> {
			try {
				invoke(application, "startScormExport",
						new Class<?>[] { Stage.class, ApplicationConfig.class, Subject.class, Path.class,
								RevisionGroupingMode.class, Set.class },
						primaryStage, applicationConfig, chemistry, destination, null, null);
				disabledWhileStarting.set(exportItem.isDisable());
			} catch (Exception exception) {
				throw new RuntimeException(exception);
			}
		});
		assertTrue(disabledWhileStarting.get());
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> {
			DialogPane dialog = showingDialogPane(robot, "Export Revision SCORM");
			return dialog != null && dialog.getButtonTypes().contains(ButtonType.OK);
		});
		assertTrue(Files.isRegularFile(destination));
		assertTrue(Files.size(destination) > 0);
		DialogPane dialog = showingDialogPane(robot, "Export Revision SCORM");
		assertEquals("SCORM package exported successfully.", dialog.getHeaderText());
		assertTrue(dialog.getContentText().startsWith("SCORM ZIP:\n" + destination + "\n\nApplicable questions:"));
		assertTrue(dialog.getContentText().contains("\nExportable questions:"));
		assertTrue(dialog.getContentText().contains("\nAwaiting question capture:"));
		assertTrue(dialog.getContentText().contains("\nQuestions without answers:"));
		assertTrue(dialog.getContentText().contains("\nShared context review flags:"));
		Node okNode = dialog.lookupButton(ButtonType.OK);
		assertTrue(okNode instanceof Button);
		robot.interact(((Button) okNode)::fire);
		waitForDialogHidden(robot, "Export Revision SCORM");
		assertFalse(field(application, "scormExportRunning", Boolean.class).booleanValue());
		assertFalse(exportItem.isDisable());
		assertExportDiagnostics(csv, "revision.scorm.export", "revision.scorm.export.work", true);
	}

	@Test
	void revisionScormExportWithoutCurrentSyllabusShowsUnavailableMessage(FxRobot robot) throws Exception {
		SqliteCurriculumWriter writer = new SqliteCurriculumWriter(new SqliteDatabase(databasePath));
		Subject newSubject = writer.insertSubject("Geography");
		setField(application, "workingSubject", newSubject);
		Platform.runLater(() -> {
			try {
				invoke(application, "showScormExportDialog", new Class<?>[] { Stage.class, ApplicationConfig.class },
						primaryStage, applicationConfig);
			} catch (Exception exception) {
				throw new RuntimeException(exception);
			}
		});
		waitForDialogShowing(robot, "Export Revision SCORM");
		DialogPane unavailable = showingDialogPane(robot, "Export Revision SCORM");
		assertEquals("Revision export is not available.", unavailable.getHeaderText());
		assertTrue(unavailable.getContentText().contains("Geography"));
		assertTrue(unavailable.getContentText().contains("no current syllabus version"));
		assertNull(unavailable.lookup("#scorm-export-units"));
		Node okNode = unavailable.lookupButton(ButtonType.OK);
		assertTrue(okNode instanceof Button);
		robot.interact(((Button) okNode)::fire);
		waitForDialogHidden(robot, "Export Revision SCORM");
	}

	@Test
	void scormExportDestinationAvoidsExistingZip() throws Exception {
		Subject chemistry = new Subject(500, "Chemistry");
		Path parent = Files.createTempDirectory("scorm-destination-");
		Path first = (Path) invoke(application, "revisionOutputDestination",
				new Class<?>[] { Path.class, Subject.class, String.class, String.class }, parent, chemistry,
				"-revision-scorm", ".zip");
		assertEquals(parent.resolve("chemistry-revision-scorm.zip"), first);
		Files.writeString(first, "existing");
		Path second = (Path) invoke(application, "revisionOutputDestination",
				new Class<?>[] { Path.class, Subject.class, String.class, String.class }, parent, chemistry,
				"-revision-scorm", ".zip");
		assertEquals(parent.resolve("chemistry-revision-scorm-2.zip"), second);
	}

	@Test
	void scormExportDoesNotStartWhenOneIsAlreadyRunning(FxRobot robot) throws Exception {
		Subject chemistry = selectWorkingSubject(robot);
		Path exportParent = Files.createTempDirectory("scorm-ui-duplicate-");
		Path destination = exportParent.resolve("should-not-exist.zip");
		MenuItem exportItem = field(application, "scormExportMenuItem", MenuItem.class);
		AtomicBoolean disabledAfterAttempt = new AtomicBoolean();
		setField(application, "scormExportRunning", Boolean.TRUE);
		robot.interact(() -> {
			try {
				invoke(application, "startScormExport",
						new Class<?>[] { Stage.class, ApplicationConfig.class, Subject.class, Path.class,
								RevisionGroupingMode.class, Set.class },
						primaryStage, applicationConfig, chemistry, destination, null, null);
				disabledAfterAttempt.set(exportItem.isDisable());
			} catch (Exception e) {
				throw new RuntimeException(e);
			}
		});
		assertFalse(disabledAfterAttempt.get());
		assertFalse(Files.exists(destination));
		assertTrue(field(application, "scormExportRunning", Boolean.class).booleanValue());
		setField(application, "scormExportRunning", Boolean.FALSE);
	}

	@Override
	@Start
	void start(Stage stage) throws Exception {
		super.start(stage);
	}

	@ParameterizedTest
	@CsvSource({ "Export location:, chemistry-revision", "SCORM ZIP:, chemistry-revision-scorm.zip" })
	void successStatisticsRetainUniqueQuestionMeanings(String locationLabel, String name) throws Exception {
		Constructor<RevisionCorpusStatistics> constructor = RevisionCorpusStatistics.class.getDeclaredConstructor(
				int.class, int.class, int.class, int.class, int.class, int.class, int.class, Set.class, Map.class);
		constructor.setAccessible(true);

		// Placements deliberately differ from unique Questions.
		// Overlapping withheld Questions must be counted only once.
		RevisionCorpusStatistics statistics = constructor.newInstance(20, 9, 7, 2, 5, 4, 3,
				Set.of(101L, 102L, 103L, 104L, 105L, 106L),
				Map.of(1L, Set.of(101L, 102L, 103L, 104L), 2L, Set.of(103L, 104L, 105L, 106L)));
		Path destination = Path.of(name).toAbsolutePath();
		String message = (String) invoke(application, "revisionExportSuccessMessage",
				new Class<?>[] { String.class, Path.class, RevisionCorpusStatistics.class }, locationLabel, destination,
				statistics);
		assertEquals("""
				%s
				%s

				Applicable questions: 9
				Exportable questions: 7
				Withheld for mock examinations: 6
				Awaiting question capture: 2
				Questions without answers: 4
				Shared context review flags: 3

				Mock reservation protection uses this installation's records.
				Finalise mock examinations before generating revision resources.
				Previously distributed resources cannot be recalled automatically.
				""".formatted(locationLabel, destination), message);
	}

	private Subject selectWorkingSubject(FxRobot robot) throws Exception {
		ComboBox<Subject> subjects = comboBox(robot, "#curriculum-subject");
		Subject chemistry = subjects.getItems().stream().filter(subject -> "Chemistry".equals(subject.getName()))
				.findFirst().orElseThrow();

		// Use the real Dashboard transition and wait for its asynchronous permission
		// refresh.
		robot.interact(() -> subjects.getSelectionModel().select(chemistry));
		MenuItem html = field(application, "revisionExportMenuItem", MenuItem.class);
		MenuItem scorm = field(application, "scormExportMenuItem", MenuItem.class);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> evaluateOnFx(robot, () -> !html.isDisable() && !scorm.isDisable()));
		assertEquals(chemistry, field(application, "workingSubject", Subject.class));
		return chemistry;
	}
}
