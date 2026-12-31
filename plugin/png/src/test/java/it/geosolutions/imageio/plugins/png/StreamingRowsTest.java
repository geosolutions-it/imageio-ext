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

import static it.geosolutions.imageio.plugins.png.PNGTestSupport.joinChunks;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.readZlibStream;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.replaceIdat;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.splitChunks;
import static it.geosolutions.imageio.plugins.png.StreamingRows.BATCH_BYTES;
import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import it.geosolutions.imageio.plugins.png.PNGTestSupport.RawChunk;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.zip.Inflater;
import javax.imageio.IIOException;
import org.junit.Test;

/** Reads images with java.util.zip whose rows fall in different places of the batches they are inflated in. */
public class StreamingRowsTest {

    /** The Paeth filter needs the row above, also when that one is in the previous batch. */
    @Test
    public void testBatchBoundaries() throws Exception {
        // a filtered row has one byte more than the width: these are around a whole, a half and a quarter batch
        for (int rowsPerBatch : new int[] {1, 2, 4}) {
            for (int width = BATCH_BYTES / rowsPerBatch - 2; width <= BATCH_BYTES / rowsPerBatch; width++) {
                for (int height = 1; height <= 2 * rowsPerBatch + 1; height++) {
                    assertRowsRead(grayNoise(width, height));
                }
            }
        }
    }

    @Test
    public void testNarrowRows() throws Exception {
        int rowsPerBatch = BATCH_BYTES / 2;
        for (int height : new int[] {rowsPerBatch - 1, rowsPerBatch, rowsPerBatch + 1}) {
            assertRowsRead(grayNoise(1, height));
        }
    }

    @Test
    public void testRowsLongerThanBatch() throws Exception {
        assertRowsRead(grayNoise(5 * BATCH_BYTES + 3, 3));
    }

    /** All the rows before the cut are read, wherever it falls in a batch. */
    @Test
    public void testTruncated() throws Exception {
        BufferedImage image = grayNoise(1000, 200);
        List<RawChunk> chunks = splitChunks(write(image));
        byte[] zlib = readZlibStream(chunks);
        for (int tenth = 1; tenth < 10; tenth++) {
            byte[] cut = Arrays.copyOf(zlib, zlib.length * tenth / 10);
            int completeRows = inflatedLength(cut) / (image.getWidth() + 1);
            byte[] png = joinChunks(replaceIdat(chunks, cut));

            try (PNGRowReader reader = new PNGRowReader(new ByteArrayInputStream(png), false)) {
                assertRows(image, completeRows, reader);
                IIOException e = assertThrows(IIOException.class, () -> reader.readRow(new byte[image.getWidth()], 0));
                assertThat(e.getMessage(), containsString("row=" + completeRows));
            }
        }
    }

    private static int inflatedLength(byte[] zlib) throws Exception {
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(zlib);
            byte[] output = new byte[1000];
            while (inflater.inflate(output) > 0) {
                // only the total counts
            }
            return inflater.getTotalOut();
        } finally {
            inflater.end();
        }
    }

    private static void assertRowsRead(BufferedImage image) throws Exception {
        try (PNGRowReader reader = new PNGRowReader(new ByteArrayInputStream(write(image)), false)) {
            assertEquals(image.getHeight(), reader.getHeight());
            assertRows(image, image.getHeight(), reader);
        }
    }

    /** Checks that the next rows of the reader are the first ones of the image. */
    private static void assertRows(BufferedImage image, int rows, PNGRowReader reader) throws Exception {
        int width = image.getWidth();
        byte[] pixels = ((DataBufferByte) image.getRaster().getDataBuffer()).getData();
        byte[] row = new byte[width];
        for (int y = 0; y < rows; y++) {
            reader.readRow(row, 0);
            byte[] expected = Arrays.copyOfRange(pixels, y * width, (y + 1) * width);
            assertArrayEquals("width=" + width + ", row=" + y, expected, row);
        }
    }

    private static byte[] write(BufferedImage image) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new PNGWriter(false).writePNG(image, out, 0.75f, FilterType.FILTER_PAETH);
        return out.toByteArray();
    }

    /** Random with a seed: the same image in every run. */
    private static BufferedImage grayNoise(int width, int height) {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_BYTE_GRAY);
        new Random(42).nextBytes(((DataBufferByte) image.getRaster().getDataBuffer()).getData());
        return image;
    }
}
