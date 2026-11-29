package au.edu.eq.questionbank.ui.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

import org.junit.jupiter.api.Test;

import au.edu.eq.questionbank.model.Answer;
import au.edu.eq.questionbank.model.AnswerFile;
import au.edu.eq.questionbank.model.AnswerRegion;
import au.edu.eq.questionbank.model.CurriculumNode;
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
import au.edu.eq.questionbank.service.retrieval.QuestionRetrievalResult;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionPool.MarkAttribution;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionPool.WholeQuestionCandidate;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionRequest.Composition;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionRequest.SelectionStrategy;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionRequest.UnitAllocation;

class RandomExamSelectionPoolTest {

	private final Subject chemistry = new Subject(1, "Chemistry");
	private final SyllabusVersion current = new SyllabusVersion(1, chemistry, "2025", true);
	private final SyllabusVersion historical = new SyllabusVersion(2, chemistry, "2019", false);
	private final Unit unitThree = new Unit(101, current, "3", "Unit 3", 1);
	private final Unit unitFour = new Unit(102, current, "4", "Unit 4", 2);
	private final Topic topicThreeOne = new Topic(201, current, unitThree, "3.1", "Equilibrium", 1);
	private final Topic topicThreeTwo = new Topic(202, current, unitThree, "3.2", "Redox", 2);
	private final Topic topicFourOne = new Topic(203, current, unitFour, "4.1", "Organic chemistry", 1);
	private final Topic topicFourTwo = new Topic(204, current, unitFour, "4.2", "Chemical synthesis", 2);
	private final Topic topicFourThree = new Topic(205, current, unitFour, "4.3", "Chemical analysis", 3);
	private final Subtopic subtopicThreeOne = new Subtopic(301, current, topicThreeOne, "3.1.1", "Equilibrium systems",
			1);
	private final Subtopic subtopicThreeOneSecond = new Subtopic(302, current, topicThreeOne, "3.1.2",
			"Equilibrium calculations", 2);
	private final Subtopic subtopicThreeTwo = new Subtopic(303, current, topicThreeTwo, "3.2.1", "Redox reactions", 1);
	private final Subtopic subtopicFourOne = new Subtopic(304, current, topicFourOne, "4.1.1", "Organic structures", 1);
	private final Descriptor descriptorOne = new Descriptor(401, current, subtopicThreeOne, "3.1.1.1",
			"Describe equilibrium", 1);
	private final Descriptor descriptorTwo = new Descriptor(402, current, subtopicThreeOne, "3.1.1.2",
			"Explain equilibrium", 2);
	private final Descriptor descriptorThree = new Descriptor(403, current, subtopicThreeOneSecond, "3.1.2.1",
			"Calculate equilibrium", 1);
	private final Descriptor directDescriptor = new Descriptor(404, current, topicFourThree, "4.3.1",
			"Analyse chemical samples", 1);
	private final ExamBooklet booklet = createBooklet(chemistry, 1);
	private final ExamBuilderDraft draft = new ExamBuilderDraft(chemistry);

	private static void assertMarksConserved(WholeQuestionCandidate candidate) {
		double attributed = candidate.attribution().stream().mapToDouble(MarkAttribution::marks).sum();
		assertEquals(candidate.marks(), attributed, 1.0e-9);
		for (Question constituent : candidate.questions()) {
			double constituentMarks = candidate.attribution().stream()
					.filter(attribution -> attribution.questionId() == constituent.getId())
					.mapToDouble(MarkAttribution::marks).sum();
			assertEquals(constituent.getMarks(), constituentMarks, 1.0e-9);
		}
	}

	private static ExamBooklet createBooklet(Subject subject, long id) {
		Exam exam = new Exam(id, subject, new ExamProvider(id, "QCAA"), 2025, "External");
		return new ExamBooklet(id, exam, "Paper 1", new SourceDocument(id, "questions.pdf"));
	}

