package com.cufiles.core

/**
 * 路径安全的**判据层**：防自身、防自身子目录、别名与符号链接等价。
 *
 * ## 为什么它必须是纯函数
 *
 * 这几条判据决定「这次复制/移动/删除到底会不会毁掉用户的数据」：
 *
 * | 漏掉的判据 | 用户看到什么 |
 * |---|---|
 * | 自身复制自身 | 目标变成源的一份副本，或直接覆盖源 |
 * | 把目录移动进它自己的子目录 | 无限递归 / 半个目录凭空消失 |
 * | `/sdcard` 别名没认出来 | 跨别名移动时把源删掉、目标也删掉（等价路径） |
 * | 符号链接没解析 | 复制"链接"时把链接**指向的目标**整个抄一遍，或删链接时删掉目标 |
 *
 * 每一条都是**数据丢失级别**的错误，而它们的共同点是：判据完全由字符串与一次
 * `realpath` 决定，不需要网络、不需要 UI。因此把它们收敛到这里，用 JVM 单测
 * 逐条钉死，而不是散落在 UI 的 `if` 里。
 *
 * ## 两层解析
 *
 * 1. **词法层**（[Paths.normalize]，必然可用）：折叠 `.` / `..` / 重复斜杠，
 *    并把 `/sdcard`、`/storage/self/primary` 映射到 `/storage/emulated/0`；
 * 2. **物理层**（[realPathProvider]，可注入）：解析符号链接后的**真实**路径。
 *    生产实现用 `Os.realpath` / `File.canonicalPath`；单测注入一张固定的映射表，
 *    于是"符号链接导致的等价路径"可以被确定性地构造出来。
 *
 * **任何一层失败都不抛异常**：物理层失败 ⇒ 退回词法层结论（保守但可用）。
 * 保守方向是**"更可能判成相同/祖先"**，因为误判成"不同"会导致覆盖与删除。
 *
 * @param realPathProvider 解析真实路径；返回 `null` 表示"解析不了"（路径不存在、
 *   无权限、JVM 单测里没有 OS）。缺省是 `{ null }` —— **不解析**，只用词法层。
 *   这个缺省是刻意的：一个没有注入解析器的调用方，不应该凭空得到一个
 *   "我确信这两个路径不同"的结论。
 *
 *   ⚠️ **它收到的是已经过词法规整的路径**（见 [resolve]）：`/sdcard/ms` 会先变成
 *   `/storage/emulated/0/ms` 再交进去。顺序不能反 —— 别名映射必须在解析真实路径
 *   **之前**发生，否则同一个条目会因为两种写法得到两次不同的解析结果，
 *   而 `isSame` 正是靠"解析结果相等"来判断等价的。
 */
