package au.edu.eq.questionbank.service.revision;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import au.edu.eq.questionbank.model.CurriculumLevel;
import au.edu.eq.questionbank.model.CurriculumNode;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.Unit;

/**
 * Applies export-time Unit selection to an immutable revision corpus.
 */
public final class RevisionCorpusScope {

	/** Creates a stateless corpus-scope service. */
	public RevisionCorpusScope() {
	}

	/**
	 * Returns corpus Units containing at least one renderable placement.
	 *
	 * @param corpus corpus to inspect
	 * @return immutable Units in corpus order
	 */
	public List<Unit> findNonEmptyUnits(RevisionCorpus corpus) {
		if (corpus == null) {
			throw new NullPointerException("corpus");
		}
		List<Unit> units = new ArrayList<>();
		for (RevisionCorpusNode root : corpus.getRootNodes()) {
			if (root.getCurriculumNode().getLevel() != CurriculumLevel.UNIT
					|| !(root.getCurriculumNode() instanceof Unit unit)) {
				throw new IllegalStateException("Revision corpus root must be a Unit");
			}
			if (hasRenderablePlacement(root)) {
				units.add(unit);
			}
		}
		return List.copyOf(units);
	}

	/**
	 * Returns selectable curriculum branches containing renderable revision
	 * content.
	 * <p>
	 * Units, Topics and Subtopics are returned in hierarchy order, with parents
	 * preceding their children. Descriptors remain available for presentation
	 * grouping but are not independently selectable.
	 *
	 * @param corpus corpus to inspect
	 * @return immutable list of selectable curriculum nodes
	 * @throws NullPointerException if corpus is null
	 */
	public List<CurriculumNode> findSelectableNodes(RevisionCorpus corpus) {
		Objects.requireNonNull(corpus, "corpus");
		List<CurriculumNode> nodes = new ArrayList<>();
		for (RevisionCorpusNode root : corpus.getRootNodes()) {
			collectSelectableNodes(root, nodes);
		}
		return List.copyOf(nodes);
	}

	/**
	 * Restricts a revision corpus to selected Units, Topics and Subtopics.
	 * <p>
	 * Selecting a node includes its complete subtree. Ancestors of individually
	 * selected branches are retained to preserve curriculum organisation.
	 * Overlapping selections do not duplicate placements.
	 *
	 * @param corpus          source revision corpus
	 * @param selectedNodeIds identifiers of selected curriculum branches
	 * @return immutable scoped corpus with recalculated statistics
	 * @throws NullPointerException     if either argument or a selected identifier
	 *                                  is null
	 * @throws IllegalArgumentException if the selection is empty or contains an
	 *                                  invalid, unknown or Descriptor identifier
	 */
	public RevisionCorpus selectCurriculumNodes(RevisionCorpus corpus, Set<Long> selectedNodeIds) {
		Objects.requireNonNull(corpus, "corpus");
		Objects.requireNonNull(selectedNodeIds, "selectedNodeIds");
		if (selectedNodeIds.isEmpty()) {
			throw new IllegalArgumentException("At least one curriculum branch must be selected");
		}
		Set<Long> requestedIds = Set.copyOf(selectedNodeIds);
		if (requestedIds.stream().anyMatch(id -> id < 1)) {
			throw new IllegalArgumentException("Selected curriculum node IDs must be positive");
		}
		Set<Long> foundIds = new HashSet<>();
		List<RevisionCorpusNode> selectedRoots = new ArrayList<>();
		for (RevisionCorpusNode root : corpus.getRootNodes()) {
			RevisionCorpusNode selected = retainSelectedBranches(root, requestedIds, foundIds);
			if (selected != null) {
				selectedRoots.add(selected);
			}
		}
		if (!foundIds.equals(requestedIds)) {
			Set<Long> invalidIds = new HashSet<>(requestedIds);
			invalidIds.removeAll(foundIds);
			throw new IllegalArgumentException("Invalid curriculum branch selection: " + invalidIds);
		}
		RevisionCorpusStatistics statistics = buildStatistics(selectedRoots, corpus.getStatistics());
		return new RevisionCorpus(corpus.getSubject(), corpus.getSyllabusVersion(), selectedRoots, statistics);
	}

	/**
	 * Restricts a corpus to the requested Units and recalculates its statistics,
	 * retaining the original annual reservation snapshot.
	 *
	 * @param corpus          source corpus
	 * @param selectedUnitIds identifiers of Units to retain
	 * @return immutable corpus containing the selected Unit roots
	 * @throws IllegalArgumentException if no Unit is selected or an identifier is
	 *                                  invalid or absent from the corpus
	 */
	public RevisionCorpus selectUnits(RevisionCorpus corpus, Set<Long> selectedUnitIds) {
		if (corpus == null) {
			throw new NullPointerException("corpus");
		}
		if (selectedUnitIds == null) {
			throw new NullPointerException("selectedUnitIds");
		}
		if (selectedUnitIds.isEmpty()) {
			throw new IllegalArgumentException("At least one Unit must be selected");
		}
		Set<Long> requestedIds = new HashSet<>();
		for (Long unitId : selectedUnitIds) {
			if (unitId == null) {
				throw new NullPointerException("selectedUnitIds contains null");
			}
			if (unitId.longValue() < 1) {
				throw new IllegalArgumentException("Selected Unit IDs must be positive");
			}
			requestedIds.add(unitId);
		}
		List<RevisionCorpusNode> selectedRoots = new ArrayList<>();
		Set<Long> foundIds = new HashSet<>();
		for (RevisionCorpusNode root : corpus.getRootNodes()) {
			long unitId = root.getCurriculumNode().getId();
			if (!requestedIds.contains(unitId)) {
				continue;
			}
			selectedRoots.add(root);
			foundIds.add(unitId);
		}
		if (!foundIds.equals(requestedIds)) {
			Set<Long> missingIds = new HashSet<>(requestedIds);
			missingIds.removeAll(foundIds);
			throw new IllegalArgumentException(
					"Selected Unit does not belong to this revision corpus: " + missingIds.iterator().next());
		}
		RevisionCorpusStatistics statistics = buildStatistics(selectedRoots, corpus.getStatistics());
		return new RevisionCorpus(corpus.getSubject(), corpus.getSyllabusVersion(), selectedRoots, statistics);
	}

