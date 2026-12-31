package com.cufiles.data.remote

import com.cufiles.core.FileLocation
import com.cufiles.core.GrantMethod
import com.cufiles.data.FileEntry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * **`configId` 沿导航链传播的守门**（0.1.24 t7，队长指出的"断开花落永不触发"根因）。
 *
 * ## 这个文件守的到底是什么（一个**不报错**的静默失效）
 *
 * `FileLocation.RemotePath` 的第三个字段是 `configId: String? = null`（**带默认值**）。
 * 而 `BrowserState.belongsTo(location, configId)` 的判据是：
 *
 * ```kotlin
 * (location as? FileLocation.RemotePath)?.configId == configId
 * //                        null == "e7560ca0…"  ⇒  false
 * ```
 *
 * ⇒ 只要**任何一处**把第三个参数漏掉，那一跳之后的 `belongsTo` 就恒 `false`
 * ⇒ 「断开某条存储时把停在该存储上的栏切回本地」**永不触发**，
 * 而且**不崩溃、不报错、不打日志**。用户看到的是"断开后那一栏还停在一个
 * 读不出来的远端路径上"。
 *
 * ## 为什么必须守**每一跳**，而不是"最关键那一个"
 *
 * `configId` 沿导航链**逐跳传播**：漏任何一跳，那一跳之后全部丢失。
 *
 * | 跳 | 位置 | 漏了会怎样 |
 * |---|---|---|
 * | ① | `remoteRootLocation`（`data/remote/`，**我的**） | 点存储进去的**第一次**导航就没 id ⇒ 后面全无 |
 * | ② | `DualPaneNavigator` 逻辑父级 | 按"上一级"（逻辑路径那支）后丢 |
 * | ③ | `DualPaneNavigator` **子项路径**（点文件夹进子目录） | **进子目录立刻丢** —— 最常走的一条 |
 * | ④ | `DualPaneNavigator` 绝对路径重建 | 面包屑 / 路径栏跳转后丢 |
 * | ⑤ | `PathBreadcrumb` 逐级段 | 面包屑点任意一级后丢 |
 * | ⑥ | `PathBreadcrumb` 绝对路径重建 | 路径栏输入绝对路径后丢 |
 * | ⑦ | `FileEntry.toLocation()`（`data/`） | **点文件夹进子目录**最热的一条 |
 *
 * **⇒ 只补 ① 是"看起来修好了"**：点存储那一步有 id，用户一进子目录就没了。
 *
 * ## 两层断言（各有边界，如实写在注释里）
 *
 * - **行为级**（①、⑦）：直接调用、直接断言 —— 最可靠，但那两处是我的 / 我调得到的；
 * - **源码级**（②~⑥）：那几处在 `core/`（`navigation-engineer` 的文件），
 *   **我不能改**，但可以断言"源码里每一处 `FileLocation.RemotePath(` 都传了第三参"。
 *
 * **⚠️ 源码级守不住什么**：它只看"写了几个参数"，看不出"传的是不是对的**变量**"
 * （例如传了 `channel` 而不是 `configId`）。那需要行为级驱动内部跳转 ——
 * 属于 `navigation-engineer` 的测试范围。**本文件是"低成本覆盖每一跳"，不是完全替代。**
 */
class RemoteRootLocationConfigIdTest {

    private fun config(id: String = "e7560ca0-1b2c-4d5e-8f9a-0123456789ab", rootDir: String = "/") =
        FakeRemoteClient.testConfig(id = id, rootDir = rootDir)

    // ════════════════════════════════════════════════════════════════
    //  ① 行为级：`remoteRootLocation`（我的文件；断开花落的**起点**）
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `remoteRootLocation carries the config id`() {
        val cfg = config()
        val location = remoteRootLocation(cfg) as FileLocation.RemotePath
        assertEquals(
            "remoteRootLocation 必须带 configId，否则断开花落永不触发",
            cfg.id,
            location.configId,
        )
        // 反向确认这个判据**有区分度**（不是两个 null 相等那种假绿）
        assertTrue("另一条配置的 id 必须不相等", location.configId != "some-other-config")
    }

