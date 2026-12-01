package au.edu.eq.questionbank.service.audit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import au.edu.eq.questionbank.ApplicationConfig;
import au.edu.eq.questionbank.diagnostics.PerformanceRecorder;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.pdf.PdfStore;
import au.edu.eq.questionbank.repository.assessment.QuestionRepository;
import au.edu.eq.questionbank.repository.assessment.SqliteAnswerWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteBookletApplicabilityReviewRepository;
import au.edu.eq.questionbank.repository.assessment.SqliteExamWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionCaptureService;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionRepository;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumRepository;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumWriter;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.service.curriculum.CurriculumMappingCoverage;
import au.edu.eq.questionbank.service.workpackage.ContributorAssignmentRemovalService;
import au.edu.eq.questionbank.service.workpackage.LegacyAssignmentCaptureFixture;
import au.edu.eq.questionbank.service.workpackage.SqliteContributorAssignmentSessionRepository;

class CorpusDashboardSnapshotLoaderTest {

	@TempDir
	Path directory;

	@Test
	void completionRetainsBaselineProtectionButDisablesUnchangedRemoval() throws Exception {
		var fixture = LegacyAssignmentCaptureFixture.create(directory);
		var db = fixture.contributorDatabase();
		var loader = loader(fixture.contributor());
		var before = loader.load(subject(db), 0);
		assertEquals(fixture.assignment(), before.assignmentId());
		assertEquals(fixture.assignment(), before.removableAssignmentId());
		assertTrue(before.installedContributorSubject());
		assertEquals(3, before.baselineQuestionIds().size());
		var empty = LegacyAssignmentCaptureFixture.question(db, "6");
		assertTrue(before.baselineQuestionIds().contains(empty.getId()));
		new SqliteQuestionCaptureService(db).save(LegacyAssignmentCaptureFixture.request(empty));
		var completed = loader.load(subject(db), 0);
		assertEquals(before.baselineQuestionIds(), completed.baselineQuestionIds());
		assertNull(completed.removableAssignmentId());
		assertTrue(before.questions().stream().filter(q -> q.getId() == empty.getId()).findFirst().orElseThrow()
				.getContentParts().isEmpty());
		assertFalse(completed.questions().stream().filter(q -> q.getId() == empty.getId()).findFirst().orElseThrow()
				.getContentParts().isEmpty());
		new SqliteContributorAssignmentSessionRepository(db).clearActive();
		var inactive = loader.load(subject(db), 0);
		assertNull(inactive.assignmentId());
		assertNull(inactive.removableAssignmentId());
		assertTrue(inactive.installedContributorSubject());
		assertTrue(inactive.questions().isEmpty());
		assertTrue(inactive.examStatuses().isEmpty());
		assertTrue(inactive.baselineQuestionIds().isEmpty());
		assertEquals(3, new SqliteQuestionRepository(db).findAll().size());
	}

	@Test
	void distinguishesNoCurriculumFromNoCurrentVersionAndLoadsHistoricalPairs() throws Exception {
		var config = ApplicationConfig.fromDataRoot(directory);
		var db = new SqliteDatabase(config.databasePath());
		db.initialiseSchema();
		var writer = new SqliteCurriculumWriter(db);
		var subject = writer.insertSubject("Biology");
		var loader = loader(config);
		assertFalse(loader.load(subject, 0).curriculumAvailable());
		var historical = writer.insertSyllabusVersion(subject, "2019", false);
		var noCurrent = loader.load(subject, 0);
		assertTrue(noCurrent.curriculumAvailable());
		assertTrue(noCurrent.mappingCoverages().isEmpty());
		var current = writer.insertSyllabusVersion(subject, "2025", true);
		var paired = loader.load(subject, 0);
		assertEquals(1, paired.mappingCoverages().size());
		assertEquals(historical, paired.mappingCoverages().getFirst().sourceVersion());
		assertEquals(current, paired.mappingCoverages().getFirst().targetVersion());
		assertNull(paired.assignmentId());
		assertFalse(paired.importedSubject());
		assertFalse(paired.installedContributorSubject());
	}

