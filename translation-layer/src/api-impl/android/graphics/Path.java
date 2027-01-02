package android.graphics;

import android.annotation.UnsupportedAppUsage;

/*
 * Path is implemented as a GskPath or a GskPathBuilder. It can only be one of the two at a time.
 * The methods getGskPath() and getBuilder() automatically convert between the two as needed.
 */
public class Path {

	public enum FillType {
		WINDING(0, false),         // GSK_FILL_RULE_WINDING
		EVEN_ODD(1, false),        // GSK_FILL_RULE_EVEN_ODD
		INVERSE_WINDING(0, true),  // GSK_FILL_RULE_WINDING
		INVERSE_EVEN_ODD(1, true); // GSK_FILL_RULE_EVEN_ODD

		public int fill_rule;
		boolean inverse;

		private FillType(int fill_rule, boolean inverse) {
			this.fill_rule = fill_rule;
			this.inverse = inverse;
		}
	}

	public enum Direction {
		CW,
		CCW,
	}

	public enum Op {
		/* the order of enum atl_path_op */
		DIFFERENCE,
		INTERSECT,
		UNION,
		XOR,
		REVERSE_DIFFERENCE;
	}

	/* androidx.graphics.path 1.1 looks the field up when it is loaded and fails without it; on Android 14 and later it
	 * reads paths with PathIterator and does not use it (WiFi Widget) */
	@UnsupportedAppUsage
	public final long mNativePath = 0;

	private long builder;
	private volatile long path;
	private FillType fillType = FillType.WINDING;

	public Path() {}

	/* AOSP: the copy has the fill type of the source as well */
	public Path(Path path) {
		this.path = native_ref_path(path.getGskPath());
		this.fillType = path.fillType;
	}

	long getBuilder() {
		if (builder == 0 || path != 0) {
			builder = native_create_builder(path, builder);
			path = 0;
		}
		return builder;
	}

	@UnsupportedAppUsage
	public long getGskPath() {
		long path = this.path;
		if (path == 0) {
			/* icons share their shapes, and Android lets several threads draw the same path */
			synchronized (this) {
				path = this.path;
				if (path == 0)
					this.path = path = native_create_path(builder);
			}
		}
		return path;
	}

	public void reset() {
		native_reset(path, builder);
		path = 0;
		builder = 0;
	}

	public void rewind() {
		reset();
	}

	public void close() {
		native_close(getBuilder());
	}

	public void setFillType(FillType fillType) {
		this.fillType = fillType;
	}

	public FillType getFillType() {
		return fillType;
	}

	/* AOSP Path.isInverseFillType(): the inverse bit of the fill type */
	public boolean isInverseFillType() {
		return fillType.inverse;
	}

	public void moveTo(float x, float y) {
		native_move_to(getBuilder(), x, y);
	}

	public void lineTo(float x, float y) {
		native_line_to(getBuilder(), x, y);
	}

	public void arcTo(RectF oval, float startAngle, float sweepAngle, boolean forceMoveTo) {
		arcTo(oval.left, oval.top, oval.right, oval.bottom, startAngle, sweepAngle, forceMoveTo);
	}

	public void arcTo(RectF oval, float startAngle, float sweepAngle) {
		arcTo(oval.left, oval.top, oval.right, oval.bottom, startAngle, sweepAngle, false);
	}

	public void arcTo(float left, float top, float right, float bottom, float startAngle, float sweepAngle, boolean forceMoveTo) {
		/* SkPath::arcTo(): the first arc of a path starts it, there is no line to it */
		boolean first = path != 0 ? native_is_empty(path) : builder == 0;
		native_arc_to(getBuilder(), left, top, right, bottom, startAngle, sweepAngle, forceMoveTo || first);
	}

	public void cubicTo(float x1, float y1, float x2, float y2, float x3, float y3) {
		native_cubic_to(getBuilder(), x1, y1, x2, y2, x3, y3);
	}

	public void quadTo(float x1, float y1, float x2, float y2) {
		native_quad_to(getBuilder(), x1, y1, x2, y2);
	}

