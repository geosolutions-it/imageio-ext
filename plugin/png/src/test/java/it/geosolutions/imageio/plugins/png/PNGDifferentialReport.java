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

import it.geosolutions.imageio.plugins.png.PNGRowReaderDifferentialTest.Outcome;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Runs the comparison of {@link PNGRowReaderDifferentialTest} on every PNG file under each directory given as argument,
 * on both inflate paths, and prints the counts per directory and every file where the decoders differ. Not a test.
 */
public class PNGDifferentialReport {

    public static void main(String[] args) throws Exception {
        for (String directory : args) {
            List<Path> files = findFiles(Paths.get(directory));
            Map<Outcome, Integer> counts = new EnumMap<>(Outcome.class);
            List<String> differences = new ArrayList<>();
            int notPng = 0;
            int fast = 0;
            int slow = 0;
            List<String> readerDifferences = new ArrayList<>();
            for (Path file : files) {
                byte[] png = Files.readAllBytes(file);
                if (png.length < 8 || !Arrays.equals(Arrays.copyOf(png, 8), ChunkInput.SIGNATURE)) {
                    notPng++;
                    continue;
                }
                Outcome outcome = null;
                for (boolean libdeflate : new boolean[] {true, false}) {
                    try {
                        outcome = PNGRowReaderDifferentialTest.compare(png, libdeflate);
                    } catch (Throwable e) {
                        differences.add(file + " libdeflate=" + libdeflate + ": " + e.getMessage());
                        outcome = null;
                        break;
                    }
                }
                if (outcome != null) {
                    counts.merge(outcome, 1, Integer::sum);
                }
                try {
                    for (boolean libdeflate : new boolean[] {true, false}) {
                        PNGReaderTest.assertSameAsImageIO(png, libdeflate);
                    }
                    if (PNGTestSupport.isFastPath(png)) {
                        fast++;
                    } else {
                        slow++;
                    }
                } catch (Throwable e) {
                    readerDifferences.add(file + ": " + e);
                }
            }
            System.out.printf(
                    "%s files=%d notPng=%d equal=%d interlaced=%d allFailed=%d crcIgnored=%d different=%d%n",
                    directory,
                    files.size(),
                    notPng,
                    counts.getOrDefault(Outcome.EQUAL, 0),
                    counts.getOrDefault(Outcome.INTERLACED, 0),
                    counts.getOrDefault(Outcome.ALL_FAILED, 0),
                    counts.getOrDefault(Outcome.CRC_IGNORED, 0),
                    differences.size());
            differences.forEach(d -> System.out.println("  " + d));
            System.out.printf(
                    "  PNGReader same as ImageIO: fastPath=%d slowPath=%d different=%d%n",
                    fast, slow, readerDifferences.size());
            readerDifferences.forEach(d -> System.out.println("  " + d));
        }
    }

    /** PNG files under src/test and src/main/resources, or every PNG file when the directory has neither. */
    private static List<Path> findFiles(Path directory) throws IOException {
        try (Stream<Path> paths = Files.walk(directory)) {
            List<Path> all = paths.filter(p -> p.toString().endsWith(".png"))
                    .filter(p -> !p.toString().contains("/target/"))
                    .sorted()
                    .collect(Collectors.toList());
            List<Path> sources = all.stream()
                    .filter(p ->
                            p.toString().contains("/src/test/") || p.toString().contains("/src/main/resources/"))
                    .collect(Collectors.toList());
            return sources.isEmpty() ? all : sources;
        }
    }
}
