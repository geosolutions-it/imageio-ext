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

import it.geosolutions.imageio.compression.CompressionFinder;
import it.geosolutions.imageio.compression.CompressionRegistry;
import it.geosolutions.imageio.compression.CompressionType;
import it.geosolutions.imageio.compression.Compressor;
import it.geosolutions.imageio.compression.CompressorSpi;
import it.geosolutions.imageio.compression.DecompressorSpi;
import it.geosolutions.imageio.compression.libdeflate.LibDeflateCompressor;
import it.geosolutions.imageio.compression.libdeflate.LibDeflateCompressorSpi;
import it.geosolutions.imageio.compression.libdeflate.LibDeflateDecompressorSpi;
import it.geosolutions.imageio.compression.zipdeflate.ZipDeflateCompressor;
import it.geosolutions.imageio.plugins.tiff.BaselineTIFFTagSet;
import it.geosolutions.imageio.plugins.tiff.TIFFField;
import it.geosolutions.imageio.plugins.tiff.TIFFImageWriteParam;
import it.geosolutions.imageioimpl.plugins.tiff.TIFFImageMetadata;
import it.geosolutions.imageioimpl.plugins.tiff.TIFFImageReader;
import it.geosolutions.imageioimpl.plugins.tiff.TIFFImageReaderSpi;
import it.geosolutions.imageioimpl.plugins.tiff.TIFFImageWriter;
import it.geosolutions.imageioimpl.plugins.tiff.TIFFImageWriterSpi;
import java.awt.image.BufferedImage;
import java.awt.image.Raster;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import javax.imageio.IIOImage;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.ImageWriteParam;
import javax.imageio.stream.FileImageInputStream;
import javax.imageio.stream.FileImageOutputStream;

/**
 * Times tiled deflate TIFF reads and writes with the JDK and the libdeflate codecs, one thread. Not a test: run the
 * main method with the files to read, and a scratch directory for the written files, as arguments.
 */
public class TIFFDeflateBenchmark {

    private static final int READ_WARMUP = 2;

    private static final int READ_ROUNDS = 5;

    private static final int WRITE_WARMUP = 1;

    private static final int WRITE_ROUNDS = 3;

    private static final int TILE_SIZE = 512;

    /** Quality giving deflate level 2: TIFFDeflater uses level 1 + 8 * quality, truncated. */
    private static final float LEVEL_2_QUALITY = 0.125f;

    interface Task {
        long run() throws Exception;
    }

    /** Arguments: scratch directory, then the TIFF files to read. The first file of each pair is also written. */
    public static void main(String[] args) throws Exception {
        File scratch = new File(args[0]);
        boolean skipReads = Boolean.getBoolean("skipReads");
        boolean skipWrites = Boolean.getBoolean("skipWrites");
        boolean level2Only = Boolean.getBoolean("level2Only");
        if (Boolean.getBoolean("levels")) {
            printLevels(scratch, Arrays.copyOfRange(args, 1, args.length));
            return;
        }
        System.out.println("read                          codec       ms/tile   MP/s");
        for (int i = 1; i < args.length && !skipReads; i++) {
            File file = new File(args[i]);
            for (boolean libdeflate : new boolean[] {false, true}) {
                select(libdeflate);
                printRead(file, libdeflate);
            }
        }

        System.out.println("write                         codec       level  predictor  ms/tile  bytes");
        for (int i = 1; i < args.length && !skipWrites; i += 2) {
            File file = new File(args[i]);
            BufferedImage image = read(file);
            boolean eightBit = image.getSampleModel().getSampleSize(0) == 8;
            for (float quality :
                    level2Only ? new float[] {LEVEL_2_QUALITY} : new float[] {defaultQuality(), LEVEL_2_QUALITY}) {
                for (int predictor : eightBit ? new int[] {1, 2} : new int[] {1}) {
                    for (boolean libdeflate : new boolean[] {false, true}) {
                        select(libdeflate);
                        printWrite(
                                file.getName(),
                                image,
                                new File(scratch, "written.tif"),
                                quality,
                                predictor,
                                libdeflate);
                    }
                }
            }
        }
    }

