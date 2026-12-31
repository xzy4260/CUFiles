package com.cufiles.data

import com.cufiles.core.FileLocation
import com.cufiles.core.Paths
import com.cufiles.core.SizeText

/**
 * 文件夹**递归总大小**的结果与协议（1.7.0 用户第 ④ 条 → 1.7.1 用户第 ⑦ 条）。
 *
 * ## 为什么它住在 `data` 而不是 `core`
 *
 * 1.7.0 把统计放在 `core/DirectorySize.kt`，而那份遍历**直接调 `java.io.File`** ——
 * 于是"算大小"与"读目录"走了**两条互不相干的通道**：用户选了 Shizuku，列表走
 * Shizuku、大小走原生；用户开了「仅使用 Root」，列表只用 Root、大小仍走原生。
 *
 * 用户原话（1.7.1 第 ⑦ 条）：
 *
 * > *「还有你没有对这个读取也做授权里的读取顺序（注意开启仅 root 则全部用 root
 * > 读取，反正就是行为完全跟随授权分组里的逻辑）」*
 *
 * 修法是把「算一棵树多大」变成 [FileRepository] 的一个方法（`statTree`）：每条通道
 * 各自实现，而**通道怎么选**只由 `HybridFileRepository` 决定 —— 与 `list()` 完全
 * 同一条 `runChain`。本文件是那个方法的**共享协议层**：结果类型、上限、以及各实现
 * 共用的命令与解析。
 *
 * ## 显示口径：**三档，必须分开**（1.7.2 用户第二次澄清）
 *
 * 用户原话：
 *
 * > *「只有统计失败才显示 >X 适用于文件夹内的部分可读部分不可读统计，
 * > **单文件读不到就直接不显示**」*
 *
 * 于是"文件夹"与"单文件"在**同一件事上给出不同答案**，因为它们的语义本来就不同：
 *
 * | 对象 | 情况 | 界面 |
 * |---|---|---|
 * | 文件夹 | 统计**完整** | `314MB` |
 * | 文件夹 | **部分可读、部分不可读** | `>314MB`（已统计部分是**真实下界**） |
 * | 文件夹 | 根目录**完全**读不到 | **只有日期**（不是 `>0B`，也不是 `—`） |
 * | 单文件 | 大小读不到 | **只有日期**（大小段整个不输出，连分隔符也不输出） |
 *
 * ### 为什么单文件不能显示 `>`
 *
 * 单文件的大小是一个**确定值**：要么 `stat` 到了（精确），要么没 stat 到
 * （**不知道**）。"至少 3MB"这种说法对单文件没有意义 —— 文件不可能比它自己大。
 * 而文件夹的"不完整"是**真的还没数完**，已统计部分是它的一个下界，`>` 才有信息量。
 *
 * 这条在代码里的落点有两处：
 * - **文件夹** → 本类的 [sizeText]（`>` 由 [unreadable] 触发）；
 * - **单文件** → `ui/browser/BrowserPane.kt` 的 `rememberEntrySubtitle`
 *   （`size < 0` 时把大小段整个丢掉，**不是**传空串给拼接函数）。
 *
 * ## 为什么不再用 `truncated` 一个标志
 *
 * 1.7.1 的 `truncated` 同时表达「超上限」「读不到子树」「find 被 timeout 杀掉」
 * 三种事。1.7.2 **取消了上限**，于是它的第一层含义消失了，而剩下两种的**处置
 * 完全不同**（下界 vs 无结果）。继续用一个布尔会让"上限"这个词永远留在类型里，
 * 下一个改的人必然要重新推导一遍它现在到底表示什么。
 *
 * 所以拆成两个**各自只有一种含义**的字段：[unreadable]（有几处没读到 ⇒ `>`）与
 * [rootUnreadable]（根就没读到 ⇒ 没有结果）。
 *
 * @property bytes 已统计到的总字节数。
 * @property files 统计到的文件数。
 * @property directories 统计到的子目录数。
 * @property unreadable **没读到**的子目录数。`> 0` ⇒ [bytes] 是下界 ⇒ 显示 `>X`。
 *   它与"被上限截断"无关（上限已经取消）；唯一来源是权限 / EACCES / 契约上的
 *   遍历失败（`find` 被 timeout 杀掉、超过显式传入的条目上限、达到深度上限）。
 * @property rootUnreadable 根目录**本身**读不到。`true` ⇒ 整次统计**没有结果**。
 */
