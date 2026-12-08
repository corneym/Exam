package au.edu.eq.questionbank.pdf;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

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
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledOnOs;
import org.junit.jupiter.api.condition.OS;
import org.junit.jupiter.api.io.TempDir;

import au.edu.eq.questionbank.model.Answer;
import au.edu.eq.questionbank.model.AnswerFile;
import au.edu.eq.questionbank.model.AnswerRegion;
import au.edu.eq.questionbank.model.CurriculumNode;
import au.edu.eq.questionbank.model.Exam;
import au.edu.eq.questionbank.model.ExamBooklet;
import au.edu.eq.questionbank.model.ExamProvider;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.QuestionRegion;
import au.edu.eq.questionbank.model.QuestionResponseType;
import au.edu.eq.questionbank.model.SharedQuestionContext;
import au.edu.eq.questionbank.model.SharedQuestionContextRegion;
import au.edu.eq.questionbank.model.SourceDocument;
import au.edu.eq.questionbank.model.SourceQuestion;
import au.edu.eq.questionbank.model.Subject;
import au.edu.eq.questionbank.model.Subtopic;
import au.edu.eq.questionbank.model.SyllabusVersion;
import au.edu.eq.questionbank.model.Topic;
import au.edu.eq.questionbank.model.Unit;
import au.edu.eq.questionbank.service.workpackage.ContributorCorpusScope;

class PrintableAssessmentWriterTest {

	@TempDir
	Path tempDir;

	@Test
	void allowsOversizedQuestionToContinueAcrossPages() throws Exception {
		createPdf(tempDir.resolve("questions.pdf"), List.of("First captured Question region.",
				"Second captured Question region.", "Third captured Question region."));
		createPdf(tempDir.resolve("answers.pdf"), List.of("22    Sample response."));
		ExamBooklet booklet = createBooklet();
		CurriculumNode classification = createClassification(booklet.getExam().getSubject());
		Question question = new Question(1, booklet, "22", "", 6,
				List.of(new QuestionRegion(booklet, 1, 0.05, 0.05, 0.9, 0.9),
						new QuestionRegion(booklet, 2, 0.05, 0.05, 0.9, 0.35),
						new QuestionRegion(booklet, 3, 0.05, 0.05, 0.9, 0.35)),
				classification, false, null, null, QuestionResponseType.WRITTEN_RESPONSE);
		AnswerFile answerFile = new AnswerFile(1, booklet.getExam(), "Marking guide",
				new SourceDocument(2, "answers.pdf"));
		question.setAnswer(new Answer(1, null, List.of(new AnswerRegion(answerFile, 1, 0.05, 0.05, 0.9, 0.25))));
		PrintableAssessmentPlan plan = new PrintableAssessmentPlan(List.of(), List.of(), List.of(question));
		PrintableAssessmentWriter writer = createWriter(tempDir);
		Path output = tempDir.resolve("oversized-question.pdf");
		try (PDDocument document = new PDDocument()) {
			writer.appendPaperTwo(document, createStudentTestFonts(), "Chemistry", 2027, 5, 60, plan);
			document.save(output.toFile());
		}
		try (PDDocument document = Loader.loadPDF(output.toFile())) {
			int headingPage = -1;
			int firstRegionPage = -1;
			int secondRegionPage = -1;
			int thirdRegionPage = -1;
			int headingCount = 0;
			for (int page = 1; page <= document.getNumberOfPages(); page++) {
				String text = extractPageText(document, page);
				if (text.contains("QUESTION 1 (6 marks)")) {
					headingPage = page;
					headingCount++;
				}
				if (text.contains("First captured Question region.")) {
					firstRegionPage = page;
				}
				if (text.contains("Second captured Question region.")) {
					secondRegionPage = page;
				}
				if (text.contains("Third captured Question region.")) {
					thirdRegionPage = page;
				}
			}
			assertTrue(headingPage > 0);

			// The heading must not be orphaned on a preceding page.
			assertEquals(headingPage, firstRegionPage);
			assertTrue(secondRegionPage > firstRegionPage);
			assertTrue(thirdRegionPage >= secondRegionPage);
			assertEquals(1, headingCount);
			verifyAdditionalPages(document);
		}
	}

	@Test
	void continuesAnswerGridBeyondTwentyQuestions() throws Exception {
		Path output = tempDir.resolve("extended-grid.pdf");
		try (PDDocument document = new PDDocument()) {
			PrintableMultipleChoiceGrid.appendAnswerGrid(document, createStudentTestFonts(), 23);
			document.save(output.toFile());
		}
		try (PDDocument document = Loader.loadPDF(output.toFile())) {
			assertEquals(2, document.getNumberOfPages());
			String firstPage = extractPageText(document, 1);
			String secondPage = extractPageText(document, 2);
			assertTrue(firstPage.contains("This section has 23 questions " + "and is worth 23 marks."));
			assertTrue(secondPage.contains("Section 1 (continued)"));
			List<String> rowNumbers = new PDFTextStripper().getText(document).lines().map(String::trim)
					.filter(line -> line.matches("\\d+\\.")).toList();
			assertEquals(IntStream.rangeClosed(1, 23).mapToObj(number -> number + ".").toList(), rowNumbers);
			assertFalse(firstPage.contains("Ensure you have filled"));
			assertTrue(secondPage.contains("Ensure you have filled"));
		}
	}

	@Test
	void createsMultipleChoiceBookletAndMatchingAnswerGrid() throws Exception {
		PrintableAssessmentPlan plan = createMultipleChoicePlan();
		byte[] sourceBefore = Files.readAllBytes(tempDir.resolve("questions.pdf"));
		PrintableAssessmentWriter writer = createWriter(tempDir);
		Path mcqPath = tempDir.resolve("MCQ.pdf");
		Path paperOnePath = tempDir.resolve("Paper 1.pdf");
		try (PDDocument mcq = new PDDocument(); PDDocument paperOne = new PDDocument()) {
			writer.appendMultipleChoiceBooklet(mcq, createStudentTestFonts(), "Chemistry", 2027, plan);
			writer.appendPaperOneOpening(paperOne, createStudentTestFonts(), "Chemistry", 2027, 5, 60, plan);
			mcq.save(mcqPath.toFile());
			paperOne.save(paperOnePath.toFile());
		}
		try (PDDocument mcq = Loader.loadPDF(mcqPath.toFile())) {
			assertTrue(mcq.getNumberOfPages() > 2);
			String cover = extractPageText(mcq, 1);
			assertTrue(cover.contains("Multiple choice question book"));
			assertTrue(cover.contains("Mock assessment 2027"));
			String firstContentPage = extractPageText(mcq, 2);
			assertTrue(firstContentPage.contains("Section 1"));
			assertTrue(firstContentPage.contains("Respond to these questions"));
			for (int pageNumber = 2; pageNumber <= mcq.getNumberOfPages(); pageNumber++) {
				String text = extractPageText(mcq, pageNumber);
				assertTrue(text.contains("THIS PAGE WILL NOT BE MARKED"));
				if (pageNumber > 2) {
					assertFalse(text.contains("Section 1"));
				}
			}
			String completeText = new PDFTextStripper().getText(mcq);
			List<String> headings = completeText.lines().map(String::trim).filter(line -> line.matches("QUESTION \\d+"))
					.toList();
			assertEquals(IntStream.rangeClosed(1, 10).mapToObj(number -> "QUESTION " + number).toList(), headings);
			for (int number = 1; number <= 10; number++) {
				assertTrue(completeText.contains("MCQ content " + number + "."));
			}
			String stimulus = "Common galvanic cell stimulus.";
			assertTrue(completeText.contains(stimulus));

			// Consecutive MCQs sharing a context reproduce
			// that stimulus only once.
			assertEquals(completeText.indexOf(stimulus), completeText.lastIndexOf(stimulus));
			assertTrue(completeText.indexOf(stimulus) < completeText.indexOf("QUESTION 1"));
		}
		try (PDDocument paperOne = Loader.loadPDF(paperOnePath.toFile())) {
			assertEquals(3, paperOne.getNumberOfPages());
			String cover = extractPageText(paperOne, 1);
			assertTrue(cover.contains("10 multiple choice questions"));
			String hatched = extractPageText(paperOne, 2);
			assertTrue(hatched.contains("DO NOT WRITE ON THIS PAGE"));
			String grid = extractPageText(paperOne, 3);
			assertTrue(grid.contains("This section has 10 questions " + "and is worth 10 marks."));
			assertTrue(grid.contains("Example:"));
			assertTrue(grid.contains("Ensure you have filled an answer " + "bubble for each question."));
			List<String> rowNumbers = grid.lines().map(String::trim).filter(line -> line.matches("\\d+\\.")).toList();
			assertEquals(IntStream.rangeClosed(1, 10).mapToObj(number -> number + ".").toList(), rowNumbers);
		}
		assertArrayEquals(sourceBefore, Files.readAllBytes(tempDir.resolve("questions.pdf")));
	}

