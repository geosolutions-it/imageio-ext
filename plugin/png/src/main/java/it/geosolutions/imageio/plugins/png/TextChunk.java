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
import java.nio.charset.StandardCharsets;

/** A tEXt chunk: a Latin-1 key and value, see the PNG specification section 11.3.4.3. */
final class TextChunk extends Chunk {

    private static final int MAX_KEY_BYTES = 79;

    /** Longer tEXt chunks are skipped unread. {@link PNGRowReader} also limits the text it keeps in all. */
    static final int MAX_READ_BYTES = 64 * 1024;

    private final byte[] data;

    /** Null when the chunk has no NUL after a key of 1 to 79 bytes. */
    private final String key;

    private final String value;

    /** Builds the chunk, refusing a key or value the specification does not allow. */
    TextChunk(String key, String value) {
        this(key, key.getBytes(StandardCharsets.ISO_8859_1), value, value.getBytes(StandardCharsets.ISO_8859_1));
    }

    private TextChunk(String key, byte[] keyBytes, String value, byte[] valueBytes) {
        super(ChunkType.TEXT, keyBytes.length + 1 + valueBytes.length);
        if (keyBytes.length == 0 || keyBytes.length > MAX_KEY_BYTES || key.indexOf('\0') >= 0) {
            throw new IllegalArgumentException(
                    "PNG text key must be 1 to 79 bytes without NUL, key=" + key + ", keyLength=" + keyBytes.length);
        }
        if (value.indexOf('\0') >= 0) {
            throw new IllegalArgumentException("PNG text value must not contain NUL, key=" + key);
        }
        data = new byte[length()];
        System.arraycopy(keyBytes, 0, data, 0, keyBytes.length);
        System.arraycopy(valueBytes, 0, data, keyBytes.length + 1, valueBytes.length);
        this.key = key;
        this.value = value;
    }

    private TextChunk(byte[] data) {
        super(ChunkType.TEXT, data.length);
        this.data = data;
        int nul = keyEnd(data);
        key = nul < 0 ? null : new String(data, 0, nul, StandardCharsets.ISO_8859_1);
        value = nul < 0 ? null : new String(data, nul + 1, data.length - nul - 1, StandardCharsets.ISO_8859_1);
    }

    static TextChunk read(ChunkInput in, int length) throws IOException {
        return new TextChunk(in.readData(length));
    }

    /** Returns the key, or null when the chunk has no NUL after a key of 1 to 79 bytes. */
    String key() {
        return key;
    }

    /** Returns the text after the key, or null when {@link #key()} is null. */
    String value() {
        return value;
    }

    private static int keyEnd(byte[] data) {
        for (int i = 1; i < data.length && i <= MAX_KEY_BYTES; i++) {
            if (data[i] == 0) {
                return i;
            }
        }
        return -1;
    }

    void write(OutputStream out) throws IOException {
        write(out, ChunkType.TEXT, data, data.length);
    }
}