data class DirectorySizeResult(
    val bytes: Long,
    val files: Int,
    val directories: Int,
    val unreadable: Int,
    val rootUnreadable: Boolean = false,
) {
    /**
     * 副标题里的大小文本；**`null` = 什么都不显示**。
     *
     * 三档判据（见类文档的表）：
     *
     * ```
     * rootUnreadable → null          // 只显示日期
     * unreadable > 0 → ">${bytes}"   // 部分可读 ⇒ 下界
     * 否则           → "${bytes}"    // 完整 ⇒ 精确值
     * ```
     *
     * ## 下界低于 1KB 时仍然静默
     *
     * 这是 1.7.1 实机抓到的反例：`/sdcard/1` 有 18536 项、76MB，其中绝大多数是
     * **0 字节**的夹具文件 —— 统计走到一半时累计值只有 **3B**，于是副标题显示
     * `>3B`：一个"下界"比真实值小四个数量级，比不显示还糟。
     *
     * 判据：下界只有在**已经扫到 1KB 以上**时才有信息量（`>1KB` 至少说明了量级）。
     * 低于这个值就**什么都不显示** —— 用户明确要求"读取失败或不读时什么都不显示，
     * 不要显示 `—`"。
     */
    fun sizeText(): String? = when {
        rootUnreadable -> null
        unreadable <= 0 -> SizeText.formatSize(bytes)
        bytes < MIN_MEANINGFUL_LOWER_BOUND -> null
        else -> ">" + SizeText.formatSize(bytes)
    }

    /**
     * 是否是"部分可读"（用户第二次澄清里明确要求显示 `>` 的那一档）。
     *
     * 供界面 / 诊断区分"精确值"与"下界" —— 它**不等价于** `sizeText() != null`
     * （低于 1KB 的下界是静默的）。
     */
    val partial: Boolean get() = !rootUnreadable && unreadable > 0

    companion object {
        /**
         * `>` 下界的最小可信字节数：1KB。
         *
         * 见 [sizeText] 的说明 —— 低于它的下界没有信息量，不如不显示。
         */
        const val MIN_MEANINGFUL_LOWER_BOUND = 1024L

        /** 根目录读不到：**没有结果**（不是 0B，也不是 `—`）。 */
        fun unreadableRoot(): DirectorySizeResult = DirectorySizeResult(
            bytes = 0L,
            files = 0,
            directories = 0,
            unreadable = 1,
            rootUnreadable = true,
        )
    }
}

/**
 * 一次统计的**上限**（三条通道共用，保证语义一致）。
 *
 * ## 1.7.2：条目上限与时间预算**取消**（用户第 ③ 条）
 *
 * 用户原话：
 *
 * > *「文件大小**无论多少都要统计**，异步执行不要吃性能，**只有**有的文件夹因为
 * > 某种原因**统计失败**才显示大于小于号这种的」*
 *
 * 这句话把 1.7.1 的口径推翻了一半：1.7.1 有 `maxEntries = 60000` + 时间预算
 * 2500ms，**够不到就停**，于是 6 万项以上的目录（`/sdcard/1` 就是 18536 项、
 * `/sdcard/Android` 更多）永远只能给出一个 `>` 下界 —— 而 `>` 原本的语义是
 * **"我没算完，这至少是多少"**，用户读到的却是"这里面的数字不可信"。
 *
 * 现在：
 *
 * | 上限 | 1.7.1 | 1.7.2 |
 * |---|---|---|
 * | [maxEntries] | 60000 | `Int.MAX_VALUE`（无限） |
 * | [timeBudgetMillis] | 2500ms | `Long.MAX_VALUE`（无限） |
 * | [maxDepth] | 32 | 32（**保留**，见下） |
 *
 * 于是 `>` 只会在**真的统计失败**时出现（子目录读不了、特权命令被 timeout 杀掉），
 * 这正是用户要的语义。
 *
 * ## 为什么深度上限**保留**
 *
 * 它不是"数量上限"，是**成环保险**：遍历刻意不解析 `canonicalPath`（每个目录一次
 * `realpath`，很贵），所以 `/sdcard` 上的符号链接理论上可以让遍历不终止。深度 32
 * 比真实存储最深（约 12 层）宽一倍多，正常目录**永远碰不到**它；一旦碰到，那说明
 * 树形状本身异常，报 `>` 是诚实的。
 *
 * ## 为什么"取消上限"不等于"卡死"
 *
 * 用户同时说了「异步执行**不要吃性能**」，所以不吃性能靠的是**另外三条**，而不是
 * 提前停下：
 *
 * 1. 每个目录边界 `ensureActive()` + 每 [DirectorySizeSampler.YIELD_EVERY_DIRECTORIES]
 *    个目录 `yield()`（见 `core/DirectorySize.kt`）；
 * 2. 进程级并发闸门 [DirectorySizeCache.DEFAULT_PARALLELISM]（**1**，1.7.2 从 2 降下来）；
 * 3. 行滚出屏幕即取消（`produceState` 的生命周期），所以只有**屏幕上真正看得见**
 *    的那几个文件夹在算。
 *
 * @property maxEntries 一次统计最多看多少个子项；`Int.MAX_VALUE` = 不限。
 * @property maxDepth 最大递归深度（成环保险，不是数量上限）。
 * @property timeBudgetMillis 时间预算；`Long.MAX_VALUE` = 不限。
 */
