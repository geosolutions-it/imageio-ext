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
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.joinChunks;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.readRows;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.readRowsWithPNGJ;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.readZlibStream;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.replaceIdat;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.splitChunks;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.useLibdeflate;
import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import it.geosolutions.imageio.plugins.png.PNGTestSupport.RawChunk;
import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Random;
import java.util.zip.Deflater;
import java.util.zip.DeflaterOutputStream;
import javax.imageio.IIOException;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameters;

/** Feeds the row reader broken and hostile files, built by editing the bytes of valid ones. */
@RunWith(Parameterized.class)
public class PNGRowReaderHostileTest {

    private static final int WIDTH = 16;

    private static final int HEIGHT = 8;

    /** Offset of the IHDR payload in a PNG file: signature, chunk length and chunk type. */
    private static final int IHDR_DATA = 16;

    // offsets of the IHDR fields, PNG specification section 11.2.2
    private static final int WIDTH_OFFSET = IHDR_DATA;

    private static final int HEIGHT_OFFSET = IHDR_DATA + 4;

    private static final int BIT_DEPTH_OFFSET = IHDR_DATA + 8;

    private static final int COLOR_TYPE_OFFSET = IHDR_DATA + 9;

    private static final int COMPRESSION_METHOD_OFFSET = IHDR_DATA + 10;

    private static final int FILTER_METHOD_OFFSET = IHDR_DATA + 11;

    private static final int INTERLACE_METHOD_OFFSET = IHDR_DATA + 12;

    /** Bytes of a chunk before its data: length and type. */
    private static final int LENGTH_AND_TYPE_BYTES = 8;

    /** Bytes of the CRC after the data of a chunk. */
    private static final int CRC_BYTES = 4;

    /** Offset of the first chunk after IHDR. */
    private static final int AFTER_IHDR = IHDR_DATA + HeaderChunk.LENGTH + CRC_BYTES;

    /** A chunk length of 2 GiB, one more than the PNG specification allows. Java reads it as a negative int. */
    private static final int LENGTH_2GB = 0x80000000;

    /** An image width or height that is valid, but far larger than the image data. */
    private static final int HUGE_SIZE = 2_000_000_000;

    /** More extra IDAT bytes than the one call path accepts: its limit is 64 KiB above the image size. */
    private static final int TOO_MANY_IDAT_BYTES = 70_000;

    private final String path;

    public PNGRowReaderHostileTest(String path) {
        this.path = path;
    }

    @Parameters(name = "{0}")
    public static Collection<Object[]> parameters() {
        return Arrays.asList(new Object[][] {{LIBDEFLATE}, {JDK}});
    }

    @Test
    public void testWrongSignature() throws Exception {
        byte[] png = rgbaPng(HEIGHT);
        png[1] = 'J';
        assertFails(png, "signature");
    }

    @Test
    public void testTruncatedHeader() throws Exception {
        assertFails(Arrays.copyOf(rgbaPng(HEIGHT), IHDR_DATA + 5), "Truncated PNG stream inside a chunk");
    }

    /** An IHDR chunk always has 13 bytes, this one declares 12. */
    @Test
    public void testWrongHeaderLength() throws Exception {
        byte[] png = rgbaPng(HEIGHT);
        ByteBuffer.wrap(png).putInt(ChunkInput.SIGNATURE.length, HeaderChunk.LENGTH - 1);
        assertFails(png, "does not start with a valid IHDR");
    }

    @Test
    public void testTruncatedAfterHeader() throws Exception {
        assertFails(Arrays.copyOf(rgbaPng(HEIGHT), AFTER_IHDR + 2), "Truncated PNG stream");
    }

    @Test
    public void testUnknownColorType() throws Exception {
        byte[] png = rgbaPng(HEIGHT);
        png[COLOR_TYPE_OFFSET] = 5;
        assertFails(png, "Invalid PNG bit depth for colour type");
    }

    @Test
    public void testSecondIdatLengthAbove2GB() throws Exception {
        List<RawChunk> chunks = splitChunks(rgbaPng(HEIGHT));
        byte[] zlib = readZlibStream(chunks);
        int firstLength = 10;
        List<RawChunk> idats = List.of(
                new RawChunk(ChunkType.IDAT.code(), Arrays.copyOf(zlib, firstLength)),
                new RawChunk(ChunkType.IDAT.code(), Arrays.copyOfRange(zlib, firstLength, zlib.length)));
        byte[] png = joinChunks(replaceIdat(chunks, idats));
        int secondIdat = AFTER_IHDR + LENGTH_AND_TYPE_BYTES + firstLength + CRC_BYTES;
        ByteBuffer.wrap(png).putInt(secondIdat, LENGTH_2GB);
        assertFails(png, "PNG chunk is too long");
    }