	private static Question createQuestion(long id, ExamBooklet sourceBooklet, String code, int marks,
			QuestionResponseType responseType, CurriculumNode classification, SourceQuestion source, boolean answered) {
		Question question = new Question(id, sourceBooklet, code, "", marks,
				List.of(new QuestionRegion(sourceBooklet, 1, 0.1, 0.1, 0.8, 0.2)), classification, false, source, null,
				responseType);
		if (!answered) {
			return question;
		}
		if (responseType == QuestionResponseType.MULTIPLE_CHOICE) {
			question.setAnswer(new Answer(id, "C", List.of()));
		} else if (responseType == QuestionResponseType.WRITTEN_RESPONSE) {
			AnswerFile answerFile = new AnswerFile(1, sourceBooklet.getExam(), "Marking guide",
					new SourceDocument(10, "answers.pdf"));
			question.setAnswer(new Answer(id, null, List.of(new AnswerRegion(answerFile, 1, 0.1, 0.1, 0.8, 0.2))));
		}
		return question;
	}

	private static double marksForDescriptor(WholeQuestionCandidate candidate, long descriptorId) {
		return candidate.attribution().stream().filter(attribution -> attribution.descriptorId() == descriptorId)
				.mapToDouble(MarkAttribution::marks).sum();
	}

	private static double marksForSubtopic(WholeQuestionCandidate candidate, long subtopicId) {
		return candidate.attribution().stream().filter(attribution -> attribution.subtopicId() == subtopicId)
				.mapToDouble(MarkAttribution::marks).sum();
	}

	private static double marksForTopic(WholeQuestionCandidate candidate, long topicId) {
		return candidate.attribution().stream().filter(attribution -> attribution.topicId() == topicId)
				.mapToDouble(MarkAttribution::marks).sum();
	}

	private static double marksForUnit(WholeQuestionCandidate candidate, long unitId) {
		return candidate.attribution().stream().filter(attribution -> attribution.unitId() == unitId)
				.mapToDouble(MarkAttribution::marks).sum();
	}

	private static QuestionRetrievalResult result(Question question, CurriculumNode... placements) {
		return new QuestionRetrievalResult(question, List.of(placements));
	}

	@Test
	void acceptsArbitraryTopicCountsFromCurriculum() {
		Question question = createQuestion(10, "1", 1, QuestionResponseType.MULTIPLE_CHOICE, descriptorOne, null, true);
		List<WholeQuestionCandidate> pool = build(bothUnitsRequest(), List.of(question),
				List.of(result(question, descriptorOne)), Set.of(), Map.of());
		assertEquals(1, pool.size());
	}

	@Test
	void attributesDirectDescriptorWithoutInventingSubtopic() {
		Question question = createQuestion(10, "21", 4, QuestionResponseType.WRITTEN_RESPONSE, directDescriptor, null,
				true);
		WholeQuestionCandidate candidate = build(bothUnitsRequest(), List.of(question),
				List.of(result(question, directDescriptor)), Set.of(), Map.of()).getFirst();
		MarkAttribution contribution = candidate.attribution().getFirst();
		assertEquals(unitFour.getId(), contribution.unitId());
		assertEquals(topicFourThree.getId(), contribution.topicId());
		assertEquals(0L, contribution.subtopicId());
		assertEquals(directDescriptor.getId(), contribution.descriptorId());
		assertEquals(4.0, contribution.marks(), 1.0e-9);
	}

	@Test
	void attributesHistoricalQuestionUsingCurrentMapping() {
		Unit oldUnit = new Unit(501, historical, "3", "Old Unit", 1);
		Topic oldTopic = new Topic(502, historical, oldUnit, "3.1", "Old Topic", 1);
		Subtopic oldSubtopic = new Subtopic(503, historical, oldTopic, "3.1.1", "Old Subtopic", 1);
		Question question = createQuestion(10, "21", 5, QuestionResponseType.WRITTEN_RESPONSE, oldSubtopic, null, true);
		WholeQuestionCandidate candidate = build(bothUnitsRequest(), List.of(question),
				List.of(result(question, subtopicFourOne)), Set.of(), Map.of()).getFirst();
		assertEquals(oldSubtopic, question.getClassification());
		assertEquals(5.0, marksForUnit(candidate, unitFour.getId()), 1.0e-9);
		assertEquals(0.0, marksForUnit(candidate, unitThree.getId()), 1.0e-9);
	}

