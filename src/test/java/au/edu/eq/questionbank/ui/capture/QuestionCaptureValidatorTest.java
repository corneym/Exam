package au.edu.eq.questionbank.ui.capture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;

import org.junit.jupiter.api.Test;

class QuestionCaptureValidatorTest {

	@Test
	void acceptsCompleteQuestionCaptureState() {
		QuestionCaptureValidator.State state = state(true, "1", true, true, true, true, false, 1);
		assertNull(QuestionCaptureValidator.findError(state));
	}

	@Test
	void acceptsNumericQuestionCodesWithOptionalSingleLetter() {
		for (String code : List.of("1", "12", "123", "21a", "21B", "100z")) {
			assertTrue(QuestionCaptureValidator.isValidQuestionCode(code), code);
			assertNull(QuestionCaptureValidator.findError(state(true, code, true, true, true, true, false, 1)), code);
		}
	}

	@Test
	void parsesOnlyPositiveWholeNumberMarks() {

		// The shared conversion boundary must accept valid positive marks while
		// representing every invalid user entry as an absent parsed value.
		assertEquals(3, QuestionCaptureValidator.parsePositiveMarks("3"));
		assertEquals(12, QuestionCaptureValidator.parsePositiveMarks(" 12 "));
		assertNull(QuestionCaptureValidator.parsePositiveMarks(""));
		assertNull(QuestionCaptureValidator.parsePositiveMarks("0"));
		assertNull(QuestionCaptureValidator.parsePositiveMarks("-1"));
		assertNull(QuestionCaptureValidator.parsePositiveMarks("abc"));
	}

	@Test
	void rejectsInvalidQuestionCodes() {
		assertFalse(QuestionCaptureValidator.isValidQuestionCode(null));
		assertFalse(QuestionCaptureValidator.isValidQuestionCode(""));
		for (String code : List.of("`", "`21", "Q21", "a21", "21ab", "21.1", "21-a", "2a1", "-21", "21 ", " 21", "21!",
				"21é")) {
			assertFalse(QuestionCaptureValidator.isValidQuestionCode(code), code);
			assertEquals("Question numbers must contain digits followed by at most one letter.",
					QuestionCaptureValidator.findError(state(true, code, true, true, true, true, false, 1)), code);
		}
	}

	@Test
	void reportsMissingQuestionInputsInWorkflowOrder() {
		assertEquals("Set the exam details first.",
				QuestionCaptureValidator.findError(state(false, "", false, false, false, false, false, 0)));
		assertEquals("Enter a question code.",
				QuestionCaptureValidator.findError(state(true, " ", true, true, true, true, false, 1)));
		assertEquals("Select a subject.",
				QuestionCaptureValidator.findError(state(true, "1", false, false, false, false, false, 0)));
		assertEquals("Select a unit.",
				QuestionCaptureValidator.findError(state(true, "1", true, false, false, false, false, 0)));
		assertEquals("Select a topic.",
				QuestionCaptureValidator.findError(state(true, "1", true, true, false, false, false, 0)));
		assertEquals("Select a subtopic or descriptor.",
				QuestionCaptureValidator.findError(state(true, "1", true, true, true, false, false, 0)));
	}

	@Test
	void requiresAtLeastOneAcceptedContentPart() {
		QuestionCaptureValidator.State state = state(true, "1", true, true, true, true, false, 0);
		assertEquals("Add at least one question region or pasted image.", QuestionCaptureValidator.findError(state));
	}

	@Test
	void requiresPendingSelectionToBeAccepted() {
		QuestionCaptureValidator.State state = state(true, "1", true, true, true, true, true, 1);
		assertEquals("The current selection has not been added to Accepted regions.",
				QuestionCaptureValidator.findError(state));
	}

	@Test
	void requiresValidMarks() {
		assertEquals("Enter marks.", QuestionCaptureValidator
				.findError(new QuestionCaptureValidator.State(true, "1", "", true, true, true, true, false, 1)));
		assertEquals("Marks must be a positive whole number.", QuestionCaptureValidator
				.findError(new QuestionCaptureValidator.State(true, "1", "0", true, true, true, true, false, 1)));
		assertEquals("Marks must be a positive whole number.", QuestionCaptureValidator
				.findError(new QuestionCaptureValidator.State(true, "1", "abc", true, true, true, true, false, 1)));
	}

	@Test
	void retainsExistingHistoricalQuestionCode() {
		QuestionCaptureValidator.State historical = state(true, "Q21", true, true, true, true, false, 1);
		assertFalse(QuestionCaptureValidator.isValidQuestionCode("Q21"));
		assertNull(QuestionCaptureValidator.findError(historical, true));
		assertEquals("Question numbers must contain digits followed by at most one letter.",
				QuestionCaptureValidator.findError(historical, false));

		// Historical compatibility must not bypass other validation.
		assertEquals("Add at least one question region or pasted image.",
				QuestionCaptureValidator.findError(state(true, "Q21", true, true, true, true, false, 0), true));
		assertEquals("Enter a question code.",
				QuestionCaptureValidator.findError(state(true, "", true, true, true, true, false, 1), true));
	}

	private QuestionCaptureValidator.State state(boolean examSet, String questionCode, boolean subjectSelected,
			boolean unitSelected, boolean topicSelected, boolean classificationSelected,
			boolean currentSelectionPending, int acceptedRegionCount) {
		return new QuestionCaptureValidator.State(examSet, questionCode, "1", subjectSelected, unitSelected,
				topicSelected, classificationSelected, currentSelectionPending, acceptedRegionCount);
	}
}
