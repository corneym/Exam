package au.edu.eq.questionbank.service.audit;

/**
 * Reports MCQ explanation-region coverage for one booklet.
 * <p>
 * Explanation coverage is independent of ordinary A-D Answer completeness. It
 * becomes required Exam-completion work when the booklet's assigned AnswerFile
 * explicitly declares that explanation material exists.
 *
 * @param explanationCapable       whether the booklet's assigned AnswerFile
 *                                 declares that it contains explanations
 * @param eligibleQuestionCount    all MCQs requiring explanations, regardless
 *                                 of ordinary Answer completeness
 * @param capturedExplanationCount eligible MCQs with one or more explanation
 *                                 regions already captured
 */
public record McqExplanationCoverage(boolean explanationCapable, int eligibleQuestionCount,
		int capturedExplanationCount) {

	/**
	 * Validates one immutable explanation-coverage snapshot.
	 */
	public McqExplanationCoverage {
		if (eligibleQuestionCount < 0) {
			throw new IllegalArgumentException("eligibleQuestionCount must not be negative");
		}
		if (capturedExplanationCount < 0) {
			throw new IllegalArgumentException("capturedExplanationCount must not be negative");
		}
		if (capturedExplanationCount > eligibleQuestionCount) {
			throw new IllegalArgumentException("capturedExplanationCount cannot exceed eligibleQuestionCount");
		}
		if (!explanationCapable && (eligibleQuestionCount != 0 || capturedExplanationCount != 0)) {
			throw new IllegalArgumentException("Non-explanation-capable booklets cannot report explanation candidates");
		}
	}

	/**
	 * Returns eligible MCQs that do not yet have captured explanation regions.
	 *
	 * @return outstanding required explanation count
	 */
	public int missingExplanationCount() {
		return eligibleQuestionCount - capturedExplanationCount;
	}
}
