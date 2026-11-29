package au.edu.eq.questionbank.ui.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;

import org.junit.jupiter.api.Test;

import au.edu.eq.questionbank.model.Answer;
import au.edu.eq.questionbank.model.AnswerFile;
import au.edu.eq.questionbank.model.AnswerRegion;
import au.edu.eq.questionbank.model.Descriptor;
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
import au.edu.eq.questionbank.ui.model.RandomExamSelectionEngine.SearchResult;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionPool.MarkAttribution;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionPool.WholeQuestionCandidate;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionRequest.Composition;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionRequest.SelectionStrategy;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionRequest.UnitAllocation;

class RandomExamSelectionEngineTest {

	private final Subject chemistry = new Subject(1, "Chemistry");
	private final SyllabusVersion syllabus = new SyllabusVersion(1, chemistry, "2025", true);
	private final Unit unitThree = new Unit(101, syllabus, "3", "Unit 3", 1);
	private final Unit unitFour = new Unit(102, syllabus, "4", "Unit 4", 2);
	private final Topic topicThreeOne = new Topic(201, syllabus, unitThree, "3.1", "Topic 3.1", 1);
	private final Topic topicThreeTwo = new Topic(202, syllabus, unitThree, "3.2", "Topic 3.2", 2);
	private final Topic topicFourOne = new Topic(203, syllabus, unitFour, "4.1", "Topic 4.1", 1);
	private final Subtopic subtopicThreeOne = new Subtopic(301, syllabus, topicThreeOne, "3.1.1", "Subtopic 3.1.1", 1);
	private final Subtopic subtopicThreeTwo = new Subtopic(302, syllabus, topicThreeTwo, "3.2.1", "Subtopic 3.2.1", 1);
	private final Subtopic subtopicFourOne = new Subtopic(303, syllabus, topicFourOne, "4.1.1", "Subtopic 4.1.1", 1);
	private final ExamBooklet booklet = new ExamBooklet(1,
			new Exam(1, chemistry, new ExamProvider(1, "QCAA"), 2025, "External"), "Paper 1",
			new SourceDocument(1, "questions.pdf"));

	private static MarkAttribution attribution(Question question, Subtopic subtopic) {
		return new MarkAttribution(question.getId(), subtopic.getParent().getParent().getId(),
				subtopic.getParent().getId(), subtopic.getId(), 0, question.getMarks());
	}

	private static double marksForSubtopic(SearchResult result, long subtopicId) {
		return result.selections().values().stream().flatMap(List::stream)
				.flatMap(candidate -> candidate.attribution().stream())
				.filter(attribution -> attribution.subtopicId() == subtopicId).mapToDouble(MarkAttribution::marks)
				.sum();
	}

	private static double marksForTopic(SearchResult result, long topicId) {
		return result.selections().values().stream().flatMap(List::stream)
				.flatMap(candidate -> candidate.attribution().stream())
				.filter(attribution -> attribution.topicId() == topicId).mapToDouble(MarkAttribution::marks).sum();
	}

	private static double marksForUnit(SearchResult result, long unitId) {
		return result.selections().values().stream().flatMap(List::stream)
				.flatMap(candidate -> candidate.attribution().stream())
				.filter(attribution -> attribution.unitId() == unitId).mapToDouble(MarkAttribution::marks).sum();
	}

	private static RandomExamSelectionRequest request(Composition composition, int totalMarks, int mcqMarks,
			int paperTwoPercent, int totalTolerance, List<UnitAllocation> units, long seed) {
		return new RandomExamSelectionRequest(composition, totalMarks, mcqMarks, paperTwoPercent, totalTolerance, 0, 0,
				units, SelectionStrategy.FULLY_RANDOM, seed);
	}

	private static Set<Long> selectedQuestionIds(SearchResult result) {
		Set<Long> identifiers = new HashSet<>();
		int count = 0;
		for (Section section : Section.values()) {
			for (Question question : result.questions(section)) {
				assertTrue(identifiers.add(question.getId()));
				count++;
			}
		}
		assertEquals(count, identifiers.size());
		return Set.copyOf(identifiers);
	}

	@Test
	void acceptsCandidateAtTotalToleranceBoundary() {
		var request = request(Composition.MCQ_P1, 10, 2, 0, 2, singleUnit(), 12345L);
		List<WholeQuestionCandidate> pool = List.of(mcq(1, subtopicThreeOne), mcq(2, subtopicThreeOne),
				written(3, 6, subtopicThreeOne));
		SearchResult result = RandomExamSelectionEngine.generate(request, pool);
		assertTrue(result.compliant());
		assertEquals(8, result.totalMarks());
		assertEquals(2, result.marks(Section.MULTIPLE_CHOICE));
		assertEquals(6, result.marks(Section.PAPER_ONE_WRITTEN));
	}

