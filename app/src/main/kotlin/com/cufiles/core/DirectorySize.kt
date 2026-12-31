package com.cufiles.core

import com.cufiles.data.DirectorySizeLimits
import com.cufiles.data.DirectorySizeResult
import com.cufiles.data.FileRepository
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import java.io.File

/**
 * 文件夹**递归总大小**的**原生遍历引擎** + 进程级缓存（1.7.0 第 ④ 条 → 1.7.1 第 ⑦ 条）。
 *
 * ## 1.7.1 的根因：这份遍历**没走授权链**（已修）
 *
 * 1.7.0 的 `DirectorySizeSampler` 自己 `File.listFiles()` 递归，而列表走的是
 * `HybridFileRepository` 的三级降级链（原生 → Shizuku → Root，「仅使用 Root」时独占 Root）。
 * 于是：
 *
 * | 用户的授权设置 | 列表怎么读 | 1.7.0 的大小怎么算 |
 * |---|---|---|
 * | 原生 | 原生 | 原生 ✅ |
 * | Shizuku | 原生 → Shizuku | **原生** ❌（`Android/data` 永远算不出来） |
 * | 仅使用 Root | **只用 Root** | **原生** ❌（连"只用 Root"都没生效） |
 *
 * 用户原话（1.7.1 第 ⑦ 条）：
 *
 * > *「还有你没有对这个读取也做授权里的读取顺序（注意开启仅 root 则全部用 root
 * > 读取，反正就是行为完全跟随授权分组里的逻辑）」*
 *
 * ## 现在的分层（**通道的选择只在一处**）
 *
 * ```
 * DirectorySizeCache            ← 缓存 + 并发闸门（本文件，只认 FileRepository）
 *   └ FileRepository.statTree   ← 各通道各自实现：
 *         NativeFileRepository    → 本文件的原生遍历（DirectorySizeSampler.measure）
 *         ShellFileRepository     → 一条 shell 命令（find -printf + 设备端累加）
 *         HybridFileRepository    → 与 list() **同一条** runChain（三级降级 / 仅 Root 独占）
 *         RemoteRouterRepository  → 与 list() 同一条按位置路由
 * ```
 *
 * 于是"行为完全跟随授权分组里的逻辑"是**结构性**成立的：大小统计与列目录走的是同一个
 * 降级链对象，没有第二处需要同步维护。
 *
 * ## 为什么原生遍历引擎还在这里
 *
 * 原生通道没有"一条命令算完"的手段（`java.io.File` 只能一个一个 stat），因此树上限 /
 * 可取消 / 部分结果诚实这三条性质仍然需要：
 *
 * | 约束 | 实现 | 不做会怎样 |
 * |---|---|---|
 * | **不在主线程** | 调用方 `withContext(Dispatchers.IO)`（见 [DirectorySizeCache]） | 主线程 2 秒 = ANR |
 * | **可取消** | 每个目录边界 `ensureActive()` + 每 64 个目录 `yield()` | 用户点进别的目录后，旧统计还在空转吃 CPU |
 * | **有上限** | [DirectorySizeLimits]：条目数 / 深度 / 时间预算 | `Android/` 递归几万项，几十秒才出结果 |
 * | **有并发上限** | [DirectorySizeCache] 的 `Semaphore(2)` | 一屏 13 个文件夹同时开 13 棵树 = IO 抖动 |
 *
 * ## 为什么"达到上限就返回部分结果"而不是"继续算到完"
 *
 * 副标题只是**参考信息**。一个 3GB 的目录算十几秒才出结果，而界面上会显示"至少这么多"。
 * 所以达到上限就停，并把 `truncated` 置 true。用户看到的是 `>1.2GB`，而不是一个
 * 看起来精确、实际只扫了一部分的数字 —— 但当这个下界本身没有信息量（<1KB）时，
 * 1.7.1 起**什么都不显示**（见 [DirectorySizeResult.sizeText]）。
 *
 * ## ⚠️ 1.7.2：上限**已经取消**，`truncated` 这个标志也删了
 *
 * 用户要求「文件大小无论多少都要统计，只有统计失败才显示 `>`」。于是"提前停下"
 * 只剩**一种**来源 —— 读不到（[DirectorySizeResult.unreadable]）。上面这段是 1.7.1
 * 的历史说明，保留是为了让下一个人知道 `>` 的语义是怎么演变的。
 *
 * ## 为什么不跟着符号链接走
 *
 * `/sdcard` 上有 `Android/media` 之类的软链。跟随会让遍历变成"无穷深"（靠深度上限兜底，
 * 但会白吃整个预算）。这里用 `File.isDirectory`（跟随链接判断类型）+ **深度上限**控制，
 * 不去解析 `canonicalPath`（每个目录一次额外 `realpath`，很贵）。
 *
 * ## 可测性
 *
 * 遍历本身只通过 [DirectoryChildrenLister] 拿子项，**不直接调 `java.io.File`** ——
 * 因此 `DirectorySizeTest` 可以用一棵假文件树把「条目上限 / 深度上限 / 时间预算 / 取消」
 * 四条分支逐条钉住，不需要真实磁盘。
 */