	/* API 34: a rational curve */
	public void conicTo(float x1, float y1, float x2, float y2, float weight) {
		native_conic_to(getBuilder(), x1, y1, x2, y2, weight);
	}

	public void rConicTo(float dx1, float dy1, float dx2, float dy2, float weight) {
		native_rel_conic_to(getBuilder(), dx1, dy1, dx2, dy2, weight);
	}

	private static native void native_conic_to(long builder, float x1, float y1, float x2, float y2, float weight);
	private static native void native_rel_conic_to(long builder, float x1, float y1, float x2, float y2, float weight);

	/* API 34: paths of the same kinds of parts can be mixed */
	public boolean isInterpolatable(Path other) {
		PathIterator a = getPathIterator(), b = other.getPathIterator();
		while (a.hasNext() && b.hasNext()) {
			PathIterator.Segment s = a.next(), o = b.next();
			if (s.getVerb() != o.getVerb() || (s.getVerb() == PathIterator.VERB_CONIC && s.getConicWeight() != o.getConicWeight()))
				return false;
		}
		return a.hasNext() == b.hasNext();
	}

	public boolean interpolate(Path other, float t, Path result) {
		if (!isInterpolatable(other))
			return false;
		Path mixed = new Path();
		PathIterator a = getPathIterator(), b = other.getPathIterator();
		while (a.hasNext()) {
			PathIterator.Segment s = a.next();
			float[] p = s.getPoints().clone(), q = b.next().getPoints();
			for (int i = 0; i < p.length; i++)
				p[i] = p[i] * (1 - t) + q[i] * t;
			switch (s.getVerb()) {
				case PathIterator.VERB_MOVE: mixed.moveTo(p[0], p[1]); break;
				case PathIterator.VERB_LINE: mixed.lineTo(p[2], p[3]); break;
				case PathIterator.VERB_QUAD: mixed.quadTo(p[2], p[3], p[4], p[5]); break;
				case PathIterator.VERB_CONIC: mixed.conicTo(p[2], p[3], p[4], p[5], s.getConicWeight()); break;
				case PathIterator.VERB_CUBIC: mixed.cubicTo(p[2], p[3], p[4], p[5], p[6], p[7]); break;
				case PathIterator.VERB_CLOSE: mixed.close(); break;
			}
		}
		mixed.fillType = fillType;
		result.set(mixed);
		return true;
	}

	public void rMoveTo(float x, float y) {
		native_rel_move_to(getBuilder(), x, y);
	}

	public void rLineTo(float x, float y) {
		native_rel_line_to(getBuilder(), x, y);
	}

	public void rCubicTo(float x1, float y1, float x2, float y2, float x3, float y3) {
		native_rel_cubic_to(getBuilder(), x1, y1, x2, y2, x3, y3);
	}

	public void rQuadTo(float x1, float y1, float x2, float y2) {
		native_rel_quad_to(getBuilder(), x1, y1, x2, y2);
	}

	public void addArc(RectF oval, float startAngle, float sweepAngle) {
		addArc(oval.left, oval.top, oval.right, oval.bottom, startAngle, sweepAngle);
	}

	/* SkPath::addArc: nothing for an empty oval or no sweep; a sweep of 360 degrees or more that starts at a multiple
	 * of 90 degrees is the oval (an arc to its own start point would add nothing). */
	public void addArc(float left, float top, float right, float bottom, float startAngle, float sweepAngle) {
		if (!(left < right && top < bottom) || sweepAngle == 0)
			return;
		if (Math.abs(sweepAngle) >= 360.0f) {
			float startOver90 = startAngle / 90.f;
			if (Math.abs(startOver90 - Math.round(startOver90)) <= 1.0f / (1 << 12)) {
				addOval(left, top, right, bottom, sweepAngle > 0 ? Direction.CW : Direction.CCW);
				return;
			}
		}
		native_add_arc(getBuilder(), left, top, right, bottom, startAngle, sweepAngle);
	}

	public void addPath(Path path, Matrix matrix) {
		native_add_path(getBuilder(), path.getGskPath(), matrix.ni());
	}

