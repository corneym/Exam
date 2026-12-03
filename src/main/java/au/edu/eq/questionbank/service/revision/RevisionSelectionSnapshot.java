package au.edu.eq.questionbank.service.revision;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

import au.edu.eq.questionbank.model.CurriculumNode;
import au.edu.eq.questionbank.model.Subject;

/**
 * Lightweight eligibility snapshot for one revision export selector.
 * <p>
 * Retains selectable curriculum nodes and their Descriptor grouping
 * capabilities without retaining the Question corpus or captured images.
 * Selection changes therefore require no repository access.
 * <p>
 * This snapshot is advisory only. Actual export generation must construct a
 * fresh authoritative corpus and perform its normal publication checks.
 */
public final class RevisionSelectionSnapshot {

	private final Map<Long, Boolean> descriptorCoverage;
	private final List<CurriculumNode> selectableNodes;
	private final Subject subject;

	/**
	 * Creates an eligibility snapshot from a freshly constructed revision corpus.
	 *
	 * @param corpus authoritative revision corpus at dialog preparation time
	 * @throws NullPointerException if corpus is null
	 */
	public RevisionSelectionSnapshot(RevisionCorpus corpus) {
		Objects.requireNonNull(corpus, "corpus");
		subject = corpus.getSubject();
		selectableNodes = new RevisionCorpusScope().findSelectableNodes(corpus);
		Set<Long> selectableIds = new HashSet<>();
		for (CurriculumNode node : selectableNodes) {
			selectableIds.add(node.getId());
		}
		Map<Long, Boolean> coverage = new HashMap<>();
		RevisionPresentationPlanner planner = new RevisionPresentationPlanner();
		for (RevisionCorpusNode root : corpus.getRootNodes()) {
			collectCoverage(root, selectableIds, coverage, planner);
		}
		descriptorCoverage = Map.copyOf(coverage);
	}

	/**
	 * Returns eligible curriculum branches in parent-first display order.
	 *
	 * @return immutable selectable Unit, Topic and Subtopic nodes
	 */
	public List<CurriculumNode> getSelectableNodes() {
		return selectableNodes;
	}

	/**
	 * Returns the Subject represented by the snapshot.
	 *
	 * @return fixed Subject
	 */
	public Subject getSubject() {
		return subject;
	}

	/**
	 * Determines whether Descriptor grouping is available for all selected
	 * curriculum branches.
	 *
	 * @param selectedNodeIds selected curriculum branch identifiers
	 * @return true when the selection is non-empty and every selected branch
	 *         supports Descriptor grouping
	 * @throws NullPointerException     if the selection or an identifier is null
	 * @throws IllegalArgumentException if an identifier is not selectable
	 */
	public boolean isDescriptorGroupingAvailable(Set<Long> selectedNodeIds) {
		Set<Long> selection = Set.copyOf(selectedNodeIds);
		if (selection.isEmpty()) {
			return false;
		}
		boolean available = true;
		for (Long id : selection) {
			Boolean covered = descriptorCoverage.get(id);
			if (covered == null) {
				throw new IllegalArgumentException("Curriculum branch is not selectable: " + id);
			}
			available &= covered;
		}
		return available;
	}

	private void collectCoverage(RevisionCorpusNode node, Set<Long> selectableIds, Map<Long, Boolean> coverage,
			RevisionPresentationPlanner planner) {
		long id = node.getCurriculumNode().getId();
		if (!selectableIds.contains(id)) {
			return;
		}

		// Evaluate each selectable branch once using the same eligibility
		// rule as actual revision presentation planning.
		coverage.put(id, planner.hasCompleteDescriptorCoverage(node));
		for (RevisionCorpusNode child : node.getChildren()) {
			collectCoverage(child, selectableIds, coverage, planner);
		}
	}
}
