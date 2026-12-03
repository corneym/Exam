package au.edu.eq.questionbank.pdf;

import java.awt.Font;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;

import au.edu.eq.questionbank.model.Answer;
import au.edu.eq.questionbank.model.AnswerRegion;
import au.edu.eq.questionbank.model.CurriculumLevel;
import au.edu.eq.questionbank.model.CurriculumNode;
import au.edu.eq.questionbank.model.Exam;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.QuestionResponseType;
import au.edu.eq.questionbank.model.SharedQuestionContext;
import au.edu.eq.questionbank.output.revision.RevisionExportProgressListener;
import au.edu.eq.questionbank.service.render.QuestionContentRenderer;
import au.edu.eq.questionbank.service.revision.RevisionPresentationNode;
import au.edu.eq.questionbank.service.revision.RevisionPresentationPlan;
import au.edu.eq.questionbank.service.revision.RevisionQuestionPresentation;

/**
 * Writes a curriculum-organised printable A4 revision document. Questions
 * precede corresponding Answers in matching presentation order. PDF-backed
 * content is reproduced using cropped raster fragments, without embedding
 * complete source examination pages.
 */
public final class PrintableRevisionWriter {

	private static final float ANSWER_SIZE = 11;
	private static final float DESCRIPTOR_SIZE = 11;
	private static final float QUESTION_SIZE = 12;
	private static final float SECTION_SIZE = 16;
	private static final float SOURCE_SIZE = 7;
	private static final float SUBJECT_SIZE = 18;
	private static final float SUBTOPIC_SIZE = 12;
	private static final float TOPIC_SIZE = 13;
	private static final float UNIT_SIZE = 14;
	private final QuestionContentRenderer contentRenderer;
	private final PdfStore pdfStore;
	private final QuestionExtractor questionExtractor;

	/**
	 * Creates a printable revision renderer.
	 *
	 * @param pdfStore          managed source PDF resolver
	 * @param questionExtractor captured-region image extractor
	 * @throws NullPointerException if either dependency is null
	 */
	public PrintableRevisionWriter(PdfStore pdfStore, QuestionExtractor questionExtractor) {
		this.pdfStore = Objects.requireNonNull(pdfStore, "pdfStore");
		this.questionExtractor = Objects.requireNonNull(questionExtractor, "questionExtractor");
		contentRenderer = new QuestionContentRenderer(pdfStore, questionExtractor);
	}

	/**
	 * Writes Questions followed by matching Answers into an empty PDF document. The
	 * caller retains ownership of the destination document.
	 *
	 * @param document empty destination document
	 * @param plan     ordered revision presentation plan
	 * @param progress synchronous progress listener
	 * @throws IOException              if fonts, captured content or PDF output
	 *                                  cannot be reproduced
	 * @throws IllegalArgumentException if the destination is not empty or the plan
	 *                                  contains no renderable presentations
	 * @throws NullPointerException     if any argument is null
	 */
	public void write(PDDocument document, RevisionPresentationPlan plan, RevisionExportProgressListener progress)
			throws IOException {
		Objects.requireNonNull(document, "document");
		Objects.requireNonNull(plan, "plan");
		Objects.requireNonNull(progress, "progress");
		if (document.getNumberOfPages() != 0) {
			throw new IllegalArgumentException("Revision PDF destination must be empty");
		}
		int total = plan.getRootNodes().stream().mapToInt(this::countPresentations).sum();
		if (total == 0) {
			throw new IllegalArgumentException("No renderable revision Questions are available");
		}
		document.getDocumentInformation().setTitle(plan.getSubject().getName() + " - Revision");
		SectionTypography questions = loadTypography(document, false);
		SectionTypography answers = loadTypography(document, true);
		writeSection(document, plan, questions, false, total, progress);
		int firstAnswerPage = document.getNumberOfPages();

		// Starting a new page writer guarantees a distinct Answers section.
		writeSection(document, plan, answers, true, total, progress);
		appendPageNumbers(document, questions.regular(), answers.regular(), firstAnswerPage);
	}

	private void addText(List<PrintablePageWriter.RevisionBlock> blocks, PrintablePageWriter writer,
			SectionTypography typography, String text, boolean bold, float size) {
		PDFont font = bold ? typography.bold() : typography.regular();
		Font layoutFont = new Font(typography.fontFamily(), bold ? Font.BOLD : Font.PLAIN, 1).deriveFont(size);
		blocks.addAll(writer.layoutRevisionText(text, font, layoutFont));
	}

