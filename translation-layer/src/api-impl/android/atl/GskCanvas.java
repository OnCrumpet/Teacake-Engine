package android.atl;

import android.atl.annotation.Export;
import android.graphics.*;
import android.view.DisplayListCanvas;
import android.view.RenderNode;
import java.util.Arrays;
import java.util.BitSet;
import java.util.Stack;

/**
 * GskCanvas:
 *   - implements Canvas for onscreen rendering inside GTKs snapshot function
 */
public class GskCanvas extends DisplayListCanvas {
	public long snapshot;
	private int[] push_history = null;
	private Stack<Matrix> state_stack = new Stack<>();
	/* the save levels that saveLayer() opened as an isolated GSK layer, and how many are open */
	private BitSet layer_levels = new BitSet();
	private int layers = 0;
	protected boolean compositing = false;
	/* whether drawBitmap() draws an alpha-only bitmap as the mask of itself */
	private boolean drawing_mask;
	/* the snapshot is drawn into a bitmap (android.graphics.Canvas): it starts transparent, like a layer */
	public boolean offscreen = false;
	public boolean partial = false; // a part of the surface that it was locked for (SurfaceView.lockRegion())
	/* AOSP RecordingCanvas: the size of what is recorded (the view or render node), set before drawing */
	public int width = 0;
	public int height = 0;
	/* nothing that is drawn outside of that size shows: the parent clips its children, or it is a surface */
	public boolean clipped = false;
	/* the clip of each save level in the coordinates of the view, null for the size above */
	private final java.util.ArrayList<RectF> clip_stack = new java.util.ArrayList<>();
	/* the current matrix and the clip seen through it; valid until one of the two changes */
	private final float[] matrix_values = new float[9];
	private final RectF local_clip = new RectF();
	private boolean local_valid;
	private static Boolean can_composite;

	/* GTK >= 4.22: Porter-Duff modes are drawn with GSK composite nodes */
	public static boolean canComposite() {
		if (can_composite == null)
			can_composite = native_canComposite();
		return can_composite;
	}

	private static Paint default_paint = new Paint();
	/* AOSP hwui draws a picture without a paint unfiltered: enlarged pixels stay squares */
	private static final Paint unfiltered_paint = new Paint();
	private static final Paint layer_coverage = new Paint();

	static {
		layer_coverage.setColor(Color.WHITE);
		unfiltered_paint.setAntiAlias(false);
		unfiltered_paint.setFilterBitmap(false);
	}

	@Export
	public GskCanvas(long snapshot) {
		this.snapshot = snapshot;
		state_stack.push(new Matrix());
		clip_stack.add(null);
		/* the unit of a GTK snapshot is a logical pixel, which ATL gives the device density */
		setDensity(android.util.DisplayMetrics.DENSITY_DEVICE);
	}

	/* ATL_SNAPSHOT_CHECK set: finishRecording() reports the first draw of each class that left saves or clips open.
	 * Once is enough: apps leave them open on every draw (e.g. Material CollapsingTextHelper.draw() returns between
	 * save() and restoreToCount() without text), and AOSP closes them silently */
	private static final boolean check_balance = System.getenv("ATL_SNAPSHOT_CHECK") != null;
	private static final java.util.Set<String> check_reported = java.util.Collections.synchronizedSet(new java.util.HashSet<>());

	/* AOSP RenderNode.endRecording(): SkiaRecordingCanvas::finishRecording() restores the canvas to save count 1,
	 * and hwui draws each display list in a save of its own, so what a view's draw left saved or clipped (also when
	 * an exception ended it) ends with its display list. Here the view draws into the GTK snapshot of its widget,
	 * which its parent and the window share: what it left open is closed when it has drawn. Otherwise the snapshot
	 * stays unbalanced and GTK keeps only the innermost node of the frame (gtk_snapshot_free_to_node(): "Too many
	 * gtk_snapshot_push() calls"), without the window's offset. Called when the view, drawable or render node
	 * that draws with this canvas has drawn. */
	@Export
	public void finishRecording(Object owner) {
		try {
			closeRecording(owner);
		} finally {
			state_stack.peek().reset();
			clip_stack.set(clip_stack.size() - 1, null);
			local_valid = false;
		}
	}

	private void closeRecording(Object owner) {
		int saves = getSaveCount() - 1;
		int clips = (push_history != null && push_history.length > 1) ? push_history[1] : 0;
		if (saves == 0 && clips == 0)
			return;
		if (check_balance) {
			String name = owner != null ? owner.getClass().getName() : "?";
			if (check_reported.add(name))
				android.util.Log.w("GskCanvas", "ATL_SNAPSHOT_CHECK: " + name + " left " + saves + " saves and " + clips + " clips of the base level open (reported once per class)");
		}
		while (getSaveCount() > 1)
			restore();
		if (clips > 0) {
			native_pop(snapshot, clips);
			push_history[1] = 0;
		}
	}

	@Override
	public int getWidth() {
		return width;
	}

	@Override
	public int getHeight() {
		return height;
	}

	@Override
	public int save() {
		native_save(snapshot);
		state_stack.push(new Matrix(state_stack.peek()));
		clip_stack.add(clip_stack.get(clip_stack.size() - 1));
		return getSaveCount() - 1;
	}

	@Override
	public void restore() {
		int save_count = getSaveCount();
		if (save_count <= 1)
			throw new IllegalStateException("No more saves to restore");
		if (push_history != null && push_history.length > save_count && push_history[save_count] > 0) {
			native_pop(snapshot, push_history[save_count]);
			push_history[save_count] = 0;
		}
		if (layer_levels.get(save_count)) {
			layer_levels.clear(save_count);
			layers--;
		}
		state_stack.pop();
		clip_stack.remove(clip_stack.size() - 1);
		local_valid = false;
		native_restore(snapshot);
	}

	/* counts native pushes that restore() of the current save level has to pop */
	private void countPushes(int pushes) {
		int save_count = getSaveCount();
		if (push_history == null)
			push_history = new int[save_count + 1];
		else if (push_history.length <= save_count)
			push_history = Arrays.copyOf(push_history, save_count + 1);
		push_history[save_count] += pushes;
	}