    @Test
    public void testChunkLengthAbove2GB() throws Exception {
        byte[] png = rgbaPng(HEIGHT);
        ByteBuffer.wrap(png).putInt(AFTER_IHDR, LENGTH_2GB);
        assertFails(png, "PNG chunk is too long");
    }

    @Test
    public void testZeroSize() throws Exception {
        byte[] png = rgbaPng(HEIGHT);
        ByteBuffer.wrap(png).putInt(WIDTH_OFFSET, 0);
        assertFails(png, "Invalid PNG size");
        png = rgbaPng(HEIGHT);
        ByteBuffer.wrap(png).putInt(HEIGHT_OFFSET, 0);
        assertFails(png, "Invalid PNG size");
    }

    @Test
    public void testBitDepthIllegalForColorType() throws Exception {
        // RGBA at 4 bits, gray at 3 bits, palette at 16 bits
        for (int[] header : new int[][] {{4, 6}, {3, 0}, {16, 3}}) {
            byte[] png = rgbaPng(HEIGHT);
            png[BIT_DEPTH_OFFSET] = (byte) header[0];
            png[COLOR_TYPE_OFFSET] = (byte) header[1];
            assertFails(png, "Invalid PNG bit depth");
        }
    }

    @Test
    public void testFirstChunkNotIhdr() throws Exception {
        byte[] png = rgbaPng(HEIGHT);
        png[ChunkInput.SIGNATURE.length + 7] = 'X';
        assertFails(png, "does not start with a valid IHDR");
    }

    /** The stream ends inside an ancillary chunk the reader skips. */
    @Test
    public void testTruncatedInsideSkippedChunk() throws Exception {
        List<RawChunk> chunks = new ArrayList<>(splitChunks(rgbaPng(HEIGHT)));
        chunks.add(1, new RawChunk(ChunkType.TEXT.code(), new byte[100]));
        byte[] png = joinChunks(chunks);
        assertFails(Arrays.copyOf(png, AFTER_IHDR + LENGTH_AND_TYPE_BYTES + 50), "Truncated PNG stream");
    }

    /** A chunk type the reader does not know with an upper case first letter is critical: the file is refused. */
    @Test
    public void testUnknownCriticalChunk() throws Exception {
        List<RawChunk> chunks = new ArrayList<>(splitChunks(rgbaPng(HEIGHT)));
        chunks.add(1, new RawChunk(ChunkType.of("ABCD").code(), new byte[10]));
        assertFails(joinChunks(chunks), "Unknown critical PNG chunk, type=ABCD");
    }

    /** A type with bytes that are not letters is printed in hex, so the message stays printable. */
    @Test
    public void testUnknownCriticalChunkNotLetters() throws Exception {
        List<RawChunk> chunks = new ArrayList<>(splitChunks(rgbaPng(HEIGHT)));
        chunks.add(1, new RawChunk(0x0D0A1B41, new byte[10]));
        assertFails(joinChunks(chunks), "Unknown critical PNG chunk, type=0x0D0A1B41");
    }

    @Test
    public void testRepeatedHeader() throws Exception {
        List<RawChunk> chunks = new ArrayList<>(splitChunks(rgbaPng(HEIGHT)));
        chunks.add(1, chunks.get(0));
        assertFails(joinChunks(chunks), "PNG IHDR chunk is repeated");
    }

    @Test
    public void testRepeatedPalette() throws Exception {
        List<RawChunk> chunks = new ArrayList<>(splitChunks(rgbaPng(HEIGHT)));
        chunks.add(1, new RawChunk(ChunkType.PLTE.code(), new byte[3]));
        chunks.add(2, new RawChunk(ChunkType.PLTE.code(), new byte[3]));
        assertFails(joinChunks(chunks), "PNG PLTE chunk is repeated or follows tRNS");
    }

    /** A chunk type the reader does not know with a lower case first letter is ancillary: it is skipped. */
    @Test
    public void testUnknownAncillaryChunk() throws Exception {
        byte[] png = rgbaPng(HEIGHT);
        List<RawChunk> chunks = new ArrayList<>(splitChunks(png));
        chunks.add(1, new RawChunk(ChunkType.of("aBCD").code(), new byte[10]));
        assertRowsEqual(readRowsWithPNGJ(png), readRows(joinChunks(chunks), useLibdeflate(path)));
    }

