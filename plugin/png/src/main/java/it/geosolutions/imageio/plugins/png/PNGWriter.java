/*
 *    ImageI/O-Ext - OpenSource Java Image translation Library
 *    http://www.geo-solutions.it/
 *    https://github.com/geosolutions-it/imageio-ext
 *    (C) 2007 - 2014, GeoSolutions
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

import it.geosolutions.imageio.plugins.png.scanline.ScanlineProvider;
import it.geosolutions.imageio.plugins.png.scanline.ScanlineProviderFactory;
import java.awt.image.ColorModel;
import java.awt.image.DirectColorModel;
import java.awt.image.IndexColorModel;
import java.awt.image.RenderedImage;
import java.io.IOException;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.zip.Deflater;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.metadata.IIOMetadataNode;
import javax.imageio.stream.ImageOutputStream;
import javax.imageio.stream.MemoryCacheImageOutputStream;

/**
 * A fast PNG writer for the common image types: gray, gray-alpha, RGB, RGBA and palette images with 8 or 16 bit
 * samples, see {@link #isScanlineSupported}. Pixels packed in other ways, for example 5-6-5 RGB in a short, go to
 * ImageIO within the same call. Any other image is refused.
 *
 * <p>It works without the libdeflate native library too, only slower. It never closes the output stream. Threads can
 * share one instance.
 *
 * @author Andrea Aime - GeoSolutions
 */
public class PNGWriter {

    /** Size of the IDAT chunks written by the streaming path. */
    static final int IDAT_CHUNK_SIZE = 32 * 1024;

    private final boolean libdeflateAvailable;

    public PNGWriter() {
        this(Libdeflate.AVAILABLE);
    }

    PNGWriter(boolean libdeflateAvailable) {
        this.libdeflateAvailable = libdeflateAvailable;
    }

    /**
     * Writes the image without text, with a PNGJ filter type.
     *
     * @deprecated use {@link #writePNG(RenderedImage, OutputStream, float, FilterType)}
     */
    @Deprecated
    public RenderedImage writePNG(
            RenderedImage image, OutputStream outStream, float quality, ar.com.hjg.pngj.FilterType filterType)
            throws Exception {
        return writePNG(image, outStream, quality, fromPNGJ(filterType), null);
    }

    /**
     * Writes the image with a PNGJ filter type. The adaptive ones, such as FILTER_AGGRESSIVE, count as FILTER_DEFAULT.
     *
     * @deprecated use {@link #writePNG(RenderedImage, OutputStream, float, FilterType, Map)}
     */
    @Deprecated
    public RenderedImage writePNG(
            RenderedImage image,
            OutputStream outStream,
            float quality,
            ar.com.hjg.pngj.FilterType filterType,
            Map<String, String> text)
            throws Exception {
        return writePNG(image, outStream, quality, fromPNGJ(filterType), text);
    }

    private static FilterType fromPNGJ(ar.com.hjg.pngj.FilterType filterType) {
        switch (filterType) {
            case FILTER_NONE:
                return FilterType.FILTER_NONE;
            case FILTER_SUB:
                return FilterType.FILTER_SUB;
            case FILTER_UP:
                return FilterType.FILTER_UP;
            case FILTER_AVERAGE:
                return FilterType.FILTER_AVERAGE;
            case FILTER_PAETH:
                return FilterType.FILTER_PAETH;
            default:
                // the names of the adaptive filters depend on the PNGJ version
                return FilterType.FILTER_DEFAULT;
        }
    }

    /** Writes the image without text, see {@link #writePNG(RenderedImage, OutputStream, float, FilterType, Map)}. */
    public RenderedImage writePNG(RenderedImage image, OutputStream outStream, float quality, FilterType filterType)
            throws Exception {
        return writePNG(image, outStream, quality, filterType, null);
    }

