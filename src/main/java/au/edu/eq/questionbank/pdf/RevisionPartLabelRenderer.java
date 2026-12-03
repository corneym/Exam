package au.edu.eq.questionbank.pdf;

import java.awt.Color;
import java.awt.Font;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.font.FontRenderContext;
import java.awt.font.TextLayout;
import java.awt.geom.Rectangle2D;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.pdfbox.text.TextPosition;

import au.edu.eq.questionbank.model.ImageQuestionContentPart;
import au.edu.eq.questionbank.model.PdfQuestionContentPart;
import au.edu.eq.questionbank.model.Question;
import au.edu.eq.questionbank.model.QuestionContentPart;
import au.edu.eq.questionbank.model.QuestionRegion;

/**
 * Replaces identifiable source part labels in cropped revision images. The
 * source document and original raster fragments are never modified.
 */
final class RevisionPartLabelRenderer {

	private RevisionPartLabelRenderer() {
	}

	static RelabelledBody relabel(Question question, List<QuestionExtractor.RasterFragment> fragments,
			PdfStore pdfStore, String originalLabel, String replacementLabel, String fontFamily) throws IOException {
		RelabelledBody unchanged = new RelabelledBody(fragments, false);
		if (originalLabel.isEmpty() || question.getRegions().isEmpty()) {
			return unchanged;
		}
		Path path = pdfStore.resolve(question.getBooklet().getSourceDocument().getRelativePath());
		boolean allowBareLabel = "Oxford".equalsIgnoreCase(question.getExam().getProvider().getName());
		Set<RegionKey> seen = new HashSet<>();
		int fragmentIndex = 0;
		int replacedIndex = -1;
		QuestionExtractor.RasterFragment replacement = null;
		try (PDDocument source = Loader.loadPDF(path.toFile())) {
			for (QuestionContentPart part : question.getContentParts()) {
				if (part instanceof ImageQuestionContentPart) {
					fragmentIndex++;
					continue;
				}
				if (part instanceof PdfQuestionContentPart pdfPart) {
					QuestionRegion region = pdfPart.region();

					// Match the existing renderer's first-occurrence
					// deduplication and authoritative content order.
					if (!seen.add(RegionKey.from(region))) {
						continue;
					}
					Optional<QuestionExtractor.RasterFragment> candidate = replaceRegion(source, region,
							fragments.get(fragmentIndex), originalLabel, replacementLabel, allowBareLabel, fontFamily);
					if (candidate.isPresent()) {

						// More than one plausible location is ambiguous.
						// Do not modify either captured region.
						if (replacedIndex >= 0) {
							return unchanged;
						}
						replacedIndex = fragmentIndex;
						replacement = candidate.orElseThrow();
					}
					fragmentIndex++;
					continue;
				}
				throw new IllegalStateException("Unsupported Question content part: " + part.getClass().getName());
			}
		}
		if (fragmentIndex != fragments.size()) {
			throw new IllegalStateException("Question regions do not match rendered fragments");
		}
		if (replacedIndex < 0) {
			return unchanged;
		}
		List<QuestionExtractor.RasterFragment> result = new ArrayList<>(fragments);
		result.set(replacedIndex, replacement);
		return new RelabelledBody(result, true);
	}

