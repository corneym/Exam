package au.edu.eq.questionbank.ui.model;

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

import au.edu.eq.questionbank.model.CurriculumLevel;
import au.edu.eq.questionbank.model.CurriculumNode;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.QuestionResponseType;
import au.edu.eq.questionbank.model.SourceQuestion;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.model.SyllabusVersion;
import au.edu.eq.questionbank.repository.assessment.QuestionOutputApplicabilityRepository;
import au.edu.eq.questionbank.repository.curriculum.CurriculumRepository;
import au.edu.eq.questionbank.service.retrieval.QuestionRetrievalResult;
import au.edu.eq.questionbank.service.retrieval.QuestionRetrievalService;

/**
 * Constructs the eligible whole-Question pool for random examination selection
 * using current curriculum applicability.
 *
 * <p>
 * Each candidate represents one indivisible top-level Question. Curriculum mark
 * attribution is calculated separately for each constituent without modifying
 * the original Question classification.
 */
public final class RandomExamSelectionPool {

	private RandomExamSelectionPool() {
	}

	/**
	 * Constructs a candidate pool from the authoritative Question corpus,
	 * curriculum hierarchy, applicability mappings and output exclusions.
	 *
	 * <p>
	 * The draft must represent the selections that are to be retained. For complete
	 * regeneration, supply a separate empty draft rather than clearing the existing
	 * examination before generation succeeds.
	 *
	 * @param request                       random examination configuration
	 * @param draft                         editable examination selection context
	 * @param corpus                        complete, unfiltered Question corpus
	 * @param lockedQuestionIds             annual reservation identifiers
	 * @param curriculumRepository          curriculum hierarchy lookup
	 * @param retrievalService              current curriculum applicability
	 *                                      retrieval
	 * @param outputApplicabilityRepository explicit placement exclusions
	 * @return immutable, deterministically ordered candidate pool
	 * @throws NullPointerException     if a required argument is null
	 * @throws IllegalArgumentException if the configuration or corpus is invalid
	 * @throws IllegalStateException    if the draft is finalised or the
	 *                                  authoritative curriculum cannot be resolved
	 */
	public static List<WholeQuestionCandidate> load(RandomExamSelectionRequest request, ExamBuilderDraft draft,
			List<Question> corpus, Set<Long> lockedQuestionIds, CurriculumRepository curriculumRepository,
			QuestionRetrievalService retrievalService,
			QuestionOutputApplicabilityRepository outputApplicabilityRepository) {
		Objects.requireNonNull(request, "request");
		Objects.requireNonNull(draft, "draft");
		Objects.requireNonNull(curriculumRepository, "curriculumRepository");
		Objects.requireNonNull(retrievalService, "retrievalService");
		Objects.requireNonNull(outputApplicabilityRepository, "outputApplicabilityRepository");
		if (draft.isFinalised()) {
			throw new IllegalStateException("Cannot generate selections for a finalised examination.");
		}
		List<Question> corpusSnapshot = List.copyOf(corpus);
		Set<Long> reservationSnapshot = Set.copyOf(lockedQuestionIds);
		Subject subject = draft.getSubject();
		SyllabusVersion currentVersion = findCurrentVersion(subject, curriculumRepository);
		Map<Long, CurriculumNode> curriculumNodes = readCurriculum(currentVersion, curriculumRepository);
		validateAllocations(request, curriculumNodes);
		List<QuestionRetrievalResult> retrievalResults = retrievalService.findQuestionsApplicableTo(subject);

		// Retrieve exclusions in bulk rather than performing a
		// separate database operation for every applicability mapping.
		List<Question> subjectQuestions = corpusSnapshot.stream()
				.filter(question -> subject.equals(question.getExam().getSubject())).toList();
		Map<Long, Set<Long>> exclusions = outputApplicabilityRepository
				.findExcludedCurrentNodeIdsForQuestions(subjectQuestions);
		return build(request, draft, corpusSnapshot, reservationSnapshot, currentVersion, curriculumNodes,
				retrievalResults, exclusions);
	}

