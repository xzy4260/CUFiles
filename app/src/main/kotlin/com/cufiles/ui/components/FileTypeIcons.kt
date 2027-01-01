package com.cufiles.ui.components

import com.cufiles.R
import com.cufiles.data.FileEntry
import com.cufiles.data.MimeTypes

/**
 * 0.1.78：文件条目识别大类。
 *
 * 只由扩展名 / MIME 决定，不碰界面；[fileTypeSymbol] / [fileTypeTint] 都从这里取，
 * 保证「图标」与「颜色」永远属于同一类，不会出现图片扩展名拿到文档颜色之类的漂移。
 */
internal enum class FileKind {
    DIRECTORY,
    IMAGE,
    VIDEO,
    AUDIO,
    DOCUMENT,
    PRESENTATION,
    WEB,
    CODE,
    ARCHIVE,
    PACKAGE,
    EBOOK,
    KEY,
    SUBTITLE,
    PLAYLIST,
    EMAIL,
    CONTACTS,
    LINK,
    FONT,
    DATABASE,
    UNKNOWN,
}

/**
 * 0.1.78：扩展名 → 类型大类的**唯一**真值表。
 *
 * 覆盖常见媒体 / 办公 / 代码 / 压缩包 / 安装包 / 电子书 / 证书 / 字幕 / 播放列表 /
 * 邮件 / 联系人 / 字体 / 数据库等 300+ 扩展名（全部小写、不含点）。
 * 集合之间互斥（由 `FileTypeCatalogTest` 守门），分类顺序就是优先级。
 */
internal object FileTypeCatalog {
    val image: Set<String> = setOf(
        "jpg", "jpeg", "jpe", "jfif", "png", "apng", "gif", "webp", "bmp", "dib",
        "svg", "svgz", "ico", "cur", "heic", "heif", "avif", "tif", "tiff", "jxl",
        "psd", "ai", "eps", "indd", "xcf", "kra", "sketch", "fig", "xd",
        "raw", "dng", "cr2", "cr3", "crw", "nef", "nrw", "arw", "srf", "sr2",
        "orf", "rw2", "raf", "pef", "srw", "3fr", "erf", "kdc", "mrw", "x3f",
        "tga", "pcx", "ppm", "pgm", "pbm", "pnm", "exr", "hdr", "qoi", "jp2", "j2k",
        "pam", "pfm", "dds", "xbm", "xpm", "ras", "jpf", "jpc", "jpx",
    )

    val video: Set<String> = setOf(
        "mp4", "m4v", "mkv", "webm", "avi", "mov", "qt", "wmv", "flv", "f4v",
        "mpg", "mpeg", "mpe", "m2v", "3gp", "3g2", "m2ts", "mts", "vob",
        "ogv", "ogm", "rmvb", "rm", "asf", "divx", "xvid", "mxf", "m2p", "m2t",
        "dv", "yuv", "amv", "svi", "r3d", "braw", "insv", "lrv",
    )

    val audio: Set<String> = setOf(
        "mp3", "flac", "wav", "wave", "aac", "ogg", "oga", "opus", "m4a", "m4b",
        "wma", "aiff", "aif", "aifc", "ape", "alac", "wv", "tta", "tak", "dsf",
        "dff", "mid", "midi", "kar", "amr", "awb", "mp2", "mpga", "ac3", "eac3",
        "dts", "mka", "ra", "au", "snd", "caf", "3ga", "aup", "aup3",
        "mp1", "mpc", "m4p", "weba", "w64", "m4r", "adts", "loas", "oma", "at3", "mlp", "thd", "dtshd",
    )

    val presentation: Set<String> = setOf(
        "ppt", "pptx", "pptm", "pps", "ppsx", "ppsm", "pot", "potx", "potm",
        "odp", "otp", "dps", "dpt", "impress", "sxi", "shw",
    )

    val web: Set<String> = setOf(
        "html", "htm", "xhtml", "xht", "mhtml", "mht", "shtml", "shtm", "dhtml",
        "php", "php3", "php4", "php5", "phtml", "asp", "aspx", "jsp", "jspx",
        "cgi", "wasm",
    )

