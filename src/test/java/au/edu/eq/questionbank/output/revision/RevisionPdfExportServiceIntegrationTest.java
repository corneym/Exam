package au.edu.eq.questionbank.output.revision;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import javax.imageio.ImageIO;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.PDXObject;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import au.edu.eq.questionbank.model.Answer;
import au.edu.eq.questionbank.model.AnswerFile;
import au.edu.eq.questionbank.model.AnswerRegion;
import au.edu.eq.questionbank.model.Descriptor;
import au.edu.eq.questionbank.model.Exam;
import au.edu.eq.questionbank.model.ExamBooklet;
import au.edu.eq.questionbank.model.ExamProvider;
import au.edu.eq.questionbank.model.ImageQuestionContentPart;
import au.edu.eq.questionbank.model.ImageSharedContextContentPart;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.QuestionRegion;
import au.edu.eq.questionbank.model.QuestionResponseType;
import au.edu.eq.questionbank.model.SharedContextStatus;
import au.edu.eq.questionbank.model.SharedQuestionContext;
import au.edu.eq.questionbank.model.SourceDocument;
import au.edu.eq.questionbank.model.SourceQuestion;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.model.Subtopic;
import au.edu.eq.questionbank.model.SyllabusVersion;
import au.edu.eq.questionbank.model.Topic;
import au.edu.eq.questionbank.model.Unit;
import au.edu.eq.questionbank.pdf.PdfStore;
import au.edu.eq.questionbank.pdf.PrintableRevisionWriter;
import au.edu.eq.questionbank.pdf.QuestionExtractor;
import au.edu.eq.questionbank.repository.assessment.InMemoryQuestionOutputApplicabilityRepository;
import au.edu.eq.questionbank.repository.assessment.QuestionApplicabilityMatch;
import au.edu.eq.questionbank.repository.curriculum.InMemoryCurriculumRepository;
import au.edu.eq.questionbank.service.retrieval.CurriculumSearchNodeExpansionService;
import au.edu.eq.questionbank.service.retrieval.QuestionRetrievalService;
import au.edu.eq.questionbank.service.revision.RevisionCorpusBuilder;
import au.edu.eq.questionbank.service.revision.RevisionGroupingMode;
import au.edu.eq.questionbank.service.workpackage.ContributorCorpusScope;

class RevisionPdfExportServiceIntegrationTest {

	@TempDir
	Path tempDir;

	@Test
	void preservesExistingDestinationAndRejectsLateCollision() throws Exception {
		Fixture fixture = createFixture();

		Path existing = tempDir.resolve("existing.pdf");
		Files.writeString(existing, "Existing content");

		assertThrows(IOException.class, () -> fixture.service().export(request(fixture, existing)));
		assertEquals("Existing content", Files.readString(existing));

		Path lateCollision = tempDir.resolve("late-collision.pdf");

		assertThrows(IOException.class,
				() -> fixture.service().export(request(fixture, lateCollision), (message, _, _) -> {

					if (message.equals("Publishing revision PDF...")) {
						try {
							Files.writeString(lateCollision, "Late collision");
						} catch (IOException failure) {
							throw new UncheckedIOException(failure);
						}
					}
				}));

		assertEquals("Late collision", Files.readString(lateCollision));
		assertNoStagingFiles();
	}

	@Test
	void rejectsChangedAuthorityBeforePublication() throws Exception {
		Fixture fixture = createFixture();

		Path destination = tempDir.resolve("authority-changed.pdf");

		assertThrows(IllegalStateException.class,
				() -> fixture.service().export(request(fixture, destination), (message, _, _) -> {

					if (message.equals("Publishing revision PDF...")) {
						fixture.authority().set(new ContributorCorpusScope(fixture.subject().getId(),
								ContributorCorpusScope.Context.ASSIGNMENT_ONLY, null, Set.of()));
					}
				}));

		assertFalse(Files.exists(destination));
		assertNoStagingFiles();

		Path denied = tempDir.resolve("authority-denied.pdf");

		assertThrows(IllegalStateException.class, () -> fixture.service().export(request(fixture, denied)));

		assertFalse(Files.exists(denied));
	}

