#include <cairo.h>
#include <EGL/egl.h>
#include <EGL/eglext.h>
#define GL_GLES_PROTOTYPES 0
#include <GLES3/gl31.h>
#include <gtk/gtk.h>
#include <stdio.h>
#include <string.h>

#include "../defines.h"
#include "../util.h"

#include "../generated_headers/android_graphics_RuntimeShader.h"

/* RuntimeShader: the program (AgslProgram.java makes it GLSL) runs on the graphics card, or in Mesa's software OpenGL,
 * in a context and a thread of its own, since shaders are drawn in any thread, also in those where the app or GTK has
 * a context. The picture comes back as a GdkTexture in main memory, so that every renderer can draw it. */

#define GL_FUNCTIONS(F) \
	F(BINDATTRIBLOCATION, BindAttribLocation) F(BINDBUFFER, BindBuffer) F(BLENDFUNC, BlendFunc) F(BUFFERDATA, BufferData) F(CLEAR, Clear) \
	F(CLEARCOLOR, ClearColor) F(DISABLE, Disable) F(DISABLEVERTEXATTRIBARRAY, DisableVertexAttribArray) F(DRAWELEMENTS, DrawElements) \
	F(ENABLE, Enable) F(ENABLEVERTEXATTRIBARRAY, EnableVertexAttribArray) F(GENBUFFERS, GenBuffers) F(VERTEXATTRIBPOINTER, VertexAttribPointer) \
	F(ACTIVETEXTURE, ActiveTexture) F(ATTACHSHADER, AttachShader) F(BINDFRAMEBUFFER, BindFramebuffer) F(BINDTEXTURE, BindTexture) \
	F(BINDVERTEXARRAY, BindVertexArray) F(COMPILESHADER, CompileShader) F(CREATEPROGRAM, CreateProgram) F(CREATESHADER, CreateShader) \
	F(DELETESHADER, DeleteShader) F(DRAWARRAYS, DrawArrays) F(FRAMEBUFFERTEXTURE2D, FramebufferTexture2D) F(GENFRAMEBUFFERS, GenFramebuffers) \
	F(GENTEXTURES, GenTextures) F(GENVERTEXARRAYS, GenVertexArrays) F(GETACTIVEUNIFORM, GetActiveUniform) F(GETINTEGERV, GetIntegerv) \
	F(GETPROGRAMINFOLOG, GetProgramInfoLog) F(GETPROGRAMIV, GetProgramiv) F(GETSHADERINFOLOG, GetShaderInfoLog) F(GETSHADERIV, GetShaderiv) \
	F(GETUNIFORMLOCATION, GetUniformLocation) F(LINKPROGRAM, LinkProgram) F(PIXELSTOREI, PixelStorei) F(READPIXELS, ReadPixels) F(SHADERSOURCE, ShaderSource) \
	F(TEXIMAGE2D, TexImage2D) F(TEXPARAMETERI, TexParameteri) F(UNIFORM1FV, Uniform1fv) F(UNIFORM1I, Uniform1i) F(UNIFORM1IV, Uniform1iv) \
	F(UNIFORM2F, Uniform2f) F(UNIFORM2FV, Uniform2fv) F(UNIFORM2IV, Uniform2iv) F(UNIFORM3FV, Uniform3fv) F(UNIFORM3IV, Uniform3iv) \
	F(UNIFORM4F, Uniform4f) F(UNIFORM4FV, Uniform4fv) F(UNIFORM4IV, Uniform4iv) F(UNIFORMMATRIX2FV, UniformMatrix2fv) F(UNIFORMMATRIX3FV, UniformMatrix3fv) \
	F(UNIFORMMATRIX4FV, UniformMatrix4fv) F(USEPROGRAM, UseProgram) F(VIEWPORT, Viewport)

#define DECLARE(type, name) static PFNGL##type##PROC gl##name;
GL_FUNCTIONS(DECLARE)

#define MAX_INPUTS 8

struct uniform {
	char *name;
	float *values; // or integers
	int count;
	gboolean integers;
};

struct input {
	char *name;
	cairo_surface_t *surface;
	float matrix[9]; // by columns
	int tile[2];
	gboolean linear;
};

