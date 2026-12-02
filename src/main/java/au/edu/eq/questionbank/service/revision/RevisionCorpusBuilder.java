package au.edu.eq.questionbank.service.revision;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Function;

import au.edu.eq.questionbank.model.CurriculumLevel;
import au.edu.eq.questionbank.model.CurriculumNode;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.model.SyllabusVersion;
import au.edu.eq.questionbank.repository.assessment.QuestionOutputApplicabilityRepository;
import au.edu.eq.questionbank.repository.assessment.SqliteQuestionOutputApplicabilityRepository;
import au.edu.eq.questionbank.repository.curriculum.CurriculumRepository;
import au.edu.eq.questionbank.service.retrieval.QuestionRetrievalResult;
import au.edu.eq.questionbank.service.retrieval.QuestionRetrievalService;
import au.edu.eq.questionbank.service.workpackage.ContributorCorpusScope;

/**
 * Builds a transient revision corpus from the current curriculum and the
 * existing curriculum-aware question retrieval service.
 */
public final class RevisionCorpusBuilder {

	// Workflow configuration and collaborators.
	private final CurriculumRepository curriculumRepository;
	private final QuestionOutputApplicabilityRepository outputApplicabilityRepository;
	private final QuestionRetrievalService questionRetrievalService;
	private final Function<Subject, ContributorCorpusScope> scopeResolver;

	/**
	 * Creates a builder combining current curriculum structure, derived Question
	 * applicability and explicit per-Question output exclusions. SQLite
	 * applicability supplies fresh operational authority. Other repositories
	 * require the explicit resolver overload; this constructor otherwise fails
	 * closed when building or checking output.
	 *
	 * @param curriculumRepository          subject and curriculum hierarchy lookup
	 * @param questionRetrievalService      current-curriculum Question retrieval
	 * @param outputApplicabilityRepository persisted per-Question output exclusions
	 * @throws NullPointerException if any dependency is {@code null}
	 */
	public RevisionCorpusBuilder(CurriculumRepository curriculumRepository,
			QuestionRetrievalService questionRetrievalService,
			QuestionOutputApplicabilityRepository outputApplicabilityRepository) {
		this(curriculumRepository, questionRetrievalService, outputApplicabilityRepository, subject -> {
			if (outputApplicabilityRepository instanceof SqliteQuestionOutputApplicabilityRepository sqlite) {
				return sqlite.resolveCorpusScope(subject);
			}
			throw new IllegalStateException("Revision output requires an authority resolver.");
		});
	}

	/**
	 * Creates a builder with explicit fresh operational authority resolution.
	 *
	 * @param curriculumRepository          curriculum hierarchy lookup
	 * @param questionRetrievalService      current-curriculum Question retrieval
	 * @param outputApplicabilityRepository per-Question output exclusions
	 * @param scopeResolver                 fresh authoritative scope lookup; never
	 *                                      a retained snapshot
	 * @throws NullPointerException if a dependency is null
	 */
	public RevisionCorpusBuilder(CurriculumRepository curriculumRepository,
			QuestionRetrievalService questionRetrievalService,
			QuestionOutputApplicabilityRepository outputApplicabilityRepository,
			Function<Subject, ContributorCorpusScope> scopeResolver) {
		if (curriculumRepository == null) {
			throw new NullPointerException("curriculumRepository");
		}
		if (questionRetrievalService == null) {
			throw new NullPointerException("questionRetrievalService");
		}
		if (outputApplicabilityRepository == null) {
			throw new NullPointerException("outputApplicabilityRepository");
		}
		this.curriculumRepository = curriculumRepository;
		this.questionRetrievalService = questionRetrievalService;
		this.outputApplicabilityRepository = outputApplicabilityRepository;
		this.scopeResolver = Objects.requireNonNull(scopeResolver, "scopeResolver");
	}

