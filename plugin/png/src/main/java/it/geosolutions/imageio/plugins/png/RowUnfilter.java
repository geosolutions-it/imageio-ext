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

import javax.imageio.IIOException;

/**
 * Turns the filtered rows of a PNG image back into the original ones, from the first to the last. Use one instance per
 * image. {@link RowFilter} is the reverse, for writing.
 */
final class RowUnfilter {

    private final int rowBytes;

    private final int bytesPerPixel;

    /** The array with the row above, not a copy. */
    private byte[] above;

    private int aboveStart;

    RowUnfilter(int rowBytes, int bytesPerPixel) {
        this.rowBytes = rowBytes;
        this.bytesPerPixel = bytesPerPixel;
    }

    /** Length of a filtered row: the filter type byte and the row bytes. */
    int filteredLength() {
        return rowBytes + 1;
    }

    /**
     * Reverses the filter of the next row and stores the result in row at offset, without the filter type byte. The
     * filtered row begins at start, with its filter type byte. The call overwrites its bytes with the unfiltered ones:
     * leave them there until the next call returns, because the row after this one depends on them.
     *
     * @throws IIOException when the filter type byte is invalid; rowIndex is only for the message
     */
    void next(byte[] filtered, int start, int rowIndex, byte[] row, int offset) throws IIOException {
        if (above == null) {
            // the row above the first one is all zeros, see the PNG specification section 9.2
            above = new byte[rowBytes];
        }
        FilterType.unfilter(filtered, start + 1, above, aboveStart, bytesPerPixel, rowBytes, rowIndex);
        System.arraycopy(filtered, start + 1, row, offset, rowBytes);
        above = filtered;
        aboveStart = start + 1;
    }
}
