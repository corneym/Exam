package au.edu.eq.questionbank.ui;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.extension.ExtendWith;
import org.testfx.api.FxRobot;
import org.testfx.api.FxToolkit;
import org.testfx.util.WaitForAsyncUtils;

import au.edu.eq.questionbank.ApplicationConfig;
import au.edu.eq.questionbank.model.CurriculumLevel;
import au.edu.eq.questionbank.model.CurriculumNode;
import au.edu.eq.questionbank.model.ExamBooklet;
import au.edu.eq.questionbank.model.ExamBookletQuestionFormat;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.model.SyllabusVersion;
import au.edu.eq.questionbank.model.Topic;
import au.edu.eq.questionbank.model.Unit;
import au.edu.eq.questionbank.pdf.PdfStore;
import au.edu.eq.questionbank.repository.assessment.SqliteExamImporter;
import au.edu.eq.questionbank.repository.assessment.SqliteExamWriter;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumWriter;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.service.audit.ExamCorpusStatus;
import au.edu.eq.questionbank.service.document.SourceDocumentHashService;
import au.edu.eq.questionbank.ui.capture.AnswerCapturePane;
import au.edu.eq.questionbank.ui.capture.QuestionCapturePane;
import au.edu.eq.questionbank.ui.exam.ExamMetadataPane;
import au.edu.eq.questionbank.ui.pdf.PdfWorkspacePane;
import au.edu.eq.questionbank.ui.pdf.SelectedPdf;
import javafx.application.Platform;
import javafx.event.Event;
import javafx.event.EventType;
import javafx.scene.Node;
import javafx.scene.control.ButtonBase;
import javafx.scene.control.ButtonType;
import javafx.scene.control.ComboBox;
import javafx.scene.control.DialogPane;
import javafx.scene.control.Label;
import javafx.scene.control.ListView;
import javafx.scene.control.RadioButton;
import javafx.scene.control.TableView;
import javafx.scene.control.TextField;
import javafx.scene.image.ImageView;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.stage.Stage;
import javafx.stage.Window;

/**
 * Per-test application fixture shared by the workflow suites. Each test
 * receives a fresh database, managed PDF root and application instance through
 * TestFX.
 */
@ExtendWith(ApplicationFixtureExtension.class)
abstract class QuestionBankApplicationUiTestBase implements PreparedUiFixture {

	// Test fixtures and collaborators; each test instance owns its data and
	// workers.
	QuestionBankApplication application;
	ApplicationConfig applicationConfig;
	Path databasePath;
	Path examPdf;
	UiLifecycleTrace lifecycle;
	Path pdfDataRoot;
	Stage primaryStage;
	private Path propertiesFile;
	final UiTestWorkers workers = new UiTestWorkers();

	@Override
	public void prepareFixture(UiLifecycleTrace trace) throws Exception {
		if (Platform.isFxApplicationThread()) {
			throw new IllegalStateException("Prepare the disposable fixture before entering JavaFX startup");
		}
		lifecycle = trace;
		lifecycle.phase("fixture directories");
		Path testRoot = Files.createTempDirectory("question-bank-ui-");
		pdfDataRoot = Files.createDirectories(testRoot.resolve("exams"));
		Path curriculumDataRoot = Files.createDirectories(testRoot.resolve("curriculum"));
		databasePath = testRoot.resolve("questionbank.db");
		lifecycle.phase("fixture schema and curriculum");
		if (seedCurriculum()) {
			createCurriculumDatabase(databasePath);
			lifecycle.phase("fixture PDF generation");
			examPdf = createTwoPagePdf(pdfDataRoot.resolve("exam.pdf"));
		} else {
			new SqliteDatabase(databasePath).initialiseSchema();
			examPdf = null;
		}
		applicationConfig = new ApplicationConfig(pdfDataRoot, curriculumDataRoot, databasePath);
		propertiesFile = testRoot.resolve("questionbank.properties");
		ApplicationConfig.saveDataRoot(propertiesFile, testRoot);
	}

