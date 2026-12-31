/*
 *    ImageI/O-Ext - OpenSource Java Image translation Library
 *    http://www.geo-solutions.it/
 *    https://github.com/geosolutions-it/imageio-ext
 *    (C) 2007 - 2009, GeoSolutions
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
package it.geosolutions.imageio.plugins.png.scanline;

import java.awt.image.DataBufferUShort;
import java.awt.image.IndexColorModel;
import java.awt.image.Raster;

/**
 * Scanlines of a raster with one band in a short array: 16 bit gray, or palette indexes.
 *
 * @author Andrea Aime - GeoSolutions
 */
final class RasterShortSingleBandProvider extends AbstractScanlineProvider {

    final short[] shorts;

    public RasterShortSingleBandProvider(Raster raster) {
        super(raster, 16, raster.getWidth() * 2, 1);
        this.shorts = ((DataBufferUShort) raster.getDataBuffer()).getData();
    }

    public RasterShortSingleBandProvider(Raster raster, int bidDepth, int scanlineLength, IndexColorModel palette) {
        super(raster, bidDepth, scanlineLength, 1, palette);
        this.shorts = ((DataBufferUShort) raster.getDataBuffer()).getData();
    }

    public void next(final byte[] scanline, final int offset, final int length) {
        int shortsIdx = cursor.next();
        if (cursor.firstBit != 0) {
            copyShifted(shortsIdx, scanline, offset, length);
            return;
        }
        int i = offset;
        int max = offset + length;
        while (i < max) {
            short gray = shorts[shortsIdx++];
            scanline[i++] = (byte) ((gray >> 8) & 0xFF);
            if (i < max) {
                scanline[i++] = (byte) (gray & 0xFF);
            }
        }
    }

    /** Copies a row that starts inside a short: 16 bits of the PNG row have bits of two shorts of the raster. */
    private void copyShifted(int position, byte[] scanline, int offset, int length) {
        final int shift = cursor.firstBit;
        for (int i = 0; i < length; i += 2) {
            final int left = shorts[position++] << shift;
            // the last pixel of the raster can be in the last short of the array
            final int right = position < shorts.length ? (shorts[position] & 0xFFFF) >> (16 - shift) : 0;
            final int pixels = left | right;
            scanline[offset + i] = (byte) (pixels >> 8);
            if (i + 1 < length) {
                scanline[offset + i + 1] = (byte) pixels;
            }
        }
    }
}
