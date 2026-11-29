package au.edu.eq.questionbank.ui.pdf;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.BiConsumer;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.Predicate;

import au.edu.eq.questionbank.pdf.PdfSession;
import javafx.application.Platform;
import javafx.concurrent.Task;
import javafx.embed.swing.SwingFXUtils;
import javafx.geometry.Pos;
import javafx.scene.Cursor;
import javafx.scene.control.Button;
import javafx.scene.control.CheckBox;
import javafx.scene.control.Label;
import javafx.scene.control.ScrollPane;
import javafx.scene.control.TextField;
import javafx.scene.control.Tooltip;
import javafx.scene.image.Image;
import javafx.scene.image.ImageView;
import javafx.scene.input.MouseButton;
import javafx.scene.input.MouseEvent;
import javafx.scene.layout.HBox;
import javafx.scene.layout.Pane;
import javafx.scene.layout.Priority;
import javafx.scene.layout.VBox;
import javafx.scene.paint.Color;
import javafx.scene.shape.Circle;
import javafx.scene.shape.Rectangle;

/**
 * Displays either an exam booklet PDF or an answer PDF and reports rectangular
 * page selections in proportional page coordinates.
 */
public final class PdfWorkspacePane extends VBox implements AutoCloseable {

	private static final int PAGE_FIELD_COLUMNS = 4;
	private static final int PAGE_FIELD_MAX_WIDTH = 70;
	private static final Color SELECTION_FILL = Color.rgb(0, 120, 215, 0.15);
	private static final Color SELECTION_COLOR = Color.rgb(0, 90, 180);
	private static final int SELECTION_STROKE_WIDTH = 2;
	private static final double ANCHOR_STROKE_WIDTH = 1.5;
	private static final int ANCHOR_CLICK_COUNT = 2;
	private static final float DISPLAY_DPI = 120;
	private static final double MIN_SELECTION_SIZE = 5.0;
	private static final double PAGE_CONTROL_SPACING = 10.0;
	private static final double ANCHOR_MARKER_RADIUS = 5.0;
	private static final Color STORED_REGION_FILL = Color.rgb(160, 160, 160, 0.18);
	private static final Color STORED_REGION_STROKE = Color.rgb(110, 110, 110, 0.75);
	private static final double STORED_REGION_STROKE_WIDTH = 1.5;
	private static final double STORED_REGION_TOP_MARGIN = 12.0;

	// PDF sessions and document lifecycle.
	private Path answerPdfPath;
	private PdfSession answerPdfSession;
	private boolean closed;
	private long documentRequest;
	private PdfSession examPdfSession;
	private PdfSession viewerPdfSession;

	// Page viewport and selection geometry.
	private boolean anchoredSelectionActive;
	private DocumentMode anchoredSelectionDocument;
	private boolean anchoredSelectionFullWidth;
	private int anchoredSelectionPageNumber;
	private double anchoredSelectionX;
	private double anchoredSelectionY;
	private final ScrollPane pageScrollPane;
	private double selectionStartX;
	private double selectionStartY;
	private boolean storedRegionScrollPending;

	// Controls and initial workflow state (initialisation order retained).
	private final List<RegionSelection> storedRegionHighlights = new ArrayList<>();
	private final List<StoredRegionHighlight> visibleStoredRegionHighlights = new ArrayList<>();
	private final Pane pagePane = new Pane();
	private final ImageView pageView = new ImageView();
	private final Rectangle selectionRectangle = new Rectangle();
	private final Button nextButton = new Button("Next");
	private final Button previousButton = new Button("Previous");
	private final Label pageLabel = new Label("No PDF selected");
	private final TextField pageNumberField = new TextField();
	private final CheckBox fullWidthSelectionCheckBox = new CheckBox("Full width selection");
	private DocumentMode displayedDocument = DocumentMode.EXAM;
	private DocumentMode viewerReturnDocument = DocumentMode.EXAM;
	private int currentPageNumber = 1;
	private int viewerReturnPageNumber = 1;
	private int examPageNumber = 1;
	private int answerPageNumber = 1;
	private Predicate<DocumentMode> selectionAvailable = _ -> false;
	private Consumer<RegionSelection> selectionHandler = _ -> {
	};
	private IntConsumer pageChangedHandler = _ -> {
	};
	private Runnable selectionModeChangedHandler = () -> {
	};
	private BooleanSupplier pageNavigationAllowed = () -> true;
	private final Circle selectionAnchorMarker = new Circle(ANCHOR_MARKER_RADIUS);
	private final Button viewerCompletionButton = new Button("Finish Inspection");
	private Runnable viewerCompletionHandler = () -> {
	};

	// Report user-driven cancellation separately from programmatic clearSelection()
	// so the application can clear the logical owner without creating a callback
	// loop.
	private Runnable selectionCancelledHandler = () -> {
	};

	// Reports synchronous render attempts for performance and regression
	// diagnostics.
	private BiConsumer<DocumentMode, Integer> pageRenderObserver = (_, _) -> {
	};

	/**
	 * Creates an empty PDF workspace with navigation and region-selection controls.
	 */
	public PdfWorkspacePane() {
		pageScrollPane = createScrollPane();
		configurePageView();
		configureSelectionRectangle();
		configureSelectionHandlers();
		configureNavigation();

		// Stored-region scrolling can complete only after both the content and
		// viewport have acquired their real layout dimensions.
		pagePane.heightProperty().addListener((_, _, _) -> completePendingStoredRegionScroll());
		pageScrollPane.viewportBoundsProperty().addListener((_, _, _) -> completePendingStoredRegionScroll());
		getChildren().addAll(pageScrollPane, createPageControls());
	}

	/**
	 * Clears all Exam, Answer and standalone viewer documents while leaving this
	 * workspace available for later reuse.
	 * <p>
	 * Any outstanding asynchronous document load is invalidated before the existing
	 * sessions are closed.
	 */
	public void clearDocuments() {
		documentRequest++;
		Exception failure = null;
		try {
			failure = closeSession(examPdfSession, failure);
		} finally {
			examPdfSession = null;
		}
		try {
			failure = closeSession(answerPdfSession, failure);
		} finally {
			answerPdfSession = null;
			answerPdfPath = null;
		}
		try {
			failure = closeSession(viewerPdfSession, failure);
		} finally {
			viewerPdfSession = null;
		}

		// No persisted or live rectangle may survive after its source document has
		// ceased to belong to the current application context.
		clearStoredRegionHighlights();
		clearSelection();

		// Viewer-only actions and return state also belong to the document being
		// discarded rather than to the reusable workspace.
		hideViewerCompletionAction();
		displayedDocument = DocumentMode.EXAM;
		viewerReturnDocument = DocumentMode.EXAM;
		currentPageNumber = 1;
		viewerReturnPageNumber = 1;
		examPageNumber = 1;
		answerPageNumber = 1;

		// Restore the ordinary empty-workspace presentation ready for a later Exam or
		// Answer document.
		pagePane.setCursor(Cursor.DEFAULT);
		fullWidthSelectionCheckBox.setVisible(true);
		fullWidthSelectionCheckBox.setManaged(true);
		clearDisplayedPage();
		if (failure != null) {
			throw new IllegalStateException("Unable to clear the PDF workspace", failure);
		}
	}