	private void appendAnswerContent(List<PrintablePageWriter.RevisionBlock> blocks, PrintablePageWriter writer,
			SectionTypography typography, RevisionQuestionPresentation presentation) throws IOException {

		for (Question member : presentation.getMembers()) {
			if (!member.hasAnswer()) {
				addText(blocks, writer, typography, "Answer not yet available.", false, ANSWER_SIZE);
				continue;
			}

			Answer answer = member.getAnswer();

			if (answer.getAnswerText() != null && !answer.getAnswerText().isBlank()) {

				addText(blocks, writer, typography, answer.getAnswerText(), false, ANSWER_SIZE);
			}

			for (AnswerRegion region : answer.getRegions()) {
				QuestionExtractor.RasterFragment fragment = renderAnswerRegion(region);

				if (member.getResponseType() == QuestionResponseType.MULTIPLE_CHOICE) {

					blocks.add(PrintablePageWriter.RevisionBlock.image(fragment));
				} else {
					blocks.add(PrintablePageWriter.RevisionBlock.borderedImage(fragment));
				}
			}
		}
	}

	private void appendMcqGrid(PrintablePageWriter writer, SectionTypography typography,
			List<PrintablePageWriter.RevisionBlock> pendingHeadings, List<PrintablePageWriter.RevisionAnswerRow> rows)
			throws IOException {

		if (rows.isEmpty()) {
			return;
		}

		List<PrintablePageWriter.RevisionBlock> headings = new ArrayList<>(pendingHeadings);

		addText(headings, writer, typography, "Multiple choice", true, QUESTION_SIZE);

		writer.appendRevisionAnswerGrid(headings, typography.regular(), typography.bold(), rows);

		pendingHeadings.clear();
		rows.clear();
	}

	private void appendNode(PrintablePageWriter writer, RevisionPresentationNode node, SectionTypography typography,
			List<PrintablePageWriter.RevisionBlock> pendingHeadings, boolean answers, int total, int[] completed,
			int[] numbers, RevisionExportProgressListener progress) throws IOException {

		if (countPresentations(node) == 0) {
			return;
		}

		CurriculumNode curriculum = node.getCurriculumNode();

		// Restart numbering at each Subtopic. A Topic also provides the
		// numbering boundary for curricula containing direct Descriptors.
		if (curriculum.getLevel() == CurriculumLevel.TOPIC || curriculum.getLevel() == CurriculumLevel.SUBTOPIC) {

			numbers[0] = 0;
		}

		addText(pendingHeadings, writer, typography, headingLabel(curriculum), true, headingSize(curriculum));

		List<PrintablePageWriter.RevisionAnswerRow> rows = new ArrayList<>();

		for (RevisionQuestionPresentation presentation : node.getPresentations()) {

			int number = ++numbers[0];

			if (answers && isMultipleChoice(presentation)) {

				String response = mcqGridResponse(presentation);

				if (response != null) {
					rows.add(new PrintablePageWriter.RevisionAnswerRow(number, response));
				} else {
					// Retain non-standard MCQ answers, including explanations
					// and captured regions, rather than truncating their content.
					rows.add(new PrintablePageWriter.RevisionAnswerRow(number, "See below"));

					appendMcqGrid(writer, typography, pendingHeadings, rows);

					appendPresentation(writer, typography, presentation, pendingHeadings, true, number);
				}
			} else {
				appendMcqGrid(writer, typography, pendingHeadings, rows);

				appendPresentation(writer, typography, presentation, pendingHeadings, answers, number);
			}

			completed[0]++;

			progress.update(answers ? "Writing Answers..." : "Writing Questions...", completed[0], total);
		}

		appendMcqGrid(writer, typography, pendingHeadings, rows);

		for (RevisionPresentationNode child : node.getChildren()) {
			appendNode(writer, child, typography, pendingHeadings, answers, total, completed, numbers, progress);
		}
	}

	private void appendPageNumbers(PDDocument document, PDFont questionFont, PDFont answerFont, int firstAnswerPage)
			throws IOException {
		for (int index = 0; index < document.getNumberOfPages(); index++) {
			PDPage page = document.getPage(index);
			PDFont font = index < firstAnswerPage ? questionFont : answerFont;
			String number = Integer.toString(index + 1);
			float width = font.getStringWidth(number) * 9 / 1000;
			try (PDPageContentStream stream = new PDPageContentStream(document, page,
					PDPageContentStream.AppendMode.APPEND, true, true)) {
				stream.beginText();
				stream.setFont(font, 9);
				stream.newLineAtOffset((page.getMediaBox().getWidth() - width) / 2, 12);
				stream.showText(number);
				stream.endText();
			}
		}
	}

