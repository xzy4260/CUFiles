package com.cufiles.core

/**
 * 面包屑中的一个可点击层级。
 *
 * @property name 显示名称；共享存储卷根显示为「内部存储」。
 * @property location 点击后要导航到的位置。
 * @property logical 点击后要**显示**的路径（0.1.24 t3）；`null` = 与 [location] 的规范路径一致。
 *   从别名（`/sdcard`）进来的那一栏，各段的 `logical` 就是用户那条路径的前缀，
 *   因此点面包屑**不会**把 `/sdcard` 改回「内部存储」。
 */
data class PathSegment(
    val name: String,
    val location: FileLocation,
    val logical: String? = null,
)

/** 路径栏的显示模式。 */
enum class PathBarMode {
    /** 面包屑：按层级分段展示。 */
    BREADCRUMB,

    /** 路径栏：可编辑的完整路径文本框。 */
    EDITING,
}

/**
 * 面包屑**实际要怎么画**：显示哪一条路径的层级、高亮其中哪一段。
 *
 * @property segments 要显示的层级（来自「钉住的完整路径」，见 [BreadcrumbTrail]）。
 * @property highlightIndex 高亮段的下标（= 当前实际所在目录在该路径中的位置）。
 */
data class BreadcrumbView(
    val segments: List<PathSegment>,
    val highlightIndex: Int,
) {
    /** 是否为空（无层级可显示，界面应禁用整条面包屑）。 */
    val isEmpty: Boolean get() = segments.isEmpty()
}

/**
 * 面包屑的「显示路径 ⇄ 实际位置」分离模型（用户第 ⑤ 条需求的核心）。
 *
 * ## 用户规则（原话）
 *
 * > 在多级目录时通过点击面包屑进入的前面的目录，面包屑不去除后面的部分，
 * > 激活色改到前面就行。任何返回上一级（返回、点击 `..` 文件夹、底栏最后一个按钮）
 * > 操作面包屑都去除后面部分。
 *
 * 也就是同一个「变到 `/1/`」的动作有两种完全不同的语义：
 *
 * | 动作 | 实际位置 | 面包屑显示 | 高亮 |
 * |---|---|---|---|
 * | 点面包屑的「1」 | `/1/` | **仍是** `/0/1/2/3/` | 「1」 |
 * | 返回类（back / `..` / 底栏上级） | 上级 | **截断**成新位置 | 末段 |
 *
 * ## 实现口径：钉一条路径 + 按位置找高亮
 *
 * 状态层只存一条 `pinned`（"钉住显示用的完整路径"，只由「点面包屑」写入），
 * 显示路径 = `pinned`，且**只有当实际位置仍在它的祖先链上（含相等）**时才用它，
 * 否则退回实际位置。
 *
 * 「点面包屑」时实际位置**上移**到祖先，而 `pinned` 仍是那条更深的完整路径 ——
 * 这正是"不截断 + 只挪高亮"。
 *
 * 「返回类操作截断」由两层保证：
 * 1. **调用方显式取消钉住**（`BrowserState` 的 back / goUp / `..` / 进目录）；
 * 2. 本函数的前缀守卫兜底 —— 实际位置一旦离开那条祖先链（例如同步把这一栏挪到
 *    完全不同的卷、或从路径栏跳到别处而漏了清空），自动退回截断形态，绝不会把
 *    一条与当前目录无关的路径画在面包屑上。
 */
object BreadcrumbTrail {