	@Test
	void removesStagingWhenRequiredSourceCannotBeRendered() throws Exception {
		Fixture fixture = createFixture();
		Files.delete(tempDir.resolve("questions.pdf"));

		Path destination = tempDir.resolve("failed.pdf");

		assertThrows(IOException.class, () -> fixture.service().export(request(fixture, destination)));

		assertFalse(Files.exists(destination));
		assertNoStagingFiles();
	}

	@Test
	void writesQuestionsThenMatchingAnswersUsingOnlySelectedCapturedPixels() throws Exception {
		Fixture fixture = createFixture();

		Path destination = tempDir.resolve("revision.pdf");

		RevisionPdfExportResult result = fixture.service().export(request(fixture, destination));

		assertEquals(destination.toAbsolutePath().normalize(), result.destination());
		assertEquals(3, result.statistics().getRenderableQuestions());
		assertEquals(2, result.statistics().getQuestionsWithAnswers());
		assertEquals(1, result.statistics().getQuestionsWithoutAnswers());

		try (PDDocument document = Loader.loadPDF(destination.toFile())) {
			assertEquals(result.pageCount(), document.getNumberOfPages());
			assertTrue(document.getNumberOfPages() >= 3);

			String text = new PDFTextStripper().getText(document);

			int questions = text.indexOf("Questions");
			int firstQuestion = text.indexOf("Question 1 (5 marks)");
			int secondQuestion = text.indexOf("Question 2 (4 marks)");
			int answers = text.indexOf("Answers");

			assertTrue(questions >= 0);
			assertTrue(firstQuestion > questions);
			assertTrue(secondQuestion > firstQuestion);
			assertTrue(answers > secondQuestion);

			String questionText = text.substring(0, answers);
			String answerText = text.substring(answers);

			assertFalse(questionText.contains("Answer A"));
			assertFalse(questionText.contains("Answer B"));

			assertTrue(questionText.contains("Part 10a"));
			assertTrue(questionText.contains("Part 10b"));
			assertTrue(questionText.contains("Selected descriptor"));
			assertTrue(questionText.contains("Source: QCAA"));

			assertFalse(text.contains("Unselected descriptor"));
			assertFalse(text.contains("HIDDEN SOURCE CONTENT"));

			int firstAnswer = answerText.indexOf("Question 1");
			int partA = answerText.indexOf("Answer A");
			int partB = answerText.indexOf("Answer B");
			int secondAnswer = answerText.indexOf("Question 2");

			assertTrue(firstAnswer >= 0);
			assertTrue(partA > firstAnswer);
			assertTrue(partB > partA);
			assertTrue(secondAnswer > partB);
			assertTrue(answerText.indexOf("Answer not yet available.") > secondAnswer);

			// The Answers heading must begin on a separate page.
			boolean foundAnswersPage = false;

			List<BufferedImage> embeddedImages = new ArrayList<>();

			for (int index = 0; index < document.getNumberOfPages(); index++) {
				PDPage page = document.getPage(index);

				assertEquals(PDRectangle.A4.getWidth(), page.getMediaBox().getWidth(), 0.01f);
				assertEquals(PDRectangle.A4.getHeight(), page.getMediaBox().getHeight(), 0.01f);

				PDFTextStripper pageStripper = new PDFTextStripper();
				pageStripper.setStartPage(index + 1);
				pageStripper.setEndPage(index + 1);

				String pageText = pageStripper.getText(document);

				if (pageText.contains("Answers")) {
					foundAnswersPage = true;
					assertFalse(pageText.contains("Question 1 (5 marks)"));
					assertFalse(pageText.contains("Question 2 (4 marks)"));
				}

				for (COSName name : page.getResources().getXObjectNames()) {
					PDXObject object = page.getResources().getXObject(name);

					// A source-page Form XObject must never be embedded.
					assertTrue(object instanceof PDImageXObject,
							"Unexpected embedded PDF object: " + object.getClass());

					embeddedImages.add(((PDImageXObject) object).getImage());
				}
			}

			assertTrue(foundAnswersPage);

			// One shared context, two multipart body fragments, two tall
			// Question fragments and one captured Answer.
			assertEquals(6, embeddedImages.size());

			assertEquals(1,
					embeddedImages.stream().filter(image -> centreColour(image) == Color.YELLOW.getRGB()).count());

			assertEquals(1,
					embeddedImages.stream().filter(image -> centreColour(image) == Color.GREEN.getRGB()).count());

			BufferedImage capturedQuestion = embeddedImages.stream()
					.filter(image -> centreColour(image) == Color.RED.getRGB()).findFirst().orElseThrow();

			// The selected source rectangle is exactly one inch square.
			// Its embedded image must therefore be 300 by 300 pixels.
			assertEquals(300, capturedQuestion.getWidth());
			assertEquals(300, capturedQuestion.getHeight());

			assertEquals(0,
					embeddedImages.stream().filter(image -> centreColour(image) == Color.BLUE.getRGB()).count());

			assertEquals(1,
					embeddedImages.stream().filter(image -> centreColour(image) == Color.ORANGE.getRGB()).count());

			// Rendering at 72 DPI verifies that the 300-pixel source crop
			// occupies approximately 72 physical PDF points, not 300 points.
			BufferedImage firstPage = new PDFRenderer(document).renderImageWithDPI(0, 72);

			int redWidth = maximumHorizontalColourRun(firstPage, Color.RED.getRGB());

			assertTrue(redWidth >= 70 && redWidth <= 74, "Incorrect physical scale: " + redWidth);
		}

		assertNoStagingFiles();
	}