    /**
     * Writes the image, with one tEXt chunk per text entry, and returns the image.
     *
     * @param quality from 0, the smallest file, to 1, no compression: the higher, the faster
     * @param filterType the filter of every row; ImageIO ignores it and picks its own
     * @param text keys and values in Latin-1, or null for none; a key has 1 to 79 characters
     * @throws IllegalArgumentException when the image isn't supported, or a key or value isn't valid
     */
    public RenderedImage writePNG(
            RenderedImage image, OutputStream outStream, float quality, FilterType filterType, Map<String, String> text)
            throws Exception {
        // quality 0 to 1 maps to deflate level 9 to 0: 0.75 gives level 2
        int level = Math.max(0, Math.min(9, Math.round(9 * (1f - quality))));
        List<TextChunk> texts = new ArrayList<>();
        if (text != null) {
            text.forEach((key, value) -> texts.add(new TextChunk(key, value)));
        }
        ScanlineProvider scanlines = ScanlineProviderFactory.getProvider(image);
        if (scanlines == null) {
            writeWithImageIO(image, outStream, level, texts);
            return image;
        }

        ColorModel colorModel = image.getColorModel();
        boolean indexed = colorModel instanceof IndexColorModel;
        int bitDepth = scanlines.getBitDepth();
        int width = scanlines.getWidth();
        int height = scanlines.getHeight();
        PaletteChunk palette = null;
        TransparencyChunk transparency = null;
        if (indexed) {
            palette = PaletteChunk.fromColorModel((IndexColorModel) colorModel, bitDepth);
            transparency = TransparencyChunk.fromColorModel((IndexColorModel) colorModel);
        }
        HeaderChunk header = HeaderChunk.of(width, height, bitDepth, getColorType(colorModel, indexed));

        // header and metadata
        outStream.write(ChunkInput.SIGNATURE);
        header.write(outStream);
        if (palette != null) {
            palette.write(outStream);
        }
        if (transparency != null) {
            transparency.write(outStream);
        }
        for (TextChunk chunk : texts) {
            chunk.write(outStream);
        }

        // pixels
        FilterType filter = filterType.resolve(width, height, bitDepth, indexed);
        RowFilter rows = new RowFilter(scanlines, filter, (int) header.rowBytes(), header.bytesPerPixel());
        long filteredSize = header.filteredSize();
        if (libdeflateAvailable && filteredSize <= Libdeflate.MAX_ONE_CALL_BYTES) {
            writePixelsOneCall(outStream, rows, height, (int) filteredSize, level);
        } else {
            writePixelsStreaming(outStream, rows, height, level);
        }
        Chunk.write(outStream, ChunkType.IEND, new byte[0], 0);

        return image;
    }

    /** Writes an image no scanline provider handles, when ImageIO is known to write its pixels as they are. */
    private static void writeWithImageIO(RenderedImage image, OutputStream out, int level, List<TextChunk> texts)
            throws IOException {
        // ImageIO also accepts other images, but writes a damaged file for 16 bit palettes, and changes the values of
        // signed samples and premultiplied colours
        ColorModel colorModel = image.getColorModel();
        boolean exact = colorModel instanceof DirectColorModel && !colorModel.isAlphaPremultiplied();
        ImageTypeSpecifier type = ImageTypeSpecifier.createFromRenderedImage(image);
        Iterator<ImageWriter> writers = ImageIO.getImageWriters(type, "png");
        if (!exact || !writers.hasNext()) {
            throw new IllegalArgumentException("Cannot write the image as PNG, convert it first, colorModel="
                    + colorModel + ", sampleModel=" + image.getSampleModel());
        }

        ImageWriter writer = writers.next();
        try (ImageOutputStream imageOut = new MemoryCacheImageOutputStream(out)) {
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(1 - level / 9f);
            IIOMetadata metadata = writer.getDefaultImageMetadata(type, param);
            if (!texts.isEmpty()) {
                metadata.mergeTree(metadata.getNativeMetadataFormatName(), toMetadata(metadata, texts));
            }
            writer.setOutput(imageOut);
            writer.write(null, new IIOImage(image, null, metadata), param);
        } finally {
            writer.dispose();
        }
    }

