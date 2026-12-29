/*
 *    ImageI/O-Ext - OpenSource Java Image translation Library
 *    https://www.geosolutionsgroup.com/
 *    https://github.com/geosolutions-it/imageio-ext
 *    (C) 2026, GeoSolutions
 *    All rights reserved.
 *
 * Redistribution and use in source and binary forms, with or without
 * modification, are permitted provided that the following conditions are met:
 *     * Redistributions of source code must retain the above copyright
 *       notice, this list of conditions and the following disclaimer.
 *     * Redistributions in binary form must reproduce the above copyright
 *       notice, this list of conditions and the following disclaimer in the
 *       documentation and/or other materials provided with the distribution.
 *     * Neither the name of GeoSolutions nor the
 *       names of its contributors may be used to endorse or promote products
 *       derived from this software without specific prior written permission.
 *
 * THIS SOFTWARE IS PROVIDED BY GeoSolutions ``AS IS'' AND ANY
 * EXPRESS OR IMPLIED WARRANTIES, INCLUDING, BUT NOT LIMITED TO, THE IMPLIED
 * WARRANTIES OF MERCHANTABILITY AND FITNESS FOR A PARTICULAR PURPOSE ARE
 * DISCLAIMED. IN NO EVENT SHALL GeoSolutions BE LIABLE FOR ANY
 * DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR CONSEQUENTIAL DAMAGES
 * (INCLUDING, BUT NOT LIMITED TO, PROCUREMENT OF SUBSTITUTE GOODS OR SERVICES;
 * LOSS OF USE, DATA, OR PROFITS; OR BUSINESS INTERRUPTION) HOWEVER CAUSED AND
 * ON ANY THEORY OF LIABILITY, WHETHER IN CONTRACT, STRICT LIABILITY, OR TORT
 * (INCLUDING NEGLIGENCE OR OTHERWISE) ARISING IN ANY WAY OUT OF THE USE OF THIS
 * SOFTWARE, EVEN IF ADVISED OF THE POSSIBILITY OF SUCH DAMAGE.
 */
package it.geosolutions.imageio.tiff;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assume.assumeTrue;

import it.geosolutions.imageio.compression.CompressionRegistry;
import it.geosolutions.imageio.compression.Compressor;
import it.geosolutions.imageio.compression.CompressorSpi;
import it.geosolutions.imageio.compression.Decompressor;
import it.geosolutions.imageio.compression.DecompressorSpi;
import it.geosolutions.imageio.compression.libdeflate.LibDeflateCompressor;
import it.geosolutions.imageio.compression.libdeflate.LibDeflateCompressorSpi;
import it.geosolutions.imageio.compression.libdeflate.LibDeflateDecompressor;
import it.geosolutions.imageio.compression.libdeflate.LibDeflateDecompressorSpi;
import it.geosolutions.imageio.compression.zipdeflate.ZipDeflateCompressor;
import it.geosolutions.imageio.compression.zipdeflate.ZipDeflateDecompressor;
import it.geosolutions.imageio.plugins.tiff.BaselineTIFFTagSet;
import it.geosolutions.imageio.plugins.tiff.TIFFField;
import it.geosolutions.imageio.plugins.tiff.TIFFImageWriteParam;
import it.geosolutions.imageioimpl.plugins.tiff.TIFFImageMetadata;
import it.geosolutions.imageioimpl.plugins.tiff.TIFFImageReader;
import it.geosolutions.imageioimpl.plugins.tiff.TIFFImageReaderSpi;
import it.geosolutions.imageioimpl.plugins.tiff.TIFFImageWriter;
import it.geosolutions.imageioimpl.plugins.tiff.TIFFImageWriterSpi;
import java.awt.image.BufferedImage;
import java.awt.image.DataBufferByte;
import java.awt.image.Raster;
import java.awt.image.WritableRaster;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Random;
import java.util.zip.DataFormatException;
import java.util.zip.Deflater;
import java.util.zip.Inflater;
import javax.imageio.IIOImage;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.ImageWriteParam;
import javax.imageio.stream.FileImageInputStream;
import javax.imageio.stream.FileImageOutputStream;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.junit.runners.Parameterized;
import org.junit.runners.Parameterized.Parameters;