data class DirectorySizeLimits(
    val maxEntries: Int = DEFAULT_MAX_ENTRIES,
    val maxDepth: Int = DEFAULT_MAX_DEPTH,
    val timeBudgetMillis: Long = DEFAULT_TIME_BUDGET_MILLIS,
) {
    /** 条目数与时间是否都**不设限**（1.7.2 的默认口径）。 */
    val isUnlimited: Boolean
        get() = maxEntries >= Int.MAX_VALUE && timeBudgetMillis >= Long.MAX_VALUE

    companion object {
        /**
         * **不限条目数**（1.7.2 用户第 ③ 条：无论多少都要统计）。
         *
         * 1.7.1 是 60000。取消它之后，一个 100 万文件的目录会真的算完 —— 代价是几十秒
         * 的后台 IO，而用户明确接受了这个代价（他要的是准确数字，不是"至少"）。
         * 真正保护流畅性的是并发闸门 + 取消（见类文档），不是这个数字。
         */
        const val DEFAULT_MAX_ENTRIES = Int.MAX_VALUE

        /**
         * 最大递归深度 **32**。
         *
         * Android 的共享存储实测最深约 12 层（`Android/data/<pkg>/cache/xxx/yyy`）。
         * 32 层足够覆盖真实目录，同时把"符号链接成环"的代价压在 32 层之内。
         */
        const val DEFAULT_MAX_DEPTH = 32

        /**
         * **不限时间**（1.7.2 用户第 ③ 条）。
         *
         * 1.7.1 是 2500ms —— 那是"一个后台参考信息"的预算，与"无论多少都要统计"
         * 直接冲突。取消后，一次统计最多能占用一个 IO 线程直到用户滚走（行被回收时
         * 协程取消 ⇒ 遍历在下一个目录边界退出）。
         *
         * ⚠️ 特权通道（Shizuku / Root）仍有**命令级**硬超时
         * （[TreeCommands.DEFAULT_TIMEOUT_SECONDS]，1.7.2 从 6s 提到 180s）：
         * 那是防"通道卡住把 shell 占死"，与"统计上限"是两件事。
         */
        const val DEFAULT_TIME_BUDGET_MILLIS = Long.MAX_VALUE
    }
}

/**
 * 把一个目录位置规整成统计用的绝对路径。
 *
 * 与 `list()` 用**同一个** [StoragePaths.canonical]，因此"统计的目录"与"列的目录"
 * 永远是同一个字符串（否则两栏会在 `/sdcard` 与 `/storage/emulated/0` 之间分裂成两份缓存）。
 */
internal fun treePathOf(location: FileLocation, repository: FileRepository): String? =
    repository.localPathOf(location) ?: (location as? FileLocation.LocalPath)?.path?.let(Paths::normalize)