	static List<WholeQuestionCandidate> build(RandomExamSelectionRequest request, ExamBuilderDraft draft,
			List<Question> corpus, Set<Long> lockedQuestionIds, SyllabusVersion currentVersion,
			Map<Long, CurriculumNode> curriculumNodes, List<QuestionRetrievalResult> retrievalResults,
			Map<Long, Set<Long>> exclusions) {
		Objects.requireNonNull(request, "request");
		Objects.requireNonNull(draft, "draft");
		Objects.requireNonNull(corpus, "corpus");
		Objects.requireNonNull(lockedQuestionIds, "lockedQuestionIds");
		Objects.requireNonNull(currentVersion, "currentVersion");
		Objects.requireNonNull(curriculumNodes, "curriculumNodes");
		Objects.requireNonNull(retrievalResults, "retrievalResults");
		Objects.requireNonNull(exclusions, "exclusions");
		if (draft.isFinalised()) {
			throw new IllegalStateException("Cannot generate selections for a finalised examination.");
		}
		if (!currentVersion.isCurrent() || !draft.getSubject().equals(currentVersion.getSubject())) {
			throw new IllegalArgumentException(
					"Curriculum must belong to the Working Subject's " + "current syllabus.");
		}
		for (CurriculumNode node : curriculumNodes.values()) {
			if (!currentVersion.equals(node.getSyllabusVersion())) {
				throw new IllegalArgumentException("Curriculum contains another syllabus version.");
			}
		}
		validateAllocations(request, curriculumNodes);
		Map<Long, Set<Long>> selectedTopics = selectedTopicIdentifiers(request);
		Map<Long, List<CurriculumNode>> applicability = indexApplicability(draft.getSubject(), curriculumNodes,
				retrievalResults);
		Map<WholeQuestionKey, List<Question>> groups = groupCorpus(draft.getSubject(), corpus);
		List<WholeQuestionCandidate> candidates = new ArrayList<>();
		for (List<Question> group : groups.values()) {
			Question representative = group.getFirst();
			ExamBuilderDraft.Section section = selectionSection(request, representative.getResponseType());
			if (section == null) {
				continue;
			}

			// The complete unfiltered group has already been resolved.
			// Reuse the draft's authoritative whole-Question validation
			// without scanning the entire corpus again for each candidate.
			List<Question> eligible = draft.eligibleWholeQuestion(section, representative, group);
			if (eligible.isEmpty()) {
				continue;
			}

			// A reservation on any constituent prevents selection
			// of the entire top-level Question.
			if (eligible.stream().anyMatch(question -> lockedQuestionIds.contains(question.getId()))) {
				continue;
			}
			List<MarkAttribution> attribution = new ArrayList<>();
			boolean completeAttribution = true;
			for (Question constituent : eligible) {
				List<MarkAttribution> constituentAttribution = attributeConstituent(constituent,
						applicability.getOrDefault(constituent.getId(), List.of()),
						exclusions.getOrDefault(constituent.getId(), Set.of()), selectedTopics);

				// Never select only the classifiable or applicable
				// portion of a multipart Question.
				if (constituentAttribution.isEmpty()) {
					completeAttribution = false;
					break;
				}
				attribution.addAll(constituentAttribution);
			}
			if (completeAttribution) {
				candidates.add(new WholeQuestionCandidate(eligible, attribution));
			}
		}

		// Stable ordering is required before seeded randomisation.
		candidates.sort(Comparator.comparingLong(WholeQuestionCandidate::representativeId));
		return List.copyOf(candidates);
	}