    /**
     * 计算面包屑的显示状态。
     *
     * @param location 当前**实际**所在目录（决定列什么、返回去哪）。
     * @param pinned 上一次「点面包屑」时钉住的完整路径；`null` 表示没有钉住。
     * @param logical 当前栏的**逻辑路径**（0.1.24 t3；`null` = 按规范路径展示）。
     *   从 `/sdcard` 进来的那一栏非 `null`，于是面包屑显示用户那条路径而不是「内部存储」。
     * @return 显示状态；`location` 不在 `pinned` 的祖先链上时退回 `location` 自身。
     */
    fun build(
        location: FileLocation,
        pinned: FileLocation? = null,
        logical: String? = null,
    ): BreadcrumbView {
        if (pinned != null && isAncestorOrSelf(location, pinned)) {
            val segments = PathBreadcrumb.split(pinned, logical)
            val index = indexOf(segments, location)
            // 位置能在显示层级里**找到对应的一段**才采用钉住路径。
            // 找不到说明它被折叠掉了（例如钉住 /0/1/2/3 而实际位置是 `/`，
            // 面包屑里根本没有 `/` 这一段），此时继续用它就会高亮到一个错误的段，
            // 不如退回按实际位置显示。
            if (index >= 0) return BreadcrumbView(segments, index)
        }
        val segments = PathBreadcrumb.split(location, logical)
        return BreadcrumbView(segments, segments.lastIndex.coerceAtLeast(0))
    }

    /**
     * [ancestor] 是否是 [descendant] 的祖先（含两者相等）。
     *
     * 非本地路径（SAF）没有层级概念，只有"完全相等"才算 —— 否则会把两个不同的
     * documentId 当成同一条链。
     */
    fun isAncestorOrSelf(ancestor: FileLocation, descendant: FileLocation): Boolean =
        when {
            ancestor == descendant -> true
            ancestor is FileLocation.LocalPath && descendant is FileLocation.LocalPath ->
                isPathPrefix(ancestor.path, descendant.path)
            ancestor is FileLocation.RemotePath && descendant is FileLocation.RemotePath ->
                ancestor.channel == descendant.channel && isPathPrefix(ancestor.path, descendant.path)
            else -> false
        }

    /**
     * [prefix] 是否是 [path] 的路径前缀（按**段**比较，不是按字符串前缀）。
     *
     * 按段比较是关键：`/storage/emulated/0/DCIM` 是 `/storage/emulated/0/DCIMX`
     * 的字符串前缀，但不是路径前缀 —— 用 `startsWith` 会误判。
     */
    fun isPathPrefix(prefix: String, path: String): Boolean {
        val p = Paths.normalize(prefix).trimEnd('/')
        val n = Paths.normalize(path).trimEnd('/')
        if (p == n) return true
        if (p.isEmpty()) return true
        return n.length > p.length && n.startsWith(p) && n[p.length] == '/'
    }

    /**
     * [location] 在 [segments] 中对应的下标；找不到返回 `-1`。
     *
     * 按**位置相等**找，而不是按路径字符串算深度：共享存储卷根被折叠成「内部存储」
     * 一段，算深度会差一段。调用方拿到 -1 应当退回按实际位置显示 —— 不要瞎猜一个
     * 下标，那会把高亮画到一个与当前目录无关的层级上。
     */
    private fun indexOf(segments: List<PathSegment>, location: FileLocation): Int =
        segments.indexOfFirst { it.location == location }
}

/**
 * 面包屑解析器：把绝对路径拆成可点击层级，并负责路径栏输入的规范化。
 *
 * 面包屑只是当前位置的**投影**：点击某一段等于对该槽位调用
 * `DualPaneNavigator.navigateTo(segment.location)`，本对象不持有导航栈。
 */
/**
 * 路径栏提交的结果（0.1.26 D7）。
 *
 * ## 为什么是**三态**而不是 `FileLocation?`
 *
 * 改前 `submit` 返回 `FileLocation?` —— 于是"当前栏在远端、用户输入本地路径"
 * 只能二选一：
 * | 选择 | 后果 |
 * |---|---|
 * | 造 `RemotePath` | **D7**：报"远程路径不存在"，用户回不到本地 |
 * | 造 `LocalPath` | **猜**：`/srv/x` 在某些服务器上合法，猜就错 |
 *
 * ⇒ 第三态 [ConfirmLocalSwitch] 把决定权交回用户 —— **不猜、也不拒绝**。
 */
sealed interface PathSubmitOutcome {

    /** 正常导航到这个位置。 */
    data class Navigate(val location: FileLocation) : PathSubmitOutcome