/* the triangles of android.graphics.Mesh */
struct mesh {
	const char *vertex_shader;
	jint attributes[16]; // type of MeshSpecification, offset
	int attribute_count, stride;
	const void *vertices, *indices;
	int vertex_count, index_count;
	gboolean strip;
};

struct job {
	const struct mesh *mesh; // or NULL for the whole area
	const char *source;
	int width, height;
	float origin[2], scale[2];
	struct uniform *uniforms;
	int uniform_count;
	struct input *inputs;
	int input_count;
	guchar *pixels; // the result
	gboolean done;
};

static GMutex mutex;
static GCond cond;
static struct job *current;
static GThread *thread;
static gboolean failed; // no OpenGL here

static const char *const es_header =
	"#version 310 es\n#extension GL_EXT_shader_implicit_conversions : enable\nprecision highp float;\nprecision highp int;\nprecision highp sampler2D;\n";
static const char *const gl_header = "#version 330\n#extension GL_ARB_shading_language_420pack : enable\n";
static const char *const vertex_source =
	"void main() { gl_Position = vec4(gl_VertexID == 1 ? 3. : -1., gl_VertexID == 2 ? 3. : -1., 0., 1.); }\n";

#define EACH_TYPE(definition) \
	"\n#define T float\n" definition "\n#undef T\n#define T vec2\n" definition "\n#undef T\n#define T vec3\n" definition "\n#undef T\n#define T vec4\n" definition "\n#undef T\n"

/* the functions that AGSL has and GLSL has not. The pixels are cairo's, B G R A in memory */
static const char *const prelude =
	"uniform vec2 atl_origin;\nuniform vec2 atl_scale;\n"
	EACH_TYPE("T atl_saturate(T x) { return clamp(x, 0., 1.); }")
	"vec4 atl_unpremul(vec4 c) { return vec4(c.rgb / max(c.a, 0.0001), c.a); }\n"
	"vec3 atl_toLinearSrgb(vec3 c) { return mix(c / 12.92, pow((c + 0.055) / 1.055, vec3(2.4)), step(0.04045, c)); }\n"
	"vec3 atl_fromLinearSrgb(vec3 c) { return mix(c * 12.92, 1.055 * pow(max(c, 0.), vec3(1. / 2.4)) - 0.055, step(0.0031308, c)); }\n"
	"vec4 atl_eval(sampler2D s, mat3 m, vec4 size, vec2 p) {\n"
	"	vec2 q = (m * vec3(p, 1.)).xy;\n"
	"	if (any(bvec2(size.z > 0. && (q.x < 0. || q.x >= size.x), size.w > 0. && (q.y < 0. || q.y >= size.y)))) return vec4(0.);\n"
	"	return textureLod(s, q / size.xy, 0.).bgra;\n"
	"}\n#line 1\n";
static const char *const postlude =
	"\nout vec4 atl_color;\nvoid main() { atl_color = clamp(atl_main(atl_origin + gl_FragCoord.xy / atl_scale), 0., 1.).bgra; }\n";

static gboolean es;

static GLuint compile(GLenum type, const char *const *parts, int count)
{
	GLuint shader = glCreateShader(type);
	glShaderSource(shader, count, parts, NULL);
	glCompileShader(shader);
	GLint ok = 0;
	glGetShaderiv(shader, GL_COMPILE_STATUS, &ok);
	if (!ok) {
		char log[2048] = "";
		glGetShaderInfoLog(shader, sizeof(log), NULL, log);
		fprintf(stderr, "RuntimeShader: %s\n", log);
	}
	return shader;
}

