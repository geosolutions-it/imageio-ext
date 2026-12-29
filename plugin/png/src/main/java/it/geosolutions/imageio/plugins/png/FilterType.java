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

import static it.geosolutions.imageio.plugins.png.PackedBytes.INT_LITTLE_ENDIAN;
import static it.geosolutions.imageio.plugins.png.PackedBytes.LONG_LITTLE_ENDIAN;
import static it.geosolutions.imageio.plugins.png.PackedBytes.addBytes;
import static it.geosolutions.imageio.plugins.png.PackedBytes.addPaethPredictor;
import static it.geosolutions.imageio.plugins.png.PackedBytes.fromLanes;
import static it.geosolutions.imageio.plugins.png.PackedBytes.subtractBytes;
import static it.geosolutions.imageio.plugins.png.PackedBytes.toLanes;

import javax.imageio.IIOException;

/**
 * The PNG row filters, see the PNG specification section 9.2. {@link PNGWriter} applies the chosen one to every row of
 * the image. The choice changes the size of the file and the time to write and read it, never the pixels.
 * {@link #FILTER_DEFAULT} chooses one from the image type.
 */
public enum FilterType {
    // Fast loops. The loops over row bytes here, in PNGReader, in PNGWriter and in RasterByteABGRProvider are written
    // so that the C2 compiler makes fast code from them. A loop written another way gives the same bytes and passes
    // every test, but it can run several times slower. Two rules apply:
    //
    // Don't write a byte loop that reads bytes it wrote a few steps before. On Java 17 and 21, C2 turns it into vector
    // code that runs 7 to 15 times slower than plain code. Each vector load has to wait for the bytes the loop has just
    // stored. Work on int or long values with the methods of PackedBytes, or pixel by pixel.
    //
    // Keep each loop in its own small method. Inside a large method, the same loop compiles to slower code.
    //
    // Before changing one of these loops, run PNGTileBenchmark from the test sources on every supported Java version.
    // Compare decode and encode of the RGBA and RGB tiles, for the filter the loop handles. Drop a rule when no
    // supported Java version needs it anymore.

    // In the order of their filter type byte: code() relies on it.
    FILTER_NONE,
    FILTER_SUB,
    FILTER_UP,
    FILTER_AVERAGE,
    FILTER_PAETH,
    /**
     * Paeth, or none for palette images, bit depths below 8 and images with both sides under 8 pixels. PNGJ 2.0.1 made
     * the same choice.
     */
    FILTER_DEFAULT;

    /** Returns the filter type byte written in front of each row. */
    int code() {
        return ordinal();
    }

    /** Returns the filter to use for an image of the given size and pixel type, never {@link #FILTER_DEFAULT}. */
    FilterType resolve(int width, int height, int bitDepth, boolean indexed) {
        if (this != FILTER_DEFAULT) {
            return this;
        }
        if (indexed || bitDepth < 8 || (height < 8 && width < 8)) {
            return FILTER_NONE;
        }
        return FILTER_PAETH;
    }

    /**
     * Writes the filtered row into out, starting at start, without the filter type byte. above is the unfiltered row
     * above, all zeros for the first row; bpp is the bytes per pixel, at least 1. Not for {@link #FILTER_DEFAULT}: call
     * {@link #resolve} first.
     */
    void filter(byte[] row, byte[] above, int bpp, byte[] out, int start) {
        // Keep the loops here and in unfilter as they are, and where they are: they measured fastest on Java 17, 21 and
        // 25. There's one switch method per direction, and the loops on int and long values have their own methods. One
        // method per constant measured up to 7% slower on RGB Sub decode. See the note on fast loops at the top.
        int length = row.length;
        switch (this) {
            case FILTER_NONE:
                System.arraycopy(row, 0, out, start, length);
                break;
            case FILTER_SUB:
                System.arraycopy(row, 0, out, start, Math.min(bpp, length));
                subtractRows(row, bpp, row, 0, out, start + bpp, length - bpp);
                break;
            case FILTER_UP:
                subtractRows(row, 0, above, 0, out, start, length);
                break;
            case FILTER_AVERAGE:
                // Keep the first pixel apart: against an i >= bpp test per byte, this cuts RGBA Average encode time
                // by 7% on Java 21. With no left neighbour, the prediction is half the byte above.
                for (int i = 0; i < bpp; i++) {
                    out[start + i] = (byte) (row[i] - ((above[i] & 0xFF) >> 1));
                }
                for (int i = bpp; i < length; i++) {
                    out[start + i] = (byte) (row[i] - (((row[i - bpp] & 0xFF) + (above[i] & 0xFF)) >> 1));
                }
                break;
            case FILTER_PAETH:
                // The first pixel has no left and upper left neighbours: the predictor is the byte above.
                for (int i = 0; i < bpp; i++) {
                    out[start + i] = (byte) (row[i] - above[i]);
                }
                filterPaeth(row, above, bpp, out, start);
                break;
            default:
                throw new IllegalStateException("Filter is not resolved, filter=" + this);
        }
    }