	@Test
	void examinationOutputRequiresFreshPermittedAuthorityForEveryEntryPoint() throws Exception {
		PrintableAssessmentPlan plan = createWrittenAssessmentPlan();
		for (ContributorCorpusScope.Context context : List.of(ContributorCorpusScope.Context.CONTRIBUTOR,
				ContributorCorpusScope.Context.ASSIGNMENT_ONLY)) {
			PrintableAssessmentWriter writer = new PrintableAssessmentWriter(new PdfStore(tempDir),
					subject -> new ContributorCorpusScope(subject.getId(), context,
							context == ContributorCorpusScope.Context.CONTRIBUTOR ? UUID.randomUUID() : null,
							context == ContributorCorpusScope.Context.CONTRIBUTOR ? Set.of(1L) : Set.of()));
			try (PDDocument document = new PDDocument()) {
				assertThrows(IllegalStateException.class, () -> writer.appendPaperOne(document,
						createStudentTestFonts(), "Chemistry", 2027, 5, 60, plan));
				assertThrows(IllegalStateException.class, () -> writer.appendPaperTwo(document,
						createStudentTestFonts(), "Chemistry", 2027, 5, 60, plan));
				assertThrows(IllegalStateException.class, () -> writer.appendMultipleChoiceBooklet(document,
						createStudentTestFonts(), "Chemistry", 2027, plan));
				assertThrows(IllegalStateException.class,
						() -> writer.appendMarkingGuide(document, createGuideTestFonts(), "Chemistry", 2027, plan));
			}
			assertThrows(IllegalStateException.class,
					() -> writer.generate(new PrintableExamSettings("Chemistry", 2027, 5, 60, 5, 60), plan,
							tempDir.resolve("denied"),
							(_, guide) -> guide ? createGuideTestFonts() : createStudentTestFonts()));
		}
		assertFalse(Files.exists(tempDir.resolve("denied")));
		try (PDDocument document = new PDDocument()) {
			assertThrows(IllegalStateException.class, () -> new PrintableAssessmentWriter(new PdfStore(tempDir))
					.appendMarkingGuide(document, createGuideTestFonts(), "Chemistry", 2027, plan));
		}
	}

	@Test
	void examinationPublicationRechecksAuthorityAfterAllRendering() throws Exception {
		PrintableAssessmentPlan plan = createWrittenAssessmentPlan();
		AtomicInteger checks = new AtomicInteger();
		PrintableAssessmentWriter writer = new PrintableAssessmentWriter(new PdfStore(tempDir), subject -> {

			// The final publication boundary must independently
			// reject stale authority after flattening.
			if (checks.incrementAndGet() == 6) {
				throw new IllegalStateException("Authority changed before publication");
			}
			return new ContributorCorpusScope(subject.getId(), ContributorCorpusScope.Context.COORDINATOR, null,
					Set.of(1L));
		});
		Path output = tempDir.resolve("stale-examination");
		assertThrows(IllegalStateException.class,
				() -> writer.generate(new PrintableExamSettings("Chemistry", 2027, 5, 60, 5, 60), plan, output,
						(_, guide) -> guide ? createGuideTestFonts() : createStudentTestFonts()));
		assertEquals(6, checks.get());
		assertFalse(Files.exists(output));
		assertNoStagingDirectories();
	}

	@Test
	void generatesBookletsAndMatchingMarkingGuide() throws Exception {
		PrintableAssessmentPlan plan = createWrittenAssessmentPlan();
		PrintableExamSettings settings = new PrintableExamSettings("Chemistry", 2027, 5, 60, 10, 75);
		Path sourceQuestions = tempDir.resolve("questions.pdf");
		Path sourceAnswers = tempDir.resolve("answers.pdf");

		// Place identifiable text and graphics outside the selected
		// source regions of both the student and Answer documents.
		appendExcludedSentinel(sourceQuestions);
		appendExcludedSentinel(sourceAnswers);
		byte[] originalQuestions = Files.readAllBytes(sourceQuestions);
		byte[] originalAnswers = Files.readAllBytes(sourceAnswers);
		PrintableAssessmentWriter writer = createWriter(tempDir);
		Path output = tempDir.resolve("generated");
		Map<String, String> intermediateText = new HashMap<>();
		Map<String, List<ExpectedPage>> expectedPages = new HashMap<>();
		writer.generate(settings, plan, output, (_, guide) -> guide ? createGuideTestFonts() : createStudentTestFonts(),
				(destination, document) -> {
					String filename = destination.getFileName().toString();
					intermediateText.put(filename, new PDFTextStripper().getText(document));
					expectedPages.put(filename, captureExpectedPages(document));
					if (filename.equals("Chemistry-2027-Mock-Paper-1.pdf")) {
						int numberedPages = document.getNumberOfPages() - 2;
						assertTrue(extractPageText(document, 3).contains("1 of " + numberedPages));
						assertTrue(extractPageText(document, document.getNumberOfPages())
								.contains(numberedPages + " of " + numberedPages));
						verifyAdditionalPages(document);
					}
					PrintableAssessmentWriter.saveFlattenedDocument(destination, document);
				});
		List<String> filenames = List.of("Chemistry-2027-Mock-MCQ.pdf", "Chemistry-2027-Mock-Paper-1.pdf",
				"Chemistry-2027-Mock-Paper-2.pdf", "Chemistry-2027-Mock-Marking-Guide.pdf");
		for (String filename : filenames) {
			Path file = output.resolve(filename);
			assertTrue(Files.isRegularFile(file));

			// Verify the actual published PDF, not just the document
			// that existed before flattening.
			assertFlattenedDocument(file, expectedPages.get(filename));
			try (PDDocument document = Loader.loadPDF(file.toFile())) {
				assertEquals("QCAA 2026",
						document.getDocumentInformation().getCustomMetadataValue("Source examinations"));
			}
		}
		String mcq = intermediateText.get("Chemistry-2027-Mock-MCQ.pdf");
		String paperOne = intermediateText.get("Chemistry-2027-Mock-Paper-1.pdf");
		String paperTwo = intermediateText.get("Chemistry-2027-Mock-Paper-2.pdf");
		String guide = intermediateText.get("Chemistry-2027-Mock-Marking-Guide.pdf");
		assertTrue(mcq.contains("QUESTION 1"));
		assertTrue(mcq.contains("Select the correct species."));
		assertTrue(paperOne.contains("QUESTION 2 (5 marks)"));
		assertTrue(paperOne.contains("Working time — 60 minutes"));
		assertTrue(paperTwo.contains("QUESTION 1 (2 marks)"));
		assertTrue(paperTwo.contains("Working time — 75 minutes"));
		assertTrue(guide.contains("Equilibrium constant = 25"));
		assertTrue(guide.contains("Oxidation state = +3"));
		assertTrue(guide.contains("Short response: Paper 1"));
		assertTrue(guide.contains("Short response: Paper 2"));
		assertArrayEquals(originalQuestions, Files.readAllBytes(sourceQuestions));
		assertArrayEquals(originalAnswers, Files.readAllBytes(sourceAnswers));
		try (var files = Files.list(output)) {
			assertEquals(filenames.stream().sorted().toList(),
					files.map(path -> path.getFileName().toString()).sorted().toList());
		}
		assertNoStagingDirectories();

		// A second generation must not overwrite the original output.
		Path existingPaper = output.resolve("Chemistry-2027-Mock-Paper-1.pdf");
		byte[] originalOutput = Files.readAllBytes(existingPaper);
		assertThrows(FileAlreadyExistsException.class, () -> writer.generate(settings, plan, output,
				(_, markingGuide) -> markingGuide ? createGuideTestFonts() : createStudentTestFonts()));
		assertArrayEquals(originalOutput, Files.readAllBytes(existingPaper));
	}

	@Test
	void generatesCompleteShortResponsePapers() throws Exception {
		PrintableAssessmentPlan plan = createWrittenAssessmentPlan();
		PrintableAssessmentWriter writer = createWriter(tempDir);
		Path paperOnePath = tempDir.resolve("Paper 1.pdf");
		Path paperTwoPath = tempDir.resolve("Paper 2.pdf");
		try (PDDocument paperOne = new PDDocument(); PDDocument paperTwo = new PDDocument()) {
			writer.appendPaperOne(paperOne, createStudentTestFonts(), "Chemistry", 2027, 5, 60, plan);
			writer.appendPaperTwo(paperTwo, createStudentTestFonts(), "Chemistry", 2027, 10, 75, plan);
			paperOne.save(paperOnePath.toFile());
			paperTwo.save(paperTwoPath.toFile());
		}
		try (PDDocument paperOne = Loader.loadPDF(paperOnePath.toFile());
				PDDocument paperTwo = Loader.loadPDF(paperTwoPath.toFile())) {
			String first = new PDFTextStripper().getText(paperOne);
			String second = new PDFTextStripper().getText(paperTwo);
			assertTrue(first.contains("Section 2"));
			assertTrue(first.contains("QUESTION 2 (5 marks)"));
			assertTrue(first.contains("Calculate the equilibrium constant."));
			assertTrue(first.contains("Explain the effect of temperature."));
			assertTrue(second.contains("Section 1"));
			assertTrue(second.contains("QUESTION 1 (2 marks)"));
			assertFalse(second.contains("QUESTION 2 (5 marks)"));
			verifyAdditionalPages(paperOne);
			verifyAdditionalPages(paperTwo);
		}
	}