	@Test
	void attributesMultipartMarksToDifferentUnitsAndTopics() {
		SourceQuestion source = new SourceQuestion(1, booklet, "21");
		Question partA = createQuestion(10, "21a", 3, QuestionResponseType.WRITTEN_RESPONSE, descriptorOne, source,
				true);
		Question partB = createQuestion(11, "21b", 5, QuestionResponseType.WRITTEN_RESPONSE, subtopicFourOne, source,
				true);
		List<WholeQuestionCandidate> pool = build(bothUnitsRequest(), List.of(partB, partA),
				List.of(result(partA, descriptorOne), result(partB, subtopicFourOne)), Set.of(), Map.of());
		assertEquals(1, pool.size());
		WholeQuestionCandidate candidate = pool.getFirst();
		assertEquals(List.of(partA, partB), candidate.questions());
		assertEquals(8, candidate.marks());
		assertEquals(3.0, marksForUnit(candidate, unitThree.getId()), 1.0e-9);
		assertEquals(5.0, marksForUnit(candidate, unitFour.getId()), 1.0e-9);
		assertEquals(3.0, marksForTopic(candidate, topicThreeOne.getId()), 1.0e-9);
		assertEquals(5.0, marksForTopic(candidate, topicFourOne.getId()), 1.0e-9);
		assertMarksConserved(candidate);
	}

	@Test
	void candidatePoolHasStableOrdering() {
		Question first = createQuestion(10, "1", 1, QuestionResponseType.MULTIPLE_CHOICE, descriptorOne, null, true);
		Question second = createQuestion(20, "2", 1, QuestionResponseType.MULTIPLE_CHOICE, descriptorOne, null, true);
		List<QuestionRetrievalResult> mappings = List.of(result(second, descriptorOne), result(first, descriptorOne));
		List<WholeQuestionCandidate> forward = build(bothUnitsRequest(), List.of(first, second), mappings, Set.of(),
				Map.of());
		List<WholeQuestionCandidate> reversed = build(bothUnitsRequest(), List.of(second, first), mappings, Set.of(),
				Map.of());
		assertEquals(List.of(10L, 20L), forward.stream().map(WholeQuestionCandidate::representativeId).toList());
		assertEquals(forward, reversed);
		assertThrows(UnsupportedOperationException.class, forward::clear);
	}

	@Test
	void excludesEntireMultipartQuestionOutsideSelectedUnits() {
		SourceQuestion source = new SourceQuestion(1, booklet, "21");
		Question partA = createQuestion(10, "21a", 3, QuestionResponseType.WRITTEN_RESPONSE, descriptorOne, source,
				true);
		Question partB = createQuestion(11, "21b", 5, QuestionResponseType.WRITTEN_RESPONSE, subtopicFourOne, source,
				true);
		List<WholeQuestionCandidate> pool = build(unitThreeRequest(), List.of(partA, partB),
				List.of(result(partA, descriptorOne), result(partB, subtopicFourOne)), Set.of(), Map.of());
		assertTrue(pool.isEmpty());
	}

	@Test
	void excludesEntireMultipartQuestionWhenAnyPartIsReserved() {
		SourceQuestion source = new SourceQuestion(1, booklet, "21");
		Question partA = createQuestion(10, "21a", 3, QuestionResponseType.WRITTEN_RESPONSE, descriptorOne, source,
				true);
		Question partB = createQuestion(11, "21b", 5, QuestionResponseType.WRITTEN_RESPONSE, subtopicFourOne, source,
				true);
		List<WholeQuestionCandidate> pool = build(bothUnitsRequest(), List.of(partA, partB),
				List.of(result(partA, descriptorOne), result(partB, subtopicFourOne)), Set.of(partB.getId()), Map.of());
		assertTrue(pool.isEmpty());
		assertTrue(draft.isEmpty());
	}

