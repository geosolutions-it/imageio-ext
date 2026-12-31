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
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.isFastPath;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.joinChunks;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.readZlibStream;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.replaceIdat;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.splitChunks;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.useLibdeflate;
import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assume.assumeTrue;

import it.geosolutions.imageio.plugins.png.PNGTestSupport.RawChunk;
import it.geosolutions.imageioimpl.plugins.png.ImageAssert;
import java.awt.image.BufferedImage;
import java.awt.image.ColorModel;
import java.awt.image.ComponentSampleModel;
import java.awt.image.DataBuffer;
import java.awt.image.DataBufferByte;
import java.awt.image.DataBufferUShort;
import java.awt.image.IndexColorModel;
import java.awt.image.MultiPixelPackedSampleModel;
import java.awt.image.PixelInterleavedSampleModel;
import java.awt.image.Raster;
import java.awt.image.SampleModel;
import java.awt.image.WritableRaster;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import java.util.zip.Inflater;
import javax.imageio.IIOException;
import javax.imageio.ImageIO;
import org.junit.Test;
import org.junit.experimental.runners.Enclosed;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameters;

@RunWith(Enclosed.class)
public class PNGReaderTest {

    private static final File SUITE = new File("src/test/resources/pngsuite");

    /** Files PNGReader decodes with PNGRowReader. */
    private static final List<String> FAST = List.of(
            "basn0g08.png",
            "basn2c08.png",
            "basn3p01.png",
            "basn3p02.png",
            "basn3p04.png",
            "basn3p08.png",
            "basn4a08.png",
            "basn6a08.png",
            "tbbn3p08.png");

    /** Files PNGReader hands to ImageIO: interlaced, 16 bit, gray below 8 bits, tRNS on gray and on RGB. */
    private static final List<String> SLOW =
            List.of("basi0g08.png", "basn0g16.png", "basn0g04.png", "tbbn0g04.png", "tbrn2c08.png");

    /**
     * Reads every in-tree test file and a few generated ones with PNGReader and with ImageIO: the images must be equal,
     * or both readers must fail. Files PNGReader hands to ImageIO run once, the others on both inflate paths.
     */
    @RunWith(Parameterized.class)
    public static class SameAsImageIO {

        private final String path;

        private final byte[] png;

        public SameAsImageIO(String path, String name, byte[] png) {
            this.path = path;
            this.png = png;
        }

        @Parameters(name = "{0} {1}")
        public static Collection<Object[]> parameters() throws Exception {
            Map<String, byte[]> files = new TreeMap<>();
            for (File source : PNGRowReaderDifferentialTest.SOURCES) {
                for (File file : source.listFiles((dir, name) -> name.endsWith(".png"))) {
                    files.put(source.getName() + "/" + file.getName(), Files.readAllBytes(file.toPath()));
                }
            }
            // the reader swaps red and blue 8 pixels at a time, then pixel by pixel
            files.put("RGB 1 x 1", rgbRowPng(1));
            files.put("RGB 7 x 1", rgbRowPng(7));
            files.put("RGB 9 x 1", rgbRowPng(9));
            files.put("palette with 5 of 256 entries", shortPalettePng(false));
            files.put("palette with 5 of 256 entries and 3 alphas", shortPalettePng(true));
            // ImageIO accepts these, PNGRowReader refuses them
            files.put(
                    "tRNS longer than the palette",
                    replaceChunk(shortPalettePng(true), ChunkType.TRNS.code(), new byte[10]));
            files.put(
                    "PLTE length not a multiple of 3",
                    replaceChunk(shortPalettePng(false), ChunkType.PLTE.code(), new byte[16]));
            // PNGRowReader refuses these, PNG specification section 5.6
            files.put("tRNS before PLTE", moveTransparencyFirst(shortPalettePng(true)));
            files.put("second PLTE", addSecondPalette(shortPalettePng(false)));
            // PNGRowReader refuses a tRNS above 256 bytes, ImageIO skips a tRNS in an RGBA image
            files.put("RGBA with a 1 MiB tRNS", addChunk(rgbaPng(), ChunkType.TRNS.code(), new byte[1 << 20]));
            files.put("30000 x 30000 RGBA", setSize(rgbaPng(), 30000, 30000));
            List<Object[]> result = new ArrayList<>();
            files.forEach((name, png) -> {
                if (isFastPath(png)) {
                    result.add(new Object[] {LIBDEFLATE, name, png});
                    result.add(new Object[] {JDK, name, png});
                } else {
                    result.add(new Object[] {"ImageIO", name, png});
                }
            });
            return result;
        }

        @Test
        public void testSameAsImageIO() throws Exception {
            assertSameAsImageIO(png, useLibdeflate(path));
        }
    }

