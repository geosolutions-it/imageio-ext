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

import static java.nio.ByteOrder.BIG_ENDIAN;
import static java.nio.ByteOrder.LITTLE_ENDIAN;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

/**
 * Reads and writes several bytes of an array as one int or long, and does arithmetic on the bytes packed in it. Each
 * byte is computed on its own, modulo 256, as if in a loop over the bytes.
 *
 * <p>The lane methods work on 4 bytes in a long, one per 16 bits: {@link #toLanes} and {@link #fromLanes} convert from
 * and to an int.
 */
final class PackedBytes {

    // These read or write several bytes of a byte[] as one int or long. The index counts bytes.
    //
    //   byte[]           | 11 | 22 | 33 | 44 |    first byte on the left
    //   big endian       | 11 | 22 | 33 | 44 |    same order
    //   little endian    | 44 | 33 | 22 | 11 |    first byte on the right, << moves towards the end of the array
    static final VarHandle INT_BIG_ENDIAN = MethodHandles.byteArrayViewVarHandle(int[].class, BIG_ENDIAN);

    static final VarHandle INT_LITTLE_ENDIAN = MethodHandles.byteArrayViewVarHandle(int[].class, LITTLE_ENDIAN);

    static final VarHandle LONG_LITTLE_ENDIAN = MethodHandles.byteArrayViewVarHandle(long[].class, LITTLE_ENDIAN);

    // Crash course for the methods below.
    //
    // We see bytes side by side, the CPU sees one large number:
    //
    //   long    | 88 | 77 | 66 | 55 | 44 | 33 | 22 | 11 |
    //   int                         | 44 | 33 | 22 | 11 |
    //
    // The tricks make one operation on that number work as if it was done on each byte separately.
    //
    // This is known as SWAR, "SIMD within a register": vectorization done with plain int and long arithmetic. It's fast
    // because one load, one operation and one store handle several bytes. It also has no branches that depend on the
    // pixels: when the CPU guesses a branch wrong, it has to empty its pipeline and start again.
    //
    // The examples are in hexadecimal, two digits are one byte, and show only some of the bytes.
    //
    // The bitwise operators being used are:
    //   1234 & 00FF = 0034    keeps the bytes where the other side is FF, clears those where it's 00
    //   1200 | 0034 = 1234    puts two parts together
    //   1234 ^ 1234 = 0000    exclusive or: a bit is 1 where the two sides differ, so x ^ x is 0, and x ^ 0 is x
    //   ~00FF       = FF00    bitwise negation, flips every bit
    //   0012 << 8   = 1200    left shift, by 8 it moves every byte one place to the left; >>> is the unsigned right
    //                         shift (>> would be the signed version)
    //
    // Trick 1: add, with no carry into the next byte. Clear the top bits first, add them back at the end with ^.
    //
    //   plain          0000 0001 | 1111 1111
    //                          ^---+             the carry crosses the border
    //
    //   top bit 0      0000 0001 | 0111 1111
    //                              ^+            the carry stops in the empty place
    //
    // Trick 2: subtract, with no borrow from the next byte. Set the top bits first, correct them at the end with ^.
    //
    //   plain          0000 0101 | 0000 0010
    //                          +---^             the borrow crosses the border
    //
    //   top bit 1      1000 0101 | 1000 0010
    //                              +-^           the byte borrows from itself
    //
    // It also compares: if the top bit is still 1 afterwards, nothing was borrowed, so x was large enough.
    //
    // Trick 3: choose without an if. b ^ ((a ^ b) & mask) is mask ? a : b, for every byte:
    //
    //   mask      | FF | 00 | FF | 00 |
    //   a         | 11 | 22 | 33 | 44 |
    //   b         | 55 | 66 | 77 | 88 |
    //   result    | 11 | 66 | 33 | 88 |
    //
    //   FF: b ^ a ^ b = a, the two b cancel out        00: b ^ 0 = b

    // The bit masks used by the tricks above.

    // 7F is 01111111, every bit of a byte but the top one.
    private static final int LOW_BITS_INT = 0x7F7F7F7F;

    // 80 is 10000000, the top bit of a byte.
    private static final int HIGH_BITS_INT = 0x80808080;

    // Same mask pattern as LOW_BITS_INT, but covering a long.
    private static final long LOW_BITS = 0x7F7F7F7F7F7F7F7FL;

    // Same mask pattern as HIGH_BITS_INT, but covering a long.
    private static final long HIGH_BITS = 0x8080808080808080L;