	/* AOSP saveLayer(): what is drawn until restore() is composed as a group, clipped to the bounds, with the
	 * paint's alpha, color filter and blend mode. Like the offscreen of AOSP, the group starts transparent (GSK
	 * isolation, GTK >= 4.22), so a Porter-Duff mode inside sees only the layer. The layer covers all of its
	 * bounds: with a mode such as DST_IN, which masks what was drawn before, what the layer leaves transparent
	 * removes that. */
	private int saveLayerOf(float left, float top, float right, float bottom, boolean clip, Paint paint) {
		int count = save();
		if (!drawsBlendMode())
			noteBlend(paint);
		if (clip)
			clipRect(left, top, right, bottom);
		int op = layers > 0 || offscreen ? compositeOp(paint) : -1;
		if (op >= 0 && native_pushComposite(snapshot, op)) {
			composited = true;
		composites++;
			compositing = true;
			try {
				if (clip)
					drawRect(left, top, right, bottom, layer_coverage);
				else
					drawPaint(layer_coverage);
			} finally {
				compositing = false;
			}
			native_pop(snapshot, 1);
			countPushes(1);
			setLayerMode(null);
		} else {
			setLayerMode(paint != null ? paint.getBlendMode() : null);
		}
		if (paint != null && paint.getColorFilter() != null && native_pushColorFilter(snapshot, paint.paint)) {
			countPushes(1);
			setLayerMode(null);
		}
		int alpha = paint != null ? paint.getAlpha() : 255;
		if (alpha != 255) {
			native_pushOpacity(snapshot, alpha / 255f);
			countPushes(1);
			setLayerMode(null);
		}
		if (native_pushIsolation(snapshot)) {
			countPushes(1);
			layer_levels.set(getSaveCount());
			layers++;
		}
		return count;
	}

	/* the mode with which the next group that is pushed is composed, for canvases that can (drawsBlendMode()) */
	protected void setLayerMode(BlendMode mode) {
	}

	protected interface Drawing {
		void draw(Paint paint);
	}

	/* the composite operation of the paint's mode for native_pushComposite(), -1 if the mode is drawn without one:
	 * here the GskPorterDuff of a Porter-Duff mode, -1 for SRC_OVER, no mode or a separable blend mode */
	protected int compositeOp(Paint paint) {
		BlendMode mode = paint != null ? paint.getBlendMode() : null;
		if (mode == null)
			return -1;
		switch (mode) {
			case SRC: return 0;
			case DST: return 1;
			case DST_OVER: return 3;
			case SRC_IN: return 4;
			case DST_IN: return 5;
			case SRC_OUT: return 6;
			case DST_OUT: return 7;
			case SRC_ATOP: return 8;
			case DST_ATOP: return 9;
			case XOR: return 10;
			case CLEAR: return 11;
			default: return -1;
		}
	}

	/* set when a Porter-Duff mode was left out for want of a layer, see View.drawWithLayer() */
	public boolean blend_without_layer;

	/* set when a mode that makes holes (CLEAR, XOR, SRC_OUT, DST_OUT) was left out for want of a layer. On Android it
	 * cuts into the window, and what comes next fills the hole from below (the hand of Material's clock for picking a
	 * time), so it needs a layer even where the view has none. */
	public boolean hole_without_layer;
	/* the number of drawings that were combined with the layer */
	public int composites;

	private static boolean makesHoles(int op) {
		return op == 6 || op == 7 || op == 10 || op == 11;
	}

	/* set when a mode that GSK has no operation on the drawing so far for (MULTIPLY, SCREEN, ADD, ...) was left out,
	 * see View.drawBlended() */
	public boolean blend_left_out;

	private void noteBlend(Paint paint) {
		BlendMode mode = paint != null ? paint.getBlendMode() : null;
		if (mode != null && mode != BlendMode.SRC_OVER && compositeOp(paint) < 0)
			blend_left_out = true;
	}

	/* what is recorded becomes a layer of its own (RenderNode.setUseCompositingLayer(), alpha). The one who records
	 * isolates it, and only if a Porter-Duff mode was used in it: composited */
	public boolean composited;

	/* what is recorded is the contents of a RenderNode alone */
	public boolean records_node;

	public void recordLayer() {
		layers++;
	}

	/* AOSP Paint.setXfermode(): the Porter-Duff mode combines the drawing with what the layer holds, and like
	 * Skia only where the drawing covers (for a bitmap its destination rectangle). GSK composite node: mask =
	 * the coverage, drawn opaque, child = the drawing. Only inside saveLayer() or a bitmap; elsewhere the GSK
	 * background is the whole window, not the surface of the view, and the drawing stays SRC_OVER as before.
	 * The separable blend modes (MULTIPLY, SCREEN, ...) are drawn SRC_OVER with other colors, see BlendStandIn. */
	protected boolean drawComposited(Paint paint, Drawing coverage, Drawing drawing) {
		int op;
		if (!compositing && !drawsBlendMode())
			noteBlend(paint);
		if (!compositing && layers == 0 && !offscreen && compositeOp(paint) >= 0) {
			blend_without_layer = true;
			if (makesHoles(compositeOp(paint))) {
				hole_without_layer = true;
				if (records_node)
					recordLayer(); // all that the node holds so far is the layer
			}
		}
		if (compositing || (layers == 0 && !offscreen) || (op = compositeOp(paint)) < 0 || !native_pushComposite(snapshot, op)) {
			Paint stand_in = compositing || drawsBlendMode() ? null : BlendStandIn.of(paint);
			if (stand_in != null) {
				drawing.draw(stand_in);
				return true;
			}
			return drawBlurred(paint, coverage);
		}
		composited = true;
		composites++;
		Paint coverage_paint = new Paint(paint);
		coverage_paint.setShader(null);
		coverage_paint.setColorFilter(null);
		coverage_paint.setXfermode(null);
		coverage_paint.setColor(Color.WHITE);
		compositing = true;
		try {
			coverage.draw(coverage_paint);
			native_pop(snapshot, 1);
			drawing.draw(paint);
			native_pop(snapshot, 1);
		} finally {
			compositing = false;
		}
		return true;
	}

