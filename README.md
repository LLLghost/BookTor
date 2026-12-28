# Booktor

[Local Flibusta and Librusec test instructions (Russian)](local-check/README.md)

[Читать по-русски](README.ru.md)

Booktor is an Android app for browsing book catalogs and downloading individual books from BitTorrent archives. If a torrent includes an INPX index, Booktor can build a local catalog and fetch only the torrent pieces needed for the selected book instead of downloading the entire archive. It also supports OPDS catalogs.

## Quick start

1. Install the APK from [GitHub Releases](https://github.com/LLLghost/KnigoTorrent/releases) or [build it from source](#build-from-source). New builds use beta version numbers. If the current beta is not listed yet, build it from source.
2. Open **Catalog (Каталог)**, tap **Add a source (Добавить источник)** or **+**, and select a ZIP file, torrent file, magnet link, or OPDS catalog.
3. Find a book and open its details. Choose **Download book**, **Choose an edition**, or **Download collection**, then select the language, edition, or format as prompted. Downloaded books appear on the **Shelf (Полка)**.

Booktor is in beta. **0.1.0-beta.1** is newer than **2.4.2** on Android: the internal build number increased from 20 to 21. An in-place update still requires the same application ID and signing key. See [update compatibility (Russian)](RELEASING.md#совместимость-с-предыдущими-apk).

The interface follows Android's primary language by default: Russian for Russian, English otherwise. Choose **Settings → App language** to override it. This does not change book titles or the languages of editions.

Indexing runs in the background while the app is minimized. Allow notifications when prompted to see indexing progress. Android can still limit background work; if indexing is interrupted, reopen Booktor to resume the saved queue.

BookTor automatically checks all indexed libraries in the background, using Wi-Fi by default. It retrieves FantLab bibliographies for prolific authors listed in Cyrillic, checks their works across all libraries and continues looking up individual books. Change the network, require charging or disable this under **Settings → Automatic rating updates**. Sorting by rating uses stored scores and checks up to 12 unrated works at a time while you browse. The app includes a small offline selection from Open Library. In **Settings → Book ratings**, you can disable online checks for the list, download a ratings pack or let Booktor update it automatically on unmetered Wi-Fi. A local `.jsonl.gz` can still be imported manually. FantLab remains the preferred rating source; when no matching local rating is available, Booktor can look it up online.

**Discover** shows named shelves from your catalogs and public lists from Open Library. Booktor matches online lists to locally available books. Recent download genres affect shelf order on the device; download history does not leave the app.

[User guide (Russian)](USAGE.md) · [Changelog (Russian)](CHANGELOG.md) · [Contributing (Russian)](CONTRIBUTING.md)

## Requirements and limitations

- Android 8.0+ (API 26) on **ARM64** or **x86-64**. On Android 8–9, you select the destination for a single file when saving it. Saving a multi-file audiobook requires Android 10 or later.
- Booktor supports ZIP/ZIP64, ISO 9660/Joliet, OPDS 1.2/2.0 and single-volume, unencrypted RAR4 archives. RAR5, multi-volume RAR, and encrypted RAR are not supported.
- You can search imported torrent catalogs offline. Downloading a book that is not cached requires available peers. BitTorrent transfers whole pieces, so the transfer size can exceed the book size.
- The APK does not include books, catalogs, torrent files, or magnet links. Add only sources and materials you are allowed to use.
- Online metadata lookup uses FantLab and Open Library. For details about network requests and OPDS authentication, see the [privacy notes (Russian)](SECURITY.md#приватность).

## Build from source

Install **JDK 17**, **Android SDK Platform 35**, and **Build Tools 35.0.0**. Set `ANDROID_HOME` or set `sdk.dir` in an untracked `local.properties` file. The first build needs internet access to fetch tools and dependencies, including JARs from FrostWire's Maven repository.

```sh
./gradlew assembleDebug
```

On Windows, use `gradlew.bat assembleDebug`. The APK is in `app/build/outputs/apk/debug/`. This is a debug build, not a signed release.

Gradle generates a local debug key automatically. To install a build alongside the main app, add `-PparallelInstall`. See the [release checklist (Russian)](RELEASING.md#совместимость-с-предыдущими-apk) for update compatibility and package suffixes.

## License

Booktor's own code is released under the [MIT License](LICENSE). Dependencies have their own licenses. All builds include Junrar under separate UnRAR terms. See the [dependency breakdown (Russian)](docs/dependencies.md) and the third-party notices in the source and APK.
