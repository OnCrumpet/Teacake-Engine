#pragma once
#include <optional>
#include <string>

#include "minikin/HbUtils.h"

namespace minikin {

/* only for the printing of a Layout */
class FontFileParser {
public:
	explicit FontFileParser(const HbFontUniquePtr &) {}
	std::optional<std::string> getPostScriptName() const { return std::nullopt; }
};

} // namespace minikin
