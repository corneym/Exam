package au.edu.eq.questionbank.ui.model;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Random;
import java.util.Set;
import java.util.concurrent.CancellationException;

import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.QuestionResponseType;
import au.edu.eq.questionbank.ui.model.ExamBuilderDraft.Section;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionPool.MarkAttribution;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionPool.WholeQuestionCandidate;

/**
 * Performs bounded, reproducible random examination Question selection.
 *
 * <p>
 * The engine operates on an already validated pool of eligible whole Questions.
 * It does not access persistence, modify examination drafts or reserve
 * Questions.
 *
 * <p>
 * Failure to discover a compliant selection within the search budget does not
 * establish that the requested examination is impossible.
 */
public final class RandomExamSelectionEngine {

	/** Default number of independent search attempts. */
	public static final int DEFAULT_RESTARTS = 20;
	/** Default number of improvement iterations per search attempt. */
	public static final int DEFAULT_ITERATIONS = 2000;
	private static final double EPSILON = 1.0e-9;
	private static final int UNSELECTED = 0;
	private static final int MCQ = 1;
	private static final int PAPER_ONE = 2;
	private static final int PAPER_TWO = 3;

	private RandomExamSelectionEngine() {
	}

	/**
	 * Generates an examination using the default bounded search budget.
	 *
	 * @param request    validated examination configuration
	 * @param candidates eligible whole-Question candidates
	 * @return best selection discovered during the search
	 * @throws NullPointerException     if either argument is null
	 * @throws IllegalArgumentException if the candidate pool is invalid
	 * @throws CancellationException    if the search thread is interrupted
	 */
	public static SearchResult generate(RandomExamSelectionRequest request, List<WholeQuestionCandidate> candidates) {
		return generate(request, candidates, DEFAULT_RESTARTS, DEFAULT_ITERATIONS);
	}

	/**
	 * Generates an examination using an explicit search budget.
	 *
	 * <p>
	 * Fully random selection stops at the first compliant examination. Balanced
	 * selection continues searching to improve optional curriculum preferences
	 * without sacrificing mandatory examination compliance.
	 *
	 * @param request    validated examination configuration
	 * @param candidates eligible whole-Question candidates
	 * @param restarts   positive number of independent attempts
	 * @param iterations positive number of iterations per attempt
	 * @return best selection discovered during the search
	 * @throws NullPointerException     if a required argument is null
	 * @throws IllegalArgumentException if the search budget or candidate pool is
	 *                                  invalid
	 * @throws CancellationException    if the search thread is interrupted
	 */
	public static SearchResult generate(RandomExamSelectionRequest request, List<WholeQuestionCandidate> candidates,
			int restarts, int iterations) {
		Objects.requireNonNull(request, "request");
		if (restarts <= 0 || iterations <= 0) {
			throw new IllegalArgumentException("Search budget must be positive.");
		}
		checkCancelled();
		List<WholeQuestionCandidate> pool = preparePool(request, candidates);
		RandomExamSelectionBalance balance = new RandomExamSelectionBalance(request.strategy(), pool);
		Random random = new Random(request.randomSeed());
		int[] bestAssignments = new int[pool.size()];
		Score bestScore = evaluate(request, pool, bestAssignments, balance);
		if (pool.isEmpty()) {
			return createResult(pool, bestAssignments, bestScore, 0);
		}
		long evaluatedCandidates = 0;
		for (int restart = 0; restart < restarts; restart++) {
			checkCancelled();
			int[] assignments = initialise(request, pool, random);
			Score currentScore = evaluate(request, pool, assignments, balance);
			evaluatedCandidates++;
			if (isBetter(currentScore, bestScore)) {
				bestAssignments = assignments.clone();
				bestScore = currentScore;
			}
			if (shouldStop(request, bestScore)) {
				break;
			}
			for (int iteration = 0; iteration < iterations; iteration++) {
				checkCancelled();
				int[] proposed = assignments.clone();
				mutate(request, pool, proposed, random);
				Score proposedScore = evaluate(request, pool, proposed, balance);
				evaluatedCandidates++;
				if (isBetter(proposedScore, bestScore)) {
					bestAssignments = proposed.clone();
					bestScore = proposedScore;
				}
				if (shouldStop(request, bestScore)) {
					break;
				}

				// Retain improvements, but occasionally accept a
				// worse intermediate selection to escape local minima.
				double progress = (double) iteration / iterations;
				double temperature = Math.max(0.01, 4.0 * (1.0 - progress));
				double deterioration = proposedScore.penalty() - currentScore.penalty();
				boolean accept = isBetter(proposedScore, currentScore) || deterioration <= 0
						|| random.nextDouble() < Math.exp(-deterioration / temperature);
				if (accept) {
					assignments = proposed;
					currentScore = proposedScore;
				}
			}
			if (shouldStop(request, bestScore)) {
				break;
			}
		}
		return createResult(pool, bestAssignments, bestScore, evaluatedCandidates);
	}