    /**
     * 输入**看起来是本地绝对路径**，而当前栏在**远端** ⇒ 需要用户确认。
     *
     * UI 应弹一个二选一：「在本栏打开本地目录」/「取消」。
     *
     * @property localPath 若用户选"打开本地"，应导航到的本地位置。
     * @property remotePath 按远端解释时的路径（仅用于提示文案，让用户看清两种可能）。
     */
    data class ConfirmLocalSwitch(
        val localPath: String,
        val remotePath: String,
    ) : PathSubmitOutcome
}

object PathBreadcrumb {

    /** 共享存储卷根的显示名（**只用于** `/storage/emulated/0` 这一个规范路径）。 */
    const val ROOT_NAME: String = "内部存储"

    /** 文件系统根 `/` 的显示名。 */
    const val FILESYSTEM_ROOT_NAME: String = "设备根目录"

    /**
     * 把本地绝对路径拆成可点击层级。
     *
     * ```
     * split("/storage/emulated/0/DCIM/Camera")
     * // [内部存储 -> /storage/emulated/0,
     * //  DCIM   -> /storage/emulated/0/DCIM,
     * //  Camera -> /storage/emulated/0/DCIM/Camera]
     * ```
     *
     * ## ⚠️ 1.4.0：「内部存储」这个友好名**只在恰好等于** `/storage/emulated/0` 时使用
     *
     * 用户原话（第 ④ 条后半）：
     *
     * > 位于内部存储时仍可返回上一级，不要置灰，此时返回上一级后面包屑显示**完整路径**
     * > 而不是「内部存储」，如果又回到 /storage/emulated/0 目录则面包屑又显示「内部存储」
     * > （**不包含 /sdcard 等别名**）
     *
     * 旧版把**整棵主卷子树**都挂在「内部存储」这一层之下 —— 也就是说
     * `/storage/emulated/0/DCIM` 的第一段是「内部存储」，而 `/storage/emulated`、
     * `/storage` 这些中间层**根本不出现**。既然它们不出现，从卷根往上退到
     * `/storage/emulated` 时面包屑会剩下一段「内部存储」高亮着 —— 位置和名字全都对不上。
     *
     * 现在的口径（**两档，泾渭分明**）：
     *
     * | 实际位置 | 面包屑 |
     * |---|---|
     * | `/storage/emulated/0` | **只有一段**「内部存储」 |
     * | `/storage/emulated/0/DCIM/Camera` | 「内部存储」›「DCIM」›「Camera」 |
     * | `/storage/emulated` | 「/storage」›「emulated」—— **真实路径段** |
     * | `/storage` | 「/storage」—— 真实路径段 |
     * | `/` | 「设备根目录」 |
     * | `/sdcard/...` | 先规范化成 `/storage/emulated/0/...` 再走以上各档 |
     *
     * 也就是说**友好名只锚定一个确定路径**，其余一律显示真实路径段。这样
     * 「进到内部存储」与「从内部存储退出去」是两条**互不混淆**的显示：
     * 退到 `/storage/emulated` 时第一段变成 `/storage`（真实），再进入
     * `/storage/emulated/0` 时又变回「内部存储」。
     *
     * 为什么 `/storage/emulated` 显示成 `「/storage」›「emulated」` 而不是一段
     * `/storage/emulated`：面包屑的模型是"每段可点、点位即导航"，把两级系统目录
     * 合成一段就没有可回退的中间站了；而用户明确要求"显示完整真实路径"，
     * 逐段显示才是完整。首段带前导 `/` 是为了让读者一眼看出
     * **"这不是卷内的一层目录，而是系统根下的真实路径"** —— 「内部存储」之外的
     * 一切段名都会与用户自己的文件夹重名（`Download`、`emulated`…），
     * 不加这个前缀就没法区分 `/storage` 是系统根还是内部存储里的一个文件夹。
     *
     * ## 别名
     *
     * `Paths.normalize` 在拆段**之前**就把 `/sdcard`、`/storage/self/primary`
     * 展开成 `/storage/emulated/0`，因此别名既不会出现在面包屑上、也不会
     * 影响"这一段该叫内部存储还是真实路径"的判断。
     */
    fun split(path: String, logical: String? = null): List<PathSegment> {
        // ── 0.1.24 t3 用户第 ③ 条：**从别名进来的那一栏，面包屑就是用户那条路径** ──
        //
        // 用户原话：「『内部存储』**只用于表示** /storage/emulated/0 这个路径节点。
        // 从 `/sdcard` 进入，就显示 /sdcard 这条逻辑路径，不因它与内部存储指向同一位置而改名」。
        //
        // 因此当调用方给出一条**别名逻辑路径**（`/sdcard`、`/sdcard/Download`、
        // `/storage/self/primary/...`）时，走下面 [splitLogical] —— 它按**真实路径段**拆，
        // 不套「内部存储」这个友好名。**否则**（绝大多数情况）下面的既有逻辑一个字不改。
        if (logical != null && com.cufiles.core.LogicalPath.isAliasRooted(logical)) {
            val projected = com.cufiles.core.LogicalPath.project(logical, path)
            return splitLogical(projected)
        }
        val normalized = Paths.normalize(path)
        if (normalized == "/") {
            return listOf(PathSegment(FILESYSTEM_ROOT_NAME, FileLocation.LocalPath("/")))
        }
        if (normalized == Paths.PRIMARY_STORAGE) {
            return listOf(PathSegment(ROOT_NAME, FileLocation.LocalPath(Paths.PRIMARY_STORAGE)))
        }
        if (normalized.startsWith(Paths.PRIMARY_STORAGE + "/")) {
            // 卷内：卷根以 ROOT_NAME 呈现，其下逐段真实名称（`/storage`、`/storage/emulated`
            // 这类系统路径不展示 —— 用户在卷内，它们不是可去的上级）。
            val segments = Paths.segments(normalized.removePrefix(Paths.PRIMARY_STORAGE))
            val result = ArrayList<PathSegment>(segments.size + 1)
            result.add(PathSegment(ROOT_NAME, FileLocation.LocalPath(Paths.PRIMARY_STORAGE)))
            var cursor = Paths.PRIMARY_STORAGE
            for (segment in segments) {
                cursor = Paths.join(cursor, segment)
                result.add(PathSegment(segment, FileLocation.LocalPath(cursor)))
            }
            return result
        }
        // 卷外（含 `/storage`、`/storage/emulated`、`/`、`/data/local/tmp`）：
        // 逐段显示**真实**路径段。首段是 `/<第一段>`（带前导斜杠）。
        val segments = Paths.segments(normalized)
        val result = ArrayList<PathSegment>(segments.size + 1)
        var cursor = ""
        for ((index, segment) in segments.withIndex()) {
            cursor = "$cursor/$segment"
            result.add(
                PathSegment(
                    name = if (index == 0) "/$segment" else segment,
                    location = FileLocation.LocalPath(cursor),
                    logical = com.cufiles.core.LogicalPath.let {
                        if (it.isAliasRooted(cursor)) cursor else null
                    },
                ),
            )
        }
        return result
    }

