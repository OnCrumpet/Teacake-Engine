package android.atl;

import android.graphics.Canvas;
import android.graphics.RenderNode;
import android.os.Looper;
import java.util.function.LongConsumer;

/** What GTK draws of a view (its widget, the widgets of its children) on any canvas. A view's own canvas is a GtkSnapshot,
 * which takes it as it is; the canvas of a bitmap or of an ImageReader draws with cairo and gets it as a render node. */
public final class GtkDrawing {
	private GtkDrawing() {}

	public static void draw(Canvas canvas, int width, int height, LongConsumer drawing) {
		if (canvas instanceof GskCanvas && !(canvas instanceof CairoCanvas)) {
			drawing.accept(((GskCanvas)canvas).snapshot);
			return;
		}
		if (!Looper.getMainLooper().isCurrentThread())
			return; // GTK draws on the main thread only
		RenderNode node = new RenderNode("GtkDrawing");
		node.setPosition(0, 0, width, height);
		node.setClipToBounds(false);
		drawing.accept(node.beginRecording(width, height).snapshot);
		node.endRecording();
		canvas.atl_drawRenderNode(node);
		node.discardDisplayList();
	}
}
