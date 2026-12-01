package au.edu.eq.questionbank.service.workpackage;

import java.util.List;
import java.util.Objects;

import com.fasterxml.jackson.databind.node.ObjectNode;

/**
 * Recognises initial content capture on an issued, empty Question while keeping
 * every coordinator-owned scalar and relationship unchanged. Used both at the
 * local persistence boundary and when validating a returned Contribution.
 */
public final class AssignedQuestionCompletion {

	private AssignedQuestionCompletion() {
	}

	/**
	 * Checks whether the only change is filling previously empty Question content.
	 * Existing content cannot be replaced, and source recapture is not authorised.
	 * Graph, region and asset validity must also be checked by the caller.
	 *
	 * @param original immutable issued Question
	 * @param proposed completed Question in the same identity namespace
	 * @return true for initial content completion with all other values preserved
	 * @throws NullPointerException if either record is null
	 */
	public static boolean permits(ExchangeRecord original, ExchangeRecord proposed) {
		Objects.requireNonNull(original, "original");
		Objects.requireNonNull(proposed, "proposed");
		if (!original.recordType().equals("QUESTION") || !proposed.recordType().equals("QUESTION")
				|| !original.recordId().equals(proposed.recordId()) || original.revisionId() == null
				|| proposed.revisionId() == null || original.revisionId().equals(proposed.revisionId())) {
			return false;
		}
		ObjectNode before = (ObjectNode) original.values();
		ObjectNode after = (ObjectNode) proposed.values();
		if (before.path("source_capture_required").asInt(-1) != 0 || after.path("question_content_parts").isEmpty()) {
			return false;
		}
		for (String field : List.of("question_regions", "question_images", "question_content_parts")) {
			if (!before.path(field).isArray() || !before.path(field).isEmpty() || !after.path(field).isArray()) {
				return false;
			}
			before.remove(field);
			after.remove(field);
		}
		return before.equals(after);
	}
}
