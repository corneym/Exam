package au.edu.eq.questionbank.service.revision;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;

/**
 * Completeness statistics for one revision corpus.
 * <p>
 * Placement count may exceed unique-question count when one stored question is
 * legitimately applicable to more than one current curriculum node.
 */
public final class RevisionCorpusStatistics {

	// Corpus completeness and placement counts.
	private final int applicablePlacements;
	private final int missingQuestionRegionQuestions;
	private final int questionsWithAnswers;
	private final int questionsWithoutAnswers;
	private final int renderableQuestions;
	private final int sharedContextReviewQuestions;
	private final int uniqueApplicableQuestions;
	private final Set<Long> mockReservationSnapshot;
	private final Map<Long, Set<Long>> mockReservationWithheldByNode;

	RevisionCorpusStatistics(int applicablePlacements, int uniqueApplicableQuestions, int renderableQuestions,
			int missingQuestionRegionQuestions, int questionsWithAnswers, int questionsWithoutAnswers,
			int sharedContextReviewQuestions) {
		this(applicablePlacements, uniqueApplicableQuestions, renderableQuestions, missingQuestionRegionQuestions,
				questionsWithAnswers, questionsWithoutAnswers, sharedContextReviewQuestions, Set.of(), Map.of());
	}

	RevisionCorpusStatistics(int applicablePlacements, int uniqueApplicableQuestions, int renderableQuestions,
			int missingQuestionRegionQuestions, int questionsWithAnswers, int questionsWithoutAnswers,
			int sharedContextReviewQuestions, Set<Long> mockReservationSnapshot,
			Map<Long, Set<Long>> mockReservationWithheldByNode) {
		if (applicablePlacements < 0 || uniqueApplicableQuestions < 0 || renderableQuestions < 0
				|| missingQuestionRegionQuestions < 0 || questionsWithAnswers < 0 || questionsWithoutAnswers < 0
				|| sharedContextReviewQuestions < 0) {
			throw new IllegalArgumentException("Corpus statistics must not be negative");
		}
		if (renderableQuestions + missingQuestionRegionQuestions != uniqueApplicableQuestions) {
			throw new IllegalArgumentException(
					"Renderable and missing-region counts must equal unique applicable questions");
		}
		if (questionsWithAnswers + questionsWithoutAnswers != uniqueApplicableQuestions) {
			throw new IllegalArgumentException("Answer counts must equal unique applicable questions");
		}
		this.applicablePlacements = applicablePlacements;
		this.uniqueApplicableQuestions = uniqueApplicableQuestions;
		this.renderableQuestions = renderableQuestions;
		this.missingQuestionRegionQuestions = missingQuestionRegionQuestions;
		this.questionsWithAnswers = questionsWithAnswers;
		this.questionsWithoutAnswers = questionsWithoutAnswers;
		this.sharedContextReviewQuestions = sharedContextReviewQuestions;
		this.mockReservationSnapshot = Set.copyOf(mockReservationSnapshot);

		// Retain withheld identities at their actual curriculum placement.
		Map<Long, Set<Long>> immutableWithheld = new HashMap<>();
		mockReservationWithheldByNode
				.forEach((nodeId, questionIds) -> immutableWithheld.put(nodeId, Set.copyOf(questionIds)));
		this.mockReservationWithheldByNode = Map.copyOf(immutableWithheld);
	}

	/**
	 * Counts question assignments across current curriculum nodes.
	 *
	 * @return placement count, including repeated questions in distinct buckets
	 */
	public int getApplicablePlacements() {
		return applicablePlacements;
	}

	/**
	 * Counts unique applicable questions with no captured source regions.
	 *
	 * @return non-renderable question count
	 */
	public int getMissingQuestionRegionQuestions() {
		return missingQuestionRegionQuestions;
	}

	/**
	 * Counts distinct otherwise-applicable Questions withheld because of current
	 * annual mock examination reservations, including protected multipart and
	 * Shared Context relationships.
	 * <p>
	 * Questions applicable to multiple curriculum placements within the selected
	 * scope are counted only once.
	 *
	 * @return unique withheld Question count
	 */
	public int getMockReservationWithheldQuestions() {
		return Math.toIntExact(mockReservationWithheldByNode.values().stream().flatMap(Set::stream).distinct().count());
	}

	/**
	 * Counts unique applicable questions with an associated answer.
	 *
	 * @return question count with text or region answers
	 */
	public int getQuestionsWithAnswers() {
		return questionsWithAnswers;
	}

	/**
	 * Counts unique applicable questions without an associated answer.
	 *
	 * @return question count lacking answers
	 */
	public int getQuestionsWithoutAnswers() {
		return questionsWithoutAnswers;
	}

	/**
	 * Counts unique applicable questions with captured source regions.
	 *
	 * @return renderable question count
	 */
	public int getRenderableQuestions() {
		return renderableQuestions;
	}

	/**
	 * Counts unique questions carrying the historical legacy shared context hint.
	 * This count does not subtract questions whose shared context is now linked.
	 *
	 * @return the number of questions with legacy shared context evidence
	 */
	public int getSharedContextReviewQuestions() {
		return sharedContextReviewQuestions;
	}

	/**
	 * Counts distinct stored questions across all corpus placements.
	 *
	 * @return unique applicable question count
	 */
	public int getUniqueApplicableQuestions() {
		return uniqueApplicableQuestions;
	}

	Set<Long> mockReservationSnapshot() {
		return mockReservationSnapshot;
	}

	Map<Long, Set<Long>> mockReservationWithheldByNode() {
		return mockReservationWithheldByNode;
	}
}
