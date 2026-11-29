package au.edu.eq.questionbank.ui.model;

import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumMap;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.ui.model.ExamBuilderDraft.Section;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionPool.MarkAttribution;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionPool.WholeQuestionCandidate;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionRequest.SelectionStrategy;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionRequest.UnitAllocation;

/**
 * Immutable evaluation of one random examination candidate against its
 * requested marks and current-syllabus curriculum distribution.
 *
 * <p>
 * Mandatory failures are separate from optional Subtopic and Descriptor
 * balancing. All curriculum contributions are calculated using fractional
 * constituent marks. A failed bounded search is not proof of infeasibility.
 */
public final class RandomExamSelectionReport {

	private static final double EPSILON = 1.0e-9;
	private final boolean compliant;
	private final List<ConstraintFailure> failures;
	private final double mandatoryPenalty;
	private final double optionalPenalty;
	private final Map<Section, Comparison> sections;
	private final Comparison total;
	private final List<UnitDistribution> units;

	private RandomExamSelectionReport(Comparison total, Map<Section, Comparison> sections, List<UnitDistribution> units,
			List<ConstraintFailure> failures, double mandatoryPenalty, double optionalPenalty) {
		this.total = Objects.requireNonNull(total, "total");
		this.sections = Collections.unmodifiableMap(new EnumMap<>(sections));
		this.units = List.copyOf(units);
		this.failures = List.copyOf(failures);
		this.compliant = this.failures.isEmpty();
		this.mandatoryPenalty = mandatoryPenalty;
		this.optionalPenalty = optionalPenalty;
	}

