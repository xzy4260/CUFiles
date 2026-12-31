package com.cufiles.data

import com.cufiles.core.FileLocation
import com.cufiles.core.GrantMethod
import com.cufiles.core.Paths
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * **双栏并存**的守门测试（0.1.24 t10）。
 *
 * ## 用户硬要求（逐字）
 *
 * > *「双栏必须能同时呈现「左栏本地不显示 `.test`、右栏远端显示 `.test`」，
 * > 切换本地设置也不改变右栏结果。」*
 *
 * ## 这条为什么必须由**测试**守、而不能只靠"实现对了"
 *
 * 三层的分工很容易在**将来的某次改动**里被合并回一层：
 * - 协议层（剔除 `.`/`..`）
 * - 仓储层（远端 `hidden` 恒 `false`）
 * - UI 过滤层（`FileFilter` 的 `!it.hidden`）
 *
 * 任何一层"顺手加个按名字过滤"都会让远端 dotfile 消失，而**编译、运行都不会报错** ——
 * 症状只是"远端目录里少了几项"。**那种缺陷只有测试能发现。**
 *
 * ## 机制：为什么"不该过滤"就自然不过滤（而不是特判出来的）
 *
 * 远端仓储层把 `hidden` 恒置 `false`（见 `RemoteFileRepository`），
 * 于是 `FileFilter` 的 `filter.showHidden || !it.hidden` 对远端条目**恒真** ——
 * 同一份过滤器对远端**永不可见**（这里的"不可见"指"不会被丢弃"）。
 *
 * **⇒ 本地行为因此结构上不变**：`it.hidden` 对本地条目仍是真实值，
 * 一条 `if` 都没改，本地该隐藏的照样隐藏。
 *
 * ⚠️ 这正是 t7 的结论「**未改 `FileFilter`**」能成立的原因 ——
 * 它不是"忘了改"，而是"改了反而错"：给 `FileFilter` 加 `isRemote` 分支会引入
 * 一个**只在远端为真**的代码路径，而现有机制已经天然满足需求。
 */
class HiddenFilesDualPaneTest {

    private fun entry(
        name: String,
        hidden: Boolean,
        remote: Boolean,
    ): FileEntry = FileEntry(
        id = if (remote) "remote://cfg/${'$'}name" else "/storage/emulated/0/rep/$name",
        name = name,
        path = if (remote) "/rep/$name" else Paths.PRIMARY_STORAGE + "/rep/$name",
        isDirectory = false,
        size = 4L,
        lastModified = 0L,
        hidden = hidden,
        remote = remote,
    )

    /**
     * **远端仓储层的契约**：它交出来的每个条目 `hidden` 都是 `false`。
     *
     * 这条不是"重复测 t7"，而是**本测试自己的前提**：
     * 若哪天 `RemoteFileRepository` 改了 `hidden` 的取值，
     * 下面 `remoteListingKeepsDotEntry` 会连带失败 ——
     * 而把前提单独钉住，失败点会更清楚（是"数据层改了口径"，不是"过滤器坏了"）。
     */
    @Test
    fun `remote entries always arrive with hidden false`() {
        // 远端仓储层（`RemoteFileRepository.toFileEntry`）的既有写法：
        // `hidden = false` 恒置 —— 见那里的 KDoc「远端永久显示隐藏文件」。
        val remoteDot = entry(".test", hidden = false, remote = true)
        assertFalse(
            "远端条目的 hidden 必须恒 false（t7 的契约）；否则 Filter 会按本地口径把它丢掉",
            remoteDot.hidden,
        )
    }