	@Test
	void excludesEntireMultipartQuestionWhenAnyPartIsUnanswered() {
		SourceQuestion source = new SourceQuestion(1, booklet, "21");
		Question partA = createQuestion(10, "21a", 3, QuestionResponseType.WRITTEN_RESPONSE, descriptorOne, source,
				true);
		Question partB = createQuestion(11, "21b", 5, QuestionResponseType.WRITTEN_RESPONSE, descriptorOne, source,
				false);
		List<WholeQuestionCandidate> pool = build(bothUnitsRequest(), List.of(partA, partB),
				List.of(result(partA, descriptorOne), result(partB, descriptorOne)), Set.of(), Map.of());
		assertTrue(pool.isEmpty());
	}

	@Test
	void excludesEntireMultipartQuestionWhenPartHasNoApplicableMapping() {
		SourceQuestion source = new SourceQuestion(1, booklet, "21");
		Question partA = createQuestion(10, "21a", 3, QuestionResponseType.WRITTEN_RESPONSE, descriptorOne, source,
				true);
		Question partB = createQuestion(11, "21b", 5, QuestionResponseType.WRITTEN_RESPONSE, descriptorOne, source,
				true);

		// Only part A has current applicability.
		// The complete corpus still contains both constituents.
		List<WholeQuestionCandidate> pool = build(bothUnitsRequest(), List.of(partA, partB),
				List.of(result(partA, descriptorOne)), Set.of(), Map.of());
		assertTrue(pool.isEmpty());
	}

	@Test
	void excludesQuestionsAlreadySelectedInAnotherPaper() {
		Question question = createQuestion(10, "21", 5, QuestionResponseType.WRITTEN_RESPONSE, descriptorOne, null,
				true);
		assertTrue(draft.add(ExamBuilderDraft.Section.PAPER_TWO_WRITTEN, question));
		List<WholeQuestionCandidate> pool = build(bothUnitsRequest(), List.of(question),
				List.of(result(question, descriptorOne)), Set.of(), Map.of());
		assertTrue(pool.isEmpty());
		assertEquals(1, draft.getTotalSelectedCount());
	}

	@Test
	void excludesQuestionsBelongingToAnotherSubject() {
		Subject physics = new Subject(2, "Physics");
		SyllabusVersion physicsSyllabus = new SyllabusVersion(3, physics, "2025", true);
		Unit physicsUnit = new Unit(601, physicsSyllabus, "3", "Physics Unit 3", 1);
		Topic physicsTopic = new Topic(602, physicsSyllabus, physicsUnit, "3.1", "Physics Topic", 1);
		Subtopic physicsSubtopic = new Subtopic(603, physicsSyllabus, physicsTopic, "3.1.1", "Physics Subtopic", 1);
		ExamBooklet physicsBooklet = createBooklet(physics, 2);
		Question physicsQuestion = createQuestion(20, physicsBooklet, "1", 1, QuestionResponseType.MULTIPLE_CHOICE,
				physicsSubtopic, null, true);
		Question chemistryQuestion = createQuestion(10, "1", 1, QuestionResponseType.MULTIPLE_CHOICE, descriptorOne,
				null, true);
		List<WholeQuestionCandidate> pool = build(bothUnitsRequest(), List.of(physicsQuestion, chemistryQuestion),
				List.of(result(chemistryQuestion, descriptorOne)), Set.of(), Map.of());
		assertEquals(1, pool.size());
		assertEquals(chemistryQuestion, pool.getFirst().questions().getFirst());
	}