	public void addPath(Path path, float deltaX, float deltaY) {
		Matrix matrix = new Matrix();
		matrix.setTranslate(deltaX, deltaY);
		addPath(path, matrix);
	}

	public void addPath(Path path) {
		addPath(path, Matrix.IDENTITY_MATRIX);
	}

	public void addRect(RectF rect, Direction direction) {
		addRect(rect.left, rect.top, rect.right, rect.bottom, direction);
	}

	public void addRect(float left, float top, float right, float bottom, Path.Direction dir) {
		if (dir == Direction.CCW) {
			/* GSK adds rectangles clockwise; the direction decides the winding number, e.g. for a mask
			 * built as shape (CW) plus bounds (CCW). Same points as Skia's SkPath::addRect(). */
			long builder = getBuilder();
			native_move_to(builder, left, top);
			native_line_to(builder, left, bottom);
			native_line_to(builder, right, bottom);
			native_line_to(builder, right, top);
			native_close(builder);
		} else {
			native_add_rect(getBuilder(), left, top, right, bottom);
		}
	}

	public void addRoundRect(float left, float top, float right, float bottom,
	                         float[] radii, Direction direction) {
		native_add_round_rect(getBuilder(), left, top, right, bottom, radii, direction == Direction.CCW);
	}

	public void addRoundRect(RectF rect, float[] radii, Direction direction) {
		addRoundRect(rect.left, rect.top, rect.right, rect.bottom, radii, direction);
	}

	public void addRoundRect(RectF rect, float rx, float ry, Direction direction) {
		addRoundRect(rect.left, rect.top, rect.right, rect.bottom, rx, ry, direction);
	}

	public void addRoundRect(float left, float top, float right, float bottom,
	                         float rx, float ry, Direction direction) {
		addRoundRect(left, top, right, bottom, new float[] {rx, ry, rx, ry, rx, ry, rx, ry}, direction);
	}

	public void addOval(float left, float top, float right, float bottom, Direction direction) {
		float rx = (right - left) / 2;
		float ry = (bottom - top) / 2;
		addRoundRect(left, top, right, bottom, new float[] {rx, ry, rx, ry, rx, ry, rx, ry}, direction);
	}

	public void addOval(RectF rect, Direction direction) {
		addOval(rect.left, rect.top, rect.right, rect.bottom, direction);
	}

	public void addCircle(float x, float y, float radius, Direction direction) {
		addOval(x - radius, y - radius, x + radius, y + radius, direction);
	}

	public void transform(Matrix matrix) {
		builder = native_transform(getGskPath(), matrix.ni());
		path = 0;
	}

	public void transform(Matrix matrix, Path out_path) {
		if (out_path == null)
			out_path = this;

		out_path.transform(matrix);
	}

	public void computeBounds(RectF bounds, boolean exact) {
		native_get_bounds(getGskPath(), bounds);
	}

	/* AOSP computeBounds(RectF): the exact bounds */
	public void computeBounds(RectF bounds) {
		computeBounds(bounds, true);
	}

	public boolean op(Path path, Op op) {
		return op(this, path, op);
	}