	@Test
	void invalidBaselineFailsLoadingInsteadOfPublishingUnprotectedQuestions() throws Exception {
		var fixture = LegacyAssignmentCaptureFixture.create(directory);
		var db = fixture.contributorDatabase();
		try (var connection = db.openConnection(); var statement = connection.createStatement()) {

			// Deliberate corruption in disposable data, not a production write path.
			statement.execute("DROP TRIGGER trg_contributor_assignment_session_no_update");
			statement.executeUpdate(
					"UPDATE contributor_assignment_sessions SET records_sha256 = '" + "0".repeat(64) + "'");
		}
		var failure = assertThrows(SQLException.class, () -> loader(fixture.contributor()).load(subject(db), 0));
		assertTrue(failure.getMessage().contains("baseline failed integrity check"));
	}

	@Test
	void readsQuestionsOnceAndRetainsCoordinatorLocksAndDiagnosticOrdering() throws Exception {
		var fixture = LegacyAssignmentCaptureFixture.create(directory);
		var db = fixture.database();
		var subject = subject(db);
		var delegate = new SqliteQuestionRepository(db);
		var reads = new AtomicInteger();
		QuestionRepository questions = (QuestionRepository) Proxy.newProxyInstance(
				QuestionRepository.class.getClassLoader(), new Class<?>[] { QuestionRepository.class },
				(_, method, arguments) -> {
					if (method.getName().equals("findAll")) {
						reads.incrementAndGet();
					}
					return method.invoke(delegate, arguments);
				});
		Path csv = directory.resolve("diagnostics.csv");
		var recorder = new PerformanceRecorder(true, csv);
		var loaded = loader(fixture.coordinator(), questions, recorder).load(subject, 41);
		assertEquals(1, reads.get());
		assertEquals(3, loaded.questions().size());
		assertEquals(1, loaded.examStatuses().size());
		assertEquals("Physics contributor",
				loaded.coordinatorExamLocks().get(loaded.examStatuses().getFirst().exam().getId()));
		assertEquals(1, loaded.mappingCoverages().size());
		var rows = Files.readAllLines(csv).stream().skip(1).map(row -> row.split(",")).toList();
		assertEquals(List.of("dashboard.curriculum", "dashboard.question.findAll", "dashboard.audit",
				"dashboard.reviews", "dashboard.locks", "dashboard.authority.load"),
				rows.stream().map(row -> row[3]).toList());
		assertTrue(rows.stream().allMatch(row -> row[2].equals("41") && row[5].equals("true")));
		assertEquals("3", rows.get(1)[6]);
		assertEquals("1", rows.get(2)[6]);
	}

	@Test
	void repositoryFailureMarksDiagnosticAndDoesNotContinueAudit() throws Exception {
		var config = ApplicationConfig.fromDataRoot(directory);
		var db = new SqliteDatabase(config.databasePath());
		db.initialiseSchema();
		var subject = new SqliteCurriculumWriter(db).insertSubject("Biology");
		var expected = new IllegalStateException("Injected Question read failure");
		QuestionRepository questions = (QuestionRepository) Proxy.newProxyInstance(
				QuestionRepository.class.getClassLoader(), new Class<?>[] { QuestionRepository.class }, (_, _, _) -> {
					throw expected;
				});
		Path csv = directory.resolve("failure.csv");
		var loader = loader(config, questions, new PerformanceRecorder(true, csv));
		assertSame(expected, assertThrows(IllegalStateException.class, () -> loader.load(subject, 7)));
		var rows = Files.readAllLines(csv).stream().skip(1).map(row -> row.split(",")).toList();
		assertEquals(2, rows.size());
		assertEquals("dashboard.question.findAll", rows.getLast()[3]);
		assertEquals("false", rows.getLast()[5]);
	}