	/* AOSP Paint.setMaskFilter(BlurMaskFilter): the coverage of the drawing is blurred, then filled with the paint's
	 * color or shader; SOLID keeps the drawing itself on it, INNER only what is within the drawing, OUTER only what is
	 * outside of it */
	private boolean drawBlurred(Paint paint, Drawing coverage) {
		if (paint == null || !(paint.getMaskFilter() instanceof BlurMaskFilter) || ((BlurMaskFilter)paint.getMaskFilter()).sigma <= 0)
			return false;
		BlurMaskFilter filter = (BlurMaskFilter)paint.getMaskFilter();
		Paint coverage_paint = coverageOf(paint);
		Paint fill = new Paint(paint);
		fill.setMaskFilter(null);
		fill.setXfermode(null);
		fill.setStyle(Paint.Style.FILL);
		fill.clearShadowLayer();
		boolean cut = filter.blur == BlurMaskFilter.Blur.INNER || filter.blur == BlurMaskFilter.Blur.OUTER;
		if (cut) {
			native_pushMask(snapshot, filter.blur == BlurMaskFilter.Blur.OUTER);
			coverage.draw(coverage_paint);
			native_pop(snapshot, 1);
		}
		native_pushMask(snapshot, false);
		native_pushBlur(snapshot, filter.sigma);
		coverage.draw(coverage_paint);
		native_pop(snapshot, 1);
		if (filter.blur == BlurMaskFilter.Blur.SOLID)
			coverage.draw(coverage_paint);
		native_pop(snapshot, 1);
		drawRect(-100000, -100000, 100000, 100000, fill);
		native_pop(snapshot, cut ? 2 : 1);
		return true;
	}

	/* the paint that draws the shape alone, opaque */
	private static Paint coverageOf(Paint paint) {
		Paint coverage_paint = new Paint(paint);
		coverage_paint.setShader(null);
		coverage_paint.setColorFilter(null);
		coverage_paint.setXfermode(null);
		coverage_paint.setMaskFilter(null);
		coverage_paint.clearShadowLayer();
		coverage_paint.setColor(Color.WHITE);
		return coverage_paint;
	}

	@Override
	public int saveLayer(RectF bounds, Paint paint, int flags) {
		return bounds != null ? saveLayerOf(bounds.left, bounds.top, bounds.right, bounds.bottom, true, paint) : saveLayerOf(0, 0, 0, 0, false, paint);
	}

	@Override
	public int saveLayer(RectF bounds, Paint paint) {
		return saveLayer(bounds, paint, ALL_SAVE_FLAG);
	}

	@Override
	public int saveLayer(float left, float top, float right, float bottom, Paint paint) {
		return saveLayerOf(left, top, right, bottom, true, paint);
	}

	@Override
	public int getSaveCount() {
		return state_stack.size();
	}

	@Override
	public void translate(float dx, float dy) {
		/* Nothing can be seen at a place that is no number. Cairo would draw nothing of the window after it either. */
		if (!Float.isFinite(dx) || !Float.isFinite(dy))
			clipRect(0, 0, 0, 0);
		else
			native_translate(snapshot, dx, dy);
		state_stack.peek().preTranslate(dx, dy);
		local_valid = false;
	}

	@Override
	public void rotate(float degrees) {
		native_rotate(snapshot, degrees);
		state_stack.peek().preRotate(degrees);
		local_valid = false;
	}

	@Override
	public void scale(float sx, float sy) {
		/* A scale of zero (or NaN) leaves nothing of what is drawn. GSK's renderers cannot draw below such a matrix. */
		if (!(sx != 0 && sy != 0)) {
			clipRect(0, 0, 0, 0);
		} else {
			native_scale(snapshot, sx, sy);
		}
		state_stack.peek().preScale(sx, sy);
		local_valid = false;
	}

	@Override
	public void concat(Matrix matrix) {
		if (matrix != null) {
			float[] m = new float[9];
			matrix.getValues(m);
			float det = m[0] * (m[4] * m[8] - m[5] * m[7]) - m[1] * (m[3] * m[8] - m[5] * m[6]) + m[2] * (m[3] * m[7] - m[4] * m[6]);
			if (det == 0 || !Float.isFinite(det) || !Float.isFinite(m[2]) || !Float.isFinite(m[5])) // as in scale()
				clipRect(0, 0, 0, 0);
			else
				native_concat(snapshot, matrix.native_instance);
			state_stack.peek().preConcat(matrix);
			local_valid = false;
		}
	}

	@Override
	public void getMatrix(Matrix matrix) {
		matrix.set(state_stack.peek());
	}

	@Override
	public boolean clipRect(float left, float top, float right, float bottom) {
		native_clipRect(snapshot, left, top, right, bottom);
		int save_count = getSaveCount();
		if (push_history == null)
			push_history = new int[save_count + 1];
		else if (push_history.length <= save_count)
			push_history = Arrays.copyOf(push_history, save_count + 1);
		push_history[save_count]++;
		return narrowClip(new RectF(left, top, right, bottom));
	}

	private static final float MAX_MASK_EXTENT = 16000;

	@Override
	public boolean clipPath(Path path) {
		RectF bounds = new RectF();
		path.computeBounds(bounds, true);
		/* GTK redraws too little below a mask of more than 32767 pixels: what was drawn before stays (GTK 4.24). Such a
		 * path, as clipOutRect() makes it, is cut to the area that can be seen */
		RectF area = null;
		if (Math.max(Math.max(-bounds.left, bounds.right), Math.max(-bounds.top, bounds.bottom)) > MAX_MASK_EXTENT) {
			updateLocal();
			area = new RectF(local_clip);
			if (!clipped)
				area.inset(-4096, -4096);
			if (!area.intersect(-MAX_MASK_EXTENT, -MAX_MASK_EXTENT, MAX_MASK_EXTENT, MAX_MASK_EXTENT) && !local_clip.isEmpty())
				area.set(local_clip); // scrolled far away
		}
		if (area != null)
			native_clipPath(snapshot, path.getGskPath(), path.getFillType().fill_rule, path.isInverseFillType(), true, area.left, area.top, area.right, area.bottom);
		else
			native_clipPath(snapshot, path.getGskPath(), path.getFillType().fill_rule, path.isInverseFillType(), false, 0, 0, 0, 0);
		int save_count = getSaveCount();
		if (push_history == null)
			push_history = new int[save_count + 1];
		else if (push_history.length <= save_count)
			push_history = Arrays.copyOf(push_history, save_count + 1);
		push_history[save_count]++;
		return path.isInverseFillType() || narrowClip(bounds);
	}

	/* keeps the bounds of what the clip leaves; false if that is nothing */
	private boolean narrowClip(RectF rect) {
		int top = clip_stack.size() - 1;
		RectF clip = clip_stack.get(top);
		if (clip == null && width > 0 && height > 0)
			clip = new RectF(0, 0, width, height);
		boolean empty = !(rect.right > rect.left && rect.bottom > rect.top);
		if (!empty) {
			state_stack.peek().mapRect(rect);
			empty = clip != null && !rect.intersect(clip);
		}
		if (empty)
			rect.set(0, 0, 0, 0);
		clip_stack.set(top, rect);
		local_valid = false;
		return !empty;
	}

