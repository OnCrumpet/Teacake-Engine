#pragma once
/* Minikin's fonts, as Pango has them: a Font is a PangoFont (family, style and size), and a FontCollection is a
 * font description together with the fonts that Pango falls back to for it. */
#include <hb.h>
#include <pango/pango.h>

#include <memory>

#include "minikin/FamilyVariant.h"
#include "minikin/FontStyle.h"
#include "minikin/FontVariation.h"
#include "minikin/HbUtils.h"
#include "minikin/Macros.h"
#include "minikin/MinikinExtent.h"

namespace minikin {

class MinikinFont {};

class Font {
public:
	explicit Font(PangoFont *font); /* takes the reference */
	~Font();
	PangoFont *pango() const { return mFont; }
	const MinikinExtent &extent() const { return mExtent; }
	bool isColor(uint32_t glyph) const;
	MINIKIN_PREVENT_COPY_AND_ASSIGN(Font);

private:
	PangoFont *mFont;
	MinikinExtent mExtent;
	mutable int mColor = -1;
};

class FontFakery {
public:
	bool operator==(const FontFakery &) const { return true; }
};

struct FakedFont {
	std::shared_ptr<Font> font;
	FontFakery fakery;
	std::shared_ptr<MinikinFont> typeface() const { return nullptr; }
	HbFontUniquePtr hbFont() const { return HbFontUniquePtr(hb_font_reference(pango_font_get_hb_font(font->pango()))); }
	bool operator==(const FakedFont &o) const { return font == o.font; }
	bool operator!=(const FakedFont &o) const { return !(*this == o); }
};

} // namespace minikin
