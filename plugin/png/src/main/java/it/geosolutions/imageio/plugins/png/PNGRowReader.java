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

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import javax.imageio.IIOException;

/**
 * Reads the rows of a PNG stream as raw unfiltered scanlines, without building an image. For an interlaced image it
 * reads the header but not the rows, see {@link #isInterlaced()}.
 *
 * <p>Use it instead of {@link PNGReader} when no image is needed: to read only the header, for example to get the size,
 * or to get the raw rows in the caller's own array. PNGReader reads more files, because it falls back to ImageIO.
 *
 * <p>Chunks other than the image data:
 *
 * <ul>
 *   <li>An unknown critical chunk before the first IDAT is refused. Critical means that its type starts with an upper
 *       case letter.
 *   <li>Unknown ancillary chunks are skipped, without reading their data.
 *   <li>tEXt chunks are read, see {@link #getText()}.
 * </ul>
 *
 * <p>Chunk CRCs aren't checked. The image data is accepted only when its zlib stream ends exactly after the last row
 * and its Adler-32 checksum matches. It's fine for the stream to end right after the last IDAT payload, without CRC or
 * IEND.
 *
 * <p>The header sizes come from the file, so check {@link #getWidth()} and {@link #getHeight()} against a limit before
 * reading rows.
 *
 * <p>Closing the reader closes the stream. When the constructor throws, the caller still owns the stream and closes it.
 * After an exception or {@link #close()} the reader can't be used any more. It isn't thread safe: use one reader per
 * stream. Don't close it while another thread is in {@link #readRow}: that can corrupt other images read or written at
 * the same time.
 */
public final class PNGRowReader implements Closeable {

    /** Slack added to the IDAT size limit, covering the zlib header and tiny images. */
    private static final int IDAT_SLACK = 64 * 1024;

    private final ChunkInput in;

    private final boolean libdeflateAvailable;

    private final HeaderChunk header;

    /** Copies of header values read for every row: height, interlaced and bytesPerRow. */
    private final int height;

    private final boolean interlaced;

    private final int bytesPerRow;

    private PaletteChunk palette;

    private TransparencyChunk transparency;

    /** The most tEXt bytes kept in all, so many text chunks cannot make the reader hold a large amount of text. */
    static final int MAX_TEXT_BYTES = 1024 * 1024;

    private final Map<String, String> text = new LinkedHashMap<>();

    private int textBytes;

    private boolean emptyChunk;

    private final IdatStream idat;

    private int nextRow;

    /** Null until the first row is read. */
    private RowSource rows;

    private boolean closed;

    private boolean failed;

    /** Reads the PNG signature and the chunks up to the first IDAT. */
    public PNGRowReader(InputStream in) throws IOException {
        this(in, Libdeflate.AVAILABLE);
    }

    PNGRowReader(InputStream stream, boolean libdeflateAvailable) throws IOException {
        this.in = new ChunkInput(stream);
        this.libdeflateAvailable = libdeflateAvailable;

        in.readSignature();
        header = HeaderChunk.read(in);
        in.skipCrc();
        height = header.height();
        interlaced = header.interlaced();
        bytesPerRow = (int) header.rowBytes();
        idat = readChunksBeforeIdat();
    }

    /**
     * Reads the chunks between IHDR and the first IDAT, keeping PLTE, tRNS and tEXt and applying the order rules of the
     * PNG specification section 5.6, and returns the image data starting at that IDAT.
     */
    private IdatStream readChunksBeforeIdat() throws IOException {
        while (true) {
            Chunk chunk = Chunk.read(in);
            if (chunk.type().equals(ChunkType.IDAT)) {
                if (header.colorType() == ColorType.PALETTE) {
                    PaletteChunk.checkPaletteImage(palette, transparency);
                }
                return new IdatStream(in, chunk.length());
            }
            if (chunk.type().equals(ChunkType.IEND)) {
                throw new IIOException("PNG stream has IEND before any IDAT chunk");
            }
            if (chunk.type().equals(ChunkType.IHDR)) {
                throw new IIOException("PNG IHDR chunk is repeated");
            }
            if (chunk instanceof PaletteChunk plte) {
                // at most one PLTE, before any tRNS, see the PNG specification section 5.6
                if (palette != null || transparency != null) {
                    throw new IIOException("PNG PLTE chunk is repeated or follows tRNS");
                }
                palette = plte;
            } else if (chunk instanceof TransparencyChunk trns) {
                transparency = trns;
            } else if (chunk instanceof TextChunk textChunk) {
                // an invalid tEXt is ancillary: it is ignored, see the PNG specification section 13.1
                if (textChunk.key() != null && textBytes + chunk.length() <= MAX_TEXT_BYTES) {
                    text.put(textChunk.key(), textChunk.value());
                    textBytes += chunk.length();
                }
                emptyChunk |= chunk.length() == 0;
            } else if (chunk.type().isCritical()) {
                // IHDR, PLTE, IDAT and IEND are handled above: another critical chunk may change how pixels decode
                throw new IIOException("Unknown critical PNG chunk, type=" + chunk.type());
            } else {
                // ancillary chunks this class does not use are skipped without reading their data
                emptyChunk |= chunk.length() == 0;
                in.skip(chunk.length());
            }
            in.skipCrc();
        }
    }

