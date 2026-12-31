package com.cufiles.core

/**
 * **「用户进入的那条路径」**与**「解析后的真实身份」**两条口径的分隔层（0.1.24 t3 新增）。
 *
 * ## 用户原话（本条需求的全部依据）
 *
 * > 「『内部存储』**只用于表示** /storage/emulated/0 这个路径节点。**从 /sdcard 进入，
 * > 就显示 /sdcard 这条逻辑路径**，不因它与内部存储指向同一位置而改名。」
 *
 * 验收例（用户给的）：
 *
 * ```
 * 从 /sdcard/Download 点「上一级」→ /sdcard → 再点「上一级」→ /        ✅
 *                                          （不得跳到 /storage/emulated）
 * ```
 *
 * ## 改前为什么做不到（不是"漏了一个判断"，是**两条口径被合成了一条**）
 *
 * `Paths.normalize` 把 `/sdcard`、`/storage/self/primary` **别名展开**成
 * `/storage/emulated/0`，而 `FileLocation.LocalPath.of` 就是它的调用者。于是：
 *
 * ```
 * 用户进 /sdcard        → 栈里存的是 /storage/emulated/0   （进入路径已丢）
 * 上一级                → Paths.parentOrNull(规范路径)     → /storage/emulated
 * 面包屑                → PathBreadcrumb.split(规范路径)   → 「内部存储」
 * ```
 *
 * 三处**全是同一件事的三个后果**：一旦别名被展开，用户进来时那条逻辑路径就不存在了。
 * 所以修法不是"在某一处特判 /sdcard"，而是**把逻辑路径单独留存一份**：
 *
 * | 用途 | 口径 | 真值源 |
 * |---|---|---|
 * | 展示 / 面包屑 / 路径栏预填 | **逻辑路径**（用户进来时那条，如 `/sdcard/Download`） | 本对象 + `NavigationStack.logicalTextOf` |
 * | 「上一级」（导航） | **逻辑路径的词法父目录** | [lexicalParentOrNull] |
 * | 权限判断 / 防循环 / 同一文件判断 / I/O | **解析后的真实身份**（如 `/storage/emulated/0/Download`） | 仍走 `Paths.normalize` / `StoragePaths.canonical`（**一个字都不改**） |
 *
 * ## 为什么**不**改 `FileLocation.LocalPath.of`（那是更"漂亮"但更危险的改法）
 *
 * 让 `LocalPath` 保留别名会同时改掉它的 **`equals`** —— 而它承担着
 * 「同一目录在栈里只对应一个相等实例」这条既有契约（`DualPaneNavigatorTest`
 * 的 `local path equality ignores aliases and trailing slashes` 正钉着
 * `LocalPath.of("/sdcard/DCIM") == LocalPath("/storage/emulated/0/DCIM")`）。
 * 一旦不相等，`navigateTo(target == current) ?: return false`（同目录不重复入栈）、
 * `PaneUiState.entriesFor(page)`（按位置取内容）、`BreadcrumbTrail.indexOf`
 * （按位置找高亮段）会全部退化成"两个其实是同一个目录的位置"，
 * 列表会闪、面包屑高亮会找不到段、返回历史会多出一条无意义记录。
 *
 * 所以本层**只增加一条只读的展示通道**，身份口径仍然是规范路径 —— 这正是用户说的
 * 「权限判断、防循环、同一文件判断仍可用解析后的真实身份」。
 *
 * ## 别名表只有两条（**不要**往里加 `/storage/emulated/0` 自身）
 *
 * `/sdcard` 与 `/storage/self/primary` 是系统给**同一个**主存储卷的软链别名。
 * `/storage/emulated/0` 本身**不是别名**，它是规范路径 —— 它照旧显示「内部存储」
 * （用户同一条需求的前半句）。两者在 [project] 里方向相反，别搞混。
 */
object LogicalPath {

    /** 旧设备上的主存储别名。 */
    const val SDCARD: String = "/sdcard"

    /** 系统提供的另一个主存储别名。 */
    const val SELF_PRIMARY: String = "/storage/self/primary"

    /**
     * 全部"应当保留原样显示"的别名根（按长度**降序**，用于最长前缀匹配）。
     *
     * 两条都是 `/storage/emulated/0` 的软链，因此 [canonicalOf] 会把它们展开成同一个路径。
     */
    private val ALIASES: List<String> = listOf(SDCARD, SELF_PRIMARY).sortedByDescending { it.length }

