package com.cufiles.core

import java.io.InputStream

/**
 * 「这个文件能不能按文本打开」的**纯判据**（0.1.24 t14 ①）。
 *
 * ## 用户要求（逐条对应）
 *
 * > 「**只在需要打开时探测**，不为渲染目录列表逐文件读取内容」
 * > 「无法确定时提供『**作为文本打开**』和『使用其他应用打开**』，**不擅自用乱码覆盖文件**」
 *
 * ## 为什么判据要单独抽成一个 object（而不是写在 `BrowserState` 里）
 *
 * 三条理由，每条都是本轮的既有教训：
 *
 * | 理由 | 对应教训 |
 * |---|---|
 * | **纯函数可 JVM 单测** | 不必起设备就能覆盖"什么算文本"的全部边界 |
 * | **渲染侧与探测侧共用同一份** | t3 第 4 层守门的形态（两份判据会漂） |
 * | **不把判据放进 `data/`** | `MimeTypes` 在 `data/NativeFileRepository.kt`，那个文件不属于我 |
 *
 * ## 三态而不是二态
 *
 * [OpenKind.UNKNOWN] 是刻意存在的：把"读不到"强行归进"不能"
 * 会让用户看到**假的确定性**。见 `BrowserState.probeOpenKind` 的 KDoc。
 */
/**
 * 一个条目「能不能当文本打开」的三态（0.1.24 t14 ① 用户要求的三岔）。
 *
 * ## 为什么需要第三态 [UNKNOWN]，而不是二值
 *
 * 用户原话：「**无法确定时**提供『作为文本打开』和『使用其他应用打开』，
 * **不擅自用乱码覆盖文件**」。
 *
 * 二值化（能/不能）会把"读不到内容"（传输端点未接入、权限不足、IO 失败）
 * 强行归进"不能" ⇒ 用户看到一个**假的确定性结论**。
 * 三态把"不知道"单独拿出来 ⇒ 界面可以给出**两个选项**让用户决定。
 *
 * ## 为什么它定义在 `core/` 而不是 `ui/browser/`
 *
 * 判据（读文件头、看 MIME）**不渲染任何东西** —— 它属于"能不能打开"的
 * 领域模型，不属于界面。与 `fileops` 的 `TextSniffer` 同类。
 * 放在 `ui/` 会让 `SkeletonConsistencyGuardTest` 的问题（"这个文件画的是页还是行"）
 * 无法回答 —— 它两者都不是。
 */
enum class OpenKind {
    /** 判定为文本：直接进编辑器。 */
    TEXT,

    /** 判定为非文本（二进制 / 已知不可编辑 MIME）：明确拒绝并说明原因。 */
    BINARY,

    /** **判不出来**：给用户两个选择，不擅自处置。 */
    UNKNOWN,
}

internal object TextOpenPolicy {

    /** 嗅探时最多读多少字节。 */
    const val SNIFF_BYTES: Int = 8 * 1024

    /**
     * 已知的**文本**扩展名（小写、不含点）。
     *
     * 为什么列白名单而不是"不在二进制名单里就当文本"：
     * 磁盘上任意扩展名都可能出现（`a.xyz`），**默认当文本会让编辑器打开一堆乱码**；
     * 而默认"不知道" ⇒ 用户拿到两个选择 ⇒ 那正是用户要求的处置方式。
     */
    private val TEXT_EXTENSIONS: Set<String> = setOf(
        "txt", "md", "markdown", "log", "csv", "tsv",
        "json", "jsonc", "json5", "yaml", "yml", "toml", "ini", "conf", "cfg", "properties",
        "xml", "html", "htm", "css", "scss", "less",
        "js", "mjs", "cjs", "ts", "tsx", "jsx",
        "kt", "kts", "java", "py", "rb", "go", "rs", "c", "h", "cpp", "hpp", "cs", "swift",
        "sh", "bash", "zsh", "fish", "bat", "cmd", "ps1",
        "sql", "gql", "graphql",
        "gradle", "mk", "makefile", "cmake", "dockerfile", "gitignore", "editorconfig",
        "svg", "srt", "vtt", "asc", "pem",
    )

