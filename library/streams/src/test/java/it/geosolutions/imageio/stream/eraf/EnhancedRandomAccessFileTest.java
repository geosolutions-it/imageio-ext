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
package it.geosolutions.imageio.stream.eraf;

import static it.geosolutions.imageio.stream.eraf.EnhancedRandomAccessFile.CHUNKED_IO_KEY;
import static it.geosolutions.imageio.stream.eraf.EnhancedRandomAccessFile.DEFAULT_BUFFER_SIZE;
import static it.geosolutions.imageio.stream.eraf.EnhancedRandomAccessFile.MAX_IO_CHUNK;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;

import it.geosolutions.imageio.stream.input.FileImageInputStreamExtImpl;
import it.geosolutions.imageio.stream.output.FileImageOutputStreamExtImpl;
import java.io.File;
import java.io.IOException;
import java.io.RandomAccessFile;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Random;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class EnhancedRandomAccessFileTest {

    private static final int LARGE = 3 * 1024 * 1024;

    private static final int LARGE_BUFFER = 64 * 1024;

    @Rule
    public TemporaryFolder folder = new TemporaryFolder();

    @Before
    public void enableChunkedIO() {
        System.setProperty(CHUNKED_IO_KEY, "true");
    }

    @After
    public void clearChunkedIO() {
        System.clearProperty(CHUNKED_IO_KEY);
    }

    @Test
    public void testRead8191() throws IOException {
        checkDirectRead(8191, 8191);
    }

    @Test
    public void testRead8192() throws IOException {
        checkDirectRead(8192, 8192);
    }

    @Test
    public void testRead8193() throws IOException {
        checkDirectRead(8193, MAX_IO_CHUNK);
    }

    @Test
    public void testReadLarge() throws IOException {
        checkDirectRead(LARGE, MAX_IO_CHUNK);
    }

    /** Without the property, a large read reaches the file in one call. */
    @Test
    public void testChunkedIODefault() throws IOException {
        System.clearProperty(CHUNKED_IO_KEY);
        checkDirectRead(LARGE, LARGE);
    }

    @Test
    public void testReadFullyLarge() throws IOException {
        byte[] data = randomBytes(LARGE);
        RecordingFile file = new RecordingFile(write(data), "r");
        EnhancedRandomAccessFile eraf = open(file, DEFAULT_BUFFER_SIZE);
        byte[] read = new byte[LARGE];
        try {
            eraf.readFully(read);
        } finally {
            eraf.close();
        }

        assertArrayEquals(data, read);
        assertEquals(MAX_IO_CHUNK, file.largestRead);
    }

    /** A buffer larger than the chunk is filled in chunks too. */
    @Test
    public void testReadLargeBuffer() throws IOException {
        byte[] data = randomBytes(100_000);
        RecordingFile file = new RecordingFile(write(data), "r");
        EnhancedRandomAccessFile eraf = open(file, LARGE_BUFFER);
        byte[] read = new byte[data.length];
        try {
            eraf.readFully(read);
        } finally {
            eraf.close();
        }

        assertArrayEquals(data, read);
        assertEquals(MAX_IO_CHUNK, file.largestRead);
    }

    /** A read past the end of the file returns the bytes up to the end, then -1. */
    @Test
    public void testReadEndOfFile() throws IOException {
        byte[] data = randomBytes(20_000);
        EnhancedRandomAccessFile eraf = open(new RecordingFile(write(data), "r"), DEFAULT_BUFFER_SIZE);
        byte[] read = new byte[30_000];
        int count;
        int countAtEnd;
        try {
            count = eraf.read_(0, read, 0, read.length);
            countAtEnd = eraf.read_(data.length, read, 0, read.length);
        } finally {
            eraf.close();
        }

        assertEquals(data.length, count);
        assertArrayEquals(data, Arrays.copyOf(read, data.length));
        assertEquals(-1, countAtEnd);
    }

    /** In extend mode a read past the end of the file reports the full length. */
    @Test
    public void testReadExtendMode() throws IOException {
        byte[] data = randomBytes(20_000);
        EnhancedRandomAccessFile eraf = open(new RecordingFile(write(data), "r"), DEFAULT_BUFFER_SIZE);
        eraf.setExtendMode();
        byte[] read = new byte[30_000];
        int count;
        try {
            count = eraf.read_(0, read, 0, read.length);
        } finally {
            eraf.close();
        }

        assertEquals(read.length, count);
        assertArrayEquals(data, Arrays.copyOf(read, data.length));
    }

    @Test
    public void testWrite8191() throws IOException {
        checkDirectWrite(8191, 8191);
    }

    @Test
    public void testWrite8192() throws IOException {
        checkDirectWrite(8192, 8192);
    }

    @Test
    public void testWrite8193() throws IOException {
        checkDirectWrite(8193, MAX_IO_CHUNK);
    }

    @Test
    public void testWriteLarge() throws IOException {
        checkDirectWrite(LARGE, MAX_IO_CHUNK);
    }

    /** A large write from the middle of an array writes that slice. */
    @Test
    public void testWriteOffset() throws IOException {
        byte[] data = randomBytes(LARGE);
        int offset = 1000;
        File target = folder.newFile();
        RecordingFile file = new RecordingFile(target, "rw");
        EnhancedRandomAccessFile eraf = open(file, DEFAULT_BUFFER_SIZE);
        try {
            eraf.write(data, offset, LARGE - offset);
        } finally {
            eraf.close();
        }

        assertArrayEquals(Arrays.copyOfRange(data, offset, LARGE), Files.readAllBytes(target.toPath()));
        assertEquals(MAX_IO_CHUNK, file.largestWrite);
    }

    /** A buffer larger than the chunk is flushed in chunks. */
    @Test
    public void testFlushLargeBuffer() throws IOException {
        byte[] data = randomBytes(60_000);
        File target = folder.newFile();
        RecordingFile file = new RecordingFile(target, "rw");
        EnhancedRandomAccessFile eraf = open(file, LARGE_BUFFER);
        try {
            eraf.write(data);
            eraf.flush();
        } finally {
            eraf.close();
        }

        assertArrayEquals(data, Files.readAllBytes(target.toPath()));
        assertEquals(MAX_IO_CHUNK, file.largestWrite);
    }

    /** Closing with a modified buffer larger than the chunk writes it in chunks. */
    @Test
    public void testCloseLargeBuffer() throws IOException {
        byte[] data = randomBytes(60_000);
        File target = folder.newFile();
        RecordingFile file = new RecordingFile(target, "rw");
        EnhancedRandomAccessFile eraf = open(file, LARGE_BUFFER);
        try {
            eraf.write(data);
        } finally {
            eraf.close();
        }

        assertArrayEquals(data, Files.readAllBytes(target.toPath()));
        assertEquals(MAX_IO_CHUNK, file.largestWrite);
    }

    @Test
    public void testInputStreamLargeBuffer() throws Exception {
        byte[] data = randomBytes(LARGE);
        File source = write(data);
        byte[] read = new byte[LARGE];
        FileImageInputStreamExtImpl stream = new FileImageInputStreamExtImpl(source, LARGE_BUFFER);
        RecordingFile file = recordCalls(stream, source, "r");
        try {
            stream.readFully(read);
        } finally {
            stream.close();
        }

        assertArrayEquals(data, read);
        assertEquals(MAX_IO_CHUNK, file.largestRead);
    }

    @Test
    public void testOutputStreamLargeBuffer() throws Exception {
        byte[] data = randomBytes(LARGE);
        File target = folder.newFile();
        FileImageOutputStreamExtImpl stream = new FileImageOutputStreamExtImpl(target, LARGE_BUFFER);
        RecordingFile file = recordCalls(stream, target, "rw");
        try {
            stream.write(data);
        } finally {
            stream.close();
        }

        assertArrayEquals(data, Files.readAllBytes(target.toPath()));
        assertEquals(MAX_IO_CHUNK, file.largestWrite);
    }

    /**
     * Swaps the file under the private ERAF of {@code stream} for a recording one on {@code file}, opened in
     * {@code mode}, so the stream runs its own read and write paths over it.
     */
    private static RecordingFile recordCalls(Object stream, File file, String mode)
            throws IOException, ReflectiveOperationException {
        Field field = stream.getClass().getDeclaredField("eraf");
        field.setAccessible(true);
        EnhancedRandomAccessFile eraf = (EnhancedRandomAccessFile) field.get(stream);
        eraf.eraf.close();
        RecordingFile recording = new RecordingFile(file, mode);
        eraf.eraf = recording;
        return recording;
    }

    /** Reads {@code length} bytes straight from the file, then checks the bytes and the largest call. */
    private void checkDirectRead(int length, int expectedLargestRead) throws IOException {
        byte[] data = randomBytes(length);
        RecordingFile file = new RecordingFile(write(data), "r");
        EnhancedRandomAccessFile eraf = open(file, DEFAULT_BUFFER_SIZE);
        byte[] read = new byte[length];
        int count;
        try {
            count = eraf.read_(0, read, 0, length);
        } finally {
            eraf.close();
        }

        assertEquals(length, count);
        assertArrayEquals(data, read);
        assertEquals(expectedLargestRead, file.largestRead);
    }

    /** Writes {@code length} bytes, more than the buffer, then checks the file and the largest call. */
    private void checkDirectWrite(int length, int expectedLargestWrite) throws IOException {
        byte[] data = randomBytes(length);
        File target = folder.newFile();
        RecordingFile file = new RecordingFile(target, "rw");
        EnhancedRandomAccessFile eraf = open(file, DEFAULT_BUFFER_SIZE);
        try {
            eraf.write(data);
        } finally {
            eraf.close();
        }

        assertArrayEquals(data, Files.readAllBytes(target.toPath()));
        assertEquals(expectedLargestWrite, file.largestWrite);
    }

    private static EnhancedRandomAccessFile open(RecordingFile file, int bufferSize) {
        EnhancedRandomAccessFile eraf = new EnhancedRandomAccessFile(bufferSize);
        eraf.eraf = file;
        eraf.readonly = false;
        return eraf;
    }

    private static byte[] randomBytes(int length) {
        byte[] data = new byte[length];
        new Random(length).nextBytes(data);
        return data;
    }

    private File write(byte[] data) throws IOException {
        File file = folder.newFile();
        Files.write(file.toPath(), data);
        return file;
    }

    /** Records the largest read and write call that reaches the file. */
    private static class RecordingFile extends RandomAccessFile {

        int largestRead;

        int largestWrite;

        RecordingFile(File file, String mode) throws IOException {
            super(file, mode);
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            largestRead = Math.max(largestRead, len);
            return super.read(b, off, len);
        }

        @Override
        public void write(byte[] b, int off, int len) throws IOException {
            largestWrite = Math.max(largestWrite, len);
            super.write(b, off, len);
        }
    }
}