    /**
     * 把文本里**多余的** `/`、`.`、`..` 清掉，但**不展开别名**。
     *
     * 与 [Paths.normalize] 的唯一差别就是"不查别名表" —— 这一点是整个逻辑路径口径的基础：
     * `lexicalNormalize("/sdcard//Download/./") == "/sdcard/Download"`（而 `normalize` 会给
     * `/storage/emulated/0/Download`）。
     */
    fun lexicalNormalize(rawPath: String): String {
        val path = rawPath.trim()
        if (path.isEmpty()) return "/"
        val absolute = path.startsWith("/")
        val resolved = ArrayList<String>()
        for (segment in path.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (resolved.isNotEmpty() && resolved.last() != "..") {
                    resolved.removeAt(resolved.size - 1)
                }
                else -> resolved.add(segment)
            }
        }
        val joined = resolved.joinToString("/")
        return when {
            absolute -> if (joined.isEmpty()) "/" else "/$joined"
            joined.isEmpty() -> "."
            else -> joined
        }
    }

    /**
     * [path] 是否**以某个别名根开头**（含恰等于别名根本身）。
     *
     * `isAliasRooted("/sdcard")` / `isAliasRooted("/sdcard/Download")` 都是 `true`；
     * `isAliasRooted("/sdcardx")` 是 `false`（按**段**比较，不是字符串前缀 ——
     * 与 `BreadcrumbTrail.isPathPrefix` 同一口径）。
     */
    fun isAliasRooted(path: String): Boolean = aliasRootOf(path) != null

    /**
     * [path] 命中的那条别名根（`/sdcard` 或 `/storage/self/primary`）；未命中返回 `null`。
     *
     * 用于"用户是不是从别名进来的"这一个判定 —— 只有它成立才需要保留逻辑路径。
     */
    fun aliasRootOf(path: String): String? {
        val normalized = lexicalNormalize(path)
        for (alias in ALIASES) {
            if (normalized == alias || normalized.startsWith("$alias/")) return alias
        }
        return null
    }

    /**
     * 逻辑路径的**词法父目录**（不展开别名）：`/sdcard/Download → /sdcard → /`。
     *
     * 与 [Paths.parentOrNull] 的差别只在别名上 —— 后者先 [Paths.normalize]，
     * 于是 `/sdcard` 的父目录会是 `/storage/emulated`（真实身份的父级，不是用户那条路径的上级）。
     *
     * 两者**都要存在**，用途不同：
     * - 「上一级」按钮 / `..` / 系统返回键的"上一层" ⇒ **本函数**（用户要的逻辑上级）；
     * - 仓库层 `parentOf`（"这个仓库负责的卷的最上层"）⇒ `Paths.volumeParentOrNull`，不动。
     */
    fun lexicalParentOrNull(path: String): String? {
        val normalized = lexicalNormalize(path)
        if (normalized == "/") return null
        val index = normalized.lastIndexOf('/')
        return if (index <= 0) "/" else normalized.substring(0, index)
    }

    /**
     * [logical] 与 [location] **是不是同一个目录**（按**解析后的真实身份**比，不按字符串）。
     *
     * 这一条是逻辑路径与导航状态之间的**一致性闸门**：只有两者仍指向同一个目录，
     * "按逻辑路径算父目录"才是安全的。两份状态一旦分叉（例如从路径栏跳到了别的卷、
     * 或存档里留了一条过时的前缀），必须退回规范路径口径 —— 否则用户会被送到
     * 一个与当前目录毫无关系的地方。
     *
     * 非本地路径（SAF）没有"真实身份相同"这个概念，一律返回 `false`（安全侧）。
     */
    fun sameTarget(logical: String, location: FileLocation): Boolean {
        val resolved = when (location) {
            is FileLocation.LocalPath -> location.path
            is FileLocation.RemotePath -> location.path
            is FileLocation.SafUri -> return false
        }
        // 远程路径上的 `/sdcard` 是**服务器自己的** /sdcard，绝不能套本地别名表，
        // 因此远程只做词法规整后再比（与 `PathBreadcrumb.normalizeRemotePath` 同口径）。
        return if (location is FileLocation.RemotePath) {
            lexicalNormalize(logical) == lexicalNormalize(resolved)
        } else {
            Paths.normalize(logical) == Paths.normalize(resolved)
        }
    }

    /**
     * 把**规范身份** [canonicalPath] 投影回**展示前缀** [logicalPrefix] 之下。
     *
     * 这是"进入 `/sdcard` 后点进 `Download`"那一步的关键：仓库层读目录时把父路径
     * 规范成了 `/storage/emulated/0`，于是子项 `FileEntry.path` 是
     * `/storage/emulated/0/Download` —— 若照它导航，用户刚进来的 `/sdcard` 就又丢了。
     * 本函数把"规范身份"映射回"用户那条路径"：
     *
     * ```
     * project("/sdcard", "/storage/emulated/0/Download") == "/sdcard/Download"
     * project("/sdcard", "/storage/emulated/0")          == "/sdcard"
     * project("/sdcard", "/storage/emulated")            == "/storage/emulated"   // 不在别名子树里 ⇒ 原样
     * project(null,     "/storage/emulated/0/DCIM")      == "/storage/emulated/0/DCIM"
     * ```
     *
     * `canonicalPath` **不在**该别名的规范根之下时原样返回 —— 那是用户主动"跳出"了这条
     * 逻辑路径（例如从面包屑点了 `/`），继续套前缀就会伪造出 `/sdcard/..` 这样的怪路径。
     */
    fun project(logicalPrefix: String?, canonicalPath: String): String {
        if (logicalPrefix == null) return canonicalPath
        val prefix = lexicalNormalize(logicalPrefix)
        if (!isAliasRooted(prefix)) return canonicalPath
        val canonicalRoot = Paths.normalize(prefix)
        val canonical = Paths.normalize(canonicalPath)
        return when {
            canonical == canonicalRoot -> prefix
            canonical.startsWith("$canonicalRoot/") -> prefix + canonical.removePrefix(canonicalRoot)
            else -> canonicalPath
        }
    }

    /**
     * [description] 这条路径的规范身份是否仍落在 [logicalPrefix] 之下
     * （= "还能不能继续沿用这条逻辑路径"）。
     *
     * 用于导航时的前缀续期判定：`/sdcard/Download` 下的子项**在**子树内 ⇒ 前缀保留；
     * 用户按「上一级」退到 `/` ⇒ 不在子树内 ⇒ 前缀作废、回到规范路径的展示。
     */
    fun keepsPrefix(logicalPrefix: String?, canonicalPath: String): Boolean {
        if (logicalPrefix == null) return false
        val prefix = lexicalNormalize(logicalPrefix)
        if (!isAliasRooted(prefix)) return false
        val canonicalRoot = Paths.normalize(prefix)
        val canonical = Paths.normalize(canonicalPath)
        return canonical == canonicalRoot || canonical.startsWith("$canonicalRoot/")
    }
}