	@Test
	@EnabledOnOs(OS.WINDOWS)
	void generatesExaminationFromAuthenticQcaaDocuments() throws Exception {
		String directory = System.getProperty("exam.authentic.dir", "");
		Assumptions.assumeTrue(!directory.isBlank(), "Authentic examination directory not supplied.");
		Path sourceDirectory = Path.of(directory);
		String mcqFilename = "snr_chemistry_25_ea_p1_mc_question.pdf";
		String paperOneFilename = "snr_chemistry_25_ea_p1_question_response.pdf";
		String paperTwoFilename = "snr_chemistry_25_ea_p2_question_response.pdf";
		String guideFilename = "snr_chemistry_25_ea_mark_guide.pdf";
		List<String> filenames = List.of(mcqFilename, paperOneFilename, paperTwoFilename, guideFilename);
		Map<String, byte[]> originalBytes = new HashMap<>();
		for (String filename : filenames) {
			Path path = sourceDirectory.resolve(filename);
			assertTrue(Files.isRegularFile(path), "Missing authentic source: " + path);
			originalBytes.put(filename, Files.readAllBytes(path));
		}
		Subject subject = new Subject(1, "Chemistry");
		Exam exam = new Exam(1, subject, new ExamProvider(1, "QCAA"), 2025, "External");
		ExamBooklet mcqBooklet = new ExamBooklet(1, exam, "Multiple choice", new SourceDocument(1, mcqFilename));
		ExamBooklet paperOneBooklet = new ExamBooklet(2, exam, "Paper 1", new SourceDocument(2, paperOneFilename));
		ExamBooklet paperTwoBooklet = new ExamBooklet(3, exam, "Paper 2", new SourceDocument(3, paperTwoFilename));
		AnswerFile answerFile = new AnswerFile(1, exam, "Marking guide", new SourceDocument(4, guideFilename));
		CurriculumNode classification = createClassification(subject);

		// Reverse the original MCQ order to exercise numbering.
		Question mcqTwo = new Question(1, mcqBooklet, "2", "", 1,
				List.of(authenticQuestionRegion(mcqBooklet, 2, 40, 382, 555, 505)), classification, false, null, null,
				QuestionResponseType.MULTIPLE_CHOICE);
		mcqTwo.setAnswer(new Answer(1, "C", List.of()));
		Question mcqOne = new Question(2, mcqBooklet, "1", "", 1,
				List.of(authenticQuestionRegion(mcqBooklet, 2, 40, 193, 555, 333)), classification, false, null, null,
				QuestionResponseType.MULTIPLE_CHOICE);
		mcqOne.setAnswer(new Answer(2, "A", List.of()));
		SourceQuestion source24 = new SourceQuestion(1, paperOneBooklet, "24");
		SharedQuestionContext context24 = new SharedQuestionContext(1, paperOneBooklet, "Citronellol stimulus",
				List.of(authenticContextRegion(5, 56, 208, 552, 305)));
		Question question24b = new Question(3, paperOneBooklet, "24b", "", 2,
				List.of(authenticQuestionRegion(paperOneBooklet, 5, 68, 407, 552, 600)), classification, false,
				source24, context24, QuestionResponseType.WRITTEN_RESPONSE);
		question24b.setAnswer(new Answer(3, null, List.of(authenticAnswerRegion(answerFile, 7, 85, 130, 786, 352))));
		Question question24a = new Question(4, paperOneBooklet, "24a", "", 2,
				List.of(authenticQuestionRegion(paperOneBooklet, 5, 68, 312, 552, 398)), classification, false,
				source24, context24, QuestionResponseType.WRITTEN_RESPONSE);
		question24a.setAnswer(new Answer(4, null, List.of(authenticAnswerRegion(answerFile, 7, 85, 95, 786, 130))));
		SourceQuestion source1 = new SourceQuestion(2, paperTwoBooklet, "1");
		SharedQuestionContext context1 = new SharedQuestionContext(2, paperTwoBooklet, "Galvanic cell stimulus",
				List.of(authenticContextRegion(4, 42, 90, 540, 315)));
		Question question1b = new Question(5, paperTwoBooklet, "1b", "", 2,
				List.of(authenticQuestionRegion(paperTwoBooklet, 4, 54, 385, 538, 532)), classification, false, source1,
				context1, QuestionResponseType.WRITTEN_RESPONSE);
		question1b.setAnswer(new Answer(5, null, List.of(authenticAnswerRegion(answerFile, 13, 85, 151, 786, 252))));
		PrintableAssessmentPlan plan = new PrintableAssessmentPlan(List.of(mcqTwo, mcqOne),
				List.of(question24b, question24a), List.of(question1b));
		PrintableExamSettings settings = new PrintableExamSettings("Chemistry", 2027, 5, 30, 5, 20);
		PrintableAssessmentWriter writer = createWriter(sourceDirectory);
		Path output = tempDir.resolve("authentic-generated");
		Path fontDirectory = PrintableExamFonts.windowsFontDirectory();
		Map<String, String> text = generateAndInspect(writer, settings, plan, output,
				(document, guide) -> guide ? PrintableExamFonts.loadMarkingGuide(document, fontDirectory)
						: PrintableExamFonts.loadStudent(document, fontDirectory));
		String mcq = text.get("Chemistry-2027-Mock-MCQ.pdf");
		String paperOne = text.get("Chemistry-2027-Mock-Paper-1.pdf");
		String paperTwo = text.get("Chemistry-2027-Mock-Paper-2.pdf");
		String guide = text.get("Chemistry-2027-Mock-Marking-Guide.pdf");
		assertTrue(mcq.contains("QUESTION 1"));
		assertTrue(mcq.contains("QUESTION 2"));
		assertTrue(paperOne.contains("QUESTION 3 (4 marks)"));
		assertTrue(paperTwo.contains("QUESTION 1 (2 marks)"));
		assertTrue(paperOne.contains("END OF PAPER"));
		assertTrue(paperTwo.contains("END OF PAPER"));
		assertTrue(guide.contains("Multiple choice"));
		assertTrue(guide.contains("Short response: Paper 1"));
		assertTrue(guide.contains("Short response: Paper 2"));
		Path inspection = Path.of("target", "pdf-feasibility", "authentic-examination").toAbsolutePath();
		Files.createDirectories(inspection);
		for (String filename : List.of("Chemistry-2027-Mock-MCQ.pdf", "Chemistry-2027-Mock-Paper-1.pdf",
				"Chemistry-2027-Mock-Paper-2.pdf", "Chemistry-2027-Mock-Marking-Guide.pdf")) {
			Files.copy(output.resolve(filename), inspection.resolve(filename), StandardCopyOption.REPLACE_EXISTING);
		}

		// Confirm that the authentic source files remain unchanged.
		for (String filename : filenames) {
			assertArrayEquals(originalBytes.get(filename), Files.readAllBytes(sourceDirectory.resolve(filename)));
		}
		System.out.println("Authentic examination: " + inspection);
	}

	@Test
	void generatesLandscapeMarkingGuideWithMixedProviders() throws Exception {
		PrintableAssessmentPlan plan = createMixedAssessmentPlan();
		PrintableAssessmentWriter writer = createWriter(tempDir);
		Path output = tempDir.resolve("Marking Guide.pdf");
		try (PDDocument document = new PDDocument()) {
			writer.appendMarkingGuide(document, createGuideTestFonts(), "Chemistry", 2027, plan);
			document.save(output.toFile());
		}
		try (PDDocument document = Loader.loadPDF(output.toFile())) {
			assertTrue(document.getNumberOfPages() >= 4);

			// Cover and multiple-choice Answer table are portrait.
			for (int index = 0; index < 2; index++) {
				PDRectangle mediaBox = document.getPage(index).getMediaBox();
				assertTrue(mediaBox.getHeight() > mediaBox.getWidth());
			}
			String cover = extractPageText(document, 1);
			assertTrue(cover.contains("Chemistry marking guide"));
			assertTrue(cover.contains("Mock assessment 2027"));
			String multipleChoice = extractPageText(document, 2);
			assertTrue(multipleChoice.contains("Multiple choice"));
			assertTrue(multipleChoice.contains("Response"));
			assertTrue(multipleChoice.matches("(?s).*\\b1\\s+C\\b.*"));
			for (int index = 2; index < document.getNumberOfPages(); index++) {
				PDRectangle mediaBox = document.getPage(index).getMediaBox();
				assertEquals(PDRectangle.A4.getHeight(), mediaBox.getWidth(), 0.01f);
				assertEquals(PDRectangle.A4.getWidth(), mediaBox.getHeight(), 0.01f);
			}
			String text = new PDFTextStripper().getText(document);
			assertTrue(text.contains("Short response: Paper 1"));
			assertTrue(text.contains("Short response: Paper 2"));
			assertTrue(text.contains("Sample response"));
			assertTrue(text.contains("The response:"));
			assertTrue(text.contains("Notes"));
			int first = text.indexOf("Equilibrium constant = 25");
			int nonQcaa = text.indexOf("NEAP worked solution.");
			int second = text.indexOf("The reaction is endothermic.");
			int paperTwo = text.indexOf("Oxidation state = +3");
			assertTrue(first >= 0);
			assertTrue(nonQcaa > first);
			assertTrue(second > nonQcaa);
			assertTrue(paperTwo > second);
			assertTrue(text.contains("Question 3"));
			assertTrue(text.contains("Source: NEAP 2026"));

			// The original QCAA identifiers remain in the
			// underlying PDF data. The new identifiers are visible
			// overlays and must also be present in the document.
			assertTrue(text.contains("Source: QCAA 2026"));
		}
	}

	@Test
	void generatesMarkingGuideWhenOriginalIdentifierWasNotCaptured() throws Exception {
		Path answerPath = tempDir.resolve("answers.pdf");
		try (PDDocument source = new PDDocument()) {
			PDPage page = new PDPage(new PDRectangle(PDRectangle.A4.getHeight(), PDRectangle.A4.getWidth()));
			source.addPage(page);
			try (PDPageContentStream stream = new PDPageContentStream(source, page)) {
				PrintableExamFonts fonts = createGuideTestFonts();
				PrintableExamPage.writeText(stream, page, fonts.bold(), 11, 85, 70, "Q");
				PrintableExamPage.writeText(stream, page, fonts.bold(), 11, 115, 70, "Sample response");
				PrintableExamPage.writeText(stream, page, fonts.bold(), 11, 380, 70, "The response:");
				PrintableExamPage.writeText(stream, page, fonts.regular(), 11, 85, 100, "22");
				PrintableExamPage.writeText(stream, page, fonts.regular(), 11, 120, 100, "Concentration = 22 mol/L");
				PrintableExamPage.writeText(stream, page, fonts.regular(), 11, 380, 100, "Correct calculation");
			}
			source.save(answerPath.toFile());
		}
		ExamBooklet booklet = createBooklet();
		CurriculumNode classification = createClassification(booklet.getExam().getSubject());
		Question question = new Question(1, booklet, "22", "", 2,
				List.of(new QuestionRegion(booklet, 1, 0.05, 0.05, 0.9, 0.25)), classification, false, null, null,
				QuestionResponseType.WRITTEN_RESPONSE);
		AnswerFile answerFile = new AnswerFile(1, booklet.getExam(), "Marking guide",
				new SourceDocument(2, "answers.pdf"));
		float pageWidth = PDRectangle.A4.getHeight();
		float pageHeight = PDRectangle.A4.getWidth();

		// The capture starts in the Sample response column.
		// Original Question number 22 is intentionally excluded.
		question.setAnswer(new Answer(1, null, List.of(
				new AnswerRegion(answerFile, 1, 110 / pageWidth, 80 / pageHeight, 650 / pageWidth, 70 / pageHeight))));
		PrintableAssessmentPlan plan = new PrintableAssessmentPlan(List.of(), List.of(question), List.of());
		byte[] original = Files.readAllBytes(answerPath);
		try (PDDocument source = Loader.loadPDF(answerPath.toFile())) {
			float responseColumn = PrintablePdfRegionWriter.sampleResponseColumnLeft(source, 1);
			assertEquals(108, responseColumn, 0.5f);
		}
		Path output = tempDir.resolve("guide-with-reconstructed-column.pdf");
		PrintableAssessmentWriter writer = createWriter(tempDir);
		try (PDDocument document = new PDDocument()) {
			writer.appendMarkingGuide(document, createGuideTestFonts(), "Chemistry", 2027, plan);
			document.save(output.toFile());
		}
		try (PDDocument document = Loader.loadPDF(output.toFile())) {
			assertEquals(2, document.getNumberOfPages());
			String text = extractPageText(document, 2);
			assertTrue(text.lines().map(String::trim).anyMatch("1"::equals));

			// An identical number occurring in an actual answer
			// must not be mistaken for an original Question label.
			assertTrue(text.contains("Concentration = 22 mol/L"));
			assertTrue(text.contains("Correct calculation"));
			assertTrue(text.contains("Source: QCAA 2026"));
		}
		assertArrayEquals(original, Files.readAllBytes(answerPath));
	}