	/* fills matrix_values and local_clip; without a known size the clip has no bounds */
	private void updateLocal() {
		if (local_valid)
			return;
		Matrix matrix = state_stack.peek();
		matrix.getValues(matrix_values);
		RectF clip = clip_stack.get(clip_stack.size() - 1);
		if (clip != null)
			local_clip.set(clip);
		else if (width > 0 && height > 0)
			local_clip.set(0, 0, width, height);
		else
			local_clip.set(-1e9f, -1e9f, 1e9f, 1e9f);
		if (!local_clip.isEmpty()) {
			Matrix inverse = new Matrix();
			if (matrix_values[6] != 0 || matrix_values[7] != 0) // perspective
				local_clip.set(-1e9f, -1e9f, 1e9f, 1e9f);
			else if (matrix.invert(inverse))
				inverse.mapRect(local_clip);
			else
				local_clip.setEmpty();
		}
		local_valid = true;
	}

	/* AOSP SkiaCanvas::getClipBounds() */
	@Override
	public boolean getClipBounds(Rect outRect) {
		if (clip_stack.get(clip_stack.size() - 1) == null && (width <= 0 || height <= 0))
			return super.getClipBounds(outRect);
		updateLocal();
		if (outRect != null)
			outRect.set(Math.round(local_clip.left), Math.round(local_clip.top), Math.round(local_clip.right), Math.round(local_clip.bottom));
		return !local_clip.isEmpty();
	}

	/* AOSP SkCanvas::quickReject(): surely nothing of the area is inside of the clip */
	@Override
	public boolean quickReject(float left, float top, float right, float bottom) {
		updateLocal();
		return !(left < local_clip.right && right > local_clip.left && top < local_clip.bottom && bottom > local_clip.top);
	}

	@Override
	public boolean quickReject(float left, float top, float right, float bottom, EdgeType type) {
		return quickReject(left, top, right, bottom);
	}

	@Override
	public boolean quickReject(RectF rect) {
		return quickReject(rect.left, rect.top, rect.right, rect.bottom);
	}

	@Override
	public boolean quickReject(RectF rect, EdgeType type) {
		return quickReject(rect);
	}

	@Override
	public boolean quickReject(Path path) {
		if (path.isInverseFillType())
			return false;
		RectF bounds = new RectF();
		path.computeBounds(bounds, true);
		return quickReject(bounds);
	}

	@Override
	public boolean quickReject(Path path, EdgeType type) {
		return quickReject(path);
	}

	/* whether a drawing that covers just this area can be left out. A game may draw its whole map and leave it to
	 * the canvas to find the tiles in the window (Andropolis: 12000 for each picture) */
	private boolean unseen(float left, float top, float right, float bottom, Paint paint) {
		if (!clipped || (paint != null && (paint.getMaskFilter() != null || paint.atl_hasShadowLayer())))
			return false;
		return quickReject(left - 1, top - 1, right + 1, bottom + 1);
	}

	@Override
	public void drawBitmap(Bitmap bitmap, Rect src, Rect dst, Paint paint) {
		drawBitmap(bitmap, src, dst.left, dst.top, dst.right, dst.bottom, paint);
	}

	@Override
	public void drawBitmap(Bitmap bitmap, Rect src, RectF dst, Paint paint) {
		drawBitmap(bitmap, src, dst.left, dst.top, dst.right, dst.bottom, paint);
	}

	/* Skia without antialiasing fills the pixels whose centers are inside, so tiles that share an edge leave no line
	 * between them wherever that edge falls: v, moved to the nearest edge of a pixel.
	 * Unfiltered pictures are laid out in squares as well and get the same with antialiasing */
	private static float snap(float v, float scale, float translate) {
		return (Math.round(v * scale + translate) - translate) / scale;
	}

	@Override
	protected void drawBitmap(Bitmap bitmap, Rect src, float dst_left, float dst_top, float dst_right, float dst_bottom, Paint paint) {
		/* AOSP BaseCanvas.throwIfCannotDraw() (its recycled check is left out: ATL's own code may still draw
		 * bitmaps it has recycled internally) */
		if (!bitmap.isPremultiplied() && bitmap.getConfig() == Bitmap.Config.ARGB_8888 && bitmap.hasAlpha())
			throw new RuntimeException("Canvas: trying to use a non-premultiplied bitmap " + bitmap);
		if (unseen(dst_left, dst_top, dst_right, dst_bottom, paint))
			return;
		if (paint == null)
			paint = unfiltered_paint;
		drawBitmapWithPaint(bitmap, src, dst_left, dst_top, dst_right, dst_bottom, paint);
	}

