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
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.readRowsWithPNGJ;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.splitChunks;
import static it.geosolutions.imageio.plugins.png.PNGTestSupport.useLibdeflate;
import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assume.assumeTrue;

import ar.com.hjg.pngj.IImageLine;
import ar.com.hjg.pngj.ImageInfo;
import ar.com.hjg.pngj.PngWriter;
import ar.com.hjg.pngj.chunks.PngChunkPLTE;
import ar.com.hjg.pngj.chunks.PngChunkTRNS;
import it.geosolutions.imageio.plugins.png.PNGTestSupport.RawChunk;
import it.geosolutions.imageio.plugins.png.scanline.ScanlineProvider;
import it.geosolutions.imageio.plugins.png.scanline.ScanlineProviderFactory;
import it.geosolutions.imageioimpl.plugins.png.ImageAssert;
import java.awt.Color;
import java.awt.Transparency;
import java.awt.color.ColorSpace;
import java.awt.image.BufferedImage;
import java.awt.image.ColorModel;
import java.awt.image.ComponentColorModel;
import java.awt.image.DataBuffer;
import java.awt.image.IndexColorModel;
import java.awt.image.MultiPixelPackedSampleModel;
import java.awt.image.PixelInterleavedSampleModel;
import java.awt.image.Raster;
import java.awt.image.WritableRaster;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.function.Supplier;
import javax.imageio.ImageIO;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameters;

/**
 * Writes one image per branch of {@link ScanlineProviderFactory} with every filter on both deflate paths, and compares
 * the file with the one the PNGJ 2.0.1 writer produces from the same scanline provider: same IHDR, PLTE and tRNS
 * chunks, same decoded rows. ImageIO must decode the source pixels.
 */
@RunWith(Parameterized.class)
public class PNGDifferentialWriterTest {

    /** Odd sizes, so packed rows end with a partial byte. */
    private static final int WIDTH = 37;

    private static final int HEIGHT = 23;

    /** First row of the child images in their parent. */
    private static final int CHILD_Y = 3;

    private static final Map<String, Supplier<BufferedImage>> IMAGES = new LinkedHashMap<>();

    static {
        // component colour model, bytes
        IMAGES.put("byteRGB", () -> standard(BufferedImage.TYPE_3BYTE_BGR));
        IMAGES.put("byteRGBA", () -> standard(BufferedImage.TYPE_4BYTE_ABGR));
        IMAGES.put("byteGrayAlpha", () -> component(ColorSpace.CS_GRAY, true, DataBuffer.TYPE_BYTE));
        IMAGES.put("byteGray", () -> standard(BufferedImage.TYPE_BYTE_GRAY));
        IMAGES.put("byteGrayBandSelected", PNGDifferentialWriterTest::bandSelectedGray);
        for (int bits : new int[] {4, 2, 1}) {
            IMAGES.put("byteGray" + bits + "Bits", () -> interleavedGray(bits));
        }
        IMAGES.put("byteRGBAChild", () -> child(random(new BufferedImage(60, 40, BufferedImage.TYPE_4BYTE_ABGR)), 5));
        IMAGES.put("oneRow", () -> random(new BufferedImage(WIDTH, 1, BufferedImage.TYPE_4BYTE_ABGR)));
        IMAGES.put("oneColumn", () -> random(new BufferedImage(1, HEIGHT, BufferedImage.TYPE_4BYTE_ABGR)));
        // component colour model, shorts
        IMAGES.put("shortRGB", () -> component(ColorSpace.CS_sRGB, false, DataBuffer.TYPE_USHORT));
        IMAGES.put("shortRGBA", () -> component(ColorSpace.CS_sRGB, true, DataBuffer.TYPE_USHORT));
        IMAGES.put("shortGrayAlpha", () -> component(ColorSpace.CS_GRAY, true, DataBuffer.TYPE_USHORT));
        IMAGES.put("shortGray", () -> standard(BufferedImage.TYPE_USHORT_GRAY));
        // direct colour model, ints
        IMAGES.put("intRGB", () -> standard(BufferedImage.TYPE_INT_RGB));
        IMAGES.put("intARGB", () -> standard(BufferedImage.TYPE_INT_ARGB));
        IMAGES.put("intBGR", () -> standard(BufferedImage.TYPE_INT_BGR));
        // index colour model
        for (int bits : new int[] {8, 4, 2, 1}) {
            for (boolean alpha : new boolean[] {false, true}) {
                String suffix = bits + (alpha ? "Alpha" : "");
                IMAGES.put("index" + suffix, () -> interleavedIndex(bits, alpha, WIDTH, HEIGHT));
                IMAGES.put("indexPacked" + suffix, () -> packedIndex(bits, DataBuffer.TYPE_BYTE, alpha, WIDTH, HEIGHT));
                IMAGES.put(
                        "shortIndexPacked" + suffix,
                        () -> packedIndex(bits, DataBuffer.TYPE_USHORT, alpha, WIDTH, HEIGHT));
            }
            // Below 8 bits, a crop at 5 starts inside a byte, one at 8 on a byte boundary. The parents end where the
            // crop does, so reading past the last pixel fails.
            for (int x : new int[] {5, 8}) {
                String suffix = bits + "ChildAt" + x;
                int width = x + WIDTH;
                int height = CHILD_Y + HEIGHT;
                IMAGES.put("index" + suffix, () -> child(interleavedIndex(bits, false, width, height), x));
                IMAGES.put(
                        "indexPacked" + suffix,
                        () -> child(packedIndex(bits, DataBuffer.TYPE_BYTE, false, width, height), x));
                IMAGES.put(
                        "shortIndexPacked" + suffix,
                        () -> child(packedIndex(bits, DataBuffer.TYPE_USHORT, false, width, height), x));
            }
        }
        IMAGES.put("index5BitsAs8", () -> interleavedIndex(5, true, WIDTH, HEIGHT));
    }