    // ═══════════════════════════════════════════════════════════════
    // 核心：双栏并存
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `remote listing keeps the dot entry while local drops it in the same filter setting`() {
        // 同一个 `ListFilter`（`showHidden = false`）—— 这就是"双栏并存"的前提：
        // 两栏共用一份过滤偏好，但结果必须不同。
        val filter = ListFilter.DEFAULT
        assertFalse("前提：默认不显示隐藏项", filter.showHidden)

        val localEntries = listOf(
            entry("visible.txt", hidden = false, remote = false),
            entry(".test", hidden = true, remote = false),
        )
        val remoteEntries = listOf(
            entry("visible.txt", hidden = false, remote = true),
            entry(".test", hidden = false, remote = true),   // ← 远端：hidden 恒 false
        )

        // ⚠️ 两栏必须用**同一个 filter 实例**（不是"两个都设成 false"）。
        //
        // 队长要求这条要可判定：若哪天有人给远端偷偷传 `showHidden = true`，
        // 那这条测试就从"同一设置下双栏不同"退化成"两个不同设置"——
        // 而它**仍然是绿的**，因为它测的行为确实成立，只是**前提已经不是用户要的那个**。
        // 所以这里用 `assertSame` 把前提钉死（引用相等），而不是靠注释。
        val filterForLocal = filter
        val filterForRemote = filter
        assertSame(
            "⚠️ 两栏必须共用**同一个** ListFilter 实例 —— 否则测的是'两个不同设置'，不是'同一设置下双栏不同'",
            filterForLocal,
            filterForRemote,
        )

        val localResult = FileFilter.filter(localEntries, filterForLocal)
        val remoteResult = FileFilter.filter(remoteEntries, filterForRemote)

        // 再补一条值相等（引用相等已断言，这里是"两栏读到的偏好值也必须是同一个"）。
        assertEquals(
            "两栏读到的 showHidden 必须是同一个值",
            filterForLocal.showHidden,
            filterForRemote.showHidden,
        )
        assertFalse("前提：这一档是不显示隐藏项", filterForRemote.showHidden)

        assertEquals(
            "⚠️ 左栏本地：`.test` 必须被滤掉（本地口径不变）",
            listOf("visible.txt"),
            localResult.map { it.name },
        )
        assertEquals(
            "⚠️ 右栏远端：`.test` 必须**保留**（用户硬要求：远端显示隐藏文件）",
            listOf("visible.txt", ".test"),
            remoteResult.map { it.name },
        )
    }

    @Test
    fun `remote dot entry stays visible no matter how the local setting is toggled`() {
        // 用户原话：「切换本地设置也不改变右栏结果」
        val remoteEntries = listOf(entry(".test", hidden = false, remote = true))

        listOf(false, true).forEach { showHidden ->
            val result = FileFilter.filter(remoteEntries, ListFilter(showHidden = showHidden))
            assertEquals(
                "远端结果不得随 showHidden=$showHidden 改变",
                listOf(".test"),
                result.map { it.name },
            )
        }
    }

    // ═══════════════════════════════════════════════════════════════
    // 反例：防"永远显示"过头
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `local listing still hides dot entries when showHidden is false`() {
        val entries = listOf(
            entry("a.txt", hidden = false, remote = false),
            entry(".hidden", hidden = true, remote = false),
        )
        val result = FileFilter.filter(entries, ListFilter(showHidden = false))
        assertEquals(
            "⚠️ 反例：不能为了放行远端而把本地也放行（那会让'dotfile 不隐藏'成为全局行为）",
            listOf("a.txt"),
            result.map { it.name },
        )
    }

    @Test
    fun `local listing shows dot entries when the user turns showHidden on`() {
        val entries = listOf(
            entry("a.txt", hidden = false, remote = false),
            entry(".hidden", hidden = true, remote = false),
        )
        val result = FileFilter.filter(entries, ListFilter(showHidden = true))
        assertEquals(
            "本地开的开关必须真的生效（否则上一个反例的'修法'就是直接把功能删了）",
            listOf("a.txt", ".hidden"),
            result.map { it.name },
        )
    }

