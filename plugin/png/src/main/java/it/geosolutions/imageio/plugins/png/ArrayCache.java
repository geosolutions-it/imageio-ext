/*
 *    ImageI/O-Ext - OpenSource Java Image translation Library
 *    http://www.geo-solutions.it/
 *    https://github.com/geosolutions-it/imageio-ext
 *    (C) 2026, GeoSolutions
 *
 *    This library is free software; you can redistribute it and/or
 *    modify it under the terms of the GNU Lesser General Public
 *    License as published by the Free Software Foundation;
 *    either version 3 of the License, or (at your option) any later version.
 *
 *    This library is distributed in the hope that it will be useful,
 *    but WITHOUT ANY WARRANTY; without even the implied warranty of
 *    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the GNU
 *    Lesser General Public License for more details.
 */
package it.geosolutions.imageio.plugins.png;

import java.lang.ref.SoftReference;
import java.util.List;
import java.util.Objects;
import java.util.Queue;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.stream.Collectors;

/**
 * Large arrays that the images written and read can reuse, on any thread. Take an array, use it, then give it back
 * once.
 *
 * <p>Nobody else gets the array until it's given back, so a nested write or a second open reader is safe. An array
 * that's never given back is only a lost reuse. The content of a taken array is undefined.
 *
 * <p>The arrays kept take at most 16 MiB in all by default, for any number of threads, and the JVM frees them when it
 * runs short of memory. {@link #MAX_ARRAYS_PROPERTY} changes how many are kept.
 */
enum ArrayCache {
    // Each constant has its own arrays, for the filtered rows and for the compressed image data. They aren't kept in
    // thread locals: those would outlive the web application on the threads of its container, and grow with the
    // number of threads.
    //
    // Keep the reuse: allocating both arrays for every tile cost GeoServer 34% of its uncached tiles per second at 8
    // connections. MAX_BYTES leaves room for a 256 px RGBA tile, which filters to 262,400 bytes.
    FILTERED,
    COMPRESSED;

    /** Largest array kept for the next images. */
    static final int MAX_BYTES = 512 * 1024;

    /** System property that sets the most arrays kept per constant, from 1 to 1024. The default is 16. */
    static final String MAX_ARRAYS_PROPERTY = "it.geosolutions.imageio.png.maxCachedArrays";

    private static final int DEFAULT_MAX_ARRAYS = 16;

    /** At most 1 GiB of kept arrays in all. */
    private static final int LARGEST_MAX_ARRAYS = 1024;

    // Not static: an enum creates its constants before it sets its static fields.
    final int maxArrays = parseMaxArrays(System.getProperty(MAX_ARRAYS_PROPERTY));

    private final Queue<SoftReference<byte[]>> free = new ArrayBlockingQueue<>(maxArrays);

    /** Returns the default for null, and fails on a value that is not a number of arrays in the allowed range. */
    static int parseMaxArrays(String value) {
        return (int) SystemProperties.parseLong(MAX_ARRAYS_PROPERTY, value, DEFAULT_MAX_ARRAYS, 1, LARGEST_MAX_ARRAYS);
    }

    /** Returns an array of at least length bytes, often longer, that only the caller uses until it gives it back. */
    byte[] take(int length) {
        // A length over the cap leaves the kept arrays for the next images.
        if (length > MAX_BYTES) {
            return new byte[length];
        }
        SoftReference<byte[]> reference = free.poll();
        byte[] array = reference == null ? null : reference.get();
        return array != null && array.length >= length ? array : new byte[length];
    }

    /**
     * Gives an array back for the next images. The caller must not use it any more, nor give it back again: another
     * thread may already be using it. The array is dropped when it's over {@link #MAX_BYTES}, or when
     * {@link #maxArrays} are already kept.
     */
    void give(byte[] array) {
        if (array.length <= MAX_BYTES) {
            free.offer(new SoftReference<>(array));
        }
    }

    /** Returns the arrays kept now, for tests. */
    List<byte[]> kept() {
        return free.stream().map(SoftReference::get).filter(Objects::nonNull).collect(Collectors.toList());
    }

    /** Drops the arrays kept, for tests. */
    void clear() {
        free.clear();
    }
}
