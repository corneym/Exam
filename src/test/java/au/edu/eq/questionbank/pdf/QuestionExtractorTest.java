package au.edu.eq.questionbank.pdf;

import static org.junit.jupiter.api.Assertions.assertAll;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

import javax.imageio.ImageIO;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import au.edu.eq.questionbank.model.AnswerFile;
import au.edu.eq.questionbank.model.AnswerRegion;
import au.edu.eq.questionbank.model.CurriculumNode;
import au.edu.eq.questionbank.model.Exam;
import au.edu.eq.questionbank.model.ExamBooklet;
import au.edu.eq.questionbank.model.ExamProvider;
import au.edu.eq.questionbank.model.ImageSharedContextContentPart;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.QuestionRegion;
import au.edu.eq.questionbank.model.SharedQuestionContext;
import au.edu.eq.questionbank.model.SharedQuestionContextRegion;
import au.edu.eq.questionbank.model.SourceDocument;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.model.Subtopic;
import au.edu.eq.questionbank.model.SyllabusVersion;
import au.edu.eq.questionbank.model.Topic;
import au.edu.eq.questionbank.model.Unit;

class QuestionExtractorTest {

	// Test fixtures and collaborators.
	private ExamBooklet booklet;
	@TempDir
	Path tempDir;

	// Initialised test fixtures and coordination state (initialisation order
	// retained).
	private final QuestionExtractor extractor = new QuestionExtractor();

	@Test
	void combinesMultipleRegionsInQuestionOrder() throws Exception {
		Path pdf = createPdf(new PageSpec(72, 72, Color.RED), new PageSpec(72, 72, Color.BLUE));
		Path output = tempDir.resolve("multiple-regions.png");
		Question question = new Question(3, booklet.getExam(), "Q1", "A multi-page question.", 1,
				List.of(new QuestionRegion(booklet, 1, 0.0, 0.0, 1.0, 1.0),
						new QuestionRegion(booklet, 2, 0.0, 0.0, 1.0, 1.0)),
				createClassification());
		extractor.extractQuestion(pdf, question, output.toFile());
		BufferedImage image = readImage(output);
		assertAll(() -> assertEquals(150, image.getWidth()), () -> assertEquals(300, image.getHeight()),
				() -> assertEquals(Color.RED.getRGB(), image.getRGB(75, 75)),
				() -> assertEquals(Color.BLUE.getRGB(), image.getRGB(75, 225)));
	}

	@Test
	void derivesCropSizeFromEndpointsOnAnOddSizedRenderedPage() throws Exception {
		Path pdf = createPdf(new PageSpec(2.4f, 2.4f, Color.WHITE));
		Path output = tempDir.resolve("odd-sized-page.png");
		extractor.extractRegion(pdf, new QuestionRegion(booklet, 1, 0.2, 0.2, 0.6, 0.6), output.toFile());
		BufferedImage image = readImage(output);
		assertAll(() -> assertEquals(3, image.getWidth()), () -> assertEquals(3, image.getHeight()));
	}

	@Test
	void doesNotRenderSamePhysicalRegionTwiceAcrossContextAndQuestion() throws Exception {
		Path pdf = createPdf(new PageSpec(72, 72, Color.RED));
		SharedQuestionContext sharedContext = new SharedQuestionContext(30, booklet, "Duplicated shared context",
				List.of(new SharedQuestionContextRegion(1, 0.0, 0.0, 1.0, 1.0)));
		Question question = new Question(31, booklet, "25a", "", 1,
				List.of(new QuestionRegion(booklet, 1, 0.0, 0.0, 1.0, 1.0)), createClassification(), false, null,
				sharedContext);
		try (PdfSession session = PdfSession.open(pdf)) {
			BufferedImage image = extractor.extractQuestion(session, question);
			assertAll(() -> assertEquals(150, image.getWidth()), () -> assertEquals(150, image.getHeight()),
					() -> assertEquals(Color.RED.getRGB(), image.getRGB(75, 75)));
		}
	}

	@Test
	void extractsAFullPageRegion() throws Exception {
		Path pdf = createPdf(new PageSpec(72, 72, Color.WHITE));
		Path output = tempDir.resolve("full-page.png");
		extractor.extractRegion(pdf, new QuestionRegion(booklet, 1, 0.0, 0.0, 1.0, 1.0), output.toFile());
		BufferedImage image = readImage(output);
		assertAll(() -> assertEquals(150, image.getWidth()), () -> assertEquals(150, image.getHeight()));
	}

