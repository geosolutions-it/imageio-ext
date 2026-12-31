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

import static it.geosolutions.imageio.plugins.png.PNGTestSupport.readFilterTypes;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.readRows;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.readScanlines;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.readZlibStream;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.splitChunks;
import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import it.geosolutions.imageioimpl.plugins.png.ImageAssert;
import java.awt.Rectangle;
import java.awt.Transparency;
import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.ColorModel;
import java.awt.image.ComponentColorModel;
import java.awt.image.DataBuffer;
import java.awt.image.DirectColorModel;
import java.awt.image.IndexColorModel;
import java.awt.image.Raster;
import java.awt.image.RenderedImage;
import java.awt.image.WritableRaster;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.Set;
import java.util.stream.Collectors;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import javax.imageio.ImageIO;
import org.eclipse.imagen.TiledImage;
import org.junit.Test;

/** Checks the writer choices that do not depend on the deflate path: filters, IDAT layout and input validation. */
public class PNGWriterChecksTest {

    private static final Set<Integer> NONE = Set.of(0);

    private static final Set<Integer> PAETH = Set.of(4);

    /** The deprecated methods write the same file as the new ones. PNGJ's adaptive filters count as the default one. */
    @Test
    @SuppressWarnings("deprecation")
    public void testPNGJFilterTypes() throws Exception {
        BufferedImage image = noiseImage(BufferedImage.TYPE_4BYTE_ABGR, 32, 32);
        Map<String, String> text = Map.of("Title", "Roads");
        Map<String, FilterType> sameName =
                Arrays.stream(FilterType.values()).collect(Collectors.toMap(FilterType::name, filter -> filter));
        for (ar.com.hjg.pngj.FilterType filter : ar.com.hjg.pngj.FilterType.values()) {
            FilterType expectedFilter = sameName.getOrDefault(filter.name(), FilterType.FILTER_DEFAULT);

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            new PNGWriter().writePNG(image, out, 0.75f, filter);
            assertArrayEquals(filter.name(), write(image, expectedFilter), out.toByteArray());

            ByteArrayOutputStream expected = new ByteArrayOutputStream();
            new PNGWriter().writePNG(image, expected, 0.75f, expectedFilter, text);
            out.reset();
            new PNGWriter().writePNG(image, out, 0.75f, filter, text);
            assertArrayEquals(filter.name(), expected.toByteArray(), out.toByteArray());
        }
    }

    /** ImageIO writes the pixels packed in other ways than 8 bits per sample in an int. */
    @Test
    public void testPackedPixelsWithImageIO() throws Exception {
        DirectColorModel[] colorModels = {
            new DirectColorModel(16, 0xF800, 0x07E0, 0x001F),
            new DirectColorModel(16, 0x0F00, 0x00F0, 0x000F, 0xF000),
            new DirectColorModel(30, 0x3FF00000, 0x000FFC00, 0x000003FF)
        };
        Map<String, String> text = Map.of("Title", "Caff\u00e8", "Author", "Me");
        for (DirectColorModel colorModel : colorModels) {
            BufferedImage image = packedImage(colorModel);
            assertFalse(new PNGWriter().isScanlineSupported(image));

            ByteArrayOutputStream out = new ByteArrayOutputStream();
            new PNGWriter().writePNG(image, out, 0.75f, FilterType.FILTER_NONE, text);

            BufferedImage read = ImageIO.read(new ByteArrayInputStream(out.toByteArray()));
            assertArrayEquals(colorModel.toString(), rgb(image), rgb(read));
            try (PNGRowReader reader = new PNGRowReader(new ByteArrayInputStream(out.toByteArray()))) {
                assertEquals(text, reader.getText());
            }
        }
    }

    /** The quality counts for ImageIO too: 0 gives the smallest file, 1 stores the pixels without compression. */
    @Test
    public void testQualityWithImageIO() throws Exception {
        BufferedImage image = new BufferedImage(64, 64, BufferedImage.TYPE_USHORT_565_RGB);
        int filteredSize = 64 * (1 + 64 * 3);
        for (float quality : new float[] {-1, 0, 0.75f}) {
            int size = writeWithQuality(image, quality).length;
            assertTrue("quality=" + quality + ", size=" + size, size < filteredSize / 10);
        }
        for (float quality : new float[] {1, 2}) {
            int size = writeWithQuality(image, quality).length;
            assertTrue("quality=" + quality + ", size=" + size, size > filteredSize);
        }
    }

