/*
 * Decoder for ETC2 and EAC textures, for the graphics cards of PCs, which can't read them (vulkan_textures.c).
 * Written from the format's description: OpenGL ES 3.0, appendix C / Khronos Data Format Specification 1.3, chapters
 * 21 and 22. Pixels of a block are numbered column by column.
 */

#include <string.h>

#include "etc2_decode.h"

static const uint8_t color_modifiers[8][2] = {{2, 8}, {5, 17}, {9, 29}, {13, 42}, {18, 60}, {24, 80}, {33, 106}, {47, 183}};
static const uint8_t distances[8] = {3, 6, 11, 16, 23, 32, 41, 64};
static const int8_t eac_modifiers[16][8] = {
	{-3, -6, -9, -15, 2, 5, 8, 14},
	{-3, -7, -10, -13, 2, 6, 9, 12},
	{-2, -5, -8, -13, 1, 4, 7, 12},
	{-2, -4, -6, -13, 1, 3, 5, 12},
	{-3, -6, -8, -12, 2, 5, 7, 11},
	{-3, -7, -9, -11, 2, 6, 8, 10},
	{-4, -7, -8, -11, 3, 6, 7, 10},
	{-3, -5, -8, -11, 2, 4, 7, 10},
	{-2, -6, -8, -10, 1, 5, 7, 9},
	{-2, -5, -8, -10, 1, 4, 7, 9},
	{-2, -4, -8, -10, 1, 3, 7, 9},
	{-2, -5, -7, -10, 1, 4, 6, 9},
	{-3, -4, -7, -10, 2, 3, 6, 9},
	{-1, -2, -3, -10, 0, 1, 2, 9},
	{-4, -6, -8, -9, 3, 5, 7, 8},
	{-3, -5, -7, -9, 2, 4, 6, 8},
};

static inline int clamp(int value, int low, int high)
{
	return value < low ? low : value > high ? high : value;
}

static inline void set_color(uint8_t out[4], const int color[3], int offset)
{
	for (int i = 0; i < 3; i++)
		out[i] = clamp(color[i] + offset, 0, 255);
	out[3] = 255;
}

static void decode_planar(const uint8_t *b, uint8_t out[16][4])
{
	int o[3] = {(b[0] >> 1) & 63, (b[0] & 1) << 6 | ((b[1] >> 1) & 63), (b[1] & 1) << 5 | (b[2] & 0x18) | (b[2] & 3) << 1 | b[3] >> 7};
	int h[3] = {(b[3] & 0x7c) >> 1 | (b[3] & 1), b[4] >> 1, (b[4] & 1) << 5 | b[5] >> 3};
	int v[3] = {(b[5] & 7) << 3 | b[6] >> 5, (b[6] & 31) << 2 | b[7] >> 6, b[7] & 63};
	for (int i = 0; i < 3; i++) {
		if (i == 1) {
			o[i] = o[i] << 1 | o[i] >> 6;
			h[i] = h[i] << 1 | h[i] >> 6;
			v[i] = v[i] << 1 | v[i] >> 6;
		} else {
			o[i] = o[i] << 2 | o[i] >> 4;
			h[i] = h[i] << 2 | h[i] >> 4;
			v[i] = v[i] << 2 | v[i] >> 4;
		}
	}
	for (int k = 0; k < 16; k++) {
		int x = k >> 2, y = k & 3;
		for (int i = 0; i < 3; i++)
			out[k][i] = clamp((x * (h[i] - o[i]) + y * (v[i] - o[i]) + 4 * o[i] + 2) >> 2, 0, 255);
		out[k][3] = 255;
	}
}

