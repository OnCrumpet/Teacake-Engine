/*
 * Copyright (C) 2026 The Teacake Project
 *
 * This code is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 2 only, as
 * published by the Free Software Foundation, with the "Classpath" exception
 * as in the LICENSE file that accompanied this code.
 */

package jdk.internal.access;

import java.util.List;

/** Lists around an array that nobody else has. */
public interface JavaUtilCollectionAccess {
    <E> List<E> listFromTrustedArray(Object[] array);

    <E> List<E> listFromTrustedArrayNullsAllowed(Object[] array);
}
