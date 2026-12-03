package au.edu.eq.questionbank.output.scorm;

import java.nio.file.Path;
import java.util.Objects;
import java.util.Set;

import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.service.revision.RevisionGroupingMode;

/**
 * Immutable configuration for packaging revision content as SCORM 1.2.
 * <p>
 * Grouping and curriculum branch selection are optional and are passed through
 * to the shared revision export pipeline.
 */
public final class ScormExportRequest {

	private final Path destination;
	private final RevisionGroupingMode groupingMode;
	private final Set<Long> selectedCurriculumNodeIds;
	private final Subject subject;

	/**
	 * Creates a request using automatic grouping and the complete revision corpus.
	 *
	 * @param subject     subject whose current revision corpus will be packaged
	 * @param destination destination ZIP file to create
	 */
	public ScormExportRequest(Subject subject, Path destination) {
		this(subject, destination, null, null);
	}

	/**
	 * Creates a request for the complete corpus using explicit grouping.
	 *
	 * @param subject      subject whose current revision corpus will be packaged
	 * @param destination  destination ZIP file to create
	 * @param groupingMode grouping mode to use
	 */
	public ScormExportRequest(Subject subject, Path destination, RevisionGroupingMode groupingMode) {
		this(subject, destination, groupingMode, null);
	}

	/**
	 * Creates a fully configured request.
	 *
	 * @param subject                   subject whose current revision corpus will
	 *                                  be packaged
	 * @param destination               destination ZIP file to create
	 * @param groupingMode              explicit grouping, or null for automatic
	 *                                  grouping
	 * @param selectedCurriculumNodeIds selected Unit, Topic or Subtopic
	 *                                  identifiers, or null for the complete corpus
	 * @throws NullPointerException     if subject, destination or a supplied
	 *                                  identifier is null
	 * @throws IllegalArgumentException if the selection is empty or contains a
	 *                                  non-positive identifier
	 */
	public ScormExportRequest(Subject subject, Path destination, RevisionGroupingMode groupingMode,
			Set<Long> selectedCurriculumNodeIds) {
		this.subject = Objects.requireNonNull(subject, "subject");
		this.destination = Objects.requireNonNull(destination, "destination");
		this.groupingMode = groupingMode;
		if (selectedCurriculumNodeIds == null) {
			this.selectedCurriculumNodeIds = null;
		} else {
			Set<Long> selection = Set.copyOf(selectedCurriculumNodeIds);
			if (selection.isEmpty() || selection.stream().anyMatch(id -> id < 1)) {
				throw new IllegalArgumentException("Select at least one valid curriculum branch");
			}
			this.selectedCurriculumNodeIds = selection;
		}
	}

	/**
	 * Returns the destination SCORM ZIP file.
	 *
	 * @return export destination
	 */
	public Path getDestination() {
		return destination;
	}

	/**
	 * Returns the explicitly requested grouping mode.
	 *
	 * @return explicit grouping mode
	 * @throws IllegalStateException if this request uses automatic grouping
	 */
	public RevisionGroupingMode getGroupingMode() {
		if (groupingMode == null) {
			throw new IllegalStateException("SCORM export request does not specify a grouping mode");
		}
		return groupingMode;
	}

	/**
	 * Returns the explicitly selected curriculum branch identifiers.
	 *
	 * @return immutable selected Unit, Topic or Subtopic identifiers
	 * @throws IllegalStateException if the request includes the complete corpus
	 */
	public Set<Long> getSelectedCurriculumNodeIds() {
		if (!hasCurriculumSelection()) {
			throw new IllegalStateException("SCORM export request does not specify a curriculum selection");
		}
		return selectedCurriculumNodeIds;
	}

	/**
	 * Returns the subject to export.
	 *
	 * @return export subject
	 */
	public Subject getSubject() {
		return subject;
	}

	/**
	 * Returns whether the request restricts the curriculum scope.
	 *
	 * @return true when a selection is explicitly supplied
	 */
	public boolean hasCurriculumSelection() {
		return selectedCurriculumNodeIds != null;
	}

	/**
	 * Returns whether grouping was selected explicitly.
	 *
	 * @return true when an explicit grouping mode is supplied
	 */
	public boolean hasGroupingMode() {
		return groupingMode != null;
	}
}
