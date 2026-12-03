package au.edu.eq.questionbank.pdf;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Font;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import au.edu.eq.questionbank.model.Exam;
import au.edu.eq.questionbank.model.ExamBooklet;
import au.edu.eq.questionbank.model.ExamProvider;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.QuestionRegion;
import au.edu.eq.questionbank.model.QuestionResponseType;
import au.edu.eq.questionbank.model.SourceDocument;
import au.edu.eq.questionbank.model.SourceQuestion;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.model.Subtopic;
import au.edu.eq.questionbank.model.SyllabusVersion;
import au.edu.eq.questionbank.model.Topic;
import au.edu.eq.questionbank.model.Unit;
import au.edu.eq.questionbank.service.render.QuestionContentRenderer;

class RevisionPartLabelRendererTest {

	@TempDir
	Path tempDir;

	@Test
	void preservesAmbiguousLabelsInDifferentCapturedRegions() throws Exception {
		Path source = createSource("ambiguous.pdf", "(d)  Calculate.", true, 0);
		Question question = createQuestion(source, true);
		PdfStore store = new PdfStore(tempDir);
		QuestionContentRenderer renderer = new QuestionContentRenderer(store,
				new QuestionExtractor(QuestionExtractor.PRINTABLE_RENDER_DPI));
		List<QuestionExtractor.RasterFragment> original = renderer.renderQuestionBodyParts(question);
		var result = RevisionPartLabelRenderer.relabel(question, original, store, "(d)", "a)", Font.SERIF);
		assertFalse(result.replaced());
		assertEquals(2, result.fragments().size());
		assertSame(original.get(0), result.fragments().get(0));
		assertSame(original.get(1), result.fragments().get(1));
	}

	@Test
	void preservesEmbeddedAndUnsupportedLabels() throws Exception {
		PdfStore store = new PdfStore(tempDir);
		QuestionContentRenderer renderer = new QuestionContentRenderer(store,
				new QuestionExtractor(QuestionExtractor.PRINTABLE_RENDER_DPI));
		for (String text : List.of("Explain (d)  Calculate.", "(d)Calculate.")) {
			Path source = createSource("unsupported.pdf", text, false, 0);
			Question question = createQuestion(source, false);
			List<QuestionExtractor.RasterFragment> original = renderer.renderQuestionBodyParts(question);
			var result = RevisionPartLabelRenderer.relabel(question, original, store, "(d)", "a)", Font.SERIF);
			assertFalse(result.replaced());
			assertSame(original.getFirst(), result.fragments().getFirst());
		}
		Path rotated = createSource("rotated.pdf", "(d)  Calculate.", false, 90);
		Question question = createQuestion(rotated, false);
		List<QuestionExtractor.RasterFragment> original = renderer.renderQuestionBodyParts(question);
		var result = RevisionPartLabelRenderer.relabel(question, original, store, "(d)", "a)", Font.SERIF);
		assertFalse(result.replaced());
		assertSame(original.getFirst(), result.fragments().getFirst());
	}