	private static List<MarkAttribution> attributeConstituent(Question question, List<CurriculumNode> placements,
			Set<Long> excludedNodeIds, Map<Long, Set<Long>> selectedTopics) {
		Map<Long, List<CurriculumPath>> pathsByTopic = new TreeMap<>();
		for (CurriculumNode placement : placements) {
			if (excludedNodeIds.contains(placement.getId())) {
				continue;
			}
			CurriculumPath path = resolvePath(placement);
			Set<Long> allowedTopics = selectedTopics.get(path.unitId());
			if (allowedTopics == null || !allowedTopics.contains(path.topicId())) {
				continue;
			}
			pathsByTopic.computeIfAbsent(path.topicId(), _ -> new ArrayList<>()).add(path);
		}
		if (pathsByTopic.isEmpty()) {
			return List.of();
		}
		List<MarkAttribution> result = new ArrayList<>();

		// Divide marks across distinct Topics first.
		// A Topic with more Descriptor mappings must not receive
		// a larger allocation solely because it has more mappings.
		double marksPerTopic = (double) question.getMarks() / pathsByTopic.size();
		for (List<CurriculumPath> topicPaths : pathsByTopic.values()) {
			Map<Long, List<CurriculumPath>> pathsBySubtopic = new TreeMap<>();
			for (CurriculumPath path : topicPaths) {
				pathsBySubtopic.computeIfAbsent(path.subtopicId(), _ -> new ArrayList<>()).add(path);
			}
			double marksPerSubtopic = marksPerTopic / pathsBySubtopic.size();
			for (List<CurriculumPath> subtopicPaths : pathsBySubtopic.values()) {

				// If specific Descriptors are available, the general
				// Subtopic placement does not create another mark share.
				List<CurriculumPath> specificPaths = subtopicPaths.stream().filter(path -> path.descriptorId() > 0)
						.distinct().toList();
				List<CurriculumPath> effectivePaths = specificPaths.isEmpty()
						? subtopicPaths.stream().distinct().toList()
						: specificPaths;
				double marksPerPath = marksPerSubtopic / effectivePaths.size();
				for (CurriculumPath path : effectivePaths) {
					result.add(new MarkAttribution(question.getId(), path.unitId(), path.topicId(), path.subtopicId(),
							path.descriptorId(), marksPerPath));
				}
			}
		}
		return List.copyOf(result);
	}

	private static void collectCurriculum(CurriculumNode node, SyllabusVersion version, CurriculumRepository repository,
			Map<Long, CurriculumNode> nodes) {
		Objects.requireNonNull(node, "curriculum node");
		if (!version.equals(node.getSyllabusVersion()) || !node.getSyllabusVersion().isCurrent()) {
			throw new IllegalStateException("Curriculum node belongs to another syllabus.");
		}
		if (nodes.putIfAbsent(node.getId(), node) != null) {
			throw new IllegalStateException("Duplicate or cyclic curriculum node: " + node.getId());
		}
		List<CurriculumNode> children = List.copyOf(repository.findChildren(node));
		CurriculumLevel topicChildLevel = null;
		for (CurriculumNode child : children) {
			if (child.getParent() == null || child.getParent().getId() != node.getId()) {
				throw new IllegalStateException("Curriculum child belongs to another parent.");
			}
			boolean validChild = switch (node.getLevel()) {
			case UNIT -> child.getLevel() == CurriculumLevel.TOPIC;
			case TOPIC ->
				child.getLevel() == CurriculumLevel.SUBTOPIC || child.getLevel() == CurriculumLevel.DESCRIPTOR;
			case SUBTOPIC -> child.getLevel() == CurriculumLevel.DESCRIPTOR;
			case DESCRIPTOR -> false;
			};
			if (!validChild) {
				throw new IllegalStateException("Invalid curriculum hierarchy.");
			}
			if (node.getLevel() == CurriculumLevel.TOPIC) {
				if (topicChildLevel == null) {
					topicChildLevel = child.getLevel();
				} else if (topicChildLevel != child.getLevel()) {
					throw new IllegalStateException("Topic contains mixed Subtopic " + "and Descriptor children.");
				}
			}
			collectCurriculum(child, version, repository, nodes);
		}
	}

	private static SyllabusVersion findCurrentVersion(Subject subject, CurriculumRepository repository) {
		List<SyllabusVersion> versions = List.copyOf(repository.findVersionsForSubject(subject));
		SyllabusVersion current = null;
		for (SyllabusVersion version : versions) {
			if (!subject.equals(version.getSubject())) {
				throw new IllegalStateException("Repository returned another Subject's syllabus.");
			}
			if (!version.isCurrent()) {
				continue;
			}
			if (current != null) {
				throw new IllegalStateException("Subject has multiple current syllabus versions.");
			}
			current = version;
		}
		if (current == null) {
			throw new IllegalStateException("Subject has no current syllabus version.");
		}
		return current;
	}