    /** Compression, filter and interlace methods outside the PNG specification. */
    @Test
    public void testUnknownMethods() throws Exception {
        int[][] unknownMethods = {
            {COMPRESSION_METHOD_OFFSET, 1}, {FILTER_METHOD_OFFSET, 1}, {INTERLACE_METHOD_OFFSET, 2}
        };
        for (int[] field : unknownMethods) {
            byte[] png = rgbaPng(HEIGHT);
            png[field[0]] = (byte) field[1];
            assertFails(png, "Unknown PNG method");
        }
    }

    /** The header of an interlaced image is read, its rows are refused. */
    @Test
    public void testInterlaced() throws Exception {
        byte[] png = rgbaPng(HEIGHT);
        png[INTERLACE_METHOD_OFFSET] = 1;
        try (PNGRowReader reader = new PNGRowReader(new ByteArrayInputStream(png), useLibdeflate(path))) {
            assertTrue(reader.isInterlaced());
            assertEquals(WIDTH, reader.getWidth());
            IIOException e = assertThrows(IIOException.class, () -> reader.readRow(new byte[WIDTH * 4], 0));
            assertThat(e.getMessage(), containsString("interlaced"));
        }
    }

    @Test
    public void testHugeWidth() throws Exception {
        byte[] png = rgbaPng(HEIGHT);
        ByteBuffer.wrap(png).putInt(WIDTH_OFFSET, HUGE_SIZE);
        assertFails(png, "PNG row is too long");
    }

    /** Declares 8 GB of image data with a few hundred bytes of IDAT: must fail without allocating for the size. */
    @Test
    public void testHugeHeight() throws Exception {
        byte[] png = rgbaPng(HEIGHT);
        ByteBuffer.wrap(png).putInt(WIDTH_OFFSET, 1000).putInt(HEIGHT_OFFSET, HUGE_SIZE);
        assertFails(png, "PNG image data is shorter than expected");
    }

    /** Declares the largest image the one call path inflates, with a few hundred bytes of IDAT. */
    @Test
    public void testSizeAtOneCallLimit() throws Exception {
        byte[] png = rgbaPng(HEIGHT);
        ByteBuffer.wrap(png).putInt(WIDTH_OFFSET, 1024).putInt(HEIGHT_OFFSET, 2047);
        assertTrue((1024 * 4 + 1L) * 2047 <= Libdeflate.MAX_ONE_CALL_BYTES);
        assertFails(png, "PNG image data is shorter than expected");
    }

    @Test
    public void testDeclaredSizeLargerThanData() throws Exception {
        byte[] png = rgbaPng(HEIGHT);
        ByteBuffer.wrap(png).putInt(HEIGHT_OFFSET, HEIGHT * 2);
        assertFails(png, "PNG image data is shorter than expected");
    }

    /** The IDAT size limit protects the one call path, which collects all IDAT data before inflating. */
    @Test
    public void testIdatLargerThanNeeded() throws Exception {
        assumeTrue("the IDAT size limit applies to the one call path", LIBDEFLATE.equals(path));
        List<RawChunk> chunks = splitChunks(rgbaPng(HEIGHT));
        List<RawChunk> idats = List.of(
                new RawChunk(ChunkType.IDAT.code(), readZlibStream(chunks)),
                new RawChunk(ChunkType.IDAT.code(), new byte[TOO_MANY_IDAT_BYTES]));
        assertFails(joinChunks(replaceIdat(chunks, idats)), "PNG IDAT data is larger than the image can need");
    }

    /** The streaming path stops reading at the end of the zlib stream, so it accepts IDAT data of any size after it. */
    @Test
    public void testIdatLargerThanNeededStreaming() throws Exception {
        assumeTrue("the streaming path has no IDAT size limit", JDK.equals(path));
        byte[] png = rgbaPng(HEIGHT);
        List<RawChunk> chunks = splitChunks(png);
        List<RawChunk> idats = List.of(
                new RawChunk(ChunkType.IDAT.code(), readZlibStream(chunks)),
                new RawChunk(ChunkType.IDAT.code(), new byte[TOO_MANY_IDAT_BYTES]));

        assertRowsEqual(readRowsWithPNGJ(png), readRows(joinChunks(replaceIdat(chunks, idats)), false));
    }