	@Test
	void replacesOnlyLeadingLabelAndPreservesOriginalContent() throws Exception {
		Path source = createSource("labelled.pdf", "(d)  Calculate.", false, 0);
		byte[] sourceBytes = Files.readAllBytes(source);
		Question question = createQuestion(source, false);
		PdfStore store = new PdfStore(tempDir);
		QuestionContentRenderer renderer = new QuestionContentRenderer(store,
				new QuestionExtractor(QuestionExtractor.PRINTABLE_RENDER_DPI));
		List<QuestionExtractor.RasterFragment> original = renderer.renderQuestionBodyParts(question);
		QuestionExtractor.RasterFragment originalFragment = original.getFirst();
		BufferedImage originalImage = originalFragment.image();
		int width = originalImage.getWidth();
		int height = originalImage.getHeight();
		int[] originalPixels = originalImage.getRGB(0, 0, width, height, null, 0, width);
		var result = RevisionPartLabelRenderer.relabel(question, original, store, "(d)", "a)", Font.SERIF);
		assertTrue(result.replaced());
		QuestionExtractor.RasterFragment replaced = result.fragments().getFirst();
		assertNotSame(originalImage, replaced.image());
		assertEquals(width, replaced.image().getWidth());
		assertEquals(height, replaced.image().getHeight());
		assertEquals(originalFragment.pointsPerPixel(), replaced.pointsPerPixel());

		// The replacement must affect only the leading label area.
		int changed = 0;
		int changedOutsideLabel = 0;
		float scale = 1.0f / originalFragment.pointsPerPixel();
		for (int y = 0; y < height; y++) {
			for (int x = 0; x < width; x++) {
				if (originalImage.getRGB(x, y) != replaced.image().getRGB(x, y)) {
					changed++;
					if (x >= 35 * scale || y >= 35 * scale) {
						changedOutsideLabel++;
					}
				}
			}
		}
		assertTrue(changed > 0);
		assertEquals(0, changedOutsideLabel);

		// Selecting just one member removes its original part label.
		var standalone = RevisionPartLabelRenderer.relabel(question, original, store, "(d)", "", Font.SERIF);
		assertTrue(standalone.replaced());
		int labelRight = (int) Math.floor(29 * scale);
		int labelBottom = (int) Math.floor(35 * scale);
		assertTrue(hasDarkPixels(originalImage, labelRight, labelBottom));
		assertFalse(hasDarkPixels(standalone.fragments().getFirst().image(), labelRight, labelBottom));
		assertArrayEquals(originalPixels, originalImage.getRGB(0, 0, width, height, null, 0, width));

		// Source material and persistent identity must remain unchanged.
		assertArrayEquals(sourceBytes, Files.readAllBytes(source));
		assertEquals("15d", question.getQuestionCode());
	}

	private Question createQuestion(Path source, boolean twoRegions) {
		Subject subject = new Subject(1, "Chemistry");
		ExamProvider provider = new ExamProvider(1, "QCAA");
		Exam exam = new Exam(1, subject, provider, 2025, "External assessment");
		ExamBooklet booklet = new ExamBooklet(1, exam, "Paper 1",
				new SourceDocument(1, source.getFileName().toString()));
		SyllabusVersion syllabus = new SyllabusVersion(1, subject, "2025", true);
		Unit unit = new Unit(1, syllabus, "3", "Equilibrium", 1);
		Topic topic = new Topic(2, syllabus, unit, "3.1", "Equilibrium", 1);
		Subtopic subtopic = new Subtopic(3, syllabus, topic, "3.1.1", "Equilibrium systems", 1);
		SourceQuestion sourceQuestion = new SourceQuestion(1, booklet, "15");
		List<QuestionRegion> regions = twoRegions
				? List.of(new QuestionRegion(booklet, 1, 0.0, 0.0, 0.5, 0.5),
						new QuestionRegion(booklet, 1, 0.0, 0.5, 0.5, 0.5))
				: List.of(new QuestionRegion(booklet, 1, 0.0, 0.0, 0.5, 1.0));
		return new Question(1, booklet, "15d", "", 2, regions, subtopic, false, sourceQuestion, null,
				QuestionResponseType.WRITTEN_RESPONSE);
	}

	private Path createSource(String filename, String text, boolean duplicate, int rotation) throws IOException {
		Path path = tempDir.resolve(filename);
		try (PDDocument document = new PDDocument()) {
			PDPage page = new PDPage(new PDRectangle(240, 120));
			page.setRotation(rotation);
			document.addPage(page);
			try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
				PDFont font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
				stream.setNonStrokingColor(Color.BLACK);
				stream.beginText();
				stream.setFont(font, 11);
				stream.newLineAtOffset(12, 95);
				stream.showText(text);
				stream.endText();
				if (duplicate) {
					stream.beginText();
					stream.setFont(font, 11);
					stream.newLineAtOffset(12, 35);
					stream.showText(text);
					stream.endText();
				}
			}
			document.save(path.toFile());
		}
		return path;
	}

	private boolean hasDarkPixels(BufferedImage image, int right, int bottom) {
		for (int y = 0; y < bottom; y++) {
			for (int x = 0; x < right; x++) {
				int rgb = image.getRGB(x, y);
				if (((rgb >>> 16) & 0xff) < 200 && ((rgb >>> 8) & 0xff) < 200 && (rgb & 0xff) < 200) {
					return true;
				}
			}
		}
		return false;
	}
}
