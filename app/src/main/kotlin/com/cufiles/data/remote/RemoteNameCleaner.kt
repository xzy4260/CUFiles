package com.cufiles.data.remote

/**
 * 文件名清洗（用户规格表 SMB 那一节明确提出，但**其它协议同样需要**）。
 *
 * ## 用户原话要点
 *
 * *「大小写不敏感、`\ / : * ? " < > |` 非法字符、**文件名不能以空格或点结尾
 * → 上传/重命名前先清洗并提示**」*
 *
 * ## 为什么清洗要集中在一个对象里
 *
 * 1. 五份规格表里只有 SMB 明说了非法字符，但 FTP 在 Windows 服务器上、
 *    SFTP 在任何 Unix 上都有各自的坑（NUL、`/`、超长）；如果每个协议各写一份，
 *    漂移是必然的。
 * 2. **清洗与"提示"必须成对**：用户要的是"告诉我被改了哪里"，而不是
 *    "文件消失了"或"名字悄悄变了"。因此这里返回 [CleanResult]（含 `changed` 与
 *    面向用户的 `note`），UI 直接把它作为 Snackbar 文案。
 *
 * ## 为什么不"直接替换成下划线"就完事
 *
 * 把 `a:b` 变成 `a_b` 是**静默改名**。用户的文件在服务器上叫 `a_b` 之后，
 * 他不知道哪个是原来的。因此这里的口径是：
 * - 非法字符 → 替换成 `_`，但**在 note 里逐字列出来**；
 * - 结尾的空格 / 点 → 直接去掉（SMB 服务器会拒绝，或更糟：静默截断）；
 * - 前后空格 → 去掉（` ` 开头/结尾的文件名在 Windows 上几乎无法再操作）；
 * - 保留原名其余部分（包括中文、emoji）。
 */
object RemoteNameCleaner {

    /**
     * 清洗结果。
     *
     * @property name 清洗后的名字（可能为空 —— 那说明原名不可用）。
     * @property changed 是否改动了原名（UI 据此决定要不要弹提示）。
     * @property note 面向用户的一句话（`changed == false` 时为空）。
     */
    data class CleanResult(val name: String, val changed: Boolean, val note: String)

    /** 所有 Windows / SMB 家族的非法字符（`\` 与 `/` 是路径分隔符，同样要清）。 */
    const val SMB_ILLEGAL_CHARS = "\\/:*?\"<>|"

    /** 单段文件名的最大字节数（多数服务器 255 字节，UTF-8 中文 3 字节/字）。 */
    const val MAX_NAME_BYTES = 255

    /**
     * 按协议清洗一个**条目名**（不含路径）。
     *
     * @param raw 用户输入的名字。
     * @param protocol 目标协议（决定字符集与长度上限）。
     */
    fun clean(raw: String, protocol: RemoteProtocol): CleanResult {
        val original = raw
        var working = raw

        // 1) 控制字符：任何协议都不允许（SFTP 的 NUL、FTP 的 \r\n 会破坏命令行）。
        val controls = working.filter { it.code < 0x20 || it.code == 0x7F }
        if (controls.isNotEmpty()) {
            working = working.filterNot { it.code < 0x20 || it.code == 0x7F }
        }

        // 2) 路径分隔符与协议非法字符。
        val notes = mutableListOf<String>()
        val illegal = when (protocol) {
            // SMB 最严格：Windows 禁止的一整套。
            RemoteProtocol.SMB, RemoteProtocol.ONEDRIVE -> SMB_ILLEGAL_CHARS
            // FTP / SFTP / WebDAV 只禁止 `/` 与 `\`（其余字符服务器都能存）。
            RemoteProtocol.FTP, RemoteProtocol.FTPS, RemoteProtocol.SFTP, RemoteProtocol.WEBDAV -> "/\\"
            // S3 的 key 允许几乎任何字符，但 `/` 有路径语义，不能出现在**单段**名字里。
            RemoteProtocol.S3 -> "/"
        }
        val replaced = StringBuilder()
        var replacedChars = StringBuilder()
        working.forEach { ch ->
            if (ch in illegal) {
                replaced.append('_')
                if (replacedChars.indexOf(ch) < 0) replacedChars.append(ch)
            } else {
                replaced.append(ch)
            }
        }
        working = replaced.toString()
        if (replacedChars.isNotEmpty()) {
            notes += "非法字符 ${replacedChars.toString().split("").filter { it.isNotBlank() }.joinToString(" ")} 已替换为 _"
        }
        if (controls.isNotEmpty()) notes += "控制字符已移除"

        // 3) 前后空白 + 结尾的点（SMB 服务器会拒绝或静默截断）。
        val beforeTrim = working
        working = working.trim()
        if (protocol == RemoteProtocol.SMB) {
            // 只去**结尾**的点，保留 `file.tar.gz` 这种中间的点。
            working = working.trimEnd('.', ' ')
        }
        if (working != beforeTrim) notes += "首尾空格 / 结尾的点已去掉"

        // 4) 长度上限：按 UTF-8 字节数截断，且不切开多字节字符。
        val truncated = truncateToBytes(working, MAX_NAME_BYTES)
        if (truncated != working) {
            working = truncated
            notes += "名字过长，已截断到 $MAX_NAME_BYTES 字节"
        }

        // 5) 空 / `.` / `..` 一律判为不可用。
        if (working.isEmpty() || working == "." || working == "..") {
            return CleanResult(
                name = "",
                changed = true,
                note = "名字清洗后为空，请换一个（`.` 与 `..` 不是合法文件名）",
            )
        }

        val changed = working != original
        return CleanResult(
            name = working,
            changed = changed,
            note = if (changed) notes.joinToString("；") else "",
        )
    }

    /**
     * 校验（不清洗）一个名字是否**已经**合法。
     *
     * 用于"上传/重命名前先检查"：只要 [clean] 会改动它，就该先提示用户。
     */
    fun validate(raw: String, protocol: RemoteProtocol): List<String> {
        val result = clean(raw, protocol)
        if (!result.changed) return emptyList()
        return listOf(result.note.ifBlank { "文件名不合法" })
    }

    /**
     * 按 UTF-8 字节上限截断（不切开一个多字节字符）。
     *
     * 为什么按字节而不是按字符：SMB / Linux 的 NAME_MAX 都是 **255 字节**，
     * 255 个汉字是 765 字节 —— 按字符数判断会放过必然被服务器拒绝的名字。
     */
    fun truncateToBytes(name: String, maxBytes: Int): String {
        if (name.toByteArray(Charsets.UTF_8).size <= maxBytes) return name
        var result = ""
        var used = 0
        for (ch in name) {
            val size = ch.toString().toByteArray(Charsets.UTF_8).size
            if (used + size > maxBytes) break
            result += ch
            used += size
        }
        return result
    }

    /**
     * SMB 的**大小写不敏感**判重（用户规格表点出"大小写不敏感"）。
     *
     * 在 SMB 上 `Photo.jpg` 与 `photo.jpg` 是同一个文件。界面上传前做本地判重时
     * 必须按这个口径，否则用户会看到两个"不同"的条目而服务器只存了一个。
     */
    fun namesCollide(protocol: RemoteProtocol, a: String, b: String): Boolean =
        if (protocol == RemoteProtocol.SMB) a.equals(b, ignoreCase = true) else a == b

    /**
     * 该协议下这个操作是否需要"清洗提示"（S3 的伪目录删除等另有提示，不在这里）。
     */
    fun requiresCleaning(protocol: RemoteProtocol, name: String): Boolean =
        clean(name, protocol).changed
}
