package ru.knigotor;

import android.content.Context;
import android.content.SharedPreferences;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.RuntimeEnvironment;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.SQLiteMode;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import ru.knigotor.core.Inpx;
import ru.knigotor.core.TorrentCollectionImport;

import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 34)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
public class BookTrackerBundleTest {
    @Rule public final TemporaryFolder temporary = new TemporaryFolder();
    private static final String FLIB = "f.fb2-173909-177717.zip";
    private static final String BASE = "fb2-000024-030559.zip";
    private static final String UPDATE = "fb2-824014-826219.zip";
    private static final String FLIB_INDEX = "flibusta_all_local-2026-11-01.inpx";
    private static final String LIB_INDEX = "librusec_all_local-2026-11-01.inpx";

    @Test public void twoLibrariesSurviveReimportAndRouteBooksToTheirOwnArchives() throws Exception {
        String external = System.getenv("BOOKTOR_TEST_BUNDLE");
        File bundle = external == null ? syntheticBundle() : new File(external);
        assertTrue(bundle.isFile());
        File folder = temporary.newFolder("torrent");
        Context context = RuntimeEnvironment.getApplication();
        SharedPreferences prefs = context.getSharedPreferences("bundle-test", Context.MODE_PRIVATE);
        assertTrue(prefs.edit().clear().commit());
        SourceRegistry registry = new SourceRegistry(prefs, new OpdsPasswordStore());
        for (int pass = 0; pass < 2; pass++) {
            List<TorrentCollectionImport.Source> found =
                    TorrentCollectionImport.discover(bundle, bundle.getName(), folder);
            assertEquals(16, found.size());
            HashSet<String> keys = new HashSet<>();
            for (TorrentCollectionImport.Source item : found) {
                assertNull(item.issue);
                assertTrue(keys.add(item.key));
            }
            assertEquals(2, registry.addBundle(found, null).size());
        }

        List<SourceRegistry.Source> saved = new SourceRegistry(prefs, new OpdsPasswordStore()).all();
        assertEquals(2, saved.size());
        TorrentLibrary flib = library(saved, folder, "Флибуста · все форматы", 2, 0, FLIB_INDEX);
        TorrentLibrary lib = library(saved, folder, "Либрусек", 3, 11, LIB_INDEX);
        assertEquals(1, flib.indices(null, false).size());
        assertEquals(3, lib.indices(null, false).size());
        assertEquals(flib.primary.meta.key, flib.archives(FLIB, null).get(0).part.meta.key);
        assertEquals(lib.primary.meta.key, lib.archives(BASE, null).get(0).part.meta.key);
        assertNotEquals(lib.primary.meta.key, lib.archives(UPDATE, null).get(0).part.meta.key);
        verifySearch(context, flib, lib, FLIB, "175000");
        verifySearch(context, lib, flib, UPDATE, "825000");
    }

    private static TorrentLibrary library(List<SourceRegistry.Source> saved, File folder, String name,
                                          int parts, int magnets, String index) throws IOException {
        SourceRegistry.Source source = saved.stream().filter(s -> name.equals(s.name)).findFirst().get();
        assertEquals(parts, source.parts.size());
        assertEquals(magnets, source.magnets.size());
        TorrentLibrary library = new TorrentLibrary(source, folder);
        assertEquals(index, library.indices(null, false).get(0).name());
        return library;
    }

