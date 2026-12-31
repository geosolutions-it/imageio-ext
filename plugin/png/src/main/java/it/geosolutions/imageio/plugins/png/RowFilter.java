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

import it.geosolutions.imageio.plugins.png.scanline.ScanlineProvider;

/**
 * Gives the filtered rows of an image one by one, from the first to the last, as the image data of a PNG file needs
 * them. Use one instance per image. {@link RowUnfilter} is the reverse, for reading.
 */
final class RowFilter {

    private final ScanlineProvider scanlines;

    private final FilterType filter;

    private final int bytesPerPixel;

    private byte[] current;

    private byte[] previous;

    RowFilter(ScanlineProvider scanlines, FilterType filter, int rowBytes, int bytesPerPixel) {
        this.scanlines = scanlines;
        this.filter = filter;
        this.bytesPerPixel = bytesPerPixel;
        this.current = new byte[rowBytes];
        // the row above the first one is all zeros, see the PNG specification section 9.2
        this.previous = new byte[rowBytes];
    }

    /** Length of a filtered row: the filter type byte and the row bytes. */
    int filteredLength() {
        return current.length + 1;
    }

    /**
     * Writes the next row into out at offset: the filter type byte and the filtered bytes, {@link #filteredLength()} in
     * all. Call it once per row of the image.
     */
    void next(byte[] out, int offset) {
        byte[] swap = previous;
        previous = current;
        current = swap;
        scanlines.next(current, 0, current.length);
        out[offset] = (byte) filter.code();
        filter.filter(current, previous, bytesPerPixel, out, offset + 1);
    }
}
