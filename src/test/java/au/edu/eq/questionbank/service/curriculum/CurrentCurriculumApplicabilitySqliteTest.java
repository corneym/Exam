package au.edu.eq.questionbank.service.curriculum;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Statement;
import java.util.List;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import au.edu.eq.questionbank.model.CurriculumMappingReviewOutcome;
import au.edu.eq.questionbank.model.CurriculumNode;
import au.edu.eq.questionbank.model.Descriptor;
import au.edu.eq.questionbank.model.ExamBooklet;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.model.Subtopic;
import au.edu.eq.questionbank.model.SyllabusVersion;
import au.edu.eq.questionbank.model.Topic;
import au.edu.eq.questionbank.model.Unit;
import au.edu.eq.questionbank.repository.assessment.SqliteExamImporter;
import au.edu.eq.questionbank.repository.assessment.SqliteExamWriter;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionRepository;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumMappingReviewRepository;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumMappingReviewWriter;
import au.edu.eq.questionbank.repository.curriculum.SqliteCurriculumRepository;
import au.edu.eq.questionbank.repository.sqlite.SqliteDatabase;
import au.edu.eq.questionbank.service.retrieval.CurriculumSearchNodeExpansionService;
import au.edu.eq.questionbank.service.retrieval.QuestionRetrievalService;

class CurrentCurriculumApplicabilitySqliteTest {

	// Test environment and collaborators.
	private SqliteDatabase database;
	@TempDir
	Path tempDir;

	// Curriculum and assessment fixtures.
	private Question currentQuestion;
	private Question historicalQuestion;
	private Descriptor source;
	private Subtopic sourceSubtopic;
	private Descriptor sourceSubtopicDescriptorOne;
	private Descriptor sourceSubtopicDescriptorTwo;
	private Question subtopicQuestion;
	private Descriptor targetOne;
	private Descriptor targetSubtopicDescriptorOne;
	private Subtopic targetSubtopicOne;
	private Subtopic targetSubtopicTwo;
	private Descriptor targetTwo;
	private SyllabusVersion targetVersion;

	@Test
	void derivesCurrentApplicabilityFromPersistedConfirmedReview() throws Exception {
		SqliteCurriculumMappingReviewWriter reviewWriter = new SqliteCurriculumMappingReviewWriter(database);
		reviewWriter.confirmMappings(source, targetVersion, List.of(targetOne, targetTwo));
		List<CurriculumNode> currentNodes = reopenedService().findCurrentApplicabilityForQuestion(historicalQuestion,
				0);
		assertEquals(2, currentNodes.size());
		assertEquals(22, currentNodes.get(0).getId());
		assertEquals(23, currentNodes.get(1).getId());
	}

	@Test
	void derivesSubtopicApplicabilityFromPersistedConfirmedReview() throws Exception {
		SqliteCurriculumMappingReviewWriter reviewWriter = new SqliteCurriculumMappingReviewWriter(database);
		reviewWriter.confirmMappings(sourceSubtopic, targetVersion, List.of(targetSubtopicOne, targetSubtopicTwo));
		QuestionRetrievalService service = reopenedService();
		assertEquals(List.of(targetSubtopicOne, targetSubtopicTwo),
				service.findCurrentApplicabilityForQuestion(subtopicQuestion, 0));
	}

	@Test
	void editedReviewIsReflectedAfterEachRepositoryReload() throws Exception {
		SqliteCurriculumMappingReviewWriter reviewWriter = new SqliteCurriculumMappingReviewWriter(database);
		reviewWriter.confirmMappings(source, targetVersion, List.of(targetOne, targetTwo));
		assertEquals(List.of(targetOne, targetTwo),
				reopenedService().findCurrentApplicabilityForQuestion(historicalQuestion, 0));
		reviewWriter.replaceWithNoMatch(source, targetVersion);
		assertTrue(reopenedService().findCurrentApplicabilityForQuestion(historicalQuestion, 0).isEmpty());
		SqliteCurriculumMappingReviewRepository reviewRepository = new SqliteCurriculumMappingReviewRepository(
				database);
		assertEquals(CurriculumMappingReviewOutcome.NO_MATCH,
				reviewRepository.findOutcome(source, targetVersion).orElseThrow());
		reviewWriter.replaceMappings(source, targetVersion, List.of(targetTwo));
		assertEquals(List.of(targetTwo), reopenedService().findCurrentApplicabilityForQuestion(historicalQuestion, 0));
		assertEquals(CurriculumMappingReviewOutcome.MATCHED,
				new SqliteCurriculumMappingReviewRepository(database).findOutcome(source, targetVersion).orElseThrow());
	}

