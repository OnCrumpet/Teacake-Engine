/* The native side of android.graphics.text.LineBreaker and MeasuredText, as Android's libs/hwui/jni/text */

#include "minikin_pango.h"

#include <cmath>
#include <memory>
#include <vector>

#include "minikin/AndroidLineBreakerHelper.h"
#include "minikin/LineBreaker.h"
#include "minikin/MeasuredText.h"
#include "minikin/Measurement.h"

extern "C" int atl_text_slack(void);

using namespace minikin;

namespace {

class Chars {
public:
	Chars(JNIEnv *env, jcharArray array) : mEnv(env), mArray(array), mChars(env->GetCharArrayElements(array, nullptr)), mLength(env->GetArrayLength(array)) {}
	~Chars() { mEnv->ReleaseCharArrayElements(mArray, mChars, JNI_ABORT); }
	Chars(const Chars &) = delete;
	Chars &operator=(const Chars &) = delete;
	U16StringPiece piece() const { return U16StringPiece(mChars, mLength); }
	U16StringPiece piece(jint length) const { return U16StringPiece(mChars, length); }

private:
	JNIEnv *mEnv;
	jcharArray mArray;
	jchar *mChars;
	jsize mLength;
};

template <typename T>
T *ptr(jlong p)
{
	return reinterpret_cast<T *>((intptr_t)p);
}

template <typename T>
jlong release_func()
{
	void (*func)(T *) = [](T *p) { delete p; };
	return (jlong)(intptr_t)func;
}

} // namespace

#define LINE_BREAKER(ret, name) extern "C" JNIEXPORT ret JNICALL Java_android_graphics_text_LineBreaker_##name
#define MEASURED_TEXT(ret, name) extern "C" JNIEXPORT ret JNICALL Java_android_graphics_text_MeasuredText_##name
#define BUILDER(ret, name) extern "C" JNIEXPORT ret JNICALL Java_android_graphics_text_MeasuredText_00024Builder_##name

/* ---- LineBreaker ---- */

LINE_BREAKER(jlong, nInit)(JNIEnv *env, jclass, jint break_strategy, jint hyphenation_frequency, jboolean is_justified, jintArray indents_arr, jboolean use_bounds_for_width)
{
	std::vector<float> indents;
	if (indents_arr) {
		std::vector<jint> ints(env->GetArrayLength(indents_arr));
		env->GetIntArrayRegion(indents_arr, 0, ints.size(), ints.data());
		indents.assign(ints.begin(), ints.end());
	}
	return (jlong)(intptr_t)new minikin::android::StaticLayoutNative((BreakStrategy)break_strategy, (HyphenationFrequency)hyphenation_frequency, is_justified, std::move(indents), use_bounds_for_width);
}

LINE_BREAKER(jlong, nGetReleaseFunc)(JNIEnv *, jclass)
{
	return release_func<minikin::android::StaticLayoutNative>();
}

LINE_BREAKER(jlong, nComputeLineBreaks)(JNIEnv *env, jclass, jlong breaker, jcharArray text, jlong measured, jint length, jfloat first_width, jint first_width_line_count, jfloat rest_width, jfloatArray tab_stops_arr, jfloat default_tab_stop, jint indents_offset)
{
	Chars chars(env, text);
	std::vector<jfloat> tab_stops(tab_stops_arr ? env->GetArrayLength(tab_stops_arr) : 0);
	if (!tab_stops.empty())
		env->GetFloatArrayRegion(tab_stops_arr, 0, tab_stops.size(), tab_stops.data());
	if (atl_text_slack()) { /* see there */
		first_width += 1023 / 1024.f;
		rest_width += 1023 / 1024.f;
	}
	auto *builder = ptr<minikin::android::StaticLayoutNative>(breaker);
	return (jlong)(intptr_t)new LineBreakResult(builder->computeBreaks(chars.piece(length), *ptr<MeasuredText>(measured), first_width, first_width_line_count, rest_width, indents_offset, tab_stops.data(), tab_stops.size(), default_tab_stop));
}

LINE_BREAKER(jint, nGetLineCount)(JNIEnv *, jclass, jlong result)
{
	return ptr<LineBreakResult>(result)->breakPoints.size();
}

LINE_BREAKER(jint, nGetLineBreakOffset)(JNIEnv *, jclass, jlong result, jint i)
{
	return ptr<LineBreakResult>(result)->breakPoints[i];
}

LINE_BREAKER(jfloat, nGetLineWidth)(JNIEnv *, jclass, jlong result, jint i)
{
	return ptr<LineBreakResult>(result)->widths[i];
}

LINE_BREAKER(jfloat, nGetLineAscent)(JNIEnv *, jclass, jlong result, jint i)
{
	return ptr<LineBreakResult>(result)->ascents[i];
}

LINE_BREAKER(jfloat, nGetLineDescent)(JNIEnv *, jclass, jlong result, jint i)
{
	return ptr<LineBreakResult>(result)->descents[i];
}

