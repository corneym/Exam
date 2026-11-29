package au.edu.eq.questionbank.service.workpackage;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

import au.edu.eq.questionbank.model.Exam;
import au.edu.eq.questionbank.model.Question;

/**
 * Immutable operational context and visible Exam identities for one operation.
 *
 * <p>
 * Resolve a fresh snapshot through {@link ContributorCorpusScopeResolver} at
 * each execution boundary. This value is not a durable permission token.
 * Visibility never replaces transactional mutation or baseline ownership
 * guards.
 *
 * @param subjectId         positive Working Subject identity
 * @param context           resolved operational context
 * @param assignmentId      selected active assignment, or null in ordinary
 *                          context
 * @param visibleExamIds    exact visible Exam identities, defensively copied
 * @param hiddenQuestionIds assignment-origin Question identities excluded from
 *                          otherwise visible shared Exams
 * @param hiddenAnswerIds   assignment-origin Answer identities excluded from
 *                          otherwise visible Questions
 */
public record ContributorCorpusScope(long subjectId, Context context, UUID assignmentId, Set<Long> visibleExamIds,
		Set<Long> hiddenQuestionIds, Set<Long> hiddenAnswerIds) {

	/**
	 * Preserves the Exam-only constructor for scopes that do not require
	 * Question-level exclusions.
	 *
	 * @param subjectId      positive Working Subject identity
	 * @param context        resolved operational context
	 * @param assignmentId   selected active assignment, or null
	 * @param visibleExamIds exact visible Exam identities
	 */
	public ContributorCorpusScope(long subjectId, Context context, UUID assignmentId, Set<Long> visibleExamIds) {
		this(subjectId, context, assignmentId, visibleExamIds, Set.of(), Set.of());
	}

	/**
	 * Validates and defensively copies the scope.
	 *
	 * @throws NullPointerException     if context, the set or any Exam ID is null
	 * @throws IllegalArgumentException if identities or context are inconsistent
	 */
	public ContributorCorpusScope {
		Objects.requireNonNull(context, "context");
		visibleExamIds = Set.copyOf(visibleExamIds);
		hiddenQuestionIds = Set.copyOf(hiddenQuestionIds);
		hiddenAnswerIds = Set.copyOf(hiddenAnswerIds);
		if (subjectId < 1 || visibleExamIds.stream().anyMatch(id -> id < 1)
				|| hiddenQuestionIds.stream().anyMatch(id -> id < 1) || hiddenAnswerIds.stream().anyMatch(id -> id < 1)
				|| (context == Context.CONTRIBUTOR) != (assignmentId != null)
				|| (context == Context.CONTRIBUTOR && visibleExamIds.size() != 1)
				|| (context == Context.CONTRIBUTOR && (!hiddenQuestionIds.isEmpty() || !hiddenAnswerIds.isEmpty()))
				|| (context == Context.ASSIGNMENT_ONLY
						&& (!visibleExamIds.isEmpty() || !hiddenQuestionIds.isEmpty() || !hiddenAnswerIds.isEmpty()))) {
			throw new IllegalArgumentException("Inconsistent contributor corpus scope");
		}
	}

	/**
	 * Selects Questions and their associated Answers that are permitted for
	 * examination output, preserving complete multipart Question groups.
	 *
	 * <p>
	 * If any constituent of a multipart Question is outside the permitted corpus,
	 * the entire source Question is excluded.
	 *
	 * @param questions complete candidate corpus from persistence
	 * @return immutable permitted Questions in their original input order
	 * @throws NullPointerException  if the list or any Question is null
	 * @throws IllegalStateException if the current context prohibits output
	 */
	public List<Question> selectWholeOutputQuestions(List<Question> questions) {
		if (!permitsOutput()) {
			throw new IllegalStateException("Examination output is unavailable in the current context.");
		}

		List<Question> snapshot = List.copyOf(questions);

		record SourceGroup(long bookletId, long sourceId) {
		}

		Set<SourceGroup> excludedGroups = new HashSet<>();

		// Identify prohibited multipart groups before removing individual
		// Questions. Otherwise, filtering could silently split a Question.
		for (Question question : snapshot) {
			if (!includesAnswer(question) && question.getSourceQuestion() != null) {
				excludedGroups
						.add(new SourceGroup(question.getBooklet().getId(), question.getSourceQuestion().getId()));
			}
		}

		return snapshot.stream().filter(this::includesAnswer)
				.filter(question -> question.getSourceQuestion() == null || !excludedGroups
						.contains(new SourceGroup(question.getBooklet().getId(), question.getSourceQuestion().getId())))
				.toList();
	}

	/**
	 * Tests whether a persisted Question belongs to this visible corpus.
	 *
	 * @param question candidate Question
	 * @return true when the Question and its owning Exam are visible
	 * @throws NullPointerException if question is null
	 */
	public boolean includes(Question question) {
		Objects.requireNonNull(question, "question");
		return includes(question.getExam()) && !hiddenQuestionIds.contains(question.getId());
	}

	/**
	 * Tests whether the Answer attached to a visible Question may be inspected.
	 * Questions without an Answer satisfy this test.
	 *
	 * @param question candidate Question carrying its persisted Answer relationship
	 * @return true when the Question is visible and its Answer is not excluded
	 * @throws NullPointerException if question is null
	 */
	public boolean includesAnswer(Question question) {
		Objects.requireNonNull(question, "question");
		return includes(question) && (!question.hasAnswer() || !hiddenAnswerIds.contains(question.getAnswer().getId()));
	}

	/**
	 * Tests persisted Subject and Exam identity together.
	 *
	 * @param exam candidate Exam
	 * @return true when the Exam belongs to this visible corpus
	 * @throws NullPointerException if exam is null
	 */
	public boolean includes(Exam exam) {
		Objects.requireNonNull(exam, "exam");
		return exam.getSubject().getId() == subjectId && visibleExamIds.contains(exam.getId());
	}

	/**
	 * Reports context permission to incorporate Contributions.
	 *
	 * @return true only in ordinary Coordinator context
	 */
	public boolean permitsContributionIncorporation() {
		return context == Context.COORDINATOR;
	}

	/**
	 * Reports context permission to return the selected assignment's Contribution.
	 * Existing publication and saved-work checks remain mandatory.
	 *
	 * @return true only in selected active contributor context
	 */
	public boolean permitsContributionReturn() {
		return context == Context.CONTRIBUTOR;
	}

	/**
	 * Reports context permission for HTML, SCORM, examination output and Exam
	 * Builder.
	 *
	 * @return true in ordinary Coordinator or HoD context
	 */
	public boolean permitsOutput() {
		return context == Context.COORDINATOR || context == Context.HOD;
	}

	/**
	 * Selects visible Questions without changing their order or editing authority.
	 *
	 * @param questions candidates from persistence
	 * @return immutable visible Questions in input order
	 * @throws NullPointerException if the list or a Question is null
	 */
	public List<Question> selectQuestions(List<Question> questions) {
		Objects.requireNonNull(questions, "questions");
		return questions.stream().map(question -> Objects.requireNonNull(question, "questions contains null"))
				.filter(this::includes).toList();
	}

	/** Operational context, never a permanent user role. */
	public enum Context {
		/** Independently authoritative local Subject. */
		COORDINATOR,
		/** Independently imported read-only Subject. */
		HOD,
		/** Selected active Work Assignment, overriding ordinary Subject authority. */
		CONTRIBUTOR,
		/** Retained assignment content with no independent ordinary authority. */
		ASSIGNMENT_ONLY
	}
}
