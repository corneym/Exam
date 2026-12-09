package au.edu.eq.questionbank.ui;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.sql.SQLException;
import java.time.Clock;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CancellationException;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.stream.Collectors;

import au.edu.eq.questionbank.ApplicationConfig;
import au.edu.eq.questionbank.ApplicationDataLock;
import au.edu.eq.questionbank.ApplicationPaths;
import au.edu.eq.questionbank.ApplicationVersion;
import au.edu.eq.questionbank.ConfigurationException;
import au.edu.eq.questionbank.LegacyImportPreferences;
import au.edu.eq.questionbank.ManagedDataLayout;
import au.edu.eq.questionbank.diagnostics.DashboardPerformanceScope;
import au.edu.eq.questionbank.diagnostics.PerformanceCorpusCheckpointRecorder;
import au.edu.eq.questionbank.diagnostics.PerformanceDiagnosticsPreferences;
import au.edu.eq.questionbank.diagnostics.PerformanceFxStallProbe;
import au.edu.eq.questionbank.diagnostics.PerformanceHistoryPublisher;
import au.edu.eq.questionbank.diagnostics.PerformanceLatestReport;
import au.edu.eq.questionbank.diagnostics.PerformanceOperation;
import au.edu.eq.questionbank.diagnostics.PerformanceRawRetention;
import au.edu.eq.questionbank.diagnostics.PerformanceRecorder;
import au.edu.eq.questionbank.diagnostics.PerformanceRuntimeSampler;
import au.edu.eq.questionbank.diagnostics.PerformanceSqlScope;
import au.edu.eq.questionbank.importer.curriculum.CurriculumExcelImporter;
import au.edu.eq.questionbank.importer.curriculum.CurriculumImportRow;
import au.edu.eq.questionbank.importer.legacy.LegacyExamIdentity;
import au.edu.eq.questionbank.importer.legacy.LegacyExamKey;
import au.edu.eq.questionbank.importer.legacy.LegacyMappedBookletRequirement;
import au.edu.eq.questionbank.importer.legacy.LegacyQuestionImportResult;
import au.edu.eq.questionbank.importer.legacy.LegacyQuestionMetadataImporter;
import au.edu.eq.questionbank.importer.legacy.LegacyQuestionSheet;
import au.edu.eq.questionbank.importer.legacy.LegacyQuestionWorkbookReader;
import au.edu.eq.questionbank.model.AnswerFile;
import au.edu.eq.questionbank.model.Exam;
import au.edu.eq.questionbank.model.ExamAssetExpectations;
import au.edu.eq.questionbank.model.ExamBooklet;
import au.edu.eq.questionbank.model.ExamBookletQuestionFormat;
import au.edu.eq.questionbank.model.ExamCaptureState;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.QuestionResponseType;
import au.edu.eq.questionbank.model.SharedContextStatus;
import au.edu.eq.questionbank.model.SharedQuestionContext;
import au.edu.eq.questionbank.model.SourceDocument;
import au.edu.eq.questionbank.model.SourceQuestion;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.model.SyllabusVersion;
import au.edu.eq.questionbank.output.revision.RevisionAnswerAssetRenderer;
import au.edu.eq.questionbank.output.revision.RevisionExportRequest;
import au.edu.eq.questionbank.output.revision.RevisionExportResult;
import au.edu.eq.questionbank.output.revision.RevisionExportService;
import au.edu.eq.questionbank.output.revision.RevisionExportValidator;
import au.edu.eq.questionbank.output.revision.RevisionPdfExportRequest;
import au.edu.eq.questionbank.output.revision.RevisionPdfExportResult;
import au.edu.eq.questionbank.output.revision.RevisionPdfExportService;
import au.edu.eq.questionbank.output.revision.RevisionQuestionAssetRenderer;
import au.edu.eq.questionbank.output.revision.RevisionSharedContextAssetRenderer;
import au.edu.eq.questionbank.output.scorm.ScormExportRequest;
import au.edu.eq.questionbank.output.scorm.ScormExportResult;
import au.edu.eq.questionbank.output.scorm.ScormExportService;
import au.edu.eq.questionbank.output.scorm.ScormManifestWriter;
import au.edu.eq.questionbank.output.scorm.ScormPackageValidator;
import au.edu.eq.questionbank.output.scorm.ScormSchemaSupport;
import au.edu.eq.questionbank.output.scorm.ScormZipWriter;
import au.edu.eq.questionbank.pdf.PdfStore;
import au.edu.eq.questionbank.pdf.PrintableAssessmentWriter;
import au.edu.eq.questionbank.pdf.PrintableExamFonts;
import au.edu.eq.questionbank.pdf.PrintableRevisionWriter;
import au.edu.eq.questionbank.pdf.QuestionExtractor;
import au.edu.eq.questionbank.repository.ExamMetadataOptionsRepository;
import au.edu.eq.questionbank.repository.assessment.AnswerFileReassignmentService;
import au.edu.eq.questionbank.repository.assessment.AnswerPdfReplacementService;
import au.edu.eq.questionbank.repository.assessment.BookletApplicabilityReviewRepository;
import au.edu.eq.questionbank.repository.assessment.ExamMetadataCorrectionService;
import au.edu.eq.questionbank.repository.assessment.LegacyExamImportEligibility;
import au.edu.eq.questionbank.repository.assessment.LegacyQuestionMetadataService;
import au.edu.eq.questionbank.repository.assessment.LegacyQuestionMetadataUpdateResult;
import au.edu.eq.questionbank.repository.assessment.LegacyQuestionSplitService;
import au.edu.eq.questionbank.repository.assessment.QuestionBookletPdfReplacementService;
import au.edu.eq.questionbank.repository.assessment.QuestionRepository;
import au.edu.eq.questionbank.repository.assessment.SourceQuestionRepository;
import au.edu.eq.questionbank.repository.assessment.SqliteAnswerWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteBookletApplicabilityReviewRepository;
import au.edu.eq.questionbank.repository.assessment.SqliteExamAssetDeletionService;
import au.edu.eq.questionbank.repository.assessment.SqliteExamImporter;
import au.edu.eq.questionbank.repository.assessment.SqliteExamWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionCaptureService;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionOutputApplicabilityRepository;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionRepository;
import au.edu.eq.questionbank.repository.assessment.SqliteSharedContextCorrectionService;
import au.edu.eq.questionbank.repository.assessment.SqliteSharedQuestionContextRepository;
import au.edu.eq.questionbank.repository.assessment.SqliteSourceQuestionRepository;
import au.edu.eq.questionbank.repository.curriculum.CurriculumImportConflictException;
import au.edu.eq.questionbank.repository.curriculum.CurriculumImportResult;
import au.edu.eq.questionbank.repository.curriculum.CurriculumMappingRepository;
import au.edu.eq.questionbank.repository.curriculum.CurriculumMappingReviewRepository;
import au.edu.eq.questionbank.repository.curriculum.CurriculumRepository;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumAuthoringRepository;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumAuthoringWriter;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumImporter;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumLifecycleRepository;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumMappingRepository;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumMappingReviewRepository;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumMappingReviewWriter;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumRepository;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumSourcePdfRepository;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumWriter;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;
import au.edu.eq.questionbank.repository.sqlite.IncompatibleDatabaseException;
import au.edu.eq.questionbank.repository.sqlite.SqliteContributorAssignmentVisibilityRepository;
import au.edu.eq.questionbank.repository.sqlite.SqliteCoordinatorExamLockRepository;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.repository.sqlite.SqliteImportedSubjectAuthorityRepository;
import au.edu.eq.questionbank.repository.sqlite.SqliteSubjectImportLedger;
import au.edu.eq.questionbank.service.audit.BookletApplicabilityReviewService;
import au.edu.eq.questionbank.service.audit.CorpusDashboardSnapshot;
import au.edu.eq.questionbank.service.audit.CorpusDashboardSnapshotLoader;
import au.edu.eq.questionbank.service.audit.ExamCorpusAuditService;
import au.edu.eq.questionbank.service.audit.ExamLifecycleService;
import au.edu.eq.questionbank.service.backup.ApplicationRestartService;
import au.edu.eq.questionbank.service.backup.AutomaticBackupRetention;
import au.edu.eq.questionbank.service.backup.BackupException;
import au.edu.eq.questionbank.service.backup.BackupKind;
import au.edu.eq.questionbank.service.backup.BackupRequest;
import au.edu.eq.questionbank.service.backup.BackupResult;
import au.edu.eq.questionbank.service.backup.DefaultBackupService;
import au.edu.eq.questionbank.service.backup.DefaultRestoreExecutor;
import au.edu.eq.questionbank.service.backup.DefaultRestoreService;
import au.edu.eq.questionbank.service.backup.RestoreException;
import au.edu.eq.questionbank.service.backup.RestorePreparation;
import au.edu.eq.questionbank.service.backup.RestoreResult;
import au.edu.eq.questionbank.service.backup.ShutdownCoordinator;
import au.edu.eq.questionbank.service.backup.ShutdownResult;
import au.edu.eq.questionbank.service.backup.ShutdownStatus;
import au.edu.eq.questionbank.service.curriculum.ConfirmedDescriptorSubtopicMappingSuggester;
import au.edu.eq.questionbank.service.curriculum.CurriculumAuthoringCreationService;
import au.edu.eq.questionbank.service.curriculum.CurriculumAuthoringOpenService;
import au.edu.eq.questionbank.service.curriculum.CurriculumAuthoringSession;
import au.edu.eq.questionbank.service.curriculum.CurriculumDraftLoader;
import au.edu.eq.questionbank.service.curriculum.CurriculumLifecycleService;
import au.edu.eq.questionbank.service.curriculum.CurriculumMappingCoverageService;
import au.edu.eq.questionbank.service.curriculum.CurriculumMappingSuggester;
import au.edu.eq.questionbank.service.curriculum.CurriculumSourcePdfService;
import au.edu.eq.questionbank.service.curriculum.CurriculumSourcePdfStore;
import au.edu.eq.questionbank.service.curriculum.CurriculumWorkbookStore;
import au.edu.eq.questionbank.service.curriculum.SubtopicMappingEvidenceService;
import au.edu.eq.questionbank.service.curriculum.TfIdfCurriculumMappingSuggester;
import au.edu.eq.questionbank.service.document.CoordinatorExamPdfImportService;
import au.edu.eq.questionbank.service.document.SourceDocumentHashService;
import au.edu.eq.questionbank.service.legacy.LegacyExamRegistrationService;
import au.edu.eq.questionbank.service.legacy.LegacyQuestionWorkbookStore;
import au.edu.eq.questionbank.service.migration.DataLayoutMigrationRequiredException;
import au.edu.eq.questionbank.service.migration.DataLayoutMigrationStartupGuard;
import au.edu.eq.questionbank.service.retrieval.CurriculumSearchNodeExpansionService;
import au.edu.eq.questionbank.service.retrieval.QuestionPreviewService;
import au.edu.eq.questionbank.service.retrieval.QuestionRetrievalService;
import au.edu.eq.questionbank.service.revision.RevisionCorpusBuilder;
import au.edu.eq.questionbank.service.revision.RevisionCorpusStatistics;
import au.edu.eq.questionbank.service.revision.RevisionGroupingMode;
import au.edu.eq.questionbank.service.revision.RevisionPresentationPlanner;
import au.edu.eq.questionbank.service.revision.RevisionSelectionSnapshot;
import au.edu.eq.questionbank.service.workpackage.ContributionExportOutcomeInspector;
import au.edu.eq.questionbank.service.workpackage.ContributionExporter;
import au.edu.eq.questionbank.service.workpackage.ContributorAssignmentDashboardContextResolver;
import au.edu.eq.questionbank.service.workpackage.ContributorAssignmentRemovalService;
import au.edu.eq.questionbank.service.workpackage.ContributorBaselineIdentityResolver;
import au.edu.eq.questionbank.service.workpackage.ContributorCorpusScope;
import au.edu.eq.questionbank.service.workpackage.ContributorCorpusScopeResolver;
import au.edu.eq.questionbank.service.workpackage.ExamWorkJsonlCodec;
import au.edu.eq.questionbank.service.workpackage.ExamWorkManifest;
import au.edu.eq.questionbank.service.workpackage.ExamWorkPackageType;
import au.edu.eq.questionbank.service.workpackage.ExchangeRecord;
import au.edu.eq.questionbank.service.workpackage.ManagedAssetPublicationRecovery;
import au.edu.eq.questionbank.service.workpackage.MasterContributionApplicationCoordinator;
import au.edu.eq.questionbank.service.workpackage.MasterContributionDecisionLedger;
import au.edu.eq.questionbank.service.workpackage.MasterContributionIntake;
import au.edu.eq.questionbank.service.workpackage.MasterContributionReviewPlanner;
import au.edu.eq.questionbank.service.workpackage.PackageFormatException;
import au.edu.eq.questionbank.service.workpackage.SqliteContributorAssignmentSessionRepository;
import au.edu.eq.questionbank.service.workpackage.SubjectDeletionService;
import au.edu.eq.questionbank.service.workpackage.ExamDeletionService;
import au.edu.eq.questionbank.service.workpackage.SubjectImportBackupGate;
import au.edu.eq.questionbank.service.workpackage.SubjectImportCoordinator;
import au.edu.eq.questionbank.service.workpackage.SubjectRefreshPlan;
import au.edu.eq.questionbank.service.workpackage.SubjectSnapshotExporter;
import au.edu.eq.questionbank.service.workpackage.SubjectSnapshotIntakePreview;
import au.edu.eq.questionbank.service.workpackage.WorkAssignmentExporter;
import au.edu.eq.questionbank.service.workpackage.WorkAssignmentInstallationCoordinator;
import au.edu.eq.questionbank.service.workpackage.WorkAssignmentIssuanceService;
import au.edu.eq.questionbank.service.workpackage.WorkAssignmentLedger;
import au.edu.eq.questionbank.ui.audit.CorpusDashboardPane;
import au.edu.eq.questionbank.ui.capture.AnswerCapturePane;
import au.edu.eq.questionbank.ui.capture.QuestionCapturePane;
import au.edu.eq.questionbank.ui.capture.SharedContextCapturePane;
import au.edu.eq.questionbank.ui.correction.LegacyQuestionMetadataDialog;
import au.edu.eq.questionbank.ui.correction.LegacyQuestionSplitDialog;
import au.edu.eq.questionbank.ui.correction.SharedContextCorrectionDialog;
import au.edu.eq.questionbank.ui.curriculum.CurriculumAuthoringPane;
import au.edu.eq.questionbank.ui.curriculum.CurriculumImportDialog;
import au.edu.eq.questionbank.ui.curriculum.CurriculumMappingReviewDialog;
import au.edu.eq.questionbank.ui.curriculum.CurriculumSelectorPane;
import au.edu.eq.questionbank.ui.curriculum.NewCurriculumDialog;
import au.edu.eq.questionbank.ui.exam.ExamAssetsPane;
import au.edu.eq.questionbank.ui.exam.ExamBuilderDialog;
import au.edu.eq.questionbank.ui.exam.ExamMetadataPane;
import au.edu.eq.questionbank.ui.exam.LegacyExamMappingDialog;
import au.edu.eq.questionbank.ui.exam.LegacyQuestionImportDialog;
import au.edu.eq.questionbank.ui.export.RevisionExportDialog;
import au.edu.eq.questionbank.ui.export.RevisionExportPresentation;
import au.edu.eq.questionbank.ui.export.RevisionExportTask;
import au.edu.eq.questionbank.ui.export.RevisionPdfExportTask;
import au.edu.eq.questionbank.ui.export.ScormExportTask;
import au.edu.eq.questionbank.ui.help.HelpDialog;
import au.edu.eq.questionbank.ui.model.CurriculumSelectionModel;
import au.edu.eq.questionbank.ui.model.CurriculumSelectionModelFactory;
import au.edu.eq.questionbank.ui.model.ExamBuilderDraft;
import au.edu.eq.questionbank.ui.model.ExamBuilderDraftFile;
import au.edu.eq.questionbank.ui.model.ExamSelectionOutcome;
import au.edu.eq.questionbank.ui.model.SqliteMockExamStore;
import au.edu.eq.questionbank.ui.pdf.PdfFilePicker;
import au.edu.eq.questionbank.ui.pdf.PdfWorkspacePane;
import au.edu.eq.questionbank.ui.pdf.SelectedPdf;
import au.edu.eq.questionbank.ui.search.ExamQuestionSelectionDialog;
import au.edu.eq.questionbank.ui.search.QuestionSearchDialog;
import au.edu.eq.questionbank.ui.search.QuestionSearchNarrowing;
import javafx.application.Application;
import javafx.application.Platform;
import javafx.beans.binding.Bindings;
import javafx.concurrent.Task;
import javafx.concurrent.Worker;
import javafx.geometry.Insets;
import javafx.geometry.Pos;
import javafx.scene.Node;
import javafx.scene.Scene;
import javafx.scene.control.Alert;
import javafx.scene.control.Button;
import javafx.scene.control.ButtonBar;
import javafx.scene.control.ButtonType;
import javafx.scene.control.CheckBox;
import javafx.scene.control.ChoiceDialog;
import javafx.scene.control.ComboBox;
import javafx.scene.control.Dialog;
import javafx.scene.control.Label;
import javafx.scene.control.Menu;
import javafx.scene.control.MenuBar;
import javafx.scene.control.MenuItem;
import javafx.scene.control.ProgressBar;
import javafx.scene.control.ProgressIndicator;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.SeparatorMenuItem;
import javafx.scene.control.SplitPane;
import javafx.scene.control.TextArea;
import javafx.scene.control.TextField;
import javafx.scene.control.TextInputDialog;
import javafx.scene.control.Tooltip;
import javafx.scene.layout.BorderPane;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Priority;
import javafx.scene.layout.Region;
import javafx.scene.layout.StackPane;
import javafx.scene.layout.VBox;
import javafx.stage.DirectoryChooser;
import javafx.stage.FileChooser;
import javafx.stage.Modality;
import javafx.stage.Stage;
import javafx.stage.Window;
import javafx.stage.WindowEvent;
import javafx.util.StringConverter;

/**
 * Composition root for the Exam Question Bank desktop application.
 * <p>
 * Workflow state and controls are delegated to focused panes for exam metadata,
 * PDF display, question capture, and answer capture.
 */
public class QuestionBankApplication extends Application {

	private static final int EXPORT_PROGRESS_WIDTH = 360;
	private static final int EXPORT_PROGRESS_SPACING = 10;
	private static final int AUTHORING_WINDOW_WIDTH = 1400;
	private static final int AUTHORING_WINDOW_HEIGHT = 900;
	private static final int FIRST_DUPLICATE_SUFFIX = 2;
	private static final double SECTION_SPACING = 10.0;
	private static final double PREVIEW_PANE_INITIAL_WIDTH = 525.0;
	private static final double PREVIEW_PANE_MIN_WIDTH = 400.0;
	private static final double SCENE_WIDTH = 1400.0;
	private static final double SCENE_HEIGHT = 900.0;
	private static final double INITIAL_WORKSPACE_DIVIDER_POSITION = PREVIEW_PANE_INITIAL_WIDTH / SCENE_WIDTH;
	private static final Insets PREVIEW_PANE_PADDING = new Insets(10);
	private static final Path LEGACY_PROPERTIES_FILE = Path.of("questionbank.properties").toAbsolutePath().normalize();
	private volatile long protectedOperationGeneration;
	private MenuItem examBuilderMenuItem;
	private MenuItem contributionImportMenuItem;
	private MenuItem deleteSubjectMenuItem;
	private boolean subjectDeletionEnabled;
	private boolean examDeletionEnabled;
	private boolean legacyImportEnabled;

	// Application configuration and lifecycle.
	private ApplicationConfig applicationConfig;
	private FocusRefreshRegistration primaryStageFocusRegistration;
	private boolean resourcesClosedForRestore;
	private ShutdownCoordinator shutdownCoordinator;

	// Repositories and application services.
	private BookletApplicabilityReviewRepository bookletApplicabilityReviewRepository;
	private BookletApplicabilityReviewService bookletApplicabilityReviewService;
	private ExamCorpusAuditService corpusDashboardAuditService;
	private SqliteExamAssetDeletionService examAssetDeletionService;
	private ExamLifecycleService examLifecycleService;
	private SqliteExamWriter examWriter;
	private QuestionRepository questionRepository;

	// Workspace layout and capture panes.
	private AnswerCapturePane answerCapturePane;
	private BorderPane applicationBody;
	private ApplicationBusyOverlay applicationBusyOverlay;

	// Keep both left-side modes as stable nodes. Switching modes re-parents the
	// existing pane rather than reconstructing capture controls and their state.
	private VBox captureWorkspaceModePane;

	// Capture scrolls only its task-specific Classification/Question/Answer body so
	// the Subject and Active Exam context remain continuously visible.
	private ScrollPane captureWorkspaceScrollPane;
	private VBox classificationContext;
	private CurriculumSelectionModel curriculumSelectionModel;
	private CurriculumSelectorPane curriculumSelectorPane;
	private ExamAssetsPane examAssetsPane;
	private ExamMetadataPane examMetadataPane;
	private QuestionCapturePane questionCapturePane;
	private BorderPane rootLayout;

	// The application-level Subject remains outside this host so the left workspace
	// can switch between Capture and Exam/Assets without replacing Working Subject.
	private StackPane workspaceModeHost;

	// The complete left workspace owns fixed context above the mode-specific
	// scrollable content and is the node mounted into the main SplitPane.
	private BorderPane workspacePreviewPane;
	private SplitPane workspaceSplitPane;

	// Dashboard state and navigation.
	private Runnable corpusDashboardCaptureReturnHandler;
	private VBox corpusDashboardHomePane;
	private boolean corpusDashboardLifecycleChangeRunning;
	private CorpusDashboardPane corpusDashboardPane;
	private long corpusDashboardRefreshGeneration;
	private boolean corpusDashboardReviewChangeRunning;

	// Working Subject refresh and context.
	private long questionSaveBusyRequest;
	private boolean restoringWorkingSubject;

	// Track the accepted workspace Subject separately so a rejected ComboBox change
	// can restore the previous value without changing either capture queue.
	private Subject workingSubject;
	private VBox workingSubjectContext;

	// Curriculum persistence joins the application-owned Working Subject refresh
	// rather than being read by CurriculumSelectorPane on the JavaFX thread.
	private Function<Subject, CurriculumSelectionModel.SubjectSnapshot> workingSubjectCurriculumSnapshotLoader;

	// Exam/Assets persistence participates in the same application-level Subject
	// generation as the shared Question snapshot.
	private Function<Subject, ExamAssetsPane.SubjectSnapshot> workingSubjectExamAssetsSnapshotLoader;

	// Every accepted Working Subject change advances this generation. Background
	// work from an earlier generation may finish, but it may never update current
	// UI.
	private long workingSubjectRefreshGeneration;

	// Legacy import and export workflows.
	private boolean legacyQuestionImportDashboardOwned;
	private boolean legacyQuestionPdfDirectorySeeded;
	private Path legacyQuestionSourceDirectory;

	// Legacy workbook intake may pause while the user creates missing authoritative
	// Exam/booklet structure in Exam/Assets.
	private PendingLegacyQuestionImport pendingLegacyQuestionImport;
	private MenuItem revisionExportMenuItem;
	private boolean revisionExportRunning;
	private MenuItem scormExportMenuItem;
	private boolean scormExportRunning;

	// Controls and initial workflow state (initialisation order retained).
	private final QuestionExtractor questionExtractor = new QuestionExtractor();
	private final PdfWorkspacePane pdfWorkspace = new PdfWorkspacePane();
	private final CaptureSelectionState captureSelectionState = new CaptureSelectionState();
	private Runnable applicationExitAction = Platform::exit;
	private ApplicationDataLock applicationDataLock;
	private boolean applicationStopped;
	private boolean restartAfterStop;
	private final Label activeExamBookletLabel = new Label("No Exam booklet selected");
	private final Button changeExamAssetsButton = new Button("Change Exam");
	private final StackPane corpusDashboardHost = new StackPane();

	// One loader supplies the complete Question snapshot used by both capture
	// panes.
	// Keeping it application-owned prevents duplicate repository reads per Subject
	// transition and provides a deterministic dependency for workflow tests.
	private Supplier<List<Question>> workingSubjectQuestionSnapshotLoader = List::of;
	private final Button returnToCorpusDashboardButton = new Button("Return to Corpus Dashboard");
	private final HBox corpusDashboardSubjectHost = new HBox();
	private final VBox workspaceSubjectHost = new VBox();
	private long dashboardReturnDiagnosticId;
	private Path applicationPropertiesFile = ApplicationPaths.propertiesFile();
	private Runnable applicationRestartAction = this::restartApplicationAfterShutdown;
	private final ApplicationRestartService applicationRestartService = new ApplicationRestartService();
	private PerformanceRecorder performanceRecorder = new PerformanceRecorder(false,
			ApplicationPaths.diagnosticsDirectory().resolve("performance.csv"));
	private PerformanceCorpusCheckpointRecorder performanceCorpusCheckpointRecorder;
	private PerformanceFxStallProbe performanceFxStallProbe;
	private PerformanceRuntimeSampler performanceRuntimeSampler;
	private ScreenAwareWindows screenAwareWindows;
	private ContributorAssignmentDashboardContextResolver.Context activeAssignmentContext;
	private ContributorAssignmentDashboardContextResolver contributorAssignmentResolver;
	private SqliteContributorAssignmentSessionRepository contributorAssignments;
	private boolean assignmentSelectionInProgress;
	private final Button assignmentRemoveButton = new Button("Remove Unchanged Assignment");
	private boolean contributorRemovalRunning;
	private final ComboBox<SqliteContributorAssignmentSessionRepository.Session> assignmentSelector = new ComboBox<>();
	private final HBox assignmentToolbar = new HBox(SECTION_SPACING);
	private boolean contributorAssignmentIssuanceRunning;
	private long contributorAssignmentInstallationRequest;
	private MenuItem contributionExportMenuItem;
	private boolean contributionExportRunning;
	private MenuItem subjectSnapshotExportMenuItem;
	private boolean packageImportInProgress;
	private final StackPane corpusDashboardCurriculumHost = new StackPane();
	private Menu curriculumMenu;
	private Map<UUID, String> assignmentDisplayLabels = Map.of();
	private long contributorContextRefreshGeneration;
	private Subject corpusDashboardSubject;
	private UUID removableContributorAssignmentId;
	private final DashboardRefreshProgress corpusDashboardRefreshProgress = new DashboardRefreshProgress();
	private boolean corpusDashboardRefreshStopped;
	private Task<CorpusDashboardSnapshot> corpusDashboardRefreshTask;
	private MenuItem revisionPdfExportMenuItem;
	private boolean revisionPdfExportRunning;

	/**
	 * Creates the desktop application instance initialized by JavaFX.
	 */
	public QuestionBankApplication() {
	}

	/**
	 * Launches the desktop application.
	 *
	 * @param args command-line arguments passed to JavaFX
	 */
	public static void main(String[] args) {
		launch(args);
	}

	/**
	 * Dismisses a non-cancellable publication dialog after its task has reached a
	 * terminal state.
	 *
	 * <p>
	 * The dialog has no close buttons while publication is active. Once work has
	 * finished, restore a valid JavaFX close mechanism before requesting closure.
	 */
	static void dismissCompletedProgress(Alert progress) {
		Objects.requireNonNull(progress, "progress");
		progress.setOnCloseRequest(null);
		progress.getButtonTypes().setAll(ButtonType.CLOSE);
		progress.close();
	}

	/**
	 * Resolves configuration and acquires directory ownership before opening data.
	 * A duplicate launch exits quietly; genuine startup failures remain visible.
	 *
	 * @param stage primary application window
	 * @throws Exception if unexpected startup or resource cleanup fails
	 */
	@Override
	public void start(Stage stage) throws Exception {
		screenAwareWindows = new ScreenAwareWindows();
		Path propertiesFile = ApplicationPaths.propertiesFile();
		ApplicationConfig config;
		try {

			// Installed builds store writable configuration under the user's application
			// directory. During the transition, an existing working-directory
			// questionbank.properties file is copied there once and remains untouched.
			config = ApplicationConfig.loadOrCreate(propertiesFile, LEGACY_PROPERTIES_FILE,
					ApplicationPaths.defaultDataRoot());
		} catch (ConfigurationException e) {
			showStartupError("Configuration Error", e.getMessage());
			return;
		} catch (IOException e) {
			showStartupError("Configuration Error", "Could not prepare application configuration:\n" + e.getMessage());
			return;
		}
		try {
			applicationDataLock = ApplicationDataLock.tryAcquire(config.dataRoot());
		} catch (IOException | RuntimeException failure) {
			showStartupError("Data Directory Error", "Could not lock the application data directory:\n"
					+ config.dataRoot() + "\n\n" + failure.getMessage());
			applicationExitAction.run();
			return;
		}
		if (applicationDataLock == null) {
			applicationExitAction.run();
			return;
		}
		boolean started = false;
		try {
			SqliteDatabase database = new SqliteDatabase(config.databasePath());

			// Database schema upgrades may occur before layout inspection, but no ordinary
			// repository/UI workflow is allowed to use managed path semantics until the
			// Subject-first guard is satisfied.
			database.initialiseSchema();
			new DataLayoutMigrationStartupGuard(config, database).requireCurrentLayout();
			var pendingSubjectCleanup = ManagedAssetPublicationRecovery.recoverPending(config);
			startApplication(stage, config);
			SubjectDeletionDialog.showPendingCleanup(stage, pendingSubjectCleanup);
			started = true;
		} catch (DataLayoutMigrationRequiredException e) {
			showStartupError("Data Migration Required", """
					This data directory still uses managed files from the pre-Sprint-14 layout.

					The application will not open it with mixed old and new path semantics.

					Configuration:
					%s

					Data root:
					%s

					Run a migration dry-run using the application configuration:

					  --config "%s" --dry-run

					Resolve every reported blocker. If an old curriculum workbook is reported,
					assign it explicitly with:

					  --assign-workbook "<legacy-relative.xlsx>" "<Subject>" "<Version>"

					Then run the same command using --apply.

					%s
					""".formatted(propertiesFile, config.dataRoot(), propertiesFile, e.getMessage()));
		} catch (IncompatibleDatabaseException e) {
			showStartupError("Database Upgrade Required", """
					The existing question-bank database contains old development question data
					that cannot be migrated safely to the current database format.

					Delete the existing database and restart the application.

					Database:
					%s

					You will need to re-import the curriculum and exam data afterwards.
					""".formatted(config.databasePath()));
		} catch (IOException e) {
			showStartupError("Data Migration Check Failed", """
					The application could not verify the managed-data layout safely.

					Data root:
					%s

					%s
					""".formatted(config.dataRoot(), e.getMessage()));
		} catch (SQLException e) {
			showStartupError("Database Error", """
					The question-bank database could not be opened or upgraded.

					Database:
					%s

					%s
					""".formatted(config.databasePath(), e.getMessage()));
		} finally {
			if (!started) {
				try {
					stop();
				} finally {
					applicationExitAction.run();
				}
			}
		}
	}

	/**
	 * Releases application resources and directory ownership. A requested restart
	 * launches only after all cleanup and lock release have completed.
	 *
	 * @throws Exception if application resources cannot be closed
	 */
	@Override
	public void stop() throws Exception {
		if (applicationStopped) {
			return;
		}
		applicationStopped = true;
		try {
			closeApplicationResources();
		} finally {
			if (applicationDataLock != null) {
				applicationDataLock.close();
				applicationDataLock = null;
			}
		}
		if (restartAfterStop) {
			restartAfterStop = false;
			launchReplacementApplication();
		}
	}

	private void abandonCorpusDashboardRefresh() {
		if (!corpusDashboardRefreshProgress.isPending()) {
			return;
		}
		long abandonedGeneration = corpusDashboardRefreshGeneration;
		Task<CorpusDashboardSnapshot> abandonedTask = corpusDashboardRefreshTask;

		// Invalidate authority before cancellation can dispatch a callback.
		corpusDashboardRefreshGeneration++;
		corpusDashboardRefreshTask = null;
		corpusDashboardRefreshProgress.finish(abandonedGeneration);
		if (abandonedTask != null) {
			abandonedTask.cancel();
		}
	}

	private void activateExamBookletSubject(Subject subject) {

		// Activate the booklet's Subject before deriving any Question-capture
		// defaults from the newly active booklet.
		activateExamSubject(subject);
		if (questionCapturePane != null) {

			// Reopening an existing booklet must reapply its format only to the fresh
			// new-question entry state.
			questionCapturePane.refreshForActiveBooklet();
		}

		// Exam/booklet identity is application capture context and remains visible
		// independently of the current Question classification.
		refreshActiveExamContext();
	}

	private void activateExamSubject(Subject subject) {
		curriculumSelectorPane.selectSubject(subject);
	}

	private boolean activateImportedQuestion(Question question, ApplicationConfig config) {
		if (question == null) {
			throw new NullPointerException("question");
		}
		ExamBooklet activeBooklet = examMetadataPane.getBooklet();
		if (activeBooklet != null && activeBooklet.getId() == question.getBooklet().getId()
				&& pdfWorkspace.hasExamPdf()) {
			if (pdfWorkspace.getDisplayedDocument() != PdfWorkspacePane.DocumentMode.EXAM) {
				pdfWorkspace.showDocument(PdfWorkspacePane.DocumentMode.EXAM);
			}
			return true;
		}
		PdfStore pdfStore = createExamPdfStore(config);
		Path pdfPath;
		try {
			pdfPath = pdfStore.resolve(question.getBooklet().getSourceDocument().getRelativePath());
		} catch (IllegalArgumentException e) {
			showAlert(Alert.AlertType.ERROR, "Question Capture", "The stored exam PDF path is invalid.",
					e.getMessage());
			return false;
		}
		if (!Files.isRegularFile(pdfPath)) {
			showAlert(Alert.AlertType.ERROR, "Question Capture", "The stored exam PDF is unavailable.",
					pdfPath.toString());
			return false;
		}
		try {
			pdfWorkspace.openExamPdf(pdfPath);
			examMetadataPane.activateExistingBooklet(question.getBooklet(), pdfPath);
			return true;
		} catch (RuntimeException e) {
			showAlert(Alert.AlertType.ERROR, "Question Capture", "The stored exam PDF could not be opened.",
					e.getMessage());
			return false;
		}
	}

	private void addSubject(Stage primaryStage, SqliteDatabase database, CurriculumSelectorPane selectorPane) {

		// Creating and immediately activating a Subject is a Working Subject change.
		// Preserve the existing safeguard against abandoning unsaved capture work.
		if (!allowWorkingSubjectChange()) {
			return;
		}
		TextInputDialog dialog = new TextInputDialog();
		dialog.initOwner(primaryStage);
		dialog.setTitle("Add Subject");
		dialog.setHeaderText("Create a new Subject");
		dialog.setContentText("Subject name:");
		dialog.getEditor().setId("new-subject-name");
		Optional<String> result = dialog.showAndWait();
		if (result.isEmpty()) {
			return;
		}
		String subjectName = result.get().strip();
		if (subjectName.isBlank()) {
			showAlert(Alert.AlertType.WARNING, "Add Subject", "Subject name is required.",
					"Enter a name for the new Subject.");
			return;
		}

		// Treat names case-insensitively at the UI boundary so entries such as
		// Chemistry and chemistry cannot become separate application Subjects.
		boolean subjectAlreadyExists = curriculumSelectionModel.getSubjects().stream()
				.anyMatch(subject -> subject.getName().equalsIgnoreCase(subjectName));
		if (subjectAlreadyExists) {
			showAlert(Alert.AlertType.WARNING, "Add Subject", "That Subject already exists.",
					"Choose the existing Subject from the Subject list.");
			return;
		}
		try {
			Subject createdSubject = new SqliteCurriculumWriter(database).insertSubject(subjectName);

			// Reload from the authoritative repository before selecting the newly
			// persisted Subject so the ComboBox contains its real persistent identity.
			selectorPane.refreshSubjects();
			selectorPane.selectSubject(createdSubject);
		} catch (SQLException exception) {
			showAlert(Alert.AlertType.ERROR, "Add Subject", "The Subject could not be created.",
					exception.getMessage());
		}
	}

	private boolean allowAnswerCaptureTransition() {
		if (applicationBusyOverlay != null && applicationBusyOverlay.isBusy()) {
			return false;
		}
		if (captureSelectionState.isOwnedBy(CaptureSelectionOwner.ANSWER)) {
			showAlert(Alert.AlertType.WARNING, "Answer capture", "Answer selection pending",
					"Add or clear the current answer selection before changing the answer target or PDF.");
			return false;
		}
		if (answerCapturePane == null || !answerCapturePane.hasAcceptedRegions()) {
			return true;
		}
		ButtonType discardButton = new ButtonType("Discard regions", ButtonBar.ButtonData.OK_DONE);
		ButtonType keepButton = new ButtonType("Keep current answer", ButtonBar.ButtonData.CANCEL_CLOSE);
		Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
		alert.setTitle("Unsaved answer regions");
		alert.setHeaderText("Discard accepted answer regions?");
		alert.setContentText("The current answer has accepted regions that have not been saved.");
		alert.getButtonTypes().setAll(discardButton, keepButton);
		Optional<ButtonType> result = alert.showAndWait();
		return result.isPresent() && result.get() == discardButton;
	}

	private boolean allowAnswerPdfReplacement() {
		boolean captureWorkInProgress = captureSelectionState.hasPendingSelection()
				|| questionCapturePane.hasAcceptedRegions() || answerCapturePane.hasAcceptedRegions()
				|| questionCapturePane.isCapturingSharedContext() || questionCapturePane.isSaveInProgress()
				|| answerCapturePane.isSaveInProgress() || answerCapturePane.isEditingAnswer();
		if (!captureWorkInProgress) {
			return true;
		}

		// AnswerFile correction can invalidate persisted Answer regions and rebuild the
		// unanswered queue. No transient Answer edit or capture may survive that
		// change.
		showAlert(Alert.AlertType.WARNING, "Replace Answer PDF", "Capture work is in progress",
				"Save, clear or cancel the current Question, Shared Context or Answer work before replacing the Answer PDF.");
		return false;
	}

	private boolean allowCorpusDashboardReturn() {
		boolean blockingAnswerEdit = answerCapturePane.isEditingAnswer()
				&& !answerCapturePane.canAbandonMcqExplanationCapture();
		boolean captureWorkInProgress = captureSelectionState.hasPendingSelection()
				|| questionCapturePane.hasAcceptedRegions() || answerCapturePane.hasAcceptedRegions()
				|| questionCapturePane.isSaveInProgress() || answerCapturePane.isSaveInProgress() || blockingAnswerEdit;
		if (!captureWorkInProgress) {

			// Selecting a Question with unresolved Shared Context automatically
			// starts context capture. Capture mode alone does not mean that
			// any PDF region has been selected or accepted.
			//
			// The guards above still protect pending selections, accepted
			// Question and Shared Context regions, and active saves.
			return true;
		}
		showAlert(Alert.AlertType.WARNING, "Corpus Dashboard", "Capture work is in progress",
				"Save, clear or cancel the current Question, Shared Context or Answer work "
						+ "before returning to the Corpus Dashboard.");
		return false;
	}

	private boolean allowCurriculumModification(String title) {
		if (workingSubject == null) {
			showAlert(Alert.AlertType.WARNING, title, "No Subject is selected.",
					"Select a Subject on the Corpus Dashboard.");
			return false;
		}
		if (isWorkingSubjectSnapshotExportRestricted()) {
			showAlert(Alert.AlertType.WARNING, title, "This Curriculum is read-only.",
					"Curriculum changes must be made in the " + "authoritative coordinator installation.");
			return false;
		}
		return true;
	}

	private boolean allowExamAssetInspection(Exam exam) {
		Objects.requireNonNull(exam, "exam");
		if (workingSubject == null || exam.getSubject().getId() != workingSubject.getId()) {
			showAlert(Alert.AlertType.WARNING, "Exam / Assets", "The selected Exam is outside the Working Subject.",
					"Return to the current Corpus Dashboard and try again.");
			return false;
		}
		try {
			ContributorCorpusScope scope = new ContributorCorpusScopeResolver(
					new SqliteDatabase(applicationConfig.databasePath())).resolve(workingSubject);
			if (scope.includes(exam)) {
				return true;
			}
			showAlert(Alert.AlertType.WARNING, "Exam / Assets",
					"The selected Exam is outside the current corpus authority.",
					"Select the appropriate active Work Assignment or Working Subject first.");
			return false;
		} catch (SQLException failure) {
			showAlert(Alert.AlertType.ERROR, "Exam / Assets", "Exam asset authority could not be established.",
					failureMessage(failure));
			return false;
		}
	}

	private boolean allowExamAssetsTransition() {
		boolean captureWorkInProgress = captureSelectionState.hasPendingSelection()
				|| questionCapturePane.hasAcceptedRegions() || answerCapturePane.hasAcceptedRegions()
				|| questionCapturePane.isCapturingSharedContext() || questionCapturePane.isSaveInProgress()
				|| answerCapturePane.isSaveInProgress() || answerCapturePane.isEditingAnswer();
		if (!captureWorkInProgress) {
			return true;
		}

		// Exam/Assets can later change the active source structure, so never leave
		// Capture mode while unsaved work still depends on its current Exam or PDF.
		showAlert(Alert.AlertType.WARNING, "Exam / Assets", "Capture work is in progress",
				"Save, clear or cancel the current Question, Shared Context or Answer work before managing Exam assets.");
		return false;
	}

	private boolean allowExamImportConfirmation() {
		if (captureSelectionState.isOwnedBy(CaptureSelectionOwner.QUESTION)) {

			// Do not allow the active exam to change while a Question selection is pending.
			showAlert(Alert.AlertType.WARNING, "Open Exam for Capture", "Question selection pending",
					"Add or clear the current question selection before opening another exam for capture.");
			return false;
		}
		return confirmDiscardAcceptedQuestionRegions();
	}

	private boolean allowExamLifecycleChange() {
		boolean captureWorkInProgress = captureSelectionState.hasPendingSelection()
				|| questionCapturePane.hasAcceptedRegions() || answerCapturePane.hasAcceptedRegions()
				|| questionCapturePane.isCapturingSharedContext() || questionCapturePane.isSaveInProgress()
				|| answerCapturePane.isSaveInProgress() || answerCapturePane.isEditingAnswer();
		if (!captureWorkInProgress) {
			return true;
		}

		// Completing or reactivating changes which structural operations persistence
		// will accept, so do not change lifecycle underneath unfinished capture work.
		showAlert(Alert.AlertType.WARNING, "Exam State", "Capture work is in progress",
				"Save, clear or cancel the current Question, Shared Context or Answer work before changing the Exam state.");
		return false;
	}

	private boolean allowPdfPageNavigation() {
		if (!captureSelectionState.hasPendingSelection()) {
			return true;
		}
		showAlert(Alert.AlertType.WARNING, "Selection pending", "Selection pending",
				"Add or clear the current selection before changing PDF pages.");
		return false;
	}

	private boolean allowProtectedOutput(Subject subject, ApplicationConfig config, String title) {
		try {
			if (subject == null || !Objects.equals(subject, workingSubject)) {
				throw new IllegalStateException("Select the requested Working Subject before starting output.");
			}
			outputScopeLookup(config).apply(subject);
			return true;
		} catch (RuntimeException failure) {
			showAlert(Alert.AlertType.WARNING, title, "Output is unavailable in the current context.",
					failure.getMessage());
			return false;
		}
	}

	private boolean allowQuestionPdfReplacement() {
		boolean captureWorkInProgress = captureSelectionState.hasPendingSelection()
				|| questionCapturePane.hasAcceptedRegions() || answerCapturePane.hasAcceptedRegions()
				|| questionCapturePane.isCapturingSharedContext() || questionCapturePane.isSaveInProgress()
				|| answerCapturePane.isSaveInProgress();
		if (!captureWorkInProgress) {
			return true;
		}

		// Replacing the Question PDF invalidates persisted source coordinates and may
		// rebuild capture queues, so no unsaved capture state may remain active.
		showAlert(Alert.AlertType.WARNING, "Replace Question PDF", "Capture work is in progress",
				"Save, add, clear or cancel the current Question, Shared Context or Answer capture before replacing the Question PDF.");
		return false;
	}

	private boolean allowWorkingSubjectChange() {
		if (applicationBusyOverlay != null && applicationBusyOverlay.isBusy()) {
			return false;
		}
		boolean captureWorkInProgress = captureSelectionState.hasPendingSelection()
				|| questionCapturePane.hasAcceptedRegions() || answerCapturePane.hasAcceptedRegions()
				|| questionCapturePane.isCapturingSharedContext() || questionCapturePane.isSaveInProgress()
				|| answerCapturePane.isSaveInProgress() || answerCapturePane.isEditingAnswer();
		if (!captureWorkInProgress) {
			return true;
		}

		// Subject changes rebuild capture queues and can invalidate the active Exam.
		// Never permit that transition while unsaved capture or Answer-edit state still
		// depends on the current Subject or PDF.
		showAlert(Alert.AlertType.WARNING, "Working Subject", "Capture work is in progress",
				"Add, clear, save or cancel the current Question, shared-context or Answer capture before changing Working Subject.");
		return false;
	}

	private String applicationVersion() {

		// Read the Maven-filtered application metadata so About, backups, version
		// information and later packaging all use the same authoritative version.
		return au.edu.eq.questionbank.ApplicationVersion.current();
	}

	private void applyCorpusDashboardBulkResponseType(List<Question> questions, QuestionResponseType responseType) {
		if (questions == null) {
			throw new NullPointerException("questions");
		}
		if (responseType == null) {
			throw new NullPointerException("responseType");
		}
		if (questions.isEmpty()) {
			return;
		}
		String responseTypeLabel = switch (responseType) {
		case MULTIPLE_CHOICE -> "Multiple choice";
		case WRITTEN_RESPONSE -> "Written response";
		case UNKNOWN -> throw new IllegalArgumentException("UNKNOWN cannot be applied as a bulk resolution");
		};
		ButtonType applyButton = new ButtonType("Apply", ButtonBar.ButtonData.OK_DONE);
		Alert confirmation = new Alert(Alert.AlertType.CONFIRMATION);
		if (corpusDashboardHomePane != null && corpusDashboardHomePane.getScene() != null) {

			// Keep confirmation attached to the main application window now that the
			// Dashboard is no longer a modal Dialog.
			confirmation.initOwner(corpusDashboardHomePane.getScene().getWindow());
		}
		confirmation.setTitle("Resolve Response Types");
		confirmation.setHeaderText("Set " + questions.size() + " selected question(s) to " + responseTypeLabel + "?");
		confirmation.setContentText("Only the response type will be changed.");
		confirmation.getButtonTypes().setAll(applyButton, ButtonType.CANCEL);
		if (confirmation.showAndWait().orElse(ButtonType.CANCEL) != applyButton) {
			return;
		}
		LegacyQuestionMetadataService metadataService = new LegacyQuestionMetadataService(
				new SqliteDatabase(applicationConfig.databasePath()));
		try {

			// Preserve the existing bulk-resolution persistence boundary, then rebuild
			// both capture queues and the home Dashboard from authoritative persistence.
			metadataService.resolveUnknownResponseTypes(questions, responseType);
			questionCapturePane.refreshImportedQuestions();
			answerCapturePane.refreshQuestions();
			refreshCorpusDashboardHome(questions.getFirst().getId());
		} catch (IllegalArgumentException | IllegalStateException exception) {
			showAlert(Alert.AlertType.ERROR, "Resolve Response Types",
					"The selected response types could not be saved.", exception.getMessage());

			// Failed persistence is followed by a fresh Dashboard generation so stale
			// presentation never survives the error.
			refreshCorpusDashboardHome(questions.getFirst().getId());
		}
	}

	private void applyDashboardAuthority(CorpusDashboardPane dashboard, CorpusDashboardSnapshot snapshot) {
		try (var _ = DashboardPerformanceScope.start("dashboard.authority.publish")) {
			UUID expectedAssignmentId = activeAssignmentContext == null ? null
					: activeAssignmentContext.session().assignmentId();
			if (!Objects.equals(expectedAssignmentId, snapshot.assignmentId())) {
				throw new IllegalStateException("Dashboard authority does not match the selected assignment.");
			}
			boolean readOnly = snapshot.importedSubject()
					|| (activeAssignmentContext == null && snapshot.installedContributorSubject());
			dashboard.setAssignmentExamScope(activeAssignmentContext == null ? null
					: Long.valueOf(activeAssignmentContext.session().examLocalId()));
			dashboard.setContributorBaselineQuestionIds(snapshot.baselineQuestionIds());
			dashboard.setContributorBaselineAnswerIds(snapshot.baselineAnswerIds());
			answerCapturePane.setContributorBaselineAnswerIds(snapshot.baselineAnswerIds());
			dashboard.setReadOnlyContext(snapshot.coordinatorExamLocks(), readOnly);
			removableContributorAssignmentId = snapshot.removableAssignmentId();
			dashboard.setDisable(false);
			updateContributorAssignmentActions();
		}
	}

	private void applyInstalledContributorAssignment(WorkAssignmentInstallationCoordinator.Result result,
			Consumer<Throwable> completionHandler) throws SQLException {
		Objects.requireNonNull(result, "result");
		var installed = contributorAssignmentResolver.active()
				.orElseThrow(() -> new IllegalStateException("The installer did not activate the assignment."));
		if (!installed.session().assignmentId().equals(result.assignmentId())) {
			throw new IllegalStateException(
					"The installed assignment identity does not match " + "the active contributor session.");
		}

		// Installation may have introduced a new Subject. Retain the
		// installation's busy ownership until capture and Dashboard
		// publication have both completed.
		refreshContributorAssignmentContext(installed, true, completionHandler);
	}

	private void backupNow(Stage primaryStage, ApplicationConfig config) {
		DirectoryChooser chooser = new DirectoryChooser();
		chooser.setTitle("Choose Backup Destination");
		File selectedDirectory = chooser.showDialog(primaryStage);
		if (selectedDirectory == null) {
			return;
		}
		try {
			DefaultBackupService backupService = new DefaultBackupService(config, applicationVersion());
			BackupResult result = backupService.createBackup(BackupRequest.full(selectedDirectory.toPath()));
			showAlert(Alert.AlertType.INFORMATION, "Backup", "Backup completed successfully.",
					"The full question-bank backup was saved to:\n\n" + result.backupPath());
		} catch (BackupException e) {
			showAlert(Alert.AlertType.ERROR, "Backup", "The backup could not be completed.", failureMessage(e));
		}
	}

	private long beginCorpusDashboardRefresh() {
		long generation = ++corpusDashboardRefreshGeneration;

		// Previous workers may finish their diagnostic and completion
		// lifecycles, but no longer own the current Dashboard refresh.
		corpusDashboardRefreshTask = null;
		corpusDashboardRefreshProgress.begin(generation);
		return generation;
	}

	private void bindExamAssetsDashboardReturn(Runnable handler) {
		if (handler == null) {

			// Ordinary Exam/Assets use has no Dashboard navigation session to preserve.
			examAssetsPane.clearCorpusDashboardReturnHandler();
			return;
		}

		// Keep one application-level Dashboard session while its visible Return action
		// moves between Exam/Assets and Capture.
		setCorpusDashboardCaptureReturn(handler);
		examAssetsPane.setCorpusDashboardReturnHandler(this::returnToCorpusDashboardFromExamAssets);
	}

	private boolean blockWhileCaptureSaveInProgress(String actionDescription) {
		boolean questionSaveInProgress = questionCapturePane != null && questionCapturePane.isSaveInProgress();
		boolean answerSaveInProgress = answerCapturePane != null && answerCapturePane.isSaveInProgress();
		if (!questionSaveInProgress && !answerSaveInProgress) {
			return false;
		}

		// Save protection is application-wide and does not depend on a particular
		// Stage; the action description supplies the user-facing context.
		showAlert(Alert.AlertType.WARNING, "Save in progress", "Save in progress",
				"Wait for the current Question or Answer save to finish before " + actionDescription + ".");
		return true;
	}

	private Map<UUID, String> buildAssignmentDisplayLabels(SqliteDatabase database,
			List<SqliteContributorAssignmentSessionRepository.Session> sessions) throws SQLException {
		SqliteExamWriter writer = new SqliteExamWriter(database);
		Map<Long, List<Exam>> examsBySubject = new HashMap<>();
		Map<UUID, String> descriptions = new LinkedHashMap<>();
		Map<UUID, String> subjectNames = new HashMap<>();
		for (var session : sessions) {
			var context = contributorAssignmentResolver.require(session.assignmentId());
			Subject subject = context.subject();
			List<Exam> exams = examsBySubject.get(subject.getId());
			if (exams == null) {
				exams = writer.findExamsForSubject(subject);
				examsBySubject.put(subject.getId(), exams);
			}
			Exam exam = exams.stream().filter(candidate -> candidate.getId() == session.examLocalId()).findFirst()
					.orElseThrow(() -> new SQLException("Assigned Exam metadata is unavailable"));
			String description = "%s %d %s".formatted(exam.getProvider().getName(), exam.getYear(), exam.getName());
			descriptions.put(session.assignmentId(), description);
			subjectNames.put(session.assignmentId(), subject.getName());
		}

		// Include Subject only when the ordinary Exam description
		// does not distinguish the available assignments.
		Map<String, Long> descriptionCounts = descriptions.values().stream()
				.collect(Collectors.groupingBy(description -> description, Collectors.counting()));
		Map<UUID, String> labels = new LinkedHashMap<>();
		descriptions.forEach((id, description) -> {
			String label = descriptionCounts.get(description) > 1 ? subjectNames.get(id) + " — " + description
					: description;
			labels.put(id, label);
		});

		// Retain unambiguous selection even if two assignments
		// have identical Subject and Exam descriptions.
		Map<String, Long> labelCounts = labels.values().stream()
				.collect(Collectors.groupingBy(label -> label, Collectors.counting()));
		labels.replaceAll((id, label) -> labelCounts.get(label) > 1 ? label + " (" + id + ")" : label);
		return Map.copyOf(labels);
	}

	private boolean canActivateExamAssetsCapture(ExamBooklet booklet) throws SQLException {
		Exam exam = booklet.getExam();
		if (examAssetsPane == null || examAssetsPane.isInspectionOnly() || workspaceModeHost == null
				|| !workspaceModeHost.getChildren().contains(examAssetsPane) || workingSubject == null
				|| exam.getSubject().getId() != workingSubject.getId()) {
			return false;
		}
		SqliteDatabase database = new SqliteDatabase(applicationConfig.databasePath());
		ContributorCorpusScope scope = new ContributorCorpusScopeResolver(database).resolve(workingSubject);
		if (!scope.includes(exam)) {
			return false;
		}
		if (scope.context() != ContributorCorpusScope.Context.COORDINATOR
				&& scope.context() != ContributorCorpusScope.Context.CONTRIBUTOR) {
			return false;
		}
		SqliteExamWriter writer = new SqliteExamWriter(database);

		// Use persisted lifecycle rather than the potentially older
		// Exam object held by the selected JavaFX control.
		Exam persistedExam = writer.findExamsForSubject(workingSubject).stream()
				.filter(candidate -> candidate.getId() == exam.getId()).findFirst().orElse(null);
		if (persistedExam == null || persistedExam.isComplete()) {
			return false;
		}
		if (scope.context() == ContributorCorpusScope.Context.COORDINATOR
				&& new SqliteCoordinatorExamLockRepository(database).find(exam.getId()).isPresent()) {
			return false;
		}

		// A previously displayed booklet may have been removed
		// since the workspace snapshot was published.
		return writer.findExamBooklets(persistedExam).stream()
				.anyMatch(candidate -> candidate.getId() == booklet.getId());
	}

	private void cancelPendingLegacyQuestionImport() {

		// User cancellation abandons the pending workbook transaction but may also need
		// to return control to the Dashboard that originally launched it.
		clearPendingLegacyQuestionImport();
		finishLegacyQuestionImportDashboardReturn();
	}

	private void changeContributorAssignment(UUID assignmentId) {
		if (assignmentId == null) {
			refreshContributorAssignmentToolbar();
			return;
		}
		if (contributorRemovalRunning || contributionExportRunning
				|| (applicationBusyOverlay != null && applicationBusyOverlay.isBusy())) {
			return;
		}
		if (!allowWorkingSubjectChange()) {
			refreshContributorAssignmentToolbar();
			return;
		}
		var previousContext = activeAssignmentContext;
		ContributorAssignmentDashboardContextResolver.Context nextContext;
		try {

			// Validate the target before accepting its persistent selection.
			nextContext = contributorAssignmentResolver.require(assignmentId);
			contributorAssignments.select(assignmentId);
		} catch (SQLException | RuntimeException failure) {
			try {
				if (previousContext == null) {
					contributorAssignments.clearActive();
				} else {
					contributorAssignments.select(previousContext.session().assignmentId());
				}
				activeAssignmentContext = previousContext;
				refreshContributorAssignmentToolbar();
			} catch (SQLException | RuntimeException rollbackFailure) {
				failure.addSuppressed(rollbackFailure);
			}
			showAlert(Alert.AlertType.ERROR, "Contributor Assignment", "The assignment could not be selected.",
					failureMessage(failure));
			return;
		}

		// Once persistence accepts the selection, presentation failures
		// must not expose an editable Dashboard for the previous assignment.
		refreshContributorAssignmentContext(nextContext, false, failure -> {
			if (failure != null && !(failure instanceof CancellationException)) {
				showAlert(Alert.AlertType.ERROR, "Contributor Assignment",
						"The assignment was selected, but its " + "Dashboard could not be refreshed.",
						failureMessage(failure));
			}
		});
	}

	private void changeCorpusDashboardBookletReview(ExamBooklet booklet, boolean reviewed) {
		if (booklet == null) {
			throw new NullPointerException("booklet");
		}
		if (corpusDashboardReviewChangeRunning || corpusDashboardLifecycleChangeRunning) {
			return;
		}
		Subject dashboardSubject = workingSubject;
		long subjectGeneration = workingSubjectRefreshGeneration;
		CorpusDashboardPane initiatingDashboard = corpusDashboardPane;
		corpusDashboardReviewChangeRunning = true;
		if (initiatingDashboard != null) {
			initiatingDashboard.setApplicabilityReviewChangeInProgress(true);
		}
		Task<Void> task = new ApplicationBackgroundTask<>(() -> {

			// Eligibility checks and SQLite writes run off the FX thread.
			bookletApplicabilityReviewService.setReviewed(booklet, reviewed);
			return null;
		});
		task.setOnSucceeded(_ -> {
			if (dashboardSubject == null) {
				finishCorpusDashboardReviewChange(initiatingDashboard);
				return;
			}

			// A new background snapshot reloads the persisted review IDs,
			// recalculates the Exam status and updates Mark Complete.
			loadCorpusDashboardHome(dashboardSubject, subjectGeneration, -1L,
					() -> finishCorpusDashboardReviewChange(initiatingDashboard));
		});
		task.setOnFailed(_ -> {
			finishCorpusDashboardReviewChange(initiatingDashboard);
			showAlert(Alert.AlertType.ERROR, "Applicability Review", "The booklet review status could not be changed.",
					failureMessage(task.getException()));
		});
		Thread thread = new Thread(task, "corpus-dashboard-applicability-review-" + booklet.getId());
		thread.setDaemon(true);
		thread.start();
	}

	private void changeCorpusDashboardExamState(Exam exam, ExamCaptureState targetState) {
		if (exam == null) {
			throw new NullPointerException("exam");
		}
		if (targetState == null) {
			throw new NullPointerException("targetState");
		}
		if (exam.getCaptureState() == targetState) {
			return;
		}
		if (corpusDashboardLifecycleChangeRunning) {

			// The Dashboard button is also disabled while busy, but retain an
			// application-level guard against duplicate programmatic requests.
			return;
		}
		if (!allowExamLifecycleChange()) {
			return;
		}

		// Completing an Exam remains an explicit user decision because it locks
		// structural changes. Reactivation is immediately reversible and needs no
		// second confirmation.
		if (targetState == ExamCaptureState.COMPLETE && !confirmCorpusDashboardExamCompletion()) {
			return;
		}
		CorpusDashboardPane initiatingDashboard = corpusDashboardPane;
		Subject dashboardSubject = workingSubject;
		long subjectGeneration = workingSubjectRefreshGeneration;
		corpusDashboardLifecycleChangeRunning = true;
		if (initiatingDashboard != null) {
			initiatingDashboard.setExamLifecycleChangeInProgress(true);
		}
		Task<Exam> task = new ApplicationBackgroundTask<>(() -> {

			// Reassess corpus and applicability readiness off the JavaFX thread.
			// The lifecycle service owns the COMPLETE decision; the writer owns
			// the actual persisted state transition.
			return examLifecycleService.setCaptureState(exam, targetState);
		});
		task.setOnSucceeded(_ -> {
			Exam updatedExam = task.getValue();

			// Capture may still retain an immutable booklet snapshot for this Exam.
			// Synchronise that lightweight application state only after persistence has
			// succeeded.
			synchroniseActiveExamLifecycle(updatedExam);
			if (dashboardSubject == null) {
				finishCorpusDashboardLifecycleChange(initiatingDashboard);
				showCorpusDashboardNoSubject();
				return;
			}

			// Keep progress active through the complete persistence-backed Dashboard
			// reload. The existing generation rules prevent stale Subject data from being
			// published if application context changes while the worker is running.
			loadCorpusDashboardHome(dashboardSubject, subjectGeneration, -1L,
					() -> finishCorpusDashboardLifecycleChange(initiatingDashboard));
		});
		task.setOnFailed(_ -> {
			finishCorpusDashboardLifecycleChange(initiatingDashboard);
			showAlert(Alert.AlertType.ERROR, "Exam State", "The Exam state could not be changed.",
					failureMessage(task.getException()));
		});
		Thread thread = new Thread(task, "corpus-dashboard-exam-lifecycle-" + exam.getId());
		thread.setDaemon(true);
		thread.start();
	}

	private Path chooseAnswerBookletSource(Stage primaryStage, PdfFilePicker bookletPicker) {
		seedLegacyBookletPdfDirectory(bookletPicker);
		return bookletPicker.chooseAnyPdf(primaryStage, "Choose Answer booklet PDF");
	}

	private void chooseAssignmentContributionDestination(Stage primaryStage, ApplicationConfig config,
			UUID assignmentId, Exam exam, String contributorName) {

		// Do not continue an obsolete preflight after the assignment
		// context has changed.
		if (activeAssignmentContext == null || !assignmentId.equals(activeAssignmentContext.session().assignmentId())) {
			return;
		}
		long examId = exam.getId();
		FileChooser chooser = new FileChooser();
		chooser.setTitle("Export Assignment Contribution");
		chooser.setInitialFileName(WorkPackageFileNames.contribution(exam, contributorName, LocalDateTime.now()));
		chooser.getExtensionFilters()
				.add(new FileChooser.ExtensionFilter("ExamWork contribution (*.examwork)", "*.examwork"));
		File selected = chooser.showSaveDialog(primaryStage);
		if (selected == null) {
			return;
		}
		Path destination = selected.toPath().toAbsolutePath().normalize();
		Path dataRoot = config.dataRoot().toAbsolutePath().normalize();
		if (destination.startsWith(dataRoot)) {
			showAlert(Alert.AlertType.ERROR, "Export Assignment Contribution",
					"Choose a location outside the managed data directory.",
					"Contribution packages are exchange files, " + "not authoritative application data.");
			return;
		}
		if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
			showAlert(Alert.AlertType.ERROR, "Export Assignment Contribution", "The destination already exists.",
					"Choose a new filename. Existing contribution " + "archives will not be overwritten.");
			return;
		}
		Alert confirmation = new Alert(Alert.AlertType.CONFIRMATION);
		confirmation.initOwner(primaryStage);
		confirmation.setTitle("Export Assignment Contribution");
		confirmation.setHeaderText("Export saved changes from this assignment?");
		confirmation.setContentText("Assignment: " + assignmentId + "\nExam: " + examId + "\nDestination: "
				+ destination + "\n\nOnly newly captured contributor work " + "will be exported."
				+ "\n\nThis is the final submission for this assignment."
				+ " Once successfully exported, the local assignment working copy is removed"
				+ " and disappears from the active assignment list." + "\n\nKeep the exported file so it can be sent "
				+ "again if necessary." + " The coordinator must issue a new assignment " + "for further work.");
		ButtonType exportButton = new ButtonType("Export Contribution", ButtonBar.ButtonData.OK_DONE);
		confirmation.getButtonTypes().setAll(exportButton, ButtonType.CANCEL);
		if (confirmation.showAndWait().orElse(ButtonType.CANCEL) != exportButton) {
			return;
		}

		// The final exporter independently rechecks the current
		// assignment and saved-work snapshot before publication.
		startAssignmentContributionExport(primaryStage, config, assignmentId, destination);
	}

	private void chooseContributorAssignmentDestination(Stage primaryStage, ApplicationConfig config, Exam exam,
			String contributorName, boolean legacyCaptureEnabled) {
		if (activeAssignmentContext != null || contributorAssignmentIssuanceRunning || workingSubject == null
				|| workingSubject.getId() != exam.getSubject().getId()) {
			return;
		}
		FileChooser chooser = new FileChooser();
		chooser.setTitle("Save Contributor Assignment");
		chooser.getExtensionFilters()
				.add(new FileChooser.ExtensionFilter("ExamWork assignment (*.examwork)", "*.examwork"));
		chooser.setInitialFileName(suggestContributorAssignmentFileName(exam, contributorName));
		File destination = chooser.showSaveDialog(primaryStage);
		if (destination == null) {
			return;
		}

		// Identity is created once for this issuance attempt,
		// only after successful preflight and destination selection.
		WorkAssignmentExporter.Request request;
		try {
			request = new WorkAssignmentExporter.Request(exam, UUID.randomUUID(), UUID.randomUUID(), contributorName,
					legacyCaptureEnabled, destination.toPath());
		} catch (IllegalArgumentException exception) {
			showAlert(Alert.AlertType.ERROR, "Create Contributor Assignment", "The assignment details are invalid.",
					exception.getMessage());
			return;
		}
		startContributorAssignmentIssuance(primaryStage, config, request);
	}

	private CurriculumAuthoringSession chooseExistingCurriculum(Stage primaryStage, List<SyllabusVersion> versions,
			CurriculumAuthoringOpenService openService) {
		if (versions.isEmpty()) {
			return null;
		}
		ChoiceDialog<SyllabusVersion> dialog = new ChoiceDialog<>(versions.get(0), versions);
		dialog.initOwner(primaryStage);
		dialog.setTitle("Curriculum Authoring");
		dialog.setHeaderText("Choose an existing syllabus to edit");
		dialog.setContentText("Syllabus:");
		Optional<SyllabusVersion> selection = dialog.showAndWait();
		if (selection.isEmpty()) {
			return null;
		}
		try {
			return openService.open(selection.get());
		} catch (RuntimeException e) {
			showAlert(Alert.AlertType.ERROR, "Curriculum Authoring", "The curriculum could not be opened.",
					e.getMessage());
			return null;
		}
	}

	/**
	 * Chooses a Question booklet PDF, initially using the original legacy workbook
	 * directory when an import is awaiting missing booklets.
	 *
	 * @param primaryStage  owning application window
	 * @param bookletPicker application PDF file picker
	 * @return selected PDF, or {@code null} when cancelled
	 */
	private Path chooseQuestionBookletSource(Stage primaryStage, PdfFilePicker bookletPicker) {
		seedLegacyBookletPdfDirectory(bookletPicker);
		return bookletPicker.chooseAnyPdf(primaryStage, "Choose Question booklet PDF");
	}

	/**
	 * Transfers ownership of a newly completed PDF selection and removes stale
	 * local pending-selection state from the previous workflow.
	 *
	 * @param newOwner workflow receiving the newly completed selection
	 */
	private void claimCaptureSelection(CaptureSelectionOwner newOwner) {
		CaptureSelectionOwner previousOwner = captureSelectionState.getOwner();

		// Record the new owner first. Any local cleanup performed below must not clear
		// the newly completed rectangle from the shared PDF workspace.
		captureSelectionState.claim(newOwner);
		if (previousOwner == null || previousOwner == newOwner) {
			return;
		}
		if (previousOwner == CaptureSelectionOwner.ANSWER) {

			// A new Question-side selection supersedes the stale Answer selection.
			answerCapturePane.discardCurrentSelectionForOwnershipLoss();
			return;
		}

		// QUESTION and SHARED_CONTEXT both live inside QuestionCapturePane, which
		// clears the appropriate stale local state without touching the PDF rectangle.
		questionCapturePane.discardCurrentSelectionForOwnershipLoss();
	}

	private void clearCaptureSelection(CaptureSelectionOwner owner) {
		if (captureSelectionState.clear(owner)) {
			pdfWorkspace.clearSelection();
		}
	}

	private void clearCorpusDashboardCaptureReturn() {

		// Capture-session return ownership must never leak into an unrelated later
		// workspace transition.
		corpusDashboardCaptureReturnHandler = null;
		returnToCorpusDashboardButton.setVisible(false);
		returnToCorpusDashboardButton.setManaged(false);
	}

	private void clearDashboardCurriculumSection() {
		corpusDashboardCurriculumHost.getChildren().clear();
		corpusDashboardCurriculumHost.setVisible(false);
		corpusDashboardCurriculumHost.setManaged(false);
	}

	private void clearPdfWorkspaceForSubjectChange(Subject newSubject) {
		ExamBooklet activeBooklet = examMetadataPane == null ? null : examMetadataPane.getBooklet();
		boolean newSubjectExamAlreadyDisplayed = newSubject != null && activeBooklet != null
				&& activeBooklet.getExam().getSubject().equals(newSubject) && pdfWorkspace.hasExamPdf()
				&& pdfWorkspace.getDisplayedDocument() == PdfWorkspacePane.DocumentMode.EXAM;
		if (newSubjectExamAlreadyDisplayed) {

			// Booklet activation opens the new Subject's Exam PDF before its Subject
			// callback runs. Do not erase that newly established context.
			return;
		}
		try {

			// A normal Working Subject change invalidates Exam, Answer and viewer
			// documents belonging to the previous application context immediately.
			pdfWorkspace.clearDocuments();
		} catch (RuntimeException exception) {

			// clearDocuments removes visible stale state even when resource closing
			// reports a failure. Surface the resource problem without undoing the
			// already accepted Subject transition.
			showAlert(Alert.AlertType.ERROR, "Working Subject",
					"The previous PDF workspace could not be closed cleanly.", failureMessage(exception));
		}
	}

	/**
	 * Clears a pending legacy workbook import and its temporary file selection
	 * context, without altering saved examination assets.
	 */
	private void clearPendingLegacyQuestionImport() {
		legacyQuestionPdfDirectorySeeded = false;
		legacyQuestionSourceDirectory = null;
		pendingLegacyQuestionImport = null;

		// Clear only the pending workflow presentation. Exams and
		// PDFs already saved through Exam/Assets remain authoritative.
		if (examAssetsPane != null) {
			examAssetsPane.clearLegacyImportRequirements();
		}
	}

	private void closeApplicationResources() throws Exception {
		stopCorpusDashboardRefreshes();
		if (screenAwareWindows != null) {
			screenAwareWindows.close();
		}
		try {
			if (!resourcesClosedForRestore && (shutdownCoordinator == null || !shutdownCoordinator.isReadyToExit())) {
				pdfWorkspace.close();
			}
		} finally {
			try {

				// Stop new measurements before closing the session writer.
				if (performanceFxStallProbe != null) {
					performanceFxStallProbe.stop();
				}
				if (performanceRuntimeSampler != null) {
					performanceRuntimeSampler.close();
				}
				if (performanceCorpusCheckpointRecorder != null) {
					if (resourcesClosedForRestore) {
						performanceCorpusCheckpointRecorder.closeWithoutFinalSample();
					} else {
						performanceCorpusCheckpointRecorder.close();
					}
				}
			} finally {
				try {
					performanceRecorder.close();
					if (performanceRecorder.isEnabled() && performanceRecorder.sessionId() != null) {
						try {
							Path diagnosticsRoot = ApplicationPaths.diagnosticsDirectory();
							boolean published = new PerformanceHistoryPublisher().publishSession(diagnosticsRoot,
									performanceRecorder.sessionId(), diagnosticRuntimeKind());
							if (published && !resourcesClosedForRestore) {
								new PerformanceLatestReport().refreshBeforeExit(diagnosticsRoot);
							}
						} catch (IOException | RuntimeException failure) {
							System.err.println(
									"Historical performance publication failed: " + failure.getClass().getSimpleName());
						}
					}
				} finally {
					removePrimaryStageFocusListener();
				}
			}
		}
	}

	private void closePendingQuestionBookletSourceFromExamAssets() {

		// Closing VIEWER restores the Exam or Answer document that was displayed before
		// the temporary new-booklet inspection began.
		pdfWorkspace.closeViewerPdf();
	}

	private void closeRestorePreparation(RestorePreparation preparation) {
		try {

			// Restore preparation owns its temporary resources; cleanup does not depend
			// on the application Stage.
			preparation.close();
		} catch (IOException exception) {
			showAlert(Alert.AlertType.WARNING, "Restore Backup",
					"Temporary restore files could not be completely removed.", exception.getMessage());
		}
	}

	private void completeContributorAssignmentInstallation(long request,
			WorkAssignmentInstallationCoordinator.Result result, Throwable failure, ApplicationConfig config,
			IncomingArchiveCleanup.Source source) {
		if (!applicationBusyOverlay.owns(request)) {
			return;
		}
		finishContributorAssignmentInstallation(request);
		if (failure != null) {
			corpusDashboardPane = null;
			clearDashboardCurriculumSection();
			corpusDashboardHost.getChildren().setAll(new Label(
					"The installed assignment could not be displayed. Restart the application to refresh it."));

			// Persistence succeeded; distinguish a presentation failure from a failed
			// import.
			showAlert(Alert.AlertType.ERROR, "Contributor Assignment Installed",
					"The assignment was installed, but the Dashboard could not be refreshed.",
					failureMessage(failure) + "\n\nRestart the application to restore the active assignment.");
			return;
		}
		String message = result.replay()
				? "The previously installed assignment was selected without replacing captured work."
				: "The assignment and its source assets were installed successfully.";
		if (result.cleanupPending()) {
			message += "\n\nTemporary installation cleanup is pending. It will be retried by the installer.";
		}
		IncomingArchiveCleanup.Source eligibleSource = result.replay() || result.cleanupPending() ? null : source;
		showImportedPackageSuccess("Contributor Assignment Installed", message,
				"Assignment ID: " + result.assignmentId()
						+ "\n\nThe Corpus Dashboard is now scoped to the assigned Subject and Exam.",
				config, eligibleSource, ExamWorkPackageType.WORK_ASSIGNMENT, result.packageId(),
				() -> new SqliteContributorAssignmentSessionRepository(new SqliteDatabase(config.databasePath()))
						.find(result.assignmentId()).filter(session -> session.packageId().equals(result.packageId()))
						.orElseThrow(() -> new IOException("The installed assignment evidence is unavailable."))
						.archiveSha256());
	}

	private void completeCoordinatorContributionApplication(ApplicationConfig config,
			IncomingArchiveCleanup.Source source, ContributionApplicationData data, Throwable refreshFailure) {
		packageImportInProgress = false;
		updateProtectedOperationActions();
		long applied = data.application().outcomes().stream()
				.filter(outcome -> outcome.outcome() == MasterContributionApplicationCoordinator.Outcome.APPLIED)
				.count();
		if (refreshFailure != null) {
			showAlert(Alert.AlertType.WARNING, "Dashboard Refresh",
					"The contribution was merged, but the Dashboard refresh failed.",
					"Restart the application to load the authoritative state.\n" + failureMessage(refreshFailure));
		}
		boolean rejected = data.application().outcomes().stream()
				.anyMatch(outcome -> outcome.outcome() == MasterContributionApplicationCoordinator.Outcome.REJECTED);
		IncomingArchiveCleanup.Source eligibleSource = refreshFailure != null || data.application().duplicate()
				|| rejected ? null : source;
		UUID packageId = data.application().packageId();
		showImportedPackageSuccess("Contribution Merged", "The contribution has been merged successfully.",
				"Returned records merged: " + applied + "\n\nVerified backup:\n" + data.backupPath()
						+ "\n\nThe assignment is now closed and its Exam unlocked.",
				config, eligibleSource, ExamWorkPackageType.CONTRIBUTION, packageId,
				() -> new MasterContributionIntake(new SqliteDatabase(config.databasePath())).find(packageId)
						.orElseThrow(() -> new IOException("The received contribution evidence is unavailable."))
						.archiveSha256());
	}

	private void completeCorpusDashboardRefresh(Subject dashboardSubject, long subjectGeneration,
			long dashboardGeneration, Consumer<Throwable> completionHandler, Throwable failure) {
		Throwable completionFailure = failure;
		try {
			if (!isCurrentCorpusDashboardRefresh(dashboardSubject, subjectGeneration, dashboardGeneration)) {

				// An obsolete failure is cancellation, not an error belonging
				// to the currently selected Subject or assignment.
				completionFailure = new CancellationException("Dashboard refresh was superseded.");
			} else if (completionFailure != null) {
				restrictFailedCorpusDashboardRefresh(completionFailure);
			}
		} finally {

			// Release progress before invoking completion handlers which may
			// display a modal error or complete another operation's lifecycle.
			finishCorpusDashboardRefresh(dashboardGeneration);
		}
		if (!corpusDashboardRefreshStopped) {
			completionHandler.accept(completionFailure);
		}
	}

	private void completeExitWithoutBackup(Runnable readyAction) {
		ShutdownResult result = shutdownCoordinator.exitWithoutBackup();
		if (result.exitAllowed()) {
			stopCorpusDashboardRefreshes();
			readyAction.run();
			return;
		}

		// Resource-close reporting is application-level and does not require a Stage
		// parameter.
		showResourceCloseFailure(result.failure());
	}

	private void completeOptionsChange(Path dataRoot, boolean changeDataRoot, boolean diagnosticsEnabled,
			Runnable completionAction) {
		try {

			// Persist only the changed data root. A diagnostics-only
			// change must not rewrite an existing legacy path configuration.
			if (changeDataRoot) {
				ApplicationConfig.saveDataRoot(applicationPropertiesFile, dataRoot);
			}
			PerformanceDiagnosticsPreferences.save(applicationPropertiesFile, diagnosticsEnabled);
			completionAction.run();
		} catch (IOException exception) {
			showAlert(Alert.AlertType.ERROR, "Options", "Could not save the application options.",
					failureMessage(exception));

			// Normal shutdown already closed the current data session.
			applicationExitAction.run();
		}
	}

	private void completeRevisionExport(Task<RevisionExportResult> task, Alert progressAlert,
			PerformanceOperation operation) {
		try {
			finishRevisionExport();
			progressAlert.close();
			operation.resultCount(task.getValue().getStatistics().getRenderableQuestions());
		} catch (RuntimeException | Error failure) {
			operation.failed();
			throw failure;
		} finally {

			// Stop before the teacher acknowledges the success dialog.
			operation.close();
		}
		showRevisionExportSuccess(task.getValue());
	}

	private void completeScormExport(Task<ScormExportResult> task, Alert progressAlert,
			PerformanceOperation operation) {
		try {
			finishScormExport();
			progressAlert.close();
			operation.resultCount(task.getValue().getStatistics().getRenderableQuestions());
		} catch (RuntimeException | Error failure) {
			operation.failed();
			throw failure;
		} finally {
			operation.close();
		}
		showScormExportSuccess(task.getValue());
	}

	private void completeSuccessfulRestore(Stage primaryStage, RestoreResult restoreResult) {
		stopCorpusDashboardRefreshes();
		boolean restart = showRestartRequiredChoice(primaryStage, "Restore completed successfully.", """
				The restored data has been installed.

				A pre-restore safety backup was saved to:

				%s

				Restart Exam Question Bank to use the restored data.
				""".formatted(restoreResult.safetyBackupPath()));

		// DefaultRestoreExecutor already created the safety backup, closed resources,
		// published the restored data and verified it. Do not run the ordinary shutdown
		// coordinator here because that would create another backup over the newly
		// restored state.
		if (restart) {
			applicationRestartAction.run();
			return;
		}
		applicationExitAction.run();
	}

	private void completeWorkingSubjectCaptureRefresh(Subject subject, long generation,
			WorkingSubjectCaptureSnapshot snapshot) {
		if (!isCurrentWorkingSubjectRefresh(subject, generation)) {

			// An obsolete worker must not publish curriculum or capture
			// queues over the currently selected assignment.
			return;
		}
		List<Question> captureQuestions = List.of();
		if (subject != null) {
			try {
				var scope = new ContributorCorpusScopeResolver(new SqliteDatabase(applicationConfig.databasePath()))
						.resolve(subject);
				UUID expectedAssignmentId = activeAssignmentContext == null ? null
						: activeAssignmentContext.session().assignmentId();
				if (!Objects.equals(expectedAssignmentId, scope.assignmentId())) {
					throw new IllegalStateException("Capture authority does not match the selected assignment.");
				}
				captureQuestions = scope.selectQuestions(snapshot.questions());
			} catch (SQLException failure) {
				throw new IllegalStateException("Contributor capture authority could not be loaded.", failure);
			}
		}
		if (curriculumSelectorPane != null) {
			curriculumSelectorPane.applySubjectSnapshot(snapshot.curriculumSnapshot());
		}
		if (questionCapturePane != null) {
			questionCapturePane.setWorkingSubject(subject, captureQuestions);
		}
		if (answerCapturePane != null) {

			// An accepted assignment transition publishes an authoritative
			// replacement corpus. Local Question IDs from a disposed
			// assignment must not suppress Questions in the new context.
			if (contributorContextRefreshGeneration != 0L && contributorContextRefreshGeneration == generation) {
				answerCapturePane.resetAnsweredQuestionTracking();
			}
			answerCapturePane.setWorkingSubject(subject, captureQuestions);
		}
	}

	private void configureContributorAssignmentToolbar() {
		assignmentToolbar.setId("corpus-dashboard-assignment-toolbar");
		assignmentToolbar.setAlignment(Pos.CENTER_LEFT);
		Label label = new Label("Contributor assignment");
		assignmentSelector.setId("corpus-dashboard-assignment-selector");
		assignmentSelector.setPromptText("Select installed assignment");
		assignmentSelector.setPrefWidth(360);
		assignmentSelector.setConverter(new StringConverter<>() {

			@Override
			public SqliteContributorAssignmentSessionRepository.Session fromString(String text) {
				return null;
			}

			@Override
			public String toString(SqliteContributorAssignmentSessionRepository.Session session) {
				if (session == null) {
					return "";
				}

				// JavaFX cell rendering must not perform SQLite reads.
				return assignmentDisplayLabels.getOrDefault(session.assignmentId(), "Assignment unavailable");
			}
		});
		assignmentRemoveButton.setId("corpus-dashboard-remove-assignment");
		assignmentRemoveButton.setTooltip(new Tooltip("Remove an unchanged work package from the active list. "
				+ "Assignments with saved work must be " + "submitted instead."));
		assignmentRemoveButton.setOnAction(_ -> removeContributorAssignment());
		assignmentSelector.valueProperty().addListener((_, _, selected) -> {
			updateContributorAssignmentActions();
			if (assignmentSelectionInProgress || contributionExportRunning || contributorRemovalRunning
					|| selected == null) {
				return;
			}
			if (activeAssignmentContext != null
					&& activeAssignmentContext.session().assignmentId().equals(selected.assignmentId())) {
				return;
			}
			changeContributorAssignment(selected.assignmentId());
		});
		assignmentToolbar.getChildren().setAll(label, assignmentSelector, assignmentRemoveButton);
		assignmentToolbar.setVisible(false);
		assignmentToolbar.setManaged(false);
		updateContributorAssignmentActions();
	}

	private void configureExamAssetsAuthority() throws SQLException {
		SqliteDatabase database = new SqliteDatabase(applicationConfig.databasePath());
		ContributorCorpusScope scope = new ContributorCorpusScopeResolver(database).resolve(workingSubject);
		boolean subjectReadOnly = scope.context() != ContributorCorpusScope.Context.COORDINATOR;
		Set<Long> lockedExamIds = new SqliteCoordinatorExamLockRepository(database)
				.findForSubject(workingSubject.getId()).keySet();
		Long assignedExamId = scope.context() == ContributorCorpusScope.Context.CONTRIBUTOR
				? scope.visibleExamIds().iterator().next()
				: null;

		// Structural authority is established before the workspace
		// is populated from persistence.
		examAssetsPane.setStructureAuthority(subjectReadOnly, lockedExamIds, assignedExamId, scope.visibleExamIds());
		examAssetsPane.setVisibleExamResolver(
				subject -> new ContributorCorpusScopeResolver(database).resolve(subject).visibleExamIds());
	}

	private void configurePdfWorkspace() {
		pdfWorkspace.setSelectionAvailable(this::isRegionSelectionAvailable);
		pdfWorkspace.setSelectionHandler(this::handleRegionSelection);
		pdfWorkspace.setPageNavigationAllowed(this::allowPdfPageNavigation);

		// A selection becomes invalid either because the selection mode changed or
		// because the user clicked away from an existing pending rectangle.
		pdfWorkspace.setSelectionModeChangedHandler(this::handlePdfSelectionInvalidated);
		pdfWorkspace.setSelectionCancelledHandler(this::handlePdfSelectionInvalidated);
	}

	private void configurePrimaryStage(Stage primaryStage, ApplicationConfig config) {
		removePrimaryStageFocusListener();
		primaryStage.setOnCloseRequest(event -> handleCloseRequest(event, primaryStage));

		// The system clipboard has no JavaFX change notification.
		// Refresh clipboard availability when focus returns to the application.
		primaryStageFocusRegistration = new FocusRefreshRegistration(primaryStage.focusedProperty(), () -> {
			if (questionCapturePane != null) {
				questionCapturePane.refreshClipboardImageAvailability();
			}
		});

		// Exam creation and asset management live in the main-window workspace.
		showStage(primaryStage, createRootLayout(primaryStage, config));
	}

	private void configureShutdown(ApplicationConfig config) {
		DefaultBackupService automaticBackupService = new DefaultBackupService(config, applicationVersion());
		shutdownCoordinator = new ShutdownCoordinator(automaticBackupService, BackupRequest.automaticDatabase(config),
				new AutomaticBackupRetention(), pdfWorkspace);
	}

	private boolean confirmAnswerFileDeletion(AnswerFile answerFile) {
		ButtonType deleteButton = new ButtonType("Delete Answer Booklet", ButtonBar.ButtonData.OK_DONE);
		ButtonType cancelButton = new ButtonType("Cancel", ButtonBar.ButtonData.CANCEL_CLOSE);
		Alert confirmation = new Alert(Alert.AlertType.CONFIRMATION);
		confirmation.initOwner(primaryStage());
		confirmation.setTitle("Delete Answer Booklet");
		confirmation.setHeaderText("Delete " + answerFile.getName() + "?");
		confirmation.setContentText("""
				This permanently deletes this Answer booklet.

				All Answers and Answer regions that depend on this booklet will also be deleted.
				Question booklet assignments to this Answer booklet will be cleared.
				The managed PDF will be deleted when no other asset references it.

				This action cannot be undone.
				""");
		confirmation.getButtonTypes().setAll(deleteButton, cancelButton);

		// Destructive persistence requires an explicit affirmative choice every time.
		return confirmation.showAndWait().orElse(cancelButton) == deleteButton;
	}

	private boolean confirmAnswerPdfReplacement(Stage primaryStage, ExamBooklet booklet,
			AnswerFileReassignmentService.Impact impact) {
		ButtonType replaceButton = new ButtonType("Replace Answer PDF", ButtonBar.ButtonData.OK_DONE);
		ButtonType cancelButton = new ButtonType("Cancel", ButtonBar.ButtonData.CANCEL_CLOSE);
		Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
		alert.initOwner(primaryStage);
		alert.setTitle("Replace Answer PDF");
		alert.getButtonTypes().setAll(replaceButton, cancelButton);
		if (impact.answerRegionCount() > 0) {
			alert.setHeaderText("Existing Answer regions will be invalidated.");
			alert.setContentText("""
					Booklet: %s

					Questions affected: %d
					Answer regions removed: %d
					Answers retaining independent text: %d
					Region-only Answers returned to capture: %d

					Independent Answer text, including stored MCQ A/B/C/D letters, will be retained.

					Continue only if the currently assigned Answer PDF is incorrect.
					""".formatted(booklet.getName(), impact.affectedQuestionCount(), impact.answerRegionCount(),
					impact.preservedTextAnswerCount(), impact.regionOnlyAnswerCount()));
		} else {
			alert.setHeaderText("Replace the assigned Answer PDF?");
			alert.setContentText("""
					Booklet: %s

					No persisted Answer regions currently depend on the assigned PDF.
					""".formatted(booklet.getName()));
		}

		// Closing or dismissing the confirmation never performs structural correction.
		return alert.showAndWait().orElse(cancelButton) == replaceButton;
	}

	private void confirmContributorAssignmentInstallation(Stage primaryStage, ApplicationConfig config, Path archive) {
		ButtonType installButton = new ButtonType("Install Assignment", ButtonBar.ButtonData.OK_DONE);
		Alert confirmation = new Alert(Alert.AlertType.CONFIRMATION);
		confirmation.initOwner(primaryStage);
		confirmation.setTitle("Import Contributor Assignment");
		confirmation.setHeaderText("Install the supplied Exam and activate contributor mode?");
		confirmation.setContentText("Package:\n" + archive.toAbsolutePath() + "\n\nContributor data directory:\n"
				+ config.dataRoot() + "\n\nThe importer will install the assigned Exam, "
				+ "PDFs, curriculum and immutable baseline." + "\n\nUse a separate contributor data directory, "
				+ "not the authoritative coordinator database.");
		confirmation.getButtonTypes().setAll(installButton, ButtonType.CANCEL);
		if (confirmation.showAndWait().orElse(ButtonType.CANCEL) != installButton) {
			return;
		}
		startContributorAssignmentInstallation(primaryStage, config, archive);
	}

	private boolean confirmCorpusDashboardExamCompletion() {
		ButtonType completeButton = new ButtonType("Mark Complete", ButtonBar.ButtonData.OK_DONE);
		ButtonType cancelButton = new ButtonType("Cancel", ButtonBar.ButtonData.CANCEL_CLOSE);
		Alert confirmation = new Alert(Alert.AlertType.CONFIRMATION);
		confirmation.initOwner(primaryStage());
		confirmation.setTitle("Mark Exam Complete");
		confirmation.setHeaderText("Mark this Exam complete?");
		confirmation.setContentText("""
				Completing the Exam locks structural changes such as:

				• adding Question booklets or Questions
				• changing Question or Answer source PDFs
				• changing booklet format or expected counts
				• changing Question structural identity
				• adding or reassigning Answer files

				Ordinary corrections remain available if required.

				The Exam can later be marked Active again from the Corpus Dashboard.
				""");
		confirmation.getDialogPane().setId("corpus-dashboard-exam-complete-confirmation");
		confirmation.getButtonTypes().setAll(completeButton, cancelButton);

		// Only the explicit completion decision changes lifecycle state.
		return confirmation.showAndWait().orElse(cancelButton) == completeButton;
	}

	private boolean confirmCurriculumAuthoringClose(Stage authoringStage, CurriculumAuthoringPane authoringPane) {
		if (!authoringPane.hasUnsavedChanges()) {
			return true;
		}
		ButtonType saveButton = new ButtonType("Save and close", ButtonBar.ButtonData.OK_DONE);
		ButtonType discardButton = new ButtonType("Discard changes", ButtonBar.ButtonData.NO);
		ButtonType cancelButton = new ButtonType("Cancel", ButtonBar.ButtonData.CANCEL_CLOSE);
		Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
		alert.initOwner(authoringStage);
		alert.setTitle("Unsaved curriculum changes");
		alert.setHeaderText("Save changes before closing?");
		alert.setContentText("The curriculum contains changes that have not been saved.");
		alert.getButtonTypes().setAll(saveButton, discardButton, cancelButton);
		ButtonType result = alert.showAndWait().orElse(cancelButton);
		if (result == cancelButton) {
			return false;
		}
		if (result == discardButton) {
			return true;
		}
		try {
			authoringPane.saveCurriculum();
			return true;
		} catch (RuntimeException e) {
			showAlert(Alert.AlertType.ERROR, "Curriculum Authoring", "The curriculum could not be saved.",
					e.getMessage());
			return false;
		}
	}

	private boolean confirmDiscardAcceptedQuestionRegions() {
		if (questionCapturePane == null || !questionCapturePane.hasAcceptedRegions()) {
			return true;
		}
		Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
		alert.setTitle("Unsaved question regions");
		alert.setHeaderText("Discard accepted question regions?");
		alert.setContentText("The current question has accepted regions that have not been saved.");
		Optional<ButtonType> result = alert.showAndWait();
		return result.isPresent() && result.get() == ButtonType.OK;
	}

	private boolean confirmQuestionBookletDeletion(ExamBooklet booklet) {
		ButtonType deleteButton = new ButtonType("Delete Booklet", ButtonBar.ButtonData.OK_DONE);
		ButtonType cancelButton = new ButtonType("Cancel", ButtonBar.ButtonData.CANCEL_CLOSE);
		Alert confirmation = new Alert(Alert.AlertType.CONFIRMATION);
		confirmation.initOwner(primaryStage());
		confirmation.setTitle("Delete Question Booklet");
		confirmation.setHeaderText("Delete " + booklet.getName() + "?");
		confirmation.setContentText("""
				This permanently deletes this Question booklet.

				Every Question in the booklet will be deleted together with its Question content,
				Answers, Answer regions, Shared Contexts and source-question metadata.
				The managed Question PDF will be deleted when no other asset references it.

				This action cannot be undone.
				""");
		confirmation.getButtonTypes().setAll(deleteButton, cancelButton);

		// The warning is unconditional because even an apparently empty booklet is a
		// persisted structural asset.
		return confirmation.showAndWait().orElse(cancelButton) == deleteButton;
	}

	private boolean confirmQuestionPdfReplacement(Stage primaryStage, ExamBooklet booklet,
			QuestionBookletPdfReplacementService.Impact impact) {
		ButtonType replaceButton = new ButtonType("Replace PDF", ButtonBar.ButtonData.OK_DONE);
		ButtonType cancelButton = new ButtonType("Cancel", ButtonBar.ButtonData.CANCEL_CLOSE);
		Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
		alert.initOwner(primaryStage);
		alert.setTitle("Replace Question PDF");
		alert.getButtonTypes().setAll(replaceButton, cancelButton);
		if (impact.hasSourceDependentCapture()) {
			alert.setHeaderText("Existing PDF-derived capture will be invalidated.");
			alert.setContentText(
					"""
							Booklet: %s

							Questions affected: %d
							Question PDF regions removed: %d
							Shared Contexts removed: %d
							Stored image parts preserved: %d

							Question identity, marks, classification, response type, Answer data and independent stored images will be retained.

							Continue only if the currently managed Question PDF is incorrect.
							"""
							.formatted(booklet.getName(), impact.affectedQuestionCount(), impact.pdfRegionCount(),
									impact.sharedContextCount(), impact.preservedImageCount()));
		} else {
			alert.setHeaderText("Replace the managed Question PDF?");
			alert.setContentText("""
					Booklet: %s

					No persisted Question regions or Shared Contexts currently depend on this PDF.
					Question metadata and other Exam data will be retained.
					""".formatted(booklet.getName()));
		}

		// Replacement never occurs merely because the dialog was closed or dismissed.
		return alert.showAndWait().orElse(cancelButton) == replaceButton;
	}

	private boolean confirmRestore(Stage primaryStage, RestorePreparation preparation) {
		String restoredData;
		if (preparation.manifest().kind() == BackupKind.FULL) {
			restoredData = """
					This will replace:
					• the question-bank database
					• managed PDF files
					• managed curriculum files
					""";
		} else {
			restoredData = """
					This will replace the question-bank database only.

					Managed PDF and curriculum files will not be changed.
					""";
		}
		ButtonType restoreButton = new ButtonType("Restore Backup", ButtonBar.ButtonData.OK_DONE);
		ButtonType cancelButton = new ButtonType("Cancel", ButtonBar.ButtonData.CANCEL_CLOSE);
		Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
		alert.initOwner(primaryStage);
		alert.setTitle("Restore Backup");
		alert.setHeaderText("Restore this validated backup?");
		alert.setContentText("""
				Backup type: %s
				Created: %s
				Database schema: %d

				%s

				A full safety backup of the current data will be created before anything is replaced.

				After a successful restore, the application will close and must be restarted.
				""".formatted(preparation.manifest().kind(), preparation.manifest().createdAt(),
				preparation.manifest().databaseSchemaVersion(), restoredData));
		alert.getButtonTypes().setAll(restoreButton, cancelButton);
		Optional<ButtonType> result = alert.showAndWait();
		return result.isPresent() && result.get() == restoreButton;
	}

	private void continueLegacyQuestionImport(Stage primaryStage, ApplicationConfig config,
			PendingLegacyQuestionImport pending) {

		// Initial preflight and explicit Recheck share the same validation. Only
		// Recheck
		// needs an additional message when requirements remain unresolved.
		continueLegacyQuestionImport(primaryStage, config, pending, false);
	}

	private void continueLegacyQuestionImport(Stage primaryStage, ApplicationConfig config,
			PendingLegacyQuestionImport pending, boolean recheck) {
		if (!Objects.equals(workingSubject, pending.subject())) {
			resetLegacyQuestionImportState();
			return;
		}
		try {
			SqliteDatabase database = new SqliteDatabase(config.databasePath());
			SqliteExamWriter writer = new SqliteExamWriter(database);
			LegacyQuestionMetadataImporter importer = new LegacyQuestionMetadataImporter(database);
			Path workbook = pending.managedWorkbookPath();
			String subjectName = pending.subject().getName();
			String syllabusName = pending.syllabusVersion().getName();

			// Classifications and confirmed examination mappings are
			// validated before registration or Question import.
			List<LegacyMappedBookletRequirement> required = importer.findRequiredBookletsMapped(workbook, subjectName,
					syllabusName, pending.mappings());
			if (!recheck) {
				new LegacyExamRegistrationService(database).prepareExams(workbook, pending.subject(), syllabusName,
						pending.mappings());
			}
			List<Exam> exams = writer.findExamsForSubject(pending.subject());
			Map<Long, Exam> requiredExams = new LinkedHashMap<>();
			Map<Long, Set<String>> requiredCodes = new LinkedHashMap<>();
			for (LegacyMappedBookletRequirement requirement : required) {
				LegacyExamIdentity identity = requirement.identity();
				Exam exam = exams.stream()
						.filter(candidate -> candidate.getYear() == requirement.key().year()
								&& candidate.getProvider().getName().equals(identity.providerName())
								&& candidate.getName().equals(identity.examName()))
						.findFirst()
						.orElseThrow(() -> new IllegalStateException(
								"Confirmed examination not found: " + identity.providerName() + " / "
										+ requirement.key().year() + " / " + identity.examName()));
				requiredExams.put(exam.getId(), exam);
				requiredCodes.computeIfAbsent(exam.getId(), _ -> new LinkedHashSet<>())
						.add(legacyPaperCode(requirement.bookletName()));
			}
			List<LegacyMappedBookletRequirement> missing = new ArrayList<>();
			List<String> problems = new ArrayList<>();
			for (Exam exam : requiredExams.values()) {
				Set<String> codes = requiredCodes.get(exam.getId());
				Map<Long, String> linked = writer.findLegacyPaperCodes(exam);
				int attachedCount = writer.findExamBooklets(exam).size();
				int expectedCount = codes.size();
				var expectations = writer.findExamAssetExpectations(exam);
				for (LegacyMappedBookletRequirement requirement : required) {
					if (requirement.key().year() == exam.getYear()
							&& requirement.identity().providerName().equals(exam.getProvider().getName())
							&& requirement.identity().examName().equals(exam.getName())
							&& !linked.containsValue(legacyPaperCode(requirement.bookletName()))) {
						missing.add(requirement);
					}
				}
				String examLabel = "%s / %d / %s".formatted(exam.getProvider().getName(), exam.getYear(),
						exam.getName());
				if (attachedCount != expectedCount) {
					problems.add("%s: %d attached, %d expected.".formatted(examLabel, attachedCount, expectedCount));
				}
				if (linked.size() != expectedCount || !codes.containsAll(linked.values())) {
					problems.add("%s: %d correctly linked Papers required.".formatted(examLabel, expectedCount));
				}
				if (!Objects.equals(expectations.expectedQuestionBookletCount(), Integer.valueOf(expectedCount))) {
					problems.add(examLabel + ": the saved Expected Question booklets "
							+ "count does not match the workbook.");
				}
			}
			if (!missing.isEmpty() || !problems.isEmpty()) {
				pendingLegacyQuestionImport = pending;
				LegacyMappedBookletRequirement focus = missing.isEmpty() ? required.getFirst() : missing.getFirst();
				selectMissingLegacyExam(database, pending.subject(), focus);

				// This is the replacement for the transient saved-ID
				// mapping UI. The pane receives all workbook Papers.
				examAssetsPane.showMappedLegacyImportRequirements(syllabusName, workbook, required,
						() -> recheckPendingLegacyQuestionImport(primaryStage, config),
						this::cancelPendingLegacyQuestionImport);
				if (recheck) {
					showMappedLegacyImportStillIncomplete(missing, problems);
				}
				return;
			}

			// Every required Paper now has one stable saved identity
			// under its exact Exam. The importer revalidates Question
			// compatibility inside its own atomic transaction.
			LegacyQuestionImportResult result = importer.importWorkbookMapped(workbook, subjectName, syllabusName,
					pending.mappings());
			clearPendingLegacyQuestionImport();
			startLegacyQuestionCaptureRefresh(pending.subject(), result);
		} catch (IOException exception) {
			showAlert(Alert.AlertType.ERROR, "Legacy Question Import", "Could not read the retained Excel workbook.",
					exception.getMessage());
		} catch (SQLException exception) {
			showAlert(Alert.AlertType.ERROR, "Legacy Question Import",
					"Could not prepare the examination or import metadata.", exception.getMessage());
		} catch (IllegalArgumentException | IllegalStateException exception) {
			showAlert(Alert.AlertType.ERROR, "Legacy Question Import", "The legacy Question import failed.",
					exception.getMessage());
		}
	}

	private Exam correctExamMetadataAndReloadCapture(Exam exam, String providerName, int year, String assessmentName)
			throws SQLException, IOException {
		PdfWorkspacePane.DocumentMode displayedBeforeCorrection = pdfWorkspace.getDisplayedDocument();
		int pageBeforeCorrection = pdfWorkspace.getCurrentPageNumber();
		try {

			// PDFBox sessions must release their file handles before managed files are
			// renamed, particularly on Windows.
			pdfWorkspace.closeManagedPdfSessions();
			Exam corrected = examMetadataPane.correctExamMetadata(exam, providerName, year, assessmentName);

			// Replace Question instances that still contain the old Exam metadata before
			// asking either capture pane to reopen a managed document.
			questionCapturePane.refreshImportedQuestions();
			answerCapturePane.refreshQuestions();
			restoreManagedPdfSessions(displayedBeforeCorrection, pageBeforeCorrection);

			// Provider, year or assessment name may have changed while the booklet
			// identity stayed active.
			refreshActiveExamContext();
			return corrected;
		} catch (SQLException | IOException | RuntimeException failure) {

			// Filesystem rollback restores the old paths when correction fails. Reopen
			// whichever capture documents were active before the attempt.
			try {
				restoreManagedPdfSessions(displayedBeforeCorrection, pageBeforeCorrection);
			} catch (RuntimeException restoreFailure) {
				failure.addSuppressed(restoreFailure);
			}
			throw failure;
		}
	}

	private void correctMissingSharedContextFromSearch(Stage primaryStage, QuestionSearchDialog searchDialog,
			Question question, CurriculumRepository curriculumRepository,
			LegacyQuestionMetadataService metadataService) {
		SqliteDatabase database = new SqliteDatabase(applicationConfig.databasePath());
		SqliteSharedContextCorrectionService service = new SqliteSharedContextCorrectionService(database);
		SqliteSharedContextCorrectionService.Review review;
		try {
			review = service.review(question.getId());
		} catch (RuntimeException exception) {
			showAlert(Alert.AlertType.ERROR, "Correct Shared Context", "The multipart Question could not be inspected.",
					exception.getMessage());
			showQuestionSearchDialog(primaryStage, searchDialog, curriculumRepository, metadataService);
			return;
		}
		if (question.getBooklet().getExam().isComplete()) {
			showAlert(Alert.AlertType.WARNING, "Correct Shared Context", "This Exam is COMPLETE.",
					"Reactivate the Exam from the Corpus Dashboard " + "before changing its Shared Context structure.");
			showQuestionSearchDialog(primaryStage, searchDialog, curriculumRepository, metadataService);
			return;
		}
		SharedContextCorrectionDialog correctionDialog = new SharedContextCorrectionDialog(primaryStage, review);
		Optional<SharedContextCorrectionDialog.Decision> result = correctionDialog.showAndWait();
		if (result.isEmpty()) {

			// Cancel has made no persistence changes.
			showQuestionSearchDialog(primaryStage, searchDialog, curriculumRepository, metadataService);
			return;
		}
		SharedContextCorrectionDialog.Decision decision = result.get();
		if (decision.mode() == SharedContextCorrectionDialog.Mode.REUSE_EXISTING) {
			try {
				service.linkExisting(question.getId(), decision.contextId());
				resumeSearchAfterEdit(primaryStage, searchDialog, question.getId(), curriculumRepository,
						metadataService);
			} catch (RuntimeException exception) {
				showAlert(Alert.AlertType.ERROR, "Correct Shared Context",
						"The existing Shared Context could not be linked.", exception.getMessage());
				showQuestionSearchDialog(primaryStage, searchDialog, curriculumRepository, metadataService);
			}
			return;
		}

		// Start capture against the actual booklet PDF. The callback
		// performs the complete transaction only when Save is pressed.
		boolean started;
		try {
			started = questionCapturePane.captureMissingSharedContext(question, (label, contentParts) -> service
					.captureNewContentParts(question.getId(), label, contentParts).context(), () -> {
						pdfWorkspace.closeExamPdf();
						resumeSearchAfterEdit(primaryStage, searchDialog, question.getId(), curriculumRepository,
								metadataService);
					});
		} catch (RuntimeException exception) {
			showAlert(Alert.AlertType.ERROR, "Correct Shared Context", "Shared Context capture could not be started.",
					exception.getMessage());
			showQuestionSearchDialog(primaryStage, searchDialog, curriculumRepository, metadataService);
			return;
		}
		if (!started) {
			showQuestionSearchDialog(primaryStage, searchDialog, curriculumRepository, metadataService);
			return;
		}
		showSearchQuestionCaptureWorkspace(question);
		focusStoredQuestionRegions(question);
	}

	private VBox createActiveExamContextPane() {
		Label heading = new Label("Active Exam / Booklet");
		heading.setStyle("-fx-font-weight: bold;");
		activeExamBookletLabel.setId("active-exam-booklet");
		activeExamBookletLabel.setWrapText(true);
		activeExamBookletLabel.setMaxWidth(Double.MAX_VALUE);
		changeExamAssetsButton.setId("change-exam-assets");
		changeExamAssetsButton.setText("Change Exam");
		changeExamAssetsButton.setDisable(workingSubject == null);
		changeExamAssetsButton.setMinWidth(Region.USE_PREF_SIZE);
		changeExamAssetsButton.setOnAction(_ -> showExamAssetsMode());
		returnToCorpusDashboardButton.setId("return-corpus-dashboard");
		returnToCorpusDashboardButton.setMinWidth(Region.USE_PREF_SIZE);
		returnToCorpusDashboardButton.setVisible(false);
		returnToCorpusDashboardButton.setManaged(false);
		returnToCorpusDashboardButton.setOnAction(_ -> returnToCorpusDashboardFromCapture());
		Region spacer = new Region();

		// Dashboard return appears only for Dashboard-launched capture sessions. Change
		// Exam remains the ordinary structural-workspace transition.
		HBox headerRow = new HBox(6.0, heading, spacer, returnToCorpusDashboardButton, changeExamAssetsButton);
		HBox.setHgrow(spacer, Priority.ALWAYS);

		// The Exam/booklet identity occupies the complete second row so it can wrap
		// naturally without being squeezed by the action buttons.
		VBox context = new VBox(4.0, headerRow, activeExamBookletLabel);
		context.setId("active-exam-context");
		context.setPadding(new Insets(8));
		context.setStyle("-fx-border-color: #b0b0b0;" + "-fx-border-width: 1;" + "-fx-border-radius: 3;");
		return context;
	}

	private VBox createCaptureWorkspaceModePane() {
		VBox captureWorkspace = createCaptureWorkspacePane();

		// Classification and Question/Answer content share a
		// vertically scrollable workspace.
		captureWorkspaceScrollPane = new ScrollPane(captureWorkspace);
		captureWorkspaceScrollPane.setId("capture-workspace-scroll");
		captureWorkspaceScrollPane.setFitToWidth(true);
		captureWorkspaceScrollPane.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);

		// Reserve the vertical scrollbar width even when the
		// content currently fits.
		//
		// Descriptor lookup results contain wrapped hierarchy labels.
		// If the scrollbar appears and disappears, viewport width
		// changes can reflow those labels and the accepted Question
		// previews, potentially causing a repeated layout cycle.
		//
		// A permanently reserved scrollbar prevents that particular
		// width feedback mechanism.
		captureWorkspaceScrollPane.setVbarPolicy(ScrollPane.ScrollBarPolicy.ALWAYS);
		captureWorkspaceScrollPane.setMinHeight(0);
		VBox.setVgrow(captureWorkspaceScrollPane, Priority.ALWAYS);

		// Keep the active Exam / Booklet outside the scrollable body.
		VBox captureModePane = new VBox(SECTION_SPACING, createActiveExamContextPane(), captureWorkspaceScrollPane);
		captureModePane.setId("capture-workspace-mode");
		captureModePane.setMinHeight(0);
		captureModePane.setFillWidth(true);
		return captureModePane;
	}

	private VBox createCaptureWorkspacePane() {
		classificationContext = curriculumSelectorPane.detachClassificationContext();
		VBox captureWorkspace = new VBox(SECTION_SPACING, classificationContext, questionCapturePane,
				answerCapturePane);
		captureWorkspace.setId("capture-workspace");
		captureWorkspace.setPadding(new Insets(8));

		// The outer container groups Classification, Question and Answer without
		// visually overpowering their individual section boundaries.
		captureWorkspace.setStyle("-fx-border-color: #b0b0b0;" + "-fx-border-width: 1;" + "-fx-border-radius: 3;");
		return captureWorkspace;
	}

	private VBox createCorpusDashboardHomePane() {
		corpusDashboardHost.setId("corpus-dashboard-home-content");
		VBox.setVgrow(corpusDashboardHost, Priority.ALWAYS);
		showCorpusDashboardNoSubject();
		corpusDashboardSubjectHost.setId("corpus-dashboard-subject-host");
		corpusDashboardSubjectHost.setAlignment(Pos.CENTER_LEFT);
		corpusDashboardCurriculumHost.setId("corpus-dashboard-curriculum-host");
		corpusDashboardCurriculumHost.setAlignment(Pos.CENTER_LEFT);
		HBox.setHgrow(corpusDashboardCurriculumHost, Priority.ALWAYS);

		// The Working Subject and Curriculum share the same
		// horizontal header instead of consuming two vertical rows.
		HBox dashboardHeader = new HBox(SECTION_SPACING, corpusDashboardSubjectHost, corpusDashboardCurriculumHost);
		dashboardHeader.setId("corpus-dashboard-header");
		dashboardHeader.setAlignment(Pos.CENTER_LEFT);
		dashboardHeader.setMinWidth(Region.USE_PREF_SIZE);

		// Preserve natural control widths when the window is narrow.
		ScrollPane headerScroll = new ScrollPane(dashboardHeader);
		headerScroll.setId("corpus-dashboard-header-scroll");
		headerScroll.setFitToWidth(true);
		headerScroll.setFitToHeight(true);
		headerScroll.setHbarPolicy(ScrollPane.ScrollBarPolicy.AS_NEEDED);
		headerScroll.setVbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
		headerScroll.setMinWidth(0);
		configureContributorAssignmentToolbar();
		Label heading = new Label("CORPUS DASHBOARD");
		heading.setStyle("-fx-font-weight: bold; -fx-font-size: 14px;" + " -fx-background-color: -fx-background;"
				+ " -fx-padding: 0 5 0 5;");

		// Progress belongs to the persistent Dashboard home rather than
		// a Subject-specific pane which may be replaced during publication.
		VBox dashboardBody = new VBox(SECTION_SPACING, headerScroll, assignmentToolbar, corpusDashboardRefreshProgress,
				corpusDashboardHost);
		dashboardBody.setPadding(new Insets(14, 10, 10, 10));
		dashboardBody.setStyle("-fx-border-color: #b0b0b0;" + " -fx-border-width: 1;" + " -fx-border-radius: 3;");
		VBox.setVgrow(corpusDashboardHost, Priority.ALWAYS);
		StackPane dashboardSection = new StackPane(dashboardBody, heading);
		dashboardSection.setId("corpus-dashboard-home-section");
		dashboardSection.setPadding(new Insets(4, 0, 0, 0));
		StackPane.setAlignment(heading, Pos.TOP_LEFT);
		StackPane.setMargin(heading, new Insets(-3, 0, 0, 10));
		VBox home = new VBox(dashboardSection);
		home.setId("corpus-dashboard-home");
		home.setPadding(PREVIEW_PANE_PADDING);
		home.setFillWidth(true);
		VBox.setVgrow(dashboardSection, Priority.ALWAYS);
		return home;
	}

	private Menu createCurriculumMenu(Stage primaryStage, ApplicationConfig config) {
		curriculumMenu = createMenu("_Curriculum");
		MenuItem authorItem = createMenuItem("_Author / Edit...", () -> showCurriculumAuthoring(primaryStage, config));
		authorItem.setId("author-curriculum-pdf");
		MenuItem importItem = createMenuItem("_Import...", () -> importCurriculum(primaryStage, config));
		importItem.setId("import-curriculum");
		MenuItem mappingItem = createMenuItem("_Review Mappings...",
				() -> reviewCurriculumMappings(primaryStage, config));
		mappingItem.setId("review-curriculum-mappings");
		curriculumMenu.getItems().addAll(importItem, authorItem, new SeparatorMenuItem(), mappingItem);
		curriculumMenu.setDisable(isWorkingSubjectSnapshotExportRestricted());
		return curriculumMenu;
	}

	private CurriculumSelectorPane createCurriculumSelectorPane(Stage primaryStage, SqliteDatabase database) {
		CurriculumSelectorPane selectorPane = new CurriculumSelectorPane(curriculumSelectionModel);
		selectorPane.setPerformanceRecorder(performanceRecorder);

		// Working Subject changes are coordinated centrally so the pane never performs
		// its Subject-dependent persistence reads on the JavaFX thread.
		selectorPane.setSubjectRefreshManagedExternally(true);
		selectorPane.selectedSubjectProperty().addListener((_, _, newSubject) -> handleSubjectChanged(newSubject));

		// Subject creation belongs to application context because it persists directly
		// to the question-bank database and then changes the authoritative Working
		// Subject.
		selectorPane.setAddSubjectAction(() -> addSubject(primaryStage, database, selectorPane));
		return selectorPane;
	}

	private PdfStore createExamPdfStore(ApplicationConfig config) {
		if (config == null) {
			throw new NullPointerException("config");
		}

		// Sprint 14 writes new paths relative to dataRoot while retaining read access
		// to pre-migration paths relative to the former dedicated PDF root.
		return new PdfStore(new ManagedDataLayout(config.dataRoot()), config.pdfDataRoot());
	}

	private Menu createExportMenu(Stage primaryStage, ApplicationConfig config) {
		Menu exportMenu = createMenu("E_xport");
		exportMenu.setOnShowing(_ -> updateProtectedOperationActions());
		subjectSnapshotExportMenuItem = createMenuItem("Export Working _Subject Snapshot...",
				() -> showExportWorkingSubjectSnapshot(primaryStage, config));
		subjectSnapshotExportMenuItem.setId("export-subject-snapshot");
		contributionExportMenuItem = createMenuItem("Export Assignment _Contribution...",
				() -> showExportAssignmentContribution(primaryStage, config));
		contributionExportMenuItem.setId("export-assignment-contribution");
		revisionExportMenuItem = createMenuItem("_Revision HTML...",
				() -> showRevisionExportDialog(primaryStage, config));
		revisionExportMenuItem.setId("export-revision-html");
		scormExportMenuItem = createMenuItem("Revision _SCORM...", () -> showScormExportDialog(primaryStage, config));
		scormExportMenuItem.setId("export-revision-scorm");
		revisionPdfExportMenuItem = createMenuItem("Revision _PDF...",
				() -> showRevisionPdfExportDialog(primaryStage, config));
		revisionPdfExportMenuItem.setId("export-revision-pdf");
		revisionExportMenuItem.setDisable(true);
		scormExportMenuItem.setDisable(true);
		revisionPdfExportMenuItem.setDisable(true);
		exportMenu.getItems().setAll(subjectSnapshotExportMenuItem, contributionExportMenuItem, new SeparatorMenuItem(),
				revisionExportMenuItem, scormExportMenuItem, revisionPdfExportMenuItem);
		subjectSnapshotExportMenuItem.setDisable(activeAssignmentContext != null);
		contributionExportMenuItem.setDisable(activeAssignmentContext == null);
		return exportMenu;
	}

	private Alert createExportProgressAlert(Stage primaryStage, Task<?> task, String title, String header,
			String initialMessage) {
		Alert progressAlert = new Alert(Alert.AlertType.INFORMATION);
		progressAlert.initOwner(primaryStage);
		progressAlert.setTitle(title);
		progressAlert.setHeaderText(header);
		Label progressLabel = new Label(initialMessage);
		progressLabel.setWrapText(true);
		progressLabel.textProperty().bind(task.messageProperty());
		ProgressBar progressBar = new ProgressBar();
		progressBar.setPrefWidth(EXPORT_PROGRESS_WIDTH);
		progressBar.progressProperty().bind(task.progressProperty());
		VBox progressContent = new VBox(EXPORT_PROGRESS_SPACING, progressLabel, progressBar);
		progressAlert.getDialogPane().setContent(progressContent);
		progressAlert.getDialogPane().setGraphic(null);
		ButtonType hideButton = new ButtonType("Hide", ButtonBar.ButtonData.CANCEL_CLOSE);
		progressAlert.getButtonTypes().setAll(hideButton);
		return progressAlert;
	}

	/** Builds the primary File menu for documents and application maintenance. */
	private Menu createFileMenu(Stage primaryStage, ApplicationConfig config) {
		Menu fileMenu = createMenu("_File");
		deleteSubjectMenuItem = createMenuItem("_Delete Subject…", () -> deleteWorkingSubject(primaryStage));
		deleteSubjectMenuItem.setId("delete-subject");
		deleteSubjectMenuItem.setVisible(subjectDeletionEnabled);
		deleteSubjectMenuItem.disableProperty().bind(curriculumSelectorPane.selectedSubjectProperty().isNull());
		fileMenu.getItems().setAll(createMenuItem("_Backup Now...", () -> backupNow(primaryStage, config)),
				createMenuItem("_Restore Backup...", () -> restoreBackup(primaryStage, config)),
				new SeparatorMenuItem(), createMenuItem("Op_tions...", () -> showOptions(primaryStage, config)),
				deleteSubjectMenuItem, new SeparatorMenuItem(),
				createMenuItem("E_xit", () -> requestApplicationExit(primaryStage)));
		return fileMenu;
	}

	private Menu createHelpMenu(ApplicationConfig config) {
		Menu helpMenu = createMenu("_Help");
		MenuItem performanceReportItem = createMenuItem("View _Performance Report...",
				this::showLatestPerformanceReport);
		performanceReportItem.setId("help-performance-report");
		helpMenu.getItems().addAll(createMenuItem("_Help Contents...", this::showHelpContents), performanceReportItem,
				new SeparatorMenuItem(), createMenuItem("_About...", this::showAbout),
				createMenuItem("_Version Information...", () -> showVersionInformation(config)));
		return helpMenu;
	}

	private Menu createImportMenu(Stage primaryStage, ApplicationConfig config) {
		Menu importMenu = createMenu("_Import");
		importMenu.setOnShowing(_ -> updateProtectedOperationActions());
		MenuItem subjectItem = createMenuItem("Import _Subject Snapshot...",
				() -> showImportWorkPackage(primaryStage, config, ExamWorkPackageType.SUBJECT_SNAPSHOT));
		subjectItem.setId("import-subject-snapshot");
		MenuItem assignmentItem = createMenuItem("Import _Work Assignment...",
				() -> showImportWorkPackage(primaryStage, config, ExamWorkPackageType.WORK_ASSIGNMENT));
		assignmentItem.setId("import-work-assignment");
		MenuItem contributionItem = createMenuItem("Import _Contribution...",
				() -> showImportWorkPackage(primaryStage, config, ExamWorkPackageType.CONTRIBUTION));
		contributionImportMenuItem = contributionItem;
		contributionItem.setDisable(true);
		contributionItem.setId("import-contribution");
		importMenu.getItems().setAll(subjectItem, assignmentItem, contributionItem);
		return importMenu;
	}

	private Menu createMenu(String text) {
		Menu menu = new Menu(text);
		menu.setMnemonicParsing(true);
		return menu;
	}

	private MenuBar createMenuBar(Stage primaryStage, ApplicationConfig config) {
		MenuBar menuBar = new MenuBar();
		menuBar.getMenus().setAll(createFileMenu(primaryStage, config), createCurriculumMenu(primaryStage, config),
				createQuestionMenu(primaryStage, config), createImportMenu(primaryStage, config),
				createExportMenu(primaryStage, config), createHelpMenu(config));
		return menuBar;
	}

	private MenuItem createMenuItem(String text, Runnable action) {
		MenuItem item = new MenuItem(text);
		item.setOnAction(_ -> action.run());
		item.setMnemonicParsing(true);
		return item;
	}

	private CurriculumAuthoringSession createNewCurriculum(Stage primaryStage, Subject subject,
			CurriculumAuthoringCreationService creationService) {
		NewCurriculumDialog dialog = new NewCurriculumDialog(primaryStage, subject);
		Optional<ButtonType> result = dialog.showAndWait();
		if (result.isEmpty() || result.get().getButtonData() != ButtonBar.ButtonData.OK_DONE) {
			return null;
		}
		try {
			return creationService.create(dialog.getSubjectName(), dialog.getVersionName(), dialog.isCurrent());
		} catch (IllegalArgumentException e) {
			showAlert(Alert.AlertType.ERROR, "New Curriculum", "The curriculum could not be created.", e.getMessage());
			return null;
		} catch (SQLException e) {
			showAlert(Alert.AlertType.ERROR, "New Curriculum", "The curriculum could not be stored.", e.getMessage());
			return null;
		}
	}

	private BorderPane createPreviewPane() {

		// The authoritative Subject context remains outside the
		// mode-specific scrolling workspace.
		workspaceSubjectHost.setId("workspace-subject-host");
		workspaceSubjectHost.setPadding(new Insets(8));
		workspaceSubjectHost.setStyle("-fx-border-color: #b0b0b0;" + "-fx-border-width: 1;" + "-fx-border-radius: 3;");
		captureWorkspaceModePane = createCaptureWorkspaceModePane();

		// The busy overlay no longer belongs to this left-hand
		// workspace. It is owned by the application Scene root.
		workspaceModeHost = new StackPane(captureWorkspaceModePane);
		workspaceModeHost.setId("workspace-mode-host");
		workspaceModeHost.setMinHeight(0);
		BorderPane previewPane = new BorderPane();
		previewPane.setId("workspace-preview-pane");
		previewPane.setTop(workspaceSubjectHost);
		previewPane.setCenter(workspaceModeHost);
		BorderPane.setMargin(workspaceModeHost, new Insets(SECTION_SPACING, 0, 0, 0));
		previewPane.setPadding(PREVIEW_PANE_PADDING);
		previewPane.setMinHeight(0);
		previewPane.setMinWidth(PREVIEW_PANE_MIN_WIDTH);
		previewPane.setPrefWidth(PREVIEW_PANE_INITIAL_WIDTH);
		refreshActiveExamContext();
		return previewPane;
	}

	private Menu createQuestionMenu(Stage primaryStage, ApplicationConfig config) {
		Menu questionMenu = createMenu("_Questions");

		// The Corpus Dashboard remains the main application
		// home surface.
		MenuItem searchItem = createMenuItem("_Search...", () -> showQuestionSearch(primaryStage, config));
		MenuItem examBuilderItem = createMenuItem("_Exam Builder...", () -> showExamBuilder(primaryStage, config));
		examBuilderMenuItem = examBuilderItem;
		examBuilderItem.setDisable(true);
		questionMenu.setOnShowing(_ -> updateProtectedOperationActions());
		examBuilderItem.setId("questions-exam-builder");
		questionMenu.getItems().addAll(searchItem, new SeparatorMenuItem(), examBuilderItem);
		return questionMenu;
	}

	private RevisionCorpusBuilder createRevisionCorpusBuilder(ApplicationConfig config) {
		SqliteDatabase database = new SqliteDatabase(config.databasePath());
		CurriculumRepository curriculumRepository = new SqliteCurriculumRepository(database);
		SqliteQuestionRepository revisionQuestionRepository = new SqliteQuestionRepository(database);
		QuestionRetrievalService retrievalService = new QuestionRetrievalService(revisionQuestionRepository,
				new CurriculumSearchNodeExpansionService(curriculumRepository));
		SqliteQuestionOutputApplicabilityRepository outputApplicabilityRepository = new SqliteQuestionOutputApplicabilityRepository(
				database);

		// All revision formats share the same applicability, operational
		// authority and annual mock reservation policies.
		return new RevisionCorpusBuilder(curriculumRepository, retrievalService, outputApplicabilityRepository,
				outputScopeLookup(config));
	}

	private RevisionExportService createRevisionExportService(ApplicationConfig config) {
		RevisionCorpusBuilder corpusBuilder = createRevisionCorpusBuilder(config);
		PdfStore pdfStore = createExamPdfStore(config);
		QuestionExtractor extractor = new QuestionExtractor();
		return new RevisionExportService(corpusBuilder, new RevisionPresentationPlanner(),
				new RevisionQuestionAssetRenderer(pdfStore, extractor),
				new RevisionSharedContextAssetRenderer(pdfStore, extractor),
				new RevisionAnswerAssetRenderer(pdfStore, extractor), new RevisionExportValidator());
	}

	private RevisionPdfExportService createRevisionPdfExportService(ApplicationConfig config) {
		RevisionCorpusBuilder corpusBuilder = createRevisionCorpusBuilder(config);
		PdfStore pdfStore = createExamPdfStore(config);

		// Printable output uses 300 DPI without changing the resolution
		// of HTML, SCORM or interactive preview generation.
		PrintableRevisionWriter writer = new PrintableRevisionWriter(pdfStore,
				new QuestionExtractor(QuestionExtractor.PRINTABLE_RENDER_DPI));
		return new RevisionPdfExportService(corpusBuilder, writer);
	}

	private BorderPane createRootLayout(Stage primaryStage, ApplicationConfig config) {
		rootLayout = new BorderPane();
		rootLayout.setTop(createMenuBar(primaryStage, config));

		// Detach the one authoritative Subject row once. Navigation subsequently
		// re-parents this same live control between Dashboard and specialised work.
		workingSubjectContext = curriculumSelectorPane.detachSubjectContext();
		workingSubjectContext.setPadding(Insets.EMPTY);
		workingSubjectContext.setStyle("");
		workingSubjectContext.setMaxWidth(Region.USE_PREF_SIZE);

		// The specialised left workspace now owns its fixed Subject context separately
		// from the scrollable content within Capture and Exam/Assets.
		workspacePreviewPane = createPreviewPane();
		workspaceSplitPane = new SplitPane(workspacePreviewPane, pdfWorkspace);
		workspaceSplitPane.setId("workspace-split-pane");
		workspaceSplitPane.setDividerPositions(INITIAL_WORKSPACE_DIVIDER_POSITION);
		corpusDashboardHomePane = createCorpusDashboardHomePane();
		showWorkingSubjectInDashboard();

		// The application body switches only between Dashboard home and the specialised
		// Capture/PDF workspace.
		applicationBody = new BorderPane();
		applicationBody.setId("application-body");
		applicationBody.setCenter(corpusDashboardHomePane);
		rootLayout.setCenter(applicationBody);
		return rootLayout;
	}

	private ScormExportService createScormExportService(ApplicationConfig config) {
		return new ScormExportService(createRevisionExportService(config), new ScormManifestWriter(),
				new ScormSchemaSupport(), new ScormPackageValidator(), new ScormZipWriter());
	}

	private void deleteAnswerFileFromExamAssets(AnswerFile answerFile, ApplicationConfig config) {
		if (answerFile == null) {
			throw new NullPointerException("answerFile");
		}
		if (config == null) {
			throw new NullPointerException("config");
		}
		if (!confirmAnswerFileDeletion(answerFile)) {
			return;
		}
		SqliteExamAssetDeletionService.DeletionResult result;
		try {

			// Commit the database deletion atomically before removing the managed file.
			result = examAssetDeletionService.deleteAnswerFile(answerFile);
		} catch (SQLException | IllegalArgumentException | IllegalStateException exception) {
			showAlert(Alert.AlertType.ERROR, "Delete Answer Booklet", "The Answer booklet could not be deleted.",
					failureMessage(exception));
			return;
		}
		try {
			if (pdfWorkspace.getDisplayedDocument() == PdfWorkspacePane.DocumentMode.VIEWER) {

				// Exam/Assets may currently be inspecting exactly the file being deleted.
				pdfWorkspace.closeViewerPdf();
			}
			pdfWorkspace.closeAnswerPdf();
		} catch (RuntimeException exception) {

			// Persistence has already succeeded. Continue refreshing authoritative state
			// but warn that filesystem cleanup may subsequently be unable to remove a
			// retained operating-system file handle.
			showAlert(Alert.AlertType.WARNING, "Delete Answer Booklet",
					"The Answer booklet metadata was deleted, but its open PDF could not be closed.",
					failureMessage(exception));
		}

		// Removing Answer persistence changes the unanswered queue immediately.
		answerCapturePane.refreshQuestions();
		refreshExamAssetsAfterAssetDeletion(answerFile.getExam(), null);
		deleteManagedAssetPdf(result, config, "Answer booklet");
		refreshActiveExamContext();
	}

	private void deleteManagedAssetPdf(SqliteExamAssetDeletionService.DeletionResult result, ApplicationConfig config,
			String assetLabel) {
		if (!result.sourceDocumentDeleted()) {

			// Another persisted asset still owns this SourceDocument, so deleting the
			// physical file would corrupt that surviving asset.
			return;
		}
		try {
			createExamPdfStore(config).deleteManagedPdf(result.relativePath());
		} catch (IOException | IllegalArgumentException exception) {

			// Database deletion is already committed. Report the orphaned physical file
			// explicitly rather than pretending the complete operation rolled back.
			showAlert(Alert.AlertType.WARNING, "Delete " + assetLabel,
					assetLabel + " metadata was deleted, but the managed PDF could not be removed.",
					failureMessage(exception));
		}
	}

	private void deleteQuestionBookletFromExamAssets(ExamBooklet booklet, ApplicationConfig config) {
		if (booklet == null) {
			throw new NullPointerException("booklet");
		}
		if (config == null) {
			throw new NullPointerException("config");
		}
		if (!confirmQuestionBookletDeletion(booklet)) {
			return;
		}
		ExamBooklet activeBooklet = examMetadataPane.getBooklet();
		boolean deletingActiveBooklet = activeBooklet != null && activeBooklet.getId() == booklet.getId();
		SqliteExamAssetDeletionService.DeletionResult result;
		try {

			// All dependent persistence disappears in one transaction before presentation
			// or managed-file state is changed.
			result = examAssetDeletionService.deleteQuestionBooklet(booklet);
		} catch (SQLException | IllegalArgumentException | IllegalStateException exception) {
			showAlert(Alert.AlertType.ERROR, "Delete Question Booklet", "The Question booklet could not be deleted.",
					failureMessage(exception));
			return;
		}
		try {
			if (pdfWorkspace.getDisplayedDocument() == PdfWorkspacePane.DocumentMode.VIEWER) {
				pdfWorkspace.closeViewerPdf();
			}
			if (deletingActiveBooklet) {

				// Release the managed source before filesystem cleanup, then remove every
				// transient capture reference to the deleted booklet identity.
				pdfWorkspace.closeExamPdf();
				examMetadataPane.clearActiveBooklet();
				questionCapturePane.clearForNewPdf();
			}
		} catch (RuntimeException exception) {
			showAlert(Alert.AlertType.WARNING, "Delete Question Booklet",
					"The Question booklet metadata was deleted, but its open PDF could not be closed.",
					failureMessage(exception));
		}

		// Both capture queues can contain Questions belonging to the deleted booklet.
		questionCapturePane.refreshImportedQuestions();
		answerCapturePane.refreshQuestions();
		Long preferredBookletId = null;
		if (!deletingActiveBooklet && activeBooklet != null
				&& activeBooklet.getExam().getId() == booklet.getExam().getId()) {
			preferredBookletId = Long.valueOf(activeBooklet.getId());
		}
		refreshExamAssetsAfterAssetDeletion(booklet.getExam(), preferredBookletId);
		deleteManagedAssetPdf(result, config, "Question booklet");
		refreshActiveExamContext();
	}

	private void deleteSelectedExam(Exam exam) {
		if (!examDeletionEnabled) {
			return;
		}
		setExamDeletionEnabled(false);
		if (exam == null || workingSubject == null || exam.getSubject().getId() != workingSubject.getId()
				|| packageImportInProgress || !allowWorkingSubjectChange()) {
			return;
		}
		try {
			var service = new ExamDeletionService(applicationConfig);
			var selection = service.inspect(workingSubject.getId(), exam.getId());
			packageImportInProgress = true;
			ExamDeletionDialog.show(primaryStage(), service, selection, pdfWorkspace::clearDocuments, _ -> {
				Subject subject = workingSubject;

				// Reuse the ordinary generation-aware context reset, keeping the Subject.
				curriculumSelectorPane.selectSubject(null);
				curriculumSelectorPane.selectSubject(subject);
				examMetadataPane.refreshSubjects();
				refreshAndShowCorpusDashboardHome();
			}, () -> packageImportInProgress = false);
		} catch (SQLException | RuntimeException failure) {
			packageImportInProgress = false;
			showAlert(Alert.AlertType.ERROR, "Delete Exam", "The Exam cannot be deleted.", failureMessage(failure));
		}
	}

	private void setExamDeletionEnabled(boolean enabled) {
		examDeletionEnabled = enabled;
		examAssetsPane.setExamDeletionEnabled(enabled);
	}

	private void deleteWorkingSubject(Stage owner) {
		if (!subjectDeletionEnabled) {
			return;
		}

		// Consume the session-only permission before validation or any modal dialog.
		setSubjectDeletionEnabled(false);
		if (workingSubject == null || packageImportInProgress || !allowWorkingSubjectChange()) {
			return;
		}
		try {
			var service = new SubjectDeletionService(applicationConfig);
			var selection = service.inspect(workingSubject.getId());
			packageImportInProgress = true;
			SubjectDeletionDialog.show(owner, service, selection, _ -> {

				// The ordinary Subject transition clears capture/PDF state and advances
				// asynchronous generations so stale loads cannot restore deleted data.
				curriculumSelectorPane.selectSubject(null);
				curriculumSelectorPane.refreshSubjects();
				examMetadataPane.refreshSubjects();
				refreshAndShowCorpusDashboardHome();
			}, () -> packageImportInProgress = false);
		} catch (SQLException | RuntimeException failure) {
			packageImportInProgress = false;
			showAlert(Alert.AlertType.ERROR, "Delete Subject", "The Subject cannot be deleted.",
					failureMessage(failure));
		}
	}

	private String diagnosticRuntimeKind() {
		String configured = System.getProperty("eqb.performance.runtimeKind", "unknown");
		return switch (configured) {
		case "eclipse", "installed" -> configured;
		default -> "unknown";
		};
	}

	private void editQuestionMetadata(Stage primaryStage, QuestionSearchDialog searchDialog, Question question,
			CurriculumRepository curriculumRepository, LegacyQuestionMetadataService metadataService) {
		LegacyQuestionMetadataDialog metadataDialog = new LegacyQuestionMetadataDialog(primaryStage, question);
		Optional<LegacyQuestionMetadataDialog.Result> result = metadataDialog.showAndWait();
		if (result.isEmpty()) {

			// The metadata Dialog has only just hidden. Reuse the Search Dialog on the
			// next JavaFX turn so its previous hide lifecycle has fully completed first.
			Platform.runLater(
					() -> showQuestionSearchDialog(primaryStage, searchDialog, curriculumRepository, metadataService));
			return;
		}
		LegacyQuestionMetadataDialog.Result replacement = result.get();
		try {

			// Edit Metadata deliberately preserves curriculum classification. Teachers
			// use Edit Question when the stored classification itself is incorrect.
			LegacyQuestionMetadataUpdateResult updateResult = metadataService.updateMetadataWithResult(question,
					replacement.questionCode(), replacement.marks(), question.getClassification(),
					replacement.sharedContextCaptureRequired(), replacement.responseType());
			Question updated = updateResult.question();
			questionCapturePane.refreshImportedQuestions();
			answerCapturePane.refreshQuestions();
			if (updateResult
					.sharedContextOutcome() == LegacyQuestionMetadataUpdateResult.SharedContextOutcome.CONVERTED_SHARED_CONTEXT_TO_QUESTION_REGIONS) {

				// Shared-context conversion deliberately introduces its own follow-up
				// decision workflow before Search is resumed.
				offerQuestionRecaptureAfterSharedContextConversion(primaryStage, searchDialog, updated,
						curriculumRepository, metadataService);
				return;
			}

			// A metadata-only correction has no intervening workspace or modal step.
			// Defer Search reuse until this metadata Dialog's Save event has completely
			// unwound; otherwise the reusable Search showAndWait() can be lost.
			Platform.runLater(() -> resumeSearchAfterEdit(primaryStage, searchDialog, updated.getId(),
					curriculumRepository, metadataService));
		} catch (IllegalArgumentException | IllegalStateException exception) {
			showAlert(Alert.AlertType.ERROR, "Edit Question Metadata", "The question metadata could not be saved.",
					exception.getMessage());

			// The error Dialog has also just completed a nested modal lifecycle. Resume
			// Search on the next JavaFX turn rather than nesting another immediate reuse.
			Platform.runLater(
					() -> showQuestionSearchDialog(primaryStage, searchDialog, curriculumRepository, metadataService));
		}
	}

	private void failCorpusDashboardQuestionCorrection(Runnable returnHandler, Throwable failure) {
		if (corpusDashboardCaptureReturnHandler != returnHandler) {

			// A later navigation request owns the application now. Do not let obsolete
			// asynchronous failure replace its workspace.
			return;
		}
		Throwable effectiveFailure = failure == null
				? new IllegalStateException("Question correction could not be prepared.")
				: failure;
		try {

			// A failed Dashboard transition must not leave a partially opened managed PDF
			// behind when the persistence-derived home screen is restored.
			pdfWorkspace.closeManagedPdfSessions();
		} catch (RuntimeException closeFailure) {
			effectiveFailure.addSuppressed(closeFailure);
		}
		hideWorkspaceBusy();
		clearCorpusDashboardCaptureReturn();
		showAlert(Alert.AlertType.ERROR, "Complete Question", "Question capture could not be opened.",
				failureMessage(effectiveFailure));

		// Return to the authoritative Dashboard state after the failed correction
		// transition rather than leaving a half-initialised capture workspace visible.
		returnHandler.run();
	}

	private void failDashboardAnswerCapture(Runnable returnHandler, long request, Throwable failure) {
		if (!applicationBusyOverlay.owns(request) || corpusDashboardCaptureReturnHandler != returnHandler) {

			// An obsolete worker cannot change the active workspace.
			return;
		}
		Throwable effectiveFailure = failure == null
				? new IllegalStateException("Answer Capture could not be prepared.")
				: failure;

		// Remove the overlay before showing a modal error.
		applicationBusyOverlay.finish(request);
		try {
			pdfWorkspace.closeManagedPdfSessions();
		} catch (RuntimeException closeFailure) {
			effectiveFailure.addSuppressed(closeFailure);
		}
		answerCapturePane.setExamScope(null);
		setCaptureWorkspaceSectionVisibility(true, true, true);
		curriculumSelectorPane.setClassificationControlsDisabled(false);
		clearCorpusDashboardCaptureReturn();
		showAlert(Alert.AlertType.ERROR, "Capture Answers", "Answer Capture could not be opened.",
				failureMessage(effectiveFailure));

		// Restore the authoritative Dashboard after error acknowledgement.
		returnHandler.run();
	}

	private void failDashboardNewQuestionCapture(Runnable returnHandler, Throwable failure) {
		if (corpusDashboardCaptureReturnHandler != returnHandler) {

			// The user has already left this asynchronous capture request. Its late
			// failure must not replace the current workspace.
			return;
		}
		Throwable effectiveFailure = failure == null
				? new IllegalStateException("Question capture could not be prepared.")
				: failure;
		try {

			// Do not leave a partially opened Dashboard-owned document behind after a
			// failed asynchronous transition.
			pdfWorkspace.closeExamPdf();
		} catch (RuntimeException closeFailure) {
			effectiveFailure.addSuppressed(closeFailure);
		}
		curriculumSelectorPane.setClassificationControlsDisabled(false);

		// Failure completes the asynchronous transition and therefore removes progress.
		hideWorkspaceBusy();
		clearCorpusDashboardCaptureReturn();
		showAlert(Alert.AlertType.ERROR, "Capture Questions", "Question capture could not be opened.",
				failureMessage(effectiveFailure));

		// Restore the persistence-derived Dashboard rather than leaving the user in an
		// incomplete capture workspace.
		returnHandler.run();
	}

	private void failExamAssetsQuestionCaptureRefresh(Throwable failure) {
		Throwable effectiveFailure = failure == null
				? new IllegalStateException("Question capture could not be prepared.")
				: failure;
		try {

			// The new PDF had already replaced the previous capture document before the
			// corpus refresh failed. Remove it so Exam/Assets is not paired with stale
			// capture metadata.
			pdfWorkspace.closeExamPdf();
		} catch (RuntimeException closeFailure) {
			effectiveFailure.addSuppressed(closeFailure);
		}

		// Exam/Assets remains mounted and retains its Dashboard Return action.
		hideWorkspaceBusy();
		showAlert(Alert.AlertType.ERROR, "Open Exam for Capture",
				"The selected Question booklet could not be prepared for capture.", failureMessage(effectiveFailure));
	}

	private void failRevisionExport(Task<RevisionExportResult> task, Alert progressAlert,
			PerformanceOperation operation) {
		operation.failed();
		try {
			finishRevisionExport();
			progressAlert.close();
		} finally {

			// Do not include time waiting for the error dialog.
			operation.close();
		}
		showAlert(Alert.AlertType.ERROR, "Export Revision HTML", "The revision export could not be completed.",
				failureMessage(task.getException()));
	}

	private void failScormExport(Task<ScormExportResult> task, Alert progressAlert, PerformanceOperation operation) {
		operation.failed();
		try {
			finishScormExport();
			progressAlert.close();
		} finally {
			operation.close();
		}
		showAlert(Alert.AlertType.ERROR, "Export Revision SCORM", "The SCORM export could not be completed.",
				failureMessage(task.getException()));
	}

	private String failureMessage(Throwable failure) {
		StringBuilder message = new StringBuilder();
		Throwable cause = failure;
		while (cause != null) {
			String causeMessage = cause.getMessage();
			if (causeMessage != null && !causeMessage.isBlank()) {
				if (!message.isEmpty()) {
					message.append("\n\n");
				}
				message.append(causeMessage);
			}
			cause = cause.getCause();
		}
		if (message.isEmpty()) {
			return "An unexpected error occurred.";
		}
		return message.toString();
	}

	private void failWorkingSubjectCaptureRefresh(Subject subject, long generation, Throwable failure) {
		if (!isCurrentWorkingSubjectRefresh(subject, generation)) {

			// Failure from obsolete work is irrelevant to the current Subject and must not
			// interrupt the teacher with a stale error.
			return;
		}
		String message = failure == null ? "Subject-dependent data could not be loaded." : failureMessage(failure);

		// Curriculum choices and both queues were cleared before loading began, so a
		// failure cannot leave data from the previous Subject presented as current.
		showAlert(Alert.AlertType.ERROR, "Working Subject", "Data for the Working Subject could not be loaded.",
				message);
	}

	private SharedQuestionContext findExistingSplitSharedContext(Question originalQuestion) {
		SourceQuestion matchingSource = null;
		SharedQuestionContext matchingContext = null;
		for (Question candidate : questionRepository.findAll()) {
			if (candidate.getBooklet().getId() != originalQuestion.getBooklet().getId()) {
				continue;
			}
			if (!candidate.hasSourceQuestion()) {
				continue;
			}
			SourceQuestion candidateSource = candidate.getSourceQuestion();
			if (!candidateSource.getSourceQuestionCode().equals(originalQuestion.getQuestionCode())) {
				continue;
			}
			if (matchingSource != null && matchingSource.getId() != candidateSource.getId()) {

				// The booklet-scoped source code is expected to identify one persisted
				// SourceQuestion only.
				throw new IllegalStateException(
						"More than one SourceQuestion uses source code " + originalQuestion.getQuestionCode());
			}
			matchingSource = candidateSource;
			if (!candidate.hasSharedContext()) {
				continue;
			}
			SharedQuestionContext candidateContext = candidate.getSharedContext();
			if (matchingContext != null && matchingContext.getId() != candidateContext.getId()) {
				throw new IllegalStateException("Existing source Question " + originalQuestion.getQuestionCode()
						+ " has inconsistent shared context links");
			}
			matchingContext = candidateContext;
		}
		if (matchingSource == null) {

			// No existing multipart group is available for reuse.
			return null;
		}
		if (matchingSource.getSharedContextStatus() == SharedContextStatus.UNKNOWN) {
			throw new IllegalArgumentException("Existing source Question " + originalQuestion.getQuestionCode()
					+ " still has unresolved shared context status");
		}
		if (matchingSource.getSharedContextStatus() == SharedContextStatus.NONE) {
			if (matchingContext != null) {
				throw new IllegalStateException(
						"Existing no-shared-context source Question unexpectedly uses shared context");
			}
			return null;
		}
		if (matchingContext == null) {
			throw new IllegalStateException("Existing source Question " + originalQuestion.getQuestionCode()
					+ " is recorded as having a shared context, but no shared context could be found");
		}
		return matchingContext;
	}

	private void finishContributorAssignmentInstallation(long request) {
		if (contributorAssignmentInstallationRequest == request) {
			contributorAssignmentInstallationRequest = 0;
		}
		applicationBusyOverlay.finish(request);
	}

	private void finishCorpusDashboardLifecycleChange(CorpusDashboardPane initiatingDashboard) {
		corpusDashboardLifecycleChangeRunning = false;

		// Clear the exact pane that displayed this operation's progress. It may have
		// been detached meanwhile by a Working Subject transition.
		if (initiatingDashboard != null) {
			initiatingDashboard.setExamLifecycleChangeInProgress(false);
		}
	}

	private void finishCorpusDashboardRefresh(long generation) {
		if (!corpusDashboardRefreshProgress.owns(generation)) {
			return;
		}
		corpusDashboardRefreshTask = null;
		corpusDashboardRefreshProgress.finish(generation);
	}

	private void finishCorpusDashboardReviewChange(CorpusDashboardPane initiatingDashboard) {
		corpusDashboardReviewChangeRunning = false;
		if (initiatingDashboard != null) {
			initiatingDashboard.setApplicabilityReviewChangeInProgress(false);
		}
	}

	private void finishImportedArchiveCleanup(Alert progress, Path deleted, Throwable failure) {
		dismissCompletedProgress(progress);
		packageImportInProgress = false;
		updateProtectedOperationActions();
		if (failure != null) {

			// File deletion is independent of the already committed import.
			showAlert(Alert.AlertType.WARNING, "Imported File Cleanup",
					"The import succeeded, but file deletion could not be confirmed.",
					"No repeat import is required.\n\n" + failureMessage(failure), failure);
			return;
		}
		showAlert(Alert.AlertType.INFORMATION, "Imported File Deleted", "The imported package file has been deleted.",
				"The following file has been removed:\n\n" + deleted);
	}

	private void finishLegacyQuestionImportDashboardReturn() {
		boolean returnToDashboard = legacyQuestionImportDashboardOwned;
		legacyQuestionImportDashboardOwned = false;
		if (!returnToDashboard) {

			// No Dashboard-owned legacy intake is active, so there is no navigation
			// transition to complete.
			return;
		}
		if (corpusDashboardCaptureReturnHandler != null) {

			// Dashboard-owned Exam/Assets already holds the authoritative return session.
			returnToCorpusDashboardFromExamAssets();
			return;
		}

		// Defensive fallback still restores the operational home if the visible return
		// callback was lost while the modal import dialog was open.
		refreshAndShowCorpusDashboardHome();
	}

	private void finishNewSubjectSnapshotInstallation(ApplicationConfig config, IncomingArchiveCleanup.Source source,
			String subjectName, SubjectImportCoordinator.Result result, Throwable refreshFailure) {
		packageImportInProgress = false;
		updateProtectedOperationActions();
		if (refreshFailure != null) {

			// Publication has already committed. A presentation
			// failure must not be reported as an import rollback.
			showAlert(Alert.AlertType.ERROR, "Subject Imported", subjectName + " was imported.",
					"The import completed, but the Dashboard could not be refreshed.\n\n"
							+ failureMessage(refreshFailure));
			return;
		}
		if (result.replay()) {
			showAlert(Alert.AlertType.INFORMATION, "Subject Already Imported", subjectName + " is already available.",
					"No duplicate records were created.");
			return;
		}
		showImportedPackageSuccess("Subject Imported", subjectName + " is now available.",
				"Select the Subject from the ordinary Working Subject selector.\n\n"
						+ "The imported Subject is read-only.\n\n" + "Pre-import backup:\n"
						+ result.backupArchivePath(),
				config, source, ExamWorkPackageType.SUBJECT_SNAPSHOT, result.packageId(),
				() -> subjectImportDigest(config, result.packageId()));
	}

	private void finishRevisionExport() {
		revisionExportRunning = false;
		updateProtectedOperationActions();
	}

	private void finishRevisionPdfExport(Task<RevisionPdfExportResult> task, Alert progressAlert,
			PerformanceOperation operation) {
		boolean successful = task.getState() == Worker.State.SUCCEEDED;
		boolean cancelled = task.isCancelled();
		try {
			revisionPdfExportRunning = false;
			updateProtectedOperationActions();
			progressAlert.close();
			if (successful) {
				operation.resultCount(task.getValue().statistics().getRenderableQuestions());
			} else {
				operation.failed();
			}
		} catch (RuntimeException | Error failure) {
			operation.failed();
			throw failure;
		} finally {

			// Diagnostics finish before the user acknowledges the result dialog.
			operation.close();
		}
		if (successful) {
			RevisionPdfExportResult result = task.getValue();
			showAlert(Alert.AlertType.INFORMATION, "Export Revision PDF", "Revision PDF exported successfully.",
					revisionExportSuccessMessage("PDF file:", result.destination(), result.statistics()) + "\nPages: "
							+ result.pageCount());
		} else if (!cancelled) {
			showAlert(Alert.AlertType.ERROR, "Export Revision PDF", "The revision PDF could not be completed.",
					failureMessage(task.getException()));
		}
	}

	private void finishScormExport() {
		scormExportRunning = false;
		updateProtectedOperationActions();
	}

	private void finishSubjectSnapshotRefresh(Alert progress, String subjectName,
			SubjectImportCoordinator.Result result, Throwable refreshFailure, ApplicationConfig config,
			IncomingArchiveCleanup.Source source) {
		QuestionBankApplication.dismissCompletedProgress(progress);
		packageImportInProgress = false;
		updateProtectedOperationActions();
		if (refreshFailure != null) {

			// Publication has committed. A subsequent application
			// presentation failure must not be described as a rollback.
			showAlert(Alert.AlertType.ERROR, "Subject Refreshed", subjectName + " was refreshed.",
					"The authoritative refresh completed, but the application "
							+ "could not reload its current Subject data.\n\n" + failureMessage(refreshFailure),
					refreshFailure);
			return;
		}
		if (result.replay()) {
			showAlert(Alert.AlertType.INFORMATION, "Subject Already Refreshed", subjectName + " is already up to date.",
					"No duplicate records were created and no additional backup was required.");
			return;
		}
		showImportedPackageSuccess("Subject Refreshed", subjectName + " has been refreshed.",
				"The approved authoritative snapshot has been imported.\n\n" + "The Subject remains read-only.\n\n"
						+ "Pre-import backup:\n" + result.backupArchivePath(),
				config, source, ExamWorkPackageType.SUBJECT_SNAPSHOT, result.packageId(),
				() -> subjectImportDigest(config, result.packageId()));
	}

	private void focusStoredQuestionRegions(Question question) {
		List<PdfWorkspacePane.RegionSelection> regions = question.getRegions().stream()
				.map(region -> new PdfWorkspacePane.RegionSelection(PdfWorkspacePane.DocumentMode.EXAM,
						region.pageNumber(), region.x(), region.y(), region.width(), region.height()))
				.toList();

		// Stored Question regions are shown only while the full Question editor owns
		// the workspace. An empty list also clears any stale previous overlay.
		pdfWorkspace.focusStoredRegions(regions);
	}

	private void handleCloseRequest(javafx.stage.WindowEvent event, Stage primaryStage) {
		event.consume();
		requestApplicationExit(primaryStage);
	}

	private void handleExamAssetsBookletMetadataUpdated(ExamBooklet updatedBooklet) {
		if (updatedBooklet == null) {
			throw new NullPointerException("updatedBooklet");
		}
		ExamBooklet activeBooklet = examMetadataPane.getBooklet();
		if (activeBooklet == null || activeBooklet.getId() != updatedBooklet.getId()) {

			// Editing another booklet must not disturb the current Capture target.
			return;
		}

		// Replace the active immutable booklet snapshot so Name, Type and Expected
		// Questions agree immediately with persistence.
		examMetadataPane.refreshActiveBookletPlanning(updatedBooklet);

		// A Type change affects defaults for future Question capture from this booklet.
		questionCapturePane.refreshForActiveBooklet();
		refreshActiveExamContext();
	}

	private void handlePdfSelectionInvalidated() {
		CaptureSelectionOwner owner = captureSelectionState.getOwner();
		if (owner == null) {
			return;
		}

		// Route cancellation back through the workflow that owns the logical
		// selection. Its ordinary clear path also clears CaptureSelectionState.
		//
		// PdfWorkspacePane.clearSelection() itself never invokes the cancellation
		// callback, so these programmatic clear operations cannot recurse.
		switch (owner) {
		case QUESTION -> questionCapturePane.clearCurrentSelection();
		case SHARED_CONTEXT -> questionCapturePane.clearSharedContextCurrentSelection();
		case ANSWER -> {
			answerCapturePane.clearCurrentSelectionForPageChange();
			clearCaptureSelection(CaptureSelectionOwner.ANSWER);
		}
		}
	}

	private void handleQuestionSaveBusy(boolean busy) {
		if (applicationBusyOverlay == null) {
			return;
		}
		if (busy) {
			if (questionSaveBusyRequest != 0) {
				return;
			}

			// begin() returns zero if another operation already owns
			// the overlay. Save must never take over that operation.
			questionSaveBusyRequest = applicationBusyOverlay.begin("Saving Question...");
			return;
		}

		// Release only the overlay request owned by Question Save.
		// A superseded save cannot dismiss a newer navigation overlay.
		long request = questionSaveBusyRequest;
		questionSaveBusyRequest = 0;
		applicationBusyOverlay.finish(request);
	}

	private void handleRegionSelection(PdfWorkspacePane.RegionSelection selection) {
		if (selection.documentMode() == PdfWorkspacePane.DocumentMode.ANSWER) {

			// The newly completed Answer rectangle becomes the application's single pending
			// selection before AnswerCapturePane receives it.
			claimCaptureSelection(CaptureSelectionOwner.ANSWER);
			answerCapturePane.acceptSelection(selection);
			return;
		}
		if (selection.documentMode() == PdfWorkspacePane.DocumentMode.EXAM) {
			if (questionCapturePane.isCapturingSharedContext()) {

				// Shared-context capture owns this Exam-PDF rectangle and supersedes any
				// incompatible pending selection from another workflow.
				claimCaptureSelection(CaptureSelectionOwner.SHARED_CONTEXT);
				questionCapturePane.acceptSharedContextSelection(selection);
			} else {

				// Ordinary Question capture owns this Exam-PDF rectangle and supersedes any
				// incompatible pending selection from another workflow.
				claimCaptureSelection(CaptureSelectionOwner.QUESTION);
				questionCapturePane.acceptSelection(selection);
			}
		}
	}

	private void handleSubjectChanged(Subject newSubject) {
		if (restoringWorkingSubject) {
			return;
		}
		if (activeAssignmentContext != null
				&& (newSubject == null || newSubject.getId() != activeAssignmentContext.subject().getId())) {

			// A selected assignment owns the Working Subject. Restore its
			// authoritative value without clearing any capture state.
			Platform.runLater(() -> {
				restoringWorkingSubject = true;
				try {
					curriculumSelectorPane.selectSubject(activeAssignmentContext.subject());
				} finally {
					restoringWorkingSubject = false;
				}
			});
			return;
		}
		boolean subjectValueChanged = !Objects.equals(workingSubject, newSubject);
		boolean guardedSubjectChange = subjectValueChanged && !assignmentSelectionInProgress;
		if (guardedSubjectChange && !allowWorkingSubjectChange()) {

			// The application-managed Subject handler has not cleared curriculum,
			// Question, Answer or PDF state because the transition was rejected before
			// the asynchronous refresh began.
			Platform.runLater(() -> {
				restoringWorkingSubject = true;
				try {

					// Restore only the accepted Subject value. Existing classification
					// and PDF state were deliberately preserved by the rejected change.
					curriculumSelectorPane.selectSubject(workingSubject);
				} finally {
					restoringWorkingSubject = false;
				}
			});
			return;
		}

		// Working Subject becomes authoritative synchronously. Persistence-heavy
		// rebuilding of Subject-dependent data is deferred to the application worker.
		workingSubject = newSubject;
		if (subjectValueChanged) {
			protectedOperationGeneration++;

			// A Dashboard return belongs to the Subject from which that workflow was
			// launched. Once Working Subject changes, that old Dashboard is no longer a
			// valid return destination.
			if (examAssetsPane != null) {
				examAssetsPane.clearCorpusDashboardReturnHandler();
			}
			clearCorpusDashboardCaptureReturn();

			// A Subject change also invalidates any in-flight Dashboard transition
			// presentation belonging to the previous Subject.
			hideWorkspaceBusy();

			// Pending legacy preflight belongs to the previous authoritative Subject
			// and cannot survive an accepted application-level Subject transition. This
			// is context invalidation, not user cancellation, so never navigate back to
			// the Dashboard belonging to the old Subject.
			resetLegacyQuestionImportState();

			// The PDF workspace is Subject-dependent application context. Remove any
			// document that still belongs to the previous Subject before replacement
			// state begins loading.
			clearPdfWorkspaceForSubjectChange(newSubject);
		}

		// Curriculum, Question/Answer and visible Exam/Assets share one asynchronous
		// generation so stale work cannot overwrite a later Subject selection.
		startWorkingSubjectRefresh(newSubject);
		examMetadataPane.invalidateForSubjectChange(newSubject);

		// Moving application Subject may invalidate an active Exam from the old
		// Subject, so this lightweight visible context changes immediately.
		refreshActiveExamContext();

		// Whole-Subject export is available only for a selected locally
		// authoritative Subject. Recalculate the menu's enabled state
		// whenever Working Subject changes.
		updateContributorAssignmentActions();
	}

	private void hideWorkspaceBusy() {
		if (contributorAssignmentInstallationRequest != 0) {

			// Workspace invalidation does not own the installation lifecycle.
			return;
		}
		if (applicationBusyOverlay != null) {
			applicationBusyOverlay.cancel();
		}
	}

	private AnswerFile importAnswerBookletFromExamAssets(Exam exam, Path sourcePath, String name,
			boolean containsAnswerExplanations, ApplicationConfig config) throws IOException, SQLException {
		if (exam == null) {
			throw new NullPointerException("exam");
		}
		if (sourcePath == null) {
			throw new NullPointerException("sourcePath");
		}
		if (config == null) {
			throw new NullPointerException("config");
		}
		if (name == null || name.isBlank()) {
			throw new IllegalArgumentException("Answer booklet name must not be blank");
		}
		if (examAssetsPane.isInspectionOnly()) {
			throw new IllegalStateException("Exam asset inspection is read-only");
		}
		SqliteDatabase database = new SqliteDatabase(config.databasePath());
		SqliteExamWriter writer = new SqliteExamWriter(database);

		// Cross-type duplication is also unsafe: an Answer add must not silently reuse
		// bytes already managed as a Question booklet or another Answer asset.
		String sourceHash = requireNewManagedPdfContent(sourcePath, writer, "Answer booklet");
		PdfStore pdfStore = createExamPdfStore(config);
		Path storedPath = new CoordinatorExamPdfImportService(pdfStore, writer).importPdf(sourcePath, exam);
		String storedHash = new SourceDocumentHashService().sha256(storedPath);
		if (!sourceHash.equals(storedHash)) {

			// Do not register an AnswerFile if the managed bytes no longer match the
			// source that passed duplicate detection.
			throw new IOException("Answer booklet PDF changed while it was being copied");
		}
		String relativePath = pdfStore.relativePath(storedPath);
		SqliteAnswerWriter answerWriter = new SqliteAnswerWriter(database, writer);

		// Creation and explanation metadata are persisted only after duplicate and byte
		// integrity checks have succeeded.
		return answerWriter.findOrCreateAnswerFile(exam, name.strip(), relativePath, storedHash,
				containsAnswerExplanations);
	}

	private void importCurriculum(Stage primaryStage, ApplicationConfig config) {
		if (!allowCurriculumModification("Curriculum Import")) {
			return;
		}
		Subject subject = workingSubject;
		CurriculumImportDialog dialog = new CurriculumImportDialog(primaryStage, config.curriculumDataRoot(), subject);
		Optional<ButtonType> result = dialog.showAndWait();
		if (result.isEmpty() || result.get().getButtonData() != ButtonBar.ButtonData.OK_DONE) {
			return;
		}
		try {
			Path selectedWorkbook = dialog.getSelectedFile();

			// Validate the selected external workbook before retaining it in managed
			// application storage.
			CurriculumExcelImporter excelImporter = new CurriculumExcelImporter();
			List<CurriculumImportRow> rows = excelImporter.read(selectedWorkbook);

			// A curriculum source may be selected from anywhere, but its retained copy
			// belongs to the authoritative Subject and syllabus-version directory.
			new CurriculumWorkbookStore(new ManagedDataLayout(config.dataRoot())).manageWorkbook(subject.getName(),
					dialog.getVersionName(), selectedWorkbook);
			SqliteDatabase database = new SqliteDatabase(config.databasePath());
			SqliteCurriculumWriter writer = new SqliteCurriculumWriter(database);
			SqliteCurriculumImporter importer = new SqliteCurriculumImporter(database, writer);
			CurriculumImportResult importResult = importer.importSyllabusWithResult(subject.getName(),
					dialog.getVersionName(), dialog.isCurrent(), rows);
			curriculumSelectorPane.refreshSubjects();
			examMetadataPane.refreshSubjects();

			// The current Subject has gained or confirmed curriculum data. Rebuild the
			// complete application Subject snapshot, including Dashboard mapping status.
			startWorkingSubjectRefresh(subject);
			if (importResult.imported()) {
				showAlert(Alert.AlertType.INFORMATION, "Curriculum Import", "Curriculum imported successfully.",
						subject.getName() + " " + dialog.getVersionName());
			} else {
				showAlert(Alert.AlertType.INFORMATION, "Curriculum Import", "Curriculum already imported.",
						subject.getName() + " " + dialog.getVersionName()
								+ " is already imported. No changes were required.");
			}
		} catch (IOException e) {
			showAlert(Alert.AlertType.ERROR, "Curriculum Import", "Could not read or copy the Excel file.",
					e.getMessage());
		} catch (CurriculumImportConflictException e) {
			showAlert(Alert.AlertType.ERROR, "Curriculum Import", "Could not import curriculum.", e.getMessage());
		} catch (SQLException e) {
			showAlert(Alert.AlertType.ERROR, "Curriculum Import", "Could not save the curriculum.", e.getMessage());
		} catch (IllegalArgumentException e) {
			showAlert(Alert.AlertType.ERROR, "Curriculum Import", "The curriculum file is invalid.", e.getMessage());
		}
	}

	private void importLegacyQuestionMetadata(Stage primaryStage, ApplicationConfig config, boolean dashboardOwned) {
		if (!legacyImportEnabled) {
			return;
		}
		legacyQuestionImportDashboardOwned = dashboardOwned;
		if (workingSubject == null) {
			showAlert(Alert.AlertType.WARNING, "Legacy Question Import", "No Working Subject is selected.",
					"Select a Working Subject before importing legacy Question metadata.");
			cancelPendingLegacyQuestionImport();
			return;
		}
		try {
			SqliteDatabase database = new SqliteDatabase(config.databasePath());
			CurriculumRepository curriculumRepository = new SqliteCurriculumRepository(database);
			Subject subject = workingSubject;
			LegacyQuestionImportDialog dialog = new LegacyQuestionImportDialog(primaryStage, subject,
					curriculumRepository);
			Optional<ButtonType> result = dialog.showAndWait();
			if (result.isEmpty() || result.get().getButtonData() != ButtonBar.ButtonData.OK_DONE) {
				cancelPendingLegacyQuestionImport();
				return;
			}
			SyllabusVersion syllabusVersion = dialog.getSelectedSyllabusVersion();
			Path sourceWorkbook = dialog.getSelectedFile();
			legacyQuestionSourceDirectory = sourceWorkbook.toAbsolutePath().normalize().getParent();
			legacyQuestionPdfDirectorySeeded = false;
			LegacyQuestionWorkbookReader reader = new LegacyQuestionWorkbookReader();
			List<LegacyQuestionSheet> sheets = reader.read(sourceWorkbook);
			SqliteExamWriter examWriter = new SqliteExamWriter(database);
			LegacyExamImportEligibility eligibility = new LegacyExamImportEligibility(database);
			List<LegacyExamMappingDialog.ExistingExamChoice> existing = new ArrayList<>();
			for (Exam exam : examWriter.findExamsForSubject(subject)) {
				ExamAssetExpectations counts = examWriter.findExamAssetExpectations(exam);
				existing.add(
						new LegacyExamMappingDialog.ExistingExamChoice(exam, counts.availableQuestionBookletCount(),
								counts.availableAnswerFileCount(), eligibility.rejectionReason(exam)));
			}
			LegacyExamMappingDialog mappingDialog = new LegacyExamMappingDialog(primaryStage, sheets, existing);
			Optional<Map<LegacyExamKey, LegacyExamIdentity>> confirmed = mappingDialog.showAndWait();
			if (confirmed.isEmpty()) {
				cancelPendingLegacyQuestionImport();
				return;
			}

			// A confirmed saved Exam contributes its exact spelling and identity.
			// COMPLETE and developed Exams cannot pass the confirmation dialog.
			Map<LegacyExamKey, LegacyExamIdentity> mappings = Map.copyOf(confirmed.get());
			LegacyQuestionWorkbookStore workbookStore = new LegacyQuestionWorkbookStore(
					new ManagedDataLayout(config.dataRoot()));
			Path managedWorkbook = workbookStore.manageWorkbook(subject.getName(), syllabusVersion.getName(),
					sourceWorkbook);
			PendingLegacyQuestionImport pending = new PendingLegacyQuestionImport(subject, syllabusVersion,
					managedWorkbook, mappings);
			continueLegacyQuestionImport(primaryStage, config, pending);
		} catch (IOException exception) {
			showAlert(Alert.AlertType.ERROR, "Legacy Question Import", "Could not read or retain the Excel workbook.",
					exception.getMessage());
			cancelPendingLegacyQuestionImport();
		} catch (SQLException exception) {
			showAlert(Alert.AlertType.ERROR, "Legacy Question Import", "Could not load saved examinations.",
					exception.getMessage());
			cancelPendingLegacyQuestionImport();
		} catch (IllegalArgumentException | IllegalStateException exception) {
			showAlert(Alert.AlertType.ERROR, "Legacy Question Import", "The legacy Question import could not start.",
					exception.getMessage());
			cancelPendingLegacyQuestionImport();
		}
	}

	private ExamBooklet importQuestionBookletFromExamAssets(Exam exam, Path sourcePath, String name,
			ExamBookletQuestionFormat questionFormat, Integer expectedQuestionCount, String legacyPaperCode,
			AnswerFile answerFile, ApplicationConfig config) throws IOException, SQLException {
		Objects.requireNonNull(exam, "exam");
		Objects.requireNonNull(sourcePath, "sourcePath");
		Objects.requireNonNull(questionFormat, "questionFormat");
		Objects.requireNonNull(config, "config");
		if (name == null || name.isBlank()) {
			throw new IllegalArgumentException("Question booklet name must not be blank");
		}
		if (answerFile != null && answerFile.getExam().getId() != exam.getId()) {
			throw new IllegalArgumentException("Selected Answer booklet belongs to another Exam");
		}
		if (examAssetsPane.isInspectionOnly()) {
			throw new IllegalStateException("Exam asset inspection is read-only");
		}
		SqliteDatabase database = new SqliteDatabase(config.databasePath());
		SqliteExamWriter writer = new SqliteExamWriter(database);
		String sourceHash = requireNewManagedPdfContent(sourcePath, writer, "Question booklet");
		PdfStore pdfStore = createExamPdfStore(config);
		Path storedPath = new CoordinatorExamPdfImportService(pdfStore, writer).importPdf(sourcePath, exam);
		String storedHash = new SourceDocumentHashService().sha256(storedPath);
		if (!sourceHash.equals(storedHash)) {
			throw new IOException("Question booklet PDF changed while being copied");
		}
		String relativePath = pdfStore.relativePath(storedPath);
		SqliteExamImporter importer = new SqliteExamImporter(database, writer);

		// New booklet, optional legacy Paper identity and selected existing Answer
		// assignment are persisted together, not as two independent Save actions.
		return importer.importExam(exam.getSubject(), exam.getProvider().getName(), exam.getYear(), exam.getName(),
				name.strip(), relativePath, questionFormat, expectedQuestionCount, storedHash, legacyPaperCode,
				answerFile);
	}

	private void initialiseCapturePanes(Stage primaryStage, ApplicationConfig config, SqliteDatabase database,
			SourceQuestionRepository sourceQuestionRepository, SqliteQuestionCaptureService questionCaptureService,
			LegacyQuestionSplitService legacyQuestionSplitService, SqliteAnswerWriter answerWriter) {

		// The selector receives application-level Subject creation through the same
		// database used by the rest of the capture workflow.
		curriculumSelectorPane = createCurriculumSelectorPane(primaryStage, database);
		answerCapturePane = new AnswerCapturePane(questionRepository, answerWriter,
				new ManagedDataLayout(config.dataRoot()), config.pdfDataRoot(), this::openAnswerPdf,
				() -> pdfWorkspace.showDocument(PdfWorkspacePane.DocumentMode.ANSWER),
				this::allowAnswerCaptureTransition, examMetadataPane::getBooklet,
				() -> clearCaptureSelection(CaptureSelectionOwner.ANSWER), questionExtractor,
				pdfWorkspace::getAnswerPdfSession,
				pageNumber -> pdfWorkspace.showPage(PdfWorkspacePane.DocumentMode.ANSWER, pageNumber),
				(selected, completed) -> pdfWorkspace.openAnswerPdfAsync(selected.path(), completed));
		answerCapturePane.setPerformanceRecorder(performanceRecorder);
		answerCapturePane.refreshQuestions();
		SharedContextCapturePane sharedContextCapturePane = new SharedContextCapturePane(
				new SqliteSharedQuestionContextRepository(database), examMetadataPane::getBooklet, questionExtractor,
				pdfWorkspace::getExamPdfSession, () -> clearCaptureSelection(CaptureSelectionOwner.SHARED_CONTEXT),
				() -> !captureSelectionState.isOwnedBy(CaptureSelectionOwner.QUESTION));
		questionCapturePane = new QuestionCapturePane(questionRepository, sourceQuestionRepository,
				questionCaptureService, legacyQuestionSplitService, sharedContextCapturePane, questionExtractor,
				curriculumSelectionModel, curriculumSelectorPane, examMetadataPane::getBooklet,
				pdfWorkspace::getExamPdfSession, question -> activateImportedQuestion(question, config),
				pageNumber -> pdfWorkspace.showPage(PdfWorkspacePane.DocumentMode.EXAM, pageNumber),
				this::confirmDiscardAcceptedQuestionRegions, this::transferQuestionSelectionToSharedContext,
				() -> clearCaptureSelection(CaptureSelectionOwner.QUESTION), answerCapturePane::refreshQuestions);
		questionCapturePane.setPerformanceRecorder(performanceRecorder);
		questionCapturePane.setQuestionSaveBusyHandler(this::handleQuestionSaveBusy);
		questionCapturePane.setQuestionSaveCommittedHandler(() -> {
			if (performanceCorpusCheckpointRecorder != null) {
				performanceCorpusCheckpointRecorder.questionSaved();
			}
		});
		questionCapturePane.refreshImportedQuestions();
	}

	private void initialiseCaptureWorkflow(Stage primaryStage, ApplicationConfig config, SqliteDatabase database) {
		questionRepository = new SqliteQuestionRepository(database);

		// Curriculum Subject state is persistence-only at this boundary and can be
		// safely loaded by the application worker before JavaFX publication.
		workingSubjectCurriculumSnapshotLoader = curriculumSelectionModel::loadSubjectSnapshot;

		// Working Subject transitions load the corpus once at application level and
		// then publish that same immutable snapshot to Question and Answer capture.
		workingSubjectQuestionSnapshotLoader = questionRepository::findAll;

		// Construct the capture-specific persistence services in the same order as the
		// original composition root before handing them to the focused pane wiring.
		SourceQuestionRepository sourceQuestionRepository = new SqliteSourceQuestionRepository(database);
		SqliteQuestionCaptureService questionCaptureService = new SqliteQuestionCaptureService(database);
		LegacyQuestionSplitService legacyQuestionSplitService = new LegacyQuestionSplitService(database);

		// Retain the assessment writer because booklet inspection later records
		// structural planning against the same authoritative repository.
		examWriter = new SqliteExamWriter(database);

		// Destructive Exam-asset operations share the same lifecycle-aware persistence
		// boundary as the rest of Exam/Assets.
		examAssetDeletionService = new SqliteExamAssetDeletionService(database, examWriter);
		SqliteAnswerWriter answerWriter = new SqliteAnswerWriter(database, examWriter);

		// The embedded Dashboard reuses the same authoritative repositories as capture
		// and Exam / Assets rather than constructing a parallel corpus model.
		corpusDashboardAuditService = new ExamCorpusAuditService(examWriter, answerWriter, questionRepository,
				createExamPdfStore(config));
		bookletApplicabilityReviewRepository = new SqliteBookletApplicabilityReviewRepository(database);
		bookletApplicabilityReviewService = new BookletApplicabilityReviewService(corpusDashboardAuditService,
				bookletApplicabilityReviewRepository);
		examLifecycleService = new ExamLifecycleService(examWriter, corpusDashboardAuditService,
				bookletApplicabilityReviewRepository);
		initialiseExamAssetsWorkflow(primaryStage, config, database, answerWriter);
		initialiseCapturePanes(primaryStage, config, database, sourceQuestionRepository, questionCaptureService,
				legacyQuestionSplitService, answerWriter);
	}

	private void initialiseExamAssetsWorkflow(Stage primaryStage, ApplicationConfig config, SqliteDatabase database,
			SqliteAnswerWriter answerWriter) {
		SqliteExamImporter examImporter = new SqliteExamImporter(database, examWriter);

		// Both Question and Answer booklet selection callbacks
		// share this application-session directory history.
		PdfFilePicker bookletPicker = new PdfFilePicker(config.pdfDataRoot());

		// Exam correction owns both filesystem relocation and the atomic Exam /
		// SourceDocument database update.
		// Both the transitional capture metadata pane and the new Exam/Assets workspace
		// use one set of reusable metadata suggestions.
		ExamMetadataOptionsRepository examMetadataOptionsRepository = new ExamMetadataOptionsRepository();
		ExamMetadataCorrectionService examMetadataCorrectionService = new ExamMetadataCorrectionService(
				new ManagedDataLayout(config.dataRoot()), config.pdfDataRoot(), examWriter, answerWriter);
		examMetadataPane = new ExamMetadataPane(primaryStage, new ManagedDataLayout(config.dataRoot()),
				config.pdfDataRoot(), curriculumSelectionModel, examMetadataOptionsRepository, examImporter, examWriter,
				examMetadataCorrectionService, this::allowExamImportConfirmation, this::openExamPdf,
				pdfWorkspace::setSelectionCursorEnabled, this::activateExamBookletSubject);

		// The new main-window Exam/Assets workspace reads the same authoritative
		// repositories as the transitional modal Exam Setup workflow.
		// The new workspace owns Exam editing presentation while the application
		// retains responsibility for correction, PDF-session handling and capture-state
		// refresh.
		// Returning to Capture is no longer coupled to Cancel. The later explicit
		// Use Selected Booklet for Capture action will own that transition.
		// ExamAssetsPane owns presentation while the application owns managed-path
		// resolution and the shared PDF workspace.
		examAssetsPane = new ExamAssetsPane(examWriter, answerWriter, examMetadataOptionsRepository,
				this::correctExamMetadataAndReloadCapture,
				booklet -> deleteQuestionBookletFromExamAssets(booklet, config),
				booklet -> viewQuestionBookletFromExamAssets(booklet, config),
				answerFile -> deleteAnswerFileFromExamAssets(answerFile, config),
				answerFile -> viewAnswerFileFromExamAssets(answerFile, config),

				// Changing Exam or starting either add-booklet workflow invalidates the
				// displayed PDF and any pending document load, without modifying stored
				// Exam or booklet assets.
				pdfWorkspace::clearDocuments, examMetadataPane::getBooklet,
				booklet -> useExamAssetsBookletForCapture(booklet, config),
				this::handleExamAssetsBookletMetadataUpdated,

				// Native file selection remains application-owned rather than being
				// embedded in the Exam/Assets presentation component.
				() -> chooseAnswerBookletSource(primaryStage, bookletPicker),

				// The application imports the chosen PDF into managed storage, hashes
				// it and persists the AnswerFile plus its explanation metadata.
				(exam, sourcePath, name, containsAnswerExplanations) -> importAnswerBookletFromExamAssets(exam,
						sourcePath, name, containsAnswerExplanations, config),

				// Native Question-PDF selection remains application-owned.
				() -> chooseQuestionBookletSource(primaryStage, bookletPicker),

				// The selected pre-persistence source opens immediately in read-only VIEWER
				// mode.
				this::viewPendingQuestionBookletSourceFromExamAssets,

				// Cancelling or completing the pending transaction restores the prior PDF
				// view.
				this::closePendingQuestionBookletSourceFromExamAssets,

				// Save imports, hashes and persists the managed Question booklet,
				// optional Answer link and optional legacy Paper link in one transaction.
				(exam, sourcePath, name, questionFormat, expectedQuestionCount, legacyPaperCode,
						answerFile) -> importQuestionBookletFromExamAssets(exam, sourcePath, name, questionFormat,
								expectedQuestionCount, legacyPaperCode, answerFile, config));
		examAssetsPane.setLegacyImportEnabled(legacyImportEnabled);
		examAssetsPane.setExamDeletionHandler(this::deleteSelectedExam);
		examAssetsPane.setExamDeletionEnabled(examDeletionEnabled);
		examAssetsPane.setLegacyQuestionImportHandler(this::showLegacyQuestionImportFromExamAssets);
		workingSubjectExamAssetsSnapshotLoader = subject -> {
			try {

				// This function is invoked only by the application-owned worker task;
				// the pane method itself performs persistence reads but no JavaFX work.
				return examAssetsPane.loadSubjectSnapshot(subject);
			} catch (SQLException exception) {

				// Function cannot declare SQLException. Preserve it as the cause so the
				// FX-thread failure handler can present the underlying persistence error.
				throw new IllegalStateException("Exam assets could not be loaded.", exception);
			}
		};
	}

	private boolean isCurrentCorpusDashboardRefresh(Subject subject, long subjectGeneration, long dashboardGeneration) {

		// Subject generation rejects work for an obsolete Working Subject.
		// Dashboard generation and progress ownership reject superseded,
		// cancelled or already completed requests for the same Subject.
		return dashboardGeneration == corpusDashboardRefreshGeneration
				&& corpusDashboardRefreshProgress.owns(dashboardGeneration)
				&& isCurrentWorkingSubjectRefresh(subject, subjectGeneration);
	}

	private boolean isCurrentWorkingSubjectRefresh(Subject subject, long generation) {

		// Both generation and Subject identity must still describe the currently
		// accepted application context. Shutdown permanently invalidates it.
		return !corpusDashboardRefreshStopped && generation == workingSubjectRefreshGeneration
				&& Objects.equals(workingSubject, subject);
	}

	private boolean isRegionSelectionAvailable(PdfWorkspacePane.DocumentMode documentMode) {
		if (documentMode == PdfWorkspacePane.DocumentMode.VIEWER) {
			return false;
		}

		// Exam / Assets is not a capture workspace. A previously active
		// managed PDF may still exist, but its presence must not permit
		// region selection during asset management or inspection.
		if (examAssetsPane != null && workspaceModeHost != null
				&& workspaceModeHost.getChildren().contains(examAssetsPane)) {
			return false;
		}
		if (documentMode == PdfWorkspacePane.DocumentMode.ANSWER) {
			return answerCapturePane.canCaptureRegions();
		}

		// An active booklet alone no longer implies that Question capture has begun.
		return examMetadataPane.getBooklet() != null && questionCapturePane.canCaptureRegions();
	}

	private boolean isWorkingSubjectSnapshotExportRestricted() {
		if (workingSubject == null || activeAssignmentContext != null) {
			return true;
		}
		try {
			long subjectId = workingSubject.getId();
			SqliteDatabase database = new SqliteDatabase(applicationConfig.databasePath());
			if (new SqliteImportedSubjectAuthorityRepository(database).isImported(subjectId)) {
				return true;
			}
			return contributorAssignments != null && contributorAssignments.findAll().stream()
					.anyMatch(session -> session.subjectLocalId() == subjectId);
		} catch (SQLException failure) {

			// If authority cannot be established, do not enable the export.
			return true;
		}
	}

	private boolean isWorkPackageImportBusy() {
		return packageImportInProgress || contributorAssignmentInstallationRequest != 0
				|| contributorAssignmentIssuanceRunning || contributionExportRunning || contributorRemovalRunning
				|| (applicationBusyOverlay != null && applicationBusyOverlay.isBusy());
	}

	private void launchReplacementApplication() {
		try {
			applicationRestartService.restart();
		} catch (IOException | RuntimeException exception) {
			showAlert(Alert.AlertType.WARNING, "Restart Unavailable",
					"Exam Question Bank could not restart automatically.", """
							%s

							The application will now close. Start Exam Question Bank manually.
							""".formatted(failureMessage(exception)));
		}
	}

	private String legacyPaperCode(String bookletName) {
		return switch (bookletName) {
		case "MCQ booklet", "MCQ" -> "MCQ";
		case "Paper 1" -> "1";
		case "Paper 2" -> "2";
		default -> throw new IllegalArgumentException("Unsupported legacy booklet requirement: " + bookletName);
		};
	}

	private void loadCorpusDashboardHome(Subject dashboardSubject, long generation, long preferredQuestionId) {
		loadCorpusDashboardHome(dashboardSubject, generation, preferredQuestionId, () -> {

			// Ordinary Dashboard refresh has no additional operation lifecycle to finish.
		});
	}

	private void loadCorpusDashboardHome(Subject dashboardSubject, long generation, long preferredQuestionId,
			Consumer<Throwable> completionHandler) {
		Objects.requireNonNull(completionHandler, "completionHandler");
		if (corpusDashboardRefreshStopped) {
			return;
		}
		if (!isCurrentWorkingSubjectRefresh(dashboardSubject, generation)) {
			completionHandler.accept(new CancellationException("Dashboard refresh was superseded."));
			return;
		}
		if (contributorContextRefreshGeneration != 0L && contributorContextRefreshGeneration == generation) {

			// The assignment transition already owns a refresh which must
			// publish its capture state before Dashboard authority.
			completionHandler.accept(new CancellationException("Assignment refresh already pending."));
			return;
		}
		long dashboardGeneration = beginCorpusDashboardRefresh();
		loadCorpusDashboardHome(dashboardSubject, generation, dashboardGeneration, preferredQuestionId,
				completionHandler);
	}

	private void loadCorpusDashboardHome(Subject dashboardSubject, long generation, long dashboardGeneration,
			long preferredQuestionId, Consumer<Throwable> completionHandler) {
		if (!isCurrentCorpusDashboardRefresh(dashboardSubject, generation, dashboardGeneration)) {
			completeCorpusDashboardRefresh(dashboardSubject, generation, dashboardGeneration, completionHandler,
					new CancellationException("Dashboard refresh was superseded."));
			return;
		}
		try {

			// Removal and operational eligibility belong to the requested
			// persistence snapshot, not the previous Dashboard generation.
			removableContributorAssignmentId = null;
			if (corpusDashboardPane != null) {
				corpusDashboardPane.restrictUntilAuthorityRefresh();
			}
			updateContributorAssignmentActions();
			startCorpusDashboardRefreshTask(dashboardSubject, generation, dashboardGeneration, preferredQuestionId,
					completionHandler);
		} catch (RuntimeException | Error failure) {

			// Includes synchronous preparation and worker-start failures.
			completeCorpusDashboardRefresh(dashboardSubject, generation, dashboardGeneration, completionHandler,
					failure);
		}
	}

	private void loadCorpusDashboardHome(Subject dashboardSubject, long generation, long preferredQuestionId,
			Runnable completionHandler) {
		Objects.requireNonNull(completionHandler, "completionHandler");
		loadCorpusDashboardHome(dashboardSubject, generation, preferredQuestionId, failure -> {
			try {
				if (failure != null && !(failure instanceof CancellationException)) {
					showAlert(Alert.AlertType.ERROR, "Corpus Dashboard", "The Corpus Dashboard could not be refreshed.",
							failureMessage(failure));
				}
			} finally {
				completionHandler.run();
			}
		});
	}

	private void measureExamAssetsPersistence(String operationName, long parentId, ExamAssetsPersistenceAction action)
			throws SQLException {
		try (PerformanceOperation load = performanceRecorder.start(operationName + ".load", parentId)) {
			try {

				// The existing pane operation performs persistence reads and JavaFX
				// presentation synchronously. Probe JDBC only; do not change threading.
				PerformanceSqlScope.measure(performanceRecorder, operationName + ".load", load.id(), () -> {
					action.run();
					return null;
				});
			} catch (SQLException | RuntimeException | Error failure) {
				load.failed();
				throw failure;
			} catch (Exception unexpectedChecked) {
				load.failed();
				throw new IllegalStateException("Unexpected Exam/Assets loading exception", unexpectedChecked);
			}
		}
	}

	private boolean offerQuestionRecaptureAfterSharedContextConversion(Stage primaryStage, Question question,
			Runnable completedHandler) {
		if (question == null) {
			throw new NullPointerException("question");
		}
		if (completedHandler == null) {
			throw new NullPointerException("completedHandler");
		}
		ButtonType recaptureButton = new ButtonType("Recapture complete question", ButtonBar.ButtonData.OK_DONE);
		ButtonType keepButton = new ButtonType("Keep converted regions", ButtonBar.ButtonData.CANCEL_CLOSE);
		Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
		alert.initOwner(primaryStage);
		alert.setTitle("Question Shared Context Converted");
		alert.setHeaderText("The captured shared context has been converted to ordinary question regions.");
		alert.setContentText(
				"""
						The converted material has already been saved safely.

						You can now recapture the complete question as one or more replacement regions, or keep the converted regions as they are.
						""");
		alert.getButtonTypes().setAll(recaptureButton, keepButton);
		ButtonType decision = alert.showAndWait().orElse(keepButton);
		if (decision != recaptureButton) {
			completedHandler.run();
			return false;
		}
		boolean recaptureStarted = questionCapturePane.recaptureQuestion(question, () -> {

			// Recapture explicitly opened the source Exam PDF. Once the recapture is
			// saved or cancelled, that temporary document must no longer remain active.
			pdfWorkspace.closeExamPdf();
			completedHandler.run();
		});
		if (!recaptureStarted) {
			completedHandler.run();
			return false;
		}

		// The caller decides which workspace owns the successful recapture. This method
		// is shared by Search and non-Search correction workflows.
		return true;
	}

	private void offerQuestionRecaptureAfterSharedContextConversion(Stage primaryStage,
			QuestionSearchDialog searchDialog, Question question, CurriculumRepository curriculumRepository,
			LegacyQuestionMetadataService metadataService) {
		Runnable resumeSearch = () -> resumeSearchAfterEdit(primaryStage, searchDialog, question.getId(),
				curriculumRepository, metadataService);
		boolean recaptureStarted = offerQuestionRecaptureAfterSharedContextConversion(primaryStage, question,
				resumeSearch);
		if (recaptureStarted) {

			// Search owns this particular recapture, so it also owns the transition from
			// the modal Search dialog into the prepared Question workspace.
			showSearchQuestionCaptureWorkspace(question);
		}
	}

	private void openAnswerPdf(SelectedPdf selectedPdf) {
		pdfWorkspace.openAnswerPdf(selectedPdf.path());
		if (curriculumSelectorPane != null) {

			// Classification belongs to Question construction. Once an Answer document is
			// authoritative, changing classification would be unrelated to the work being
			// performed.
			curriculumSelectorPane.setClassificationControlsDisabled(true);
		}
	}

	private void openCurriculumAuthoringWindow(Stage primaryStage, ApplicationConfig config, SqliteDatabase database,
			CurriculumAuthoringSession session) {

		// Windows are the registry: hiding/closing releases access automatically,
		// while a cancelled close retains it. Include FINAL views that can reopen.
		for (Window window : List.copyOf(Window.getWindows())) {
			if (window instanceof Stage existing && existing.getOwner() == primaryStage && existing.getScene() != null
					&& existing.getScene().getRoot() instanceof CurriculumAuthoringPane pane
					&& pane.isForSyllabus(session.syllabusVersion().getId())) {
				existing.toFront();
				Alert alert = new Alert(Alert.AlertType.INFORMATION);
				alert.initOwner(existing);
				alert.setTitle("Curriculum Authoring");
				alert.setHeaderText("This curriculum is already open for editing.");
				alert.setContentText("Use the existing authoring window, or close it before opening another.");
				alert.showAndWait();
				return;
			}
		}
		SqliteCurriculumAuthoringWriter authoringWriter = new SqliteCurriculumAuthoringWriter(database);
		CurriculumSourcePdfService sourcePdfService = new CurriculumSourcePdfService(
				new CurriculumSourcePdfStore(new ManagedDataLayout(config.dataRoot()), config.curriculumDataRoot()),
				new SqliteCurriculumSourcePdfRepository(database));
		CurriculumLifecycleService lifecycleService = new CurriculumLifecycleService(authoringWriter,
				new SqliteCurriculumLifecycleRepository(database), Clock.systemUTC());
		SyllabusVersion syllabusVersion = session.syllabusVersion();
		Stage authoringStage = new Stage();
		authoringStage.initOwner(primaryStage);
		authoringStage.setTitle(
				"Curriculum Authoring — " + syllabusVersion.getSubject().getName() + " " + syllabusVersion.getName());
		CurriculumAuthoringPane authoringPane = new CurriculumAuthoringPane(authoringStage, config.curriculumDataRoot(),
				session, authoringWriter, sourcePdfService, lifecycleService);
		authoringStage.setScene(new Scene(authoringPane, AUTHORING_WINDOW_WIDTH, AUTHORING_WINDOW_HEIGHT));
		authoringStage.setOnCloseRequest(event -> {
			if (!confirmCurriculumAuthoringClose(authoringStage, authoringPane)) {
				event.consume();
			}
		});
		authoringStage.setOnHidden(_ -> {
			try {
				authoringPane.close();
			} catch (Exception e) {
				showAlert(Alert.AlertType.WARNING, "Curriculum Authoring",
						"The curriculum authoring workspace could not be closed cleanly.", e.getMessage());
			} finally {
				var classificationToRestore = curriculumSelectorPane.selectedClassificationProperty().get();
				Subject subjectToRefresh = workingSubject;
				if (subjectToRefresh != null) {

					// Rebuild curriculum, capture queues, Exam/Assets and Dashboard reporting from
					// authoritative persistence without performing a second synchronous curriculum
					// read on the JavaFX thread.
					startWorkingSubjectRefresh(subjectToRefresh);
					if (classificationToRestore != null
							&& classificationToRestore.getSyllabusVersion().getSubject().equals(subjectToRefresh)) {

						// startWorkingSubjectRefresh has already cleared the old hierarchy. Asking
						// for the previous persistent classification now records it as deferred;
						// applySubjectSnapshot will resolve the same IDs against the freshly loaded
						// curriculum, including any edited names.
						curriculumSelectorPane.selectClassificationPath(classificationToRestore);
					}
				}
			}
		});
		authoringStage.show();
	}

	private void openExamPdf(SelectedPdf selectedPdf) {
		pdfWorkspace.openExamPdf(selectedPdf.path());
		if (curriculumSelectorPane != null) {

			// Question capture owns Classification, so returning to an Exam source makes
			// those controls available again.
			curriculumSelectorPane.setClassificationControlsDisabled(false);
		}
		questionCapturePane.clearForNewPdf();
	}

	private Function<Subject, ContributorCorpusScope> outputScopeLookup(ApplicationConfig config) {
		long generation = protectedOperationGeneration;
		ContributorCorpusScopeResolver resolver = new ContributorCorpusScopeResolver(
				new SqliteDatabase(config.databasePath()));
		return subject -> {
			if (generation != protectedOperationGeneration) {
				throw new IllegalStateException("Workspace context changed. Reopen the output operation.");
			}
			return resolver.requireOutput(subject);
		};
	}

	private Node preferredCaptureSaveScope(Scene scene) {
		boolean questionVisible = questionCapturePane != null && questionCapturePane.getScene() == scene
				&& questionCapturePane.isVisible();
		boolean answerVisible = answerCapturePane != null && answerCapturePane.getScene() == scene
				&& answerCapturePane.isVisible();
		if (!questionVisible && !answerVisible) {
			return null;
		}

		// Honour an explicitly focused capture context even if its
		// current Save action is unavailable.
		for (Node current = scene.getFocusOwner(); current != null; current = current.getParent()) {
			if (questionVisible && current == questionCapturePane) {
				return questionCapturePane;
			}
			if (answerVisible && current == answerCapturePane) {
				return answerCapturePane;
			}
		}
		if (questionVisible && !answerVisible) {
			return questionCapturePane;
		}
		if (answerVisible && !questionVisible) {
			return answerCapturePane;
		}

		// PDF navigation and region capture occur outside the capture
		// controls, so use the displayed document as the fallback.
		return switch (pdfWorkspace.getDisplayedDocument()) {
		case EXAM -> questionCapturePane;
		case ANSWER -> answerCapturePane;
		case VIEWER -> pdfWorkspace;
		};
	}

	private void presentCoordinatorContributionReview(Stage primaryStage, ApplicationConfig config, Path archive,
			ContributionReviewData data) {
		long openingGeneration = protectedOperationGeneration;
		MasterContributionReviewDialog dialog = new MasterContributionReviewDialog(primaryStage, data.plan(),
				data.baseline(), data.proposals(), data.assignment().examPortableId(),
				data.assignment().contributorName());
		ButtonType result = dialog.showAndWait().orElse(ButtonType.CANCEL);
		if (result != MasterContributionReviewDialog.MERGE || openingGeneration != protectedOperationGeneration) {
			packageImportInProgress = false;

			// Cancelling review does not close the assignment. Resolve
			// fresh eligibility so the same archive can be imported again.
			updateProtectedOperationActions();
			return;
		}
		Path backupDirectory = config.dataRoot().resolve("backups").resolve("pre-import").toAbsolutePath().normalize();

		// The Merge Contribution action is the coordinator's
		// explicit approval of the complete return.
		startCoordinatorContributionApplication(primaryStage, config, archive, data.receipt().received().packageId(),
				backupDirectory);
	}

	private Stage primaryStage() {
		Window window = primaryWindow();
		if (window instanceof Stage stage) {
			return stage;
		}

		// The desktop composition is always hosted by the JavaFX primary Stage.
		throw new IllegalStateException("Primary application window is not a Stage");
	}

	private Window primaryWindow() {
		if (rootLayout == null || rootLayout.getScene() == null || rootLayout.getScene().getWindow() == null) {
			throw new IllegalStateException("Primary application window is not available");
		}

		// Dashboard home may be visible while the reusable PDF split workspace is
		// detached, so window ownership must come from the permanent application root.
		return rootLayout.getScene().getWindow();
	}

	private void publishDashboardAnswerCapture(Question question, Runnable returnHandler, long request,
			PerformanceOperation operation, DashboardAnswerCaptureSnapshot snapshot) {
		if (!applicationBusyOverlay.owns(request) || corpusDashboardCaptureReturnHandler != returnHandler) {
			operation.failed();
			operation.close();
			return;
		}

		// Document timing remains active until the asynchronous PDF
		// loader has published the first usable page.
		PerformanceOperation documentOperation = performanceRecorder.start("dashboard.answer-capture.document",
				operation.id());
		try {
			boolean accepted = answerCapturePane.capturePreparedDashboardAnswer(question, snapshot.questions(),
					snapshot.answerFile(),
					() -> applicationBusyOverlay.owns(request) && corpusDashboardCaptureReturnHandler == returnHandler,
					failure -> {
						if (failure != null) {
							documentOperation.failed();
						} else {
							documentOperation.resultCount(1);
						}
						documentOperation.close();
						if (!applicationBusyOverlay.owns(request)
								|| corpusDashboardCaptureReturnHandler != returnHandler) {
							operation.failed();
							operation.close();
							return;
						}
						if (failure != null) {
							operation.failed();
							operation.close();
							failDashboardAnswerCapture(returnHandler, request, failure);
							return;
						}
						operation.resultCount(1);
						operation.close();
						applicationBusyOverlay.finish(request);
					});
			if (!accepted) {
				documentOperation.failed();
				documentOperation.close();
				operation.failed();
				operation.close();
				failDashboardAnswerCapture(returnHandler, request,
						new IllegalStateException("The selected Question is no longer awaiting an Answer."));
			}
		} catch (RuntimeException | Error failure) {
			documentOperation.failed();
			documentOperation.close();
			operation.failed();
			operation.close();
			failDashboardAnswerCapture(returnHandler, request, failure);
		}
	}

	private void recheckPendingLegacyQuestionImport(Stage primaryStage, ApplicationConfig config) {
		PendingLegacyQuestionImport pending = pendingLegacyQuestionImport;
		if (pending == null) {

			// A stale button cannot restart a cancelled import.
			return;
		}

		// Paper assignments are now persisted. Recheck reads the
		// authoritative booklets, not transient UI selections.
		continueLegacyQuestionImport(primaryStage, config, pending, true);
	}

	private void recoverAssignmentContributionExportFailure(ApplicationConfig config, UUID assignmentId,
			Path destination, Throwable exportFailure) {
		Task<ContributionExportOutcomeInspector.Outcome> recovery = new ApplicationBackgroundTask<>(() -> {
			try {
				ManagedAssetPublicationRecovery.recoverPending(config);
			} catch (IOException | SQLException | RuntimeException recoveryFailure) {

				// A failed recovery is itself durable-state evidence. Preserve it for the
				// diagnostic message, then classify the state that remains.
				exportFailure.addSuppressed(recoveryFailure);
			}
			return new ContributionExportOutcomeInspector(new SqliteDatabase(config.databasePath()),
					new ManagedDataLayout(config.dataRoot())).inspect(assignmentId, destination);
		});
		recovery.setOnSucceeded(
				_ -> showAssignmentContributionExportOutcome(recovery.getValue(), destination, exportFailure));
		recovery.setOnFailed(_ -> {
			exportFailure.addSuppressed(recovery.getException());
			refreshAfterContributorAssignmentClosed(refreshFailure -> {
				contributionExportRunning = false;
				updateContributorAssignmentActions();
				String refreshDetail = refreshFailure == null || refreshFailure instanceof CancellationException ? ""
						: "\n\nDashboard refresh also failed:\n" + failureMessage(refreshFailure);
				showAlert(Alert.AlertType.ERROR, "Contribution Export Status Unavailable",
						"The export outcome could not be confirmed.",
						failureMessage(exportFailure) + refreshDetail + "\n\nSelected destination:\n" + destination
								+ "\n\nDo not export this assignment again until application recovery "
								+ "has confirmed the durable outcome.");
			});
		});
		Thread worker = new Thread(recovery, "examwork-assignment-contribution-recovery");
		worker.setDaemon(true);
		worker.start();
	}

	private void refreshActiveExamContext() {

		// Generic and Dashboard capture permit structural navigation. Search-owned
		// editing overrides this immediately with read-only task context.
		changeExamAssetsButton.setVisible(true);
		changeExamAssetsButton.setManaged(true);
		changeExamAssetsButton.setDisable(workingSubject == null || activeAssignmentContext != null);
		ExamBooklet booklet = examMetadataPane == null ? null : examMetadataPane.getBooklet();
		setActiveExamBookletContext(booklet);
	}

	private void refreshAfterContributorAssignmentClosed(Consumer<Throwable> completionHandler) {
		ContributorAssignmentDashboardContextResolver.Context next = null;
		Throwable selectionFailure = null;
		try {
			next = selectRemainingContributorAssignment();
		} catch (SQLException | RuntimeException failure) {
			selectionFailure = failure;
		}
		Throwable activationFailure = selectionFailure;

		// A closed assignment cannot be restored as an editable context,
		// even if selecting its replacement encounters a failure.
		refreshContributorAssignmentContext(next, false, refreshFailure -> {
			if (activationFailure != null) {
				if (refreshFailure != null) {
					activationFailure.addSuppressed(refreshFailure);
				}
				completionHandler.accept(activationFailure);
			} else {
				completionHandler.accept(refreshFailure);
			}
		});
	}

	private void refreshAfterExchangeImport(boolean showHome, Consumer<Throwable> completionHandler) {
		if (showHome) {
			showCorpusDashboardHome();
		}
		Subject subject = workingSubject;
		if (subject == null) {
			showCorpusDashboardNoSubject();
			completionHandler.accept(null);
			return;
		}
		loadCorpusDashboardHome(subject, workingSubjectRefreshGeneration, -1L, completionHandler);
	}

	private void refreshAndShowCorpusDashboardHome() {

		// Returning from a specialised workflow exposes the home immediately, then
		// replaces its data from authoritative persistence asynchronously.
		showCorpusDashboardHome();
		refreshCorpusDashboardHome(-1L);
	}

	private void refreshContributorAssignmentContext(ContributorAssignmentDashboardContextResolver.Context context,
			boolean refreshSubjects, Consumer<Throwable> completionHandler) {
		Objects.requireNonNull(completionHandler, "completionHandler");
		if (corpusDashboardRefreshStopped) {
			return;
		}
		Subject subject = context == null ? workingSubject : context.subject();
		long generation = ++workingSubjectRefreshGeneration;
		contributorContextRefreshGeneration = generation;
		removableContributorAssignmentId = null;
		activeAssignmentContext = context;
		protectedOperationGeneration++;

		// Assignment refresh includes preliminary capture-state publication.
		// Reserve Dashboard progress ownership before that work begins.
		long dashboardGeneration = subject == null ? 0L : beginCorpusDashboardRefresh();
		Consumer<Throwable> finish = failure -> {
			Throwable effectiveFailure = failure;
			try {
				if (corpusDashboardRefreshStopped) {
					return;
				}
				if (generation != workingSubjectRefreshGeneration) {
					effectiveFailure = new CancellationException("Assignment refresh was superseded.");
				} else {
					contributorContextRefreshGeneration = 0L;
					boolean dashboardContextCurrent = dashboardGeneration == 0L
							|| dashboardGeneration == corpusDashboardRefreshGeneration;
					if (dashboardContextCurrent && failure != null) {
						restrictFailedCorpusDashboardRefresh(failure);
						if (corpusDashboardPane != null) {
							corpusDashboardPane.setDisable(true);
						}
					}
					updateContributorAssignmentActions();
				}
			} finally {
				finishCorpusDashboardRefresh(dashboardGeneration);
			}
			completionHandler.accept(effectiveFailure);
		};
		try {
			boolean previousRestoring = restoringWorkingSubject;
			boolean previousSelectionChange = assignmentSelectionInProgress;
			restoringWorkingSubject = true;
			assignmentSelectionInProgress = true;
			try {

				// Prevent a preparation failure from leaving the previous
				// assignment's controls operational.
				if (corpusDashboardPane != null) {
					corpusDashboardPane.setDisable(true);
					corpusDashboardPane.restrictUntilAuthorityRefresh();
				}
				clearCorpusDashboardCaptureReturn();
				examAssetsPane.clearCorpusDashboardReturnHandler();

				// An assignment transition invalidates capture context
				// even when both assignments belong to the same Subject.
				clearPdfWorkspaceForSubjectChange(null);
				examMetadataPane.invalidateForSubjectChange(null);
				answerCapturePane.setContributorBaselineAnswerIds(Set.of());
				if (refreshSubjects) {
					curriculumSelectorPane.refreshSubjects();
				}
				curriculumSelectorPane.selectSubject(subject);
				workingSubject = subject;
				examMetadataPane.invalidateForSubjectChange(subject);
				resetLegacyQuestionImportState();
				if (subject == null) {
					showCorpusDashboardNoSubject();
				} else if (corpusDashboardPane != null && Objects.equals(corpusDashboardSubject, subject)) {

					// Reuse the existing layout. Immediately remove the
					// previous assignment's operational selection.
					corpusDashboardPane.beginContributorAssignmentRefresh(
							context == null ? null : Long.valueOf(context.session().examLocalId()));
				} else {

					// A genuinely different Subject requires a new
					// Subject-bound Dashboard instance.
					showCorpusDashboardLoading(subject);
				}
				showCorpusDashboardHome();
				refreshActiveExamContext();
				refreshContributorAssignmentToolbar();
			} finally {
				restoringWorkingSubject = previousRestoring;
				assignmentSelectionInProgress = previousSelectionChange;
			}

			// Both capture queues and curriculum must finish publishing
			// before the Dashboard enables operational actions.
			startWorkingSubjectCaptureRefresh(subject, generation, failure -> {
				if (failure != null) {
					finish.accept(failure);
					return;
				}
				if (!isCurrentWorkingSubjectRefresh(subject, generation)) {
					finish.accept(new CancellationException("Assignment refresh was superseded."));
					return;
				}
				if (subject == null) {
					finish.accept(null);
					return;
				}

				// Retain the original progress generation across both stages.
				// Navigation or supersession may already have invalidated it.
				loadCorpusDashboardHome(subject, generation, dashboardGeneration, -1L, finish);
			});
		} catch (RuntimeException | Error failure) {
			finish.accept(failure);
		}
	}

	private void refreshContributorAssignmentToolbar() {
		boolean previousSelectionChange = assignmentSelectionInProgress;
		assignmentSelectionInProgress = true;
		try {
			SqliteDatabase database = new SqliteDatabase(applicationConfig.databasePath());
			Set<UUID> activeIds = Set
					.copyOf(new SqliteContributorAssignmentVisibilityRepository(database).findActiveAssignmentIds());
			List<SqliteContributorAssignmentSessionRepository.Session> installed = contributorAssignments.findAll()
					.stream().filter(session -> activeIds.contains(session.assignmentId())).toList();

			// Resolve authoritative descriptions before publishing
			// the selector items so cell rendering is persistence-free.
			assignmentDisplayLabels = buildAssignmentDisplayLabels(database, installed);
			assignmentSelector.getItems().setAll(installed);
			if (activeAssignmentContext == null) {
				assignmentSelector.getSelectionModel().clearSelection();
			} else {
				UUID activeId = activeAssignmentContext.session().assignmentId();
				var selected = installed.stream().filter(session -> session.assignmentId().equals(activeId))
						.findFirst();
				if (selected.isPresent()) {
					assignmentSelector.getSelectionModel().select(selected.orElseThrow());
				} else {
					assignmentSelector.getSelectionModel().clearSelection();
				}
			}
			boolean available = !installed.isEmpty();
			assignmentToolbar.setVisible(available);
			assignmentToolbar.setManaged(available);
			updateContributorAssignmentActions();
		} catch (SQLException failure) {
			throw new IllegalStateException("Could not load available contributor assignments", failure);
		} finally {
			assignmentSelectionInProgress = previousSelectionChange;
		}
	}

	private void refreshCorpusDashboardHome(long preferredQuestionId) {
		Subject dashboardSubject = workingSubject;
		if (dashboardSubject == null) {
			showCorpusDashboardNoSubject();
			return;
		}

		// Reuse the current accepted Subject generation. If Subject changes while this
		// task is running, its result is discarded.
		loadCorpusDashboardHome(dashboardSubject, workingSubjectRefreshGeneration, preferredQuestionId);
	}

	private void refreshExamAssetsAfterAssetDeletion(Exam exam, Long preferredBookletId) {
		if (workingSubject == null || workingSubject.getId() != exam.getSubject().getId()) {
			return;
		}
		try {

			// Reconstruct the complete Exam/Assets presentation from persistence instead
			// of manually removing one JavaFX row and risking stale assignments/counts.
			examAssetsPane.showForCorrection(workingSubject, exam.getId(), preferredBookletId);
		} catch (SQLException | IllegalArgumentException | IllegalStateException exception) {

			// Deletion has already committed. Distinguish a refresh failure from a failed
			// destructive operation.
			showAlert(Alert.AlertType.ERROR, "Exam / Assets",
					"The asset was deleted, but Exam / Assets could not be refreshed.", failureMessage(exception));
		}
	}

	private void removeContributorAssignment() {
		var selected = assignmentSelector.getValue();
		if (selected == null || contributorRemovalRunning || contributionExportRunning
				|| applicationBusyOverlay.isBusy()
				|| !Objects.equals(selected.assignmentId(), removableContributorAssignmentId)
				|| !allowWorkingSubjectChange()) {
			return;
		}
		Alert confirmation = new Alert(Alert.AlertType.CONFIRMATION);
		confirmation.initOwner(primaryStage());
		confirmation.setTitle("Remove Work Package");
		confirmation.setHeaderText("Remove this unchanged assignment?");
		confirmation.setContentText("Contributor: " + selected.contributorName() + "\nAssignment: "
				+ selected.assignmentId() + "\n\nOnly assignments with no saved work " + "can be removed."
				+ "\nThe original installed data is retained " + "for safe reimport.");
		ButtonType removeButton = new ButtonType("Remove Unchanged", ButtonBar.ButtonData.OK_DONE);
		confirmation.getButtonTypes().setAll(removeButton, ButtonType.CANCEL);
		if (confirmation.showAndWait().orElse(ButtonType.CANCEL) != removeButton) {
			return;
		}
		contributorRemovalRunning = true;
		updateContributorAssignmentActions();
		UUID assignmentId = selected.assignmentId();
		Task<Void> task = new ApplicationBackgroundTask<>(() -> {

			// The service independently validates current saved work.
			// Cached UI eligibility is never sufficient authorisation.
			new ContributorAssignmentRemovalService(new SqliteDatabase(applicationConfig.databasePath()))
					.removeUnchanged(assignmentId);
			return null;
		});
		task.setOnSucceeded(_ -> refreshAfterContributorAssignmentClosed(failure -> {
			contributorRemovalRunning = false;
			updateContributorAssignmentActions();
			if (failure != null && !(failure instanceof CancellationException)) {
				showAlert(Alert.AlertType.ERROR, "Work Package Removed",
						"The assignment was removed but the " + "Dashboard could not refresh.",
						failureMessage(failure));
				return;
			}
			showAlert(Alert.AlertType.INFORMATION, "Work Package Removed",
					"The unchanged assignment was removed " + "from the active list.",
					"The original work package may be imported again.");
		}));
		task.setOnFailed(_ -> {
			contributorRemovalRunning = false;
			removableContributorAssignmentId = null;
			updateContributorAssignmentActions();
			refreshCorpusDashboardHome(-1L);
			showAlert(Alert.AlertType.WARNING, "Work Package Not Removed", "The assignment cannot be removed.",
					failureMessage(task.getException()) + "\n\nIf work has been captured, export its "
							+ "contribution and send it to the coordinator.");
		});
		Thread worker = new Thread(task, "examwork-remove-unchanged-assignment");
		worker.setDaemon(true);
		worker.start();
	}

	private void removePrimaryStageFocusListener() {
		if (primaryStageFocusRegistration != null) {
			primaryStageFocusRegistration.close();
			primaryStageFocusRegistration = null;
		}
	}

	@SuppressWarnings("unused")
	private void replaceActiveAnswerPdf(Stage primaryStage, ApplicationConfig config) {
		if (!allowAnswerPdfReplacement()) {
			return;
		}
		ExamBooklet activeBooklet = examMetadataPane.getBooklet();
		if (activeBooklet == null) {
			showAlert(Alert.AlertType.WARNING, "Replace Answer PDF", "No Exam booklet is active.",
					"Open the Exam booklet whose Answer PDF you want to correct.");
			return;
		}
		SqliteDatabase database = new SqliteDatabase(config.databasePath());
		SqliteExamWriter examWriter = new SqliteExamWriter(database);
		SqliteAnswerWriter answerWriter = new SqliteAnswerWriter(database, examWriter);
		try {
			if (answerWriter.findAnswerFile(activeBooklet) == null) {
				showAlert(Alert.AlertType.WARNING, "Replace Answer PDF", "No Answer PDF is assigned to this booklet.",
						"Assign an Answer PDF through Answer capture before using the replacement workflow.");
				return;
			}
		} catch (SQLException exception) {
			showAlert(Alert.AlertType.ERROR, "Replace Answer PDF", "The assigned Answer PDF could not be read.",
					exception.getMessage());
			return;
		}
		PdfFilePicker picker = new PdfFilePicker(config.pdfDataRoot());
		Path replacementPath = picker.chooseAnyPdf(primaryStage, "Choose replacement Answer PDF");
		if (replacementPath == null) {
			return;
		}

		// Keep native file selection out of the destructive method so workflow tests
		// can
		// exercise the real confirmation and persistence path deterministically.
		replaceActiveAnswerPdf(primaryStage, config, replacementPath);
	}

	private void replaceActiveAnswerPdf(Stage primaryStage, ApplicationConfig config, Path replacementPath) {
		if (replacementPath == null) {
			throw new NullPointerException("replacementPath");
		}
		if (!allowAnswerPdfReplacement()) {
			return;
		}
		ExamBooklet activeBooklet = examMetadataPane.getBooklet();
		if (activeBooklet == null) {
			showAlert(Alert.AlertType.WARNING, "Replace Answer PDF", "No Exam booklet is active.",
					"Open the Exam booklet whose Answer PDF you want to correct.");
			return;
		}
		AnswerPdfReplacementService replacementService = new AnswerPdfReplacementService(
				new SqliteDatabase(config.databasePath()), new ManagedDataLayout(config.dataRoot()),
				config.pdfDataRoot());
		try {
			AnswerFileReassignmentService.Impact impact = replacementService.assess(activeBooklet);
			if (!confirmAnswerPdfReplacement(primaryStage, activeBooklet, impact)) {
				return;
			}

			// Release any PDFBox handle on the old marking guide before changing the active
			// AnswerFile. The old managed file itself remains intact.
			pdfWorkspace.closeAnswerPdf();
			AnswerPdfReplacementService.Result result = replacementService.replace(activeBooklet, replacementPath);

			// Region-only written Answers may now be absent again. Rebuild from persistence
			// rather than retaining the pane's local "answered" suppression cache.
			answerCapturePane.refreshAfterAnswerFileCorrection();
			if (!result.changed()) {
				showAlert(Alert.AlertType.INFORMATION, "Answer PDF Replaced", "The selected PDF is already current.",
						"The selected file has the same content as the assigned Answer PDF. No Answer regions were invalidated.");
				return;
			}
			showAlert(Alert.AlertType.INFORMATION, "Answer PDF Replaced", "The Answer PDF assignment was corrected.",
					"""
							Invalidated Answer regions: %d
							Affected Questions: %d
							Answers retaining independent text: %d
							Region-only Answers returned to capture: %d

							Independent MCQ answer letters and other textual Answer content were preserved.
							""".formatted(result.impact().answerRegionCount(), result.impact().affectedQuestionCount(),
							result.impact().preservedTextAnswerCount(), result.impact().regionOnlyAnswerCount()));
		} catch (IOException | SQLException | RuntimeException exception) {
			String message = exception.getMessage();
			if (message == null || message.isBlank()) {
				message = exception.getClass().getSimpleName();
			}
			showAlert(Alert.AlertType.ERROR, "Replace Answer PDF", "The Answer PDF could not be replaced.", message);
		}
	}

	@SuppressWarnings("unused")
	private void replaceActiveQuestionPdf(Stage primaryStage, ApplicationConfig config) {
		if (!allowQuestionPdfReplacement()) {
			return;
		}
		ExamBooklet activeBooklet = examMetadataPane.getBooklet();
		if (activeBooklet == null) {
			showAlert(Alert.AlertType.WARNING, "Replace Question PDF", "No Exam booklet is active.",
					"Open the Exam booklet whose Question PDF you want to replace.");
			return;
		}
		PdfFilePicker picker = new PdfFilePicker(config.pdfDataRoot());
		Path replacementPath = picker.chooseAnyPdf(primaryStage, "Choose replacement Question PDF");
		if (replacementPath == null) {
			return;
		}

		// File selection and actual replacement are separated so workflow tests can
		// exercise the destructive operation without automating the native file
		// chooser.
		replaceActiveQuestionPdf(primaryStage, config, replacementPath);
	}

	private void replaceActiveQuestionPdf(Stage primaryStage, ApplicationConfig config, Path replacementPath) {
		if (replacementPath == null) {
			throw new NullPointerException("replacementPath");
		}
		if (!allowQuestionPdfReplacement()) {
			return;
		}
		ExamBooklet activeBooklet = examMetadataPane.getBooklet();
		if (activeBooklet == null) {
			showAlert(Alert.AlertType.WARNING, "Replace Question PDF", "No Exam booklet is active.",
					"Open the Exam booklet whose Question PDF you want to replace.");
			return;
		}
		QuestionBookletPdfReplacementService replacementService = new QuestionBookletPdfReplacementService(
				new SqliteDatabase(config.databasePath()), new ManagedDataLayout(config.dataRoot()),
				config.pdfDataRoot());
		try {
			QuestionBookletPdfReplacementService.Impact impact = replacementService.assess(activeBooklet);
			if (!confirmQuestionPdfReplacement(primaryStage, activeBooklet, impact)) {
				return;
			}

			// PDFBox may hold the managed booklet open on Windows. Close the current Exam
			// session only after the user has confirmed the destructive operation.
			pdfWorkspace.closeExamPdf();
			QuestionBookletPdfReplacementService.Result result;
			try {
				result = replacementService.replace(activeBooklet, replacementPath);
			} catch (IOException | SQLException | RuntimeException exception) {

				// The service restores old managed bytes when necessary. Reopen that
				// authoritative source so a failed replacement does not strand the workspace.
				try {
					examMetadataPane.reopenActiveExamPdf();
				} catch (RuntimeException reopenFailure) {
					exception.addSuppressed(reopenFailure);
				}
				throw exception;
			}
			Path managedPath = createExamPdfStore(config)
					.resolve(result.booklet().getSourceDocument().getRelativePath());

			// Refresh the in-memory booklet before reopening the managed source so the
			// workspace and persistence expose the same SHA-256 identity.
			examMetadataPane.activateExistingBooklet(result.booklet(), managedPath);
			examMetadataPane.reopenActiveExamPdf();

			// Replacement may have removed PDF-backed Question and Shared Context
			// capture. Rebuild both work queues from the committed database state.
			questionCapturePane.refreshImportedQuestions();
			answerCapturePane.refreshQuestions();
			if (!result.contentChanged()) {
				showAlert(Alert.AlertType.INFORMATION, "Question PDF Replaced", "The selected PDF is already current.",
						"The selected file has the same content as the managed Question PDF. No Question or Shared Context capture was invalidated.");
				return;
			}
			showAlert(Alert.AlertType.INFORMATION, "Question PDF Replaced", "The Question PDF was replaced.", """
					Invalidated Question PDF regions: %d
					Invalidated Shared Contexts: %d
					Affected Questions: %d
					Preserved stored image parts: %d

					Question metadata, marks, classifications, response types and Answers were preserved.
					""".formatted(result.impact().pdfRegionCount(), result.impact().sharedContextCount(),
					result.impact().affectedQuestionCount(), result.impact().preservedImageCount()));
		} catch (IOException | SQLException | RuntimeException exception) {
			String message = exception.getMessage();
			if (message == null || message.isBlank()) {
				message = exception.getClass().getSimpleName();
			}
			showAlert(Alert.AlertType.ERROR, "Replace Question PDF", "The Question PDF could not be replaced.",
					message);
		}
	}

	private void requestApplicationExit(Stage primaryStage) {
		requestApplicationShutdown(primaryStage, applicationExitAction);
	}

	private void requestApplicationShutdown(Stage primaryStage, Runnable readyAction) {
		Objects.requireNonNull(readyAction, "readyAction");
		if (blockWhileCaptureSaveInProgress("closing the application")) {
			return;
		}

		// Authoring windows own independent drafts. Resolve them before backup or
		// resource shutdown, which must include any curriculum saved by this prompt.
		for (Window window : List.copyOf(Window.getWindows())) {
			if (window instanceof Stage stage && stage.getOwner() == primaryStage && stage.getScene() != null
					&& stage.getScene().getRoot() instanceof CurriculumAuthoringPane pane
					&& !confirmCurriculumAuthoringClose(stage, pane)) {
				return;
			}
		}
		while (true) {
			ShutdownResult result = shutdownCoordinator.prepareForExit();
			if (result.status() == ShutdownStatus.READY_TO_EXIT_WITH_RETENTION_WARNING) {
				stopCorpusDashboardRefreshes();
				showRetentionWarning(primaryStage, result.failure());
				readyAction.run();
				return;
			}
			if (result.exitAllowed()) {
				stopCorpusDashboardRefreshes();
				readyAction.run();
				return;
			}
			if (result.status() == ShutdownStatus.RESOURCE_CLOSE_FAILED) {
				showResourceCloseFailure(result.failure());
				return;
			}
			BackupFailureDecision decision = showAutomaticBackupFailure(primaryStage, result.failure());
			if (decision == BackupFailureDecision.CANCEL_EXIT) {
				return;
			}
			if (decision == BackupFailureDecision.EXIT_WITHOUT_BACKUP) {
				completeExitWithoutBackup(readyAction);
				return;
			}

			// RETRY deliberately loops through prepareForExit().
		}
	}

	private String requireNewManagedPdfContent(Path sourcePath, SqliteExamWriter writer, String assetDescription)
			throws IOException, SQLException {
		if (sourcePath == null) {
			throw new NullPointerException("sourcePath");
		}
		if (writer == null) {
			throw new NullPointerException("writer");
		}
		if (assetDescription == null || assetDescription.isBlank()) {
			throw new IllegalArgumentException("assetDescription must not be blank");
		}
		String contentSha256 = new SourceDocumentHashService().sha256(sourcePath);
		List<SourceDocument> matches = writer.findSourceDocumentsByHash(contentSha256);
		if (matches.isEmpty()) {

			// No persisted managed source currently owns these bytes, so normal intake may
			// proceed.
			return contentSha256;
		}
		String knownPaths = matches.stream().map(SourceDocument::getRelativePath).collect(Collectors.joining(", "));
		if (matches.size() == 1) {

			// Add means creation of another structural asset. Byte-identical managed
			// content must be surfaced rather than silently duplicated or reinterpreted.
			throw new IllegalArgumentException("Selected " + assetDescription + " PDF is already managed as "
					+ knownPaths + ". Use the existing asset instead.");
		}

		// More than one existing source with the same bytes is inherently ambiguous.
		// The application must never choose one by filename, row order or Exam.
		throw new IllegalArgumentException(
				"Selected " + assetDescription + " PDF matches more than one managed document: " + knownPaths
						+ ". Resolve the duplicate managed documents before adding another asset.");
	}

	private void resetLegacyQuestionImportState() {

		// Context invalidation clears both pending persistence intent and navigation
		// ownership without treating it as an explicit Cancel action.
		clearPendingLegacyQuestionImport();
		legacyQuestionImportDashboardOwned = false;
	}

	private Path resolveQuestionBookletCapturePath(ExamBooklet booklet, ApplicationConfig config) {
		PdfStore pdfStore = createExamPdfStore(config);
		Path storedPath;
		try {

			// Capture must always resolve the managed source owned by the persisted
			// ExamBooklet rather than allowing an unrelated external PDF.
			storedPath = pdfStore.resolve(booklet.getSourceDocument().getRelativePath());
		} catch (IllegalArgumentException exception) {
			showAlert(Alert.AlertType.ERROR, "Open Exam for Capture", "The stored Question PDF path is invalid.",
					exception.getMessage());
			return null;
		}
		if (!Files.isRegularFile(storedPath)) {
			showAlert(Alert.AlertType.ERROR, "Open Exam for Capture", "The stored Question PDF is unavailable.",
					storedPath.toString());
			return null;
		}
		return storedPath;
	}

	private void restartApplicationAfterShutdown() {

		// Launch only after stop() has closed every data user and released ownership.
		restartAfterStop = true;
		applicationExitAction.run();
	}

	private void restoreBackup(Stage primaryStage, ApplicationConfig config) {
		if (blockWhileCaptureSaveInProgress("restoring a backup")) {
			return;
		}
		FileChooser chooser = new FileChooser();
		chooser.setTitle("Restore Question-Bank Backup");
		chooser.getExtensionFilters().add(new FileChooser.ExtensionFilter("Question-bank backups (*.zip)", "*.zip"));
		File selectedFile = chooser.showOpenDialog(primaryStage);
		if (selectedFile == null) {
			return;
		}
		DefaultRestoreService restoreService = new DefaultRestoreService(config);
		RestorePreparation preparation;
		try {
			preparation = restoreService.prepareRestore(selectedFile.toPath());
		} catch (RestoreException e) {
			showAlert(Alert.AlertType.ERROR, "Restore Backup", "The selected backup cannot be restored.",
					failureMessage(e));
			return;
		}
		if (!confirmRestore(primaryStage, preparation)) {
			closeRestorePreparation(preparation);
			return;
		}
		RestoreResult restoreResult;
		try {
			DefaultRestoreExecutor executor = new DefaultRestoreExecutor(config, applicationVersion());
			restoreResult = executor.applyRestore(preparation, pdfWorkspace);
			resourcesClosedForRestore = true;
		} catch (RestoreException e) {
			closeRestorePreparation(preparation);
			showAlert(Alert.AlertType.ERROR, "Restore Backup", "The backup could not be restored.", failureMessage(e));
			if (e.applicationMustExit()) {
				showAlert(Alert.AlertType.WARNING, "Restart Required", "The application must now close.",
						"Restart Exam Question Bank before continuing.");
				applicationExitAction.run();
			}
			return;
		}
		closeRestorePreparation(preparation);
		completeSuccessfulRestore(primaryStage, restoreResult);
	}

	private void restoreContributorAssignmentAtStartup() throws SQLException {
		if (activeAssignmentContext == null) {
			List<UUID> available = new SqliteContributorAssignmentVisibilityRepository(
					new SqliteDatabase(applicationConfig.databasePath())).findActiveAssignmentIds();
			if (available.isEmpty()) {
				return;
			}
			var replacement = selectRemainingContributorAssignment();
			refreshContributorAssignmentContext(replacement, false, failure -> {
				if (failure != null && !(failure instanceof CancellationException)) {
					showAlert(Alert.AlertType.ERROR, "Contributor Assignment",
							"The installed assignment could not " + "be restored.", failureMessage(failure));
				}
			});
			return;
		}

		// Resume the persistently selected assignment through the ordinary
		// Working Subject initialisation pipeline.
		curriculumSelectorPane.selectSubject(activeAssignmentContext.subject());
		curriculumSelectorPane.setSubjectEditingEnabled(false);
	}

	private void restoreManagedPdfSessions(PdfWorkspacePane.DocumentMode displayedBeforeCorrection,
			int pageBeforeCorrection) {
		examMetadataPane.reopenActiveExamPdf();
		answerCapturePane.reopenSelectedAnswerDocument();

		// Reopening both documents can change which one is visible. Restore the
		// teacher's previous document and page after all file handles are current.
		if (displayedBeforeCorrection == PdfWorkspacePane.DocumentMode.EXAM
				&& pdfWorkspace.getExamPdfSession() != null) {
			pdfWorkspace.showPage(PdfWorkspacePane.DocumentMode.EXAM, pageBeforeCorrection);
			return;
		}
		if (displayedBeforeCorrection == PdfWorkspacePane.DocumentMode.ANSWER
				&& pdfWorkspace.getAnswerPdfSession() != null) {
			pdfWorkspace.showPage(PdfWorkspacePane.DocumentMode.ANSWER, pageBeforeCorrection);
			return;
		}
		if (displayedBeforeCorrection == PdfWorkspacePane.DocumentMode.VIEWER) {

			// The standalone viewer is not a managed capture session and was not closed.
			pdfWorkspace.showPage(PdfWorkspacePane.DocumentMode.VIEWER, pageBeforeCorrection);
		}
	}

	private void restrictFailedCorpusDashboardRefresh(Throwable failure) {
		removableContributorAssignmentId = null;
		try {
			if (corpusDashboardPane != null) {
				corpusDashboardPane.restrictUntilAuthorityRefresh();
			} else if (workingSubject != null) {

				// A failed initial snapshot must not leave an indefinite
				// "Loading corpus" placeholder after progress has ended.
				String message = failure instanceof CancellationException
						? "The Corpus Dashboard refresh was cancelled."
						: "The Corpus Dashboard could not be refreshed.";
				Label unavailable = new Label(message);
				unavailable.setId("corpus-dashboard-refresh-unavailable");
				corpusDashboardHost.getChildren().setAll(unavailable);
			}
		} catch (RuntimeException | Error restrictionFailure) {

			// Even a secondary presentation failure must fail closed.
			if (corpusDashboardPane != null) {
				corpusDashboardPane.setDisable(true);
			}
			if (restrictionFailure != failure) {
				failure.addSuppressed(restrictionFailure);
			}
		}
		try {
			updateContributorAssignmentActions();
		} catch (RuntimeException | Error actionFailure) {
			if (actionFailure != failure) {
				failure.addSuppressed(actionFailure);
			}
		}
	}

	private void resumeSearchAfterEdit(Stage primaryStage, QuestionSearchDialog dialog, long questionId,
			CurriculumRepository curriculumRepository, LegacyQuestionMetadataService metadataService) {

		// Refresh the reusable Search dialog from persistence before displaying it
		// again so saved corrections are immediately visible.
		dialog.refreshAfterEdit(questionId);

		// Search capture corrections temporarily replace the Dashboard with Capture.
		// Restore and refresh Home before reopening Search so closing Search cannot
		// expose an obsolete or hidden capture workspace.
		refreshAndShowCorpusDashboardHome();

		// The Dashboard refresh above already includes any inline classification
		// changes made earlier in this same Search session. Consume that state so the
		// eventual ordinary Search close does not request the same Dashboard refresh
		// twice.
		dialog.consumePersistedClassificationChange();
		showQuestionSearchDialog(primaryStage, dialog, curriculumRepository, metadataService);
	}

	private void returnToCorpusDashboardFromCapture() {
		try (var action = performanceRecorder.start("dashboard.return.action");
				var scope = DashboardPerformanceScope.open(performanceRecorder, action.id())) {
			dashboardReturnDiagnosticId = action.id();
			if (corpusDashboardCaptureReturnHandler == null || !allowCorpusDashboardReturn()) {
				return;
			}

			// A clean explanation candidate is only a position in a work queue.
			// It can be abandoned without cancelling saved Answer data.
			if (answerCapturePane.canAbandonMcqExplanationCapture()) {
				answerCapturePane.abandonMcqExplanationCapture();
			}
			try {

				// Close the temporary Dashboard-owned PDF before restoring
				// Dashboard navigation.
				pdfWorkspace.closeManagedPdfSessions();
			} catch (IllegalStateException exception) {
				showAlert(Alert.AlertType.ERROR, "Corpus Dashboard", "The capture PDF could not be closed.",
						failureMessage(exception));
				return;
			}

			// Returning from an empty automatically started Shared Context
			// capture must discard that transient mode. Otherwise a later
			// capture session could inherit stale context-capture state.
			//
			// The navigation guard has already rejected genuine unsaved
			// regions, pending selections and active saves.
			questionCapturePane.clearForNewPdf();
			answerCapturePane.setExamScope(null);
			setCaptureWorkspaceSectionVisibility(true, true, true);
			curriculumSelectorPane.setClassificationControlsDisabled(false);

			// Consume the Dashboard session before starting its refresh.
			Runnable handler = corpusDashboardCaptureReturnHandler;
			clearCorpusDashboardCaptureReturn();
			handler.run();
		} finally {
			dashboardReturnDiagnosticId = 0;
		}
	}

	private void returnToCorpusDashboardFromExamAssets() {
		Runnable handler = corpusDashboardCaptureReturnHandler;
		if (handler == null) {

			// A stale Exam/Assets callback must not manufacture a Dashboard session.
			examAssetsPane.clearCorpusDashboardReturnHandler();
			return;
		}

		// Release the temporary asset viewer without discarding an
		// independently open managed Exam or Answer capture session.
		if (pdfWorkspace.getDisplayedDocument() == PdfWorkspacePane.DocumentMode.VIEWER) {
			pdfWorkspace.closeViewerPdf();
		}

		// Consume both presentations of the same navigation session before beginning
		// the asynchronous Dashboard refresh.
		examAssetsPane.clearCorpusDashboardReturnHandler();
		clearCorpusDashboardCaptureReturn();
		handler.run();
	}

	private void reviewCurriculumMappings(Stage primaryStage, ApplicationConfig config) {
		if (!allowCurriculumModification("Curriculum Mapping")) {
			return;
		}
		Subject subject = workingSubject;
		try {
			SqliteDatabase database = new SqliteDatabase(config.databasePath());
			CurriculumRepository repository = new SqliteCurriculumRepository(database);
			List<SyllabusVersion> versions = repository.findVersionsForSubject(subject);
			if (versions.size() < 2) {

				// Mapping review compares curriculum versions within the authoritative
				// Working Subject. Do not construct a review workflow when no comparison
				// syllabus exists.
				showAlert(Alert.AlertType.INFORMATION, "Curriculum Mapping", "Mapping review is not available.",
						"At least two syllabus versions are required for " + subject.getName()
								+ " before curriculum mappings can be reviewed.");
				return;
			}
			CurriculumMappingRepository mappingRepository = new SqliteCurriculumMappingRepository(database);
			CurriculumMappingSuggester descriptorSuggester = new TfIdfCurriculumMappingSuggester(repository);
			CurriculumMappingSuggester subtopicSuggester = new ConfirmedDescriptorSubtopicMappingSuggester(repository,
					mappingRepository);
			CurriculumMappingReviewRepository reviewRepository = new SqliteCurriculumMappingReviewRepository(database);
			CurriculumMappingCoverageService coverageService = new CurriculumMappingCoverageService(repository,
					mappingRepository, reviewRepository);
			SqliteCurriculumMappingReviewWriter reviewWriter = new SqliteCurriculumMappingReviewWriter(database);
			SubtopicMappingEvidenceService subtopicEvidenceService = new SubtopicMappingEvidenceService(repository,
					reviewRepository);
			CurriculumMappingReviewDialog dialog = new CurriculumMappingReviewDialog(primaryStage, subject, repository,
					descriptorSuggester, subtopicSuggester, subtopicEvidenceService, reviewRepository,
					mappingRepository, coverageService, reviewWriter);
			dialog.showAndWait();

			// Mapping review affects only the independent Curriculum Dashboard status.
			refreshCorpusDashboardHome(-1L);
		} catch (IllegalStateException e) {
			showAlert(Alert.AlertType.ERROR, "Curriculum Mapping", "Could not load curriculum mappings.",
					e.getMessage());
		}
	}

	private String revisionExportSuccessMessage(String locationLabel, Path destination,
			RevisionCorpusStatistics statistics) {
		return """
				%s
				%s

				Applicable questions: %d
				Exportable questions: %d
				Withheld for mock examinations: %d
				Awaiting question capture: %d
				Questions without answers: %d
				Shared context review flags: %d

				Mock reservation protection uses this installation's records.
				Finalise mock examinations before generating revision resources.
				Previously distributed resources cannot be recalled automatically.
				""".formatted(locationLabel, destination, statistics.getUniqueApplicableQuestions(),
				statistics.getRenderableQuestions(), statistics.getMockReservationWithheldQuestions(),
				statistics.getMissingQuestionRegionQuestions(), statistics.getQuestionsWithoutAnswers(),
				statistics.getSharedContextReviewQuestions());
	}

	private Path revisionOutputDestination(Path parent, Subject subject, String nameSuffix, String extension) {
		if (parent == null) {
			throw new NullPointerException("parent");
		}
		if (subject == null) {
			throw new NullPointerException("subject");
		}
		Path normalizedParent = parent.toAbsolutePath().normalize();
		String subjectName = subject.getName().toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", "-")
				.replaceAll("^-+", "").replaceAll("-+$", "");
		if (subjectName.isBlank()) {
			subjectName = "subject-" + subject.getId();
		}
		String baseName = subjectName + nameSuffix;
		Path destination = normalizedParent.resolve(baseName + extension);
		int suffix = FIRST_DUPLICATE_SUFFIX;
		while (Files.exists(destination)) {
			destination = normalizedParent.resolve(baseName + "-" + suffix + extension);
			suffix++;
		}
		return destination;
	}

	private <T> void runWorkPackagePreflight(String title, Callable<T> operation, Consumer<T> onReady) {
		Objects.requireNonNull(title, "title");
		Objects.requireNonNull(operation, "operation");
		Objects.requireNonNull(onReady, "onReady");
		long request = applicationBusyOverlay.begin("Checking work package readiness...");
		if (request == 0) {
			return;
		}
		Task<T> task = new ApplicationBackgroundTask<>(operation);
		task.setOnSucceeded(_ -> {

			// An obsolete completion must not open a native chooser
			// after another workflow has acquired the application.
			if (!applicationBusyOverlay.owns(request)) {
				return;
			}
			applicationBusyOverlay.finish(request);
			onReady.accept(task.getValue());
		});
		task.setOnFailed(_ -> {
			if (!applicationBusyOverlay.owns(request)) {
				return;
			}
			applicationBusyOverlay.finish(request);
			showAlert(Alert.AlertType.ERROR, title, "The work package is not ready for export.",
					failureMessage(task.getException()));
		});
		task.setOnCancelled(_ -> applicationBusyOverlay.finish(request));
		Thread worker = new Thread(task, "examwork-export-preflight");
		worker.setDaemon(true);
		try {
			worker.start();
		} catch (RuntimeException failure) {
			applicationBusyOverlay.finish(request);
			showAlert(Alert.AlertType.ERROR, title, "The export readiness check could not be started.",
					failureMessage(failure));
		}
	}

	private void seedLegacyBookletPdfDirectory(PdfFilePicker bookletPicker) {
		if (legacyQuestionPdfDirectorySeeded || legacyQuestionSourceDirectory == null) {
			return;
		}

		// The original workbook directory is retained throughout legacy intake.
		// Whichever booklet type is selected first receives that directory.
		bookletPicker.preferInitialDirectory(legacyQuestionSourceDirectory);
		legacyQuestionPdfDirectorySeeded = true;

		// Subsequent Question and Answer PDF selections use the shared
		// PdfFilePicker's last successful selection directory.
	}

	/**
	 * Selects the examination owning the next outstanding legacy booklet.
	 *
	 * <p>
	 * Selection is by the complete persisted examination identity. The Exam/Assets
	 * workspace is reloaded so that newly registered examinations appear
	 * immediately, including those without booklets.
	 *
	 * @param database    authoritative database
	 * @param subject     Working Subject
	 * @param requirement next missing booklet requirement
	 * @throws SQLException          if examination data cannot be loaded
	 * @throws IllegalStateException if the confirmed examination is missing
	 */
	private void selectMissingLegacyExam(SqliteDatabase database, Subject subject,
			LegacyMappedBookletRequirement requirement) throws SQLException {
		SqliteExamWriter writer = new SqliteExamWriter(database);
		LegacyExamIdentity identity = requirement.identity();
		Exam exam = writer.findExamsForSubject(subject).stream()
				.filter(candidate -> candidate.getYear() == requirement.key().year()
						&& candidate.getProvider().getName().equals(identity.providerName())
						&& candidate.getName().equals(identity.examName()))
				.findFirst().orElseThrow(() -> new IllegalStateException("Confirmed examination was not found: "
						+ identity.providerName() + " / " + requirement.key().year() + " / " + identity.examName()));

		// This existing Exam/Assets API reloads the selection and
		// its saved booklets, including the zero-booklet case.
		examAssetsPane.showForCorrection(subject, exam.getId(), null);
	}

	private ContributorAssignmentDashboardContextResolver.Context selectRemainingContributorAssignment()
			throws SQLException {
		SqliteDatabase database = new SqliteDatabase(applicationConfig.databasePath());
		List<UUID> available = new SqliteContributorAssignmentVisibilityRepository(database).findActiveAssignmentIds();
		if (available.isEmpty()) {
			contributorAssignments.clearActive();
			return null;
		}

// The visibility repository supplies deterministic installation
// order and excludes both submitted and removed assignments.
		UUID first = available.getFirst();
		var context = contributorAssignmentResolver.require(first);
		contributorAssignments.select(first);
		return context;
	}

	private void setActiveExamBookletContext(ExamBooklet booklet) {
		if (booklet == null) {
			activeExamBookletLabel.setText("No Exam booklet selected");
			return;
		}
		Exam exam = booklet.getExam();
		String lifecycle = exam.isComplete() ? "COMPLETE" : "ACTIVE";

		// The banner reports the authoritative structural source without implying that
		// it may be changed from every specialised workflow.
		activeExamBookletLabel.setText("%s %d %s — %s [%s]".formatted(exam.getProvider().getName(), exam.getYear(),
				exam.getName(), booklet.getName(), lifecycle));
	}

	private void setCaptureWorkspaceSectionVisibility(boolean classificationVisible, boolean questionVisible,
			boolean answerVisible) {

		// Dashboard routes expose only controls relevant to the requested task. Generic
		// Capture mode can restore all three sections through the same method.
		classificationContext.setVisible(classificationVisible);
		classificationContext.setManaged(classificationVisible);
		questionCapturePane.setVisible(questionVisible);
		questionCapturePane.setManaged(questionVisible);
		answerCapturePane.setVisible(answerVisible);
		answerCapturePane.setManaged(answerVisible);
	}

	private void setCorpusDashboardCaptureReturn(Runnable handler) {
		if (handler == null) {
			throw new NullPointerException("handler");
		}

		// The common Exam/booklet header provides the same return route from both
		// Question and Answer capture.
		corpusDashboardCaptureReturnHandler = handler;
		returnToCorpusDashboardButton.setVisible(true);
		returnToCorpusDashboardButton.setManaged(true);
	}

	private void setSubjectDeletionEnabled(boolean enabled) {
		subjectDeletionEnabled = enabled;
		deleteSubjectMenuItem.setVisible(enabled);
	}

	private void setWorkspaceMode(Node content) {
		if (content == null) {
			throw new NullPointerException("content");
		}
		boolean leavingDashboard = applicationBody.getCenter() == corpusDashboardHomePane;
		showWorkingSubjectInWorkspace();

		// Only the mode-specific workspace changes.
		// The application-wide overlay remains at Scene root.
		workspaceModeHost.getChildren().setAll(content);
		applicationBody.setCenter(workspaceSplitPane);
		if (leavingDashboard) {

			// Returning to the Dashboard will request a fresh authoritative
			// snapshot. Pending work for the abandoned view cannot publish.
			abandonCorpusDashboardRefresh();
		}
	}

	private void showAbout() {
		String version = applicationVersion();
		Alert alert = new Alert(Alert.AlertType.INFORMATION);
		alert.setTitle("About Exam Question Bank");
		alert.setHeaderText("Exam Question Bank");
		alert.setContentText("""
				An application for importing, classifying, capturing and managing examination questions.

				Version: %s
				""".formatted(version).strip());
		alert.showAndWait();
	}

	private void showAlert(Alert.AlertType type, String title, String header, String message) {
		showAlert(type, title, header, message, null);
	}

	private void showAlert(Alert.AlertType type, String title, String header, String message, Throwable failure) {
		Alert alert = new Alert(type);
		alert.setTitle(title);
		alert.setHeaderText(header);
		alert.setContentText(message);
		alert.setResizable(true);
		if (type == Alert.AlertType.ERROR || type == Alert.AlertType.WARNING) {

			// Use selectable, scrollable text rather than the
			// standard non-selectable Alert content label.
			TextArea messageArea = new TextArea(message);
			messageArea.setId("alert-message");
			messageArea.setEditable(false);
			messageArea.setWrapText(true);
			messageArea.setPrefColumnCount(70);
			messageArea.setPrefRowCount(6);
			alert.getDialogPane().setContent(messageArea);
			alert.getDialogPane().setPrefWidth(680);
		}
		if (failure != null) {

			// Preserve the complete exception chain and stack trace.
			StringWriter output = new StringWriter();
			try (PrintWriter writer = new PrintWriter(output)) {
				failure.printStackTrace(writer);
			}
			TextArea details = new TextArea(output.toString());
			details.setId("alert-technical-details");
			details.setEditable(false);
			details.setWrapText(false);
			details.setPrefColumnCount(80);
			details.setPrefRowCount(15);
			details.setMaxWidth(Double.MAX_VALUE);
			details.setMaxHeight(Double.MAX_VALUE);
			alert.getDialogPane().setExpandableContent(details);
		}
		alert.showAndWait();
	}

	private void showAssignmentContributionExportOutcome(ContributionExportOutcomeInspector.Outcome outcome,
			Path destination, Throwable exportFailure) {
		if (outcome.state() == ContributionExportOutcomeInspector.State.PUBLICATION_FAILED) {
			contributionExportRunning = false;
			updateContributorAssignmentActions();
			showAlert(Alert.AlertType.ERROR, "Contribution Export Failed", "The contribution was not published.",
					failureMessage(exportFailure) + "\n\nThe assignment remains available. "
							+ "Correct the reported problem before retrying.");
			return;
		}
		refreshAfterContributorAssignmentClosed(refreshFailure -> {
			contributionExportRunning = false;
			updateContributorAssignmentActions();
			String archiveDetail = outcome.archivePath().map(path -> "\n\nAuthenticated archive:\n" + path)
					.orElse("\n\nSelected destination:\n" + destination
							+ "\nThe archive could not be authenticated at that location.");
			String refreshDetail = refreshFailure == null || refreshFailure instanceof CancellationException ? ""
					: "\n\nDashboard refresh also failed:\n" + failureMessage(refreshFailure);
			switch (outcome.state()) {
			case PUBLICATION_UNCERTAIN -> showAlert(Alert.AlertType.ERROR, "Contribution Publication Unresolved",
					"The publication outcome remains uncertain.",
					failureMessage(exportFailure) + archiveDetail + refreshDetail
							+ "\n\nDo not export another Contribution. Retain every file at the selected "
							+ "destination and restart the application so exact recovery can retry.");
			case PUBLISHED_DATABASE_DISPOSAL_REQUIRED ->
				showAlert(Alert.AlertType.WARNING, "Contribution Published — Recovery Required",
						"The Contribution was published, but local database disposal did not complete.",
						failureMessage(exportFailure) + archiveDetail + refreshDetail
								+ "\n\nDo not export another Contribution. Retain the original archive; "
								+ "application recovery will retry the validated disposal plan.");
			case PUBLISHED_MANAGED_FILE_CLEANUP_REQUIRED ->
				showAlert(Alert.AlertType.WARNING, "Contribution Published — Cleanup Required",
						"The Contribution and database disposal completed, but managed-file cleanup remains.",
						failureMessage(exportFailure) + archiveDetail + refreshDetail
								+ "\n\nDo not export another Contribution. Retain the original archive; "
								+ "application recovery will retry exact unreferenced-file cleanup.");
			case COMPLETED -> showAlert(Alert.AlertType.INFORMATION, "Assignment Contribution Submitted",
					"The Contribution was published and the local assignment was closed.",
					"Recovery confirmed the durable outcome." + archiveDetail + refreshDetail
							+ "\n\nSend the retained archive to the coordinator. Do not export another Contribution.");
			case PUBLICATION_FAILED -> throw new IllegalStateException("Unreachable unpublished outcome");
			}
		});
	}

	private BackupFailureDecision showAutomaticBackupFailure(Stage primaryStage, Throwable failure) {
		ButtonType retryButton = new ButtonType("Retry", ButtonBar.ButtonData.OK_DONE);
		ButtonType exitWithoutBackupButton = new ButtonType("Exit Without Backup", ButtonBar.ButtonData.NO);
		ButtonType cancelExitButton = new ButtonType("Cancel Exit", ButtonBar.ButtonData.CANCEL_CLOSE);
		Alert alert = new Alert(Alert.AlertType.ERROR);
		alert.initOwner(primaryStage);
		alert.setTitle("Automatic Backup Failed");
		alert.setHeaderText("The automatic database backup could not be completed.");
		alert.setContentText(failureMessage(failure));
		alert.getButtonTypes().setAll(retryButton, exitWithoutBackupButton, cancelExitButton);
		Optional<ButtonType> result = alert.showAndWait();
		if (result.isEmpty() || result.get() == cancelExitButton) {
			return BackupFailureDecision.CANCEL_EXIT;
		}
		if (result.get() == retryButton) {
			return BackupFailureDecision.RETRY;
		}
		return BackupFailureDecision.EXIT_WITHOUT_BACKUP;
	}

	private void showCaptureWorkspaceMode() {

		// Generic Capture is a deliberate return to unrestricted
		// Working Subject navigation. No previous booklet-entry
		// queue restriction may survive this transition.
		questionCapturePane.setImportedQuestionBookletScope(null);
		answerCapturePane.setExamScope(null);
		setCaptureWorkspaceSectionVisibility(true, true, true);
		setWorkspaceMode(captureWorkspaceModePane);
		refreshActiveExamContext();
	}

	private void showCloseContributorAssignment(Exam exam) {
		Objects.requireNonNull(exam, "exam");
		if (activeAssignmentContext != null || applicationBusyOverlay.isBusy()) {
			return;
		}
		SqliteDatabase database = new SqliteDatabase(applicationConfig.databasePath());
		SqliteCoordinatorExamLockRepository locks = new SqliteCoordinatorExamLockRepository(database);
		try {
			var active = locks.find(exam.getId());
			if (active.isEmpty()) {
				showAlert(Alert.AlertType.INFORMATION, "Close Work Package", "This Exam has no active work package.",
						"Refresh the Dashboard to see its current state.");
				return;
			}
			var lock = active.orElseThrow();
			TextInputDialog explanation = new TextInputDialog();
			explanation.initOwner(primaryStage());
			explanation.setTitle("Close Work Package");
			explanation.setHeaderText("Cancel the assignment to " + lock.contributorName() + "?");
			explanation.setContentText("Reason for closure:");
			Optional<String> entered = explanation.showAndWait();
			if (entered.isEmpty()) {
				return;
			}
			String reason = entered.orElseThrow().strip();
			if (reason.isEmpty() || reason.length() > 1024) {
				showAlert(Alert.AlertType.ERROR, "Close Work Package", "A reason is required.",
						"Enter between 1 and 1024 characters.");
				return;
			}
			Alert confirmation = new Alert(Alert.AlertType.CONFIRMATION);
			confirmation.initOwner(primaryStage());
			confirmation.setTitle("Close Work Package");
			confirmation.setHeaderText("Unlock this Exam without importing work?");
			confirmation.setContentText("Contributor: " + lock.contributorName() + "\nExam: " + exam.getName()
					+ "\n\nThis closes the active assignment permanently. "
					+ "Any contribution returned under its assignment ID "
					+ "will not be applied. New work requires a new assignment.");
			ButtonType closeButton = new ButtonType("Close and Unlock", ButtonBar.ButtonData.OK_DONE);
			confirmation.getButtonTypes().setAll(closeButton, ButtonType.CANCEL);
			if (confirmation.showAndWait().orElse(ButtonType.CANCEL) != closeButton) {
				return;
			}
			new WorkAssignmentLedger(database).closeWithoutReturn(lock.assignmentId(), reason);
			refreshCorpusDashboardHome(-1L);
			showAlert(Alert.AlertType.INFORMATION, "Work Package Closed", "The assignment has been cancelled.",
					"The Exam is unlocked. Late contributions from the " + "cancelled assignment cannot be applied.");
		} catch (SQLException | RuntimeException failure) {
			showAlert(Alert.AlertType.ERROR, "Close Work Package", "The assignment could not be closed.",
					failureMessage(failure));
		}
	}

	private void showContributorAssignmentInstallationFailure(Throwable failure) {
		showAlert(Alert.AlertType.ERROR, "Import Contributor Assignment", "The assignment could not be installed.",
				failureMessage(failure), failure);
	}

	private void showCorpusDashboardBookletQuestionCorrection(Question question) {

		// Dashboard Capture Questions was pressed on a selected
		// booklet. All subsequent Question work stays in that booklet.
		showCorpusDashboardQuestionCorrection(question, true);
	}

	private void showCorpusDashboardHome() {
		try (var _ = DashboardPerformanceScope.start("dashboard.visibility")) {
			if (applicationBody == null || corpusDashboardHomePane == null) {
				return;
			}
			showWorkingSubjectInDashboard();

			// Do not replace the centre node when the Dashboard
			// is already mounted.
			if (applicationBody.getCenter() != corpusDashboardHomePane) {
				applicationBody.setCenter(corpusDashboardHomePane);
			}
		}
	}

	private void showCorpusDashboardLoading(Subject subject) {

		// A genuine Subject or assignment-context transition must
		// not expose the previous Subject's Curriculum or Exams.
		corpusDashboardPane = null;
		clearDashboardCurriculumSection();
		Label loading = new Label("Loading " + subject.getName() + " corpus...");
		loading.setId("corpus-dashboard-loading");
		corpusDashboardHost.getChildren().setAll(loading);
	}

	private void showCorpusDashboardNoSubject() {
		abandonCorpusDashboardRefresh();
		corpusDashboardPane = null;
		clearDashboardCurriculumSection();
		Label message = new Label("Select or add a Subject to view its corpus.");
		message.setId("corpus-dashboard-no-subject");
		corpusDashboardHost.getChildren().setAll(message);
	}

	private void showCorpusDashboardQuestionCorrection(Question question) {

		// An explicitly selected Question is a general correction
		// entry point rather than a booklet-only Capture action.
		showCorpusDashboardQuestionCorrection(question, false);
	}

	private void showCorpusDashboardQuestionCorrection(Question question, boolean bookletScoped) {
		Objects.requireNonNull(question, "question");
		if (applicationBusyOverlay.isBusy()) {
			return;
		}
		clearCorpusDashboardCaptureReturn();
		showDashboardQuestionCaptureWorkspace();

		// Saving a Question continues the imported/incomplete queue.
		// The route's bookletScoped flag determines which Questions
		// may participate in that queue.
		Runnable returnHandler = this::refreshAndShowCorpusDashboardHome;
		setCorpusDashboardCaptureReturn(returnHandler);
		showWorkspaceBusy("Opening Question booklet...");
		startCorpusDashboardQuestionCorrection(question, returnHandler, bookletScoped);
	}

	private void showCorpusDashboardSnapshot(Subject dashboardSubject, CorpusDashboardSnapshot snapshot) {
		CorpusDashboardPane dashboard = new CorpusDashboardPane(dashboardSubject, snapshot.examStatuses(),
				snapshot.questions(), snapshot.mappingCoverages(), snapshot.curriculumAvailable());
		dashboard.setApplicabilityReviewState(snapshot.reviewedBookletIds());
		dashboard.setApplicabilityReviewHandler(this::changeCorpusDashboardBookletReview);
		dashboard.setAddExamHandler(this::showExamAssetsModeForNewExam);
		dashboard.setCreateContributorAssignmentHandler(
				exam -> showCreateContributorAssignment(primaryStage(), applicationConfig, exam));
		dashboard.setAddCurriculumHandler(() -> showDashboardAddCurriculum(primaryStage(), applicationConfig));
		dashboard.setMapCurriculumHandler(() -> reviewCurriculumMappings(primaryStage(), applicationConfig));

		// Every Dashboard operation continues to route into the
		// existing authoritative application workflow.
		dashboard.setAnswerCaptureHandler(
				question -> startDashboardAnswerCapture(question, this::refreshAndShowCorpusDashboardHome));
		dashboard.setMcqExplanationCaptureHandler(question -> {
			if (!showDashboardMcqExplanationCapture(question, this::refreshAndShowCorpusDashboardHome)) {
				showCorpusDashboardHome();
			}
		});
		dashboard.setBulkResponseTypeHandler(this::applyCorpusDashboardBulkResponseType);
		dashboard.setExamAssetsHandler(
				(exam, booklet) -> showExamAssetsMode(exam, booklet, this::refreshAndShowCorpusDashboardHome));
		dashboard.setExamLifecycleHandler(this::changeCorpusDashboardExamState);
		dashboard.setNewQuestionCaptureHandler(booklet -> {
			if (!showDashboardNewQuestionCapture(booklet, applicationConfig, this::refreshAndShowCorpusDashboardHome)) {
				showCorpusDashboardHome();
			}
		});
		dashboard.setQuestionCorrectionHandler(this::showCorpusDashboardQuestionCorrection);
		dashboard.setBookletQuestionCorrectionHandler(this::showCorpusDashboardBookletQuestionCorrection);
		dashboard.setDescriptorAssignmentHandler(this::showDashboardDescriptorAssignment);
		dashboard.setQuestionWorkDescriptorAssignmentHandler(this::showDashboardQuestionWorkDescriptorAssignment);
		dashboard.setQuestionInspectionHandler(this::showDashboardQuestionInspection);
		dashboard.setCloseContributorAssignmentHandler(this::showCloseContributorAssignment);

		// New and reused Dashboards now receive exactly the same
		// assignment scope and independent Question/Answer authority.
		applyDashboardAuthority(dashboard, snapshot);
		dashboard.moveCurriculumSectionTo(corpusDashboardCurriculumHost);
		corpusDashboardCurriculumHost.setManaged(true);
		corpusDashboardCurriculumHost.setVisible(true);
		corpusDashboardSubject = dashboardSubject;
		corpusDashboardPane = dashboard;
		corpusDashboardHost.getChildren().setAll(dashboard);
	}

	private void showCreateContributorAssignment(Stage primaryStage, ApplicationConfig config, Exam exam) {
		Objects.requireNonNull(primaryStage, "primaryStage");
		Objects.requireNonNull(config, "config");
		Objects.requireNonNull(exam, "exam");
		if (activeAssignmentContext != null || contributorAssignmentIssuanceRunning
				|| applicationBusyOverlay.isBusy()) {
			return;
		}
		if (workingSubject == null || workingSubject.getId() != exam.getSubject().getId()) {
			showAlert(Alert.AlertType.WARNING, "Create Contributor Assignment",
					"The selected Exam is no longer in the Working Subject.",
					"Return to the Corpus Dashboard and " + "select the Exam again.");
			return;
		}
		if (!allowWorkingSubjectChange()) {
			return;
		}
		TextField contributorName = new TextField();
		contributorName.setId("assignment-contributor-name");
		contributorName.setPromptText("Contributor name");
		CheckBox legacyCapture = new CheckBox("Permit classification using the original 2019 syllabus");
		legacyCapture.setId("assignment-legacy-capture");
		Label examDescription = new Label(
				"%s %d — %s".formatted(exam.getProvider().getName(), exam.getYear(), exam.getName()));
		examDescription.setWrapText(true);
		Label explanation = new Label(
				"The package will contain every Question booklet, " + "required Answer file, existing captured work, "
						+ "the permitted syllabus hierarchy " + "and an immutable baseline.");
		explanation.setWrapText(true);
		VBox form = new VBox(SECTION_SPACING, new Label("Selected Exam"), examDescription, new Label("Contributor"),
				contributorName, legacyCapture, explanation);
		form.setPrefWidth(480);
		ButtonType continueButton = new ButtonType("Choose Destination", ButtonBar.ButtonData.OK_DONE);
		Dialog<ButtonType> dialog = new Dialog<>();
		dialog.initOwner(primaryStage);
		dialog.setTitle("Create Contributor Assignment");
		dialog.setHeaderText("Issue a whole-Exam offline assignment");
		dialog.getDialogPane().setContent(form);
		dialog.getDialogPane().getButtonTypes().setAll(continueButton, ButtonType.CANCEL);
		Node continueControl = dialog.getDialogPane().lookupButton(continueButton);
		continueControl.disableProperty()
				.bind(Bindings.createBooleanBinding(
						() -> contributorName.getText() == null || contributorName.getText().isBlank(),
						contributorName.textProperty()));
		Optional<ButtonType> confirmed = dialog.showAndWait();
		if (confirmed.isEmpty() || confirmed.get() != continueButton) {
			return;
		}
		String name = contributorName.getText().strip();
		boolean legacyCaptureEnabled = legacyCapture.isSelected();

		// Validate issuance prerequisites before constructing or
		// displaying the destination chooser.
		runWorkPackagePreflight("Create Contributor Assignment", () -> {
			SqliteDatabase database = new SqliteDatabase(config.databasePath());
			WorkAssignmentIssuanceService service = new WorkAssignmentIssuanceService(database,
					new ManagedDataLayout(config.dataRoot()));
			return service.preflight(exam, legacyCaptureEnabled);
		}, readiness -> chooseContributorAssignmentDestination(primaryStage, config, readiness.exam(), name,
				legacyCaptureEnabled));
	}

	private void showCurriculumAuthoring(Stage primaryStage, ApplicationConfig config) {
		if (!allowCurriculumModification("Curriculum Authoring")) {
			return;
		}
		Subject subject = workingSubject;
		SqliteDatabase database = new SqliteDatabase(config.databasePath());
		SqliteCurriculumRepository curriculumRepository = new SqliteCurriculumRepository(database);
		SqliteCurriculumWriter curriculumWriter = new SqliteCurriculumWriter(database);
		CurriculumDraftLoader draftLoader = new CurriculumDraftLoader(
				new SqliteCurriculumAuthoringRepository(database));
		CurriculumAuthoringOpenService openService = new CurriculumAuthoringOpenService(curriculumRepository,
				draftLoader);
		CurriculumAuthoringCreationService creationService = new CurriculumAuthoringCreationService(
				new SqliteCurriculumImporter(database, curriculumWriter), draftLoader);
		List<SyllabusVersion> versions = openService.availableVersions().stream()
				.filter(version -> version.getSubject().getId() == subject.getId()).toList();
		ButtonType openExistingButton = new ButtonType("Open Existing", ButtonBar.ButtonData.OK_DONE);
		ButtonType newCurriculumButton = new ButtonType("New Curriculum", ButtonBar.ButtonData.OTHER);
		ButtonType cancelButton = new ButtonType("Cancel", ButtonBar.ButtonData.CANCEL_CLOSE);
		Alert chooser = new Alert(Alert.AlertType.CONFIRMATION);
		chooser.initOwner(primaryStage);
		chooser.setTitle("Curriculum Authoring");
		chooser.setHeaderText("Open or create curriculum for " + subject.getName());
		if (versions.isEmpty()) {
			chooser.setContentText("No existing curriculum is available for this Subject.");
			chooser.getButtonTypes().setAll(newCurriculumButton, cancelButton);
		} else {
			chooser.setContentText("Choose whether to continue an existing curriculum or create a new version.");
			chooser.getButtonTypes().setAll(openExistingButton, newCurriculumButton, cancelButton);
		}
		ButtonType action = chooser.showAndWait().orElse(cancelButton);
		if (action == cancelButton) {
			return;
		}
		CurriculumAuthoringSession session;
		if (action == newCurriculumButton) {
			session = createNewCurriculum(primaryStage, subject, creationService);
		} else {
			session = chooseExistingCurriculum(primaryStage, versions, openService);
		}
		if (session == null) {
			return;
		}
		openCurriculumAuthoringWindow(primaryStage, config, database, session);
	}

	private void showDashboardAddCurriculum(Stage primaryStage, ApplicationConfig config) {
		if (!allowCurriculumModification("Add Curriculum")) {
			return;
		}
		Subject subject = workingSubject;
		ButtonType authorFromPdfButton = new ButtonType("Author from PDF", ButtonBar.ButtonData.OK_DONE);
		ButtonType importExcelButton = new ButtonType("Import from Excel", ButtonBar.ButtonData.OTHER);
		ButtonType cancelButton = new ButtonType("Cancel", ButtonBar.ButtonData.CANCEL_CLOSE);
		Alert chooser = new Alert(Alert.AlertType.CONFIRMATION);
		chooser.initOwner(primaryStage);
		chooser.setTitle("Add Curriculum");
		chooser.setHeaderText("Add curriculum for " + subject.getName());
		chooser.setContentText("Choose the curriculum source.");
		chooser.getButtonTypes().setAll(authorFromPdfButton, importExcelButton, cancelButton);
		ButtonType action = chooser.showAndWait().orElse(cancelButton);
		if (action == authorFromPdfButton) {
			showNewCurriculumAuthoring(primaryStage, config, subject);
			return;
		}
		if (action == importExcelButton) {
			importCurriculum(primaryStage, config);
		}
	}

	private void showDashboardAnswerCaptureWorkspace(Exam exam) {
		if (exam == null) {
			throw new NullPointerException("exam");
		}

		// The Question is already persisted and classified. Dashboard Answer capture
		// therefore needs only Answer controls and the assigned Answer PDF.
		answerCapturePane.setExamScope(exam);
		setCaptureWorkspaceSectionVisibility(false, false, true);
		setWorkspaceMode(captureWorkspaceModePane);
		refreshActiveExamContext();
	}

	private void showDashboardDescriptorAssignment(ExamBooklet booklet) {
		Objects.requireNonNull(booklet, "booklet");
		if (workingSubject == null || booklet.getExam().getSubject().getId() != workingSubject.getId()) {
			throw new IllegalArgumentException("The selected booklet does not belong to the Working Subject");
		}

		// The Search narrowing retains persisted booklet identity and the
		// missing-Descriptor condition across every Search refresh.
		QuestionSearchNarrowing narrowing = QuestionSearchNarrowing.forMissingDescriptors(booklet);

		// Use the same Search construction, SQLite classification updater
		// and modal navigation lifecycle as ordinary Question inspection.
		// Search close already triggers an authoritative Dashboard refresh
		// when at least one classification change was persisted.
		showQuestionSearch(primaryStage(), applicationConfig, narrowing);
	}

	private boolean showDashboardMcqExplanationCapture(Question question, Runnable returnHandler) {
		if (applicationBusyOverlay.isBusy()) {
			return false;
		}
		if (question == null) {
			throw new NullPointerException("question");
		}
		if (returnHandler == null) {
			throw new NullPointerException("returnHandler");
		}

		// Explanation correction uses the Answer-only Dashboard workspace but is scoped
		// explicitly to the persisted Question's booklet rather than whichever booklet
		// happens to be active in generic Capture.
		showDashboardAnswerCaptureWorkspace(question.getExam());
		setActiveExamBookletContext(question.getBooklet());
		boolean started = answerCapturePane.captureMcqExplanations(question);
		if (!started) {

			// A rejected explanation transition must not leave transient Dashboard scope
			// behind.
			answerCapturePane.setExamScope(null);
			setCaptureWorkspaceSectionVisibility(true, true, true);
			return false;
		}
		setCorpusDashboardCaptureReturn(returnHandler);
		return true;
	}

	private boolean showDashboardNewQuestionCapture(ExamBooklet booklet, ApplicationConfig config,
			Runnable returnHandler) {
		if (applicationBusyOverlay.isBusy()) {
			return false;
		}
		if (booklet == null) {
			throw new NullPointerException("booklet");
		}
		if (config == null) {
			throw new NullPointerException("config");
		}
		if (returnHandler == null) {
			throw new NullPointerException("returnHandler");
		}
		if (!allowExamImportConfirmation()) {
			return false;
		}
		PdfStore pdfStore = createExamPdfStore(config);
		Path storedPath;
		try {

			// Dashboard routing always uses the authoritative managed Question PDF.
			storedPath = pdfStore.resolve(booklet.getSourceDocument().getRelativePath());
		} catch (IllegalArgumentException exception) {
			showAlert(Alert.AlertType.ERROR, "Capture Questions", "The stored Question PDF path is invalid.",
					exception.getMessage());
			return false;
		}
		if (!Files.isRegularFile(storedPath)) {
			showAlert(Alert.AlertType.ERROR, "Capture Questions", "The stored Question PDF is unavailable.",
					storedPath.toString());
			return false;
		}
		try {
			if (pdfWorkspace.getDisplayedDocument() == PdfWorkspacePane.DocumentMode.VIEWER) {

				// A read-only Exam/Assets preview cannot survive into Question capture.
				pdfWorkspace.closeViewerPdf();
			}

			// Remove any managed document belonging to the previous capture session before
			// the worker starts opening the new Question source.
			pdfWorkspace.closeManagedPdfSessions();
			showDashboardQuestionCaptureWorkspace();
			setCorpusDashboardCaptureReturn(returnHandler);

			// Opening and rendering the managed source can be noticeable on large PDFs.
			// Show explicit progress while that work runs away from JavaFX.
			showWorkspaceBusy("Opening Question booklet...");

			// PDFBox open and first-page rendering were the main UI freeze. The new
			// asynchronous path returns control to JavaFX immediately.
			pdfWorkspace.openExamPdfAsync(storedPath, failure -> {
				if (failure != null) {
					failDashboardNewQuestionCapture(returnHandler, failure);
					return;
				}
				startDashboardQuestionCaptureRefresh(booklet, storedPath, returnHandler);
			});
			return true;
		} catch (RuntimeException exception) {
			hideWorkspaceBusy();
			clearCorpusDashboardCaptureReturn();
			showAlert(Alert.AlertType.ERROR, "Capture Questions", "Question capture could not be opened.",
					failureMessage(exception));
			return false;
		}
	}

	private void showDashboardQuestionCaptureWorkspace() {

		// The entry route will establish a specific booklet scope
		// when required. First discard any scope left by an earlier
		// Exam/Assets capture session.
		questionCapturePane.setImportedQuestionBookletScope(null);
		answerCapturePane.setExamScope(null);
		curriculumSelectorPane.setClassificationControlsDisabled(false);
		setCaptureWorkspaceSectionVisibility(true, true, false);
		setWorkspaceMode(captureWorkspaceModePane);
		refreshActiveExamContext();
	}

	private void showDashboardQuestionInspection(Exam exam, ExamBooklet booklet) {
		if (exam == null) {
			throw new NullPointerException("exam");
		}
		QuestionSearchNarrowing narrowing;
		if (booklet == null) {

			// Exam-level inspection includes every Question belonging to the explicit
			// Dashboard Exam selection.
			narrowing = QuestionSearchNarrowing.forExam(exam);
		} else {
			if (booklet.getExam().getId() != exam.getId()) {
				throw new IllegalArgumentException("booklet does not belong to the selected Exam");
			}

			// Booklet-level inspection narrows the same Search workflow one structural
			// level further without creating a separate Search implementation.
			narrowing = QuestionSearchNarrowing.forBooklet(booklet);
		}
		showQuestionSearch(primaryStage(), applicationConfig, narrowing);
	}

	private void showDashboardQuestionWorkDescriptorAssignment(List<Question> questions) {
		Objects.requireNonNull(questions, "questions");
		if (questions.isEmpty()) {
			return;
		}
		if (workingSubject == null || questions.stream()
				.anyMatch(question -> question.getExam().getSubject().getId() != workingSubject.getId())) {
			throw new IllegalArgumentException("The displayed Questions do not belong to the Working Subject");
		}

		// Keep the displayed IDs across Search refreshes, including work from other
		// Exams/booklets. Reuse the existing Save, discard and Dashboard-return path.
		showQuestionSearch(primaryStage(), applicationConfig, QuestionSearchNarrowing.forQuestionWork(questions));
	}

	private void showExamAssetsMode() {
		if (!allowExamAssetsTransition()) {
			return;
		}
		Runnable dashboardReturnHandler = corpusDashboardCaptureReturnHandler;
		if (workingSubject == null) {
			showAlert(Alert.AlertType.WARNING, "Exam / Assets", "No Working Subject is selected.",
					"Select a Working Subject before managing Exam assets.");
			return;
		}
		try (PerformanceOperation navigation = performanceRecorder.start("examAssets.open.general")) {
			try {
				configureExamAssetsAuthority();
				examAssetsPane.clearCorpusDashboardReturnHandler();
				measureExamAssetsPersistence("examAssets.open.general", navigation.id(), () -> {
					if (activeAssignmentContext == null) {
						examAssetsPane.refresh(workingSubject);
					} else {

						// Change Exam must not escape the currently
						// selected contributor assignment.
						examAssetsPane.showForCorrection(workingSubject,
								activeAssignmentContext.session().examLocalId(), null);
					}
				});
				bindExamAssetsDashboardReturn(dashboardReturnHandler);
				setWorkspaceMode(examAssetsPane);
			} catch (SQLException | IllegalArgumentException | IllegalStateException exception) {
				navigation.failed();
				examAssetsPane.clearCorpusDashboardReturnHandler();
				showAlert(Alert.AlertType.ERROR, "Exam / Assets", "Exam assets could not be loaded.",
						exception.getMessage());
			} catch (RuntimeException | Error failure) {
				navigation.failed();
				throw failure;
			}
		}
	}

	private void showExamAssetsMode(Exam exam, ExamBooklet booklet, Runnable returnHandler) {
		if (exam == null) {
			throw new NullPointerException("exam");
		}
		if (!allowExamAssetsTransition()) {
			return;
		}
		clearCorpusDashboardCaptureReturn();
		if (workingSubject == null || exam.getSubject().getId() != workingSubject.getId()) {
			showAlert(Alert.AlertType.WARNING, "Exam / Assets", "The requested Exam is outside the Working Subject.",
					"Return to the Dashboard for the current " + "Working Subject and try again.");
			return;
		}
		if (activeAssignmentContext != null && exam.getId() != activeAssignmentContext.session().examLocalId()) {
			showAlert(Alert.AlertType.WARNING, "Exam / Assets",
					"The requested Exam is outside the selected assignment.",
					"Select the required contributor assignment first.");
			return;
		}
		try (PerformanceOperation navigation = performanceRecorder.start("examAssets.open.selected")) {
			try {
				configureExamAssetsAuthority();
				examAssetsPane.clearCorpusDashboardReturnHandler();

				// The destination determines management or inspection mode
				// from persisted Exam lifecycle and freshly established authority.
				measureExamAssetsPersistence("examAssets.open.selected", navigation.id(),
						() -> examAssetsPane.showForDashboardSelection(workingSubject, exam.getId(),
								booklet == null ? null : Long.valueOf(booklet.getId())));
				bindExamAssetsDashboardReturn(returnHandler);
				setWorkspaceMode(examAssetsPane);
			} catch (SQLException | IllegalArgumentException | IllegalStateException exception) {
				navigation.failed();
				examAssetsPane.clearCorpusDashboardReturnHandler();
				clearCorpusDashboardCaptureReturn();
				showAlert(Alert.AlertType.ERROR, "Exam / Assets", "The requested Exam assets could not be opened.",
						exception.getMessage());
			} catch (RuntimeException | Error failure) {
				navigation.failed();
				throw failure;
			}
		}
	}

	private void showExamAssetsModeForNewExam() {
		if (!allowExamAssetsTransition()) {
			return;
		}
		clearCorpusDashboardCaptureReturn();
		if (workingSubject == null) {
			showAlert(Alert.AlertType.WARNING, "Exam / Assets", "No Subject is selected.",
					"Select or add a Subject on the Corpus Dashboard first.");
			return;
		}
		if (isWorkingSubjectSnapshotExportRestricted()) {
			showAlert(Alert.AlertType.WARNING, "Exam / Assets", "This Subject is read-only.",
					"New Exams must be created in the " + "authoritative coordinator installation.");
			return;
		}
		try (PerformanceOperation navigation = performanceRecorder.start("examAssets.open.new")) {
			try {
				configureExamAssetsAuthority();
				examAssetsPane.clearCorpusDashboardReturnHandler();
				measureExamAssetsPersistence("examAssets.open.new", navigation.id(),
						() -> examAssetsPane.showForNewExam(workingSubject));
				bindExamAssetsDashboardReturn(this::refreshAndShowCorpusDashboardHome);
				setWorkspaceMode(examAssetsPane);
			} catch (SQLException | IllegalStateException exception) {
				navigation.failed();
				examAssetsPane.clearCorpusDashboardReturnHandler();
				clearCorpusDashboardCaptureReturn();
				showAlert(Alert.AlertType.ERROR, "Exam / Assets", "A new Exam could not be started.",
						exception.getMessage());
			} catch (RuntimeException | Error failure) {
				navigation.failed();
				throw failure;
			}
		}
	}

	private void showExamBuilder(Stage primaryStage, ApplicationConfig config) {
		Subject subject = workingSubject;
		if (!allowProtectedOutput(subject, config, "Exam Builder")) {
			return;
		}
		if (activeAssignmentContext != null || packageImportInProgress || contributionExportRunning
				|| applicationBusyOverlay.isBusy()) {
			showAlert(Alert.AlertType.WARNING, "Exam Builder", "Exam Builder is currently unavailable.",
					"Return to the ordinary Question Bank workspace "
							+ "and complete any active collection or import operation.");
			return;
		}
		SqliteDatabase database = new SqliteDatabase(config.databasePath());
		boolean locallyAuthoritative;
		try {
			locallyAuthoritative = new ContributorCorpusScopeResolver(database).resolve(subject)
					.permitsContributionIncorporation();
		} catch (SQLException failure) {
			showAlert(Alert.AlertType.ERROR, "Exam Builder", "Cannot establish Subject authority.",
					failure.getMessage());
			return;
		}
		CurriculumRepository curriculumRepository = new SqliteCurriculumRepository(database);
		SqliteQuestionRepository questionRepository = new SqliteQuestionRepository(database, performanceRecorder);
		QuestionRetrievalService retrievalService = new QuestionRetrievalService(questionRepository,
				new CurriculumSearchNodeExpansionService(curriculumRepository), performanceRecorder);
		PdfStore pdfStore = createExamPdfStore(config);
		QuestionPreviewService previewService = new QuestionPreviewService(pdfStore, questionExtractor);
		SqliteQuestionOutputApplicabilityRepository outputApplicabilityRepository = new SqliteQuestionOutputApplicabilityRepository(
				database);
		ExamBuilderDraft draft = new ExamBuilderDraft(subject);
		SqliteMockExamStore mockExamStore = new SqliteMockExamStore(database);
		var outputScope = outputScopeLookup(config);

		// Resolve authority afresh for each corpus request and exclude
		// entire multipart Questions containing prohibited constituents.
		Supplier<List<Question>> outputQuestions = () -> {
			ContributorCorpusScope scope = outputScope.apply(subject);
			return scope.selectWholeOutputQuestions(questionRepository.findAll());
		};
		ExamBuilderDialog.CompleteQuestionSelector completeSelector = (owner, section, cohortYear,
				lockedQuestionIds) -> {
			outputScope.apply(subject);
			ExamQuestionSelectionDialog selection = new ExamQuestionSelectionDialog(owner, draft, section,
					curriculumRepository, retrievalService, outputQuestions, previewService,
					outputApplicabilityRepository, performanceRecorder, cohortYear, lockedQuestionIds,
					() -> outputScope.apply(subject));
			return selection.showSelection();
		};

		// Retain the section-only adapter for the existing Exam Builder
		// construction and managed-examination APIs.
		ExamBuilderDialog.AnnualQuestionSelector annualSelector = (owner, section, cohortYear,
				lockedQuestionIds) -> completeSelector.select(owner, section, cohortYear, lockedQuestionIds)
						.filter(ExamSelectionOutcome.Manual.class::isInstance)
						.map(ExamSelectionOutcome.Manual.class::cast).map(ExamSelectionOutcome.Manual::questions);
		ExamBuilderDialog dialog = new ExamBuilderDialog(primaryStage, draft,
				(owner, section) -> annualSelector.select(owner, section, mockExamStore.currentYear(), Set.of()),
				outputQuestions);
		dialog.configureOutputAuthority(() -> {
			ContributorCorpusScope scope = outputScope.apply(subject);
			for (ExamBuilderDraft.Section section : ExamBuilderDraft.Section.values()) {
				if (draft.getQuestions(section).stream().anyMatch(question -> !scope.includesAnswer(question))) {
					throw new IllegalStateException("Retained examination selections are outside current authority.");
				}
			}
		});
		PrintableAssessmentWriter assessmentWriter = new PrintableAssessmentWriter(pdfStore, database,
				() -> outputScope.apply(subject));
		dialog.configureGeneration((settings, plan, destination) -> assessmentWriter.generate(settings, plan,
				PrintableExamFonts.windowsFontDirectory(), destination), config.dataRoot());
		SqlitePortableIdentityRepository identities = new SqlitePortableIdentityRepository(database);
		dialog.configureDraftFiles(new ExamBuilderDraftFile(identities, questionRepository, mockExamStore));
		dialog.configureManagedExams(mockExamStore, locallyAuthoritative, annualSelector);
		dialog.configureCompleteQuestionSelector(completeSelector);
		dialog.showAndWait();
	}

	private void showExportAssignmentContribution(Stage primaryStage, ApplicationConfig config) {
		if (activeAssignmentContext == null) {
			showAlert(Alert.AlertType.WARNING, "Export Assignment Contribution", "No contributor assignment is active.",
					"Activate an installed assignment before " + "exporting its work.");
			return;
		}
		if (contributionExportRunning || contributorRemovalRunning || contributorAssignmentInstallationRequest != 0
				|| contributorAssignmentIssuanceRunning || applicationBusyOverlay.isBusy()
				|| (contributorContextRefreshGeneration != 0L
						&& contributorContextRefreshGeneration == workingSubjectRefreshGeneration)) {
			return;
		}
		if (!allowWorkingSubjectChange()) {
			return;
		}
		var context = activeAssignmentContext;
		UUID assignmentId = context.session().assignmentId();
		long examId = context.session().examLocalId();
		String contributorName = context.session().contributorName();
		Subject subject = context.subject();

		// Resolve the saved-work delta and authoritative Exam
		// identity before requesting an output filename.
		runWorkPackagePreflight("Export Assignment Contribution", () -> {
			SqliteDatabase database = new SqliteDatabase(config.databasePath());
			ContributionExporter exporter = new ContributionExporter(database,
					new ManagedDataLayout(config.dataRoot()));
			exporter.preflight(assignmentId);
			return new SqliteExamWriter(database).findExamsForSubject(subject).stream()
					.filter(exam -> exam.getId() == examId).findFirst()
					.orElseThrow(() -> new SQLException("The assigned Exam could not be found."));
		}, exam -> chooseAssignmentContributionDestination(primaryStage, config, assignmentId, exam, contributorName));
	}

	/**
	 * Exports the accepted Working Subject as an independently validated snapshot.
	 *
	 * <p>
	 * Export performs a consistent read-only SQLite snapshot on a worker thread.
	 * The output is created only outside authoritative managed data directories.
	 */
	private void showExportWorkingSubjectSnapshot(Stage primaryStage, ApplicationConfig config) {
		if (packageImportInProgress || contributorAssignmentInstallationRequest != 0
				|| contributorAssignmentIssuanceRunning || contributionExportRunning || contributorRemovalRunning
				|| applicationBusyOverlay.isBusy()) {
			return;
		}
		if (activeAssignmentContext != null) {
			showAlert(Alert.AlertType.WARNING, "Export Subject Snapshot", "An assignment is active.",
					"Use Export Assignment Contribution for assigned work. "
							+ "Exit assignment mode to export an ordinary " + "Working Subject snapshot.");
			return;
		}
		if (isWorkingSubjectSnapshotExportRestricted()) {
			showAlert(Alert.AlertType.WARNING, "Export Subject Snapshot", "This Subject is not locally authoritative.",
					"Whole-Subject snapshots can be exported only by the "
							+ "installation that maintains the authoritative Subject. "
							+ "Contributor work must be returned using Export Assignment Contribution.");
			return;
		}
		Subject subject = workingSubject;
		if (subject == null) {
			showAlert(Alert.AlertType.WARNING, "Export Subject Snapshot", "No Working Subject is selected.",
					"Select a Subject before exporting.");
			return;
		}
		FileChooser chooser = new FileChooser();
		chooser.setTitle("Export complete Working Subject snapshot");
		chooser.setInitialFileName(SubjectSnapshotFileNames.suggest(subject.getName(), LocalDateTime.now()));
		chooser.getExtensionFilters()
				.add(new FileChooser.ExtensionFilter("ExamWork packages (*.examwork)", "*.examwork"));
		File targetFile = chooser.showSaveDialog(primaryStage);
		if (targetFile == null) {
			return;
		}
		Path target = targetFile.toPath().toAbsolutePath().normalize();
		if (target.startsWith(config.dataRoot().toAbsolutePath().normalize())) {
			showAlert(Alert.AlertType.ERROR, "Export Subject Snapshot",
					"Choose a location outside the application's managed data directory.",
					"Subject snapshots must not be stored among authoritative source files.");
			return;
		}
		Task<ExamWorkManifest> task = new ApplicationBackgroundTask<>(
				() -> new SubjectSnapshotExporter(new SqliteDatabase(config.databasePath()),
						new ManagedDataLayout(config.dataRoot())).export(subject.getId(), target));
		startSubjectSnapshotExport(primaryStage, target, task);
	}

	private void showHelpContents() {
		Window owner = primaryWindow();

		// Help is application documentation rather than mutable workflow state, so
		// each invocation opens a fresh viewer owned by the current application window.
		HelpDialog dialog = new HelpDialog(owner);
		dialog.showAndWait();
	}

	private void showImportedPackageSuccess(String title, String header, String message, ApplicationConfig config,
			IncomingArchiveCleanup.Source source, ExamWorkPackageType type, UUID packageId,
			Callable<String> digestLookup) {
		if (source == null) {
			showAlert(Alert.AlertType.INFORMATION, title, header, message);
			return;
		}
		ButtonType deleteButton = new ButtonType("Delete imported file", ButtonBar.ButtonData.OTHER);
		Alert alert = new Alert(Alert.AlertType.INFORMATION);
		alert.setTitle(title);
		alert.setHeaderText(header);
		alert.setContentText(message + "\n\nImported package:\n" + source.path()
				+ "\n\nWould you like to delete the imported package file?"
				+ "\n\nDeletion is permanent and does not affect the imported data."
				+ "\n\nOnly delete your own copy. Retain the sender's original "
				+ "and any copy required for future reimport.");
		alert.setResizable(true);
		alert.getDialogPane().setPrefWidth(600);
		alert.getButtonTypes().setAll(ButtonType.OK, deleteButton);
		alert.getDialogPane().setId("imported-package-success");
		Button keepButton = (Button) alert.getDialogPane().lookupButton(ButtonType.OK);
		keepButton.setText("Keep file");
		keepButton.setDefaultButton(true);
		keepButton.setCancelButton(true);
		Button deleteAction = (Button) alert.getDialogPane().lookupButton(deleteButton);
		deleteAction.setDefaultButton(false);
		deleteAction.setId("delete-imported-file");

		// Closing or acknowledging the dialog must not delete the file.
		if (alert.showAndWait().orElse(ButtonType.OK) == deleteButton) {
			startImportedArchiveCleanup(config, source, type, packageId, digestLookup);
		}
	}

	private void showImportWorkPackage(Stage primaryStage, ApplicationConfig config, ExamWorkPackageType expectedType) {
		if (isWorkPackageImportBusy()) {
			return;
		}
		if (expectedType == ExamWorkPackageType.CONTRIBUTION) {

			// Availability may have changed since the Import menu was
			// displayed. Recheck before opening the native file chooser.
			updateProtectedOperationActions();
			if (contributionImportMenuItem == null || contributionImportMenuItem.isDisable()) {
				return;
			}
		}
		if (!allowWorkingSubjectChange()) {
			return;
		}
		String title = WorkPackageImportRoute.title(expectedType);
		FileChooser chooser = new FileChooser();
		chooser.setTitle(title);
		chooser.getExtensionFilters()
				.add(new FileChooser.ExtensionFilter("ExamWork packages (*.examwork)", "*.examwork"));
		File selected = chooser.showOpenDialog(primaryStage);
		if (selected == null) {
			return;
		}
		startWorkPackageImport(primaryStage, config, selected.toPath().toAbsolutePath().normalize(), expectedType);
	}

	private void showLatestPerformanceReport() {
		Path report = PerformanceLatestReport.latestReportPath(ApplicationPaths.diagnosticsDirectory());
		if (!Files.isRegularFile(report)) {
			showAlert(Alert.AlertType.INFORMATION, "Performance Report", "No performance report is available yet.",
					"Enable performance diagnostics in Options, restart, and close a normal session. "
							+ "A report is generated automatically after completed sessions are published.\n\n"
							+ "Expected report location:\n" + report);
			return;
		}
		try {
			getHostServices().showDocument(report.toUri().toASCIIString());
		} catch (RuntimeException failure) {
			showAlert(Alert.AlertType.ERROR, "Performance Report", "Could not open the report in the browser.",
					"Open the following file manually:\n" + report + "\n\n" + failureMessage(failure));
		}
	}

	private void showLegacyQuestionImportFromExamAssets() {
		if (!legacyImportEnabled || !allowExamAssetsTransition()) {
			return;
		}
		if (isWorkingSubjectSnapshotExportRestricted()) {
			showAlert(Alert.AlertType.WARNING, "Legacy Question Import", "This Subject is read-only.",
					"Legacy imports must be performed in the " + "authoritative coordinator installation.");
			return;
		}

		// Exam Assets remains the authoritative structural workspace.
		importLegacyQuestionMetadata(primaryStage(), applicationConfig, false);
	}

	private void showLegacyQuestionImportResult(LegacyQuestionImportResult importResult) {
		String message = """
				Questions imported: %d
				Questions already present: %d
				Answers imported: %d
				""".formatted(importResult.insertedQuestions(), importResult.existingQuestions(),
				importResult.insertedAnswers());

		// Exam and booklet structure is now managed exclusively by Exam/Assets and is
		// therefore deliberately absent from the legacy-import result count.
		showAlert(Alert.AlertType.INFORMATION, "Legacy Question Import", "Legacy Question metadata imported.", message);
	}

	private void showMappedLegacyImportStillIncomplete(List<LegacyMappedBookletRequirement> missing,
			List<String> problems) {
		StringBuilder message = new StringBuilder();
		if (!missing.isEmpty()) {
			message.append("The following workbook Papers are not linked:\n");
			for (LegacyMappedBookletRequirement requirement : missing) {
				message.append("\n• %s / %d / %s / %s".formatted(requirement.identity().providerName(),
						requirement.key().year(), requirement.identity().examName(), requirement.bookletName()));
			}
		}
		if (!problems.isEmpty()) {
			if (!message.isEmpty()) {
				message.append("\n\n");
			}
			message.append("Other booklet requirements:\n");
			for (String problem : problems) {
				message.append("\n• ").append(problem);
			}
		}
		message.append("\n\nSelect the correct Exam in Exam/Assets. " + "Use Add Question Booklet for a missing PDF, "
				+ "or save a legacy Paper link on an existing booklet. "
				+ "Remove unexpected extra booklets if necessary. " + "Then choose Recheck and Import.");
		showAlert(Alert.AlertType.WARNING, "Legacy Question Import", "Import not ready — booklet requirements remain.",
				message.toString());
	}

	private void showNewCurriculumAuthoring(Stage primaryStage, ApplicationConfig config, Subject subject) {
		if (workingSubject == null || subject.getId() != workingSubject.getId()
				|| !allowCurriculumModification("Curriculum Authoring")) {
			return;
		}
		SqliteDatabase database = new SqliteDatabase(config.databasePath());
		SqliteCurriculumWriter curriculumWriter = new SqliteCurriculumWriter(database);
		CurriculumDraftLoader draftLoader = new CurriculumDraftLoader(
				new SqliteCurriculumAuthoringRepository(database));
		CurriculumAuthoringCreationService creationService = new CurriculumAuthoringCreationService(
				new SqliteCurriculumImporter(database, curriculumWriter), draftLoader);

		// Dashboard + means add a new curriculum to the already-selected Subject. It
		// therefore skips the separate Open Existing/New Curriculum chooser.
		CurriculumAuthoringSession session = createNewCurriculum(primaryStage, subject, creationService);
		if (session == null) {
			return;
		}
		openCurriculumAuthoringWindow(primaryStage, config, database, session);
	}

	private void showNewSubjectSnapshotApproval(Stage primaryStage, ApplicationConfig config, Path incomingArchive,
			SubjectSnapshotIntakePreview.Inspection inspection) {
		Alert confirmation = new Alert(Alert.AlertType.CONFIRMATION);
		confirmation.initOwner(primaryStage);
		confirmation.setTitle("Import Subject Snapshot");
		confirmation.setHeaderText("Import " + inspection.fingerprint().subjectName());
		confirmation.getDialogPane().setId("subject-snapshot-import-confirmation");
		confirmation.setContentText("""
				This Subject will be imported as a new read-only Subject.

				Syllabus versions: %d
				Curriculum nodes: %d
				Curriculum mappings: %d
				Exams: %d
				Question booklets: %d
				Answer booklets: %d
				Questions: %d
				Answers: %d
				Shared contexts: %d
				Assets: %d

				The originating installation remains authoritative.
				Existing Subjects will not be changed.

				A verified full backup will be created automatically
				before the import.
				""".formatted(inspection.count("SYLLABUS_VERSION"), inspection.count("CURRICULUM_NODE"),
				inspection.count("CURRICULUM_MAPPING"), inspection.count("EXAM"), inspection.count("EXAM_BOOKLET"),
				inspection.count("ANSWER_FILE"), inspection.count("QUESTION"), inspection.count("ANSWER"),
				inspection.count("SHARED_QUESTION_CONTEXT"), inspection.assets().references().size()));
		confirmation.setResizable(true);
		confirmation.getDialogPane().setPrefWidth(520);
		ButtonType importButton = new ButtonType("Import Subject", ButtonBar.ButtonData.OK_DONE);
		confirmation.getButtonTypes().setAll(importButton, ButtonType.CANCEL);
		if (confirmation.showAndWait().orElse(ButtonType.CANCEL) != importButton) {
			packageImportInProgress = false;
			return;
		}
		startNewSubjectSnapshotInstallation(primaryStage, config, incomingArchive, inspection);
	}

	private void showOptions(Stage primaryStage, ApplicationConfig config) {
		boolean currentDiagnosticsPreference;
		try {
			currentDiagnosticsPreference = PerformanceDiagnosticsPreferences.load(applicationPropertiesFile);
		} catch (IOException exception) {
			showAlert(Alert.AlertType.ERROR, "Options", "Could not read the application options.",
					failureMessage(exception));
			return;
		}
		OptionsDialog dialog = new OptionsDialog(primaryStage, config.dataRoot(), currentDiagnosticsPreference,
				subjectDeletionEnabled, legacyImportEnabled, examDeletionEnabled);
		Optional<ButtonType> result = dialog.showAndWait();
		if (result.isEmpty() || result.get().getButtonData() != ButtonBar.ButtonData.OK_DONE) {
			return;
		}
		try {
			Path dataRoot = dialog.getDataRoot();
			boolean diagnosticsEnabled = dialog.isPerformanceDiagnosticsEnabled();
			boolean dataRootChanged = !dataRoot.equals(config.dataRoot());
			boolean diagnosticsChanged = diagnosticsEnabled != currentDiagnosticsPreference;
			if (dialog.isLegacyImportEnabled() != legacyImportEnabled) {
				LegacyImportPreferences.save(applicationPropertiesFile, dialog.isLegacyImportEnabled());
				legacyImportEnabled = dialog.isLegacyImportEnabled();
				examAssetsPane.setLegacyImportEnabled(legacyImportEnabled);
			}
			setSubjectDeletionEnabled(dialog.isSubjectDeletionEnabled());
			setExamDeletionEnabled(dialog.isExamDeletionEnabled());
			if (!dataRootChanged && !diagnosticsChanged) {
				return;
			}
			String reason = dataRootChanged ? "Application data location or options changed."
					: "Performance diagnostics setting changed.";
			boolean restart = showRestartRequiredChoice(primaryStage, reason, """
					Exam Question Bank must complete its normal shutdown
					before these changes take effect.

					Choose Restart Now to reopen with the updated options,
					or Exit to close the application.
					""");
			Runnable completionAction = restart ? applicationRestartAction : applicationExitAction;
			requestApplicationShutdown(primaryStage,
					() -> completeOptionsChange(dataRoot, dataRootChanged, diagnosticsEnabled, completionAction));
		} catch (IOException exception) {
			showAlert(Alert.AlertType.ERROR, "Options", "Could not save the application options.",
					failureMessage(exception));
		} catch (IllegalArgumentException exception) {
			showAlert(Alert.AlertType.ERROR, "Options", "The data location is invalid.", exception.getMessage());
		}
	}

	private void showPreparedRevisionSelection(Stage primaryStage, ApplicationConfig config,
			RevisionExportPresentation presentation, String title, RevisionSelectionSnapshot snapshot,
			long openingGeneration) {
		Subject subject = snapshot.getSubject();
		RevisionExportDialog dialog = new RevisionExportDialog(primaryStage, presentation, subject,
				_ -> snapshot.getSelectableNodes(), (_, ids) -> snapshot.isDescriptorGroupingAvailable(ids));
		Optional<ButtonType> result = dialog.showAndWait();
		if (result.isEmpty() || result.get().getButtonData() != ButtonBar.ButtonData.OK_DONE) {
			return;
		}
		if (openingGeneration != protectedOperationGeneration || !Objects.equals(subject, workingSubject)) {
			showAlert(Alert.AlertType.WARNING, title, "Workspace context changed.", "Reopen the export dialog.");
			return;
		}
		Path destinationParent = dialog.getDestinationParent();
		RevisionGroupingMode groupingMode = dialog.getGroupingMode();
		Set<Long> selectedNodeIds = dialog.getSelectedCurriculumNodeIds();
		if (destinationParent == null || groupingMode == null || selectedNodeIds.isEmpty()) {
			return;
		}

		// The selector snapshot is not used as export authority.
		// Every output service rebuilds its own fresh corpus.
		switch (presentation) {
		case HTML -> startRevisionExport(primaryStage, config, subject,
				revisionOutputDestination(destinationParent, subject, "-revision", ""), groupingMode, selectedNodeIds);
		case SCORM -> startScormExport(primaryStage, config, subject,
				revisionOutputDestination(destinationParent, subject, "-revision-scorm", ".zip"), groupingMode,
				selectedNodeIds);
		case PDF -> startRevisionPdfExport(primaryStage, config, subject,
				revisionOutputDestination(destinationParent, subject, "-revision", ".pdf"), groupingMode,
				selectedNodeIds);
		}
	}

	private void showQuestionSearch(Stage primaryStage, ApplicationConfig config) {

		// Ordinary Search uses the same fresh operational corpus policy as Dashboard
		// inspection.
		showQuestionSearch(primaryStage, config, QuestionSearchNarrowing.unrestricted());
	}

	private void showQuestionSearch(Stage primaryStage, ApplicationConfig config,
			QuestionSearchNarrowing searchNarrowing) {
		Objects.requireNonNull(searchNarrowing, "searchNarrowing");
		if (workingSubject == null) {

			// Search is scoped to the authoritative application Working Subject.
			// Prevent the menu action from constructing a subject-less Search dialog.
			showAlert(Alert.AlertType.WARNING, "Search Questions", "No Working Subject is selected.",
					"Select a Working Subject before searching Questions.");
			return;
		}
		SqliteDatabase database = new SqliteDatabase(config.databasePath());
		CurriculumRepository curriculumRepository = new SqliteCurriculumRepository(database);
		SqliteQuestionRepository questionRepository = new SqliteQuestionRepository(database, performanceRecorder);
		QuestionRetrievalService retrievalService = new QuestionRetrievalService(questionRepository,
				new CurriculumSearchNodeExpansionService(curriculumRepository), performanceRecorder);
		QuestionPreviewService previewService = new QuestionPreviewService(createExamPdfStore(config),
				questionExtractor);
		LegacyQuestionMetadataService metadataService = new LegacyQuestionMetadataService(database);
		SqliteQuestionOutputApplicabilityRepository outputApplicabilityRepository = new SqliteQuestionOutputApplicabilityRepository(
				database);
		ContributorCorpusScopeResolver scopeResolver = new ContributorCorpusScopeResolver(database);
		Supplier<ContributorCorpusScope> scopeSupplier = () -> {
			try {
				return scopeResolver.resolve(workingSubject);
			} catch (SQLException failure) {
				throw new IllegalStateException("Question Search authority could not be resolved.", failure);
			}
		};
		ContributorCorpusScope scope;
		try {
			scope = scopeResolver.resolve(workingSubject);
		} catch (SQLException failure) {
			showAlert(Alert.AlertType.ERROR, "Search Questions", "Question Search authority could not be established.",
					failureMessage(failure));
			return;
		}

		// Search inherits the authoritative workspace Working Subject. Dashboard launch
		// may additionally constrain that same Search to one Exam or booklet.
		QuestionSearchDialog dialog = new QuestionSearchDialog(primaryStage, workingSubject, curriculumRepository,
				retrievalService, questionRepository::findAll, previewService, outputApplicabilityRepository,
				questionRepository::updateClassification, searchNarrowing, performanceRecorder, scopeSupplier);
		try {
			Set<Long> assignedExamIds = new SqliteCoordinatorExamLockRepository(database)
					.findForSubject(workingSubject.getId()).keySet();
			if (scope.context() == ContributorCorpusScope.Context.CONTRIBUTOR) {
				long assignedExamId = scope.visibleExamIds().iterator().next();
				var baselineIdentities = new ContributorBaselineIdentityResolver(database);
				Set<Long> baselineQuestionIds = baselineIdentities.resolve(scope.assignmentId(), EntityType.QUESTION);
				Set<Long> baselineAnswerIds = baselineIdentities.resolve(scope.assignmentId(), EntityType.ANSWER);

				// Each predicate protects its own entity type.
				// Records belonging to other Exams remain read-only.
				dialog.setReadOnlyQuestionPredicate(question -> question.getExam().getId() != assignedExamId
						|| baselineQuestionIds.contains(question.getId()));
				dialog.setReadOnlyAnswerPredicate(question -> question.getExam().getId() != assignedExamId
						|| !question.hasAnswer() || baselineAnswerIds.contains(question.getAnswer().getId()));
			} else {
				dialog.setReadOnlyQuestionPredicate(
						question -> scope.context() != ContributorCorpusScope.Context.COORDINATOR
								|| assignedExamIds.contains(question.getExam().getId()));
			}
		} catch (SQLException | IOException failure) {
			dialog.dispose();
			showAlert(Alert.AlertType.ERROR, "Search Questions",
					"Question editing permissions could not be established.", failureMessage(failure));
			return;
		}
		showQuestionSearchDialog(primaryStage, dialog, curriculumRepository, metadataService);
	}

	private void showQuestionSearchDialog(Stage primaryStage, QuestionSearchDialog dialog,
			CurriculumRepository curriculumRepository, LegacyQuestionMetadataService metadataService) {
		Optional<QuestionSearchDialog.EditRequest> result = dialog.showAndWait();
		if (result.isEmpty()) {
			boolean dashboardRefreshRequired = dialog.consumePersistedClassificationChange();
			dialog.dispose();
			questionCapturePane.clearSaveStatus();

			// Inline Search classification changes alter Dashboard descriptor coverage.
			// Refresh the retained Dashboard generation only when Search actually persisted
			// a
			// change; an unchanged Search session requires no persistence work on close.
			if (dashboardRefreshRequired) {
				refreshCorpusDashboardHome(-1L);
			}
			return;
		}
		QuestionSearchDialog.EditRequest request = result.get();
		Question question = request.question();
		if (request.target() == QuestionSearchDialog.EditTarget.METADATA) {
			editQuestionMetadata(primaryStage, dialog, question, curriculumRepository, metadataService);
			return;
		}
		if (request.target() == QuestionSearchDialog.EditTarget.SPLIT) {
			startQuestionSplitFromSearch(primaryStage, dialog, question, curriculumRepository, metadataService);
			return;
		}
		if (request.target() == QuestionSearchDialog.EditTarget.SHARED_CONTEXT) {
			if (!question.hasSharedContext()) {
				correctMissingSharedContextFromSearch(primaryStage, dialog, question, curriculumRepository,
						metadataService);
				return;
			}

			// Retain the established recapture workflow for
			// Questions that already possess Shared Context.
			boolean correctionStarted = questionCapturePane.recaptureSharedContext(question, () -> {
				pdfWorkspace.closeExamPdf();
				resumeSearchAfterEdit(primaryStage, dialog, question.getId(), curriculumRepository, metadataService);
			});
			if (!correctionStarted) {
				showQuestionSearchDialog(primaryStage, dialog, curriculumRepository, metadataService);
				return;
			}
			showSearchQuestionCaptureWorkspace(question);
			return;
		}
		if (request.target() == QuestionSearchDialog.EditTarget.QUESTION) {
			boolean editingStarted = questionCapturePane.editQuestion(question, () -> {

				// Search temporarily opened this Question's Exam PDF for editing. Save and
				// Cancel both release it before Search becomes active again.
				pdfWorkspace.closeExamPdf();
				resumeSearchAfterEdit(primaryStage, dialog, question.getId(), curriculumRepository, metadataService);
			});
			if (!editingStarted) {
				showQuestionSearchDialog(primaryStage, dialog, curriculumRepository, metadataService);
				return;
			}

			// The edit state and source PDF are ready. Mount the Question editor with the
			// selected Question's Exam/booklet shown only as informational context.
			showSearchQuestionCaptureWorkspace(question);
			focusStoredQuestionRegions(question);
			return;
		}

		// Search editing is not a Dashboard missing-Answer queue, so discard any
		// Dashboard-specific Exam scope before selecting this exact persisted Answer.
		answerCapturePane.setExamScope(null);
		boolean editingStarted = answerCapturePane.editAnswer(question, () -> {

			// The Answer PDF was opened for this temporary edit. It must not remain
			// active after either Save or Cancel.
			pdfWorkspace.closeAnswerPdf();
			resumeSearchAfterEdit(primaryStage, dialog, question.getId(), curriculumRepository, metadataService);
		});
		if (!editingStarted) {
			showQuestionSearchDialog(primaryStage, dialog, curriculumRepository, metadataService);
			return;
		}

		// Existing Answer regions have now been loaded into edit state. Expose that
		// state with the selected Question's Exam/booklet as read-only context.
		showSearchAnswerCaptureWorkspace(question);
	}

	private void showResourceCloseFailure(Throwable failure) {

		// This alert uses the application-level alert helper, so no separate owner
		// Stage needs to be threaded through the shutdown path.
		showAlert(Alert.AlertType.ERROR, "Exit", "The application could not close its active resources.",
				failureMessage(failure));
	}

	private boolean showRestartRequiredChoice(Stage primaryStage, String header, String content) {
		ButtonType restartButton = new ButtonType("Restart Now", ButtonBar.ButtonData.OK_DONE);
		ButtonType exitButton = new ButtonType("Exit", ButtonBar.ButtonData.NO);
		Alert alert = new Alert(Alert.AlertType.CONFIRMATION);
		alert.initOwner(primaryStage);
		alert.setTitle("Restart Required");
		alert.setHeaderText(header);
		String displayedContent = content;
		if (!applicationRestartService.isRestartSupported()) {
			displayedContent += """

					Automatic restart is unavailable in this development run.
					If Restart Now is chosen, the application will close and must be started manually.
					""";
		}
		alert.setContentText(displayedContent);
		alert.getButtonTypes().setAll(restartButton, exitButton);

		// Closing the prompt is equivalent to Exit. Once the current data session has
		// been deliberately invalidated, continuing in that session is not offered.
		return alert.showAndWait().orElse(exitButton) == restartButton;
	}

	private void showRetentionWarning(Stage primaryStage, Throwable failure) {
		Alert alert = new Alert(Alert.AlertType.WARNING);
		alert.initOwner(primaryStage);
		alert.setTitle("Automatic Backup");
		alert.setHeaderText("The automatic backup was created, but old backups could not be removed.");
		alert.setContentText(failureMessage(failure));
		alert.showAndWait();
	}

	private void showRevisionExportDialog(Stage primaryStage, ApplicationConfig config) {
		if (revisionExportRunning) {
			return;
		}
		showRevisionSelectionDialog(primaryStage, config, RevisionExportPresentation.HTML, "Export Revision HTML");
	}

	private void showRevisionExportSuccess(RevisionExportResult result) {
		showAlert(Alert.AlertType.INFORMATION, "Export Revision HTML", "Revision website exported successfully.",
				revisionExportSuccessMessage("Export location:", result.getDestination(), result.getStatistics()));
	}

	private void showRevisionPdfExportDialog(Stage primaryStage, ApplicationConfig config) {
		if (revisionPdfExportRunning) {
			return;
		}
		showRevisionSelectionDialog(primaryStage, config, RevisionExportPresentation.PDF, "Export Revision PDF");
	}

	private void showRevisionSelectionDialog(Stage primaryStage, ApplicationConfig config,
			RevisionExportPresentation presentation, String title) {
		Subject subject = workingSubject;
		if (subject == null) {
			showAlert(Alert.AlertType.WARNING, title, "Output is unavailable in the current context.",
					"Select a Working Subject before starting output.");
			return;
		}
		long request = applicationBusyOverlay.begin("Preparing revision curriculum...");
		if (request == 0) {
			return;
		}
		long openingGeneration = protectedOperationGeneration;
		PerformanceOperation operation = performanceRecorder.start("revision.selector.prepare");
		try {
			RevisionCorpusBuilder builder = createRevisionCorpusBuilder(config);
			Task<RevisionSelectionSnapshot> task = new ApplicationBackgroundTask<>(() -> {
				try (PerformanceOperation worker = performanceRecorder.start("revision.selector.prepare.work",
						operation.id())) {
					try {
						RevisionSelectionSnapshot snapshot = new RevisionSelectionSnapshot(builder.build(subject));
						worker.resultCount(snapshot.getSelectableNodes().size());
						return snapshot;
					} catch (RuntimeException | Error failure) {
						worker.failed();
						throw failure;
					}
				}
			});
			task.setOnSucceeded(_ -> {
				boolean current = applicationBusyOverlay.owns(request)
						&& openingGeneration == protectedOperationGeneration && Objects.equals(subject, workingSubject);
				applicationBusyOverlay.finish(request);
				if (!current) {
					operation.failed();
					operation.close();
					return;
				}
				RevisionSelectionSnapshot snapshot = task.getValue();
				operation.resultCount(snapshot.getSelectableNodes().size());
				operation.close();

				// Publish the prepared metadata only on the JavaFX thread.
				// Checkbox changes consult this snapshot, not the database.
				showPreparedRevisionSelection(primaryStage, config, presentation, title, snapshot, openingGeneration);
			});
			task.setOnFailed(_ -> {
				boolean current = applicationBusyOverlay.owns(request)
						&& openingGeneration == protectedOperationGeneration && Objects.equals(subject, workingSubject);
				applicationBusyOverlay.finish(request);
				operation.failed();
				operation.close();
				if (current) {
					showAlert(Alert.AlertType.ERROR, title, "Revision export is not available.",
							"The Working Subject " + subject.getName() + ":\n\n" + failureMessage(task.getException()));
				}
			});
			task.setOnCancelled(_ -> {
				applicationBusyOverlay.finish(request);
				operation.failed();
				operation.close();
			});
			Thread worker = new Thread(task, "revision-selector-prepare");
			worker.setDaemon(true);
			worker.start();
		} catch (RuntimeException | Error failure) {
			applicationBusyOverlay.finish(request);
			operation.failed();
			operation.close();
			showAlert(Alert.AlertType.ERROR, title, "Revision export is not available.", failureMessage(failure));
		}
	}

	private void showScormExportDialog(Stage primaryStage, ApplicationConfig config) {
		if (scormExportRunning) {
			return;
		}
		showRevisionSelectionDialog(primaryStage, config, RevisionExportPresentation.SCORM, "Export Revision SCORM");
	}

	private void showScormExportSuccess(ScormExportResult result) {
		showAlert(Alert.AlertType.INFORMATION, "Export Revision SCORM", "SCORM package exported successfully.",
				revisionExportSuccessMessage("SCORM ZIP:", result.getDestination(), result.getStatistics()));
	}

	private void showSearchAnswerCaptureWorkspace(Question question) {
		if (question == null) {
			throw new NullPointerException("question");
		}

		// Search has already selected the exact persisted Answer being edited. Mount
		// only the Answer controls without replacing that edit state.
		setCaptureWorkspaceSectionVisibility(false, false, true);
		setWorkspaceMode(captureWorkspaceModePane);
		showSearchCaptureContext(question);
	}

	private void showSearchCaptureContext(Question question) {
		if (question == null) {
			throw new NullPointerException("question");
		}

		// Search correction is bound to the selected persisted Question. Its source
		// Exam/booklet is informative context, not a navigation choice.
		setActiveExamBookletContext(question.getBooklet());
		changeExamAssetsButton.setVisible(false);
		changeExamAssetsButton.setManaged(false);
	}

	private void showSearchQuestionCaptureWorkspace(Question question) {
		if (question == null) {
			throw new NullPointerException("question");
		}

		// Question corrections establish their own classification and capture state
		// before this transition. Mount that prepared state without altering it.
		setCaptureWorkspaceSectionVisibility(true, true, false);
		setWorkspaceMode(captureWorkspaceModePane);
		showSearchCaptureContext(question);
	}

	private void showStage(Stage primaryStage, BorderPane root) {

		// The existing application BorderPane is preserved as
		// the content beneath one window-wide overlay.
		applicationBusyOverlay = new ApplicationBusyOverlay(root);
		Scene scene = new Scene(applicationBusyOverlay, SCENE_WIDTH, SCENE_HEIGHT);
		SaveShortcut.setPreferredScope(scene, () -> preferredCaptureSaveScope(scene));
		primaryStage.setTitle("Exam Question Bank");
		primaryStage.setScene(scene);
		primaryStage.show();
	}

	private void showStartupError(String title, String message) {
		showAlert(Alert.AlertType.ERROR, title, "The application could not start.", message);
	}

	private void showSubjectRefreshApproval(Stage primaryStage, ApplicationConfig config, Path incomingArchive,
			SubjectSnapshotIntakePreview.RefreshReview review) {
		if (activeAssignmentContext != null) {
			packageImportInProgress = false;
			showAlert(Alert.AlertType.WARNING, "Import Subject Snapshot", "A contributor assignment is active.",
					"A Subject snapshot cannot be refreshed while working " + "on an active contributor assignment.");
			return;
		}
		SubjectRefreshReviewDialog confirmation = new SubjectRefreshReviewDialog(primaryStage, review);
		if (confirmation.showAndWait().orElse(ButtonType.CANCEL) != SubjectRefreshReviewDialog.APPROVE) {
			packageImportInProgress = false;
			return;
		}

		// Approval still operates on the exact original plan.
		SubjectRefreshPlan.Approval approval = review.plan()
				.approve("Authoritative Subject refresh explicitly approved " + "through Import Subject Snapshot.");
		startSubjectSnapshotRefreshInstallation(primaryStage, config, incomingArchive, approval);
	}

	private void showVersionInformation(ApplicationConfig config) {
		String applicationVersion = applicationVersion();
		String javaVersion = System.getProperty("java.version", "Unknown");
		String javaFxVersion = System.getProperty("javafx.runtime.version", "Unknown");
		String operatingSystem = System.getProperty("os.name", "Unknown") + " " + System.getProperty("os.version", "");
		String sqliteVersion = "Unknown";
		try {
			SqliteDatabase database = new SqliteDatabase(config.databasePath());
			sqliteVersion = database.sqliteVersion();
		} catch (SQLException e) {
			sqliteVersion = "Unavailable";
		}
		String information = """
				Application: Exam Question Bank
				Version: %s
				Java: %s
				JavaFX: %s
				Operating system: %s
				SQLite: %s
				Database schema: %d
				""".formatted(applicationVersion, javaVersion, javaFxVersion, operatingSystem.trim(), sqliteVersion,
				SqliteDatabase.latestSchemaVersion());
		Alert alert = new Alert(Alert.AlertType.INFORMATION);
		alert.setTitle("Version Information");
		alert.setHeaderText("Exam Question Bank");
		alert.setContentText(information);
		alert.showAndWait();
	}

	private void showWorkingSubjectInDashboard() {
		if (workingSubjectContext == null) {
			return;
		}
		curriculumSelectorPane.setSyllabusContextLocked(false);
		curriculumSelectorPane.setSubjectEditingEnabled(activeAssignmentContext == null);

		// Transfer the selector only when navigation genuinely
		// changes its parent. Repeated Dashboard refreshes must
		// not remove and reinsert an already mounted control.
		if (workingSubjectContext.getParent() != corpusDashboardSubjectHost) {
			workspaceSubjectHost.getChildren().remove(workingSubjectContext);
			corpusDashboardSubjectHost.getChildren().setAll(workingSubjectContext);
		}
	}

	private void showWorkingSubjectInWorkspace() {
		if (workingSubjectContext == null) {
			return;
		}

		// Specialised work displays the same Subject context but provides no Subject
		// selector and no Subject-creation action.
		curriculumSelectorPane.setSubjectEditingEnabled(false);
		corpusDashboardSubjectHost.getChildren().remove(workingSubjectContext);
		workspaceSubjectHost.getChildren().setAll(workingSubjectContext);
	}

	private void showWorkspaceBusy(String message) {
		if (applicationBusyOverlay == null) {
			throw new IllegalStateException("Application busy overlay is not initialised");
		}

		// A second request cannot take ownership while the
		// first operation still controls the application.
		applicationBusyOverlay.begin(message);
	}

	private void startApplication(Stage primaryStage, ApplicationConfig config) throws SQLException {
		legacyImportEnabled = false;
		try {
			legacyImportEnabled = LegacyImportPreferences.load(applicationPropertiesFile);
		} catch (IOException | RuntimeException failure) {
			System.err.println("Could not read legacy Excel import preference: " + failure.getClass().getSimpleName());
		}
		boolean diagnosticsPreference = false;
		try {
			diagnosticsPreference = PerformanceDiagnosticsPreferences.load(applicationPropertiesFile);
		} catch (IOException | RuntimeException failure) {
			System.err.println(
					"Could not read performance diagnostics preference: " + failure.getClass().getSimpleName());
		}
		performanceRecorder = PerformanceRecorder.fromSystemProperties(ApplicationPaths.diagnosticsDirectory(),
				diagnosticsPreference);
		if (performanceRecorder.isEnabled()) {
			try {
				performanceRuntimeSampler = new PerformanceRuntimeSampler(performanceRecorder);
				performanceRuntimeSampler.start();
				performanceFxStallProbe = new PerformanceFxStallProbe(performanceRecorder);
				performanceFxStallProbe.start();
			} catch (RuntimeException diagnosticsFailure) {
				System.err.println(
						"Runtime diagnostics initialisation failed: " + diagnosticsFailure.getClass().getSimpleName());
			}
		}
		if (performanceRecorder.isEnabled()) {
			try {
				PerformanceCorpusCheckpointRecorder checkpoints = new PerformanceCorpusCheckpointRecorder(
						ApplicationPaths.diagnosticsDirectory(), config.databasePath(),
						performanceRecorder.sessionId());
				checkpoints.start();
				performanceCorpusCheckpointRecorder = checkpoints;

				// Capture this session's identity before the recovery
				// thread starts. It must remain protected from pruning.
				UUID protectedSession = performanceRecorder.sessionId();
				Thread recovery = new Thread(() -> {
					Path diagnosticsRoot = ApplicationPaths.diagnosticsDirectory();
					try {
						new PerformanceHistoryPublisher().recoverCompletedSessions(diagnosticsRoot, "unknown");

						// Raw-session retention remains an explicit opt-in, never automatic by default.
						if (Boolean.getBoolean("eqb.performance.rawRetention.enabled")) {
							PerformanceRawRetention.Result result = new PerformanceRawRetention().enforce(
									diagnosticsRoot, PerformanceRawRetention.DEFAULT_MAX_RAW_BYTES, protectedSession,
									true);
							if (!result.lockAcquired()) {
								System.err.println("Performance retention skipped: another instance holds the lock");
							} else if (result.deletedSessions() > 0) {
								System.out.println("Performance raw sessions pruned: " + result.deletedSessions());
							}
						}
					} catch (IOException | RuntimeException failure) {
						System.err.println("Performance history recovery or retention failed: "
								+ failure.getClass().getSimpleName());
					} finally {

						// Retry any shutdown report refresh that could not complete before exit.
						try {
							new PerformanceLatestReport().refresh(diagnosticsRoot);
						} catch (IOException | RuntimeException failure) {
							System.err.println("Automatic performance report recovery failed: "
									+ failure.getClass().getSimpleName());
						}
					}
				}, "eqb-performance-history-recovery");
				recovery.setDaemon(true);
				recovery.start();
			} catch (RuntimeException diagnosticFailure) {
				System.err.println("Performance checkpoint initialisation failed: "
						+ diagnosticFailure.getClass().getSimpleName());
			}
		}
		try (PerformanceOperation operation = performanceRecorder.start("application.startup")) {
			try {
				applicationConfig = config;
				curriculumSelectionModel = new CurriculumSelectionModelFactory().create(config);
				SqliteDatabase database = new SqliteDatabase(config.databasePath());
				contributorAssignments = new SqliteContributorAssignmentSessionRepository(database);
				contributorAssignmentResolver = new ContributorAssignmentDashboardContextResolver(database);

				// Read the selected assignment before constructing Dashboard state.
				// An ordinary database returns empty and behaves as before.
				activeAssignmentContext = contributorAssignmentResolver.active().orElse(null);
				configureShutdown(config);
				initialiseCaptureWorkflow(primaryStage, config, database);
				configurePdfWorkspace();
				configurePrimaryStage(primaryStage, config);
				restoreContributorAssignmentAtStartup();
				refreshContributorAssignmentToolbar();
			} catch (SQLException | RuntimeException | Error failure) {
				operation.failed();
				throw failure;
			}
		}
	}

	private void startAssignmentContributionExport(Stage primaryStage, ApplicationConfig config, UUID assignmentId,
			Path destination) {
		if (contributionExportRunning || contributorRemovalRunning || (contributorContextRefreshGeneration != 0L
				&& contributorContextRefreshGeneration == workingSubjectRefreshGeneration)) {
			return;
		}
		contributionExportRunning = true;
		updateContributorAssignmentActions();
		Task<ExamWorkManifest> task = new ApplicationBackgroundTask<>(() -> {
			ContributionExporter exporter = new ContributionExporter(new SqliteDatabase(config.databasePath()),
					new ManagedDataLayout(config.dataRoot()));

			// Preserve the exporter's consistent snapshot,
			// publication validation and durable return ledger.
			return exporter.export(assignmentId, destination);
		});
		Alert progress = new Alert(Alert.AlertType.INFORMATION);
		progress.initOwner(primaryStage);
		progress.setTitle("Export Assignment Contribution");
		progress.setHeaderText("Preparing validated assignment changes");
		progress.setContentText(
				"The return is prepared from saved contributor work. " + "No master database is modified.");
		progress.getDialogPane().setGraphic(new ProgressIndicator(ProgressIndicator.INDETERMINATE_PROGRESS));

		// Hiding progress does not interrupt durable publication.
		progress.getButtonTypes().setAll(new ButtonType("Hide", ButtonBar.ButtonData.CANCEL_CLOSE));
		task.setOnSucceeded(_ -> {
			progress.close();

			// Publication has recorded detached terminal evidence and disposed the
			// submitted live corpus. Select the next eligible assignment and refresh
			// the complete application context before releasing controls.
			refreshAfterContributorAssignmentClosed(failure -> {
				contributionExportRunning = false;
				updateContributorAssignmentActions();
				if (failure != null && !(failure instanceof CancellationException)) {
					showAlert(Alert.AlertType.WARNING, "Contribution Exported",
							"The contribution was exported, but the " + "Dashboard could not refresh.",
							failureMessage(failure) + "\n\nDestination: " + destination
									+ "\nRetain the exported package.");
					return;
				}
				showAlert(Alert.AlertType.INFORMATION, "Assignment Contribution Submitted",
						"The contribution package was created and validated.",
						"Destination: " + destination + "\n\nSend this package to the coordinator."
								+ "\nThe local assignment working copy has been removed and is no longer "
								+ "available for capture."
								+ "\nRetain the original file in case it must be sent again.");
			});
		});
		task.setOnFailed(_ -> {
			progress.close();
			recoverAssignmentContributionExportFailure(config, assignmentId, destination, task.getException());
		});
		task.setOnCancelled(_ -> {
			contributionExportRunning = false;
			updateContributorAssignmentActions();
			progress.close();
		});
		Thread worker = new Thread(task, "examwork-assignment-contribution-export");
		worker.setDaemon(true);
		progress.show();
		worker.start();
	}

	private void startContributorAssignmentInstallation(Stage primaryStage, ApplicationConfig config, Path archive) {
		IncomingArchiveCleanup.Source source = IncomingArchiveCleanup.capture(archive, config.dataRoot());
		Task<WorkAssignmentInstallationCoordinator.Result> task = new ApplicationBackgroundTask<>(() -> {
			var installer = new WorkAssignmentInstallationCoordinator(config);
			try {
				return installer.install(archive);
			} catch (WorkAssignmentInstallationCoordinator.ProviderApprovalRequiredException required) {

				// Ordinary assignment installation authorises compatible
				// shared-provider reconciliation. The service revalidates
				// the exact archive, identities and revision evidence
				// before committing the approved mapping.
				return installer.install(archive, required.approval());
			}
		});
		startContributorAssignmentInstallation(primaryStage, task, config, source);
	}

	@SuppressWarnings("unused")
	private void startContributorAssignmentInstallation(Stage primaryStage,
			Task<WorkAssignmentInstallationCoordinator.Result> task) {
		startContributorAssignmentInstallation(primaryStage, task, applicationConfig, null);
	}

	private void startContributorAssignmentInstallation(Stage primaryStage,
			Task<WorkAssignmentInstallationCoordinator.Result> task, ApplicationConfig config,
			IncomingArchiveCleanup.Source source) {
		if (contributorAssignmentIssuanceRunning || !allowWorkingSubjectChange()) {
			return;
		}
		long request = applicationBusyOverlay.begin("Installing contributor assignment...");
		if (request == 0) {
			return;
		}
		contributorAssignmentInstallationRequest = request;
		Alert progress = new Alert(Alert.AlertType.INFORMATION);
		try {
			progress.initOwner(primaryStage);
			progress.setTitle("Import Contributor Assignment");
			progress.setHeaderText("Installing the validated whole-Exam assignment");
			progress.setContentText("The application will activate the assignment "
					+ "after all records and assets have been committed.");
			progress.getDialogPane().setGraphic(new ProgressIndicator(ProgressIndicator.INDETERMINATE_PROGRESS));

			// Hiding the progress dialog does not interrupt installation.
			// The operation retains ownership until installation and the
			// subsequent application refresh have completed.
			progress.getButtonTypes().setAll(new ButtonType("Hide", ButtonBar.ButtonData.CANCEL_CLOSE));
			task.setOnSucceeded(_ -> {
				progress.close();
				try {
					applyInstalledContributorAssignment(task.getValue(),
							failure -> completeContributorAssignmentInstallation(request, task.getValue(), failure,
									config, source));
				} catch (SQLException | RuntimeException | Error failure) {
					completeContributorAssignmentInstallation(request, task.getValue(), failure, config, source);
				}
			});
			task.setOnFailed(_ -> {
				finishContributorAssignmentInstallation(request);
				progress.close();
				showContributorAssignmentInstallationFailure(task.getException());
			});
			task.setOnCancelled(_ -> {
				finishContributorAssignmentInstallation(request);
				progress.close();
			});
			Thread worker = new Thread(task, "contributor-assignment-installation");
			worker.setDaemon(true);
			progress.show();
			worker.start();
		} catch (RuntimeException | Error failure) {
			finishContributorAssignmentInstallation(request);
			progress.close();
			throw failure;
		}
	}

	private void startContributorAssignmentIssuance(Stage primaryStage, ApplicationConfig config,
			WorkAssignmentExporter.Request request) {
		if (contributorAssignmentIssuanceRunning) {
			return;
		}
		contributorAssignmentIssuanceRunning = true;
		Task<WorkAssignmentLedger.Assignment> task = new ApplicationBackgroundTask<>(() -> {

			// The authoritative service owns preflight, snapshot,
			// archive validation and durable ledger registration.
			var database = new SqliteDatabase(config.databasePath());
			var service = new WorkAssignmentIssuanceService(database, new ManagedDataLayout(config.dataRoot()));
			return service.issue(request);
		});
		Alert progress = new Alert(Alert.AlertType.INFORMATION);
		progress.initOwner(primaryStage);
		progress.setTitle("Create Contributor Assignment");
		progress.setHeaderText("Creating and validating the whole-Exam assignment");
		progress.setContentText(
				"The assignment is not issued until package validation " + "and baseline registration have succeeded.");
		progress.getDialogPane().setGraphic(new ProgressIndicator(ProgressIndicator.INDETERMINATE_PROGRESS));
		progress.getButtonTypes().setAll(new ButtonType("Hide", ButtonBar.ButtonData.CANCEL_CLOSE));
		task.setOnSucceeded(_ -> {
			contributorAssignmentIssuanceRunning = false;
			progress.close();
			refreshCorpusDashboardHome(-1L);
			WorkAssignmentLedger.Assignment assignment = task.getValue();
			showAlert(Alert.AlertType.INFORMATION, "Contributor Assignment Created", "The assignment has been issued.",
					"Contributor: " + request.contributorName() + "\nAssignment ID: " + assignment.assignmentId()
							+ "\nPackage: " + request.destination() + "\n\nTransfer this file to the contributor.");
		});
		task.setOnFailed(_ -> {
			contributorAssignmentIssuanceRunning = false;
			progress.close();
			showAlert(Alert.AlertType.ERROR, "Create Contributor Assignment", "The assignment could not be issued.",
					failureMessage(task.getException()));
		});
		task.setOnCancelled(_ -> {
			contributorAssignmentIssuanceRunning = false;
			progress.close();
		});
		Thread worker = new Thread(task, "contributor-assignment-issuance");
		worker.setDaemon(true);

		// Hide means hide progress, not cancel a transaction.
		// A completed issuance always reports its final result.
		progress.show();
		worker.start();
	}

	private void startCoordinatorContributionApplication(Stage primaryStage, ApplicationConfig config, Path archive,
			UUID packageId, Path backupDirectory) {
		IncomingArchiveCleanup.Source source = IncomingArchiveCleanup.capture(archive, config.dataRoot());
		long generation = protectedOperationGeneration;
		Runnable contextCheck = () -> {
			if (generation != protectedOperationGeneration) {
				throw new IllegalStateException("Workspace context changed. Review the Contribution again.");
			}
		};
		Task<ContributionApplicationData> task = new ApplicationBackgroundTask<>(() -> {
			contextCheck.run();
			SqliteDatabase database = new SqliteDatabase(config.databasePath());
			SubjectImportBackupGate backupGate = new SubjectImportBackupGate(config);

			// A verified recovery backup must exist before
			// the contribution can modify authoritative data.
			var certificate = backupGate.createVerifiedFullBackup(packageId, backupDirectory);

			// Reassess the complete contribution and record
			// approval internally. No partial selection
			// or manual rationale is accepted here.
			contextCheck.run();
			var review = new MasterContributionDecisionLedger(database).recordMerge(packageId);
			backupGate.requireIntact(packageId, certificate);

			// The existing application service verifies the
			// archive, current record revisions, dependencies
			// and assignment eligibility within its
			// guarded application workflow.
			var result = new MasterContributionApplicationCoordinator(database, contextCheck).execute(review.reviewId(),
					archive, new ManagedDataLayout(config.dataRoot()));
			return new ContributionApplicationData(result, certificate.backupPath());
		});
		Alert progress = new Alert(Alert.AlertType.INFORMATION);
		progress.initOwner(primaryStage);
		progress.setTitle("Merging Contribution");
		progress.setHeaderText("Creating a backup and merging contributor work");
		progress.setContentText("All returned work will be merged together."
				+ "\n\nIf validation or application fails, " + "the contribution will not be partially merged.");
		progress.getDialogPane().setGraphic(new ProgressIndicator(ProgressIndicator.INDETERMINATE_PROGRESS));
		progress.getButtonTypes().setAll(new ButtonType("Hide", ButtonBar.ButtonData.CANCEL_CLOSE));
		task.setOnSucceeded(_ -> {
			progress.close();
			ContributionApplicationData data = task.getValue();
			try {
				refreshAfterExchangeImport(false,
						failure -> completeCoordinatorContributionApplication(config, source, data, failure));
			} catch (RuntimeException failure) {
				completeCoordinatorContributionApplication(config, source, data, failure);
			}
		});
		task.setOnFailed(_ -> {
			packageImportInProgress = false;
			progress.close();
			updateProtectedOperationActions();
			showAlert(Alert.AlertType.ERROR, "Contribution Merge Failed", "The contribution could not be merged.",
					failureMessage(task.getException()) + "\n\nRetain the contribution archive "
							+ "and any recovery backup." + "\nDo not delete recovery files to force a retry.");
		});
		task.setOnCancelled(_ -> {
			packageImportInProgress = false;
			progress.close();
			updateProtectedOperationActions();
		});
		Thread worker = new Thread(task, "examwork-coordinator-contribution-application");
		worker.setDaemon(true);
		progress.show();
		try {
			worker.start();
		} catch (RuntimeException failure) {
			packageImportInProgress = false;
			progress.close();
			updateProtectedOperationActions();
			showAlert(Alert.AlertType.ERROR, "Contribution Merge Failed",
					"The contribution merge could not be started.", failureMessage(failure));
		}
	}

	private void startCoordinatorContributionReview(Stage primaryStage, ApplicationConfig config, Path archive) {
		if (activeAssignmentContext != null) {
			packageImportInProgress = false;
			showAlert(Alert.AlertType.ERROR, "Coordinator Contribution", "Exit contributor assignment mode first.",
					"Contribution reconciliation requires the " + "authoritative coordinator installation.");
			return;
		}
		long openingGeneration = protectedOperationGeneration;
		Task<ContributionReviewData> task = new ApplicationBackgroundTask<>(() -> {
			if (openingGeneration != protectedOperationGeneration) {
				throw new IllegalStateException("Workspace context changed. Open the Contribution again.");
			}
			SqliteDatabase database = new SqliteDatabase(config.databasePath());
			MasterContributionIntake intake = new MasterContributionIntake(database);

			// Receipt records that an archive has arrived.
			// It does not establish that its work was applied.
			MasterContributionIntake.Receipt receipt = intake.receive(archive);
			UUID packageId = receipt.received().packageId();

			// Identical, previously received archives may
			// resume review while their assignment is eligible.
			var pendingPlan = new MasterContributionReviewPlanner(database).planPending(packageId);
			if (pendingPlan.isEmpty()) {
				return new ContributionReviewData(receipt, null, null, List.of(), List.of());
			}
			WorkAssignmentLedger ledger = new WorkAssignmentLedger(database);
			var assignment = ledger.find(receipt.received().assignmentId())
					.orElseThrow(() -> new SQLException("Issued assignment is missing."));
			List<ExchangeRecord> baseline = new ExamWorkJsonlCodec()
					.readRecords(new ByteArrayInputStream(ledger.readBaseline(assignment.assignmentId()).records()));
			List<ExchangeRecord> proposals = intake.proposedChanges(packageId);
			return new ContributionReviewData(receipt, pendingPlan.orElseThrow(), assignment, baseline, proposals);
		});
		Alert progress = new Alert(Alert.AlertType.INFORMATION);
		progress.initOwner(primaryStage);
		progress.setTitle("Receiving Contributor Work");
		progress.setHeaderText("Validating the incoming contribution");
		progress.setContentText(
				"The master Exam remains locked. " + "Received proposals will not be applied " + "during intake.");
		progress.getDialogPane().setGraphic(new ProgressIndicator(ProgressIndicator.INDETERMINATE_PROGRESS));
		progress.getButtonTypes().setAll(new ButtonType("Hide", ButtonBar.ButtonData.CANCEL_CLOSE));
		task.setOnSucceeded(_ -> {
			progress.close();
			try {
				if (openingGeneration != protectedOperationGeneration) {
					throw new IllegalStateException("Workspace context changed. Open the Contribution again.");
				}
				ContributionReviewData data = task.getValue();

				// Eligibility, rather than duplicate receipt status,
				// determines whether review can proceed.
				if (data.plan() == null) {
					packageImportInProgress = false;
					showAlert(Alert.AlertType.WARNING, "Contribution Not Available",
							"This contribution cannot be merged.",
							"The contribution may already have been merged, " + "its assignment may have been closed, "
									+ "or another return may prevent " + "reconciliation."
									+ "\n\nNo Question or Answer data " + "has been changed.");
					return;
				}
				presentCoordinatorContributionReview(primaryStage, config, archive, data);
			} catch (RuntimeException failure) {
				packageImportInProgress = false;
				showAlert(Alert.AlertType.ERROR, "Contribution Review",
						"The received contribution could not be displayed.", failureMessage(failure));
			}
		});
		task.setOnFailed(_ -> {
			packageImportInProgress = false;
			progress.close();
			showAlert(Alert.AlertType.ERROR, "Contribution Intake Failed",
					"The contributor return could not be received.", failureMessage(task.getException())
							+ "\n\nNo automatic overwrite or conflict " + "resolution has been attempted.");
		});
		task.setOnCancelled(_ -> {
			packageImportInProgress = false;
			progress.close();
		});
		Thread worker = new Thread(task, "examwork-coordinator-contribution-intake");
		worker.setDaemon(true);
		progress.show();
		worker.start();
	}

	private void startCorpusDashboardQuestionCorrection(Question question, Runnable returnHandler,
			boolean bookletScoped) {

		// The shared Exam PDF store handles both Subject-first and
		// historical managed paths.
		PdfStore pdfStore = createExamPdfStore(applicationConfig);
		Path storedPath;
		try {
			if (question.getBooklet().getSourceDocument() == null) {
				throw new IllegalStateException("The Question booklet has no managed Question PDF.");
			}
			storedPath = pdfStore.resolve(question.getBooklet().getSourceDocument().getRelativePath());
		} catch (IllegalArgumentException | IllegalStateException exception) {
			failCorpusDashboardQuestionCorrection(returnHandler, exception);
			return;
		}
		if (!Files.isRegularFile(storedPath)) {
			failCorpusDashboardQuestionCorrection(returnHandler,
					new IllegalStateException("The stored Question PDF is unavailable: " + storedPath));
			return;
		}
		try {
			if (pdfWorkspace.getDisplayedDocument() == PdfWorkspacePane.DocumentMode.VIEWER) {
				pdfWorkspace.closeViewerPdf();
			}
			pdfWorkspace.openExamPdfAsync(storedPath, failure -> {
				if (failure != null) {
					failCorpusDashboardQuestionCorrection(returnHandler, failure);
					return;
				}
				if (corpusDashboardCaptureReturnHandler != returnHandler) {

					// A newer transition owns the workspace.
					return;
				}
				try {
					ExamBooklet booklet = question.getBooklet();

					// Activate the Question's actual persisted PDF
					// before exposing it for imported capture.
					examMetadataPane.activateExistingBooklet(booklet, storedPath);
					refreshActiveExamContext();
					questionCapturePane.setImportedQuestionBookletScope(bookletScoped ? booklet : null);
					boolean started = questionCapturePane.captureImportedQuestion(question, () -> {

						// Remain in capture after Save.
						// Navigation is controlled by
						// the explicit Dashboard Return.
					});
					if (!started) {
						failCorpusDashboardQuestionCorrection(returnHandler,
								new IllegalStateException("The selected Question is no longer awaiting capture."));
						return;
					}
					hideWorkspaceBusy();
				} catch (RuntimeException exception) {
					failCorpusDashboardQuestionCorrection(returnHandler, exception);
				}
			});
		} catch (RuntimeException exception) {
			failCorpusDashboardQuestionCorrection(returnHandler, exception);
		}
	}

	private void startCorpusDashboardRefreshTask(Subject dashboardSubject, long generation, long dashboardGeneration,
			long preferredQuestionId, Consumer<Throwable> completionHandler) {
		PerformanceOperation refreshOperation = performanceRecorder.start("dashboard.refresh",
				dashboardReturnDiagnosticId);
		refreshOperation.resultCount(dashboardGeneration);
		DashboardRefreshDiagnostics diagnostics = new DashboardRefreshDiagnostics(performanceRecorder,
				refreshOperation.id());
		try {
			Task<CorpusDashboardSnapshot> task = new ApplicationBackgroundTask<>(() -> {
				diagnostics.workerStarted();
				try (PerformanceOperation snapshotOperation = performanceRecorder.start("dashboard.snapshot",
						refreshOperation.id())) {
					try {
						return PerformanceSqlScope.measure(performanceRecorder, "dashboard.snapshot",
								snapshotOperation.id(),
								() -> new CorpusDashboardSnapshotLoader(
										new SqliteDatabase(applicationConfig.databasePath()), questionRepository,
										corpusDashboardAuditService, bookletApplicabilityReviewRepository,
										performanceRecorder).load(dashboardSubject, snapshotOperation.id()));
					} catch (Exception | Error failure) {
						snapshotOperation.failed();
						refreshOperation.failed();
						throw failure;
					}
				} finally {
					diagnostics.workerCompleted();
				}
			});
			task.setOnSucceeded(_ -> {
				diagnostics.close();
				Throwable publicationFailure = null;
				try (var publication = performanceRecorder.start("dashboard.publication", refreshOperation.id());
						var diagnosticScope = DashboardPerformanceScope.open(performanceRecorder,
								refreshOperation.id())) {
					if (!isCurrentCorpusDashboardRefresh(dashboardSubject, generation, dashboardGeneration)) {
						refreshOperation.failed();
						try (var superseded = performanceRecorder.start("dashboard.superseded",
								refreshOperation.id())) {
							superseded.resultCount(dashboardGeneration);
						}
						publicationFailure = new CancellationException("Dashboard refresh was superseded.");
						return;
					}
					CorpusDashboardSnapshot snapshot = task.getValue();
					if (corpusDashboardPane == null || !Objects.equals(corpusDashboardSubject, dashboardSubject)) {
						showCorpusDashboardSnapshot(dashboardSubject, snapshot);
						return;
					}

					// Preserve the existing Dashboard layout and publish
					// refreshed data, selection and authority in one FX callback.
					corpusDashboardPane.setApplicabilityReviewState(snapshot.reviewedBookletIds());
					try (var _ = DashboardPerformanceScope.start("dashboard.selection.restore")) {
						corpusDashboardPane.replaceData(snapshot.examStatuses(), snapshot.questions(),
								snapshot.mappingCoverages(), snapshot.curriculumAvailable(), preferredQuestionId);
					}
					applyDashboardAuthority(corpusDashboardPane, snapshot);
				} catch (RuntimeException | Error failure) {
					refreshOperation.failed();
					publicationFailure = failure;
				} finally {
					try {

						// Progress remains owned until publication has
						// completed, including failure handling.
						completeCorpusDashboardRefresh(dashboardSubject, generation, dashboardGeneration,
								completionHandler, publicationFailure);
					} catch (RuntimeException | Error failure) {
						refreshOperation.failed();
						throw failure;
					} finally {
						refreshOperation.close();
					}
				}
			});
			task.setOnFailed(_ -> {
				diagnostics.close();
				refreshOperation.failed();
				try {
					completeCorpusDashboardRefresh(dashboardSubject, generation, dashboardGeneration, completionHandler,
							task.getException());
				} finally {
					refreshOperation.close();
				}
			});
			task.setOnCancelled(_ -> {
				diagnostics.close();
				refreshOperation.failed();
				try {
					completeCorpusDashboardRefresh(dashboardSubject, generation, dashboardGeneration, completionHandler,
							new CancellationException("Dashboard refresh was cancelled."));
				} finally {
					refreshOperation.close();
				}
			});

			// Retain only the current worker for explicit abandonment.
			// Superseded workers cannot regain publication ownership.
			corpusDashboardRefreshTask = task;
			Thread thread = new Thread(task, "corpus-dashboard-home-refresh-" + generation + "-" + dashboardGeneration);
			thread.setDaemon(true);
			thread.start();
		} catch (RuntimeException | Error failure) {
			diagnostics.close();
			refreshOperation.failed();
			refreshOperation.close();
			throw failure;
		}
	}

	private void startDashboardAnswerCapture(Question question, Runnable returnHandler) {
		Objects.requireNonNull(question, "question");
		Objects.requireNonNull(returnHandler, "returnHandler");

		// Logical busy ownership begins immediately, even when the
		// spinner's visual appearance is deliberately delayed.
		if (applicationBusyOverlay.isBusy() || answerCapturePane.isSaveInProgress()) {
			return;
		}
		if (!allowAnswerCaptureTransition()) {
			return;
		}
		long request = applicationBusyOverlay.begin("Preparing Answer Capture...");
		if (request == 0) {
			return;
		}
		PerformanceOperation operation = performanceRecorder.start("dashboard.answer-capture.open");
		try {
			try (PerformanceOperation workspaceOperation = performanceRecorder
					.start("dashboard.answer-capture.workspace", operation.id())) {

				// Mount the Answer-only workspace without performing
				// a whole-corpus read or opening a PDF.
				showDashboardAnswerCaptureWorkspace(question.getExam());
				workspaceOperation.resultCount(1);
			}
			setCorpusDashboardCaptureReturn(returnHandler);
			Task<DashboardAnswerCaptureSnapshot> task = new ApplicationBackgroundTask<>(() -> {
				try (PerformanceOperation queueOperation = performanceRecorder.start("dashboard.answer-capture.queue",
						operation.id())) {
					try {

						// Reconstruct Questions away from JavaFX.
						List<Question> questions = List.copyOf(questionRepository.findAll());

						// Resolve the persisted booklet-specific
						// AnswerFile on the same background worker.
						SqliteDatabase database = new SqliteDatabase(applicationConfig.databasePath());
						SqliteAnswerWriter writer = new SqliteAnswerWriter(database, new SqliteExamWriter(database));
						AnswerFile assigned = writer.findAnswerFile(question.getBooklet());
						queueOperation.resultCount(questions.size());
						return new DashboardAnswerCaptureSnapshot(questions, assigned);
					} catch (SQLException | RuntimeException | Error failure) {
						queueOperation.failed();
						throw failure;
					}
				}
			});
			task.setOnSucceeded(
					_ -> publishDashboardAnswerCapture(question, returnHandler, request, operation, task.getValue()));
			task.setOnFailed(_ -> {
				operation.failed();
				operation.close();
				failDashboardAnswerCapture(returnHandler, request, task.getException());
			});
			task.setOnCancelled(_ -> {
				operation.failed();
				operation.close();
				failDashboardAnswerCapture(returnHandler, request,
						new CancellationException("Answer Capture preparation was cancelled"));
			});
			Thread.ofVirtual().name("dashboard-answer-capture-prepare").start(task);
		} catch (RuntimeException | Error failure) {
			operation.failed();
			operation.close();
			failDashboardAnswerCapture(returnHandler, request, failure);
		}
	}

	private void startDashboardQuestionCaptureRefresh(ExamBooklet booklet, Path storedPath, Runnable returnHandler) {
		Task<List<Question>> task = new ApplicationBackgroundTask<>(() -> List.copyOf(questionRepository.findAll()));
		task.setOnSucceeded(_ -> {
			if (corpusDashboardCaptureReturnHandler != returnHandler) {
				return;
			}
			try {
				Subject subject = booklet.getExam().getSubject();
				examMetadataPane.activateExistingBooklet(booklet, storedPath);
				List<Question> questions = task.getValue();
				questionCapturePane.setWorkingSubject(subject, questions);
				answerCapturePane.setWorkingSubject(subject, questions);

				// Dashboard Capture Questions was entered through
				// this booklet. Retain only its incomplete Questions,
				// even if another Exam has identical question codes.
				questionCapturePane.setImportedQuestionBookletScope(booklet);
				questionCapturePane.startNewQuestionCapture();
				hideWorkspaceBusy();
			} catch (RuntimeException exception) {
				failDashboardNewQuestionCapture(returnHandler, exception);
			}
		});
		task.setOnFailed(_ -> failDashboardNewQuestionCapture(returnHandler, task.getException()));
		Thread.ofVirtual().name("dashboard-question-capture-refresh").start(task);
	}

	private void startExamAssetsQuestionCaptureRefresh(ExamBooklet booklet, Path storedPath) {
		Task<List<Question>> task = new ApplicationBackgroundTask<>(() -> List.copyOf(questionRepository.findAll()));
		task.setOnSucceeded(_ -> {
			try {

				// Authority may have changed during the asynchronous PDF
				// loading and corpus preparation.
				if (!canActivateExamAssetsCapture(booklet)) {
					throw new IllegalStateException("Question booklet capture is no longer permitted");
				}
				Subject subject = booklet.getExam().getSubject();
				examMetadataPane.activateExistingBooklet(booklet, storedPath);
				List<Question> questions = task.getValue();
				questionCapturePane.setWorkingSubject(subject, questions);
				answerCapturePane.setWorkingSubject(subject, questions);
				examAssetsPane.clearCorpusDashboardReturnHandler();

				// This generic workspace transition clears any previous queue scope.
				showCaptureWorkspaceMode();

				// Establish the new booklet scope AFTER the generic transition,
				// using its persisted booklet identity.
				questionCapturePane.setImportedQuestionBookletScope(booklet);
				questionCapturePane.startNewQuestionCapture();
				hideWorkspaceBusy();
			} catch (SQLException | RuntimeException exception) {
				failExamAssetsQuestionCaptureRefresh(exception);
			}
		});
		task.setOnFailed(_ -> failExamAssetsQuestionCaptureRefresh(task.getException()));
		Thread.ofVirtual().name("exam-assets-question-capture-refresh").start(task);
	}

	private void startImportedArchiveCleanup(ApplicationConfig config, IncomingArchiveCleanup.Source source,
			ExamWorkPackageType type, UUID packageId, Callable<String> digestLookup) {
		Task<Path> task = new ApplicationBackgroundTask<>(() -> {
			SqliteDatabase database = new SqliteDatabase(config.databasePath());
			UUID installationId = new SqlitePortableIdentityRepository(database).installationId();

			// Use durable import evidence rather than trusting only
			// the selected archive's manifest.
			String expectedDigest = digestLookup.call();
			return IncomingArchiveCleanup.delete(source, type, packageId, expectedDigest, installationId,
					ApplicationVersion.current(), database.schemaVersion());
		});
		Alert progress = new Alert(Alert.AlertType.INFORMATION);
		progress.initOwner(primaryStage());
		progress.setTitle("Deleting Imported File");
		progress.setHeaderText("Verifying and deleting the imported package");
		progress.setContentText(source.path().toString());
		progress.getDialogPane().setGraphic(new ProgressIndicator(ProgressIndicator.INDETERMINATE_PROGRESS));
		progress.getButtonTypes().clear();
		progress.setOnCloseRequest(event -> event.consume());
		packageImportInProgress = true;
		updateProtectedOperationActions();
		task.setOnSucceeded(_ -> finishImportedArchiveCleanup(progress, task.getValue(), null));
		task.setOnFailed(_ -> finishImportedArchiveCleanup(progress, null, task.getException()));
		task.setOnCancelled(_ -> finishImportedArchiveCleanup(progress, null,
				new CancellationException("File cleanup was cancelled. Check the original file location.")));
		Thread worker = new Thread(task, "examwork-imported-file-deletion");
		worker.setDaemon(true);
		try {
			progress.show();
			worker.start();
		} catch (RuntimeException failure) {
			finishImportedArchiveCleanup(progress, null, failure);
		}
	}

	private void startLegacyQuestionCaptureRefresh(Subject subject, LegacyQuestionImportResult importResult) {
		if (subject == null) {
			throw new NullPointerException("subject");
		}
		if (importResult == null) {
			throw new NullPointerException("importResult");
		}
		Task<List<Question>> task = new ApplicationBackgroundTask<>(() -> {

			// Legacy import has already committed. Load one immutable corpus snapshot
			// away from JavaFX and publish that same snapshot to both capture panes.
			return List.copyOf(workingSubjectQuestionSnapshotLoader.get());
		});
		task.setOnSucceeded(_ -> {
			if (!Objects.equals(workingSubject, subject)) {

				// A later Working Subject owns the application now. Imported persistence
				// remains valid, but its old Subject must not overwrite current UI state.
				resetLegacyQuestionImportState();
				return;
			}
			List<Question> questions = task.getValue();

			// Both capture panes consume exactly the same post-import corpus read. This is
			// what makes imported Questions immediately available to Dashboard/capture
			// work.
			questionCapturePane.setWorkingSubject(subject, questions);
			answerCapturePane.setWorkingSubject(subject, questions);
			showLegacyQuestionImportResult(importResult);

			// A Dashboard-launched import returns to a freshly audited home only after the
			// user has seen the committed import result.
			finishLegacyQuestionImportDashboardReturn();
		});
		task.setOnFailed(_ -> {
			if (!Objects.equals(workingSubject, subject)) {
				resetLegacyQuestionImportState();
				return;
			}
			showAlert(Alert.AlertType.WARNING, "Legacy Question Import",
					"Question metadata was imported, but capture state could not be refreshed.",
					"The imported metadata is stored safely. " + failureMessage(task.getException()));

			// Persistence already succeeded, so Dashboard-owned intake should still return
			// home where the next refresh can reconstruct the committed work.
			finishLegacyQuestionImportDashboardReturn();
		});
		Thread thread = new Thread(task, "legacy-question-capture-refresh");
		thread.setDaemon(true);
		thread.start();
	}

	private void startLiveSubjectSnapshotReview(Stage primaryStage, ApplicationConfig config, Path incomingArchive) {
		if (activeAssignmentContext != null) {
			packageImportInProgress = false;
			showAlert(Alert.AlertType.WARNING, "Import Subject Snapshot", "A contributor assignment is active.",
					"A Subject snapshot cannot be imported " + "while working on an active contributor assignment.");
			return;
		}
		Task<SubjectSnapshotIntakePreview.Inspection> task = new ApplicationBackgroundTask<>(() -> {
			SqliteDatabase database = new SqliteDatabase(config.databasePath());

			// Inspect one complete incoming Subject.
			// No existing local master snapshot is required.
			return new SubjectSnapshotIntakePreview(database).inspect(incomingArchive);
		});
		Alert progress = new Alert(Alert.AlertType.INFORMATION);
		progress.initOwner(primaryStage);
		progress.setTitle("Inspecting Subject Snapshot");
		progress.setHeaderText("Validating the incoming Subject");
		progress.setContentText(
				"Checking the Subject records, assets and " + "destination database. No data is being imported.");
		progress.getDialogPane().setGraphic(new ProgressIndicator(ProgressIndicator.INDETERMINATE_PROGRESS));
		progress.getButtonTypes().setAll(new ButtonType("Hide", ButtonBar.ButtonData.CANCEL_CLOSE));
		task.setOnSucceeded(_ -> {
			progress.close();
			try {
				var inspection = task.getValue();
				switch (inspection.state()) {
				case NEW_SUBJECT -> showNewSubjectSnapshotApproval(primaryStage, config, incomingArchive, inspection);
				case ALREADY_IMPORTED -> {
					packageImportInProgress = false;
					showAlert(Alert.AlertType.INFORMATION, "Import Subject Snapshot",
							"This Subject snapshot has already been imported.",
							inspection.fingerprint().subjectName() + " requires no changes.");
				}
				case EXISTING_SUBJECT -> {

					// A name collision does not authorise an overwrite.
					// The dedicated refresh service establishes provenance,
					// chronological eligibility and the exact comparison.
					startSubjectSnapshotRefreshPreview(primaryStage, config, incomingArchive, inspection);
				}
				}
			} catch (RuntimeException failure) {
				packageImportInProgress = false;
				showAlert(Alert.AlertType.ERROR, "Import Subject Snapshot",
						"The Subject import preview could not be displayed.", failureMessage(failure));
			}
		});
		task.setOnFailed(_ -> {
			packageImportInProgress = false;
			progress.close();
			showAlert(Alert.AlertType.ERROR, "Subject Import Preview", "The incoming Subject could not be validated.",
					failureMessage(task.getException()));
		});
		task.setOnCancelled(_ -> {
			packageImportInProgress = false;
			progress.close();
		});
		Thread worker = new Thread(task, "examwork-subject-snapshot-preview");
		worker.setDaemon(true);
		progress.show();
		try {
			worker.start();
		} catch (RuntimeException failure) {
			packageImportInProgress = false;
			progress.close();
			showAlert(Alert.AlertType.ERROR, "Subject Import Preview", "The Subject inspection could not be started.",
					failureMessage(failure));
		}
	}

	private void startNewSubjectSnapshotInstallation(Stage primaryStage, ApplicationConfig config, Path incomingArchive,
			SubjectSnapshotIntakePreview.Inspection inspection) {
		if (activeAssignmentContext != null) {
			packageImportInProgress = false;
			showAlert(Alert.AlertType.WARNING, "Import Subject Snapshot", "A contributor assignment is active.",
					"The approved Subject import cannot proceed.");
			return;
		}
		IncomingArchiveCleanup.Source source = IncomingArchiveCleanup.capture(incomingArchive, config.dataRoot());
		String subjectName = inspection.fingerprint().subjectName();
		Task<SubjectImportCoordinator.Result> task = new ApplicationBackgroundTask<>(() -> {

			// The service revalidates the approved archive,
			// destination absence, provider identities and
			// backup evidence before committing.
			return new SubjectImportCoordinator(config).executeNewSubject(inspection, incomingArchive);
		});
		Alert progress = new Alert(Alert.AlertType.INFORMATION);
		progress.initOwner(primaryStage);
		progress.setTitle("Importing Subject Snapshot");
		progress.setHeaderText("Importing " + subjectName);
		progress.setContentText("Creating a verified full backup and installing the Subject records and assets.");
		progress.getDialogPane().setGraphic(new ProgressIndicator(ProgressIndicator.INDETERMINATE_PROGRESS));

		// Publication must finish through its normal transaction
		// and recovery boundaries. Closing the progress presentation
		// does not cancel an installation already in progress.
		progress.getButtonTypes().setAll(new ButtonType("Hide", ButtonBar.ButtonData.CANCEL_CLOSE));
		task.setOnSucceeded(_ -> {
			progress.close();
			var result = task.getValue();
			if (!result.applied()) {
				packageImportInProgress = false;
				updateProtectedOperationActions();
				showAlert(Alert.AlertType.WARNING, "Import Subject Snapshot", "The Subject was not imported.",
						"No successful import was recorded.");
				return;
			}
			try {

				// Reload the ordinary Subject choices from
				// persistence. No assignment context is activated.
				curriculumSelectorPane.refreshSubjects();
				examMetadataPane.refreshSubjects();
				refreshAfterExchangeImport(true,
						failure -> finishNewSubjectSnapshotInstallation(config, source, subjectName, result, failure));
			} catch (RuntimeException failure) {
				finishNewSubjectSnapshotInstallation(config, source, subjectName, result, failure);
			}
		});
		task.setOnFailed(_ -> {
			packageImportInProgress = false;
			progress.close();
			updateProtectedOperationActions();
			showAlert(Alert.AlertType.ERROR, "Subject Import Failed", subjectName + " could not be imported.",
					failureMessage(task.getException()));
		});
		task.setOnCancelled(_ -> {
			packageImportInProgress = false;
			progress.close();
			updateProtectedOperationActions();
		});
		Thread worker = new Thread(task, "examwork-new-subject-installation");
		worker.setDaemon(true);
		progress.show();
		try {
			worker.start();
		} catch (RuntimeException failure) {
			packageImportInProgress = false;
			progress.close();
			updateProtectedOperationActions();
			showAlert(Alert.AlertType.ERROR, "Subject Import Failed", "The Subject installation could not be started.",
					failureMessage(failure));
		}
	}

	private void startQuestionSplitFromSearch(Stage primaryStage, QuestionSearchDialog searchDialog, Question question,
			CurriculumRepository curriculumRepository, LegacyQuestionMetadataService metadataService) {
		SharedQuestionContext existingSharedContext;
		try {
			existingSharedContext = findExistingSplitSharedContext(question);
		} catch (IllegalArgumentException | IllegalStateException exception) {
			showAlert(Alert.AlertType.ERROR, "Split Question",
					"The existing multipart relationships must be corrected before this Question can be split.",
					exception.getMessage());
			showQuestionSearchDialog(primaryStage, searchDialog, curriculumRepository, metadataService);
			return;
		}
		LegacyQuestionSplitDialog splitDialog = new LegacyQuestionSplitDialog(primaryStage, question,
				curriculumRepository, existingSharedContext);
		Optional<LegacyQuestionSplitDialog.Result> splitDefinition = splitDialog.showAndWait();
		if (splitDefinition.isEmpty()) {

			// Cancelling the definition phase changes nothing and returns directly to the
			// existing Search dialog.
			showQuestionSearchDialog(primaryStage, searchDialog, curriculumRepository, metadataService);
			return;
		}
		boolean captureStarted = questionCapturePane.beginLegacyQuestionSplit(question, splitDefinition.get(), () -> {

			// Split correction uses the original Question's Exam PDF only for the
			// lifetime of the correction workflow.
			pdfWorkspace.closeExamPdf();
			resumeSearchAfterEdit(primaryStage, searchDialog, question.getId(), curriculumRepository, metadataService);
		});
		if (!captureStarted) {
			showQuestionSearchDialog(primaryStage, searchDialog, curriculumRepository, metadataService);
			return;
		}

		// The split definition dialog has closed and staged capture now owns the source
		// PDF. The selected Question's Exam/booklet remains read-only context.
		showSearchQuestionCaptureWorkspace(question);
	}

	private void startRevisionExport(Stage primaryStage, ApplicationConfig config, Subject subject, Path destination,
			RevisionGroupingMode groupingMode, Set<Long> selectedNodeIds) {
		if (!allowProtectedOutput(subject, config, "Export Revision HTML")) {
			return;
		}
		if (revisionExportRunning) {
			return;
		}
		PerformanceOperation operation = performanceRecorder.start("revision.html.export");
		try {
			revisionExportRunning = true;
			if (revisionExportMenuItem != null) {
				revisionExportMenuItem.setDisable(true);
			}
			RevisionExportService exportService = createRevisionExportService(config);
			RevisionExportRequest request = new RevisionExportRequest(subject, destination, groupingMode,
					selectedNodeIds);
			RevisionExportTask task = new RevisionExportTask(exportService, request, performanceRecorder,
					operation.id());
			Alert progressAlert = createExportProgressAlert(primaryStage, task, "Export Revision HTML",
					"Creating revision website...", "Starting export...");
			task.setOnSucceeded(_ -> completeRevisionExport(task, progressAlert, operation));
			task.setOnFailed(_ -> failRevisionExport(task, progressAlert, operation));
			task.setOnCancelled(_ -> {
				operation.failed();
				operation.close();
			});
			progressAlert.show();
			Thread thread = new Thread(task, "revision-html-export");
			thread.setDaemon(true);
			thread.start();
		} catch (RuntimeException | Error failure) {
			operation.failed();
			operation.close();
			throw failure;
		}
	}

	private void startRevisionPdfExport(Stage primaryStage, ApplicationConfig config, Subject subject, Path destination,
			RevisionGroupingMode groupingMode, Set<Long> selectedNodeIds) {
		if (!allowProtectedOutput(subject, config, "Export Revision PDF")) {
			return;
		}
		if (revisionPdfExportRunning) {
			return;
		}
		PerformanceOperation operation = performanceRecorder.start("revision.pdf.export");
		try {
			revisionPdfExportRunning = true;
			if (revisionPdfExportMenuItem != null) {
				revisionPdfExportMenuItem.setDisable(true);
			}
			RevisionPdfExportService exportService = createRevisionPdfExportService(config);
			RevisionPdfExportRequest request = new RevisionPdfExportRequest(subject, destination, groupingMode,
					selectedNodeIds);
			RevisionPdfExportTask task = new RevisionPdfExportTask(exportService, request, performanceRecorder,
					operation.id());
			Alert progressAlert = createExportProgressAlert(primaryStage, task, "Export Revision PDF",
					"Creating revision booklet...", "Starting PDF export...");
			task.setOnSucceeded(_ -> finishRevisionPdfExport(task, progressAlert, operation));
			task.setOnFailed(_ -> finishRevisionPdfExport(task, progressAlert, operation));
			task.setOnCancelled(_ -> finishRevisionPdfExport(task, progressAlert, operation));
			progressAlert.show();
			Thread thread = new Thread(task, "revision-pdf-export");
			thread.setDaemon(true);
			thread.start();
		} catch (RuntimeException | Error failure) {
			revisionPdfExportRunning = false;
			operation.failed();
			operation.close();
			updateProtectedOperationActions();
			throw failure;
		}
	}

	private void startScormExport(Stage primaryStage, ApplicationConfig config, Subject subject, Path destination,
			RevisionGroupingMode groupingMode, Set<Long> selectedNodeIds) {
		if (!allowProtectedOutput(subject, config, "Export Revision SCORM")) {
			return;
		}
		if (scormExportRunning) {
			return;
		}
		PerformanceOperation operation = performanceRecorder.start("revision.scorm.export");
		try {
			scormExportRunning = true;
			if (scormExportMenuItem != null) {
				scormExportMenuItem.setDisable(true);
			}
			ScormExportService exportService = createScormExportService(config);
			ScormExportRequest request = new ScormExportRequest(subject, destination, groupingMode, selectedNodeIds);
			ScormExportTask task = new ScormExportTask(exportService, request, performanceRecorder, operation.id());
			Alert progressAlert = createExportProgressAlert(primaryStage, task, "Export Revision SCORM",
					"Creating SCORM package...", "Starting SCORM export...");
			task.setOnSucceeded(_ -> completeScormExport(task, progressAlert, operation));
			task.setOnFailed(_ -> failScormExport(task, progressAlert, operation));
			task.setOnCancelled(_ -> {
				operation.failed();
				operation.close();
			});
			progressAlert.show();
			Thread thread = new Thread(task, "revision-scorm-export");
			thread.setDaemon(true);
			thread.start();
		} catch (RuntimeException | Error failure) {
			operation.failed();
			operation.close();
			throw failure;
		}
	}

	private void startSubjectSnapshotExport(Stage primaryStage, Path target, Task<ExamWorkManifest> task) {
		Alert progress = new Alert(Alert.AlertType.INFORMATION);
		progress.initOwner(primaryStage);
		progress.initModality(Modality.APPLICATION_MODAL);
		progress.setTitle("Exporting Subject snapshot");
		progress.setHeaderText("Preparing a verified, portable Subject snapshot");
		progress.setContentText("The source database and managed PDF files will not be changed.\n\n"
				+ "Publication cannot be cancelled once started.");
		progress.getDialogPane().setGraphic(new ProgressIndicator(ProgressIndicator.INDETERMINATE_PROGRESS));

		// Prevent dialog-level dismissal while atomic publication is in progress.
		progress.getButtonTypes().clear();
		progress.setOnCloseRequest(event -> event.consume());
		task.setOnSucceeded(_ -> {
			dismissCompletedProgress(progress);
			showAlert(Alert.AlertType.INFORMATION, "Export Subject Snapshot", "Snapshot exported and validated.",
					target.toString());
		});
		task.setOnFailed(_ -> {
			dismissCompletedProgress(progress);
			Throwable failure = task.getException();
			showAlert(Alert.AlertType.ERROR, "Export Subject Snapshot", "The Subject snapshot could not be exported.",
					failureMessage(failure), failure);
		});
		task.setOnCancelled(_ -> dismissCompletedProgress(progress));
		Thread worker = new Thread(task, "examwork-subject-snapshot-export");
		worker.setDaemon(true);
		progress.show();

		// Protect the underlying window as well as the JavaFX Dialog.
		// Programmatic dismissal after task completion remains available.
		progress.getDialogPane().getScene().getWindow().addEventFilter(WindowEvent.WINDOW_CLOSE_REQUEST,
				event -> event.consume());
		try {
			worker.start();
		} catch (RuntimeException failure) {
			dismissCompletedProgress(progress);
			showAlert(Alert.AlertType.ERROR, "Export Subject Snapshot",
					"The Subject snapshot export could not be started.", failureMessage(failure), failure);
		}
	}

	private void startSubjectSnapshotRefreshInstallation(Stage primaryStage, ApplicationConfig config,
			Path incomingArchive, SubjectRefreshPlan.Approval approval) {
		if (activeAssignmentContext != null) {
			packageImportInProgress = false;
			showAlert(Alert.AlertType.WARNING, "Refresh Subject Snapshot", "A contributor assignment is active.",
					"The approved Subject refresh cannot proceed.");
			return;
		}
		if (!allowWorkingSubjectChange()) {
			packageImportInProgress = false;
			return;
		}
		IncomingArchiveCleanup.Source source = IncomingArchiveCleanup.capture(incomingArchive, config.dataRoot());
		var evidence = approval.plan().evidence();
		String subjectName = evidence.incoming().fingerprint().subjectName();
		try {

			// Release any PDF handles belonging to the current imported
			// Subject before its managed files can be replaced or removed.
			// This occurs only after explicit approval.
			if (workingSubject != null && workingSubject.getId() == evidence.authority().subjectLocalId()) {
				pdfWorkspace.clearDocuments();
			}
		} catch (RuntimeException failure) {
			packageImportInProgress = false;
			showAlert(Alert.AlertType.ERROR, "Subject Refresh Failed", "The Subject refresh could not be started.",
					failureMessage(failure), failure);
			return;
		}
		Task<SubjectImportCoordinator.Result> task = new ApplicationBackgroundTask<>(() -> {

			// The coordinator owns exact approval revalidation,
			// automatic backup, transactional graph publication,
			// managed-file recovery and authority advancement.
			return new SubjectImportCoordinator(config).executeRefresh(approval, incomingArchive);
		});
		Alert progress = new Alert(Alert.AlertType.INFORMATION);
		progress.initOwner(primaryStage);
		progress.setTitle("Refreshing Subject Snapshot");
		progress.setHeaderText("Refreshing " + subjectName);
		progress.setContentText("Revalidating the approved comparison, creating a verified "
				+ "full backup and publishing the authoritative changes.\n\n"
				+ "Publication cannot be cancelled once started.");
		progress.getDialogPane().setGraphic(new ProgressIndicator(ProgressIndicator.INDETERMINATE_PROGRESS));

		// Do not allow ordinary application navigation or cancellation
		// while managed-file and database publication are in progress.
		progress.getButtonTypes().clear();
		progress.setOnCloseRequest(event -> event.consume());
		task.setOnSucceeded(_ -> {
			var result = task.getValue();
			if (!result.applied()) {
				QuestionBankApplication.dismissCompletedProgress(progress);
				packageImportInProgress = false;
				updateProtectedOperationActions();
				showAlert(Alert.AlertType.WARNING, "Refresh Subject Snapshot", "The Subject was not refreshed.",
						"No successful refresh was recorded.");
				return;
			}
			progress.setHeaderText("Reloading Subject data");
			progress.setContentText("Publication has completed. Reloading the Working Subject, "
					+ "curriculum, capture queues and Corpus Dashboard.");
			try {
				examMetadataPane.refreshSubjects();

				// Reuse the existing complete operating-context reload.
				// A null assignment context retains ordinary Subject mode.
				// The new generation invalidates retained pre-refresh data.
				refreshContributorAssignmentContext(null, true, failure -> finishSubjectSnapshotRefresh(progress,
						subjectName, result, failure, config, source));
			} catch (RuntimeException failure) {
				finishSubjectSnapshotRefresh(progress, subjectName, result, failure, config, source);
			}
		});
		task.setOnFailed(_ -> {
			QuestionBankApplication.dismissCompletedProgress(progress);
			packageImportInProgress = false;
			updateProtectedOperationActions();
			Throwable failure = task.getException();
			showAlert(Alert.AlertType.ERROR, "Subject Refresh Failed", subjectName + " could not be refreshed.",
					failureMessage(failure), failure);
		});
		task.setOnCancelled(_ -> {
			QuestionBankApplication.dismissCompletedProgress(progress);
			packageImportInProgress = false;
			updateProtectedOperationActions();
			showAlert(Alert.AlertType.WARNING, "Subject Refresh Snapshot", "The refresh task was cancelled.",
					"Check the recorded import outcome before retrying.");
		});
		Thread worker = new Thread(task, "examwork-subject-refresh-installation");
		worker.setDaemon(true);
		progress.show();
		try {
			worker.start();
		} catch (RuntimeException failure) {
			QuestionBankApplication.dismissCompletedProgress(progress);
			packageImportInProgress = false;
			updateProtectedOperationActions();
			showAlert(Alert.AlertType.ERROR, "Subject Refresh Failed", "The Subject refresh could not be started.",
					failureMessage(failure));
		}
	}

	private void startSubjectSnapshotRefreshPreview(Stage primaryStage, ApplicationConfig config, Path incomingArchive,
			SubjectSnapshotIntakePreview.Inspection inspection) {
		Task<SubjectSnapshotIntakePreview.RefreshReview> task = new ApplicationBackgroundTask<>(() -> {
			SqliteDatabase database = new SqliteDatabase(config.databasePath());
			SubjectSnapshotIntakePreview preview = new SubjectSnapshotIntakePreview(database);

			// Refuse locally authoritative Subjects and incompatible
			// originating identities before constructing the comparison.
			preview.requireRefreshAuthority(inspection);
			var review = preview.previewRefreshReview(incomingArchive, new ManagedDataLayout(config.dataRoot()));

			// The initial inspection and the complete comparison
			// must describe the same incoming archive.
			if (!inspection.fingerprint().equals(review.plan().evidence().incoming().fingerprint())) {
				throw new PackageFormatException("The incoming Subject snapshot changed during inspection.");
			}
			return review;
		});
		Alert progress = new Alert(Alert.AlertType.INFORMATION);
		progress.initOwner(primaryStage);
		progress.setTitle("Comparing Subject Snapshot");
		progress.setHeaderText("Checking refresh eligibility for " + inspection.fingerprint().subjectName());
		progress.setContentText("Checking the originating authority, snapshot freshness, "
				+ "record identities and managed assets.\n\n" + "No destination data is being changed.");
		progress.getDialogPane().setGraphic(new ProgressIndicator(ProgressIndicator.INDETERMINATE_PROGRESS));
		progress.getButtonTypes().clear();
		progress.setOnCloseRequest(event -> event.consume());
		task.setOnSucceeded(_ -> {
			QuestionBankApplication.dismissCompletedProgress(progress);
			try {
				showSubjectRefreshApproval(primaryStage, config, incomingArchive, task.getValue());
			} catch (RuntimeException failure) {
				packageImportInProgress = false;
				showAlert(Alert.AlertType.ERROR, "Refresh Subject Snapshot",
						"The Subject refresh comparison could not be displayed.", failureMessage(failure), failure);
			}
		});
		task.setOnFailed(_ -> {
			QuestionBankApplication.dismissCompletedProgress(progress);
			packageImportInProgress = false;
			Throwable failure = task.getException();
			if (failure instanceof PackageFormatException) {

				// Preserve the existing authority collision warning.
				showAlert(Alert.AlertType.WARNING, "Import Subject Snapshot", "This Subject already exists.",
						"The incoming snapshot belongs to " + inspection.fingerprint().subjectName()
								+ ". Existing Subjects cannot be overwritten " + "through new Subject import.\n\n"
								+ "Authoritative refresh refused:\n" + failureMessage(failure));
			} else {
				showAlert(Alert.AlertType.ERROR, "Subject Refresh Preview",
						"The Subject refresh comparison could not be completed.", failureMessage(failure), failure);
			}
		});
		task.setOnCancelled(_ -> {
			QuestionBankApplication.dismissCompletedProgress(progress);
			packageImportInProgress = false;
		});
		Thread worker = new Thread(task, "examwork-subject-refresh-preview");
		worker.setDaemon(true);
		progress.show();
		try {
			worker.start();
		} catch (RuntimeException failure) {
			QuestionBankApplication.dismissCompletedProgress(progress);
			packageImportInProgress = false;
			showAlert(Alert.AlertType.ERROR, "Subject Refresh Preview",
					"The Subject refresh comparison could not be started.", failureMessage(failure), failure);
		}
	}

	private void startWorkingSubjectCaptureRefresh(Subject subject, long generation) {
		startWorkingSubjectCaptureRefresh(subject, generation, failure -> {
			if (failure != null && !(failure instanceof CancellationException)) {
				failWorkingSubjectCaptureRefresh(subject, generation, failure);
			}
		});
	}

	private void startWorkingSubjectCaptureRefresh(Subject subject, long generation,
			Consumer<Throwable> completionHandler) {
		PerformanceOperation refresh = performanceRecorder.start("workingSubject.refresh");
		try {

			// Immediately clear state belonging to the previous
			// Subject. Persistence remains on the background worker.
			if (curriculumSelectorPane != null) {
				curriculumSelectorPane.beginSubjectRefresh(subject);
			}
			if (questionCapturePane != null) {
				questionCapturePane.setWorkingSubject(subject, List.of());
			}
			if (answerCapturePane != null) {
				answerCapturePane.setWorkingSubject(subject, List.of());
			}
			if (subject == null) {

				// Clearing the Subject requires no replacement snapshot.
				refresh.resultCount(0);
				refresh.close();
				completionHandler.accept(null);
				return;
			}
			Task<WorkingSubjectCaptureSnapshot> task = new ApplicationBackgroundTask<>(() -> {
				CurriculumSelectionModel.SubjectSnapshot curriculumSnapshot;
				try (PerformanceOperation curriculum = performanceRecorder.start("workingSubject.curriculum",
						refresh.id())) {
					try {
						curriculumSnapshot = PerformanceSqlScope.measureUnchecked(performanceRecorder,
								"workingSubject.curriculum", curriculum.id(),
								() -> workingSubjectCurriculumSnapshotLoader.apply(subject));
						curriculum.resultCount(curriculumSnapshot.syllabusVersions().size());
					} catch (RuntimeException | Error failure) {
						curriculum.failed();
						throw failure;
					}
				}
				List<Question> questions;
				try (PerformanceOperation retrieval = performanceRecorder.start("workingSubject.questions",
						refresh.id())) {
					try {

						// One corpus read continues to supply both
						// Question and Answer capture queues.
						questions = PerformanceSqlScope.measureUnchecked(performanceRecorder,
								"workingSubject.questions", retrieval.id(),
								() -> List.copyOf(workingSubjectQuestionSnapshotLoader.get()));
						retrieval.resultCount(questions.size());
					} catch (RuntimeException | Error failure) {
						retrieval.failed();
						throw failure;
					}
				}
				return new WorkingSubjectCaptureSnapshot(curriculumSnapshot, questions);
			});
			task.setOnSucceeded(_ -> {
				if (!isCurrentWorkingSubjectRefresh(subject, generation)) {

					// An obsolete Subject may finish its worker,
					// but must not publish over a newer selection.
					refresh.failed();
					refresh.close();
					completionHandler.accept(new CancellationException("Subject refresh was superseded."));
					return;
				}
				Throwable publicationFailure = null;
				try {
					WorkingSubjectCaptureSnapshot snapshot = task.getValue();
					try (PerformanceOperation publish = performanceRecorder.start("workingSubject.publish",
							refresh.id())) {
						try {
							completeWorkingSubjectCaptureRefresh(subject, generation, snapshot);
							publish.resultCount(snapshot.questions().size());
						} catch (RuntimeException | Error failure) {
							publish.failed();
							throw failure;
						}
					}
					refresh.resultCount(snapshot.questions().size());
				} catch (RuntimeException | Error failure) {
					refresh.failed();
					publicationFailure = failure;
				} finally {

					// Includes background retrieval and JavaFX
					// publication, not merely Task completion.
					refresh.close();
				}
				completionHandler.accept(publicationFailure);
			});
			task.setOnFailed(_ -> {
				refresh.failed();
				refresh.close();
				completionHandler.accept(task.getException());
			});
			task.setOnCancelled(_ -> {
				refresh.failed();
				refresh.close();
				completionHandler.accept(new CancellationException("Subject refresh was cancelled."));
			});
			Thread thread = new Thread(task, "working-subject-capture-refresh-" + generation);
			thread.setDaemon(true);
			thread.start();
		} catch (RuntimeException | Error failure) {
			refresh.failed();
			refresh.close();
			throw failure;
		}
	}

	private void startWorkingSubjectDashboardRefresh(Subject subject, long generation) {
		if (subject == null) {
			showCorpusDashboardNoSubject();
			return;
		}

		// A Subject transition discards all Dashboard-local filters belonging to the
		// previous Subject rather than attempting to transfer them across corpora.
		showCorpusDashboardLoading(subject);
		loadCorpusDashboardHome(subject, generation, -1L);
	}

	private void startWorkingSubjectExamAssetsRefresh(Subject subject, long generation) {
		if (examAssetsPane == null || workspaceModeHost == null
				|| !workspaceModeHost.getChildren().contains(examAssetsPane)) {

			// Hidden Exam/Assets needs no immediate Subject snapshot.
			// The ordinary entry path loads the current Working Subject.
			return;
		}
		if (subject == null) {

			// Deletion clears the context before restoring the surviving Subject.
			// There is no authority to resolve during that intermediate empty state.
			examAssetsPane.beginSubjectRefresh(null);
			return;
		}
		try {
			configureExamAssetsAuthority();
		} catch (SQLException | RuntimeException failure) {
			examAssetsPane.beginSubjectRefresh(subject);
			showAlert(Alert.AlertType.ERROR, "Exam / Assets", "Exam asset authority could not be refreshed.",
					failureMessage(failure));
			return;
		}
		PerformanceOperation refresh = performanceRecorder.start("examAssets.refresh");
		try {

			// Old-Subject presentation is cleared on the FX thread.
			examAssetsPane.beginSubjectRefresh(subject);
			Task<ExamAssetsPane.SubjectSnapshot> task = new ApplicationBackgroundTask<>(() -> {
				try (PerformanceOperation snapshot = performanceRecorder.start("examAssets.snapshot", refresh.id())) {
					try {

						// Keep persisted Exam, booklet, AnswerFile and
						// assignment reads on this background worker.
						ExamAssetsPane.SubjectSnapshot result = PerformanceSqlScope.measureUnchecked(
								performanceRecorder, "examAssets.snapshot", snapshot.id(),
								() -> workingSubjectExamAssetsSnapshotLoader.apply(subject));
						snapshot.resultCount(result.exams().size());
						return result;
					} catch (RuntimeException | Error failure) {
						snapshot.failed();
						throw failure;
					}
				}
			});
			task.setOnSucceeded(_ -> {
				if (!isCurrentWorkingSubjectRefresh(subject, generation)) {

					// Do not publish stale Exam data over a newer Subject.
					refresh.failed();
					refresh.close();
					return;
				}
				try {
					ExamAssetsPane.SubjectSnapshot result = task.getValue();
					try (PerformanceOperation publish = performanceRecorder.start("examAssets.publish", refresh.id())) {
						try {
							examAssetsPane.applySubjectSnapshot(result);
							publish.resultCount(result.exams().size());
						} catch (RuntimeException | Error failure) {
							publish.failed();
							throw failure;
						}
					}
					refresh.resultCount(result.exams().size());
				} catch (RuntimeException | Error failure) {
					refresh.failed();
					throw failure;
				} finally {
					refresh.close();
				}
			});
			task.setOnFailed(_ -> {
				refresh.failed();
				refresh.close();
				if (!isCurrentWorkingSubjectRefresh(subject, generation)) {

					// A failed obsolete load must not disturb the new Subject.
					return;
				}
				Throwable failure = task.getException();
				if (failure instanceof IllegalStateException && failure.getCause() != null) {

					// Preserve the useful SQLite cause for the UI message.
					failure = failure.getCause();
				}
				showAlert(Alert.AlertType.ERROR, "Exam / Assets", "Exam assets could not be refreshed.",
						failureMessage(failure));
			});
			task.setOnCancelled(_ -> {
				refresh.failed();
				refresh.close();
			});
			Thread thread = new Thread(task, "working-subject-exam-assets-refresh-" + generation);
			thread.setDaemon(true);
			thread.start();
		} catch (RuntimeException | Error failure) {
			refresh.failed();
			refresh.close();
			throw failure;
		}
	}

	private void startWorkingSubjectRefresh(Subject subject) {
		long generation = ++workingSubjectRefreshGeneration;

		// Curriculum, capture queues, visible Exam/Assets and Dashboard reporting all
		// belong to this one accepted Working Subject generation.
		startWorkingSubjectCaptureRefresh(subject, generation);
		startWorkingSubjectExamAssetsRefresh(subject, generation);
		startWorkingSubjectDashboardRefresh(subject, generation);
	}

	private void startWorkPackageImport(Stage primaryStage, ApplicationConfig config, Path archive,
			ExamWorkPackageType expectedType) {
		if (isWorkPackageImportBusy()) {
			return;
		}
		String title = WorkPackageImportRoute.title(expectedType);
		packageImportInProgress = true;
		updateProtectedOperationActions();
		Task<ExamWorkManifest> task = new ApplicationBackgroundTask<>(() -> {
			SqliteDatabase database = new SqliteDatabase(config.databasePath());

			// Validate both archive integrity and the explicitly
			// requested import operation before any intake.
			return WorkPackageImportRoute.validate(archive, ApplicationVersion.current(), database.schemaVersion(),
					expectedType);
		});
		Alert progress = new Alert(Alert.AlertType.INFORMATION);
		progress.initOwner(primaryStage);
		progress.setTitle("Inspecting Work Package");
		progress.setHeaderText("Validating the selected exchange archive");
		progress.setContentText("No Subject, Exam or contributor records are being changed.");
		progress.getDialogPane().setGraphic(new ProgressIndicator(ProgressIndicator.INDETERMINATE_PROGRESS));
		progress.getButtonTypes().setAll(new ButtonType("Hide", ButtonBar.ButtonData.CANCEL_CLOSE));
		task.setOnSucceeded(_ -> {
			progress.close();
			try {

				// The validated manifest has already been checked against
				// the requested operation. Never automatically redirect a
				// mismatched archive into another import workflow.
				switch (task.getValue().packageType()) {
				case SUBJECT_SNAPSHOT -> startLiveSubjectSnapshotReview(primaryStage, config, archive);
				case WORK_ASSIGNMENT -> {
					packageImportInProgress = false;
					updateProtectedOperationActions();
					confirmContributorAssignmentInstallation(primaryStage, config, archive);
				}
				case CONTRIBUTION -> startCoordinatorContributionReview(primaryStage, config, archive);
				case IMPORT_RECEIPT ->
					throw new IllegalStateException("Import receipt acknowledgement is not available.");
				}
			} catch (RuntimeException failure) {
				packageImportInProgress = false;
				updateProtectedOperationActions();
				showAlert(Alert.AlertType.ERROR, title, "The selected workflow could not be started.",
						failureMessage(failure));
			}
		});
		task.setOnFailed(_ -> {
			packageImportInProgress = false;
			progress.close();
			updateProtectedOperationActions();
			showAlert(Alert.AlertType.ERROR, "Invalid Work Package",
					"The selected package could not be validated for this import.",
					failureMessage(task.getException()));
		});
		task.setOnCancelled(_ -> {
			packageImportInProgress = false;
			progress.close();
			updateProtectedOperationActions();
		});
		Thread worker = new Thread(task, "examwork-package-inspection");
		worker.setDaemon(true);
		progress.show();
		try {
			worker.start();
		} catch (RuntimeException failure) {
			packageImportInProgress = false;
			progress.close();
			updateProtectedOperationActions();
			showAlert(Alert.AlertType.ERROR, title, "The package inspection could not be started.",
					failureMessage(failure));
		}
	}

	private void stopCorpusDashboardRefreshes() {
		corpusDashboardRefreshStopped = true;
		abandonCorpusDashboardRefresh();
	}

	private String subjectImportDigest(ApplicationConfig config, UUID packageId) throws IOException, SQLException {
		var ledger = new SqliteSubjectImportLedger(new SqliteDatabase(config.databasePath()));
		return ledger.find(packageId)
				.filter(entry -> entry.outcome() == SqliteSubjectImportLedger.PackageOutcome.APPLIED)
				.orElseThrow(() -> new IOException("No successfully applied Subject import evidence was found."))
				.archiveSha256();
	}

	private String suggestContributorAssignmentFileName(Exam exam, String contributorName) {
		return WorkPackageFileNames.assignment(exam, contributorName, LocalDateTime.now());
	}

	private void synchroniseActiveExamLifecycle(Exam updatedExam) {
		ExamBooklet activeBooklet = examMetadataPane.getBooklet();
		if (activeBooklet == null || activeBooklet.getExam().getId() != updatedExam.getId()) {

			// Dashboard lifecycle is independent of whichever booklet happens to be active
			// in Capture.
			return;
		}
		ExamBooklet updatedBooklet = new ExamBooklet(activeBooklet.getId(), updatedExam, activeBooklet.getName(),
				activeBooklet.getSourceDocument(), activeBooklet.getQuestionFormat(),
				activeBooklet.getExpectedQuestionCount());

		// Persistence has already completed on the worker. Refresh only the immutable
		// application snapshot here; never perform a second lifecycle write on JavaFX.
		examMetadataPane.refreshActiveBookletPlanning(updatedBooklet);
		refreshActiveExamContext();
	}

	private boolean transferQuestionSelectionToSharedContext() {
		if (!captureSelectionState.isOwnedBy(CaptureSelectionOwner.QUESTION)) {
			return false;
		}
		captureSelectionState.claim(CaptureSelectionOwner.SHARED_CONTEXT);
		return true;
	}

	private void updateContributorAssignmentActions() {
		updateProtectedOperationActions();
		var selected = assignmentSelector.getValue();
		boolean busy = contributionExportRunning || contributorRemovalRunning;
		boolean refreshing = contributorContextRefreshGeneration != 0L
				&& contributorContextRefreshGeneration == workingSubjectRefreshGeneration;
		boolean removable = selected != null && activeAssignmentContext != null
				&& selected.assignmentId().equals(activeAssignmentContext.session().assignmentId())
				&& selected.assignmentId().equals(removableContributorAssignmentId);

		// Ordinary assignment switching may supersede an earlier refresh.
		// Removal and contribution publication must wait for current data.
		assignmentSelector.setDisable(busy);
		assignmentRemoveButton.setDisable(busy || refreshing || !removable);
		if (contributionExportMenuItem != null) {
			contributionExportMenuItem.setDisable(activeAssignmentContext == null || busy || refreshing);
		}
		if (subjectSnapshotExportMenuItem != null || curriculumMenu != null) {
			boolean restricted = isWorkingSubjectSnapshotExportRestricted() || busy || refreshing;
			if (subjectSnapshotExportMenuItem != null) {
				subjectSnapshotExportMenuItem.setDisable(restricted);
			}
			if (curriculumMenu != null) {
				curriculumMenu.setDisable(restricted);
			}
		}
	}

	private void updateProtectedOperationActions() {
		boolean output = false;
		boolean incorporation = false;
		if (workingSubject != null && applicationConfig != null) {
			try {
				var resolver = new ContributorCorpusScopeResolver(new SqliteDatabase(applicationConfig.databasePath()));
				var scope = resolver.resolve(workingSubject);
				output = scope.permitsOutput();

				// Coordinator context alone is insufficient. At least
				// one locally authoritative assignment must remain active
				// and available for a Contribution.
				incorporation = scope.permitsContributionIncorporation() && activeAssignmentContext == null
						&& !isWorkPackageImportBusy() && resolver.hasOutstandingCoordinatorAssignments();
			} catch (SQLException | RuntimeException failure) {

				// Unknown authority or assignment eligibility never
				// enables Contribution import.
			}
		}
		if (revisionExportMenuItem != null) {
			revisionExportMenuItem.setDisable(!output || revisionExportRunning);
		}
		if (revisionPdfExportMenuItem != null) {
			revisionPdfExportMenuItem.setDisable(!output || revisionPdfExportRunning);
		}
		if (scormExportMenuItem != null) {
			scormExportMenuItem.setDisable(!output || scormExportRunning);
		}
		if (examBuilderMenuItem != null) {
			examBuilderMenuItem.setDisable(!output);
		}
		if (contributionImportMenuItem != null) {
			contributionImportMenuItem.setDisable(!incorporation);
		}
	}

	private void useExamAssetsBookletForCapture(ExamBooklet booklet, ApplicationConfig config) {
		if (booklet == null) {
			throw new NullPointerException("booklet");
		}
		if (config == null) {
			throw new NullPointerException("config");
		}
		try {
			if (!canActivateExamAssetsCapture(booklet)) {
				return;
			}
			if (!allowExamImportConfirmation()) {
				return;
			}
			Path storedPath = resolveQuestionBookletCapturePath(booklet, config);
			if (storedPath == null) {
				return;
			}
			if (pdfWorkspace.getDisplayedDocument() == PdfWorkspacePane.DocumentMode.VIEWER) {

				// A temporary Exam/Assets preview must not remain underneath the capture
				// document being activated.
				pdfWorkspace.closeViewerPdf();
			}

			// Give immediate feedback while PDFBox opens/renders and the corpus snapshot
			// is reconstructed away from JavaFX.
			showWorkspaceBusy("Opening Question booklet...");
			pdfWorkspace.openExamPdfAsync(storedPath, failure -> {
				if (failure != null) {

					// Failed PDF loading leaves Exam/Assets and its Dashboard Return route
					// authoritative.
					hideWorkspaceBusy();
					showAlert(Alert.AlertType.ERROR, "Open Exam for Capture",
							"The selected Question booklet could not be opened.", failureMessage(failure));
					return;
				}
				startExamAssetsQuestionCaptureRefresh(booklet, storedPath);
			});
		} catch (SQLException | RuntimeException exception) {
			hideWorkspaceBusy();
			showAlert(Alert.AlertType.ERROR, "Open Exam for Capture",
					"The selected Question booklet could not be opened.", failureMessage(exception));
		}
	}

	private void viewAnswerFileFromExamAssets(AnswerFile answerFile, ApplicationConfig config) {
		if (answerFile == null) {
			throw new NullPointerException("answerFile");
		}
		if (!allowExamAssetInspection(answerFile.getExam())) {
			return;
		}

		// Answer-booklet View is also inspection only. It must not enter Answer capture
		// or replace the persisted Answer assignment.
		viewExamAssetPdf(answerFile.getSourceDocument().getRelativePath(), "Answer booklet", config);
	}

	private void viewExamAssetPdf(String relativePath, String assetDescription, ApplicationConfig config) {
		if (relativePath == null) {
			throw new NullPointerException("relativePath");
		}
		if (assetDescription == null) {
			throw new NullPointerException("assetDescription");
		}
		if (config == null) {
			throw new NullPointerException("config");
		}

		// Inspection must read both new data-root-relative paths and legacy
		// PDF-root-relative paths during the Sprint 14 migration transition.
		PdfStore pdfStore = createExamPdfStore(config);
		Path storedPath;
		try {
			storedPath = pdfStore.resolve(relativePath);
		} catch (IllegalArgumentException exception) {
			showAlert(Alert.AlertType.ERROR, "Exam / Assets",
					"The stored " + assetDescription + " PDF path is invalid.", exception.getMessage());
			return;
		}
		if (!Files.isRegularFile(storedPath)) {
			showAlert(Alert.AlertType.ERROR, "Exam / Assets", "The stored " + assetDescription + " PDF is unavailable.",
					storedPath.toString());
			return;
		}
		try {

			// VIEWER mode disables region capture but leaves Exam/Assets visible beside
			// the shared PDF pane.
			pdfWorkspace.openViewerPdf(storedPath);
		} catch (RuntimeException exception) {
			showAlert(Alert.AlertType.ERROR, "Exam / Assets", "The " + assetDescription + " could not be opened.",
					failureMessage(exception));
		}
	}

	private boolean viewPendingQuestionBookletSourceFromExamAssets(Path sourcePath) {
		if (sourcePath == null) {
			throw new NullPointerException("sourcePath");
		}
		Path normalizedSource = sourcePath.toAbsolutePath().normalize();
		if (!Files.isRegularFile(normalizedSource)) {
			showAlert(Alert.AlertType.ERROR, "Exam / Assets", "The selected Question booklet PDF is unavailable.",
					normalizedSource.toString());
			return false;
		}
		try {

			// A pending source is deliberately allowed to be outside managed storage:
			// the user has just selected it and it has not yet been imported. VIEWER mode
			// keeps inspection read-only and does not alter the capture booklet.
			pdfWorkspace.openViewerPdf(normalizedSource);
			return true;
		} catch (RuntimeException exception) {
			showAlert(Alert.AlertType.ERROR, "Exam / Assets", "The selected Question booklet could not be opened.",
					failureMessage(exception));
			return false;
		}
	}

	private void viewQuestionBookletFromExamAssets(ExamBooklet booklet, ApplicationConfig config) {
		if (booklet == null) {
			throw new NullPointerException("booklet");
		}
		if (!allowExamAssetInspection(booklet.getExam())) {
			return;
		}

		// Question-booklet View is inspection only. It must not activate this booklet
		// for capture or change ExamMetadataPane capture state.
		viewExamAssetPdf(booklet.getSourceDocument().getRelativePath(), "Question booklet", config);
	}

	private enum BackupFailureDecision {
		RETRY, EXIT_WITHOUT_BACKUP, CANCEL_EXIT
	}

	private record ContributionApplicationData(MasterContributionApplicationCoordinator.ApplicationResult application,
			Path backupPath) {
	}

	private record ContributionReviewData(MasterContributionIntake.Receipt receipt,
			MasterContributionReviewPlanner.ReviewPlan plan, WorkAssignmentLedger.Assignment assignment,
			List<ExchangeRecord> baseline, List<ExchangeRecord> proposals) {
	}

	@FunctionalInterface
	private interface ExamAssetsPersistenceAction {

		void run() throws SQLException;
	}

	private record DashboardAnswerCaptureSnapshot(List<Question> questions, AnswerFile answerFile) {

		private DashboardAnswerCaptureSnapshot {
			Objects.requireNonNull(questions, "questions");
			questions = List.copyOf(questions);
		}
	}

	private record PendingLegacyQuestionImport(Subject subject, SyllabusVersion syllabusVersion,
			Path managedWorkbookPath, Map<LegacyExamKey, LegacyExamIdentity> mappings) {

		private PendingLegacyQuestionImport {
			Objects.requireNonNull(subject, "subject");
			Objects.requireNonNull(syllabusVersion, "syllabusVersion");
			Objects.requireNonNull(managedWorkbookPath, "managedWorkbookPath");
			Objects.requireNonNull(mappings, "mappings");
			if (!subject.equals(syllabusVersion.getSubject())) {
				throw new IllegalArgumentException("Legacy import syllabus does not belong " + "to Working Subject");
			}

			// Persisted Paper links replace transient booklet selections.
			// Retain only the confirmed Exam mapping and managed workbook.
			mappings = Map.copyOf(mappings);
		}
	}

	private record WorkingSubjectCaptureSnapshot(CurriculumSelectionModel.SubjectSnapshot curriculumSnapshot,
			List<Question> questions) {

		private WorkingSubjectCaptureSnapshot {
			if (curriculumSnapshot == null) {
				throw new NullPointerException("curriculumSnapshot");
			}
			if (questions == null) {
				throw new NullPointerException("questions");
			}

			// Freeze the shared corpus before the worker publishes it to both capture
			// panes.
			questions = List.copyOf(questions);
		}
	}
}
