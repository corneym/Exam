package au.edu.eq.questionbank.ui.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

import au.edu.eq.questionbank.model.Answer;
import au.edu.eq.questionbank.model.AnswerFile;
import au.edu.eq.questionbank.model.AnswerRegion;
import au.edu.eq.questionbank.model.CurriculumLevel;
import au.edu.eq.questionbank.model.CurriculumNode;
import au.edu.eq.questionbank.model.Descriptor;
import au.edu.eq.questionbank.model.Exam;
import au.edu.eq.questionbank.model.ExamBooklet;
import au.edu.eq.questionbank.model.ExamProvider;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.QuestionRegion;
import au.edu.eq.questionbank.model.QuestionResponseType;
import au.edu.eq.questionbank.model.SourceDocument;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.model.Subtopic;
import au.edu.eq.questionbank.model.SyllabusVersion;
import au.edu.eq.questionbank.model.Topic;
import au.edu.eq.questionbank.model.Unit;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionPool.MarkAttribution;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionPool.WholeQuestionCandidate;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionRequest.SelectionStrategy;

class RandomExamSelectionBalanceTest {

	private final Subject chemistry = new Subject(1, "Chemistry");
	private final SyllabusVersion syllabus = new SyllabusVersion(1, chemistry, "2025", true);
	private final Unit unit = new Unit(101, syllabus, "3", "Unit 3", 1);
	private final Topic topic = new Topic(201, syllabus, unit, "3.1", "Equilibrium", 1);
	private final Subtopic subtopicOne = new Subtopic(301, syllabus, topic, "3.1.1", "Equilibrium concepts", 1);
	private final Subtopic subtopicTwo = new Subtopic(302, syllabus, topic, "3.1.2", "Equilibrium calculations", 2);
	private final Descriptor descriptorOne = new Descriptor(401, syllabus, subtopicOne, "3.1.1.1",
			"Describe equilibrium", 1);
	private final Descriptor descriptorTwo = new Descriptor(402, syllabus, subtopicOne, "3.1.1.2",
			"Explain equilibrium", 2);
	private final Descriptor descriptorThree = new Descriptor(403, syllabus, subtopicTwo, "3.1.2.1",
			"Calculate equilibrium", 1);
	private final ExamBooklet booklet = new ExamBooklet(1,
			new Exam(1, chemistry, new ExamProvider(1, "QCAA"), 2025, "External"), "Paper 1",
			new SourceDocument(1, "questions.pdf"));

	@Test
	void descriptorBalanceDoesNotRewardRepeatedCoverage() {
		List<WholeQuestionCandidate> pool = List.of(candidate(1, 4, descriptorOne), candidate(2, 4, descriptorOne),
				candidate(3, 4, descriptorTwo));
		var balance = new RandomExamSelectionBalance(SelectionStrategy.DESCRIPTOR_BALANCED, pool);
		assertEquals(balance.penalty(pool, new int[] { 2, 0, 0 }), balance.penalty(pool, new int[] { 2, 2, 0 }),
				1.0e-9);
	}

	@Test
	void descriptorBalancePrefersBroadCoverage() {
		List<WholeQuestionCandidate> pool = List.of(candidate(1, 4, descriptorOne), candidate(2, 4, descriptorOne),
				candidate(3, 4, descriptorTwo), candidate(4, 4, descriptorThree));
		var balance = new RandomExamSelectionBalance(SelectionStrategy.DESCRIPTOR_BALANCED, pool);
		double repeatedDescriptorPenalty = balance.penalty(pool, new int[] { 2, 2, 0, 0 });
		double broaderCoveragePenalty = balance.penalty(pool, new int[] { 2, 0, 2, 0 });
		assertTrue(broaderCoveragePenalty < repeatedDescriptorPenalty);
	}

	@Test
	void descriptorCoverageIsOptimalWhenAllAvailableDescriptorsCovered() {
		List<WholeQuestionCandidate> pool = List.of(candidate(1, 4, descriptorOne), candidate(2, 4, descriptorTwo),
				candidate(3, 4, descriptorThree));
		var balance = new RandomExamSelectionBalance(SelectionStrategy.DESCRIPTOR_BALANCED, pool);
		assertEquals(0.0, balance.penalty(pool, new int[] { 2, 2, 2 }), 1.0e-9);
	}

	@Test
	void fullyRandomSelectionHasNoBalancingPenalty() {
		List<WholeQuestionCandidate> pool = List.of(candidate(1, 4, descriptorOne), candidate(2, 4, descriptorThree));
		var balance = new RandomExamSelectionBalance(SelectionStrategy.FULLY_RANDOM, pool);
		assertEquals(0.0, balance.penalty(pool, new int[] { 2, 0 }), 1.0e-9);
		assertEquals(0.0, balance.penalty(pool, new int[] { 0, 0 }), 1.0e-9);
	}