	/**
	 * Removes the visible pending selection rectangle.
	 */
	public void clearSelection() {
		clearAnchoredSelectionState();
		selectionRectangle.setVisible(false);
		selectionRectangle.setWidth(0);
		selectionRectangle.setHeight(0);
	}

	/**
	 * Removes all persisted-region overlays from the PDF workspace.
	 */
	public void clearStoredRegionHighlights() {
		storedRegionScrollPending = false;

		// Remove only the grey persisted-region nodes. The blue live selection
		// rectangle has an independent lifecycle.
		for (StoredRegionHighlight highlight : visibleStoredRegionHighlights) {
			pagePane.getChildren().remove(highlight.rectangle());
		}
		visibleStoredRegionHighlights.clear();
		storedRegionHighlights.clear();
	}

	/**
	 * Closes every PDF session and prevents late asynchronous loads from applying.
	 */
	@Override
	public void close() throws Exception {
		closed = true;
		documentRequest++;
		Exception failure = null;
		try {
			failure = closeSession(examPdfSession, failure);
		} finally {
			examPdfSession = null;
		}
		try {
			failure = closeSession(answerPdfSession, failure);
		} finally {
			answerPdfSession = null;
		}
		try {
			failure = closeSession(viewerPdfSession, failure);
		} finally {
			viewerPdfSession = null;
		}
		if (failure != null) {
			throw failure;
		}
	}

	/**
	 * Closes the managed Answer PDF without affecting an independently open Exam or
	 * viewer document.
	 */
	public void closeAnswerPdf() {
		documentRequest++;
		Exception failure = closeSession(answerPdfSession, null);
		answerPdfSession = null;
		answerPdfPath = null;
		if (displayedDocument == DocumentMode.ANSWER) {
			clearDisplayedPage();
		}
		if (failure != null) {
			throw new IllegalStateException("Unable to close the Answer PDF", failure);
		}
	}

	/**
	 * Closes the managed Exam PDF without affecting an independently open Answer or
	 * viewer document.
	 */
	public void closeExamPdf() {
		documentRequest++;
		Exception failure = closeSession(examPdfSession, null);
		examPdfSession = null;

		// Stored-region overlays belong to Question-side editing and must never
		// survive after its source Exam document has been closed.
		clearStoredRegionHighlights();
		if (displayedDocument == DocumentMode.EXAM) {
			clearDisplayedPage();
		}
		if (failure != null) {
			throw new IllegalStateException("Unable to close the Exam PDF", failure);
		}
	}

	/**
	 * Closes the managed Exam and Answer PDF sessions without closing the workspace
	 * itself.
	 * <p>
	 * Exam metadata correction uses this before relocating managed files so no open
	 * PDFBox document can retain an operating-system file handle on a source that
	 * must be moved.
	 */
	public void closeManagedPdfSessions() {
		documentRequest++;
		boolean managedDocumentDisplayed = displayedDocument == DocumentMode.EXAM
				|| displayedDocument == DocumentMode.ANSWER;
		Exception failure = null;
		try {
			failure = closeSession(examPdfSession, failure);
		} finally {
			examPdfSession = null;
		}
		try {
			failure = closeSession(answerPdfSession, failure);
		} finally {
			answerPdfSession = null;
			answerPdfPath = null;
		}
		clearSelection();
		if (managedDocumentDisplayed) {
			clearDisplayedPage();
		}
		if (failure != null) {
			throw new IllegalStateException("Unable to close managed PDF documents before relocation", failure);
		}
	}

	/**
	 * Closes the standalone viewer session and restores the previously displayed
	 * exam or answer page.
	 */
	public void closeViewerPdf() {
		documentRequest++;

		// Workflow-specific viewer actions belong only to the viewer session being
		// closed.
		hideViewerCompletionAction();
		closeExistingViewerPdfSession();
		displayedDocument = viewerReturnDocument;
		currentPageNumber = viewerReturnPageNumber;
		fullWidthSelectionCheckBox.setVisible(true);
		fullWidthSelectionCheckBox.setManaged(true);
		PdfSession displayedSession = displayedPdfSession();
		if (displayedSession == null) {
			clearDisplayedPage();
			return;
		}
		showCurrentPage();
	}

	/**
	 * Extracts text from the PDF page currently displayed by this workspace.
	 *
	 * @return text extracted from the current one-based page
	 * @throws IOException           if PDFBox cannot extract the page text
	 * @throws IllegalStateException if no PDF is currently displayed
	 */
	public String extractDisplayedPageText() throws IOException {
		PdfSession displayedSession = displayedPdfSession();
		if (displayedSession == null) {
			throw new IllegalStateException("No PDF is currently displayed");
		}
		return displayedSession.extractPageText(currentPageNumber);
	}

	/**
	 * Displays persisted proportional regions and focuses the PDF on the first
	 * region's page. Only regions belonging to the displayed page are highlighted.
	 *
	 * @param regions stored regions to display in their persisted order
	 * @throws NullPointerException     if {@code regions} or an element is
	 *                                  {@code null}
	 * @throws IllegalArgumentException if the regions span different document modes
	 */
	public void focusStoredRegions(List<RegionSelection> regions) {
		if (regions == null) {
			throw new NullPointerException("regions");
		}
		clearStoredRegionHighlights();
		if (regions.isEmpty()) {
			return;
		}
		DocumentMode documentMode = regions.getFirst().documentMode();
		for (RegionSelection region : regions) {
			if (region == null) {
				throw new NullPointerException("regions contains null");
			}
			if (region.documentMode() != documentMode) {
				throw new IllegalArgumentException("Stored regions must belong to one document mode");
			}
			storedRegionHighlights.add(region);
		}
		RegionSelection firstRegion = storedRegionHighlights.getFirst();

		// Retain the focus request until JavaFX has established real page, content
		// and viewport dimensions.
		storedRegionScrollPending = true;
		showPage(firstRegion.documentMode(), firstRegion.pageNumber());

		// showPage() deliberately skips rerendering an already displayed page, so
		// refresh its overlays explicitly as well.
		renderStoredRegionHighlights();
		Platform.runLater(this::completePendingStoredRegionScroll);
	}

	/**
	 * Returns the Answer PDF session owned by the workspace.
	 *
	 * @return the borrowed answer session, or {@code null}; callers must not close
	 *         it
	 */
	public PdfSession getAnswerPdfSession() {
		return answerPdfSession;
	}

	/**
	 * Returns the current one-based page number.
	 *
	 * @return the one-based page currently selected in the workspace
	 */
	public int getCurrentPageNumber() {
		return currentPageNumber;
	}

	/**
	 * Returns the role of the document currently displayed.
	 *
	 * @return the active exam, answer or viewer document mode
	 */
	public DocumentMode getDisplayedDocument() {
		return displayedDocument;
	}

