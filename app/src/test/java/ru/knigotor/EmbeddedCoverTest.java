package ru.knigotor;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import ru.knigotor.core.EmbeddedCover;

import static org.junit.Assert.*;

public class EmbeddedCoverTest {
    @Rule public TemporaryFolder cache = new TemporaryFolder();

    static ByteArrayInputStream fb2(String ref, String data) {
        return new ByteArrayInputStream(("<FictionBook xmlns:l='http://www.w3.org/1999/xlink'>"
                + "<description><title-info><coverpage><image l:href='" + ref + "'/>"
                + "</coverpage></title-info></description><body><image l:href='#figure'/></body>"
                + "<binary id='figure'>BAUG</binary><binary id='front'>" + data + "</binary></FictionBook>")
                .getBytes(StandardCharsets.UTF_8));
    }

    @Test public void fb2UsesOnlyTheDeclaredCover() throws Exception {
        assertArrayEquals(new byte[]{1, 2, 3}, EmbeddedCover.fb2(fb2("#front", " AQ\nID ")));
        assertNull(EmbeddedCover.fb2(fb2("#missing", "AQID")));
        assertNull(EmbeddedCover.fb2(fb2("https://example.org/front", "AQID")));
        assertNull(EmbeddedCover.fb2(fb2("#front", "%%%")));
    }

    @Test public void disallowsDocumentTypeDeclarations() throws Exception {
        String xml = "<!DOCTYPE FictionBook><FictionBook/>";
        try {
            EmbeddedCover.fb2(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
            fail("DTD accepted");
        } catch (IOException expected) {
            assertNotNull(expected.getCause());
        }
    }

    private static void write(ZipOutputStream zip, String path, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(path));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }

    private byte[] epub(String meta, String properties, String href) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            write(zip, "Images/Book Art.jpg", "art");
            write(zip, "OPS/package.opf", "<package><metadata>" + meta + "</metadata><manifest>"
                    + "<item id='first' href='other.png' media-type='image/png'/>"
                    + "<item id='front' properties='" + properties + "' href='" + href + "' media-type='image/jpeg'/>"
                    + "</manifest></package>");
            write(zip, "META-INF/container.xml", "<container><rootfiles><rootfile full-path='OPS/package.opf'/>"
                    + "</rootfiles></container>");
        }
        byte[] image = EmbeddedCover.epub(new ByteArrayInputStream(bytes.toByteArray()), cache.getRoot());
        assertEquals(0, cache.getRoot().list().length);
        return image;
    }

    @Test public void epub2And3ResolveRelativeLinksAndCleanUp() throws Exception {
        String path = "../Images/Book%20Art.jpg";
        byte[] expected = "art".getBytes(StandardCharsets.UTF_8);
        assertArrayEquals(expected, epub("<meta name='cover' content='front'/>", "", path));
        assertArrayEquals(expected, epub("", "other cover-image", path));
        assertNull(epub("", "not-cover-image", path));
        assertNull(epub("", "cover-image", "https://example.org/Images/Book%20Art.jpg"));
        assertNull(epub("", "cover-image", "../" + path));
    }
}