    @Test
    fun `remoteRootLocation carries the config id on an explicit path too`() {
        val cfg = config(rootDir = "/share")
        val location = remoteRootLocation(cfg, "/share/sub") as FileLocation.RemotePath
        assertEquals("显式路径也必须带 id", cfg.id, location.configId)
        assertEquals("/share/sub", location.path)
    }

    @Test
    fun `a normalised root still carries the id`() {
        val cfg = config(rootDir = "/share/")
        val location = remoteRootLocation(cfg) as FileLocation.RemotePath
        assertEquals(cfg.id, location.configId)
        assertEquals("/share", location.path)
    }

    @Test
    fun `parentOf propagates the incoming config id instead of overwriting it`() {
        // ⚠️ 与下一条成对：下一条只验"有值"，这一条验"**值来自入参**"。
        // 只用自己的 `config.id` 也能让下一条绿，但那在多路复用下会改写错的 id。
        val cfg = config(rootDir = "/share")
        val repo = RemoteFileRepository(config = cfg)
        val incoming = FileLocation.RemotePath(GrantMethod.NATIVE, "/share/sub", "another-config-id")
        val parent = repo.parentOf(incoming) as FileLocation.RemotePath
        assertEquals(
            "父级必须**沿用入参**的 configId（逐跳传播），而不是无条件用本仓库的",
            "another-config-id",
            parent.configId,
        )
    }

    @Test
    fun `parentOf falls back to its own config id when the incoming location has none`() {
        // 兜底：入参没带 id（老路径 / 上游漏传）时，本仓库服务的配置就是答案。
        // **不是**让它变 null —— 那等于把漏传又往后传一跳。
        val cfg = config(rootDir = "/share")
        val repo = RemoteFileRepository(config = cfg)
        val incoming = FileLocation.RemotePath(GrantMethod.NATIVE, "/share/sub", null)
        val parent = repo.parentOf(incoming) as FileLocation.RemotePath
        assertEquals("入参没有 id 时兜底用本仓库的", cfg.id, parent.configId)
    }

    @Test
    fun `parentOf keeps the config id`() {
        // 「上一级」之后不能丢（用户按上级 / 面包屑返回都走类似路径）。
        val cfg = config(rootDir = "/share")
        val repo = RemoteFileRepository(config = cfg)
        val child = remoteRootLocation(cfg, "/share/sub") as FileLocation.RemotePath
        val parent = repo.parentOf(child) as? FileLocation.RemotePath
        assertNotNull("子目录应当有父级", parent)
        assertEquals(
            "上一级之后 configId 不能丢",
            cfg.id,
            parent!!.configId,
        )
    }

    // ════════════════════════════════════════════════════════════════
    //  ⑦ 行为级：`FileEntry.toLocation()`（点文件夹进子目录，最热的一条）
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `entering a subdirectory via FileEntry keeps the config id`() {
        // 判据来源：`FileEntry.id` 是 `remote://<configId><path>`，
        // 可用 `RemoteConfig.configIdOf(id)` 取回 —— 这正是 t7 加那个函数的原因。
        val cfg = config()
        val entry = FileEntry(
            id = RemoteConfig.entryId(cfg.id, "/sub"),
            name = "sub",
            path = "/sub",
            isDirectory = true,
            size = -1L,
            lastModified = 0L,
            hidden = false,
            remote = true,
        )
        val location = entry.toLocation() as FileLocation.RemotePath
        assertEquals(
            "点文件夹进子目录（`FileEntry.toLocation`）必须带 configId；" +
                "否则用户一进子目录，断开花落就再也触发不了。" +
                "取法：`RemoteConfig.configIdOf(entry.id)`。",
            cfg.id,
            location.configId,
        )
    }