    /**
     * Writes each file at each deflate level, libdeflate with its maximum level raised to 12, the JDK at 2, 6 and 9.
     * TIFFImageWriter reaches level 9 at most, so levels 9 and 12 are also timed by compressing the same tiles
     * directly.
     */
    private static void printLevels(File scratch, String[] files) throws Exception {
        for (CompressorSpi spi : compressorSpis()) {
            if (spi instanceof LibDeflateCompressorSpi) {
                ((LibDeflateCompressorSpi) spi).setMaxLevel(12);
            }
        }
        System.out.println("write                         codec       level  predictor  ms/tile  bytes");
        for (String name : files) {
            File file = new File(name);
            BufferedImage image = read(file);
            boolean eightBit = image.getSampleModel().getSampleSize(0) == 8;
            for (int predictor : eightBit ? new int[] {1, 2} : new int[] {1}) {
                for (int level : new int[] {1, 2, 3, 4, 6, 8, 9}) {
                    select(true);
                    printWrite(
                            file.getName(), image, new File(scratch, "written.tif"), (level - 1) / 8f, predictor, true);
                }
                for (int level : new int[] {2, 6, 9}) {
                    select(false);
                    printWrite(
                            file.getName(),
                            image,
                            new File(scratch, "written.tif"),
                            (level - 1) / 8f,
                            predictor,
                            false);
                }
                List<byte[]> tiles = tileBytes(image, predictor);
                for (int level : new int[] {9, 12}) {
                    printDirect(file.getName(), tiles, new LibDeflateCompressor(level), level, predictor);
                }
                printDirect(file.getName(), tiles, new ZipDeflateCompressor(9), 9, predictor);
            }
        }
    }

    private static void printDirect(String name, List<byte[]> tiles, Compressor compressor, int level, int predictor)
            throws Exception {
        byte[] out = new byte[2 * tiles.get(0).length + 64];
        Task compress = () -> {
            long total = 0;
            for (byte[] tile : tiles) {
                compressor.setInput(tile);
                compressor.finish();
                total += compressor.compress(out, 0, tile.length, 0, out.length);
            }
            return total;
        };
        double millis = medianMillis(compress, WRITE_WARMUP, WRITE_ROUNDS);
        long bytes = compress.run();
        compressor.done();
        System.out.printf(
                "%-29s %-11s %5d  %9d  %7.2f  %d (%s, direct)%n",
                name,
                compressor instanceof LibDeflateCompressor ? "libdeflate" : "jdk",
                level,
                predictor,
                millis / tiles.size(),
                bytes,
                compressor.getClass().getSimpleName());
    }

    /**
     * The bytes TIFFDeflater compresses for each full tile: samples in big endian order, differenced for predictor 2.
     */
    private static List<byte[]> tileBytes(BufferedImage image, int predictor) {
        Raster raster = image.getRaster();
        int bands = raster.getNumBands();
        int bytesPerSample = raster.getSampleModel().getSampleSize(0) / 8;
        List<byte[]> tiles = new ArrayList<>();
        for (int y = 0; y + TILE_SIZE <= image.getHeight(); y += TILE_SIZE) {
            for (int x = 0; x + TILE_SIZE <= image.getWidth(); x += TILE_SIZE) {
                ByteBuffer tile = ByteBuffer.allocate(TILE_SIZE * TILE_SIZE * bands * bytesPerSample);
                for (int row = y; row < y + TILE_SIZE; row++) {
                    for (int col = x; col < x + TILE_SIZE; col++) {
                        for (int band = 0; band < bands; band++) {
                            if (bytesPerSample == 1) {
                                tile.put((byte) raster.getSample(col, row, band));
                            } else {
                                tile.putFloat(raster.getSampleFloat(col, row, band));
                            }
                        }
                    }
                }
                byte[] bytes = tile.array();
                if (predictor == 2) {
                    int rowBytes = TILE_SIZE * bands;
                    for (int start = 0; start < bytes.length; start += rowBytes) {
                        for (int j = rowBytes - 1; j >= bands; j--) {
                            bytes[start + j] -= bytes[start + j - bands];
                        }
                    }
                }
                tiles.add(bytes);
            }
        }
        return tiles;
    }

    private static List<CompressorSpi> compressorSpis() {
        List<CompressorSpi> compressors = new ArrayList<>();
        CompressionRegistry.getDefaultInstance()
                .getSPIs(CompressorSpi.class, true)
                .forEachRemaining(compressors::add);
        return compressors;
    }

    private static float defaultQuality() {
        ImageWriteParam param = new TIFFImageWriteParam(Locale.ROOT);
        param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        param.setCompressionType("Deflate");
        return param.getCompressionQuality();
    }

