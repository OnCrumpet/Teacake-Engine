# Minikin

Android's text measuring and line breaking, from `frameworks/minikin` at the tag `android-16.0.0_r4` (Apache License 2.0).
`include/` and `libs/` are the files as Android has them, only those that the line breaking needs.

`shim/` is ours and comes first in the include path: small stand-ins for the parts of Android around Minikin, and its
fonts (`minikin/Font.h`, `FontCollection.h`) as Pango and fontconfig have them. The shaping of a word (`LayoutPiece`) is in
`src/api-impl-jni/text/minikin_pango.cpp`.
