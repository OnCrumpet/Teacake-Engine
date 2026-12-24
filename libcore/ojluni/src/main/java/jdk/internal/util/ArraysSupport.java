/*
 * Copyright (C) 2026 The Teacake Project
 *
 * This code is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 2 only, as
 * published by the Free Software Foundation, with the "Classpath" exception
 * as in the LICENSE file that accompanied this code.
 */

package jdk.internal.util;

import java.util.Arrays;
import java.util.Collection;

/** What the reversed views of collections need. */
public final class ArraysSupport {
    private ArraysSupport() {}

    /** Reverses the array in place and returns it. */
    public static <T> T[] reverse(T[] a) {
        for (int i = 0, j = a.length - 1; i < j; i++, j--) {
            T t = a[i];
            a[i] = a[j];
            a[j] = t;
        }
        return a;
    }

    /** {@code coll.toArray(array)} with the elements the other way round. */
    public static <T> T[] toArrayReversed(Collection<?> coll, T[] array) {
        T[] reversed = reverse(coll.toArray(Arrays.copyOf(array, 0)));
        if (reversed.length > array.length) {
            return reversed;
        }
        System.arraycopy(reversed, 0, array, 0, reversed.length);
        if (array.length > reversed.length) {
            array[reversed.length] = null;
        }
        return array;
    }
}