	private void assertNoStagingFiles() throws IOException {
		try (var paths = Files.list(tempDir)) {
			assertFalse(paths.anyMatch(path -> path.getFileName().toString().endsWith(".staging.pdf")));
		}
	}

	private int centreColour(BufferedImage image) {
		return image.getRGB(image.getWidth() / 2, image.getHeight() / 2);
	}

	private Fixture createFixture() throws Exception {
		createSourcePdf(tempDir.resolve("questions.pdf"), Color.RED, true);
		createSourcePdf(tempDir.resolve("answers.pdf"), Color.ORANGE, false);

		Subject subject = new Subject(1, "Chemistry");

		SyllabusVersion syllabus = new SyllabusVersion(1, subject, "2025", true);

		Unit unit = new Unit(10, syllabus, "3", "Unit 3", 1);
		Topic topic = new Topic(11, syllabus, unit, "3.1", "Equilibrium", 1);

		Subtopic selected = new Subtopic(12, syllabus, topic, "3.1.1", "Selected subtopic", 1);
		Subtopic unselected = new Subtopic(13, syllabus, topic, "3.1.2", "Unselected subtopic", 2);

		Descriptor selectedDescriptor = new Descriptor(14, syllabus, selected, "3.1.1.1", "Selected descriptor", 1);

		Descriptor unselectedDescriptor = new Descriptor(15, syllabus, unselected, "3.1.2.1", "Unselected descriptor",
				1);

		Exam exam = new Exam(1, subject, new ExamProvider(1, "QCAA"), 2025, "External Assessment");

		ExamBooklet booklet = new ExamBooklet(1, exam, "Paper 1", new SourceDocument(1, "questions.pdf"));

		SourceQuestion sourceQuestion = new SourceQuestion(1, booklet, "10", SharedContextStatus.PRESENT);

		SharedQuestionContext context = SharedQuestionContext.fromContentParts(1, booklet, "Shared stimulus",
				List.of(new ImageSharedContextContentPart(png(Color.YELLOW))));

		Question partA = new Question(1, booklet, "10a", "", 2,
				List.of(new QuestionRegion(booklet, 1, 0.0, 0.0, 0.5, 1.0)), selectedDescriptor, false, sourceQuestion,
				context, QuestionResponseType.WRITTEN_RESPONSE);

		Question partB = new Question(2, booklet, "10b", "", 3, List.of(), selectedDescriptor, false, sourceQuestion,
				context, QuestionResponseType.WRITTEN_RESPONSE,
				List.of(new ImageQuestionContentPart(png(Color.GREEN))));

		AnswerFile answerFile = new AnswerFile(1, exam, "Marking guide", new SourceDocument(2, "answers.pdf"));

		partA.setAnswer(new Answer(1, "Answer A", List.of(new AnswerRegion(answerFile, 1, 0.0, 0.0, 0.5, 1.0))));

		partB.setAnswer(new Answer(2, "Answer B", List.of()));

		Question standalone = new Question(3, booklet, "20", "", 4,
				List.of(new QuestionRegion(booklet, 2, 0.0, 0.0, 1.0, 1.0),
						new QuestionRegion(booklet, 3, 0.0, 0.0, 1.0, 1.0)),
				selectedDescriptor, false);

		Question outsideScope = new Question(4, booklet, "30", "", 1,
				List.of(new QuestionRegion(booklet, 1, 0.5, 0.0, 0.5, 1.0)), unselectedDescriptor, false);

		InMemoryCurriculumRepository curriculum = new InMemoryCurriculumRepository(List.of(subject), List.of(syllabus),
				List.of(unit, topic, selected, unselected, selectedDescriptor, unselectedDescriptor));

		QuestionRetrievalService retrieval = new QuestionRetrievalService(
				_ -> List.of(new QuestionApplicabilityMatch(partA, selectedDescriptor),
						new QuestionApplicabilityMatch(partB, selectedDescriptor),
						new QuestionApplicabilityMatch(standalone, selectedDescriptor),
						new QuestionApplicabilityMatch(outsideScope, unselectedDescriptor)),
				new CurriculumSearchNodeExpansionService(curriculum));

		AtomicReference<ContributorCorpusScope> authority = new AtomicReference<>(new ContributorCorpusScope(
				subject.getId(), ContributorCorpusScope.Context.COORDINATOR, null, Set.of(exam.getId())));

		RevisionCorpusBuilder builder = new RevisionCorpusBuilder(curriculum, retrieval,
				new InMemoryQuestionOutputApplicabilityRepository(), _ -> authority.get());

		RevisionPdfExportService service = new RevisionPdfExportService(builder,
				new PrintableRevisionWriter(new PdfStore(tempDir), new QuestionExtractor(300)));

		return new Fixture(subject, selected.getId(), service, authority);
	}