	@Test
	void acceptsExactUnitAndTopicDistribution() {
		var request = request(Composition.MCQ_ONLY, 8, 8, 0, 0,
				List.of(new UnitAllocation(3, unitThree.getId(), 50,
						Map.of(topicThreeOne.getId(), 50, topicThreeTwo.getId(), 50)),
						new UnitAllocation(4, unitFour.getId(), 50, Map.of(topicFourOne.getId(), 100))),
				12345L);
		List<WholeQuestionCandidate> pool = List.of(mcq(1, subtopicThreeOne), mcq(2, subtopicThreeOne),
				mcq(3, subtopicThreeTwo), mcq(4, subtopicThreeTwo), mcq(5, subtopicFourOne), mcq(6, subtopicFourOne),
				mcq(7, subtopicFourOne), mcq(8, subtopicFourOne));
		SearchResult result = RandomExamSelectionEngine.generate(request, pool);
		assertTrue(result.compliant());
		assertEquals(8, result.totalMarks());
		assertEquals(4.0, marksForUnit(result, unitThree.getId()), 1.0e-9);
		assertEquals(4.0, marksForUnit(result, unitFour.getId()), 1.0e-9);
		assertEquals(2.0, marksForTopic(result, topicThreeOne.getId()), 1.0e-9);
		assertEquals(2.0, marksForTopic(result, topicThreeTwo.getId()), 1.0e-9);
	}

	@Test
	void balancedSelectionRetainsMandatoryCompliance() {
		Subtopic alternativeSubtopic = new Subtopic(304, syllabus, topicThreeOne, "3.1.2", "Alternative Subtopic", 2);
		List<WholeQuestionCandidate> pool = new ArrayList<>();
		for (int index = 1; index <= 10; index++) {
			pool.add(mcq(index, subtopicThreeOne));
		}
		for (int index = 11; index <= 20; index++) {
			pool.add(mcq(index, alternativeSubtopic));
		}
		var request = new RandomExamSelectionRequest(Composition.MCQ_ONLY, 8, 8, 0, 0, 0, 0, singleUnit(),
				SelectionStrategy.SUBTOPIC_BALANCED, 12345L);
		SearchResult result = RandomExamSelectionEngine.generate(request, pool);
		assertTrue(result.compliant());
		assertEquals(8, result.totalMarks());
		assertEquals(8, result.marks(Section.MULTIPLE_CHOICE));
		assertEquals(0, result.marks(Section.PAPER_ONE_WRITTEN));
		assertEquals(0, result.marks(Section.PAPER_TWO_WRITTEN));
		assertEquals(8, selectedQuestionIds(result).size());
		assertEquals(4.0, marksForSubtopic(result, subtopicThreeOne.getId()), 1.0e-9);
		assertEquals(4.0, marksForSubtopic(result, alternativeSubtopic.getId()), 1.0e-9);
	}

	@Test
	void descriptorBalancedSelectionPrefersDistinctDescriptors() {
		List<WholeQuestionCandidate> pool = new ArrayList<>();
		for (int index = 1; index <= 12; index++) {
			pool.add(descriptorMcq(index, subtopicThreeOne, 401L + (index - 1) % 3));
		}
		var request = new RandomExamSelectionRequest(Composition.MCQ_ONLY, 3, 3, 0, 0, 0, 0, singleUnit(),
				SelectionStrategy.DESCRIPTOR_BALANCED, 12345L);
		SearchResult result = RandomExamSelectionEngine.generate(request, pool);
		assertTrue(result.compliant());
		assertEquals(3, result.totalMarks());
		Set<Long> descriptors = new HashSet<>();
		for (WholeQuestionCandidate candidate : result.candidates(Section.MULTIPLE_CHOICE)) {
			for (MarkAttribution attribution : candidate.attribution()) {
				descriptors.add(attribution.descriptorId());
			}
		}
		assertEquals(Set.of(401L, 402L, 403L), descriptors);
		assertEquals(3, selectedQuestionIds(result).size());
	}

