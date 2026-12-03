package au.edu.eq.questionbank.output.revision;

import java.nio.file.Path;
import java.util.Objects;

import au.edu.eq.questionbank.service.revision.RevisionCorpusStatistics;

/**
 * Result of a successfully published printable revision PDF.
 *
 * @param destination published PDF file
 * @param statistics  selected corpus statistics
 * @param pageCount   number of generated PDF pages
 */
public record RevisionPdfExportResult(Path destination, RevisionCorpusStatistics statistics, int pageCount) {

	/**
	 * Creates a completed PDF export result.
	 *
	 * @param destination published PDF file
	 * @param statistics  selected corpus statistics
	 * @param pageCount   positive generated page count
	 * @throws NullPointerException     if destination or statistics is null
	 * @throws IllegalArgumentException if pageCount is not positive
	 */
	public RevisionPdfExportResult {
		Objects.requireNonNull(destination, "destination");
		Objects.requireNonNull(statistics, "statistics");
		if (pageCount < 1) {
			throw new IllegalArgumentException("A generated revision PDF must contain pages");
		}
	}
}