	/**
	 * Builds an ordered revision corpus beneath the subject's current syllabus.
	 * Current annual mock examination reservations are applied before placement
	 * numbering and statistics are calculated.
	 *
	 * @param subject subject to assemble for revision
	 * @return curriculum hierarchy with eligible Question placements and statistics
	 * @throws IllegalStateException if output authority or reservation eligibility
	 *                               cannot be established
	 */
	public RevisionCorpus build(Subject subject) {
		if (subject == null) {
			throw new NullPointerException("subject");
		}
		ContributorCorpusScope scope = requireOutputScope(subject);
		Set<Long> mockReservationSnapshot = loadMockReservationQuestionIds(subject);
		SyllabusVersion currentVersion = findCurrentVersion(subject);
		Map<Long, MutableCorpusNode> nodesById = new LinkedHashMap<Long, MutableCorpusNode>();
		Set<Long> visitedNodeIds = new HashSet<Long>();
		List<CurriculumNode> roots = orderedNodes(requireNodes(curriculumRepository.findRootNodes(currentVersion),
				"Curriculum repository returned null root nodes"));
		List<MutableCorpusNode> mutableRoots = new ArrayList<MutableCorpusNode>();
		for (CurriculumNode root : roots) {
			if (root.getLevel() != CurriculumLevel.UNIT) {
				throw new IllegalStateException("Current syllabus root nodes must be UNIT nodes");
			}
			if (root.getParent() != null) {
				throw new IllegalStateException("Current syllabus root UNIT must not have a parent");
			}
			mutableRoots.add(buildHierarchy(root, currentVersion, nodesById, visitedNodeIds));
		}

		// Apply all output eligibility rules before freezing the curriculum tree.
		Map<Long, Set<Long>> mockReservationWithheldByUnit = placeQuestions(subject, currentVersion, nodesById, scope,
				mockReservationSnapshot);
		List<RevisionCorpusNode> rootNodes = new ArrayList<RevisionCorpusNode>();

		// Share one sequence across Units so numbering follows traversal order.
		RevisionNumberSequence revisionNumbers = new RevisionNumberSequence();
		for (MutableCorpusNode mutableRoot : mutableRoots) {
			rootNodes.add(freeze(mutableRoot, revisionNumbers));
		}
		RevisionCorpusStatistics statistics = buildStatistics(mutableRoots, mockReservationSnapshot,
				mockReservationWithheldByUnit);
		return new RevisionCorpus(subject, currentVersion, rootNodes, statistics);
	}

	/**
	 * Checks fresh authority at eligibility, execution and publication boundaries.
	 *
	 * @param subject requested Subject
	 * @return fresh permitted scope
	 * @throws IllegalStateException if output authority is missing or prohibited
	 */
	public ContributorCorpusScope requireOutputScope(Subject subject) {
		ContributorCorpusScope scope = Objects.requireNonNull(scopeResolver.apply(subject), "output scope");
		if (outputApplicabilityRepository instanceof SqliteQuestionOutputApplicabilityRepository sqlite
				&& !scope.equals(sqlite.resolveCorpusScope(subject))) {
			throw new IllegalStateException("Supplied output scope differs from persisted authority.");
		}
		if (scope.subjectId() != subject.getId() || !scope.permitsOutput()) {
			throw new IllegalStateException("Revision output is unavailable in the current context.");
		}
		return scope;
	}

	/**
	 * Revalidates annual mock examination eligibility before publishing generated
	 * revision output.
	 *
	 * @param subject    requested Subject
	 * @param statistics statistics produced from the generated corpus
	 * @throws IllegalStateException if authority is unavailable, reservation
	 *                               retrieval fails or eligibility has changed
	 * @throws NullPointerException  if either argument is null
	 */
	public void requireUnchangedMockReservations(Subject subject, RevisionCorpusStatistics statistics) {
		Objects.requireNonNull(subject, "subject");
		Objects.requireNonNull(statistics, "statistics");
		requireOutputScope(subject);
		Set<Long> currentReservations = loadMockReservationQuestionIds(subject);
		if (!statistics.mockReservationSnapshot().equals(currentReservations)) {
			throw new IllegalStateException(
					"Mock examination reservations changed during revision " + "generation. Retry the export.");
		}
	}

