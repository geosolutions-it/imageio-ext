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

import java.io.EOFException;
import java.io.IOException;
import java.util.zip.Inflater;
import java.util.zip.InflaterInputStream;
import java.util.zip.ZipException;
import javax.imageio.IIOException;

/**
 * The rows of an image of any size, inflated a few at a time with java.util.zip. The memory it needs depends on the row
 * length, not on the image height. The rows before the end of a truncated file can still be read. Always close it: it
 * uses native memory.
 */
final class StreamingRows implements RowSource {

    /**
     * Rows are inflated in batches of about this size, or one at a time when they're longer. Inflating one 768 px RGBA
     * row per call takes about 15% longer, because zlib decodes the last bytes of each call in a slower loop.
     */
    static final int BATCH_BYTES = 64 * 1024;

    /** Compressed bytes read per call. The default of 512 would end most batches early. */
    private static final int INPUT_BYTES = 8 * 1024;

    private final RowUnfilter unfilter;

    private final int height;

    private final int rowsPerBatch;

    private final Inflater inflater = new Inflater();

    private final InflaterInputStream rowStream;

    /** The rows being read. A single row over BATCH_BYTES grows it with the bytes actually inflated. */
    private byte[] batch;

    /** The array for the next batch. It holds the previous one, whose last row is the row above the next. */
    private byte[] spareBatch;

    /** Bytes of the rows in the batch, once it's full. */
    private int batchLength;

    /** Bytes of the batch inflated so far. */
    private int inflated;

    /** Where the next row starts in the batch. */
    private int rowStart;

    StreamingRows(IdatStream idat, RowUnfilter unfilter, int height) {
        this.unfilter = unfilter;
        this.height = height;
        int filteredLength = unfilter.filteredLength();
        rowsPerBatch = Math.min(height, Math.max(1, BATCH_BYTES / filteredLength));
        int initialLength = Math.min(rowsPerBatch * filteredLength, BATCH_BYTES);
        batch = new byte[initialLength];
        spareBatch = new byte[initialLength];
        rowStream = new InflaterInputStream(idat, inflater, INPUT_BYTES);
    }

    @Override
    public void next(byte[] row, int offset, int rowIndex) throws IOException {
        if (rowStart == batchLength) {
            startBatch(rowIndex);
        }
        inflateRow(rowIndex);
        unfilter.next(batch, rowStart, rowIndex, row, offset);
        rowStart += unfilter.filteredLength();
    }

    private void startBatch(int rowIndex) {
        byte[] swap = spareBatch;
        spareBatch = batch;
        batch = swap;
        // stop at the last row, so finish can check that no data follows it
        batchLength = Math.min(rowsPerBatch, height - rowIndex) * unfilter.filteredLength();
        inflated = 0;
        rowStart = 0;
    }

    /** Inflates until the batch holds the whole next row, and as much of the other rows as comes with it. */
    private void inflateRow(int rowIndex) throws IOException {
        int rowEnd = rowStart + unfilter.filteredLength();
        try {
            while (inflated < rowEnd) {
                if (inflated == batch.length) {
                    batch = ChunkInput.grow(batch, inflated, batchLength);
                }
                int read = rowStream.read(batch, inflated, Math.min(batch.length, batchLength) - inflated);
                if (read < 0) {
                    throw new IIOException("PNG image data is shorter than expected, it ends inside a row, row="
                            + rowIndex + ", expected=" + unfilter.filteredLength() + ", actual="
                            + (inflated - rowStart));
                }
                inflated += read;
            }
        } catch (ZipException | EOFException e) {
            throw new IIOException("Cannot inflate PNG image data, row=" + rowIndex, e);
        }
    }

    /** Requires the zlib stream to end after the last row, which also makes the Inflater check the Adler-32. */
    @Override
    public void finish(int height) throws IOException {
        int read;
        try {
            read = rowStream.read(new byte[1]);
        } catch (ZipException | EOFException e) {
            throw new IIOException("Cannot inflate PNG image data, after the last row, height=" + height, e);
        }
        if (read >= 0) {
            throw new IIOException("Cannot inflate PNG image data, more data follows the last row, height=" + height);
        }
    }

    @Override
    public void close() {
        inflater.end();
    }
}
