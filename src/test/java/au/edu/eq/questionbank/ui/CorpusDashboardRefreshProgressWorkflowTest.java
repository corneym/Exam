package au.edu.eq.questionbank.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.testfx.api.FxRobot;
import org.testfx.framework.junit5.Start;
import org.testfx.util.WaitForAsyncUtils;

import au.edu.eq.questionbank.ManagedDataLayout;
import au.edu.eq.questionbank.model.Exam;
import au.edu.eq.questionbank.model.ExamBooklet;
import au.edu.eq.questionbank.model.ExamBookletQuestionFormat;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.repository.assessment.QuestionRepository;
import au.edu.eq.questionbank.repository.assessment.SqliteExamWriter;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumRepository;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.service.audit.BookletCorpusStatus;
import au.edu.eq.questionbank.service.audit.ExamCorpusStatus;
import au.edu.eq.questionbank.ui.audit.CorpusDashboardPane;
import au.edu.eq.questionbank.ui.capture.AnswerCapturePane;
import javafx.concurrent.Task;
import javafx.scene.Node;
import javafx.scene.control.Button;
import javafx.scene.control.ComboBox;
import javafx.scene.control.TableView;
import javafx.stage.Stage;

@Tag("ui")
@Tag("workflow-ui")
class CorpusDashboardRefreshProgressWorkflowTest extends QuestionBankApplicationUiTestBase {

	@Test
	void backgroundAndPublicationFailuresRemainRestrictedAndAllowRetry(FxRobot robot) throws Exception {
		DashboardFixture fixture = prepareDashboard(robot);
		QuestionRepository original = repository();
		try {
			installRepository((QuestionRepository) Proxy.newProxyInstance(QuestionRepository.class.getClassLoader(),
					new Class<?>[] { QuestionRepository.class }, (_, method, arguments) -> {
						if (method.getName().equals("findAll")) {
							throw new IllegalStateException("Controlled background refresh failure");
						}
						return invokeRepository(original, method, arguments);
					}));
			Throwable backgroundFailure = beginRefresh().get(15, TimeUnit.SECONDS);
			assertInstanceOf(IllegalStateException.class, backgroundFailure);
			robot.interact(() -> assertRestricted(fixture));
			installRepository(original);
			assertNull(beginRefresh().get(15, TimeUnit.SECONDS));
			robot.interact(() -> assertReady(fixture));

			// Hold the background load before deliberately inducing a
			// failure in the actual JavaFX authority-publication path.
			LoadGate gate = new LoadGate(workers);
			AnswerCapturePane answerPane = field(application, "answerCapturePane", AnswerCapturePane.class);
			try {
				installRepository(gatedRepository(original, gate));
				CompletableFuture<Throwable> publication = beginRefresh();
				gate.awaitEntered();
				onFx(() -> {
					setField(application, "answerCapturePane", null);
					return null;
				});
				gate.release();
				assertInstanceOf(RuntimeException.class, publication.get(15, TimeUnit.SECONDS));
				robot.interact(() -> assertRestricted(fixture));
			} finally {
				gate.release();
				onFx(() -> {
					setField(application, "answerCapturePane", answerPane);
					return null;
				});
			}
			installRepository(original);
			assertNull(beginRefresh().get(15, TimeUnit.SECONDS));
			robot.interact(() -> assertReady(fixture));
		} finally {
			installRepository(original);
		}
	}

	@Test
	void cancellationAndNavigationReleaseProgressWithoutRestoringAuthority(FxRobot robot) throws Exception {
		DashboardFixture fixture = prepareDashboard(robot);
		QuestionRepository original = repository();
		LoadGate cancelled = new LoadGate(workers);
		LoadGate abandoned = new LoadGate(workers);
		try {
			installRepository(gatedRepository(original, cancelled, abandoned));
			CompletableFuture<Throwable> cancellation = beginRefresh();
			cancelled.awaitEntered();
			await(() -> fixture.progress().isVisible());
			onFx(() -> {
				Task<?> task = field(application, "corpusDashboardRefreshTask", Task.class);
				assertTrue(task.cancel());
				return null;
			});
			assertInstanceOf(CancellationException.class, cancellation.get(15, TimeUnit.SECONDS));
			robot.interact(() -> assertRestricted(fixture));
			cancelled.release();
			CompletableFuture<Throwable> navigation = beginRefresh();
			abandoned.awaitEntered();
			await(() -> fixture.progress().isVisible());
			onFx(() -> {
				Node captureWorkspace = field(application, "captureWorkspaceModePane", Node.class);
				invoke(application, "setWorkspaceMode", new Class<?>[] { Node.class }, captureWorkspace);
				assertFalse(fixture.progress().isPending());
				assertFalse(fixture.progress().isVisible());
				return null;
			});
			assertInstanceOf(CancellationException.class, navigation.get(15, TimeUnit.SECONDS));
			abandoned.release();
			installRepository(original);

			// Use the production Dashboard return route, which must
			// obtain fresh authority rather than reuse abandoned work.
			onFx(() -> {
				invoke(application, "refreshAndShowCorpusDashboardHome", new Class<?>[0]);
				return null;
			});
			await(() -> !fixture.progress().isPending() && !fixture.capture().isDisabled()
					&& !fixture.manage().isDisabled());
			robot.interact(() -> assertReady(fixture));
		} finally {
			cancelled.release();
			abandoned.release();
			installRepository(original);
		}
	}