	@Test
	void differentSeedsCanProduceDifferentSelections() {
		List<WholeQuestionCandidate> pool = new ArrayList<>();
		for (int index = 1; index <= 30; index++) {
			pool.add(mcq(index, subtopicThreeOne));
		}
		Set<Set<Long>> distinctSelections = new HashSet<>();
		for (long seed = 1; seed <= 10; seed++) {
			var request = request(Composition.MCQ_ONLY, 10, 10, 0, 0, singleUnit(), seed);
			SearchResult result = RandomExamSelectionEngine.generate(request, pool);
			assertTrue(result.compliant());
			distinctSelections.add(selectedQuestionIds(result));
		}
		assertTrue(distinctSelections.size() > 1);
	}

	@Test
	void emptyPoolReturnsNonCompliantResult() {
		var request = request(Composition.MCQ_ONLY, 10, 10, 0, 0, singleUnit(), 12345L);
		SearchResult result = RandomExamSelectionEngine.generate(request, List.of());
		assertFalse(result.compliant());
		assertEquals(0, result.totalMarks());
		assertEquals(0, result.wholeQuestionCount());
		assertEquals(0L, result.evaluatedCandidates());
	}

	@Test
	void generatesMcqOnlyExamination() {
		var request = request(Composition.MCQ_ONLY, 4, 4, 0, 0, singleUnit(), 12345L);
		List<WholeQuestionCandidate> pool = List.of(mcq(1, subtopicThreeOne), mcq(2, subtopicThreeOne),
				mcq(3, subtopicThreeOne), mcq(4, subtopicThreeOne), mcq(5, subtopicThreeOne),
				written(6, 4, subtopicThreeOne));
		SearchResult result = RandomExamSelectionEngine.generate(request, pool);
		assertTrue(result.compliant());
		assertEquals(4, result.totalMarks());
		assertEquals(4, result.marks(Section.MULTIPLE_CHOICE));
		assertEquals(0, result.marks(Section.PAPER_ONE_WRITTEN));
		assertEquals(0, result.marks(Section.PAPER_TWO_WRITTEN));
	}

	@Test
	void generatesPaperOneExamination() {
		var request = request(Composition.MCQ_P1, 12, 4, 0, 0, singleUnit(), 12345L);
		List<WholeQuestionCandidate> pool = List.of(mcq(1, subtopicThreeOne), mcq(2, subtopicThreeOne),
				mcq(3, subtopicThreeOne), mcq(4, subtopicThreeOne), written(5, 4, subtopicThreeOne),
				written(6, 4, subtopicThreeOne), written(7, 4, subtopicThreeOne));
		SearchResult result = RandomExamSelectionEngine.generate(request, pool);
		assertTrue(result.compliant());
		assertEquals(12, result.totalMarks());
		assertEquals(4, result.marks(Section.MULTIPLE_CHOICE));
		assertEquals(8, result.marks(Section.PAPER_ONE_WRITTEN));
		assertEquals(0, result.marks(Section.PAPER_TWO_WRITTEN));
	}

	@Test
	void generatesTwoPaperExaminationWithoutDuplicateQuestions() {
		var request = request(Composition.MCQ_P1_P2, 22, 2, 50, 0, singleUnit(), 12345L);
		List<WholeQuestionCandidate> pool = List.of(mcq(1, subtopicThreeOne), mcq(2, subtopicThreeOne),
				written(3, 5, subtopicThreeOne), written(4, 5, subtopicThreeOne), written(5, 5, subtopicThreeOne),
				written(6, 5, subtopicThreeOne), written(7, 5, subtopicThreeOne));
		SearchResult result = RandomExamSelectionEngine.generate(request, pool);
		assertTrue(result.compliant());
		assertEquals(22, result.totalMarks());
		assertEquals(2, result.marks(Section.MULTIPLE_CHOICE));
		assertEquals(10, result.marks(Section.PAPER_ONE_WRITTEN));
		assertEquals(10, result.marks(Section.PAPER_TWO_WRITTEN));
		assertEquals(6, result.wholeQuestionCount());
		assertEquals(6, selectedQuestionIds(result).size());
	}

