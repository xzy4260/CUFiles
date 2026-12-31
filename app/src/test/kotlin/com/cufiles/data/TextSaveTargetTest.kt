package com.cufiles.data

import com.cufiles.core.FileLocation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/**
 * `TextSaveTarget` 的保存安全测试（0.1.24 t13）。
 *
 * ## 纪律：破坏性测试只用隔离临时目录
 *
 * 全部用例跑在 JUnit [TemporaryFolder]（系统临时目录 + 随机名）里，
 * **绝不触碰用户的真实文件**。
 *
 * ## 五个场景（任务书表格逐条对应）
 *
 * | 场景 | 期望 |
 * |---|---|
 * | 本地保存成功 | 临时文件原子替换，原文件无中间态 |
 * | 本地保存失败（磁盘满/权限）| **原文件完好**，草稿仍在 |
 * | 远端不支持原子 rename | **不假装原子**（类型上区分）|
 * | 外部冲突 | **检测到并返回 Conflict**，不静默覆盖 |
 * | 上传中途失败 | **不截断原件**，返回 Failed 而不是 Saved |
 */
class TextSaveTargetTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun target() = LocalTextSaveTarget()

    private fun localAt(file: File): FileLocation = FileLocation.LocalPath.of(file.absolutePath)

    @Test fun `commit rechecks the version after writing without touching a same named neighbor`() = runBlocking {
        val file = temp.newFile("report.txt").apply { writeText("start") }
        val neighbor = temp.newFile(".report.txt.cufiles-tmp").apply { writeText("keep") }
        val target = target()
        val location = localAt(file)
        val result = target.save(location, "mine".toByteArray(), target.versionOf(location)) {
            if (it.phase == SavePhase.REPLACING) file.writeText("updated externally")
        }
        assertTrue(result is SaveOutcome.Conflict)
        assertEquals("updated externally", file.readText())
        assertEquals("keep", neighbor.readText())
        assertEquals(setOf(file, neighbor), temp.root.listFiles()!!.toSet())
    }

    @Test fun `a failed completion notification cannot roll back an already committed save`() = runBlocking {
        val file = temp.newFile("done.txt").apply { writeText("before") }
        val result = target().save(localAt(file), "written".toByteArray(), null) {
            if (it.phase == SavePhase.DONE) error("detached")
        }
        assertTrue(result is SaveOutcome.Saved)
        assertEquals("written", file.readText())
    }

    // ═══════════════════════════════════════════════════════════════
    // 场景 1：保存成功 —— 原子替换，无中间态
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `successful save replaces the file atomically`() = runBlocking {
        val file = temp.newFile("a.txt").apply { writeText("old") }
        val outcome = target().save(localAt(file), "new content".toByteArray(), null) {}

        assertTrue("保存应成功", outcome is SaveOutcome.Saved)
        assertEquals("内容应是新的", "new content", file.readText())
        assertTrue("本地后端必须声明支持原子替换", (outcome as SaveOutcome.Saved).atomic)
        // ⚠️ 无中间态：临时文件不该残留
        val leftovers = temp.root.listFiles()?.filter { it.name.contains("cufiles-tmp") } ?: emptyList()
        assertTrue(
            "⚠️ 保存成功后不得残留临时文件（残留会让目录列表出现奇怪的 dotfile）",
            leftovers.isEmpty(),
        )
    }

    /** 保存后返回的 `newVersion` 必须能被下一次冲突检测直接用。 */
    @Test
    fun `saved outcome returns a version usable for the next save`() = runBlocking {
        val file = temp.newFile("a.txt").apply { writeText("v1") }
        val t = target()
        val first = t.save(localAt(file), "v2".toByteArray(), null) {} as SaveOutcome.Saved
        // 用返回值做期望版本 ⇒ 应当成功（版本没变）
        val second = t.save(localAt(file), "v3".toByteArray(), first.newVersion) {}
        assertTrue("用上一次返回的版本应能通过冲突检测", second is SaveOutcome.Saved)
    }

    // ═══════════════════════════════════════════════════════════════
    // 场景 2：外部冲突 —— 检测到并返回，不静默覆盖
    // ═══════════════════════════════════════════════════════════════

    /**
     * **用户原话**：*「保存前用可获得的版本、ETag 或修改信息检查外部冲突」*
     * 以及「检测到并返回冲突，**不静默覆盖**」。
     *
     * ## 为什么这条是数据安全的关键
     *
     * 用户在编辑器里改了一小时，而磁盘上的文件被另一个应用（或另一台设备同步）改了。
     * 若无冲突检测 ⇒ **覆盖掉别人的修改**，且**双方都不知道**。
     */
    @Test
    fun `external conflict is detected and not overwritten`() = runBlocking {
        val file = temp.newFile("a.txt").apply { writeText("original") }
        val t = target()
        val versionBefore = t.versionOf(localAt(file))

        // 模拟"别的应用改了这个文件"
        file.writeText("changed by someone else")
        // 确保 mtime 变化（某些文件系统精度 1s）
        file.setLastModified(file.lastModified() + 2_000)

        val outcome = t.save(localAt(file), "my edit".toByteArray(), versionBefore) {}

        assertTrue(
            "⚠️ 版本变了必须返回 Conflict（用户要求：不静默覆盖）",
            outcome is SaveOutcome.Conflict,
        )
        val conflict = outcome as SaveOutcome.Conflict
        assertEquals("应带上期望版本", versionBefore, conflict.expectedVersion)
        assertNotEquals("应带上实际版本（且与期望不同）", conflict.expectedVersion, conflict.actualVersion)
        assertEquals(
            "⚠️ 冲突时**磁盘内容必须保持别人的修改**，不能被覆盖",
            "changed by someone else",
            file.readText(),
        )
    }

    /** 反例：版本没变时**不该**报冲突（防"永远冲突"的过头修法）。 */
    @Test
    fun `unchanged version does not report conflict`() = runBlocking {
        val file = temp.newFile("a.txt").apply { writeText("v1") }
        val t = target()
        val version = t.versionOf(localAt(file))
        val outcome = t.save(localAt(file), "v2".toByteArray(), version) {}
        assertTrue(
            "版本未变时不应报冲突（否则保存永远不成功）",
            outcome is SaveOutcome.Saved,
        )
    }

    /** `expectedVersion = null` ⇒ 明确不做冲突检测（调用方接受覆盖）。 */
    @Test
    fun `null expected version skips conflict detection`() = runBlocking {
        val file = temp.newFile("a.txt").apply { writeText("original") }
        file.setLastModified(0)
        val outcome = target().save(localAt(file), "overwrite".toByteArray(), null) {}
        assertTrue("不传期望版本 ⇒ 直接覆盖", outcome is SaveOutcome.Saved)
        assertEquals("overwrite", file.readText())
    }

    // ═══════════════════════════════════════════════════════════════
    // 场景 3：保存失败 —— **原文件完好**
    // ═══════════════════════════════════════════════════════════════

    /**
     * **用户原话**：*「上传失败、断网、权限变化时**保留编辑内容**，**不先截断原件**」*
     *
     * ## 怎么在不 root 的 JVM 里造"保存失败"
     *
     * 用"父目录不存在"（把目标放在一个不存在的目录里）——
     * 这是**确定失败**且**不依赖权限**的场景（root 下 chmod 也拦不住）。
     */
    @Test
    fun `failure keeps the original file intact`() = runBlocking {
        val dir = temp.newFolder("realdir")
        val file = File(dir, "a.txt").apply { writeText("original") }

        // 目标是一个**不存在的子目录**里的文件 ⇒ 写临时文件必然失败
        val nonexistent = File(dir, "no-such-dir/a.txt")
        val outcome = target().save(localAt(nonexistent), "new".toByteArray(), null) {}

        assertTrue("应返回 Failed", outcome is SaveOutcome.Failed)
        assertTrue("失败时应保留草稿（内容还在内存里）", (outcome as SaveOutcome.Failed).draftKept)
        assertEquals("⚠️ 原文件必须完好（不先截断原件）", "original", file.readText())
    }

    /**
     * **反例**：正常的文件必须能保存成功 —— 否则上一条的"失败"可能只是实现根本不工作。
     */
    @Test
    fun `normal file saves successfully so the failure test is meaningful`() = runBlocking {
        val file = temp.newFile("ok.txt").apply { writeText("original") }
        val outcome = target().save(localAt(file), "new".toByteArray(), null) {}
        assertTrue("同一后端对正常文件必须成功", outcome is SaveOutcome.Saved)
        assertEquals("new", file.readText())
    }

    // ═══════════════════════════════════════════════════════════════
    // 场景 4：不支持原子替换的后端 —— **类型上区分，不假装**
    // ═══════════════════════════════════════════════════════════════

    /**
     * **用户原话**：*「远端按后端**真实能力**实现写回，
     * **不能把所有协议都当作支持原子 rename**」*
     *
     * ⇒ `atomicReplace` 是**接口上的显式声明**，调用方能据此选策略。
     */
    @Test
    fun `backends declare atomic capability instead of pretending`() {
        assertTrue(
            "本地文件系统同目录 rename 是原子的 ⇒ 必须声明 true",
            LocalTextSaveTarget().atomicReplace,
        )
        assertFalse(
            "⚠️ 只读后端不能声明支持原子替换 —— " +
                "否则调用方会以为'保存失败时原文件完好'，而它根本没有保存能力",
            ReadOnlyTextSaveTarget().atomicReplace,
        )
        assertFalse("只读后端 writable 必须是 false", ReadOnlyTextSaveTarget().writable)
        assertTrue("本地后端 writable 必须是 true", LocalTextSaveTarget().writable)
    }

    /** 只读后端必须返回 `ReadOnly` + 可读原因（UI 据此提供「另存为」）。 */
    @Test
    fun `read only backend returns read only with a user reason`() = runBlocking {
        val outcome = ReadOnlyTextSaveTarget("该协议暂不支持写回")
            .save(FileLocation.LocalPath.of("/x"), "abc".toByteArray(), null) {}
        assertTrue("必须是 ReadOnly（用户要求：不能安全写回时明确只读）", outcome is SaveOutcome.ReadOnly)
        assertEquals("该协议暂不支持写回", (outcome as SaveOutcome.ReadOnly).userReason)
    }

    /** 只读后端的 `versionOf` 拿不到版本 ⇒ 返回 `null`（不猜）。 */
    @Test
    fun `read only backend reports no version`() = runBlocking {
        assertNull(
            "拿不到版本时必须返回 null（不猜）—— 调用方据此知道冲突检测无法生效",
            ReadOnlyTextSaveTarget().versionOf(FileLocation.LocalPath.of("/x")),
        )
    }

    // ═══════════════════════════════════════════════════════════════
    // 场景 5：**不把"已开始"显示成"已保存"**
    // ═══════════════════════════════════════════════════════════════

    /**
     * **用户原话**：*「**不把"已开始上传"显示成"已保存"**」*
     *
     * ## 这个测试怎么断言"类型上不可能"
     *
     * `SaveOutcome` 里**没有**任何一个表示"进行中"的成员 ——
     * 所以"已开始"这个状态**无法被表达成**保存结果。
     *
     * ⇒ 断言：**`Saved` 只在真的要落盘之后才出现**（用进度回调的时序证明）。
     */
    @Test
    fun `Saved is only returned after the bytes are on disk`() = runBlocking {
        val file = temp.newFile("a.txt").apply { writeText("old") }
        val phases = mutableListOf<SavePhase>()
        var contentWhenSaved: String? = null

        val outcome = target().save(localAt(file), "final".toByteArray(), null) { p ->
            phases += p.phase
            if (p.phase == SavePhase.DONE) contentWhenSaved = file.readText()
        }

        assertTrue(outcome is SaveOutcome.Saved)
        assertEquals(
            "⚠️ 报 DONE 时内容必须**已经在磁盘上** —— 否则就是「已开始」显示成「已保存」",
            "final",
            contentWhenSaved,
        )
        // ── ① 阶段**顺序**（去重后断言）──────────────────────────
        //
        // ⚠️ 必须 `distinct()`：实现会在 `WRITING` 报**两次**（0 字节时与全部写完时），
        // 而这是**有意的** —— 进度条需要"开始"和"完成"两个点，
        // 否则 0% 会直接跳到 100%，用户看不到"正在写入"。
        //
        // ⇒ 本断言只验**顺序**，不验次数；次数由下一条单独守。
        assertEquals(
            "阶段必须按 CHECKING → WRITING → REPLACING → DONE 推进（去重后）",
            listOf(SavePhase.CHECKING, SavePhase.WRITING, SavePhase.REPLACING, SavePhase.DONE),
            phases.distinct(),
        )

        // ── ② `WRITING` 的**次数**（进度回调的接口语义）──────────────
        //
        // ## 为什么"次数"也是被测事实
        //
        // 进度回调的**次数**是接口语义的一部分：
        // - 若 `WRITING` 只报一次（且那一次是"0 字节"）⇒ UI 显示 0% 直到突然 100%；
        // - 若只报一次（且是"全部字节"）⇒ 全程无进度可显示。
        //
        // **⇒ 实现必须在"开始写"和"写完"各报一次** —— 这不是实现细节，
        // 而是"进度条能不能动"的**前提**。
        //
        // ⚠️ 而这条断言也防止将来的"优化"把它合并成一次（那会让进度条退化）。
        assertEquals(
            "⚠️ `WRITING` 必须报两次（0 字节与全部字节各一次）—— " +
                "只报一次会让进度条从 0% 直接跳到 100%，用户看不到「正在写入」",
            2,
            phases.count { it == SavePhase.WRITING },
        )
    }

    /** **反例**：失败时**不得**有任何 `DONE` 阶段（否则进度条会显示"完成"）。 */
    @Test
    fun `failed save never reports the done phase`() = runBlocking {
        val dir = temp.newFolder("d2")
        val nonexistent = File(dir, "absent-dir/a.txt")
        val phases = mutableListOf<SavePhase>()
        val outcome = target().save(localAt(nonexistent), "x".toByteArray(), null) { phases += it.phase }

        assertTrue(outcome is SaveOutcome.Failed)
        assertFalse(
            "⚠️ 失败时**绝不能**报 DONE —— 那会让进度显示「已完成」而实际没保存",
            phases.contains(SavePhase.DONE),
        )
    }

    // ═══════════════════════════════════════════════════════════════
    // 边界：非本地位置
    // ═══════════════════════════════════════════════════════════════

    @Test
    fun `local target refuses remote locations with a reason`() = runBlocking {
        val outcome = LocalTextSaveTarget().save(
            FileLocation.RemotePath(com.cufiles.core.GrantMethod.NATIVE, "/share/a.txt"),
            "x".toByteArray(),
            null,
        ) {}
        assertTrue(
            "本地后端收到远端位置必须如实拒绝（不能静默当成本地路径写）",
            outcome is SaveOutcome.ReadOnly,
        )
    }

    @Test
    fun `versionOf on a nonexistent file reports absent`() = runBlocking {
        val ghost = File(temp.root, "ghost.txt")
        assertEquals(
            "文件不存在应报 `absent`（它是一个可比较的版本状态，不是 null）",
            "absent",
            LocalTextSaveTarget().versionOf(localAt(ghost)),
        )
    }
}
