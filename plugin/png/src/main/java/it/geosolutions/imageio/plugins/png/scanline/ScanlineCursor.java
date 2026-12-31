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
import java.awt.image.MultiPixelPackedSampleModel;
import java.awt.image.Raster;
import java.awt.image.SinglePixelPackedSampleModel;

/**
 * Gives the position of each row of a raster in its data buffer, from the first to the last. It also works for a raster
 * that's a part of a larger one and shares its buffer.
 *
 * @author Andrea Aime - GeoSolutions
 */
final class ScanlineCursor {

    final int scanlineStride;

    final int maxPosition;

    int position;

    /**
     * Bits to skip in the first element of each row. It's 0, unless the raster packs several pixels per element and its
     * first column starts inside one.
     */
    final int firstBit;

    /** The pixel stride is in buffer elements. A raster with several pixels per element ignores it. */
    public ScanlineCursor(Raster raster, int pixelStride) {
        // the data buffer can have lines that are longer than width * bytes per pixel, can have
        // extra at the end
        this.scanlineStride = getScanlineStride(raster);
        // the data buffer itself could be longer
        int offset = raster.getDataBuffer().getOffset();
        this.maxPosition = offset + raster.getDataBuffer().getSize();

        // Column and row of the first pixel in the data buffer. They aren't 0 for a sub-image, which shares the data
        // buffer of its parent.
        int column = raster.getMinX() - raster.getSampleModelTranslateX();
        int row = raster.getMinY() - raster.getSampleModelTranslateY();
        if (raster.getSampleModel() instanceof MultiPixelPackedSampleModel) {
            MultiPixelPackedSampleModel packed = (MultiPixelPackedSampleModel) raster.getSampleModel();
            this.position = offset + packed.getOffset(column, row);
            this.firstBit = packed.getBitOffset(column);
        } else {
            this.position = offset + row * scanlineStride + column * pixelStride;
            this.firstBit = 0;
        }
    }

    /**
     * Returns the position of the first pixel of the next row.
     *
     * @throws IllegalStateException when the position is past the end of the buffer
     */
    public int next() {
        final int result = position;
        if (result >= maxPosition) {
            throw new IllegalStateException("We got past the end of the buffer, current position is " + position
                    + " and max position value is " + maxPosition);
        }
        position += scanlineStride;
        return result;
    }

    /** Returns the distance between two rows of the raster in its data buffer, in buffer elements. */
    int getScanlineStride(Raster raster) {
        if (raster.getSampleModel() instanceof ComponentSampleModel) {
            ComponentSampleModel csm = ((ComponentSampleModel) raster.getSampleModel());
            return csm.getScanlineStride();
        } else if (raster.getSampleModel() instanceof SinglePixelPackedSampleModel) {
            SinglePixelPackedSampleModel sampleModel = ((SinglePixelPackedSampleModel) raster.getSampleModel());
            return sampleModel.getScanlineStride();
        } else if (raster.getSampleModel() instanceof MultiPixelPackedSampleModel) {
            MultiPixelPackedSampleModel sampleModel = ((MultiPixelPackedSampleModel) raster.getSampleModel());
            return sampleModel.getScanlineStride();
        } else {
            return raster.getDataBuffer().getSize() / raster.getHeight();
        }
    }
}
