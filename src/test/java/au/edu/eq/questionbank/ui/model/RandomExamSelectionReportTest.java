package au.edu.eq.questionbank.ui.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import au.edu.eq.questionbank.model.Exam;
import au.edu.eq.questionbank.model.ExamBooklet;
import au.edu.eq.questionbank.model.ExamProvider;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.QuestionRegion;
import au.edu.eq.questionbank.model.QuestionResponseType;
import au.edu.eq.questionbank.model.SourceDocument;
import au.edu.eq.questionbank.model.SourceQuestion;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.model.Subtopic;
import au.edu.eq.questionbank.model.SyllabusVersion;
import au.edu.eq.questionbank.model.Topic;
import au.edu.eq.questionbank.model.Unit;
import au.edu.eq.questionbank.ui.model.ExamBuilderDraft.Section;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionPool.MarkAttribution;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionPool.WholeQuestionCandidate;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionReport.FailureKind;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionReport.TopicDistribution;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionRequest.Composition;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionRequest.SelectionStrategy;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionRequest.UnitAllocation;

class RandomExamSelectionReportTest {

	private final Subject subject = new Subject(1, "Chemistry");
	private final SyllabusVersion syllabus = new SyllabusVersion(1, subject, "2025", true);
	private final Unit unitThree = new Unit(101, syllabus, "3", "Unit 3", 1);
	private final Topic topicA = new Topic(201, syllabus, unitThree, "3.1", "Topic A", 1);
	private final Subtopic subtopicA = new Subtopic(301, syllabus, topicA, "3.1.1", "Subtopic A", 1);
	private final ExamBooklet booklet = new ExamBooklet(1,
			new Exam(1, subject, new ExamProvider(1, "QCAA"), 2025, "External"), "Paper 1",
			new SourceDocument(1, "questions.pdf"));

	private static boolean hasFailure(RandomExamSelectionReport report, FailureKind kind) {
		return report.failures().stream().anyMatch(failure -> failure.kind() == kind);
	}

	@Test
	void compliantResultReportsSignedBoundaryDeviations() {
		RandomExamSelectionRequest request = request(Composition.MCQ_P1, 10, 2, 0, 2, 0, 0, singleUnit(),
				SelectionStrategy.FULLY_RANDOM);
		WholeQuestionCandidate first = single(1, 1, QuestionResponseType.MULTIPLE_CHOICE, 101, 201, 301, 0);
		WholeQuestionCandidate second = single(2, 1, QuestionResponseType.MULTIPLE_CHOICE, 101, 201, 301, 0);
		WholeQuestionCandidate written = single(3, 6, QuestionResponseType.WRITTEN_RESPONSE, 101, 201, 301, 0);
		RandomExamSelectionReport report = RandomExamSelectionReport.evaluate(request,
				Map.of(Section.MULTIPLE_CHOICE, List.of(first, second), Section.PAPER_ONE_WRITTEN, List.of(written)),
				List.of(first, second, written));
		assertTrue(report.compliant());
		assertTrue(report.failures().isEmpty());
		assertEquals(10.0, report.total().requested());
		assertEquals(8.0, report.total().achieved());
		assertEquals(-2.0, report.total().deviation());
		assertEquals(2.0, report.total().tolerance());
		assertEquals(0.0, report.total().excess());
		var mcq = report.sections().get(Section.MULTIPLE_CHOICE);
		assertEquals(2.0, mcq.requested());
		assertEquals(2.0, mcq.achieved());
		assertEquals(0.0, mcq.tolerance());
		var p1 = report.sections().get(Section.PAPER_ONE_WRITTEN);
		assertEquals(8.0, p1.requested());
		assertEquals(6.0, p1.achieved());
		assertEquals(-2.0, p1.deviation());
		assertTrue(p1.withinTolerance());
	}

