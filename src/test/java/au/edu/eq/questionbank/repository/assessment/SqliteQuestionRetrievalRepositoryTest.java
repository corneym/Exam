package au.edu.eq.questionbank.repository.assessment;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.util.ArrayList;
import java.util.List;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import au.edu.eq.questionbank.diagnostics.PerformanceOperation;
import au.edu.eq.questionbank.diagnostics.PerformanceRecorder;
import au.edu.eq.questionbank.importer.curriculum.CurriculumImportRow;
import au.edu.eq.questionbank.model.CurriculumNode;
import au.edu.eq.questionbank.model.Descriptor;
import au.edu.eq.questionbank.model.ExamBooklet;
import au.edu.eq.questionbank.model.MappingStatus;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.model.SyllabusVersion;
import au.edu.eq.questionbank.model.Topic;
import au.edu.eq.questionbank.model.Unit;
import au.edu.eq.questionbank.repository.curriculum.HistoricalCurriculumMappingFixture;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumImporter;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumMappingReviewWriter;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumRepository;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumWriter;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.repository.sqlite.SqliteDirectChanges;
import au.edu.eq.questionbank.repository.sqlite.SqliteReadProbe;

class SqliteQuestionRetrievalRepositoryTest {

	@TempDir
	Path tempDirectory;

	@Test
	void duplicateRequestedNodesProduceUniqueMatches() throws Exception {
		Fixture fixture = createFixture("duplicate-requested-nodes.db");
		SqliteDatabase reopenedDatabase = new SqliteDatabase(fixture.databasePath());
		reopenedDatabase.initialiseSchema();
		CurriculumNode currentDescriptor = reloadCurrentDescriptor(reopenedDatabase, fixture);
		SqliteQuestionRepository repository = new SqliteQuestionRepository(reopenedDatabase);

		// Repeating the same requested node must not multiply
		// persisted applicability matches.
		List<CurriculumNode> duplicateNodes = List.of(currentDescriptor, currentDescriptor, currentDescriptor);
		List<QuestionApplicabilityMatch> broadMatches = repository.findApplicableToNodes(duplicateNodes);
		assertEquals(
				List.of(fixture.directQuestionId(), fixture.confirmedQuestionId(), fixture.secondConfirmedQuestionId()),
				broadMatches.stream().map(match -> match.getQuestion().getId()).toList());

		// Each Question has one match for this current Descriptor.
		assertEquals(List.of(currentDescriptor.getId(), currentDescriptor.getId(), currentDescriptor.getId()),
				broadMatches.stream().map(match -> match.getCurrentNode().getId()).toList());

		// The selective SQL path must apply the same normalisation.
		List<QuestionApplicabilityMatch> selectedMatches = repository.findApplicableToNodesForQuestion(duplicateNodes,
				fixture.confirmedQuestionId(), 0);
		assertEquals(1, selectedMatches.size());
		QuestionApplicabilityMatch selectedMatch = selectedMatches.getFirst();
		assertEquals(fixture.confirmedQuestionId(), selectedMatch.getQuestion().getId());
		assertEquals(currentDescriptor.getId(), selectedMatch.getCurrentNode().getId());

		// Current applicability must not overwrite the historical
		// classification of the selected Question.
		assertEquals(fixture.confirmedSourceDescriptorId(), selectedMatch.getQuestion().getClassification().getId());
	}

