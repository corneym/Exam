package au.edu.eq.questionbank.pdf;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.font.FontRenderContext;
import java.awt.font.LineBreakMeasurer;
import java.awt.font.TextAttribute;
import java.awt.font.TextLayout;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.text.AttributedString;
import java.util.List;
import java.util.Objects;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.font.PDFont;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.util.Matrix;

/**
 * Writes examination content sequentially onto A4 PDF pages.
 *
 * <p>
 * Content retains its original scale whenever it fits within the printable page
 * area. A new page is started when the next content item cannot fit on the
 * current page.
 *
 * <p>
 * The caller owns and closes the destination document.
 */
public final class PrintablePageWriter {

	private static final float GAP = 8;
	private static final float MARGIN = 28;
	private static final float TEXT_HEIGHT = 18;
	private float cursorY;
	private final PDDocument document;
	private PDPage page;
	private final PrintableExamFonts fonts;
	private int responseMarks;
	private int responsePaper;
	private int responseQuestionCount;
	private float nextContentMaximumHeight = Float.POSITIVE_INFINITY;

	/**
	 * Creates a plain page writer for a destination PDF document.
	 *
	 * @param document destination PDF document
	 */
	public PrintablePageWriter(PDDocument document) {
		this.document = Objects.requireNonNull(document, "document");
		this.fonts = null;
	}

	/**
	 * Creates a multiple-choice examination page writer.
	 *
	 * <p>
	 * Every generated content page includes the multiple-choice running header. The
	 * first content page also includes the Section 1 instructions.
	 *
	 * @param document destination PDF document
	 * @param fonts    student examination fonts
	 * @throws NullPointerException if either argument is null
	 */
	public PrintablePageWriter(PDDocument document, PrintableExamFonts fonts) {
		this.document = Objects.requireNonNull(document, "document");
		this.fonts = Objects.requireNonNull(fonts, "fonts");
	}

	/**
	 * Creates a short-response examination page writer.
	 *
	 * @param document      destination PDF document
	 * @param fonts         student examination fonts
	 * @param paper         examination paper number, either 1 or 2
	 * @param questionCount number of top-level short-response Questions
	 * @param marks         total short-response marks
	 * @throws IllegalArgumentException if the paper number or counts are invalid
	 */
	public PrintablePageWriter(PDDocument document, PrintableExamFonts fonts, int paper, int questionCount, int marks) {
		this(document, fonts);
		if ((paper != 1 && paper != 2) || questionCount < 0 || marks < 0) {
			throw new IllegalArgumentException("Invalid short-response section.");
		}
		this.responsePaper = paper;
		this.responseQuestionCount = questionCount;
		this.responseMarks = marks;
	}

	/**
	 * Appends the centred end-of-paper heading.
	 *
	 * @throws IOException           if the heading cannot be written
	 * @throws IllegalStateException if this is not a response writer
	 */
	public void appendEndOfPaper() throws IOException {
		if (responsePaper == 0) {
			throw new IllegalStateException("Not a short-response page writer.");
		}
		ensureSpace(32);
		String text = "END OF PAPER";
		float width = fonts.bold().getStringWidth(text) * 13 / 1000;
		try (PDPageContentStream stream = new PDPageContentStream(document, page, PDPageContentStream.AppendMode.APPEND,
				true, true)) {
			PrintableExamPage.writeText(stream, page, fonts.bold(), 13, (page.getMediaBox().getWidth() - width) / 2,
					page.getMediaBox().getHeight() - cursorY + 22, text);
		}
		cursorY -= 32;
	}

	/**
	 * Appends stored PNG content, preserving its aspect ratio and fitting it within
	 * the printable page area.
	 *
	 * @param pngBytes encoded PNG image content
	 * @throws IOException if the image cannot be read or written
	 */
	public void appendImage(byte[] pngBytes) throws IOException {
		appendImage(PDImageXObject.createFromByteArray(document, pngBytes, "question-image"));
	}

