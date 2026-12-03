package au.edu.eq.questionbank.service.render;

import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.Objects;
import java.util.Set;

import javax.imageio.ImageIO;

import au.edu.eq.questionbank.model.ImageQuestionContentPart;
import au.edu.eq.questionbank.model.ImageSharedContextContentPart;
import au.edu.eq.questionbank.model.PdfQuestionContentPart;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.QuestionContentPart;
import au.edu.eq.questionbank.model.QuestionRegion;
import au.edu.eq.questionbank.model.SharedContextContentPart;
import au.edu.eq.questionbank.model.SharedQuestionContextRegion;
import au.edu.eq.questionbank.pdf.PdfSession;
import au.edu.eq.questionbank.pdf.PdfStore;
import au.edu.eq.questionbank.pdf.QuestionExtractor;

/**
 * Renders a Question body from its ordered mixed source content.
 * <p>
 * PDF regions are delegated to {@link QuestionExtractor}. Stored image content
 * is decoded directly from its persisted PNG representation. The resulting
 * fragments are assembled vertically in the authoritative order supplied by
 * {@link Question#getContentParts()}.
 * <p>
 * Linked shared context can optionally be prepended for interactive previews.
 * Revision output renders shared context separately and therefore uses
 * {@link #renderQuestionBody(Question)}.
 */
public final class QuestionContentRenderer {

	private final PdfStore pdfStore;
	private final QuestionExtractor questionExtractor;

	/**
	 * Creates a mixed Question-content renderer.
	 *
	 * @param pdfStore          resolver for managed source PDFs
	 * @param questionExtractor PDF-region renderer
	 * @throws NullPointerException if either dependency is {@code null}
	 */
	public QuestionContentRenderer(PdfStore pdfStore, QuestionExtractor questionExtractor) {
		if (pdfStore == null) {
			throw new NullPointerException("pdfStore");
		}
		if (questionExtractor == null) {
			throw new NullPointerException("questionExtractor");
		}
		this.pdfStore = pdfStore;
		this.questionExtractor = questionExtractor;
	}

	/**
	 * Renders only the Question's mixed body content as one assembled image. Shared
	 * Context is deliberately excluded.
	 *
	 * @param question Question to render
	 * @return vertically assembled Question-body image
	 * @throws IOException            if required source content cannot be read
	 * @throws NoSuchElementException if the Question has no body content
	 * @throws NullPointerException   if question is null
	 */
	public BufferedImage renderQuestionBody(Question question) throws IOException {
		return combineImages(
				renderQuestionBodyParts(question).stream().map(QuestionExtractor.RasterFragment::image).toList());
	}

	/**
	 * Renders individual Question-body fragments in authoritative content order,
	 * retaining their preferred physical scale. Linked Shared Context is excluded
	 * and exact duplicate PDF rectangles retain first-occurrence behaviour.
	 *
	 * @param question Question whose body will be rendered
	 * @return immutable ordered list of raster fragments
	 * @throws IOException            if required source content cannot be read
	 * @throws NoSuchElementException if the Question has no body content
	 * @throws NullPointerException   if question is null
	 */
	public List<QuestionExtractor.RasterFragment> renderQuestionBodyParts(Question question) throws IOException {
		Objects.requireNonNull(question, "question");

		if (question.getContentParts().isEmpty()) {
			throw new NoSuchElementException("Question has no content");
		}

		if (!requiresPdf(question.getContentParts())) {
			return List.copyOf(renderBodyFragments(null, question.getContentParts(), new HashSet<>()));
		}

		Path sourcePdf = requireSourcePdf(question);

		try (PdfSession session = PdfSession.open(sourcePdf)) {
			return List.copyOf(renderBodyFragments(session, question.getContentParts(), new HashSet<>()));
		} catch (IOException e) {
			throw e;
		} catch (Exception e) {
			throw new IOException("Could not render PDF content for question " + question.getId(), e);
		}
	}

	/**
	 * Renders a preview containing linked shared context followed by the Question's
	 * own mixed content.
	 *
	 * @param question Question to preview
	 * @return complete preview image
	 * @throws IOException            if required source data cannot be read
	 * @throws NoSuchElementException if the Question has no body content
	 */
	public BufferedImage renderQuestionPreview(Question question) throws IOException {
		if (question == null) {
			throw new NullPointerException("question");
		}
		if (question.getContentParts().isEmpty()) {
			throw new NoSuchElementException("Question has no content");
		}
		boolean contextRequiresPdf = question.hasSharedContext() && !question.getSharedContext().getRegions().isEmpty();
		boolean needsPdf = contextRequiresPdf || requiresPdf(question.getContentParts());
		if (!needsPdf) {
			List<BufferedImage> images = new ArrayList<>();
			if (question.hasSharedContext()) {
				for (SharedContextContentPart part : question.getSharedContext().getContentParts()) {
					if (part instanceof ImageSharedContextContentPart imagePart) {
						images.add(decodeImage(imagePart));
					} else {
						throw new IllegalStateException("Unexpected PDF content without a PDF session");
					}
				}
			}
			images.addAll(renderBodyParts(null, question.getContentParts(), new HashSet<>()));
			return combineImages(images);
		}
		Path sourcePdf = requireSourcePdf(question);
		try (PdfSession session = PdfSession.open(sourcePdf)) {
			List<BufferedImage> images = new ArrayList<>();
			Set<RegionKey> renderedPdfRegions = new HashSet<>();

			// Preserve the complete mixed Shared Context order ahead of Question body.
			// Only PDF rectangles are deduplicated; image content is independent.
			if (question.hasSharedContext()) {
				for (SharedContextContentPart part : question.getSharedContext().getContentParts()) {
					if (part instanceof ImageSharedContextContentPart imagePart) {
						images.add(decodeImage(imagePart));
					} else if (part instanceof SharedQuestionContextRegion region) {
						RegionKey key = RegionKey.from(region);
						if (renderedPdfRegions.add(key)) {
							images.add(questionExtractor.extractRegion(session, region));
						}
					} else {
						throw new IllegalStateException("Unsupported Shared Context content part: " + part);
					}
				}
			}
			images.addAll(renderBodyParts(session, question.getContentParts(), renderedPdfRegions));
			return combineImages(images);
		} catch (IOException e) {
			throw e;
		} catch (Exception e) {
			throw new IOException("Could not close PDF session for question " + question.getId(), e);
		}
	}