	@Test
	void mixedMappingReviewStatesRemainIsolatedAfterReopen() throws Exception {
		Fixture fixture = createFixture("mixed-mapping-review-states.db");
		SqliteDatabase database = new SqliteDatabase(fixture.databasePath());
		database.initialiseSchema();
		SqliteCurriculumRepository curriculumRepository = new SqliteCurriculumRepository(database);
		SyllabusVersion historicalVersion = curriculumRepository.findVersionById(fixture.historicalVersionId())
				.orElseThrow();
		SyllabusVersion currentVersion = curriculumRepository.findVersionById(fixture.currentVersionId()).orElseThrow();
		Topic historicalTopic = (Topic) curriculumRepository.findByCode(historicalVersion, "1.1").orElseThrow();
		SqliteCurriculumWriter curriculumWriter = new SqliteCurriculumWriter(database);
		Descriptor noMatchSource = curriculumWriter.insertDescriptor(historicalTopic, "1.1.4",
				"No equivalent current descriptor", 4);
		Descriptor unreviewedSource = curriculumWriter.insertDescriptor(historicalTopic, "1.1.5",
				"Unreviewed historical descriptor", 5);
		Subject chemistry = historicalVersion.getSubject();
		SqliteExamImporter examImporter = new SqliteExamImporter(database, new SqliteExamWriter(database));
		ExamBooklet historicalBooklet = examImporter.importExam(chemistry, "QCAA", 2019, "External Assessment",
				"Paper 1", "Chemistry/2019/paper1.pdf");
		SqliteQuestionRepository questionRepository = new SqliteQuestionRepository(database);
		Question noMatchQuestion = questionRepository.save(historicalBooklet, "Q5", "", 2, List.of(), noMatchSource,
				false);
		Question unreviewedQuestion = questionRepository.save(historicalBooklet, "Q6", "", 2, List.of(),
				unreviewedSource, false);

		// Record an explicit NO_MATCH decision for one source.
		// Leave the other source completely unreviewed.
		SqliteCurriculumMappingReviewWriter reviewWriter = new SqliteCurriculumMappingReviewWriter(database);
		reviewWriter.confirmNoMatch(noMatchSource, currentVersion);

		// Reopen SQLite before examining the persisted retrieval state.
		SqliteDatabase reopenedDatabase = new SqliteDatabase(fixture.databasePath());
		reopenedDatabase.initialiseSchema();
		CurriculumNode currentDescriptor = reloadCurrentDescriptor(reopenedDatabase, fixture);
		SqliteQuestionRepository reopenedRepository = new SqliteQuestionRepository(reopenedDatabase);
		List<CurriculumNode> requestedNodes = List.of(currentDescriptor);
		List<QuestionApplicabilityMatch> broadMatches = reopenedRepository.findApplicableToNodes(requestedNodes);

		// Direct-current and confirmed historical Questions remain
		// retrievable. Suggested, NO_MATCH and unreviewed Questions
		// must not create false applicability.
		assertEquals(
				List.of(fixture.directQuestionId(), fixture.confirmedQuestionId(), fixture.secondConfirmedQuestionId()),
				broadMatches.stream().map(match -> match.getQuestion().getId()).toList());
		for (QuestionApplicabilityMatch match : broadMatches) {
			assertEquals(currentDescriptor.getId(), match.getCurrentNode().getId());
		}

		// Selected retrieval must also exclude all three invalid
		// historical applicability states without reconstructing
		// unrelated Questions.
		for (long questionId : List.of(fixture.suggestedQuestionId(), noMatchQuestion.getId(),
				unreviewedQuestion.getId())) {
			List<QuestionApplicabilityMatch> selectedMatches;
			SqliteReadProbe.Snapshot measurements;
			try (SqliteReadProbe probe = SqliteReadProbe.begin()) {
				selectedMatches = reopenedRepository.findApplicableToNodesForQuestion(requestedNodes, questionId, 0);
				measurements = probe.snapshot();
			}
			assertTrue(selectedMatches.isEmpty(), "Unexpected applicability for Question " + questionId);
			assertEquals(0, measurements.questionsReconstructed(),
					"Unexpected reconstruction for Question " + questionId);
		}

		// A confirmed historical Question remains selectively
		// retrievable with its original classification.
		List<QuestionApplicabilityMatch> confirmedMatches = reopenedRepository
				.findApplicableToNodesForQuestion(requestedNodes, fixture.confirmedQuestionId(), 0);
		assertEquals(1, confirmedMatches.size());
		assertEquals(fixture.confirmedSourceDescriptorId(),
				confirmedMatches.getFirst().getQuestion().getClassification().getId());

		// Missing current applicability does not imply that the
		// original historical Question or classification was deleted.
		Question reloadedNoMatchQuestion = reopenedRepository.findById(noMatchQuestion.getId()).orElseThrow();
		Question reloadedUnreviewedQuestion = reopenedRepository.findById(unreviewedQuestion.getId()).orElseThrow();
		assertEquals(noMatchSource.getId(), reloadedNoMatchQuestion.getClassification().getId());
		assertEquals(unreviewedSource.getId(), reloadedUnreviewedQuestion.getClassification().getId());
	}