	private void appendPresentation(PrintablePageWriter writer, SectionTypography typography,
			RevisionQuestionPresentation presentation, List<PrintablePageWriter.RevisionBlock> pendingHeadings,
			boolean answers, int number) throws IOException {

		boolean multipleChoice = isMultipleChoice(presentation);

		List<PrintablePageWriter.RevisionBlock> headings = new ArrayList<>(pendingHeadings);

		pendingHeadings.clear();

		String questionHeading = "Question " + number;

		if (!multipleChoice) {
			questionHeading += " (" + marksLabel(presentation.getTotalMarks()) + ")";
		}

		addText(headings, writer, typography, questionHeading, true, QUESTION_SIZE);

		List<PrintablePageWriter.RevisionBlock> content = new ArrayList<>();

		int openingContentCount;

		if (answers) {
			appendAnswerContent(content, writer, typography, presentation);
			openingContentCount = Math.min(1, content.size());
		} else {
			openingContentCount = appendQuestionContent(content, presentation);

			addText(content, writer, typography, sourceText(presentation), false, SOURCE_SIZE);
		}

		if (multipleChoice && !answers) {

			// The entire MCQ, including all captured regions, remains
			// together on a single page.
			headings.addAll(content);

			writer.appendRevisionGroup(headings);
			return;
		}

		// Keep the heading, Shared Context and first applicable member
		// together. Remaining written-response content may span pages.
		headings.addAll(content.subList(0, openingContentCount));

		writer.appendRevisionGroup(headings);

		for (int index = openingContentCount; index < content.size(); index++) {
			writer.appendRevisionGroup(List.of(content.get(index)));
		}
	}

	private int appendQuestionContent(List<PrintablePageWriter.RevisionBlock> blocks,
			RevisionQuestionPresentation presentation) throws IOException {

		boolean renderContext = presentation.shouldRenderSharedContext();

		if (renderContext) {
			for (QuestionExtractor.RasterFragment fragment : renderSharedContext(presentation.getSharedContext())) {

				blocks.add(PrintablePageWriter.RevisionBlock.image(fragment));
			}
		}

		int openingContentCount = 0;

		List<Question> members = presentation.getMembers();

		for (int index = 0; index < members.size(); index++) {
			Question member = members.get(index);

			for (QuestionExtractor.RasterFragment fragment : contentRenderer.renderQuestionBodyParts(member)) {

				blocks.add(PrintablePageWriter.RevisionBlock.image(fragment));
			}

			if (index == 0) {

				// When Shared Context is displayed, reserve all of its
				// fragments and the entire first member on the same page.
				openingContentCount = renderContext ? blocks.size() : Math.min(1, blocks.size());
			}
		}

		return openingContentCount;
	}

	private int countPresentations(RevisionPresentationNode node) {
		return node.getPresentations().size() + node.getChildren().stream().mapToInt(this::countPresentations).sum();
	}

	private String headingLabel(CurriculumNode node) {
		String level = switch (node.getLevel()) {
		case UNIT -> "Unit";
		case TOPIC -> "Topic";
		case SUBTOPIC -> "Subtopic";
		case DESCRIPTOR -> "Descriptor";
		};
		String label = level + " " + node.getCode();
		String description = node.getName().strip();

		// Avoid duplicating a level and code already present in a stored title.
		if (description.equalsIgnoreCase(label)) {
			return label;
		}
		if (description.length() > label.length() && description.regionMatches(true, 0, label, 0, label.length())) {
			char separator = description.charAt(label.length());
			if (Character.isWhitespace(separator) || separator == ':' || separator == '-' || separator == '–'
					|| separator == '—') {
				description = description.substring(label.length()).replaceFirst("^[\\s:–—-]+", "").strip();
			}
		}
		return description.isEmpty() ? label : label + " " + description;
	}

	private float headingSize(CurriculumNode node) {
		return switch (node.getLevel()) {
		case UNIT -> UNIT_SIZE;
		case TOPIC -> TOPIC_SIZE;
		case SUBTOPIC -> SUBTOPIC_SIZE;
		case DESCRIPTOR -> DESCRIPTOR_SIZE;
		};
	}

	private boolean isMultipleChoice(RevisionQuestionPresentation presentation) {
		return presentation.getMembers().stream()
				.allMatch(question -> question.getResponseType() == QuestionResponseType.MULTIPLE_CHOICE);
	}

