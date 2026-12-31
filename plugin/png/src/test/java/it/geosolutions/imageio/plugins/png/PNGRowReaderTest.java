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
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import ar.com.hjg.pngj.ImageInfo;
import ar.com.hjg.pngj.ImageLineByte;
import ar.com.hjg.pngj.PngWriter;
import it.geosolutions.imageio.plugins.png.PNGTestSupport.RawChunk;
import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import java.awt.image.WritableRaster;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import javax.imageio.ImageIO;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameters;

/** Reads files that must decode, on both inflate paths: IDAT sizes, palette transparency and text. */
@RunWith(Parameterized.class)
public class PNGRowReaderTest {

    private static final int WIDTH = 256;

    private static final int HEIGHT = 96;

    private final String path;

    public PNGRowReaderTest(String path) {
        this.path = path;
    }

    @Parameters(name = "{0}")
    public static Collection<Object[]> parameters() {
        return Arrays.asList(new Object[][] {{LIBDEFLATE}, {JDK}});
    }

    /** Reading one row more than the image has fails, and the message gives the height. */
    @Test
    public void testReadPastLastRow() throws Exception {
        byte[] png = writeCyclicFilters(photoLikeImage());

        try (PNGRowReader reader = new PNGRowReader(new ByteArrayInputStream(png), useLibdeflate(path))) {
            byte[] row = new byte[reader.getBytesPerRow()];
            for (int y = 0; y < HEIGHT; y++) {
                reader.readRow(row, 0);
            }
            IllegalStateException e = assertThrows(IllegalStateException.class, () -> reader.readRow(row, 0));
            assertThat(e.getMessage(), containsString("height=" + HEIGHT));
        }
    }

