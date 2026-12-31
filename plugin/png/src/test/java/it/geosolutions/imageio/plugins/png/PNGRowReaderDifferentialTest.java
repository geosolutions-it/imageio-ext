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
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.readRows;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.readRowsWithPNGJ;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.useLibdeflate;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

import ar.com.hjg.pngj.ImageInfo;
import ar.com.hjg.pngj.PngReader;
import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import java.awt.image.Raster;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameters;

/**
 * Decodes each test file with PNGRowReader, PNGJ and ImageIO: the rows must equal PNGJ's raw rows, the samples must
 * equal ImageIO's, and a file one decoder refuses must be refused by all three. {@link PNGDifferentialReport} runs the
 * same comparison on files outside this module.
 */
@RunWith(Parameterized.class)
public class PNGRowReaderDifferentialTest {

    /** How the three decoders compare on one file. Any other combination fails the test. */
    enum Outcome {
        /** All three decode the file, to the same rows and samples. */
        EQUAL,
        /** All three accept the file, but PNGRowReader reads only the header, so no rows are compared. */
        INTERLACED,
        /** All three refuse the file, as they should for a corrupt one. */
        ALL_FAILED,
        /** Only a chunk CRC is wrong: PNGJ refuses the file, the other two decode it to the same samples. */
        CRC_IGNORED
    }

    static final List<File> SOURCES = List.of(
            new File("src/test/resources/pngsuite"),
            new File("src/test/resources/pngj/test"),
            new File("src/test/resources/libpng/testpngs"),
            new File("src/test/resources/libpng/testpngs/badpal"));

    private final String path;

    private final File file;

    public PNGRowReaderDifferentialTest(String path, String name, File file) {
        this.path = path;
        this.file = file;
    }

    @Parameters(name = "{0} {1}")
    public static Collection<Object[]> parameters() {
        List<Object[]> result = new ArrayList<>();
        for (String path : new String[] {LIBDEFLATE, JDK}) {
            for (File source : SOURCES) {
                File[] files = source.listFiles((dir, name) -> name.endsWith(".png"));
                Arrays.sort(files);
                for (File file : files) {
                    result.add(new Object[] {path, source.getName() + "/" + file.getName(), file});
                }
            }
        }
        return result;
    }

    /**
     * The PngSuite files named x* and the PNGJ files named bad_* are corrupt: all three decoders refuse them, unless
     * only a CRC is wrong. Every other file must decode.
     */
    @Test
    public void testSameAsPNGJAndImageIO() throws Exception {
        Outcome outcome = compare(Files.readAllBytes(file.toPath()), useLibdeflate(path));
        boolean corrupt = file.getName().startsWith("x") || file.getName().startsWith("bad_");
        if (corrupt && outcome != Outcome.CRC_IGNORED) {
            assertEquals(Outcome.ALL_FAILED, outcome);
        } else {
            assertNotEquals(Outcome.ALL_FAILED, outcome);
        }
    }

    /** Compares the three decoders on one file, failing with the decoders that differ. */
    static Outcome compare(byte[] png, boolean libdeflate) throws Exception {
        BufferedImage image;
        try {
            image = ImageIO.read(new ByteArrayInputStream(png));
        } catch (Exception e) {
            image = null;
        }
        List<byte[]> pngjRows;
        try {
            pngjRows = readRowsWithPNGJ(png);
        } catch (RuntimeException e) {
            pngjRows = null;
        }
        PNGRowReader header;
        List<byte[]> rows;
        try (PNGRowReader reader = new PNGRowReader(new ByteArrayInputStream(png), libdeflate)) {
            header = reader;
            rows = reader.isInterlaced() ? null : readRows(png, libdeflate);
        } catch (Exception e) {
            header = null;
            rows = null;
        }
        if (header == null && pngjRows == null && image == null) {
            return Outcome.ALL_FAILED;
        }
        if (header != null && rows != null && image != null && pngjRows == null && hasBadCrc(png)) {
            assertSamplesEqual(header, rows, image.getRaster());
            return Outcome.CRC_IGNORED;
        }
        if (header == null || pngjRows == null || image == null) {
            fail("decoders disagree, failed: " + (header == null ? "PNGRowReader " : "")
                    + (pngjRows == null ? "PNGJ " : "") + (image == null ? "ImageIO" : ""));
        }
        if (header.isInterlaced()) {
            return Outcome.INTERLACED;
        }
        if (rows == null) {
            fail("decoders disagree, failed: PNGRowReader rows");
        }

        ImageInfo info = readInfoWithPNGJ(png);
        assertEquals(info.cols, header.getWidth());
        assertEquals(info.rows, header.getHeight());
        assertEquals(info.bitDepth, header.getBitDepth());
        assertEquals(info.channels, header.getChannels());
        assertEquals(info.bytesPerRow, header.getBytesPerRow());
        assertEquals(info.indexed, header.getColorType() == ColorType.PALETTE);
        assertEquals("rows", pngjRows.size(), rows.size());
        for (int y = 0; y < rows.size(); y++) {
            assertArrayEquals("PNGJ row " + y, pngjRows.get(y), rows.get(y));
        }
        assertSamplesEqual(header, rows, image.getRaster());
        if (header.getPalette() != null && image.getColorModel() instanceof IndexColorModel) {
            assertPaletteEqual(header.getPalette(), (IndexColorModel) image.getColorModel());
        }
        return Outcome.EQUAL;
    }