object DirectorySizeSampler {

    /** 遍历上限的别名（1.7.1 起这类常量住在 `data/DirectorySizeStat.kt`，三条通道共用）。 */
    typealias Limits = DirectorySizeLimits

    /** 一次统计最多看 **60000** 个子项（见 [DirectorySizeLimits.DEFAULT_MAX_ENTRIES] 的依据）。 */
    const val DEFAULT_MAX_ENTRIES = DirectorySizeLimits.DEFAULT_MAX_ENTRIES

    /** 最大递归深度 **32**（见 [DirectorySizeLimits.DEFAULT_MAX_DEPTH]）。 */
    const val DEFAULT_MAX_DEPTH = DirectorySizeLimits.DEFAULT_MAX_DEPTH

    /** 时间预算 **2500ms**（见 [DirectorySizeLimits.DEFAULT_TIME_BUDGET_MILLIS]）。 */
    const val DEFAULT_TIME_BUDGET_MILLIS = DirectorySizeLimits.DEFAULT_TIME_BUDGET_MILLIS

    /**
     * 每遍历这么多个目录就让出一次执行权（见 `measure` 里的 `yield`）。
     *
     * 64 是个折中：一次 `yield` 约几微秒，而一个目录的 `listFiles` 通常是几十微秒到
     * 几毫秒 —— 摊下来不到 1% 的额外开销，却让"取消"变成确定的行为。
     */
    const val YIELD_EVERY_DIRECTORIES = 64

    /**
     * **层内**每遍历这么多个条目就让出一次执行权 + 查一次取消（1.7.2 新增）。
     *
     * ## 为什么目录边界那一档不够了
     *
     * 1.7.1 有条目上限 60000，所以"一个目录里的条目"最多贡献 6 万次迭代 —— 那仍然
     * 是一次可以接受的独占。1.7.2 取消上限后，`/sdcard/bigcap` 这种单层 6 万+、
     * 甚至 100 万文件的目录会让 `for (child in children)` 连续跑完才回到循环头，
     * 期间的**取消信号完全进不来**（`ensureActive()` 在循环头）。
     *
     * ## 4096 的依据
     *
     * 一次迭代 = 一次字段读 + 一两次加法，约 10ns 量级；4096 次约 40µs。相对一次
     * `listFiles`（几十µs~几 ms）是同量级，因此额外开销可忽略；而它把取消的
     * 响应粒度压到 40µs，用户滚走一行时后台统计**立刻**开始退出。
     */
    const val YIELD_EVERY_ENTRIES = 4096

