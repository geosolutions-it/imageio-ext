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

import static it.geosolutions.imageio.plugins.png.PNGReaderTest.assertSameAsImageIO;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.JDK;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.LIBDEFLATE;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.readRows;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.useLibdeflate;
import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import javax.imageio.IIOException;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameters;

/** Reads the crash files of libpng 1.6.59: each is refused with an IIOException or decodes, as with ImageIO. */
@RunWith(Parameterized.class)
public class PNGCrashFilesTest {

    private static final File CRASH_FILES = new File("src/test/resources/libpng/crash");

    /** Ancillary chunks declaring 1 GiB of data in a 57 byte file. */
    private static final List<String> HUGE_CHUNKS = List.of(
            "bKGD", "cHRM", "eXIf", "gAMA", "hIST", "iCCP", "iTXt", "pCAL", "pHYs", "sCAL", "sPLT", "sRGB", "sTER",
            "tEXt", "tIME", "zTXt");

    private final String path;

    public PNGCrashFilesTest(String path) {
        this.path = path;
    }

    @Parameters(name = "{0}")
    public static Collection<Object[]> parameters() {
        return Arrays.asList(new Object[][] {{LIBDEFLATE}, {JDK}});
    }

    @Test
    public void testHugeChunk() throws Exception {
        for (String type : HUGE_CHUNKS) {
            assertRefused("huge_" + type + "_chunk.png", "Truncated PNG stream, skipped=1073741823");
        }
        assertRefused("huge_juNk_safe_to_copy.png", "Truncated PNG stream, skipped=1073741823");
        assertRefused("huge_juNK_unsafe_to_copy.png", "Truncated PNG stream, skipped=1073741823");
    }

    /** The iCCP chunk declares more bytes than the file holds. */
    @Test
    public void testTruncatedProfile() throws Exception {
        assertRefused("bad_iCCP.png", "Truncated PNG stream");
    }

    @Test
    public void testWrongAdler32() throws Exception {
        assertRefused("badadler.png", "Cannot inflate PNG image data");
    }

    /** A wrong CRC is not checked, as in ImageIO. */
    @Test
    public void testWrongCrc() throws Exception {
        assertDecoded("badcrc.png", 1);
    }

    /** Every ancillary chunk type with no data, before and after PLTE and IDAT. */
    @Test
    public void testEmptyAncillaryChunks() throws Exception {
        assertDecoded("empty_ancillary_chunks.png", 1);
    }

    /** An IDAT chunk longer than the file is accepted once the image is complete. */
    @Test
    public void testHugeImageData() throws Exception {
        assertDecoded("huge_IDAT.png", 2);
    }

    /** PNGReader gives the image ImageIO gives, or fails when ImageIO fails. */
    @Test
    public void testSameAsImageIO() throws Exception {
        File[] files = CRASH_FILES.listFiles((dir, name) -> name.endsWith(".png"));
        assertEquals(23, files.length);
        for (File file : files) {
            assertSameAsImageIO(Files.readAllBytes(file.toPath()), useLibdeflate(path));
        }
    }

    private void assertRefused(String name, String message) throws IOException {
        byte[] png = read(name);
        boolean libdeflate = useLibdeflate(path);
        IIOException e = assertThrows(name, IIOException.class, () -> readRows(png, libdeflate));
        assertThat(name, e.getMessage(), containsString(message));
    }

    /** Checks the file decodes into a square image of size x size pixels. */
    private void assertDecoded(String name, int size) throws IOException {
        byte[] png = read(name);
        try (PNGRowReader reader = new PNGRowReader(new ByteArrayInputStream(png), useLibdeflate(path))) {
            assertEquals(size, reader.getWidth());
            assertEquals(size, reader.getHeight());
        }
        assertEquals(size, readRows(png, useLibdeflate(path)).size());
    }

    private static byte[] read(String name) throws IOException {
        return Files.readAllBytes(new File(CRASH_FILES, name).toPath());
    }
}
