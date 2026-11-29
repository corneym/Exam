package au.edu.eq.questionbank.ui.model;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Immutable, validated configuration for random examination Question selection.
 *
 * <p>
 * Paper 1 includes both multiple-choice and written-response marks. Paper
 * percentages are relative to the complete examination mark target.
 *
 * <p>
 * Curriculum allocations use persistent node identifiers. Topic percentages are
 * relative to their containing Unit, while Unit percentages are relative to the
 * entire examination.
 *
 * @param composition         requested examination structure
 * @param totalMarks          target total examination marks
 * @param mcqMarks            exact target multiple-choice marks within Paper 1
 * @param paperTwoPercent     percentage of total examination marks allocated to
 *                            Paper 2
 * @param totalMarksTolerance permitted absolute total-mark deviation
 * @param unitTolerance       permitted Unit deviation in percentage points
 * @param topicTolerance      permitted Topic deviation in percentage points
 * @param units               immutable selected Unit allocations
 * @param strategy            selection strategy within Topics
 * @param randomSeed          seed for reproducible random selection
 */
public record RandomExamSelectionRequest(Composition composition, int totalMarks, int mcqMarks, int paperTwoPercent,
		int totalMarksTolerance, int unitTolerance, int topicTolerance, List<UnitAllocation> units,
		SelectionStrategy strategy, long randomSeed) {

	/** Default permitted total-mark deviation. */
	public static final int DEFAULT_TOTAL_MARKS_TOLERANCE = 2;
	/** Default permitted Unit deviation in percentage points. */
	public static final int DEFAULT_UNIT_TOLERANCE = 5;
	/** Default permitted Topic deviation in percentage points. */
	public static final int DEFAULT_TOPIC_TOLERANCE = 5;
	/** Default Paper 2 share of the complete examination mark target. */
	public static final int DEFAULT_PAPER_TWO_PERCENT = 50;

	/**
	 * Creates a validated random examination selection request.
	 *
	 * @param composition         requested examination structure
	 * @param totalMarks          target total marks
	 * @param mcqMarks            exact target multiple-choice marks within Paper 1
	 * @param paperTwoPercent     Paper 2 percentage of total examination marks
	 * @param totalMarksTolerance permitted total-mark deviation
	 * @param unitTolerance       permitted Unit percentage-point deviation
	 * @param topicTolerance      permitted Topic percentage-point deviation
	 * @param units               selected Unit allocations, defensively copied
	 * @param strategy            within-Topic selection strategy
	 * @param randomSeed          reproducible random seed
	 * @throws NullPointerException     if a required argument is null
	 * @throws IllegalArgumentException if marks, tolerances, composition or
	 *                                  curriculum allocations are invalid
	 */
	public RandomExamSelectionRequest {
		Objects.requireNonNull(composition, "composition");
		Objects.requireNonNull(strategy, "strategy");
		units = List.copyOf(Objects.requireNonNull(units, "units"));
		validateMarks(composition, totalMarks, mcqMarks, paperTwoPercent);
		if (totalMarksTolerance < 0 || totalMarksTolerance >= totalMarks) {
			throw new IllegalArgumentException(
					"Total marks tolerance must be non-negative " + "and less than total marks.");
		}
		validatePercentage(unitTolerance, "Unit tolerance");
		validatePercentage(topicTolerance, "Topic tolerance");
		validateUnits(units);
	}

	/**
	 * Returns the complete Paper 1 mark target.
	 *
	 * @return combined MCQ and Paper 1 written-response marks
	 */
	public int paperOneTotalMarks() {
		return totalMarks - paperTwoTargetMarks();
	}

	/**
	 * Determines the nominal target for a particular examination section.
	 *
	 * @param section requested examination section
	 * @return target marks, or zero for an excluded section
	 * @throws NullPointerException if section is null
	 */
	public int targetMarks(ExamBuilderDraft.Section section) {
		Objects.requireNonNull(section, "section");
		return switch (section) {
		case MULTIPLE_CHOICE -> mcqMarks;
		case PAPER_ONE_WRITTEN -> paperOneTotalMarks() - mcqMarks;
		case PAPER_TWO_WRITTEN -> paperTwoTargetMarks();
		};
	}

	/**
	 * Determines whether an actual total is within the permitted mark range.
	 *
	 * @param actualMarks actual selected examination marks
	 * @return true if the total is within the inclusive tolerance
	 */
	public boolean totalMarksWithinTolerance(int actualMarks) {
		return actualMarks >= 0 && Math.abs((long) actualMarks - totalMarks) <= totalMarksTolerance;
	}

	/**
	 * Returns the nominal written-response mark budget.
	 *
	 * @return total target marks less the exact MCQ target
	 */
	public int writtenMarks() {
		return totalMarks - mcqMarks;
	}

	private int paperTwoTargetMarks() {
		if (composition != Composition.MCQ_P1_P2) {
			return 0;
		}

		// Split the complete examination, not the written budget.
		// Paper 1 receives the remainder, including all MCQ marks.
		return roundedPercentage(totalMarks, paperTwoPercent);
	}

	private static int roundedPercentage(int marks, int percentage) {
		return (int) (((long) marks * percentage + 50) / 100);
	}

	private static void validateMarks(Composition composition, int totalMarks, int mcqMarks, int paperTwoPercent) {
		if (totalMarks <= 0) {
			throw new IllegalArgumentException("Total marks must be positive.");
		}
		if (mcqMarks <= 0 || mcqMarks > totalMarks) {
			throw new IllegalArgumentException("MCQ marks must be positive and must not " + "exceed total marks.");
		}
		validatePercentage(paperTwoPercent, "Paper 2 percentage");
		int writtenMarks = totalMarks - mcqMarks;
		switch (composition) {
		case MCQ_ONLY -> {
			if (writtenMarks != 0 || paperTwoPercent != 0) {
				throw new IllegalArgumentException("An MCQ-only examination cannot " + "contain written marks.");
			}
		}
		case MCQ_P1 -> {
			if (writtenMarks <= 0 || paperTwoPercent != 0) {
				throw new IllegalArgumentException(
						"Paper 1 requires positive written marks " + "and no Paper 2 allocation.");
			}
		}
		case MCQ_P1_P2 -> {
			int paperTwoMarks = roundedPercentage(totalMarks, paperTwoPercent);
			int paperOneWrittenMarks = totalMarks - paperTwoMarks - mcqMarks;
			if (paperTwoMarks <= 0 || paperOneWrittenMarks <= 0) {
				throw new IllegalArgumentException("The paper split must leave positive "
						+ "written-response marks in both papers " + "after allocating MCQ marks to Paper 1.");
			}
		}
		}
	}

	private static void validatePercentage(int percentage, String description) {
		if (percentage < 0 || percentage > 100) {
			throw new IllegalArgumentException(description + " must be between 0 and 100.");
		}
	}

	private static void validateUnits(List<UnitAllocation> units) {
		if (units.isEmpty() || units.size() > 2) {
			throw new IllegalArgumentException("Select Unit 3, Unit 4 or both.");
		}
		Set<Integer> unitNumbers = new HashSet<>();
		Set<Long> unitIds = new HashSet<>();
		Set<Long> topicIds = new HashSet<>();
		int totalPercentage = 0;
		for (UnitAllocation unit : units) {
			if (!unitNumbers.add(unit.unitNumber()) || !unitIds.add(unit.unitId())) {
				throw new IllegalArgumentException("Duplicate Unit allocation.");
			}
			for (long topicId : unit.topicPercentages().keySet()) {
				if (!topicIds.add(topicId)) {
					throw new IllegalArgumentException("A Topic cannot belong to multiple " + "Unit allocations.");
				}
			}
			totalPercentage += unit.percentage();
		}
		if (totalPercentage != 100) {
			throw new IllegalArgumentException("Unit percentages must total 100.");
		}
	}

	/**
	 * Defines the sections included in a generated examination.
	 */
	public enum Composition {
		/** Multiple-choice Questions only. */
		MCQ_ONLY,
		/** Multiple-choice and Paper 1 written Questions. */
		MCQ_P1,
		/** Multiple-choice and written Questions on both papers. */
		MCQ_P1_P2
	}

	/**
	 * Defines the preferred distribution of Questions within each Topic.
	 */
	public enum SelectionStrategy {
		/** Prefer equal mark distribution across Subtopics. */
		SUBTOPIC_BALANCED,
		/** Prefer broad Descriptor coverage within Topics. */
		DESCRIPTOR_BALANCED,
		/** Apply no additional Subtopic or Descriptor balancing. */
		FULLY_RANDOM
	}

	/**
	 * Defines a Unit's share of examination marks and its internal Topic
	 * distribution.
	 *
	 * @param unitNumber       curriculum Unit number, either 3 or 4
	 * @param unitId           persistent curriculum Unit identifier
	 * @param percentage       percentage of total examination marks
	 * @param topicPercentages Topic identifiers and percentages of Unit marks
	 */
	public record UnitAllocation(int unitNumber, long unitId, int percentage, Map<Long, Integer> topicPercentages) {

		/**
		 * Creates a validated Unit allocation with an immutable Topic map.
		 *
		 * @param unitNumber       curriculum Unit number
		 * @param unitId           persistent Unit identifier
		 * @param percentage       percentage of examination marks
		 * @param topicPercentages Topic identifiers and relative percentages
		 * @throws NullPointerException     if the Topic map, a key or value is null
		 * @throws IllegalArgumentException if a Unit number, identifier or percentage
		 *                                  allocation is invalid
		 */
		public UnitAllocation {
			if (unitNumber != 3 && unitNumber != 4) {
				throw new IllegalArgumentException("Only Units 3 and 4 are supported.");
			}
			if (unitId <= 0) {
				throw new IllegalArgumentException("Unit identifier must be positive.");
			}
			if (percentage <= 0 || percentage > 100) {
				throw new IllegalArgumentException("A selected Unit must receive " + "between 1 and 100 percent.");
			}
			topicPercentages = Map.copyOf(Objects.requireNonNull(topicPercentages, "topicPercentages"));
			if (topicPercentages.isEmpty()) {
				throw new IllegalArgumentException("A Unit must contain Topic allocations.");
			}
			long totalPercentage = 0;
			for (var entry : topicPercentages.entrySet()) {
				if (entry.getKey() <= 0) {
					throw new IllegalArgumentException("Topic identifier must be positive.");
				}
				validatePercentage(entry.getValue(), "Topic percentage");
				totalPercentage += entry.getValue();
			}
			if (totalPercentage != 100) {
				throw new IllegalArgumentException("Topic percentages within a Unit " + "must total 100.");
			}
		}
	}
}