	static void closeDialog(FxRobot robot, String dialogTitle) {
		waitForDialogShowing(robot, dialogTitle);
		DialogPane dialog = showingDialogPane(robot, dialogTitle);
		Node buttonNode = dialog.lookupButton(ButtonType.CLOSE);
		if (!(buttonNode instanceof ButtonBase closeButton)) {
			throw new AssertionError("Dialog has no Close button: " + dialogTitle);
		}

		// Fire the real DialogPane-owned Close control without mouse hit-testing.
		robot.interact(closeButton::fire);
		waitForDialogHidden(robot, dialogTitle);
	}

	static boolean evaluateOnFx(FxRobot robot, BooleanSupplier condition) {
		AtomicReference<Boolean> result = new AtomicReference<>(Boolean.FALSE);
		robot.interact(() -> {

			// Workflow completion conditions that read JavaFX-owned or UI-published state
			// must be observed on the JavaFX thread.
			result.set(condition.getAsBoolean());
		});
		return result.get().booleanValue();
	}

	static <T> T field(Object owner, String fieldName, Class<T> type) throws Exception {
		Field field = owner.getClass().getDeclaredField(fieldName);
		field.setAccessible(true);
		return type.cast(field.get(owner));
	}

	static void fireControl(FxRobot robot, ButtonBase control) {
		if (control == null) {
			throw new AssertionError("Expected a JavaFX control to fire");
		}

		// Run the real control action on the JavaFX thread so desktop and headless
		// TestFX execute the same semantic interaction.
		robot.interact(control::fire);
	}

	static void fireControl(FxRobot robot, String selector) {
		ButtonBase control = robot.lookup(selector).queryAs(ButtonBase.class);

		// Workflow tests exercise the JavaFX control action directly when pointer
		// hit-testing is not part of the behaviour under test.
		fireControl(robot, control);
	}

	static void fireControlLater(ButtonBase control) {
		if (control == null) {
			throw new AssertionError("Expected a JavaFX control to fire");
		}

		// Queue modal-producing actions on the JavaFX thread so the test thread remains
		// available to inspect and close the resulting dialog.
		Platform.runLater(control::fire);
	}

	static void fireControlLater(FxRobot robot, String selector) {
		ButtonBase control = robot.lookup(selector).queryAs(ButtonBase.class);

		// Modal actions must be scheduled rather than invoked synchronously because
		// showAndWait() keeps the action handler active until the test closes the
		// dialog.
		fireControlLater(control);
	}

	static void fireControlLaterInShowingDialog(FxRobot robot, String dialogTitle, String selector) {
		ButtonBase control = lookupInShowingDialog(robot, dialogTitle, selector, ButtonBase.class);

		// Modal-producing actions must target the control owned by the currently
		// showing
		// dialog rather than a retained control from an earlier hidden dialog instance.
		fireControlLater(control);
	}

	static void fireDialogButton(FxRobot robot, String buttonText) {
		AtomicReference<DialogPane> matchingDialog = new AtomicReference<>();
		try {
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> {

				// Dialogs live in their own JavaFX windows. TestFX lookup may currently be
				// rooted at the primary application scene, so inspect all showing JavaFX
				// windows on the FX thread instead.
				matchingDialog.set(null);
				robot.interact(() -> {
					for (Window window : Window.getWindows()) {
						if (!window.isShowing() || window.getScene() == null) {
							continue;
						}
						Node root = window.getScene().getRoot();
						DialogPane dialog = null;

						// A JavaFX Dialog normally owns a scene whose root is the
						// DialogPane, but retain the descendant lookup for platform
						// implementations that wrap that root.
						if (root instanceof DialogPane pane) {
							dialog = pane;
						} else {
							Node candidate = root.lookup(".dialog-pane");
							if (candidate instanceof DialogPane pane) {
								dialog = pane;
							}
						}
						if (dialog == null || !dialog.isVisible()) {
							continue;
						}
						boolean hasRequestedButton = dialog.getButtonTypes().stream()
								.anyMatch(buttonType -> buttonText.equals(buttonType.getText()));
						if (hasRequestedButton) {
							matchingDialog.set(dialog);
							break;
						}
					}
				});
				return matchingDialog.get() != null;
			});
		} catch (TimeoutException e) {

			// A missing dialog is a failed workflow expectation rather than a low-level
			// TestFX lookup exception.
			throw new AssertionError("Timed out waiting for dialog button: " + buttonText, e);
		}
		DialogPane dialog = matchingDialog.get();
		ButtonType buttonType = dialog.getButtonTypes().stream()
				.filter(candidate -> buttonText.equals(candidate.getText())).findFirst()
				.orElseThrow(() -> new AssertionError("Dialog button not found: " + buttonText));
		Node buttonNode = dialog.lookupButton(buttonType);
		if (!(buttonNode instanceof ButtonBase button)) {
			throw new AssertionError("Dialog button is not a ButtonBase: " + buttonText);
		}