/**
 * Checks each deflate codec on its own, then writes tiled deflate TIFF files with each compressor, then reads them back
 * with the JDK decompressor and with GDAL as an outside reader.
 */
@RunWith(Parameterized.class)
public class TIFFDeflateCodecTest {

    private static final String LIBDEFLATE = "libdeflate";

    private static final String JDK = "jdk";

    /** Priority above and below every other deflate SPI, to pick one in a test. */
    private static final int FIRST = 1000;

    private static final int LAST = 1;

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    private final String codec;

    public TIFFDeflateCodecTest(String codec) {
        this.codec = codec;
    }

    @Parameters(name = "{0}")
    public static Collection<Object[]> parameters() {
        return Arrays.asList(new Object[][] {{LIBDEFLATE}, {JDK}});
    }

    @After
    public void restorePriorities() {
        setLibdeflatePriority(
                LibDeflateCompressorSpi.getDefaultPriority(), LibDeflateCompressorSpi.getDefaultPriority());
    }

    /** Compresses a slice in the middle of a larger array: the output must hold that slice only. */
    @Test
    public void testCompressSlice() throws Exception {
        byte[] source = randomBytes(10_000);
        Compressor deflater = createCompressor();
        byte[] compressed = new byte[20_000];
        deflater.setInput(source);
        deflater.finish();
        int length = deflater.compress(compressed, 1000, 5000, 0, compressed.length);
        deflater.done();

        byte[] expected = Arrays.copyOfRange(source, 1000, 6000);
        assertArrayEquals(expected, inflate(compressed, length, expected.length));
    }

    /** Output that does not fit is refused, never returned as a partial stream. */
    @Test
    public void testCompressBufferTooSmall() throws Exception {
        byte[] source = new byte[10_000];
        new Random(42).nextBytes(source);
        Compressor deflater = createCompressor();
        deflater.setInput(source);
        deflater.finish();
        byte[] compressed = new byte[5000];
        try {
            if (LIBDEFLATE.equals(codec)) {
                assertEquals(-1, deflater.compress(compressed, 0, source.length, 0, compressed.length));
            } else {
                IllegalStateException e = assertThrows(
                        IllegalStateException.class,
                        () -> deflater.compress(compressed, 0, source.length, 0, compressed.length));
                assertEquals(
                        "Compressed data does not fit the output buffer, srcLength=10000, destLength=5000",
                        e.getMessage());
            }
        } finally {
            deflater.done();
        }
    }

    /** A stream cut short decodes to the bytes it holds, as the JDK decompressor does. */
    @Test
    public void testDecompressTruncated() throws Exception {
        byte[] source = randomBytes(10_000);
        byte[] zlib = deflate(source);
        byte[] truncated = Arrays.copyOf(zlib, zlib.length / 2);

        byte[] expected = new byte[10_000];
        int inflatedLength = inflateWithJDK(truncated, expected);
        byte[] actual = new byte[10_000];
        decompress(truncated, actual, 10_000);

        assertArrayEquals(expected, actual);
        assertArrayEquals(Arrays.copyOf(source, inflatedLength), Arrays.copyOf(actual, inflatedLength));
    }

    /** A stream longer than the expected size fills the expected size, as the JDK decompressor does. */
    @Test
    public void testDecompressLongerThanExpected() throws Exception {
        byte[] source = randomBytes(10_000);
        byte[] actual = new byte[6000];
        decompress(deflate(source), actual, 6000);
        assertArrayEquals(Arrays.copyOf(source, 6000), actual);
    }