    private static final File IDENTIFY = new File("/usr/bin/identify");

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    private final String path;

    private final FilterType filter;

    private final String image;

    public PNGDifferentialWriterTest(String path, FilterType filter, String image) {
        this.path = path;
        this.filter = filter;
        this.image = image;
    }

    @Parameters(name = "{0} {1} {2}")
    public static Collection<Object[]> parameters() {
        List<Object[]> result = new ArrayList<>();
        for (String image : IMAGES.keySet()) {
            for (FilterType filter : FilterType.values()) {
                for (String path : new String[] {LIBDEFLATE, JDK}) {
                    result.add(new Object[] {path, filter, image});
                }
            }
        }
        return result;
    }

    @Test
    public void testSameAsPNGJWriter() throws Exception {
        BufferedImage source = IMAGES.get(image).get();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new PNGWriter(useLibdeflate(path)).writePNG(source, out, 0.75f, filter);
        byte[] png = out.toByteArray();
        byte[] reference = writeWithPNGJ(source);

        assertArrayEquals(chunk(reference, ChunkType.IHDR.code()), chunk(png, ChunkType.IHDR.code()));
        assertArrayEquals(chunk(reference, ChunkType.PLTE.code()), chunk(png, ChunkType.PLTE.code()));
        assertArrayEquals(chunk(reference, ChunkType.TRNS.code()), chunk(png, ChunkType.TRNS.code()));
        assertRowsEqual(readRowsWithPNGJ(reference), readRowsWithPNGJ(png));
        BufferedImage decoded = ImageIO.read(new ByteArrayInputStream(png));
        assertNotNull(decoded);
        if (isLowBitGray(source)) {
            assertGrayLevels(source, decoded);
        } else {
            ImageAssert.assertImagesEqual(source, decoded);
        }
        if (filter == FilterType.FILTER_DEFAULT) {
            // last, so the checks above run whether or not ImageMagick is installed
            assumeTrue("ImageMagick identify is not installed", IDENTIFY.canExecute());
            assertIdentifyAccepts(png);
        }
    }

    private static boolean isLowBitGray(BufferedImage image) {
        ColorModel colorModel = image.getColorModel();
        return colorModel instanceof ComponentColorModel && colorModel.getComponentSize(0) < 8;
    }

