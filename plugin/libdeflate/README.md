# Deflate with libdeflate

ImageIO-Ext compresses and decompresses deflate data with [libdeflate](https://github.com/ebiggers/libdeflate)
when its native library loads, and falls back to `java.util.zip` when it does not. The binding is
`com.fulcrumgenomics:jlibdeflate` 1.27.0, under the MIT license.

## Where it is used

- **PNG:** the `imageio-ext-png` module, for writing and reading image data (see [PNG](../png/README.md)).
- **TIFF:** the `imageio-ext-libdeflate` module registers a deflate compressor and decompressor for the TIFF
  plugin, used for every level the TIFF writer derives from a compression quality (1 to 9). Add the module to the
  classpath to use it.

On a 256 px RGBA map tile at level 7, `PNGTileBenchmark` in the PNG test sources measured 0.59 ms per encode with
libdeflate against 1.19 ms on the `java.util.zip` path of the same writer, on one thread, as the median of three
runs.

## Platforms

The jlibdeflate jar bundles native libraries for:

| Operating system | Architectures |
|---|---|
| Linux (glibc) | x86_64, aarch64 |
| macOS | x86_64, aarch64 |
| Windows | x86_64 |

Linux with musl, such as Alpine, has no bundled library. There, and on any platform where the library does not
load, `java.util.zip` is used, and one INFO log line says so: "libdeflate native library cannot be loaded, using
java.util.zip", followed by the cause.

On Java 24 and later the JVM prints a warning when the binding loads its native library ("A restricted method in
java.lang.System has been called"). Start the JVM with `--enable-native-access=ALL-UNNAMED` to remove it.

The binding extracts the bundled library to a temporary file before loading it. To load it from a directory
instead, for example when the temporary directory does not allow running code, set `jlibdeflate.library.path` to
a directory holding the library under its platform name (`libjlibdeflate.so`, `libjlibdeflate.dylib` or
`jlibdeflate.dll`).

## Turning it off

```bash
-Dit.geosolutions.imageio.libdeflate=false
```

turns libdeflate off for both PNG and TIFF. The `java.util.zip` path is then used everywhere.

For PNG only, `-Dit.geosolutions.imageio.libdeflate.maxOneCallBytes=<bytes>` sets the largest image compressed or
decompressed with one libdeflate call (default 8388608, see [Memory](../png/README.md#memory)). With 0 every PNG
streams through `java.util.zip`. An invalid value makes PNG reading and writing fail.

## Upgrade notes

The binding used to be `me.steinborn:libdeflate-java-core`. Projects that name it in their build, for example to exclude
it or to set its version, use `com.fulcrumgenomics:jlibdeflate` instead.
