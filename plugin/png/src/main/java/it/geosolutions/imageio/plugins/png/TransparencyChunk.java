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

import java.awt.image.IndexColorModel;
import java.io.IOException;
import java.io.OutputStream;
import javax.imageio.IIOException;

/**
 * The tRNS chunk, see the PNG specification section 11.3.2.1. For a palette image it has one alpha per palette entry,
 * possibly fewer than the entries. For gray and RGB images it has the one colour that's transparent, so
 * {@link #alphas()} doesn't apply to them.
 */
final class TransparencyChunk extends Chunk {

    private final byte[] data;

    TransparencyChunk(byte[] data) {
        super(ChunkType.TRNS, data.length);
        this.data = data;
    }

    /** Returns the alphas of the colour model, or null when it has none. */
    static TransparencyChunk fromColorModel(IndexColorModel icm) {
        if (!icm.hasAlpha()) {
            return null;
        }
        byte[] alphas = new byte[icm.getMapSize()];
        icm.getAlphas(alphas);
        return new TransparencyChunk(alphas);
    }

    /** Reads the data of a tRNS chunk of any colour type, once its length is checked: one alpha per entry at most. */
    static TransparencyChunk read(ChunkInput in, int length) throws IOException {
        if (length > PaletteChunk.MAX_ENTRIES) {
            throw new IIOException("Invalid PNG tRNS length, length=" + length);
        }
        return new TransparencyChunk(in.readData(length));
    }

    /** Returns the alphas of a palette image. For other images these are the raw bytes of the chunk. */
    byte[] alphas() {
        return data;
    }

    void write(OutputStream out) throws IOException {
        write(out, ChunkType.TRNS, data, data.length);
    }
}
