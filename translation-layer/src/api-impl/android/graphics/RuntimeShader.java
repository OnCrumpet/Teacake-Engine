package android.graphics;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.HashMap;

import android.atl.AgslProgram;
import android.atl.GskCanvas;

/* AOSP graphics/java/android/graphics/RuntimeShader.java (API 33): an AGSL shader whose uniforms and child shaders are
 * set by name. AOSP hands the AGSL source to Skia's SkRuntimeEffect, which also rejects unknown uniform names and
 * wrong sizes; here AgslProgram makes it GLSL, RuntimeShader.c runs it with OpenGL, and android.atl.GskCanvas draws the
 * picture. A program that does not compile is told in the log and leaves the paint's color. */
public class RuntimeShader extends Shader {

	private final String mShader;
	private final HashMap<String, Object> mUniforms = new HashMap<>();
	private final HashMap<String, Shader> mInputs = new HashMap<>();
	private AgslProgram program;
	/* the last picture, drawn again while nothing has changed */
	private Bitmap picture;
	private float[] pictureArea;
	private boolean failed;

	public RuntimeShader(String shader) {
		if (shader == null) {
			throw new NullPointerException("RuntimeShader requires a non-null AGSL string");
		}
		mShader = shader;
	}

	/** @hide with the same values, for RenderEffect */
	public RuntimeShader(RuntimeShader shader) {
		mShader = shader.mShader;
		mUniforms.putAll(shader.mUniforms);
		mInputs.putAll(shader.mInputs);
		shader.copyLocalMatrix(this);
	}

	public void setColorUniform(String uniformName, int color) {
		setColorUniform(uniformName, Color.valueOf(color));
	}

	public void setColorUniform(String uniformName, long color) {
		setColorUniform(uniformName, Color.valueOf(Color.toArgb(color)));
	}

	public void setColorUniform(String uniformName, Color color) {
		if (color == null) {
			throw new NullPointerException("The color parameter must not be null");
		}
		setUniform(uniformName, new float[] {color.red(), color.green(), color.blue(), color.alpha()});
	}

	public void setFloatUniform(String uniformName, float value) {
		setUniform(uniformName, new float[] {value});
	}

	public void setFloatUniform(String uniformName, float value1, float value2) {
		setUniform(uniformName, new float[] {value1, value2});
	}

	public void setFloatUniform(String uniformName, float value1, float value2, float value3) {
		setUniform(uniformName, new float[] {value1, value2, value3});
	}

	public void setFloatUniform(String uniformName, float value1, float value2, float value3, float value4) {
		setUniform(uniformName, new float[] {value1, value2, value3, value4});
	}

	public void setFloatUniform(String uniformName, float[] values) {
		setUniform(uniformName, values);
	}

	public void setIntUniform(String uniformName, int value) {
		setUniform(uniformName, new int[] {value});
	}

	public void setIntUniform(String uniformName, int value1, int value2) {
		setUniform(uniformName, new int[] {value1, value2});
	}

	public void setIntUniform(String uniformName, int value1, int value2, int value3) {
		setUniform(uniformName, new int[] {value1, value2, value3});
	}

	public void setIntUniform(String uniformName, int value1, int value2, int value3, int value4) {
		setUniform(uniformName, new int[] {value1, value2, value3, value4});
	}

	public void setIntUniform(String uniformName, int[] values) {
		setUniform(uniformName, values);
	}

	public void setInputShader(String shaderName, Shader shader) {
		if (shaderName == null) {
			throw new NullPointerException("The shaderName parameter must not be null");
		}
		if (shader == null) {
			throw new NullPointerException("The shader parameter must not be null");
		}
		setInput(shaderName, shader);
	}

	public void setInputBuffer(String shaderName, BitmapShader bitmapShader) {
		if (shaderName == null) {
			throw new NullPointerException("The shaderName parameter must not be null");
		}
		if (bitmapShader == null) {
			throw new NullPointerException("The bitmapShader parameter must not be null");
		}
		setInput(shaderName, bitmapShader);
	}

	private void setUniform(String uniformName, Object values) {
		if (uniformName == null) {
			throw new NullPointerException("The uniformName parameter must not be null");
		}
		if (values == null) {
			throw new NullPointerException("The uniform values parameter must not be null");
		}
		/* the app may change its array afterwards */
		values = values instanceof float[] ? ((float[])values).clone() : ((int[])values).clone();
		Object old = mUniforms.put(AgslProgram.rename(uniformName), values);
		if (!(old instanceof float[] && values instanceof float[] && Arrays.equals((float[])old, (float[])values)))
			pictureArea = null;
	}