	@Test
	void extractsAnswerRegionToPng() throws Exception {
		Path pdf = createHorizontallySplitPdf(Color.RED, Color.BLUE);
		Path output = tempDir.resolve("answer-region.png");
		SourceDocument answerDocument = new SourceDocument(20, "answers.pdf");
		AnswerFile answerFile = new AnswerFile(20, booklet.getExam(), "Marking guide", answerDocument);
		AnswerRegion answerRegion = new AnswerRegion(answerFile, 1, 0.5, 0.0, 0.5, 1.0);
		extractor.extractRegion(pdf, answerRegion, output.toFile());
		BufferedImage image = readImage(output);
		assertAll(() -> assertEquals(75, image.getWidth()), () -> assertEquals(150, image.getHeight()),
				() -> assertEquals(Color.BLUE.getRGB(), image.getRGB(37, 75)));
	}

	@Test
	void extractsARegionEndingAtTheRightAndBottomEdges() throws Exception {
		Path pdf = createHorizontallySplitPdf(Color.RED, Color.BLUE);
		Path output = tempDir.resolve("bottom-right.png");
		extractor.extractRegion(pdf, new QuestionRegion(booklet, 1, 0.5, 0.5, 0.5, 0.5), output.toFile());
		BufferedImage image = readImage(output);
		assertAll(() -> assertEquals(75, image.getWidth()), () -> assertEquals(75, image.getHeight()),
				() -> assertEquals(Color.BLUE.getRGB(), image.getRGB(37, 37)));
	}

	@Test
	void extractsImageOnlySharedContextWithNoSourcePdf() throws Exception {
		SharedQuestionContext context = SharedQuestionContext.fromContentParts(51, booklet, "Image-only context",
				List.of(new ImageSharedContextContentPart(createPng(40, 12, Color.RED))));
		Path output = tempDir.resolve("image-only-shared-context.png");

		// The PDF does not exist. No attempt to open it is permissible.
		extractor.extractSharedContext(tempDir.resolve("missing-source.pdf"), context, output.toFile());
		BufferedImage image = readImage(output);
		assertEquals(40, image.getWidth());
		assertEquals(12, image.getHeight());
		assertEquals(Color.RED.getRGB(), image.getRGB(10, 5));
	}

	@Test
	void extractsMixedSharedContextInOriginalPdfImageOrder() throws Exception {
		Path pdf = createPdf(new PageSpec(72, 72, Color.BLUE));
		SharedQuestionContext context = SharedQuestionContext.fromContentParts(52, booklet, "Mixed context",
				List.of(new ImageSharedContextContentPart(createPng(40, 12, Color.RED)),
						new SharedQuestionContextRegion(1, 0.0, 0.0, 1.0, 1.0),
						new ImageSharedContextContentPart(createPng(35, 8, Color.GREEN))));
		Path output = tempDir.resolve("mixed-shared-context.png");
		extractor.extractSharedContext(pdf, context, output.toFile());
		BufferedImage image = readImage(output);

		// 12 px clipboard image, 150 px PDF region, then 8 px clipboard image.
		assertEquals(150, image.getWidth());
		assertEquals(170, image.getHeight());
		assertEquals(Color.RED.getRGB(), image.getRGB(10, 5));
		assertEquals(Color.BLUE.getRGB(), image.getRGB(75, 87));
		assertEquals(Color.GREEN.getRGB(), image.getRGB(10, 165));
		assertEquals(Color.WHITE.getRGB(), image.getRGB(100, 5));
	}

	@Test
	void extractsProportionalCoordinatesFromARotatedPage() throws Exception {
		Path pdf = createRotatedPdf(72, 144, 90, Color.GREEN);
		Path output = tempDir.resolve("rotated-region.png");
		extractor.extractRegion(pdf, new QuestionRegion(booklet, 1, 0.25, 0.0, 0.5, 1.0), output.toFile());
		BufferedImage image = readImage(output);
		assertAll(() -> assertEquals(150, image.getWidth()), () -> assertEquals(150, image.getHeight()),
				() -> assertEquals(Color.GREEN.getRGB(), image.getRGB(75, 75)));
	}