	@Test
	void noLongerCurrentTargetDoesNotCreateRetrievalMatches() throws Exception {
		Fixture fixture = createFixture("non-current-target.db");
		SqliteDatabase database = new SqliteDatabase(fixture.databasePath());
		database.initialiseSchema();
		CurriculumNode staleCurrentDescriptor = reloadCurrentDescriptor(database, fixture);
		try (Connection connection = database.openConnection();
				PreparedStatement statement = connection.prepareStatement("""
						UPDATE syllabus_versions
						SET is_current = 0
						WHERE id = ?
						""")) {
			statement.setLong(1, fixture.currentVersionId());
			assertEquals(1, SqliteDirectChanges.executeUpdate(statement));
		}
		SqliteDatabase reopenedDatabase = new SqliteDatabase(fixture.databasePath());
		reopenedDatabase.initialiseSchema();
		QuestionRetrievalRepository repository = new SqliteQuestionRepository(reopenedDatabase);
		List<QuestionApplicabilityMatch> matches = repository.findApplicableToNodes(List.of(staleCurrentDescriptor));
		assertEquals(0, matches.size());
	}

	@Test
	void recordsCorrelatedSqlAndReconstructionTimings() throws Exception {
		Fixture fixture = createFixture("batch-11-diagnostics.db");
		SqliteDatabase database = new SqliteDatabase(fixture.databasePath());
		database.initialiseSchema();
		CurriculumNode currentDescriptor = reloadCurrentDescriptor(database, fixture);
		Path csv = tempDirectory.resolve("performance.csv");
		PerformanceRecorder recorder = new PerformanceRecorder(true, csv);
		SqliteQuestionRepository repository = new SqliteQuestionRepository(database, recorder);
		List<QuestionApplicabilityMatch> matches;
		try (PerformanceOperation parent = recorder.start("test.applicability")) {
			matches = repository.findApplicableToNodes(List.of(currentDescriptor), parent.id());
			parent.resultCount(matches.size());
		}
		assertEquals(3, matches.size());
		List<String[]> records = Files.readAllLines(csv).stream().skip(1).map(line -> line.split(",", -1)).toList();
		String[] parent = records.stream().filter(row -> row[3].equals("test.applicability")).findFirst().orElseThrow();
		String[] sql = records.stream().filter(row -> row[3].equals("search.repository.sql")).findFirst().orElseThrow();
		String[] rows = records.stream().filter(row -> row[3].equals("search.repository.rows")).findFirst()
				.orElseThrow();
		String[] reconstruction = records.stream().filter(row -> row[3].equals("search.repository.reconstruct"))
				.findFirst().orElseThrow();

		// SQL and reconstruction belong to the same retrieval request.
		assertEquals(parent[1], sql[2]);
		assertEquals(parent[1], reconstruction[2]);

		// Row iteration is nested within the SQL measurement.
		assertEquals(sql[1], rows[2]);
		for (String[] record : List.of(sql, rows, reconstruction)) {
			assertTrue(Boolean.parseBoolean(record[5]));
			assertEquals(3, Long.parseLong(record[6]));
		}
	}

