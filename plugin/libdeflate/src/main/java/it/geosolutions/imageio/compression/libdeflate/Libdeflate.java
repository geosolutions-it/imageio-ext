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
package it.geosolutions.imageio.compression.libdeflate;

import com.fulcrumgenomics.jlibdeflate.LibdeflateDecompressor;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Tells whether the libdeflate native library can be used, decided once per JVM. */
final class Libdeflate {

    private static final Logger LOGGER = Logger.getLogger(Libdeflate.class.getName());

    /**
     * System property that turns libdeflate off when set to {@code false}. The PNG plugin reads the same property with
     * its own copy of this check.
     */
    static final String ENABLED_PROPERTY = "it.geosolutions.imageio.libdeflate";

    static final boolean AVAILABLE = checkAvailable();

    private Libdeflate() {}

    private static boolean checkAvailable() {
        if ("false".equalsIgnoreCase(System.getProperty(ENABLED_PROPERTY))) {
            return false;
        }
        // the native loader fails with a LinkageError, or a RuntimeException when it cannot extract the library
        try (LibdeflateDecompressor decompressor = new LibdeflateDecompressor()) {
            return true;
        } catch (LinkageError | RuntimeException e) {
            LOGGER.info("libdeflate native library cannot be loaded, using java.util.zip, cause=" + e);
            LOGGER.log(Level.FINE, "libdeflate native library load failure", e);
            return false;
        }
    }
}