	/**
	 * Appends captured PDF content, starting a new page if required.
	 *
	 * <p>
	 * Short-response part labels are reproduced using the supplied student font and
	 * generated examination label format. Bare-letter labels are restricted to
	 * their supported source identifier column.
	 *
	 * @param source           source PDF document
	 * @param pageNumber       one-based source page number
	 * @param region           source rectangle in PDF points
	 * @param originalLabel    original part label, or empty
	 * @param replacementLabel replacement part label, or empty to remove
	 * @throws IOException if PDF content cannot be reproduced
	 */
	public void appendRegion(PDDocument source, int pageNumber, PDRectangle region, String originalLabel,
			String replacementLabel) throws IOException {
		float availableWidth = PDRectangle.A4.getWidth() - 2 * leftMargin();
		float maximumHeight = Math.min(availableHeight(), nextContentMaximumHeight);
		nextContentMaximumHeight = Float.POSITIVE_INFINITY;
		float scale = Math.min(1.0f, Math.min(availableWidth / region.getWidth(), maximumHeight / region.getHeight()));
		float height = region.getHeight() * scale;
		ensureSpace(height);
		float bottom = cursorY - height;
		try (PDPageContentStream stream = new PDPageContentStream(document, page, PDPageContentStream.AppendMode.APPEND,
				true, true)) {
			stream.saveGraphicsState();
			stream.transform(new Matrix(scale, 0, 0, scale, leftMargin(), bottom));
			if (responsePaper != 0 && !originalLabel.isEmpty()) {
				PDRectangle searchRegion = PrintablePdfRegionWriter.questionPartLabelSearchRegion(source, pageNumber,
						region, originalLabel);
				if (searchRegion == null) {
					throw new IOException(
							"Original part identifier is outside " + "the captured region: " + originalLabel);
				}
				List<String> alternatives = originalLabel.matches("[a-z]") ? List.of(originalLabel)
						: List.of(originalLabel, originalLabel.replace("(", ""));
				PrintablePdfRegionWriter.appendRegionWithLabel(source, pageNumber, document, stream, region,
						searchRegion, 0, 0, alternatives, replacementLabel.replace("(", ""), fonts.regular(), true);
			} else {
				PrintablePdfRegionWriter.appendRegion(source, pageNumber, document, stream, region, 0, 0, originalLabel,
						replacementLabel);
			}
			stream.restoreGraphicsState();
		}
		cursorY = bottom - GAP;
	}

	/**
	 * Appends a single line of examination text.
	 *
	 * <p>
	 * Multiple-choice examination headings use the supplied bold student font.
	 * Plain pages retain their original text style.
	 *
	 * @param text text to append
	 * @throws IOException if the text cannot be written
	 */
	public void appendText(String text) throws IOException {
		ensureSpace(TEXT_HEIGHT);
		PDFont font = fonts == null ? new PDType1Font(Standard14Fonts.FontName.HELVETICA) : fonts.bold();
		float size = fonts == null ? 12 : 13;
		try (PDPageContentStream stream = new PDPageContentStream(document, page, PDPageContentStream.AppendMode.APPEND,
				true, true)) {
			stream.beginText();
			stream.setFont(font, size);
			stream.newLineAtOffset(leftMargin(), cursorY - size);
			stream.showText(text);
			stream.endText();
		}
		cursorY -= TEXT_HEIGHT + GAP;
	}

	void appendRasterImage(QuestionExtractor.RasterFragment fragment) throws IOException {
		PDImageXObject image = LosslessFactory.createFromImage(document, fragment.image());
		appendImage(image, fragment.pointsPerPixel());
	}

	void appendRevisionText(String text) throws IOException {
		Objects.requireNonNull(text, "text");
		if (fonts != null) {
			throw new IllegalStateException("Revision text requires a plain page writer");
		}

		Font font = new Font(Font.SANS_SERIF, Font.PLAIN, 12);
		FontRenderContext context = new FontRenderContext(null, true, true);
		float width = PDRectangle.A4.getWidth() - 2 * leftMargin() - 4;

		for (String paragraph : text.split("\\R", -1)) {
			String normalised = paragraph.replace("\t", "    ").replaceAll("\\p{Cntrl}", " ");
			if (normalised.isBlank()) {
				continue;
			}

			// Break long curriculum descriptions and answer text at readable
			// boundaries rather than letting text extend beyond the page.
			AttributedString attributed = new AttributedString(normalised);
			attributed.addAttribute(TextAttribute.FONT, font);
			LineBreakMeasurer measurer = new LineBreakMeasurer(attributed.getIterator(), context);

			while (measurer.getPosition() < normalised.length()) {
				int start = measurer.getPosition();
				TextLayout layout = measurer.nextLayout(width);
				String line = normalised.substring(start, measurer.getPosition());
				appendRevisionTextLine(line, layout);
			}
		}
	}

	boolean canFitGroup(float height) {

		// The trailing gap follows the last content item and
		// does not need to fit inside the printable page.
		return Float.isFinite(height) && height > GAP && height - GAP + 0.5f <= availableHeight();
	}