	@Test
	void rejectsInvalidRetrievalNodes() throws Exception {
		Fixture fixture = createFixture("invalid-search-nodes.db");
		SqliteDatabase reopenedDatabase = new SqliteDatabase(fixture.databasePath());
		reopenedDatabase.initialiseSchema();
		SqliteCurriculumRepository curriculumRepository = new SqliteCurriculumRepository(reopenedDatabase);
		SyllabusVersion currentVersion = curriculumRepository.findVersionById(fixture.currentVersionId()).orElseThrow();
		CurriculumNode currentDescriptor = curriculumRepository
				.findByCode(currentVersion, fixture.currentDescriptorCode()).orElseThrow();
		SyllabusVersion historicalVersion = curriculumRepository.findVersionById(fixture.historicalVersionId())
				.orElseThrow();
		CurriculumNode historicalDescriptor = curriculumRepository
				.findByCode(historicalVersion, fixture.confirmedSourceDescriptorCode()).orElseThrow();
		CurriculumNode currentUnit = curriculumRepository.findByCode(currentVersion, "1").orElseThrow();
		QuestionRetrievalRepository repository = new SqliteQuestionRepository(reopenedDatabase);

		// Broad retrieval rejects malformed input before SQL execution.
		assertThrows(NullPointerException.class, () -> repository.findApplicableToNodes(null));
		assertThrows(IllegalArgumentException.class, () -> repository.findApplicableToNodes(List.of()));
		assertThrows(IllegalArgumentException.class,
				() -> repository.findApplicableToNodes(List.of(historicalDescriptor)));
		assertThrows(IllegalArgumentException.class, () -> repository.findApplicableToNodes(List.of(currentUnit)));
		List<CurriculumNode> nodesWithNull = new ArrayList<>();
		nodesWithNull.add(currentDescriptor);
		nodesWithNull.add(null);
		assertThrows(NullPointerException.class, () -> repository.findApplicableToNodes(nodesWithNull));

		// Selected-Question retrieval shares the same node-validation
		// boundary and must not bypass it.
		long selectedQuestionId = fixture.confirmedQuestionId();
		assertThrows(NullPointerException.class,
				() -> repository.findApplicableToNodesForQuestion(null, selectedQuestionId, 0));
		assertThrows(NullPointerException.class,
				() -> repository.findApplicableToNodesForQuestion(nodesWithNull, selectedQuestionId, 0));
		assertThrows(IllegalArgumentException.class,
				() -> repository.findApplicableToNodesForQuestion(List.of(), selectedQuestionId, 0));
		assertThrows(IllegalArgumentException.class, () -> repository
				.findApplicableToNodesForQuestion(List.of(historicalDescriptor), selectedQuestionId, 0));
		assertThrows(IllegalArgumentException.class,
				() -> repository.findApplicableToNodesForQuestion(List.of(currentUnit), selectedQuestionId, 0));

		// A suggested mapping must not be treated as confirmed
		// applicability when the input is valid.
		assertEquals(0, repository.findApplicableToNodes(List.of(currentDescriptor)).stream()
				.filter(match -> match.getQuestion().getId() == fixture.suggestedQuestionId()).count());
	}

	@Test
	void retrievesDirectAndConfirmedHistoricalQuestionsAfterReopen() throws Exception {
		Fixture fixture = createFixture("direct-and-confirmed.db");
		SqliteDatabase reopenedDatabase = new SqliteDatabase(fixture.databasePath());
		reopenedDatabase.initialiseSchema();
		CurriculumNode currentDescriptor = reloadCurrentDescriptor(reopenedDatabase, fixture);
		QuestionRetrievalRepository repository = new SqliteQuestionRepository(reopenedDatabase);
		List<QuestionApplicabilityMatch> matches = repository.findApplicableToNodes(List.of(currentDescriptor));
		assertEquals(3, matches.size());
		assertEquals(fixture.directQuestionId(), matches.get(0).getQuestion().getId());
		assertEquals(fixture.confirmedQuestionId(), matches.get(1).getQuestion().getId());
		assertEquals(fixture.secondConfirmedQuestionId(), matches.get(2).getQuestion().getId());
		for (QuestionApplicabilityMatch match : matches) {
			assertEquals(currentDescriptor.getId(), match.getCurrentNode().getId());
		}
		assertEquals(currentDescriptor.getId(), matches.get(0).getQuestion().getClassification().getId());
		assertEquals(fixture.confirmedSourceDescriptorId(), matches.get(1).getQuestion().getClassification().getId());
	}