	@Test
	void extractsQuestionBodyWithoutLinkedSharedContext() throws Exception {
		Path pdf = createPdf(new PageSpec(72, 72, Color.RED), new PageSpec(72, 72, Color.BLUE));
		SharedQuestionContext sharedContext = new SharedQuestionContext(40, booklet, "Shared stem",
				List.of(new SharedQuestionContextRegion(1, 0.0, 0.0, 1.0, 1.0)));
		Question question = new Question(41, booklet, "30a", "", 2,
				List.of(new QuestionRegion(booklet, 2, 0.0, 0.0, 1.0, 1.0)), createClassification(), false, null,
				sharedContext);
		try (PdfSession session = PdfSession.open(pdf)) {
			BufferedImage image = extractor.extractQuestionBody(session, question);
			assertAll(() -> assertEquals(150, image.getWidth()), () -> assertEquals(150, image.getHeight()),
					() -> assertEquals(Color.BLUE.getRGB(), image.getRGB(75, 75)));
		}
	}

	@Test
	void extractsSharedContextRegionUsingProportionalCoordinates() throws Exception {
		Path pdf = createHorizontallySplitPdf(Color.RED, Color.BLUE);
		try (PdfSession session = PdfSession.open(pdf)) {
			SharedQuestionContextRegion region = new SharedQuestionContextRegion(1, 0.5, 0.0, 0.5, 1.0);
			BufferedImage image = extractor.extractRegion(session, region);
			assertAll(() -> assertEquals(75, image.getWidth()), () -> assertEquals(150, image.getHeight()),
					() -> assertEquals(Color.BLUE.getRGB(), image.getRGB(37, 75)));
		}
	}

	@Test
	void extractsWholeSharedContextInStoredOrder() throws Exception {
		Path pdf = createPdf(new PageSpec(72, 72, Color.RED), new PageSpec(72, 72, Color.GREEN));
		SharedQuestionContext sharedContext = new SharedQuestionContext(50, booklet, "Two-part context",
				List.of(new SharedQuestionContextRegion(1, 0.0, 0.0, 1.0, 1.0),
						new SharedQuestionContextRegion(2, 0.0, 0.0, 1.0, 1.0)));
		try (PdfSession session = PdfSession.open(pdf)) {
			BufferedImage image = extractor.extractSharedContext(session, sharedContext);
			assertAll(() -> assertEquals(150, image.getWidth()), () -> assertEquals(300, image.getHeight()),
					() -> assertEquals(Color.RED.getRGB(), image.getRGB(75, 75)),
					() -> assertEquals(Color.GREEN.getRGB(), image.getRGB(75, 225)));
		}
	}

	@Test
	void padsNarrowerRegionsWithWhiteWhenCombining() throws Exception {
		Path pdf = createPdf(new PageSpec(72, 72, Color.RED), new PageSpec(36, 72, Color.BLUE));
		Path output = tempDir.resolve("different-widths.png");
		Question question = new Question(3, booklet.getExam(), "Q2", "Different widths", 1,
				List.of(new QuestionRegion(booklet, 1, 0.0, 0.0, 1.0, 1.0),
						new QuestionRegion(booklet, 2, 0.0, 0.0, 1.0, 1.0)),
				createClassification());
		extractor.extractQuestion(pdf, question, output.toFile());
		BufferedImage image = readImage(output);
		assertAll(() -> assertEquals(150, image.getWidth()), () -> assertEquals(300, image.getHeight()),
				() -> assertEquals(Color.BLUE.getRGB(), image.getRGB(25, 225)),
				() -> assertEquals(Color.WHITE.getRGB(), image.getRGB(125, 225)));
	}