	private static void checkCancelled() {
		if (Thread.currentThread().isInterrupted()) {
			throw new CancellationException("Random examination selection cancelled.");
		}
	}

	private static SearchResult createResult(List<WholeQuestionCandidate> pool, int[] assignments, Score score,
			long evaluatedCandidates) {
		Map<Section, List<WholeQuestionCandidate>> sections = new EnumMap<>(Section.class);
		for (Section section : Section.values()) {
			sections.put(section, new ArrayList<>());
		}
		for (int index = 0; index < assignments.length; index++) {
			Section section = sectionFor(assignments[index]);
			if (section != null) {
				sections.get(section).add(pool.get(index));
			}
		}
		return new SearchResult(sections, score.compliant(), score.penalty(), evaluatedCandidates);
	}

	private static Score evaluate(RandomExamSelectionRequest request, List<WholeQuestionCandidate> pool,
			int[] assignments, RandomExamSelectionBalance balance) {
		int mcqMarks = 0;
		int paperOneMarks = 0;
		int paperTwoMarks = 0;
		Map<Long, Double> unitMarks = new HashMap<>();
		Map<Long, Double> topicMarks = new HashMap<>();
		for (int index = 0; index < assignments.length; index++) {
			int assignment = assignments[index];
			if (assignment == UNSELECTED) {
				continue;
			}
			WholeQuestionCandidate candidate = pool.get(index);
			switch (assignment) {
			case MCQ -> mcqMarks += candidate.marks();
			case PAPER_ONE -> paperOneMarks += candidate.marks();
			case PAPER_TWO -> paperTwoMarks += candidate.marks();
			default -> throw new IllegalStateException("Unknown section assignment.");
			}
			for (MarkAttribution attribution : candidate.attribution()) {
				unitMarks.merge(attribution.unitId(), attribution.marks(), Double::sum);
				topicMarks.merge(attribution.topicId(), attribution.marks(), Double::sum);
			}
		}
		int totalMarks = mcqMarks + paperOneMarks + paperTwoMarks;
		double mcqDeviation = Math.abs(mcqMarks - request.mcqMarks());
		double totalDeviation = Math.abs(totalMarks - request.totalMarks());
		double totalExcess = Math.max(0, totalDeviation - request.totalMarksTolerance());
		int paperOneTarget = request.targetMarks(Section.PAPER_ONE_WRITTEN);
		int paperTwoTarget = request.targetMarks(Section.PAPER_TWO_WRITTEN);
		double paperOneDeviation = Math.abs(paperOneMarks - paperOneTarget);
		double paperTwoDeviation = Math.abs(paperTwoMarks - paperTwoTarget);
		double paperOneExcess = Math.max(0, paperOneDeviation - request.totalMarksTolerance());
		double paperTwoExcess = Math.max(0, paperTwoDeviation - request.totalMarksTolerance());
		double missingSections = 0;
		if (paperOneTarget > 0 && paperOneMarks == 0) {
			missingSections++;
		}
		if (paperTwoTarget > 0 && paperTwoMarks == 0) {
			missingSections++;
		}
		boolean compliant = totalMarks > 0 && mcqDeviation == 0 && totalExcess == 0 && paperOneExcess == 0
				&& paperTwoExcess == 0 && missingSections == 0;

		// Retain the mandatory mark and distribution objective
		// established by the constrained selection algorithm.
		double constraintPenalty = 25.0 * mcqDeviation + 15.0 * totalExcess + 8.0 * paperOneExcess
				+ 8.0 * paperTwoExcess + 25.0 * missingSections + 0.1 * totalDeviation + 0.05 * paperOneDeviation
				+ 0.05 * paperTwoDeviation;
		for (RandomExamSelectionRequest.UnitAllocation allocation : request.units()) {
			double actualUnitMarks = unitMarks.getOrDefault(allocation.unitId(), 0.0);
			double actualUnitPercent = totalMarks == 0 ? 0.0 : 100.0 * actualUnitMarks / totalMarks;
			double unitDeviation = Math.abs(actualUnitPercent - allocation.percentage());
			double unitExcess = Math.max(0.0, unitDeviation - request.unitTolerance());
			if (unitExcess > EPSILON) {
				compliant = false;
			}
			constraintPenalty += 4.0 * unitExcess + 0.02 * unitDeviation;
			double totalTopicPenalty = 0;
			for (var topic : allocation.topicPercentages().entrySet()) {
				double actualTopicMarks = topicMarks.getOrDefault(topic.getKey(), 0.0);
				double actualTopicPercent = actualUnitMarks <= EPSILON ? 0.0
						: 100.0 * actualTopicMarks / actualUnitMarks;
				double topicDeviation = Math.abs(actualTopicPercent - topic.getValue());
				double topicExcess = Math.max(0.0, topicDeviation - request.topicTolerance());
				if (topicExcess > EPSILON) {
					compliant = false;
				}
				totalTopicPenalty += 3.0 * topicExcess + 0.02 * topicDeviation;
			}

			// Prevent a Unit with many Topics from dominating
			// the objective solely because of its Topic count.
			constraintPenalty += totalTopicPenalty / allocation.topicPercentages().size();
		}

		// Optional curriculum preferences influence the search
		// but must never change the compliance flag.
		double balancingPenalty = balance.penalty(pool, assignments);
		return new Score(compliant, constraintPenalty, balancingPenalty);
	}