	@Test
	void retrievesQuestionFromImportedThreeLevelCurriculumAfterReopen() throws Exception {
		Path databasePath = tempDirectory.resolve("three-level-retrieval.db");
		SqliteDatabase database = new SqliteDatabase(databasePath);
		database.initialiseSchema();
		SqliteCurriculumWriter curriculumWriter = new SqliteCurriculumWriter(database);
		SqliteCurriculumImporter curriculumImporter = new SqliteCurriculumImporter(database, curriculumWriter);
		curriculumImporter.importSyllabus("Psychology", "2025", true,
				List.of(new CurriculumImportRow("2", "Individual development"),
						new CurriculumImportRow("2.3", "Psychological disorders"),
						new CurriculumImportRow("2.3.5", "Describe approaches to diagnosis")));
		SqliteCurriculumRepository curriculumRepository = new SqliteCurriculumRepository(database);
		Subject psychology = curriculumRepository.findAllSubjects().stream()
				.filter(subject -> subject.getName().equals("Psychology")).findFirst().orElseThrow();
		SyllabusVersion syllabus2025 = curriculumRepository.findVersionsForSubject(psychology).stream()
				.filter(SyllabusVersion::isCurrent).findFirst().orElseThrow();
		CurriculumNode descriptor = curriculumRepository.findByCode(syllabus2025, "2.3.5").orElseThrow();
		assertEquals(Descriptor.class, descriptor.getClass());
		assertEquals("2.3", descriptor.getParent().getCode());
		assertEquals(Topic.class, descriptor.getParent().getClass());
		SqliteExamWriter examWriter = new SqliteExamWriter(database);
		SqliteExamImporter examImporter = new SqliteExamImporter(database, examWriter);
		ExamBooklet booklet = examImporter.importExam(psychology, "QCAA", 2025, "External Assessment", "Paper 1",
				"Psychology/2025/paper1.pdf");
		SqliteQuestionRepository questionRepository = new SqliteQuestionRepository(database);
		Question storedQuestion = questionRepository.save(booklet, "Q1", "", 2, List.of(), descriptor, false);
		SqliteDatabase reopenedDatabase = new SqliteDatabase(databasePath);
		reopenedDatabase.initialiseSchema();
		SqliteCurriculumRepository reopenedCurriculumRepository = new SqliteCurriculumRepository(reopenedDatabase);
		SyllabusVersion reopenedSyllabus = reopenedCurriculumRepository.findVersionById(syllabus2025.getId())
				.orElseThrow();
		CurriculumNode reopenedDescriptor = reopenedCurriculumRepository.findByCode(reopenedSyllabus, "2.3.5")
				.orElseThrow();
		assertEquals(Descriptor.class, reopenedDescriptor.getClass());
		assertEquals("2.3", reopenedDescriptor.getParent().getCode());
		assertEquals(Topic.class, reopenedDescriptor.getParent().getClass());
		QuestionRetrievalRepository retrievalRepository = new SqliteQuestionRepository(reopenedDatabase);
		List<QuestionApplicabilityMatch> matches = retrievalRepository
				.findApplicableToNodes(List.of(reopenedDescriptor));
		assertEquals(1, matches.size());
		assertEquals(storedQuestion.getId(), matches.get(0).getQuestion().getId());
		assertEquals(reopenedDescriptor.getId(), matches.get(0).getCurrentNode().getId());
		assertEquals("2.3.5", matches.get(0).getQuestion().getClassification().getCode());
	}

