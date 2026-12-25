package com.android.internal.util;

/** Hidden in AOSP and gone since Android 9, but old apps (the crash reporter ACRA) use it: there it comes with
 * the library android.test.runner, which the system adds to apps for older versions */
public interface Predicate<T> {
	boolean apply(T t);
}