	/**
	 * Returns the Exam PDF session owned by the workspace.
	 *
	 * @return the borrowed exam session, or {@code null}; callers must not close it
	 */
	public PdfSession getExamPdfSession() {
		return examPdfSession;
	}

	/**
	 * Returns whether an Exam PDF is open.
	 *
	 * @return whether an exam PDF session is open
	 */
	public boolean hasExamPdf() {
		return examPdfSession != null;
	}

	/**
	 * Removes any workflow-specific completion action from the PDF viewer.
	 */
	public void hideViewerCompletionAction() {

		// Reset both presentation and callback so a later ordinary viewer session
		// cannot accidentally retain an earlier inspection workflow.
		viewerCompletionButton.setVisible(false);
		viewerCompletionButton.setManaged(false);
		viewerCompletionHandler = () -> {
		};
	}

	/**
	 * Opens and displays an answer PDF, replacing any previous answer session.
	 *
	 * @param path the answer PDF path
	 */
	public void openAnswerPdf(Path path) {
		documentRequest++;
		if (path == null) {
			throw new NullPointerException("path");
		}
		closeExistingAnswerPdfSession();
		try {
			answerPdfSession = PdfSession.open(path);
			answerPdfPath = path.toAbsolutePath().normalize();
			displayedDocument = DocumentMode.ANSWER;
			answerPageNumber = 1;
			currentPageNumber = answerPageNumber;
			pagePane.setCursor(Cursor.CROSSHAIR);
			fullWidthSelectionCheckBox.setVisible(true);
			fullWidthSelectionCheckBox.setManaged(true);
			showCurrentPage();
		} catch (IOException e) {
			throw new RuntimeException("Unable to open answer PDF", e);
		}
	}

	/**
	 * Loads the answer document after a save without rendering on the FX thread.
	 * The worker owns a fresh session until it is handed to the UI, so it never
	 * shares a PDFBox session with selection extraction or navigation.
	 *
	 * @param path      Answer PDF to load
	 * @param completed callback receiving {@code null} on success or the failure
	 */
	public void openAnswerPdfAsync(Path path, Consumer<Throwable> completed) {
		if (closed) {
			completed.accept(new CancellationException("PDF workspace has closed"));
			return;
		}
		Path normalizedPath = path.toAbsolutePath().normalize();
		long request = ++documentRequest;
		boolean sameDocument = answerPdfSession != null && normalizedPath.equals(answerPdfPath);
		if (sameDocument && displayedDocument == DocumentMode.ANSWER) {
			completed.accept(null);
			return;
		}
		int requestedPage = sameDocument ? answerPageNumber : 1;
		Task<LoadedAnswerPage> task = new Task<>() {

			@Override
			protected LoadedAnswerPage call() throws Exception {
				PdfSession session = PdfSession.open(normalizedPath);
				try {
					int page = Math.min(requestedPage, session.getPageCount());
					BufferedImage rendered = session.renderPage(page, DISPLAY_DPI);
					return new LoadedAnswerPage(session, SwingFXUtils.toFXImage(rendered, null), page);
				} catch (Exception | Error failure) {
					try {
						session.close();
					} catch (Exception closeFailure) {
						failure.addSuppressed(closeFailure);
					}
					throw failure;
				}
			}
		};
		task.setOnSucceeded(_ -> {
			LoadedAnswerPage loaded = task.getValue();
			if (request != documentRequest) {
				CancellationException stale = new CancellationException("PDF view changed during loading");
				Exception closeFailure = closeSession(loaded.session(), null);
				if (closeFailure != null) {
					stale.addSuppressed(closeFailure);
				}
				completed.accept(stale);
				return;
			}
			try {
				closeExistingAnswerPdfSession();
			} catch (RuntimeException failure) {
				Exception closeFailure = closeSession(loaded.session(), null);
				if (closeFailure != null) {
					failure.addSuppressed(closeFailure);
				}
				completed.accept(failure);
				return;
			}
			rememberCurrentPageNumber();
			clearSelection();
			answerPdfSession = loaded.session();
			answerPdfPath = normalizedPath;
			displayedDocument = DocumentMode.ANSWER;
			answerPageNumber = loaded.pageNumber();
			currentPageNumber = answerPageNumber;
			pagePane.setCursor(Cursor.CROSSHAIR);
			fullWidthSelectionCheckBox.setVisible(true);
			fullWidthSelectionCheckBox.setManaged(true);
			applyPageImage(loaded.image(), answerPdfSession);
			completed.accept(null);
		});
		task.setOnFailed(_ -> completed.accept(request == documentRequest ? task.getException()
				: new CancellationException("PDF view changed during loading")));
		Thread.ofVirtual().name("answer-pdf-load").start(task);
	}

	/**
	 * Opens and displays an exam PDF, replacing any previous exam session.
	 *
	 * @param path the exam PDF path
	 */
	public void openExamPdf(Path path) {
		documentRequest++;
		if (path == null) {
			throw new NullPointerException("path");
		}
		try {
			if (examPdfSession != null) {
				try {
					examPdfSession.close();
				} finally {
					examPdfSession = null;
				}
			}
			examPdfSession = PdfSession.open(path);
			displayedDocument = DocumentMode.EXAM;
			examPageNumber = 1;
			currentPageNumber = examPageNumber;
			pagePane.setCursor(Cursor.DEFAULT);
			fullWidthSelectionCheckBox.setVisible(true);
			fullWidthSelectionCheckBox.setManaged(true);
			showCurrentPage();
		} catch (Exception e) {
			throw new RuntimeException("Unable to open PDF", e);
		}
	}