	@Test
	void selectiveApplicabilityMatchesBroadRetrievalWithoutReconstructingOtherQuestions() throws Exception {
		Fixture fixture = createFixture("selective-applicability.db");
		SqliteDatabase database = new SqliteDatabase(fixture.databasePath());
		database.initialiseSchema();
		CurriculumNode currentDescriptor = reloadCurrentDescriptor(database, fixture);
		SqliteQuestionRepository repository = new SqliteQuestionRepository(database);
		List<CurriculumNode> nodes = List.of(currentDescriptor);
		long selectedId = fixture.confirmedQuestionId();

		// Establish the authoritative broad-result comparison.
		List<QuestionApplicabilityMatch> broadMatches = repository.findApplicableToNodes(nodes);
		List<Long> expectedPlacementIds = broadMatches.stream()
				.filter(match -> match.getQuestion().getId() == selectedId).map(match -> match.getCurrentNode().getId())
				.toList();
		assertEquals(3, broadMatches.size());
		assertEquals(List.of(currentDescriptor.getId()), expectedPlacementIds);
		List<QuestionApplicabilityMatch> selectedMatches;
		SqliteReadProbe.Snapshot measurements;
		try (SqliteReadProbe probe = SqliteReadProbe.begin()) {
			selectedMatches = repository.findApplicableToNodesForQuestion(nodes, selectedId, 0);
			measurements = probe.snapshot();
		}
		List<Long> actualPlacementIds = selectedMatches.stream().map(match -> match.getCurrentNode().getId()).toList();
		assertEquals(expectedPlacementIds, actualPlacementIds);
		assertEquals(1, selectedMatches.size());

		// Retain historical classification rather than replacing it
		// with the current-syllabus Descriptor.
		assertEquals(fixture.confirmedSourceDescriptorId(),
				selectedMatches.getFirst().getQuestion().getClassification().getId());

		// The production regression: do not reconstruct unrelated Questions.
		assertEquals(1, measurements.questionsReconstructed());
	}

	@Test
	void selectiveApplicabilityReturnsEmptyForUnmappedAndMissingQuestions() throws Exception {
		Fixture fixture = createFixture("selective-no-match.db");
		SqliteDatabase database = new SqliteDatabase(fixture.databasePath());
		database.initialiseSchema();
		CurriculumNode currentDescriptor = reloadCurrentDescriptor(database, fixture);
		SqliteQuestionRepository repository = new SqliteQuestionRepository(database);
		List<CurriculumNode> nodes = List.of(currentDescriptor);

		// A suggested mapping must not be treated as confirmed applicability.
		List<QuestionApplicabilityMatch> suggestedMatches;
		SqliteReadProbe.Snapshot measurements;
		try (SqliteReadProbe probe = SqliteReadProbe.begin()) {
			suggestedMatches = repository.findApplicableToNodesForQuestion(nodes, fixture.suggestedQuestionId(), 0);
			measurements = probe.snapshot();
		}
		assertTrue(suggestedMatches.isEmpty());
		assertEquals(0, measurements.questionsReconstructed());

		// A missing Question has no applicability.
		assertTrue(repository.findApplicableToNodesForQuestion(nodes, Long.MAX_VALUE, 0).isEmpty());

		// Invalid identifiers must not silently trigger a broad retrieval.
		assertThrows(IllegalArgumentException.class, () -> repository.findApplicableToNodesForQuestion(nodes, 0, 0));
		assertThrows(IllegalArgumentException.class, () -> repository.findApplicableToNodesForQuestion(nodes, -1, 0));
	}

	@Test
	void suggestedMappingDoesNotCreateRetrievalMatchAfterReopen() throws Exception {
		Fixture fixture = createFixture("suggested-excluded.db");
		SqliteDatabase reopenedDatabase = new SqliteDatabase(fixture.databasePath());
		reopenedDatabase.initialiseSchema();
		CurriculumNode currentDescriptor = reloadCurrentDescriptor(reopenedDatabase, fixture);
		QuestionRetrievalRepository repository = new SqliteQuestionRepository(reopenedDatabase);
		List<QuestionApplicabilityMatch> matches = repository.findApplicableToNodes(List.of(currentDescriptor));
		assertFalse(matches.stream().anyMatch(match -> match.getQuestion().getId() == fixture.suggestedQuestionId()));
	}