	private void drawBitmapWithPaint(Bitmap bitmap, Rect src, float dst_left, float dst_top, float dst_right, float dst_bottom, Paint paint) {
		final float left, top, right, bottom;
		updateLocal();
		if ((!paint.isAntiAlias() || !paint.isFilterBitmap()) && matrix_values[1] == 0 && matrix_values[3] == 0 && matrix_values[0] != 0 && matrix_values[4] != 0
		    && matrix_values[6] == 0 && matrix_values[7] == 0) {
			left = snap(dst_left, matrix_values[0], matrix_values[2]);
			top = snap(dst_top, matrix_values[4], matrix_values[5]);
			right = snap(dst_right, matrix_values[0], matrix_values[2]);
			bottom = snap(dst_bottom, matrix_values[4], matrix_values[5]);
		} else {
			left = dst_left;
			top = dst_top;
			right = dst_right;
			bottom = dst_bottom;
		}
		if (!(right > left && bottom > top))
			return;
		if (!compositing && !drawsBlendMode() && bitmap.getConfig() != Bitmap.Config.ALPHA_8) {
			Bitmap stand_in = BlendStandIn.of(bitmap, paint);
			if (stand_in != null) {
				noteBlend(paint);
				Paint over = new Paint(paint);
				over.setXfermode(null);
				drawBitmap(stand_in, src, left, top, right, bottom, over);
				return;
			}
		}
		/* Skia draws an alpha-only bitmap as a mask, any other one as its rectangle with the bitmap as shader */
		if (drawComposited(paint, p -> {
			if (bitmap.getConfig() == Bitmap.Config.ALPHA_8)
				drawBitmap(bitmap, src, left, top, right, bottom, p);
			else
				native_drawRect(snapshot, left, top, right, bottom, p.paint);
		}, p -> drawBitmap(bitmap, src, left, top, right, bottom, p)))
			return;
		/* an alpha-only bitmap is a mask for the paint's color or shader (the native cairo drawing does the color itself) */
		if (bitmap.getConfig() == Bitmap.Config.ALPHA_8 && !drawing_mask && (draws(paint.getShader()) || !drawsBlendMode())) {
			Paint fill = new Paint(paint);
			fill.setStyle(Paint.Style.FILL);
			fill.setXfermode(null);
			fill.clearShadowLayer();
			native_pushMask(snapshot, false);
			drawing_mask = true;
			try {
				drawBitmap(bitmap, src, left, top, right, bottom, coverageOf(paint));
			} finally {
				drawing_mask = false;
			}
			native_pop(snapshot, 1);
			if (!fillWithShader(left, top, right, bottom, fill))
				native_drawRect(snapshot, left, top, right, bottom, fill.paint);
			native_pop(snapshot, 1);
			return;
		}
		/* under the bitmap's lock: another thread may change its pixels meanwhile (see Bitmap) */
		synchronized (bitmap) {
			if (WANTS_BITMAP_SCALE && !(this instanceof CairoCanvas)) {
				native_set_bitmap_scale((float)Math.hypot(matrix_values[0], matrix_values[3]), (float)Math.hypot(matrix_values[1], matrix_values[4]));
			}
			/* a picture without FILTER_BITMAP_FLAG is enlarged to squares; made smaller, it is filtered all the same */
			if (!paint.isFilterBitmap() && !(this instanceof CairoCanvas)) {
				int src_width = src == null ? bitmap.getWidth() : src.width(), src_height = src == null ? bitmap.getHeight() : src.height();
				if (Math.hypot(matrix_values[0], matrix_values[3]) * (right - left) >= src_width && Math.hypot(matrix_values[1], matrix_values[4]) * (bottom - top) >= src_height)
					native_set_bitmap_nearest();
			}
			if (src == null)
				native_drawBitmap(snapshot, imageOf(bitmap), left, top, right - left, bottom - top, paint.paint);
			else
				native_drawBitmap(snapshot, imageOf(bitmap), left, top, right - left, bottom - top, src.left, src.top, src.width(), src.height(), paint.paint);
		}
	}

	/**
	 * Fills the given area with the paint's shader. Returns false if the paint
	 * has no shader or the shader is not supported.
	 */
	private boolean fillWithShader(float left, float top, float right, float bottom, Paint paint) {
		if (paint == null || paint.getStyle() != Paint.Style.FILL || !draws(paint.getShader()))
			return false;
		Shader shader = paint.getShader();
		/* AOSP Shader.setLocalMatrix(): the shader is defined in the coordinates the local matrix maps to the
		 * canvas; the area is mapped back into them. A local matrix that cannot be inverted draws nothing */
		Matrix local = new Matrix();
		RectF area = new RectF(left, top, right, bottom);
		int count = save();
		if (shader.getLocalMatrix(local)) {
			Matrix inverse = new Matrix();
			if (!local.invert(inverse)) {
				restoreToCount(count);
				return true;
			}
			clipRect(left, top, right, bottom);
			inverse.mapRect(area);
			concat(local);
		} else if (shader instanceof BitmapShader) {
			clipRect(left, top, right, bottom);
		}
		if (shader instanceof BitmapShader) {
			/* outside the bitmap each axis follows its TileMode */
			BitmapShader bitmap = (BitmapShader)shader;
			synchronized (bitmap.bitmap) {
				native_fillBitmapShader(snapshot, imageOf(bitmap.bitmap), area.left, area.top, area.right, area.bottom,
				                        tileModeInt(bitmap.tileX), tileModeInt(bitmap.tileY), paint.paint);
			}
		} else if (shader instanceof LinearGradient) {
			LinearGradient gradient = (LinearGradient)shader;
			native_drawLinearGradient(snapshot, area.left, area.top, area.right, area.bottom, gradient.x0, gradient.y0, gradient.x1, gradient.y1,
			                          gradient.colors, gradient.positions, tileModeInt(gradient.tileMode), paint.paint);
		} else if (shader instanceof RadialGradient) {
			RadialGradient gradient = (RadialGradient)shader;
			native_drawRadialGradient(snapshot, area.left, area.top, area.right, area.bottom, gradient.startX, gradient.startY, gradient.startRadius,
			                          gradient.endX, gradient.endY, gradient.endRadius, gradient.colors, gradient.positions,
			                          tileModeInt(gradient.tileMode), paint.paint);
		} else if (shader instanceof SweepGradient) {
			SweepGradient gradient = (SweepGradient)shader;
			native_drawSweepGradient(snapshot, area.left, area.top, area.right, area.bottom, gradient.mCx, gradient.mCy,
			                         gradient.mColors, gradient.mPositions, paint.paint);
		} else if (shader instanceof RuntimeShader) {
			fillWithRuntimeShader(area, (RuntimeShader)shader, paint);
		} else {
			fillWithComposeShader(area, (ComposeShader)shader, paint);
		}
		restoreToCount(count);
		return true;
	}

	/* the shaders fillWithShader() draws; a paint with another one draws its color */
	private static boolean draws(Shader shader) {
		if (shader instanceof ComposeShader)
			return draws(((ComposeShader)shader).shaderA) && draws(((ComposeShader)shader).shaderB);
		return shader instanceof BitmapShader || shader instanceof LinearGradient || shader instanceof RadialGradient || shader instanceof SweepGradient
		    || shader instanceof RuntimeShader;
	}