	@Test
	void excludesWrittenQuestionsForMcqOnlyComposition() {
		Question mcq = createQuestion(10, "1", 1, QuestionResponseType.MULTIPLE_CHOICE, descriptorOne, null, true);
		Question written = createQuestion(11, "21", 5, QuestionResponseType.WRITTEN_RESPONSE, descriptorOne, null,
				true);
		var request = new RandomExamSelectionRequest(Composition.MCQ_ONLY, 20, 20, 0, 2, 5, 5,
				bothUnitsRequest().units(), SelectionStrategy.FULLY_RANDOM, 12345L);
		List<WholeQuestionCandidate> pool = build(request, List.of(written, mcq),
				List.of(result(mcq, descriptorOne), result(written, descriptorOne)), Set.of(), Map.of());
		assertEquals(1, pool.size());
		assertEquals(QuestionResponseType.MULTIPLE_CHOICE, pool.getFirst().responseType());
	}

	@Test
	void excludesZeroPercentageTopics() {
		Question question = createQuestion(10, "21", 5, QuestionResponseType.WRITTEN_RESPONSE, subtopicThreeTwo, null,
				true);
		var request = new RandomExamSelectionRequest(Composition.MCQ_P1, 60, 20, 0, 2, 5, 5,
				List.of(new UnitAllocation(3, unitThree.getId(), 100,
						Map.of(topicThreeOne.getId(), 100, topicThreeTwo.getId(), 0))),
				SelectionStrategy.FULLY_RANDOM, 12345L);
		List<WholeQuestionCandidate> pool = build(request, List.of(question),
				List.of(result(question, subtopicThreeTwo)), Set.of(), Map.of());
		assertTrue(pool.isEmpty());
	}

	@Test
	void multipleDescriptorMappingsDoNotInflateTopicMarks() {
		Question question = createQuestion(10, "21", 6, QuestionResponseType.WRITTEN_RESPONSE, descriptorOne, null,
				true);
		WholeQuestionCandidate candidate = build(bothUnitsRequest(), List.of(question),
				List.of(result(question, descriptorOne, descriptorTwo, subtopicFourOne)), Set.of(), Map.of())
				.getFirst();
		assertEquals(3.0, marksForTopic(candidate, topicThreeOne.getId()), 1.0e-9);
		assertEquals(3.0, marksForTopic(candidate, topicFourOne.getId()), 1.0e-9);
		assertEquals(1.5, marksForDescriptor(candidate, descriptorOne.getId()), 1.0e-9);
		assertEquals(1.5, marksForDescriptor(candidate, descriptorTwo.getId()), 1.0e-9);
		assertMarksConserved(candidate);
	}

	@Test
	void multipleMappingsDivideMarksAcrossDistinctSubtopics() {
		Question question = createQuestion(10, "21", 6, QuestionResponseType.WRITTEN_RESPONSE, descriptorOne, null,
				true);
		WholeQuestionCandidate candidate = build(bothUnitsRequest(), List.of(question),
				List.of(result(question, descriptorOne, descriptorTwo, descriptorThree)), Set.of(), Map.of())
				.getFirst();
		assertEquals(3.0, marksForSubtopic(candidate, subtopicThreeOne.getId()), 1.0e-9);
		assertEquals(3.0, marksForSubtopic(candidate, subtopicThreeOneSecond.getId()), 1.0e-9);
		assertEquals(1.5, marksForDescriptor(candidate, descriptorOne.getId()), 1.0e-9);
		assertEquals(1.5, marksForDescriptor(candidate, descriptorTwo.getId()), 1.0e-9);
		assertEquals(3.0, marksForDescriptor(candidate, descriptorThree.getId()), 1.0e-9);
		assertMarksConserved(candidate);
	}

	@Test
	void originalSubtopicMappingDoesNotDuplicateDescriptorMarks() {
		Question question = createQuestion(10, "21", 5, QuestionResponseType.WRITTEN_RESPONSE, descriptorOne, null,
				true);
		WholeQuestionCandidate candidate = build(bothUnitsRequest(), List.of(question),
				List.of(result(question, subtopicThreeOne, descriptorOne)), Set.of(), Map.of()).getFirst();
		assertEquals(1, candidate.attribution().size());
		assertEquals(5.0, marksForDescriptor(candidate, descriptorOne.getId()), 1.0e-9);
		assertMarksConserved(candidate);
	}