	/**
	 * Loads and renders the first Exam page away from the JavaFX application
	 * thread.
	 *
	 * @param path      Exam PDF to load
	 * @param completed callback receiving {@code null} on success or the failure
	 */
	public void openExamPdfAsync(Path path, Consumer<Throwable> completed) {
		if (path == null) {
			throw new NullPointerException("path");
		}
		if (completed == null) {
			throw new NullPointerException("completed");
		}
		if (closed) {
			completed.accept(new CancellationException("PDF workspace has closed"));
			return;
		}
		Path normalizedPath = path.toAbsolutePath().normalize();
		long request = ++documentRequest;
		Task<LoadedExamPage> task = new Task<>() {

			@Override
			protected LoadedExamPage call() throws Exception {
				PdfSession session = PdfSession.open(normalizedPath);
				try {

					// Opening and rendering are the expensive operations. Keep both off the
					// JavaFX thread before handing the completed first page to the workspace.
					BufferedImage rendered = session.renderPage(1, DISPLAY_DPI);
					return new LoadedExamPage(session, SwingFXUtils.toFXImage(rendered, null));
				} catch (Exception | Error failure) {
					try {
						session.close();
					} catch (Exception closeFailure) {
						failure.addSuppressed(closeFailure);
					}
					throw failure;
				}
			}
		};
		task.setOnSucceeded(_ -> {
			LoadedExamPage loaded = task.getValue();
			if (request != documentRequest) {

				// A later document operation owns the workspace. Close this stale worker
				// result instead of allowing it to replace the current document.
				CancellationException stale = new CancellationException("PDF view changed during loading");
				Exception closeFailure = closeSession(loaded.session(), null);
				if (closeFailure != null) {
					stale.addSuppressed(closeFailure);
				}
				completed.accept(stale);
				return;
			}
			Exception closeFailure = closeSession(examPdfSession, null);
			examPdfSession = null;
			if (closeFailure != null) {

				// The newly loaded session must not leak when replacement of the old Exam
				// session cannot be completed cleanly.
				Exception loadedCloseFailure = closeSession(loaded.session(), null);
				if (loadedCloseFailure != null) {
					closeFailure.addSuppressed(loadedCloseFailure);
				}
				completed.accept(closeFailure);
				return;
			}
			rememberCurrentPageNumber();
			clearSelection();
			clearStoredRegionHighlights();
			examPdfSession = loaded.session();
			displayedDocument = DocumentMode.EXAM;
			examPageNumber = 1;
			currentPageNumber = examPageNumber;
			pagePane.setCursor(Cursor.DEFAULT);
			fullWidthSelectionCheckBox.setVisible(true);
			fullWidthSelectionCheckBox.setManaged(true);
			applyPageImage(loaded.image(), examPdfSession);
			completed.accept(null);
		});
		task.setOnFailed(_ -> completed.accept(request == documentRequest ? task.getException()
				: new CancellationException("PDF view changed during loading")));

		// A virtual thread keeps PDFBox open/render work completely outside JavaFX.
		Thread.ofVirtual().name("exam-pdf-load").start(task);
	}

	/**
	 * Opens a standalone PDF for viewing without making it an exam or answer
	 * source.
	 *
	 * @param path the PDF to open
	 */
	public void openViewerPdf(Path path) {
		documentRequest++;
		if (path == null) {
			throw new NullPointerException("path");
		}

		// A viewer begins as an ordinary read-only viewer. A specialised workflow may
		// explicitly add its own completion action after the PDF has opened.
		hideViewerCompletionAction();
		closeExistingViewerPdfSession();
		try {
			viewerPdfSession = PdfSession.open(path);
			if (displayedDocument != DocumentMode.VIEWER) {
				viewerReturnDocument = displayedDocument;
				viewerReturnPageNumber = currentPageNumber;
			}
			displayedDocument = DocumentMode.VIEWER;
			currentPageNumber = 1;
			clearSelection();
			pagePane.setCursor(Cursor.DEFAULT);
			fullWidthSelectionCheckBox.setVisible(false);
			fullWidthSelectionCheckBox.setManaged(false);
			showCurrentPage();
		} catch (IOException e) {
			throw new RuntimeException("Unable to open PDF", e);
		}
	}

	/**
	 * Opens a standalone read-only PDF and renders its first page outside the
	 * JavaFX application thread.
	 *
	 * <p>
	 * A subsequent document request invalidates any outstanding load. Superseded
	 * sessions are closed rather than published. The completion callback receives
	 * null on success or the failure.
	 *
	 * @param path      PDF to open
	 * @param completed completion callback
	 * @throws NullPointerException if either argument is null
	 */
	public void openViewerPdfAsync(Path path, Consumer<Throwable> completed) {
		Objects.requireNonNull(path, "path");
		Objects.requireNonNull(completed, "completed");
		if (closed) {
			completed.accept(new CancellationException("PDF workspace has closed"));
			return;
		}
		Path normalizedPath = path.toAbsolutePath().normalize();
		long request = ++documentRequest;
		Task<LoadedExamPage> task = new Task<>() {

			@Override
			protected LoadedExamPage call() throws Exception {
				PdfSession session = PdfSession.open(normalizedPath);
				try {
					BufferedImage rendered = session.renderPage(1, DISPLAY_DPI);
					return new LoadedExamPage(session, SwingFXUtils.toFXImage(rendered, null));
				} catch (Exception | Error failure) {
					try {
						session.close();
					} catch (Exception closeFailure) {
						failure.addSuppressed(closeFailure);
					}
					throw failure;
				}
			}
		};
		task.setOnSucceeded(_ -> {
			LoadedExamPage loaded = task.getValue();
			if (request != documentRequest || closed) {

				// A newer request owns the workspace. Do not allow
				// a completed older load to replace the current PDF.
				CancellationException stale = new CancellationException("PDF view changed during loading");
				Exception closeFailure = closeSession(loaded.session(), null);
				if (closeFailure != null) {
					stale.addSuppressed(closeFailure);
				}
				completed.accept(stale);
				return;
			}
			Exception closeFailure = closeSession(viewerPdfSession, null);
			viewerPdfSession = null;
			if (closeFailure != null) {
				Exception loadedCloseFailure = closeSession(loaded.session(), null);
				if (loadedCloseFailure != null) {
					closeFailure.addSuppressed(loadedCloseFailure);
				}
				completed.accept(closeFailure);
				return;
			}
			hideViewerCompletionAction();
			if (displayedDocument != DocumentMode.VIEWER) {
				viewerReturnDocument = displayedDocument;
				viewerReturnPageNumber = currentPageNumber;
			}
			viewerPdfSession = loaded.session();
			displayedDocument = DocumentMode.VIEWER;
			currentPageNumber = 1;
			clearSelection();
			pagePane.setCursor(Cursor.DEFAULT);
			fullWidthSelectionCheckBox.setVisible(false);
			fullWidthSelectionCheckBox.setManaged(false);
			applyPageImage(loaded.image(), viewerPdfSession);
			completed.accept(null);
		});
		task.setOnFailed(_ -> completed.accept(request == documentRequest && !closed ? task.getException()
				: new CancellationException("PDF view changed during loading")));
		Thread.ofVirtual().name("viewer-pdf-load").start(task);
	}

	/**
	 * Sets the consumer notified after a PDF page has been displayed.
	 *
	 * @param pageChangedHandler receives the current one-based page number
	 */
	public void setPageChangedHandler(IntConsumer pageChangedHandler) {
		if (pageChangedHandler == null) {
			throw new NullPointerException("pageChangedHandler");
		}
		this.pageChangedHandler = pageChangedHandler;
	}

	/**
	 * Sets the guard consulted before Previous or Next changes the displayed PDF
	 * page.
	 *
	 * @param pageNavigationAllowed returns {@code true} when navigation may proceed
	 */
	public void setPageNavigationAllowed(BooleanSupplier pageNavigationAllowed) {
		if (pageNavigationAllowed == null) {
			throw new NullPointerException("pageNavigationAllowed");
		}
		this.pageNavigationAllowed = pageNavigationAllowed;
	}

	/**
	 * Sets the predicate controlling whether a document accepts region selection.
	 *
	 * @param selectionAvailable selection availability by document mode
	 */
	public void setSelectionAvailable(Predicate<DocumentMode> selectionAvailable) {
		if (selectionAvailable == null) {
			throw new NullPointerException("selectionAvailable");
		}
		this.selectionAvailable = selectionAvailable;
	}