/* 0 for a program that does not compile */
static GLuint program_for(const struct mesh *mesh, const char *source)
{
	static GHashTable *programs;
	gpointer known;
	if (!programs)
		programs = g_hash_table_new_full(g_str_hash, g_str_equal, g_free, NULL);
	g_autofree char *key = g_strconcat(mesh ? mesh->vertex_shader : "", source, NULL);
	if (g_hash_table_lookup_extended(programs, key, NULL, &known))
		return GPOINTER_TO_UINT(known);
	const char *header = es ? es_header : gl_header;
	GLuint vertex = mesh ? compile(GL_VERTEX_SHADER, (const char *const[]){header, prelude, mesh->vertex_shader}, 3)
	                     : compile(GL_VERTEX_SHADER, (const char *const[]){header, vertex_source}, 2);
	GLuint fragment = compile(GL_FRAGMENT_SHADER, (const char *const[]){header, prelude, source, postlude}, 4);
	GLuint program = glCreateProgram();
	glAttachShader(program, vertex);
	glAttachShader(program, fragment);
	for (int i = 0; mesh && i < mesh->attribute_count; i++) {
		char name[16];
		snprintf(name, sizeof(name), "atl_in%d", i);
		glBindAttribLocation(program, i, name);
	}
	glLinkProgram(program);
	glDeleteShader(vertex);
	glDeleteShader(fragment);
	GLint ok = 0;
	glGetProgramiv(program, GL_LINK_STATUS, &ok);
	if (!ok)
		program = 0;
	g_hash_table_insert(programs, g_steal_pointer(&key), GUINT_TO_POINTER(program));
	return program;
}

static gboolean start(void)
{
	EGLDisplay display = EGL_NO_DISPLAY;
	if (atl_display_info.is_wayland)
		display = eglGetPlatformDisplay(EGL_PLATFORM_WAYLAND_KHR, atl_display_info.wl_display, NULL);
	else if (atl_display_info.is_x11)
		display = eglGetPlatformDisplay(EGL_PLATFORM_X11_KHR, atl_display_info.x11_display, NULL);
	if (display == EGL_NO_DISPLAY || !eglInitialize(display, NULL, NULL))
		return FALSE;
	EGLContext context = EGL_NO_CONTEXT;
	if (eglBindAPI(EGL_OPENGL_API))
		context = eglCreateContext(display, EGL_NO_CONFIG_KHR, EGL_NO_CONTEXT, (const EGLint[]){EGL_CONTEXT_MAJOR_VERSION, 3, EGL_CONTEXT_MINOR_VERSION, 3, EGL_NONE});
	if (context == EGL_NO_CONTEXT && eglBindAPI(EGL_OPENGL_ES_API)) {
		es = TRUE;
		context = eglCreateContext(display, EGL_NO_CONFIG_KHR, EGL_NO_CONTEXT, (const EGLint[]){EGL_CONTEXT_MAJOR_VERSION, 3, EGL_CONTEXT_MINOR_VERSION, 1, EGL_NONE});
	}
	if (context == EGL_NO_CONTEXT || !eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, context))
		return FALSE;
#define LOAD(type, name) if (!(gl##name = (PFNGL##type##PROC)eglGetProcAddress("gl" #name))) return FALSE;
	GL_FUNCTIONS(LOAD)
	GLuint object;
	glGenVertexArrays(1, &object);
	glBindVertexArray(object);
	glGenFramebuffers(1, &object);
	glBindFramebuffer(GL_FRAMEBUFFER, object);
	return TRUE;
}

static void set_uniform(GLuint program, const struct uniform *uniform)
{
	GLint location = glGetUniformLocation(program, uniform->name);
	GLint count = 0;
	if (location < 0) // not used by the program
		return;
	glGetProgramiv(program, GL_ACTIVE_UNIFORMS, &count);
	for (int i = 0; i < count; i++) {
		char name[256];
		GLint size;
		GLenum type;
		glGetActiveUniform(program, i, sizeof(name), NULL, &size, &type, name);
		if (glGetUniformLocation(program, name) != location)
			continue;
		const float *f = uniform->values;
		const GLint *n = (const GLint *)uniform->values;
#define SET(gl_type, integer, components, call) \
		case gl_type: \
			size = MIN(size, uniform->count / (components)); \
			if (uniform->integers == integer && size > 0) \
				call; \
			break;
		switch (type) {
			SET(GL_FLOAT, FALSE, 1, glUniform1fv(location, size, f))
			SET(GL_FLOAT_VEC2, FALSE, 2, glUniform2fv(location, size, f))
			SET(GL_FLOAT_VEC3, FALSE, 3, glUniform3fv(location, size, f))
			SET(GL_FLOAT_VEC4, FALSE, 4, glUniform4fv(location, size, f))
			SET(GL_FLOAT_MAT2, FALSE, 4, glUniformMatrix2fv(location, size, GL_FALSE, f))
			SET(GL_FLOAT_MAT3, FALSE, 9, glUniformMatrix3fv(location, size, GL_FALSE, f))
			SET(GL_FLOAT_MAT4, FALSE, 16, glUniformMatrix4fv(location, size, GL_FALSE, f))
			SET(GL_INT, TRUE, 1, glUniform1iv(location, size, n))
			SET(GL_INT_VEC2, TRUE, 2, glUniform2iv(location, size, n))
			SET(GL_INT_VEC3, TRUE, 3, glUniform3iv(location, size, n))
			SET(GL_INT_VEC4, TRUE, 4, glUniform4iv(location, size, n))
		}
		return;
	}
}

