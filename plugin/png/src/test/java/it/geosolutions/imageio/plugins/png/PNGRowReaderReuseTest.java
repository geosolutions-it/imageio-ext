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

import static it.geosolutions.imageio.plugins.png.PNGTestSupport.assertRowsEqual;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.joinChunks;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.readRowsWithPNGJ;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.readZlibStream;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.replaceIdat;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.splitChunks;
import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import it.geosolutions.imageio.plugins.png.PNGTestSupport.RawChunk;
import java.awt.image.BufferedImage;
import java.awt.image.WritableRaster;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;
import java.util.zip.DeflaterOutputStream;
import javax.imageio.IIOException;
import org.junit.Before;
import org.junit.Test;

/** Checks the arrays the libdeflate path caches for the next readers. */
public class PNGRowReaderReuseTest {

    @Before
    public void clearCache() {
        assumeTrue("libdeflate native library is not available", Libdeflate.AVAILABLE);
        ArrayCache.FILTERED.clear();
        ArrayCache.COMPRESSED.clear();
    }

    @Test
    public void testTwoReadersOpenOnOneThread() throws Exception {
        byte[] first = write(noiseImage(64, 48, 1));
        byte[] second = write(noiseImage(64, 48, 2));
        // a closed reader puts its arrays back in the cache, so both readers below could take the same ones
        readAll(first);

        try (PNGRowReader a = new PNGRowReader(new ByteArrayInputStream(first), true);
                PNGRowReader b = new PNGRowReader(new ByteArrayInputStream(second), true)) {
            List<byte[]> rowsA = new ArrayList<>();
            List<byte[]> rowsB = new ArrayList<>();
            for (int y = 0; y < a.getHeight(); y++) {
                rowsA.add(readRow(a));
                rowsB.add(readRow(b));
            }
            assertTrue(a.isOneCall() && b.isOneCall());
            assertRowsEqual(readRowsWithPNGJ(first), rowsA);
            assertRowsEqual(readRowsWithPNGJ(second), rowsB);
        }
    }

    @Test
    public void testSmallerImageAfterLarger() throws Exception {
        byte[] large = write(noiseImage(256, 256, 3));
        byte[] small = write(noiseImage(40, 30, 4));

        assertRowsEqual(readRowsWithPNGJ(large), readAll(large));
        assertRowsEqual(readRowsWithPNGJ(small), readAll(small));
        assertRowsEqual(readRowsWithPNGJ(large), readAll(large));
    }

    @Test
    public void testReadAfterClose() throws Exception {
        byte[] png = write(noiseImage(16, 16, 5));
        PNGRowReader reader = new PNGRowReader(new ByteArrayInputStream(png), true);
        byte[] row = readRow(reader);
        reader.close();

        assertArrayEquals(readRowsWithPNGJ(png).get(0), row);
        assertThrows(IllegalStateException.class, () -> readRow(reader));
    }

    @Test
    public void testCloseGivesArrayBackOnce() throws Exception {
        byte[] png = write(noiseImage(64, 48, 6));
        PNGRowReader reader = new PNGRowReader(new ByteArrayInputStream(png), true);
        readRow(reader);
        assertEquals(0, ArrayCache.FILTERED.kept().size());

        reader.close();
        reader.close();
        assertEquals(1, ArrayCache.FILTERED.kept().size());
    }

    /** Image data that inflates to more bytes than the image has is refused, also into a larger cached array. */
    @Test
    public void testLongerDataAfterLargerImage() throws Exception {
        readAll(write(noiseImage(256, 256, 7)));
        List<RawChunk> chunks = splitChunks(write(noiseImage(16, 16, 8)));
        int filteredLength = (16 * 4 + 1) * 16;
        byte[] longer = deflate(new byte[filteredLength + 100]);
        byte[] png = joinChunks(replaceIdat(chunks, longer));

        IIOException e = assertThrows(IIOException.class, () -> readAll(png));
        assertThat(e.getMessage(), containsString("expected=" + filteredLength));
    }

    @Test
    public void testCorruptDataThenGoodImage() throws Exception {
        byte[] good = write(noiseImage(64, 48, 9));
        List<RawChunk> chunks = splitChunks(good);
        byte[] zlib = readZlibStream(chunks);
        byte[] corrupt = zlib.clone();
        for (int i = 2; i < 40; i++) {
            corrupt[i] = (byte) 0xFF;
        }
        byte[] bad = joinChunks(replaceIdat(chunks, corrupt));

        assertThrows(IIOException.class, () -> readAll(bad));
        assertRowsEqual(readRowsWithPNGJ(good), readAll(good));
    }

    private static byte[] deflate(byte[] data) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (DeflaterOutputStream deflater = new DeflaterOutputStream(out)) {
            deflater.write(data);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return out.toByteArray();
    }

    private static List<byte[]> readAll(byte[] png) throws Exception {
        try (PNGRowReader reader = new PNGRowReader(new ByteArrayInputStream(png), true)) {
            List<byte[]> rows = new ArrayList<>();
            for (int y = 0; y < reader.getHeight(); y++) {
                rows.add(readRow(reader));
            }
            return rows;
        }
    }

    private static byte[] readRow(PNGRowReader reader) throws Exception {
        byte[] row = new byte[reader.getBytesPerRow()];
        reader.readRow(row, 0);
        return row;
    }

    private static byte[] write(BufferedImage image) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new PNGWriter(true).writePNG(image, out, 0.75f, FilterType.FILTER_PAETH);
        return out.toByteArray();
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
