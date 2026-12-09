package au.edu.eq.questionbank.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testfx.api.FxRobot;
import org.testfx.framework.junit5.Start;
import org.testfx.util.WaitForAsyncUtils;

import au.edu.eq.questionbank.ApplicationConfig;
import au.edu.eq.questionbank.ManagedDataLayout;
import au.edu.eq.questionbank.model.Exam;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumWriter;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.ui.curriculum.CurriculumSelectorPane;
import au.edu.eq.questionbank.ui.exam.ExamAssetsPane;
import au.edu.eq.questionbank.ui.exam.ExamMetadataPane;
import au.edu.eq.questionbank.ui.pdf.PdfWorkspacePane;
import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DialogPane;
import javafx.scene.control.MenuBar;
import javafx.scene.control.TableView;
import javafx.stage.Stage;

@Tag("ui")
@Tag("workflow-ui")
class ExamDeletionWorkflowTest extends QuestionBankApplicationUiTestBase {

	private Path optionsFile;
	private ExamAssetsPane assets;

	@Override
	public void prepareFixture(UiLifecycleTrace trace) throws Exception {
		super.prepareFixture(trace);
		optionsFile = applicationConfig.dataRoot().resolve("deletion-options.properties");
		ApplicationConfig.saveDataRoot(optionsFile, applicationConfig.dataRoot());
	}

	@Override
	@Start
	void start(Stage stage) throws Exception {
		super.start(stage);
		setField(application, "applicationPropertiesFile", optionsFile);
	}

	@Override
	boolean seedCurriculum() {
		return false;
	}

	@Test
	void optionsSaveCancelAndRestartKeepExamAndSubjectArmingIndependent(FxRobot robot) throws Exception {
		prepare(robot, 1);
		String saved = Files.readString(optionsFile);
		assertFalse(field(application, "examDeletionEnabled", Boolean.class));
		option(robot, true, false);
		assertFalse(field(application, "examDeletionEnabled", Boolean.class));
		option(robot, true, true);
		robot.interact(() -> assertTrue(deleteButton().isVisible()));
		assertFalse(field(application, "subjectDeletionEnabled", Boolean.class));
		option(robot, false, false);
		assertTrue(field(application, "examDeletionEnabled", Boolean.class));
		option(robot, false, true);
		robot.interact(() -> assertFalse(deleteButton().isVisible()));
		option(robot, true, true);
		assertEquals(saved, Files.readString(optionsFile));
		robot.interact(() -> {
			try {
				application.stop();
				primaryStage.hide();
				application = new QuestionBankApplication();
				setField(application, "applicationPropertiesFile", optionsFile);
				invoke(application, "startApplication", new Class<?>[] { Stage.class, ApplicationConfig.class },
						primaryStage, ApplicationConfig.load(optionsFile));
				assertFalse(field(application, "examDeletionEnabled", Boolean.class));
			} catch (Exception failure) {
				throw new AssertionError(failure);
			}
		});
		assertEquals(saved, Files.readString(optionsFile));
	}

	@Test
	void invocationTargetsCurrentSelectionAndCancellationDisarms(FxRobot robot) throws Exception {
		prepare(robot, 2);
		option(robot, true, true);
		robot.interact(() -> examBox().getSelectionModel().selectLast());
		var confirmation = invokeDeletion(robot);
		robot.interact(() -> {
			assertTrue(confirmation.getHeaderText().contains("Biology"));
			assertTrue(confirmation.getHeaderText().contains("Synthetic provider"));
			assertTrue(confirmation.getHeaderText().contains("2025"));
			assertTrue(confirmation.getHeaderText().contains("Synthetic 2025"));
			assertFalse(deleteButton().isVisible());
			((Button) confirmation.lookupButton(ButtonType.CANCEL)).fire();
		});
		assertFalse(field(application, "examDeletionEnabled", Boolean.class));
		assertEquals(2, count("exams"));
		assertEquals(0, count("exam_deletions"));
		option(robot, true, true);
		robot.interact(() -> assertTrue(deleteButton().isVisible()));
	}

	@Test
	void failedBackupPreservesExamAndDisarms(FxRobot robot) throws Exception {
		prepare(robot, 1);
		Files.writeString(applicationConfig.dataRoot().resolve("backups"), "blocked");
		option(robot, true, true);
		confirm(robot, invokeDeletion(robot));
		waitForDialogShowing(robot, "Exam Deletion");
		var error = showingDialogPane(robot, "Exam Deletion");
		robot.interact(() -> {
			assertEquals("The Exam could not be deleted.", error.getHeaderText());
			((Button) error.lookupButton(ButtonType.OK)).fire();
		});
		assertFalse(field(application, "examDeletionEnabled", Boolean.class));
		assertEquals(1, count("exams"));
		assertEquals(0, count("exam_deletions"));
	}

