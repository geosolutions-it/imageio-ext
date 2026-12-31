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

import static it.geosolutions.imageio.plugins.png.PackedBytes.INT_BIG_ENDIAN;
import static it.geosolutions.imageio.plugins.png.PackedBytes.INT_LITTLE_ENDIAN;
import static it.geosolutions.imageio.plugins.png.PackedBytes.LONG_LITTLE_ENDIAN;

import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.DataBuffer;
import java.awt.image.DataBufferByte;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.util.Arrays;
import javax.imageio.IIOException;
import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.stream.MemoryCacheImageInputStream;

/**
 * A fast PNG reader for the common image types. Every other PNG goes to ImageIO within the same call. Either way, the
 * result is the {@link BufferedImage} that {@link ImageIO#read(InputStream)} returns: same image type, colour model,
 * sample model and pixels.
 *
 * <p>The underlying {@link PNGRowReader} decodes the common types, when they aren't interlaced:
 *
 * <ul>
 *   <li>palette images at any bit depth
 *   <li>8 bit gray, gray-alpha, RGB and RGBA images without tRNS
 * </ul>
 *
 * <p>Some damaged or unusual files of the common types are refused, while ImageIO returns their image. They are the
 * ones whose image data:
 *
 * <ul>
 *   <li>has more rows than the header declares
 *   <li>has no Adler-32 checksum at the end, or no final deflate block
 *   <li>is spread over several IDAT chunks that add up to more than the image can need: its filtered size plus 0.1% and
 *       64 KiB. Only libdeflate refuses these files.
 * </ul>
 *
 * <p>Bytes after the end of the zlib stream are ignored, as ImageIO does.
 *
 * <p>The image is allocated from the width and height in the PNG header, as ImageIO does. So it's the declared size
 * that limits the memory, not the input size. When the heap is too small for a common type, the OutOfMemoryError
 * reaches the caller, where ImageIO wraps it in an IIOException. Check the size with a {@link PNGRowReader} before
 * reading untrusted input.
 *
 * <p>An image that needs ImageIO is refused when it has more than 1 MiB of other chunks before the image data.
 *
 * <p>Threads can call it at the same time, each with its own stream.
 */
public final class PNGReader {

    /** Largest number of bytes before the image data kept to replay the stream to ImageIO. */
    static final int MAX_RECORDED_BYTES = 1024 * 1024;

    private PNGReader() {}

    /**
     * Reads the PNG image from the stream. The stream is not closed, and its position after the call is undefined.
     *
     * @throws IIOException when the stream is not a PNG image, or when the image is damaged or refused
     */
    public static BufferedImage read(InputStream in) throws IOException {
        return read(in, Libdeflate.AVAILABLE);
    }

    static BufferedImage read(InputStream in, boolean libdeflate) throws IOException {
        RecordingStream recording = new RecordingStream(in);
        PNGRowReader reader;
        try {
            reader = new PNGRowReader(recording, libdeflate);
        } catch (IIOException e) {
            // ImageIO accepts some headers PNGRowReader refuses, such as a tRNS longer than the palette
            byte[] recorded = recording.getRecorded();
            // zeros fill up a shorter stream, so it does not match
            byte[] signature = Arrays.copyOf(recorded, ChunkInput.SIGNATURE.length);
            if (!Arrays.equals(signature, ChunkInput.SIGNATURE)) {
                throw e;
            }
            return readWithImageIO(recorded, in);
        }
        try (reader) {
            ImageTypeSpecifier type = getFastType(reader);
            if (type == null) {
                return readWithImageIO(recording.getRecorded(), in);
            }
            recording.stop();
            return readRows(reader, type);
        }
    }

    /** Reads the bytes already consumed, then the rest of the stream, with ImageIO. */
    private static BufferedImage readWithImageIO(byte[] recorded, InputStream in) throws IOException {
        // The memory cache avoids a temporary file per call, and closing it leaves the caller's stream open.
        return ImageIO.read(
                new MemoryCacheImageInputStream(new SequenceInputStream(new ByteArrayInputStream(recorded), in)));
    }

    /** Returns the type ImageIO builds for the image, or null when the image needs ImageIO. */
    static ImageTypeSpecifier getFastType(PNGRowReader reader) {
        ColorType colorType = reader.getColorType();
        // ImageIO refuses some ancillary chunks with no data, such as gAMA, and accepts others, depending on the type
        if (reader.isInterlaced() || reader.hasEmptyAncillaryChunk()) {
            return null;
        }
        if (colorType == ColorType.PALETTE) {
            return reader.getPaletteChunk().toImageType(reader.getBitDepth(), reader.getTransparencyChunk());
        }
        if (reader.getBitDepth() != 8 || reader.getTransparencyChunk() != null) {
            return null;
        }
        ColorSpace gray = ColorSpace.getInstance(ColorSpace.CS_GRAY);
        switch (colorType) {
            case GRAY:
                return ImageTypeSpecifier.createGrayscale(8, DataBuffer.TYPE_BYTE, false);
            case GRAY_ALPHA:
                return ImageTypeSpecifier.createInterleaved(gray, new int[] {0, 1}, DataBuffer.TYPE_BYTE, true, false);
            case RGB:
                return ImageTypeSpecifier.createFromBufferedImageType(BufferedImage.TYPE_3BYTE_BGR);
            default:
                return ImageTypeSpecifier.createFromBufferedImageType(BufferedImage.TYPE_4BYTE_ABGR);
        }
    }

