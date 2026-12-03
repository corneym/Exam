package au.edu.eq.questionbank.output.revision;

import java.io.IOException;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Objects;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;

import au.edu.eq.questionbank.pdf.PrintableRevisionWriter;
import au.edu.eq.questionbank.service.revision.RevisionCorpus;
import au.edu.eq.questionbank.service.revision.RevisionCorpusBuilder;
import au.edu.eq.questionbank.service.revision.RevisionCorpusScope;
import au.edu.eq.questionbank.service.revision.RevisionPresentationPlan;
import au.edu.eq.questionbank.service.revision.RevisionPresentationPlanner;
import au.edu.eq.questionbank.service.workpackage.ContributorCorpusScope;

/**
 * Generates and publishes printable revision PDFs using the common revision
 * corpus eligibility and presentation policies.
 * <p>
 * Output is completed and reopened for verification in a temporary sibling file
 * before publication. Authority and mock reservations are revalidated
 * immediately before exposing the result.
 */
public final class RevisionPdfExportService {

	private final RevisionCorpusBuilder corpusBuilder;
	private final RevisionCorpusScope corpusScope = new RevisionCorpusScope();
	private final RevisionPresentationPlanner presentationPlanner = new RevisionPresentationPlanner();
	private final PrintableRevisionWriter writer;

	/**
	 * Creates a PDF exporter using the common corpus builder.
	 *
	 * @param corpusBuilder revision corpus and eligibility provider
	 * @param writer        printable revision renderer
	 * @throws NullPointerException if either dependency is null
	 */
	public RevisionPdfExportService(RevisionCorpusBuilder corpusBuilder, PrintableRevisionWriter writer) {
		this.corpusBuilder = Objects.requireNonNull(corpusBuilder, "corpusBuilder");
		this.writer = Objects.requireNonNull(writer, "writer");
	}

	/**
	 * Generates a printable revision PDF without progress notifications.
	 *
	 * @param request requested export
	 * @return successfully published PDF result
	 * @throws IOException              if generation or publication fails
	 * @throws IllegalStateException    if output authority or eligibility is
	 *                                  unavailable or changes during generation
	 * @throws IllegalArgumentException if the curriculum scope or grouping is
	 *                                  invalid
	 * @throws NullPointerException     if request is null
	 */
	public RevisionPdfExportResult export(RevisionPdfExportRequest request) throws IOException {
		return export(request, (_, _, _) -> {
		});
	}

	/**
	 * Generates, validates and publishes a printable revision PDF. Existing
	 * destination files are not deliberately replaced.
	 *
	 * @param request  requested Subject, destination, grouping and curriculum scope
	 * @param progress synchronous progress listener
	 * @return successfully published PDF result
	 * @throws IOException              if generation, validation or publication
	 *                                  fails
	 * @throws IllegalStateException    if output authority or eligibility is
	 *                                  unavailable or changes during generation
	 * @throws IllegalArgumentException if the curriculum scope or grouping is
	 *                                  invalid
	 * @throws NullPointerException     if either argument is null
	 */
	public RevisionPdfExportResult export(RevisionPdfExportRequest request, RevisionExportProgressListener progress)
			throws IOException {
		Objects.requireNonNull(request, "request");
		Objects.requireNonNull(progress, "progress");

		ContributorCorpusScope authority = corpusBuilder.requireOutputScope(request.subject());

		Path destination = request.destination().toAbsolutePath().normalize();
		validateDestination(destination);

		progress.update("Building revision corpus...", 0, 0);
		RevisionCorpus fullCorpus = corpusBuilder.build(request.subject());
		RevisionCorpus corpus = corpusScope.selectCurriculumNodes(fullCorpus, request.selectedCurriculumNodeIds());

		if (corpus.getStatistics().getRenderableQuestions() == 0) {
			throw new IOException("No eligible renderable Questions remain in the selected curriculum");
		}

		progress.update("Planning revision presentation...", 0, 0);
		RevisionPresentationPlan plan = presentationPlanner.plan(corpus, request.groupingMode());

		Files.createDirectories(destination.getParent());
		Path staging = Files.createTempFile(destination.getParent(), ".revision-", ".staging.pdf");

		try {
			int pageCount;

			try (PDDocument document = new PDDocument()) {
				writer.write(document, plan, progress);
				pageCount = document.getNumberOfPages();
				document.save(staging.toFile());
			}

			// Reopening verifies the completed document rather than assuming
			// that successful rendering alone produced a readable PDF.
			progress.update("Validating revision PDF...", 0, 0);
			try (PDDocument verified = Loader.loadPDF(staging.toFile())) {
				if (pageCount == 0 || verified.getNumberOfPages() != pageCount) {
					throw new IOException("Generated revision PDF has an invalid page count");
				}
			}

			progress.update("Publishing revision PDF...", 0, 0);

			if (Thread.currentThread().isInterrupted()) {
				throw new IOException("Revision PDF generation was interrupted");
			}

			if (!authority.equals(corpusBuilder.requireOutputScope(request.subject()))) {
				throw new IOException("Corpus authority changed during revision PDF generation. Retry the export.");
			}

			corpusBuilder.requireUnchangedMockReservations(request.subject(), corpus.getStatistics());

			// Do not request replacement or an atomic move whose provider
			// semantics might allow an existing target to be overwritten.
			validateDestination(destination);
			Files.move(staging, destination);

			return new RevisionPdfExportResult(destination, corpus.getStatistics(), pageCount);
		} finally {
			Files.deleteIfExists(staging);
		}
	}

	private void validateDestination(Path destination) throws IOException {
		if (destination.getParent() == null || destination.getFileName() == null
				|| !destination.getFileName().toString().toLowerCase(Locale.ROOT).endsWith(".pdf")) {
			throw new IOException("Revision PDF destination must name a PDF file");
		}

		if (Files.exists(destination, LinkOption.NOFOLLOW_LINKS)) {
			throw new FileAlreadyExistsException(destination.toString());
		}
	}
}