static void set_input(GLuint program, int unit, const struct input *input)
{
	static const GLint wrap[] = {GL_CLAMP_TO_EDGE, GL_REPEAT, GL_MIRRORED_REPEAT, GL_CLAMP_TO_EDGE}; // GskCanvas.tileModeInt()
	static GLuint textures[MAX_INPUTS];
	g_autofree char *matrix = g_strconcat(input->name, "_atl_m", NULL);
	g_autofree char *size = g_strconcat(input->name, "_atl_s", NULL);
	cairo_surface_t *surface = input->surface ? cairo_surface_reference(input->surface) : cairo_image_surface_create(CAIRO_FORMAT_ARGB32, 1, 1);
	int width = cairo_image_surface_get_width(surface), height = cairo_image_surface_get_height(surface);
	if (cairo_image_surface_get_format(surface) != CAIRO_FORMAT_ARGB32) {
		cairo_surface_t *converted = cairo_image_surface_create(CAIRO_FORMAT_ARGB32, width, height);
		cairo_t *cr = cairo_create(converted);
		cairo_set_source_surface(cr, surface, 0, 0);
		cairo_paint(cr);
		cairo_destroy(cr);
		cairo_surface_destroy(surface);
		surface = converted;
	}
	cairo_surface_flush(surface);
	if (!textures[unit])
		glGenTextures(1, &textures[unit]);
	glActiveTexture(GL_TEXTURE0 + unit);
	glBindTexture(GL_TEXTURE_2D, textures[unit]);
	glPixelStorei(GL_UNPACK_ROW_LENGTH, cairo_image_surface_get_stride(surface) / 4);
	glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, cairo_image_surface_get_data(surface));
	glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, input->linear ? GL_LINEAR : GL_NEAREST);
	glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, input->linear ? GL_LINEAR : GL_NEAREST);
	glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, wrap[input->tile[0]]);
	glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, wrap[input->tile[1]]);
	cairo_surface_destroy(surface);
	glUniform1i(glGetUniformLocation(program, input->name), unit);
	glUniformMatrix3fv(glGetUniformLocation(program, matrix), 1, GL_FALSE, input->matrix);
	glUniform4f(glGetUniformLocation(program, size), width, height, input->tile[0] == 3, input->tile[1] == 3);
}

/* each triangle over those before it, as on Android */
static void draw_mesh(const struct mesh *mesh)
{
	static GLuint buffers[2];
	GLenum mode = mesh->strip ? GL_TRIANGLE_STRIP : GL_TRIANGLES;
	if (!buffers[0])
		glGenBuffers(2, buffers);
	glClearColor(0, 0, 0, 0);
	glClear(GL_COLOR_BUFFER_BIT);
	glBindBuffer(GL_ARRAY_BUFFER, buffers[0]);
	glBufferData(GL_ARRAY_BUFFER, (GLsizeiptr)mesh->vertex_count * mesh->stride, mesh->vertices, GL_STREAM_DRAW);
	for (int i = 0; i < mesh->attribute_count; i++) {
		int type = mesh->attributes[2 * i];
		const void *offset = (const void *)(gintptr)mesh->attributes[2 * i + 1];
		if (type == 4) // UBYTE4
			glVertexAttribPointer(i, 4, GL_UNSIGNED_BYTE, GL_TRUE, mesh->stride, offset);
		else
			glVertexAttribPointer(i, type + 1, GL_FLOAT, GL_FALSE, mesh->stride, offset);
		glEnableVertexAttribArray(i);
	}
	glEnable(GL_BLEND);
	glBlendFunc(GL_ONE, GL_ONE_MINUS_SRC_ALPHA);
	if (mesh->indices) {
		glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, buffers[1]);
		glBufferData(GL_ELEMENT_ARRAY_BUFFER, (GLsizeiptr)mesh->index_count * 2, mesh->indices, GL_STREAM_DRAW);
		glDrawElements(mode, mesh->index_count, GL_UNSIGNED_SHORT, NULL);
	} else {
		glDrawArrays(mode, 0, mesh->vertex_count);
	}
	glDisable(GL_BLEND);
	for (int i = 0; i < mesh->attribute_count; i++)
		glDisableVertexAttribArray(i);
}