    /**
     * 统计 [root] 下所有后代的大小。
     *
     * @param root 起始目录的绝对路径。
     * @param lister 目录列举器（生产实现是 [LocalDirectoryChildren]）。
     * @param limits 遍历上限。
     * @param clock 单调时钟（毫秒），单测可注入。
     * @param realPath 把一个目录路径解析成"真实的物理身份"（生产实现是
     *   `File.canonicalPath`）；`null`（缺省）= 不做环检测，只用 [DirectorySizeLimits.maxDepth]
     *   兜底。**1.7.2 新增**，见下方「取消上限之后为什么还需要环检测」。
     * @return 部分或完整的统计结果；**取消会抛出 `CancellationException`**，其余情况不抛。
     */
    suspend fun measure(
        root: String,
        lister: DirectoryChildrenLister,
        limits: DirectorySizeLimits = DirectorySizeLimits(),
        clock: () -> Long = MonotonicClock,
        realPath: ((String) -> String?)? = null,
    ): DirectorySizeResult {
        val started = clock()
        var bytes = 0L
        var files = 0
        var directories = 0
        var skipped = 0
        // 1.7.2：不再有 `truncated` 这个混合标志。`skipped` 直接就是结果里的
        // `unreadable`（>0 ⇒ 下界 ⇒ 显示 `>`），"根读不到"单独用 unreadableRoot()。

        // 取消探针：交给 lister，让它在**单次 `children()` 内部**也能及时收手。
        // `ensureActive()` 只在这里的检查点生效，而一次 `listFiles()` + 逐条 `stat`
        // 可能是两秒 —— 那段必须自己会放弃。
        val context = currentCoroutineContext()
        val shouldStop: () -> Boolean = { !context.isActive }

        // 根目录本身读不出来 ⇒ **没有结果**（不是 0B，也不是 `—`）。1.7.1 第 ⑦ 条。
        //
        // 1.7.2：走 `childrenOrStop` —— 一次 `listFiles()` + 逐条 `stat` 在 6 万条
        // 量级上要 2 秒（实测），那段工作必须能被放弃（见 [LocalDirectoryChildren]）。
        val rootChildren = lister.childrenOrStop(root, shouldStop) ?: return DirectorySizeResult.unreadableRoot()

        // ── 环检测（1.7.2）────────────────────────────────────────────────
        //
        // 1.7.1 有条目上限 60000：符号链接成环时最多烧 6 万次迭代就停，代价可接受。
        // 1.7.2 取消上限后它变成**真正的风险**：深度上限 32 只限制"最深几层"，
        // 却挡不住"每一层都翻倍"—— 一棵每层有两个指回祖先的软链的树，就是 2^32 次
        // 遍历。用户要的是"算完"，不是"算到死"。
        //
        // 判据：目录的**真实路径**（`realpath`）进已访问集合。同一个物理目录无论从
        // 哪条软链进来，只算一次 —— 这正是 `find` 默认（不跟随树内软链）的语义，
        // 因此**不标记 truncated**：那不是"没算完"，是"这块已经算过了"。
        //
        // 成本：每个**目录**一次 `realpath`（不是每个文件）。实测 `/sdcard` 全树
        // 约 400 个目录，`realpath` 合计 < 10ms —— 与动辄几十万次 `stat` 相比可忽略。
        // `root` 自己先入集合，于是"直接指回根"的软链也会被挡住。
        val visitedReal = if (realPath == null) null else HashSet<String>().also { seen ->
            realPath(root)?.let(seen::add)
        }

        // 显式栈（不用递归）：深度上限只有 32，但用栈能让"每轮循环都查一次取消 /
        // 预算"这件事只写在一处，也让实现里没有调用栈的增长。
        //
        // ⚠️ 根目录**不入栈**：它的子项已经在 `rootChildren` 里（上面那次 `children`
        // 既用于"能不能读"的判定，也直接当作第 0 层的结果）。早期版本两者都做了，
        // 根目录被走了两遍 —— 单元测试当场抓到（字节数正好翻倍）。
        val stack = ArrayDeque<Pair<String, Int>>()
        var visited = 0
        var pending: List<TreeChild>? = rootChildren

        var directoriesWalked = 0
        while (pending != null || stack.isNotEmpty()) {
            // 取消点放在**每个目录**边界：一个目录里的 children 是一次不可中断的
            // 系统调用（`listFiles`），粒度再细也没有意义。
            currentCoroutineContext().ensureActive()

            // 每 64 个目录**让出一次**执行权。
            //
            // `ensureActive()` 只"检查"不"挂起" —— 在单线程调度器（以及
            // `runBlocking` 的测试环境）里，一个跑得飞快的循环永远不会把线程交出去，
            // 于是**取消信号根本没机会进来**。`yield()` 是这条循环唯一的协作点。
            if (++directoriesWalked % YIELD_EVERY_DIRECTORIES == 0) yield()

            // ⚠️ 1.7.2：默认 [DirectorySizeLimits.isUnlimited] ⇒ `maxEntries` 是
            // `Int.MAX_VALUE`、`timeBudgetMillis` 是 `Long.MAX_VALUE`，这两条分支
            // **永远不会成立**（`visited` 是 Int，加不到 `Int.MAX_VALUE`；时钟差
            // 到不了 `Long.MAX_VALUE`）。它们只在调用方显式传入有限上限时生效
            // —— 单测仍然用它们钉"达到上限就停"这一条性质。
            // ⚠️ 1.7.2：默认口径下这两条**永远不成立**（`isUnlimited`）。它们只在
            // 调用方显式传入有限上限时生效（单测 / 未来的设置项）。触发时意味着
            // "还有没数到的条目" ⇒ 已统计部分是下界 ⇒ 记进 `skipped`（= unreadable）。
            if (visited >= limits.maxEntries) {
                skipped = maxOf(skipped, 1)
                break
            }
            if (clock() - started >= limits.timeBudgetMillis) {
                skipped = maxOf(skipped, 1)
                break
            }

            val children: List<TreeChild>
            val depth: Int
            val rootBatch = pending
            if (rootBatch != null) {
                children = rootBatch
                depth = 0
                pending = null
            } else {
                val (path, d) = stack.removeLast()
                val listed = lister.childrenOrStop(path, shouldStop)
                if (listed == null) {
                    // 读不了（权限 / 竞态删除）：跳过这一棵子树，但如实计数。
                    //
                    // ⚠️ 同时必须计入 `skipped`（= 结果里的 `unreadable`）：那一棵子树
                    // 的字节**没有算进去**，所以 [DirectorySizeResult.bytes] 是**下界**。
                    // 不计的话界面会把一个"少算了整棵子树"的数字当成精确值显示 ——
                    // 那正是本工程反复修过的诚实性问题。
                    skipped++
                    continue
                }
                children = listed
                depth = d
            }
            for (child in children) {
                visited++
                if (child.isDirectory) {
                    // 环检测：同一个**物理**目录只走一次（见 `visitedReal` 的说明）。
                    // 软链成环时这是唯一能在"不设条目上限"之后还保证终止的东西。
                    val real = if (visitedReal == null) {
                        null
                    } else {
                        realPath?.invoke(child.path)
                    }
                    if (real != null && !visitedReal!!.add(real)) {
                        // 已经算过的同一块盘上目录：**跳过，但不算 unreadable**
                        // —— 它没有让统计"少算"，只是避免重复计数。
                        continue
                    }
                    directories++
                    if (depth + 1 >= limits.maxDepth) {
                        // 深度到顶：这一棵子树的字节没算进去 ⇒ 下界。
                        skipped = maxOf(skipped, 1)
                    } else {
                        stack.addLast(child.path to depth + 1)
                    }
                } else {
                    files++
                    if (child.size > 0L) bytes += child.size
                }
                // ⚠️ 1.7.2：**层内**也要有协作点。
                //
                // 1.7.1 的 `yield()` 只在"目录边界"（上面那个循环头）—— 那在有条目
                // 上限时够用（最多 6 万次迭代）。现在条目**不设限**，一个 100 万文件的
                // 单层目录会在这里连续迭代 100 万次：既不给调度器让路，也不检查取消，
                // 表现就是"统计中的那个线程卡死一段时间"。
                //
                // 4096 是这批工作的**批大小**：一次迭代只是加法 + 一次字段读，4096 次
                // 约几十微秒，摊下来远低于 1% 开销；而它把"取消的响应粒度"从
                // "整个目录"降到"4096 个条目"。
                if (visited % YIELD_EVERY_ENTRIES == 0) {
                    currentCoroutineContext().ensureActive()
                    yield()
                }
                if (visited >= limits.maxEntries) {
                    skipped = maxOf(skipped, 1)
                    break
                }
            }
        }

        return DirectorySizeResult(
            bytes = bytes,
            files = files,
            directories = directories,
            // `skipped` 是**唯一**的"没读到"计数（1.7.2 起没有 truncated 这个混合标志）。
            unreadable = skipped,
        )
    }
}