	@Test
	void outputExclusionsRemoveOnlySpecifiedPlacements() {
		Question question = createQuestion(10, "21", 5, QuestionResponseType.WRITTEN_RESPONSE, descriptorOne, null,
				true);
		WholeQuestionCandidate candidate = build(bothUnitsRequest(), List.of(question),
				List.of(result(question, descriptorOne, subtopicFourOne)), Set.of(),
				Map.of(question.getId(), Set.of(descriptorOne.getId()))).getFirst();
		assertEquals(0.0, marksForUnit(candidate, unitThree.getId()), 1.0e-9);
		assertEquals(5.0, marksForUnit(candidate, unitFour.getId()), 1.0e-9);
		assertMarksConserved(candidate);
	}

	@Test
	void rejectsCandidateWhenAllPlacementsAreExcluded() {
		Question question = createQuestion(10, "21", 5, QuestionResponseType.WRITTEN_RESPONSE, descriptorOne, null,
				true);
		List<WholeQuestionCandidate> pool = build(bothUnitsRequest(), List.of(question),
				List.of(result(question, descriptorOne)), Set.of(),
				Map.of(question.getId(), Set.of(descriptorOne.getId())));
		assertTrue(pool.isEmpty());
	}

	@Test
	void rejectsCandidateWithIncorrectMarkAttribution() {
		Question question = createQuestion(10, "21", 5, QuestionResponseType.WRITTEN_RESPONSE, descriptorOne, null,
				true);
		var incomplete = new MarkAttribution(question.getId(), unitThree.getId(), topicThreeOne.getId(),
				subtopicThreeOne.getId(), descriptorOne.getId(), 4.0);
		var excessive = new MarkAttribution(question.getId(), unitThree.getId(), topicThreeOne.getId(),
				subtopicThreeOne.getId(), descriptorOne.getId(), 6.0);
		assertThrows(IllegalArgumentException.class,
				() -> new WholeQuestionCandidate(List.of(question), List.of(incomplete)));
		assertThrows(IllegalArgumentException.class,
				() -> new WholeQuestionCandidate(List.of(question), List.of(excessive)));
	}

	@Test
	void rejectsDuplicateQuestionIdentifiersInCorpus() {
		Question question = createQuestion(10, "1", 1, QuestionResponseType.MULTIPLE_CHOICE, descriptorOne, null, true);
		assertThrows(IllegalArgumentException.class, () -> build(bothUnitsRequest(), List.of(question, question),
				List.of(result(question, descriptorOne)), Set.of(), Map.of()));
	}

	@Test
	void rejectsMissingTopicAllocation() {
		var request = new RandomExamSelectionRequest(Composition.MCQ_P1, 60, 20, 0, 2, 5, 5,
				List.of(new UnitAllocation(3, unitThree.getId(), 100, Map.of(topicThreeOne.getId(), 100))),
				SelectionStrategy.FULLY_RANDOM, 12345L);
		assertThrows(IllegalArgumentException.class, () -> build(request, List.of(), List.of(), Set.of(), Map.of()));
	}

	@Test
	void rejectsTopicAllocationBelongingToAnotherUnit() {
		var request = new RandomExamSelectionRequest(Composition.MCQ_P1, 60, 20, 0, 2, 5, 5,
				List.of(new UnitAllocation(3, unitThree.getId(), 100,
						Map.of(topicThreeOne.getId(), 50, topicFourOne.getId(), 50))),
				SelectionStrategy.FULLY_RANDOM, 12345L);
		assertThrows(IllegalArgumentException.class, () -> build(request, List.of(), List.of(), Set.of(), Map.of()));
	}

	@Test
	void rejectsUnitNumberAndIdentifierMismatch() {
		var request = new RandomExamSelectionRequest(Composition.MCQ_P1, 60, 20, 0, 2, 5, 5,
				List.of(new UnitAllocation(4, unitThree.getId(), 100,
						Map.of(topicThreeOne.getId(), 50, topicThreeTwo.getId(), 50))),
				SelectionStrategy.FULLY_RANDOM, 12345L);
		assertThrows(IllegalArgumentException.class, () -> build(request, List.of(), List.of(), Set.of(), Map.of()));
	}

