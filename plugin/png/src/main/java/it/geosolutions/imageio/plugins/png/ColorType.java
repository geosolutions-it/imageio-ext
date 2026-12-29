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

/** The PNG colour types and the bit depths each allows, see the PNG specification section 11.2.2. */
public enum ColorType {
    GRAY(0, 1, 1, 2, 4, 8, 16),
    RGB(2, 3, 8, 16),
    PALETTE(3, 1, 1, 2, 4, 8),
    GRAY_ALPHA(4, 2, 8, 16),
    RGBA(6, 4, 8, 16);

    private final int code;

    private final int channels;

    private final int[] bitDepths;

    ColorType(int code, int channels, int... bitDepths) {
        this.code = code;
        this.channels = channels;
        this.bitDepths = bitDepths;
    }

    /** Returns the colour type byte of IHDR. */
    int code() {
        return code;
    }

    /** Returns the samples per pixel. */
    int channels() {
        return channels;
    }

    /** Tells whether the specification allows this bit depth for the colour type. */
    boolean isValidBitDepth(int bitDepth) {
        for (int allowed : bitDepths) {
            if (allowed == bitDepth) {
                return true;
            }
        }
        return false;
    }

    /** Returns the colour type of an IHDR colour type byte, or null when the byte names none. */
    static ColorType fromCode(int code) {
        for (ColorType type : values()) {
            if (type.code == code) {
                return type;
            }
        }
        return null;
    }
}