    // Only the archive names come from metainfo. No book or INPX is fetched from peers.
    private void verifySearch(Context context, TorrentLibrary owner, TorrentLibrary other,
                              String archive, String id) throws IOException {
        File index = temporary.newFile(id + ".inpx");
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(index))) {
            String row = String.join("\u0004", "Тестов,Иван,", "sf", "Лунная станция", "", "",
                    id, "1234", id, "0", "fb2", "2026-01-01", "ru", "", "");
            entry(zip, archive.replace(".zip", ".inp"), row + "\n");
        }
        try (CatalogDb database = new CatalogDb(context, null)) {
            String key = owner.primary.meta.key;
            assertEquals(1, database.replaceCatalog(key, index));
            List<Inpx.Book> books = database.search(key, "станция", 10, 0);
            assertEquals(1, books.size());
            Inpx.Book book = books.get(0);
            assertEquals(archive, book.archive);
            assertTrue(owner.hasBookRoute(book));
            assertFalse(other.hasBookRoute(book));
        }
    }

    @Test public void fullIndexListedFirstStillFollowsPayload() {
        String index = String.format(Locale.ROOT, "magnet:?xt=urn:btih:%040x&dn=full.inpx", 1);
        String payload = String.format(Locale.ROOT, "magnet:?xt=urn:btih:%040x&dn=payload", 2);
        String archive = String.format(Locale.ROOT, "magnet:?xt=urn:btih:%040x&dn=usr-100-200.zip", 3);
        SourceRegistry.Source source = new SourceRegistry.Source("id", "library", Arrays.asList("base"),
                Arrays.asList(index, archive, payload), "", "", "");
        HashSet<String> tried = new HashSet<>();
        assertEquals(payload, AutomaticIndex.nextIndexMagnet(source, tried));
        tried.add(payload);
        assertEquals(index, AutomaticIndex.nextIndexMagnet(source, tried));
        tried.add(index);
        assertNull(AutomaticIndex.nextIndexMagnet(source, tried));
    }

    @Test public void mixedBundleKeepsPayloadBeforeFullIndex() throws Exception {
        String external = System.getenv("BOOKTOR_MAGNET_BUNDLE");
        File bundle = external == null ? temporary.newFile("mixed.zip") : new File(external);
        if (external == null) {
            try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(bundle))) {
                torrent(zip, "02_librusec_full/base", 500, BASE);
                int id = 100;
                for (String folder : new String[]{"01_flibusta_full", "02_librusec_full"}) {
                    entry(zip, folder + "/01_updates.txt", String.format(Locale.ROOT,
                            "magnet:?xt=urn:btih:%040x&dn=payload%nmagnet:?xt=urn:btih:%040x&dn=full.inpx%n",
                            id++, id++));
                }
            }
        }
        SharedPreferences prefs = RuntimeEnvironment.getApplication()
                .getSharedPreferences("mixed-bundle", Context.MODE_PRIVATE);
        SourceRegistry registry = new SourceRegistry(prefs, new OpdsPasswordStore());
        File folder = temporary.newFolder("mixed");
        for (int pass = 0; pass < 2; pass++) {
            List<TorrentCollectionImport.Source> found =
                    TorrentCollectionImport.discover(bundle, bundle.getName(), folder);
            assertEquals(external == null ? 5 : 16, found.size());
            registry.addBundle(found, null);
            assertEquals(2, registry.all().size());
            int bases = 0;
            for (SourceRegistry.Source source : registry.all()) {
                bases += source.parts.size();
                HashSet<String> tried = new HashSet<>();
                String payload = AutomaticIndex.nextIndexMagnet(source, tried);
                assertNotNull(payload);
                assertFalse(AutomaticIndex.namedIndex(payload));
                tried.add(payload);
                assertTrue(AutomaticIndex.namedIndex(AutomaticIndex.nextIndexMagnet(source, tried)));
            }
            assertEquals(1, bases);
        }
    }

    private File syntheticBundle() throws IOException {
        File bundle = temporary.newFile("two-libraries.zip");
        try (ZipOutputStream zip = new ZipOutputStream(new FileOutputStream(bundle))) {
            String flib = "01_flibusta_full/";
            String lib = "02_librusec_full/";
            torrent(zip, flib + "books", 500, FLIB);
            torrent(zip, flib + "index", 10, FLIB_INDEX);
            torrent(zip, lib + "base", 500, BASE);
            torrent(zip, lib + "index", 10, LIB_INDEX);
            torrent(zip, lib + "update", 50, UPDATE, "librusec_flib.inpx", "librusec_mhl.inpx");
            StringBuilder links = new StringBuilder();
            for (int i = 1; i <= 11; i++) {
                links.append(String.format(Locale.ROOT, "magnet:?xt=urn:btih:%040x&dn=update%d%n", i, i));
            }
            entry(zip, lib + "updates.txt", links.toString());
        }
        return bundle;
    }

    // Minimal one-piece metainfo with ASCII filenames and a dummy piece digest.
    private static void torrent(ZipOutputStream zip, String path, int size, String... names) throws IOException {
        StringBuilder data = new StringBuilder("d4:infod5:filesl");
        for (String name : names) {
            data.append("d6:lengthi").append(size).append("e4:pathl").append(name.length())
                    .append(':').append(name).append("ee");
        }
        data.append("e4:name4:test12:piece lengthi16384e6:pieces20:00000000000000000000ee");
        entry(zip, path + ".torrent", data.toString());
    }

    private static void entry(ZipOutputStream zip, String name, String content) throws IOException {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content.getBytes(StandardCharsets.UTF_8));
        zip.closeEntry();
    }
}
