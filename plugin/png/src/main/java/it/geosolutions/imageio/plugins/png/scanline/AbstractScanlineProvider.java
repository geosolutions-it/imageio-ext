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

import java.awt.image.ComponentSampleModel;
import java.awt.image.IndexColorModel;
import java.awt.image.Raster;

/**
 * Base class of the scanline providers: a subclass only has to implement {@link #next}.
 *
 * @author Andrea Aime - GeoSolutions
 */
abstract class AbstractScanlineProvider implements ScanlineProvider {

    protected final int width;

    protected final int height;

    protected final int scanlineLength;

    protected final ScanlineCursor cursor;

    protected final IndexColorModel palette;

    protected final byte bitDepth;

    protected int currentRow = 0;

    public AbstractScanlineProvider(Raster raster, int bitDepth, int scanlineLength, int pixelStride) {
        this(raster, (byte) bitDepth, scanlineLength, pixelStride, null);
    }

    public AbstractScanlineProvider(
            Raster raster, int bitDepth, int scanlineLength, int pixelStride, IndexColorModel palette) {
        this(raster, (byte) bitDepth, scanlineLength, pixelStride, palette);
    }

    protected AbstractScanlineProvider(
            Raster raster, byte bitDepth, int scanlineLength, int pixelStride, IndexColorModel palette) {
        this.width = raster.getWidth();
        this.height = raster.getHeight();
        this.bitDepth = bitDepth;
        this.palette = palette;
        this.cursor = new ScanlineCursor(raster, pixelStride);
        this.scanlineLength = scanlineLength;
    }

    public final int getWidth() {
        return width;
    }

    public final int getHeight() {
        return height;
    }

    public final byte getBitDepth() {
        return bitDepth;
    }

    public final IndexColorModel getPalette() {
        return palette;
    }

    public final int getScanlineLength() {
        return scanlineLength;
    }

    /**
     * Returns the pixel stride to use for the raster. When the raster's own pixel stride isn't equal to its number of
     * bands, that's the one returned. Otherwise it's the expected one. The expectedPixelStrides array has one value, or
     * two: the second is returned when the raster has alpha.
     */
    public static int computePixelStride(Raster raster, int[] expectedPixelStrides, boolean hasAlpha) {
        int pixelStride = ((ComponentSampleModel) raster.getSampleModel()).getPixelStride();
        if (raster.getNumBands() != pixelStride) {
            return pixelStride;
        }
        return (expectedPixelStrides.length == 2 && hasAlpha) ? expectedPixelStrides[1] : expectedPixelStrides[0];
    }

    /**
     * Returns the pixel stride to use for a raster without alpha. When the raster's own pixel stride isn't equal to its
     * number of bands, that's the one returned. Otherwise it's the expected one.
     */
    public static int computePixelStride(Raster raster, int[] expectedPixelStrides) {
        return computePixelStride(raster, expectedPixelStrides, false);
    }
}