	@Test
	void overlappingRefreshesPreserveCurrentOwnershipSelectionAndOtherBusyState(FxRobot robot) throws Exception {
		DashboardFixture fixture = prepareDashboard(robot);
		QuestionRepository original = repository();
		LoadGate first = new LoadGate(workers);
		LoadGate second = new LoadGate(workers);
		LoadGate third = new LoadGate(workers);
		ApplicationBusyOverlay overlay = field(application, "applicationBusyOverlay", ApplicationBusyOverlay.class);
		long overlayRequest = 0L;
		try {
			installRepository(gatedRepository(original, first, second, third));
			CompletableFuture<Throwable> oldest = beginRefresh();
			first.awaitEntered();
			await(() -> fixture.progress().isVisible());
			robot.interact(() -> {
				assertTrue(fixture.progress().isPending());
				assertTrue(fixture.capture().isDisabled());
				assertTrue(fixture.manage().isDisabled());
			});
			CompletableFuture<Throwable> middle = beginRefresh();
			second.awaitEntered();
			CompletableFuture<Throwable> latest = beginRefresh();
			third.awaitEntered();
			long latestGeneration = onFx(() -> field(application, "corpusDashboardRefreshGeneration", Long.class));

			// Complete the middle request while its successor is pending.
			second.release();
			assertInstanceOf(CancellationException.class, middle.get(15, TimeUnit.SECONDS));
			robot.interact(() -> {
				assertTrue(fixture.progress().owns(latestGeneration));
				assertTrue(fixture.progress().isVisible());
				assertTrue(fixture.capture().isDisabled());
				assertTrue(fixture.manage().isDisabled());
			});

			// Another application operation owns a separate busy overlay.
			overlayRequest = onFx(() -> overlay.begin("Independent operation"));
			assertTrue(overlayRequest > 0);
			third.release();
			assertNull(latest.get(15, TimeUnit.SECONDS));
			long ownedOverlayRequest = overlayRequest;
			robot.interact(() -> {
				assertFalse(fixture.progress().isPending());
				assertFalse(fixture.progress().isVisible());
				assertTrue(overlay.owns(ownedOverlayRequest));
			});

			// Complete the oldest request after the latest one has
			// already published. It cannot restore obsolete state.
			first.release();
			assertInstanceOf(CancellationException.class, oldest.get(15, TimeUnit.SECONDS));
			robot.interact(() -> {
				assertTrue(overlay.owns(ownedOverlayRequest));
				assertFalse(fixture.progress().isPending());
				assertFalse(fixture.progress().isVisible());
				overlay.finish(ownedOverlayRequest);
				assertReady(fixture);
			});
		} finally {
			first.release();
			second.release();
			third.release();
			long ownedOverlayRequest = overlayRequest;
			robot.interact(() -> overlay.finish(ownedOverlayRequest));
			installRepository(original);
		}
	}

	@Test
	void shutdownInvalidatesPendingRefreshAndSuppressesLateCompletion(FxRobot robot) throws Exception {
		DashboardFixture fixture = prepareDashboard(robot);
		QuestionRepository original = repository();
		LoadGate gate = new LoadGate(workers);
		try {
			installRepository(gatedRepository(original, gate));
			CompletableFuture<Throwable> completion = beginRefresh();
			gate.awaitEntered();
			await(() -> fixture.progress().isVisible());
			Task<?> task = onFx(() -> field(application, "corpusDashboardRefreshTask", Task.class));
			onFx(() -> {
				invoke(application, "stopCorpusDashboardRefreshes", new Class<?>[0]);
				assertFalse(fixture.progress().isPending());
				assertFalse(fixture.progress().isVisible());
				assertTrue(task.isCancelled());
				return null;
			});
			gate.release();
			WaitForAsyncUtils.waitForFxEvents();
			robot.interact(() -> {
				assertFalse(completion.isDone());
				assertRestricted(fixture);
			});
		} finally {
			gate.release();
			installRepository(original);
		}
	}