	@Test
	void descriptorCoverageIsOptionalNotMandatory() {
		WholeQuestionCandidate first = single(1, 1, QuestionResponseType.MULTIPLE_CHOICE, 101, 201, 301, 401);
		WholeQuestionCandidate second = single(2, 1, QuestionResponseType.MULTIPLE_CHOICE, 101, 201, 301, 402);
		List<WholeQuestionCandidate> pool = List.of(first, second);
		Map<Section, List<WholeQuestionCandidate>> selected = Map.of(Section.MULTIPLE_CHOICE, List.of(first));
		RandomExamSelectionReport balanced = RandomExamSelectionReport.evaluate(
				request(Composition.MCQ_ONLY, 1, 1, 0, 0, 0, 0, singleUnit(), SelectionStrategy.DESCRIPTOR_BALANCED),
				selected, pool);
		RandomExamSelectionReport random = RandomExamSelectionReport.evaluate(
				request(Composition.MCQ_ONLY, 1, 1, 0, 0, 0, 0, singleUnit(), SelectionStrategy.FULLY_RANDOM), selected,
				pool);
		TopicDistribution topic = balanced.units().getFirst().topics().getFirst();
		assertTrue(balanced.compliant());
		assertTrue(balanced.failures().isEmpty());
		assertEquals(Set.of(401L), topic.coveredDescriptors());
		assertEquals(Set.of(401L, 402L), topic.availableDescriptors());
		assertEquals(0.5, topic.descriptorCoverage(), 1.0e-9);
		assertTrue(balanced.optionalPenalty() > 0);
		assertEquals(0.0, random.optionalPenalty());
	}

	@Test
	void emptySelectionHasDefinedZeroMarkPercentages() {
		RandomExamSelectionRequest request = request(Composition.MCQ_ONLY, 5, 5, 0, 0, 5, 5, singleUnit(),
				SelectionStrategy.FULLY_RANDOM);
		RandomExamSelectionReport report = RandomExamSelectionReport.evaluate(request, Map.of(), List.of());
		assertFalse(report.compliant());
		assertEquals(0.0, report.total().achieved());
		assertEquals(0.0, report.units().getFirst().percentage().achieved());
		assertEquals(0.0, report.units().getFirst().topics().getFirst().percentage().achieved());
		assertTrue(hasFailure(report, FailureKind.EMPTY_EXAMINATION));
		assertTrue(hasFailure(report, FailureKind.MCQ_MARKS));
	}

	@Test
	void equalSubtopicMarksHaveZeroOptionalPenalty() {
		WholeQuestionCandidate first = single(1, 1, QuestionResponseType.MULTIPLE_CHOICE, 101, 201, 301, 0);
		WholeQuestionCandidate second = single(2, 1, QuestionResponseType.MULTIPLE_CHOICE, 101, 201, 302, 0);
		RandomExamSelectionReport report = RandomExamSelectionReport.evaluate(
				request(Composition.MCQ_ONLY, 2, 2, 0, 0, 0, 0, singleUnit(), SelectionStrategy.SUBTOPIC_BALANCED),
				Map.of(Section.MULTIPLE_CHOICE, List.of(first, second)), List.of(first, second));
		assertTrue(report.compliant());
		assertEquals(0.0, report.optionalPenalty(), 1.0e-9);
		assertEquals(Map.of(301L, 1.0, 302L, 1.0), report.units().getFirst().topics().getFirst().subtopicMarks());
	}

