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
import java.io.OutputStream;
import java.nio.ByteBuffer;
import javax.imageio.IIOException;

/** The IHDR chunk, see the PNG specification section 11.2.2. */
final class HeaderChunk extends Chunk {

    /** Length of the IHDR data. */
    static final int LENGTH = 13;

    /** Largest row the reader accepts, leaving room for the filter byte and array header. */
    private static final long MAX_ROW_BYTES = Integer.MAX_VALUE - 8;

    private final int width;

    private final int height;

    private final int bitDepth;

    private final ColorType colorType;

    private final boolean interlaced;

    private HeaderChunk(int width, int height, int bitDepth, ColorType colorType, boolean interlaced) {
        super(ChunkType.IHDR, LENGTH);
        this.width = width;
        this.height = height;
        this.bitDepth = bitDepth;
        this.colorType = colorType;
        this.interlaced = interlaced;
    }

    /**
     * Reads the IHDR chunk that must come first in the stream, up to its CRC, refusing any value the specification does
     * not allow and rows the reader cannot hold.
     */
    static HeaderChunk read(ChunkInput in) throws IOException {
        int length = in.readLength();
        if (!in.readType().equals(ChunkType.IHDR) || length != LENGTH) {
            throw new IIOException("PNG stream does not start with a valid IHDR chunk, length=" + length);
        }
        return parse(in.readData(length));
    }

    private static HeaderChunk parse(byte[] data) throws IIOException {
        ByteBuffer buffer = ByteBuffer.wrap(data);
        int width = buffer.getInt();
        int height = buffer.getInt();
        int bitDepth = buffer.get() & 0xFF;
        int colorCode = buffer.get() & 0xFF;
        int compression = buffer.get() & 0xFF;
        int filterMethod = buffer.get() & 0xFF;
        int interlace = buffer.get() & 0xFF;
        ColorType colorType = ColorType.fromCode(colorCode);
        String error = check(width, height, bitDepth, colorType, colorCode);
        if (error != null) {
            throw new IIOException(error);
        }
        if (compression != 0 || filterMethod != 0 || interlace > 1) {
            throw new IIOException("Unknown PNG method, compression=" + compression + ", filter=" + filterMethod
                    + ", interlace=" + interlace);
        }
        HeaderChunk header = new HeaderChunk(width, height, bitDepth, colorType, interlace == 1);
        long rowBytes = header.rowBytes();
        if (rowBytes > MAX_ROW_BYTES) {
            throw new IIOException("PNG row is too long, width=" + width + ", rowBytes=" + rowBytes);
        }
        return header;
    }

    /** Returns the header of a non interlaced image, refusing a combination the specification does not allow. */
    static HeaderChunk of(int width, int height, int bitDepth, ColorType colorType) {
        String error = check(width, height, bitDepth, colorType, colorType.code());
        if (error != null) {
            throw new IllegalArgumentException(error);
        }
        return new HeaderChunk(width, height, bitDepth, colorType, false);
    }

    /**
     * Returns why the size, bit depth or colour type is invalid, or null when they are valid; colorType null when
     * colorCode names none.
     */
    private static String check(int width, int height, int bitDepth, ColorType colorType, int colorCode) {
        if (width <= 0 || height <= 0) {
            return "Invalid PNG size, width=" + width + ", height=" + height;
        }
        if (colorType == null || !colorType.isValidBitDepth(bitDepth)) {
            return "Invalid PNG bit depth for colour type, bitDepth=" + bitDepth + ", colorType=" + colorCode;
        }
        return null;
    }

    /** Writes IHDR with compression, filter and interlace method 0: deflate, adaptive filtering, no interlace. */
    void write(OutputStream out) throws IOException {
        byte[] data = new byte[LENGTH];
        putInt(data, 0, width);
        putInt(data, 4, height);
        data[8] = (byte) bitDepth;
        data[9] = (byte) colorType.code();
        write(out, ChunkType.IHDR, data, data.length);
    }

    int width() {
        return width;
    }

    int height() {
        return height;
    }

    int bitDepth() {
        return bitDepth;
    }

    ColorType colorType() {
        return colorType;
    }

    boolean interlaced() {
        return interlaced;
    }

    /** Returns the bytes of a row without its filter byte. */
    long rowBytes() {
        return PNGRowReader.rowBytes(width, colorType.channels() * bitDepth);
    }

    /**
     * Returns the bytes per complete pixel, at least 1: the distance to the left byte in the filters, see section 9.2.
     */
    int bytesPerPixel() {
        return Math.max(1, colorType.channels() * bitDepth / 8);
    }

    /** Returns the bytes of all rows with their filter bytes, the inflated size of the image data. */
    long filteredSize() {
        return (rowBytes() + 1) * height;
    }
}