	@Test
	void ignoresPersistedSuggestedAndConfirmedNonCurrentTargets() throws Exception {
		try (Connection connection = database.openConnection(); Statement statement = connection.createStatement()) {
			statement.execute("""
					INSERT INTO curriculum_mappings
					    (source_node_id, target_node_id, mapping_status)
					VALUES
					    (12, 22, 'SUGGESTED'),
					    (12, 32, 'CONFIRMED')
					""");
		}
		assertTrue(reopenedService().findCurrentApplicabilityForQuestion(historicalQuestion, 0).isEmpty());
	}

	@Test
	void persistedDescriptorReviewsProduceSubtopicCoverageAndNoMatchEvidence() throws Exception {
		SqliteCurriculumMappingReviewWriter reviewWriter = new SqliteCurriculumMappingReviewWriter(database);
		reviewWriter.confirmMappings(sourceSubtopicDescriptorOne, targetVersion, List.of(targetSubtopicDescriptorOne));
		reviewWriter.confirmNoMatch(sourceSubtopicDescriptorTwo, targetVersion);
		SubtopicMappingEvidenceService service = new SubtopicMappingEvidenceService(
				new SqliteCurriculumRepository(database), new SqliteCurriculumMappingReviewRepository(database));
		SubtopicMappingEvidence evidence = service.summarise(sourceSubtopic, targetVersion);
		assertEquals(2, evidence.reviewedDescriptorCount());
		assertEquals(3, evidence.totalDescriptorCount());
		assertEquals(1, evidence.noMatchDescriptorCount());
	}

	@Test
	void questionReloadRetainsHistoricalClassificationWhileApplicabilityIsDerived() throws Exception {
		new SqliteCurriculumMappingReviewWriter(database).confirmMappings(source, targetVersion, List.of(targetOne));
		Question question = new SqliteQuestionRepository(new SqliteDatabase(tempDir.resolve("questionbank.db")))
				.findById(historicalQuestion.getId()).orElseThrow();
		List<CurriculumNode> currentNodes = reopenedService().findCurrentApplicabilityForQuestion(question, 0);
		assertEquals(1, currentNodes.size());
		assertEquals(targetOne.getId(), currentNodes.getFirst().getId());
		assertEquals(source.getId(), question.getClassification().getId());
		assertFalse(question.getClassification().getSyllabusVersion().isCurrent());
	}

	@Test
	void currentClassificationAppliesDirectlyWithoutMappings() {
		assertEquals(List.of(targetOne), reopenedService().findCurrentApplicabilityForQuestion(currentQuestion, 0));
	}

	@Test
	void unmappedHistoricalClassificationHasNoCurrentApplicability() {
		assertTrue(reopenedService().findCurrentApplicabilityForQuestion(historicalQuestion, 0).isEmpty());
	}