/**
 * 目录里的一个子项：只保留统计需要的三个字段。
 *
 * ## 为什么它住在 `core`（而不是和结果类型一起放 `data`）
 *
 * [DirectoryChildrenLister] 是**纯遍历抽象**（不碰任何通道、不碰 Android API），
 * 它的测试（`DirectorySizeTest`）用一棵 `Map<String, List<TreeChild>>` 的假树就能把
 * 上限 / 取消 / 跳过四条分支全部覆盖，不需要真实磁盘、也不需要仓库。
 *
 * 把 `TreeChild` 与 lister 放在一起，那个测试的 import 面最小（只有 `core`）。
 * 结果类型 [DirectorySizeResult] 与上限 [DirectorySizeLimits] 在 `data`，
 * 因为它们要经 [FileRepository.statTree] 跨层传递。
 */
data class TreeChild(
    val path: String,
    val isDirectory: Boolean,
    val size: Long,
)

/**
 * 目录列举器：给定绝对路径，返回它直接子项；读不了返回 `null`。
 *
 * 抽成接口的唯一目的是**可测**：`DirectorySizeTest` 用一棵由 `Map<String, List<TreeChild>>`
 * 描述的假树，就能把上限 / 取消 / 跳过四条分支全部覆盖，不依赖真实磁盘。
 *
 * ## 1.7.2：为什么多了一个"带取消探针"的重载
 *
 * 取消上限之后，**一次 `children()` 调用的内部**也可能跑很久：`/sdcard/bigcap`
 * 有 61021 个条目，`listFiles()` 拿回数组之后还要逐条 `isDirectory` / `length`
 * （实测 **2.0 秒**，见 `docs/T2-SIZE-NOROOT.md` §1.5）。
 *
 * 这 2 秒里 `measure` 的协程无法被取消 —— 它阻塞在这一次调用里。用户在这个窗口
 * 滚走时，那段工作会继续跑完，再在下一个检查点发现"没人要了"。所以给 lister
 * 一个探针：**每批条目问一次"还要不要继续"**，不要了就带着已经拿到的部分返回。
 *
 * 缺省实现忽略探针（直接调 [children]），因此所有既有假树 / 测试零改动。
 */
