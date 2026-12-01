package au.edu.eq.questionbank.service.audit;

import au.edu.eq.questionbank.diagnostics.DashboardPerformanceScope;
import java.io.IOException;
import java.sql.SQLException;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import au.edu.eq.questionbank.diagnostics.PerformanceOperation;
import au.edu.eq.questionbank.diagnostics.PerformanceRecorder;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.model.SyllabusVersion;
import au.edu.eq.questionbank.repository.assessment.BookletApplicabilityReviewRepository;
import au.edu.eq.questionbank.repository.assessment.QuestionRepository;
import au.edu.eq.questionbank.repository.curriculum.CurriculumMappingRepository;
import au.edu.eq.questionbank.repository.curriculum.CurriculumMappingReviewRepository;
import au.edu.eq.questionbank.repository.curriculum.CurriculumRepository;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumMappingRepository;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumMappingReviewRepository;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumRepository;
import au.edu.eq.questionbank.repository.identity.SqlitePortableIdentityRepository.EntityType;
import au.edu.eq.questionbank.repository.sqlite.SqliteCoordinatorExamLockRepository;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.repository.sqlite.SqliteImportedSubjectAuthorityRepository;
import au.edu.eq.questionbank.service.curriculum.CurriculumMappingCoverage;
import au.edu.eq.questionbank.service.curriculum.CurriculumMappingCoverageService;
import au.edu.eq.questionbank.service.workpackage.ContributorAssignmentRemovalService;
import au.edu.eq.questionbank.service.workpackage.ContributorCorpusScopeResolver;
import au.edu.eq.questionbank.service.workpackage.ContributorCorpusScope;
import au.edu.eq.questionbank.service.workpackage.SqliteContributorAssignmentSessionRepository;
import au.edu.eq.questionbank.service.workpackage.ContributorBaselineIdentityResolver;

/**
 * Synchronously prepares Dashboard persistence and authority presentation data.
 * This service has no JavaFX, task, cancellation or publication
 * responsibilities. It preserves read ordering and diagnostic boundaries and
 * does not cache data.
 */
public final class CorpusDashboardSnapshotLoader {

	private final ExamCorpusAuditService auditService;
	private final ContributorBaselineIdentityResolver baselineIdentities;
	private final BookletApplicabilityReviewRepository bookletApplicabilityReviewRepository;
	private final SqliteDatabase database;
	private final PerformanceRecorder performanceRecorder;
	private final QuestionRepository questionRepository;

	/**
	 * Creates a loader using the application's persistence and diagnostic
	 * collaborators.
	 *
	 * @param database                             installation database
	 * @param questionRepository                   Question reader shared with the
	 *                                             audit service
	 * @param auditService                         Exam audit service
	 * @param bookletApplicabilityReviewRepository applicability review reader
	 * @param performanceRecorder                  diagnostic recorder
	 * @throws NullPointerException if any collaborator is null
	 */
	public CorpusDashboardSnapshotLoader(SqliteDatabase database, QuestionRepository questionRepository,
			ExamCorpusAuditService auditService,
			BookletApplicabilityReviewRepository bookletApplicabilityReviewRepository,
			PerformanceRecorder performanceRecorder) {
		this.database = Objects.requireNonNull(database, "database");
		this.questionRepository = Objects.requireNonNull(questionRepository, "questionRepository");
		this.auditService = Objects.requireNonNull(auditService, "auditService");
		this.bookletApplicabilityReviewRepository = Objects.requireNonNull(bookletApplicabilityReviewRepository,
				"bookletApplicabilityReviewRepository");
		this.performanceRecorder = Objects.requireNonNull(performanceRecorder, "performanceRecorder");
		baselineIdentities = new ContributorBaselineIdentityResolver(database);
	}

