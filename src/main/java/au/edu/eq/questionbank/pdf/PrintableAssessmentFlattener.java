package au.edu.eq.questionbank.pdf;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.OutputStream;

import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.common.PDRectangle;
import org.apache.pdfbox.pdmodel.graphics.image.LosslessFactory;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.rendering.PDFRenderer;

/**
 * Produces image-only printable assessment PDFs from completed examination
 * documents.
 *
 * <p>
 * Only the visible pixels of each completed page are transferred to the
 * destination document. Source page resources, hidden text, forms and
 * annotations are not transferred.
 */
final class PrintableAssessmentFlattener {

	private PrintableAssessmentFlattener() {
	}

	static void save(PDDocument prepared, OutputStream output) throws IOException {
		PDFRenderer renderer = new PDFRenderer(prepared);
		try (PDDocument flattened = new PDDocument()) {
			for (int index = 0; index < prepared.getNumberOfPages(); index++) {
				PDPage sourcePage = prepared.getPage(index);
				PDRectangle cropBox = sourcePage.getCropBox();
				float width = cropBox.getWidth();
				float height = cropBox.getHeight();
				int rotation = sourcePage.getRotation();

				// Preserve the displayed page orientation without
				// retaining a rotation transformation in the output.
				if (rotation == 90 || rotation == 270) {
					float originalWidth = width;
					width = height;
					height = originalWidth;
				}
				if (!Float.isFinite(width) || !Float.isFinite(height) || width <= 0 || height <= 0
						|| sourcePage.getUserUnit() != 1.0f) {
					throw new IOException("Unsupported assessment page geometry.");
				}
				BufferedImage rendered = renderer.renderImageWithDPI(index, QuestionExtractor.PRINTABLE_RENDER_DPI);
				try {
					PDPage destination = new PDPage(new PDRectangle(width, height));
					flattened.addPage(destination);

					// Create a new image resource from visible pixels.
					// No source document objects are imported.
					PDImageXObject image = LosslessFactory.createFromImage(flattened, rendered);
					try (PDPageContentStream stream = new PDPageContentStream(flattened, destination)) {
						stream.drawImage(image, 0, 0, width, height);
					}
				} finally {
					rendered.flush();
				}
			}

			// Preserve only the explicitly generated source attribution
			// metadata, not the intermediate document's metadata dictionary.
			String sources = prepared.getDocumentInformation().getCustomMetadataValue("Source examinations");
			if (sources != null) {
				flattened.getDocumentInformation().setCustomMetadataValue("Source examinations", sources);
			}
			flattened.save(output);
		}
	}
}
