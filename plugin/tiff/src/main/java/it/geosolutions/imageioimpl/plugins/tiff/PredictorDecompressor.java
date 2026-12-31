/*
 *    ImageI/O-Ext - OpenSource Java Image translation Library
 *    http://www.geo-solutions.it/
 *    https://github.com/geosolutions-it/imageio-ext
 *    (C) 2021, GeoSolutions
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
package it.geosolutions.imageioimpl.plugins.tiff;

import it.geosolutions.imageio.plugins.tiff.BaselineTIFFTagSet;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;
import java.nio.ByteOrder;
import javax.imageio.IIOException;

/**
 * Reverses the TIFF predictors on decompressed data. A predictor replaces the samples with differences before the
 * compression, because small, repeated values compress better. Supports horizontal differencing (TIFF 6.0, section 14)
 * and the floating point predictor (Adobe Photoshop TIFF Technical Note 3).
 */
public class PredictorDecompressor {

    // How the decoding works.
    //
    // Horizontal differencing stores each sample minus the one before it in the row. For a single band:
    //
    //   image     10    12    15    15    14
    //   stored    10     2     3     0    -1
    //
    // With more bands, "the one before" is the same band of the previous pixel. All sums are modulo the sample size, so
    // in 8 bits -1 is stored as 255, and 15 + 255 gives 14.
    //
    // Decoding adds each stored value to the decoded sample before it. That sample was decoded the same way, so each
    // one is the sum of all the stored values up to its own:
    //
    //   10  =  10
    //   12  =  10 + 2                 the 10 above, plus 2
    //   15  =  10 + 2 + 3             the 12 above, plus 3
    //   15  =  10 + 2 + 3 + 0
    //   14  =  10 + 2 + 3 + 0 - 1
    //
    // Doing so one sample at a time is slow.
    // The loops for 8 and 16-bit samples add several samples at once, packed in a long, a technique known
    // as SWAR, see https://en.wikipedia.org/wiki/SWAR.
    //
    // Each packed sample has its own group of bits in the long, called a "lane". The following example shows a
    // 64-bit long, with values in hexadecimal (two digits are one byte):
    //
    //   8-bit samples in 8-bit lanes      | 88 | 77 | 66 | 55 | 44 | 33 | 22 | 11 |
    //   16-bit samples in 16-bit lanes    |   8877  |   6655  |   4433  |   2211  |
    //   8-bit samples in 16-bit lanes     | 00   77 | 00   55 | 00   33 | 00   11 |
    //
    // The CPU sees one large number and knows nothing about lanes. A sum that is too large for its lane carries into
    // the next one, and corrupts it. For example, FF + 03 is 102:
    //
    //   8-bit lanes     | 01 | FF | + | 01 | 03 | = | 03 | 02 |    wrong, the left lane should be 01 + 01 = 02
    //   16-bit lanes    | 00   FF | + | 00   03 | = | 01   02 |    the carry stays in the free half of the lane
    //
    // Each loop needs a way to prevent that: addSamples stops the carry with bitwise operations, reverseSingleBand
    // uses lanes twice the sample size (example above), so the carry stays inside its own lane.
    //
    // These methods both explain and implement the technique, best read in this order:
    //
    //   reverseSingleBand     sums up the samples inside a long
    //   addSamples            adds packed samples, with no carry from one to the next
    //   reverseSmallPixels    the same sums for more bands, using addSamples
    //   reverseMediumPixels   covers a pixel with two longs that overlap
    //
    // The packed loops read the array as little endian numbers. The first byte of the array is then the lowest one of
    // the number, and << moves a sample towards the end of the row:
    //
    //   byte[], first byte on the left              | 11 | 22 | 33 | 44 |
    //   same as int, first byte on the right        | 44 | 33 | 22 | 11 |

    // Views that read or write a whole sample at any offset of a byte[], in the native byte order. The JIT turns each
    // access into a single load or store, but only when the handle is a static final constant.
    private static final VarHandle SHORT_VIEW =
            MethodHandles.byteArrayViewVarHandle(short[].class, ByteOrder.nativeOrder());