	@Test
	void fractionalMultipartAttributionsRemainConserved() {
		RandomExamSelectionRequest request = request(Composition.MCQ_P1, 9, 1, 0, 0, 30, 2,
				List.of(new UnitAllocation(3, 101, 50, Map.of(201L, 60, 202L, 40, 204L, 0)),
						new UnitAllocation(4, 102, 50, Map.of(203L, 100))),
				SelectionStrategy.FULLY_RANDOM);
		WholeQuestionCandidate mcq = single(1, 1, QuestionResponseType.MULTIPLE_CHOICE, 101, 201, 301, 0);
		SourceQuestion source = new SourceQuestion(99, booklet, "21");
		Question partA = question(31, 3, QuestionResponseType.WRITTEN_RESPONSE, source);
		Question partB = question(32, 5, QuestionResponseType.WRITTEN_RESPONSE, source);
		WholeQuestionCandidate multipart = new WholeQuestionCandidate(List.of(partA, partB),
				List.of(new MarkAttribution(31, 101, 201, 301, 0, 3), new MarkAttribution(32, 101, 202, 302, 0, 2.5),
						new MarkAttribution(32, 102, 203, 303, 0, 2.5)));
		RandomExamSelectionReport report = RandomExamSelectionReport.evaluate(request,
				Map.of(Section.MULTIPLE_CHOICE, List.of(mcq), Section.PAPER_ONE_WRITTEN, List.of(multipart)),
				List.of(mcq, multipart));
		assertTrue(report.compliant());
		assertEquals(9.0, report.total().achieved());
		assertEquals(8.0, report.sections().get(Section.PAPER_ONE_WRITTEN).achieved());
		assertEquals(3, report.units().get(0).topics().size());
		assertEquals(6.5, report.units().get(0).marks().achieved(), 1.0e-9);
		assertEquals(2.5, report.units().get(1).marks().achieved(), 1.0e-9);
		assertEquals(4.0, report.units().get(0).topics().get(0).marks().achieved(), 1.0e-9);
		assertEquals(2.5, report.units().get(0).topics().get(1).marks().achieved(), 1.0e-9);
		assertEquals(0.0, report.units().get(0).topics().get(2).marks().achieved(), 1.0e-9);
	}

	@Test
	void missingTopicCoverageIsNotPerfectSubtopicBalance() {
		WholeQuestionCandidate first = single(1, 1, QuestionResponseType.MULTIPLE_CHOICE, 101, 201, 301, 0);
		WholeQuestionCandidate second = single(2, 1, QuestionResponseType.MULTIPLE_CHOICE, 101, 202, 302, 0);
		RandomExamSelectionRequest request = request(Composition.MCQ_ONLY, 1, 1, 0, 0, 0, 50,
				List.of(new UnitAllocation(3, 101, 100, Map.of(201L, 50, 202L, 50))),
				SelectionStrategy.SUBTOPIC_BALANCED);
		RandomExamSelectionReport report = RandomExamSelectionReport.evaluate(request,
				Map.of(Section.MULTIPLE_CHOICE, List.of(first)), List.of(first, second));

		// The wide Topic tolerance permits this examination,
		// but the optional balancing objective remains unsatisfied.
		assertTrue(report.compliant());
		assertTrue(report.failures().isEmpty());
		assertTrue(report.optionalPenalty() > 0.0);
		var missingTopic = report.units().getFirst().topics().stream().filter(topic -> topic.topicId() == 202L)
				.findFirst().orElseThrow();
		assertEquals(0.0, missingTopic.marks().achieved());
		assertEquals(10.0, missingTopic.subtopicImbalance());
	}

