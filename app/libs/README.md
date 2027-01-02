# Zip4j 2.12.0

`zip4j-2.12.0.jar` provides ZIP password handling and AES-encrypted ZIP creation for the offline Android build.

- [Maven Central artifact](https://repo.maven.apache.org/maven2/net/lingala/zip4j/zip4j/2.12.0/zip4j-2.12.0.jar)
- [Upstream project](https://github.com/srikanth-lingala/zip4j), Srikanth Reddy Lingala and contributors
- Apache License 2.0, see `zip4j-LICENSE.txt`
- SHA-256 `952cb751cd8ea7ec0397edc598ba8c9c772bdb4ab8caf4aa36f32653f0ce8cfa`

# Android apksig 9.5.3

`apksig-9.5.3.jar` verifies signatures of APK files selected for preview. The artifact is the same one used by the Android build tools in this project.

- [Google Maven](https://dl.google.com/dl/android/maven2/com/android/tools/build/apksig/9.5.3/apksig-9.5.3.jar)
- Apache 2.0, see `apksig-LICENSE.txt`
- SHA-256 `7ae2e5980c77d853e3513074ee7c822bbdcdcde1668889d17faa7fe8bc8aa821`

## Network storage

Unmodified libraries for offline builds. AndroidX Browser, OkHttp and Okio are licensed under Apache 2.0. JSON-java is used only in JVM tests. See [checksums](network/SHA256SUMS).

- [AndroidX Browser 1.9.0](https://dl.google.com/dl/android/maven2/androidx/browser/browser/1.9.0/browser-1.9.0.aar) provides Auth Tab and Custom Tabs for Microsoft sign-in.
- [OkHttp 4.12.0](https://repo.maven.apache.org/maven2/com/squareup/okhttp3/okhttp/4.12.0/)
- [Okio JVM 3.16.4](https://repo.maven.apache.org/maven2/com/squareup/okio/okio-jvm/3.16.4/)
- [JSON-java 20250517](https://repo.maven.apache.org/maven2/org/json/json/20250517/)
- [MBassador 1.3.0](https://repo.maven.apache.org/maven2/net/engio/mbassador/1.3.0/) supplies SMBJ's event bus under the MIT license.

## Markdown preview

`markdown/` contains the unmodified CommonMark Java 0.33.0 parser and its tables, strikethrough and task list extensions from [Maven Central](https://repo.maven.apache.org/maven2/org/commonmark/). See [LICENSE.txt](markdown/LICENSE.txt) and [SHA256SUMS](markdown/SHA256SUMS). The editor renders the resulting HTML in the system WebView.

## Read-only media viewers

`viewer/` contains unmodified Android libraries for offline builds. Exact checksums are in [viewer/SHA256SUMS](viewer/SHA256SUMS). Verify them with `sha256sum -c SHA256SUMS` from that directory. These dependencies are licensed under Apache 2.0, see [the license text](../src/main/assets/licenses/Apache-2.0.txt).

| Components | Versions | Repository |
| --- | --- | --- |
| AndroidX Media3 common, container, database, datasource, decoder, extractor, exoplayer | 1.11.2 | [Google Maven](https://dl.google.com/dl/android/maven2/androidx/media3/) |
| AndroidX ExifInterface | 1.4.2 | [Google Maven](https://dl.google.com/dl/android/maven2/androidx/exifinterface/exifinterface/1.4.2/exifinterface-1.4.2.aar) |
| AndroidSVG | 1.4 | [Maven Central](https://repo.maven.apache.org/maven2/com/caverock/androidsvg-aar/1.4/) |
| Guava and failureaccess | 33.3.1-android and 1.0.2 | [Maven Central](https://repo.maven.apache.org/maven2/com/google/guava/) |

See also [FFmpeg](../../third_party/ffmpeg/README.md) for the native image and audio libraries.
