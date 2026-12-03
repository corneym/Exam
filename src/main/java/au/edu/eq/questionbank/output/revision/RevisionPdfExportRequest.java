package au.edu.eq.questionbank.output.revision;

import java.nio.file.Path;
import java.util.Objects;
import java.util.Set;

import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.service.revision.RevisionGroupingMode;

/**
 * Immutable configuration for generating a printable revision PDF.
 *
 * @param subject                   authoritative Working Subject
 * @param destination               destination PDF file
 * @param groupingMode              presentation grouping
 * @param selectedCurriculumNodeIds selected Unit, Topic or Subtopic identifiers
 */
public record RevisionPdfExportRequest(Subject subject, Path destination, RevisionGroupingMode groupingMode,
		Set<Long> selectedCurriculumNodeIds) {

	/**
	 * Creates a request with a non-empty, defensively copied curriculum selection.
	 *
	 * @param subject                   authoritative Working Subject
	 * @param destination               destination PDF file
	 * @param groupingMode              requested presentation grouping
	 * @param selectedCurriculumNodeIds curriculum branches to include
	 * @throws NullPointerException     if an argument or selection identifier is
	 *                                  null
	 * @throws IllegalArgumentException if the selection is empty or contains a
	 *                                  non-positive identifier
	 */
	public RevisionPdfExportRequest {
		Objects.requireNonNull(subject, "subject");
		Objects.requireNonNull(destination, "destination");
		Objects.requireNonNull(groupingMode, "groupingMode");
		selectedCurriculumNodeIds = Set.copyOf(selectedCurriculumNodeIds);

		if (selectedCurriculumNodeIds.isEmpty() || selectedCurriculumNodeIds.stream().anyMatch(id -> id < 1)) {
			throw new IllegalArgumentException("Select at least one valid curriculum branch");
		}
	}
}