	private static Map<WholeQuestionKey, List<Question>> groupCorpus(Subject subject, List<Question> corpus) {
		Map<WholeQuestionKey, List<Question>> groups = new LinkedHashMap<>();
		Set<Long> questionIds = new HashSet<>();
		for (Question question : corpus) {
			Objects.requireNonNull(question, "corpus Question");
			if (!subject.equals(question.getExam().getSubject())) {
				continue;
			}
			if (!questionIds.add(question.getId())) {
				throw new IllegalArgumentException("Duplicate Question identifier in corpus: " + question.getId());
			}
			SourceQuestion source = question.getSourceQuestion();

			// Keep standalone Question IDs separate from source-group
			// IDs, even where the numeric identifiers coincide.
			WholeQuestionKey key = new WholeQuestionKey(question.getBooklet().getId(), source != null,
					source == null ? question.getId() : source.getId());
			groups.computeIfAbsent(key, _ -> new ArrayList<>()).add(question);
		}
		return groups;
	}

	private static Map<Long, List<CurriculumNode>> indexApplicability(Subject subject,
			Map<Long, CurriculumNode> curriculumNodes, List<QuestionRetrievalResult> retrievalResults) {
		Map<Long, List<CurriculumNode>> indexed = new HashMap<>();
		for (QuestionRetrievalResult result : retrievalResults) {
			Question question = result.getQuestion();
			if (!subject.equals(question.getExam().getSubject())) {
				throw new IllegalStateException("Retrieved Question belongs to another Subject.");
			}
			Map<Long, CurriculumNode> distinct = new TreeMap<>();
			for (CurriculumNode placement : result.getCurrentApplicability()) {
				CurriculumNode canonical = curriculumNodes.get(placement.getId());
				if (canonical == null || !canonical.getSyllabusVersion().equals(placement.getSyllabusVersion())
						|| canonical.getLevel() != placement.getLevel()) {
					throw new IllegalStateException(
							"Retrieved placement does not belong " + "to the current curriculum.");
				}
				if (canonical.getLevel() != CurriculumLevel.SUBTOPIC
						&& canonical.getLevel() != CurriculumLevel.DESCRIPTOR) {
					throw new IllegalStateException("Invalid Question applicability level.");
				}

				// Resolve against the authoritative curriculum
				// snapshot rather than an older node instance.
				distinct.put(canonical.getId(), canonical);
			}
			if (indexed.putIfAbsent(question.getId(), List.copyOf(distinct.values())) != null) {
				throw new IllegalStateException("Duplicate Question applicability result: " + question.getId());
			}
		}
		return indexed;
	}

	private static Map<Long, CurriculumNode> readCurriculum(SyllabusVersion version, CurriculumRepository repository) {
		Map<Long, CurriculumNode> nodes = new LinkedHashMap<>();
		for (CurriculumNode root : repository.findRootNodes(version)) {
			if (root.getLevel() != CurriculumLevel.UNIT || root.getParent() != null) {
				throw new IllegalStateException("Curriculum roots must be Units.");
			}
			collectCurriculum(root, version, repository, nodes);
		}
		return Map.copyOf(nodes);
	}

	private static CurriculumPath resolvePath(CurriculumNode placement) {
		long unitId = 0;
		long topicId = 0;
		long subtopicId = 0;
		long descriptorId = 0;
		for (CurriculumNode node = placement; node != null; node = node.getParent()) {
			switch (node.getLevel()) {
			case UNIT -> unitId = node.getId();
			case TOPIC -> topicId = node.getId();
			case SUBTOPIC -> subtopicId = node.getId();
			case DESCRIPTOR -> descriptorId = node.getId();
			}
		}
		if (unitId <= 0 || topicId <= 0) {
			throw new IllegalStateException("Applicability has no complete Unit/Topic path.");
		}
		return new CurriculumPath(unitId, topicId, subtopicId, descriptorId);
	}