    /** Tests the stream handling and the differences from ImageIO. */
    public static class Behaviour {

        /**
         * PNGRowReader refuses image data longer than the declared height, ImageIO ignores it: the outcome shows which
         * reader decoded the file.
         */
        @Test
        public void testPathTaken() throws Exception {
            assumeTrue("libdeflate native library is not available", Libdeflate.AVAILABLE);
            for (String name : FAST) {
                byte[] png = oneRowLess(readSuite(name));
                assertNotNull(name, ImageIO.read(new ByteArrayInputStream(png)));
                assertThrows(name, IIOException.class, () -> PNGReader.read(new ByteArrayInputStream(png), true));
            }
            for (String name : SLOW) {
                byte[] png = oneRowLess(readSuite(name));
                assertNotNull(name, ImageIO.read(new ByteArrayInputStream(png)));
                assertSameAsImageIO(png, true);
            }
        }

        /** ImageIO accepts image data that stops right after the last row, PNGRowReader needs its end and checksum. */
        @Test
        public void testIncompleteZlibStream() throws Exception {
            List<RawChunk> chunks = splitChunks(rgbaPng());
            byte[] zlib = readZlibStream(chunks);
            byte[] noChecksum = Arrays.copyOf(zlib, zlib.length - 4);

            Inflater inflater = new Inflater();
            inflater.setInput(zlib);
            byte[] rows = new byte[32 * (1 + 32 * 4)];
            assertEquals(rows.length, inflater.inflate(rows));
            inflater.end();
            ByteArrayOutputStream noFinalBlock = new ByteArrayOutputStream();
            // flush() ends the last block without marking it as final
            Deflater deflater = new Deflater();
            DeflaterOutputStream deflate = new DeflaterOutputStream(noFinalBlock, deflater, true);
            deflate.write(rows);
            deflate.flush();
            deflater.end();

            for (byte[] idat : new byte[][] {noChecksum, noFinalBlock.toByteArray()}) {
                byte[] png = joinChunks(replaceIdat(chunks, idat));
                ImageAssert.assertImagesEqual(
                        ImageIO.read(new ByteArrayInputStream(rgbaPng())), ImageIO.read(new ByteArrayInputStream(png)));
                for (boolean libdeflate : new boolean[] {Libdeflate.AVAILABLE, false}) {
                    IIOException e = assertThrows(
                            IIOException.class, () -> PNGReader.read(new ByteArrayInputStream(png), libdeflate));
                    assertThat(e.getMessage(), containsString("Cannot inflate PNG image data"));
                }
            }
        }

        /** Above the recording limit, a file ImageIO has to read fails, a file PNGRowReader reads does not. */
        @Test
        public void testLargeChunkBeforeImageData() throws Exception {
            assumeTrue("libdeflate native library is not available", Libdeflate.AVAILABLE);
            byte[] slow = addTextChunk(readSuite("basn0g16.png"), PNGReader.MAX_RECORDED_BYTES);
            IIOException e = assertThrows(IIOException.class, () -> PNGReader.read(new ByteArrayInputStream(slow)));
            assertThat(e.getMessage(), containsString("limit=" + PNGReader.MAX_RECORDED_BYTES));

            assertSameAsImageIO(addTextChunk(readSuite("basn6a08.png"), PNGReader.MAX_RECORDED_BYTES), true);
        }

        /**
         * PNGRowReader refuses an unknown critical chunk; ImageIO decodes the file, and PNGReader returns its image.
         */
        @Test
        public void testUnknownCriticalChunk() throws Exception {
            List<RawChunk> chunks = new ArrayList<>(splitChunks(rgbaPng()));
            chunks.add(1, new RawChunk(ChunkType.of("ABCD").code(), new byte[10]));
            byte[] png = joinChunks(chunks);

            assertNotNull(ImageIO.read(new ByteArrayInputStream(png)));
            assertSameAsImageIO(png, Libdeflate.AVAILABLE);
        }

        /** PNGRowReader refuses a second IHDR; ImageIO decodes the file, and PNGReader returns its image. */
        @Test
        public void testRepeatedHeader() throws Exception {
            List<RawChunk> chunks = new ArrayList<>(splitChunks(rgbaPng()));
            chunks.add(1, chunks.get(0));
            byte[] png = joinChunks(chunks);

            assertNotNull(ImageIO.read(new ByteArrayInputStream(png)));
            assertSameAsImageIO(png, Libdeflate.AVAILABLE);
        }

