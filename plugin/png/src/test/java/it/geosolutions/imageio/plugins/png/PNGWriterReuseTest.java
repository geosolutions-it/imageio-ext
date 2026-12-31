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

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import it.geosolutions.imageioimpl.plugins.png.ImageAssert;
import java.awt.image.BufferedImage;
import java.awt.image.WritableRaster;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Random;
import java.util.stream.Collectors;
import javax.imageio.ImageIO;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameters;

/** Checks that the arrays the libdeflate path keeps carry nothing from one image to the next. */
@RunWith(Parameterized.class)
public class PNGWriterReuseTest {

    private final FilterType filter;

    public PNGWriterReuseTest(FilterType filter) {
        this.filter = filter;
    }

    @Parameters(name = "{0}")
    public static Collection<Object[]> parameters() {
        return Arrays.stream(FilterType.values())
                .filter(f -> f != FilterType.FILTER_DEFAULT)
                .map(f -> new Object[] {f})
                .collect(Collectors.toList());
    }

    @Before
    public void clearCache() {
        assumeTrue("libdeflate native library is not available", Libdeflate.AVAILABLE);
        ArrayCache.FILTERED.clear();
        ArrayCache.COMPRESSED.clear();
    }

    @Test
    public void testSmallerImageAfterLarger() throws Exception {
        BufferedImage large = noiseImage(256, 256, 1);
        BufferedImage small = noiseImage(64, 48, 2);
        byte[] expected = writeWithEmptyCache(small);

        write(large);
        byte[] png = write(small);

        assertArrayEquals(expected, png);
        ImageAssert.assertImagesEqual(small, ImageIO.read(new ByteArrayInputStream(png)));
    }

    /** 512 x 512 RGBA filters to 1,049,088 bytes: over the cap, still on the one-call path. */
    @Test
    public void testImageOverCapNotKept() throws Exception {
        BufferedImage large = noiseImage(512, 512, 3);
        BufferedImage small = noiseImage(64, 48, 4);
        byte[] expectedLarge = writeWithEmptyCache(large);
        byte[] expectedSmall = writeWithEmptyCache(small);

        write(small);
        byte[] png = write(large);
        List<byte[]> keptFiltered = ArrayCache.FILTERED.kept();
        List<byte[]> keptCompressed = ArrayCache.COMPRESSED.kept();
        byte[] smallAfter = write(small);

        // only the arrays of the small image
        assertEquals(1, keptFiltered.size());
        assertEquals((64 * 4 + 1) * 48, keptFiltered.get(0).length);
        assertEquals(1, keptCompressed.size());
        assertTrue(keptCompressed.get(0).length <= ArrayCache.MAX_BYTES);
        assertArrayEquals(expectedLarge, png);
        ImageAssert.assertImagesEqual(large, ImageIO.read(new ByteArrayInputStream(png)));
        assertArrayEquals(expectedSmall, smallAfter);
    }

    /** An output stream that encodes another PNG on the same thread while the outer image data is written. */
    @Test
    public void testNestedWrite() throws Exception {
        BufferedImage outer = noiseImage(64, 48, 5);
        BufferedImage inner = noiseImage(40, 30, 6);
        byte[] expectedOuter = writeWithEmptyCache(outer);
        byte[] expectedInner = writeWithEmptyCache(inner);
        write(noiseImage(256, 256, 7));

        ByteArrayOutputStream innerOut = new ByteArrayOutputStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream() {
            @Override
            public synchronized void write(byte[] b, int off, int len) {
                // the image data is the only write longer than 100 bytes: the header chunk holds 13
                if (len > 100 && innerOut.size() == 0) {
                    try {
                        new PNGWriter(true).writePNG(inner, innerOut, 0.75f, filter);
                    } catch (Exception e) {
                        throw new IllegalStateException(e);
                    }
                }
                super.write(b, off, len);
            }
        };
        new PNGWriter(true).writePNG(outer, out, 0.75f, filter);

        assertArrayEquals(expectedInner, innerOut.toByteArray());
        assertArrayEquals(expectedOuter, out.toByteArray());
    }

    private byte[] write(BufferedImage image) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new PNGWriter(true).writePNG(image, out, 0.75f, filter);
        return out.toByteArray();
    }

    /** Writes with arrays that no other image has used. */
    private byte[] writeWithEmptyCache(BufferedImage image) throws Exception {
        ArrayCache.FILTERED.clear();
        ArrayCache.COMPRESSED.clear();
        return write(image);
    }

    /** Returns an RGBA image of random samples, different for each seed. */
    private static BufferedImage noiseImage(int width, int height, int seed) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_4BYTE_ABGR);
        WritableRaster raster = image.getRaster();
        Random random = new Random(seed);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                for (int band = 0; band < 4; band++) {
                    raster.setSample(x, y, band, random.nextInt(256));
                }
            }
        }
        return image;
    }
}
