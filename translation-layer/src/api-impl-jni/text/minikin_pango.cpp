/* The lower half of Android's text measuring, for which Android has its own fonts and Skia: fonts as Pango and fontconfig
 * find them, and a word shaped with HarfBuzz. Everything above it is Android's own code (external/minikin). */

#include "minikin_pango.h"

#include <hb-ot.h>
#include <pango/pangocairo.h>
#include <unicode/uchar.h>

#include <algorithm>
#include <atomic>

#include "FeatureFlags.h"
#include "LayoutContext.h"
#include "minikin/Hyphenator.h"
#include "minikin/LayoutCache.h"
#include "minikin/LayoutCore.h"

namespace minikin {

static float px(int pango_units)
{
	return (float)pango_units / PANGO_SCALE;
}

/* ---- fonts ---- */

Font::Font(PangoFont *font) : mFont(font)
{
	/* from the HarfBuzz font, which has the size that the text is laid out at also for a font of bitmaps (emoji) */
	hb_font_extents_t extents;
	if (hb_font_get_h_extents(pango_font_get_hb_font(font), &extents))
		mExtent = MinikinExtent(-px(extents.ascender), -px(extents.descender));
}

bool Font::isColor(uint32_t glyph) const
{
	hb_face_t *face = hb_font_get_face(pango_font_get_hb_font(mFont));
	if (mColor < 0)
		mColor = hb_ot_color_has_png(face) || hb_ot_color_has_svg(face) ? 2 : hb_ot_color_has_layers(face) || hb_ot_color_has_paint(face) ? 1 : 0;
	return mColor == 2 || (mColor == 1 && (hb_ot_color_glyph_get_layers(face, glyph, 0, nullptr, nullptr) || hb_ot_color_glyph_has_paint(face, glyph)));
}

Font::~Font()
{
	g_object_unref(mFont);
}

static uint32_t next_collection_id()
{
	static std::atomic<uint32_t> next{1};
	return next++;
}

FontCollection::FontCollection(PangoContext *context, const PangoFontDescription *desc)
    : mId(next_collection_id()), mContext((PangoContext *)g_object_ref(context)),
      /* Pango takes what the description leaves open, as the family, from the context for a PangoLayout only */
      mDesc(pango_font_description_copy(pango_context_get_font_description(context)))
{
	pango_font_description_merge(mDesc, desc, TRUE);
}

FontCollection::~FontCollection()
{
	pango_font_description_free(mDesc);
	g_object_unref(mContext);
}

std::shared_ptr<Font> FontCollection::fontFor(PangoFont *font)
{
	std::shared_ptr<Font> &entry = mFonts[font];
	if (!entry)
		entry = std::make_shared<Font>((PangoFont *)g_object_ref(font));
	return entry;
}

const std::shared_ptr<Font> &FontCollection::primary()
{
	if (!mLoaded) {
		mLoaded = true;
		PangoFont *font = pango_context_load_font(mContext, mDesc);
		if (font) {
			mPrimary = fontFor(font);
			g_object_unref(font);
		}
	}
	return mPrimary;
}

/* the collection of this thread for the description */
static const std::shared_ptr<FontCollection> &collection_for(PangoContext *context, const PangoFontDescription *desc)
{
	struct Entry {
		guint serial;
		std::shared_ptr<FontCollection> collection;
	};
	struct Key {
		PangoContext *context;
		PangoFontDescription *desc;
	};
	struct Hash {
		size_t operator()(const Key &k) const { return pango_font_description_hash(k.desc) ^ (uintptr_t)k.context; }
	};
	struct Equal {
		bool operator()(const Key &a, const Key &b) const { return a.context == b.context && pango_font_description_equal(a.desc, b.desc); }
	};
	struct Table : std::unordered_map<Key, Entry, Hash, Equal> {
		void drop()
		{
			for (auto &e : *this)
				pango_font_description_free(e.first.desc);
			clear();
		}
		~Table() { drop(); }
	};
	static constexpr size_t MAX_COLLECTIONS = 200; /* a text that grows in an animation has a size for each frame */
	static thread_local Table table;

	guint serial = pango_context_get_serial(context); /* changes with the fonts */
	auto it = table.find({context, (PangoFontDescription *)desc});
	if (it != table.end()) {
		if (it->second.serial != serial)
			it->second = {serial, std::make_shared<FontCollection>(context, desc)};
		return it->second.collection;
	}
	if (table.size() >= MAX_COLLECTIONS)
		table.drop();
	return table.emplace(Key{context, pango_font_description_copy(desc)},
	                     Entry{serial, std::make_shared<FontCollection>(context, desc)}).first->second.collection;
}

/* ---- the shaping of a word ---- */

namespace {

struct Glyph {
	std::shared_ptr<Font> font;
	uint32_t id;
	int index; /* of its cluster's first char in the shaped text */
	float x_offset, y_offset, advance;
};

/* The common case without Pango's choice of fonts: the whole text in the first font, one script. False when the font lacks
 * a character of it. */
bool shape_simple(FontCollection &fonts, const std::vector<uint16_t> &text, size_t start, size_t count, bool is_rtl,
                  bool ligatures, std::vector<Glyph> *out)
{
	for (uint16_t c : text) {
		if (c < 0x20 || (c >= 0x7f && c < 0xa0) || c == 0xa9 || c == 0xad || c == 0xae || c >= 0x250)
			return false; /* control characters, scripts that need more care, what may be an emoji */
	}
	const std::shared_ptr<Font> &font = fonts.primary();
	if (!font)
		return false;
	static thread_local HbBufferUniquePtr buffer(hb_buffer_create());
	hb_buffer_clear_contents(buffer.get());
	hb_buffer_add_utf16(buffer.get(), text.data(), text.size(), start, count);
	hb_buffer_set_direction(buffer.get(), is_rtl ? HB_DIRECTION_RTL : HB_DIRECTION_LTR);
	hb_buffer_set_script(buffer.get(), HB_SCRIPT_LATIN);
	hb_buffer_set_language(buffer.get(), hb_language_from_string(pango_language_to_string(pango_context_get_language(fonts.context())), -1));
	hb_buffer_set_cluster_level(buffer.get(), HB_BUFFER_CLUSTER_LEVEL_MONOTONE_GRAPHEMES);
	hb_feature_t features[32];
	guint n_features = 0;
	pango_font_get_features(font->pango(), features, G_N_ELEMENTS(features), &n_features);
	if (!ligatures && n_features + 2 <= G_N_ELEMENTS(features)) { /* as in Android and CSS: no ligatures between letters set apart */
		features[n_features++] = {HB_TAG('l', 'i', 'g', 'a'), 0, HB_FEATURE_GLOBAL_START, HB_FEATURE_GLOBAL_END};
		features[n_features++] = {HB_TAG('c', 'l', 'i', 'g'), 0, HB_FEATURE_GLOBAL_START, HB_FEATURE_GLOBAL_END};
	}
	hb_shape(pango_font_get_hb_font(font->pango()), buffer.get(), features, n_features);
	unsigned int n;
	hb_glyph_info_t *info = hb_buffer_get_glyph_infos(buffer.get(), &n);
	hb_glyph_position_t *pos = hb_buffer_get_glyph_positions(buffer.get(), nullptr);
	for (unsigned int i = 0; i < n; i++) {
		if (!info[i].codepoint)
			return false;
	}
	out->reserve(n);
	for (unsigned int i = 0; i < n; i++)
		out->push_back({font, info[i].codepoint, (int)info[i].cluster, px(pos[i].x_offset), -px(pos[i].y_offset), px(pos[i].x_advance)});
	return true;
}

/* any text, with the fonts that Pango chooses; the glyphs in visual order */
void shape_any(FontCollection &fonts, const std::vector<uint16_t> &text, size_t start, size_t count, bool is_rtl,
               bool ligatures, std::vector<Glyph> *out)
{
	GString *utf8 = g_string_sized_new(text.size() * 3);
	std::vector<int> index_at; /* the UTF-16 index for each byte of the UTF-8 text */
	size_t first_byte = 0, last_byte = 0;
	for (size_t i = 0; i < text.size();) {
		size_t at = i;
		uint32_t c = text[i++];
		if (c >= 0xd800 && c < 0xdc00 && i < text.size() && text[i] >= 0xdc00 && text[i] < 0xe000)
			c = 0x10000 + ((c - 0xd800) << 10) + (text[i++] - 0xdc00);
		else if ((c >= 0xd800 && c < 0xe000) || c == 0) /* Pango rejects a whole text for one of these */
			c = 0xfffd;
		if (at == start)
			first_byte = utf8->len;
		g_string_append_unichar(utf8, c);
		index_at.resize(utf8->len, at);
		if (at < start + count)
			last_byte = utf8->len;
	}
	PangoAttrList *attrs = pango_attr_list_new();
	pango_attr_list_insert(attrs, pango_attr_font_desc_new(fonts.description()));
	if (!ligatures)
		pango_attr_list_insert(attrs, pango_attr_font_features_new("liga=0, clig=0"));
	GList *items = pango_itemize_with_base_dir(fonts.context(), is_rtl ? PANGO_DIRECTION_RTL : PANGO_DIRECTION_LTR, utf8->str,
	                                           first_byte, last_byte - first_byte, attrs, nullptr);
	pango_attr_list_unref(attrs);
	if (is_rtl) /* the direction is the same for the whole run, whatever its characters are */
		items = g_list_reverse(items);
	PangoGlyphString *glyphs = pango_glyph_string_new();
	for (GList *l = items; l; l = l->next) {
		PangoItem *item = (PangoItem *)l->data;
		item->analysis.level = is_rtl ? 1 : 0;
		pango_shape_item(item, utf8->str, utf8->len, nullptr, glyphs, PANGO_SHAPE_NONE);
		std::shared_ptr<Font> font = fonts.fontFor(item->analysis.font);
		for (int i = 0; i < glyphs->num_glyphs; i++) {
			const PangoGlyphInfo &g = glyphs->glyphs[i];
			uint32_t id = g.glyph == PANGO_GLYPH_EMPTY ? UINT32_MAX : g.glyph & PANGO_GLYPH_UNKNOWN_FLAG ? 0 : g.glyph;
			out->push_back({font, id, index_at[item->offset + glyphs->log_clusters[i]], px(g.geometry.x_offset), px(g.geometry.y_offset), px(g.geometry.width)});
		}
	}
	pango_glyph_string_free(glyphs);
	g_list_free_full(items, (GDestroyNotify)pango_item_free);
	g_string_free(utf8, TRUE);
}

template <typename Edit>
size_t append_hyphen(std::vector<uint16_t> *text, FontCollection &fonts, Edit edit)
{
	auto [chars, size] = getHyphenString(edit);
	for (size_t i = 0; i < size; i++) {
		uint32_t c = chars[i];
		hb_codepoint_t glyph;
		if (c == 0x2010 && (!fonts.primary() || !hb_font_get_nominal_glyph(pango_font_get_hb_font(fonts.primary()->pango()), c, &glyph)))
			c = '-'; /* as Android does for a font without the real hyphen */
		text->push_back(c);
	}
	return size;
}

} // namespace

LayoutPiece::LayoutPiece(const U16StringPiece &textBuf, const Range &range, bool isRtl, const MinikinPaint &paint,
                         StartHyphenEdit startHyphen, EndHyphenEdit endHyphen, LayoutContext *)
    : mAdvance(0), mClusterCount(0), mVerticalText(false)
{
	const int count = range.getLength();
	mAdvances.resize(count, 0);
	mFontIndices.reserve(count);
	mGlyphIds.reserve(count);
	mPoints.reserve(count);
	mClusters.reserve(count);

	/* the text with the edits for a break inside of a word; an edit cuts off the context on its side, as in Android */
	static thread_local std::vector<uint16_t> text;
	text.clear();
	size_t start = 0;
	if (startHyphen != StartHyphenEdit::NO_EDIT) {
		append_hyphen(&text, *paint.font, startHyphen);
	} else {
		text.insert(text.end(), textBuf.data(), textBuf.data() + range.getStart());
		start = text.size();
	}
	const int base = startHyphen != StartHyphenEdit::NO_EDIT ? text.size() : start; /* of the first char of the range */
	text.insert(text.end(), textBuf.data() + range.getStart(), textBuf.data() + range.getEnd() - (isReplacement(endHyphen) ? 1 : 0));
	size_t end;
	if (endHyphen != EndHyphenEdit::NO_EDIT) {
		append_hyphen(&text, *paint.font, endHyphen);
		end = text.size();
	} else {
		end = text.size();
		text.insert(text.end(), textBuf.data() + range.getEnd(), textBuf.data() + textBuf.size());
	}

	std::vector<Glyph> glyphs;
	const bool ligatures = paint.letterSpacing == 0;
	if (!shape_simple(*paint.font, text, start, end - start, isRtl, ligatures, &glyphs)) {
		glyphs.clear();
		shape_any(*paint.font, text, start, end - start, isRtl, ligatures, &glyphs);
	}

	const float spacing = paint.letterSpacing * paint.size * paint.scaleX;
	float x = 0;
	int last_cluster = -1;
	for (size_t i = 0; i < glyphs.size(); i++) {
		const Glyph &g = glyphs[i];
		const int cluster = std::clamp(g.index - base, 0, count - 1); /* a hyphen belongs to the char next to it */
		const uint32_t c = textBuf.codePointAt(range.getStart() + cluster);
		const bool control = u_iscntrl(c);
		const bool first = i == 0 || glyphs[i - 1].index != g.index;
		const bool last = i + 1 == glyphs.size() || glyphs[i + 1].index != g.index;
		if (cluster != last_cluster)
			mClusterCount++;
		last_cluster = cluster;
		if (c == '\n' || c == '\r')
			continue;

		size_t font = 0;
		while (font < mFonts.size() && mFonts[font].font != g.font)
			font++;
		if (font == mFonts.size()) {
			mFonts.push_back({g.font, {}});
			mExtent.extendBy(g.font->extent());
		}
		const float before = first && !control ? spacing / 2 : 0, after = last && !control ? spacing / 2 : 0;
		x += before;
		if (g.id != UINT32_MAX) {
			mFontIndices.push_back(font);
			mGlyphIds.push_back(g.id);
			mPoints.push_back({x + g.x_offset, g.y_offset});
			mClusters.push_back(cluster);
		}
		x += g.advance + after;
		mAdvances[cluster] += before + g.advance + after;
	}
	mAdvance = x;
	mFontIndices.shrink_to_fit();
	mGlyphIds.shrink_to_fit();
	mPoints.shrink_to_fit();
	mClusters.shrink_to_fit();
}

LayoutPiece::~LayoutPiece() {}

MinikinRect LayoutPiece::calculateBounds(const LayoutPiece &layout, const MinikinPaint &)
{
	MinikinRect out;
	for (uint32_t i = 0; i < layout.glyphCount(); i++) {
		PangoRectangle ink;
		pango_font_get_glyph_extents(layout.fontAt(i).font->pango(), layout.glyphIdAt(i), &ink, nullptr);
		out.join(MinikinRect(px(ink.x), px(ink.y), px(ink.x + ink.width), px(ink.y + ink.height)), layout.pointAt(i));
	}
	return out;
}

} // namespace minikin

