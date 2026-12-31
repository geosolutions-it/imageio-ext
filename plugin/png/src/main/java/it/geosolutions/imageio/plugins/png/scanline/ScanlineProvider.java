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

import java.awt.image.IndexColorModel;

/**
 * Gives the rows of an image as PNG stores them, from the first to the last: samples in PNG order, without the filter
 * byte. Get one from {@link ScanlineProviderFactory}, and use it once, on one thread.
 *
 * @author Andrea Aime - GeoSolutions
 */
public interface ScanlineProvider {

    /** Returns the image width in pixels. */
    int getWidth();

    /** Returns the image height in pixels. */
    int getHeight();

    /** Returns the bits per sample: 1, 2, 4, 8 or 16. */
    public byte getBitDepth();

    /** Returns the length of a scanline in bytes. */
    public int getScanlineLength();

    /** Stores the next scanline, of length bytes, at offset. Call it at most once per row of the image. */
    void next(byte[] scaline, int offset, int length);

    /** Returns the palette of the image, or null when it has none. */
    IndexColorModel getPalette();
}