	@Test
	void staleConfirmationFailsWithoutDeletingReplacementMetadata(FxRobot robot) throws Exception {
		prepare(robot, 1);
		option(robot, true, true);
		var confirmation = invokeDeletion(robot);
		try (var connection = new SqliteDatabase(databasePath).openConnection();
				var statement = connection.createStatement()) {
			statement.execute("UPDATE exams SET exam_name='Renamed after confirmation'");
		}
		confirm(robot, confirmation);
		waitForDialogShowing(robot, "Exam Deletion");
		var error = showingDialogPane(robot, "Exam Deletion");
		robot.interact(() -> ((Button) error.lookupButton(ButtonType.OK)).fire());
		assertEquals(1, count("exams"));
		assertEquals(0, count("exam_deletions"));
		assertFalse(field(application, "examDeletionEnabled", Boolean.class));
	}

	@Test
	void deletionRefreshesDashboardClearsCaptureAndLeavesLastSubjectUsable(FxRobot robot) throws Exception {
		prepare(robot, 2);
		deleteAndAwait(robot, 1);
		assertEquals(1, count("exams"));
		openAssets(robot);
		deleteAndAwait(robot, 0);
		assertEquals(0, count("exams"));
		assertEquals(1, count("subjects"));
		assertEquals(2, count("exam_deletions"));
		Subject selectedSubject = field(application, "workingSubject", Subject.class);
		ExamMetadataPane metadata = field(application, "examMetadataPane", ExamMetadataPane.class);
		robot.interact(() -> {
			assertEquals("Biology", selectedSubject.getName());
			assertNull(metadata.getBooklet());
		});
		new SqliteDatabase(databasePath).initialiseSchema();
		assertEquals(0, count("exams"));
		openAssets(robot);
		robot.interact(() -> {
			assertTrue(examBox().getItems().isEmpty());
			assertFalse(deleteButton().isVisible());
		});
	}

	@Test
	void missingSelectionAndBusyInvocationConsumeArming(FxRobot robot) throws Exception {
		prepare(robot, 1);
		option(robot, true, true);
		robot.interact(() -> invokeDeletionDirectly(null));
		assertFalse(field(application, "examDeletionEnabled", Boolean.class));
		option(robot, true, true);
		setField(application, "packageImportInProgress", true);
		try {
			robot.interact(() -> invokeDeletionDirectly(examBox().getValue()));
		} finally {
			setField(application, "packageImportInProgress", false);
		}
		assertFalse(field(application, "examDeletionEnabled", Boolean.class));
		assertEquals(0, count("exam_deletions"));
	}