	@Test
	void imperfectSubtopicBalanceDoesNotPreventCompliance() {
		Subtopic alternativeSubtopic = new Subtopic(304, syllabus, topicThreeOne, "3.1.2", "Alternative Subtopic", 2);
		List<WholeQuestionCandidate> pool = List.of(mcq(1, subtopicThreeOne), mcq(2, subtopicThreeOne),
				mcq(3, subtopicThreeOne), mcq(4, alternativeSubtopic));
		var request = new RandomExamSelectionRequest(Composition.MCQ_ONLY, 4, 4, 0, 0, 0, 0, singleUnit(),
				SelectionStrategy.SUBTOPIC_BALANCED, 12345L);
		SearchResult result = RandomExamSelectionEngine.generate(request, pool, 3, 200);

		// Equal Subtopic marks are impossible because only one
		// eligible Question assesses the second Subtopic.
		assertTrue(result.compliant());
		assertEquals(4, result.totalMarks());
		assertEquals(3.0, marksForSubtopic(result, subtopicThreeOne.getId()), 1.0e-9);
		assertEquals(1.0, marksForSubtopic(result, alternativeSubtopic.getId()), 1.0e-9);
	}

	@Test
	void insufficientMcqSupplyReturnsBestEffort() {
		var request = request(Composition.MCQ_ONLY, 10, 10, 0, 0, singleUnit(), 12345L);
		List<WholeQuestionCandidate> pool = List.of(mcq(1, subtopicThreeOne), mcq(2, subtopicThreeOne),
				mcq(3, subtopicThreeOne));
		SearchResult result = RandomExamSelectionEngine.generate(request, pool, 3, 200);
		assertFalse(result.compliant());
		assertEquals(3, result.totalMarks());
		assertEquals(3, result.marks(Section.MULTIPLE_CHOICE));
		assertEquals(3, selectedQuestionIds(result).size());
	}

	@Test
	void insufficientTopicSupplyReturnsNonCompliantResult() {
		var request = request(Composition.MCQ_ONLY, 4, 4, 0, 0, List.of(new UnitAllocation(3, unitThree.getId(), 100,
				Map.of(topicThreeOne.getId(), 50, topicThreeTwo.getId(), 50))), 12345L);
		List<WholeQuestionCandidate> pool = List.of(mcq(1, subtopicThreeOne), mcq(2, subtopicThreeOne),
				mcq(3, subtopicThreeOne), mcq(4, subtopicThreeOne));
		SearchResult result = RandomExamSelectionEngine.generate(request, pool, 3, 200);
		assertFalse(result.compliant());
		assertEquals(4, result.totalMarks());
		assertEquals(4.0, marksForTopic(result, topicThreeOne.getId()), 1.0e-9);
		assertEquals(0.0, marksForTopic(result, topicThreeTwo.getId()), 1.0e-9);
	}

	@Test
	void interruptionCancelsSearch() {
		var request = request(Composition.MCQ_ONLY, 4, 4, 0, 0, singleUnit(), 12345L);
		try {
			Thread.currentThread().interrupt();
			assertThrows(CancellationException.class, () -> RandomExamSelectionEngine.generate(request, List.of()));
		} finally {

			// Clear the deliberate interrupt so it does not
			// affect subsequent JUnit tests.
			Thread.interrupted();
		}
	}

	@Test
	void mcqTargetRemainsExactDespiteTotalTolerance() {
		var request = request(Composition.MCQ_ONLY, 5, 5, 0, 2, singleUnit(), 12345L);
		List<WholeQuestionCandidate> pool = List.of(mcq(1, subtopicThreeOne), mcq(2, subtopicThreeOne),
				mcq(3, subtopicThreeOne), mcq(4, subtopicThreeOne));
		SearchResult result = RandomExamSelectionEngine.generate(request, pool, 3, 200);
		assertEquals(4, result.totalMarks());
		assertTrue(request.totalMarksWithinTolerance(result.totalMarks()));
		assertFalse(result.compliant());
	}

	@Test
	void multipartQuestionRemainsIndivisible() {
		SourceQuestion source = new SourceQuestion(1, booklet, "21");
		Question partA = createQuestion(10, "21a", 3, QuestionResponseType.WRITTEN_RESPONSE, subtopicThreeOne, source);
		Question partB = createQuestion(11, "21b", 5, QuestionResponseType.WRITTEN_RESPONSE, subtopicThreeOne, source);
		var multipart = new WholeQuestionCandidate(List.of(partA, partB),
				List.of(attribution(partA, subtopicThreeOne), attribution(partB, subtopicThreeOne)));
		var request = request(Composition.MCQ_P1, 10, 2, 0, 0, singleUnit(), 12345L);
		List<WholeQuestionCandidate> pool = List.of(mcq(1, subtopicThreeOne), mcq(2, subtopicThreeOne), multipart);
		SearchResult result = RandomExamSelectionEngine.generate(request, pool);
		assertTrue(result.compliant());
		assertEquals(3, result.wholeQuestionCount());
		assertEquals(List.of(partA, partB), result.questions(Section.PAPER_ONE_WRITTEN));
		assertEquals(8, result.marks(Section.PAPER_ONE_WRITTEN));
	}