static void decode_color(const uint8_t *b, int punchthrough, uint8_t out[16][4])
{
	uint8_t paint[2][4][4]; /* for each half of the block */
	int second_half = 0;    /* bit k: pixel k belongs to the second half */
	int opaque = !punchthrough || (b[3] & 2);
	int c1[3], c2[3];
	int mode = 0; /* 1: T, 2: H */

	if (!punchthrough && !(b[3] & 2)) {
		for (int i = 0; i < 3; i++) {
			c1[i] = (b[i] >> 4) * 17;
			c2[i] = (b[i] & 15) * 17;
		}
	} else {
		int second[3];
		for (int i = 0; i < 3; i++) {
			c1[i] = b[i] >> 3;
			second[i] = c1[i] + ((b[i] & 7) ^ 4) - 4;
		}
		if (second[0] & ~31) {
			mode = 1;
		} else if (second[1] & ~31) {
			mode = 2;
		} else if (second[2] & ~31) {
			decode_planar(b, out);
			return;
		} else {
			for (int i = 0; i < 3; i++) {
				c1[i] = c1[i] << 3 | c1[i] >> 2;
				c2[i] = second[i] << 3 | second[i] >> 2;
			}
		}
	}

	if (mode == 1) {
		int first[3] = {((b[0] >> 1) & 12) | (b[0] & 3), b[1] >> 4, b[1] & 15};
		int second[3] = {b[2] >> 4, b[2] & 15, b[3] >> 4};
		int distance = distances[((b[3] >> 1) & 6) | (b[3] & 1)];
		for (int i = 0; i < 3; i++) {
			c1[i] = first[i] * 17;
			c2[i] = second[i] * 17;
		}
		set_color(paint[0][0], c1, 0);
		set_color(paint[0][1], c2, distance);
		set_color(paint[0][2], c2, 0);
		set_color(paint[0][3], c2, -distance);
	} else if (mode == 2) {
		int first[3] = {(b[0] >> 3) & 15, (b[0] & 7) << 1 | ((b[1] >> 4) & 1), (b[1] & 8) | (b[1] & 3) << 1 | b[2] >> 7};
		int second[3] = {(b[2] >> 3) & 15, (b[2] & 7) << 1 | b[3] >> 7, (b[3] >> 3) & 15};
		int order = (first[0] << 8 | first[1] << 4 | first[2]) >= (second[0] << 8 | second[1] << 4 | second[2]);
		int distance = distances[(b[3] & 4) | (b[3] & 1) << 1 | order];
		for (int i = 0; i < 3; i++) {
			c1[i] = first[i] * 17;
			c2[i] = second[i] * 17;
		}
		set_color(paint[0][0], c1, distance);
		set_color(paint[0][1], c1, -distance);
		set_color(paint[0][2], c2, distance);
		set_color(paint[0][3], c2, -distance);
	} else {
		const uint8_t *m[2] = {color_modifiers[b[3] >> 5], color_modifiers[(b[3] >> 2) & 7]};
		const int *colors[2] = {c1, c2};
		second_half = b[3] & 1 ? 0xcccc : 0xff00;
		for (int half = 0; half < 2; half++) {
			set_color(paint[half][0], colors[half], opaque ? m[half][0] : 0);
			set_color(paint[half][1], colors[half], m[half][1]);
			set_color(paint[half][2], colors[half], -m[half][0]);
			set_color(paint[half][3], colors[half], -m[half][1]);
		}
	}
	if (!opaque) {
		memset(paint[0][2], 0, 4);
		memset(paint[1][2], 0, 4);
	}

	unsigned high = b[4] << 8 | b[5], low = b[6] << 8 | b[7];
	for (int k = 0; k < 16; k++)
		memcpy(out[k], paint[(second_half >> k) & 1][((high >> k) & 1) << 1 | ((low >> k) & 1)], 4);
}

static inline uint64_t eac_indices(const uint8_t *b)
{
	return (uint64_t)b[2] << 40 | (uint64_t)b[3] << 32 | (uint64_t)b[4] << 24 | b[5] << 16 | b[6] << 8 | b[7];
}

static void decode_alpha(const uint8_t *b, uint8_t out[16][4])
{
	const int8_t *modifiers = eac_modifiers[b[1] & 15];
	uint64_t indices = eac_indices(b);
	for (int k = 0; k < 16; k++)
		out[k][3] = clamp(b[0] + modifiers[(indices >> (45 - 3 * k)) & 7] * (b[1] >> 4), 0, 255);
}

/* one channel with 11 bits, as 16 bits a texel */
static void decode_r11(const uint8_t *b, int is_signed, uint16_t *out, int step)
{
	const int8_t *modifiers = eac_modifiers[b[1] & 15];
	uint64_t indices = eac_indices(b);
	int multiplier = b[1] >> 4 ? (b[1] >> 4) * 8 : 1;
	for (int k = 0; k < 16; k++) {
		int offset = modifiers[(indices >> (45 - 3 * k)) & 7] * multiplier;
		if (is_signed) {
			int value = clamp((b[0] == 0x80 ? -127 : (int8_t)b[0]) * 8 + offset, -1023, 1023);
			int size = value < 0 ? -value : value;
			size = size << 5 | size >> 5;
			out[k * step] = (uint16_t)(int16_t)(value < 0 ? -size : size);
		} else {
			int value = clamp(b[0] * 8 + 4 + offset, 0, 2047);
			out[k * step] = value << 5 | value >> 6;
		}
	}
}

void etc2_decode(enum etc2_kind kind, const uint8_t *src, size_t src_stride, uint8_t *dst, size_t dst_stride, unsigned width, unsigned height)
{
	unsigned block_size = etc2_block_size(kind), texel_size = etc2_texel_size(kind);
	for (unsigned y = 0; y < height; y += 4, src += src_stride, dst += 4 * dst_stride) {
		const uint8_t *block = src;
		unsigned rows = height - y < 4 ? height - y : 4;
		for (unsigned x = 0; x < width; x += 4, block += block_size) {
			union {
				uint8_t rgba[16][4];
				uint16_t r[16];
				uint16_t rg[16][2];
			} texels;
			unsigned columns = width - x < 4 ? width - x : 4;
			switch (kind) {
				case ETC2_RGB:
				case ETC2_RGBA1:
					decode_color(block, kind == ETC2_RGBA1, texels.rgba);
					break;
				case ETC2_RGBA8:
					decode_color(block + 8, 0, texels.rgba);
					decode_alpha(block, texels.rgba);
					break;
				case EAC_R11:
				case EAC_R11S:
					decode_r11(block, kind == EAC_R11S, texels.r, 1);
					break;
				case EAC_RG11:
				case EAC_RG11S:
					decode_r11(block, kind == EAC_RG11S, texels.rg[0], 2);
					decode_r11(block + 8, kind == EAC_RG11S, texels.rg[0] + 1, 2);
					break;
			}
			for (unsigned row = 0; row < rows; row++) {
				uint8_t *out = dst + row * dst_stride + x * texel_size;
				for (unsigned column = 0; column < columns; column++) {
					if (texel_size == 4)
						memcpy(out + column * 4, texels.rgba[column * 4 + row], 4);
					else
						memcpy(out + column * 2, &texels.r[column * 4 + row], 2);
				}
			}
		}
	}
}