	@Test
	void generatesMarkingGuideWithOversizedQcaaAnswer() throws Exception {
		Path answerPath = tempDir.resolve("oversized-answers.pdf");
		float pageWidth = PDRectangle.A4.getHeight();
		float pageHeight = PDRectangle.A4.getWidth();
		try (PDDocument source = new PDDocument()) {
			PrintableExamFonts fonts = createGuideTestFonts();
			for (int index = 0; index < 2; index++) {
				PDPage page = new PDPage(new PDRectangle(pageWidth, pageHeight));
				source.addPage(page);
				try (PDPageContentStream stream = new PDPageContentStream(source, page)) {
					PrintableExamPage.writeText(stream, page, fonts.bold(), 11, 85, 70, "Q");
					PrintableExamPage.writeText(stream, page, fonts.bold(), 11, 115, 70, "Sample response");
					PrintableExamPage.writeText(stream, page, fonts.bold(), 11, 380, 70, "The response:");
					if (index == 0) {
						PrintableExamPage.writeText(stream, page, fonts.regular(), 11, 120, 100, "Ordinary response");
					} else {
						PrintableExamPage.writeText(stream, page, fonts.regular(), 11, 130, 100,
								"Tall response begins");
						PrintableExamPage.writeText(stream, page, fonts.regular(), 11, 130, 510, "Tall response ends");

						// Visible markers near opposite corners of
						// the captured region detect clipping.
						stream.setNonStrokingColor(Color.BLUE);
						stream.addRect(111, pageHeight - 91, 10, 10);
						stream.fill();
						stream.setNonStrokingColor(Color.GREEN);
						stream.addRect(749, pageHeight - 529, 10, 10);
						stream.fill();
					}
				}
			}
			source.save(answerPath.toFile());
		}
		byte[] original = Files.readAllBytes(answerPath);
		ExamBooklet booklet = createBooklet();
		CurriculumNode classification = createClassification(booklet.getExam().getSubject());
		AnswerFile answerFile = new AnswerFile(1, booklet.getExam(), "Marking guide",
				new SourceDocument(2, "oversized-answers.pdf"));
		List<Question> questions = new ArrayList<>();
		for (int number = 1; number <= 3; number++) {
			Question question = new Question(number, booklet, Integer.toString(number + 16), "", 2,
					List.of(new QuestionRegion(booklet, 1, 0.05, 0.05, 0.9, 0.25)), classification, false, null, null,
					QuestionResponseType.WRITTEN_RESPONSE);
			boolean oversized = number == 2;

			// At the standard table width, the tall region exceeds
			// the vertical space available on a fresh guide page.
			AnswerRegion region = new AnswerRegion(answerFile, oversized ? 2 : 1, 110 / pageWidth, 80 / pageHeight,
					650 / pageWidth, (oversized ? 450 : 70) / pageHeight);
			question.setAnswer(new Answer(number, null, List.of(region)));
			questions.add(question);
		}
		PrintableAssessmentPlan plan = new PrintableAssessmentPlan(List.of(), questions, List.of());
		PrintableAssessmentWriter writer = createWriter(tempDir);
		Path output = tempDir.resolve("oversized-marking-guide.pdf");
		try (PDDocument document = new PDDocument()) {
			writer.appendMarkingGuide(document, createGuideTestFonts(), "Chemistry", 2027, plan);
			document.save(output.toFile());
		}
		try (PDDocument document = Loader.loadPDF(output.toFile())) {

			// Cover, ordinary Answer, oversized Answer,
			// and subsequent ordinary Answer.
			assertEquals(4, document.getNumberOfPages());
			for (int index = 1; index < document.getNumberOfPages(); index++) {
				PDRectangle mediaBox = document.getPage(index).getMediaBox();
				assertEquals(pageWidth, mediaBox.getWidth(), 0.01f);
				assertEquals(pageHeight, mediaBox.getHeight(), 0.01f);
			}
			String first = extractPageText(document, 2);
			String oversized = extractPageText(document, 3);
			String last = extractPageText(document, 4);
			assertTrue(first.contains("Ordinary response"));
			assertTrue(oversized.contains("Tall response begins"));
			assertTrue(oversized.contains("Tall response ends"));
			assertTrue(oversized.contains("Sample response"));
			assertTrue(oversized.contains("Source: QCAA 2026"));
			assertTrue(last.contains("Ordinary response"));
			assertTrue(first.lines().map(String::trim).anyMatch("1"::equals));
			assertTrue(oversized.lines().map(String::trim).anyMatch("2"::equals));
			assertTrue(last.lines().map(String::trim).anyMatch("3"::equals));
			PDFRenderer renderer = new PDFRenderer(document);
			BufferedImage rendered = renderer.renderImageWithDPI(2, 72);
			try {
				int bluePixels = 0;
				int greenPixels = 0;
				int firstMarkerY = rendered.getHeight();
				int lastMarkerY = -1;
				for (int y = 0; y < rendered.getHeight(); y++) {
					for (int x = 0; x < rendered.getWidth(); x++) {
						int rgb = rendered.getRGB(x, y);
						int red = (rgb >> 16) & 0xff;
						int green = (rgb >> 8) & 0xff;
						int blue = rgb & 0xff;
						if (blue > 200 && red < 50 && green < 50) {
							bluePixels++;
							firstMarkerY = Math.min(firstMarkerY, y);
						}
						if (green > 200 && red < 50 && blue < 50) {
							greenPixels++;
							lastMarkerY = Math.max(lastMarkerY, y);
						}
					}
				}

				// Both ends of the captured Answer must remain
				// visible and within the printable page.
				assertTrue(bluePixels > 40);
				assertTrue(greenPixels > 40);
				assertTrue(firstMarkerY >= 54);
				assertTrue(lastMarkerY < rendered.getHeight() - 54);
				assertTrue(lastMarkerY - firstMarkerY > 350);
			} finally {
				rendered.flush();
			}
			BufferedImage firstPage = renderer.renderImageWithDPI(1, 72);
			BufferedImage reducedPage = renderer.renderImageWithDPI(2, 72);
			BufferedImage lastPage = renderer.renderImageWithDPI(3, 72);
			try {

				// The normal table header extends to this position,
				// whereas the reduced-width header does not.
				assertFalse(firstPage.getRGB(770, 90) == Color.WHITE.getRGB());
				assertEquals(Color.WHITE.getRGB(), reducedPage.getRGB(770, 90));
				assertEquals(firstPage.getRGB(770, 90), lastPage.getRGB(770, 90));
			} finally {
				firstPage.flush();
				reducedPage.flush();
				lastPage.flush();
			}
		}

		// Marking-guide generation must not modify the source PDF.
		assertArrayEquals(original, Files.readAllBytes(answerPath));
	}

	@Test
	void generatesMcqOnlyExaminationWithoutWrittenResponsePages() throws IOException {
		PrintableAssessmentPlan full = createWrittenAssessmentPlan();
		PrintableAssessmentPlan plan = new PrintableAssessmentPlan(
				full.getMultipleChoice().stream().map(PrintableQuestionNumbering.NumberedQuestion::question).toList(),
				List.of(), List.of());
		PrintableExamSettings settings = new PrintableExamSettings("Chemistry", 2027, 5, 60, 5, 60);
		PrintableAssessmentWriter writer = createWriter(tempDir);
		Path output = tempDir.resolve("mcq-only");
		Map<String, String> text = generateAndInspect(writer, settings, plan, output,
				(_, guide) -> guide ? createGuideTestFonts() : createStudentTestFonts());
		try (var files = Files.list(output)) {
			assertEquals(
					List.of("Chemistry-2027-Mock-MCQ.pdf", "Chemistry-2027-Mock-Marking-Guide.pdf",
							"Chemistry-2027-Mock-Paper-1.pdf"),
					files.map(path -> path.getFileName().toString()).sorted().toList());
		}
		String mcq = text.get("Chemistry-2027-Mock-MCQ.pdf");
		String paperOne = text.get("Chemistry-2027-Mock-Paper-1.pdf");
		String guide = text.get("Chemistry-2027-Mock-Marking-Guide.pdf");
		assertTrue(mcq.contains("Select the correct species."));
		assertTrue(paperOne.contains("Section 1"));
		assertFalse(paperOne.contains("Section 2"));
		assertFalse(paperOne.contains("ADDITIONAL PAGE FOR STUDENT RESPONSES"));
		assertTrue(guide.contains("Multiple choice"));
		assertFalse(guide.contains("Short response: Paper 1"));
		assertFalse(guide.contains("Short response: Paper 2"));
		assertFalse(Files.exists(output.resolve("Chemistry-2027-Mock-Paper-2.pdf")));
	}