	/**
	 * Evaluates an examination candidate using authoritative mark attributions and
	 * the available eligible curriculum pool.
	 *
	 * <p>
	 * Available candidates are used only to establish optional balancing
	 * opportunities. They are not added to the candidate examination.
	 *
	 * @param request      validated examination configuration
	 * @param selections   whole Questions assigned to examination sections
	 * @param eligiblePool eligible Questions defining balancing opportunities
	 * @return immutable compliance and distribution report
	 * @throws NullPointerException     if an argument or element is null
	 * @throws IllegalArgumentException if selected Questions are duplicated or
	 *                                  assigned to incompatible response-type
	 *                                  sections
	 */
	public static RandomExamSelectionReport evaluate(RandomExamSelectionRequest request,
			Map<Section, List<WholeQuestionCandidate>> selections, List<WholeQuestionCandidate> eligiblePool) {
		Objects.requireNonNull(request, "request");
		Objects.requireNonNull(selections, "selections");
		List<WholeQuestionCandidate> available = List.copyOf(eligiblePool);
		Map<Section, Integer> achievedSections = new EnumMap<>(Section.class);
		Map<Long, Double> unitMarks = new HashMap<>();
		Map<Long, Double> topicMarks = new HashMap<>();
		Map<Long, Map<Long, Double>> subtopicMarks = new HashMap<>();
		Map<Long, Set<Long>> coveredDescriptors = new HashMap<>();
		Set<Long> selectedQuestionIds = new HashSet<>();
		for (Section section : Section.values()) {
			int sectionMarks = 0;
			List<WholeQuestionCandidate> candidates = List.copyOf(selections.getOrDefault(section, List.of()));
			for (WholeQuestionCandidate candidate : candidates) {
				if (candidate.responseType() != section.responseType()) {
					throw new IllegalArgumentException("Candidate response type does not match section.");
				}
				for (Question question : candidate.questions()) {
					if (!selectedQuestionIds.add(question.getId())) {
						throw new IllegalArgumentException("Question selected more than once: " + question.getId());
					}
				}
				sectionMarks = Math.addExact(sectionMarks, candidate.marks());
				for (MarkAttribution attribution : candidate.attribution()) {
					unitMarks.merge(attribution.unitId(), attribution.marks(), Double::sum);
					topicMarks.merge(attribution.topicId(), attribution.marks(), Double::sum);
					if (attribution.subtopicId() > 0) {
						subtopicMarks.computeIfAbsent(attribution.topicId(), _ -> new HashMap<>())
								.merge(attribution.subtopicId(), attribution.marks(), Double::sum);
					}
					if (attribution.descriptorId() > 0) {
						coveredDescriptors.computeIfAbsent(attribution.topicId(), _ -> new HashSet<>())
								.add(attribution.descriptorId());
					}
				}
			}
			achievedSections.put(section, sectionMarks);
		}
		Map<Long, Set<Long>> availableSubtopics = new HashMap<>();
		Map<Long, Set<Long>> availableDescriptors = new HashMap<>();
		for (WholeQuestionCandidate candidate : available) {
			for (MarkAttribution attribution : candidate.attribution()) {
				if (attribution.subtopicId() > 0) {
					availableSubtopics.computeIfAbsent(attribution.topicId(), _ -> new HashSet<>())
							.add(attribution.subtopicId());
				}
				if (attribution.descriptorId() > 0) {
					availableDescriptors.computeIfAbsent(attribution.topicId(), _ -> new HashSet<>())
							.add(attribution.descriptorId());
				}
			}
		}
		int achievedTotal = achievedSections.values().stream().mapToInt(Integer::intValue).sum();
		Comparison totalComparison = new Comparison(request.totalMarks(), achievedTotal, request.totalMarksTolerance(),
				true);
		Map<Section, Comparison> sectionComparisons = new EnumMap<>(Section.class);
		List<ConstraintFailure> failures = new ArrayList<>();
		double penalty = 0;
		if (achievedTotal == 0) {
			failures.add(new ConstraintFailure(FailureKind.EMPTY_EXAMINATION, "Examination", totalComparison));
		}
		for (Section section : Section.values()) {
			int target = request.targetMarks(section);
			int tolerance = section == Section.MULTIPLE_CHOICE || target == 0 ? 0 : request.totalMarksTolerance();
			Comparison comparison = new Comparison(target, achievedSections.get(section), tolerance, true);
			sectionComparisons.put(section, comparison);
			FailureKind kind = switch (section) {
			case MULTIPLE_CHOICE -> FailureKind.MCQ_MARKS;
			case PAPER_ONE_WRITTEN -> FailureKind.PAPER_ONE_MARKS;
			case PAPER_TWO_WRITTEN -> FailureKind.PAPER_TWO_MARKS;
			};
			addFailure(failures, kind, section.name(), comparison);
		}
		addFailure(failures, FailureKind.TOTAL_MARKS, "Examination", totalComparison);
		Comparison mcq = sectionComparisons.get(Section.MULTIPLE_CHOICE);
		Comparison paperOne = sectionComparisons.get(Section.PAPER_ONE_WRITTEN);
		Comparison paperTwo = sectionComparisons.get(Section.PAPER_TWO_WRITTEN);
		if (paperOne.requested() > 0 && paperOne.achieved() == 0) {
			failures.add(new ConstraintFailure(FailureKind.MISSING_PAPER_ONE, "Paper 1", paperOne));
		}
		if (paperTwo.requested() > 0 && paperTwo.achieved() == 0) {
			failures.add(new ConstraintFailure(FailureKind.MISSING_PAPER_TWO, "Paper 2", paperTwo));
		}

		// Match the existing engine's hard-constraint penalty
		// weights. Soft balancing is added separately.
		penalty += 25.0 * mcq.absoluteDeviation();
		penalty += 15.0 * totalComparison.excess();
		penalty += 8.0 * paperOne.excess();
		penalty += 8.0 * paperTwo.excess();
		penalty += 0.1 * totalComparison.absoluteDeviation();
		penalty += 0.05 * paperOne.absoluteDeviation();
		penalty += 0.05 * paperTwo.absoluteDeviation();
		if (paperOne.requested() > 0 && paperOne.achieved() == 0) {
			penalty += 25.0;
		}
		if (paperTwo.requested() > 0 && paperTwo.achieved() == 0) {
			penalty += 25.0;
		}
		Map<Long, UnitAllocation> requestedUnits = new HashMap<>();
		for (UnitAllocation unit : request.units()) {
			requestedUnits.put(unit.unitId(), unit);
		}

		// Out-of-scope mappings are hard failures, including
		// Topics explicitly assigned zero percentage.
		Set<String> excludedScopes = new LinkedHashSet<>();
		for (Long unitId : unitMarks.keySet()) {
			if (!requestedUnits.containsKey(unitId)) {
				excludedScopes.add("Unit " + unitId);
			}
		}
		for (UnitAllocation allocation : request.units()) {
			for (var topic : allocation.topicPercentages().entrySet()) {
				if (topic.getValue() == 0 && topicMarks.getOrDefault(topic.getKey(), 0.0) > EPSILON) {
					excludedScopes.add("Topic " + topic.getKey());
				}
			}
		}
		for (WholeQuestionCandidate candidate : selections.values().stream().flatMap(List::stream).toList()) {
			for (MarkAttribution attribution : candidate.attribution()) {
				UnitAllocation allocation = requestedUnits.get(attribution.unitId());
				if (allocation != null && !allocation.topicPercentages().containsKey(attribution.topicId())) {
					excludedScopes.add("Topic " + attribution.topicId());
				}
			}
		}
		for (String scope : excludedScopes) {
			failures.add(new ConstraintFailure(FailureKind.EXCLUDED_CURRICULUM, scope, new Comparison(0, 1, 0, true)));
			penalty += 100.0;
		}
		List<UnitDistribution> unitReports = new ArrayList<>();
		double optionalPenalty = 0;
		for (UnitAllocation allocation : request.units()) {
			double achievedUnit = unitMarks.getOrDefault(allocation.unitId(), 0.0);
			double requestedUnitMarks = (double) request.totalMarks() * allocation.percentage() / 100.0;
			double achievedUnitPercent = achievedTotal == 0 ? 0 : 100.0 * achievedUnit / achievedTotal;
			Comparison unitMarkComparison = new Comparison(requestedUnitMarks, achievedUnit, 0, false);
			Comparison unitPercentage = new Comparison(allocation.percentage(), achievedUnitPercent,
					request.unitTolerance(), true);
			addFailure(failures, FailureKind.UNIT_DISTRIBUTION, "Unit " + allocation.unitNumber(), unitPercentage);
			penalty += 4.0 * unitPercentage.excess() + 0.02 * unitPercentage.absoluteDeviation();
			List<TopicDistribution> topicReports = new ArrayList<>();
			double topicPenalty = 0;
			for (var entry : new TreeMap<>(allocation.topicPercentages()).entrySet()) {
				long topicId = entry.getKey();
				int requestedTopicPercent = entry.getValue();
				double achievedTopic = topicMarks.getOrDefault(topicId, 0.0);
				double requestedTopicMarks = requestedUnitMarks * requestedTopicPercent / 100.0;
				double achievedTopicPercent = achievedUnit <= EPSILON ? 0 : 100.0 * achievedTopic / achievedUnit;
				Comparison topicMarkComparison = new Comparison(requestedTopicMarks, achievedTopic, 0, false);
				Comparison topicPercentage = new Comparison(requestedTopicPercent, achievedTopicPercent,
						request.topicTolerance(), true);
				addFailure(failures, FailureKind.TOPIC_DISTRIBUTION, "Topic " + topicId, topicPercentage);
				topicPenalty += 3.0 * topicPercentage.excess() + 0.02 * topicPercentage.absoluteDeviation();
				Map<Long, Double> actualSubtopics = new TreeMap<>(subtopicMarks.getOrDefault(topicId, Map.of()));
				Set<Long> availableTopicSubtopics = availableSubtopics.getOrDefault(topicId, Set.of());
				for (long subtopicId : availableTopicSubtopics) {
					actualSubtopics.putIfAbsent(subtopicId, 0.0);
				}
				TopicDistribution distribution = new TopicDistribution(topicId, topicMarkComparison, topicPercentage,
						actualSubtopics, availableTopicSubtopics, coveredDescriptors.getOrDefault(topicId, Set.of()),
						availableDescriptors.getOrDefault(topicId, Set.of()));
				topicReports.add(distribution);
				if (request.strategy() == SelectionStrategy.SUBTOPIC_BALANCED) {
					optionalPenalty += distribution.subtopicImbalance();
				} else if (request.strategy() == SelectionStrategy.DESCRIPTOR_BALANCED) {
					optionalPenalty += 10.0 * (1.0 - distribution.descriptorCoverage());
				}
			}
			penalty += topicPenalty / allocation.topicPercentages().size();
			unitReports.add(new UnitDistribution(allocation.unitNumber(), allocation.unitId(), unitMarkComparison,
					unitPercentage, topicReports));
		}
		return new RandomExamSelectionReport(totalComparison, sectionComparisons, unitReports, failures, penalty,
				optionalPenalty);
	}

