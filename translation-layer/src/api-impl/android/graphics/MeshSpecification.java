package android.graphics;

import java.util.regex.Pattern;

import android.atl.AgslProgram;

/* AOSP android.graphics.MeshSpecification (API 34): the vertices and shaders of a Mesh. Skia puts the structures
 * Attributes and Varyings before the two AGSL programs; here they also become the inputs and outputs of GLSL. */
public class MeshSpecification {
	public static final int ALPHA_TYPE_UNKNOWN = 0;
	public static final int ALPHA_TYPE_OPAQUE = 1;
	public static final int ALPHA_TYPE_PREMULTIPLIED = 2;
	public static final int ALPHA_TYPE_UNPREMULTIPLIED = 3;

	public static final int TYPE_FLOAT = 0;
	public static final int TYPE_FLOAT2 = 1;
	public static final int TYPE_FLOAT3 = 2;
	public static final int TYPE_FLOAT4 = 3;
	public static final int TYPE_UBYTE4 = 4;

	public static class Attribute {
		private final int mType;
		private final int mOffset;
		private final String mName;

		public Attribute(int type, int offset, String name) {
			mType = type;
			mOffset = offset;
			mName = name;
		}

		public int getType() {
			return mType;
		}

		public int getOffset() {
			return mOffset;
		}

		public String getName() {
			return mName;
		}

		@Override
		public String toString() {
			return "Attribute{mType=" + mType + ", mOffset=" + mOffset + ", mName='" + mName + "'}";
		}
	}

	public static class Varying {
		private final int mType;
		private final String mName;

		public Varying(int type, String name) {
			mType = type;
			mName = name;
		}

		public int getType() {
			return mType;
		}

		public String getName() {
			return mName;
		}

		@Override
		public String toString() {
			return "Varying{mType=" + mType + ", mName='" + mName + "'}";
		}
	}

	private static final String[] TYPES = {"float", "float2", "float3", "float4", "half4"};

	final int[] attributes; // type, offset, type, offset, ...
	final int stride;
	final String vertexShader;
	/* without and with a shader in the paint */
	final AgslProgram[] programs = new AgslProgram[2];

	/* main() returns the place in the paint's shader, and the color in an out parameter if it has one */
	private static final Pattern FRAGMENT_COLOR = Pattern.compile("float2\\s+main\\s*\\([^)]*,");
	/* BlendMode, the mesh's color being d and the paint's being s, both premultiplied */
	private static final String BLEND =
	    "uniform int atl_blend; uniform float4 atl_paint_color; uniform float atl_paint_alpha;\n"
	    + "float4 atl_mix(float4 s, float4 d) {\n"
	    + "	if (atl_blend == 0) return float4(0.);\n"
	    + "	if (atl_blend == 1) return s;\n"
	    + "	if (atl_blend == 2) return d;\n"
	    + "	if (atl_blend == 3) return s + d * (1. - s.a);\n"
	    + "	if (atl_blend == 4) return d + s * (1. - d.a);\n"
	    + "	if (atl_blend == 5) return s * d.a;\n"
	    + "	if (atl_blend == 6) return d * s.a;\n"
	    + "	if (atl_blend == 7) return s * (1. - d.a);\n"
	    + "	if (atl_blend == 8) return d * (1. - s.a);\n"
	    + "	if (atl_blend == 9) return s * d.a + d * (1. - s.a);\n"
	    + "	if (atl_blend == 10) return d * s.a + s * (1. - d.a);\n"
	    + "	if (atl_blend == 11) return s * (1. - d.a) + d * (1. - s.a);\n"
	    + "	if (atl_blend == 12) return min(s + d, float4(1.));\n"
	    + "	if (atl_blend == 14) return s + d - s * d;\n"
	    + "	return s * d;\n"
	    + "}\n";