        @Test
        public void testShortReadsAndSkips() throws Exception {
            for (String name : List.of("basn6a08.png", "basn0g16.png")) {
                byte[] png = addTextChunk(readSuite(name), 1000);
                BufferedImage expected = ImageIO.read(new ByteArrayInputStream(png));
                BufferedImage actual = PNGReader.read(new OneByteStream(new ByteArrayInputStream(png)));
                assertDataEqual(
                        expected.getRaster().getDataBuffer(), actual.getRaster().getDataBuffer());
            }
        }

        @Test
        public void testNotPng() throws Exception {
            ByteArrayOutputStream jpeg = new ByteArrayOutputStream();
            ImageIO.write(new BufferedImage(8, 8, BufferedImage.TYPE_3BYTE_BGR), "jpeg", jpeg);
            IIOException e = assertThrows(
                    IIOException.class, () -> PNGReader.read(new ByteArrayInputStream(jpeg.toByteArray())));
            assertThat(e.getMessage(), containsString("Not a PNG stream"));
        }

        @Test
        public void testStreamNotClosed() throws Exception {
            for (String name : List.of("basn6a08.png", "basn0g16.png")) {
                OneByteStream in = new OneByteStream(new ByteArrayInputStream(readSuite(name)));
                PNGReader.read(in);
                assertFalse(name, in.closed);
            }
        }
    }

    /**
     * Checks PNGReader against ImageIO on one file: same type, colour model, sample model and data, or an IOException
     * when ImageIO fails.
     */
    static void assertSameAsImageIO(byte[] png, boolean libdeflate) throws IOException {
        BufferedImage expected;
        try {
            expected = ImageIO.read(new ByteArrayInputStream(png));
        } catch (IOException e) {
            expected = null;
        }
        if (expected == null) {
            assertThrows(IOException.class, () -> PNGReader.read(new ByteArrayInputStream(png), libdeflate));
            return;
        }

        BufferedImage actual = PNGReader.read(new ByteArrayInputStream(png), libdeflate);

        assertEquals(expected.getType(), actual.getType());
        assertColorModelsEqual(expected.getColorModel(), actual.getColorModel());
        assertSampleModelsEqual(expected.getSampleModel(), actual.getSampleModel());
        assertDataEqual(expected.getRaster().getDataBuffer(), actual.getRaster().getDataBuffer());
    }

    /** Returns one byte per read and skips at most one byte per skip, recording whether it was closed. */
    private static final class OneByteStream extends FilterInputStream {

        boolean closed;

        OneByteStream(InputStream in) {
            super(in);
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            return super.read(b, off, Math.min(len, 1));
        }

        @Override
        public long skip(long n) throws IOException {
            return super.skip(Math.min(n, 1));
        }

        @Override
        public void close() throws IOException {
            closed = true;
            super.close();
        }
    }

    private static byte[] readSuite(String name) throws IOException {
        return Files.readAllBytes(new File(SUITE, name).toPath());
    }

    private static byte[] rgbaPng() throws IOException {
        return readSuite("basn6a08.png");
    }

