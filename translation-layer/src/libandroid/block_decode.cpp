/* Decodes compressed textures on all processor cores (block_decode.h). A game loads hundreds of them at once. */

#include <stdio.h>
#include <string.h>

#include <glib.h>

#include "../astcenc/astcenc.h"
#include "block_decode.h"

/* a thread gets at least about this many texels, which take it a millisecond or two */
#define TEXELS_PER_PIECE (64 * 1024)

/* astcenc's tables for a block size, and what one thread needs beside them. They are kept: making them takes as long
 * as a small texture. */
struct astc_tables {
	astcenc_context *shared;
	GSList *idle; /* of astcenc_context, one for each thread at work */
};
static GMutex tables_lock;
static struct astc_tables tables[13][13][2]; /* by width and height of a block, and sRGB */

static astcenc_context *take_context(const struct block_format *format)
{
	struct astc_tables *t = &tables[format->width][format->height][format->srgb ? 1 : 0];
	astcenc_context *context = NULL;
	g_mutex_lock(&tables_lock);
	if (!t->shared) {
		astcenc_config config;
		astcenc_error error = astcenc_config_init(format->srgb ? ASTCENC_PRF_LDR_SRGB : ASTCENC_PRF_LDR, format->width, format->height, 1, ASTCENC_PRE_FASTEST, ASTCENC_FLG_DECOMPRESS_ONLY, &config);
		if (error == ASTCENC_SUCCESS)
			error = astcenc_context_alloc(&config, 1, &t->shared, NULL);
		if (error != ASTCENC_SUCCESS) {
			fprintf(stderr, "ASTC textures with %ux%u blocks can't be decoded: %s\n", format->width, format->height, astcenc_get_error_string(error));
			t->shared = NULL;
		}
	}
	if (t->idle) {
		context = (astcenc_context *)t->idle->data;
		t->idle = g_slist_delete_link(t->idle, t->idle);
	} else if (t->shared && astcenc_context_alloc(NULL, 1, &context, t->shared) != ASTCENC_SUCCESS) {
		context = NULL;
	}
	g_mutex_unlock(&tables_lock);
	return context;
}

static void give_context(const struct block_format *format, astcenc_context *context)
{
	struct astc_tables *t = &tables[format->width][format->height][format->srgb ? 1 : 0];
	g_mutex_lock(&tables_lock);
	t->idle = g_slist_prepend(t->idle, context);
	g_mutex_unlock(&tables_lock);
}

static void astc_decode(const struct block_format *format, const uint8_t *src, size_t src_stride, uint8_t *dst, size_t dst_stride, unsigned width, unsigned height)
{
	static const astcenc_swizzle swizzle = {ASTCENC_SWZ_R, ASTCENC_SWZ_G, ASTCENC_SWZ_B, ASTCENC_SWZ_A};
	size_t row = (size_t)((width + format->width - 1) / format->width) * 16;
	astcenc_context *context = take_context(format);
	if (!context) {
		for (unsigned y = 0; y < height; y++)
			memset(dst + y * dst_stride, 0, (size_t)width * 4);
		return;
	}
	/* astcenc takes rows that follow each other, both of blocks and of texels */
	unsigned at_once = src_stride == row && dst_stride == (size_t)width * 4 ? height : format->height;
	uint8_t *texels = dst_stride == (size_t)width * 4 ? NULL : (uint8_t *)g_malloc((size_t)width * 4 * format->height);
	for (unsigned y = 0; y < height; y += at_once) {
		unsigned rows = MIN(at_once, height - y);
		void *out = texels ? texels : dst + y * dst_stride;
		astcenc_image image = {width, rows, 1, ASTCENC_TYPE_U8, &out};
		astcenc_decompress_image(context, src + y / format->height * src_stride, row * ((rows + format->height - 1) / format->height), &image, &swizzle, 0);
		astcenc_decompress_reset(context);
		for (unsigned i = 0; i < rows && texels; i++)
			memcpy(dst + (y + i) * dst_stride, texels + (size_t)i * width * 4, (size_t)width * 4);
	}
	g_free(texels);
	give_context(format, context);
}

struct job {
	const struct block_format *format;
	const uint8_t *src;
	size_t src_stride;
	uint8_t *dst;
	size_t dst_stride;
	unsigned width, height;
	unsigned piece; /* texel rows, whole blocks */
	gint next; /* piece */
	GMutex lock;
	GCond finished;
	unsigned helpers;
};

static void work(struct job *job)
{
	for (;;) {
		unsigned y = (unsigned)g_atomic_int_add(&job->next, 1) * job->piece;
		if (y >= job->height)
			return;
		const uint8_t *src = job->src + y / job->format->height * job->src_stride;
		uint8_t *dst = job->dst + y * job->dst_stride;
		unsigned height = MIN(job->piece, job->height - y);
		if (job->format->astc)
			astc_decode(job->format, src, job->src_stride, dst, job->dst_stride, job->width, height);
		else
			etc2_decode(job->format->kind, src, job->src_stride, dst, job->dst_stride, job->width, height);
	}
}

static void help(gpointer data, gpointer user_data)
{
	struct job *job = (struct job *)data;
	work(job);
	g_mutex_lock(&job->lock);
	if (!--job->helpers)
		g_cond_signal(&job->finished);
	g_mutex_unlock(&job->lock);
}

void block_decode(const struct block_format *format, const uint8_t *src, size_t src_stride, uint8_t *dst, size_t dst_stride, unsigned width, unsigned height)
{
	static GThreadPool *pool;
	struct job job = {};
	job.format = format;
	job.src = src;
	job.src_stride = src_stride;
	job.dst = dst;
	job.dst_stride = dst_stride;
	job.width = width;
	job.height = height;
	unsigned rows = MAX(TEXELS_PER_PIECE / width, 1);
	job.piece = (rows + format->height - 1) / format->height * format->height;
	unsigned threads = MIN(g_get_num_processors(), (height + job.piece - 1) / job.piece);
	if (threads <= 1) {
		work(&job);
		return;
	}
	if (g_once_init_enter(&pool))
		g_once_init_leave(&pool, g_thread_pool_new(help, NULL, g_get_num_processors(), FALSE, NULL));
	g_mutex_init(&job.lock);
	g_cond_init(&job.finished);
	job.helpers = threads - 1;
	for (unsigned i = 1; i < threads; i++)
		g_thread_pool_push(pool, &job, NULL);
	work(&job);
	g_mutex_lock(&job.lock);
	while (job.helpers)
		g_cond_wait(&job.finished, &job.lock);
	g_mutex_unlock(&job.lock);
	g_mutex_clear(&job.lock);
	g_cond_clear(&job.finished);
}
