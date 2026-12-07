package au.edu.eq.questionbank.ui.curriculum;

import au.edu.eq.questionbank.model.CurriculumNode;
import javafx.beans.binding.Bindings;
import javafx.geometry.Bounds;
import javafx.geometry.Rectangle2D;
import javafx.scene.control.ComboBox;
import javafx.scene.control.ListCell;
import javafx.scene.control.ListView;
import javafx.scene.control.OverrunStyle;
import javafx.scene.control.skin.ComboBoxListViewSkin;
import javafx.scene.layout.Region;
import javafx.stage.PopupWindow;
import javafx.stage.Screen;

/** Sizes the popup before showing it, without resizing the enclosing window. */
final class DescriptorComboBoxSkin extends ComboBoxListViewSkin<CurriculumNode> {

	private final ComboBox<CurriculumNode> box;
	private final ListView<CurriculumNode> list;

	@SuppressWarnings("unchecked")
	DescriptorComboBoxSkin(ComboBox<CurriculumNode> box) {
		super(box);
		this.box = box;
		list = (ListView<CurriculumNode>) getPopupContent();
		list.setFixedCellSize(-1);
		box.setCellFactory(_ -> new WrappingDescriptorCell(list));

		// The closed ComboBox uses a separate display cell from
		// the cells belonging to the dropdown popup.
		ListCell<?> displayCell = (ListCell<?>) getDisplayNode();
		displayCell.setWrapText(true);
		displayCell.setTextOverrun(OverrunStyle.CLIP);
		displayCell.setMinWidth(0);

		// Calculate the required height from the actual available
		// display width, excluding the native dropdown arrow.
		box.prefHeightProperty().bind(Bindings.createDoubleBinding(() -> {
			double width = displayCell.getWidth() > 0 ? displayCell.getWidth() : Math.max(1, box.getPrefWidth() - 32);
			return Math.ceil(displayCell.prefHeight(width) + box.getInsets().getTop() + box.getInsets().getBottom());
		}, displayCell.widthProperty(), displayCell.textProperty(), displayCell.fontProperty(),
				displayCell.insetsProperty(), box.insetsProperty()));

		// Permit the control to grow and shrink vertically as its
		// selected description or available width changes.
		box.setMinHeight(Region.USE_PREF_SIZE);
		box.setMaxHeight(Region.USE_PREF_SIZE);
	}

	/**
	 * Displays a bounded, wrapping popup positioned within the visible screen
	 * containing the classification selector.
	 */
	@Override
	public void show() {
		Bounds bounds = box.localToScreen(box.getBoundsInLocal());
		Screen screen = bounds == null ? Screen.getPrimary()
				: Screen.getScreensForRectangle(bounds.getMinX(), bounds.getMinY(), bounds.getWidth(),
						bounds.getHeight()).stream().findFirst().orElse(Screen.getPrimary());
		Rectangle2D visualBounds = screen.getVisualBounds();
		double windowWidth = box.getScene() == null ? 600 : box.getScene().getWidth();

		// Constrain popup width independently of the length of its items
		// and the preferred width of the closed ComboBox.
		double width = Math.max(1, Math.min(600, Math.min(windowWidth - 24, visualBounds.getWidth() - 24)));
		list.setMinWidth(width);
		list.setPrefWidth(width);
		list.setMaxWidth(width);

		// Preserve native JavaFX popup creation and selection behaviour.
		super.show();

		// Correct horizontal positioning after JavaFX has sized
		// and displayed the popup.
		if (bounds != null) {
			positionPopupHorizontally(bounds, visualBounds);
		}
	}

	private void positionPopupHorizontally(Bounds controlBounds, Rectangle2D visualBounds) {
		if (list.getScene() == null || !(list.getScene().getWindow() instanceof PopupWindow popup)
				|| !popup.isShowing()) {
			return;
		}
		Bounds popupBounds = list.localToScreen(list.getBoundsInLocal());
		if (popupBounds == null) {
			return;
		}

		// Prefer left alignment with the selector. Move the popup
		// towards the screen interior when insufficient space remains.
		double minimumX = visualBounds.getMinX();
		double maximumX = Math.max(minimumX, visualBounds.getMaxX() - popupBounds.getWidth());
		double targetX = Math.clamp(controlBounds.getMinX(), minimumX, maximumX);

		// Adjust the existing anchor by the required screen-coordinate
		// displacement rather than assuming that the anchor and content
		// boundaries are identical.
		double displacement = targetX - popupBounds.getMinX();
		if (Math.abs(displacement) > 1) {
			popup.setAnchorX(popup.getAnchorX() + displacement);
		}
	}
}
