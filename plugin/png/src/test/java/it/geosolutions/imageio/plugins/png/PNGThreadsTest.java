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

import static it.geosolutions.imageio.plugins.png.PNGTestSupport.JDK;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.LIBDEFLATE;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.assertRowsEqual;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.readRows;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.readRowsWithPNGJ;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.useLibdeflate;
import static org.junit.Assert.assertArrayEquals;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameters;

/** Writes and reads images from several threads at once through one shared writer. */
@RunWith(Parameterized.class)
public class PNGThreadsTest {

    private static final int THREADS = 8;

    private static final int ITERATIONS = 200;

    private final String path;

    public PNGThreadsTest(String path) {
        this.path = path;
    }

    @Parameters(name = "{0}")
    public static Collection<Object[]> parameters() {
        return Arrays.asList(new Object[][] {{LIBDEFLATE}, {JDK}});
    }

    @Test
    public void testSharedWriter() throws Exception {
        boolean libdeflate = useLibdeflate(path);
        PNGWriter writer = new PNGWriter(libdeflate);
        List<BufferedImage> images = new ArrayList<>();
        List<byte[]> expectedFiles = new ArrayList<>();
        for (int i = 0; i < THREADS; i++) {
            BufferedImage image = noiseImage(i);
            images.add(image);
            expectedFiles.add(write(writer, image));
        }

        ExecutorService executor = Executors.newFixedThreadPool(THREADS);
        try {
            List<Future<?>> futures = new ArrayList<>();
            for (int i = 0; i < THREADS; i++) {
                BufferedImage image = images.get(i);
                byte[] expected = expectedFiles.get(i);
                List<byte[]> expectedRows = readRowsWithPNGJ(expected);
                futures.add(executor.submit(() -> {
                    for (int j = 0; j < ITERATIONS; j++) {
                        byte[] png = write(writer, image);
                        assertArrayEquals(expected, png);
                        assertRowsEqual(expectedRows, readRows(png, libdeflate));
                    }
                    return null;
                }));
            }
            for (Future<?> future : futures) {
                future.get();
            }
        } finally {
            executor.shutdownNow();
        }
    }

    private static byte[] write(PNGWriter writer, BufferedImage image) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writer.writePNG(image, out, 0.75f, FilterType.FILTER_PAETH);
        return out.toByteArray();
    }

    /** Returns a 64 x 48 RGBA image with a gradient plus noise, different for each seed. */
    private static BufferedImage noiseImage(int seed) {
        BufferedImage image = new BufferedImage(64, 48, BufferedImage.TYPE_4BYTE_ABGR);
        Random random = new Random(seed);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                image.setRGB(x, y, (x * 4 + y * 5 + seed * 30) << 8 ^ random.nextInt(16) | 0x80000000);
            }
        }
        return image;
    }
}
