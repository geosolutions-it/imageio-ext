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

import java.awt.image.DataBufferByte;
import java.awt.image.IndexColorModel;
import java.awt.image.Raster;

/**
 * Scanlines of a raster with one band whose pixels are already packed as in a PNG row.
 *
 * @author Andrea Aime - GeoSolutions
 */
final class RasterByteSingleBandProvider extends AbstractScanlineProvider {

    final byte[] bytes;

    public RasterByteSingleBandProvider(Raster raster, int bitDepth, int scanlineLength, IndexColorModel palette) {
        super(raster, bitDepth, scanlineLength, 1, palette);
        this.bytes = ((DataBufferByte) raster.getDataBuffer()).getData();
    }

    public void next(final byte[] scanline, final int offset, final int length) {
        if (this.currentRow == height) {
            throw new IllegalStateException("All scanlines have been read already");
        }

        final int next = cursor.next();
        if (cursor.firstBit == 0) {
            System.arraycopy(bytes, next, scanline, offset, length);
        } else {
            copyShifted(next, scanline, offset, length);
        }
        currentRow++;
    }

    /** Copies a row that starts inside a byte: each byte of the PNG row has bits of two bytes of the raster. */
    private void copyShifted(int position, byte[] scanline, int offset, int length) {
        final int shift = cursor.firstBit;
        for (int i = 0; i < length; i++) {
            final int left = bytes[position + i] << shift;
            // the last pixel of the raster can be in the last byte of the array
            final int nextByte = position + i + 1;
            final int right = nextByte < bytes.length ? (bytes[nextByte] & 0xFF) >> (8 - shift) : 0;
            scanline[offset + i] = (byte) (left | right);
        }
    }
}