	private static int[] initialise(RandomExamSelectionRequest request, List<WholeQuestionCandidate> pool,
			Random random) {
		int[] assignments = new int[pool.size()];
		List<Integer> order = new ArrayList<>();
		for (int index = 0; index < pool.size(); index++) {
			order.add(index);
		}
		Collections.shuffle(order, random);
		int mcqMarks = 0;
		int paperOneMarks = 0;
		int paperTwoMarks = 0;
		int paperOneTarget = request.targetMarks(Section.PAPER_ONE_WRITTEN);
		int paperTwoTarget = request.targetMarks(Section.PAPER_TWO_WRITTEN);
		for (int index : order) {
			checkCancelled();
			WholeQuestionCandidate candidate = pool.get(index);
			int marks = candidate.marks();
			if (candidate.responseType() == QuestionResponseType.MULTIPLE_CHOICE) {
				if (marks <= request.mcqMarks() - mcqMarks) {
					assignments[index] = MCQ;
					mcqMarks += marks;
				}
				continue;
			}
			int paperOneRemaining = paperOneTarget - paperOneMarks;
			int paperTwoRemaining = paperTwoTarget - paperTwoMarks;
			boolean fitsPaperOne = paperOneTarget > 0 && marks <= paperOneRemaining;
			boolean fitsPaperTwo = paperTwoTarget > 0 && marks <= paperTwoRemaining;
			if (!fitsPaperOne && !fitsPaperTwo) {
				continue;
			}

			// Prefer the section with the larger proportional
			// deficit rather than filling Paper 1 unconditionally.
			boolean choosePaperTwo = fitsPaperTwo && (!fitsPaperOne
					|| (double) paperTwoRemaining / paperTwoTarget > (double) paperOneRemaining / paperOneTarget);
			if (choosePaperTwo) {
				assignments[index] = PAPER_TWO;
				paperTwoMarks += marks;
			} else {
				assignments[index] = PAPER_ONE;
				paperOneMarks += marks;
			}
		}
		return assignments;
	}

	private static boolean isBetter(Score candidate, Score incumbent) {

		// Mandatory compliance always outranks optional balancing.
		if (candidate.compliant() != incumbent.compliant()) {
			return candidate.compliant();
		}
		if (candidate.compliant()) {

			// Once all mandatory tolerances are satisfied,
			// prefer the requested lower-level curriculum balance.
			double balanceDifference = candidate.balancingPenalty() - incumbent.balancingPenalty();
			if (Math.abs(balanceDifference) > EPSILON) {
				return balanceDifference < 0;
			}
		}

		// For non-compliant candidates, prioritise progress
		// towards satisfying the mandatory constraints.
		double constraintDifference = candidate.constraintPenalty() - incumbent.constraintPenalty();
		if (Math.abs(constraintDifference) > EPSILON) {
			return constraintDifference < 0;
		}
		return candidate.balancingPenalty() < incumbent.balancingPenalty() - EPSILON;
	}

