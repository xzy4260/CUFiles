package com.cufiles.provider

import com.cufiles.core.Paths

/**
 * SAF **documentId** 的编码 / 解码 / 越界校验。
 *
 * ## 为什么 documentId 不是直接用绝对路径
 *
 * 用户（和系统文件选择器）看到的是一个可点开的文档树，最省事的做法当然是让
 * documentId = `/storage/emulated/0/DCIM/Camera`。但那样有**两个**真实问题：
 *
 * 1. **权限边界无处表达**。`DocumentsProvider` 的契约是"我只暴露我声明的根"。
 *    如果 documentId 就是一条任意绝对路径，那么别处传来的
 *    `documentId = /data/system/users/0` 在**语法上完全合法** —— 我们只能靠
 *    "再判一次它在不在根内"来兜。把根 id 编进 documentId 之后，**根是身份的
 *    一部分**，越界校验变成结构性的（[resolve] 里第一件事就是查根）。
 * 2. **URI 编码**。documentId 会被 `DocumentsContract.buildDocumentUri` 塞进
 *    `content://` 的**路径段**。绝对路径里的 `/` 必须被转义成 `%2F`，而有些
 *    调用方（包括部分系统版本的文件选择器、以及第三方库手拼 URI 的地方）
 *    会把 `%2F` 原样传回来 —— 于是"看起来一样的两个 id"解出不同的路径。
 *
 * 所以编码形态是：
 *
 * ```
 * <rootId>:<相对根的子路径，用 / 分隔，空串表示根本身>
 *     primary:                        ← 根自身
 *     primary:DCIM                    ← /storage/emulated/0/DCIM
 *     primary:DCIM/Camera             ← /storage/emulated/0/DCIM/Camera
 * ```
 *
 * **不含前导斜杠**（`primary:/DCIM` 这种双写会让"根自身"与"子目录"在解码时
 * 有两种写法，造成同一个目录两个 id —— `DocumentsContract` 会把它们当成两个
 * 文档，于是"最近使用"里出现同一目录两次）。
 *
 * ## 为什么分隔符是 `:` 而不是 `/`
 *
 * `DocumentsContract` 自己就用 `:` 做 documentId 的层级分隔
 * （`buildDocumentId(parentId, childId)` = `parentId + ":" + childId`，
 * 见 `DocumentsContract.buildDocumentId`）。沿用同一个字符，语义最不意外。
 * ⚠️ 文件名里可以出现 `:`（Linux 允许，只在 FAT 卷上不允许），因此
 * **只按第一个 `:` 切分**，后面的全部属于相对路径。
 */
object DocumentIds {

    /** rootId 与相对路径之间的分隔符（与 `DocumentsContract` 一致）。 */
    const val SEPARATOR: Char = ':'

    /** 查询结果从已获授权的目录开始，逐层包含到目标文档。 */
    internal fun pathFrom(parentId: String?, child: Resolved): List<String>? {
        val prefix = child.root.id + SEPARATOR
        val chain = mutableListOf(prefix)
        var start = 0
        while (start < child.relative.length) {
            val end = child.relative.indexOf('/', start).takeIf { it >= 0 } ?: child.relative.length
            chain.add(prefix + child.relative.substring(0, end))
            start = end + 1
        }
        if (parentId == null) return chain
        val from = chain.indexOf(parentId)
        return if (from < 0) null else chain.subList(from, chain.size)
    }

    /** 一条已经过 [resolve] 校验、可以直接落盘的文档引用。 */
    data class Resolved(
        val root: DocumentRoot,
        /** 相对根的路径，空串表示根本身。 */
        val relative: String,
        /** 绝对路径（已 `Paths.normalize`）。 */
        val absolute: String,
    ) {
        /** 是不是根本身（"上一级"在这里会走出根，见 [isRoot]）。 */
        val isRoot: Boolean get() = relative.isEmpty()

        /** 显示名：根本身用根的 title，其余用路径末段。 */
        val displayName: String get() = if (isRoot) root.title else Paths.name(absolute)

        /** 父目录的 documentId；根本身返回 `null`（SAF 里"根没有父"）。 */
        fun parentDocumentId(): String? {
            if (isRoot) return null
            val parent = Paths.parentOrNull(absolute) ?: return null
            return encode(root, parent)
        }
    }

    /**
     * 把绝对路径编码成 documentId。
     *
     * @param root 该路径所属的根。
     * @param absolutePath 绝对路径；会被 [Paths.normalize] 规整。
     * @return 编码后的 id；`absolutePath` **不在** [root] 之下时返回 `null`
     *   （宁可让调用方得到一个"查不到"，也不要编一个越界的 id 出去）。
     */
    fun encode(root: DocumentRoot, absolutePath: String): String? {
        val normalized = Paths.normalize(absolutePath)
        val relative = relativeTo(root, normalized) ?: return null
        return root.id + SEPARATOR + relative
    }