	/**
	 * Loads a fresh snapshot, reusing one Question reconstruction for audit and
	 * display. Baseline permission failures abort loading. Failure to establish
	 * unchanged assignment status only withholds removal eligibility.
	 *
	 * @param dashboardSubject  authoritative Subject to inspect
	 * @param parentOperationId enclosing diagnostic operation ID, or zero
	 * @return immutable snapshot for the resolved corpus scope
	 * @throws SQLException          if audit or authority persistence cannot be
	 *                               read
	 * @throws IllegalStateException if curriculum has multiple current versions
	 * @throws NullPointerException  if dashboardSubject is null
	 */
	public CorpusDashboardSnapshot load(Subject dashboardSubject, long parentOperationId) throws SQLException {
		Objects.requireNonNull(dashboardSubject, "dashboardSubject");
		CurriculumDashboardState curriculumState;
		try (PerformanceOperation operation = performanceRecorder.start("dashboard.curriculum", parentOperationId)) {
			try {
				curriculumState = loadCurriculumDashboardState(database, dashboardSubject);
			} catch (RuntimeException | Error failure) {
				operation.failed();
				throw failure;
			}
		}
		List<Question> questions;
		try (PerformanceOperation operation = performanceRecorder.start("dashboard.question.findAll",
				parentOperationId)) {
			try {
				questions = List.copyOf(questionRepository.findAll());
				operation.resultCount(questions.size());
			} catch (RuntimeException | Error failure) {
				operation.failed();
				throw failure;
			}
		}
		List<ExamCorpusStatus> examStatuses;
		try (PerformanceOperation operation = performanceRecorder.start("dashboard.audit", parentOperationId)) {
			try {
				examStatuses = auditService.assessSubject(dashboardSubject, questions);
				operation.resultCount(examStatuses.size());
			} catch (SQLException | RuntimeException | Error failure) {
				operation.failed();
				throw failure;
			}
		}
		Set<Long> reviewedBookletIds;
		try (var operation = performanceRecorder.start("dashboard.reviews", parentOperationId)) {
			reviewedBookletIds = bookletApplicabilityReviewRepository
					.findReviewedBookletIdsForSubject(dashboardSubject.getId());
		}
		Map<Long, String> assignedExams = new HashMap<>();
		try (var operation = performanceRecorder.start("dashboard.locks", parentOperationId)) {
			for (var entry : new SqliteCoordinatorExamLockRepository(database).findForSubject(dashboardSubject.getId())
					.entrySet()) {
				assignedExams.put(entry.getKey(), entry.getValue().contributorName());
			}
		}
		boolean importedSubject;
		boolean installedContributorSubject;
		ContributorCorpusScope scope;
		try (var operation = performanceRecorder.start("dashboard.authority.load", parentOperationId)) {
			importedSubject = new SqliteImportedSubjectAuthorityRepository(database)
					.isImported(dashboardSubject.getId());
			var sessions = new SqliteContributorAssignmentSessionRepository(database);
			var installed = sessions.findAll().stream()
					.filter(session -> session.subjectLocalId() == dashboardSubject.getId()).toList();
			installedContributorSubject = !installed.isEmpty();
			scope = new ContributorCorpusScopeResolver(database).resolve(dashboardSubject);
		}
		examStatuses = examStatuses.stream().filter(status -> scope.includes(status.exam())).toList();
		questions = scope.selectQuestions(questions);
		UUID assignmentId = scope.assignmentId();
		Set<Long> baselineQuestionIds = Set.of();
		Set<Long> baselineAnswerIds = Set.of();
		UUID removableAssignmentId = null;
		if (assignmentId != null) {
			try {
				try (var operation = performanceRecorder.start("dashboard.baseline.questions", parentOperationId);
						var scopeDiagnostics = DashboardPerformanceScope.open(performanceRecorder, operation.id())) {
					baselineQuestionIds = baselineIdentities.resolve(assignmentId, EntityType.QUESTION);
				}
				try (var operation = performanceRecorder.start("dashboard.baseline.answers", parentOperationId);
						var scopeDiagnostics = DashboardPerformanceScope.open(performanceRecorder, operation.id())) {
					baselineAnswerIds = baselineIdentities.resolve(assignmentId, EntityType.ANSWER);
				}
			} catch (IOException failure) {
				throw new SQLException("Contributor baseline permissions could not be loaded.", failure);
			}

			// This potentially expensive eligibility check belongs on the
			// background worker, never inside a JavaFX selection listener.
			try (var operation = performanceRecorder.start("dashboard.removal.eligibility", parentOperationId);
					var scopeDiagnostics = DashboardPerformanceScope.open(performanceRecorder, operation.id())) {
				if (new ContributorAssignmentRemovalService(database).canRemoveUnchanged(assignmentId)) {
					removableAssignmentId = assignmentId;
				}
			} catch (SQLException | IOException | RuntimeException failure) {

				// If unchanged status cannot be established, removal
				// remains unavailable. The Dashboard can still be inspected.
				removableAssignmentId = null;
			}
		}
		return new CorpusDashboardSnapshot(examStatuses, questions, curriculumState.mappingCoverages(),
				curriculumState.curriculumAvailable(), reviewedBookletIds, assignedExams, importedSubject,
				installedContributorSubject, assignmentId, baselineQuestionIds, baselineAnswerIds,
				removableAssignmentId);
	}

	private CurriculumDashboardState loadCurriculumDashboardState(SqliteDatabase database, Subject subject) {
		if (database == null) {
			throw new NullPointerException("database");
		}
		if (subject == null) {
			throw new NullPointerException("subject");
		}
		CurriculumRepository curriculumRepository = new SqliteCurriculumRepository(database);
		List<SyllabusVersion> versions = curriculumRepository.findVersionsForSubject(subject);
		if (versions.isEmpty()) {

			// Curriculum absence is an onboarding state and must not be confused with a
			// curriculum that simply has no historical version requiring mapping.
			return new CurriculumDashboardState(List.of(), false);
		}
		List<SyllabusVersion> currentVersions = versions.stream().filter(SyllabusVersion::isCurrent).toList();

		// Existing curriculum without a current syllabus is still curriculum data, but
		// it has no valid historical-to-current mapping-review pair.
		if (currentVersions.isEmpty()) {
			return new CurriculumDashboardState(List.of(), true);
		}
		if (currentVersions.size() > 1) {
			throw new IllegalStateException("Working Subject has more than one current syllabus version.");
		}
		SyllabusVersion targetVersion = currentVersions.getFirst();
		CurriculumMappingRepository mappingRepository = new SqliteCurriculumMappingRepository(database);
		CurriculumMappingReviewRepository reviewRepository = new SqliteCurriculumMappingReviewRepository(database);
		CurriculumMappingCoverageService coverageService = new CurriculumMappingCoverageService(curriculumRepository,
				mappingRepository, reviewRepository);

		// Every historical syllabus is reviewed independently against the one current
		// target syllabus.
		List<CurriculumMappingCoverage> coverages = versions.stream().filter(version -> !version.isCurrent())
				.map(version -> coverageService.calculateCoverage(version, targetVersion)).toList();
		return new CurriculumDashboardState(coverages, true);
	}

	private record CurriculumDashboardState(List<CurriculumMappingCoverage> mappingCoverages,
			boolean curriculumAvailable) {

		private CurriculumDashboardState {
			if (mappingCoverages == null) {
				throw new NullPointerException("mappingCoverages");
			}

			// Freeze curriculum reporting before it crosses from the persistence worker to
			// the JavaFX application thread.
			mappingCoverages = List.copyOf(mappingCoverages);
		}
	}
}