	@Test
	void reportAndEngineUseIdenticalComplianceRules() {
		WholeQuestionCandidate first = single(1, 1, QuestionResponseType.MULTIPLE_CHOICE, 101, 201, 301, 0);
		WholeQuestionCandidate second = single(2, 1, QuestionResponseType.MULTIPLE_CHOICE, 101, 201, 301, 0);
		WholeQuestionCandidate third = single(3, 1, QuestionResponseType.MULTIPLE_CHOICE, 101, 201, 301, 0);
		List<WholeQuestionCandidate> pool = List.of(first, second, third);
		RandomExamSelectionRequest feasible = request(Composition.MCQ_ONLY, 2, 2, 0, 0, 0, 0, singleUnit(),
				SelectionStrategy.FULLY_RANDOM);
		var feasibleResult = RandomExamSelectionEngine.generate(feasible, pool, 3, 100);
		var feasibleReport = RandomExamSelectionReport.evaluate(feasible, feasibleResult.selections(), pool);
		assertTrue(feasibleResult.compliant());
		assertEquals(feasibleResult.compliant(), feasibleReport.compliant());
		RandomExamSelectionRequest insufficient = request(Composition.MCQ_ONLY, 5, 5, 0, 0, 0, 0, singleUnit(),
				SelectionStrategy.FULLY_RANDOM);
		var insufficientResult = RandomExamSelectionEngine.generate(insufficient, pool, 3, 100);
		var insufficientReport = RandomExamSelectionReport.evaluate(insufficient, insufficientResult.selections(),
				pool);
		assertFalse(insufficientResult.compliant());
		assertEquals(insufficientResult.compliant(), insufficientReport.compliant());
		assertTrue(insufficientReport.total().achieved() < insufficientReport.total().requested());
	}

	@Test
	void reportCollectionsAreImmutable() {
		WholeQuestionCandidate candidate = single(1, 1, QuestionResponseType.MULTIPLE_CHOICE, 101, 201, 301, 401);
		RandomExamSelectionReport report = RandomExamSelectionReport.evaluate(
				request(Composition.MCQ_ONLY, 1, 1, 0, 0, 0, 0, singleUnit(), SelectionStrategy.DESCRIPTOR_BALANCED),
				Map.of(Section.MULTIPLE_CHOICE, List.of(candidate)), List.of(candidate));
		assertThrows(UnsupportedOperationException.class, () -> report.sections().clear());
		assertThrows(UnsupportedOperationException.class, () -> report.units().clear());
		assertThrows(UnsupportedOperationException.class, () -> report.failures().clear());
		TopicDistribution topic = report.units().getFirst().topics().getFirst();
		assertThrows(UnsupportedOperationException.class, () -> topic.subtopicMarks().clear());
		assertThrows(UnsupportedOperationException.class, () -> topic.coveredDescriptors().clear());
	}

	@Test
	void reportsEveryIndependentMandatoryFailure() {
		RandomExamSelectionRequest request = request(Composition.MCQ_P1_P2, 12, 2, 50, 0, 0, 0, singleUnit(),
				SelectionStrategy.FULLY_RANDOM);
		WholeQuestionCandidate mcqA = single(1, 1, QuestionResponseType.MULTIPLE_CHOICE, 101, 201, 301, 0);
		WholeQuestionCandidate mcqB = single(2, 1, QuestionResponseType.MULTIPLE_CHOICE, 101, 201, 301, 0);
		WholeQuestionCandidate written = single(3, 4, QuestionResponseType.WRITTEN_RESPONSE, 101, 201, 301, 0);
		RandomExamSelectionReport report = RandomExamSelectionReport.evaluate(request,
				Map.of(Section.MULTIPLE_CHOICE, List.of(mcqA, mcqB), Section.PAPER_ONE_WRITTEN, List.of(written)),
				List.of(mcqA, mcqB, written));
		assertFalse(report.compliant());
		assertTrue(hasFailure(report, FailureKind.TOTAL_MARKS));
		assertTrue(hasFailure(report, FailureKind.PAPER_TWO_MARKS));
		assertTrue(hasFailure(report, FailureKind.MISSING_PAPER_TWO));
		assertFalse(hasFailure(report, FailureKind.MISSING_PAPER_ONE));
		assertFalse(hasFailure(report, FailureKind.PAPER_ONE_MARKS));
		assertEquals(6.0, report.total().achieved());
		assertEquals(4.0, report.sections().get(Section.PAPER_ONE_WRITTEN).requested());
		assertEquals(6.0, report.sections().get(Section.PAPER_TWO_WRITTEN).requested());
		assertTrue(report.summary().contains("does not establish mathematical infeasibility"));
	}

