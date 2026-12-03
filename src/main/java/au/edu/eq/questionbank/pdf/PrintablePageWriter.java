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
import java.util.ArrayList;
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
	private static final float REVISION_GRID_COLUMN_WIDTH = 100;
	private static final float REVISION_GRID_ROW_HEIGHT = 22;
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

	void appendRevisionAnswerGrid(List<RevisionBlock> headings, PDFont regular, PDFont bold,
			List<RevisionAnswerRow> rows) throws IOException {
		if (fonts != null) {
			throw new IllegalStateException("Revision grids require a plain page writer");
		}
		if (rows.isEmpty()) {
			return;
		}
		boolean descriptorColumn = rows.stream().anyMatch(row -> !row.descriptorCode().isEmpty());
		float headingHeight = 0;
		for (RevisionBlock heading : headings) {
			if (heading.line() == null) {
				throw new IllegalArgumentException("Grid headings must contain only text");
			}
			headingHeight += heading.line().height();
		}
		float requiredHeight = headingHeight + 2 * REVISION_GRID_ROW_HEIGHT + 0.5f;
		if (requiredHeight > availableHeight()) {
			throw new IOException("Revision answer grid heading cannot fit on one page");
		}

		// Keep curriculum headings, column headings and the first
		// response together. Descriptor mode uses one additional column.
		String descriptorHeading = descriptorColumn ? "Descriptor" : null;
		ensureSpace(requiredHeight);
		appendRevisionGroup(headings);
		appendRevisionGridRow(bold, "Question", "Response", descriptorHeading);
		for (RevisionAnswerRow row : rows) {
			if (cursorY - REVISION_GRID_ROW_HEIGHT < bottomMargin()) {
				startPage();

				// Repeat the same column headings on continuation pages.
				appendRevisionGridRow(bold, "Question", "Response", descriptorHeading);
			}
			appendRevisionGridRow(regular, Integer.toString(row.number()), row.response(),
					descriptorColumn ? row.descriptorCode() : null);
		}
		cursorY -= GAP;
	}

	void appendRevisionGroup(List<RevisionBlock> blocks) throws IOException {
		if (fonts != null) {
			throw new IllegalStateException("Revision content requires a plain page writer");
		}
		if (blocks.isEmpty()) {
			return;
		}
		float textHeight = 0;
		float rasterHeight = 0;
		int rasterCount = 0;
		for (RevisionBlock block : blocks) {
			if (block.line() != null) {
				textHeight += block.line().height();
			} else {
				QuestionExtractor.RasterFragment fragment = block.raster();
				rasterHeight += fragment.image().getHeight() * fittedRevisionScale(fragment);
				rasterCount++;
			}
		}
		float availableForImages = availableHeight() - textHeight - rasterCount * GAP - 0.5f;
		if (availableForImages < 0 || (rasterCount > 0 && availableForImages <= 0)) {
			throw new IOException("Revision content cannot fit together on one page");
		}

		// Preserve complete MCQs and the opening Shared Context/Question
		// group. Reduce physical size proportionally only when necessary.
		float reduction = rasterCount == 0 ? 1.0f : Math.min(1.0f, availableForImages / rasterHeight);
		float requiredHeight = textHeight + rasterCount * GAP + rasterHeight * reduction;
		ensureSpace(requiredHeight + 0.25f);
		for (RevisionBlock block : blocks) {
			if (block.line() != null) {
				appendRevisionTextLine(block.line());
			} else {
				QuestionExtractor.RasterFragment fragment = block.raster();
				PDImageXObject image = LosslessFactory.createFromImage(document, fragment.image());
				appendImage(image, fittedRevisionScale(fragment) * reduction, block.bordered());
			}
		}
	}

	boolean canFitGroup(float height) {

		// The trailing gap follows the last content item and
		// does not need to fit inside the printable page.
		return Float.isFinite(height) && height > GAP && height - GAP + 0.5f <= availableHeight();
	}

	List<RevisionBlock> layoutRevisionHeading(String left, String right, PDFont pdfFont, Font layoutFont) {
		List<RevisionBlock> blocks = layoutRevisionText(left, pdfFont, layoutFont);
		if (blocks.size() != 1) {
			throw new IllegalArgumentException("Revision Question heading must occupy one line");
		}
		RevisionLine line = blocks.getFirst().line();
		return List.of(new RevisionBlock(
				new RevisionLine(line.text(), line.font(), line.size(), line.layout(), false, right), null));
	}

	List<RevisionBlock> layoutRevisionRightAlignedText(String text, PDFont pdfFont, Font layoutFont) {
		List<RevisionBlock> blocks = new ArrayList<>();
		for (RevisionBlock block : layoutRevisionText(text, pdfFont, layoutFont)) {
			RevisionLine line = block.line();
			blocks.add(new RevisionBlock(
					new RevisionLine(line.text(), line.font(), line.size(), line.layout(), true, ""), null));
		}
		return List.copyOf(blocks);
	}

	List<RevisionBlock> layoutRevisionText(String text, PDFont pdfFont, Font layoutFont) {
		Objects.requireNonNull(text, "text");
		Objects.requireNonNull(pdfFont, "pdfFont");
		Objects.requireNonNull(layoutFont, "layoutFont");
		if (fonts != null) {
			throw new IllegalStateException("Revision text requires a plain page writer");
		}
		List<RevisionBlock> blocks = new ArrayList<>();
		FontRenderContext context = new FontRenderContext(null, true, true);
		float width = PDRectangle.A4.getWidth() - 2 * leftMargin() - 4;
		for (String paragraph : text.split("\\R", -1)) {
			String normalised = paragraph.replace("\t", "    ").replaceAll("\\p{Cntrl}", " ");
			if (normalised.isBlank()) {
				continue;
			}

			// Use the requested font and size when determining line boundaries.
			// Measurement and drawing share the same prepared line information.
			AttributedString attributed = new AttributedString(normalised);
			attributed.addAttribute(TextAttribute.FONT, layoutFont);
			LineBreakMeasurer measurer = new LineBreakMeasurer(attributed.getIterator(), context);
			while (measurer.getPosition() < normalised.length()) {
				int start = measurer.getPosition();
				TextLayout layout = measurer.nextLayout(width);
				String line = normalised.substring(start, measurer.getPosition());
				blocks.add(new RevisionBlock(new RevisionLine(line, pdfFont, layoutFont.getSize2D(), layout), null));
			}
		}
		return List.copyOf(blocks);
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

	void startRevisionPage() throws IOException {
		if (fonts != null) {
			throw new IllegalStateException("Revision pagination requires a plain page writer");
		}

		// The first content group creates the initial page lazily.
		// Do not create another page if the current page is already empty.
		if (page != null && cursorY < page.getMediaBox().getHeight() - MARGIN) {
			startPage();
		}
	}

	private void appendImage(PDImageXObject image) throws IOException {
		appendImage(image, 1.0f);
	}

	private void appendImage(PDImageXObject image, float maximumScale) throws IOException {
		appendImage(image, maximumScale, false);
	}

	private void appendImage(PDImageXObject image, float maximumScale, boolean bordered) throws IOException {
		float availableWidth = PDRectangle.A4.getWidth() - 2 * leftMargin();
		float maximumHeight = Math.min(availableHeight(), nextContentMaximumHeight);
		nextContentMaximumHeight = Float.POSITIVE_INFINITY;

		// Preserve physical dimensions unless the printable area requires
		// proportional reduction. The embedded pixels are not downsampled.
		float scale = Math.min(maximumScale,
				Math.min(availableWidth / image.getWidth(), maximumHeight / image.getHeight()));
		float width = image.getWidth() * scale;
		float height = image.getHeight() * scale;
		ensureSpace(height);
		float bottom = cursorY - height;
		try (PDPageContentStream stream = new PDPageContentStream(document, page, PDPageContentStream.AppendMode.APPEND,
				true, true)) {
			stream.drawImage(image, leftMargin(), bottom, width, height);
			if (bordered) {
				stream.saveGraphicsState();
				stream.setStrokingColor(Color.BLACK);
				stream.setLineWidth(0.5f);

				// Place the border at the image boundary without changing
				// the image size or adding extra pagination requirements.
				stream.addRect(leftMargin(), bottom, width, height);
				stream.stroke();
				stream.restoreGraphicsState();
			}
		}
		cursorY = bottom - GAP;
	}

	private void appendRevisionGridRow(PDFont font, String question, String response, String descriptor)
			throws IOException {
		float left = leftMargin();
		float bottom = cursorY - REVISION_GRID_ROW_HEIGHT;
		float columnWidth = REVISION_GRID_COLUMN_WIDTH;
		float descriptorWidth = 150;
		float gridWidth = 2 * columnWidth + (descriptor == null ? 0 : descriptorWidth);
		try (PDPageContentStream stream = new PDPageContentStream(document, page, PDPageContentStream.AppendMode.APPEND,
				true, true)) {
			stream.saveGraphicsState();
			stream.setStrokingColor(Color.BLACK);
			stream.setLineWidth(0.5f);
			stream.addRect(left, bottom, gridWidth, REVISION_GRID_ROW_HEIGHT);
			stream.moveTo(left + columnWidth, bottom);
			stream.lineTo(left + columnWidth, cursorY);
			if (descriptor != null) {
				stream.moveTo(left + 2 * columnWidth, bottom);
				stream.lineTo(left + 2 * columnWidth, cursorY);
			}
			stream.stroke();
			stream.restoreGraphicsState();
			float baseline = bottom + 7;
			writeRevisionGridCell(stream, font, question, left + columnWidth / 2, baseline, columnWidth);
			writeRevisionGridCell(stream, font, response, left + columnWidth * 1.5f, baseline, columnWidth);
			if (descriptor != null) {
				writeRevisionGridCell(stream, font, descriptor, left + 2 * columnWidth + descriptorWidth / 2, baseline,
						descriptorWidth);
			}
		}
		cursorY = bottom;
	}

	private void appendRevisionTextLine(RevisionLine line) throws IOException {
		float height = line.height();
		float width = PDRectangle.A4.getWidth() - 2 * leftMargin();
		ensureSpace(height);
		boolean searchable = false;
		float textWidth = 0;
		try {
			textWidth = line.font().getStringWidth(line.text()) * line.size() / 1000;
			searchable = textWidth <= width;
		} catch (IllegalArgumentException unsupportedCharacter) {

			// Retain scientific symbols visually when a PDF font
			// cannot encode them.
		}
		float baseline = cursorY - line.layout().getAscent() - 1;
		if (!line.rightText().isEmpty()) {
			float rightWidth = line.font().getStringWidth(line.rightText()) * line.size() / 1000;
			if (!searchable || textWidth + rightWidth + GAP > width) {
				throw new IOException("Revision Question heading cannot fit on one line");
			}

			// Draw both fields at the same baseline using independent
			// horizontal positions rather than padding with spaces.
			try (PDPageContentStream stream = new PDPageContentStream(document, page,
					PDPageContentStream.AppendMode.APPEND, true, true)) {
				stream.beginText();
				stream.setFont(line.font(), line.size());
				stream.newLineAtOffset(leftMargin(), baseline);
				stream.showText(line.text());
				stream.endText();
				stream.beginText();
				stream.setFont(line.font(), line.size());
				stream.newLineAtOffset(leftMargin() + width - rightWidth, baseline);
				stream.showText(line.rightText());
				stream.endText();
			}
		} else if (searchable) {
			float x = line.rightAligned() ? leftMargin() + width - textWidth : leftMargin();
			try (PDPageContentStream stream = new PDPageContentStream(document, page,
					PDPageContentStream.AppendMode.APPEND, true, true)) {
				stream.beginText();
				stream.setFont(line.font(), line.size());
				stream.newLineAtOffset(x, baseline);
				stream.showText(line.text());
				stream.endText();
			}
		} else {

			// Preserve the existing raster fallback for unsupported
			// scientific text, including its requested alignment.
			int scale = 3;
			int imageWidth = (int) Math.floor(width * scale);
			int imageHeight = (int) Math.ceil((height - 3) * scale);
			BufferedImage image = new BufferedImage(imageWidth, imageHeight, BufferedImage.TYPE_INT_RGB);
			Graphics2D graphics = image.createGraphics();
			try {
				graphics.setColor(Color.WHITE);
				graphics.fillRect(0, 0, imageWidth, imageHeight);
				graphics.setColor(Color.BLACK);
				graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
				graphics.scale(scale, scale);
				float x = line.rightAligned() ? Math.max(1, width - line.layout().getAdvance() - 1) : 1;
				line.layout().draw(graphics, x, line.layout().getAscent() + 1);
			} finally {
				graphics.dispose();
			}
			PDImageXObject raster = LosslessFactory.createFromImage(document, image);
			float imageHeightPoints = (float) imageHeight / scale;
			try (PDPageContentStream stream = new PDPageContentStream(document, page,
					PDPageContentStream.AppendMode.APPEND, true, true)) {
				stream.drawImage(raster, leftMargin(), cursorY - imageHeightPoints, (float) imageWidth / scale,
						imageHeightPoints);
			}
		}
		cursorY -= height;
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

	private float fittedRevisionScale(QuestionExtractor.RasterFragment fragment) {
		BufferedImage image = fragment.image();
		float width = PDRectangle.A4.getWidth() - 2 * leftMargin();
		return Math.min(fragment.pointsPerPixel(),
				Math.min(width / image.getWidth(), (availableHeight() - GAP - 0.5f) / image.getHeight()));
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

	private void writeRevisionGridCell(PDPageContentStream stream, PDFont font, String text, float centreX,
			float baseline, float columnWidth) throws IOException {
		try {
			float fontWidth = font.getStringWidth(text);
			float size = Math.min(11, (columnWidth - 8) * 1000 / Math.max(1, fontWidth));
			float width = fontWidth * size / 1000;
			stream.beginText();
			stream.setFont(font, size);
			stream.newLineAtOffset(centreX - width / 2, baseline);
			stream.showText(text);
			stream.endText();
		} catch (IllegalArgumentException unsupportedCharacter) {

			// Preserve unusual curriculum codes which the standard
			// PDF font cannot encode rather than aborting the export.
			Font layoutFont = new Font(Font.SANS_SERIF, Font.PLAIN, 11);
			FontRenderContext context = new FontRenderContext(null, true, true);
			TextLayout layout = new TextLayout(text, layoutFont, context);
			float scale = Math.min(1, (columnWidth - 8) / layout.getAdvance());
			int resolution = 3;
			float width = layout.getAdvance() * scale + 2;
			float height = (layout.getAscent() + layout.getDescent() + 2) * scale;
			BufferedImage image = new BufferedImage(Math.max(1, (int) Math.ceil(width * resolution)),
					Math.max(1, (int) Math.ceil(height * resolution)), BufferedImage.TYPE_INT_RGB);
			Graphics2D graphics = image.createGraphics();
			try {
				graphics.setColor(Color.WHITE);
				graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
				graphics.setColor(Color.BLACK);
				graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
				graphics.scale(resolution * scale, resolution * scale);
				layout.draw(graphics, 1, layout.getAscent());
			} finally {
				graphics.dispose();
			}
			PDImageXObject raster = LosslessFactory.createFromImage(document, image);
			stream.drawImage(raster, centreX - width / 2, baseline - layout.getDescent() * scale, width, height);
		}
	}

	record RevisionAnswerRow(int number, String response, String descriptorCode) {

		RevisionAnswerRow {
			Objects.requireNonNull(response, "response");
			Objects.requireNonNull(descriptorCode, "descriptorCode");
		}

		RevisionAnswerRow(int number, String response) {
			this(number, response, "");
		}
	}

	record RevisionLine(String text, PDFont font, float size, TextLayout layout, boolean rightAligned,
			String rightText) {

		RevisionLine(String text, PDFont font, float size, TextLayout layout) {
			this(text, font, size, layout, false, "");
		}

		float height() {
			return Math.max(size + 4, layout.getAscent() + layout.getDescent() + layout.getLeading() + 3) + 3;
		}
	}

	record RevisionBlock(RevisionLine line, QuestionExtractor.RasterFragment raster, boolean bordered) {

		RevisionBlock {
			if ((line == null) == (raster == null)) {
				throw new IllegalArgumentException("A revision block must contain either text or an image");
			}
			if (bordered && raster == null) {
				throw new IllegalArgumentException("Only revision images may have borders");
			}
		}

		RevisionBlock(RevisionLine line, QuestionExtractor.RasterFragment raster) {
			this(line, raster, false);
		}

		static RevisionBlock image(QuestionExtractor.RasterFragment fragment) {
			return new RevisionBlock(null, Objects.requireNonNull(fragment, "fragment"), false);
		}

		static RevisionBlock borderedImage(QuestionExtractor.RasterFragment fragment) {
			return new RevisionBlock(null, Objects.requireNonNull(fragment, "fragment"), true);
		}
	}
}
