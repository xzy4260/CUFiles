package com.cufiles.data

import com.cufiles.core.Capability
import com.cufiles.core.FileAction
import com.cufiles.core.FileLocation
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * **"接口的默认拒绝不得被静默继承"** 的守门测试（0.1.24）。
 *
 * ## 它防的是什么（本轮同一个 bug 出现了三次）
 *
 * `FileRepository` 的 `capabilityOf` / `delete` / `rename` 在接口上都有默认实现，
 * 且默认是**拒绝**（`Capability.DENIED_UNKNOWN` / `FileResult.fail(Unsupported)`）。
 * 那是正确的保守方向 —— **但"漏覆盖"不会编译报错、不会抛异常，只会静默恒失败。**
 *
 * | # | 实现类 | 漏了什么 | 用户看到什么 |
 * |---|---|---|---|
 * | 1 | `HybridFileRepository` | `capabilityOf/delete/rename` | 长按菜单**全部动作**静默失效 |
 * | 2 | `RemoteRouterRepository` | `delete/rename` 转发 | 远端重命名/删除永久禁用 |
 * | 3 | **`ShellFileRepository`** | `delete/rename` | **Shizuku / Root 用户在本机也删不掉** |
 *
 * ## 为什么用"源码扫描"而不是反射
 *
 * 反射只能证明"方法能被调用"，不能证明"它被**覆盖**了" ——
 * 而这里要守的恰恰是"有没有写这个 override"。反射版会写成
 * `impl::class.java.getDeclaredMethod(...)`，那还会把 internal 可见性与
 * 编译器合成方法一起卷进来。
 *
 * **源码扫描更直接，且它描述的是"必须有这一行代码"这个事实。**
 * （代价：它不验证方法体的正确性 —— 那由各实现自己的行为测试负责。）
 */
class RepositoryOverrideGuardTest {

    /**
     * **已知的 `capabilityOf` 未覆盖实现**（记录现状，不是"允许长期存在"）。
     *
     * `RemoteFileRepository` 归 `data/remote/` 目录（`remote-engineer`）。
     * 它缺 `capabilityOf` 的后果：远端条目的菜单项拿不到精确能力，
     * 会落 `RemoteRouterRepository.capabilityOf` 的协议静态表那一支
     * （见那里的注释）—— **不是完全不可用，但不如逐条精确**。
     */
    /**
     * `capabilityOf` 的**已知缺口**。
     *
     * ## 0.1.24 收口时被清空（`RemoteFileRepository` 已补）
     *
     * 这条清单原本只收 `RemoteFileRepository` —— 它是**协议适配层**，
     * 被本守门抓到后已补 `override capabilityOf`（复用
     * `data/remote/RemoteRouterRepository.kt` 里的顶层 `remoteCapability`，
     * 与路由层共用**同一份**判据，避免"路由层说能删、适配层说不能删"的漂移）。
     *
     * **保持清空的理由**：这个集合的语义是"已知但还没修的缺口"。
     * 留着已修项会让守门失去意义 —— 它就不再能发现**新**的漏覆盖，
     * 因为一处已知项会把"数量对得上"变成假绿。
     *
     * ⇒ 将来若真出现新的漏覆盖，**本集合保持空**、让断言直接红，
     * 而不是往这里加名字。加分名字只在"本轮确实来不及修、且已登记"时才允许，
     * 且必须同时写明解除条件（与本轮其余"已知限制"同格式）。
     */
    private val KNOWN_CAPABILITY_GAPS = emptySet<String>()

    /** 所有 `FileRepository` 的实现类（**新增实现时必须加进这张表**）。 */
    private val implementations = listOf(
        "NativeFileRepository",
        "ShellFileRepository",
        "HybridFileRepository",
        "RemoteRouterRepository",
        "RemoteFileRepository",
    )