	/* the shader's picture, as large as the part of the area that can be seen and as sharp as the canvas */
	private void fillWithRuntimeShader(RectF area, RuntimeShader shader, Paint paint) {
		updateLocal();
		if (!area.intersect(local_clip))
			return;
		float scale_x = (float)Math.hypot(matrix_values[0], matrix_values[3]), scale_y = (float)Math.hypot(matrix_values[1], matrix_values[4]);
		scale_x = Math.min(scale_x > 0 ? scale_x : 1, SHADER_PICTURE_SIZE / area.width());
		scale_y = Math.min(scale_y > 0 ? scale_y : 1, SHADER_PICTURE_SIZE / area.height());
		int width = Math.max(1, (int)Math.ceil(area.width() * scale_x - 0.01f)), height = Math.max(1, (int)Math.ceil(area.height() * scale_y - 0.01f));
		Bitmap picture = shader.render(area.left, area.top, scale_x, scale_y, width, height);
		if (picture == null) {
			Paint color = new Paint(paint);
			color.setShader(null);
			drawRect(area, color);
			return;
		}
		int count = save();
		translate(area.left, area.top);
		scale(1 / scale_x, 1 / scale_y);
		synchronized (picture) {
			native_fillBitmapShader(snapshot, imageOf(picture), 0, 0, area.width() * scale_x, area.height() * scale_y, 0, 0, paint.paint);
		}
		restoreToCount(count);
	}

	/* the picture of the mesh, as large as the part of it that can be seen and as sharp as the canvas */
	@Override
	public void drawMesh(Mesh mesh, BlendMode blendMode, Paint paint) {
		RectF area = mesh.atl_bounds();
		updateLocal();
		if (!area.intersect(local_clip) || area.isEmpty())
			return;
		float scale_x = (float)Math.hypot(matrix_values[0], matrix_values[3]), scale_y = (float)Math.hypot(matrix_values[1], matrix_values[4]);
		scale_x = Math.min(scale_x > 0 ? scale_x : 1, SHADER_PICTURE_SIZE / area.width());
		scale_y = Math.min(scale_y > 0 ? scale_y : 1, SHADER_PICTURE_SIZE / area.height());
		/* on whole pixels of a canvas that is only moved and scaled, so that the picture is not drawn blurred */
		float left = (float)Math.floor(area.left * scale_x + matrix_values[2]) - matrix_values[2], top = (float)Math.floor(area.top * scale_y + matrix_values[5]) - matrix_values[5];
		int width = (int)Math.ceil(area.right * scale_x - left), height = (int)Math.ceil(area.bottom * scale_y - top);
		Bitmap picture = mesh.atl_render(left / scale_x, top / scale_y, scale_x, scale_y, width, height, blendMode, paint);
		if (picture == null)
			return;
		Paint layer = new Paint(paint);
		layer.setShader(null);
		layer.setAlpha(255);
		layer.setStyle(Paint.Style.FILL);
		drawBitmap(picture, null, new RectF(left / scale_x, top / scale_y, (left + width) / scale_x, (top + height) / scale_y), layer);
	}

	private static final float SHADER_PICTURE_SIZE = 4096;

	/* the first shader, and the second on it with the mode, in a layer with the paint's alpha and color filter */
	private void fillWithComposeShader(RectF area, ComposeShader shader, Paint paint) {
		boolean was_compositing = compositing;
		compositing = false;
		Paint layer = new Paint();
		layer.setAlpha(paint.getAlpha());
		layer.setColorFilter(paint.getColorFilter());
		int count = saveLayer(area, layer);
		Paint a = new Paint();
		a.setShader(shader.shaderA);
		Paint b = new Paint();
		b.setShader(shader.shaderB);
		shader.applyMode(b);
		BlendMode mode = b.getBlendMode();
		if (!drawsBlendMode() && mode != null && native_pushBlend(snapshot, mode.ordinal())) {
			b.setXfermode(null);
			drawRect(area, a);
			native_pop(snapshot, 1);
			drawRect(area, b);
			native_pop(snapshot, 1);
		} else {
			drawRect(area, a);
			drawRect(area, b);
		}
		restoreToCount(count);
		compositing = was_compositing;
	}

	/* An outline, a line or a text with a shader: the drawing itself, opaque, is the mask for its bounds filled with
	 * the shader. False if the paint has no shader that is drawn. */
	private boolean drawShaded(Paint paint, RectF bounds, Drawing drawing) {
		if (paint == null || !draws(paint.getShader()))
			return false;
		Paint coverage_paint = coverageOf(paint);
		Paint fill = new Paint(paint);
		fill.setStyle(Paint.Style.FILL);
		fill.setXfermode(null);
		native_pushMask(snapshot, false);
		drawing.draw(coverage_paint);
		native_pop(snapshot, 1);
		fillWithShader(bounds.left, bounds.top, bounds.right, bounds.bottom, fill);
		native_pop(snapshot, 1);
		return true;
	}

	/* the bounds of the points (x, y, x, y, ...) with an outline of the paint, or with glyphs at them */
	private static RectF boundsOf(float[] points, int offset, int count, Paint paint, float margin) {
		RectF bounds = new RectF(points[offset], points[offset + 1], points[offset], points[offset + 1]);
		for (int i = offset + 2; i + 1 < offset + count; i += 2)
			bounds.union(points[i], points[i + 1]);
		bounds.inset(-margin, -margin);
		return bounds;
	}

	/* how far an outline can reach out of the path */
	private static float outlineMargin(Paint paint) {
		float half = Math.max(paint.getStrokeWidth(), 1) / 2;
		return paint.getStrokeJoin() == Paint.Join.MITER ? half * Math.max(paint.getStrokeMiter(), 1.5f) : half * 1.5f;
	}

	/* the image the native drawing draws a bitmap from: here its GdkTexture */
	protected long imageOf(Bitmap bitmap) {
		return bitmap.getTexture();
	}

	/* whether the native drawing applies the paint's blend mode itself (else a mode that is not composited is
	 * left out of drawRect()) */
	protected boolean drawsBlendMode() {
		return false;
	}

	/* AOSP Shader.TileMode.nativeInt */
	public static int tileModeInt(Shader.TileMode mode) {
		switch (mode) {
			case REPEAT:
				return 1;
			case MIRROR:
				return 2;
			case DECAL:
				return 3;
			default:
				return 0;
		}
	}

	@Override
	public void drawPath(Path path, Paint paint) {
		if (path != null && drawComposited(paint, p -> drawPath(path, p), p -> drawPath(path, p)))
			return;
		if (path != null && paint != null && paint.getShader() != null) {
			RectF bounds = new RectF();
			path.computeBounds(bounds, true);
			/* an inverse fill covers everything outside the path (same extent as Canvas.drawPaint()) */
			if (path.isInverseFillType())
				bounds.set(-100000, -100000, 100000, 100000);
			save();
			clipPath(path);
			boolean drawn = fillWithShader(bounds.left, bounds.top, bounds.right, bounds.bottom, paint);
			restore();
			if (drawn)
				return;
			bounds.inset(-outlineMargin(paint), -outlineMargin(paint));
			if (drawShaded(paint, bounds, p -> drawPath(path, p)))
				return;
		}
		if (path != null)
			native_drawPath(snapshot, path.getGskPath(), path.getFillType().fill_rule, path.isInverseFillType(), paint != null ? paint.paint : default_paint.paint);
	}