	static Optional<QuestionExtractor.RasterFragment> replaceRegion(PDDocument source, QuestionRegion region,
			QuestionExtractor.RasterFragment fragment, String originalLabel, String replacementLabel,
			boolean allowBareLabel, String fontFamily) throws IOException {
		PDPage page = source.getPage(region.pageNumber() - 1);
		PDRectangle cropBox = page.getCropBox();

		// Only modify geometries for which text coordinates and displayed
		// raster coordinates can be reconciled reliably.
		if (page.getRotation() != 0 || page.getUserUnit() != 1.0f || cropBox.getLowerLeftX() != 0
				|| cropBox.getLowerLeftY() != 0 || originalLabel.isEmpty()) {
			return Optional.empty();
		}
		float pageWidth = cropBox.getWidth();
		float pageHeight = cropBox.getHeight();
		double regionLeft = region.x() * pageWidth;
		double regionTop = region.y() * pageHeight;
		double regionRight = (region.x() + region.width()) * pageWidth;
		double regionBottom = (region.y() + region.height()) * pageHeight;
		List<TextPosition> positions = readPositions(source, region.pageNumber());

		// Do not attempt coordinate-based erasure on pages containing
		// text whose direction is not supported by this renderer.
		if (positions.stream().anyMatch(position -> position.getDir() != 0)) {
			return Optional.empty();
		}
		List<TextPosition> captured = positions.stream()
				.filter(position -> position.getXDirAdj() >= regionLeft && position.getXDirAdj() < regionRight
						&& position.getYDirAdj() >= regionTop && position.getYDirAdj() < regionBottom)
				.sorted(Comparator.comparingDouble(TextPosition::getYDirAdj)
						.thenComparingDouble(TextPosition::getXDirAdj))
				.toList();
		if (captured.isEmpty()) {
			return Optional.empty();
		}
		float firstBaseline = captured.getFirst().getYDirAdj();
		List<TextPosition> firstLine = captured.stream()
				.filter(position -> Math.abs(position.getYDirAdj() - firstBaseline) <= 1.5f)
				.sorted(Comparator.comparingDouble(TextPosition::getXDirAdj)).toList();
		TextPosition first = firstLine.getFirst();

		// Only a leading identifier near the captured upper-left
		// corner is eligible. Never search ordinary response text.
		if (first.getXDirAdj() - regionLeft > 35 || firstBaseline - regionTop > 35) {
			return Optional.empty();
		}
		List<String> alternatives = new ArrayList<>();
		alternatives.add(originalLabel);
		if (originalLabel.startsWith("(")) {
			alternatives.add(originalLabel.substring(1));
		}
		if (allowBareLabel) {
			String bare = originalLabel.replace("(", "").replace(")", "").strip();
			if (bare.matches("[a-zA-Z]")) {
				PDRectangle sourceRegion = new PDRectangle((float) regionLeft, (float) (pageHeight - regionBottom),
						(float) (regionRight - regionLeft), (float) (regionBottom - regionTop));

				// Reuse the verified Oxford identifier-column restriction.
				PDRectangle search = PrintablePdfRegionWriter.questionPartLabelSearchRegion(source, region.pageNumber(),
						sourceRegion, bare.toLowerCase(Locale.ROOT));
				if (search != null && first.getXDirAdj() >= search.getLowerLeftX()
						&& first.getXDirAdj() <= search.getUpperRightX()
						&& pageHeight - firstBaseline >= search.getLowerLeftY()
						&& pageHeight - firstBaseline <= search.getUpperRightY()) {
					alternatives.add(bare);
				}
			}
		}
		for (String alternative : alternatives) {
			List<TextPosition> matched = matchLeadingLabel(firstLine, alternative);
			if (!matched.isEmpty()) {
				return replacePixels(fragment, region, pageWidth, pageHeight, positions, matched, replacementLabel,
						fontFamily);
			}
		}
		return Optional.empty();
	}

	private static boolean hasInk(BufferedImage image, Rectangle area) {
		for (int y = area.y + 1; y < area.y + area.height - 1; y++) {
			for (int x = area.x + 1; x < area.x + area.width - 1; x++) {
				int rgb = image.getRGB(x, y);
				int red = (rgb >>> 16) & 0xff;
				int green = (rgb >>> 8) & 0xff;
				int blue = rgb & 0xff;
				if (red < 200 && green < 200 && blue < 200) {
					return true;
				}
			}
		}
		return false;
	}