    /**
     * **弱**文本扩展名：**必须**先嗅探内容，不能只凭后缀判文本（0.1.27，用户实测缺陷）。
     *
     * ## 为什么 `.txt` 之类要单独列
     *
     * 用户实测：`fake.txt`（200B 纯二进制）被当文本打开，显示乱码。
     * 根因：`.txt` 命中 [TEXT_EXTENSIONS] ⇒ `decideByName` 返回 `TEXT`
     * ⇒ **调用方直接 return，内容嗅探被完全跳过**。
     *
     * 而 `.txt` / `.log` / `.csv` / `.md` 这些是**用户最容易随手改名**的扩展名 ——
     * 一个 PNG 被叫 `不重要的文件.txt` 是极常见的场景。
     *
     * ## 为什么源码扩展名（`.kt` / `.json` / `.py`）保持快速通道
     *
     * 因为它们**几乎不可能**被误改成二进制文件，而且**列表里它们占多数** ——
     * 每个都嗅探会让"点开一堆源码"变慢。
     *
     * **⇒ 判据：后缀的"可伪造性"决定要不要嗅探。**
     * - 强（`.kt`/`.json`/`.xml`/`.py`…）：语法严格，误命名罕见 ⇒ 快速通道
     * - **弱（`.txt`/`.log`/`.md`/`.csv`/`.tsv`/`.ini`/`.conf`…）：任意内容都能叫这个名 ⇒ 必须嗅探**
     *
     * ⚠️ 而返回 `null` 的含义是**"我判不出来，请调用方继续嗅探"** ——
     * 那正是 [decideByName] 的既有契约（见它的 KDoc）。
     */
    private val WEAK_TEXT_EXTENSIONS: Set<String> = setOf(
        "txt", "text", "log", "md", "markdown", "csv", "tsv",
        "ini", "conf", "cfg", "properties", "srt", "vtt", "asc",
    )

    /**
     * 已知的**二进制**扩展名 —— 命中就直接判 `BINARY`，**连嗅探都不做**（省一次 I/O）。
     *
     * 只列"确定不可能是文本"的：图片 / 音视频 / 压缩包 / 安装包 / 数据库 / 字体。
     * **不列** `pdf`、`docx` 这类"内含文本但不可当纯文本编辑"的 —— 它们走嗅探后的
     * `UNKNOWN`（用户可自行选「作为文本打开」，那是他自己的决定）。
     */
    private val BINARY_EXTENSIONS: Set<String> = setOf(
        "jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "ico", "tiff",
        "mp4", "mkv", "webm", "avi", "mov", "wmv", "flv", "m4v",
        "mp3", "flac", "wav", "ogg", "m4a", "aac", "opus", "amr",
        "zip", "rar", "7z", "tar", "gz", "bz2", "xz", "zst",
        "apk", "aab", "jar", "dex", "so", "dll", "exe", "dylib",
        "db", "sqlite", "sqlite3", "realm",
        "ttf", "otf", "woff", "woff2", "eot",
        "class", "o", "a", "bin", "dat",
    )

    /**
     * 用**名称与 MIME** 判定；判不出来返回 `null`（调用方继续嗅探）。
     *
     * ## 为什么返回可空而不是直接给 `TEXT` / `BINARY`
     *
     * 名称只覆盖到"有扩展名且在那个名单里"的情形。`README`、`Makefile`、
     * 无扩展名脚本都是常见文本 —— **它们必须落到嗅探**，而不是被名称判死。
     *
     * @param name 文件名（含扩展名）。
     * @param mimeType 列表已给出的 MIME（可能为 `null`，远端条目通常没有）。
     */
    fun decideByName(name: String, mimeType: String?): OpenKind? {
        val ext = Paths.extension(name)
        // ① 扩展名白名单 / 黑名单（最便宜）
        if (ext.isNotEmpty()) {
            // ⚠️ 弱扩展名**先返回 null**（迫使调用方嗅探），
            //    见 [WEAK_TEXT_EXTENSIONS] 的推导：`.txt` 里可能是二进制。
            if (ext in WEAK_TEXT_EXTENSIONS) return null
            if (ext in TEXT_EXTENSIONS) return OpenKind.TEXT
            if (ext in BINARY_EXTENSIONS) return OpenKind.BINARY
        }
        // ② MIME 前缀：`text/*` 确定是文本（比扩展名更权威）
        if (mimeType != null && mimeType.startsWith("text/", ignoreCase = true)) {
            return OpenKind.TEXT
        }
        // ③ 常见"结构化文本"的 MIME（JSON/XML/SVG/JS）—— 它们不是 `text/*` 前缀
        if (mimeType != null) {
            val lower = mimeType.lowercase()
            if (lower in STRUCTURED_TEXT_MIMES) return OpenKind.TEXT
            if (lower.startsWith("image/") || lower.startsWith("video/") ||
                lower.startsWith("audio/")
            ) {
                return OpenKind.BINARY
            }
        }
        // ④ 判不出来 ⇒ 交给嗅探
        return null
    }

    /** 非 `text/` 前缀、但确定可以当纯文本编辑的 MIME。 */
    private val STRUCTURED_TEXT_MIMES: Set<String> = setOf(
        "application/json",
        "application/xml",
        "application/javascript",
        "application/x-javascript",
        "application/x-sh",
        "application/sql",
        "image/svg+xml",
    )

