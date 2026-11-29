package au.edu.eq.questionbank.service.workpackage;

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
 * @param subjectId      positive Working Subject identity
 * @param context        resolved operational context
 * @param assignmentId   selected active assignment, or null in ordinary context
 * @param visibleExamIds exact visible Exam identities, defensively copied
 */
public record ContributorCorpusScope(long subjectId, Context context, UUID assignmentId, Set<Long> visibleExamIds) {

	/**
	 * Validates and defensively copies the scope.
	 *
	 * @throws NullPointerException     if context, the set or any Exam ID is null
	 * @throws IllegalArgumentException if identities or context are inconsistent
	 */
	public ContributorCorpusScope {
		Objects.requireNonNull(context, "context");
		visibleExamIds = Set.copyOf(visibleExamIds);
		if (subjectId < 1 || visibleExamIds.stream().anyMatch(id -> id < 1)
				|| (context == Context.CONTRIBUTOR) != (assignmentId != null)
				|| (context == Context.CONTRIBUTOR && visibleExamIds.size() != 1)
				|| (context == Context.ASSIGNMENT_ONLY && !visibleExamIds.isEmpty())) {
			throw new IllegalArgumentException("Inconsistent contributor corpus scope");
		}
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
		return questions.stream().filter(question -> includes(question.getExam())).toList();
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
