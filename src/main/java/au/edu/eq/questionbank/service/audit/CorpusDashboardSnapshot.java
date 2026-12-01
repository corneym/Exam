package au.edu.eq.questionbank.service.audit;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.service.curriculum.CurriculumMappingCoverage;

/**
 * Immutable collection snapshot prepared for Dashboard publication. Assignment
 * identities describe the loaded scope; callers must still reject stale results
 * and recheck authority before publishing or performing protected operations.
 *
 * @param examStatuses                scoped Exam audit results in presentation
 *                                    order
 * @param questions                   scoped Questions in repository order
 * @param mappingCoverages            historical-to-current curriculum coverage
 * @param curriculumAvailable         whether any curriculum version exists
 * @param reviewedBookletIds          Booklets with confirmed applicability
 *                                    review
 * @param coordinatorExamLocks        assigned Exams and their contributor names
 * @param importedSubject             whether the Subject has imported authority
 * @param installedContributorSubject whether an assignment is installed for the
 *                                    Subject
 * @param assignmentId                active assignment, or null outside
 *                                    contributor scope
 * @param baselineQuestionIds         issued Question IDs protected from general
 *                                    editing
 * @param baselineAnswerIds           issued Answer IDs protected from general
 *                                    editing
 * @param removableAssignmentId       assignment proven unchanged, or null when
 *                                    unavailable
 */
public record CorpusDashboardSnapshot(List<ExamCorpusStatus> examStatuses, List<Question> questions,
		List<CurriculumMappingCoverage> mappingCoverages, boolean curriculumAvailable, Set<Long> reviewedBookletIds,
		Map<Long, String> coordinatorExamLocks, boolean importedSubject, boolean installedContributorSubject,
		UUID assignmentId, Set<Long> baselineQuestionIds, Set<Long> baselineAnswerIds, UUID removableAssignmentId) {

	/**
	 * Copies all collection components and checks assignment removal scope.
	 *
	 * @throws NullPointerException     if a collection or collection element is
	 *                                  null
	 * @throws IllegalArgumentException if removal refers to another assignment
	 */
	public CorpusDashboardSnapshot {
		Objects.requireNonNull(examStatuses, "examStatuses");
		Objects.requireNonNull(questions, "questions");
		Objects.requireNonNull(mappingCoverages, "mappingCoverages");
		Objects.requireNonNull(reviewedBookletIds, "reviewedBookletIds");
		Objects.requireNonNull(coordinatorExamLocks, "coordinatorExamLocks");
		examStatuses = List.copyOf(examStatuses);
		questions = List.copyOf(questions);
		mappingCoverages = List.copyOf(mappingCoverages);
		reviewedBookletIds = Set.copyOf(reviewedBookletIds);
		coordinatorExamLocks = Map.copyOf(coordinatorExamLocks);
		baselineQuestionIds = Set.copyOf(Objects.requireNonNull(baselineQuestionIds, "baselineQuestionIds"));
		baselineAnswerIds = Set.copyOf(Objects.requireNonNull(baselineAnswerIds, "baselineAnswerIds"));
		if (removableAssignmentId != null && !removableAssignmentId.equals(assignmentId)) {
			throw new IllegalArgumentException("Removal eligibility does not match assignment scope.");
		}
	}
}
