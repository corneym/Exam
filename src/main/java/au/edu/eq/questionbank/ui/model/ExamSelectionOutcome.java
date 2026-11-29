package au.edu.eq.questionbank.ui.model;

import java.util.List;
import java.util.Objects;

import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.ui.model.RandomExamSelectionEngine.SearchResult;

/**
 * Represents an explicitly accepted examination selection.
 *
 * <p>
 * Manual selections apply to one examination section. Generated selections
 * describe a complete candidate examination.
 *
 * <p>
 * Neither outcome independently modifies a draft or creates annual Question
 * reservations.
 */
public sealed interface ExamSelectionOutcome permits ExamSelectionOutcome.Manual, ExamSelectionOutcome.Generated {

	/**
	 * Represents manually selected Questions for one section.
	 *
	 * @param questions immutable selected Question records
	 */
	record Manual(List<Question> questions) implements ExamSelectionOutcome {

		/**
		 * Creates an immutable manual selection.
		 *
		 * @param questions selected Question records
		 * @throws NullPointerException     if the list or a Question is null
		 * @throws IllegalArgumentException if the selection is empty
		 */
		public Manual {
			questions = List.copyOf(questions);
			if (questions.isEmpty()) {
				throw new IllegalArgumentException("The manual selection is empty.");
			}
		}
	}

	/**
	 * Represents an accepted generated examination candidate.
	 *
	 * <p>
	 * The candidate may be a non-compliant best-effort result. Its acceptance
	 * remains subject to draft validation and any required confirmation.
	 *
	 * @param request configuration used to generate the candidate
	 * @param result  generated whole-Question selections
	 */
	record Generated(RandomExamSelectionRequest request, SearchResult result) implements ExamSelectionOutcome {

		/**
		 * Creates a generated selection outcome.
		 *
		 * @param request generation configuration
		 * @param result  generated candidate
		 * @throws NullPointerException     if either argument is null
		 * @throws IllegalArgumentException if the candidate is empty or contains
		 *                                  Questions in an excluded section
		 */
		public Generated {
			Objects.requireNonNull(request, "request");
			Objects.requireNonNull(result, "result");
			if (result.wholeQuestionCount() == 0) {
				throw new IllegalArgumentException("An empty candidate cannot be accepted.");
			}
			for (ExamBuilderDraft.Section section : ExamBuilderDraft.Section.values()) {
				if (request.targetMarks(section) == 0 && !result.candidates(section).isEmpty()) {
					throw new IllegalArgumentException("The candidate contains Questions " + "in an excluded section.");
				}
			}
		}
	}
}