    /**
     * 嗅探判据：**只认"像文本"的否定条件**。
     *
     * | 条件 | 结论 | 为什么 |
     * |---|---|---|
     * | 含 `NUL` 字节 | **BINARY** | 文本文件不会有；这是最可靠的一条 |
     * | 空 | **TEXT** | 空的能安全打开（不显示乱码） |
     * | 合法 UTF-8 解码 | **TEXT** | |
     * | 解码失败 | **UNKNOWN** | 可能是 GBK / Shift-JIS 等 —— **不能判成二进制**，用户可能就想按文本看 |
     *
     * ⚠️ 最后一行是关键：**"解不出来"不等于"不是文本"**。
     * 判成 `BINARY` 会让用户彻底失去入口；判成 `UNKNOWN` 则把决定权交给他 ——
     * 那正是用户原话「不擅自…」的处置方式。
     */
    fun classifySniffed(head: ByteArray, name: String = "", mimeType: String? = null): OpenKind {
        if (head.isEmpty()) return OpenKind.TEXT

        // ⚠️ 0.1.27：这里**不再自写判据**，改为委托 [TextSniffer]。
        //
        // ## 为什么必须换掉（用户实测的两个缺陷）
        //
        // 旧实现有**两个独立缺陷**，都已被 `TextSniffer` 修过，但这份代码没跟着改：
        //
        // | # | 旧代码 | 缺陷 |
        // |---|---|---|
        // | 1 | `if (head.any { it == 0.toByte() }) return BINARY` | **纯中文 UTF-16 文本含 NUL ⇒ 被判二进制**（用户点名的坑）|
        // | 2 | `String`/`decoder` 判 UTF-8 | **NUL 在 UTF-8 里是合法编码** ⇒ 全零字节会被判成 TEXT |
        //
        // **⇒ 两份判据必然漂移**（这正是本轮反复出现的形态）。
        // **⇒ 现在只留一处**：`TextSniffer.sniff(...)` 是唯一判据，
        //    它的 19 条测试钉住了 UTF-32 先于 UTF-16、纯中文 UTF-16 不被拒、
        //    全零字节判二进制、`.txt` 不覆盖 NUL 等全部情形。
        val result = TextSniffer.sniff(head, name, mimeType)
        return when (result.hint) {
            // ⚠️ **关键**：`LikelyText` 还要再看编码是否确定。
            //
            // 用户实测缺陷：《big5.txt》显示乱码，底栏却标「UTF-8」（确定语气）。
            //
            // `TextSniffer` 对 Big5 字节的结论是 `LikelyText + CharsetGuess.Unknown`
            // （内容不像二进制、后缀又是 .txt ⇒ 认为是文本；但**编码无法确定**）。
            //
            // 若这里直接映射成 `OpenKind.TEXT`，下游会：
            //   `detectByBom → null → 回退 UTF-8` ⇒ **用错编码解码 ⇒ 乱码**，
            //   而 UI 还显示「UTF-8」（因为它只知道"是文本"）。
            //
            // **⇒ 编码不确定时必须给 `UNKNOWN`** —— 让 UI 走"手选编码 + 预览"，
            //    而不是替用户猜一个然后显示确定语气。
            TextHint.LikelyText ->
                if (result.encoding is CharsetGuess.Certain) OpenKind.TEXT else OpenKind.UNKNOWN
            TextHint.LikelyBinary -> OpenKind.BINARY
            TextHint.Unknown -> OpenKind.UNKNOWN
        }
    }

    /**
     * 读开头 [SNIFF_BYTES] 字节；**读不到返回 `null`**（⇒ 调用方判 `UNKNOWN`）。
     *
     * ## 为什么这里直接读文件流，而不是走 `FileRepository`
     *
     * `FileRepository` **没有任何"读内容"的方法**（它只有 list / stat / create /
     * delete / rename / canAccess…）。唯一的内容入口是
     * `TransferEndpoint.openRead`（`core/FileTransfer.kt:217`），而它需要通过
     * `FileOperationsLauncher.endpointFor` 才拿得到 —— 而那个对远端现在恒为 `null`
     * （`remoteEndpointOf = { null }`，端点尚未接入）。
     *
     * ⇒ 所以这里：
     * - **本地 `LocalPath`**：直接 `FileInputStream`（不经过端点，零新增依赖）；
     * - **远端**：返回 `null` ⇒ `UNKNOWN`（如实降级，不是缺陷）。
     *
     * ⚠️ **端点接上后要改成走端点**（那时远端才可嗅探）。改法只有一处：
     * 把下面的 `when` 换成 `endpoint.openRead(...)`。**其余判据一行不用动。**
     */
    suspend fun readHead(location: FileLocation): ByteArray? =
        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            when (location) {
                is FileLocation.LocalPath -> try {
                    java.io.File(location.path).inputStream().use { readUpTo(it, SNIFF_BYTES) }
                } catch (_: Throwable) {
                    null
                }
                // 远端：端点未接入 ⇒ 读不到 ⇒ UNKNOWN（见上方说明）
                is FileLocation.RemotePath -> null
                // SAF：需要 ContentResolver，而本层没有 Context ⇒ UNKNOWN
                is FileLocation.SafUri -> null
            }
        }

    /** 从流里最多读 [limit] 字节（流可能更短）。 */
    private fun readUpTo(input: InputStream, limit: Int): ByteArray {
        val buffer = ByteArray(limit)
        var total = 0
        while (total < limit) {
            val n = input.read(buffer, total, limit - total)
            if (n <= 0) break
            total += n
        }
        return if (total == buffer.size) buffer else buffer.copyOf(total)
    }
}