	/**
	 * Sets the callback invoked when a user gesture removes the visible pending
	 * selection without publishing a replacement region.
	 *
	 * @param selectionCancelledHandler callback used to clear the corresponding
	 *                                  logical capture selection
	 */
	public void setSelectionCancelledHandler(Runnable selectionCancelledHandler) {
		if (selectionCancelledHandler == null) {
			throw new NullPointerException("selectionCancelledHandler");
		}

		// Programmatic clearSelection() deliberately does not invoke this callback.
		// Only a user gesture that abandons the visible rectangle reports cancellation.
		this.selectionCancelledHandler = selectionCancelledHandler;
	}

	/**
	 * Updates the cursor to reflect selection availability.
	 *
	 * @param enabled whether region selection is enabled
	 */
	public void setSelectionCursorEnabled(boolean enabled) {
		pagePane.setCursor(enabled ? Cursor.CROSSHAIR : Cursor.DEFAULT);
	}

	/**
	 * Sets the consumer for completed proportional region selections.
	 *
	 * @param selectionHandler the completed-selection consumer
	 */
	public void setSelectionHandler(Consumer<RegionSelection> selectionHandler) {
		if (selectionHandler == null) {
			throw new NullPointerException("selectionHandler");
		}
		this.selectionHandler = selectionHandler;
	}

	/**
	 * Sets the callback invoked when the full-width selection mode changes.
	 *
	 * @param selectionModeChangedHandler callback used to clear any logical pending
	 *                                    capture selection
	 */
	public void setSelectionModeChangedHandler(Runnable selectionModeChangedHandler) {
		if (selectionModeChangedHandler == null) {
			throw new NullPointerException("selectionModeChangedHandler");
		}
		this.selectionModeChangedHandler = selectionModeChangedHandler;
	}

	/**
	 * Switches between the already opened exam and answer documents.
	 *
	 * @param documentMode the document to display
	 */
	public void showDocument(DocumentMode documentMode) {
		documentRequest++;
		if (documentMode == null) {
			throw new NullPointerException("documentMode");
		}
		rememberCurrentPageNumber();
		displayedDocument = documentMode;
		if (documentMode == DocumentMode.EXAM) {
			currentPageNumber = examPageNumber;
		} else if (documentMode == DocumentMode.ANSWER) {
			currentPageNumber = answerPageNumber;
		}
		showCurrentPage();
	}

	/**
	 * Displays a specific one-based page of an already opened document.
	 *
	 * <p>
	 * A cross-document request renders only the final requested page rather than
	 * first rendering the destination document's remembered page.
	 *
	 * @param documentMode document whose page should be displayed
	 * @param pageNumber   one-based page number
	 * @throws NullPointerException     if {@code documentMode} is {@code null}
	 * @throws IllegalStateException    if that document is not currently open
	 * @throws IllegalArgumentException if the page number is outside the document
	 */
	public void showPage(DocumentMode documentMode, int pageNumber) {
		if (documentMode == null) {
			throw new NullPointerException("documentMode");
		}
		PdfSession targetSession = switch (documentMode) {
		case EXAM -> examPdfSession;
		case ANSWER -> answerPdfSession;
		case VIEWER -> viewerPdfSession;
		};
		if (targetSession == null) {
			throw new IllegalStateException("No " + documentMode + " PDF is currently open");
		}
		if (pageNumber < 1 || pageNumber > targetSession.getPageCount()) {
			throw new IllegalArgumentException(
					"Page " + pageNumber + " is outside the document range 1-" + targetSession.getPageCount());
		}
		boolean changingDocument = displayedDocument != documentMode;

		// An already displayed page needs no additional rendering or callback.
		if (!changingDocument && currentPageNumber == pageNumber) {
			restorePageNumberField();
			return;
		}
		if (changingDocument) {

			// Preserve the document-switch generation guard. Any outstanding
			// asynchronous load must not replace the requested page later.
			documentRequest++;

			// Save the departing Exam or Answer page without rendering the
			// destination's previously remembered page.
			rememberCurrentPageNumber();
			displayedDocument = documentMode;
		}

		// Set the final target before rendering. showCurrentPage() retains
		// selection, overlay, navigation and page-changed callback behaviour.
		currentPageNumber = pageNumber;
		showCurrentPage();
	}

	/**
	 * Shows an explicit completion action for the current read-only viewer
	 * workflow.
	 *
	 * @param buttonText visible action text
	 * @param handler    action invoked when the user completes the viewer workflow
	 * @throws NullPointerException     if either argument is {@code null}
	 * @throws IllegalArgumentException if {@code buttonText} is blank
	 */
	public void showViewerCompletionAction(String buttonText, Runnable handler) {
		if (buttonText == null) {
			throw new NullPointerException("buttonText");
		}
		if (handler == null) {
			throw new NullPointerException("handler");
		}
		if (buttonText.isBlank()) {
			throw new IllegalArgumentException("buttonText must not be blank");
		}
		viewerCompletionHandler = handler;
		viewerCompletionButton.setText(buttonText);
		viewerCompletionButton.setManaged(true);
		viewerCompletionButton.setVisible(true);
	}

	/**
	 * Observes synchronous page-render attempts for performance diagnostics.
	 *
	 * @param observer receives the document mode and one-based page number
	 */
	void setPageRenderObserver(BiConsumer<DocumentMode, Integer> observer) {
		pageRenderObserver = Objects.requireNonNull(observer, "observer");
	}

	private void applyPageImage(Image image, PdfSession session) {
		pageView.setImage(image);
		double aspectRatio = image.getHeight() / image.getWidth();
		pagePane.prefHeightProperty().unbind();
		pagePane.prefHeightProperty().bind(pagePane.widthProperty().multiply(aspectRatio));
		pageLabel.setText(
				String.format("%s %d of %d", displayedDocument.pageLabel(), currentPageNumber, session.getPageCount()));
		previousButton.setDisable(currentPageNumber == 1);
		nextButton.setDisable(currentPageNumber == session.getPageCount());
		pageNumberField.setDisable(false);
		pageNumberField.setText(Integer.toString(currentPageNumber));
		rememberCurrentPageNumber();

		// Page navigation must immediately replace grey persisted-region overlays
		// with those belonging to the newly rendered page.
		renderStoredRegionHighlights();
		pageChangedHandler.accept(currentPageNumber);
	}

