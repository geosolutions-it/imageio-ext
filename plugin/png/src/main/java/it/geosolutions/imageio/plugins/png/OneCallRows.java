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
import javax.imageio.IIOException;

/**
 * The rows of an image that's small enough to inflate in one go, with libdeflate. Use it only when
 * {@link Libdeflate#AVAILABLE} is true and filteredSize is at most {@link Libdeflate#MAX_ONE_CALL_BYTES}. The
 * constructor reads all the image data, and fails when it can't be inflated.
 */
final class OneCallRows implements RowSource {

    /** Deflate cannot expand data by more than about 1032 times, see zlib's technical details. */
    private static final long MAX_DEFLATE_RATIO = 1032;

    /** The whole filtered image. Rows include the filter byte. */
    private byte[] inflated;

    private RowUnfilter unfilter;

    OneCallRows(IdatStream idat, long filteredSize, long maxIdatBytes, RowUnfilter unfilter) throws IOException {
        byte[] compressed = idat.readAll(filteredSize, maxIdatBytes);
        int used = idat.collected();
        try {
            if (filteredSize > MAX_DEFLATE_RATIO * used + 1024) {
                throw new IIOException(
                        "PNG image data is shorter than expected, too few IDAT bytes for the size, filteredSize="
                                + filteredSize + ", idatBytes=" + used);
            }
            inflated = ArrayCache.FILTERED.take((int) filteredSize);
            Libdeflate.inflate(compressed, used, inflated, (int) filteredSize);
        } finally {
            ArrayCache.COMPRESSED.give(compressed);
        }
        this.unfilter = unfilter;
    }

    @Override
    public void next(byte[] row, int offset, int rowIndex) throws IIOException {
        unfilter.next(inflated, rowIndex * unfilter.filteredLength(), rowIndex, row, offset);
    }

    @Override
    public void finish(int height) {
        // Libdeflate.inflate has already checked the whole zlib stream
    }

    @Override
    public void close() {
        if (inflated != null) {
            ArrayCache.FILTERED.give(inflated);
        }
        inflated = null;
        // it refers to the inflated array too
        unfilter = null;
    }
}
