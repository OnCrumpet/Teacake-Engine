/* GL_OES_draw_texture for apps (old SDL games, as Meritous): Mesa draws these rectangles with the colour that was
 * current at the last call that made it look, so a glColor4f() just before counts for nothing and the picture may stay
 * black. Asking for the current colour makes it look. */
#include <EGL/egl.h>
#include <GL/gl.h>

static void (*function(const char *name))(void)
{
	GLfloat color[4];
	glGetFloatv(GL_CURRENT_COLOR, color);
	return eglGetProcAddress(name);
}

#define DRAW_TEX(suffix, type) \
	void bionic_glDrawTex##suffix##OES(type x, type y, type z, type width, type height) \
	{ \
		void (*draw)(type, type, type, type, type) = (void *)function("glDrawTex" #suffix "OES"); \
		if (draw) \
			draw(x, y, z, width, height); \
	} \
	void bionic_glDrawTex##suffix##vOES(const type *coords) \
	{ \
		void (*draw)(const type *) = (void *)function("glDrawTex" #suffix "vOES"); \
		if (draw) \
			draw(coords); \
	}

DRAW_TEX(s, GLshort)
DRAW_TEX(i, GLint)
DRAW_TEX(x, GLint)
DRAW_TEX(f, GLfloat)
