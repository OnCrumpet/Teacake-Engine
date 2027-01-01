#pragma once
/* Android builds its hyphenator in Rust or in C++ (FeatureFlags.h); here it is the one in C++, and this lets the
 * file with both compile. */
#include <cstddef>
#include <cstdint>
#include <cstdlib>
#include <string>

namespace rust {
inline namespace cxxbridge1 {
template <typename T>
struct Slice {
	Slice(T *, size_t) {}
};
template <typename T>
Slice(T *, size_t) -> Slice<T>;
template <typename T>
struct Box {
	T operator*() const { return T(); }
};
}
}

namespace minikin::rust {
struct Hyphenator {};
template <typename... A>
::rust::Box<Hyphenator> load_hyphenator(A &&...) { abort(); }
template <typename... A>
void hyphenate(A &&...) { abort(); }
}