	private static boolean hasWhiteBorder(BufferedImage image, Rectangle area) {
		for (int x = area.x; x < area.x + area.width; x++) {
			if (!isWhite(image.getRGB(x, area.y)) || !isWhite(image.getRGB(x, area.y + area.height - 1))) {
				return false;
			}
		}
		for (int y = area.y; y < area.y + area.height; y++) {
			if (!isWhite(image.getRGB(area.x, y)) || !isWhite(image.getRGB(area.x + area.width - 1, y))) {
				return false;
			}
		}
		return true;
	}

	private static boolean isWhite(int rgb) {
		return ((rgb >>> 16) & 0xff) >= 245 && ((rgb >>> 8) & 0xff) >= 245 && (rgb & 0xff) >= 245;
	}

	private static List<TextPosition> matchLeadingLabel(List<TextPosition> line, String label) {
		List<TextPosition> matched = new ArrayList<>();
		StringBuilder candidate = new StringBuilder();
		float previousEnd = Float.NaN;
		for (int index = 0; index < line.size(); index++) {
			TextPosition position = line.get(index);
			if (!Float.isNaN(previousEnd) && position.getXDirAdj() - previousEnd > 2) {
				return List.of();
			}
			candidate.append(position.getUnicode());
			if (!label.startsWith(candidate.toString())) {
				return List.of();
			}
			matched.add(position);
			previousEnd = position.getXDirAdj() + position.getWidthDirAdj();
			if (label.contentEquals(candidate)) {

				// Reject occurrences embedded in a following word or
				// expression. A real identifier must end as a token.
				if (index + 1 < line.size() && line.get(index + 1).getXDirAdj() - previousEnd < 1.0f) {
					return List.of();
				}
				return List.copyOf(matched);
			}
		}
		return List.of();
	}

	private static List<TextPosition> readPositions(PDDocument source, int pageNumber) throws IOException {
		List<TextPosition> positions = new ArrayList<>();
		PDFTextStripper stripper = new PDFTextStripper() {

			@Override
			protected void processTextPosition(TextPosition text) {
				String unicode = text.getUnicode();
				if (unicode != null && !unicode.isBlank()) {
					positions.add(text);
				}
				super.processTextPosition(text);
			}
		};
		stripper.setStartPage(pageNumber);
		stripper.setEndPage(pageNumber);
		stripper.getText(source);
		return positions;
	}

