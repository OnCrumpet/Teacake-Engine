#ifndef ETC2_DECODE_H
#define ETC2_DECODE_H

#include <stddef.h>
#include <stdint.h>

/* The block formats of ETC2 and EAC (OpenGL ES 3.0, appendix C), and what one texel is decoded to */
enum etc2_kind {
	ETC2_RGB,   /* 8 bytes a block, RGBA8 */
	ETC2_RGBA1, /* 8, RGBA8 */
	ETC2_RGBA8, /* 16, RGBA8 */
	EAC_R11,    /* 8, R16 (unsigned) */
	EAC_R11S,   /* 8, R16 (signed) */
	EAC_RG11,   /* 16, R16G16 (unsigned) */
	EAC_RG11S,  /* 16, R16G16 (signed) */
};

static inline unsigned etc2_block_size(enum etc2_kind kind)
{
	return kind == ETC2_RGBA8 || kind == EAC_RG11 || kind == EAC_RG11S ? 16 : 8;
}

static inline unsigned etc2_texel_size(enum etc2_kind kind)
{
	return kind == EAC_R11 || kind == EAC_R11S ? 2 : 4;
}

/* `src_stride` is a row of blocks, `dst_stride` a row of texels, both in bytes */
void etc2_decode(enum etc2_kind kind, const uint8_t *src, size_t src_stride, uint8_t *dst, size_t dst_stride, unsigned width, unsigned height);

#endif
