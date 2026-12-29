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

/** Reads the values of system properties. */
final class SystemProperties {

    private SystemProperties() {}

    /**
     * Returns the number in value, or the default when value is null.
     *
     * @throws IllegalArgumentException when value is not a number between min and max, both included
     */
    static long parseLong(String name, String value, long defaultValue, long min, long max) {
        if (value == null) {
            return defaultValue;
        }
        long number;
        try {
            number = Long.parseLong(value);
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("System property is not a number, name=" + name + ", value=" + value, e);
        }
        if (number < min || number > max) {
            throw new IllegalArgumentException("System property is out of range, name=" + name + ", value=" + value
                    + ", min=" + min + ", max=" + max);
        }
        return number;
    }
}