	@Override
	public void drawRect(float left, float top, float right, float bottom, Paint paint) {
		if (paint != null && paint.getStyle() == Paint.Style.FILL && unseen(Math.min(left, right), Math.min(top, bottom), Math.max(left, right), Math.max(top, bottom), paint))
			return;
		if (drawComposited(paint, p -> drawRect(left, top, right, bottom, p), p -> drawRect(left, top, right, bottom, p)))
			return;
		/* without a layer (or GTK < 4.22) a Porter-Duff mode is left out, see drawComposited() */
		if (!compositing && !drawsBlendMode() && paint != null && paint.getXfermode() != null && paint.getBlendMode() != BlendMode.SRC_OVER)
			return;
		if (fillWithShader(left, top, right, bottom, paint))
			return;
		if (paint != null && paint.getStyle() != Paint.Style.FILL) {
			if (paint.getStrokeJoin() == Paint.Join.MITER && paint.getStrokeMiter() >= 1.5f && paint.getPathEffect() == null
			    && paint.getShader() == null && left < right && top < bottom) {
				native_strokeRect(snapshot, left, top, right, bottom, paint.paint);
				return;
			}
			Path path = new Path();
			path.addRect(left, top, right, bottom, Path.Direction.CW);
			drawPath(path, paint);
			return;
		}
		native_drawRect(snapshot, left, top, right, bottom, paint != null ? paint.paint : default_paint.paint);
	}

	@Override
	public void drawText(String text, float x, float y, Paint paint) {
		if (text == null) {
			new Exception("drawText: text is null; stack trace:").printStackTrace();
			return;
		}
		if (drawComposited(paint, p -> drawText(text, x, y, p), p -> drawText(text, x, y, p)))
			return;
		if (paint != null && paint.getShader() != null) {
			float margin = paint.getTextSize() * 2, width = paint.measureText(text);
			if (drawShaded(paint, new RectF(x - width - margin, y - margin, x + width + margin, y + margin), p -> drawText(text, x, y, p)))
				return;
		}
		native_drawText(snapshot, text, x, y, paint != null ? paint.paint : default_paint.paint);
	}

	@Override
	public void drawGlyphs(int[] glyphIds, int glyphIdOffset, float[] positions, int positionOffset, int glyphCount, android.graphics.fonts.Font font, Paint paint) {
		checkGlyphs(glyphIds, glyphIdOffset, positions, positionOffset, glyphCount, font, paint);
		if (drawComposited(paint, p -> drawGlyphs(glyphIds, glyphIdOffset, positions, positionOffset, glyphCount, font, p), p -> drawGlyphs(glyphIds, glyphIdOffset, positions, positionOffset, glyphCount, font, p)))
			return;
		if (glyphCount > 0 && drawShaded(paint, boundsOf(positions, positionOffset, glyphCount * 2, paint, paint.getTextSize() * 2),
		                                 p -> drawGlyphs(glyphIds, glyphIdOffset, positions, positionOffset, glyphCount, font, p)))
			return;
		native_drawGlyphs(snapshot, glyphIds, glyphIdOffset, positions, positionOffset, glyphCount, font.getFamilyName(), font.getStyle().getWeight(), font.getStyle().getSlant(), paint.paint);
	}

	@Override
	public void drawLine(float startX, float startY, float stopX, float stopY, Paint paint) {
		if (drawComposited(paint, p -> drawLine(startX, startY, stopX, stopY, p), p -> drawLine(startX, startY, stopX, stopY, p)))
			return;
		if (paint != null && paint.getShader() != null) {
			drawLines(new float[] {startX, startY, stopX, stopY}, 0, 4, paint);
			return;
		}
		native_drawLine(snapshot, startX, startY, stopX, stopY, paint != null ? paint.paint : default_paint.paint);
	}

	@Override
	public void drawLines(float[] points, int offset, int count, Paint paint) {
		if (offset + count < 0 /* overflow */ || offset + count > points.length)
			throw new ArrayIndexOutOfBoundsException();
		if (drawComposited(paint, p -> drawLines(points, offset, count, p), p -> drawLines(points, offset, count, p)))
			return;
		if (count >= 4 && paint != null && paint.getShader() != null) {
			if (drawShaded(paint, boundsOf(points, offset, count, paint, outlineMargin(paint)), p -> drawLines(points, offset, count, p)))
				return;
		}
		native_drawLines(snapshot, points, offset, count, paint != null ? paint.paint : default_paint.paint);
	}

	@Override
	public void drawRoundRect(float left, float top, float right, float bottom, float rx, float ry, Paint paint) {
		if (drawComposited(paint, p -> drawRoundRect(left, top, right, bottom, rx, ry, p), p -> drawRoundRect(left, top, right, bottom, rx, ry, p)))
			return;
		/* the native rounded rectangle has no dashed outline */
		if (paint != null && (paint.getShader() != null || (paint.getPathEffect() instanceof DashPathEffect && paint.getStyle() != Paint.Style.FILL))) {
			Path path = new Path();
			path.addRoundRect(left, top, right, bottom, rx, ry, Path.Direction.CW);
			drawPath(path, paint);
			return;
		}
		native_drawRoundRect(snapshot, left, top, right, bottom, rx, ry, paint != null ? paint.paint : default_paint.paint);
	}

	@Override
	public void drawCircle(float cx, float cy, float radius, Paint paint) {
		drawRoundRect(cx - radius, cy - radius, cx + radius, cy + radius, radius, radius, paint);
	}

	@Override
	public void drawOval(float left, float top, float right, float bottom, Paint paint) {
		drawRoundRect(left, top, right, bottom, (right - left) / 2, (bottom - top) / 2, paint);
	}

	@Override
	public void drawRenderNode(RenderNode node) {
		drawRenderNodeOfView(node);
	}

	@Override
	public void atl_drawRenderNode(android.graphics.RenderNode node) {
		drawRenderNodeOfView(node);
	}

	@Override
	public void drawRenderNode(android.graphics.RenderNode node) {
		drawRenderNodeOfView(node);
	}