	@Test
	void snapshotDefensivelyCopiesEveryCollectionAndValidatesRemovalScope() {
		var statuses = new ArrayList<ExamCorpusStatus>();
		var questions = new ArrayList<Question>();
		var coverages = new ArrayList<CurriculumMappingCoverage>();
		var reviewed = new HashSet<>(Set.of(2L));
		var locks = new HashMap<Long, String>();
		locks.put(3L, "Contributor");
		var baselineQuestions = new HashSet<>(Set.of(4L));
		var baselineAnswers = new HashSet<>(Set.of(5L));
		UUID assignment = UUID.randomUUID();
		var snapshot = new CorpusDashboardSnapshot(statuses, questions, coverages, true, reviewed, locks, false, true,
				assignment, baselineQuestions, baselineAnswers, assignment);
		statuses.add(null);
		questions.add(null);
		coverages.add(null);
		reviewed.clear();
		locks.clear();
		baselineQuestions.clear();
		baselineAnswers.clear();
		assertTrue(snapshot.examStatuses().isEmpty());
		assertTrue(snapshot.questions().isEmpty());
		assertTrue(snapshot.mappingCoverages().isEmpty());
		assertEquals(Set.of(2L), snapshot.reviewedBookletIds());
		assertEquals("Contributor", snapshot.coordinatorExamLocks().get(3L));
		assertEquals(Set.of(4L), snapshot.baselineQuestionIds());
		assertEquals(Set.of(5L), snapshot.baselineAnswerIds());
		assertThrows(UnsupportedOperationException.class, () -> snapshot.questions().add(null));
		assertThrows(UnsupportedOperationException.class, () -> snapshot.coordinatorExamLocks().clear());
		assertThrows(UnsupportedOperationException.class, () -> snapshot.baselineQuestionIds().clear());
		assertThrows(IllegalArgumentException.class, () -> new CorpusDashboardSnapshot(List.of(), List.of(), List.of(),
				false, Set.of(), Map.of(), false, true, assignment, Set.of(), Set.of(), UUID.randomUUID()));
	}

	@Test
	void snapshotValidationFailureWithholdsRemovalWithoutPreventingInspection() throws Exception {
		var fixture = LegacyAssignmentCaptureFixture.create(directory);
		var db = fixture.contributorDatabase();

		// Damage only a disposable fixture's schema so the removal service cannot
		// validate its consistent snapshot. Ordinary read-only inspection still works.
		try (var connection = db.openConnection(); var statement = connection.createStatement()) {
			statement.execute("DROP TRIGGER trg_contributor_assignment_session_no_update");
		}
		assertThrows(SQLException.class,
				() -> new ContributorAssignmentRemovalService(db).canRemoveUnchanged(fixture.assignment()));
		var snapshot = loader(fixture.contributor()).load(subject(db), 0);
		assertEquals(fixture.assignment(), snapshot.assignmentId());
		assertNull(snapshot.removableAssignmentId());
		assertEquals(3, snapshot.questions().size());
		assertEquals(3, snapshot.baselineQuestionIds().size());
	}

	private CorpusDashboardSnapshotLoader loader(ApplicationConfig config) {
		var db = new SqliteDatabase(config.databasePath());
		return loader(config, new SqliteQuestionRepository(db),
				new PerformanceRecorder(false, directory.resolve("unused.csv")));
	}

	private CorpusDashboardSnapshotLoader loader(ApplicationConfig config, QuestionRepository questions,
			PerformanceRecorder recorder) {
		var db = new SqliteDatabase(config.databasePath());
		var exams = new SqliteExamWriter(db);
		var audit = new ExamCorpusAuditService(exams, new SqliteAnswerWriter(db, exams), questions,
				new PdfStore(config.dataRoot()));
		return new CorpusDashboardSnapshotLoader(db, questions, audit,
				new SqliteBookletApplicabilityReviewRepository(db), recorder);
	}

	private Subject subject(SqliteDatabase database) {
		return new SqliteCurriculumRepository(database).findAllSubjects().getFirst();
	}
}
