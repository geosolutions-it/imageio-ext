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
package it.geosolutions.imageioimpl.plugins.cog;

import static org.junit.Assert.assertEquals;

import it.geosolutions.imageio.core.BasicAuthURI;
import java.net.URI;
import java.net.URL;
import org.junit.After;
import org.junit.Test;

public class S3RangeReaderTest {

    private static final String[] PROPS = {
        "iio.s3.aws.region",
        "iio.s3.aws.force.path.style",
        "iio.s3-minio.aws.region",
        "iio.s3-minio.aws.force.path.style"
    };

    @After
    public void tearDown() {
        for (String prop : PROPS) {
            System.clearProperty(prop);
        }
    }

    private S3RangeReader createReader(String uri) {
        BasicAuthURI authUri = new BasicAuthURI(uri);
        authUri.setUser("");
        authUri.setPassword("");
        return new S3RangeReader(authUri, 1024);
    }

    @Test
    public void testGetUrlVirtualHostedPreservesEncoding() throws Exception {
        System.setProperty("iio.s3.aws.region", "us-west-2");
        S3RangeReader reader = createReader("s3://my-bucket/dir%20with%20spaces/my%20file.tif");

        URL url = reader.getURL();
        assertEquals("https://my-bucket.s3.us-west-2.amazonaws.com/dir%20with%20spaces/my%20file.tif", url.toString());

        URI parsedUri = url.toURI();
        BasicAuthURI roundTripUri = new BasicAuthURI(url);
        S3ConfigurationProperties props = new S3ConfigurationProperties("s3", roundTripUri);
        assertEquals(parsedUri, roundTripUri.getUri());
        assertEquals("my-bucket", props.getBucket());
        assertEquals("us-west-2", props.getRegion());
        assertEquals("dir with spaces/my file.tif", props.getKey());
    }

    @Test
    public void testGetUrlForcePathStylePreservesEncoding() throws Exception {
        System.setProperty("iio.s3.aws.region", "us-west-2");
        System.setProperty("iio.s3.aws.force.path.style", "true");
        S3RangeReader reader = createReader("s3://my-bucket/dir%20with%20spaces/my%20file.tif");

        URL url = reader.getURL();
        assertEquals("https://s3.us-west-2.amazonaws.com/my-bucket/dir%20with%20spaces/my%20file.tif", url.toString());

        BasicAuthURI roundTripUri = new BasicAuthURI(url);
        S3ConfigurationProperties props = new S3ConfigurationProperties("s3", roundTripUri);
        assertEquals("my-bucket", props.getBucket());
        assertEquals("us-west-2", props.getRegion());
        assertEquals("dir with spaces/my file.tif", props.getKey());
    }

    @Test
    public void testGetUrlForcePathStyleSpecialAndNonAsciiCharsWithQueryRegion() throws Exception {
        System.setProperty("iio.s3.aws.force.path.style", "true");
        URI uri = new URI("s3", "my-bucket", "/folder/a+b/caf\u00e9.tif", "region=us-west-2", null);
        BasicAuthURI authUri = new BasicAuthURI(uri);
        authUri.setUser("");
        authUri.setPassword("");
        S3RangeReader reader = new S3RangeReader(authUri, 1024);

        URL url = reader.getURL();
        assertEquals("https://s3.us-west-2.amazonaws.com/my-bucket/folder/a+b/caf\u00e9.tif", url.toString());

        BasicAuthURI roundTripUri = new BasicAuthURI(url);
        S3ConfigurationProperties props = new S3ConfigurationProperties("s3", roundTripUri);
        assertEquals("my-bucket", props.getBucket());
        assertEquals("us-west-2", props.getRegion());
        assertEquals("folder/a+b/caf\u00e9.tif", props.getKey());
    }

    @Test
    public void testGetUrlPreservesNfdEncoding() throws Exception {
        System.setProperty("iio.s3.aws.region", "us-west-2");
        System.setProperty("iio.s3.aws.force.path.style", "true");
        S3RangeReader reader = createReader("s3://my-bucket/folder/cafe%CC%81.tif");

        URL url = reader.getURL();
        assertEquals("https://s3.us-west-2.amazonaws.com/my-bucket/folder/cafe%CC%81.tif", url.toString());

        BasicAuthURI roundTripUri = new BasicAuthURI(url);
        S3ConfigurationProperties props = new S3ConfigurationProperties("s3", roundTripUri);
        assertEquals("my-bucket", props.getBucket());
        assertEquals("us-west-2", props.getRegion());
        assertEquals("folder/cafe\u0301.tif", props.getKey());
    }

    @Test
    public void testGetUrlCustomAliasForcePathStyle() throws Exception {
        System.setProperty("iio.s3-minio.aws.region", "eu-central-1");
        System.setProperty("iio.s3-minio.aws.force.path.style", "true");
        S3RangeReader reader = createReader("s3-minio://my-bucket/my%20dir/file%2B1.tif");

        URL url = reader.getURL();
        assertEquals("https://s3.eu-central-1.amazonaws.com/my-bucket/my%20dir/file%2B1.tif", url.toString());

        BasicAuthURI roundTripUri = new BasicAuthURI(url);
        S3ConfigurationProperties props = new S3ConfigurationProperties("s3-minio", roundTripUri);
        assertEquals("my-bucket", props.getBucket());
        assertEquals("eu-central-1", props.getRegion());
        assertEquals("my dir/file+1.tif", props.getKey());
    }

    @Test
    public void testGetUrlHttpDelegatesToSuper() throws Exception {
        S3RangeReader reader =
                createReader("https://my-bucket.s3.us-west-2.amazonaws.com/dir%20with%20spaces/my%20file.tif");

        URL url = reader.getURL();
        assertEquals("https://my-bucket.s3.us-west-2.amazonaws.com/dir%20with%20spaces/my%20file.tif", url.toString());
    }
}