    private static ImageInfo readInfoWithPNGJ(byte[] png) {
        PngReader reader = new PngReader(new ByteArrayInputStream(png));
        try {
            return reader.imgInfo;
        } finally {
            reader.close();
        }
    }

    /** Unpacks each row into samples and compares them with the first bands of the ImageIO raster. */
    private static void assertSamplesEqual(PNGRowReader header, List<byte[]> rows, Raster raster) {
        int bitDepth = header.getBitDepth();
        int channels = header.getChannels();
        assertTrue("ImageIO bands", raster.getNumBands() >= channels);
        for (int y = 0; y < rows.size(); y++) {
            byte[] row = rows.get(y);
            for (int x = 0; x < header.getWidth(); x++) {
                for (int c = 0; c < channels; c++) {
                    int i = x * channels + c;
                    int sample;
                    if (bitDepth == 16) {
                        sample = (row[i * 2] & 0xFF) << 8 | row[i * 2 + 1] & 0xFF;
                    } else if (bitDepth == 8) {
                        sample = row[i] & 0xFF;
                    } else {
                        int bit = i * bitDepth;
                        sample = (row[bit / 8] & 0xFF) >> (8 - bitDepth - bit % 8) & (1 << bitDepth) - 1;
                    }
                    assertEquals(
                            "sample " + x + "," + y + " band " + c, raster.getSample(x, y, c), scale(header, sample));
                }
            }
        }
    }

    /** ImageIO expands gray samples below 8 bits to 8 bits when the image has a tRNS chunk. */
    private static int scale(PNGRowReader header, int sample) {
        int bitDepth = header.getBitDepth();
        boolean expanded = header.getColorType() == ColorType.GRAY && bitDepth < 8 && header.getTransparency() != null;
        return expanded ? sample * 255 / ((1 << bitDepth) - 1) : sample;
    }

    /** Tells whether a chunk CRC does not match, see the PNG specification section 5.3. */
    private static boolean hasBadCrc(byte[] png) {
        ByteBuffer buffer = ByteBuffer.wrap(png, ChunkInput.SIGNATURE.length, png.length - ChunkInput.SIGNATURE.length);
        while (buffer.remaining() >= 12) {
            int length = buffer.getInt();
            if (length < 0 || length > buffer.remaining() - 8) {
                return false;
            }
            CRC32 crc = new CRC32();
            crc.update(png, buffer.position(), length + 4);
            buffer.position(buffer.position() + length + 4);
            if ((int) crc.getValue() != buffer.getInt()) {
                return true;
            }
        }
        return false;
    }

    private static void assertPaletteEqual(byte[] palette, IndexColorModel colorModel) {
        int entries = Math.min(palette.length / 3, colorModel.getMapSize());
        for (int i = 0; i < entries; i++) {
            int rgb = (palette[i * 3] & 0xFF) << 16 | (palette[i * 3 + 1] & 0xFF) << 8 | palette[i * 3 + 2] & 0xFF;
            assertEquals("palette entry " + i, rgb, colorModel.getRGB(i) & 0xFFFFFF);
        }
    }
}
