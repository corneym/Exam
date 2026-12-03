package au.edu.eq.questionbank.ui.export;

import java.util.Objects;
import java.util.concurrent.CancellationException;

import au.edu.eq.questionbank.diagnostics.PerformanceOperation;
import au.edu.eq.questionbank.diagnostics.PerformanceRecorder;
import au.edu.eq.questionbank.output.revision.RevisionPdfExportRequest;
import au.edu.eq.questionbank.output.revision.RevisionPdfExportResult;
import au.edu.eq.questionbank.output.revision.RevisionPdfExportService;
import javafx.concurrent.Task;

/**
 * JavaFX background task for printable revision PDF generation. Exposes
 * progress and records correlated performance diagnostics.
 */
public final class RevisionPdfExportTask extends Task<RevisionPdfExportResult> {

	private final RevisionPdfExportService exportService;
	private final long parentOperationId;
	private final PerformanceRecorder performanceRecorder;
	private final RevisionPdfExportRequest request;

	/**
	 * Creates a PDF export task with correlated performance diagnostics.
	 *
	 * @param exportService       PDF generation service
	 * @param request             validated export configuration
	 * @param performanceRecorder application diagnostics recorder
	 * @param parentOperationId   enclosing operation identifier
	 * @throws NullPointerException if a required dependency is null
	 */
	public RevisionPdfExportTask(RevisionPdfExportService exportService, RevisionPdfExportRequest request,
			PerformanceRecorder performanceRecorder, long parentOperationId) {

		this.exportService = Objects.requireNonNull(exportService, "exportService");
		this.request = Objects.requireNonNull(request, "request");
		this.performanceRecorder = Objects.requireNonNull(performanceRecorder, "performanceRecorder");
		this.parentOperationId = parentOperationId;
	}

	@Override
	protected RevisionPdfExportResult call() throws Exception {
		try (PerformanceOperation operation = performanceRecorder.start("revision.pdf.export.work",
				parentOperationId)) {

			try {
				updateMessage("Starting PDF export...");
				updateProgress(-1, 1);

				RevisionPdfExportResult result = exportService.export(request, (message, completed, total) -> {

					if (isCancelled()) {
						throw new CancellationException("Revision PDF export cancelled");
					}

					updateMessage(message);

					if (total > 0) {
						updateProgress(completed, total);
					} else {
						updateProgress(-1, 1);
					}
				});

				operation.resultCount(result.statistics().getRenderableQuestions());

				return result;
			} catch (Exception | Error failure) {
				operation.failed();
				throw failure;
			}
		}
	}
}