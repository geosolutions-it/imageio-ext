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
import java.util.zip.CRC32;

/**
 * A PNG chunk: its type and the length of its data. The chunks whose content this package uses have a subclass, which
 * also gives access to the data.
 *
 * <p>Section numbers in this package come from the PNG specification, second edition: W3C Recommendation of 10 November
 * 2003. ISO/IEC 15948:2004 has the same text.
 */
class Chunk {

    private final ChunkType type;

    private final int length;

    Chunk(ChunkType type, int length) {
        this.type = type;
        this.length = length;
    }

    ChunkType type() {
        return type;
    }

    int length() {
        return length;
    }

    /**
     * Reads the next chunk. PLTE, tRNS and tEXt come back as their subclass, with the data read, so only the CRC is
     * left in the stream. Any other chunk comes back as a plain Chunk with its data still in the stream, for the caller
     * to read or skip. So does a tEXt chunk longer than {@link TextChunk#MAX_READ_BYTES}.
     */
    static Chunk read(ChunkInput in) throws IOException {
        int length = in.readLength();
        ChunkType type = in.readType();
        if (type.equals(ChunkType.PLTE)) {
            return PaletteChunk.read(in, length);
        }
        if (type.equals(ChunkType.TRNS)) {
            return TransparencyChunk.read(in, length);
        }
        if (type.equals(ChunkType.TEXT) && length <= TextChunk.MAX_READ_BYTES) {
            return TextChunk.read(in, length);
        }
        return new Chunk(type, length);
    }

    /** Writes a chunk with the first length bytes of data as its content, see the PNG specification section 5.3. */
    static void write(OutputStream out, ChunkType type, byte[] data, int length) throws IOException {
        byte[] lengthAndType = new byte[8];
        putInt(lengthAndType, 0, length);
        putInt(lengthAndType, 4, type.code());
        CRC32 crc = new CRC32();
        crc.update(lengthAndType, 4, 4);
        crc.update(data, 0, length);
        byte[] crcBytes = new byte[4];
        putInt(crcBytes, 0, (int) crc.getValue());
        out.write(lengthAndType);
        out.write(data, 0, length);
        out.write(crcBytes);
    }

    static void putInt(byte[] bytes, int offset, int value) {
        bytes[offset] = (byte) (value >>> 24);
        bytes[offset + 1] = (byte) (value >>> 16);
        bytes[offset + 2] = (byte) (value >>> 8);
        bytes[offset + 3] = (byte) value;
    }
}