	private void beginAnchoredSelection(MouseEvent event) {
		double pageWidth = pageView.getBoundsInLocal().getWidth();
		double pageHeight = pageView.getBoundsInLocal().getHeight();
		if (pageWidth <= 0 || pageHeight <= 0) {
			return;
		}
		double x = clamp(event.getX(), 0, pageWidth);
		double y = clamp(event.getY(), 0, pageHeight);
		anchoredSelectionActive = true;
		anchoredSelectionX = x / pageWidth;
		anchoredSelectionY = y / pageHeight;
		anchoredSelectionPageNumber = currentPageNumber;
		anchoredSelectionDocument = displayedDocument;
		anchoredSelectionFullWidth = fullWidthSelectionCheckBox.isSelected();
		selectionAnchorMarker.setCenterX(x);
		selectionAnchorMarker.setCenterY(y);
		selectionAnchorMarker.setVisible(true);
		if (anchoredSelectionFullWidth) {
			selectionRectangle.setX(0);
			selectionRectangle.setWidth(pageWidth);
		} else {
			selectionRectangle.setX(x);
			selectionRectangle.setWidth(0);
		}
		selectionRectangle.setY(y);
		selectionRectangle.setHeight(0);
		selectionRectangle.setVisible(true);
		selectionRectangle.toFront();
		selectionAnchorMarker.toFront();
	}

	private double clamp(double value, double minimum, double maximum) {
		return Math.max(minimum, Math.min(value, maximum));
	}

	private void clearAnchoredSelectionState() {
		anchoredSelectionActive = false;
		anchoredSelectionDocument = null;
		anchoredSelectionPageNumber = 0;
		anchoredSelectionX = 0;
		anchoredSelectionY = 0;
		anchoredSelectionFullWidth = false;
		selectionAnchorMarker.setVisible(false);
	}

	private void clearDisplayedPage() {
		pageView.setImage(null);
		clearSelection();
		pageLabel.setText("No PDF selected");
		pageNumberField.clear();
		pageNumberField.setDisable(true);
		previousButton.setDisable(true);
		nextButton.setDisable(true);
	}

	private void closeExistingAnswerPdfSession() {
		if (answerPdfSession == null) {
			return;
		}
		try {
			answerPdfSession.close();
		} catch (Exception e) {
			throw new IllegalStateException("Unable to close the previous answer PDF", e);
		} finally {
			answerPdfSession = null;
		}
	}

	private void closeExistingViewerPdfSession() {
		if (viewerPdfSession == null) {
			return;
		}
		try {
			viewerPdfSession.close();
		} catch (Exception e) {
			throw new IllegalStateException("Unable to close the previous viewer PDF", e);
		} finally {
			viewerPdfSession = null;
		}
	}

	private Exception closeSession(PdfSession session, Exception existingFailure) {
		if (session == null) {
			return existingFailure;
		}
		try {
			session.close();
		} catch (Exception e) {
			if (existingFailure == null) {
				return e;
			}
			existingFailure.addSuppressed(e);
		}
		return existingFailure;
	}

	private void completeAnchoredSelection(MouseEvent event) {
		double pageWidth = pageView.getBoundsInLocal().getWidth();
		double pageHeight = pageView.getBoundsInLocal().getHeight();
		if (pageWidth <= 0 || pageHeight <= 0) {
			return;
		}
		double anchorX = anchoredSelectionX * pageWidth;
		double anchorY = anchoredSelectionY * pageHeight;
		double currentX = clamp(event.getX(), 0, pageWidth);
		double currentY = clamp(event.getY(), 0, pageHeight);
		selectionRectangle.setY(Math.min(anchorY, currentY));
		selectionRectangle.setHeight(Math.abs(currentY - anchorY));
		if (anchoredSelectionFullWidth) {
			selectionRectangle.setX(0);
			selectionRectangle.setWidth(pageWidth);
		} else {
			selectionRectangle.setX(Math.min(anchorX, currentX));
			selectionRectangle.setWidth(Math.abs(currentX - anchorX));
		}
		if (selectionRectangle.getWidth() < MIN_SELECTION_SIZE || selectionRectangle.getHeight() < MIN_SELECTION_SIZE) {
			selectionAnchorMarker.setVisible(true);
			return;
		}
		clearAnchoredSelectionState();
		selectionRectangle.setVisible(true);
		publishSelection();
	}

	private void completePendingStoredRegionScroll() {
		if (!storedRegionScrollPending || visibleStoredRegionHighlights.isEmpty()) {
			return;
		}
		double pageHeight = pageView.getBoundsInLocal().getHeight();
		double viewportHeight = pageScrollPane.getViewportBounds().getHeight();
		double contentHeight = pagePane.getHeight();

		// A zero value means JavaFX has not completed the corresponding layout pass.
		// Leave the request pending; the dimension listeners will retry it.
		if (pageHeight <= 0 || viewportHeight <= 0 || contentHeight <= 0) {
			return;
		}
		if (pageHeight <= viewportHeight) {

			// The entire page is already visible, so its first stored region needs no
			// vertical scrolling.
			pageScrollPane.setVvalue(pageScrollPane.getVmin());
			storedRegionScrollPending = false;
			return;
		}
		double scrollableHeight = contentHeight - viewportHeight;
		if (scrollableHeight <= 0) {

			// The ImageView has resized but its resizable parent has not yet completed
			// the corresponding layout pass.
			return;
		}
		double topRegionY = visibleStoredRegionHighlights.stream().mapToDouble(highlight -> highlight.region().y())
				.min().orElse(0);
		double requestedTop = Math.max(0, topRegionY * pageHeight - STORED_REGION_TOP_MARGIN);
		double proportionalPosition = clamp(requestedTop / scrollableHeight, 0, 1);

		// Convert the proportional content position through the ScrollPane's actual
		// configured vertical range rather than assuming its default values.
		double vvalue = pageScrollPane.getVmin()
				+ proportionalPosition * (pageScrollPane.getVmax() - pageScrollPane.getVmin());
		pageScrollPane.setVvalue(vvalue);
		storedRegionScrollPending = false;
	}

	private void configureNavigation() {
		previousButton.setDisable(true);
		previousButton.setId("previous-pdf-page");
		nextButton.setDisable(true);
		nextButton.setId("next-pdf-page");
		viewerCompletionButton.setId("finish-pdf-inspection");
		viewerCompletionButton.setVisible(false);
		viewerCompletionButton.setManaged(false);
		viewerCompletionButton.setOnAction(_ -> {

			// Finish the current JavaFX button event before the application closes VIEWER
			// mode and opens the next modal workflow. Opening the count dialog directly
			// inside this event can leave nested dialog processing in an invalid state.
			Runnable completionHandler = viewerCompletionHandler;
			Platform.runLater(completionHandler);
		});
		pageNumberField.setId("pdf-page-number");
		pageNumberField.setPrefColumnCount(PAGE_FIELD_COLUMNS);
		pageNumberField.setMaxWidth(PAGE_FIELD_MAX_WIDTH);
		pageNumberField.setDisable(true);
		pageNumberField.setPromptText("Page");
		pageNumberField.setOnAction(_ -> goToEnteredPage());
		previousButton.setOnAction(_ -> previousPage());
		nextButton.setOnAction(_ -> nextPage());
	}