	@Start
	@Override
	void start(Stage stage) throws Exception {
		super.start(stage);
	}

	@Test
	@SuppressWarnings("unchecked")
	void subjectChangeSupersedesPendingDashboardRefresh(FxRobot robot) throws Exception {
		DashboardFixture fixture = prepareDashboard(robot);
		QuestionRepository original = repository();
		LoadGate chemistry = new LoadGate(workers);
		LoadGate physics = new LoadGate(workers);
		try {
			installRepository(gatedRepository(original, chemistry, physics));
			CompletableFuture<Throwable> obsolete = beginRefresh();
			chemistry.awaitEntered();
			await(() -> fixture.progress().isVisible());
			Subject physicsSubject = new SqliteCurriculumRepository(new SqliteDatabase(databasePath)).findAllSubjects()
					.stream().filter(subject -> "Physics".equals(subject.getName())).findFirst().orElseThrow();
			ComboBox<Subject> subjects = onFx(
					() -> (ComboBox<Subject>) primaryStage.getScene().getRoot().lookup("#curriculum-subject"));
			robot.interact(() -> subjects.getSelectionModel().select(physicsSubject));
			physics.awaitEntered();
			robot.interact(() -> {
				assertTrue(fixture.progress().isPending());
				assertTrue(fixture.progress().isVisible());
			});
			chemistry.release();
			assertInstanceOf(CancellationException.class, obsolete.get(15, TimeUnit.SECONDS));
			robot.interact(() -> {
				assertTrue(fixture.progress().isPending());
				assertTrue(fixture.progress().isVisible());
			});
			physics.release();
			await(() -> {
				CorpusDashboardPane current = field(application, "corpusDashboardPane", CorpusDashboardPane.class);
				Subject currentSubject = field(application, "corpusDashboardSubject", Subject.class);
				return current != null && current != fixture.dashboard() && physicsSubject.equals(currentSubject)
						&& !fixture.progress().isPending();
			});
			robot.interact(() -> assertFalse(fixture.progress().isVisible()));
		} finally {
			chemistry.release();
			physics.release();
			installRepository(original);
		}
	}

	private void assertReady(DashboardFixture fixture) {
		assertFalse(fixture.progress().isPending());
		assertFalse(fixture.progress().isVisible());
		assertFalse(fixture.capture().isDisabled());
		assertFalse(fixture.manage().isDisabled());
		assertEquals(fixture.examId(), fixture.exams().getSelectionModel().getSelectedItem().exam().getId());
		assertEquals(fixture.bookletId(), fixture.booklets().getSelectionModel().getSelectedItem().booklet().getId());
	}

	private void assertRestricted(DashboardFixture fixture) {
		assertFalse(fixture.progress().isPending());
		assertFalse(fixture.progress().isVisible());
		assertFalse(fixture.progress().isManaged());
		assertTrue(fixture.capture().isDisabled());
		assertTrue(fixture.manage().isDisabled());
	}

	private void await(Callable<Boolean> condition) throws Exception {
		WaitForAsyncUtils.waitFor(15, TimeUnit.SECONDS, () -> onFx(condition));
	}

	private CompletableFuture<Throwable> beginRefresh() throws Exception {
		CompletableFuture<Throwable> outcome = new CompletableFuture<>();
		onFx(() -> {
			Subject subject = field(application, "workingSubject", Subject.class);
			long generation = field(application, "workingSubjectRefreshGeneration", Long.class);
			invoke(application, "loadCorpusDashboardHome",
					new Class<?>[] { Subject.class, long.class, long.class, Consumer.class }, subject, generation, -1L,
					(Consumer<Throwable>) outcome::complete);
			return null;
		});
		return outcome;
	}

	private QuestionRepository gatedRepository(QuestionRepository delegate, LoadGate... gates) {
		AtomicInteger next = new AtomicInteger();
		return (QuestionRepository) Proxy.newProxyInstance(QuestionRepository.class.getClassLoader(),
				new Class<?>[] { QuestionRepository.class }, (_, method, arguments) -> {
					if (method.getName().equals("findAll")) {
						int index = next.getAndIncrement();
						if (index < gates.length) {
							gates[index].block();
						}
					}
					return invokeRepository(delegate, method, arguments);
				});
	}

	private void installRepository(QuestionRepository repository) throws Exception {
		onFx(() -> {
			setField(application, "questionRepository", repository);
			return null;
		});
	}

