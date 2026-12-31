/*
 *    ImageI/O-Ext - OpenSource Java Image translation Library
 *    https://www.geosolutionsgroup.com/
 *    https://github.com/geosolutions-it/imageio-ext
 *    (C) 2022, GeoSolutions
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
import it.geosolutions.imageio.compression.Decompressor;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;

/** Decompressor based on libdeflate, accepting the same zlib streams as the java.util.zip one. Not thread safe. */
public class LibDeflateDecompressor implements Decompressor {

    private byte[] srcData;

    @Override
    public void setInput(byte[] srcData) {
        this.srcData = srcData;
    }

    @Override
    public void decompress(byte[] buffer, int offset, int maxUncompressedSize) throws DataFormatException {
        // a native decompressor per call costs about 0.15 microseconds and needs no release outside this method
        try (LibdeflateDecompressor decompressor = new LibdeflateDecompressor()) {
            decompressor.zlibDecompressEx(srcData, 0, srcData.length, buffer, offset, maxUncompressedSize);
        } catch (RuntimeException e) {
            // libdeflate refuses truncated streams and streams longer than maxUncompressedSize,
            // the java.util.zip decompressor returns what it can: decode those as it does
            inflate(buffer, offset, maxUncompressedSize);
        }
    }

    private void inflate(byte[] buffer, int offset, int maxUncompressedSize) throws DataFormatException {
        Inflater inflater = new Inflater();
        try {
            inflater.setInput(srcData);
            inflater.inflate(buffer, offset, maxUncompressedSize);
        } catch (DataFormatException e) {
            DataFormatException failure = new DataFormatException("Cannot inflate deflate data, compressed="
                    + srcData.length + ", maxUncompressedSize=" + maxUncompressedSize + ": " + e.getMessage());
            failure.initCause(e);
            throw failure;
        } finally {
            inflater.end();
        }
    }

    @Override
    public void done() {
        srcData = null;
    }
}