	float measureContent(float width, float height) {
		float availableWidth = PDRectangle.A4.getWidth() - 2 * leftMargin();
		float scale = Math.min(1.0f, Math.min(availableWidth / width, availableHeight() / height));
		return height * scale + GAP;
	}

	float measureText() {
		return TEXT_HEIGHT + GAP;
	}

	void reserveGroup(float height, String description) throws IOException {
		if (!canFitGroup(height)) {
			throw new IOException(description + " cannot fit together on one examination page.");
		}
		float requiredHeight = height - GAP + 0.5f;
		ensureSpace(requiredHeight);
		if (cursorY - requiredHeight < bottomMargin()) {
			throw new IOException("Insufficient page space for " + description);
		}
	}

	void reserveQuestionStart(float firstContentHeight, String description) throws IOException {
		if (!Float.isFinite(firstContentHeight) || firstContentHeight <= GAP) {
			throw new IOException("Missing or invalid content for " + description);
		}

		// Only the initial region may require additional scaling
		// to accommodate the Question heading on the same page.
		float maximumContentHeight = availableHeight() - measureText() - 0.5f;
		float reservedContentHeight = Math.min(firstContentHeight - GAP, maximumContentHeight);
		reserveGroup(measureText() + reservedContentHeight + GAP, description);

		// Consume this restriction when the first region or image
		// is written. Subsequent regions retain their normal scale.
		nextContentMaximumHeight = reservedContentHeight;
	}

	void reserveRevisionStart(int headingLines, QuestionExtractor.RasterFragment fragment) throws IOException {
		if (fonts != null || headingLines < 1) {
			throw new IllegalArgumentException("Invalid revision content reservation");
		}

		BufferedImage image = fragment.image();
		float headingHeight = headingLines * measureText();
		float maximumContentHeight = availableHeight() - headingHeight - 0.5f;

		float availableWidth = PDRectangle.A4.getWidth() - 2 * leftMargin();
		float scale = Math.min(fragment.pointsPerPixel(),
				Math.min(availableWidth / image.getWidth(), maximumContentHeight / image.getHeight()));

		float contentHeight = image.getHeight() * scale;

		reserveGroup(headingHeight + contentHeight + GAP, "Revision content");
		nextContentMaximumHeight = contentHeight;
	}

	private void appendImage(PDImageXObject image) throws IOException {
		appendImage(image, 1.0f);
	}

	private void appendImage(PDImageXObject image, float maximumScale) throws IOException {
		float availableWidth = PDRectangle.A4.getWidth() - 2 * leftMargin();
		float maximumHeight = Math.min(availableHeight(), nextContentMaximumHeight);

		nextContentMaximumHeight = Float.POSITIVE_INFINITY;

		// Preserve the intended physical size unless the printable area requires
		// a proportional reduction. The embedded pixels are never downsampled.
		float scale = Math.min(maximumScale,
				Math.min(availableWidth / image.getWidth(), maximumHeight / image.getHeight()));

		float width = image.getWidth() * scale;
		float height = image.getHeight() * scale;

		ensureSpace(height);
		float bottom = cursorY - height;

		try (PDPageContentStream stream = new PDPageContentStream(document, page, PDPageContentStream.AppendMode.APPEND,
				true, true)) {
			stream.drawImage(image, leftMargin(), bottom, width, height);
		}

		cursorY = bottom - GAP;
	}

	private void appendRevisionTextLine(String text, TextLayout layout) throws IOException {
		PDFont font = new PDType1Font(Standard14Fonts.FontName.HELVETICA);
		float availableWidth = PDRectangle.A4.getWidth() - 2 * leftMargin();

		try {
			if (font.getStringWidth(text) * 12 / 1000 <= availableWidth) {
				appendText(text);
				return;
			}
		} catch (IllegalArgumentException unsupportedCharacter) {

			// Scientific symbols may not exist in the standard PDF font.
			// Render that line using the available Java desktop font instead.
		}

		// Rasterise only lines that cannot be represented safely as PDF text.
		// Use a higher raster resolution while retaining the intended point size.
		int scale = 3;
		int imageWidth = (int) Math.ceil(availableWidth * scale);
		int imageHeight = (int) Math.ceil((layout.getAscent() + layout.getDescent() + layout.getLeading() + 4) * scale);

		BufferedImage image = new BufferedImage(imageWidth, imageHeight, BufferedImage.TYPE_INT_RGB);
		Graphics2D graphics = image.createGraphics();
		try {
			graphics.setColor(Color.WHITE);
			graphics.fillRect(0, 0, imageWidth, imageHeight);
			graphics.setColor(Color.BLACK);
			graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
			graphics.scale(scale, scale);
			layout.draw(graphics, 1, layout.getAscent() + 1);
		} finally {
			graphics.dispose();
		}

		float height = (float) imageHeight / scale;
		ensureSpace(height);

		PDImageXObject raster = LosslessFactory.createFromImage(document, image);
		try (PDPageContentStream stream = new PDPageContentStream(document, page, PDPageContentStream.AppendMode.APPEND,
				true, true)) {
			stream.drawImage(raster, leftMargin(), cursorY - height, (float) imageWidth / scale, height);
		}

		cursorY -= Math.max(TEXT_HEIGHT, height) + GAP;
	}