    /**
     * 按**逻辑路径**（别名路径）拆段（0.1.24 t3）。
     *
     * 与 [split] 的"卷内"分支差别只有一处：**不出现「内部存储」这个友好名**。
     * 用户从 `/sdcard` 进来，第一段就该是「/sdcard」而不是「内部存储」——
     * 那是同一条需求里「友好名只锚定规范路径」的下半句。
     *
     * ```
     * splitLogical("/sdcard")          → [/sdcard]
     * splitLogical("/sdcard/Download") → [/sdcard, Download]
     * ```
     *
     * 每段的 [PathSegment.logical] 都填上该段对应的逻辑前缀 —— 点面包屑时
     * 导航层据此**继续用用户那条路径**，不会因为"点的这一段是 `/sdcard/Download`"
     * 就把它规范化回 `/storage/emulated/0/Download`。
     */
    private fun splitLogical(logicalPath: String): List<PathSegment> {
        val normalized = com.cufiles.core.LogicalPath.lexicalNormalize(logicalPath)
        if (normalized == "/") {
            return listOf(PathSegment(FILESYSTEM_ROOT_NAME, FileLocation.LocalPath("/")))
        }
        val segments = normalized.trim('/').split('/').filter { it.isNotBlank() }
        if (segments.isEmpty()) {
            return listOf(PathSegment(FILESYSTEM_ROOT_NAME, FileLocation.LocalPath("/")))
        }
        val result = ArrayList<PathSegment>(segments.size)
        var cursor = ""
        for ((index, segment) in segments.withIndex()) {
            cursor = "$cursor/$segment"
            result.add(
                PathSegment(
                    // 首段带前导 `/`：与"卷外路径"同一口径，读者一眼看出这是系统根下的真实路径
                    // （用户要的是"显示 /sdcard 这条逻辑路径"，而不是把它伪装成某一层用户目录）。
                    name = if (index == 0) "/$segment" else segment,
                    location = FileLocation.LocalPath(Paths.normalize(cursor)),
                    logical = cursor,
                ),
            )
        }
        return result
    }