	private SectionTypography loadTypography(PDDocument document, boolean answers) throws IOException {
		boolean windows = System.getProperty("os.name", "").toLowerCase(Locale.ROOT).startsWith("windows");
		if (windows) {
			Path directory = PrintableExamFonts.windowsFontDirectory();
			PrintableExamFonts fonts = answers ? PrintableExamFonts.loadMarkingGuide(document, directory)
					: PrintableExamFonts.loadStudent(document, directory);
			return new SectionTypography(fonts.regular(), fonts.bold(), answers ? "Arial" : "Times New Roman");
		}

		// Use the corresponding standard PDF font families on non-Windows
		// hosts, including the Linux automated-test environment.
		PDFont regular = new PDType1Font(
				answers ? Standard14Fonts.FontName.HELVETICA : Standard14Fonts.FontName.TIMES_ROMAN);
		PDFont bold = new PDType1Font(
				answers ? Standard14Fonts.FontName.HELVETICA_BOLD : Standard14Fonts.FontName.TIMES_BOLD);
		return new SectionTypography(regular, bold, answers ? Font.SANS_SERIF : Font.SERIF);
	}

	private String marksLabel(int marks) {
		return marks + (marks == 1 ? " mark" : " marks");
	}

	private String mcqGridResponse(RevisionQuestionPresentation presentation) {

		if (presentation.getMembers().size() != 1) {
			return null;
		}

		Question question = presentation.getMembers().getFirst();

		if (!question.hasAnswer()) {
			return "Not available";
		}

		Answer answer = question.getAnswer();

		if (!answer.getRegions().isEmpty()) {
			return null;
		}

		String response = answer.getAnswerText();

		if (response == null || response.isBlank()) {
			return "Not available";
		}

		response = response.strip().toUpperCase(Locale.ROOT);

		// Only simple letter responses belong directly inside the compact grid.
		// More extensive answers are reproduced separately without data loss.
		return response.matches("[A-Z]") ? response : null;
	}

	private QuestionExtractor.RasterFragment renderAnswerRegion(AnswerRegion region) throws IOException {
		Path path = pdfStore.resolve(region.answerFile().getSourceDocument().getRelativePath());
		try (PdfSession session = PdfSession.open(path)) {
			return new QuestionExtractor.RasterFragment(questionExtractor.extractRegion(session, region),
					questionExtractor.getPointsPerPixel());
		} catch (IOException exception) {
			throw exception;
		} catch (Exception exception) {
			throw new IOException("Could not render Answer region from " + path, exception);
		}
	}

	private List<QuestionExtractor.RasterFragment> renderSharedContext(SharedQuestionContext context)
			throws IOException {
		if (context.getRegions().isEmpty()) {
			return questionExtractor.extractSharedContextParts(null, context);
		}
		Path path = pdfStore.resolve(context.getBooklet().getSourceDocument().getRelativePath());
		try (PdfSession session = PdfSession.open(path)) {
			return questionExtractor.extractSharedContextParts(session, context);
		} catch (IOException exception) {
			throw exception;
		} catch (Exception exception) {
			throw new IOException("Could not render Shared Context " + context.getId(), exception);
		}
	}

	private String sourceText(RevisionQuestionPresentation presentation) {
		Question first = presentation.getMembers().getFirst();
		Exam exam = first.getExam();
		List<String> codes = presentation.getMembers().stream().map(Question::getQuestionCode).toList();
		String questionLabel = codes.size() == 1 ? "Question " + codes.getFirst()
				: "Questions " + String.join(", ", codes);
		return "Source: " + exam.getProvider().getName() + ", " + exam.getYear() + ", " + exam.getName() + ", "
				+ first.getBooklet().getName() + ", " + questionLabel;
	}

	private void writeSection(PDDocument document, RevisionPresentationPlan plan, SectionTypography typography,
			boolean answers, int total, RevisionExportProgressListener progress) throws IOException {

		PrintablePageWriter writer = new PrintablePageWriter(document);

		List<PrintablePageWriter.RevisionBlock> pendingHeadings = new ArrayList<>();

		addText(pendingHeadings, writer, typography, plan.getSubject().getName() + " - Revision", true, SUBJECT_SIZE);

		addText(pendingHeadings, writer, typography, answers ? "Answers" : "Questions", true, SECTION_SIZE);

		int[] completed = { 0 };
		int[] numbers = { 0 };

		progress.update(answers ? "Writing Answers..." : "Writing Questions...", 0, total);

		for (RevisionPresentationNode root : plan.getRootNodes()) {

			appendNode(writer, root, typography, pendingHeadings, answers, total, completed, numbers, progress);
		}
	}

	private record SectionTypography(PDFont regular, PDFont bold, String fontFamily) {
	}
}