	@Test
	void rejectsDuplicateQuestionCandidates() {
		var request = request(Composition.MCQ_ONLY, 4, 4, 0, 0, singleUnit(), 12345L);
		WholeQuestionCandidate candidate = mcq(1, subtopicThreeOne);
		assertThrows(IllegalArgumentException.class,
				() -> RandomExamSelectionEngine.generate(request, List.of(candidate, candidate)));
	}

	@Test
	void rejectsExcludedTopicCandidates() {
		var request = request(Composition.MCQ_ONLY, 4, 4, 0, 0, singleUnit(), 12345L);
		assertThrows(IllegalArgumentException.class,
				() -> RandomExamSelectionEngine.generate(request, List.of(mcq(1, subtopicThreeTwo))));
	}

	@Test
	void rejectsInvalidSearchBudget() {
		var request = request(Composition.MCQ_ONLY, 4, 4, 0, 0, singleUnit(), 12345L);
		assertThrows(IllegalArgumentException.class,
				() -> RandomExamSelectionEngine.generate(request, List.of(), 0, 100));
		assertThrows(IllegalArgumentException.class,
				() -> RandomExamSelectionEngine.generate(request, List.of(), 10, 0));
	}

	@Test
	void sameSeedProducesSameSelectionRegardlessOfInputOrder() {
		List<WholeQuestionCandidate> pool = new ArrayList<>();
		for (int index = 1; index <= 20; index++) {
			pool.add(mcq(index, subtopicThreeOne));
		}
		var request = request(Composition.MCQ_ONLY, 8, 8, 0, 0, singleUnit(), 98765L);
		SearchResult first = RandomExamSelectionEngine.generate(request, pool);
		Collections.reverse(pool);
		SearchResult second = RandomExamSelectionEngine.generate(request, pool);
		assertTrue(first.compliant());
		assertTrue(second.compliant());
		assertEquals(first, second);
	}

	@Test
	void searchImprovesInitiallyUnbalancedTopicSelection() {
		var request = request(Composition.MCQ_ONLY, 8, 8, 0, 0, List.of(new UnitAllocation(3, unitThree.getId(), 100,
				Map.of(topicThreeOne.getId(), 50, topicThreeTwo.getId(), 50))), 12345L);
		List<WholeQuestionCandidate> pool = new ArrayList<>();
		for (int index = 1; index <= 20; index++) {
			pool.add(mcq(index, subtopicThreeOne));
		}
		for (int index = 21; index <= 28; index++) {
			pool.add(mcq(index, subtopicThreeTwo));
		}
		SearchResult result = RandomExamSelectionEngine.generate(request, pool);
		assertTrue(result.compliant());
		assertEquals(8, result.totalMarks());
		assertEquals(4.0, marksForTopic(result, topicThreeOne.getId()), 1.0e-9);
		assertEquals(4.0, marksForTopic(result, topicThreeTwo.getId()), 1.0e-9);
	}

	@Test
	void searchResultIsImmutable() {
		var request = request(Composition.MCQ_ONLY, 2, 2, 0, 0, singleUnit(), 12345L);
		SearchResult result = RandomExamSelectionEngine.generate(request,
				List.of(mcq(1, subtopicThreeOne), mcq(2, subtopicThreeOne)));
		assertThrows(UnsupportedOperationException.class, () -> result.selections().clear());
		assertThrows(UnsupportedOperationException.class, () -> result.candidates(Section.MULTIPLE_CHOICE).clear());
		assertThrows(UnsupportedOperationException.class, () -> result.questions(Section.MULTIPLE_CHOICE).clear());
	}

	@Test
	void searchResultRejectsCrossPaperDuplicates() {
		WholeQuestionCandidate candidate = written(1, 5, subtopicThreeOne);
		assertThrows(IllegalArgumentException.class, () -> new SearchResult(
				Map.of(Section.PAPER_ONE_WRITTEN, List.of(candidate), Section.PAPER_TWO_WRITTEN, List.of(candidate)),
				true, 0.0, 1));
	}

	@Test
	void searchResultRejectsIncompatibleResponseType() {
		WholeQuestionCandidate candidate = written(1, 5, subtopicThreeOne);
		assertThrows(IllegalArgumentException.class,
				() -> new SearchResult(Map.of(Section.MULTIPLE_CHOICE, List.of(candidate)), true, 0.0, 1));
	}

