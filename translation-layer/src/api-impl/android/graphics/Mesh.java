package android.graphics;

import java.nio.Buffer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.CharBuffer;
import java.nio.DoubleBuffer;
import java.nio.FloatBuffer;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.nio.ShortBuffer;
import java.util.HashMap;

import android.atl.AgslProgram;

/* AOSP android.graphics.Mesh (API 34): triangles with shaders of the app, as androidx.ink draws pen strokes.
 * GskCanvas.drawMesh() draws the picture that RuntimeShader.c makes of them. */
public class Mesh {
	public static final int TRIANGLES = 0;
	public static final int TRIANGLE_STRIP = 1;

	private final MeshSpecification specification;
	private final int mode;
	private final ByteBuffer vertices;
	private final int vertexCount;
	private final ByteBuffer indices;
	private final RectF bounds;
	private final HashMap<String, Object> uniforms = new HashMap<>();

	public Mesh(MeshSpecification meshSpec, int mode, Buffer vertexBuffer, int vertexCount, RectF bounds) {
		this(meshSpec, mode, vertexBuffer, vertexCount, null, bounds, false);
	}

	public Mesh(MeshSpecification meshSpec, int mode, Buffer vertexBuffer, int vertexCount, ShortBuffer indexBuffer, RectF bounds) {
		this(meshSpec, mode, vertexBuffer, vertexCount, indexBuffer, bounds, true);
	}

	private Mesh(MeshSpecification meshSpec, int mode, Buffer vertexBuffer, int vertexCount, ShortBuffer indexBuffer, RectF bounds, boolean indexed) {
		if (mode != TRIANGLES && mode != TRIANGLE_STRIP)
			throw new IllegalArgumentException("Invalid value passed in for mode parameter");
		if (meshSpec == null || vertexBuffer == null || bounds == null || indexed && indexBuffer == null)
			throw new NullPointerException();
		specification = meshSpec;
		this.mode = mode;
		this.vertexCount = vertexCount;
		this.bounds = new RectF(bounds);
		vertices = copyOf(vertexBuffer);
		indices = indexed ? copyOf(indexBuffer) : null;
		if (vertexCount < 0 || (long)vertexCount * meshSpec.stride > vertices.capacity())
			throw new IllegalArgumentException("Mesh construction failed: the vertex buffer is too small");
	}

	/* what remains of the app's buffer, which the app may change or free afterwards */
	private static ByteBuffer copyOf(Buffer buffer) {
		int size = buffer instanceof ByteBuffer ? 1 : buffer instanceof ShortBuffer || buffer instanceof CharBuffer ? 2
		         : buffer instanceof LongBuffer || buffer instanceof DoubleBuffer ? 8 : 4;
		ByteBuffer copy = ByteBuffer.allocateDirect(buffer.remaining() * size).order(ByteOrder.nativeOrder());
		if (buffer instanceof ByteBuffer)
			copy.duplicate().put(((ByteBuffer)buffer).duplicate());
		else if (buffer instanceof ShortBuffer)
			copy.asShortBuffer().put(((ShortBuffer)buffer).duplicate());
		else if (buffer instanceof CharBuffer)
			copy.asCharBuffer().put(((CharBuffer)buffer).duplicate());
		else if (buffer instanceof IntBuffer)
			copy.asIntBuffer().put(((IntBuffer)buffer).duplicate());
		else if (buffer instanceof LongBuffer)
			copy.asLongBuffer().put(((LongBuffer)buffer).duplicate());
		else if (buffer instanceof DoubleBuffer)
			copy.asDoubleBuffer().put(((DoubleBuffer)buffer).duplicate());
		else
			copy.asFloatBuffer().put(((FloatBuffer)buffer).duplicate());
		return copy;
	}

	/** @hide */
	public RectF atl_bounds() {
		return new RectF(bounds);
	}

	/** @hide the picture of width x height pixels, whose first corner is at (x, y) in the mesh's coordinates; null if it
	 * cannot be drawn */
	public Bitmap atl_render(float x, float y, float scaleX, float scaleY, int width, int height, BlendMode mode, Paint paint) {
		Shader shader = paint.getShader();
		AgslProgram program = specification.programs[shader != null ? 1 : 0];
		HashMap<String, Object> values;
		synchronized (uniforms) {
			values = new HashMap<>(uniforms);
		}
		int color = paint.getColor();
		values.put("atl_blend", new int[] {mode.ordinal()});
		values.put("atl_paint_color", new float[] {Color.red(color) / 255f, Color.green(color) / 255f, Color.blue(color) / 255f, 1});
		values.put("atl_paint_alpha", new float[] {paint.getAlpha() / 255f});
		values.put("atl_size", new float[] {width, height});
		HashMap<String, Shader> shaders = new HashMap<>();
		if (shader != null)
			shaders.put("atl_paint", shader);
		long texture = RuntimeShader.render(program, values, shaders, x, y, scaleX, scaleY, width, height, null, specification.vertexShader, specification.attributes,
		                                    specification.stride, vertices, vertexCount, indices, this.mode);
		return texture != 0 ? new Bitmap(texture) : null;
	}

	private void set(String uniformName, Object values) {
		if (uniformName == null)
			throw new NullPointerException("The uniformName parameter must not be null");
		if (values == null)
			throw new NullPointerException("The uniform values parameter must not be null");
		synchronized (uniforms) {
			uniforms.put(AgslProgram.rename(uniformName), values instanceof float[] ? ((float[])values).clone() : ((int[])values).clone());
		}
	}

	public void setColorUniform(String uniformName, int color) {
		setColorUniform(uniformName, Color.valueOf(color));
	}

	public void setColorUniform(String uniformName, long color) {
		setColorUniform(uniformName, Color.valueOf(Color.toArgb(color)));
	}

	public void setColorUniform(String uniformName, Color color) {
		set(uniformName, color != null ? new float[] {color.red(), color.green(), color.blue(), color.alpha()} : null);
	}

	public void setFloatUniform(String uniformName, float value) {
		set(uniformName, new float[] {value});
	}

	public void setFloatUniform(String uniformName, float value1, float value2) {
		set(uniformName, new float[] {value1, value2});
	}

	public void setFloatUniform(String uniformName, float value1, float value2, float value3) {
		set(uniformName, new float[] {value1, value2, value3});
	}

	public void setFloatUniform(String uniformName, float value1, float value2, float value3, float value4) {
		set(uniformName, new float[] {value1, value2, value3, value4});
	}

	public void setFloatUniform(String uniformName, float[] values) {
		set(uniformName, values);
	}

	public void setIntUniform(String uniformName, int value) {
		set(uniformName, new int[] {value});
	}

	public void setIntUniform(String uniformName, int value1, int value2) {
		set(uniformName, new int[] {value1, value2});
	}

	public void setIntUniform(String uniformName, int value1, int value2, int value3) {
		set(uniformName, new int[] {value1, value2, value3});
	}

	public void setIntUniform(String uniformName, int value1, int value2, int value3, int value4) {
		set(uniformName, new int[] {value1, value2, value3, value4});
	}

	public void setIntUniform(String uniformName, int[] values) {
		set(uniformName, values);
	}
}