	private void createSourcePdf(Path path, Color selectedColour, boolean tallPages) throws IOException {

		try (PDDocument document = new PDDocument()) {
			PDPage first = new PDPage(new PDRectangle(144, 72));
			document.addPage(first);

			try (PDPageContentStream stream = new PDPageContentStream(document, first)) {
				stream.setNonStrokingColor(selectedColour);
				stream.addRect(0, 0, 72, 72);
				stream.fill();

				// This half must never appear in the generated document.
				stream.setNonStrokingColor(Color.BLUE);
				stream.addRect(72, 0, 72, 72);
				stream.fill();

				stream.setNonStrokingColor(Color.WHITE);
				stream.beginText();
				stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 5);
				stream.newLineAtOffset(73, 35);
				stream.showText("HIDDEN SOURCE CONTENT");
				stream.endText();
			}

			if (tallPages) {
				for (int index = 0; index < 2; index++) {
					PDPage page = new PDPage(new PDRectangle(72, 720));
					document.addPage(page);

					try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
						stream.setNonStrokingColor(Color.MAGENTA);
						stream.addRect(0, 0, 72, 720);
						stream.fill();
					}
				}
			}

			document.save(path.toFile());
		}
	}

	private int maximumHorizontalColourRun(BufferedImage image, int colour) {
		int maximum = 0;

		for (int y = 0; y < image.getHeight(); y++) {
			int run = 0;

			for (int x = 0; x < image.getWidth(); x++) {
				if (image.getRGB(x, y) == colour) {
					run++;
					maximum = Math.max(maximum, run);
				} else {
					run = 0;
				}
			}
		}

		return maximum;
	}

	private byte[] png(Color colour) throws IOException {
		BufferedImage image = new BufferedImage(40, 20, BufferedImage.TYPE_INT_RGB);

		Graphics2D graphics = image.createGraphics();
		try {
			graphics.setColor(colour);
			graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
		} finally {
			graphics.dispose();
		}

		try (ByteArrayOutputStream output = new ByteArrayOutputStream()) {
			assertTrue(ImageIO.write(image, "png", output));
			return output.toByteArray();
		}
	}

	private RevisionPdfExportRequest request(Fixture fixture, Path destination) {
		return new RevisionPdfExportRequest(fixture.subject(), destination, RevisionGroupingMode.DESCRIPTOR,
				Set.of(fixture.selectedNodeId()));
	}

	private record Fixture(Subject subject, long selectedNodeId, RevisionPdfExportService service,
			AtomicReference<ContributorCorpusScope> authority) {
	}
}