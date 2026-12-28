package ru.knigotor.core;

import org.xml.sax.Attributes;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.XMLReader;
import org.xml.sax.ext.DefaultHandler2;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.net.URI;
import java.nio.file.Files;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import java.util.zip.ZipInputStream;

import javax.xml.parsers.ParserConfigurationException;
import javax.xml.parsers.SAXParserFactory;

/** Reads only explicitly referenced book artwork. All EPUB references stay inside the ZIP. */
public final class EmbeddedCover {
    public static final int MAX_IMAGE = 3 * 1024 * 1024;
    private static final int MAX_XML = 1024 * 1024;
    private EmbeddedCover() {}

    public static byte[] fb2(InputStream input) throws IOException {
        Fb2 handler = new Fb2();
        try (BufferedInputStream stream = new BufferedInputStream(new Limited(input, 32 * 1024 * 1024))) {
            parse(new InputSource(Fb2Converter.xmlCharacters(stream)), handler);
        }
        if (!handler.complete) return null;
        try {
            return Base64.getDecoder().decode(handler.encoded.toString());
        } catch (IllegalArgumentException invalid) {
            return null;
        }
    }

    // Content providers need not expose seekable files. A bounded temporary file lets
    // ZipFile skip large chapters and illustrations unrelated to the cover.
    public static byte[] epub(InputStream input, File cache) throws IOException {
        File local = File.createTempFile("cover-", ".epub", cache);
        try {
            try (OutputStream out = Files.newOutputStream(local.toPath())) {
                copy(input, out, 64 * 1024 * 1024);
            }
            try (ZipFile zip = new ZipFile(local)) {
                if (zip.size() > 8192) return null;
                return epub(path -> {
                    ZipEntry entry = zip.getEntry(path);
                    return entry == null || entry.isDirectory() ? null : zip.getInputStream(entry);
                });
            }
        } finally {
            local.delete();
        }
    }

    private interface Entries {
        InputStream open(String path) throws IOException;
    }

    /** Fetch the directory, container, package and one declared image, skipping chapter data. */
    public static byte[] epub(SparseZip.Range source, long size) throws IOException {
        return epub(path -> SparseZip.openEntry(source, size, path, true));
    }

    private static byte[] epub(Entries entries) throws IOException {
        PackageInfo info = new PackageInfo();
        if (!readXml(entries, "META-INF/container.xml", info) || info.opf == null) return null;
        String opf = resolve("", info.opf);
        if (opf == null || !readXml(entries, opf, info)) return null;
        String path = info.imagePath(opf);
        if (path == null) return null;
        try (InputStream input = entries.open(path)) {
            if (input == null) return null;
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            copy(input, out, MAX_IMAGE);
            return out.toByteArray();
        }
    }

    // A compressed EPUB inside another archive cannot be seeked. Scan a bounded prefix
    // and stop at the image. Out-of-order packages fall back to ordinary cover lookup.
    public static byte[] streamingEpub(InputStream input) throws IOException {
        try (ZipInputStream zip = new ZipInputStream(new Limited(input, 16 * 1024 * 1024))) {
            PackageInfo info = new PackageInfo();
            String wanted = "META-INF/container.xml";
            byte[] buffer = new byte[16384];
            int remaining = 32 * 1024 * 1024;
            for (int i = 0, stage = 0; i < 8192; i++) {
                ZipEntry entry = zip.getNextEntry();
                if (entry == null) return null;
                if (!entry.getName().equals(wanted)) {
                    for (int n; (n = zip.read(buffer)) != -1;) {
                        TorrentRanges.checkInterrupted();
                        if ((remaining -= n) < 0) return null;
                    }
                    continue;
                }
                ByteArrayOutputStream out = new ByteArrayOutputStream();
                copy(zip, out, stage == 2 ? MAX_IMAGE : MAX_XML);
                if (stage == 2) return out.toByteArray();
                parse(new InputSource(new java.io.ByteArrayInputStream(out.toByteArray())), info);
                if (stage == 0 && info.opf == null) return null;
                wanted = stage++ == 0 ? resolve("", info.opf) : info.imagePath(wanted);
                if (wanted == null) return null;
            }
            return null;
        }
    }

    private static String resolve(String base, String href) {
        try {
            URI path = URI.create(href.replace(" ", "%20"));
            if (path.isAbsolute() || path.getRawAuthority() != null || path.getQuery() != null) return null;
            String name = path.getPath();
            if (name == null || name.startsWith("/") || name.contains("\\")) return null;
            String parent = base.substring(0, base.lastIndexOf('/') + 1);
            String resolved = new URI(null, null, parent + name, null).normalize().getPath();
            return resolved == null || resolved.startsWith("../") || resolved.startsWith("/") ? null : resolved;
        } catch (IllegalArgumentException | java.net.URISyntaxException invalid) {
            return null;
        }
    }