    val code: Set<String> = setOf(
        "kt", "kts", "java", "scala", "groovy", "gradle", "py", "pyw", "pyi", "rb",
        "js", "mjs", "cjs", "jsx", "ts", "tsx", "c", "cc", "cpp", "cxx",
        "c++", "h", "hh", "hpp", "hxx", "cs", "go", "rs", "swift", "dart", "lua",
        "pl", "pm", "r", "m", "mm", "sql", "sh", "bash", "zsh", "fish", "ksh",
        "ps1", "psm1", "psd1", "bat", "cmd", "vbs", "vb", "csproj", "sln",
        "json", "jsonc", "json5", "xml", "xsd", "xsl", "xslt", "yaml", "yml",
        "toml", "ini", "conf", "cfg", "properties", "env", "proto", "graphql",
        "gql", "vue", "svelte", "astro", "asm", "s", "f", "f90", "for", "pas",
        "d", "nim", "zig", "v", "sol", "clj", "cljs", "erl", "hrl", "ex", "exs",
        "hs", "ml", "mli", "fs", "fsx", "jl", "tcl", "awk", "sed", "cmake", "mk",
        "makefile", "dockerfile", "gitignore", "editorconfig", "lock",
    )

    val document: Set<String> = setOf(
        "pdf", "doc", "docx", "docm", "dot", "dotx", "odt", "ott", "rtf",
        "wpt", "txt", "text", "md", "markdown", "mdown", "mkd", "log", "csv",
        "tsv", "xls", "xlsx", "xlsm", "xlsb", "xlt", "xltx", "xltm", "ods", "ots",
        "numbers", "et", "ett", "dif", "sylk", "wpd", "wps", "abw", "pages",
        "xps", "oxps", "tex", "latex", "bib", "rst", "adoc", "org", "nfo", "readme",
        "me", "1st", "changelog", "license", "copying",
    )

    val archive: Set<String> = setOf(
        "zip", "zipx", "rar", "7z", "tar", "gz", "gzip", "bz2", "bzip2", "xz",
        "zst", "zstd", "lz", "lzma", "lzo", "lz4", "z", "tgz", "tbz", "tbz2",
        "txz", "tzst", "tlz", "cab", "arj", "ace", "arc", "lha", "lzh", "sit",
        "sitx", "sea", "jar", "war", "ear", "sar", "aar", "xpi", "crx",
        "iso", "img", "vhd", "vhdx", "vmdk", "vdi", "qcow", "qcow2",
        "wim", "esd", "swm", "pak", "nrg", "mds", "ccd",
    )

    val packageInstaller: Set<String> = setOf(
        "apk", "xapk", "apks", "apkm", "aab", "ipa", "hap", "app", "sis", "sisx",
        "jad", "cod", "alx", "axf", "bar",
        // 0.1.79：桌面/系统安装包也归入 PACKAGE（包装盒图标），不再混在压缩包。
        "exe", "com", "msi", "msp", "msu", "appx", "msix",
        "deb", "rpm", "pkg", "mpkg", "snap", "flatpak", "appimage", "eopkg", "xbps",
        "dmg",
    )

    val ebook: Set<String> = setOf(
        "epub", "mobi", "azw", "azw3", "azw4", "fb2", "fbz", "djvu", "djv",
        "cbz", "cbr", "cb7", "cbt", "chm", "ibooks", "lit", "prc", "pdb",
        "tcr", "kfx", "azw8", "opf",
    )

    val key: Set<String> = setOf(
        "pem", "key", "crt", "cer", "der", "p12", "pfx", "p7b", "p7c", "p8",
        "jks", "bks", "keystore", "truststore", "asc", "gpg", "pgp", "ppk",
        "pub", "sig", "csr", "crl", "kdbx", "kdb", "age",
    )

    val subtitle: Set<String> = setOf(
        "srt", "ass", "ssa", "vtt", "sub", "smi", "smil", "sbv", "scc", "stl",
        "lrc", "ttml", "dfxp", "pjs", "psb", "rt", "idx", "sup", "usf",
    )

    val playlist: Set<String> = setOf(
        "m3u", "m3u8", "pls", "cue", "xspf", "wpl", "asx", "ram",
    )

    val email: Set<String> = setOf(
        "eml", "emlx", "msg", "mbox", "mbx", "olm", "pst", "ost", "nsf", "edb",
    )

