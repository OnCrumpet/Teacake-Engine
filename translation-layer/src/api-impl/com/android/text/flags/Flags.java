package com.android.text.flags;

/**
 * The switches that Android builds its text code with (core/java/android/text/flags). Here they are fixed, each at
 * the value of the Android that the text code is from, so that the code stays as Android has it.
 */
public final class Flags {
	private Flags() {}

	public static final String FLAG_FIX_LINE_HEIGHT_FOR_LOCALE = "com.android.text.flags.fix_line_height_for_locale";
	public static final String FLAG_FIX_SHIFT_DRAWING_AMOUNT_TEST_API = "com.android.text.flags.fix_shift_drawing_amount_test_api";
	public static final String FLAG_LETTER_SPACING_JUSTIFICATION = "com.android.text.flags.letter_spacing_justification";
	public static final String FLAG_MISSING_GETTER_APIS = "com.android.text.flags.missing_getter_apis";
	public static final String FLAG_NO_BREAK_NO_HYPHENATION_SPAN = "com.android.text.flags.no_break_no_hyphenation_span";
	public static final String FLAG_USE_BOUNDS_FOR_WIDTH = "com.android.text.flags.use_bounds_for_width";

	public static boolean fixLineHeightForLocale() {
		return true;
	}

	public static boolean fixShiftDrawingAmount() {
		return true;
	}

	public static boolean insertModeCrashUpdateLayoutSpan() {
		return true;
	}

	public static boolean insertModeCrashWhenDelete() {
		return true;
	}
}