    /** 把任意 [FileLocation] 拆成分段；非本地路径按通道保留在 [PathSegment.location] 中。 */
    fun split(location: FileLocation, logical: String? = null): List<PathSegment> =
        when (location) {
            // 0.1.24 t3：本地路径把逻辑路径一起传下去（别名栏显示 `/sdcard` 而非「内部存储」）。
            is FileLocation.LocalPath -> split(location.path, logical)
            // 远程路径**永远**不套本地别名表：服务器上的 `/sdcard` 是它自己的 `/sdcard`，
            // 本地别名只对本地路径有意义（见 [splitRemote] 的说明）。
            is FileLocation.RemotePath -> splitRemote(location)
            is FileLocation.SafUri -> if (location.trail.isEmpty()) listOf(PathSegment(location.docId, location)) else buildList {
                addAll(split("/storage"))
                location.trail.forEachIndexed { index, step ->
                    add(PathSegment(step.name, location.copy(docId = step.id, trail = location.trail.take(index + 1))))
                }
            }
        }

    /**
     * 远程路径的分段（1.5.0 用户第 ⑩ 条「面包屑按实际获取到的远程根目录显示」）。
     *
     * ## 为什么**不能**复用 [split] 的本地路径版本
     *
     * [split] 开头就调 `Paths.normalize`，而那个函数会把 `/sdcard`、
     * `/storage/self/primary` **别名成** `/storage/emulated/0`、
     * 把卷根显示成「内部存储」—— 这在本机是正确的（用户要的是"内部存储"这个友好名），
     * 但在**远程**上是错的：
     *
     * ```
     * FTP 服务器给的根目录 = "/sdcard"
     *   本地 split → 内部存储           ← 界面写着"内部存储"，其实那是 NAS 上的 /sdcard
     *   正确        → sdcard            ← 用户要的"实际获取到的远程根目录"
     * ```
     *
     * 用户原话是「面包屑按**实际获取到的**远程根目录显示」，所以远程路径必须
     * **原样分段**，不套任何本地别名/友好名。
     *
     * ## 分段规则
     *
     * - 根 `/` → 一段 `/`（远程服务器自己的根）；
     * - `/sdcard` → 一段 `sdcard`；
     * - `/a/b` → `sdcard` 首段不带前导斜杠？**不**：首段带 `/` 前缀，与本地"卷外路径"
     *   的口径一致（`/storage` 那样），读起来是"服务器根下的 sdcard"，不会与
     *   用户自己的某个同名文件夹混淆。
     * - 每一段的 `location` 都是 `RemotePath(channel, "/a")` 这样的**远程**位置，
     *   因此点它导航走的是同一条远程通道（`RemoteRouterRepository` 按 channel 路由）。
     */
    private fun splitRemote(location: FileLocation.RemotePath): List<PathSegment> {
        val normalized = normalizeRemotePath(location.path)
        if (normalized == "/") {
            // ⚠️ 0.1.24 t8：**必须带 `configId`**（会话身份）。
            // 面包屑是"点某一段就导航到那里"的入口 —— 它造出来的 `RemotePath`
            // 若丢了 configId，用户点一次面包屑就会让断开花落失去判据。
            return listOf(PathSegment("/", FileLocation.RemotePath(location.channel, "/", location.configId)))
        }
        val segments = normalized.trim('/').split('/').filter { it.isNotBlank() }
        val result = ArrayList<PathSegment>(segments.size)
        var cursor = ""
        for ((index, segment) in segments.withIndex()) {
            cursor = "$cursor/$segment"
            result.add(
                PathSegment(
                    // 首段带前导 `/`：与本地"卷外路径"同一口径（见上面的说明）。
                    name = if (index == 0) "/$segment" else segment,
                    // 同上：每一段都保留会话身份，否则点面包屑即丢。
                    location = FileLocation.RemotePath(location.channel, cursor, location.configId),
                ),
            )
        }
        return result
    }