    val contacts: Set<String> = setOf("vcf", "vcard", "vcal", "ics", "ical", "ifb")

    val link: Set<String> = setOf(
        "url", "webloc", "lnk", "desktop", "alias", "appref-ms", "website",
    )

    val font: Set<String> = setOf(
        "ttf", "otf", "ttc", "otc", "woff", "woff2", "eot", "fon", "fnt", "pfb",
        "afm", "dfont", "sfnt", "vf", "pfa", "bdf", "pcf", "cff", "cid", "t1", "t42", "pfr",
    )

    val database: Set<String> = setOf(
        "db", "db3", "sqlite", "sqlite3", "sqlite2", "mdb", "accdb", "accde",
        "accdt", "dbf", "frm", "ibd", "myd", "myi", "ndf", "ldf", "mdf",
        "dump", "sqlitedb", "realm", "leveldb", "rdb", "aof", "h2",
    )

    /** 所有已识别扩展名（去重、小写）。 */
    val all: Set<String> = buildSet {
        addAll(image); addAll(video); addAll(audio); addAll(presentation)
        addAll(web); addAll(code); addAll(document); addAll(ebook); addAll(archive)
        addAll(packageInstaller); addAll(key); addAll(subtitle); addAll(playlist)
        addAll(email); addAll(contacts); addAll(link); addAll(font); addAll(database)
    }

    fun kindOfExtension(extension: String): FileKind {
        val ext = extension.lowercase().removePrefix(".")
        if (ext.isEmpty()) return FileKind.UNKNOWN
        return when (ext) {
            in image -> FileKind.IMAGE
            in video -> FileKind.VIDEO
            in audio -> FileKind.AUDIO
            in presentation -> FileKind.PRESENTATION
            in web -> FileKind.WEB
            in code -> FileKind.CODE
            in document -> FileKind.DOCUMENT
            in ebook -> FileKind.EBOOK
            in archive -> FileKind.ARCHIVE
            in packageInstaller -> FileKind.PACKAGE
            in key -> FileKind.KEY
            in subtitle -> FileKind.SUBTITLE
            in playlist -> FileKind.PLAYLIST
            in email -> FileKind.EMAIL
            in contacts -> FileKind.CONTACTS
            in link -> FileKind.LINK
            in font -> FileKind.FONT
            in database -> FileKind.DATABASE
            else -> FileKind.UNKNOWN
        }
    }

