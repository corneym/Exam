package au.edu.eq.questionbank.pdf;

import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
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
import au.edu.eq.questionbank.model.SharedQuestionContext;
import au.edu.eq.questionbank.output.revision.RevisionExportProgressListener;
import au.edu.eq.questionbank.service.render.QuestionContentRenderer;
import au.edu.eq.questionbank.service.revision.RevisionPresentationNode;
import au.edu.eq.questionbank.service.revision.RevisionPresentationPlan;
import au.edu.eq.questionbank.service.revision.RevisionQuestionPresentation;

/**
 * Writes an ordered revision presentation as a printable A4 document.
 * <p>
 * Questions precede Answers. Both sections traverse the same presentation plan
 * so numbering, curriculum grouping and multipart ordering agree. Captured
 * source content is reproduced as cropped raster images rather than embedding
 * complete source PDF pages.
 */
public final class PrintableRevisionWriter {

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
		this.contentRenderer = new QuestionContentRenderer(pdfStore, questionExtractor);
	}

	/**
	 * Writes Questions followed by matching Answers into an empty PDF document. The
	 * caller retains ownership of the document.
	 *
	 * @param document empty destination document
	 * @param plan     ordered revision presentation plan
	 * @param progress synchronous progress listener
	 * @throws IOException              if captured content or PDF output cannot be
	 *                                  reproduced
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

		writeSection(document, plan, false, total, progress);

		// A fresh writer starts on a new page, independently of how much
		// space remains after the final Question.
		writeSection(document, plan, true, total, progress);

		appendPageNumbers(document);
	}

	private void appendAnswer(PrintablePageWriter writer, RevisionQuestionPresentation presentation)
			throws IOException {
		writer.reserveGroup(2 * writer.measureText(), "Revision Answer");
		writer.appendText("Question " + presentation.getRevisionNumber());

		for (Question member : presentation.getMembers()) {
			if (presentation.hasSourceQuestion()) {
				writer.appendRevisionText("Part " + member.getQuestionCode());
			}

			if (!member.hasAnswer()) {
				writer.appendRevisionText("Answer not yet available.");
				continue;
			}

			Answer answer = member.getAnswer();
			if (answer.getAnswerText() != null && !answer.getAnswerText().isBlank()) {
				writer.appendRevisionText(answer.getAnswerText());
			}

			// Each captured Answer region can belong to a different source file.
			for (AnswerRegion region : answer.getRegions()) {
				writer.appendRasterImage(renderAnswerRegion(region));
			}
		}
	}

	private void appendImages(PrintablePageWriter writer, List<QuestionExtractor.RasterFragment> fragments)
			throws IOException {

		for (QuestionExtractor.RasterFragment fragment : fragments) {
			writer.appendRasterImage(fragment);
		}
	}

	private void appendNode(PrintablePageWriter writer, RevisionPresentationNode node, boolean answers, int total,
			int[] completed, RevisionExportProgressListener progress) throws IOException {
		if (!node.getPresentations().isEmpty()) {
			writer.appendRevisionText(curriculumPath(node.getCurriculumNode()));

			for (RevisionQuestionPresentation presentation : node.getPresentations()) {
				if (answers) {
					appendAnswer(writer, presentation);
				} else {
					appendQuestion(writer, presentation);
				}

				completed[0]++;
				progress.update(answers ? "Writing Answers..." : "Writing Questions...", completed[0], total);
			}
		}

		for (RevisionPresentationNode child : node.getChildren()) {
			appendNode(writer, child, answers, total, completed, progress);
		}
	}

	private void appendPageNumbers(PDDocument document) throws IOException {
		PDFont font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);

		for (int index = 0; index < document.getNumberOfPages(); index++) {
			PDPage page = document.getPage(index);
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

	private void appendQuestion(PrintablePageWriter writer, RevisionQuestionPresentation presentation)
			throws IOException {

		List<Question> members = presentation.getMembers();

		List<QuestionExtractor.RasterFragment> firstBody = contentRenderer.renderQuestionBodyParts(members.getFirst());

		List<QuestionExtractor.RasterFragment> contextImages = presentation.shouldRenderSharedContext()
				? renderSharedContext(presentation.getSharedContext())
				: List.of();

		boolean showPartLabels = presentation.hasSourceQuestion();

		QuestionExtractor.RasterFragment firstImage = contextImages.isEmpty() ? firstBody.getFirst()
				: contextImages.getFirst();

		int headingLines = contextImages.isEmpty() && showPartLabels ? 2 : 1;

		writer.reserveRevisionStart(headingLines, firstImage);

		writer.appendText(
				"Question " + presentation.getRevisionNumber() + " (" + marksLabel(presentation.getTotalMarks()) + ")");

		appendImages(writer, contextImages);

		for (int index = 0; index < members.size(); index++) {
			Question member = members.get(index);

			List<QuestionExtractor.RasterFragment> body = index == 0 ? firstBody
					: contentRenderer.renderQuestionBodyParts(member);

			if (showPartLabels) {
				if (index != 0 || !contextImages.isEmpty()) {
					writer.reserveRevisionStart(1, body.getFirst());
				}

				writer.appendRevisionText(
						"Part " + member.getQuestionCode() + " (" + marksLabel(member.getMarks()) + ")");
			}

			appendImages(writer, body);
		}

		writer.appendRevisionText(sourceText(presentation));
	}

	private int countPresentations(RevisionPresentationNode node) {
		return node.getPresentations().size() + node.getChildren().stream().mapToInt(this::countPresentations).sum();
	}

	private String curriculumPath(CurriculumNode node) {
		List<String> labels = new ArrayList<>();
		CurriculumNode current = node;

		while (current != null) {
			labels.add(current.getCode() + " " + current.getName());
			current = current.getParent();
		}

		Collections.reverse(labels);
		return String.join(" / ", labels);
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

	private void writeSection(PDDocument document, RevisionPresentationPlan plan, boolean answers, int total,
			RevisionExportProgressListener progress) throws IOException {
		PrintablePageWriter writer = new PrintablePageWriter(document);
		writer.appendRevisionText(plan.getSubject().getName() + " - Revision");
		writer.appendText(answers ? "Answers" : "Questions");

		int[] completed = { 0 };
		progress.update(answers ? "Writing Answers..." : "Writing Questions...", 0, total);

		for (RevisionPresentationNode root : plan.getRootNodes()) {
			appendNode(writer, root, answers, total, completed, progress);
		}
	}
}