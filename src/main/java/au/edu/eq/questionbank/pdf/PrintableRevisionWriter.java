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

	private List<List<PrintablePageWriter.RevisionBlock>> appendAnswerContent(PrintablePageWriter writer,
			SectionTypography typography, RevisionQuestionPresentation presentation) throws IOException {
		List<List<PrintablePageWriter.RevisionBlock>> groups = new ArrayList<>();
		List<PrintableQuestionNumbering.NumberedQuestion> members = PrintableQuestionNumbering
				.number(presentation.getMembers());

		// A known MCQ letter is already included in the grid and
		// explanation heading. Do not consume another line repeating it.
		boolean letterInHeading = isMultipleChoice(presentation) && members.size() == 1
				&& isKnownMcqLetter(mcqGridResponse(presentation));
		for (int index = 0; index < members.size(); index++) {
			var numbered = members.get(index);
			Question member = numbered.question();
			String partLabel = generatedPartLabel(presentation, numbered, index);
			List<PrintablePageWriter.RevisionBlock> prefix = new ArrayList<>();
			List<PrintablePageWriter.RevisionBlock> body = new ArrayList<>();
			if (!partLabel.isEmpty()) {

				// Generate the answer identifier independently of
				// the captured answer content.
				String label = member.hasAnswer() && !member.getAnswer().getRegions().isEmpty()
						? fallbackPartLabel(partLabel, numbered.originalPartLabel())
						: partLabel;
				addText(prefix, writer, typography, label, true, ANSWER_SIZE);
			}
			if (!member.hasAnswer()) {
				addText(body, writer, typography, "Answer not yet available.", false, ANSWER_SIZE);
			} else {
				Answer answer = member.getAnswer();
				String answerText = answer.getAnswerText();
				if (!letterInHeading && answerText != null && !answerText.isBlank()) {
					addText(body, writer, typography, answerText, false, ANSWER_SIZE);
				}
				for (AnswerRegion region : answer.getRegions()) {
					QuestionExtractor.RasterFragment fragment = renderAnswerRegion(region);
					if (member.getResponseType() == QuestionResponseType.MULTIPLE_CHOICE) {
						body.add(PrintablePageWriter.RevisionBlock.image(fragment));
					} else {
						body.add(PrintablePageWriter.RevisionBlock.borderedImage(fragment));
					}
				}
			}
			appendMemberGroups(groups, prefix, body, false);
		}
		return groups;
	}

	private void appendBucket(PrintablePageWriter writer, RevisionPresentationNode node, SectionTypography typography,
			List<PrintablePageWriter.RevisionBlock> pendingHeadings, boolean answers, int total, int[] completed,
			RevisionExportProgressListener progress) throws IOException {
		List<NumberedPresentation> presentations = new ArrayList<>();
		collectNumberedPresentations(node, presentations);
		if (presentations.isEmpty()) {
			return;
		}

		// Start each non-empty Subtopic, or equivalent Topic,
		// on a fresh page without repeating its ancestor headings.
		writer.startRevisionPage();
		CurriculumNode boundary = node.getCurriculumNode();
		if (!answers) {
			appendNumberedPresentations(writer, typography, boundary, presentations, pendingHeadings, false, total,
					completed, progress);
			return;
		}
		List<PrintablePageWriter.RevisionAnswerRow> rows = new ArrayList<>();
		List<NumberedPresentation> explanations = new ArrayList<>();
		List<NumberedPresentation> writtenResponses = new ArrayList<>();
		int gridOnlyCount = 0;

		// Preserve the numbers assigned in Questions order before
		// rearranging Answers into their three presentation phases.
		for (NumberedPresentation numbered : presentations) {
			RevisionQuestionPresentation presentation = numbered.presentation();
			if (!isMultipleChoice(presentation)) {
				writtenResponses.add(numbered);
				continue;
			}
			CurriculumNode currentNode = presentation.getCurrentNode();
			String descriptorCode = currentNode.getLevel() == CurriculumLevel.DESCRIPTOR ? currentNode.getCode() : "";
			rows.add(new PrintablePageWriter.RevisionAnswerRow(numbered.number(), mcqGridResponse(presentation),
					descriptorCode));
			if (hasMcqExplanation(presentation)) {
				explanations.add(numbered);
			} else {
				gridOnlyCount++;
			}
		}
		boolean hasMultipleChoice = !rows.isEmpty();

		// Complete the entire Subtopic grid before writing explanations
		// or written responses, including across Descriptor boundaries.
		appendMcqGrid(writer, typography, pendingHeadings, rows);
		if (gridOnlyCount > 0) {
			completed[0] += gridOnlyCount;
			progress.update("Writing Answers...", completed[0], total);
		}
		if (!explanations.isEmpty()) {
			addText(pendingHeadings, writer, typography, "MCQ explanations", true, QUESTION_SIZE);
			appendNumberedPresentations(writer, typography, boundary, explanations, pendingHeadings, true, total,
					completed, progress);
		}
		if (!writtenResponses.isEmpty()) {
			if (hasMultipleChoice) {
				addText(pendingHeadings, writer, typography, "Short response", true, QUESTION_SIZE);
			}
			appendNumberedPresentations(writer, typography, boundary, writtenResponses, pendingHeadings, true, total,
					completed, progress);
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

	private void appendMemberGroups(List<List<PrintablePageWriter.RevisionBlock>> groups,
			List<PrintablePageWriter.RevisionBlock> prefix, List<PrintablePageWriter.RevisionBlock> body,
			boolean keepAll) {
		List<PrintablePageWriter.RevisionBlock> first = new ArrayList<>(prefix);
		int openingCount = keepAll ? body.size() : Math.min(1, body.size());
		first.addAll(body.subList(0, openingCount));

		// Keep any generated part label with its first captured content.
		// A Shared Context additionally requires the entire first member.
		if (!first.isEmpty()) {
			groups.add(List.copyOf(first));
		}
		for (int index = openingCount; index < body.size(); index++) {
			groups.add(List.of(body.get(index)));
		}
	}

	private void appendNode(PrintablePageWriter writer, RevisionPresentationNode node, SectionTypography typography,
			List<PrintablePageWriter.RevisionBlock> pendingHeadings, boolean answers, int total, int[] completed,
			RevisionExportProgressListener progress) throws IOException {
		if (countPresentations(node) == 0) {
			return;
		}
		CurriculumNode curriculum = node.getCurriculumNode();
		addText(pendingHeadings, writer, typography, headingLabel(curriculum), true, headingSize(curriculum));
		if (isPaginationBoundary(node)) {
			appendBucket(writer, node, typography, pendingHeadings, answers, total, completed, progress);
			return;
		}

		// Ancestor headings remain pending until the first non-empty
		// pagination boundary beneath them is actually written.
		for (RevisionPresentationNode child : node.getChildren()) {
			appendNode(writer, child, typography, pendingHeadings, answers, total, completed, progress);
		}
	}

	private void appendNumberedPresentations(PrintablePageWriter writer, SectionTypography typography,
			CurriculumNode boundary, List<NumberedPresentation> presentations,
			List<PrintablePageWriter.RevisionBlock> pendingHeadings, boolean answers, int total, int[] completed,
			RevisionExportProgressListener progress) throws IOException {
		CurriculumNode previous = boundary;
		for (NumberedPresentation numbered : presentations) {
			RevisionQuestionPresentation presentation = numbered.presentation();
			CurriculumNode current = presentation.getCurrentNode();

			// Descriptor headings retain the original curriculum
			// association even when Answers are reorganised by type.
			if (!current.equals(previous)) {
				if (current.getLevel() == CurriculumLevel.DESCRIPTOR) {
					addText(pendingHeadings, writer, typography, headingLabel(current), true, headingSize(current));
				}
				previous = current;
			}
			appendPresentation(writer, typography, presentation, pendingHeadings, answers, numbered.number());
			completed[0]++;
			progress.update(answers ? "Writing Answers..." : "Writing Questions...", completed[0], total);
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
		if (!multipleChoice && !answers) {
			Font layoutFont = new Font(typography.fontFamily(), Font.BOLD, 1).deriveFont(QUESTION_SIZE);
			headings.addAll(writer.layoutRevisionHeading(questionHeading,
					"(" + marksLabel(presentation.getTotalMarks()) + ")", typography.bold(), layoutFont));
		} else {
			if (!multipleChoice) {
				questionHeading += " (" + marksLabel(presentation.getTotalMarks()) + ")";
			} else if (answers) {
				String response = mcqGridResponse(presentation);

				// Display a known response on the same line as the
				// corresponding explanation's Question identifier.
				if (isKnownMcqLetter(response)) {
					questionHeading += " – " + response;
				}
			}
			addText(headings, writer, typography, questionHeading, true, QUESTION_SIZE);
		}
		List<List<PrintablePageWriter.RevisionBlock>> content;
		if (answers) {
			content = appendAnswerContent(writer, typography, presentation);
		} else {
			content = appendQuestionContent(writer, typography, presentation);
			Font metadataFont = new Font(typography.fontFamily(), Font.PLAIN, 1).deriveFont(SOURCE_SIZE);
			List<PrintablePageWriter.RevisionBlock> metadata = writer
					.layoutRevisionRightAlignedText(sourceText(presentation), typography.regular(), metadataFont);
			if (!metadata.isEmpty()) {
				content.add(metadata);
			}
		}
		if (multipleChoice && !answers) {

			// Preserve the existing indivisible MCQ layout, including
			// Shared Context and source attribution.
			for (List<PrintablePageWriter.RevisionBlock> group : content) {
				headings.addAll(group);
			}
			writer.appendRevisionGroup(headings);
			return;
		}

		// Keep the Question heading with its first content group.
		// That group may contain Shared Context and the entire first member.
		if (!content.isEmpty()) {
			headings.addAll(content.getFirst());
		}
		writer.appendRevisionGroup(headings);
		for (int index = 1; index < content.size(); index++) {
			writer.appendRevisionGroup(content.get(index));
		}
	}

	private List<List<PrintablePageWriter.RevisionBlock>> appendQuestionContent(PrintablePageWriter writer,
			SectionTypography typography, RevisionQuestionPresentation presentation) throws IOException {
		List<List<PrintablePageWriter.RevisionBlock>> groups = new ArrayList<>();
		List<PrintablePageWriter.RevisionBlock> context = new ArrayList<>();
		boolean renderContext = presentation.shouldRenderSharedContext();
		if (renderContext) {
			for (QuestionExtractor.RasterFragment fragment : renderSharedContext(presentation.getSharedContext())) {
				context.add(PrintablePageWriter.RevisionBlock.image(fragment));
			}
		}
		List<PrintableQuestionNumbering.NumberedQuestion> members = PrintableQuestionNumbering
				.number(presentation.getMembers());
		for (int index = 0; index < members.size(); index++) {
			var numbered = members.get(index);
			Question member = numbered.question();
			String partLabel = generatedPartLabel(presentation, numbered, index);
			List<QuestionExtractor.RasterFragment> fragments = contentRenderer.renderQuestionBodyParts(member);
			RevisionPartLabelRenderer.RelabelledBody relabelled = RevisionPartLabelRenderer.relabel(member, fragments,
					pdfStore, numbered.originalPartLabel(), partLabel, typography.fontFamily());
			List<PrintablePageWriter.RevisionBlock> prefix = new ArrayList<>();
			if (index == 0) {
				prefix.addAll(context);
			}
			if (!relabelled.replaced() && !partLabel.isEmpty()) {

				// No reliable printed identifier could be replaced.
				// Keep the capture intact and supply an explicit part label.
				addText(prefix, writer, typography, fallbackPartLabel(partLabel, numbered.originalPartLabel()), true,
						ANSWER_SIZE);
			}
			List<PrintablePageWriter.RevisionBlock> body = new ArrayList<>();
			for (QuestionExtractor.RasterFragment fragment : relabelled.fragments()) {
				body.add(PrintablePageWriter.RevisionBlock.image(fragment));
			}
			appendMemberGroups(groups, prefix, body, index == 0 && renderContext);
		}
		return groups;
	}

	private void collectNumberedPresentations(RevisionPresentationNode node, List<NumberedPresentation> presentations) {
		for (RevisionQuestionPresentation presentation : node.getPresentations()) {

			// Number once in the existing hierarchical Questions order.
			// Descriptor boundaries do not restart the sequence.
			presentations.add(new NumberedPresentation(presentations.size() + 1, presentation));
		}
		for (RevisionPresentationNode child : node.getChildren()) {
			collectNumberedPresentations(child, presentations);
		}
	}

	private int countPresentations(RevisionPresentationNode node) {
		return node.getPresentations().size() + node.getChildren().stream().mapToInt(this::countPresentations).sum();
	}

	private String fallbackPartLabel(String generatedLabel, String originalLabel) {
		if (originalLabel.isEmpty()) {
			return generatedLabel;
		}
		String originalPart = originalLabel.replace("(", "").replace(")", "");
		if (generatedLabel.equalsIgnoreCase(originalPart + ")")) {
			return generatedLabel;
		}

		// An unreplaced source identifier may still be visible inside
		// the capture. Make its correspondence explicit.
		return generatedLabel + " (original part " + originalPart + ")";
	}

	private String generatedPartLabel(RevisionQuestionPresentation presentation,
			PrintableQuestionNumbering.NumberedQuestion numbered, int index) {
		if (!presentation.isMultipart()) {
			return "";
		}
		String replacement = numbered.replacementPartLabel();
		if (numbered.number() == 1 && index < 26 && !replacement.isEmpty()) {

			// Reuse the established mock examination numbering policy.
			return replacement.replace("(", "");
		}

		// The presentation planner remains authoritative about membership.
		// Handle unusual source codes without introducing duplicate letters.
		int ordinal = index + 1;
		StringBuilder letters = new StringBuilder();
		while (ordinal > 0) {
			ordinal--;
			letters.insert(0, (char) ('a' + ordinal % 26));
			ordinal /= 26;
		}
		return letters + ")";
	}

	private boolean hasMcqExplanation(RevisionQuestionPresentation presentation) {
		if (presentation.getMembers().size() != 1) {

			// Unusual multipart MCQs cannot be represented safely
			// by a single letter response.
			return true;
		}
		Question question = presentation.getMembers().getFirst();
		if (!question.hasAnswer()) {
			return false;
		}
		Answer answer = question.getAnswer();
		if (!answer.getRegions().isEmpty()) {
			return true;
		}
		String text = answer.getAnswerText();

		// Preserve nonstandard textual answers in the explanation phase.
		return text != null && !text.isBlank() && !isKnownMcqLetter(mcqGridResponse(presentation));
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

	private boolean isKnownMcqLetter(String response) {
		return response != null && response.matches("[A-Z]");
	}

	private boolean isMultipleChoice(RevisionQuestionPresentation presentation) {
		return presentation.getMembers().stream()
				.allMatch(question -> question.getResponseType() == QuestionResponseType.MULTIPLE_CHOICE);
	}

	private boolean isPaginationBoundary(RevisionPresentationNode node) {
		CurriculumLevel level = node.getCurriculumNode().getLevel();
		if (level == CurriculumLevel.SUBTOPIC) {
			return true;
		}
		if (level != CurriculumLevel.TOPIC) {
			return false;
		}

		// A Topic directly containing Descriptors is the equivalent
		// pagination boundary in a three-level curriculum.
		return node.getChildren().stream()
				.noneMatch(child -> child.getCurriculumNode().getLevel() == CurriculumLevel.SUBTOPIC);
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
			return "See below";
		}
		Question question = presentation.getMembers().getFirst();
		if (!question.hasAnswer()) {
			return "Not available";
		}
		Answer answer = question.getAnswer();
		String response = answer.getAnswerText();
		if (response == null || response.isBlank()) {

			// Captured explanatory regions do not establish a known
			// letter response. Never infer one from their presence.
			return "Not available";
		}
		response = response.strip().toUpperCase(Locale.ROOT);

		// A known letter remains in the grid irrespective of whether
		// the Answer also contains captured explanatory regions.
		return isKnownMcqLetter(response) ? response : "See below";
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

	private record NumberedPresentation(int number, RevisionQuestionPresentation presentation) {
	}

	private record SectionTypography(PDFont regular, PDFont bold, String fontFamily) {
	}
}
