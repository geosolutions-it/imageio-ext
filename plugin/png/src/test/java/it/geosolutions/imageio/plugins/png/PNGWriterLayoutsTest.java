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

import static java.awt.image.DataBuffer.TYPE_BYTE;
import static java.awt.image.DataBuffer.TYPE_USHORT;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import java.awt.Transparency;
import java.awt.color.ColorSpace;
import java.awt.image.BandedSampleModel;
import java.awt.image.BufferedImage;
import java.awt.image.ColorModel;
import java.awt.image.ComponentColorModel;
import java.awt.image.ComponentSampleModel;
import java.awt.image.DataBuffer;
import java.awt.image.DataBufferByte;
import java.awt.image.DataBufferUShort;
import java.awt.image.DirectColorModel;
import java.awt.image.IndexColorModel;
import java.awt.image.PixelInterleavedSampleModel;
import java.awt.image.Raster;
import java.awt.image.SampleModel;
import java.awt.image.WritableRaster;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Random;
import javax.imageio.ImageIO;
import org.junit.Test;

/** Writes images with uncommon band orders, strides and data buffers, and compares the samples ImageIO reads back. */
public class PNGWriterLayoutsTest {

    private static final int WIDTH = 13;

    private static final int HEIGHT = 5;

    /** Samples interleaved in orders other than RGB(A) and (A)BGR, or with unused samples between the pixels. */
    @Test
    public void testInterleaved() throws Exception {
        int[][] bandOffsets = {
            {1},
            {2},
            {0, 1},
            {1, 0},
            {2, 0},
            {0, 1, 2},
            {0, 2, 1},
            {2, 1, 0},
            {3, 2, 1},
            {0, 1, 2, 3},
            {0, 3, 2, 1},
            {2, 1, 0, 3},
            {3, 2, 1, 0}
        };
        for (int type : new int[] {TYPE_BYTE, TYPE_USHORT}) {
            for (int[] offsets : bandOffsets) {
                for (int pixelStride = Arrays.stream(offsets).max().getAsInt() + 1; pixelStride <= 5; pixelStride++) {
                    SampleModel sm = new PixelInterleavedSampleModel(
                            type, WIDTH, HEIGHT, pixelStride, WIDTH * pixelStride, offsets);
                    String name = "type=" + type + ", offsets=" + Arrays.toString(offsets) + ", stride=" + pixelStride;
                    assertRoundTrip(name, componentImage(sm, 0));
                }
            }
        }
    }

    /** Each band in its own array, or one after the other in a single array. */
    @Test
    public void testBanded() throws Exception {
        for (int type : new int[] {TYPE_BYTE, TYPE_USHORT}) {
            for (int bands = 1; bands <= 4; bands++) {
                String name = "type=" + type + ", bands=" + bands;
                assertRoundTrip(name, componentImage(new BandedSampleModel(type, WIDTH, HEIGHT, bands), 0));

                int[] offsets = new int[bands];
                Arrays.setAll(offsets, band -> band * WIDTH * HEIGHT);
                SampleModel sm = new ComponentSampleModel(type, WIDTH, HEIGHT, 1, WIDTH, offsets);
                assertRoundTrip(name + ", one array", componentImage(sm, 0));
            }
        }
    }

    /** The first pixel of the image isn't the first element of the array. */
    @Test
    public void testDataBufferOffset() throws Exception {
        for (int type : new int[] {TYPE_BYTE, TYPE_USHORT}) {
            for (int bands = 1; bands <= 4; bands++) {
                int[] offsets = new int[bands];
                Arrays.setAll(offsets, band -> band);
                SampleModel sm = new PixelInterleavedSampleModel(type, WIDTH, HEIGHT, bands, WIDTH * bands, offsets);
                assertRoundTrip("type=" + type + ", bands=" + bands, componentImage(sm, 7));
            }
        }
    }

    /** A palette image whose indexes are one band of a raster with others. */
    @Test
    public void testPaletteBandSelect() throws Exception {
        for (int offset = 0; offset < 3; offset++) {
            SampleModel sm =
                    new PixelInterleavedSampleModel(TYPE_BYTE, WIDTH, HEIGHT, 3, WIDTH * 3, new int[] {offset});
            assertRoundTrip("offset=" + offset, image(palette(8), noiseRaster(sm, 0)));
        }
    }

    /** Several pixels in a byte, and a palette with more bits than a pixel. */
    @Test
    public void testPackedWithLargerPalette() throws Exception {
        for (int bits : new int[] {1, 2, 4}) {
            WritableRaster raster = Raster.createPackedRaster(TYPE_BYTE, WIDTH, HEIGHT, 1, bits, null);
            IndexColorModel narrow = palette(bits);
            IndexColorModel wide =
                    new IndexColorModel(8, narrow.getMapSize(), gray(narrow), gray(narrow), gray(narrow));
            new Random(1).nextBytes(((DataBufferByte) raster.getDataBuffer()).getData());
            assertRoundTrip("bits=" + bits, image(wide, raster));
        }
    }