    // A lane is 16 bits that hold one byte, with the upper half free, see toLanes. A long has 4 of them.
    // 00FF is the byte in each lane.
    private static final long LANE_BYTES = 0x00FF00FF00FF00FFL;

    // 8000 is the top bit of each lane.
    private static final long LANE_TOPS = 0x8000800080008000L;

    private PackedBytes() {}

    /** Adds each byte of x to the same byte of y, modulo 256, with no carry between bytes. */
    static int addBytes(int x, int y) {
        // Trick 1, for x = 01FF and y = 0103. Byte by byte: 1 + 1 = 2, and 255 + 3 = 258, which is 2 modulo 256.
        //   wanted                                   0202
        //   plain x + y                              0302    wrong, the right byte carried into the left one
        //   without the top bits   017F + 0103     = 0282    the carry stopped in the top bit of the right byte
        //   the top bits           01FF ^ 0103     = 00FC    and with & 8080 only the top bits: 0080
        //   both together          0282 ^ 0080     = 0202
        return ((x & LOW_BITS_INT) + (y & LOW_BITS_INT)) ^ ((x ^ y) & HIGH_BITS_INT);
    }

    /** Adds each byte of x to the same byte of y, modulo 256, with no carry between bytes. */
    static long addBytes(long x, long y) {
        // the same on 8 bytes, see the int version
        return ((x & LOW_BITS) + (y & LOW_BITS)) ^ ((x ^ y) & HIGH_BITS);
    }

    /** Subtracts each byte of y from the same byte of x, modulo 256, with no borrow between bytes. */
    static long subtractBytes(long x, long y) {
        // Trick 2, for x = 0502 and y = 0103. Byte by byte: 5 - 1 = 4, and 2 - 3 = -1, which is FF modulo 256.
        //   wanted                                   04FF
        //   plain x - y                              03FF    wrong, the right byte borrowed from the left one
        //   top bits of x set      8582 - 0103     = 847F    the right byte used its own top bit
        //   the correction         0502 ^ ~0103    = FBFE    and with & 8080 only the top bits: 8080
        //   both together          847F ^ 8080     = 04FF
        // The correction takes away the top bits that were set, and puts in the real ones of x and y. Here those are 0.
        return ((x | HIGH_BITS) - (y & LOW_BITS)) ^ ((x ^ ~y) & HIGH_BITS);
    }

    /**
     * Returns the Paeth predictor of each byte, given the bytes to the left, above, and above to the left. For reading,
     * where each pixel needs the result of the one before, use {@link #addPaethPredictor}.
     */
    static long paethPredictor(long left, long above, long upperLeft) {
        // Every other byte already sits in a lane of its own, once its neighbour is cleared. For the bytes 44 33 22 11:
        //   0033 0011    the even ones, after & 00FF
        //   0044 0022    the odd ones, moved right by 8 bits first
        // The odd results move back to the left, and | puts the two groups together.
        long even = paethPredictorLanes(left & LANE_BYTES, above & LANE_BYTES, upperLeft & LANE_BYTES);
        long odd = paethPredictorLanes(
                (left >>> 8) & LANE_BYTES, (above >>> 8) & LANE_BYTES, (upperLeft >>> 8) & LANE_BYTES);
        return even | (odd << 8);
    }

    /** Spreads the 4 bytes of an int over the 16 bit lanes of a long. */
    static long toLanes(int bytes) {
        // A lane is a place of 16 bits for one byte. Its upper half is free, so a sum fits. For the bytes 44 33 22 11:

        // widen to a long: 0000 0000 4433 2211. The & keeps the upper half 0, Java would copy the sign bit into it
        long lanes = bytes & 0xFFFFFFFFL;
        // move the left pair by 16 bits: 0000 4433 6633 2211, and the & clears the overlap: 0000 4433 0000 2211
        lanes = (lanes | lanes << 16) & 0x0000FFFF0000FFFFL;
        // move the left byte of each pair by 8 bits: 0044 7733 0022 3311, and without the overlap: 0044 0033 0022 0011
        return (lanes | lanes << 8) & LANE_BYTES;
    }

    /** Reverses {@link #toLanes}. */
    static int fromLanes(long lanes) {
        // The steps of toLanes backwards, from 0044 0033 0022 0011:

        // move the left byte of each pair back: 0044 4433 3322 2211, and without the overlap: 0000 4433 0000 2211
        lanes = (lanes | lanes >>> 8) & 0x0000FFFF0000FFFFL;
        // move the left pair back: 0000 4433 4433 2211, and the cast to int keeps only the right half: 4433 2211
        return (int) (lanes | lanes >>> 16);
    }

