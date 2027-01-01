/*
 * Copyright (C) 2026 The Teacake Project
 *
 * This code is free software; you can redistribute it and/or modify it
 * under the terms of the GNU General Public License version 2 only, as
 * published by the Free Software Foundation, with the "Classpath" exception
 * as in the LICENSE file that accompanied this code.
 */

package jdk.internal.util;

import java.util.Map;
import java.util.Objects;

/** An unmodifiable entry whose key and value can be null. */
public final class NullableKeyValueHolder<K, V> implements Map.Entry<K, V> {
    private final K key;
    private final V value;

    public NullableKeyValueHolder(K key, V value) {
        this.key = key;
        this.value = value;
    }

    public NullableKeyValueHolder(Map.Entry<K, V> entry) {
        this(Objects.requireNonNull(entry).getKey(), entry.getValue());
    }

    @Override
    public K getKey() {
        return key;
    }

    @Override
    public V getValue() {
        return value;
    }

    @Override
    public V setValue(V value) {
        throw new UnsupportedOperationException("not supported");
    }

    @Override
    public boolean equals(Object o) {
        return o instanceof Map.Entry
                && Objects.equals(key, ((Map.Entry<?, ?>) o).getKey())
                && Objects.equals(value, ((Map.Entry<?, ?>) o).getValue());
    }

    @Override
    public int hashCode() {
        return Objects.hashCode(key) ^ Objects.hashCode(value);
    }

    @Override
    public String toString() {
        return key + "=" + value;
    }
}
