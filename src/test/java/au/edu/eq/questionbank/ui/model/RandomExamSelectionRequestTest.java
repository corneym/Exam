package au.edu.eq.questionbank.ui.model;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import org.junit.jupiter.api.Test;

import au.edu.eq.questionbank.ui.model.RandomExamSelectionRequest.Composition;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionRequest.SelectionStrategy;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionRequest.UnitAllocation;

class RandomExamSelectionRequestTest {

	private static void assertTargets(RandomExamSelectionRequest request, int mcq, int paperOne, int paperTwo) {
		assertEquals(mcq, request.targetMarks(ExamBuilderDraft.Section.MULTIPLE_CHOICE));
		assertEquals(paperOne, request.targetMarks(ExamBuilderDraft.Section.PAPER_ONE_WRITTEN));
		assertEquals(paperTwo, request.targetMarks(ExamBuilderDraft.Section.PAPER_TWO_WRITTEN));
		assertEquals(request.totalMarks(), mcq + paperOne + paperTwo);
		assertEquals(request.writtenMarks(), paperOne + paperTwo);
	}

	private static RandomExamSelectionRequest createRequest(Composition composition, int totalMarks, int mcqMarks,
			int paperTwoWrittenPercent, List<UnitAllocation> units) {
		return new RandomExamSelectionRequest(composition, totalMarks, mcqMarks, paperTwoWrittenPercent,
				RandomExamSelectionRequest.DEFAULT_TOTAL_MARKS_TOLERANCE,
				RandomExamSelectionRequest.DEFAULT_UNIT_TOLERANCE, RandomExamSelectionRequest.DEFAULT_TOPIC_TOLERANCE,
				units, SelectionStrategy.SUBTOPIC_BALANCED, 12345L);
	}

	private static RandomExamSelectionRequest createRequestWithTolerances(int totalTolerance, int unitTolerance,
			int topicTolerance) {
		return new RandomExamSelectionRequest(Composition.MCQ_P1_P2, 100, 20, 50, totalTolerance, unitTolerance,
				topicTolerance, singleUnit(), SelectionStrategy.SUBTOPIC_BALANCED, 12345L);
	}

	private static List<UnitAllocation> singleUnit() {
		return List.of(new UnitAllocation(3, 101L, 100, Map.of(201L, 50, 202L, 50)));
	}

	@Test
	void acceptsArbitraryTopicCounts() {
		List<UnitAllocation> units = List.of(new UnitAllocation(3, 101L, 40, Map.of(201L, 50, 202L, 50)),
				new UnitAllocation(4, 102L, 60, Map.of(203L, 25, 204L, 25, 205L, 50)));
		var request = createRequest(Composition.MCQ_P1_P2, 100, 20, 50, units);
		assertEquals(2, request.units().get(0).topicPercentages().size());
		assertEquals(3, request.units().get(1).topicPercentages().size());
		var fourTopics = new UnitAllocation(3, 101L, 100, Map.of(201L, 25, 202L, 25, 203L, 25, 204L, 25));
		assertEquals(4, fourTopics.topicPercentages().size());
	}

	@Test
	void acceptsEachSelectionStrategy() {
		for (SelectionStrategy strategy : SelectionStrategy.values()) {
			var request = new RandomExamSelectionRequest(Composition.MCQ_P1_P2, 100, 20, 50, 2, 5, 5, singleUnit(),
					strategy, 12345L);
			assertEquals(strategy, request.strategy());
			assertEquals(12345L, request.randomSeed());
		}
	}

	@Test
	void acceptsSingleUnitThreeOrFour() {
		for (int unitNumber : List.of(3, 4)) {
			var unit = new UnitAllocation(unitNumber, 101L, 100, Map.of(201L, 100));
			var request = createRequest(Composition.MCQ_ONLY, 20, 20, 0, List.of(unit));
			assertEquals(1, request.units().size());
			assertEquals(unitNumber, request.units().getFirst().unitNumber());
			assertEquals(100, request.units().getFirst().percentage());
		}
	}

	@Test
	void acceptsZeroPercentageTopics() {
		var unit = new UnitAllocation(3, 101L, 100, Map.of(201L, 100, 202L, 0));
		assertEquals(0, unit.topicPercentages().get(202L));
		assertEquals(2, unit.topicPercentages().size());
	}

