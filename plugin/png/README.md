# PNG

`imageio-ext-png` is an optimized PNG reader and writer for the common cases, like map tiles. When an image is less
common, it hands it to ImageIO where it can, so the call is the same either way.

It compresses and decompresses with [libdeflate](../libdeflate/README.md) when the native library loads, and with
`java.util.zip` when it doesn't. The classes are in the `it.geosolutions.imageio.plugins.png` package.

## Writing images

`PNGWriter` writes a `RenderedImage` to an `OutputStream`. It doesn't close the stream, that's up to the caller.
Threads can share one writer.

```java
try (OutputStream out = Files.newOutputStream(path)) {
    new PNGWriter().writePNG(image, out, 0.75f, FilterType.FILTER_NONE);
}
```

The quality goes from 0 (smallest file) to 1 (no compression), and the higher it is, the faster the write. It sets the
deflate level as `round(9 * (1 - quality))`, so 0.75 gives level 2.

Who does the writing depends on the image:

| Image | Written by |
|---|---|
| Palette up to 8 bits; gray, gray-alpha, RGB and RGBA with 8 or 16 bit samples; 8 bit RGB and RGBA packed in an `int` | `PNGWriter`, the fast way |
| Pixels packed in other ways, for example 5-6-5 RGB in a `short` | ImageIO, which picks its own filters and ignores the filter type |
| Anything else, for example floating point samples or a 16 bit palette | Nobody: `writePNG` throws an `IllegalArgumentException` |

The bands can be in any order, interleaved or in separate arrays. Premultiplied alpha works for the images in the
first row, but costs a copy of the image in memory. For the ones in the second row it's refused.

To know in advance, call `isScanlineSupported(image)`: it returns true for the first row only. When it returns false,
convert the image to 8 bit components, and `PNGWriter` will then write it the fast way.

## Reading images

To get a `BufferedImage`, use `PNGReader`. It returns the same image as `ImageIO.read`: same image type, colour model,
sample model and pixels. It doesn't close the stream either.

```java
try (InputStream in = Files.newInputStream(path)) {
    BufferedImage image = PNGReader.read(in);
}
```

It decodes the common map tile types itself: palette at any bit depth, and 8 bit gray, gray-alpha, RGB and RGBA without
a `tRNS` chunk, as long as they aren't interlaced. Every other PNG goes to ImageIO within the same call, and so do
files with a critical chunk it doesn't know. Unknown ancillary chunks are skipped.

How much faster is it? On four 256 px map tiles from GeoWebCache, it took 0.08 ms per tile against 0.55 ms for
`ImageIO.read` (one thread, median of three runs). To repeat the test, run `PNGTileBenchmark` from the test sources.

It's also a bit stricter than ImageIO, which returns an image for some damaged or unusual files. For the common types,
`PNGReader` refuses the files whose image data:

- has more rows than the header declares
- has no Adler-32 checksum at the end, or no final deflate block
- is spread over several `IDAT` chunks that add up to more than the image can need: its filtered size plus 0.1% and
  64 KiB. This check only runs with libdeflate.

Bytes after the end of the zlib stream are ignored, as ImageIO does. For the files that go to ImageIO, there can be at
most 1 MiB of other chunks before the image data.

## Reading rows

`PNGReader` gets its rows from a lower level class, `PNGRowReader`. It's public because some code doesn't need a whole
`BufferedImage`:

- **Raw samples:** each row comes as it is in the file, for example as palette indexes, in the caller's own array. Code
  that combines tiles can work on them directly, without building an image or converting colours first.
- **Large images:** above 8 MiB of row data, rows are decompressed as they are read, so the whole image is never in
  memory.
- **Just the header:** the size, colour type, bit depth, palette and transparency are there before any pixel is
  decoded.

```java
try (InputStream in = Files.newInputStream(path);
        PNGRowReader reader = new PNGRowReader(in)) {
    byte[] row = new byte[reader.getBytesPerRow()];
    for (int y = 0; y < reader.getHeight(); y++) {
        reader.readRow(row, 0);
        // use the row
    }
}
```

It reads the rows of any colour type and bit depth, but not of interlaced images: for those `readRow` throws an
exception. There's no ImageIO behind it, so what it can't read, it refuses. `getText()` returns the `tEXt` chunks found
before the image data. Unlike the other two classes, it does close the stream, on `close()`.

## Untrusted input

`PNGReader` and `PNGRowReader` allocate memory based on the width and height in the PNG header, as ImageIO does. A tiny
file can declare a huge image, so when the source isn't trusted, open a `PNGRowReader` first, check `getWidth()` and
`getHeight()` against a limit, and only then read the image.

The tests also decode the test images and crash files of libpng 1.6.59, in `src/test/resources/libpng`.

## Memory

Images up to 8 MiB of filtered data, for example 1920 x 1080 or 1448 x 1448 RGBA, are compressed or decompressed with
one libdeflate call. That's fast, but the whole filtered image and its compressed form are in memory together. Larger
images go through `java.util.zip` instead, about 64 KiB of rows at a time.

The module keeps some arrays around for the next images, shared by all threads: up to 16 for the filtered rows and 16
for the compressed data. Only arrays up to 512 KiB are kept, so they take 16 MiB of heap at most, and the JVM frees them
when it runs short of memory.

When more than 16 threads write or read PNG images at the same time, the extra ones allocate new arrays for each image.
Raise the limit with `-Dit.geosolutions.imageio.png.maxCachedArrays=<count>`, from 1 to 1024. Each step adds up to 1 MiB
of heap. With any other value, PNG writing and reading fail.

Remember to close each `PNGRowReader`: that's when its array goes back for reuse. Without that things still work, only
slower.

## Upgrade notes

Code that passes `ar.com.hjg.pngj.FilterType` to `PNGWriter` still works, but those two methods are deprecated. The new
type is `it.geosolutions.imageio.plugins.png.FilterType`. It has the same names for the five PNG filters and for
`FILTER_DEFAULT`, which picks Paeth, or no filter for palette images, bit depths below 8 and images with both sides under
8 pixels. The adaptive filters of PNGJ have no equivalent, and count as `FILTER_DEFAULT`. PNGJ (`ar.com.hjg.pngj`)
remains a dependency only for the deprecated methods, and will go away with them.

`PNGWriter` also behaves differently in a few cases:

- Pixels packed in ways it doesn't handle go to ImageIO. They used to fail.
- A quality below 0 counts as 0, and one above 1 counts as 1. Both used to fail.
- A text key must have 1 to 79 characters. A key or a value can't be null or contain a NUL character. Otherwise
  writing fails before the first byte.

`ScanlineProvider` and `ScanlineProviderFactory` moved to `it.geosolutions.imageio.plugins.png.scanline`. To get the
provider of an image, call `ScanlineProviderFactory.getProvider`: the implementations can't be used directly anymore.
`RasterByteSingleBandSkippingBytesProvider` is gone, and these are now internal to the package:
`AbstractScanlineProvider`, `RasterByteABGRProvider`, `RasterByteGrayAlphaProvider`,
`RasterByteRepackSingleBandProvider`, `RasterByteSingleBandProvider`, `RasterIntABGRProvider`,
`RasterShortABGRProvider`, `RasterShortGrayAlphaProvider` and `RasterShortSingleBandProvider`.

`ScanlineProvider` no longer extends the `IImageLine` interface of PNGJ, so `readFromPngRaw`, `endReadFromPngRaw` and
`writeToPngRaw` are gone too: call `next` to get a row.
