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

import java.io.Closeable;
import java.io.DataInputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.util.Arrays;
import javax.imageio.IIOException;

/**
 * Reads the parts of a PNG stream in order: the signature, then the length, type, data and CRC of each chunk. CRCs are
 * skipped, not checked. A stream that ends too early gives an {@link IIOException}, except in {@link #nextIdatLength}.
 * Closing it closes the stream.
 */
final class ChunkInput implements Closeable {

    private static final int READ_STEP = 8192;

    /** The 8 bytes before the first chunk, see the PNG specification section 5.2. */
    static final byte[] SIGNATURE = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};

    private final DataInputStream in;

    ChunkInput(InputStream in) {
        this.in = new DataInputStream(in);
    }

    void readSignature() throws IOException {
        if (!Arrays.equals(readData(SIGNATURE.length), SIGNATURE)) {
            throw new IIOException("Not a PNG stream, signature does not match");
        }
    }

    int readLength() throws IOException {
        long length = readInt() & 0xFFFFFFFFL;
        if (length > Integer.MAX_VALUE) {
            throw new IIOException("PNG chunk is too long, length=" + length);
        }
        return (int) length;
    }

    ChunkType readType() throws IOException {
        return new ChunkType(readInt());
    }

    private int readInt() throws IOException {
        try {
            return in.readInt();
        } catch (EOFException e) {
            throw new IIOException("Truncated PNG stream, in a chunk header", e);
        }
    }

    /**
     * Skips the CRC of the IDAT chunk just read and returns the length of the next chunk when it is an IDAT, or -1 when
     * the IDAT chunks end: another chunk follows, or the stream ends, even inside the CRC or the next chunk header.
     */
    int nextIdatLength() throws IOException {
        int type;
        long length;
        try {
            in.skipNBytes(4);
            length = in.readInt() & 0xFFFFFFFFL;
            type = in.readInt();
        } catch (EOFException e) {
            return -1;
        }
        if (type != ChunkType.IDAT.code()) {
            return -1;
        }
        if (length > Integer.MAX_VALUE) {
            throw new IIOException("PNG chunk is too long, length=" + length);
        }
        return (int) length;
    }

    byte[] readData(int length) throws IOException {
        return readData(new byte[0], 0, length);
    }

    /**
     * Reads length bytes into buffer at offset, and returns the array with the data: buffer itself, or a larger copy
     * when it was too short. A length that's larger than the data in the stream fails without allocating that much.
     */
    byte[] readData(byte[] buffer, int offset, int length) throws IOException {
        int end = offset + length;
        int position = offset;
        // Grow with the bytes actually read, never in one step to the declared length, which may be a lie.
        while (position < end) {
            if (position == buffer.length) {
                buffer = grow(buffer, position, end);
            }
            int read = in.read(buffer, position, Math.min(buffer.length, end) - position);
            if (read < 0) {
                throw new IIOException(
                        "Truncated PNG stream inside a chunk, expected=" + length + ", actual=" + (position - offset));
            }
            position += read;
        }
        return buffer;
    }

    /** Reads up to len bytes of chunk data, as {@link InputStream#read(byte[], int, int)} does. */
    int read(byte[] b, int off, int len) throws IOException {
        return in.read(b, off, len);
    }

    void skipCrc() throws IOException {
        skip(4);
    }

    void skip(long count) throws IOException {
        try {
            in.skipNBytes(count);
        } catch (EOFException e) {
            throw new IIOException("Truncated PNG stream, skipped=" + count, e);
        }
    }

    /**
     * Returns a longer copy of buffer, at most end bytes long, for a caller that has filled it up to position. Call it
     * as bytes arrive, instead of allocating a length read from the file, which may be a lie.
     */
    static byte[] grow(byte[] buffer, int position, int end) {
        int size = (int) Math.min(end, Math.max(2L * buffer.length, (long) position + READ_STEP));
        return Arrays.copyOf(buffer, size);
    }

    @Override
    public void close() throws IOException {
        in.close();
    }
}