	@BeforeEach
	void setUp() throws Exception {
		database = new SqliteDatabase(tempDir.resolve("questionbank.db"));
		database.initialiseSchema();
		try (Connection connection = database.openConnection(); Statement statement = connection.createStatement()) {
			statement.execute("INSERT INTO subjects (id, subject_name) VALUES (1, 'Chemistry')");
			statement.execute("""
					INSERT INTO syllabus_versions
					    (id, subject_id, syllabus_name, is_current)
					VALUES
					    (1, 1, '2019', 0),
					    (2, 1, '2025', 1),
					    (3, 1, '2022', 0)
					""");
			statement.execute("""
					INSERT INTO curriculum_nodes
					    (id, syllabus_version_id, parent_id, curriculum_code,
					     curriculum_name, curriculum_level, display_order)
					VALUES
					    (10, 1, NULL, '1', 'Historical unit', 'UNIT', 0),
					    (11, 1, 10, '1.1', 'Historical topic', 'TOPIC', 0),
					    (12, 1, 11, '1.1.1', 'Historical descriptor', 'DESCRIPTOR', 0),
					    (13, 1, 11, '1.1.2', 'Historical subtopic', 'SUBTOPIC', 1),
					    (14, 1, 13, '1.1.2.1', 'First source subtopic descriptor', 'DESCRIPTOR', 0),
					    (15, 1, 13, '1.1.2.2', 'Second source subtopic descriptor', 'DESCRIPTOR', 1),
					    (16, 1, 13, '1.1.2.3', 'Third source subtopic descriptor', 'DESCRIPTOR', 2),

					    (20, 2, NULL, '2', 'Current unit', 'UNIT', 0),
					    (21, 2, 20, '2.1', 'Current topic', 'TOPIC', 0),
					    (22, 2, 21, '2.1.1', 'First current descriptor', 'DESCRIPTOR', 0),
					    (23, 2, 21, '2.1.2', 'Second current descriptor', 'DESCRIPTOR', 1),
					    (28, 2, 20, '2.2', 'Current subtopic branch', 'TOPIC', 1),
					    (24, 2, 28, '2.2.1', 'First current subtopic', 'SUBTOPIC', 0),
					    (25, 2, 28, '2.2.2', 'Second current subtopic', 'SUBTOPIC', 1),
					    (26, 2, 24, '2.2.1.1', 'First target subtopic descriptor', 'DESCRIPTOR', 0),
					    (27, 2, 25, '2.2.2.1', 'Second target subtopic descriptor', 'DESCRIPTOR', 0),

					    (30, 3, NULL, '3', 'Other historical unit', 'UNIT', 0),
					    (31, 3, 30, '3.1', 'Other historical topic', 'TOPIC', 0),
					    (32, 3, 31, '3.1.1', 'Other historical descriptor', 'DESCRIPTOR', 0)
					""");
		}
		Subject chemistry = new Subject(1, "Chemistry");
		SyllabusVersion sourceVersion = new SyllabusVersion(1, chemistry, "2019", false);
		targetVersion = new SyllabusVersion(2, chemistry, "2025", true);
		Unit sourceUnit = new Unit(10, sourceVersion, "1", "Historical unit", 0);
		Topic sourceTopic = new Topic(11, sourceVersion, sourceUnit, "1.1", "Historical topic", 0);
		source = new Descriptor(12, sourceVersion, sourceTopic, "1.1.1", "Historical descriptor", 0);
		sourceSubtopic = new Subtopic(13, sourceVersion, sourceTopic, "1.1.2", "Historical subtopic", 1);
		sourceSubtopicDescriptorOne = new Descriptor(14, sourceVersion, sourceSubtopic, "1.1.2.1",
				"First source subtopic descriptor", 0);
		sourceSubtopicDescriptorTwo = new Descriptor(15, sourceVersion, sourceSubtopic, "1.1.2.2",
				"Second source subtopic descriptor", 1);
		Unit targetUnit = new Unit(20, targetVersion, "2", "Current unit", 0);
		Topic targetTopic = new Topic(21, targetVersion, targetUnit, "2.1", "Current topic", 0);
		targetOne = new Descriptor(22, targetVersion, targetTopic, "2.1.1", "First current descriptor", 0);
		targetTwo = new Descriptor(23, targetVersion, targetTopic, "2.1.2", "Second current descriptor", 1);
		Topic subtopicBranch = new Topic(28, targetVersion, targetUnit, "2.2", "Current subtopic branch", 1);
		targetSubtopicOne = new Subtopic(24, targetVersion, subtopicBranch, "2.2.1", "First current subtopic", 0);
		targetSubtopicTwo = new Subtopic(25, targetVersion, subtopicBranch, "2.2.2", "Second current subtopic", 1);
		targetSubtopicDescriptorOne = new Descriptor(26, targetVersion, targetSubtopicOne, "2.2.1.1",
				"First target subtopic descriptor", 0);
		ExamBooklet booklet = new SqliteExamImporter(database, new SqliteExamWriter(database)).importExam(chemistry,
				"QCAA", 2020, "External Assessment", "Paper 1",
				"subjects/Chemistry/exams/QCAA/2020/External Assessment/paper-1.pdf");
		SqliteQuestionRepository questions = new SqliteQuestionRepository(database);
		historicalQuestion = questions.save(booklet, "1", "", 2, List.of(), source, false);
		subtopicQuestion = questions.save(booklet, "2", "", 2, List.of(), sourceSubtopic, false);
		currentQuestion = questions.save(booklet, "3", "", 2, List.of(), targetOne, false);
	}

	@Test
	void mixedCurrentTopicHierarchyIsRejectedByActiveRetrieval() throws Exception {

		// Preserve the old mixed hierarchy as explicit inconsistent-state coverage.
		try (Connection connection = database.openConnection(); Statement statement = connection.createStatement()) {
			statement.execute("UPDATE curriculum_nodes SET parent_id = 21 WHERE id IN (24, 25)");
		}
		IllegalStateException failure = assertThrows(IllegalStateException.class,
				() -> reopenedService().findCurrentApplicabilityForQuestion(historicalQuestion, 0));
		assertEquals("Topic must contain either SUBTOPIC children or DESCRIPTOR children, not both",
				failure.getMessage());
	}

	private QuestionRetrievalService reopenedService() {
		SqliteDatabase reopened = new SqliteDatabase(tempDir.resolve("questionbank.db"));
		return new QuestionRetrievalService(new SqliteQuestionRepository(reopened),
				new CurriculumSearchNodeExpansionService(new SqliteCurriculumRepository(reopened)));
	}
}