	private void configurePageView() {
		pageView.setId("pdf-page-view");
		pageView.setPreserveRatio(true);
		pageView.fitWidthProperty().bind(pagePane.widthProperty());
		pageView.boundsInLocalProperty().addListener((_, _, _) -> {

			// Stored overlays use proportional coordinates and must track
			// the rendered page whenever its dimensions change.
			layoutStoredRegionHighlights();

			// A pending focus request may now have enough real layout
			// information to position the ScrollPane.
			completePendingStoredRegionScroll();
		});
		pagePane.getChildren().add(pageView);
		pagePane.setCursor(Cursor.DEFAULT);
		fullWidthSelectionCheckBox.setSelected(true);
		fullWidthSelectionCheckBox.setTooltip(new Tooltip(
				"Extend each PDF selection across the full page width; changing this mode clears the pending selection."));
	}

	private void configureSelectionHandlers() {
		pageView.setOnMousePressed(this::handleSelectionPressed);
		pageView.setOnMouseDragged(this::handleSelectionDragged);
		pageView.setOnMouseReleased(this::handleSelectionReleased);
		pageView.setOnMouseClicked(this::handleSelectionClicked);
		fullWidthSelectionCheckBox.selectedProperty().addListener((_, _, _) -> {

			// Both the rectangle and its capture owner must forget bounds made under the
			// old mode.
			clearSelection();
			selectionModeChangedHandler.run();
		});
	}

	private void configureSelectionRectangle() {
		selectionRectangle.setFill(SELECTION_FILL);
		selectionRectangle.setStroke(SELECTION_COLOR);
		selectionRectangle.setStrokeWidth(SELECTION_STROKE_WIDTH);
		selectionRectangle.setVisible(false);
		selectionRectangle.setMouseTransparent(true);
		selectionAnchorMarker.setFill(SELECTION_COLOR);
		selectionAnchorMarker.setStroke(Color.WHITE);
		selectionAnchorMarker.setStrokeWidth(ANCHOR_STROKE_WIDTH);
		selectionAnchorMarker.setVisible(false);
		selectionAnchorMarker.setMouseTransparent(true);
		pagePane.getChildren().addAll(selectionRectangle, selectionAnchorMarker);
		selectionRectangle.toFront();
		selectionAnchorMarker.toFront();
	}

	private HBox createPageControls() {

		// Stable ids let workflow tests verify the empty PDF presentation without
		// depending on visible-text lookup or scene-graph ordering.
		pageLabel.setId("pdf-page-label");
		pageNumberField.setId("pdf-page-number");
		HBox pageControls = new HBox(PAGE_CONTROL_SPACING, previousButton, pageLabel, new Label("Go to:"),
				pageNumberField, nextButton, fullWidthSelectionCheckBox, viewerCompletionButton);
		pageControls.setAlignment(Pos.CENTER);
		return pageControls;
	}

	private ScrollPane createScrollPane() {
		ScrollPane scrollPane = new ScrollPane(pagePane);
		scrollPane.setId("pdf-page-scroll");

		// The PDF page is fitted to the available viewport width.
		// Keep the vertical scrollbar width reserved, even when the
		// page currently fits vertically. Otherwise, scrollbar
		// appearance can change the fitted page width and height,
		// repeatedly reversing the overflow decision.
		scrollPane.setVbarPolicy(ScrollPane.ScrollBarPolicy.ALWAYS);

		// Horizontal scrolling is unnecessary while the PDF page
		// is fitted to the viewport width. Prevent a horizontal
		// scrollbar from changing the vertical viewport height.
		scrollPane.setHbarPolicy(ScrollPane.ScrollBarPolicy.NEVER);
		scrollPane.setFitToWidth(true);
		scrollPane.setFitToHeight(false);
		scrollPane.setMinHeight(0);
		VBox.setVgrow(scrollPane, Priority.ALWAYS);
		return scrollPane;
	}

	private PdfSession displayedPdfSession() {
		if (displayedDocument == DocumentMode.ANSWER) {
			return answerPdfSession;
		}
		if (displayedDocument == DocumentMode.VIEWER) {
			return viewerPdfSession;
		}
		return examPdfSession;
	}

	private void goToEnteredPage() {
		PdfSession displayedSession = displayedPdfSession();
		if (displayedSession == null) {
			pageNumberField.clear();
			return;
		}
		int requestedPage;
		try {
			requestedPage = Integer.parseInt(pageNumberField.getText().strip());
		} catch (NumberFormatException e) {
			restorePageNumberField();
			return;
		}
		if (requestedPage < 1 || requestedPage > displayedSession.getPageCount()) {
			restorePageNumberField();
			return;
		}
		if (requestedPage == currentPageNumber) {
			restorePageNumberField();
			return;
		}
		if (!pageNavigationAllowed.getAsBoolean()) {
			restorePageNumberField();
			return;
		}
		currentPageNumber = requestedPage;
		showCurrentPage();
	}

	private void handleSelectionClicked(MouseEvent event) {
		if (event.getButton() != MouseButton.PRIMARY || event.getClickCount() != ANCHOR_CLICK_COUNT
				|| !selectionAvailable.test(displayedDocument)) {
			return;
		}
		if (!anchoredSelectionActive || anchoredSelectionDocument != displayedDocument
				|| anchoredSelectionPageNumber != currentPageNumber) {
			beginAnchoredSelection(event);
		} else {
			completeAnchoredSelection(event);
		}
		event.consume();
	}

	private void handleSelectionDragged(MouseEvent event) {
		if (!event.isPrimaryButtonDown() || !selectionAvailable.test(displayedDocument)) {
			return;
		}
		double pageWidth = pageView.getBoundsInLocal().getWidth();
		double pageHeight = pageView.getBoundsInLocal().getHeight();
		double currentY = clamp(event.getY(), 0, pageHeight);
		selectionRectangle.setY(Math.min(selectionStartY, currentY));
		selectionRectangle.setHeight(Math.abs(currentY - selectionStartY));
		updateHorizontalSelection(pageWidth, event.getX());
	}

	private void handleSelectionPressed(MouseEvent event) {
		if (event.getButton() != MouseButton.PRIMARY || !selectionAvailable.test(displayedDocument)) {
			return;
		}
		double pageWidth = pageView.getBoundsInLocal().getWidth();
		double pageHeight = pageView.getBoundsInLocal().getHeight();
		selectionStartY = clamp(event.getY(), 0, pageHeight);
		if (fullWidthSelectionCheckBox.isSelected()) {
			selectionStartX = 0;
			selectionRectangle.setWidth(pageWidth);
		} else {
			selectionStartX = clamp(event.getX(), 0, pageWidth);
			selectionRectangle.setWidth(0);
		}
		selectionRectangle.setX(selectionStartX);
		selectionRectangle.setY(selectionStartY);
		selectionRectangle.setHeight(0);
		selectionRectangle.setVisible(true);
	}

