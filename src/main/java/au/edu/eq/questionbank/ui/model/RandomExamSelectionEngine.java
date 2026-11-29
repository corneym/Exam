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
	 * Generates an examination using an explicit bounded search budget.
	 *
	 * <p>
	 * Fully random selection stops at the first compliant candidate. Balanced
	 * strategies continue improving optional curriculum coverage until an ideal
	 * balance is found or the search budget is exhausted.
	 *
	 * @param request    validated examination configuration
	 * @param candidates eligible whole-Question candidates
	 * @param restarts   positive number of independent search attempts
	 * @param iterations positive improvement iterations per attempt
	 * @return best selection discovered by the bounded search
	 * @throws NullPointerException     if an argument is null
	 * @throws IllegalArgumentException if the budget or pool is invalid
	 * @throws CancellationException    if the search is interrupted
	 */
	public static SearchResult generate(RandomExamSelectionRequest request, List<WholeQuestionCandidate> candidates,
			int restarts, int iterations) {
		Objects.requireNonNull(request, "request");
		if (restarts <= 0 || iterations <= 0) {
			throw new IllegalArgumentException("Search budget must be positive.");
		}
		checkCancelled();
		List<WholeQuestionCandidate> pool = preparePool(request, candidates);
		Random random = new Random(request.randomSeed());
		int[] bestAssignments = new int[pool.size()];
		Score bestScore = evaluate(request, pool, bestAssignments);
		if (pool.isEmpty()) {
			return createResult(pool, bestAssignments, bestScore, 0);
		}
		long evaluatedCandidates = 0;
		for (int restart = 0; restart < restarts; restart++) {
			checkCancelled();
			int[] assignments = initialise(request, pool, random);
			Score currentScore = evaluate(request, pool, assignments);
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
				Score proposedScore = evaluate(request, pool, proposed);
				evaluatedCandidates++;
				if (isBetter(proposedScore, bestScore)) {
					bestAssignments = proposed.clone();
					bestScore = proposedScore;
				}
				if (shouldStop(request, bestScore)) {
					break;
				}

				// Simulated annealing permits occasional worsening
				// moves without weakening hard examination compliance.
				double progress = (double) iteration / iterations;
				double temperature = Math.max(0.01, 4.0 * (1.0 - progress));
				double deterioration = proposedScore.penalty() - currentScore.penalty();
				boolean accept = deterioration <= 0 || random.nextDouble() < Math.exp(-deterioration / temperature);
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
			int[] assignments) {
		Map<Section, List<WholeQuestionCandidate>> selections = new EnumMap<>(Section.class);
		for (Section section : Section.values()) {
			selections.put(section, new ArrayList<>());
		}
		for (int index = 0; index < assignments.length; index++) {
			int assignment = assignments[index];
			if (assignment == UNSELECTED) {
				continue;
			}
			Section section = sectionFor(assignment);
			selections.get(section).add(pool.get(index));
		}

		// Use the reporting model as the single authority for
		// mandatory compliance while retaining separate scoring objectives.
		RandomExamSelectionReport report = RandomExamSelectionReport.evaluate(request, selections, pool);
		return new Score(report.compliant(), report.mandatoryPenalty(), report.optionalPenalty());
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

		// Fully random selection accepts the first compliant
		// candidate. Balanced selection pursues its soft goal.
		return request.strategy() == RandomExamSelectionRequest.SelectionStrategy.FULLY_RANDOM || score.idealBalance();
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

		double idealBalanceThreshold() {
			return EPSILON;
		}

		boolean idealBalance() {
			return balancingPenalty <= idealBalanceThreshold();
		}

		double penalty() {
			return constraintPenalty + balancingPenalty;
		}
	}
}