	private float availableHeight() {
		if (responsePaper != 0) {

			// Interior of the response outline, with clearance
			// at both the top and bottom.
			return 736 - 75;
		}
		if (fonts == null) {
			return PDRectangle.A4.getHeight() - 2 * MARGIN;
		}
		return PDRectangle.A4.getHeight() - 70 - leftMargin();
	}

	private float bottomMargin() {
		return responsePaper == 0 ? leftMargin() : PDRectangle.A4.getHeight() - 736;
	}

	private void ensureSpace(float height) throws IOException {
		if (page == null) {
			startPage();
		}
		if (cursorY - height < bottomMargin()) {
			startPage();
		}
	}

	private float leftMargin() {
		if (responsePaper != 0) {
			return 48;
		}
		return fonts == null ? MARGIN : 42.5f;
	}

	private void startPage() throws IOException {
		boolean firstPage = page == null;
		if (fonts == null) {
			page = new PDPage(PDRectangle.A4);
			document.addPage(page);
			cursorY = page.getMediaBox().getHeight() - MARGIN;
			return;
		}
		if (responsePaper != 0) {
			page = PrintableExamPage.appendResponsePage(document, fonts);
			if (firstPage) {
				try (PDPageContentStream stream = new PDPageContentStream(document, page,
						PDPageContentStream.AppendMode.APPEND, true, true)) {
					writeResponseInstructions(stream);
				}
			}
			cursorY = page.getMediaBox().getHeight() - (firstPage ? 220 : 75);
			return;
		}
		page = PrintableExamPage.appendMultipleChoicePage(document, fonts);
		float top = 70;
		if (firstPage) {
			try (PDPageContentStream stream = new PDPageContentStream(document, page,
					PDPageContentStream.AppendMode.APPEND, true, true)) {
				PrintableExamPage.writeText(stream, page, fonts.bold(), 16, leftMargin(), 82, "Section 1");
				PrintableExamPage.writeText(stream, page, fonts.bold(), 13, leftMargin(), 108, "Instruction");
				PrintableExamPage.writeText(stream, page, fonts.regular(), 11.5f, leftMargin(), 130,
						"•  Respond to these questions in the " + "question and response book.");
				PrintableExamPage.drawHorizontalRule(stream, page, leftMargin(),
						page.getMediaBox().getWidth() - leftMargin(), 147.3f);
			}
			top = 164;
		}
		cursorY = page.getMediaBox().getHeight() - top;
	}

	private void writeResponseInstructions(PDPageContentStream stream) throws IOException {
		float left = leftMargin();
		PrintableExamPage.writeText(stream, page, fonts.bold(), 16, left, 85,
				responsePaper == 1 ? "Section 2" : "Section 1");
		PrintableExamPage.writeText(stream, page, fonts.bold(), 13, left, 106, "Instructions");
		List<String> lines = List.of("•  Write using black or blue pen.",
				"•  If you need more space for a response, use the " + "additional pages at the back of this book.",
				"    – On the additional pages, write the question " + "number you are responding to.",
				"    – Cancel any incorrect response by ruling a " + "single diagonal line through your work.",
				"    – Write the page number of your " + "alternative/additional response, i.e. See page …",
				"    – If you do not do this, your original response " + "will be marked.",
				"•  This section has " + responseQuestionCount
						+ (responseQuestionCount == 1 ? " question" : " questions") + " and is worth " + responseMarks
						+ (responseMarks == 1 ? " mark." : " marks."));
		float baseline = 122;
		for (String line : lines) {
			PrintableExamPage.writeText(stream, page, fonts.regular(), 10.5f, left, baseline, line);
			baseline += 12;
		}
		PrintableExamPage.drawHorizontalRule(stream, page, left, page.getMediaBox().getWidth() - left, 209);
	}
}