fun interface DirectoryChildrenLister {
    fun children(path: String): List<TreeChild>?

    /**
     * 带取消探针的版本（1.7.2）。
     *
     * @param shouldStop 返回 `true` 表示调用方已经不要这次结果了（协程被取消）。
     *   实现应当**尽快**返回已拿到的部分（而不是抛异常）：部分结果会被
     *   [DirectorySizeSampler.measure] 丢弃（因为协程已取消），但及时返回能让
     *   `measure` 走到下一个 `ensureActive()`，从而真正结束。
     */
    fun childrenOrStop(path: String, shouldStop: () -> Boolean): List<TreeChild>? = children(path)
}

/**
 * 生产实现：`java.io.File.listFiles()`（原生通道）。
 *
 * 只做一次 `listFiles`，**不对每个子项再额外 `exists()` / `canonicalPath`** ——
 * 子项的"是不是目录"与"多大"都从 `File` 的轻量属性拿。真正的浪费是**再**去
 * `canonicalPath` 或 `exists()`，这里没有。
 *
 * ## 为什么用 `File.listFiles()` 而不是更省 syscall 的写法（有意的取舍）
 *
 * `File.listFiles()` 返回的每个 `File` 只是一个路径字符串，之后每次 `isDirectory` /
 * `length` 都是**一次独立的 `stat`**。理论上 `dirent.d_type` 能省掉一半，但
 * `java.io.File` **不暴露 `d_type`**，`android.system.Os.readdir` 也不返回它。
 * 为副标题这个**参考信息**引入 JNI 不值得。
 *
 * 折中：`isDirectory` 在前，是目录就**不再**取 `length`（目录大小没意义）——
 * 目录多的层能省一半 syscall。
 */
object LocalDirectoryChildren : DirectoryChildrenLister {

    override fun children(path: String): List<TreeChild>? = childrenOrStop(path) { false }

    /**
     * 每处理这么多条目问一次"还要不要继续"（1.7.2）。
     *
     * 512 的依据：逐条 `stat` 在共享存储上约 **32µs**（61021 条 2.0 秒 ⇒ 33µs/条），
     * 512 条约 **17ms** —— 比一帧（16.7ms）略多，是"取消响应"与"探针开销"的折中。
     * 再小（64）会让每 2ms 调一次 lambda，在 6 万条上多出近千次虚调用；
     * 再大（4096）就回到"一段 130ms 的不可取消工作"。
     */
    private const val CANCEL_CHECK_EVERY = 512

    override fun childrenOrStop(path: String, shouldStop: () -> Boolean): List<TreeChild>? {
        val listed = try {
            File(path).listFiles()
        } catch (_: SecurityException) {
            null
        } catch (_: RuntimeException) {
            // 个别 ROM 在 EACCES 时抛的不是 SecurityException。
            null
        } ?: return null

        val out = ArrayList<TreeChild>(listed.size)
        var index = 0
        for (file in listed) {
            // 1.7.2：**这一次 `children()` 内部**也要能被放弃。
            //
            // `listFiles()` 本身不可中断（一次系统调用拿回整个数组），但"逐个
            // `stat`"是可放弃的：61021 条实测 2.0 秒，用户在这个窗口滚走时，
            // 不检查就会把这两秒白跑完。返回已拿到的部分，让 `measure` 走到下一个
            // `ensureActive()` —— 那才是真正结束的位置。
            if (++index % CANCEL_CHECK_EVERY == 0 && shouldStop()) return out
            // ── 1.7.2 修订：**不跟随符号链接**（这是一个真实 bug，不只是显示问题）──
            //
            // `File.isDirectory` 会**跟随**软链。在伪文件系统上那是灾难：
            //
            // ```bash
            // $ ls -ld /proc/self/root          → lrwxrwxrwx … /proc/self/root -> /
            // $ du -sk /proc                     → 0            （du 不跟随软链）
            // $ find -L /proc -maxdepth 4 ...    → 3.78 GB      （跟随 ⇒ 整棵根文件系统）
            // ```
            //
            // `/proc/<pid>/root`、`/proc/<pid>/cwd` 都指向 `/` 或某个目录，每个进程
            // 一份（本机 40 个 `-> /`）。跟着走进去，一次"统计 /proc"就等于把**整个
            // 根文件系统**算了一遍（实测我们报了 4.47GB，而 `/proc` 里最大的单文件
            // 只有 44969 字节）。
            //
            // 环检测挡不住它：`/proc/1/root`、`/proc/2/root` 的 `realPath` 都是 `/`，
            // 但 `/` 本身**不在**起点 `/proc` 的已访问集合里，于是第一次进得去。
            //
            // 判据必须是 `lstat` 语义（`Files.isSymbolicLink`），而不是 `stat`。
            // 代价：每个条目多一次 `lstat`? —— **不**，`readAttributes(…, NOFOLLOW_LINKS)`
            // 一次就拿到类型，与原来的 `isDirectory` 同量级。
            val attrs = try {
                java.nio.file.Files.readAttributes(
                    file.toPath(),
                    java.nio.file.attribute.BasicFileAttributes::class.java,
                    java.nio.file.LinkOption.NOFOLLOW_LINKS,
                )
            } catch (_: Exception) {
                // 竞态删除 / EACCES / 单测桩：与旧的 "continue" 同口径。
                continue
            }
            if (attrs.isSymbolicLink) {
                // 软链**本身**不占内容空间（st_size 是目标路径的长度，几十字节），
                // 也不该被走下去。当成"0 字节的非目录"记账：既不计入目录数（避免
                // 让人以为目标被算过），也不让它的 st_size 污染总数。
                out.add(TreeChild(path = file.absolutePath, isDirectory = false, size = 0L))
                continue
            }
            // 顺序刻意如此：目录**不**取 `length`（省一次 syscall）。
            val isDir = attrs.isDirectory
            val size = if (isDir) {
                -1L
            } else {
                // 用同一次 `readAttributes` 拿到的 size（已经是 lstat 的 st_size），
                // 再跑一次 `file.length()` 就是重复系统调用。
                attrs.size()
            }
            out.add(TreeChild(path = file.absolutePath, isDirectory = isDir, size = size))
        }
        return out
    }

