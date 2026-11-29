package au.edu.eq.questionbank.ui.exam;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.print.PageFormat;
import java.awt.print.PrinterException;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class GeneratedExamPdfPrinterTest {

	@TempDir
	Path tempDirectory;

	@Test
	void cancellationDoesNotSubmitOrRetainTheDocument() throws Exception {
		Path file = createMixedOrientationPdf();
		byte[] original = Files.readAllBytes(file);
		AtomicInteger requests = new AtomicInteger();
		boolean result = GeneratedExamPdfPrinter.print(file, (pages, _) -> {
			requests.incrementAndGet();
			assertEquals(2, pages.getNumberOfPages());

			// Simulate cancellation at the print boundary.
			return false;
		});
		assertFalse(result);
		assertEquals(1, requests.get());
		assertArrayEquals(original, Files.readAllBytes(file));
		Files.delete(file);
		assertFalse(Files.exists(file));
	}

	@Test
	void preservesPageCountDimensionsAndMixedOrientations() throws Exception {
		Path file = createMixedOrientationPdf();
		AtomicBoolean submitted = new AtomicBoolean();
		boolean result = GeneratedExamPdfPrinter.print(file, (pages, jobName) -> {
			assertEquals("Marking Guide.pdf", jobName);
			assertEquals(2, pages.getNumberOfPages());
			PageFormat portrait = pages.getPageFormat(0);
			PageFormat landscape = pages.getPageFormat(1);
			assertTrue(portrait.getHeight() > portrait.getWidth());
			assertTrue(landscape.getWidth() > landscape.getHeight());
			assertEquals(PDRectangle.A4.getWidth(), portrait.getWidth(), 0.1);
			assertEquals(PDRectangle.A4.getHeight(), portrait.getHeight(), 0.1);
			assertEquals(PDRectangle.A4.getHeight(), landscape.getWidth(), 0.1);
			assertEquals(PDRectangle.A4.getWidth(), landscape.getHeight(), 0.1);
			submitted.set(true);
			return true;
		});
		assertTrue(result);
		assertTrue(submitted.get());

		// The PDF document must no longer be held open
		// once the print request has completed.
		Path renamed = tempDirectory.resolve("completed.pdf");
		Files.move(file, renamed);
		assertTrue(Files.isRegularFile(renamed));
	}

	@Test
	void printFailureReleasesThePdfDocument() throws Exception {
		Path file = createMixedOrientationPdf();
		PrinterException injected = new PrinterException("Injected printer failure");
		PrinterException failure = assertThrows(PrinterException.class,
				() -> GeneratedExamPdfPrinter.print(file, (_, _) -> {
					throw injected;
				}));
		assertSame(injected, failure);

		// Failure must release the PDFBox document just
		// as successful printing and cancellation do.
		Path renamed = tempDirectory.resolve("after-failure.pdf");
		Files.move(file, renamed);
		assertTrue(Files.isRegularFile(renamed));
	}

	@Test
	void rejectsMissingAndInvalidPdfFilesBeforePrinting() throws Exception {
		Path missing = tempDirectory.resolve("missing.pdf");
		assertThrows(IOException.class, () -> GeneratedExamPdfPrinter.print(missing, (_, _) -> {
			throw new AssertionError("Missing files must not reach printing.");
		}));
		Path invalid = tempDirectory.resolve("invalid.pdf");
		Files.writeString(invalid, "Not a PDF document.");
		assertThrows(IOException.class, () -> GeneratedExamPdfPrinter.print(invalid, (_, _) -> {
			throw new AssertionError("Invalid files must not reach printing.");
		}));
	}

	private Path createMixedOrientationPdf() throws IOException {
		Path file = tempDirectory.resolve("Marking Guide.pdf");
		try (PDDocument document = new PDDocument()) {
			document.addPage(new PDPage(PDRectangle.A4));
			document.addPage(new PDPage(new PDRectangle(PDRectangle.A4.getHeight(), PDRectangle.A4.getWidth())));
			document.save(file.toFile());
		}
		return file;
	}
}