    private static boolean readXml(Entries entries, String path, PackageInfo handler) throws IOException {
        try (InputStream input = entries.open(path)) {
            if (input == null) return false;
            parse(new InputSource(new Limited(input, MAX_XML)), handler);
        }
        return true;
    }

    private static final class PackageInfo extends Handler {
        final Map<String, String> images = new HashMap<>();
        String opf, image;
        String coverId = "cover";

        String imagePath(String packagePath) {
            String href = image != null ? image : images.get(coverId);
            return href == null ? null : resolve(packagePath, href);
        }

        @Override void start(String name, Attributes attrs) {
            if ("rootfile".equals(name) && opf == null) opf = attrs.getValue("full-path");
            if ("meta".equals(name) && "cover".equals(attrs.getValue("name"))) coverId = attrs.getValue("content");
            if (!"item".equals(name)) return;
            String type = attrs.getValue("media-type");
            String href = attrs.getValue("href");
            String id = attrs.getValue("id");
            if (id == null || href == null || type == null || !type.startsWith("image/")) return;
            images.put(id, href);
            String props = attrs.getValue("properties");
            if (props != null) for (String token : props.split("\\s+")) {
                if ("cover-image".equals(token)) image = href;
            }
        }
    }

    private static final class Fb2 extends Handler {
        final StringBuilder encoded = new StringBuilder();
        private final String[] path = new String[7];
        String id;
        boolean reading, complete;

        @Override void start(String name, Attributes attrs) throws SAXException {
            if (depth < path.length) path[depth] = name;
            if (depth == 1 && !"FictionBook".equals(name)) throw new Done();
            if (depth == 5 && "description".equals(path[2]) && "title-info".equals(path[3])
                    && "coverpage".equals(path[4]) && "image".equals(name) && id == null) {
                String href = attrs.getValue("http://www.w3.org/1999/xlink", "href");
                if (href == null) href = attrs.getValue("href");
                if (href != null && href.startsWith("#") && href.length() > 1) id = href.substring(1);
            }
            if (depth == 2 && "binary".equals(name) && id != null && id.equals(attrs.getValue("id"))) reading = true;
        }

        @Override public void characters(char[] chars, int offset, int length) throws SAXException {
            if (!reading) return;
            for (int i = offset; i < offset + length; i++) {
                if (Character.isWhitespace(chars[i])) continue;
                if (encoded.length() >= MAX_IMAGE / 3 * 4) throw new Done();
                encoded.append(chars[i]);
            }
        }

        @Override public void endElement(String uri, String name, String qName) throws SAXException {
            if (depth == 2 && "description".equals(name) && id == null) throw new Done();
            if (depth == 2 && reading) {
                complete = true;
                throw new Done();
            }
            super.endElement(uri, name, qName);
        }
    }

    private static final class Done extends SAXException {
        private static final long serialVersionUID = 1L;
    }

    private abstract static class Handler extends DefaultHandler2 {
        int depth;
        abstract void start(String name, Attributes attrs) throws SAXException;

        @Override public void startElement(String uri, String name, String qName, Attributes attrs) throws SAXException {
            if (++depth > 96) throw new SAXException("XML too deep");
            start(name, attrs);
        }

        @Override public void endElement(String uri, String name, String qName) throws SAXException {
            depth--;
        }

        @Override public void startDTD(String name, String publicId, String systemId) throws SAXException {
            throw new SAXException("DTD not allowed");
        }

        @Override public InputSource resolveEntity(String publicId, String systemId) throws SAXException {
            throw new SAXException("External resources not allowed");
        }
    }

    private static void parse(InputSource source, Handler handler) throws IOException {
        try {
            SAXParserFactory factory = SAXParserFactory.newInstance();
            factory.setNamespaceAware(true);
            XMLReader reader = factory.newSAXParser().getXMLReader();
            reader.setContentHandler(handler);
            reader.setErrorHandler(handler);
            reader.setEntityResolver(handler);
            reader.setProperty("http://xml.org/sax/properties/lexical-handler", handler);
            reader.parse(source);
        } catch (Done finished) {
            // Stop at the end of the image, or when the description has no cover reference.
        } catch (ParserConfigurationException | SAXException invalid) {
            throw new IOException("Cannot read cover metadata", invalid);
        }
    }

    private static void copy(InputStream input, OutputStream out, int limit) throws IOException {
        byte[] buffer = new byte[16384];
        InputStream limited = new Limited(input, limit);
        for (int n; (n = limited.read(buffer)) != -1;) out.write(buffer, 0, n);
    }

    private static final class Limited extends FilterInputStream {
        int left;
        Limited(InputStream stream, int limit) { super(stream); left = limit; }
        @Override public int read(byte[] b, int off, int len) throws IOException {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedIOException();
            int n = super.read(b, off, Math.min(len, left + 1));
            if (n > 0 && (left -= n) < 0) throw new IOException("Cover input too large");
            return n;
        }
        @Override public int read() throws IOException {
            int value = super.read();
            if (value >= 0 && --left < 0) throw new IOException("Cover input too large");
            return value;
        }
    }
}