    /** Bytes after the end of the zlib stream, in the same IDAT chunk, are ignored on both paths. */
    @Test
    public void testBytesAfterZlibStream() throws Exception {
        byte[] png = rgbaPng(HEIGHT);
        List<RawChunk> chunks = splitChunks(png);
        byte[] zlib = readZlibStream(chunks);
        byte[] longer = Arrays.copyOf(zlib, zlib.length + 20);
        Arrays.fill(longer, zlib.length, longer.length, (byte) 7);
        byte[] trailing = joinChunks(replaceIdat(chunks, longer));

        assertRowsEqual(readRowsWithPNGJ(png), readRows(trailing, useLibdeflate(path)));
    }

    /** A further IDAT chunk after the end of the zlib stream, within the size limit, is ignored on both paths. */
    @Test
    public void testIdatAfterZlibStream() throws Exception {
        byte[] png = rgbaPng(HEIGHT);
        List<RawChunk> chunks = splitChunks(png);
        byte[] extra = new byte[20];
        Arrays.fill(extra, (byte) 7);
        List<RawChunk> idats = List.of(
                new RawChunk(ChunkType.IDAT.code(), readZlibStream(chunks)),
                new RawChunk(ChunkType.IDAT.code(), extra));

        assertRowsEqual(readRowsWithPNGJ(png), readRows(joinChunks(replaceIdat(chunks, idats)), useLibdeflate(path)));
    }

    @Test
    public void testTruncatedInsideIdat() throws Exception {
        byte[] png = rgbaPng(HEIGHT);
        assertFails(Arrays.copyOf(png, AFTER_IHDR + LENGTH_AND_TYPE_BYTES + 20), "Truncated PNG stream inside");
    }

    @Test
    public void testTruncatedZlibStream() throws Exception {
        List<RawChunk> chunks = splitChunks(rgbaPng(HEIGHT));
        byte[] zlib = readZlibStream(chunks);
        byte[] half = Arrays.copyOf(zlib, zlib.length / 2);
        assertFails(joinChunks(replaceIdat(chunks, half)), "Cannot inflate");
    }

    @Test
    public void testCorruptDeflateData() throws Exception {
        List<RawChunk> chunks = splitChunks(rgbaPng(HEIGHT));
        byte[] zlib = readZlibStream(chunks);
        // block type 3 is reserved, see RFC 1951 section 3.2.3
        zlib[2] |= 0x06;
        assertFails(joinChunks(replaceIdat(chunks, zlib)), "Cannot inflate");
    }

    @Test
    public void testCorruptAdler32() throws Exception {
        List<RawChunk> chunks = splitChunks(rgbaPng(HEIGHT));
        byte[] zlib = readZlibStream(chunks);
        zlib[zlib.length - 1] ^= (byte) 0xFF;
        assertFails(joinChunks(replaceIdat(chunks, zlib)), "Cannot inflate");
    }

    @Test
    public void testExtraDataAfterLastRow() throws Exception {
        byte[] png = rgbaPng(HEIGHT + 1);
        ByteBuffer.wrap(png).putInt(HEIGHT_OFFSET, HEIGHT);
        assertFails(png, "Cannot inflate");
    }

    @Test
    public void testInvalidFilterType() throws Exception {
        List<RawChunk> chunks = splitChunks(rgbaPng(HEIGHT));
        byte[] filtered = new byte[(WIDTH * 4 + 1) * HEIGHT];
        filtered[0] = 5;
        assertFails(joinChunks(replaceIdat(chunks, deflate(filtered))), "Invalid PNG filter type");
    }

    /** After a failed call every other one fails too, instead of returning rows from an array of another image. */
    @Test
    public void testReadAfterFailure() throws Exception {
        byte[] filtered = new byte[(WIDTH * 4 + 1) * HEIGHT];
        filtered[0] = 5;
        byte[] png = joinChunks(replaceIdat(splitChunks(rgbaPng(HEIGHT)), deflate(filtered)));

        try (PNGRowReader reader = new PNGRowReader(new ByteArrayInputStream(png), useLibdeflate(path))) {
            byte[] row = new byte[reader.getBytesPerRow()];
            assertThrows(IIOException.class, () -> reader.readRow(row, 0));

            IllegalStateException e = assertThrows(IllegalStateException.class, () -> reader.readRow(row, 0));
            assertThat(e.getMessage(), containsString("failed on an earlier call, nextRow=0"));
        }
    }

    @Test
    public void testIendBeforeIdat() throws Exception {
        List<RawChunk> chunks = splitChunks(rgbaPng(HEIGHT));
        assertFails(joinChunks(replaceIdat(chunks, List.of())), "IEND before any IDAT");
    }