    /**
     * 目录的**物理身份**（`realpath`），用于 1.7.2 的环检测。
     *
     * 只在**目录**上调用（见 `DirectorySizeSampler.measure`），因此一次全树统计的额外
     * 系统调用数 = 目录数（`/sdcard` 全树约 400），与几十万次 `stat` 相比可忽略。
     *
     * 取不到（EACCES / 名太长 / 竞态删除）返回 `null` —— 调用方按"无法判定"处理，
     * 退回纯深度上限保护，**不会**因为一个 `realpath` 失败而放弃整次统计。
     *
     * 为什么不用 `File.canonicalFile`：那会**再 new 一个 File 对象**（每个目录一次
     * 分配），而 `canonicalPath` 直接返回字符串。
     */
    fun realPathOf(path: String): String? = try {
        File(path).canonicalPath
    } catch (_: Throwable) {
        // IOException（含 ELOOP）/ SecurityException：都按"无法判定"处理。
        null
    }
}

/** 单调时钟（毫秒）：`nanoTime` 不受系统时间调整影响，因此时间预算不会因为改时间而失效。 */
internal val MonotonicClock: () -> Long = { System.nanoTime() / 1_000_000L }

/**
 * 文件夹大小的**进程级**缓存 + 并发闸门。
 *
 * ## 为什么需要这一层（而不是每个行各算各的）
 *
 * 1. **缓存**：滚走再滚回来、两栏显示同一个目录、返回上一级再进去 —— 同一路径会被
 *    反复请求，不缓存就是每次都重算。
 * 2. **并发闸门**：[parallelism] 只允许 1 棵树同时跑（1.7.2 从 2 降下来，见
 *    [DEFAULT_PARALLELISM] 的依据）。一屏 13 个文件夹若同时开扫，会把磁盘 IO
 *    队列打满，**列表滚动**（同一条 IO 路径）就开始掉帧 —— 那正是 1.1.0 花大力气
 *    修掉的东西。取消上限之后这一步**更重要**：一次统计从"最多 2.5 秒"变成"可能
 *    几十秒"，两棵并发就是几十秒的双倍 IO 压力。
 * 3. **可取消**：行滚出屏幕 / 换目录时，调用方的协程被取消 ⇒ 遍历在下一个目录边界
 *    （以及每 [DirectorySizeSampler.YIELD_EVERY_ENTRIES] 个条目）退出并**释放闸门**，
 *    下一个等着的文件夹才开始。快速滚动因此不会累积半截遍历。
 * 4. **重复请求不重复遍历**：拿到闸门后会**再查一次缓存** —— 两个请求同时进来时，
 *    后到的那个在这里直接命中。
 *
 * ## ⚠️ 缓存必须跟着**口径**走（1.7.1 新增）
 *
 * 用户拨「仅使用 Root」后，`HybridFileRepository` 是**同一个对象**（`rootOnly` 是
 * 一个 lambda），但同一个目录经 Root 与经原生可能算出**完全不同的数字**
 * （Root 能进 `Android/data`）。若缓存只按路径存，用户拨完开关看到的是**上个口径**的
 * 数字 —— 那等于"设置没生效"。
 *
 * 所以调用方在口径可能变化的时刻调一次 [bind]（它比对仓库身份、变了就清空缓存）。
 *
 * ## 缓存口径
 *
 * - 键 = 绝对路径；值 = 已格式化的文本（`6.73MB` / `>1.2GB`）。
 * - **不设 TTL**：目录大小的变化不是高频事件，而 TTL 会让"用户手动刷新后仍是旧值"。
 *   手动刷新（下拉 / 小悬窗刷新）走 [invalidate]。
 * - LRU 上限 [maxEntries] = 256：双栏一屏 26 行 + 来回滚动，够覆盖一轮浏览。
 */
