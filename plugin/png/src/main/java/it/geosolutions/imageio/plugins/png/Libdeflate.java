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

import com.fulcrumgenomics.jlibdeflate.DecompressionResult;
import com.fulcrumgenomics.jlibdeflate.LibdeflateCompressor;
import com.fulcrumgenomics.jlibdeflate.LibdeflateDecompressor;
import java.io.IOException;
import java.io.OutputStream;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.imageio.IIOException;

/**
 * Compresses and decompresses image data with libdeflate. It's optional: check {@link #AVAILABLE} first, and use
 * java.util.zip when it's false. Also check the size against {@link #MAX_ONE_CALL_BYTES}.
 */
final class Libdeflate {

    // Keep every use of the jlibdeflate classes in here: the other PNG classes must load when its jar is missing.

    private static final Logger LOGGER = Logger.getLogger(Libdeflate.class.getName());

    /** System property that turns libdeflate off when set to {@code false}. */
    static final String ENABLED_PROPERTY = "it.geosolutions.imageio.libdeflate";

    /** System property that sets {@link #MAX_ONE_CALL_BYTES}. */
    static final String MAX_ONE_CALL_BYTES_PROPERTY = "it.geosolutions.imageio.libdeflate.maxOneCallBytes";

    /** Holds a 1448 x 1448 RGBA image, since each row also carries its filter byte. */
    static final long DEFAULT_MAX_ONE_CALL_BYTES = 8L * 1024 * 1024;

    /** Leaves room for the compressed array, which is larger than the filtered image. */
    private static final long LARGEST_MAX_ONE_CALL_BYTES = Integer.MAX_VALUE / 2;

    /**
     * Largest filtered image, in bytes, that's compressed or decompressed with a single libdeflate call. Larger images
     * stream through java.util.zip, with memory bounded by a row.
     *
     * <p>One call needs both the filtered image and its compressed form in memory. At the limit that's about twice the
     * limit per image. A small hostile file can ask for all of it, because deflate expands up to 1032 times.
     *
     * <p>Set it with {@link #MAX_ONE_CALL_BYTES_PROPERTY}. With 0 every image streams.
     */
    static final long MAX_ONE_CALL_BYTES = parseMaxOneCallBytes(System.getProperty(MAX_ONE_CALL_BYTES_PROPERTY));

    /**
     * Tells whether libdeflate can be used. It's false when the jlibdeflate jar or its native library is missing, or
     * when {@link #ENABLED_PROPERTY} turns it off.
     */
    static final boolean AVAILABLE = checkAvailable();

    private Libdeflate() {}

    /** Returns the default for null, and fails on a value that is not a number of bytes in the allowed range. */
    static long parseMaxOneCallBytes(String value) {
        return SystemProperties.parseLong(
                MAX_ONE_CALL_BYTES_PROPERTY, value, DEFAULT_MAX_ONE_CALL_BYTES, 0, LARGEST_MAX_ONE_CALL_BYTES);
    }

    private static boolean checkAvailable() {
        if ("false".equalsIgnoreCase(System.getProperty(ENABLED_PROPERTY))) {
            return false;
        }
        // the native loader fails with a LinkageError, or a RuntimeException when it cannot extract the library
        try (LibdeflateDecompressor decompressor = new LibdeflateDecompressor()) {
            return true;
        } catch (LinkageError | RuntimeException e) {
            LOGGER.info("libdeflate native library cannot be loaded, using java.util.zip, cause=" + e);
            LOGGER.log(Level.FINE, "libdeflate native library load failure", e);
            return false;
        }
    }

    /** Compresses the first length bytes of data at the given level and writes the zlib stream as one IDAT chunk. */
    static void writeIdat(OutputStream out, byte[] data, int length, int level) throws IOException {
        try (LibdeflateCompressor compressor = new LibdeflateCompressor(level)) {
            byte[] compressed = ArrayCache.COMPRESSED.take(compressor.zlibCompressBound(length));
            try {
                int compressedLength = compress(compressor, data, length, compressed);
                Chunk.write(out, ChunkType.IDAT, compressed, compressedLength);
            } finally {
                ArrayCache.COMPRESSED.give(compressed);
            }
        }
    }

    /** Compresses the first length bytes of data into compressed and returns the length of the zlib stream. */
    static int compress(LibdeflateCompressor compressor, byte[] data, int length, byte[] compressed)
            throws IIOException {
        int compressedLength = compressor.zlibCompress(data, 0, length, compressed, 0, compressed.length);
        if (compressedLength <= 0) {
            throw new IIOException("Cannot deflate PNG image data, dataLength=" + length + ", capacity="
                    + compressed.length + ", result=" + compressedLength);
        }
        return compressedLength;
    }

    /**
     * Inflates the zlib stream in the first length bytes of compressed into the first filteredLength bytes of filtered.
     *
     * @throws IIOException when the stream is invalid or doesn't inflate to exactly filteredLength bytes
     */
    static void inflate(byte[] compressed, int length, byte[] filtered, int filteredLength) throws IIOException {
        int produced;
        try (LibdeflateDecompressor decompressor = new LibdeflateDecompressor()) {
            DecompressionResult result =
                    decompressor.zlibDecompressEx(compressed, 0, length, filtered, 0, filteredLength);
            produced = result.outputBytesProduced();
        } catch (RuntimeException e) {
            // LibdeflateException is not named here: catching it would load the class when this class is verified
            throw new IIOException(
                    "Cannot inflate PNG image data, expected=" + filteredLength + ", compressed=" + length, e);
        }
        if (produced != filteredLength) {
            throw new IIOException(
                    "PNG image data is shorter than expected, expected=" + filteredLength + ", actual=" + produced);
        }
    }
}
