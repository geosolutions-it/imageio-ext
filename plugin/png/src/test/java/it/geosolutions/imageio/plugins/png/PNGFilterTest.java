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
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.readRows;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.readZlibStream;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.replaceIdat;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.splitChunks;
import static org.junit.Assert.assertArrayEquals;

import it.geosolutions.imageio.plugins.png.PNGTestSupport.RawChunk;
import java.awt.Transparency;
import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.ComponentColorModel;
import java.awt.image.DataBuffer;
import java.awt.image.Raster;
import java.awt.image.WritableRaster;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Random;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.InflaterInputStream;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameters;

/**
 * Compares the filters of the writer and the reader with the byte by byte definition in the PNG specification section
 * 9.2: 1 to 8 bytes per pixel, rows shorter than 8 bytes, of whole longs, and with bytes left over. The samples are
 * pseudo-random with a fixed seed, so every run tests the same rows and a failure can be repeated.
 */
@RunWith(Parameterized.class)
public class PNGFilterTest {

    private static final int HEIGHT = 5;

    private final FilterType filter;

    private final int bytesPerPixel;

    private final int width;

    public PNGFilterTest(FilterType filter, int bytesPerPixel, int width) {
        this.filter = filter;
        this.bytesPerPixel = bytesPerPixel;
        this.width = width;
    }

    @Parameters(name = "{0} bpp={1} width={2}")
    public static Collection<Object[]> parameters() {
        List<Object[]> result = new ArrayList<>();
        for (FilterType filter : List.of(
                FilterType.FILTER_SUB, FilterType.FILTER_UP, FilterType.FILTER_AVERAGE, FilterType.FILTER_PAETH)) {
            for (int bytesPerPixel : new int[] {1, 2, 3, 4, 6, 8}) {
                for (int width : new int[] {1, 3, 8, 16, 67}) {
                    result.add(new Object[] {filter, bytesPerPixel, width});
                }
            }
        }
        return result;
    }

    /** The writer's filtered rows equal the reference filter of the image rows. */
    @Test
    public void testWriterFilter() throws Exception {
        BufferedImage image = randomImage();
        byte[] png = write(image);
        List<byte[]> rows = rawRows(image);

        byte[] filtered =
                new InflaterInputStream(new ByteArrayInputStream(readZlibStream(splitChunks(png)))).readAllBytes();
        assertArrayEquals(referenceFilter(rows), filtered);
    }

    /** The reader unfilters the reference filter of known rows back to those rows. */
    @Test
    public void testReaderUnfilter() throws Exception {
        BufferedImage image = randomImage();
        byte[] png = write(image);
        List<byte[]> rows = rawRows(image);
        ByteArrayOutputStream zlib = new ByteArrayOutputStream();
        try (DeflaterOutputStream out = new DeflaterOutputStream(zlib)) {
            out.write(referenceFilter(rows));
        }
        List<RawChunk> chunks = splitChunks(png);
        byte[] reference = joinChunks(replaceIdat(chunks, zlib.toByteArray()));

        assertRowsEqual(rows, readRows(reference, false));
        assertRowsEqual(rows, readRows(reference, Libdeflate.AVAILABLE));
    }

    private byte[] write(BufferedImage image) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new PNGWriter(false).writePNG(image, out, 0.75f, filter);
        return out.toByteArray();
    }

    /** Returns an image with random samples over the full range, so most byte sums and differences wrap. */
    private BufferedImage randomImage() {
        BufferedImage image;
        int maxSample = 256;
        switch (bytesPerPixel) {
            case 1:
                image = new BufferedImage(width, HEIGHT, BufferedImage.TYPE_BYTE_GRAY);
                break;
            case 2:
                image = new BufferedImage(width, HEIGHT, BufferedImage.TYPE_USHORT_GRAY);
                maxSample = 65536;
                break;
            case 3:
                image = new BufferedImage(width, HEIGHT, BufferedImage.TYPE_3BYTE_BGR);
                break;
            case 4:
                image = new BufferedImage(width, HEIGHT, BufferedImage.TYPE_4BYTE_ABGR);
                break;
            case 6:
                image = rgb16(false);
                maxSample = 65536;
                break;
            case 8:
                image = rgb16(true);
                maxSample = 65536;
                break;
            default:
                throw new IllegalArgumentException("Unexpected bytes per pixel, bytesPerPixel=" + bytesPerPixel);
        }
        Random random = new Random(42);
        WritableRaster raster = image.getRaster();
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < width; x++) {
                for (int band = 0; band < raster.getNumBands(); band++) {
                    raster.setSample(x, y, band, random.nextInt(maxSample));
                }
            }
        }
        return image;
    }

    private BufferedImage rgb16(boolean alpha) {
        int transparency = alpha ? Transparency.TRANSLUCENT : Transparency.OPAQUE;
        ComponentColorModel colorModel = new ComponentColorModel(
                ColorSpace.getInstance(ColorSpace.CS_sRGB), alpha, false, transparency, DataBuffer.TYPE_USHORT);
        WritableRaster raster = colorModel.createCompatibleWritableRaster(width, HEIGHT);
        return new BufferedImage(colorModel, raster, false, null);
    }

    /** Returns the unfiltered PNG rows of the image: samples in band order, 16 bit samples big endian. */
    private static List<byte[]> rawRows(BufferedImage image) {
        Raster raster = image.getRaster();
        int bands = raster.getNumBands();
        int sampleBytes = raster.getSampleModel().getSampleSize(0) / 8;
        List<byte[]> rows = new ArrayList<>();
        for (int y = 0; y < raster.getHeight(); y++) {
            byte[] row = new byte[raster.getWidth() * bands * sampleBytes];
            int i = 0;
            for (int x = 0; x < raster.getWidth(); x++) {
                for (int band = 0; band < bands; band++) {
                    int sample = raster.getSample(x, y, band);
                    if (sampleBytes == 2) {
                        row[i++] = (byte) (sample >> 8);
                    }
                    row[i++] = (byte) sample;
                }
            }
            rows.add(row);
        }
        return rows;
    }

    /** Filters every row with this test's filter, each row after its filter type byte. */
    private byte[] referenceFilter(List<byte[]> rows) {
        int rowBytes = rows.get(0).length;
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] above = new byte[rowBytes];
        for (byte[] row : rows) {
            out.write(filter.code());
            for (int i = 0; i < rowBytes; i++) {
                int left = i >= bytesPerPixel ? row[i - bytesPerPixel] & 0xFF : 0;
                int up = above[i] & 0xFF;
                int upperLeft = i >= bytesPerPixel ? above[i - bytesPerPixel] & 0xFF : 0;
                out.write(row[i] - predict(left, up, upperLeft));
            }
            above = row;
        }
        return out.toByteArray();
    }

    private int predict(int left, int up, int upperLeft) {
        switch (filter) {
            case FILTER_SUB:
                return left;
            case FILTER_UP:
                return up;
            case FILTER_AVERAGE:
                return (left + up) / 2;
            case FILTER_PAETH:
                int estimate = left + up - upperLeft;
                int toLeft = Math.abs(estimate - left);
                int toUp = Math.abs(estimate - up);
                int toUpperLeft = Math.abs(estimate - upperLeft);
                if (toLeft <= toUp && toLeft <= toUpperLeft) {
                    return left;
                }
                return toUp <= toUpperLeft ? up : upperLeft;
            default:
                throw new IllegalArgumentException("Unexpected filter, filter=" + filter);
        }
    }
}