    /**
     * Reverses the filter named by the filter type byte at start - 1, in place on length bytes of row from start, with
     * the unfiltered row above at aboveStart.
     *
     * @throws IIOException when the filter type byte is invalid; rowIndex is only for the message
     */
    static void unfilter(byte[] row, int start, byte[] above, int aboveStart, int bpp, int length, int rowIndex)
            throws IIOException {
        // Keep the loops as they are, see the comment in filter.
        int filter = row[start - 1] & 0xFF;
        switch (filter) {
            case 0:
                break;
            case 1:
                if (bpp == 4) {
                    unfilterSubFourBytes(row, start, length);
                } else {
                    unfilterSub(row, start, bpp, length);
                }
                break;
            case 2:
                unfilterUp(row, start, above, aboveStart, length);
                break;
            case 3:
                // Keep the i >= bpp test: without it C2 vectorises the loop, and RGBA Average decode is 3 times
                // slower on Java 21.
                for (int i = 0; i < length; i++) {
                    int left = i >= bpp ? row[start + i - bpp] & 0xFF : 0;
                    row[start + i] += (byte) ((left + (above[aboveStart + i] & 0xFF)) >> 1);
                }
                break;
            case 4:
                if (bpp == 4) {
                    unfilterPaethFourBytes(row, start, above, aboveStart, length);
                    break;
                }
                // Keep the first pixel apart: against an i >= bpp test per byte, this cuts RGB Paeth decode time by 7%
                // on Java 21. With no left and upper left neighbours, the predictor is the byte above.
                for (int i = 0; i < bpp; i++) {
                    row[start + i] += above[aboveStart + i];
                }
                for (int i = bpp; i < length; i++) {
                    int left = row[start + i - bpp] & 0xFF;
                    int upperLeft = above[aboveStart + i - bpp] & 0xFF;
                    row[start + i] += (byte) paethPredictor(left, above[aboveStart + i] & 0xFF, upperLeft);
                }
                break;
            default:
                throw new IIOException("Invalid PNG filter type, row=" + rowIndex + ", filterType=" + filter);
        }
    }

    /** Returns whichever of left, above and upper left is closest to left + above - upper left. */
    static int paethPredictor(int left, int above, int upperLeft) {
        int estimate = left + above - upperLeft;
        int distanceLeft = Math.abs(estimate - left);
        int distanceAbove = Math.abs(estimate - above);
        int distanceUpperLeft = Math.abs(estimate - upperLeft);
        if (distanceLeft <= distanceAbove && distanceLeft <= distanceUpperLeft) {
            return left;
        }
        if (distanceAbove <= distanceUpperLeft) {
            return above;
        }
        return upperLeft;
    }

    /** Writes the bytes of first minus the bytes of second, modulo 256, for length bytes from the given starts. */
    private static void subtractRows(
            byte[] first, int firstStart, byte[] second, int secondStart, byte[] out, int outStart, int length) {
        // 8 bytes per long cut RGB Sub encode time by 6 to 8% on Java 17, 21 and 25 against a byte loop.
        int i = 0;
        for (; i <= length - 8; i += 8) {
            long x = (long) LONG_LITTLE_ENDIAN.get(first, firstStart + i);
            long y = (long) LONG_LITTLE_ENDIAN.get(second, secondStart + i);
            long difference = subtractBytes(x, y);
            LONG_LITTLE_ENDIAN.set(out, outStart + i, difference);
        }
        for (; i < length; i++) {
            out[outStart + i] = (byte) (first[firstStart + i] - second[secondStart + i]);
        }
    }

    /** Applies the Paeth filter to the row after its first pixel. */
    private static void filterPaeth(byte[] row, byte[] above, int bpp, byte[] out, int start) {
        // 8 bytes per long, then byte by byte, cut Paeth encode time by 12 to 25% on Java 17, 21 and 25 against a byte
        // loop.
        int i = bpp;
        for (; i <= row.length - 8; i += 8) {
            long pixels = (long) LONG_LITTLE_ENDIAN.get(row, i);
            long left = (long) LONG_LITTLE_ENDIAN.get(row, i - bpp);
            long up = (long) LONG_LITTLE_ENDIAN.get(above, i);
            long upperLeft = (long) LONG_LITTLE_ENDIAN.get(above, i - bpp);
            long difference = subtractBytes(pixels, PackedBytes.paethPredictor(left, up, upperLeft));
            LONG_LITTLE_ENDIAN.set(out, start + i, difference);
        }
        for (; i < row.length; i++) {
            int predictor = paethPredictor(row[i - bpp] & 0xFF, above[i] & 0xFF, above[i - bpp] & 0xFF);
            out[start + i] = (byte) (row[i] - predictor);
        }
    }