    private static IIOMetadataNode toMetadata(IIOMetadata metadata, List<TextChunk> texts) {
        IIOMetadataNode entries = new IIOMetadataNode("tEXt");
        for (TextChunk text : texts) {
            IIOMetadataNode entry = new IIOMetadataNode("tEXtEntry");
            entry.setAttribute("keyword", text.key());
            entry.setAttribute("value", text.value());
            entries.appendChild(entry);
        }
        IIOMetadataNode root = new IIOMetadataNode(metadata.getNativeMetadataFormatName());
        root.appendChild(entries);
        return root;
    }

    private static ColorType getColorType(ColorModel colorModel, boolean indexed) {
        if (indexed) {
            return ColorType.PALETTE;
        }
        boolean gray = colorModel.getNumColorComponents() < 3;
        if (colorModel.hasAlpha()) {
            return gray ? ColorType.GRAY_ALPHA : ColorType.RGBA;
        }
        return gray ? ColorType.GRAY : ColorType.RGB;
    }

    /** Filters the whole image into one array and compresses it with one libdeflate call into a single IDAT. */
    private static void writePixelsOneCall(OutputStream out, RowFilter rows, int height, int filteredSize, int level)
            throws IOException {
        byte[] filtered = ArrayCache.FILTERED.take(filteredSize);
        try {
            filterRows(rows, height, filtered);
            Libdeflate.writeIdat(out, filtered, filteredSize, level);
        } finally {
            ArrayCache.FILTERED.give(filtered);
        }
    }

    /** Filters every row into filtered. */
    private static void filterRows(RowFilter rows, int height, byte[] filtered) {
        // Keep this loop in its own method: inlined into its caller, it measured 5% slower on tile encode when the
        // reader had compiled the ArrayCache methods first. Before changing it, rerun the encode cases of
        // PNGTileBenchmark. See FilterType on fast loops.
        for (int row = 0, offset = 0; row < height; row++, offset += rows.filteredLength()) {
            rows.next(filtered, offset);
        }
    }

    /** Filters and deflates row by row, writing IDAT chunks of at most {@link #IDAT_CHUNK_SIZE} bytes. */
    private static void writePixelsStreaming(OutputStream out, RowFilter rows, int height, int level)
            throws IOException {
        byte[] filtered = new byte[rows.filteredLength()];
        byte[] chunk = new byte[IDAT_CHUNK_SIZE];
        int used = 0;
        Deflater deflater = new Deflater(level);
        try {
            for (int row = 0; row < height; row++) {
                rows.next(filtered, 0);
                deflater.setInput(filtered);
                while (!deflater.needsInput()) {
                    used = deflateInto(out, deflater, chunk, used);
                }
            }
            deflater.finish();
            while (!deflater.finished()) {
                used = deflateInto(out, deflater, chunk, used);
            }
            if (used > 0) {
                Chunk.write(out, ChunkType.IDAT, chunk, used);
            }
        } finally {
            deflater.end();
        }
    }

    /** Deflates into the free part of chunk, writes chunk as an IDAT once full, and returns its used bytes. */
    private static int deflateInto(OutputStream out, Deflater deflater, byte[] chunk, int used) throws IOException {
        used += deflater.deflate(chunk, used, chunk.length - used);
        if (used < chunk.length) {
            return used;
        }
        Chunk.write(out, ChunkType.IDAT, chunk, used);
        return 0;
    }

    /**
     * Tells whether this class writes the image itself, the fast way. When it doesn't, {@link #writePNG} leaves pixels
     * packed in other ways to ImageIO and refuses the rest, so convert the image first, for example to 8 bit samples.
     */
    public boolean isScanlineSupported(RenderedImage image) {
        ScanlineProvider scanlines = ScanlineProviderFactory.getProvider(image);
        if (scanlines == null) {
            return false;
        }
        IndexColorModel palette = scanlines.getPalette();
        return palette == null || PaletteChunk.isSupported(palette, scanlines.getBitDepth());
    }
}