    private static final VarHandle INT_VIEW =
            MethodHandles.byteArrayViewVarHandle(int[].class, ByteOrder.nativeOrder());

    private static final VarHandle LONG_VIEW =
            MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.nativeOrder());

    // View for the packed loops, little endian on every platform.
    private static final VarHandle LONG_LITTLE_ENDIAN_VIEW =
            MethodHandles.byteArrayViewVarHandle(long[].class, ByteOrder.LITTLE_ENDIAN);

    /** predictor's type */
    private final int predictor;

    private int[] bitsPerSample;
    private int[] sampleFormat;
    private int samplesPerPixel;
    private ByteOrder byteOrder;

    /** True when the byte order of the file is not the native one. */
    private final boolean swapBytes;

    public PredictorDecompressor(
            int predictor, int[] bitsPerSample, int[] sampleFormat, int samplesPerPixel, ByteOrder byteOrder) {
        this.predictor = predictor;
        this.bitsPerSample = bitsPerSample;
        this.sampleFormat = sampleFormat;
        this.samplesPerPixel = samplesPerPixel;
        this.byteOrder = byteOrder;
        this.swapBytes = byteOrder != ByteOrder.nativeOrder();
    }

    /**
     * Reverses the predictor in place, on {@code srcHeight} rows stored one after the other in {@code buf}, starting at
     * {@code bufOffset}.
     */
    public void decompress(byte[] buf, int bufOffset, int srcHeight, int srcWidth, int bytesPerRow)
            throws IIOException {
        int rowSamples = srcWidth * samplesPerPixel;
        if (predictor == BaselineTIFFTagSet.PREDICTOR_HORIZONTAL_DIFFERENCING) {
            switch (bitsPerSample[0]) {
                case 8:
                    reverseSmallSamples(buf, bufOffset, srcHeight, rowSamples, Byte.BYTES);
                    break;
                case 16:
                    reverseSmallSamples(buf, bufOffset, srcHeight, rowSamples * Short.BYTES, Short.BYTES);
                    break;
                case 32:
                    reverseDifferencingInts(
                            buf, bufOffset, srcHeight, rowSamples * Integer.BYTES, samplesPerPixel * Integer.BYTES);
                    break;
                case 64:
                    reverseDifferencingLongs(
                            buf, bufOffset, srcHeight, rowSamples * Long.BYTES, samplesPerPixel * Long.BYTES);
                    break;
                default:
                    throw new IIOException(
                            "Unexpected branch of Horizontal differencing Predictor, bps=" + bitsPerSample[0]);
            }
        } else if (predictor == BaselineTIFFTagSet.PREDICTOR_FLOATING_POINT) {
            reverseFloatingPoint(buf, bufOffset, srcHeight, rowSamples, bytesPerRow);
        }
    }

    /** Reverses the differencing of 8 and 16-bit samples, in place. */
    private void reverseSmallSamples(byte[] buf, int offset, int rows, int rowBytes, int sampleBytes) {
        // These loops were chosen by timing them on Java 17, 21 and 25. Adding one sample at a time can be four times
        // slower.
        // Before changing them, time all the sample sizes and band counts in one JVM. A loop that is fast when it runs
        // alone can be three times slower after the JVM has decoded other kinds of images.
        int pixelBytes = samplesPerPixel * sampleBytes;
        if (samplesPerPixel == 1) {
            reverseSingleBand(buf, offset, rows, rowBytes, sampleBytes);
        } else if (pixelBytes <= Long.BYTES) {
            reverseSmallPixels(buf, offset, rows, rowBytes, pixelBytes, sampleBytes);
        } else if (pixelBytes <= 2 * Long.BYTES) {
            reverseMediumPixels(buf, offset, rows, rowBytes, pixelBytes, sampleBytes);
        } else {
            reverseLargePixels(buf, offset, rows, rowBytes, pixelBytes, sampleBytes);
        }
    }

    /** Reverses the differencing of rows with one 8 or 16-bit band, in place. */
    private void reverseSingleBand(byte[] buf, int offset, int rows, int rowBytes, int sampleBytes) {
        // Each decoded sample is the sum of all the stored values up to its own, as shown at the top of the class. To
        // have room for the sums, the lanes are twice the sample size, so each one covers a pair of samples.
        //
        // The pictures follow the steps of the loop, for the stored 8-bit values a to h. They show the long as a
        // number, so the first sample is on the right. A dot is a byte set to 0.
        //
        // Split the pairs. sampleMask keeps the low half of each lane:
        //
        //   v                                              | h g | f e | d c | b a |
        //   first  = v & sampleMask                        | . g | . e | . c | . a |
        //   v >>> sampleBits                               | . h | g f | e d | c b |
        //   second = (v >>> sampleBits) & sampleMask       | . h | . f | . d | . b |
        //
        // Sum the values. z is the last decoded sample of the long before (last, in the code), and everyLane has the
        // value 1 in each lane. Multiplying by it adds to each lane all the lanes on its right:
        //
        //   pairs            | g+h               | e+f           | c+d       | a+b   |
        //   pairs + last     | g+h               | e+f           | c+d       | z+a+b |
        //   secondDecoded    | z+a+b+c+d+e+f+g+h | z+a+b+c+d+e+f | z+a+b+c+d | z+a+b |
        //   firstDecoded     | z+a+b+c+d+e+f+g   | z+a+b+c+d+e   | z+a+b+c   | z+a   |
        //
        // firstDecoded is secondDecoded minus second, e.g., (z + a + b) - b = z + a.
        //
        // Mind, the sums always fit in their lane. The largest one has 9 values of at most 255, so 2295, and a 16-bit
        // lane goes up to 65535. With 16-bit samples instead it has 5 values, in a 32-bit lane.
        //
        // Join the pairs. From here on a to h are the decoded samples, and x is what goes over the sample size. The
        // mask drops it:
        //
        //   firstDecoded                                   | x g | x e | x c | x a |
        //   firstDecoded & sampleMask                      | . g | . e | . c | . a |
        //   secondDecoded                                  | x h | x f | x d | x b |
        //   secondDecoded & sampleMask                     | . h | . f | . d | . b |
        //   (secondDecoded & sampleMask) << sampleBits     | h . | f . | d . | b . |
        //   decoded                                        | h g | f e | d c | b a |
        //
        // The new last is h without its x, so the sums don't grow along the row.
        int sampleBits = sampleBytes * Byte.SIZE;
        int laneBits = 2 * sampleBits;
        long everyLane = repeatOne(laneBits);
        // keeps the sample in the low half of each lane
        long sampleMask = everyLane * ((1L << sampleBits) - 1);
        boolean swap = isSwapped(sampleBytes);
        for (int j = 0; j < rows; j++) {
            int rowStart = offset + j * rowBytes;
            int rowEnd = rowStart + rowBytes;
            int p = rowStart;
            long last = 0;
            for (; p <= rowEnd - Long.BYTES; p += Long.BYTES) {
                long v = getPacked(buf, p, swap);

                // split the pairs
                long first = v & sampleMask;
                long second = (v >>> sampleBits) & sampleMask;

                // sum the values
                long pairs = first + second;
                long secondDecoded = (pairs + last) * everyLane;
                long firstDecoded = secondDecoded - second;

                // join the pairs
                long decoded = (firstDecoded & sampleMask) | (secondDecoded & sampleMask) << sampleBits;
                putPacked(buf, p, decoded, swap);
                last = (secondDecoded >>> (Long.SIZE - laneBits)) & sampleMask;
            }
            addPreviousPixel(buf, Math.max(p, rowStart + sampleBytes), rowEnd, sampleBytes, sampleBytes);
        }
    }

    /** Reverses the differencing of 8 and 16-bit samples in pixels of 8 bytes at most, in place. */
    private void reverseSmallPixels(byte[] buf, int offset, int rows, int rowBytes, int pixelBytes, int sampleBytes) {
        // The sums are the ones of reverseSingleBand, and the pictures read the same way. With more bands, a pair of
        // samples belongs to two different bands and can't be summed. So the lanes are as large as the samples, and
        // addSamples drops the carry.
        //
        // Sum the pixels inside the long. Each round adds the long to itself, moved by 1, 2 and then 4 pixels. For the
        // stored 2-byte pixels a to d:
        //
        //   sum                    | d       | c     | b   | a |
        //   sum << 16              | c       | b     | a   | . |
        //   sum after round 1      | c+d     | b+c   | a+b | a |
        //   sum << 32              | a+b     | a     | .   | . |
        //   sum after round 2      | a+b+c+d | a+b+c | a+b | a |
        //
        // Add the last decoded pixel of the long before, called z here. everyPixel has the value 1 in each pixel, so
        // multiplying by it repeats z:
        //
        //   last                   | .         | .       | .     | z   |
        //   last * everyPixel      | z         | z       | z     | z   |
        //   sum                    | z+a+b+c+d | z+a+b+c | z+a+b | z+a |
        //
        // With three 8-bit bands a pixel can continue in the next long. The last 3 decoded bytes, repeated, still have
        // the right band in each place:
        //
        //   long before            | G2 | R2 | B1 | G1 | R1 | B0 | G0 | R0 |
        //   last                   | .  | .  | .  | .  | .  | G2 | R2 | B1 |
        //   last * everyPixel      | R2 | B1 | G2 | R2 | B1 | G2 | R2 | B1 |
        //   this long              | R5 | B4 | G4 | R4 | B3 | G3 | R3 | B2 |
        int pixelBits = pixelBytes * Byte.SIZE;
        long everyPixel = repeatOne(pixelBits);
        long topBits = topBits(sampleBytes);
        boolean swap = isSwapped(sampleBytes);
        for (int j = 0; j < rows; j++) {
            int rowStart = offset + j * rowBytes;
            int rowEnd = rowStart + rowBytes;
            int p = rowStart;
            long last = 0;
            for (; p <= rowEnd - Long.BYTES; p += Long.BYTES) {
                long sum = getPacked(buf, p, swap);

                // sum the pixels inside the long
                for (int shift = pixelBits; shift < Long.SIZE; shift <<= 1) {
                    sum = addSamples(sum, sum << shift, topBits);
                }

                // add the last pixel of the long before
                sum = addSamples(sum, last * everyPixel, topBits);
                putPacked(buf, p, sum, swap);
                last = sum >>> (Long.SIZE - pixelBits);
            }
            addPreviousPixel(buf, Math.max(p, rowStart + pixelBytes), rowEnd, pixelBytes, sampleBytes);
        }
    }

    /** Reverses the differencing of 8 and 16-bit samples in pixels of 9 to 16 bytes, in place. */
    private void reverseMediumPixels(byte[] buf, int offset, int rows, int rowBytes, int pixelBytes, int sampleBytes) {
        // A pixel doesn't fit in a long, so there is nothing to sum inside one. Each long only needs the same bytes of
        // the previous pixel, and addSamples adds them. Two longs cover the pixel, one with its first 8 bytes and one
        // with its last 8. For a pixel of 10 bytes, by position in the array:
        //
        //   pixel     0 1 2 3 4 5 6 7 8 9
        //   first     0 1 2 3 4 5 6 7
        //   last          2 3 4 5 6 7 8 9
        //
        // Bytes 2 to 7 are decoded twice, with the same result. That's cheaper than a separate step for the last two.
        int lastLong = pixelBytes - Long.BYTES;
        long topBits = topBits(sampleBytes);
        boolean swap = isSwapped(sampleBytes);
        for (int j = 0; j < rows; j++) {
            int rowStart = offset + j * rowBytes;
            int rowEnd = rowStart + rowBytes;
            long first = 0;
            long last = 0;
            for (int p = rowStart; p < rowEnd; p += pixelBytes) {
                // read both before writing, because each write changes bytes of the other
                first = addSamples(first, getPacked(buf, p, swap), topBits);
                last = addSamples(last, getPacked(buf, p + lastLong, swap), topBits);
                putPacked(buf, p, first, swap);
                putPacked(buf, p + lastLong, last, swap);
            }
        }
    }

    /** Reverses the differencing of 8 and 16-bit samples in pixels over 16 bytes, in place. */
    private void reverseLargePixels(byte[] buf, int offset, int rows, int rowBytes, int pixelBytes, int sampleBytes) {
        // As in reverseMediumPixels, each long only needs the same bytes of the previous pixel. Here the longs don't
        // overlap: for a pixel of 20 bytes, two longs cover the first 16, and addPreviousPixel does the last 4.
        //
        // Start again at each pixel, so that a read of the previous pixel covers the same bytes as the write that made
        // it. The CPU has to wait when a read spans two recent writes.
        long topBits = topBits(sampleBytes);
        boolean swap = isSwapped(sampleBytes);
        for (int j = 0; j < rows; j++) {
            int rowStart = offset + j * rowBytes;
            int rowEnd = rowStart + rowBytes;
            for (int pixel = rowStart + pixelBytes; pixel < rowEnd; pixel += pixelBytes) {
                int pixelEnd = pixel + pixelBytes;
                int p = pixel;
                for (; p <= pixelEnd - Long.BYTES; p += Long.BYTES) {
                    long previous = getPacked(buf, p - pixelBytes, swap);
                    putPacked(buf, p, addSamples(previous, getPacked(buf, p, swap), topBits), swap);
                }
                addPreviousPixel(buf, p, pixelEnd, pixelBytes, sampleBytes);
            }
        }
    }

    /** Adds to each 8 or 16-bit sample between {@code start} and {@code end} the same band of the previous pixel. */
    private void addPreviousPixel(byte[] buf, int start, int end, int pixelBytes, int sampleBytes) {
        if (sampleBytes == Byte.BYTES) {
            for (int p = start; p < end; p++) {
                buf[p] += buf[p - pixelBytes];
            }
        } else {
            for (int p = start; p < end; p += Short.BYTES) {
                putShort(buf, p, (short) (getShort(buf, p - pixelBytes) + getShort(buf, p)));
            }
        }
    }

    /**
     * Adds each sample packed in {@code a} to the same one in {@code b}, dropping the overflow. {@code topBits} has the
     * top bit of every sample set.
     */
    private static long addSamples(long a, long b, long topBits) {
        // Add the samples without their top bits, so that a carry stops there. Then add the top bits with an xor, which
        // has no carry. For the 8-bit samples a = 02FF and b = 0102, in hexadecimal:
        //
        //   wanted                                   0301    02 + 01 = 03, and FF + 02 = 101, which is 01 modulo 256
        //   plain a + b                              0401    wrong, the right sample carried into the left one
        //   without the top bits    027F + 0102    = 0381    the carry stopped in the top bit of the right sample
        //   only the top bits       02FF ^ 0102    = 03FD    and with & 8080: 0080
        //   both together           0381 ^ 0080    = 0301
        return ((a & ~topBits) + (b & ~topBits)) ^ ((a ^ b) & topBits);
    }

    /** Returns a long with the top bit of every sample set. */
    private static long topBits(int sampleBytes) {
        int sampleBits = sampleBytes * Byte.SIZE;
        return repeatOne(sampleBits) << (sampleBits - 1);
    }

    /** Returns a long with the value 1 every {@code bits} bits. Multiplying by it repeats a value of that size. */
    private static long repeatOne(int bits) {
        long ones = 0;
        for (int shift = 0; shift < Long.SIZE; shift += bits) {
            ones |= 1L << shift;
        }
        return ones;
    }

    /** True when samples read through a little endian view have their bytes in the wrong order. */
    private boolean isSwapped(int sampleBytes) {
        return sampleBytes == Short.BYTES && byteOrder == ByteOrder.BIG_ENDIAN;
    }

    private static long getPacked(byte[] buf, int offset, boolean swap) {
        long v = (long) LONG_LITTLE_ENDIAN_VIEW.get(buf, offset);
        return swap ? swapShortBytes(v) : v;
    }

    private static void putPacked(byte[] buf, int offset, long v, boolean swap) {
        LONG_LITTLE_ENDIAN_VIEW.set(buf, offset, swap ? swapShortBytes(v) : v);
    }

    /** Swaps the two bytes of each 16-bit sample: 11223344 becomes 22114433. */
    private static long swapShortBytes(long v) {
        return ((v >>> 8) & 0x00FF00FF00FF00FFL) | ((v & 0x00FF00FF00FF00FFL) << 8);
    }

    /** Reverses 32-bit horizontal differencing, in place. */
    private void reverseDifferencingInts(byte[] buf, int offset, int rows, int rowBytes, int pixelBytes) {
        for (int j = 0; j < rows; j++) {
            int rowStart = offset + j * rowBytes;
            int rowEnd = rowStart + rowBytes;
            for (int p = rowStart + pixelBytes; p < rowEnd; p += Integer.BYTES) {
                putInt(buf, p, getInt(buf, p - pixelBytes) + getInt(buf, p));
            }
        }
    }

    /** Reverses 64-bit horizontal differencing, in place. */
    private void reverseDifferencingLongs(byte[] buf, int offset, int rows, int rowBytes, int pixelBytes) {
        for (int j = 0; j < rows; j++) {
            int rowStart = offset + j * rowBytes;
            int rowEnd = rowStart + rowBytes;
            for (int p = rowStart + pixelBytes; p < rowEnd; p += Long.BYTES) {
                putLong(buf, p, getLong(buf, p - pixelBytes) + getLong(buf, p));
            }
        }
    }

    /** Reverses the floating point predictor in place: the byte differencing first, then the split in byte planes. */
    private void reverseFloatingPoint(byte[] buf, int offset, int rows, int rowSamples, int rowBytes)
            throws IIOException {
        int bytesPerSample = bitsPerSample[0] / 8;
        int bytesPerPixel = bytesPerSample * samplesPerPixel;
        if (rowBytes % bytesPerPixel != 0) {
            throw new IIOException("The number of bytes in a row (" + rowBytes + ") is not divisible"
                    + " by the number of bytes per pixel (" + bytesPerPixel + ")");
        }

        // The encoder splits a row in planes, one for each byte of the samples, and then differences the bytes. Bytes
        // from the same place in two samples are more alike than the bytes of one sample. For the 32-bit samples a and
        // b, where a1 is the most significant byte of a:
        //
        //   samples    a1 a2 a3 a4   b1 b2 b3 b4
        //   planes     a1 b1   a2 b2   a3 b3   a4 b4
        byte[] planes = new byte[rowBytes];
        for (int j = 0; j < rows; j++) {
            int rowStart = offset + j * rowBytes;
            reverseSmallSamples(buf, rowStart, 1, rowBytes, Byte.BYTES);
            System.arraycopy(buf, rowStart, planes, 0, rowBytes);
            interleavePlanes(planes, buf, rowStart, rowSamples, bytesPerSample);
        }
    }

    /**
     * Rebuilds the {@code n} samples of a row from its byte planes, and writes them to {@code buf}. The first plane has
     * the most significant byte of every sample, the second plane the next byte, and so on (Adobe Photoshop TIFF
     * Technical Note 3).
     */
    private void interleavePlanes(byte[] planes, byte[] buf, int offset, int n, int bytesPerSample) {
        switch (bytesPerSample) {
            case Short.BYTES:
                for (int i = 0; i < n; i++) {
                    int v = (planes[i] << 8) | (planes[n + i] & 0xFF);
                    putShort(buf, offset + i * Short.BYTES, (short) v);
                }
                break;
            case Integer.BYTES:
                for (int i = 0; i < n; i++) {
                    int v = (planes[i] << 24)
                            | (planes[n + i] & 0xFF) << 16
                            | (planes[2 * n + i] & 0xFF) << 8
                            | (planes[3 * n + i] & 0xFF);
                    putInt(buf, offset + i * Integer.BYTES, v);
                }
                break;
            case Long.BYTES:
                for (int i = 0; i < n; i++) {
                    long v = 0;
                    for (int k = 0; k < Long.BYTES; k++) {
                        v = (v << 8) | (planes[k * n + i] & 0xFF);
                    }
                    putLong(buf, offset + i * Long.BYTES, v);
                }
                break;
            default:
                // no Java type has this size (e.g., 24-bit floats), so copy byte by byte
                boolean bigEndian = byteOrder == ByteOrder.BIG_ENDIAN;
                for (int i = 0; i < n; i++) {
                    for (int k = 0; k < bytesPerSample; k++) {
                        int plane = bigEndian ? k : bytesPerSample - k - 1;
                        buf[offset + i * bytesPerSample + k] = planes[plane * n + i];
                    }
                }
        }
    }

    private short getShort(byte[] buf, int offset) {
        short v = (short) SHORT_VIEW.get(buf, offset);
        return swapBytes ? Short.reverseBytes(v) : v;
    }

    private void putShort(byte[] buf, int offset, short v) {
        SHORT_VIEW.set(buf, offset, swapBytes ? Short.reverseBytes(v) : v);
    }

    private int getInt(byte[] buf, int offset) {
        int v = (int) INT_VIEW.get(buf, offset);
        return swapBytes ? Integer.reverseBytes(v) : v;
    }

    private void putInt(byte[] buf, int offset, int v) {
        INT_VIEW.set(buf, offset, swapBytes ? Integer.reverseBytes(v) : v);
    }

    private long getLong(byte[] buf, int offset) {
        long v = (long) LONG_VIEW.get(buf, offset);
        return swapBytes ? Long.reverseBytes(v) : v;
    }

    private void putLong(byte[] buf, int offset, long v) {
        LONG_VIEW.set(buf, offset, swapBytes ? Long.reverseBytes(v) : v);
    }

    /** Validate the current predictor setup */
    public void validate() throws IIOException {
        // Check bitsPerSample.
        if (predictor == BaselineTIFFTagSet.PREDICTOR_HORIZONTAL_DIFFERENCING) {
            int len = bitsPerSample.length;
            final int bps = bitsPerSample[0];
            if (bps != 8 && bps != 16 && bps != 32 && bps != 64) {
                throw new IIOException(
                        bps + "-bit samples " + "are not supported for Horizontal " + "differencing Predictor");
            }
            for (int i = 0; i < len; i++) {
                if (bitsPerSample[i] != bps) {
                    throw new IIOException("Varying sample width is not " + "supported for Horizontal "
                            + "differencing Predictor (first: "
                            + bps
                            + ", unexpected:" + bitsPerSample[i] + ")");
                }
            }
        } else if (predictor == BaselineTIFFTagSet.PREDICTOR_FLOATING_POINT) {
            int len = bitsPerSample.length;
            final int bps = bitsPerSample[0];
            if (bps != 16 && bps != 24 && bps != 32 && bps != 64) {
                throw new IIOException(bps + "-bit samples " + "are not supported for Floating " + "point Predictor");
            }
            for (int i = 0; i < len; i++) {
                if (bitsPerSample[i] != bps) {
                    throw new IIOException("Varying sample width is not " + "supported for Floating "
                            + "point Predictor (first: "
                            + bps
                            + ", unexpected:" + bitsPerSample[i] + ")");
                }
            }
            for (int sf : sampleFormat) {
                if (sf != BaselineTIFFTagSet.SAMPLE_FORMAT_FLOATING_POINT) {
                    throw new IIOException("Floating point Predictor not supported with " + sf + " data format");
                }
            }
        }
    }
}
