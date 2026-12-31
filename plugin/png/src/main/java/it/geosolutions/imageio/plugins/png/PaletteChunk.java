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

import java.awt.image.DataBuffer;
import java.awt.image.IndexColorModel;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;
import javax.imageio.IIOException;
import javax.imageio.ImageTypeSpecifier;

/** The PLTE chunk: red, green and blue of each palette entry, see the PNG specification section 11.2.3. */
final class PaletteChunk extends Chunk {

    static final int MAX_ENTRIES = 256;

    private final byte[] rgb;

    PaletteChunk(byte[] rgb) {
        super(ChunkType.PLTE, rgb.length);
        this.rgb = rgb;
    }

    /** Tells whether a PNG palette image of this bit depth can hold the palette of the colour model. */
    static boolean isSupported(IndexColorModel icm, int bitDepth) {
        return bitDepth <= 8 && icm.getMapSize() <= 1 << bitDepth;
    }

    /** Returns the palette of the colour model, which must be {@link #isSupported supported} at the bit depth. */
    static PaletteChunk fromColorModel(IndexColorModel icm, int bitDepth) {
        int size = icm.getMapSize();
        if (!isSupported(icm, bitDepth)) {
            throw new IllegalArgumentException(
                    "PNG palette images need a bit depth up to 8 and at most 2^bitDepth entries, bitDepth=" + bitDepth
                            + ", paletteSize=" + size);
        }
        byte[] rgb = new byte[size * 3];
        for (int i = 0; i < size; i++) {
            rgb[i * 3] = (byte) icm.getRed(i);
            rgb[i * 3 + 1] = (byte) icm.getGreen(i);
            rgb[i * 3 + 2] = (byte) icm.getBlue(i);
        }
        return new PaletteChunk(rgb);
    }

    /** Reads the data of a PLTE chunk of any colour type, once its length is checked. */
    static PaletteChunk read(ChunkInput in, int length) throws IOException {
        if (length == 0 || length % 3 != 0 || length > MAX_ENTRIES * 3) {
            throw new IIOException("Invalid PNG PLTE length, length=" + length);
        }
        return new PaletteChunk(in.readData(length));
    }

    /** Checks the chunks of a palette image once the first IDAT is reached; either may be null. */
    static void checkPaletteImage(PaletteChunk palette, TransparencyChunk transparency) throws IIOException {
        if (palette == null) {
            throw new IIOException("PNG palette image has no PLTE chunk before IDAT");
        }
        int entries = palette.rgb.length / 3;
        if (transparency != null && transparency.alphas().length > entries) {
            throw new IIOException("PNG tRNS is longer than the palette, tRNS=" + transparency.alphas().length
                    + ", entries=" + entries);
        }
    }

    byte[] rgb() {
        return rgb;
    }

    void write(OutputStream out) throws IOException {
        write(out, ChunkType.PLTE, rgb, rgb.length);
    }

    /**
     * Returns the image type that the JDK PNG reader gives an image with this palette, the unused palette entries
     * included. transparency may be null.
     */
    ImageTypeSpecifier toImageType(int bitDepth, TransparencyChunk transparency) {
        // The JDK takes the PLTE entries up to the bit depth and rounds the arrays up to 2, 4, 16 or 256 entries with
        // zeros. Then it repeats the last entry up to 2^bitDepth, and pads the tRNS alphas with 255.
        int entries = Math.min(rgb.length / 3, 1 << bitDepth);
        int rounded = entries > 16 ? 256 : entries > 4 ? 16 : entries > 2 ? 4 : 2;
        int size = 1 << bitDepth;
        byte[] red = new byte[size];
        byte[] green = new byte[size];
        byte[] blue = new byte[size];
        for (int i = 0; i < size; i++) {
            int entry = i < rounded ? i : rounded - 1;
            if (entry < entries) {
                red[i] = rgb[entry * 3];
                green[i] = rgb[entry * 3 + 1];
                blue[i] = rgb[entry * 3 + 2];
            }
        }
        byte[] alpha = null;
        if (transparency != null) {
            byte[] trns = transparency.alphas();
            alpha = new byte[size];
            Arrays.fill(alpha, (byte) 255);
            System.arraycopy(trns, 0, alpha, 0, Math.min(trns.length, rounded));
        }
        return ImageTypeSpecifier.createIndexed(red, green, blue, alpha, bitDepth, DataBuffer.TYPE_BYTE);
    }
}