	@Test
	void generatesPaperOneOnlyWithOneCombinedMarkingGuide() throws Exception {
		PrintableAssessmentPlan full = createWrittenAssessmentPlan();
		PrintableAssessmentPlan plan = new PrintableAssessmentPlan(
				full.getMultipleChoice().stream().map(PrintableQuestionNumbering.NumberedQuestion::question).toList(),
				full.getPaperOne().stream().map(PrintableQuestionNumbering.NumberedQuestion::question).toList(),
				List.of());
		PrintableExamSettings settings = new PrintableExamSettings("Chemistry", 2027, 5, 60, 10, 75);
		PrintableAssessmentWriter writer = createWriter(tempDir);
		Path output = tempDir.resolve("paper-one-only");
		Map<String, String> text = generateAndInspect(writer, settings, plan, output,
				(_, guide) -> guide ? createGuideTestFonts() : createStudentTestFonts());
		try (var files = Files.list(output)) {
			assertEquals(
					List.of("Chemistry-2027-Mock-MCQ.pdf", "Chemistry-2027-Mock-Marking-Guide.pdf",
							"Chemistry-2027-Mock-Paper-1.pdf"),
					files.map(path -> path.getFileName().toString()).sorted().toList());
		}
		String mcq = text.get("Chemistry-2027-Mock-MCQ.pdf");
		String paperOne = text.get("Chemistry-2027-Mock-Paper-1.pdf");
		String guide = text.get("Chemistry-2027-Mock-Marking-Guide.pdf");
		assertTrue(mcq.contains("Select the correct species."));

		// Paper 1 numbering continues after the MCQ section.
		assertTrue(paperOne.contains("QUESTION 2 (5 marks)"));
		assertTrue(guide.contains("Multiple choice"));
		assertTrue(guide.contains("Short response: Paper 1"));
		assertTrue(guide.contains("Equilibrium constant = 25"));
		assertTrue(guide.contains("The reaction is endothermic."));
		assertFalse(guide.contains("Short response: Paper 2"));
		assertFalse(guide.contains("Oxidation state = +3"));
		assertFalse(Files.exists(output.resolve("Chemistry-2027-Mock-Paper-2.pdf")));
	}

	@Test
	void generatesWrittenPaperOneWithoutEmptyMcqOrPaperTwoBooklets() throws Exception {
		PrintableAssessmentPlan full = createWrittenAssessmentPlan();
		PrintableAssessmentPlan plan = new PrintableAssessmentPlan(List.of(),
				full.getPaperOne().stream().map(PrintableQuestionNumbering.NumberedQuestion::question).toList(),
				List.of());
		PrintableExamSettings settings = new PrintableExamSettings("Chemistry", 2027, 5, 60, 10, 75);
		PrintableAssessmentWriter writer = createWriter(tempDir);
		Path output = tempDir.resolve("written-paper-one-only");
		Map<String, String> text = generateAndInspect(writer, settings, plan, output,
				(_, guide) -> guide ? createGuideTestFonts() : createStudentTestFonts());
		try (var files = Files.list(output)) {
			assertEquals(List.of("Chemistry-2027-Mock-Marking-Guide.pdf", "Chemistry-2027-Mock-Paper-1.pdf"),
					files.map(path -> path.getFileName().toString()).sorted().toList());
		}
		String paperOne = text.get("Chemistry-2027-Mock-Paper-1.pdf");
		String guide = text.get("Chemistry-2027-Mock-Marking-Guide.pdf");

		// Without MCQs, written Question numbering begins at one.
		assertTrue(paperOne.contains("QUESTION 1 (5 marks)"));
		assertTrue(guide.contains("Short response: Paper 1"));
		assertTrue(guide.contains("Equilibrium constant = 25"));
		assertFalse(guide.contains("Short response: Paper 2"));
		assertFalse(Files.exists(output.resolve("Chemistry-2027-Mock-MCQ.pdf")));
		assertFalse(Files.exists(output.resolve("Chemistry-2027-Mock-Paper-2.pdf")));
	}

	@Test
	void hodExaminationOutputRemainsFunctionalWithoutManagedFinalisation() throws Exception {
		PrintableAssessmentPlan plan = createWrittenAssessmentPlan();
		PrintableAssessmentWriter writer = new PrintableAssessmentWriter(new PdfStore(tempDir),
				subject -> new ContributorCorpusScope(subject.getId(), ContributorCorpusScope.Context.HOD, null,
						Set.of(1L)));
		Path output = tempDir.resolve("hod-output");
		Map<String, String> text = generateAndInspect(writer,
				new PrintableExamSettings("Chemistry", 2027, 5, 60, 5, 60), plan, output,
				(_, guide) -> guide ? createGuideTestFonts() : createStudentTestFonts());
		assertTrue(text.get("Chemistry-2027-Mock-Marking-Guide.pdf").contains("Equilibrium constant = 25"));
		assertTrue(Files.exists(output.resolve("Chemistry-2027-Mock-Paper-2.pdf")));
	}

	@Test
	void keepsConsecutiveMultipleChoiceQuestionsWithTheirSharedContext() throws Exception {
		PrintableAssessmentPlan base = createMultipleChoicePlan();
		var original = base.getMultipleChoice();

		// Place two unrelated Questions before the two
		// Questions that share a common stimulus.
		PrintableAssessmentPlan plan = new PrintableAssessmentPlan(List.of(original.get(2).question(),
				original.get(3).question(), original.get(0).question(), original.get(1).question()), List.of(),
				List.of());
		PrintableAssessmentWriter writer = createWriter(tempDir);
		Path output = tempDir.resolve("grouped-multiple-choice.pdf");
		try (PDDocument document = new PDDocument()) {
			writer.appendMultipleChoiceBooklet(document, createStudentTestFonts(), "Chemistry", 2027, plan);
			document.save(output.toFile());
		}
		try (PDDocument document = Loader.loadPDF(output.toFile())) {
			assertEquals(3, document.getNumberOfPages());
			String firstContentPage = extractPageText(document, 2);
			String secondContentPage = extractPageText(document, 3);
			assertTrue(firstContentPage.contains("QUESTION 1"));
			assertTrue(firstContentPage.contains("MCQ content 3."));
			assertTrue(firstContentPage.contains("QUESTION 2"));
			assertTrue(firstContentPage.contains("MCQ content 4."));

			// No part of the next group may appear at the
			// bottom of the preceding page.
			assertFalse(firstContentPage.contains("Common galvanic cell stimulus."));
			assertFalse(firstContentPage.contains("QUESTION 3"));
			assertFalse(firstContentPage.contains("QUESTION 4"));

			// The complete stimulus and both dependent
			// Questions must appear on the same page.
			assertTrue(secondContentPage.contains("Common galvanic cell stimulus."));
			assertTrue(secondContentPage.contains("QUESTION 3"));
			assertTrue(secondContentPage.contains("MCQ content 1."));
			assertTrue(secondContentPage.contains("QUESTION 4"));
			assertTrue(secondContentPage.contains("MCQ content 2."));
			assertTrue(secondContentPage.contains("THIS PAGE WILL NOT BE MARKED"));
			assertTrue(secondContentPage.indexOf("Common galvanic cell stimulus.") < secondContentPage
					.indexOf("QUESTION 3"));
		}
	}

	@Test
	void keepsWrittenQuestionHeadingAndSelectedPartsTogether() throws Exception {
		PrintableAssessmentPlan base = createWrittenAssessmentPlan();

		// Place a standalone short-response Question before
		// the two selected parts of a multipart Question.
		PrintableAssessmentPlan plan = new PrintableAssessmentPlan(
				base.getMultipleChoice().stream().map(PrintableQuestionNumbering.NumberedQuestion::question).toList(),
				List.of(base.getPaperTwo().getFirst().question(), base.getPaperOne().get(0).question(),
						base.getPaperOne().get(1).question()),
				List.of());
		PrintableAssessmentWriter writer = createWriter(tempDir);
		Path output = tempDir.resolve("grouped-short-response.pdf");
		try (PDDocument document = new PDDocument()) {
			writer.appendPaperOne(document, createStudentTestFonts(), "Chemistry", 2027, 5, 60, plan);
			document.save(output.toFile());
		}
		try (PDDocument document = Loader.loadPDF(output.toFile())) {

			// Page 1: cover.
			// Page 2: hatched page.
			// Page 3: MCQ response grid.
			// Page 4: first short-response Question.
			// Page 5: complete multipart Question.
			String firstResponsePage = extractPageText(document, 4);
			String secondResponsePage = extractPageText(document, 5);
			assertTrue(firstResponsePage.contains("QUESTION 2 (2 marks)"));
			assertTrue(firstResponsePage.contains("Determine the oxidation state."));
			assertFalse(firstResponsePage.contains("QUESTION 3 (5 marks)"));
			assertFalse(firstResponsePage.contains("Calculate the equilibrium constant."));
			assertTrue(secondResponsePage.contains("QUESTION 3 (5 marks)"));
			assertTrue(secondResponsePage.contains("Calculate the equilibrium constant."));
			assertTrue(secondResponsePage.contains("Explain the effect of temperature."));
		}
	}