	/**
	 * Renders the Question body and writes it as PNG.
	 *
	 * @param question   Question to render
	 * @param outputFile destination PNG path
	 * @throws IOException if rendering or writing fails
	 */
	public void writeQuestionBody(Question question, Path outputFile) throws IOException {
		if (outputFile == null) {
			throw new NullPointerException("outputFile");
		}
		BufferedImage image = renderQuestionBody(question);

		// ImageIO reports unsupported output formats by returning false rather than
		// throwing, so treat that as a failed asset write.
		if (!ImageIO.write(image, "png", outputFile.toFile())) {
			throw new IOException("No PNG writer is available");
		}
	}

	private BufferedImage combineImages(List<BufferedImage> images) {
		if (images.isEmpty()) {
			throw new NoSuchElementException("Question has no renderable content");
		}
		int outputWidth = 0;
		int outputHeight = 0;
		for (BufferedImage image : images) {
			outputWidth = Math.max(outputWidth, image.getWidth());
			outputHeight += image.getHeight();
		}
		BufferedImage combined = new BufferedImage(outputWidth, outputHeight, BufferedImage.TYPE_INT_RGB);
		Graphics2D graphics = combined.createGraphics();
		try {

			// Narrower content parts are left aligned against a white background,
			// matching the existing QuestionExtractor composition behaviour.
			graphics.setColor(Color.WHITE);
			graphics.fillRect(0, 0, outputWidth, outputHeight);
			int y = 0;
			for (BufferedImage image : images) {
				graphics.drawImage(image, 0, y, null);
				y += image.getHeight();
			}
		} finally {
			graphics.dispose();
		}
		return combined;
	}

	private BufferedImage decodeImage(ImageQuestionContentPart imagePart) throws IOException {
		try (ByteArrayInputStream input = new ByteArrayInputStream(imagePart.pngBytes())) {
			BufferedImage image = ImageIO.read(input);
			if (image == null) {
				throw new IOException("Stored Question image is not a readable PNG");
			}
			return image;
		}
	}

	private BufferedImage decodeImage(ImageSharedContextContentPart imagePart) throws IOException {
		try (ByteArrayInputStream input = new ByteArrayInputStream(imagePart.pngBytes())) {
			BufferedImage image = ImageIO.read(input);
			if (image == null) {
				throw new IOException("Stored Shared Context image is not a readable PNG");
			}
			return image;
		}
	}

	private List<QuestionExtractor.RasterFragment> renderBodyFragments(PdfSession session,
			List<QuestionContentPart> contentParts, Set<RegionKey> renderedPdfRegions) throws IOException {

		List<QuestionExtractor.RasterFragment> fragments = new ArrayList<>();

		for (QuestionContentPart part : contentParts) {
			if (part instanceof ImageQuestionContentPart imagePart) {
				fragments.add(new QuestionExtractor.RasterFragment(decodeImage(imagePart), 1.0f));
				continue;
			}

			if (part instanceof PdfQuestionContentPart pdfPart) {
				if (session == null) {
					throw new IllegalStateException("PDF session required for PDF Question content");
				}

				QuestionRegion region = pdfPart.region();

				// Preserve first-occurrence deduplication and physical scale.
				if (renderedPdfRegions.add(RegionKey.from(region))) {
					fragments.add(new QuestionExtractor.RasterFragment(questionExtractor.extractRegion(session, region),
							questionExtractor.getPointsPerPixel()));
				}
				continue;
			}

			throw new IllegalStateException("Unsupported Question content part: " + part.getClass().getName());
		}

		return fragments;
	}

	private List<BufferedImage> renderBodyParts(PdfSession session, List<QuestionContentPart> contentParts,
			Set<RegionKey> renderedPdfRegions) throws IOException {

		return renderBodyFragments(session, contentParts, renderedPdfRegions).stream()
				.map(QuestionExtractor.RasterFragment::image).toList();
	}

	private Path requireSourcePdf(Question question) throws IOException {
		String relativePath = question.getBooklet().getSourceDocument().getRelativePath();
		Path sourcePdf = pdfStore.resolve(relativePath);
		if (!Files.isRegularFile(sourcePdf)) {
			throw new IOException(
					"Question source PDF is not available for question " + question.getId() + ": " + sourcePdf);
		}
		return sourcePdf;
	}

	private boolean requiresPdf(List<QuestionContentPart> contentParts) {
		for (QuestionContentPart part : contentParts) {
			if (part instanceof PdfQuestionContentPart) {
				return true;
			}
		}
		return false;
	}

	/**
	 * Identifies one exact PDF source rectangle independently of Java object
	 * identity.
	 */
	private record RegionKey(int pageNumber, double x, double y, double width, double height) {

		private static RegionKey from(QuestionRegion region) {
			return new RegionKey(region.pageNumber(), region.x(), region.y(), region.width(), region.height());
		}

		private static RegionKey from(SharedQuestionContextRegion region) {
			return new RegionKey(region.pageNumber(), region.x(), region.y(), region.width(), region.height());
		}
	}
}