	@Test
	void standaloneAndSourceGroupIdentifiersDoNotCollide() {
		SourceQuestion source = new SourceQuestion(10, booklet, "21");
		Question standalone = createQuestion(10, "20", 3, QuestionResponseType.WRITTEN_RESPONSE, descriptorOne, null,
				true);
		Question part = createQuestion(11, "21a", 5, QuestionResponseType.WRITTEN_RESPONSE, descriptorOne, source,
				true);
		List<WholeQuestionCandidate> pool = build(bothUnitsRequest(), List.of(standalone, part),
				List.of(result(standalone, descriptorOne), result(part, descriptorOne)), Set.of(), Map.of());
		assertEquals(2, pool.size());
		assertEquals(3, pool.get(0).marks());
		assertEquals(5, pool.get(1).marks());
	}

	@Test
	void writtenQuestionAppearsOnlyOnceForTwoPaperExamination() {
		Question question = createQuestion(10, "21", 5, QuestionResponseType.WRITTEN_RESPONSE, descriptorOne, null,
				true);
		List<WholeQuestionCandidate> pool = build(bothUnitsRequest(), List.of(question),
				List.of(result(question, descriptorOne)), Set.of(), Map.of());
		assertEquals(1, pool.size());
		assertEquals(5, pool.getFirst().marks());
		assertEquals(QuestionResponseType.WRITTEN_RESPONSE, pool.getFirst().responseType());
		assertTrue(draft.isEmpty());
	}

	private RandomExamSelectionRequest bothUnitsRequest() {
		return new RandomExamSelectionRequest(
				Composition.MCQ_P1_P2, 100, 20, 50, 2, 5, 5, List
						.of(new UnitAllocation(3, unitThree.getId(), 50,
								Map.of(topicThreeOne.getId(), 50, topicThreeTwo.getId(), 50)),
								new UnitAllocation(4, unitFour.getId(), 50,
										Map.of(topicFourOne.getId(), 40, topicFourTwo.getId(), 30,
												topicFourThree.getId(), 30))),
				SelectionStrategy.SUBTOPIC_BALANCED, 12345L);
	}

	private List<WholeQuestionCandidate> build(RandomExamSelectionRequest request, List<Question> corpus,
			List<QuestionRetrievalResult> results, Set<Long> lockedIds, Map<Long, Set<Long>> exclusions) {
		return RandomExamSelectionPool.build(request, draft, corpus, lockedIds, current, curriculumNodes(), results,
				exclusions);
	}

	private Question createQuestion(long id, String code, int marks, QuestionResponseType responseType,
			CurriculumNode classification, SourceQuestion source, boolean answered) {
		return createQuestion(id, booklet, code, marks, responseType, classification, source, answered);
	}

	private Map<Long, CurriculumNode> curriculumNodes() {
		List<CurriculumNode> nodes = List.of(unitThree, unitFour, topicThreeOne, topicThreeTwo, topicFourOne,
				topicFourTwo, topicFourThree, subtopicThreeOne, subtopicThreeOneSecond, subtopicThreeTwo,
				subtopicFourOne, descriptorOne, descriptorTwo, descriptorThree, directDescriptor);
		Map<Long, CurriculumNode> indexed = new HashMap<>();
		for (CurriculumNode node : nodes) {
			indexed.put(node.getId(), node);
		}
		return Map.copyOf(indexed);
	}

	private RandomExamSelectionRequest unitThreeRequest() {
		return new RandomExamSelectionRequest(Composition.MCQ_P1, 60, 20, 0, 2, 5, 5,
				List.of(new UnitAllocation(3, unitThree.getId(), 100,
						Map.of(topicThreeOne.getId(), 50, topicThreeTwo.getId(), 50))),
				SelectionStrategy.SUBTOPIC_BALANCED, 12345L);
	}
}