	private void handleSelectionReleased(MouseEvent event) {
		if (event.getButton() != MouseButton.PRIMARY || !selectionAvailable.test(displayedDocument)) {
			return;
		}
		if (selectionRectangle.getWidth() < MIN_SELECTION_SIZE || selectionRectangle.getHeight() < MIN_SELECTION_SIZE) {
			if (!anchoredSelectionActive) {

				// A click or undersized drag means the user has abandoned the visible
				// pending selection. Clear its visual state and tell the application to
				// discard the corresponding logical capture selection as well.
				clearSelection();
				selectionCancelledHandler.run();
			}
			return;
		}

		// A valid completed region replaces any anchored-selection state and is
		// published normally to the owning capture workflow.
		clearAnchoredSelectionState();
		publishSelection();
	}

	private void layoutStoredRegionHighlights() {
		double pageWidth = pageView.getBoundsInLocal().getWidth();
		double pageHeight = pageView.getBoundsInLocal().getHeight();
		if (pageWidth <= 0 || pageHeight <= 0) {
			return;
		}
		for (StoredRegionHighlight highlight : visibleStoredRegionHighlights) {
			RegionSelection region = highlight.region();
			Rectangle rectangle = highlight.rectangle();

			// Persisted coordinates are proportional to the source page and therefore
			// scale directly with the currently rendered ImageView dimensions.
			rectangle.setX(region.x() * pageWidth);
			rectangle.setY(region.y() * pageHeight);
			rectangle.setWidth(region.width() * pageWidth);
			rectangle.setHeight(region.height() * pageHeight);
		}
	}

	private void nextPage() {
		PdfSession displayedSession = displayedPdfSession();
		if (displayedSession == null || currentPageNumber >= displayedSession.getPageCount()) {
			return;
		}
		if (!pageNavigationAllowed.getAsBoolean()) {
			return;
		}
		currentPageNumber++;
		showCurrentPage();
	}

	private void previousPage() {
		if (currentPageNumber <= 1) {
			return;
		}
		if (!pageNavigationAllowed.getAsBoolean()) {
			return;
		}
		currentPageNumber--;
		showCurrentPage();
	}

	private void publishSelection() {
		double pageWidth = pageView.getBoundsInLocal().getWidth();
		double pageHeight = pageView.getBoundsInLocal().getHeight();
		selectionHandler.accept(new RegionSelection(displayedDocument, currentPageNumber,
				selectionRectangle.getX() / pageWidth, selectionRectangle.getY() / pageHeight,
				selectionRectangle.getWidth() / pageWidth, selectionRectangle.getHeight() / pageHeight));
	}

	private void rememberCurrentPageNumber() {
		if (displayedDocument == DocumentMode.EXAM) {
			examPageNumber = currentPageNumber;
		} else if (displayedDocument == DocumentMode.ANSWER) {
			answerPageNumber = currentPageNumber;
		}
	}

	private void renderStoredRegionHighlights() {

		// Rebuild visible overlays whenever the displayed page changes. Persisted
		// regions on other pages remain retained for later navigation.
		for (StoredRegionHighlight highlight : visibleStoredRegionHighlights) {
			pagePane.getChildren().remove(highlight.rectangle());
		}
		visibleStoredRegionHighlights.clear();
		for (RegionSelection region : storedRegionHighlights) {
			if (region.documentMode() != displayedDocument || region.pageNumber() != currentPageNumber) {
				continue;
			}
			Rectangle rectangle = new Rectangle();
			rectangle.getStyleClass().add("pdf-stored-region-highlight");
			rectangle.setFill(STORED_REGION_FILL);
			rectangle.setStroke(STORED_REGION_STROKE);
			rectangle.setStrokeWidth(STORED_REGION_STROKE_WIDTH);

			// Stored overlays are purely informational and must never intercept PDF
			// capture gestures.
			rectangle.setMouseTransparent(true);
			StoredRegionHighlight highlight = new StoredRegionHighlight(region, rectangle);
			visibleStoredRegionHighlights.add(highlight);
			pagePane.getChildren().add(rectangle);
		}
		layoutStoredRegionHighlights();

		// A live capture selection must remain visually above the stored grey boxes.
		selectionRectangle.toFront();
		selectionAnchorMarker.toFront();
	}

	private void restorePageNumberField() {
		pageNumberField.setText(Integer.toString(currentPageNumber));
		pageNumberField.selectAll();
	}

	private void showCurrentPage() {
		PdfSession displayedSession = displayedPdfSession();
		if (displayedSession == null) {
			return;
		}
		currentPageNumber = Math.max(1, Math.min(currentPageNumber, displayedSession.getPageCount()));
		if (anchoredSelectionActive && (anchoredSelectionDocument != displayedDocument
				|| anchoredSelectionPageNumber != currentPageNumber)) {
			clearSelection();
		}
		try {

			// Count the actual PDFBox invocation, not a navigation request.
			// This lets tests distinguish one render from two renders.
			pageRenderObserver.accept(displayedDocument, currentPageNumber);
			BufferedImage bufferedImage = displayedSession.renderPage(currentPageNumber, DISPLAY_DPI);
			applyPageImage(SwingFXUtils.toFXImage(bufferedImage, null), displayedSession);
		} catch (IOException e) {
			throw new RuntimeException("Unable to render PDF page", e);
		}
	}

	private void updateHorizontalSelection(double pageWidth, double eventX) {
		if (fullWidthSelectionCheckBox.isSelected()) {
			selectionRectangle.setX(0);
			selectionRectangle.setWidth(pageWidth);
			return;
		}
		double currentX = clamp(eventX, 0, pageWidth);
		selectionRectangle.setX(Math.min(selectionStartX, currentX));
		selectionRectangle.setWidth(Math.abs(currentX - selectionStartX));
	}

	/** Document role currently displayed by the shared PDF workspace. */
	public enum DocumentMode {

		/** Source examination document used for Question capture. */
		EXAM("Page"),
		/** Answer or marking-guide document used for Answer capture. */
		ANSWER("Answer page"),
		/** Read-only document opened for inspection. */
		VIEWER("Page");

		private final String pageLabel;

		DocumentMode(String pageLabel) {
			this.pageLabel = pageLabel;
		}

		String pageLabel() {
			return pageLabel;
		}
	}

	/**
	 * A rectangle in displayed-page coordinates, with a top-left origin.
	 * Coordinates are proportional to the rendered page, independent of DPI; page
	 * numbers are one-based. The document mode identifies the source workflow.
	 *
	 * @param documentMode the source document mode
	 * @param pageNumber   the one-based source page
	 * @param x            the proportional left edge
	 * @param y            the proportional top edge
	 * @param width        the proportional width
	 * @param height       the proportional height
	 */
	public record RegionSelection(DocumentMode documentMode, int pageNumber, double x, double y, double width,
			double height) {
	}

	private record LoadedExamPage(PdfSession session, Image image) {

		private LoadedExamPage {

			// A completed worker result must contain both ownership of its PDF session and
			// the rendered first page that will be published to JavaFX.
			Objects.requireNonNull(session, "session");
			Objects.requireNonNull(image, "image");
		}
	}

	private record StoredRegionHighlight(RegionSelection region, Rectangle rectangle) {
	}

	private record LoadedAnswerPage(PdfSession session, Image image, int pageNumber) {
	}
}