	private static void addFailure(List<ConstraintFailure> failures, FailureKind kind, String scope,
			Comparison comparison) {
		if (!comparison.withinTolerance()) {
			failures.add(new ConstraintFailure(kind, scope, comparison));
		}
	}

	/**
	 * Whether every mandatory examination constraint is satisfied.
	 *
	 * @return true when there are no mandatory failures
	 */
	public boolean compliant() {
		return compliant;
	}

	/**
	 * Returns the individual mandatory constraint failures.
	 *
	 * @return immutable failure list; empty for a compliant candidate
	 */
	public List<ConstraintFailure> failures() {
		return failures;
	}

	/**
	 * Returns the hard-constraint search penalty.
	 *
	 * @return non-negative penalty excluding optional balancing
	 */
	public double mandatoryPenalty() {
		return mandatoryPenalty;
	}

	/**
	 * Returns the optional balancing penalty for the chosen strategy.
	 *
	 * <p>
	 * Zero is optimal. This value never changes mandatory compliance.
	 *
	 * @return non-negative optional balancing penalty
	 */
	public double optionalPenalty() {
		return optionalPenalty;
	}

	/**
	 * Returns requested and achieved marks for all examination sections.
	 *
	 * @return immutable section comparison map
	 */
	public Map<Section, Comparison> sections() {
		return sections;
	}