	public boolean op(Path path1, Path path2, Op op) {
		boolean inverse1 = path1.isInverseFillType();
		boolean inverse2 = path2.isInverseFillType();
		if (op == Op.REVERSE_DIFFERENCE) {
			Path path = path1;
			path1 = path2;
			path2 = path;
			boolean inverse = inverse1;
			inverse1 = inverse2;
			inverse2 = inverse;
			op = Op.DIFFERENCE;
		}
		/* a path with an inverse fill type covers all but its finite inside: the same set from the insides, which may
		 * have to be inverted in turn */
		boolean inverse = false;
		switch (op) {
			case DIFFERENCE: // !1 - 2 = !(1 | 2), 1 - !2 = 1 & 2, !1 - !2 = 2 - 1
				if (inverse1 && inverse2) {
					Path path = path1;
					path1 = path2;
					path2 = path;
				} else if (inverse1) {
					op = Op.UNION;
					inverse = true;
				} else if (inverse2) {
					op = Op.INTERSECT;
				}
				break;
			case INTERSECT: // !1 & 2 = 2 - 1, 1 & !2 = 1 - 2, !1 & !2 = !(1 | 2)
			case UNION: // !1 | 2 = !(1 - 2), 1 | !2 = !(2 - 1), !1 | !2 = !(1 & 2)
				inverse = op == Op.UNION ? inverse1 || inverse2 : inverse1 && inverse2;
				if (inverse1 && inverse2) {
					op = op == Op.UNION ? Op.INTERSECT : Op.UNION;
				} else if (inverse1 || inverse2) {
					if (inverse1 == (op == Op.INTERSECT)) {
						Path path = path1;
						path1 = path2;
						path2 = path;
					}
					op = Op.DIFFERENCE;
				}
				break;
			case XOR:
				inverse = inverse1 != inverse2;
				break;
		}
		long result = native_op(path1.getGskPath(), path1.fillType.fill_rule, path2.getGskPath(), path2.fillType.fill_rule, op.ordinal());
		reset();
		path = result;
		setFillType(inverse ? FillType.INVERSE_WINDING : FillType.WINDING);
		return true;
	}

	public boolean isEmpty() {
		return (path == 0 && builder == 0) || native_is_empty(getGskPath());
	}

	public void incReserve(int additionalPoints) {}

	/* AOSP Path.isConvex() -> SkPath::isConvex(): computed natively from the control points like Skia */
	@Deprecated
	public boolean isConvex() {
		return native_is_convex(getGskPath());
	}

	/* AOSP Path.getPathIterator() */
	public PathIterator getPathIterator() {
		return new PathIterator(this);
	}

	/* AOSP SkPath assignment: the fill type is copied as well */
	public void set(Path src) {
		if (src == this)
			return;
		long copy = native_ref_path(src.getGskPath());
		reset();
		path = copy;
		fillType = src.fillType;
	}

	public void offset(float dx, float dy) {
		Matrix matrix = new Matrix();
		matrix.setTranslate(dx, dy);
		transform(matrix);
	}

	/* AOSP offset(dx, dy, dst): a translated copy in dst, this path itself when dst is null */
	public void offset(float dx, float dy, Path dst) {
		if (dst == null) {
			offset(dx, dy);
			return;
		}
		dst.set(this);
		dst.offset(dx, dy);
	}

	/* AOSP Path.setLastPoint() -> SkPath::setLastPt(): the last point replaced, a moveTo on an empty path */
	public void setLastPoint(float dx, float dy) {
		builder = native_set_last_point(getGskPath(), dx, dy);
		path = 0;
	}

	/* AOSP SkPath::toggleInverseFillType(): flips the inverse bit of the fill type */
	public void toggleInverseFillType() {
		switch (fillType) {
			case WINDING:
				fillType = FillType.INVERSE_WINDING;
				break;
			case EVEN_ODD:
				fillType = FillType.INVERSE_EVEN_ODD;
				break;
			case INVERSE_WINDING:
				fillType = FillType.WINDING;
				break;
			case INVERSE_EVEN_ODD:
				fillType = FillType.EVEN_ODD;
				break;
		}
	}

	@SuppressWarnings("deprecation")
	@Override
	protected void finalize() throws Throwable {
		try {
			reset();
		} finally {
			super.finalize();
		}
	}