	@Test
	void prependsSharedContextBeforeQuestionRegions() throws Exception {
		Path pdf = createPdf(new PageSpec(72, 72, Color.RED), new PageSpec(72, 72, Color.GREEN),
				new PageSpec(72, 72, Color.BLUE));
		SharedQuestionContext sharedContext = new SharedQuestionContext(20, booklet, "Question 24 shared context",
				List.of(new SharedQuestionContextRegion(1, 0.0, 0.0, 1.0, 1.0),
						new SharedQuestionContextRegion(2, 0.0, 0.0, 1.0, 1.0)));
		Question question = new Question(21, booklet, "24a", "", 2,
				List.of(new QuestionRegion(booklet, 3, 0.0, 0.0, 1.0, 1.0)), createClassification(), false, null,
				sharedContext);
		try (PdfSession session = PdfSession.open(pdf)) {
			BufferedImage image = extractor.extractQuestion(session, question);
			assertAll(() -> assertEquals(150, image.getWidth()), () -> assertEquals(450, image.getHeight()),
					() -> assertEquals(Color.RED.getRGB(), image.getRGB(75, 75)),
					() -> assertEquals(Color.GREEN.getRGB(), image.getRGB(75, 225)),
					() -> assertEquals(Color.BLUE.getRGB(), image.getRGB(75, 375)));
		}
	}

	@Test
	void preservesAtLeastOnePixelForAVeryNarrowRegion() throws Exception {
		Path pdf = createPdf(new PageSpec(72, 72, Color.WHITE));
		Path output = tempDir.resolve("very-narrow-region.png");
		extractor.extractRegion(pdf, new QuestionRegion(booklet, 1, 0.5, 0.0, 0.001, 1.0), output.toFile());
		BufferedImage image = readImage(output);
		assertAll(() -> assertEquals(1, image.getWidth()), () -> assertEquals(150, image.getHeight()));
	}

	@Test
	void preservesAtLeastOnePixelForAVeryShortRegion() throws Exception {
		Path pdf = createPdf(new PageSpec(72, 72, Color.WHITE));
		Path output = tempDir.resolve("very-short-region.png");
		extractor.extractRegion(pdf, new QuestionRegion(booklet, 1, 0.0, 0.5, 1.0, 0.001), output.toFile());
		BufferedImage image = readImage(output);
		assertAll(() -> assertEquals(150, image.getWidth()), () -> assertEquals(1, image.getHeight()));
	}

	@Test
	void printableExtractionUses300DpiWithoutChangingTheDefault() throws Exception {
		Path pdf = createHorizontallySplitPdf(Color.RED, Color.BLUE);
		QuestionExtractor printableExtractor = new QuestionExtractor(QuestionExtractor.PRINTABLE_RENDER_DPI);
		QuestionRegion region = new QuestionRegion(booklet, 1, 0.5, 0.0, 0.5, 1.0);
		SourceDocument answerDocument = new SourceDocument(20, "answers.pdf");
		AnswerFile answerFile = new AnswerFile(20, booklet.getExam(), "Marking guide", answerDocument);
		AnswerRegion answerRegion = new AnswerRegion(answerFile, 1, 0.5, 0.0, 0.5, 1.0);
		SharedQuestionContext context = SharedQuestionContext.fromContentParts(50, booklet, "Mixed context",
				List.of(new SharedQuestionContextRegion(1, 0.5, 0.0, 0.5, 1.0),
						new ImageSharedContextContentPart(createPng(40, 12, Color.GREEN))));
		try (PdfSession session = PdfSession.open(pdf)) {
			BufferedImage standard = extractor.extractRegion(session, region);
			BufferedImage printable = printableExtractor.extractRegion(session, region);
			BufferedImage answer = printableExtractor.extractRegion(session, answerRegion);
			assertEquals(75, standard.getWidth());
			assertEquals(150, standard.getHeight());
			assertEquals(150, printable.getWidth());
			assertEquals(300, printable.getHeight());
			assertEquals(Color.BLUE.getRGB(), printable.getRGB(75, 150));
			assertEquals(150, answer.getWidth());
			assertEquals(300, answer.getHeight());
			List<QuestionExtractor.RasterFragment> fragments = printableExtractor.extractSharedContextParts(session,
					context);
			assertEquals(2, fragments.size());
			assertEquals(150, fragments.getFirst().image().getWidth());
			assertEquals(300, fragments.getFirst().image().getHeight());
			assertEquals(0.24f, fragments.getFirst().pointsPerPixel(), 0.0001f);

			// Stored images retain their native pixel dimensions.
			assertEquals(40, fragments.getLast().image().getWidth());
			assertEquals(12, fragments.getLast().image().getHeight());
			assertEquals(Color.GREEN.getRGB(), fragments.getLast().image().getRGB(10, 5));
		}
		assertThrows(IllegalArgumentException.class, () -> new QuestionExtractor(0));
		assertThrows(IllegalArgumentException.class, () -> new QuestionExtractor(Float.NaN));
	}