	/**
	 * Returns a summary suitable for a generation-results view.
	 *
	 * <p>
	 * A failed result describes only the candidate examined, not proof that every
	 * possible examination is infeasible.
	 *
	 * @return compliance or best-effort message
	 */
	public String summary() {
		if (compliant) {
			return "All mandatory examination constraints are satisfied.";
		}
		return "No compliant candidate was reported. " + "The candidate has " + failures.size()
				+ " mandatory constraint failure(s). " + "This does not establish mathematical infeasibility.";
	}

	/**
	 * Returns the total examination mark comparison.
	 *
	 * @return requested and achieved total marks
	 */
	public Comparison total() {
		return total;
	}

	/**
	 * Returns each selected Unit and its dynamic Topic distributions.
	 *
	 * @return immutable Unit report list
	 */
	public List<UnitDistribution> units() {
		return units;
	}

	/**
	 * A signed requested-versus-achieved metric.
	 *
	 * <p>
	 * For information-only mark comparisons, mandatory is false and the tolerance
	 * is not an enforced constraint. Percentage tolerances are in percentage
	 * points, not relative percentages.
	 *
	 * @param requested requested value
	 * @param achieved  achieved value
	 * @param tolerance inclusive permitted absolute deviation
	 * @param mandatory whether the tolerance is enforced
	 */
	public record Comparison(double requested, double achieved, double tolerance, boolean mandatory) {

