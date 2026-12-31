package com.cufiles.ui.browser

import com.cufiles.core.DualPaneNavigator
import com.cufiles.core.FileLocation
import com.cufiles.core.GrantMethod
import com.cufiles.core.Paths
import com.cufiles.core.Slot
import com.cufiles.data.FileEntry
import com.cufiles.data.FileRepository
import com.cufiles.data.FileResult
import com.cufiles.data.ListFilter
import com.cufiles.data.SortOrder
import com.cufiles.data.remote.RemoteConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 0.1.24 t8 用户第 ④ 条：**断开某条网络存储后的栏位回落** —— 四类落点表。
 *
 * ## 用户原话（四类逐条对应）
 *
 * > 「断开 A 时：**仅左栏使用 A**，就只让左栏回到内部存储根；**两栏都在 A**，
 * > 即使目录不同，**两栏都回去**；**两栏都不在 A**，就**不改变任何栏**的位置。
 * > 另一栏使用同主机的配置 B，也不能受影响。」
 *
 * | 类 | 场景 | 期望 |
 * |---|---|---|
 * | ① | 只有左栏在 A | 左栏回落；**右栏逐位不变** |
 * | ② | 两栏都在 A（目录不同） | **两栏都回落** |
 * | ③ | 两栏都不在 A | **两栏都不动** |
 * | ④ | 左栏在 A、右栏在**同主机的 B** | 左栏回落；**右栏（B）逐位不变** |
 *
 * ## ⚠️ 这个文件的重点不是"左栏回去了"，而是"另一栏**逐位**不变"
 *
 * 队长明确要求：「`assert 右栏 == … **逐位相同**（含 back/forward 栈、含 logical）**」——
 * 因为 `reset` 是**整栏**操作，一个不小心的 `resetBoth` / 循环写错槽位就会
 * 顺手清掉另一栏的历史，而那种缺陷**在界面上几乎看不出来**（要连按返回才发现回不去了）。
 *
 * 所以下面每个用例都调 [snapshotOfOther] 做**逐字段**比较：
 * `current` / `backEntries` / `forwardEntries` / `logical` / `backLogicals` / `forwardLogicals`
 * 六项全等，才算"没动"。
 */
class DisconnectFallbackTest {

    // ---------------------------------------------------------------- 依赖替身

    /** 一个永远返回空目录的仓库：本测试只关心**导航状态**，不关心列表内容。 */
    private class EmptyRepository : FileRepository {
        override suspend fun list(
            location: FileLocation,
            sort: SortOrder,
            filter: ListFilter,
        ): FileResult<List<FileEntry>> = FileResult.Ok(emptyList())

        override suspend fun existsAsDirectory(location: FileLocation): Boolean = true
        override fun parentOf(location: FileLocation): FileLocation? = null

        override suspend fun create(
            parent: FileLocation,
            name: String,
            directory: Boolean,
        ): FileResult<FileEntry> = FileResult.fail(com.cufiles.data.FileOperationError.Unsupported)

        override fun localPathOf(location: FileLocation): String? = null
        override fun contentSignature(): String = "empty"
    }

    private fun state(
        leftInitial: FileLocation,
        rightInitial: FileLocation,
        active: Slot = Slot.LEFT,
    ): BrowserState {
        val nav = DualPaneNavigator(leftInitial = leftInitial, rightInitial = rightInitial, activePane = active)
        return BrowserState(
            navigator = nav,
            repository = EmptyRepository(),
            scope = CoroutineScope(Dispatchers.Unconfined),
            onMessage = { },
        )
    }

    private fun config(id: String) = RemoteConfig(
        id = id,
        protocol = com.cufiles.data.remote.RemoteProtocol.FTP,
        host = "nas.local",
        port = 21,
        user = "u",
    )

    /** A 的一次会话位置（根 `/share`，配置 id = "config-a"）。 */
    private fun remoteA(path: String = "/share") =
        FileLocation.RemotePath(GrantMethod.NATIVE, path, "config-a")

    /** B 的一次会话位置（**同主机**、不同配置 id = "config-b"）。 */
    private fun remoteB(path: String = "/share") =
        FileLocation.RemotePath(GrantMethod.NATIVE, path, "config-b")

    private val localDownload = FileLocation.LocalPath.of("/sdcard/Download")
    private val home = FileLocation.LocalPath.of(Paths.PRIMARY_STORAGE)

    /**
     * 一栏的**全部**导航状态（六项）。
     *
     * 为什么要抽出来而不是逐项写：`assert` 五遍容易漏一项，
     * 而漏掉的那一项恰恰可能是 `logical`（t3 的 `/sdcard` 显示就靠它）。
     */
    private data class PaneSnapshot(
        val current: FileLocation,
        val back: List<FileLocation>,
        val forward: List<FileLocation>,
        val logical: String?,
        val backLogical: List<String?>,
        val forwardLogical: List<String?>,
    )

    private fun snapshotOf(state: BrowserState, slot: Slot): PaneSnapshot {
        val s = state.snapshot.of(slot)
        return PaneSnapshot(
            current = s.current,
            back = s.backEntries,
            forward = s.forwardEntries,
            logical = s.logical,
            backLogical = s.backLogicals,
            forwardLogical = s.forwardLogicals,
        )
    }

    /** 断言某栏**逐字段**未变（六项全等）。 */
    private fun assertPaneUntouched(before: PaneSnapshot, state: BrowserState, slot: Slot, label: String) {
        assertEquals("$label：current 不得变", before.current, snapshotOf(state, slot).current)
        assertEquals("$label：back 栈不得变", before.back, snapshotOf(state, slot).back)
        assertEquals("$label：forward 栈不得变", before.forward, snapshotOf(state, slot).forward)
        assertEquals("$label：logical 不得变", before.logical, snapshotOf(state, slot).logical)
        assertEquals("$label：backLogicals 不得变", before.backLogical, snapshotOf(state, slot).backLogical)
        assertEquals("$label：forwardLogicals 不得变", before.forwardLogical, snapshotOf(state, slot).forwardLogical)
    }

    // ══════════════════════════════════════ ① 只有一栏在用 A

    @Test
    fun `only the pane using A falls back the other pane is byte-identical`() {
        val s = state(leftInitial = localDownload, rightInitial = localDownload)
        // 左栏：先进 A 的根，再进一个子目录（模拟"停在子目录时断开"——改前不回落的那种）
        s.navigateTo(Slot.LEFT, remoteA("/share"))
        s.navigateTo(Slot.LEFT, remoteA("/share/sub"))

        val rightBefore = snapshotOf(s, Slot.RIGHT)

        val affected = s.fallbackAfterDisconnect(config("config-a"))

        assertEquals("只有左栏在用 A", listOf(Slot.LEFT), affected)
        assertEquals("左栏回到内部存储根", home, s.current(Slot.LEFT))
        assertEquals(
            "⚠️ 整栏 reset ⇒ back 栈必须为空（否则按一次返回又回到已断开的会话）",
            emptyList<FileLocation>(),
            snapshotOf(s, Slot.LEFT).back,
        )
        assertNull("整栏 reset 也要清 logical", snapshotOf(s, Slot.LEFT).logical)
        assertFalse("左栏从此不能再返回", s.canBack(Slot.LEFT))

        // ⭐ 重点：另一栏一个字节都不动
        assertPaneUntouched(rightBefore, s, Slot.RIGHT, "右栏（本地）")
    }

    /**
     * **改前缺陷 ② 的回归**：停在**子目录**时断开，必须回落。
     *
     * 改前的判据要求"当前 path == 配置根" ⇒ 停在 `/share/sub` 时**根本不回落**，
     * 栏卡在已断开会话上、界面显示"读取失败"。这条钉住"不再要求恰好在根"。
     */
    @Test
    fun `disconnecting while deep in a subdirectory still falls back`() {
        val s = state(leftInitial = localDownload, rightInitial = localDownload)
        s.navigateTo(Slot.LEFT, remoteA("/share"))
        s.navigateTo(Slot.LEFT, remoteA("/share/a/b/c"))   // 深三级

        val affected = s.fallbackAfterDisconnect(config("config-a"))

        assertEquals("深在子目录也必须回落（改前不回落）", listOf(Slot.LEFT), affected)
        assertEquals(home, s.current(Slot.LEFT))
    }

    // ══════════════════════════════════════ ② 两栏都在 A

    @Test
    fun `both panes on A fall back even when their directories differ`() {
        val s = state(leftInitial = localDownload, rightInitial = localDownload)
        s.navigateTo(Slot.LEFT, remoteA("/share/a"))
        s.navigateTo(Slot.RIGHT, remoteA("/share/b"))   // 目录不同、同一条配置

        val affected = s.fallbackAfterDisconnect(config("config-a"))

        assertEquals("两栏都在 A ⇒ 两栏都要回去", setOf(Slot.LEFT, Slot.RIGHT), affected.toSet())
        assertEquals(home, s.current(Slot.LEFT))
        assertEquals(home, s.current(Slot.RIGHT))
        assertFalse(s.canBack(Slot.LEFT))
        assertFalse(s.canBack(Slot.RIGHT))
    }

    // ══════════════════════════════════════ ③ 两栏都不在 A

    @Test
    fun `when no pane uses A nothing changes at all`() {
        val s = state(leftInitial = localDownload, rightInitial = localDownload)
        s.navigateTo(Slot.LEFT, remoteB("/share"))     // 用的是 B，不是 A

        val leftBefore = snapshotOf(s, Slot.LEFT)
        val rightBefore = snapshotOf(s, Slot.RIGHT)

        val affected = s.fallbackAfterDisconnect(config("config-a"))

        assertTrue("没有任何栏在用 A ⇒ 不回落的槽位", affected.isEmpty())
        assertPaneUntouched(leftBefore, s, Slot.LEFT, "左栏（在 B）")
        assertPaneUntouched(rightBefore, s, Slot.RIGHT, "右栏（本地）")
    }

    // ═══════════════════════════════════ ④ 另一栏在同主机的配置 B

    /**
     * **用户点名要的那一条**：「另一栏使用**同主机**的配置 B，也不能受影响」。
     *
     * 这个用例把两个 `RemotePath` 造成**完全相同**的 `channel` + `path`（都 `/share`），
     * **只有 configId 不同** —— 这正是改前"只比 path ⇒ 必然误伤"的场景。
     */
    @Test
    fun `a second pane on configuration B of the same host is untouched`() {
        val s = state(leftInitial = localDownload, rightInitial = localDownload)
        s.navigateTo(Slot.LEFT, remoteA("/share"))
        s.navigateTo(Slot.RIGHT, remoteB("/share"))     // ← path 与 A 完全相同！

        val rightBefore = snapshotOf(s, Slot.RIGHT)
        assertEquals(
            "前提：两栏的 path 字面相同（改前的判据在这里必然误伤）",
            (rightBefore.current as FileLocation.RemotePath).path,
            (s.current(Slot.LEFT) as FileLocation.RemotePath).path,
        )

        val affected = s.fallbackAfterDisconnect(config("config-a"))

        assertEquals("只有左栏在用 A", listOf(Slot.LEFT), affected)
        assertEquals(home, s.current(Slot.LEFT))
        // ⭐ 右栏在 B（同主机、同 path）**必须一点不动**
        assertPaneUntouched(rightBefore, s, Slot.RIGHT, "右栏（同主机的 B）")
        assertEquals(
            "右栏仍在 B 的 /share 上",
            remoteB("/share"),
            s.current(Slot.RIGHT),
        )
    }

    // ═══════════════════════════════════ ⑤ `configId == null` 的保守行为

    /**
     * **异常存档 / 解析失败**（`configId == null`）⇒ **不动任何栏**。
     *
     * 这是"保守方向的失败"：宁可不回落（用户看得见栏卡住、可手动点侧栏），
     * 也绝不因为"不知道它属于谁"而错误地踢掉一栏还连着的会话。
     * 与 `RemoteSessions.isAtRoot` 的"多命中 ⇒ false"同一族不对称判断。
     */
    @Test
    fun `a pane whose configId cannot be resolved is never touched`() {
        val s = state(leftInitial = localDownload, rightInitial = localDownload)
        // configId = null（解析失败），path 恰好等于 A 的 path
        s.navigateTo(Slot.LEFT, FileLocation.RemotePath(GrantMethod.NATIVE, "/share", null))

        val before = snapshotOf(s, Slot.LEFT)
        val affected = s.fallbackAfterDisconnect(config("config-a"))

        assertTrue("`null` = 不知道 ⇒ 不匹配 ⇒ 不回落", affected.isEmpty())
        assertPaneUntouched(before, s, Slot.LEFT, "左栏（configId 未知）")
    }

    /** `belongsTo` 的判据表（**唯一**判据是 configId）。 */
    @Test
    fun `belongsTo matches only by configId`() {
        val s = state(leftInitial = localDownload, rightInitial = localDownload)
        assertTrue(s.belongsTo(remoteA("/share"), "config-a"))
        assertTrue(s.belongsTo(remoteA("/share/sub/x"), "config-a"))
        assertFalse("同 path、不同配置 ⇒ 不属于", s.belongsTo(remoteB("/share"), "config-a"))
        assertFalse("本地路径不属于任何网络存储", s.belongsTo(localDownload, "config-a"))
        assertFalse(
            "configId 未知 ⇒ 不匹配（保守）",
            s.belongsTo(FileLocation.RemotePath(GrantMethod.NATIVE, "/share", null), "config-a"),
        )
        assertFalse("SAF 不属于任何网络存储", s.belongsTo(FileLocation.SafUri("content://t/1", "d"), "config-a"))
    }

    /**
     * 回落目标**必须**是 `/storage/emulated/0`（「内部存储」根），
     * **不是**系统 `/`、**不是** `/storage/emulated`、**不是**上次访问的本地子目录。
     *
     * 用户原话：「就只让左栏**回到内部存储根**」。
     */
    @Test
    fun `fallback target is the primary storage root not the filesystem root`() {
        val s = state(leftInitial = localDownload, rightInitial = localDownload)
        s.navigateTo(Slot.LEFT, remoteA("/share"))

        s.fallbackAfterDisconnect(config("config-a"))

        val landed = s.current(Slot.LEFT)
        assertEquals(FileLocation.LocalPath.of("/storage/emulated/0"), landed)
        assertEquals("/storage/emulated/0", (landed as FileLocation.LocalPath).path)
        assertTrue("不是系统 `/`", landed.path != "/")
        assertTrue("不是 `/storage/emulated`", landed.path != "/storage/emulated")
        assertTrue("不是上次访问的本地子目录", landed.path != "/sdcard/Download")
    }
}
