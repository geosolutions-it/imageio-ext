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

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assume.assumeTrue;

import ar.com.hjg.pngj.IImageLine;
import ar.com.hjg.pngj.IImageLineSet;
import ar.com.hjg.pngj.IImageLineSetFactory;
import ar.com.hjg.pngj.ImageInfo;
import ar.com.hjg.pngj.ImageLineSetDefault;
import ar.com.hjg.pngj.PngReader;
import ar.com.hjg.pngj.PngReaderByte;
import it.geosolutions.imageio.plugins.png.scanline.ScanlineProvider;
import it.geosolutions.imageio.plugins.png.scanline.ScanlineProviderFactory;
import java.awt.image.RenderedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.zip.CRC32;

/** Shared helpers for the writer and row reader tests. */
final class PNGTestSupport {

    static final String LIBDEFLATE = "libdeflate";

    static final String JDK = "jdk";

    private PNGTestSupport() {}

    /** Returns whether the named inflate or deflate path uses libdeflate, skipping the test when it is missing. */
    static boolean useLibdeflate(String path) {
        if (LIBDEFLATE.equals(path)) {
            assumeTrue("libdeflate native library is not available", Libdeflate.AVAILABLE);
            return true;
        }
        return false;
    }

    /** Returns every row PNGRowReader reads from a PNG file. */
    static List<byte[]> readRows(byte[] png, boolean libdeflate) throws IOException {
        try (PNGRowReader reader = new PNGRowReader(new ByteArrayInputStream(png), libdeflate)) {
            List<byte[]> rows = new ArrayList<>();
            for (int y = 0; y < reader.getHeight(); y++) {
                byte[] row = new byte[reader.getBytesPerRow()];
                reader.readRow(row, 0);
                rows.add(row);
            }
            return rows;
        }
    }

    /** Checks that the rows have the same count and bytes as the expected ones. */
    static void assertRowsEqual(List<byte[]> expected, List<byte[]> rows) {
        assertEquals(expected.size(), rows.size());
        for (int y = 0; y < rows.size(); y++) {
            assertArrayEquals("row " + y, expected.get(y), rows.get(y));
        }
    }

    /** A PNG chunk: type and payload. */
    record RawChunk(int type, byte[] data) {}

    /** Splits a PNG file into its chunks, after the signature. */
    static List<RawChunk> splitChunks(byte[] png) {
        ByteBuffer buffer = ByteBuffer.wrap(png, ChunkInput.SIGNATURE.length, png.length - ChunkInput.SIGNATURE.length);
        List<RawChunk> chunks = new ArrayList<>();
        while (buffer.hasRemaining()) {
            byte[] data = new byte[buffer.getInt()];
            int type = buffer.getInt();
            buffer.get(data);
            buffer.getInt();
            chunks.add(new RawChunk(type, data));
        }
        return chunks;
    }

    /** Writes the signature and the chunks, with valid CRCs. */
    static byte[] joinChunks(List<RawChunk> chunks) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        out.writeBytes(ChunkInput.SIGNATURE);
        for (RawChunk chunk : chunks) {
            ByteBuffer header =
                    ByteBuffer.allocate(8).putInt(chunk.data().length).putInt(chunk.type());
            CRC32 crc = new CRC32();
            crc.update(header.array(), 4, 4);
            crc.update(chunk.data());
            out.writeBytes(header.array());
            out.writeBytes(chunk.data());
            out.writeBytes(ByteBuffer.allocate(4).putInt((int) crc.getValue()).array());
        }
        return out.toByteArray();
    }

    /** Returns the payload of all IDAT chunks, concatenated: the zlib stream. */
    static byte[] readZlibStream(List<RawChunk> chunks) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        chunks.stream().filter(c -> c.type() == ChunkType.IDAT.code()).forEach(c -> out.writeBytes(c.data()));
        return out.toByteArray();
    }

    /** Returns the chunks with the IDAT chunks replaced by the given ones, placed where the first IDAT was. */
    static List<RawChunk> replaceIdat(List<RawChunk> chunks, List<RawChunk> idats) {
        List<RawChunk> result = new ArrayList<>();
        for (RawChunk chunk : chunks) {
            if (chunk.type() != ChunkType.IDAT.code()) {
                result.add(chunk);
            } else if (result.stream().noneMatch(c -> c.type() == ChunkType.IDAT.code()) && !idats.isEmpty()) {
                result.addAll(idats);
            }
        }
        return result;
    }

    /** Returns the chunks with the IDAT chunks replaced by a single one with the given data. */
    static List<RawChunk> replaceIdat(List<RawChunk> chunks, byte[] idat) {
        return replaceIdat(chunks, List.of(new RawChunk(ChunkType.IDAT.code(), idat)));
    }

    /** Returns the filter type byte of every row, as PNGJ reads it. */
    static Set<Integer> readFilterTypes(byte[] png) {
        PngReaderByte reader = new PngReaderByte(new ByteArrayInputStream(png));
        try {
            Set<Integer> filters = new TreeSet<>();
            while (reader.hasMoreRows()) {
                filters.add(reader.readRowByte().getFilterType().val);
            }
            return filters;
        } finally {
            reader.close();
        }
    }

    /** Tells whether PNGReader decodes the file with PNGRowReader; a file the row reader refuses goes to ImageIO. */
    static boolean isFastPath(byte[] png) {
        try (PNGRowReader reader = new PNGRowReader(new ByteArrayInputStream(png), false)) {
            return PNGReader.getFastType(reader) != null;
        } catch (IOException e) {
            return false;
        }
    }

    /** Returns the unfiltered rows PNGJ decodes from a PNG file, without the filter byte. */
    static List<byte[]> readRowsWithPNGJ(byte[] png) {
        PngReader reader = new PngReader(new ByteArrayInputStream(png));
        try {
            IImageLineSetFactory<RawLine> rawLines = PNGTestSupport::createRawLineSet;
            reader.setLineSetFactory(rawLines);
            List<byte[]> rows = new ArrayList<>();
            while (reader.hasMoreRows()) {
                rows.add(((RawLine) reader.readRow()).bytes);
            }
            return rows;
        } finally {
            reader.close();
        }
    }

    private static IImageLineSet<RawLine> createRawLineSet(
            ImageInfo info, boolean singleCursor, int lines, int offset, int step) {
        return new ImageLineSetDefault<>(info, singleCursor, lines, offset, step) {
            @Override
            protected RawLine createImageLine() {
                return new RawLine();
            }
        };
    }

    /** Returns the rows the scanline provider extracts from the image, each rowBytes long. */
    static List<byte[]> readScanlines(RenderedImage image, int rowBytes) {
        ScanlineProvider scanlines = ScanlineProviderFactory.getProvider(image);
        List<byte[]> rows = new ArrayList<>();
        for (int y = 0; y < image.getHeight(); y++) {
            byte[] row = new byte[rowBytes];
            scanlines.next(row, 0, rowBytes);
            rows.add(row);
        }
        return rows;
    }

    /** A PNGJ line that keeps a copy of the unfiltered row bytes. */
    private static final class RawLine implements IImageLine {

        byte[] bytes;

        @Override
        public void readFromPngRaw(byte[] raw, int length, int offset, int step) {
            // raw[0] is the filter type byte
            bytes = Arrays.copyOfRange(raw, 1, length);
        }

        @Override
        public void endReadFromPngRaw() {}

        @Override
        public void writeToPngRaw(byte[] raw) {
            throw new UnsupportedOperationException();
        }
    }
}