		/**
		 * Validates a comparison.
		 *
		 * @param requested requested non-negative finite value
		 * @param achieved  achieved non-negative finite value
		 * @param tolerance non-negative finite tolerance
		 * @param mandatory whether this is mandatory
		 * @throws IllegalArgumentException if a value is invalid
		 */
		public Comparison {
			if (!Double.isFinite(requested) || !Double.isFinite(achieved) || !Double.isFinite(tolerance)
					|| requested < 0 || achieved < 0 || tolerance < 0) {
				throw new IllegalArgumentException("Invalid distribution comparison.");
			}
		}

		/**
		 * Returns the absolute difference between achieved and requested.
		 *
		 * @return unsigned deviation
		 */
		public double absoluteDeviation() {
			return Math.abs(deviation());
		}

		/**
		 * Returns the signed deviation, achieved minus requested.
		 *
		 * @return signed deviation
		 */
		public double deviation() {
			return achieved - requested;
		}

		/**
		 * Returns the amount outside the enforced tolerance.
		 *
		 * @return excess deviation, or zero when not mandatory
		 */
		public double excess() {
			if (!mandatory) {
				return 0;
			}
			return Math.max(0, absoluteDeviation() - tolerance);
		}

		/**
		 * Tests the enforced tolerance inclusively.
		 *
		 * @return true if compliant or informational only
		 */
		public boolean withinTolerance() {
			return !mandatory || absoluteDeviation() <= tolerance + EPSILON;
		}
	}

	/**
	 * Describes one mandatory constraint failure.
	 *
	 * @param kind       constraint category
	 * @param scope      examination section or curriculum identifier
	 * @param comparison requested and achieved metric
	 */
	public record ConstraintFailure(FailureKind kind, String scope, Comparison comparison) {

		/**
		 * Validates a constraint failure.
		 *
		 * @param kind       constraint category
		 * @param scope      human-readable scope
		 * @param comparison violated metric
		 * @throws NullPointerException if an argument is null
		 */
		public ConstraintFailure {
			Objects.requireNonNull(kind, "kind");
			Objects.requireNonNull(scope, "scope");
			Objects.requireNonNull(comparison, "comparison");
		}
	}

	/**
	 * Categories of mandatory examination constraint failure.
	 */
	public enum FailureKind {
		/** No marks were selected. */
		EMPTY_EXAMINATION,
		/** A selected curriculum placement is excluded. */
		EXCLUDED_CURRICULUM,
		/** Required Paper 1 has no Questions. */
		MISSING_PAPER_ONE,
		/** Required Paper 2 has no Questions. */
		MISSING_PAPER_TWO,
		/** Exact MCQ marks were not achieved. */
		MCQ_MARKS,
		/** Paper 1 marks exceed the allowed deviation. */
		PAPER_ONE_MARKS,
		/** Paper 2 marks exceed the allowed deviation. */
		PAPER_TWO_MARKS,
		/** Topic mark percentage exceeds its tolerance. */
		TOPIC_DISTRIBUTION,
		/** Total examination marks exceed their tolerance. */
		TOTAL_MARKS,
		/** Unit mark percentage exceeds its tolerance. */
		UNIT_DISTRIBUTION
	}