	@Test
	void rejectsMismatchedAssignmentCount() {
		List<WholeQuestionCandidate> pool = List.of(candidate(1, 4, descriptorOne));
		var balance = new RandomExamSelectionBalance(SelectionStrategy.SUBTOPIC_BALANCED, pool);
		assertThrows(IllegalArgumentException.class, () -> balance.penalty(pool, new int[] { 2, 2 }));
	}

	@Test
	void subtopicBalanceIsBasedOnMarksRatherThanQuestionCount() {
		List<WholeQuestionCandidate> pool = List.of(candidate(1, 6, descriptorOne), candidate(2, 2, descriptorThree),
				candidate(3, 6, descriptorThree));
		var balance = new RandomExamSelectionBalance(SelectionStrategy.SUBTOPIC_BALANCED, pool);
		double unequalMarksPenalty = balance.penalty(pool, new int[] { 2, 2, 0 });
		double equalMarksPenalty = balance.penalty(pool, new int[] { 2, 0, 2 });
		assertTrue(equalMarksPenalty < unequalMarksPenalty);
		assertEquals(0.0, equalMarksPenalty, 1.0e-9);
	}

	@Test
	void subtopicBalancePrefersEqualMarksAcrossAvailableSubtopics() {
		List<WholeQuestionCandidate> pool = List.of(candidate(1, 4, descriptorOne), candidate(2, 4, descriptorTwo),
				candidate(3, 4, descriptorThree));
		var balance = new RandomExamSelectionBalance(SelectionStrategy.SUBTOPIC_BALANCED, pool);
		double unbalancedPenalty = balance.penalty(pool, new int[] { 2, 2, 0 });
		double balancedPenalty = balance.penalty(pool, new int[] { 2, 0, 2 });
		assertTrue(balancedPenalty < unbalancedPenalty);
		assertEquals(0.0, balancedPenalty, 1.0e-9);
	}

	@Test
	void topicWithoutSubtopicsHasNoSubtopicBalancingPenalty() {
		Topic directTopic = new Topic(202, syllabus, unit, "3.2", "Direct Descriptors", 2);
		Descriptor directDescriptor = new Descriptor(404, syllabus, directTopic, "3.2.1", "Analyse data", 1);
		List<WholeQuestionCandidate> pool = List.of(candidate(1, 4, directDescriptor));
		var balance = new RandomExamSelectionBalance(SelectionStrategy.SUBTOPIC_BALANCED, pool);
		assertEquals(0.0, balance.penalty(pool, new int[] { 2 }), 1.0e-9);
	}

	@Test
	void unavailableCurriculumNodesAreNotRequiredForBalance() {
		List<WholeQuestionCandidate> pool = List.of(candidate(1, 4, descriptorOne), candidate(2, 4, descriptorTwo));
		var balance = new RandomExamSelectionBalance(SelectionStrategy.SUBTOPIC_BALANCED, pool);

		// No candidate assesses subtopicTwo, so equal
		// coverage of the eligible pool requires only subtopicOne.
		assertEquals(0.0, balance.penalty(pool, new int[] { 2, 2 }), 1.0e-9);
	}

	private WholeQuestionCandidate candidate(long id, int marks, Descriptor descriptor) {
		Question question = new Question(id, booklet, Long.toString(id), "", marks,
				List.of(new QuestionRegion(booklet, 1, 0.1, 0.1, 0.8, 0.2)), descriptor, false, null, null,
				QuestionResponseType.WRITTEN_RESPONSE);
		AnswerFile answerFile = new AnswerFile(1, booklet.getExam(), "Marking guide",
				new SourceDocument(10, "answers.pdf"));
		question.setAnswer(new Answer(id, null, List.of(new AnswerRegion(answerFile, 1, 0.1, 0.1, 0.8, 0.2))));
		CurriculumNode parent = descriptor.getParent();
		long subtopicId = 0;
		if (parent.getLevel() == CurriculumLevel.SUBTOPIC) {
			subtopicId = parent.getId();
			parent = parent.getParent();
		}
		long topicId = parent.getId();
		long unitId = parent.getParent().getId();
		MarkAttribution attribution = new MarkAttribution(question.getId(), unitId, topicId, subtopicId,
				descriptor.getId(), marks);
		return new WholeQuestionCandidate(List.of(question), List.of(attribution));
	}
}