	@Test
	void locatesPartLabelAfterInitialStimulusRegion() throws Exception {
		PrintableAssessmentPlan base = createWrittenAssessmentPlan();
		Question original = base.getPaperOne().getFirst().question();
		ExamBooklet booklet = original.getBooklet();
		Question question = new Question(original.getId(), booklet, "12b", "", original.getMarks(),
				List.of(new QuestionRegion(booklet, 1, 0.05, 0.05, 0.9, 0.25),
						new QuestionRegion(booklet, 2, 0.05, 0.05, 0.9, 0.25)),
				createClassification(booklet.getExam().getSubject()), false, new SourceQuestion(1, booklet, "12"), null,
				QuestionResponseType.WRITTEN_RESPONSE);
		question.setAnswer(original.getAnswer());
		PrintableAssessmentPlan plan = new PrintableAssessmentPlan(List.of(), List.of(), List.of(question));
		PrintableAssessmentWriter writer = createWriter(tempDir);
		Path output = tempDir.resolve("later-part-label.pdf");
		try (PDDocument document = new PDDocument()) {
			writer.appendPaperTwo(document, createStudentTestFonts(), "Chemistry", 2027, 5, 60, plan);
			document.save(output.toFile());
		}
		String text = extractText(output);
		assertTrue(text.contains("QUESTION 1 (2 marks)"));
		assertTrue(text.contains("Select the correct species."));
		assertTrue(text.contains("Calculate the equilibrium constant."));
	}

	@Test
	void rejectsIncorrectlyCapturedPartIdentifier() throws Exception {
		PrintableAssessmentPlan base = createWrittenAssessmentPlan();
		Question original = base.getPaperOne().getFirst().question();

		// Replace the source with a different printed part
		// while retaining the stored Question code 12b.
		createPdf(tempDir.resolve("questions.pdf"),
				List.of("Stimulus.", "c) Describe the reaction.", "Other content.", "Other content."));
		PrintableAssessmentPlan plan = new PrintableAssessmentPlan(List.of(), List.of(), List.of(original));
		PrintableAssessmentWriter writer = createWriter(tempDir);
		try (PDDocument document = new PDDocument()) {
			IOException failure = assertThrows(IOException.class,
					() -> writer.appendPaperTwo(document, createStudentTestFonts(), "Chemistry", 2027, 5, 60, plan));
			assertTrue(failure.getMessage().contains("Q12b"));
			assertTrue(failure.getMessage().contains("Cannot locate original part identifier"));
		}
	}

	@Test
	void rejectsQuestionGroupTooLargeForOnePage() throws Exception {
		try (PDDocument document = new PDDocument()) {
			PrintablePageWriter writer = new PrintablePageWriter(document, createStudentTestFonts());
			IOException failure = assertThrows(IOException.class,
					() -> writer.reserveGroup(10000, "Questions 7–8 and their Shared Context"));
			assertTrue(failure.getMessage().contains("cannot fit together on one examination page"));
			assertEquals(0, document.getNumberOfPages());
		}
	}

	@Test
	void rejectsQuestionWithoutCompleteAnswer() throws Exception {
		ExamBooklet booklet = createBooklet();
		Question question = new Question(1, booklet, "7", "", 1,
				List.of(new QuestionRegion(booklet, 1, 0.05, 0.05, 0.9, 0.25)),
				createClassification(booklet.getExam().getSubject()), false, null, null,
				QuestionResponseType.MULTIPLE_CHOICE);
		assertFalse(PrintableAssessmentWriter.canSelect(question));
		assertThrows(IllegalArgumentException.class,
				() -> new PrintableAssessmentPlan(List.of(question), List.of(), List.of()));
		question.setAnswer(new Answer(1, "B", List.of()));
		assertTrue(PrintableAssessmentWriter.canSelect(question));
		PrintableAssessmentPlan plan = new PrintableAssessmentPlan(List.of(question), List.of(), List.of());
		assertEquals(1, plan.getMultipleChoiceCount());
	}

	@Test
	void rejectsStalePaperTwoInPaperOneOnlyOutputDirectory() throws Exception {
		PrintableAssessmentPlan plan = createMultipleChoicePlan();
		PrintableExamSettings settings = new PrintableExamSettings("Chemistry", 2027, 5, 60, 10, 75);
		PrintableAssessmentWriter writer = createWriter(tempDir);

		// Neither the previous naming convention nor the new convention
		// may allow an omitted booklet to survive alongside new output.
		for (String filename : List.of("Paper 2.pdf", "Chemistry-2027-Mock-Paper-2.pdf")) {
			Path output = Files.createTempDirectory(tempDir, "stale-paper-two-");
			Path stalePaper = output.resolve(filename);
			createPdf(stalePaper, List.of("Previous examination Paper 2."));
			byte[] original = Files.readAllBytes(stalePaper);
			FileAlreadyExistsException failure = assertThrows(FileAlreadyExistsException.class,
					() -> writer.generate(settings, plan, output, (_, _) -> {
						throw new AssertionError("Existing output must be rejected before document construction.");
					}));
			assertTrue(failure.getMessage().contains(filename));

			// Existing output must remain untouched.
			assertArrayEquals(original, Files.readAllBytes(stalePaper));

			// No new examination output should have been published.
			try (var files = Files.list(output)) {
				assertEquals(List.of(filename), files.map(path -> path.getFileName().toString()).sorted().toList());
			}
		}
	}

	@Test
	void removesStagedDocumentsWhenPreparationFails() throws Exception {
		PrintableAssessmentPlan plan = createWrittenAssessmentPlan();
		PrintableAssessmentWriter writer = createWriter(tempDir);
		Path output = tempDir.resolve("failed-examination");
		AtomicInteger inspected = new AtomicInteger();
		assertThrows(IOException.class,
				() -> writer.generate(new PrintableExamSettings("Chemistry", 2027, 5, 60, 5, 60), plan, output,
						(_, guide) -> guide ? createGuideTestFonts() : createStudentTestFonts(),
						(destination, document) -> {

							// The first flattened document has already
							// been staged when preparation of the second fails.
							if (inspected.incrementAndGet() == 2) {
								throw new IOException("Simulated document preparation failure");
							}
							PrintableAssessmentWriter.saveFlattenedDocument(destination, document);
						}));
		assertEquals(2, inspected.get());
		assertFalse(Files.exists(output));
		assertNoStagingDirectories();
	}