    @Test
    fun `the config id of a remote entry id is recoverable for every path shape`() {
        // ⑦ 的实现必然要用 `configIdOf` —— 先把"它取得到"这件事钉住（含 `/` 那条边界）。
        val cfg = config()
        for (path in listOf("/", "/sub", "/a/b", "/a//b", "/带中文/路径")) {
            val entryId = RemoteConfig.entryId(cfg.id, path)
            assertEquals(
                "entryId=$entryId 必须能取回 configId",
                cfg.id,
                RemoteConfig.configIdOf(entryId),
            )
        }
    }

    // ════════════════════════════════════════════════════════════════
    //  ②~⑥ 源码级：`core/` 里每一处 `FileLocation.RemotePath(` 都必须传第三参
    // ════════════════════════════════════════════════════════════════

    @Test
    fun `every RemotePath construction in core carries a third argument`() {
        val offenders = mutableListOf<String>()
        var scanned = 0
        for (rel in CORE_FILES_WITH_REMOTE_PATH) {
            val text = sourceFile(rel).readText()
            var cursor = 0
            while (true) {
                // 用**全名**匹配：短名 `RemotePath(` 会命中 KDoc 里的示意片段，
                // 以及 `data class RemotePath(` 的声明本身。
                val start = text.indexOf("FileLocation.RemotePath(", cursor)
                if (start < 0) break
                val open = start + "FileLocation.RemotePath(".length - 1
                val close = matchingParen(text, open)
                if (close < 0) break
                cursor = close + 1
                if (isCommentLine(text, start)) continue    // 注释里的示意不是构造点
                scanned++
                val args = splitTopLevelArgs(text.substring(open + 1, close))
                if (args.size < 3) {
                    val lineNo = text.substring(0, start).count { it == '\n' } + 1
                    offenders += "$rel:$lineNo  只有 ${args.size} 个实参：$args"
                }
            }
        }
        // 兜底：扫到 0 个就通过的守门比没有更糟。
        assertTrue("只扫到 $scanned 个构造点 —— 扫描失效了（应至少 4 个）", scanned >= 4)
        assertTrue(
            buildString {
                appendLine("`core/` 里这些 `RemotePath(` 构造**没有传 configId**：")
                offenders.forEach { appendLine("  $it") }
                appendLine()
                appendLine("⚠️ 漏传 ⇒ `BrowserState.belongsTo` 恒 false ⇒ 断开花落**永不触发**，")
                appendLine("   而且不报错、不崩溃 —— 用户只看到「断开后那一栏还停在读不出来的远端路径」。")
                appendLine("   configId 沿导航链**逐跳**传播：漏任何一跳，那一跳之后全部丢失。")
                appendLine()
                appendLine("   改法（一行）：在 `FileLocation.RemotePath(...)` 的末尾补上")
                appendLine("     `沿用入参的 configId`（例如 `current.configId` / `parent.configId` /")
                appendLine("     `location.configId`）—— **不要**用 `activeConfig` 之类的外部来源，")
                appendLine("     否则两条导航路会给出不同 id，表现为「有时能切回本地、有时不能」。")
            },
            offenders.isEmpty(),
        )
    }

    @Test
    fun `data FileEntry toLocation carries the config id in source`() {
        // ⑦ 的源码级版本（与上面的行为级成对）：即使行为级因为某种原因被绕过，
        // 源码形态也要对。它同时守住"别把 configId 又删回去"。
        val text = sourceFile("data/FileEntry.kt").readText()
        val start = text.indexOf("FileLocation.RemotePath(")
        assertTrue("`data/FileEntry.toLocation` 里必须有 RemotePath 构造", start >= 0)
        val open = start + "FileLocation.RemotePath(".length - 1
        val close = matchingParen(text, open)
        val args = splitTopLevelArgs(text.substring(open + 1, close))
        assertTrue(
            "`FileEntry.toLocation()` 的 RemotePath 只有 ${args.size} 个实参：" +
                "缺 configId ⇒ 点文件夹进子目录后断开花落失效。",
            args.size >= 3,
        )
    }