	private Object invokeRepository(QuestionRepository delegate, java.lang.reflect.Method method, Object[] arguments)
			throws Throwable {
		try {
			return method.invoke(delegate, arguments);
		} catch (InvocationTargetException failure) {
			throw failure.getCause();
		}
	}

	private <T> T onFx(Callable<T> action) throws Exception {
		return WaitForAsyncUtils.asyncFx(action).get(15, TimeUnit.SECONDS);
	}

	@SuppressWarnings("unchecked")
	private DashboardFixture prepareDashboard(FxRobot robot) throws Exception {
		SqliteDatabase database = new SqliteDatabase(databasePath);
		Subject chemistry = new SqliteCurriculumRepository(database).findAllSubjects().stream()
				.filter(subject -> "Chemistry".equals(subject.getName())).findFirst().orElseThrow();
		SqliteExamWriter writer = new SqliteExamWriter(database);
		Exam exam = writer.createExam(chemistry, "QCAA", 2026, "Dashboard progress regression");
		ManagedDataLayout layout = new ManagedDataLayout(applicationConfig.dataRoot());
		String relativePath = "subjects/Chemistry/exams/dashboard-progress.pdf";
		Path pdf = layout.resolve(relativePath);
		Files.createDirectories(pdf.getParent());
		Files.copy(examPdf, pdf);
		ExamBooklet booklet = writer.insertExamBooklet(exam, writer.insertSourceDocument(relativePath), "Paper 1",
				ExamBookletQuestionFormat.MIXED);
		writer.updateExamAssetExpectations(exam, 1, 0);
		DashboardRefreshProgress progress = field(application, "corpusDashboardRefreshProgress",
				DashboardRefreshProgress.class);
		ComboBox<Subject> subjects = onFx(
				() -> (ComboBox<Subject>) primaryStage.getScene().getRoot().lookup("#curriculum-subject"));
		robot.interact(() -> subjects.getSelectionModel().select(chemistry));
		onFx(() -> {
			invoke(application, "refreshAndShowCorpusDashboardHome", new Class<?>[0]);
			return null;
		});
		await(() -> {
			CorpusDashboardPane current = field(application, "corpusDashboardPane", CorpusDashboardPane.class);
			if (current == null || progress.isPending()) {
				return false;
			}
			TableView<ExamCorpusStatus> exams = field(current, "examTable", TableView.class);
			return exams.getItems().stream().anyMatch(status -> status.exam().getId() == exam.getId());
		});
		CorpusDashboardPane dashboard = onFx(
				() -> field(application, "corpusDashboardPane", CorpusDashboardPane.class));
		TableView<ExamCorpusStatus> exams = field(dashboard, "examTable", TableView.class);
		TableView<BookletCorpusStatus> booklets = field(dashboard, "bookletTable", TableView.class);
		Button capture = field(dashboard, "captureQuestionsButton", Button.class);
		Button manage = field(dashboard, "manageExamAssetsButton", Button.class);
		robot.interact(() -> {
			exams.getSelectionModel().select(exams.getItems().stream()
					.filter(status -> status.exam().getId() == exam.getId()).findFirst().orElseThrow());
			booklets.getSelectionModel().select(booklets.getItems().stream()
					.filter(status -> status.booklet().getId() == booklet.getId()).findFirst().orElseThrow());
		});
		DashboardFixture fixture = new DashboardFixture(dashboard, progress, exams, booklets, capture, manage,
				exam.getId(), booklet.getId());
		robot.interact(() -> assertReady(fixture));
		assertSame(progress,
				onFx(() -> primaryStage.getScene().getRoot().lookup("#corpus-dashboard-refresh-progress")));
		return fixture;
	}

	private QuestionRepository repository() throws Exception {
		return field(application, "questionRepository", QuestionRepository.class);
	}

	private record DashboardFixture(CorpusDashboardPane dashboard, DashboardRefreshProgress progress,
			TableView<ExamCorpusStatus> exams, TableView<BookletCorpusStatus> booklets, Button capture, Button manage,
			long examId, long bookletId) {
	}

	private record LoadGate(UiTestWorkers workers, CountDownLatch entered, CountDownLatch released) {

		LoadGate(UiTestWorkers workers) {
			this(workers, new CountDownLatch(1), new CountDownLatch(1));
		}

		void awaitEntered() throws InterruptedException {
			assertTrue(entered.await(15, TimeUnit.SECONDS), "Dashboard background worker did not reach its gate");
		}

		void block() throws InterruptedException {
			workers.track(released);
			entered.countDown();
			if (!released.await(30, TimeUnit.SECONDS)) {
				throw new AssertionError("Dashboard background worker was not released");
			}
		}

		void release() {
			released.countDown();
		}
	}
}