	@Test
	void renumbersOxfordBarePartLabels() throws Exception {
		Path sourcePath = tempDir.resolve("oxford-questions.pdf");
		try (PDDocument document = new PDDocument()) {
			for (String label : List.of("b", "c")) {
				PDPage page = new PDPage(PDRectangle.A4);
				document.addPage(page);
				try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
					PrintableExamFonts fonts = createStudentTestFonts();
					PrintableExamPage.writeText(stream, page, fonts.bold(), 12, 36, 90, label);
					PrintableExamPage.writeText(stream, page, fonts.regular(), 12, 60, 90,
							"Describe the reaction in part " + label);
				}
			}
			document.save(sourcePath.toFile());
		}
		createPdf(tempDir.resolve("answers.pdf"), List.of("Sample response."));
		Subject subject = new Subject(1, "Chemistry");
		Exam exam = new Exam(1, subject, new ExamProvider(1, "Oxford"), 2025, "Practice Examination");
		ExamBooklet booklet = new ExamBooklet(1, exam, "Paper 2", new SourceDocument(1, "oxford-questions.pdf"));
		SourceQuestion source = new SourceQuestion(1, booklet, "12");
		AnswerFile answerFile = new AnswerFile(1, exam, "Marking guide", new SourceDocument(2, "answers.pdf"));
		List<Question> questions = new ArrayList<>();
		for (int index = 0; index < 2; index++) {
			String code = index == 0 ? "12b" : "12c";
			Question question = new Question(index + 1, booklet, code, "", 2,
					List.of(new QuestionRegion(booklet, index + 1, 0, 0.09, 1, 0.20)), createClassification(subject),
					false, source, null, QuestionResponseType.WRITTEN_RESPONSE);
			question.setAnswer(
					new Answer(index + 1, null, List.of(new AnswerRegion(answerFile, 1, 0.05, 0.05, 0.9, 0.25))));
			questions.add(question);
		}
		PrintableAssessmentPlan plan = new PrintableAssessmentPlan(List.of(), List.of(), questions);
		PrintableAssessmentWriter writer = createWriter(tempDir);
		Path output = tempDir.resolve("oxford-renumbered.pdf");
		try (PDDocument document = new PDDocument()) {
			writer.appendPaperTwo(document, createStudentTestFonts(), "Chemistry", 2027, 5, 60, plan);
			document.save(output.toFile());
		}
		String text = extractText(output);
		assertTrue(text.contains("QUESTION 1 (4 marks)"));
		assertTrue(text.contains("a)"));
		assertTrue(text.contains("b)"));
		assertTrue(text.contains("Describe the reaction in part b"));
		assertTrue(text.contains("Describe the reaction in part c"));
	}

	@Test
	void usesDescriptiveFilesystemSafeExaminationFilenames() {
		PrintableExamSettings chemistry = new PrintableExamSettings("Chemistry", 2027, 5, 60, 5, 60);
		assertEquals("Chemistry-2027-Mock-MCQ.pdf", chemistry.outputFilename("MCQ"));
		assertEquals("Chemistry-2027-Mock-Paper-1.pdf", chemistry.outputFilename("Paper-1"));
		assertEquals("Chemistry-2027-Mock-Paper-2.pdf", chemistry.outputFilename("Paper-2"));
		assertEquals("Chemistry-2027-Mock-Marking-Guide.pdf", chemistry.outputFilename("Marking-Guide"));
		PrintableExamSettings multiword = new PrintableExamSettings("Earth and Environmental Science", 2028, 5, 60, 5,
				60);
		assertEquals("Earth and Environmental Science-2028-Mock-Paper-1.pdf", multiword.outputFilename("Paper-1"));
		PrintableExamSettings specialCharacters = new PrintableExamSettings("Science/Chemistry", 2030, 5, 60, 5, 60);
		assertEquals("Science_Chemistry-2030-Mock-Marking-Guide.pdf",
				specialCharacters.outputFilename("Marking-Guide"));
		PrintableExamSettings international = new PrintableExamSettings("Français", 2029, 5, 60, 5, 60);
		assertEquals("Français-2029-Mock-Paper-2.pdf", international.outputFilename("Paper-2"));
		assertThrows(IllegalArgumentException.class, () -> chemistry.outputFilename("../unexpected"));
		assertThrows(IllegalArgumentException.class, () -> chemistry.outputFilename(null));
	}

	@Test
	@EnabledOnOs(OS.WINDOWS)
	void writesCompleteAssessmentInspectionSamples() throws Exception {
		PrintableAssessmentPlan plan = createMixedAssessmentPlan();
		PrintableExamSettings settings = new PrintableExamSettings("Chemistry", 2027, 5, 60, 10, 75);
		PrintableAssessmentWriter writer = createWriter(tempDir);
		Path generated = tempDir.resolve("complete-examination");
		writer.generate(settings, plan, PrintableExamFonts.windowsFontDirectory(), generated);
		Path inspection = Path.of("target", "pdf-feasibility", "complete-examination").toAbsolutePath();
		Files.createDirectories(inspection);
		for (String filename : List.of("Chemistry-2027-Mock-MCQ.pdf", "Chemistry-2027-Mock-Paper-1.pdf",
				"Chemistry-2027-Mock-Paper-2.pdf", "Chemistry-2027-Mock-Marking-Guide.pdf")) {
			Path file = generated.resolve(filename);
			assertFlattenedDocument(file, null);
			Files.copy(file, inspection.resolve(filename), StandardCopyOption.REPLACE_EXISTING);
		}
		System.out.println("Complete examination: " + inspection);
	}

	@Test
	@EnabledOnOs(OS.WINDOWS)
	void writesMultipleChoiceInspectionSamples() throws Exception {
		PrintableAssessmentPlan plan = createMultipleChoicePlan();
		PrintableAssessmentWriter writer = createWriter(tempDir);
		Path generated = tempDir.resolve("mcq-examination");
		writer.generate(new PrintableExamSettings("Chemistry", 2027, 5, 60, 5, 60), plan,
				PrintableExamFonts.windowsFontDirectory(), generated);
		Path directory = Path.of("target", "pdf-feasibility", "mcq-examination").toAbsolutePath();
		Files.createDirectories(directory);
		for (String filename : List.of("Chemistry-2027-Mock-MCQ.pdf", "Chemistry-2027-Mock-Paper-1.pdf")) {
			Path file = generated.resolve(filename);
			assertFlattenedDocument(file, null);
			Files.copy(file, directory.resolve(filename), StandardCopyOption.REPLACE_EXISTING);
		}
		assertTrue(Files.isRegularFile(directory.resolve("Chemistry-2027-Mock-MCQ.pdf")));
		assertTrue(Files.isRegularFile(directory.resolve("Chemistry-2027-Mock-Paper-1.pdf")));
		System.out.println("Multiple-choice examination: " + directory);
	}

	private void appendExcludedSentinel(Path path) throws IOException {
		byte[] updated;
		try (PDDocument document = Loader.loadPDF(path.toFile());
				ByteArrayOutputStream buffer = new ByteArrayOutputStream()) {
			PDPage page = document.getPage(0);
			try (PDPageContentStream stream = new PDPageContentStream(document, page,
					PDPageContentStream.AppendMode.APPEND, true, true)) {

				// Both the text and graphic are well outside the
				// selected top-of-page source region.
				stream.setNonStrokingColor(Color.MAGENTA);
				stream.beginText();
				stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
				stream.newLineAtOffset(70, 100);
				stream.showText("EXCLUDED SOURCE SENTINEL");
				stream.endText();
				stream.addRect(40, 80, 20, 40);
				stream.fill();
			}
			document.save(buffer);
			updated = buffer.toByteArray();
		}
		Files.write(path, updated);

		// Establish that the excluded material really exists in the
		// source fixture before exercising the generation workflow.
		try (PDDocument document = Loader.loadPDF(path.toFile())) {
			assertTrue(new PDFTextStripper().getText(document).contains("EXCLUDED SOURCE SENTINEL"));
		}
	}

	private void assertFlattenedDocument(Path path, List<ExpectedPage> expected) throws IOException {
		try (PDDocument document = Loader.loadPDF(path.toFile())) {
			assertTrue(document.getNumberOfPages() > 0);

			// A flattened document must contain no searchable text.
			assertTrue(new PDFTextStripper().getText(document).isBlank());
			if (expected != null) {
				assertEquals(expected.size(), document.getNumberOfPages());
			}
			float scale = QuestionExtractor.PRINTABLE_RENDER_DPI / 72.0f;
			for (int index = 0; index < document.getNumberOfPages(); index++) {
				PDPage page = document.getPage(index);
				float width = page.getMediaBox().getWidth();
				float height = page.getMediaBox().getHeight();
				assertEquals(0, page.getRotation());
				assertTrue(page.getAnnotations().isEmpty());

				// No source fonts or nested source-page Forms may
				// survive the image-only publication boundary.
				assertFalse(page.getResources().getFontNames().iterator().hasNext());
				int imageCount = 0;
				for (COSName name : page.getResources().getXObjectNames()) {
					PDXObject object = page.getResources().getXObject(name);
					assertTrue(object instanceof PDImageXObject, "Unexpected resource in flattened PDF: " + name);
					PDImageXObject image = (PDImageXObject) object;
					imageCount++;
					assertEquals((int) Math.floor(width * scale), image.getWidth());
					assertEquals((int) Math.floor(height * scale), image.getHeight());
					if (expected != null) {
						ExpectedPage expectedPage = expected.get(index);
						assertEquals(expectedPage.width(), width, 0.01f);
						assertEquals(expectedPage.height(), height, 0.01f);
						assertEquals(expectedPage.pixelWidth(), image.getWidth());
						assertEquals(expectedPage.pixelHeight(), image.getHeight());
						BufferedImage actual = image.getImage();
						try {

							// Compare the entire decoded image against
							// the independently rendered completed page.
							assertEquals(expectedPage.fingerprint(), imageFingerprint(actual));
						} finally {
							actual.flush();
						}
					}
				}
				assertEquals(1, imageCount, "A flattened page must contain exactly one image.");
			}
		}
	}

	private void assertNoStagingDirectories() throws IOException {
		try (var files = Files.list(tempDir)) {
			assertFalse(files.anyMatch(path -> path.getFileName().toString().startsWith(".examination-staging-")));
		}
	}

	private AnswerRegion authenticAnswerRegion(AnswerFile answerFile, int pageNumber, double left, double top,
			double right, double bottom) {

		// Actual page dimensions of the QCAA landscape marking guide.
		double width = 841.92;
		double height = 595.32;
		return new AnswerRegion(answerFile, pageNumber, left / width, top / height, (right - left) / width,
				(bottom - top) / height);
	}

	private SharedQuestionContextRegion authenticContextRegion(int pageNumber, double left, double top, double right,
			double bottom) {
		double width = 595.276;
		double height = 841.890;
		return new SharedQuestionContextRegion(pageNumber, left / width, top / height, (right - left) / width,
				(bottom - top) / height);
	}

	private QuestionRegion authenticQuestionRegion(ExamBooklet booklet, int pageNumber, double left, double top,
			double right, double bottom) {

		// Actual portrait page dimensions in the supplied QCAA PDFs.
		double width = 595.276;
		double height = 841.890;
		return new QuestionRegion(booklet, pageNumber, left / width, top / height, (right - left) / width,
				(bottom - top) / height);
	}

	private List<ExpectedPage> captureExpectedPages(PDDocument document) throws IOException {
		List<ExpectedPage> pages = new ArrayList<>();
		PDFRenderer renderer = new PDFRenderer(document);
		for (int index = 0; index < document.getNumberOfPages(); index++) {
			PDPage page = document.getPage(index);
			float width = page.getCropBox().getWidth();
			float height = page.getCropBox().getHeight();
			if (page.getRotation() == 90 || page.getRotation() == 270) {
				float originalWidth = width;
				width = height;
				height = originalWidth;
			}
			BufferedImage rendered = renderer.renderImageWithDPI(index, 300);
			try {

				// Retain only dimensions and a fingerprint, rather
				// than retaining every rendered page in test memory.
				pages.add(new ExpectedPage(width, height, rendered.getWidth(), rendered.getHeight(),
						imageFingerprint(rendered)));
			} finally {
				rendered.flush();
			}
		}
		return List.copyOf(pages);
	}

	private ExamBooklet createBooklet() {
		Subject subject = new Subject(1, "Chemistry");
		Exam exam = new Exam(1, subject, new ExamProvider(1, "QCAA"), 2026, "External");
		return new ExamBooklet(1, exam, "Question booklet", new SourceDocument(1, "questions.pdf"));
	}

	private CurriculumNode createClassification(Subject subject) {
		SyllabusVersion syllabus = new SyllabusVersion(1, subject, "2025", true);
		Unit unit = new Unit(1, syllabus, "3", "Unit 3", 1);
		Topic topic = new Topic(2, syllabus, unit, "3.1", "Equilibrium", 1);
		return new Subtopic(3, syllabus, topic, "3.1.1", "Equilibrium", 1);
	}

	private PrintableExamFonts createGuideTestFonts() {
		return new PrintableExamFonts(new PDType1Font(Standard14Fonts.FontName.HELVETICA),
				new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD),
				new PDType1Font(Standard14Fonts.FontName.HELVETICA_OBLIQUE),
				new PDType1Font(Standard14Fonts.FontName.HELVETICA_BOLD_OBLIQUE));
	}

	private PrintableAssessmentPlan createMixedAssessmentPlan() throws IOException {
		PrintableAssessmentPlan base = createWrittenAssessmentPlan();
		createPdf(tempDir.resolve("neap-answer.pdf"), List.of("NEAP worked solution."));
		Question existing = base.getPaperOne().getFirst().question();
		Exam exam = new Exam(2, existing.getExam().getSubject(), new ExamProvider(2, "NEAP"), 2026, "Trial");
		ExamBooklet booklet = new ExamBooklet(2, exam, "Trial paper", new SourceDocument(3, "questions.pdf"));
		Question nonQcaa = new Question(5, booklet, "9", "", 3,
				List.of(new QuestionRegion(booklet, 1, 0.05, 0.05, 0.9, 0.25)), existing.getClassification(), false,
				null, null, QuestionResponseType.WRITTEN_RESPONSE);
		AnswerFile answerFile = new AnswerFile(2, exam, "Worked solutions", new SourceDocument(4, "neap-answer.pdf"));
		nonQcaa.setAnswer(new Answer(5, null, List.of(new AnswerRegion(answerFile, 1, 0.05, 0.05, 0.9, 0.25))));

		// Deliberately place another provider between two
		// selected QCAA Questions to verify presentation order.
		return new PrintableAssessmentPlan(
				base.getMultipleChoice().stream().map(PrintableQuestionNumbering.NumberedQuestion::question).toList(),
				List.of(base.getPaperOne().get(0).question(), nonQcaa, base.getPaperOne().get(1).question()),
				base.getPaperTwo().stream().map(PrintableQuestionNumbering.NumberedQuestion::question).toList());
	}

	private PrintableAssessmentPlan createMultipleChoicePlan() throws IOException {
		List<String> pageTexts = new ArrayList<>();
		for (int number = 1; number <= 10; number++) {
			pageTexts.add("MCQ content " + number + ".");
		}
		pageTexts.add("Common galvanic cell stimulus.");
		createPdf(tempDir.resolve("questions.pdf"), pageTexts);
		ExamBooklet booklet = createBooklet();
		CurriculumNode classification = createClassification(booklet.getExam().getSubject());
		SharedQuestionContext context = new SharedQuestionContext(1, booklet, "Galvanic cell",
				List.of(new SharedQuestionContextRegion(11, 0.05, 0.05, 0.9, 0.25)));
		List<Question> questions = new ArrayList<>();
		for (int number = 1; number <= 10; number++) {
			Question question = new Question(number, booklet, Integer.toString(40 + number), "", 1,
					List.of(new QuestionRegion(booklet, number, 0.05, 0.05, 0.9, 0.25)), classification, false, null,
					number <= 2 ? context : null, QuestionResponseType.MULTIPLE_CHOICE);
			question.setAnswer(new Answer(number, "C", List.of()));
			questions.add(question);
		}
		return new PrintableAssessmentPlan(questions, List.of(), List.of());
	}

	private void createPdf(Path path, List<String> pageTexts) throws IOException {
		try (PDDocument document = new PDDocument()) {
			for (String text : pageTexts) {
				PDPage page = new PDPage(PDRectangle.A4);
				document.addPage(page);
				try (PDPageContentStream stream = new PDPageContentStream(document, page)) {
					stream.beginText();
					stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
					stream.newLineAtOffset(45, 760);
					stream.showText(text);
					stream.endText();
					stream.setLineWidth(0.5f);
					for (int index = 0; index < 4; index++) {
						float y = 730 - index * 20;
						stream.moveTo(45, y);
						stream.lineTo(490, y);
					}
					stream.stroke();
				}
			}
			document.save(path.toFile());
		}
	}

	private PrintableExamFonts createStudentTestFonts() {
		return new PrintableExamFonts(new PDType1Font(Standard14Fonts.FontName.TIMES_ROMAN),
				new PDType1Font(Standard14Fonts.FontName.TIMES_BOLD),
				new PDType1Font(Standard14Fonts.FontName.TIMES_ITALIC),
				new PDType1Font(Standard14Fonts.FontName.TIMES_BOLD_ITALIC));
	}

	private PrintableAssessmentWriter createWriter(Path root) {

		// Rendering fixtures contain two independently authoritative source Exams.
		return new PrintableAssessmentWriter(new PdfStore(root), subject -> new ContributorCorpusScope(subject.getId(),
				ContributorCorpusScope.Context.COORDINATOR, null, Set.of(1L, 2L)));
	}

	private PrintableAssessmentPlan createWrittenAssessmentPlan() throws IOException {
		createPdf(tempDir.resolve("questions.pdf"),
				List.of("Select the correct species.", "b) Calculate the equilibrium constant.",
						"c) Explain the effect of temperature.", "d) Determine the oxidation state."));
		createPdf(tempDir.resolve("answers.pdf"), List.of("12b)    Equilibrium constant = 25",
				"12c)    The reaction is endothermic.", "18d)    Oxidation state = +3"));
		ExamBooklet booklet = createBooklet();
		CurriculumNode classification = createClassification(booklet.getExam().getSubject());
		SourceQuestion source = new SourceQuestion(1, booklet, "12");
		Question mcq = new Question(1, booklet, "7", "", 1,
				List.of(new QuestionRegion(booklet, 1, 0.05, 0.05, 0.9, 0.25)), classification, false, null, null,
				QuestionResponseType.MULTIPLE_CHOICE);
		mcq.setAnswer(new Answer(1, "C", List.of()));
		AnswerFile answerFile = new AnswerFile(1, booklet.getExam(), "Marking guide",
				new SourceDocument(2, "answers.pdf"));
		Question first = new Question(2, booklet, "12b", "", 2,
				List.of(new QuestionRegion(booklet, 2, 0.05, 0.05, 0.9, 0.25)), classification, false, source, null,
				QuestionResponseType.WRITTEN_RESPONSE);
		first.setAnswer(new Answer(2, null, List.of(new AnswerRegion(answerFile, 1, 0.05, 0.05, 0.9, 0.25))));
		Question second = new Question(3, booklet, "12c", "", 3,
				List.of(new QuestionRegion(booklet, 3, 0.05, 0.05, 0.9, 0.25)), classification, false, source, null,
				QuestionResponseType.WRITTEN_RESPONSE);
		second.setAnswer(new Answer(3, null, List.of(new AnswerRegion(answerFile, 2, 0.05, 0.05, 0.9, 0.25))));
		Question third = new Question(4, booklet, "18d", "", 2,
				List.of(new QuestionRegion(booklet, 4, 0.05, 0.05, 0.9, 0.25)), classification, false,
				new SourceQuestion(2, booklet, "18"), null, QuestionResponseType.WRITTEN_RESPONSE);
		third.setAnswer(new Answer(4, null, List.of(new AnswerRegion(answerFile, 3, 0.05, 0.05, 0.9, 0.25))));
		return new PrintableAssessmentPlan(List.of(mcq), List.of(first, second), List.of(third));
	}

	private String extractPageText(PDDocument document, int pageNumber) throws IOException {
		PDFTextStripper stripper = new PDFTextStripper();
		stripper.setStartPage(pageNumber);
		stripper.setEndPage(pageNumber);
		return stripper.getText(document);
	}

	private String extractText(Path path) throws IOException {
		try (PDDocument document = Loader.loadPDF(path.toFile())) {
			return new PDFTextStripper().getText(document);
		}
	}

	private Map<String, String> generateAndInspect(PrintableAssessmentWriter writer, PrintableExamSettings settings,
			PrintableAssessmentPlan plan, Path output, PrintableAssessmentWriter.FontLoader fonts) throws IOException {
		Map<String, String> text = new HashMap<>();
		writer.generate(settings, plan, output, fonts, (destination, document) -> {
			String filename = destination.getFileName().toString();

			// Preserve the existing layout assertions without
			// writing an intermediate PDF to the filesystem.
			text.put(filename, new PDFTextStripper().getText(document));
			PrintableAssessmentWriter.saveFlattenedDocument(destination, document);
		});
		for (String filename : text.keySet()) {
			assertFlattenedDocument(output.resolve(filename), null);
		}
		assertNoStagingDirectories();
		return Map.copyOf(text);
	}

	private String imageFingerprint(BufferedImage image) {
		try {
			MessageDigest digest = MessageDigest.getInstance("SHA-256");
			int[] row = new int[image.getWidth()];
			ByteBuffer bytes = ByteBuffer.allocate(image.getWidth() * Integer.BYTES);
			for (int y = 0; y < image.getHeight(); y++) {
				image.getRGB(0, y, image.getWidth(), 1, row, 0, image.getWidth());

				// The synthetic excluded content is magenta.
				// It must not occur in any rendered examination page.
				for (int pixel : row) {
					if ((pixel & 0x00ffffff) == 0x00ff00ff) {
						throw new AssertionError("Excluded source graphic retained in assessment.");
					}
				}
				bytes.asIntBuffer().put(row);
				digest.update(bytes.array());
			}
			return HexFormat.of().formatHex(digest.digest());
		} catch (NoSuchAlgorithmException failure) {
			throw new AssertionError(failure);
		}
	}

	private void verifyAdditionalPages(PDDocument document) throws IOException {
		int lastPage = document.getNumberOfPages();
		assertTrue(extractPageText(document, lastPage - 4).contains("END OF PAPER"));
		PDFRenderer renderer = new PDFRenderer(document);
		for (int index = 0; index < 4; index++) {
			int pageNumber = lastPage - 3 + index;
			String text = extractPageText(document, pageNumber);
			assertTrue(text.contains("ADDITIONAL PAGE FOR STUDENT RESPONSES"));
			assertTrue(text.contains("Write the question number you are responding to."));
			BufferedImage image = renderer.renderImageWithDPI(pageNumber - 1, 72);

			// Sample the interior along a vertical line to
			// distinguish ruled and blank response pages.
			int darkPixels = 0;
			for (int y = 130; y <= 720; y++) {
				int rgb = image.getRGB(200, y);
				if ((rgb & 0xff) < 245) {
					darkPixels++;
				}
			}
			if (index < 2) {
				assertTrue(darkPixels > 10);
			} else {
				assertEquals(0, darkPixels);
			}
		}
	}

	private record ExpectedPage(float width, float height, int pixelWidth, int pixelHeight, String fingerprint) {
	}
}