    /**
     * Checks that each decoded pixel has the gray level of the source sample, scaled to 0 to 255. BufferedImage.getRGB
     * can't compare the two: Java converts CS_GRAY samples from linear light, while ImageIO decodes gray below 8 bits
     * to a palette of sRGB grays.
     */
    private static void assertGrayLevels(BufferedImage source, BufferedImage decoded) {
        int maxSample = (1 << source.getColorModel().getComponentSize(0)) - 1;
        for (int y = 0; y < HEIGHT; y++) {
            for (int x = 0; x < WIDTH; x++) {
                int level = source.getRaster().getSample(x, y, 0) * 255 / maxSample;
                assertEquals("x=" + x + ", y=" + y, new Color(level, level, level), new Color(decoded.getRGB(x, y)));
            }
        }
    }

    /** ImageMagick reads the file without a warning. */
    private void assertIdentifyAccepts(byte[] png) throws Exception {
        File file = temp.newFile(image + ".png");
        Files.write(file.toPath(), png);
        Process identify = new ProcessBuilder(IDENTIFY.getPath(), "-regard-warnings", "-verbose", file.getPath())
                .redirectErrorStream(true)
                .start();
        String output = new String(identify.getInputStream().readAllBytes());
        assertEquals(output, 0, identify.waitFor());
    }

    /** Writes the reference file: the PNGJ 2.0.1 PngWriter, fed from the same scanline provider. */
    private static byte[] writeWithPNGJ(BufferedImage image) {
        ScanlineProvider scanlines = ScanlineProviderFactory.getProvider(image);
        ColorModel colorModel = image.getColorModel();
        boolean indexed = colorModel instanceof IndexColorModel;
        ImageInfo info = new ImageInfo(
                image.getWidth(),
                image.getHeight(),
                scanlines.getBitDepth(),
                !indexed && colorModel.hasAlpha(),
                !indexed && colorModel.getNumColorComponents() < 3,
                indexed);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        PngWriter writer = new PngWriter(out, info);
        if (indexed) {
            IndexColorModel icm = (IndexColorModel) colorModel;
            PngChunkPLTE palette = writer.getMetadata().createPLTEChunk();
            palette.setNentries(icm.getMapSize());
            int[] alpha = new int[icm.getMapSize()];
            for (int i = 0; i < icm.getMapSize(); i++) {
                palette.setEntry(i, icm.getRed(i), icm.getGreen(i), icm.getBlue(i));
                alpha[i] = icm.getAlpha(i);
            }
            if (icm.hasAlpha()) {
                PngChunkTRNS transparency = new PngChunkTRNS(info);
                transparency.setPalletteAlpha(alpha);
                writer.getChunksList().queue(transparency);
            }
        }
        IImageLine line = new IImageLine() {
            @Override
            public void readFromPngRaw(byte[] raw, int length, int offset, int step) {
                throw new UnsupportedOperationException();
            }

            @Override
            public void endReadFromPngRaw() {}

            @Override
            public void writeToPngRaw(byte[] raw) {
                // raw[0] holds the filter type
                scanlines.next(raw, 1, raw.length - 1);
            }
        };
        for (int y = 0; y < image.getHeight(); y++) {
            writer.writeRow(line);
        }
        writer.end();
        writer.close();
        return out.toByteArray();
    }

    /** Returns the data of the first chunk of the given type, or null when there is none. */
    private static byte[] chunk(byte[] png, int type) {
        for (RawChunk chunk : splitChunks(png)) {
            if (chunk.type() == type) {
                return chunk.data();
            }
        }
        return null;
    }

    /** An image of one of the BufferedImage types. */
    private static BufferedImage standard(int type) {
        return random(new BufferedImage(WIDTH, HEIGHT, type));
    }

    private static BufferedImage random(BufferedImage image) {
        fillRandom(image.getRaster(), 1 << image.getSampleModel().getSampleSize(0));
        return image;
    }