	private Fixture createFixture(String databaseName) throws Exception {
		Path databasePath = tempDirectory.resolve(databaseName);
		SqliteDatabase database = new SqliteDatabase(databasePath);
		database.initialiseSchema();
		SqliteCurriculumWriter curriculumWriter = new SqliteCurriculumWriter(database);
		Subject chemistry = curriculumWriter.insertSubject("Chemistry");
		SyllabusVersion historicalVersion = curriculumWriter.insertSyllabusVersion(chemistry, "2019", false);
		Unit historicalUnit = curriculumWriter.insertUnit(historicalVersion, "1", "Historical unit", 1);
		Topic historicalTopic = curriculumWriter.insertTopic(historicalUnit, "1.1", "Historical topic", 1);
		Descriptor confirmedSourceDescriptor = curriculumWriter.insertDescriptor(historicalTopic, "1.1.1",
				"Confirmed historical descriptor", 1);
		Descriptor suggestedSourceDescriptor = curriculumWriter.insertDescriptor(historicalTopic, "1.1.2",
				"Suggested historical descriptor", 2);
		Descriptor secondConfirmedSourceDescriptor = curriculumWriter.insertDescriptor(historicalTopic, "1.1.3",
				"Second confirmed historical descriptor", 3);
		SyllabusVersion currentVersion = curriculumWriter.insertSyllabusVersion(chemistry, "2025", true);
		Unit currentUnit = curriculumWriter.insertUnit(currentVersion, "1", "Current unit", 1);
		Topic currentTopic = curriculumWriter.insertTopic(currentUnit, "1.1", "Current topic", 1);
		Descriptor currentDescriptor = curriculumWriter.insertDescriptor(currentTopic, "1.1.1", "Current descriptor",
				1);
		SqliteExamWriter examWriter = new SqliteExamWriter(database);
		SqliteExamImporter examImporter = new SqliteExamImporter(database, examWriter);
		ExamBooklet currentBooklet = examImporter.importExam(chemistry, "QCAA", 2025, "External Assessment", "Paper 1",
				"Chemistry/2025/paper1.pdf");
		ExamBooklet historicalBooklet = examImporter.importExam(chemistry, "QCAA", 2019, "External Assessment",
				"Paper 1", "Chemistry/2019/paper1.pdf");
		SqliteQuestionRepository questionRepository = new SqliteQuestionRepository(database);
		Question directQuestion = questionRepository.save(currentBooklet, "Q1", "", 2, List.of(), currentDescriptor,
				false);
		Question confirmedQuestion = questionRepository.save(historicalBooklet, "Q2", "", 3, List.of(),
				confirmedSourceDescriptor, false);
		Question suggestedQuestion = questionRepository.save(historicalBooklet, "Q3", "", 4, List.of(),
				suggestedSourceDescriptor, false);
		Question secondConfirmedQuestion = questionRepository.save(historicalBooklet, "Q4", "", 5, List.of(),
				secondConfirmedSourceDescriptor, false);

		// Historical applicability must not depend on the presence of review metadata.
		HistoricalCurriculumMappingFixture.insertWithoutReview(database, confirmedSourceDescriptor, currentDescriptor,
				MappingStatus.CONFIRMED);
		HistoricalCurriculumMappingFixture.insertWithoutReview(database, suggestedSourceDescriptor, currentDescriptor,
				MappingStatus.SUGGESTED);
		HistoricalCurriculumMappingFixture.insertWithoutReview(database, secondConfirmedSourceDescriptor,
				currentDescriptor, MappingStatus.CONFIRMED);
		return new Fixture(databasePath, historicalVersion.getId(), currentVersion.getId(),
				confirmedSourceDescriptor.getId(), confirmedSourceDescriptor.getCode(), currentDescriptor.getCode(),
				directQuestion.getId(), confirmedQuestion.getId(), suggestedQuestion.getId(),
				secondConfirmedQuestion.getId());
	}

	private CurriculumNode reloadCurrentDescriptor(SqliteDatabase database, Fixture fixture) {
		SqliteCurriculumRepository curriculumRepository = new SqliteCurriculumRepository(database);
		SyllabusVersion currentVersion = curriculumRepository.findVersionById(fixture.currentVersionId()).orElseThrow();
		return curriculumRepository.findByCode(currentVersion, fixture.currentDescriptorCode()).orElseThrow();
	}

	private record Fixture(Path databasePath, long historicalVersionId, long currentVersionId,
			long confirmedSourceDescriptorId, String confirmedSourceDescriptorCode, String currentDescriptorCode,
			long directQuestionId, long confirmedQuestionId, long suggestedQuestionId, long secondConfirmedQuestionId) {
	}
}