	private void accumulateStatistics(MutableCorpusNode node, StatisticsAccumulator accumulator) {

		// Count every placement, but count capture and answer state once per stored
		// question.
		accumulator.applicablePlacements += node.questionsById.size();
		for (Question question : node.questionsById.values()) {
			long questionId = question.getId();
			if (!accumulator.uniqueQuestionIds.add(questionId)) {
				continue;
			}
			if (question.getContentParts().isEmpty()) {

				// No PDF region or stored image means the Question has no student-facing body
				// content and remains a diagnostic-only corpus entry.
				accumulator.missingRegionQuestionIds.add(questionId);
			} else {
				accumulator.renderableQuestionIds.add(questionId);
			}

			// These statistics record answer presence, not response-type completeness.
			if (question.hasAnswer()) {
				accumulator.questionIdsWithAnswers.add(questionId);
			} else {
				accumulator.questionIdsWithoutAnswers.add(questionId);
			}

			// Preserve the legacy review signal even when shared context has since been
			// captured.
			if (question.isSharedContextCaptureRequired()) {
				accumulator.sharedContextReviewQuestionIds.add(questionId);
			}
		}
		for (MutableCorpusNode child : node.children) {
			accumulateStatistics(child, accumulator);
		}
	}

	private MutableCorpusNode buildHierarchy(CurriculumNode node, SyllabusVersion currentVersion,
			Map<Long, MutableCorpusNode> nodesById, Set<Long> visitedNodeIds) {
		validateCurrentNode(node, currentVersion);
		if (!visitedNodeIds.add(node.getId())) {
			throw new IllegalStateException("Curriculum hierarchy contains a duplicate or cycle");
		}
		MutableCorpusNode mutableNode = new MutableCorpusNode(node);
		nodesById.put(node.getId(), mutableNode);
		List<CurriculumNode> children = orderedNodes(
				requireNodes(curriculumRepository.findChildren(node), "Curriculum repository returned null children"));
		validateChildren(node, children, currentVersion);
		for (CurriculumNode child : children) {
			mutableNode.children.add(buildHierarchy(child, currentVersion, nodesById, visitedNodeIds));
		}
		return mutableNode;
	}

	private RevisionCorpusStatistics buildStatistics(List<MutableCorpusNode> rootNodes,
			Set<Long> mockReservationSnapshot, Map<Long, Set<Long>> mockReservationWithheldByUnit) {
		StatisticsAccumulator accumulator = new StatisticsAccumulator();
		for (MutableCorpusNode rootNode : rootNodes) {
			accumulateStatistics(rootNode, accumulator);
		}
		return new RevisionCorpusStatistics(accumulator.applicablePlacements, accumulator.uniqueQuestionIds.size(),
				accumulator.renderableQuestionIds.size(), accumulator.missingRegionQuestionIds.size(),
				accumulator.questionIdsWithAnswers.size(), accumulator.questionIdsWithoutAnswers.size(),
				accumulator.sharedContextReviewQuestionIds.size(), mockReservationSnapshot,
				mockReservationWithheldByUnit);
	}

	private SyllabusVersion findCurrentVersion(Subject subject) {
		List<SyllabusVersion> versions = curriculumRepository.findVersionsForSubject(subject);
		if (versions == null) {
			throw new IllegalStateException("Curriculum repository returned null syllabus versions");
		}

		// Do not choose arbitrarily if persisted data identifies more than one current
		// syllabus.
		SyllabusVersion currentVersion = null;
		for (SyllabusVersion version : versions) {
			if (version == null) {
				throw new IllegalStateException("Curriculum repository returned a null syllabus version");
			}
			if (!subject.equals(version.getSubject())) {
				throw new IllegalStateException("Syllabus version belongs to another subject");
			}
			if (!version.isCurrent()) {
				continue;
			}
			if (currentVersion != null) {
				throw new IllegalStateException("Subject has multiple current syllabus versions");
			}
			currentVersion = version;
		}
		if (currentVersion == null) {
			throw new IllegalStateException("Subject has no current syllabus version");
		}
		return currentVersion;
	}

	private RevisionCorpusNode freeze(MutableCorpusNode mutableNode, RevisionNumberSequence revisionNumbers) {
		List<RevisionQuestionPlacement> placements = new ArrayList<RevisionQuestionPlacement>();
		for (Question question : mutableNode.questionsById.values()) {

			// Retain metadata-only Questions for diagnostics without consuming a revision
			// number. Any persisted body content, including image-only content, is
			// student-facing and therefore receives a revision number.
			int revisionNumber = 0;
			if (!question.getContentParts().isEmpty()) {
				revisionNumber = revisionNumbers.next();
			}
			placements.add(new RevisionQuestionPlacement(question, mutableNode.curriculumNode, revisionNumber));
		}
		List<RevisionCorpusNode> children = new ArrayList<RevisionCorpusNode>();
		for (MutableCorpusNode child : mutableNode.children) {
			children.add(freeze(child, revisionNumbers));
		}
		return new RevisionCorpusNode(mutableNode.curriculumNode, children, placements);
	}