class PathSafety(
    private val realPathProvider: (String) -> String? = { null },
) {

    /** 词法层规整（含 `/sdcard` 别名映射）。 */
    fun lexical(path: String): String = Paths.normalize(path)

    /**
     * 解析到「真实路径」。
     *
     * 物理层可用时用它（会走一次 `realpath`，对大目录逐条目调用代价可观，
     * 因此只在**每次操作的一两个端点**上调用，绝不在树遍历里逐条调用）；
     * 否则退回词法层。
     */
    fun resolve(path: String): String {
        val lexicalPath = lexical(path)
        val real = try {
            realPathProvider(lexicalPath)
        } catch (_: Throwable) {
            null
        }
        return real?.let { lexical(it) } ?: lexicalPath
    }

    /** 两个路径是否指向**同一个**文件系统条目（含别名与符号链接等价）。 */
    fun isSame(a: String, b: String): Boolean {
        if (lexical(a) == lexical(b)) return true
        // 词法不同但物理相同：`/storage/emulated/0/ms` 是 → `/storage/emulated/0/Download`。
        return resolve(a) == resolve(b)
    }

    /** [ancestor] 是否是 [of] 的**祖先**（不含相等）。 */
    fun isAncestor(ancestor: String, of: String): Boolean {
        if (isSame(ancestor, of)) return false
        return contains(ancestor, of) || contains(resolve(ancestor), resolve(of))
    }

    /** [ancestor] 是 [of] 的祖先或二者相等。 */
    fun isAncestorOrSelf(ancestor: String, of: String): Boolean =
        isSame(ancestor, of) || isAncestor(ancestor, of)

    /**
     * 纯字符串前缀包含判定（`/a` 包含 `/a/b`，但**不**包含 `/ab`）。
     *
     * 根目录 `/` 包含一切绝对路径。
     */
    private fun contains(ancestor: String, of: String): Boolean {
        val a = lexical(ancestor)
        val b = lexical(of)
        if (a == "/") return b.startsWith("/")
        return b == a || b.startsWith(if (a.endsWith("/")) a else "$a/")
    }

    /**
     * 判定一次「把 [sourcePath] 复制/移动成 [targetPath]」是否安全。
     *
     * @param sourcePath 源条目的绝对路径。
     * @param sourceIsDirectory 源是否目录（目录才有"移动进自己"的问题）。
     * @param targetPath **最终**目标路径（已包含文件名，不是父目录）。
     * @param targetDir 目标父目录（用于判定"目标目录在源之内"）。
     */
    fun assess(
        sourcePath: String,
        sourceIsDirectory: Boolean,
        targetPath: String,
        targetDir: String,
    ): SafetyCheck {
        if (isSame(sourcePath, targetPath)) {
            return SafetyCheck.Reject(
                CapabilityDenial.SELF_OR_DESCENDANT,
                "源与目标是同一个位置：${lexical(sourcePath)}",
            )
        }
        if (sourceIsDirectory) {
            // 目录被搬进它自己的子目录：目标目录在源之内 ⇒ 越拷越深，且移动时删源会把刚拷的也删掉。
            if (isAncestorOrSelf(sourcePath, targetDir)) {
                return SafetyCheck.Reject(
                    CapabilityDenial.SELF_OR_DESCENDANT,
                    "目标在源目录之内：不能把目录复制/移动到它自己里面",
                )
            }
            // 目标路径落在源之内（`targetDir` 词法上不在源内、但拼接后是）同样拒绝。
            if (isAncestorOrSelf(sourcePath, targetPath)) {
                return SafetyCheck.Reject(
                    CapabilityDenial.SELF_OR_DESCENDANT,
                    "目标在源目录之内：${lexical(targetPath)}",
                )
            }
        }
        return SafetyCheck.Ok
    }

    /** 两个**远程**路径的安全判定：远程路径没有别名，只做前缀比较。 */
    fun assessRemote(sourcePath: String, targetPath: String, targetDir: String): SafetyCheck {
        val source = RemotePaths.normalize(sourcePath)
        val target = RemotePaths.normalize(targetPath)
        val dir = RemotePaths.normalize(targetDir)
        if (source == target) {
            return SafetyCheck.Reject(
                CapabilityDenial.SELF_OR_DESCENDANT,
                "源与目标是同一个位置：$source",
            )
        }
        if (RemotePaths.isAncestorOrSelf(source, dir) || RemotePaths.isAncestorOrSelf(source, target)) {
            return SafetyCheck.Reject(
                CapabilityDenial.SELF_OR_DESCENDANT,
                "目标在源目录之内：$target",
            )
        }
        return SafetyCheck.Ok
    }
}

/**
 * 远程路径的纯字符串工具（**不**做 `/sdcard` 别名映射）。
 *
 * 与 [Paths.normalize] 必须分开：网络存储里的 `/sdcard` 是**服务器上真实的目录名**
 * （很多 NAS / SFTP 的根就是 `/sdcard`），把它映射成本地共享存储会得到一条
 * 服务器上根本不存在的路径。`RemoteConfig.normalizeRemote` 是同一口径的既有实现，
 * 但 core 不能依赖 `data.remote`，因此这里保留一份**只服务路径判定**的等价实现。
 *
 * 单测 `PathSafetyTest` 钉死了它与 `RemoteConfig.normalizeRemote` 的行为一致。
 */
object RemotePaths {

    /** 恒以 `/` 开头、折叠重复斜杠、去掉尾斜杠（根目录除外）。 */
    fun normalize(path: String): String {
        val trimmed = path.trim()
        if (trimmed.isEmpty()) return "/"
        val collapsed = trimmed.replace(Regex("/+"), "/")
        val withoutTrailing = if (collapsed.length > 1) collapsed.trimEnd('/') else collapsed
        val absolute = if (withoutTrailing.startsWith("/")) withoutTrailing else "/$withoutTrailing"
        return absolute.ifEmpty { "/" }
    }