class DirectorySizeCache(
    private val limits: DirectorySizeLimits = DirectorySizeLimits(),
    parallelism: Int = DEFAULT_PARALLELISM,
    private val maxEntries: Int = DEFAULT_MAX_CACHE_ENTRIES,
    /**
     * 统计在哪个调度器上跑。
     *
     * **必须是 IO，不能是 Main** —— 调用方是 `FileRow` 里的 `produceState`，它继承的是
     * **组合上下文**（= `AndroidUiDispatcher.Main`）。原生通道的遍历是阻塞式文件系统调用；
     * 若不切线程，几万次 `stat` 会**在主线程上**跑 —— 教科书式 ANR。
     *
     * 用 `Dispatchers.IO` 而不是 `Dispatchers.Default`：这是一整片阻塞式文件系统调用
     * （不是 CPU 计算），IO 池的 64 线程上限才是它该待的地方。
     */
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {

    private val semaphore = Semaphore(parallelism.coerceAtLeast(1))

    /**
     * 保护缓存表（**不是**保护遍历）。遍历在 `withPermit` 里跑，只在读 / 写表时
     * 短暂持锁 —— 于是"一次几百毫秒的遍历"不会把另一栏的缓存查询挡住。
     */
    private val lock = Mutex()

    private val values = LinkedHashMap<String, String>(maxEntries.coerceAtLeast(1), 0.75f, true)

    /** 当前口径对应的仓库（见类文档「缓存必须跟着口径走」）。 */
    @Volatile
    private var boundRepository: FileRepository? = null

    /**
     * 当前口径的**签名**（1.7.2 修订）。
     *
     * ## 为什么不能只比仓库身份（这是一个实测到的 bug）
     *
     * 原先 [bind] 的判据是 `boundRepository === repository`（**身份**）。而
     * `BrowserScreen` 的 `remember(context, method, shizukuEpoch)` 在某些流程里
     * 会给出**新的**仓库对象 —— 实测：**进设置页再返回**时
     * `RemoteRouterRepository@e81b4c → @ccf383b`，身份变了、口径没变。
     *
     * 于是 `bind` 每次都 `values.clear()`，下一次组合里 13 个可见文件夹**全部重算**：
     *
     * ```
     * 浏览器静止 2.5s      → 统计 0 行（已缓存）
     * 进设置页 → 返回       → 统计 13 行（全部重算）   ← 用户能感觉到的"返回后又卡一下"
     * ```
     *
     * 内容明明被 `BrowserContentRetention` 接管了（`[BrowserLoad] 接管保留内容，未发 list`），
     * 大小却从头算一遍 —— **两次"口径没变"的判断用了两套不同判据**。
     *
     * ## 现在：签名相同就不清
     *
     * [FileRepository.contentSignature] 本来就是为了表达"**这份内容属于哪个口径**"
     * 而存在的（1.7.1 用户第 ⑤ 条，`BrowserContentRetention` 用的就是它）。
     * 缓存这里改用它，两处判据终于同源：**"同一份口径"只有一种定义**。
     */
    @Volatile
    private var boundSignature: String? = null

    /** 当前绑定的仓库；没绑定过时为 `null`（此时 [sizeText] 直接返回 `null`）。 */
    val repository: FileRepository? get() = boundRepository

    /**
     * 绑定当前生效的仓库（启动 / 换通道 / 拨「仅使用 Root」时调用）。
     *
     * **口径签名变了才清空缓存**（1.7.2：从"身份"改成"签名"，见 [boundSignature]）。
     *
     * 注意 `boundRepository` **仍然每次更新**：`sizeText` 要通过它去调 `statTree`。
     * 变的只是"要不要清缓存"的判据。
     */
    fun bind(repository: FileRepository) {
        val signature = repository.contentSignature()
        boundRepository = repository
        if (boundSignature == signature) return
        boundSignature = signature
        // 纯内存操作，用 tryLock 避免在组合线程上等锁；拿不到锁就跳过这次清空
        // （缓存条目本身会在下次 `sizeText` 时按新口径重新算，最多多显示一帧旧值）。
        if (lock.tryLock()) {
            try {
                values.clear()
            } finally {
                lock.unlock()
            }
        }
    }

    /**
     * 取 [path] 的总大小文本（命中缓存则不经过闸门、不碰磁盘）。
     *
     * @return **`null` = 这次没有结果**（读不到 / 通道失败 / 被取消）。
     *   界面此时**什么都不显示**（副标题只剩日期）—— 1.7.1 第 ⑦ 条。
     */
    suspend fun sizeText(path: String): String? {
        val repository = boundRepository ?: return null
        lock.withLock { values[path] }?.let { return it }
        return try {
            semaphore.withPermit {
                // 等闸门期间别人可能已经算完：再查一次，命中就直接返回（不重复遍历）。
                lock.withLock { values[path] }?.let { return@withPermit it }
                // 真正干活的部分**切到 IO**（见 [ioDispatcher] 的说明），并且
                // **经仓库**（= 与列目录同一条授权链，见类文档）。
                val text = withContext(ioDispatcher) {
                    repository.statTree(FileLocation.LocalPath.of(path), limits).valueOrNull?.sizeText()
                }
                // 没有结果 ⇒ **不写缓存**：下次滚回来要再试一次
                // （用户可能刚好在这期间授权 / 换通道）。
                if (text == null) return@withPermit null
                lock.withLock {
                    values[path] = text
                    while (values.size > maxEntries) {
                        val eldest = values.entries.iterator()
                        if (!eldest.hasNext()) break
                        eldest.next()
                        eldest.remove()
                    }
                }
                text
            }
        } catch (cancel: kotlinx.coroutines.CancellationException) {
            // 行滚走了 / 换目录了：**不要**把半截结果写进缓存。
            throw cancel
        } catch (_: Throwable) {
            null
        }
    }

    /** 已经缓存的值；没有则 `null`。挂起版（只在组合之外用）。 */
    suspend fun cachedSizeText(path: String): String? = lock.withLock { values[path] }

    /** 丢弃全部缓存（手动刷新时调用）。 */
    suspend fun invalidate() {
        lock.withLock { values.clear() }
    }

    /** 丢弃单个路径（新建 / 删除目录后调用）。 */
    suspend fun invalidate(path: String) {
        lock.withLock { values.remove(path) }
    }

    /** 当前缓存条目数（单测用）。 */
    suspend fun cachedCount(): Int = lock.withLock { values.size }

    /**
     * 非挂起的"只看一眼"：给 `remember { … }` 的初值用。
     *
     * 拿不到锁时返回 `null`（= 当作未命中，走异步路径）—— **绝不阻塞**组合线程。
     */
    fun peek(path: String): String? {
        if (!lock.tryLock()) return null
        return try {
            values[path]
        } finally {
            lock.unlock()
        }
    }

    companion object {
        /**
         * 同时进行的遍历数上限。
         *
         * ## 1.7.2：**2 → 1**
         *
         * 用户第 ③ 条同时要求「**异步执行不要吃性能**」与「无论多少都要统计」——
         * 而"取消上限"把每次统计的**时长**放大了两个数量级（6 万项 → 可能是 100 万项）。
         *
         * 1.7.1 的 2 是在"每次最多 2.5 秒"前提下定的：同时最多 2 棵树，加起来
         * 5 秒的 IO 峰会过去。现在一次统计可能跑几十秒，两棵**并发**的长遍历
         * 会和列表滚动抢同一条 IO 队列 —— 那正是 1.1.0 花大力气修掉的掉帧。
         *
         * 降到 1 的代价是"一屏 13 个文件夹要排队算"，但：
         * - 用户看到的是**逐个**补齐（先看先得），不是同时跳出一堆半截数字；
         * - 行滚出屏幕即取消（`produceState`），所以队列**不会**因为用户快速滚动
         *   而无限增长 —— 排在前面的往往是已经滚走、马上会被取消的那些。
         *
         * 实测对比见 `docs/T2-SIZE-NOROOT.md` §1.4（滚动掉帧 vs 并发数）。
         */
        const val DEFAULT_PARALLELISM = 1

        /** LRU 上限；见类文档。 */
        const val DEFAULT_MAX_CACHE_ENTRIES = 256

        /**
         * **进程级**共享实例：两栏共用一份缓存与**同一个闸门**。
         *
         * 两栏各建一份的话，同一个目录在左右两栏会各扫一遍，两份各自的
         * `Semaphore(2)` 加起来最多 4 棵树并发 —— 闸门就失效了。
         *
         * 它**没有任何与 Activity 相关的状态**（键是绝对路径，值是格式化文本）；
         * 口径由 [bind] 由上层显式声明。单测要独立实例时直接 `DirectorySizeCache(...)`。
         */
        val shared: DirectorySizeCache by lazy { DirectorySizeCache() }
    }
}
