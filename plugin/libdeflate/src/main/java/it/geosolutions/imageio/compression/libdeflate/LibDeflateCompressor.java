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

import com.fulcrumgenomics.jlibdeflate.LibdeflateCompressor;
import it.geosolutions.imageio.compression.Compressor;

/**
 * Compressor based on libdeflate, producing one zlib stream per {@link #compress} call. Holds one native compressor,
 * freed by {@link #done()}. Not thread safe.
 */
public class LibDeflateCompressor implements Compressor {

    private final int deflateLevel;

    private LibdeflateCompressor compressor;

    private byte[] srcData;

    public LibDeflateCompressor(int deflateLevel) {
        this.deflateLevel = deflateLevel;
    }

    @Override
    public void setInput(byte[] srcData) {
        this.srcData = srcData;
    }

    @Override
    public int compress(byte[] destData, int srcOffset, int srcLength, int destOffset, int destLength) {
        if (compressor == null) {
            compressor = new LibdeflateCompressor(deflateLevel);
        }
        return compressor.zlibCompress(srcData, srcOffset, srcLength, destData, destOffset, destLength);
    }

    @Override
    public void done() {
        if (compressor != null) {
            compressor.close();
            compressor = null;
        }
    }
}