    @Test
    public void testPaletteMissing() throws Exception {
        List<RawChunk> chunks = removeChunks(splitChunks(palettePng()), ChunkType.PLTE.code());
        assertFails(joinChunks(chunks), "no PLTE chunk");
    }

    @Test
    public void testPaletteLength() throws Exception {
        for (int length : new int[] {10, 0, 257 * 3}) {
            assertFails(withPalette(new byte[length]), "Invalid PNG PLTE length");
        }
    }

    @Test
    public void testTransparencyLongerThanPalette() throws Exception {
        List<RawChunk> chunks = new ArrayList<>();
        for (RawChunk chunk : splitChunks(palettePng())) {
            chunks.add(
                    chunk.type() == ChunkType.TRNS.code() ? new RawChunk(ChunkType.TRNS.code(), new byte[5]) : chunk);
        }
        assertFails(joinChunks(chunks), "PNG tRNS is longer than the palette");
    }

    /** A tRNS chunk above 256 bytes is refused before its data is read, so its length decides no allocation. */
    @Test
    public void testTransparencyTooLong() throws Exception {
        int length = 1 << 20;
        List<RawChunk> chunks = new ArrayList<>(splitChunks(rgbaPng(HEIGHT)));
        chunks.add(1, new RawChunk(ChunkType.TRNS.code(), new byte[length]));
        byte[] png = joinChunks(chunks);
        ByteArrayInputStream in = new ByteArrayInputStream(png);
        boolean libdeflate = useLibdeflate(path);

        IIOException e = assertThrows(IIOException.class, () -> new PNGRowReader(in, libdeflate));
        assertThat(e.getMessage(), containsString("Invalid PNG tRNS length, length=" + length));
        // read up to the tRNS length and type, nothing of its data
        assertEquals(png.length - AFTER_IHDR - LENGTH_AND_TYPE_BYTES, in.available());
    }

    /** A stream that ends right after the last IDAT payload, without CRC and IEND, is accepted. */
    @Test
    public void testMissingIend() throws Exception {
        byte[] png = rgbaPng(HEIGHT);
        int iendLength = LENGTH_AND_TYPE_BYTES + CRC_BYTES;
        byte[] truncated = Arrays.copyOf(png, png.length - iendLength - CRC_BYTES);

        assertRowsEqual(readRowsWithPNGJ(png), readRows(truncated, useLibdeflate(path)));
    }

    private void assertFails(byte[] png, String message) {
        boolean libdeflate = useLibdeflate(path);
        IIOException e = assertThrows(IIOException.class, () -> readRows(png, libdeflate));
        assertThat(e.getMessage(), containsString(message));
    }

    /** Returns a WIDTH x height RGBA noise image as PNG, with no chunks between IHDR and IDAT. */
    private static byte[] rgbaPng(int height) throws Exception {
        BufferedImage image = new BufferedImage(WIDTH, height, BufferedImage.TYPE_4BYTE_ABGR);
        Random random = new Random(42);
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < WIDTH; x++) {
                image.setRGB(x, y, random.nextInt());
            }
        }
        return write(image);
    }

    /** Returns a palette image with 4 entries and transparency as PNG. */
    private static byte[] palettePng() throws Exception {
        byte[] levels = {0, 64, (byte) 128, (byte) 255};
        IndexColorModel colorModel = new IndexColorModel(8, 4, levels, levels, levels, levels);
        BufferedImage image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_BYTE_INDEXED, colorModel);
        return write(image);
    }

    private static byte[] write(BufferedImage image) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new PNGWriter(false).writePNG(image, out, 0.75f, FilterType.FILTER_NONE);
        return out.toByteArray();
    }

    private static byte[] withPalette(byte[] palette) throws Exception {
        List<RawChunk> chunks = new ArrayList<>();
        for (RawChunk chunk : removeChunks(splitChunks(palettePng()), ChunkType.TRNS.code())) {
            chunks.add(chunk.type() == ChunkType.PLTE.code() ? new RawChunk(ChunkType.PLTE.code(), palette) : chunk);
        }
        return joinChunks(chunks);
    }

    private static List<RawChunk> removeChunks(List<RawChunk> chunks, int type) {
        List<RawChunk> result = new ArrayList<>(chunks);
        result.removeIf(c -> c.type() == type);
        return result;
    }

    private static byte[] deflate(byte[] data) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (DeflaterOutputStream deflater = new DeflaterOutputStream(out, new Deflater())) {
            deflater.write(data);
        }
        return out.toByteArray();
    }
}