    private fun sourcesRoot(): File {
        // 测试工作目录 = app/（Gradle 的默认 test workingDir）
        val candidates = listOf(
            File("src/main/kotlin/com/cufiles/data"),
            File("app/src/main/kotlin/com/cufiles/data"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("找不到 src/main/kotlin：工作目录=${File(".").absolutePath}")
    }

    private fun sourceOf(name: String): String {
        val file = sourcesRoot().walkTopDown().firstOrNull { it.name == "$name.kt" }
            ?: error("找不到 $name.kt")
        return file.readText()
    }

    /**
     * 剥掉注释。
     *
     * 必要性：注释里提到 `override suspend fun delete(` 会造成**假阳性**
     * （本轮已多次踩"判据把注释/备份也算进去"，见 `docs/T5-FILE-UI.md` §11.6）。
     *
     * ⚠️ 这里**不能**把块注释的起止符直接写进 KDoc —— `*` + `/` 会提前结束本段注释。
     * 因此用字符拼接构造正则。
     */
    private fun sanitize(src: String): String {
        val blockStart = "/" + "*"
        val blockEnd = "*" + "/"
        val noBlock = src.replace(
            Regex(Regex.escape(blockStart) + ".*?" + Regex.escape(blockEnd), RegexOption.DOT_MATCHES_ALL),
            "",
        )
        return noBlock.replace(Regex("//[^\n]*"), "")
    }

    @Test
    fun `every repository implementation overrides delete and rename`() {
        val missing = implementations.filter { name ->
            val src = sanitize(sourceOf(name))
            !src.contains("override suspend fun delete(") ||
                !src.contains("override suspend fun rename(")
        }
        assertTrue(
            buildString {
                appendLine("这些实现类没有覆盖 delete / rename：")
                missing.forEach { appendLine("  $it") }
                appendLine()
                appendLine("接口的默认实现是 `FileResult.fail(Unsupported)` —— 漏覆盖不报错，")
                appendLine("只会让用户在用到该通道时「删不掉、改不了名」。")
            },
            missing.isEmpty(),
        )
    }

    /**
     * `capabilityOf` 的覆盖现状（**记录型断言，不是"全部通过"**）。
     *
     * ## 为什么这里不写成 `missing.isEmpty()`
     *
     * `RemoteFileRepository` 目前**没有**覆盖 `capabilityOf`（它归 `data/remote/` 目录，
     * 不在 t5 的 in-scope）。若把断言写成"必须为空"，它会红 —— 而红在一个
     * **我不能修的类**上，只会让这条守门长期处于"已知会红"的状态，最终被人忽略。
     *
     * **因此这里断言的是"已知的缺口恰好只有这些"**：
     * - 有人修好了 ⇒ 这里会因为 `KNOWN_GAPS` 不再匹配而红 ⇒ 逼他更新清单；
     * - 有人新增了实现但忘了覆盖 ⇒ 也会红（因为不在 `KNOWN_GAPS` 里）。
     *
     * **这正是"记录现状"与"假装通过"的区别**：缺口是**可见的、有名有姓的**，
     * 而不是被一条恒红的断言掩盖。
     */
    @Test
    fun `capabilityOf gaps are exactly the known ones`() {
        val missing = implementations.filter { name ->
            !sanitize(sourceOf(name)).contains("override suspend fun capabilityOf(")
        }.toSet()
        assertEquals(
            buildString {
                appendLine("capabilityOf 的未覆盖实现与已知清单不一致。")
                appendLine("  已知缺口：$KNOWN_CAPABILITY_GAPS")
                appendLine("  实际缺口：$missing")
                appendLine()
                appendLine("若你刚补上了某个实现 ⇒ 请从 KNOWN_CAPABILITY_GAPS 里删掉它（清单要跟代码同步）。")
                appendLine("若你新增了实现却没覆盖 ⇒ 请补 override（接口默认是拒绝）。")
            },
            KNOWN_CAPABILITY_GAPS,
            missing,
        )
    }

    /**
     * **反例测试**：证明上面的扫描真的会拦。
     *
     * 没有这一条，就无法证明 `contains` 判据不是空转 —— 而本轮已经出现过
     * "16 条测试全绿、但它们测的函数零调用点"的先例。
     */
    @Test
    fun `the guard itself detects a missing override`() {
        val fakeWithoutDelete = """
            class FakeRepo : FileRepository {
                override suspend fun list(...) = TODO()
                override suspend fun create(...) = TODO()
            }
        """.trimIndent()
        val has = sanitize(fakeWithoutDelete).contains("override suspend fun delete(")
        assertFalse("守门必须能发现缺 delete", has)

        val fakeWith = """
            class FakeRepo : FileRepository {
                override suspend fun delete(location: FileLocation): FileResult<Unit> = TODO()
            }
        """.trimIndent()
        assertTrue("守门必须认得写对的 override", sanitize(fakeWith).contains("override suspend fun delete("))
    }

    /** 注释里提到方法名**不算**覆盖（这是本轮反复踩的"判据把注释数进去"）。 */
    @Test
    fun `a comment mentioning the override does not count as an override`() {
        val commentedOut = """
            class FakeRepo : FileRepository {
                // override suspend fun delete(location: FileLocation) { ... }
                /* override suspend fun rename(location: FileLocation, newName: String) { ... } */
            }
        """.trimIndent()
        val src = sanitize(commentedOut)
        assertFalse(src.contains("override suspend fun delete("))
        assertFalse(src.contains("override suspend fun rename("))
    }
}

/**
 * **"缺元数据时不得判成可用"** 的守门测试（0.1.24）。
 *
 * ## 它守的是一次真实的方向错误
 *
 * `ShellFileRepository.capabilityOf` 第一版写的是
 * `writable = entry?.permissions?.writable ?: true` —— **缺 `entry` 时按"可写"放行**。
 * 理由听起来合理："真失败会在执行时如实上报，提前判死会让用户失去入口。"
 *
 * **但那是「假能删」，不是「保守」**：
 *
 * | 方向 | 用户看到什么 | 可接受？ |
 * |---|---|---|
 * | 保守（判不可用） | 项灰 + 原因；用户知道"这里不让删" | ✅ |
 * | 激进（判可用、实际删不掉） | 项可点 → 点了失败 → **假成功/假沉默** | ❌ 用户明确禁止 |
 *
 * 用户原话：*「不能执行的动作说明原因，**不要给出假成功**」*
 * —— 「先允许、失败再说」正是"假成功"的一种。
 *
 * ## 为什么这条无法用"行为"测试
 *
 * 它测的是"缺输入时的默认方向"，而真实调用永远带 `entry`。
 * 因此这里直接断言 `Capability` 的**默认方向**：
 * `Capability.DENIED_UNKNOWN.allowed == false`。
 *
 * **⚠️ 这条看起来像在测一个常量 —— 它确实是。**
 * 但它守的是**"所有实现都必须朝这个方向取默认"**这个约定：
 * 若有人把 `DENIED_UNKNOWN` 改成 `allow()`，全项目所有"未覆盖"的分支都会
 * 立刻从"如实说不支持"变成"假成功"。
 */
class CapabilityDefaultDirectionTest {

    @Test
    fun `the conservative default denies rather than allows`() {
        assertFalse(
            "⚠️ `DENIED_UNKNOWN` 必须是拒绝 —— 它是全项目所有'未覆盖/缺元数据'分支的兜底。\n" +
                "改成 allow() 会让那些分支从'如实说不支持'变成'假成功'（用户明确禁止）。",
            Capability.DENIED_UNKNOWN.allowed,
        )
        assertTrue(
            "拒绝必须带原因（用户要求「不能执行的动作说明原因」）",
            Capability.DENIED_UNKNOWN.userReason().isNotBlank(),
        )
    }
}