	private static Optional<QuestionExtractor.RasterFragment> replacePixels(QuestionExtractor.RasterFragment fragment,
			QuestionRegion region, float pageWidth, float pageHeight, List<TextPosition> positions,
			List<TextPosition> matched, String replacementLabel, String fontFamily) {
		BufferedImage original = fragment.image();

		// Reconstruct the rendering DPI and use the same floating-point
		// calculation as PDFRenderer.renderImageWithDPI().
		// Directly inverting pointsPerPixel can produce a different
		// rounded raster dimension.
		float renderDpi = 72.0f / fragment.pointsPerPixel();
		float scale = renderDpi / 72.0f;
		int fullWidth = Math.max(1, (int) Math.floor(pageWidth * scale));
		int fullHeight = Math.max(1, (int) Math.floor(pageHeight * scale));

		// Reproduce QuestionExtractor's endpoint-based crop geometry.
		int cropLeft = (int) Math.floor(region.x() * fullWidth);
		int cropTop = (int) Math.floor(region.y() * fullHeight);
		int cropRight = Math.min(fullWidth, (int) Math.ceil((region.x() + region.width()) * fullWidth));
		int cropBottom = Math.min(fullHeight, (int) Math.ceil((region.y() + region.height()) * fullHeight));
		if (cropRight - cropLeft != original.getWidth() || cropBottom - cropTop != original.getHeight()) {
			return Optional.empty();
		}
		TextPosition first = matched.getFirst();
		TextPosition last = matched.getLast();
		float fontSize = first.getFontSizeInPt();
		if (!Float.isFinite(fontSize) || fontSize < 4 || fontSize > 24) {
			return Optional.empty();
		}
		float x = first.getXDirAdj() * scale - cropLeft;
		float baseline = first.getYDirAdj() * scale - cropTop;
		float originalRight = (last.getXDirAdj() + last.getWidthDirAdj()) * scale - cropLeft;
		Font font = new Font(fontFamily, Font.PLAIN, 1).deriveFont(fontSize * scale);
		FontRenderContext fontContext = new FontRenderContext(null, true, true);
		TextLayout layout = replacementLabel.isEmpty() ? null : new TextLayout(replacementLabel, font, fontContext);
		double left = x;
		double right = originalRight;
		double top = baseline - fontSize * scale;
		double bottom = baseline + fontSize * scale * 0.35;
		if (layout != null) {
			Rectangle2D bounds = layout.getBounds();
			left = Math.min(left, x + bounds.getMinX());
			right = Math.max(right, x + bounds.getMaxX());
			top = Math.min(top, baseline + bounds.getMinY());
			bottom = Math.max(bottom, baseline + bounds.getMaxY());
		}
		float padding = 0.75f * scale;
		int maskLeft = (int) Math.floor(left - padding);
		int maskTop = (int) Math.floor(top - padding);
		int maskRight = (int) Math.ceil(right + padding);
		int maskBottom = (int) Math.ceil(bottom + padding);
		Rectangle mask = new Rectangle(maskLeft, maskTop, maskRight - maskLeft, maskBottom - maskTop);

		// Do not erase pixels outside the authorised capture, or replace
		// labels against coloured or uncertain backgrounds.
		if (mask.width < 3 || mask.height < 3 || mask.x < 0 || mask.y < 0 || maskRight > original.getWidth()
				|| maskBottom > original.getHeight() || !hasWhiteBorder(original, mask) || !hasInk(original, mask)) {
			return Optional.empty();
		}
		for (TextPosition position : positions) {
			if (matched.contains(position)) {
				continue;
			}
			float otherX = position.getXDirAdj() * scale - cropLeft;
			float otherBaseline = position.getYDirAdj() * scale - cropTop;
			float otherSize = Math.max(1, position.getFontSizeInPt()) * scale;
			Rectangle2D other = new Rectangle2D.Float(otherX, otherBaseline - otherSize,
					Math.max(1, position.getWidthDirAdj() * scale), otherSize * 1.35f);

			// Never paint over another source text position.
			if (mask.intersects(other)) {
				return Optional.empty();
			}
		}

		// Create an independent image. The original source and the
		// extractor's raster remain unchanged.
		BufferedImage output = new BufferedImage(original.getWidth(), original.getHeight(), BufferedImage.TYPE_INT_RGB);
		Graphics2D graphics = output.createGraphics();
		try {
			graphics.drawImage(original, 0, 0, null);
			graphics.setColor(Color.WHITE);
			graphics.fillRect(mask.x, mask.y, mask.width, mask.height);
			if (layout != null) {
				graphics.setColor(Color.BLACK);
				graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
				graphics.setRenderingHint(RenderingHints.KEY_FRACTIONALMETRICS,
						RenderingHints.VALUE_FRACTIONALMETRICS_ON);
				layout.draw(graphics, x, baseline);
			}
		} finally {
			graphics.dispose();
		}
		return Optional.of(new QuestionExtractor.RasterFragment(output, fragment.pointsPerPixel()));
	}

	record RelabelledBody(List<QuestionExtractor.RasterFragment> fragments, boolean replaced) {

		RelabelledBody {
			fragments = List.copyOf(fragments);
		}
	}

	private record RegionKey(int pageNumber, double x, double y, double width, double height) {

		private static RegionKey from(QuestionRegion region) {
			return new RegionKey(region.pageNumber(), region.x(), region.y(), region.width(), region.height());
		}
	}
}