	/**
	 * Approximate the <code>Path</code> with a series of line segments.
	 * This returns float[] with the array containing point components.
	 * There are three components for each point, in order:
	 * <ul>
	 *     <li>Fraction along the length of the path that the point resides</li>
	 *     <li>The x coordinate of the point</li>
	 *     <li>The y coordinate of the point</li>
	 * </ul>
	 * <p>Two points may share the same fraction along its length when there is
	 * a move action within the Path.</p>
	 *
	 * ATL: the points are measured along each contour with PathMeasure, one point per
	 * max(2 * acceptableError, 0.25) of length (at most 4096 per contour); AOSP's Skia picks the
	 * points by the flatness of each segment.
	 *
	 * @param acceptableError The acceptable error for a line on the
	 *                        Path. Typically this would be 0.5 so that
	 *                        the error is less than half a pixel.
	 * @return An array of components for points approximating the Path.
	 */
	public float[] approximate(float acceptableError) {
		if (acceptableError < 0) {
			throw new IllegalArgumentException("AcceptableError must be greater than or equal to 0");
		}
		float step = Math.max(2 * acceptableError, 0.25f);
		PathMeasure measure = new PathMeasure(this, false);
		float total = 0;
		do {
			total += measure.getLength();
		} while (measure.nextContour());
		if (!(total > 0)) {
			return new float[] {0, 0, 0, 1, 0, 0};
		}
		float[] out = new float[3 * 256];
		int n = 0;
		float done = 0;
		float[] pos = new float[2];
		measure = new PathMeasure(this, false);
		do {
			float length = measure.getLength();
			if (!(length > 0)) {
				continue;
			}
			int count = (int)Math.min(4096, Math.ceil(length / step));
			for (int i = 0; i <= count; i++) {
				float d = i == count ? length : length * i / count;
				if (!measure.getPosTan(d, pos, null)) {
					continue;
				}
				if (n + 3 > out.length) {
					out = java.util.Arrays.copyOf(out, out.length * 2);
				}
				out[n++] = (done + d) / total;
				out[n++] = pos[0];
				out[n++] = pos[1];
			}
			done += length;
		} while (measure.nextContour());
		return java.util.Arrays.copyOf(out, n);
	}

	private static native long native_create_builder(long path, long builder);
	private static native long native_create_path(long builder);
	private static native long native_ref_path(long path);
	private static native void native_reset(long path, long builder);
	private static native void native_close(long builder);
	private static native void native_move_to(long builder, float x, float y);
	private static native void native_line_to(long builder, float x, float y);
	private static native boolean native_is_empty(long path);
	private static native void native_cubic_to(long builder, float x1, float y1, float x2, float y2, float x3, float y3);
	private static native void native_quad_to(long builder, float x1, float y1, float x2, float y2);
	private static native void native_arc_to(long builder, float left, float top, float right, float bottom, float startAngle, float sweepAngle, boolean forceMoveTo);
	private static native void native_rel_move_to(long builder, float x, float y);
	private static native void native_rel_line_to(long builder, float x, float y);
	private static native void native_rel_cubic_to(long builder, float x1, float y1, float x2, float y2, float x3, float y3);
	private static native void native_rel_quad_to(long builder, float x1, float y1, float x2, float y2);
	private static native void native_add_arc(long builder, float left, float top, float right, float bottom, float startAngle, float sweepAngle);
	private static native void native_add_path(long builder, long path, long matrix);
	private static native void native_add_rect(long builder, float left, float top, float right, float bottom);
	private static native void native_add_round_rect(long builder, float left, float top, float right, float bottom, float[] radii, boolean ccw);
	private static native void native_get_bounds(long path, RectF rect);
	private static native long native_transform(long path, long matrix);
	private static native boolean native_contains(long path, int fill_rule, boolean inverse, float x, float y);
	static native float[] native_get_segments(long path);
	private static native boolean native_is_convex(long path);
	private static native long native_op(long path1, int fill_rule1, long path2, int fill_rule2, int op);
	private static native long native_set_last_point(long path, float x, float y);

	/** AOSP SkPath::isRect(): whether the path is one rectangle, and its bounds */
	public boolean isRect(RectF rect) {
		float[] points = approximate(0.5f);
		RectF bounds = new RectF();
		computeBounds(bounds, true);
		int corners = 0;
		if (points.length < 12 || bounds.isEmpty())
			return false;
		for (int i = 0; i < points.length; i += 3) {
			float x = points[i + 1], y = points[i + 2];
			boolean onX = x == bounds.left || x == bounds.right, onY = y == bounds.top || y == bounds.bottom;
			if (!onX && !onY)
				return false;
			if (onX && onY)
				corners++;
		}
		if (corners < 4)
			return false;
		if (rect != null)
			rect.set(bounds);
		return true;
	}
}