LINE_BREAKER(jint, nGetLineFlag)(JNIEnv *, jclass, jlong result, jint i)
{
	return ptr<LineBreakResult>(result)->flags[i];
}

LINE_BREAKER(jlong, nGetReleaseResultFunc)(JNIEnv *, jclass)
{
	return release_func<LineBreakResult>();
}

/* ---- MeasuredText ---- */

MEASURED_TEXT(jfloat, nGetWidth)(JNIEnv *, jclass, jlong measured, jint start, jint end)
{
	const MeasuredText *mt = ptr<MeasuredText>(measured);
	float width = 0;
	for (jint i = start; i < end; i++)
		width += mt->widths[i];
	return width;
}

MEASURED_TEXT(jfloat, nGetCharWidthAt)(JNIEnv *, jclass, jlong measured, jint offset)
{
	return ptr<MeasuredText>(measured)->widths[offset];
}

MEASURED_TEXT(void, nGetBounds)(JNIEnv *env, jclass, jlong measured, jcharArray text, jint start, jint end, jobject bounds)
{
	Chars chars(env, text);
	const MinikinRect rect = ptr<MeasuredText>(measured)->getBounds(chars.piece(), Range(start, end));
	jclass clazz = env->GetObjectClass(bounds);
	env->SetIntField(bounds, env->GetFieldID(clazz, "left", "I"), (jint)floorf(rect.mLeft));
	env->SetIntField(bounds, env->GetFieldID(clazz, "top", "I"), (jint)floorf(rect.mTop));
	env->SetIntField(bounds, env->GetFieldID(clazz, "right", "I"), (jint)ceilf(rect.mRight));
	env->SetIntField(bounds, env->GetFieldID(clazz, "bottom", "I"), (jint)ceilf(rect.mBottom));
	env->DeleteLocalRef(clazz);
}

MEASURED_TEXT(jlong, nGetExtent)(JNIEnv *env, jclass, jlong measured, jcharArray text, jint start, jint end)
{
	Chars chars(env, text);
	const MinikinExtent extent = ptr<MeasuredText>(measured)->getExtent(chars.piece(), Range(start, end));
	return (jlong)((uint64_t)(uint32_t)lroundf(extent.ascent) << 32 | (uint32_t)lroundf(extent.descent));
}

MEASURED_TEXT(jlong, nGetReleaseFunc)(JNIEnv *, jclass)
{
	return release_func<MeasuredText>();
}

MEASURED_TEXT(jint, nGetMemoryUsage)(JNIEnv *, jclass, jlong measured)
{
	return ptr<MeasuredText>(measured)->getMemoryUsage();
}

BUILDER(jlong, nInitBuilder)(JNIEnv *, jclass)
{
	return (jlong)(intptr_t)new MeasuredTextBuilder();
}

BUILDER(void, nAddStyleRun)(JNIEnv *, jclass, jlong builder, jlong paint, jint line_break_style, jint line_break_word_style, jboolean hyphenation, jint start, jint end, jboolean is_rtl)
{
	ptr<MeasuredTextBuilder>(builder)->addStyleRun(start, end, atl_minikin_paint(ptr<struct AndroidPaint>(paint)), line_break_style, line_break_word_style, hyphenation, is_rtl);
}

BUILDER(void, nAddReplacementRun)(JNIEnv *, jclass, jlong builder, jlong /* paint */, jint start, jint end, jfloat width)
{
	ptr<MeasuredTextBuilder>(builder)->addReplacementRun(start, end, width, 0);
}

BUILDER(jlong, nBuildMeasuredText)(JNIEnv *env, jclass, jlong builder, jlong hint, jcharArray text, jboolean compute_hyphenation, jboolean compute_layout, jboolean compute_bounds, jboolean fast_hyphenation)
{
	Chars chars(env, text);
	return (jlong)(intptr_t)ptr<MeasuredTextBuilder>(builder)->build(chars.piece(), compute_hyphenation, compute_layout, compute_bounds, fast_hyphenation, ptr<MeasuredText>(hint)).release();
}

BUILDER(void, nFreeBuilder)(JNIEnv *, jclass, jlong builder)
{
	delete ptr<MeasuredTextBuilder>(builder);
}

/* ---- Paint.getFontMetricsInt() of a run: the highest ascent and the lowest descent of the fonts in it ---- */

extern "C" JNIEXPORT jlong JNICALL Java_android_graphics_Paint_native_1get_1run_1extent(JNIEnv *env, jclass, jlong paint, jcharArray text, jint start, jint count, jint context_start, jint context_count, jboolean is_rtl)
{
	std::vector<jchar> chars(context_count);
	env->GetCharArrayRegion(text, context_start, context_count, chars.data());
	const MinikinExtent extent = getFontExtent(U16StringPiece(chars.data(), context_count), Range(start - context_start, start - context_start + count), is_rtl ? Bidi::FORCE_RTL : Bidi::FORCE_LTR, atl_minikin_paint(ptr<struct AndroidPaint>(paint)));
	return (jlong)((uint64_t)(uint32_t)lroundf(extent.ascent) << 32 | (uint32_t)lroundf(extent.descent));
}