    /**
     * 解码 + 校验。
     *
     * @param documentId 调用方传来的 documentId（可能来自任何应用，**不可信**）。
     * @param roots 当前生效的根列表。
     * @return 校验通过的 [Resolved]；以下任一情况返回 `null`：
     *   - 没有分隔符（不是本 provider 的 id 形态）；
     *   - 根 id 不在 [roots] 里（根被删了 / 别的应用编的）；
     *   - 相对部分含 `..`、或规整后逃出根。
     */
    fun resolve(documentId: String, roots: List<DocumentRoot>): Resolved? {
        val sep = documentId.indexOf(SEPARATOR)
        if (sep < 0) return null
        val rootId = documentId.substring(0, sep)
        val root = roots.firstOrNull { it.id == rootId } ?: return null
        val rawRelative = documentId.substring(sep + 1)
        // ⚠️ 这里**不能**直接 Paths.normalize：它以 `/` 为根，会吃掉开头的 `..`。
        // 先把相对路径拼成绝对路径，规整之后再判"还是不是落在根内"。
        val joined = if (rawRelative.isEmpty()) root.path else Paths.join(root.path, rawRelative)
        val normalized = Paths.normalize(joined)
        val relative = relativeTo(root, normalized) ?: return null
        return Resolved(root = root, relative = relative, absolute = normalized)
    }

    /**
     * [absolutePath] 相对 [root] 的子路径；不在根内返回 `null`。
     *
     * ## 为什么前缀比较必须带分隔符
     *
     * 裸 `startsWith("/storage/emulated/0")` 会把
     * `/storage/emulated/0X某目录`（前缀相同的兄弟路径）判成"在根内" ——
     * 这是文件管理类应用最经典的一处越界。这里用
     * `== root` 或 `startsWith(root + "/")` 两条判定，中间**不允许**别的字符。
     */
    fun relativeTo(root: DocumentRoot, absolutePath: String): String? {
        val rootPath = Paths.normalize(root.path)
        val target = Paths.normalize(absolutePath)
        if (target == rootPath) return ""
        val prefix = if (rootPath.endsWith("/")) rootPath else "$rootPath/"
        if (!target.startsWith(prefix)) return null
        return target.removePrefix(prefix)
    }

    /**
     * 子文档 id：`<父 id>:<子名>`。
     *
     * 供 [CuFilesDocumentsProvider.createDocument] 使用 —— 创建完之后必须返回
     * **新文档的 id**，而那时的"子名"就是调用方给的 displayName。走同一套编码
     * 能保证"创建返回的 id"与"之后 list 出来的 id"**逐字节相同**
     * （否则系统会把刚创建的文档再显示成一条新的）。
     */
    fun child(parent: Resolved, displayName: String): String? {
        // ── ⚠️ 必须**先拒绝**"这个名字其实是一条路径"的情况 ──────────────────
        //
        // 这段是 `DocumentIdsTest` 抓出来的真缺陷。改前只做 `Paths.join` + `encode`：
        //
        // ```
        // child(root, "/etc/passwd") → Paths.join("/storage/emulated/0", "/etc/passwd")
        //                            → "/storage/emulated/0/etc/passwd"   ← 静默改写
        // ```
        //
        // 它**没有**越界（仍在根内），所以 `encode` 不会返回 null —— 结果是"带斜杠的
        // 名字被**无声地**当成一条相对路径"。这类静默改写比报错危险得多：
        // 调用方以为创建了 `/etc/passwd`，实际创建的是根下的 `etc/passwd`。
        //
        // 所以这里的契约是：**displayName 必须是一个"名字"，不是一条路径**。
        // 含 `/`、`\`、`..`、`.`、或为空 ⇒ 返回 `null`（让调用方如实报错）。
        if (!isPlainDisplayName(displayName)) return null
        // 名字合法时，根自身与子目录的拼接完全一致（`Paths.join` 对两者都对）。
        return encode(parent.root, Paths.join(parent.absolute, displayName))
    }

    /**
     * 这个字符串能不能当一个"文件名 / 目录名"（而不是一条路径）。
     *
     * 判据（全部来自 Linux 文件名的实际约束）：
     * - 非空、不是 `.`、不是 `..`（这两个会让操作指向目录自身 / 父目录）；
     * - 不含 `/`（唯一的分隔符）与 `\`（在部分 ROM 的 vfat 卷上有特殊含义）；
     * - 不含 NUL 与控制字符（会让 `java.io.File` 抛异常）。
     *
     * 与 `CuFilesDocumentsProvider.sanitizeDisplayName` 的口径**一致**：那边是
     * "清理之后仍然非法 ⇒ 抛 FileNotFoundException"（SAF 契约要求抛异常），
     * 这边是"非法 ⇒ 返回 null"（纯函数不抛）。两者判的是同一件事。
     */
    fun isPlainDisplayName(name: String): Boolean {
        if (name.isEmpty() || name == "." || name == "..") return false
        return name.none { it == '/' || it == '\\' || it == '\u0000' || it.isISOControl() }
    }
}