    /** Adds the Paeth predictor to each lane of x, modulo 256, for reading. All values are bytes in 16 bit lanes. */
    static long addPaethPredictor(long x, long left, long above, long upperLeft) {
        // The & drops the carry in the upper half of each lane: that is the modulo 256. For example, 200 + 100 is 300,
        // or 012C. The & leaves 2C, which is 44, and 300 - 256 is 44 too.
        return (x + paethPredictorLanes(left, above, upperLeft)) & LANE_BYTES;
    }

    /** Returns the Paeth predictor of each lane. All values are bytes in 16 bit lanes. */
    private static long paethPredictorLanes(long left, long above, long upperLeft) {
        // The Paeth rule picks the neighbour closest to p = left + above - upperLeft. With low and high the smaller
        // and the larger of left and above, p is low + high - upperLeft. As rods, for low = 2 and high = 8:
        //
        //   L low    H high    U upperLeft    p what is left    . how far off    | where p ends
        //
        //                 near high              in the middle          near low
        //   upperLeft is  7                      5                      3
        //
        //   add           LLHHHHHHHH             LLHHHHHHHH             LLHHHHHHHH
        //   take away     pppUUUUUUU             pppppUUUUU             pppppppUUU
        //
        //   low           LL.|       off by 1    LL...|     off by 3    LL.....|   off by 5
        //   upperLeft     UUU|....   off by 4    UUUUU|     exact       UUU....|   off by 4
        //   high          HHH|.....  off by 5    HHHHH|...  off by 3    HHHHHHH|.  off by 1
        //                    p = 3                    p = 5                    p = 7
        //
        //   pick          low                    upperLeft              high
        //
        // So where upperLeft falls between low and high gives the answer, with no distances:
        //
        //               low               1/3               2/3               high
        //   ------------+-----------------+-----------------+-----------------+------------
        //              pick high          |  pick upperLeft |          pick low
        //
        // Why thirds: between low and high, p is high - upperLeft away from low, upperLeft - low away from high, and
        // the difference of the two away from upperLeft. So low wins when upperLeft is at least twice as far from low
        // as from high. Past either end, the pick next to that end stays the closest.
        //
        // In the code, multiplied by 3 to avoid a division (at most 3 * 255, which fits in a lane):
        //   top third       3 * upperLeft >= low + 2 * high    triple >= sum + high
        //   bottom third    3 * upperLeft <= 2 * low + high    sum + low >= triple
        //
        // Three lanes, in decimal:
        //                                    lane A      lane B          lane C
        //   left                                 50          90             100
        //   above                                60         100              60
        //   upperLeft                            80          80              80
        //   sum                                 110         190             160
        //   triple                              240         240             240
        //   low                                  50          90              60
        //   high                                 60         100             100
        //   useLow, triple >= sum + high   yes, 170     no, 290         no, 260
        //   useHigh, sum + low >= triple    no, 160    yes, 280         no, 220
        //   predictor                       50, low   100, high   80, upperLeft
        //
        // The formula comes from stb_image, https://github.com/nothings/stb
        long sum = left + above;
        long triple = upperLeft * 3;
        long leftIsHigh = notBelowLanes(left, above);
        long low = left ^ ((left ^ above) & leftIsHigh);
        long high = left ^ above ^ low;
        // both are yes only when left, above and upperLeft are equal, and then trick 3 still gives that value
        long useLow = notBelowLanes(triple, sum + high);
        long useHigh = notBelowLanes(sum + low, triple);
        // trick 3 twice: start from upperLeft, replace it with low or high where the mask says so
        return upperLeft ^ ((low ^ upperLeft) & useLow) ^ ((high ^ upperLeft) & useHigh);
    }

    /** Returns 0x00FF in each lane where x is at least y, and 0 in the others. All values must be below 0x8000. */
    private static long notBelowLanes(long x, long y) {
        // Is x at least y? Set the top bit of the lane, subtract, and see if the top bit is still there:
        //   8 >= 5    8008 - 0005 = 8003    still there, x was large enough: yes
        //   5 >= 8    8005 - 0008 = 7FFD    gone, x had to borrow from it: no
        long kept = ((x | LANE_TOPS) - y) & LANE_TOPS;
        // Turn the answer into a mask:    yes     no
        //   kept                          8000    0000
        //   one                           0001    0000
        //   (one << 8) - one              00FF    0000    for yes, 0100 - 0001
        long one = kept >>> 15;
        return (one << 8) - one;
    }
}