	/**
	 * Detailed curriculum distribution for a Topic.
	 *
	 * @param topicId              persistent Topic identifier
	 * @param marks                requested and achieved Topic marks
	 * @param percentage           requested and achieved share of its Unit
	 * @param subtopicMarks        achieved marks by Subtopic identifier
	 * @param availableSubtopics   Subtopics represented in the eligible pool
	 * @param coveredDescriptors   selected distinct Descriptor identifiers
	 * @param availableDescriptors eligible distinct Descriptor identifiers
	 */
	public record TopicDistribution(long topicId, Comparison marks, Comparison percentage,
			Map<Long, Double> subtopicMarks, Set<Long> availableSubtopics, Set<Long> coveredDescriptors,
			Set<Long> availableDescriptors) {

		/**
		 * Creates an immutable Topic distribution.
		 *
		 * @param topicId              Topic identifier
		 * @param marks                absolute mark comparison
		 * @param percentage           percentage comparison
		 * @param subtopicMarks        achieved Subtopic mark totals
		 * @param availableSubtopics   eligible Subtopic identifiers
		 * @param coveredDescriptors   selected Descriptor identifiers
		 * @param availableDescriptors eligible Descriptor identifiers
		 * @throws NullPointerException     if an argument is null
		 * @throws IllegalArgumentException if the Topic identifier is invalid
		 */
		public TopicDistribution {
			if (topicId <= 0) {
				throw new IllegalArgumentException("Topic identifier must be positive.");
			}
			Objects.requireNonNull(marks, "marks");
			Objects.requireNonNull(percentage, "percentage");
			subtopicMarks = Map.copyOf(subtopicMarks);
			availableSubtopics = Set.copyOf(availableSubtopics);
			coveredDescriptors = Set.copyOf(coveredDescriptors);
			availableDescriptors = Set.copyOf(availableDescriptors);
		}

		/**
		 * Returns the proportion of eligible Descriptors covered.
		 *
		 * <p>
		 * If no Descriptors are available, coverage is considered complete because no
		 * additional coverage can be achieved.
		 *
		 * @return coverage between zero and one
		 */
		public double descriptorCoverage() {
			if (availableDescriptors.isEmpty()) {
				return 1.0;
			}
			long covered = coveredDescriptors.stream().filter(availableDescriptors::contains).count();
			return (double) covered / availableDescriptors.size();
		}

		/**
		 * Returns the optional deviation from equal Subtopic marks.
		 *
		 * <p>
		 * A Topic with available Subtopics but no selected marks receives the maximum
		 * imbalance penalty. Marks without a Subtopic attribution also contribute to
		 * the imbalance.
		 *
		 * @return imbalance penalty between zero and ten
		 */
		public double subtopicImbalance() {
			if (availableSubtopics.isEmpty()) {
				return 0.0;
			}
			if (marks.achieved() <= EPSILON) {
				return 10.0;
			}
			double targetShare = 1.0 / availableSubtopics.size();
			double deviation = 0.0;
			double classifiedMarks = 0.0;
			for (long subtopicId : availableSubtopics) {
				double actualMarks = subtopicMarks.getOrDefault(subtopicId, 0.0);
				classifiedMarks += actualMarks;
				double actualShare = actualMarks / marks.achieved();
				deviation += Math.abs(actualShare - targetShare);
			}

			// Include Topic marks that cannot be attributed to an
			// available Subtopic in the optional balancing penalty.
			double unattributedShare = Math.max(0.0, (marks.achieved() - classifiedMarks) / marks.achieved());
			return 10.0 * Math.min(1.0, (deviation + unattributedShare) / 2.0);
		}
	}

	/**
	 * Detailed distribution for a selected Unit.
	 *
	 * @param unitNumber curriculum Unit number, 3 or 4
	 * @param unitId     persistent Unit identifier
	 * @param marks      requested and achieved Unit marks
	 * @param percentage requested and achieved share of examination
	 * @param topics     all configured Topics, including zero-weight Topics
	 */
	public record UnitDistribution(int unitNumber, long unitId, Comparison marks, Comparison percentage,
			List<TopicDistribution> topics) {

		/**
		 * Creates an immutable Unit distribution.
		 *
		 * @param unitNumber Unit number
		 * @param unitId     persistent Unit identifier
		 * @param marks      absolute mark comparison
		 * @param percentage percentage comparison
		 * @param topics     dynamic Topic distributions
		 * @throws NullPointerException     if an argument is null
		 * @throws IllegalArgumentException if Unit identity is invalid
		 */
		public UnitDistribution {
			if ((unitNumber != 3 && unitNumber != 4) || unitId <= 0) {
				throw new IllegalArgumentException("Invalid Unit identifier.");
			}
			Objects.requireNonNull(marks, "marks");
			Objects.requireNonNull(percentage, "percentage");
			topics = List.copyOf(topics);
		}
	}
}
