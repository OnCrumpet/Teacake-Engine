package android.atl;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * The source of an android.graphics.RuntimeShader (AGSL, Skia's shading language) as GLSL, which
 * RuntimeShader.c compiles and runs. The two languages differ in the names of the types, in the input shaders with
 * their eval(), and in words that only GLSL reserves.
 */
public class AgslProgram {

	/* the uniforms of an input shader NAME, besides its sampler NAME */
	public static final String MATRIX = "_atl_m"; // from the shader's coordinates to the pixels of the input
	public static final String SIZE = "_atl_s";   // width, height, 1 where nothing is drawn outside (TileMode.DECAL) in x, y

	private static final Pattern TOKEN = Pattern.compile("//[^\\n]*|/\\*.*?\\*/|[A-Za-z_]\\w*|\\.?\\d[\\w.]*(?:(?<=[eE])[+-]\\d+)?|\\s+|.", Pattern.DOTALL);

	private static final HashMap<String, String> TYPES = new HashMap<>();
	static {
		for (String[] type : new String[][] {{"float", "float", "vec", "mat"}, {"half", "float", "vec", "mat"}, {"int", "int", "ivec", null},
		                                     {"short", "int", "ivec", null}, {"uint", "uint", "uvec", null}, {"ushort", "uint", "uvec", null}, {"bool", "bool", "bvec", null}}) {
			TYPES.put(type[0], type[1]);
			for (int i = 2; i <= 4; i++) {
				TYPES.put(type[0] + i, type[2] + i);
				if (type[3] != null)
					for (int j = 2; j <= 4; j++)
						TYPES.put(type[0] + i + "x" + j, type[3] + i + "x" + j);
			}
		}
	}

	/* words of GLSL that are plain names in AGSL */
	private static final HashSet<String> RESERVED = new HashSet<>(Arrays.asList(
	    "input", "output", "sample", "texture", "filter", "common", "partition", "active", "buffer", "shared", "patch", "resource",
	    "coherent", "volatile", "restrict", "readonly", "writeonly", "subroutine", "centroid", "flat", "smooth", "precise", "varying",
	    "attribute", "superp", "fixed", "packed", "cast", "namespace", "using", "sizeof", "template", "this", "noperspective", "union",
	    "enum", "typedef", "class", "external", "interface", "long", "double", "unsigned", "goto", "inline", "noinline", "public",
	    "static", "extern", "asm", "hvec2", "hvec3", "hvec4", "fvec2", "fvec3", "fvec4", "dvec2", "dvec3", "dvec4", "row_major", "main"));

	/* functions of AGSL that GLSL has not; RuntimeShader.c defines them, unless the shader has one of that name */
	private static final String[] FUNCTIONS = {"saturate", "unpremul", "toLinearSrgb", "fromLinearSrgb"};

	private static final HashMap<String, AgslProgram> programs = new HashMap<>();

	public final String glsl;
	/* the input shaders */
	public final String[] inputs;

	public static synchronized AgslProgram of(String agsl) {
		AgslProgram program = programs.get(agsl);
		if (program == null)
			programs.put(agsl, program = new AgslProgram(agsl));
		return program;
	}

	/* the name of a uniform in the GLSL source */
	public static String rename(String name) {
		return RESERVED.contains(name) ? "atl_" + name : name;
	}

	private AgslProgram(String agsl) {
		ArrayList<String> tokens = new ArrayList<>(); // without comments, white space is one blank or line end
		agsl = separateOverloads(agsl);
		Matcher matcher = TOKEN.matcher(agsl);
		while (matcher.find()) {
			String token = matcher.group();
			if (token.startsWith("//") || token.startsWith("/*") || token.trim().isEmpty())
				token = token.indexOf('\n') >= 0 ? "\n" : " ";
			tokens.add(token);
		}
		HashSet<String> functions = new HashSet<>();
		for (String function : FUNCTIONS)
			if (!Pattern.compile("(float|half|vec)\\d?\\s+" + function + "\\s*\\(").matcher(agsl).find())
				functions.add(function);
		StringBuilder out = new StringBuilder();
		ArrayList<String> shaders = new ArrayList<>();
		String last = ""; // the token before, without white space
		for (int i = 0; i < tokens.size(); i++) {
			String token = tokens.get(i);
			if (token.equals("layout")) { // layout(color): the value is converted when it is set
				while (i < tokens.size() && !tokens.get(i).equals(")"))
					i++;
				continue;
			}
			if (last.equals("uniform") && token.equals("shader")) {
				int name = next(tokens, i);
				String shader = rename(tokens.get(name));
				shaders.add(shader);
				out.append("sampler2D ").append(shader).append("; uniform mat3 ").append(shader).append(MATRIX).append("; uniform vec4 ").append(shader).append(SIZE)
				    .append("; vec4 ").append(shader).append("_eval(vec2 p) { return atl_eval(").append(shader).append(", ").append(shader).append(MATRIX)
				    .append(", ").append(shader).append(SIZE).append(", p); }");
				i = next(tokens, name); // the semicolon
				last = ";";
				continue;
			}
			if (last.equals(".")) {
				if (token.equals("eval")) {
					out.setLength(out.lastIndexOf("."));
					token = "_eval";
				} else if (CONSTANT_SWIZZLE.matcher(token).matches()) {
					int dot = out.lastIndexOf("."), start = operandStart(out, dot);
					String operand = out.substring(start, dot).trim();
					out.setLength(start);
					token = swizzle(operand, token);
				}
			} else if (TYPES.containsKey(token)) {
				token = TYPES.get(token);
			} else {
				token = functions.contains(token) ? "atl_" + token : rename(token);
			}
			out.append(token);
			if (!token.trim().isEmpty())
				last = token;
		}
		glsl = out.toString();
		inputs = shaders.toArray(new String[0]);
	}

	private static final Pattern FUNCTION = Pattern.compile("\\b\\w+\\s+(\\w+)\\s*\\(([^()]*)\\)\\s*\\{");

	/* Functions that differ only in half and float would be the same in GLSL, which has no half. The ones with half get
	 * another name, and so do their calls: those with an argument that was declared as half. */
	private static String separateOverloads(String agsl) {
		if (!agsl.contains("half"))
			return agsl;
		HashMap<String, HashSet<String>> signatures = new HashMap<>();
		HashSet<String> names = new HashSet<>();
		Matcher function = FUNCTION.matcher(agsl);
		while (function.find()) {
			StringBuilder types = new StringBuilder();
			for (String parameter : function.group(2).split(",")) {
				Matcher type = HALF_OR_FLOAT.matcher(parameter);
				types.append(type.find() ? type.group() : parameter).append(',');
			}
			String key = function.group(1) + "(" + types.toString().replace("half", "float");
			if (!signatures.containsKey(key))
				signatures.put(key, new HashSet<String>());
			signatures.get(key).add(types.toString());
			if (signatures.get(key).size() > 1)
				names.add(function.group(1));
		}
		for (String name : names) {
			StringBuilder out = new StringBuilder();
			Matcher use = Pattern.compile("\\b" + name + "\\s*\\(").matcher(agsl);
			int done = 0;
			while (use.find()) {
				int end = use.end();
				for (int depth = 1; end < agsl.length() && depth > 0; end++)
					depth += agsl.charAt(end) == '(' ? 1 : agsl.charAt(end) == ')' ? -1 : 0;
				boolean half = false;
				Matcher word = WORD.matcher(agsl.substring(use.end(), end));
				while (!half && word.find())
					half = word.group().startsWith("half") || Pattern.compile("\\bhalf[234]?\\s+" + word.group() + "\\b").matcher(agsl).find();
				out.append(agsl, done, use.start()).append(name).append(half ? "_atl_half(" : "(");
				done = use.end();
			}
			agsl = out.append(agsl, done, agsl.length()).toString();
		}
		return agsl;
	}

	private static final Pattern HALF_OR_FLOAT = Pattern.compile("\\b(half|float)[x234]*\\b");
	private static final Pattern WORD = Pattern.compile("[A-Za-z_]\\w*");

	/* color.rgb1: a vector with constants among the components */
	private static final Pattern CONSTANT_SWIZZLE = Pattern.compile("(?=.*[01])[xyzwrgbastpq01]{1,4}");

	private static String swizzle(String operand, String mask) {
		StringBuilder out = new StringBuilder(mask.length() > 1 ? "vec" + mask.length() : "float").append('(');
		for (int i = 0; i < mask.length(); i++)
			out.append(i > 0 ? ", " : "").append(mask.charAt(i) <= '1' ? mask.charAt(i) + "." : operand + "." + mask.charAt(i));
		return out.append(')').toString();
	}

	/* where the expression that ends before the point begins: names, calls and [] with points between them */
	private static int operandStart(CharSequence out, int end) {
		int i = end;
		while (true) {
			while (i > 0 && out.charAt(i - 1) <= ' ')
				i--;
			while (i > 0 && (out.charAt(i - 1) == ')' || out.charAt(i - 1) == ']')) {
				int depth = 0;
				do {
					char c = out.charAt(--i);
					depth += c == ')' || c == ']' ? 1 : c == '(' || c == '[' ? -1 : 0;
				} while (i > 0 && depth > 0);
			}
			while (i > 0 && Character.isJavaIdentifierPart(out.charAt(i - 1)))
				i--;
			if (i == 0 || out.charAt(i - 1) != '.')
				return i;
			i--;
		}
	}

	private static int next(ArrayList<String> tokens, int i) {
		do {
			i++;
		} while (i < tokens.size() - 1 && tokens.get(i).trim().isEmpty());
		return Math.min(i, tokens.size() - 1);
	}
}
