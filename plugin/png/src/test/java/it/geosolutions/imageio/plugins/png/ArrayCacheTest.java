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

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotSame;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.Before;
import org.junit.Test;

/** Checks which arrays the cache keeps, and that one taken array has one user. */
public class ArrayCacheTest {

    private static final int THREADS = 8;

    private static final int ITERATIONS = 20_000;

    @Before
    public void clearCache() {
        ArrayCache.FILTERED.clear();
    }

    @Test
    public void testReuse() {
        byte[] array = new byte[100];
        ArrayCache.FILTERED.give(array);

        assertSame(array, ArrayCache.FILTERED.take(60));
        assertNotSame(array, ArrayCache.FILTERED.take(60));
    }

    @Test
    public void testKeptArrayTooShort() {
        ArrayCache.FILTERED.give(new byte[100]);

        assertEquals(101, ArrayCache.FILTERED.take(101).length);
    }

    @Test
    public void testMaxArrays() {
        for (int i = 0; i < ArrayCache.FILTERED.maxArrays + 5; i++) {
            ArrayCache.FILTERED.give(new byte[10]);
        }

        assertEquals(ArrayCache.FILTERED.maxArrays, ArrayCache.FILTERED.kept().size());
    }

    @Test
    public void testMaxArraysUnset() {
        assertEquals(16, ArrayCache.parseMaxArrays(null));
    }

    @Test
    public void testMaxArraysSet() {
        assertEquals(1, ArrayCache.parseMaxArrays("1"));
        assertEquals(1024, ArrayCache.parseMaxArrays("1024"));
    }

    @Test
    public void testMaxArraysTooSmall() {
        assertMaxArraysRejected("0");
    }

    @Test
    public void testMaxArraysTooLarge() {
        assertMaxArraysRejected("1025");
    }

    private static void assertMaxArraysRejected(String value) {
        IllegalArgumentException e =
                assertThrows(IllegalArgumentException.class, () -> ArrayCache.parseMaxArrays(value));
        assertEquals(
                "System property is out of range, name=it.geosolutions.imageio.png.maxCachedArrays, value=" + value
                        + ", min=1, max=1024",
                e.getMessage());
    }

    @Test
    public void testMaxBytes() {
        byte[] largest = new byte[ArrayCache.MAX_BYTES];
        ArrayCache.FILTERED.give(new byte[ArrayCache.MAX_BYTES + 1]);
        ArrayCache.FILTERED.give(largest);

        // taking a longer array leaves the kept one
        assertEquals(ArrayCache.MAX_BYTES + 1, ArrayCache.FILTERED.take(ArrayCache.MAX_BYTES + 1).length);
        List<byte[]> kept = ArrayCache.FILTERED.kept();
        assertEquals(1, kept.size());
        assertSame(largest, kept.get(0));
    }

    /** Several threads take and give back arrays at once: a taken array is never handed to a second thread. */
    @Test
    public void testOneUserAcrossThreads() throws Exception {
        Set<byte[]> taken = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
        ExecutorService executor = Executors.newFixedThreadPool(THREADS);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < THREADS; i++) {
                futures.add(executor.submit(() -> {
                    for (int j = 0; j < ITERATIONS; j++) {
                        byte[] array = ArrayCache.FILTERED.take(100);
                        assertTrue("Array has two users", taken.add(array));
                        taken.remove(array);
                        ArrayCache.FILTERED.give(array);
                    }
                }));
            }
            for (Future<?> future : futures) {
                future.get();
            }
        } finally {
            executor.shutdownNow();
        }

        // the threads shared a few arrays, instead of allocating one each time
        int kept = ArrayCache.FILTERED.kept().size();
        assertTrue("kept=" + kept, kept >= 1 && kept <= THREADS);
    }
}
