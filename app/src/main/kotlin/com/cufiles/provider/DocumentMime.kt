package com.cufiles.provider

import com.cufiles.core.Paths

/**
 * 扩展名 → MIME 类型。
 *
 * ## 为什么自己写一份，而不是 `URLConnection.guessContentTypeFromName`
 *
 * 1. `URLConnection` 的映射表来自 JRE 的 `content-types.properties`，**Android 上
 *    只有几十条**（实测只认 `txt` / `html` / `jpg` / `png` / `gif` / `xml` 之类），
 *    剩下的一律 `null`。而 SAF 里 `COLUMN_MIME_TYPE` **不能为 null**：系统文件
 *    选择器拿它决定"这个文件能不能被目标应用打开"，`null` 会让条目直接消失。
 * 2. 本工程的 `data/FileEntry` 已经在 `extension` 上做过小写化，这里对齐同一个口径，
 *    避免"列表里显示成图片、SAF 里却是 octet-stream"。
 *
 * ## 为什么默认值是 `application/octet-stream` 而不是通配 [MIME_WILDCARD]
 *
 * [MIME_WILDCARD] 是**查询**用的通配（`ACTION_OPEN_DOCUMENT` 的 `type`），不是文档的类型。
 * 把一个文档宣称成 [MIME_WILDCARD] 会让系统把它当成"任何类型"，从而出现在任何过滤条件下 ——
 * 那是错的答案（它只有一个真实类型，我们只是不知道）。
 * `application/octet-stream` 是"未知二进制"的标准答案，语义诚实。
 *
 * ## 目录
 *
 * 目录的类型**恒为** [MIME_TYPE_DIR]（`vnd.android.document/directory`，
 * 由 `DocumentsContract` 定义）。这是硬契约：给目录别的 MIME 会让它变成
 * "可打开的文件"，点一下就报错。
 */
object DocumentMime {

    /** 目录的 MIME。取自 `DocumentsContract.Document.MIME_TYPE_DIR` 的字面值。 */
    const val MIME_TYPE_DIR: String = "vnd.android.document/directory"

    /** 未知类型。 */
    const val OCTET_STREAM: String = "application/octet-stream"

    /**
     * "任何类型"的通配。
     *
     * ## 为什么它必须是一个常量（而不是到处写字面量）
     *
     * 它的字面量是「星号、斜杠、星号」这三个**字符**。而 Kotlin 的块注释是
     * **可嵌套**的：只要注释正文里出现「斜杠、星号」这一对，就相当于又开了一层注释，
     * 于是整份文件会一直吃到 EOF、报 `Unclosed comment` —— **而且报错行号落在文件末尾，
     * 离真正的病灶几百行**，极难定位。
     *
     * 本工程 1.7.2 真踩过：KDoc 里举"只看图片"的例子（`image` + 通配字面量），
     * provider 与选择器共四个文件**同时**编译不过，报错却只在文件尾。
     *
     * 因此口径是：**注释里只提常量名 [MIME_WILDCARD]，代码里只写这个常量，
     * 任何注释正文都不得出现那三个字符**。
     */
    const val MIME_WILDCARD: String = "*/*"

    /** [MIME_WILDCARD] 的别名（"任意类型族"的读法；与它同源）。 */
    const val WILDCARD: String = MIME_WILDCARD

    /** 纯文本。 */
    const val TEXT_PLAIN: String = "text/plain"

