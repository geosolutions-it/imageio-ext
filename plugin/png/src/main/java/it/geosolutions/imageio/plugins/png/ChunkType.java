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

import java.nio.charset.StandardCharsets;

/** The type of a PNG chunk: four ASCII letters read as a big endian int, see the PNG specification section 5.3. */
record ChunkType(int code) {

    /** The bit that makes the first letter lower case: a is 0x61, A is 0x41. */
    private static final int LOWER_CASE_FIRST_LETTER = 0x20000000;

    static final ChunkType IHDR = of("IHDR");

    static final ChunkType PLTE = of("PLTE");

    static final ChunkType TRNS = of("tRNS");

    static final ChunkType TEXT = of("tEXt");

    static final ChunkType IDAT = of("IDAT");

    static final ChunkType IEND = of("IEND");

    static ChunkType of(String letters) {
        return new ChunkType(
                letters.charAt(0) << 24 | letters.charAt(1) << 16 | letters.charAt(2) << 8 | letters.charAt(3));
    }

    /** Tells whether a decoder must know the chunk to decode the image: the first letter is upper case, section 5.4. */
    boolean isCritical() {
        return (code & LOWER_CASE_FIRST_LETTER) == 0;
    }

    /** Returns the four letters, or the code in hex when a byte is not an ASCII letter, so messages stay printable. */
    @Override
    public String toString() {
        byte[] letters = {(byte) (code >>> 24), (byte) (code >>> 16), (byte) (code >>> 8), (byte) code};
        for (byte letter : letters) {
            if (!(letter >= 'A' && letter <= 'Z' || letter >= 'a' && letter <= 'z')) {
                return String.format("0x%08X", code);
            }
        }
        return new String(letters, StandardCharsets.US_ASCII);
    }
}