/* ---- for the engine ---- */

using namespace minikin;

MinikinPaint atl_minikin_paint(struct AndroidPaint *paint)
{
	MinikinPaint out(collection_for(android_paint_pango_context(paint, paint->font), paint->font));
	out.size = px(pango_font_description_get_size(paint->font));
	out.scaleX = 1;
	out.letterSpacing = paint->letter_spacing;
	out.wordSpacing = paint->word_spacing;
	return out;
}

float atl_minikin_shape(struct AndroidPaint *paint, const jchar *text, int len, int start, int end, int bidi,
                        float *advances, GArray *glyphs)
{
	if (start >= end)
		return 0;
	const U16StringPiece buf(text, len);
	const Range range(start, end);
	const MinikinPaint minikin_paint = atl_minikin_paint(paint);
	if (!glyphs)
		return Layout::measureText(buf, range, (Bidi)bidi, minikin_paint, (StartHyphenEdit)paint->start_hyphen_edit, (EndHyphenEdit)paint->end_hyphen_edit, advances);
	const Layout layout(buf, range, (Bidi)bidi, minikin_paint, (StartHyphenEdit)paint->start_hyphen_edit, (EndHyphenEdit)paint->end_hyphen_edit);
	if (advances)
		std::copy(layout.getAdvances().begin(), layout.getAdvances().end(), advances);
	for (size_t i = 0; i < layout.nGlyphs(); i++) {
		struct android_shaped_glyph g = {};
		g.id = layout.getGlyphId(i);
		g.x = layout.getX(i);
		g.y = layout.getY(i);
		g.font = (PangoFont *)g_object_ref(layout.getFont(i)->pango());
		g_array_append_val(glyphs, g);
	}
	return layout.getAdvance();
}