    /**
     * 远程路径的**去冗余**：只处理多余的 `/`、`.`、`..`，**不做别名映射**。
     *
     * 与 `Paths.normalize` 的差别只有一点（也是唯一有用的那点）：不把 `/sdcard`
     * 展开成 `/storage/emulated/0`。远程服务器上的 `/sdcard` 就是它自己的 `/sdcard`。
     */
    /**
     * 这个**绝对路径文本**看起来是不是**本机**的（0.1.26 D7）。
     *
     * ## 判据（只用既有常量，不自造）
     *
     * | 前缀 | 依据 |
     * |---|---|
     * | `Paths.PRIMARY_STORAGE`（`/storage/emulated/0`） | `core/Paths.kt:11` |
     * | `Paths.LEGACY_SDCARD`（`/sdcard`，同一目录的别名） | `core/Paths.kt:13` |
     * | `/storage/`（其他卷，如 SD 卡 / U 盘） | 本机卷的通用前缀 |
     *
     * ## ⚠️ 这是**启发式**，不是判定 —— 所以调用方只拿它决定"要不要问用户"
     *
     * 服务端完全可能也有 `/storage/emulated/0`（少见但合法）。所以本函数**不得**
     * 用来"直接改成本地" —— 那正是 D7 的反面（把猜测当结论）。
     * 它只用来**触发一次确认**。
     *
     * @param path 已规范化的绝对路径。
     */
    fun looksLikeLocalPath(path: String): Boolean {
        val normalized = Paths.normalize(path)
        if (!normalized.startsWith("/")) return false   // 相对路径不算（它明确是远端的）
        val primary = Paths.PRIMARY_STORAGE
        if (normalized == primary || normalized.startsWith("$primary/")) return true
        // `/sdcard`：`Paths` 里那个常量是 `private`（`Paths.kt:14`），
        // 而它在这里必须可见 —— 所以用字面量并注明出处。
        // ⚠️ 若将来 `Paths` 把它公开，这里应改回引用（保持一处定义）。
        if (normalized == "/sdcard" || normalized.startsWith("/sdcard/")) return true
        // `/storage/<卷>/…`：其他本机卷。**只认 `/storage/` 这一层**，
        // 不猜 `/mnt` 之类（那些在服务器上更常见）。
        return normalized.startsWith("/storage/")
    }

    fun normalizeRemotePath(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return "/"
        val resolved = ArrayList<String>()
        for (segment in trimmed.split('/')) {
            when (segment) {
                "", "." -> Unit
                ".." -> if (resolved.isNotEmpty()) resolved.removeAt(resolved.size - 1)
                else -> resolved.add(segment)
            }
        }
        // 恒以 `/` 开头：远程路径没有"相对路径"的概念（服务器给的一定是绝对路径）。
        return if (resolved.isEmpty()) "/" else "/" + resolved.joinToString("/")
    }

