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

import static org.hamcrest.CoreMatchers.containsString;
import static org.hamcrest.MatcherAssert.assertThat;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import com.fulcrumgenomics.jlibdeflate.LibdeflateCompressor;
import java.io.File;
import java.io.IOException;
import java.util.Locale;
import java.util.Random;
import javax.imageio.IIOException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

/** Checks the native library load, the system properties and the error handling of {@link Libdeflate}. */
public class LibdeflateTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    /** Fails when libdeflate does not load on a platform the jlibdeflate jar ships a native library for. */
    @Test
    public void testAvailableOnBundledPlatforms() throws IOException {
        assumeTrue(
                "libdeflate is turned off", !"false".equalsIgnoreCase(System.getProperty(Libdeflate.ENABLED_PROPERTY)));
        assumeTrue(
                "the native library is loaded from a chosen directory",
                System.getProperty("jlibdeflate.library.path") == null);
        String os = System.getProperty("os.name").toLowerCase(Locale.ROOT);
        String arch = System.getProperty("os.arch").toLowerCase(Locale.ROOT);
        boolean x86 = arch.equals("amd64") || arch.equals("x86_64");
        boolean arm = arch.equals("aarch64") || arch.equals("arm64");
        boolean bundled = (os.contains("linux") || os.contains("mac")) && (x86 || arm) || os.contains("windows") && x86;
        assumeTrue("the jlibdeflate jar has no native library for os=" + os + ", arch=" + arch, bundled);
        String[] muslLoaders = new File("/lib").list((dir, name) -> name.startsWith("ld-musl"));
        assumeTrue("the bundled library needs glibc", muslLoaders == null || muslLoaders.length == 0);
        // the library is extracted to a temporary file, which the JVM cannot load from a noexec directory
        File file = temp.newFile();
        assumeTrue(
                "the temporary directory does not allow running code", file.setExecutable(true) && file.canExecute());

        assertTrue(Libdeflate.AVAILABLE);
    }

    @Test
    public void testCompressIntoTooSmallArray() {
        assumeTrue("libdeflate native library is not available", Libdeflate.AVAILABLE);
        byte[] data = new byte[1000];
        new Random(1).nextBytes(data);

        try (LibdeflateCompressor compressor = new LibdeflateCompressor(7)) {
            IIOException e = assertThrows(
                    IIOException.class, () -> Libdeflate.compress(compressor, data, data.length, new byte[10]));
            assertThat(e.getMessage(), containsString("dataLength=1000, capacity=10"));
        }
    }

    @Test
    public void testMaxOneCallBytesUnset() {
        assertEquals(8388608, Libdeflate.parseMaxOneCallBytes(null));
    }

    @Test
    public void testMaxOneCallBytesValid() {
        assertEquals(16777216, Libdeflate.parseMaxOneCallBytes("16777216"));
    }

    @Test
    public void testMaxOneCallBytesZero() {
        assertEquals(0, Libdeflate.parseMaxOneCallBytes("0"));
    }

    @Test
    public void testMaxOneCallBytesLargest() {
        assertEquals(1073741823, Libdeflate.parseMaxOneCallBytes("1073741823"));
    }

    @Test
    public void testMaxOneCallBytesNegative() {
        assertMaxOneCallBytesRejected(
                "System property is out of range, name=it.geosolutions.imageio.libdeflate.maxOneCallBytes, value=-1, "
                        + "min=0, max=1073741823",
                "-1");
    }

    @Test
    public void testMaxOneCallBytesTooLarge() {
        assertMaxOneCallBytesRejected(
                "System property is out of range, name=it.geosolutions.imageio.libdeflate.maxOneCallBytes, "
                        + "value=1073741824, min=0, max=1073741823",
                "1073741824");
    }

    @Test
    public void testMaxOneCallBytesNotANumber() {
        assertMaxOneCallBytesRejected(
                "System property is not a number, name=it.geosolutions.imageio.libdeflate.maxOneCallBytes, value=8M",
                "8M");
    }

    private static void assertMaxOneCallBytesRejected(String expectedMessage, String value) {
        IllegalArgumentException e =
                assertThrows(IllegalArgumentException.class, () -> Libdeflate.parseMaxOneCallBytes(value));
        assertEquals(expectedMessage, e.getMessage());
    }
}
