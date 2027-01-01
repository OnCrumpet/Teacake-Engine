#pragma once
#include <unordered_map>

#include "minikin/Buffer.h"
#include "minikin/Font.h"
#include "minikin/Hasher.h"
#include "minikin/U16StringPiece.h"

namespace minikin {

/* The fonts for one font description in one PangoContext. Pango's objects belong to a thread, so each thread has
 * collections of its own, and the cache of shaped words (by the collection's id) never mixes threads. */
class FontCollection {
public:
	FontCollection(PangoContext *context, const PangoFontDescription *desc);
	~FontCollection();
	uint32_t getId() const { return mId; }
	PangoContext *context() const { return mContext; }
	const PangoFontDescription *description() const { return mDesc; }
	const std::shared_ptr<Font> &primary(); /* may be empty */
	std::shared_ptr<Font> fontFor(PangoFont *font);
	MINIKIN_PREVENT_COPY_AND_ASSIGN(FontCollection);

private:
	uint32_t mId;
	PangoContext *mContext;
	PangoFontDescription *mDesc;
	bool mLoaded = false;
	std::shared_ptr<Font> mPrimary;
	std::unordered_map<PangoFont *, std::shared_ptr<Font>> mFonts;
};

} // namespace minikin