    @Test
    public void testDecompressCorrupt() throws Exception {
        assumeTrue(
                "libdeflate is not available",
                !LIBDEFLATE.equals(codec) || new LibDeflateDecompressorSpi().isEnabled());
        byte[] zlib = deflate(randomBytes(10_000));
        // block type 3 is reserved, see RFC 1951 section 3.2.3
        zlib[2] |= 0x06;
        DataFormatException e =
                assertThrows(DataFormatException.class, () -> decompress(zlib, new byte[10_000], 10_000));
        assertNotNull(e.getMessage());
    }

    @Test
    public void testPredictorRGB8() throws Exception {
        BufferedImage image = new BufferedImage(200, 150, BufferedImage.TYPE_3BYTE_BGR);
        fillRandom(image.getRaster(), 256);
        assertTiledRoundTrip(image, BaselineTIFFTagSet.PREDICTOR_HORIZONTAL_DIFFERENCING, 64);
    }

    /** The writer drops the predictor above 8 bits per sample, the file must still decode. */
    @Test
    public void testPredictorDroppedGray16() throws Exception {
        BufferedImage image = new BufferedImage(200, 150, BufferedImage.TYPE_USHORT_GRAY);
        fillRandom(image.getRaster(), 65536);
        File tiff = writeTiled(image, BaselineTIFFTagSet.PREDICTOR_HORIZONTAL_DIFFERENCING, 64);
        assertEquals(BaselineTIFFTagSet.PREDICTOR_NONE, readPredictor(tiff));
        assertRoundTrip(image, tiff);
    }

    /** Noise does not compress: each tile needs the worst case output size of the compressor. */
    @Test
    public void testNoiseTile256() throws Exception {
        assertTiledRoundTrip(noise(256), BaselineTIFFTagSet.PREDICTOR_NONE, 256);
    }

    @Test
    public void testNoiseTile256Predictor() throws Exception {
        assertTiledRoundTrip(noise(256), BaselineTIFFTagSet.PREDICTOR_HORIZONTAL_DIFFERENCING, 256);
    }

    @Test
    public void testNoiseTile64() throws Exception {
        assertTiledRoundTrip(noise(64), BaselineTIFFTagSet.PREDICTOR_NONE, 64);
    }

    @Test
    public void testNoiseTile64Predictor() throws Exception {
        assertTiledRoundTrip(noise(64), BaselineTIFFTagSet.PREDICTOR_HORIZONTAL_DIFFERENCING, 64);
    }

    @Test
    public void testNoPredictorRGB8() throws Exception {
        BufferedImage image = new BufferedImage(200, 150, BufferedImage.TYPE_3BYTE_BGR);
        fillRandom(image.getRaster(), 256);
        assertTiledRoundTrip(image, BaselineTIFFTagSet.PREDICTOR_NONE, 64);
    }

    /**
     * Writes the image as a tiled deflate TIFF with the compressor under test, and checks the pixels read back, see
     * {@link #assertRoundTrip}.
     */
    private void assertTiledRoundTrip(BufferedImage image, int predictor, int tileSize) throws Exception {
        assertRoundTrip(image, writeTiled(image, predictor, tileSize));
    }

    /** Writes the image as a tiled deflate TIFF with the compressor under test. */
    private File writeTiled(BufferedImage image, int predictor, int tileSize) throws Exception {
        File tiff = temp.newFile("deflate.tif");
        boolean libdeflate = LIBDEFLATE.equals(codec);
        assumeTrue("libdeflate is not available", !libdeflate || new LibDeflateCompressorSpi().isEnabled());
        setLibdeflatePriority(libdeflate ? FIRST : LAST, LAST);
        write(image, tiff, predictor, tileSize);
        return tiff;
    }

