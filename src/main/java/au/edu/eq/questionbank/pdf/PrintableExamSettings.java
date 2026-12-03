package au.edu.eq.questionbank.pdf;

import java.util.List;

/**
 * User-supplied metadata for a generated mock examination.
 *
 * @param subject                assessment subject
 * @param year                   mock assessment year
 * @param paperOnePerusalMinutes Paper 1 perusal time
 * @param paperOneWorkingMinutes Paper 1 working time
 * @param paperTwoPerusalMinutes Paper 2 perusal time
 * @param paperTwoWorkingMinutes Paper 2 working time
 */
public record PrintableExamSettings(String subject, int year, int paperOnePerusalMinutes, int paperOneWorkingMinutes,
		int paperTwoPerusalMinutes, int paperTwoWorkingMinutes) {

	/**
	 * Creates validated examination metadata.
	 *
	 * @param subject                assessment subject
	 * @param year                   mock assessment year
	 * @param paperOnePerusalMinutes Paper 1 perusal time
	 * @param paperOneWorkingMinutes Paper 1 working time
	 * @param paperTwoPerusalMinutes Paper 2 perusal time
	 * @param paperTwoWorkingMinutes Paper 2 working time
	 * @throws IllegalArgumentException if the subject, year or examination times
	 *                                  are invalid
	 */
	public PrintableExamSettings {
		if (subject == null || subject.isBlank()) {
			throw new IllegalArgumentException("Assessment subject is required.");
		}
		if (year < 1) {
			throw new IllegalArgumentException("Assessment year must be positive.");
		}
		if (paperOnePerusalMinutes < 0 || paperTwoPerusalMinutes < 0 || paperOneWorkingMinutes < 1
				|| paperTwoWorkingMinutes < 1) {
			throw new IllegalArgumentException("Invalid examination times.");
		}
		subject = subject.trim();
	}

	/**
	 * Returns the descriptive filename for a generated examination PDF.
	 *
	 * <p>
	 * Subject names are normalised for filesystem compatibility, retaining
	 * international letters, numbers, spaces, underscores and hyphens.
	 *
	 * @param documentType MCQ, Paper-1, Paper-2 or Marking-Guide
	 * @return the generated PDF filename
	 * @throws IllegalArgumentException if the document type is unsupported
	 */
	public String outputFilename(String documentType) {
		if (documentType == null || !List.of("MCQ", "Paper-1", "Paper-2", "Marking-Guide").contains(documentType)) {
			throw new IllegalArgumentException("Unsupported examination document type: " + documentType);
		}

		// Apply the same subject-name normalisation used for
		// examination output directories.
		String subjectName = subject.replaceAll("[^\\p{L}\\p{N} _-]+", "_").replaceAll("\\s+", " ").strip();
		if (subjectName.isBlank()) {
			subjectName = "Examination";
		}

		// Limit filename length without splitting Unicode characters.
		if (subjectName.codePointCount(0, subjectName.length()) > 60) {
			subjectName = subjectName.substring(0, subjectName.offsetByCodePoints(0, 60)).strip();
		}
		return "%s-%d-Mock-%s.pdf".formatted(subjectName, year, documentType);
	}
}