    // ════════════════════════════════════════════════════════════════
    //  辅助（**不剥注释再扫** —— 那会把行号算偏、还可能吃掉字符串里的 `//`）
    // ════════════════════════════════════════════════════════════════

    private fun sourceFile(relPath: String): File {
        // Gradle 的 test workingDir 是 `app/`
        val candidates = listOf(
            File(System.getProperty("user.dir"), "src/main/kotlin/com/cufiles/$relPath"),
            File(System.getProperty("user.dir"), "app/src/main/kotlin/com/cufiles/$relPath"),
        )
        return candidates.firstOrNull { it.isFile }
            ?: throw AssertionError(
                "找不到源码 $relPath（user.dir=${System.getProperty("user.dir")}）—— " +
                    "扫描路径失效会让本守门**永远绿**，所以这里必须硬失败",
            )
    }

    /**
     * 这一处构造所在的**那一行**是不是注释。
     *
     * ## 为什么用"判断行首"而不是"先剥注释"
     *
     * 第一版是"先剥注释再扫"，结果**行号全偏了**：
     * - `/* */` 的替换改变了行数；
     * - `//` 又会出现在字符串字面量里（例如 `"ftp://"`），于是"剥注释"吃掉了真实代码。
     *
     * 报出来的行号指到 KDoc 中间 —— **一个指错位置的守门比没有更浪费时间**。
     * 现在：**不剥任何东西**，只判断"这一行的前缀是不是注释开头"。
     * 行号因此永远是文件的真实行号。
     */
    private fun isCommentLine(text: String, atIndex: Int): Boolean {
        val lineStart = text.lastIndexOf('\n', atIndex) + 1
        val prefix = text.substring(lineStart, atIndex).trimStart()
        return prefix.startsWith("//") || prefix.startsWith("*") || prefix.startsWith("/*")
    }

    /** 找到与 [openIndex] 处 `(` 配对的 `)`（含嵌套括号与字符串）。 */
    private fun matchingParen(text: String, openIndex: Int): Int {
        var depth = 0
        var i = openIndex
        var inString = false
        while (i < text.length) {
            val c = text[i]
            when {
                inString -> {
                    if (c == '\\') i++ else if (c == '"') inString = false
                }
                c == '"' -> inString = true
                c == '(' -> depth++
                c == ')' -> {
                    depth--
                    if (depth == 0) return i
                }
            }
            i++
        }
        return -1
    }

    /** 按**顶层**逗号切实参（忽略嵌套括号 / 泛型里的逗号）。 */
    private fun splitTopLevelArgs(body: String): List<String> {
        val args = mutableListOf<String>()
        var depth = 0
        var inString = false
        val current = StringBuilder()
        for (c in body) {
            when {
                inString -> {
                    current.append(c)
                    if (c == '"') inString = false
                }
                c == '"' -> {
                    inString = true; current.append(c)
                }
                c == '(' || c == '<' || c == '[' || c == '{' -> {
                    depth++; current.append(c)
                }
                c == ')' || c == '>' || c == ']' || c == '}' -> {
                    depth--; current.append(c)
                }
                c == ',' && depth == 0 -> {
                    args += current.toString().trim(); current.setLength(0)
                }
                else -> current.append(c)
            }
        }
        val last = current.toString().trim()
        if (last.isNotEmpty()) args += last
        return args
    }

    private companion object {
        /**
         * 含 `FileLocation.RemotePath(` 构造的 `core/` 文件。
         *
         * ⚠️ 这张表**漏一个文件，那个文件的构造就不受守门** —— 由
         * `every RemotePath construction in core carries a third argument` 里
         * 那条"扫到的构造点数量不得少于 4"的兜底兜着。
         */
        val CORE_FILES_WITH_REMOTE_PATH = listOf(
            "core/DualPaneNavigator.kt",
            "core/PathBreadcrumb.kt",
        )
    }
}