    private static BufferedImage component(int colorSpace, boolean alpha, int dataType) {
        ComponentColorModel colorModel = new ComponentColorModel(
                ColorSpace.getInstance(colorSpace),
                alpha,
                false,
                alpha ? Transparency.TRANSLUCENT : Transparency.OPAQUE,
                dataType);
        WritableRaster raster = colorModel.createCompatibleWritableRaster(WIDTH, HEIGHT);
        fillRandom(raster, dataType == DataBuffer.TYPE_USHORT ? 65536 : 256);
        return new BufferedImage(colorModel, raster, false, null);
    }

    /** One gray band of bits bits stored one sample per byte. */
    private static BufferedImage interleavedGray(int bits) {
        ComponentColorModel colorModel = new ComponentColorModel(
                ColorSpace.getInstance(ColorSpace.CS_GRAY),
                new int[] {bits},
                false,
                false,
                Transparency.OPAQUE,
                DataBuffer.TYPE_BYTE);
        WritableRaster raster = Raster.createWritableRaster(
                new PixelInterleavedSampleModel(DataBuffer.TYPE_BYTE, WIDTH, HEIGHT, 1, WIDTH, new int[] {0}), null);
        fillRandom(raster, 1 << bits);
        return new BufferedImage(colorModel, raster, false, null);
    }

    /** The second band of an RGB raster as a gray image: a pixel stride of 3. */
    private static BufferedImage bandSelectedGray() {
        WritableRaster rgb = random(new BufferedImage(WIDTH, HEIGHT, BufferedImage.TYPE_3BYTE_BGR))
                .getRaster();
        WritableRaster band = rgb.createWritableChild(0, 0, WIDTH, HEIGHT, 0, 0, new int[] {1});
        ColorModel gray = new ComponentColorModel(
                ColorSpace.getInstance(ColorSpace.CS_GRAY), false, false, Transparency.OPAQUE, DataBuffer.TYPE_BYTE);
        return new BufferedImage(gray, band, false, null);
    }

    /** A WIDTH x HEIGHT child of a larger image, starting at column x and row CHILD_Y. */
    private static BufferedImage child(BufferedImage parent, int x) {
        return parent.getSubimage(x, CHILD_Y, WIDTH, HEIGHT);
    }

    private static BufferedImage packedIndex(int bits, int dataType, boolean alpha, int width, int height) {
        WritableRaster raster =
                Raster.createWritableRaster(new MultiPixelPackedSampleModel(dataType, width, height, bits), null);
        fillRandom(raster, 1 << bits);
        return new BufferedImage(palette(bits, 1 << bits, alpha), raster, false, null);
    }

    /** An index image stored one sample per byte, with a palette of bits bits. */
    private static BufferedImage interleavedIndex(int bits, boolean alpha, int width, int height) {
        WritableRaster raster = Raster.createWritableRaster(
                new PixelInterleavedSampleModel(DataBuffer.TYPE_BYTE, width, height, 1, width, new int[] {0}), null);
        fillRandom(raster, 1 << bits);
        return new BufferedImage(palette(bits, 1 << bits, alpha), raster, false, null);
    }

    private static IndexColorModel palette(int bits, int size, boolean alpha) {
        byte[] red = new byte[size];
        byte[] green = new byte[size];
        byte[] blue = new byte[size];
        byte[] alphas = new byte[size];
        for (int i = 0; i < size; i++) {
            red[i] = (byte) (i * 255 / Math.max(1, size - 1));
            green[i] = (byte) (255 - i);
            blue[i] = (byte) (i * 37);
            alphas[i] = (byte) (255 - i * 255 / size);
        }
        return alpha
                ? new IndexColorModel(bits, size, red, green, blue, alphas)
                : new IndexColorModel(bits, size, red, green, blue);
    }

    /** Fills the raster with a gradient plus noise, samples below maxSample. */
    private static void fillRandom(WritableRaster raster, int maxSample) {
        Random random = new Random(42);
        for (int y = 0; y < raster.getHeight(); y++) {
            for (int x = 0; x < raster.getWidth(); x++) {
                for (int band = 0; band < raster.getNumBands(); band++) {
                    int gradient = (x * 3 + y * 5 + band * 50) * maxSample / 512;
                    raster.setSample(x, y, band, (gradient + random.nextInt(Math.max(2, maxSample / 8))) % maxSample);
                }
            }
        }
    }
}