    /**
     * Checks the pixels of the file read through the JDK decompressor, the libdeflate one, and a GDAL copy without
     * compression.
     */
    private void assertRoundTrip(BufferedImage image, File tiff) throws Exception {
        setLibdeflatePriority(LAST, LAST);
        assertSamplesEqual(image.getData(), read(tiff));
        if (new LibDeflateDecompressorSpi().isEnabled()) {
            setLibdeflatePriority(LAST, FIRST);
            assertSamplesEqual(image.getData(), read(tiff));
        }

        File plain = new File(temp.getRoot(), "plain.tif");
        assumeTrue("gdal_translate is not available", new File("/usr/bin/gdal_translate").canExecute());
        Process gdal = new ProcessBuilder(
                        "/usr/bin/gdal_translate", "-q", "-co", "COMPRESS=NONE", tiff.getPath(), plain.getPath())
                .redirectErrorStream(true)
                .start();
        String output = new String(gdal.getInputStream().readAllBytes());
        assertEquals("gdal_translate output: " + output, 0, gdal.waitFor());
        assertEquals("", output.trim());
        assertSamplesEqual(image.getData(), read(plain));
    }

    private static void write(BufferedImage image, File file, int predictor, int tileSize) throws IOException {
        TIFFImageWriter writer = (TIFFImageWriter) new TIFFImageWriterSpi().createWriterInstance();
        ImageWriteParam param = new TIFFImageWriteParam(Locale.getDefault());
        param.setTilingMode(ImageWriteParam.MODE_EXPLICIT);
        param.setTiling(tileSize, tileSize, 0, 0);
        param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        param.setCompressionType("Deflate");
        param.setCompressionQuality(0.75f);
        TIFFImageMetadata metadata =
                (TIFFImageMetadata) writer.getDefaultImageMetadata(new ImageTypeSpecifier(image), param);
        metadata.getRootIFD()
                .addTIFFField(new TIFFField(
                        BaselineTIFFTagSet.getInstance().getTag(BaselineTIFFTagSet.TAG_PREDICTOR), predictor));
        try (FileImageOutputStream out = new FileImageOutputStream(file)) {
            writer.setOutput(out);
            writer.write(null, new IIOImage(image, null, metadata), param);
        } finally {
            writer.dispose();
        }
    }

    private static Raster read(File file) throws IOException {
        TIFFImageReader reader = (TIFFImageReader) new TIFFImageReaderSpi().createReaderInstance();
        try (FileImageInputStream in = new FileImageInputStream(file)) {
            reader.setInput(in);
            return reader.read(0).getData();
        } finally {
            reader.dispose();
        }
    }

    private static int readPredictor(File file) throws IOException {
        TIFFImageReader reader = (TIFFImageReader) new TIFFImageReaderSpi().createReaderInstance();
        try (FileImageInputStream in = new FileImageInputStream(file)) {
            reader.setInput(in);
            TIFFField predictor =
                    ((TIFFImageMetadata) reader.getImageMetadata(0)).getTIFFField(BaselineTIFFTagSet.TAG_PREDICTOR);
            return predictor == null ? BaselineTIFFTagSet.PREDICTOR_NONE : predictor.getAsInt(0);
        } finally {
            reader.dispose();
        }
    }

    /** An RGB image of uniform random bytes, which deflate cannot compress. */
    private static BufferedImage noise(int size) {
        BufferedImage image = new BufferedImage(size, size, BufferedImage.TYPE_3BYTE_BGR);
        new Random(42).nextBytes(((DataBufferByte) image.getRaster().getDataBuffer()).getData());
        return image;
    }

    private static void assertSamplesEqual(Raster expected, Raster actual) {
        assertEquals(expected.getWidth(), actual.getWidth());
        assertEquals(expected.getHeight(), actual.getHeight());
        assertEquals(expected.getNumBands(), actual.getNumBands());
        for (int band = 0; band < expected.getNumBands(); band++) {
            int[] expectedSamples =
                    expected.getSamples(0, 0, expected.getWidth(), expected.getHeight(), band, (int[]) null);
            int[] actualSamples = actual.getSamples(0, 0, actual.getWidth(), actual.getHeight(), band, (int[]) null);
            assertArrayEquals("band " + band, expectedSamples, actualSamples);
        }
    }