	private static boolean isCompatible(RandomExamSelectionRequest request, WholeQuestionCandidate candidate,
			int assignment) {
		if (assignment == UNSELECTED) {
			return true;
		}
		Section section = sectionFor(assignment);
		return section != null && request.targetMarks(section) > 0
				&& candidate.responseType() == section.responseType();
	}

	private static void mutate(RandomExamSelectionRequest request, List<WholeQuestionCandidate> pool, int[] assignments,
			Random random) {
		int first = random.nextInt(assignments.length);
		if (assignments.length > 1 && random.nextBoolean()) {
			int second = random.nextInt(assignments.length);
			if (first == second) {
				return;
			}
			int firstAssignment = assignments[first];
			int secondAssignment = assignments[second];

			// Swapping assignments can replace one Question with
			// another or transfer two Questions between written papers.
			if (isCompatible(request, pool.get(first), secondAssignment)
					&& isCompatible(request, pool.get(second), firstAssignment)) {
				assignments[first] = secondAssignment;
				assignments[second] = firstAssignment;
			}
			return;
		}
		List<Integer> possibleAssignments = new ArrayList<>();
		for (int assignment = UNSELECTED; assignment <= PAPER_TWO; assignment++) {
			if (assignment != assignments[first] && isCompatible(request, pool.get(first), assignment)) {
				possibleAssignments.add(assignment);
			}
		}
		if (!possibleAssignments.isEmpty()) {
			assignments[first] = possibleAssignments.get(random.nextInt(possibleAssignments.size()));
		}
	}

	private static List<WholeQuestionCandidate> preparePool(RandomExamSelectionRequest request,
			List<WholeQuestionCandidate> candidates) {
		List<WholeQuestionCandidate> pool = new ArrayList<>(List.copyOf(candidates));
		Set<Long> questionIds = new HashSet<>();
		Map<Long, Set<Long>> allowedTopics = new HashMap<>();
		for (RandomExamSelectionRequest.UnitAllocation unit : request.units()) {
			Set<Long> topics = new HashSet<>();
			for (var topic : unit.topicPercentages().entrySet()) {
				if (topic.getValue() > 0) {
					topics.add(topic.getKey());
				}
			}
			allowedTopics.put(unit.unitId(), topics);
		}
		for (WholeQuestionCandidate candidate : pool) {
			for (Question question : candidate.questions()) {
				if (!questionIds.add(question.getId())) {
					throw new IllegalArgumentException(
							"Candidate pool contains a duplicate " + "Question: " + question.getId());
				}
			}
			for (MarkAttribution attribution : candidate.attribution()) {
				Set<Long> topics = allowedTopics.get(attribution.unitId());
				if (topics == null || !topics.contains(attribution.topicId())) {
					throw new IllegalArgumentException("Candidate belongs to an excluded " + "Unit or Topic.");
				}
			}
		}

		// Ignore candidates of an otherwise valid response type
		// when the requested composition excludes that response type.
		pool.removeIf(candidate -> candidate.responseType() == QuestionResponseType.WRITTEN_RESPONSE
				&& request.composition() == RandomExamSelectionRequest.Composition.MCQ_ONLY);

		// Normalise input ordering so repository encounter order
		// does not affect reproducibility.
		pool.sort(Comparator.comparingLong(WholeQuestionCandidate::representativeId));
		return List.copyOf(pool);
	}

	private static Section sectionFor(int assignment) {
		return switch (assignment) {
		case UNSELECTED -> null;
		case MCQ -> Section.MULTIPLE_CHOICE;
		case PAPER_ONE -> Section.PAPER_ONE_WRITTEN;
		case PAPER_TWO -> Section.PAPER_TWO_WRITTEN;
		default -> throw new IllegalArgumentException("Unknown section assignment.");
		};
	}

