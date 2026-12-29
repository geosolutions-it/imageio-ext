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
import java.awt.image.DataBufferByte;
import java.awt.image.Raster;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import java.util.Arrays;

/**
 * Scanlines of a raster with 8 bit RGB or RGBA pixels, with its bands interleaved in any order.
 *
 * @author Andrea Aime - GeoSolutions
 */
final class RasterByteABGRProvider extends AbstractScanlineProvider {

    private static final VarHandle INT_BIG_ENDIAN =
            MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.BIG_ENDIAN);

    private static final VarHandle INT_LITTLE_ENDIAN =
            MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.LITTLE_ENDIAN);

    static final int[] PIXEL_STRIDES = new int[] {3, 4};

    private static final int[] RGB_OFFSETS = {0, 1, 2};

    private static final int[] RGBA_OFFSETS = {0, 1, 2, 3};

    /** Band offsets of red, green, blue and alpha in an A, B, G, R pixel. */
    private static final int[] ABGR_OFFSETS = {3, 2, 1, 0};

    final byte[] bytes;
    final boolean pngOrder;
    final boolean hasAlpha;
    final int pixelStride;
    final int[] bandOffsets;
    final int numBands;

    public RasterByteABGRProvider(Raster raster, boolean hasAlpha) {
        super(
                raster,
                8,
                raster.getWidth() * (computePixelStride(raster, PIXEL_STRIDES, hasAlpha)),
                computePixelStride(raster, PIXEL_STRIDES, hasAlpha));
        this.hasAlpha = hasAlpha;
        this.bytes = ((DataBufferByte) raster.getDataBuffer()).getData();
        ComponentSampleModel sm = (ComponentSampleModel) raster.getSampleModel();
        this.pixelStride = sm.getPixelStride();
        this.bandOffsets = sm.getBandOffsets();
        this.numBands = sm.getNumBands();
        this.pngOrder = Arrays.equals(bandOffsets, hasAlpha ? RGBA_OFFSETS : RGB_OFFSETS);
    }

    public void next(final byte[] row, final int offset, final int length) {
        int bytesIdx = cursor.next();
        if (pngOrder && numBands == pixelStride) {
            // already in RGB(A) order, plain copy
            System.arraycopy(bytes, bytesIdx, row, offset, length);
            return;
        }

        if (pixelStride == 4 && numBands == 4 && Arrays.equals(bandOffsets, ABGR_OFFSETS)) {
            // Each pixel is RGBA reversed: read it big endian, write it little endian. Against the byte loop below,
            // this cuts RGBA encode time by 13 to 16% on Java 17, 21 and 25, see FilterType on fast loops.
            for (int i = 0; i < length; i += 4) {
                INT_LITTLE_ENDIAN.set(row, offset + i, (int) INT_BIG_ENDIAN.get(bytes, bytesIdx + i));
            }
            return;
        }

        int i = offset;
        final int max = offset + length;

        if (numBands == 4) {
            final int r = bandOffsets[0];
            final int g = bandOffsets[1];
            final int b = bandOffsets[2];
            final int a = bandOffsets[3];

            while (i < max) {
                row[i++] = bytes[bytesIdx + r];
                row[i++] = bytes[bytesIdx + g];
                row[i++] = bytes[bytesIdx + b];
                row[i++] = bytes[bytesIdx + a];
                bytesIdx += pixelStride;
            }
        } else {
            final int r = bandOffsets[0];
            final int g = bandOffsets[1];
            final int b = bandOffsets[2];

            while (i < max) {
                row[i++] = bytes[bytesIdx + r];
                row[i++] = bytes[bytesIdx + g];
                row[i++] = bytes[bytesIdx + b];
                bytesIdx += pixelStride;
            }
        }
    }
}
