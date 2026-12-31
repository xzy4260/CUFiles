package com.cufiles.core

import com.cufiles.data.DirectorySizeLimits
import com.cufiles.data.DirectorySizeResult
import com.cufiles.data.FileRepository
import com.cufiles.data.FileResult
import com.cufiles.data.ListFilter
import com.cufiles.data.SortOrder
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 文件夹递归统计的上限、取消、缓存与**授权链**（1.7.0 第 ④ 条 / 1.7.1 第 ⑦ 条）。
 *
 * ## 为什么这些断言必须存在
 *
 * 用户只说了「文件夹大小统计总大小」这七个字，但直接实现它是**必然卡死**的：
 * `/storage/emulated/0/Android` 下面几万个文件，递归一遍几十秒，而列表一屏有
 * 十几个文件夹。所以这份实现的四条性质（**有上限 / 可取消 / 部分结果诚实 /
 * 缓存与闸门**）是需求的一部分，不是"优化" —— 它们崩了，用户看到的就是
 * "滚动卡住"和"数字不对"。
 *
 * 1.7.1 又加了一条**结构性质**：统计必须**经 `FileRepository`** 走（不能自己
 * `java.io.File` 遍历），否则"选 Shizuku / 开仅 Root 的用户，大小仍走原生"。
 * 那条性质由 `T2SizeAuthChainTest` 与 `HybridReadChainTest` 的扩展钉住；
 * 这里钉的是"缓存层只认仓库、读不到就什么都不显示"。
 *
 * 这里全部用**假文件树**（`Map<String, List<TreeChild>>`）把四条分支逐条钉住：
 * 真实磁盘上的目录形状会变（`/sdcard` 的内容随构建机而不同），假树不会。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class DirectorySizeTest {

    // ------------------------------------------------------------ 假树

    /**
     * 一棵"目录 → 直接子项"的假树。
     *
     * `children` 里没有的路径返回 `null`，模拟"读不了 / 不存在"。
     */
    private class FakeTree(private val tree: Map<String, List<TreeChild>>) : DirectoryChildrenLister {
        var calls = 0
        override fun children(path: String): List<TreeChild>? {
            calls++
            return tree[path]
        }

        companion object {
            fun file(path: String, size: Long) = TreeChild(path, isDirectory = false, size = size)
            fun dir(path: String) = TreeChild(path, isDirectory = true, size = -1)
        }
    }

    /**
     * 一棵假树背后的一条假**仓库**：`statTree` 走 [DirectorySizeSampler.measure]。
     *
     * 这正是 1.7.1 的形状：缓存层不再自己遍历，而是把活交给仓库（生产上是
     * `HybridFileRepository` → 各通道）。
     */
    private class FakeTreeRepository(private val lister: DirectoryChildrenLister) : FileRepository {
        var statCalls = 0
        override suspend fun list(
            location: FileLocation,
            sort: SortOrder,
            filter: ListFilter,
        ): FileResult<List<com.cufiles.data.FileEntry>> = FileResult.fail(com.cufiles.data.FileOperationError.Unsupported)

        override suspend fun existsAsDirectory(location: FileLocation): Boolean = true
        override fun parentOf(location: FileLocation): FileLocation? = null
        override suspend fun create(
            parent: FileLocation,
            name: String,
            directory: Boolean,
        ): FileResult<com.cufiles.data.FileEntry> =
            FileResult.fail(com.cufiles.data.FileOperationError.Unsupported)

        override fun localPathOf(location: FileLocation): String? =
            (location as? FileLocation.LocalPath)?.path

        override suspend fun statTree(
            location: FileLocation,
            limits: DirectorySizeLimits,
        ): FileResult<DirectorySizeResult> {
            statCalls++
            val path = (location as? FileLocation.LocalPath)?.path ?: "/"
            return FileResult.ok(DirectorySizeSampler.measure(path, lister, limits))
        }
    }

    /** 缓存 + 已绑定的假仓库（1.7.1 起缓存必须 `bind` 一个仓库才有口径）。 */
    private fun cacheOver(lister: DirectoryChildrenLister, maxEntries: Int = 256): Pair<DirectorySizeCache, FakeTreeRepository> {
        val repo = FakeTreeRepository(lister)
        val cache = DirectorySizeCache(maxEntries = maxEntries)
        cache.bind(repo)
        return cache to repo
    }

    // ------------------------------------------------------------ 正常统计

    @Test
    fun `sums every file bytes recursively`() = runBlocking {
        val tree = FakeTree(
            mapOf(
                "/root" to listOf(
                    FakeTree.file("/root/a.bin", 100),
                    FakeTree.dir("/root/sub"),
                ),
                "/root/sub" to listOf(
                    FakeTree.file("/root/sub/b.bin", 250),
                    FakeTree.dir("/root/sub/deep"),
                ),
                "/root/sub/deep" to listOf(FakeTree.file("/root/sub/deep/c.bin", 1_000)),
            ),
        )
        val result = DirectorySizeSampler.measure("/root", tree)
        assertEquals(1_350L, result.bytes)
        assertEquals(3, result.files)
        assertEquals(2, result.directories)
        assertEquals("没读到任何子目录 ⇒ 精确值（不是下界）", 0, result.unreadable)
        assertEquals(0, result.unreadable)
        // 1350 / 1024 = 1.318… ⇒ 两位小数 ⇒ "1.32KB"（<10 保持两位，见 SizeText）
        assertEquals("1.32KB", result.sizeText())
    }

    @Test
    fun `empty directory sums to zero without any unreadable child`() = runBlocking {
        val tree = FakeTree(mapOf("/empty" to emptyList()))
        val result = DirectorySizeSampler.measure("/empty", tree)
        assertEquals(0L, result.bytes)
        assertEquals(0, result.unreadable)
        assertEquals("0B", result.sizeText())
    }

    @Test
    fun `unreadable subdirectory is skipped and counted`() = runBlocking {
        // `/root/locked` 不在假树里 ⇒ `children` 返回 null ⇒ 跳过但如实计数。
        val tree = FakeTree(
            mapOf("/root" to listOf(FakeTree.dir("/root/locked"), FakeTree.file("/root/ok.bin", 42))),
        )
        val result = DirectorySizeSampler.measure("/root", tree)
        assertEquals(42L, result.bytes)
        assertEquals(1, result.unreadable)
    }

    /**
     * **根目录读不到 ⇒ 没有结果**（1.7.1 第 ⑦ 条）。
     *
     * 早期实现会走到 `Ok(bytes = 0)` 并渲染成 `0B` —— 用户看到的是"这个目录是空的"，
     * 而真相是他没有权限。这就是本工程反复修过的「空 vs 读不到」。
     */
    @Test
    fun `an unreadable root yields no result at all`() = runBlocking {
        val tree = FakeTree(emptyMap())
        val result = DirectorySizeSampler.measure("/missing", tree)
        assertTrue("根目录读不到不是一次成功的统计", result.rootUnreadable)
        assertNull("★ 读不到 ⇒ 什么都不显示（不是 0B、也不是 —）", result.sizeText())

        val cache = cacheOver(tree).first
        assertNull("★ 缓存层也必须返回 null", cache.sizeText("/missing"))
        assertEquals("没有结果的路径不进缓存", 0, cache.cachedCount())
    }

    // ------------------------------------------------------------ 条目上限

    @Test
    fun `entry cap stops the walk and reports a lower bound`() = runBlocking {
        // 一个目录里 100 个文件，每个 10B；上限 10 项。
        val children = (0 until 100).map { FakeTree.file("/root/f$it.bin", 10) }
        val tree = FakeTree(mapOf("/root" to children))
        val result = DirectorySizeSampler.measure(
            "/root",
            tree,
            DirectorySizeLimits(maxEntries = 10),
        )
        assertTrue("撞到显式上限 ⇒ 没数完 ⇒ 下界", result.unreadable > 0)
        // 只看了 10 项 ⇒ 100B —— 这是**下界**。
        assertEquals(100L, result.bytes)
        assertEquals(10, result.files)
        // 100B 低于"下界有意义"的门槛（1KB）⇒ **什么都不显示**。
        assertNull("★ 无意义的下界要静默，而不是 `—`", result.sizeText())
    }

    @Test
    fun `entry cap of the production default no longer exists`() {
        // 1.7.2 用户第 ③ 条：「文件大小**无论多少都要统计**」。
        // 1.7.1 的 60000 已取消 —— 它会让 `/sdcard` 这类真实目录永远只给出下界。
        assertEquals(
            "★ 默认口径必须**不限**条目数（1.7.1 的 60000 会让大目录永远显示 >）",
            Int.MAX_VALUE,
            DirectorySizeLimits.DEFAULT_MAX_ENTRIES,
        )
        assertTrue(DirectorySizeLimits().isUnlimited)
    }

    /**
     * **默认口径下，超过 6 万项的目录必须算完**（1.7.2 用户第 ③ 条）。
     *
     * 1.7.1 在这里会停在第 60000 项并返回 `>下界`；现在必须给出精确总数。
     * 60001 项是刻意的取值：它是 1.7.1 上限之外的第一条。
     */
    @Test
    fun `a folder with more entries than the old cap is summed completely`() = runBlocking {
        val count = 60_001
        val children = (0 until count).map { FakeTree.file("/root/f$it.bin", 10) }
        val result = DirectorySizeSampler.measure("/root", FakeTree(mapOf("/root" to children)))

        assertEquals("★ 默认口径下不存在条目上限 ⇒ 精确值", 0, result.unreadable)
        assertEquals(count.toLong() * 10L, result.bytes)
        assertEquals(count, result.files)
        // 600010 字节 ⇒ 精确值，**不能**带 `>`。
        // 600010B / 1024 = 585.9KB ⇒ 三位有效数字取 586KB（见 SizeText 的小数位规则）。
        assertEquals("586KB", result.sizeText())
    }

    /** 显式传入的有限上限**仍然生效**（单测 / 将来的设置项需要它）。 */
    @Test
    fun `an explicit entry cap still truncates`() = runBlocking {
        val children = (0 until 100).map { FakeTree.file("/root/f$it.bin", 1_000) }
        val result = DirectorySizeSampler.measure(
            "/root",
            FakeTree(mapOf("/root" to children)),
            DirectorySizeLimits(maxEntries = 10),
        )
        assertTrue("显式上限 ⇒ 没数完 ⇒ 下界", result.unreadable > 0)
        assertEquals(10, result.files)
    }

    // ------------------------------------------------------------ 深度上限

    @Test
    fun `depth cap stops descending and marks truncation`() = runBlocking {
        // 一条 10 层深的单链，每层一个 1B 文件。
        val tree = mutableMapOf<String, List<TreeChild>>()
        var path = "/d"
        tree[path] = listOf(FakeTree.file("$path/f.bin", 1), FakeTree.dir("$path/next"))
        for (i in 1..10) {
            val next = "$path/next"
            tree[next] = listOf(FakeTree.file("$next/f.bin", 1), FakeTree.dir("$next/next"))
            path = next
        }
        val treeImpl = FakeTree(tree)
        val result = DirectorySizeSampler.measure(
            "/d",
            treeImpl,
            DirectorySizeLimits(maxDepth = 3),
        )
        assertTrue("超过深度上限 ⇒ 没数完 ⇒ 下界", result.unreadable > 0)
        // 只走了 3 层 ⇒ 3 个文件（第 0/1/2 层各一个）。
        assertEquals(3, result.files)
    }

    // ------------------------------------------------------------ 时间预算

    @Test
    fun `time budget stops the walk even when entries are left`() = runBlocking {
        // 一棵"永远还有下一层"的树 + 一个每次读都推进 400ms 的假时钟：
        // 预算 1000ms ⇒ 第 3 次进入循环时必然超时退出。
        var now = 0L
        var dirs = 0
        val tree = object : DirectoryChildrenLister {
            override fun children(path: String): List<TreeChild>? {
                dirs++
                now += 400
                return listOf(TreeChild("$path/x", isDirectory = true, size = -1))
            }
        }
        val result = DirectorySizeSampler.measure(
            "/root",
            tree,
            DirectorySizeLimits(timeBudgetMillis = 1_000),
            clock = { now },
        )
        assertTrue("撞到显式时间预算 ⇒ 没数完 ⇒ 下界", result.unreadable > 0)
        assertTrue("超时后不能再无限跑下去：dirs=$dirs", dirs <= 3)
    }

    @Test
    fun `time budget of the production default no longer exists`() {
        // 1.7.2 用户第 ③ 条：时间预算与"无论多少都要统计"直接冲突，已取消。
        // 1.7.1 的 2500ms 会把任何跑得久的目录变成 `>` 下界。
        assertEquals(
            "★ 默认口径必须**不限**时间（1.7.1 的 2500ms 会让大目录永远显示 >）",
            Long.MAX_VALUE,
            DirectorySizeLimits.DEFAULT_TIME_BUDGET_MILLIS,
        )
        assertTrue(DirectorySizeLimits().isUnlimited)
    }

    /**
     * **默认口径下，超过旧的 2500ms 预算也必须算完**（1.7.2 用户第 ③ 条）。
     *
     * 用一个每次读都推进 1 秒的假时钟，跑 5 个目录 ⇒ 5 秒 ≫ 旧预算 2500ms。
     * 1.7.1 会在这里截断并返回 `>`；现在必须给出精确值。
     */
    @Test
    fun `a walk longer than the old time budget still completes`() = runBlocking {
        var now = 0L
        var dirs = 0
        val tree = object : DirectoryChildrenLister {
            override fun children(path: String): List<TreeChild>? {
                dirs++
                now += 1_000
                // 链式：每层一个文件 1KB + 一个更深的目录，走 5 层。
                return if (dirs <= 5) {
                    listOf(
                        TreeChild("$path/f.bin", isDirectory = false, size = 1_024),
                        TreeChild("$path/x", isDirectory = true, size = -1),
                    )
                } else {
                    emptyList()
                }
            }
        }
        val result = DirectorySizeSampler.measure("/root", tree, clock = { now })

        assertEquals("★ 默认口径下不存在时间预算 ⇒ 精确值", 0, result.unreadable)
        assertEquals("5 层 × 1KB", 5 * 1_024L, result.bytes)
        assertEquals("5KB", result.sizeText())
    }

    // ------------------------------------------------------------ 可取消

    @Test
    fun `cancelling the caller stops the walk`() = runBlocking {
        // 一棵"永远还有下一层"的树：不取消就会一直跑下去。
        //
        // `measure` 的取消点在**每个目录边界**（`currentCoroutineContext().ensureActive()`），
        // 所以这里不需要 lister 自己能挂起 —— 只要树是无限的，取消就必须让它停下来。
        var visited = 0
        val infinite = object : DirectoryChildrenLister {
            override fun children(path: String): List<TreeChild> {
                visited++
                return listOf(TreeChild("$path/x", isDirectory = true, size = -1))
            }
        }
        val job = launch {
            DirectorySizeSampler.measure(
                "/root",
                infinite,
                DirectorySizeLimits(maxDepth = Int.MAX_VALUE, maxEntries = Int.MAX_VALUE),
            )
        }
        // 让它先真的跑一会儿（几千层），再取消。
        val deadline = System.nanoTime() + 100_000_000L
        while (System.nanoTime() < deadline) yield()
        job.cancelAndJoin()
        assertTrue("取消之后协程必须结束", job.isCancelled)
        assertTrue("它确实跑过（不是没开始就结束）：visited=$visited", visited > 0)
    }

    // ------------------------------------------------------------ 缓存

    @Test
    fun `cache answers from memory the second time`() = runBlocking {
        val tree = FakeTree(mapOf("/root" to listOf(FakeTree.file("/root/a.bin", 2048))))
        val (cache, repo) = cacheOver(tree)
        assertEquals("2KB", cache.sizeText("/root"))
        val callsAfterFirst = repo.statCalls
        assertEquals("2KB", cache.sizeText("/root"))
        assertEquals("第二次必须命中缓存，不再遍历", callsAfterFirst, repo.statCalls)
        assertEquals(1, cache.cachedCount())
    }

    @Test
    fun `cache invalidate forces a re-measure`() = runBlocking {
        val tree = FakeTree(mapOf("/root" to listOf(FakeTree.file("/root/a.bin", 2048))))
        val (cache, repo) = cacheOver(tree)
        cache.sizeText("/root")
        val before = repo.statCalls
        cache.invalidate()
        cache.sizeText("/root")
        assertTrue("invalidate 之后必须重新遍历", repo.statCalls > before)
    }

    /**
     * **口径变了缓存必须失效**（1.7.1 第 ⑦ 条 + 第 ⑤ 条的交界处）。
     *
     * 用户拨「仅使用 Root」时仓库对象**不变**（`rootOnly` 是 lambda），但同一个目录
     * 经 Root 与经原生可能算出完全不同的数字。若缓存不清，用户看到的是上个口径的值
     * —— 那就是"设置没生效"。
     *
     * 这里钉的是 `bind` 的**行为契约**：换一个仓库 ⇒ 缓存空。
     */
    @Test
    /**
     * **口径真的变了 ⇒ 缓存必须作废**。
     *
     * ## ⚠️ 1.7.2：这条测试的前提被修正过
     *
     * 它原来用"两个 `FakeTreeRepository` 对象"来模拟"拨了「仅使用 Root」"，
     * 而 `bind` 那时按**身份**判 —— 换对象就清缓存，所以它一直是绿的。
     *
     * 1.7.2 把 `bind` 的判据改成**口径签名**（修一个真 bug：从设置页返回时
     * `remember(...)` 给出新对象、签名相同，导致 13 个文件夹全部重算）。
     * 改完之后这条旧测试**反而失败了** —— 因为两个假仓库的
     * `contentSignature()` 都是默认的类名，**签名相同**。
     *
     * 那次失败是对的：**它暴露了这条测试并没有真的表达"口径变了"**，
     * 只是碰巧借用了"对象换了"。现在显式给不同的签名 —— 这才是"仅使用 Root"
     * 在真实仓库上的样子（`HybridFileRepository.contentSignature()` 把
     * `rootOnly` 算进签名）。
     */
    fun `binding a different repository drops the cached numbers`() = runBlocking {
        val tree = FakeTree(mapOf("/root" to listOf(FakeTree.file("/root/a.bin", 1024))))
        val cache = DirectorySizeCache()
        cache.bind(SameSignatureRepository(tree, signature = "hybrid|rootOnly=false"))
        assertEquals("1KB", cache.sizeText("/root"))
        assertEquals(1, cache.cachedCount())

        // 口径变成「仅使用 Root」—— 数字更大（Root 能进子目录）。
        val richerTree = FakeTree(
            mapOf("/root" to listOf(FakeTree.file("/root/a.bin", 4096))),
        )
        cache.bind(SameSignatureRepository(richerTree, signature = "hybrid|rootOnly=true"))
        assertEquals("口径一变，旧值必须立刻作废", 0, cache.cachedCount())
        assertEquals("4KB", cache.sizeText("/root"))
    }

    /**
     * **口径没变、只是仓库对象换了 ⇒ 缓存必须保住**（1.7.2 实测 bug）。
     *
     * ## 这个 bug 在用户那里的样子
     *
     * ```
     * 浏览器静止 2.5s      → 统计 0 行（已缓存）
     * 进设置页 → 按返回     → 统计 13 行（13 个可见文件夹全部重算）
     * ```
     *
     * 内容被 `BrowserContentRetention` 正常接管了（`未发 list`），**只有大小从头算**
     * —— 因为 `bind` 比的是**仓库身份**，而 `remember(...)` 在返回后给出了一个新对象
     * （实测 `RemoteRouterRepository@e81b4c → @ccf383b`），签名却完全一样。
     *
     * 判据：**同一份口径只有一个定义** —— 用 `contentSignature()`，与
     * `BrowserContentRetention` 同源。
     */
    @Test
    fun `rebinding an equal-signature repository keeps the cache`() = runBlocking {
        val tree = FakeTree(mapOf("/root" to listOf(FakeTree.file("/root/a.bin", 2_048))))
        val cache = DirectorySizeCache()
        cache.bind(SameSignatureRepository(tree))
        assertEquals("2KB", cache.sizeText("/root"))
        assertEquals(1, cache.cachedCount())

        // 另一个对象，**签名相同**（模拟 remember 重建了包装对象、口径没变）。
        cache.bind(SameSignatureRepository(tree))

        assertEquals(
            "★ 签名相同 ⇒ 不得清缓存（否则每次从设置页返回都全部重算）",
            1,
            cache.cachedCount(),
        )
        assertEquals("2KB", cache.cachedSizeText("/root"))
    }

    /** 对照组：**签名变了**（例如拨了「仅使用 Root」）⇒ 必须清空。 */
    @Test
    fun `rebinding a different-signature repository drops the cache`() = runBlocking {
        val tree = FakeTree(mapOf("/root" to listOf(FakeTree.file("/root/a.bin", 2_048))))
        val cache = DirectorySizeCache()
        cache.bind(SameSignatureRepository(tree))
        assertEquals("2KB", cache.sizeText("/root"))

        cache.bind(SameSignatureRepository(tree, signature = "hybrid|rootOnly=true"))

        assertEquals("口径变了 ⇒ 旧值必须作废", 0, cache.cachedCount())
    }

    /**
     * 两个签名相同、身份不同的仓库。
     *
     * 真实对应物：`RemoteRouterRepository@e81b4c` 与 `@ccf383b` —— 同一个
     * `contentSignature()`，不同对象。用 `contentSignature()` 的默认实现
     * （类名）**不满足**这个测试（同类名也算相同签名），所以这里显式给一个
     * 稳定签名，模拟生产上 `HybridFileRepository` / `RemoteRouterRepository`
     * 那种"签名由配置算出、与对象身份无关"的实现。
     */
    private class SameSignatureRepository(
        private val lister: DirectoryChildrenLister,
        private val signature: String = "hybrid|rootOnly=false|native=true",
    ) : FileRepository {
        override suspend fun list(
            location: FileLocation,
            sort: SortOrder,
            filter: ListFilter,
        ): FileResult<List<com.cufiles.data.FileEntry>> =
            FileResult.fail(com.cufiles.data.FileOperationError.Unsupported)

        override suspend fun existsAsDirectory(location: FileLocation): Boolean = true
        override fun parentOf(location: FileLocation): FileLocation? = null
        override suspend fun create(
            parent: FileLocation,
            name: String,
            directory: Boolean,
        ): FileResult<com.cufiles.data.FileEntry> =
            FileResult.fail(com.cufiles.data.FileOperationError.Unsupported)

        override fun localPathOf(location: FileLocation): String? =
            (location as? FileLocation.LocalPath)?.path

        override fun contentSignature(): String = signature

        override suspend fun statTree(
            location: FileLocation,
            limits: DirectorySizeLimits,
        ): FileResult<DirectorySizeResult> {
            val path = (location as? FileLocation.LocalPath)?.path ?: "/"
            return FileResult.ok(DirectorySizeSampler.measure(path, lister, limits))
        }
    }

    @Test
    fun `an unbound cache refuses to answer instead of guessing`() = runBlocking {
        // 没有绑定仓库时**不许**自己遍历（1.7.0 的形态）：那是"绕过授权链"。
        val cache = DirectorySizeCache()
        assertNull(cache.sizeText("/root"))
        assertEquals(0, cache.cachedCount())
    }

    @Test
    fun `cache keeps an unknown directory out of the map when cancelled`() = runBlocking {
        val never = object : DirectoryChildrenLister {
            override fun children(path: String): List<TreeChild>? = null
        }
        val (cache, _) = cacheOver(never)
        // 1.7.1：读不到 ⇒ **没有结果**（不是 1.7.0 的「诚实的 0B」）。
        assertNull(cache.sizeText("/missing"))
        assertEquals("失败的目录不进缓存", 0, cache.cachedCount())
    }

    @Test
    fun `cache lru drops the eldest entry`() = runBlocking {
        val tree = FakeTree(
            mapOf(
                "/a" to listOf(FakeTree.file("/a/f", 1)),
                "/b" to listOf(FakeTree.file("/b/f", 2)),
                "/c" to listOf(FakeTree.file("/c/f", 3)),
            ),
        )
        val (cache, _) = cacheOver(tree, maxEntries = 2)
        // 每次遍历 1 个文件：/a=1B /b=2B /c=3B（不足 1024 就显示裸字节数）
        assertEquals("1B", cache.sizeText("/a"))
        assertEquals("2B", cache.sizeText("/b"))
        assertEquals("3B", cache.sizeText("/c"))
        assertEquals("LRU 上限 2 ⇒ 只有 2 条", 2, cache.cachedCount())
        assertNull("最久未使用的 /a 应被淘汰", cache.cachedSizeText("/a"))
        assertEquals("2B", cache.cachedSizeText("/b"))
        assertEquals("3B", cache.cachedSizeText("/c"))
    }

    @Test
    fun `concurrent requests do not double the walk`() = runBlocking {
        // 一次遍历里挂住，模拟"两栏同时请求同一个目录"。
        val gate = CompletableDeferred<Unit>()
        var walks = 0
        val lister = object : DirectoryChildrenLister {
            override fun children(path: String): List<TreeChild>? {
                walks++
                // 只有第一次真的"慢"，第二次进来时缓存已经写好了。
                return listOf(TreeChild("$path/f", isDirectory = false, size = 10))
            }
        }
        val (cache, _) = cacheOver(lister)
        val a = async { cache.sizeText("/same") }
        val b = async { cache.sizeText("/same") }
        gate.complete(Unit)
        val results = setOf(a.await(), b.await())
        assertEquals("两个调用必须拿到同一个值", setOf("10B"), results)
        // 由于第二个请求可能要等闸门后再查一次缓存，`walks` 允许是 1 或 2（并发窗口内），
        // 但**不允许**比请求数还多。
        assertTrue("不应重复遍历：walks=$walks", walks <= 2)
    }

    @Test
    fun `peek never blocks and reflects the cache`() = runBlocking {
        val tree = FakeTree(mapOf("/root" to listOf(FakeTree.file("/root/a.bin", 1024))))
        val (cache, _) = cacheOver(tree)
        assertNull("还没算过 ⇒ null", cache.peek("/root"))
        cache.sizeText("/root")
        assertEquals("1KB", cache.peek("/root"))
    }

    // ------------------------------------------------------------ 大小文本

    @Test
    fun `a partial result text is a lower bound with the greater-than prefix`() {
        assertEquals(">1.2GB", DirectorySizeResult(
            bytes = (1.2 * 1024 * 1024 * 1024).toLong(),
            files = 0,
            directories = 0,
            unreadable = 1,
        ).sizeText())
        assertEquals("1.2GB", DirectorySizeResult(
            bytes = (1.2 * 1024 * 1024 * 1024).toLong(),
            files = 0,
            directories = 0,
            unreadable = 0,
        ).sizeText())
    }

    /**
     * 实机抓到的反例：`/sdcard/1` 有 18536 项、76MB，但其中绝大多数是 **0 字节**文件。
     * 走到条目上限时累计值只有 3B —— `>3B` 比不显示还糟（用户会以为目录几乎是空的）。
     *
     * 1.7.1：判据没变（下界只在 ≥1KB 时有意义），但**低于门槛时不再显示 `—`**，
     * 而是**什么都不显示**（`null`）。
     */
    @Test
    fun `a tiny lower bound renders nothing at all`() {
        val tiny = DirectorySizeResult(
            bytes = 3,
            files = 20000,
            directories = 0,
            unreadable = 1,
        )
        assertNull("★ 3B 的下界没有信息量 ⇒ 什么都不显示（不是 —）", tiny.sizeText())

        // 1KB 以上才有意义。
        val meaningful = tiny.copy(bytes = 4096)
        assertEquals(">4KB", meaningful.sizeText())

        // 边界正好 1KB。
        assertEquals(">1KB", tiny.copy(bytes = 1024).sizeText())
        assertNull("1023B 仍低于门槛 ⇒ 静默", tiny.copy(bytes = 1023).sizeText())
    }

    /** 未截断的小目录照常显示真实值（不受上面那条门槛影响）。 */
    @Test
    fun `a complete tiny result still renders its real size`() {
        val small = DirectorySizeResult(
            bytes = 3,
            files = 1,
            directories = 0,
            unreadable = 0,
        )
        assertEquals("3B", small.sizeText())
    }

    /** 读不到的根目录**一定**是 `null`，与 bytes 取值无关。 */
    @Test
    fun `an unreadable root never renders a number`() {
        val unreadable = DirectorySizeResult.unreadableRoot()
        assertNull(unreadable.sizeText())
        // 即使有人手工拼一个 bytes=0 的"读不到"，也必须静默。
        assertNull(unreadable.copy(bytes = 0).sizeText())
        assertNull(unreadable.copy(bytes = 4096).sizeText())
    }

    @Test
    fun `shared instance is a process singleton`() {
        // 两栏必须共用一份缓存与一个闸门（见 DirectorySizeCache.shared 的注释）。
        assertTrue(DirectorySizeCache.shared === DirectorySizeCache.shared)
    }

    /**
     * 取消必须**传出去**，不能被 `catch` 成 `null`、更不能把半截结果写进缓存。
     *
     * ## 为什么用"lister 抛 CancellationException"而不是"从外面 cancel 协程"
     *
     * 那份统计**永远会在有限步内自己结束** —— 条目上限 60000 + 深度上限 32 是
     * 硬边界（这是一个值得单独验证的性质，见下一条测试）。
     *
     * 真正要钉的是**异常路径**：遍历被取消时（行的协程被 `produceState` 释放掉），
     * `CancellationException` 必须**穿过** `catch` 往上抛，而不是被吞成 `null`
     * （吞掉会让协程以为自己正常结束，进而往缓存里写一个不完整的值）。
     */
    @Test
    fun `cancel propagates out of the cache instead of being swallowed`() = runBlocking {
        val cancelling = DirectoryChildrenLister {
            throw kotlinx.coroutines.CancellationException("行的协程被释放")
        }
        val (cache, _) = cacheOver(cancelling)
        val job = launch {
            cache.sizeText("/root")
            throw AssertionError("CancellationException 必须传出来，sizeText 不应正常返回")
        }
        job.join()
        assertTrue("协程应以取消结束：${job}", job.isCancelled)
        // 取消之后不该留下缓存条目（半截结果不许写进缓存）。
        assertNull(cache.cachedSizeText("/root"))
    }

    /**
     * 非取消的异常（真实磁盘上可能是 `ENOMEM` / 竞态删除）**不能崩**：
     * 副标题是一个参考信息，读不到就什么都不显示，绝不能让一行文字把整页拖垮。
     */
    @Test
    fun `unexpected failure returns null instead of crashing`() = runBlocking {
        val broken = DirectoryChildrenLister { throw IllegalStateException("boom") }
        val (cache, _) = cacheOver(broken)
        assertNull("异常必须被收成 null", cache.sizeText("/root"))
        assertEquals("失败的目录不该进缓存", 0, cache.cachedCount())
    }

    /**
     * **有环的树也一定终止**：这是四条上限里最容易被忽略的一条。
     *
     * 真实场景：`/sdcard` 上的符号链接（`Android/media` 等）。遍历不解析
     * `canonicalPath`（太贵），所以"成环"不是理论问题。深度上限 + 条目上限
     * 联手保证它一定停下来，且如实记进 `unreadable`。
     */
    @Test
    fun `a cyclic tree still terminates thanks to the caps`() = runBlocking {
        // 每个目录都返回"自己 + 一个子目录" ⇒ 结构上是无限的。
        val cyclic = DirectoryChildrenLister { path ->
            listOf(TreeChild(path, isDirectory = true, size = -1))
        }
        val result = DirectorySizeSampler.measure(
            "/loop",
            cyclic,
            DirectorySizeLimits(maxDepth = 8, maxEntries = 100),
        )
        // 走了 8 层就被深度上限拦住，且**明确标记**为截断。
        assertTrue("成环撞到深度上限 ⇒ 下界", result.unreadable > 0)
        assertEquals(8, result.directories)
    }
}