    /**
     * 生成路径栏编辑框里的初始文本。
     *
     * 返回**规范化后**的完整路径（`/sdcard`、`/storage/self/primary` 会展开成
     * `/storage/emulated/0`）：用户看到的就是真实规范路径，编辑不会因为别名反复漂移。
     */
    fun editableText(location: FileLocation): String = when (location) {
        // 0.1.81：在压缩包内点笔，只显示压缩包真实路径（不暴露包内虚拟路径）。
        is FileLocation.LocalPath -> ArchivePaths.parse(location.path)?.archivePath
            ?: Paths.normalize(location.path)
        // 远程路径**不**走 `Paths.normalize`：它会把 `/sdcard` 别名成
        // `/storage/emulated/0`（那是本机的路径，远程上不存在）。
        // 这里只做去冗余；真正的 `协议://ip:port/目录` 由 `BrowserScreen` 在
        // 打开编辑态时用 `remoteUrlOf(...)` 覆盖（见那里的 onBeginEdit）。
        is FileLocation.RemotePath -> normalizeRemotePath(location.path)
        is FileLocation.SafUri -> location.displayPath
    }

    /**
     * 校验路径栏输入并转成 [FileLocation]。
     *
     * 规范化口径：
     * - 去掉首尾空白；
     * - `~` 前缀展开为共享存储卷根；
     * - 相对路径（不以 `/` 开头）按当前目录解析成绝对路径；
     * - `/sdcard`、`/storage/self/primary` 映射到 `/storage/emulated/0`；
     * - 空输入返回 `null`。
     *
     * @return 规整后的位置；输入为空时返回 `null`。
     */
    /**
     * 路径栏提交的**三态**版本（0.1.26 D7）。
     *
     * ## 为什么它不直接替代 [resolveInput]
     *
     * `resolveInput` 的返回类型 `FileLocation?` 被多处使用，改类型会牵动一片。
     * 而 D7 只需要在**路径栏提交**这一处多一个"请用户确认"的分支。
     * ⇒ 本函数**包住** `resolveInput`，只在"远端栏 + 输入看起来是本地"时提前返回确认态。
     *
     * ## 判据
     *
     * | 当前栏 | 输入 | 结果 |
     * |---|---|---|
     * | 远端 | **看起来是本地**（`/storage/…`、`/sdcard…`）| **[ConfirmLocalSwitch]**（问用户）|
     * | 远端 | 其它（`other`、`/srv/x`）| `Navigate(RemotePath(…, configId))` ← **D7 没撤 t8 的修复** |
     * | 本地 / SAF | 任意 | `Navigate(...)`（原行为）|
     * | 任意 | 非法（空 / 解析不出）| `null`（调用方给"路径无效"）|
     *
     * @return `null` = 输入无效（与 [resolveInput] 同口径）。
     */
    fun submitOutcome(raw: String, current: FileLocation): PathSubmitOutcome? {
        val resolved = resolveInput(raw, current) ?: return null
        // 只有"远端栏 + 被解释成 RemotePath + 那个路径看起来是本地的"才需要确认。
        if (current is FileLocation.RemotePath && resolved is FileLocation.RemotePath &&
            looksLikeLocalPath(resolved.path)
        ) {
            return PathSubmitOutcome.ConfirmLocalSwitch(
                localPath = resolved.path,
                remotePath = resolved.path,
            )
        }
        return PathSubmitOutcome.Navigate(resolved)
    }

    fun resolveInput(raw: String, current: FileLocation): FileLocation? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        // 0.1.81：在压缩包内点笔后输入框只显示压缩包真实路径；原样提交它 =
        // 停留在当前压缩包内（不是导航到「压缩包文件」本身而报读取目录失败）。
        ArchivePaths.parse(current)?.let { ref ->
            if (Paths.normalize(text) == ref.archivePath) return current
        }
        val absolute = absoluteText(text, current) ?: return null

