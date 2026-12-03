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
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

import javax.imageio.ImageIO;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdfparser.PDFStreamParser;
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
import org.apache.pdfbox.text.TextPosition;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import au.edu.eq.questionbank.model.Answer;
import au.edu.eq.questionbank.model.AnswerFile;
import au.edu.eq.questionbank.model.AnswerRegion;
import au.edu.eq.questionbank.model.CurriculumNode;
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
	void renumbersNonConsecutivePartsWhenOriginalLabelsCannotBeReplaced() throws Exception {
		Fixture fixture = createFixture(false, "10b", "10d");
		Path destination = tempDir.resolve("renumbered-revision.pdf");
		fixture.service().export(request(fixture, destination));
		try (PDDocument document = Loader.loadPDF(destination.toFile())) {
			String text = new PDFTextStripper().getText(document);
			int answerStart = text.indexOf("Answers");
			assertTrue(answerStart > 0);
			String questionText = text.substring(0, answerStart);
			String answerText = text.substring(answerStart);

			// The first part is a PDF capture without a recognisable
			// label; the second is an image-only capture.
			int questionNumber = questionText.indexOf("Question 1 (5 marks)");
			int firstPart = questionText.indexOf("a) (original part b)");
			int secondPart = questionText.indexOf("b) (original part d)");
			assertTrue(questionNumber >= 0);
			assertTrue(firstPart > questionNumber);
			assertTrue(secondPart > firstPart);
			assertTrue(questionText.contains("Questions 10b, 10d"));

			// Answers must use the same generated identifiers.
			List<String> answerLines = answerText.lines().map(String::strip).toList();
			int firstAnswerLabel = answerLines.indexOf("a) (original part b)");
			int firstAnswer = answerLines.indexOf("Answer A");
			int secondAnswerLabel = answerLines.indexOf("b)");
			int secondAnswer = answerLines.indexOf("Answer B");
			assertTrue(firstAnswerLabel >= 0);
			assertTrue(firstAnswer > firstAnswerLabel);
			assertTrue(secondAnswerLabel > firstAnswer);
			assertTrue(secondAnswer > secondAnswerLabel);
			assertFalse(answerText.contains("Source:"));

			// The generated document must still contain raster content
			// only, never complete imported source-page forms.
			for (PDPage page : document.getPages()) {
				for (COSName name : page.getResources().getXObjectNames()) {
					assertTrue(page.getResources().getXObject(name) instanceof PDImageXObject);
				}
			}
		}
	}

	@Test
	void startsCurriculumBoundariesOnFreshPagesAndPreservesAnswerNumbering() throws Exception {
		for (boolean topicFallback : List.of(false, true)) {
			Fixture fixture = createLayoutFixture(topicFallback);
			for (RevisionGroupingMode mode : RevisionGroupingMode.values()) {
				boolean descriptorMode = mode == RevisionGroupingMode.DESCRIPTOR;
				Path destination = tempDir.resolve("boundary-" + topicFallback + "-" + mode.name() + ".pdf");
				fixture.service().export(new RevisionPdfExportRequest(fixture.subject(), destination, mode,
						Set.of(fixture.unitNodeId())));
				try (PDDocument document = Loader.loadPDF(destination.toFile())) {

					// Each fixture boundary is small enough for one page.
					// Two non-empty boundaries in each section give four
					// pages, with no empty-boundary or separator pages.
					assertEquals(4, document.getNumberOfPages());
					String firstQuestions = pageText(document, 1);
					String secondQuestions = pageText(document, 2);
					String firstAnswers = pageText(document, 3);
					String secondAnswers = pageText(document, 4);
					String firstBoundary = topicFallback ? "Topic 3.1 First topic" : "Subtopic 3.1.1 First subtopic";
					String secondBoundary = topicFallback ? "Topic 3.3 Second topic" : "Subtopic 3.1.3 Second subtopic";
					assertTrue(firstQuestions.contains(firstBoundary));
					assertFalse(firstQuestions.contains(secondBoundary));
					assertTrue(secondQuestions.contains(secondBoundary));
					assertFalse(secondQuestions.contains(firstBoundary));
					assertTrue(firstAnswers.contains(firstBoundary));
					assertFalse(firstAnswers.contains(secondBoundary));
					assertTrue(secondAnswers.contains(secondBoundary));
					assertFalse(secondAnswers.contains(firstBoundary));
					assertTrue(firstQuestions.contains("Unit 3"));
					assertTrue(firstAnswers.contains("Unit 3"));
					assertFalse(secondQuestions.contains("Unit 3"));
					assertFalse(secondAnswers.contains("Unit 3"));
					if (!topicFallback) {
						assertTrue(firstQuestions.contains("Topic 3.1"));
						assertTrue(firstAnswers.contains("Topic 3.1"));
						assertFalse(secondQuestions.contains("Topic 3.1"));
						assertFalse(secondAnswers.contains("Topic 3.1"));
					}

					// In Descriptor mode the written response is
					// Question 2. In rolled-up mode MCQs precede it.
					int writtenNumber = descriptorMode ? 2 : 6;
					int laterMcqNumber = descriptorMode ? 3 : 2;
					int nonstandardNumber = descriptorMode ? 4 : 3;
					int missingNumber = descriptorMode ? 5 : 4;
					int regionOnlyNumber = descriptorMode ? 6 : 5;
					assertTrue(firstQuestions.contains("Question " + writtenNumber));
					assertTrue(firstQuestions.contains("(5 marks)"));
					assertTrue(firstQuestions.lines().map(String::strip).anyMatch("Question 1"::equals));
					assertTrue(
							firstQuestions.lines().map(String::strip).anyMatch(("Question " + laterMcqNumber)::equals));

					// Every response must be present in the complete
					// grid before any explanation is emitted.
					int explanationHeading = firstAnswers.indexOf("MCQ explanations");
					assertTrue(explanationHeading > 0);
					String grid = firstAnswers.substring(0, explanationHeading);
					assertTrue(Pattern.compile("\\b1\\s+C\\b").matcher(grid).find());
					assertTrue(Pattern.compile("\\b" + laterMcqNumber + "\\s+D\\b").matcher(grid).find());
					assertTrue(Pattern.compile("\\b" + nonstandardNumber + "\\s+See below\\b").matcher(grid).find());
					assertTrue(Pattern.compile("\\b" + missingNumber + "\\s+Not available\\b").matcher(grid).find());
					assertTrue(Pattern.compile("\\b" + regionOnlyNumber + "\\s+Not available\\b").matcher(grid).find());
					assertEquals(1, grid.lines().map(String::strip).filter("Multiple choice"::equals).count());
					if (descriptorMode) {
						String firstCode = topicFallback ? "3.1.1" : "3.1.1.1";
						String secondCode = topicFallback ? "3.1.2" : "3.1.1.2";
						assertTrue(Pattern.compile("\\b1\\s+C\\s+" + Pattern.quote(firstCode) + "\\b").matcher(grid)
								.find());
						assertTrue(Pattern
								.compile("\\b" + laterMcqNumber + "\\s+D\\s+" + Pattern.quote(secondCode) + "\\b")
								.matcher(grid).find());
					} else {
						assertFalse(grid.contains("Descriptor"));
					}
					int knownExplanation = firstAnswers.indexOf("Question 1 – C");
					int nonstandardExplanation = firstAnswers.indexOf("Explanation without a known letter");
					int regionOnlyExplanation = firstAnswers.indexOf("Question " + regionOnlyNumber,
							explanationHeading);
					int writtenHeading = firstAnswers.indexOf("Short response");
					int writtenAnswer = firstAnswers.indexOf("Written sample response");
					assertTrue(knownExplanation > explanationHeading);
					assertTrue(nonstandardExplanation > knownExplanation);
					assertTrue(regionOnlyExplanation > nonstandardExplanation);
					assertTrue(writtenHeading > regionOnlyExplanation);
					assertTrue(writtenAnswer > writtenHeading);
					assertTrue(firstAnswers.substring(writtenHeading).contains("Question " + writtenNumber));
					assertFalse(firstAnswers.substring(explanationHeading).lines().map(String::strip)
							.anyMatch("C"::equals));

					// Numbering restarts in the next curriculum boundary.
					assertTrue(secondQuestions.contains("Question 1"));
					assertTrue(secondAnswers.contains("Question 1"));
					assertTrue(secondAnswers.contains("Second boundary answer"));
					assertFalse(firstAnswers.contains("Source:"));
					assertFalse(secondAnswers.contains("Source:"));
					assertFalse(new PDFTextStripper().getText(document).contains("Empty boundary"));
					assertFalse(new PDFTextStripper().getText(document).contains("HIDDEN SOURCE CONTENT"));
					assertAlignedQuestionPage(document, 1, writtenNumber);

					// All captured content remains raster-only.
					// The first Answers page contains both MCQ explanation
					// regions and the captured written-response Answer.
					int capturedAnswers = 0;
					for (PDPage page : document.getPages()) {
						for (COSName name : page.getResources().getXObjectNames()) {
							assertTrue(page.getResources().getXObject(name) instanceof PDImageXObject);
						}
					}
					PDPage answerPage = document.getPage(2);
					for (COSName name : answerPage.getResources().getXObjectNames()) {
						PDImageXObject image = (PDImageXObject) answerPage.getResources().getXObject(name);
						if (centreColour(image.getImage()) == Color.ORANGE.getRGB()) {
							capturedAnswers++;
						}
					}
					assertEquals(3, capturedAnswers);
				}
			}
		}
	}

	@Test
	void writesBoldHierarchyOnceAndKeepsMultipleChoiceFragmentsTogether() throws Exception {
		Fixture fixture = createFixture(true);
		for (RevisionGroupingMode mode : RevisionGroupingMode.values()) {
			Path destination = tempDir.resolve("formatted-revision-" + mode.name() + ".pdf");
			fixture.service().export(
					new RevisionPdfExportRequest(fixture.subject(), destination, mode, Set.of(fixture.unitNodeId())));
			try (PDDocument document = Loader.loadPDF(destination.toFile())) {
				String text = new PDFTextStripper().getText(document);
				int answerStart = text.indexOf("Answers");
				assertTrue(answerStart > 0);
				String questionText = text.substring(0, answerStart);
				String answerText = text.substring(answerStart);
				for (String section : List.of(questionText, answerText)) {
					assertEquals(1, section.lines().map(String::strip).filter("Unit 3"::equals).count());
					assertEquals(1, section.lines().map(String::strip).filter("Topic 3.1 Equilibrium"::equals).count());
					assertEquals(1, section.lines().map(String::strip)
							.filter("Subtopic 3.1.1 Selected subtopic"::equals).count());
					assertEquals(1, section.lines().map(String::strip)
							.filter("Subtopic 3.1.2 Unselected subtopic"::equals).count());
					int secondSubtopic = section.indexOf("Subtopic 3.1.2 Unselected subtopic");
					String firstSubtopicText = section.substring(0, secondSubtopic);
					String secondSubtopicText = section.substring(secondSubtopic);
					assertFalse(firstSubtopicText.contains("Question 1 (1 mark)"));
					assertTrue(firstSubtopicText.contains("Question 2 (5 marks)"));

					// Restart numbering in the next Subtopic in both sections.
					assertTrue(secondSubtopicText.contains("Question 1 (1 mark)"));
				}
				assertTrue(questionText.lines().map(String::strip).anyMatch("Question 1"::equals));
				assertFalse(answerText.contains("Source:"));

				// MCQ answers must appear as numbered table responses.
				assertTrue(answerText.contains("Multiple choice"));
				assertTrue(answerText.contains("Response"));
				assertTrue(Pattern.compile("\\b1\\s+C\\b").matcher(answerText).find());
				int multipleChoicePages = 0;
				long multipleChoiceFragments = 0;
				boolean foundContextAndFirstMember = false;
				boolean foundBorderedAnswer = false;
				for (int index = 0; index < document.getNumberOfPages(); index++) {
					PDPage page = document.getPage(index);
					int fragmentsOnPage = 0;
					boolean containsContext = false;
					boolean containsFirstMember = false;
					boolean containsAnswer = false;
					for (COSName name : page.getResources().getXObjectNames()) {
						PDXObject object = page.getResources().getXObject(name);
						assertTrue(object instanceof PDImageXObject);
						int colour = centreColour(((PDImageXObject) object).getImage());
						if (colour == Color.MAGENTA.getRGB()) {
							fragmentsOnPage++;
						}
						containsContext |= colour == Color.YELLOW.getRGB();
						containsFirstMember |= colour == Color.RED.getRGB();
						containsAnswer |= colour == Color.ORANGE.getRGB();
					}
					PDFTextStripper stripper = new PDFTextStripper();
					stripper.setStartPage(index + 1);
					stripper.setEndPage(index + 1);
					String pageText = stripper.getText(document);
					if (fragmentsOnPage > 0) {
						multipleChoicePages++;
						multipleChoiceFragments += fragmentsOnPage;
						assertTrue(pageText.lines().map(String::strip).anyMatch("Question 1"::equals));
					}
					if (containsContext) {
						assertTrue(containsFirstMember);
						assertTrue(pageText.contains("Question 2 (5 marks)"));
						foundContextAndFirstMember = true;
					}
					if (containsAnswer) {
						List<Object> tokens = new PDFStreamParser(page).parse();

						// The captured written-response region must have a
						// stroked rectangular outline in the page content.
						assertTrue(tokens.stream().anyMatch(
								token -> token instanceof Operator operator && operator.getName().equals("re")));
						assertTrue(tokens.stream().anyMatch(
								token -> token instanceof Operator operator && operator.getName().equals("S")));
						foundBorderedAnswer = true;
					}
				}
				assertEquals(1, multipleChoicePages);
				assertEquals(2, multipleChoiceFragments);
				assertTrue(foundContextAndFirstMember);
				assertTrue(foundBorderedAnswer);
				assertTypography(document);
			}
		}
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

			// Multipart Questions retain one generated number and total marks.
			assertFalse(questionText.contains("Part 10a"));
			assertFalse(questionText.contains("Part 10b"));
			assertTrue(questionText.contains("Unit 3"));
			assertTrue(questionText.contains("Topic 3.1 Equilibrium"));
			assertTrue(questionText.contains("Subtopic 3.1.1 Selected subtopic"));
			assertTrue(questionText.contains("Descriptor 3.1.1.1 Selected descriptor"));
			assertTrue(questionText.contains("Source: QCAA"));
			assertTrue(questionText.contains("Questions 10a, 10b"));
			assertFalse(text.contains("Unselected descriptor"));
			assertFalse(text.contains("HIDDEN SOURCE CONTENT"));
			int firstAnswer = answerText.indexOf("Question 1 (5 marks)");
			int partA = answerText.indexOf("Answer A");
			int partB = answerText.indexOf("Answer B");
			int secondAnswer = answerText.indexOf("Question 2 (4 marks)");
			assertTrue(firstAnswer >= 0);
			assertTrue(partA > firstAnswer);
			assertTrue(partB > partA);
			assertTrue(secondAnswer > partB);
			assertTrue(answerText.indexOf("Answer not yet available.") > secondAnswer);

			// Answers have matching numbering but no redundant part labels
			// or source provenance.
			assertFalse(answerText.contains("Source:"));
			assertFalse(answerText.contains("Part 10a"));
			assertFalse(answerText.contains("Part 10b"));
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
				if (pageText.lines().map(String::strip).anyMatch("Answers"::equals)) {
					foundAnswersPage = true;

					// The new section must not share a page with Questions.
					assertFalse(pageText.contains("Source:"));
					assertFalse(pageText.lines().map(String::strip).anyMatch("Questions"::equals));
				}
				for (COSName name : page.getResources().getXObjectNames()) {
					PDXObject object = page.getResources().getXObject(name);

					// Preserve the existing hidden-source-content protection.
					assertTrue(object instanceof PDImageXObject,
							"Unexpected embedded PDF object: " + object.getClass());
					embeddedImages.add(((PDImageXObject) object).getImage());
				}
			}
			assertTrue(foundAnswersPage);

			// One shared context, two multipart fragments, two tall Question
			// fragments and one captured Answer.
			assertEquals(6, embeddedImages.size());
			assertEquals(1,
					embeddedImages.stream().filter(image -> centreColour(image) == Color.YELLOW.getRGB()).count());
			assertEquals(1,
					embeddedImages.stream().filter(image -> centreColour(image) == Color.GREEN.getRGB()).count());
			BufferedImage capturedQuestion = embeddedImages.stream()
					.filter(image -> centreColour(image) == Color.RED.getRGB()).findFirst().orElseThrow();
			assertEquals(300, capturedQuestion.getWidth());
			assertEquals(300, capturedQuestion.getHeight());
			assertEquals(0,
					embeddedImages.stream().filter(image -> centreColour(image) == Color.BLUE.getRGB()).count());
			assertEquals(1,
					embeddedImages.stream().filter(image -> centreColour(image) == Color.ORANGE.getRGB()).count());

			// The higher raster resolution must not enlarge the printed content.
			BufferedImage firstPage = new PDFRenderer(document).renderImageWithDPI(0, 72);
			int redWidth = maximumHorizontalColourRun(firstPage, Color.RED.getRGB());
			assertTrue(redWidth >= 70 && redWidth <= 74, "Incorrect physical scale: " + redWidth);
		}
		assertNoStagingFiles();
	}

	private void assertAlignedQuestionPage(PDDocument document, int pageNumber, int writtenNumber) throws IOException {
		List<TextPosition> positions = new ArrayList<>();
		PDFTextStripper stripper = new PDFTextStripper() {

			@Override
			protected void processTextPosition(TextPosition text) {
				positions.add(text);
				super.processTextPosition(text);
			}
		};
		stripper.setStartPage(pageNumber);
		stripper.setEndPage(pageNumber);
		stripper.getText(document);
		float leftMargin = 28;
		float rightMargin = document.getPage(pageNumber - 1).getMediaBox().getWidth() - leftMargin;
		Map<Integer, List<TextPosition>> baselines = new LinkedHashMap<>();

		// Group actual PDF glyph positions by baseline, rather than
		// treating extracted whitespace as evidence of alignment.
		for (TextPosition position : positions) {
			int baseline = Math.round(position.getYDirAdj() * 10);
			baselines.computeIfAbsent(baseline, _ -> new ArrayList<>()).add(position);
		}
		boolean foundWrittenHeading = false;
		int sourceLabels = 0;
		for (List<TextPosition> line : baselines.values()) {
			String text = line.stream().map(TextPosition::getUnicode).collect(Collectors.joining()).replaceAll("\\s+",
					"");
			TextPosition first = line.getFirst();
			TextPosition last = line.getLast();
			float right = last.getXDirAdj() + last.getWidthDirAdj();
			if (text.equals("Question" + writtenNumber + "(5marks)")) {
				assertEquals(leftMargin, first.getXDirAdj(), 0.75f);
				assertEquals(rightMargin, right, 0.75f);
				foundWrittenHeading = true;
			}
			if (text.startsWith("Source:")) {
				assertEquals(7, first.getFontSizeInPt(), 0.01f);
				assertEquals(rightMargin, right, 0.75f);
				sourceLabels++;
			}
		}
		assertTrue(foundWrittenHeading, "Question number and marks must share one baseline");
		assertEquals(6, sourceLabels);
	}

	private void assertNoStagingFiles() throws IOException {
		try (var paths = Files.list(tempDir)) {
			assertFalse(paths.anyMatch(path -> path.getFileName().toString().endsWith(".staging.pdf")));
		}
	}

	private void assertTypography(PDDocument document) throws IOException {
		AtomicInteger boldHeadings = new AtomicInteger();
		AtomicInteger sourceLabels = new AtomicInteger();
		PDFTextStripper stripper = new PDFTextStripper() {

			@Override
			protected void writeString(String text, List<TextPosition> positions) throws IOException {
				String value = text.strip();
				if (value.startsWith("Chemistry") || value.startsWith("Unit") || value.startsWith("Topic")
						|| value.startsWith("Subtopic") || value.startsWith("Descriptor")) {
					assertTrue(positions.getFirst().getFont().getName().toLowerCase(Locale.ROOT).contains("bold"));
					boldHeadings.incrementAndGet();
				}
				if (value.startsWith("Source:")) {
					assertEquals(7, positions.getFirst().getFontSizeInPt());
					sourceLabels.incrementAndGet();
				}
				super.writeString(text, positions);
			}
		};
		stripper.getText(document);
		assertTrue(boldHeadings.get() >= 8);
		assertEquals(3, sourceLabels.get());
	}

	private int centreColour(BufferedImage image) {
		return image.getRGB(image.getWidth() / 2, image.getHeight() / 2);
	}

	private Fixture createFixture() throws Exception {
		return createFixture(false);
	}

	private Fixture createFixture(boolean multipleChoice) throws Exception {
		return createFixture(multipleChoice, "10a", "10b");
	}

	private Fixture createFixture(boolean multipleChoice, String firstPartCode, String secondPartCode)
			throws Exception {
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
		Question partA = new Question(1, booklet, firstPartCode, "", 2,
				List.of(new QuestionRegion(booklet, 1, 0.0, 0.0, 0.5, 1.0)), selectedDescriptor, false, sourceQuestion,
				context, QuestionResponseType.WRITTEN_RESPONSE);
		Question partB = new Question(2, booklet, secondPartCode, "", 3, List.of(), selectedDescriptor, false,
				sourceQuestion, context, QuestionResponseType.WRITTEN_RESPONSE,
				List.of(new ImageQuestionContentPart(png(Color.GREEN))));
		AnswerFile answerFile = new AnswerFile(1, exam, "Marking guide", new SourceDocument(2, "answers.pdf"));
		partA.setAnswer(new Answer(1, "Answer A", List.of(new AnswerRegion(answerFile, 1, 0.0, 0.0, 0.5, 1.0))));
		partB.setAnswer(new Answer(2, "Answer B", List.of()));

		// Reuse the tall captured fragments to exercise either ordinary
		// written-response pagination or the indivisible MCQ layout.
		Question standalone = new Question(3, booklet, "20", "", multipleChoice ? 1 : 4,
				List.of(new QuestionRegion(booklet, 2, 0.0, 0.0, 1.0, 1.0),
						new QuestionRegion(booklet, 3, 0.0, 0.0, 1.0, 1.0)),
				selectedDescriptor, false, null, null,
				multipleChoice ? QuestionResponseType.MULTIPLE_CHOICE : QuestionResponseType.WRITTEN_RESPONSE);
		if (multipleChoice) {
			standalone.setAnswer(new Answer(3, "C", List.of()));
		}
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
		RevisionPdfExportService service = new RevisionPdfExportService(builder, new PrintableRevisionWriter(
				new PdfStore(tempDir), new QuestionExtractor(QuestionExtractor.PRINTABLE_RENDER_DPI)));
		return new Fixture(subject, selected.getId(), unit.getId(), service, authority);
	}

	private Fixture createLayoutFixture(boolean topicFallback) throws Exception {
		createSourcePdf(tempDir.resolve("layout-questions.pdf"), Color.RED, false);
		createSourcePdf(tempDir.resolve("layout-answers.pdf"), Color.ORANGE, false);
		Subject subject = new Subject(1, "Chemistry");
		SyllabusVersion syllabus = new SyllabusVersion(1, subject, "2025", true);
		Unit unit = new Unit(10, syllabus, "3", "Unit 3", 1);
		Topic firstTopic = new Topic(11, syllabus, unit, "3.1", "First topic", 1);
		List<CurriculumNode> nodes = new ArrayList<>();
		nodes.add(unit);
		nodes.add(firstTopic);
		Descriptor firstDescriptor;
		Descriptor secondDescriptor;
		Descriptor finalDescriptor;
		long selectedNodeId;
		if (topicFallback) {
			Topic emptyTopic = new Topic(12, syllabus, unit, "3.2", "Empty boundary", 2);
			Topic secondTopic = new Topic(13, syllabus, unit, "3.3", "Second topic", 3);
			nodes.add(emptyTopic);
			nodes.add(secondTopic);
			firstDescriptor = new Descriptor(14, syllabus, firstTopic, "3.1.1", "First descriptor", 1);
			secondDescriptor = new Descriptor(15, syllabus, firstTopic, "3.1.2", "Second descriptor", 2);
			Descriptor emptyDescriptor = new Descriptor(16, syllabus, emptyTopic, "3.2.1", "Empty descriptor", 1);
			finalDescriptor = new Descriptor(17, syllabus, secondTopic, "3.3.1", "Final descriptor", 1);
			nodes.add(emptyDescriptor);
			selectedNodeId = firstTopic.getId();
		} else {
			Subtopic firstSubtopic = new Subtopic(12, syllabus, firstTopic, "3.1.1", "First subtopic", 1);
			Subtopic emptySubtopic = new Subtopic(13, syllabus, firstTopic, "3.1.2", "Empty boundary", 2);
			Subtopic secondSubtopic = new Subtopic(18, syllabus, firstTopic, "3.1.3", "Second subtopic", 3);
			nodes.add(firstSubtopic);
			nodes.add(emptySubtopic);
			nodes.add(secondSubtopic);
			firstDescriptor = new Descriptor(14, syllabus, firstSubtopic, "3.1.1.1", "First descriptor", 1);
			secondDescriptor = new Descriptor(15, syllabus, firstSubtopic, "3.1.1.2", "Second descriptor", 2);
			Descriptor emptyDescriptor = new Descriptor(16, syllabus, emptySubtopic, "3.1.2.1", "Empty descriptor", 1);
			finalDescriptor = new Descriptor(17, syllabus, secondSubtopic, "3.1.3.1", "Final descriptor", 1);
			nodes.add(emptyDescriptor);
			selectedNodeId = firstSubtopic.getId();
		}
		nodes.add(firstDescriptor);
		nodes.add(secondDescriptor);
		nodes.add(finalDescriptor);
		Exam exam = new Exam(1, subject, new ExamProvider(1, "QCAA"), 2025, "External Assessment");
		ExamBooklet booklet = new ExamBooklet(1, exam, "Paper 1", new SourceDocument(1, "layout-questions.pdf"));
		AnswerFile answerFile = new AnswerFile(1, exam, "Marking guide", new SourceDocument(2, "layout-answers.pdf"));
		AnswerRegion capturedAnswer = new AnswerRegion(answerFile, 1, 0.0, 0.0, 0.5, 1.0);
		Question firstMcq = new Question(1, booklet, "10", "", 1,
				List.of(new QuestionRegion(booklet, 1, 0.0, 0.0, 0.5, 1.0)), firstDescriptor, false, null, null,
				QuestionResponseType.MULTIPLE_CHOICE);
		firstMcq.setAnswer(new Answer(1, "C", List.of(capturedAnswer)));
		Question written = createLayoutQuestion(2, booklet, "11", 5, firstDescriptor,
				QuestionResponseType.WRITTEN_RESPONSE);
		written.setAnswer(new Answer(2, "Written sample response", List.of(capturedAnswer)));
		Question laterMcq = createLayoutQuestion(3, booklet, "12", 1, secondDescriptor,
				QuestionResponseType.MULTIPLE_CHOICE);
		laterMcq.setAnswer(new Answer(3, "D", List.of()));
		Question nonstandardMcq = createLayoutQuestion(4, booklet, "13", 1, secondDescriptor,
				QuestionResponseType.MULTIPLE_CHOICE);
		nonstandardMcq.setAnswer(new Answer(4, "Explanation without a known letter", List.of()));
		Question missingMcq = createLayoutQuestion(5, booklet, "14", 1, secondDescriptor,
				QuestionResponseType.MULTIPLE_CHOICE);
		Question regionOnlyMcq = createLayoutQuestion(6, booklet, "15", 1, secondDescriptor,
				QuestionResponseType.MULTIPLE_CHOICE);
		regionOnlyMcq.setAnswer(new Answer(6, null, List.of(capturedAnswer)));
		Question secondBoundary = createLayoutQuestion(7, booklet, "20", 1, finalDescriptor,
				QuestionResponseType.WRITTEN_RESPONSE);
		secondBoundary.setAnswer(new Answer(7, "Second boundary answer", List.of()));
		InMemoryCurriculumRepository curriculum = new InMemoryCurriculumRepository(List.of(subject), List.of(syllabus),
				nodes);
		QuestionRetrievalService retrieval = new QuestionRetrievalService(
				_ -> List.of(new QuestionApplicabilityMatch(firstMcq, firstDescriptor),
						new QuestionApplicabilityMatch(written, firstDescriptor),
						new QuestionApplicabilityMatch(laterMcq, secondDescriptor),
						new QuestionApplicabilityMatch(nonstandardMcq, secondDescriptor),
						new QuestionApplicabilityMatch(missingMcq, secondDescriptor),
						new QuestionApplicabilityMatch(regionOnlyMcq, secondDescriptor),
						new QuestionApplicabilityMatch(secondBoundary, finalDescriptor)),
				new CurriculumSearchNodeExpansionService(curriculum));
		AtomicReference<ContributorCorpusScope> authority = new AtomicReference<>(new ContributorCorpusScope(
				subject.getId(), ContributorCorpusScope.Context.COORDINATOR, null, Set.of(exam.getId())));
		RevisionCorpusBuilder builder = new RevisionCorpusBuilder(curriculum, retrieval,
				new InMemoryQuestionOutputApplicabilityRepository(), _ -> authority.get());
		RevisionPdfExportService service = new RevisionPdfExportService(builder, new PrintableRevisionWriter(
				new PdfStore(tempDir), new QuestionExtractor(QuestionExtractor.PRINTABLE_RENDER_DPI)));
		return new Fixture(subject, selectedNodeId, unit.getId(), service, authority);
	}

	private Question createLayoutQuestion(long id, ExamBooklet booklet, String code, int marks, Descriptor descriptor,
			QuestionResponseType responseType) throws IOException {
		return new Question(id, booklet, code, "", marks, List.of(), descriptor, false, null, null, responseType,
				List.of(new ImageQuestionContentPart(png(Color.GREEN))));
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

	private String pageText(PDDocument document, int pageNumber) throws IOException {
		PDFTextStripper stripper = new PDFTextStripper();
		stripper.setStartPage(pageNumber);
		stripper.setEndPage(pageNumber);
		return stripper.getText(document);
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

	private record Fixture(Subject subject, long selectedNodeId, long unitNodeId, RevisionPdfExportService service,
			AtomicReference<ContributorCorpusScope> authority) {
	}
}
