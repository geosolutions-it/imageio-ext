/*
 *    ImageI/O-Ext - OpenSource Java Image translation Library
 *    http://www.geo-solutions.it/
 *    https://github.com/geosolutions-it/imageio-ext
 *    (C) 2007 - 2009, GeoSolutions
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
package it.geosolutions.imageio.plugins.png.scanline;

import it.geosolutions.imageio.plugins.png.PNGRowReader;
import java.awt.image.*;
import java.util.Arrays;

/**
 * Finds the {@link ScanlineProvider} for an image.
 *
 * @author Andrea Aime - GeoSolutions
 */
public class ScanlineProviderFactory {

    /**
     * Returns a provider for the rows of the image, or null when its layout isn't supported. For an image that isn't a
     * {@link BufferedImage}, or has premultiplied alpha, all its pixels are loaded in memory.
     */
    public static ScanlineProvider getProvider(RenderedImage image) {
        ColorModel cm = image.getColorModel();
        if (cm instanceof IndexColorModel) {
            IndexColorModel icm = (IndexColorModel) cm;
            return getSingleBandProvider(getRaster(image), icm.getPixelSize(), icm);
        }
        if (!(cm instanceof ComponentColorModel || cm instanceof DirectColorModel)) {
            return null;
        }

        Raster raster;
        if (cm.hasAlpha() && cm.isAlphaPremultiplied()) {
            // PNG stores colours that are not multiplied by alpha
            WritableRaster copy = image.copyData(null);
            cm.coerceData(copy, false);
            raster = copy;
        } else {
            raster = getRaster(image);
        }
        return cm instanceof ComponentColorModel
                ? getComponentProvider(raster, cm)
                : getPackedIntProvider(raster, cm.hasAlpha());
    }

    private static Raster getRaster(RenderedImage image) {
        if (image instanceof BufferedImage) {
            return ((BufferedImage) image).getRaster();
        }
        // TODO: we could build a tile oriented reader that fetches tiles in parallel here
        return image.getData();
    }

    /** Returns the provider for a gray, gray-alpha, RGB or RGBA image of byte or short samples. */
    private static ScanlineProvider getComponentProvider(Raster raster, ColorModel cm) {
        SampleModel sm = raster.getSampleModel();
        boolean bytes = sm.getDataType() == DataBuffer.TYPE_BYTE;
        if (!bytes && sm.getDataType() != DataBuffer.TYPE_USHORT) {
            return null;
        }

        boolean alpha = cm.hasAlpha();
        int bands = sm.getNumBands();
        if (bands == 1) {
            // cm.getPixelSize() is no use here: it counts all the bits of the byte or short, also the unused ones
            return getSingleBandProvider(raster, cm.getComponentSize(0), null);
        } else if (bands == 2 && alpha) {
            if (bytes && isInterleaved(sm)) {
                return new RasterByteGrayAlphaProvider(raster);
            } else if (!bytes && (hasBandOffsets(sm, 0, 1) || hasBandOffsets(sm, 1, 0))) {
                return new RasterShortGrayAlphaProvider(raster);
            }
        } else if (bands == (alpha ? 4 : 3)) {
            boolean rgb = alpha ? hasBandOffsets(sm, 0, 1, 2, 3) : hasBandOffsets(sm, 0, 1, 2);
            boolean bgr = alpha ? hasBandOffsets(sm, 3, 2, 1, 0) : hasBandOffsets(sm, 2, 1, 0);
            if (bytes && isInterleaved(sm)) {
                return new RasterByteABGRProvider(raster, alpha);
            } else if (!bytes && (rgb || bgr)) {
                return new RasterShortABGRProvider(raster, alpha);
            }
        } else {
            return null;
        }
        return new RasterSamplesProvider(raster, bytes ? 8 : 16, null);
    }