    fun kindOfMime(mimeType: String?): FileKind {
        val mime = mimeType?.lowercase() ?: return FileKind.UNKNOWN
        return when {
            mime.startsWith("image/") -> FileKind.IMAGE
            mime.startsWith("video/") -> FileKind.VIDEO
            mime.startsWith("audio/") -> FileKind.AUDIO
            mime.contains("presentation") || mime.contains("powerpoint") ||
                mime.contains("opendocument.presentation") -> FileKind.PRESENTATION
            mime == "text/html" || mime == "application/xhtml+xml" -> FileKind.WEB
            mime.contains("epub") || mime.contains("mobipocket") || mime.contains("amazon.ebook") ||
                mime.contains("fictionbook") || mime.contains("comicbook") ||
                mime.contains("x-djvu") || mime == "image/vnd.djvu" -> FileKind.EBOOK
            mime == "application/pdf" ||
                mime.contains("msword") || mime.contains("wordprocessingml") ||
                mime.contains("ms-excel") || mime.contains("spreadsheetml") ||
                mime.contains("opendocument.text") || mime.contains("opendocument.spreadsheet") ||
                mime.startsWith("text/") || mime == "application/rtf" ||
                mime == "application/json" || mime == "application/xml" ||
                mime == "application/yaml" || mime == "application/toml" -> FileKind.DOCUMENT
            mime.contains("android.package-archive") || mime.contains("xapk") -> FileKind.PACKAGE
            mime.contains("zip") || mime.contains("rar") || mime.contains("7z") ||
                mime.contains("tar") || mime.contains("gzip") || mime.contains("bzip") ||
                mime.contains("xz") || mime.contains("compressed") ||
                mime.contains("java-archive") || mime.contains("iso9660") ||
                mime.contains("debian-package") || mime.contains("x-rpm") ||
                mime.contains("x-msi") || mime.contains("appx") || mime.contains("msix") ||
                mime.contains("diskimage") || mime.contains("vmdk") || mime.contains("x-vhd") -> FileKind.ARCHIVE
            mime.startsWith("font/") || mime.contains("font") -> FileKind.FONT
            mime.contains("x-pkcs12") || mime.contains("pkix") || mime.contains("pgp") ||
                mime.contains("x509") || mime.contains("pkcs") || mime.contains("pem") ||
                mime.contains("keystore") || mime.contains("keepass") ||
                mime.contains("putty") || mime.contains("ssh-key") -> FileKind.KEY
            mime.startsWith("message/") || mime.contains("mbox") || mime.contains("outlook") -> FileKind.EMAIL
            mime == "text/vcard" || mime == "text/x-vcard" || mime == "text/calendar" -> FileKind.CONTACTS
            mime == "text/uri-list" || mime.contains("x-ms-shortcut") || mime.contains("x-desktop") -> FileKind.LINK
            mime.contains("sqlite") || mime.contains("ms-access") || mime.contains("x-dbf") -> FileKind.DATABASE
            mime == "application/x-subrip" || mime == "text/x-ssa" || mime == "text/vtt" -> FileKind.SUBTITLE
            mime.contains("mpegurl") || mime.contains("scpls") || mime.contains("xspf") ||
                mime == "application/x-cue" -> FileKind.PLAYLIST
            mime.contains("javascript") || mime.contains("typescript") ||
                mime.contains("x-kotlin") || mime.contains("x-java-source") ||
                mime.contains("x-python") || mime.contains("x-ruby") || mime.contains("x-go") ||
                mime.contains("x-rust") || mime.contains("x-csharp") || mime.contains("x-swift") ||
                mime == "application/sql" || mime == "application/x-sh" ||
                mime == "application/x-bat" || mime == "application/dart" ||
                mime.contains("x-c") || mime.contains("x-lua") || mime.contains("x-perl") ||
                mime.contains("x-r") || mime == "application/x-object" ||
                mime == "application/x-archive" -> FileKind.CODE
            else -> FileKind.UNKNOWN
        }
    }
}

/** Android 安装包扩展名（0.1.79：使用 Android 机器人专属图标，一眼可辨）。 */
internal val AndroidPackageExtensions: Set<String> = setOf("apk", "aab") + com.cufiles.data.splitApkExtensions

/**
 * 0.1.79：部分类型改用专属矢量资源（比通用符号更直观）。
 *
 * - Android 安装包 → Android 机器人；
 * - 其它安装包 → 包装盒；
 * - 网页 → 地球经纬线；
 * - 字体 → 字母 A；
 * - 数据库 → 圆柱数据库。
 * 其余类型返回 `null`，继续用 Miuix 符号（[fileTypeSymbol]）。
 */
fun fileTypeIconRes(entry: FileEntry): Int? = when (fileKind(entry)) {
    FileKind.PACKAGE -> if (entry.extension in AndroidPackageExtensions) {
        R.drawable.ic_file_android_package
    } else {
        R.drawable.ic_file_package
    }
    FileKind.WEB -> R.drawable.ic_file_web
    FileKind.FONT -> R.drawable.ic_file_font
    FileKind.DATABASE -> R.drawable.ic_file_database
    else -> null
}

/** 条目类型大类（0.1.78：先看扩展名，扩展名未收录再看 MIME，最后归未知）。 */
internal fun fileKind(entry: FileEntry): FileKind {
    if (entry.isDirectory) return FileKind.DIRECTORY
    val byExtension = FileTypeCatalog.kindOfExtension(entry.extension)
    if (byExtension != FileKind.UNKNOWN) return byExtension
    val byMime = FileTypeCatalog.kindOfMime(entry.mimeType)
    if (byMime != FileKind.UNKNOWN) return byMime
    // 0.1.78：MimeTypes 已扩充；即使 FileEntry 来自未填 mimeType 的构造点（测试 / 旧存档），
    // 也按文件名再推一次 MIME，保证新扩展名在列表里同样能拿到正确图标。
    val inferred = FileTypeCatalog.kindOfMime(MimeTypes.of(entry.name))
    return if (inferred != FileKind.UNKNOWN) inferred else FileKind.UNKNOWN
}