    /**
     * Returns the bytes of a PNG row of width pixels of bitsPerPixel bits each, without its filter byte: the row length
     * rule of the PNG specification section 7.2, for code that lays out rows to write or read.
     */
    public static long rowBytes(long width, int bitsPerPixel) {
        return (width * bitsPerPixel + 7) / 8;
    }

    public int getWidth() {
        return header.width();
    }

    public int getHeight() {
        return height;
    }

    public int getBitDepth() {
        return header.bitDepth();
    }

    /** Tells whether the image is interlaced: {@link #readRow} refuses its rows. */
    public boolean isInterlaced() {
        return interlaced;
    }

    public ColorType getColorType() {
        return header.colorType();
    }

    public int getChannels() {
        return header.colorType().channels();
    }

    /** Returns the length of a row as {@link #readRow} stores it, without the filter byte. */
    public int getBytesPerRow() {
        return bytesPerRow;
    }

    /**
     * Returns the PLTE chunk payload, RGB triples, or null when there is none. Pixel values can exceed the palette
     * size: the caller must check them.
     */
    public byte[] getPalette() {
        return palette == null ? null : palette.rgb();
    }

    /**
     * Returns the key and text of the valid tEXt chunks before the first IDAT, in file order; a repeated key keeps its
     * last text. tEXt chunks over 64 KiB, after the first IDAT, or past 1 MiB of text in all are left out.
     */
    public Map<String, String> getText() {
        return Collections.unmodifiableMap(text);
    }

    /** Tells whether a chunk other than PLTE and tRNS before the first IDAT has no data. */
    boolean hasEmptyAncillaryChunk() {
        return emptyChunk;
    }

    /** Returns the raw tRNS chunk payload, or null when there is none. */
    public byte[] getTransparency() {
        return transparency == null ? null : transparency.alphas();
    }

    /** Returns the PLTE chunk, or null when there is none. */
    PaletteChunk getPaletteChunk() {
        return palette;
    }

    /** Returns the tRNS chunk, or null when there is none. */
    TransparencyChunk getTransparencyChunk() {
        return transparency;
    }

    /**
     * Stores the next row at offset, {@link #getBytesPerRow()} bytes laid out as PNG stores the samples.
     *
     * @throws IIOException when the image is interlaced, or its data is damaged
     * @throws IndexOutOfBoundsException when the row doesn't fit in the array
     * @throws IllegalStateException when every row has been read, the reader is closed, or an earlier call failed
     */
    public void readRow(byte[] row, int offset) throws IOException {
        Objects.checkFromIndexSize(offset, bytesPerRow, row.length);
        if (interlaced) {
            throw new IIOException("Rows of an interlaced PNG image are not scanlines of the image");
        }
        if (closed) {
            throw new IllegalStateException("PNG reader is closed, nextRow=" + nextRow);
        }
        if (failed) {
            throw new IllegalStateException("PNG reader failed on an earlier call, nextRow=" + nextRow);
        }
        if (nextRow >= height) {
            throw new IllegalStateException("All rows were read, height=" + height);
        }
        // Stays true when anything below throws. Trying again after a failed start would read an array from ArrayCache
        // that still holds another image.
        failed = true;
        if (nextRow == 0) {
            rows = startRows();
        }
        rows.next(row, offset, nextRow);
        nextRow++;
        if (nextRow == height) {
            rows.finish(height);
        }
        failed = false;
    }

    /** Tells whether the rows come from one libdeflate call, for tests. */
    boolean isOneCall() {
        return rows instanceof OneCallRows;
    }

    private RowSource startRows() throws IOException {
        RowUnfilter unfilter = new RowUnfilter(bytesPerRow, header.bytesPerPixel());
        long filteredSize = header.filteredSize();
        // the most compressed bytes the filtered rows can need
        long maxIdatBytes = filteredSize + filteredSize / 1000 + IDAT_SLACK;
        // a first IDAT declaring more than the image can need streams, reading only what the zlib stream uses
        if (libdeflateAvailable && filteredSize <= Libdeflate.MAX_ONE_CALL_BYTES && idat.remaining() <= maxIdatBytes) {
            return new OneCallRows(idat, filteredSize, maxIdatBytes, unfilter);
        }
        return new StreamingRows(idat, unfilter, height);
    }

    @Override
    public void close() throws IOException {
        closed = true;
        try {
            in.close();
        } finally {
            if (rows != null) {
                rows.close();
            }
        }
    }
}