    /** Reverses the Sub filter for 4 byte pixels. The length must be a multiple of 4. */
    private static void unfilterSubFourBytes(byte[] row, int start, int length) {
        // One pixel per int cuts RGBA Sub decode time by about 78% on Java 17, 21 and 25, against a byte loop over the
        // row. Don't merge this into unfilterSub: the long loop there gives the same bytes, but it adds 12% to RGBA
        // Sub decode time on Java 17 and 8% on Java 21.
        int left = (int) INT_LITTLE_ENDIAN.get(row, start);
        for (int i = start + 4, end = start + length; i < end; i += 4) {
            left = addBytes((int) INT_LITTLE_ENDIAN.get(row, i), left);
            INT_LITTLE_ENDIAN.set(row, i, left);
        }
    }

    /** Reverses the Sub filter for pixels of any length. */
    private static void unfilterSub(byte[] row, int start, int bpp, int length) {
        // Don't replace this with a plain byte loop: it's several times slower on Java 17 and 21. See the note on
        // fast loops at the top.
        // Rows go 8 bytes at a time, in a long. On Java 17 that cuts Sub decode time by 28 to 42% for RGB and by 59%
        // for palette images, against going pixel by pixel.
        // Each result byte is a sum: the byte at the same place in this pixel, plus the ones in all pixels before it.
        // Adding the long shifted by 1, 2 and 4 pixels gives the sum inside the long. The rest comes from the last
        // pixel of the long before, repeated at every pixel.
        // Pixel boundaries don't matter. The left neighbour of a byte is bpp bytes before it, so it's in the same long
        // or in the last bpp bytes of the long before.
        // An 8 byte pixel fills the long, so it only needs the long before.
        int shift = 8 * bpp;
        // 1 in the low byte of each pixel position: multiplying by it copies a pixel to all of them
        long everyPixel = 0;
        for (int s = 0; s < 64; s += shift) {
            everyPixel |= 1L << s;
        }
        long previous = 0;
        int i = 0;
        for (; i <= length - 8; i += 8) {
            long sum = (long) LONG_LITTLE_ENDIAN.get(row, start + i);
            for (int s = shift; s < 64; s <<= 1) {
                sum = addBytes(sum, sum << s);
            }
            sum = addBytes(sum, (previous >>> (64 - shift)) * everyPixel);
            LONG_LITTLE_ENDIAN.set(row, start + i, sum);
            previous = sum;
        }
        for (i = Math.max(i, bpp); i < length; i++) {
            row[start + i] += row[start + i - bpp];
        }
    }

    /** Reverses the Up filter. */
    private static void unfilterUp(byte[] row, int start, byte[] above, int aboveStart, int length) {
        // 8 bytes per long, then byte by byte, cut RGBA Up decode time by 78 to 88% on Java 17, 21 and 25 against a
        // byte loop over the row.
        int i = 0;
        for (; i <= length - 8; i += 8) {
            long filtered = (long) LONG_LITTLE_ENDIAN.get(row, start + i);
            long up = (long) LONG_LITTLE_ENDIAN.get(above, aboveStart + i);
            long sum = addBytes(filtered, up);
            LONG_LITTLE_ENDIAN.set(row, start + i, sum);
        }
        for (; i < length; i++) {
            row[start + i] += above[aboveStart + i];
        }
    }

    /** Reverses the Paeth filter for 4 byte pixels. The length must be a multiple of 4. */
    private static void unfilterPaethFourBytes(byte[] row, int start, byte[] above, int aboveStart, int length) {
        // One pixel per long. Against a byte loop over the row, this cuts RGBA Paeth decode time by 50 to 61% on
        // detailed tiles and by 31 to 58% on nearly flat ones, on Java 17, 21 and 25.
        // the first pixel has no left and upper left neighbours: with zeros the predictor is the byte above
        long left = 0;
        long upperLeft = 0;
        for (int i = 0; i < length; i += 4) {
            long up = toLanes((int) INT_LITTLE_ENDIAN.get(above, aboveStart + i));
            long filtered = toLanes((int) INT_LITTLE_ENDIAN.get(row, start + i));
            left = addPaethPredictor(filtered, left, up, upperLeft);
            INT_LITTLE_ENDIAN.set(row, start + i, fromLanes(left));
            upperLeft = up;
        }
    }
}
