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

import org.junit.Test;

/**
 * Compares the methods of {@link PackedBytes} with the same operation on single bytes. The arithmetic is checked on
 * every combination of inputs, because a wrong carry or a wrong tie can give the right bytes on most images.
 */
public class PackedBytesTest {

    private static final long EACH_BYTE = 0x0101010101010101L;

    private static final long EACH_LANE = 0x0001000100010001L;

    /** All 65536 pairs in each of the 8 bytes. Neighbours differ, so sums that carry sit next to sums that don't. */
    @Test
    public void testAddBytesLong() {
        for (int x = 0; x < 256; x++) {
            for (int y = 0; y < 256; y++) {
                long expected = bytes(x + y, 37 + 67);
                assertEquals(expected, PackedBytes.addBytes(bytes(x, 37), bytes(y, 67)));
            }
        }
    }

    /** All 65536 pairs in each of the 4 bytes. */
    @Test
    public void testAddBytesInt() {
        for (int x = 0; x < 256; x++) {
            for (int y = 0; y < 256; y++) {
                int expected = (int) bytes(x + y, 37 + 67);
                assertEquals(expected, PackedBytes.addBytes((int) bytes(x, 37), (int) bytes(y, 67)));
            }
        }
    }

    /** All 65536 pairs in each of the 8 bytes. Neighbours differ, so bytes that borrow sit next to bytes that don't. */
    @Test
    public void testSubtractBytes() {
        for (int x = 0; x < 256; x++) {
            for (int y = 0; y < 256; y++) {
                long expected = bytes(x - y, 37 - 67);
                assertEquals(expected, PackedBytes.subtractBytes(bytes(x, 37), bytes(y, 67)));
            }
        }
    }

    /** Returns 8 bytes, each modulo 256: first in the lowest one, then first + step, first + 2 * step and so on. */
    private static long bytes(int first, int step) {
        long result = 0;
        for (int i = 0; i < 8; i++) {
            result |= (long) ((first + step * i) & 0xFF) << 8 * i;
        }
        return result;
    }

    /** Each byte has its own upper left, so a carry between bytes changes the result. */
    @Test
    public void testPaethPredictor() {
        for (int left = 0; left < 256; left++) {
            for (int above = 0; above < 256; above++) {
                for (int upperLeft = 0; upperLeft < 256; upperLeft++) {
                    long upperLefts = 0;
                    long expected = 0;
                    for (int i = 0; i < 8; i++) {
                        int laneUpperLeft = (upperLeft + 37 * i) & 0xFF;
                        upperLefts |= (long) laneUpperLeft << 8 * i;
                        expected |= (long) FilterType.paethPredictor(left, above, laneUpperLeft) << 8 * i;
                    }
                    assertEquals(expected, PackedBytes.paethPredictor(left * EACH_BYTE, above * EACH_BYTE, upperLefts));
                }
            }
        }
    }

    /** Each lane has its own upper left. The added bytes are large, so most sums wrap. */
    @Test
    public void testAddPaethPredictor() {
        for (int left = 0; left < 256; left++) {
            for (int above = 0; above < 256; above++) {
                for (int upperLeft = 0; upperLeft < 256; upperLeft++) {
                    long upperLefts = 0;
                    long expected = 0;
                    for (int i = 0; i < 4; i++) {
                        int laneUpperLeft = (upperLeft + 67 * i) & 0xFF;
                        upperLefts |= (long) laneUpperLeft << 16 * i;
                        int sum = 200 + FilterType.paethPredictor(left, above, laneUpperLeft);
                        expected |= (long) (sum & 0xFF) << 16 * i;
                    }
                    assertEquals(
                            expected,
                            PackedBytes.addPaethPredictor(
                                    200 * EACH_LANE, left * EACH_LANE, above * EACH_LANE, upperLefts));
                }
            }
        }
    }

    @Test
    public void testLanes() {
        assertEquals(0x00FF008000010002L, PackedBytes.toLanes(0xFF800102));
        assertEquals(0xFF800102, PackedBytes.fromLanes(0x00FF008000010002L));
    }
}