    /** Returns an image of the given type with the rows of the reader. */
    private static BufferedImage readRows(PNGRowReader reader, ImageTypeSpecifier type) throws IOException {
        int width = reader.getWidth();
        int height = reader.getHeight();
        int rowBytes = reader.getBytesPerRow();
        BufferedImage image;
        try {
            image = type.createBufferedImage(width, height);
        } catch (IllegalArgumentException e) {
            // the raster refuses sizes above 2^31 - 1 bytes; ImageIO reports it as an IIOException
            throw new IIOException("Cannot allocate PNG image, width=" + width + ", height=" + height, e);
        }
        // the image data has the PNG row length, so rows go straight into it; RGB and RGBA samples are reordered after
        byte[] data = ((DataBufferByte) image.getRaster().getDataBuffer()).getData();
        // ImageIO sets the bits after the last pixel of a row to 0, the file may not
        int lastBits = reader.getWidth() * reader.getBitDepth() % 8;
        int lastMask = lastBits == 0 ? 0xFF : 0xFF << (8 - lastBits);
        for (int y = 0; y < height; y++) {
            reader.readRow(data, y * rowBytes);
            data[(y + 1) * rowBytes - 1] &= (byte) lastMask;
        }

        ColorType colorType = reader.getColorType();
        if (colorType == ColorType.RGB) {
            rgbToBgr(data);
        } else if (colorType == ColorType.RGBA) {
            rgbaToAbgr(data);
        }
        return image;
    }

    /** Swaps red and blue in place. */
    private static void rgbToBgr(byte[] data) {
        // A byte loop is slow here because it loads bytes that it stored earlier. This loop never does, see
        // FilterType on fast loops. On Java 17 it halves the decode time of an unfiltered RGB image against the byte
        // loop.
        int i = 0;
        // 8 pixels are 3 longs. Green stays, red and blue move 2 bytes, for two pixels into the next long.
        for (int end = data.length - 23; i < end; i += 24) {
            long a = (long) LONG_LITTLE_ENDIAN.get(data, i);
            long b = (long) LONG_LITTLE_ENDIAN.get(data, i + 8);
            long c = (long) LONG_LITTLE_ENDIAN.get(data, i + 16);
            long a2 = a & 0xFF0000FF0000FF00L
                    | a >>> 16 & 0x00000000FF0000FFL
                    | a << 16 & 0x0000FF0000FF0000L
                    | b << 48 & 0x00FF000000000000L;
            long b2 = b & 0x0000FF0000FF0000L
                    | a >>> 48 & 0x00000000000000FFL
                    | b >>> 16 & 0x000000FF0000FF00L
                    | b << 16 & 0x00FF0000FF000000L
                    | c << 48 & 0xFF00000000000000L;
            long c2 = c & 0x00FF0000FF0000FFL
                    | b >>> 48 & 0x000000000000FF00L
                    | c >>> 16 & 0x0000FF0000FF0000L
                    | c << 16 & 0xFF0000FF00000000L;
            LONG_LITTLE_ENDIAN.set(data, i, a2);
            LONG_LITTLE_ENDIAN.set(data, i + 8, b2);
            LONG_LITTLE_ENDIAN.set(data, i + 16, c2);
        }
        for (; i < data.length; i += 3) {
            byte red = data[i];
            data[i] = data[i + 2];
            data[i + 2] = red;
        }
    }

    /** Reverses the 4 bytes of each pixel in place. */
    private static void rgbaToAbgr(byte[] data) {
        // Read each pixel big endian, write it little endian. Keep this loop and rgbToBgr in small methods of their
        // own, see FilterType on fast loops.
        for (int i = 0; i < data.length; i += 4) {
            INT_LITTLE_ENDIAN.set(data, i, (int) INT_BIG_ENDIAN.get(data, i));
        }
    }

    /**
     * Keeps the bytes read until {@link #stop()}, up to {@link #MAX_RECORDED_BYTES}, so ImageIO can read them again.
     * Does not close the stream.
     */
    private static final class RecordingStream extends FilterInputStream {

        private ByteArrayOutputStream recorded = new ByteArrayOutputStream();

        private boolean overLimit;

        RecordingStream(InputStream in) {
            super(in);
        }

        void stop() {
            recorded = null;
        }

        byte[] getRecorded() throws IIOException {
            if (overLimit) {
                throw new IIOException("PNG image needs ImageIO and has too many bytes before the image data, limit="
                        + MAX_RECORDED_BYTES);
            }
            byte[] bytes = recorded.toByteArray();
            stop();
            return bytes;
        }

        /** Tells whether count more bytes are to be recorded, stopping the recording past the limit. */
        private boolean record(int count) {
            if (recorded != null && recorded.size() + count > MAX_RECORDED_BYTES) {
                recorded = null;
                overLimit = true;
            }
            return recorded != null;
        }

        @Override
        public int read() throws IOException {
            int b = in.read();
            if (b >= 0 && record(1)) {
                recorded.write(b);
            }
            return b;
        }

        @Override
        public int read(byte[] b, int off, int len) throws IOException {
            int read = in.read(b, off, len);
            if (read > 0 && record(read)) {
                recorded.write(b, off, read);
            }
            return read;
        }

        @Override
        public long skip(long n) throws IOException {
            if (recorded == null) {
                return in.skip(n);
            }
            return Math.max(read(new byte[(int) Math.min(n, 8192)]), 0);
        }

        @Override
        public void close() {}
    }
}