    /** Pixels packed in an int with red in the lowest byte. */
    @Test
    public void testIntRedLowest() throws Exception {
        assertRoundTrip("RGB", packedImage(new DirectColorModel(24, 0xFF, 0xFF00, 0xFF0000)));
        assertRoundTrip("RGBA", packedImage(new DirectColorModel(32, 0xFF, 0xFF00, 0xFF0000, 0xFF000000)));
    }

    /** PNG stores the colours without the multiplication by alpha. */
    @Test
    public void testPremultipliedAlpha() throws Exception {
        for (int type : new int[] {BufferedImage.TYPE_INT_ARGB_PRE, BufferedImage.TYPE_4BYTE_ABGR_PRE}) {
            BufferedImage image = new BufferedImage(3, 1, type);
            // alpha 51 is one fifth
            image.getRaster().setPixel(0, 0, new int[] {10, 20, 30, 51});
            image.getRaster().setPixel(1, 0, new int[] {10, 20, 30, 255});

            BufferedImage read = write(image);

            assertArrayEquals(new int[] {0x33326496, 0xFF0A141E, 0}, read.getRGB(0, 0, 3, 1, null, 0, 3));
            assertArrayEquals(
                    "the source image changed",
                    new int[] {10, 20, 30, 51},
                    image.getRaster().getPixel(0, 0, (int[]) null));
        }
    }

    private static void assertRoundTrip(String name, BufferedImage image) throws Exception {
        assertTrue(name, new PNGWriter().isScanlineSupported(image));
        BufferedImage read = write(image);
        assertEquals(
                name, image.getColorModel().hasAlpha(), read.getColorModel().hasAlpha());
        assertArrayEquals(name, samples(image), samples(read));
    }

    private static BufferedImage write(BufferedImage image) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new PNGWriter().writePNG(image, out, 0.75f, FilterType.FILTER_PAETH);
        return ImageIO.read(new ByteArrayInputStream(out.toByteArray()));
    }

    private static int[] samples(BufferedImage image) {
        return image.getRaster().getPixels(0, 0, image.getWidth(), image.getHeight(), (int[]) null);
    }

    /**
     * Returns a gray, gray-alpha, RGB or RGBA image, by the number of bands, with arrayOffset unused array elements.
     */
    private static BufferedImage componentImage(SampleModel sm, int arrayOffset) {
        int bands = sm.getNumBands();
        ColorSpace colorSpace = ColorSpace.getInstance(bands < 3 ? ColorSpace.CS_GRAY : ColorSpace.CS_sRGB);
        boolean alpha = bands % 2 == 0;
        int transparency = alpha ? Transparency.TRANSLUCENT : Transparency.OPAQUE;
        ColorModel cm = new ComponentColorModel(colorSpace, alpha, false, transparency, sm.getDataType());
        return image(cm, noiseRaster(sm, arrayOffset));
    }

    /** Returns a raster where every element of the arrays is random, also the ones no pixel uses. */
    private static WritableRaster noiseRaster(SampleModel sm, int arrayOffset) {
        DataBuffer minimal = sm.createDataBuffer();
        int size = minimal.getSize();
        Random random = new Random(42);
        byte[][] bytes = new byte[minimal.getNumBanks()][arrayOffset + size];
        short[][] shorts = new short[minimal.getNumBanks()][arrayOffset + size];
        for (int bank = 0; bank < bytes.length; bank++) {
            random.nextBytes(bytes[bank]);
            for (int i = 0; i < shorts[bank].length; i++) {
                shorts[bank][i] = (short) random.nextInt();
            }
        }
        int[] offsets = new int[bytes.length];
        Arrays.fill(offsets, arrayOffset);
        DataBuffer buffer = sm.getDataType() == TYPE_BYTE
                ? new DataBufferByte(bytes, size, offsets)
                : new DataBufferUShort(shorts, size, offsets);
        return Raster.createWritableRaster(sm, buffer, null);
    }

    private static BufferedImage packedImage(DirectColorModel cm) {
        WritableRaster raster = cm.createCompatibleWritableRaster(WIDTH, HEIGHT);
        Random random = new Random(42);
        for (int i = 0; i < WIDTH * HEIGHT; i++) {
            raster.setDataElements(i % WIDTH, i / WIDTH, new int[] {random.nextInt()});
        }
        return image(cm, raster);
    }

    private static IndexColorModel palette(int bits) {
        byte[] levels = new byte[1 << bits];
        for (int i = 0; i < levels.length; i++) {
            levels[i] = (byte) i;
        }
        return new IndexColorModel(bits, levels.length, levels, levels, levels);
    }

    private static byte[] gray(IndexColorModel palette) {
        byte[] reds = new byte[palette.getMapSize()];
        palette.getReds(reds);
        return reds;
    }

    private static BufferedImage image(ColorModel cm, WritableRaster raster) {
        return new BufferedImage(cm, raster, cm.isAlphaPremultiplied(), null);
    }
}
