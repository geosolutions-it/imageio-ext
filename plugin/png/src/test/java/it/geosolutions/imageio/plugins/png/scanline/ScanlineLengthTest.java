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

import static org.junit.Assert.assertEquals;

import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.awt.image.IndexColorModel;
import java.awt.image.Raster;
import java.awt.image.WritableRaster;
import org.junit.Test;

/** Checks the row length the scanline providers report for packed images, see the PNG specification section 7.2. */
public class ScanlineLengthTest {

    private static final int[] WIDTHS = {1, 5, 9};

    /** Packed rasters: 1, 2 and 4 bit samples, several per byte. */
    @Test
    public void testPackedRaster() {
        assertScanlineLengths(1, new int[] {1, 1, 2}, false);
        assertScanlineLengths(2, new int[] {1, 2, 3}, false);
        assertScanlineLengths(4, new int[] {1, 3, 5}, false);
    }

    /** One byte per sample in the raster, packed into 1, 2 or 4 bits in the PNG row. */
    @Test
    public void testRepackedRaster() {
        assertScanlineLengths(1, new int[] {1, 1, 2}, true);
        assertScanlineLengths(2, new int[] {1, 2, 3}, true);
        assertScanlineLengths(4, new int[] {1, 3, 5}, true);
    }

    /** Checks the row length for each of {@link #WIDTHS}, a palette image of bits bits per pixel. */
    private static void assertScanlineLengths(int bits, int[] expected, boolean byteRaster) {
        for (int i = 0; i < WIDTHS.length; i++) {
            BufferedImage image = paletteImage(bits, WIDTHS[i], byteRaster);
            String name = "bits=" + bits + ", width=" + WIDTHS[i];
            assertEquals(
                    name,
                    expected[i],
                    ScanlineProviderFactory.getProvider(image).getScanlineLength());
        }
    }

    private static BufferedImage paletteImage(int bits, int width, boolean byteRaster) {
        byte[] levels = new byte[1 << bits];
        IndexColorModel colorModel = new IndexColorModel(bits, levels.length, levels, levels, levels);
        WritableRaster raster = byteRaster
                ? Raster.createInterleavedRaster(DataBuffer.TYPE_BYTE, width, 3, 1, null)
                : colorModel.createCompatibleWritableRaster(width, 3);
        return new BufferedImage(colorModel, raster, false, null);
    }
}