	private Set<Long> loadMockReservationQuestionIds(Subject subject) {
		if (outputApplicabilityRepository instanceof SqliteQuestionOutputApplicabilityRepository sqlite) {
			return sqlite.findMockReservedQuestionIds(subject);
		}

		// Non-SQLite repositories support isolated, in-memory corpus tests.
		// Production SQLite output must always resolve persisted reservations.
		return Set.of();
	}

	private List<CurriculumNode> orderedNodes(List<CurriculumNode> nodes) {
		List<CurriculumNode> ordered = new ArrayList<CurriculumNode>(nodes);

		// Author-defined order takes precedence; codes and IDs provide deterministic
		// tie-breaks.
		ordered.sort(Comparator.comparingInt(CurriculumNode::getDisplayOrder).thenComparing(CurriculumNode::getCode)
				.thenComparingLong(CurriculumNode::getId));
		return ordered;
	}

	private Map<Long, Set<Long>> placeQuestions(Subject subject, SyllabusVersion currentVersion,
			Map<Long, MutableCorpusNode> nodesById, ContributorCorpusScope scope, Set<Long> mockReservationSnapshot) {
		Map<Long, Set<Long>> mockReservationWithheldByUnit = new HashMap<>();
		List<QuestionRetrievalResult> results = questionRetrievalService.findQuestionsApplicableTo(subject);
		if (results == null) {
			throw new IllegalStateException("Question retrieval service returned null");
		}
		for (QuestionRetrievalResult result : results) {
			if (result == null) {
				throw new IllegalStateException("Question retrieval service returned a null result");
			}
			Question question = result.getQuestion();
			if (!subject.equals(question.getExam().getSubject())) {
				throw new IllegalStateException("Retrieved question belongs to another subject");
			}
			if (!scope.includes(question)) {
				continue;
			}
			if (!scope.includesAnswer(question)) {

				// Preserve the authoritative Question without exposing an
				// assignment-only Answer through revision output.
				question = new Question(question.getId(), question.getBooklet(), question.getQuestionCode(),
						question.getQuestionText(), question.getMarks(), question.getRegions(),
						question.getClassification(), question.isSharedContextCaptureRequired(),
						question.getSourceQuestion(), question.getSharedContext(), question.getResponseType(),
						question.getContentParts(), question.isSourceCaptureRequired());
			}
			Set<Long> excludedCurrentNodeIds = outputApplicabilityRepository.findExcludedCurrentNodeIds(question);
			if (excludedCurrentNodeIds == null) {
				throw new IllegalStateException("Question output applicability repository returned null");
			}
			for (CurriculumNode currentNode : result.getCurrentApplicability()) {

				// Validate derived placements even when an output rule
				// subsequently excludes the Question.
				MutableCorpusNode target = requirePlacementTarget(currentNode, currentVersion, nodesById);
				if (excludedCurrentNodeIds.contains(currentNode.getId())) {
					continue;
				}
				if (mockReservationSnapshot.contains(question.getId())) {

					// Count only placements that would otherwise have been
					// included. Record identifiers by Unit so selected-Unit
					// statistics can deduplicate withheld Questions.
					CurriculumNode unit = currentNode;
					while (unit.getParent() != null) {
						unit = unit.getParent();
					}
					mockReservationWithheldByUnit.computeIfAbsent(unit.getId(), _ -> new HashSet<>())
							.add(question.getId());
					continue;
				}

				// Preserve normal per-bucket deduplication.
				target.questionsById.putIfAbsent(question.getId(), question);
			}
		}
		return mockReservationWithheldByUnit;
	}

	private List<CurriculumNode> requireNodes(List<CurriculumNode> nodes, String message) {
		if (nodes == null) {
			throw new IllegalStateException(message);
		}
		for (CurriculumNode node : nodes) {
			if (node == null) {
				throw new IllegalStateException("Curriculum repository returned a null curriculum node");
			}
		}
		return nodes;
	}