    /** Returns an RGB image of one row, with a different value in every sample. */
    private static byte[] rgbRowPng(int width) throws IOException {
        BufferedImage image = new BufferedImage(width, 1, BufferedImage.TYPE_3BYTE_BGR);
        byte[] samples = ((DataBufferByte) image.getRaster().getDataBuffer()).getData();
        for (int i = 0; i < samples.length; i++) {
            samples[i] = (byte) (9 * i + 1);
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        return out.toByteArray();
    }

    /** Sets the size in the IHDR chunk; the CRC is left stale, neither reader checks it. */
    private static byte[] setSize(byte[] png, int width, int height) {
        byte[] copy = png.clone();
        ByteBuffer.wrap(copy).putInt(16, width).putInt(20, height);
        return copy;
    }

    private static byte[] oneRowLess(byte[] png) {
        ByteBuffer buffer = ByteBuffer.wrap(png);
        return setSize(png, buffer.getInt(16), buffer.getInt(20) - 1);
    }

    /** Inserts a tEXt chunk with a payload of the given size right after IHDR. */
    private static byte[] addTextChunk(byte[] png, int size) {
        byte[] text = new byte[size];
        byte[] keyword = "Comment".getBytes(StandardCharsets.ISO_8859_1);
        System.arraycopy(keyword, 0, text, 0, keyword.length);
        Arrays.fill(text, keyword.length + 1, size, (byte) 'a');
        return addChunk(png, ChunkType.TEXT.code(), text);
    }

    /** Inserts a chunk right after IHDR. */
    private static byte[] addChunk(byte[] png, int type, byte[] data) {
        List<RawChunk> chunks = new ArrayList<>(splitChunks(png));
        chunks.add(1, new RawChunk(type, data));
        return joinChunks(chunks);
    }

    private static byte[] moveTransparencyFirst(byte[] png) {
        List<RawChunk> chunks = new ArrayList<>(splitChunks(png));
        RawChunk transparency = chunks.stream()
                .filter(c -> c.type() == ChunkType.TRNS.code())
                .findFirst()
                .orElseThrow();
        chunks.remove(transparency);
        chunks.add(1, transparency);
        return joinChunks(chunks);
    }

    private static byte[] addSecondPalette(byte[] png) {
        List<RawChunk> chunks = new ArrayList<>(splitChunks(png));
        RawChunk palette = chunks.stream()
                .filter(c -> c.type() == ChunkType.PLTE.code())
                .findFirst()
                .orElseThrow();
        chunks.add(chunks.indexOf(palette) + 1, palette);
        return joinChunks(chunks);
    }

    /**
     * An 8 bit palette image with 5 PLTE entries, so the reader pads the colour model to 256 entries as ImageIO does,
     * with or without a tRNS chunk shorter than the palette.
     */
    private static byte[] shortPalettePng(boolean alpha) throws Exception {
        byte[] levels = {0, 60, 120, (byte) 180, (byte) 240};
        byte[] alphas = {0, (byte) 128, (byte) 200, (byte) 255, (byte) 255};
        IndexColorModel colorModel = alpha
                ? new IndexColorModel(8, 5, levels, levels, levels, alphas)
                : new IndexColorModel(8, 5, levels, levels, levels);
        WritableRaster raster = Raster.createWritableRaster(
                new PixelInterleavedSampleModel(DataBuffer.TYPE_BYTE, 13, 7, 1, 13, new int[] {0}), null);
        for (int y = 0; y < 7; y++) {
            for (int x = 0; x < 13; x++) {
                raster.setSample(x, y, 0, (x + y) % 5);
            }
        }
        BufferedImage image = new BufferedImage(colorModel, raster, false, null);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new PNGWriter(false).writePNG(image, out, 0.75f, FilterType.FILTER_NONE);
        return out.toByteArray();
    }

    private static byte[] replaceChunk(byte[] png, int type, byte[] data) {
        List<RawChunk> chunks = new ArrayList<>();
        for (RawChunk chunk : splitChunks(png)) {
            chunks.add(chunk.type() == type ? new RawChunk(type, data) : chunk);
        }
        return joinChunks(chunks);
    }

    private static void assertColorModelsEqual(ColorModel expected, ColorModel actual) {
        if (!(expected instanceof IndexColorModel)) {
            assertEquals(expected, actual);
            return;
        }
        IndexColorModel expectedIndex = (IndexColorModel) expected;
        IndexColorModel actualIndex = (IndexColorModel) actual;
        assertEquals(expectedIndex.getMapSize(), actualIndex.getMapSize());
        assertEquals(expectedIndex.getTransparency(), actualIndex.getTransparency());
        for (int i = 0; i < expectedIndex.getMapSize(); i++) {
            assertEquals("entry " + i, expectedIndex.getRGB(i), actualIndex.getRGB(i));
        }
    }

    private static void assertSampleModelsEqual(SampleModel expected, SampleModel actual) {
        assertEquals(expected.getClass(), actual.getClass());
        assertEquals(expected.getWidth(), actual.getWidth());
        assertEquals(expected.getHeight(), actual.getHeight());
        assertEquals(expected.getNumBands(), actual.getNumBands());
        assertArrayEquals(expected.getSampleSize(), actual.getSampleSize());
        if (expected instanceof ComponentSampleModel) {
            ComponentSampleModel expectedComponent = (ComponentSampleModel) expected;
            ComponentSampleModel actualComponent = (ComponentSampleModel) actual;
            assertArrayEquals(expectedComponent.getBandOffsets(), actualComponent.getBandOffsets());
            assertEquals(expectedComponent.getPixelStride(), actualComponent.getPixelStride());
            assertEquals(expectedComponent.getScanlineStride(), actualComponent.getScanlineStride());
        } else if (expected instanceof MultiPixelPackedSampleModel) {
            assertEquals(
                    ((MultiPixelPackedSampleModel) expected).getScanlineStride(),
                    ((MultiPixelPackedSampleModel) actual).getScanlineStride());
        }
    }

    private static void assertDataEqual(DataBuffer expected, DataBuffer actual) {
        assertEquals(expected.getClass(), actual.getClass());
        if (expected instanceof DataBufferByte) {
            assertArrayEquals(((DataBufferByte) expected).getData(), ((DataBufferByte) actual).getData());
        } else {
            assertArrayEquals(((DataBufferUShort) expected).getData(), ((DataBufferUShort) actual).getData());
        }
    }
}