/**
 * 特权通道的**树统计命令**（`find -printf` + shell 侧累加）。
 *
 * ## 为什么在设备上累加，而不是把输出回传
 *
 * 1.7.0 的列表命令（`ShellFileRepository.LIST_COMMAND`）已经是"一条 `find -printf`，
 * 零 fork" —— 但**树统计**若照搬那个形状，就得把**整棵树**的 `%s` 全部回传：
 * `/sdcard/1` 是 18536 行、`Android` 更多，而跨 binder（Shizuku）回传 100KB+ 文本
 * 本身就要几十毫秒，还要在本进程再解析一遍。
 *
 * 所以在**设备端**用 `while read` 累加，只回传 3 个数字（`bytes|files|dirs`）。
 * 实测 `/storage/emulated/0/1`（18536 文件 / 427 目录）整条命令 **780ms** ——
 * 与原生通道同量级，而回传只有 20 字节。
 *
 * ## 三个数字分别怎么来
 *
 * ```
 * find "$D" -mindepth 1 -maxdepth <depth> -printf '%M|%s\n' [| head -n <entries+1>]
 *   %M 首字符 'd' → 目录（不累加字节：目录 size 没有意义）
 *   其它         → 文件（累加 %s）
 * ```
 *
 * - `%M` 是 `ls -l` 风格的类型+权限串，首字符即类型 —— toybox 的 `-printf` **不支持**
 *   `%y`（实测 `find: bad -printf %y`），所以用它（见 `ShellListingParser` 的长注释）；
 * - **1.7.2：`head -n` 默认不下发**（[DirectorySizeLimits.isUnlimited]）。用户要求
 *   「文件大小无论多少都要统计」，所以默认口径下这一级**不存在**，管道直通累加器；
 *   只有显式传了有限 `maxEntries` 的调用（单测 / 将来的设置项）才插回去，
 *   多读一条用来精确判断"是否被条目上限截断"；
 * - `maxdepth` 钉住深度（**成环保险**，不是数量上限）；
 * - 命令内部再套一层 `toybox timeout`：**通道卡住时必须有硬上限**，否则一次统计能把
 *   一条 shell 通道占住十几分钟（`ShellTransport` 自己的超时是 15s，太宽）。
 *
 * ## 为什么 `test -d … || exit 4` 并进来
 *
 * 与列表命令同一个理由：特权通道上每次 `exec` 都是一次 fork/exec（Shizuku 还多一次
 * binder 往返）。合并后"目录不存在 / 不是目录"与"统计"共享同一次启动。
 * 退出码 4 专表前者（与 `ShellFileRepository.EXIT_NOT_DIRECTORY` 同值）。
 */
object TreeCommands {

    /** 路径占位符（不会是合法路径的一部分）。 */
    const val POS = "@@CUFILES_TREE_DIR@@"

    /** 条目 / 深度 / 超时数字的占位符（避免 `String.format` 与 `%M`/`%s` 打架）。 */
    const val MAX_ENTRIES = "@@CUFILES_TREE_MAX_ENTRIES@@"
    const val MAX_DEPTH = "@@CUFILES_TREE_MAX_DEPTH@@"
    const val TIMEOUT_SECONDS = "@@CUFILES_TREE_TIMEOUT@@"

    /**
     * 命令自己的**硬超时**（秒）。
     *
     * `ShellTransport.exec` 的默认超时是 15s —— 对一个"副标题参考信息"来说太宽：
     * 一条卡住的通道会把整个 IO 池的一个线程按住 15 秒。
     *
     * ## 1.7.2：6s → 180s
     *
     * 1.7.1 取 6s 是因为统计本身有 2500ms 时间预算，6s 已经宽一倍多。现在**时间预算
     * 取消了**（用户要求"无论多少都要统计"）：一棵 100 万文件的树在 shell 通道上
     * 要跑几十秒，6s 会把每一次大目录统计都杀在半路 —— 于是用户看到的永远是 `>`，
     * 等于没改。
     *
     * 180s 的定位是**"通道真的卡死"的保险**，不是性能预算：正常统计在几秒内结束
     * （实测 `/sdcard/1` 18536 项全量 shell 遍历 **780ms**），只有 `su` 冷启动 +
     * 病态大小的树才会接近这个数。真的超了就按"读不到"处置（什么都不显示），
     * 这与"算到一个下界"是两件事 —— 后者会给出误导性数字。
     */
    const val DEFAULT_TIMEOUT_SECONDS = 180L