static void run(struct job *job)
{
	static GLuint target;
	static int target_width, target_height;
	GLuint program = program_for(job->mesh, job->source);
	if (!program)
		return;
	if (!target)
		glGenTextures(1, &target);
	glActiveTexture(GL_TEXTURE0 + MAX_INPUTS);
	glBindTexture(GL_TEXTURE_2D, target);
	if (job->width > target_width || job->height > target_height) {
		target_width = MAX(target_width, job->width);
		target_height = MAX(target_height, job->height);
		glPixelStorei(GL_UNPACK_ROW_LENGTH, 0);
		glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, target_width, target_height, 0, GL_RGBA, GL_UNSIGNED_BYTE, NULL);
		glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
		glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, target, 0);
	}
	glUseProgram(program);
	glUniform2f(glGetUniformLocation(program, "atl_origin"), job->origin[0], job->origin[1]);
	glUniform2f(glGetUniformLocation(program, "atl_scale"), job->scale[0], job->scale[1]);
	for (int i = 0; i < job->uniform_count; i++)
		set_uniform(program, &job->uniforms[i]);
	for (int i = 0; i < job->input_count; i++)
		set_input(program, i, &job->inputs[i]);
	glViewport(0, 0, job->width, job->height);
	if (job->mesh)
		draw_mesh(job->mesh);
	else
		glDrawArrays(GL_TRIANGLES, 0, 3);
	job->pixels = g_try_malloc((gsize)job->width * job->height * 4);
	if (job->pixels)
		glReadPixels(0, 0, job->width, job->height, GL_RGBA, GL_UNSIGNED_BYTE, job->pixels);
}

static gpointer work(gpointer data)
{
	gboolean works = start();
	if (!works)
		fprintf(stderr, "RuntimeShader: no OpenGL 3.3 or OpenGL ES 3.1, the shaders are left out\n");
	g_mutex_lock(&mutex);
	failed = !works;
	while (works) {
		while (!current || current->done)
			g_cond_wait(&cond, &mutex);
		struct job *job = current;
		g_mutex_unlock(&mutex);
		run(job);
		g_mutex_lock(&mutex);
		job->done = TRUE;
		g_cond_broadcast(&cond);
	}
	g_cond_broadcast(&cond);
	g_mutex_unlock(&mutex);
	return NULL;
}