	private static boolean shouldStop(RandomExamSelectionRequest request, Score score) {
		if (!score.compliant()) {
			return false;
		}

		// Fully random selection retains first-compliant
		// termination rather than favouring a particular
		// lower-level curriculum distribution.
		if (request.strategy() == RandomExamSelectionRequest.SelectionStrategy.FULLY_RANDOM) {
			return true;
		}

		// A balanced examination is optimal when it has no
		// remaining lower-level distribution penalty.
		return score.balancingPenalty() <= EPSILON;
	}

	/**
	 * Represents the best examination discovered by a bounded search.
	 *
	 * <p>
	 * A non-compliant result indicates that the search did not discover a compliant
	 * examination. It is not proof of mathematical infeasibility.
	 *
	 * @param selections          immutable candidates grouped by examination
	 *                            section
	 * @param compliant           whether all evaluated constraints are satisfied
	 * @param penalty             non-negative search objective value
	 * @param evaluatedCandidates number of evaluated candidate examinations
	 */
	public record SearchResult(Map<Section, List<WholeQuestionCandidate>> selections, boolean compliant, double penalty,
			long evaluatedCandidates) {

		/**
		 * Creates an immutable search result.
		 *
		 * @param selections          candidates grouped by examination section
		 * @param compliant           whether the evaluated constraints are satisfied
		 * @param penalty             non-negative finite objective value
		 * @param evaluatedCandidates non-negative evaluation count
		 * @throws NullPointerException     if selections contains null
		 * @throws IllegalArgumentException if a candidate is duplicated, assigned to an
		 *                                  incompatible section or metadata is invalid
		 */
		public SearchResult {
			Objects.requireNonNull(selections, "selections");
			if (!Double.isFinite(penalty) || penalty < 0 || evaluatedCandidates < 0) {
				throw new IllegalArgumentException("Invalid search result metadata.");
			}
			Map<Section, List<WholeQuestionCandidate>> copy = new EnumMap<>(Section.class);
			Set<Long> selectedIds = new HashSet<>();
			for (Section section : Section.values()) {
				List<WholeQuestionCandidate> sectionCandidates = List
						.copyOf(selections.getOrDefault(section, List.of()));
				for (WholeQuestionCandidate candidate : sectionCandidates) {
					if (candidate.responseType() != section.responseType()) {
						throw new IllegalArgumentException("Candidate has incompatible response type.");
					}
					for (Question question : candidate.questions()) {
						if (!selectedIds.add(question.getId())) {
							throw new IllegalArgumentException("Question selected more than once.");
						}
					}
				}
				copy.put(section, sectionCandidates);
			}
			selections = Collections.unmodifiableMap(copy);
		}

		/**
		 * Returns the ordered candidates assigned to a section.
		 *
		 * @param section examination section
		 * @return immutable whole-Question candidates
		 * @throws NullPointerException if section is null
		 */
		public List<WholeQuestionCandidate> candidates(Section section) {
			return selections.get(Objects.requireNonNull(section, "section"));
		}

		/**
		 * Returns the selected constituent Questions in presentation order.
		 *
		 * @param section examination section
		 * @return immutable constituent Question list
		 * @throws NullPointerException if section is null
		 */
		public List<Question> questions(Section section) {
			return candidates(section).stream().flatMap(candidate -> candidate.questions().stream()).toList();
		}

		/**
		 * Returns the selected marks for one section.
		 *
		 * @param section examination section
		 * @return total marks
		 * @throws NullPointerException if section is null
		 */
		public int marks(Section section) {
			return candidates(section).stream().mapToInt(WholeQuestionCandidate::marks).sum();
		}

		/**
		 * Returns the complete examination mark total.
		 *
		 * @return selected marks across all sections
		 */
		public int totalMarks() {
			return Arrays.stream(Section.values()).mapToInt(this::marks).sum();
		}

		/**
		 * Returns the total number of selected top-level Questions.
		 *
		 * @return selected whole-Question count
		 */
		public int wholeQuestionCount() {
			return selections.values().stream().mapToInt(List::size).sum();
		}
	}

	private record Score(boolean compliant, double constraintPenalty, double balancingPenalty) {

		private double penalty() {

			// Weight lower-level preferences sufficiently to guide
			// random improvement without overwhelming constraints.
			return constraintPenalty + 10.0 * balancingPenalty;
		}
	}
}