        return when (current) {
            is FileLocation.LocalPath -> FileLocation.LocalPath.of(absolute)
            // ⚠️ 0.1.24 t8：**带 configId** —— 这条是「用户在远端地址栏手输路径」。
            // 它是**真实可达**的：用户可以在远端的路径栏输入新路径并提交。
            // 漏掉 ⇒ 提交后的 location 丢 configId ⇒ 之后按 configId 的判据（断开花落）
            // 对它永久失效，而界面看起来完全正常。
            //
            // **⚠️ D7 没有撤掉这一条** —— 它只对"看起来是本地路径"的输入走确认分支；
            // 其余远端输入仍然带 configId（见 `PathSubmitOutcomeTest` 的第二条回归用例）。
            is FileLocation.RemotePath ->
                FileLocation.RemotePath(current.channel, Paths.normalize(absolute), current.configId)
            is FileLocation.SafUri -> FileLocation.LocalPath.of(absolute)
        }
    }

    /**
     * 把用户输入变成绝对路径文本（不做 [FileLocation] 包装），供预览 / 校验复用。
     *
     * @return 绝对路径文本；输入只有空白时返回 `null`。
     */
    fun absoluteText(raw: String, current: FileLocation): String? {
        val text = raw.trim()
        if (text.isEmpty()) return null
        val expanded = when {
            text == "~" -> Paths.PRIMARY_STORAGE
            text.startsWith("~/") -> Paths.PRIMARY_STORAGE + text.removePrefix("~")
            text.startsWith("/") -> text
            else -> when (current) {
                // 相对路径按当前目录解析；SAF 没有本地父目录，退回主存储根。
                is FileLocation.LocalPath -> Paths.join(current.path, text)
                is FileLocation.RemotePath -> Paths.join(current.path, text)
                is FileLocation.SafUri -> Paths.join(Paths.PRIMARY_STORAGE, text)
            }
        }
        return Paths.normalize(expanded)
    }

    /**
     * 当前输入是否已经等于 [current]（用于判断「提交了但没变化」）。
     */
    fun isSameLocation(raw: String, current: FileLocation): Boolean {
        val resolved = resolveInput(raw, current) ?: return false
        return resolved == current
    }
}

/**
 * 每个槽位一个的路径栏状态机（面包屑 ⇄ 可编辑路径）。
 *
 * ```
 *             点击路径文字             提交合法路径
 *  BREADCRUMB ───────────▶ EDITING ───────────────▶ BREADCRUMB(已导航)
 *      ▲                       │
 *      │   取消(返回键/失焦)    │ 提交空输入 → 保持 EDITING + [lastError]
 *      └───────────────────────┘
 * ```
 *
 * 注意：路径栏**不**校验目标是否存在 —— 那是仓库层的职责；这里只做词法规范化，
 * 因此可以在纯 JVM 单测里完整覆盖。
 */
class PathBarStateMachine(initialMode: PathBarMode = PathBarMode.BREADCRUMB) {

    /** 当前模式。 */
    var mode: PathBarMode = initialMode
        private set

    /** 最近一次提交失败的原因；成功或取消后为 `null`。 */
    var lastError: String? = null
        private set

    /** 当前是否处于路径编辑模式。 */
    val isEditing: Boolean get() = mode == PathBarMode.EDITING

    /** 进入编辑模式，并返回应预填到输入框的文本。 */
    fun beginEditing(current: FileLocation): String {
        mode = PathBarMode.EDITING
        lastError = null
        return PathBreadcrumb.editableText(current)
    }

    /** 取消编辑，回到面包屑模式。 */
    fun cancelEditing() {
        mode = PathBarMode.BREADCRUMB
        lastError = null
    }

    /**
     * 提交输入。
     *
     * @return 合法时返回目标位置并切回面包屑模式；非法时保持编辑模式、
     * 记录 [lastError] 并返回 `null`。
     */
    fun submit(raw: String, current: FileLocation): FileLocation? {
        val resolved = PathBreadcrumb.resolveInput(raw, current)
        if (resolved == null) {
            lastError = "路径无效：请输入目录路径"
            return null
        }
        mode = PathBarMode.BREADCRUMB
        lastError = null
        return resolved
    }

    /** 在面包屑与编辑模式之间切换，返回切换后应预填的文本（面包屑模式返回 `null`）。 */
    fun toggle(current: FileLocation): String? = if (isEditing) {
        cancelEditing()
        null
    } else {
        beginEditing(current)
    }
}