	@Test
	void topicPercentageToleranceIsInclusive() {
		WholeQuestionCandidate a = single(1, 1, QuestionResponseType.MULTIPLE_CHOICE, 101, 201, 301, 0);
		WholeQuestionCandidate b = single(2, 1, QuestionResponseType.MULTIPLE_CHOICE, 101, 201, 301, 0);
		WholeQuestionCandidate c = single(3, 1, QuestionResponseType.MULTIPLE_CHOICE, 101, 201, 301, 0);
		WholeQuestionCandidate d = single(4, 1, QuestionResponseType.MULTIPLE_CHOICE, 101, 202, 302, 0);
		List<WholeQuestionCandidate> pool = List.of(a, b, c, d);
		Map<Section, List<WholeQuestionCandidate>> selected = Map.of(Section.MULTIPLE_CHOICE, pool);
		List<UnitAllocation> units = List.of(new UnitAllocation(3, 101, 100, Map.of(201L, 50, 202L, 50)));
		RandomExamSelectionReport boundary = RandomExamSelectionReport.evaluate(
				request(Composition.MCQ_ONLY, 4, 4, 0, 0, 0, 25, units, SelectionStrategy.FULLY_RANDOM), selected,
				pool);
		RandomExamSelectionReport outside = RandomExamSelectionReport.evaluate(
				request(Composition.MCQ_ONLY, 4, 4, 0, 0, 0, 24, units, SelectionStrategy.FULLY_RANDOM), selected,
				pool);
		assertTrue(boundary.compliant());
		assertFalse(outside.compliant());
		assertTrue(hasFailure(outside, FailureKind.TOPIC_DISTRIBUTION));
		assertEquals(25.0, boundary.units().getFirst().topics().getFirst().percentage().absoluteDeviation(), 1.0e-9);
	}

	@Test
	void zeroPercentageTopicIsHardExcluded() {
		RandomExamSelectionRequest request = request(Composition.MCQ_ONLY, 1, 1, 0, 0, 5, 100, singleUnit(),
				SelectionStrategy.FULLY_RANDOM);
		WholeQuestionCandidate excluded = single(1, 1, QuestionResponseType.MULTIPLE_CHOICE, 101, 202, 302, 0);
		RandomExamSelectionReport report = RandomExamSelectionReport.evaluate(request,
				Map.of(Section.MULTIPLE_CHOICE, List.of(excluded)), List.of(excluded));
		assertFalse(report.compliant());
		assertTrue(hasFailure(report, FailureKind.EXCLUDED_CURRICULUM));
	}

	private Question question(long id, int marks, QuestionResponseType responseType, SourceQuestion source) {
		return new Question(id, booklet, Long.toString(id), "", marks,
				List.of(new QuestionRegion(booklet, 1, 0.1, 0.1, 0.8, 0.2)), subtopicA, false, source, null,
				responseType);
	}

	private RandomExamSelectionRequest request(Composition composition, int total, int mcq, int paperTwoPercent,
			int totalTolerance, int unitTolerance, int topicTolerance, List<UnitAllocation> units,
			SelectionStrategy strategy) {
		return new RandomExamSelectionRequest(composition, total, mcq, paperTwoPercent, totalTolerance, unitTolerance,
				topicTolerance, units, strategy, 12345L);
	}

	private WholeQuestionCandidate single(long id, int marks, QuestionResponseType responseType, long unitId,
			long topicId, long subtopicId, long descriptorId) {
		Question question = question(id, marks, responseType, null);
		return new WholeQuestionCandidate(List.of(question),
				List.of(new MarkAttribution(id, unitId, topicId, subtopicId, descriptorId, marks)));
	}

	private List<UnitAllocation> singleUnit() {
		return List.of(new UnitAllocation(3, 101, 100, Map.of(201L, 100, 202L, 0, 204L, 0)));
	}
}
