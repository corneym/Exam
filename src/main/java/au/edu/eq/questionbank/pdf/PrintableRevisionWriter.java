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
	private static final float SOURCE_SIZE = 8;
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

			// Preserve the captured Answer order, including MCQ explanations.
			for (AnswerRegion region : answer.getRegions()) {
				blocks.add(PrintablePageWriter.RevisionBlock.image(renderAnswerRegion(region)));
			}
		}
	}

	private void appendNode(PrintablePageWriter writer, RevisionPresentationNode node, SectionTypography typography,
			List<PrintablePageWriter.RevisionBlock> pendingHeadings, boolean answers, int total, int[] completed,
			RevisionExportProgressListener progress) throws IOException {
		if (countPresentations(node) == 0) {
			return;
		}
		CurriculumNode curriculum = node.getCurriculumNode();

		// Visit every non-empty hierarchy node exactly once. Ancestor headings
		// remain valid when the traversal enters another child branch.
		addText(pendingHeadings, writer, typography, headingLabel(curriculum), true, headingSize(curriculum));
		for (RevisionQuestionPresentation presentation : node.getPresentations()) {
			appendPresentation(writer, typography, presentation, pendingHeadings, answers);
			completed[0]++;
			progress.update(answers ? "Writing Answers..." : "Writing Questions...", completed[0], total);
		}
		for (RevisionPresentationNode child : node.getChildren()) {
			appendNode(writer, child, typography, pendingHeadings, answers, total, completed, progress);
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
			boolean answers) throws IOException {
		boolean multipleChoice = presentation.getMembers().stream()
				.allMatch(question -> question.getResponseType() == QuestionResponseType.MULTIPLE_CHOICE);
		List<PrintablePageWriter.RevisionBlock> headings = new ArrayList<>(pendingHeadings);
		pendingHeadings.clear();
		String questionHeading = "Question " + presentation.getRevisionNumber();

		// MCQs are numbered but do not display their one-mark value.
		if (!multipleChoice) {
			questionHeading += " (" + marksLabel(presentation.getTotalMarks()) + ")";
		}
		addText(headings, writer, typography, questionHeading, true, QUESTION_SIZE);
		List<PrintablePageWriter.RevisionBlock> content = new ArrayList<>();
		if (answers) {
			appendAnswerContent(content, writer, typography, presentation);
		} else {
			appendQuestionContent(content, presentation);

			// Source provenance appears only in the Questions section.
			addText(content, writer, typography, sourceText(presentation), false, SOURCE_SIZE);
		}
		if (multipleChoice) {

			// All captured fragments, question numbering and provenance
			// remain together on a single page.
			headings.addAll(content);
			writer.appendRevisionGroup(headings);
			return;
		}

		// Written-response presentations may span pages. Keep their heading
		// and the first content block together, then paginate subsequent blocks.
		if (!content.isEmpty()) {
			headings.add(content.removeFirst());
		}
		writer.appendRevisionGroup(headings);
		for (PrintablePageWriter.RevisionBlock block : content) {
			writer.appendRevisionGroup(List.of(block));
		}
	}

	private void appendQuestionContent(List<PrintablePageWriter.RevisionBlock> blocks,
			RevisionQuestionPresentation presentation) throws IOException {
		if (presentation.shouldRenderSharedContext()) {
			for (QuestionExtractor.RasterFragment fragment : renderSharedContext(presentation.getSharedContext())) {
				blocks.add(PrintablePageWriter.RevisionBlock.image(fragment));
			}
		}

		// Preserve captured part labels and the authoritative part order.
		// Do not introduce redundant generated headings for individual parts.
		for (Question member : presentation.getMembers()) {
			for (QuestionExtractor.RasterFragment fragment : contentRenderer.renderQuestionBodyParts(member)) {
				blocks.add(PrintablePageWriter.RevisionBlock.image(fragment));
			}
		}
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
		progress.update(answers ? "Writing Answers..." : "Writing Questions...", 0, total);
		for (RevisionPresentationNode root : plan.getRootNodes()) {
			appendNode(writer, root, typography, pendingHeadings, answers, total, completed, progress);
		}
	}

	private record SectionTypography(PDFont regular, PDFont bold, String fontFamily) {
	}
}