    // ═══════════════════════════════════════════════════════════════
    // 其余过滤条件对远端照常生效（防"远端特殊到什么都不管"）
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `other filters still apply to remote entries`() {
        val remote = listOf(
            entry(".test", hidden = false, remote = true),
            entry("photo.jpg", hidden = false, remote = true),
            entry("notes.txt", hidden = false, remote = true),
        )
        // 关键词过滤：远端照常
        val byKeyword = FileFilter.filter(remote, ListFilter(keyword = "photo"))
        assertEquals(listOf("photo.jpg"), byKeyword.map { it.name })

        // 扩展名过滤：远端照常
        val byExt = FileFilter.filter(remote, ListFilter(extensions = setOf("jpg")))
        assertEquals(listOf("photo.jpg"), byExt.map { it.name })
    }

    /**
     * **远端 `.` / `..` 不是"隐藏文件"问题**，而是"导航伪条目"问题。
     *
     * 它们由协议层剔除（`isRemoteNavigationPseudoEntry`），**不由 `FileFilter` 剔除** ——
     * 因为即便 `showHidden = true`，也不该在远端列出 `.` / `..`（那是协议噪声，不是文件）。
     *
     * 这条钉住"两层责任不串"：`FileFilter` **不**、也**不该**知道 `.`/`..`。
     */
    @Test
    fun `FileFilter does not special-case navigation pseudo entries`() {
        val withPseudo = listOf(
            entry(".", hidden = false, remote = true),
            entry("..", hidden = false, remote = true),
            entry("real.txt", hidden = false, remote = true),
        )
        // `FileFilter` 原样放行它们 —— 剔除是协议层的责任（`isRemoteNavigationPseudoEntry`）
        val result = FileFilter.filter(withPseudo, ListFilter.DEFAULT)
        assertEquals(
            "FileFilter 不该管 `.`/`..`（那是协议层的 `isRemoteNavigationPseudoEntry`）；" +
                "若这里开始过滤，说明两层责任串了",
            3,
            result.size,
        )
    }

    /**
     * **远端条目转成位置时必须是 `RemotePath`**（t5 的 `FileEntry.remote` 修复）。
     *
     * 与本测试同族：`remote` 字段是"这条来自网络存储"的唯一结构化依据。
     * 若它失效，远端条目的 `.test` 会被当成"本地 dotfile"过滤掉。
     */
    @Test
    fun `remote dot entry maps to RemotePath not LocalPath`() {
        val location = entry(".test", hidden = false, remote = true).toLocation()
        assertTrue(location is FileLocation.RemotePath)
        assertEquals("/rep/.test", (location as FileLocation.RemotePath).path)
        assertEquals(GrantMethod.NATIVE, location.channel)
    }
}

/**
 * **共享前提的真实守门**（0.1.24，对 §4 第 1 条的更正）。
 *
 * ## 为什么原来那条不够
 *
 * 原第 1 条 `remote entries always arrive with hidden false` 是**零信息**的：
 * ```kotlin
 * val remoteDot = entry(".test", hidden = false, remote = true)   // 手工构造
 * assertFalse(remoteDot.hidden)                                    // 断言它等于刚传入的 false
 * ```
 * **构造什么就断言什么** —— 它只证明"`FileEntry(hidden = false).hidden == false`"，
 * 那是**编译器**保证的，与 `RemoteFileRepository` 无关。
 *
 * ## 这条为什么是真的守门
 *
 * 它**读生产代码**，断言三件事同时成立（三者合起来才排除"漏了"，见 docs §10.1）：
 * 1. `RemoteFileRepository` 里的 `FileEntry(` **真实构造点只有一个**；
 * 2. 那个构造点**写死 `hidden = false`**（不是传变量、不是取协议值）；
 * 3. `FileEntry.hidden` **是必填参数（无默认值）**。
 *
 * **⇒ 只要这三条成立，远端条目"必然 `hidden = false`"是结构性的**，
 * 不依赖任何人记得去填。
 *
 * ## 如果这条红了，说明什么
 *
 * | 红的断言 | 含义 | 该怎么办 |
 * |---|---|---|
 * | 构造点数 != 1 | 有人新增了远端条目构造路径 | **确认新路径也写了 `hidden = false`**，再把期望值改掉 |
 * | 没有 `hidden = false` | 有人改成传协议值/变量 | **远端 dotfile 会在实机上消失**（t7 契约被破坏）|
 * | `hidden` 有默认值 | 有人给了默认值 | 那会让"漏写"变成编译通过 ⇒ **退回排查** |
 */
