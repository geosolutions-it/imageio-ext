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

import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.lang.management.BufferPoolMXBean;
import java.lang.management.ManagementFactory;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.Stream;
import javax.imageio.ImageIO;
import javax.management.ObjectName;

/**
 * Measures the resident memory of concurrent PNG encoding and decoding. Half the threads encode a 1024 x 1024 RGBA
 * mosaic of the tiles, half decode the tiles with PNGRowReader and PNGReader. Not run by the build:
 *
 * <pre>
 * java -Xms2g -Xmx2g -XX:NativeMemoryTracking=summary [-Dit.geosolutions.imageio.libdeflate=false] \
 *     PNGMemoryLoad tileDirectory [threads] [seconds]
 * </pre>
 */
public class PNGMemoryLoad {

    public static void main(String[] args) throws Exception {
        List<byte[]> tiles = readTiles(Paths.get(args[0]));
        int threads = args.length > 1 ? Integer.parseInt(args[1]) : 24;
        long seconds = args.length > 2 ? Long.parseLong(args[2]) : 180;
        BufferedImage mosaic = buildMosaic(tiles);
        System.out.printf(
                "tiles=%d, libdeflate=%b, threads=%d, seconds=%d%n",
                tiles.size(), Libdeflate.AVAILABLE, threads, seconds);

        AtomicLong encoded = new AtomicLong();
        AtomicLong decoded = new AtomicLong();
        long end = System.nanoTime() + seconds * 1_000_000_000L;
        List<Thread> workers = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            boolean encoder = i % 2 == 0;
            Thread worker = new Thread(() -> {
                try {
                    while (System.nanoTime() < end) {
                        if (encoder) {
                            ByteArrayOutputStream out = new ByteArrayOutputStream();
                            new PNGWriter().writePNG(mosaic, out, 0.75f, FilterType.FILTER_DEFAULT);
                            encoded.incrementAndGet();
                        } else {
                            for (byte[] tile : tiles) {
                                decodeRows(tile);
                                PNGReader.read(new ByteArrayInputStream(tile));
                            }
                            decoded.addAndGet(2L * tiles.size());
                        }
                    }
                } catch (Exception e) {
                    throw new IllegalStateException(e);
                }
            });
            worker.start();
            workers.add(worker);
        }
        for (Thread worker : workers) {
            worker.join();
        }
        System.out.printf(
                "encode ops/s=%.1f, decode ops/s=%.0f%n",
                encoded.get() / (double) seconds, decoded.get() / (double) seconds);
        System.out.println("peak resident: " + status("VmHWM") + ", resident at end: " + status("VmRSS"));
        printDirectBuffers();
        System.out.println(nativeMemorySummary());
        Thread.sleep(30_000);
        System.out.println("resident 30 s after the load: " + status("VmRSS"));
    }

    private static void decodeRows(byte[] tile) throws Exception {
        try (PNGRowReader reader = new PNGRowReader(new ByteArrayInputStream(tile))) {
            byte[] row = new byte[reader.getBytesPerRow()];
            for (int y = 0; y < reader.getHeight(); y++) {
                reader.readRow(row, 0);
            }
        }
    }

    private static List<byte[]> readTiles(Path directory) throws Exception {
        List<byte[]> tiles = new ArrayList<>();
        try (Stream<Path> files = Files.walk(directory)) {
            for (Path png : (Iterable<Path>)
                    files.filter(p -> p.toString().endsWith(".png")).sorted()::iterator) {
                tiles.add(Files.readAllBytes(png));
            }
        }
        return tiles;
    }

    private static BufferedImage buildMosaic(List<byte[]> tiles) throws Exception {
        BufferedImage mosaic = new BufferedImage(1024, 1024, BufferedImage.TYPE_4BYTE_ABGR);
        Graphics2D graphics = mosaic.createGraphics();
        for (int i = 0; i < 16; i++) {
            BufferedImage tile = ImageIO.read(new ByteArrayInputStream(tiles.get(i % tiles.size())));
            graphics.drawImage(tile, (i % 4) * 256, (i / 4) * 256, null);
        }
        graphics.dispose();
        return mosaic;
    }

    private static String status(String key) throws Exception {
        for (String line : Files.readAllLines(Paths.get("/proc/self/status"))) {
            if (line.startsWith(key + ":")) {
                return line.substring(key.length() + 1).trim();
            }
        }
        return "unknown";
    }

    private static void printDirectBuffers() {
        for (BufferPoolMXBean pool : ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class)) {
            System.out.printf(
                    "buffer pool %s: count=%d, memoryUsed=%d%n", pool.getName(), pool.getCount(), pool.getMemoryUsed());
        }
    }

    private static String nativeMemorySummary() throws Exception {
        return (String) ManagementFactory.getPlatformMBeanServer()
                .invoke(
                        new ObjectName("com.sun.management:type=DiagnosticCommand"),
                        "vmNativeMemory",
                        new Object[] {new String[] {"summary", "scale=MB"}},
                        new String[] {String[].class.getName()});
    }
}
