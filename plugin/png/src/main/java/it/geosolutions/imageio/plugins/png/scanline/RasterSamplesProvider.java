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
package it.geosolutions.imageio.plugins.png.scanline;

import java.awt.image.IndexColorModel;
import java.awt.image.Raster;

/** Scanlines of a raster with any layout of 8 or 16 bit samples, slower than the providers made for one layout. */
final class RasterSamplesProvider extends AbstractScanlineProvider {

    private final Raster raster;

    private int[] samples;

    RasterSamplesProvider(Raster raster, int bitDepth, IndexColorModel palette) {
        super(raster, bitDepth, raster.getWidth() * raster.getNumBands() * bitDepth / 8, 1, palette);
        this.raster = raster;
    }

    @Override
    public void next(byte[] scanline, int offset, int length) {
        samples = raster.getPixels(raster.getMinX(), raster.getMinY() + currentRow, width, 1, samples);
        currentRow++;
        int i = offset;
        for (int sample : samples) {
            if (bitDepth == 16) {
                scanline[i++] = (byte) (sample >> 8);
            }
            scanline[i++] = (byte) sample;
        }
    }
}