    /**
     * 统计一条目录树。
     *
     * 输出恰好一行：`<bytes>|<files>|<directories>|<find-exit>`。
     * 条目数达到上限（`head` 多读的那一条）⇒ 调用方按"截断"处置。
     *
     * ## 1.7.2：`head` 段可**省略**
     *
     * [MAX_ENTRIES] 占位符被替换成空串时，整段 `| toybox head -n ...` 消失 —— 管道
     * 直通累加器，条目数**不设限**（默认口径）。这样命令形状只由一处常量决定，
     * 不需要维护两条几乎相同的长串。
     *
     * ⚠️ 这里的 `$` 是给 **shell** 的（`$m` / `$s` / `$b` / `$d` / `$n`），
     * 不是 Kotlin 模板 —— 源码里必须写成 `\$`，否则 Kotlin 会去找名为 `m` 的变量。
     */
    const val STAT_COMMAND: String =
        "test -d $POS || exit 4; " +
            // ⚠️ 用 `-H`（跟随**命令行参数**上的符号链接）而不是默认的不跟随：
            // 统计的是"这个目录这棵树"，`/sdcard` → `/storage/emulated/0` 这种软链
            // 若不被跟随，`find` 会把它当成一个"符号链接文件"直接结束 ——
            // 结果是一个**静默的 0B**（实测在 `su` 通道上抓到过）。
            // `-H` 只影响起点，不影响树内部的链接（那仍然不跟随，避免成环）。
            "{ toybox timeout $TIMEOUT_SECONDS toybox find -H $POS -mindepth 1 -maxdepth $MAX_DEPTH " +
            "-printf '%M|%s\\n' 2>/dev/null; " +
            // find 的退出码写成最后一条记录（`T|<code>`）塞进同一个流：
            // 管道里 `$?` 只反映最后一个命令，所以在**同一个花括号组**里紧接着取。
            // 有了它，调用方能区分"树真的只有这么小"与"被 timeout 杀在半路"——
            // 后者必须报成**下界**，否则用户会看到一个远小于真实的数字。
            "printf 'T|%s\\n' \"\$?\"; } 2>/dev/null " +
            // 条目上限（默认口径下这段为空 → 不限制条目数，见类文档）。
            "|$MAX_ENTRIES { " +
            "n=0; b=0; d=0; tc=''; " +
            "while IFS='|' read -r m s; do " +
            "case \"\$m\" in " +
            "T) tc=\"\$s\" ;; " +
            "d*) d=\$((d+1)) ;; " +
            "*) n=\$((n+1)); case \"\$s\" in ''|*[!0-9]*) ;; *) b=\$((b+s)) ;; esac ;; " +
            "esac; " +
            "done; " +
            "printf '%s|%s|%s|%s\\n' \"\$b\" \"\$n\" \"\$d\" \"\$tc\"; }"

    /**
     * 把占位符换成真实参数（**显式替换，不用 `String.format`**）。
     *
     * `String.format` 会直接抛 `UnknownFormatConversionException: Conversion = 'M'` ——
     * 上面那个串里带着给 `find -printf` 的 `%M` / `%s`（真机上踩到过）。
     *
     * @param quotedPath 已由 [Quoting.shQuote] 转义的目录路径。
     * @param limits 上限。[DirectorySizeLimits.isUnlimited] 时 [MAX_ENTRIES] 被替换成
     *   **空串**（整段 `head` 消失）；否则替换成 ` toybox head -n <maxEntries+1> |`
     *   （见对象文档）。
     */
    fun statCommandFor(
        quotedPath: String,
        limits: DirectorySizeLimits,
        timeoutSeconds: Long = DEFAULT_TIMEOUT_SECONDS,
    ): String = STAT_COMMAND
        .replace(POS, quotedPath)
        .replace(MAX_DEPTH, limits.maxDepth.coerceAtLeast(1).toString())
        .replace(MAX_ENTRIES, headSegmentFor(limits))
        .replace(TIMEOUT_SECONDS, timeoutSeconds.coerceAtLeast(1L).toString())