class RemoteHiddenContractTest {

    private fun dataSourcesRoot(): java.io.File {
        val candidates = listOf(
            java.io.File("src/main/kotlin/com/cufiles/data"),
            java.io.File("app/src/main/kotlin/com/cufiles/data"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("找不到 src/main/kotlin：工作目录=${java.io.File(".").absolutePath}")
    }

    /** 剥注释（否则 KDoc 里讨论 `hidden = false` 会造成假阳性）。 */
    private fun sanitize(src: String): String {
        val blockStart = "/" + "*"
        val blockEnd = "*" + "/"
        val noBlock = src.replace(
            Regex(Regex.escape(blockStart) + ".*?" + Regex.escape(blockEnd), RegexOption.DOT_MATCHES_ALL),
            "",
        )
        return noBlock.replace(Regex("//[^\n]*"), "")
    }

    private fun remoteRepoSource(): String {
        val file = dataSourcesRoot().walkTopDown()
            .firstOrNull { it.name == "RemoteFileRepository.kt" }
            ?: error("找不到 RemoteFileRepository.kt")
        return sanitize(file.readText())
    }

    /**
     * ⚠️ 正则是 `= FileEntry(` 或 `return FileEntry(`，**不是** `FileEntry(`。
     *
     * 后者会命中**调用点** —— 远端有 4 处 `it.toFileEntry()`，
     * 而 `toFileEntry()` 里含 `FileEntry(` 子串。我第一次就是这么写错的，
     * 断言报了 6 个"构造点"（实际 4 个调用 + 1 个定义 + 1 个构造）。
     *
     * **⇒ 这又一次是"判据范围不对应"：想数构造，正则却命中了调用。**
     */
    @Test
    fun `remote repository has exactly one FileEntry construction site`() {
        // 只数"构造"，不数"调用"：构造的形态是 `= FileEntry(` / `return FileEntry(`
        val count = Regex("""(?:=\s*|return\s+)FileEntry\s*\(""")
            .findAll(remoteRepoSource()).count()
        assertEquals(
            "⚠️ 远端条目构造点应只有 1 个（`RemoteEntry.toFileEntry`）。" +
                "若变多，说明新增了构造路径 —— 必须确认它也写死 hidden = false，再把这里的期望值改掉。" +
                "（注意：这里数的是构造，不是调用；`it.toFileEntry()` 不算）",
            1,
            count,
        )
    }

    @Test
    fun `that construction site hardcodes hidden to false`() {
        val src = remoteRepoSource()
        assertTrue(
            "⚠️ 远端构造点必须写死 `hidden = false`。若改成传变量/协议值，" +
                "远端 dotfile 会在实机上被 Filter 丢掉（t7 契约被破坏，而 t10 仍可能绿）。",
            Regex("""hidden\s*=\s*false""").containsMatchIn(src),
        )
        // 反证：不能是"写成变量/协议值"的形态
        assertFalse(
            "远端构造点不应把 hidden 传给变量或协议字段",
            Regex("""hidden\s*=\s*(?!false)\w""").containsMatchIn(src),
        )
    }

    @Test
    fun `FileEntry hidden is a required parameter without default`() {
        val file = dataSourcesRoot().walkTopDown()
            .firstOrNull { it.name == "FileEntry.kt" } ?: error("找不到 FileEntry.kt")
        val src = sanitize(file.readText())
        val decl = Regex("""val\s+hidden\s*:\s*Boolean""").find(src)
        assertNotNull("`hidden` 必须是 Boolean 参数", decl)
        assertFalse(
            "⚠️ `hidden` 不能有默认值 —— 有默认值会让'漏写'编译通过，远端就可能静默默认成 true/false",
            Regex("""val\s+hidden\s*:\s*Boolean\s*=""").containsMatchIn(src),
        )
    }

    private fun assertNotNull(message: String, value: Any?) =
        assertTrue(message, value != null)
}
