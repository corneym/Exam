package au.edu.eq.questionbank.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.TimeUnit;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testfx.api.FxRobot;
import org.testfx.framework.junit5.Start;
import org.testfx.util.WaitForAsyncUtils;

import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumRepository;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumWriter;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.ui.audit.CorpusDashboardPane;
import au.edu.eq.questionbank.ui.curriculum.CurriculumSelectorPane;
import javafx.application.Platform;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DialogPane;
import javafx.scene.control.TableView;
import javafx.stage.Stage;

@Tag("ui")
@Tag("workflow-ui")
class SubjectDeletionWorkflowTest extends QuestionBankApplicationUiTestBase {

	@Override
	@Start
	void start(Stage stage) throws Exception {
		super.start(stage, false);
	}

	@Test
	void cancellationPreservesSubjectAndCreatesNoDeletionEvidence(FxRobot robot) throws Exception {
		prepare(robot);
		DialogPane confirmation = openConfirmation(robot);
		robot.interact(() -> ((Button) confirmation.lookupButton(ButtonType.CANCEL)).fire());
		assertEquals(2, new SqliteCurriculumRepository(new SqliteDatabase(databasePath)).findAllSubjects().size());
		assertEquals(0, deletionCount());
		robot.interact(() -> assertEquals("Biology", comboBox(robot, "#curriculum-subject").getValue().toString()));
	}

	@Test
	void deletionRefreshesChoicesAndDashboardIncludingLastSubject(FxRobot robot) throws Exception {
		prepare(robot);
		deleteAndAwait(robot);
		assertNull(field(application, "corpusDashboardPane", CorpusDashboardPane.class));
		assertTrue(robot.lookup("#corpus-dashboard-exams").queryAll().isEmpty());
		ComboBox<Subject> subjects = comboBox(robot, "#curriculum-subject");
		robot.interact(() -> {
			assertEquals(1, subjects.getItems().size());
			assertEquals("Physics", subjects.getItems().getFirst().getName());
			subjects.getSelectionModel().selectFirst();
		});
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> evaluateOnFx(robot, () -> !robot.lookup("#delete-subject").queryButton().isDisabled()));
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> evaluateOnFx(robot, () -> {
			var node = primaryStage.getScene().getRoot().lookup("#corpus-dashboard-exams");
			return node instanceof TableView<?> table && table.getItems().isEmpty();
		}));
		deleteAndAwait(robot);
		robot.interact(() -> {
			assertTrue(subjects.getItems().isEmpty());
			assertNull(subjects.getValue());
			assertTrue(robot.lookup("#delete-subject").queryButton().isDisabled());
		});
		assertEquals(2, deletionCount());
		assertNull(field(application, "workingSubject", Subject.class));
		assertNull(field(application, "corpusDashboardPane", CorpusDashboardPane.class));
		assertTrue(new SqliteCurriculumRepository(new SqliteDatabase(databasePath)).findAllSubjects().isEmpty());
	}

	private void prepare(FxRobot robot) throws Exception {
		var writer = new SqliteCurriculumWriter(new SqliteDatabase(databasePath));
		Subject biology = writer.insertSubject("Biology");
		writer.insertSubject("Physics");
		try (var connection = new SqliteDatabase(databasePath).openConnection();
				var statement = connection.createStatement()) {
			statement.execute("INSERT INTO exam_providers (id, provider_name) VALUES (1, 'Synthetic provider')");
			statement.execute("INSERT INTO exams (subject_id, provider_id, exam_year, exam_name) VALUES ("
					+ biology.getId() + ", 1, 2026, 'Synthetic exam')");
		}
		var selector = field(application, "curriculumSelectorPane", CurriculumSelectorPane.class);
		robot.interact(() -> {
			selector.refreshSubjects();
			selector.selectSubject(biology);
		});
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> evaluateOnFx(robot, () -> !robot.lookup("#delete-subject").queryButton().isDisabled()));
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> evaluateOnFx(robot, () -> {
			var node = primaryStage.getScene().getRoot().lookup("#corpus-dashboard-exams");
			return node instanceof TableView<?> table && table.getItems().size() == 1;
		}));
	}

	private DialogPane openConfirmation(FxRobot robot) throws Exception {
		Button button = robot.lookup("#delete-subject").queryButton();
		Platform.runLater(button::fire);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> !robot.lookup("#delete-subject-confirmation").queryAll().isEmpty());
		return robot.lookup("#delete-subject-confirmation").queryAs(DialogPane.class);
	}

	private void deleteAndAwait(FxRobot robot) throws Exception {
		DialogPane confirmation = openConfirmation(robot);
		robot.interact(() -> {
			ButtonType action = confirmation.getButtonTypes().stream()
					.filter(type -> type.getButtonData() == ButtonBar.ButtonData.OK_DONE).findFirst().orElseThrow();
			((Button) confirmation.lookupButton(action)).fire();
		});
		WaitForAsyncUtils.waitFor(30, TimeUnit.SECONDS, () -> !robot.lookup("#subject-deleted").queryAll().isEmpty());
		DialogPane success = robot.lookup("#subject-deleted").queryAs(DialogPane.class);
		robot.interact(() -> ((Button) success.lookupButton(ButtonType.OK)).fire());
		assertFalse(field(application, "packageImportInProgress", Boolean.class));
	}

	private int deletionCount() throws Exception {
		try (var connection = new SqliteDatabase(databasePath).openConnection();
				var statement = connection.createStatement();
				var rows = statement.executeQuery("SELECT COUNT(*) FROM subject_deletions")) {
			rows.next();
			return rows.getInt(1);
		}
	}
}