    /**
     * `head` 那一段（含前后管道符），或**空串**表示"不限条目数"。
     *
     * 单独抽出来是为了让"到底限没限"这件事能被单测直接断言 —— 命令串本身有 700 多个
     * 字符，`contains("head -n")` 这种判据看不懂它到底限制了没有。
     */
    internal fun headSegmentFor(limits: DirectorySizeLimits): String {
        if (limits.isUnlimited) return ""
        val entries = limits.maxEntries.coerceIn(1, Int.MAX_VALUE - 1)
        return " toybox head -n ${entries + 1} |"
    }

    /**
     * 解析 [STAT_COMMAND] 的那一行输出。
     *
     * @return 解析不出（命令被截断、通道提前退出、输出被 stderr 污染）时返回 `null` ——
     *   调用方按"读不到"处置（[DirectorySizeResult.unreadableRoot]），**不要**猜一个 0。
     */
    fun parseStatOutput(raw: String, limits: DirectorySizeLimits = DirectorySizeLimits()): DirectorySizeResult? {
        // 取**最后一行**带 `|` 的：`find` 的 stderr 已被丢弃，但 shell 仍可能打出别的行
        // （例如 su 的提示）。真正的结果一定是最后一行。
        val line = raw.lineSequence().lastOrNull { it.contains('|') }?.trim() ?: return null
        val fields = line.split('|')
        if (fields.size < 3) return null
        val bytes = fields[0].trim().toLongOrNull() ?: return null
        val files = fields[1].trim().toIntOrNull() ?: 0
        val directories = fields[2].trim().toIntOrNull() ?: 0
        // find 的退出码（第 4 个字段，可能因为 `head` 提前关管道而缺失）：
        // 非 0 且非空 ⇒ 遍历没走完（被 `toybox timeout` 杀掉 / 子树 EACCES），
        // 此时数字是**下界**。
        val timeoutCode = fields.getOrNull(3)?.trim()?.toIntOrNull()
        val walkKilled = timeoutCode != null && timeoutCode != 0
        // `head -n (cap + 1)`：总条目**超过**上限 ⇒ 也被截断（同样是下界）。
        //
        // 1.7.2：默认口径 [DirectorySizeLimits.isUnlimited] 时这一级**不存在**
        // （命令里没有 `head`），因此这里恒为 false —— `>` 只表达"真的没算完"。
        // 用 Long 比较避免两个大 int 相加溢出成负数（那会让判据永远不成立）。
        val overCap = limits.maxEntries < Int.MAX_VALUE &&
            files.toLong() + directories.toLong() > limits.maxEntries.toLong()
        // 1.7.2：`unreadable` 是**唯一**触发 `>` 的字段（`truncated` 已删除）。
        // `find` 非 0 退出码 ⇒ 遍历没走完（被 timeout 杀掉 / 子树 EACCES）⇒ 下界；
        // 超过显式上限 ⇒ 同样没数完。两者都记 1 处"没读到"。
        val unreadable = if (walkKilled || overCap) 1 else 0
        return DirectorySizeResult(
            bytes = bytes,
            files = files,
            directories = directories,
            unreadable = unreadable,
        )
    }
}

/**
 * 便于诊断：把树统计的结果写成一行（`PrivilegeLog` 用）。
 *
 * 1.7.2 起打的是 `partial` 而不是 `truncated` —— 前者才是"该不该显示 `>`"的
 * 真正判据（见 [DirectorySizeResult.partial]）。验收时
 * `adb logcat -s CUFilesPrivilege:D` 里直接读这一行即可判断某目录落的是三档里的哪一档。
 */
internal fun DirectorySizeResult.describe(): String =
    "bytes=$bytes files=$files dirs=$directories partial=$partial " +
        "unreadable=$unreadable rootUnreadable=$rootUnreadable text=${sizeText() ?: "<none>"}"

/** 便于诊断：绝对路径的短形式。 */
internal fun shortPath(path: String): String = if (path.length <= 90) path else "…" + path.takeLast(89)
