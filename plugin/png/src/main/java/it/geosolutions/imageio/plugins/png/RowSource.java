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

import java.io.Closeable;
import java.io.IOException;

/**
 * Gives {@link PNGRowReader} the rows of an image. {@link OneCallRows} is the fast one, for images up to a size limit.
 * {@link StreamingRows} handles any size.
 */
interface RowSource extends Closeable {

    /** Stores the unfiltered row rowIndex at offset. Ask for every row once, in order, starting from 0. */
    void next(byte[] row, int offset, int rowIndex) throws IOException;

    /**
     * Call it after the last row.
     *
     * @throws IOException when the image data doesn't end there
     */
    void finish(int height) throws IOException;
}