    private void decompress(byte[] zlib, byte[] buffer, int maxUncompressedSize) throws DataFormatException {
        Decompressor inflater;
        if (LIBDEFLATE.equals(codec)) {
            assumeTrue("libdeflate is not available", new LibDeflateDecompressorSpi().isEnabled());
            inflater = new LibDeflateDecompressor();
        } else {
            inflater = new ZipDeflateDecompressor();
        }
        inflater.setInput(zlib);
        try {
            inflater.decompress(buffer, 0, maxUncompressedSize);
        } finally {
            inflater.done();
        }
    }

    private static byte[] deflate(byte[] data) {
        Deflater deflater = new Deflater(6);
        try {
            deflater.setInput(data);
            deflater.finish();
            byte[] out = new byte[data.length * 2 + 64];
            return Arrays.copyOf(out, deflater.deflate(out));
        } finally {
            deflater.end();
        }
    }

    private static int inflateWithJDK(byte[] zlib, byte[] buffer) throws DataFormatException {
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(zlib);
            return inflater.inflate(buffer);
        } finally {
            inflater.end();
        }
    }

    private Compressor createCompressor() {
        if (LIBDEFLATE.equals(codec)) {
            assumeTrue("libdeflate is not available", new LibDeflateCompressorSpi().isEnabled());
            return new LibDeflateCompressor(6);
        }
        return new ZipDeflateCompressor(6);
    }

    /** Moves the libdeflate SPIs before or after the JDK ones. */
    private static void setLibdeflatePriority(int compressorPriority, int decompressorPriority) {
        CompressionRegistry registry = CompressionRegistry.getDefaultInstance();
        // collect first: reordering the registry while iterating it breaks the iterator
        List<CompressorSpi> compressors = new ArrayList<>();
        registry.getSPIs(CompressorSpi.class, true).forEachRemaining(compressors::add);
        for (CompressorSpi spi : compressors) {
            if (spi instanceof LibDeflateCompressorSpi) {
                ((LibDeflateCompressorSpi) spi).setPriority(compressorPriority);
                ((LibDeflateCompressorSpi) spi).onRegistration(registry, CompressorSpi.class);
            }
        }
        List<DecompressorSpi> decompressors = new ArrayList<>();
        registry.getSPIs(DecompressorSpi.class, true).forEachRemaining(decompressors::add);
        for (DecompressorSpi spi : decompressors) {
            if (spi instanceof LibDeflateDecompressorSpi) {
                ((LibDeflateDecompressorSpi) spi).setPriority(decompressorPriority);
                ((LibDeflateDecompressorSpi) spi).onRegistration(registry, DecompressorSpi.class);
            }
        }
    }

    private static byte[] inflate(byte[] compressed, int length, int expectedLength) throws Exception {
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(compressed, 0, length);
            byte[] result = new byte[expectedLength + 100];
            int inflated = inflater.inflate(result);
            return Arrays.copyOf(result, inflated);
        } finally {
            inflater.end();
        }
    }

    private static byte[] randomBytes(int length) {
        byte[] bytes = new byte[length];
        Random random = new Random(42);
        for (int i = 0; i < length; i++) {
            bytes[i] = (byte) (i / 50 + random.nextInt(4));
        }
        return bytes;
    }

    /** Fills the raster with a gradient plus noise, samples below maxSample. */
    private static void fillRandom(WritableRaster raster, int maxSample) {
        Random random = new Random(42);
        for (int y = 0; y < raster.getHeight(); y++) {
            for (int x = 0; x < raster.getWidth(); x++) {
                for (int band = 0; band < raster.getNumBands(); band++) {
                    int gradient = (x * 3 + y * 5 + band * 50) * maxSample / 1024;
                    raster.setSample(x, y, band, (gradient + random.nextInt(Math.max(2, maxSample / 16))) % maxSample);
                }
            }
        }
    }
}
