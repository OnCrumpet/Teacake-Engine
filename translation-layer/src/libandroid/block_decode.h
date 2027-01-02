#ifndef BLOCK_DECODE_H
#define BLOCK_DECODE_H

#include <stddef.h>
#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

#include "etc2_decode.h"

/* a compressed texture format of Android's devices: ASTC (LDR), or ETC2 and EAC */
struct block_format {
	int astc;
	int srgb; /* of ASTC, whose sRGB formats are rounded in another way */
	enum etc2_kind kind; /* of ETC2 */
	unsigned width, height; /* of a block */
};

static inline unsigned block_format_block_size(const struct block_format *format)
{
	return format->astc ? 16 : etc2_block_size(format->kind);
}

/* of the decoded texels: RGBA8, or what enum etc2_kind says */
static inline unsigned block_format_texel_size(const struct block_format *format)
{
	return format->astc ? 4 : etc2_texel_size(format->kind);
}

/* `src_stride` is a row of blocks, `dst_stride` a row of texels, both in bytes; uses all processor cores for big ones */
void block_decode(const struct block_format *format, const uint8_t *src, size_t src_stride, uint8_t *dst, size_t dst_stride, unsigned width, unsigned height);

#ifdef __cplusplus
}
#endif

#endif