	@Test
	void configurationDefensivelyCopiesCollections() {
		Map<Long, Integer> topics = new HashMap<>();
		topics.put(201L, 100);
		var unit = new UnitAllocation(3, 101L, 100, topics);
		List<UnitAllocation> units = new ArrayList<>();
		units.add(unit);
		var request = createRequest(Composition.MCQ_ONLY, 20, 20, 0, units);
		topics.clear();
		units.clear();
		assertEquals(1, request.units().size());
		assertEquals(Map.of(201L, 100), request.units().getFirst().topicPercentages());
		assertThrows(UnsupportedOperationException.class, () -> request.units().clear());
		assertThrows(UnsupportedOperationException.class, () -> unit.topicPercentages().put(202L, 20));
	}

	@Test
	void derivesMcqOnlyTargets() {
		var request = createRequest(Composition.MCQ_ONLY, 20, 20, 0, singleUnit());
		assertTargets(request, 20, 0, 0);
	}

	@Test
	void derivesPaperOneTargets() {
		var request = createRequest(Composition.MCQ_P1, 60, 20, 0, singleUnit());
		assertTargets(request, 20, 40, 0);
	}

	@Test
	void derivesTwoPaperTargets() {
		var request = createRequest(Composition.MCQ_P1_P2, 110, 20, 50, singleUnit());
		assertTargets(request, 20, 35, 55);
		assertEquals(55, request.paperOneTotalMarks());
	}

	@Test
	void derivesUnequalWrittenPaperTargets() {
		var request = createRequest(Composition.MCQ_P1_P2, 100, 20, 25, singleUnit());
		assertTargets(request, 20, 55, 25);
		assertEquals(75, request.paperOneTotalMarks());
	}

	@Test
	void rejectsDuplicateCurriculumIdentifiers() {
		assertThrows(IllegalArgumentException.class,
				() -> createRequest(Composition.MCQ_ONLY, 20, 20, 0,
						List.of(new UnitAllocation(3, 101L, 50, Map.of(201L, 100)),
								new UnitAllocation(4, 101L, 50, Map.of(202L, 100)))));
		assertThrows(IllegalArgumentException.class,
				() -> createRequest(Composition.MCQ_ONLY, 20, 20, 0,
						List.of(new UnitAllocation(3, 101L, 50, Map.of(201L, 100)),
								new UnitAllocation(4, 102L, 50, Map.of(201L, 100)))));
	}

	@Test
	void rejectsDuplicateUnitNumbers() {
		var units = List.of(new UnitAllocation(3, 101L, 50, Map.of(201L, 100)),
				new UnitAllocation(3, 102L, 50, Map.of(202L, 100)));
		assertThrows(IllegalArgumentException.class, () -> createRequest(Composition.MCQ_ONLY, 20, 20, 0, units));
	}

	@Test
	void rejectsInvalidMarkCombinations() {
		assertThrows(IllegalArgumentException.class, () -> createRequest(Composition.MCQ_ONLY, 0, 0, 0, singleUnit()));
		assertThrows(IllegalArgumentException.class,
				() -> createRequest(Composition.MCQ_ONLY, 20, 10, 0, singleUnit()));
		assertThrows(IllegalArgumentException.class,
				() -> createRequest(Composition.MCQ_ONLY, 20, 20, 50, singleUnit()));
		assertThrows(IllegalArgumentException.class, () -> createRequest(Composition.MCQ_P1, 20, 20, 0, singleUnit()));
		assertThrows(IllegalArgumentException.class, () -> createRequest(Composition.MCQ_P1, 20, 21, 0, singleUnit()));
		assertThrows(IllegalArgumentException.class, () -> createRequest(Composition.MCQ_P1, 20, 0, 0, singleUnit()));
		assertThrows(IllegalArgumentException.class, () -> createRequest(Composition.MCQ_P1, 60, 20, 50, singleUnit()));
		assertThrows(IllegalArgumentException.class,
				() -> createRequest(Composition.MCQ_P1_P2, 21, 20, 50, singleUnit()));
		assertThrows(IllegalArgumentException.class,
				() -> createRequest(Composition.MCQ_P1_P2, 100, 20, 0, singleUnit()));
		assertThrows(IllegalArgumentException.class,
				() -> createRequest(Composition.MCQ_P1_P2, 100, 20, 100, singleUnit()));
	}

