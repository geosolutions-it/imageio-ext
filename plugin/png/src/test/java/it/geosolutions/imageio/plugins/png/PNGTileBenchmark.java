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

import ar.com.hjg.pngj.IImageLine;
import ar.com.hjg.pngj.ImageInfo;
import ar.com.hjg.pngj.PngReaderByte;
import ar.com.hjg.pngj.PngWriter;
import ar.com.hjg.pngj.chunks.PngChunkPLTE;
import it.geosolutions.imageio.plugins.png.scanline.ScanlineProvider;
import it.geosolutions.imageio.plugins.png.scanline.ScanlineProviderFactory;
import java.awt.AlphaComposite;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.awt.image.IndexColorModel;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.imageio.ImageIO;

/**
 * Times PNG tile decoding and the encoding of a tile mosaic, one thread, PNGJ against the libdeflate and JDK paths. Not
 * a test: run the main method with a directory of PNG tiles as argument, then optionally single tiles to time alone.
 */
public class PNGTileBenchmark {

    private static final int WARMUP_ROUNDS = 5;

    private static final int ROUNDS = 9;

    private static final int ENCODES_PER_ROUND = 20;

    private static final int MOSAIC_WIDTH = 1400;

    private static final int MOSAIC_HEIGHT = 908;

    private static final float QUALITY = 0.75f;

    interface Task {
        long run() throws Exception;
    }

    public static void main(String[] args) throws Exception {
        List<byte[]> tiles = readTiles(Paths.get(args[0]));
        System.out.printf("tiles=%d, libdeflate=%b%n", tiles.size(), Libdeflate.AVAILABLE);

        // decoding, milliseconds per tile
        System.out.println("decode                     ms/tile");
        printDecode("PNGJ PngReaderByte", tiles, PNGTileBenchmark::decodePNGJ);
        printDecode("PNGRowReader libdeflate", tiles, png -> decodeRowReader(png, true));
        printDecode("PNGRowReader JDK", tiles, png -> decodeRowReader(png, false));
        printDecode("ImageIO.read", tiles, PNGTileBenchmark::decodeImageIO);
        printDecode("PNGReader libdeflate", tiles, png -> decodeReader(png, true));
        printDecode("PNGReader JDK", tiles, png -> decodeReader(png, false));

        // encoding of a mosaic of the tiles
        BufferedImage mosaic = buildMosaic(tiles);
        System.out.println("encode 1400x908 level 2    ms      bytes");
        for (FilterType filter : new FilterType[] {FilterType.FILTER_NONE, FilterType.FILTER_SUB}) {
            printEncode("PNGJ 2.0.1 " + filter, () -> encodePNGJ(mosaic, filter));
            printEncode("PNGWriter libdeflate " + filter, () -> encode(mosaic, filter, true));
            printEncode("PNGWriter JDK " + filter, () -> encode(mosaic, filter, false));
        }

        benchmarkFilters(tiles);

        // single tiles, at the levels GeoServer WMS (2) and GeoWebCache (7) ask for
        for (int i = 1; i < args.length; i++) {
            benchmarkTile(Paths.get(args[i]));
        }
    }

    /**
     * Times PNGReader decode and PNGWriter encode of the tiles as RGBA and as RGB, written with each filter. These are
     * the cases the rules for fast loops in {@link FilterType} refer to.
     */
    private static void benchmarkFilters(List<byte[]> tiles) throws Exception {
        System.out.println("filtered tiles, level 2        ms/tile");
        for (int type : new int[] {BufferedImage.TYPE_4BYTE_ABGR, BufferedImage.TYPE_3BYTE_BGR}) {
            String kind = type == BufferedImage.TYPE_4BYTE_ABGR ? "RGBA" : "RGB";
            List<BufferedImage> images = new ArrayList<>();
            for (byte[] png : tiles) {
                images.add(convert(ImageIO.read(new ByteArrayInputStream(png)), type));
            }
            for (FilterType filter : FilterType.values()) {
                if (filter == FilterType.FILTER_DEFAULT) {
                    continue;
                }
                List<byte[]> pngs = new ArrayList<>();
                for (BufferedImage image : images) {
                    pngs.add(write(image, filter));
                }
                printPerTile(kind + " " + filter + " decode", pngs.size(), () -> {
                    long sum = 0;
                    for (byte[] png : pngs) {
                        sum += PNGReader.read(new ByteArrayInputStream(png)).getWidth();
                    }
                    return sum;
                });
                printPerTile(kind + " " + filter + " encode", images.size(), () -> {
                    long sum = 0;
                    for (BufferedImage image : images) {
                        sum += encode(image, filter, Libdeflate.AVAILABLE);
                    }
                    return sum;
                });
            }
        }
    }