		// Fire the actual DialogPane-owned control. This avoids mouse hit-testing and
		// behaves identically on the desktop and under the CI virtual display.
		robot.interact(button::fire);
		WaitForAsyncUtils.waitForFxEvents();
	}

	static void fireMouseEvent(ImageView pageView, EventType<MouseEvent> eventType, double x, double y,
			boolean primaryButtonDown) {
		Event.fireEvent(pageView, new MouseEvent(eventType, x, y, x, y, MouseButton.PRIMARY, 1, false, false, false,
				false, primaryButtonDown, false, false, false, false, false, null));
	}

	static Object invoke(Object owner, String methodName, Class<?>[] parameterTypes, Object... arguments)
			throws Exception {
		Method method = owner.getClass().getDeclaredMethod(methodName, parameterTypes);
		method.setAccessible(true);
		return method.invoke(owner, arguments);
	}

	@SuppressWarnings("unchecked")
	static <T> ListView<T> listView(FxRobot robot, String selector) {
		return robot.lookup(selector).queryAs(ListView.class);
	}

	static <T extends Node> T lookup(FxRobot robot, String selector, Class<T> type) {
		return robot.lookup(selector).queryAs(type);
	}

	static <T extends Node> T lookupInShowingDialog(FxRobot robot, String dialogTitle, String selector, Class<T> type) {
		DialogPane dialog = showingDialogPane(robot, dialogTitle);
		if (dialog == null) {
			throw new AssertionError("Dialog is not showing: " + dialogTitle);
		}
		Node node = dialog.lookup(selector);
		if (node == null) {

			// CSS IDs can remain present on controls belonging to hidden reusable dialogs.
			// Restricting lookup to this DialogPane proves the requested control belongs
			// to the modal workflow the test is currently driving.
			throw new AssertionError("Showing dialog " + dialogTitle + " has no node matching " + selector);
		}
		if (!type.isInstance(node)) {
			throw new AssertionError(
					"Node " + selector + " in showing dialog " + dialogTitle + " is not a " + type.getSimpleName());
		}
		return type.cast(node);
	}

	static <T extends Node> T lookupOnFx(FxRobot robot, Node root, String selector, Class<T> type) {
		AtomicReference<T> result = new AtomicReference<>();
		robot.interact(() -> {

			// Scene-graph replacement and CSS lookup must be serialised on the JavaFX
			// thread. TestFX's ordinary query traversal can otherwise race an asynchronous
			// Dashboard publication.
			Node node = root.lookup(selector);
			if (node != null) {
				if (!type.isInstance(node)) {
					throw new AssertionError("Node " + selector + " is not a " + type.getSimpleName());
				}
				result.set(type.cast(node));
			}
		});
		return result.get();
	}

	static boolean nodePresentOnFx(FxRobot robot, Node root, String selector) {

		// A null result is the stable FX-thread observation used while polling an
		// asynchronous workspace transition.
		return lookupOnFx(robot, root, selector, Node.class) != null;
	}

	static void setField(Object owner, String fieldName, Object value) throws Exception {
		Field field = owner.getClass().getDeclaredField(fieldName);
		field.setAccessible(true);
		field.set(owner, value);
	}

	static DialogPane showingDialogPane(FxRobot robot, String dialogTitle) {
		AtomicReference<DialogPane> matchingDialog = new AtomicReference<>();

		// Dialog lifecycle must be determined from actual showing JavaFX windows,
		// not from TestFX nodes retained by a reusable hidden Dialog.
		robot.interact(() -> {
			for (Window window : Window.getWindows()) {
				if (!window.isShowing() || window.getScene() == null) {
					continue;
				}
				if (!(window instanceof Stage stage) || !dialogTitle.equals(stage.getTitle())) {
					continue;
				}
				Node root = window.getScene().getRoot();
				if (root instanceof DialogPane dialogPane) {
					matchingDialog.set(dialogPane);
					return;
				}

				// Retain compatibility with JavaFX implementations that wrap the
				// DialogPane inside another scene root.
				Node candidate = root.lookup(".dialog-pane");
				if (candidate instanceof DialogPane dialogPane) {
					matchingDialog.set(dialogPane);
					return;
				}
			}
		});
		return matchingDialog.get();
	}

	static void waitForDialogHidden(FxRobot robot, String dialogTitle) {
		try {
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> showingDialogPane(robot, dialogTitle) == null);
		} catch (TimeoutException exception) {

			// The workflow has not completed its modal transition if the old dialog
			// window remains visible.
			throw new AssertionError("Timed out waiting for dialog to close: " + dialogTitle, exception);
		}
	}

	static void waitForDialogShowing(FxRobot robot, String dialogTitle) {
		try {
			WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> showingDialogPane(robot, dialogTitle) != null);
		} catch (TimeoutException exception) {

			// A missing expected dialog is a workflow-test failure rather than a
			// low-level TestFX query failure.
			throw new AssertionError("Timed out waiting for dialog: " + dialogTitle, exception);
		}
	}

	AnswerCapturePane answerCapturePane() {
		try {
			return field(application, "answerCapturePane", AnswerCapturePane.class);
		} catch (Exception e) {
			throw new RuntimeException(e);
		}
	}

	void assertClassificationControlShows(FxRobot robot, CurriculumNode classification) {
		assertNotNull(classification);
		if (classification.getLevel() == CurriculumLevel.SUBTOPIC) {
			assertEquals(classification, comboBox(robot, "#curriculum-subtopic").getValue());
			return;
		}
		if (classification.getLevel() == CurriculumLevel.DESCRIPTOR) {
			assertEquals(classification, comboBox(robot, "#curriculum-descriptor").getValue());
			return;
		}
		throw new AssertionError("Unexpected final classification level: " + classification.getLevel());
	}

	Question captureQuestion(FxRobot robot, String questionCode) throws Exception {
		TextField questionCodeField = lookup(robot, "#question-code", TextField.class);
		robot.clickOn(questionCodeField).write(questionCode);
		TextField marksField = lookup(robot, "#question-marks", TextField.class);

		// MCQ capture supplies and locks the one-mark value automatically. Other
		// response types still receive the ordinary one-mark test fixture value here.
		if (marksField.isDisabled()) {
			assertEquals("1", marksField.getText());
		} else {
			robot.interact(() -> marksField.setText("1"));
		}
		RadioButton multipleChoice = lookup(robot, "#question-response-type-multiple-choice", RadioButton.class);
		RadioButton writtenResponse = lookup(robot, "#question-response-type-written", RadioButton.class);

		// Most workflow tests exercise Written Response. Fire the real control so this
		// fixture records the same manual response-type choice as the production UI.
		if (!multipleChoice.isSelected() && !writtenResponse.isSelected()) {
			fireControl(robot, writtenResponse);
		}
		dragRegionOnDisplayedPage(robot);
		fireControl(robot, "#add-question-region");
		ComboBox<Question> unansweredQuestions = unansweredQuestions(robot);
		fireControl(robot, "#save-question");

		// Wait for the durable workflow result rather than merely waiting for a
		// transient save-in-progress flag to be false.
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> unansweredQuestions.getItems().stream()
				.anyMatch(question -> questionCode.equals(question.getQuestionCode())));
		WaitForAsyncUtils.waitForFxEvents();
		Question savedQuestion = unansweredQuestions.getItems().stream()
				.filter(question -> questionCode.equals(question.getQuestionCode())).findFirst().orElse(null);
		Label saveStatus = lookup(robot, "#question-save-status", Label.class);
		assertNotNull(savedQuestion, "Question save status: " + saveStatus.getText());
		return savedQuestion;
	}

	@SuppressWarnings("unchecked")
	<T> ComboBox<T> comboBox(FxRobot robot, String selector) {
		return robot.lookup(selector).queryAs(ComboBox.class);
	}

	void dragRegionOnDisplayedPage(FxRobot robot) throws Exception {
		ImageView pageView = lookup(robot, "#pdf-page-view", ImageView.class);
		robot.interact(() -> {
			fireMouseEvent(pageView, MouseEvent.MOUSE_PRESSED, 30, 30, true);
			fireMouseEvent(pageView, MouseEvent.MOUSE_DRAGGED, 160, 150, true);
			fireMouseEvent(pageView, MouseEvent.MOUSE_RELEASED, 160, 150, false);
		});
		WaitForAsyncUtils.waitForFxEvents();
	}

	ExamMetadataPane examMetadataPane() {
		try {
			return field(application, "examMetadataPane", ExamMetadataPane.class);
		} catch (Exception e) {
			throw new RuntimeException(e);
		}
	}

	void openAnswerPdfForTest(Question question) throws Exception {
		SelectedPdf selectedPdf = new SelectedPdf(examPdf.toFile(), examPdf, pdfDataRoot);
		WaitForAsyncUtils.asyncFx(() -> {
			try {
				invoke(answerCapturePane(), "selectAnswerPdf", new Class<?>[] { Question.class, SelectedPdf.class },
						question, selectedPdf);
			} catch (Exception e) {
				throw new RuntimeException(e);
			}
		}).get();
	}

	PdfWorkspacePane pdfWorkspace() {
		try {
			return field(application, "pdfWorkspace", PdfWorkspacePane.class);
		} catch (Exception e) {
			throw new RuntimeException(e);
		}
	}

	void prepareExamAndClassification(FxRobot robot) throws Exception {
		prepareExamAndClassification(robot, "Chemistry");
	}

	void prepareExamAndClassification(FxRobot robot, String subjectName) throws Exception {
		prepareExamAndClassification(robot, subjectName, "QCAA", 2024, "External Assessment", "Paper 1 MCQ");
	}

	void prepareExamAndClassification(FxRobot robot, String subjectName, String providerName, int yearValue,
			String assessmentName, String bookletName) throws Exception {

		// Existing workflow tests use a Mixed booklet unless they explicitly request a
		// different booklet format.
		prepareExamAndClassification(robot, subjectName, providerName, yearValue, assessmentName, bookletName,
				ExamBookletQuestionFormat.MIXED);
		RadioButton writtenResponse = lookup(robot, "#question-response-type-written", RadioButton.class);

		// Preserve the historical Written Response fixture default for tests that are
		// not specifically exercising response-type defaults.
		// Fire the response-type control so the fixture records a genuine manual
		// choice.
		fireControl(robot, writtenResponse);
	}

	void prepareExamAndClassification(FxRobot robot, String subjectName, String providerName, int yearValue,
			String assessmentName, String bookletName, ExamBookletQuestionFormat questionFormat) throws Exception {
		@SuppressWarnings("unchecked")
		ComboBox<Subject> workingSubjectBox = lookup(robot, "#curriculum-subject", ComboBox.class);
		Subject selectedSubject = workingSubjectBox.getItems().stream()
				.filter(subject -> subjectName.equals(subject.getName())).findFirst().orElseThrow();
		SqliteDatabase database = new SqliteDatabase(databasePath);
		SqliteExamWriter examWriter = new SqliteExamWriter(database);
		SqliteExamImporter examImporter = new SqliteExamImporter(database, examWriter);
		PdfStore pdfStore = new PdfStore(pdfDataRoot);

		// Test setup must use the same managed Subject / Provider / Year hierarchy as
		// normal Exam/Assets intake rather than persisting the fixture's temporary
		// path.
		Path storedPdf = pdfStore.importExamPdf(examPdf, selectedSubject.getName(), providerName, yearValue);
		String relativePath = pdfDataRoot.relativize(storedPdf).toString();
		String contentSha256 = new SourceDocumentHashService().sha256(storedPdf);

		// Fixtures now have the same persisted byte identity as newly added production
		// assets, so hash-based duplicate behaviour is genuinely under test.
		ExamBooklet booklet = examImporter.importExam(selectedSubject, providerName, yearValue, assessmentName,
				bookletName, relativePath, questionFormat, contentSha256);

		// Establish the authoritative Working Subject without manufacturing an
		// unrelated Subject transition. The selection event handles a changed Subject;
		// the explicit Dashboard publication below handles both changed and unchanged
		// Subject cases and every initial workspace mode.
		robot.interact(() -> workingSubjectBox.getSelectionModel().select(selectedSubject));
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> evaluateOnFx(robot, () -> workingSubjectBox.getValue() != null
						&& workingSubjectBox.getValue().getId() == selectedSubject.getId()));
		WaitForAsyncUtils.asyncFx(() -> {
			invoke(application, "refreshAndShowCorpusDashboardHome", new Class<?>[0]);
			return null;
		}).get();
		Node applicationRoot = primaryStage.getScene().getRoot();
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> nodePresentOnFx(robot, applicationRoot, "#corpus-dashboard-exams"));
		@SuppressWarnings("unchecked")
		TableView<ExamCorpusStatus> exams = lookupOnFx(robot, applicationRoot, "#corpus-dashboard-exams",
				TableView.class);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> evaluateOnFx(robot, () -> exams.getItems().stream()
				.anyMatch(status -> status.exam().getId() == booklet.getExam().getId())));
		robot.interact(() -> exams.getSelectionModel().select(exams.getItems().stream()
				.filter(status -> status.exam().getId() == booklet.getExam().getId()).findFirst().orElseThrow()));
		ButtonBase manageExamAssets = lookupOnFx(robot, applicationRoot, "#corpus-dashboard-manage-exam-assets",
				ButtonBase.class);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> evaluateOnFx(robot, () -> exams.getSelectionModel().getSelectedItem() != null
						&& exams.getSelectionModel().getSelectedItem().exam().getId() == booklet.getExam().getId()
						&& !manageExamAssets.isDisabled()));
		fireControl(robot, manageExamAssets);

		// Select the exact persisted booklet through Exam/Assets. This exercises the
		// asynchronous PDF load, corpus refresh and capture publication used in
		// production instead of a synchronous reflective test hook.
		String bookletSelector = "#exam-assets-question-select-" + booklet.getId();
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> nodePresentOnFx(robot, applicationRoot, "#exam-assets-workspace")
						&& nodePresentOnFx(robot, applicationRoot, bookletSelector));
		RadioButton selectedBooklet = lookupOnFx(robot, applicationRoot, bookletSelector, RadioButton.class);
		ButtonBase useSelectedBooklet = lookupOnFx(robot, applicationRoot, "#exam-assets-use-selected-booklet",
				ButtonBase.class);
		fireControl(robot, selectedBooklet);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> evaluateOnFx(robot, () -> selectedBooklet.isSelected() && !useSelectedBooklet.isDisabled()));
		fireControl(robot, useSelectedBooklet);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS, () -> evaluateOnFx(robot, () -> {
			ExamBooklet activeBooklet = examMetadataPane().getBooklet();
			return applicationRoot.lookup("#capture-workspace-mode") != null && activeBooklet != null
					&& activeBooklet.getId() == booklet.getId()
					&& pdfWorkspace().getDisplayedDocument() == PdfWorkspacePane.DocumentMode.EXAM
					&& !((ApplicationBusyOverlay) applicationRoot).isBusy();
		}));
		@SuppressWarnings("unchecked")
		ComboBox<SyllabusVersion> syllabusBox = lookup(robot, "#curriculum-syllabus", ComboBox.class);
		WaitForAsyncUtils.waitFor(10, TimeUnit.SECONDS,
				() -> evaluateOnFx(robot,
						() -> workingSubjectBox.getValue() != null
								&& workingSubjectBox.getValue().getId() == selectedSubject.getId()
								&& syllabusBox.getItems().stream()
										.anyMatch(version -> version.getSubject().getId() == selectedSubject.getId())));

		// Classification remains independent of booklet Question format.
		selectFirst(robot, "#curriculum-unit");
		selectFirst(robot, "#curriculum-topic");
		selectFirstFinalClassification(robot);
	}

	QuestionCapturePane questionCapturePane() {
		try {
			return field(application, "questionCapturePane", QuestionCapturePane.class);
		} catch (Exception e) {
			throw new RuntimeException(e);
		}
	}

	void refreshAnswerQuestionsForTest(List<Question> questions) {
		try {
			invoke(answerCapturePane(), "refreshQuestions", new Class<?>[] { List.class }, questions);
		} catch (Exception e) {
			throw new RuntimeException(e);
		}
	}

	void selectFirst(FxRobot robot, String selector) throws Exception {
		ComboBox<Object> comboBox = comboBox(robot, selector);
		WaitForAsyncUtils.asyncFx(() -> comboBox.getSelectionModel().selectFirst()).get();
	}

	void selectFirstFinalClassification(FxRobot robot) throws Exception {
		ComboBox<CurriculumNode> subtopics = comboBox(robot, "#curriculum-subtopic");
		ComboBox<CurriculumNode> descriptors = comboBox(robot, "#curriculum-descriptor");
		if (subtopics.isVisible() && !subtopics.getItems().isEmpty()) {
			WaitForAsyncUtils.asyncFx(() -> subtopics.getSelectionModel().selectFirst()).get();
			WaitForAsyncUtils.waitForFxEvents();
		}
		if (descriptors.isVisible() && !descriptors.getItems().isEmpty()) {
			WaitForAsyncUtils.asyncFx(() -> descriptors.getSelectionModel().selectFirst()).get();
			WaitForAsyncUtils.waitForFxEvents();
		}
	}

	void showCaptureWorkspaceForTest() throws Exception {
		WaitForAsyncUtils.asyncFx(() -> {

			// Dashboard is the application home. Tests that directly inspect Capture
			// controls must explicitly enter the specialised Capture workspace first.
			invoke(application, "showCaptureWorkspaceMode", new Class<?>[0]);
			return null;
		}).get();

		// Allow TestFX selector lookup to see the dynamically mounted Capture subtree.
		WaitForAsyncUtils.waitForFxEvents();
	}

	void showImportedQuestionCaptureForTest(QuestionCapturePane pane) {
		try {
			invoke(pane, "showImportedQuestionCapture", new Class<?>[0]);
		} catch (Exception e) {
			throw new RuntimeException(e);
		}
	}

	// TestFX 4.0.18 discovers only declared @Start methods. Each concrete class
	// supplies a thin forwarding method so the actual setup remains shared here.
	void start(Stage stage) throws Exception {
		lifecycle.phase("application startup on FX");
		primaryStage = stage;
		application = new QuestionBankApplication();
		setField(application, "applicationPropertiesFile", propertiesFile);

		// Prevent ordinary TestFX sessions from recording performance data
		// against their temporary Question databases.
		String previousDiagnosticsOverride = System.getProperty("eqb.performance.enabled");
		try {
			System.setProperty("eqb.performance.enabled", "false");
			invoke(application, "startApplication", new Class<?>[] { Stage.class, ApplicationConfig.class }, stage,
					applicationConfig);
		} finally {

			// Restore the original setting even if application startup fails.
			if (previousDiagnosticsOverride == null) {
				System.clearProperty("eqb.performance.enabled");
			} else {
				System.setProperty("eqb.performance.enabled", previousDiagnosticsOverride);
			}
		}
		if (seedCurriculum()) {
			lifecycle.phase("initial PDF on FX");
			openExamPdfForTest();
		}
	}

	boolean seedCurriculum() {
		return true;
	}

	@AfterEach
	void stopApplication() throws Exception {
		try {
			if (lifecycle != null) {
				lifecycle.phase("release and join test workers");
			}
			workers.releaseAndJoin();
		} finally {
			stopApplication(application, lifecycle);
		}
	}

	static void stopApplication(QuestionBankApplication application, UiLifecycleTrace trace) throws Exception {
		if (application == null) {
			return;
		}
		trace.phase("close remaining windows");

		// Unwind modal event loops before disposing application-owned resources.
		// TestFX subsequently performs its normal stage/input cleanup as well.
		FxToolkit.cleanupStages();
		trace.phase("application stop queued");
		WaitForAsyncUtils.asyncFx(() -> {
			trace.phase("application stop on FX");
			application.stop();
			return null;
		}).get(FxToolkit.toolkitContext().getSetupTimeoutInMillis(), TimeUnit.MILLISECONDS);
	}

	ComboBox<Question> unansweredQuestions(FxRobot robot) {
		return comboBox(robot, "#unanswered-question");
	}

	private void createCurriculumDatabase(Path databasePath) throws Exception {
		SqliteDatabase database = new SqliteDatabase(databasePath);
		database.initialiseSchema();
		SqliteCurriculumWriter writer = new SqliteCurriculumWriter(database);
		Subject chemistry = writer.insertSubject("Chemistry");
		SyllabusVersion syllabus2025 = writer.insertSyllabusVersion(chemistry, "2025", true);
		Unit unit = writer.insertUnit(syllabus2025, "1", "Unit one", 1);
		Topic topic = writer.insertTopic(unit, "1.1", "Topic one", 1);
		writer.insertDescriptor(topic, "1.1.1", "Descriptor one", 1);
		SyllabusVersion syllabus2019 = writer.insertSyllabusVersion(chemistry, "2019", false);
		Unit historicalUnit = writer.insertUnit(syllabus2019, "3", "Historical unit", 1);
		Topic historicalTopic = writer.insertTopic(historicalUnit, "3.1", "Historical topic", 1);
		writer.insertDescriptor(historicalTopic, "3.1.1", "Historical descriptor", 1);
		Subject physics = writer.insertSubject("Physics");
		SyllabusVersion physicsSyllabus = writer.insertSyllabusVersion(physics, "2025", true);
		Unit physicsUnit = writer.insertUnit(physicsSyllabus, "1", "Unit one", 1);
		Topic physicsTopic = writer.insertTopic(physicsUnit, "1.1", "Topic one", 1);
		writer.insertSubtopic(physicsTopic, "1.1.1", "Subtopic one", 1);
		Subject biology = writer.insertSubject("Biology");
		SyllabusVersion biology2019 = writer.insertSyllabusVersion(biology, "2019", false);
		Unit biologyUnit = writer.insertUnit(biology2019, "2", "Biology historical unit", 1);
		Topic biologyTopic = writer.insertTopic(biologyUnit, "2.1", "Biology historical topic", 1);
		writer.insertDescriptor(biologyTopic, "2.1.1", "Biology historical descriptor", 1);
	}

	private Path createTwoPagePdf(Path path) throws Exception {
		try (PDDocument document = new PDDocument()) {
			document.addPage(new PDPage());
			document.addPage(new PDPage());
			document.save(path.toFile());
		}
		try (PDDocument _ = Loader.loadPDF(path.toFile())) {
			return path;
		}
	}

	private void openExamPdfForTest() throws Exception {
		invoke(examMetadataPane(), "selectExamPdf", new Class<?>[] { SelectedPdf.class },
				new SelectedPdf(examPdf.toFile(), examPdf, pdfDataRoot));
	}
}
