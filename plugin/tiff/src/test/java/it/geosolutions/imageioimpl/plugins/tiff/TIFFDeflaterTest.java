/*
 *    ImageI/O-Ext - OpenSource Java Image translation Library
 *    http://www.geo-solutions.it/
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
 * EXPRESS OR IMPLIED WARRANTIES ARE DISCLAIMED. IN NO EVENT SHALL GeoSolutions
 * BE LIABLE FOR ANY DIRECT, INDIRECT, INCIDENTAL, SPECIAL, EXEMPLARY, OR
 * CONSEQUENTIAL DAMAGES HOWEVER CAUSED AND ON ANY THEORY OF LIABILITY ARISING
 * IN ANY WAY OUT OF THE USE OF THIS SOFTWARE.
 */
package it.geosolutions.imageioimpl.plugins.tiff;

import static org.junit.Assert.assertTrue;
import static org.junit.Assume.assumeTrue;

import com.fulcrumgenomics.jlibdeflate.LibdeflateCompressor;
import it.geosolutions.imageio.compression.libdeflate.LibDeflateCompressorSpi;
import org.junit.Test;

public class TIFFDeflaterTest {

    /** The output buffer of the encoder holds the worst case libdeflate reports. */
    @Test
    public void testBufferBoundCoversLibdeflate() {
        assumeTrue("libdeflate is not available", new LibDeflateCompressorSpi().isEnabled());
        for (int level : new int[] {1, 6, 12}) {
            try (LibdeflateCompressor compressor = new LibdeflateCompressor(level)) {
                for (int size : new int[] {0, 1, 4999, 5000, 12_288, 65_536, 196_608, 786_432, 3_145_728}) {
                    int bound = compressor.zlibCompressBound(size);
                    int buffer = TIFFDeflater.maxCompressedSize(size);
                    assertTrue(
                            "level " + level + " size " + size + " bound " + bound + " buffer " + buffer,
                            buffer >= bound);
                }
            }
        }
    }
}