	/* The canvas of a view: hwui renders a display list after the view has drawn, so a render node that is
	 * recorded again later in the draw (Compose updates its dirty layers after drawing the root) shows in the
	 * same frame. For a view that draws render nodes the WrapperWidget sets defer_render_nodes: the nodes are
	 * stubs then, which deferred_children replaces when the view has drawn. */
	public boolean defer_render_nodes;
	public RenderNode deferred_children;
	public boolean drew_render_node;

	/* a GskRenderNode, for RenderEffect */
	public void drawNode(long node) {
		native_drawRenderNode(snapshot, node);
	}

	private void drawRenderNodeOfView(RenderNode node) {
		drew_render_node = true;
		if (defer_render_nodes) {
			if (deferred_children == null)
				deferred_children = new RenderNode();
			deferred_children.recordDeferredChild(snapshot, node);
		} else
			native_drawRenderNode(snapshot, node.getGskNode());
	}

	/* Stretch of the view this canvas records, set by EdgeEffect.draw(). In AOSP this is the
	 * StretchEffect of the view's RenderNode (RenderNode.stretch(), hwui StretchEffect::mergeWith());
	 * the WrapperWidget clears it before View.draw() and applies it to what the view drew. */
	public float stretch_x;
	public float stretch_y;
	private float max_stretch_x;
	private float max_stretch_y;

	/* hwui StretchEffect::NON_ZERO_EPSILON */
	private static boolean isZero(float value) {
		return Math.abs(value) <= 0.00004f;
	}

	/* AOSP RenderNode.stretch() with hwui StretchEffect::mergeWith() */
	public boolean stretch(float vecX, float vecY, float maxStretchAmountX, float maxStretchAmountY) {
		if (Float.isInfinite(vecX) || Float.isNaN(vecX)) {
			throw new IllegalArgumentException("vecX must be a finite, non-NaN value " + vecX);
		}
		if (Float.isInfinite(vecY) || Float.isNaN(vecY)) {
			throw new IllegalArgumentException("vecY must be a finite, non-NaN value " + vecY);
		}
		if (maxStretchAmountX <= 0.0f) {
			throw new IllegalArgumentException(
					"The max horizontal stretch amount must be >0, got " + maxStretchAmountX);
		}
		if (maxStretchAmountY <= 0.0f) {
			throw new IllegalArgumentException(
					"The max vertical stretch amount must be >0, got " + maxStretchAmountY);
		}
		if (isZero(vecX) && isZero(vecY))
			return true;
		if (isZero(stretch_x) && isZero(stretch_y)) {
			stretch_x = vecX;
			stretch_y = vecY;
			max_stretch_x = maxStretchAmountX;
			max_stretch_y = maxStretchAmountY;
			return true;
		}
		stretch_x += vecX;
		stretch_y += vecY;
		if (isZero(stretch_x) && isZero(stretch_y)) {
			stretch_x = stretch_y = max_stretch_x = max_stretch_y = 0;
			return true;
		}
		max_stretch_x = Math.max(max_stretch_x, maxStretchAmountX);
		max_stretch_y = Math.max(max_stretch_y, maxStretchAmountY);
		return true;
	}

	/* without a graphics card the size in which a bitmap appears is needed to draw it quickly */
	private static final boolean WANTS_BITMAP_SCALE = native_wants_bitmap_scale();
	private static native boolean native_wants_bitmap_scale();
	private static native void native_set_bitmap_nearest();
	private static native void native_set_bitmap_scale(float scale_x, float scale_y);
	protected native void native_drawBitmap(long snapshot, long texture, float x, float y, float width, float height, long paint);
	protected native void native_drawBitmap(long snapshot, long texture, float x, float y, float width, float height, int src_x, int src_y, int src_width, int src_height, long paint);
	protected native void native_strokeRect(long snapshot, float left, float top, float right, float bottom, long paint);
	protected native void native_drawRect(long snapshot, float left, float top, float right, float bottom, long paint);
	protected native void native_drawPath(long snapshot, long path, int fill_rule, boolean inverse, long paint);
	protected native void native_fillBitmapShader(long snapshot, long texture, float left, float top, float right, float bottom, int tile_x, int tile_y, long paint);
	protected native void native_drawLinearGradient(long snapshot, float left, float top, float right, float bottom, float x0, float y0, float x1, float y1, int[] colors, float[] positions, int tile_mode, long paint);
	protected native void native_drawRadialGradient(long snapshot, float left, float top, float right, float bottom, float start_x, float start_y, float start_radius, float end_x, float end_y, float end_radius, int[] colors, float[] positions, int tile_mode, long paint);
	protected native void native_drawSweepGradient(long snapshot, float left, float top, float right, float bottom, float cx, float cy, int[] colors, float[] positions, long paint);
	protected native void native_pushMask(long snapshot, boolean inverted);
	protected native void native_pushBlur(long snapshot, float sigma);
	private static native boolean native_pushBlend(long snapshot, int mode);
	protected native void native_translate(long snapshot, float dx, float dy);
	protected native void native_rotate(long snapshot, float degrees);
	protected native void native_save(long snapshot);
	protected native void native_restore(long snapshot);
	protected native void native_drawLine(long snapshot, float startX, float startY, float stopX, float stopY, long paint);
	protected native void native_drawLines(long snapshot, float[] points, int offset, int count, long paint);
	protected native void native_drawText(long snapshot, String text, float x, float y, long paint);
	protected native void native_drawGlyphs(long snapshot, int[] glyphIds, int glyphIdOffset, float[] positions, int positionOffset, int glyphCount, String family, int weight, int slant, long paint);
	protected native void native_drawRoundRect(long snapshot, float left, float top, float right, float bottom, float rx, float ry, long paint);
	protected native void native_scale(long snapshot, float sx, float sy);
	protected native void native_concat(long snapshot, long matrix);
	protected native void native_clipRect(long snapshot, float left, float top, float right, float bottom);
	protected native void native_clipPath(long snapshot, long path, int fill_rule, boolean inverse, boolean has_area, float left, float top, float right, float bottom);
	protected native void native_pop(long snapshot, int pop_count);

	protected native void native_pushOpacity(long snapshot, float opacity);
	protected native boolean native_pushColorFilter(long snapshot, long paint);
	protected native boolean native_pushIsolation(long snapshot);
	private static native boolean native_canComposite();
	protected native boolean native_pushComposite(long snapshot, int op);
	protected native void native_drawRenderNode(long snapshot, long render_node);
}