	private MutableCorpusNode requirePlacementTarget(CurriculumNode currentNode, SyllabusVersion currentVersion,
			Map<Long, MutableCorpusNode> nodesById) {
		if (!currentVersion.equals(currentNode.getSyllabusVersion())) {
			throw new IllegalStateException("Retrieved applicability belongs to another current syllabus");
		}
		MutableCorpusNode target = nodesById.get(currentNode.getId());
		if (target == null) {
			throw new IllegalStateException(
					"Retrieved applicability node is not present in the current curriculum tree");
		}
		CurriculumLevel level = target.curriculumNode.getLevel();
		if (level != CurriculumLevel.SUBTOPIC && level != CurriculumLevel.DESCRIPTOR) {
			throw new IllegalStateException("Questions may be placed only at Subtopic or Descriptor level");
		}
		return target;
	}

	private void validateChildren(CurriculumNode parent, List<CurriculumNode> children,
			SyllabusVersion currentVersion) {

		// A Topic may omit Subtopics, but its children must consistently use one
		// supported level.
		CurriculumLevel topicChildMode = null;
		for (CurriculumNode child : children) {
			validateCurrentNode(child, currentVersion);
			if (!parent.equals(child.getParent())) {
				throw new IllegalStateException("Curriculum repository returned a child of another node");
			}
			switch (parent.getLevel()) {
			case UNIT:
				if (child.getLevel() != CurriculumLevel.TOPIC) {
					throw new IllegalStateException("Unit children must be TOPIC nodes");
				}
				break;
			case TOPIC:
				CurriculumLevel childLevel = child.getLevel();
				if (childLevel != CurriculumLevel.SUBTOPIC && childLevel != CurriculumLevel.DESCRIPTOR) {
					throw new IllegalStateException("Topic children must be SUBTOPIC or DESCRIPTOR nodes");
				}
				if (topicChildMode == null) {
					topicChildMode = childLevel;
				} else if (topicChildMode != childLevel) {
					throw new IllegalStateException(
							"Topic must contain either SUBTOPIC children or DESCRIPTOR children, not both");
				}
				break;
			case SUBTOPIC:
				if (child.getLevel() != CurriculumLevel.DESCRIPTOR) {
					throw new IllegalStateException("Subtopic children must be DESCRIPTOR nodes");
				}
				break;
			case DESCRIPTOR:
				throw new IllegalStateException("Descriptor nodes must not contain curriculum children");
			}
		}
	}

	private void validateCurrentNode(CurriculumNode node, SyllabusVersion currentVersion) {
		if (!currentVersion.equals(node.getSyllabusVersion())) {
			throw new IllegalStateException("Curriculum node belongs to another syllabus version");
		}
		if (!node.getSyllabusVersion().isCurrent()) {
			throw new IllegalStateException("Corpus curriculum nodes must belong to a current syllabus");
		}
	}

	private static final class MutableCorpusNode {

		// Curriculum node and accumulated Question placements.
		private final List<MutableCorpusNode> children;
		private final CurriculumNode curriculumNode;
		private final Map<Long, Question> questionsById;

		private MutableCorpusNode(CurriculumNode curriculumNode) {
			this.curriculumNode = curriculumNode;
			this.children = new ArrayList<MutableCorpusNode>();
			this.questionsById = new TreeMap<Long, Question>();
		}
	}

	private static final class RevisionNumberSequence {

		private int nextNumber = 1;

		private int next() {
			int result = nextNumber;
			nextNumber++;
			return result;
		}
	}

	private static final class StatisticsAccumulator {

		private int applicablePlacements;
		private final Set<Long> uniqueQuestionIds = new HashSet<Long>();
		private final Set<Long> renderableQuestionIds = new HashSet<Long>();
		private final Set<Long> missingRegionQuestionIds = new HashSet<Long>();
		private final Set<Long> questionIdsWithAnswers = new HashSet<Long>();
		private final Set<Long> questionIdsWithoutAnswers = new HashSet<Long>();
		private final Set<Long> sharedContextReviewQuestionIds = new HashSet<Long>();
	}
}