	private void setInput(String shaderName, Shader shader) {
		mInputs.put(AgslProgram.rename(shaderName), shader);
		pictureArea = null;
	}

	/** @hide the shader's picture of width x height pixels, whose first corner is at (x, y) in the shader's coordinates;
	 * null if it cannot be drawn */
	public synchronized Bitmap render(float x, float y, float scaleX, float scaleY, int width, int height) {
		if (failed)
			return null;
		float[] area = {x, y, scaleX, scaleY, width, height};
		if (picture != null && Arrays.equals(area, pictureArea))
			return picture;
		if (program == null)
			program = AgslProgram.of(mShader);
		boolean[] fixed = {true};
		long texture = render(program, mUniforms, mInputs, x, y, scaleX, scaleY, width, height, fixed, null, null, 0, null, 0, null, 0);
		if (picture != null)
			picture.recycle();
		picture = texture != 0 ? new Bitmap(texture) : null;
		pictureArea = fixed[0] ? area : null;
		failed = texture == 0;
		return picture;
	}

	/* The program's picture as a GdkTexture, 0 if it cannot be drawn. fixed gets false if the inputs may change. With
	 * a vertexShader its triangles are drawn (Mesh), else the whole area. */
	static long render(AgslProgram program, HashMap<String, Object> mUniforms, HashMap<String, Shader> mInputs, float x, float y, float scaleX, float scaleY,
	                   int width, int height, boolean[] fixed, String vertexShader, int[] attributes, int stride, ByteBuffer vertices, int vertexCount,
	                   ByteBuffer indices, int mode) {
		String[] names = mUniforms.keySet().toArray(new String[0]);
		Object[] values = new Object[names.length];
		for (int i = 0; i < names.length; i++)
			values[i] = mUniforms.get(names[i]);
		int count = program.inputs.length;
		Bitmap[] bitmaps = new Bitmap[count];
		long[] surfaces = new long[count];
		float[] matrices = new float[9 * count];
		int[] tiles = new int[3 * count];
		boolean same = true; // the inputs are pictures that nobody draws into
		for (int i = 0; i < count; i++) {
			Shader input = mInputs.get(program.inputs[i]);
			Matrix matrix = new Matrix();
			Shader.TileMode tileX = Shader.TileMode.CLAMP, tileY = Shader.TileMode.CLAMP;
			if (input instanceof BitmapShader) {
				BitmapShader shader = (BitmapShader)input;
				Matrix local = new Matrix();
				if (shader.getLocalMatrix(local))
					local.invert(matrix);
				bitmaps[i] = shader.bitmap;
				tileX = shader.tileX;
				tileY = shader.tileY;
				tiles[3 * i + 2] = shader.getFilterMode() == BitmapShader.FILTER_MODE_NEAREST ? 0 : 1;
				same &= !shader.bitmap.isMutable();
			} else if (input != null) {
				/* any other shader is drawn for the same area first */
				matrix.setTranslate(-x, -y);
				matrix.postScale(scaleX, scaleY);
				bitmaps[i] = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
				Canvas canvas = new Canvas(bitmaps[i]);
				canvas.concat(matrix);
				Paint paint = new Paint();
				paint.setShader(input);
				canvas.drawRect(x, y, x + width / scaleX, y + height / scaleY, paint);
				tiles[3 * i + 2] = 1;
				same = false;
			}
			float[] m = new float[9];
			matrix.getValues(m);
			for (int j = 0; j < 9; j++)
				matrices[9 * i + j] = m[j % 3 * 3 + j / 3]; // GLSL has the columns first
			tiles[3 * i] = GskCanvas.tileModeInt(tileX);
			tiles[3 * i + 1] = GskCanvas.tileModeInt(tileY);
			if (bitmaps[i] != null)
				surfaces[i] = bitmaps[i].getSurface();
		}
		if (fixed != null)
			fixed[0] = same;
		return native_render(program.glsl, width, height, x, y, scaleX, scaleY, names, values, program.inputs, surfaces, matrices, tiles, vertexShader, attributes,
		                     stride, vertices, vertexCount, indices, indices != null ? indices.capacity() / 2 : 0, mode);
	}

	private static native long native_render(String glsl, int width, int height, float x, float y, float scaleX, float scaleY, String[] names, Object[] values,
	                                         String[] inputs, long[] surfaces, float[] matrices, int[] tiles, String vertexShader, int[] attributes, int stride,
	                                         ByteBuffer vertices, int vertexCount, ByteBuffer indices, int indexCount, int mode);
}