    private static void printRead(File file, boolean libdeflate) throws Exception {
        TIFFImageReader reader = (TIFFImageReader) new TIFFImageReaderSpi().createReaderInstance();
        try (FileImageInputStream in = new FileImageInputStream(file)) {
            reader.setInput(in);
            int tilesAcross = (reader.getWidth(0) + TILE_SIZE - 1) / TILE_SIZE;
            int tilesDown = (reader.getHeight(0) + TILE_SIZE - 1) / TILE_SIZE;
            int tiles = tilesAcross * tilesDown;
            Task readAll = () -> {
                long sum = 0;
                for (int ty = 0; ty < tilesDown; ty++) {
                    for (int tx = 0; tx < tilesAcross; tx++) {
                        sum += reader.readTile(0, tx, ty).getWidth();
                    }
                }
                return sum;
            };
            double millis = medianMillis(readAll, READ_WARMUP, READ_ROUNDS);
            double megapixels = (double) reader.getWidth(0) * reader.getHeight(0) / 1e6;
            System.out.printf(
                    "%-29s %-11s %7.2f %6.1f%n",
                    file.getName(), codec(libdeflate), millis / tiles, megapixels / (millis / 1000));
        } finally {
            reader.dispose();
        }
    }

    private static void printWrite(
            String name, BufferedImage image, File target, float quality, int predictor, boolean libdeflate)
            throws Exception {
        int tiles =
                ((image.getWidth() + TILE_SIZE - 1) / TILE_SIZE) * ((image.getHeight() + TILE_SIZE - 1) / TILE_SIZE);
        Task write = () -> {
            write(image, target, quality, predictor);
            return target.length();
        };
        double millis = medianMillis(write, WRITE_WARMUP, WRITE_ROUNDS);
        int level = (int) (1 + 8 * quality);
        String used = CompressionFinder.getCompressor(level, CompressionType.DEFLATE)
                .getClass()
                .getSimpleName();
        System.out.printf(
                "%-29s %-11s %5d  %9d  %7.2f  %d (%s)%n",
                name, codec(libdeflate), level, predictor, millis / tiles, target.length(), used);
    }

    private static String codec(boolean libdeflate) {
        return libdeflate ? "libdeflate" : "jdk";
    }

    private static double medianMillis(Task task, int warmup, int rounds) throws Exception {
        long sink = 0;
        for (int i = 0; i < warmup; i++) {
            sink += task.run();
        }
        double[] times = new double[rounds];
        for (int i = 0; i < rounds; i++) {
            long start = System.nanoTime();
            sink += task.run();
            times[i] = (System.nanoTime() - start) / 1e6;
        }
        if (sink == 42) {
            System.out.println();
        }
        Arrays.sort(times);
        return times[rounds / 2];
    }

    private static BufferedImage read(File file) throws IOException {
        TIFFImageReader reader = (TIFFImageReader) new TIFFImageReaderSpi().createReaderInstance();
        try (FileImageInputStream in = new FileImageInputStream(file)) {
            reader.setInput(in);
            return reader.read(0);
        } finally {
            reader.dispose();
        }
    }

    private static void write(BufferedImage image, File file, float quality, int predictor) throws IOException {
        file.delete();
        TIFFImageWriter writer = (TIFFImageWriter) new TIFFImageWriterSpi().createWriterInstance();
        ImageWriteParam param = new TIFFImageWriteParam(Locale.ROOT);
        param.setTilingMode(ImageWriteParam.MODE_EXPLICIT);
        param.setTiling(TILE_SIZE, TILE_SIZE, 0, 0);
        param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
        param.setCompressionType("Deflate");
        param.setCompressionQuality(quality);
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

    /** Puts the libdeflate SPIs first or last, for compression and decompression. */
    private static void select(boolean libdeflate) {
        int priority = libdeflate ? 1000 : 1;
        CompressionRegistry registry = CompressionRegistry.getDefaultInstance();
        List<CompressorSpi> compressors = new ArrayList<>();
        registry.getSPIs(CompressorSpi.class, true).forEachRemaining(compressors::add);
        for (CompressorSpi spi : compressors) {
            if (spi instanceof LibDeflateCompressorSpi) {
                ((LibDeflateCompressorSpi) spi).setPriority(priority);
                ((LibDeflateCompressorSpi) spi).onRegistration(registry, CompressorSpi.class);
            }
        }
        List<DecompressorSpi> decompressors = new ArrayList<>();
        registry.getSPIs(DecompressorSpi.class, true).forEachRemaining(decompressors::add);
        for (DecompressorSpi spi : decompressors) {
            if (spi instanceof LibDeflateDecompressorSpi) {
                ((LibDeflateDecompressorSpi) spi).setPriority(priority);
                ((LibDeflateDecompressorSpi) spi).onRegistration(registry, DecompressorSpi.class);
            }
        }
    }
}