    @Test
    public void testPaletteTransparency() throws Exception {
        byte[] red = {0, (byte) 255, 0, 0};
        byte[] green = {0, 0, (byte) 255, 0};
        byte[] blue = {0, 0, 0, (byte) 255};
        byte[] alpha = {0, (byte) 255, (byte) 128, 64};
        IndexColorModel colorModel = new IndexColorModel(8, 4, red, green, blue, alpha);
        BufferedImage image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_BYTE_INDEXED, colorModel);
        WritableRaster raster = image.getRaster();
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                raster.setSample(x, y, 0, (x + y) % 4);
            }
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        ImageIO.write(image, "png", out);
        byte[] png = out.toByteArray();

        try (PNGRowReader reader = new PNGRowReader(new ByteArrayInputStream(png), useLibdeflate(path))) {
            assertEquals(ColorType.PALETTE, reader.getColorType());
            // ImageIO moves the opaque entry last and drops its alpha from tRNS
            assertEquals(12, reader.getPalette().length);
            assertArrayEquals(readChunk(png, ChunkType.PLTE.code()), reader.getPalette());
            assertArrayEquals(new byte[] {0, (byte) 128, 64}, reader.getTransparency());
        }
        assertRowsEqual(readRowsWithPNGJ(png), readRows(png, useLibdeflate(path)));
    }

    @Test
    public void testOneByteIdats() throws Exception {
        byte[] png = writeCyclicFilters(photoLikeImage());
        List<RawChunk> chunks = splitChunks(png);
        byte[] zlib = readZlibStream(chunks);
        List<RawChunk> idats = new ArrayList<>();
        for (byte b : zlib) {
            idats.add(new RawChunk(ChunkType.IDAT.code(), new byte[] {b}));
        }

        byte[] rechunked = joinChunks(replaceIdat(chunks, idats));

        assertRowsEqual(readRowsWithPNGJ(png), readRows(rechunked, useLibdeflate(path)));
    }

    @Test
    public void testEmptyIdats() throws Exception {
        byte[] png = writeCyclicFilters(photoLikeImage());
        List<RawChunk> chunks = splitChunks(png);
        byte[] zlib = readZlibStream(chunks);
        List<RawChunk> idats = new ArrayList<>();
        for (int i = 0; i < zlib.length; i += 1000) {
            idats.add(new RawChunk(ChunkType.IDAT.code(), new byte[0]));
            idats.add(
                    new RawChunk(ChunkType.IDAT.code(), Arrays.copyOfRange(zlib, i, Math.min(zlib.length, i + 1000))));
        }
        idats.add(new RawChunk(ChunkType.IDAT.code(), new byte[0]));

        byte[] rechunked = joinChunks(replaceIdat(chunks, idats));

        assertRowsEqual(readRowsWithPNGJ(png), readRows(rechunked, useLibdeflate(path)));
    }

    private static byte[] readChunk(byte[] png, int type) {
        return splitChunks(png).stream()
                .filter(c -> c.type() == type)
                .findFirst()
                .orElseThrow()
                .data();
    }

    /** Writes the RGBA image with PNGJ, cycling through the five row filters. */
    private static byte[] writeCyclicFilters(BufferedImage image) {
        ImageInfo info = new ImageInfo(WIDTH, HEIGHT, 8, true);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        PngWriter writer = new PngWriter(out, info);
        try {
            writer.setFilterType(ar.com.hjg.pngj.FilterType.FILTER_CYCLIC);
            for (int y = 0; y < HEIGHT; y++) {
                ImageLineByte line = new ImageLineByte(info);
                byte[] samples = line.getScanline();
                for (int x = 0; x < WIDTH; x++) {
                    int argb = image.getRGB(x, y);
                    samples[x * 4] = (byte) (argb >> 16);
                    samples[x * 4 + 1] = (byte) (argb >> 8);
                    samples[x * 4 + 2] = (byte) argb;
                    samples[x * 4 + 3] = (byte) (argb >>> 24);
                }
                writer.writeRow(line);
            }
            writer.end();
        } finally {
            writer.close();
        }
        return out.toByteArray();
    }

    /** Builds bands of rows with smooth gradients plus noise, vertical stripes, horizontal stripes and plain noise. */
    private static BufferedImage photoLikeImage() {
        BufferedImage image = new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_4BYTE_ABGR);
        Random random = new Random(42);
        for (int y = 0; y < HEIGHT; y++) {
            int band = y / 16;
            for (int x = 0; x < WIDTH; x++) {
                int value;
                switch (band) {
                    case 0:
                        value = random.nextInt(256);
                        break;
                    case 1:
                        value = x * 7;
                        break;
                    case 2:
                        value = y * 11;
                        break;
                    case 3:
                        value = (x + y) * 3 + random.nextInt(4);
                        break;
                    case 4:
                        value = (x * y) / 8 + random.nextInt(8);
                        break;
                    default:
                        value = x * 2 + y * 2 + random.nextInt(16);
                }
                int alpha = 128 + (value & 0x7F);
                image.setRGB(
                        x, y, alpha << 24 | (value & 0xFF) << 16 | ((value * 3) & 0xFF) << 8 | ((value * 5) & 0xFF));
            }
        }
        return image;
    }

    @Test
    public void testTextRoundTrip() throws Exception {
        Map<String, String> text = new LinkedHashMap<>();
        text.put("Title", "Map tile");
        text.put("Comment", "Z\u00fcrich");
        text.put("Empty", "");
        try (PNGRowReader reader = new PNGRowReader(new ByteArrayInputStream(pngWithText(text)), useLibdeflate(path))) {
            assertEquals(
                    new ArrayList<>(text.entrySet()),
                    new ArrayList<>(reader.getText().entrySet()));
        }
    }

    /** A tEXt chunk without a NUL after a key of 1 to 79 bytes is ignored, and the rows still read. */
    @Test
    public void testInvalidTextIgnored() throws Exception {
        byte[] png = pngWithText(Map.of("Title", "Map tile"));
        List<RawChunk> chunks = new ArrayList<>(splitChunks(png));
        chunks.add(1, new RawChunk(ChunkType.TEXT.code(), "no separator".getBytes(StandardCharsets.ISO_8859_1)));
        chunks.add(1, new RawChunk(ChunkType.TEXT.code(), "\0empty key".getBytes(StandardCharsets.ISO_8859_1)));
        byte[] modified = joinChunks(chunks);
        try (PNGRowReader reader = new PNGRowReader(new ByteArrayInputStream(modified), useLibdeflate(path))) {
            assertEquals(Map.of("Title", "Map tile"), reader.getText());
        }
        assertRowsEqual(readRowsWithPNGJ(png), readRows(modified, useLibdeflate(path)));
    }

    @Test
    public void testLongTextNotRead() throws Exception {
        byte[] data = new byte[TextChunk.MAX_READ_BYTES + 1];
        Arrays.fill(data, (byte) 'a');
        data[3] = 0;
        List<RawChunk> chunks = new ArrayList<>(splitChunks(pngWithText(Map.of())));
        chunks.add(1, new RawChunk(ChunkType.TEXT.code(), data));
        try (PNGRowReader reader =
                new PNGRowReader(new ByteArrayInputStream(joinChunks(chunks)), useLibdeflate(path))) {
            assertEquals(Map.of(), reader.getText());
        }
    }

    /** 20 tEXt chunks of 60000 bytes: the first 17 fit in 1 MiB, the others are left out. */
    @Test
    public void testTextTotalCapped() throws Exception {
        List<RawChunk> chunks = new ArrayList<>(splitChunks(pngWithText(Map.of())));
        List<String> expected = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            String key = String.format("k%02d", i);
            byte[] data = new byte[60_000];
            Arrays.fill(data, (byte) 'a');
            System.arraycopy(key.getBytes(StandardCharsets.ISO_8859_1), 0, data, 0, 3);
            data[3] = 0;
            chunks.add(1 + i, new RawChunk(ChunkType.TEXT.code(), data));
            if (i < 17) {
                expected.add(key);
            }
        }
        try (PNGRowReader reader =
                new PNGRowReader(new ByteArrayInputStream(joinChunks(chunks)), useLibdeflate(path))) {
            assertEquals(expected, new ArrayList<>(reader.getText().keySet()));
        }
    }

    private static byte[] pngWithText(Map<String, String> text) throws Exception {
        BufferedImage image = new BufferedImage(8, 4, BufferedImage.TYPE_4BYTE_ABGR);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new PNGWriter().writePNG(image, out, 0.75f, FilterType.FILTER_NONE, text);
        return out.toByteArray();
    }
}