	private void accumulateStatistics(RevisionCorpusNode node, StatisticsAccumulator accumulator) {
		for (RevisionQuestionPlacement placement : node.getQuestionPlacements()) {
			accumulator.applicablePlacements++;
			Question question = placement.getQuestion();
			long questionId = question.getId();
			if (!accumulator.uniqueQuestionIds.add(questionId)) {
				continue;
			}
			if (placement.isRenderable()) {
				accumulator.renderableQuestionIds.add(questionId);
			} else {
				accumulator.missingRegionQuestionIds.add(questionId);
			}
			if (question.hasAnswer()) {
				accumulator.questionIdsWithAnswers.add(questionId);
			} else {
				accumulator.questionIdsWithoutAnswers.add(questionId);
			}
			if (question.isSharedContextCaptureRequired()) {
				accumulator.sharedContextReviewQuestionIds.add(questionId);
			}
		}
		for (RevisionCorpusNode child : node.getChildren()) {
			accumulateStatistics(child, accumulator);
		}
	}

	private RevisionCorpusStatistics buildStatistics(List<RevisionCorpusNode> rootNodes,
			RevisionCorpusStatistics sourceStatistics) {
		StatisticsAccumulator accumulator = new StatisticsAccumulator();
		Map<Long, Set<Long>> mockReservationWithheldByNode = new HashMap<>();
		for (RevisionCorpusNode root : rootNodes) {
			accumulateStatistics(root, accumulator);
			collectWithheldReservations(root, sourceStatistics.mockReservationWithheldByNode(),
					mockReservationWithheldByNode);
		}
		return new RevisionCorpusStatistics(accumulator.applicablePlacements, accumulator.uniqueQuestionIds.size(),
				accumulator.renderableQuestionIds.size(), accumulator.missingRegionQuestionIds.size(),
				accumulator.questionIdsWithAnswers.size(), accumulator.questionIdsWithoutAnswers.size(),
				accumulator.sharedContextReviewQuestionIds.size(), sourceStatistics.mockReservationSnapshot(),
				mockReservationWithheldByNode);
	}

	private void collectSelectableNodes(RevisionCorpusNode node, List<CurriculumNode> target) {
		CurriculumNode curriculumNode = node.getCurriculumNode();
		if (curriculumNode.getLevel() == CurriculumLevel.DESCRIPTOR || !hasRenderablePlacement(node)) {
			return;
		}
		target.add(curriculumNode);
		for (RevisionCorpusNode child : node.getChildren()) {
			collectSelectableNodes(child, target);
		}
	}

	private void collectWithheldReservations(RevisionCorpusNode node, Map<Long, Set<Long>> source,
			Map<Long, Set<Long>> target) {
		long nodeId = node.getCurriculumNode().getId();
		Set<Long> withheld = source.get(nodeId);
		if (withheld != null) {
			target.put(nodeId, withheld);
		}
		for (RevisionCorpusNode child : node.getChildren()) {
			collectWithheldReservations(child, source, target);
		}
	}

	private boolean hasRenderablePlacement(RevisionCorpusNode node) {
		for (RevisionQuestionPlacement placement : node.getQuestionPlacements()) {
			if (placement.isRenderable()) {
				return true;
			}
		}
		for (RevisionCorpusNode child : node.getChildren()) {
			if (hasRenderablePlacement(child)) {
				return true;
			}
		}
		return false;
	}

	private RevisionCorpusNode retainSelectedBranches(RevisionCorpusNode node, Set<Long> requestedIds,
			Set<Long> foundIds) {
		CurriculumNode curriculumNode = node.getCurriculumNode();
		boolean selected = curriculumNode.getLevel() != CurriculumLevel.DESCRIPTOR
				&& requestedIds.contains(curriculumNode.getId());
		if (selected) {
			foundIds.add(curriculumNode.getId());
		}
		List<RevisionCorpusNode> selectedChildren = new ArrayList<>();
		for (RevisionCorpusNode child : node.getChildren()) {
			RevisionCorpusNode retained = retainSelectedBranches(child, requestedIds, foundIds);
			if (retained != null) {
				selectedChildren.add(retained);
			}
		}

		// A selected branch includes its original subtree. Traversing its children
		// first also validates any redundant descendant selections.
		if (selected) {
			return node;
		}
		if (selectedChildren.isEmpty()) {
			return null;
		}

		// Retain ancestors only to organise explicitly selected descendants.
		return new RevisionCorpusNode(curriculumNode, selectedChildren, List.of());
	}

	private static final class StatisticsAccumulator {

		private int applicablePlacements;
		private final Set<Long> uniqueQuestionIds = new HashSet<>();
		private final Set<Long> renderableQuestionIds = new HashSet<>();
		private final Set<Long> missingRegionQuestionIds = new HashSet<>();
		private final Set<Long> questionIdsWithAnswers = new HashSet<>();
		private final Set<Long> questionIdsWithoutAnswers = new HashSet<>();
		private final Set<Long> sharedContextReviewQuestionIds = new HashSet<>();
	}
}