	@Test
	void rejectsARegionWhosePageIsOutsideTheDocument() throws Exception {
		Path pdf = createPdf(new PageSpec(72, 72, Color.WHITE));
		try (PdfSession session = PdfSession.open(pdf)) {
			assertThrows(IllegalArgumentException.class,
					() -> extractor.extractRegion(session, new QuestionRegion(booklet, 2, 0.0, 0.0, 1.0, 1.0)));
		}
	}

	@BeforeEach
	void setUp() {
		Subject subject = new Subject(78, "Psych");
		ExamProvider provider = new ExamProvider(45, "QCAA");
		Exam exam = new Exam(9, subject, provider, 2020, "Test exam");
		SourceDocument document = new SourceDocument(4, "path");
		booklet = new ExamBooklet(3, exam, "Test booklet", document);
	}

	private CurriculumNode createClassification() {
		Subject subject = booklet.getExam().getSubject();
		SyllabusVersion syllabus = new SyllabusVersion(1, subject, "2026", true);
		Unit unit = new Unit(1, syllabus, "1", "Unit 1", 1);
		Topic topic = new Topic(2, syllabus, unit, "1.1", "Topic 1", 1);
		return new Subtopic(3, syllabus, topic, "1.1.1", "Subtopic 1", 1);
	}

	private Path createHorizontallySplitPdf(Color leftColor, Color rightColor) throws IOException {
		Path pdf = tempDir.resolve("split-source-" + System.nanoTime() + ".pdf");
		try (PDDocument document = new PDDocument()) {
			PDPage page = new PDPage(new PDRectangle(72, 72));
			document.addPage(page);
			try (PDPageContentStream content = new PDPageContentStream(document, page)) {
				content.setNonStrokingColor(leftColor);
				content.addRect(0, 0, 36, 72);
				content.fill();
				content.setNonStrokingColor(rightColor);
				content.addRect(36, 0, 36, 72);
				content.fill();
			}
			document.save(pdf.toFile());
		}
		return pdf;
	}

	private Path createPdf(PageSpec... pages) throws IOException {
		Path pdf = tempDir.resolve("source-" + System.nanoTime() + ".pdf");
		try (PDDocument document = new PDDocument()) {
			for (PageSpec pageSpec : pages) {
				PDPage page = new PDPage(new PDRectangle(pageSpec.width(), pageSpec.height()));
				document.addPage(page);
				try (PDPageContentStream content = new PDPageContentStream(document, page)) {
					content.setNonStrokingColor(pageSpec.color());
					content.addRect(0, 0, pageSpec.width(), pageSpec.height());
					content.fill();
				}
			}
			document.save(pdf.toFile());
		}
		return pdf;
	}

	private byte[] createPng(int width, int height, Color color) throws IOException {
		BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
		for (int y = 0; y < height; y++) {
			for (int x = 0; x < width; x++) {
				image.setRGB(x, y, color.getRGB());
			}
		}
		try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
			if (!ImageIO.write(image, "png", output)) {
				throw new IOException("Test PNG writer unavailable");
			}
			return output.toByteArray();
		}
	}

	private Path createRotatedPdf(float width, float height, int rotation, Color color) throws IOException {
		Path pdf = tempDir.resolve("rotated-source-" + System.nanoTime() + ".pdf");
		try (PDDocument document = new PDDocument()) {
			PDPage page = new PDPage(new PDRectangle(width, height));
			page.setRotation(rotation);
			document.addPage(page);
			try (PDPageContentStream content = new PDPageContentStream(document, page)) {
				content.setNonStrokingColor(color);
				content.addRect(0, 0, width, height);
				content.fill();
			}
			document.save(pdf.toFile());
		}
		return pdf;
	}

	private BufferedImage readImage(Path path) throws IOException {
		BufferedImage image = ImageIO.read(path.toFile());
		assertNotNull(image);
		return image;
	}

	private record PageSpec(float width, float height, Color color) {
	}
}
