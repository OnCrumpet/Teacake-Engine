#pragma once
/* Minikin's switches, fixed (see com.android.text.flags.Flags) */
namespace features {
inline bool rust_hyphenator() { return false; } /* the same hyphenator in C++ */
inline bool typeface_redesign_readonly() { return true; }
inline bool language_specific_extent() { return true; }
}