static void draw_line(GtkSnapshot *snapshot, cairo_t *cr, struct AndroidPaint *paint, float x, float y, float width, float thickness)
{
	if (snapshot) {
		graphene_rect_t rect = GRAPHENE_RECT_INIT(x, y, width, thickness);
		gtk_snapshot_append_color(snapshot, &paint->color, &rect);
	} else {
		cairo_set_source_rgba(cr, paint->color.red, paint->color.green, paint->color.blue, paint->color.alpha);
		cairo_rectangle(cr, x, y, width, thickness);
		cairo_fill(cr);
	}
}

void atl_minikin_draw(GtkSnapshot *snapshot, cairo_t *cr, struct AndroidPaint *paint, const jchar *text, int len,
                      int start, int end, int bidi, float x, float y)
{
	if (start >= end)
		return;
	const MinikinPaint minikin_paint = atl_minikin_paint(paint);
	const Layout layout(U16StringPiece(text, len), Range(start, end), (Bidi)bidi, minikin_paint, (StartHyphenEdit)paint->start_hyphen_edit, (EndHyphenEdit)paint->end_hyphen_edit);
	if (paint->alignment == PANGO_ALIGN_CENTER)
		x -= layout.getAdvance() / 2;
	else if (paint->alignment == PANGO_ALIGN_RIGHT)
		x -= layout.getAdvance();

	const bool shadow = snapshot && android_paint_push_shadow(snapshot, paint);
	PangoGlyphString *glyphs = pango_glyph_string_new();
	for (uint32_t run = 0; run < layout.getFontRunCount(); run++) {
		const uint32_t first = layout.getFontRunStart(run), n = layout.getFontRunEnd(run) - first;
		const float origin = layout.getX(first);
		pango_glyph_string_set_size(glyphs, n);
		int pen = 0; /* in Pango's units, so that no rounding adds up */
		for (uint32_t i = 0; i < n; i++) {
			const int next = i + 1 < n ? (int)lroundf((layout.getX(first + i + 1) - origin) * PANGO_SCALE) : pen;
			PangoGlyphInfo &g = glyphs->glyphs[i];
			g = {};
			g.glyph = layout.getGlyphId(first + i);
			g.geometry.width = next - pen;
			g.geometry.y_offset = lroundf(layout.getY(first + i) * PANGO_SCALE);
			g.attr.is_cluster_start = 1;
			g.attr.is_color = layout.getFont(first + i)->isColor(g.glyph); /* GTK keeps the colors of an emoji that is marked */
			glyphs->log_clusters[i] = i;
			pen = next;
		}
		PangoFont *font = layout.getFontRunFont(run).font->pango();
		if (snapshot) {
			graphene_point_t at = GRAPHENE_POINT_INIT(x + origin, y);
			android_paint_append_glyphs(snapshot, font, glyphs, &at, paint);
		} else {
			android_paint_draw_glyphs_cairo(cr, font, glyphs, x + origin, y, paint);
		}
	}
	pango_glyph_string_free(glyphs);

	if ((paint->underline || paint->strike_thru) && minikin_paint.font->primary()) {
		PangoFontMetrics *metrics = pango_font_get_metrics(minikin_paint.font->primary()->pango(), nullptr);
		if (paint->underline)
			draw_line(snapshot, cr, paint, x, y - px(pango_font_metrics_get_underline_position(metrics)), layout.getAdvance(), px(pango_font_metrics_get_underline_thickness(metrics)));
		if (paint->strike_thru)
			draw_line(snapshot, cr, paint, x, y - px(pango_font_metrics_get_strikethrough_position(metrics)), layout.getAdvance(), px(pango_font_metrics_get_strikethrough_thickness(metrics)));
		pango_font_metrics_unref(metrics);
	}
	if (shadow)
		gtk_snapshot_pop(snapshot);
}