    /** ImageIO can't write these images, or writes other pixels. */
    @Test
    public void testUnsupportedImages() {
        ColorSpace gray = ColorSpace.getInstance(ColorSpace.CS_GRAY);
        ColorSpace sRGB = ColorSpace.getInstance(ColorSpace.CS_sRGB);
        ColorModel[] colorModels = {
            new ComponentColorModel(gray, false, false, Transparency.OPAQUE, DataBuffer.TYPE_FLOAT),
            new ComponentColorModel(gray, false, false, Transparency.OPAQUE, DataBuffer.TYPE_SHORT),
            new DirectColorModel(sRGB, 16, 0x0F00, 0x00F0, 0x000F, 0xF000, true, DataBuffer.TYPE_USHORT)
        };
        for (ColorModel colorModel : colorModels) {
            WritableRaster raster = colorModel.createCompatibleWritableRaster(4, 4);
            BufferedImage image = new BufferedImage(colorModel, raster, colorModel.isAlphaPremultiplied(), null);
            assertFalse(new PNGWriter().isScanlineSupported(image));
            assertRejected(image, null, "Cannot write the image as PNG");
        }
    }

    private static byte[] writeWithQuality(BufferedImage image, float quality) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new PNGWriter().writePNG(image, out, quality, FilterType.FILTER_NONE);
        return out.toByteArray();
    }

    private static BufferedImage packedImage(DirectColorModel colorModel) {
        WritableRaster raster = colorModel.createCompatibleWritableRaster(16, 8);
        Random random = new Random(42);
        for (int band = 0; band < raster.getNumBands(); band++) {
            int samples = 1 << colorModel.getComponentSize(band);
            for (int i = 0; i < 16 * 8; i++) {
                raster.setSample(i % 16, i / 16, band, random.nextInt(samples));
            }
        }
        return new BufferedImage(colorModel, raster, false, null);
    }

    private static int[] rgb(BufferedImage image) {
        return image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
    }

    /** An image whose first pixel isn't at 0, 0, for example a crop: its raster has the same origin. */
    @Test
    public void testImageOrigin() throws Exception {
        BufferedImage image = noiseImage(BufferedImage.TYPE_4BYTE_ABGR, 64, 20);
        TiledImage crop = new TiledImage(image, true).getSubImage(5, 3, 37, 12);
        assertEquals(new Rectangle(5, 3, 37, 12), crop.getData().getBounds());

        byte[] png = write(crop, FilterType.FILTER_NONE);

        ImageAssert.assertImagesEqual(image.getSubimage(5, 3, 37, 12), ImageIO.read(new ByteArrayInputStream(png)));
    }

    /** Quality 0 to 1 is deflate level 9 to 0, and values outside that range count as the nearest end. */
    @Test
    public void testQualityToDeflateLevel() throws Exception {
        BufferedImage image = new BufferedImage(64, 64, BufferedImage.TYPE_BYTE_GRAY);
        for (int i = 0; i < 64 * 64; i++) {
            image.getRaster().setSample(i % 64, i / 64, 0, (i * i / 300) % 50);
        }
        float[] qualities = {-1, 0, 0.75f, 1, 2};
        int[] levels = {9, 9, 2, 0, 0};

        for (int i = 0; i < qualities.length; i++) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            new PNGWriter(false).writePNG(image, out, qualities[i], FilterType.FILTER_NONE);

            byte[] zlib = readZlibStream(splitChunks(out.toByteArray()));
            assertArrayEquals("quality=" + qualities[i], deflateRows(image, levels[i]), zlib);
        }
    }

    /** Compresses the rows of a gray image with the JDK, each after a filter byte of 0. */
    private static byte[] deflateRows(BufferedImage image, int level) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (DeflaterOutputStream deflate = new DeflaterOutputStream(out, new Deflater(level))) {
            for (byte[] row : readScanlines(image, image.getWidth())) {
                deflate.write(0);
                deflate.write(row);
            }
        }
        return out.toByteArray();
    }

    @Test
    public void testDefaultFilterRGBA() throws Exception {
        byte[] png = write(noiseImage(BufferedImage.TYPE_4BYTE_ABGR, 16, 16), FilterType.FILTER_DEFAULT);
        assertEquals(PAETH, readFilterTypes(png));
    }

    @Test
    public void testDefaultFilterSmallImage() throws Exception {
        byte[] png = write(noiseImage(BufferedImage.TYPE_4BYTE_ABGR, 7, 7), FilterType.FILTER_DEFAULT);
        assertEquals(NONE, readFilterTypes(png));
    }

    /** Only images smaller than 8 in both directions skip filtering. */
    @Test
    public void testDefaultFilterNarrowImage() throws Exception {
        byte[] png = write(noiseImage(BufferedImage.TYPE_4BYTE_ABGR, 7, 100), FilterType.FILTER_DEFAULT);
        assertEquals(PAETH, readFilterTypes(png));
    }

    @Test
    public void testDefaultFilterPalette() throws Exception {
        byte[] png = write(noiseImage(BufferedImage.TYPE_BYTE_INDEXED, 16, 16), FilterType.FILTER_DEFAULT);
        assertEquals(NONE, readFilterTypes(png));
    }

    /** The streaming path splits the compressed data in IDAT chunks of 32 KiB. */
    @Test
    public void testStreamingIdatChunks() throws Exception {
        BufferedImage image = noiseImage(BufferedImage.TYPE_4BYTE_ABGR, 200, 200);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new PNGWriter(false).writePNG(image, out, 0.75f, FilterType.FILTER_NONE);
        byte[] png = out.toByteArray();

        List<Integer> idatSizes = readIdatSizes(png);
        int total = idatSizes.stream().mapToInt(Integer::intValue).sum();
        assertEquals((total + PNGWriter.IDAT_CHUNK_SIZE - 1) / PNGWriter.IDAT_CHUNK_SIZE, idatSizes.size());
        for (int size : idatSizes.subList(0, idatSizes.size() - 1)) {
            assertEquals(PNGWriter.IDAT_CHUNK_SIZE, size);
        }
        ImageAssert.assertImagesEqual(image, ImageIO.read(new ByteArrayInputStream(png)));
    }

    /** An image above the one call limit streams on the libdeflate path too, in the writer and in the reader. */
    @Test
    public void testAboveOneCallLimit() throws Exception {
        assumeTrue("libdeflate native library is not available", Libdeflate.AVAILABLE);
        // 1024 rows of 8193 filtered bytes are just above the limit
        BufferedImage image = noiseImage(BufferedImage.TYPE_4BYTE_ABGR, 2048, 1024);
        assertTrue((2048 * 4 + 1L) * 1024 > Libdeflate.MAX_ONE_CALL_BYTES);

        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new PNGWriter(true).writePNG(image, out, 0.75f, FilterType.FILTER_SUB);
        byte[] png = out.toByteArray();

        assertTrue(readIdatSizes(png).size() > 1);
        try (PNGRowReader reader = new PNGRowReader(new ByteArrayInputStream(png), true)) {
            reader.readRow(new byte[reader.getBytesPerRow()], 0);
            assertFalse(reader.isOneCall());
        }
        List<byte[]> rows = readRows(png, true);
        List<byte[]> scanlines = readScanlines(image, 2048 * 4);
        for (int y = 0; y < rows.size(); y++) {
            assertArrayEquals("row " + y, scanlines.get(y), rows.get(y));
        }
    }

    @Test
    public void testPaletteDepthAbove8() {
        byte[] levels = new byte[4];
        IndexColorModel colorModel = new IndexColorModel(16, 4, levels, levels, levels);
        WritableRaster raster = Raster.createPackedRaster(DataBuffer.TYPE_USHORT, 4, 4, 1, 16, null);
        BufferedImage image = new BufferedImage(colorModel, raster, false, null);
        assertFalse(new PNGWriter().isScanlineSupported(image));
        assertRejected(image, null, "bitDepth=16");
    }

    /** BufferedImage refuses a palette larger than its pixel size allows, so the image only reports one. */
    @Test
    public void testPaletteLargerThanDepth() {
        byte[] levels = new byte[8];
        IndexColorModel colorModel = new IndexColorModel(2, 8, levels, levels, levels);
        BufferedImage image = new BufferedImage(4, 4, BufferedImage.TYPE_BYTE_BINARY) {
            @Override
            public ColorModel getColorModel() {
                return colorModel;
            }
        };
        assertFalse(new PNGWriter().isScanlineSupported(image));
        assertRejected(image, null, "paletteSize=8");
    }

    @Test
    public void testTextKeyEmpty() {
        assertRejected(noiseImage(BufferedImage.TYPE_4BYTE_ABGR, 4, 4), Map.of("", "value"), "PNG text key");
    }

    @Test
    public void testTextKeyTooLong() {
        String key = "k".repeat(80);
        assertRejected(noiseImage(BufferedImage.TYPE_4BYTE_ABGR, 4, 4), Map.of(key, "value"), "keyLength=80");
    }

    @Test
    public void testTextKeyWithNul() {
        assertRejected(noiseImage(BufferedImage.TYPE_4BYTE_ABGR, 4, 4), Map.of("a\0b", "value"), "PNG text key");
    }

    @Test
    public void testTextValueWithNul() {
        assertRejected(noiseImage(BufferedImage.TYPE_4BYTE_ABGR, 4, 4), Map.of("key", "a\0b"), "PNG text value");
    }

    /** Checks that writing fails with the message and writes nothing. */
    private static void assertRejected(BufferedImage image, Map<String, String> text, String message) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        PNGWriter writer = new PNGWriter(false);
        IllegalArgumentException e = assertThrows(
                IllegalArgumentException.class, () -> writer.writePNG(image, out, 0.75f, FilterType.FILTER_NONE, text));
        assertThat(e.getMessage(), containsString(message));
        assertEquals(0, out.size());
    }

    private static byte[] write(RenderedImage image, FilterType filter) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new PNGWriter(false).writePNG(image, out, 0.75f, filter);
        return out.toByteArray();
    }

    private static List<Integer> readIdatSizes(byte[] png) {
        return splitChunks(png).stream()
                .filter(c -> c.type() == ChunkType.IDAT.code())
                .map(c -> c.data().length)
                .collect(Collectors.toList());
    }

    private static BufferedImage noiseImage(int type, int width, int height) {
        BufferedImage image = new BufferedImage(width, height, type);
        WritableRaster raster = image.getRaster();
        int maxSample = type == BufferedImage.TYPE_USHORT_GRAY ? 65536 : 256;
        Random random = new Random(42);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                for (int band = 0; band < raster.getNumBands(); band++) {
                    raster.setSample(x, y, band, random.nextInt(maxSample));
                }
            }
        }
        return image;
    }

    /** The writer header follows the bit depth rules of the reader, see the PNG specification section 11.2.2. */
    @Test
    public void testHeaderBitDepthForColorType() {
        assertInvalidHeader(4, ColorType.RGB, "bitDepth=4, colorType=2");
        assertInvalidHeader(16, ColorType.PALETTE, "bitDepth=16, colorType=3");
        assertInvalidHeader(2, ColorType.GRAY_ALPHA, "bitDepth=2, colorType=4");
        assertInvalidHeader(1, ColorType.RGBA, "bitDepth=1, colorType=6");
        assertEquals(16, HeaderChunk.of(16, 16, 16, ColorType.RGBA).bitDepth());
    }

    private static void assertInvalidHeader(int bitDepth, ColorType colorType, String values) {
        IllegalArgumentException e =
                assertThrows(IllegalArgumentException.class, () -> HeaderChunk.of(16, 16, bitDepth, colorType));
        assertEquals("Invalid PNG bit depth for colour type, " + values, e.getMessage());
    }
}