/* the picture of the shader for width x height pixels from the origin on, 0 if it cannot be drawn */
JNIEXPORT jlong JNICALL Java_android_graphics_RuntimeShader_native_1render(JNIEnv *env, jclass class, jstring source, jint width, jint height,
                                                                         jfloat x, jfloat y, jfloat scale_x, jfloat scale_y, jobjectArray names, jobjectArray values,
                                                                         jobjectArray input_names, jlongArray surfaces, jfloatArray matrices, jintArray tiles, jstring vertex_shader, jintArray attributes,
                                                                         jint stride, jobject vertices, jint vertex_count, jobject indices, jint index_count, jint mode)
{
	struct uniform uniforms[(*env)->GetArrayLength(env, names) + 1];
	struct input inputs[MAX_INPUTS] = {0};
	struct job job = {.width = width, .height = height, .origin = {x, y}, .scale = {scale_x, scale_y}, .uniforms = uniforms, .inputs = inputs,
	                  .uniform_count = (*env)->GetArrayLength(env, names), .input_count = MIN((*env)->GetArrayLength(env, input_names), MAX_INPUTS)};
	jclass float_array = (*env)->FindClass(env, "[F");
	for (int i = 0; i < job.uniform_count; i++) {
		jstring name = (*env)->GetObjectArrayElement(env, names, i);
		jarray value = (*env)->GetObjectArrayElement(env, values, i);
		const char *utf = (*env)->GetStringUTFChars(env, name, NULL);
		uniforms[i].name = g_strdup(utf);
		(*env)->ReleaseStringUTFChars(env, name, utf);
		uniforms[i].count = (*env)->GetArrayLength(env, value);
		uniforms[i].values = g_new(float, uniforms[i].count);
		uniforms[i].integers = !(*env)->IsInstanceOf(env, value, float_array);
		if (uniforms[i].integers)
			(*env)->GetIntArrayRegion(env, value, 0, uniforms[i].count, (jint *)uniforms[i].values);
		else
			(*env)->GetFloatArrayRegion(env, value, 0, uniforms[i].count, uniforms[i].values);
		(*env)->DeleteLocalRef(env, name);
		(*env)->DeleteLocalRef(env, value);
	}
	for (int i = 0; i < job.input_count; i++) {
		jstring name = (*env)->GetObjectArrayElement(env, input_names, i);
		const char *utf = (*env)->GetStringUTFChars(env, name, NULL);
		jlong surface;
		jint tile[3];
		inputs[i].name = g_strdup(utf);
		(*env)->ReleaseStringUTFChars(env, name, utf);
		(*env)->DeleteLocalRef(env, name);
		(*env)->GetLongArrayRegion(env, surfaces, i, 1, &surface);
		(*env)->GetFloatArrayRegion(env, matrices, 9 * i, 9, inputs[i].matrix);
		(*env)->GetIntArrayRegion(env, tiles, 3 * i, 3, tile);
		inputs[i].surface = _PTR(surface);
		inputs[i].tile[0] = tile[0];
		inputs[i].tile[1] = tile[1];
		inputs[i].linear = tile[2];
	}
	const char *utf = (*env)->GetStringUTFChars(env, source, NULL);
	job.source = utf;
	struct mesh mesh = {.stride = stride, .vertex_count = vertex_count, .index_count = index_count, .strip = mode};
	if (vertex_shader) {
		mesh.vertex_shader = (*env)->GetStringUTFChars(env, vertex_shader, NULL);
		mesh.attribute_count = MIN((*env)->GetArrayLength(env, attributes) / 2, 8);
		(*env)->GetIntArrayRegion(env, attributes, 0, 2 * mesh.attribute_count, mesh.attributes);
		mesh.vertices = (*env)->GetDirectBufferAddress(env, vertices);
		mesh.indices = indices ? (*env)->GetDirectBufferAddress(env, indices) : NULL;
		job.mesh = &mesh;
	}

	g_mutex_lock(&mutex);
	if (!thread)
		thread = g_thread_new("RuntimeShader", work, NULL);
	while (current && !failed) // another thread's
		g_cond_wait(&cond, &mutex);
	if (!failed) {
		current = &job;
		g_cond_broadcast(&cond);
		while (!job.done && !failed)
			g_cond_wait(&cond, &mutex);
		current = NULL;
		g_cond_broadcast(&cond);
	}
	g_mutex_unlock(&mutex);

	(*env)->ReleaseStringUTFChars(env, source, utf);
	if (vertex_shader)
		(*env)->ReleaseStringUTFChars(env, vertex_shader, mesh.vertex_shader);
	for (int i = 0; i < job.uniform_count; i++) {
		g_free(uniforms[i].name);
		g_free(uniforms[i].values);
	}
	for (int i = 0; i < job.input_count; i++)
		g_free(inputs[i].name);
	if (!job.pixels)
		return 0;
	g_autoptr(GBytes) bytes = g_bytes_new_take(job.pixels, (gsize)width * height * 4);
	return _INTPTR(gdk_memory_texture_new(width, height, GDK_MEMORY_B8G8R8A8_PREMULTIPLIED, bytes, (gsize)width * 4));
}