    /**
     * 扩展名（小写、不含点）→ MIME。
     *
     * 表**刻意只收常见类型**：收得越全，维护成本越高，而"没收录"的后果只是
     * `application/octet-stream`（诚实）。这与本工程其他地方"不要编数据"的
     * 口径一致（见 `data/FileOperationError.SystemRestricted` 的说明）。
     */
    private val BY_EXTENSION: Map<String, String> = buildMap {
        // 图片
        put("jpg", "image/jpeg"); put("jpeg", "image/jpeg"); put("png", "image/png")
        put("gif", "image/gif"); put("webp", "image/webp"); put("bmp", "image/bmp")
        put("heic", "image/heic"); put("heif", "image/heif"); put("svg", "image/svg+xml")
        put("ico", "image/x-icon"); put("avif", "image/avif")
        // 视频
        put("mp4", "video/mp4"); put("m4v", "video/x-m4v"); put("mkv", "video/x-matroska")
        put("webm", "video/webm"); put("avi", "video/x-msvideo"); put("mov", "video/quicktime")
        put("3gp", "video/3gpp"); put("ts", "video/mp2t"); put("flv", "video/x-flv")
        // 音频
        put("mp3", "audio/mpeg"); put("m4a", "audio/mp4"); put("aac", "audio/aac")
        put("flac", "audio/flac"); put("wav", "audio/x-wav"); put("ogg", "audio/ogg")
        put("opus", "audio/opus"); put("mid", "audio/midi"); put("amr", "audio/amr")
        // 文本 / 文档
        put("txt", TEXT_PLAIN); put("log", TEXT_PLAIN); put("md", TEXT_PLAIN)
        put("json", "application/json"); put("xml", "application/xml")
        put("html", "text/html"); put("htm", "text/html"); put("css", "text/css")
        put("csv", "text/csv"); put("yaml", "application/yaml"); put("yml", "application/yaml")
        put("js", "application/javascript"); put("kt", TEXT_PLAIN); put("java", TEXT_PLAIN)
        put("c", TEXT_PLAIN); put("h", TEXT_PLAIN); put("cpp", TEXT_PLAIN)
        put("py", TEXT_PLAIN); put("sh", "application/x-sh"); put("ini", TEXT_PLAIN)
        put("properties", TEXT_PLAIN); put("toml", "application/toml")
        // PDF / Office
        put("pdf", "application/pdf")
        put("doc", "application/msword")
        put("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document")
        put("xls", "application/vnd.ms-excel")
        put("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet")
        put("ppt", "application/vnd.ms-powerpoint")
        put("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation")
        put("epub", "application/epub+zip")
        // 压缩
        put("zip", "application/zip"); put("rar", "application/vnd.rar")
        put("7z", "application/x-7z-compressed"); put("tar", "application/x-tar")
        put("gz", "application/gzip"); put("bz2", "application/x-bzip2")
        put("xz", "application/x-xz"); put("zst", "application/zstd")
        // 安装包 / 二进制
        put("apk", "application/vnd.android.package-archive")
        put("aab", "application/octet-stream")
        put("dex", "application/x-dex")
        put("so", "application/x-sharedlib")
        put("bin", OCTET_STREAM)
        // 字体
        put("ttf", "font/ttf"); put("otf", "font/otf"); put("woff", "font/woff")
        put("woff2", "font/woff2")
        put("ttc", "font/collection"); put("otc", "font/collection"); put("vf", "font/sfnt")
        put("sfnt", "font/sfnt"); put("eot", "application/vnd.ms-fontobject")
    }

    /**
     * 按文件名（或扩展名）猜 MIME。
     *
     * @param name 文件名 / 目录名；也可以直接传扩展名（`"png"`）。
     * @return 命中表则返回具体类型，否则 [OCTET_STREAM]。**永不返回 `null`**
     *   （SAF 的 `COLUMN_MIME_TYPE` 不能为 null）。
     */
    fun of(name: String): String = BY_EXTENSION[Paths.extension(name)] ?: OCTET_STREAM

    /** 目录 / 文件的类型：目录恒为 [MIME_TYPE_DIR]，文件走 [of]。 */
    fun of(name: String, isDirectory: Boolean): String =
        if (isDirectory) MIME_TYPE_DIR else of(name)

    /**
     * 该 MIME 是不是"可以用文本方式打开"。
     *
     * 只有 `openDocument` 需要区分它吗？不 —— `openDocument` 一律 `"r"` 模式打开，
     * 与类型无关。这个函数的真实用途是**诊断**：把"我们宣称成文本 / 实际是二进制"
     * 这类不一致在日志里说清楚（见 `CuFilesDocumentsProvider` 的 `TAG` 说明）。
     */
    fun isText(mime: String): Boolean =
        mime == TEXT_PLAIN || mime.startsWith("text/") ||
            mime == "application/json" || mime == "application/xml" ||
            mime == "application/yaml" || mime == "application/toml" ||
            mime == "application/javascript"

    /**
     * 一个目录下可能出现的 MIME 集合（`COLUMN_MIME_TYPES`，`DocumentsContract`
     * 允许根 / 目录声明它，供系统做"这个目录里有没有我想要的文件"的预筛）。
     *
     * 返回 `null` 表示**不声明**（系统会自己去列目录）。我们选择不声明：
     * 任何一个真实目录里都可能有上表之外的类型，声明一个子集等于向系统撒谎，
     * 而系统据此把整个根过滤掉是最糟的后果。
     */
    fun directoryMimeTypes(): String? = null
}
