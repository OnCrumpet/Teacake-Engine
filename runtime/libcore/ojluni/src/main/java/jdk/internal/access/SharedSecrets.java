/*
 * Copyright (C) 2026 The Teacake Project
 *
 * This code is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 2 only, as
 * published by the Free Software Foundation, with the "Classpath" exception
 * as in the LICENSE file that accompanied this code.
 */

package jdk.internal.access;

/** What java.util shares with java.util.stream without being public. */
public final class SharedSecrets {
    private static volatile JavaUtilCollectionAccess javaUtilCollectionAccess;

    private SharedSecrets() {}

    public static JavaUtilCollectionAccess getJavaUtilCollectionAccess() {
        JavaUtilCollectionAccess access = javaUtilCollectionAccess;
        if (access == null) {
            try {
                Class.forName("java.util.ImmutableCollections$Access", true, null);
            } catch (ClassNotFoundException e) {
                throw new AssertionError(e);
            }
            access = javaUtilCollectionAccess;
        }
        return access;
    }

    public static void setJavaUtilCollectionAccess(JavaUtilCollectionAccess access) {
        javaUtilCollectionAccess = access;
    }
}