	@Test
	void populatedExamReleasesDisplayedPdfAndRefreshesPersistedCapture(FxRobot robot) throws Exception {
		prepare(robot, 1);
		Subject subject = field(application, "workingSubject", Subject.class);
		Exam exam = evaluateExam(robot);
		var layout = new ManagedDataLayout(applicationConfig.dataRoot());
		Path root = layout.examDirectory(subject.getName(), exam.getProvider().getName(), exam.getYear(),
				exam.getName());
		Files.createDirectories(root);
		Path managedPdf = root.resolve("synthetic.pdf");
		try (var document = new PDDocument()) {
			document.addPage(new PDPage());
			document.save(managedPdf.toFile());
		}
		try (var connection = new SqliteDatabase(databasePath).openConnection();
				var statement = connection.createStatement()) {
			statement.execute("INSERT INTO syllabus_versions(id,subject_id,syllabus_name,is_current) VALUES (1,"
					+ subject.getId() + ",'2026',1)");
			statement.execute(
					"INSERT INTO curriculum_nodes(id,syllabus_version_id,curriculum_code,curriculum_name,curriculum_level,display_order) VALUES (1,1,'U1','Unit','UNIT',0)");
			try (var insert = connection
					.prepareStatement("INSERT INTO source_documents(id,relative_path) VALUES (1,?)")) {
				insert.setString(1, layout.relativePath(managedPdf));
				insert.executeUpdate();
			}
			statement.execute(
					"INSERT INTO exam_booklets(id,exam_id,source_document_id,booklet_name,question_format) VALUES (1,"
							+ exam.getId() + ",1,'Paper 1','WRITTEN_RESPONSE'),(2," + exam.getId()
							+ ",1,'Paper 2','WRITTEN_RESPONSE')");
			statement.execute(
					"INSERT INTO questions(id,booklet_id,classification_node_id,question_code,question_text,marks,shared_context_capture_required) VALUES (1,1,1,'1','Synthetic question',2,0)");
			statement.execute("INSERT INTO question_regions VALUES (1,0,1,1,0.1,0.1,0.5,0.5)");
		}
		openAssets(robot);
		robot.interact(() -> ((Button) assets.lookup("#exam-assets-question-view-1")).fire());
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> evaluateOnFx(robot,
				() -> pdfWorkspace().getDisplayedDocument() == PdfWorkspacePane.DocumentMode.VIEWER));
		option(robot, true, true);
		confirm(robot, invokeDeletion(robot));
		WaitForAsyncUtils.waitFor(30, TimeUnit.SECONDS, () -> !robot.lookup("#exam-deleted").queryAll().isEmpty());
		var success = robot.lookup("#exam-deleted").queryAs(DialogPane.class);
		robot.interact(() -> {
			assertFalse(success.getContentText().contains("cleanup is pending"));
			((Button) success.lookupButton(ButtonType.OK)).fire();
			assertNull(examMetadataPane().getBooklet());
			assertNull(pdfWorkspace().getExamPdfSession());
		});
		awaitDashboard(robot, 0);
		assertEquals(0, count("questions"));
		assertEquals(0, count("question_regions"));
		assertEquals(1, count("curriculum_nodes"));
		assertFalse(Files.exists(managedPdf));
	}

	private Exam evaluateExam(FxRobot robot) {
		var selected = new AtomicReference<Exam>();
		robot.interact(() -> selected.set(examBox().getValue()));
		return selected.get();
	}

	private void invokeDeletionDirectly(Exam exam) {
		try {
			invoke(application, "deleteSelectedExam", new Class<?>[] { Exam.class }, exam);
		} catch (Exception failure) {
			throw new AssertionError(failure);
		}
	}

	private void prepare(FxRobot robot, int exams) throws Exception {
		assets = field(application, "examAssetsPane", ExamAssetsPane.class);
		var db = new SqliteDatabase(databasePath);
		Subject subject = new SqliteCurriculumWriter(db).insertSubject("Biology");
		try (var connection = db.openConnection(); var statement = connection.createStatement()) {
			statement.execute("INSERT INTO exam_providers(id,provider_name) VALUES (1,'Synthetic provider')");
			for (int i = 0; i < exams; i++) {
				int year = 2025 + i;
				statement.execute("INSERT INTO exams(subject_id,provider_id,exam_year,exam_name) VALUES ("
						+ subject.getId() + ",1," + year + ",'Synthetic " + year + "')");
			}
		}
		var selector = field(application, "curriculumSelectorPane", CurriculumSelectorPane.class);
		robot.interact(() -> {
			selector.refreshSubjects();
			selector.selectSubject(subject);
		});
		awaitDashboard(robot, exams);
		openAssets(robot);
	}

	private void openAssets(FxRobot robot) {
		robot.interact(() -> {
			try {
				invoke(application, "showExamAssetsMode", new Class<?>[] {});
			} catch (Exception failure) {
				throw new AssertionError(failure);
			}
		});
	}

	private void awaitDashboard(FxRobot robot, int count) throws Exception {
		WaitForAsyncUtils.waitFor(20, TimeUnit.SECONDS, () -> evaluateOnFx(robot, () -> {
			var node = primaryStage.getScene().getRoot().lookup("#corpus-dashboard-exams");
			return node instanceof TableView<?> table && table.getItems().size() == count;
		}));
	}

	private void deleteAndAwait(FxRobot robot, int remaining) throws Exception {
		option(robot, true, true);
		confirm(robot, invokeDeletion(robot));
		WaitForAsyncUtils.waitFor(30, TimeUnit.SECONDS, () -> !robot.lookup("#exam-deleted").queryAll().isEmpty());
		var success = robot.lookup("#exam-deleted").queryAs(DialogPane.class);
		robot.interact(() -> ((Button) success.lookupButton(ButtonType.OK)).fire());
		awaitDashboard(robot, remaining);
		assertFalse(field(application, "examDeletionEnabled", Boolean.class));
	}

	private DialogPane invokeDeletion(FxRobot robot) throws Exception {
		Platform.runLater(() -> deleteButton().fire());
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> !robot.lookup("#delete-exam-confirmation").queryAll().isEmpty());
		return robot.lookup("#delete-exam-confirmation").queryAs(DialogPane.class);
	}

	private void confirm(FxRobot robot, DialogPane pane) {
		robot.interact(() -> {
			var action = pane.getButtonTypes().stream().filter(t -> t.getButtonData() == ButtonBar.ButtonData.OK_DONE)
					.findFirst().orElseThrow();
			((Button) pane.lookupButton(action)).fire();
		});
	}

	private void option(FxRobot robot, boolean selected, boolean save) {
		Platform.runLater(() -> ((MenuBar) primaryStage.getScene().getRoot().lookup(".menu-bar")).getMenus().getFirst()
				.getItems().stream().filter(item -> "Op_tions...".equals(item.getText())).findFirst().orElseThrow()
				.fire());
		waitForDialogShowing(robot, "Options");
		var options = showingDialogPane(robot, "Options");
		robot.interact(() -> {
			((CheckBox) options.lookup("#exam-deletion-enabled")).setSelected(selected);
			var action = save
					? options.getButtonTypes().stream().filter(t -> t.getButtonData() == ButtonBar.ButtonData.OK_DONE)
							.findFirst().orElseThrow()
					: ButtonType.CANCEL;
			((Button) options.lookupButton(action)).fire();
		});
		waitForDialogHidden(robot, "Options");
	}

	private Button deleteButton() {
		return (Button) assets.lookup("#delete-exam");
	}

	@SuppressWarnings("unchecked")
	private ComboBox<Exam> examBox() {
		return (ComboBox<Exam>) assets.lookup("#exam-assets-exam");
	}

	private int count(String table) throws Exception {
		try (var connection = new SqliteDatabase(databasePath).openConnection();
				var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
			rows.next();
			return rows.getInt(1);
		}
	}
}