    /** Returns the provider for gray samples or palette indexes of sampleBits bits. The palette is null for gray. */
    private static ScanlineProvider getSingleBandProvider(Raster raster, int sampleBits, IndexColorModel palette) {
        SampleModel sm = raster.getSampleModel();
        boolean bytes = sm.getDataType() == DataBuffer.TYPE_BYTE;
        boolean shorts = sm.getDataType() == DataBuffer.TYPE_USHORT;
        if (sm instanceof MultiPixelPackedSampleModel) {
            // the raster tells how the pixels are packed, the color model can have more bits
            int bitDepth = sm.getSampleSize(0);
            if (bytes) {
                return new RasterByteSingleBandProvider(raster, bitDepth, scanlineLength(raster, bitDepth), palette);
            }
            return shorts
                    ? new RasterShortSingleBandProvider(raster, bitDepth, scanlineLength(raster, bitDepth), palette)
                    : null;
        }

        boolean contiguous = hasBandOffsets(sm, 0);
        if (shorts && palette == null) {
            return contiguous ? new RasterShortSingleBandProvider(raster) : new RasterSamplesProvider(raster, 16, null);
        }
        // the RGBA quantizer can generate pixel sizes which are not powers of two
        int bitDepth = bitDepth(sampleBits);
        if (!bytes || bitDepth > 8) {
            return null;
        }
        if (!contiguous) {
            return new RasterSamplesProvider(raster, 8, palette);
        }
        return bitDepth == 8
                ? new RasterByteSingleBandProvider(raster, 8, raster.getWidth(), palette)
                : new RasterByteRepackSingleBandProvider(raster, bitDepth, scanlineLength(raster, bitDepth), palette);
    }

    /** Returns the provider for RGB or RGBA pixels packed in an int, 8 bits per sample. */
    private static ScanlineProvider getPackedIntProvider(Raster raster, boolean alpha) {
        SampleModel sm = raster.getSampleModel();
        if (sm.getDataType() != DataBuffer.TYPE_INT
                || !(sm instanceof SinglePixelPackedSampleModel)
                || sm.getNumBands() != (alpha ? 4 : 3)
                || !Arrays.stream(sm.getSampleSize()).allMatch(bits -> bits == 8)) {
            return null;
        }
        int[] shifts = ((SinglePixelPackedSampleModel) sm).getBitOffsets();
        boolean fast = alpha
                ? Arrays.equals(shifts, new int[] {16, 8, 0, 24})
                : Arrays.equals(shifts, new int[] {16, 8, 0}) || Arrays.equals(shifts, new int[] {0, 8, 16});
        return fast ? new RasterIntABGRProvider(raster, alpha) : new RasterSamplesProvider(raster, 8, null);
    }

    /** Tells whether all the bands are in the first array of the data buffer, the only one the fast providers read. */
    private static boolean isInterleaved(SampleModel sm) {
        return sm instanceof ComponentSampleModel
                && Arrays.stream(((ComponentSampleModel) sm).getBankIndices()).allMatch(bank -> bank == 0);
    }

    /** Tells whether the pixels are interleaved with these band offsets, and nothing between one pixel and the next. */
    private static boolean hasBandOffsets(SampleModel sm, int... offsets) {
        return isInterleaved(sm)
                && ((ComponentSampleModel) sm).getPixelStride() == offsets.length
                && Arrays.equals(((ComponentSampleModel) sm).getBandOffsets(), offsets);
    }

    /** Returns the smallest PNG bit depth that holds samples of sampleBits bits: the next power of two. */
    private static int bitDepth(int sampleBits) {
        int highestBit = Integer.highestOneBit(sampleBits);
        return highestBit == sampleBits ? sampleBits : highestBit * 2;
    }

    /** Returns the bytes of a PNG row of the raster with one sample of bitDepth bits per pixel. */
    private static int scanlineLength(Raster raster, int bitDepth) {
        return (int) PNGRowReader.rowBytes(raster.getWidth(), bitDepth);
    }
}