	private MeshSpecification(Attribute[] attributes, int stride, Varying[] varyings, String vertexShader, String fragmentShader, ColorSpace colorSpace,
	                          int alphaType) {
		this.stride = stride;
		this.attributes = new int[2 * attributes.length];
		StringBuilder vertex = new StringBuilder("struct Attributes {\n"), ins = new StringBuilder(), values = new StringBuilder();
		for (int i = 0; i < attributes.length; i++) {
			String type = TYPES[attributes[i].mType];
			this.attributes[2 * i] = attributes[i].mType;
			this.attributes[2 * i + 1] = attributes[i].mOffset;
			vertex.append(type).append(' ').append(attributes[i].mName).append(";\n");
			ins.append("in ").append(type).append(" atl_in").append(i).append(";\n");
			values.append(i > 0 ? ", " : "").append("atl_in").append(i);
		}
		vertex.append("};\n").append(ins);

		StringBuilder struct = new StringBuilder("struct Varyings {\n"), outs = new StringBuilder(), fragment = new StringBuilder(), copy = new StringBuilder(),
		              varying = new StringBuilder();
		boolean position = false;
		for (int i = 0; i <= varyings.length; i++) {
			if (i == varyings.length && position)
				break;
			String name = i < varyings.length ? varyings[i].mName : "position";
			String type = i < varyings.length ? TYPES[varyings[i].mType] : "float2";
			position |= name.equals("position");
			struct.append(type).append(' ').append(name).append(";\n");
			outs.append("out ").append(type).append(" atl_varying").append(i).append(";\n");
			fragment.append("in ").append(type).append(" atl_varying").append(i).append(";\n");
			copy.append("	atl_varying").append(i).append(" = v.").append(name).append(";\n");
			varying.append(i > 0 ? ", " : "").append("atl_varying").append(i);
		}
		struct.append("};\n");
		vertex.append(struct).append(outs).append(vertexShader);
		this.vertexShader = AgslProgram.of(vertex.toString()).glsl
		    + "\nuniform vec2 atl_size;\nvoid main() {\n	Varyings v = atl_main(Attributes(" + values + "));\n" + copy
		    + "	gl_Position = vec4((v.position - atl_origin) * atl_scale / atl_size * 2. - 1., 0., 1.);\n}\n";

		boolean colored = FRAGMENT_COLOR.matcher(fragmentShader).find();
		boolean linear = colorSpace instanceof ColorSpace.Rgb && ((ColorSpace.Rgb)colorSpace).getEotf().applyAsDouble(0.5) == 0.5;
		String end = BLEND + "float4 main(float2 atl_pixel) {\n	float4 color = float4(0.);\n	float2 place = main(Varyings(" + varying + ")" + (colored ? ", color" : "")
		             + ");\n" + (alphaType == ALPHA_TYPE_OPAQUE ? "	color.a = 1.;\n" : alphaType == ALPHA_TYPE_UNPREMULTIPLIED ? "	color.rgb *= color.a;\n" : "")
		             + (linear ? "	color.rgb = atl_fromLinearSrgb(atl_unpremul(color).rgb) * color.a;\n" : "");
		for (int i = 0; i < 2; i++) {
			String paint = i == 0 ? "atl_paint_color" : "atl_paint.eval(place)";
			programs[i] = AgslProgram.of((i == 0 ? "" : "uniform shader atl_paint;\n") + struct + fragment + fragmentShader + "\n" + end
			                             + "	return " + (colored ? "atl_mix(" + paint + ", color)" : paint) + " * atl_paint_alpha;\n}\n");
		}
	}

	public static MeshSpecification make(Attribute[] attributes, int vertexStride, Varying[] varyings, String vertexShader, String fragmentShader) {
		return make(attributes, vertexStride, varyings, vertexShader, fragmentShader, ColorSpace.get(ColorSpace.Named.SRGB));
	}

	public static MeshSpecification make(Attribute[] attributes, int vertexStride, Varying[] varyings, String vertexShader, String fragmentShader,
	                                     ColorSpace colorSpace) {
		return make(attributes, vertexStride, varyings, vertexShader, fragmentShader, colorSpace, ALPHA_TYPE_PREMULTIPLIED);
	}

	/* the limits of Skia's SkMeshSpecification::Make() */
	public static MeshSpecification make(Attribute[] attributes, int vertexStride, Varying[] varyings, String vertexShader, String fragmentShader,
	                                     ColorSpace colorSpace, int alphaType) {
		if (attributes.length == 0 || attributes.length > 8 || varyings.length > 6 || vertexStride < 1 || vertexStride > 1024 || vertexStride % 4 != 0
		    || vertexShader == null || fragmentShader == null)
			throw new IllegalArgumentException("MeshSpecification construction failed");
		return new MeshSpecification(attributes, vertexStride, varyings, vertexShader, fragmentShader, colorSpace, alphaType);
	}
}