	private static Map<Long, Set<Long>> selectedTopicIdentifiers(RandomExamSelectionRequest request) {
		Map<Long, Set<Long>> topicsByUnit = new HashMap<>();
		for (RandomExamSelectionRequest.UnitAllocation allocation : request.units()) {
			Set<Long> topicIds = new HashSet<>();
			for (var entry : allocation.topicPercentages().entrySet()) {

				// Zero-percent Topics are explicitly excluded.
				if (entry.getValue() > 0) {
					topicIds.add(entry.getKey());
				}
			}
			topicsByUnit.put(allocation.unitId(), Set.copyOf(topicIds));
		}
		return Map.copyOf(topicsByUnit);
	}

	private static ExamBuilderDraft.Section selectionSection(RandomExamSelectionRequest request,
			QuestionResponseType responseType) {
		if (responseType == QuestionResponseType.MULTIPLE_CHOICE) {
			return ExamBuilderDraft.Section.MULTIPLE_CHOICE;
		}
		if (responseType == QuestionResponseType.WRITTEN_RESPONSE
				&& request.composition() != RandomExamSelectionRequest.Composition.MCQ_ONLY) {

			// Both written papers use the same response-type eligibility.
			// The selection engine allocates each candidate to one paper.
			return ExamBuilderDraft.Section.PAPER_ONE_WRITTEN;
		}
		return null;
	}

	private static void validateAllocations(RandomExamSelectionRequest request, Map<Long, CurriculumNode> nodes) {
		for (RandomExamSelectionRequest.UnitAllocation allocation : request.units()) {
			CurriculumNode unit = nodes.get(allocation.unitId());
			if (unit == null || unit.getLevel() != CurriculumLevel.UNIT || unit.getParent() != null) {
				throw new IllegalArgumentException("Unknown curriculum Unit: " + allocation.unitId());
			}
			String expectedCode = Integer.toString(allocation.unitNumber());
			if (!expectedCode.equals(unit.getCode().trim())) {
				throw new IllegalArgumentException("Unit number does not match curriculum code: " + unit.getCode());
			}
			Set<Long> actualTopics = new HashSet<>();
			for (CurriculumNode node : nodes.values()) {
				if (node.getLevel() == CurriculumLevel.TOPIC && node.getParent() != null
						&& node.getParent().getId() == unit.getId()) {
					actualTopics.add(node.getId());
				}
			}

			// Every real Topic must have an explicit allocation,
			// including Topics deliberately assigned zero percent.
			if (!actualTopics.equals(allocation.topicPercentages().keySet())) {
				throw new IllegalArgumentException("Topic allocations must exactly match "
						+ "the curriculum Topics of Unit " + allocation.unitNumber());
			}
		}
	}

	/**
	 * Represents one indivisible top-level examination Question.
	 *
	 * @param questions   immutable ordered constituent Questions
	 * @param attribution immutable curriculum mark contributions
	 */
	public record WholeQuestionCandidate(List<Question> questions, List<MarkAttribution> attribution) {