	@Test
	void subtopicBalancedSearchIsReproducible() {
		Subtopic alternativeSubtopic = new Subtopic(304, syllabus, topicThreeOne, "3.1.2", "Alternative Subtopic", 2);
		List<WholeQuestionCandidate> pool = new ArrayList<>();
		for (int index = 1; index <= 12; index++) {
			Subtopic classification = index % 2 == 0 ? subtopicThreeOne : alternativeSubtopic;
			pool.add(mcq(index, classification));
		}
		var request = new RandomExamSelectionRequest(Composition.MCQ_ONLY, 6, 6, 0, 0, 0, 0, singleUnit(),
				SelectionStrategy.SUBTOPIC_BALANCED, 12345L);
		SearchResult first = RandomExamSelectionEngine.generate(request, pool);
		Collections.reverse(pool);
		SearchResult second = RandomExamSelectionEngine.generate(request, pool);
		assertTrue(first.compliant());
		assertTrue(second.compliant());
		assertEquals(first, second);
	}

	@Test
	void usesRequestedUnequalPaperSplit() {
		var request = request(Composition.MCQ_P1_P2, 22, 2, 25, 0, singleUnit(), 12345L);
		List<WholeQuestionCandidate> pool = List.of(mcq(1, subtopicThreeOne), mcq(2, subtopicThreeOne),
				written(3, 5, subtopicThreeOne), written(4, 5, subtopicThreeOne), written(5, 5, subtopicThreeOne),
				written(6, 5, subtopicThreeOne));
		SearchResult result = RandomExamSelectionEngine.generate(request, pool);
		assertTrue(result.compliant());
		assertEquals(15, result.marks(Section.PAPER_ONE_WRITTEN));
		assertEquals(5, result.marks(Section.PAPER_TWO_WRITTEN));
	}

	private Question createQuestion(long id, String code, int marks, QuestionResponseType responseType,
			Subtopic subtopic, SourceQuestion source) {
		Question question = new Question(id, booklet, code, "", marks,
				List.of(new QuestionRegion(booklet, 1, 0.1, 0.1, 0.8, 0.2)), subtopic, false, source, null,
				responseType);
		if (responseType == QuestionResponseType.MULTIPLE_CHOICE) {
			question.setAnswer(new Answer(id, "C", List.of()));
		} else {
			AnswerFile answerFile = new AnswerFile(1, booklet.getExam(), "Marking guide",
					new SourceDocument(10, "answers.pdf"));
			question.setAnswer(new Answer(id, null, List.of(new AnswerRegion(answerFile, 1, 0.1, 0.1, 0.8, 0.2))));
		}
		return question;
	}

	private WholeQuestionCandidate descriptorMcq(long id, Subtopic subtopic, long descriptorId) {
		Descriptor descriptor = new Descriptor(descriptorId, syllabus, subtopic,
				subtopic.getCode() + "." + descriptorId, "Descriptor " + descriptorId, 1);
		Question question = new Question(id, booklet, Long.toString(id), "", 1,
				List.of(new QuestionRegion(booklet, 1, 0.1, 0.1, 0.8, 0.2)), descriptor, false, null, null,
				QuestionResponseType.MULTIPLE_CHOICE);
		question.setAnswer(new Answer(id, "C", List.of()));
		MarkAttribution attribution = new MarkAttribution(question.getId(), subtopic.getParent().getParent().getId(),
				subtopic.getParent().getId(), subtopic.getId(), descriptor.getId(), question.getMarks());
		return new WholeQuestionCandidate(List.of(question), List.of(attribution));
	}

	private WholeQuestionCandidate mcq(long id, Subtopic subtopic) {
		Question question = createQuestion(id, Long.toString(id), 1, QuestionResponseType.MULTIPLE_CHOICE, subtopic,
				null);
		return new WholeQuestionCandidate(List.of(question), List.of(attribution(question, subtopic)));
	}

	private List<UnitAllocation> singleUnit() {
		return List.of(new UnitAllocation(3, unitThree.getId(), 100,
				Map.of(topicThreeOne.getId(), 100, topicThreeTwo.getId(), 0)));
	}

	private WholeQuestionCandidate written(long id, int marks, Subtopic subtopic) {
		Question question = createQuestion(id, Long.toString(id), marks, QuestionResponseType.WRITTEN_RESPONSE,
				subtopic, null);
		return new WholeQuestionCandidate(List.of(question), List.of(attribution(question, subtopic)));
	}
}
