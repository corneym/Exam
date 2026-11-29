package au.edu.eq.questionbank.ui.model;

import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;

import au.edu.eq.questionbank.ui.model.RandomExamSelectionPool.MarkAttribution;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionPool.WholeQuestionCandidate;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionRequest.SelectionStrategy;

/**
 * Evaluates optional lower-level curriculum distribution preferences for random
 * examination selection.
 *
 * <p>
 * Subtopic balancing prefers equal mark allocation across available Subtopics
 * within each Topic. Descriptor balancing prefers coverage of distinct
 * available Descriptors.
 *
 * <p>
 * These preferences do not determine examination compliance.
 */
final class RandomExamSelectionBalance {

	private static final double EPSILON = 1.0e-9;
	private final Map<Long, Set<Long>> availableNodesByTopic;
	private final SelectionStrategy strategy;

	RandomExamSelectionBalance(SelectionStrategy strategy, List<WholeQuestionCandidate> pool) {
		this.strategy = Objects.requireNonNull(strategy, "strategy");
		Objects.requireNonNull(pool, "pool");
		Map<Long, Set<Long>> available = new TreeMap<>();
		if (strategy != SelectionStrategy.FULLY_RANDOM) {
			for (WholeQuestionCandidate candidate : pool) {
				for (MarkAttribution attribution : candidate.attribution()) {
					long nodeId = balancingNodeId(attribution);

					// A zero identifier represents an absent
					// optional curriculum classification level.
					if (nodeId == 0) {
						continue;
					}
					available.computeIfAbsent(attribution.topicId(), _ -> new TreeSet<>()).add(nodeId);
				}
			}
		}
		Map<Long, Set<Long>> snapshot = new TreeMap<>();
		for (var entry : available.entrySet()) {
			snapshot.put(entry.getKey(), Collections.unmodifiableSet(new TreeSet<>(entry.getValue())));
		}
		availableNodesByTopic = Collections.unmodifiableMap(snapshot);
	}

	private static double descriptorPenalty(Set<Long> availableNodes, Map<Long, Double> selectedNodes) {
		long coveredNodes = availableNodes.stream().filter(nodeId -> selectedNodes.getOrDefault(nodeId, 0.0) > EPSILON)
				.count();

		// Repeated assessment of a Descriptor does not increase
		// the coverage score once that Descriptor is represented.
		return 1.0 - (double) coveredNodes / availableNodes.size();
	}

	private static double subtopicPenalty(Set<Long> availableNodes, Map<Long, Double> selectedNodes,
			double topicMarks) {
		if (topicMarks <= EPSILON) {
			return 1.0;
		}
		double targetShare = 1.0 / availableNodes.size();
		double deviation = 0.0;
		double classifiedMarks = 0.0;
		for (long nodeId : availableNodes) {
			double marks = selectedNodes.getOrDefault(nodeId, 0.0);
			classifiedMarks += marks;
			double actualShare = marks / topicMarks;
			deviation += Math.abs(actualShare - targetShare);
		}

		// Marks without a Subtopic classification cannot
		// contribute to equal Subtopic coverage.
		double unattributedShare = Math.max(0.0, (topicMarks - classifiedMarks) / topicMarks);

		// Normalise the total absolute distribution deviation
		// to a penalty between zero and one.
		return Math.min(1.0, (deviation + unattributedShare) / 2.0);
	}

	double penalty(List<WholeQuestionCandidate> pool, int[] assignments) {
		if (pool.size() != assignments.length) {
			throw new IllegalArgumentException("Candidate and assignment counts differ.");
		}
		if (strategy == SelectionStrategy.FULLY_RANDOM || availableNodesByTopic.isEmpty()) {
			return 0.0;
		}
		Map<Long, Map<Long, Double>> selectedNodesByTopic = new HashMap<>();
		Map<Long, Double> selectedTopicMarks = new HashMap<>();
		for (int index = 0; index < assignments.length; index++) {
			if (assignments[index] == 0) {
				continue;
			}
			for (MarkAttribution attribution : pool.get(index).attribution()) {
				selectedTopicMarks.merge(attribution.topicId(), attribution.marks(), Double::sum);
				long nodeId = balancingNodeId(attribution);
				if (nodeId == 0) {
					continue;
				}
				selectedNodesByTopic.computeIfAbsent(attribution.topicId(), _ -> new HashMap<>()).merge(nodeId,
						attribution.marks(), Double::sum);
			}
		}
		double totalPenalty = 0.0;
		for (var entry : availableNodesByTopic.entrySet()) {
			long topicId = entry.getKey();
			Set<Long> availableNodes = entry.getValue();
			Map<Long, Double> selectedNodes = selectedNodesByTopic.getOrDefault(topicId, Map.of());
			double topicMarks = selectedTopicMarks.getOrDefault(topicId, 0.0);
			totalPenalty += switch (strategy) {
			case SUBTOPIC_BALANCED -> subtopicPenalty(availableNodes, selectedNodes, topicMarks);
			case DESCRIPTOR_BALANCED -> descriptorPenalty(availableNodes, selectedNodes);
			case FULLY_RANDOM -> 0.0;
			};
		}

		// Give each Topic equal influence over the balancing
		// objective, regardless of its number of curriculum nodes.
		return totalPenalty / availableNodesByTopic.size();
	}

	private long balancingNodeId(MarkAttribution attribution) {
		return switch (strategy) {
		case SUBTOPIC_BALANCED -> attribution.subtopicId();
		case DESCRIPTOR_BALANCED -> attribution.descriptorId();
		case FULLY_RANDOM -> 0;
		};
	}
}
