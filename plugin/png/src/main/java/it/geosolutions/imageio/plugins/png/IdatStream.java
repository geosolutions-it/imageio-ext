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

import java.io.IOException;
import java.io.InputStream;
import javax.imageio.IIOException;

/**
 * The image data of a PNG file: the content of its consecutive IDAT chunks as one stream, see the PNG specification
 * section 10. Read it either as a stream, with the array read methods only, or in one go with {@link #readAll}.
 *
 * <p>The file may end right after the data of an IDAT chunk, even inside its CRC or the next chunk header: that ends
 * the image data without an error.
 */
final class IdatStream extends InputStream {

    private final ChunkInput in;

    /** Bytes of the current IDAT chunk not read yet. */
    private int remaining;

    private boolean ended;

    private int collected;

    IdatStream(ChunkInput in, int firstLength) {
        this.in = in;
        this.remaining = firstLength;
    }

    /** Returns the bytes of the current IDAT chunk not read yet: before any read, the length of the first one. */
    int remaining() {
        return remaining;
    }

    /**
     * Returns an array with the data of every IDAT chunk. It can be longer than the data: {@link #collected()} gives
     * the number of bytes to use. Give the array back to {@link ArrayCache#COMPRESSED} after use.
     *
     * @throws IIOException when the chunks add up to more than maxBytes; filteredSize is only for the message
     */
    byte[] readAll(long filteredSize, long maxBytes) throws IOException {
        // size not known yet: take any kept array, readData grows it
        byte[] compressed = ArrayCache.COMPRESSED.take(0);
        do {
            if (collected + (long) remaining > maxBytes) {
                throw new IIOException("PNG IDAT data is larger than the image can need, filteredSize=" + filteredSize
                        + ", idatBytes=" + (collected + (long) remaining));
            }
            compressed = in.readData(compressed, collected, remaining);
            collected += remaining;
            remaining = 0;
        } while (nextChunk());
        return compressed;
    }

    /** Returns the bytes of data that {@link #readAll} has put in its array. */
    int collected() {
        return collected;
    }

    @Override
    public int read(byte[] b, int off, int len) throws IOException {
        while (remaining == 0) {
            if (!nextChunk()) {
                return -1;
            }
        }
        int read = in.read(b, off, Math.min(len, remaining));
        if (read < 0) {
            throw new IIOException("Truncated PNG stream inside an IDAT chunk, missing=" + remaining);
        }
        remaining -= read;
        return read;
    }

    @Override
    public int read() {
        // InflaterInputStream only calls the array read
        throw new UnsupportedOperationException();
    }

    /** Moves to the next IDAT chunk once the current one is read, returning false when the IDAT chunks end. */
    private boolean nextChunk() throws IOException {
        if (ended) {
            return false;
        }
        int length = in.nextIdatLength();
        if (length < 0) {
            ended = true;
            return false;
        }
        remaining = length;
        return true;
    }
}