    /** 父目录；根目录返回 `null`。 */
    fun parentOf(path: String): String? {
        val normalized = normalize(path)
        if (normalized == "/") return null
        val index = normalized.lastIndexOf('/')
        return if (index <= 0) "/" else normalized.substring(0, index)
    }

    /** 最后一段名称；根目录返回 `/`。 */
    fun nameOf(path: String): String {
        val normalized = normalize(path)
        if (normalized == "/") return "/"
        return normalized.substring(normalized.lastIndexOf('/') + 1)
    }

    /** 拼接。 */
    fun join(parent: String, child: String): String {
        val p = normalize(parent)
        val c = child.trim()
        if (c.isEmpty()) return p
        return normalize(if (p == "/") "/$c" else "$p/$c")
    }

    /** [ancestor] 是 [of] 的祖先（不含相等）。 */
    fun isAncestor(ancestor: String, of: String): Boolean {
        val a = normalize(ancestor)
        val b = normalize(of)
        if (a == b) return false
        if (a == "/") return b.startsWith("/")
        return b.startsWith("$a/")
    }

    /** [ancestor] 是 [of] 的祖先或相等。 */
    fun isAncestorOrSelf(ancestor: String, of: String): Boolean =
        normalize(ancestor) == normalize(of) || isAncestor(ancestor, of)
}

/** 一次路径安全判定的结论。 */
sealed interface SafetyCheck {
    /** 安全，可以继续。 */
    data object Ok : SafetyCheck

    /** 拒绝，附带原因（[CapabilityDenial] 是界面文案的键）。 */
    data class Reject(val denial: CapabilityDenial, val detail: String) : SafetyCheck
}

/**
 * 存储卷判定：**同一个挂载点**才算同一个文件系统（`rename(2)` 才是原子的）。
 *
 * ## 为什么不能只看"都是本地路径"
 *
 * `/storage/emulated/0` 与 `/storage/ABCD-1234`（SD 卡）是两台**不同的**文件系统。
 * 两者之间 `rename(2)` 会返回 `EXDEV` —— 如果代码按"都是本地"走原地移动，
 * 结果是一个失败，而如果实现方把 `EXDEV` 吞掉当成成功，用户会看到一个
 * **两个位置都没有**的文件。
 *
 * 所以本地移动的判据是「**源与目标在同一挂载点**」，判据来源是挂载表
 * （生产：`/proc/self/mountinfo`；单测：显式表）。判不出来时返回 `null`
 * ⇒ 调用方必须按"跨卷"处理（复制 + 校验 + 删源），这是安全方向。
 */
object Volumes {

    /** `/storage/emulated/0`、`/sdcard`、`/storage/self/primary` 视为同一个卷。 */
    const val PRIMARY_VOLUME: String = Paths.PRIMARY_STORAGE

    /**
     * [path] 所在的挂载点（最长前缀匹配）。
     *
     * @param mounts 挂载点 → 文件系统类型；`null` 表示拿不到挂载表。
     * @return 挂载点路径；拿不到挂载表时返回 `null`（**判不出来**，调用方按跨卷处理）。
     */
    fun mountPointOf(path: String, mounts: Map<String, String>?): String? {
        if (mounts == null) return null
        val normalized = Paths.normalize(path)
        var best: String? = null
        for (candidate in mounts.keys) {
            val mount = Paths.normalize(candidate)
            if (normalized == mount || mount == "/" || normalized.startsWith("$mount/")) {
                if (best == null || mount.length > best.length) best = mount
            }
        }
        return best
    }

    /**
     * 两个本地路径是否在**同一个卷**上。
     *
     * 判不出来（没有挂载表 / 路径不在任何挂载点下）⇒ 返回 `false`（= 跨卷语义）。
     */
    fun sameVolume(a: String, b: String, mounts: Map<String, String>?): Boolean {
        val ma = mountPointOf(a, mounts) ?: return false
        val mb = mountPointOf(b, mounts) ?: return false
        return ma == mb
    }
}