		/**
		 * Creates a candidate with complete mark attribution.
		 *
		 * @param questions   ordered constituent Questions
		 * @param attribution curriculum mark contributions
		 * @throws NullPointerException     if an argument or element is null
		 * @throws IllegalArgumentException if the candidate is empty, contains
		 *                                  duplicate constituents, mixes response types
		 *                                  or source groups, or fails mark conservation
		 */
		public WholeQuestionCandidate {
			questions = List.copyOf(questions);
			attribution = List.copyOf(attribution);
			if (questions.isEmpty() || attribution.isEmpty()) {
				throw new IllegalArgumentException("Candidate must contain Questions " + "and mark attribution.");
			}
			Question first = questions.getFirst();
			SourceQuestion firstSource = first.getSourceQuestion();
			Map<Long, Integer> expectedMarks = new HashMap<>();
			for (Question question : questions) {
				if (question.getResponseType() != first.getResponseType()) {
					throw new IllegalArgumentException("Candidate contains mixed response types.");
				}
				if (question.getResponseType() != QuestionResponseType.MULTIPLE_CHOICE
						&& question.getResponseType() != QuestionResponseType.WRITTEN_RESPONSE) {
					throw new IllegalArgumentException("Candidate has unsupported response type.");
				}
				if (question.getBooklet().getId() != first.getBooklet().getId()) {
					throw new IllegalArgumentException("Candidate contains different source booklets.");
				}
				SourceQuestion source = question.getSourceQuestion();
				if (firstSource == null) {
					if (questions.size() != 1 || source != null) {
						throw new IllegalArgumentException(
								"Standalone Question cannot form " + "a multipart candidate.");
					}
				} else if (source == null || source.getId() != firstSource.getId()) {
					throw new IllegalArgumentException("Candidate contains different source groups.");
				}
				if (expectedMarks.putIfAbsent(question.getId(), question.getMarks()) != null) {
					throw new IllegalArgumentException("Candidate contains duplicate Questions.");
				}
			}
			Map<Long, Double> actualMarks = new HashMap<>();
			for (MarkAttribution contribution : attribution) {
				if (!expectedMarks.containsKey(contribution.questionId())) {
					throw new IllegalArgumentException("Attribution belongs to another Question.");
				}
				actualMarks.merge(contribution.questionId(), contribution.marks(), Double::sum);
			}
			for (var entry : expectedMarks.entrySet()) {
				double actual = actualMarks.getOrDefault(entry.getKey(), 0.0);

				// Permit only floating-point rounding error,
				// not a genuine loss or duplication of marks.
				double epsilon = Math.max(1.0, entry.getValue()) * 1.0e-9;
				if (Math.abs(actual - entry.getValue()) > epsilon) {
					throw new IllegalArgumentException(
							"Curriculum attribution does not conserve " + "Question marks: " + entry.getKey());
				}
			}
		}

		/**
		 * Returns the candidate's complete integer mark value.
		 *
		 * @return total marks across all constituent Questions
		 */
		public int marks() {
			return questions.stream().mapToInt(Question::getMarks).sum();
		}

		/**
		 * Returns the candidate's stable representative identity.
		 *
		 * @return identifier of the first ordered constituent
		 */
		public long representativeId() {
			return questions.getFirst().getId();
		}

		/**
		 * Returns the common response type.
		 *
		 * @return candidate response type
		 */
		public QuestionResponseType responseType() {
			return questions.getFirst().getResponseType();
		}
	}

	/**
	 * Represents a fractional curriculum contribution from one constituent.
	 *
	 * <p>
	 * A zero Subtopic or Descriptor identifier indicates that the corresponding
	 * optional classification level is absent.
	 *
	 * @param questionId   persistent constituent Question identifier
	 * @param unitId       persistent Unit identifier
	 * @param topicId      persistent Topic identifier
	 * @param subtopicId   persistent Subtopic identifier, or zero
	 * @param descriptorId persistent Descriptor identifier, or zero
	 * @param marks        positive curriculum mark contribution
	 */
	public record MarkAttribution(long questionId, long unitId, long topicId, long subtopicId, long descriptorId,
			double marks) {

		/**
		 * Creates a validated curriculum mark contribution.
		 *
		 * @param questionId   constituent Question identifier
		 * @param unitId       Unit identifier
		 * @param topicId      Topic identifier
		 * @param subtopicId   Subtopic identifier, or zero
		 * @param descriptorId Descriptor identifier, or zero
		 * @param marks        positive finite mark contribution
		 * @throws IllegalArgumentException if an identifier or mark contribution is
		 *                                  invalid
		 */
		public MarkAttribution {
			if (questionId <= 0 || unitId <= 0 || topicId <= 0 || subtopicId < 0 || descriptorId < 0
					|| (subtopicId == 0 && descriptorId == 0)) {
				throw new IllegalArgumentException("Invalid curriculum attribution identifiers.");
			}
			if (!Double.isFinite(marks) || marks <= 0) {
				throw new IllegalArgumentException("Attribution marks must be positive and finite.");
			}
		}
	}

	private record CurriculumPath(long unitId, long topicId, long subtopicId, long descriptorId) {
	}

	private record WholeQuestionKey(long bookletId, boolean multipart, long identifier) {
	}
}
