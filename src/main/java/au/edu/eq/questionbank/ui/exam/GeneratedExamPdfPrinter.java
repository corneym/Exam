package au.edu.eq.questionbank.ui.exam;

import java.awt.GraphicsEnvironment;
import java.awt.print.Pageable;
import java.awt.print.PrinterException;
import java.awt.print.PrinterJob;
import java.io.IOException;
import java.lang.reflect.InvocationTargetException;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

import javax.swing.SwingUtilities;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.printing.PDFPageable;

/**
 * Prints generated examination PDFs using their original PDF page dimensions,
 * content and orientation.
 *
 * <p>
 * PDF loading and print submission occur outside the JavaFX application thread.
 * The native print dialog is displayed through the AWT event-dispatch thread.
 */
final class GeneratedExamPdfPrinter {

	private GeneratedExamPdfPrinter() {
	}

	static boolean print(Path path) throws IOException, PrinterException, InterruptedException {
		return print(path, GeneratedExamPdfPrinter::submit);
	}

	static boolean print(Path path, Runnable authority) throws IOException, PrinterException, InterruptedException {
		authority.run();
		return print(path, (pages, name) -> submit(pages, name, authority));
	}

	static boolean print(Path path, PrintRequest request) throws IOException, PrinterException, InterruptedException {
		Objects.requireNonNull(path, "path");
		Objects.requireNonNull(request, "request");
		if (!Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS)) {
			throw new IOException("The generated PDF is no longer available: " + path);
		}

		// Keep a separate PDFBox document open until the
		// entire print request has completed or been cancelled.
		// Do not share the preview workspace's rendering session.
		try (PDDocument document = Loader.loadPDF(path.toFile())) {
			if (document.getNumberOfPages() == 0) {
				throw new IOException("The selected PDF contains no pages.");
			}

			// PDFPageable retains the original physical page
			// dimensions, including mixed page orientations.
			Pageable pages = new PDFPageable(document);
			return request.submit(pages, path.getFileName().toString());
		}
	}

	private static boolean submit(Pageable pages, String jobName) throws PrinterException, InterruptedException {
		return submit(pages, jobName, () -> {
		});
	}

	private static boolean submit(Pageable pages, String jobName, Runnable authority)
			throws PrinterException, InterruptedException {
		if (GraphicsEnvironment.isHeadless()) {
			throw new PrinterException("Printing is unavailable in a headless environment.");
		}
		if (PrinterJob.lookupPrintServices().length == 0) {
			throw new PrinterException("No compatible printers are available.");
		}
		PrinterJob job = PrinterJob.getPrinterJob();
		job.setJobName(jobName);
		job.setPageable(pages);
		AtomicBoolean accepted = new AtomicBoolean();
		try {

			// The native print dialog belongs to AWT.
			// Keep JavaFX available for application event processing.
			if (SwingUtilities.isEventDispatchThread()) {
				accepted.set(job.printDialog());
			} else {
				SwingUtilities.invokeAndWait(() -> accepted.set(job.printDialog()));
			}
		} catch (InvocationTargetException failure) {
			Throwable cause = failure.getCause();
			PrinterException printingFailure = new PrinterException("Cannot open the print dialog: "
					+ Objects.toString(cause.getMessage(), cause.getClass().getSimpleName()));
			printingFailure.initCause(cause);
			throw printingFailure;
		}
		if (!accepted.get()) {
			return false;
		}

		// Submit the original PDF pages using the printer
		// and settings chosen in the print dialog.
		authority.run();
		job.print();
		return true;
	}

	@FunctionalInterface
	interface PrintRequest {

		boolean submit(Pageable pages, String jobName) throws PrinterException, InterruptedException;
	}
}