	@Test
	void rejectsInvalidTolerances() {
		assertThrows(IllegalArgumentException.class, () -> createRequestWithTolerances(-1, 5, 5));
		assertThrows(IllegalArgumentException.class, () -> createRequestWithTolerances(100, 5, 5));
		assertThrows(IllegalArgumentException.class, () -> createRequestWithTolerances(2, -1, 5));
		assertThrows(IllegalArgumentException.class, () -> createRequestWithTolerances(2, 101, 5));
		assertThrows(IllegalArgumentException.class, () -> createRequestWithTolerances(2, 5, -1));
		assertThrows(IllegalArgumentException.class, () -> createRequestWithTolerances(2, 5, 101));
	}

	@Test
	void rejectsInvalidTopicAllocations() {
		assertThrows(IllegalArgumentException.class, () -> new UnitAllocation(3, 101L, 100, Map.of()));
		assertThrows(IllegalArgumentException.class,
				() -> new UnitAllocation(3, 101L, 100, Map.of(201L, 40, 202L, 40)));
		assertThrows(IllegalArgumentException.class,
				() -> new UnitAllocation(3, 101L, 100, Map.of(201L, 60, 202L, 60)));
		assertThrows(IllegalArgumentException.class,
				() -> new UnitAllocation(3, 101L, 100, Map.of(201L, -10, 202L, 110)));
		assertThrows(IllegalArgumentException.class, () -> new UnitAllocation(3, 101L, 100, Map.of(0L, 100)));
	}

	@Test
	void rejectsInvalidUnitAllocations() {
		assertThrows(IllegalArgumentException.class, () -> new UnitAllocation(2, 101L, 100, Map.of(201L, 100)));
		assertThrows(IllegalArgumentException.class, () -> new UnitAllocation(3, 0L, 100, Map.of(201L, 100)));
		assertThrows(IllegalArgumentException.class, () -> new UnitAllocation(3, 101L, 0, Map.of(201L, 100)));
		assertThrows(IllegalArgumentException.class, () -> createRequest(Composition.MCQ_ONLY, 20, 20, 0, List.of()));
		assertThrows(IllegalArgumentException.class, () -> createRequest(Composition.MCQ_ONLY, 20, 20, 0,
				List.of(new UnitAllocation(3, 101L, 90, Map.of(201L, 100)))));
		assertThrows(IllegalArgumentException.class,
				() -> createRequest(Composition.MCQ_ONLY, 20, 20, 0,
						List.of(new UnitAllocation(3, 101L, 60, Map.of(201L, 100)),
								new UnitAllocation(4, 102L, 60, Map.of(202L, 100)))));
	}

	@Test
	void rejectsPaperSplitThatLeavesNoPaperOneWrittenMarks() {
		assertThrows(IllegalArgumentException.class,
				() -> createRequest(Composition.MCQ_P1_P2, 100, 20, 80, singleUnit()));
		assertThrows(IllegalArgumentException.class,
				() -> createRequest(Composition.MCQ_P1_P2, 100, 20, 90, singleUnit()));
	}

	@Test
	void roundsWrittenTargetsWithoutLosingMarks() {
		var request = createRequest(Composition.MCQ_P1_P2, 101, 20, 50, singleUnit());
		assertTargets(request, 20, 30, 51);
		assertEquals(50, request.paperOneTotalMarks());
		assertEquals(81, request.writtenMarks());
	}

	@Test
	void totalMarkToleranceIncludesBothBoundaries() {
		var request = createRequestWithTolerances(2, 5, 5);
		assertFalse(request.totalMarksWithinTolerance(97));
		assertTrue(request.totalMarksWithinTolerance(98));
		assertTrue(request.totalMarksWithinTolerance(99));
		assertTrue(request.totalMarksWithinTolerance(100));
		assertTrue(request.totalMarksWithinTolerance(101));
		assertTrue(request.totalMarksWithinTolerance(102));
		assertFalse(request.totalMarksWithinTolerance(103));
		assertFalse(request.totalMarksWithinTolerance(-1));
	}

	@Test
	void zeroToleranceRequiresExactTotal() {
		var request = createRequestWithTolerances(0, 0, 0);
		assertFalse(request.totalMarksWithinTolerance(99));
		assertTrue(request.totalMarksWithinTolerance(100));
		assertFalse(request.totalMarksWithinTolerance(101));
		assertEquals(0, request.unitTolerance());
		assertEquals(0, request.topicTolerance());
	}
}