    private static BufferedImage convert(BufferedImage image, int type) {
        BufferedImage result = new BufferedImage(image.getWidth(), image.getHeight(), type);
        Graphics2D graphics = result.createGraphics();
        graphics.drawImage(image, 0, 0, null);
        graphics.dispose();
        return result;
    }

    private static byte[] write(BufferedImage image, FilterType filter) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new PNGWriter(Libdeflate.AVAILABLE).writePNG(image, out, QUALITY, filter);
        return out.toByteArray();
    }

    private static void printPerTile(String name, int tiles, Task allTiles) throws Exception {
        System.out.printf("%-30s %.4f%n", name, medianMillis(allTiles) / tiles);
    }

    private static final int TILE_THREADS = 8;

    private static final int TILE_CALLS = 400;

    private static void benchmarkTile(Path file) throws Exception {
        byte[] png = Files.readAllBytes(file);
        BufferedImage tile = ImageIO.read(new ByteArrayInputStream(png));
        System.out.printf(
                "%ntile %s, %s%n",
                file.getFileName(), tile.getColorModel().getClass().getSimpleName());
        System.out.printf("%-30s %9s %9s %9s%n", "us per call", "1 thread", "8 threads", "bytes");
        printTile("PNGReader libdeflate", () -> decodeReader(png, true));
        printTile("PNGReader JDK", () -> decodeReader(png, false));
        // GeoWebCache encodes tiles with no filter
        FilterType filter = FilterType.FILTER_NONE;
        for (int level : new int[] {2, 7}) {
            float quality = 1f - level / 9f;
            System.out.printf("encode level %d%n", level);
            printTile("PNGJ 2.0.1", () -> encodePNGJ(tile, filter, quality));
            printTile("PNGWriter libdeflate", () -> encode(tile, filter, quality, true));
            printTile("PNGWriter JDK", () -> encode(tile, filter, quality, false));
        }
    }

    /** Prints microseconds per call on one thread, and per call per thread with 8 threads calling at once. */
    private static void printTile(String name, Task call) throws Exception {
        long size = call.run();
        Task oneThread = () -> {
            long sink = 0;
            for (int i = 0; i < TILE_CALLS; i++) {
                sink += call.run();
            }
            return sink;
        };
        ExecutorService executor = Executors.newFixedThreadPool(TILE_THREADS);
        try {
            Task threads = () -> {
                List<Future<Long>> futures = new ArrayList<>();
                for (int t = 0; t < TILE_THREADS; t++) {
                    futures.add(executor.submit(oneThread::run));
                }
                long sink = 0;
                for (Future<Long> f : futures) {
                    sink += f.get();
                }
                return sink;
            };
            double single = medianMillis(oneThread) * 1000 / TILE_CALLS;
            double parallel = medianMillis(threads) * 1000 / TILE_CALLS;
            System.out.printf("%-30s %9.1f %9.1f %9d%n", name, single, parallel, size);
        } finally {
            executor.shutdown();
        }
    }

    private static List<byte[]> readTiles(Path directory) throws IOException {
        try (Stream<Path> files = Files.walk(directory)) {
            List<Path> pngs =
                    files.filter(p -> p.toString().endsWith(".png")).sorted().collect(Collectors.toList());
            List<byte[]> tiles = new ArrayList<>();
            for (Path png : pngs) {
                tiles.add(Files.readAllBytes(png));
            }
            return tiles;
        }
    }

    interface Decoder {
        long decode(byte[] png) throws Exception;
    }

    private static void printDecode(String name, List<byte[]> tiles, Decoder decoder) throws Exception {
        Task allTiles = () -> {
            long checksum = 0;
            for (byte[] png : tiles) {
                checksum += decoder.decode(png);
            }
            return checksum;
        };
        double median = medianMillis(allTiles) / tiles.size();
        System.out.printf("%-26s %.4f%n", name, median);
    }

    private static void printEncode(String name, Task encode) throws Exception {
        long size = encode.run();
        Task encodes = () -> {
            long total = 0;
            for (int i = 0; i < ENCODES_PER_ROUND; i++) {
                total += encode.run();
            }
            return total;
        };
        double median = medianMillis(encodes) / ENCODES_PER_ROUND;
        System.out.printf("%-30s %7.2f %9d%n", name, median, size);
    }

    /** Returns the median wall time of a round in milliseconds, after warm up. */
    private static double medianMillis(Task task) throws Exception {
        long sink = 0;
        for (int i = 0; i < WARMUP_ROUNDS; i++) {
            sink += task.run();
        }
        double[] times = new double[ROUNDS];
        for (int i = 0; i < ROUNDS; i++) {
            long start = System.nanoTime();
            sink += task.run();
            times[i] = (System.nanoTime() - start) / 1e6;
        }
        if (sink == 42) {
            System.out.println();
        }
        Arrays.sort(times);
        return times[ROUNDS / 2];
    }

    private static long decodePNGJ(byte[] png) {
        PngReaderByte reader = new PngReaderByte(new ByteArrayInputStream(png));
        try {
            reader.setCrcCheckDisabled();
            long sum = 0;
            while (reader.hasMoreRows()) {
                sum += reader.readRowByte().getScanlineByte()[0];
            }
            return sum;
        } finally {
            reader.close();
        }
    }

    private static long decodeImageIO(byte[] png) throws Exception {
        return ImageIO.read(new ByteArrayInputStream(png)).getWidth();
    }

    private static long decodeReader(byte[] png, boolean libdeflate) throws Exception {
        return PNGReader.read(new ByteArrayInputStream(png), libdeflate).getWidth();
    }

    private static long decodeRowReader(byte[] png, boolean libdeflate) throws IOException {
        try (PNGRowReader reader = new PNGRowReader(new ByteArrayInputStream(png), libdeflate)) {
            byte[] row = new byte[reader.getBytesPerRow()];
            long sum = 0;
            for (int y = 0; y < reader.getHeight(); y++) {
                reader.readRow(row, 0);
                sum += row[0];
            }
            return sum;
        }
    }

    private static BufferedImage buildMosaic(List<byte[]> tiles) throws IOException {
        BufferedImage mosaic = new BufferedImage(MOSAIC_WIDTH, MOSAIC_HEIGHT, BufferedImage.TYPE_4BYTE_ABGR);
        Graphics2D graphics = mosaic.createGraphics();
        graphics.setComposite(AlphaComposite.Src);
        int tile = 0;
        for (int y = 0; y < MOSAIC_HEIGHT; y += 256) {
            for (int x = 0; x < MOSAIC_WIDTH; x += 256) {
                BufferedImage image = ImageIO.read(new ByteArrayInputStream(tiles.get(tile++ % tiles.size())));
                graphics.drawImage(image, x, y, null);
            }
        }
        graphics.dispose();
        return mosaic;
    }

    private static long encode(BufferedImage image, FilterType filter, boolean libdeflate) throws Exception {
        return encode(image, filter, QUALITY, libdeflate);
    }

    private static long encode(BufferedImage image, FilterType filter, float quality, boolean libdeflate)
            throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        new PNGWriter(libdeflate).writePNG(image, out, quality, filter);
        return out.size();
    }

    /** Encodes as PNGWriter did with PNGJ 2.0.1: PNGJ PngWriter fed by the same scanline provider. */
    private static long encodePNGJ(BufferedImage image, FilterType filter) {
        return encodePNGJ(image, filter, QUALITY);
    }

    private static long encodePNGJ(BufferedImage image, FilterType filter, float quality) {
        ScanlineProvider scanlines = ScanlineProviderFactory.getProvider(image);
        IndexColorModel palette =
                image.getColorModel() instanceof IndexColorModel ? (IndexColorModel) image.getColorModel() : null;
        ImageInfo info = palette == null
                ? new ImageInfo(image.getWidth(), image.getHeight(), 8, true)
                : new ImageInfo(image.getWidth(), image.getHeight(), scanlines.getBitDepth(), false, false, true);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        PngWriter writer = new PngWriter((OutputStream) out, info);
        writer.setShouldCloseStream(false);
        if (palette != null) {
            PngChunkPLTE plte = writer.getMetadata().createPLTEChunk();
            plte.setNentries(palette.getMapSize());
            for (int i = 0; i < palette.getMapSize(); i++) {
                plte.setEntry(i, palette.getRed(i), palette.getGreen(i), palette.getBlue(i));
            }
        }
        writer.setCompLevel(Math.round(9 * (1f - quality)));
        writer.setFilterType(ar.com.hjg.pngj.FilterType.getByVal(filter.code()));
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
        return out.size();
    }
}
